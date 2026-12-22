package org.pocketlibre.android.data.prefs

import android.content.Context
import android.content.SharedPreferences
import androidx.security.crypto.EncryptedSharedPreferences
import androidx.security.crypto.MasterKey

/**
 * Secrets only. Never log, export, sync, or put these in BuildConfig.
 */
class SecureSettings(context: Context) {
    private val prefs: SharedPreferences

    init {
        val masterKey = MasterKey.Builder(context)
            .setKeyScheme(MasterKey.KeyScheme.AES256_GCM)
            .build()
        prefs = EncryptedSharedPreferences.create(
            context,
            "pocket_libre_secure",
            masterKey,
            EncryptedSharedPreferences.PrefKeyEncryptionScheme.AES256_SIV,
            EncryptedSharedPreferences.PrefValueEncryptionScheme.AES256_GCM,
        )
    }

    fun getSessionKey(): String? = prefs.getString(KEY_SESSION, null)?.takeIf { it.isNotBlank() }

    fun setSessionKey(key: String?) {
        prefs.edit().apply {
            if (key.isNullOrBlank()) remove(KEY_SESSION) else putString(KEY_SESSION, key.trim())
        }.apply()
    }

    fun getAnthropicKey(): String? = prefs.getString(KEY_ANTHROPIC, null)?.takeIf { it.isNotBlank() }

    fun setAnthropicKey(key: String?) {
        prefs.edit().apply {
            if (key.isNullOrBlank()) remove(KEY_ANTHROPIC) else putString(KEY_ANTHROPIC, key.trim())
        }.apply()
    }

    fun hasAnthropicKey(): Boolean = !getAnthropicKey().isNullOrBlank()

    fun getDesktopCredential(): String? = prefs.getString(KEY_DESKTOP_CRED, null)

    fun setDesktopCredential(value: String?) {
        prefs.edit().apply {
            if (value.isNullOrBlank()) remove(KEY_DESKTOP_CRED) else putString(KEY_DESKTOP_CRED, value)
        }.apply()
    }

    fun getDesktopEndpoint(): String? = prefs.getString(KEY_DESKTOP_EP, null)

    fun setDesktopEndpoint(value: String?) {
        prefs.edit().apply {
            if (value.isNullOrBlank()) remove(KEY_DESKTOP_EP) else putString(KEY_DESKTOP_EP, value)
        }.apply()
    }

    fun getDesktopCertPin(): String? = prefs.getString(KEY_DESKTOP_PIN, null)

    fun setDesktopCertPin(value: String?) {
        prefs.edit().apply {
            if (value.isNullOrBlank()) remove(KEY_DESKTOP_PIN) else putString(KEY_DESKTOP_PIN, value)
        }.apply()
    }

    companion object {
        private const val KEY_SESSION = "session_key"
        private const val KEY_ANTHROPIC = "anthropic_api_key"
        private const val KEY_DESKTOP_CRED = "desktop_credential"
        private const val KEY_DESKTOP_EP = "desktop_endpoint"
        private const val KEY_DESKTOP_PIN = "desktop_cert_pin"
    }
}
