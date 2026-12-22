package org.pocketlibre.android.jobs

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ServiceInfo
import android.os.BatteryManager
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import android.util.Log
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import org.pocketlibre.android.CrashLog
import org.pocketlibre.android.MainActivity
import org.pocketlibre.android.PocketApp
import org.pocketlibre.android.R
import org.pocketlibre.android.data.JobRow
import org.pocketlibre.android.recorder.Phase

/** Waits while the phone is hot, and leaves a low battery to its owner unless she asked for this herself. */
class PhoneConditions(private val context: Context) : Conditions {
    private val power = context.getSystemService(PowerManager::class.java)

    override fun reasonToWait(byUser: Boolean): String? {
        if (power.currentThermalStatus >= PowerManager.THERMAL_STATUS_SEVERE) return "Waiting for the phone to cool down"
        if (byUser) return null
        val battery = context.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED)) ?: return null
        val level = battery.getIntExtra(BatteryManager.EXTRA_LEVEL, -1)
        val scale = battery.getIntExtra(BatteryManager.EXTRA_SCALE, 100)
        val charging = battery.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0) != 0
        if (!charging && level in 0..(scale * 15 / 100)) return "Waiting until the phone is charging"
        return null
    }
}

/**
 * Tells Android, and the person holding the phone, that something is going on.
 *
 * It does no work itself. Transfers and transcription run in the app's own
 * scope; this only keeps the process from being stopped half-way.
 */
abstract class QuietService : Service() {
    protected val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main + CrashLog.handler)
    protected abstract val notificationId: Int
    protected abstract val type: Int
    private var wake: PowerManager.WakeLock? = null
    private var lastStart = 0

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        lastStart = startId
        try {
            startForeground(notificationId, notification("Pochette", null), type)
        } catch (e: Exception) {
            // Not allowed from the background, or a permission is gone: the work goes on while the app lives.
            Log.w("PocketLibre", "no foreground service", e)
            stopSelf(startId)
            return START_NOT_STICKY
        }
        if (wake == null) {
            wake = getSystemService(PowerManager::class.java).newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "PocketLibre:${javaClass.simpleName}")
                .apply { setReferenceCounted(false) }
            scope.launch { watch() }
        }
        return START_NOT_STICKY
    }

    protected fun hold(on: Boolean) {
        if (on) wake?.acquire(6 * 60 * 60 * 1000L) else wake?.release()
    }

    /** Updates the notification until there is nothing left to do, then calls [end]. */
    protected abstract suspend fun watch()

    /**
     * Stops the service unless it was asked for again in the meantime.
     *
     * Android ends the whole app when a service it was told to start stops before
     * it has shown its notification, which a plain `stopSelf` does whenever new
     * work arrives just as the old work ends.
     */
    protected fun end(): Boolean = stopSelfResult(lastStart).also { if (it) stopForeground(STOP_FOREGROUND_REMOVE) }

    protected fun notification(title: String, text: String?, progress: Float? = null): Notification {
        val open = PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
        return Notification.Builder(this, channel(this))
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle(title)
            .setContentText(text)
            .setContentIntent(open)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setForegroundServiceBehavior(this)
            .apply { if (progress != null) setProgress(1000, (progress * 1000).toInt(), progress <= 0f) }
            .build()
    }

    private fun Notification.Builder.setForegroundServiceBehavior(context: Context) = apply {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) setForegroundServiceBehavior(Notification.FOREGROUND_SERVICE_DEFERRED)
    }

    protected fun show(n: Notification) = getSystemService(NotificationManager::class.java).notify(notificationId, n)

    override fun onDestroy() {
        scope.cancel()
        wake?.release()
        super.onDestroy()
    }

    companion object {
        fun channel(context: Context): String {
            context.getSystemService(NotificationManager::class.java).createNotificationChannel(
                NotificationChannel("work", "Transfers and transcription", NotificationManager.IMPORTANCE_LOW).apply {
                    description = "Shown while Pochette fetches or transcribes recordings"
                    setShowBadge(false)
                },
            )
            return "work"
        }

        fun start(context: Context, service: Class<out QuietService>) {
            runCatching { context.startForegroundService(Intent(context, service)) }
        }
    }
}

class TranscriptionService : QuietService() {
    override val notificationId = 11
    override val type = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.VANILLA_ICE_CREAM) {
        ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROCESSING
    } else {
        ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC
    }

    override suspend fun watch() {
        val graph = (application as PocketApp).graph
        hold(true)
        graph.processor.active.collect { job ->
            if (job == null) {
                do delay(1_500) while (graph.processor.active.value == null && !end())
                return@collect
            }
            val title = graph.library.dao.recording(job.recordingId)?.title ?: "Recording"
            show(notification(title, job.stage.ifEmpty { "Getting ready" }, job.progress.takeIf { job.state == JobRow.RUNNING }))
            delay(900)
        }
    }

    /** Android 15 allows six hours a day; what is left continues when the app is next opened. */
    override fun onTimeout(startId: Int, fgsType: Int) {
        val graph = (application as PocketApp).graph
        graph.scope.launch { graph.processor.pause() }
        if (!end()) stopForeground(STOP_FOREGROUND_REMOVE)
    }
}

class RecorderService : QuietService() {
    override val notificationId = 12
    override val type = ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE

    override suspend fun watch() {
        val graph = (application as PocketApp).graph
        combine(graph.recorder.state, graph.prefs.settings) { s, p -> s to p.fetchInBackground }.conflate().collect { (s, background) ->
            hold(s.busy)
            when {
                s.phase == Phase.WAITING && background -> show(notification("Ready for your Pocket", "New recordings are fetched when it's near"))
                !s.busy -> {
                    fun idle() = graph.recorder.state.value.let { !it.busy && it.phase != Phase.WAITING }
                    do delay(1_500) while (idle() && !end())
                    return@collect
                }
                else -> {
                    val t = s.transfer
                    show(
                        if (t == null) notification("Pocket", when (s.phase) { Phase.CONNECTING -> "Connecting"; Phase.DELETING -> "Deleting recordings on it"; else -> "Looking for new recordings" })
                        else notification("Fetching recordings", "${t.index} of ${t.count}", if (t.total > 0) t.received.toFloat() / t.total else 0f),
                    )
                }
            }
            delay(700)
        }
    }
}
