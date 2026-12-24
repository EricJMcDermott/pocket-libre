package org.pocketlibre.todotest

import android.Manifest
import android.content.ClipboardManager
import android.content.Intent
import android.net.ConnectivityManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import org.pocketlibre.todotest.core.Book
import org.pocketlibre.todotest.core.Chip
import org.pocketlibre.todotest.core.Marks
import org.pocketlibre.todotest.core.ModelSpec
import org.pocketlibre.todotest.core.Scores
import org.pocketlibre.todotest.core.Transcript
import org.pocketlibre.todotest.core.run
import org.pocketlibre.todotest.core.transcript
import org.pocketlibre.todotest.data.Draft
import org.pocketlibre.todotest.data.Incoming
import org.pocketlibre.todotest.data.Unreadable
import org.pocketlibre.todotest.models.Held
import org.pocketlibre.todotest.run.Wanted
import org.pocketlibre.todotest.ui.AddScreen
import org.pocketlibre.todotest.ui.Hairline
import org.pocketlibre.todotest.ui.Icons
import org.pocketlibre.todotest.ui.ModelsScreen
import org.pocketlibre.todotest.ui.Pocket
import org.pocketlibre.todotest.ui.PocketTheme
import org.pocketlibre.todotest.ui.ResultsScreen
import org.pocketlibre.todotest.ui.RunActions
import org.pocketlibre.todotest.ui.RunScreen
import org.pocketlibre.todotest.ui.TranscriptActions
import org.pocketlibre.todotest.ui.TranscriptScreen
import org.pocketlibre.todotest.ui.TranscriptsScreen
import org.pocketlibre.todotest.ui.Type
import java.util.UUID

/** Pages are named by a word and, where needed, an id: "transcript:…", "lines:…", "run:…". */
private const val TRANSCRIPTS = "transcripts"
private const val MODELS = "models"
private const val RESULTS = "results"
private const val ADD = "add"

