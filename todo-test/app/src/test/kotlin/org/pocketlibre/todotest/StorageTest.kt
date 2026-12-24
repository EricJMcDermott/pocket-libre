package org.pocketlibre.todotest

import android.content.ContentResolver
import android.content.Intent
import android.net.Uri
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.pocketlibre.todotest.core.Book
import org.pocketlibre.todotest.core.Chip
import org.pocketlibre.todotest.core.Language
import org.pocketlibre.todotest.core.Line
import org.pocketlibre.todotest.core.Run
import org.pocketlibre.todotest.core.Transcript
import org.pocketlibre.todotest.core.Trouble
import org.pocketlibre.todotest.data.Desk
import org.pocketlibre.todotest.data.Incoming
import org.pocketlibre.todotest.data.Samples
import org.pocketlibre.todotest.data.Unreadable
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import java.io.ByteArrayInputStream
import java.io.File

@RunWith(RobolectricTestRunner::class)
class StorageTest {
    @get:Rule val folder = TemporaryFolder()
    private val resolver: ContentResolver = ApplicationProvider.getApplicationContext<android.app.Application>().contentResolver

    private fun waitFor(what: () -> Boolean) {
        val until = System.currentTimeMillis() + 5_000
        while (!what()) { check(System.currentTimeMillis() < until) { "timed out" }; Thread.sleep(20) }
    }

    @Test fun `marks survive, and a run cut off with the app is not left hanging`() {
        val file = File(folder.root, "book.json")
        val scope = CoroutineScope(Job() + Dispatchers.Default)
        val transcript = Transcript("t", "Küche", Language.GERMAN, 5, listOf(Line(1, "Hallo.")))
        Desk(file, scope).change { Book(listOf(transcript), listOf(Run("r", "t", "lfm3-1.7b", 9, chip = Chip.GPU, totalParts = 2))) }
        waitFor { file.exists() && file.length() > 50 }
        val again = Desk(file, scope).book.value
        assertEquals(transcript, again.transcripts.single())
        assertEquals(Trouble.INTERRUPTED, again.runs.single().failures.single().kind)
        assertTrue(again.runs.single().stopped)
    }

    @Test fun `a change made right after opening is saved too`() = repeat(300) { round ->
        val file = File(folder.root, "$round.json")
        Desk(file, CoroutineScope(Job() + Dispatchers.Default)).change { Book(gpuFailed = setOf("m$round")) }
        waitFor { file.exists() && "m$round" in file.readText() }
    }

    @Test fun `an unreadable file is put aside instead of being lost`() {
        val file = File(folder.root, "book.json").apply { writeText("{broken") }
        assertEquals(Book(), Desk(file, CoroutineScope(Job())).book.value)
        assertEquals("{broken", File(folder.root, "book.json.unreadable").readText())
    }

    private fun shared(bytes: ByteArray): Intent {
        val uri = Uri.parse("content://org.pocketlibre.android.share/Kitchen.txt")
        shadowOf(resolver).registerInputStream(uri, ByteArrayInputStream(bytes))
        return Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_STREAM, uri)
    }

    @Test fun `what Pochette shares becomes a draft`() {
        val draft = Incoming(resolver).from(shared("Kitchen plans\n12 December 2026 · 1:04\n\n[0:01] I will call the plumber and then we see.\n[0:05] Good.\n".encodeToByteArray()))!!
        assertEquals("Kitchen plans", draft.title)
        assertEquals(listOf("I will call the plumber and then we see.", "Good."), draft.lines.map { it.text })
        assertEquals(Language.ENGLISH, draft.language)
    }

    @Test fun `sound files and huge files are refused in plain words`() {
        assertThrows(Unreadable::class.java) { Incoming(resolver).from(shared(byteArrayOf(82, 73, 70, 70, 0, 0, 1))) }
        assertThrows(Unreadable::class.java) { Incoming(resolver).from(shared(ByteArray(5 * 1024 * 1024) { 'a'.code.toByte() })) }
    }

    @Test fun `shared text works, and opening the app normally brings nothing`() {
        assertEquals("Hallo du.", Incoming(resolver).from(Intent(Intent.ACTION_SEND).putExtra(Intent.EXTRA_TEXT, "Hallo du."))!!.lines.single().text)
        assertNull(Incoming(resolver).from(Intent(Intent.ACTION_MAIN)))
    }

    @Test fun `the practice conversations are there in all three languages`() {
        val samples = Samples.read(ApplicationProvider.getApplicationContext<android.app.Application>().assets)
        assertEquals(Language.entries.toSet(), samples.map { it.language }.toSet())
        for (sample in samples) assertEquals(sample.language, org.pocketlibre.todotest.core.LanguageGuess.of(sample.lines))
        assertTrue(samples.all { it.practice && it.lines.size > 10 })
    }
}
