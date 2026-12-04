package com.ultra.assistant.evolution

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import com.ultra.assistant.awareness.AwarenessEngine
import com.ultra.assistant.data.LocalSettingsRepository
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import java.util.UUID

/**
 * Coordinates ULTRA AI's autonomous engineering lifecycle:
 * Self-Analysis -> Learning Memory (Room v5) -> Engineering Plan -> Isolated Draft PR Proposal.
 * Supports pause/resume/cancel checkpoints, enforces Wi-Fi & battery guardrails,
 * and never modifies `main` directly.
 */
class AutonomousDevelopmentManager(
    context: Context,
    private val settingsRepository: LocalSettingsRepository,
    private val memoryStore: DevelopmentMemoryStore,
    private val selfAnalysisEngine: SelfAnalysisEngine,
    private val gitHubClient: GitHubDeveloperClient,
    private val awarenessEngine: AwarenessEngine
) {
    private val appContext = context.applicationContext
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private val _cycleState = MutableStateFlow(EvolutionCycleState())
    val cycleState: StateFlow<EvolutionCycleState> = _cycleState.asStateFlow()

    private val _repoStatus = MutableStateFlow(GitHubRepoStatus())
    val repoStatus: StateFlow<GitHubRepoStatus> = _repoStatus.asStateFlow()

    private val _livingState = MutableStateFlow<LivingAgentState?>(null)
    val livingState: StateFlow<LivingAgentState?> = _livingState.asStateFlow()

    @Volatile
    private var pauseRequested = false

    private var activeJob: Job? = null

    val developmentMemoriesFlow = memoryStore.developmentMemoriesFlow
    val evolutionHistoryFlow = memoryStore.evolutionHistoryFlow

    suspend fun refreshGitHubStatus(): GitHubRepoStatus {
        val status = gitHubClient.fetchRepoStatus()
        _repoStatus.value = status
        return status
    }

    fun hasRuntimeGitHubToken(): Boolean = gitHubClient.hasRuntimeGitHubToken()

    fun saveRuntimeGitHubToken(token: String) {
        gitHubClient.saveRuntimeGitHubToken(token)
    }

    fun clearRuntimeGitHubToken() {
        gitHubClient.clearRuntimeGitHubToken()
    }

    fun pauseCycle() {
        pauseRequested = true
        val cur = _cycleState.value
        val cid = cur.activeCycleId
        _cycleState.value = cur.copy(
            status = EvolutionCycleStatus.PAUSED,
            isPaused = true,
            currentStage = "Paused by user",
            lastMessage = "Evolution cycle paused — checkpoint saved in Room.",
            lastUpdatedMillis = System.currentTimeMillis()
        )
        _livingState.value = null
        if (!cid.isNullOrBlank()) {
            scope.launch {
                memoryStore.updateCycleStatus(cid, "PAUSED", "PAUSED")
            }
        }
    }

    fun cancelCycle() {
        pauseRequested = true
        activeJob?.cancel()
        activeJob = null
        val cid = _cycleState.value.activeCycleId
        _livingState.value = null
        _cycleState.value = _cycleState.value.copy(
            status = EvolutionCycleStatus.IDLE,
            isPaused = false,
            activeCycleId = null,
            currentStage = "Standby",
            lastMessage = "Evolution cycle stopped.",
            lastUpdatedMillis = System.currentTimeMillis()
        )
        if (!cid.isNullOrBlank()) {
            scope.launch {
                memoryStore.updateCycleStatus(cid, "FAILED", "CANCELLED")
            }
        }
    }

    suspend fun runEvolutionCycle(
        proposeDraftPr: Boolean = false,
        respectPowerGuards: Boolean = true
    ): EvolutionCycleState {
        val settings = settingsRepository.settingsFlow.first()
        if (!settings.evolutionEnabled && respectPowerGuards) {
            return updateState(
                EvolutionCycleStatus.IDLE,
                stage = "Disabled",
                message = "Autonomous evolution is toggled off in settings."
            )
        }

        if (respectPowerGuards) {
            val awareness = awarenessEngine.refresh()
            if (awareness.batteryPercent in 1 until settings.evolutionMinBatteryPct && !awareness.isCharging) {
                return updateState(
                    EvolutionCycleStatus.PAUSED,
                    isPaused = true,
                    stage = "Battery Guard",
                    message = "Paused: battery ${awareness.batteryPercent}% is below ${settings.evolutionMinBatteryPct}% threshold."
                )
            }
            if (settings.evolutionWifiOnly && proposeDraftPr && !isOnUnmeteredOrWifi()) {
                return updateState(
                    EvolutionCycleStatus.PAUSED,
                    isPaused = true,
                    stage = "Wi-Fi Guard",
                    message = "Waiting for Wi-Fi before pushing Draft PR proposal."
                )
            }
        }

        pauseRequested = false
        val resumable = memoryStore.findResumableCycle()
        val cycleId = resumable?.cycleId ?: "evo_${UUID.randomUUID().toString().replace("-", "").take(10)}"

        try {
            _livingState.value = LivingAgentState.RESEARCHING
            updateState(
                EvolutionCycleStatus.ANALYZING,
                cycleId = cycleId,
                stage = "ANALYZING",
                message = "Inspecting gateway health, tool success rates, and device telemetry..."
            )
            memoryStore.saveCycleCheckpoint(
                cycleId = cycleId,
                stage = "ANALYZING",
                status = "RUNNING",
                discoverySummary = "Inspecting runtime telemetry"
            )

            if (pauseRequested) return handlePauseCheckpoint(cycleId, "Paused during self-analysis.")

            val insights = selfAnalysisEngine.analyzeSystem(refineWithAi = proposeDraftPr)
            if (pauseRequested) return handlePauseCheckpoint(cycleId, "Paused before recording discoveries.")

            _livingState.value = LivingAgentState.THINKING
            updateState(
                EvolutionCycleStatus.LEARNING,
                cycleId = cycleId,
                stage = "LEARNING",
                message = "Persisting ${insights.size} insight(s) to permanent Development Memory...",
                discoveries = insights
            )
            for (insight in insights) {
                memoryStore.recordInsight(insight)
            }

            val topInsight = insights.firstOrNull()
            memoryStore.saveCycleCheckpoint(
                cycleId = cycleId,
                stage = "PLANNING",
                status = "RUNNING",
                discoverySummary = topInsight?.title ?: "Nominal telemetry",
                proposalTitle = topInsight?.suggestedImprovement.orEmpty(),
                confidenceScore = topInsight?.confidenceScore ?: 80
            )

            if (pauseRequested) return handlePauseCheckpoint(cycleId, "Paused after recording discoveries.")

            var prUrl = ""
            var prBranch = ""
            if (proposeDraftPr && topInsight != null) {
                _livingState.value = LivingAgentState.CODING
                updateState(
                    EvolutionCycleStatus.PROPOSING_PR,
                    cycleId = cycleId,
                    stage = "PROPOSING_PR",
                    message = "Opening isolated ultra-evo/* Draft PR via Worker proxy...",
                    discoveries = insights
                )
                val prResult = proposeInsightAsDraftPr(topInsight, insights)
                if (!prResult.ok) {
                    memoryStore.recordFailedAttempt(
                        title = "Draft PR failed: ${topInsight.title}",
                        reason = prResult.message,
                        codeReference = topInsight.targetPath
                    )
                    memoryStore.saveCycleCheckpoint(
                        cycleId = cycleId,
                        stage = "COMPLETED",
                        status = "COMPLETED",
                        discoverySummary = topInsight.title,
                        proposalTitle = "Recorded locally (PR skipped: ${prResult.message})",
                        confidenceScore = topInsight.confidenceScore
                    )
                    _livingState.value = null
                    return updateState(
                        EvolutionCycleStatus.COMPLETED,
                        cycleId = null,
                        stage = "Completed (Local Learning)",
                        message = "Saved ${insights.size} insight(s). Draft PR skipped: ${prResult.message}",
                        discoveries = insights
                    )
                }
                prUrl = prResult.prUrl
                prBranch = prResult.branch
            }

            memoryStore.saveCycleCheckpoint(
                cycleId = cycleId,
                stage = "COMPLETED",
                status = "COMPLETED",
                discoverySummary = topInsight?.title ?: "System nominal",
                proposalTitle = topInsight?.suggestedImprovement.orEmpty(),
                prBranch = prBranch,
                prUrl = prUrl,
                confidenceScore = topInsight?.confidenceScore ?: 85
            )
            _livingState.value = null
            return updateState(
                EvolutionCycleStatus.COMPLETED,
                cycleId = null,
                stage = "Completed",
                message = if (prUrl.isNotBlank()) {
                    "Evolution cycle complete — Draft PR opened on $prBranch"
                } else {
                    "Evolution analysis complete — ${insights.size} insight(s) saved permanently."
                },
                discoveries = insights,
                lastPrUrl = prUrl
            )
        } catch (ce: CancellationException) {
            _livingState.value = null
            throw ce
        } catch (e: Exception) {
            _livingState.value = LivingAgentState.ERROR
            val msg = e.message ?: "Evolution cycle failed"
            memoryStore.recordFailedAttempt("Evolution cycle exception", msg)
            memoryStore.saveCycleCheckpoint(
                cycleId = cycleId,
                stage = "FAILED",
                status = "FAILED",
                discoverySummary = msg
            )
            delay(400)
            _livingState.value = null
            return updateState(
                EvolutionCycleStatus.FAILED,
                cycleId = null,
                stage = "Failed",
                message = msg
            )
        }
    }

    suspend fun proposeInsightAsDraftPr(
        insight: DiscoveryInsight,
        allInsights: List<DiscoveryInsight> = listOf(insight)
    ): EvolutionProposalResult {
        _livingState.value = LivingAgentState.CODING
        return try {
            val reportContent = buildString {
                appendLine("# ULTRA Evolution Proposal: ${insight.title}")
                appendLine()
                appendLine("- **Category**: `${insight.category}`")
                appendLine("- **Target File**: `${insight.targetPath}`")
                appendLine("- **Impact Score**: `${insight.impactScore}/10`")
                appendLine("- **Confidence**: `${insight.confidenceScore}%`")
                appendLine()
                appendLine("## Evidence")
                appendLine(insight.evidence)
                appendLine()
                appendLine("## Recommended Engineering Change")
                appendLine(insight.suggestedImprovement)
                if (allInsights.size > 1) {
                    appendLine()
                    appendLine("## Related Telemetry Findings")
                    allInsights.drop(1).take(4).forEach { rel ->
                        appendLine("- **${rel.title}** (${rel.category}): ${rel.evidence}")
                    }
                }
            }
            val change = ProposedPatchChange(
                path = "docs/evolution/proposals/${insight.id.replace('_', '-')}.md",
                content = reportContent,
                rationale = "docs(ultra-evo): propose ${insight.title.take(70)}"
            )
            gitHubClient.proposeDraftPullRequest(
                title = insight.title,
                description = "${insight.evidence}\n\nRecommended: ${insight.suggestedImprovement}",
                branchSlug = insight.id.removePrefix("disc_"),
                changes = listOf(change)
            )
        } finally {
            _livingState.value = null
        }
    }

    private suspend fun handlePauseCheckpoint(cycleId: String, reason: String): EvolutionCycleState {
        memoryStore.updateCycleStatus(cycleId, "PAUSED", "PAUSED")
        _livingState.value = null
        return updateState(
            EvolutionCycleStatus.PAUSED,
            cycleId = cycleId,
            isPaused = true,
            stage = "Paused",
            message = reason
        )
    }

    private fun updateState(
        status: EvolutionCycleStatus,
        cycleId: String? = _cycleState.value.activeCycleId,
        isPaused: Boolean = false,
        stage: String,
        message: String,
        discoveries: List<DiscoveryInsight> = _cycleState.value.discoveries,
        lastPrUrl: String = _cycleState.value.lastPrUrl
    ): EvolutionCycleState {
        val next = EvolutionCycleState(
            status = status,
            activeCycleId = cycleId,
            currentStage = stage,
            lastMessage = message,
            isPaused = isPaused,
            discoveries = discoveries,
            lastPrUrl = lastPrUrl,
            lastUpdatedMillis = System.currentTimeMillis()
        )
        _cycleState.value = next
        return next
    }

    private fun isOnUnmeteredOrWifi(): Boolean = runCatching {
        val cm = appContext.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
            ?: return@runCatching true
        val net = cm.activeNetwork ?: return@runCatching false
        val caps = cm.getNetworkCapabilities(net) ?: return@runCatching false
        caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) ||
            caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET) ||
            caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED)
    }.getOrDefault(true)
}
