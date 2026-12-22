package org.pocketlibre.android.ui.recorder

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import org.pocketlibre.android.data.Recording
import org.pocketlibre.android.data.SourceMap
import org.pocketlibre.android.recorder.RecorderState
import org.pocketlibre.android.ui.common.ButtonColumn
import org.pocketlibre.android.ui.common.DangerButton
import org.pocketlibre.android.ui.common.Hairline
import org.pocketlibre.android.ui.common.Notice
import org.pocketlibre.android.ui.common.ProgressLine
import org.pocketlibre.android.ui.common.QuietButton
import org.pocketlibre.android.ui.common.ScreenTitle
import org.pocketlibre.android.ui.common.SecondaryButton
import org.pocketlibre.android.ui.common.SectionLabel
import org.pocketlibre.android.ui.common.Sheet
import org.pocketlibre.android.ui.common.Tick
import org.pocketlibre.android.ui.common.TopBar
import org.pocketlibre.android.ui.common.Words
import org.pocketlibre.android.ui.library.fraction
import org.pocketlibre.android.ui.library.words
import org.pocketlibre.android.ui.theme.Pocket
import org.pocketlibre.android.ui.theme.Type
import org.pocketlibre.core.protocol.RemoteRecording

/** A recording on the Pocket that may be deleted there. [here] is false when it was deleted on this phone. */
@Immutable
data class OnPocket(val remote: RemoteRecording, val title: String, val meta: String, val here: Boolean) {
    val key get() = "${remote.date}/${remote.name}/${remote.durationS}"
}

@Immutable
data class OnPocketView(
    /** Null until it was looked at. */
    val items: List<OnPocket>? = null,
    /** Not on this phone yet, so not up for deleting. */
    val waiting: Int = 0,
    val busy: Boolean = false,
    val status: String = "",
    val progress: Float? = null,
    val problem: Words.Problem? = null,
)

interface OnPocketActions {
    fun back() {}
    fun look() {}
    fun cancel() {}
    fun fix() {}
    fun delete(items: List<OnPocket>) {}
}

fun onPocketView(state: RecorderState, sources: List<SourceMap>, recordings: List<Recording>): OnPocketView {
    val known = sources.associateBy { Triple(it.date, it.name, it.durationS) }
    val titles = recordings.associateBy { it.id }
    val listed = state.onPocket?.distinct()?.sortedByDescending { it.sortKey }
    val items = listed?.mapNotNull { r ->
        val source = known[Triple(r.date, r.name, r.durationS)] ?: return@mapNotNull null
        val recording = source.recordingId?.let(titles::get)
        val day = r.startedAtMillis?.let(Words::full) ?: r.name
        val length = Words.length(r.durationS * 1000L)
        OnPocket(r, recording?.title ?: day, if (recording != null) "$day · $length" else length, recording != null)
    }
    return OnPocketView(
        items, (listed?.size ?: 0) - (items?.size ?: 0), state.busy, state.words(), state.fraction(), state.trouble?.let(Words::trouble),
    )
}

