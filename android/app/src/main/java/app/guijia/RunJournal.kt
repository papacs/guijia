package app.guijia

import java.io.File
import java.io.IOException
import java.net.SocketTimeoutException
import javax.net.ssl.SSLException

internal enum class Trigger(val label: String) {
    AUTO("自动"), MANUAL("手动"), AUDIT("复查"), TEST("连接检测"), SYSTEM("调度")
}

internal enum class Outcome(val label: String, val attention: Boolean = true) {
    START("任务开始", false),
    UNFINISHED("没有结束记录，可能被系统或重启中断"),
    OK("归档完成", false),
    CONNECTED("电脑接收正常", false),
    NOTHING("没有符合条件的新文件", false),
    KNOWN("到期文件已核验，无需重复归档", false),
    ENOUGH("空间充足，未达到低空间触发条件", false),
    LIMIT("本轮已达 80 项，剩余文件下轮继续", false),
    POLICY("剩余空间变化，本轮已结束", false),
    OFF("已关闭自动归档", false),
    BUSY("已有任务运行，本轮未启动", false),
    REGISTERED("自动任务已登记", false),
    REPAIRED("此前未登记，已恢复自动调度", false),
    REJECTED("系统未接受自动任务，请检查后台权限后重试"),
    SERVICE("手动任务未能启动，请回到前台重试"),
    UNPAIRED("尚未配对电脑"),
    NO_ALBUM("尚未选择相册"),
    WIFI("未连接 Wi-Fi"),
    OFFLINE("未连上电脑，请确认同一局域网、电脑已唤醒且归家正在接收"),
    TIMEOUT("连接超时，请检查网络和电脑接收状态"),
    DROPPED("传输中断，请检查 Wi-Fi 和电脑接收状态"),
    TRUST("无法验证电脑连接，请核对电脑和配对信息"),
    DENIED("电脑拒绝请求，请检查配对状态"),
    PAUSED("电脑暂停接收"),
    DISK("电脑归档盘不可用或空间不足"),
    CONFLICT("进度冲突或校验未通过"),
    RECEIVER_BUSY("电脑正忙，稍后重试"),
    RECEIVER("电脑未能处理请求"),
    ALBUM("无法读取部分相册或文件，请检查目录授权、隐藏标记和文件变化"),
    READ("手机文件读取失败，请检查相册授权与存储"),
    CHANGED("文件发生变化或复核未通过，相关原件已保留"),
    KEEP("部分文件无法移除，请检查授权或文件夹限制"),
    SUMMARY("未能回报本轮统计，请以手机记录为准"),
    STOPPED("任务已停止"),
    CANCELLED("已手动停止", false),
    HOT("手机温度较高，降温后再试"),
    TIME_LIMIT("达到本轮时限，等待下一次机会"),
    SYSTEM_STOP("系统停止了任务，具体原因不可用"),
    WIFI_LOST("系统停止任务，网络条件不再满足"),
    POWER_LOST("系统停止任务，已不满足充电条件"),
    BATTERY("系统停止任务，电量偏低"),
    RESTRICTED("系统限制了后台运行"),
    QUOTA("系统后台配额已用完"),
    SETTINGS("授权或归档设置已变化"),
    OTHER("任务未完成，请检查归档设置")
}

internal enum class Stage { PREPARE, CONNECT, READ, SEND, VERIFY }

internal fun failure(e: Exception, stage: Stage): Outcome =
    when (e) {
        is Notice -> e.reason
        is SSLException -> Outcome.TRUST
        is SocketTimeoutException -> Outcome.TIMEOUT
        is SecurityException, is java.io.FileNotFoundException -> Outcome.ALBUM
        is SourceChanged -> Outcome.CHANGED
        is IOException -> when (stage) {
            Stage.CONNECT -> Outcome.OFFLINE
            Stage.SEND, Stage.VERIFY -> Outcome.DROPPED
            else -> Outcome.READ
        }
        else -> Outcome.OTHER
    }

internal fun receiverFailure(status: Int): Outcome = when (status) {
    401, 403 -> Outcome.DENIED
    409 -> Outcome.CONFLICT
    429 -> Outcome.RECEIVER_BUSY
    503 -> Outcome.PAUSED
    507 -> Outcome.DISK
    else -> Outcome.RECEIVER
}

