package org.pocketlibre.android.desktop

import android.os.Build
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull
import org.pocketlibre.android.data.AudioStore
import org.pocketlibre.android.data.Library
import org.pocketlibre.android.data.Prefs
import org.pocketlibre.android.data.SyncField
import org.pocketlibre.core.sync.HubClient
import org.pocketlibre.core.sync.HubException
import org.pocketlibre.core.sync.HubLink
import org.pocketlibre.core.sync.HubLlm
import org.pocketlibre.core.sync.PairingInvite
import org.pocketlibre.core.sync.SyncOp
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.SocketTimeoutException

enum class MacState { UNPAIRED, AWAY, CONNECTED, REVOKED }

/** [llm] is only known while connected, and never from a companion older than it. [unwatched] means the sync is stopped, so AWAY says nothing about the Mac. */
data class MacStatus(val state: MacState = MacState.UNPAIRED, val sendingAudio: String? = null, val problem: String? = null, val llm: HubLlm? = null, val unwatched: Boolean = false)

/** Keeps notes the same on the phone and the Mac while both are awake and on the same network. */
class DesktopSync(
    private val scope: CoroutineScope,
    private val library: Library,
    private val files: AudioStore,
    private val prefs: Prefs,
    private val findMac: suspend (HubLink) -> String? = ::askNetwork,
    private val retryMs: Long = 4_000,
) {
    private val current = MutableStateFlow(if (prefs.hub() != null) MacStatus(MacState.AWAY, unwatched = true) else MacStatus())
    val status: StateFlow<MacStatus> = current.asStateFlow()
    val pending: Flow<Int> = library.sync.pendingCount()
    private var job: Job? = null
    private val sending = Mutex()

    init {
        library.syncing = prefs.hub() != null
    }

    /** Runs while the app is open; there is no hidden background connection. */
    @Synchronized
    fun start() {
        if (job?.isActive == true || prefs.hub() == null) return
        job = scope.launch(Dispatchers.IO) { loop() }
    }

    @Synchronized
    fun stop() {
        job?.cancel()
        job = null
        current.update {
            when (it.state) {
                MacState.CONNECTED -> MacStatus(MacState.AWAY, unwatched = true)
                MacState.AWAY -> it.copy(unwatched = true)
                else -> it
            }
        }
    }

    private suspend fun loop() {
        var wait = retryMs
        while (true) {
            val link = prefs.hub() ?: return
            try {
                val client = HubClient(link)
                val hub = client.status()
                wait = retryMs
                current.value = MacStatus(MacState.CONNECTED, llm = hub.llm)
                session(client)
            } catch (e: CancellationException) {
                throw e
            } catch (e: HubException) {
                if (e.kind == HubException.Kind.UNAUTHORIZED) {
                    disconnect()
                    current.value = MacStatus(MacState.REVOKED)
                    return
                }
                current.value = MacStatus(MacState.AWAY, problem = e.message.takeIf { e.kind != HubException.Kind.UNREACHABLE })
                // The Mac gets a new address now and then; its certificate stays.
                val found = findMac(link)
                if (found != null && found !in link.hosts) prefs.update { it.copy(hubHosts = (listOf(found) + it.hubHosts).take(4)) }
                else if (found == null || found != link.hosts.first()) {
                    delay(wait)
                    wait = (wait * 2).coerceAtMost(60_000)
                } else delay(wait)
            }
        }
    }

    private suspend fun session(client: HubClient) = coroutineScope {
        push(client)
        launch {
            library.outboxChanged.collect {
                // Typing arrives letter by letter; a short pause makes it one change.
                delay(250)
                push(client)
            }
        }
        launch {
            library.recordings().collect { if (prefs.settings.value.syncAudio) sendAudio(client) }
        }
        while (true) {
            val answer = client.changes(prefs.syncCursor, if (prefs.syncCursor == 0L) 0 else WAIT_S)
            if (answer.changes.isNotEmpty()) library.applyRemote(answer.changes, prefs.deviceId)
            prefs.syncCursor = answer.cursor
            current.update { it.copy(llm = answer.llm) }
            synced()
        }
    }

    private fun synced() = prefs.update { it.copy(hubLastSync = System.currentTimeMillis()) }

    private suspend fun push(client: HubClient) = sending.withLock {
        while (true) {
            val rows = library.sync.pending(BATCH)
            if (rows.isEmpty()) break
            // From here on they must be repeated unchanged until the Mac has answered.
            library.sync.markSent(rows.map { it.seq })
            val ops = rows.map { SyncOp(it.opId, it.entity, it.entityId, it.recordingId, it.field, it.value, it.baseRev, it.kind, it.ts) }
            library.settle(rows, client.push(ops).results)
            synced()
        }
    }

    private suspend fun sendAudio(client: HubClient) {
        for (r in library.dao.allRecordings().sortedByDescending { it.startedAt }) {
            if (library.sync.rev(AUDIO, r.id, "") != null) continue
            current.update { it.copy(sendingAudio = r.id) }
            client.uploadAudio(r.id, files.audioFile(r), r.sha256) { _, _ -> }
            library.sync.upsert(SyncField(AUDIO, r.id, "", r.id, 1))
        }
        current.update { it.copy(sendingAudio = null) }
    }

    fun setAudio(on: Boolean) {
        prefs.update { it.copy(syncAudio = on) }
        if (on) {
            stop()
            start()
        }
    }

    suspend fun pair(invite: PairingInvite, onWaiting: () -> Unit) {
        stop()
        val name = Build.MODEL?.take(40) ?: "Phone"
        val link = HubClient.pair(invite, prefs.deviceId, name, onWaiting = onWaiting)
        prefs.setHub(link)
        library.syncing = true
        library.enqueueEverything()
        current.value = MacStatus(MacState.AWAY)
        start()
    }

    /** Ends the pairing here, and on the Mac too if it can be reached. */
    suspend fun unpair() {
        stop()
        prefs.hub()?.let { link -> withTimeoutOrNull(5_000) { runCatching { HubClient(link).unpair() } } }
        disconnect()
        current.value = MacStatus()
    }

    private suspend fun disconnect() {
        prefs.setHub(null)
        prefs.update { it.copy(syncAudio = false, macAuto = false) }
        library.syncing = false
        library.stopSyncing()
    }

    companion object {
        const val AUDIO = "audio"
        private const val BATCH = 200
        private const val WAIT_S = 25

        /** Asks the local network where the paired Mac is. The answer is only a hint: the certificate decides. */
        suspend fun askNetwork(link: HubLink): String? = runCatching {
            runInterruptible(Dispatchers.IO) {
                DatagramSocket().use { socket ->
                    socket.broadcast = true
                    socket.soTimeout = 1_200
                    val question = "pocket-libre-find ${link.hubId}".toByteArray()
                    socket.send(DatagramPacket(question, question.size, InetAddress.getByName("255.255.255.255"), link.port))
                    val answer = DatagramPacket(ByteArray(128), 128)
                    try {
                        socket.receive(answer)
                        answer.address.hostAddress.takeIf { String(answer.data, 0, answer.length) == "pocket-libre-here ${link.hubId}" }
                    } catch (_: SocketTimeoutException) {
                        null
                    }
                }
            }
        }.onFailure { if (it is CancellationException) throw it }.getOrNull()
    }
}
