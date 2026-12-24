package org.pocketlibre.todotest.data

import android.content.ContentResolver
import android.content.Intent
import android.net.Uri
import android.provider.OpenableColumns
import androidx.core.content.IntentCompat
import org.pocketlibre.todotest.core.LanguageGuess
import org.pocketlibre.todotest.core.Language
import org.pocketlibre.todotest.core.Line
import org.pocketlibre.todotest.core.TranscriptReader
import java.io.ByteArrayOutputStream

/** Text on its way in, before the person has said that it should be kept. */
data class Draft(val text: String, val name: String? = null) {
    val lines: List<Line> = TranscriptReader.read(text)
    val language: Language? = LanguageGuess.of(lines)

    val title: String = name?.substringBeforeLast('.')?.trim()?.takeIf { it.isNotEmpty() }
        ?: text.lineSequence().map { it.trim().trimStart('#').trim() }.firstOrNull { it.isNotEmpty() && !it.startsWith("[") && it.any(Char::isLetter) }?.take(60)
        ?: "Transcript"
}

class Unreadable(message: String) : Exception(message)

class Incoming(private val resolver: ContentResolver) {
    fun from(intent: Intent): Draft? {
        if (intent.action != Intent.ACTION_SEND) return null
        val file = IntentCompat.getParcelableExtra(intent, Intent.EXTRA_STREAM, Uri::class.java)
        if (file != null) return from(file)
        return intent.getStringExtra(Intent.EXTRA_TEXT)?.takeIf { it.isNotBlank() }?.let { Draft(it, intent.getStringExtra(Intent.EXTRA_SUBJECT)) }
    }

    fun from(uri: Uri): Draft {
        val bytes = runCatching {
            resolver.openInputStream(uri)?.use { input ->
                val out = ByteArrayOutputStream()
                val buffer = ByteArray(64 * 1024)
                while (out.size() <= LARGEST) {
                    val count = input.read(buffer)
                    if (count < 0) break
                    out.write(buffer, 0, count)
                }
                out.toByteArray()
            }
        }.getOrNull() ?: throw Unreadable("This file can't be opened.")
        if (bytes.size > LARGEST) throw Unreadable("This file is too large for a transcript.")
        if (bytes.any { it == 0.toByte() }) throw Unreadable("This isn't a text file. In Pochette, share the recording as Text.")
        return Draft(bytes.decodeToString(), name(uri))
    }

    private fun name(uri: Uri): String? = runCatching {
        resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { if (it.moveToFirst()) it.getString(0) else null }
    }.getOrNull()

    private companion object {
        const val LARGEST = 4 * 1024 * 1024
    }
}
