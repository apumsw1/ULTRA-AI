package com.ultra.assistant.brain

import com.ultra.assistant.evolution.LivingAgentState
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

enum class AgentRole(val displayName: String, val domain: String) {
    RESEARCH("Research Agent", "Multi-source synthesis & verified citations"),
    MEMORY("Memory Agent", "Hybrid FTS4 + semantic recall & deduplication"),
    REASONING("Reasoning Agent", "Analytical decomposition & trade-offs"),
    CODING("Coding Agent", "Architecture, debugging & technical guidance"),
    ANDROID_CONTROL("Android Control Agent", "Apps, Accessibility UI, calls, SMS & settings"),
    VOICE("Voice & Language Agent", "Mixed Bn/Hi/En speech, TTS & barge-in"),
    PLANNING("Planning Agent", "Multi-step tool sequencing & goal tracking"),
    SECURITY("Security & Privacy Agent", "PrivacyGuard, HTTPS & confirmation gates"),
    VERIFICATION("Verification Agent", "Output truth check & tool status audit"),
    COMMUNICATION("Communication Agent", "Personality, tone & ChatGPT-style dialogue")
}

data class AgentHandoffEvent(
    val from: AgentRole,
    val to: AgentRole,
    val reason: String,
    val timestampMillis: Long = System.currentTimeMillis()
)

data class ThinkingStep(
    val stage: String,
    val summary: String,
    val status: String = "DONE"
)

data class BrainTelemetryState(
    val activeAgent: AgentRole = AgentRole.COMMUNICATION,
    val livingState: LivingAgentState = LivingAgentState.IDLE,
    val brainHealth: String = "Optimal",
    val currentTask: String = "Standby — awaiting voice or text command",
    val lastDetectedLanguage: String = "Auto",
    val lastEmotionalTone: String = "Neutral",
    val thinkingSteps: List<ThinkingStep> = emptyList(),
    val recentHandoffs: List<AgentHandoffEvent> = emptyList(),
    val activeBrainEngine: String = "Hybrid Free Brain"
)

class AgentOrchestrator {
    private val _telemetry = MutableStateFlow(BrainTelemetryState())
    val telemetry: StateFlow<BrainTelemetryState> = _telemetry.asStateFlow()

    fun updateActiveBrainEngine(engineLabel: String) {
        if (engineLabel.isNotBlank()) {
            _telemetry.value = _telemetry.value.copy(activeBrainEngine = engineLabel.take(64))
        }
    }

    fun updateLivingState(state: LivingAgentState) {
        _telemetry.value = _telemetry.value.copy(livingState = state)
    }

    fun selectPrimaryAgent(intent: IntentAnalysis, input: String): AgentRole {
        val lower = input.lowercase()
        return when (intent.category) {
            IntentCategory.RESEARCH -> AgentRole.RESEARCH
            IntentCategory.MEMORY_SAVE, IntentCategory.MEMORY_FORGET -> AgentRole.MEMORY
            IntentCategory.VOICE_CONFIG -> AgentRole.VOICE
            IntentCategory.APP_OPEN,
            IntentCategory.SCREEN_INSPECT,
            IntentCategory.SCREEN_ACTION,
            IntentCategory.NOTIFICATION_READ,
            IntentCategory.SMS_PREPARE,
            IntentCategory.PHONE_CALL,
            IntentCategory.REMINDER,
            IntentCategory.DEVICE_CONTROL,
            IntentCategory.EMAIL_ACTION,
            IntentCategory.WEB_SEARCH,
            IntentCategory.YOUTUBE_SEARCH,
            IntentCategory.MUSIC_SEARCH -> AgentRole.ANDROID_CONTROL
            IntentCategory.CONVERSATION -> when {
                listOf("code", "kotlin", "python", "bug", "error", "api", "sql", "worker", "android").any {
                    lower.contains(it)
                } -> AgentRole.CODING
                listOf("remember", "memory", "মনে আছে", "याद है").any { lower.contains(it) } -> AgentRole.MEMORY
                IntentEngine.isAnalyticalOrInformationalQuestion(lower) -> AgentRole.REASONING
                else -> AgentRole.COMMUNICATION
            }
        }
    }

    fun startTurn(
        task: String,
        primaryAgent: AgentRole,
        detectedLanguage: String,
        tone: EmotionalTone,
        steps: List<ThinkingStep>
    ) {
        val mappedLiving = when (primaryAgent) {
            AgentRole.RESEARCH -> LivingAgentState.RESEARCHING
            AgentRole.CODING -> LivingAgentState.CODING
            AgentRole.ANDROID_CONTROL, AgentRole.PLANNING -> LivingAgentState.EXECUTING
            AgentRole.VOICE -> LivingAgentState.LISTENING
            else -> LivingAgentState.THINKING
        }
        _telemetry.value = _telemetry.value.copy(
            activeAgent = primaryAgent,
            livingState = mappedLiving,
            currentTask = task.take(100),
            lastDetectedLanguage = detectedLanguage,
            lastEmotionalTone = tone.label,
            thinkingSteps = steps
        )
    }

    fun recordHandoff(from: AgentRole, to: AgentRole, reason: String) {
        if (from == to) return
        val event = AgentHandoffEvent(from, to, reason.take(120))
        _telemetry.value = _telemetry.value.copy(
            activeAgent = to,
            recentHandoffs = (listOf(event) + _telemetry.value.recentHandoffs).take(14)
        )
    }

    fun updateThinkingSteps(steps: List<ThinkingStep>, health: String = _telemetry.value.brainHealth) {
        _telemetry.value = _telemetry.value.copy(
            thinkingSteps = steps,
            brainHealth = health
        )
    }

    fun finishTurn(taskSummary: String = "Standby — ready for next command") {
        _telemetry.value = _telemetry.value.copy(
            livingState = LivingAgentState.IDLE,
            currentTask = taskSummary.take(100)
        )
    }
}
