package org.pocketlibre.android.ui.detail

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
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Forward10
import androidx.compose.material.icons.filled.IosShare
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Replay10
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SecondaryTabRow
import androidx.compose.material3.Tab
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier.modifier
import androidx.compose.ui.unit.dp
import org.pocketlibre.android.data.db.NoteEntity
import org.pocketlibre.android.data.db.RecordingEntity
import org.pocketlibre.android.data.db.SegmentEntity
import org.pocketlibre.android.data.db.SpeakerEntity
import org.pocketlibre.android.ui.components.WaveformSeekBar
import org.pocketlibre.android.util.TimeFormat

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun DetailScreen(
    recording: RecordingEntity?,
    segments: List<SegmentEntity>,
    speakers: List<SpeakerEntity>,
    notes: List<NoteEntity>,
    playing: Boolean,
    positionMs: Long,
    durationMs: Long,
    speed: Float,
    onBack: () -> Unit,
    onTogglePlay: () -> Unit,
    onSeek: (Long) -> Unit,
    onSkip: (Long) -> Unit,
    onSpeed: (Float) -> Unit,
    onSaveNote: (String) -> Unit,
    onRenameSpeaker: (String, String) -> Unit,
    onCorrectSegment: (String, String) -> Unit,
    onExport: () -> Unit,
    onTranscribe: () -> Unit,
    onAsk: () -> Unit,
) {
    if (recording == null) {
        Text("Recording missing", Modifier.padding(20.dp))
        return
    }
    var tab by remember {
        mutableIntStateOf(
            when {
                notes.any { it.kind == "personal" && it.body.isNotBlank() } -> 0
                segments.isNotEmpty() -> 1
                else -> 0
            },
        )
    }
    var noteDraft by remember(recording.id, notes) {
        mutableStateOf(notes.firstOrNull { it.kind == "personal" }?.body.orEmpty())
    }
    var renameSpeakerId by remember { mutableStateOf<String?>(null) }
    var renameValue by remember { mutableStateOf("") }
    var editSegment by remember { mutableStateOf<SegmentEntity?>(null) }
    var followPlayback by remember { mutableStateOf(true) }
    val listState = rememberLazyListState()
    val speakerLabels = remember(speakers) { speakers.associate { it.id to it.label } }

    LaunchedEffect(positionMs, followPlayback, tab, segments) {
        if (!followPlayback || tab != 1 || segments.isEmpty()) return@LaunchedEffect
        val idx = segments.indexOfLast { it.startMs <= positionMs }.coerceAtLeast(0)
        listState.animateScrollToItem(idx)
    }
    LaunchedEffect(listState) {
        snapshotFlow { listState.isScrollInProgress }.collect { scrolling ->
            if (scrolling) followPlayback = false
        }
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(recording.title, style = MaterialTheme.typography.titleLarge) },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back")
                    }
                },
                actions = {
                    IconButton(onClick = onExport) {
                        Icon(Icons.Default.IosShare, contentDescription = "Export")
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
            Text(
                "${TimeFormat.fullLabel(recording.createdAt)} · ${TimeFormat.duration(recording.durationMs)}",
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            WaveformSeekBar(
                progress = if (durationMs > 0) positionMs.toFloat() / durationMs else 0f,
                onSeek = { p -> onSeek((p * durationMs).toLong()) },
                modifier = Modifier.padding(vertical = 12.dp),
            )
            Row(
                Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(TimeFormat.duration(positionMs), style = MaterialTheme.typography.labelMedium)
                Row(verticalAlignment = Alignment.CenterVertically) {
                    IconButton(onClick = { onSkip(-10_000) }) {
                        Icon(Icons.Default.Replay10, contentDescription = "Back 10 seconds")
                    }
                    IconButton(onClick = onTogglePlay) {
                        Icon(
                            if (playing) Icons.Default.Pause else Icons.Default.PlayArrow,
                            contentDescription = if (playing) "Pause" else "Play",
                        )
                    }
                    IconButton(onClick = { onSkip(10_000) }) {
                        Icon(Icons.Default.Forward10, contentDescription = "Forward 10 seconds")
                    }
                    TextButton(onClick = {
                        val next = when (speed) {
                            1f -> 1.25f
                            1.25f -> 1.5f
                            1.5f -> 2f
                            else -> 1f
                        }
                        onSpeed(next)
                    }) {
                        Text("${speed}×")
                    }
                }
                Text(TimeFormat.remaining(positionMs, durationMs), style = MaterialTheme.typography.labelMedium)
            }

            if (segments.isEmpty() && recording.processingStage != "done") {
                TextButton(onClick = onTranscribe) {
                    Text(
                        when (recording.processingStage) {
                            "transcribing", "queued" -> "Transcribing…"
                            "failed" -> "Retry transcription"
                            else -> "Transcribe on phone"
                        },
                    )
                }
            }

            SecondaryTabRow(selectedTabIndex = tab) {
                Tab(selected = tab == 0, onClick = { tab = 0 }, text = { Text("Notes") })
                Tab(selected = tab == 1, onClick = { tab = 1 }, text = { Text("Transcript") })
                Tab(selected = tab == 2, onClick = { tab = 2 }, text = { Text("Ask") })
            }

            when (tab) {
                0 -> {
                    OutlinedTextField(
                        value = noteDraft,
                        onValueChange = { noteDraft = it },
                        modifier = Modifier
                            .fillMaxWidth()
                            .weight(1f)
                            .padding(top = 12.dp),
                        placeholder = { Text("Personal notes") },
                    )
                    TextButton(onClick = { onSaveNote(noteDraft) }) { Text("Save note") }
                }
                1 -> {
                    if (!followPlayback) {
                        TextButton(onClick = { followPlayback = true }) {
                            Text("Follow playback")
                        }
                    }
                    if (segments.isEmpty()) {
                        Text(
                            "Transcript appears here after local transcription.",
                            Modifier.padding(top = 16.dp),
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    } else {
                        LazyColumn(state = listState, modifier = Modifier.weight(1f)) {
                            items(segments, key = { it.id }) { seg ->
                                val active = positionMs in seg.startMs until seg.endMs.coerceAtLeast(seg.startMs + 1)
                                val label = seg.speakerId?.let { speakerLabels[it] }
                                Column(
                                    Modifier
                                        .fillMaxWidth()
                                        .clickable { onSeek(seg.startMs) }
                                        .padding(vertical = 8.dp),
                                ) {
                                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                        Text(
                                            TimeFormat.duration(seg.startMs),
                                            style = MaterialTheme.typography.labelMedium,
                                            color = MaterialTheme.colorScheme.primary,
                                            modifier = Modifier.clickable { onSeek(seg.startMs) },
                                        )
                                        if (label != null) {
                                            Text(
                                                label,
                                                style = MaterialTheme.typography.labelMedium,
                                                modifier = Modifier.clickable {
                                                    renameSpeakerId = seg.speakerId
                                                    renameValue = label
                                                },
                                            )
                                        }
                                    }
                                    Text(
                                        seg.text,
                                        style = MaterialTheme.typography.bodyLarge,
                                        color = if (active) {
                                            MaterialTheme.colorScheme.onBackground
                                        } else {
                                            MaterialTheme.colorScheme.onSurfaceVariant
                                        },
                                        modifier = Modifier.clickable { onSeek(seg.startMs) },
                                    )
                                    TextButton(onClick = { editSegment = seg }) {
                                        Text("Correct", style = MaterialTheme.typography.labelMedium)
                                    }
                                }
                            }
                        }
                    }
                }
                2 -> {
                    Column(Modifier.padding(top = 16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text(
                            "Ask about this recording with your Anthropic key. Audio never leaves the phone.",
                            style = MaterialTheme.typography.bodyLarge,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        TextButton(onClick = onAsk, modifier = Modifier.height(48.dp)) {
                            Text("Open Ask")
                        }
                    }
                }
            }
        }
    }

    renameSpeakerId?.let { id ->
        AlertDialog(
            onDismissRequest = { renameSpeakerId = null },
            title = { Text("Rename speaker") },
            text = {
                OutlinedTextField(value = renameValue, onValueChange = { renameValue = it }, singleLine = true)
            },
            confirmButton = {
                TextButton(onClick = {
                    onRenameSpeaker(id, renameValue)
                    renameSpeakerId = null
                }) { Text("Save") }
            },
            dismissButton = {
                TextButton(onClick = { renameSpeakerId = null }) { Text("Cancel") }
            },
        )
    }
    editSegment?.let { seg ->
        var draft by remember(seg.id) { mutableStateOf(seg.text) }
        AlertDialog(
            onDismissRequest = { editSegment = null },
            title = { Text("Correct turn") },
            text = {
                OutlinedTextField(value = draft, onValueChange = { draft = it })
            },
            confirmButton = {
                TextButton(onClick = {
                    onCorrectSegment(seg.id, draft)
                    editSegment = null
                }) { Text("Save") }
            },
            dismissButton = {
                TextButton(onClick = { editSegment = null }) { Text("Cancel") }
            },
        )
    }
}
