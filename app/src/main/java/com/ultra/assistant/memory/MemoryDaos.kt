package com.ultra.assistant.memory

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import kotlinx.coroutines.flow.Flow

@Dao
interface MemoryDao {
    @Query("SELECT * FROM memories ORDER BY pinned DESC, importance DESC, updatedAtMillis DESC")
    fun observeAll(): Flow<List<MemoryRecordEntity>>

    @Query("SELECT * FROM memories WHERE expiresAtMillis = 0 OR expiresAtMillis > :nowMillis ORDER BY pinned DESC, importance DESC, updatedAtMillis DESC LIMIT :limit")
    suspend fun getActiveMemories(nowMillis: Long, limit: Int = 100): List<MemoryRecordEntity>

    @Query(
        """
        SELECT memories.* FROM memories
        JOIN memories_fts ON memories.rowid = memories_fts.rowid
        WHERE memories_fts MATCH :ftsQuery
        AND (memories.expiresAtMillis = 0 OR memories.expiresAtMillis > :nowMillis)
        ORDER BY memories.pinned DESC, memories.importance DESC, memories.updatedAtMillis DESC
        LIMIT :limit
        """
    )
    suspend fun searchFts(ftsQuery: String, nowMillis: Long, limit: Int = 25): List<MemoryRecordEntity>

    @Query("SELECT * FROM memories WHERE id = :id LIMIT 1")
    suspend fun getById(id: String): MemoryRecordEntity?

    @Query("UPDATE memories SET accessCount = accessCount + 1, lastAccessedMillis = :nowMillis WHERE id = :id")
    suspend fun markAccessed(id: String, nowMillis: Long)

    @Query("UPDATE memories SET pinned = :pinned, updatedAtMillis = :nowMillis WHERE id = :id")
    suspend fun setPinned(id: String, pinned: Boolean, nowMillis: Long)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(record: MemoryRecordEntity)

    @Query("DELETE FROM memories WHERE id = :id")
    suspend fun deleteById(id: String)

    @Query("DELETE FROM memories WHERE expiresAtMillis > 0 AND expiresAtMillis <= :nowMillis")
    suspend fun purgeExpired(nowMillis: Long): Int

    @Query("DELETE FROM memories")
    suspend fun clearAll()
}

@Dao
interface ResearchReportDao {
    @Query("SELECT * FROM research_reports ORDER BY createdAtMillis DESC LIMIT :limit")
    fun observeRecent(limit: Int = 30): Flow<List<ResearchReportEntity>>

    @Query("SELECT * FROM research_reports ORDER BY createdAtMillis DESC LIMIT :limit")
    suspend fun getRecent(limit: Int = 30): List<ResearchReportEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(report: ResearchReportEntity)

    @Query("DELETE FROM research_reports WHERE id = :id")
    suspend fun deleteById(id: String)

    @Query("DELETE FROM research_reports")
    suspend fun clearAll()
}

@Dao
interface FeedbackSignalDao {
    @Query("SELECT * FROM feedback_signals ORDER BY timestampMillis DESC LIMIT :limit")
    fun observeRecent(limit: Int = 60): Flow<List<FeedbackSignalEntity>>

    @Query("SELECT * FROM feedback_signals ORDER BY timestampMillis DESC LIMIT :limit")
    suspend fun getRecent(limit: Int = 100): List<FeedbackSignalEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insert(signal: FeedbackSignalEntity)

    @Query("DELETE FROM feedback_signals WHERE timestampMillis < :cutoffMillis")
    suspend fun pruneOlderThan(cutoffMillis: Long): Int

    @Query("DELETE FROM feedback_signals")
    suspend fun clearAll()
}

@Dao
interface ConversationDao {
    @Query("SELECT * FROM conversation_sessions ORDER BY updatedAtMillis DESC")
    fun observeSessions(): Flow<List<ConversationSessionEntity>>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertSession(session: ConversationSessionEntity)

    @Query("DELETE FROM conversation_sessions WHERE id = :sessionId")
    suspend fun deleteSession(sessionId: String)

