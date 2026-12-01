package com.ultra.assistant.brain

import com.ultra.assistant.awareness.AwarenessSnapshot

object ThinkingEngine {
    fun buildInitialPipeline(
        intent: IntentAnalysis,
        primaryAgent: AgentRole,
        memoryMatchCount: Int,
        awareness: AwarenessSnapshot,
        isCompound: Boolean
    ): List<ThinkingStep> {
        val strategy = when {
            intent.category == IntentCategory.RESEARCH -> "Multi-source Worker research + citations"
            intent.category == IntentCategory.VOICE_CONFIG -> "Immediate local voice/personality update + TTS refresh"
            isCompound -> "Multi-step Planning -> Open App -> Accessibility Observe-Act"
            primaryAgent == AgentRole.ANDROID_CONTROL -> "Direct validated Android tool dispatch"
            awareness.isOnline -> "Personality-aware online AI reasoning"
            else -> "Offline local engine & device telemetry"
        }
        return listOf(
            ThinkingStep("1. Understanding", "Parsed ${intent.category.name} (${intent.detectedLanguage})", "DONE"),
            ThinkingStep("2. Context & Memory", "Recalled $memoryMatchCount relevant memory item(s); ${if (awareness.isOnline) "Online" else "Offline"}", "DONE"),
            ThinkingStep("3. Agent Routing", "Assigned ${primaryAgent.displayName}", "DONE"),
            ThinkingStep("4. Execution Strategy", strategy, "ACTIVE"),
            ThinkingStep("5. Security & Verification", "PrivacyGuard & Confirmation Gates armed", "PENDING")
        )
    }

    fun markVerified(steps: List<ThinkingStep>, allSucceeded: Boolean): List<ThinkingStep> {
        return steps.map { step ->
            when {
                step.stage.startsWith("4.") -> step.copy(status = if (allSucceeded) "DONE" else "WARN")
                step.stage.startsWith("5.") -> step.copy(
                    summary = if (allSucceeded) "Output & tool states verified" else "Completed with user follow-up guidance",
                    status = if (allSucceeded) "DONE" else "WARN"
                )
                else -> step
            }
        }
    }
}
