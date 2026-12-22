package org.pocketlibre.android.data.prefs

import android.content.Context
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map

private val Context.dataStore by preferencesDataStore("pocket_libre_prefs")

class PreferencesRepository(private val context: Context) {
    private val onboardingDone = booleanPreferencesKey("onboarding_done")
    private val transcribeOnPhone = booleanPreferencesKey("transcribe_on_phone")
    private val autoSync = booleanPreferencesKey("auto_sync")
    private val backgroundSync = booleanPreferencesKey("background_sync")
    private val language = stringPreferencesKey("language")
    private val sonnetModel = stringPreferencesKey("sonnet_model")
    private val deviceAddress = stringPreferencesKey("device_address")
    private val deviceName = stringPreferencesKey("device_name")
    private val fastTransfer = booleanPreferencesKey("fast_transfer")
    private val desktopSyncEnabled = booleanPreferencesKey("desktop_sync_enabled")

    val onboardingDoneFlow: Flow<Boolean> = context.dataStore.data.map { it[onboardingDone] ?: false }
    val transcribeOnPhoneFlow: Flow<Boolean> = context.dataStore.data.map { it[transcribeOnPhone] ?: true }
    val autoSyncFlow: Flow<Boolean> = context.dataStore.data.map { it[autoSync] ?: true }
    val backgroundSyncFlow: Flow<Boolean> = context.dataStore.data.map { it[backgroundSync] ?: false }
    val languageFlow: Flow<String> = context.dataStore.data.map { it[language] ?: "auto" }
    val sonnetModelFlow: Flow<String> = context.dataStore.data.map {
        it[sonnetModel] ?: org.pocketlibre.android.BuildConfig.DEFAULT_SONNET_MODEL
    }
    val deviceAddressFlow: Flow<String?> = context.dataStore.data.map { it[deviceAddress] }
    val deviceNameFlow: Flow<String?> = context.dataStore.data.map { it[deviceName] }
    val fastTransferFlow: Flow<Boolean> = context.dataStore.data.map { it[fastTransfer] ?: true }
    val desktopSyncEnabledFlow: Flow<Boolean> = context.dataStore.data.map { it[desktopSyncEnabled] ?: false }

    suspend fun setOnboardingDone(done: Boolean) {
        context.dataStore.edit { it[onboardingDone] = done }
    }

    suspend fun setTranscribeOnPhone(value: Boolean) {
        context.dataStore.edit { it[transcribeOnPhone] = value }
    }

    suspend fun setAutoSync(value: Boolean) {
        context.dataStore.edit { it[autoSync] = value }
    }

    suspend fun setBackgroundSync(value: Boolean) {
        context.dataStore.edit { it[backgroundSync] = value }
    }

    suspend fun setLanguage(value: String) {
        context.dataStore.edit { it[language] = value }
    }

    suspend fun setSonnetModel(value: String) {
        context.dataStore.edit { it[sonnetModel] = value }
    }

    suspend fun setDevice(address: String?, name: String?) {
        context.dataStore.edit {
            if (address == null) it.remove(deviceAddress) else it[deviceAddress] = address
            if (name == null) it.remove(deviceName) else it[deviceName] = name
        }
    }

    suspend fun setFastTransfer(value: Boolean) {
        context.dataStore.edit { it[fastTransfer] = value }
    }

    suspend fun setDesktopSyncEnabled(value: Boolean) {
        context.dataStore.edit { it[desktopSyncEnabled] = value }
    }
}
