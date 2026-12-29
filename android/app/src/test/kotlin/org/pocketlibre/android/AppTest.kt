package org.pocketlibre.android

import android.content.Intent
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTouchInput
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.pocketlibre.android.data.JobRow
import org.pocketlibre.android.data.Recording
import org.pocketlibre.core.transcript.Segment
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** The whole app as it starts on a phone: manifest, database, navigation and all. */
@RunWith(RobolectricTestRunner::class)
@Config(application = PocketApp::class, qualifiers = "w411dp-h914dp-420dpi")
class AppTest {
    @get:Rule val ui = createAndroidComposeRule<MainActivity>()
    private val graph get() = (ui.activity.application as PocketApp).graph

    private fun tap(text: String) { shown(text); ui.onAllNodesWithText(text).onFirst().performClick(); ui.waitForIdle() }
    private fun press(description: String) { ui.onNodeWithContentDescription(description).performClick(); ui.waitForIdle() }
    private fun shown(text: String) = ui.waitUntil("“$text” on the screen", 10_000) { ui.onAllNodesWithText(text).fetchSemanticsNodes().isNotEmpty() }

    private fun recording(lines: List<String> = listOf("Die Hecke braucht Wasser.")): Recording = runBlocking {
        val r = Recording("r1", "Gärtnerei", true, 1_760_000_000_000, 1, 60_000, "r1.mp3", 10, "sha", "audio/mpeg", Recording.FROM_FILE, "talk.mp3")
        graph.files.audioFile(r).writeText("0123456789")
        graph.library.add(r)
        val rev = graph.library.beginTranscript(r.id)
        graph.library.commitWindow(r.id, rev, 0, lines.mapIndexed { i, t -> Segment(i * 2_000L, i * 2_000L + 1_900, t) }, JobRow("j", r.id, JobRow.TRANSCRIBE, JobRow.RUNNING, createdAt = 0))
        graph.library.finishTranscript(r.id, rev, "de")
        r
    }

    @Test fun `first start, a note, a task, search and settings`() {
        shown("Connect Pocket")
        tap("Skip for now")
        shown("No recordings yet")
        assertTrue("remembered", graph.prefs.settings.value.welcomed)

        recording()
        tap("Gärtnerei")
        tap("Transcript")
        shown("Die Hecke braucht Wasser.")
        tap("Notes")
        tap("Add a personal note")
        ui.onNodeWithContentDescription("Your notes").performTextInput("Mulch bestellen")
        ui.waitUntil(10_000) { runBlocking { graph.library.dao.recording("r1")!!.note } == "Mulch bestellen" }
        press("Back")

        tap("Tasks")
        shown("Add a task")
        tap("Library")
        press("Search")
        ui.onNodeWithContentDescription("Search").performTextInput("hecke")
        ui.waitUntil(10_000) { ui.onAllNodesWithText("Gärtnerei").fetchSemanticsNodes().isNotEmpty() }
        press("Back")

        press("More")
        tap("Settings")
        // The tags come from the database a moment later and push down what is below them.
        ui.waitUntil(10_000) { ui.onAllNodesWithContentDescription("Delete the tag Work").fetchSemanticsNodes().isNotEmpty() }
        ui.onNodeWithText("Open-source licences").performScrollTo().performClick()
        shown("Pocket Libre")
        press("Back")
        tap("Your Mac")
        shown("Scan the code")
        press("Back")
        tap("Claude")
        shown("How to get a key")
        press("Back")
        tap("Your Pocket")
        shown("Look for my Pocket")
    }

