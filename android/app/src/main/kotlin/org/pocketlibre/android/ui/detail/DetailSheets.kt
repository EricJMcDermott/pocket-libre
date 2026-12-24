package org.pocketlibre.android.ui.detail

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.unit.dp
import org.pocketlibre.android.data.ConflictRow
import org.pocketlibre.android.data.ExportKind
import org.pocketlibre.android.ui.common.ButtonColumn
import org.pocketlibre.android.ui.common.DangerButton
import org.pocketlibre.android.ui.common.ChoiceRow
import org.pocketlibre.android.ui.common.Hairline
import org.pocketlibre.android.ui.common.Icons
import org.pocketlibre.android.ui.common.LineField
import org.pocketlibre.android.ui.common.LinkRow
import org.pocketlibre.android.ui.common.PrimaryButton
import org.pocketlibre.android.ui.common.QuietButton
import org.pocketlibre.android.ui.common.SecondaryButton
import org.pocketlibre.android.ui.common.SectionLabel
import org.pocketlibre.android.ui.common.ToggleRow
import org.pocketlibre.android.ui.common.ToolButton
import org.pocketlibre.android.ui.theme.Pocket
import org.pocketlibre.android.ui.theme.Type
import org.pocketlibre.core.text.Clock

@Composable
fun VoiceSheet(voice: Voice, others: List<Voice>, onSave: (String) -> Unit, onMerge: (Voice) -> Unit) {
    var name by rememberSaveable { mutableStateOf(if (voice.named) voice.name else "") }
    val c = Pocket.colors
    Column {
        Column(Modifier.padding(horizontal = Pocket.margin)) {
            Text("The name is used everywhere in this recording, and nowhere else.", style = Type.meta, color = c.quiet)
            LineField(
                name, { name = it }, Modifier.padding(top = 4.dp), voice.name, "Name", Type.title,
                options = KeyboardOptions(KeyboardCapitalization.Words, imeAction = ImeAction.Done), actions = KeyboardActions(onDone = { onSave(name) }),
            )
            PrimaryButton("Save", { onSave(name) }, Modifier.padding(top = 20.dp).fillMaxWidth())
        }
        if (others.isNotEmpty()) {
            SectionLabel("Or is this the same person as…")
            others.forEach { o -> LinkRow(o.name, { onMerge(o) }, chevron = false) }
        }
    }
}

@Composable
fun LineSheet(line: Line, voices: List<Voice>, onListen: () -> Unit, onSave: (text: String, voice: String?, newVoice: Boolean) -> Unit) {
    var text by rememberSaveable { mutableStateOf(line.text) }
    var voice by rememberSaveable { mutableStateOf(line.speakerId) }
    var fresh by rememberSaveable { mutableStateOf(false) }
    val c = Pocket.colors
    Column {
        Column(Modifier.padding(horizontal = Pocket.margin)) {
            QuietButton("Listen at ${Clock.short(line.startMs)}", onListen, Modifier.offset(x = (-12).dp))
            LineField(text, { text = it }, label = "What was said", singleLine = false, options = KeyboardOptions(KeyboardCapitalization.Sentences))
        }
        SectionLabel("Who said this?")
        voices.forEach { v -> ChoiceRow(v.name, !fresh && voice == v.id, { voice = v.id; fresh = false }) }
        ChoiceRow("Someone else", fresh, { fresh = true })
        PrimaryButton("Save", { onSave(text, voice, fresh) }, Modifier.padding(horizontal = Pocket.margin).padding(top = 12.dp).fillMaxWidth(), enabled = text.isNotBlank())
        Text("Corrections are kept, even if you transcribe this again.", Modifier.padding(horizontal = Pocket.margin, vertical = 10.dp), style = Type.meta, color = c.quiet)
    }
}

/** A line someone held, and what to do with it. */
@Composable
fun LineChoices(line: Line, choices: List<Pair<String, () -> Unit>>) {
    val c = Pocket.colors
    Column {
        Text(line.text, Modifier.padding(horizontal = Pocket.margin).padding(bottom = 10.dp), style = Type.body, color = c.quiet, maxLines = 3, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis)
        choices.forEach { (name, run) ->
            Hairline(Modifier.padding(horizontal = Pocket.margin))
            LinkRow(name, run, chevron = false)
        }
    }
}

@Composable
fun MarkSheet(mark: Mark, onSave: (String) -> Unit, onDelete: () -> Unit) {
    var label by rememberSaveable { mutableStateOf(mark.label) }
    Column(Modifier.padding(horizontal = Pocket.margin)) {
        LineField(
            label, { label = it }, placeholder = "What happens here?", options = KeyboardOptions(KeyboardCapitalization.Sentences, imeAction = ImeAction.Done),
            actions = KeyboardActions(onDone = { onSave(label) }),
        )
        Row(Modifier.fillMaxWidth().padding(top = 20.dp), verticalAlignment = Alignment.CenterVertically) {
            PrimaryButton("Save", { onSave(label) }, Modifier.weight(1f))
            ToolButton(Icons.Trash, "Remove mark", onDelete, Modifier.padding(start = 8.dp), tint = Pocket.colors.danger)
        }
    }
}

