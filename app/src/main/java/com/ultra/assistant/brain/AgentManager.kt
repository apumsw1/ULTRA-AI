package com.ultra.assistant.brain

import android.content.Context
import com.ultra.assistant.awareness.AwarenessEngine
import com.ultra.assistant.control.ScreenController
import com.ultra.assistant.data.AiOperatingMode
import com.ultra.assistant.data.LocalSettingsRepository
import com.ultra.assistant.data.NetworkMonitor
import com.ultra.assistant.memory.MemoryManager
import com.ultra.assistant.research.ResearchEngine
import com.ultra.assistant.security.SecurityManager
import com.ultra.assistant.tools.PermissionRequirement
import com.ultra.assistant.tools.TaskExecutor
import com.ultra.assistant.tools.ToolExecutionResult
import com.ultra.assistant.tools.ToolRegistry
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first

class AgentManager(
    context: Context,
    val memoryManager: MemoryManager = MemoryManager(context),
    val settingsRepository: LocalSettingsRepository = LocalSettingsRepository(context),
    val networkMonitor: NetworkMonitor = NetworkMonitor(context),
    val researchEngine: ResearchEngine = ResearchEngine(context, settingsRepository, networkMonitor),
    val awarenessEngine: AwarenessEngine = AwarenessEngine(context, networkMonitor),
    val securityManager: SecurityManager = SecurityManager(context, settingsRepository, memoryManager),
    val feedbackLearningManager: FeedbackLearningManager = FeedbackLearningManager(context),
    val agentOrchestrator: AgentOrchestrator = AgentOrchestrator(),
    val modelRouter: ModelRouter = com.ultra.assistant.UltraRuntime.modelRouter(context),
    val brainEngine: AIEngine = com.ultra.assistant.UltraRuntime.ultraBrainRouter(context)
) {
    private val appContext = context.applicationContext
    val toolRegistry = ToolRegistry(appContext, memoryManager, settingsRepository, researchEngine)
    private val taskExecutor = TaskExecutor(toolRegistry, memoryManager, settingsRepository)
    private val screenController = ScreenController(appContext)
    private val intentEngine = IntentEngine()
    val contextManager = ContextManager(memoryManager)
    private val reasoningEngine = ReasoningEngine(appContext, brainEngine, settingsRepository, networkMonitor, memoryManager)
    private val taskPlanner = TaskPlanner(toolRegistry)
    private val resultVerifier = ResultVerifier()

    private val _latestReport = MutableStateFlow<AgentExecutionReport?>(null)
    val latestReportFlow: StateFlow<AgentExecutionReport?> = _latestReport.asStateFlow()

    private val _pendingConfirmation = MutableStateFlow<PendingToolConfirmation?>(null)
    val pendingConfirmationFlow: StateFlow<PendingToolConfirmation?> = _pendingConfirmation.asStateFlow()

    private val _streamingReply = MutableStateFlow("")
    val streamingReplyFlow: StateFlow<String> = _streamingReply.asStateFlow()

    private val _isStreaming = MutableStateFlow(false)
    val isStreamingFlow: StateFlow<Boolean> = _isStreaming.asStateFlow()

    private val _liveStatus = MutableStateFlow("")
    val liveStatusFlow: StateFlow<String> = _liveStatus.asStateFlow()

    private val _voicePhase = MutableStateFlow("IDLE")
    val voicePhaseFlow: StateFlow<String> = _voicePhase.asStateFlow()

    @Volatile
    private var stopRequested: Boolean = false

    fun requestStop() {
        stopRequested = true
        _isStreaming.value = false
        _streamingReply.value = ""
        _pendingConfirmation.value = null
        _voicePhase.value = "IDLE"
        _liveStatus.value = "Stopped"
    }

    fun clearTemporaryContext() {
        requestStop()
        contextManager.clearTemporaryContext()
        _latestReport.value = null
        modelRouter.clearTransientDiagnostic()
    }

    suspend fun handleUserCommand(rawInput: String): AgentExecutionReport {
        val sanitizedRaw = securityManager.sanitizeUserInput(rawInput)
        val input = IntentEngine.normalizeSpeechTranscript(sanitizedRaw)
        val traces = mutableListOf<AgentStepTrace>()
        _streamingReply.value = ""
        _liveStatus.value = "Analyzing intent..."
        stopRequested = false

        try {
            // Immediate Stop command in English / Bengali / Hindi
            if (IntentEngine.isStopCommand(input)) {
                requestStop()
                val lang = IntentEngine.detectLanguage(input)
                val stopReply = when (lang) {
                    "bn" -> "ঠিক আছে, থেমে গেলাম।"
                    "hi" -> "ठीक है, मैंने रोक दिया है।"
                    else -> "Stopped as requested."
                }
                val report = AgentExecutionReport(
                    userInput = input,
                    providerUsed = "Local Stop Control",
                    finalReply = stopReply,
                    steps = listOf(AgentStepTrace(1, "VERIFY", "User triggered stop command")),
                    toolResults = emptyList(),
                    activeAgentName = AgentRole.VOICE.displayName
                )
                _latestReport.value = report
                agentOrchestrator.finishTurn("Stopped by user")
                return report
            }

            // Persist ONLY user's given name if explicitly introduced
            IntentEngine.extractUserNameDeclaration(input)?.let { declaredName ->
                settingsRepository.updateUserDisplayName(declaredName)
            }
            // Handle active music follow-up slot if waiting
            if (contextManager.followUpSlot is FollowUpSlot.MusicLanguage) {
                contextManager.followUpSlot = FollowUpSlot.None
                val lang = when {
                    input.contains("বাংলা", true) || input.contains("bangla", true) || input.contains("bengali", true) -> "Bengali"
                    input.contains("হিন্দি", true) || input.contains("hindi", true) || input.contains("हिंदी", true) -> "Hindi"
                    input.contains("english", true) || input.contains("ইংরেজি", true) || input.contains("ইংলিশ", true) -> "English"
                    else -> ""
                }
                if (lang.isNotBlank()) {
                    _liveStatus.value = "Opening YouTube Music ($lang)..."
                    val res = taskExecutor.executeTool("search_web", mapOf("query" to "$lang songs", "platform" to "youtube_music"))
                    traces += AgentStepTrace(1, "TOOL", res.summary, res.success)
                    contextManager.recordExchange(input, res.summary, "en")
                    feedbackLearningManager.recordOutcome("search_web", AgentRole.ANDROID_CONTROL, IntentCategory.MUSIC_SEARCH, res.success, res.summary)
                    val report = AgentExecutionReport(
                        userInput = input,
                        providerUsed = "Local Music Router",
                        finalReply = res.summary,
                        steps = traces,
                        toolResults = listOf(res),
                        thoughtSummary = "Resolved music language follow-up slot to $lang.",
                        activeAgentName = AgentRole.ANDROID_CONTROL.displayName
                    )
                    _latestReport.value = report
                    return report
                }
            }

            val intent = intentEngine.classify(input)
            val awareness = awarenessEngine.refresh()
            val settingsSnapshot = settingsRepository.settingsFlow.first()
            val primaryAgent = agentOrchestrator.selectPrimaryAgent(intent, input)
            val emotionalTone = PersonalityEngine.detectEmotionalTone(input)
            val personalityDirective = PersonalityEngine.buildPersonalityDirective(
                assistantName = settingsSnapshot.assistantName,
                personality = settingsSnapshot.personalityMode,
                userInput = input,
                languageSetting = settingsSnapshot.language
            )
            val matchedMemories = memoryManager.searchMemories(input, 6)
            val pipelineSteps = ThinkingEngine.buildInitialPipeline(
                intent = intent,
                primaryAgent = primaryAgent,
                memoryMatchCount = matchedMemories.size,
                awareness = awareness,
                isCompound = IntentEngine.isCompoundAction(input)
            )
            agentOrchestrator.startTurn(
                task = input,
                primaryAgent = primaryAgent,
                detectedLanguage = intent.detectedLanguage,
                tone = emotionalTone,
                steps = pipelineSteps
            )
            traces += AgentStepTrace(1, "INTENT", "Classified as ${intent.category.name} -> ${primaryAgent.displayName} (lang=${intent.detectedLanguage}, tone=${emotionalTone.label})")

            if (intent.category == IntentCategory.MUSIC_SEARCH && !IntentEngine.isCompoundAction(input)) {
                val lower = input.lowercase()
                val explicitLang = when {
                    lower.contains("বাংলা") || lower.contains("bangla") || lower.contains("bengali") -> "Bengali songs"
                    lower.contains("হিন্দি") || lower.contains("hindi") || lower.contains("हिंदी") -> "Hindi songs"
                    lower.contains("english") || lower.contains("ইংলিশ") || lower.contains("ইংরেজি") -> "English songs"
                    else -> null
                }
                if (explicitLang == null) {
                    contextManager.followUpSlot = FollowUpSlot.MusicLanguage
                    val prompt = "What kind of songs would you like: Bengali, Hindi, or English?"
                    traces += AgentStepTrace(2, "PLAN", "Waiting for music language follow-up")
                    contextManager.recordExchange(input, prompt, intent.detectedLanguage)
                    val report = AgentExecutionReport(input, "Context Follow-Up", prompt, traces, emptyList(), activeAgentName = primaryAgent.displayName)
                    _latestReport.value = report
                    return report
                } else {
                    val res = taskExecutor.executeTool("search_web", mapOf("query" to explicitLang, "platform" to "youtube_music"))
                    traces += AgentStepTrace(2, "TOOL", res.summary, res.success)
                    contextManager.recordExchange(input, res.summary, intent.detectedLanguage)
                    feedbackLearningManager.recordOutcome("search_web", AgentRole.ANDROID_CONTROL, intent.category, res.success, res.summary)
                    val report = AgentExecutionReport(input, "Local Music Router", res.summary, traces, listOf(res), activeAgentName = primaryAgent.displayName)
                    _latestReport.value = report
                    return report
                }
            }

            val history = contextManager.getRecentHistoryPairs(12)
            val memories = contextManager.buildMemorySummary(queryHint = input)
            val effectiveOffline = reasoningEngine.isEffectiveOffline()

            // Stream analytical ChatGPT-style conversation directly ONLY when pure Gemini streaming is active and not an action/tool request
            var streamedFailureError: String? = null
            val useDirectStreaming = when (brainEngine) {
                is UltraBrainRouter -> brainEngine.isDirectStreamingPreferred(settingsSnapshot, !effectiveOffline)
                else -> !effectiveOffline
            }
            if (intent.category == IntentCategory.CONVERSATION &&
                !effectiveOffline &&
                useDirectStreaming &&
                !looksLikeActionRequest(input)
            ) {
                _liveStatus.value = "✦ Thinking (${primaryAgent.displayName})..."
                when (val outcome = tryStreamConversation(
                    input = input,
                    history = history,
                    memories = memories,
                    userDisplayName = settingsSnapshot.userDisplayName,
                    langSetting = settingsSnapshot.language,
                    personalityDirective = personalityDirective,
                    awarenessSummary = awareness.toCompactPromptSummary()
                )) {
                    is StreamOutcome.Success -> {
                        val streamed = outcome.result
                        traces += AgentStepTrace(2, "PLAN", streamed.thoughtSummary.ifBlank { "Streamed conversational reasoning" })
                        memoryManager.recordConversationTurn("user", input, intent.detectedLanguage)
                        memoryManager.recordConversationTurn(
                            role = "assistant",
                            content = streamed.reply,
                            languageTag = intent.detectedLanguage,
                            providerLabel = streamed.provider,
                            thoughtSummary = streamed.thoughtSummary
                        )
                        contextManager.lastTopic = input.take(80)
                        agentOrchestrator.updateActiveBrainEngine(streamed.provider)
                        agentOrchestrator.updateThinkingSteps(ThinkingEngine.markVerified(pipelineSteps, true), "Optimal")
                        feedbackLearningManager.recordOutcome("conversation", primaryAgent, intent.category, true, "Streamed reply")
                        val report = AgentExecutionReport(
                            userInput = input,
                            providerUsed = streamed.provider,
                            finalReply = streamed.reply,
                            steps = traces,
                            toolResults = emptyList(),
                            thoughtSummary = streamed.thoughtSummary,
                            activeAgentName = primaryAgent.displayName
                        )
                        _latestReport.value = report
                        return report
                    }
                    is StreamOutcome.Failed -> {
                        streamedFailureError = outcome.reason
                        traces += AgentStepTrace(2, "PLAN", "Online stream failed: ${outcome.reason}", success = false)
                    }
                }
            }

            // Keep temporary conversation context across Online <-> Offline fallback seamlessly
            _voicePhase.value = "THINKING"
            _liveStatus.value = "✦ Thinking & Planning..."
            val toolCatalogJson = toolRegistry.schemaSummaryForPrompt()
            val (providerUsed, initialDecision) = reasoningEngine.decide(
                userInput = input,
                intent = intent,
                history = history,
                memorySummary = memories,
                toolCatalogJson = toolCatalogJson,
                skipRemoteAi = if (brainEngine is UltraBrainRouter) false else streamedFailureError != null,
                priorOnlineError = streamedFailureError,
                personalityDirective = personalityDirective,
                awarenessSummary = awareness.toCompactPromptSummary()
            )
            agentOrchestrator.updateActiveBrainEngine(providerUsed)
            val accumulatedThoughts = mutableListOf<String>()
            if (initialDecision.thoughtSummary.isNotBlank()) {
                accumulatedThoughts += initialDecision.thoughtSummary
            }
            traces += AgentStepTrace(2, "PLAN", initialDecision.thoughtSummary.ifBlank { "Planned ${initialDecision.plannedTools.size} tool(s) via $providerUsed" })

            val results = mutableListOf<ToolExecutionResult>()
            val completedStepNotes = mutableListOf<String>()
            var latestReply = initialDecision.directReply
            var awaitingConfirmation = false
            var nextNeeded = initialDecision.nextActionNeeded ||
                (IntentEngine.isCompoundAction(input) && initialDecision.plannedTools.any {
                    it.toolId == "open_app" || it.toolId == "open_device_settings" || it.toolId == "manage_email"
                })

            // Cycle 0: Execute initial plan
            val initialPlan = taskPlanner.buildPlan(initialDecision)
            if (initialPlan.isNotEmpty()) {
                _voicePhase.value = "EXECUTING_ACTION"
                agentOrchestrator.updateLivingState(com.ultra.assistant.evolution.LivingAgentState.EXECUTING)
            }
            for (call in initialPlan) {
                if (stopRequested) break
                _liveStatus.value = "⚡ ${call.toolId.replace('_', ' ')}..."
                val res = taskExecutor.executeTool(call.toolId, call.args, userConfirmed = false)
                results += res
                feedbackLearningManager.recordOutcome(call.toolId, primaryAgent, intent.category, res.success, res.summary)
                completedStepNotes += "${call.toolId}(${call.args.values.joinToString(", ")}) -> ${res.summary}"
                traces += AgentStepTrace(traces.size + 1, "TOOL", "${call.toolId}: ${res.summary}", res.success)
                if (res.requiresConfirmation) {
                    agentOrchestrator.recordHandoff(primaryAgent, AgentRole.SECURITY, "Confirmation required for ${call.toolId}")
                    _pendingConfirmation.value = PendingToolConfirmation(
                        toolCall = call,
                        promptMessage = "Confirm ${call.toolId.replace('_', ' ')}: ${call.args.entries.joinToString { "${it.key}=${it.value}" }}",
                        originalUserRequest = input
                    )
                    awaitingConfirmation = true
                    break
                }
                if (res.success && call.toolId == "open_app") {
                    contextManager.lastActiveApp = call.args["appName"]?.take(60)
                }
                if (!res.success && call.toolId == "open_app") {
                    nextNeeded = false
                }
            }

            // Autonomous Observe -> Think -> Act loop for multi-step in-app control (up to 5 follow-up cycles)
            var extraMissingPerm: PermissionRequirement? = null
            if (nextNeeded && !awaitingConfirmation && !stopRequested && results.any { it.success }) {
                val initialDelay = if (initialPlan.any { it.toolId == "open_app" || it.toolId == "open_device_settings" }) 950L else 500L
                delay(initialDelay)

                for (cycle in 1..5) {
                    if (stopRequested) break
                    if (!screenController.isReady()) {
                        extraMissingPerm = PermissionRequirement.ACCESSIBILITY
                        traces += AgentStepTrace(
                            traces.size + 1,
                            "VERIFY",
                            "Accessibility Service needed to inspect and control inside the opened app.",
                            success = false
                        )
                        latestReply = "${results.lastOrNull()?.summary.orEmpty()} Enable ULTRA AI Accessibility Service so I can operate inside the app automatically.".trim()
                        break
                    }
                    _liveStatus.value = "👁 Observing screen (Step ${cycle + 1})..."
                    val screenDesc = screenController.describeScreenConcise().getOrElse { "Unavailable" }
                    _liveStatus.value = "✦ Planning Step ${cycle + 1}..."
                    val stepResult = reasoningEngine.planFollowUpStep(
                        goal = input,
                        completedSteps = completedStepNotes,
                        screenContext = screenDesc,
                        toolCatalogJson = toolCatalogJson
                    )
                    val (_, nextDecision) = stepResult.getOrElse { err ->
                        traces += AgentStepTrace(traces.size + 1, "VERIFY", "Stopped autonomous loop: ${err.message}", false)
                        break
                    }
                    if (nextDecision.thoughtSummary.isNotBlank()) {
                        accumulatedThoughts += "Step ${cycle + 1}: ${nextDecision.thoughtSummary}"
                    }
                    if (nextDecision.plannedTools.isEmpty()) {
                        if (nextDecision.directReply.isNotBlank()) {
                            latestReply = nextDecision.directReply
                        }
                        break
                    }
                    val followPlan = taskPlanner.buildPlan(nextDecision)
                    var anyUiAction = false
                    for (call in followPlan) {
                        if (stopRequested) break
                        _liveStatus.value = "⚡ Step ${cycle + 1}: ${call.toolId.replace('_', ' ')}..."
                        val res = taskExecutor.executeTool(call.toolId, call.args, userConfirmed = false)
                        results += res
                        completedStepNotes += "${call.toolId}(${call.args.values.joinToString(", ")}) -> ${res.summary}"
                        traces += AgentStepTrace(traces.size + 1, "TOOL", "${call.toolId}: ${res.summary}", res.success)
                        if (call.toolId in setOf("click_ui_element", "type_text", "scroll_screen", "press_back", "open_app")) {
                            anyUiAction = true
                        }
                        if (res.requiresConfirmation) {
                            _pendingConfirmation.value = PendingToolConfirmation(
                                toolCall = call,
                                promptMessage = "Confirm ${call.toolId.replace('_', ' ')}: ${call.args.entries.joinToString { "${it.key}=${it.value}" }}",
                                originalUserRequest = input
                            )
                            awaitingConfirmation = true
                            break
                        }
                    }
                    if (nextDecision.directReply.isNotBlank()) {
                        latestReply = nextDecision.directReply
                    }
                    if (awaitingConfirmation || !nextDecision.nextActionNeeded || !anyUiAction) {
                        break
                    }
                    delay(550L)
                }
            }

            if (stopRequested) {
                traces += AgentStepTrace(traces.size + 1, "VERIFY", "Execution interrupted by user.", false)
                latestReply = "Stopped as requested."
            }

            _voicePhase.value = "VERIFYING"
            val verification = resultVerifier.verify(latestReply, results)
            val missingPerm = extraMissingPerm ?: verification.missingPermission
            val finalReply = if (extraMissingPerm != null && !verification.userReply.contains("Accessibility", ignoreCase = true)) {
                latestReply
            } else {
                verification.userReply
            }
            traces += AgentStepTrace(
                traces.size + 1,
                "VERIFY",
                if (verification.allSucceeded && extraMissingPerm == null) "Verified all steps" else "Completed with follow-up note",
                verification.allSucceeded && extraMissingPerm == null
            )

            val combinedThought = accumulatedThoughts.distinct().joinToString("\n")
            memoryManager.recordConversationTurn("user", input, intent.detectedLanguage)
            memoryManager.recordConversationTurn(
                role = "assistant",
                content = finalReply,
                languageTag = intent.detectedLanguage,
                providerLabel = providerUsed,
                thoughtSummary = combinedThought
            )
            contextManager.lastTopic = input.take(80)
            agentOrchestrator.updateThinkingSteps(
                ThinkingEngine.markVerified(pipelineSteps, verification.allSucceeded && extraMissingPerm == null),
                if (verification.allSucceeded) "Optimal" else "Needs Attention"
            )
            if (results.isEmpty()) {
                feedbackLearningManager.recordOutcome("reasoning", primaryAgent, intent.category, verification.allSucceeded, finalReply.take(80))
            }
            val voiceChanged = results.any { it.toolId == "configure_assistant_voice" && it.success }

            val report = AgentExecutionReport(
                userInput = input,
                providerUsed = providerUsed,
                finalReply = finalReply,
                steps = traces,
                toolResults = results,
                missingPermission = missingPerm,
                thoughtSummary = combinedThought,
                activeAgentName = primaryAgent.displayName,
                voiceConfigChanged = voiceChanged
            )
            _latestReport.value = report
            return report
        } finally {
            _voicePhase.value = "IDLE"
            _liveStatus.value = ""
            agentOrchestrator.finishTurn()
        }
    }

    private data class StreamResult(
        val provider: String,
        val reply: String,
        val thoughtSummary: String
    )

    private sealed interface StreamOutcome {
        data class Success(val result: StreamResult) : StreamOutcome
        data class Failed(val reason: String) : StreamOutcome
    }

    private suspend fun tryStreamConversation(
        input: String,
        history: List<Pair<String, String>>,
        memories: String,
        userDisplayName: String,
        langSetting: String,
        personalityDirective: String,
        awarenessSummary: String
    ): StreamOutcome {
        val langLabel = if (langSetting.equals("Auto", ignoreCase = true) || langSetting.startsWith("Auto", ignoreCase = true)) {
            "Auto (Full Mix: reply in the exact language or mixed Bn/Hi/En code-switching used by the user)"
        } else {
            langSetting
        }
        val contextualPrompt = buildString {
            if (personalityDirective.isNotBlank()) {
                append(personalityDirective).append("\n")
            }
            if (userDisplayName.isNotBlank()) {
                append("User's given name: $userDisplayName\n")
            }
            if (awarenessSummary.isNotBlank()) {
                append("Device Awareness: $awarenessSummary\n")
            }
            if (memories != "None") {
                append("Relevant user & session memory:\n")
                append(memories)
                append("\n\n")
            }
            append(input)
        }
        return try {
            _isStreaming.value = true
            var rawBuffer = ""
            brainEngine.streamConversation(contextualPrompt, history, langLabel).collect { partial ->
                rawBuffer = partial
                val parsed = extractThoughtAndReply(partial)
                if (parsed.second.isNotBlank()) {
                    _streamingReply.value = parsed.second
                } else if (parsed.first.isNotBlank()) {
                    _liveStatus.value = "✦ Thinking: ${parsed.first.take(72)}..."
                }
            }
            _isStreaming.value = false
            _streamingReply.value = ""
            val (thought, visibleReply) = extractThoughtAndReply(rawBuffer)
            if (visibleReply.isBlank()) {
                StreamOutcome.Failed("Empty AI response")
            } else {
                val activeLabel = com.ultra.assistant.UltraRuntime.providerHealthManager()
                    .activeEngine.value?.displayName ?: modelRouter.lastStreamProviderFlow.value
                StreamOutcome.Success(StreamResult(activeLabel, visibleReply, thought))
            }
        } catch (e: CancellationException) {
            _isStreaming.value = false
            _streamingReply.value = ""
            throw e
        } catch (e: Exception) {
            _isStreaming.value = false
            _streamingReply.value = ""
            StreamOutcome.Failed(e.localizedMessage ?: "Online request failed")
        }
    }

    private fun extractThoughtAndReply(raw: String): Pair<String, String> {
        val startTag = "<thought>"
        val endTag = "</thought>"
        val startIdx = raw.indexOf(startTag, ignoreCase = true)
        if (startIdx == -1) {
            return "" to raw.trim()
        }
        val endIdx = raw.indexOf(endTag, startIdx + startTag.length, ignoreCase = true)
        return if (endIdx == -1) {
            val thinkingInProgress = raw.substring(startIdx + startTag.length).trim()
            thinkingInProgress to ""
        } else {
            val thought = raw.substring(startIdx + startTag.length, endIdx).trim()
            val reply = raw.substring(endIdx + endTag.length).trim()
            thought to reply
        }
    }

    private fun looksLikeActionRequest(input: String): Boolean {
        val lower = input.lowercase().trim()
        if (IntentEngine.isVoiceOrPersonalityConfig(lower) ||
            IntentEngine.isDeepResearchRequest(lower) ||
            IntentEngine.isMemoryForgetRequest(lower)
        ) {
            return true
        }
        if (IntentEngine.isAnalyticalOrInformationalQuestion(lower)) {
            return false
        }
        return listOf(
            "open ", "launch ", "youtube", "volume", "mute", "flashlight", "torch",
            "bluetooth", "wifi", "wi-fi", "settings", "call ", "dial ", "sms", "message",
            "remind", "notification", "screen", "click", "tap", "scroll", "swipe", "type ", "lock",
            "search", "battery", "quick settings", "email", "gmail", "read aloud", "next song", "next page",
            "note that", "remember", "memorize", "save my",
            "খোলো", "খুলে", "সার্চ", "কল", "ইমেইল", "স্ক্রল", "পড়", "পড়",
            "खोलो", "सर्च", "कॉल", "ईमेल", "स्क्रॉल", "पढ़"
        ).any { lower.contains(it) } || lower in setOf("next", "next one", "পরেরটা", "अगला")
    }

    suspend fun resolvePendingConfirmation(approved: Boolean): AgentExecutionReport? {
        val pending = _pendingConfirmation.value ?: return null
        _pendingConfirmation.value = null
        if (!approved) {
            memoryManager.recordAuditLog(
                toolId = pending.toolCall.toolId,
                riskLevel = "HIGH",
                status = "DENIED",
                summary = "User declined confirmation for ${pending.toolCall.toolId}.",
                verified = true
            )
            memoryManager.recordConversationTurn("assistant", "Action cancelled as requested.", "en", "Security Gate")
            val report = AgentExecutionReport(
                userInput = pending.originalUserRequest,
                providerUsed = "Security Gate",
                finalReply = "Action cancelled as requested.",
                steps = listOf(AgentStepTrace(1, "VERIFY", "User cancelled sensitive tool execution")),
                toolResults = emptyList()
            )
            _latestReport.value = report
            return report
        }
        val res = taskExecutor.executeTool(pending.toolCall.toolId, pending.toolCall.args, userConfirmed = true)
        memoryManager.recordConversationTurn("assistant", res.summary, "en", "Confirmed Execution")
        val report = AgentExecutionReport(
            userInput = pending.originalUserRequest,
            providerUsed = "Confirmed Execution",
            finalReply = res.summary,
            steps = listOf(AgentStepTrace(1, "TOOL", res.summary, res.success)),
            toolResults = listOf(res),
            missingPermission = res.missingPermission
        )
        _latestReport.value = report
        return report
    }
}
