package org.pocketlibre.android.asr

import android.content.res.AssetManager
import com.k2fsa.sherpa.onnx.FastClusteringConfig
import com.k2fsa.sherpa.onnx.OfflineSpeakerDiarization
import com.k2fsa.sherpa.onnx.OfflineSpeakerDiarizationConfig
import com.k2fsa.sherpa.onnx.OfflineSpeakerSegmentationModelConfig
import com.k2fsa.sherpa.onnx.OfflineSpeakerSegmentationPyannoteModelConfig
import com.k2fsa.sherpa.onnx.SpeakerEmbeddingExtractor
import com.k2fsa.sherpa.onnx.SpeakerEmbeddingExtractorConfig
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import org.pocketlibre.core.transcript.PcmFile
import org.pocketlibre.core.transcript.SpeakerTurn
import org.pocketlibre.core.transcript.VoiceLinker
import org.pocketlibre.core.transcript.renumberBySpeakingOrder
import java.io.File
import kotlin.math.roundToInt

interface VoiceSeparator {
    /** Who talks when. Voices are only numbered, never recognized from one recording to the next. */
    suspend fun turns(pcm: PcmFile, onProgress: suspend (Float) -> Unit): List<SpeakerTurn>
}

/**
 * Separates voices from the sound alone, on this phone.
 *
 * Clustering cost grows with the square of the length, so long recordings are
 * done a stretch at a time, and voices are matched across stretches by how
 * they sound. That also puts back together one voice that was split in two. Voice prints exist only in memory while this runs.
 */
class SherpaDiarizer(private val assets: AssetManager?, private val root: File? = null, private val threads: Int = WhisperEngine.threads()) : VoiceSeparator {
    private fun path(name: String) = root?.resolve(name)?.path ?: "models/$name"

    override suspend fun turns(pcm: PcmFile, onProgress: suspend (Float) -> Unit): List<SpeakerTurn> {
        val count = (pcm.durationMs.toDouble() / STRETCH_MS).roundToInt().coerceAtLeast(1)
        val length = pcm.durationMs / count + 1
        val all = mutableListOf<List<SpeakerTurn>>()
        val embedding = SpeakerEmbeddingExtractorConfig(path("campplus-sv-zh-en-16k.onnx"), threads, false, "cpu")
        val diarizer = OfflineSpeakerDiarization(
            assets,
            OfflineSpeakerDiarizationConfig(
                OfflineSpeakerSegmentationModelConfig(OfflineSpeakerSegmentationPyannoteModelConfig(path("pyannote-segmentation-3-0.onnx")), threads, false, "cpu"),
                embedding,
                FastClusteringConfig(-1, THRESHOLD),
                0.3f,
                0.5f,
            ),
        )
        try {
            for (i in 0 until count) {
                currentCoroutineContext().ensureActive()
                val start = i * length
                all += diarizer.process(pcm.read(start, start + length)).map {
                    SpeakerTurn(start + (it.start * 1000).toLong(), start + (it.end * 1000).toLong(), it.speaker)
                }
                onProgress((i + 1f) / count * 0.9f)
            }
        } finally {
            diarizer.release()
        }
        if (count == 1 && all.single().distinctBy { it.speaker }.size < 2) return renumberBySpeakingOrder(all.single())
        return renumberBySpeakingOrder(link(pcm, all, embedding))
    }

    private suspend fun link(pcm: PcmFile, stretches: List<List<SpeakerTurn>>, config: SpeakerEmbeddingExtractorConfig): List<SpeakerTurn> {
        val extractor = SpeakerEmbeddingExtractor(assets, config)
        val voices = mutableListOf<VoiceLinker.Voice>()
        try {
            stretches.forEachIndexed { i, turns ->
                for ((speaker, own) in turns.groupBy { it.speaker }) {
                    currentCoroutineContext().ensureActive()
                    val stream = extractor.createStream()
                    var budget = SAMPLE_MS
                    for (turn in own.sortedByDescending { it.endMs - it.startMs }) {
                        if (budget <= 0) break
                        val take = minOf(turn.endMs - turn.startMs, budget)
                        stream.acceptWaveform(pcm.read(turn.startMs, turn.startMs + take), PcmFile.SAMPLE_RATE)
                        budget -= take
                    }
                    stream.inputFinished()
                    if (extractor.isReady(stream)) {
                        voices += VoiceLinker.Voice(i, speaker, extractor.compute(stream), own.sumOf { it.endMs - it.startMs })
                    }
                    stream.release()
                }
            }
        } finally {
            extractor.release()
        }
        val ids = VoiceLinker.link(voices, LINK, SAME)
        var next = (ids.values.maxOrNull() ?: -1) + 1
        val extra = HashMap<Pair<Int, Int>, Int>()
        return stretches.flatMapIndexed { i, turns ->
            turns.map { t -> t.copy(speaker = ids[i to t.speaker] ?: extra.getOrPut(i to t.speaker) { next++ }) }
        }
    }

    private companion object {
        const val STRETCH_MS = 600_000L
        const val SAMPLE_MS = 24_000L
        // Measured in docs/TESTING.md. Higher values take two similar voices for one,
        // which nobody can undo by hand; one voice too many is merged in two taps.
        const val THRESHOLD = 0.65f
        const val LINK = 0.5f

        // One voice split in two measured 0.79 to 0.97, different people at most 0.61.
        const val SAME = 0.8f
    }
}
