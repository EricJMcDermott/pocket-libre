package org.pocketlibre.android.ui

import android.Manifest
import android.app.Activity
import android.bluetooth.BluetoothAdapter
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.activity.compose.BackHandler
import androidx.activity.compose.LocalActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContract
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Snackbar
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import androidx.navigation.NavHostController
import androidx.navigation.NavType
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import androidx.navigation.navArgument
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import org.pocketlibre.android.Event
import org.pocketlibre.android.CrashLog
import org.pocketlibre.android.Graph
import org.pocketlibre.android.data.Export
import org.pocketlibre.android.data.ExportKind
import org.pocketlibre.android.recorder.Trouble
import org.pocketlibre.android.ui.ask.AskActions
import org.pocketlibre.android.ui.ask.AskModel
import org.pocketlibre.android.ui.ask.AskScreen
import org.pocketlibre.android.ui.ask.Cite
import org.pocketlibre.android.ui.ask.ConsentSheet
import org.pocketlibre.android.ui.ask.contents
import org.pocketlibre.android.ui.common.BottomBar
import org.pocketlibre.android.ui.common.MiniPlayer
import org.pocketlibre.android.ui.common.Sheet
import org.pocketlibre.android.ui.common.Tag
import org.pocketlibre.android.ui.common.TagSheet
import org.pocketlibre.android.ui.detail.ConflictSheet
import org.pocketlibre.android.ui.detail.DeleteSheet
import org.pocketlibre.android.ui.detail.DetailActions
import org.pocketlibre.android.ui.detail.DetailModel
import org.pocketlibre.android.ui.detail.DetailScreen
import org.pocketlibre.android.ui.detail.ExportSheet
import org.pocketlibre.android.ui.detail.Line
import org.pocketlibre.android.ui.detail.LineChoices
import org.pocketlibre.android.ui.detail.LineSheet
import org.pocketlibre.android.ui.detail.Mark
import org.pocketlibre.android.ui.detail.MarkSheet
import org.pocketlibre.android.ui.detail.SummaryEntry
import org.pocketlibre.android.ui.detail.VoiceSheet
import org.pocketlibre.android.ui.detail.lineActions
import org.pocketlibre.android.ui.library.LibraryActions
import org.pocketlibre.android.ui.library.LibraryModel
import org.pocketlibre.android.ui.library.LibraryScreen
import org.pocketlibre.android.ui.library.TasksModel
import org.pocketlibre.android.ui.library.WelcomeScreen
import org.pocketlibre.android.ui.library.needsAndroid
import org.pocketlibre.android.ui.library.onPocket
import org.pocketlibre.android.ui.library.taskActions
import org.pocketlibre.android.ui.recorder.OnPocket
import org.pocketlibre.android.ui.recorder.OnPocketActions
import org.pocketlibre.android.ui.recorder.OnPocketScreen
import org.pocketlibre.android.ui.recorder.RecorderActions
import org.pocketlibre.android.ui.recorder.RecorderModel
import org.pocketlibre.android.ui.recorder.RecorderScreen
import org.pocketlibre.android.ui.search.Hit
import org.pocketlibre.android.ui.search.Result
import org.pocketlibre.android.ui.search.SearchActions
import org.pocketlibre.android.ui.search.SearchModel
import org.pocketlibre.android.ui.search.SearchScreen
import org.pocketlibre.android.ui.settings.ClaudeScreen
import org.pocketlibre.android.ui.settings.LanguageChoice
import org.pocketlibre.android.ui.settings.LicencesScreen
import org.pocketlibre.android.ui.settings.INSTALL_COMMAND
import org.pocketlibre.android.ui.settings.MacActions
import org.pocketlibre.android.ui.settings.MacModel
import org.pocketlibre.android.ui.settings.MacScreen
import org.pocketlibre.android.ui.settings.MacStep
import org.pocketlibre.android.ui.settings.QrCamera
import org.pocketlibre.android.ui.settings.SettingsActions
import org.pocketlibre.android.ui.settings.SettingsModel
import org.pocketlibre.android.ui.settings.SettingsScreen
import org.pocketlibre.android.ui.tasks.TaskActions
import org.pocketlibre.android.ui.tasks.TaskItem
import org.pocketlibre.android.ui.tasks.TasksScreen
import org.pocketlibre.android.ui.theme.Pocket
import org.pocketlibre.core.text.Clock

