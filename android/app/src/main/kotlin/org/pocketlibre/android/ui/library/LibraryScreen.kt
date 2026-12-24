package org.pocketlibre.android.ui.library

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.spring
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.material3.pulltorefresh.PullToRefreshDefaults
import androidx.compose.material3.pulltorefresh.rememberPullToRefreshState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import org.pocketlibre.android.ui.common.ButtonColumn
import org.pocketlibre.android.ui.common.Hairline
import org.pocketlibre.android.ui.common.Icons
import org.pocketlibre.android.ui.common.Notice
import org.pocketlibre.android.ui.common.PochetteMark
import org.pocketlibre.android.ui.common.PrimaryButton
import org.pocketlibre.android.ui.common.ProgressLine
import org.pocketlibre.android.ui.common.ScreenTitle
import org.pocketlibre.android.ui.common.SecondaryButton
import org.pocketlibre.android.ui.common.ToolButton
import org.pocketlibre.android.ui.common.Tab
import org.pocketlibre.android.ui.common.PlayPause
import org.pocketlibre.android.ui.common.fadingEnds
import org.pocketlibre.android.ui.common.greeting
import org.pocketlibre.android.ui.common.Tag
import org.pocketlibre.android.ui.common.TopBar
import org.pocketlibre.android.ui.theme.Pocket
import org.pocketlibre.android.ui.theme.Type

enum class LineKind { EXCERPT, WORKING, PROBLEM, QUIET }

@Immutable
data class RecordingRow(
    val id: String,
    val title: String,
    val meta: String,
    val line: String,
    val kind: LineKind = LineKind.EXCERPT,
    val progress: Float? = null,
    val playing: Boolean = false,
    val local: Boolean = false,
)

@Immutable
data class Activity(val text: String, val progress: Float?)

@Immutable
data class LibraryState(
    val loaded: Boolean = true,
    val groups: List<Pair<String, List<RecordingRow>>> = emptyList(),
    val paired: Boolean = false,
    /** What the recorder is doing right now. */
    val activity: Activity? = null,
    val problem: String? = null,
    val problemAction: String? = null,
    val selection: Set<String> = emptySet(),
    val attention: Boolean = false,
    /** The one that is on is all that is shown; none means everything. */
    val tags: List<Tag> = emptyList(),
    /** The same for languages; empty unless there are several. */
    val languages: List<Tag> = emptyList(),
)

interface LibraryActions {
    fun open(id: String) {}
    fun play(id: String) {}
    fun select(id: String) {}
    fun clearSelection() {}
    fun show(tag: String?) {}
    fun showLanguage(code: String?) {}
    fun askSelected() {}
    fun deleteSelected() {}
    fun search() {}
    fun recorder() {}
    fun settings() {}
    fun import() {}
    fun sync() {}
    fun cancelSync() {}
    fun fix() {}
    fun dismissProblem() {}
}

@Composable
fun LibraryScreen(state: LibraryState, actions: LibraryActions, modifier: Modifier = Modifier, list: LazyListState = rememberLazyListState()) {
    Column(modifier.fillMaxSize()) {
        if (state.selection.isNotEmpty()) {
            TopBar(actions::clearSelection, "${state.selection.size} selected", Icons.Close) {
                ToolButton(Icons.Ask, "Ask about these", actions::askSelected)
                ToolButton(Icons.Trash, "Delete", actions::deleteSelected)
            }
        } else {
            TopBar {
                ToolButton(Icons.Search, "Search", actions::search)
                RecorderButton(state, actions::recorder)
                Overflow(actions)
            }
        }
        val only = state.tags.firstOrNull { it.on }
        val spoken = state.languages.firstOrNull { it.on }
        val empty = state.loaded && state.groups.isEmpty() && only == null && spoken == null
        if (empty && state.activity == null) {
            Empty(state, actions)
            return@Column
        }
        val busy = state.activity != null && state.paired
        val pull = rememberPullToRefreshState()
        PullToRefreshBox(
            busy, { if (state.paired) actions.sync() else actions.recorder() }, Modifier.fillMaxSize(), pull,
            indicator = {
                // Fetching can take long, so it turns beside the title and leaves with it, instead of over the list.
                PullToRefreshDefaults.Indicator(
                    pull, busy,
                    Modifier.align(Alignment.TopEnd).padding(end = Pocket.margin - 8.dp).graphicsLayer {
                        translationY = -list.firstVisibleItemScrollOffset.toFloat()
                        alpha = if (list.firstVisibleItemIndex == 0) 1f else 0f
                    },
                    containerColor = Pocket.colors.paper, color = Pocket.colors.action, maxDistance = 44.dp,
                )
            },
        ) {
            LazyColumn(Modifier.fillMaxSize(), list, PaddingValues(bottom = 24.dp)) {
                item("title") { ScreenTitle("Library", Modifier.padding(bottom = 4.dp)) }
                if (state.tags.isNotEmpty()) item("tags") { Filter("All", state.tags, actions::show) }
                if (state.languages.isNotEmpty()) item("languages") { Filter("All languages", state.languages, actions::showLanguage) }
                item("now") { Now(state, actions) }
                if ((only != null || spoken != null) && state.groups.isEmpty()) item("none") {
                    Text(
                        when {
                            spoken == null -> "Nothing is tagged “${only?.name}” yet. Open a recording and tap “Add tag” under its title."
                            only == null -> "Nothing in ${spoken.name} yet."
                            else -> "Nothing in ${spoken.name} yet. Only recordings tagged “${only.name}” are shown."
                        },
                        Modifier.padding(horizontal = Pocket.margin, vertical = 24.dp), style = Type.body, color = Pocket.colors.quiet,
                    )
                }
                state.groups.forEach { (day, rows) ->
                    item("day $day") {
                        Text(
                            day, Modifier.padding(horizontal = Pocket.margin).padding(top = 24.dp, bottom = 6.dp).semantics { heading() },
                            style = Type.section, color = Pocket.colors.quiet,
                        )
                    }
                    items(rows, { it.id }, { "row" }) { row ->
                        Column(Modifier.animateItem()) {
                            Entry(row, row.id in state.selection, state.selection.isNotEmpty(), actions)
                            if (row !== rows.last()) Hairline(Modifier.padding(horizontal = Pocket.margin))
                        }
                    }
                }
            }
        }
    }
}