@Composable
fun OnPocketScreen(state: OnPocketView, actions: OnPocketActions, preselected: Set<String> = emptySet()) {
    val c = Pocket.colors
    var chosen by rememberSaveable { mutableStateOf(preselected.toList()) }
    var asking by remember { mutableStateOf(false) }
    val items = state.items.orEmpty()
    val (here, gone) = items.partition { it.here }
    val picked = items.filter { it.key in chosen }

    fun LazyListScope.rows(list: List<OnPocket>) = items(list, { it.key }) { r ->
        Column(Modifier.animateItem()) {
            Row(Modifier.fillMaxWidth().padding(start = 8.dp, end = Pocket.margin), verticalAlignment = Alignment.CenterVertically) {
                Tick(r.key in chosen, r.title, { on -> if (!state.busy) chosen = if (on) chosen + r.key else chosen - r.key })
                Column(Modifier.weight(1f).padding(start = 4.dp, top = 10.dp, bottom = 10.dp)) {
                    Text(r.title, style = Type.body, color = c.ink, maxLines = 2, overflow = TextOverflow.Ellipsis)
                    Text(r.meta, style = Type.meta, color = c.quiet)
                }
            }
            Hairline(Modifier.padding(start = 60.dp, end = Pocket.margin))
        }
    }

    Column(Modifier.fillMaxSize().navigationBarsPadding()) {
        TopBar(actions::back)
        LazyColumn(Modifier.weight(1f), contentPadding = PaddingValues(bottom = 24.dp)) {
            item("title") {
                ScreenTitle("Free up space")
                Text("Delete recordings from your Pocket that you don't need there any more. What is on this phone stays on this phone.", Modifier.padding(horizontal = Pocket.margin).padding(top = 8.dp), style = Type.body, color = c.quiet)
            }
            if (state.busy) item("busy") {
                Column(Modifier.padding(horizontal = Pocket.margin).padding(top = 16.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(state.status, Modifier.weight(1f), style = Type.label, color = c.action)
                        QuietButton("Stop", actions::cancel, color = c.quiet)
                    }
                    ProgressLine(state.progress)
                }
            }
            if (state.problem != null && !state.busy) item("problem") {
                Notice("${state.problem.title}. ${state.problem.text}", Modifier.padding(horizontal = Pocket.margin).padding(top = 20.dp), state.problem.action, onAction = actions::fix)
            }
            if (state.items == null && !state.busy && state.problem == null) item("look") {
                ButtonColumn(Modifier.padding(top = 24.dp)) { SecondaryButton("See what's on your Pocket", actions::look, Modifier.fillMaxWidth()) }
            }
            if (state.items != null && items.isEmpty() && !state.busy) item("empty") {
                Text(if (state.waiting == 0) "Your Pocket is empty." else "Nothing to delete yet.", Modifier.padding(horizontal = Pocket.margin).padding(top = 24.dp), style = Type.body, color = c.ink)
            }
            if (here.isNotEmpty()) {
                item("here") {
                    Row(Modifier.fillMaxWidth().padding(end = 8.dp), verticalAlignment = Alignment.Bottom) {
                        SectionLabel("Also on this phone", Modifier.weight(1f).alignByBaseline())
                        val all = here.all { it.key in chosen }
                        if (here.size > 1 && !state.busy) QuietButton(if (all) "Choose none" else "Choose all ${here.size}", { chosen = if (all) chosen - here.map { it.key }.toSet() else (chosen + here.map { it.key }).distinct() }, Modifier.alignByBaseline())
                    }
                }
                rows(here)
            }
            if (gone.isNotEmpty()) {
                item("gone") { SectionLabel("You deleted these on this phone") }
                rows(gone)
            }
            if (state.waiting > 0) item("waiting") {
                Text(
                    "${Words.count(state.waiting, "more recording")} on your Pocket ${if (state.waiting == 1) "isn't" else "aren't"} on this phone yet, and can only be deleted there after fetching.",
                    Modifier.padding(horizontal = Pocket.margin).padding(top = 20.dp), style = Type.meta, color = c.quiet,
                )
            }
        }
        if (picked.isNotEmpty() && !state.busy) {
            Hairline()
            ButtonColumn(Modifier.padding(vertical = 14.dp)) { DangerButton("Delete ${picked.size} from your Pocket", { asking = true }, Modifier.fillMaxWidth()) }
        }
    }
    if (asking) Sheet({ asking = false }, "Delete ${Words.count(picked.size, "recording")} from your Pocket?") {
        ConfirmOnPocket(picked, { asking = false; chosen = emptyList(); actions.delete(picked) }) { asking = false }
    }
}

@Composable
fun ConfirmOnPocket(picked: List<OnPocket>, onDelete: () -> Unit, onCancel: () -> Unit) {
    val c = Pocket.colors
    val lost = picked.count { !it.here }
    Column {
        if (lost < picked.size) {
            Text("Before each one is deleted, its copy on this phone is checked. If anything is wrong with it, it stays on your Pocket.", Modifier.padding(horizontal = Pocket.margin), style = Type.body, color = c.ink)
        }
        if (lost > 0) {
            Notice(
                if (lost == 1 && picked.size == 1) "You deleted this one on your phone. Afterwards there is no copy left." else "${if (lost == 1) "One of these was" else "$lost of these were"} deleted on your phone. No other copy will be left.",
                Modifier.padding(horizontal = Pocket.margin).padding(top = 12.dp),
            )
        }
        ButtonColumn(Modifier.padding(top = 20.dp)) {
            DangerButton("Delete from Pocket", onDelete, Modifier.fillMaxWidth())
            SecondaryButton("Keep", onCancel, Modifier.fillMaxWidth())
        }
    }
}
