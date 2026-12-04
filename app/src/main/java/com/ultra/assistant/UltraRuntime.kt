package com.ultra.assistant

import android.content.Context
import com.ultra.assistant.awareness.AwarenessEngine
import com.ultra.assistant.brain.AgentManager
import com.ultra.assistant.brain.AgentOrchestrator
import com.ultra.assistant.brain.FeedbackLearningManager
import com.ultra.assistant.brain.IntentEngine
import com.ultra.assistant.brain.ModelRouter
import com.ultra.assistant.brain.OfflineAssistantEngine
import com.ultra.assistant.brain.ProviderHealthManager
import com.ultra.assistant.brain.ReasoningDecision
import com.ultra.assistant.brain.RuleBasedFallbackEngine
import com.ultra.assistant.brain.UltraBrainRouter
import com.ultra.assistant.control.NotificationRepository
import com.ultra.assistant.control.ScreenController
import com.ultra.assistant.data.LocalSettingsRepository
import com.ultra.assistant.data.NetworkMonitor
import com.ultra.assistant.evolution.AutonomousDevelopmentManager
import com.ultra.assistant.evolution.DevelopmentMemoryStore
import com.ultra.assistant.evolution.GitHubDeveloperClient
import com.ultra.assistant.evolution.SelfAnalysisEngine
import com.ultra.assistant.firebase.CloudSyncRepository
import com.ultra.assistant.localai.DeviceCapabilityDetector
import com.ultra.assistant.localai.LocalInferenceEngine
import com.ultra.assistant.localai.LocalModelManager
import com.ultra.assistant.localai.ModelDownloadManager
import com.ultra.assistant.localai.OllamaClient
import com.ultra.assistant.memory.D1CloudMemoryClient
import com.ultra.assistant.memory.MemoryManager
import com.ultra.assistant.research.ResearchEngine
import com.ultra.assistant.security.SecurityManager

/**
 * Process-scoped runtime holder so foreground VoiceAssistantService and UI ViewModels
 * share one MemoryManager, ResearchEngine, AwarenessEngine, SecurityManager, Orchestrator,
 * Hybrid Free Brain Router, and AgentManager.
 */
object UltraRuntime {
    @Volatile
    private var settingsRepo: LocalSettingsRepository? = null

    @Volatile
    private var networkMon: NetworkMonitor? = null

    @Volatile
    private var cloudRepo: CloudSyncRepository? = null

    @Volatile
    private var d1Client: D1CloudMemoryClient? = null

    @Volatile
    private var memoryMgr: MemoryManager? = null

    @Volatile
    private var researchEng: ResearchEngine? = null

    @Volatile
    private var awarenessEng: AwarenessEngine? = null

    @Volatile
    private var securityMgr: SecurityManager? = null

    @Volatile
    private var feedbackMgr: FeedbackLearningManager? = null

    @Volatile
    private var orchestratorInst: AgentOrchestrator? = null

    @Volatile
    private var modelRouterInst: ModelRouter? = null

    @Volatile
    private var capabilityDetectorInst: DeviceCapabilityDetector? = null

    @Volatile
    private var localModelMgr: LocalModelManager? = null

    @Volatile
    private var modelDownloadMgr: ModelDownloadManager? = null

    @Volatile
    private var localInferenceEng: LocalInferenceEngine? = null

    @Volatile
    private var ollamaClientInst: OllamaClient? = null

    @Volatile
    private var healthManagerInst: ProviderHealthManager? = null

    @Volatile
    private var brainRouterInst: UltraBrainRouter? = null

    @Volatile
    private var agentMgr: AgentManager? = null

    @Volatile
    private var devMemoryStoreInst: DevelopmentMemoryStore? = null

    @Volatile
    private var githubClientInst: GitHubDeveloperClient? = null

    @Volatile
    private var selfAnalysisInst: SelfAnalysisEngine? = null

    @Volatile
    private var autoDevMgrInst: AutonomousDevelopmentManager? = null

    fun settingsRepository(context: Context): LocalSettingsRepository =
        settingsRepo ?: synchronized(this) {
            settingsRepo ?: LocalSettingsRepository(context.applicationContext).also { settingsRepo = it }
        }

    fun networkMonitor(context: Context): NetworkMonitor =
        networkMon ?: synchronized(this) {
            networkMon ?: NetworkMonitor(context.applicationContext).also { networkMon = it }
        }

