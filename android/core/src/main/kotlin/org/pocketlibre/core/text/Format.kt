package org.pocketlibre.core.text

object Clock {
    /** `4:05`, `1:02:09`. */
    fun short(ms: Long): String {
        val s = (ms / 1000).coerceAtLeast(0)
        val h = s / 3600
        val m = s % 3600 / 60
        return if (h > 0) "%d:%02d:%02d".format(java.util.Locale.ROOT, h, m, s % 60) else "%d:%02d".format(java.util.Locale.ROOT, m, s % 60)
    }

    /** `00:01:02,345`, as SubRip wants it. */
    fun srt(ms: Long): String {
        val t = ms.coerceAtLeast(0)
        return "%02d:%02d:%02d,%03d".format(java.util.Locale.ROOT, t / 3_600_000, t / 60_000 % 60, t / 1000 % 60, t % 1000)
    }
}

data class ExportLine(val startMs: Long, val endMs: Long, val speaker: String?, val text: String)
data class ExportBookmark(val timeMs: Long, val label: String)
data class ExportTask(val text: String, val done: Boolean, val timeMs: Long?)
data class ExportSummary(
    val recap: String,
    val decisions: List<String>,
    val questions: List<String>,
    val actions: List<String>,
    val model: String,
    val outdated: Boolean,
)

data class ExportDocument(
    val title: String,
    val dateLine: String,
    val durationMs: Long,
    val notes: String,
    val bookmarks: List<ExportBookmark>,
    val tasks: List<ExportTask>,
    val summary: ExportSummary?,
    val lines: List<ExportLine>,
)

object Exporter {
    fun transcriptText(doc: ExportDocument): String = buildString {
        appendLine(doc.title)
        appendLine("${doc.dateLine} · ${Clock.short(doc.durationMs)}")
        var speaker: String? = null
        for (line in doc.lines) {
            if (line.speaker != speaker || isEmpty()) {
                speaker = line.speaker
                appendLine()
                if (speaker != null) appendLine(speaker)
            }
            appendLine("[${Clock.short(line.startMs)}] ${line.text}")
        }
    }

    fun markdown(doc: ExportDocument): String = buildString {
        appendLine("# ${doc.title}")
        appendLine()
        appendLine("${doc.dateLine} · ${Clock.short(doc.durationMs)}")
        if (doc.notes.isNotBlank()) {
            appendLine("\n## Notes\n")
            appendLine(doc.notes.trim())
        }
        if (doc.tasks.isNotEmpty()) {
            appendLine("\n## Tasks\n")
            doc.tasks.forEach { t ->
                appendLine("- [${if (t.done) "x" else " "}] ${t.text}" + (t.timeMs?.let { " (${Clock.short(it)})" } ?: ""))
            }
        }
        if (doc.bookmarks.isNotEmpty()) {
            appendLine("\n## Bookmarks\n")
            doc.bookmarks.forEach { appendLine("- ${Clock.short(it.timeMs)} ${it.label}".trimEnd()) }
        }
        doc.summary?.let { s ->
            appendLine("\n## Summary (written by ${s.model}${if (s.outdated) ", from an earlier transcript" else ""})\n")
            appendLine(s.recap.trim())
            section("Decisions", s.decisions)
            section("Open questions", s.questions)
            section("Suggested actions", s.actions)
        }
        if (doc.lines.isNotEmpty()) {
            appendLine("\n## Transcript")
            var speaker: String? = "\u0000"
            for (line in doc.lines) {
                if (line.speaker != speaker) {
                    speaker = line.speaker
                    appendLine()
                    appendLine("**${speaker ?: "Speaker unknown"}** · ${Clock.short(line.startMs)}")
                    appendLine()
                }
                appendLine(line.text)
            }
        }
    }

    private fun StringBuilder.section(title: String, items: List<String>) {
        if (items.isEmpty()) return
        appendLine("\n### $title\n")
        items.forEach { appendLine("- $it") }
    }

    fun srt(doc: ExportDocument): String = buildString {
        doc.lines.forEachIndexed { i, line ->
            appendLine(i + 1)
            appendLine("${Clock.srt(line.startMs)} --> ${Clock.srt(maxOf(line.endMs, line.startMs + 1))}")
            appendLine(if (line.speaker != null) "${line.speaker}: ${line.text}" else line.text)
            appendLine()
        }
    }

    /** A title turned into a file name that every system accepts. */
    fun fileName(title: String, extension: String): String {
        val clean = title.map { if (it.isLetterOrDigit() || it in " -_.,()") it else ' ' }.joinToString("")
            .replace(Regex("\\s+"), " ").trim().trim('.').take(80).ifEmpty { "Recording" }
        return "$clean.$extension"
    }
}

object SearchQuery {
    /** User text as an FTS4 query: every word must match, the last one by prefix. Null if there is nothing to look for. */
    fun toFts(input: String): String? {
        val words = input.split(Regex("[^\\p{L}\\p{N}]+")).filter { it.isNotBlank() }
        if (words.isEmpty()) return null
        return words.joinToString(" ") { "$it*" }
    }

    /** Question words carry no evidence; the rest find passages, any of them. */
    fun keywords(question: String): List<String> = question.lowercase()
        .split(Regex("[^\\p{L}\\p{N}]+"))
        .filter { it.length > 2 && it !in STOP }
        .distinct()

    fun toFtsAny(question: String): String? = keywords(question).takeIf { it.isNotEmpty() }?.joinToString(" OR ") { "$it*" }

    private val STOP = (
        "the and for with that this what when where which who whom how did does was were are our you your about have has had " +
            "they them their from into will would could should can not but any all been being than then there here just also " +
            "der die das und ist war sind was wer wie wann wo welche haben hat wir ihr sie ich nicht ein eine einen mit von für über auf dem den des " +
            "che chi cosa come quando dove quale abbiamo hanno sono era per con del della dei delle una uno non gli nel nella sul sulla"
        ).split(" ").toSet()
}
