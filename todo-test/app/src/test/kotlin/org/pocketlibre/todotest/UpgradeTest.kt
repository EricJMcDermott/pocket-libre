package org.pocketlibre.todotest

import androidx.test.core.app.ApplicationProvider
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.pocketlibre.todotest.core.Marks
import org.pocketlibre.todotest.core.Models
import org.pocketlibre.todotest.core.Scores
import org.pocketlibre.todotest.core.run
import org.pocketlibre.todotest.core.transcript
import org.pocketlibre.todotest.models.Held
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.io.RandomAccessFile

/** Opens what 0.1 left behind. `book-0.1.json` was written by the code of 0.1, with real answers and marks set. */
@RunWith(RobolectricTestRunner::class)
@Config(application = App::class)
class UpgradeTest {
    private val app: App = ApplicationProvider.getApplicationContext()
    private val file = File(app.noBackupFilesDir, "book.json")
    private val old = javaClass.getResource("/book-0.1.json")!!.readText()

    /** Everything in [old] is in [new] with the same value; [new] may say more. */
    private fun same(old: JsonElement, new: JsonElement?, at: String) {
        when (old) {
            is JsonObject -> old.forEach { (key, value) -> same(value, (new as JsonObject)[key], "$at.$key") }
            is JsonArray -> { assertEquals(at, old.size, (new as JsonArray).size); old.forEachIndexed { i, value -> same(value, new[i], "$at[$i]") } }
            else -> assertEquals(at, old, new)
        }
    }

    @Test fun `marks, transcripts and models of 0_1 are all still there`() {
        file.apply { parentFile!!.mkdirs(); writeText(old) }
        val gemma = Models.all.first { it.id == "gemma-4-e2b" }
        val lfm = Models.all.first { it.id == "lfm3-1.7b" }
        val models = File(app.noBackupFilesDir, "models").apply { mkdirs() }
        RandomAccessFile(File(models, gemma.file), "rw").use { it.setLength(gemma.bytes) }
        File(models, lfm.file + ".part").writeBytes(ByteArray(1_000))
        File(app.noBackupFilesDir, "prepared/${gemma.id}").apply { mkdirs() }.resolve("weights").writeBytes(ByteArray(500))

        assertEquals(Held.Ready(gemma.bytes + 500), app.downloads.held.value[gemma.id])
        assertEquals("a half download goes on", Held.Paused(1_000, null), app.downloads.held.value[lfm.id])

        val book = app.desk.book.value
        assertEquals("practice is not added twice", 3, book.transcripts.count { it.practice })
        assertEquals(listOf("Kuchen mitbringen", "Kuchen backen"), book.run("run-0")!!.done!!.map { it.task }.filter { "Kuchen" in it })
        assertTrue(book.runs.all { it.done != null && it.repeat == null && it.prompt == 4 })

        val score = Scores.of(book).first { it.model == gemma.id && it.language.code == "de" }
        assertEquals("the marks of 0.1 count as before", listOf(4, 3, 5, 3), listOf(score.suggested, score.right, score.truths, score.found))
        assertEquals("nothing waits to be marked again", 0, score.unmarked)

        val cake = book.run("run-0")!!.done!!.first { it.task == "Kuchen backen" }
        app.desk.change { Marks.right(it, "run-0", cake.id, "new") }
        val after = app.desk.book.value
        assertEquals("missed-cake", after.run("run-0")!!.done!!.first { it.id == cake.id }.truth)
        assertEquals(5, after.transcript("de4")!!.truths.size)
        val now = Scores.of(after).first { it.model == gemma.id && it.language.code == "de" }
        assertEquals(listOf(3, 4, 1), listOf(now.found, now.foundWithDone, now.stillToDo))

        val until = System.currentTimeMillis() + 5_000
        while ("\"done\"" !in file.readText()) { check(System.currentTimeMillis() < until); Thread.sleep(20) }
        same(Json.parseToJsonElement(old), Json.parseToJsonElement(file.readText()), "book")
    }
}
