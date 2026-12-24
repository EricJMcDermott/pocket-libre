package org.pocketlibre.todotest.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import org.pocketlibre.todotest.core.Book
import org.pocketlibre.todotest.core.Language
import org.pocketlibre.todotest.core.Line
import org.pocketlibre.todotest.core.ModelSpec
import org.pocketlibre.todotest.core.Models
import org.pocketlibre.todotest.core.Transcript
import org.pocketlibre.todotest.run.Going
import org.pocketlibre.todotest.run.Wanted

data class TranscriptActions(
    val back: () -> Unit = {},
    val language: (Language) -> Unit = {},
    val run: (List<ModelSpec>) -> Unit = {},
    val stop: () -> Unit = {},
    val open: (String) -> Unit = {},
    val models: () -> Unit = {},
    val tryGpu: (ModelSpec) -> Unit = {},
    val add: (String, Int) -> Unit = { _, _ -> },
    val remove: (String) -> Unit = {},
    val checked: (Boolean) -> Unit = {},
    val delete: () -> Unit = {},
)

@Composable
fun TranscriptScreen(transcript: Transcript, book: Book, ready: Set<String>, going: Going?, waiting: List<Wanted>, toLines: Boolean, act: TranscriptActions) = Column {
    var adding by rememberSaveable { mutableStateOf<Int?>(null) }
    var deleting by rememberSaveable { mutableStateOf(false) }
    val c = Pocket.colors
    val runs = book.runs.filter { it.transcript == transcript.id }
    val here = going?.takeIf { it.wanted.transcript == transcript.id }
    val list = rememberLazyListState()
    val marked = transcript.truths.mapTo(HashSet()) { it.line }
    // Header, models, to-dos and the heading above the first line.
    LaunchedEffect(toLines) { if (toLines) list.scrollToItem(FIRST_LINE - 1) }

    LazyColumn(Modifier.weight(1f), list) {
        item {
            TopBar(act.back) { if (!transcript.practice) ToolButton(Icons.Trash, "Delete transcript", { deleting = true }) }
            ScreenTitle(transcript.title)
            val length = transcript.lines.lastOrNull { it.seconds != null }?.seconds
            Quiet(
                listOfNotNull(transcript.language.label, Words.count(transcript.lines.size, "line"), length?.let(Words::clock), if (transcript.practice) "practice" else null).joinToString(" · "),
                Modifier.padding(horizontal = Pocket.margin, vertical = 6.dp),
            )
            if (runs.isEmpty() && !transcript.practice) Choices(Language.entries.map { it to it.label }, transcript.language, act.language, Modifier.padding(horizontal = Pocket.margin).padding(top = 8.dp))
        }
        item {
            SectionLabel("Models")
            Models.all.forEach { model ->
                val run = runs.filter { it.model == model.id && it.finished != null }.maxByOrNull { it.started }
                val busy = here?.takeIf { it.wanted.model == model.id }
                val detail = when {
                    busy != null -> Words.going(busy)
                    waiting.any { it.transcript == transcript.id && it.model == model.id } -> "Waiting"
                    run != null -> Words.state(run) + if (run.complete) " · ${run.chip}" else ""
                    model.id in ready -> "Not run yet"
                    else -> "Not downloaded"
                }
                LinkRow(model.name, detail, { if (busy != null) act.open(busy.run) else if (run != null) act.open(run.id) else if (model.id !in ready) act.models() else act.run(listOf(model)) })
                if (model.id in ready && model.id in book.gpuFailed && busy == null) Column(Modifier.padding(horizontal = Pocket.margin)) {
                    Quiet("The GPU failed with this model, so it starts on the CPU.")
                    QuietButton("Try the GPU again next time", { act.tryGpu(model) })
                }
            }
        }
        item {
            SectionLabel("Real to-dos in this transcript")
            if (transcript.truths.isEmpty()) Quiet(
                "None yet. Suggestions you mark as right appear here. Tap a line below to add one yourself.",
                Modifier.padding(horizontal = Pocket.margin, vertical = 4.dp),
            )
            transcript.truths.sortedBy { it.line }.forEach { truth ->
                Row(Modifier.fillMaxWidth().heightIn(min = 48.dp).padding(start = Pocket.margin, end = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                    Icon(Icons.Tasks, null, tint = c.action)
                    Text(truth.task, Modifier.weight(1f).padding(horizontal = 12.dp, vertical = 8.dp), style = Type.body, color = c.ink)
                    if (truth.byHand) ToolButton(Icons.Close, "Remove ${truth.task}", { act.remove(truth.id) }, c.quiet)
                }
            }
            ToggleRow("Nothing is missing", transcript.checked, act.checked, "Switch on once you have read the transcript. “Share found” counts only then.")
        }
        item { SectionLabel("Transcript · tap a line to add a missed to-do", Modifier.padding(bottom = 4.dp)) }
        items(transcript.lines, key = { it.number }) { line -> TranscriptLine(line, line.number in marked) { adding = line.number } }
        item { Spacer(Modifier.height(24.dp)) }
    }
    Dock {
        val able = Models.all.filter { it.id in ready }
        val fresh = able.filter { model -> runs.none { it.model == model.id && it.complete } }
        when {
            here != null || waiting.any { it.transcript == transcript.id } -> SecondaryButton("Stop", act.stop, Modifier.fillMaxWidth())
            able.isEmpty() -> PrimaryButton("Get a model", act.models, Modifier.fillMaxWidth())
            fresh.isEmpty() -> SecondaryButton("Run again with ${Words.count(able.size, "model")}", { act.run(able) }, Modifier.fillMaxWidth())
            else -> PrimaryButton(if (fresh.size == 1) "Find to-dos with ${fresh[0].name}" else "Find to-dos with ${fresh.size} models", { act.run(fresh) }, Modifier.fillMaxWidth())
        }
    }

    adding?.let { number ->
        val line = transcript.lines.first { it.number == number }
        Sheet({ adding = null }, "Add a missed to-do") { AddTodo(line) { task -> act.add(task, number); adding = null } }
    }
    if (deleting) Sheet({ deleting = false }, "Delete this transcript?") {
        Confirm("Its marks and results go too. The recording in Pochette stays as it is.", "Delete") { deleting = false; act.delete() }
    }
}

private const val FIRST_LINE = 4

@Composable
fun AddTodo(line: Line, onAdd: (String) -> Unit) = Column(Modifier.padding(horizontal = Pocket.margin)) {
    var task by rememberSaveable { mutableStateOf("") }
    Quiet("“${line.text}”", Modifier.padding(bottom = 8.dp))
    Field(task, { task = it }, "What is to be done?", style = Type.title.copy(fontWeight = Type.body.fontWeight))
    PrimaryButton("Add", { onAdd(task) }, Modifier.fillMaxWidth().padding(top = 20.dp), enabled = task.isNotBlank())
}

@Composable
fun Confirm(text: String, action: String, onConfirm: () -> Unit) = Column(Modifier.padding(horizontal = Pocket.margin)) {
    Text(text, style = Type.body, color = Pocket.colors.ink)
    PrimaryButton(action, onConfirm, Modifier.fillMaxWidth().padding(top = 20.dp))
}

@Composable
fun TranscriptLine(line: Line, marked: Boolean, onClick: (() -> Unit)? = null) {
    val c = Pocket.colors
    Row(
        Modifier.fillMaxWidth().then(if (marked) Modifier.background(c.tint) else Modifier)
            .then(if (onClick != null) Modifier.clickable(onClickLabel = "Add a to-do", role = Role.Button, onClick = onClick) else Modifier)
            .heightIn(min = if (onClick != null) 48.dp else 0.dp).padding(horizontal = Pocket.margin, vertical = 8.dp),
    ) {
        Box(Modifier.widthIn(min = 44.dp).padding(end = 10.dp, top = 3.dp)) { Quiet(line.seconds?.let(Words::clock) ?: "${line.number}") }
        Column(Modifier.weight(1f)) {
            line.speaker?.let { Quiet(it) }
            Text(line.text, style = Type.body, color = c.ink)
        }
    }
}
