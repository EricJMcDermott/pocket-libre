package org.pocketlibre.android

import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.pocketlibre.android.data.Recording
import org.pocketlibre.android.data.RecorderRow
import org.pocketlibre.android.data.SourceMap
import org.pocketlibre.android.recorder.Found
import org.pocketlibre.android.recorder.Obstacle
import org.pocketlibre.android.recorder.Phase
import org.pocketlibre.android.recorder.Radio
import org.pocketlibre.android.recorder.RecorderManager
import org.pocketlibre.android.recorder.Removal
import org.pocketlibre.android.recorder.Removed
import org.pocketlibre.android.recorder.Trouble
import org.pocketlibre.core.FakeRecorder
import org.pocketlibre.core.protocol.HostWifi
import org.pocketlibre.core.protocol.PocketClient
import org.pocketlibre.core.protocol.PocketException
import org.pocketlibre.core.protocol.PocketLink
import org.pocketlibre.core.protocol.RemoteRecording
import org.pocketlibre.core.protocol.Timing
import org.robolectric.RobolectricTestRunner
import kotlin.random.Random

@RunWith(RobolectricTestRunner::class)
class RecorderManagerTest {
    private val b = Bench()
    @After fun close() = b.close()

    private val fast = Timing(reply = 300, listing = 300, listingRetryPause = 5, betweenListings = 1, fileRequest = 400, stall = 300, afterOff = 60, fragment = 20)
    // Two and four seconds at 32 kbit/s, as the importer here counts it.
    private val files = mapOf(("20261203" to "20261203091500") to (2 to Random(1).nextBytes(8_000)), ("20261204" to "20261204120000") to (4 to Random(2).nextBytes(16_000)))
    private val found = Found("AA:BB", "PKT01_1234", -50)
    private var onIt = files
    private val reports = mutableListOf<Removed>()
    private var key: String? = null
    private var tweak: FakeRecorder.() -> Unit = {}
    private val links = mutableListOf<FakeRecorder>()
    private var obstacle: Obstacle? = null
    private var reachable = true
    private var allowed = true
    @Volatile private var keeps = 0
    private val arrived = mutableListOf<Recording>()
    private var onArrival: () -> Unit = {}

    private val radio = object : Radio {
        override val permissions = emptyList<String>()
        override fun obstacle() = obstacle
        override fun scan(): Flow<List<Found>> = flowOf(listOf(found))
        override suspend fun connect(address: String, whenever: Boolean): PocketLink {
            links.lastOrNull()?.let { key = it.boundKey ?: key }
            if (!reachable && whenever) awaitCancellation()
            if (!reachable) throw PocketException("not there")
            return FakeRecorder(onIt, key).apply(tweak).also(links::add)
        }
        override fun wifi(): HostWifi = error("not used")
    }
    private val manager = RecorderManager(b.scope, radio, b.library, b.files, b.importer, b.vault, { arrived += it; onArrival() }, { reports += it }, { keeps++; allowed }, reconnectPauseMs = 5, makeClient = { l, s -> PocketClient(l, s, fast) })
    private suspend fun settled() = eventually("idle") { !manager.state.value.busy }
    private fun sentKeys() = links.flatMap { l -> l.commands.filter { it.startsWith("SK&") } }.toSet()

    @Test fun `pairs a fresh recorder and fetches everything, once`() = runBlocking {
        assertTrue(manager.pair(found)); settled()
        val row = b.dao.recorder()!!
        assertTrue(row.confirmed)
        assertEquals(78 to "1.8.9", row.battery to row.firmware)
        assertTrue("the key is stored sealed", row.sessionKey.startsWith("sealed:"))
        assertEquals("the same key on both connections", 1, sentKeys().size)
        assertEquals(2, manager.state.value.brought)
        assertEquals("newest first", listOf("20261204/20261204120000", "20261203/20261203091500"), arrived.map { it.originalName })
        val r = arrived.last()
        assertArrayEquals(files.values.first().second, b.files.audioFile(r).readBytes())
        assertEquals(java.time.Instant.parse("2026-12-03T09:15:00Z").toEpochMilli(), r.startedAt)

        manager.sync(); settled()
        assertEquals(0, manager.state.value.brought)
        assertEquals(2, b.dao.allRecordings().size)
        assertTrue("the second visit downloads nothing", links.last().commands.none { it.startsWith("U&") })
    }

