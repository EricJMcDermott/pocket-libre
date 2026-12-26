package org.pocketlibre.android.data

import android.content.Context
import android.content.SharedPreferences
import androidx.core.content.edit
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.pocketlibre.core.ai.AnthropicClient
import org.pocketlibre.core.sync.HubLink
import java.util.UUID

/** Up to 1.0.1 there were two bundled models; either now means the one there is. */
enum class ModelChoice { BUILT_IN, OWN }

data class Settings(
    val welcomed: Boolean = false,
    val transcribe: Boolean = true,
    val speakers: Boolean = true,
    /** Language tag, or empty to detect it. */
    val language: String = "",
    val model: ModelChoice = ModelChoice.BUILT_IN,
    val fetchOnOpen: Boolean = true,
    val fetchInBackground: Boolean = false,
    val aiModel: String = AnthropicClient.DEFAULT_MODEL,
    val hasAiKey: Boolean = false,
    val syncAudio: Boolean = false,
    /** Every new transcript is summarised on the Mac without being asked. */
    val macAuto: Boolean = false,
    /** Recordings that are still to be summarised that way, oldest first. */
    val macQueue: List<String> = emptyList(),
    val hubName: String? = null,
    val hubHosts: List<String> = emptyList(),
    val hubLastSync: Long = 0,
)

/** Settings and the few secrets that belong with them. Everything here is excluded from cloud backup. */
class Prefs(context: Context, private val vault: Vault) {
    private val store: SharedPreferences = context.getSharedPreferences("settings", Context.MODE_PRIVATE)
    private val state = MutableStateFlow(read())
    val settings: StateFlow<Settings> = state.asStateFlow()

    val deviceId: String = store.getString("deviceId", null) ?: UUID.randomUUID().toString().also { id -> store.edit { putString("deviceId", id) } }

    private companion object {
        /** Up to 1.0.1 the default was stored as if it had been chosen. */
        const val OLD_DEFAULT = "claude-sonnet-5-5"
    }

    private fun read() = Settings(
        welcomed = store.getBoolean("welcomed", false),
        transcribe = store.getBoolean("transcribe", true),
        speakers = store.getBoolean("speakers", true),
        language = store.getString("language", "").orEmpty(),
        model = runCatching { ModelChoice.valueOf(store.getString("model", "").orEmpty()) }.getOrDefault(ModelChoice.BUILT_IN),
        fetchOnOpen = store.getBoolean("fetchOnOpen", true),
        fetchInBackground = store.getBoolean("fetchInBackground", false),
        aiModel = store.getString("claudeModel", null) ?: store.getString("aiModel", null)?.takeIf { it != OLD_DEFAULT } ?: AnthropicClient.DEFAULT_MODEL,
        hasAiKey = store.contains("aiKey"),
        syncAudio = store.getBoolean("syncAudio", false),
        macAuto = store.getBoolean("macAuto", false),
        macQueue = store.getString("macQueue", null)?.split(",")?.filter { it.isNotBlank() }.orEmpty(),
        hubName = store.getString("hubName", null),
        hubHosts = store.getString("hubHosts", null)?.split(",")?.filter { it.isNotBlank() }.orEmpty(),
        hubLastSync = store.getLong("hubLastSync", 0),
    )

    @Synchronized
    fun update(change: (Settings) -> Settings) {
        val next = change(state.value)
        store.edit {
            putBoolean("welcomed", next.welcomed)
            putBoolean("transcribe", next.transcribe)
            putBoolean("speakers", next.speakers)
            putString("language", next.language)
            putString("model", next.model.name)
            putBoolean("fetchOnOpen", next.fetchOnOpen)
            putBoolean("fetchInBackground", next.fetchInBackground)
            // Only a choice is stored, so whoever never chose moves on with the default.
            remove("aiModel")
            if (next.aiModel == AnthropicClient.DEFAULT_MODEL) remove("claudeModel") else putString("claudeModel", next.aiModel)
            putBoolean("syncAudio", next.syncAudio)
            putBoolean("macAuto", next.macAuto)
            // Switched off, nothing may be left that would start when it is switched on again.
            if (next.macAuto && next.macQueue.isNotEmpty()) putString("macQueue", next.macQueue.joinToString(",")) else remove("macQueue")
            putLong("hubLastSync", next.hubLastSync)
            if (next.hubName != null) putString("hubHosts", next.hubHosts.joinToString(","))
        }
        state.value = read()
    }

    fun aiKey(): String? = store.getString("aiKey", null)?.let(vault::open)

    fun setAiKey(key: String?) {
        store.edit { if (key == null) remove("aiKey") else putString("aiKey", vault.seal(key)) }
        state.value = read()
    }

    var syncCursor: Long
        get() = store.getLong("syncCursor", 0)
        set(value) = store.edit { putLong("syncCursor", value) }

    fun hub(): HubLink? {
        val name = store.getString("hubName", null) ?: return null
        val credential = store.getString("hubCredential", null)?.let(vault::open) ?: return null
        return HubLink(
            hosts = store.getString("hubHosts", "").orEmpty().split(",").filter { it.isNotBlank() },
            port = store.getInt("hubPort", 0),
            fingerprint = store.getString("hubFingerprint", "").orEmpty(),
            credential = credential,
            hubId = store.getString("hubId", "").orEmpty(),
            name = name,
        )
    }

    fun setHub(link: HubLink?) {
        store.edit {
            if (link == null) {
                listOf("hubName", "hubHosts", "hubPort", "hubFingerprint", "hubId", "hubCredential", "hubLastSync", "syncCursor").forEach(::remove)
            } else {
                putString("hubName", link.name)
                putString("hubHosts", link.hosts.joinToString(","))
                putInt("hubPort", link.port)
                putString("hubFingerprint", link.fingerprint)
                putString("hubId", link.hubId)
                putString("hubCredential", vault.seal(link.credential))
                putLong("syncCursor", 0)
            }
        }
        state.value = read()
    }
}
