package org.pocketlibre.todotest.ui

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import org.pocketlibre.todotest.core.Book
import org.pocketlibre.todotest.core.Transcript
import org.pocketlibre.todotest.run.Going

@Composable
fun TranscriptsScreen(book: Book, going: Going?, models: Int, onModels: () -> Unit, onOpen: (String) -> Unit, onAdd: () -> Unit) = Column {
    val (practice, own) = book.transcripts.partition { it.practice }
    LazyColumn(Modifier.weight(1f)) {
        item {
            TopBar()
            ScreenTitle("To-do test")
        }
        if (models == 0) item {
            Notice("Get at least one model first. The smallest is half a gigabyte.", Modifier.padding(top = 20.dp), "Choose a model", onModels)
        }
        if (own.isEmpty()) item {
            Text(
                "Add a few real recordings and see which model finds the to-dos in them. In Pochette, open a recording, tap Share, then Text, and pick To-do test.",
                Modifier.padding(horizontal = Pocket.margin).padding(top = 20.dp), style = Type.body, color = Pocket.colors.ink,
            )
        } else {
            item { SectionLabel("Your transcripts") }
            items(own.sortedByDescending { it.created }, key = { it.id }) { Row(it, book, going, onOpen) }
        }
        item { SectionLabel("Practice, not counted") }
        items(practice, key = { it.id }) { Row(it, book, going, onOpen) }
        item { Spacer(Modifier.height(24.dp)) }
    }
    Dock(aboveTabs = true) { PrimaryButton("Add a transcript", onAdd, Modifier.fillMaxWidth()) }
}

@Composable
private fun Row(transcript: Transcript, book: Book, going: Going?, onOpen: (String) -> Unit) {
    val runs = book.runs.filter { it.transcript == transcript.id && it.complete }.groupBy { it.model }.map { (_, same) -> same.maxBy { it.started } }
    val open = runs.sumOf { run -> run.suggestions.count { it.verdict == null } }
    val running = going?.wanted?.transcript == transcript.id
    LinkRow(
        transcript.title,
        listOf(transcript.language.label, Words.count(transcript.lines.size, "line"), if (runs.isEmpty()) "not run yet" else Words.count(runs.size, "model")).joinToString(" · "),
        { onOpen(transcript.id) },
        trailing = when {
            running -> "Running"
            open > 0 -> "$open to mark"
            else -> null
        },
    )
}
