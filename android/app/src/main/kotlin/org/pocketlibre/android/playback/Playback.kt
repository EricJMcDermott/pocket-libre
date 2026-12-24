package org.pocketlibre.android.playback

import android.app.PendingIntent
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Looper
import androidx.annotation.OptIn
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DefaultDataSource
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.ProgressiveMediaSource
import androidx.media3.extractor.DefaultExtractorsFactory
import androidx.media3.extractor.mp3.Mp3Extractor
import androidx.media3.session.MediaController
import androidx.media3.session.MediaSession
import androidx.media3.session.MediaSessionService
import androidx.media3.session.SessionToken
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import org.pocketlibre.android.MainActivity
import org.pocketlibre.android.data.AudioStore
import org.pocketlibre.android.data.Library
import org.pocketlibre.android.data.Recording

data class PlaybackState(
    val recordingId: String? = null,
    val title: String = "",
    val playing: Boolean = false,
    val positionMs: Long = 0,
    val durationMs: Long = 0,
    val speed: Float = 1f,
    val error: Boolean = false,
)

/** Keeps playing with the screen off, with controls on the lock screen. */
class PlaybackService : MediaSessionService() {
    private var session: MediaSession? = null

    @OptIn(UnstableApi::class)
    override fun onCreate() {
        super.onCreate()
        // Seeking by average bitrate can miss by many seconds; indexing the
        // frames makes "open at this sentence" land on the sentence.
        val extractors = DefaultExtractorsFactory().setMp3ExtractorFlags(Mp3Extractor.FLAG_ENABLE_INDEX_SEEKING)
        val player = ExoPlayer.Builder(this, ProgressiveMediaSource.Factory(DefaultDataSource.Factory(this), extractors))
            .setAudioAttributes(AudioAttributes.Builder().setUsage(C.USAGE_MEDIA).setContentType(C.AUDIO_CONTENT_TYPE_SPEECH).build(), true)
            .setHandleAudioBecomingNoisy(true)
            .setWakeMode(C.WAKE_MODE_LOCAL)
            .setSeekBackIncrementMs(10_000)
            .setSeekForwardIncrementMs(10_000)
            .build()
        val open = PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
        session = MediaSession.Builder(this, player).setSessionActivity(open).build()
    }

    @OptIn(UnstableApi::class)
    override fun onGetSession(info: MediaSession.ControllerInfo) =
        // Other apps may control playback through the system; they can't connect to browse.
        session.takeIf { info.packageName == packageName || info.isTrusted }

    override fun onTaskRemoved(rootIntent: Intent?) {
        val player = session?.player
        if (player == null || !player.playWhenReady || player.mediaItemCount == 0) stopSelf()
    }

    override fun onDestroy() {
        session?.run {
            player.release()
            release()
        }
        session = null
        super.onDestroy()
    }
}

interface Playback {
    val state: StateFlow<PlaybackState>
    fun toggle(recording: Recording)
    fun seek(recording: Recording, ms: Long, play: Boolean)
    fun skip(ms: Long)
    fun setSpeed(speed: Float)
    fun stop(recordingId: String? = null)
}

/** The app's side of [PlaybackService]. Media3 throws when it is called from any thread but the main one. */
class MediaPlayback(private val context: Context, private val scope: CoroutineScope, private val files: AudioStore, private val library: Library) : Playback {
    private val current = MutableStateFlow(PlaybackState())
    override val state: StateFlow<PlaybackState> = current.asStateFlow()
    private var controller: MediaController? = null
    private var waiting: MutableList<(MediaController) -> Unit>? = null
    private var ticker: Job? = null

    private fun withController(block: (MediaController) -> Unit) = onMain { connected(block) }

    private fun onMain(block: () -> Unit) { if (Looper.myLooper() == Looper.getMainLooper()) block() else context.mainExecutor.execute(block) }

