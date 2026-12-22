package org.pocketlibre.android.protocol

/**
 * Pocket BLE protocol constants.
 * Authoritative source: PROTOCOL.md and src/pocket_libre/protocol.py at
 * upstream revision recorded in docs/android/UPSTREAM_REVISION.md.
 */
object ProtocolConstants {
    const val DEVICE_NAME_PREFIX = "PKT01"
    val ADVERTISED_SERVICES = listOf("5536", "2222")

    const val BATTERY_SERVICE = "0000180f-0000-1000-8000-00805f9b34fb"
    const val BATTERY_LEVEL_CHAR = "00002a19-0000-1000-8000-00805f9b34fb"

    const val AUDIO_SERVICE = "001120a0-2233-4455-6677-889912345678"
    const val AUDIO_WRITE_CHAR = "001120a2-2233-4455-6677-889912345678"
    const val AUDIO_DATA_CHAR = "001120a1-2233-4455-6677-889912345678"
    const val AUDIO_META_CHAR = "001120a3-2233-4455-6677-889912345678"

    /** Commands are written to A3; replies notify on A3; MP3 notifies on A1. */
    const val CMD_WRITE_CHAR = AUDIO_META_CHAR
    const val CMD_NOTIFY_CHAR = AUDIO_META_CHAR
    const val AUDIO_NOTIFY_CHAR = AUDIO_DATA_CHAR

    const val CMD_PREFIX = "APP&"
    const val RSP_PREFIX = "MCU&"

    val MP3_SYNC_WORD = byteArrayOf(0xFF.toByte(), 0xF3.toByte())
    val MP3_FRAME_HEADER = byteArrayOf(0xFF.toByte(), 0xF3.toByte(), 0x48, 0xC4.toByte())

    const val DEFAULT_SAMPLE_RATE = 16_000
    const val DEFAULT_CHANNELS = 1
    const val DEFAULT_BITRATE_KBPS = 32
    const val BYTES_PER_SECOND = 4_000
    const val BLE_BLOCK_SIZE = 4_096

    const val WIFI_STATUS_OFF = 0
    const val WIFI_STATUS_CLIENT_JOINED = 1
    const val WIFI_STATUS_WAITING_FOR_CLIENT = 2
    const val WIFI_STATUS_STARTING = 3

    const val TRANSFER_HOST = "192.168.200.1"
    const val TRANSFER_PORT = 8475
    val END_MARKER = hexToBytes("ba5a028f04ba5a028f04")

    val FILES_PER_AP_SESSION = mapOf("1.7" to 1, "1.8" to 2)
    const val DEFAULT_FILES_PER_AP_SESSION = 1

    private fun hexToBytes(hex: String): ByteArray {
        require(hex.length % 2 == 0)
        return ByteArray(hex.length / 2) { i ->
            hex.substring(i * 2, i * 2 + 2).toInt(16).toByte()
        }
    }
}
