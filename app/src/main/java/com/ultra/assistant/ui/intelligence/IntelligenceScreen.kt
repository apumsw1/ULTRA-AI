package com.ultra.assistant.ui.intelligence

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.OpenInNew
import androidx.compose.material.icons.filled.Bookmark
import androidx.compose.material.icons.filled.BookmarkBorder
import androidx.compose.material.icons.filled.DeleteOutline
import androidx.compose.material.icons.filled.Psychology
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Security
import androidx.compose.material.icons.filled.Shield
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.ultra.assistant.awareness.AwarenessSnapshot
import com.ultra.assistant.brain.AgentHealthStats
import com.ultra.assistant.brain.AgentRole
import com.ultra.assistant.brain.BrainTelemetryState
import com.ultra.assistant.data.UltraSettings
import com.ultra.assistant.evolution.DiscoveryInsight
import com.ultra.assistant.evolution.EvolutionCycleState
import com.ultra.assistant.evolution.GitHubRepoStatus
import com.ultra.assistant.memory.CloudMemorySyncStatus
import com.ultra.assistant.memory.DevelopmentMemoryEntity
import com.ultra.assistant.memory.EvolutionHistoryEntity
import com.ultra.assistant.memory.MemoryRecordEntity
import com.ultra.assistant.research.ResearchMode
import com.ultra.assistant.research.ResearchReport
import com.ultra.assistant.research.ResearchUiState
import com.ultra.assistant.security.SecurityAuditState
import com.ultra.assistant.ui.UiCopy
import com.ultra.assistant.ui.components.HudCard
import com.ultra.assistant.ui.components.StatusPill
import com.ultra.assistant.ui.theme.AmberWarning
import com.ultra.assistant.ui.theme.ArcCyan
import com.ultra.assistant.ui.theme.CrimsonAlert
import com.ultra.assistant.ui.theme.EmeraldVerified
import com.ultra.assistant.ui.theme.NeuralViolet

@Composable
fun IntelligenceScreen(
    copy: UiCopy,
    settings: UltraSettings,
    brainTelemetry: BrainTelemetryState,
    feedbackStats: AgentHealthStats,
    researchState: ResearchUiState,
    savedResearchReports: List<ResearchReport>,
    memories: List<MemoryRecordEntity>,
    memorySearchQuery: String,
    awareness: AwarenessSnapshot,
    securityAudit: SecurityAuditState,
    isGoogleSignedIn: Boolean = false,
    cloudMemoryStatus: CloudMemorySyncStatus = CloudMemorySyncStatus.DISABLED,
    onSyncCloudMemoryNow: () -> Unit = {},
    onRunResearch: (String, ResearchMode) -> Unit,
    onDeleteResearchReport: (String) -> Unit,
    onOpenUrl: (String) -> Unit,
    onMemorySearchChange: (String) -> Unit,
    onSaveMemory: (String, String, String, Boolean) -> Unit,
    onTogglePinMemory: (String) -> Unit,
    onDeleteMemory: (String) -> Unit,
    onExportMemories: () -> Unit = {},
    onClearAllMemories: () -> Unit,
    onRunRetentionPurge: () -> Unit,
    onOpenFreeBrainSettings: () -> Unit = {},
    evolutionCycleState: EvolutionCycleState = EvolutionCycleState(),
    gitHubRepoStatus: GitHubRepoStatus = GitHubRepoStatus(),
    developmentMemories: List<DevelopmentMemoryEntity> = emptyList(),
    evolutionHistory: List<EvolutionHistoryEntity> = emptyList(),
    onRunEvolutionCycle: (Boolean) -> Unit = {},
    onPauseEvolutionCycle: () -> Unit = {},
    onResumeEvolutionCycle: () -> Unit = {},
    onCancelEvolutionCycle: () -> Unit = {},
    onRefreshGitHubStatus: () -> Unit = {},
    onProposeDraftPr: (DiscoveryInsight) -> Unit = {},
    onSaveGitHubToken: (String) -> Unit = {},
    onClearGitHubToken: () -> Unit = {},
    onUpdateEvolutionConfig: (Boolean, Boolean, Int) -> Unit = { _, _, _ -> }
) {
    var selectedSubTab by rememberSaveable { mutableIntStateOf(0) }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .widthIn(max = 680.dp)
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState())
                .padding(horizontal = 12.dp, vertical = 8.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            listOf(
                copy.brainTabAgents,
                copy.brainTabResearch,
                copy.brainTabMemory,
                copy.brainTabAwareness,
                copy.brainTabEvolution
            ).forEachIndexed { idx, label ->
                FilterChip(
                    selected = selectedSubTab == idx,
                    onClick = { selectedSubTab = idx },
                    label = { Text(label) },
                    modifier = Modifier.testTag("brain_subtab_$idx")
                )
            }
        }

        when (selectedSubTab) {
            0 -> BrainAgentsTab(copy, settings, brainTelemetry, feedbackStats, onOpenFreeBrainSettings)
            1 -> DeepResearchTab(
                researchState = researchState,
                savedReports = savedResearchReports,
                onRunResearch = onRunResearch,
                onDeleteReport = onDeleteResearchReport,
                onOpenUrl = onOpenUrl
            )
            2 -> MemoryCenterTab(
                settings = settings,
                memories = memories,
                searchQuery = memorySearchQuery,
                isGoogleSignedIn = isGoogleSignedIn,
                cloudMemoryStatus = cloudMemoryStatus,
                onSyncCloudMemoryNow = onSyncCloudMemoryNow,
                onSearchChange = onMemorySearchChange,
                onSaveMemory = onSaveMemory,
                onTogglePin = onTogglePinMemory,
                onDeleteMemory = onDeleteMemory,
                onExport = onExportMemories,
                onClearAll = onClearAllMemories
            )
            3 -> AwarenessAndSecurityTab(
                awareness = awareness,
                securityAudit = securityAudit,
                cloudMemoryStatus = cloudMemoryStatus,
                onRunRetentionPurge = onRunRetentionPurge
            )
            4 -> EvolutionTab(
                settings = settings,
                cycleState = evolutionCycleState,
                repoStatus = gitHubRepoStatus,
                developmentMemories = developmentMemories,
                evolutionHistory = evolutionHistory,
                onRunCycle = onRunEvolutionCycle,
                onPauseCycle = onPauseEvolutionCycle,
                onResumeCycle = onResumeEvolutionCycle,
                onCancelCycle = onCancelEvolutionCycle,
                onRefreshGitHubStatus = onRefreshGitHubStatus,
                onProposeDraftPr = onProposeDraftPr,
                onSaveGitHubToken = onSaveGitHubToken,
                onClearGitHubToken = onClearGitHubToken,
                onUpdateEvolutionConfig = onUpdateEvolutionConfig,
                onOpenUrl = onOpenUrl
            )
        }
    }
}

