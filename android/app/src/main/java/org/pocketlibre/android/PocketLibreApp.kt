package org.pocketlibre.android

import android.app.Application
import android.app.NotificationChannel
import android.app.NotificationManager
import org.pocketlibre.android.data.db.AppDatabase
import org.pocketlibre.android.data.prefs.PreferencesRepository
import org.pocketlibre.android.data.prefs.SecureSettings
import org.pocketlibre.android.data.repo.RecordingRepository
import org.pocketlibre.android.player.PlayerController
import org.pocketlibre.android.transcribe.ProcessingScheduler
import org.pocketlibre.android.transcribe.WhisperNative

class PocketLibreApp : Application() {
    lateinit var database: AppDatabase
        private set
    lateinit var recordings: RecordingRepository
        private set
    lateinit var prefs: PreferencesRepository
        private set
    lateinit var secureSettings: SecureSettings
        private set
    lateinit var player: PlayerController
        private set
    lateinit var processing: ProcessingScheduler
        private set

    override fun onCreate() {
        super.onCreate()
        instance = this
        database = AppDatabase.get(this)
        prefs = PreferencesRepository(this)
        secureSettings = SecureSettings(this)
        recordings = RecordingRepository(this, database)
        player = PlayerController(this)
        processing = ProcessingScheduler(this, database, recordings, prefs)
        ensureNotificationChannel()
        WhisperNative.ensureLoaded()
    }

    private fun ensureNotificationChannel() {
        val mgr = getSystemService(NotificationManager::class.java)
        mgr.createNotificationChannel(
            NotificationChannel(
                SYNC_CHANNEL_ID,
                getString(R.string.sync_notification_title),
                NotificationManager.IMPORTANCE_LOW,
            ),
        )
    }

    companion object {
        const val SYNC_CHANNEL_ID = "pocket_libre_sync"
        lateinit var instance: PocketLibreApp
            private set
    }
}
