package org.pocketlibre.android.data

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Fts4
import androidx.room.FtsOptions
import androidx.room.Index
import androidx.room.PrimaryKey

@Entity(tableName = "recording", indices = [Index("startedAt"), Index("sha256")])
data class Recording(
    @PrimaryKey val id: String,
    val title: String,
    /** False while the title is only the neutral date and time. */
    val titled: Boolean = false,
    val startedAt: Long,
    val createdAt: Long,
    val durationMs: Long,
    val fileName: String,
    val sizeBytes: Long,
    val sha256: String,
    val mime: String,
    val source: String,
    val originalName: String,
    /** The transfer matched the exact size the recorder announced. */
    val verified: Boolean = true,
    /** "Keep this recording local": no remote AI, whatever else is set. */
    val keepLocal: Boolean = false,
    /** Null follows the general setting. */
    val autoTranscribe: Boolean? = null,
    val language: String? = null,
    val detectedLanguage: String? = null,
    /** The transcript shown; 0 when there is none yet. */
    val revision: Int = 0,
    val transcriptComplete: Boolean = false,
    val speakersLabeled: Boolean = false,
    /** The transcript turned out to be empty because nobody speaks. */
    val silent: Boolean = false,
    val excerpt: String = "",
    val positionMs: Long = 0,
    val note: String = "",
    val noteUpdatedAt: Long = 0,
) {
    companion object {
        const val FROM_RECORDER = "recorder"
        const val FROM_FILE = "file"
    }
}

/** The language of a recording: the one chosen for it, otherwise the one that was heard. */
val Recording.spoken: String? get() = language?.ifEmpty { null } ?: detectedLanguage

/** Which recording on which recorder became which recording here, so nothing is fetched twice. */
@Entity(tableName = "source_map", primaryKeys = ["recorderId", "date", "name", "durationS"], indices = [Index("recordingId")])
data class SourceMap(
    val recorderId: String,
    val date: String,
    val name: String,
    val durationS: Int,
    /** Null once the copy here was deleted; the recorder still has it. */
    val recordingId: String?,
    val removedAt: Long? = null,
)

@Entity(tableName = "segment", indices = [Index("recordingId", "revision", "idx"), Index("speakerId")])
data class SegmentRow(
    @PrimaryKey val id: String,
    val recordingId: String,
    val revision: Int,
    val idx: Int,
    val startMs: Long,
    val endMs: Long,
    val text: String,
    val machineText: String,
    val edited: Boolean = false,
    val speakerId: String? = null,
    val speakerEdited: Boolean = false,
    val overlap: Boolean = false,
    /** Word times, packed as `start,end,text` lines, for matching voices later. */
    val words: String = "",
)

@Entity(tableName = "speaker", indices = [Index("recordingId")])
data class SpeakerRow(
    @PrimaryKey val id: String,
    val recordingId: String,
    val number: Int,
    val name: String? = null,
) {
    val display: String get() = name?.takeIf { it.isNotBlank() } ?: "Speaker $number"
}

@Entity(tableName = "bookmark", indices = [Index("recordingId")])
data class BookmarkRow(@PrimaryKey val id: String, val recordingId: String, val timeMs: Long, val label: String, val createdAt: Long)

@Entity(tableName = "task", indices = [Index("recordingId"), Index("done")])
data class TaskRow(
    @PrimaryKey val id: String,
    val recordingId: String?,
    val segmentId: String?,
    val timeMs: Long?,
    val text: String,
    val done: Boolean,
    val createdAt: Long,
    val updatedAt: Long,
)

/** A quick tag, like "Work". Only on this phone. */
@Entity(tableName = "tag")
data class TagRow(@PrimaryKey val id: String, val name: String, val createdAt: Long)

/** Which recording has which tag. Goes away with either of them, and takes neither along. */
@Entity(
    tableName = "recording_tag", primaryKeys = ["recordingId", "tagId"], indices = [Index("tagId")],
    foreignKeys = [
        ForeignKey(Recording::class, ["id"], ["recordingId"], onDelete = ForeignKey.CASCADE),
        ForeignKey(TagRow::class, ["id"], ["tagId"], onDelete = ForeignKey.CASCADE),
    ],
)
data class RecordingTag(val recordingId: String, val tagId: String)

