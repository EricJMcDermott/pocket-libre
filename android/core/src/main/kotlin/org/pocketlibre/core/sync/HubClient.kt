package org.pocketlibre.core.sync

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.serialization.KSerializer
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.Call
import okhttp3.Callback
import okhttp3.HttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import java.io.File
import java.io.IOException
import java.io.RandomAccessFile
import java.net.URI
import java.net.URLDecoder
import java.security.MessageDigest
import java.security.SecureRandom
import java.security.cert.CertificateException
import java.security.cert.X509Certificate
import java.util.Base64
import java.util.concurrent.TimeUnit
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLException
import javax.net.ssl.X509TrustManager
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/** What the QR code on the Mac says: where it is, which certificate it has, and a one-time code. */
data class PairingInvite(val hosts: List<String>, val port: Int, val fingerprint: String?, val code: String, val name: String) {
    companion object {
        const val DEFAULT_PORT = 8790

        fun parse(text: String): PairingInvite? {
            val uri = runCatching { URI(text.trim()) }.getOrNull() ?: return null
            if (uri.scheme != "pocketlibre" || uri.host != "pair") return null
            val q = uri.rawQuery.orEmpty().split("&").mapNotNull {
                val i = it.indexOf('=')
                if (i <= 0) null else it.substring(0, i) to URLDecoder.decode(it.substring(i + 1), "UTF-8")
            }.toMap()
            if (q["v"] != "1") return null
            val hosts = q["h"].orEmpty().split(",").filter { it.isNotBlank() }
            val port = q["p"]?.toIntOrNull()?.takeIf { it in 1..65535 } ?: return null
            val fingerprint = q["f"]?.takeIf { it.length == 43 } ?: return null
            val code = q["t"]?.takeIf { it.length >= 16 } ?: return null
            if (hosts.isEmpty()) return null
            return PairingInvite(hosts, port, fingerprint, code, q["n"] ?: "Mac")
        }

        /** Typed by hand: the address and the code the Mac shows. The code proves the certificate. */
        fun manual(address: String, code: String): PairingInvite? {
            val clean = address.trim().removePrefix("https://").trimEnd('/')
            val host = clean.substringBefore(':').takeIf { it.isNotBlank() && it.none(Char::isWhitespace) } ?: return null
            val port = if (':' in clean) clean.substringAfter(':').toIntOrNull()?.takeIf { it in 1..65535 } ?: return null else DEFAULT_PORT
            val normalized = normalizeCode(code)
            if (normalized.length != 12) return null
            return PairingInvite(listOf(host), port, null, normalized, host)
        }

        /** The manual code uses letters that can't be mistaken for each other; O, I and L are forgiven. */
        fun normalizeCode(code: String): String = code.uppercase().filter { it.isLetterOrDigit() }
            .replace('O', '0').replace('I', '1').replace('L', '1')
    }
}

/** What the phone keeps after pairing. [credential] belongs in encrypted storage. */
data class HubLink(val hosts: List<String>, val port: Int, val fingerprint: String, val credential: String, val hubId: String, val name: String)

/** [said] is the Mac's own explanation, if it gave one. */
class HubException(val kind: Kind, message: String, cause: Throwable? = null, val code: Int? = null, val said: String? = null) : IOException(message, cause) {
    enum class Kind { UNREACHABLE, WRONG_CERTIFICATE, UNAUTHORIZED, CODE_REJECTED, DECLINED, PROTOCOL }
}

/** Accepts exactly one certificate, and nothing else: no authority and no "continue anyway". */
class PinnedTrustManager(private val expected: String?) : X509TrustManager {
    @Volatile var seen: String? = null

    override fun checkClientTrusted(chain: Array<out X509Certificate>?, authType: String?) =
        throw CertificateException("clients are not checked here")

    override fun checkServerTrusted(chain: Array<out X509Certificate>?, authType: String?) {
        val leaf = chain?.firstOrNull() ?: throw CertificateException("no certificate")
        val found = fingerprint(leaf.encoded)
        seen = found
        if (expected != null && !MessageDigest.isEqual(found.toByteArray(), expected.toByteArray())) {
            throw CertificateException("not the paired Mac's certificate")
        }
    }

    override fun getAcceptedIssuers(): Array<X509Certificate> = emptyArray()

    companion object {
        fun fingerprint(der: ByteArray): String =
            Base64.getUrlEncoder().withoutPadding().encodeToString(MessageDigest.getInstance("SHA-256").digest(der))
    }
}

/**
 * Talks to the companion on the Mac over TLS with a pinned certificate.
 *
 * Kept apart from what is synced, so another transport can replace it.
 */