@Composable
private inline fun <reified T : ViewModel> model(crossinline make: () -> T): T = viewModel(factory = viewModelFactory { initializer { make() } })

private fun NavHostController.to(route: String) = navigate(route) { launchSingleTop = true }
private fun detail(id: String, at: Long? = null) = "detail/$id" + (at?.let { "?at=$it" } ?: "")

private val AUDIO_TYPES = arrayOf("audio/*", "application/ogg", "video/mp4")

@Composable
fun AppUi(graph: Graph) {
    val nav = rememberNavController()
    val snack = remember { SnackbarHostState() }
    val c = Pocket.colors
    val scope = rememberCoroutineScope()
    val here by nav.currentBackStackEntryAsState()
    val route = here?.destination?.route
    val top = route == "library" || route == "tasks"
    val playing by graph.playback.state.collectAsStateWithLifecycle()
    val start = remember { if (graph.prefs.settings.value.welcomed) "library" else "welcome" }

    LaunchedEffect(Unit) {
        graph.events.collect { e ->
            when (e) {
                is Event.Open -> {
                    if (nav.currentDestination?.route == "welcome") nav.navigate("library") { popUpTo("welcome") { inclusive = true } }
                    nav.to(detail(e.recordingId))
                }
                is Event.Message -> scope.launch {
                    snack.currentSnackbarData?.dismiss()
                    if (snack.showSnackbar(e.text, e.action, duration = if (e.action != null) androidx.compose.material3.SnackbarDuration.Long else androidx.compose.material3.SnackbarDuration.Short) == SnackbarResult.ActionPerformed) e.run()
                }
            }
        }
    }

    Column(Modifier.fillMaxSize().background(c.paper)) {
        Box(Modifier.weight(1f)) {
            val ms = if (Pocket.still) 0 else 190
            val rise = with(LocalDensity.current) { 8.dp.roundToPx() }
            NavHost(
                nav, start, Modifier.fillMaxSize(),
                enterTransition = { fadeIn(tween(ms)) }, exitTransition = { fadeOut(tween(ms / 2)) }, popEnterTransition = { fadeIn(tween(ms)) }, popExitTransition = { fadeOut(tween(ms / 2)) },
            ) {
                composable("welcome") { Welcome(graph, nav) }
                composable("library") { LibraryRoute(graph, nav) }
                composable("tasks") { TasksRoute(graph, nav) }
                composable(
                    "detail/{id}?at={at}", listOf(navArgument("at") { type = NavType.LongType; defaultValue = -1L }),
                    // Coming back only fades.
                    enterTransition = { if (ms == 0) fadeIn(tween(0)) else fadeIn(tween(ms)) + slideInVertically(tween(ms)) { rise } }, popEnterTransition = { fadeIn(tween(ms)) },
                ) { entry ->
                    DetailRoute(graph, nav, entry.arguments?.getString("id").orEmpty(), entry.arguments?.getLong("at")?.takeIf { it >= 0 })
                }
                composable("ask/{ids}?quote={quote}", listOf(navArgument("quote") { nullable = true })) {
                    AskRoute(graph, nav, it.arguments?.getString("ids").orEmpty().split(","), it.arguments?.getString("quote"))
                }
                composable("search") { SearchRoute(graph, nav) }
                composable("recorder") { RecorderRoute(graph, nav) }
                composable("on-pocket") { OnPocketRoute(graph, nav) }
                composable("settings") { SettingsRoute(graph, nav) }
                composable("claude") { SettingsRoute(graph, nav, claude = true) }
                composable("mac") { MacRoute(graph, nav) }
                composable("licences") { LicencesRoute { nav.popBackStack() } }
            }
            SnackbarHost(snack, Modifier.align(Alignment.BottomCenter).then(if (top) Modifier else Modifier.navigationBarsPadding()).imePadding().padding(bottom = if (route?.startsWith("detail") == true) 190.dp else 8.dp)) {
                Snackbar(it, shape = RoundedCornerShape(16.dp), containerColor = c.ink, contentColor = c.paper, actionColor = c.tint)
            }
        }
        if (top) {
            playing.recordingId?.let { id -> MiniPlayer(playing, { nav.to(detail(id)) }, { scope.launch { graph.library.dao.recording(id)?.let(graph.playback::toggle) } }, { graph.playback.stop() }) }
            BottomBar(
                route == "tasks",
                { if (route != "library") nav.popBackStack("library", false) },
                { if (route != "tasks") nav.to("tasks") },
            )
        }
    }
}

