package org.pocketlibre.android.asr

import android.content.res.AssetManager

/** The functions in `whisper_jni.cpp`. */
internal object WhisperNative {
    init {
        System.loadLibrary("pocketwhisper")
    }

    @JvmStatic external fun loadBackends(dir: String)
    @JvmStatic external fun describe(): String
    @JvmStatic external fun open(assets: AssetManager?, name: String): Long
    @JvmStatic external fun close(handle: Long)
    @JvmStatic external fun cancel(handle: Long, on: Boolean)
    @JvmStatic external fun transcribe(handle: Long, pcm: FloatArray, language: String, threads: Int): ByteArray?
    @JvmStatic external fun languages(handle: Long, pcm: FloatArray, threads: Int): FloatArray?
    @JvmStatic external fun languageCodes(): String
    @JvmStatic external fun openVad(assets: AssetManager?, name: String): Long
    @JvmStatic external fun closeVad(handle: Long)
    @JvmStatic external fun detectSpeech(handle: Long, pcm: FloatArray): IntArray?
}
