package org.pocketlibre.android.data

import android.content.Context
import androidx.room.Dao
import androidx.room.Database
import androidx.room.Delete
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.Update
import androidx.room.Upsert
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase
import kotlinx.coroutines.flow.Flow

@Dao
interface LibraryDao {
    @Query("SELECT * FROM recording ORDER BY startedAt DESC, createdAt DESC") fun recordings(): Flow<List<Recording>>
    @Query("SELECT * FROM recording") suspend fun allRecordings(): List<Recording>
    @Query("SELECT * FROM recording WHERE id = :id") fun recordingFlow(id: String): Flow<Recording?>
    @Query("SELECT * FROM recording WHERE id = :id") suspend fun recording(id: String): Recording?
    @Query("SELECT * FROM recording WHERE sha256 = :sha LIMIT 1") suspend fun bySha(sha: String): Recording?
    @Insert suspend fun insert(recording: Recording)
    @Update suspend fun update(recording: Recording)
    @Query("DELETE FROM recording WHERE id = :id") suspend fun deleteRecording(id: String)
    @Query("UPDATE recording SET positionMs = :ms WHERE id = :id") suspend fun setPosition(id: String, ms: Long)

    @Query("SELECT * FROM source_map WHERE recorderId = :recorder") suspend fun sources(recorder: String): List<SourceMap>
    @Upsert suspend fun upsert(source: SourceMap)
    @Query("SELECT * FROM source_map WHERE recordingId = :id") suspend fun sourcesOf(id: String): List<SourceMap>
    @Query("UPDATE source_map SET recordingId = NULL, removedAt = :at WHERE recordingId = :id") suspend fun detachSources(id: String, at: Long)
    @Query("SELECT * FROM source_map WHERE recorderId = :recorder") fun sourcesFlow(recorder: String): Flow<List<SourceMap>>
    @Query("DELETE FROM source_map WHERE recorderId = :recorder AND date = :date AND name = :name AND durationS = :durationS") suspend fun deleteSource(recorder: String, date: String, name: String, durationS: Int)
    @Query("DELETE FROM source_map WHERE recordingId IS NULL AND recorderId = :recorder") suspend fun forgetRemoved(recorder: String)
    @Query("SELECT COUNT(*) FROM source_map WHERE recordingId IS NULL AND recorderId = :recorder") fun removedCount(recorder: String): Flow<Int>

    @Query("SELECT s.* FROM segment s JOIN recording r ON r.id = s.recordingId AND r.revision = s.revision WHERE s.recordingId = :id ORDER BY s.idx, s.startMs")
    fun segmentsFlow(id: String): Flow<List<SegmentRow>>
    @Query("SELECT * FROM segment WHERE recordingId = :id AND revision = :revision ORDER BY idx, startMs") suspend fun segments(id: String, revision: Int): List<SegmentRow>
    @Query("SELECT * FROM segment WHERE id = :id") suspend fun segment(id: String): SegmentRow?
    @Query("SELECT MAX(revision) FROM segment WHERE recordingId = :id") suspend fun lastRevision(id: String): Int?
    @Upsert suspend fun upsertSegments(rows: List<SegmentRow>)
    @Query("DELETE FROM segment WHERE id IN (:ids)") suspend fun deleteSegments(ids: List<String>)
    @Query("DELETE FROM segment WHERE recordingId = :id AND revision = :revision") suspend fun deleteRevision(id: String, revision: Int)
    @Query("DELETE FROM segment WHERE recordingId = :id") suspend fun deleteSegmentsOf(id: String)

    @Query("SELECT * FROM speaker WHERE recordingId = :id ORDER BY number") fun speakersFlow(id: String): Flow<List<SpeakerRow>>
    @Query("SELECT * FROM speaker WHERE recordingId = :id ORDER BY number") suspend fun speakers(id: String): List<SpeakerRow>
    @Query("SELECT * FROM speaker WHERE id = :id") suspend fun speaker(id: String): SpeakerRow?
    @Upsert suspend fun upsert(speaker: SpeakerRow)
    @Query("DELETE FROM speaker WHERE id = :id") suspend fun deleteSpeaker(id: String)
    @Query("DELETE FROM speaker WHERE recordingId = :id") suspend fun deleteSpeakersOf(id: String)

