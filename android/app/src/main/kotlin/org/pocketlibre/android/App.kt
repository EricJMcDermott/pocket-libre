package org.pocketlibre.android

import android.app.Application
import android.content.Context
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.ProcessLifecycleOwner
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import org.pocketlibre.android.ai.Assistant
import org.pocketlibre.android.ai.AutoSummaries
import org.pocketlibre.android.ai.MacSummaries
import org.pocketlibre.android.asr.MediaDecoder
import org.pocketlibre.android.asr.ModelSource
import org.pocketlibre.android.asr.SherpaDiarizer
import org.pocketlibre.android.asr.WhisperEngine
import org.pocketlibre.android.data.AudioStore
import org.pocketlibre.android.data.Db
import org.pocketlibre.android.data.Importer
import org.pocketlibre.android.data.KeystoreVault
import org.pocketlibre.android.data.Library
import org.pocketlibre.android.data.ModelChoice
import org.pocketlibre.android.data.Prefs
import org.pocketlibre.android.desktop.DesktopSync
import org.pocketlibre.android.jobs.PhoneConditions
import org.pocketlibre.android.jobs.Processor
import org.pocketlibre.android.jobs.QuietService
import org.pocketlibre.android.jobs.RecorderService
import org.pocketlibre.android.jobs.TranscriptionService
import org.pocketlibre.android.playback.MediaPlayback
import org.pocketlibre.android.playback.Playback
import org.pocketlibre.android.recorder.AndroidRadio
import org.pocketlibre.android.recorder.Phase
import org.pocketlibre.android.recorder.Radio
import org.pocketlibre.android.recorder.RecorderManager
import org.pocketlibre.android.recorder.Removed
import org.pocketlibre.android.recorder.Trouble
import org.pocketlibre.android.ui.common.Words
import kotlinx.coroutines.flow.MutableSharedFlow
import org.pocketlibre.android.data.Added
import org.pocketlibre.android.data.ImportException
import android.net.Uri
import java.io.File

sealed interface Event {
    data class Message(val text: String, val action: String? = null, val run: suspend () -> Unit = {}) : Event
    data class Open(val recordingId: String) : Event
}

/** The app's parts, put together once. */
class Graph(val context: Context, val radio: Radio = AndroidRadio(context)) {
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default + CrashLog.handler)
    val vault = KeystoreVault()
    val prefs = Prefs(context, vault)
    val files = AudioStore(context)
    val library = Library(Db.open(context), files)
    val importer = Importer(library, files)
    val ownModel = File(files.models, "own.bin")

    val processor: Processor = Processor(
        scope, library, files, prefs, MediaDecoder(),
        engines = {
            val own = prefs.settings.value.model == ModelChoice.OWN && ownModel.exists()
            val source = if (own) ModelSource.OnDisk(ownModel) else ModelSource.Bundled(WhisperEngine.MODEL)
            WhisperEngine.open(context.assets, context.applicationInfo.nativeLibraryDir, source)
        },
        voices = SherpaDiarizer(context.assets),
        conditions = PhoneConditions(context),
        keepAlive = { QuietService.start(context, TranscriptionService::class.java) },
        onHeld = { sayHeld() },
        onTranscribed = { autoSummaries.transcribed(it) },
        onEnded = { autoSummaries.look() },
    )
    val playback: Playback = MediaPlayback(context, scope, files, library)
    val recorder = RecorderManager(
        scope, radio, library, files, importer, vault,
        onArrived = { processor.arrived(it) },
        onRemoved = ::report,
        keepAlive = { QuietService.start(context, RecorderService::class.java) },
    )
    val assistant = Assistant(scope, library, prefs)
    val desktop = DesktopSync(scope, library, files, prefs)
    val macSummaries = MacSummaries(scope, library, prefs::hub, onSettled = { autoSummaries.settled(it) })
    val autoSummaries: AutoSummaries = AutoSummaries(scope, library, prefs, macSummaries, desktop.status, assistant.summarizing)

    /** Short messages and places to go, for whichever screen is showing. */
    val events = MutableSharedFlow<Event>(extraBufferCapacity = 8)

    fun say(text: String, action: String? = null, run: suspend () -> Unit = {}) { events.tryEmit(Event.Message(text, action, run)) }

    /** The recording's own line in the list says so as well, for whoever comes back later. */
    fun sayHeld() = say("Android paused the transcription", "Go on") { processor.start() }

    private fun report(r: Removed) {
        val left = r.left.size
        val text = listOfNotNull(
            if (r.gone > 0) "${Words.count(r.gone, "recording")} deleted from your Pocket" else null,
            if (r.unsafe > 0) "${Words.count(r.unsafe, "recording")} kept there, because the copy on this phone isn't complete" else null,
            when {
                left == 0 -> null
                r.trouble == Trouble.NOT_FOUND -> "Your Pocket didn't answer, so ${Words.count(left, "recording")} may still be on it"
                else -> "${Words.count(left, "recording")} may still be on your Pocket"
            },
        ).joinToString(". ")
        if (left > 0) say(text, "Try again") { recorder.remove(r.left) } else say(text)
    }

    /** Copies the files in, one after the other, and opens a single one right away. */
    fun import(uris: List<Uri>) {
        scope.launch {
            var added = 0
            var known = 0
            var failure: String? = null
            for (uri in uris) {
                try {
                    val result = importer.fromUri(context.contentResolver, uri)
                    if (result is Added.New) added++ else known++
                    library.dao.recording(result.id)?.let { r ->
                        if (result is Added.New) processor.arrived(r)
                        if (uris.size == 1) events.emit(Event.Open(r.id))
                    }
                } catch (e: ImportException) {
                    failure = e.message
                }
            }
            when {
                failure != null -> say(if (uris.size == 1) failure else "$added of ${uris.size} files were added. $failure")
                known > 0 && uris.size == 1 -> say("This one was already here.")
                known > 0 -> say("$added added, $known already here.")
            }
        }
    }

    private var lastLook = 0L

    /** The app came to the front: finish what was interrupted and see what is new. */
    fun resume() {
        scope.launch {
            importer.recover().forEach { id -> library.dao.recording(id)?.let { processor.arrived(it) } }
            processor.start()
            val s = prefs.settings.value
            if (library.dao.recorder()?.confirmed == true && radio.obstacle() == null) {
                val now = System.currentTimeMillis()
                // Coming back from a file picker or a permission question is not a new visit.
                if (s.fetchOnOpen && now - lastLook > 60_000) { lastLook = now; recorder.sync(byUser = false) } else if (s.fetchInBackground) recorder.watch()
            }
        }
        desktop.start()
    }

    fun leave() {
        desktop.stop()
        scope.launch {
            if (prefs.settings.value.fetchInBackground && recorder.state.value.phase == Phase.IDLE && library.dao.recorder()?.confirmed == true) recorder.watch()
        }
    }
}

class PocketApp : Application() {
    val graph: Graph by lazy { Graph(this) }

    override fun onCreate() {
        super.onCreate()
        CrashLog.install(this)
        graph.scope.launch(Dispatchers.IO) { CrashLog.collect(this@PocketApp) }
        ProcessLifecycleOwner.get().lifecycle.addObserver(object : DefaultLifecycleObserver {
            override fun onStart(owner: LifecycleOwner) = graph.resume()
            override fun onStop(owner: LifecycleOwner) = graph.leave()
        })
    }
}