/** Reads like the tabs of a recording: words on a line, the chosen one underlined. */
@Composable
private fun Filter(all: String, tags: List<Tag>, onShow: (String?) -> Unit) = Column {
    val scroll = rememberScrollState()
    Row(Modifier.fadingEnds(scroll).horizontalScroll(scroll).padding(horizontal = 8.dp)) {
        Tab(all, tags.none { it.on }) { onShow(null) }
        tags.forEach { t -> Tab(t.name, t.on) { onShow(t.id) } }
    }
    Hairline()
}

@Composable
private fun RecorderButton(state: LibraryState, onClick: () -> Unit) {
    val c = Pocket.colors
    Box {
        ToolButton(
            Icons.Recorder,
            when {
                !state.paired -> "Connect your Pocket"
                state.attention -> "Your Pocket needs attention"
                state.activity != null -> "Your Pocket, busy"
                else -> "Your Pocket"
            },
            onClick,
        )
        if (state.attention || state.activity != null) {
            Box(Modifier.align(Alignment.TopEnd).offset((-10).dp, 10.dp).size(9.dp).background(c.paper, CircleShape).padding(1.dp).background(if (state.attention) c.amber else c.action, CircleShape))
        }
    }
}

@Composable
private fun Overflow(actions: LibraryActions) {
    var open by remember { mutableStateOf(false) }
    val c = Pocket.colors
    Box {
        ToolButton(Icons.More, "More", { open = true })
        DropdownMenu(open, { open = false }, containerColor = c.key) {
            DropdownMenuItem({ Text("Add from a file", style = Type.body) }, { open = false; actions.import() }, leadingIcon = { Icon(Icons.Import, null, tint = c.quiet) })
            DropdownMenuItem({ Text("Settings", style = Type.body) }, { open = false; actions.settings() }, leadingIcon = { Icon(Icons.Settings, null, tint = c.quiet) })
        }
    }
}

/** One calm place for what is going on, or for the one thing that went wrong. */
@Composable
private fun Now(state: LibraryState, actions: LibraryActions) {
    val c = Pocket.colors
    val still = Pocket.still
    Column(Modifier.padding(horizontal = Pocket.margin)) {
        AnimatedVisibility(state.activity != null, enter = if (still) fadeIn() else fadeIn() + expandVertically(), exit = if (still) fadeOut() else fadeOut() + shrinkVertically()) {
            val shown = remember { mutableStateOf(state.activity) }.apply { if (state.activity != null) value = state.activity }.value
            Column(Modifier.padding(top = 8.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(shown?.text.orEmpty(), Modifier.weight(1f), style = Type.label, color = c.action)
                    ToolButton(Icons.Close, "Stop", actions::cancelSync, Modifier.offset(12.dp), tint = c.quiet)
                }
                ProgressLine(shown?.progress)
            }
        }
        if (state.problem != null) {
            Notice(state.problem, Modifier.padding(top = 12.dp), state.problemAction, onAction = actions::fix, onDismiss = actions::dismissProblem)
        }
    }
}