    private fun connected(block: (MediaController) -> Unit) {
        controller?.let { return block(it) }
        waiting?.let { it += block; return }
        waiting = mutableListOf(block)
        val future = MediaController.Builder(context, SessionToken(context, ComponentName(context, PlaybackService::class.java))).setListener(object : MediaController.Listener {
            // Android stopped the service. The next tap connects again instead of talking to nobody.
            override fun onDisconnected(gone: MediaController) { if (controller === gone) controller = null }
        }).buildAsync()
        future.addListener({
            val queued = waiting.orEmpty()
            waiting = null
            val c = runCatching { future.get() }.getOrNull()
            if (c == null) {
                current.value = current.value.copy(error = true)
            } else {
                controller = c
                c.addListener(listener)
                queued.forEach { it(c) }
            }
        }, context.mainExecutor)
    }

    private val listener = object : Player.Listener {
        override fun onEvents(player: Player, events: Player.Events) {
            publish()
            if (events.contains(Player.EVENT_IS_PLAYING_CHANGED)) tick(player.isPlaying)
        }

        override fun onPlayerError(error: PlaybackException) {
            current.value = current.value.copy(error = true, playing = false)
        }
    }

    private fun publish() {
        val c = controller ?: return
        val item = c.currentMediaItem
        if (item == null) {
            current.value = PlaybackState(speed = current.value.speed)
            return
        }
        current.value = PlaybackState(
            recordingId = item.mediaId,
            title = item.mediaMetadata.title?.toString().orEmpty(),
            playing = c.isPlaying || (c.playWhenReady && c.playbackState == Player.STATE_BUFFERING),
            positionMs = c.currentPosition.coerceAtLeast(0),
            durationMs = c.duration.takeIf { it > 0 } ?: current.value.durationMs,
            speed = c.playbackParameters.speed,
            error = c.playerError != null,
        )
    }

    private fun tick(playing: Boolean) {
        ticker?.cancel()
        if (!playing) {
            remember()
            return
        }
        ticker = scope.launch(Dispatchers.Main) {
            var n = 0
            while (true) {
                publish()
                if (++n % 50 == 0) remember()
                delay(100)
            }
        }
    }

    private fun remember() {
        val s = current.value
        val id = s.recordingId ?: return
        val at = if (s.durationMs > 0 && s.positionMs > s.durationMs - 1_500) 0 else s.positionMs
        scope.launch(Dispatchers.IO) { library.dao.setPosition(id, at) }
    }

    private fun load(c: MediaController, recording: Recording, at: Long) {
        val item = MediaItem.Builder()
            .setMediaId(recording.id)
            .setUri(Uri.fromFile(files.audioFile(recording)))
            .setRequestMetadata(MediaItem.RequestMetadata.Builder().setMediaUri(Uri.fromFile(files.audioFile(recording))).build())
            .setMediaMetadata(MediaMetadata.Builder().setTitle(recording.title).setArtist("Pochette").build())
            .build()
        c.setMediaItem(item, at)
        c.prepare()
    }

    override fun toggle(recording: Recording) = withController { c ->
        if (c.currentMediaItem?.mediaId != recording.id) {
            remember()
            load(c, recording, recording.positionMs)
            c.play()
        } else if (c.isPlaying) {
            c.pause()
        } else {
            if (c.playerError != null) c.prepare()
            if (c.playbackState == Player.STATE_ENDED) c.seekTo(0)
            c.play()
        }
    }

    override fun seek(recording: Recording, ms: Long, play: Boolean) = withController { c ->
        val at = ms.coerceIn(0, recording.durationMs)
        if (c.currentMediaItem?.mediaId != recording.id) {
            remember()
            load(c, recording, at)
        } else {
            c.seekTo(at)
        }
        if (play) c.play()
        publish()
        if (!play) remember()
    }

    override fun skip(ms: Long) = withController { c ->
        c.seekTo((c.currentPosition + ms).coerceIn(0, c.duration.coerceAtLeast(0)))
        publish()
    }

    override fun setSpeed(speed: Float) {
        current.value = current.value.copy(speed = speed)
        withController { it.setPlaybackSpeed(speed) }
    }

    override fun stop(recordingId: String?) = onMain {
        val c = controller ?: return@onMain
        if (recordingId != null && c.currentMediaItem?.mediaId != recordingId) return@onMain
        remember()
        c.stop()
        c.clearMediaItems()
        publish()
    }
}
