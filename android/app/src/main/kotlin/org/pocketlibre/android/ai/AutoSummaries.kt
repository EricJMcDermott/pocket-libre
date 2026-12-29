package org.pocketlibre.android.ai

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import org.pocketlibre.android.data.Library
import org.pocketlibre.android.data.Prefs
import org.pocketlibre.android.desktop.MacState
import org.pocketlibre.android.desktop.MacStatus
import org.pocketlibre.core.sync.HubClient
import org.pocketlibre.core.sync.HubException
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
) {
    /**
     * Counts everything after which there may be something to do: a job that ended,
     * the Mac being back, Claude being done. While the Mac is away, no timer asks for it.
     */
    private val reasons = MutableStateFlow(0)
    /** The last of them when the Mac was left without its model. Only a newer one is a reason to go on. */
    private var spent = -1

    init {
        scope.launch { mac.map(::ready).distinctUntilChanged().collect { if (it) look() } }
        scope.launch { claude.map { it.running }.distinctUntilChanged().collect { if (!it) look() } }
        scope.launch {
            prefs.settings.map { it.macAuto }.distinctUntilChanged().collectLatest { on ->
                if (on) reasons.collect { if (it > spent) while (one()) Unit }
            }
        }
    }

    fun transcribed(recordingId: String) = prefs.update { if (it.macAuto && recordingId !in it.macQueue) it.copy(macQueue = it.macQueue + recordingId) else it }

    fun settled(recordingId: String) { if (recordingId in prefs.settings.value.macQueue) prefs.update { it.copy(macQueue = it.macQueue - recordingId) } }

    fun look() = reasons.update { it + 1 }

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
            Outcome.UNLOADED -> { spent = reasons.value; false }
            Outcome.LATER -> { delay(laterMs); true }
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
        prefs.hub()?.let { HubClient(it).status().llm }
    } catch (_: HubException) {
        null
    }
}