@Composable
private fun Entry(row: RecordingRow, selected: Boolean, selecting: Boolean, actions: LibraryActions) {
    val c = Pocket.colors
    val haptics = LocalHapticFeedback.current
    Row(
        Modifier
            .fillMaxWidth()
            .background(if (selected) c.tint else c.paper)
            .combinedClickable(
                onClickLabel = if (selecting) "Select" else "Open",
                onLongClickLabel = "Select",
                onLongClick = { haptics.performHapticFeedback(HapticFeedbackType.LongPress); actions.select(row.id) },
            ) { if (selecting) actions.select(row.id) else actions.open(row.id) }
            .semantics { if (selecting) this.selected = selected }
            .padding(start = Pocket.margin, end = 14.dp, top = 14.dp, bottom = 14.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f).padding(end = 12.dp)) {
            Text(row.title, style = Type.title, color = c.ink, maxLines = 2, overflow = TextOverflow.Ellipsis)
            Row(Modifier.padding(top = 2.dp), verticalAlignment = Alignment.CenterVertically) {
                if (row.local) {
                    Icon(Icons.Lock, "Stays on this phone", Modifier.size(13.dp), tint = c.quiet)
                    Spacer(Modifier.width(4.dp))
                }
                Text(row.meta, style = Type.meta, color = c.quiet, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            if (row.line.isNotEmpty()) {
                Text(
                    row.line, Modifier.padding(top = 6.dp),
                    style = Type.label.copy(fontWeight = androidx.compose.ui.text.font.FontWeight.Normal),
                    color = when (row.kind) {
                        LineKind.WORKING -> c.action
                        LineKind.PROBLEM -> c.amber
                        LineKind.EXCERPT, LineKind.QUIET -> c.quiet
                    },
                    maxLines = if (row.kind == LineKind.PROBLEM) 3 else 1, overflow = TextOverflow.Ellipsis,
                )
            }
            if (row.kind == LineKind.WORKING && row.progress != null) ProgressLine(row.progress, Modifier.padding(top = 8.dp))
        }
        if (selecting) {
            Box(Modifier.size(48.dp), contentAlignment = Alignment.Center) {
                Box(
                    Modifier.size(24.dp).clip(CircleShape).background(if (selected) c.action else c.paper).border(1.6.dp, if (selected) c.action else c.quiet, CircleShape),
                    contentAlignment = Alignment.Center,
                ) { if (selected) Icon(Icons.Check, null, Modifier.size(16.dp), tint = c.onAction) }
            }
        } else {
            Box(
                Modifier.size(48.dp).clip(CircleShape).clickable(role = Role.Button) { actions.play(row.id) }
                    .semantics { contentDescription = if (row.playing) "Pause ${row.title}" else "Play ${row.title}" },
                contentAlignment = Alignment.Center,
            ) {
                val on by animateFloatAsState(if (row.playing) 1f else 0f, if (Pocket.still) snap() else spring(0.86f, 400f), label = "row")
                Box(
                    Modifier.size(40.dp).background(lerp(c.key, c.action, on), CircleShape).border(1.dp, lerp(c.keyEdge, c.action, on), CircleShape),
                    contentAlignment = Alignment.Center,
                ) { PlayPause(row.playing, 20.dp, lerp(c.ink, c.onAction, on)) }
            }
        }
    }
}

@Composable
private fun Empty(state: LibraryState, actions: LibraryActions) {
    val c = Pocket.colors
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
        ScreenTitle("Library")
        if (state.problem != null) Notice(state.problem, Modifier.padding(horizontal = Pocket.margin, vertical = 12.dp), state.problemAction, onAction = actions::fix, onDismiss = actions::dismissProblem)
        Column(Modifier.fillMaxWidth().padding(top = 36.dp, bottom = 32.dp), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(8.dp)) {
            PochetteMark(112.dp, Modifier.greeting())
            Spacer(Modifier.height(16.dp))
            Text(if (state.paired) "Nothing recorded yet" else "No recordings yet", style = Type.heading, color = c.ink, textAlign = TextAlign.Center)
            Text(
                if (state.paired) "Press the button on your Pocket to record. When you're done, open this app and the recording comes over by itself."
                else "Connect your Pocket and what you've recorded appears here. You can also add an audio file from this phone.",
                Modifier.padding(horizontal = 36.dp), style = Type.body, color = c.quiet, textAlign = TextAlign.Center,
            )
        }
        ButtonColumn(Modifier.padding(bottom = 24.dp)) {
            if (state.paired) PrimaryButton("Look for new recordings", actions::sync, Modifier.fillMaxWidth())
            else PrimaryButton("Connect Pocket", actions::recorder, Modifier.fillMaxWidth())
            SecondaryButton("Add from a file", actions::import, Modifier.fillMaxWidth())
        }
    }
}
