package com.ultra.assistant.ui

import android.content.Context
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.ultra.assistant.automation.RuleManager
import com.ultra.assistant.automation.TaskScheduler
import com.ultra.assistant.awareness.AwarenessSnapshot
import com.ultra.assistant.brain.AgentExecutionReport
import com.ultra.assistant.brain.AgentHealthStats
import com.ultra.assistant.brain.AgentManager
import com.ultra.assistant.brain.BrainTelemetryState
import com.ultra.assistant.brain.PendingToolConfirmation
import com.ultra.assistant.brain.UiState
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
import com.ultra.assistant.firebase.CloudSyncRepository
import com.ultra.assistant.firebase.SyncedMemory
import com.ultra.assistant.memory.AuditLogEntity
import com.ultra.assistant.memory.AutomationRuleEntity
import com.ultra.assistant.memory.ConversationMessageEntity
import com.ultra.assistant.memory.ConversationSessionEntity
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
    private val networkMonitor: NetworkMonitor = NetworkMonitor(appContext)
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

    val registeredTools: List<UltraTool> = agentManager.toolRegistry.allTools()

    init {
        refreshSystemState()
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

    fun clearStatusBanner() {
        _statusBanner.value = null
    }
}
