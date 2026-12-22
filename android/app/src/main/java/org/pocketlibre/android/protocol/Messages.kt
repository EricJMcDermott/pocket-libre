package org.pocketlibre.android.protocol

import java.util.regex.Pattern

private val ID_PATTERN: Pattern = Pattern.compile("^[A-Za-z0-9._-]+$")

fun isSafeId(value: String): Boolean =
    value.isNotEmpty() && value != "." && value != ".." && ID_PATTERN.matcher(value).matches()

fun isValidSessionKey(key: String): Boolean =
    key.length == 16 && key.all { it.isLetterOrDigit() } && key.all { it.code < 128 }

fun generateSessionKey(random: java.security.SecureRandom = java.security.SecureRandom()): String {
    val alphabet = "ABCDEFGHIJKLMNOPQRSTUVWXYZ0123456789"
    return buildString(16) {
        repeat(16) { append(alphabet[random.nextInt(alphabet.length)]) }
    }
}

/** One notification can carry several MCU& messages back to back. */
fun splitMessages(text: String): List<String> {
    val cleaned = text.replace("\u0000", "").trim()
    if (cleaned.isEmpty()) return emptyList()
    return cleaned.split(Regex("(?=MCU&)"))
        .map { it.trim() }
        .filter { it.isNotEmpty() }
}

data class DeviceRecording(
    val date: String,
    val timestamp: String,
    val durationS: Int,
) {
    val filename: String get() = "$timestamp.mp3"

    val sortKey: Pair<String, String>
        get() {
            val ts = if (timestamp.startsWith("PH") && timestamp.length >= 14) {
                "20" + timestamp.substring(2)
            } else {
                timestamp
            }
            return date to ts
        }

    val estimatedBytes: Int get() = durationS.coerceAtLeast(0) * ProtocolConstants.BYTES_PER_SECOND
}

data class ListingParseResult(
    val recordings: List<DeviceRecording>,
    val complete: Boolean,
)

object MessageParser {
    fun parseListing(responses: List<String>): ListingParseResult {
        val recordings = mutableListOf<DeviceRecording>()
        var wellFormed = 0
        var count: Int? = null
        val rsp = ProtocolConstants.RSP_PREFIX
        for (r in responses) {
            when {
                r.startsWith("${rsp}LIST&") -> {
                    val value = r.removePrefix("${rsp}LIST&").trim()
                    count = value.toIntOrNull()
                }
                r.startsWith("${rsp}F&") -> {
                    val parts = r.split("&")
                    if (parts.size < 5) continue
                    wellFormed += 1
                    val recDate = parts[2]
                    val timestamp = parts[3]
                    if (!(isSafeId(recDate) && isSafeId(timestamp))) continue
                    val durationS = parts[4].toIntOrNull() ?: 0
                    recordings += DeviceRecording(recDate, timestamp, durationS)
                }
            }
        }
        return ListingParseResult(recordings, count == wellFormed)
    }

    fun parseSizeAnnouncement(responses: List<String>): Int {
        val rsp = ProtocolConstants.RSP_PREFIX
        for (r in responses) {
            if (r.startsWith("${rsp}U&") && !r.startsWith("${rsp}U&WIFI")) {
                return r.substringAfterLast("&").toIntOrNull() ?: 0
            }
        }
        return 0
    }

    fun parseBattery(responses: List<String>): Int {
        return responses.firstNotNullOfOrNull {
            if (it.startsWith("${ProtocolConstants.RSP_PREFIX}BAT&")) {
                it.substringAfterLast("&").toIntOrNull()
            } else null
        } ?: -1
    }

    fun parseFirmware(responses: List<String>): String {
        return responses.firstNotNullOfOrNull {
            if (it.startsWith("${ProtocolConstants.RSP_PREFIX}FW&")) {
                it.substringAfterLast("&").trim()
            } else null
        } ?: "unknown"
    }

    fun parseWifiFirmware(responses: List<String>): String {
        return responses.firstNotNullOfOrNull {
            if (it.startsWith("${ProtocolConstants.RSP_PREFIX}WF&")) {
                it.substringAfterLast("&").trim()
            } else null
        } ?: "unknown"
    }

    fun parseStorage(responses: List<String>): Pair<Int, Int> {
        val spa = responses.firstOrNull { it.startsWith("${ProtocolConstants.RSP_PREFIX}SPA&") }
            ?: return 0 to 0
        val parts = spa.removePrefix("${ProtocolConstants.RSP_PREFIX}SPA&").split("&")
        if (parts.size == 2 && parts.all { it.trim().all(Char::isDigit) }) {
            val free = parts[0].toInt()
            val total = parts[1].toInt()
            return (total - free).coerceAtLeast(0) to total
        }
        return 0 to 0
    }

    fun parseWifiCredentials(responses: List<String>): Pair<String, String>? {
        for (r in responses) {
            if (r.startsWith("${ProtocolConstants.RSP_PREFIX}WIFI&")) {
                val parts = r.split("&")
                if (parts.size >= 4) return parts[2] to parts[3]
            }
        }
        return null
    }

    fun parseDirs(responses: List<String>): List<String> {
        return responses.mapNotNull {
            if (it.startsWith("${ProtocolConstants.RSP_PREFIX}DIRS&") &&
                !it.startsWith("${ProtocolConstants.RSP_PREFIX}DIRS_SUM&")
            ) {
                val d = it.removePrefix("${ProtocolConstants.RSP_PREFIX}DIRS&").trim()
                d.takeIf(::isSafeId)
            } else null
        }
    }

    fun authResult(responses: List<String>): Boolean? {
        if (responses.any { "MCU&SK&OK" in it }) return true
        if (responses.any { "MCU&SK&ERR" in it }) return false
        return null
    }
}
