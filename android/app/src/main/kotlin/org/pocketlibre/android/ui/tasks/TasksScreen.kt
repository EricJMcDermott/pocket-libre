package org.pocketlibre.android.ui.tasks

import androidx.compose.animation.core.FiniteAnimationSpec
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.VisibilityThreshold
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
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
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.delay
import org.pocketlibre.android.ui.common.Hairline
import org.pocketlibre.android.ui.common.Icons
import org.pocketlibre.android.ui.common.LineField
import org.pocketlibre.android.ui.common.PrimaryButton
import org.pocketlibre.android.ui.common.ScreenTitle
import org.pocketlibre.android.ui.common.SectionLabel
import org.pocketlibre.android.ui.common.Sheet
import org.pocketlibre.android.ui.common.Tick
import org.pocketlibre.android.ui.common.ToolButton
import org.pocketlibre.android.ui.common.fadesUnder
import org.pocketlibre.android.ui.common.TopBar
import org.pocketlibre.android.ui.theme.Pocket
import org.pocketlibre.android.ui.theme.Type

@Immutable
data class TaskItem(val id: String, val text: String, val done: Boolean, val source: String?, val recordingId: String?, val timeMs: Long?)

interface TaskActions {
    fun add(text: String) {}
    fun done(id: String, done: Boolean) {}
    fun edit(id: String, text: String) {}
    fun delete(id: String) {}
    fun open(task: TaskItem) {}
}

@Composable
fun TasksScreen(tasks: List<TaskItem>, actions: TaskActions, modifier: Modifier = Modifier) {
    val c = Pocket.colors
    var editing by remember { mutableStateOf<TaskItem?>(null) }
    // A ticked task shows its tick before it moves away.
    var ticking by remember { mutableStateOf(false) }
    LaunchedEffect(ticking) { if (ticking) { delay(600); ticking = false } }
    val place: FiniteAnimationSpec<IntOffset> = if (ticking && !Pocket.still) tween(260, 180) else spring(stiffness = Spring.StiffnessMediumLow, visibilityThreshold = IntOffset.VisibilityThreshold)
    val rows = object : TaskActions by actions {
        override fun done(id: String, done: Boolean) { ticking = done; actions.done(id, done) }
    }
    LazyColumn(modifier.fillMaxSize().imePadding(), contentPadding = PaddingValues(bottom = 24.dp)) {
        item("bar") { TopBar() }
        item("title") { ScreenTitle("Tasks") }
        item("add") { AddTask(actions::add, Modifier.padding(horizontal = Pocket.margin).padding(top = 8.dp, bottom = 8.dp)) }
        val (done, open) = tasks.partition { it.done }
        if (tasks.isEmpty()) {
            item("empty") {
                Text(
                    "Things to do from your conversations collect here. Add one above, or while you're reading a recording.",
                    Modifier.padding(horizontal = Pocket.margin, vertical = 16.dp), style = Type.body, color = c.quiet,
                )
            }
        }
        items(open, { it.id }) { TaskRow(it, rows, { editing = it }, Modifier.animateItem(placementSpec = place)) }
        if (done.isNotEmpty()) item("done") { SectionLabel("Done") }
        items(done, { it.id }) { TaskRow(it, rows, { editing = it }, Modifier.animateItem(placementSpec = place)) }
    }
    editing?.let { task ->
        Sheet({ editing = null }, "Task") { EditTask(task.text, { actions.edit(task.id, it); editing = null }, { actions.delete(task.id); editing = null }) }
    }
}

@Composable
fun AddTask(onAdd: (String) -> Unit, modifier: Modifier = Modifier, focus: Boolean = false) {
    val requester = remember { FocusRequester() }
    LaunchedEffect(Unit) { if (focus) requester.requestFocus() }
    var text by rememberSaveable { mutableStateOf("") }
    fun add() {
        if (text.isNotBlank()) onAdd(text)
        text = ""
    }
    Row(modifier, verticalAlignment = Alignment.CenterVertically) {
        LineField(
            text, { text = it }, Modifier.weight(1f).focusRequester(requester), "Add a task",
            options = KeyboardOptions(KeyboardCapitalization.Sentences, imeAction = ImeAction.Done), actions = KeyboardActions(onDone = { add() }),
        )
        if (text.isNotBlank()) ToolButton(Icons.Plus, "Add", ::add, tint = Pocket.colors.action)
    }
}

@Composable
fun EditTask(initial: String, onSave: (String) -> Unit, onDelete: () -> Unit) {
    var text by rememberSaveable { mutableStateOf(initial) }
    Column(Modifier.padding(horizontal = Pocket.margin)) {
        LineField(text, { text = it }, label = "Task", singleLine = false, options = KeyboardOptions(KeyboardCapitalization.Sentences))
        Row(Modifier.fillMaxWidth().padding(top = 20.dp), verticalAlignment = Alignment.CenterVertically) {
            PrimaryButton("Save", { onSave(text) }, Modifier.weight(1f), enabled = text.isNotBlank())
            ToolButton(Icons.Trash, "Delete task", onDelete, Modifier.padding(start = 8.dp), tint = Pocket.colors.danger)
        }
    }
}

@Composable
fun TaskRow(task: TaskItem, actions: TaskActions, onEdit: () -> Unit, modifier: Modifier = Modifier) {
    val c = Pocket.colors
    Column(modifier) {
        Row(Modifier.fillMaxWidth().padding(start = 8.dp, end = Pocket.margin), verticalAlignment = Alignment.Top) {
            Tick(task.done, task.text, { actions.done(task.id, it) }, Modifier.padding(top = 2.dp).fadesUnder(8.dp))
            Column(Modifier.weight(1f).heightIn(min = 52.dp).padding(start = 4.dp)) {
                var layout by remember { mutableStateOf<TextLayoutResult?>(null) }
                Text(
                    task.text, Modifier.fadesUnder(bottom = if (task.source == null) 14.dp else 2.dp) { layout }.fillMaxWidth().clickable(onClickLabel = "Edit", onClick = onEdit).padding(top = 14.dp, bottom = if (task.source == null) 14.dp else 2.dp),
                    style = Type.body.copy(textDecoration = if (task.done) TextDecoration.LineThrough else null), color = if (task.done) c.quiet else c.ink, onTextLayout = { layout = it },
                )
                if (task.source != null) {
                    Text(
                        task.source, Modifier.fadesUnder(1.dp).clickable(onClickLabel = "Listen") { actions.open(task) }.padding(top = 2.dp, bottom = 14.dp),
                        style = Type.meta, color = c.action,
                    )
                }
            }
        }
        Hairline(Modifier.padding(start = 60.dp, end = Pocket.margin))
    }
}
