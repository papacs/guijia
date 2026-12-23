package app.guijia

import android.content.Context
import android.content.SharedPreferences
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import android.net.Uri
import android.os.Environment
import android.provider.DocumentsContract as Docs
import android.provider.DocumentsContract.Document as Doc
import java.io.IOException
import java.security.MessageDigest
import java.time.LocalDate
import java.time.ZoneId
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import org.json.JSONObject

internal val Context.store: SharedPreferences
    get() = getSharedPreferences("home1", Context.MODE_PRIVATE)

internal fun SharedPreferences.peer(): Peer? =
    getString("peer", null)?.let { Peer.read(JSONObject(it)) }

internal fun SharedPreferences.trees(): Set<String> =
    getStringSet("trees", emptySet()).orEmpty().toSet()

internal fun SharedPreferences.Editor.changePairing(peer: String?) {
    // An album grant belongs to the pairing that the user chose it for.
    remove("trees").remove("time").remove("last").remove("copied").remove("freed")
        .putBoolean("move", false)
    if (peer == null) remove("peer") else putString("peer", peer)
}

internal fun label(tree: String) = Docs.getTreeDocumentId(Uri.parse(tree)).substringAfter(':')

internal fun albumFor(tree: Uri): String? {
    if (tree.authority != "com.android.externalstorage.documents" || !Docs.isTreeUri(tree))
        return null
    val id = Docs.getTreeDocumentId(tree)
    if (!id.startsWith("primary:") || id.contains("..")) return null
    val parts = id.substringAfter(':').split('/')
    if (
        parts.any {
            it.startsWith('.') ||
                it.isBlank() ||
                it.equals("hiddenAlbum", true) ||
                it.equals("hidden", true) ||
                it.equals("trash", true)
        }
    )
        return null
    return when (parts.first()) {
        "DCIM" ->
            when (parts.last()) {
                "Camera" -> "Camera"
                "Screenshots",
                "ScreenShots" -> "Screenshots"
                else -> if (parts.size > 1) "Pictures" else null
            }
        "Pictures" ->
            when (parts.last()) {
                "Screenshots",
                "ScreenShots" -> "Screenshots"
                "WeiXin" -> "WeiXin"
                else -> "Pictures"
            }
        "Movies" -> "Movies"
        "Download" -> if (parts.size > 1) "Download" else null
        else -> null
    }
}

internal data class Item(
    val uri: Uri,
    val name: String,
    val size: Long,
    val modified: Long,
    val album: String,
    val deletable: Boolean,
) {
    fun meta(hash: String) =
        JSONObject()
            .put("Name", name)
            .put("Hash", hash)
            .put("Modified", modified)
            .put("Size", size)
            .put("Album", album)

    fun open(c: Context) = c.contentResolver.openInputStream(uri) ?: throw IOException()

    fun hash(c: Context, buffer: ByteArray, check: () -> Unit): String {
        val sha = MessageDigest.getInstance("SHA-256")
        var read = 0L
        open(c).use { input ->
            while (true) {
                check()
                val n = input.read(buffer)
                if (n < 0) break
                read += n
                sha.update(buffer, 0, n)
            }
        }
        if (read != size) throw SourceChanged()
        return sha.digest().hex()
    }
}

private val columns =
    arrayOf(
        Doc.COLUMN_DOCUMENT_ID,
        Doc.COLUMN_DISPLAY_NAME,
        Doc.COLUMN_SIZE,
        Doc.COLUMN_LAST_MODIFIED,
        Doc.COLUMN_FLAGS,
        Doc.COLUMN_MIME_TYPE,
    )