    @Test fun `tags a recording, filters by it and deletes the tag`() {
        tap("Skip for now")
        recording()
        tap("Gärtnerei")
        tap("Add tag")
        tap("Work")
        ui.onNodeWithContentDescription("New tag").performTextInput("Garden")
        press("Add tag")
        shown("Work, Garden")
        androidx.test.espresso.Espresso.pressBack()
        press("Back")

        tap("Personal")
        shown("Nothing is tagged “Personal” yet. Open a recording and tap “Add tag” under its title.")
        tap("Garden")
        shown("Gärtnerei")

        press("More")
        tap("Settings")
        fun remove() {
            ui.waitUntil(10_000) { ui.onAllNodesWithContentDescription("Delete the tag Garden").fetchSemanticsNodes().isNotEmpty() }
            ui.onNodeWithContentDescription("Delete the tag Garden").performScrollTo()
            press("Delete the tag Garden")
        }
        remove()
        tap("Undo")
        ui.waitUntil(10_000) { runBlocking { graph.library.dao.tagsOf("r1") }.size == 2 }
        remove()
        ui.waitUntil(10_000) { runBlocking { graph.library.dao.tagsOf("r1") }.size == 1 }
        press("Back")
        shown("Gärtnerei")
        assertTrue(ui.onAllNodesWithText("Garden").fetchSemanticsNodes().isEmpty())
    }

    @Test fun `summaries for every new recording are switched on and off in the settings`() {
        tap("Skip for now")
        // Without its key, which only a phone can store: paired as far as the screens know, and never reached.
        ui.activity.getSharedPreferences("settings", android.content.Context.MODE_PRIVATE).edit().putString("hubName", "Marta's MacBook").commit()
        graph.prefs.update { it }
        press("More")
        tap("Settings")
        tap("Your Mac")
        tap("Summarise every new recording")
        assertTrue(graph.prefs.settings.value.macAuto)
        val r = recording()
        graph.autoSummaries.transcribed(r.id)
        shown("1 recording is waiting for your Mac")
        tap("Summarise every new recording")
        assertFalse(graph.prefs.settings.value.macAuto)
        assertTrue(graph.prefs.settings.value.macQueue.isEmpty())
    }

    private fun counter(text: String) = ui.waitUntil("counter $text", 10_000) { ui.onAllNodesWithText(text).fetchSemanticsNodes().isNotEmpty() }

    @Test fun `finds a word far down a transcript and goes from one to the next`() {
        tap("Skip for now")
        recording(List(120) { i -> if (i % 40 == 39) "Zeile $i, die Gärtnerei ruft an." else "Zeile $i, nichts Besonderes, nur ein längerer Satz über das Wetter." })
        tap("Gärtnerei")
        tap("Transcript")
        press("Find in this transcript")
        ui.onNodeWithContentDescription("Find in this transcript").performTextInput("gartnerei")
        counter("1 / 3")
        fun visible(n: Int) = ui.waitUntil("line $n visible", 10_000) {
            ui.onAllNodesWithText("Zeile $n,", substring = true).fetchSemanticsNodes().any { it.boundsInRoot.height > 0 }
        }
        visible(39)
        press("Next"); counter("2 / 3"); visible(79)
        press("Next"); counter("3 / 3"); visible(119)
        press("Next"); counter("1 / 3"); visible(39)
        press("Previous"); counter("3 / 3")
        ui.onNodeWithContentDescription("Find in this transcript").performTextInput("x")
        counter("None")
        press("Close")
        shown("Notes")
        ui.onNodeWithContentDescription("Find in this transcript").assertIsDisplayed()
    }

    @Test fun `names appear with a second voice, or when asked for`() {
        tap("Skip for now")
        val r = recording(listOf("Eins.", "Zwei."))
        val lines = runBlocking { graph.library.dao.segments("r1", graph.library.dao.recording("r1")!!.revision) }
        val one = runBlocking { graph.library.addSpeaker("r1", null).also { graph.library.setSegmentSpeaker(lines.map { l -> l.id }, it.id) } }
        tap("Gärtnerei")
        tap("Transcript")
        shown("Eins. Zwei.")
        assertTrue("one voice, no name", ui.onAllNodesWithText("Speaker 1").fetchSemanticsNodes().isEmpty())

        press("More")
        tap("Name the speaker")
        shown("Who is this?")
        assertTrue("asked for", ui.onAllNodesWithText("Speaker 1").fetchSemanticsNodes().isNotEmpty())
        androidx.test.espresso.Espresso.pressBack()
        press("Back")

        tap("Gärtnerei")
        tap("Transcript")
        shown("Eins. Zwei.")
        assertTrue("hidden again", ui.onAllNodesWithText("Speaker 1").fetchSemanticsNodes().isEmpty())
        runBlocking { graph.library.setSegmentSpeaker(listOf(lines[1].id), graph.library.addSpeaker(r.id, "Marta").id) }
        shown("Marta")
        shown("Speaker 1")
        assertEquals(one.id, runBlocking { graph.library.dao.segments("r1", 1).first().speakerId })
    }

