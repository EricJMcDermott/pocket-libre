package org.pocketlibre.android.ui.library

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.SettingsRemote
import androidx.compose.material.icons.filled.Sync
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier.modifier
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import org.pocketlibre.android.data.db.RecordingEntity
import org.pocketlibre.android.ui.components.EmptyState
import org.pocketlibre.android.ui.components.Hairline
import org.pocketlibre.android.util.TimeFormat

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun LibraryScreen(
    recordings: List<RecordingEntity>,
    refreshing: Boolean,
    deviceConnected: Boolean,
    searchQuery: String,
    searchOpen: Boolean,
    onSearchOpen: (Boolean) -> Unit,
    onSearchChange: (String) -> Unit,
    onRefresh: () -> Unit,
    onOpen: (String) -> Unit,
    onPlay: (RecordingEntity) -> Unit,
    onImport: () -> Unit,
    onConnect: () -> Unit,
    onSettings: () -> Unit,
    searchResults: List<Pair<RecordingEntity, String>> = emptyList(),
) {
    val grouped = remember(recordings) {
        recordings.groupBy { TimeFormat.dayLabel(it.createdAt) }
    }
    Scaffold(
        topBar = {
            TopAppBar(
                title = {
                    if (searchOpen) {
                        androidx.compose.material3.TextField(
                            value = searchQuery,
                            onValueChange = onSearchChange,
                            placeholder = { Text("Search recordings") },
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth(),
                        )
                    } else {
                        Text("Library", style = MaterialTheme.typography.headlineMedium)
                    }
                },
                actions = {
                    IconButton(onClick = { onSearchOpen(!searchOpen) }) {
                        Icon(Icons.Default.Search, contentDescription = "Search")
                    }
                    IconButton(onClick = onConnect) {
                        Icon(
                            Icons.Default.SettingsRemote,
                            contentDescription = "Recorder",
                            tint = if (deviceConnected) {
                                MaterialTheme.colorScheme.primary
                            } else {
                                MaterialTheme.colorScheme.onSurfaceVariant
                            },
                        )
                    }
                    IconButton(onClick = onRefresh) {
                        Icon(Icons.Default.Sync, contentDescription = "Sync")
                    }
                    IconButton(onClick = onSettings) {
                        Icon(Icons.Default.MoreVert, contentDescription = "Settings")
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = MaterialTheme.colorScheme.background,
                ),
            )
        },
    ) { padding ->
        PullToRefreshBox(
            isRefreshing = refreshing,
            onRefresh = onRefresh,
            modifier = Modifier
                .fillMaxSize()
                .padding(padding),
        ) {
            when {
                searchOpen && searchQuery.isNotBlank() -> {
                    LazyColumn(contentPadding = PaddingValues(bottom = 88.dp)) {
                        items(searchResults, key = { it.first.id }) { (rec, snip) ->
                            RecordingRow(
                                recording = rec,
                                subtitle = snip,
                                onOpen = { onOpen(rec.id) },
                                onPlay = { onPlay(rec) },
                            )
                            Hairline(Modifier.padding(horizontal = 20.dp))
                        }
                    }
                }
                recordings.isEmpty() -> {
                    EmptyState(
                        title = "No recordings yet",
                        body = "Import audio or connect your Pocket",
                        actionLabel = "Import audio",
                        onAction = onImport,
                    )
                }
                else -> {
                    LazyColumn(contentPadding = PaddingValues(bottom = 88.dp)) {
                        grouped.forEach { (day, items) ->
                            item(key = "h-$day") {
                                Text(
                                    day,
                                    style = MaterialTheme.typography.labelMedium,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = Modifier.padding(horizontal = 20.dp, vertical = 12.dp),
                                )
                            }
                            items(items, key = { it.id }) { rec ->
                                RecordingRow(
                                    recording = rec,
                                    subtitle = rec.excerpt
                                        ?: rec.processingStage?.replaceFirstChar { it.uppercase() }
                                        ?: TimeFormat.timeLabel(rec.createdAt),
                                    onOpen = { onOpen(rec.id) },
                                    onPlay = { onPlay(rec) },
                                )
                                Hairline(Modifier.padding(horizontal = 20.dp))
                            }
                        }
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun RecordingRow(
    recording: RecordingEntity,
    subtitle: String,
    onOpen: () -> Unit,
    onPlay: () -> Unit,
) {
    Row(
        Modifier
            .fillMaxWidth()
            .heightIn(min = 72.dp)
            .combinedClickable(onClick = onOpen)
            .padding(horizontal = 20.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(
                recording.title,
                style = MaterialTheme.typography.titleLarge,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                "${TimeFormat.duration(recording.durationMs)} · $subtitle",
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        IconButton(onClick = onPlay) {
            Icon(Icons.Default.PlayArrow, contentDescription = "Play")
        }
    }
}
