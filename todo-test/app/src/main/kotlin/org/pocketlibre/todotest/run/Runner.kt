package org.pocketlibre.todotest.run

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.pocketlibre.todotest.core.AnswerReader
import org.pocketlibre.todotest.core.Chip
import org.pocketlibre.todotest.core.Failure
import org.pocketlibre.todotest.core.Marks
import org.pocketlibre.todotest.core.Merger
import org.pocketlibre.todotest.core.Models
import org.pocketlibre.todotest.core.PartResult
import org.pocketlibre.todotest.core.Prompt
import org.pocketlibre.todotest.core.Repeat
import org.pocketlibre.todotest.core.Run
import org.pocketlibre.todotest.core.SaidDone
import org.pocketlibre.todotest.core.Splitter
import org.pocketlibre.todotest.core.Suggestion
import org.pocketlibre.todotest.core.Todo
import org.pocketlibre.todotest.core.Transcript
import org.pocketlibre.todotest.core.Trouble
import org.pocketlibre.todotest.core.Vitals
import org.pocketlibre.todotest.core.edit
import org.pocketlibre.todotest.core.run
import org.pocketlibre.todotest.core.transcript
import org.pocketlibre.todotest.data.Desk
import java.util.UUID

/** With [repeatOf] it is no new result, but a second look at an old one. */
data class Wanted(val transcript: String, val model: String, val chip: Chip, val repeatOf: String? = null)

data class Going(val run: String, val wanted: Wanted, val chip: Chip, val loading: Boolean, val part: Int, val parts: Int, val since: Long)

/**
 * Works through the runs that were asked for, one model at a time. If the GPU fails in any way, the same transcript
 * starts again on the CPU, and both facts are kept.
 */
