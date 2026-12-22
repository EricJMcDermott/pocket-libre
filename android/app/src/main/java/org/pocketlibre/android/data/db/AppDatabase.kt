package org.pocketlibre.android.data.db

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase

@Database(
    entities = [
        RecordingEntity::class,
        SegmentEntity::class,
        SpeakerEntity::class,
        NoteEntity::class,
        BookmarkEntity::class,
        TaskEntity::class,
        ChatThreadEntity::class,
        ChatMessageEntity::class,
        JobEntity::class,
        SyncOpEntity::class,
        LibraryFtsEntity::class,
    ],
    version = 1,
    exportSchema = false,
)
abstract class AppDatabase : RoomDatabase() {
    abstract fun recordings(): RecordingDao
    abstract fun segments(): SegmentDao
    abstract fun speakers(): SpeakerDao
    abstract fun notes(): NoteDao
    abstract fun bookmarks(): BookmarkDao
    abstract fun tasks(): TaskDao
    abstract fun chat(): ChatDao
    abstract fun jobs(): JobDao
    abstract fun syncOps(): SyncOpDao
    abstract fun libraryFts(): LibraryFtsDao

    companion object {
        @Volatile private var instance: AppDatabase? = null

        fun get(context: Context): AppDatabase {
            return instance ?: synchronized(this) {
                instance ?: Room.databaseBuilder(
                    context.applicationContext,
                    AppDatabase::class.java,
                    "pocket_libre.db",
                )
                    .fallbackToDestructiveMigration()
                    .build()
                    .also { instance = it }
            }
        }
    }
}
