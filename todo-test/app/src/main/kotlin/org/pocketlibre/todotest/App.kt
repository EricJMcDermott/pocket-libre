package org.pocketlibre.todotest

import android.app.ActivityManager
import android.app.Application
import android.content.Intent
import android.os.BatteryManager
import android.os.Build
import androidx.core.content.FileProvider
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import okhttp3.OkHttpClient
import org.pocketlibre.todotest.core.Device
import org.pocketlibre.todotest.core.ModelSpec
import org.pocketlibre.todotest.core.Models
import org.pocketlibre.todotest.core.Report
import org.pocketlibre.todotest.data.Desk
import org.pocketlibre.todotest.data.Samples
import org.pocketlibre.todotest.models.Downloads
import org.pocketlibre.todotest.run.ProcessLink
import org.pocketlibre.todotest.run.Runner
import org.pocketlibre.todotest.run.Wanted
import org.pocketlibre.todotest.run.WorkService
import java.io.File
import java.time.LocalDate
import java.util.concurrent.TimeUnit

/** Everything is created on first use, because this class also starts in the model's process, which needs none of it. */
class App : Application() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    val desk by lazy {
        Desk(File(noBackupFilesDir, "book.json"), scope).also { desk ->
            if (desk.book.value.transcripts.none { it.practice }) desk.change { it.copy(transcripts = Samples.read(assets) + it.transcripts) }
        }
    }

    val downloads by lazy {
        val client = OkHttpClient.Builder().connectTimeout(20, TimeUnit.SECONDS).readTimeout(30, TimeUnit.SECONDS).build()
        Downloads(Models.all, File(noBackupFilesDir, "models"), File(noBackupFilesDir, "prepared"), client, scope)
    }

    val runner by lazy {
        Runner(
            desk, scope,
            open = { ProcessLink(this, { downloads.file(it).path }, { downloads.cache(it).path }) },
            battery = { getSystemService(BatteryManager::class.java).getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY).takeIf { it in 0..100 } },
        ).also { runner ->
            scope.launch { runner.going.collect { if (it == null) downloads.refresh() } }
        }
    }

    fun download(model: ModelSpec) {
        downloads.start(model)
        WorkService.start(this)
    }

    fun run(wanted: List<Wanted>) {
        runner.ask(wanted)
        WorkService.start(this)
    }

    /** The files of a model that is being used stay until it has let go of them. */
    fun delete(model: ModelSpec) {
        scope.launch {
            if (runner.going.value?.wanted?.model == model.id || runner.waiting.value.any { it.model == model.id }) {
                runner.stop()
                runner.going.map { it == null }.first { it }
            }
            downloads.delete(model)
        }
    }

    fun stopAll() {
        runner.stop()
        Models.all.forEach(downloads::pause)
    }

    fun share(withText: Boolean): Intent {
        val memory = ActivityManager.MemoryInfo().also(getSystemService(ActivityManager::class.java)::getMemoryInfo)
        val device = Device("${Build.MANUFACTURER} ${Build.MODEL}", Build.VERSION.RELEASE, (memory.totalMem / (1024 * 1024)).toInt(), BuildConfig.VERSION_NAME, BuildConfig.RUNTIME)
        val folder = File(cacheDir, "results").apply { deleteRecursively(); mkdirs() }
        val file = File(folder, "todo-test-${LocalDate.now()}${if (withText) "-with-text" else ""}.txt")
        file.writeText(Report.write(desk.book.value, device, withText))
        val uri = FileProvider.getUriForFile(this, "$packageName.share", file)
        val send = Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_STREAM, uri).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        send.clipData = android.content.ClipData.newRawUri(null, uri)
        return Intent.createChooser(send, null)
    }
}
