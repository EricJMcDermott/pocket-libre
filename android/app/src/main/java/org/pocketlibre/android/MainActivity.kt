package org.pocketlibre.android

import android.Manifest
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.LibraryBooks
import androidx.compose.material.icons.filled.TaskAlt
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier.modifier
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.lifecycleScope
import androidx.navigation.NavType
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import androidx.navigation.navArgument
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import org.pocketlibre.android.ai.AnthropicClient
import org.pocketlibre.android.ble.PocketBleClient
import org.pocketlibre.android.data.db.TaskEntity
import org.pocketlibre.android.export.ExportHelper
import org.pocketlibre.android.protocol.generateSessionKey
import org.pocketlibre.android.protocol.isValidSessionKey
import org.pocketlibre.android.ui.ask.AskMessage
import org.pocketlibre.android.ui.ask.AskScreen
import org.pocketlibre.android.ui.ask.Citation
import org.pocketlibre.android.ui.components.MiniPlayerBar
import org.pocketlibre.android.ui.detail.DetailScreen
import org.pocketlibre.android.ui.library.LibraryScreen
import org.pocketlibre.android.ui.onboarding.OnboardingScreen
import org.pocketlibre.android.ui.settings.SettingsScreen
import org.pocketlibre.android.ui.settings.SettingsUiState
import org.pocketlibre.android.ui.tasks.TasksScreen
import org.pocketlibre.android.ui.theme.PocketLibreTheme
import java.util.UUID