    @Test fun `someone else's recorder is left alone`() = runBlocking {
        key = "VENDORKEY0000000"
        manager.pair(found); settled()
        assertEquals(Trouble.TAKEN, manager.state.value.trouble)
        assertNull("a key that opens nothing isn't kept", b.dao.recorder())
        assertEquals("one attempt, never another key", 1, links.sumOf { l -> l.commands.count { it.startsWith("SK&") } })
        assertEquals("VENDORKEY0000000", links.single().boundKey)
    }

    @Test fun `a paired recorder that refuses never gets a new key`() = runBlocking {
        manager.pair(found); settled()
        val mine = sentKeys().single()
        links.clear(); key = "RESETANDTAKEN000"
        manager.sync(); settled()
        assertEquals(Trouble.REFUSED, manager.state.value.trouble)
        assertEquals(setOf(mine), sentKeys())
        assertNotNull(b.dao.recorder())
    }

    @Test fun `a broken connection loses nothing and doubles nothing`() = runBlocking {
        tweak = { disconnectAfter = 9_000 }
        manager.pair(found); settled()
        assertEquals(Trouble.INTERRUPTED, manager.state.value.trouble)
        assertTrue(b.dao.recorder()!!.confirmed)
        assertEquals("no half files", 0, b.dao.allRecordings().size)
        assertTrue(b.files.incoming.listFiles()!!.isEmpty())
        assertEquals(2, manager.state.value.missing)
        tweak = {}
        manager.sync(); settled()
        assertEquals(2, b.dao.allRecordings().size)
        assertNull(manager.state.value.trouble)
    }

    @Test fun `a deleted recording is not fetched again unless asked`() = runBlocking {
        manager.pair(found); settled()
        b.library.delete(arrived.first().id, false)
        manager.sync(); settled()
        assertEquals(1, b.dao.allRecordings().size)
        manager.fetchRemovedAgain()
        manager.sync(); settled()
        assertEquals(2, b.dao.allRecordings().size)
    }

    @Test fun `what stands in the way is named`() = runBlocking {
        obstacle = Obstacle.PERMISSION
        assertFalse(manager.pair(found))
        assertEquals(Trouble.PERMISSION, manager.state.value.trouble)
        obstacle = null; reachable = false
        manager.pair(found); settled()
        assertEquals(Trouble.NOT_FOUND, manager.state.value.trouble)
        assertEquals("shown when asked for", Trouble.NOT_FOUND, manager.state.value.problem)
        reachable = true; manager.pair(found); settled(); reachable = false
        manager.sync(byUser = false); settled()
        assertNull("the app's own look stays quiet about it", manager.state.value.problem)
    }

    @Test fun `cancelling stops the transfer`() = runBlocking {
        tweak = { dropAudioAfter = 4_000 }
        manager.pair(found)
        eventually("fetching") { manager.state.value.phase == Phase.FETCHING }
        manager.cancel(); settled()
        eventually("cleaned up") { b.files.incoming.listFiles()!!.isEmpty() }
        assertTrue(b.dao.allRecordings().isEmpty())
        assertNull(manager.state.value.trouble)
        eventually("the link is closed") { !links.last().connected }
    }

    private val first = RemoteRecording("20261203", "20261203091500", 2)
    private val second = RemoteRecording("20261204", "20261204120000", 4)
    private fun deletions() = links.flatMap { l -> l.commands.filter { it.startsWith("D&") } }

    @Test fun `a deleted recording stays away when its length is listed differently`() = runBlocking {
        manager.pair(found); settled()
        b.library.delete(arrived.last().id, false)
        onIt = mapOf((first.date to first.name) to (4 to Random(1).nextBytes(8_000)), (second.date to second.name) to files.getValue(second.date to second.name))
        manager.sync(); settled()
        assertEquals(1, b.dao.allRecordings().size)
        assertTrue("nothing is downloaded", links.last().commands.none { it.startsWith("U&") })
        onIt = mapOf((first.date to first.name) to (60 to Random(9).nextBytes(240_000)))
        manager.sync(); settled()
        assertEquals("one that has clearly grown is something new", 2, b.dao.allRecordings().size)
    }