    @Query("SELECT * FROM bookmark WHERE recordingId = :id ORDER BY timeMs") fun bookmarksFlow(id: String): Flow<List<BookmarkRow>>
    @Query("SELECT * FROM bookmark WHERE recordingId = :id ORDER BY timeMs") suspend fun bookmarks(id: String): List<BookmarkRow>
    @Query("SELECT * FROM bookmark WHERE id = :id") suspend fun bookmark(id: String): BookmarkRow?
    @Upsert suspend fun upsert(bookmark: BookmarkRow)
    @Query("DELETE FROM bookmark WHERE id = :id") suspend fun deleteBookmark(id: String)
    @Query("DELETE FROM bookmark WHERE recordingId = :id") suspend fun deleteBookmarksOf(id: String)

    @Query("SELECT * FROM task ORDER BY done, createdAt DESC") fun tasks(): Flow<List<TaskRow>>
    @Query("SELECT * FROM task") suspend fun allTasks(): List<TaskRow>
    @Query("SELECT * FROM task WHERE recordingId = :id ORDER BY done, createdAt") fun tasksFlow(id: String): Flow<List<TaskRow>>
    @Query("SELECT * FROM task WHERE recordingId = :id ORDER BY createdAt") suspend fun tasksOf(id: String): List<TaskRow>
    @Query("SELECT * FROM task WHERE id = :id") suspend fun task(id: String): TaskRow?
    @Upsert suspend fun upsert(task: TaskRow)
    @Query("DELETE FROM task WHERE id = :id") suspend fun deleteTask(id: String)
    @Query("DELETE FROM task WHERE recordingId = :id") suspend fun deleteTasksOf(id: String)

    @Query("SELECT * FROM tag ORDER BY createdAt, name") fun tags(): Flow<List<TagRow>>
    @Query("SELECT * FROM tag ORDER BY createdAt, name") suspend fun allTags(): List<TagRow>
    @Insert suspend fun insert(tag: TagRow)
    @Query("DELETE FROM tag WHERE id = :id") suspend fun deleteTag(id: String)
    @Query("SELECT * FROM recording_tag") fun recordingTags(): Flow<List<RecordingTag>>
    @Query("SELECT recordingId FROM recording_tag WHERE tagId = :id") suspend fun taggedWith(id: String): List<String>
    @Query("SELECT t.* FROM tag t JOIN recording_tag r ON r.tagId = t.id WHERE r.recordingId = :id ORDER BY t.createdAt, t.name") suspend fun tagsOf(id: String): List<TagRow>
    @Insert(onConflict = OnConflictStrategy.IGNORE) suspend fun insert(link: RecordingTag)
    @Delete suspend fun delete(link: RecordingTag)

    @Query("SELECT * FROM summary WHERE recordingId = :id ORDER BY createdAt DESC LIMIT 1") fun summaryFlow(id: String): Flow<SummaryRow?>
    @Query("SELECT * FROM summary WHERE recordingId = :id ORDER BY createdAt DESC LIMIT 1") suspend fun summary(id: String): SummaryRow?
    @Upsert suspend fun upsert(summary: SummaryRow)
    @Query("DELETE FROM summary WHERE recordingId = :id") suspend fun deleteSummariesOf(id: String)

    @Query("SELECT * FROM chat_thread WHERE recordingIds = :ids ORDER BY createdAt DESC LIMIT 1") suspend fun threadFor(ids: String): ChatThread?
    @Query("SELECT * FROM chat_thread WHERE recordingIds LIKE '%' || :id || '%'") suspend fun threadsWith(id: String): List<ChatThread>
    @Insert suspend fun insert(thread: ChatThread)
    @Query("DELETE FROM chat_thread WHERE id = :id") suspend fun deleteThread(id: String)
    @Query("SELECT * FROM chat_message WHERE threadId = :id ORDER BY createdAt") fun messagesFlow(id: String): Flow<List<ChatMessage>>
    @Query("SELECT * FROM chat_message WHERE threadId = :id ORDER BY createdAt") suspend fun messages(id: String): List<ChatMessage>
    @Upsert suspend fun upsert(message: ChatMessage)
    @Query("DELETE FROM chat_message WHERE id = :id") suspend fun deleteMessage(id: String)
    @Query("DELETE FROM chat_message WHERE threadId = :id") suspend fun deleteMessagesOf(id: String)

