package app.guijia

import android.app.*
import android.app.job.JobInfo
import android.app.job.JobParameters
import android.app.job.JobScheduler
import android.app.job.JobService
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.os.IBinder
import android.os.PowerManager
import kotlinx.coroutines.*

internal const val AUTO_JOB = 48621

internal fun schedule(c: Context): Boolean {
    val scheduler = c.getSystemService(JobScheduler::class.java)
    val prefs = c.store
    if (!prefs.getBoolean("auto", true) || prefs.peer() == null || prefs.trees().isEmpty()) {
        if (scheduler.getPendingJob(AUTO_JOB)!=null) {
            scheduler.cancel(AUTO_JOB)
            Diagnostics.note(c,Trigger.SYSTEM,when {
                !prefs.getBoolean("auto",true) -> Outcome.OFF
                prefs.peer()==null -> Outcome.UNPAIRED
                else -> Outcome.NO_ALBUM
            })
        }
        return true
    }
    // A settings edit must not restart the 15-minute clock of an unchanged job.
    val prior=scheduler.getPendingJob(AUTO_JOB)
    if (prior!=null && prior.isRequireCharging==prefs.getBoolean("power",false) &&
        prior.isPeriodic && prior.isPersisted && prior.isRequireBatteryNotLow && prior.requiredNetwork!=null) return true
    val wifi = NetworkRequest.Builder().addTransportType(NetworkCapabilities.TRANSPORT_WIFI).build()
    val info =
        JobInfo.Builder(AUTO_JOB, ComponentName(c, ArchiveJob::class.java))
            .setRequiredNetwork(wifi)
            .setPersisted(true)
            .setRequiresBatteryNotLow(true)
            .setRequiresCharging(prefs.getBoolean("power", false))
            .setPeriodic(15 * 60 * 1000L)
            .build()
    val ok=scheduler.schedule(info) == JobScheduler.RESULT_SUCCESS
    if(ok) Diagnostics.note(c,Trigger.SYSTEM,Outcome.REGISTERED)
    return ok
}

class ArchiveJob : JobService() {
    private var stop=StopInfo()
    private var work: Job? = null
    @Volatile private var scheduled: JobParameters? = null

    override fun onStartJob(params: JobParameters): Boolean {
        if (Engine.isRunning() || !store.getBoolean("auto", true)) {
            Diagnostics.note(this,Trigger.AUTO,if (Engine.isRunning()) Outcome.BUSY else Outcome.OFF)
            return false
        }
        val state=StopInfo()
        stop=state
        scheduled = params
        work =
            CoroutineScope(Dispatchers.IO).launch {
                try {
                    Engine.run(applicationContext, false,stop=state)
                } finally {
                    if (scheduled === params) jobFinished(params, false)
                }
            }
        return true
    }

    override fun onStopJob(params: JobParameters): Boolean {
        scheduled = null
        stop.reason=systemStop(params)
        Engine.cancelWork(work)
        return false
    }
}

class ManualRun : Service() {
    private var work: Job? = null
    private var stop=StopInfo()

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (work?.isActive == true) return START_NOT_STICKY
        val channel = "archive"
        getSystemService(NotificationManager::class.java)
            .createNotificationChannel(
                NotificationChannel(channel, "手动归档", NotificationManager.IMPORTANCE_LOW)
            )
        val jump =
            PendingIntent.getActivity(
                this,
                0,
                Intent(this, MainActivity::class.java),
                PendingIntent.FLAG_IMMUTABLE,
            )
        startForeground(
            5,
            Notification.Builder(this, channel)
                .setContentIntent(jump)
                .setSmallIcon(R.drawable.home)
                .setContentTitle("归家正在归档")
                .setContentText("点按查看进度或停止")
                .setOngoing(true)
                .build(),
        )
        val state=StopInfo()
        stop=state
        work =
            CoroutineScope(Dispatchers.IO).launch {
                val lock =
                    getSystemService(PowerManager::class.java)
                        .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "GuiJia:transfer")
                try {
                    lock.acquire(5 * 3600_000L)
                    Engine.run(
                        applicationContext,
                        true,
                        intent?.getBooleanExtra("audit", false) == true,
                        state,
                    )
                } finally {
                    if (lock.isHeld) lock.release()
                    stopForeground(STOP_FOREGROUND_REMOVE)
                    stopSelf()
                }
            }
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        Engine.cancelWork(work)
        super.onDestroy()
    }

    override fun onTimeout(startId: Int, fgsType: Int) {
        stop.reason=Outcome.TIME_LIMIT
        Engine.cancelWork(work)
        stopSelf()
    }
}
