package com.ultra.assistant.evolution

import com.ultra.assistant.awareness.AwarenessEngine
import com.ultra.assistant.brain.BrainCircuitState
import com.ultra.assistant.brain.FeedbackLearningManager
import com.ultra.assistant.brain.ProviderHealthManager
import com.ultra.assistant.brain.ProviderHealthStatus
import com.ultra.assistant.brain.UltraBrainRouter
import com.ultra.assistant.data.LocalSettingsRepository
import kotlinx.coroutines.flow.first

/**
 * Evaluates real runtime telemetry (provider circuit health, latency, tool feedback outcomes,
 * device awareness) to discover concrete optimization opportunities & bug patterns without
 * hallucinating metrics.
 */
class SelfAnalysisEngine(
    private val settingsRepository: LocalSettingsRepository,
    private val healthManager: ProviderHealthManager,
    private val feedbackLearningManager: FeedbackLearningManager,
    private val awarenessEngine: AwarenessEngine,
    private val brainRouter: UltraBrainRouter
) {
    suspend fun analyzeSystem(refineWithAi: Boolean = false): List<DiscoveryInsight> {
        val findings = mutableListOf<DiscoveryInsight>()
        val settings = settingsRepository.settingsFlow.first()
        val healthMap = healthManager.healthState.value
        val feedbackStats = feedbackLearningManager.stats.value
        val awareness = awarenessEngine.refresh()

        // 1. Inspect AI Gateway circuit states & provider failures
        val unhealthyProviders = healthMap.values.filter {
            it.configured && (it.circuitState != BrainCircuitState.CLOSED || it.consecutiveFailures > 0 || it.status == ProviderHealthStatus.QUOTA_EXHAUSTED)
        }
        if (unhealthyProviders.isNotEmpty()) {
            val summary = unhealthyProviders.joinToString("; ") {
                "${it.engineId.displayName}: ${it.status.label} (${it.circuitState.label}, fails=${it.consecutiveFailures})"
            }
            findings += DiscoveryInsight(
                id = "disc_provider_health",
                category = "BUG_PATTERN",
                title = "Gateway provider degradation detected",
                evidence = summary,
                suggestedImprovement = "Shift priority toward healthy free-tier Workers AI / Local GGUF engines and verify failing endpoint credentials.",
                targetPath = "app/src/main/java/com/ultra/assistant/brain/UltraBrainRouter.kt",
                impactScore = 9,
                confidenceScore = 92
            )
        }

        // 2. Inspect slow provider latency (> 3500ms)
        val slowProviders = healthMap.values.filter { it.latencyMs > 3500L }
        if (slowProviders.isNotEmpty()) {
            val slowest = slowProviders.maxByOrNull { it.latencyMs }!!
            findings += DiscoveryInsight(
                id = "disc_latency_${slowest.engineId.id.lowercase()}",
                category = "OPTIMIZATION",
                title = "High inference latency on ${slowest.engineId.displayName}",
                evidence = "Measured ${slowest.latencyMs}ms round-trip latency.",
                suggestedImprovement = "Prefer Turbo / Workers AI / Local Q4_K_M routing for low-complexity chat and keep in-flight deduplication active.",
                targetPath = "app/src/main/java/com/ultra/assistant/brain/UltraBrainRouter.kt",
                impactScore = 7,
                confidenceScore = 88
            )
        }

        // 3. Inspect tool & agent reliability telemetry
        if (feedbackStats.totalSignals >= 3 && feedbackStats.successRatePercent < 85) {
            val failingNote = feedbackStats.recentSignals
                .filter { !it.success }
                .take(3)
                .joinToString("; ") { "${it.toolId}: ${it.note.ifBlank { "failed" }}" }
            findings += DiscoveryInsight(
                id = "disc_tool_reliability",
                category = "BUG_PATTERN",
                title = "Tool execution reliability below 85% (${feedbackStats.successRatePercent}%)",
                evidence = failingNote.ifBlank { "${feedbackStats.totalSignals} signals recorded." },
                suggestedImprovement = "Add tighter argument validation, permission pre-checks, or clearer fallback prompts before executing affected tools.",
                targetPath = "app/src/main/java/com/ultra/assistant/brain/AgentManager.kt",
                impactScore = 8,
                confidenceScore = 86
            )
        }

        // 4. Inspect device memory & battery constraints
        if (awareness.totalRamGb > 0.0 && awareness.freeRamGb < 1.2) {
            findings += DiscoveryInsight(
                id = "disc_ram_pressure",
                category = "OPTIMIZATION",
                title = "Low available device RAM (${"%.1f".format(awareness.freeRamGb)} GB)",
                evidence = "Total RAM ${"%.1f".format(awareness.totalRamGb)} GB; background local LLM footprint should stay conservative.",
                suggestedImprovement = "Keep local model auto-unload active (${settings.localModelAutoUnloadMinutes}m) and prefer 1B Q4_K_M quantization.",
                targetPath = "app/src/main/java/com/ultra/assistant/localai/LocalInferenceEngine.kt",
                impactScore = 7,
                confidenceScore = 90
            )
        }

        // 5. Inspect offline fallback readiness
        if (!awareness.isOnline && !settings.localAiEnabled) {
            findings += DiscoveryInsight(
                id = "disc_offline_readiness",
                category = "ARCHITECTURE",
                title = "Device is offline while Local On-Device AI is disabled",
                evidence = "Only Rule-Based Fallback is active offline.",
                suggestedImprovement = "Enable Local On-Device AI and download a verified GGUF model for full offline reasoning.",
                targetPath = "app/src/main/java/com/ultra/assistant/localai/ModelDownloadManager.kt",
                impactScore = 8,
                confidenceScore = 95
            )
        }

        // 6. Baseline healthy architecture insight when everything is nominal
        if (findings.isEmpty()) {
            findings += DiscoveryInsight(
                id = "disc_nominal_baseline",
                category = "ARCHITECTURE",
                title = "All ULTRA subsystems nominal — continuous optimization active",
                evidence = "Success rate ${feedbackStats.successRatePercent}%, active telemetry collected across ${healthMap.size} engines.",
                suggestedImprovement = "Maintain encrypted cloud/local memory hygiene and inspect Research source corroboration logs.",
                targetPath = "docs/evolution/health-snapshot.md",
                impactScore = 5,
                confidenceScore = 85
            )
        }

        if (refineWithAi && awareness.isOnline && findings.isNotEmpty()) {
            val top = findings.first()
            val prompt = """
                As ULTRA AI's software evolution engineer, review this real diagnostic finding and suggest ONE concise, safe actionable engineering improvement (1-2 sentences, no code):
                Title: ${top.title}
                Evidence: ${top.evidence}
                Target: ${top.targetPath}
            """.trimIndent()
            val aiRes = runCatching {
                brainRouter.reasonAndPlan(
                    userMessage = prompt,
                    history = emptyList(),
                    memoryContext = "",
                    toolCatalogJson = "[]",
                    screenContext = "",
                    languageLabel = "English"
                )
            }.getOrNull()
            val refinedText = aiRes?.getOrNull()?.second?.directReply?.trim().orEmpty()
            if (refinedText.isNotBlank() && !refinedText.contains("unavailable", ignoreCase = true)) {
                findings[0] = top.copy(suggestedImprovement = refinedText.take(360))
            }
        }

        return findings.sortedWith(
            compareByDescending<DiscoveryInsight> { it.impactScore }
                .thenByDescending { it.confidenceScore }
        )
    }
}