@Composable
private fun rememberImporter(graph: Graph, onChosen: () -> Unit = {}): () -> Unit {
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
        if (uris.isNotEmpty()) { onChosen(); graph.import(uris) }
    }
    return { launcher.launchOr(AUDIO_TYPES) { graph.say("This phone has no file picker.") } }
}

private fun <T> androidx.activity.result.ActivityResultLauncher<T>.launchOr(input: T, otherwise: () -> Unit) = try { launch(input) } catch (_: ActivityNotFoundException) { otherwise() }

/** Asks Android for what is missing, then calls [then]. Refusals end where they are; nobody is asked twice in a row. */
@Composable
private fun rememberFix(permissions: List<String>, then: () -> Unit): (Trouble) -> Unit {
    val activity = LocalActivity.current
    val context = LocalContext.current
    val next by rememberUpdatedState(then)
    fun explainable() = permissions.any { activity?.shouldShowRequestPermissionRationale(it) == true }
    var before by remember { mutableStateOf(false) }
    val settings = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { next() }
    val bluetooth = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { if (it.resultCode == Activity.RESULT_OK) next() }
    val ask = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { result ->
        when {
            permissions.all { result[it] == true } -> next()
            // Android no longer shows the question, so only its settings can help.
            !before && !explainable() -> settings.launchOr(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", context.packageName, null))) {}
        }
    }
    return { trouble ->
        when (trouble) {
            Trouble.PERMISSION -> { before = explainable(); ask.launch((permissions + notifications()).toTypedArray()) }
            Trouble.BLUETOOTH_OFF -> bluetooth.launchOr(Intent(BluetoothAdapter.ACTION_REQUEST_ENABLE)) {}
            Trouble.LOCATION_OFF -> settings.launchOr(Intent(Settings.ACTION_LOCATION_SOURCE_SETTINGS)) {}
            else -> next()
        }
    }
}

private fun notifications() = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) listOf(Manifest.permission.POST_NOTIFICATIONS) else emptyList()

@Composable
private fun Welcome(graph: Graph, nav: NavHostController) {
    fun done(next: String?) {
        graph.prefs.update { it.copy(welcomed = true) }
        nav.navigate("library") { popUpTo("welcome") { inclusive = true } }
        if (next != null) nav.to(next)
    }
    WelcomeScreen({ done("recorder") }, rememberImporter(graph) { done(null) }, { done(null) })
}

@Composable
private fun LibraryRoute(graph: Graph, nav: NavHostController) {
    val m = model { LibraryModel(graph) }
    val state by m.state.collectAsStateWithLifecycle()
    var deleting by remember { mutableStateOf<List<String>?>(null) }
    val importer = rememberImporter(graph)
    val fix = rememberFix(graph.recorder.permissions) { graph.recorder.sync() }
    BackHandler(state.selection.isNotEmpty()) { m.clearSelection() }
    LibraryScreen(state, object : LibraryActions {
        override fun open(id: String) = nav.to(detail(id))
        override fun play(id: String) = m.play(id)
        override fun select(id: String) = m.select(id)
        override fun clearSelection() = m.clearSelection()
        override fun show(tag: String?) = m.show(tag)
        override fun showLanguage(code: String?) = m.showLanguage(code)
        override fun askSelected() { val ids = m.selected; m.clearSelection(); nav.to("ask/" + ids.sorted().joinToString(",")) }
        override fun deleteSelected() { deleting = m.selected }
        override fun search() = nav.to("search")
        override fun recorder() = nav.to("recorder")
        override fun settings() = nav.to("settings")
        override fun import() = importer()
        override fun sync() { graph.recorder.sync() }
        override fun cancelSync() = graph.recorder.cancel()
        override fun fix() { graph.recorder.state.value.trouble?.let(fix) }
        override fun dismissProblem() = graph.recorder.clearTrouble()
    })
    deleting?.let { ids -> Delete(graph, ids, { deleting = null }) { mac, pocket -> deleting = null; m.delete(ids, mac, pocket) } }
}

