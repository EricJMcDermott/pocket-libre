package org.pocketlibre.android.data.repo

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import android.util.Log
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.withContext
import org.pocketlibre.android.audio.Mp3Repair
import org.pocketlibre.android.data.db.AppDatabase
import org.pocketlibre.android.data.db.LibraryFtsEntity
import org.pocketlibre.android.data.db.NoteEntity
import org.pocketlibre.android.data.db.RecordingEntity
import org.pocketlibre.android.data.db.SegmentEntity
import org.pocketlibre.android.data.db.SpeakerEntity
import org.pocketlibre.android.data.db.TaskEntity
import org.pocketlibre.android.protocol.DeviceRecording
import org.pocketlibre.android.util.Hashing
import org.pocketlibre.android.util.TimeFormat
import java.io.File
import java.util.UUID

class RecordingRepository(
    private val context: Context,
    private val db: AppDatabase,
) {
    private val recordingsDir: File
        get() = File(context.filesDir, "recordings").also { it.mkdirs() }

    fun observeLibrary(): Flow<List<RecordingEntity>> = db.recordings().observeAll()
    fun observeRecording(id: String): Flow<RecordingEntity?> = db.recordings().observeById(id)
    fun observeSegments(id: String): Flow<List<SegmentEntity>> = db.segments().observeForRecording(id)
    fun observeSpeakers(id: String): Flow<List<SpeakerEntity>> = db.speakers().observeForRecording(id)
    fun observeNotes(id: String): Flow<List<NoteEntity>> = db.notes().observeForRecording(id)
    fun observeTasks(): Flow<List<TaskEntity>> = db.tasks().observeAll()

    suspend fun get(id: String): RecordingEntity? = db.recordings().getById(id)

    suspend fun importFromUri(uri: Uri, audioOnly: Boolean = false): Result<RecordingEntity> =
        withContext(Dispatchers.IO) {
            runCatching {
                val name = queryDisplayName(uri) ?: "import-${System.currentTimeMillis()}"
                val ext = extensionOf(name).ifBlank {
                    when (context.contentResolver.getType(uri)) {
                        "audio/mpeg", "audio/mp3" -> "mp3"
                        "audio/wav", "audio/x-wav", "audio/wave" -> "wav"
                        "audio/mp4", "audio/m4a", "audio/x-m4a" -> "m4a"
                        else -> "mp3"
                    }
                }
                if (ext !in setOf("mp3", "wav", "m4a")) {
                    error("Unsupported audio type. Choose an MP3, WAV, or M4A file.")
                }
                val id = UUID.randomUUID().toString()
                val dest = File(recordingsDir, "$id.$ext")
                val partial = File(recordingsDir, "$id.$ext.part")
                context.contentResolver.openInputStream(uri)?.use { input ->
                    partial.outputStream().use { output -> input.copyTo(output) }
                } ?: error("Could not read the selected file.")
                if (partial.length() == 0L) {
                    partial.delete()
                    error("The file is empty.")
                }
                if (partial.length() > MAX_IMPORT_BYTES) {
                    partial.delete()
                    error("File is too large (max ${MAX_IMPORT_BYTES / (1024 * 1024)} MB).")
                }
                var bytes = partial.readBytes()
                if (ext == "mp3") {
                    val repaired = Mp3Repair.removeDuplicates(bytes)
                    bytes = repaired.data
                    val validation = Mp3Repair.validate(bytes)
                    if (!validation.ok) {
                        partial.delete()
                        error("This MP3 looks corrupt (${validation.error}).")
                    }
                    partial.writeBytes(bytes)
                }
                if (!partial.renameTo(dest)) {
                    dest.writeBytes(partial.readBytes())
                    partial.delete()
                }
                val sha = dest.inputStream().use { Hashing.sha256(it) }
                val now = System.currentTimeMillis()
                val durationMs = estimateDurationMs(dest, ext, bytes.size.toLong())
                val entity = RecordingEntity(
                    id = id,
                    title = TimeFormat.defaultTitle(now),
                    createdAt = now,
                    durationMs = durationMs,
                    filePath = dest.absolutePath,
                    fileSize = dest.length(),
                    sha256 = sha,
                    deviceId = null,
                    remoteDate = null,
                    remoteTimestamp = null,
                    excerpt = null,
                    audioOnly = audioOnly,
                    processingStage = if (audioOnly) null else "queued",
                )
                db.recordings().insert(entity)
                rebuildFts(id)
                entity
            }
        }

    suspend fun saveDownloaded(
        deviceId: String,
        remote: DeviceRecording,
        data: ByteArray,
        verified: Boolean,
    ): RecordingEntity = withContext(Dispatchers.IO) {
        val existing = db.recordings().findByRemote(deviceId, remote.date, remote.timestamp)
        if (existing != null && !existing.deleted) {
            return@withContext existing
        }
        val id = existing?.id ?: UUID.randomUUID().toString()
        val dest = File(recordingsDir, "$id.mp3")
        val partial = File(recordingsDir, "$id.mp3.part")
        var bytes = data
        val repaired = Mp3Repair.removeDuplicates(bytes)
        bytes = repaired.data
        val validation = Mp3Repair.validate(bytes)
        if (!validation.ok && bytes.isNotEmpty()) {
            Log.w(TAG, "Downloaded MP3 validation: ${validation.error}")
        }
        partial.writeBytes(bytes)
        if (!partial.renameTo(dest)) {
            dest.writeBytes(partial.readBytes())
            partial.delete()
        }
        val sha = dest.inputStream().use { Hashing.sha256(it) }
        val createdAt = parseRemoteTimestamp(remote.timestamp) ?: System.currentTimeMillis()
        val durationMs = if (validation.ok) {
            (validation.durationS * 1000).toLong()
        } else {
            remote.durationS * 1000L
        }
        val entity = RecordingEntity(
            id = id,
            title = TimeFormat.defaultTitle(createdAt),
            createdAt = createdAt,
            durationMs = durationMs,
            filePath = dest.absolutePath,
            fileSize = dest.length(),
            sha256 = sha,
            deviceId = deviceId,
            remoteDate = remote.date,
            remoteTimestamp = remote.timestamp,
            excerpt = if (verified) null else "Download unverified — will retry on next sync",
            audioOnly = false,
            processingStage = "queued",
            updatedAt = System.currentTimeMillis(),
        )
        db.recordings().upsert(entity)
        rebuildFts(id)
        entity
    }

    suspend fun update(entity: RecordingEntity) {
        db.recordings().update(entity.copy(updatedAt = System.currentTimeMillis()))
        rebuildFts(entity.id)
    }

    suspend fun rename(id: String, title: String) {
        val rec = db.recordings().getById(id) ?: return
        update(rec.copy(title = title.trim().ifBlank { rec.title }))
    }

    suspend fun setPersonalNote(recordingId: String, body: String) {
        val existing = db.notes().getByKind(recordingId, "personal")
        val note = NoteEntity(
            id = existing?.id ?: UUID.randomUUID().toString(),
            recordingId = recordingId,
            body = body,
            updatedAt = System.currentTimeMillis(),
            kind = "personal",
            revision = (existing?.revision ?: 0) + 1,
        )
        db.notes().upsert(note)
        rebuildFts(recordingId)
    }

    suspend fun saveTranscript(
        recordingId: String,
        segments: List<SegmentEntity>,
        speakers: List<SpeakerEntity> = emptyList(),
        revision: Int,
    ) {
        db.segments().deleteForRecording(recordingId)
        if (segments.isNotEmpty()) db.segments().upsertAll(segments)
        if (speakers.isNotEmpty()) db.speakers().upsertAll(speakers)
        val rec = db.recordings().getById(recordingId) ?: return
        val excerpt = segments.firstOrNull()?.text?.trim()?.take(120)
        update(
            rec.copy(
                excerpt = excerpt,
                transcriptRevision = revision,
                processingStage = "done",
                processingProgress = 1f,
            ),
        )
    }

    suspend fun renameSpeakerInRecording(recordingId: String, speakerId: String, label: String) {
        db.speakers().rename(speakerId, label.trim().ifBlank { "Speaker" })
        rebuildFts(recordingId)
    }

    suspend fun correctSegment(segmentId: String, text: String) {
        val seg = db.segments().getById(segmentId) ?: return
        db.segments().update(seg.copy(text = text, revision = seg.revision + 1))
        rebuildFts(seg.recordingId)
    }

    suspend fun deleteLocal(id: String, hard: Boolean = true) = withContext(Dispatchers.IO) {
        val rec = db.recordings().getById(id) ?: return@withContext
        if (hard) {
            File(rec.filePath).delete()
            File(rec.filePath + ".part").delete()
            db.segments().deleteForRecording(id)
            db.libraryFts().deleteForRecording(id)
            db.recordings().hardDelete(id)
        } else {
            db.recordings().softDelete(id, System.currentTimeMillis())
        }
    }

    suspend fun search(query: String): List<SearchResult> = withContext(Dispatchers.IO) {
        val q = query.trim()
        if (q.isEmpty()) return@withContext emptyList()
        val match = q.split(Regex("\\s+")).joinToString(" ") { "$it*" }
        db.libraryFts().search(match).mapNotNull { hit ->
            val rec = db.recordings().getById(hit.recordingId) ?: return@mapNotNull null
            SearchResult(rec, hit.snip)
        }
    }

    suspend fun rebuildFts(recordingId: String) = withContext(Dispatchers.IO) {
        val rec = db.recordings().getById(recordingId) ?: return@withContext
        val segments = db.segments().listForRecording(recordingId)
        val speakers = db.speakers().listForRecording(recordingId).joinToString(" ") { it.label }
        val notes = db.notes().getByKind(recordingId, "personal")?.body.orEmpty()
        db.libraryFts().deleteForRecording(recordingId)
        db.libraryFts().insert(
            LibraryFtsEntity(
                title = rec.title,
                excerpt = rec.excerpt.orEmpty(),
                notes = notes,
                speakers = speakers,
                transcript = segments.joinToString(" ") { it.text },
                recordingId = recordingId,
            ),
        )
    }

    suspend fun upsertTask(task: TaskEntity) = db.tasks().upsert(task)
    suspend fun updateTask(task: TaskEntity) = db.tasks().update(task)
    suspend fun deleteTask(id: String) = db.tasks().delete(id)

    private fun queryDisplayName(uri: Uri): String? {
        context.contentResolver.query(uri, null, null, null, null)?.use { c ->
            val idx = c.getColumnIndex(OpenableColumns.DISPLAY_NAME)
            if (idx >= 0 && c.moveToFirst()) return c.getString(idx)
        }
        return uri.lastPathSegment
    }

    private fun extensionOf(name: String): String {
        val i = name.lastIndexOf('.')
        return if (i >= 0) name.substring(i + 1).lowercase() else ""
    }

    private fun estimateDurationMs(file: File, ext: String, size: Long): Long {
        if (ext == "mp3") {
            val v = Mp3Repair.validate(file.readBytes())
            if (v.ok) return (v.durationS * 1000).toLong()
            // 32 kbps mono ≈ 4000 B/s
            return (size * 1000L) / 4000L
        }
        return 0L
    }

    private fun parseRemoteTimestamp(ts: String): Long? {
        return try {
            val normalized = if (ts.startsWith("PH") && ts.length >= 14) "20" + ts.substring(2) else ts
            if (normalized.length < 14) return null
            val y = normalized.substring(0, 4).toInt()
            val mo = normalized.substring(4, 6).toInt()
            val d = normalized.substring(6, 8).toInt()
            val h = normalized.substring(8, 10).toInt()
            val mi = normalized.substring(10, 12).toInt()
            val s = normalized.substring(12, 14).toInt()
            java.util.Calendar.getInstance().apply {
                set(y, mo - 1, d, h, mi, s)
                set(java.util.Calendar.MILLISECOND, 0)
            }.timeInMillis
        } catch (_: Exception) {
            null
        }
    }

    data class SearchResult(val recording: RecordingEntity, val snippet: String)

    companion object {
        private const val TAG = "RecordingRepository"
        const val MAX_IMPORT_BYTES = 500L * 1024L * 1024L
    }
}
