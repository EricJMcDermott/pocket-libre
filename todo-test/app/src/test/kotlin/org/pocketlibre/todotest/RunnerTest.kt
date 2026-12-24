package org.pocketlibre.todotest

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.pocketlibre.todotest.core.Book
import org.pocketlibre.todotest.core.Chip
import org.pocketlibre.todotest.core.Language
import org.pocketlibre.todotest.core.Line
import org.pocketlibre.todotest.core.ModelSpec
import org.pocketlibre.todotest.core.Part
import org.pocketlibre.todotest.core.PartResult
import org.pocketlibre.todotest.core.Todo
import org.pocketlibre.todotest.core.Transcript
import org.pocketlibre.todotest.core.Trouble
import org.pocketlibre.todotest.core.Vitals
import org.pocketlibre.todotest.data.Desk
import org.pocketlibre.todotest.run.Found
import org.pocketlibre.todotest.run.ModelGone
import org.pocketlibre.todotest.run.ModelLink
import org.pocketlibre.todotest.run.Runner
import org.pocketlibre.todotest.run.Wanted
import org.robolectric.RobolectricTestRunner

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
class RunnerTest {
    @get:Rule val folder = TemporaryFolder()

    private val log = mutableListOf<String>()

    private inner class Fake(
        val onLoad: suspend (Chip) -> Unit = {},
        val onFind: suspend (Chip, Part) -> Unit = { _, _ -> },
        val answer: (Part) -> String = { "" },
    ) : ModelLink {
        private var chip = Chip.CPU
        override val vitals = Vitals(1_000, 500, 2_000, 1)
        override suspend fun load(model: ModelSpec, chip: Chip): Long {
            this.chip = chip
            log += "load ${model.id} $chip"
            onLoad(chip)
            return 5_000
        }

        override suspend fun find(part: Part, language: Language): Found {
            onFind(chip, part)
            return Found(PartResult(part.index, part.lines.size, 1_000, 900, 30, 300.0, 12.0, raw = answer(part)), listOf(Todo("Zeile ${part.lines.last().number} erledigen", part.lines.last().number)))
        }

        override suspend fun close() { log += "close" }
    }

    private fun TestScope.desk(lines: Int = 200) = Desk(folder.newFile().also { it.delete() }, backgroundScope).apply {
        change { Book(listOf(Transcript("t", "T", Language.GERMAN, 0, (1..lines).map { Line(it, "Das ist die ganz gewöhnliche Zeile mit der Nummer $it.") }))) }
    }

    private val gpu = Wanted("t", "gemma-4-e2b", Chip.GPU)

    @Test fun `a clean run keeps every part and its numbers`() = runTest {
        val desk = desk()
        Runner(desk, this, { Fake() }, battery = { 80 }).ask(listOf(gpu))
        advanceUntilIdle()
        val run = desk.book.value.runs.single()
        assertTrue(run.complete && run.totalParts > 1)
        assertEquals(run.totalParts, run.suggestions.size)
        assertEquals(Chip.GPU to Vitals(1_000, 500, 2_000, 1), run.chip to run.vitals)
        assertEquals(listOf("load gemma-4-e2b GPU", "close"), log)
    }

    @Test fun `a GPU crash in the middle starts over on the CPU and says so`() = runTest {
        val desk = desk()
        val runner = Runner(desk, this, { Fake(onFind = { chip, part -> if (chip == Chip.GPU && part.index == 1) throw ModelGone(Trouble.CRASHED, "signal 11") }) })
        runner.ask(listOf(gpu))
        advanceUntilIdle()
        val run = desk.book.value.runs.single()
        assertTrue(run.complete)
        assertEquals(Chip.CPU, run.chip)
        assertEquals("nothing of the GPU attempt is left in the numbers", run.totalParts, run.parts.size)
        assertEquals(listOf(Triple(Trouble.CRASHED, Chip.GPU, 1)), run.failures.map { Triple(it.kind, it.chip, it.part) })
        assertEquals(setOf("gemma-4-e2b"), desk.book.value.gpuFailed)
        assertEquals(listOf("load gemma-4-e2b GPU", "close", "load gemma-4-e2b CPU", "close"), log)
        assertNull(runner.going.value)
    }

    @Test fun `a GPU that hangs while loading is given up`() = runTest {
        val desk = desk(5)
        Runner(desk, this, { Fake(onLoad = { if (it == Chip.GPU) awaitCancellation() }) }).ask(listOf(gpu))
        advanceUntilIdle()
        assertEquals(Trouble.TOO_SLOW, desk.book.value.runs.single().failures.single().kind)
        assertTrue(desk.book.value.runs.single().complete)
    }

