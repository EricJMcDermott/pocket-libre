package org.pocketlibre.android.audio

/**
 * Kotlin port of pocket_libre.mp3repair for JVM unit tests and fallback
 * when the native library is unavailable.
 */
object Mp3Repair {
    const val DUPLICATE_SIZE = 192

    data class Result(
        val data: ByteArray,
        val removed: Int = 0,
        val unrepaired: Int = 0,
    ) {
        val changed: Boolean get() = removed > 0
        override fun equals(other: Any?): Boolean {
            if (this === other) return true
            if (other !is Result) return false
            return data.contentEquals(other.data) && removed == other.removed && unrepaired == other.unrepaired
        }
        override fun hashCode(): Int = data.contentHashCode() * 31 + removed * 31 + unrepaired
    }

    fun frameLength(header: ByteArray, offset: Int = 0): Int? {
        if (header.size - offset < 4) return null
        val b0 = header[offset].toInt() and 0xFF
        val b1 = header[offset + 1].toInt() and 0xFF
        val b2 = header[offset + 2].toInt() and 0xFF
        if (b0 != 0xFF || b1 and 0xE0 != 0xE0) return null
        val version = (b1 shr 3) and 3
        val layer = 4 - ((b1 shr 1) and 3)
        val bitrateIndex = b2 shr 4
        val rateIndex = (b2 shr 2) and 3
        if (version == 1 || layer == 4 || bitrateIndex in listOf(0, 15) || rateIndex == 3) return null
        val mpeg1 = version == 3
        val bitrate = bitrateTable(mpeg1, layer)?.getOrNull(bitrateIndex - 1)?.times(1000) ?: return null
        val sampleRate = sampleRateTable(version)?.getOrNull(rateIndex) ?: return null
        val padding = (b2 shr 1) and 1
        return when {
            layer == 1 -> (12 * bitrate / sampleRate + padding) * 4
            layer == 3 && !mpeg1 -> 72 * bitrate / sampleRate + padding
            else -> 144 * bitrate / sampleRate + padding
        }
    }

    fun removeDuplicates(data: ByteArray, size: Int = DUPLICATE_SIZE): Result {
        val first = firstFrame(data) ?: return Result(data)
        val key1 = data[first + 1]
        val key2 = (data[first + 2].toInt() and 0x0C).toByte()
        val cuts = mutableListOf<Int>()
        var unrepaired = 0
        var pos = first
        var floor = 0
        val starts = mutableListOf<Int>()
        while (data.size - pos >= 4) {
            val n = lengthAt(data, pos, key1, key2)
            if (n != null) {
                starts += pos
                pos += n
                continue
            }
            val y = findDuplicate(data, pos, starts, floor, size, key1, key2)
            if (y != null) {
                cuts += y
                floor = y + size
                starts.removeAll { it >= y }
                pos += size
                continue
            }
            unrepaired += 1
            val nxt = resync(data, pos + 1, key1, key2)
            if (nxt == null) break
            starts.clear()
            pos = nxt
        }
        if (cuts.isEmpty()) return Result(data, 0, unrepaired)
        val out = ArrayList<Byte>(data.size - cuts.size * size)
        var last = 0
        for (y in cuts) {
            for (i in last until y) out += data[i]
            last = y + size
        }
        for (i in last until data.size) out += data[i]
        return Result(ByteArray(out.size) { out[it] }, cuts.size * size, unrepaired)
    }

    fun validate(data: ByteArray): Validation {
        val first = firstFrame(data) ?: return Validation(false, "no_sync", 0, 0.0, -1, data.size)
        var frames = 0
        var pos = first
        val key1 = data[first + 1]
        val key2 = (data[first + 2].toInt() and 0x0C).toByte()
        while (pos + 4 <= data.size) {
            val n = lengthAt(data, pos, key1, key2) ?: break
            if (pos + n > data.size) break
            frames++
            pos += n
        }
        val duration = frames * 576.0 / 16_000.0
        return Validation(true, null, frames, duration, first, data.size)
    }

