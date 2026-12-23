package org.pocketlibre.android.asr

import android.content.res.AssetManager
import org.pocketlibre.core.transcript.Span
import java.io.Closeable
import java.io.File
import java.io.IOException

/** Speech recognition on this phone. All calls block; use one engine from one thread at a time. */
interface SpeechEngine : Closeable {
    /** Where people talk in [pcm], relative to its start. */
    fun speech(pcm: FloatArray): List<Span>
    fun languages(pcm: FloatArray): Map<String, Float>

    /** Records for `NativeTranscript`; null when cancelled or closed. */
    fun transcribe(pcm: FloatArray, language: String): ByteArray?

    /** Stops [transcribe], now and until [ready]. May come from another thread, and so may [close], which waits for what is still running. */
    fun cancel()

    /** Takes back an earlier [cancel], for the next piece of work. */
    fun ready()
}

/** A model bundled in the APK, or a file of the user's own. */
sealed interface ModelSource {
    data class Bundled(val name: String) : ModelSource
    data class OnDisk(val file: File) : ModelSource
}

class WhisperEngine private constructor(private val whisper: Long, private val vad: Long, private val threads: Int) : SpeechEngine {
    private val codes = WhisperNative.languageCodes().split(",")

    override fun speech(pcm: FloatArray): List<Span> {
        val found = WhisperNative.detectSpeech(vad, pcm) ?: throw IOException("speech detection failed")
        return (found.indices step 2).map { Span(found[it].toLong(), found[it + 1].toLong()) }
    }

    override fun languages(pcm: FloatArray): Map<String, Float> {
        val p = WhisperNative.languages(whisper, pcm, threads) ?: throw IOException("language detection failed")
        return codes.zip(p.toList()).toMap()
    }

    override fun transcribe(pcm: FloatArray, language: String): ByteArray? = WhisperNative.transcribe(whisper, pcm, language, threads)

    // The native side keeps count of the calls in progress, so none of these can reach a model that is gone.
    override fun cancel() = WhisperNative.cancel(whisper, true)
    override fun ready() = WhisperNative.cancel(whisper, false)

    override fun close() {
        WhisperNative.close(whisper)
        WhisperNative.closeVad(vad)
    }

    companion object {
        const val MODEL = "models/ggml-large-v3-turbo-q5_0.bin"
        private const val VAD = "models/ggml-silero-v5.1.2.bin"

        /** [assets] is null on a development machine, where the models are plain files under [root]. */
        fun open(assets: AssetManager?, libraryDir: String, source: ModelSource, threads: Int = threads(), root: File? = null): WhisperEngine {
            WhisperNative.loadBackends(libraryDir)
            fun path(name: String) = root?.resolve(name.removePrefix("models/"))?.path ?: name
            val whisper = when (source) {
                is ModelSource.Bundled -> WhisperNative.open(assets, path(source.name))
                is ModelSource.OnDisk -> WhisperNative.open(null, source.file.path)
            }
            if (whisper == 0L) throw IOException("the speech model could not be loaded")
            val vad = WhisperNative.openVad(assets, path(VAD))
            if (vad == 0L) {
                WhisperNative.close(whisper)
                throw IOException("the speech detector could not be loaded")
            }
            return WhisperEngine(whisper, vad, threads)
        }

        fun describe(libraryDir: String): String {
            WhisperNative.loadBackends(libraryDir)
            return WhisperNative.describe()
        }

        /** The fast cores only: the small ones hold the others up more than they help. */
        fun threads(): Int {
            val speeds = (0 until Runtime.getRuntime().availableProcessors()).mapNotNull { i ->
                runCatching { File("/sys/devices/system/cpu/cpu$i/cpufreq/cpuinfo_max_freq").readText().trim().toLong() }.getOrNull()
            }
            val slowest = speeds.minOrNull() ?: return (Runtime.getRuntime().availableProcessors() / 2).coerceIn(1, 4)
            val fast = speeds.count { it > slowest }
            return (if (fast == 0) speeds.size else fast).coerceIn(2, 5)
        }
    }
}