private val ExportKind.title get() = when (this) {
    ExportKind.AUDIO -> "Audio"
    ExportKind.TEXT -> "Transcript"
    ExportKind.NOTES -> "Notes and transcript"
    ExportKind.SUBTITLES -> "Subtitles"
}

private val ExportKind.detail get() = when (this) {
    ExportKind.AUDIO -> "The original recording, unchanged"
    ExportKind.TEXT -> "Plain text with times and names"
    ExportKind.NOTES -> "Everything on this page, as Markdown"
    ExportKind.SUBTITLES -> "SRT, for video programs"
}

@Composable
fun ExportSheet(hasTranscript: Boolean, unfinished: Boolean, size: String, onShare: (ExportKind) -> Unit, onSave: (ExportKind) -> Unit) {
    var kind by rememberSaveable { mutableStateOf(ExportKind.AUDIO) }
    Column {
        ExportKind.entries.forEach { k ->
            val possible = k == ExportKind.AUDIO || k == ExportKind.NOTES || hasTranscript
            ChoiceRow(k.title, kind == k, { kind = k }, if (k == ExportKind.AUDIO) "${k.detail} · $size" else if (possible) k.detail else "Needs a transcript first", possible)
        }
        if (unfinished && kind != ExportKind.AUDIO) Text("The transcript isn't finished yet.", Modifier.padding(horizontal = Pocket.margin), style = Type.meta, color = Pocket.colors.amber)
        ButtonColumn(Modifier.padding(top = 16.dp)) {
            PrimaryButton("Share", { onShare(kind) }, Modifier.fillMaxWidth())
            SecondaryButton("Save to a folder", { onSave(kind) }, Modifier.fillMaxWidth())
        }
    }
}

@Composable
fun DeleteSheet(count: Int, onPocket: Boolean, mac: String?, onDelete: (alsoOnMac: Boolean, alsoOnPocket: Boolean) -> Unit, onCancel: () -> Unit) {
    var onMac by rememberSaveable { mutableStateOf(false) }
    var there by rememberSaveable { mutableStateOf(false) }
    val c = Pocket.colors
    Column {
        Text(
            if (count == 1) "The audio, notes, tasks and transcript are removed for good." else "The audio, notes, tasks and transcripts of these $count recordings are removed for good.",
            Modifier.padding(horizontal = Pocket.margin).padding(bottom = 8.dp), style = Type.body, color = c.ink,
        )
        if (onPocket) ToggleRow("Delete on your Pocket as well", there, { there = it }, detail = if (there) "Keep it close. No copy will be left on it" else "Otherwise the audio stays there, and isn't fetched again")
        if (mac != null) ToggleRow("Delete on $mac as well", onMac, { onMac = it })
        ButtonColumn(Modifier.padding(top = 16.dp)) {
            DangerButton(
                when {
                    there && onMac -> "Delete everywhere"
                    there -> "Delete from phone and Pocket"
                    onMac -> "Delete from phone and Mac"
                    onPocket || mac != null -> "Delete from this phone only"
                    else -> "Delete"
                },
                { onDelete(onMac, onPocket && there) }, Modifier.fillMaxWidth(),
            )
            SecondaryButton("Keep", onCancel, Modifier.fillMaxWidth())
        }
    }
}

@Composable
fun ConflictSheet(conflicts: List<ConflictRow>, mac: String, onChoose: (ConflictRow, String?) -> Unit) {
    val c = Pocket.colors
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        conflicts.forEach { conflict ->
            val phone = if (conflict.otherIsPhone) conflict.other else conflict.current
            val desktop = if (conflict.otherIsPhone) conflict.current else conflict.other
            SectionLabel(
                when (conflict.entity to conflict.field) {
                    "recording" to "note" -> "Notes"
                    "recording" to "title" -> "Title"
                    "segment" to "text" -> "A line of the transcript"
                    "speaker" to "name" -> "A speaker's name"
                    "task" to "text" -> "A task"
                    "bookmark" to "label" -> "A marked moment"
                    else -> "A detail"
                },
            )
            Version("On this phone", phone) { onChoose(conflict, phone) }
            Version("On $mac", desktop) { onChoose(conflict, desktop) }
            if (conflict.entity == "recording" && conflict.field == "note") {
                QuietButton("Keep both, one after the other", { onChoose(conflict, listOfNotNull(phone, desktop).joinToString("\n\n")) }, Modifier.padding(start = 8.dp))
            }
            Hairline()
        }
        if (conflicts.isEmpty()) Text("Everything is settled.", Modifier.padding(horizontal = Pocket.margin), style = Type.body, color = c.quiet)
    }
}

@Composable
private fun Version(where: String, text: String?, onKeep: () -> Unit) {
    val c = Pocket.colors
    Row(Modifier.fillMaxWidth().padding(start = Pocket.margin, end = 8.dp), verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.size(6.dp).background(c.quiet, CircleShape))
        Column(Modifier.weight(1f).padding(horizontal = 12.dp, vertical = 8.dp)) {
            Text(where, style = Type.meta, color = c.quiet)
            Text(text.orEmpty().ifEmpty { "(empty)" }, style = Type.body, color = c.ink, maxLines = 8)
        }
        QuietButton("Keep", onKeep)
    }
}
