package org.pocketlibre.android.ui.detail

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.interaction.DragInteraction
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import org.pocketlibre.android.playback.PlaybackState
import org.pocketlibre.android.ui.common.Deck
import org.pocketlibre.android.ui.common.Edge
import org.pocketlibre.android.ui.common.Hairline
import org.pocketlibre.android.ui.common.LocalEdge
import org.pocketlibre.android.ui.common.fadesUnder
import org.pocketlibre.android.ui.common.page
import org.pocketlibre.android.ui.common.Icons
import org.pocketlibre.android.ui.common.Notice
import org.pocketlibre.android.ui.common.ProgressLine
import org.pocketlibre.android.ui.common.QuietButton
import org.pocketlibre.android.ui.common.SecondaryButton
import org.pocketlibre.android.ui.common.Tab
import org.pocketlibre.android.ui.common.Tag
import org.pocketlibre.android.ui.common.ToolButton
import org.pocketlibre.android.ui.common.TopBar
import org.pocketlibre.android.ui.tasks.AddTask
import org.pocketlibre.android.ui.tasks.TaskActions
import org.pocketlibre.android.ui.tasks.TaskItem
import org.pocketlibre.android.ui.tasks.TaskRow
import org.pocketlibre.android.ui.theme.Pocket
import org.pocketlibre.android.ui.theme.Type
import org.pocketlibre.core.text.Clock

@Immutable data class Line(val id: String, val startMs: Long, val endMs: Long, val text: String, val speakerId: String?)

@Immutable
data class Paragraph(
    val key: String,
    val speakerId: String?,
    val speaker: String?,
    val voice: Int,
    /** False where the same person simply goes on. */
    val opensTurn: Boolean,
    val overlap: Boolean,
    val lines: List<Line>,
) {
    val startMs: Long get() = lines.first().startMs
    val endMs: Long get() = lines.last().endMs
}

@Immutable data class Voice(val id: String, val name: String, val named: Boolean, val color: Int)
@Immutable data class Mark(val id: String, val timeMs: Long, val label: String)
/** [actions] are only those that aren't among the tasks yet; nothing is said twice. */
@Immutable data class SummaryView(val recap: String, val points: List<SummaryEntry>, val actions: List<SummaryEntry>, val outdated: Boolean, val onMac: Boolean = false)
@Immutable data class SummaryEntry(val text: String, val timeMs: Long?, val segmentId: String?, val open: Boolean = false)

@Immutable
data class Work(val id: String, val text: String, val progress: Float?, val failed: Boolean = false, val stoppable: Boolean = true)

@Immutable
data class DetailState(
    val id: String = "",
    val title: String = "",
    val meta: String = "",
    val durationMs: Long = 0,
    val positionMs: Long = 0,
    val note: String = "",
    val paragraphs: List<Paragraph> = emptyList(),
    val voices: List<Voice> = emptyList(),
    val marks: List<Mark> = emptyList(),
    val tags: List<Tag> = emptyList(),
    val tasks: List<TaskItem> = emptyList(),
    val summary: SummaryView? = null,
    val summarizing: Pair<Int, Int>? = null,
    val summaryProblem: String? = null,
    /** The paired Mac is here and can write summaries itself. */
    val macReady: Boolean = false,
    /** What the Mac is doing for this recording. */
    val onMac: String? = null,
    val macProblem: String? = null,
    val work: Work? = null,
    val silent: Boolean = false,
    val complete: Boolean = false,
    val local: Boolean = false,
    /** What is spoken, as far as anyone knows. */
    val spoken: String = "",
    val languageTag: String = "",
    val conflicts: Int = 0,
    val startOnNotes: Boolean = false,
) {
    /** One person talking to themselves: names over the paragraphs would say nothing. */
    val solo: Boolean = paragraphs.flatMapTo(HashSet()) { p -> p.lines.mapNotNull { it.speakerId } }.size <= 1
    val writing: Boolean get() = summarizing != null || onMac != null
}

interface DetailActions : TaskActions {
    fun back() {}
    fun rename(title: String) {}
    fun setNote(text: String) {}
    fun toggle() {}
    fun seek(ms: Long, play: Boolean) {}
    fun skip(ms: Long) {}
    fun setSpeed(speed: Float) {}
    fun mark(ms: Long) {}
    fun editMark(mark: Mark) {}
    fun editLine(line: Line) {}
    /** Everything that can be done with one line. */
    fun choose(line: Line) {}
    fun addTask(line: Line) {}
    fun copy(line: Line) {}
    fun ask(line: Line) {}
    fun editVoice(voiceId: String) {}
    fun tag() {}
    fun export() {}
    fun ask() {}
    fun summarize() {}
    fun stopSummary() {}
    fun dismissSummaryProblem() {}
    fun summarizeOnMac() {}
    fun stopOnMac() {}
    fun dismissMacProblem() {}
    fun take(entries: List<SummaryEntry>) {}
    fun transcribe() {}
    fun identifySpeakers() {}
    fun stopWork(id: String) {}
    fun retryWork(id: String) {}
    fun chooseLanguage() {}
    fun setLocal(on: Boolean) {}
    fun delete() {}
    fun resolveConflicts() {}
}