    fun cloudSyncRepository(context: Context): CloudSyncRepository =
        cloudRepo ?: synchronized(this) {
            cloudRepo ?: CloudSyncRepository(context.applicationContext).also { cloudRepo = it }
        }

    fun d1CloudMemoryClient(context: Context): D1CloudMemoryClient =
        d1Client ?: synchronized(this) {
            d1Client ?: D1CloudMemoryClient(context.applicationContext).also { d1Client = it }
        }

    fun memoryManager(context: Context): MemoryManager =
        memoryMgr ?: synchronized(this) {
            memoryMgr ?: MemoryManager(
                context = context.applicationContext,
                settingsRepository = settingsRepository(context),
                cloudSync = null,
                d1CloudMemoryClient = d1CloudMemoryClient(context)
            ).also { memoryMgr = it }
        }

    fun researchEngine(context: Context): ResearchEngine =
        researchEng ?: synchronized(this) {
            researchEng ?: ResearchEngine(
                context = context.applicationContext,
                settingsRepository = settingsRepository(context),
                networkMonitor = networkMonitor(context)
            ).also { researchEng = it }
        }

    fun awarenessEngine(context: Context): AwarenessEngine =
        awarenessEng ?: synchronized(this) {
            awarenessEng ?: AwarenessEngine(
                context = context.applicationContext,
                networkMonitor = networkMonitor(context)
            ).also { awarenessEng = it }
        }

    fun securityManager(context: Context): SecurityManager =
        securityMgr ?: synchronized(this) {
            securityMgr ?: SecurityManager(
                context = context.applicationContext,
                settingsRepository = settingsRepository(context),
                memoryManager = memoryManager(context)
            ).also { securityMgr = it }
        }

    fun feedbackLearningManager(context: Context): FeedbackLearningManager =
        feedbackMgr ?: synchronized(this) {
            feedbackMgr ?: FeedbackLearningManager(context.applicationContext).also { feedbackMgr = it }
        }

    fun agentOrchestrator(): AgentOrchestrator =
        orchestratorInst ?: synchronized(this) {
            orchestratorInst ?: AgentOrchestrator().also { orchestratorInst = it }
        }

    fun modelRouter(context: Context): ModelRouter =
        modelRouterInst ?: synchronized(this) {
            modelRouterInst ?: ModelRouter(
                settingsRepository = settingsRepository(context),
                networkMonitor = networkMonitor(context)
            ).also { modelRouterInst = it }
        }

    fun deviceCapabilityDetector(context: Context): DeviceCapabilityDetector =
        capabilityDetectorInst ?: synchronized(this) {
            capabilityDetectorInst ?: DeviceCapabilityDetector(context.applicationContext).also {
                capabilityDetectorInst = it
            }
        }

    fun localModelManager(context: Context): LocalModelManager =
        localModelMgr ?: synchronized(this) {
            localModelMgr ?: LocalModelManager(context.applicationContext).also { localModelMgr = it }
        }

    fun modelDownloadManager(context: Context): ModelDownloadManager =
        modelDownloadMgr ?: synchronized(this) {
            modelDownloadMgr ?: ModelDownloadManager(
                modelManager = localModelManager(context),
                capabilityDetector = deviceCapabilityDetector(context)
            ).also { modelDownloadMgr = it }
        }

    fun localInferenceEngine(context: Context): LocalInferenceEngine =
        localInferenceEng ?: synchronized(this) {
            localInferenceEng ?: LocalInferenceEngine(
                modelManager = localModelManager(context),
                capabilityDetector = deviceCapabilityDetector(context)
            ).also { localInferenceEng = it }
        }

    fun ollamaClient(): OllamaClient =
        ollamaClientInst ?: synchronized(this) {
            ollamaClientInst ?: OllamaClient().also { ollamaClientInst = it }
        }

    fun providerHealthManager(): ProviderHealthManager =
        healthManagerInst ?: synchronized(this) {
            healthManagerInst ?: ProviderHealthManager().also { healthManagerInst = it }
        }