class MainActivity : ComponentActivity() {
    private lateinit var app: PocketLibreApp
    private lateinit var ble: PocketBleClient

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        app = application as PocketLibreApp
        ble = PocketBleClient(this)
        setContent {
            PocketLibreTheme {
                AppRoot()
            }
        }
    }

    override fun onDestroy() {
        ble.disconnect()
        super.onDestroy()
    }

    @Composable
    private fun AppRoot() {
        val nav = rememberNavController()
        val scope = rememberCoroutineScope()
        val onboardingDone by app.prefs.onboardingDoneFlow.collectAsState(initial = true)
        val recordings by app.recordings.observeLibrary().collectAsState(initial = emptyList())
        val tasks by app.recordings.observeTasks().collectAsState(initial = emptyList())
        val playerState by app.player.state.collectAsState()
        val connection by ble.connection.collectAsState()
        val scanResults by ble.scanResults.collectAsState()

        var searchOpen by remember { mutableStateOf(false) }
        var searchQuery by remember { mutableStateOf("") }
        var searchResults by remember { mutableStateOf<List<Pair<org.pocketlibre.android.data.db.RecordingEntity, String>>>(emptyList()) }
        var refreshing by remember { mutableStateOf(false) }
        var statusMessage by remember { mutableStateOf<String?>(null) }
        var showScanner by remember { mutableStateOf(false) }
        var pendingImportAfterOnboarding by remember { mutableStateOf(false) }

        val importLauncher = rememberLauncherForActivityResult(
            ActivityResultContracts.OpenDocument(),
        ) { uri: Uri? ->
            if (uri == null) return@rememberLauncherForActivityResult
            scope.launch {
                val audioOnly = !(app.prefs.transcribeOnPhoneFlow.first())
                app.recordings.importFromUri(uri, audioOnly = audioOnly)
                    .onSuccess { rec ->
                        if (!audioOnly) app.processing.enqueueTranscribe(rec.id)
                        nav.navigate("detail/${rec.id}")
                    }
                    .onFailure { statusMessage = it.message }
            }
        }

        val permissionLauncher = rememberLauncherForActivityResult(
            ActivityResultContracts.RequestMultiplePermissions(),
        ) { grants ->
            if (grants.values.all { it }) {
                showScanner = true
                ble.startScan()
            } else {
                statusMessage = "Bluetooth permission is required to connect a Pocket."
            }
        }

        LaunchedEffect(searchQuery) {
            searchResults = if (searchQuery.isBlank()) emptyList()
            else app.recordings.search(searchQuery).map { it.recording to it.snippet }
        }

        LaunchedEffect(Unit) {
            if (app.prefs.autoSyncFlow.first()) {
                // Soft reconnect attempt when a device is already configured
                val addr = app.prefs.deviceAddressFlow.first()
                val key = app.secureSettings.getSessionKey()
                if (addr != null && key != null) {
                    // Manual sync remains the primary path; auto is best-effort.
                }
            }
        }

        fun requestBlePermissionsAndScan() {
            val needed = buildList {
                if (Build.VERSION.SDK_INT >= 31) {
                    add(Manifest.permission.BLUETOOTH_SCAN)
                    add(Manifest.permission.BLUETOOTH_CONNECT)
                } else {
                    add(Manifest.permission.ACCESS_FINE_LOCATION)
                }
                if (Build.VERSION.SDK_INT >= 33) {
                    add(Manifest.permission.POST_NOTIFICATIONS)
                }
            }.filter {
                ContextCompat.checkSelfPermission(this, it) != PackageManager.PERMISSION_GRANTED
            }.toTypedArray()
            if (needed.isEmpty()) {
                showScanner = true
                ble.startScan()
            } else {
                permissionLauncher.launch(needed)
            }
        }

        fun syncFromDevice() {
            scope.launch {
                refreshing = true
                try {
                    val address = app.prefs.deviceAddressFlow.first()
                        ?: run {
                            requestBlePermissionsAndScan()
                            return@launch
                        }
                    val key = app.secureSettings.getSessionKey()
                        ?: run {
                            statusMessage = "Add your session key in Settings."
                            nav.navigate("settings")
                            return@launch
                        }
                    if (!ble.connect(address)) {
                        statusMessage = "Could not connect. Wake the Pocket and try again."
                        return@launch
                    }
                    val auth = ble.authenticate(key)
                    when (auth) {
                        false -> {
                            statusMessage = "Session key rejected. The Pocket may be paired to another client."
                            return@launch
                        }
                        null -> {
                            statusMessage = "No auth reply — retry."
                            return@launch
                        }
                        true -> Unit
                    }
                    val list = ble.listAllRecordings()
                    for (remote in list) {
                        val existing = app.database.recordings()
                            .findByRemote(address, remote.date, remote.timestamp)
                        if (existing != null) continue
                        val (data, verified) = ble.downloadBle(remote) { _, _ -> }
                        if (data.isEmpty()) continue
                        val rec = app.recordings.saveDownloaded(address, remote, data, verified)
                        if (app.prefs.transcribeOnPhoneFlow.first() && !rec.audioOnly) {
                            app.processing.enqueueTranscribe(rec.id)
                        }
                    }
                    statusMessage = "Sync finished (${list.size} on device)"
                } catch (t: Throwable) {
                    statusMessage = t.message
                } finally {
                    refreshing = false
                }
            }
        }

        if (!onboardingDone) {
            OnboardingScreen(
                onConnectPocket = {
                    scope.launch { app.prefs.setOnboardingDone(true) }
                    requestBlePermissionsAndScan()
                },
                onImportAudio = {
                    scope.launch { app.prefs.setOnboardingDone(true) }
                    pendingImportAfterOnboarding = true
                    importLauncher.launch(arrayOf("audio/*", "audio/mpeg", "audio/wav", "audio/mp4"))
                },
                onSkip = { scope.launch { app.prefs.setOnboardingDone(true) } },
            )
            return
        }

        val backStack by nav.currentBackStackEntryAsState()
        val route = backStack?.destination?.route
        val showBottom = route == "library" || route == "tasks"

        Scaffold(
            bottomBar = {
                if (showBottom) {
                    ColumnBottom(
                        playerVisible = playerState.recordingId != null,
                        playerTitle = playerState.title.orEmpty(),
                        playing = playerState.playing,
                        positionMs = playerState.positionMs,
                        durationMs = playerState.durationMs,
                        onToggle = { app.player.toggle() },
                        onOpenPlayer = {
                            playerState.recordingId?.let { nav.navigate("detail/$it") }
                        },
                        currentRoute = route,
                        onLibrary = { nav.navigate("library") { launchSingleTop = true } },
                        onTasks = { nav.navigate("tasks") { launchSingleTop = true } },
                    )
                }
            },
        ) { padding ->
            Box(Modifier.padding(padding).fillMaxSize()) {
                NavHost(navController = nav, startDestination = "library") {
                    composable("library") {
                        LibraryScreen(
                            recordings = recordings,
                            refreshing = refreshing,
                            deviceConnected = connection is PocketBleClient.ConnectionState.Connected,
                            searchQuery = searchQuery,
                            searchOpen = searchOpen,
                            onSearchOpen = { searchOpen = it; if (!it) searchQuery = "" },
                            onSearchChange = { searchQuery = it },
                            onRefresh = { syncFromDevice() },
                            onOpen = { nav.navigate("detail/$it") },
                            onPlay = { rec ->
                                app.player.play(rec.id, rec.title, rec.filePath)
                            },
                            onImport = {
                                importLauncher.launch(arrayOf("audio/*", "audio/mpeg", "audio/wav", "audio/mp4"))
                            },
                            onConnect = { requestBlePermissionsAndScan() },
                            onSettings = { nav.navigate("settings") },
                            searchResults = searchResults,
                        )
                    }
                    composable("tasks") {
                        TasksScreen(
                            tasks = tasks,
                            onToggle = { task ->
                                scope.launch {
                                    app.recordings.updateTask(
                                        task.copy(done = !task.done, updatedAt = System.currentTimeMillis()),
                                    )
                                }
                            },
                            onOpenSource = { id -> nav.navigate("detail/$id") },
                        )
                    }
                    composable(
                        "detail/{id}",
                        arguments = listOf(navArgument("id") { type = NavType.StringType }),
                    ) { entry ->
                        val id = entry.arguments?.getString("id")!!
                        val rec by app.recordings.observeRecording(id).collectAsState(initial = null)
                        val segments by app.recordings.observeSegments(id).collectAsState(initial = emptyList())
                        val speakers by app.recordings.observeSpeakers(id).collectAsState(initial = emptyList())
                        val notes by app.recordings.observeNotes(id).collectAsState(initial = emptyList())
                        DetailScreen(
                            recording = rec,
                            segments = segments,
                            speakers = speakers,
                            notes = notes,
                            playing = playerState.recordingId == id && playerState.playing,
                            positionMs = if (playerState.recordingId == id) playerState.positionMs else 0,
                            durationMs = rec?.durationMs ?: playerState.durationMs,
                            speed = playerState.speed,
                            onBack = { nav.popBackStack() },
                            onTogglePlay = {
                                val r = rec ?: return@DetailScreen
                                if (playerState.recordingId != r.id) {
                                    app.player.play(r.id, r.title, r.filePath)
                                } else {
                                    app.player.toggle()
                                }
                            },
                            onSeek = { app.player.seekTo(it) },
                            onSkip = { app.player.skipBy(it) },
                            onSpeed = { app.player.setSpeed(it) },
                            onSaveNote = { body ->
                                scope.launch { app.recordings.setPersonalNote(id, body) }
                            },
                            onRenameSpeaker = { sid, label ->
                                scope.launch { app.recordings.renameSpeakerInRecording(id, sid, label) }
                            },
                            onCorrectSegment = { sid, text ->
                                scope.launch { app.recordings.correctSegment(sid, text) }
                            },
                            onExport = {
                                val r = rec ?: return@DetailScreen
                                ExportHelper.shareOriginalAudio(this@MainActivity, r)
                                if (segments.isNotEmpty()) {
                                    ExportHelper.shareText(this@MainActivity, r, segments, speakers)
                                }
                            },
                            onTranscribe = { app.processing.enqueueTranscribe(id) },
                            onAsk = { nav.navigate("ask/$id") },
                        )
                    }
                    composable(
                        "ask/{id}",
                        arguments = listOf(navArgument("id") { type = NavType.StringType }),
                    ) { entry ->
                        val id = entry.arguments?.getString("id")!!
                        AskRoute(id = id, onBack = { nav.popBackStack() }, onSeekSegment = { segId ->
                            scope.launch {
                                val seg = app.database.segments().getById(segId) ?: return@launch
                                val rec = app.recordings.get(seg.recordingId) ?: return@launch
                                app.player.play(rec.id, rec.title, rec.filePath, seg.startMs)
                                nav.navigate("detail/${rec.id}")
                            }
                        })
                    }
                    composable("settings") {
                        SettingsRoute(
                            onBack = { nav.popBackStack() },
                            statusMessage = statusMessage,
                            onPairFresh = {
                                scope.launch {
                                    requestBlePermissionsAndScan()
                                    statusMessage = "Select a reset Pocket, then confirm pairing."
                                }
                            },
                        )
                    }
                }
            }
        }

        if (showScanner) {
            AlertDialog(
                onDismissRequest = {
                    showScanner = false
                    ble.stopScan()
                },
                title = { Text("Connect Pocket") },
                text = {
                    ColumnScan(
                        results = scanResults.map { "${it.name}\n${it.address}" },
                        onPick = { index ->
                            val device = scanResults[index]
                            showScanner = false
                            ble.stopScan()
                            scope.launch {
                                app.prefs.setDevice(device.address, device.name)
                                if (ble.connect(device.address, device.name)) {
                                    statusMessage = "Connected to ${device.name}. Add session key in Settings if needed."
                                } else {
                                    statusMessage = "Connection failed"
                                }
                            }
                        },
                    )
                },
                confirmButton = {
                    TextButton(onClick = { ble.startScan() }) { Text("Scan again") }
                },
                dismissButton = {
                    TextButton(onClick = {
                        showScanner = false
                        ble.stopScan()
                    }) { Text("Close") }
                },
            )
        }

        statusMessage?.let { msg ->
            LaunchedEffect(msg) {
                kotlinx.coroutines.delay(4_000)
                if (statusMessage == msg) statusMessage = null
            }
        }
    }

    @Composable
    private fun AskRoute(id: String, onBack: () -> Unit, onSeekSegment: (String) -> Unit) {
        val scope = rememberCoroutineScope()
        val rec by app.recordings.observeRecording(id).collectAsState(initial = null)
        val segments by app.recordings.observeSegments(id).collectAsState(initial = emptyList())
        var messages by remember { mutableStateOf<List<AskMessage>>(emptyList()) }
        var busy by remember { mutableStateOf(false) }
        var consented by remember { mutableStateOf(false) }
        val client = remember {
            AnthropicClient(
                apiKeyProvider = { app.secureSettings.getAnthropicKey() },
                modelIdProvider = {
                    // blocking read avoided; use default then prefs in send
                    org.pocketlibre.android.BuildConfig.DEFAULT_SONNET_MODEL
                },
            )
        }
        AskScreen(
            recordingTitle = rec?.title.orEmpty(),
            messages = messages,
            busy = busy,
            needsConsent = !consented && app.secureSettings.hasAnthropicKey() && !(rec?.keepLocal ?: false),
            onBack = onBack,
            onConsent = { allowed -> consented = allowed },
            onSend = { question ->
                if (rec?.keepLocal == true) {
                    messages = messages + AskMessage(UUID.randomUUID().toString(), "assistant", "This recording is marked keep-local.")
                    return@AskScreen
                }
                if (!consented) return@AskScreen
                scope.launch {
                    busy = true
                    messages = messages + AskMessage(UUID.randomUUID().toString(), "user", question)
                    val blocks = segments.take(40).map {
                        AnthropicClient.ContextBlock(id, it.id, it.startMs, it.endMs, it.text)
                    }
                    val model = app.prefs.sonnetModelFlow.first()
                    val streamingClient = AnthropicClient(
                        apiKeyProvider = { app.secureSettings.getAnthropicKey() },
                        modelIdProvider = { model },
                    )
                    streamingClient.askStream(question, blocks).collect { ev ->
                        when (ev) {
                            is AnthropicClient.Event.Completed -> {
                                val valid = segments.map { it.id }.toSet()
                                val cites = AnthropicClient.extractCitations(ev.text, valid).map { sid ->
                                    val seg = segments.first { it.id == sid }
                                    Citation(sid, org.pocketlibre.android.util.TimeFormat.duration(seg.startMs))
                                }
                                messages = messages + AskMessage(
                                    UUID.randomUUID().toString(),
                                    "assistant",
                                    ev.text,
                                    cites,
                                )
                            }
                            is AnthropicClient.Event.Error -> {
                                messages = messages + AskMessage(UUID.randomUUID().toString(), "assistant", ev.message)
                            }
                            is AnthropicClient.Event.Delta -> Unit
                        }
                    }
                    busy = false
                }
            },
            onStop = { busy = false },
            onOpenCitation = onSeekSegment,
        )
    }

    @Composable
    private fun SettingsRoute(
        onBack: () -> Unit,
        statusMessage: String?,
        onPairFresh: () -> Unit,
    ) {
        val scope = rememberCoroutineScope()
        val transcribe by app.prefs.transcribeOnPhoneFlow.collectAsState(initial = true)
        val autoSync by app.prefs.autoSyncFlow.collectAsState(initial = true)
        val background by app.prefs.backgroundSyncFlow.collectAsState(initial = false)
        val fast by app.prefs.fastTransferFlow.collectAsState(initial = true)
        val language by app.prefs.languageFlow.collectAsState(initial = "auto")
        val model by app.prefs.sonnetModelFlow.collectAsState(initial = BuildConfig.DEFAULT_SONNET_MODEL)
        val deviceName by app.prefs.deviceNameFlow.collectAsState(initial = null)
        val deviceAddress by app.prefs.deviceAddressFlow.collectAsState(initial = null)
        var localStatus by remember { mutableStateOf(statusMessage) }
        var info by remember { mutableStateOf(org.pocketlibre.android.ble.DeviceInfo()) }
        var showDesktopPairDialog by remember { mutableStateOf(false) }

        LaunchedEffect(deviceAddress) {
            if (connectionConnected() && deviceAddress != null) {
                runCatching { info = ble.readDeviceInfo() }
            }
        }

        SettingsScreen(
            state = SettingsUiState(
                transcribeOnPhone = transcribe,
                autoSync = autoSync,
                backgroundSync = background,
                fastTransfer = fast,
                language = language,
                sonnetModel = model,
                hasApiKey = app.secureSettings.hasAnthropicKey(),
                deviceName = deviceName,
                deviceAddress = deviceAddress,
                hasSessionKey = !app.secureSettings.getSessionKey().isNullOrBlank(),
                battery = info.battery,
                firmware = info.firmware,
                wifiFirmware = info.wifiFirmware,
                storage = if (info.totalMb > 0) "${info.usedMb}/${info.totalMb} MB used" else "unknown",
            ),
            onBack = onBack,
            onTranscribeOnPhone = { scope.launch { app.prefs.setTranscribeOnPhone(it) } },
            onAutoSync = { scope.launch { app.prefs.setAutoSync(it) } },
            onBackgroundSync = { scope.launch { app.prefs.setBackgroundSync(it) } },
            onFastTransfer = { scope.launch { app.prefs.setFastTransfer(it) } },
            onLanguage = { scope.launch { app.prefs.setLanguage(it) } },
            onSonnetModel = { scope.launch { app.prefs.setSonnetModel(it) } },
            onSaveApiKey = { key ->
                app.secureSettings.setAnthropicKey(key)
                localStatus = "API key saved"
            },
            onRemoveApiKey = {
                app.secureSettings.setAnthropicKey(null)
                localStatus = "API key removed"
            },
            onTestApiKey = {
                scope.launch {
                    val modelId = app.prefs.sonnetModelFlow.first()
                    val client = AnthropicClient(
                        apiKeyProvider = { app.secureSettings.getAnthropicKey() },
                        modelIdProvider = { modelId },
                    )
                    localStatus = client.testKey().fold({ it }, { it.message })
                }
            },
            onSaveSessionKey = { key ->
                if (!isValidSessionKey(key)) {
                    localStatus = "Session key must be 16 letters or digits"
                } else {
                    app.secureSettings.setSessionKey(key)
                    localStatus = "Session key saved"
                }
            },
            onRemoveSessionKey = {
                app.secureSettings.setSessionKey(null)
                localStatus = "Session key removed"
            },
            onPairFresh = {
                scope.launch {
                    val address = app.prefs.deviceAddressFlow.first()
                    if (address == null) {
                        onPairFresh()
                        return@launch
                    }
                    val key = generateSessionKey()
                    if (!ble.connect(address)) {
                        localStatus = "Connect to a reset Pocket first"
                        return@launch
                    }
                    when (ble.authenticate(key)) {
                        true -> {
                            app.secureSettings.setSessionKey(key)
                            localStatus = "Paired. Key stored on this phone only."
                            ble.disconnect()
                            kotlinx.coroutines.delay(1500)
                            ble.connect(address)
                            ble.authenticate(key)
                        }
                        false -> localStatus = "Device refused the key — it may already be bound."
                        null -> localStatus = "No reply while pairing"
                    }
                }
            },
            onUnpairDevice = {
                scope.launch {
                    app.prefs.setDevice(null, null)
                    ble.disconnect()
                    localStatus = "Device forgotten (recorder unchanged)"
                }
            },
            onDesktopSync = {
                showDesktopPairDialog = true
            },
            statusMessage = localStatus,
        )

        if (showDesktopPairDialog) {
            var draft by remember { mutableStateOf("") }
            AlertDialog(
                onDismissRequest = { showDesktopPairDialog = false },
                title = { Text("Desktop pairing") },
                text = {
                    Column {
                        Text(
                            "Paste the JSON from the Mac browser after Enable pairing.",
                            style = MaterialTheme.typography.bodyLarge,
                        )
                        OutlinedTextField(
                            value = draft,
                            onValueChange = { draft = it },
                            modifier = Modifier.fillMaxWidth().padding(top = 8.dp),
                            placeholder = { Text("{\"endpoint\":…}") },
                        )
                    }
                },
                confirmButton = {
                    TextButton(onClick = {
                        scope.launch {
                            showDesktopPairDialog = false
                            val client = org.pocketlibre.android.sync.DesktopSyncClient(app.secureSettings)
                            runCatching {
                                val payload = client.parsePairingJson(draft)
                                client.pair(payload).getOrThrow()
                            }.onSuccess {
                                localStatus = "Paired with desktop"
                                app.prefs.setDesktopSyncEnabled(true)
                            }.onFailure {
                                localStatus = it.message ?: "Pairing failed"
                            }
                        }
                    }) { Text("Pair") }
                },
                dismissButton = {
                    TextButton(onClick = { showDesktopPairDialog = false }) { Text("Cancel") }
                },
            )
        }
    }

    private fun connectionConnected(): Boolean =
        ble.connection.value is PocketBleClient.ConnectionState.Connected
}