private fun Context.entries(
    tree: Uri,
    before: Long,
    one: Item? = null,
    check: () -> Unit,
): List<Item> {
    val album = albumFor(tree) ?: throw Notice("请重新选择公共相册",Outcome.ALBUM)
    val parent = Docs.getTreeDocumentId(tree)
    val query = one?.uri ?: Docs.buildChildDocumentsUriUsingTree(tree, parent)
    val result = ArrayList<Item>()
    val cursor = contentResolver.query(query, columns, null, null, null) ?: throw Notice("文件夹暂时不可用",Outcome.ALBUM)
    cursor.use {
        while (it.moveToNext()) {
            check()
            val id = it.getString(0) ?: continue
            val name = it.getString(1) ?: continue
            if (name.equals(".nomedia", true)) throw SecurityException()
            if (id != "$parent/$name" || it.getString(5) == Doc.MIME_TYPE_DIR) continue
            val size = it.getLong(2)
            val modified = it.getLong(3)
            if (!eligible(name, size, modified, before)) continue
            result.add(
                Item(
                    Docs.buildDocumentUriUsingTree(tree, id),
                    name,
                    size,
                    modified,
                    album,
                    it.getInt(4) and Doc.FLAG_SUPPORTS_DELETE != 0,
                )
            )
        }
    }
    if (one == null) result.sortBy { it.modified }
    return result
}

private class History(c: Context) : SQLiteOpenHelper(c, "history.db", null, 1) {
    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL(
            "CREATE TABLE items(peer TEXT,uri TEXT,mtime INTEGER,size INTEGER,hash TEXT,removed INTEGER DEFAULT 0,PRIMARY KEY(peer,uri,mtime,size))"
        )
    }

    override fun onUpgrade(db: SQLiteDatabase, old: Int, new: Int) = Unit

    private fun key(peer: String, i: Item) =
        arrayOf(peer, i.uri.toString(), i.modified.toString(), i.size.toString())

    // One cursor per round, rather than a SQLite query for every item in the gallery.
    fun known(peer: String, check: () -> Unit): Map<String, Stamp> {
        val records = HashMap<String, Stamp>()
        readableDatabase
            .rawQuery("SELECT uri,mtime,size,removed FROM items WHERE peer=?", arrayOf(peer))
            .use {
                while (it.moveToNext()) {
                    check()
                    val uri = it.getString(0)
                    records[uri] = Stamp(it.getLong(1), it.getLong(2), it.getInt(3) != 0)
                }
            }
        return records
    }

    fun record(peer: String, i: Item, hash: String) {
        writableDatabase.execSQL(
            "INSERT OR REPLACE INTO items(peer,uri,mtime,size,hash,removed) VALUES(?,?,?,?,?,0)",
            key(peer, i) + hash,
        )
    }

    fun removed(peer: String, i: Item) {
        writableDatabase.execSQL(
            "UPDATE items SET removed=1 WHERE peer=? AND uri=? AND mtime=? AND size=?",
            key(peer, i),
        )
    }
}

internal data class Report(
    val active: Boolean = false,
    val message: String = "",
    val progress: Float? = null,
)

internal object Engine {
    private val running = AtomicBoolean()
    @Volatile private var current: Job? = null
    @Volatile private var activeLink: Link? = null
    @Volatile var activeSince = 0L
        private set
    @Volatile private var control:StopInfo?=null

    fun stop() {
        control?.let { if (it.reason==null) it.reason=Outcome.CANCELLED }
        current?.cancel()
        activeLink?.close()
    }

    val report = MutableStateFlow(Report())

    fun isRunning() = running.get()

    fun cancelWork(work: Job?) {
        if (work != null && current === work) stop() else work?.cancel()
    }

    fun describe(e: Exception): String =
        when (e) {
            is Notice -> e.message ?: "操作未完成"
            is SecurityException -> "目录授权已失效，请移除后重新添加"
            is javax.net.ssl.SSLException -> "电脑证书不符，请重新扫码"
            is IOException -> "未连上电脑，检查 Wi-Fi 和电脑接收状态"
            is CancellationException -> "已停止，进度保留"
            else -> "任务未完成，请检查授权和接收端"
        }

