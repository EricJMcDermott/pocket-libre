package org.pocketlibre.android.ui.detail

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import org.pocketlibre.android.Graph
import org.pocketlibre.android.ai.Assistant
import org.pocketlibre.android.ai.AtMac
import org.pocketlibre.android.ai.SendPlan
import org.pocketlibre.android.ai.Summarizing
import org.pocketlibre.android.data.BookmarkRow
import org.pocketlibre.android.data.ConflictRow
import org.pocketlibre.android.data.Export
import org.pocketlibre.android.data.ExportKind
import org.pocketlibre.android.data.Exports
import org.pocketlibre.android.data.JobRow
import org.pocketlibre.android.data.Recording
import org.pocketlibre.android.data.SegmentRow
import org.pocketlibre.android.data.SpeakerRow
import org.pocketlibre.android.data.SummaryRow
import org.pocketlibre.android.data.SummaryWire
import org.pocketlibre.android.data.TaskRow
import org.pocketlibre.android.data.spoken
import org.pocketlibre.android.ui.common.Tag
import org.pocketlibre.android.ui.common.Words
import org.pocketlibre.android.ui.library.remove
import org.pocketlibre.android.ui.library.taskActions
import org.pocketlibre.android.ui.tasks.TaskItem
import org.pocketlibre.core.sync.LlmJob
import org.pocketlibre.core.text.Clock

private const val PARAGRAPH = 600
private const val PAUSE_MS = 4_000L

/** Lines that belong together: one voice, no long silence, and never a wall of text. */
fun paragraphs(segments: List<SegmentRow>, speakers: List<SpeakerRow>): List<Paragraph> {
    val names = speakers.associateBy { it.id }
    val out = mutableListOf<Paragraph>()
    var lines = mutableListOf<SegmentRow>()
    fun close() {
        val first = lines.firstOrNull() ?: return
        val speaker = first.speakerId?.let(names::get)
        val previous = out.lastOrNull()
        out += Paragraph(
            first.id, speaker?.id, speaker?.display ?: if (speakers.isNotEmpty()) "Someone" else null, (speaker?.number ?: 6) - 1,
            previous == null || previous.speakerId != speaker?.id, lines.all { it.overlap }, lines.map { Line(it.id, it.startMs, it.endMs, it.text, it.speakerId) },
        )
        lines = mutableListOf()
    }
    for (s in segments) {
        val last = lines.lastOrNull()
        if (last != null && (last.speakerId != s.speakerId || last.overlap != s.overlap || s.startMs - last.endMs > PAUSE_MS || lines.sumOf { it.text.length } + s.text.length > PARAGRAPH)) close()
        lines += s
    }
    close()
    return out
}

/** Whether two sentences say the same thing, a word or two aside. */
internal fun sameWords(a: String, b: String): Boolean {
    fun words(s: String) = s.lowercase().split(Regex("[^\\p{L}\\p{N}]+")).filterTo(HashSet()) { it.isNotEmpty() }
    val x = words(a)
    val y = words(b)
    if (x == y) return true
    return minOf(x.size, y.size) >= 3 && x.intersect(y).size >= 0.7 * maxOf(x.size, y.size)
}

/** Says each thing once: what is a task already isn't suggested, and what is suggested isn't a point as well. */
internal fun brief(s: SummaryRow, tasks: List<TaskRow>, times: Map<String, Long>, outdated: Boolean): SummaryView {
    fun entries(json: String, open: Boolean = false) = SummaryWire.lines(json).map { l ->
        val segment = l.segmentIds.firstOrNull { it in times }
        SummaryEntry(l.text, segment?.let(times::get), segment, open)
    }.distinctBy { it.text }
    val actions = entries(s.actions)
    // A task that was reworded after it was taken still belongs to the same moment.
    val spoken = tasks.mapNotNull { it.segmentId }.groupingBy { it }.eachCount()
    val offered = actions.mapNotNull { it.segmentId }.groupingBy { it }.eachCount()
    val left = actions.filter { e -> tasks.none { sameWords(it.text, e.text) } && (e.segmentId == null || (spoken[e.segmentId] ?: 0) < offered.getValue(e.segmentId)) }
    val points = (entries(s.decisions) + entries(s.questions, true)).distinctBy { it.text }.filter { p -> actions.none { sameWords(it.text, p.text) } }
    return SummaryView(s.recap, points, left, outdated, onMac = !s.model.startsWith("claude"))
}

private data class Text(val recording: Recording?, val segments: List<SegmentRow>, val speakers: List<SpeakerRow>, val summary: SummaryRow?)
private data class Around(val marks: List<BookmarkRow>, val tasks: List<TaskRow>, val jobs: List<JobRow>, val writers: Writers, val conflicts: Int)
private data class Writers(val claude: Summarizing, val mac: AtMac?, val macReady: Boolean)