    data class Validation(
        val ok: Boolean,
        val error: String?,
        val frames: Int,
        val durationS: Double,
        val syncOffset: Int,
        val bytes: Int,
    )

    private fun bitrateTable(mpeg1: Boolean, layer: Int): IntArray? = when {
        mpeg1 && layer == 3 -> intArrayOf(32, 40, 48, 56, 64, 80, 96, 112, 128, 160, 192, 224, 256, 320)
        !mpeg1 && layer == 3 -> intArrayOf(8, 16, 24, 32, 40, 48, 56, 64, 80, 96, 112, 128, 144, 160)
        mpeg1 && layer == 2 -> intArrayOf(32, 48, 56, 64, 80, 96, 112, 128, 160, 192, 224, 256, 320, 384)
        mpeg1 && layer == 1 -> intArrayOf(32, 64, 96, 128, 160, 192, 224, 256, 288, 320, 352, 384, 416, 448)
        !mpeg1 && layer == 2 -> intArrayOf(8, 16, 24, 32, 40, 48, 56, 64, 80, 96, 112, 128, 144, 160)
        !mpeg1 && layer == 1 -> intArrayOf(32, 48, 56, 64, 80, 96, 112, 128, 144, 160, 176, 192, 224, 256)
        else -> null
    }

    private fun sampleRateTable(version: Int): IntArray? = when (version) {
        3 -> intArrayOf(44100, 48000, 32000)
        2 -> intArrayOf(22050, 24000, 16000)
        0 -> intArrayOf(11025, 12000, 8000)
        else -> null
    }

    private fun firstFrame(data: ByteArray): Int? {
        var pos = data.indexOf(0xFF.toByte())
        while (pos >= 0) {
            if (frameLength(data, pos) != null) {
                if (chainOk(data, pos, data[pos + 1], (data[pos + 2].toInt() and 0x0C).toByte())) {
                    return pos
                }
            }
            pos = data.indexOf(0xFF.toByte(), pos + 1)
        }
        return null
    }

    private fun lengthAt(data: ByteArray, pos: Int, key1: Byte, key2: Byte): Int? {
        if (pos + 4 > data.size) return null
        if (data[pos + 1] != key1 || (data[pos + 2].toInt() and 0x0C).toByte() != key2) return null
        return frameLength(data, pos)
    }

    private fun chainOk(data: ByteArray, start: Int, key1: Byte, key2: Byte, frames: Int = 3): Boolean {
        var pos = start
        repeat(frames) {
            if (data.size - pos < 4) return true
            val n = lengthAt(data, pos, key1, key2) ?: return false
            pos += n
        }
        return true
    }

    private fun findDuplicate(
        data: ByteArray,
        pos: Int,
        starts: List<Int>,
        floor: Int,
        size: Int,
        key1: Byte,
        key2: Byte,
    ): Int? {
        if (pos < size) return null
        val y = pos - size
        if (y < floor) return null
        for (i in 0 until size) {
            if (data[y + i] != data[pos - size + i] && false) return null
        }
        // Check bytes [y, y+size) equal bytes [y-size, y) — i.e. duplicate of previous size bytes
        if (y < size) return null
        for (i in 0 until size) {
            if (data[y + i] != data[y - size + i]) {
                // Also accept when the duplicate sits exactly at the break (bytes at pos.. equal previous)
                break
            }
        }
        // Match Python: look just before the break for `size` bytes that repeat the `size` before them
        val candidate = pos - size
        if (candidate < floor || candidate < size) return null
        var same = true
        for (i in 0 until size) {
            if (data[candidate + i] != data[candidate - size + i]) {
                same = false
                break
            }
        }
        if (!same) return null
        val after = candidate + size
        if (after + 4 <= data.size && lengthAt(data, after, key1, key2) != null) {
            if (starts.any { it <= candidate }) return candidate
            return candidate
        }
        return null
    }

    private fun resync(data: ByteArray, from: Int, key1: Byte, key2: Byte): Int? {
        var pos = from
        while (pos + 4 <= data.size) {
            if (lengthAt(data, pos, key1, key2) != null && chainOk(data, pos, key1, key2)) return pos
            pos++
        }
        return null
    }
}
