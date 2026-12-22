package org.pocketlibre.android.ui.library

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import org.pocketlibre.android.Graph
import org.pocketlibre.android.data.JobRow
import org.pocketlibre.android.data.Recording
import org.pocketlibre.android.data.RecorderRow
import org.pocketlibre.android.data.RecordingTag
import org.pocketlibre.android.data.TagRow
import org.pocketlibre.android.recorder.Phase
import org.pocketlibre.android.recorder.RecorderState
import org.pocketlibre.android.recorder.Removal
import org.pocketlibre.android.recorder.Trouble
import org.pocketlibre.android.ui.common.Tag
import org.pocketlibre.android.ui.common.Words
import org.pocketlibre.android.ui.tasks.TaskActions
import org.pocketlibre.android.ui.tasks.TaskItem
import org.pocketlibre.core.protocol.RemoteRecording
import org.pocketlibre.core.text.Clock

fun RecorderState.words(): String = when (phase) {
    Phase.CONNECTING -> "Connecting to your Pocket"
    Phase.PAIRING -> "Connecting to your Pocket"
    Phase.LOOKING -> "Looking for new recordings"
    Phase.FETCHING -> transfer?.let { if (it.count > 1) "Fetching recording ${it.index} of ${it.count}" else "Fetching a recording" }?.let { if (fellBack) "$it, now over Bluetooth" else it } ?: "Fetching"
    Phase.DELETING -> "Deleting from your Pocket"
    Phase.WAITING, Phase.IDLE -> ""
}

fun RecorderState.fraction(): Float? = transfer?.takeIf { it.total > 0 }?.let { (it.received.toFloat() / it.total).coerceIn(0f, 1f) }

/** Everything the list shows, from everything it depends on. */
fun libraryState(recordings: List<Recording>, jobs: List<JobRow>, recorder: RecorderRow?, state: RecorderState, playingId: String?, selection: Set<String>, tags: List<TagRow> = emptyList(), links: List<RecordingTag> = emptyList(), filter: String? = null): LibraryState {
    val work = jobs.filter { it.kind == JobRow.TRANSCRIBE }.associateBy { it.recordingId }
    val problem = state.problem?.let(Words::trouble)
    val shown = tags.firstOrNull { it.id == filter }
    val named = links.groupBy({ it.recordingId }) { it.tagId }.mapValues { (_, ids) -> tags.filter { it.id in ids } }
    val visible = if (shown == null) recordings else recordings.filter { r -> named[r.id].orEmpty().any { it.id == shown.id } }
    return LibraryState(
        groups = visible.groupBy { Words.day(it.startedAt) }.map { (day, rows) -> day to rows.map { row(it, work[it.id], it.id == playingId, named[it.id].orEmpty().filter { t -> t.id != shown?.id }) } },
        paired = recorder?.confirmed == true,
        activity = if (state.busy) Activity(state.words(), state.fraction()) else null,
        problem = problem?.let { "${it.title}. ${it.text}" },
        problemAction = problem?.action,
        selection = selection.intersect(visible.mapTo(HashSet()) { it.id }),
        attention = problem != null,
        tags = if (recordings.isEmpty()) emptyList() else tags.map { Tag(it.id, it.name, it.id == shown?.id) },
    )
}

private fun row(r: Recording, job: JobRow?, playing: Boolean, tags: List<TagRow>): RecordingRow {
    val (line, kind) = when {
        job?.state == JobRow.FAILED -> (job.error ?: "Transcribing didn't work") to LineKind.PROBLEM
        job?.state == JobRow.RUNNING -> job.stage.ifEmpty { "Transcribing" } to LineKind.WORKING
        job?.state == JobRow.WAITING -> job.stage to LineKind.QUIET
        job?.state == JobRow.QUEUED -> "Transcript comes next" to LineKind.QUIET
        r.silent -> "No speech in this one" to LineKind.QUIET
        r.excerpt.isNotEmpty() -> r.excerpt to LineKind.EXCERPT
        else -> "Audio only" to LineKind.QUIET
    }
    return RecordingRow(r.id, r.title, (listOf(Words.time(r.startedAt), Words.length(r.durationMs)) + tags.map { it.name }).joinToString(" · "), line, kind, job?.takeIf { it.state == JobRow.RUNNING }?.progress, playing, r.keepLocal)
}