@Composable
private fun ColumnBottom(
    playerVisible: Boolean,
    playerTitle: String,
    playing: Boolean,
    positionMs: Long,
    durationMs: Long,
    onToggle: () -> Unit,
    onOpenPlayer: () -> Unit,
    currentRoute: String?,
    onLibrary: () -> Unit,
    onTasks: () -> Unit,
) {
    androidx.compose.foundation.layout.Column {
        if (playerVisible) {
            MiniPlayerBar(
                title = playerTitle,
                playing = playing,
                positionMs = positionMs,
                durationMs = durationMs,
                onToggle = onToggle,
                onOpen = onOpenPlayer,
            )
        }
        NavigationBar {
            NavigationBarItem(
                selected = currentRoute == "library",
                onClick = onLibrary,
                icon = { Icon(Icons.Default.LibraryBooks, contentDescription = null) },
                label = { Text("Library") },
            )
            NavigationBarItem(
                selected = currentRoute == "tasks",
                onClick = onTasks,
                icon = { Icon(Icons.Default.TaskAlt, contentDescription = null) },
                label = { Text("Tasks") },
            )
        }
    }
}

@Composable
private fun ColumnScan(results: List<String>, onPick: (Int) -> Unit) {
    androidx.compose.foundation.layout.Column {
        if (results.isEmpty()) {
            Text("Scanning for PKT01… Wake the recorder if it doesn’t appear.")
        } else {
            results.forEachIndexed { index, line ->
                TextButton(onClick = { onPick(index) }) {
                    Text(line)
                }
            }
        }
    }
}