    @Query("SELECT * FROM recorder ORDER BY lastSeen DESC LIMIT 1") fun recorderFlow(): Flow<RecorderRow?>
    @Query("SELECT * FROM recorder ORDER BY lastSeen DESC LIMIT 1") suspend fun recorder(): RecorderRow?
    @Upsert suspend fun upsert(recorder: RecorderRow)
    @Query("DELETE FROM recorder WHERE id = :id") suspend fun deleteRecorder(id: String)
}

@Dao
interface JobDao {
    @Query("SELECT * FROM job WHERE state IN ('queued','running','waiting','failed') ORDER BY createdAt") fun visible(): Flow<List<JobRow>>
    @Query("SELECT * FROM job WHERE recordingId = :id ORDER BY createdAt DESC") fun ofRecording(id: String): Flow<List<JobRow>>
    @Query("SELECT * FROM job WHERE recordingId = :id") suspend fun listOf(id: String): List<JobRow>
    @Query("SELECT * FROM job WHERE state IN ('queued','waiting') ORDER BY byUser DESC, kind = 'transcribe' DESC, createdAt LIMIT 1") suspend fun next(): JobRow?
    @Query("SELECT * FROM job WHERE id = :id") suspend fun job(id: String): JobRow?
    @Upsert suspend fun upsert(job: JobRow)
    @Query("UPDATE job SET progress = :progress, stage = :stage WHERE id = :id") suspend fun progress(id: String, progress: Float, stage: String)
    @Query("UPDATE job SET state = 'queued' WHERE state = 'running'") suspend fun requeueInterrupted()
    @Query("UPDATE job SET state = 'queued' WHERE state = 'waiting'") suspend fun wake()
    @Query("UPDATE job SET state = 'waiting', stage = :why WHERE state = 'queued'") suspend fun putOff(why: String)
    @Query("DELETE FROM job WHERE recordingId = :id") suspend fun deleteOf(id: String)
    @Query("DELETE FROM job WHERE recordingId = :id AND kind = :kind AND state IN ('done','failed','cancelled')") suspend fun clearFinished(id: String, kind: String)
}

@Dao
interface SearchDao {
    @Insert suspend fun insert(rows: List<SearchRow>)
    @Query("DELETE FROM search WHERE rowid IN (SELECT rowid FROM search WHERE recordingId = :id AND kind = :kind)") suspend fun clear(id: String, kind: String)
    @Query("DELETE FROM search WHERE rowid IN (SELECT rowid FROM search WHERE recordingId = :id)") suspend fun clearAll(id: String)
    @Query("DELETE FROM search WHERE rowid IN (SELECT rowid FROM search WHERE refId = :refId AND kind = :kind)") suspend fun clearRef(refId: String, kind: String)
    @Query(
        """SELECT recordingId, kind, refId, timeMs, snippet(search, char(1), char(2), '…', -1, 14) AS snippet
           FROM search WHERE body MATCH :query LIMIT :limit""",
    )
    suspend fun find(query: String, limit: Int = 400): List<SearchHit>
}

@Dao
interface SyncDao {
    @Query("SELECT * FROM outbox ORDER BY seq LIMIT :limit") suspend fun pending(limit: Int): List<OutboxRow>
    @Query("SELECT COUNT(*) FROM outbox") fun pendingCount(): Flow<Int>
    @Query("SELECT * FROM outbox WHERE entity = :entity AND entityId = :id AND field = :field ORDER BY seq") suspend fun pendingFor(entity: String, id: String, field: String): List<OutboxRow>
    @Insert suspend fun insert(row: OutboxRow)
    @Insert suspend fun insertAll(rows: List<OutboxRow>)
    @Update suspend fun update(row: OutboxRow)
    @Query("UPDATE outbox SET sent = 1 WHERE seq IN (:seqs)") suspend fun markSent(seqs: List<Long>)
    @Query("DELETE FROM outbox WHERE opId = :opId") suspend fun acknowledge(opId: String)
    @Query("DELETE FROM outbox WHERE entityId = :id AND sent = 0") suspend fun dropUnsent(id: String)
    @Query("DELETE FROM outbox WHERE recordingId = :id") suspend fun dropRecording(id: String)
    @Query("DELETE FROM outbox") suspend fun clearOutbox()

