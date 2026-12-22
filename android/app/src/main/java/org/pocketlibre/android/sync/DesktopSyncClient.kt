package org.pocketlibre.android.sync

import android.util.Base64
import android.util.Log
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject
import org.pocketlibre.android.data.prefs.SecureSettings
import java.security.MessageDigest
import java.security.cert.X509Certificate
import java.util.concurrent.TimeUnit
import javax.net.ssl.SSLContext
import javax.net.ssl.TrustManager
import javax.net.ssl.X509TrustManager

/**
 * LAN desktop sync client. Pins the companion certificate by SHA-256 fingerprint.
 * Never syncs API keys, Pocket session keys, or embeddings.
 */
class DesktopSyncClient(
    private val secureSettings: SecureSettings,
) {
    data class PairingPayload(
        val endpoint: String,
        val fingerprint: String,
        val token: String,
    )

    fun parsePairingJson(raw: String): PairingPayload {
        val json = JSONObject(raw.trim())
        return PairingPayload(
            endpoint = json.getString("endpoint").trimEnd('/'),
            fingerprint = normalizeFp(json.getString("fingerprint")),
            token = json.getString("token"),
        )
    }

    suspend fun pair(payload: PairingPayload, deviceName: String = "Android"): Result<Unit> =
        withContext(Dispatchers.IO) {
            runCatching {
                val client = pinnedClient(payload.fingerprint)
                val body = JSONObject()
                    .put("token", payload.token)
                    .put("name", deviceName)
                    .toString()
                val base = payload.endpoint.removeSuffix("/sync")
                val req = Request.Builder()
                    .url("$base/sync/pair")
                    .post(body.toRequestBody("application/json".toMediaType()))
                    .build()
                client.newCall(req).execute().use { resp ->
                    if (!resp.isSuccessful) error("Pairing failed (HTTP ${resp.code})")
                    val json = JSONObject(resp.body!!.string())
                    secureSettings.setDesktopCredential(json.getString("credential"))
                    secureSettings.setDesktopEndpoint(payload.endpoint)
                    secureSettings.setDesktopCertPin(payload.fingerprint)
                }
            }
        }

    suspend fun pushOps(opsJson: String): Result<List<String>> = withContext(Dispatchers.IO) {
        runCatching {
            val endpoint = secureSettings.getDesktopEndpoint() ?: error("Not paired")
            val pin = secureSettings.getDesktopCertPin() ?: error("Missing pin")
            val cred = secureSettings.getDesktopCredential() ?: error("Missing credential")
            val client = pinnedClient(pin)
            val pushUrl = if (endpoint.endsWith("/sync")) "$endpoint/push" else "$endpoint/sync/push"
            val req = Request.Builder()
                .url(pushUrl)
                .header("Authorization", "Bearer $cred")
                .post(opsJson.toRequestBody("application/json".toMediaType()))
                .build()
            client.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) error("Sync push failed (HTTP ${resp.code})")
                val acks = JSONObject(resp.body!!.string()).optJSONArray("acks")
                buildList {
                    if (acks != null) for (i in 0 until acks.length()) add(acks.getString(i))
                }
            }
        }
    }

    fun unpair() {
        secureSettings.setDesktopCredential(null)
        secureSettings.setDesktopEndpoint(null)
        secureSettings.setDesktopCertPin(null)
    }

    fun isPaired(): Boolean =
        !secureSettings.getDesktopCredential().isNullOrBlank() &&
            !secureSettings.getDesktopEndpoint().isNullOrBlank()

    private fun pinnedClient(expectedFp: String): OkHttpClient {
        val expected = normalizeFp(expectedFp)
        val trustManager = object : X509TrustManager {
            override fun checkClientTrusted(chain: Array<out X509Certificate>, authType: String) = Unit
            override fun checkServerTrusted(chain: Array<out X509Certificate>, authType: String) {
                val cert = chain.firstOrNull() ?: error("Empty certificate chain")
                val got = sha256Hex(cert.encoded)
                if (got != expected) {
                    error("Certificate mismatch (got $got)")
                }
            }
            override fun getAcceptedIssuers(): Array<X509Certificate> = emptyArray()
        }
        val ctx = SSLContext.getInstance("TLS")
        ctx.init(null, arrayOf<TrustManager>(trustManager), null)
        return OkHttpClient.Builder()
            .sslSocketFactory(ctx.socketFactory, trustManager)
            .hostnameVerifier { _, _ -> true }
            .connectTimeout(15, TimeUnit.SECONDS)
            .readTimeout(30, TimeUnit.SECONDS)
            .build()
    }

    private fun sha256Hex(bytes: ByteArray): String =
        MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }

    private fun normalizeFp(fp: String): String =
        fp.lowercase().replace(":", "").replace(" ", "")

    companion object {
        private const val TAG = "DesktopSyncClient"
    }
}