class MainActivity : ComponentActivity() {
    private var draft by mutableStateOf<Draft?>(null)
    private var problem by mutableStateOf<String?>(null)
    private var arrived by mutableStateOf(false)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        if (savedInstanceState == null) take(intent)
        setContent { PocketTheme { Box(Modifier.fillMaxSize().background(Pocket.colors.paper)) { Pages(application as App) } } }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        take(intent)
    }

    private fun take(intent: Intent) {
        // Read at once: the permission to read a shared file ends with this activity.
        val found = attempt { Incoming(contentResolver).from(intent) }
        if (found != null || problem != null) arrived = true
    }

    private fun attempt(read: () -> Draft?): Draft? = try {
        problem = null
        read().also { draft = it }
    } catch (unreadable: Unreadable) {
        draft = null
        problem = unreadable.message
        null
    }

    private fun metered() = getSystemService(ConnectivityManager::class.java).isActiveNetworkMetered

    @Composable
    private fun Pages(app: App) {
        val book by app.desk.book.collectAsStateWithLifecycle()
        val held by app.downloads.held.collectAsStateWithLifecycle()
        val going by app.runner.going.collectAsStateWithLifecycle()
        val waiting by app.runner.waiting.collectAsStateWithLifecycle()
        var path by rememberSaveable(stateSaver = listSaver({ it }, { it })) { mutableStateOf(listOf(TRANSCRIPTS)) }
        val kept = rememberSaveableStateHolder()
        val notifications = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {}
        val file = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri: Uri? -> if (uri != null) attempt { Incoming(contentResolver).from(uri) } }

        fun go(page: String) { path = path + page }
        fun back() { if (path.size > 1) path = path.dropLast(1) }
        fun change(edit: (Book) -> Book) = app.desk.change(edit)
        fun newId() = UUID.randomUUID().toString()
        fun askForNotifications() { if (Build.VERSION.SDK_INT >= 33) notifications.launch(Manifest.permission.POST_NOTIFICATIONS) }
        fun run(transcript: String, models: List<ModelSpec>, chip: Chip? = null) {
            askForNotifications()
            app.run(models.map { Wanted(transcript, it.id, chip ?: if (it.id in book.gpuFailed) Chip.CPU else Chip.GPU) })
        }

        if (arrived) {
            arrived = false
            path = listOf(TRANSCRIPTS, ADD)
        }
        BackHandler(path.size > 1) { back() }

        val page = path.last()
        val id = page.substringAfter(':', "")
        val ready = held.filterValues { it is Held.Ready }.keys
        kept.SaveableStateProvider(page) {
            when (page.substringBefore(':')) {
                ADD -> AddScreen(
                    draft, problem,
                    onPaste = {
                        val text = getSystemService(ClipboardManager::class.java).primaryClip?.getItemAt(0)?.coerceToText(this)?.toString()
                        if (text.isNullOrBlank()) problem = "There is no text to paste." else attempt { Draft(text) }
                    },
                    onFile = { file.launch(arrayOf("text/*", "application/x-subrip", "application/octet-stream")) },
                    onKeep = { new, title, language ->
                        val transcript = Transcript(newId(), title, language, System.currentTimeMillis(), new.lines)
                        change { it.copy(transcripts = it.transcripts + transcript) }
                        draft = null
                        path = listOf(TRANSCRIPTS, "transcript:${transcript.id}")
                    },
                    onBack = { draft = null; problem = null; back() },
                )
                "transcript", "lines" -> book.transcript(id)?.let { transcript ->
                    TranscriptScreen(
                        transcript, book, ready, going, waiting, toLines = page.startsWith("lines"),
                        TranscriptActions(
                            back = ::back,
                            language = { language -> change { b -> b.copy(transcripts = b.transcripts.map { if (it.id == id) it.copy(language = language) else it }) } },
                            run = { run(id, it) },
                            stop = app.runner::stop,
                            open = { go("run:$it") },
                            models = { path = listOf(MODELS) },
                            tryGpu = { model -> change { it.copy(gpuFailed = it.gpuFailed - model.id) } },
                            add = { task, line -> change { Marks.missed(it, id, task, line, newId()) } },
                            remove = { truth -> change { Marks.removeMissed(it, id, truth) } },
                            checked = { on -> change { Marks.checked(it, id, on) } },
                            delete = {
                                if (going?.wanted?.transcript == id) app.runner.stop()
                                path = listOf(TRANSCRIPTS)
                                change { b -> b.copy(transcripts = b.transcripts.filter { it.id != id }, runs = b.runs.filter { it.transcript != id }) }
                            },
                        ),
                    )
                }
                "run" -> {
                    val run = book.run(id)
                    val transcript = run?.let { book.transcript(it.transcript) }
                    if (run != null && transcript != null) RunScreen(
                        run, transcript, book, going,
                        RunActions(
                            back = ::back,
                            right = { item -> change { Marks.right(it, id, item, newId()) } },
                            wrong = { item -> change { Marks.wrong(it, id, item) } },
                            link = { item, truth -> change { Marks.link(it, id, item, truth, newId()) } },
                            checked = { on -> change { Marks.checked(it, transcript.id, on) } },
                            addMissed = { go("lines:${transcript.id}") },
                            again = { chip -> run(transcript.id, listOf(org.pocketlibre.todotest.core.Models.of(run.model)), chip); path = listOf(TRANSCRIPTS, "transcript:${transcript.id}") },
                            repeat = { askForNotifications(); app.run(listOf(Wanted(transcript.id, run.model, run.chip, repeatOf = run.id))) },
                            stop = app.runner::stop,
                            open = { path = path.dropLast(1) + "run:$it" },
                            delete = { back(); change { Marks.removeRun(it, id) } },
                        ),
                    )
                }
                else -> Column {
                    Box(Modifier.weight(1f)) {
                        when (page) {
                            MODELS -> ModelsScreen(
                                held, remember(held.mapValues { it.value::class }) { filesDir.usableSpace }, ::metered,
                                onDownload = { askForNotifications(); app.download(it) }, onPause = app.downloads::pause, onDelete = app::delete,
                            )
                            RESULTS -> ResultsScreen(remember(book) { Scores.of(book) }) { startActivity(app.share(it)) }
                            else -> TranscriptsScreen(book, going, ready.size, { path = listOf(MODELS) }, { go("transcript:$it") }, { draft = null; problem = null; go(ADD) })
                        }
                    }
                    Tabs(page) { path = if (it == TRANSCRIPTS) listOf(it) else listOf(TRANSCRIPTS, it) }
                }
            }
        }
    }
}

@Composable
fun Tabs(chosen: String, onChoose: (String) -> Unit) = Column(Modifier.fillMaxWidth().background(Pocket.colors.paper)) {
    Hairline()
    Row(Modifier.fillMaxWidth().navigationBarsPadding()) {
        Tab("Transcripts", Icons.Library, chosen == TRANSCRIPTS, { onChoose(TRANSCRIPTS) }, Modifier.weight(1f))
        Tab("Models", Icons.Import, chosen == MODELS, { onChoose(MODELS) }, Modifier.weight(1f))
        Tab("Results", Icons.Tasks, chosen == RESULTS, { onChoose(RESULTS) }, Modifier.weight(1f))
    }
}

@Composable
private fun Tab(text: String, icon: ImageVector, on: Boolean, onClick: () -> Unit, modifier: Modifier) {
    val color = if (on) Pocket.colors.action else Pocket.colors.quiet
    Column(
        modifier.clickable(role = Role.Tab, onClick = onClick).semantics { selected = on }.heightIn(min = 60.dp).padding(vertical = 8.dp),
        horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center,
    ) {
        Icon(icon, null, tint = color)
        Text(text, Modifier.padding(top = 2.dp), style = Type.meta.copy(fontSize = 12.sp, lineHeight = 16.sp, fontWeight = FontWeight.Medium), color = color)
    }
}