class HubClient private constructor(
    private val hosts: List<String>,
    private val port: Int,
    private val trust: PinnedTrustManager,
    private val credential: String?,
) {
    constructor(link: HubLink) : this(link.hosts, link.port, PinnedTrustManager(link.fingerprint), link.credential)

    @Volatile private var goodHost: String? = null

    private val http: OkHttpClient = run {
        val context = SSLContext.getInstance("TLS").apply { init(null, arrayOf(trust), SecureRandom()) }
        OkHttpClient.Builder()
            .sslSocketFactory(context.socketFactory, trust)
            // The certificate is matched exactly, so the changing address it is reached at says nothing more.
            .hostnameVerifier { _, session ->
                runCatching { PinnedTrustManager.fingerprint(session.peerCertificates.first().encoded) == trust.seen }.getOrDefault(false)
            }
            .connectTimeout(4, TimeUnit.SECONDS)
            .readTimeout(40, TimeUnit.SECONDS)
            .followRedirects(false)
            .build()
    }

    suspend fun status(): HubStatus = json(request("v1/status"), HubStatus.serializer())

    suspend fun push(ops: List<SyncOp>): PushResponse =
        json(request("v1/ops") { post(encode(PushRequest.serializer(), PushRequest(ops))) }, PushResponse.serializer())

    /** With [waitSeconds] the Mac holds the request until something changes. */
    suspend fun changes(since: Long, waitSeconds: Int): ChangesResponse =
        json(request("v1/changes?since=$since&wait=$waitSeconds"), ChangesResponse.serializer())

    suspend fun unpair() {
        execute(request("v1/unpair") { post(ByteArray(0).toRequestBody()) }).close()
    }

    /** Sends the part of [file] the Mac doesn't have yet, then lets it check the whole. */
    suspend fun uploadAudio(recordingId: String, file: File, sha256: String, onProgress: (Long, Long) -> Unit) {
        val size = file.length()
        val path = "v1/audio/$recordingId?size=$size&sha256=$sha256"
        var state = json(request(path), AudioStatus.serializer())
        RandomAccessFile(file, "r").use { raf ->
            while (!state.complete) {
                val offset = state.received.coerceIn(0, size)
                val chunk = ByteArray(minOf(CHUNK.toLong(), size - offset).toInt())
                raf.seek(offset)
                raf.readFully(chunk)
                val next = json(request("$path&offset=$offset") { put(chunk.toRequestBody(BINARY)) }, AudioStatus.serializer())
                if (!next.complete && next.received <= offset && offset > 0) throw HubException(HubException.Kind.PROTOCOL, "The Mac rejected the audio.")
                state = next
                onProgress(state.received, size)
            }
        }
    }

    /** Puts a transcript in line for the model on the Mac. The same one again is the same job. */
    suspend fun submit(request: LlmRequest): LlmJob = json(request("v1/llm/jobs") { post(encode(LlmRequest.serializer(), request)) }, LlmJob.serializer())

    /** With [waitSeconds] the Mac holds the request until the job is past version [since]. */
    suspend fun job(id: String, since: Int, waitSeconds: Int): LlmJob = json(request("v1/llm/jobs/$id?since=$since&wait=$waitSeconds"), LlmJob.serializer())

    suspend fun cancelJob(id: String) {
        execute(request("v1/llm/jobs/$id/cancel") { post(ByteArray(0).toRequestBody()) }).close()
    }

    private suspend fun enroll(request: EnrollRequest): EnrollResponse =
        json(request("v1/enroll") { post(encode(EnrollRequest.serializer(), request)) }, EnrollResponse.serializer())

    private suspend fun enrollStatus(id: String, proof: String): EnrollStatus =
        json(request("v1/enroll/$id") { header("X-Proof", proof) }, EnrollStatus.serializer())

    private fun request(path: String, setup: Request.Builder.() -> Unit = {}): (String) -> Request = { host ->
        val question = path.indexOf('?')
        val url = HttpUrl.Builder().scheme("https").host(host.trim('[', ']')).port(port)
            .addPathSegments(if (question < 0) path else path.substring(0, question))
            .apply { if (question >= 0) encodedQuery(path.substring(question + 1)) }
            .build()
        Request.Builder().url(url).apply {
            if (credential != null) header("Authorization", "Bearer $credential")
            setup()
        }.build()
    }

    /** Tries the address that worked last, then the others: a laptop's address changes. */
    private suspend fun execute(make: (String) -> Request): Response {
        val order = listOfNotNull(goodHost) + hosts.filter { it != goodHost }
        var last: IOException? = null
        for (host in order) {
            val request = try {
                make(host)
            } catch (e: IllegalArgumentException) {
                last = IOException("bad address", e)
                continue
            }
            try {
                val response = http.newCall(request).await()
                goodHost = host
                if (response.isSuccessful) return response
                val said = response.explanation()
                throw when (response.code) {
                    401 -> HubException(HubException.Kind.UNAUTHORIZED, "This phone is no longer paired.")
                    403 -> HubException(HubException.Kind.CODE_REJECTED, "The code didn't match or has expired.")
                    else -> HubException(HubException.Kind.PROTOCOL, "The Mac answered ${response.code}.", code = response.code, said = said)
                }
            } catch (e: HubException) {
                throw e
            } catch (e: SSLException) {
                if (e.causes().any { it is CertificateException }) {
                    last = HubException(HubException.Kind.WRONG_CERTIFICATE, "Another device answered in place of the paired Mac.", e)
                } else {
                    last = e
                }
            } catch (e: IOException) {
                if (goodHost == host) goodHost = null
                last = e
            }
        }
        throw last as? HubException ?: HubException(HubException.Kind.UNREACHABLE, "The Mac can't be reached.", last)
    }

    private suspend fun Response.explanation(): String? = withContext(Dispatchers.IO) {
        runCatching { use { JSON.parseToJsonElement(it.peekBody(4_096).string()).jsonObject["error"]?.jsonPrimitive?.contentOrNull } }.getOrNull()?.takeIf { it.isNotBlank() }
    }

    private fun Throwable.causes() = generateSequence(this) { it.cause }

    private suspend fun <T> json(make: (String) -> Request, serializer: KSerializer<T>): T {
        val response = execute(make)
        return withContext(Dispatchers.IO) {
            try {
                response.use { JSON.decodeFromString(serializer, it.body.string()) }
            } catch (e: kotlinx.serialization.SerializationException) {
                throw HubException(HubException.Kind.PROTOCOL, "The Mac sent something unexpected.", e)
            } catch (e: IOException) {
                throw HubException(HubException.Kind.UNREACHABLE, "The connection to the Mac dropped.", e)
            }
        }
    }

    companion object {
        private const val CHUNK = 1 shl 20
        private val BINARY = "application/octet-stream".toMediaType()
        private val JSON_TYPE = "application/json".toMediaType()
        val JSON = Json { ignoreUnknownKeys = true; encodeDefaults = true }

        private fun <T> encode(serializer: KSerializer<T>, value: T): RequestBody =
            JSON.encodeToString(serializer, value).toRequestBody(JSON_TYPE)

        fun mac(code: String, who: String, fingerprint: String, vararg parts: String): String {
            val hmac = Mac.getInstance("HmacSHA256")
            hmac.init(SecretKeySpec(code.toByteArray(), "HmacSHA256"))
            val text = (listOf("pocket-libre-pair-1", who, fingerprint) + parts).joinToString("\n")
            return Base64.getUrlEncoder().withoutPadding().encodeToString(hmac.doFinal(text.toByteArray()))
        }

        /**
         * Pairs with a Mac and waits for the person at it to allow this phone.
         *
         * With a QR code the certificate is pinned from the start. With a typed
         * code it is learned from the first connection and then proven: both
         * sides have to show an HMAC over the certificate they see, keyed with
         * the code, so someone in between can't pass theirs off.
         */
        suspend fun pair(
            invite: PairingInvite,
            deviceId: String,
            deviceName: String,
            timeoutMs: Long = 180_000,
            pollMs: Long = 1_000,
            onWaiting: () -> Unit = {},
        ): HubLink {
            val nonce = ByteArray(18).also { SecureRandom().nextBytes(it) }.let { Base64.getUrlEncoder().withoutPadding().encodeToString(it) }
            var fingerprint = invite.fingerprint
            if (fingerprint == null) {
                val probe = PinnedTrustManager(null)
                // The refusal doesn't matter; the handshake shows the certificate.
                runCatching { HubClient(invite.hosts, invite.port, probe, null).status() }
                    .exceptionOrNull()?.let { if (it is CancellationException) throw it }
                fingerprint = probe.seen ?: throw HubException(HubException.Kind.UNREACHABLE, "The Mac can't be reached at that address.")
            }
            val client = HubClient(invite.hosts, invite.port, PinnedTrustManager(fingerprint), null)
            val answer = client.enroll(
                EnrollRequest(1, deviceId, deviceName, nonce, mac(invite.code, "phone", fingerprint, deviceId, deviceName, nonce)),
            )
            val expected = mac(invite.code, "mac", fingerprint, answer.requestId, nonce)
            if (!MessageDigest.isEqual(expected.toByteArray(), answer.proof.toByteArray())) {
                throw HubException(HubException.Kind.WRONG_CERTIFICATE, "That device doesn't know the code.")
            }
            onWaiting()
            val poll = mac(invite.code, "poll", fingerprint, answer.requestId)
            val deadline = System.nanoTime() + timeoutMs * 1_000_000
            while (System.nanoTime() < deadline) {
                val status = client.enrollStatus(answer.requestId, poll)
                when (status.status) {
                    "approved" -> return HubLink(
                        invite.hosts, invite.port, fingerprint,
                        status.credential ?: throw HubException(HubException.Kind.PROTOCOL, "No credential."),
                        status.hubId.orEmpty(), status.name ?: invite.name,
                    )
                    "declined" -> throw HubException(HubException.Kind.DECLINED, "The Mac declined this phone.")
                }
                kotlinx.coroutines.delay(pollMs)
            }
            throw HubException(HubException.Kind.DECLINED, "Nobody allowed this phone on the Mac in time.")
        }
    }
}

private suspend fun Call.await(): Response = suspendCancellableCoroutine { c ->
    c.invokeOnCancellation { cancel() }
    enqueue(object : Callback {
        override fun onFailure(call: Call, e: IOException) = c.resumeWithException(e)
        override fun onResponse(call: Call, response: Response) = c.resume(response)
    })
}
