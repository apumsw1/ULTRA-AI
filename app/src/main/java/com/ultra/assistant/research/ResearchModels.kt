package com.ultra.assistant.research

enum class ResearchMode(val label: String, val description: String) {
    QUICK("Quick Research", "Rapid synthesis from top verified summaries"),
    DEEP("Deep Research", "Comprehensive multi-source analysis with citations & gaps"),
    TECHNICAL("Technical Research", "Architecture, protocols, benchmarks & implementation trade-offs"),
    COMPARATIVE("Comparative", "Structured pros, cons & decision matrix"),
    REPOSITORY("Repository Analysis", "GitHub repos, stacks, activity & code ecosystem"),
    CONTINUOUS("Continuous Topic", "Incremental deep brief saved for ongoing follow-up")
}

data class ResearchCitation(
    val title: String,
    val url: String,
    val snippet: String,
    val sourceType: String // wikipedia, duckduckgo, github, ai_synthesis
)

data class ResearchReport(
    val id: String,
    val query: String,
    val mode: ResearchMode,
    val executiveSummary: String,
    val detailedFindings: String,
    val citations: List<ResearchCitation>,
    val contradictions: String,
    val limitations: String,
    val recommendations: String,
    val providerLabel: String,
    val createdAtMillis: Long = System.currentTimeMillis(),
    val confidenceScore: Int = 0,
    val confidenceLevel: String = "",
    val multiSourceCorroborated: Boolean = false
)

sealed interface ResearchUiState {
    data object Idle : ResearchUiState
    data class Running(val query: String, val mode: ResearchMode, val stage: String) : ResearchUiState
    data class Completed(val report: ResearchReport) : ResearchUiState
    data class Failed(val message: String) : ResearchUiState
}
