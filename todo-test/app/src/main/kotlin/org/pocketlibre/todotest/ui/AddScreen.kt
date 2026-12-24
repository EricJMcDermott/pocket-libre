package org.pocketlibre.todotest.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import org.pocketlibre.todotest.core.Language
import org.pocketlibre.todotest.data.Draft

@Composable
fun AddScreen(draft: Draft?, problem: String?, onPaste: () -> Unit, onFile: () -> Unit, onKeep: (Draft, String, Language) -> Unit, onBack: () -> Unit) = Column(Modifier.imePadding()) {
    val c = Pocket.colors
    var title by rememberSaveable(draft?.text) { mutableStateOf(draft?.title.orEmpty()) }
    var language by rememberSaveable(draft?.text) { mutableStateOf(draft?.language) }
    Column(Modifier.weight(1f).verticalScroll(rememberScrollState())) {
        TopBar(onBack)
        ScreenTitle("Add a transcript")
        if (problem != null) Notice(problem, Modifier.padding(top = 20.dp))
        if (draft == null || draft.lines.isEmpty()) {
            Text(
                "From Pochette: open a recording, tap Share, then Text, and pick To-do test. Or paste text, or open a text, Markdown or subtitle file.",
                Modifier.padding(horizontal = Pocket.margin, vertical = 20.dp), style = Type.body, color = c.ink,
            )
            if (draft != null) Notice("There is no text in this.", Modifier.padding(bottom = 20.dp))
            FlowRow(Modifier.padding(horizontal = Pocket.margin), horizontalArrangement = Arrangement.spacedBy(12.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                SecondaryButton("Paste", onPaste)
                SecondaryButton("Open a file", onFile)
            }
        } else {
            Field(title, { title = it }, "Title", Modifier.padding(horizontal = Pocket.margin).padding(top = 12.dp), singleLine = true, style = Type.title)
            SectionLabel("Language")
            Choices(Language.entries.map { it to it.label }, language, { language = it }, Modifier.padding(horizontal = Pocket.margin))
            SectionLabel(Words.count(draft.lines.size, "line"))
            val shown = remember(draft) { draft.lines.take(30) }
            shown.forEach { TranscriptLine(it, marked = false) }
            if (draft.lines.size > shown.size) Quiet("and ${draft.lines.size - shown.size} more", Modifier.padding(horizontal = Pocket.margin, vertical = 12.dp))
        }
    }
    if (draft != null && draft.lines.isNotEmpty()) Dock {
        PrimaryButton(if (language == null) "Choose the language" else "Keep", { onKeep(draft, title.trim().ifEmpty { draft.title }, language!!) }, Modifier.fillMaxWidth(), enabled = language != null)
    }
}