@Entity(tableName = "summary", indices = [Index("recordingId")])
data class SummaryRow(
    @PrimaryKey val id: String,
    val recordingId: String,
    /** The transcript it was written from. */
    val revision: Int,
    val model: String,
    val createdAt: Long,
    val recap: String,
    /** Lists of `SummaryLine`, as JSON. */
    val decisions: String,
    val questions: String,
    val actions: String,
)

@Entity(tableName = "chat_thread")
data class ChatThread(@PrimaryKey val id: String, val recordingIds: String, val createdAt: Long)

@Entity(tableName = "chat_message", indices = [Index("threadId")])
data class ChatMessage(
    @PrimaryKey val id: String,
    val threadId: String,
    val fromUser: Boolean,
    val text: String,
    val status: String,
    val model: String?,
    val createdAt: Long,
    /** `s12` -> segment and recording, for the references in [text]. */
    val sources: String = "",
) {
    companion object {
        const val COMPLETE = "complete"
        const val INTERRUPTED = "interrupted"
    }
}

@Entity(tableName = "job", indices = [Index("recordingId"), Index("state")])
data class JobRow(
    @PrimaryKey val id: String,
    val recordingId: String,
    val kind: String,
    val state: String,
    val progress: Float = 0f,
    val stage: String = "",
    val error: String? = null,
    val attempts: Int = 0,
    val createdAt: Long,
    /** Audio up to here is transcribed and saved. */
    val checkpointMs: Long = 0,
    val revision: Int = 0,
    val byUser: Boolean = false,
) {
    val active: Boolean get() = state == QUEUED || state == RUNNING || state == WAITING

    companion object {
        const val TRANSCRIBE = "transcribe"
        const val SPEAKERS = "speakers"
        const val QUEUED = "queued"
        const val RUNNING = "running"
        const val WAITING = "waiting"
        const val FAILED = "failed"
        const val CANCELLED = "cancelled"
        const val DONE = "done"
    }
}

@Entity(tableName = "recorder")
data class RecorderRow(
    @PrimaryKey val id: String,
    val name: String,
    val address: String,
    /** Encrypted with a key that never leaves the Android Keystore. */
    val sessionKey: String,
    /** Set once the recorder has accepted the key on a second connection. */
    val confirmed: Boolean = false,
    val battery: Int? = null,
    val firmware: String? = null,
    val wifiFirmware: String? = null,
    val freeMb: Int? = null,
    val totalMb: Int? = null,
    val lastSeen: Long? = null,
    val lastSync: Long? = null,
)

@Entity(tableName = "outbox", indices = [Index("entity", "entityId", "field")])
data class OutboxRow(
    @PrimaryKey(autoGenerate = true) val seq: Long = 0,
    @ColumnInfo(index = true) val opId: String,
    val entity: String,
    val entityId: String,
    val recordingId: String,
    val field: String,
    val value: String?,
    val baseRev: Long,
    val kind: String,
    val ts: Long,
    /** Sent and not yet acknowledged: must go out again unchanged. */
    val sent: Boolean = false,
)

@Entity(tableName = "sync_field", primaryKeys = ["entity", "entityId", "field"], indices = [Index("recordingId")])
data class SyncField(val entity: String, val entityId: String, val field: String, val recordingId: String, val rev: Long)

/** Deleted things stay deleted, however late an old edit arrives. */
@Entity(tableName = "tombstone")
data class Tombstone(@PrimaryKey val entityId: String, val at: Long)

@Entity(tableName = "conflict", primaryKeys = ["entity", "entityId", "field"])
data class ConflictRow(
    val entity: String,
    val entityId: String,
    val field: String,
    val recordingId: String,
    val current: String?,
    val other: String?,
    val otherIsPhone: Boolean,
    val rev: Long,
)

@Fts4(tokenizer = FtsOptions.TOKENIZER_UNICODE61, notIndexed = ["recordingId", "kind", "refId", "timeMs"])
@Entity(tableName = "search")
data class SearchRow(
    @PrimaryKey @ColumnInfo(name = "rowid") val rowId: Int? = null,
    val recordingId: String,
    val kind: String,
    val refId: String,
    val timeMs: Long,
    val body: String,
)

data class SearchHit(val recordingId: String, val kind: String, val refId: String, val timeMs: Long, val snippet: String)
