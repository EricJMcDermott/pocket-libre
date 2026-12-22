package org.pocketlibre.core.protocol

import java.time.LocalDateTime
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.time.format.DateTimeParseException
import java.util.UUID

/** Constants of the recorder's ASCII protocol, from the reference client and PROTOCOL.md. */
object Pocket {
    const val NAME_PREFIX = "PKT01"
    val ADVERTISED_SERVICES: List<UUID> = listOf(shortUuid("5536"), shortUuid("2222"))

    val SERVICE: UUID = UUID.fromString("001120a0-2233-4455-6677-889912345678")
    val AUDIO: UUID = UUID.fromString("001120a1-2233-4455-6677-889912345678")

    /** Commands are written here, and `MCU&` replies are notified here. */
    val COMMAND: UUID = UUID.fromString("001120a3-2233-4455-6677-889912345678")
    val CCCD: UUID = shortUuid("2902")

    /** A Bluetooth transfer sends the file in blocks of this size. */
    const val BLE_BLOCK_SIZE = 4096

    /** 32 kbit/s MP3. The listing carries seconds, so this only ever gives an estimate. */
    const val BYTES_PER_SECOND = 4000L

    const val TRANSFER_HOST = "192.168.200.1"
    const val TRANSFER_PORT = 8475
    val END_MARKER: ByteArray = byteArrayOf(
        0xba.toByte(), 0x5a, 0x02, 0x8f.toByte(), 0x04, 0xba.toByte(), 0x5a, 0x02, 0x8f.toByte(), 0x04,
    )

    private const val KEY_ALPHABET = "ABCDEFGHIJKLMNOPQRSTUVWXYZ0123456789"
    private val SAFE_ID = Regex("^[A-Za-z0-9._-]+$")

    fun newSessionKey(random: java.security.SecureRandom = java.security.SecureRandom()): String =
        String(CharArray(16) { KEY_ALPHABET[random.nextInt(KEY_ALPHABET.length)] })

    fun isValidSessionKey(key: String): Boolean =
        key.length == 16 && key.all { it in 'A'..'Z' || it in 'a'..'z' || it in '0'..'9' }

    /** The recorder is not a trusted input: names it reports become file names and commands. */
    fun isSafeId(value: String): Boolean = value != "." && value != ".." && SAFE_ID.matches(value)

    /** `1.8.9` -> `1.8`. */
    fun firmwareLine(firmware: String): String = firmware.trim().split(".").take(2).joinToString(".")

    fun shortUuid(short: String): UUID = UUID.fromString("0000$short-0000-1000-8000-00805f9b34fb")
}

/** A recording as the recorder lists it. */
data class RemoteRecording(val date: String, val name: String, val durationS: Int) {
    val estimatedBytes: Long get() = maxOf(durationS, 0) * Pocket.BYTES_PER_SECOND

    /**
     * When the recording started, if its name carries a plausible time.
     *
     * Names are `YYYYMMDDHHmmss` or `PH` + `YYMMDDHHmmss`, taken from the
     * recorder's clock, which the vendor app and this one both set to UTC.
     */
    val startedAtMillis: Long? get() = parseName(name)

    /** (date, time) for ordering; `PH` names sort by the time they carry. */
    val sortKey: String get() = date + "/" + if (name.startsWith("PH")) "20" + name.drop(2) else name

    companion object {
        private val FORMAT = DateTimeFormatter.ofPattern("yyyyMMddHHmmss")

        fun parseName(name: String): Long? {
            val digits = if (name.startsWith("PH")) "20" + name.drop(2) else name
            if (digits.length != 14 || digits.any { it !in '0'..'9' }) return null
            return try {
                LocalDateTime.parse(digits, FORMAT).toInstant(ZoneOffset.UTC).toEpochMilli()
                    .takeIf { it >= MIN_PLAUSIBLE }
            } catch (_: DateTimeParseException) {
                null
            }
        }

        /** Before the product existed: the clock was never set. */
        private val MIN_PLAUSIBLE = LocalDateTime.of(2023, 1, 1, 0, 0).toInstant(ZoneOffset.UTC).toEpochMilli()
    }
}

data class DateListing(val recordings: List<RemoteRecording>, val complete: Boolean)

data class RecorderListing(val recordings: List<RemoteRecording>, val incompleteDates: List<String>, val datesComplete: Boolean) {
    val complete: Boolean get() = datesComplete && incompleteDates.isEmpty()
}

/** What the recorder says about itself; null where it didn't answer. */
data class RecorderInfo(
    val batteryPercent: Int? = null,
    val firmware: String? = null,
    val wifiFirmware: String? = null,
    val freeMb: Int? = null,
    val totalMb: Int? = null,
    val mac: String? = null,
    val state: Int? = null,
)

/** Whether Fast transfer has been verified on this firmware, and its limits. */
data class WifiSupport(val supported: Boolean, val filesPerSession: Int, val reason: String) {
    companion object {
        private val FILES_PER_SESSION = mapOf("1.7" to 1, "1.8" to 2)

        fun of(firmware: String?, wifiFirmware: String?): WifiSupport {
            if (firmware == null || wifiFirmware == null) {
                return WifiSupport(false, 1, "The recorder did not report its versions.")
            }
            val files = FILES_PER_SESSION[Pocket.firmwareLine(firmware)]
            if (files == null || !wifiFirmware.trim().equals("V9", ignoreCase = true)) {
                return WifiSupport(false, 1, "Not verified on firmware $firmware with Wi-Fi $wifiFirmware.")
            }
            return WifiSupport(true, files, "Verified on this firmware.")
        }
    }
}
