package org.pocketlibre.android.data.db

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.Fts4
import androidx.room.Index
import androidx.room.PrimaryKey

@Entity(
    tableName = "recordings",
    indices = [
        Index(value = ["device_id", "remote_date", "remote_timestamp"], unique = true),
        Index(value = ["created_at"]),
    ],
)
data class RecordingEntity(
    @PrimaryKey val id: String,
    val title: String,
    @ColumnInfo(name = "created_at") val createdAt: Long,
    @ColumnInfo(name = "duration_ms") val durationMs: Long,
    @ColumnInfo(name = "file_path") val filePath: String,
    @ColumnInfo(name = "file_size") val fileSize: Long,
    @ColumnInfo(name = "sha256") val sha256: String?,
    @ColumnInfo(name = "device_id") val deviceId: String?,
    @ColumnInfo(name = "remote_date") val remoteDate: String?,
    @ColumnInfo(name = "remote_timestamp") val remoteTimestamp: String?,
    val excerpt: String? = null,
    @ColumnInfo(name = "audio_only") val audioOnly: Boolean = false,
    @ColumnInfo(name = "keep_local") val keepLocal: Boolean = false,
    @ColumnInfo(name = "transcript_revision") val transcriptRevision: Int = 0,
    @ColumnInfo(name = "processing_stage") val processingStage: String? = null,
    @ColumnInfo(name = "processing_progress") val processingProgress: Float? = null,
    @ColumnInfo(name = "updated_at") val updatedAt: Long = createdAt,
    val deleted: Boolean = false,
)

@Entity(
    tableName = "segments",
    indices = [Index(value = ["recording_id"])],
)
data class SegmentEntity(
    @PrimaryKey val id: String,
    @ColumnInfo(name = "recording_id") val recordingId: String,
    @ColumnInfo(name = "start_ms") val startMs: Long,
    @ColumnInfo(name = "end_ms") val endMs: Long,
    val text: String,
    @ColumnInfo(name = "speaker_id") val speakerId: String? = null,
    val revision: Int = 1,
    @ColumnInfo(name = "sort_index") val sortIndex: Int = 0,
)

@Entity(
    tableName = "speakers",
    indices = [Index(value = ["recording_id"])],
)
data class SpeakerEntity(
    @PrimaryKey val id: String,
    @ColumnInfo(name = "recording_id") val recordingId: String,
    val label: String,
    @ColumnInfo(name = "sort_index") val sortIndex: Int = 0,
)

@Entity(
    tableName = "notes",
    indices = [Index(value = ["recording_id"])],
)
data class NoteEntity(
    @PrimaryKey val id: String,
    @ColumnInfo(name = "recording_id") val recordingId: String,
    val body: String,
    @ColumnInfo(name = "updated_at") val updatedAt: Long,
    val kind: String = "personal",
    val revision: Int = 1,
)

@Entity(tableName = "bookmarks")
data class BookmarkEntity(
    @PrimaryKey val id: String,
    @ColumnInfo(name = "recording_id") val recordingId: String,
    @ColumnInfo(name = "position_ms") val positionMs: Long,
    val label: String,
    @ColumnInfo(name = "created_at") val createdAt: Long,
)

@Entity(tableName = "tasks")
data class TaskEntity(
    @PrimaryKey val id: String,
    val title: String,
    val done: Boolean = false,
    @ColumnInfo(name = "recording_id") val recordingId: String?,
    @ColumnInfo(name = "segment_id") val segmentId: String?,
    @ColumnInfo(name = "created_at") val createdAt: Long,
    @ColumnInfo(name = "updated_at") val updatedAt: Long,
    val source: String = "manual",
)

@Entity(tableName = "chat_threads")
data class ChatThreadEntity(
    @PrimaryKey val id: String,
    @ColumnInfo(name = "recording_id") val recordingId: String?,
    @ColumnInfo(name = "created_at") val createdAt: Long,
    @ColumnInfo(name = "updated_at") val updatedAt: Long,
    val title: String? = null,
)

@Entity(
    tableName = "chat_messages",
    indices = [Index(value = ["thread_id"])],
)
data class ChatMessageEntity(
    @PrimaryKey val id: String,
    @ColumnInfo(name = "thread_id") val threadId: String,
    val role: String,
    val content: String,
    @ColumnInfo(name = "created_at") val createdAt: Long,
    val interrupted: Boolean = false,
    @ColumnInfo(name = "citations_json") val citationsJson: String? = null,
)

@Entity(tableName = "jobs")
data class JobEntity(
    @PrimaryKey val id: String,
    @ColumnInfo(name = "recording_id") val recordingId: String?,
    val type: String,
    val status: String,
    val progress: Float? = null,
    val message: String? = null,
    @ColumnInfo(name = "created_at") val createdAt: Long,
    @ColumnInfo(name = "updated_at") val updatedAt: Long,
    val error: String? = null,
)

@Entity(tableName = "sync_ops")
data class SyncOpEntity(
    @PrimaryKey val id: String,
    val entityType: String,
    val entityId: String,
    val operation: String,
    val payloadJson: String,
    val revision: Long,
    @ColumnInfo(name = "created_at") val createdAt: Long,
    val acked: Boolean = false,
)

@Fts4
@Entity(tableName = "library_fts")
data class LibraryFtsEntity(
    val title: String,
    val excerpt: String,
    val notes: String,
    val speakers: String,
    val transcript: String,
    @ColumnInfo(name = "recording_id") val recordingId: String,
)
