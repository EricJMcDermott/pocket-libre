package org.pocketlibre.android.transcribe

import android.content.Context
import android.util.Log
import org.json.JSONObject
import java.io.File

object WhisperNative {
    @Volatile private var loaded = false
    @Volatile private var ready = false

    fun ensureLoaded() {
        if (loaded) return
        synchronized(this) {
            if (loaded) return
            try {
                System.loadLibrary("pocketlibre_native")
                loaded = true
            } catch (t: Throwable) {
                Log.e(TAG, "Failed to load native library", t)
            }
        }
    }

    fun prepare(context: Context): Boolean {
        ensureLoaded()
        if (!loaded) return false
        if (ready && nativeIsReady()) return true
        val model = resolveModelFile(context) ?: return false
        ready = nativeInit(model.absolutePath)
        return ready
    }

    fun isReady(): Boolean = loaded && ready && nativeIsReady()

    fun release() {
        if (loaded) nativeRelease()
        ready = false
    }

    fun transcribeSegments(
        pcm: FloatArray,
        sampleRate: Int,
        language: String,
    ): List<Segment> {
        ensureLoaded()
        if (!isReady()) return emptyList()
        val json = nativeTranscribeSegmentsJson(pcm, sampleRate, language)
        return parseSegments(json)
    }

    fun resolveModelFile(context: Context): File? {
        val dir = File(context.filesDir, "models").also { it.mkdirs() }
        // Multilingual only (never *.en). Prefer quantized small for DE/IT/EN quality;
        // base-q8_0 is a fallback if small is unavailable or the device is memory-constrained.
        val preferred = listOf(
            "ggml-small-q8_0.bin",
            "ggml-base-q8_0.bin",
            "ggml-base-q5_1.bin",
            "ggml-base.bin",
        )
        for (name in preferred) {
            val dest = File(dir, name)
            if (dest.exists() && dest.length() > 1_000_000) return dest
            try {
                context.assets.open("models/$name").use { input ->
                    dest.outputStream().use { output -> input.copyTo(output) }
                }
                if (dest.exists() && dest.length() > 1_000_000) return dest
            } catch (_: Exception) {
                dest.delete()
            }
        }
        // Explicit user import (Settings) — still expect a multilingual ggml model
        val imported = File(dir, "imported.bin")
        if (imported.exists() && imported.length() > 1_000_000) return imported
        return null
    }

    data class Segment(
        val id: Int,
        val startSec: Double,
        val endSec: Double,
        val text: String,
    )

    private fun parseSegments(json: String): List<Segment> {
        return try {
            val root = JSONObject(json)
            if (root.has("error") && !root.isNull("error") && root.getString("error").isNotBlank()) {
                Log.w(TAG, "Whisper error: ${root.optString("error")}")
            }
            val arr = root.optJSONArray("segments") ?: return emptyList()
            buildList {
                for (i in 0 until arr.length()) {
                    val o = arr.getJSONObject(i)
                    val text = o.optString("text").trim()
                    if (text.isEmpty()) continue
                    add(
                        Segment(
                            id = o.optInt("id", i),
                            startSec = o.optDouble("start"),
                            endSec = o.optDouble("end"),
                            text = text,
                        ),
                    )
                }
            }
        } catch (t: Throwable) {
            Log.e(TAG, "Bad whisper JSON", t)
            emptyList()
        }
    }

    private external fun nativeInit(modelPath: String): Boolean
    private external fun nativeRelease()
    private external fun nativeIsReady(): Boolean
    private external fun nativeTranscribe(pcm: FloatArray, sampleRate: Int, language: String): String
    private external fun nativeTranscribeSegmentsJson(
        pcm: FloatArray,
        sampleRate: Int,
        language: String,
    ): String

    private const val TAG = "WhisperNative"
}
