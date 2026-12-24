package org.pocketlibre.core.transcript

data class Word(val startMs: Long, val endMs: Long, val text: String, val p: Float = 1f)

data class Segment(
    val startMs: Long,
    val endMs: Long,
    val text: String,
    val words: List<Word> = emptyList(),
    val noSpeech: Float = 0f,
    val confidence: Float = 1f,
)

data class Span(val startMs: Long, val endMs: Long) {
    val length: Long get() = endMs - startMs
    fun overlap(other: Span): Long = (minOf(endMs, other.endMs) - maxOf(startMs, other.startMs)).coerceAtLeast(0)
}

/**
 * One piece of audio to transcribe. When [overlapMs] is positive, its first
 * part repeats the end of the window before it, because speech went on across
 * the cut.
 */
data class Window(val startMs: Long, val endMs: Long, val overlapMs: Long = 0)

/**
 * Splits speech into windows Whisper can take in one go (30 s at most).
 *
 * Cuts go into pauses where there are any. Speech that runs on without one is
 * cut anyway, with an overlap that [BoundaryMerger] resolves. Long silences
 * are skipped, so Whisper is never asked to describe nothing.
 */
object WindowPlanner {
    const val MAX_WINDOW_MS = 28_000L
    const val OVERLAP_MS = 3_000L
    const val MAX_GAP_MS = 6_000L

    fun plan(speech: List<Span>, totalMs: Long): List<Window> {
        val pieces = mutableListOf<Window>()
        for (span in speech.sortedBy { it.startMs }) {
            val start = span.startMs.coerceIn(0, totalMs)
            val end = span.endMs.coerceIn(0, totalMs)
            if (end - start <= 0) continue
            var from = start
            var overlap = 0L
            while (end - from > MAX_WINDOW_MS) {
                pieces += Window(from, from + MAX_WINDOW_MS, overlap)
                from = from + MAX_WINDOW_MS - OVERLAP_MS
                overlap = OVERLAP_MS
            }
            pieces += Window(from, end, overlap)
        }
        val out = mutableListOf<Window>()
        for (piece in pieces) {
            val last = out.lastOrNull()
            if (last != null && piece.overlapMs == 0L &&
                piece.startMs - last.endMs <= MAX_GAP_MS && piece.endMs - last.startMs <= MAX_WINDOW_MS
            ) {
                out[out.lastIndex] = last.copy(endMs = maxOf(last.endMs, piece.endMs))
            } else {
                out += piece
            }
        }
        return out
    }
}

/** Joins two transcripts of overlapping audio without repeating or losing the words at the seam. */
object BoundaryMerger {
    /** How differently two windows time the same word, usually. */
    private const val SAME_MOMENT_MS = 800L
    private const val NEVER_FURTHER_MS = 2_000L

    /** The cut goes through a word now and then, and what is left of it is heard as another one. */
    private const val TORN_WORDS = 1

    private fun norm(text: String) = text.lowercase().filter { it.isLetterOrDigit() }

    /**
     * Returns [previous] and [next] with the shared words kept once.
     *
     * They are shared only where they end the first and start the second, at the
     * same moment: the same words anywhere else, or at another time, were said
     * again. The longest such run wins; without one, both are cut at the middle
     * of the overlap.
     */
    fun merge(previous: List<Segment>, next: List<Segment>, overlapStart: Long, overlapEnd: Long): Pair<List<Segment>, List<Segment>> {
        if (previous.isEmpty() || next.isEmpty() || overlapEnd <= overlapStart) return previous to next
        val left = previous.flatMap { it.words }.filter { it.endMs > overlapStart - 500 }
        val right = next.flatMap { it.words }.filter { it.startMs < overlapEnd + 500 }
        val middle = (overlapStart + overlapEnd) / 2
        var best = Triple(0, -1, -1) // length, index in left, index in right
        var apart = Long.MAX_VALUE
        for (i in left.indices) for (j in 0..minOf(TORN_WORDS, right.lastIndex)) {
            var n = 0
            while (i + n < left.size && j + n < right.size &&
                norm(left[i + n].text).let { it.isNotEmpty() && it == norm(right[j + n].text) }
            ) n++
            if (n == 0 || i + n < left.size - TORN_WORDS) continue
            val difference = kotlin.math.abs(left[i].startMs - right[j].startMs)
            // Nobody says a phrase again before it is over, so a long one may be further off and still be the same.
            val length = maxOf(left[i + n - 1].endMs - left[i].startMs, right[j + n - 1].endMs - right[j].startMs)
            if (difference > SAME_MOMENT_MS && (difference >= length || difference > NEVER_FURTHER_MS)) continue
            if (n > best.first || n == best.first && difference < apart) {
                best = Triple(n, i, j)
                apart = difference
            }
        }
        val kept: List<Segment>
        val rightStart: Long
        if (best.first >= 2 || (best.first == 1 && norm(left[best.second].text).length >= 5)) {
            val leftEnd = left[best.second + best.first - 1].startMs
            kept = cut(previous) { it.startMs <= leftEnd }
            val after = right.getOrNull(best.third + best.first)
            rightStart = after?.startMs ?: Long.MAX_VALUE
        } else {
            kept = cut(previous) { it.startMs <= middle }
            // Where the first has already finished before the middle, the second may start sooner.
            rightStart = minOf(middle + 1, kept.lastOrNull()?.let { it.words.lastOrNull()?.endMs ?: it.endMs } ?: 0)
        }
        // Each window times the words at its edge a little differently, and what comes later must not start earlier.
        val floor = kept.lastOrNull()?.let { it.words.lastOrNull()?.startMs ?: it.startMs } ?: 0
        return kept to cut(next) { it.startMs >= rightStart }.map { it.notBefore(floor) }
    }

