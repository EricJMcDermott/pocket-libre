package org.pocketlibre.android.data

import android.content.ContentResolver
import android.net.Uri
import android.provider.OpenableColumns
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.io.File
import java.io.FileNotFoundException
import java.io.IOException
import java.io.InputStream

sealed interface Added {
    val id: String

    data class New(override val id: String) : Added
    data class AlreadyThere(override val id: String) : Added
}

/** Written next to a finished file before it is published, so a crash in between loses nothing. */
@Serializable
private data class Manifest(
    val id: String,
    val title: String,
    val titled: Boolean,
    val startedAt: Long,
    val createdAt: Long,
    val durationMs: Long,
    val fileName: String,
    val sizeBytes: Long,
    val sha256: String,
    val mime: String,
    val source: String,
    val originalName: String,
    val recorderId: String? = null,
    val date: String = "",
    val name: String = "",
    val durationS: Int = 0,
)

/** The one way audio gets into the library, wherever it comes from. */
class Importer(
    private val library: Library,
    private val files: AudioStore,
    private val inspect: (File) -> AudioFacts = AudioStore::inspect,
    private val now: () -> Long = System::currentTimeMillis,
) {
    private val lock = Mutex()
    private val since = now()

    suspend fun fromUri(resolver: ContentResolver, uri: Uri): Added = withContext(Dispatchers.IO) {
        var name = uri.lastPathSegment?.substringAfterLast('/') ?: "Recording"
        var size = -1L
        var modified = 0L
        runCatching {
            resolver.query(uri, null, null, null, null)?.use { c ->
                if (c.moveToFirst()) {
                    c.getColumnIndex(OpenableColumns.DISPLAY_NAME).takeIf { it >= 0 }?.let { i -> c.getString(i)?.let { name = it } }
                    c.getColumnIndex(OpenableColumns.SIZE).takeIf { it >= 0 && !c.isNull(it) }?.let { size = c.getLong(it) }
                    c.getColumnIndex("last_modified").takeIf { it >= 0 && !c.isNull(it) }?.let { modified = c.getLong(it) }
                }
            }
        }
        val input = try {
            resolver.openInputStream(uri) ?: throw FileNotFoundException()
        } catch (e: IOException) {
            throw ImportException("This file can't be opened. It may have been moved or deleted.", e)
        } catch (e: SecurityException) {
            throw ImportException("Android didn't allow opening this file. Try choosing it again.", e)
        }
        input.use { fromStream(it, name, size, modified) }
    }

    suspend fun fromStream(input: InputStream, name: String, size: Long = -1, modified: Long = 0): Added = withContext(Dispatchers.IO) {
        if (size > AudioStore.MAX_IMPORT) throw ImportException("This file is too large. Files up to 2 GB can be added.")
        files.requireSpace(size.coerceAtLeast(0))
        val id = Library.newId()
        val part = files.partFile(id)
        try {
            val sha = files.copy(input, part)
            val facts = inspect(part)
            val started = StartTime.fromName(name) ?: modified.takeIf { it in 1..now() } ?: now()
            val title = name.substringBeforeLast('.').trim().take(200)
            // Names a machine made up say less than the day and time.
            val titled = title.any { it.isLetter() } && StartTime.fromName(name) == null
            publish(
                part,
                Recording(
                    id = id, title = if (titled) title else Library.neutralTitle(started), titled = titled,
                    startedAt = started, createdAt = now(), durationMs = facts.durationMs,
                    fileName = "$id.${AudioStore.extension(facts.mime, name)}", sizeBytes = part.length(), sha256 = sha,
                    mime = facts.mime, source = Recording.FROM_FILE, originalName = name,
                ),
                null,
            )
        } finally {
            part.delete()
        }
    }

    /**
     * Checks and publishes a finished download. When it is [whole], every byte the
     * recorder has is here, and a shorter length than listed is no reason to turn
     * it away: fetching it again would bring the same file, forever.
     */
    suspend fun fromRecorder(part: File, source: SourceMap, startedAt: Long, whole: Boolean = false): Added = withContext(Dispatchers.IO) {
        val facts = inspect(part)
        val listed = source.durationS * 1000L
        if (!whole && listed > 0 && facts.durationMs < listed - maxOf(5_000, listed / 10)) {
            throw ImportException("Part of this recording is missing. It will be fetched again.")
        }
        val id = Library.newId()
        publish(
            part,
            Recording(
                id = id, title = Library.neutralTitle(startedAt), startedAt = startedAt, createdAt = now(),
                durationMs = facts.durationMs, fileName = "$id.mp3", sizeBytes = part.length(), sha256 = files.sha256(part),
                mime = facts.mime, source = Recording.FROM_RECORDER, originalName = "${source.date}/${source.name}",
            ),
            source,
        )
    }

    private suspend fun publish(part: File, recording: Recording, source: SourceMap?): Added = lock.withLock {
        library.dao.bySha(recording.sha256)?.let { existing ->
            source?.let { library.dao.upsert(it.copy(recordingId = existing.id, removedAt = null)) }
            // The same sound as before is also the way to repair a copy that got lost or damaged.
            if (files.isIntact(existing)) part.delete() else files.publish(part, files.audioFile(existing))
            return Added.AlreadyThere(existing.id)
        }
        withContext(NonCancellable) {
            val manifest = files.manifest(recording.id)
            manifest.outputStream().use { out ->
                out.write(JSON.encodeToString(Manifest.serializer(), describe(recording, source)).toByteArray())
                out.fd.sync()
            }
            files.publish(part, files.audioFile(recording))
            library.add(recording, source)
            manifest.delete()
        }
        Added.New(recording.id)
    }

    /** Finishes or cleans up whatever a crash interrupted. Returns recordings that were rescued. */
    suspend fun recover(): List<String> = withContext(Dispatchers.IO) {
        lock.withLock {
            val rescued = mutableListOf<String>()
            // What this process is writing itself isn't left over from anything.
            for (file in files.incoming.listFiles().orEmpty().filter { it.lastModified() < since - 1_000 }) {
                if (file.name.endsWith(".json")) {
                    val m = runCatching { JSON.decodeFromString(Manifest.serializer(), file.readText()) }.getOrNull()
                    if (m != null && library.dao.recording(m.id) == null) {
                        val audio = File(files.audio, m.fileName)
                        if (audio.length() == m.sizeBytes && files.sha256(audio) == m.sha256) {
                            library.add(recording(m), m.recorderId?.let { SourceMap(it, m.date, m.name, m.durationS, m.id) })
                            rescued += m.id
                        }
                    }
                }
                file.delete()
            }
            val known = library.dao.allRecordings().map { it.fileName }.toSet()
            // Audio of recordings whose deletion was interrupted.
            files.audio.listFiles().orEmpty().filter { it.name !in known }.forEach { it.delete() }
            rescued
        }
    }

    private fun describe(r: Recording, s: SourceMap?) = Manifest(
        r.id, r.title, r.titled, r.startedAt, r.createdAt, r.durationMs, r.fileName, r.sizeBytes, r.sha256, r.mime, r.source, r.originalName,
        s?.recorderId, s?.date.orEmpty(), s?.name.orEmpty(), s?.durationS ?: 0,
    )

    private fun recording(m: Manifest) = Recording(
        id = m.id, title = m.title, titled = m.titled, startedAt = m.startedAt, createdAt = m.createdAt, durationMs = m.durationMs,
        fileName = m.fileName, sizeBytes = m.sizeBytes, sha256 = m.sha256, mime = m.mime, source = m.source, originalName = m.originalName,
    )

    private companion object {
        val JSON = Json { ignoreUnknownKeys = true }
    }
}

/** Finds a date and time in names such as `Recording 2026-12-03 14.05.mp3` or the recorder's own. */
object StartTime {
    private val STAMP = Regex("""(?<!\d)(20\d\d)[-_.]?(\d\d)[-_.]?(\d\d)[-_ T.]*(\d\d)[-_.:h]?(\d\d)(?:[-_.:m]?(\d\d))?(?!\d)""")

    fun fromName(name: String, zone: java.time.ZoneId = java.time.ZoneId.systemDefault()): Long? {
        val base = name.substringBeforeLast('.')
        // The recorder's clock is UTC; everyone else writes local time.
        org.pocketlibre.core.protocol.RemoteRecording.parseName(base)?.let { return it }
        val g = STAMP.find(base)?.groupValues ?: return null
        return runCatching {
            java.time.LocalDateTime.of(g[1].toInt(), g[2].toInt(), g[3].toInt(), g[4].toInt(), g[5].toInt(), g[6].toIntOrNull() ?: 0)
                .atZone(zone).toInstant().toEpochMilli()
        }.getOrNull()
    }
}
