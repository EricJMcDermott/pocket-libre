package org.pocketlibre.android

import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.pocketlibre.android.data.Recording
import org.pocketlibre.android.recorder.Found
import org.pocketlibre.android.recorder.Obstacle
import org.pocketlibre.android.recorder.Phase
import org.pocketlibre.android.recorder.Radio
import org.pocketlibre.android.recorder.RecorderManager
import org.pocketlibre.android.recorder.Trouble
import org.pocketlibre.core.FakeRecorder
import org.pocketlibre.core.protocol.HostWifi
import org.pocketlibre.core.protocol.PocketClient
import org.pocketlibre.core.protocol.PocketException
import org.pocketlibre.core.protocol.PocketLink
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
    private var key: String? = null
    private var tweak: FakeRecorder.() -> Unit = {}
    private val links = mutableListOf<FakeRecorder>()
    private var obstacle: Obstacle? = null
    private var reachable = true
    private val arrived = mutableListOf<Recording>()

    private val radio = object : Radio {
        override val permissions = emptyList<String>()
        override fun obstacle() = obstacle
        override fun scan(): Flow<List<Found>> = flowOf(listOf(found))
        override suspend fun connect(address: String, whenever: Boolean): PocketLink {
            links.lastOrNull()?.let { key = it.boundKey ?: key }
            if (!reachable) throw PocketException("not there")
            return FakeRecorder(files, key).apply(tweak).also(links::add)
        }
        override fun wifi(): HostWifi = error("not used")
    }
    private val manager = RecorderManager(b.scope, radio, b.library, b.files, b.importer, b.vault, { arrived += it }, reconnectPauseMs = 5, makeClient = { l, s -> PocketClient(l, s, fast) })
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
}
