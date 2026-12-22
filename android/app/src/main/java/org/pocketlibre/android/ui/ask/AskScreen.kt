package org.pocketlibre.android.ui.ask

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier.modifier
import androidx.compose.ui.unit.dp

data class AskMessage(
    val id: String,
    val role: String,
    val content: String,
    val citations: List<Citation> = emptyList(),
)

data class Citation(
    val segmentId: String,
    val label: String,
)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AskScreen(
    recordingTitle: String,
    messages: List<AskMessage>,
    busy: Boolean,
    needsConsent: Boolean,
    onBack: () -> Unit,
    onConsent: (Boolean) -> Unit,
    onSend: (String) -> Unit,
    onStop: () -> Unit,
    onOpenCitation: (String) -> Unit,
) {
    var draft by remember { mutableStateOf("") }
    var showConsent by remember(needsConsent) { mutableStateOf(needsConsent) }

    if (showConsent) {
        AlertDialog(
            onDismissRequest = { showConsent = false; onConsent(false) },
            title = { Text("Send text to Anthropic?") },
            text = {
                Text(
                    "Only the selected transcript passages and your question for “$recordingTitle” will leave this phone. Audio stays local. You can cancel.",
                )
            },
            confirmButton = {
                Button(onClick = { showConsent = false; onConsent(true) }) { Text("Allow for this chat") }
            },
            dismissButton = {
                TextButton(onClick = { showConsent = false; onConsent(false) }) { Text("Keep local") }
            },
        )
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Ask", style = MaterialTheme.typography.titleLarge) },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back")
                    }
                },
            )
        },
    ) { padding ->
        Column(
            Modifier
                .fillMaxSize()
                .padding(padding)
                .padding(horizontal = 20.dp),
        ) {
            LazyColumn(
                Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                items(messages, key = { it.id }) { msg ->
                    Text(
                        if (msg.role == "user") "You" else "Claude",
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.primary,
                    )
                    Text(msg.content, style = MaterialTheme.typography.bodyLarge)
                    msg.citations.forEach { c ->
                        Text(
                            "↗ ${c.label}",
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.clickable { onOpenCitation(c.segmentId) },
                        )
                    }
                }
            }
            Row(
                Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                OutlinedTextField(
                    value = draft,
                    onValueChange = { draft = it },
                    modifier = Modifier.weight(1f),
                    placeholder = { Text("What did we agree about…") },
                    enabled = !busy,
                )
                if (busy) {
                    TextButton(onClick = onStop, modifier = Modifier.height(56.dp)) { Text("Stop") }
                } else {
                    IconButton(
                        onClick = {
                            val q = draft.trim()
                            if (q.isNotEmpty()) {
                                onSend(q)
                                draft = ""
                            }
                        },
                        modifier = Modifier.height(56.dp),
                    ) {
                        Icon(Icons.AutoMirrored.Filled.Send, contentDescription = "Send")
                    }
                }
            }
        }
    }
}
