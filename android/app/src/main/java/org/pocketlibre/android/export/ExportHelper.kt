package org.pocketlibre.android.export

import android.content.Context
import android.content.Intent
import androidx.core.content.FileProvider
import org.pocketlibre.android.data.db.NoteEntity
import org.pocketlibre.android.data.db.RecordingEntity
import org.pocketlibre.android.data.db.SegmentEntity
import org.pocketlibre.android.data.db.SpeakerEntity
import org.pocketlibre.android.util.TimeFormat
import java.io.File
import java.util.concurrent.TimeUnit

object ExportHelper {
    fun shareOriginalAudio(context: Context, recording: RecordingEntity) {
        val file = File(recording.filePath)
        val uri = FileProvider.getUriForFile(context, "${context.packageName}.files", file)
        val intent = Intent(Intent.ACTION_SEND).apply {
            type = "audio/mpeg"
            putExtra(Intent.EXTRA_STREAM, uri)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        context.startActivity(Intent.createChooser(intent, "Export audio"))
    }

    fun shareText(context: Context, recording: RecordingEntity, segments: List<SegmentEntity>, speakers: List<SpeakerEntity>) {
        val body = buildTxt(recording, segments, speakers)
        shareTemp(context, "${safeName(recording)}.txt", body, "text/plain")
    }

    fun shareMarkdown(
        context: Context,
        recording: RecordingEntity,
        segments: List<SegmentEntity>,
        speakers: List<SpeakerEntity>,
        notes: List<NoteEntity>,
    ) {
        val body = buildMarkdown(recording, segments, speakers, notes)
        shareTemp(context, "${safeName(recording)}.md", body, "text/markdown")
    }

    fun shareSrt(context: Context, recording: RecordingEntity, segments: List<SegmentEntity>) {
        val body = buildSrt(segments)
        shareTemp(context, "${safeName(recording)}.srt", body, "application/x-subrip")
    }

    fun buildTxt(
        recording: RecordingEntity,
        segments: List<SegmentEntity>,
        speakers: List<SpeakerEntity>,
    ): String = buildString {
        appendLine(recording.title)
        appendLine(TimeFormat.fullLabel(recording.createdAt))
        appendLine(TimeFormat.duration(recording.durationMs))
        appendLine()
        val labels = speakers.associate { it.id to it.label }
        var lastSpeaker: String? = null
        for (s in segments) {
            val sp = s.speakerId?.let { labels[it] }
            if (sp != null && sp != lastSpeaker) {
                appendLine()
                appendLine("[$sp]")
                lastSpeaker = sp
            }
            appendLine("${formatTs(s.startMs)}  ${s.text}")
        }
    }

    fun buildMarkdown(
        recording: RecordingEntity,
        segments: List<SegmentEntity>,
        speakers: List<SpeakerEntity>,
        notes: List<NoteEntity>,
    ): String = buildString {
        appendLine("# ${recording.title}")
        appendLine()
        appendLine("- Date: ${TimeFormat.fullLabel(recording.createdAt)}")
        appendLine("- Duration: ${TimeFormat.duration(recording.durationMs)}")
        appendLine()
        val personal = notes.firstOrNull { it.kind == "personal" }
        if (personal != null && personal.body.isNotBlank()) {
            appendLine("## Notes")
            appendLine()
            appendLine(personal.body)
            appendLine()
        }
        for (kind in listOf("recap", "decisions", "questions", "actions")) {
            val n = notes.firstOrNull { it.kind == kind } ?: continue
            if (n.body.isBlank()) continue
            appendLine("## ${kind.replaceFirstChar { it.uppercase() }}")
            appendLine()
            appendLine(n.body)
            appendLine()
        }
        appendLine("## Transcript")
        appendLine()
        append(buildTxt(recording, segments, speakers))
    }

    fun buildSrt(segments: List<SegmentEntity>): String = buildString {
        segments.forEachIndexed { index, s ->
            appendLine(index + 1)
            appendLine("${srtTime(s.startMs)} --> ${srtTime(s.endMs)}")
            appendLine(s.text)
            appendLine()
        }
    }

    private fun shareTemp(context: Context, name: String, body: String, mime: String) {
        val dir = File(context.cacheDir, "share").also { it.mkdirs() }
        val file = File(dir, name)
        file.writeText(body)
        val uri = FileProvider.getUriForFile(context, "${context.packageName}.files", file)
        val intent = Intent(Intent.ACTION_SEND).apply {
            type = mime
            putExtra(Intent.EXTRA_STREAM, uri)
            putExtra(Intent.EXTRA_SUBJECT, name)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        context.startActivity(Intent.createChooser(intent, "Export"))
    }

    private fun safeName(recording: RecordingEntity): String =
        recording.title.replace(Regex("[^A-Za-z0-9._-]+"), "_").take(60)

    private fun formatTs(ms: Long): String = TimeFormat.duration(ms)

    private fun srtTime(ms: Long): String {
        val h = TimeUnit.MILLISECONDS.toHours(ms)
        val m = TimeUnit.MILLISECONDS.toMinutes(ms) % 60
        val s = TimeUnit.MILLISECONDS.toSeconds(ms) % 60
        val millis = ms % 1000
        return "%02d:%02d:%02d,%03d".format(h, m, s, millis)
    }
}
