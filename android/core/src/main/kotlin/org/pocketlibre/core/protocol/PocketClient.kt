package org.pocketlibre.core.protocol

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.channels.ReceiveChannel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.selects.onTimeout
import kotlinx.coroutines.selects.select
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull
import java.io.IOException
import java.time.Instant
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter

sealed interface LinkEvent {
    class Reply(val data: ByteArray) : LinkEvent
    class Audio(val data: ByteArray) : LinkEvent
    data class Disconnected(val reason: String) : LinkEvent
}

/** A connected radio link: replies are subscribed and [events] keeps arrival order. */
interface PocketLink {
    val maxPayload: Int
    val connected: Boolean
    val events: ReceiveChannel<LinkEvent>
    suspend fun write(payload: ByteArray)
    suspend fun subscribeAudio()
    suspend fun unsubscribeAudio()
    suspend fun close()
}

/**
 * What a link has received and nobody has taken yet, up to [capacity] events.
 *
 * The recorder can't be told to wait, so when storage falls that far behind,
 * the only choices are using up the phone's memory or losing audio. Losing some
 * silently would damage a recording, so the whole connection counts as lost:
 * what arrived before is still delivered, then the end, and [onFull] hangs up.
 */
class LinkEvents(capacity: Int = CAPACITY, private val onFull: () -> Unit) {
    private val queue = Channel<LinkEvent>(capacity)
    val incoming: ReceiveChannel<LinkEvent> get() = queue

    fun offer(event: LinkEvent) {
        val result = queue.trySend(event)
        if (result.isFailure && !result.isClosed) {
            // A closed queue ends like a lost connection.
            queue.close()
            onFull()
        }
    }

    fun close() { queue.close() }

    companion object {
        /** Over half a minute of transfer, in at most 4 MB. */
        const val CAPACITY = 8_192
    }
}

enum class LoginResult { ACCEPTED, REFUSED, NO_ANSWER }

enum class DeleteResult {
    /** A complete list of its date no longer has it. */
    GONE,

    /** It is still listed, or something else has its name by now and was left alone. */
    KEPT,

    /** No complete list came back, so nobody knows. */
    UNKNOWN,
}

open class PocketException(message: String, cause: Throwable? = null) : IOException(message, cause)

/** Where downloaded audio goes, in order and already free of duplicated notifications. */
fun interface AudioSink {
    fun write(data: ByteArray)
}

data class DownloadStats(
    val announced: Long,
    /** Everything that arrived, duplicates included: this is what the announced size counts. */
    val received: Long,
    val written: Long,
    val duplicates: Long,
    /** The recorder said the transfer ended (`MCU&OFF`). */
    val ended: Boolean,
) {
    val verified: Boolean get() = announced in 1..received && announced == received
}

/** Timings of the client; tests shorten them. */
data class Timing(
    val reply: Long = 5_000,
    val listing: Long = 8_000,
    val listingRetryPause: Long = 1_000,
    val betweenListings: Long = 200,
    val fileRequest: Long = 10_000,
    val stall: Long = 10_000,
    val afterOff: Long = 700,
    val fragment: Long = 120,
)

/**
 * The recorder's command protocol over a [PocketLink].
 *
 * Commands are serialized; replies are matched through a [MessageLog], since
 * some arrive on their own schedule.
 */
