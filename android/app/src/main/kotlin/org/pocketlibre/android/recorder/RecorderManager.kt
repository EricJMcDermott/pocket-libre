package org.pocketlibre.android.recorder

import android.util.Log
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.pocketlibre.android.data.Added
import org.pocketlibre.android.data.AudioStore
import org.pocketlibre.android.data.ImportException
import org.pocketlibre.android.data.NoSpaceException
import org.pocketlibre.android.data.Importer
import org.pocketlibre.android.data.Library
import org.pocketlibre.android.data.Recording
import org.pocketlibre.android.data.RecorderRow
import org.pocketlibre.android.data.SourceMap
import org.pocketlibre.android.data.Vault
import org.pocketlibre.core.protocol.DeleteResult
import org.pocketlibre.core.protocol.JoinFailedException
import org.pocketlibre.core.protocol.LoginResult
import org.pocketlibre.core.protocol.Pocket
import org.pocketlibre.core.protocol.PocketClient
import org.pocketlibre.core.protocol.PocketException
import org.pocketlibre.core.protocol.RemoteRecording
import org.pocketlibre.core.protocol.WifiSession
import org.pocketlibre.core.protocol.WifiSupport
import org.pocketlibre.core.protocol.WifiTransferException
import java.io.File
import java.io.FileOutputStream

enum class Phase { IDLE, CONNECTING, PAIRING, LOOKING, FETCHING, DELETING, WAITING }

enum class Trouble {
    PERMISSION, BLUETOOTH_OFF, LOCATION_OFF, NO_BLUETOOTH,

    /** Not in range, asleep, or connected to another phone. */
    NOT_FOUND,

    /** It belongs to another app's key. Never answered with a new one. */
    TAKEN,
    REFUSED,
    KEY_LOST,
    NO_SPACE,
    INTERRUPTED,
    HOTSPOT,

    /** Android doesn't let the app go on in the background. */
    HELD,
}

data class Transfer(val remote: RemoteRecording, val received: Long, val total: Long, val index: Int, val count: Int, val fast: Boolean)

/** A recording to delete on the Pocket. [withoutCopy] is set only when the person was told there is none here. */
data class Removal(val remote: RemoteRecording, val withoutCopy: Boolean = false)

/** What became of the recordings somebody asked to delete on the Pocket. */
data class Removed(
    val gone: Int = 0,
    /** Left alone, because the copy on this phone is missing or damaged. */
    val unsafe: Int = 0,
    /** Still there, or nobody knows. */
    val left: List<Removal> = emptyList(),
    val trouble: Trouble? = null,
)

data class RecorderState(
    val phase: Phase = Phase.IDLE,
    val trouble: Trouble? = null,
    val detail: String? = null,
    val transfer: Transfer? = null,
    /** On the recorder and not here yet, when the last look was cut short. */
    val missing: Int = 0,
    val fast: WifiSupport? = null,
    /** Set when a sync has just ended, with how many recordings it brought. */
    val brought: Int? = null,
    val listIncomplete: Boolean = false,
    /** Couldn't be read in full this time; the others weren't held up by them. */
    val skipped: Int = 0,
    /** Fast transfer broke down on the way and Bluetooth took over. */
    val fellBack: Boolean = false,
    /** Everything on the recorder, as of the last look; null before the first one. */
    val onPocket: List<RemoteRecording>? = null,
    /** False for the look the app takes by itself, whose failure is nothing to bother anyone with. */
    val byUser: Boolean = true,
) {
    /** What is worth interrupting someone for. */
    val problem: Trouble? get() = trouble?.takeIf { byUser || it !in setOf(Trouble.NOT_FOUND, Trouble.BLUETOOTH_OFF, Trouble.LOCATION_OFF, Trouble.PERMISSION, Trouble.INTERRUPTED) }
    val busy: Boolean get() = phase != Phase.IDLE && phase != Phase.WAITING
}

