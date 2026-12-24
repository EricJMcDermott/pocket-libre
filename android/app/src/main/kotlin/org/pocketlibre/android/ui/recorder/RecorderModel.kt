package org.pocketlibre.android.ui.recorder

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import org.pocketlibre.android.Graph
import org.pocketlibre.android.data.RecorderRow
import org.pocketlibre.android.data.Settings
import org.pocketlibre.android.recorder.Found
import org.pocketlibre.android.recorder.Phase
import org.pocketlibre.android.recorder.RecorderState
import org.pocketlibre.android.recorder.Removal
import org.pocketlibre.android.recorder.Trouble
import org.pocketlibre.android.ui.common.Words
import org.pocketlibre.android.ui.library.fraction
import org.pocketlibre.android.ui.library.words

data class Looking(val on: Boolean = false, val found: List<Found> = emptyList(), val slow: Boolean = false, val trouble: Trouble? = null)

fun recorderView(row: RecorderRow?, state: RecorderState, looking: Looking, removed: Int, settings: Settings): RecorderView {
    val paired = row?.confirmed == true
    val trouble = looking.trouble ?: if (paired) state.problem else state.trouble
    return RecorderView(
        step = when {
            paired -> Step.PAIRED
            state.busy -> Step.CONNECTING
            trouble != null -> Step.PROBLEM
            looking.on -> Step.SEARCHING
            else -> Step.START
        },
        found = looking.found, slow = looking.slow, problem = trouble?.let(Words::trouble), locked = trouble == Trouble.TAKEN,
        name = row?.name?.ifBlank { null } ?: "Your Pocket",
        status = when {
            state.busy -> state.words()
            state.skipped > 0 -> (if ((state.brought ?: 0) > 0) "${Words.count(state.brought ?: 0, "new recording")} fetched. " else "") +
                "${Words.count(state.skipped, "recording")} couldn't be read and ${if (state.skipped == 1) "stays" else "stay"} on your Pocket"
            state.missing > 0 -> "${Words.count(state.missing, "recording")} still on your Pocket"
            state.brought != null && state.brought > 0 -> "${Words.count(state.brought, "new recording")} fetched"
            state.brought == 0 -> "Everything is on this phone"
            state.phase == Phase.WAITING -> "Fetches by itself when it's near"
            else -> "Connected to this phone"
        } + if (state.listIncomplete && !state.busy) ". Its list was cut short, so fetch once more." else "",
        progress = state.fraction(), busy = state.busy,
        battery = row?.battery, free = row?.freeMb?.let { if (it >= 1000) Words.size(it * 1_000_000L) else "$it MB" }, firmware = row?.firmware,
        lastSync = row?.lastSync?.let { Words.ago(it).replaceFirstChar(Char::uppercase) },
        fastPossible = state.fast?.supported == true, missing = state.missing, removed = removed,
        fetchOnOpen = settings.fetchOnOpen, fetchInBackground = settings.fetchInBackground,
    )
}

@OptIn(ExperimentalCoroutinesApi::class)
class RecorderModel(private val graph: Graph) : ViewModel() {
    private val dao = graph.library.dao
    private val recorder = graph.recorder
    private val looking = MutableStateFlow(Looking())
    private var scan: Job? = null
    private var chosen: Found? = null

    val permissions get() = recorder.permissions
    val trouble: Trouble? get() = looking.value.trouble ?: recorder.state.value.trouble
    private val removed = dao.recorderFlow().flatMapLatest { r -> if (r == null) flowOf(0) else dao.removedCount(r.id) }
    val state: StateFlow<RecorderView?> = combine(dao.recorderFlow(), recorder.state, looking, removed, graph.prefs.settings, ::recorderView)
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)

    @OptIn(ExperimentalCoroutinesApi::class)
    val onPocket: StateFlow<OnPocketView> = combine(
        recorder.state, dao.recorderFlow().flatMapLatest { r -> if (r == null) flowOf(emptyList()) else dao.sourcesFlow(r.id) }, graph.library.recordings(), ::onPocketView,
    ).stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), OnPocketView())

    fun look() { recorder.look() }
    fun remove(items: List<OnPocket>) = recorder.remove(items.map { Removal(it.remote, withoutCopy = !it.here) })

    fun search() {
        recorder.clearTrouble()
        val obstacle = recorder.obstacle()
        if (obstacle != null) { looking.value = Looking(trouble = Trouble.valueOf(obstacle.name)); return }
        looking.value = Looking(on = true)
        scan?.cancel()
        scan = viewModelScope.launch {
            launch { delay(12_000); looking.update { it.copy(slow = true) } }
            try {
                recorder.scan().collect { found -> looking.update { it.copy(found = found.sortedByDescending { f -> f.rssi }) } }
            } catch (_: org.pocketlibre.core.protocol.PocketException) {
                looking.value = Looking(trouble = Trouble.NOT_FOUND)
            }
        }
    }

    fun stopSearch() { scan?.cancel(); looking.value = Looking() }
    fun connect(found: Found) { chosen = found; stopSearch(); recorder.pair(found) }

    /** Whatever was being tried when something got in the way. */
    fun again() {
        val was = trouble
        looking.value = Looking()
        viewModelScope.launch {
            when {
                dao.recorder()?.confirmed == true -> recorder.sync(fast = false)
                was == Trouble.INTERRUPTED && chosen != null -> chosen?.let(recorder::pair)
                else -> search()
            }
        }
    }

    fun dismiss() { looking.value = Looking(); recorder.clearTrouble() }
    fun sync() { recorder.sync() }
    fun fast() { recorder.sync(fast = true) }
    fun cancel() = recorder.cancel()
    fun fetchRemoved() { viewModelScope.launch { recorder.fetchRemovedAgain(); recorder.sync() } }
    fun setFetchOnOpen(on: Boolean) = graph.prefs.update { it.copy(fetchOnOpen = on) }
    fun setFetchInBackground(on: Boolean) {
        graph.prefs.update { it.copy(fetchInBackground = on) }
        if (on) recorder.watch() else if (recorder.state.value.phase == Phase.WAITING) recorder.cancel()
    }
    fun forget() { graph.scope.launch { recorder.forget() } }

    override fun onCleared() { scan?.cancel() }
}
