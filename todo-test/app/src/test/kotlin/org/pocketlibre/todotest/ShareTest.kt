package org.pocketlibre.todotest

import android.app.Application
import android.content.Intent
import android.net.Uri
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.pocketlibre.todotest.core.Language
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.io.ByteArrayInputStream

/** The way Eric will really take: Pochette hands over a text file, and the whole app opens with it. */
@RunWith(RobolectricTestRunner::class)
@Config(application = App::class, sdk = [36], qualifiers = "w412dp-h915dp-420dpi")
class ShareTest {
    @get:Rule val compose = createEmptyComposeRule()
    private val app get() = ApplicationProvider.getApplicationContext<App>()

    @Test fun `a transcript shared as a file is kept under its name with speakers and times`() {
        val uri = Uri.parse("content://org.pocketlibre.app.share/exports/Umzug.txt")
        shadowOf((app as Application).contentResolver).registerInputStream(
            uri, ByteArrayInputStream("Umzug\n12. Dezember 2026 · 12:04\n\nMarta\n[0:48] Ich rufe morgen den Vermieter an und frage nach den Schlüsseln.\n\nEric\n[1:02] Gut, das ist dann erledigt.\n".toByteArray()),
        )
        val send = Intent(app, MainActivity::class.java).setAction(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_STREAM, uri)
        ActivityScenario.launch<MainActivity>(send).use {
            compose.onNodeWithText("Keep").performClick()
            compose.waitForIdle()
            val kept = app.desk.book.value.transcripts.single { !it.practice }
            assertEquals("Umzug", kept.title)
            assertEquals(Language.GERMAN, kept.language)
            assertEquals(listOf("Marta", "Eric"), kept.lines.map { it.speaker })
            assertEquals(listOf(48, 62), kept.lines.map { it.seconds })
            compose.onNodeWithText("Umzug").assertExists()
        }
    }

    @Test fun `an audio file by mistake is explained and nothing is kept`() {
        val uri = Uri.parse("content://org.pocketlibre.app.share/exports/a.mp3")
        shadowOf((app as Application).contentResolver).registerInputStream(uri, ByteArrayInputStream(byteArrayOf(1, 0, 2)))
        val send = Intent(app, MainActivity::class.java).setAction(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_STREAM, uri)
        ActivityScenario.launch<MainActivity>(send).use {
            compose.onNodeWithText("This isn't a text file. In Pochette, share the recording as Text.").assertExists()
            assertFalse(app.desk.book.value.transcripts.any { !it.practice })
        }
    }
}
