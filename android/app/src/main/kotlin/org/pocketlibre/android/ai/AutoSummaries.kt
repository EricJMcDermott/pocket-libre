package org.pocketlibre.android.ai

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import org.pocketlibre.android.data.Library
import org.pocketlibre.android.data.Prefs
import org.pocketlibre.android.desktop.MacState
import org.pocketlibre.android.desktop.MacStatus
import org.pocketlibre.core.sync.HubClient
import org.pocketlibre.core.sync.HubException
import org.pocketlibre.core.sync.HubLink
import org.pocketlibre.core.sync.HubLlm

/**
 * Has every new transcript summarised on the Mac while that is switched on.
 *
 * What is still to be done is kept in the settings, so it outlives the app. The
 * Mac gets one recording at a time and the next when that one is back, so
 * whoever asks by hand never waits behind more than one of these.
 */
class AutoSummaries(
    scope: CoroutineScope,
    private val library: Library,
    private val prefs: Prefs,
    private val summaries: MacSummaries,
    private val mac: StateFlow<MacStatus>,
    private val claude: StateFlow<Summarizing>,
    private val laterMs: Long = 60_000,
    private val status: suspend (HubLink) -> HubLlm? = { HubClient(it).status().llm },
) {
    private val looks = MutableStateFlow(0)
    /** Each return of the Mac is a reason of its own, even if it left and came back while nobody was looking. */
    @Volatile private var reconnects = 0
    private val connections = flow {
        var previous: Boolean? = null
        mac.map(::ready).distinctUntilChanged().collect { now ->
            if (now && previous == false) reconnects++
            previous = now
            emit(now to reconnects)
        }
    }
    /** Everything after which there may be something to do. It isn't asked for on a timer while the Mac is away. */
    private val reasons = combine(
        looks, connections, claude.map { it.running },
    ) { looked, connection, writing -> Triple(looked, connection.first, writing) to connection.second }.distinctUntilChanged()
    /** What came up while the Mac was still writing the one it gave up on, which is no reason to go on. */
    private var spent: Pair<Triple<Int, Boolean, Boolean>, Int>? = null

    init {
        scope.launch {
            prefs.settings.map { it.macAuto }.distinctUntilChanged().collectLatest { on ->
                if (on) reasons.conflate().collect {
                    val ignored = it == spent
                    spent = null
                    if (!ignored) while (one()) Unit
                }
            }
        }
    }

    fun transcribed(recordingId: String) = prefs.update { if (it.macAuto && recordingId !in it.macQueue) it.copy(macQueue = it.macQueue + recordingId) else it }

    fun settled(recordingId: String) { if (recordingId in prefs.settings.value.macQueue) prefs.update { it.copy(macQueue = it.macQueue - recordingId) } }

    fun look() = looks.update { it + 1 }

    /** True when it makes sense to go on with the next one right away. */
    private suspend fun one(): Boolean {
        val id = next() ?: return false
        if (model()?.installed != true) {
            // Only a hiccup if the sync still has the Mac; otherwise it says when the Mac is back.
            if (!ready(mac.value)) return false
            delay(laterMs)
            return true
        }
        val outcome = summaries.automatically(id)
        if (outcome != Outcome.LATER) settled(id)
        return when (outcome) {
            Outcome.SETTLED -> true
            // Stopped on the Mac, or out of memory there: the next one would only load the model again.
            Outcome.FAILED -> {
                val before = reconnects
                stillLoaded().also { if (!it) spent = Triple(looks.value, ready(mac.value), claude.value.running) to before }
            }
            Outcome.LATER -> { delay(laterMs); true }
        }
    }

    /** No answer says nothing about the model, so it is asked for until there is one or the Mac is gone. */
    private suspend fun stillLoaded(): Boolean {
        var missed = 0
        while (true) {
            val now = model()
            // Unloading an idle model is not somebody stopping it.
            if (now != null) return now.loaded || (now.state == "stopped" && now.idleUnloaded)
            val state = mac.value
            if (!ready(state)) {
                // Without the app open, nothing watches the Mac, so ask it directly a few more times.
                if (!state.unwatched || ++missed >= 4) return false
            }
            delay(laterMs)
        }
    }

    private fun ready(mac: MacStatus) = mac.state == MacState.CONNECTED && mac.llm?.installed == true

    private suspend fun next(): String? {
        for (id in prefs.settings.value.macQueue) {
            if (library.dao.recording(id)?.silent != false || library.dao.summary(id) != null) { settled(id); continue }
            // The names of the speakers belong into it. Somebody who asked by hand or asked Claude comes first.
            val busy = library.jobs.listOf(id).any { it.active } || summaries.writing.value[id].let { it != null && it.problem == null } || claude.value.let { it.running && it.recordingId == id }
            if (!busy) return id
        }
        return null
    }

    /** Asks the Mac itself: the app may be in the background, where nothing else keeps in touch with it. */
    private suspend fun model(): HubLlm? = try {
        prefs.hub()?.let { status(it) }
    } catch (_: HubException) {
        null
    }
}
