package org.pocketlibre.android

import android.app.ActivityManager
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
import org.pocketlibre.android.recorder.Radio
import org.pocketlibre.android.recorder.RecorderManager
import java.io.File

/** The app's parts, put together once. */
class Graph(val context: Context, val radio: Radio = AndroidRadio(context)) {
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    val vault = KeystoreVault()
    val prefs = Prefs(context, vault)
    val files = AudioStore(context)
    val library = Library(Db.open(context), files)
    val importer = Importer(library, files)
    val ownModel = File(files.models, "own.bin")

    /** Below this the accurate model would push other apps out of memory, or be stopped itself. */
    val smallPhone: Boolean = ActivityManager.MemoryInfo().also { context.getSystemService(ActivityManager::class.java).getMemoryInfo(it) }.totalMem < 3_500_000_000

    val processor = Processor(
        scope, library, files, prefs, MediaDecoder(),
        engines = {
            val source = when (prefs.settings.value.model) {
                ModelChoice.OWN -> if (ownModel.exists()) ModelSource.OnDisk(ownModel) else ModelSource.Bundled(WhisperEngine.ACCURATE)
                ModelChoice.FAST -> ModelSource.Bundled(WhisperEngine.FAST)
                ModelChoice.ACCURATE -> ModelSource.Bundled(if (smallPhone) WhisperEngine.FAST else WhisperEngine.ACCURATE)
            }
            WhisperEngine.open(context.assets, context.applicationInfo.nativeLibraryDir, source)
        },
        voices = SherpaDiarizer(context.assets),
        conditions = PhoneConditions(context),
        keepAlive = { QuietService.start(context, TranscriptionService::class.java) },
    )
    val playback: Playback = MediaPlayback(context, scope, files, library)
    val recorder = RecorderManager(
        scope, radio, library, files, importer, vault,
        onArrived = { processor.arrived(it) },
        keepAlive = { QuietService.start(context, RecorderService::class.java) },
    )
    val assistant = Assistant(scope, library, prefs)
    val desktop = DesktopSync(scope, library, files, prefs)

    /** The app came to the front: finish what was interrupted and see what is new. */
    fun resume() {
        scope.launch {
            importer.recover().forEach { id -> library.dao.recording(id)?.let { processor.arrived(it) } }
            processor.start()
            val s = prefs.settings.value
            if (library.dao.recorder()?.confirmed == true && radio.obstacle() == null) {
                if (s.fetchOnOpen) recorder.sync() else if (s.fetchInBackground) recorder.watch()
            }
        }
        desktop.start()
    }

    fun leave() {
        desktop.stop()
        scope.launch {
            if (prefs.settings.value.fetchInBackground && !recorder.state.value.busy && library.dao.recorder()?.confirmed == true) recorder.watch()
        }
    }
}

class PocketApp : Application() {
    val graph: Graph by lazy { Graph(this) }

    override fun onCreate() {
        super.onCreate()
        ProcessLifecycleOwner.get().lifecycle.addObserver(object : DefaultLifecycleObserver {
            override fun onStart(owner: LifecycleOwner) = graph.resume()
            override fun onStop(owner: LifecycleOwner) = graph.leave()
        })
    }
}