    suspend fun run(c: Context, manual: Boolean, audit: Boolean = false, stop:StopInfo=StopInfo()) {
        val trigger=if (audit) Trigger.AUDIT else if (manual) Trigger.MANUAL else Trigger.AUTO
        if (!running.compareAndSet(false, true)) {
            Diagnostics.note(c,trigger,Outcome.BUSY)
            return
        }
        val pref = c.store
        val job = currentCoroutineContext()
        control=stop
        current = job.job
        var count = 0
        var moved = 0
        var skipped = 0
        var added = 0L
        var freed = 0L
        var final = "暂时没有到期文件"
        val began = android.os.SystemClock.elapsedRealtime()
        val started = System.currentTimeMillis()
        activeSince=started
        val log=runCatching { Diagnostics.store(c) }.getOrNull()
        log?.record(RunRow(started,trigger,Outcome.START))
        var outcome=Outcome.OTHER
        var detail:Outcome?=null
        var stage=Stage.PREPARE
        var retained=-1
        var found=false
        try {
            job.ensureActive()
            val p = pref.peer() ?: throw Notice("请先配对电脑",Outcome.UNPAIRED)
            val trees = pref.trees()
            if (trees.isEmpty()) throw Notice("请添加相册文件夹",Outcome.NO_ALBUM)
            val mode = pref.getString("mode", "按时间")!!
            val disk = Environment.getDataDirectory()
            val regular = pref.getInt("days", 30)
            val days = keepDays(mode, regular, disk.usableSpace, disk.totalSpace)
            retained=days
            if (days < 0) throw Notice("空间充足，低于 20% 后再归档",Outcome.ENOUGH)
            val before =
                LocalDate.now()
                    .minusDays(days.toLong())
                    .atStartOfDay(ZoneId.systemDefault())
                    .toInstant()
                    .toEpochMilli()
            val move = !audit && pref.getBoolean("move", false)
            val buffer = ByteArray(256 * 1024)
            val end = began + if (manual) 5 * 3600000L else 7 * 60000L
            val power = c.getSystemService(android.os.PowerManager::class.java)
            var lastThermal = 0L
            val check: () -> Unit = {
                job.ensureActive()
                val now = android.os.SystemClock.elapsedRealtime()
                if (now >= end) throw Notice("本轮结束，下一轮继续",Outcome.TIME_LIMIT)
                if (now - lastThermal >= 10000L) {
                    lastThermal = now
                    if (power.currentThermalStatus >= android.os.PowerManager.THERMAL_STATUS_SEVERE)
                        throw Notice("手机较热，降温后再继续",Outcome.HOT)
                }
            }
            report.value = Report(true, "正在连接电脑")
            stage=Stage.CONNECT
            Link(wifi(c), p).use { link ->
                activeLink = link
                val connected = link.connect()
                if (pref.peer()?.id != p.id) throw Notice("配对已变化，任务已停止",Outcome.SETTINGS)
                stage=Stage.READ
                if (connected != p) pref.edit().putString("peer", connected.encode()).apply()
                val key = p.pin + p.id
                History(c).use { db ->
                    val known = db.known(key, check)
                    loop@ for (raw in trees) {
                        check()
                        val tree = Uri.parse(raw)
                        report.value = Report(true, "正在检查 " + label(raw))
                        val candidates =
                            try {
                                c.entries(tree, before, check = check)
                            } catch (e: SecurityException) {
                                detail=Outcome.ALBUM
                                skipped++
                                continue
                            } catch (e: java.io.FileNotFoundException) {
                                detail=Outcome.ALBUM
                                skipped++
                                continue
                            }
                        if (candidates.isNotEmpty()) found=true
                        for (i in candidates) {
                            check()
                            if (!manual && count >= 80) {
                                outcome=Outcome.LIMIT
                                break@loop
                            }
                            if (
                                moved > 0 &&
                                    mode != "按时间" &&
                                    keepDays(mode, regular, disk.usableSpace, disk.totalSpace) !=
                                        days
                            ) {
                                outcome=Outcome.POLICY
                                break@loop
                            }
                            val stamp =
                                known[i.uri.toString()]?.takeIf {
                                    it.modified == i.modified && it.size == i.size
                                }
                            if (!shouldProcess(stamp, audit, move, i.deletable)) continue
                            try {
                                report.value = Report(true, "已处理 " + count + " 项 · 正在核对原件")
                                val hash = i.hash(c, buffer, check)
                                if (pref.peer()?.id != p.id || raw !in pref.trees())
                                    throw Notice("授权已变化，任务已停止",Outcome.SETTINGS)
                                stage=Stage.SEND
                                link.upload(c, i, hash, !manual, check) { pos ->
                                    report.value =
                                        Report(
                                            true,
                                            "已处理 " + count + " 项 · 传输中",
                                            pos.toFloat() / i.size,
                                        )
                                }
                                stage=Stage.READ
                                check()
                                if (stamp?.removed != true) db.record(key, i, hash)
                                if (stamp == null) added++
                                count++
                                if (!move) continue
                                if (!i.deletable) {
                                    detail=Outcome.KEEP
                                    skipped++
                                    continue
                                }
                                // Only the exact selected tree, unchanged source and a fresh remote
                                // proof can pass.
                                if (
                                    !pref.getBoolean("move", false) ||
                                        raw !in pref.trees() ||
                                        pref.peer()?.id != p.id
                                )
                                    throw Notice("设置有变，原件已保留",Outcome.SETTINGS)
                                if (
                                    c.entries(tree, before, i, check).singleOrNull() != i ||
                                        i.hash(c, buffer, check) != hash ||
                                        !kotlin.run {
                                            stage=Stage.VERIFY
                                            link.proof(i, hash).also { stage=Stage.READ }
                                        }
                                ) {
                                    detail=Outcome.CHANGED
                                    skipped++
                                    continue
                                }
                                check()
                                if (
                                    c.entries(tree, before, i, check).singleOrNull() != i ||
                                        !pref.getBoolean("move", false) ||
                                        raw !in pref.trees() ||
                                        pref.peer()?.id != p.id
                                ) {
                                    detail=Outcome.CHANGED
                                    skipped++
                                    continue
                                }
                                check()
                                if (Docs.deleteDocument(c.contentResolver, i.uri)) {
                                    db.removed(key, i)
                                    moved++
                                    freed += i.size
                                } else {
                                    detail=Outcome.KEEP
                                    skipped++
                                }
                            } catch (e: java.io.FileNotFoundException) {
                                detail=Outcome.ALBUM
                                skipped++
                            } catch (e: SecurityException) {
                                detail=Outcome.ALBUM
                                skipped++
                            } catch (e: SourceChanged) {
                                detail=Outcome.CHANGED
                                skipped++
                            }
                            stage=Stage.READ
                        }
                    }
                }
                if (count > 0) {
                    check()
                    // This optional summary never authorizes deletion or changes file receipts.
                    runCatching { link.finish(moved, freed) }.onFailure { detail=Outcome.SUMMARY }
                    job.ensureActive()
                }
            }
            if (outcome==Outcome.OTHER) outcome=when {
                count>0 -> Outcome.OK
                skipped>0 -> detail ?: Outcome.ALBUM
                found -> Outcome.KNOWN
                else -> Outcome.NOTHING
            }
            final =
                when {
                    skipped > 0 ->
                        "核验 " + count + " 项，移除 " + moved + " 项，有 " + skipped + " 处跳过，请检查授权或文件变化"
                    audit -> "复查 " + count + " 项，手机原件保留"
                    count == 0 -> "当前没有待归档文件"
                    move -> "已核验 " + count + " 项，移除 " + moved + " 项"
                    else -> "已核验 " + count + " 项，手机原件保留"
                }
        } catch (e: Exception) {
            outcome = if (!job.isActive) stop.reason ?: Outcome.STOPPED else failure(e,stage)
            final = if (outcome==Outcome.OTHER) "任务未完成，请检查授权和接收端" else outcome.label
            if (count > 0) final += " · 已处理 " + count + " 项"
        } finally {
            val elapsed=(android.os.SystemClock.elapsedRealtime()-began)/1000
            log?.record(RunRow(started,trigger,outcome,elapsed,count,moved,freed,skipped,retained,
                detail.takeUnless { it==outcome }))
            pref
                .edit()
                .putString("last", final)
                .putLong("time", System.currentTimeMillis())
                .putLong("freed", pref.getLong("freed", 0) + freed)
                .putLong("copied", pref.getLong("copied", 0) + added)
                .apply()
            activeSince=0L
            control=null
            current = null
            activeLink = null
            report.value = Report(false, final)
            running.set(false)
        }
    }
}
