package org.pocketlibre.todotest.core

import kotlinx.serialization.Serializable

/** Something that really is to be done, as the person marking sees it. It belongs to the transcript, not to a model. */
@Serializable
data class Truth(val id: String, val task: String, val line: Int, val byHand: Boolean = false)

@Serializable
data class Transcript(
    val id: String,
    val title: String,
    val language: Language,
    val created: Long,
    val lines: List<Line>,
    val truths: List<Truth> = emptyList(),
    /** The person has looked for to-dos that no model found. Without that, "share found" would only flatter. */
    val checked: Boolean = false,
    /** The built-in examples. They never count. */
    val practice: Boolean = false,
)

@Serializable enum class Verdict { RIGHT, WRONG }

@Serializable
data class Suggestion(val id: String, val task: String, val line: Int, val verdict: Verdict? = null, val truth: String? = null)

@Serializable enum class Chip { GPU, CPU }

@Serializable enum class Trouble { LOAD_FAILED, RUN_FAILED, CRASHED, OUT_OF_MEMORY, TOO_SLOW, INTERRUPTED }

@Serializable
data class Failure(val kind: Trouble, val chip: Chip, val part: Int? = null, val detail: String? = null)

@Serializable
data class PartResult(
    val index: Int,
    val lines: Int,
    val milliseconds: Long,
    val readTokens: Int,
    val writtenTokens: Int,
    val readPerSecond: Double,
    val writtenPerSecond: Double,
    val faults: List<Fault> = emptyList(),
    val raw: String = "",
)

@Serializable
data class Vitals(
    val peakMb: Int = 0,
    val peakGraphicsMb: Int = 0,
    val lowestFreeMb: Int? = null,
    /** Android's thermal status: 0 none, 1 light, 2 moderate, 3 severe and up. */
    val hottest: Int = 0,
) {
    operator fun plus(other: Vitals) = Vitals(
        maxOf(peakMb, other.peakMb), maxOf(peakGraphicsMb, other.peakGraphicsMb),
        listOfNotNull(lowestFreeMb, other.lowestFreeMb).minOrNull(), maxOf(hottest, other.hottest),
    )
}

@Serializable
data class Run(
    val id: String,
    val transcript: String,
    val model: String,
    val started: Long,
    val finished: Long? = null,
    val chip: Chip,
    val loadMilliseconds: Long? = null,
    val totalParts: Int,
    val parts: List<PartResult> = emptyList(),
    val suggestions: List<Suggestion> = emptyList(),
    val failures: List<Failure> = emptyList(),
    val vitals: Vitals = Vitals(),
    val stopped: Boolean = false,
    val batteryBefore: Int? = null,
    val batteryAfter: Int? = null,
) {
    val complete get() = finished != null && !stopped && parts.size == totalParts
    val judged get() = complete && suggestions.all { it.verdict != null }
}

@Serializable
data class Book(
    val transcripts: List<Transcript> = emptyList(),
    val runs: List<Run> = emptyList(),
    /** Models whose GPU attempt failed on this phone. They start on the CPU until the person asks for another try. */
    val gpuFailed: Set<String> = emptySet(),
)

fun Book.transcript(id: String) = transcripts.find { it.id == id }
fun Book.run(id: String) = runs.find { it.id == id }
fun Book.edit(run: String, change: (Run) -> Run) = copy(runs = runs.map { if (it.id == run) change(it) else it })
private fun Book.editTranscript(id: String, change: (Transcript) -> Transcript) = copy(transcripts = transcripts.map { if (it.id == id) change(it) else it })

/** What a person can say about suggestions, and what follows for every other model on the same transcript. */
object Marks {
    private const val NEAR = 3

    fun right(book: Book, run: String, suggestion: String, newId: String): Book {
        val item = book.run(run)?.suggestions?.find { it.id == suggestion } ?: return book
        if (item.verdict == Verdict.RIGHT) return book
        val truths = book.transcript(book.run(run)!!.transcript)?.truths ?: return book
        return link(book, run, suggestion, likely(item, truths)?.id, newId)
    }

    /** [truth] null means it is a to-do of its own. */
    fun link(book: Book, run: String, suggestion: String, truth: String?, newId: String): Book {
        val owner = book.run(run) ?: return book
        val item = owner.suggestions.find { it.id == suggestion } ?: return book
        val added = if (truth == null) book.editTranscript(owner.transcript) { it.copy(truths = it.truths + Truth(newId, item.task, item.line)) } else book
        return tidy(added.judge(run, suggestion, Verdict.RIGHT, truth ?: newId), owner.transcript)
    }

    fun wrong(book: Book, run: String, suggestion: String): Book {
        val owner = book.run(run) ?: return book
        return tidy(book.judge(run, suggestion, Verdict.WRONG, null), owner.transcript)
    }

    fun missed(book: Book, transcript: String, task: String, line: Int, newId: String) =
        book.editTranscript(transcript) { it.copy(truths = it.truths + Truth(newId, task.trim(), line, byHand = true)) }

    /** Takes back a to-do added by hand. If a suggestion counts as it, that mark keeps it alive. */
    fun removeMissed(book: Book, transcript: String, truth: String) =
        tidy(book.editTranscript(transcript) { t -> t.copy(truths = t.truths.map { if (it.id == truth) it.copy(byHand = false) else it }) }, transcript)

    fun checked(book: Book, transcript: String, checked: Boolean) = book.editTranscript(transcript) { it.copy(checked = checked) }

    fun removeRun(book: Book, run: String): Book {
        val owner = book.run(run) ?: return book
        return tidy(book.copy(runs = book.runs - owner), owner.transcript)
    }

    /** The same words on the same line were already judged for this transcript, so nobody has to do it again. */
    fun carryOver(book: Book, run: String): Book {
        val owner = book.run(run) ?: return book
        val before = book.runs.filter { it.transcript == owner.transcript && it.id != run }.flatMap { it.suggestions }.filter { it.verdict != null }
        return book.edit(run) { r ->
            r.copy(suggestions = r.suggestions.map { s ->
                val known = before.lastOrNull { it.line == s.line && it.task.equals(s.task, ignoreCase = true) }
                if (s.verdict == null && known != null) s.copy(verdict = known.verdict, truth = known.truth) else s
            })
        }
    }

    fun likely(item: Suggestion, truths: List<Truth>): Truth? = truths
        .map { it to Merger.similarity(it.task, item.task) }
        .filter { (truth, alike) ->
            val distance = kotlin.math.abs(truth.line - item.line)
            distance <= NEAR && alike >= if (distance == 0) 0.25 else 0.5
        }
        .maxByOrNull { it.second }?.first

    private fun Book.judge(run: String, suggestion: String, verdict: Verdict, truth: String?) = edit(run) { r ->
        r.copy(suggestions = r.suggestions.map { if (it.id == suggestion) it.copy(verdict = verdict, truth = truth) else it })
    }

    /** A to-do that only existed because a suggestion was called right goes when that mark goes. */
    private fun tidy(book: Book, transcript: String): Book {
        val used = book.runs.filter { it.transcript == transcript }.flatMap { it.suggestions }.mapNotNullTo(HashSet()) { it.truth }
        return book.editTranscript(transcript) { t -> t.copy(truths = t.truths.filter { it.byHand || it.id in used }) }
    }
}
