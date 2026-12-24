package org.pocketlibre.android

import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.pocketlibre.android.data.JobRow
import org.pocketlibre.android.data.Recording
import org.pocketlibre.core.sync.OpResult
import org.pocketlibre.core.sync.SyncChange
import org.pocketlibre.core.transcript.Segment
import org.pocketlibre.core.transcript.SpokenSegment
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class LibraryTest {
    private val b = Bench()
    private val lib = b.library
    @After fun close() = b.close()

    private fun line(at: Long, text: String) = Segment(at, at + 1_000, text)
    private suspend fun transcribe(r: Recording, vararg lines: String): Int {
        val rev = lib.beginTranscript(r.id)
        lib.commitWindow(r.id, rev, 0, lines.mapIndexed { i, t -> line(i * 2_000L, t) }, JobRow("j", r.id, JobRow.TRANSCRIBE, JobRow.RUNNING, createdAt = 0))
        lib.finishTranscript(r.id, rev, "de")
        return rev
    }
    private suspend fun texts(id: String) = b.dao.recording(id)!!.let { r -> b.dao.segments(id, r.revision).map { it.text } }

    @Test fun `finds words in every kind of text, with umlauts and by their beginning`() = runBlocking {
        val r = b.recording(title = "Gärtnerei")
        transcribe(r, "Die Hecke braucht Wasser", "vor allem im Sommer")
        lib.setNote(r.id, "Rechnung prüfen")
        lib.addBookmark(r.id, 1500, "Preis der Hecke")
        val voice = lib.addSpeaker(r.id, "Marta")
        assertEquals(listOf("bookmark", "segment"), lib.search("hecke").single().hits.map { it.kind })
        assertEquals(0L, lib.search("hecke").single().hits.last().timeMs)
        assertEquals("note", lib.search("prüf").single().hits.single().kind)
        assertEquals("title", lib.search("gärtn").single().hits.single().kind)
        assertEquals("speaker", lib.search("marta").single().hits.single().kind)
        val task = lib.addTask("Mulch bestellen", r.id)
        assertEquals("task", lib.search("mulch").single().hits.single().kind)
        lib.editTask(task.id, "Rindenmulch holen")
        assertEquals("task", lib.search("rinden").single().hits.single().kind)
        assertTrue(lib.search("bestellen").isEmpty())
        lib.deleteTask(task.id)
        assertTrue(lib.search("rinden").isEmpty())
        assertTrue(lib.search("Hecke Zebra").isEmpty())
        assertTrue("odd input is harmless", lib.search("\"* OR (").isEmpty())
        lib.renameSpeaker(voice.id, "Anna")
        assertTrue(lib.search("marta").isEmpty())
    }

    @Test fun `a new transcript keeps corrections, names, notes and tasks`() = runBlocking {
        val r = b.recording()
        transcribe(r, "wir liefern am neunten", "das ist gut")
        val first = b.dao.segments(r.id, 1).first()
        lib.editSegment(first.id, "Wir liefern am Neunten.")
        val task = lib.addTask("Anrufen", r.id, first.id, first.startMs)
        lib.setNote(r.id, "meins")
        val rev = transcribe(r, "wir lieben neun", "das ist sehr gut")
        assertEquals(2, rev)
        assertEquals(listOf("Wir liefern am Neunten.", "das ist sehr gut"), texts(r.id))
        assertEquals("the correction is still the same line", first.id, b.dao.segments(r.id, 2).first().id)
        assertEquals("meins", b.dao.recording(r.id)!!.note)
        assertEquals(task.id, b.dao.tasksOf(r.id).single().id)
        assertEquals("nothing is left of the old one", 0, b.dao.segments(r.id, 1).size)
        assertTrue(lib.search("lieben").isEmpty())
    }

    @Test fun `voices are applied, renamed and merged without losing lines`() = runBlocking {
        val r = b.recording()
        val rev = transcribe(r, "eins", "zwei", "drei")
        val rows = b.dao.segments(r.id, rev)
        fun spoken(vararg who: Int?) = rows.mapIndexed { i, s -> s.id to listOf(SpokenSegment(Segment(s.startMs, s.endMs, s.text), who[i], false)) }.toMap()
        lib.applySpeakers(r.id, rev, spoken(0, 1, null))
        val (one, two) = b.dao.speakers(r.id)
        assertEquals(listOf("Speaker 1", "Speaker 2"), listOf(one.display, two.display))
        assertNull("a line nobody was heard on stays open", b.dao.segments(r.id, rev)[2].speakerId)
        lib.renameSpeaker(one.id, "Marta")
        lib.applySpeakers(r.id, rev, spoken(1, 0, 0))
        assertEquals("the named voice keeps its name although its number changed", "Marta", b.dao.speaker(b.dao.segments(r.id, rev)[0].speakerId!!)!!.name)
        val other = b.dao.speakers(r.id).single { it.name == null }
        lib.mergeSpeakers(other.id, one.id)
        assertEquals(setOf(one.id), b.dao.segments(r.id, rev).map { it.speakerId }.toSet())
        assertEquals(1, b.dao.speakers(r.id).size)
        assertEquals(listOf("eins", "zwei", "drei"), texts(r.id))
    }

    @Test fun `deleting removes everything here and says so to the Mac only if asked`() = runBlocking {
        lib.syncing = true
        val r = b.recording(); val keep = b.recording()
        transcribe(r, "geheim")
        lib.addTask("x", r.id)
        b.files.peaksFile(r.id).writeText("p")
        lib.delete(r.id, alsoOnMac = false)
        assertNull(b.dao.recording(r.id))
        assertTrue(b.dao.allTasks().isEmpty() && b.dao.segments(r.id, 1).isEmpty() && lib.search("geheim").isEmpty())
        assertFalse(b.files.audioFile(r).exists() || b.files.peaksFile(r.id).exists())
        assertTrue(b.files.audioFile(keep).exists())
        assertTrue(lib.sync.pending(100).none { it.recordingId == r.id })
        lib.delete(keep.id, alsoOnMac = true)
        assertEquals("delete", lib.sync.pending(100).single().kind)
    }

    private fun set(id: String, field: String, value: String, rev: Long, entity: String = "recording", rec: String = id, device: String = "mac") =
        SyncChange(rev, "set", entity, id, rec, field, value, rev, device)

    @Test fun `changes from the Mac arrive once and never undo a newer edit`() = runBlocking {
        val r = b.recording()
        lib.syncing = true
        lib.applyRemote(listOf(set(r.id, "note", "vom Mac", 5)), "phone")
        assertEquals("vom Mac", b.dao.recording(r.id)!!.note)
        lib.applyRemote(listOf(set(r.id, "note", "alt", 4)), "phone")
        assertEquals("vom Mac", b.dao.recording(r.id)!!.note)
        lib.setNote(r.id, "vom Telefon")
        lib.applyRemote(listOf(set(r.id, "note", "gleichzeitig", 6)), "phone")
        assertEquals("our edit isn't overwritten while it is on its way", "vom Telefon", b.dao.recording(r.id)!!.note)
        assertEquals(5, lib.sync.pending(10).single().baseRev)
        assertTrue("what came from the Mac isn't sent back", lib.sync.pending(10).none { it.value == "vom Mac" })
    }

    @Test fun `deleted things stay deleted`() = runBlocking {
        lib.syncing = true
        val r = b.recording()
        val t = lib.addTask("Anrufen", r.id)
        lib.deleteTask(t.id)
        lib.applyRemote(listOf(set(t.id, "text", "Anrufen!", 9, "task", r.id)), "phone")
        assertTrue(b.dao.allTasks().isEmpty())
        assertEquals("the unsent text is dropped with it", listOf("delete"), lib.sync.pending(100).filter { it.entityId == t.id }.map { it.kind })
    }

    @Test fun `an acknowledged edit moves later ones onto its revision`() = runBlocking {
        lib.syncing = true
        val r = b.recording()
        lib.sync.clearOutbox()
        lib.setNote(r.id, "a")
        val first = lib.sync.pending(1)
        lib.sync.markSent(first.map { it.seq })
        lib.setNote(r.id, "ab"); lib.setNote(r.id, "abc")
        assertEquals("typing on becomes one more change", 2, lib.sync.pending(10).size)
        lib.settle(first, listOf(OpResult(first[0].opId, OpResult.APPLIED, 7)))
        val rest = lib.sync.pending(10).single()
        assertEquals("abc" to 7L, rest.value to rest.baseRev)
    }

    @Test fun `a clash keeps both versions until one is chosen`() = runBlocking {
        lib.syncing = true
        val r = b.recording()
        lib.sync.clearOutbox()
        lib.setNote(r.id, "Telefon")
        lib.applyRemote(listOf(SyncChange(8, "conflict", "recording", r.id, r.id, "note", "Mac", 8, "mac", "Telefon", "phone")), "phone")
        val clash = lib.sync.conflict("recording", r.id, "note")!!
        assertEquals(Triple("Mac", "Telefon", true), Triple(clash.current, clash.other, clash.otherIsPhone))
        lib.sync.clearOutbox()
        lib.resolveConflict(clash, "Mac\n\nTelefon")
        assertNull(lib.sync.conflict("recording", r.id, "note"))
        assertEquals("Mac\n\nTelefon", b.dao.recording(r.id)!!.note)
        assertEquals(8, lib.sync.pending(10).single().baseRev)
    }
}
