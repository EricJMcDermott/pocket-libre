package org.pocketlibre.android.protocol

/**
 * Assembles BLE audio notifications into an MP3 payload.
 *
 * Firmware 1.8.9 sends the short notification that closes every 4096-byte block
 * twice. The announced MCU&U& size counts both copies. Drop a notification only
 * when it is byte-identical to the short closing packet of a completed block.
 */
class BleAudioAssembler(
    private val blockSize: Int = ProtocolConstants.BLE_BLOCK_SIZE,
) {
    private val audio = ArrayList<Byte>()
    private var blockFill = 0
    private var blockTail: ByteArray? = null
    private var maxPacket = 0

    var receivedSize: Int = 0
        private set
    var duplicateBytes: Int = 0
        private set
    var keptSize: Int
        get() = audio.size
        private set

    fun reset() {
        audio.clear()
        blockFill = 0
        blockTail = null
        maxPacket = 0
        receivedSize = 0
        duplicateBytes = 0
    }

    fun accept(packet: ByteArray) {
        receivedSize += packet.size
        val tail = blockTail
        blockTail = null
        if (tail != null && packet.contentEquals(tail)) {
            duplicateBytes += packet.size
            return
        }
        for (b in packet) audio.add(b)
        maxPacket = maxOf(maxPacket, packet.size)
        blockFill += packet.size
        if (blockFill == blockSize && packet.size < maxPacket) {
            blockTail = packet.copyOf()
        }
        blockFill %= blockSize
    }

    fun toByteArray(): ByteArray = ByteArray(audio.size) { audio[it] }

    fun trimToSyncWord(): ByteArray {
        val data = toByteArray()
        val sync = ProtocolConstants.MP3_SYNC_WORD
        val start = indexOf(data, sync)
        return if (start > 0) data.copyOfRange(start, data.size) else data
    }

    companion object {
        fun indexOf(data: ByteArray, pattern: ByteArray): Int {
            if (pattern.isEmpty() || data.size < pattern.size) return -1
            outer@ for (i in 0..data.size - pattern.size) {
                for (j in pattern.indices) {
                    if (data[i + j] != pattern[j]) continue@outer
                }
                return i
            }
            return -1
        }

        /** Split audio as the device does for golden tests. */
        fun splitBlocks(audio: ByteArray, duplicate: Boolean, mtuPayload: Int = 244): List<ByteArray> {
            val chunks = ArrayList<ByteArray>()
            var start = 0
            while (start < audio.size) {
                val end = minOf(start + ProtocolConstants.BLE_BLOCK_SIZE, audio.size)
                val block = audio.copyOfRange(start, end)
                val packets = ArrayList<ByteArray>()
                var i = 0
                while (i < block.size) {
                    val pEnd = minOf(i + mtuPayload, block.size)
                    packets += block.copyOfRange(i, pEnd)
                    i = pEnd
                }
                chunks.addAll(packets)
                if (duplicate && block.size == ProtocolConstants.BLE_BLOCK_SIZE && packets.isNotEmpty()) {
                    chunks += packets.last().copyOf()
                }
                start = end
            }
            return chunks
        }
    }
}
