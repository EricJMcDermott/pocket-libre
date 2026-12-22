package org.pocketlibre.android.recorder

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
import org.pocketlibre.android.data.Added
import org.pocketlibre.android.data.AudioStore
import org.pocketlibre.android.data.ImportException
import org.pocketlibre.android.data.Importer
import org.pocketlibre.android.data.Library
import org.pocketlibre.android.data.Recording
import org.pocketlibre.android.data.RecorderRow
import org.pocketlibre.android.data.SourceMap
import org.pocketlibre.android.data.Vault
import org.pocketlibre.core.protocol.JoinFailedException
import org.pocketlibre.core.protocol.LoginResult
import org.pocketlibre.core.protocol.Pocket
import org.pocketlibre.core.protocol.PocketClient
import org.pocketlibre.core.protocol.PocketException
import org.pocketlibre.core.protocol.RemoteRecording
import org.pocketlibre.core.protocol.WifiSession
import org.pocketlibre.core.protocol.WifiSupport
import java.io.File
import java.io.FileOutputStream

enum class Phase { IDLE, CONNECTING, PAIRING, LOOKING, FETCHING, WAITING }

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
}

data class Transfer(val remote: RemoteRecording, val received: Long, val total: Long, val index: Int, val count: Int, val fast: Boolean)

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
    private val keepAlive: () -> Unit = {},
    private val reconnectPauseMs: Long = 2_000,
    private val makeClient: (org.pocketlibre.core.protocol.PocketLink, CoroutineScope) -> PocketClient = { link, s -> PocketClient(link, s) },
    private val makeSession: (PocketClient, Int) -> WifiSession = { client, files -> WifiSession(client, radio.wifi(), files) },
) {
    private val dao = library.dao
    private val current = MutableStateFlow(RecorderState())
    val state: StateFlow<RecorderState> = current.asStateFlow()
    private val lock = Mutex()
    private var job: Job? = null

    val permissions get() = radio.permissions
    fun obstacle() = radio.obstacle()
    fun scan(): Flow<List<Found>> = radio.scan()

    private fun set(change: (RecorderState) -> RecorderState) = current.update(change)

    fun clearTrouble() = set { it.copy(trouble = null, detail = null, brought = null) }

    /** Runs [work] unless something is running already. */
    private fun run(phase: Phase, byUser: Boolean = true, work: suspend () -> Unit): Boolean {
        synchronized(this) {
            if (job?.isActive == true && current.value.phase != Phase.WAITING) return false
            job?.cancel()
            radio.obstacle()?.let { o ->
                set { it.copy(phase = Phase.IDLE, trouble = trouble(o), byUser = byUser) }
                return false
            }
            set { it.copy(phase = phase, trouble = null, detail = null, brought = null, transfer = null, byUser = byUser) }
            job = scope.launch(Dispatchers.Default) {
                lock.withLock {
                    try {
                        keepAlive()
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
                        fail(if (files.freeBytes() < AudioStore.RESERVE * 2) Trouble.NO_SPACE else Trouble.INTERRUPTED, e)
                    } catch (e: Exception) {
                        fail(radio.obstacle()?.let(::trouble) ?: Trouble.INTERRUPTED, e)
                    }
                }
            }
            return true
        }
    }

    private class Failure(val trouble: Trouble, cause: Throwable? = null) : Exception(trouble.name, cause)

    private fun fail(trouble: Trouble, e: Throwable) = set { it.copy(phase = Phase.IDLE, transfer = null, trouble = trouble, detail = e.message) }

    private fun trouble(o: Obstacle) = when (o) {
        Obstacle.PERMISSION -> Trouble.PERMISSION
        Obstacle.BLUETOOTH_OFF -> Trouble.BLUETOOTH_OFF
        Obstacle.LOCATION_OFF -> Trouble.LOCATION_OFF
        Obstacle.NO_BLUETOOTH -> Trouble.NO_BLUETOOTH
    }

    /** Stops whatever is going on. The recorder only stops sending when the connection goes, so it does. */
    fun cancel() {
        synchronized(this) { job?.cancel() }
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
            withContext(NonCancellable) { client.close() }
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
        connected(row.address) { client -> login(client, row); fetch(client, row.id, fast) }
    }

    /** Waits for the recorder to come near, fetches what is new, and waits again. */
    fun watch(pauseMs: Long = 600_000) = run(Phase.WAITING, byUser = false) {
        while (true) {
            val row = dao.recorder() ?: return@run
            try {
                connected(row.address, whenever = true) { client ->
                    set { it.copy(phase = Phase.LOOKING, trouble = null) }
                    login(client, row)
                    fetch(client, row.id)
                }
            } catch (e: Failure) {
                if (e.trouble != Trouble.NOT_FOUND) throw e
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

    private suspend fun fetch(client: PocketClient, recorderId: String, fast: Boolean = false) {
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
        val known = dao.sources(recorderId).map { Triple(it.date, it.name, it.durationS) }.toSet()
        // Newest first: the conversation that just ended is the one she is waiting for.
        val wanted = listing.recordings.filter { Triple(it.date, it.name, it.durationS) !in known }.sortedByDescending { it.sortKey }
        set { it.copy(missing = wanted.size, fast = support, listIncomplete = !listing.complete) }
        var brought = 0
        if (wanted.isNotEmpty()) {
            set { it.copy(phase = Phase.FETCHING) }
            val overWifi = fast && support.supported
            if (overWifi) {
                try {
                    makeSession(client, support.filesPerSession).use(scope) { session ->
                        wanted.forEachIndexed { i, r ->
                            store(recorderId, r) { part ->
                                var out = FileOutputStream(part)
                                try {
                                    val proxy = object : java.io.OutputStream() {
                                        override fun write(b: Int) = out.write(b)
                                        override fun write(b: ByteArray, off: Int, len: Int) = out.write(b, off, len)
                                    }
                                    session.download(scope, r, proxy, { out.close(); out = FileOutputStream(part) }) { got, all ->
                                        progress(Transfer(r, got, all, i + 1, wanted.size, true))
                                    }
                                    out.fd.sync()
                                } finally {
                                    out.close()
                                }
                            }
                            brought++
                            set { it.copy(missing = wanted.size - brought) }
                        }
                    }
                } catch (e: JoinFailedException) {
                    throw Failure(Trouble.HOTSPOT, e)
                } catch (e: org.pocketlibre.core.protocol.WifiTransferException) {
                    throw Failure(Trouble.HOTSPOT, e)
                }
            } else {
                wanted.forEachIndexed { i, r ->
                    store(recorderId, r) { part -> overBluetooth(client, r, part, i + 1, wanted.size) }
                    brought++
                    set { it.copy(missing = wanted.size - brought) }
                }
            }
        }
        dao.recorder()?.takeIf { it.id == recorderId }?.let { dao.upsert(it.copy(lastSync = System.currentTimeMillis())) }
        set { it.copy(brought = brought, missing = 0) }
    }

    private suspend fun overBluetooth(client: PocketClient, r: RemoteRecording, part: File, index: Int, count: Int) {
        // A short transfer can't be continued at an offset, only started again.
        repeat(2) { attempt ->
            val stats = FileOutputStream(part).use { out ->
                client.download(r, { out.write(it) }) { got, all -> progress(Transfer(r, got, all, index, count, false)) }.also { out.fd.sync() }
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

    private suspend fun store(recorderId: String, r: RemoteRecording, transfer: suspend (File) -> Unit) {
        files.requireSpace(r.estimatedBytes)
        set { it.copy(transfer = Transfer(r, 0, 0, it.transfer?.index ?: 1, it.missing, false)) }
        val part = files.partFile(Library.newId())
        try {
            transfer(part)
            val started = r.startedAtMillis ?: fallbackDate(r) ?: System.currentTimeMillis()
            when (val added = importer.fromRecorder(part, SourceMap(recorderId, r.date, r.name, r.durationS, null), started)) {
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

    /** Recordings deleted here are fetched again at the next sync. */
    suspend fun fetchRemovedAgain() = dao.recorder()?.let { dao.forgetRemoved(it.id) }
}
