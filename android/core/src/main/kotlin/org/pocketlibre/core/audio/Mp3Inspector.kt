package org.pocketlibre.core.audio

import java.io.File
import java.io.RandomAccessFile

/** What walking an MP3's frames found. */
data class Mp3Report(
    val frames: Long,
    val durationMs: Long,
    val sampleRate: Int,
    val channels: Int,
    /** Places where the next frame wasn't where the last one said it would be. */
    val breaks: Int,
    val firstFrame: Long,
    /** Bytes after the last whole frame: a file cut in the middle of one has some. */
    val trailing: Long,
) {
    val playable: Boolean get() = frames >= 3
}

/**
 * Walks the MPEG audio frame chain without loading the file into memory.
 *
 * It checks that a transfer produced real, contiguous MP3 and how long it
 * plays; it never changes the file.
 */
object Mp3Inspector {
    private data class Frame(val length: Int, val samples: Int, val sampleRate: Int, val channels: Int, val key: Int)

    private val BITRATES = mapOf(
        (true to 1) to intArrayOf(32, 64, 96, 128, 160, 192, 224, 256, 288, 320, 352, 384, 416, 448),
        (true to 2) to intArrayOf(32, 48, 56, 64, 80, 96, 112, 128, 160, 192, 224, 256, 320, 384),
        (true to 3) to intArrayOf(32, 40, 48, 56, 64, 80, 96, 112, 128, 160, 192, 224, 256, 320),
        (false to 1) to intArrayOf(32, 48, 56, 64, 80, 96, 112, 128, 144, 160, 176, 192, 224, 256),
        (false to 2) to intArrayOf(8, 16, 24, 32, 40, 48, 56, 64, 80, 96, 112, 128, 144, 160),
        (false to 3) to intArrayOf(8, 16, 24, 32, 40, 48, 56, 64, 80, 96, 112, 128, 144, 160),
    )
    private val SAMPLE_RATES = mapOf(
        3 to intArrayOf(44100, 48000, 32000),
        2 to intArrayOf(22050, 24000, 16000),
        0 to intArrayOf(11025, 12000, 8000),
    )

    private fun parse(b0: Int, b1: Int, b2: Int, b3: Int): Frame? {
        if (b0 != 0xFF || b1 and 0xE0 != 0xE0) return null
        val version = (b1 shr 3) and 3
        val layer = 4 - ((b1 shr 1) and 3)
        val bitrateIndex = b2 shr 4
        val rateIndex = (b2 shr 2) and 3
        if (version == 1 || layer == 4 || bitrateIndex == 0 || bitrateIndex == 15 || rateIndex == 3) return null
        val mpeg1 = version == 3
        val bitrate = BITRATES.getValue(mpeg1 to layer)[bitrateIndex - 1] * 1000
        val rate = SAMPLE_RATES.getValue(version)[rateIndex]
        val padding = (b2 shr 1) and 1
        val length = when {
            layer == 1 -> (12 * bitrate / rate + padding) * 4
            layer == 3 && !mpeg1 -> 72 * bitrate / rate + padding
            else -> 144 * bitrate / rate + padding
        }
        val samples = when {
            layer == 1 -> 384
            layer == 3 && !mpeg1 -> 576
            else -> 1152
        }
        val channels = if ((b3 shr 6) and 3 == 3) 1 else 2
        return Frame(length, samples, rate, channels, (b1 shl 8) or (b2 and 0x0C))
    }

    private class Reader(private val file: RandomAccessFile) {
        val size = file.length()
        private val buffer = ByteArray(1 shl 16)
        private var start = -1L
        private var length = 0

        fun byte(pos: Long): Int {
            if (pos < 0 || pos >= size) return -1
            if (start < 0 || pos < start || pos >= start + length) {
                start = pos
                file.seek(pos)
                length = file.read(buffer).coerceAtLeast(0)
                if (length == 0) return -1
            }
            return buffer[(pos - start).toInt()].toInt() and 0xFF
        }

        fun frame(pos: Long): Frame? {
            if (pos + 4 > size) return null
            return parse(byte(pos), byte(pos + 1), byte(pos + 2), byte(pos + 3))
        }
    }

    private fun chainOk(r: Reader, from: Long, key: Int): Boolean {
        var pos = from
        repeat(3) {
            if (r.size - pos < 4) return true
            val f = r.frame(pos)?.takeIf { it.key == key } ?: return false
            pos += f.length
        }
        return true
    }

    private fun findFrame(r: Reader, from: Long, key: Int?): Long? {
        var pos = from
        while (pos + 4 <= r.size) {
            if (r.byte(pos) == 0xFF) {
                val f = r.frame(pos)
                if (f != null && (key == null || f.key == key) && chainOk(r, pos, f.key)) return pos
            }
            pos++
        }
        return null
    }

    private fun skipId3(r: Reader): Long {
        if (r.byte(0) != 'I'.code || r.byte(1) != 'D'.code || r.byte(2) != '3'.code) return 0
        val size = (6..9).fold(0L) { acc, i -> (acc shl 7) or (r.byte(i.toLong()).toLong() and 0x7F) }
        return 10 + size
    }

    fun inspect(file: File): Mp3Report = RandomAccessFile(file, "r").use { raf ->
        val r = Reader(raf)
        val first = findFrame(r, skipId3(r), null)
            ?: return Mp3Report(0, 0, 0, 0, 0, -1, r.size)
        val head = r.frame(first)!!
        var pos = first
        var end = first
        var frames = 0L
        var breaks = 0
        while (r.size - pos >= 4) {
            val f = r.frame(pos)?.takeIf { it.key == head.key }
            if (f == null) {
                // An ID3v1 tag at the end is not damage.
                if (r.byte(pos) == 'T'.code && r.byte(pos + 1) == 'A'.code && r.byte(pos + 2) == 'G'.code && r.size - pos == 128L) {
                    end = r.size
                    break
                }
                val next = findFrame(r, pos + 1, head.key) ?: break
                breaks++
                pos = next
                continue
            }
            if (pos + f.length > r.size) break
            frames++
            pos += f.length
            end = pos
        }
        Mp3Report(
            frames = frames,
            durationMs = frames * head.samples * 1000 / head.sampleRate,
            sampleRate = head.sampleRate,
            channels = head.channels,
            breaks = breaks,
            firstFrame = first,
            trailing = r.size - end,
        )
    }
}