internal fun describe(m: AtMac): String = when {
    m.state == LlmJob.QUEUED && m.ahead > 0 -> if (m.ahead == 1) "Your Mac has one more to finish first" else "Your Mac has ${m.ahead} more to finish first"
    m.state == LlmJob.QUEUED -> "Waiting for your Mac"
    m.state == LlmJob.LOADING -> "Your Mac is getting ready"
    // Up to two steps are the summary and the to-dos; more mean that the recording was split.
    m.steps > 2 -> "Your Mac is writing, part ${(m.step + 1).coerceAtMost(m.steps)} of ${m.steps}"
    else -> "Your Mac is writing"
}

@OptIn(FlowPreview::class)
class DetailModel(private val graph: Graph, val id: String, private val at: Long?) : ViewModel() {
    private val library = graph.library
    private val dao = library.dao
    private val exports = Exports(graph.context, library)

    val gone = MutableStateFlow(false)
    val peaks = MutableStateFlow<ByteArray?>(null)
    val consent = MutableStateFlow<SendPlan?>(null)
    val playback = graph.playback.state
    private val typed = MutableStateFlow<String?>(null)

    private val texts = combine(dao.recordingFlow(id), dao.segmentsFlow(id), dao.speakersFlow(id), dao.summaryFlow(id), ::Text)
    private val tags = combine(dao.tags(), dao.recordingTags()) { all, links ->
        val own = links.filter { it.recordingId == id }.mapTo(HashSet()) { it.tagId }
        all.map { Tag(it.id, it.name, it.id in own) }
    }
    private val writers = combine(graph.assistant.summarizing, graph.macSummaries.writing, graph.desktop.status) { claude, mac, status -> Writers(claude, mac[id], status.llm?.installed == true) }
    private val around = combine(
        dao.bookmarksFlow(id), dao.tasksFlow(id), library.jobs.ofRecording(id), writers, library.sync.conflicts().map { all -> all.count { it.recordingId == id } }, ::Around,
    )
    val state: StateFlow<DetailState?> = combine(texts, around, graph.prefs.settings, tags) { t, a, settings, tags -> t.recording?.let { r -> build(r, t, a, settings.language).copy(tags = tags) } }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)

    val conflicts = library.sync.conflicts().map { all -> all.filter { it.recordingId == id } }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    init {
        viewModelScope.launch {
            val r = dao.recording(id)
            if (r == null) { gone.value = true; return@launch }
            if (at != null) graph.playback.seek(r, at, false)
            runCatching { graph.processor.peaks(id) }.onSuccess { peaks.value = it }
        }
        viewModelScope.launch { typed.filterNotNull().debounce(400).collect { store(it) } }
    }

    private suspend fun store(note: String) = library.setNote(id, note)

    override fun onCleared() {
        // Leaving within the pause must not lose the last words.
        typed.value?.let { note -> graph.scope.launch { store(note) } }
    }

    private fun build(r: Recording, t: Text, a: Around, general: String): DetailState {
        val times = t.segments.associate { it.id to it.startMs }
        val job = a.jobs.firstOrNull { it.active } ?: a.jobs.firstOrNull { it.state == JobRow.FAILED }
        val summary = t.summary?.let { brief(it, a.tasks, times, it.revision != r.revision) }
        val mine = a.writers.claude.takeIf { it.recordingId == id }
        val language = r.language ?: general
        return DetailState(
            id = id, title = r.title, meta = "${Words.full(r.startedAt)} · ${Words.length(r.durationMs)}", durationMs = r.durationMs, positionMs = r.positionMs, note = r.note,
            paragraphs = paragraphs(t.segments, t.speakers),
            voices = t.speakers.map { Voice(it.id, it.display, !it.name.isNullOrBlank(), it.number - 1) },
            marks = a.marks.map { Mark(it.id, it.timeMs, it.label) },
            tasks = a.tasks.map { TaskItem(it.id, it.text, it.done, it.timeMs?.let { ms -> "Listen at ${Clock.short(ms)}" }, id, it.timeMs) },
            summary = summary,
            summarizing = mine?.takeIf { it.running }?.let { it.step to it.steps },
            summaryProblem = mine?.failure?.let(Assistant::explain),
            macReady = a.writers.macReady, onMac = a.writers.mac?.takeIf { it.problem == null }?.let(::describe), macProblem = a.writers.mac?.problem,
            work = job?.let { work(it) },
            silent = r.silent, complete = r.transcriptComplete, local = r.keepLocal,
            spoken = (r.spoken ?: general).takeIf { it.isNotEmpty() }?.let(Words::language).orEmpty(),
            languageTag = language,
            conflicts = a.conflicts,
            startOnNotes = r.note.isNotBlank() || a.tasks.isNotEmpty() || summary != null,
        )
    }

    private fun work(j: JobRow) = Work(
        j.id,
        when (j.state) {
            JobRow.FAILED -> (if (j.kind == JobRow.SPEAKERS) "The speakers couldn't be told apart. " else "") + (j.error ?: "This didn't work.")
            JobRow.QUEUED -> if (j.kind == JobRow.SPEAKERS) "Telling speakers apart comes next" else "Waiting for another recording to finish"
            else -> j.stage.ifEmpty { "Transcribing" }
        },
        j.progress.takeIf { j.state == JobRow.RUNNING }, j.state == JobRow.FAILED,
    )

    private fun go(block: suspend () -> Unit) { graph.scope.launch { block() } }
    private fun withRecording(block: (Recording) -> Unit) { viewModelScope.launch { dao.recording(id)?.let(block) } }

    val tasks = taskActions(graph, id)

    fun rename(title: String) = go { library.rename(id, title) }
    fun setNote(text: String) { typed.value = text }
    fun toggle() = withRecording { graph.playback.toggle(it) }
    fun seek(ms: Long, play: Boolean) = withRecording { graph.playback.seek(it, ms, play) }
    fun skip(ms: Long) = graph.playback.skip(ms)
    fun setSpeed(speed: Float) = graph.playback.setSpeed(speed)

    fun mark(ms: Long, onName: (Mark) -> Unit) = go {
        val b = library.addBookmark(id, ms, "")
        graph.say("Marked ${Clock.short(ms)}", "Name it") { onName(Mark(b.id, b.timeMs, b.label)) }
    }

    fun addTask(line: Line) = go {
        val t = library.addTask(line.text, id, line.id, line.startMs)
        graph.say("Added to Tasks", "Undo") { library.deleteTask(t.id) }
    }

    fun renameMark(mark: Mark, label: String) = go { library.renameBookmark(mark.id, label.trim()) }
    fun deleteMark(mark: Mark) = go { library.deleteBookmark(mark.id) }

    fun correct(line: Line, text: String, voice: String?, fresh: Boolean) = go {
        if (text.trim() != line.text) library.editSegment(line.id, text.trim())
        val target = if (fresh) library.addSpeaker(id, null).id else voice
        if (target != line.speakerId) library.setSegmentSpeaker(listOf(line.id), target)
    }

    fun tag(tag: Tag) = go { library.setTag(id, tag.id, !tag.on) }
    fun newTag(name: String) = go { library.addTag(name, id) }

    fun nameVoice(voice: Voice, name: String) = go { library.renameSpeaker(voice.id, name.trim()) }
    fun mergeVoices(from: Voice, into: Voice) = go { library.mergeSpeakers(from.id, into.id) }

    fun transcribe() = go { graph.processor.transcribe(id, byUser = true) }
    fun identifySpeakers() = go { graph.processor.identifySpeakers(id, byUser = true) }
    fun retry(job: String) = go { graph.processor.retry(job) }

    /** Stopping by hand also means: don't start over by yourself. */
    fun stop(job: String) = go {
        if (library.jobs.job(job)?.kind == JobRow.TRANSCRIBE) library.updateFlags(id) { it.copy(autoTranscribe = false) }
        graph.processor.cancel(job)
    }

    fun setLanguage(tag: String, again: Boolean) = go {
        library.updateFlags(id) { it.copy(language = tag) }
        if (again) graph.processor.transcribe(id, byUser = true)
    }

    fun setLocal(on: Boolean) = go {
        if (on && graph.assistant.summarizing.value.recordingId == id) graph.assistant.stopSummary()
        library.updateFlags(id) { it.copy(keepLocal = on) }
        graph.say(if (on) "This recording never goes to Claude" else "You can ask Claude about this one again")
    }

    fun planSummary() { viewModelScope.launch { consent.value = graph.assistant.planSummary(id) } }
    fun summarize(plan: SendPlan) { consent.value = null; graph.assistant.summarize(plan) }
    fun stopSummary() = graph.assistant.stopSummary()
    fun dismissSummaryProblem() = graph.assistant.dismissSummaryFailure()
    fun summarizeOnMac() = graph.macSummaries.summarize(id)
    fun stopOnMac() = graph.macSummaries.stop(id)
    fun dismissMacProblem() = graph.macSummaries.dismiss(id)
    fun take(entries: List<SummaryEntry>) = go { entries.forEach { library.addTask(it.text, id, it.segmentId, it.timeMs) } }

    suspend fun export(kind: ExportKind): Export = exports.make(id, kind)
    suspend fun share(export: Export) = exports.share(export)
    suspend fun save(export: Export, target: android.net.Uri) = exports.save(export, target)

    fun resolve(conflict: ConflictRow, value: String?) = go { library.resolveConflict(conflict, value) }
    suspend fun size(): String = Words.size(dao.recording(id)?.sizeBytes ?: 0)

    fun delete(alsoOnMac: Boolean, alsoOnPocket: Boolean) {
        gone.value = true
        go { graph.remove(listOf(id), alsoOnMac, alsoOnPocket) }
    }

    suspend fun hasKey() = graph.prefs.settings.first().hasAiKey
}
