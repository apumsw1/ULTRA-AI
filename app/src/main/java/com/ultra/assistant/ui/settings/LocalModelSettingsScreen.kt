package com.ultra.assistant.ui.settings

import androidx.activity.compose.BackHandler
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
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.ArrowDownward
import androidx.compose.material.icons.filled.ArrowUpward
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.CloudDone
import androidx.compose.material.icons.filled.DeleteOutline
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.Memory
import androidx.compose.material.icons.filled.Psychology
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Visibility
import androidx.compose.material.icons.filled.VisibilityOff
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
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
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import com.ultra.assistant.R
import com.ultra.assistant.brain.BrainEngineId
import com.ultra.assistant.brain.ProviderConnectionTestResult
import com.ultra.assistant.brain.ProviderHealthRecord
import com.ultra.assistant.brain.ProviderHealthStatus
import com.ultra.assistant.data.UltraSettings
import com.ultra.assistant.localai.DeviceCapabilities
import com.ultra.assistant.localai.DownloadStatus
import com.ultra.assistant.localai.InstalledLocalModel
import com.ultra.assistant.localai.LocalModelCatalog
import com.ultra.assistant.localai.ModelDownloadState
import com.ultra.assistant.ui.components.HudCard
import com.ultra.assistant.ui.components.StatusPill
import com.ultra.assistant.ui.theme.AmberWarning
import com.ultra.assistant.ui.theme.ArcCyan
import com.ultra.assistant.ui.theme.CrimsonAlert
import com.ultra.assistant.ui.theme.EmeraldVerified
import com.ultra.assistant.ui.theme.NeuralViolet

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun LocalModelSettingsScreen(
    settings: UltraSettings,
    capabilities: DeviceCapabilities,
    providerHealth: Map<BrainEngineId, ProviderHealthRecord>,
    activeEngine: BrainEngineId?,
    routingNote: String,
    installedModels: Map<String, InstalledLocalModel>,
    downloadState: ModelDownloadState,
    loadedLocalModelId: String?,
    discoveredOllamaModels: List<String>,
    connectionTestResults: List<ProviderConnectionTestResult>,
    isTestingConnections: Boolean,
    onNavigateBack: () -> Unit,
    onToggleEngine: (BrainEngineId, Boolean) -> Unit,
    onToggleAutoFallback: (Boolean) -> Unit,
    onMovePriority: (BrainEngineId, Int) -> Unit,
    onApplyPriorityPreset: (List<String>, String) -> Unit,
    onUpdateWorkersAiModel: (String) -> Unit,
    onUpdateOllamaConfig: (String, String, String) -> Unit,
    onApplyModalDeepSeekPreset: () -> Unit,
    onDiscoverOllamaModels: (String, String) -> Unit,
    onSelectLocalModel: (String) -> Unit,
    onUpdateAutoUnloadMinutes: (Int) -> Unit,
    onDownloadLocalModel: (String) -> Unit,
    onCancelDownload: () -> Unit,
    onVerifyLocalModel: (String) -> Unit,
    onDeleteLocalModel: (String) -> Unit,
    onUnloadLocalModel: () -> Unit,
    onTestAllConnections: () -> Unit,
    onClearTemporaryErrors: () -> Unit
) {
    BackHandler(onBack = onNavigateBack)

    var ollamaEndpoint by remember(settings.ollamaEndpoint) { mutableStateOf(settings.ollamaEndpoint) }
    var ollamaModel by remember(settings.ollamaModel) { mutableStateOf(settings.ollamaModel) }
    var ollamaToken by remember(settings.ollamaAuthToken) { mutableStateOf(settings.ollamaAuthToken) }
    var showOllamaToken by remember { mutableStateOf(false) }
    var workersAiModel by remember(settings.workersAiModel) { mutableStateOf(settings.workersAiModel) }

    val orderedEngines = remember(settings.enginePriorityOrder) {
        UltraSettings.normalizePriorityOrder(settings.enginePriorityOrder)
            .mapNotNull { BrainEngineId.fromKey(it) }
    }
    val recommendedModel = remember(capabilities) { LocalModelCatalog.recommendFor(capabilities) }

    LazyColumn(
        modifier = Modifier
            .fillMaxSize()
            .widthIn(max = 680.dp),
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        // Header & Global Controls
        item {
            HudCard(borderColor = NeuralViolet) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    IconButton(
                        onClick = onNavigateBack,
                        modifier = Modifier.testTag("free_brain_back_button")
                    ) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back")
                    }
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = stringResource(R.string.free_brain_title),
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.Bold
                        )
                        Text(
                            text = routingNote.ifBlank { stringResource(R.string.free_brain_subtitle) },
                            style = MaterialTheme.typography.bodySmall,
                            color = ArcCyan
                        )
                    }
                    StatusPill(
                        label = activeEngine?.displayName ?: "READY",
                        color = if (activeEngine != null) EmeraldVerified else ArcCyan
                    )
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Button(
                        onClick = onTestAllConnections,
                        enabled = !isTestingConnections,
                        modifier = Modifier
                            .weight(1f)
                            .height(48.dp)
                            .testTag("free_brain_test_all_button")
                    ) {
                        Icon(Icons.Default.CloudDone, contentDescription = null)
                        Text(if (isTestingConnections) " Testing..." else " Test All Engines")
                    }
                    OutlinedButton(
                        onClick = onClearTemporaryErrors,
                        modifier = Modifier
                            .weight(1f)
                            .height(48.dp)
                            .testTag("free_brain_clear_errors_button")
                    ) {
                        Icon(Icons.Default.Refresh, contentDescription = null)
                        Text(" Clear Errors")
                    }
                }

                if (connectionTestResults.isNotEmpty()) {
                    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        connectionTestResults.forEach { res ->
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text(
                                    text = "${res.engineId.displayName}: ${res.message}",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = if (res.success) EmeraldVerified else AmberWarning,
                                    modifier = Modifier.weight(1f).padding(end = 8.dp)
                                )
                                StatusPill(
                                    label = if (res.success) "${res.latencyMs}ms" else res.status.label,
                                    color = if (res.success) EmeraldVerified else CrimsonAlert
                                )
                            }
                        }
                    }
                }
            }
        }

        // Priority Chain & Provider Toggles
        item {
            HudCard {
                Text("6-Tier Engine Priority & Toggles", style = MaterialTheme.typography.titleMedium)
                Text(
                    "When paid Gemini or OpenAI quotas run out, ULTRA automatically continues through free Workers AI, Ollama/Modal, Local AI, or Rule Fallback.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )

                Row(
                    modifier = Modifier.horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    FilterChip(
                        selected = settings.enginePriorityOrder == UltraSettings.LOCAL_FIRST_PRIORITY,
                        onClick = { onApplyPriorityPreset(UltraSettings.LOCAL_FIRST_PRIORITY, "Free Local-First") },
                        label = { Text("Free Local-First") },
                        modifier = Modifier.testTag("preset_local_first")
                    )
                    FilterChip(
                        selected = settings.enginePriorityOrder == UltraSettings.CLOUD_FIRST_PRIORITY,
                        onClick = { onApplyPriorityPreset(UltraSettings.CLOUD_FIRST_PRIORITY, "Free Cloud-First") },
                        label = { Text("Free Cloud-First") },
                        modifier = Modifier.testTag("preset_cloud_first")
                    )
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = "Auto-Fallback When Provider Fails",
                        style = MaterialTheme.typography.bodyMedium,
                        modifier = Modifier.weight(1f).padding(end = 8.dp)
                    )
                    Switch(
                        checked = settings.autoFallbackEnabled,
                        onCheckedChange = onToggleAutoFallback,
                        modifier = Modifier.testTag("free_brain_auto_fallback_switch")
                    )
                }

                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    orderedEngines.forEachIndexed { idx, engine ->
                        val enabled = when (engine) {
                            BrainEngineId.LOCAL_AI -> settings.localAiEnabled
                            BrainEngineId.WORKERS_AI -> settings.workersAiEnabled
                            BrainEngineId.OLLAMA -> settings.ollamaEnabled
                            BrainEngineId.GEMINI -> settings.geminiEnabled
                            BrainEngineId.OPENAI -> settings.openaiEnabled
                            BrainEngineId.RULE_FALLBACK -> settings.ruleFallbackEnabled
                        }
                        val health = providerHealth[engine]
                        val status = if (!enabled) {
                            ProviderHealthStatus.DISABLED
                        } else {
                            health?.status ?: ProviderHealthStatus.CONFIGURED
                        }
                        val statusColor = when (status) {
                            ProviderHealthStatus.AVAILABLE -> EmeraldVerified
                            ProviderHealthStatus.CONFIGURED -> ArcCyan
                            ProviderHealthStatus.QUOTA_EXHAUSTED,
                            ProviderHealthStatus.AUTHENTICATION_FAILED -> CrimsonAlert
                            ProviderHealthStatus.TEMPORARILY_UNAVAILABLE -> AmberWarning
                            ProviderHealthStatus.DISABLED -> MaterialTheme.colorScheme.outline
                        }
                        val cooldownSec = health?.cooldownRemainingSec() ?: 0L
                        val badgeLabel = if (cooldownSec > 0L) "${status.label} (${cooldownSec}s)" else status.label

                        HudCard(
                            borderColor = if (activeEngine == engine) EmeraldVerified else MaterialTheme.colorScheme.outline.copy(alpha = 0.4f)
                        ) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Column(modifier = Modifier.weight(1f).padding(end = 8.dp)) {
                                    Text(
                                        "${idx + 1}. ${engine.displayName}",
                                        style = MaterialTheme.typography.titleSmall,
                                        fontWeight = FontWeight.SemiBold
                                    )
                                    val detailLine = health?.lastErrorMessage?.takeIf { it.isNotBlank() && enabled }
                                        ?: health?.activeModel?.takeIf { it.isNotBlank() }
                                        ?: if (engine.isFreeOrLocal) "Zero paid key required" else "Optional cloud API"
                                    Text(
                                        text = detailLine,
                                        style = MaterialTheme.typography.bodySmall,
                                        color = if (health?.lastErrorMessage?.isNotBlank() == true && enabled) AmberWarning else MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                }
                                StatusPill(label = badgeLabel, color = statusColor)
                            }
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Row {
                                    IconButton(
                                        onClick = { onMovePriority(engine, -1) },
                                        enabled = idx > 0,
                                        modifier = Modifier.testTag("engine_up_${engine.id}")
                                    ) {
                                        Icon(Icons.Default.ArrowUpward, contentDescription = "Move ${engine.displayName} up")
                                    }
                                    IconButton(
                                        onClick = { onMovePriority(engine, 1) },
                                        enabled = idx < orderedEngines.lastIndex,
                                        modifier = Modifier.testTag("engine_down_${engine.id}")
                                    ) {
                                        Icon(Icons.Default.ArrowDownward, contentDescription = "Move ${engine.displayName} down")
                                    }
                                }
                                Switch(
                                    checked = enabled,
                                    onCheckedChange = { onToggleEngine(engine, it) },
                                    modifier = Modifier.testTag("engine_toggle_${engine.id}")
                                )
                            }
                        }
                    }
                }
            }
        }

        // Device Capabilities & On-Device GGUF Models
        item {
            HudCard {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Icon(Icons.Default.Memory, contentDescription = null, tint = ArcCyan)
                        Text("On-Device GGUF Local AI", style = MaterialTheme.typography.titleMedium)
                    }
                    StatusPill(
                        label = if (capabilities.nativeRuntimeApiSupported) "RUNTIME READY" else "API 26+ REQ",
                        color = if (capabilities.nativeRuntimeApiSupported) EmeraldVerified else AmberWarning
                    )
                }
                Text(
                    "Device RAM: ${capabilities.totalRamMb} MB | Free Storage: ${String.format(java.util.Locale.US, "%.1f", capabilities.freeStorageGb)} GB | Cores: ${capabilities.cpuCores}",
                    style = MaterialTheme.typography.bodySmall,
                    color = ArcCyan
                )
                Text(
                    "Recommended for this hardware: ${recommendedModel.displayName} (${recommendedModel.approximateSizeLabel}). Models are NEVER downloaded automatically.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = loadedLocalModelId?.let { "Loaded in RAM: $it" } ?: "RAM Model: Idle (Unloaded)",
                        style = MaterialTheme.typography.bodySmall
                    )
                    if (loadedLocalModelId != null) {
                        OutlinedButton(
                            onClick = onUnloadLocalModel,
                            modifier = Modifier.height(48.dp).testTag("unload_local_model_button")
                        ) {
                            Text("Unload RAM")
                        }
                    }
                }

                Text("Auto-Unload Idle Timer", style = MaterialTheme.typography.labelMedium, color = ArcCyan)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    listOf(2, 5, 15).forEach { mins ->
                        FilterChip(
                            selected = settings.localModelAutoUnloadMinutes == mins,
                            onClick = { onUpdateAutoUnloadMinutes(mins) },
                            label = { Text("${mins}m") }
                        )
                    }
                }

                if (downloadState.status == DownloadStatus.DOWNLOADING || downloadState.status == DownloadStatus.VERIFYING) {
                    LinearProgressIndicator(
                        progress = { downloadState.progress.coerceIn(0f, 1f) },
                        modifier = Modifier.fillMaxWidth()
                    )
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(downloadState.message, style = MaterialTheme.typography.bodySmall, color = ArcCyan)
                        OutlinedButton(
                            onClick = onCancelDownload,
                            modifier = Modifier.height(48.dp).testTag("cancel_model_download_button")
                        ) {
                            Text("Cancel")
                        }
                    }
                }

                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    LocalModelCatalog.models.forEach { spec ->
                        val installed = installedModels[spec.id]
                        val isSelected = settings.selectedLocalModelId == spec.id
                        val isRecommended = spec.id == recommendedModel.id
                        val ramOk = capabilities.canSafelyRun(spec.minRamMb)
                        val storageOk = capabilities.hasSufficientStorageFor(spec.expectedSizeBytes)

                        HudCard(
                            borderColor = when {
                                isSelected && installed != null -> EmeraldVerified
                                isRecommended -> ArcCyan
                                else -> MaterialTheme.colorScheme.outline.copy(alpha = 0.4f)
                            }
                        ) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Column(modifier = Modifier.weight(1f).padding(end = 8.dp)) {
                                    Text(spec.displayName, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
                                    Text(
                                        "${spec.approximateSizeLabel} • ${spec.quantization} • Min RAM ${spec.minRamMb} MB",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = ArcCyan
                                    )
                                }
                                if (installed != null) {
                                    StatusPill(
                                        label = if (isSelected) "ACTIVE" else "INSTALLED",
                                        color = EmeraldVerified
                                    )
                                } else if (isRecommended) {
                                    StatusPill(label = "RECOMMENDED", color = ArcCyan)
                                }
                            }
                            Text(spec.summary, style = MaterialTheme.typography.bodySmall)
                            if (installed == null && (!ramOk || !storageOk)) {
                                Text(
                                    text = buildString {
                                        if (!ramOk) append("Low RAM warning (needs ${spec.minRamMb} MB). ")
                                        if (!storageOk) append("Need >= 1.25x free storage.")
                                    },
                                    style = MaterialTheme.typography.bodySmall,
                                    color = AmberWarning
                                )
                            }

                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                if (installed == null) {
                                    Button(
                                        onClick = { onDownloadLocalModel(spec.id) },
                                        enabled = downloadState.status != DownloadStatus.DOWNLOADING && storageOk,
                                        modifier = Modifier
                                            .weight(1f)
                                            .height(48.dp)
                                            .testTag("download_model_${spec.id}")
                                    ) {
                                        Icon(Icons.Default.Download, contentDescription = null)
                                        Text(" Download (${spec.approximateSizeLabel})")
                                    }
                                } else {
                                    if (!isSelected) {
                                        Button(
                                            onClick = { onSelectLocalModel(spec.id) },
                                            modifier = Modifier
                                                .weight(1f)
                                                .height(48.dp)
                                                .testTag("select_model_${spec.id}")
                                        ) {
                                            Icon(Icons.Default.CheckCircle, contentDescription = null)
                                            Text(" Use Model")
                                        }
                                    }
                                    OutlinedButton(
                                        onClick = { onVerifyLocalModel(spec.id) },
                                        modifier = Modifier.height(48.dp).testTag("verify_model_${spec.id}")
                                    ) {
                                        Text("Verify")
                                    }
                                    IconButton(
                                        onClick = { onDeleteLocalModel(spec.id) },
                                        modifier = Modifier.testTag("delete_model_${spec.id}")
                                    ) {
                                        Icon(Icons.Default.DeleteOutline, contentDescription = "Delete ${spec.displayName}", tint = CrimsonAlert)
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }

        // Cloudflare Workers AI Model Config
        item {
            HudCard {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Icon(Icons.Default.Psychology, contentDescription = null, tint = ArcCyan)
                    Text("Cloudflare Workers AI (Free Tier)", style = MaterialTheme.typography.titleMedium)
                }
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    listOf(
                        "@cf/meta/llama-3.1-8b-instruct" to "Llama 3.1 8B",
                        "@cf/meta/llama-3.3-70b-instruct-fp8-fast" to "Llama 3.3 70B Fast",
                        "@cf/qwen/qwen2.5-7b-instruct" to "Qwen 2.5 7B"
                    ).forEach { (id, label) ->
                        FilterChip(
                            selected = workersAiModel == id,
                            onClick = {
                                workersAiModel = id
                                onUpdateWorkersAiModel(id)
                            },
                            label = { Text(label) }
                        )
                    }
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    OutlinedTextField(
                        value = workersAiModel,
                        onValueChange = { workersAiModel = it },
                        label = { Text("Workers AI Model ID") },
                        singleLine = true,
                        modifier = Modifier.weight(1f).testTag("workers_ai_model_input")
                    )
                    Button(
                        onClick = { onUpdateWorkersAiModel(workersAiModel) },
                        modifier = Modifier.height(48.dp)
                    ) {
                        Text("Save")
                    }
                }
            }
        }

        // Ollama / Modal DeepSeek Endpoint
        item {
            HudCard {
                Text("Ollama / Modal DeepSeek Endpoint", style = MaterialTheme.typography.titleMedium)
                Text(
                    "Connect your PC Ollama LAN server, localhost:11434, or your live Modal DeepSeek v4.1 Flash deployment.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Row(
                    modifier = Modifier.horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    FilterChip(
                        selected = ollamaEndpoint.contains("localhost:11434"),
                        onClick = {
                            ollamaEndpoint = UltraSettings.DEFAULT_OLLAMA_ENDPOINT
                            ollamaModel = "llama3.2:3b"
                            onUpdateOllamaConfig(ollamaEndpoint, ollamaModel, ollamaToken)
                        },
                        label = { Text("Local Ollama (11434)") },
                        modifier = Modifier.testTag("preset_local_ollama")
                    )
                    FilterChip(
                        selected = ollamaEndpoint.contains("modal.direct", ignoreCase = true),
                        onClick = {
                            ollamaEndpoint = UltraSettings.DEFAULT_MODAL_DEEPSEEK_ENDPOINT
                            ollamaModel = UltraSettings.DEFAULT_MODAL_DEEPSEEK_MODEL
                            onApplyModalDeepSeekPreset()
                        },
                        label = { Text("Modal DeepSeek v4.1 Flash") },
                        modifier = Modifier.testTag("preset_modal_deepseek")
                    )
                }

                OutlinedTextField(
                    value = ollamaEndpoint,
                    onValueChange = { ollamaEndpoint = it },
                    label = { Text("OpenAI-Compatible Base URL (/v1)") },
                    placeholder = { Text(UltraSettings.DEFAULT_MODAL_DEEPSEEK_ENDPOINT) },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth().testTag("ollama_endpoint_input")
                )
                OutlinedTextField(
                    value = ollamaModel,
                    onValueChange = { ollamaModel = it },
                    label = { Text("Served Model Name") },
                    placeholder = { Text(UltraSettings.DEFAULT_MODAL_DEEPSEEK_MODEL) },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth().testTag("ollama_model_input")
                )
                OutlinedTextField(
                    value = ollamaToken,
                    onValueChange = { ollamaToken = it },
                    label = { Text("Optional Bearer Token") },
                    placeholder = { Text("Leave blank if endpoint allows unauthenticated calls") },
                    visualTransformation = if (showOllamaToken) VisualTransformation.None else PasswordVisualTransformation(),
                    trailingIcon = {
                        IconButton(onClick = { showOllamaToken = !showOllamaToken }) {
                            Icon(
                                imageVector = if (showOllamaToken) Icons.Default.VisibilityOff else Icons.Default.Visibility,
                                contentDescription = if (showOllamaToken) "Hide endpoint token" else "Show endpoint token"
                            )
                        }
                    },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth().testTag("ollama_token_input")
                )

                if (discoveredOllamaModels.isNotEmpty()) {
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        discoveredOllamaModels.forEach { discovered ->
                            FilterChip(
                                selected = ollamaModel == discovered,
                                onClick = {
                                    ollamaModel = discovered
                                    onUpdateOllamaConfig(ollamaEndpoint, discovered, ollamaToken)
                                },
                                label = { Text(discovered) }
                            )
                        }
                    }
                }

                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(
                        onClick = { onUpdateOllamaConfig(ollamaEndpoint, ollamaModel, ollamaToken) },
                        modifier = Modifier.weight(1f).height(48.dp).testTag("ollama_save_button")
                    ) {
                        Text("Save Endpoint")
                    }
                    OutlinedButton(
                        onClick = { onDiscoverOllamaModels(ollamaEndpoint, ollamaToken) },
                        modifier = Modifier.weight(1f).height(48.dp).testTag("ollama_discover_button")
                    ) {
                        Text("Discover Models")
                    }
                }
            }
        }
    }
}
