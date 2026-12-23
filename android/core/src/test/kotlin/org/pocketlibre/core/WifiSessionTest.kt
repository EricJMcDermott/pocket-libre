package org.pocketlibre.core

import kotlinx.coroutines.*
import org.junit.After
import org.junit.Assert.*
import org.junit.Test
import org.pocketlibre.core.protocol.*
import java.io.ByteArrayOutputStream
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import javax.net.SocketFactory
import kotlin.concurrent.thread
import kotlin.random.Random

class WifiSessionTest {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val server = ServerSocket(0, 5, InetAddress.getLoopbackAddress())
    private val sockets = LinkedBlockingQueue<Socket>()
    private val a = Random(1).nextBytes(50_000)
    private val b = Random(2).nextBytes(70_000)
    private val c = Random(3).nextBytes(1_000)
    private val names = listOf("20261203091500", "20261203101500", "20261203111500")
    private val recorder = FakeRecorder(names.zip(listOf(a, b, c)).associate { (n, d) -> ("20261203" to n) to (9 to d) }).apply { onWifiIdle = false }
    private var up = false
    private var starts = 0
    private var served = 0
    private var limit = 2
    private var resets = 0
    private var truncate = false
    private var unmarked = false
    private val notes = java.util.concurrent.CopyOnWriteArrayList<String>()
    private var sluggish = 0
    private var stall = false
    private var trickle = false
    private var switchedWithoutSocket = false
    private var left = 0
    private val timing = WifiTiming(join = 1000, ready = 1500, heartbeat = 50, statusInterval = 20, switchDelay = 5, connect = 1500, firstByte = 1000, idle = 500, marker = 200, ack = 300, restartWaits = listOf(5, 10, 15))
    private val fast = Timing(reply = 300, fileRequest = 500)

    init {
        thread(isDaemon = true) { runCatching { while (true) sockets.put(server.accept()) } }
        recorder.onWifi = { cmd ->
            when (cmd) {
                "WIFIO" -> if (sluggish > 0) sluggish-- else { up = true; starts++; served = 0; recorder.reply("WIFIO&OK") }
                "WIFIC" -> { up = false; recorder.reply("WIFIC&OK") }
                "WIFI" -> recorder.reply("WIFI&PKT01-NET&secret&word")
                "WIFIS" -> recorder.reply("WIFIS&${if (up) 1 else 0}")
                "U&WIFI" -> serve(recorder.pendingFile!!)
            }
        }
    }

    private fun serve(data: ByteArray) = thread(isDaemon = true) {
        val s = sockets.poll(200, TimeUnit.MILLISECONDS)
        if (s == null) { switchedWithoutSocket = true; return@thread }
        if (resets > 0 || served >= limit) { if (resets > 0) resets--; s.setSoLinger(true, 0); s.close(); return@thread }
        served++
        if (stall) { s.getOutputStream().apply { write(data, 0, 1_000); flush() }; Thread.sleep(20_000); return@thread }
        if (trickle) { runCatching { s.getOutputStream().apply { while (true) { write(data, 0, 10); flush(); Thread.sleep(20) } } }; return@thread }
        s.getOutputStream().apply {
            if (truncate) write(data, 0, data.size / 2) else { write(data); if (!unmarked) write(Pocket.END_MARKER) }
            flush()
        }
        s.close()
        recorder.reply("OFF")
    }

    private val host = object : HostWifi {
        override suspend fun join(ssid: String, password: String, timeoutMs: Long): SocketFactory? {
            assertEquals("PKT01-NET", ssid); assertEquals("secret&word", password)
            return SocketFactory.getDefault()
        }
        override suspend fun leave() { left++ }
    }

    @After fun done() { scope.cancel(); server.close() }

    private fun run(files: Int, perSession: Int = limit): List<ByteArray> = runBlocking {
        val client = PocketClient(recorder, this@WifiSessionTest.scope, fast)
        val session = WifiSession(client, host, perSession, InetSocketAddress(server.inetAddress, server.localPort), timing, onNote = { notes += it })
        try {
            session.use(this@WifiSessionTest.scope) { s ->
                names.take(files).map { n ->
                    val out = ByteArrayOutputStream()
                    s.download(this@WifiSessionTest.scope, RemoteRecording("20261203", n, 9), out, { out.reset() })
                    out.toByteArray()
                }
            }
        } finally { client.close() }
    }

    @Test fun `files arrive whole and the hotspot restarts at the 1_8 limit`() {
        val got = run(3)
        assertArrayEquals(a, got[0]); assertArrayEquals(b, got[1]); assertArrayEquals(c, got[2])
        assertEquals(2, starts)
        assertFalse("the socket must be open before the switch", switchedWithoutSocket)
        assertFalse("the hotspot is lowered at the end", up)
        assertTrue(left > 0)
    }

    @Test fun `one file per session on 1_7`() { limit = 1; run(3); assertEquals(3, starts) }

    @Test fun `a reset before the first byte is retried once`() { resets = 1; assertArrayEquals(a, run(1)[0]); assertEquals(2, starts) }

    @Test fun `two resets fail and still clean up`() {
        resets = 2
        assertTrue(runCatching { run(1) }.exceptionOrNull() is ConnectionDroppedException)
        assertFalse(up)
    }

    @Test fun `a whole file without its end marker is kept, and noted`() {
        unmarked = true
        assertArrayEquals(a, run(1)[0])
        assertEquals(listOf("No end marker after a Wi-Fi transfer of ${a.size} bytes"), notes)
        assertEquals("the hotspot isn't restarted for it", 1, starts)
    }

    @Test fun `with the marker there is nothing to note`() { run(1); assertTrue(notes.isEmpty()) }

    @Test fun `a short file fails`() { truncate = true; assertTrue(runCatching { run(1) }.exceptionOrNull() is WifiTransferException) }

    @Test fun `a socket that goes quiet fails within the idle limit`() {
        stall = true
        val started = System.nanoTime()
        assertTrue(runCatching { run(1) }.exceptionOrNull() is WifiTransferException)
        assertTrue((System.nanoTime() - started) / 1_000_000 < 5_000)
        assertFalse("the hotspot is lowered", up)
    }

    @Test fun `cancelling gets out of a transfer that is still moving, at once`() = runBlocking {
        trickle = true
        val client = PocketClient(recorder, this@WifiSessionTest.scope, fast)
        val session = WifiSession(client, host, 2, InetSocketAddress(server.inetAddress, server.localPort), timing)
        val moving = CompletableDeferred<Unit>()
        val job = this@WifiSessionTest.scope.launch {
            session.use(this@WifiSessionTest.scope) { s ->
                s.download(this@WifiSessionTest.scope, RemoteRecording("20261203", names[1], 9), ByteArrayOutputStream(), {}) { got, _ -> if (got > 0) moving.complete(Unit) }
            }
        }
        withTimeout(5_000) { moving.await() }
        val started = System.nanoTime()
        job.cancelAndJoin()
        val ms = (System.nanoTime() - started) / 1_000_000
        assertTrue("took $ms ms", ms < 1_500)
        assertFalse(up)
        client.close()
    }

    @Test fun `a sluggish hotspot is started again`() { sluggish = 1; assertArrayEquals(a, run(1)[0]) }
}
