package com.ultra.assistant.ui

import android.content.Context
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.auth.FirebaseUser
import com.ultra.assistant.UltraRuntime
import com.ultra.assistant.automation.RuleManager
import com.ultra.assistant.automation.TaskScheduler
import com.ultra.assistant.awareness.AwarenessSnapshot
import com.ultra.assistant.brain.AgentExecutionReport
import com.ultra.assistant.brain.AgentHealthStats
import com.ultra.assistant.brain.AgentManager
import com.ultra.assistant.brain.BrainEngineId
import com.ultra.assistant.brain.BrainTelemetryState
import com.ultra.assistant.brain.PendingToolConfirmation
import com.ultra.assistant.brain.ProviderConnectionTestResult
import com.ultra.assistant.brain.ProviderHealthManager
import com.ultra.assistant.brain.ProviderHealthRecord
import com.ultra.assistant.brain.UiState
import com.ultra.assistant.brain.UltraBrainRouter
import com.ultra.assistant.brain.WorkerHealthSnapshot
import com.ultra.assistant.control.AccessibleScreenSnapshot
import com.ultra.assistant.control.AppController
import com.ultra.assistant.control.BrowserController
import com.ultra.assistant.control.CapturedNotification
import com.ultra.assistant.control.DeviceInfoReport
import com.ultra.assistant.control.DeviceManagementController
import com.ultra.assistant.control.InstalledAppInfo
import com.ultra.assistant.control.NotificationRepository
import com.ultra.assistant.control.ScreenController
import com.ultra.assistant.control.SmsCapabilityReport
import com.ultra.assistant.control.SmsController
import com.ultra.assistant.control.UltraAccessibilityService
import com.ultra.assistant.data.AiOperatingMode
import com.ultra.assistant.data.AiProviderMode
import com.ultra.assistant.data.AiSpeedProfile
import com.ultra.assistant.data.AssistantPersonality
import com.ultra.assistant.data.ChatBackgroundStyle
import com.ultra.assistant.data.LocalSettingsRepository
import com.ultra.assistant.data.NetworkMonitor
import com.ultra.assistant.data.UltraSettings
import com.ultra.assistant.data.UltraThemeStyle
import com.ultra.assistant.data.VoiceGender
import com.ultra.assistant.evolution.AutonomousDevelopmentManager
import com.ultra.assistant.evolution.DiscoveryInsight
import com.ultra.assistant.evolution.EvolutionBackgroundWorker
import com.ultra.assistant.evolution.EvolutionCycleState
import com.ultra.assistant.evolution.GitHubRepoStatus
import com.ultra.assistant.evolution.LivingAgentState
import com.ultra.assistant.firebase.CloudSyncRepository
import com.ultra.assistant.firebase.SyncedMemory
import com.ultra.assistant.firebase.authStateFlow
import com.ultra.assistant.firebase.isFirebaseInitialized
import com.ultra.assistant.localai.DeviceCapabilities
import com.ultra.assistant.localai.DeviceCapabilityDetector
import com.ultra.assistant.localai.InstalledLocalModel
import com.ultra.assistant.localai.LocalInferenceEngine
import com.ultra.assistant.localai.LocalModelManager
import com.ultra.assistant.localai.ModelDownloadManager
import com.ultra.assistant.localai.ModelDownloadState
import com.ultra.assistant.localai.OllamaClient
import com.ultra.assistant.memory.AuditLogEntity
import com.ultra.assistant.memory.AutomationRuleEntity
import com.ultra.assistant.memory.CloudMemorySyncStatus
import com.ultra.assistant.memory.ConversationMessageEntity
import com.ultra.assistant.memory.ConversationSessionEntity
import com.ultra.assistant.memory.D1CloudMemoryClient
import com.ultra.assistant.memory.DevelopmentMemoryEntity
import com.ultra.assistant.memory.EvolutionHistoryEntity
import com.ultra.assistant.memory.MemoryManager
import com.ultra.assistant.memory.MemoryRecordEntity
import com.ultra.assistant.permissions.PermissionAuditSnapshot
import com.ultra.assistant.permissions.PermissionManager
import com.ultra.assistant.research.ResearchMode
import com.ultra.assistant.research.ResearchReport
import com.ultra.assistant.research.ResearchUiState
import com.ultra.assistant.security.SecurityAuditState
import com.ultra.assistant.tools.ToolExecutionResult
import com.ultra.assistant.tools.UltraTool
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class UltraViewModel(
    private val appContext: Context,
    private val currentUserId: String,
    private val settingsRepository: LocalSettingsRepository,
    private val cloudSyncRepository: CloudSyncRepository,
    private val memoryManager: MemoryManager,
    private val agentManager: AgentManager,
    private val networkMonitor: NetworkMonitor = NetworkMonitor(appContext),
    private val d1CloudMemoryClient: D1CloudMemoryClient = UltraRuntime.d1CloudMemoryClient(appContext),
    private val healthManager: ProviderHealthManager = UltraRuntime.providerHealthManager(),
    private val ultraBrainRouter: UltraBrainRouter = UltraRuntime.ultraBrainRouter(appContext),
    private val capabilityDetector: DeviceCapabilityDetector = UltraRuntime.deviceCapabilityDetector(appContext),
    private val localModelManager: LocalModelManager = UltraRuntime.localModelManager(appContext),
    private val modelDownloadManager: ModelDownloadManager = UltraRuntime.modelDownloadManager(appContext),
    private val localInferenceEngine: LocalInferenceEngine = UltraRuntime.localInferenceEngine(appContext),
    private val ollamaClient: OllamaClient = UltraRuntime.ollamaClient(),
    private val evolutionManager: AutonomousDevelopmentManager = UltraRuntime.autonomousDevelopmentManager(appContext)
) : ViewModel() {

    private val appController = AppController(appContext)
    private val screenController = ScreenController(appContext)
    private val smsController = SmsController(appContext)
    private val browserController = BrowserController(appContext)
    private val deviceController = DeviceManagementController(appContext)
    private val taskScheduler = TaskScheduler(appContext)
    private val ruleManager = RuleManager(appContext)

    val settings: StateFlow<UltraSettings> = settingsRepository.settingsFlow
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000L), UltraSettings())

    val isOnline: StateFlow<Boolean> = networkMonitor.isOnline
    val isReconnecting: StateFlow<Boolean> = networkMonitor.isReconnecting

    val memories: StateFlow<List<MemoryRecordEntity>> = memoryManager.memoriesFlow
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000L), emptyList())

    private val _memorySearchQuery = MutableStateFlow("")
    val memorySearchQuery: StateFlow<String> = _memorySearchQuery.asStateFlow()

    val filteredMemories: StateFlow<List<MemoryRecordEntity>> = combine(
        memories,
        _memorySearchQuery
    ) { all, query ->
        val clean = query.trim().lowercase()
        if (clean.isBlank()) {
            all
        } else {
            all.filter {
                it.title.lowercase().contains(clean) ||
                    it.content.lowercase().contains(clean) ||
                    it.category.lowercase().contains(clean)
            }
        }
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000L), emptyList())

    val sessions: StateFlow<List<ConversationSessionEntity>> = memoryManager.sessionsFlow
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000L), emptyList())

    val activeSessionId: StateFlow<String> = memoryManager.activeSessionIdFlow

    val conversations: StateFlow<List<ConversationMessageEntity>> = memoryManager.conversationFlow
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000L), emptyList())

    val auditLogs: StateFlow<List<AuditLogEntity>> = memoryManager.auditLogsFlow
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000L), emptyList())

    val automationRules: StateFlow<List<AutomationRuleEntity>> = memoryManager.automationRulesFlow
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000L), emptyList())

    // Cloud memory sync is permanently disabled per strict privacy rules.
    val cloudMemoriesState: StateFlow<UiState<List<SyncedMemory>>> =
        MutableStateFlow<UiState<List<SyncedMemory>>>(UiState.Success(emptyList())).asStateFlow()

    private val firebaseUserFlow: StateFlow<FirebaseUser?> =
        if (isFirebaseInitialized(appContext)) {
            runCatching { FirebaseAuth.getInstance().authStateFlow() }
                .getOrElse { flowOf(null) }
                .stateIn(
                    viewModelScope,
                    SharingStarted.WhileSubscribed(5000L),
                    runCatching { FirebaseAuth.getInstance().currentUser }.getOrNull()
                )
        } else {
            MutableStateFlow(null)
        }

    val isGoogleSignedIn: StateFlow<Boolean> = firebaseUserFlow
        .map { it != null }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000L), d1CloudMemoryClient.isUserSignedIn())

    val signedInEmail: StateFlow<String?> = firebaseUserFlow
        .map { it?.email?.takeIf { email -> email.isNotBlank() } }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000L), d1CloudMemoryClient.signedInEmail())

    val latestAgentReport: StateFlow<AgentExecutionReport?> = agentManager.latestReportFlow
    val pendingConfirmation: StateFlow<PendingToolConfirmation?> = agentManager.pendingConfirmationFlow
    val streamingReply: StateFlow<String> = agentManager.streamingReplyFlow
    val isStreaming: StateFlow<Boolean> = agentManager.isStreamingFlow
    val liveAgentStatus: StateFlow<String> = agentManager.liveStatusFlow
    val onlineDiagnostic: StateFlow<String> = agentManager.modelRouter.onlineDiagnosticFlow
    val lastUsedProvider: StateFlow<String> = agentManager.modelRouter.lastUsedProviderFlow
    val workerHealthSnapshot: StateFlow<WorkerHealthSnapshot> = agentManager.modelRouter.workerHealthSnapshotFlow
    val notifications: StateFlow<List<CapturedNotification>> = NotificationRepository.notificationsFlow
    val screenSnapshot: StateFlow<AccessibleScreenSnapshot?> = UltraAccessibilityService.latestSnapshotFlow

    private data class CloudStatusInputs(
        val settings: UltraSettings,
        val online: Boolean,
        val signedIn: Boolean,
        val health: WorkerHealthSnapshot
    )

    private val _cloudSyncInFlight = MutableStateFlow(false)
    private val _cloudSyncLastError = MutableStateFlow<String?>(null)
    private val _cloudSyncLastInfo = MutableStateFlow<String?>(null)

    private val cloudStatusInputs = combine(
        settings,
        isOnline,
        isGoogleSignedIn,
        workerHealthSnapshot
    ) { s, online, signedIn, health ->
        CloudStatusInputs(s, online, signedIn, health)
    }

    val cloudMemoryStatus: StateFlow<CloudMemorySyncStatus> = combine(
        cloudStatusInputs,
        _cloudSyncInFlight,
        _cloudSyncLastError
    ) { inputs, inFlight, lastError ->
        val s = inputs.settings
        when {
            !s.cloudSyncEnabled -> CloudMemorySyncStatus.DISABLED
            !inputs.signedIn -> CloudMemorySyncStatus.SIGN_IN_REQUIRED
            !UltraSettings.hasWorkerAuthToken(s.workerAuthToken) -> CloudMemorySyncStatus.WORKER_TOKEN_MISSING
            !inputs.online -> CloudMemorySyncStatus.OFFLINE
            inputs.health.checked && !inputs.health.d1DatabaseConnected -> CloudMemorySyncStatus.D1_UNAVAILABLE
            inFlight -> CloudMemorySyncStatus.SYNCING
            !lastError.isNullOrBlank() -> CloudMemorySyncStatus.ERROR
            inputs.health.authVerified && inputs.health.d1DatabaseConnected -> CloudMemorySyncStatus.ACTIVE
            inputs.health.checked && !inputs.health.authVerified -> CloudMemorySyncStatus.ERROR
            else -> CloudMemorySyncStatus.PENDING_VERIFY
        }
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000L), CloudMemorySyncStatus.DISABLED)

    val cloudMemoryStatusMessage: StateFlow<String> = combine(
        cloudStatusInputs,
        cloudMemoryStatus,
        _cloudSyncLastError,
        _cloudSyncLastInfo
    ) { inputs, status, lastError, lastInfo ->
        when (status) {
            CloudMemorySyncStatus.DISABLED ->
                "Cloud sync is opt-in and currently off. Active chats stay RAM-only and memories stay local."
            CloudMemorySyncStatus.SIGN_IN_REQUIRED ->
                "Sign in with Google via Credential Manager to bind encrypted Cloudflare D1 sync to your UID."
            CloudMemorySyncStatus.WORKER_TOKEN_MISSING ->
                "Configure ULTRA_AUTH_TOKEN in AI Config or build with the GitHub secret before syncing."
            CloudMemorySyncStatus.OFFLINE ->
                "Offline — new memories remain queued locally in Room and sync when reconnected."
            CloudMemorySyncStatus.D1_UNAVAILABLE ->
                "Worker reachable, but Cloudflare D1 database binding (DB) is not connected yet."
            CloudMemorySyncStatus.PENDING_VERIFY ->
                "Opted-in & signed in. Tap Test Cloudflare or Sync Now to verify Worker & D1."
            CloudMemorySyncStatus.SYNCING ->
                "Syncing UID-isolated encrypted memory snapshots with Cloudflare D1..."
            CloudMemorySyncStatus.ACTIVE -> {
                val enc = if (inputs.settings.encryptCloudMemory) "AES-256-GCM encrypted" else "redacted plaintext"
                val extra = lastInfo?.takeIf { it.isNotBlank() }?.let { " • $it" }.orEmpty()
                "Cloudflare D1 active ($enc)$extra"
            }
            CloudMemorySyncStatus.ERROR ->
                lastError?.takeIf { it.isNotBlank() }
                    ?: "Worker authentication or D1 verification failed — check ULTRA_AUTH_TOKEN."
        }
    }.stateIn(
        viewModelScope,
        SharingStarted.WhileSubscribed(5000L),
        "Cloud sync is opt-in and currently off."
    )

    // Intelligence Core Flows
    val brainTelemetry: StateFlow<BrainTelemetryState> = agentManager.agentOrchestrator.telemetry
    val researchState: StateFlow<ResearchUiState> = agentManager.researchEngine.uiState
    val savedResearchReports: StateFlow<List<ResearchReport>> = agentManager.researchEngine.savedReportsFlow
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000L), emptyList())
    val awarenessSnapshot: StateFlow<AwarenessSnapshot> = agentManager.awarenessEngine.snapshot
    val securityAudit: StateFlow<SecurityAuditState> = agentManager.securityManager.auditState
    val feedbackStats: StateFlow<AgentHealthStats> = agentManager.feedbackLearningManager.stats

    private val _isAgentBusy = MutableStateFlow(false)
    val isAgentBusy: StateFlow<Boolean> = _isAgentBusy.asStateFlow()

    private val _workerHealthStatus = MutableStateFlow<String?>(null)
    val workerHealthStatus: StateFlow<String?> = _workerHealthStatus.asStateFlow()

    private var activeCommandJob: Job? = null

    private val _installedApps = MutableStateFlow<List<InstalledAppInfo>>(emptyList())
    val installedApps: StateFlow<List<InstalledAppInfo>> = _installedApps.asStateFlow()

    private val _permissionSnapshot = MutableStateFlow(PermissionManager.snapshot(appContext))
    val permissionSnapshot: StateFlow<PermissionAuditSnapshot> = _permissionSnapshot.asStateFlow()

    private val _pendingReminders = MutableStateFlow<List<Pair<String, String>>>(emptyList())
    val pendingReminders: StateFlow<List<Pair<String, String>>> = _pendingReminders.asStateFlow()

    private val _statusBanner = MutableStateFlow<String?>(null)
    val statusBanner: StateFlow<String?> = _statusBanner.asStateFlow()

    // Hybrid Free Brain & Local Model Flows
    val providerHealthMap: StateFlow<Map<BrainEngineId, ProviderHealthRecord>> = healthManager.healthState
    val activeBrainEngine: StateFlow<BrainEngineId?> = healthManager.activeEngine
    val routingNote: StateFlow<String> = healthManager.lastRoutingNote
    val installedLocalModels: StateFlow<Map<String, InstalledLocalModel>> = localModelManager.installedModels
    val localDownloadState: StateFlow<ModelDownloadState> = modelDownloadManager.downloadState
    val loadedLocalModelId: StateFlow<String?> = localInferenceEngine.loadedModelId

    private val _deviceCapabilities = MutableStateFlow(capabilityDetector.detect())
    val deviceCapabilities: StateFlow<DeviceCapabilities> = _deviceCapabilities.asStateFlow()

    private val _connectionTestResults = MutableStateFlow<List<ProviderConnectionTestResult>>(emptyList())
    val connectionTestResults: StateFlow<List<ProviderConnectionTestResult>> = _connectionTestResults.asStateFlow()

    private val _discoveredOllamaModels = MutableStateFlow<List<String>>(emptyList())
    val discoveredOllamaModels: StateFlow<List<String>> = _discoveredOllamaModels.asStateFlow()

    private val _isTestingConnections = MutableStateFlow(false)
    val isTestingConnections: StateFlow<Boolean> = _isTestingConnections.asStateFlow()

    // Autonomous Evolution Brain Flows
    val evolutionCycleState: StateFlow<EvolutionCycleState> = evolutionManager.cycleState
    val gitHubRepoStatus: StateFlow<GitHubRepoStatus> = evolutionManager.repoStatus
    val evolutionLivingState: StateFlow<LivingAgentState?> = evolutionManager.livingState
    val developmentMemories: StateFlow<List<DevelopmentMemoryEntity>> = evolutionManager.developmentMemoriesFlow
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000L), emptyList())
    val evolutionHistory: StateFlow<List<EvolutionHistoryEntity>> = evolutionManager.evolutionHistoryFlow
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000L), emptyList())

    val registeredTools: List<UltraTool> = agentManager.toolRegistry.allTools()

    init {
        refreshSystemState()
        if (settingsRepository.evolutionEnabled()) {
            EvolutionBackgroundWorker.schedulePeriodic(appContext, settingsRepository.evolutionWifiOnly())
        }
        viewModelScope.launch {
            var wasOnline = networkMonitor.isOnline.value
            networkMonitor.isOnline.collect { nowOnline ->
                if (!wasOnline && nowOnline) {
                    agentManager.modelRouter.clearTransientDiagnostic()
                    val current = settings.value
                    if (current.operatingMode != AiOperatingMode.OFFLINE) {
                        val health = agentManager.modelRouter.testWorkerHealth(
                            current.workerEndpoint,
                            current.workerAuthToken
                        )
                        _workerHealthStatus.value = health.getOrElse {
                            "Reconnected • Worker check: ${it.message ?: "unavailable"}"
                        }
                        val snap = agentManager.modelRouter.workerHealthSnapshotFlow.value
                        if (current.cloudSyncEnabled &&
                            d1CloudMemoryClient.isUserSignedIn() &&
                            snap.authVerified &&
                            snap.d1DatabaseConnected
                        ) {
                            _cloudSyncLastError.value = null
                            memoryManager.syncPendingMemoriesToCloud(current.workerEndpoint, current.workerAuthToken)
                                .onSuccess { pushed ->
                                    if (pushed > 0) {
                                        _cloudSyncLastInfo.value = "Auto-synced $pushed item(s)"
                                    }
                                }
                                .onFailure { err ->
                                    _cloudSyncLastError.value = err.message
                                }
                        }
                    }
                }
                wasOnline = nowOnline
                agentManager.awarenessEngine.refresh()
            }
        }
    }

    fun refreshSystemState() {
        _permissionSnapshot.value = PermissionManager.snapshot(appContext)
        _pendingReminders.value = taskScheduler.pendingReminders()
        agentManager.awarenessEngine.refresh()
        viewModelScope.launch {
            val apps = withContext(Dispatchers.IO) { appController.listInstalledApps() }
            _installedApps.value = apps
            memoryManager.purgeExpiredMemories()
            agentManager.securityManager.refreshAudit()
            agentManager.feedbackLearningManager.refreshStats()
        }
    }

    fun submitCommand(input: String, onFinished: ((AgentExecutionReport) -> Unit)? = null) {
        val clean = input.trim()
        if (clean.isBlank() || _isAgentBusy.value) return
        activeCommandJob = viewModelScope.launch {
            _isAgentBusy.value = true
            try {
                val report = agentManager.handleUserCommand(clean)
                onFinished?.invoke(report)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _statusBanner.value = e.localizedMessage ?: "Agent execution failed."
            } finally {
                _isAgentBusy.value = false
                refreshSystemState()
            }
        }
    }

    fun stopAgentExecution() {
        agentManager.requestStop()
        activeCommandJob?.cancel()
        activeCommandJob = null
        _isAgentBusy.value = false
    }

    fun startNewConversation() {
        viewModelScope.launch {
            memoryManager.startNewSession()
            _statusBanner.value = "Started a new conversation."
        }
    }

    fun selectConversationSession(sessionId: String) {
        memoryManager.selectSession(sessionId)
    }

    fun deleteConversationSession(sessionId: String) {
        viewModelScope.launch {
            memoryManager.deleteSession(sessionId)
            _statusBanner.value = "Conversation removed."
        }
    }

    fun clearConversationHistoryOnly() {
        viewModelScope.launch {
            memoryManager.clearConversationHistory()
            _statusBanner.value = "Conversation history cleared."
        }
    }

    fun resolveConfirmation(approved: Boolean) {
        viewModelScope.launch {
            agentManager.resolvePendingConfirmation(approved)
            refreshSystemState()
        }
    }

    fun runToolDirectly(toolId: String, args: Map<String, String>) {
        viewModelScope.launch {
            val tool = agentManager.toolRegistry.getTool(toolId) ?: return@launch
            val result: ToolExecutionResult = tool.execute(args)
            memoryManager.recordAuditLog(toolId, tool.riskLevel.name, if (result.success) "SUCCESS" else "FAILED", result.summary, result.success)
            _statusBanner.value = result.summary
            refreshSystemState()
        }
    }

    fun inspectCurrentScreen() {
        viewModelScope.launch {
            val res = screenController.inspectScreen()
            _statusBanner.value = res.fold(
                onSuccess = { "Captured ${it.elements.size} UI nodes from ${it.packageName}." },
                onFailure = { it.message ?: "Accessibility unavailable." }
            )
        }
    }

    fun prepareSmsDraft(recipient: String, message: String) {
        val res = smsController.prepareDraftIntent(recipient, message)
        _statusBanner.value = res.message
        viewModelScope.launch {
            memoryManager.recordAuditLog("prepare_sms", "MEDIUM", if (res.success) "SUCCESS" else "FAILED", res.message, res.success)
        }
    }

    fun smsCapabilities(): SmsCapabilityReport = smsController.capabilities()

    fun deviceInfo(): DeviceInfoReport = deviceController.getDeviceInfo()

    fun deviceAdminExplanation(): String = deviceController.explainAdminVsOwner()

    fun launchApp(packageName: String) {
        appController.launchApp(packageName).onFailure {
            _statusBanner.value = it.message ?: "Unable to launch app."
        }
    }

    fun openAppInfo(packageName: String) {
        appController.openAppInfo(packageName)
    }

    fun openBrowserUrl(url: String) {
        browserController.openUrl(url).onFailure {
            _statusBanner.value = it.message ?: "Invalid URL."
        }
    }

    fun scheduleReminder(title: String, delayMinutes: Long) {
        runCatching {
            taskScheduler.scheduleReminder(title, delayMinutes)
            _statusBanner.value = "Scheduled reminder '$title' in $delayMinutes min."
            refreshSystemState()
        }.onFailure {
            _statusBanner.value = it.message ?: "Invalid reminder parameters."
        }
    }

    fun cancelReminder(workId: String) {
        taskScheduler.cancel(workId)
        refreshSystemState()
    }

    fun addAutomationRule(name: String, description: String, actionTool: String) {
        if (name.isBlank()) return
        viewModelScope.launch {
            ruleManager.add(name, description.ifBlank { "User-approved workflow" })
            memoryManager.saveAutomationRule(
                name = name,
                description = description.ifBlank { "User-approved workflow" },
                triggerType = "MANUAL_WORKFLOW",
                actionTool = actionTool.ifBlank { "open_app" },
                actionArgsJson = "{}"
            )
            _statusBanner.value = "Saved automation '$name'."
        }
    }

    fun toggleAutomationRule(rule: AutomationRuleEntity) {
        viewModelScope.launch { memoryManager.toggleAutomationRule(rule) }
    }

    fun deleteAutomationRule(rule: AutomationRuleEntity) {
        viewModelScope.launch {
            ruleManager.remove(rule.name)
            memoryManager.deleteAutomationRule(rule.id)
        }
    }

    fun updateUserDisplayName(name: String) {
        val clean = name.trim().take(60)
        viewModelScope.launch {
            settingsRepository.updateUserDisplayName(clean)
            _statusBanner.value = if (clean.isBlank()) {
                "Saved name cleared."
            } else {
                "Saved your name: $clean"
            }
        }
    }

    fun saveMemoryManual(title: String, content: String) {
        if (title.isBlank() || content.isBlank()) return
        viewModelScope.launch {
            val saved = memoryManager.saveMemory("SESSION_NOTE", title, content, source = "user")
            _statusBanner.value = if (saved) {
                "Added temporary session note (clears when app closes)."
            } else {
                "Blocked by Privacy Guard: sensitive credentials or OTPs cannot be stored."
            }
        }
    }

    fun deleteMemory(id: String) {
        viewModelScope.launch { memoryManager.deleteMemory(id) }
    }

    fun clearAllMemories() {
        viewModelScope.launch {
            memoryManager.clearTemporaryContext()
            agentManager.contextManager.clearTemporaryContext()
            _statusBanner.value = "Temporary session chats & notes cleared."
        }
    }

    fun clearAuditLogs() {
        viewModelScope.launch { memoryManager.clearAuditLogs() }
    }

    fun clearNotifications() {
        NotificationRepository.clearAll()
    }

    fun updateLanguage(language: String) {
        viewModelScope.launch {
            settingsRepository.updateSettings { it.copy(language = language) }
        }
    }

    fun updateWakePhrase(phrase: String) {
        viewModelScope.launch {
            settingsRepository.updateSettings { it.copy(wakePhrase = phrase) }
        }
    }

    fun updateVoiceGender(gender: VoiceGender) {
        viewModelScope.launch {
            settingsRepository.updateSettings { it.copy(voiceGender = gender) }
            _statusBanner.value = "Voice switched to ${gender.label}."
        }
    }

    fun updateVoiceTuning(speed: Float, pitch: Float) {
        viewModelScope.launch {
            settingsRepository.updateSettings { it.copy(voiceSpeed = speed, voicePitch = pitch) }
        }
    }

    fun updateVoiceVolume(volume: Float) {
        viewModelScope.launch {
            settingsRepository.updateSettings { it.copy(voiceVolume = volume) }
        }
    }

    fun updateOperatingMode(mode: AiOperatingMode) {
        viewModelScope.launch {
            settingsRepository.updateSettings { it.copy(operatingMode = mode) }
            _statusBanner.value = "Switched to ${mode.label}."
        }
    }

    fun updateSpeedProfile(profile: AiSpeedProfile) {
        viewModelScope.launch {
            settingsRepository.updateSettings {
                it.copy(aiSpeedProfile = profile, geminiModel = profile.modelId)
            }
            _statusBanner.value = "AI Brain speed set to ${profile.label}."
        }
    }

    fun updateLanguageAutoDetect(enabled: Boolean) {
        viewModelScope.launch {
            settingsRepository.updateSettings { it.copy(languageAutoDetect = enabled) }
        }
    }

    fun updateAutoSpeakChatReplies(enabled: Boolean) {
        viewModelScope.launch {
            settingsRepository.updateSettings { it.copy(autoSpeakChatReplies = enabled) }
        }
    }

    fun updateAppearanceConfig(
        backgroundStyle: ChatBackgroundStyle,
        themeStyle: UltraThemeStyle,
        ambientEdgeGlowEnabled: Boolean
    ) {
        viewModelScope.launch {
            settingsRepository.updateSettings {
                it.copy(
                    backgroundStyle = backgroundStyle,
                    uiThemeStyle = themeStyle,
                    ambientEdgeGlowEnabled = ambientEdgeGlowEnabled
                )
            }
        }
    }

    fun updateAssistantBehavior(
        floatingEnabled: Boolean,
        continuousListening: Boolean,
        requireCallConfirmation: Boolean
    ) {
        viewModelScope.launch {
            settingsRepository.updateSettings {
                it.copy(
                    floatingAssistantEnabled = floatingEnabled,
                    continuousListening = continuousListening,
                    requireCallConfirmation = requireCallConfirmation
                )
            }
        }
    }

    fun updateAiConfig(
        mode: AiProviderMode,
        geminiModel: String,
        workerUrl: String,
        workerToken: String = settings.value.workerAuthToken
    ) {
        val normalizedWorkerUrl = UltraSettings.normalizeWorkerEndpoint(workerUrl)
        val sanitizedToken = UltraSettings.sanitizeWorkerAuthToken(workerToken)
        val matchingProfile = AiSpeedProfile.entries.firstOrNull { it.modelId == geminiModel }
            ?: settings.value.aiSpeedProfile
        agentManager.modelRouter.resetSessionRoutingCaches()
        viewModelScope.launch {
            settingsRepository.updateSettings {
                it.copy(
                    aiProviderMode = mode,
                    aiSpeedProfile = matchingProfile,
                    geminiModel = geminiModel,
                    workerEndpoint = normalizedWorkerUrl,
                    workerAuthToken = sanitizedToken
                )
            }
            agentManager.securityManager.refreshAudit()
            _statusBanner.value = "AI Brain & Cloudflare Worker updated."
        }
    }

    fun testWorkerConnection(workerUrl: String, workerToken: String) {
        val normalizedWorkerUrl = UltraSettings.normalizeWorkerEndpoint(workerUrl)
        val sanitizedToken = UltraSettings.sanitizeWorkerAuthToken(workerToken)
        viewModelScope.launch {
            _workerHealthStatus.value = "Testing $normalizedWorkerUrl..."
            val res = agentManager.modelRouter.testWorkerHealth(normalizedWorkerUrl, sanitizedToken)
            val msg = res.getOrElse { "Failed: ${it.message ?: "unreachable"}" }
            _workerHealthStatus.value = msg
            _statusBanner.value = msg
        }
    }

    fun updatePrivacyConfig(
        cloudSync: Boolean,
        encryptCloud: Boolean,
        ttlDays: Int,
        notifContext: Boolean,
        smsConfirm: Boolean,
        callConfirm: Boolean = settings.value.requireCallConfirmation
    ) {
        viewModelScope.launch {
            settingsRepository.updateSettings {
                it.copy(
                    cloudSyncEnabled = cloudSync,
                    encryptCloudMemory = encryptCloud,
                    memoryTtlDays = ttlDays,
                    allowNotificationContext = notifContext,
                    requireSmsConfirmation = smsConfirm,
                    requireCallConfirmation = callConfirm
                )
            }
            agentManager.securityManager.refreshAudit()
            _statusBanner.value = "Privacy & Memory settings saved."
        }
    }

    fun updateCloudSyncConfig(enabled: Boolean, encryptCloud: Boolean) {
        _cloudSyncLastError.value = null
        viewModelScope.launch {
            settingsRepository.updateSettings {
                it.copy(
                    cloudSyncEnabled = enabled,
                    encryptCloudMemory = encryptCloud
                )
            }
            agentManager.securityManager.refreshAudit()
            if (enabled) {
                if (!d1CloudMemoryClient.isUserSignedIn()) {
                    _statusBanner.value = "Cloud sync enabled — sign in with Google to sync encrypted memories to Cloudflare D1."
                } else {
                    syncCloudMemoryNow()
                }
            } else {
                _cloudSyncLastInfo.value = null
                _statusBanner.value = "Cloud memory sync disabled. Memories stay local on device."
            }
        }
    }

    fun syncCloudMemoryNow() {
        val current = settings.value
        if (!current.cloudSyncEnabled) {
            _statusBanner.value = "Enable Cloud Sync first to upload encrypted memories."
            return
        }
        if (!d1CloudMemoryClient.isUserSignedIn()) {
            _statusBanner.value = "Google Sign-In required before syncing to Cloudflare D1."
            return
        }
        if (!isOnline.value) {
            _statusBanner.value = "Device is offline. Local memories remain queued for sync."
            return
        }
        viewModelScope.launch {
            _cloudSyncInFlight.value = true
            _cloudSyncLastError.value = null
            try {
                val health = agentManager.modelRouter.testWorkerHealth(current.workerEndpoint, current.workerAuthToken)
                if (health.isFailure) {
                    val err = health.exceptionOrNull()?.message ?: "Worker check failed"
                    _cloudSyncLastError.value = err
                    _statusBanner.value = err
                    return@launch
                }
                val snap = agentManager.modelRouter.workerHealthSnapshotFlow.value
                if (!snap.d1DatabaseConnected) {
                    val err = "Cloudflare Worker D1 database binding (DB) is not active."
                    _cloudSyncLastError.value = err
                    _statusBanner.value = err
                    return@launch
                }
                val pushRes = memoryManager.syncPendingMemoriesToCloud(current.workerEndpoint, current.workerAuthToken)
                pushRes.fold(
                    onSuccess = { pushed ->
                        _cloudSyncLastInfo.value = if (pushed > 0) "Synced $pushed item(s)" else "Up to date"
                        _statusBanner.value = if (pushed > 0) {
                            "Synced $pushed encrypted memory item(s) to Cloudflare D1."
                        } else {
                            "Cloudflare D1 memory is up to date."
                        }
                    },
                    onFailure = { err ->
                        val msg = err.message ?: "Cloud memory sync failed."
                        _cloudSyncLastError.value = msg
                        _statusBanner.value = msg
                    }
                )
            } finally {
                _cloudSyncInFlight.value = false
            }
        }
    }

    fun pullCloudMemoriesNow() {
        val current = settings.value
        if (!current.cloudSyncEnabled) {
            _statusBanner.value = "Enable Cloud Sync first to restore memories from Cloudflare D1."
            return
        }
        if (!d1CloudMemoryClient.isUserSignedIn()) {
            _statusBanner.value = "Google Sign-In required to restore cloud memories."
            return
        }
        if (!isOnline.value) {
            _statusBanner.value = "Device is offline. Connect to restore from Cloudflare D1."
            return
        }
        viewModelScope.launch {
            _cloudSyncInFlight.value = true
            _cloudSyncLastError.value = null
            try {
                val health = agentManager.modelRouter.testWorkerHealth(current.workerEndpoint, current.workerAuthToken)
                if (health.isFailure) {
                    val err = health.exceptionOrNull()?.message ?: "Worker check failed"
                    _cloudSyncLastError.value = err
                    _statusBanner.value = err
                    return@launch
                }
                val snap = agentManager.modelRouter.workerHealthSnapshotFlow.value
                if (!snap.d1DatabaseConnected) {
                    val err = "Cloudflare Worker D1 database binding (DB) is not active."
                    _cloudSyncLastError.value = err
                    _statusBanner.value = err
                    return@launch
                }
                val pullRes = memoryManager.pullCloudMemories(current.workerEndpoint, current.workerAuthToken)
                pullRes.fold(
                    onSuccess = { imported ->
                        _cloudSyncLastInfo.value = "Restored $imported item(s)"
                        _statusBanner.value = if (imported > 0) {
                            "Restored $imported cloud memory item(s) from Cloudflare D1."
                        } else {
                            "No newer cloud memory items found."
                        }
                    },
                    onFailure = { err ->
                        val msg = err.message ?: "Cloud restore failed."
                        _cloudSyncLastError.value = msg
                        _statusBanner.value = msg
                    }
                )
            } finally {
                _cloudSyncInFlight.value = false
            }
        }
    }

    fun onGoogleSignInResult(success: Boolean, message: String? = null) {
        viewModelScope.launch {
            agentManager.securityManager.refreshAudit()
            if (success) {
                _cloudSyncLastError.value = null
                val email = d1CloudMemoryClient.signedInEmail()
                _statusBanner.value = if (email != null) "Signed in as $email." else "Signed in with Google."
                if (settings.value.cloudSyncEnabled) {
                    syncCloudMemoryNow()
                }
            } else if (!message.isNullOrBlank()) {
                _statusBanner.value = message
            }
        }
    }

    fun onGoogleSignedOut() {
        viewModelScope.launch {
            _cloudSyncLastError.value = null
            _cloudSyncLastInfo.value = null
            agentManager.securityManager.refreshAudit()
            _statusBanner.value = "Signed out of Google. Cloud sync paused; local memories remain intact."
        }
    }

    fun updateAppUiLanguage(appUiLanguage: String) {
        viewModelScope.launch {
            settingsRepository.updateSettings { it.copy(appUiLanguage = appUiLanguage) }
            _statusBanner.value = "App UI language updated to $appUiLanguage."
        }
    }

    fun updatePersonalityConfig(personality: AssistantPersonality, assistantName: String) {
        val cleanName = assistantName.trim().take(30).ifBlank { "ULTRA AI" }
        viewModelScope.launch {
            settingsRepository.updateSettings {
                it.copy(personalityMode = personality, assistantName = cleanName)
            }
            _statusBanner.value = "$cleanName personality set to ${personality.label}."
        }
    }

    fun updateLongTermMemoryConfig(
        enabled: Boolean,
        encrypt: Boolean,
        ttlDays: Int,
        autoCitations: Boolean
    ) {
        viewModelScope.launch {
            settingsRepository.updateSettings {
                it.copy(
                    longTermMemoryEnabled = enabled,
                    encryptLongTermMemory = encrypt,
                    memoryTtlDays = ttlDays.coerceIn(1, 365),
                    autoResearchCitations = autoCitations
                )
            }
            agentManager.securityManager.refreshAudit()
            _statusBanner.value = if (enabled) {
                "Long-term local memory enabled (${if (encrypt) "AES encrypted" else "plain"}, ${ttlDays}d TTL)."
            } else {
                "Long-term memory paused (session RAM only)."
            }
        }
    }

    fun updateMemorySearchQuery(query: String) {
        _memorySearchQuery.value = query
    }

    fun saveLongTermMemory(
        category: String,
        title: String,
        content: String,
        pinned: Boolean = false
    ) {
        if (title.isBlank() || content.isBlank()) return
        viewModelScope.launch {
            if (!agentManager.securityManager.validateMemoryCandidate("user", content)) {
                _statusBanner.value = "Blocked by Privacy Guard: sensitive credentials or OTPs cannot be stored."
                return@launch
            }
            val saved = memoryManager.saveMemory(
                category = category.ifBlank { "KNOWLEDGE" },
                title = title,
                content = content,
                source = "user",
                pinned = pinned
            )
            _statusBanner.value = if (saved) {
                if (settings.value.longTermMemoryEnabled) {
                    "Saved to encrypted long-term memory."
                } else {
                    "Saved to temporary session memory."
                }
            } else {
                "Blocked by Privacy Guard."
            }
        }
    }

    fun togglePinMemory(id: String) {
        viewModelScope.launch { memoryManager.togglePinMemory(id) }
    }

    fun forgetMemoriesByQuery(query: String) {
        if (query.isBlank()) return
        viewModelScope.launch {
            val count = memoryManager.forgetMatching(query)
            _statusBanner.value = if (count > 0) {
                "Forgot $count memory item(s) matching '$query'."
            } else {
                "No memory items matched '$query'."
            }
        }
    }

    fun clearAllPersistedAndSessionMemories() {
        viewModelScope.launch {
            memoryManager.clearAllMemories()
            agentManager.contextManager.clearTemporaryContext()
            _statusBanner.value = "All session & long-term memories wiped."
        }
    }

    fun exportMemoriesJson(onReady: (String) -> Unit) {
        viewModelScope.launch {
            val json = withContext(Dispatchers.IO) { memoryManager.exportMemoriesJson() }
            _statusBanner.value = "Memories exported as JSON (${memories.value.size} item(s))."
            onReady(json)
        }
    }

    fun runResearch(query: String, mode: ResearchMode) {
        val clean = query.trim()
        if (clean.isBlank()) return
        viewModelScope.launch {
            val res = agentManager.researchEngine.conductResearch(
                query = clean,
                mode = mode,
                languageHint = settings.value.language
            )
            res.onFailure {
                _statusBanner.value = it.message ?: "Research failed."
            }
        }
    }

    fun deleteResearchReport(id: String) {
        viewModelScope.launch { agentManager.researchEngine.deleteReport(id) }
    }

    fun submitFeedbackRating(positive: Boolean, topic: String) {
        viewModelScope.launch {
            agentManager.feedbackLearningManager.recordUserRating(
                positive = positive,
                topicOrTool = topic.ifBlank { "conversation" },
                note = if (positive) "User marked helpful" else "User marked needs improvement"
            )
            _statusBanner.value = if (positive) "Feedback noted — thank you!" else "Noted — ULTRA AI will adapt."
        }
    }

    fun runRetentionPurge() {
        viewModelScope.launch {
            val purged = agentManager.securityManager.enforceRetentionPolicies()
            _statusBanner.value = "Security retention check complete ($purged expired record(s) cleaned)."
        }
    }

    fun openSystemSettings(action: String) {
        appController.openSettingsAction(action)
    }

    fun refreshLocalAiCapabilities() {
        _deviceCapabilities.value = capabilityDetector.detect()
        localModelManager.refreshInstalledModels()
    }

    fun toggleBrainEngine(engineId: BrainEngineId, enabled: Boolean) {
        viewModelScope.launch {
            settingsRepository.updateSettings { s ->
                when (engineId) {
                    BrainEngineId.LOCAL_AI -> s.copy(localAiEnabled = enabled)
                    BrainEngineId.WORKERS_AI -> s.copy(workersAiEnabled = enabled)
                    BrainEngineId.OLLAMA -> s.copy(ollamaEnabled = enabled)
                    BrainEngineId.GEMINI -> s.copy(geminiEnabled = enabled)
                    BrainEngineId.OPENAI -> s.copy(openaiEnabled = enabled)
                    BrainEngineId.RULE_FALLBACK -> s.copy(ruleFallbackEnabled = enabled)
                }
            }
        }
    }

    fun updateAutoFallback(enabled: Boolean) {
        viewModelScope.launch {
            settingsRepository.updateSettings { it.copy(autoFallbackEnabled = enabled) }
        }
    }

    fun moveBrainPriority(engineId: BrainEngineId, delta: Int) {
        viewModelScope.launch {
            settingsRepository.updateSettings { s ->
                val list = UltraSettings.normalizePriorityOrder(s.enginePriorityOrder).toMutableList()
                val idx = list.indexOf(engineId.id)
                val targetIdx = idx + delta
                if (idx >= 0 && targetIdx in list.indices) {
                    val moved = list.removeAt(idx)
                    list.add(targetIdx, moved)
                }
                s.copy(enginePriorityOrder = list)
            }
        }
    }

    fun applyPriorityPreset(preset: List<String>, label: String) {
        viewModelScope.launch {
            settingsRepository.updateSettings {
                it.copy(enginePriorityOrder = UltraSettings.normalizePriorityOrder(preset))
            }
            _statusBanner.value = "Applied $label routing preset."
        }
    }

    fun updateWorkersAiModel(model: String) {
        val clean = model.trim().ifBlank { UltraSettings.DEFAULT_WORKERS_AI_MODEL }
        viewModelScope.launch {
            settingsRepository.updateSettings { it.copy(workersAiModel = clean) }
            _statusBanner.value = "Workers AI model set to $clean."
        }
    }

    fun updateOllamaConfig(endpoint: String, model: String, token: String) {
        val normalizedEndpoint = UltraSettings.normalizeOpenAiCompatibleEndpoint(endpoint)
        val cleanModel = model.trim().ifBlank { "llama3.2:3b" }
        val cleanToken = UltraSettings.sanitizeOptionalApiToken(token)
        viewModelScope.launch {
            settingsRepository.updateSettings {
                it.copy(
                    ollamaEndpoint = normalizedEndpoint,
                    ollamaModel = cleanModel,
                    ollamaAuthToken = cleanToken
                )
            }
            _statusBanner.value = "Endpoint saved ($cleanModel)."
        }
    }

    fun applyModalDeepSeekPreset() {
        viewModelScope.launch {
            settingsRepository.updateSettings {
                it.copy(
                    ollamaEnabled = true,
                    ollamaEndpoint = UltraSettings.DEFAULT_MODAL_DEEPSEEK_ENDPOINT,
                    ollamaModel = UltraSettings.DEFAULT_MODAL_DEEPSEEK_MODEL
                )
            }
            _statusBanner.value = "Configured Modal DeepSeek v4.1 Flash preset."
        }
    }

    fun discoverOllamaModels(endpoint: String, token: String) {
        viewModelScope.launch {
            val res = ollamaClient.fetchAvailableModels(endpoint, token)
            res.fold(
                onSuccess = { models ->
                    _discoveredOllamaModels.value = models
                    _statusBanner.value = if (models.isEmpty()) {
                        "Connected, but endpoint returned 0 models."
                    } else {
                        "Discovered ${models.size} model(s): ${models.take(3).joinToString()}"
                    }
                },
                onFailure = { err ->
                    _statusBanner.value = err.message ?: "Unable to discover models."
                }
            )
        }
    }

    fun selectLocalModel(modelId: String) {
        viewModelScope.launch {
            settingsRepository.updateSettings { it.copy(selectedLocalModelId = modelId) }
            _statusBanner.value = "Selected local model: $modelId."
        }
    }

    fun updateLocalAutoUnloadMinutes(minutes: Int) {
        viewModelScope.launch {
            settingsRepository.updateSettings { it.copy(localModelAutoUnloadMinutes = minutes.coerceIn(1, 60)) }
        }
    }

    fun downloadLocalModel(modelId: String) {
        viewModelScope.launch {
            val res = modelDownloadManager.downloadModel(modelId)
            res.fold(
                onSuccess = { installed ->
                    settingsRepository.updateSettings { it.copy(selectedLocalModelId = installed.spec.id) }
                    _statusBanner.value = "${installed.spec.displayName} verified & ready."
                },
                onFailure = { err ->
                    if (err !is CancellationException) {
                        _statusBanner.value = err.message ?: "Model download failed."
                    }
                }
            )
        }
    }

    fun cancelLocalModelDownload() {
        modelDownloadManager.cancelDownload()
        _statusBanner.value = "Model download cancelled."
    }

    fun verifyLocalModel(modelId: String) {
        viewModelScope.launch {
            val res = localModelManager.verifyModelIntegrity(modelId, deleteIfCorrupted = true)
            _statusBanner.value = if (res.valid) {
                "Verified $modelId (SHA-256 & GGUF header valid)."
            } else {
                "Verification failed for $modelId: ${res.reason}"
            }
        }
    }

    fun deleteLocalModel(modelId: String) {
        viewModelScope.launch {
            if (loadedLocalModelId.value == modelId) {
                localInferenceEngine.unloadModel()
            }
            localModelManager.deleteModel(modelId)
            _statusBanner.value = "Removed local model $modelId."
        }
    }

    fun unloadLocalModel() {
        viewModelScope.launch {
            localInferenceEngine.unloadModel()
            _statusBanner.value = "Unloaded local model from RAM."
        }
    }

    fun testAllBrainConnections() {
        if (_isTestingConnections.value) return
        viewModelScope.launch {
            _isTestingConnections.value = true
            try {
                val results = ultraBrainRouter.testAllConnections()
                _connectionTestResults.value = results
                val readyCount = results.count { it.success }
                _statusBanner.value = "Tested ${results.size} engine(s): $readyCount ready for inference."
            } finally {
                _isTestingConnections.value = false
            }
        }
    }

    fun clearTemporaryProviderErrors() {
        healthManager.clearTemporaryErrors()
        _connectionTestResults.value = emptyList()
        agentManager.modelRouter.clearTransientDiagnostic()
        _statusBanner.value = "Cleared temporary provider cooldowns & errors."
    }

    fun runEvolutionCycleNow(proposeDraftPr: Boolean = false) {
        viewModelScope.launch {
            val result = evolutionManager.runEvolutionCycle(
                proposeDraftPr = proposeDraftPr,
                respectPowerGuards = false
            )
            _statusBanner.value = result.lastMessage
        }
    }

    fun pauseEvolutionCycle() {
        evolutionManager.pauseCycle()
        _statusBanner.value = "Autonomous evolution paused — checkpoint saved."
    }

    fun resumeEvolutionCycle() {
        viewModelScope.launch {
            val result = evolutionManager.runEvolutionCycle(
                proposeDraftPr = false,
                respectPowerGuards = true
            )
            _statusBanner.value = result.lastMessage
        }
    }

    fun cancelEvolutionCycle() {
        evolutionManager.cancelCycle()
        _statusBanner.value = "Autonomous evolution stopped."
    }

    fun refreshGitHubStatus() {
        viewModelScope.launch {
            val status = evolutionManager.refreshGitHubStatus()
            _statusBanner.value = status.message
        }
    }

    fun proposeDraftPrForDiscovery(insight: DiscoveryInsight) {
        viewModelScope.launch {
            val res = evolutionManager.proposeInsightAsDraftPr(insight)
            _statusBanner.value = res.message
            if (res.ok) {
                evolutionManager.refreshGitHubStatus()
            }
        }
    }

    fun saveRuntimeGitHubToken(token: String) {
        evolutionManager.saveRuntimeGitHubToken(token)
        refreshGitHubStatus()
        _statusBanner.value = "Encrypted GitHub PAT saved locally on device."
    }

    fun clearRuntimeGitHubToken() {
        evolutionManager.clearRuntimeGitHubToken()
        refreshGitHubStatus()
        _statusBanner.value = "Cleared local GitHub PAT."
    }

    fun updateVoiceGreetingEnabled(enabled: Boolean) {
        viewModelScope.launch {
            settingsRepository.updateSettings { it.copy(voiceGreetingEnabled = enabled) }
        }
    }

    fun updateEvolutionConfig(enabled: Boolean, wifiOnly: Boolean, minBatteryPct: Int) {
        viewModelScope.launch {
            settingsRepository.updateSettings {
                it.copy(
                    evolutionEnabled = enabled,
                    evolutionWifiOnly = wifiOnly,
                    evolutionMinBatteryPct = minBatteryPct.coerceIn(10, 80)
                )
            }
            if (enabled) {
                EvolutionBackgroundWorker.schedulePeriodic(appContext, wifiOnly)
            }
        }
    }

    fun clearStatusBanner() {
        _statusBanner.value = null
    }
}
