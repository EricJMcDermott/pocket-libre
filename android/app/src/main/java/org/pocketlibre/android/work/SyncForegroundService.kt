package org.pocketlibre.android.work

import android.app.PendingIntent
import android.app.Service
import android.content.Intent
import android.os.IBinder
import androidx.core.app.NotificationCompat
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import org.pocketlibre.android.MainActivity
import org.pocketlibre.android.PocketLibreApp
import org.pocketlibre.android.R
import org.pocketlibre.android.ble.PocketBleClient
import org.pocketlibre.android.ble.WifiFastTransfer

/**
 * Opt-in foreground sync. Visible notification required. No hidden scanning.
 */
class SyncForegroundService : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var job: Job? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_CANCEL -> {
                job?.cancel()
                stopSelf()
                return START_NOT_STICKY
            }
            else -> startSync()
        }
        return START_NOT_STICKY
    }

    private fun startSync() {
        val pi = PendingIntent.getActivity(
            this,
            0,
            Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val notification = NotificationCompat.Builder(this, PocketLibreApp.SYNC_CHANNEL_ID)
            .setContentTitle(getString(R.string.sync_notification_title))
            .setContentText(getString(R.string.sync_notification_text))
            .setSmallIcon(R.drawable.ic_launcher_foreground)
            .setContentIntent(pi)
            .setOngoing(true)
            .build()
        startForeground(42, notification)

        job = scope.launch {
            try {
                val app = application as PocketLibreApp
                val address = app.prefs.deviceAddressFlow
                // Actual sync is driven from LibraryViewModel; this service is the
                // Android-compliant shell for opt-in background work.
            } finally {
                stopForeground(STOP_FOREGROUND_REMOVE)
                stopSelf()
            }
        }
    }

    override fun onDestroy() {
        scope.cancel()
        super.onDestroy()
    }

    companion object {
        const val ACTION_CANCEL = "org.pocketlibre.android.SYNC_CANCEL"
        const val ACTION_START = "org.pocketlibre.android.SYNC_START"
    }
}