class PocketClient(
    private val link: PocketLink,
    scope: CoroutineScope,
    private val timing: Timing = Timing(),
) {
    val log = MessageLog()
    private val commandLock = Mutex()
    private val writeLock = Mutex()
    private val assembler = MessageAssembler()
    private val received = MutableStateFlow(0L)

    @Volatile private var audio: ((ByteArray) -> Unit)? = null
    @Volatile var disconnectReason: String? = null
        private set

    val connected: Boolean get() = link.connected && disconnectReason == null

    private val pump: Job = scope.launch(start = CoroutineStart.UNDISPATCHED) { pumpEvents() }

    private suspend fun pumpEvents() {
        while (true) {
            val event = if (assembler.pending) {
                select<LinkEvent?> {
                    link.events.onReceiveCatching { it.getOrNull() ?: LinkEvent.Disconnected("closed") }
                    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
                    onTimeout(timing.fragment) { null }
                }
            } else {
                link.events.receiveCatching().getOrNull() ?: LinkEvent.Disconnected("closed")
            }
            when (event) {
                null -> assembler.flush().forEach(log::add)
                is LinkEvent.Reply -> assembler.accept(event.data, link.maxPayload).forEach(log::add)
                is LinkEvent.Audio -> audio?.invoke(event.data)
                is LinkEvent.Disconnected -> {
                    assembler.flush().forEach(log::add)
                    disconnectReason = event.reason
                    log.close()
                    received.value = -1
                    return
                }
            }
        }
    }

    suspend fun close() {
        pump.cancel()
        log.close()
        link.close()
    }

    suspend fun send(command: String): Int = writeLock.withLock {
        if (!connected) throw PocketException("The recorder disconnected.")
        val mark = log.mark()
        link.write("APP&$command".toByteArray(Charsets.US_ASCII))
        mark
    }

    suspend fun request(
        command: String,
        answer: String,
        timeoutMs: Long = timing.reply,
        accept: (String) -> Boolean = { true },
    ): String? = log.await(answer, send(command), timeoutMs, accept)

    /**
     * Presents the session key. After a hardware reset the recorder keeps the
     * first key it is given, so only [allowPairing] callers may send a new one;
     * enforcing that is the caller's job.
     */
    suspend fun login(key: String): LoginResult = commandLock.withLock {
        require(Pocket.isValidSessionKey(key)) { "A session key has 16 letters and digits." }
        when (request("SK&$key", "SK") { it.startsWith("OK") || it.startsWith("ERR") }) {
            null -> LoginResult.NO_ANSWER
            else -> if (log.since(0).lastOrNull { it.startsWith("MCU&SK&") }?.startsWith("MCU&SK&OK") == true) {
                LoginResult.ACCEPTED
            } else {
                LoginResult.REFUSED
            }
        }
    }

    suspend fun info(): RecorderInfo = commandLock.withLock {
        val power = request("BAT", "BAT")
        val version = request("FW", "FW")
        // A new connection sometimes goes silent here (PROTOCOL.md); only another connection helps.
        if (power == null && version == null) throw PocketException("The recorder stopped answering.")
        val battery = power?.trim()?.toIntOrNull()?.takeIf { it in 0..100 }
        val firmware = version?.trim()?.takeIf { it.isNotEmpty() }
        val wifi = request("WF", "WF")?.trim()?.takeIf { it.isNotEmpty() }
        val space = request("SPACE", "SPA")?.split("&")?.map { it.trim().toIntOrNull() }
        val mac = request("MAC", "MAC")?.trim()?.takeIf { it.length == 12 }
        val state = request("STE", "STE")?.trim()?.toIntOrNull()
        RecorderInfo(
            batteryPercent = battery,
            firmware = firmware,
            wifiFirmware = wifi,
            freeMb = space?.takeIf { it.size == 2 }?.get(0),
            totalMb = space?.takeIf { it.size == 2 }?.get(1),
            mac = mac,
            state = state,
        )
    }

    /** Sets the recorder's clock to UTC, as the vendor app does; recordings are named after it. */
    suspend fun setClock(now: Instant = Instant.now()): Boolean = commandLock.withLock {
        request("T&" + CLOCK.format(now), "T") { it.startsWith("OK") } != null
    }

    /** The dates that have recordings, and whether the closing count confirmed the list. */
    suspend fun listDates(): Pair<List<String>, Boolean> = commandLock.withLock { dates() }

    private suspend fun dates(): Pair<List<String>, Boolean> {
        var best: List<String> = emptyList()
        repeat(2) { attempt ->
            if (attempt > 0) delay(timing.listingRetryPause)
            val mark = send("LIST_DIRS")
            log.await("DIRS_SUM", mark, timing.listing)
            val messages = log.since(mark)
            val raw = messages.mapNotNull { MessageLog.value(it, "DIRS") }.map { it.trim() }.distinct()
            val dates = raw.filter(Pocket::isSafeId)
            val sum = messages.firstNotNullOfOrNull { MessageLog.value(it, "DIRS_SUM") }?.trim()?.toIntOrNull()
            if (sum == raw.size) return dates to true
            if (dates.size > best.size) best = dates
        }
        return best to false
    }

    /** A listing without its closing count, or with fewer entries than it counts, is incomplete rather than empty. */
    suspend fun listDate(date: String): DateListing = commandLock.withLock { list(date) }

    private suspend fun list(date: String): DateListing {
        require(Pocket.isSafeId(date))
        var best = DateListing(emptyList(), false)
        repeat(2) { attempt ->
            if (attempt > 0) delay(timing.listingRetryPause)
            val mark = send("LIST&$date")
            log.await("LIST", mark, timing.listing)
            val listing = parseListing(log.since(mark))
            if (listing.complete) return listing
            if (listing.recordings.size > best.recordings.size) best = listing
        }
        return best
    }

    /**
     * Deletes one recording on the recorder. This can't be undone.
     *
     * The answer (`MCU&D`) carries no status, so only a complete list of the
     * date counts as proof. A name can come back after the recorder's clock was
     * lost, so with [durationS] anything of another length is left alone.
     */
    suspend fun deleteRecording(date: String, name: String, durationS: Int? = null): DeleteResult = commandLock.withLock {
        require(Pocket.isSafeId(date) && Pocket.isSafeId(name)) { "not a recording's name" }
        val before = list(date)
        val there = before.recordings.filter { it.name == name }
        if (there.isEmpty()) return absent(date, before)
        if (durationS != null && there.none { it.durationS == durationS }) return DeleteResult.KEPT
        request("D&$date&$name", "D")
        val after = list(date)
        if (after.recordings.any { it.name == name }) return DeleteResult.KEPT
        absent(date, after)
    }

    /** A date without recordings may no longer answer at all; then the list of dates tells. */
    private suspend fun absent(date: String, listing: DateListing): DeleteResult {
        if (listing.complete) return DeleteResult.GONE
        if (listing.recordings.isNotEmpty()) return DeleteResult.UNKNOWN
        val (dates, complete) = dates()
        return if (complete && date !in dates) DeleteResult.GONE else DeleteResult.UNKNOWN
    }

    suspend fun listAll(onDate: (Int, Int) -> Unit = { _, _ -> }): RecorderListing {
        val (dates, datesComplete) = listDates()
        if (dates.isEmpty() && !datesComplete) throw PocketException("The recorder did not send its list.")
        val all = mutableListOf<RemoteRecording>()
        val incomplete = mutableListOf<String>()
        dates.forEachIndexed { i, date ->
            onDate(i, dates.size)
            val listing = listDate(date)
            all += listing.recordings
            if (!listing.complete) incomplete += date
            if (i < dates.lastIndex) delay(timing.betweenListings)
        }
        return RecorderListing(all.distinct().sortedBy { it.sortKey }, incomplete, datesComplete)
    }

    /**
     * Downloads one recording over Bluetooth into [sink].
     *
     * The protocol has no verified way to continue at an offset, so a transfer
     * that falls short has to start again from an empty sink.
     */
    suspend fun download(
        recording: RemoteRecording,
        sink: AudioSink,
        onProgress: (received: Long, announced: Long) -> Unit = { _, _ -> },
    ): DownloadStats = commandLock.withLock {
        val filter = DuplicateFilter(sink)
        var failure: Throwable? = null
        received.value = 0
        audio = { data ->
            if (failure == null) {
                try {
                    filter.accept(data)
                    received.value = filter.received
                } catch (e: Throwable) {
                    failure = e
                    received.value = Long.MAX_VALUE
                }
            }
        }
        try {
            // Without a subscriber the recorder ends a transfer at once.
            link.subscribeAudio()
            val mark = send("U&${recording.date}&${recording.name}")
            val announced = log.await("U", mark, timing.fileRequest) { it.trim().toLongOrNull() != null }
                ?.trim()?.toLong() ?: 0L
            if (announced == 0L && received.value == 0L && log.since(mark).none { it.startsWith("MCU&U&") || it == "MCU&OFF" }) {
                throw PocketException("The recorder did not answer the request for a recording.")
            }
            if (announced > 0) onProgress(0, announced)

            var last = -1L
            var ended = false
            while (true) {
                failure?.let { throw it }
                val now = received.value
                if (now < 0) throw PocketException("The connection dropped during the transfer.")
                if (announced > 0) onProgress(minOf(now, announced), announced)
                if (announced in 1..now) break
                if (ended && now == last) break
                last = now
                ended = log.since(mark).any { it == "MCU&OFF" }
                val wait = if (ended) timing.afterOff else timing.stall
                val moved = if (ended) {
                    withTimeoutOrNull(wait) { received.first { it != now } } != null
                } else {
                    awaitAudioOrOff(mark, now, wait)
                }
                if (!moved && !ended) break
            }
            failure?.let { throw it }
            DownloadStats(announced, filter.received, filter.written, filter.duplicates, log.since(mark).any { it == "MCU&OFF" })
        } finally {
            audio = null
            if (connected) runCatching { link.unsubscribeAudio() }
        }
    }

    private suspend fun awaitAudioOrOff(mark: Int, now: Long, timeoutMs: Long): Boolean {
        val deadline = System.nanoTime() + timeoutMs * 1_000_000
        while (System.nanoTime() < deadline) {
            if (withTimeoutOrNull(minOf(250L, timeoutMs)) { received.first { it != now } } != null) return true
            if (log.since(mark).any { it == "MCU&OFF" }) return true
        }
        return false
    }

    /** Keeps the audio channel subscribed and discards it, which the switch to Wi-Fi needs. */
    suspend fun startAudioSink() {
        audio = null
        link.subscribeAudio()
    }

    suspend fun stopAudioSink() {
        if (connected) runCatching { link.unsubscribeAudio() }
    }

    companion object {
        private val CLOCK = DateTimeFormatter.ofPattern("yyyyMMddHHmmss").withZone(ZoneOffset.UTC)

        fun parseListing(messages: List<String>): DateListing {
            val recordings = LinkedHashSet<RemoteRecording>()
            var wellFormed = 0
            var count: Int? = null
            for (message in messages) {
                MessageLog.value(message, "LIST")?.let {
                    count = it.trim().toIntOrNull()
                    return@let
                }
                val fields = MessageLog.value(message, "F")?.split("&") ?: continue
                if (fields.size < 3) continue
                wellFormed++
                if (!Pocket.isSafeId(fields[0]) || !Pocket.isSafeId(fields[1])) continue
                recordings += RemoteRecording(fields[0], fields[1], fields[2].trim().toIntOrNull() ?: 0)
            }
            // Some Bluetooth stacks deliver a notification more than once, so
            // exact repeats don't count against completeness.
            val complete = count != null && (count == wellFormed || count == recordings.size)
            return DateListing(recordings.toList(), complete)
        }
    }
}

/**
 * Drops the duplicate that firmware 1.8.9 sends.
 *
 * The file goes out in 4096-byte blocks, each split into MTU-sized
 * notifications with a short one at the end, and 1.8.9 sends that short one
 * twice. A notification is dropped only when it comes right after a short one
 * that closed a block exactly and is byte-identical to it, so a quiet passage,
 * whose packets can repeat, is never touched.
 */
class DuplicateFilter(private val sink: AudioSink) {
    var received = 0L; private set
    var written = 0L; private set
    var duplicates = 0L; private set

    private var blockFill = 0
    private var blockTail: ByteArray? = null
    private var maxPacket = 0

    fun accept(data: ByteArray) {
        received += data.size
        val tail = blockTail
        blockTail = null
        if (tail != null && data.contentEquals(tail)) {
            duplicates += data.size
            return
        }
        sink.write(data)
        written += data.size
        maxPacket = maxOf(maxPacket, data.size)
        blockFill += data.size
        if (blockFill == Pocket.BLE_BLOCK_SIZE && data.size < maxPacket) blockTail = data
        blockFill %= Pocket.BLE_BLOCK_SIZE
    }
}
