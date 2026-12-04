package com.ultra.assistant.memory

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase

@Database(
    entities = [
        MemoryRecordEntity::class,
        MemoryFtsEntity::class,
        ResearchReportEntity::class,
        FeedbackSignalEntity::class,
        ConversationSessionEntity::class,
        ConversationMessageEntity::class,
        AuditLogEntity::class,
        AutomationRuleEntity::class,
        DevelopmentMemoryEntity::class,
        EvolutionHistoryEntity::class
    ],
    version = 5,
    exportSchema = false
)
abstract class UltraDatabase : RoomDatabase() {
    abstract fun memoryDao(): MemoryDao
    abstract fun researchReportDao(): ResearchReportDao
    abstract fun feedbackSignalDao(): FeedbackSignalDao
    abstract fun conversationDao(): ConversationDao
    abstract fun auditLogDao(): AuditLogDao
    abstract fun automationRuleDao(): AutomationRuleDao
    abstract fun developmentMemoryDao(): DevelopmentMemoryDao
    abstract fun evolutionHistoryDao(): EvolutionHistoryDao

    companion object {
        @Volatile
        private var instance: UltraDatabase? = null

        private val MIGRATION_1_2 = object : Migration(1, 2) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `conversation_sessions` (
                        `id` TEXT NOT NULL,
                        `title` TEXT NOT NULL,
                        `createdAtMillis` INTEGER NOT NULL,
                        `updatedAtMillis` INTEGER NOT NULL,
                        PRIMARY KEY(`id`)
                    )
                    """.trimIndent()
                )
                db.execSQL(
                    "ALTER TABLE `conversation_messages` ADD COLUMN `sessionId` TEXT NOT NULL DEFAULT 'default'"
                )
                db.execSQL(
                    "ALTER TABLE `conversation_messages` ADD COLUMN `providerLabel` TEXT NOT NULL DEFAULT ''"
                )
            }
        }

        private val MIGRATION_2_3 = object : Migration(2, 3) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    "ALTER TABLE `conversation_messages` ADD COLUMN `thoughtSummary` TEXT NOT NULL DEFAULT ''"
                )
            }
        }

        val MIGRATION_3_4 = object : Migration(3, 4) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE `memories` ADD COLUMN `importance` INTEGER NOT NULL DEFAULT 5")
                db.execSQL("ALTER TABLE `memories` ADD COLUMN `accessCount` INTEGER NOT NULL DEFAULT 0")
                db.execSQL("ALTER TABLE `memories` ADD COLUMN `lastAccessedMillis` INTEGER NOT NULL DEFAULT 0")
                db.execSQL("ALTER TABLE `memories` ADD COLUMN `updatedAtMillis` INTEGER NOT NULL DEFAULT 0")
                db.execSQL("ALTER TABLE `memories` ADD COLUMN `embeddingVector` TEXT NOT NULL DEFAULT ''")
                db.execSQL("ALTER TABLE `memories` ADD COLUMN `encrypted` INTEGER NOT NULL DEFAULT 0")
                db.execSQL("ALTER TABLE `memories` ADD COLUMN `confidence` REAL NOT NULL DEFAULT 0.85")
                db.execSQL("ALTER TABLE `memories` ADD COLUMN `pinned` INTEGER NOT NULL DEFAULT 0")

                db.execSQL(
                    "CREATE VIRTUAL TABLE IF NOT EXISTS `memories_fts` USING FTS4(`category` TEXT NOT NULL, `title` TEXT NOT NULL, `content` TEXT NOT NULL, content=`memories`)"
                )
                db.execSQL(
                    "CREATE TRIGGER IF NOT EXISTS `room_fts_content_sync_memories_fts_BEFORE_UPDATE` BEFORE UPDATE ON `memories` BEGIN DELETE FROM `memories_fts` WHERE `docid`=OLD.`rowid`; END"
                )
                db.execSQL(
                    "CREATE TRIGGER IF NOT EXISTS `room_fts_content_sync_memories_fts_BEFORE_DELETE` BEFORE DELETE ON `memories` BEGIN DELETE FROM `memories_fts` WHERE `docid`=OLD.`rowid`; END"
                )
                db.execSQL(
                    "CREATE TRIGGER IF NOT EXISTS `room_fts_content_sync_memories_fts_AFTER_UPDATE` AFTER UPDATE ON `memories` BEGIN INSERT INTO `memories_fts`(`docid`, `category`, `title`, `content`) VALUES (NEW.`rowid`, NEW.`category`, NEW.`title`, NEW.`content`); END"
                )
                db.execSQL(
                    "CREATE TRIGGER IF NOT EXISTS `room_fts_content_sync_memories_fts_AFTER_INSERT` AFTER INSERT ON `memories` BEGIN INSERT INTO `memories_fts`(`docid`, `category`, `title`, `content`) VALUES (NEW.`rowid`, NEW.`category`, NEW.`title`, NEW.`content`); END"
                )
                db.execSQL("INSERT INTO `memories_fts`(`memories_fts`) VALUES('rebuild')")

                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `research_reports` (
                        `id` TEXT NOT NULL,
                        `query` TEXT NOT NULL,
                        `mode` TEXT NOT NULL,
                        `executiveSummary` TEXT NOT NULL,
                        `detailedFindings` TEXT NOT NULL,
                        `citationsJson` TEXT NOT NULL,
                        `contradictions` TEXT NOT NULL,
                        `limitations` TEXT NOT NULL,
                        `recommendations` TEXT NOT NULL,
                        `sourceCount` INTEGER NOT NULL,
                        `providerLabel` TEXT NOT NULL DEFAULT '',
                        `createdAtMillis` INTEGER NOT NULL,
                        PRIMARY KEY(`id`)
                    )
                    """.trimIndent()
                )

                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `feedback_signals` (
                        `id` TEXT NOT NULL,
                        `toolId` TEXT NOT NULL,
                        `agentRole` TEXT NOT NULL,
                        `intentCategory` TEXT NOT NULL,
                        `success` INTEGER NOT NULL,
                        `userRating` INTEGER NOT NULL DEFAULT 0,
                        `note` TEXT NOT NULL DEFAULT '',
                        `timestampMillis` INTEGER NOT NULL,
                        PRIMARY KEY(`id`)
                    )
                    """.trimIndent()
                )
            }
        }

        val MIGRATION_4_5 = object : Migration(4, 5) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `development_memories` (
                        `id` TEXT NOT NULL,
                        `category` TEXT NOT NULL,
                        `title` TEXT NOT NULL,
                        `summary` TEXT NOT NULL,
                        `codeReference` TEXT NOT NULL DEFAULT '',
                        `impactScore` INTEGER NOT NULL DEFAULT 5,
                        `createdAtMillis` INTEGER NOT NULL,
                        `updatedAtMillis` INTEGER NOT NULL,
                        PRIMARY KEY(`id`)
                    )
                    """.trimIndent()
                )
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `evolution_history` (
                        `id` TEXT NOT NULL,
                        `cycleId` TEXT NOT NULL,
                        `stage` TEXT NOT NULL,
                        `status` TEXT NOT NULL,
                        `discoverySummary` TEXT NOT NULL,
                        `proposalTitle` TEXT NOT NULL DEFAULT '',
                        `prBranch` TEXT NOT NULL DEFAULT '',
                        `prUrl` TEXT NOT NULL DEFAULT '',
                        `confidenceScore` INTEGER NOT NULL DEFAULT 0,
                        `createdAtMillis` INTEGER NOT NULL,
                        `updatedAtMillis` INTEGER NOT NULL,
                        PRIMARY KEY(`id`)
                    )
                    """.trimIndent()
                )
            }
        }

        fun getInstance(context: Context): UltraDatabase {
            return instance ?: synchronized(this) {
                instance ?: Room.databaseBuilder(
                    context.applicationContext,
                    UltraDatabase::class.java,
                    "ultra_ai_memory.db"
                )
                    .addMigrations(MIGRATION_1_2, MIGRATION_2_3, MIGRATION_3_4, MIGRATION_4_5)
                    .build()
                    .also { instance = it }
            }
        }
    }
}