@Composable
fun DetailScreen(state: DetailState, playback: State<PlaybackState>, peaks: ByteArray?, actions: DetailActions, openAt: Long? = null) {
    val c = Pocket.colors
    var tab by rememberSaveable(state.id) { mutableIntStateOf(if (openAt == null && state.startOnNotes) 0 else 1) }
    val notes = rememberLazyListState()
    val transcript = rememberLazyListState()
    val mine by remember(state.id) { derivedStateOf { playback.value.recordingId == state.id } }
    var parked by rememberSaveable(state.id) { mutableStateOf(openAt ?: state.positionMs) }
    LaunchedEffect(state.id) { snapshotFlow { playback.value }.collect { if (it.recordingId == state.id) parked = it.positionMs } }
    val position by remember(state.id) { derivedStateOf { if (playback.value.recordingId == state.id) playback.value.positionMs else parked } }
    val typing = WindowInsets.ime.getBottom(LocalDensity.current) > 0

    val find = rememberSaveable(state.id, saver = Finder.Saver) { Finder() }
    LaunchedEffect(state.paragraphs) { find.search(state.paragraphs) }
    // Names appear on a recording with one voice once someone asks to give that voice a name.
    var labels by rememberSaveable(state.id) { mutableStateOf(false) }

    LaunchedEffect(openAt, state.paragraphs.isNotEmpty()) {
        if (openAt != null && state.paragraphs.isNotEmpty()) {
            val at = state.paragraphs.indexOfLast { it.startMs <= openAt }.coerceAtLeast(0)
            transcript.scrollToItem(at + HEADERS)
        }
    }

    Column(Modifier.fillMaxSize()) {
        BackHandler(find.open) { find.close() }
        val scrolled by remember(tab) { derivedStateOf { (if (tab == 0) notes else transcript).firstVisibleItemIndex > 0 } }
        TopBar(actions::back, if (scrolled) state.title else null) {
            if (state.paragraphs.isNotEmpty()) ToolButton(Icons.Ask, "Ask about this recording", actions::ask)
            ToolButton(Icons.Share, "Export", actions::export)
            Menu(state, actions, onName = { labels = true; tab = 1; state.voiceOfSolo?.let(actions::editVoice) })
        }
        Box(Modifier.weight(1f)) {
            when (tab) {
                0 -> Notes(state, notes, actions, { Header(state, actions) }, { Tabs(tab, { tab = it }) })
                else -> Transcript(state, transcript, { position }, { mine && playback.value.playing }, actions, find, labels || !state.solo, { Header(state, actions) }, {
                    if (find.open) FindBar(find) else Tabs(tab, { tab = it }, onFind = if (state.paragraphs.isEmpty()) null else find::start)
                })
            }
        }
        // The keyboard needs the room more than the player does.
        if (!typing) {
            Deck(
                peaks, mine && playback.value.playing, position, state.durationMs, playback.value.speed, state.marks.map { it.timeMs },
                onToggle = actions::toggle,
                onSeek = { parked = it; actions.seek(it, false) },
                onSkip = { if (mine) actions.skip(it) else (parked + it).coerceIn(0, state.durationMs).let { t -> parked = t; actions.seek(t, false) } },
                onSpeed = actions::setSpeed,
                onMark = { actions.mark(position) },
                problem = if (mine && playback.value.error) "This recording can't be played. You can still export the file." else null,
            )
        }
    }
}

/** The one voice a solo recording has, if it was told apart at all. */
private val DetailState.voiceOfSolo: String? get() = if (solo) paragraphs.firstNotNullOfOrNull { it.speakerId } else null

/** Title and status scroll away; the tabs below them stay at the top. Both lists start with these two. */
internal const val HEADERS = 2
internal val TABS = 57.dp

/**
 * The space the tabs take once they stick is padding of the list, so whatever a
 * list is told to scroll to ends up right below them and never underneath. This
 * lets the header start above that padding, where the page starts.
 */
private fun Modifier.aboveTabs() = layout { measurable, constraints ->
    val header = measurable.measure(constraints)
    val tabs = TABS.roundToPx()
    layout(header.width, (header.height - tabs).coerceAtLeast(0)) { header.place(0, -tabs) }
}

@Composable
private fun Header(state: DetailState, actions: DetailActions) {
    val c = Pocket.colors
    Column {
        TitleField(state.title, actions::rename)
        Row(Modifier.padding(horizontal = Pocket.margin).padding(top = 2.dp), verticalAlignment = Alignment.CenterVertically) {
            if (state.local) {
                Icon(Icons.Lock, "Stays on this phone", Modifier.size(14.dp), tint = c.quiet)
                Spacer(Modifier.width(5.dp))
            }
            Text(state.meta, style = Type.meta, color = c.quiet)
        }
        About(state, actions)
        if (state.conflicts > 0) {
            Notice(
                "This was changed on your phone and on your Mac at the same time. Both versions are kept.",
                Modifier.padding(horizontal = Pocket.margin).padding(top = 12.dp), "Choose", onAction = actions::resolveConflicts,
            )
        }
        state.work?.let { WorkLine(it, actions) }
    }
}