@Composable
private fun BrainAgentsTab(
    copy: UiCopy,
    settings: UltraSettings,
    telemetry: BrainTelemetryState,
    stats: AgentHealthStats,
    onOpenFreeBrainSettings: () -> Unit = {}
) {
    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        item {
            HudCard(borderColor = NeuralViolet) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Icon(Icons.Default.Psychology, contentDescription = copy.brainHubTitle, tint = ArcCyan)
                        Text(copy.brainHubTitle, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                    }
                    StatusPill(
                        label = telemetry.brainHealth.uppercase(),
                        color = if (telemetry.brainHealth.equals("Optimal", true)) EmeraldVerified else AmberWarning
                    )
                }
                Text(
                    "Active Agent: ${telemetry.activeAgent.displayName}",
                    style = MaterialTheme.typography.bodyLarge,
                    color = ArcCyan,
                    fontWeight = FontWeight.SemiBold
                )
                Text(
                    "Brain Engine: ${telemetry.activeBrainEngine}",
                    style = MaterialTheme.typography.bodySmall,
                    color = EmeraldVerified
                )
                Text(
                    "Identity: ${settings.assistantName} (${settings.personalityMode.label}) • Lang: ${telemetry.lastDetectedLanguage.uppercase()} • Tone: ${telemetry.lastEmotionalTone}",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Text(
                    "Task: ${telemetry.currentTask}",
                    style = MaterialTheme.typography.bodyMedium
                )
                OutlinedButton(
                    onClick = onOpenFreeBrainSettings,
                    modifier = Modifier.fillMaxWidth().height(48.dp).testTag("intelligence_open_free_brain_button")
                ) {
                    Text("Configure Hybrid Free Brain & Local Models")
                }
            }
        }

        if (telemetry.thinkingSteps.isNotEmpty()) {
            item {
                HudCard {
                    Text("Live Reasoning Pipeline", style = MaterialTheme.typography.titleMedium)
                    telemetry.thinkingSteps.forEach { step ->
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Column(modifier = Modifier.weight(1f).padding(end = 8.dp)) {
                                Text(step.stage, style = MaterialTheme.typography.labelMedium, color = ArcCyan)
                                Text(step.summary, style = MaterialTheme.typography.bodySmall)
                            }
                            StatusPill(
                                label = step.status,
                                color = if (step.status == "DONE") EmeraldVerified else AmberWarning
                            )
                        }
                    }
                }
            }
        }

        item {
            HudCard {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text("Learning & Reliability Telemetry", style = MaterialTheme.typography.titleMedium)
                    StatusPill(label = "${stats.successRatePercent}% SUCCESS", color = EmeraldVerified)
                }
                Text(
                    "Signals tracked: ${stats.totalSignals} • Helpful: ${stats.positiveFeedbackCount} • Needs tuning: ${stats.negativeFeedbackCount}",
                    style = MaterialTheme.typography.bodyMedium
                )
                if (stats.topReliableTools.isNotEmpty()) {
                    Text(
                        "Top reliable tools: ${stats.topReliableTools.joinToString(", ")}",
                        style = MaterialTheme.typography.bodySmall,
                        color = ArcCyan
                    )
                }
            }
        }

        if (telemetry.recentHandoffs.isNotEmpty()) {
            item {
                HudCard {
                    Text("Recent Agent Handoffs", style = MaterialTheme.typography.titleMedium)
                    telemetry.recentHandoffs.take(6).forEach { ev ->
                        Text(
                            "${ev.from.displayName} → ${ev.to.displayName}: ${ev.reason}",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            }
        }

        item {
            Text(
                "Multi-Agent Architecture (${AgentRole.entries.size} Specialized Roles)",
                style = MaterialTheme.typography.titleMedium,
                modifier = Modifier.padding(top = 4.dp)
            )
        }

        items(AgentRole.entries, key = { it.name }) { role ->
            val isActive = telemetry.activeAgent == role
            HudCard(borderColor = if (isActive) ArcCyan else MaterialTheme.colorScheme.outline) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(role.displayName, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
                    StatusPill(
                        label = if (isActive) "ACTIVE" else "READY",
                        color = if (isActive) EmeraldVerified else NeuralViolet
                    )
                }
                Text(
                    role.domain,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun DeepResearchTab(
    researchState: ResearchUiState,
    savedReports: List<ResearchReport>,
    onRunResearch: (String, ResearchMode) -> Unit,
    onDeleteReport: (String) -> Unit,
    onOpenUrl: (String) -> Unit
) {
    var query by rememberSaveable { mutableStateOf("") }
    var selectedMode by rememberSaveable { mutableStateOf(ResearchMode.DEEP) }

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        item {
            HudCard {
                Text("Deep Research Engine", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                Text(
                    "Synthesizes structured briefs with real Wikipedia, DuckDuckGo, and GitHub source citations via Cloudflare Worker.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                OutlinedTextField(
                    value = query,
                    onValueChange = { query = it },
                    label = { Text("Research topic or complex question") },
                    minLines = 2,
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("research_query_input")
                )
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    ResearchMode.entries.forEach { mode ->
                        FilterChip(
                            selected = selectedMode == mode,
                            onClick = { selectedMode = mode },
                            label = { Text(mode.label) }
                        )
                    }
                }
                Button(
                    onClick = { onRunResearch(query, selectedMode) },
                    enabled = query.isNotBlank() && researchState !is ResearchUiState.Running,
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(48.dp)
                        .testTag("run_research_button")
                ) {
                    Text(if (researchState is ResearchUiState.Running) "Researching..." else "Run ${selectedMode.label}")
                }

                when (researchState) {
                    is ResearchUiState.Running -> {
                        LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                        Text(researchState.stage, style = MaterialTheme.typography.bodySmall, color = ArcCyan)
                    }
                    is ResearchUiState.Failed -> {
                        Text(researchState.message, style = MaterialTheme.typography.bodySmall, color = CrimsonAlert)
                    }
                    else -> Unit
                }
            }
        }

        if (researchState is ResearchUiState.Completed) {
            item {
                ResearchReportCard(
                    report = researchState.report,
                    isLatest = true,
                    onOpenUrl = onOpenUrl,
                    onDelete = { onDeleteReport(researchState.report.id) }
                )
            }
        }

        if (savedReports.isNotEmpty()) {
            item {
                Text("Saved Research Briefs (${savedReports.size})", style = MaterialTheme.typography.titleMedium)
            }
            items(savedReports, key = { it.id }) { report ->
                if (researchState !is ResearchUiState.Completed || researchState.report.id != report.id) {
                    ResearchReportCard(
                        report = report,
                        isLatest = false,
                        onOpenUrl = onOpenUrl,
                        onDelete = { onDeleteReport(report.id) }
                    )
                }
            }
        }
    }
}

@Composable
private fun ResearchReportCard(
    report: ResearchReport,
    isLatest: Boolean,
    onOpenUrl: (String) -> Unit,
    onDelete: () -> Unit
) {
    HudCard(borderColor = if (isLatest) EmeraldVerified else MaterialTheme.colorScheme.outline) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            StatusPill(label = report.mode.label.uppercase(), color = ArcCyan)
            Row(verticalAlignment = Alignment.CenterVertically) {
                StatusPill(label = "${report.citations.size} SOURCES", color = EmeraldVerified)
                IconButton(onClick = onDelete) {
                    Icon(Icons.Default.DeleteOutline, contentDescription = "Delete research report")
                }
            }
        }
        Text(report.query, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
        Text("Executive Summary", style = MaterialTheme.typography.labelMedium, color = ArcCyan)
        Text(report.executiveSummary, style = MaterialTheme.typography.bodyMedium)

        if (report.detailedFindings.isNotBlank()) {
            Text("Detailed Findings", style = MaterialTheme.typography.labelMedium, color = ArcCyan)
            Text(report.detailedFindings, style = MaterialTheme.typography.bodySmall)
        }
        if (report.contradictions.isNotBlank()) {
            Text("Contradictions & Caveats", style = MaterialTheme.typography.labelMedium, color = AmberWarning)
            Text(report.contradictions, style = MaterialTheme.typography.bodySmall)
        }
        if (report.limitations.isNotBlank()) {
            Text("Limitations", style = MaterialTheme.typography.labelMedium, color = AmberWarning)
            Text(report.limitations, style = MaterialTheme.typography.bodySmall)
        }
        if (report.recommendations.isNotBlank()) {
            Text("Recommendations", style = MaterialTheme.typography.labelMedium, color = EmeraldVerified)
            Text(report.recommendations, style = MaterialTheme.typography.bodySmall)
        }
        if (report.citations.isNotEmpty()) {
            Text("Verified Citations", style = MaterialTheme.typography.labelMedium, color = ArcCyan)
            report.citations.forEach { citation ->
                Surface(
                    onClick = { onOpenUrl(citation.url) },
                    shape = MaterialTheme.shapes.small,
                    color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.6f),
                    border = BorderStroke(1.dp, ArcCyan.copy(alpha = 0.35f)),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Row(
                        modifier = Modifier.padding(10.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f).padding(end = 8.dp)) {
                            Text(citation.title, style = MaterialTheme.typography.labelLarge, color = ArcCyan)
                            if (citation.snippet.isNotBlank()) {
                                Text(citation.snippet, style = MaterialTheme.typography.bodySmall, maxLines = 2)
                            }
                        }
                        Icon(Icons.AutoMirrored.Filled.OpenInNew, contentDescription = "Open source URL", tint = ArcCyan)
                    }
                }
            }
        }
        Text(report.providerLabel, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun MemoryCenterTab(
    settings: UltraSettings,
    memories: List<MemoryRecordEntity>,
    searchQuery: String,
    isGoogleSignedIn: Boolean,
    cloudMemoryStatus: CloudMemorySyncStatus,
    onSyncCloudMemoryNow: () -> Unit,
    onSearchChange: (String) -> Unit,
    onSaveMemory: (String, String, String, Boolean) -> Unit,
    onTogglePin: (String) -> Unit,
    onDeleteMemory: (String) -> Unit,
    onExport: () -> Unit,
    onClearAll: () -> Unit
) {
    var category by rememberSaveable { mutableStateOf("PREFERENCE") }
    var title by rememberSaveable { mutableStateOf("") }
    var content by rememberSaveable { mutableStateOf("") }
    var pinNew by rememberSaveable { mutableStateOf(false) }

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        item {
            HudCard {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text("Hybrid Memory Vault", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        StatusPill(
                            label = if (settings.longTermMemoryEnabled) {
                                if (settings.encryptLongTermMemory) "AES-GCM LOCAL" else "LOCAL ROOM"
                            } else "RAM ONLY",
                            color = if (settings.longTermMemoryEnabled) EmeraldVerified else AmberWarning
                        )
                        if (settings.cloudSyncEnabled) {
                            StatusPill(
                                label = cloudMemoryStatus.label,
                                color = when (cloudMemoryStatus) {
                                    CloudMemorySyncStatus.ACTIVE -> EmeraldVerified
                                    CloudMemorySyncStatus.ERROR -> CrimsonAlert
                                    CloudMemorySyncStatus.SYNCING, CloudMemorySyncStatus.PENDING_VERIFY -> ArcCyan
                                    else -> AmberWarning
                                }
                            )
                        }
                    }
                }
                OutlinedTextField(
                    value = searchQuery,
                    onValueChange = onSearchChange,
                    leadingIcon = { Icon(Icons.Default.Search, contentDescription = "Search memory") },
                    label = { Text("Search semantic & FTS4 memories") },
                    singleLine = true,
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("memory_search_input")
                )

                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    listOf("PREFERENCE", "PROJECT", "INSTRUCTION", "CONTACT_HINT", "KNOWLEDGE").forEach { cat ->
                        FilterChip(
                            selected = category == cat,
                            onClick = { category = cat },
                            label = { Text(cat) }
                        )
                    }
                }

                OutlinedTextField(
                    value = title,
                    onValueChange = { title = it },
                    label = { Text("Memory Title") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth().testTag("memory_title_input")
                )
                OutlinedTextField(
                    value = content,
                    onValueChange = { content = it },
                    label = { Text("Fact, preference, or ongoing instruction") },
                    minLines = 2,
                    modifier = Modifier.fillMaxWidth().testTag("memory_content_input")
                )

                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(
                        onClick = { pinNew = !pinNew },
                        modifier = Modifier.height(48.dp)
                    ) {
                        Icon(
                            if (pinNew) Icons.Default.Bookmark else Icons.Default.BookmarkBorder,
                            contentDescription = "Pin new memory"
                        )
                        Text(if (pinNew) " Pinned" else " Pin")
                    }
                    Button(
                        onClick = {
                            onSaveMemory(category, title, content, pinNew)
                            title = ""
                            content = ""
                            pinNew = false
                        },
                        enabled = title.isNotBlank() && content.isNotBlank(),
                        modifier = Modifier.weight(1f).height(48.dp).testTag("memory_save_button")
                    ) {
                        Text("Save Memory")
                    }
                }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(
                        onClick = onExport,
                        modifier = Modifier
                            .weight(1f)
                            .height(48.dp)
                            .testTag("memory_export_json_button")
                    ) {
                        Text("Export JSON")
                    }
                    if (settings.cloudSyncEnabled) {
                        OutlinedButton(
                            onClick = onSyncCloudMemoryNow,
                            enabled = isGoogleSignedIn && cloudMemoryStatus != CloudMemorySyncStatus.SYNCING,
                            modifier = Modifier
                                .weight(1f)
                                .height(48.dp)
                                .testTag("memory_sync_cloud_button")
                        ) {
                            Text(if (cloudMemoryStatus == CloudMemorySyncStatus.SYNCING) "Syncing..." else "Sync D1")
                        }
                    }
                    OutlinedButton(
                        onClick = onClearAll,
                        colors = ButtonDefaults.outlinedButtonColors(contentColor = CrimsonAlert),
                        modifier = Modifier
                            .weight(1f)
                            .height(48.dp)
                    ) {
                        Text("Wipe (${memories.size})")
                    }
                }
            }
        }

        if (memories.isEmpty()) {
            item {
                HudCard {
                    Text(
                        "No memories stored yet. Say 'Remember I prefer concise replies' or add an entry above.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
        } else {
            items(memories, key = { it.id }) { mem ->
                HudCard(borderColor = if (mem.pinned) ArcCyan else MaterialTheme.colorScheme.outline) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        FlowRow(
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                            verticalArrangement = Arrangement.spacedBy(4.dp),
                            modifier = Modifier.weight(1f)
                        ) {
                            StatusPill(label = mem.category, color = ArcCyan)
                            if (mem.encrypted) StatusPill(label = "ENCRYPTED", color = EmeraldVerified)
                            if (mem.syncedToCloud) StatusPill(label = "D1 SYNCED", color = EmeraldVerified)
                            if (mem.pinned) StatusPill(label = "PINNED", color = NeuralViolet)
                        }
                        Row {
                            IconButton(onClick = { onTogglePin(mem.id) }) {
                                Icon(
                                    if (mem.pinned) Icons.Default.Bookmark else Icons.Default.BookmarkBorder,
                                    contentDescription = "Toggle pin memory",
                                    tint = if (mem.pinned) ArcCyan else MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                            IconButton(onClick = { onDeleteMemory(mem.id) }) {
                                Icon(Icons.Default.DeleteOutline, contentDescription = "Delete memory", tint = CrimsonAlert)
                            }
                        }
                    }
                    Text(mem.title, style = MaterialTheme.typography.titleMedium)
                    Text(mem.content, style = MaterialTheme.typography.bodyMedium)
                }
            }
        }
    }
}

@Composable
private fun AwarenessAndSecurityTab(
    awareness: AwarenessSnapshot,
    securityAudit: SecurityAuditState,
    cloudMemoryStatus: CloudMemorySyncStatus,
    onRunRetentionPurge: () -> Unit
) {
    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        item {
            HudCard {
                Text("Context Awareness Telemetry", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                Text(
                    "Device: ${awareness.deviceModel} (Android ${awareness.androidVersion})",
                    style = MaterialTheme.typography.bodyMedium
                )
                Text(
                    "Network: ${if (awareness.isOnline) "Online" else "Offline"} • Battery: ${if (awareness.batteryPercent >= 0) "${awareness.batteryPercent}%" else "N/A"}${if (awareness.isCharging) " (Charging)" else ""}",
                    style = MaterialTheme.typography.bodyMedium,
                    color = ArcCyan
                )
                Text(
                    "RAM: ${"%.1f".format(awareness.freeRamGb)} / ${"%.1f".format(awareness.totalRamGb)} GB free • Storage: ${"%.1f".format(awareness.freeStorageGb)} GB free",
                    style = MaterialTheme.typography.bodySmall
                )
                if (awareness.activePackage.isNotBlank()) {
                    Text("Active App: ${awareness.activePackage}", style = MaterialTheme.typography.bodySmall)
                }
                Text("Adaptive Hint: ${awareness.adaptiveRecommendation}", style = MaterialTheme.typography.bodySmall, color = EmeraldVerified)
            }
        }

        item {
            HudCard(borderColor = if (securityAudit.httpsEnforced && securityAudit.privacyGuardActive) EmeraldVerified else AmberWarning) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Icon(Icons.Default.Shield, contentDescription = "Security Audit", tint = EmeraldVerified)
                    Text("Security & Zero-Trust Audit", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                }
                SecurityCheckRow("Strict HTTPS Worker Transport", securityAudit.workerEndpointSafe)
                SecurityCheckRow("Bearer Auth Token Configured", securityAudit.bearerTokenConfigured)
                SecurityCheckRow("Local AES-256-GCM Memory Encryption", securityAudit.localMemoryEncrypted)
                SecurityCheckRow(
                    label = if (securityAudit.cloudSyncDisabled) {
                        "Cloud Memory Sync Off (Local Only)"
                    } else {
                        "Cloud Memory Encrypted (AES-256-GCM)"
                    },
                    ok = securityAudit.cloudSyncDisabled || securityAudit.cloudMemoryEncrypted
                )
                SecurityCheckRow(
                    label = "Cloud Sync State: ${cloudMemoryStatus.label}",
                    ok = cloudMemoryStatus == CloudMemorySyncStatus.DISABLED || cloudMemoryStatus == CloudMemorySyncStatus.ACTIVE
                )
                SecurityCheckRow("PrivacyGuard Secret/OTP Blocker", securityAudit.privacyGuardActive)
                SecurityCheckRow("High-Risk Action Confirmations", securityAudit.highRiskGateEnabled)
                Text(
                    "Blocked unsafe entries this session: ${securityAudit.blockedInputCount} • Retention TTL: ${securityAudit.retentionDays}d",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Button(
                    onClick = onRunRetentionPurge,
                    modifier = Modifier.fillMaxWidth().height(48.dp)
                ) {
                    Icon(Icons.Default.Security, contentDescription = null)
                    Text(" Enforce Retention & Audit Now")
                }
            }
        }
    }
}

@Composable
private fun SecurityCheckRow(label: String, ok: Boolean) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(label, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f))
        StatusPill(label = if (ok) "VERIFIED" else "CHECK", color = if (ok) EmeraldVerified else AmberWarning)
    }
}