    private fun options(line: String) {
        ui.onNodeWithText(line, substring = true).performTouchInput { longClick(topLeft + androidx.compose.ui.geometry.Offset(20f, 20f)) }
        ui.waitForIdle()
        shown("Listen from here")
    }

    @Test fun `holding a line offers what can be done with it`() {
        tap("Skip for now")
        // The tests have no Android Keystore; that a key is there is all that matters here.
        ui.activity.getSharedPreferences("settings", android.content.Context.MODE_PRIVATE).edit().putString("aiKey", "unreadable").commit()
        graph.prefs.update { it }
        recording(listOf("Die Hecke braucht Wasser.", "Sonst nichts."))
        tap("Gärtnerei")
        tap("Transcript")
        options("Die Hecke")
        shown("0:00")
        tap("Add to Tasks")
        shown("Added to Tasks")
        val task = runBlocking { graph.library.dao.tasksOf("r1") }.single()
        assertEquals(listOf<Any?>("Die Hecke braucht Wasser.", 0L), listOf(task.text, task.timeMs))
        tap("Undo")
        ui.waitUntil(10_000) { runBlocking { graph.library.dao.tasksOf("r1") }.isEmpty() }

        options("Die Hecke")
        tap("Bookmark")
        ui.waitUntil(10_000) { runBlocking { graph.library.dao.bookmarks("r1") }.size == 1 }

        options("Die Hecke")
        tap("Correct this line")
        ui.waitUntil(10_000) { ui.onAllNodesWithText("Save").fetchSemanticsNodes().isNotEmpty() }
        androidx.test.espresso.Espresso.pressBack()

        options("Die Hecke")
        tap("Ask Claude about this")
        ui.waitUntil(10_000) { ui.onAllNodesWithContentDescription("Your question").fetchSemanticsNodes().isNotEmpty() }
        ui.onNodeWithContentDescription("Your question").assertTextContains("“Die Hecke braucht Wasser.”", substring = true)
        press("Back")

        runBlocking { graph.library.updateFlags("r1") { it.copy(keepLocal = true) } }
        options("Die Hecke")
        assertTrue("stays on this phone", ui.onAllNodesWithText("Ask Claude about this").fetchSemanticsNodes().isEmpty())
    }

    @Test fun `the language under the title can be changed`() {
        tap("Skip for now")
        recording()
        tap("Gärtnerei")
        shown("German")
        press("More")
        assertTrue("only in one place", ui.onAllNodesWithText("Language").fetchSemanticsNodes().isEmpty())
        androidx.test.espresso.Espresso.pressBack()
        tap("German")
        shown("Italian")
    }

    @Test fun `what was open survives being recreated`() {
        tap("Skip for now")
        recording()
        tap("Gärtnerei")
        tap("Transcript")
        ui.activityRule.scenario.recreate()
        shown("Die Hecke braucht Wasser.")
        assertEquals("Gärtnerei", runBlocking { graph.library.dao.recording("r1")!!.title })
    }

    @Test fun `another app can't share this app's own files`() {
        ui.activityRule.scenario.onActivity { a ->
            a.startActivity(Intent(a, MainActivity::class.java))
            val own = android.net.Uri.parse("content://${a.packageName}.files/audio/x.wav")
            androidx.test.platform.app.InstrumentationRegistry.getInstrumentation().callActivityOnNewIntent(a, Intent(Intent.ACTION_SEND).putExtra(Intent.EXTRA_STREAM, own))
        }
        ui.onNodeWithText("Connect Pocket").assertIsDisplayed()
    }
}
