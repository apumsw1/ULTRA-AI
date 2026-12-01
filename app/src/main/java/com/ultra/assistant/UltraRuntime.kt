package com.ultra.assistant

import android.content.Context
import com.ultra.assistant.awareness.AwarenessEngine
import com.ultra.assistant.brain.AgentManager
import com.ultra.assistant.brain.AgentOrchestrator
import com.ultra.assistant.brain.FeedbackLearningManager
import com.ultra.assistant.control.NotificationRepository
import com.ultra.assistant.data.LocalSettingsRepository
import com.ultra.assistant.data.NetworkMonitor
import com.ultra.assistant.firebase.CloudSyncRepository
import com.ultra.assistant.memory.D1CloudMemoryClient
import com.ultra.assistant.memory.MemoryManager
import com.ultra.assistant.research.ResearchEngine
import com.ultra.assistant.security.SecurityManager

/**
 * Process-scoped runtime holder so foreground VoiceAssistantService and UI ViewModels
 * share one MemoryManager, ResearchEngine, AwarenessEngine, SecurityManager, Orchestrator, and AgentManager.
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
    private var agentMgr: AgentManager? = null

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
                agentOrchestrator = agentOrchestrator()
            ).also { agentMgr = it }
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
            agentMgr = null
        }
    }
}
