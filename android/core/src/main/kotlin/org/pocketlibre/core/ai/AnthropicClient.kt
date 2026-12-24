package org.pocketlibre.core.ai

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.launch
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.addJsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okio.BufferedSource
import java.io.IOException
import java.net.ConnectException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import java.util.concurrent.TimeUnit

data class ChatTurn(val fromUser: Boolean, val text: String)

data class ModelRequest(
    val system: String,
    val turns: List<ChatTurn>,
    val maxTokens: Int,
    val schema: JsonObject? = null,
)

sealed interface StreamEvent {
    data class Text(val delta: String) : StreamEvent

    /** The answer is whole; [truncated] when it hit the length limit. */
    data class Done(val truncated: Boolean, val model: String, val inputTokens: Int?, val outputTokens: Int?) : StreamEvent
}

enum class AiFailure { OFFLINE, BAD_KEY, NO_CREDIT, MODEL_UNAVAILABLE, RATE_LIMITED, OVERLOADED, TIMEOUT, INTERRUPTED, REFUSED, TOO_LONG, INVALID, OTHER }

/** [detail] is for the user to read; it never contains the key or any transcript. */
class AiException(
    val failure: AiFailure,
    val detail: String? = null,
    val retryAfterSeconds: Int? = null,
    cause: Throwable? = null,
) : IOException(failure.name, cause)

/**
 * Anthropic's Messages API, straight from the phone with the owner's key.
 *
 * It never retries by itself: a request that failed half-way may have been
 * billed, so trying again is the user's decision. It sends no tools.
 */
class AnthropicClient(
    private val baseUrl: HttpUrl = "https://api.anthropic.com/".toHttpUrl(),
    http: OkHttpClient = OkHttpClient(),
    readTimeoutSeconds: Long = 90,
) {
    private val http = http.newBuilder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(readTimeoutSeconds, TimeUnit.SECONDS)
        .retryOnConnectionFailure(false)
        .followRedirects(false)
        .build()

    /** Checks key and model without generating anything, so it costs nothing. */
    suspend fun check(key: String, model: String) = kotlinx.coroutines.withContext(Dispatchers.IO) {
        val url = baseUrl.newBuilder().addPathSegments("v1/models").addPathSegment(model).build()
        try {
            http.newCall(headers(Request.Builder().url(url), key).get().build()).execute().use { r ->
                if (!r.isSuccessful) throw failure(r.code, r.header("retry-after"), r.body.string())
            }
        } catch (e: IOException) {
            throw translate(e)
        }
    }

    fun stream(key: String, model: String, request: ModelRequest): Flow<StreamEvent> = callbackFlow {
        val call = http.newCall(
            headers(Request.Builder().url(baseUrl.newBuilder().addPathSegments("v1/messages").build()), key)
                .post(body(model, request).toString().toRequestBody(JSON_TYPE)).build(),
        )
        launch(Dispatchers.IO) {
            try {
                call.execute().use { r ->
                    if (!r.isSuccessful) throw failure(r.code, r.header("retry-after"), r.body.string())
                    read(r.body.source()) { trySend(it) }
                }
                close()
            } catch (e: IOException) {
                close(translate(e))
            }
        }
        awaitClose { call.cancel() }
    }.flowOn(Dispatchers.IO)

    private fun headers(builder: Request.Builder, key: String) = builder
        .header("x-api-key", key)
        .header("anthropic-version", API_VERSION)

    private fun body(model: String, request: ModelRequest) = buildJsonObject {
        put("model", model)
        put("max_tokens", request.maxTokens)
        put("stream", true)
        put("system", request.system)
        putJsonArray("messages") {
            request.turns.forEach {
                addJsonObject {
                    put("role", if (it.fromUser) "user" else "assistant")
                    put("content", it.text)
                }
            }
        }
        request.schema?.let { schema ->
            putJsonObject("output_config") {
                putJsonObject("format") {
                    put("type", "json_schema")
                    put("schema", schema)
                }
            }
        }
    }

    private fun read(source: BufferedSource, emit: (StreamEvent) -> Unit) {
        var model = ""
        var input: Int? = null
        var output: Int? = null
        var stop: String? = null
        val data = StringBuilder()
        while (true) {
            val line = source.readUtf8Line() ?: break
            if (line.startsWith("data:")) {
                data.append(line.removePrefix("data:").trim())
                continue
            }
            if (line.isNotEmpty() || data.isEmpty()) continue
            val event = runCatching { Json.parseToJsonElement(data.toString()).jsonObject }.getOrNull()
            data.clear()
            if (event == null) continue
            when (event.string("type")) {
                "message_start" -> {
                    val message = event["message"] as? JsonObject
                    model = message?.string("model").orEmpty()
                    input = (message?.get("usage") as? JsonObject)?.int("input_tokens")
                }
                "content_block_delta" -> {
                    // Thinking and signature deltas are not part of the answer.
                    val delta = event["delta"] as? JsonObject
                    if (delta?.string("type") == "text_delta") delta.string("text")?.let { emit(StreamEvent.Text(it)) }
                }
                "message_delta" -> {
                    stop = (event["delta"] as? JsonObject)?.string("stop_reason") ?: stop
                    output = (event["usage"] as? JsonObject)?.int("output_tokens") ?: output
                }
                "message_stop" -> {
                    if (stop == "refusal") throw AiException(AiFailure.REFUSED)
                    emit(StreamEvent.Done(stop == "max_tokens" || stop == "model_context_window_exceeded", model, input, output))
                    return
                }
                "error" -> {
                    val error = event["error"] as? JsonObject
                    throw when (error?.string("type")) {
                        "overloaded_error" -> AiException(AiFailure.OVERLOADED)
                        "rate_limit_error" -> AiException(AiFailure.RATE_LIMITED)
                        else -> AiException(AiFailure.INTERRUPTED, error?.string("message"))
                    }
                }
            }
        }
        throw AiException(AiFailure.INTERRUPTED)
    }

    private fun failure(code: Int, retryAfter: String?, body: String): AiException {
        val error = runCatching { Json.parseToJsonElement(body).jsonObject["error"]?.jsonObject }.getOrNull()
        val message = error?.string("message")?.take(300)
        val low = message?.lowercase().orEmpty()
        val kind = when {
            code == 401 || code == 403 -> AiFailure.BAD_KEY
            code == 404 -> AiFailure.MODEL_UNAVAILABLE
            code == 402 || "credit balance" in low -> AiFailure.NO_CREDIT
            code == 413 || "too long" in low -> AiFailure.TOO_LONG
            code == 429 -> AiFailure.RATE_LIMITED
            code == 529 || code == 503 -> AiFailure.OVERLOADED
            code == 400 -> AiFailure.INVALID
            else -> AiFailure.OTHER
        }
        return AiException(kind, message, retryAfter?.trim()?.toIntOrNull())
    }

    private fun translate(e: IOException): IOException = when (e) {
        is AiException -> e
        is UnknownHostException, is ConnectException -> AiException(AiFailure.OFFLINE, cause = e)
        is SocketTimeoutException -> AiException(AiFailure.TIMEOUT, cause = e)
        else -> AiException(AiFailure.INTERRUPTED, cause = e)
    }

    private fun JsonObject.string(name: String) = (this[name] as? JsonPrimitive)?.takeIf { it.isString }?.contentOrNull
    private fun JsonObject.int(name: String) = (this[name] as? JsonPrimitive)?.intOrNull

    companion object {
        const val DEFAULT_MODEL = "claude-sonnet-5-6"
        private const val API_VERSION = "2026-10-21"
        private val JSON_TYPE = "application/json".toMediaType()
    }
}
