package org.pocketlibre.todotest.core

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlin.math.roundToInt

@Serializable
data class Device(val phone: String, val android: String, val memoryMb: Int, val app: String, val runtime: String)

/**
 * The file a person sends on. Titles, lines, to-dos and the models' own words all come out of private recordings, so
 * they are only in it when [withText] was chosen.
 */
object Report {
    @Serializable
    private data class TranscriptRow(
        val transcript: Int, val language: Language, val lines: Int, val checked: Boolean, val todos: Int,
        val title: String? = null, val text: List<Line>? = null, val truths: List<Truth>? = null,
    )

    @Serializable
    private data class SuggestionRow(val line: Int, val verdict: Verdict?, val todo: Int?, val task: String? = null)

    @Serializable
    private data class RunRow(
        val transcript: Int, val model: String, val chip: Chip, val complete: Boolean, val stopped: Boolean, val loadMs: Long?, val parts: List<PartResult>,
        val suggestions: List<SuggestionRow>, val failures: List<Failure>, val vitals: Vitals, val batteryBefore: Int?, val batteryAfter: Int?,
        val prompt: Int, val saidDone: List<SuggestionRow>, val repeat: Repeat?,
    )

    @Serializable
    private data class Data(val device: Device, val prompt: Int, val withText: Boolean, val scores: List<Score>, val transcripts: List<TranscriptRow>, val runs: List<RunRow>)

    private val json = Json { prettyPrint = true; explicitNulls = false; encodeDefaults = true }

    fun write(book: Book, device: Device, withText: Boolean): String {
        val transcripts = book.transcripts.filterNot { it.practice }
        val numbers = transcripts.withIndex().associate { (index, it) -> it.id to index + 1 }
        val scores = Scores.of(book).map { score -> score.copy(failures = score.failures.map { it.clean(withText) }) }
        val data = Data(
            device, Prompt.VERSION, withText, scores,
            transcripts.map {
                TranscriptRow(
                    numbers.getValue(it.id), it.language, it.lines.size, it.checked, it.truths.size,
                    it.title.takeIf { withText }, it.lines.takeIf { withText }, it.truths.takeIf { withText },
                )
            },
            book.runs.filter { it.transcript in numbers }.map { run ->
                val truths = transcripts.first { it.id == run.transcript }.truths.map { it.id }
                fun row(s: Suggestion) = SuggestionRow(s.line, s.verdict, truths.indexOf(s.truth).takeIf { it >= 0 }?.plus(1), s.task.takeIf { withText })
                RunRow(
                    numbers.getValue(run.transcript), run.model, run.chip, run.complete, run.stopped, run.loadMilliseconds,
                    run.parts.map { if (withText) it else it.copy(raw = "") },
                    run.suggestions.map(::row),
                    run.failures.map { it.clean(withText) }, run.vitals, run.batteryBefore, run.batteryAfter,
                    run.prompt, run.done.orEmpty().map(::row), run.repeat?.let { r -> r.copy(raw = r.raw.takeIf { withText }.orEmpty(), failure = r.failure?.clean(withText)) },
                )
            },
        )
        return buildString {
            appendLine("To-do test on ${device.phone}, Android ${device.android}, ${device.memoryMb} MB, app ${device.app}, ${device.runtime}, prompt ${Prompt.VERSION}")
            appendLine(if (withText) "Includes transcripts and to-dos." else "Without transcripts, titles, to-dos or model answers.")
            appendLine()
            if (scores.isEmpty()) appendLine("No results yet.")
            scores.forEach { appendLine(summary(it)) }
            appendLine()
            appendLine("--- data ---")
            append(json.encodeToString(data))
        }
    }

    /** The runtime's own error text can quote its input. The first words say enough about what went wrong. */
    private fun Failure.clean(withText: Boolean) = if (withText) this else copy(detail = detail?.lineSequence()?.firstOrNull()?.take(160)?.replace(Regex(""""[^"]*"|\{.*"""), "…"))

    private fun summary(score: Score) = buildString {
        append(Models.of(score.model).name).append(", ").append(score.language.name.lowercase()).append(": ")
        append("right ").append(share(score.right, score.suggested)).append(", found ").append(share(score.found, score.truths))
        append(", empty kept ${score.emptyKept}/${score.empty}, ${score.unmarked} not fully marked")
        if (score.saidDone > 0) append("; said done ${score.saidDone}, marked ${score.saidDoneMarked}, of these still to do ${score.stillToDo}, found with these ").append(share(score.foundWithDone, score.truths))
        if (score.repeats > 0) append("; repeats with the same answer ${score.repeatsSame}/${score.repeats}")
        score.paces.forEach { append("; ${it.chip}: ${it.fiveMinutesMs / 1000.0} s for five minutes of speech, ${it.medianPartMs / 1000.0} s per part (${it.parts}), load ${it.loadMs / 1000.0} s, peak ${it.peakMb} MB") }
        append("; failures ")
        append(score.failures.groupingBy { "${it.kind} on ${it.chip}" }.eachCount().entries.joinToString { "${it.key} ×${it.value}" }.ifEmpty { "none" })
        if (score.faults > 0) append("; ${score.faults} answers with a formal fault")
    }

    private fun share(part: Int, whole: Int) = if (whole == 0) "–" else "$part/$whole (${(100.0 * part / whole).roundToInt()} %)"
}
