package org.pocketlibre.android.ui.settings

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import org.pocketlibre.android.data.ModelChoice
import org.pocketlibre.android.data.Settings
import org.pocketlibre.android.ui.common.ButtonColumn
import org.pocketlibre.android.ui.common.ChoiceRow
import org.pocketlibre.android.ui.common.LineField
import org.pocketlibre.android.ui.common.LinkRow
import org.pocketlibre.android.ui.common.Notice
import org.pocketlibre.android.ui.common.PochetteMark
import org.pocketlibre.android.ui.common.ToolButton
import org.pocketlibre.android.ui.common.Tag
import org.pocketlibre.android.ui.common.NewTag
import org.pocketlibre.android.ui.common.Icons
import org.pocketlibre.android.ui.common.PrimaryButton
import org.pocketlibre.android.ui.common.QuietButton
import org.pocketlibre.android.ui.common.ScreenTitle
import org.pocketlibre.android.ui.common.SectionLabel
import org.pocketlibre.android.ui.common.Sheet
import org.pocketlibre.android.ui.common.ToggleRow
import org.pocketlibre.android.ui.common.TopBar
import org.pocketlibre.android.ui.common.Words
import org.pocketlibre.android.ui.theme.Pocket
import org.pocketlibre.android.ui.theme.Type
import org.pocketlibre.core.ai.AnthropicClient

@Immutable
data class SettingsView(
    val settings: Settings = Settings(),
    val recorder: String? = null,
    val mac: String? = null,
    val hasOwnModel: Boolean = false,
    val importingModel: Boolean = false,
    val used: String = "",
    val version: String = "",
    val checkingKey: Boolean = false,
    /** The outcome of the last check: whether it worked, and what to say. */
    val keyResult: Pair<Boolean, String>? = null,
    val tags: List<Tag> = emptyList(),
    /** When the app last came to grief, in words, if it ever did. */
    val crashed: String? = null,
)

interface SettingsActions {
    fun back() {}
    fun change(change: (Settings) -> Settings) {}
    fun recorder() {}
    fun mac() {}
    fun claude() {}
    fun licences() {}
    fun addTag(name: String) {}
    fun deleteTag(tag: Tag) {}
    fun importModel() {}
    fun saveKey(key: String) {}
    fun checkKey() {}
    fun removeKey() {}
    fun console() {}
    fun copyCrashLog() {}
}

private fun ModelChoice.title() = when (this) {
    ModelChoice.BUILT_IN -> "Built in"
    ModelChoice.OWN -> "Your own model"
}

