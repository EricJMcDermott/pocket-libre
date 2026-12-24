package org.pocketlibre.android.ui.common

import org.pocketlibre.android.recorder.Trouble
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import java.util.Locale

/** How dates, lengths and problems are put into words. */
object Words {
    private fun at(ms: Long, zone: ZoneId) = Instant.ofEpochMilli(ms).atZone(zone)

    fun day(ms: Long, today: LocalDate = LocalDate.now(), zone: ZoneId = ZoneId.systemDefault(), locale: Locale = Locale.getDefault()): String {
        val date = at(ms, zone).toLocalDate()
        return when {
            date == today -> "Today"
            date == today.minusDays(1) -> "Yesterday"
            date.isAfter(today.minusDays(7)) && date.isBefore(today) -> date.format(DateTimeFormatter.ofPattern("EEEE", locale))
            date.year == today.year -> date.format(DateTimeFormatter.ofPattern("d MMMM", locale))
            else -> date.format(DateTimeFormatter.ofPattern("d MMMM yyyy", locale))
        }
    }

    fun time(ms: Long, zone: ZoneId = ZoneId.systemDefault(), locale: Locale = Locale.getDefault()): String =
        at(ms, zone).format(DateTimeFormatter.ofLocalizedTime(FormatStyle.SHORT).withLocale(locale)).replace('\u202f', ' ')

    fun full(ms: Long, zone: ZoneId = ZoneId.systemDefault(), locale: Locale = Locale.getDefault()): String =
        at(ms, zone).format(DateTimeFormatter.ofPattern("d MMMM yyyy", locale)) + ", " + time(ms, zone, locale)

    /** `48 sec`, `32 min`, `1 h 05 min`. */
    fun length(ms: Long): String {
        val s = (ms + 500) / 1000
        val m = (s + 30) / 60
        return when {
            s < 60 -> "$s sec"
            m < 60 -> "$m min"
            else -> "%d h %02d min".format(Locale.ROOT, m / 60, m % 60)
        }
    }

    fun ago(ms: Long, now: Long = System.currentTimeMillis()): String {
        val minutes = (now - ms) / 60_000
        return when {
            minutes < 1 -> "just now"
            minutes < 60 -> "$minutes min ago"
            minutes < 60 * 12 -> "${minutes / 60} h ago"
            else -> day(ms).replaceFirstChar { if (day(ms) in setOf("Today", "Yesterday")) it.lowercase() else it.toString() } + ", " + time(ms)
        }
    }

    fun count(n: Int, one: String, many: String = one + "s"): String = "$n ${if (n == 1) one else many}"

    fun size(bytes: Long): String = when {
        bytes >= 1_000_000_000 -> "%.1f GB".format(Locale.getDefault(), bytes / 1e9)
        bytes >= 10_000_000 -> "${bytes / 1_000_000} MB"
        else -> "%.1f MB".format(Locale.getDefault(), bytes / 1e6)
    }

    data class Problem(val title: String, val text: String, val action: String?)

    fun trouble(t: Trouble): Problem = when (t) {
        Trouble.PERMISSION -> Problem("Android needs your OK", "To find your Pocket, this app needs permission to use nearby devices. It isn't used for your location.", "Allow")
        Trouble.BLUETOOTH_OFF -> Problem("Bluetooth is off", "Your Pocket and this phone talk over Bluetooth.", "Turn on Bluetooth")
        Trouble.LOCATION_OFF -> Problem("Location is off", "On this version of Android, finding Bluetooth devices only works while location is on. Your location isn't read or stored.", "Open settings")
        Trouble.NO_BLUETOOTH -> Problem("No Bluetooth here", "This phone can't connect to a Pocket. You can still add recordings from files.", null)
        Trouble.NOT_FOUND -> Problem("Your Pocket didn't answer", "Press its button once to wake it, and keep it close. If another phone is using it, close the Pocket app there.", "Try again")
        Trouble.TAKEN -> Problem("This Pocket belongs to another app", "It only listens to the app it was first set up with. Your recordings on it are safe, and nothing was changed.", null)
        Trouble.REFUSED -> Problem("Your Pocket doesn't know this phone any more", "It has probably been set up again with another app. Everything already on this phone is safe. To use it here again, disconnect it below and reset it.", null)
        Trouble.KEY_LOST -> Problem("This phone lost its key", "The key to your Pocket can't be read any more. To use it here again, disconnect it below and reset it.", null)
        Trouble.NO_SPACE -> Problem("This phone is full", "Free up some space, then fetch again. Nothing is lost: the recordings are still on your Pocket.", "Try again")
        Trouble.INTERRUPTED -> Problem("The connection broke off", "Nothing is lost: what's missing is still on your Pocket. Keep it close and try again.", "Try again")
        Trouble.HELD -> Problem("Android stopped this", "Fetching isn't allowed while the app is in the background right now. The recordings are still on your Pocket.", "Try again")
        Trouble.HOTSPOT -> Problem("Fast transfer didn't work", "The recordings are still on your Pocket. Bluetooth takes longer, but usually gets through.", "Fetch over Bluetooth")
    }

    val languages = listOf("" to "Detect automatically", "de" to "German", "it" to "Italian", "en" to "English")
    /** Where a language stands in a list: the ones the app is made for first, then the rest. */
    fun rank(code: String): Int = languages.indexOfFirst { it.first == code }.let { if (it < 0) languages.size else it }

    fun language(code: String?): String = languages.firstOrNull { it.first == code }?.second
        ?: code?.let { Locale.forLanguageTag(it).getDisplayLanguage(Locale.ENGLISH) }.orEmpty()
}