    @Test fun `when both fail the run is over, incomplete, and the next model still gets its turn`() = runTest {
        val desk = desk(5)
        Runner(desk, this, { Fake(onLoad = { if (log.last().contains("gemma")) throw ModelGone(Trouble.OUT_OF_MEMORY, null) }) }).ask(listOf(gpu, gpu.copy(model = "lfm3-1.7b")))
        advanceUntilIdle()
        val (first, second) = desk.book.value.runs
        assertFalse(first.complete)
        assertTrue(first.finished != null && first.failures.size == 2)
        assertTrue(second.complete)
    }

    @Test fun `stop ends the run, closes the model and drops the queue`() = runTest {
        val desk = desk(5)
        val reached = CompletableDeferred<Unit>()
        val runner = Runner(desk, this, { Fake(onFind = { _, _ -> reached.complete(Unit); awaitCancellation() }) })
        runner.ask(listOf(gpu, gpu.copy(model = "lfm3-1.7b")))
        runCurrent()
        assertTrue(reached.isCompleted)
        runner.stop()
        advanceUntilIdle()
        assertEquals(1, desk.book.value.runs.size)
        assertTrue(desk.book.value.runs.single().stopped)
        assertEquals("close", log.last())
        assertNull(runner.going.value)
    }

    private fun said(part: Part, task: String = "Anna anrufen", outcome: String = "") =
        """{"todos":[{"task":"$task","line":"s${part.lines[0].number}","outcome":"$outcome","status":"open"},{"task":"Kuchen backen","line":"s${part.lines[1].number}","outcome":"","status":"done"}]}"""

    @Test fun `a repeat compares the first parts on the same chip and leaves the result alone`() = runTest {
        val desk = desk(400)
        var second: (Part) -> String = { said(it) }
        var links = 0
        val runner = Runner(desk, this, { if (links++ == 0) Fake(answer = { said(it) }) else Fake(answer = { second(it) }) })
        runner.ask(listOf(gpu.copy(chip = Chip.CPU)))
        advanceUntilIdle()
        val first = desk.book.value.runs.single()
        assertTrue(first.totalParts > Runner.REPEATED)
        assertEquals("what is said to be done comes with the run", first.totalParts, first.done!!.size)

        suspend fun again() = runner.ask(listOf(gpu.copy(chip = Chip.CPU, repeatOf = first.id))).let { advanceUntilIdle(); desk.book.value.runs.single() }
        val same = again()
        assertTrue(same.repeat!!.identical && same.repeat!!.sameTodos && same.repeat!!.parts == Runner.REPEATED)
        assertEquals(first, same.copy(repeat = null))
        assertEquals("load gemma-4-e2b CPU", log[2])

        second = { said(it, outcome = if (it.index == 1) "anders" else "") }
        again().repeat!!.let { assertEquals(2 to true, it.same to it.sameTodos) }
        second = { said(it, task = if (it.index == 1) "Peter anrufen" else "Anna anrufen") }
        again().repeat!!.let { assertEquals(2 to false, it.same to it.sameTodos) }
    }

    @Test fun `a repeat that fails says so, does not move to the CPU, and a stopped one leaves nothing`() = runTest {
        val desk = desk(5)
        var mode = 0
        val runner = Runner(desk, this, { Fake(onLoad = { if (mode == 1) throw ModelGone(Trouble.CRASHED, null); if (mode == 2) awaitCancellation() }, answer = { said(it) }) })
        runner.ask(listOf(gpu))
        advanceUntilIdle()
        val first = desk.book.value.runs.single()
        val once = gpu.copy(repeatOf = first.id)
        mode = 2
        runner.ask(listOf(once)); runCurrent(); runner.stop(); advanceUntilIdle()
        assertEquals(first, desk.book.value.runs.single())
        mode = 1
        runner.ask(listOf(once)); advanceUntilIdle()
        val run = desk.book.value.runs.single()
        assertEquals(Trouble.CRASHED, run.repeat!!.failure!!.kind)
        assertFalse(run.repeat!!.identical || run.repeat!!.sameTodos)
        assertEquals(emptySet<String>(), desk.book.value.gpuFailed)
        assertEquals(6, log.size)
        assertNull(runner.going.value)
    }

    @Test fun `there is never a moment that looks idle while something is left`() = runTest {
        val desk = desk(5)
        val runner = Runner(desk, this, { Fake() })
        runner.ask(listOf(gpu))
        assertTrue("busy at once, or the service would stop", runner.going.value != null)
        advanceUntilIdle()
        assertNull(runner.going.value)
    }
}