@Composable
private fun Delete(graph: Graph, ids: List<String>, onDismiss: () -> Unit, onDelete: (Boolean, Boolean) -> Unit) {
    var onPocket by remember { mutableStateOf(false) }
    val settings by graph.prefs.settings.collectAsStateWithLifecycle()
    LaunchedEffect(ids) { onPocket = graph.onPocket(ids).isNotEmpty() }
    Sheet(onDismiss, if (ids.size == 1) "Delete this recording?" else "Delete ${ids.size} recordings?") {
        DeleteSheet(ids.size, onPocket, settings.hubName, onDelete, onDismiss)
    }
}

@Composable
private fun TasksRoute(graph: Graph, nav: NavHostController) {
    val m = model { TasksModel(graph) }
    val tasks by m.tasks.collectAsStateWithLifecycle()
    val base = remember { taskActions(graph, null) { t -> t.recordingId?.let { nav.to(detail(it, t.timeMs)) } } }
    tasks?.let { TasksScreen(it, base) }
}

/** "Save to a folder": the type is only known once something was chosen. */
private class SaveFile : ActivityResultContract<Export, Uri?>() {
    override fun createIntent(context: Context, input: Export): Intent =
        Intent(Intent.ACTION_CREATE_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType(input.mime).putExtra(Intent.EXTRA_TITLE, input.name)
    override fun parseResult(resultCode: Int, intent: Intent?): Uri? = intent?.data.takeIf { resultCode == Activity.RESULT_OK }
}

@Composable
private fun DetailRoute(graph: Graph, nav: NavHostController, id: String, at: Long?) {
    val m = model { DetailModel(graph, id, at) }
    val loaded by m.state.collectAsStateWithLifecycle()
    val gone by m.gone.collectAsStateWithLifecycle()
    val peaks by m.peaks.collectAsStateWithLifecycle()
    val playback = m.playback.collectAsStateWithLifecycle()
    val consent by m.consent.collectAsStateWithLifecycle()
    val conflicts by m.conflicts.collectAsStateWithLifecycle()
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    LaunchedEffect(gone) { if (gone) nav.popBackStack() }

    var line by remember { mutableStateOf<Line?>(null) }
    var held by remember { mutableStateOf<Line?>(null) }
    var voice by remember { mutableStateOf<String?>(null) }
    var mark by remember { mutableStateOf<Mark?>(null) }
    var tagging by remember { mutableStateOf(false) }
    var exporting by remember { mutableStateOf(false) }
    var deleting by remember { mutableStateOf(false) }
    var language by remember { mutableStateOf(false) }
    var settling by remember { mutableStateOf(false) }
    var again by remember { mutableStateOf(false) }
    var pending by remember { mutableStateOf<Export?>(null) }
    val save = rememberLauncherForActivityResult(SaveFile()) { uri ->
        val export = pending
        pending = null
        if (uri != null && export != null) scope.launch {
            runCatching { m.save(export, uri) }.onSuccess { graph.say("Saved") }.onFailure { graph.say("The file couldn't be saved there. Try another folder.") }
        }
    }

    val tasks = m.tasks
    val state = loaded ?: return
    val actions = object : DetailActions, TaskActions by tasks {
        override fun open(task: TaskItem) { task.timeMs?.let { m.seek(it, true) } }
        override fun back() { nav.popBackStack() }
        override fun rename(title: String) = m.rename(title)
        override fun setNote(text: String) = m.setNote(text)
        override fun toggle() = m.toggle()
        override fun seek(ms: Long, play: Boolean) = m.seek(ms, play)
        override fun skip(ms: Long) = m.skip(ms)
        override fun setSpeed(speed: Float) = m.setSpeed(speed)
        override fun mark(ms: Long) { m.mark(ms) { mark = it } }
        override fun editMark(mark_: Mark) { mark = mark_ }
        override fun editLine(l: Line) { line = l }
        override fun choose(l: Line) { held = l }
        override fun addTask(line: Line) = m.addTask(line)
        override fun copy(line: Line) {
            context.getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText(state.title, line.text))
            // Newer versions of Android say so themselves.
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) graph.say("Copied")
        }
        override fun ask(line: Line) = nav.to("ask/$id?quote=" + Uri.encode(line.text))
        override fun editVoice(voiceId: String) { voice = voiceId }
        override fun tag() { tagging = true }
        override fun export() { exporting = true }
        override fun ask() = nav.to("ask/$id")
        override fun summarize() { if (graph.prefs.settings.value.hasAiKey) m.planSummary() else nav.to("claude") }
        override fun stopSummary() = m.stopSummary()
        override fun dismissSummaryProblem() = m.dismissSummaryProblem()
        override fun summarizeOnMac() = m.summarizeOnMac()
        override fun stopOnMac() = m.stopOnMac()
        override fun dismissMacProblem() = m.dismissMacProblem()
        override fun take(entries: List<SummaryEntry>) = m.take(entries)
        override fun transcribe() { if (state.complete) again = true else m.transcribe() }
        override fun identifySpeakers() = m.identifySpeakers()
        override fun stopWork(id: String) = m.stop(id)
        override fun retryWork(id: String) = m.retry(id)
        override fun chooseLanguage() { language = true }
        override fun setLocal(on: Boolean) = m.setLocal(on)
        override fun delete() { deleting = true }
        override fun resolveConflicts() { settling = true }
    }
    DetailScreen(state, playback, peaks, actions, at)

    held?.let { l ->
        Sheet({ held = null }, Clock.short(l.startMs)) { LineChoices(l, lineActions(l, state.local, actions).map { (name, run) -> name to { held = null; run() } }) }
    }
    line?.let { l ->
        Sheet({ line = null }, "Correct this line") {
            LineSheet(l, state.voices, { m.seek(l.startMs, true) }) { text, v, fresh -> line = null; m.correct(l, text, v, fresh) }
        }
    }
    voice?.let { vid -> state.voices.firstOrNull { it.id == vid } }?.let { v ->
        Sheet({ voice = null }, "Who is this?") { VoiceSheet(v, state.voices.filter { it.id != v.id }, { voice = null; m.nameVoice(v, it) }) { voice = null; m.mergeVoices(v, it) } }
    }
    if (tagging) Sheet({ tagging = false }, "Tags") { TagSheet(state.tags, m::tag, m::newTag) }
    mark?.let { b -> Sheet({ mark = null }, "Marked at ${Clock.short(b.timeMs)}") { MarkSheet(b, { mark = null; m.renameMark(b, it) }) { mark = null; m.deleteMark(b) } } }
    if (language) Sheet({ language = false }, "Language of this recording") { LanguageChoice(state.languageTag) { tag -> language = false; m.setLanguage(tag, state.complete || state.silent) } }
    if (again) Sheet({ again = false }, "Transcribe again?") { AgainSheet({ again = false; m.transcribe() }) { again = false } }
    if (settling) Sheet({ settling = false }, "Which version do you want?") { ConflictSheet(conflicts, graph.prefs.settings.value.hubName ?: "your Mac", m::resolve) }
    if (deleting) Delete(graph, listOf(id), { deleting = false }) { mac, pocket -> deleting = false; m.delete(mac, pocket) }
    if (exporting) {
        var size by remember { mutableStateOf("") }
        LaunchedEffect(Unit) { size = m.size() }
        fun prepare(kind: ExportKind, use: suspend (Export) -> Unit) {
            exporting = false
            scope.launch { runCatching { use(m.export(kind)) }.onFailure { graph.say("The file couldn't be prepared. Is there enough free space?") } }
        }
        Sheet({ exporting = false }, "Export") {
            ExportSheet(state.paragraphs.isNotEmpty(), !state.complete, size, { kind -> prepare(kind) { context.startActivity(m.share(it)) } }) { kind -> prepare(kind) { pending = it; save.launch(it) } }
        }
    }
    consent?.let { plan ->
        Sheet({ m.consent.value = null }, "Summarise with Claude") {
            ConsentSheet(plan.contents(), null, plan.cost, plan.preview, "Send and summarise", { m.summarize(plan) }) { m.consent.value = null }
        }
    }
}

