package org.pocketlibre.core.protocol

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.net.InetSocketAddress
import java.net.Socket
import java.net.SocketTimeoutException
import javax.net.SocketFactory

/** Moves this phone onto the recorder's hotspot and back. */
interface HostWifi {
    /** Joins the hidden WPA2 network; the returned factory routes only its own sockets over it. */
    suspend fun join(ssid: String, password: String, timeoutMs: Long): SocketFactory?
    suspend fun leave()
}

open class WifiTransferException(message: String, cause: Throwable? = null) : PocketException(message, cause)
class AccessPointException(message: String) : WifiTransferException(message)
class JoinFailedException(message: String) : WifiTransferException(message)

/** The recorder closed the connection before sending any of the file, which is worth one retry. */
class ConnectionDroppedException(message: String, cause: Throwable? = null) : WifiTransferException(message, cause)

data class WifiTiming(
    val join: Long = 90_000,
    val ready: Long = 90_000,
    val heartbeat: Long = 5_000,
    val statusInterval: Long = 1_000,
    val switchDelay: Long = 300,
    val connect: Long = 15_000,
    val firstByte: Int = 10_000,
    val idle: Int = 8_000,
    val marker: Int = 3_000,
    val ack: Long = 5_000,
    val off: Long = 3_000,
    val close: Long = 8_000,
    val restartWaits: List<Long> = listOf(2_000, 5_000, 10_000),
)

/**
 * Fast transfer over the recorder's own hotspot, decoded on firmware 1.7/1.8
 * with Wi-Fi V9 (PROTOCOL.md, "WiFi Transfer").
 *
 * Rules that matter: raise the AP with WIFIO, join, wait for WIFIS=1; open the
 * socket BEFORE switching a running Bluetooth transfer with `U&WIFI`, or the
 * recorder hangs; and restart the AP after the few files it serves per session.
 */
