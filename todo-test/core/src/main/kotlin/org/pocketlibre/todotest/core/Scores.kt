package org.pocketlibre.todotest.core

import kotlinx.serialization.Serializable

@Serializable
data class Pace(
    val chip: Chip, val parts: Int,
    /** Time for five minutes of speech. That is what the limit is about; how it is split into parts is our own affair. */
    val fiveMinutesMs: Long, val medianPartMs: Long, val slowestPartMs: Long, val loadMs: Long, val peakMb: Int, val lowestFreeMb: Int?, val hottest: Int,
)

@Serializable
data class Score(
    val model: String,
    val language: Language,
    /** Transcripts whose suggestions are all marked. */
    val marked: Int,
    val unmarked: Int,
    val suggested: Int,
    val right: Int,
    /** Only over transcripts somebody checked for missed to-dos. */
    val truths: Int,
    val found: Int,
    val empty: Int,
    val emptyKept: Int,
    val paces: List<Pace>,
    val failures: List<Failure>,
    val faults: Int,
    /** What the model calls done is counted apart, so that the shares above mean the same as in 0.1. */
    val saidDone: Int,
    val saidDoneMarked: Int,
    val stillToDo: Int,
    /** [found] plus what the model named but wrongly called done. */
    val foundWithDone: Int,
    val repeats: Int,
    val repeatsSame: Int,
) {
    val shareRight get() = if (suggested == 0) null else right.toDouble() / suggested
    val shareFound get() = if (truths == 0) null else found.toDouble() / truths
}

object Scores {
    const val WANTED_RIGHT = 0.8
    const val WANTED_FOUND = 0.5
    const val WANTED_SECONDS = 20

    /** Characters somebody says in five minutes, counted in transcripts with times. */
    private const val FIVE_MINUTES = 4_000
    /** The instructions are read for every part, so a very short transcript would make a model look slower than it is. */
    private const val ONE_PART = 1_800

    fun of(book: Book): List<Score> {
        val counted = book.transcripts.filterNot { it.practice }.associateBy { it.id }
        return book.runs.filter { it.transcript in counted && it.finished != null }
            .groupBy { it.model to counted.getValue(it.transcript).language }
            .map { (key, runs) -> score(key.first, key.second, runs, counted) }
            .sortedWith(compareBy({ score -> Models.all.indexOfFirst { it.id == score.model } }, { it.language }))
    }

    private fun score(model: String, language: Language, runs: List<Run>, transcripts: Map<String, Transcript>): Score {
        // A transcript run twice still counts once: the newest finished run speaks for the model.
        val latest = runs.filter { it.complete }.groupBy { it.transcript }.map { (_, same) -> same.maxBy { it.started } }
        val judged = latest.filter { it.judged }
        val checked = judged.filter { transcripts.getValue(it.transcript).checked }
        val withTodos = checked.filter { transcripts.getValue(it.transcript).truths.isNotEmpty() }
        val without = checked - withTodos.toSet()
        return Score(
            model, language,
            marked = judged.size, unmarked = latest.size - judged.size,
            suggested = judged.sumOf { it.suggestions.size },
            // The same to-do suggested twice is one right one and one too many.
            right = judged.sumOf(::distinctRight),
            truths = withTodos.sumOf { transcripts.getValue(it.transcript).truths.size },
            found = withTodos.sumOf(::distinctRight),
            empty = without.size, emptyKept = without.count { it.suggestions.isEmpty() },
            paces = Chip.entries.mapNotNull { chip -> pace(chip, runs.filter { it.chip == chip && it.parts.isNotEmpty() }, transcripts) },
            failures = runs.flatMap { it.failures },
            faults = latest.sumOf { run -> run.parts.sumOf { it.faults.size } },
            saidDone = latest.sumOf { it.done.orEmpty().size },
            saidDoneMarked = latest.sumOf { run -> run.done.orEmpty().count { it.verdict != null } },
            stillToDo = latest.sumOf { run -> run.done.orEmpty().count { it.verdict == Verdict.RIGHT } },
            foundWithDone = withTodos.sumOf { run -> truths(run.named).size },
            repeats = runs.count { it.repeat != null }, repeatsSame = runs.count { it.repeat?.identical == true },
        )
    }

    private fun distinctRight(run: Run) = truths(run.suggestions).size
    private fun truths(items: List<Suggestion>) = items.filter { it.verdict == Verdict.RIGHT }.distinctBy { it.truth }

    private fun pace(chip: Chip, runs: List<Run>, transcripts: Map<String, Transcript>): Pace? {
        if (runs.isEmpty()) return null
        val times = runs.flatMap { it.parts }.map { it.milliseconds }.sorted()
        val characters = runs.sumOf { run -> run.parts.size.toDouble() / run.totalParts * maxOf(transcripts.getValue(run.transcript).lines.sumOf { it.text.length }, ONE_PART) }
        return Pace(
            chip, times.size, (times.sum() / characters * FIVE_MINUTES).toLong(), times[times.size / 2], times.last(), runs.mapNotNull { it.loadMilliseconds }.maxOrNull() ?: 0,
            runs.maxOf { it.vitals.peakMb }, runs.mapNotNull { it.vitals.lowestFreeMb }.minOrNull(), runs.maxOf { it.vitals.hottest },
        )
    }
}
