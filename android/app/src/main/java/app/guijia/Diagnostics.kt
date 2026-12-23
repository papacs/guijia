package app.guijia

import android.app.ActivityManager
import android.app.job.JobParameters
import android.app.job.JobScheduler
import android.content.Context
import android.os.BatteryManager
import android.os.Build
import android.os.Environment
import android.os.PowerManager
import java.io.File
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

internal object Diagnostics {
    private val io=CoroutineScope(Dispatchers.IO+SupervisorJob())
    @Volatile private var journal: RunJournal?=null
    fun store(c:Context): RunJournal = journal ?: synchronized(this) {
        journal ?: RunJournal(File(c.applicationContext.noBackupFilesDir,"runs")).also { journal=it }
    }
    fun note(c:Context,kind:Trigger,result:Outcome) {
        val app=c.applicationContext
        val event=RunRow(System.currentTimeMillis(),kind,result)
        io.launch { runCatching { store(app).record(event) } }
    }
}

internal class StopInfo {
    @Volatile var reason:Outcome?=null
}

internal fun systemStop(params:JobParameters):Outcome {
    if (Build.VERSION.SDK_INT<31) return Outcome.SYSTEM_STOP
    return when(params.stopReason) {
        JobParameters.STOP_REASON_CONSTRAINT_CONNECTIVITY -> Outcome.WIFI_LOST
        JobParameters.STOP_REASON_CONSTRAINT_CHARGING -> Outcome.POWER_LOST
        JobParameters.STOP_REASON_CONSTRAINT_BATTERY_NOT_LOW -> Outcome.BATTERY
        JobParameters.STOP_REASON_BACKGROUND_RESTRICTION,
        JobParameters.STOP_REASON_APP_STANDBY -> Outcome.RESTRICTED
        JobParameters.STOP_REASON_QUOTA -> Outcome.QUOTA
        JobParameters.STOP_REASON_TIMEOUT -> Outcome.TIME_LIMIT
        JobParameters.STOP_REASON_USER -> Outcome.CANCELLED
        else -> Outcome.SYSTEM_STOP
    }
}

private fun waiting(scheduler:JobScheduler):String {
    if (Build.VERSION.SDK_INT<34) return "任务已登记，当前系统未提供具体等待原因"
    return when(scheduler.getPendingJobReason(AUTO_JOB)) {
        JobScheduler.PENDING_JOB_REASON_CONSTRAINT_CONNECTIVITY -> "系统正在等待符合条件的 Wi-Fi"
        JobScheduler.PENDING_JOB_REASON_CONSTRAINT_CHARGING -> "系统正在等待手机充电"
        JobScheduler.PENDING_JOB_REASON_CONSTRAINT_BATTERY_NOT_LOW -> "系统正在等待电量恢复"
        JobScheduler.PENDING_JOB_REASON_CONSTRAINT_MINIMUM_LATENCY -> "尚未到下一次调度时间"
        JobScheduler.PENDING_JOB_REASON_EXECUTING -> "自动任务正在执行"
        JobScheduler.PENDING_JOB_REASON_QUOTA -> "后台配额暂时用完，等待系统恢复"
        JobScheduler.PENDING_JOB_REASON_DEVICE_STATE -> "设备状态暂不允许后台执行"
        JobScheduler.PENDING_JOB_REASON_APP_STANDBY,
        JobScheduler.PENDING_JOB_REASON_BACKGROUND_RESTRICTION -> "系统限制后台运行，请检查应用启动管理"
        else -> "任务已登记，等待系统调度"
    }
}

internal data class Checkup(val title:String,val tips:List<String>,val repair:Boolean=false)

internal fun checkup(c:Context):Checkup {
    val pref=c.store
    if (pref.peer()==null) return Checkup("尚未配对电脑",listOf("在主页扫码配对，再添加相册。"))
    val trees=pref.trees()
    if (trees.isEmpty()) return Checkup("尚未选择相册",listOf("请在主页添加允许归档的文件夹。"))
    if (!pref.getBoolean("auto",true)) return Checkup("自动归档已关闭",listOf("可在主页开启，也可以手动立即归档。"))
    val scheduler=c.getSystemService(JobScheduler::class.java)
    val pending=scheduler.getPendingJob(AUTO_JOB)
    val missing=pending==null
    val tips=mutableListOf<String>()
    val battery=c.getSystemService(BatteryManager::class.java)
    val power=c.getSystemService(PowerManager::class.java)
    val network=runCatching { wifi(c) }.isSuccess
    if (!network) tips+="当前没有 Wi-Fi，自动任务会等待网络。"
    if (pref.getBoolean("power",false) && !battery.isCharging)
        tips+="仅充电时自动运行已开启，当前未在充电。"
    if (c.getSystemService(ActivityManager::class.java).isBackgroundRestricted)
        tips+="归家后台运行受限，可检查系统的应用启动管理。"
    if (power.isPowerSaveMode || power.isDeviceIdleMode)
        tips+="省电或设备空闲状态可能延迟调度。"
    if (power.currentThermalStatus>=PowerManager.THERMAL_STATUS_SEVERE)
        tips+="手机温度较高，建议降温后再试。"
    val permissions=c.contentResolver.persistedUriPermissions.associateBy { it.uri.toString() }
    val lost=trees.count { permissions[it]?.isReadPermission!=true }
    if (lost>0) tips+="有 "+lost+" 个文件夹缺少读取授权，请移除后重新添加。"
    if (pref.getBoolean("move",false) && trees.any { permissions[it]?.isWritePermission!=true })
        tips+="部分文件夹没有写入授权，可能无法移除原件。"
    val disk=Environment.getDataDirectory()
    val days=keepDays(pref.getString("mode","按时间")!!,pref.getInt("days",30),disk.usableSpace,disk.totalSpace)
    if (days<0) tips+="当前未满足低空间条件，手动归档也会跳过。"
    else tips+="当前保留今天和此前 "+days+" 天的文件。"+if(pref.getBoolean("move",false)) "复核通过后尝试移除。" else "只归档，保留手机原件。"
    val title=if (missing) "未找到已登记的自动任务" else runCatching { waiting(scheduler) }.getOrDefault("已登记，等待系统调度")
    return Checkup(title,tips,missing)
}
