package com.kaitaz.app.data.db

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase

@Database(
    entities = [
        ProviderEntity::class, ModelEntity::class, WorkspaceEntity::class,
        TagEntity::class, ConversationTagEntity::class,
        ConversationEntity::class, MessageEntity::class, AttachmentEntity::class,
        NoteEntity::class, NoteVersionEntity::class, MemoryEntity::class, UsageLogEntity::class
    ],
    version = 5,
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
                .addMigrations(MIGRATION_3_4, MIGRATION_4_5)
                // Hanya skema uji coba lama (v1-v2) yang boleh dibuat ulang. Mulai v3, data WAJIB dimigrasi:
                // setiap menaikkan `version`, tambahkan Migration baru di bawah.
                .fallbackToDestructiveMigrationFrom(1, 2)
                .build()

        val MIGRATION_3_4 = object : Migration(3, 4) {
            override fun migrate(db: SupportSQLiteDatabase) = SQL_3_4.forEach { db.execSQL(it) }
        }

        val MIGRATION_4_5 = object : Migration(4, 5) {
            override fun migrate(db: SupportSQLiteDatabase) = SQL_4_5.forEach { db.execSQL(it) }
        }
        val SQL_4_5 = listOf(
            "ALTER TABLE `models` ADD COLUMN `mediaJson` TEXT",
            "ALTER TABLE `memories` ADD COLUMN `core` INTEGER NOT NULL DEFAULT 0",
            "ALTER TABLE `memories` ADD COLUMN `previous` TEXT",
            "UPDATE `memories` SET `core` = 1 WHERE `workspaceId` = '' AND (`key` LIKE '%nama%' OR `key` LIKE '%panggil%' OR `key` LIKE '%bahasa%' OR `key` LIKE '%gaya%')"
        )

        val SQL_3_4 = listOf(
            "ALTER TABLE `models` ADD COLUMN `pricePerUnit` REAL NOT NULL DEFAULT 0",
            "ALTER TABLE `models` ADD COLUMN `capsManual` INTEGER NOT NULL DEFAULT 0",
            "CREATE TABLE IF NOT EXISTS `note_versions` (`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, `noteId` TEXT NOT NULL, `title` TEXT NOT NULL, `content` TEXT NOT NULL, `source` TEXT NOT NULL, `createdAt` INTEGER NOT NULL)",
            "CREATE TABLE IF NOT EXISTS `memories_new` (`key` TEXT NOT NULL, `value` TEXT NOT NULL, `workspaceId` TEXT NOT NULL, `updatedAt` INTEGER NOT NULL, PRIMARY KEY(`key`, `workspaceId`))",
            "INSERT OR REPLACE INTO `memories_new` (`key`, `value`, `workspaceId`, `updatedAt`) SELECT `key`, `value`, COALESCE(`workspaceId`, ''), `updatedAt` FROM `memories`",
            "DROP TABLE `memories`",
            "ALTER TABLE `memories_new` RENAME TO `memories`"
        )
    }
}
