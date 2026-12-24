package org.pocketlibre.todotest

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.hasScrollToIndexAction
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToIndex
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import com.github.takahirom.roborazzi.captureRoboImage
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.pocketlibre.todotest.core.Book
import org.pocketlibre.todotest.core.Chip
import org.pocketlibre.todotest.core.Failure
import org.pocketlibre.todotest.core.Language
import org.pocketlibre.todotest.core.Marks
import org.pocketlibre.todotest.core.PartResult
import org.pocketlibre.todotest.core.Repeat
import org.pocketlibre.todotest.core.Run
import org.pocketlibre.todotest.core.Scores
import org.pocketlibre.todotest.core.Suggestion
import org.pocketlibre.todotest.core.Transcript
import org.pocketlibre.todotest.core.Trouble
import org.pocketlibre.todotest.core.Vitals
import org.pocketlibre.todotest.core.edit
import org.pocketlibre.todotest.core.run
import org.pocketlibre.todotest.core.transcript
import org.pocketlibre.todotest.data.Draft
import org.pocketlibre.todotest.models.Held
import org.pocketlibre.todotest.run.Going
import org.pocketlibre.todotest.run.Wanted
import org.pocketlibre.todotest.ui.AddScreen
import org.pocketlibre.todotest.ui.AddTodo
import org.pocketlibre.todotest.ui.LinkChoices
import org.pocketlibre.todotest.ui.ModelsScreen
import org.pocketlibre.todotest.ui.Pocket
import org.pocketlibre.todotest.ui.PocketTheme
import org.pocketlibre.todotest.ui.ResultsScreen
import org.pocketlibre.todotest.ui.RunActions
import org.pocketlibre.todotest.ui.RunScreen
import org.pocketlibre.todotest.ui.ShareChoice
import org.pocketlibre.todotest.ui.SheetBody
import org.pocketlibre.todotest.ui.TranscriptActions
import org.pocketlibre.todotest.ui.TranscriptScreen
import org.pocketlibre.todotest.ui.TranscriptsScreen
import org.robolectric.ParameterizedRobolectricTestRunner
import org.robolectric.ParameterizedRobolectricTestRunner.Parameters
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.GraphicsMode