@Composable
private fun AgainSheet(onStart: () -> Unit, onCancel: () -> Unit) {
    androidx.compose.material3.Text(
        "The transcript is written anew. Lines you corrected, speaker names, notes and tasks are kept.",
        Modifier.padding(horizontal = Pocket.margin), style = org.pocketlibre.android.ui.theme.Type.body, color = Pocket.colors.ink,
    )
    org.pocketlibre.android.ui.common.ButtonColumn(Modifier.padding(top = 20.dp)) {
        org.pocketlibre.android.ui.common.PrimaryButton("Transcribe again", onStart, Modifier.fillMaxWidth())
        org.pocketlibre.android.ui.common.SecondaryButton("Keep it as it is", onCancel, Modifier.fillMaxWidth())
    }
}

@Composable
private fun AskRoute(graph: Graph, nav: NavHostController, ids: List<String>, quote: String?) {
    val m = model { AskModel(graph, ids) }
    val state by m.state.collectAsStateWithLifecycle()
    val consent by m.consent.collectAsStateWithLifecycle()
    AskScreen(state, object : AskActions {
        override fun back() { nav.popBackStack() }
        override fun ask(question: String) = m.ask(question)
        override fun stop() = m.stop()
        override fun retry() = m.retry()
        override fun dismissProblem() = m.dismiss()
        override fun clear() = m.clear()
        override fun settings() = nav.to("claude")
        override fun open(cite: Cite) = nav.navigate(detail(cite.recordingId, cite.timeMs))
    }, quote = quote)
    consent?.let { plan ->
        val kept = plan.kept.takeIf { it.isNotEmpty() }?.joinToString(", ", postfix = if (plan.kept.size == 1) " stays on this phone." else " stay on this phone.") { "“${it.title}”" }
        Sheet({ m.consent.value = null }, "Send this to Claude?") {
            ConsentSheet(plan.contents(), listOfNotNull(kept, "Follow-up questions in this chat are sent without asking again.").joinToString(" "), plan.cost, plan.preview, "Send", { m.send(plan) }) { m.consent.value = null }
        }
    }
}