    @Query("DELETE FROM conversation_sessions")
    suspend fun clearAllSessions()

    @Query("SELECT * FROM conversation_messages WHERE sessionId = :sessionId ORDER BY timestampMillis ASC LIMIT :limit")
    fun observeBySession(sessionId: String, limit: Int = 120): Flow<List<ConversationMessageEntity>>

    @Query("SELECT * FROM conversation_messages ORDER BY timestampMillis ASC LIMIT :limit")
    fun observeRecent(limit: Int = 120): Flow<List<ConversationMessageEntity>>

    @Query("SELECT * FROM conversation_messages WHERE sessionId = :sessionId ORDER BY timestampMillis DESC LIMIT :limit")
    suspend fun getLatestForSession(sessionId: String, limit: Int = 16): List<ConversationMessageEntity>

    @Query("SELECT * FROM conversation_messages ORDER BY timestampMillis DESC LIMIT :limit")
    suspend fun getLatest(limit: Int = 16): List<ConversationMessageEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insert(message: ConversationMessageEntity)

    @Query("DELETE FROM conversation_messages WHERE sessionId = :sessionId")
    suspend fun clearSessionMessages(sessionId: String)

    @Query("DELETE FROM conversation_messages")
    suspend fun clearAll()
}

@Dao
interface AuditLogDao {
    @Query("SELECT * FROM audit_logs ORDER BY timestampMillis DESC LIMIT :limit")
    fun observeRecent(limit: Int = 100): Flow<List<AuditLogEntity>>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insert(entry: AuditLogEntity)

    @Query("DELETE FROM audit_logs")
    suspend fun clearAll()
}

@Dao
interface AutomationRuleDao {
    @Query("SELECT * FROM automation_rules ORDER BY createdAtMillis DESC")
    fun observeAll(): Flow<List<AutomationRuleEntity>>

    @Query("SELECT * FROM automation_rules WHERE enabled = 1")
    suspend fun getEnabledRules(): List<AutomationRuleEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(rule: AutomationRuleEntity)

    @Query("DELETE FROM automation_rules WHERE id = :id")
    suspend fun deleteById(id: String)
}

@Dao
interface DevelopmentMemoryDao {
    @Query("SELECT * FROM development_memories ORDER BY impactScore DESC, updatedAtMillis DESC LIMIT :limit")
    fun observeAll(limit: Int = 80): Flow<List<DevelopmentMemoryEntity>>

    @Query("SELECT * FROM development_memories ORDER BY impactScore DESC, updatedAtMillis DESC LIMIT :limit")
    suspend fun getAll(limit: Int = 80): List<DevelopmentMemoryEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(item: DevelopmentMemoryEntity)

    @Query("DELETE FROM development_memories WHERE id = :id")
    suspend fun deleteById(id: String)

    @Query("DELETE FROM development_memories")
    suspend fun clearAll()
}

@Dao
interface EvolutionHistoryDao {
    @Query("SELECT * FROM evolution_history ORDER BY updatedAtMillis DESC LIMIT :limit")
    fun observeRecent(limit: Int = 40): Flow<List<EvolutionHistoryEntity>>

    @Query("SELECT * FROM evolution_history ORDER BY updatedAtMillis DESC LIMIT :limit")
    suspend fun getRecent(limit: Int = 40): List<EvolutionHistoryEntity>

    @Query("SELECT * FROM evolution_history WHERE id = :id LIMIT 1")
    suspend fun getById(id: String): EvolutionHistoryEntity?

    @Query("SELECT * FROM evolution_history WHERE status IN ('PENDING', 'RUNNING', 'PAUSED') ORDER BY updatedAtMillis DESC LIMIT 1")
    suspend fun getResumable(): EvolutionHistoryEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(entry: EvolutionHistoryEntity)

    @Query("UPDATE evolution_history SET status = :status, stage = :stage, updatedAtMillis = :updatedAtMillis WHERE id = :id")
    suspend fun updateStatus(id: String, status: String, stage: String, updatedAtMillis: Long)

    @Query("DELETE FROM evolution_history")
    suspend fun clearAll()
}

