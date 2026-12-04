package com.ultra.assistant.evolution

import android.content.Context
import com.ultra.assistant.memory.DevelopmentMemoryEntity
import com.ultra.assistant.memory.EvolutionHistoryEntity
import com.ultra.assistant.memory.PrivacyGuard
import com.ultra.assistant.memory.UltraDatabase
import kotlinx.coroutines.flow.Flow
import java.util.UUID

/**
 * Isolated permanent development memory for ULTRA AI's autonomous evolution engine.
 * Keeps architectural findings, failed-attempt lessons, optimizations, and cycle checkpoints
 * completely separate from user personal memories.
 */
class DevelopmentMemoryStore(context: Context) {
    private val db = UltraDatabase.getInstance(context.applicationContext)
    private val devDao = db.developmentMemoryDao()
    private val historyDao = db.evolutionHistoryDao()

    val developmentMemoriesFlow: Flow<List<DevelopmentMemoryEntity>> = devDao.observeAll(80)
    val evolutionHistoryFlow: Flow<List<EvolutionHistoryEntity>> = historyDao.observeRecent(40)

    suspend fun getAllDevelopmentMemories(limit: Int = 80): List<DevelopmentMemoryEntity> =
        runCatching { devDao.getAll(limit) }.getOrDefault(emptyList())

    suspend fun getRecentEvolutionHistory(limit: Int = 40): List<EvolutionHistoryEntity> =
        runCatching { historyDao.getRecent(limit) }.getOrDefault(emptyList())

    suspend fun recordInsight(insight: DiscoveryInsight) {
        val now = System.currentTimeMillis()
        val safeTitle = PrivacyGuard.redact(insight.title).trim().take(100).ifBlank { "Engineering Insight" }
        val safeSummary = PrivacyGuard.redact(
            "${insight.evidence} | Plan: ${insight.suggestedImprovement}"
        ).trim().take(500)
        val stableId = "dev_${insight.category.lowercase()}_${safeTitle.lowercase().hashCode().toUInt()}"
        val entity = DevelopmentMemoryEntity(
            id = stableId,
            category = insight.category.uppercase().take(32),
            title = safeTitle,
            summary = safeSummary,
            codeReference = insight.targetPath.take(180),
            impactScore = insight.impactScore.coerceIn(1, 10),
            createdAtMillis = now,
            updatedAtMillis = now
        )
        runCatching { devDao.upsert(entity) }
    }

    suspend fun recordFailedAttempt(title: String, reason: String, codeReference: String = "") {
        val now = System.currentTimeMillis()
        val entity = DevelopmentMemoryEntity(
            id = "fail_${UUID.randomUUID().toString().replace("-", "").take(12)}",
            category = "FAILED_ATTEMPT",
            title = PrivacyGuard.redact(title).trim().take(100).ifBlank { "Evolution Attempt Failed" },
            summary = PrivacyGuard.redact(reason).trim().take(500),
            codeReference = codeReference.take(180),
            impactScore = 7,
            createdAtMillis = now,
            updatedAtMillis = now
        )
        runCatching { devDao.upsert(entity) }
    }

    suspend fun saveCycleCheckpoint(
        cycleId: String,
        stage: String,
        status: String,
        discoverySummary: String,
        proposalTitle: String = "",
        prBranch: String = "",
        prUrl: String = "",
        confidenceScore: Int = 0
    ) {
        val existing = runCatching { historyDao.getById(cycleId) }.getOrNull()
        val now = System.currentTimeMillis()
        val entry = EvolutionHistoryEntity(
            id = cycleId,
            cycleId = cycleId,
            stage = stage.take(40),
            status = status.take(24),
            discoverySummary = PrivacyGuard.redact(discoverySummary).take(400),
            proposalTitle = PrivacyGuard.redact(proposalTitle).take(140),
            prBranch = prBranch.take(120),
            prUrl = prUrl.take(260),
            confidenceScore = confidenceScore.coerceIn(0, 100),
            createdAtMillis = existing?.createdAtMillis ?: now,
            updatedAtMillis = now
        )
        runCatching { historyDao.upsert(entry) }
    }

    suspend fun updateCycleStatus(cycleId: String, status: String, stage: String) {
        runCatching {
            historyDao.updateStatus(
                id = cycleId,
                status = status.take(24),
                stage = stage.take(40),
                updatedAtMillis = System.currentTimeMillis()
            )
        }
    }

    suspend fun findResumableCycle(): EvolutionHistoryEntity? =
        runCatching { historyDao.getResumable() }.getOrNull()

    suspend fun deleteDevelopmentMemory(id: String) {
        runCatching { devDao.deleteById(id) }
    }

    suspend fun clearAll() {
        runCatching {
            devDao.clearAll()
            historyDao.clearAll()
        }
    }
}
