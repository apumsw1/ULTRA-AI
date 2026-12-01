package com.ultra.assistant.brain

import android.content.Context
import com.ultra.assistant.memory.FeedbackSignalEntity
import com.ultra.assistant.memory.UltraDatabase
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import java.util.UUID

data class AgentHealthStats(
    val totalSignals: Int = 0,
    val successRatePercent: Int = 100,
    val positiveFeedbackCount: Int = 0,
    val negativeFeedbackCount: Int = 0,
    val topReliableTools: List<String> = emptyList(),
    val recentSignals: List<FeedbackSignalEntity> = emptyList()
)

/**
 * Tracks real tool execution outcomes and explicit user feedback locally in Room
 * so ULTRA AI learns which workflows perform reliably without altering source code
 * or bypassing security policies.
 */
class FeedbackLearningManager(context: Context) {
    private val dao = UltraDatabase.getInstance(context.applicationContext).feedbackSignalDao()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private val _stats = MutableStateFlow(AgentHealthStats())
    val stats: StateFlow<AgentHealthStats> = _stats.asStateFlow()

    init {
        scope.launch { refreshStats() }
    }

    suspend fun recordOutcome(
        toolId: String,
        agentRole: AgentRole,
        intentCategory: IntentCategory,
        success: Boolean,
        note: String = ""
    ) {
        val entity = FeedbackSignalEntity(
            id = "fb_${UUID.randomUUID().toString().replace("-", "").take(12)}",
            toolId = toolId.take(64),
            agentRole = agentRole.name,
            intentCategory = intentCategory.name,
            success = success,
            userRating = 0,
            note = note.take(180)
        )
        runCatching { dao.insert(entity) }
        refreshStats()
    }

    suspend fun recordUserRating(
        positive: Boolean,
        topicOrTool: String,
        note: String = ""
    ) {
        val entity = FeedbackSignalEntity(
            id = "fb_${UUID.randomUUID().toString().replace("-", "").take(12)}",
            toolId = topicOrTool.ifBlank { "conversation" }.take(64),
            agentRole = AgentRole.COMMUNICATION.name,
            intentCategory = IntentCategory.CONVERSATION.name,
            success = positive,
            userRating = if (positive) 1 else -1,
            note = note.take(180)
        )
        runCatching { dao.insert(entity) }
        refreshStats()
    }

    suspend fun clearAll() {
        runCatching { dao.clearAll() }
        refreshStats()
    }

    suspend fun refreshStats() {
        val rows = runCatching { dao.getRecent(100) }.getOrDefault(emptyList())
        if (rows.isEmpty()) {
            _stats.value = AgentHealthStats()
            return
        }
        val successes = rows.count { it.success }
        val rate = ((successes * 100.0) / rows.size).toInt().coerceIn(0, 100)
        val pos = rows.count { it.userRating > 0 }
        val neg = rows.count { it.userRating < 0 }
        val topTools = rows
            .filter { it.success && it.toolId != "conversation" }
            .groupingBy { it.toolId }
            .eachCount()
            .entries
            .sortedByDescending { it.value }
            .take(4)
            .map { "${it.key} (${it.value})" }

        _stats.value = AgentHealthStats(
            totalSignals = rows.size,
            successRatePercent = rate,
            positiveFeedbackCount = pos,
            negativeFeedbackCount = neg,
            topReliableTools = topTools,
            recentSignals = rows.take(15)
        )
    }
}
