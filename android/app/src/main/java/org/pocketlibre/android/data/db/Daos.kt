package org.pocketlibre.android.data.db

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Update
import kotlinx.coroutines.flow.Flow

@Dao
interface RecordingDao {
    @Query("SELECT * FROM recordings WHERE deleted = 0 ORDER BY created_at DESC")
    fun observeAll(): Flow<List<RecordingEntity>>

    @Query("SELECT * FROM recordings WHERE id = :id LIMIT 1")
    fun observeById(id: String): Flow<RecordingEntity?>

    @Query("SELECT * FROM recordings WHERE id = :id LIMIT 1")
    suspend fun getById(id: String): RecordingEntity?

    @Query(
        """
        SELECT * FROM recordings
        WHERE deleted = 0
          AND device_id = :deviceId
          AND remote_date = :date
          AND remote_timestamp = :timestamp
        LIMIT 1
        """,
    )
    suspend fun findByRemote(deviceId: String, date: String, timestamp: String): RecordingEntity?

    @Insert(onConflict = OnConflictStrategy.ABORT)
    suspend fun insert(entity: RecordingEntity)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(entity: RecordingEntity)

    @Update
    suspend fun update(entity: RecordingEntity)

    @Query("UPDATE recordings SET deleted = 1, updated_at = :now WHERE id = :id")
    suspend fun softDelete(id: String, now: Long)

    @Query("DELETE FROM recordings WHERE id = :id")
    suspend fun hardDelete(id: String)
}

@Dao
interface SegmentDao {
    @Query("SELECT * FROM segments WHERE recording_id = :recordingId ORDER BY sort_index ASC, start_ms ASC")
    fun observeForRecording(recordingId: String): Flow<List<SegmentEntity>>

    @Query("SELECT * FROM segments WHERE recording_id = :recordingId ORDER BY sort_index ASC, start_ms ASC")
    suspend fun listForRecording(recordingId: String): List<SegmentEntity>

    @Query("SELECT * FROM segments WHERE id = :id LIMIT 1")
    suspend fun getById(id: String): SegmentEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertAll(segments: List<SegmentEntity>)

    @Update
    suspend fun update(segment: SegmentEntity)

    @Query("DELETE FROM segments WHERE recording_id = :recordingId")
    suspend fun deleteForRecording(recordingId: String)
}

@Dao
interface SpeakerDao {
    @Query("SELECT * FROM speakers WHERE recording_id = :recordingId ORDER BY sort_index ASC")
    fun observeForRecording(recordingId: String): Flow<List<SpeakerEntity>>

    @Query("SELECT * FROM speakers WHERE recording_id = :recordingId ORDER BY sort_index ASC")
    suspend fun listForRecording(recordingId: String): List<SpeakerEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertAll(speakers: List<SpeakerEntity>)

    @Update
    suspend fun update(speaker: SpeakerEntity)

    @Query("UPDATE speakers SET label = :label WHERE id = :id")
    suspend fun rename(id: String, label: String)

    @Query(
        """
        UPDATE segments SET speaker_id = :toId
        WHERE recording_id = :recordingId AND speaker_id = :fromId
        """,
    )
    suspend fun reassign(recordingId: String, fromId: String, toId: String)
}

@Dao
interface NoteDao {
    @Query("SELECT * FROM notes WHERE recording_id = :recordingId ORDER BY kind ASC, updated_at DESC")
    fun observeForRecording(recordingId: String): Flow<List<NoteEntity>>

    @Query("SELECT * FROM notes WHERE recording_id = :recordingId AND kind = :kind LIMIT 1")
    suspend fun getByKind(recordingId: String, kind: String): NoteEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(note: NoteEntity)

    @Query("DELETE FROM notes WHERE recording_id = :recordingId AND kind != 'personal'")
    suspend fun clearGenerated(recordingId: String)
}

@Dao
interface BookmarkDao {
    @Query("SELECT * FROM bookmarks WHERE recording_id = :recordingId ORDER BY position_ms ASC")
    fun observeForRecording(recordingId: String): Flow<List<BookmarkEntity>>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(bookmark: BookmarkEntity)

    @Query("DELETE FROM bookmarks WHERE id = :id")
    suspend fun delete(id: String)
}

@Dao
interface TaskDao {
    @Query("SELECT * FROM tasks ORDER BY done ASC, updated_at DESC")
    fun observeAll(): Flow<List<TaskEntity>>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(task: TaskEntity)

    @Update
    suspend fun update(task: TaskEntity)

    @Query("DELETE FROM tasks WHERE id = :id")
    suspend fun delete(id: String)
}

@Dao
interface ChatDao {
    @Query("SELECT * FROM chat_threads WHERE recording_id = :recordingId ORDER BY updated_at DESC")
    fun observeThreads(recordingId: String): Flow<List<ChatThreadEntity>>

    @Query("SELECT * FROM chat_messages WHERE thread_id = :threadId ORDER BY created_at ASC")
    fun observeMessages(threadId: String): Flow<List<ChatMessageEntity>>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertThread(thread: ChatThreadEntity)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertMessage(message: ChatMessageEntity)
}

@Dao
interface JobDao {
    @Query("SELECT * FROM jobs WHERE status IN ('queued','running') ORDER BY created_at ASC")
    fun observeActive(): Flow<List<JobEntity>>

    @Query("SELECT * FROM jobs WHERE recording_id = :recordingId ORDER BY created_at DESC")
    fun observeForRecording(recordingId: String): Flow<List<JobEntity>>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(job: JobEntity)

    @Query("SELECT * FROM jobs WHERE id = :id LIMIT 1")
    suspend fun getById(id: String): JobEntity?
}

@Dao
interface SyncOpDao {
    @Query("SELECT * FROM sync_ops WHERE acked = 0 ORDER BY created_at ASC")
    fun observePending(): Flow<List<SyncOpEntity>>

    @Query("SELECT * FROM sync_ops WHERE acked = 0 ORDER BY created_at ASC")
    suspend fun listPending(): List<SyncOpEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(op: SyncOpEntity)

    @Query("UPDATE sync_ops SET acked = 1 WHERE id = :id")
    suspend fun ack(id: String)
}

@Dao
interface LibraryFtsDao {
    @Query("DELETE FROM library_fts WHERE recording_id = :recordingId")
    suspend fun deleteForRecording(recordingId: String)

    @Insert
    suspend fun insert(row: LibraryFtsEntity)

    @Query(
        """
        SELECT recording_id, snippet(library_fts, 4, '', '', '…', 12) AS snip
        FROM library_fts
        WHERE library_fts MATCH :query
        LIMIT 50
        """,
    )
    suspend fun search(query: String): List<SearchHit>

    data class SearchHit(
        @ColumnInfo(name = "recording_id") val recordingId: String,
        @ColumnInfo(name = "snip") val snip: String,
    )
}
