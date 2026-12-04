package com.ultra.assistant

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.ultra.assistant.awareness.AwarenessEngine
import com.ultra.assistant.brain.AgentOrchestrator
import com.ultra.assistant.brain.AgentRole
import com.ultra.assistant.brain.BrainCircuitState
import com.ultra.assistant.brain.BrainEngineException
import com.ultra.assistant.brain.BrainEngineId
import com.ultra.assistant.brain.BrainErrorType
import com.ultra.assistant.brain.EmotionalTone
import com.ultra.assistant.brain.FeedbackLearningManager
import com.ultra.assistant.brain.IntentAnalysis
import com.ultra.assistant.brain.IntentCategory
import com.ultra.assistant.brain.ModelRouter
import com.ultra.assistant.brain.OfflineAssistantEngine
import com.ultra.assistant.brain.ProviderHealthManager
import com.ultra.assistant.brain.RuleBasedFallbackEngine
import com.ultra.assistant.brain.UltraBrainRouter
import com.ultra.assistant.data.LocalSettingsRepository
import com.ultra.assistant.data.NetworkMonitor
import com.ultra.assistant.data.UltraSettings
import com.ultra.assistant.evolution.AutonomousDevelopmentManager
import com.ultra.assistant.evolution.DevelopmentMemoryStore
import com.ultra.assistant.evolution.DiscoveryInsight
import com.ultra.assistant.evolution.EvolutionCycleStatus
import com.ultra.assistant.evolution.GitHubDeveloperClient
import com.ultra.assistant.evolution.LivingAgentState
import com.ultra.assistant.evolution.ProposedPatchChange
import com.ultra.assistant.evolution.SelfAnalysisEngine
import com.ultra.assistant.localai.DeviceCapabilityDetector
import com.ultra.assistant.localai.DeviceMetricsProvider
import com.ultra.assistant.localai.LocalInferenceEngine
import com.ultra.assistant.localai.LocalModelManager
import com.ultra.assistant.localai.OllamaClient
import com.ultra.assistant.localai.RawDeviceMetrics
import com.ultra.assistant.memory.MemoryManager
import com.ultra.assistant.memory.UltraDatabase
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import okhttp3.Interceptor
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.concurrent.atomic.AtomicInteger

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class EvolutionBrainTest {

    private lateinit var context: Context
    private lateinit var settingsRepo: LocalSettingsRepository

    @Before
    fun setUp() {
        UltraRuntime.resetForTests()
        context = ApplicationProvider.getApplicationContext()
        settingsRepo = LocalSettingsRepository(context)
        runBlocking { settingsRepo.resetDefaultsForTests() }
    }

    @After
    fun tearDown() {
        UltraRuntime.resetForTests()
    }

    private fun buildClient(handler: (Request) -> Response): OkHttpClient =
        OkHttpClient.Builder()
            .addInterceptor(Interceptor { chain -> handler(chain.request()) })
            .build()

    private fun jsonResponse(req: Request, code: Int, body: String): Response =
        Response.Builder()
            .request(req)
            .protocol(Protocol.HTTP_1_1)
            .code(code)
            .message(if (code in 200..299) "OK" else "Error")
            .body(body.toResponseBody("application/json; charset=utf-8".toMediaType()))
            .build()

    @Test
    fun `default settings enable encryptCloudMemory voiceGreeting and evolution cleanly`() = runBlocking {
        val loaded = settingsRepo.settingsFlow.first()
        assertTrue(loaded.encryptCloudMemory)
        assertTrue(loaded.voiceGreetingEnabled)
        assertTrue(loaded.evolutionEnabled)
        assertTrue(settingsRepo.encryptCloudMemory())
    }

    @Test
    fun `development memory and evolution history persist in Room v5 database`() = runBlocking {
        val store = DevelopmentMemoryStore(context)
        store.clearAll()

        val insight = DiscoveryInsight(
            id = "disc_test_1",
            category = "OPTIMIZATION",
            title = "Reduce redundant gateway retries",
            evidence = "2 timeouts on fallback endpoint",
            suggestedImprovement = "Cache healthy circuit for 45s",
            targetPath = "app/src/main/java/com/ultra/assistant/brain/UltraBrainRouter.kt",
            impactScore = 8,
            confidenceScore = 90
        )
        store.recordInsight(insight)
        store.saveCycleCheckpoint(
            cycleId = "evo_cycle_1",
            stage = "PLANNING",
            status = "PAUSED",
            discoverySummary = insight.title,
            proposalTitle = insight.suggestedImprovement,
            confidenceScore = 90
        )

        val mems = store.getAllDevelopmentMemories(20)
        assertEquals(1, mems.size)
        assertEquals("OPTIMIZATION", mems.first().category)

        val resumable = store.findResumableCycle()
        assertTrue(resumable != null)
        assertEquals("evo_cycle_1", resumable?.cycleId)
        assertEquals("PAUSED", resumable?.status)

        val db = UltraDatabase.getInstance(context)
        assertEquals(1, db.developmentMemoryDao().getAll(10).size)
        assertEquals(1, db.evolutionHistoryDao().getRecent(10).size)
    }

    @Test
    fun `self analysis and autonomous evolution cycle save discoveries and support pause resume`() = runBlocking {
        val health = ProviderHealthManager()
        health.recordFailure(BrainEngineId.GEMINI, BrainErrorType.QUOTA_EXHAUSTED, "Quota exhausted")
        val netMon = NetworkMonitor(context)
        val awareness = AwarenessEngine(context, netMon)
        val feedback = FeedbackLearningManager(context)
        val memoryMgr = MemoryManager(context, settingsRepo)
        val modelRouter = ModelRouter(settingsRepo, netMon)
        val cap = DeviceCapabilityDetector(
            context,
            DeviceMetricsProvider { RawDeviceMetrics(8192L, 4096L, 20L * 1024 * 1024 * 1024, 8, listOf("arm64-v8a"), 34) }
        )
        val localEngine = LocalInferenceEngine(LocalModelManager(context), cap)
        val brainRouter = UltraBrainRouter(
            settingsRepository = settingsRepo,
            modelRouter = modelRouter,
            localInferenceEngine = localEngine,
            ollamaClient = OllamaClient(),
            healthManager = health,
            networkMonitor = netMon,
            ruleFallbackEngine = RuleBasedFallbackEngine(OfflineAssistantEngine(context, memoryMgr, settingsRepo))
        )
        val devStore = DevelopmentMemoryStore(context)
        devStore.clearAll()

        val ghClient = GitHubDeveloperClient(
            context = context,
            settingsRepository = settingsRepo,
            httpClient = buildClient { req -> jsonResponse(req, 503, """{"ok":false,"error":"offline"}""") }
        )
        val analysis = SelfAnalysisEngine(settingsRepo, health, feedback, awareness, brainRouter)
        val devManager = AutonomousDevelopmentManager(context, settingsRepo, devStore, analysis, ghClient, awareness)

        val state = devManager.runEvolutionCycle(proposeDraftPr = false, respectPowerGuards = false)
        assertEquals(EvolutionCycleStatus.COMPLETED, state.status)
        assertTrue(state.discoveries.any { it.id == "disc_provider_health" })
        assertTrue(devStore.getAllDevelopmentMemories(20).isNotEmpty())

        devManager.pauseCycle()
        assertEquals(EvolutionCycleStatus.PAUSED, devManager.cycleState.value.status)
        assertTrue(devManager.cycleState.value.isPaused)
    }

    @Test
    fun `github developer client blocks protected paths and creates isolated draft PR via worker proxy`() = runBlocking {
        settingsRepo.updateSettings { it.copy(workerAuthToken = "worker-test-secret") }
        val capturedPaths = mutableListOf<String>()
        val client = GitHubDeveloperClient(
            context = context,
            settingsRepository = settingsRepo,
            httpClient = buildClient { req ->
                capturedPaths += req.url.encodedPath
                when {
                    req.url.encodedPath.endsWith("/api/github/status") ->
                        jsonResponse(
                            req,
                            200,
                            """{"ok":true,"repository":"apumsw1/ULTRA-AI","defaultBranch":"main","writeConfigured":true,"latestCommitSha":"abc1234"}"""
                        )
                    req.url.encodedPath.endsWith("/api/github/propose-pr") ->
                        jsonResponse(
                            req,
                            201,
                            """{"ok":true,"repository":"apumsw1/ULTRA-AI","branch":"ultra-evo/opt-1","prNumber":42,"prUrl":"https://github.com/apumsw1/ULTRA-AI/pull/42","draft":true,"autoMerged":false}"""
                        )
                    else -> jsonResponse(req, 404, """{"ok":false}""")
                }
            }
        )

        val status = client.fetchRepoStatus()
        assertTrue(status.configured)
        assertEquals("apumsw1/ULTRA-AI", status.repo)

        // Protected path must be blocked locally before network call
        val blocked = client.proposeDraftPullRequest(
            title = "Bad change",
            description = "Should fail",
            branchSlug = "bad",
            changes = listOf(ProposedPatchChange(path = ".env.production", content = "SECRET=1"))
        )
        assertFalse(blocked.ok)
        assertTrue(blocked.message.contains("Blocked protected file path"))

        val pr = client.proposeDraftPullRequest(
            title = "Gateway tuning note",
            description = "Optimize cooldown scaling",
            branchSlug = "gateway-tuning",
            changes = listOf(ProposedPatchChange(path = "docs/evolution/note.md", content = "# Evolution"))
        )
        assertTrue(pr.ok)
        assertTrue(pr.draft)
        assertFalse(pr.autoMerged)
        assertEquals(42, pr.prNumber)
        assertTrue(pr.branch.startsWith("ultra-evo/"))
    }

    @Test
    fun `gateway circuit breaker deduplication and cache work cleanly`() = runBlocking {
        var nowMs = 1_000_000L
        val health = ProviderHealthManager(timeProvider = { nowMs })
        health.recordFailure(BrainEngineId.GEMINI, BrainErrorType.QUOTA_EXHAUSTED, "Quota 0")
        assertEquals(BrainCircuitState.OPEN, health.getRecord(BrainEngineId.GEMINI).circuitState)
        assertTrue(health.isInCooldown(BrainEngineId.GEMINI))

        // Advance past cooldown -> transitions to HALF_OPEN probe window
        nowMs += BrainErrorType.QUOTA_EXHAUSTED.cooldownMs + 10L
        assertFalse(health.isInCooldown(BrainEngineId.GEMINI))
        assertEquals(BrainCircuitState.HALF_OPEN, health.getRecord(BrainEngineId.GEMINI).circuitState)

        // Success closes circuit cleanly
        health.recordSuccess(BrainEngineId.GEMINI, "gemini-3.8-flash", 220L)
        assertEquals(BrainCircuitState.CLOSED, health.getRecord(BrainEngineId.GEMINI).circuitState)

        // Verify Gateway cache avoids duplicate network calls for identical non-tool chat query
        settingsRepo.updateSettings {
            it.copy(
                workerAuthToken = "worker-test-secret",
                localAiEnabled = false,
                workersAiEnabled = true,
                ollamaEnabled = false,
                geminiEnabled = false,
                openaiEnabled = false
            )
        }
        val hits = AtomicInteger(0)
        val workerClient = buildClient { req ->
            hits.incrementAndGet()
            jsonResponse(req, 200, """{"ok":true,"provider":"Cloudflare Workers AI","reply":"Cached answer!"}""")
        }
        val memMgr = MemoryManager(context, settingsRepo)
        val router = UltraBrainRouter(
            settingsRepository = settingsRepo,
            modelRouter = ModelRouter(settingsRepo, null, workerClient),
            localInferenceEngine = LocalInferenceEngine(
                LocalModelManager(context),
                DeviceCapabilityDetector(context, DeviceMetricsProvider { RawDeviceMetrics(8192L, 4096L, 20L * 1024 * 1024 * 1024, 8, listOf("arm64-v8a"), 34) })
            ),
            ollamaClient = OllamaClient(),
            healthManager = ProviderHealthManager(),
            networkMonitor = null,
            ruleFallbackEngine = RuleBasedFallbackEngine(OfflineAssistantEngine(context, memMgr, settingsRepo))
        )

        val first = router.reasonAndPlan("What is the speed of light?", emptyList(), "", "[]", "", "English")
        val second = router.reasonAndPlan("What is the speed of light?", emptyList(), "", "[]", "", "English")
        assertTrue(first.isSuccess && second.isSuccess)
        assertEquals(1, hits.get())
    }

    @Test
    fun `agent orchestrator maps primary agent roles into living agent states cleanly`() {
        val orchestrator = AgentOrchestrator()
        assertEquals(LivingAgentState.IDLE, orchestrator.telemetry.value.livingState)

        orchestrator.startTurn(
            task = "Research Kotlin flows",
            primaryAgent = AgentRole.RESEARCH,
            detectedLanguage = "en",
            tone = EmotionalTone.NEUTRAL,
            steps = emptyList()
        )
        assertEquals(LivingAgentState.RESEARCHING, orchestrator.telemetry.value.livingState)

        orchestrator.startTurn(
            task = "Fix API router bug",
            primaryAgent = AgentRole.CODING,
            detectedLanguage = "en",
            tone = EmotionalTone.NEUTRAL,
            steps = emptyList()
        )
        assertEquals(LivingAgentState.CODING, orchestrator.telemetry.value.livingState)

        orchestrator.startTurn(
            task = "Open YouTube",
            primaryAgent = AgentRole.ANDROID_CONTROL,
            detectedLanguage = "en",
            tone = EmotionalTone.NEUTRAL,
            steps = emptyList()
        )
        assertEquals(LivingAgentState.EXECUTING, orchestrator.telemetry.value.livingState)

        orchestrator.finishTurn()
        assertEquals(LivingAgentState.IDLE, orchestrator.telemetry.value.livingState)
    }
}
