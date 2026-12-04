package com.ultra.assistant.evolution

enum class LivingAgentState(val label: String) {
    IDLE("Ready"),
    LISTENING("Listening"),
    THINKING("Thinking"),
    RESEARCHING("Researching"),
    CODING("Developing"),
    EXECUTING("Executing"),
    SPEAKING("Speaking"),
    ERROR("Attention")
}

enum class EvolutionCycleStatus(val label: String) {
    IDLE("Standby"),
    ANALYZING("Self-Analysis"),
    LEARNING("Learning Memory"),
    PLANNING("Engineering Plan"),
    PROPOSING_PR("Draft PR Proposal"),
    PAUSED("Paused"),
    COMPLETED("Completed"),
    FAILED("Blocked")
}

data class DiscoveryInsight(
    val id: String,
    val category: String, // BUG_PATTERN, OPTIMIZATION, ARCHITECTURE, FAILED_ATTEMPT, USER_INSIGHT
    val title: String,
    val evidence: String,
    val suggestedImprovement: String,
    val targetPath: String,
    val impactScore: Int, // 1..10
    val confidenceScore: Int // 0..100
)

data class ProposedPatchChange(
    val path: String,
    val content: String,
    val rationale: String = ""
)

data class GitHubRepoStatus(
    val checked: Boolean = false,
    val configured: Boolean = false,
    val repo: String = "apumsw1/ULTRA-AI",
    val defaultBranch: String = "main",
    val tokenSource: String = "none",
    val hasRuntimeToken: Boolean = false,
    val message: String = "Not checked yet"
)

data class EvolutionProposalResult(
    val ok: Boolean,
    val prNumber: Int = 0,
    val prUrl: String = "",
    val branch: String = "",
    val draft: Boolean = true,
    val autoMerged: Boolean = false,
    val message: String = ""
)

data class EvolutionCycleState(
    val status: EvolutionCycleStatus = EvolutionCycleStatus.IDLE,
    val activeCycleId: String? = null,
    val currentStage: String = "Standby",
    val lastMessage: String = "Autonomous evolution engine ready.",
    val isPaused: Boolean = false,
    val discoveries: List<DiscoveryInsight> = emptyList(),
    val lastPrUrl: String = "",
    val lastUpdatedMillis: Long = System.currentTimeMillis()
)
