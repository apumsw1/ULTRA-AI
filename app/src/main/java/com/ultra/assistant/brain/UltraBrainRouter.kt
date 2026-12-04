package com.ultra.assistant.brain

import com.google.firebase.FirebaseApp
import com.ultra.assistant.data.AiOperatingMode
import com.ultra.assistant.data.AiProviderMode
import com.ultra.assistant.data.LocalSettingsRepository
import com.ultra.assistant.data.NetworkMonitor
import com.ultra.assistant.data.UltraSettings
import com.ultra.assistant.localai.LocalInferenceEngine
import com.ultra.assistant.localai.LocalModelCatalog
import com.ultra.assistant.localai.OllamaClient
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow

data class ProviderConnectionTestResult(
    val engineId: BrainEngineId,
    val success: Boolean,
    val status: ProviderHealthStatus,
    val message: String,
    val latencyMs: Long
)

class UltraBrainRouter(
    private val settingsRepository: LocalSettingsRepository,
    private val modelRouter: ModelRouter,
    private val localInferenceEngine: LocalInferenceEngine,
    private val ollamaClient: OllamaClient,
    private val healthManager: ProviderHealthManager,
    private val networkMonitor: NetworkMonitor? = null,
    private val ruleFallbackEngine: RuleBasedFallbackEngine? = null,
    private val firebaseGeminiRunner: (suspend (model: String, timeoutMs: Long, prompt: String) -> Pair<String, ReasoningDecision>)? = null
) : AIEngine {

    override suspend fun reasonAndPlan(
        userMessage: String,
        history: List<Pair<String, String>>,
        memoryContext: String,
        toolCatalogJson: String,
        screenContext: String,
        languageLabel: String
    ): Result<Pair<String, ReasoningDecision>> = reasonAndPlanWithContext(
        userMessage = userMessage,
        history = history,
        memoryContext = memoryContext,
        toolCatalogJson = toolCatalogJson,
        screenContext = screenContext,
        languageLabel = languageLabel
    )

    suspend fun reasonAndPlanWithContext(
        userMessage: String,
        history: List<Pair<String, String>>,
        memoryContext: String,
        toolCatalogJson: String,
        screenContext: String,
        languageLabel: String,
        personalityDirective: String = "",
        awarenessContext: String = "",
        intent: IntentAnalysis? = null,
        isCompound: Boolean = IntentEngine.isCompoundAction(userMessage)
    ): Result<Pair<String, ReasoningDecision>> {
        val settings = settingsRepository.settingsFlow.first()
        syncHealthConfig(settings)

        val isOnline = when (settings.operatingMode) {
            AiOperatingMode.OFFLINE -> false
            AiOperatingMode.ONLINE -> true
            AiOperatingMode.AUTO -> networkMonitor?.checkCurrentConnectivity() ?: true
        }

        val orderedEngines = resolveOrderedEngines(settings, isOnline)
        val aiEngines = orderedEngines.filter { it != BrainEngineId.RULE_FALLBACK }
        val allowRuleFallback = BrainEngineId.RULE_FALLBACK in orderedEngines && ruleFallbackEngine != null
        val failureNotes = mutableListOf<String>()

        for (engine in aiEngines) {
            if (healthManager.isInCooldown(engine)) {
                val rec = healthManager.getRecord(engine)
                failureNotes += "${engine.displayName}: cooldown (${rec.cooldownRemainingSec()}s)"
                continue
            }

            val startNs = System.nanoTime()
            try {
                val outcome = runWithBoundedRetry(engine, isOnline) {
                    executeSingleEngine(
                        engine = engine,
                        settings = settings,
                        userMessage = userMessage,
                        history = history,
                        memoryContext = memoryContext,
                        toolCatalogJson = toolCatalogJson,
                        screenContext = screenContext,
                        languageLabel = languageLabel,
                        personalityDirective = personalityDirective,
                        awarenessContext = awarenessContext
                    )
                }
                val latencyMs = ((System.nanoTime() - startNs) / 1_000_000L).coerceAtLeast(1L)
                val modelUsed = resolveModelName(engine, settings)
                healthManager.recordSuccess(engine, modelUsed, latencyMs)
                val fallbackSuffix = if (failureNotes.isNotEmpty()) {
                    " (after fallback from ${failureNotes.first().substringBefore(":")})"
                } else {
                    ""
                }
                healthManager.setActiveEngine(engine, "Active: ${engine.displayName}$fallbackSuffix")
                return Result.success(outcome)
            } catch (ce: CancellationException) {
                if (ce !is TimeoutCancellationException) throw ce
                val timeoutEx = BrainErrorClassifier.classifyThrowable(engine, ce)
                val modelUsed = resolveModelName(engine, settings)
                healthManager.recordFailure(engine, timeoutEx.errorType, timeoutEx.message, modelUsed)
                failureNotes += "${engine.displayName}: ${timeoutEx.message}"
                if (!settings.autoFallbackEnabled) break
            } catch (be: BrainEngineException) {
                val modelUsed = resolveModelName(engine, settings)
                healthManager.recordFailure(engine, be.errorType, be.message, modelUsed)
                failureNotes += "${engine.displayName}: ${be.message}"
                if (!settings.autoFallbackEnabled) break
            } catch (t: Throwable) {
                val classified = BrainErrorClassifier.classifyThrowable(engine, t)
                val modelUsed = resolveModelName(engine, settings)
                healthManager.recordFailure(engine, classified.errorType, classified.message, modelUsed)
                failureNotes += "${engine.displayName}: ${classified.message}"
                if (!settings.autoFallbackEnabled) break
            }
        }

        if (allowRuleFallback && ruleFallbackEngine != null) {
            val resolvedIntent = intent ?: IntentEngine().classify(userMessage)
            val fallbackOutcome = ruleFallbackEngine.evaluate(
                userInput = userMessage,
                intent = resolvedIntent,
                isCompound = isCompound,
                priorErrors = failureNotes,
                languageLabel = languageLabel
            )
            healthManager.setActiveEngine(
                BrainEngineId.RULE_FALLBACK,
                if (failureNotes.isEmpty()) "Active: Rule-Based Fallback"
                else "Fallback: Rule-Based (${failureNotes.first()})"
            )
            return Result.success(fallbackOutcome)
        }

        val combinedError = BrainErrorClassifier.redactSensitive(
            if (failureNotes.isEmpty()) "All enabled AI engines are unavailable or in cooldown."
            else failureNotes.joinToString("; ")
        )
        healthManager.setActiveEngine(null, combinedError)
        return Result.failure(IllegalStateException(combinedError))
    }

    suspend fun planNextInAppStep(
        goal: String,
        completedSteps: List<String>,
        screenContext: String,
        toolCatalogJson: String,
        languageLabel: String
    ): Result<Pair<String, ReasoningDecision>> {
        val promptMsg = "Continue autonomous task: $goal\nCompleted: ${completedSteps.joinToString("; ")}\nScreen: $screenContext"
        return reasonAndPlanWithContext(
            userMessage = promptMsg,
            history = emptyList(),
            memoryContext = "",
            toolCatalogJson = toolCatalogJson,
            screenContext = screenContext,
            languageLabel = languageLabel,
            isCompound = false
        )
    }

    fun isDirectStreamingPreferred(settings: UltraSettings, isOnline: Boolean): Boolean {
        if (!isOnline || firebaseGeminiRunner != null) return false
        val ordered = resolveOrderedEngines(settings, isOnline)
        val topEngine = ordered.firstOrNull { it != BrainEngineId.RULE_FALLBACK }
        return topEngine == BrainEngineId.GEMINI && !healthManager.isInCooldown(BrainEngineId.GEMINI)
    }

    override fun streamConversation(
        prompt: String,
        history: List<Pair<String, String>>,
        languageLabel: String
    ): Flow<String> = flow {
        val settings = settingsRepository.settingsFlow.first()
        syncHealthConfig(settings)

        val isOnline = when (settings.operatingMode) {
            AiOperatingMode.OFFLINE -> false
            AiOperatingMode.ONLINE -> true
            AiOperatingMode.AUTO -> networkMonitor?.checkCurrentConnectivity() ?: true
        }
        val ordered = resolveOrderedEngines(settings, isOnline)
        val topEngine = ordered.firstOrNull { it != BrainEngineId.RULE_FALLBACK }
        val effectiveModel = settings.geminiModel.ifBlank { settings.aiSpeedProfile.modelId }
        val timeoutMs = when (settings.aiSpeedProfile) {
            com.ultra.assistant.data.AiSpeedProfile.TURBO -> 35_000L
            com.ultra.assistant.data.AiSpeedProfile.BALANCED -> 45_000L
            com.ultra.assistant.data.AiSpeedProfile.DEEP_THINK -> 60_000L
        }

        if (topEngine == BrainEngineId.GEMINI &&
            isOnline &&
            firebaseGeminiRunner == null &&
            !healthManager.isInCooldown(BrainEngineId.GEMINI)
        ) {
            try {
                val startNs = System.nanoTime()
                modelRouter.streamFirebaseGemini(effectiveModel, timeoutMs, prompt, history, languageLabel)
                    .collect { emit(it) }
                val latencyMs = ((System.nanoTime() - startNs) / 1_000_000L).coerceAtLeast(1L)
                healthManager.recordSuccess(BrainEngineId.GEMINI, effectiveModel, latencyMs)
                healthManager.setActiveEngine(BrainEngineId.GEMINI, "Streaming: Google Gemini")
                return@flow
            } catch (ce: CancellationException) {
                if (ce !is TimeoutCancellationException) throw ce
                val ex = BrainErrorClassifier.classifyThrowable(BrainEngineId.GEMINI, ce)
                healthManager.recordFailure(BrainEngineId.GEMINI, ex.errorType, ex.message, effectiveModel)
                if (!settings.autoFallbackEnabled) throw ex
            } catch (t: Throwable) {
                val ex = BrainErrorClassifier.classifyThrowable(BrainEngineId.GEMINI, t)
                healthManager.recordFailure(BrainEngineId.GEMINI, ex.errorType, ex.message, effectiveModel)
                if (!settings.autoFallbackEnabled) throw ex
            }
        }

        val routed = reasonAndPlanWithContext(
            userMessage = prompt,
            history = history,
            memoryContext = "",
            toolCatalogJson = "[]",
            screenContext = "",
            languageLabel = languageLabel,
            isCompound = false
        ).getOrThrow()

        val thought = routed.second.thoughtSummary
        val prefix = if (thought.isNotBlank()) "<thought>$thought</thought>" else ""
        emit(prefix + routed.second.directReply)
    }

    suspend fun testAllConnections(): List<ProviderConnectionTestResult> {
        val settings = settingsRepository.settingsFlow.first()
        syncHealthConfig(settings)
        val isOnline = settings.operatingMode != AiOperatingMode.OFFLINE &&
            (networkMonitor?.checkCurrentConnectivity() ?: true)
        val results = mutableListOf<ProviderConnectionTestResult>()
        val probeTargets = listOf(
            BrainEngineId.LOCAL_AI,
            BrainEngineId.WORKERS_AI,
            BrainEngineId.OLLAMA,
            BrainEngineId.GEMINI,
            BrainEngineId.OPENAI
        )

        for (engine in probeTargets) {
            if (!isEngineEnabled(engine, settings)) {
                healthManager.recordFailure(engine, BrainErrorType.PROVIDER_DISABLED, "Disabled in settings", resolveModelName(engine, settings))
                results += ProviderConnectionTestResult(
                    engineId = engine,
                    success = false,
                    status = ProviderHealthStatus.DISABLED,
                    message = "Disabled in settings",
                    latencyMs = 0L
                )
                continue
            }

            if (engine != BrainEngineId.LOCAL_AI && !isOnline &&
                !(engine == BrainEngineId.OLLAMA && isLoopbackEndpoint(settings.ollamaEndpoint))
            ) {
                val offlineMsg = if (settings.operatingMode == AiOperatingMode.OFFLINE) {
                    "Skipped in Offline Mode"
                } else {
                    "No internet connection"
                }
                healthManager.recordFailure(engine, BrainErrorType.NETWORK_ERROR, offlineMsg, resolveModelName(engine, settings))
                results += ProviderConnectionTestResult(
                    engineId = engine,
                    success = false,
                    status = ProviderHealthStatus.TEMPORARILY_UNAVAILABLE,
                    message = offlineMsg,
                    latencyMs = 0L
                )
                continue
            }

            val startNs = System.nanoTime()
            val outcome = try {
                val (_, decision) = executeSingleEngine(
                    engine = engine,
                    settings = settings,
                    userMessage = "Reply with only OK.",
                    history = emptyList(),
                    memoryContext = "",
                    toolCatalogJson = "[]",
                    screenContext = "",
                    languageLabel = "English",
                    personalityDirective = "",
                    awarenessContext = ""
                )
                val latencyMs = ((System.nanoTime() - startNs) / 1_000_000L).coerceAtLeast(1L)
                val modelUsed = resolveModelName(engine, settings)
                healthManager.recordSuccess(engine, modelUsed, latencyMs)
                ProviderConnectionTestResult(
                    engineId = engine,
                    success = true,
                    status = ProviderHealthStatus.AVAILABLE,
                    message = "Connected (${modelUsed.ifBlank { engine.displayName }}, ${latencyMs}ms): ${decision.directReply.take(40)}",
                    latencyMs = latencyMs
                )
            } catch (ce: CancellationException) {
                if (ce !is TimeoutCancellationException) throw ce
                val latencyMs = ((System.nanoTime() - startNs) / 1_000_000L).coerceAtLeast(1L)
                val ex = BrainErrorClassifier.classifyThrowable(engine, ce)
                healthManager.recordFailure(engine, ex.errorType, ex.message, resolveModelName(engine, settings))
                ProviderConnectionTestResult(
                    engineId = engine,
                    success = false,
                    status = healthManager.getRecord(engine).status,
                    message = ex.message,
                    latencyMs = latencyMs
                )
            } catch (t: Throwable) {
                val latencyMs = ((System.nanoTime() - startNs) / 1_000_000L).coerceAtLeast(1L)
                val ex = BrainErrorClassifier.classifyThrowable(engine, t)
                healthManager.recordFailure(engine, ex.errorType, ex.message, resolveModelName(engine, settings))
                ProviderConnectionTestResult(
                    engineId = engine,
                    success = false,
                    status = healthManager.getRecord(engine).status,
                    message = ex.message,
                    latencyMs = latencyMs
                )
            }
            results += outcome
        }
        return results
    }

    private suspend fun <T> runWithBoundedRetry(
        engine: BrainEngineId,
        isOnline: Boolean,
        block: suspend () -> T
    ): T {
        var attempt = 0
        while (true) {
            try {
                return block()
            } catch (ce: CancellationException) {
                if (ce !is TimeoutCancellationException) throw ce
                val ex = BrainErrorClassifier.classifyThrowable(engine, ce)
                if (attempt == 0 && ex.errorType.retrySameEngineOnce && (engine == BrainEngineId.LOCAL_AI || isOnline)) {
                    attempt++
                    delay(250L)
                    continue
                }
                throw ex
            } catch (be: BrainEngineException) {
                if (attempt == 0 && be.errorType.retrySameEngineOnce && (engine == BrainEngineId.LOCAL_AI || isOnline)) {
                    attempt++
                    delay(250L)
                    continue
                }
                throw be
            } catch (t: Throwable) {
                val ex = BrainErrorClassifier.classifyThrowable(engine, t)
                if (attempt == 0 && ex.errorType.retrySameEngineOnce && (engine == BrainEngineId.LOCAL_AI || isOnline)) {
                    attempt++
                    delay(250L)
                    continue
                }
                throw ex
            }
        }
    }

    private suspend fun executeSingleEngine(
        engine: BrainEngineId,
        settings: UltraSettings,
        userMessage: String,
        history: List<Pair<String, String>>,
        memoryContext: String,
        toolCatalogJson: String,
        screenContext: String,
        languageLabel: String,
        personalityDirective: String,
        awarenessContext: String
    ): Pair<String, ReasoningDecision> {
        val effectiveGeminiModel = settings.geminiModel.ifBlank { settings.aiSpeedProfile.modelId }
        val timeoutMs = when (settings.aiSpeedProfile) {
            com.ultra.assistant.data.AiSpeedProfile.TURBO -> 35_000L
            com.ultra.assistant.data.AiSpeedProfile.BALANCED -> 45_000L
            com.ultra.assistant.data.AiSpeedProfile.DEEP_THINK -> 60_000L
        }

        return when (engine) {
            BrainEngineId.LOCAL_AI -> {
                val spec = LocalModelCatalog.findById(settings.selectedLocalModelId)
                val historyText = history.takeLast(6).joinToString("\n") { "${it.first}: ${it.second}" }
                val sysPrompt = buildCompactLocalSystemPrompt(languageLabel, memoryContext, settings.userDisplayName)
                val raw = localInferenceEngine.generateReply(
                    selectedModelId = settings.selectedLocalModelId,
                    systemPrompt = sysPrompt,
                    historyContext = historyText,
                    userPrompt = userMessage,
                    autoUnloadMinutes = settings.localModelAutoUnloadMinutes
                )
                val label = "Local AI • ${spec?.displayName ?: settings.selectedLocalModelId}"
                modelRouter.parseDecisionFromTextOrJson(raw, label)
            }

            BrainEngineId.WORKERS_AI -> {
                modelRouter.callWorkerProviderTyped(
                    providerKey = "workers_ai",
                    workerUrl = settings.workerEndpoint,
                    authToken = settings.workerAuthToken,
                    effectiveModel = settings.workersAiModel,
                    userMessage = userMessage,
                    history = history,
                    toolCatalogJson = toolCatalogJson,
                    screenContext = screenContext,
                    languageLabel = languageLabel,
                    personalityDirective = personalityDirective,
                    memoryContext = memoryContext,
                    awarenessContext = awarenessContext
                )
            }

            BrainEngineId.OLLAMA -> {
                val sysPrompt = buildCompactLocalSystemPrompt(languageLabel, memoryContext, settings.userDisplayName)
                val raw = ollamaClient.chatCompletion(
                    endpoint = settings.ollamaEndpoint,
                    model = settings.ollamaModel,
                    authToken = settings.ollamaAuthToken,
                    systemPrompt = sysPrompt,
                    history = history,
                    userMessage = userMessage
                )
                val isModal = settings.ollamaEndpoint.contains("modal.direct", ignoreCase = true)
                val prefix = if (isModal) "Modal DeepSeek" else "Ollama"
                modelRouter.parseDecisionFromTextOrJson(raw, "$prefix • ${settings.ollamaModel}")
            }

            BrainEngineId.GEMINI -> {
                val runner = firebaseGeminiRunner
                val prompt = modelRouter.buildSharedPlannerPrompt(
                    userMessage = userMessage,
                    history = history,
                    memoryContext = memoryContext,
                    toolCatalogJson = toolCatalogJson,
                    screenContext = screenContext,
                    languageLabel = languageLabel,
                    speedProfile = settings.aiSpeedProfile,
                    userDisplayName = settings.userDisplayName,
                    personalityDirective = personalityDirective,
                    awarenessContext = awarenessContext
                )
                if (runner != null) {
                    runner.invoke(effectiveGeminiModel, timeoutMs, prompt)
                } else {
                    try {
                        modelRouter.callFirebaseGeminiTyped(effectiveGeminiModel, timeoutMs, prompt)
                    } catch (be: BrainEngineException) {
                        val firebaseNotInit = be.errorType == BrainErrorType.PROVIDER_DISABLED &&
                            (runCatching { FirebaseApp.getInstance() }.isFailure)
                        if (firebaseNotInit) {
                            modelRouter.callWorkerProviderTyped(
                                providerKey = "gemini",
                                workerUrl = settings.workerEndpoint,
                                authToken = settings.workerAuthToken,
                                effectiveModel = effectiveGeminiModel,
                                userMessage = userMessage,
                                history = history,
                                toolCatalogJson = toolCatalogJson,
                                screenContext = screenContext,
                                languageLabel = languageLabel,
                                personalityDirective = personalityDirective,
                                memoryContext = memoryContext,
                                awarenessContext = awarenessContext
                            )
                        } else {
                            throw be
                        }
                    }
                }
            }

            BrainEngineId.OPENAI -> {
                modelRouter.callWorkerProviderTyped(
                    providerKey = "openai",
                    workerUrl = settings.workerEndpoint,
                    authToken = settings.workerAuthToken,
                    effectiveModel = "gpt-4o-mini",
                    userMessage = userMessage,
                    history = history,
                    toolCatalogJson = toolCatalogJson,
                    screenContext = screenContext,
                    languageLabel = languageLabel,
                    personalityDirective = personalityDirective,
                    memoryContext = memoryContext,
                    awarenessContext = awarenessContext
                )
            }

            BrainEngineId.RULE_FALLBACK -> {
                throw BrainEngineException(
                    BrainEngineId.RULE_FALLBACK,
                    BrainErrorType.PROVIDER_DISABLED,
                    message = "Rule fallback handled outside AI loop"
                )
            }
        }
    }

    private fun resolveOrderedEngines(settings: UltraSettings, isOnline: Boolean): List<BrainEngineId> {
        val baseOrder = UltraSettings.normalizePriorityOrder(settings.enginePriorityOrder)
            .mapNotNull { BrainEngineId.fromKey(it) }
            .toMutableList()

        val pinnedEngine = when (settings.aiProviderMode) {
            AiProviderMode.AUTO -> null
            AiProviderMode.CLOUDFLARE_WORKER -> BrainEngineId.WORKERS_AI
            AiProviderMode.GEMINI -> BrainEngineId.GEMINI
            AiProviderMode.OPENAI -> BrainEngineId.OPENAI
        }
        if (pinnedEngine != null) {
            baseOrder.remove(pinnedEngine)
            baseOrder.add(0, pinnedEngine)
        }

        val eligible = baseOrder.filter { engine ->
            if (!isEngineEnabled(engine, settings)) return@filter false
            if (settings.operatingMode == AiOperatingMode.OFFLINE) {
                return@filter engine == BrainEngineId.LOCAL_AI || engine == BrainEngineId.RULE_FALLBACK
            }
            if (!isOnline) {
                return@filter engine == BrainEngineId.LOCAL_AI || engine == BrainEngineId.RULE_FALLBACK
            }
            true
        }

        if (!settings.autoFallbackEnabled) {
            val firstAi = eligible.firstOrNull { it != BrainEngineId.RULE_FALLBACK }
            return if (firstAi != null) listOf(firstAi) else eligible.filter { it == BrainEngineId.RULE_FALLBACK }
        }

        return eligible
    }

    private fun syncHealthConfig(settings: UltraSettings) {
        val configured = mapOf(
            BrainEngineId.LOCAL_AI to settings.localAiEnabled,
            BrainEngineId.WORKERS_AI to settings.workersAiEnabled,
            BrainEngineId.OLLAMA to settings.ollamaEnabled,
            BrainEngineId.GEMINI to settings.geminiEnabled,
            BrainEngineId.OPENAI to settings.openaiEnabled,
            BrainEngineId.RULE_FALLBACK to settings.ruleFallbackEnabled
        )
        val models = BrainEngineId.entries.associateWith { resolveModelName(it, settings) }
        healthManager.syncConfiguration(configured, models)
    }

    private fun isEngineEnabled(engine: BrainEngineId, settings: UltraSettings): Boolean = when (engine) {
        BrainEngineId.LOCAL_AI -> settings.localAiEnabled
        BrainEngineId.WORKERS_AI -> settings.workersAiEnabled
        BrainEngineId.OLLAMA -> settings.ollamaEnabled
        BrainEngineId.GEMINI -> settings.geminiEnabled
        BrainEngineId.OPENAI -> settings.openaiEnabled
        BrainEngineId.RULE_FALLBACK -> settings.ruleFallbackEnabled
    }

    private fun resolveModelName(engine: BrainEngineId, settings: UltraSettings): String = when (engine) {
        BrainEngineId.LOCAL_AI -> LocalModelCatalog.findById(settings.selectedLocalModelId)?.displayName
            ?: settings.selectedLocalModelId
        BrainEngineId.WORKERS_AI -> settings.workersAiModel
        BrainEngineId.OLLAMA -> settings.ollamaModel
        BrainEngineId.GEMINI -> settings.geminiModel
        BrainEngineId.OPENAI -> "gpt-4o-mini"
        BrainEngineId.RULE_FALLBACK -> "Deterministic Rules"
    }

    private fun isLoopbackEndpoint(endpoint: String): Boolean {
        val host = runCatching { java.net.URI(endpoint).host?.lowercase().orEmpty() }.getOrDefault("")
        return host == "localhost" || host == "127.0.0.1"
    }

    private fun buildCompactLocalSystemPrompt(
        languageLabel: String,
        memoryContext: String,
        userDisplayName: String
    ): String = buildString {
        append("You are ULTRA AI, a helpful, concise, intelligent assistant. ")
        append("Reply naturally without Markdown formatting (** or #). Language preference: $languageLabel. ")
        if (userDisplayName.isNotBlank()) {
            append("User's name: $userDisplayName. ")
        }
        if (memoryContext.isNotBlank() && memoryContext != "None") {
            append("Relevant memory: ${memoryContext.take(600)}")
        }
    }
}
