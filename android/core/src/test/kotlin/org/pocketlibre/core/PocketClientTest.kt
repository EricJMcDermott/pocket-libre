package org.pocketlibre.core

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.*
import org.junit.Test
import org.pocketlibre.core.protocol.*
import java.io.ByteArrayOutputStream
import java.time.Instant
import kotlin.random.Random

class PocketClientTest {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val fast = Timing(reply = 300, listing = 300, listingRetryPause = 5, betweenListings = 1, fileRequest = 400, stall = 300, afterOff = 60, fragment = 20)
    @After fun done() = scope.cancel()

    private val audio = Random(7).nextBytes(4096 * 3 + 777)
    private fun recorder(data: ByteArray = audio) = FakeRecorder(mapOf(("20261203" to "20261203091500") to (4 to data)))
    private val remote = RemoteRecording("20261203", "20261203091500", 4)

    @Test fun `login and unsolicited message in one notification`() = runBlocking {
        val r = recorder().apply { joinNotifications = true }
        val c = PocketClient(r, scope, fast)
        assertEquals(LoginResult.ACCEPTED, c.login("ABCDEFGH12345678"))
        assertTrue(c.log.since(0).contains("MCU&BLE&30"))
    }

    @Test fun `a bound recorder refuses another key`() = runBlocking {
        val c = PocketClient(recorder().apply { boundKey = "ORIGINALKEY00000" }, scope, fast)
        assertEquals(LoginResult.REFUSED, c.login("ABCDEFGH12345678"))
    }

    @Test fun `info and clock use the documented commands`() = runBlocking {
        val r = recorder()
        val c = PocketClient(r, scope, fast)
        val i = c.info()
        assertEquals(RecorderInfo(78, "1.8.9", "V9", 52000, 59000, "AABBCCDDEEFF", 0), i)
        assertTrue(c.setClock(Instant.parse("2026-12-03T09:15:00Z")))
        assertEquals("T&20261203091500", r.commands.last())
    }

    @Test fun `lists everything`() = runBlocking {
        val l = PocketClient(recorder(), scope, fast).listAll()
        assertTrue(l.complete)
        assertEquals(listOf(remote), l.recordings)
        assertEquals(Instant.parse("2026-12-03T09:15:00Z").toEpochMilli(), l.recordings[0].startedAtMillis)
    }

    @Test fun `a listing without its end is retried, then called incomplete`() = runBlocking {
        assertTrue(PocketClient(recorder().apply { omitListEnd = 1 }, scope, fast).listAll().complete)
        val l = PocketClient(recorder().apply { omitListEnd = 9 }, scope, fast).listAll()
        assertFalse(l.complete)
        assertEquals(listOf("20261203"), l.incompleteDates)
        assertEquals("what was seen is still reported", 1, l.recordings.size)
        assertFalse(PocketClient(recorder().apply { omitDirsSum = true }, scope, fast).listAll().complete)
    }

    @Test fun `unsafe names never become recordings`() {
        val l = PocketClient.parseListing(listOf("MCU&F&20261203&../../x&3", "MCU&F&20261203&ok&3", "MCU&LIST&2"))
        assertEquals(listOf("ok"), l.recordings.map { it.name })
        assertTrue(l.complete)
    }

    private fun download(r: FakeRecorder): Pair<DownloadStats, ByteArray> = runBlocking {
        val out = ByteArrayOutputStream()
        PocketClient(r, scope, fast).download(remote, { out.write(it) }) to out.toByteArray()
    }

    @Test fun `download is byte exact`() {
        val (s, d) = download(recorder())
        assertTrue(s.verified)
        assertArrayEquals(audio, d)
        assertEquals(0, s.duplicates)
    }

    @Test fun `repeated silence is not mistaken for duplicates`() {
        val silence = ByteArray(4096 * 4)
        val (s, d) = download(recorder(silence))
        assertArrayEquals(silence, d)
        assertEquals(0, s.duplicates)
    }

    @Test fun `duplicate block tails of 1_8_9 are dropped`() {
        val filterOut = ByteArrayOutputStream()
        val f = DuplicateFilter { filterOut.write(it) }
        for (block in audio.asList().chunked(4096)) {
            val packets = block.chunked(244).map { it.toByteArray() }
            packets.forEach(f::accept)
            if (block.size == 4096) f.accept(packets.last())
        }
        assertArrayEquals(audio, filterOut.toByteArray())
        assertEquals(3L * (4096 % 244), f.duplicates)
        assertEquals(audio.size.toLong(), f.written)
    }

    @Test fun `a stall is not a verified file`() {
        val (s, _) = download(recorder().apply { dropAudioAfter = 5000 })
        assertFalse(s.verified)
        assertFalse(s.ended)
    }

    @Test fun `a lost connection fails the download`() {
        val e = runCatching { download(recorder().apply { disconnectAfter = 5000 }) }.exceptionOrNull()
        assertTrue("$e", e is PocketException)
    }

    @Test fun `a full disk surfaces as itself`() = runBlocking {
        val e = runCatching { PocketClient(recorder(), scope, fast).download(remote, { throw java.io.IOException("ENOSPC") }) }.exceptionOrNull()
        assertEquals("ENOSPC", e?.message)
    }

    @Test fun `messages spanning notifications are joined`() {
        val a = MessageAssembler()
        assertEquals(emptyList<String>(), a.accept("MCU&F&2026".toByteArray(), 10))
        assertEquals(listOf("MCU&F&20261203&x&3", "MCU&LIST&1"), a.accept("1203&x&3MCU&LIST&1".toByteArray(), 40))
        a.accept("MCU&BAT&7".toByteArray(), 9)
        assertEquals(listOf("MCU&BAT&7"), a.flush())
    }

    @Test fun `names and keys`() {
        assertNotNull(RemoteRecording.parseName("PH261203091500"))
        assertNull(RemoteRecording.parseName("20000101000000"))
        assertNull(RemoteRecording.parseName("20261399000000"))
        assertTrue(Pocket.isValidSessionKey(Pocket.newSessionKey()))
        assertFalse(Pocket.isSafeId(".."))
        assertEquals(1, WifiSupport.of("1.7.2", "V9").filesPerSession)
        assertEquals(2, WifiSupport.of("1.8.9", "v9").filesPerSession)
        assertFalse(WifiSupport.of("1.9.0", "V9").supported)
        assertFalse(WifiSupport.of("1.8.9", "V8").supported)
        assertFalse(WifiSupport.of(null, null).supported)
    }
}
