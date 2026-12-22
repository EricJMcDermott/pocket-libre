package org.pocketlibre.core.transcript

import java.io.Closeable
import java.io.File
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder

/** 16 kHz mono 16-bit audio on disk, read a stretch at a time so length never costs memory. */
class PcmFile(file: File) : Closeable {
    private val raf = RandomAccessFile(file, "r")
    val samples: Long = raf.length() / 2
    val durationMs: Long get() = samples * 1000 / SAMPLE_RATE

    @Synchronized
    fun read(startMs: Long, endMs: Long): FloatArray {
        val from = (startMs * SAMPLE_RATE / 1000).coerceIn(0, samples)
        val to = (endMs * SAMPLE_RATE / 1000).coerceIn(from, samples)
        val bytes = ByteArray(((to - from) * 2).toInt())
        raf.seek(from * 2)
        raf.readFully(bytes)
        val shorts = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN).asShortBuffer()
        return FloatArray(shorts.remaining()) { shorts.get(it) / 32768f }
    }

    override fun close() = raf.close()

    companion object {
        const val SAMPLE_RATE = 16_000
    }
}

/**
 * Converts decoder output to 16 kHz mono as it arrives, keeping position
 * across calls so times stay exact however long the recording is.
 */
class MonoResampler(private val inputRate: Int, private val channels: Int, private val out: (ShortArray, Int) -> Unit) {
    private val step = inputRate.toDouble() / PcmFile.SAMPLE_RATE
    // A box filter as wide as one output sample keeps speech free of aliasing when going down.
    private val width = maxOf(1.0, step)
    private var pending = FloatArray(0)
    private var consumed = 0L
    private var next = 0L
    var produced = 0L
        private set

    fun accept(input: java.nio.ShortBuffer) {
        val frames = input.remaining() / channels
        val merged = FloatArray(pending.size + frames)
        pending.copyInto(merged)
        for (f in 0 until frames) {
            var sum = 0f
            for (c in 0 until channels) sum += input.get()
            merged[pending.size + f] = sum / channels
        }
        emit(merged, last = false)
    }

    fun finish() = emit(pending, last = true)

    private fun emit(data: FloatArray, last: Boolean) {
        val result = ShortArray((data.size / step).toInt() + 2)
        var n = 0
        while (true) {
            val center = next * step - consumed
            val value: Float
            if (step == 1.0) {
                val i = center.toInt()
                if (i >= data.size) break
                value = data[i]
            } else {
                val from = center
                val to = center + width
                if (to >= data.size && !(last && from < data.size)) break
                if (step < 1) {
                    val i = from.toInt()
                    val t = (from - i).toFloat()
                    value = data[i] * (1 - t) + data[minOf(i + 1, data.size - 1)] * t
                } else {
                    var sum = 0.0
                    var weight = 0.0
                    var i = from.toInt()
                    while (i < to && i < data.size) {
                        val w = minOf(to, i + 1.0) - maxOf(from, i.toDouble())
                        sum += data[i] * w
                        weight += w
                        i++
                    }
                    value = (sum / weight).toFloat()
                }
            }
            if (n == result.size) break
            result[n++] = value.toInt().coerceIn(-32768, 32767).toShort()
            next++
        }
        if (n > 0) out(result, n)
        produced += n
        val drop = (next * step - consumed).toInt().coerceIn(0, data.size)
        pending = data.copyOfRange(drop, data.size)
        consumed += drop
        if (!last && n == result.size && pending.size > step * 2) emit(pending, last = false)
    }
}

/** Loudness peaks for the waveform, one per [BUCKET_MS]. */
class PeakMeter {
    private val peaks = java.io.ByteArrayOutputStream()
    private var count = 0
    private var peak = 0

    fun accept(samples: ShortArray, n: Int) {
        for (i in 0 until n) {
            val v = kotlin.math.abs(samples[i].toInt())
            if (v > peak) peak = v
            if (++count == BUCKET) flush()
        }
    }

    private fun flush() {
        // Square root: quiet speech stays visible next to a loud laugh.
        peaks.write((sqrtByte(peak)))
        peak = 0
        count = 0
    }

    private fun sqrtByte(v: Int) = (kotlin.math.sqrt(v.coerceAtMost(32767) / 32767.0) * 255).toInt()

    fun finish(): ByteArray {
        if (count > 0) flush()
        return peaks.toByteArray()
    }

    companion object {
        const val BUCKET_MS = 50
        private const val BUCKET = PcmFile.SAMPLE_RATE * BUCKET_MS / 1000

        /** Reduces stored peaks to [bars] values between 0 and 1. */
        fun bars(peaks: ByteArray, bars: Int): FloatArray {
            if (peaks.isEmpty() || bars <= 0) return FloatArray(maxOf(bars, 0))
            val raw = FloatArray(bars) { b ->
                val from = (b.toLong() * peaks.size / bars).toInt()
                val to = ((b + 1L) * peaks.size / bars).toInt().coerceAtLeast(from + 1).coerceAtMost(peaks.size)
                var max = 0
                for (i in from until to) max = maxOf(max, peaks[i].toInt() and 0xFF)
                max / 255f
            }
            val top = raw.max().coerceAtLeast(0.15f)
            return FloatArray(bars) { raw[it] / top }
        }
    }
}
