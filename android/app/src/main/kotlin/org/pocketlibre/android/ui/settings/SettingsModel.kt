package org.pocketlibre.android.ui.settings

import android.net.Uri
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.pocketlibre.android.BuildConfig
import org.pocketlibre.android.CrashLog
import org.pocketlibre.android.Graph
import org.pocketlibre.android.ai.Assistant
import org.pocketlibre.android.data.ImportException
import org.pocketlibre.android.data.ModelChoice
import org.pocketlibre.android.data.Settings
import org.pocketlibre.android.desktop.MacState
import org.pocketlibre.android.ui.common.Tag
import org.pocketlibre.android.ui.common.Words
import org.pocketlibre.core.ai.AiException
import org.pocketlibre.core.sync.HubException
import org.pocketlibre.core.sync.PairingInvite
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder

private data class Local(val importing: Boolean = false, val checking: Boolean = false, val result: Pair<Boolean, String>? = null)

class SettingsModel(private val graph: Graph) : ViewModel() {
    private val local = MutableStateFlow(Local())

    private val view = combine(graph.prefs.settings, graph.library.dao.recorderFlow(), graph.library.recordings(), local, graph.library.dao.tags()) { s, recorder, recordings, l, tags ->
        SettingsView(
            s, recorder?.takeIf { it.confirmed }?.let { it.name.ifBlank { "Connected" } }, s.hubName, graph.ownModel.exists(), l.importing,
            "${Words.count(recordings.size, "recording")}, ${Words.size(recordings.sumOf { it.sizeBytes })} of audio on this phone.",
            BuildConfig.VERSION_NAME, l.checking, l.result, tags.map { Tag(it.id, it.name) },
        )
    }
    val state: StateFlow<SettingsView> = combine(view, CrashLog.last) { v, crash -> v.copy(crashed = crash?.let(Words::full)) }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), SettingsView(graph.prefs.settings.value))

    fun change(change: (Settings) -> Settings) = graph.prefs.update(change)

    fun addTag(name: String) { graph.scope.launch { graph.library.addTag(name) } }

    fun deleteTag(tag: Tag) {
        graph.scope.launch {
            val row = graph.library.dao.allTags().firstOrNull { it.id == tag.id } ?: return@launch
            val tagged = graph.library.deleteTag(tag.id)
            graph.say("“${tag.name}” deleted. Your recordings are unchanged.", "Undo") { graph.library.restoreTag(row, tagged) }
        }
    }

    fun saveKey(key: String) { graph.prefs.setAiKey(key.trim()); local.update { it.copy(result = null) }; checkKey() }
    fun removeKey() { graph.prefs.setAiKey(null); local.update { it.copy(result = null) } }

    fun checkKey() {
        if (local.value.checking) return
        local.update { it.copy(checking = true, result = null) }
        viewModelScope.launch {
            val result = try {
                graph.assistant.check()
                true to "Your key works."
            } catch (e: AiException) {
                false to Assistant.explain(e)
            }
            local.update { it.copy(checking = false, result = result) }
        }
    }

    fun importModel(uri: Uri) {
        local.update { it.copy(importing = true) }
        graph.scope.launch(Dispatchers.IO) {
            val part = File(graph.ownModel.path + ".part")
            try {
                (graph.context.contentResolver.openInputStream(uri) ?: throw ImportException("This file can't be opened.")).use { graph.files.copy(it, part, MAX_MODEL) }
                checkModel(part)
                graph.ownModel.delete()
                if (!part.renameTo(graph.ownModel)) throw ImportException("The model couldn't be stored.")
                graph.prefs.update { it.copy(model = ModelChoice.OWN) }
                graph.say("Your model is used from the next transcript on")
            } catch (e: ImportException) {
                graph.say(e.message!!)
            } catch (_: java.io.IOException) {
                graph.say("This file can't be opened.")
            } catch (_: SecurityException) {
                graph.say("Android didn't allow opening this file.")
            } finally {
                part.delete()
                local.update { it.copy(importing = false) }
            }
        }
    }

    companion object {
        private const val MAX_MODEL = 4_000_000_000L

        /** A Whisper model starts with a magic number and its vocabulary size, which tells English-only ones apart. */
        fun checkModel(file: File) {
            val head = ByteArray(8)
            val n = file.inputStream().use { it.read(head) }
            val b = ByteBuffer.wrap(head).order(ByteOrder.LITTLE_ENDIAN)
            if (n < 8 || b.getInt(0) != 0x67676d6c) throw ImportException("This isn't a Whisper model in ggml format.")
            if (b.getInt(4) < 51_865) throw ImportException("This model only knows English. Choose one without “.en” in its name.")
        }
    }
}