/** Draws every screen with invented content, at two widths, light and dark, and once with very large type. */
@RunWith(ParameterizedRobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class ScreensTest(private val name: String, private val qualifiers: String, private val dark: Boolean, private val fontScale: Float) {
    @get:Rule val rule = createComposeRule()

    companion object {
        @JvmStatic @Parameters(name = "{0}")
        fun looks() = listOf(
            arrayOf<Any>("pixel-light", "w411dp-h914dp-420dpi", false, 1f),
            arrayOf<Any>("pixel-dark", "w411dp-h914dp-night-420dpi", true, 1f),
            arrayOf<Any>("compact-light", "w360dp-h720dp-320dpi", false, 1f),
            arrayOf<Any>("large-type", "w412dp-h915dp-320dpi", false, 2f),
        )
    }

    private val gemma = "gemma-4-e2b"
    private val lfm = "lfm3-1.7b"
    private val qwen = "qwen3.5-0.8b"

    private val speech = """
        Küche mit Marta
        12. Dezember 2026 · 5:12

        Marta
        [0:04] Also, die Fliesen sind bestellt, das hat gestern noch geklappt.
        [0:11] Aber der Installateur hat sich nicht gemeldet.
        Eric
        [0:16] Dann rufe ich ihn morgen früh an und frage nach dem Donnerstag.
        Marta
        [0:23] Gut. Und schickst du dem Vermieter bitte noch die Rechnung vom Elektriker?
        Eric
        [0:29] Ja, mache ich heute Abend.
        Marta
        [0:33] Irgendwann hätte ich ja gern eine Kochinsel.
        Eric
        [0:37] Träum weiter. Ach, und wir brauchen noch zwei Muster von den hellen Fliesen.
        Marta
        [0:44] Die bringe ich am Samstag vom Baumarkt mit.
    """.trimIndent()

    private val draft = Draft(speech)

    private fun run(id: String, transcript: String, model: String, chip: Chip, ms: Long, vararg todos: Pair<String, Int>, failures: List<Failure> = emptyList(), started: Long = 1) = Run(
        id, transcript, model, started, finished = 2, chip = chip, loadMilliseconds = ms, totalParts = 1, failures = failures,
        parts = listOf(PartResult(0, 8, ms, 900, 60, 300.0, 12.0)), vitals = Vitals(2_950, 2_100, 1_180, 1),
        suggestions = todos.mapIndexed { index, (task, line) -> Suggestion("$id-$index", task, line) },
    )

    private val book: Book = run {
        val kitchen = Transcript("k", "Küche mit Marta", Language.GERMAN, 3, draft.lines)
        val italian = kitchen.copy(id = "i", title = "Riunione di quartiere", language = Language.ITALIAN, created = 2)
        val walk = kitchen.copy(id = "w", title = "Spaziergang", created = 1)
        val practice = kitchen.copy(id = "practice-de", title = "Küche in der Lindenstraße", practice = true)
        var b = Book(
            listOf(kitchen, italian, walk, practice),
            listOf(
                run("g", "k", gemma, Chip.GPU, 13_400, "Installateur anrufen und nach Donnerstag fragen" to 3, "Rechnung vom Elektriker an den Vermieter schicken" to 4, "Zwei Muster der hellen Fliesen mitbringen" to 8),
                run("q", "k", qwen, Chip.CPU, 24_000, "Installateur anrufen" to 3, "Eine Kochinsel einbauen" to 6, failures = listOf(Failure(Trouble.CRASHED, Chip.GPU, 0))),
                run("gi", "i", gemma, Chip.GPU, 12_800, "Chiamare l'idraulico" to 3),
                run("gw", "w", gemma, Chip.GPU, 11_000),
            ),
            gpuFailed = setOf(qwen),
        )
        b = Marks.right(b, "g", "g-0", "1")
        b = Marks.right(b, "g", "g-1", "2")
        b = Marks.right(b, "g", "g-2", "3")
        b = Marks.right(b, "q", "q-0", "4")
        b = Marks.right(b, "gi", "gi-0", "5")
        b = Marks.missed(b, "k", "Fliesenleger nach einem Termin fragen", 1, "6")
        b = b.edit("g") {
            it.copy(
                done = listOf(Suggestion("g-done-0", "Fliesen bestellen", 1), Suggestion("g-done-1", "Zwei helle Fliesenmuster vom Baumarkt holen", 7)),
                repeat = Repeat(3, 1, 1, true),
            )
        }
        b = Marks.wrong(b, "g", "g-done-0")
        b = Marks.checked(Marks.checked(b, "k", true), "w", true)
        b
    }

    private fun shot(screen: String, act: (() -> Unit)? = null, content: @Composable () -> Unit) {
        RuntimeEnvironment.setQualifiers(qualifiers)
        rule.mainClock.autoAdvance = false
        rule.setContent {
            CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, fontScale)) {
                PocketTheme(dark) { Box(Modifier.fillMaxSize().background(Pocket.colors.paper)) { content() } }
            }
        }
        rule.mainClock.advanceTimeBy(1_500)
        if (act != null) {
            rule.mainClock.autoAdvance = true
            act()
            rule.waitForIdle()
            rule.mainClock.autoAdvance = false
        }
        rule.mainClock.advanceTimeBy(1_500)
        rule.onRoot().captureRoboImage("build/screens/$name/$screen.png")
    }

    private fun sheet(name: String, title: String, content: @Composable () -> Unit) = shot(name) {
        Box(Modifier.fillMaxSize().background(Color.Black.copy(alpha = 0.35f)), Alignment.BottomCenter) {
            Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp)).background(Pocket.colors.paper).padding(top = 28.dp)) { SheetBody(title) { content() } }
        }
    }

    private fun scroll(to: Int) = { rule.onNode(hasScrollToIndexAction()).performScrollToIndex(to); Unit }

    @Test fun start() = shot("01-start") {
        Column {
            Box(Modifier.weight(1f)) { TranscriptsScreen(Book(book.transcripts.filter { it.practice }), null, 0, {}, {}, {}) }
            Tabs("transcripts") {}
        }
    }

    @Test fun transcripts() = shot("02-transcripts") {
        Column {
            Box(Modifier.weight(1f)) { TranscriptsScreen(book, Going("x", Wanted("i", lfm, Chip.GPU), Chip.GPU, false, 0, 1, 0), 3, {}, {}, {}) }
            Tabs("transcripts") {}
        }
    }

    @Test fun models() = shot("03-models") {
        Column {
            Box(Modifier.weight(1f)) {
                ModelsScreen(mapOf(gemma to Held.Loading(1_310_000_000), lfm to Held.Paused(420_000_000, "The connection was lost."), qwen to Held.Ready(512_000_000)), 61_000_000_000, { false }, {}, {}, {})
            }
            Tabs("models") {}
        }
    }

    @Test fun addEmpty() = shot("04-add") { AddScreen(null, null, {}, {}, { _, _, _ -> }, {}) }
    @Test fun addDraft() = shot("05-add-draft") { AddScreen(draft, null, {}, {}, { _, _, _ -> }, {}) }
    @Test fun addProblem() = shot("06-add-problem") { AddScreen(null, "This isn't a text file. In Pochette, share the recording as Text.", {}, {}, { _, _, _ -> }, {}) }

    @Composable private fun Kitchen(toLines: Boolean = false, going: Going? = null) =
        TranscriptScreen(book.transcript("k")!!, book, setOf(gemma, lfm, qwen), going, listOfNotNull(going?.wanted?.copy(model = qwen)), toLines, TranscriptActions())

    @Test fun transcript() = shot("07-transcript") { Kitchen() }
    @Test fun transcriptRunning() = shot("08-transcript-running") { Kitchen(going = Going("x", Wanted("k", lfm, Chip.GPU), Chip.GPU, false, 2, 5, 0)) }
    @Test fun transcriptLines() = shot("09-transcript-lines") { Kitchen(toLines = true) }

    @Test fun run() = shot("10-run") { RunScreen(book.run("g")!!.let { r -> r.copy(suggestions = r.suggestions.map { if (it.id == "g-2") it.copy(verdict = null, truth = null) else it }) }, book.transcript("k")!!, book, null, RunActions()) }
    @Test fun runBottom() = shot("11-run-bottom", scroll(6)) { RunScreen(book.run("g")!!, book.transcript("k")!!, book, null, RunActions()) }
    @Test fun runDone() = shot("22-run-done", scroll(4)) { RunScreen(book.run("g")!!, book.transcript("k")!!, book, null, RunActions()) }
    @Test fun repeatOffer() = shot("23-repeat-offer", scroll(11)) { RunScreen(book.run("g")!!.copy(repeat = null), book.transcript("k")!!, book, null, RunActions()) }
    @Test fun repeating() = shot("24-repeating", scroll(11)) { RunScreen(book.run("g")!!, book.transcript("k")!!, book, Going("g", Wanted("k", gemma, Chip.GPU, "g"), Chip.GPU, false, 1, 3, 0), RunActions()) }
    @Test fun repeatDiffers() = shot("25-repeat-differs", scroll(11)) { RunScreen(book.run("g")!!.copy(repeat = Repeat(3, 3, 1, false)), book.transcript("k")!!, book, null, RunActions()) }
    @Test fun runFallback() = shot("12-run-fallback") { RunScreen(book.run("q")!!, book.transcript("k")!!, book, null, RunActions()) }
    @Test fun runEmpty() = shot("13-run-empty") { RunScreen(book.run("gw")!!, book.transcript("w")!!, book, null, RunActions()) }
    @Test fun runGoing() = shot("14-run-going") {
        RunScreen(book.run("g")!!.copy(finished = null, totalParts = 4), book.transcript("k")!!, book, Going("g", Wanted("k", gemma, Chip.GPU), Chip.GPU, false, 1, 4, 0), RunActions())
    }
    @Test fun runFailed() = shot("15-run-failed") {
        RunScreen(
            book.run("q")!!.copy(suggestions = emptyList(), parts = emptyList(), failures = listOf(Failure(Trouble.CRASHED, Chip.GPU), Failure(Trouble.OUT_OF_MEMORY, Chip.CPU))),
            book.transcript("k")!!, book, null, RunActions(),
        )
    }

    @Test fun results() = shot("16-results") {
        Column {
            Box(Modifier.weight(1f)) { ResultsScreen(Scores.of(book)) {} }
            Tabs("results") {}
        }
    }
    @Test fun resultsEmpty() = shot("17-results-empty") { ResultsScreen(emptyList()) {} }

    @Test fun shareSheet() = sheet("18-share", "Share the results") { ShareChoice {} }
    @Test fun addSheet() = sheet("19-add-missed", "Add a missed to-do") { AddTodo(draft.lines[6]) {} }
    @Test fun linkSheet() = sheet("20-link", "Which to-do is this?") { LinkChoices(book.run("q")!!.suggestions[0], book.transcript("k")!!.truths) {} }

    @Test fun marking() {
        val marks = mutableListOf<String>()
        shot("21-marking", { rule.onNodeWithText("Wrong").performClick() }) {
            RunScreen(book.run("gi")!!, book.transcript("i")!!, book, null, RunActions(right = { marks += "right $it" }, wrong = { marks += "wrong $it" }))
        }
        assertEquals(listOf("wrong gi-0"), marks)
    }
}
