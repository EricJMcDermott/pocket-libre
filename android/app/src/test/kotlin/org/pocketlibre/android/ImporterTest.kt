package org.pocketlibre.android

import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.pocketlibre.android.data.Added
import org.pocketlibre.android.data.ImportException
import org.pocketlibre.android.data.SourceMap
import org.robolectric.RobolectricTestRunner
import java.io.IOException
import java.io.InputStream

@RunWith(RobolectricTestRunner::class)
class ImporterTest {
    private val b = Bench()
    @After fun close() = b.close()
    private fun add(text: String, name: String = "Talk.mp3") = runBlocking { b.importer.fromStream(text.byteInputStream(), name) }
    private fun leftovers() = b.files.incoming.listFiles().orEmpty().map { it.name }

    @Test fun `keeps the exact bytes and names`() = runBlocking {
        val r = b.dao.recording(add("some audio", "Kitchen talk.mp3").id)!!
        assertEquals("some audio", b.files.audioFile(r).readText())
        assertEquals("Kitchen talk", r.title)
        assertEquals(b.files.sha256(b.files.audioFile(r)), r.sha256)
        val dated = b.dao.recording(add("other audio", "20261203091500.mp3").id)!!
        assertFalse("a machine's name is no title", dated.titled)
        assertEquals(java.time.Instant.parse("2026-12-03T09:15:00Z").toEpochMilli(), dated.startedAt)
        assertTrue(leftovers().isEmpty())
    }

    @Test fun `the same file twice is one recording`() = runBlocking {
        val first = add("same")
        assertEquals(Added.AlreadyThere(first.id), add("same", "copy.mp3"))
        assertEquals(1, b.dao.allRecordings().size)
        assertEquals(1, b.files.audio.listFiles()!!.size)
    }

    @Test fun `bad input leaves nothing behind`() {
        assertThrows(ImportException::class.java) { add("bad data") }
        assertThrows(ImportException::class.java) { add("") }
        val broken = object : InputStream() { var n = 0; override fun read(): Int = if (n++ < 100) 65 else throw IOException("unplugged") }
        assertThrows(ImportException::class.java) { runBlocking { b.importer.fromStream(broken, "x.mp3") } }
        assertThrows(ImportException::class.java) { runBlocking { b.importer.fromStream("x".byteInputStream(), "x.mp3", size = 3L shl 30) } }
        assertTrue(leftovers().isEmpty() && b.files.audio.listFiles()!!.isEmpty())
        assertTrue(runBlocking { b.dao.allRecordings() }.isEmpty())
    }

    @Test fun `a cut off transfer is refused`() {
        val part = b.files.partFile("p").apply { writeBytes(ByteArray(8_000)) } // two seconds
        assertThrows(ImportException::class.java) { runBlocking { b.importer.fromRecorder(part, SourceMap("rec", "20261203", "20261203091500", 60, null), 1) } }
        assertTrue(runBlocking { b.dao.sources("rec") }.isEmpty())
    }

    @Test fun `a crash between file and database is repaired`() = runBlocking {
        val id = add("precious").id
        val r = b.dao.recording(id)!!
        // As if the process had died right after the file was in place.
        val manifest = """{"id":"$id","title":"Talk","titled":true,"startedAt":${r.startedAt},"createdAt":1,"durationMs":2,"fileName":"${r.fileName}","sizeBytes":8,"sha256":"${r.sha256}","mime":"audio/mpeg","source":"file","originalName":"Talk.mp3"}"""
        b.dao.deleteRecording(id)
        b.files.manifest(id).apply { writeText(manifest); setLastModified(1_000) }
        b.files.partFile("half").apply { writeText("half a file"); setLastModified(1_000) }
        b.files.audio.resolve("orphan.mp3").writeText("deleted, but the file was still there")
        assertEquals(listOf(id), b.importer().recover())
        assertEquals("precious", b.files.audioFile(b.dao.recording(id)!!).readText())
        assertTrue(leftovers().isEmpty())
        assertEquals(listOf(r.fileName), b.files.audio.list()!!.toList())
        assertTrue("a second start changes nothing", b.importer().recover().isEmpty())
    }
}