class LibraryModel(private val graph: Graph) : ViewModel() {
    private val selection = MutableStateFlow(emptySet<String>())
    private val filter = MutableStateFlow<String?>(null)
    private val dao = graph.library.dao
    private val tags = combine(dao.tags(), dao.recordingTags(), filter, ::Triple)

    private val base = combine(graph.library.recordings(), graph.library.jobs.visible(), dao.recorderFlow(), ::Triple)
    val state: StateFlow<LibraryState> = combine(
        base, graph.recorder.state, graph.playback.state.map { if (it.playing) it.recordingId else null }.distinctUntilChanged(), selection, tags,
    ) { (recordings, jobs, recorder), radio, playing, chosen, (tags, links, only) -> libraryState(recordings, jobs, recorder, radio, playing, chosen, tags, links, only) }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), LibraryState(loaded = false))

    val selected: List<String> get() = state.value.selection.toList()

    fun select(id: String) = selection.update { if (id in it) it - id else it + id }
    fun show(tag: String?) { clearSelection(); filter.value = tag }
    fun clearSelection() { selection.value = emptySet() }
    fun play(id: String) { viewModelScope.launch { dao.recording(id)?.let(graph.playback::toggle) } }

    fun delete(ids: List<String>, alsoOnMac: Boolean, alsoOnPocket: Boolean) {
        clearSelection()
        graph.scope.launch { graph.remove(ids, alsoOnMac, alsoOnPocket) }
    }
}

/** What the paired recorder still has of these, as far as anyone knows. */
suspend fun Graph.onPocket(ids: List<String>): List<Removal> {
    val recorder = library.dao.recorder()?.takeIf { it.confirmed } ?: return emptyList()
    return ids.flatMap { library.dao.sourcesOf(it) }.filter { it.recorderId == recorder.id }.map { Removal(RemoteRecording(it.date, it.name, it.durationS), withoutCopy = true) }
}

/** Stops everything that still uses a recording, then deletes it, and on the Pocket too if that was asked for. */
suspend fun Graph.remove(ids: List<String>, alsoOnMac: Boolean, alsoOnPocket: Boolean = false) {
    val there = if (alsoOnPocket) onPocket(ids) else emptyList()
    if (there.isNotEmpty() && ids.any { id -> library.dao.recording(id)?.let { !files.isIntact(it) } == true }) {
        // The copy on the recorder may be the only good one left.
        say("Nothing was deleted: the audio on this phone is damaged. Delete it here only, then fetch it from your Pocket again.")
        return
    }
    for (id in ids) {
        playback.stop(id)
        processor.cancelAll(id)
        library.delete(id, alsoOnMac)
    }
    val what = if (ids.size == 1) "Recording deleted" else "${ids.size} recordings deleted"
    say(if (there.isEmpty()) what else "$what here. Your Pocket is next")
    if (there.isNotEmpty()) recorder.remove(there)
}

class TasksModel(private val graph: Graph) : ViewModel() {
    val tasks: StateFlow<List<TaskItem>?> = combine(graph.library.dao.tasks(), graph.library.recordings()) { tasks, recordings ->
        val titles = recordings.associate { it.id to it.title }
        tasks.map { t -> TaskItem(t.id, t.text, t.done, t.recordingId?.let { titles[it] }?.let { title -> title + (t.timeMs?.let { " · ${Clock.short(it)}" } ?: "") }, t.recordingId, t.timeMs) }
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)

    val actions = taskActions(graph, null)
}

fun taskActions(graph: Graph, recordingId: String?, open: (TaskItem) -> Unit = {}) = object : TaskActions {
    private fun go(block: suspend () -> Unit) { graph.scope.launch { block() } }
    override fun add(text: String) = go { graph.library.addTask(text, recordingId) }
    override fun done(id: String, done: Boolean) = go { graph.library.setTaskDone(id, done) }
    override fun edit(id: String, text: String) = go { graph.library.editTask(id, text) }
    override fun delete(id: String) = go { graph.library.deleteTask(id)?.let { t -> graph.say("Task deleted", "Undo") { graph.library.restoreTask(t) } } }
    override fun open(task: TaskItem) = open.invoke(task)
}

/** The recorder's troubles that need Android's help before trying again. */
val Trouble.needsAndroid: Boolean get() = this == Trouble.PERMISSION || this == Trouble.BLUETOOTH_OFF || this == Trouble.LOCATION_OFF
