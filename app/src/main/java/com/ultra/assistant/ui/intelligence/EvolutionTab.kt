package com.ultra.assistant.ui.intelligence

import androidx.compose.foundation.BorderStroke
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
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.OpenInNew
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.Code
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import com.ultra.assistant.data.UltraSettings
import com.ultra.assistant.evolution.DiscoveryInsight
import com.ultra.assistant.evolution.EvolutionCycleState
import com.ultra.assistant.evolution.EvolutionCycleStatus
import com.ultra.assistant.evolution.GitHubRepoStatus
import com.ultra.assistant.memory.DevelopmentMemoryEntity
import com.ultra.assistant.memory.EvolutionHistoryEntity
import com.ultra.assistant.ui.components.HudCard
import com.ultra.assistant.ui.components.StatusPill
import com.ultra.assistant.ui.theme.AmberWarning
import com.ultra.assistant.ui.theme.ArcCyan
import com.ultra.assistant.ui.theme.CrimsonAlert
import com.ultra.assistant.ui.theme.EmeraldVerified
import com.ultra.assistant.ui.theme.NeuralViolet

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun EvolutionTab(
    settings: UltraSettings,
    cycleState: EvolutionCycleState,
    repoStatus: GitHubRepoStatus,
    developmentMemories: List<DevelopmentMemoryEntity>,
    evolutionHistory: List<EvolutionHistoryEntity>,
    onRunCycle: (Boolean) -> Unit,
    onPauseCycle: () -> Unit,
    onResumeCycle: () -> Unit,
    onCancelCycle: () -> Unit,
    onRefreshGitHubStatus: () -> Unit,
    onProposeDraftPr: (DiscoveryInsight) -> Unit,
    onSaveGitHubToken: (String) -> Unit,
    onClearGitHubToken: () -> Unit,
    onUpdateEvolutionConfig: (Boolean, Boolean, Int) -> Unit,
    onOpenUrl: (String) -> Unit
) {
    var runtimePatInput by remember { mutableStateOf("") }
    val isRunningCycle = cycleState.status in setOf(
        EvolutionCycleStatus.ANALYZING,
        EvolutionCycleStatus.LEARNING,
        EvolutionCycleStatus.PLANNING,
        EvolutionCycleStatus.PROPOSING_PR
    )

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
                        Icon(Icons.Default.AutoAwesome, contentDescription = "Evolution Brain", tint = ArcCyan)
                        Text("Autonomous Evolution Brain", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                    }
                    StatusPill(
                        label = cycleState.status.label.uppercase(),
                        color = when (cycleState.status) {
                            EvolutionCycleStatus.COMPLETED -> EmeraldVerified
                            EvolutionCycleStatus.FAILED -> CrimsonAlert
                            EvolutionCycleStatus.PAUSED -> AmberWarning
                            EvolutionCycleStatus.IDLE -> MaterialTheme.colorScheme.onSurfaceVariant
                            else -> ArcCyan
                        }
                    )
                }

                Text(
                    "Stage: ${cycleState.currentStage} • ${cycleState.lastMessage}",
                    style = MaterialTheme.typography.bodyMedium
                )
                if (isRunningCycle) {
                    LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Button(
                        onClick = { onRunCycle(false) },
                        enabled = !isRunningCycle,
                        modifier = Modifier
                            .weight(1f)
                            .height(48.dp)
                            .testTag("evolution_analyze_button")
                    ) {
                        Icon(Icons.Default.PlayArrow, contentDescription = null)
                        Text(" Analyze Now")
                    }
                    if (cycleState.isPaused) {
                        OutlinedButton(
                            onClick = onResumeCycle,
                            modifier = Modifier
                                .weight(1f)
                                .height(48.dp)
                                .testTag("evolution_resume_button")
                        ) {
                            Icon(Icons.Default.PlayArrow, contentDescription = null)
                            Text(" Resume")
                        }
                    } else if (isRunningCycle) {
                        OutlinedButton(
                            onClick = onPauseCycle,
                            modifier = Modifier
                                .height(48.dp)
                                .testTag("evolution_pause_button")
                        ) {
                            Icon(Icons.Default.Pause, contentDescription = "Pause cycle")
                            Text(" Pause")
                        }
                        OutlinedButton(
                            onClick = onCancelCycle,
                            modifier = Modifier
                                .height(48.dp)
                                .testTag("evolution_stop_button")
                        ) {
                            Icon(Icons.Default.Stop, contentDescription = "Stop cycle")
                        }
                    }
                }

                if (cycleState.lastPrUrl.isNotBlank()) {
                    OutlinedButton(
                        onClick = { onOpenUrl(cycleState.lastPrUrl) },
                        modifier = Modifier.fillMaxWidth().height(48.dp)
                    ) {
                        Icon(Icons.AutoMirrored.Filled.OpenInNew, contentDescription = "Open Draft PR")
                        Text(" Open Latest Draft PR")
                    }
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text("Background Self-Analysis", style = MaterialTheme.typography.bodyMedium)
                    Switch(
                        checked = settings.evolutionEnabled,
                        onCheckedChange = {
                            onUpdateEvolutionConfig(it, settings.evolutionWifiOnly, settings.evolutionMinBatteryPct)
                        },
                        modifier = Modifier.testTag("evolution_enabled_switch")
                    )
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text("Wi-Fi Only for Draft PRs (${settings.evolutionMinBatteryPct}% min battery)", style = MaterialTheme.typography.bodySmall)
                    Switch(
                        checked = settings.evolutionWifiOnly,
                        onCheckedChange = {
                            onUpdateEvolutionConfig(settings.evolutionEnabled, it, settings.evolutionMinBatteryPct)
                        },
                        modifier = Modifier.testTag("evolution_wifi_only_switch")
                    )
                }
            }
        }

        item {
            HudCard(borderColor = if (repoStatus.configured) EmeraldVerified else ArcCyan) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Icon(Icons.Default.Code, contentDescription = "GitHub Bridge", tint = ArcCyan)
                        Text("GitHub Draft-PR Bridge", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                    }
                    StatusPill(
                        label = if (repoStatus.configured) "READY" else "READ-ONLY",
                        color = if (repoStatus.configured) EmeraldVerified else AmberWarning
                    )
                }
                Text(
                    "Repo: ${repoStatus.repo} (${repoStatus.defaultBranch}) • Isolated ultra-evo/* Draft PRs only",
                    style = MaterialTheme.typography.bodySmall,
                    color = ArcCyan
                )
                Text(repoStatus.message, style = MaterialTheme.typography.bodySmall)
                OutlinedButton(
                    onClick = onRefreshGitHubStatus,
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(48.dp)
                        .testTag("evolution_github_status_button")
                ) {
                    Icon(Icons.Default.Refresh, contentDescription = null)
                    Text(" Verify Worker GitHub Proxy")
                }

                OutlinedTextField(
                    value = runtimePatInput,
                    onValueChange = { runtimePatInput = it },
                    label = { Text("Optional Runtime GitHub PAT (AES-GCM local)") },
                    visualTransformation = PasswordVisualTransformation(),
                    singleLine = true,
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("evolution_github_pat_input")
                )
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(
                        onClick = {
                            onSaveGitHubToken(runtimePatInput)
                            runtimePatInput = ""
                        },
                        enabled = runtimePatInput.isNotBlank(),
                        modifier = Modifier.weight(1f).height(48.dp)
                    ) {
                        Text("Save Runtime PAT")
                    }
                    if (repoStatus.hasRuntimeToken) {
                        OutlinedButton(
                            onClick = onClearGitHubToken,
                            modifier = Modifier.height(48.dp)
                        ) {
                            Text("Clear PAT")
                        }
                    }
                }
            }
        }

        if (cycleState.discoveries.isNotEmpty()) {
            item {
                Text(
                    "Recent Discoveries (${cycleState.discoveries.size})",
                    style = MaterialTheme.typography.titleMedium,
                    color = ArcCyan
                )
            }
            items(cycleState.discoveries, key = { it.id }) { insight ->
                HudCard {
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        StatusPill(label = insight.category, color = ArcCyan)
                        StatusPill(label = "IMPACT ${insight.impactScore}/10", color = NeuralViolet)
                        StatusPill(label = "${insight.confidenceScore}% CONF", color = EmeraldVerified)
                    }
                    Text(insight.title, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
                    Text(insight.evidence, style = MaterialTheme.typography.bodySmall)
                    Text("Plan: ${insight.suggestedImprovement}", style = MaterialTheme.typography.bodySmall, color = EmeraldVerified)
                    Text("Target: ${insight.targetPath}", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    OutlinedButton(
                        onClick = { onProposeDraftPr(insight) },
                        modifier = Modifier.fillMaxWidth().height(48.dp)
                    ) {
                        Text("Propose Draft PR on ultra-evo/*")
                    }
                }
            }
        }

        item {
            Text(
                "Permanent Development Memory (${developmentMemories.size})",
                style = MaterialTheme.typography.titleMedium,
                color = EmeraldVerified
            )
        }
        if (developmentMemories.isEmpty()) {
            item {
                HudCard {
                    Text(
                        "No engineering insights persisted yet. Tap 'Analyze Now' to inspect gateway health, tool reliability, and device telemetry.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
        } else {
            items(developmentMemories.take(12), key = { it.id }) { mem ->
                Surface(
                    shape = MaterialTheme.shapes.medium,
                    color = MaterialTheme.colorScheme.surface.copy(alpha = 0.85f),
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline.copy(alpha = 0.5f)),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            StatusPill(
                                label = mem.category,
                                color = if (mem.category == "FAILED_ATTEMPT") AmberWarning else ArcCyan
                            )
                            Text("Impact ${mem.impactScore}/10", style = MaterialTheme.typography.labelSmall, color = EmeraldVerified)
                        }
                        Text(mem.title, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
                        Text(mem.summary, style = MaterialTheme.typography.bodySmall)
                        if (mem.codeReference.isNotBlank()) {
                            Text(mem.codeReference, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    }
                }
            }
        }

        if (evolutionHistory.isNotEmpty()) {
            item {
                Text(
                    "Evolution History (${evolutionHistory.size})",
                    style = MaterialTheme.typography.titleMedium,
                    color = NeuralViolet
                )
            }
            items(evolutionHistory.take(10), key = { it.id }) { hist ->
                HudCard {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(hist.stage, style = MaterialTheme.typography.labelLarge, color = ArcCyan)
                        StatusPill(
                            label = hist.status,
                            color = when (hist.status) {
                                "COMPLETED" -> EmeraldVerified
                                "FAILED" -> CrimsonAlert
                                "PAUSED" -> AmberWarning
                                else -> ArcCyan
                            }
                        )
                    }
                    Text(hist.discoverySummary, style = MaterialTheme.typography.bodySmall)
                    if (hist.prUrl.isNotBlank()) {
                        OutlinedButton(
                            onClick = { onOpenUrl(hist.prUrl) },
                            modifier = Modifier.fillMaxWidth().height(44.dp)
                        ) {
                            Text("View Draft PR (${hist.prBranch})")
                        }
                    }
                }
            }
        }
    }
}