@Composable
private fun SearchRoute(graph: Graph, nav: NavHostController) {
    val m = model { SearchModel(graph.library) }
    val state by m.state.collectAsStateWithLifecycle()
    SearchScreen(state, object : SearchActions {
        override fun back() { nav.popBackStack() }
        override fun search(query: String) = m.search(query)
        override fun open(result: Result, hit: Hit?) = nav.navigate(detail(result.recordingId, hit?.timeMs))
    })
}

@Composable
private fun RecorderRoute(graph: Graph, nav: NavHostController) {
    val m = model { RecorderModel(graph) }
    val state by m.state.collectAsStateWithLifecycle()
    val fix = rememberFix(m.permissions) { m.again() }
    val notify = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {}
    BackHandler(state?.step == org.pocketlibre.android.ui.recorder.Step.SEARCHING) { m.stopSearch() }
    state?.let { s ->
        RecorderScreen(s, object : RecorderActions {
            override fun back() { if (s.step == org.pocketlibre.android.ui.recorder.Step.SEARCHING) m.stopSearch() else nav.popBackStack() }
            override fun search() {
                m.search()
                // Asking right away saves a screen: the button already said what for.
                m.trouble?.takeIf { it == Trouble.PERMISSION }?.let(fix)
            }
            override fun stopSearch() = m.stopSearch()
            override fun connect(found: org.pocketlibre.android.recorder.Found) = m.connect(found)
            override fun fix() { m.trouble?.let { if (it.needsAndroid) fix(it) else m.again() } }
            override fun dismiss() = m.dismiss()
            override fun sync() = m.sync()
            override fun fast() = m.fast()
            override fun cancel() = m.cancel()
            override fun fetchRemoved() = m.fetchRemoved()
            override fun setFetchOnOpen(on: Boolean) = m.setFetchOnOpen(on)
            override fun setFetchInBackground(on: Boolean) {
                if (on && notifications().isNotEmpty()) notify.launch(notifications().toTypedArray())
                m.setFetchInBackground(on)
            }
            override fun forget() = m.forget()
            override fun tidy() = nav.to("on-pocket")
        })
    }
}

@Composable
private fun OnPocketRoute(graph: Graph, nav: NavHostController) {
    val m = model { RecorderModel(graph) }
    val state by m.onPocket.collectAsStateWithLifecycle()
    val fix = rememberFix(m.permissions) { m.look() }
    LaunchedEffect(Unit) { if (graph.recorder.state.value.let { it.onPocket == null && !it.busy }) m.look() }
    OnPocketScreen(state, object : OnPocketActions {
        override fun back() { nav.popBackStack() }
        override fun look() = m.look()
        override fun cancel() = m.cancel()
        override fun fix() { m.trouble?.let { if (it.needsAndroid) fix(it) else m.look() } }
        override fun delete(items: List<OnPocket>) = m.remove(items)
    })
}

