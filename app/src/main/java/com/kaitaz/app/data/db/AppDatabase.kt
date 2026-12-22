package com.kaitaz.app.data.db

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase

@Database(
    entities = [
        ProviderEntity::class, ModelEntity::class, WorkspaceEntity::class,
        TagEntity::class, ConversationTagEntity::class,
        ConversationEntity::class, MessageEntity::class, AttachmentEntity::class,
        NoteEntity::class, MemoryEntity::class, UsageLogEntity::class
    ],
    version = 3,
    exportSchema = false
)
abstract class AppDatabase : RoomDatabase() {
    abstract fun providers(): ProviderDao
    abstract fun models(): ModelDao
    abstract fun workspaces(): WorkspaceDao
    abstract fun tags(): TagDao
    abstract fun conversations(): ConversationDao
    abstract fun messages(): MessageDao
    abstract fun attachments(): AttachmentDao
    abstract fun notes(): NoteDao
    abstract fun memories(): MemoryDao
    abstract fun usage(): UsageDao

    companion object {
        fun build(ctx: Context): AppDatabase =
            Room.databaseBuilder(ctx.applicationContext, AppDatabase::class.java, "kaitaz_v1.db")
                .fallbackToDestructiveMigration()
                .build()
    }
}
