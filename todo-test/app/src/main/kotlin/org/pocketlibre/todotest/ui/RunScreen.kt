package org.pocketlibre.todotest.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import org.pocketlibre.todotest.core.Book
import org.pocketlibre.todotest.core.Chip
import org.pocketlibre.todotest.core.Models
import org.pocketlibre.todotest.core.Prompt
import org.pocketlibre.todotest.core.Run
import org.pocketlibre.todotest.core.Suggestion
import org.pocketlibre.todotest.core.Transcript
import org.pocketlibre.todotest.core.Truth
import org.pocketlibre.todotest.core.Verdict
import org.pocketlibre.todotest.run.Going
import org.pocketlibre.todotest.run.Runner

data class RunActions(
    val back: () -> Unit = {},
    val right: (String) -> Unit = {},
    val wrong: (String) -> Unit = {},
    val link: (String, String?) -> Unit = { _, _ -> },
    val checked: (Boolean) -> Unit = {},
    val addMissed: () -> Unit = {},
    val again: (Chip) -> Unit = {},
    val repeat: () -> Unit = {},
    val stop: () -> Unit = {},
    val open: (String) -> Unit = {},
    val delete: () -> Unit = {},
)

@Composable
fun RunScreen(run: Run, transcript: Transcript, book: Book, going: Going?, act: RunActions) = Column {
    var linking by rememberSaveable { mutableStateOf<String?>(null) }
    val busy = going?.takeIf { it.run == run.id }
    val repeating = busy?.takeIf { it.wanted.repeatOf != null }
    val here = busy.takeIf { repeating == null }
    val model = Models.of(run.model)
    LazyColumn(Modifier.weight(1f)) {
        item {
            TopBar(act.back) { if (busy == null) ToolButton(Icons.Trash, "Delete this result", act.delete) }
            ScreenTitle(model.name)
            Quiet(transcript.title + if (here == null) " · ran on the ${run.chip}" else "", Modifier.padding(horizontal = Pocket.margin, vertical = 6.dp))
        }
        run.failures.filter { it.chip == Chip.GPU && run.chip == Chip.CPU }.lastOrNull()?.let { failure ->
            item { Notice("${Words.failure(failure)}. ${if (here != null) "This run continues" else "This result comes from"} ${if (here != null) "on the CPU." else "the CPU."}", Modifier.padding(top = 12.dp)) }
        }
        if (here != null) item {
            Column(Modifier.padding(horizontal = Pocket.margin, vertical = 20.dp)) {
                Text(Words.going(here), style = Type.title, color = Pocket.colors.ink)
                if (here.loading && here.chip == Chip.GPU) Quiet("The first time on the GPU can take a minute.", Modifier.padding(top = 4.dp))
                ProgressLine(if (here.loading) 0f else here.part.toFloat() / here.parts, Modifier.padding(top = 14.dp))
            }
        } else if (!run.complete) item {
            Notice("${Words.state(run)}. This result does not count.", Modifier.padding(top = 12.dp))
        }
        if (run.complete || run.suggestions.isNotEmpty()) item {
            SectionLabel(if (run.suggestions.isEmpty()) "Suggestions" else Words.count(run.suggestions.size, "suggestion"))
            if (run.suggestions.isEmpty() && here == null) Text("${model.name} found no to-dos here.", Modifier.padding(horizontal = Pocket.margin), style = Type.body, color = Pocket.colors.ink)
        }
        items(run.suggestions, key = { it.id }) { item ->
            SuggestionCard(item, transcript, enabled = here == null, { act.right(item.id) }, { act.wrong(item.id) }, { linking = item.id })
        }
        val done = run.done.orEmpty()
        if (run.complete && done.isNotEmpty()) {
            item {
                SectionLabel("${model.name} says done · ${done.size}")
                Quiet("The model thinks nothing is left to do here, so it didn't suggest them. Is one still to do? Marking these is optional.", Modifier.padding(horizontal = Pocket.margin).padding(bottom = 8.dp))
            }
            items(done, key = { it.id }) { item ->
                SuggestionCard(item, transcript, enabled = true, { act.right(item.id) }, { act.wrong(item.id) }, { linking = item.id }, saidDone = true)
            }
        }
        if (run.complete) {
            val found = run.named.mapNotNullTo(HashSet()) { it.truth }
            val missed = transcript.truths.filter { it.id !in found }
            if (missed.isNotEmpty()) item {
                SectionLabel("Missed by ${model.name}")
                missed.sortedBy { it.line }.forEach { Text(it.task, Modifier.padding(horizontal = Pocket.margin, vertical = 6.dp), style = Type.body, color = Pocket.colors.ink) }
            }
            item {
                QuietButton("Add a missed to-do", act.addMissed, Modifier.padding(horizontal = Pocket.margin).padding(top = 12.dp))
                ToggleRow("Nothing is missing", transcript.checked, act.checked, "Switch on once you have read the transcript. It applies to all models.")
            }
            item { Numbers(run) }
            item { RepeatCheck(run, repeating, free = going == null, act.repeat) }
        }
        if (busy == null) item {
            SectionLabel("Run again")
            FlowRow(Modifier.padding(horizontal = Pocket.margin), horizontalArrangement = Arrangement.spacedBy(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Chip.entries.forEach { chip -> SecondaryButton(if (chip == Chip.GPU) "GPU first" else "CPU only", { act.again(chip) }) }
            }
        }
        item { Spacer(Modifier.height(28.dp)) }
    }
    val next = Models.all.mapNotNull { other -> book.runs.filter { it.transcript == transcript.id && it.model == other.id && it.complete }.maxByOrNull { it.started } }.firstOrNull { it.id != run.id && !it.judged }
    if (busy != null) Dock { SecondaryButton("Stop", act.stop, Modifier.fillMaxWidth()) }
    else if (run.judged && next != null) Dock { PrimaryButton("Mark ${Models.of(next.model).name}", { act.open(next.id) }, Modifier.fillMaxWidth()) }

    linking?.let { id ->
        val item = run.named.first { it.id == id }
        Sheet({ linking = null }, "Which to-do is this?") { LinkChoices(item, transcript.truths) { act.link(id, it); linking = null } }
    }
}

@Composable
private fun SuggestionCard(item: Suggestion, transcript: Transcript, enabled: Boolean, onRight: () -> Unit, onWrong: () -> Unit, onLink: () -> Unit, saidDone: Boolean = false) {
    val c = Pocket.colors
    var wide by rememberSaveable { mutableStateOf(false) }
    val at = transcript.lines.indexOfFirst { it.number == item.line }
    Column(Modifier.padding(horizontal = Pocket.margin, vertical = 8.dp).fillMaxWidth().clip(RoundedCornerShape(20.dp)).background(c.deck).padding(16.dp)) {
        Text(item.task, style = Type.title, color = c.ink)
        Column(Modifier.fillMaxWidth().clickable(onClickLabel = if (wide) "Show less" else "Show the lines around it") { wide = !wide }.heightIn(min = 48.dp).padding(vertical = 10.dp)) {
            val shown = if (wide) (at - 3)..(at + 3) else at..at
            shown.mapNotNull(transcript.lines::getOrNull).forEach { line ->
                val own = line.number == item.line
                Text(
                    listOfNotNull(line.seconds?.let(Words::clock), line.speaker).joinToString(" ").let { if (it.isEmpty()) "" else "$it  " } + line.text,
                    Modifier.padding(vertical = 2.dp), style = Type.label.copy(fontWeight = FontWeight.Normal), color = if (own && wide) c.ink else c.quiet,
                )
            }
        }
        if (enabled) Row(Modifier.selectableGroup(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            Mark(if (saidDone) "Still to do" else "Right", if (saidDone) Icons.Add else Icons.Check, item.verdict == Verdict.RIGHT, c.action, c.onAction, onRight, Modifier.weight(1f))
            Mark(if (saidDone) "Nothing to do" else "Wrong", if (saidDone) Icons.Check else Icons.Close, item.verdict == Verdict.WRONG, if (saidDone) c.action else c.danger, if (saidDone) c.onAction else c.paper, onWrong, Modifier.weight(1f))
        }
        val truth = transcript.truths.find { it.id == item.truth }
        // Only where a mix-up is likely: it was matched to other words, or another to-do was said close by.
        val close = transcript.truths.any { it.id != item.truth && kotlin.math.abs(it.line - item.line) <= 3 }
        if (enabled && truth != null && (truth.task != item.task || close)) QuietButton(if (truth.task == item.task) "Same as another to-do?" else "Counts as: ${truth.task}", onLink, Modifier.padding(top = 4.dp))
    }
}

@Composable
private fun Mark(text: String, icon: ImageVector, on: Boolean, color: Color, onColor: Color, onClick: () -> Unit, modifier: Modifier) {
    val c = Pocket.colors
    val shape = RoundedCornerShape(14.dp)
    Row(
        modifier.clip(shape).background(if (on) color else c.paper).border(BorderStroke(1.dp, if (on) color else c.keyEdge), shape)
            .selectable(on, role = Role.RadioButton, onClick = onClick).heightIn(min = 48.dp).padding(horizontal = 12.dp),
        horizontalArrangement = Arrangement.Center, verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(icon, null, Modifier.size(20.dp), tint = if (on) onColor else c.quiet)
        Text(text, Modifier.padding(start = 8.dp, top = 10.dp, bottom = 10.dp), style = Type.label, color = if (on) onColor else c.ink)
    }
}

@Composable
fun LinkChoices(item: Suggestion, truths: List<Truth>, onChoose: (String?) -> Unit) {
    val c = Pocket.colors
    truths.sortedBy { it.line }.forEach { truth ->
        Row(
            Modifier.fillMaxWidth().selectable(truth.id == item.truth, role = Role.RadioButton) { onChoose(truth.id) }.heightIn(min = 56.dp).padding(horizontal = Pocket.margin, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(truth.task, Modifier.weight(1f), style = Type.body, color = c.ink)
            Box(Modifier.size(24.dp)) { if (truth.id == item.truth) Icon(Icons.Check, null, tint = c.action) }
        }
    }
    if (truths.find { it.id == item.truth }?.task != item.task) QuietButton("None of these, it is a to-do of its own", { onChoose(null) }, Modifier.padding(horizontal = Pocket.margin))
}

@Composable
private fun RepeatCheck(run: Run, repeating: Going?, free: Boolean, onRepeat: () -> Unit) = Column {
    val c = Pocket.colors
    SectionLabel("Same answer twice?")
    val text = when {
        repeating != null -> Words.going(repeating)
        run.repeat != null -> Words.repeat(run.repeat!!)
        else -> "Runs ${if (run.totalParts <= Runner.REPEATED) "this" else "the first ${Runner.REPEATED} parts"} once more on the ${run.chip} and compares. Your marks stay as they are."
    }
    Text(text, Modifier.padding(horizontal = Pocket.margin), style = Type.body, color = c.ink)
    if (repeating != null) ProgressLine(if (repeating.loading) 0f else repeating.part.toFloat() / repeating.parts, Modifier.padding(horizontal = Pocket.margin).padding(top = 14.dp))
    else if (!free) Quiet("You can repeat this once the current run has finished.", Modifier.padding(horizontal = Pocket.margin).padding(top = 8.dp))
    // An answer to another prompt can't be the same.
    else if (run.prompt == Prompt.VERSION) SecondaryButton(if (run.repeat == null) "Repeat and compare" else "Repeat again", onRepeat, Modifier.padding(horizontal = Pocket.margin).padding(top = 12.dp))
}

@Composable
private fun Numbers(run: Run) {
    SectionLabel("Measured on this phone")
    val times = run.parts.map { it.milliseconds }
    listOfNotNull(
        run.loadMilliseconds?.let { "Loading" to Words.seconds(it) },
        "Time per part" to if (times.size == 1) Words.seconds(times[0]) else "${Words.seconds(times.sorted()[times.size / 2])}, slowest ${Words.seconds(times.max())}",
        if (run.totalParts > 1) "Parts" to "${run.totalParts}" else null,
        "Most memory" to Words.memory(run.vitals.peakMb),
        run.vitals.lowestFreeMb?.let { "Least memory left" to Words.memory(it) },
        "Heat" to Words.heat(run.vitals.hottest),
    ).forEach { (name, value) ->
        Row(Modifier.fillMaxWidth().padding(horizontal = Pocket.margin, vertical = 6.dp)) {
            Text(name, Modifier.weight(1f), style = Type.body, color = Pocket.colors.quiet)
            Text(value, Modifier.weight(1f), style = Type.body, color = Pocket.colors.ink)
        }
    }
}
