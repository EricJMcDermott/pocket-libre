package org.pocketlibre.core

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.Closeable
import java.io.File
import java.net.ServerSocket

/** The real companion from this repository in its own process, driven the way its web page does. */
class Companion(val home: File, val phonePort: Int = freePort(), private val browserPort: Int = freePort()) : Closeable {
    private lateinit var process: Process
    private val http = OkHttpClient()
    private var cookie = ""

    init { start() }

    fun start() {
        process = ProcessBuilder("python3", "-m", "pocket_libre.companion", "--home", home.path, "--phone-port", "$phonePort", "--browser-port", "$browserPort", "--no-browser")
            .redirectErrorStream(true).apply { environment()["PYTHONPATH"] = System.getProperty("companion.src") }.start()
        val seen = StringBuilder()
        val token = process.inputStream.bufferedReader().lineSequence().onEach(seen::appendLine).firstNotNullOfOrNull { Regex("#enter=([\\w-]+)").find(it)?.groupValues?.get(1) }
            ?: error("The companion didn't start:\n$seen")
        cookie = call("POST", "/api/enter", """{"token":"$token"}""").second!!.substringBefore(';')
    }

    fun stop() { process.destroy(); process.waitFor() }
    override fun close() = stop()

    private fun call(method: String, path: String, body: String?): Pair<String, String?> {
        val request = Request.Builder().url("http://127.0.0.1:$browserPort$path").header("Cookie", cookie).apply {
            if (body != null) header("Origin", "http://127.0.0.1:$browserPort").header("X-Pocket-Libre", "1")
            method(method, body?.toRequestBody())
        }.build()
        return http.newCall(request).execute().use { r ->
            check(r.isSuccessful) { "$path: ${r.code}" }
            r.body.string() to r.header("Set-Cookie")
        }
    }

    fun get(path: String): JsonObject = Json.parseToJsonElement(call("GET", "/api/$path", null).first).jsonObject
    fun post(path: String, body: String): JsonObject = Json.parseToJsonElement(call("POST", "/api/$path", body).first).jsonObject
    fun recording(id: String) = runCatching { get("recording/$id") }.getOrNull()
    fun edit(entity: String, id: String, recording: String, field: String, value: String, base: Long) =
        post("edit", """{"ops":[{"entity":"$entity","entityId":"$id","recordingId":"$recording","field":"$field","value":"$value","baseRev":$base}]}""")

    /** Sets up the stand-in for the model that the Python tests use as well. */
    fun installModel() {
        val folder = File(home, "llm").apply { mkdirs() }
        val server = File(System.getProperty("companion.src")).resolveSibling("tests/fake_llama_server.py")
        File(folder, "model.gguf").writeText("model")
        File(folder, "config.json").writeText("""{"server":"$server","model":"$folder/model.gguf","name":"Test model","bytes":5,"port":${freePort()}}""")
    }

    /** Opens pairing and clicks Allow (or not) as soon as a phone asks. */
    fun invite(allow: Boolean = true): JsonObject {
        val view = post("pair", """{"action":"open"}""")
        Thread {
            repeat(200) {
                val now = runCatching { get("pair") }.getOrNull() ?: return@Thread
                if (now["state"]!!.jsonPrimitive.content == "asking") {
                    post("pair", """{"action":"${if (allow) "allow" else "decline"}","id":${now["id"]}}""")
                    return@Thread
                }
                Thread.sleep(50)
            }
        }.start()
        return view
    }

    companion object {
        fun freePort() = ServerSocket(0).use { it.localPort }
    }
}

fun JsonObject.text(key: String) = getValue(key).jsonPrimitive.content
