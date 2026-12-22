package org.pocketlibre.android.util

import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.TimeUnit

object TimeFormat {
    private val dayGroup = SimpleDateFormat("EEEE, MMM d", Locale.getDefault())
    private val timeOnly = SimpleDateFormat("h:mm a", Locale.getDefault())
    private val full = SimpleDateFormat("MMM d, yyyy · h:mm a", Locale.getDefault())

    fun dayLabel(epochMs: Long): String = dayGroup.format(Date(epochMs))
    fun timeLabel(epochMs: Long): String = timeOnly.format(Date(epochMs))
    fun fullLabel(epochMs: Long): String = full.format(Date(epochMs))

    fun duration(ms: Long): String {
        val totalSec = TimeUnit.MILLISECONDS.toSeconds(ms.coerceAtLeast(0))
        val h = totalSec / 3600
        val m = (totalSec % 3600) / 60
        val s = totalSec % 60
        return if (h > 0) "%d:%02d:%02d".format(h, m, s) else "%d:%02d".format(m, s)
    }

    fun remaining(positionMs: Long, durationMs: Long): String {
        val left = (durationMs - positionMs).coerceAtLeast(0)
        return "−" + duration(left)
    }

    /** Neutral title before transcription: local date/time. */
    fun defaultTitle(epochMs: Long): String = full.format(Date(epochMs))
}