@Composable
private fun SettingsRoute(graph: Graph, nav: NavHostController, claude: Boolean = false) {
    val m = model { SettingsModel(graph) }
    val state by m.state.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val model = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { it?.let(m::importModel) }
    val actions = object : SettingsActions {
        override fun back() { nav.popBackStack() }
        override fun change(change: (org.pocketlibre.android.data.Settings) -> org.pocketlibre.android.data.Settings) = m.change(change)
        override fun addTag(name: String) = m.addTag(name)
        override fun deleteTag(tag: Tag) = m.deleteTag(tag)
        override fun recorder() = nav.to("recorder")
        override fun mac() = nav.to("mac")
        override fun claude() = nav.to("claude")
        override fun licences() = nav.to("licences")
        override fun importModel() = model.launchOr(arrayOf("*/*")) {}
        override fun saveKey(key: String) = m.saveKey(key)
        override fun checkKey() = m.checkKey()
        override fun copyCrashLog() {
            val text = CrashLog.read() ?: return
            context.getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText("Pochette crash log", text))
            graph.say("Crash log copied", "Remove it") { CrashLog.clear() }
        }
        override fun removeKey() = m.removeKey()
        override fun console() { runCatching { context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("https://console.anthropic.com/settings/keys"))) } }
    }
    if (claude) ClaudeScreen(state, actions) else SettingsScreen(state, actions)
}

@Composable
private fun MacRoute(graph: Graph, nav: NavHostController) {
    val m = model { MacModel(graph) }
    val state by m.state.collectAsStateWithLifecycle()
    val conflicts by m.conflicts.collectAsStateWithLifecycle(emptyList())
    var settling by remember { mutableStateOf(false) }
    val context = LocalContext.current
    val camera = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { ok ->
        m.go(if (ok) MacStep.SCAN else MacStep.TYPE)
        if (!ok) graph.say("Without the camera, type the code in.")
    }
    BackHandler(state.step != MacStep.INTRO && state.step != MacStep.PAIRED) { m.back() }
    MacScreen(state, object : MacActions {
        override fun back() { if (!m.back()) nav.popBackStack() }
        override fun scan() {
            if (context.checkSelfPermission(Manifest.permission.CAMERA) == android.content.pm.PackageManager.PERMISSION_GRANTED) m.go(MacStep.SCAN) else camera.launch(Manifest.permission.CAMERA)
        }
        override fun type() = m.go(MacStep.TYPE)
        override fun scanned(text: String) = m.scanned(text)
        override fun connect(address: String, code: String) = m.typed(address, code)
        override fun cancel() { m.back() }
        override fun setAudio(on: Boolean) = m.setAudio(on)
        override fun setAuto(on: Boolean) = m.setAuto(on)
        override fun unpair() = m.unpair()
        override fun conflicts() { settling = true }
        override fun dismiss() = m.dismiss()
        override fun sendCommand(offline: Boolean) {
            val text = "Pochette for the Mac. Open Terminal, paste this line and press Return:\n\n$INSTALL_COMMAND" + if (offline) " -s -- --with-llm" else ""
            runCatching { context.startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, text), null)) }
        }
    }) { modifier, onCode -> QrCamera(modifier, onCode) }
    if (settling) Sheet({ settling = false }, "Which version do you want?") { ConflictSheet(conflicts, state.name, m::resolve) }
}

@Composable
private fun LicencesRoute(onBack: () -> Unit) {
    val assets = LocalContext.current.assets
    // Each file starts with the name of the part and the name of its licence.
    val all = remember {
        assets.list("licences").orEmpty().sorted().map { f -> assets.open("licences/$f").bufferedReader().use { it.readText() } }
            .map { text -> Triple(text.lineSequence().first(), text.lineSequence().drop(1).first(), text.lineSequence().drop(2).joinToString("\n").trim()) }
    }
    var open by rememberSaveable { mutableStateOf<String?>(null) }
    BackHandler(open != null) { open = null }
    LicencesScreen(all.map { it.first to it.second }, open, all.firstOrNull { it.first == open }?.third, { open = it }) { if (open != null) open = null else onBack() }
}