class Runner(
    private val desk: Desk,
    private val scope: CoroutineScope,
    private val open: () -> ModelLink,
    private val battery: () -> Int? = { null },
    private val now: () -> Long = System::currentTimeMillis,
    private val loadLimit: Long = 240_000,
    private val partLimit: Long = 300_000,
) {
    private val queue = MutableStateFlow<List<Wanted>>(emptyList())
    private val current = MutableStateFlow<Going?>(null)
    val waiting: StateFlow<List<Wanted>> = queue.asStateFlow()
    val going: StateFlow<Going?> = current.asStateFlow()
    private var work: Job? = null

    @Synchronized
    fun ask(wanted: List<Wanted>) {
        queue.update { before -> before + wanted.filter { new -> new !in before && current.value?.wanted != new } }
        if (work?.isActive != true) next()
    }

    /** Ends what is running and forgets what was waiting. */
    fun stop() {
        queue.value = emptyList()
        work?.cancel()
    }

    @Synchronized
    private fun next() {
        val wanted = queue.value.firstOrNull()
        if (wanted == null) {
            current.value = null
            return
        }
        // Set before it leaves the queue: whoever watches must never see a moment with nothing to do in between.
        val id = wanted.repeatOf ?: UUID.randomUUID().toString()
        current.value = Going(id, wanted, wanted.chip, loading = true, part = 0, parts = 1, since = now())
        queue.update { it.drop(1) }
        val job = scope.launch { if (wanted.repeatOf != null) repeat(id, wanted) else perform(id, wanted) }
        work = job
        job.invokeOnCompletion {
            synchronized(this) {
                work = null
                next()
            }
        }
    }

    private suspend fun perform(id: String, wanted: Wanted) {
        val transcript = desk.book.value.transcript(wanted.transcript) ?: return
        val parts = Splitter().split(transcript.lines)
        val run = Run(
            id, transcript.id, wanted.model, now(), chip = wanted.chip, totalParts = parts.size, batteryBefore = battery(), prompt = Prompt.VERSION,
        )
        desk.change { it.copy(runs = it.runs + run) }
        try {
            val fine = attempt(run.id, transcript, wanted, wanted.chip)
            if (!fine && wanted.chip == Chip.GPU) {
                desk.change { it.copy(gpuFailed = it.gpuFailed + wanted.model) }
                attempt(run.id, transcript, wanted, Chip.CPU)
            } else if (fine && wanted.chip == Chip.GPU) {
                desk.change { it.copy(gpuFailed = it.gpuFailed - wanted.model) }
            }
        } catch (stopped: CancellationException) {
            desk.change { book -> book.edit(run.id) { it.copy(stopped = true) } }
            throw stopped
        } finally {
            desk.change { book -> Marks.carryOver(book.edit(run.id) { it.copy(finished = now(), batteryAfter = battery(), done = SaidDone.of(it, transcript)) }, run.id) }
        }
    }

    /** Stays on the chip of the first run: an answer from the other chip would say nothing about this one. */
    private suspend fun repeat(id: String, wanted: Wanted) {
        val run = desk.book.value.run(id) ?: return
        val transcript = desk.book.value.transcript(run.transcript) ?: return
        val parts = Splitter().split(transcript.lines).take(REPEATED)
        val since = now()
        val link = open()
        val answers = mutableListOf<String>()
        var failure: Failure? = null
        try {
            current.value = Going(id, wanted, run.chip, loading = true, part = 0, parts = parts.size, since = since)
            withTimeoutOrNull(loadLimit) { link.load(Models.of(run.model), run.chip) } ?: throw ModelGone(Trouble.TOO_SLOW, "Loading took more than ${loadLimit / 1000} s")
            for (part in parts) {
                current.value = Going(id, wanted, run.chip, loading = false, part = part.index, parts = parts.size, since = since)
                answers += (withTimeoutOrNull(partLimit) { link.find(part, transcript.language) } ?: throw ModelGone(Trouble.TOO_SLOW, "One part took more than ${partLimit / 1000} s")).result.raw
            }
        } catch (gone: ModelGone) {
            failure = Failure(gone.kind, run.chip, answers.size, gone.message)
        } finally {
            withContext(NonCancellable) { link.close() }
        }
        val pairs = answers.mapIndexed { index, answer -> Triple(parts[index], run.parts[index].raw, answer) }
        val repeat = Repeat(
            now(), parts.size, same = pairs.count { (_, before, after) -> before == after },
            sameTodos = failure == null && pairs.all { (part, before, after) -> AnswerReader.read(before, part).todos == AnswerReader.read(after, part).todos },
            failure, answers.toList(),
        )
        desk.change { book -> book.edit(id) { it.copy(repeat = repeat) } }
    }

    private suspend fun attempt(id: String, transcript: Transcript, wanted: Wanted, chip: Chip): Boolean {
        val parts = Splitter().split(transcript.lines)
        val link = open()
        var at: Int? = null
        val since = now()
        // A second attempt starts clean: times and answers of two chips must not end up in one result.
        desk.change { book -> book.edit(id) { it.copy(chip = chip, loadMilliseconds = null, parts = emptyList(), suggestions = emptyList(), done = null, vitals = Vitals()) } }
        fun keep(change: (Run) -> Run) = desk.change { book -> book.edit(id) { change(it).copy(vitals = it.vitals + link.vitals) } }
        try {
            current.value = Going(id, wanted, chip, loading = true, part = 0, parts = parts.size, since = since)
            val took = withTimeoutOrNull(loadLimit) { link.load(Models.of(wanted.model), chip) }
                ?: throw ModelGone(Trouble.TOO_SLOW, "Loading took more than ${loadLimit / 1000} s")
            keep { it.copy(loadMilliseconds = took) }
            val todos = mutableListOf<Todo>()
            val results = mutableListOf<PartResult>()
            for (part in parts) {
                at = part.index
                current.value = Going(id, wanted, chip, loading = false, part = part.index, parts = parts.size, since = since)
                val found = withTimeoutOrNull(partLimit) { link.find(part, transcript.language) }
                    ?: throw ModelGone(Trouble.TOO_SLOW, "One part took more than ${partLimit / 1000} s")
                results += found.result
                todos += found.todos
                val merged = Merger.merge(todos).mapIndexed { index, todo -> Suggestion("$id-$index", todo.task, todo.line) }
                keep { it.copy(parts = results.toList(), suggestions = merged) }
            }
            return true
        } catch (gone: ModelGone) {
            keep { it.copy(failures = it.failures + Failure(gone.kind, chip, at, gone.message)) }
            return false
        } finally {
            withContext(NonCancellable) { link.close() }
        }
    }

    companion object {
        /** Enough to see a difference, and done in about a minute. */
        const val REPEATED = 3
    }
}