    fun ultraBrainRouter(context: Context): UltraBrainRouter =
        brainRouterInst ?: synchronized(this) {
            val appCtx = context.applicationContext
            val router = modelRouter(appCtx)
            val offlineEngine = OfflineAssistantEngine(
                context = appCtx,
                memoryManager = memoryManager(appCtx),
                settingsRepository = settingsRepository(appCtx)
            )
            val fastPathResolver = com.ultra.assistant.brain.ReasoningEngine(
                context = appCtx,
                aiEngine = router,
                settingsRepository = settingsRepository(appCtx),
                networkMonitor = networkMonitor(appCtx),
                memoryManager = memoryManager(appCtx)
            )
            val ruleFallback = RuleBasedFallbackEngine(
                offlineAssistantEngine = offlineEngine,
                localFastPathResolver = { input, intent -> fastPathResolver.buildLocalFastPath(input, intent) }
            )
            brainRouterInst ?: UltraBrainRouter(
                settingsRepository = settingsRepository(appCtx),
                modelRouter = router,
                localInferenceEngine = localInferenceEngine(appCtx),
                ollamaClient = ollamaClient(),
                healthManager = providerHealthManager(),
                networkMonitor = networkMonitor(appCtx),
                ruleFallbackEngine = ruleFallback
            ).also { brainRouterInst = it }
        }

    fun agentManager(context: Context): AgentManager =
        agentMgr ?: synchronized(this) {
            val appCtx = context.applicationContext
            agentMgr ?: AgentManager(
                context = appCtx,
                memoryManager = memoryManager(appCtx),
                settingsRepository = settingsRepository(appCtx),
                networkMonitor = networkMonitor(appCtx),
                researchEngine = researchEngine(appCtx),
                awarenessEngine = awarenessEngine(appCtx),
                securityManager = securityManager(appCtx),
                feedbackLearningManager = feedbackLearningManager(appCtx),
                agentOrchestrator = agentOrchestrator(),
                modelRouter = modelRouter(appCtx),
                brainEngine = ultraBrainRouter(appCtx)
            ).also { agentMgr = it }
        }

    fun developmentMemoryStore(context: Context): DevelopmentMemoryStore =
        devMemoryStoreInst ?: synchronized(this) {
            devMemoryStoreInst ?: DevelopmentMemoryStore(context.applicationContext).also {
                devMemoryStoreInst = it
            }
        }

    fun gitHubDeveloperClient(context: Context): GitHubDeveloperClient =
        githubClientInst ?: synchronized(this) {
            githubClientInst ?: GitHubDeveloperClient(
                context = context.applicationContext,
                settingsRepository = settingsRepository(context)
            ).also { githubClientInst = it }
        }

    fun selfAnalysisEngine(context: Context): SelfAnalysisEngine =
        selfAnalysisInst ?: synchronized(this) {
            val appCtx = context.applicationContext
            selfAnalysisInst ?: SelfAnalysisEngine(
                settingsRepository = settingsRepository(appCtx),
                healthManager = providerHealthManager(),
                feedbackLearningManager = feedbackLearningManager(appCtx),
                awarenessEngine = awarenessEngine(appCtx),
                brainRouter = ultraBrainRouter(appCtx)
            ).also { selfAnalysisInst = it }
        }

    fun autonomousDevelopmentManager(context: Context): AutonomousDevelopmentManager =
        autoDevMgrInst ?: synchronized(this) {
            val appCtx = context.applicationContext
            autoDevMgrInst ?: AutonomousDevelopmentManager(
                context = appCtx,
                settingsRepository = settingsRepository(appCtx),
                memoryStore = developmentMemoryStore(appCtx),
                selfAnalysisEngine = selfAnalysisEngine(appCtx),
                gitHubClient = gitHubDeveloperClient(appCtx),
                awarenessEngine = awarenessEngine(appCtx)
            ).also { autoDevMgrInst = it }
        }

    /**
     * Clears temporary conversation turns, session notes, follow-up slots, and captured notifications
     * when the app closes, while preserving opted-in encrypted Long-Term Memories.
     */
    fun clearEphemeralSession(context: Context) {
        val appCtx = context.applicationContext
        memoryManager(appCtx).clearTemporaryContext()
        agentManager(appCtx).clearTemporaryContext()
        NotificationRepository.clearAll()
    }

    @androidx.annotation.VisibleForTesting
    fun resetForTests() {
        synchronized(this) {
            settingsRepo = null
            networkMon = null
            cloudRepo = null
            d1Client = null
            memoryMgr = null
            researchEng = null
            awarenessEng = null
            securityMgr = null
            feedbackMgr = null
            orchestratorInst = null
            modelRouterInst = null
            capabilityDetectorInst = null
            localModelMgr = null
            modelDownloadMgr = null
            localInferenceEng = null
            ollamaClientInst = null
            healthManagerInst = null
            brainRouterInst = null
            agentMgr = null
            devMemoryStoreInst = null
            githubClientInst = null
            selfAnalysisInst = null
            autoDevMgrInst = null
        }
    }
}