/** Everything that happens with the recorder, one thing at a time. */
class RecorderManager(
    private val scope: CoroutineScope,
    private val radio: Radio,
    private val library: Library,
    private val files: AudioStore,
    private val importer: Importer,
    private val vault: Vault,
    private val onArrived: suspend (Recording) -> Unit,
    private val onRemoved: (Removed) -> Unit = {},
    /** False when Android won't let the work go on while the app isn't open. */
    private val keepAlive: () -> Boolean = { true },
    private val reconnectPauseMs: Long = 2_000,
    private val makeClient: (org.pocketlibre.core.protocol.PocketLink, CoroutineScope) -> PocketClient = { link, s -> PocketClient(link, s) },
    private val makeSession: (PocketClient, Int) -> WifiSession = { client, files -> WifiSession(client, radio.wifi(), files, onNote = { Log.i("PocketLibre", it) }) },
) {
    private val dao = library.dao
    private val current = MutableStateFlow(RecorderState())
    val state: StateFlow<RecorderState> = current.asStateFlow()
    private val lock = Mutex()
    private var job: Job? = null

    /** One stretch of work. A cancelled one may still be cleaning up, but has no say in what is shown. */
    private class Visit { @Volatile var over = false }
    private var latest: Visit? = null
    @Volatile private var working: Visit? = null

    /** What to delete on the recorder the next time it is on the line. */
    private val doomed = LinkedHashMap<Pair<String, String>, Removal>()

    val permissions get() = radio.permissions
    fun obstacle() = radio.obstacle()
    fun scan(): Flow<List<Found>> = radio.scan()

    /** Changes the state on behalf of the work that is running. */
    private fun set(change: (RecorderState) -> RecorderState) = synchronized(this) { if (working?.over != true) current.update(change) }

    fun clearTrouble() = current.update { it.copy(trouble = null, detail = null, brought = null) }

    /** Runs [work] unless something is running already. */
    private fun run(phase: Phase, byUser: Boolean = true, work: suspend () -> Unit): Boolean {
        synchronized(this) {
            if (job?.isActive == true && current.value.phase != Phase.WAITING) return false
            latest?.over = true
            job?.cancel()
            radio.obstacle()?.let { o ->
                current.update { it.copy(phase = Phase.IDLE, trouble = trouble(o), byUser = byUser) }
                return false
            }
            current.update { it.copy(phase = phase, trouble = null, detail = null, brought = null, skipped = 0, fellBack = false, transfer = null, byUser = byUser) }
            val visit = Visit().also { latest = it }
            job = scope.launch(Dispatchers.Default) {
                lock.withLock {
                    working = visit
                    try {
                        if (!keepAlive()) {
                            // Only waiting: the next visit to the app starts it again.
                            if (phase == Phase.WAITING) return@launch set { it.copy(phase = Phase.IDLE) }
                            throw Failure(Trouble.HELD)
                        }
                        work()
                        set { it.copy(phase = Phase.IDLE, transfer = null) }
                    } catch (e: CancellationException) {
                        set { it.copy(phase = Phase.IDLE, transfer = null) }
                        throw e
                    } catch (e: SecurityException) {
                        fail(Trouble.PERMISSION, e)
                    } catch (e: Failure) {
                        fail(e.trouble, e)
                    } catch (e: ImportException) {
                        fail(if (full(e)) Trouble.NO_SPACE else Trouble.INTERRUPTED, e)
                    } catch (e: Exception) {
                        fail(if (full(e)) Trouble.NO_SPACE else radio.obstacle()?.let(::trouble) ?: Trouble.INTERRUPTED, e)
                    } finally {
                        working = null
                        if (!visit.over) giveUp(current.value.trouble)
                    }
                }
            }
            return true
        }
    }

    private class Failure(val trouble: Trouble, cause: Throwable? = null) : Exception(trouble.name, cause)

    private fun full(e: Throwable) = e is NoSpaceException || files.freeBytes() < AudioStore.RESERVE * 2

    private fun fail(trouble: Trouble, e: Throwable) = set { it.copy(phase = Phase.IDLE, transfer = null, trouble = trouble, detail = e.message) }

    private fun trouble(o: Obstacle) = when (o) {
        Obstacle.PERMISSION -> Trouble.PERMISSION
        Obstacle.BLUETOOTH_OFF -> Trouble.BLUETOOTH_OFF
        Obstacle.LOCATION_OFF -> Trouble.LOCATION_OFF
        Obstacle.NO_BLUETOOTH -> Trouble.NO_BLUETOOTH
    }

    /**
     * Stops whatever is going on. The recorder only stops sending when the
     * connection goes, so it does. That can take some seconds, and nobody has to
     * watch: the state is idle at once.
     */
    fun cancel() = stop(null)

    /** Android doesn't let this go on in the background, so it stops, and says why if it was more than waiting. */
    fun hold() = synchronized(this) {
        if (job?.isActive == true) stop(Trouble.HELD.takeIf { current.value.phase != Phase.WAITING })
    }

    private fun stop(why: Trouble?) {
        synchronized(this) {
            latest?.over = true
            job?.cancel()
            current.update { it.copy(phase = Phase.IDLE, transfer = null, fellBack = false, trouble = why ?: it.trouble) }
        }
        giveUp(why)
    }

    private suspend fun <T> connected(address: String, whenever: Boolean = false, block: suspend (PocketClient) -> T): T {
        val link = try {
            radio.connect(address, whenever)
        } catch (e: PocketException) {
            throw Failure(radio.obstacle()?.let(::trouble) ?: Trouble.NOT_FOUND, e)
        }
        val inner = CoroutineScope(scope.coroutineContext + Job(scope.coroutineContext[Job]))
        val client = makeClient(link, inner)
        try {
            return block(client)
        } finally {
            withContext(NonCancellable) { withTimeoutOrNull(5_000) { client.close() } }
            inner.coroutineContext[Job]?.cancel()
        }
    }

    // ---- Pairing ----

    fun pair(found: Found) = run(Phase.PAIRING) {
        val before = dao.recorder()?.takeIf { it.id == found.address }
        val stored = before?.let { vault.open(it.sessionKey) }
        val key = stored ?: Pocket.newSessionKey()
        // Stored before it is sent: a recorder keeps the first key it gets, and
        // losing that one would lock everybody out until it is reset.
        val row = (before ?: RecorderRow(found.address, found.name, found.address, "", lastSeen = System.currentTimeMillis()))
            .let { if (stored == null) it.copy(sessionKey = vault.seal(key), confirmed = false) else it }
        dao.upsert(row)
        val answer = connected(found.address) { it.login(key) }
        when (answer) {
            LoginResult.REFUSED -> {
                // This key opens nothing, so there is nothing to keep.
                if (!row.confirmed) dao.deleteRecorder(row.id)
                throw Failure(Trouble.TAKEN)
            }
            LoginResult.NO_ANSWER -> throw Failure(Trouble.INTERRUPTED)
            LoginResult.ACCEPTED -> Unit
        }
        // A recorder that has just taken its first key hangs up a second later.
        delay(reconnectPauseMs)
        connected(found.address) { client ->
            if (client.login(key) != LoginResult.ACCEPTED) throw Failure(Trouble.INTERRUPTED)
            client.setClock()
            val confirmed = dao.recorder()?.takeIf { it.id == row.id } ?: row
            dao.upsert(confirmed.copy(confirmed = true, lastSeen = System.currentTimeMillis()))
            fetch(client, row.id)
        }
    }

    suspend fun forget() {
        cancel()
        lock.withLock { dao.recorder()?.let { dao.deleteRecorder(it.id) } }
        current.value = RecorderState()
    }

    // ---- Fetching ----

    fun sync(fast: Boolean = false, byUser: Boolean = true) = run(Phase.CONNECTING, byUser) {
        val row = dao.recorder() ?: return@run
        val tally = Tally()
        try {
            connected(row.address) { client -> login(client, row); fetch(client, row.id, fast, tally) }
        } catch (e: WifiGaveUp) {
            // The recorder may still believe it is sending over WiFi; a new connection clears that.
            set { it.copy(phase = Phase.LOOKING, transfer = null, fellBack = true) }
            delay(reconnectPauseMs)
            connected(row.address) { client -> login(client, row); fetch(client, row.id, false, tally) }
        }
    }

    private class WifiGaveUp(cause: Throwable) : Exception(cause)

    /** Counts across the connections of one sync. */
    private class Tally { var brought = 0 }

    private val watching get() = synchronized(this) { job?.isActive == true && current.value.phase == Phase.WAITING }

    /** Waits for the recorder to come near, fetches what is new, and waits again. */
    fun watch(pauseMs: Long = 600_000): Boolean = !watching && run(Phase.WAITING, byUser = false) {
        while (true) {
            val row = dao.recorder() ?: return@run
            try {
                connected(row.address, whenever = true) { client ->
                    set { it.copy(phase = Phase.LOOKING, trouble = null) }
                    login(client, row)
                    fetch(client, row.id)
                }
            } catch (e: Failure) {
                if (e.trouble != Trouble.NOT_FOUND && e.trouble != Trouble.INTERRUPTED) throw e
            } catch (_: PocketException) {
                // Out of range again; the next visit starts over.
            }
            set { it.copy(phase = Phase.WAITING, transfer = null) }
            delay(pauseMs)
        }
    }

    private suspend fun login(client: PocketClient, row: RecorderRow) {
        val key = vault.open(row.sessionKey) ?: throw Failure(Trouble.KEY_LOST)
        when (client.login(key)) {
            LoginResult.ACCEPTED -> Unit
            LoginResult.REFUSED -> throw Failure(Trouble.REFUSED)
            LoginResult.NO_ANSWER -> throw Failure(Trouble.INTERRUPTED)
        }
    }

    private suspend fun fetch(client: PocketClient, recorderId: String, fast: Boolean = false, tally: Tally = Tally()) {
        set { it.copy(phase = Phase.LOOKING) }
        val info = client.info()
        dao.recorder()?.takeIf { it.id == recorderId }?.let {
            dao.upsert(
                it.copy(
                    battery = info.batteryPercent, firmware = info.firmware ?: it.firmware, wifiFirmware = info.wifiFirmware ?: it.wifiFirmware,
                    freeMb = info.freeMb, totalMb = info.totalMb, lastSeen = System.currentTimeMillis(),
                ),
            )
        }
        val support = WifiSupport.of(info.firmware, info.wifiFirmware)
        val listing = client.listAll()
        val sources = dao.sources(recorderId)
        val here = sources.filter { it.recordingId != null }.mapTo(HashSet()) { Triple(it.date, it.name, it.durationS) }
        // A deleted one stays away even if its length is listed slightly differently next time.
        // Only one that has clearly grown is more than what was deleted.
        val removed = sources.filter { it.recordingId == null }.groupBy({ it.date to it.name }) { it.durationS }
        val wanted = listing.recordings
            .filter { r -> Triple(r.date, r.name, r.durationS) !in here && removed[r.date to r.name]?.any { r.durationS <= it + GROWTH_S } != true }
            // Newest first: the conversation that just ended is the one she is waiting for.
            .sortedByDescending { it.sortKey }
        set { it.copy(missing = wanted.size, fast = support, listIncomplete = !listing.complete, onPocket = listing.recordings) }
        if (wanted.isNotEmpty()) {
            set { it.copy(phase = Phase.FETCHING) }
            if (fast && support.supported) {
                try {
                    makeSession(client, support.filesPerSession).use(scope) { session ->
                        each(client, recorderId, wanted, tally, true) { r, part, report -> overWifi(session, r, part, report) }
                    }
                } catch (e: JoinFailedException) {
                    throw Failure(Trouble.HOTSPOT, e)
                } catch (e: WifiTransferException) {
                    throw WifiGaveUp(e)
                }
            } else {
                each(client, recorderId, wanted, tally, false) { r, part, report -> overBluetooth(client, r, part, report) }
            }
        }
        dao.recorder()?.takeIf { it.id == recorderId }?.let { dao.upsert(it.copy(lastSync = System.currentTimeMillis())) }
        set { it.copy(brought = tally.brought, missing = it.skipped) }
        drain(client, recorderId)
    }

    /**
     * Fetches [wanted] one by one. One that can't be read must not keep all the
     * others from arriving, now and at every later sync, so it is left out and
     * tried again next time.
     */
    private suspend fun each(client: PocketClient, recorderId: String, wanted: List<RemoteRecording>, tally: Tally, wifi: Boolean, transfer: suspend (RemoteRecording, File, (Long, Long) -> Unit) -> Unit) {
        var inARow = 0
        for ((i, r) in wanted.withIndex()) {
            try {
                store(recorderId, r, i + 1, wanted.size, wifi, transfer)
                tally.brought++
                inARow = 0
            } catch (e: CancellationException) {
                throw e
            } catch (e: SecurityException) {
                throw e
            } catch (e: Exception) {
                // Two different ones failing on the way means it's the connection, not the recording.
                val unreadable = e is ImportException && !full(e)
                if (!unreadable && (wifi || full(e) || !client.connected || ++inARow == 2)) throw e
                set { it.copy(skipped = it.skipped + 1) }
            }
            set { it.copy(missing = wanted.size - i - 1 + it.skipped) }
        }
    }

    private suspend fun overWifi(session: WifiSession, r: RemoteRecording, part: File, report: (Long, Long) -> Unit) {
        var out = FileOutputStream(part)
        try {
            val proxy = object : java.io.OutputStream() {
                override fun write(b: Int) = out.write(b)
                override fun write(b: ByteArray, off: Int, len: Int) = out.write(b, off, len)
            }
            session.download(scope, r, proxy, { out.close(); out = FileOutputStream(part) }, report)
            out.fd.sync()
        } finally {
            out.close()
        }
    }

    private suspend fun overBluetooth(client: PocketClient, r: RemoteRecording, part: File, report: (Long, Long) -> Unit) {
        // A short transfer can't be continued at an offset, only started again.
        repeat(2) { attempt ->
            val stats = FileOutputStream(part).use { out ->
                client.download(r, { out.write(it) }, report).also { out.fd.sync() }
            }
            if (stats.verified) return
            if (attempt == 1 || !client.connected) throw PocketException("Only ${stats.received} of ${stats.announced} bytes arrived.")
        }
    }

    private var lastProgress = 0L

    private fun progress(t: Transfer) {
        val now = System.nanoTime()
        if (now - lastProgress < 100_000_000 && t.received < t.total) return
        lastProgress = now
        set { it.copy(transfer = t) }
    }

    private suspend fun store(recorderId: String, r: RemoteRecording, index: Int, count: Int, wifi: Boolean, transfer: suspend (RemoteRecording, File, (Long, Long) -> Unit) -> Unit) {
        files.requireSpace(r.estimatedBytes)
        set { it.copy(transfer = Transfer(r, 0, r.estimatedBytes, index, count, wifi)) }
        val part = files.partFile(Library.newId())
        try {
            transfer(r, part) { got, all -> progress(Transfer(r, got, if (all > 0) all else r.estimatedBytes, index, count, wifi)) }
            val started = r.startedAtMillis ?: fallbackDate(r) ?: System.currentTimeMillis()
            when (val added = importer.fromRecorder(part, SourceMap(recorderId, r.date, r.name, r.durationS, null), started, whole = true)) {
                is Added.New -> dao.recording(added.id)?.let { onArrived(it) }
                is Added.AlreadyThere -> Unit
            }
        } finally {
            part.delete()
        }
    }

    /** A recorder whose clock was never set still files recordings under a date. */
    private fun fallbackDate(r: RemoteRecording): Long? = runCatching {
        java.time.LocalDate.parse(r.date.filter { it.isDigit() }, java.time.format.DateTimeFormatter.BASIC_ISO_DATE)
            .atStartOfDay(java.time.ZoneId.systemDefault()).toInstant().toEpochMilli().takeIf { it > 1_672_531_200_000 }
    }.getOrNull()

    // ---- Deleting on the recorder ----

    /** Looks at what is on the recorder without fetching any of it. */
    fun look() = run(Phase.CONNECTING) {
        val row = dao.recorder() ?: return@run
        connected(row.address) { client ->
            login(client, row)
            set { it.copy(phase = Phase.LOOKING) }
            val listing = client.listAll()
            set { it.copy(onPocket = listing.recordings, listIncomplete = !listing.complete) }
        }
    }

    /** Deletes [removals] on the recorder, now or as soon as the fetching that is going on has ended. */
    fun remove(removals: List<Removal>) {
        synchronized(this) { removals.forEach { doomed[it.remote.date to it.remote.name] = it } }
        val started = run(Phase.CONNECTING) {
            val row = dao.recorder() ?: return@run
            connected(row.address) { client -> login(client, row); drain(client, row.id) }
        }
        val now = state.value
        if (!started && !now.busy) giveUp(now.trouble)
    }

    /** Whatever ends the work before its turn came is said, or somebody would believe it is gone. */
    private fun giveUp(trouble: Trouble?) {
        val left = synchronized(this) { doomed.values.toList().also { doomed.clear() } }
        if (left.isNotEmpty()) onRemoved(Removed(left = left, trouble = trouble))
    }

    private suspend fun drain(client: PocketClient, recorderId: String) {
        var result = Removed()
        while (true) {
            val next = synchronized(this) { doomed.values.firstOrNull() } ?: break
            set { it.copy(phase = Phase.DELETING, transfer = null) }
            val r = next.remote
            val source = dao.sources(recorderId).firstOrNull { it.date == r.date && it.name == r.name && it.durationS == r.durationS }
            if (!next.withoutCopy && !intact(source)) {
                result = result.copy(unsafe = result.unsafe + 1)
            } else {
                when (client.deleteRecording(r.date, r.name, r.durationS)) {
                    DeleteResult.GONE -> {
                        // Forgotten altogether: a later recording may get the same name after the clock was lost.
                        source?.let { dao.deleteSource(it.recorderId, it.date, it.name, it.durationS) }
                        set { s -> s.copy(onPocket = s.onPocket?.filterNot { it.date == r.date && it.name == r.name }) }
                        result = result.copy(gone = result.gone + 1)
                    }
                    else -> result = result.copy(left = result.left + next)
                }
            }
            synchronized(this) { doomed.remove(r.date to r.name) }
        }
        if (result != Removed()) onRemoved(result)
    }

    /** Whether the copy on this phone is as good as the one on the recorder. */
    private suspend fun intact(source: SourceMap?): Boolean {
        val recording = source?.recordingId?.let { dao.recording(it) } ?: return false
        val listed = source.durationS * 1000L
        return recording.durationMs >= listed - maxOf(5_000, listed / 10) && withContext(Dispatchers.IO) { files.isIntact(recording) }
    }

    private companion object {
        /** Lengths are listed in whole seconds and can differ a little between looks. */
        const val GROWTH_S = 5
    }

    /** Recordings deleted here are fetched again at the next sync. */
    suspend fun fetchRemovedAgain() = dao.recorder()?.let { dao.forgetRemoved(it.id) }
}