    @Test fun `deleting, fetching again and deleting again never collides`() = runBlocking {
        manager.pair(found); settled()
        repeat(3) {
            b.dao.allRecordings().forEach { b.library.delete(it.id, false) }
            manager.sync(); settled()
            assertEquals(0, b.dao.allRecordings().size)
            assertNull(manager.state.value.trouble)
            manager.fetchRemovedAgain()
            manager.sync(); settled()
            assertEquals(2, b.dao.allRecordings().size)
            assertEquals(2, b.dao.sources("AA:BB").size)
        }
        // The same sound under another name joins the recording that is here.
        onIt = files + (("20261205" to "20261205100000") to (2 to files.values.first().second))
        manager.sync(); settled()
        assertNull(manager.state.value.trouble)
        assertEquals(2, b.dao.allRecordings().size)
        manager.sync(); settled()
        assertTrue("and isn't fetched a second time", links.last().commands.none { it.startsWith("U&") })
    }

    @Test fun `one unreadable recording doesn't hold up the others`() = runBlocking {
        onIt = files + (("20261205" to "20261205100000") to (2 to "bad".toByteArray() + ByteArray(8_000)))
        manager.pair(found); settled()
        assertEquals(2, b.dao.allRecordings().size)
        assertNull(manager.state.value.trouble)
        assertEquals(listOf(2, 1, 1), manager.state.value.let { listOf(it.brought, it.skipped, it.missing) })
        onIt = files
        manager.sync(); settled()
        assertEquals(0, manager.state.value.skipped)
    }

    @Test fun `a recording shorter than listed is kept when every byte of it is here`() = runBlocking {
        onIt = mapOf((first.date to first.name) to (3_600 to Random(3).nextBytes(8_000)))
        manager.pair(found); settled()
        assertEquals(1, b.dao.allRecordings().size)
        manager.sync(); settled()
        assertTrue(links.last().commands.none { it.startsWith("U&") })
    }

    @Test fun `cancelling shows at once and the next fetch starts from scratch`() = runBlocking {
        manager.pair(found); settled()
        manager.fetchRemovedAgain(); b.dao.allRecordings().forEach { b.library.delete(it.id, false) }; manager.fetchRemovedAgain()
        tweak = { dropAudioAfter = 4_000 }
        manager.sync()
        eventually("fetching") { manager.state.value.transfer != null }
        manager.cancel()
        assertEquals("no waiting for the connection to wind down", Phase.IDLE, manager.state.value.phase)
        assertNull(manager.state.value.transfer)
        tweak = {}
        assertTrue("a new one is accepted right away", manager.sync())
        assertEquals(Phase.CONNECTING, manager.state.value.phase)
        settled()
        assertEquals(2, manager.state.value.brought)
        assertEquals(2, b.dao.allRecordings().size)
    }

    @Test fun `without a foreground service nothing is fetched, and it says why`() = runBlocking {
        manager.pair(found); settled()
        val before = links.size
        allowed = false
        manager.sync(); settled()
        assertEquals(Trouble.HELD, manager.state.value.trouble)
        assertEquals("the recorder isn't even called", before, links.size)
        allowed = true
        manager.sync(); settled()
        assertNull(manager.state.value.trouble)
        assertEquals(before + 1, links.size)
    }

    @Test fun `when Android takes the service away, the fetch stops`() = runBlocking {
        tweak = { dropAudioAfter = 4_000 }
        manager.pair(found)
        eventually("fetching") { manager.state.value.transfer != null }
        manager.hold()
        assertEquals(Phase.IDLE to Trouble.HELD, manager.state.value.let { it.phase to it.trouble })
        eventually("hung up") { links.none { it.connected } }
        manager.hold()
        tweak = {}
        manager.sync(); settled()
        assertNull(manager.state.value.trouble)
        manager.hold()
        assertNull("nothing was going on", manager.state.value.trouble)
    }

