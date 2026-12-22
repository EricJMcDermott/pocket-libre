package org.pocketlibre.android

import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long
import org.junit.After
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.pocketlibre.android.data.JobRow
import org.pocketlibre.android.desktop.DesktopSync
import org.pocketlibre.android.desktop.MacState
import org.pocketlibre.core.Companion
import org.pocketlibre.core.sync.PairingInvite
import org.pocketlibre.core.text
import org.pocketlibre.core.transcript.Segment
import org.robolectric.RobolectricTestRunner
import java.io.File
import java.security.MessageDigest

/** Two phones' data layers and the real companion, talking TLS over the loopback. */
@RunWith(RobolectricTestRunner::class)
class DesktopSyncTest {
    @get:Rule val folder = TemporaryFolder()
    private val mac by lazy { Companion(folder.newFolder()) }
    private val phones = mutableListOf<Pair<Bench, DesktopSync>>()
    @After fun down() { phones.forEach { it.second.stop(); it.first.close() }; mac.close() }

    private fun phone(id: String): Pair<Bench, DesktopSync> {
        val b = Bench("prefs-$id")
        return (b to DesktopSync(b.scope, b.library, b.files, b.prefs, findMac = { null }, retryMs = 50)).also(phones::add)
    }
    private suspend fun DesktopSync.pairHere() = pair(PairingInvite.parse(mac.invite().text("qr"))!!.copy(hosts = listOf("127.0.0.1"))) {}
    private suspend fun Bench.talk(vararg lines: String) = recording().also { r ->
        val rev = library.beginTranscript(r.id)
        library.commitWindow(r.id, rev, 0, lines.mapIndexed { i, t -> Segment(i * 2_000L, i * 2_000L + 1_500, t) }, JobRow("j" + r.id, r.id, "transcribe", "running", createdAt = 0))
        library.finishTranscript(r.id, rev, "de")
    }
    private fun JsonObject.rev(field: String) = getValue("revs").jsonObject.getValue(field).jsonPrimitive.long
    private suspend fun note(b: Bench, id: String) = b.dao.recording(id)!!.note

    @Test fun `everything but audio and secrets reaches the Mac, and edits come back`() = runBlocking {
        val (b, sync) = phone("a")
        b.prefs.setAiKey("SECRET-AI-KEY")
        val r = b.talk("Guten Morgen", "Wir liefern am Neunten")
        b.library.setNote(r.id, "Notiz")
        b.library.addSpeaker(r.id, "Marta")
        b.library.addTask("Anrufen", r.id)
        b.library.addBookmark(r.id, 1_000, "Preis")
        sync.pairHere()
        eventually("all there") { mac.recording(r.id)?.let { it.getValue("segments").jsonArray.size == 2 && it.getValue("tasks").jsonArray.size == 1 && it.getValue("bookmarks").jsonArray.size == 1 } == true }
        eventually("nothing waiting") { b.library.sync.pending(10).isEmpty() }
        val there = mac.recording(r.id)!!
        assertEquals("Notiz", there.text("note"))
        assertEquals("false", there.text("audio"))
        val stored = mac.home.walk().filter { it.isFile }.map { it.readBytes().toString(Charsets.ISO_8859_1) }.joinToString("")
        assertFalse("SECRET-AI-KEY" in stored || "0123456789" in stored)

        val line = there.getValue("segments").jsonArray[1].jsonObject
        val start = System.nanoTime()
        mac.edit("segment", line.text("id"), r.id, "text", "Wir liefern am Zehnten", line.rev("text"))
        eventually("on the phone") { b.dao.segment(line.text("id"))!!.text == "Wir liefern am Zehnten" }
        val seconds = (System.nanoTime() - start) / 1e9
        println("Mac to phone: %.2f s".format(seconds))
        assertTrue("within three seconds, took $seconds", seconds < 3)
        assertEquals("found by its new text", r.id, b.library.search("Zehnten").single().recording.id)
        val back = System.nanoTime()
        b.library.setNote(r.id, "Neue Notiz")
        eventually("on the Mac") { mac.recording(r.id)!!.text("note") == "Neue Notiz" }
        println("Phone to Mac: %.2f s".format((System.nanoTime() - back) / 1e9))
        assertTrue((System.nanoTime() - back) / 1e9 < 3)
    }

