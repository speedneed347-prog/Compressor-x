package com.example.data.database

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase

@Database(
    entities = [
        CompressedArchiveEntity::class,
        TransferSessionEntity::class,
        TransferChunkEntity::class
    ],
    version = 1,
    exportSchema = false
)
abstract class CompressXDatabase : RoomDatabase() {
    abstract fun archiveDao(): CompressedArchiveDao
    abstract fun transferSessionDao(): TransferSessionDao
    abstract fun transferChunkDao(): TransferChunkDao

    companion object {
        @Volatile
        private var INSTANCE: CompressXDatabase? = null

        fun getInstance(context: Context): CompressXDatabase =
            INSTANCE ?: synchronized(this) {
                INSTANCE ?: Room.databaseBuilder(
                    context.applicationContext,
                    CompressXDatabase::class.java,
                    "compressx.db"
                ).fallbackToDestructiveMigration(dropAllTables = false)
                    .build()
                    .also { INSTANCE = it }
            }
    }
}