    @Test fun `leaving the app again and again keeps the one watch that is running`() = runBlocking {
        manager.pair(found); settled()
        reachable = false
        val before = keeps
        assertTrue(manager.watch())
        eventually("watching") { manager.state.value.phase == Phase.WAITING && keeps == before + 1 }
        repeat(5) { assertFalse(manager.watch()) }
        delay(100)
        assertEquals("not started again", before + 1, keeps)
        assertEquals(Phase.WAITING, manager.state.value.phase)
        manager.hold()
        assertEquals("waiting is nothing to report", Phase.IDLE to null, manager.state.value.let { it.phase to it.trouble })
        assertTrue("and can start again", manager.watch())
        manager.cancel()
    }

    @Test fun `a transfer that stalls every time ends by itself`() = runBlocking {
        tweak = { dropAudioAfter = 1_000 }
        manager.pair(found); settled()
        assertEquals(Trouble.INTERRUPTED, manager.state.value.trouble)
        assertTrue(b.files.incoming.listFiles()!!.isEmpty())
    }

    @Test fun `deletes on the recorder what is safe here`() = runBlocking {
        manager.pair(found); settled()
        assertEquals(setOf(first, second), manager.state.value.onPocket!!.toSet())
        manager.remove(listOf(Removal(first))); settled()
        assertEquals(Removed(gone = 1), reports.single())
        assertEquals(listOf("D&20261203&20261203091500"), deletions())
        assertEquals("both are still here", 2, b.dao.allRecordings().size)
        assertEquals(listOf(second), manager.state.value.onPocket)
        assertEquals("a later one may use the name again", listOf(second.name), b.dao.sources("AA:BB").map { it.name })
    }

    @Test fun `never deletes the only good copy`() = runBlocking {
        manager.pair(found); settled()
        val r = b.dao.allRecordings().first { it.originalName.endsWith(first.name) }
        b.files.audioFile(r).writeBytes(ByteArray(r.sizeBytes.toInt()))
        manager.remove(listOf(Removal(first), Removal(second), Removal(RemoteRecording("20261209", "20261209080000", 9)))); settled()
        assertEquals(Removed(gone = 1, unsafe = 2), reports.single())
        assertEquals("only the good one", listOf("D&20261204&20261204120000"), deletions())
    }

    @Test fun `says so when the recorder can't be asked`() = runBlocking {
        manager.pair(found); settled()
        reachable = false
        manager.remove(listOf(Removal(first))); settled()
        eventually("a report") { reports.isNotEmpty() }
        assertEquals(Removed(left = listOf(Removal(first)), trouble = Trouble.NOT_FOUND), reports.single())
        reachable = true; tweak = { keeps = setOf(first.name) }
        manager.remove(listOf(Removal(first))); settled()
        eventually("a report") { reports.size == 2 }
        assertEquals("an answer alone is no proof", listOf(Removal(first)), reports.last().left)
        assertNotNull(b.dao.sources("AA:BB").firstOrNull { it.name == first.name })
        obstacle = Obstacle.BLUETOOTH_OFF
        manager.remove(listOf(Removal(first)))
        assertEquals(3, reports.size)
    }

    @Test fun `one deleted here and there leaves nothing to remember`() = runBlocking {
        manager.pair(found); settled()
        b.library.delete(b.dao.allRecordings().first { it.originalName.endsWith(first.name) }.id, false)
        manager.remove(listOf(Removal(first))); settled()
        assertEquals("not without having said there is no copy", Removed(unsafe = 1), reports.single())
        manager.remove(listOf(Removal(first, withoutCopy = true))); settled()
        assertEquals(Removed(gone = 1), reports.last())
        assertEquals(listOf(second.name), b.dao.sources("AA:BB").map { it.name })
    }

    @Test fun `what is asked for during a fetch is deleted when it ends`() = runBlocking {
        onArrival = {
            assertEquals(Phase.FETCHING, manager.state.value.phase)
            if (arrived.size == 1) manager.remove(listOf(Removal(second)))
        }
        manager.pair(found); settled()
        eventually("a report") { reports.isNotEmpty() }
        assertEquals(1, reports.single().gone)
        assertEquals(1, links.count { l -> l.commands.any { it.startsWith("D&") } })
    }
}