@Composable
fun SettingsScreen(state: SettingsView, actions: SettingsActions) {
    val c = Pocket.colors
    val s = state.settings
    var language by remember { mutableStateOf(false) }
    var model by remember { mutableStateOf(false) }
    Column(Modifier.fillMaxSize()) {
        TopBar(actions::back)
        Column(Modifier.verticalScroll(rememberScrollState()).navigationBarsPadding().imePadding()) {
            ScreenTitle("Settings")
            SectionLabel("Connections")
            LinkRow("Your Pocket", actions::recorder, value = state.recorder ?: "Not connected")
            LinkRow("Your Mac", actions::mac, value = state.mac ?: "Not connected")
            LinkRow("Claude", actions::claude, value = if (s.hasAiKey) "On" else "Off")
            SectionLabel("Transcripts")
            ToggleRow("Transcribe new recordings", s.transcribe, { on -> actions.change { it.copy(transcribe = on) } }, detail = "Happens on this phone, without internet")
            ToggleRow("Tell speakers apart", s.speakers, { on -> actions.change { it.copy(speakers = on) } }, detail = "Voices are compared within one recording and not remembered")
            LinkRow("Language", { language = true }, value = Words.language(s.language))
            LinkRow("Speech model", { model = true }, value = s.model.title())
            SectionLabel("Tags")
            state.tags.forEach { t ->
                Row(Modifier.fillMaxWidth().padding(start = Pocket.margin, end = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text(t.name, Modifier.weight(1f), style = Type.title.copy(fontWeight = FontWeight.Normal), color = c.ink)
                    ToolButton(Icons.Close, "Delete the tag ${t.name}", { actions.deleteTag(t) }, tint = c.quiet)
                }
            }
            NewTag(actions::addTag, Modifier.padding(horizontal = Pocket.margin))
            SectionLabel("About")
            Row(Modifier.padding(horizontal = Pocket.margin, vertical = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                PochetteMark(44.dp)
                Column(Modifier.padding(start = 16.dp)) {
                    Text("Pochette", style = Type.title, color = c.ink)
                    Text("Version ${state.version}", style = Type.meta, color = c.quiet)
                }
            }
            LinkRow("Open-source licences", actions::licences)
            if (state.crashed != null) LinkRow("Copy last crash log", actions::copyCrashLog, detail = "${state.crashed}. It stays on this phone until you paste it somewhere", chevron = false)
            Text(
                "${state.used}\n\nEverything is stored in this app only, and isn't part of Android's backup. If you uninstall it, your recordings are gone. Export what you want to keep, or connect your Mac.\n\nNot made or endorsed by the maker of Pocket.",
                Modifier.padding(horizontal = Pocket.margin, vertical = 12.dp), style = Type.meta, color = c.quiet,
            )
            Spacer(Modifier.height(24.dp))
        }
    }
    if (language) Sheet({ language = false }, "Language") { LanguageChoice(s.language) { v -> actions.change { it.copy(language = v) }; language = false } }
    if (model) Sheet({ model = false }, "Speech model") {
        ModelSheet(state, { v -> actions.change { it.copy(model = v) }; model = false }, actions::importModel)
    }
}

@Composable
fun LanguageChoice(current: String, onChoose: (String) -> Unit) {
    Words.languages.forEach { (code, name) -> ChoiceRow(name, current == code, { onChoose(code) }, if (code.isEmpty()) "Best if your recordings are in different languages" else null) }
    Text("If a transcript came out in the wrong language, choose it here and transcribe again.", Modifier.padding(horizontal = Pocket.margin, vertical = 12.dp), style = Type.meta, color = Pocket.colors.quiet)
}

@Composable
fun ModelSheet(state: SettingsView, onChoose: (ModelChoice) -> Unit, onImport: () -> Unit) {
    val c = Pocket.colors
    val m = state.settings.model
    Column {
        ChoiceRow(ModelChoice.BUILT_IN.title(), m == ModelChoice.BUILT_IN, { onChoose(ModelChoice.BUILT_IN) }, "Whisper Large v3 Turbo. Strong in German, Italian and English")
        if (state.hasOwnModel) ChoiceRow(ModelChoice.OWN.title(), m == ModelChoice.OWN, { onChoose(ModelChoice.OWN) }, "From a file you added")
        LinkRow(if (state.hasOwnModel) "Replace your own model" else "Add your own model", onImport, detail = if (state.importingModel) "Copying…" else "For experts: a Whisper model in ggml format", chevron = false, color = c.action)
    }
}

@Composable
fun ClaudeScreen(state: SettingsView, actions: SettingsActions) {
    val c = Pocket.colors
    // Not saveable on purpose: a key doesn't belong in the saved screen state.
    var key by remember { mutableStateOf("") }
    var replacing by remember { mutableStateOf(false) }
    var choosing by remember { mutableStateOf(false) }
    val has = state.settings.hasAiKey
    Column(Modifier.fillMaxSize().imePadding()) {
        TopBar(actions::back)
        Column(Modifier.verticalScroll(rememberScrollState()).navigationBarsPadding()) {
            ScreenTitle("Claude")
            Text(
                "Ask questions about a recording, or get a summary. Only when you ask, and only the transcript of what you chose, never the audio. Anthropic bills your own account, usually a few cents each time.",
                Modifier.padding(horizontal = Pocket.margin).padding(top = 8.dp), style = Type.body, color = c.ink,
            )
            if (!has) {
                SectionLabel("How to get a key")
                listOf("Open console.anthropic.com and sign in.", "Add a little credit under Billing. Five dollars last a long time.", "Under API keys, create a key and copy it.", "Paste it here.").forEachIndexed { i, t ->
                    Row(Modifier.padding(horizontal = Pocket.margin, vertical = 6.dp)) {
                        Text("${i + 1}", Modifier.padding(end = 14.dp), style = Type.title, color = c.action)
                        Text(t, style = Type.body, color = c.ink)
                    }
                }
                QuietButton("Open console.anthropic.com", actions::console, Modifier.padding(start = 8.dp))
                KeyField(key, { key = it }) { actions.saveKey(key); key = "" }
                Text("The key is encrypted on this phone. It's never shown again, exported, or sent to your Mac.", Modifier.padding(horizontal = Pocket.margin, vertical = 12.dp), style = Type.meta, color = c.quiet)
            } else {
                SectionLabel("Your key")
                LinkRow("Check that it works", actions::checkKey, detail = if (state.checkingKey) "Asking Anthropic…" else "Free. Sends nothing of yours.", chevron = false)
                state.keyResult?.let { (ok, text) -> Notice(text, Modifier.padding(horizontal = Pocket.margin, vertical = 8.dp), attention = !ok) }
                LinkRow("Replace key", { replacing = true }, chevron = false)
                LinkRow("Remove key", actions::removeKey, color = c.danger, chevron = false)
                SectionLabel("Model")
                LinkRow(state.settings.aiModel, { choosing = true }, detail = if (state.settings.aiModel == AnthropicClient.DEFAULT_MODEL) "Recommended" else "Chosen by you")
                Text(
                    "Single recordings can be kept away from Claude for good: open one, then More, then “Never send to Claude”.",
                    Modifier.padding(horizontal = Pocket.margin, vertical = 12.dp), style = Type.meta, color = c.quiet,
                )
            }
            Spacer(Modifier.height(24.dp))
        }
    }
    if (replacing) Sheet({ replacing = false; key = "" }, "Replace key") { KeyField(key, { key = it }) { actions.saveKey(key); key = ""; replacing = false } }
    if (choosing) Sheet({ choosing = false }, "Model") { ModelField(state.settings.aiModel) { id -> actions.change { it.copy(aiModel = id) }; choosing = false } }
}

@Composable
private fun KeyField(key: String, onChange: (String) -> Unit, onSave: () -> Unit) {
    LineField(
        key, { onChange(it.trim()) }, Modifier.padding(horizontal = Pocket.margin), "Paste your key", "Anthropic key", transformation = PasswordVisualTransformation(),
        options = KeyboardOptions(autoCorrectEnabled = false, keyboardType = KeyboardType.Password, imeAction = ImeAction.Done),
        actions = KeyboardActions(onDone = { if (key.isNotBlank()) onSave() }),
    )
    ButtonColumn(Modifier.padding(top = 20.dp)) { PrimaryButton("Save", onSave, Modifier.fillMaxWidth(), enabled = key.isNotBlank()) }
}

@Composable
private fun ModelField(current: String, onSave: (String) -> Unit) {
    var id by remember { mutableStateOf(current) }
    Column {
        Text("Leave this as it is, unless Anthropic has a newer Sonnet model you'd like to use.", Modifier.padding(horizontal = Pocket.margin), style = Type.body, color = Pocket.colors.quiet)
        LineField(id, { id = it.trim() }, Modifier.padding(horizontal = Pocket.margin), AnthropicClient.DEFAULT_MODEL, "Model name", options = KeyboardOptions(autoCorrectEnabled = false, imeAction = ImeAction.Done))
        ButtonColumn(Modifier.padding(top = 20.dp)) {
            PrimaryButton("Save", { onSave(id.ifBlank { AnthropicClient.DEFAULT_MODEL }) }, Modifier.fillMaxWidth())
            if (current != AnthropicClient.DEFAULT_MODEL) QuietButton("Use the recommended one", { onSave(AnthropicClient.DEFAULT_MODEL) }, Modifier.fillMaxWidth())
        }
    }
}

@Composable
fun LicencesScreen(items: List<Pair<String, String>>, open: String?, text: String?, onOpen: (String) -> Unit, onBack: () -> Unit) {
    val c = Pocket.colors
    Column(Modifier.fillMaxSize()) {
        TopBar(onBack)
        androidx.compose.foundation.lazy.LazyColumn(contentPadding = androidx.compose.foundation.layout.PaddingValues(bottom = 32.dp)) {
            item { ScreenTitle(open ?: "Licences", Modifier.padding(bottom = 12.dp)) }
            if (open == null) items(items.size) { i -> LinkRow(items[i].first, { onOpen(items[i].first) }, detail = items[i].second) }
            else {
                val paragraphs = text.orEmpty().split("\n\n")
                items(paragraphs.size) { i -> Text(paragraphs[i], Modifier.padding(horizontal = Pocket.margin, vertical = 6.dp), style = Type.meta, color = c.ink) }
            }
        }
    }
}