// Only fixed codes and counters are persisted. Never serialize exception text or URIs.
internal data class RunRow(
    val at: Long, val kind: Trigger, val result: Outcome,
    val seconds: Long = 0, val checked: Int = 0, val moved: Int = 0,
    val freed: Long = 0, val skipped: Int = 0, val days: Int = -1,
    val detail: Outcome? = null
) {
    fun encode() = listOf(at,kind,result,seconds,checked,moved,freed,skipped,days,detail?.name.orEmpty()).joinToString("|")
    companion object {
        fun decode(line: String): RunRow? = runCatching {
            val v=line.split('|')
            require(v.size==10)
            RunRow(v[0].toLong(),Trigger.valueOf(v[1]),Outcome.valueOf(v[2]),v[3].toLong(),
                v[4].toInt(),v[5].toInt(),v[6].toLong(),v[7].toInt(),v[8].toInt(),
                v[9].takeIf { it.isNotEmpty() }?.let { Outcome.valueOf(it) })
        }.getOrNull()
    }
}

internal const val DAY_MS = 86400000L
private const val RETAIN = 62 * DAY_MS
private const val MAX_BYTES = 32768L

// A small private daily append file. No sync loop, per-file writes, DB migrations or timers.
internal class RunJournal(private val dir: File) {
    private var trimmedDay = Long.MIN_VALUE
    private val daily = Regex("""[0-9]{1,8}\.runs""")

    private fun files(now: Long): List<File> {
        val files = dir.listFiles() ?: return emptyList()
        return files.filter {
            if (!daily.matches(it.name) || !it.isFile) false
            else if (it.nameWithoutExtension.toLong() < (now-RETAIN)/DAY_MS) {
                it.delete()
                false
            } else true
        }
    }

    @Synchronized fun record(row: RunRow) {
        // Diagnostics are best effort, including when storage is full.
        runCatching {
            val day=row.at/DAY_MS
            if (day!=trimmedDay) {
                dir.mkdirs()
                files(row.at)
                trimmedDay=day
            }
            val file = File(dir, "$day.runs")
            val line = row.encode()+"\n"
            if (file.length()+line.length>MAX_BYTES) {
                val tail = if (file.length()<=MAX_BYTES) file.readText().takeLast(16384).substringAfter('\n',"") else ""
                file.writeText(tail+line)
            } else file.appendText(line)
        }
    }

    @Synchronized fun read(now: Long): List<RunRow> {
        val latest=linkedMapOf<Pair<Long, Trigger>,RunRow>()
        for (file in files(now)) {
            if (file.length()>MAX_BYTES) continue
            file.forEachLine { line ->
                val item=RunRow.decode(line) ?: return@forEachLine
                if (item.at in (now-RETAIN)..now) latest[item.at to item.kind]=item
            }
        }
        return latest.values.sortedByDescending { it.at }
    }

    @Synchronized fun clear() {
        dir.listFiles()?.filter { daily.matches(it.name) && it.isFile }?.forEach { check(it.delete()) }
        trimmedDay=Long.MIN_VALUE
    }
}

internal data class RunGroup(val row:RunRow,val times:Int=1,val first:Long=row.at)

// Fold consecutive idle attempts for display only. Keep transfers and totals separate.
internal fun groupRuns(rows:List<RunRow>):List<RunGroup> {
    val groups=ArrayList<RunGroup>()
    for(row in rows) {
        val previous=groups.lastOrNull()
        val p=previous?.row
        if (p!=null && row.kind==Trigger.AUTO && p.kind==row.kind && row.result==p.result &&
            row.days==p.days && p.detail==row.detail && row.checked==0 && p.checked==0 &&
            row.skipped==0 && p.skipped==0 && row.at/DAY_MS==p.at/DAY_MS &&
            row.result!=Outcome.START && row.result!=Outcome.UNFINISHED) {
            groups[groups.lastIndex]=previous.copy(times=previous.times+1,first=row.at)
        } else groups.add(RunGroup(row))
    }
    return groups
}