    private fun Segment.notBefore(ms: Long) = if (startMs >= ms) this else copy(
        startMs = ms, endMs = maxOf(endMs, ms), words = words.map { it.copy(startMs = maxOf(it.startMs, ms), endMs = maxOf(it.endMs, ms)) },
    )

    private fun cut(segments: List<Segment>, keep: (Word) -> Boolean): List<Segment> = segments.mapNotNull { segment ->
        if (segment.words.isEmpty()) return@mapNotNull segment
        val words = segment.words.filter(keep)
        when {
            words.isEmpty() -> null
            words.size == segment.words.size -> segment
            else -> segment.copy(
                startMs = words.first().startMs,
                endMs = words.last().endMs.coerceAtLeast(words.first().startMs),
                text = words.joinToString("") { it.text }.trim(),
                words = words,
            )
        }
    }
}

/** Removes text Whisper makes up on noise and silence. */
object HallucinationFilter {
    private val NON_SPEECH = Regex("""^[\s\[(*♪].*[])*♪]\s*[.!]?$""")
    private val PHANTOMS = listOf(
        "thank you for watching", "thanks for watching", "please subscribe", "subtitles by", "untertitel der amara",
        "untertitelung des zdf", "untertitel im auftrag des zdf", "untertitelung aufgrund", "vielen dank fürs zuschauen",
        "sottotitoli creati dalla comunità amara", "sottotitoli e revisione a cura di", "grazie per aver guardato", "amara.org",
    )

    fun clean(segments: List<Segment>): List<Segment> {
        val out = mutableListOf<Segment>()
        for (segment in segments) {
            val text = segment.text.trim()
            if (text.none { it.isLetterOrDigit() }) continue
            if (NON_SPEECH.matches(text)) continue
            val low = text.lowercase()
            if (PHANTOMS.any { it in low } && (segment.noSpeech > 0.2f || segment.confidence < 0.6f || "amara" in low)) continue
            if (segment.noSpeech > 0.75f && segment.confidence < 0.45f) continue
            // A decoder stuck in a loop repeats itself; people say things twice, not four times.
            if (out.size >= 2 && out.takeLast(2).all { it.text.trim().equals(text, ignoreCase = true) } && text.length > 3) continue
            out += segment
        }
        return out
    }
}

/** Parses the records the native bridge returns, shifting times to the whole recording. */
object NativeTranscript {
    data class Result(val language: String, val segments: List<Segment>)

    fun parse(bytes: ByteArray, offsetMs: Long, limitMs: Long): Result {
        var language = ""
        val segments = mutableListOf<Segment>()
        var head: List<String>? = null
        val words = mutableListOf<Word>()
        fun finish() {
            val h = head ?: return
            val start = (h[1].toLong() + offsetMs).coerceIn(offsetMs, limitMs)
            val end = (h[2].toLong() + offsetMs).coerceIn(start, limitMs)
            val text = words.joinToString("") { it.text }.trim()
            if (text.isNotEmpty()) {
                // Token times can stray outside their segment by a little.
                var floor = start
                val fixed = words.map { w ->
                    val s = w.startMs.coerceIn(floor, end)
                    val e = w.endMs.coerceIn(s, end)
                    floor = s
                    w.copy(startMs = s, endMs = e)
                }
                segments += Segment(start, end, text, fixed, h[3].toFloat(), h[4].toFloat())
            }
            words.clear()
            head = null
        }
        for (line in String(bytes, Charsets.UTF_8).lineSequence()) {
            val f = line.split('\t')
            when (f[0]) {
                "L" -> language = f.getOrElse(1) { "" }
                "S" -> {
                    finish()
                    if (f.size >= 5) head = f
                }
                "W" -> if (f.size >= 5) words += Word(f[1].toLong() + offsetMs, f[2].toLong() + offsetMs, f[4], f[3].toFloat())
            }
        }
        finish()
        return Result(language, segments)
    }
}

/**
 * Picks the spoken language, favouring the ones this person actually uses.
 *
 * Whisper's own guess on a few seconds of speech is easily thrown off to a
 * neighbouring language. One of the [preferred] languages is chosen unless
 * another is clearly ahead of all of them.
 */
object LanguageChooser {
    fun choose(probabilities: Map<String, Float>, preferred: List<String>): String? {
        val top = probabilities.maxByOrNull { it.value } ?: return null
        val favourite = probabilities.filterKeys { it in preferred }.maxByOrNull { it.value } ?: return top.key
        return if (top.key !in preferred && top.value > 0.6f && top.value > favourite.value * 4) top.key else favourite.key
    }
}