    @Query("SELECT rev FROM sync_field WHERE entity = :entity AND entityId = :id AND field = :field") suspend fun rev(entity: String, id: String, field: String): Long?
    @Upsert suspend fun upsert(field: SyncField)
    @Query("DELETE FROM sync_field WHERE entityId = :id") suspend fun forgetEntity(id: String)
    @Query("DELETE FROM sync_field WHERE recordingId = :id") suspend fun forgetRecording(id: String)
    @Query("DELETE FROM sync_field") suspend fun forgetAll()

    @Insert(onConflict = OnConflictStrategy.REPLACE) suspend fun insert(tombstone: Tombstone)
    @Query("SELECT EXISTS(SELECT 1 FROM tombstone WHERE entityId = :id)") suspend fun isDeleted(id: String): Boolean

    @Query("SELECT * FROM conflict") fun conflicts(): Flow<List<ConflictRow>>
    @Query("SELECT * FROM conflict WHERE entity = :entity AND entityId = :id AND field = :field") suspend fun conflict(entity: String, id: String, field: String): ConflictRow?
    @Upsert suspend fun upsert(conflict: ConflictRow)
    @Query("DELETE FROM conflict WHERE entity = :entity AND entityId = :id AND field = :field") suspend fun deleteConflict(entity: String, id: String, field: String)
    @Query("DELETE FROM conflict WHERE recordingId = :id") suspend fun deleteConflictsOf(id: String)
    @Query("DELETE FROM conflict") suspend fun clearConflicts()
}

@Database(
    entities = [
        Recording::class, SourceMap::class, SegmentRow::class, SpeakerRow::class, BookmarkRow::class, TaskRow::class,
        SummaryRow::class, ChatThread::class, ChatMessage::class, JobRow::class, RecorderRow::class, OutboxRow::class,
        SyncField::class, Tombstone::class, ConflictRow::class, SearchRow::class, TagRow::class, RecordingTag::class,
    ],
    version = 2,
    exportSchema = true,
)
abstract class Db : RoomDatabase() {
    abstract fun library(): LibraryDao
    abstract fun jobs(): JobDao
    abstract fun search(): SearchDao
    abstract fun sync(): SyncDao

    companion object {
        fun open(context: Context, name: String = "library.db"): Db =
            Room.databaseBuilder(context, Db::class.java, name).addMigrations(TAGS).addCallback(FirstTags).build()

        /** 1.1.0 adds tags, next to everything that was there. */
        private val TAGS = object : Migration(1, 2) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("CREATE TABLE IF NOT EXISTS `tag` (`id` TEXT NOT NULL, `name` TEXT NOT NULL, `createdAt` INTEGER NOT NULL, PRIMARY KEY(`id`))")
                db.execSQL(
                    "CREATE TABLE IF NOT EXISTS `recording_tag` (`recordingId` TEXT NOT NULL, `tagId` TEXT NOT NULL, PRIMARY KEY(`recordingId`, `tagId`), " +
                        "FOREIGN KEY(`recordingId`) REFERENCES `recording`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE , " +
                        "FOREIGN KEY(`tagId`) REFERENCES `tag`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE )",
                )
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_recording_tag_tagId` ON `recording_tag` (`tagId`)")
                seed(db)
            }
        }

        /** Two tags to start with. Once only: deleted ones don't come back. */
        object FirstTags : Callback() {
            override fun onCreate(db: SupportSQLiteDatabase) = seed(db)
        }

        private fun seed(db: SupportSQLiteDatabase) = db.execSQL("INSERT INTO tag (id, name, createdAt) VALUES ('personal', 'Personal', 0), ('work', 'Work', 1)")
    }
}
