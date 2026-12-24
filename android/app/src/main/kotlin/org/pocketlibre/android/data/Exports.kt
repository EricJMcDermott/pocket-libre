package org.pocketlibre.android.data

import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.core.content.FileProvider
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.pocketlibre.android.ui.common.Words
import org.pocketlibre.core.text.ExportBookmark
import org.pocketlibre.core.text.ExportDocument
import org.pocketlibre.core.text.ExportLine
import org.pocketlibre.core.text.ExportSummary
import org.pocketlibre.core.text.ExportTask
import org.pocketlibre.core.text.Exporter
import java.io.File
import java.io.IOException

enum class ExportKind { AUDIO, TEXT, NOTES, SUBTITLES }

data class Export(val name: String, val mime: String, val write: (java.io.OutputStream) -> Unit)

/** Turns one recording into a file for somewhere else. */
class Exports(private val context: Context, private val library: Library) {
    suspend fun make(id: String, kind: ExportKind): Export {
        val dao = library.dao
        val r = dao.recording(id) ?: throw IOException("This recording is gone.")
        if (kind == ExportKind.AUDIO) {
            val file = library.files.audioFile(r)
            return Export(Exporter.fileName(r.title, file.extension), r.mime) { out -> file.inputStream().use { it.copyTo(out) } }
        }
        val names = dao.speakers(id).associate { it.id to it.display }
        val summary = dao.summary(id)
        fun texts(json: String) = SummaryWire.lines(json).map { it.text }
        val doc = ExportDocument(
            r.title, Words.full(r.startedAt), r.durationMs, r.note,
            dao.bookmarks(id).map { ExportBookmark(it.timeMs, it.label) },
            dao.tasksOf(id).map { ExportTask(it.text, it.done, it.timeMs) },
            summary?.let { ExportSummary(it.recap, texts(it.decisions), texts(it.questions), texts(it.actions), it.model, it.revision != r.revision) },
            dao.segments(id, r.revision).map { ExportLine(it.startMs, it.endMs, it.speakerId?.let(names::get), it.text) },
        )
        val (extension, mime, text) = when (kind) {
            ExportKind.TEXT -> Triple("txt", "text/plain", Exporter.transcriptText(doc))
            ExportKind.SUBTITLES -> Triple("srt", "application/x-subrip", Exporter.srt(doc))
            else -> Triple("md", "text/markdown", Exporter.markdown(doc))
        }
        return Export(Exporter.fileName(r.title, extension), mime) { it.write(text.toByteArray()) }
    }

    suspend fun save(export: Export, target: Uri) = withContext(Dispatchers.IO) {
        (context.contentResolver.openOutputStream(target, "wt") ?: throw IOException("The folder can't be written to.")).use(export.write)
    }

    /** The receiving app may read this one file, and only for as long as it is open. */
    suspend fun share(export: Export): Intent = withContext(Dispatchers.IO) {
        val folder = File(context.cacheDir, "share").apply { mkdirs() }
        val old = System.currentTimeMillis() - 3_600_000
        folder.listFiles()?.filter { it.lastModified() < old }?.forEach { it.deleteRecursively() }
        val file = File(File(folder, Library.newId()).apply { mkdirs() }, export.name)
        file.outputStream().use(export.write)
        val uri = FileProvider.getUriForFile(context, "${context.packageName}.share", file)
        Intent.createChooser(
            Intent(Intent.ACTION_SEND).setType(export.mime).putExtra(Intent.EXTRA_STREAM, uri).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                .apply { clipData = android.content.ClipData.newRawUri(export.name, uri) },
            null,
        )
    }
}
