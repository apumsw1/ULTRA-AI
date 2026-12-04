package com.ultra.assistant.memory

import androidx.room.Entity
import androidx.room.Fts4
import androidx.room.PrimaryKey

@Entity(tableName = "memories")
data class MemoryRecordEntity(
    @PrimaryKey val id: String,
    val category: String, // PREFERENCE, CONTEXT, CONVERSATION, KNOWLEDGE, INSTRUCTION, PROJECT, HABIT
    val title: String,
    val content: String,
    val createdAtMillis: Long,
    val expiresAtMillis: Long, // 0L = no expiration
    val syncedToCloud: Boolean = false,
    val importance: Int = 5, // 1..10
    val accessCount: Int = 0,
    val lastAccessedMillis: Long = createdAtMillis,
    val updatedAtMillis: Long = createdAtMillis,
    val embeddingVector: String = "",
    val encrypted: Boolean = false,
    val confidence: Float = 0.85f,
    val pinned: Boolean = false
)

@Fts4(contentEntity = MemoryRecordEntity::class)
@Entity(tableName = "memories_fts")
data class MemoryFtsEntity(
    val category: String,
    val title: String,
    val content: String
)

@Entity(tableName = "research_reports")
data class ResearchReportEntity(
    @PrimaryKey val id: String,
    val query: String,
    val mode: String, // QUICK, DEEP, TECHNICAL, COMPARATIVE, REPOSITORY, CONTINUOUS
    val executiveSummary: String,
    val detailedFindings: String,
    val citationsJson: String,
    val contradictions: String,
    val limitations: String,
    val recommendations: String,
    val sourceCount: Int,
    val providerLabel: String = "",
    val createdAtMillis: Long = System.currentTimeMillis()
)

@Entity(tableName = "feedback_signals")
data class FeedbackSignalEntity(
    @PrimaryKey val id: String,
    val toolId: String,
    val agentRole: String,
    val intentCategory: String,
    val success: Boolean,
    val userRating: Int = 0, // -1 = negative, 0 = automatic outcome, 1 = positive
    val note: String = "",
    val timestampMillis: Long = System.currentTimeMillis()
)

@Entity(tableName = "conversation_sessions")
data class ConversationSessionEntity(
    @PrimaryKey val id: String,
    val title: String,
    val createdAtMillis: Long = System.currentTimeMillis(),
    val updatedAtMillis: Long = System.currentTimeMillis()
)

@Entity(tableName = "conversation_messages")
data class ConversationMessageEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0L,
    val sessionId: String = "default",
    val role: String, // "user", "assistant", "tool"
    val content: String,
    val languageTag: String = "en-US",
    val providerLabel: String = "",
    val thoughtSummary: String = "",
    val timestampMillis: Long = System.currentTimeMillis()
)

@Entity(tableName = "audit_logs")
data class AuditLogEntity(
    @PrimaryKey val id: String,
    val toolId: String,
    val riskLevel: String, // LOW, MEDIUM, HIGH
    val status: String, // SUCCESS, FAILED, DENIED, AWAITING_CONFIRMATION
    val summary: String,
    val verified: Boolean,
    val timestampMillis: Long = System.currentTimeMillis()
)

@Entity(tableName = "automation_rules")
data class AutomationRuleEntity(
    @PrimaryKey val id: String,
    val name: String,
    val description: String,
    val triggerType: String, // VOICE_PHRASE, SCHEDULED_REMINDER, MANUAL_WORKFLOW
    val actionTool: String,
    val actionArgsJson: String,
    val enabled: Boolean = true,
    val createdAtMillis: Long = System.currentTimeMillis()
)

@Entity(tableName = "development_memories")
data class DevelopmentMemoryEntity(
    @PrimaryKey val id: String,
    val category: String, // BUG_PATTERN, OPTIMIZATION, ARCHITECTURE, FAILED_ATTEMPT, USER_INSIGHT
    val title: String,
    val summary: String,
    val codeReference: String = "",
    val impactScore: Int = 5, // 1..10
    val createdAtMillis: Long = System.currentTimeMillis(),
    val updatedAtMillis: Long = System.currentTimeMillis()
)

@Entity(tableName = "evolution_history")
data class EvolutionHistoryEntity(
    @PrimaryKey val id: String,
    val cycleId: String,
    val stage: String, // ANALYZING, LEARNING, PLANNING, PROPOSING_PR, COMPLETED, PAUSED, FAILED
    val status: String, // PENDING, RUNNING, PAUSED, COMPLETED, FAILED
    val discoverySummary: String,
    val proposalTitle: String = "",
    val prBranch: String = "",
    val prUrl: String = "",
    val confidenceScore: Int = 0, // 0..100
    val createdAtMillis: Long = System.currentTimeMillis(),
    val updatedAtMillis: Long = System.currentTimeMillis()
)

