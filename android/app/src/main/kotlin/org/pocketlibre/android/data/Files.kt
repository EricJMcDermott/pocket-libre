package org.pocketlibre.android.data

import android.content.Context
import android.media.MediaExtractor
import android.media.MediaFormat
import android.system.Os
import android.system.OsConstants
import org.pocketlibre.core.audio.Mp3Inspector
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException
import java.io.InputStream
import java.security.MessageDigest

/** Why a file can't be added, in words for the person who picked it. */
open class ImportException(message: String, cause: Throwable? = null) : IOException(message, cause)
class NoSpaceException(cause: Throwable? = null) : ImportException("There isn't enough free space on this phone. Free up some space, then try again.", cause)

data class AudioFacts(val durationMs: Long, val mime: String)

/** Private audio storage: written as `.part`, checked, then renamed into place. */
class AudioStore(context: Context) {
    val audio = File(context.filesDir, "audio").apply { mkdirs() }
    val incoming = File(context.filesDir, "incoming").apply { mkdirs() }
    val peaks = File(context.filesDir, "peaks").apply { mkdirs() }
    val models = File(context.filesDir, "models").apply { mkdirs() }
    private val pcm = File(context.cacheDir, "pcm").apply { mkdirs() }

    fun audioFile(recording: Recording) = File(audio, recording.fileName)
    fun peaksFile(id: String) = File(peaks, id)
    fun pcmFile(id: String) = File(pcm, "$id.pcm")
    fun partFile(id: String) = File(incoming, "$id.part")
    fun manifest(id: String) = File(incoming, "$id.json")

    fun freeBytes(): Long = audio.usableSpace

    fun requireSpace(bytes: Long) {
        if (freeBytes() < bytes + RESERVE) {
            throw NoSpaceException()
        }
    }

    /** Reads the whole file: the size alone says nothing about what is in it. */
    fun isIntact(recording: Recording): Boolean = audioFile(recording).let { f ->
        f.isFile && f.length() == recording.sizeBytes && runCatching { sha256(f) == recording.sha256 }.getOrDefault(false)
    }

    fun deleteFiles(recording: Recording) {
        audioFile(recording).delete()
        peaksFile(recording.id).delete()
        pcmFile(recording.id).delete()
    }

    /** Copies [input] and returns the SHA-256 of what was written; the data is on disk when this returns. */
    fun copy(input: InputStream, target: File, limit: Long = MAX_IMPORT, onBytes: (Long) -> Unit = {}): String {
        val digest = MessageDigest.getInstance("SHA-256")
        var total = 0L
        try {
            FileOutputStream(target).use { out ->
                val buffer = ByteArray(1 shl 16)
                while (true) {
                    val n = input.read(buffer)
                    if (n < 0) break
                    total += n
                    if (total > limit) throw ImportException("This file is too large. Files up to 2 GB can be added.")
                    if (total % (16L shl 20) < n) requireSpace(0)
                    out.write(buffer, 0, n)
                    digest.update(buffer, 0, n)
                    onBytes(total)
                }
                out.fd.sync()
            }
        } catch (e: IOException) {
            target.delete()
            if (e is ImportException) throw e
            if (freeBytes() < RESERVE / 2) throw NoSpaceException(e)
            throw ImportException("The file couldn't be read all the way through. Try again, or choose another copy of it.", e)
        }
        if (total == 0L) {
            target.delete()
            throw ImportException("This file is empty.")
        }
        return digest.digest().hex()
    }

    fun sha256(file: File): String {
        val digest = MessageDigest.getInstance("SHA-256")
        FileInputStream(file).use { input ->
            val buffer = ByteArray(1 shl 16)
            while (true) {
                val n = input.read(buffer)
                if (n < 0) break
                digest.update(buffer, 0, n)
            }
        }
        return digest.digest().hex()
    }

    fun publish(part: File, target: File) {
        if (!part.renameTo(target)) throw IOException("could not move ${part.name} into place")
        // The rename itself has to survive a power cut too.
        runCatching {
            val fd = Os.open(target.parent, OsConstants.O_RDONLY, 0)
            try {
                Os.fsync(fd)
            } finally {
                Os.close(fd)
            }
        }
    }

    private fun ByteArray.hex() = joinToString("") { "%02x".format(it) }

    companion object {
        const val MAX_IMPORT = 2L shl 30
        const val RESERVE = 64L shl 20

        /** Checks that Android can really read audio from [file]; the name and type a file claims prove nothing. */
        fun inspect(file: File): AudioFacts {
            val extractor = MediaExtractor()
            try {
                extractor.setDataSource(file.path)
                val format = (0 until extractor.trackCount).map(extractor::getTrackFormat)
                    .firstOrNull { it.getString(MediaFormat.KEY_MIME).orEmpty().startsWith("audio/") }
                    ?: throw ImportException("There's no sound in this file that this phone can play.")
                val mime = format.getString(MediaFormat.KEY_MIME).orEmpty()
                var duration = if (format.containsKey(MediaFormat.KEY_DURATION)) format.getLong(MediaFormat.KEY_DURATION) / 1000 else 0
                if (mime == MediaFormat.MIMETYPE_AUDIO_MPEG) {
                    val report = Mp3Inspector.inspect(file)
                    if (!report.playable) throw ImportException("This file is damaged and can't be played.")
                    duration = report.durationMs
                }
                if (duration <= 0) throw ImportException("This file is damaged and can't be played.")
                return AudioFacts(duration, mime)
            } catch (e: ImportException) {
                throw e
            } catch (e: Exception) {
                throw ImportException("This isn't an audio file this phone can play. MP3, WAV and M4A work.", e)
            } finally {
                extractor.release()
            }
        }

        fun extension(mime: String, name: String): String = when {
            mime == MediaFormat.MIMETYPE_AUDIO_MPEG -> "mp3"
            mime.endsWith("raw") -> "wav"
            mime.contains("mp4a") -> name.substringAfterLast('.', "m4a").lowercase().takeIf { it in setOf("m4a", "aac", "mp4", "3gp") } ?: "m4a"
            else -> name.substringAfterLast('.', "audio").lowercase().filter { it.isLetterOrDigit() }.take(5).ifEmpty { "audio" }
        }
    }
}
