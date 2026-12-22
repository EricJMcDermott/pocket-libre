package org.pocketlibre.android.asr

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import org.pocketlibre.core.transcript.BoundaryMerger
import org.pocketlibre.core.transcript.HallucinationFilter
import org.pocketlibre.core.transcript.LanguageChooser
import org.pocketlibre.core.transcript.NativeTranscript
import org.pocketlibre.core.transcript.PcmFile
import org.pocketlibre.core.transcript.Segment
import org.pocketlibre.core.transcript.Span
import org.pocketlibre.core.transcript.Window
import org.pocketlibre.core.transcript.WindowPlanner

/** Keeps what [Transcriber] produces. Everything before [checkpoint] is already saved. */
interface TranscriptSink {
    val checkpoint: Long

    /** Saved segments that reach past [fromMs], with their position. */
    suspend fun tail(fromMs: Long): Pair<Int, List<Segment>>
    suspend fun count(): Int
    suspend fun commit(from: Int, segments: List<Segment>, checkpoint: Long, progress: Float)
    suspend fun stage(progress: Float, text: String)

    /** Called between windows; waits while the phone is hot or the battery is low. */
    suspend fun breathe()
}

/** Turns a recording into text window by window, so memory use doesn't depend on its length. */
class Transcriber(private val engine: SpeechEngine, private val preferred: List<String>) {
    /** Returns the language most of it was in; empty when nobody speaks. [forced] is empty to detect it. */
    suspend fun run(pcm: PcmFile, forced: String, sink: TranscriptSink): String {
        val windows = WindowPlanner.plan(speech(pcm, sink), pcm.durationMs)
        val total = windows.sumOf { it.endMs - it.startMs }.coerceAtLeast(1)
        var done = 0L
        val tally = HashMap<String, Long>()
        var language = forced
        // A guess is checked again on the next window, so one odd moment can't decide the minutes after it.
        var check = true
        windows.forEachIndexed { index, window ->
            val length = window.endMs - window.startMs
            if (window.endMs <= sink.checkpoint) {
                done += length
                return@forEachIndexed
            }
            currentCoroutineContext().ensureActive()
            sink.breathe()
            val audio = pcm.read(window.startMs, window.endMs)
            if (index % RECHECK == 0) check = true
            // A second or two of "ja, genau" could be anything.
            if (forced.isEmpty() && (language.isEmpty() || check && length >= TELLING_MS)) {
                val before = language
                language = detect(pcm, windows, index, audio, language)
                check = language != before
            }
            var segments = recognize(audio, language, window)
            if (forced.isEmpty() && unsure(segments)) {
                // Maybe someone switched languages.
                val other = LanguageChooser.choose(engine.languages(audio), preferred)
                if (other != null && other != language) {
                    val second = recognize(audio, other, window)
                    if (confidence(second) > confidence(segments) + 0.05f) {
                        segments = second
                        language = other
                        check = true
                    }
                }
            }
            tally.merge(language, length, Long::plus)
            var from = sink.count()
            var fresh = segments
            if (window.overlapMs > 0) {
                val (at, tail) = sink.tail(window.startMs - 500)
                val (kept, next) = BoundaryMerger.merge(tail, segments, window.startMs, window.startMs + window.overlapMs)
                if (tail.isNotEmpty()) from = at
                fresh = kept + next
            }
            done += length
            sink.commit(from, fresh, window.endMs, SPEECH_SHARE + (1 - SPEECH_SHARE) * done / total)
        }
        return tally.maxByOrNull { it.value }?.key ?: if (windows.isEmpty()) "" else language
    }

    private suspend fun speech(pcm: PcmFile, sink: TranscriptSink): List<Span> {
        val spans = mutableListOf<Span>()
        var at = 0L
        while (at < pcm.durationMs) {
            currentCoroutineContext().ensureActive()
            val end = minOf(at + SPEECH_BLOCK_MS, pcm.durationMs)
            for (s in engine.speech(pcm.read(at, end))) {
                val shifted = Span(s.startMs + at, minOf(s.endMs + at, end))
                val last = spans.lastOrNull()
                if (last != null && shifted.startMs - last.endMs < 300) spans[spans.lastIndex] = last.copy(endMs = shifted.endMs)
                else spans += shifted
            }
            at = end
            if (sink.checkpoint == 0L) sink.stage(SPEECH_SHARE * at / pcm.durationMs, "Finding speech")
        }
        return spans
    }

    private fun detect(pcm: PcmFile, windows: List<Window>, index: Int, audio: FloatArray, current: String): String {
        val sum = HashMap<String, Float>()
        engine.languages(audio).forEach { (k, v) -> sum.merge(k, v, Float::plus) }
        val first = LanguageChooser.choose(sum, preferred)
        // The opening "hello, hello" is short; the next window has more to go on.
        val next = windows.getOrNull(index + 1)
        if (current.isEmpty() && next != null && (first == null || sum.getValue(first) < 0.9f)) {
            engine.languages(pcm.read(next.startMs, next.endMs)).forEach { (k, v) -> sum.merge(k, v, Float::plus) }
            sum.replaceAll { _, v -> v / 2 }
        }
        val chosen = LanguageChooser.choose(sum, preferred) ?: return current.ifEmpty { "en" }
        // Once settled, only a clear change counts.
        return if (current.isNotEmpty() && chosen != current && sum.getValue(chosen) < 0.8f) current else chosen
    }

    private suspend fun recognize(audio: FloatArray, language: String, window: Window): List<Segment> {
        val bytes = engine.transcribe(audio, language)
        if (bytes == null) {
            currentCoroutineContext().ensureActive()
            throw CancellationException("transcription stopped")
        }
        return HallucinationFilter.clean(NativeTranscript.parse(bytes, window.startMs, window.endMs).segments)
    }

    private fun confidence(segments: List<Segment>): Float {
        val length = segments.sumOf { it.text.length }.takeIf { it > 0 } ?: return 0f
        return segments.fold(0f) { a, s -> a + s.confidence * s.text.length } / length
    }

    private fun unsure(segments: List<Segment>) = segments.isNotEmpty() && confidence(segments) < 0.55f

    private companion object {
        const val RECHECK = 12
        const val TELLING_MS = 5_000L
        const val SPEECH_BLOCK_MS = 300_000L
        const val SPEECH_SHARE = 0.04f
    }
}
