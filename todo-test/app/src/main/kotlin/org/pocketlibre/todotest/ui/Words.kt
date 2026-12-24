package org.pocketlibre.todotest.ui

import org.pocketlibre.todotest.core.Failure
import org.pocketlibre.todotest.run.Going
import org.pocketlibre.todotest.core.Repeat
import org.pocketlibre.todotest.core.Run
import org.pocketlibre.todotest.core.Trouble
import org.pocketlibre.todotest.core.Verdict
import java.util.Locale
import kotlin.math.roundToInt

object Words {
    fun size(bytes: Long): String =
        if (bytes >= 1_000_000_000) String.format(Locale.US, "%.1f GB", bytes / 1e9) else "${(bytes / 1e6).roundToInt()} MB"

    fun memory(megabytes: Int): String = if (megabytes >= 1_000) String.format(Locale.US, "%.1f GB", megabytes / 1024.0) else "$megabytes MB"

    fun seconds(milliseconds: Long): String =
        if (milliseconds < 10_000) String.format(Locale.US, "%.1f s", milliseconds / 1000.0) else "${(milliseconds / 1000.0).roundToInt()} s"

    fun clock(seconds: Int): String =
        if (seconds >= 3600) "%d:%02d:%02d".format(seconds / 3600, seconds / 60 % 60, seconds % 60) else "%d:%02d".format(seconds / 60, seconds % 60)

    fun count(number: Int, one: String, many: String = one + "s") = if (number == 1) "1 $one" else "$number $many"

    fun trouble(kind: Trouble) = when (kind) {
        Trouble.LOAD_FAILED -> "could not load the model"
        Trouble.RUN_FAILED -> "stopped with an error"
        Trouble.CRASHED -> "crashed"
        Trouble.OUT_OF_MEMORY -> "ran out of memory"
        Trouble.TOO_SLOW -> "took too long"
        Trouble.INTERRUPTED -> "was interrupted"
    }

    fun heat(status: Int) = when (status) {
        0 -> "Not warm"
        1 -> "A little warm"
        2 -> "Warm, may slow down"
        else -> "Hot, slowed down"
    }

    fun failure(failure: Failure) = if (failure.kind == Trouble.INTERRUPTED) "The run was interrupted" else "The ${failure.chip} ${trouble(failure.kind)}"

    fun going(going: Going) = if (going.wanted.repeatOf != null) (if (going.loading) "Loading to repeat on the ${going.chip}" else "Repeating part ${going.part + 1} of ${going.parts} on the ${going.chip}") else if (going.loading) "Loading on the ${going.chip}" else "Part ${going.part + 1} of ${going.parts} on the ${going.chip}"

    fun repeat(repeat: Repeat): String {
        val tried = if (repeat.parts == 1) "" else " in all ${repeat.parts} parts"
        return when {
            repeat.failure != null -> "${failure(repeat.failure!!)} on the repeat."
            repeat.identical -> "Same answer, word for word$tried."
            repeat.sameTodos -> "Same to-dos, but other wording in ${repeat.parts - repeat.same} of ${count(repeat.parts, "part")}."
            else -> "A different answer in ${repeat.parts - repeat.same} of ${count(repeat.parts, "part")}."
        }
    }

    fun state(run: Run): String {
        val open = run.suggestions.count { it.verdict == null }
        return when {
            run.stopped -> run.failures.lastOrNull()?.let(::failure) ?: "Stopped"
            !run.complete -> run.failures.lastOrNull()?.let(::failure) ?: "Did not finish"
            run.suggestions.isEmpty() -> "No to-dos suggested"
            open > 0 -> "${count(run.suggestions.size, "suggestion")}, $open to mark"
            else -> "${run.suggestions.count { it.verdict == Verdict.RIGHT }} of ${run.suggestions.size} right"
        }
    }
}
