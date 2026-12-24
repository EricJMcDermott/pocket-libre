package org.pocketlibre.todotest.run

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.IBinder
import android.os.PowerManager
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.launch
import org.pocketlibre.todotest.App
import org.pocketlibre.todotest.MainActivity
import org.pocketlibre.todotest.R
import org.pocketlibre.todotest.core.Models
import org.pocketlibre.todotest.models.Held

/** Keeps a download or a run going while the person looks elsewhere, and says so. */
class WorkService : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private val app get() = application as App
    private val lock by lazy { getSystemService(PowerManager::class.java).newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "todotest:work") }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        getSystemService(NotificationManager::class.java)
            .createNotificationChannel(NotificationChannel(CHANNEL, getString(R.string.channel_work), NotificationManager.IMPORTANCE_LOW))
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == STOP) {
            app.stopAll()
            return START_NOT_STICKY
        }
        ServiceCompat.startForeground(this, NOTE, note("Starting", null), ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
        if (lock.isHeld) return START_NOT_STICKY
        lock.acquire(LONGEST)
        scope.launch {
            combine(app.runner.going, app.runner.waiting, app.downloads.held) { going, waiting, held -> describe(going, waiting.size, held) }
                .distinctUntilChanged().conflate().collect { state ->
                    if (state == null) finish()
                    else getSystemService(NotificationManager::class.java).notify(NOTE, note(state.first, state.second))
                }
        }
        return START_NOT_STICKY
    }

    private fun describe(going: Going?, waiting: Int, held: Map<String, Held>): Pair<String, Int?>? {
        if (going != null) {
            val name = Models.of(going.wanted.model).name
            return if (going.loading) "$name is loading on the ${going.chip}" to null
            else "$name on the ${going.chip}: part ${going.part + 1} of ${going.parts}" to 100 * going.part / going.parts
        }
        if (waiting > 0) return "Next model" to null
        val (id, state) = held.entries.firstOrNull { it.value is Held.Loading || it.value is Held.Checking } ?: held.entries.firstOrNull { it.value.busy } ?: return null
        val model = Models.of(id)
        return when (state) {
            is Held.Loading -> "Downloading ${model.name}" to (100 * state.done / model.bytes).toInt()
            is Held.Checking -> "Checking ${model.name}" to (100 * state.done / model.bytes).toInt()
            else -> "Downloading ${model.name}" to null
        }
    }

    private fun note(text: String, progress: Int?): Notification {
        val open = PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
        val stop = PendingIntent.getService(this, 1, Intent(this, WorkService::class.java).setAction(STOP), PendingIntent.FLAG_IMMUTABLE)
        return NotificationCompat.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.ic_notification).setContentTitle(text).setContentIntent(open)
            .setOngoing(true).setOnlyAlertOnce(true).setProgress(100, progress ?: 0, progress == null)
            .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)
            .addAction(0, "Stop", stop).build()
    }

    private fun finish() {
        ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    /** Android 15 and later end this kind of work after six hours a day. */
    override fun onTimeout(startId: Int, fgsType: Int) {
        app.stopAll()
        finish()
    }

    override fun onDestroy() {
        if (lock.isHeld) lock.release()
        scope.cancel()
        super.onDestroy()
    }

    companion object {
        private const val CHANNEL = "work"
        private const val NOTE = 1
        private const val STOP = "stop"
        private const val LONGEST = 6 * 60 * 60 * 1000L

        fun start(context: Context) = ContextCompat.startForegroundService(context, Intent(context, WorkService::class.java))
    }
}