class MacModel(private val graph: Graph) : ViewModel() {
    private data class Pairing(val step: MacStep? = null, val problem: String? = null)
    private val pairing = MutableStateFlow(Pairing())
    private var job: Job? = null

    val state: StateFlow<MacView> = combine(graph.desktop.status, graph.desktop.pending, graph.prefs.settings, graph.library.sync.conflicts(), pairing) { mac, pending, s, conflicts, p ->
        val paired = s.hubName != null
        val seen = if (s.hubLastSync > 0) "Last synced ${Words.ago(s.hubLastSync)}" else "Not synced yet"
        MacView(
            step = p.step ?: if (paired) MacStep.PAIRED else MacStep.INTRO, state = mac.state, name = s.hubName.orEmpty(),
            status = when {
                mac.state == MacState.CONNECTED && mac.sendingAudio != null -> "Connected. Copying audio…"
                mac.state == MacState.CONNECTED && pending == 0 -> "Connected. Everything is up to date"
                mac.state == MacState.CONNECTED -> "Connected"
                else -> "Your Mac isn't reachable right now. $seen"
            },
            pending = pending, audio = s.syncAudio, conflicts = conflicts.size,
            problem = p.problem ?: if (mac.state == MacState.REVOKED && !paired) "Your Mac ended the connection. Scan a new code to connect again." else mac.problem?.takeIf { paired },
            llm = mac.llm, auto = s.macAuto, queued = s.macQueue.size,
        )
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), MacView())

    val conflicts = graph.library.sync.conflicts()

    fun go(step: MacStep?) { pairing.value = Pairing(step) }

    /** True when there was a step to go back to. */
    fun back(): Boolean {
        val was = pairing.value.step ?: return false
        if (was == MacStep.WAITING) job?.cancel()
        go(null)
        return true
    }

    fun scanned(text: String): Boolean {
        val invite = PairingInvite.parse(text) ?: return false
        if (job?.isActive != true) pair(invite, MacStep.INTRO)
        return true
    }

    fun typed(address: String, code: String) {
        val invite = PairingInvite.manual(address, code)
        if (invite == null) pairing.value = Pairing(MacStep.TYPE, "The address looks like 192.168.1.20:8790, and the code has 12 letters and digits.") else pair(invite, MacStep.TYPE)
    }

    private fun pair(invite: PairingInvite, back: MacStep) {
        job = viewModelScope.launch {
            try {
                pairing.value = Pairing(MacStep.WAITING)
                graph.desktop.pair(invite) {}
                pairing.value = Pairing()
            } catch (e: HubException) {
                pairing.value = Pairing(back, explain(e))
            }
        }
    }

    private fun explain(e: HubException) = when (e.kind) {
        HubException.Kind.UNREACHABLE -> "Your Mac didn't answer. Are both on the same WiFi? If the Mac asked whether Python may accept connections, choose Allow."
        HubException.Kind.CODE_REJECTED, HubException.Kind.UNAUTHORIZED -> "This code is used up or too old. Click “Connect a phone” on your Mac again."
        HubException.Kind.DECLINED -> "The connection was declined on the Mac."
        HubException.Kind.WRONG_CERTIFICATE -> "Something else answered in place of your Mac, so nothing was sent. Check the code and try again."
        HubException.Kind.PROTOCOL -> "Phone and Mac don't understand each other. Update both, then try again."
    }

    fun setAudio(on: Boolean) = graph.desktop.setAudio(on)
    fun setAuto(on: Boolean) = graph.prefs.update { it.copy(macAuto = on) }
    fun unpair() { graph.scope.launch { graph.desktop.unpair() } }
    fun resolve(c: org.pocketlibre.android.data.ConflictRow, value: String?) { graph.scope.launch { graph.library.resolveConflict(c, value) } }
    fun dismiss() = pairing.update { it.copy(problem = null) }
    suspend fun size() = withContext(Dispatchers.IO) { Words.size(graph.library.dao.allRecordings().sumOf { it.sizeBytes }) }
}