class WifiSession(
    private val client: PocketClient,
    private val host: HostWifi,
    private val filesPerSession: Int,
    private val address: InetSocketAddress = InetSocketAddress(Pocket.TRANSFER_HOST, Pocket.TRANSFER_PORT),
    private val timing: WifiTiming = WifiTiming(),
    private val onStage: (String) -> Unit = {},
    /** Oddities that did no harm, for the log. */
    private val onNote: (String) -> Unit = {},
) {
    private var sockets: SocketFactory? = null
    private var credentials: Pair<String, String>? = null
    private var connections = 0
    private var raised = false
    private var audio = false

    var accessPointStarts = 0
        private set

    /** Runs [block] with the hotspot up, and always lowers it and leaves the network. */
    suspend fun <T> use(scope: CoroutineScope, block: suspend (WifiSession) -> T): T {
        var heartbeat: Job? = null
        try {
            client.startAudioSink()
            audio = true
            heartbeat = scope.launch {
                while (true) {
                    delay(timing.heartbeat)
                    if (client.connected) runCatching { client.send("WPING") }
                }
            }
            bringUp(scope, restart = false)
            return block(this)
        } finally {
            heartbeat?.cancel()
            withContext(NonCancellable) { withTimeoutOrNull(timing.close) { close() }; runCatching { host.leave() } }
        }
    }

    private suspend fun close() {
        if (raised && client.connected) runCatching { client.request("WIFIC", "WIFIC", timing.ack) }
        raised = false
        if (audio) client.stopAudioSink()
        audio = false
        sockets = null
        runCatching { host.leave() }
    }

    private suspend fun bringUp(scope: CoroutineScope, restart: Boolean) {
        timing.restartWaits.forEachIndexed { attempt, wait ->
            if (restart || attempt > 0) {
                client.request("WIFIC", "WIFIC", timing.ack)
                raised = false
                if (attempt == 0) {
                    host.leave()
                    sockets = null
                }
                delay(wait)
            }
            try {
                raise(scope)
                return
            } catch (e: AccessPointException) {
                if (attempt == timing.restartWaits.lastIndex || !client.connected) throw e
            }
        }
    }

    private suspend fun raise(scope: CoroutineScope) {
        onStage("Starting the recorder's Wi-Fi")
        val mark = client.log.mark()
        val start = System.nanoTime()
        raised = true
        if (client.request("WIFIO", "WIFIO", timing.ack) == null) {
            throw AccessPointException("The recorder did not start its Wi-Fi.")
        }
        val (ssid, password) = credentials ?: run {
            val answer = client.request("WIFI", "WIFI", 5_000) { "&" in it }
                ?: throw WifiTransferException("The recorder did not share its Wi-Fi details.")
            (answer.substringBefore("&") to answer.substringAfter("&").trim()).also { credentials = it }
        }
        onStage("Joining the recorder's Wi-Fi")
        val poll = scope.launch {
            while (true) {
                if (client.connected) runCatching { client.send("WIFIS") }
                delay(timing.statusInterval)
            }
        }
        try {
            sockets = host.join(ssid, password, timing.join)
                ?: throw JoinFailedException("The phone could not join the recorder's Wi-Fi.")
            val left = timing.ready - (System.nanoTime() - start) / 1_000_000
            client.log.await("WIFIS", mark, maxOf(100, left)) { it.trim() == "1" }
                ?: throw WifiTransferException("The recorder never saw this phone on its Wi-Fi.")
        } finally {
            poll.cancel()
        }
        connections = 0
        accessPointStarts++
    }

    /** Transfers one recording into [out]; [restart] must empty the output for a second try. */
    suspend fun download(
        scope: CoroutineScope,
        recording: RemoteRecording,
        out: OutputStream,
        restart: () -> Unit,
        onProgress: (Long, Long) -> Unit = { _, _ -> },
    ): Long {
        try {
            return attempt(scope, recording, out, onProgress)
        } catch (e: ConnectionDroppedException) {
            if (!client.connected) throw e
            restart()
        }
        return attempt(scope, recording, out, onProgress)
    }

    private suspend fun attempt(
        scope: CoroutineScope,
        recording: RemoteRecording,
        out: OutputStream,
        onProgress: (Long, Long) -> Unit,
    ): Long {
        if (connections >= filesPerSession) bringUp(scope, restart = true)
        val socket = try {
            openSocket()
        } catch (e: Throwable) {
            connections = filesPerSession
            throw e
        }
        connections++
        try {
            val size = client.request("U&${recording.date}&${recording.name}", "U", 10_000) { it.trim().toLongOrNull() != null }
                ?.trim()?.toLong()
                ?: throw WifiTransferException("The recorder did not answer the file request.")
            delay(timing.switchDelay)
            val switched = client.send("U&WIFI")
            val marked = interruptible(socket) { receiveFile(socket, size, out, timing, onProgress) }
            // The announced size arrived in full, which is what counts.
            if (!marked) onNote("No end marker after a Wi-Fi transfer of $size bytes")
            client.log.await("OFF", switched, timing.off)
            return size
        } catch (e: Throwable) {
            // The recorder's state is unknown now, so the next file gets a fresh AP.
            connections = filesPerSession
            throw e
        } finally {
            runCatching { socket.close() }
        }
    }

    /**
     * Blocking work on [socket] that stops at once when the job is cancelled:
     * nothing but closing the socket gets a thread out of a read. The closer has
     * to be a child of the caller, or cancelling the caller never reaches it.
     */
    private suspend fun <T> interruptible(socket: Socket, block: () -> T): T = coroutineScope {
        var done = false
        val closer = launch(start = CoroutineStart.UNDISPATCHED) {
            try {
                awaitCancellation()
            } finally {
                if (!done) runCatching { socket.close() }
            }
        }
        try {
            withContext(Dispatchers.IO) { block() }.also { done = true }
        } finally {
            closer.cancel()
        }
    }

    /** After a transfer the recorder refuses connections for a few seconds, so refusals are retried. */
    private suspend fun openSocket(): Socket {
        val factory = sockets ?: throw WifiTransferException("Not on the recorder's Wi-Fi.")
        var last: Throwable? = null
        return withTimeoutOrNull(timing.connect) {
            while (true) {
                val socket = factory.createSocket()
                try {
                    interruptible(socket) { socket.connect(address, 3_000) }
                    return@withTimeoutOrNull socket
                } catch (e: IOException) {
                    last = e
                    runCatching { socket.close() }
                    delay(500)
                }
            }
            @Suppress("UNREACHABLE_CODE") null
        } ?: throw WifiTransferException("The recorder did not accept a connection.", last)
    }

    companion object {
        /** Reads exactly [size] bytes, then looks for the end marker. Returns whether the marker followed. */
        fun receiveFile(
            socket: Socket,
            size: Long,
            out: OutputStream,
            timing: WifiTiming,
            onProgress: (Long, Long) -> Unit,
        ): Boolean {
            val input: InputStream = socket.getInputStream()
            val buffer = ByteArray(64 * 1024)
            var received = 0L
            socket.soTimeout = timing.firstByte
            while (received < size) {
                val n = try {
                    input.read(buffer, 0, minOf(buffer.size.toLong(), size - received).toInt())
                } catch (e: SocketTimeoutException) {
                    throw WifiTransferException("The transfer stalled at $received of $size bytes.", e)
                } catch (e: IOException) {
                    throw dropped(received, size, e)
                }
                if (n < 0) throw dropped(received, size, null)
                out.write(buffer, 0, n)
                received += n
                socket.soTimeout = timing.idle
                onProgress(received, size)
            }
            socket.soTimeout = timing.marker
            val tail = ByteArray(Pocket.END_MARKER.size)
            var got = 0
            try {
                while (got < tail.size) {
                    val n = input.read(tail, got, tail.size - got)
                    if (n < 0) break
                    got += n
                }
            } catch (_: IOException) {
                // The file is complete; a reset here only costs the marker.
            }
            return got == tail.size && tail.contentEquals(Pocket.END_MARKER)
        }

        private fun dropped(received: Long, size: Long, cause: Throwable?): WifiTransferException {
            val message = "The connection closed at $received of $size bytes."
            return if (received == 0L) ConnectionDroppedException(message, cause) else WifiTransferException(message, cause)
        }
    }
}