    @Test fun `edits made apart are merged or kept as two versions, across a restart`() = runBlocking {
        val (b, sync) = phone("a")
        val r = b.talk("eins")
        sync.pairHere()
        b.library.setNote(r.id, "Anfang")
        eventually("start") { mac.recording(r.id)?.text("note") == "Anfang" && b.library.sync.pending(5).isEmpty() }
        sync.stop()
        val before = mac.recording(r.id)!!
        mac.edit("recording", r.id, r.id, "note", "Mac", before.rev("note"))
        mac.edit("recording", r.id, r.id, "title", "Titel vom Mac", before.rev("title"))
        b.library.setNote(r.id, "Telefon")
        val task = b.library.addTask("Unterwegs notiert", r.id)
        mac.stop(); mac.start()
        sync.start()
        eventually("clash known here") { b.library.sync.conflict("recording", r.id, "note") != null }
        eventually("other field merged") { b.dao.recording(r.id)!!.title == "Titel vom Mac" }
        eventually("offline task arrived") { mac.get("tasks").getValue("tasks").jsonArray.any { it.jsonObject.text("id") == task.id } }
        val clash = b.library.sync.conflict("recording", r.id, "note")!!
        assertEquals(setOf("Mac", "Telefon"), setOf(clash.current, clash.other))
        assertEquals(1, mac.recording(r.id)!!.getValue("conflicts").jsonArray.size)
        b.library.resolveConflict(clash, "Mac und Telefon")
        eventually("settled on both") { mac.recording(r.id)!!.let { it.text("note") == "Mac und Telefon" && it.getValue("conflicts").jsonArray.isEmpty() } }
        assertEquals("Mac und Telefon", note(b, r.id))
    }

    @Test fun `a deleted task does not come back, and the phone keeps recordings removed on the Mac`() = runBlocking {
        val (b, sync) = phone("a")
        val r = b.talk("eins")
        val t = b.library.addTask("Weg damit", r.id)
        sync.pairHere()
        eventually("there") { mac.recording(r.id)?.getValue("tasks")?.jsonArray?.size == 1 && b.library.sync.pending(5).isEmpty() }
        sync.stop()
        b.library.editTask(t.id, "Doch nicht weg")
        mac.post("edit", """{"ops":[{"entity":"task","entityId":"${t.id}","recordingId":"${r.id}","kind":"delete"}]}""")
        sync.start()
        eventually("gone here too") { b.dao.task(t.id) == null }
        assertTrue(mac.get("tasks").getValue("tasks").jsonArray.isEmpty())
        mac.post("edit", """{"ops":[{"entity":"recording","entityId":"${r.id}","recordingId":"${r.id}","kind":"delete"}]}""")
        b.library.setNote(r.id, "still here")
        eventually("sent") { b.library.sync.pending(5).isEmpty() }
        assertNull(mac.recording(r.id))
        assertEquals("still here", note(b, r.id))
        assertTrue(b.files.audioFile(r).exists())
    }

    @Test fun `audio goes over only when asked, and unchanged`() = runBlocking {
        val (b, sync) = phone("a")
        val data = ByteArray(2_500_000) { (it * 31).toByte() }
        val plain = b.talk("eins")
        val r = plain.copy(sizeBytes = data.size.toLong(), sha256 = MessageDigest.getInstance("SHA-256").digest(data).joinToString("") { "%02x".format(it) })
        b.files.audioFile(r).writeBytes(data)
        b.dao.update(b.dao.recording(r.id)!!.copy(sizeBytes = r.sizeBytes, sha256 = r.sha256))
        sync.pairHere()
        eventually("notes") { mac.recording(r.id) != null }
        assertFalse(File(mac.home, "audio/${r.id}").exists())
        sync.setAudio(true)
        eventually("audio") { mac.recording(r.id)!!.text("audio") == "true" }
        assertArrayEquals(data, File(mac.home, "audio/${r.id}").readBytes())
    }

    @Test fun `unpairing from either end stops it, and both keep their notes`() = runBlocking {
        val (a, syncA) = phone("a"); val (b, syncB) = phone("b")
        val ra = a.talk("vom ersten"); val rb = b.talk("vom zweiten")
        syncA.pairHere(); syncB.pairHere()
        eventually("both there") { mac.recording(ra.id) != null && mac.recording(rb.id) != null }
        assertNotEquals(a.prefs.deviceId, b.prefs.deviceId)
        mac.post("forget", """{"id":"${a.prefs.deviceId}"}""")
        eventually("told so") { syncA.status.value.state == MacState.REVOKED }
        assertNull(a.prefs.hub())
        a.library.setNote(ra.id, "nur hier")
        assertEquals("nothing is queued without a Mac", 0, a.library.sync.pending(5).size)
        syncB.unpair()
        assertEquals(MacState.UNPAIRED, syncB.status.value.state)
        eventually("no phones") { mac.get("library").getValue("phones").jsonArray.isEmpty() }
        assertNotNull(mac.recording(ra.id)); assertNotNull(b.dao.recording(rb.id))
    }
}
