package org.pocketlibre.android.ui.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier.modifier
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import org.pocketlibre.android.ui.components.Hairline

data class SettingsUiState(
    val transcribeOnPhone: Boolean = true,
    val autoSync: Boolean = true,
    val backgroundSync: Boolean = false,
    val fastTransfer: Boolean = true,
    val language: String = "auto",
    val sonnetModel: String = "",
    val hasApiKey: Boolean = false,
    val deviceName: String? = null,
    val deviceAddress: String? = null,
    val hasSessionKey: Boolean = false,
    val battery: Int = -1,
    val firmware: String = "unknown",
    val wifiFirmware: String = "unknown",
    val storage: String = "unknown",
)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SettingsScreen(
    state: SettingsUiState,
    onBack: () -> Unit,
    onTranscribeOnPhone: (Boolean) -> Unit,
    onAutoSync: (Boolean) -> Unit,
    onBackgroundSync: (Boolean) -> Unit,
    onFastTransfer: (Boolean) -> Unit,
    onLanguage: (String) -> Unit,
    onSonnetModel: (String) -> Unit,
    onSaveApiKey: (String) -> Unit,
    onRemoveApiKey: () -> Unit,
    onTestApiKey: () -> Unit,
    onSaveSessionKey: (String) -> Unit,
    onRemoveSessionKey: () -> Unit,
    onPairFresh: () -> Unit,
    onUnpairDevice: () -> Unit,
    onDesktopSync: () -> Unit,
    statusMessage: String? = null,
) {
    var apiKeyDraft by remember { mutableStateOf("") }
    var sessionDraft by remember { mutableStateOf("") }
    var modelDraft by remember(state.sonnetModel) { mutableStateOf(state.sonnetModel) }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Settings", style = MaterialTheme.typography.headlineMedium) },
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
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            SectionTitle("Processing")
            SettingSwitch("Transcribe on phone", state.transcribeOnPhone, onTranscribeOnPhone)
            Text(
                "Language for local transcription (multilingual Small model)",
                style = MaterialTheme.typography.bodyLarge,
            )
            Text(
                "Auto detects the spoken language. Prefer German, Italian, or English when you know it — accuracy is better than guessing.",
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            RowLang(state.language, onLanguage)
            Hairline()

            SectionTitle("Pocket")
            Text(
                state.deviceName ?: "No device paired",
                style = MaterialTheme.typography.bodyLarge,
            )
            if (state.deviceAddress != null) {
                Text(state.deviceAddress, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Text(
                    "Battery ${if (state.battery >= 0) "${state.battery}%" else "unknown"} · FW ${state.firmware} · Wi-Fi ${state.wifiFirmware}",
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Text("Storage ${state.storage}", style = MaterialTheme.typography.labelMedium)
            }
            SettingSwitch("Prefer fast transfer (Wi-Fi)", state.fastTransfer, onFastTransfer)
            SettingSwitch("Sync when app opens", state.autoSync, onAutoSync)
            SettingSwitch("Allow background sync", state.backgroundSync, onBackgroundSync)
            OutlinedTextField(
                value = sessionDraft,
                onValueChange = { sessionDraft = it },
                label = { Text(if (state.hasSessionKey) "Replace session key" else "Session key") },
                visualTransformation = PasswordVisualTransformation(),
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                modifier = Modifier.fillMaxWidth(),
                singleLine = true,
            )
            TextButton(onClick = { onSaveSessionKey(sessionDraft); sessionDraft = "" }) {
                Text("Save session key")
            }
            if (state.hasSessionKey) {
                TextButton(onClick = onRemoveSessionKey) { Text("Remove session key") }
            }
            TextButton(onClick = onPairFresh) { Text("Pair a reset Pocket…") }
            if (state.deviceAddress != null) {
                TextButton(onClick = onUnpairDevice) { Text("Forget device") }
            }
            Hairline()

            SectionTitle("AI (optional)")
            Text(
                "Your key stays encrypted on this phone. Connecting a key never starts uploads. Each cloud Ask asks first.",
                style = MaterialTheme.typography.bodyLarge,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            OutlinedTextField(
                value = apiKeyDraft,
                onValueChange = { apiKeyDraft = it },
                label = { Text(if (state.hasApiKey) "Replace API key" else "Anthropic API key") },
                visualTransformation = PasswordVisualTransformation(),
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                modifier = Modifier.fillMaxWidth(),
                singleLine = true,
            )
            TextButton(onClick = { onSaveApiKey(apiKeyDraft); apiKeyDraft = "" }) { Text("Save key") }
            if (state.hasApiKey) {
                TextButton(onClick = onTestApiKey) { Text("Test key") }
                TextButton(onClick = onRemoveApiKey) { Text("Remove key") }
            }
            OutlinedTextField(
                value = modelDraft,
                onValueChange = { modelDraft = it },
                label = { Text("Sonnet model ID") },
                modifier = Modifier.fillMaxWidth(),
                singleLine = true,
            )
            TextButton(onClick = { onSonnetModel(modelDraft) }) { Text("Save model ID") }
            Hairline()

            SectionTitle("Desktop sync")
            Text(
                "Pair a 2014 Intel Mac (or any Mac) on your LAN to mirror notes. Audio is opt-in. No cloud account.",
                style = MaterialTheme.typography.bodyLarge,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Text(
                "On the Mac: companion/install-mac.sh then companion/run-mac.sh — see companion/PAIRING.md",
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            TextButton(onClick = onDesktopSync) { Text("Paste pairing JSON…") }
            Hairline()

            SectionTitle("About")
            Text(
                "Pocket Libre for Android · offline-first\nUninstalling removes unexported local files.",
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            if (statusMessage != null) {
                Text(statusMessage, color = MaterialTheme.colorScheme.tertiary)
            }
        }
    }
}

@Composable
private fun SectionTitle(text: String) {
    Text(text, style = MaterialTheme.typography.titleLarge, color = MaterialTheme.colorScheme.primary)
}

@Composable
private fun SettingSwitch(label: String, checked: Boolean, onChange: (Boolean) -> Unit) {
    androidx.compose.foundation.layout.Row(
        Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        Text(label, style = MaterialTheme.typography.bodyLarge, modifier = Modifier.weight(1f).padding(end = 12.dp))
        Switch(checked = checked, onCheckedChange = onChange)
    }
}

@Composable
private fun RowLang(current: String, onLanguage: (String) -> Unit) {
    // Priority order shown to the user: Auto, then DE / IT / EN
    val options = listOf(
        "auto" to "Auto",
        "de" to "Deutsch",
        "it" to "Italiano",
        "en" to "English",
    )
    androidx.compose.foundation.layout.Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
        for ((code, label) in options) {
            TextButton(onClick = { onLanguage(code) }) {
                Text(if (code == current) "· $label" else label)
            }
        }
    }
}
