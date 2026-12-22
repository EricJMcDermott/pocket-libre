package org.pocketlibre.android.ui.tasks

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Checkbox
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier.modifier
import androidx.compose.ui.unit.dp
import org.pocketlibre.android.data.db.TaskEntity
import org.pocketlibre.android.ui.components.EmptyState
import org.pocketlibre.android.ui.components.Hairline

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun TasksScreen(
    tasks: List<TaskEntity>,
    onToggle: (TaskEntity) -> Unit,
    onOpenSource: (String) -> Unit,
) {
    Scaffold(
        topBar = {
            TopAppBar(title = { Text("Tasks", style = MaterialTheme.typography.headlineMedium) })
        },
    ) { padding ->
        if (tasks.isEmpty()) {
            EmptyState(
                title = "No tasks yet",
                body = "Accept a suggested action from a recording, or add one from your notes.",
                modifier = Modifier.padding(padding),
            )
        } else {
            LazyColumn(
                Modifier
                    .fillMaxSize()
                    .padding(padding),
            ) {
                items(tasks, key = { it.id }) { task ->
                    Row(
                        Modifier
                            .fillMaxWidth()
                            .heightIn(min = 56.dp)
                            .padding(horizontal = 12.dp, vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        Checkbox(checked = task.done, onCheckedChange = { onToggle(task) })
                        Column(Modifier.weight(1f)) {
                            Text(task.title, style = MaterialTheme.typography.bodyLarge)
                            if (task.recordingId != null) {
                                TextButton(onClick = { onOpenSource(task.recordingId) }) {
                                    Text("Open source", style = MaterialTheme.typography.labelMedium)
                                }
                            }
                        }
                    }
                    Hairline(Modifier.padding(horizontal = 20.dp))
                }
            }
        }
    }
}
