package org.pocketlibre.core.transcript

import kotlin.math.sqrt

/** Someone (by number, unique within the meeting) talking for a while. */
data class SpeakerTurn(val startMs: Long, val endMs: Long, val speaker: Int)

/** A run of transcript text with one speaker; null when no voice was matched. */
data class SpokenSegment(val segment: Segment, val speaker: Int?, val overlap: Boolean = false)

/**
 * Puts diarization and transcript together by time: every word goes to the
 * voice it overlaps most, and a segment is split where the voice changes.
 */
object SpeakerAssigner {
    private const val NEAR_MS = 400L

    fun assign(segments: List<Segment>, turns: List<SpeakerTurn>): List<SpokenSegment> {
        val sorted = turns.sortedBy { it.startMs }
        return segments.flatMap { segment -> split(segment, sorted) }
    }

    private fun split(segment: Segment, turns: List<SpeakerTurn>): List<SpokenSegment> {
        val nearby = turns.filter { it.endMs > segment.startMs - NEAR_MS && it.startMs < segment.endMs + NEAR_MS }
        if (segment.words.isEmpty()) {
            val (speaker, overlap) = match(Span(segment.startMs, segment.endMs), nearby)
            return listOf(SpokenSegment(segment, speaker, overlap))
        }
        val labels = segment.words.map { match(Span(it.startMs, maxOf(it.endMs, it.startMs + 1)), nearby) }.toMutableList()
        // A single word given to someone else in the middle of a sentence is
        // timing noise far more often than an interjection.
        for (i in 1 until labels.lastIndex) {
            val before = labels[i - 1].first
            if (before != null && before == labels[i + 1].first && labels[i].first != before) {
                labels[i] = before to labels[i].second
            }
        }
        // Words between turns follow the sentence they are in.
        for (i in labels.indices) if (labels[i].first == null) {
            val neighbour = labels.getOrNull(i - 1)?.first ?: labels.drop(i).firstNotNullOfOrNull { it.first }
            labels[i] = neighbour to labels[i].second
        }
        val out = mutableListOf<SpokenSegment>()
        var from = 0
        for (i in 1..labels.size) {
            if (i < labels.size && labels[i].first == labels[from].first) continue
            val words = segment.words.subList(from, i)
            val part = if (words.size == segment.words.size) segment else segment.copy(
                startMs = words.first().startMs,
                endMs = maxOf(words.last().endMs, words.first().startMs),
                text = words.joinToString("") { it.text }.trim(),
                words = words.toList(),
            )
            if (part.text.isNotEmpty()) {
                out += SpokenSegment(part, labels[from].first, labels.subList(from, i).count { it.second } * 2 > i - from)
            }
            from = i
        }
        return out
    }

    private fun match(span: Span, turns: List<SpeakerTurn>): Pair<Int?, Boolean> {
        val overlaps = HashMap<Int, Long>()
        for (t in turns) {
            val o = span.overlap(Span(t.startMs, t.endMs))
            if (o > 0) overlaps.merge(t.speaker, o, Long::plus)
        }
        val best = overlaps.maxByOrNull { it.value }
        if (best != null) {
            val second = overlaps.filterKeys { it != best.key }.maxOfOrNull { it.value } ?: 0
            return best.key to (second * 2 > best.value)
        }
        val nearest = turns.minByOrNull { minOf(kotlin.math.abs(it.startMs - span.endMs), kotlin.math.abs(span.startMs - it.endMs)) }
        val distance = nearest?.let { minOf(kotlin.math.abs(it.startMs - span.endMs), kotlin.math.abs(span.startMs - it.endMs)) }
        return (if (distance != null && distance <= NEAR_MS) nearest.speaker else null) to false
    }
}

/**
 * Long recordings are diarized a stretch at a time to bound memory; this
 * recognizes the same voice across stretches by comparing voice embeddings.
 */
object VoiceLinker {
    data class Voice(val stretch: Int, val local: Int, val embedding: FloatArray, val speechMs: Long)

    /** Two voices told apart inside one stretch are only merged when they are at least [same] alike. */
    fun link(voices: List<Voice>, threshold: Float = 0.5f, same: Float = 0.8f): Map<Pair<Int, Int>, Int> {
        class Cluster(val members: MutableList<Voice>) {
            val stretches get() = members.map { it.stretch }.toSet()
            fun centroid(): FloatArray {
                val sum = FloatArray(members.first().embedding.size)
                for (m in members) {
                    val n = normalize(m.embedding)
                    val weight = sqrt(m.speechMs.coerceAtLeast(1).toFloat())
                    for (i in sum.indices) sum[i] += n[i] * weight
                }
                return normalize(sum)
            }
        }
        val clusters = voices.map { Cluster(mutableListOf(it)) }.toMutableList()
        while (clusters.size > 1) {
            var best: Triple<Int, Int, Float>? = null
            val centers = clusters.map { it.centroid() }
            for (i in clusters.indices) for (j in i + 1 until clusters.size) {
                val s = dot(centers[i], centers[j])
                val needed = if (clusters[i].stretches.any { it in clusters[j].stretches }) same else threshold
                if (s >= needed && (best == null || s > best.third)) best = Triple(i, j, s)
            }
            val (i, j) = best ?: break
            clusters[i].members += clusters[j].members
            clusters.removeAt(j)
        }
        val order = clusters.sortedBy { c -> c.members.minOf { it.stretch * 1000 + it.local } }
        return buildMap {
            order.forEachIndexed { id, cluster -> cluster.members.forEach { put(it.stretch to it.local, id) } }
        }
    }

    private fun normalize(v: FloatArray): FloatArray {
        val n = sqrt(v.fold(0f) { a, x -> a + x * x }).takeIf { it > 0 } ?: return v
        return FloatArray(v.size) { v[it] / n }
    }

    private fun dot(a: FloatArray, b: FloatArray): Float {
        var s = 0f
        for (i in a.indices) s += a[i] * b[i]
        return s
    }
}

/** Numbers voices in the order they first speak, so "Speaker 1" opens the meeting. */
fun renumberBySpeakingOrder(turns: List<SpeakerTurn>): List<SpeakerTurn> {
    val ids = LinkedHashMap<Int, Int>()
    return turns.sortedBy { it.startMs }.map { it.copy(speaker = ids.getOrPut(it.speaker) { ids.size }) }
}