/** The language spoken and the tags: two quiet words to tap. */
@Composable
private fun About(state: DetailState, actions: DetailActions) {
    val c = Pocket.colors
    val tags = state.tags.filter { it.on }
    @Composable fun word(text: String, icon: ImageVector, color: Color, label: String, onClick: () -> Unit) = Row(
        Modifier.clip(CircleShape).clickable(role = Role.Button, onClickLabel = label, onClick = onClick).heightIn(min = 48.dp).padding(start = 6.dp, end = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(icon, null, Modifier.size(15.dp), tint = color)
        Text(text, Modifier.padding(start = 7.dp), style = Type.meta, color = color)
    }
    FlowRow(Modifier.padding(start = Pocket.margin - 6.dp, end = 8.dp)) {
        word(state.spoken.ifEmpty { "Language" }, Icons.Language, c.quiet, "Change language", actions::chooseLanguage)
        word(tags.joinToString(", ") { it.name }.ifEmpty { "Add tag" }, Icons.Tag, if (tags.isEmpty()) c.quiet else c.action, "Choose tags", actions::tag)
    }
}

@Composable
private fun Tabs(tab: Int, onTab: (Int) -> Unit, onFind: (() -> Unit)? = null) {
    Column(Modifier.height(TABS).background(Pocket.colors.paper)) {
        Row(Modifier.padding(horizontal = 8.dp)) {
            Tab("Notes", tab == 0) { onTab(0) }
            Tab("Transcript", tab == 1) { onTab(1) }
            if (onFind != null) {
                Spacer(Modifier.weight(1f))
                ToolButton(Icons.Search, "Find in this transcript", onFind)
            }
        }
        Hairline()
    }
}

@Composable
private fun TitleField(title: String, onRename: (String) -> Unit) {
    val c = Pocket.colors
    var text by rememberSaveable(title) { mutableStateOf(title) }
    var focused by remember { mutableStateOf(false) }
    val focus = androidx.compose.ui.platform.LocalFocusManager.current
    BasicTextField(
        text, { text = it.replace("\n", "") },
        Modifier.fillMaxWidth().padding(horizontal = Pocket.margin).onFocusChanged {
            if (focused && !it.isFocused && text != title) onRename(text)
            focused = it.isFocused
        }.semantics { contentDescription = "Title"; heading() },
        textStyle = Type.screen.copy(color = c.ink), cursorBrush = SolidColor(c.action),
        keyboardOptions = KeyboardOptions(KeyboardCapitalization.Sentences, imeAction = androidx.compose.ui.text.input.ImeAction.Done),
        keyboardActions = androidx.compose.foundation.text.KeyboardActions(onDone = { focus.clearFocus() }), maxLines = 4,
    )
}

@Composable
private fun WorkLine(work: Work, actions: DetailActions) {
    val c = Pocket.colors
    if (work.failed) {
        Notice(work.text, Modifier.padding(horizontal = Pocket.margin).padding(top = 12.dp), "Try again", onAction = { actions.retryWork(work.id) }, onDismiss = { actions.stopWork(work.id) })
        return
    }
    Column(Modifier.padding(horizontal = Pocket.margin).padding(top = 8.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            val percent = work.progress?.let { " · ${(it * 100).toInt()}%" }.orEmpty()
            Text(work.text + percent, Modifier.weight(1f).padding(vertical = 12.dp), style = Type.label, color = c.action)
            if (work.stoppable) QuietButton("Stop", { actions.stopWork(work.id) }, color = c.quiet)
        }
        ProgressLine(work.progress)
    }
}

@Composable
private fun Menu(state: DetailState, actions: DetailActions, onName: () -> Unit) {
    val c = Pocket.colors
    var open by remember { mutableStateOf(false) }
    @Composable fun entry(text: String, color: androidx.compose.ui.graphics.Color = c.ink, detail: String? = null, action: () -> Unit) = DropdownMenuItem(
        {
            Column(Modifier.padding(vertical = if (detail != null) 8.dp else 0.dp)) {
                Text(text, style = Type.body, color = color)
                if (detail != null) Text(detail, style = Type.meta, color = c.quiet)
            }
        },
        { open = false; action() },
    )
    Box {
        ToolButton(Icons.More, "More", { open = true })
        DropdownMenu(open, { open = false }, containerColor = c.key) {
            entry(if (state.complete) "Transcribe again" else "Transcribe", action = actions::transcribe)
            if (state.paragraphs.isNotEmpty()) entry(if (state.voices.isEmpty()) "Tell speakers apart" else "Tell speakers apart again", action = actions::identifySpeakers)
            if (state.voiceOfSolo != null) entry("Name the speaker", action = onName)
            entry(if (state.local) "Allow Claude for this one" else "Never send to Claude", action = { actions.setLocal(!state.local) })
            entry("Delete", c.danger, action = actions::delete)
        }
    }
}

// ---- Notes ----

@Composable
private fun Notes(state: DetailState, list: LazyListState, actions: DetailActions, header: @Composable () -> Unit, tabs: @Composable () -> Unit) {
    var editing by remember { mutableStateOf<TaskItem?>(null) }
    var writing by rememberSaveable(state.id) { mutableStateOf(false) }
    var adding by rememberSaveable(state.id) { mutableStateOf(false) }
    val suggested = state.summary?.actions.orEmpty()
    val edge = remember(list) { Edge(list, TABS) }
    CompositionLocalProvider(LocalEdge provides edge) { LazyColumn(Modifier.fillMaxSize().imePadding().page(edge), list, PaddingValues(top = TABS, bottom = 32.dp)) {
        item("header") { Box(Modifier.aboveTabs()) { header() } }
        stickyHeader("tabs") { tabs() }
        item("brief") { if (state.summary != null) Brief(state, state.summary, actions) else Invitation(state, actions) }

        item("note") {
            if (writing || state.note.isNotBlank()) {
                Label("Your notes", Modifier.fadesUnder(27.dp))
                NoteField(state.id, state.note, focus = writing && state.note.isBlank(), actions::setNote) { writing = it }
            } else {
                AddLink("Add a personal note") { writing = true }
            }
        }

        if (state.tasks.isNotEmpty() || suggested.isNotEmpty()) {
            item("tasks title") {
                Row(Modifier.fadesUnder(27.dp).fillMaxWidth().heightIn(min = 48.dp).padding(end = 8.dp), verticalAlignment = Alignment.Bottom) {
                    Label("Action items", Modifier.weight(1f).alignByBaseline())
                    if (suggested.size > 1) QuietButton("Add all", { actions.take(suggested) }, Modifier.alignByBaseline())
                }
            }
            itemsIndexed(state.tasks, { _, t -> t.id }) { _, t -> TaskRow(t, actions, { editing = t }, Modifier.animateItem()) }
            itemsIndexed(suggested, { _, e -> "suggested ${e.text}" }) { _, e -> SuggestedRow(e, actions, Modifier.animateItem()) }
            item("add task") { AddTask(actions::add, Modifier.fadesUnder(12.dp).padding(horizontal = Pocket.margin)) }
        } else {
            item("add task") {
                if (adding) AddTask(actions::add, Modifier.fadesUnder(12.dp).padding(horizontal = Pocket.margin), focus = true) else AddLink("Add a task") { adding = true }
            }
        }

        if (state.marks.isNotEmpty()) {
            item("marks title") { Label("Marked moments", Modifier.fadesUnder(27.dp)) }
            itemsIndexed(state.marks, { _, m -> m.id }) { _, m -> MarkRow(m, actions, Modifier.animateItem().fadesUnder(12.dp)) }
        }
    } }
    editing?.let { task ->
        org.pocketlibre.android.ui.common.Sheet({ editing = null }, "Task") {
            org.pocketlibre.android.ui.tasks.EditTask(task.text, { actions.edit(task.id, it); editing = null }, { actions.delete(task.id); editing = null })
        }
    }
}

@Composable
private fun Label(text: String, modifier: Modifier = Modifier) = Text(
    text, modifier.padding(horizontal = Pocket.margin).padding(top = 28.dp, bottom = 4.dp).semantics { heading() }, style = Type.section, color = Pocket.colors.quiet,
)

/** Takes one quiet line until somebody wants it. */
@Composable
private fun AddLink(text: String, onClick: () -> Unit) {
    val c = Pocket.colors
    Row(
        Modifier.fadesUnder(16.dp).padding(top = 4.dp, start = Pocket.margin - 10.dp).clip(CircleShape).clickable(role = Role.Button, onClick = onClick).heightIn(min = 48.dp).padding(start = 10.dp, end = 16.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(Icons.Plus, null, Modifier.size(18.dp), tint = c.quiet)
        Text(text, Modifier.padding(start = 10.dp), style = Type.body, color = c.quiet)
    }
}

/** What stands on top before there is a brief. */
@Composable
private fun Invitation(state: DetailState, actions: DetailActions) {
    val c = Pocket.colors
    if (state.paragraphs.isEmpty()) return
    if (state.local && !state.macReady && state.onMac == null && state.macProblem == null) {
        Row(Modifier.padding(horizontal = Pocket.margin).padding(top = 20.dp, bottom = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            Icon(Icons.Lock, null, Modifier.size(16.dp), tint = c.quiet)
            Text("This recording never goes to Claude.", Modifier.padding(start = 8.dp), style = Type.meta, color = c.quiet)
        }
        return
    }
    Column(
        Modifier.fillMaxWidth().padding(horizontal = Pocket.margin).padding(top = 12.dp, bottom = 4.dp)
            .clip(androidx.compose.foundation.shape.RoundedCornerShape(24.dp)).background(c.tint).padding(start = 20.dp, end = 12.dp, top = 16.dp, bottom = 14.dp),
    ) {
        Text("Get the gist", Modifier.semantics { heading() }, style = Type.heading, color = c.ink)
        if (state.writing) {
            Writing(state, actions, Modifier.padding(top = 4.dp))
        } else if (state.macReady || state.local) {
            Text("A short brief and the things to do, written on your Mac. Nothing goes to the internet.", Modifier.padding(top = 4.dp, bottom = 12.dp, end = 8.dp), style = Type.body, color = c.ink)
            org.pocketlibre.android.ui.common.PrimaryButton("Summarise on your Mac", actions::summarizeOnMac, Modifier.fillMaxWidth().padding(end = 8.dp), enabled = state.macReady)
            if (!state.local) Row(Modifier.padding(top = 4.dp)) {
                QuietButton("Use Claude instead", actions::summarize)
                Spacer(Modifier.weight(1f))
                QuietButton("Ask", actions::ask)
            }
        } else {
            Text("A short brief and the things to do. You see what is sent before anything leaves this phone.", Modifier.padding(top = 4.dp, bottom = 12.dp, end = 8.dp), style = Type.body, color = c.ink)
            Row(verticalAlignment = Alignment.CenterVertically) {
                org.pocketlibre.android.ui.common.PrimaryButton("Summarise with Claude", actions::summarize, Modifier.weight(1f))
                QuietButton("Ask", actions::ask)
            }
        }
    }
    SummaryProblem(state, actions)
}

@Composable
private fun Writing(state: DetailState, actions: DetailActions, modifier: Modifier = Modifier) {
    val (step, steps) = state.summarizing ?: (0 to 0)
    val text = state.onMac ?: if (steps > 1) "Claude is reading, part ${(step + 1).coerceAtMost(steps)} of $steps" else "Claude is reading the transcript"
    Row(modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Text(text, Modifier.weight(1f), style = Type.label, color = Pocket.colors.action)
        QuietButton("Stop", if (state.onMac != null) actions::stopOnMac else actions::stopSummary, color = Pocket.colors.quiet)
    }
}

@Composable
private fun SummaryProblem(state: DetailState, actions: DetailActions) {
    if (state.writing) return
    val place = Modifier.padding(horizontal = Pocket.margin).padding(top = 12.dp)
    if (state.macProblem != null) Notice(state.macProblem, place, "Try again", onAction = actions::summarizeOnMac, onDismiss = actions::dismissMacProblem)
    if (state.summaryProblem != null) Notice(state.summaryProblem, place, "Try again", onAction = actions::summarize, onDismiss = actions::dismissSummaryProblem)
}

/** The brief: what it was about, then what matters, each with the moment it was said. */
@Composable
private fun Brief(state: DetailState, s: SummaryView, actions: DetailActions) {
    val c = Pocket.colors
    var choosing by remember { mutableStateOf(false) }
    if (choosing) org.pocketlibre.android.ui.common.Sheet({ choosing = false }, "Write again") {
        AgainChoice({ choosing = false; actions.summarizeOnMac() }) { choosing = false; actions.summarize() }
    }
    Column(Modifier.padding(top = 20.dp)) {
        var recap by remember { mutableStateOf<TextLayoutResult?>(null) }
        Text(
            s.recap, Modifier.fadesUnder() { recap }.padding(horizontal = Pocket.margin).semantics { contentDescription = "Summary. ${s.recap}" },
            style = Type.brief, color = c.ink, onTextLayout = { recap = it },
        )
        if (s.points.isNotEmpty()) Spacer(Modifier.height(12.dp))
        s.points.forEach { p ->
            var layout by remember { mutableStateOf<TextLayoutResult?>(null) }
            Row(
                Modifier.fadesUnder(bottom = 7.dp) { layout }.fillMaxWidth().then(if (p.timeMs == null) Modifier else Modifier.clickable(onClickLabel = "Listen", role = Role.Button) { actions.seek(p.timeMs, true) })
                    .heightIn(min = 48.dp).padding(horizontal = Pocket.margin, vertical = 7.dp),
            ) {
                Box(Modifier.padding(top = 9.dp, end = 14.dp).size(6.dp).background(if (p.open) c.amber else c.action, CircleShape))
                Text(
                    androidx.compose.ui.text.buildAnnotatedString {
                        if (p.open) {
                            pushStyle(androidx.compose.ui.text.SpanStyle(color = c.amber))
                            append("Still open: ")
                            pop()
                        }
                        append(p.text)
                    },
                    Modifier.weight(1f), style = Type.body, color = c.ink, onTextLayout = { layout = it },
                )
                if (p.timeMs != null) Text(Clock.short(p.timeMs), Modifier.padding(start = 14.dp, top = 3.dp), style = Type.meta, color = c.action)
            }
        }
        SummaryProblem(state, actions)
        if (state.writing) {
            Writing(state, actions, Modifier.padding(start = Pocket.margin, end = 8.dp))
        } else {
            Row(Modifier.fadesUnder(14.dp).fillMaxWidth().padding(start = Pocket.margin, end = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                Text((if (s.onMac) "By your Mac" else "By Claude") + if (s.outdated) ", from an earlier transcript" else "", Modifier.weight(1f), style = Type.meta, color = if (s.outdated) c.amber else c.quiet)
                if (!state.local) QuietButton("Ask", actions::ask)
                when {
                    state.macReady && !state.local -> QuietButton("Write again", { choosing = true }, color = c.quiet)
                    state.macReady -> QuietButton("Write again", actions::summarizeOnMac, color = c.quiet)
                    !state.local -> QuietButton("Write again", actions::summarize, color = c.quiet)
                }
            }
        }
        Hairline(Modifier.padding(horizontal = Pocket.margin))
    }
}

@Composable
internal fun AgainChoice(onMac: () -> Unit, onClaude: () -> Unit) {
    Text("The new one takes the place of this one. Your tasks stay.", Modifier.padding(horizontal = Pocket.margin), style = Type.body, color = Pocket.colors.ink)
    org.pocketlibre.android.ui.common.ButtonColumn(Modifier.padding(top = 20.dp)) {
        org.pocketlibre.android.ui.common.PrimaryButton("On your Mac", onMac, Modifier.fillMaxWidth())
        SecondaryButton("With Claude", onClaude, Modifier.fillMaxWidth())
    }
}

/** Looks like the task it becomes, with a plus where the tick will be. */
@Composable
private fun SuggestedRow(e: SummaryEntry, actions: DetailActions, modifier: Modifier = Modifier) {
    val c = Pocket.colors
    val haptics = LocalHapticFeedback.current
    Column(modifier) {
        Row(Modifier.fillMaxWidth().padding(start = 8.dp, end = Pocket.margin), verticalAlignment = Alignment.Top) {
            Box(
                Modifier.padding(top = 2.dp).fadesUnder(8.dp).size(48.dp).clip(CircleShape).clickable(role = Role.Button) {
                    haptics.performHapticFeedback(HapticFeedbackType.ContextClick)
                    actions.take(listOf(e))
                }.semantics { contentDescription = "Add to tasks: ${e.text}" },
                contentAlignment = Alignment.Center,
            ) { Box(Modifier.size(26.dp).background(c.tint, CircleShape), contentAlignment = Alignment.Center) { Icon(Icons.Plus, null, Modifier.size(18.dp), tint = c.action) } }
            Column(Modifier.weight(1f).heightIn(min = 52.dp).padding(start = 4.dp)) {
                var layout by remember { mutableStateOf<TextLayoutResult?>(null) }
                Text(e.text, Modifier.fadesUnder(bottom = 2.dp) { layout }.padding(top = 14.dp, bottom = 2.dp), style = Type.body, color = c.ink, onTextLayout = { layout = it })
                Text(
                    "Suggested" + (e.timeMs?.let { " · Listen at ${Clock.short(it)}" } ?: ""),
                    Modifier.fadesUnder(1.dp).then(if (e.timeMs == null) Modifier else Modifier.clickable(onClickLabel = "Listen") { actions.seek(e.timeMs, true) }).padding(top = 2.dp, bottom = 14.dp),
                    style = Type.meta, color = c.quiet,
                )
            }
        }
        Hairline(Modifier.padding(start = 60.dp, end = Pocket.margin))
    }
}

@Composable
private fun MarkRow(m: Mark, actions: DetailActions, modifier: Modifier = Modifier) {
    val c = Pocket.colors
    Row(modifier.fillMaxWidth().heightIn(min = 48.dp).padding(start = 8.dp, end = 8.dp), verticalAlignment = Alignment.CenterVertically) {
        Box(
            Modifier.clip(CircleShape).clickable(onClickLabel = "Listen", role = Role.Button) { actions.seek(m.timeMs, true) }
                .heightIn(min = 48.dp).widthIn(min = 68.dp).padding(horizontal = 12.dp),
            contentAlignment = Alignment.CenterStart,
        ) { Text(Clock.short(m.timeMs), style = Type.label, color = c.action) }
        Text(
            m.label.ifEmpty { "Add a word or two" }, Modifier.weight(1f).clickable(onClickLabel = "Edit") { actions.editMark(m) }.padding(vertical = 12.dp),
            style = Type.body, color = if (m.label.isEmpty()) c.quiet else c.ink,
        )
    }
}

@Composable
private fun NoteField(id: String, note: String, focus: Boolean, onChange: (String) -> Unit, onOpen: (Boolean) -> Unit) {
    val c = Pocket.colors
    var text by rememberSaveable(id) { mutableStateOf(note) }
    var focused by remember { mutableStateOf(false) }
    val requester = remember { FocusRequester() }
    // A change from the Mac shows up here, unless someone is typing.
    LaunchedEffect(note) { if (!focused && note != text) text = note }
    LaunchedEffect(Unit) { if (focus) requester.requestFocus() }
    var layout by remember { mutableStateOf<TextLayoutResult?>(null) }
    BasicTextField(
        text, { text = it; onChange(it) },
        Modifier.fadesUnder(bottom = 10.dp) { layout }.fillMaxWidth().padding(horizontal = Pocket.margin).heightIn(min = 48.dp).padding(vertical = 10.dp).focusRequester(requester)
            .onFocusChanged {
                // Stays open while someone types, even with nothing written, and folds up again when left empty.
                if (it.isFocused) onOpen(true) else if (focused && text.isBlank()) onOpen(false)
                focused = it.isFocused
            }.semantics { contentDescription = "Your notes" },
        textStyle = Type.body.copy(color = c.ink), cursorBrush = SolidColor(c.action), keyboardOptions = KeyboardOptions(KeyboardCapitalization.Sentences), onTextLayout = { layout = it },
        decorationBox = { inner ->
            Box {
                if (text.isEmpty()) Text("Write a note", style = Type.body, color = c.quiet)
                inner()
            }
        },
    )
}

// ---- Transcript ----

private val BELOW_TEXT = 6.dp

@Composable
private fun Transcript(state: DetailState, list: LazyListState, position: () -> Long, playing: () -> Boolean, actions: DetailActions, find: Finder, labels: Boolean, header: @Composable () -> Unit, tabs: @Composable () -> Unit) {
    val c = Pocket.colors
    val scope = rememberCoroutineScope()
    val paragraphs by rememberUpdatedState(state.paragraphs)
    val current by remember { derivedStateOf { position().let { t -> paragraphs.indexOfLast { it.startMs <= t + 60 } } } }
    var following by rememberSaveable { mutableStateOf(true) }
    // Reading somewhere else takes the page out of the player's hands.
    LaunchedEffect(list) { list.interactionSource.interactions.collect { if (it is DragInteraction.Start) following = false } }
    val calm = Pocket.still
    suspend fun show(index: Int) {
        // Before the first layout nothing counts as visible, and the page would jump for no reason.
        snapshotFlow { list.layoutInfo.visibleItemsInfo.isNotEmpty() }.first { it }
        val visible = list.layoutInfo.visibleItemsInfo.firstOrNull { it.index == index + HEADERS }
        val height = list.layoutInfo.viewportEndOffset
        if (visible != null && visible.offset >= 0 && visible.offset + visible.size <= height * 0.85f) return
        // To the very top: anything above it would be cut through by the tabs.
        if (calm) list.scrollToItem(index + HEADERS) else list.animateScrollToItem(index + HEADERS)
    }
    LaunchedEffect(current, following) { if (following && playing() && current >= 0) show(current) }

    val layouts = remember { HashMap<Int, TextLayoutResult>() }
    val edge = remember(list) { Edge(list, TABS) }
    val below = with(LocalDensity.current) { BELOW_TEXT.roundToPx() }
    LaunchedEffect(find.current, find.jump) {
        val match = find.current ?: return@LaunchedEffect
        following = false
        list.reveal(match, layouts, below, calm)
    }

    Box(Modifier.imePadding()) {
        CompositionLocalProvider(LocalEdge provides edge) { LazyColumn(Modifier.fillMaxSize().page(edge), list, PaddingValues(top = TABS, bottom = 40.dp)) {
            item("header") { Box(Modifier.aboveTabs()) { header() } }
            stickyHeader("tabs") { tabs() }
            if (state.paragraphs.isEmpty()) item("empty") { NoTranscript(state, actions) }
            itemsIndexed(state.paragraphs, { _, p -> p.key }, { _, _ -> "p" }) { i, p ->
                val now by remember(p) { derivedStateOf { if (current != i || !(playing() || position() > 0)) null else p.lines.lastOrNull { it.startMs <= position() + 60 }?.id } }
                val found = if (find.open) find.matches.filter { it.paragraph == i } else emptyList()
                ParagraphView(p, i, if (found.isEmpty()) now else null, labels, state.local, found, find.current, actions, { layouts[i] = it }) { following = true }
            }
        } }
        AnimatedVisibility(!following && !find.open && playing(), Modifier.align(Alignment.BottomCenter).padding(bottom = 14.dp), enter = fadeIn(), exit = fadeOut()) {
            Row(
                Modifier.clip(CircleShape).background(c.ink).clickable(role = Role.Button) { following = true; scope.launch { if (current >= 0) show(current) } }.heightIn(min = 48.dp).padding(horizontal = 20.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) { Text("Follow playback", style = Type.label, color = c.paper) }
        }
    }
}

@Composable
private fun NoTranscript(state: DetailState, actions: DetailActions) {
    val c = Pocket.colors
    Column(Modifier.padding(horizontal = Pocket.margin, vertical = 20.dp), verticalArrangement = Arrangement.spacedBy(20.dp)) {
        when {
            state.silent -> Text("Nobody speaks in this recording, so there's nothing to read. You can still listen to it.", style = Type.body, color = c.quiet)
            state.work != null && !state.work.failed -> Text("The words appear here as they're written down. You can already listen, take notes, or leave this screen.", style = Type.body, color = c.quiet)
            state.work?.failed == true -> Unit
            else -> {
                Text("There's no transcript yet. It's made on this phone; nothing is sent anywhere.", style = Type.body, color = c.quiet)
                SecondaryButton("Transcribe", actions::transcribe, Modifier.fillMaxWidth())
            }
        }
    }
}

@Composable
private fun ParagraphView(
    p: Paragraph, index: Int, now: String?, labels: Boolean, local: Boolean, found: List<Match>, current: Match?, actions: DetailActions, onLayout: (TextLayoutResult) -> Unit, onJump: () -> Unit,
) {
    val c = Pocket.colors
    val haptics = LocalHapticFeedback.current
    val voice = c.voices[p.voice.mod(c.voices.size)]
    var layout by remember { mutableStateOf<TextLayoutResult?>(null) }
    val starts = remember(p) { p.lines.runningFold(0) { at, l -> at + l.text.length + 1 } }
    val text = buildAnnotatedString {
        p.lines.forEachIndexed { i, l ->
            if (i > 0) append(" ")
            if (l.id == now) withStyle(SpanStyle(color = c.ink, background = c.tint)) { append(l.text) } else append(l.text)
        }
        for (m in found) if (m.end <= length) {
            addStyle(if (m == current) SpanStyle(color = c.onAction, background = c.action) else SpanStyle(background = c.found), m.start, m.end)
        }
    }
    fun lineAt(offset: Int) = p.lines[(starts.indexOfLast { it <= offset }).coerceIn(0, p.lines.lastIndex)]
    Column(Modifier.fadesUnder(8.dp, BELOW_TEXT) { layout }.fillMaxWidth().padding(start = Pocket.margin, end = Pocket.margin, top = if (labels && p.opensTurn && index > 0) 18.dp else 4.dp)) {
        if (labels && p.opensTurn) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                if (p.speakerId != null) {
                    Row(
                        Modifier.clip(CircleShape).clickable(role = Role.Button, onClickLabel = "Rename") { actions.editVoice(p.speakerId) }.heightIn(min = 40.dp).padding(end = 12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Box(Modifier.size(9.dp).background(voice, CircleShape))
                        Text(p.speaker.orEmpty(), Modifier.padding(start = 9.dp), style = Type.label, color = voice)
                    }
                }
                TimeButton(p, actions, onJump)
                if (p.overlap) Text("talking at once", Modifier.padding(start = 4.dp), style = Type.meta, color = c.quiet)
            }
        } else {
            TimeButton(p, actions, onJump)
        }
        Text(
            text,
            Modifier.fillMaxWidth().padding(bottom = BELOW_TEXT)
                .pointerInput(p) {
                    detectTapGestures(
                        onLongPress = { at ->
                            haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                            layout?.let { actions.choose(lineAt(it.getOffsetForPosition(at))) }
                        },
                        onTap = { at -> layout?.let { onJump(); actions.seek(lineAt(it.getOffsetForPosition(at)).startMs, true) } },
                    )
                }
                .semantics {
                    onClick("Listen from here") { actions.seek(p.startMs, true); true }
                    // Six for each of ten lines would be endless to go through, so there each line has one that leads to the rest.
                    customActions = p.lines.singleOrNull()?.let { l -> lineActions(l, local, actions, listen = false).map { (name, run) -> CustomAccessibilityAction(name) { run(); true } } }
                        ?: p.lines.map { l -> CustomAccessibilityAction("Options for: ${l.text.take(40)}") { actions.choose(l); true } }
                },
            style = Type.body, color = c.ink, onTextLayout = { layout = it; onLayout(it) },
        )
    }
}

/** What one can do with a line, for its sheet and for TalkBack. */
internal fun lineActions(line: Line, local: Boolean, actions: DetailActions, listen: Boolean = true): List<Pair<String, () -> Unit>> = listOfNotNull(
    if (listen) "Listen from here" to { actions.seek(line.startMs, true) } else null,
    "Add to Tasks" to { actions.addTask(line) },
    "Bookmark" to { actions.mark(line.startMs) },
    "Copy" to { actions.copy(line) },
    if (!local) "Ask Claude about this" to { actions.ask(line) } else null,
    "Correct this line" to { actions.editLine(line) },
)

@Composable
private fun TimeButton(p: Paragraph, actions: DetailActions, onJump: () -> Unit) = Box(
    Modifier.clip(CircleShape).clickable(role = Role.Button, onClickLabel = "Listen from here") { onJump(); actions.seek(p.startMs, true) }.heightIn(min = if (p.opensTurn) 40.dp else 32.dp).padding(end = 12.dp),
    contentAlignment = Alignment.CenterStart,
) { Text(Clock.short(p.startMs), style = Type.meta, color = Pocket.colors.quiet) }
