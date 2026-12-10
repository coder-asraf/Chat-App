package com.example.data.local

import androidx.room.Database
import androidx.room.RoomDatabase
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase

@Database(
    entities = [
        UserEntity::class,
        ConversationEntity::class,
        MessageEntity::class,
        ContactEntity::class,
        DeviceEntity::class,
        TransferEntity::class,
        CallHistoryEntity::class,
        PendingOperationEntity::class
    ],
    version = 2,
    exportSchema = false
)
abstract class AppDatabase : RoomDatabase() {
    abstract fun userDao(): UserDao
    abstract fun conversationDao(): ConversationDao
    abstract fun messageDao(): MessageDao
    abstract fun contactDao(): ContactDao
    abstract fun deviceDao(): DeviceDao
    abstract fun transferDao(): TransferDao
    abstract fun callHistoryDao(): CallHistoryDao
    abstract fun pendingOperationDao(): PendingOperationDao

    companion object {
        const val DATABASE_NAME = "cipherlink_local.db"

        val MIGRATION_1_2 = object : Migration(1, 2) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    "ALTER TABLE conversations ADD COLUMN isPeerTyping INTEGER NOT NULL DEFAULT 0"
                )
                db.execSQL(
                    "ALTER TABLE messages ADD COLUMN deliveredDeviceIds TEXT NOT NULL DEFAULT ''"
                )
            }
        }
    }
}
