package com.ultra.assistant

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.ultra.assistant.brain.AgentManager
import com.ultra.assistant.brain.BrainEngineException
import com.ultra.assistant.brain.BrainEngineId
import com.ultra.assistant.brain.BrainErrorType
import com.ultra.assistant.brain.BrainTelemetryState
import com.ultra.assistant.brain.IntentAnalysis
import com.ultra.assistant.brain.IntentCategory
import com.ultra.assistant.brain.ModelRouter
import com.ultra.assistant.brain.OfflineAssistantEngine
import com.ultra.assistant.brain.ProviderHealthManager
import com.ultra.assistant.brain.ProviderHealthStatus
import com.ultra.assistant.brain.ReasoningDecision
import com.ultra.assistant.brain.ReasoningEngine
import com.ultra.assistant.brain.RuleBasedFallbackEngine
import com.ultra.assistant.brain.UltraBrainRouter
import com.ultra.assistant.data.AiOperatingMode
import com.ultra.assistant.data.LocalSettingsRepository
import com.ultra.assistant.data.NetworkMonitor
import com.ultra.assistant.data.UltraSettings
import com.ultra.assistant.localai.DeviceCapabilities
import com.ultra.assistant.localai.DeviceCapabilityDetector
import com.ultra.assistant.localai.DeviceMetricsProvider
import com.ultra.assistant.localai.DeviceRamTier
import com.ultra.assistant.localai.DownloadStatus
import com.ultra.assistant.localai.LocalInferenceEngine
import com.ultra.assistant.localai.LocalModelCatalog
import com.ultra.assistant.localai.LocalModelManager
import com.ultra.assistant.localai.LocalNativeRuntime
import com.ultra.assistant.localai.ModelDownloadManager
import com.ultra.assistant.localai.OllamaClient
import com.ultra.assistant.localai.RawDeviceMetrics
import com.ultra.assistant.memory.MemoryManager
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import okhttp3.Interceptor
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import okio.Buffer
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.io.IOException
import java.security.MessageDigest
import java.util.concurrent.atomic.AtomicInteger

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class HybridFreeBrainTest {

    private lateinit var context: Context
    private lateinit var settingsRepo: LocalSettingsRepository
    private lateinit var memoryManager: MemoryManager
    private lateinit var modelsTempDir: File

    @Before
    fun setUp() {
        UltraRuntime.resetForTests()
        context = ApplicationProvider.getApplicationContext()
        settingsRepo = LocalSettingsRepository(context)
        runBlocking { settingsRepo.updateSettings { UltraSettings() } }
        memoryManager = MemoryManager(context, settingsRepo, cloudSync = null)
        modelsTempDir = File(context.cacheDir, "test_local_models_${System.nanoTime()}").apply { mkdirs() }
    }

    @After
    fun tearDown() {
        modelsTempDir.deleteRecursively()
        UltraRuntime.resetForTests()
    }

    private class FakeNativeRuntime(
        var supported: Boolean = true,
        var loadSuccess: Boolean = true,
        var outputText: String = "Local model reply",
        var throwOnGenerate: Throwable? = null
    ) : LocalNativeRuntime {
        var unloaded = false
        var cancelled = false
        override fun isSupportedOnDevice(): Boolean = supported
        override fun loadModel(modelPath: String, contextLength: Int, threads: Int): Boolean = loadSuccess
        override fun generate(systemPrompt: String, contextBlock: String, userPrompt: String): String {
            throwOnGenerate?.let { throw it }
            return outputText
        }
        override fun cancel() { cancelled = true }
        override fun unload() { unloaded = true }
    }

    private fun buildClient(handler: (Request, String) -> Response): OkHttpClient {
        val interceptor = Interceptor { chain ->
            val req = chain.request()
            val bodyStr = req.body?.let {
                val buf = Buffer()
                it.writeTo(buf)
                buf.readUtf8()
            }.orEmpty()
            handler(req, bodyStr)
        }
        return OkHttpClient.Builder().addInterceptor(interceptor).build()
    }

    private fun jsonResponse(req: Request, code: Int, jsonBody: String): Response =
        Response.Builder()
            .request(req)
            .protocol(Protocol.HTTP_1_1)
            .code(code)
            .message(if (code in 200..299) "OK" else "Error")
            .body(jsonBody.toResponseBody("application/json; charset=utf-8".toMediaType()))
            .build()

    private fun bytesResponse(req: Request, code: Int, bytes: ByteArray): Response =
        Response.Builder()
            .request(req)
            .protocol(Protocol.HTTP_1_1)
            .code(code)
            .message(if (code in 200..299) "OK" else "Error")
            .body(bytes.toResponseBody("application/octet-stream".toMediaType()))
            .build()

    private fun createCapabilityDetector(
        totalRamMb: Long = 8192L,
        freeStorageBytes: Long = 20L * 1024L * 1024L * 1024L,
        apiSupported: Boolean = true
    ): DeviceCapabilityDetector = DeviceCapabilityDetector(
        context,
        DeviceMetricsProvider {
            RawDeviceMetrics(
                totalRamMb = totalRamMb,
                availableRamMb = totalRamMb / 2L,
                freeStorageBytes = freeStorageBytes,
                cpuCores = 8,
                supportedAbis = listOf("arm64-v8a"),
                sdkInt = if (apiSupported) 34 else 24
            )
        }
    )

    private fun writeValidGgufDummy(modelId: String, markVerified: Boolean = true): File {
        val spec = LocalModelCatalog.findById(modelId)!!
        val file = File(modelsTempDir, spec.fileName)
        file.outputStream().use { out ->
            out.write(byteArrayOf('G'.code.toByte(), 'G'.code.toByte(), 'U'.code.toByte(), 'F'.code.toByte(), 3, 0, 0, 0))
        }
        if (markVerified) {
            LocalModelManager(context, modelsTempDir).markSha256Verified(spec, file, spec.sha256)
        }
        return file
    }

    private fun createRouter(
        workerClient: OkHttpClient = buildClient { req, _ -> jsonResponse(req, 503, """{"ok":false,"error":"No mock"}""") },
        ollamaHttpClient: OkHttpClient = buildClient { req, _ -> jsonResponse(req, 503, """{"error":"No ollama mock"}""") },
        nativeRuntime: LocalNativeRuntime = FakeNativeRuntime(supported = false),
        capabilityDetector: DeviceCapabilityDetector = createCapabilityDetector(),
        healthManager: ProviderHealthManager = ProviderHealthManager(),
        firebaseGeminiRunner: (suspend (String, Long, String) -> Pair<String, ReasoningDecision>)? = null
    ): UltraBrainRouter {
        val modelRouter = ModelRouter(settingsRepo, null, workerClient)
        val modelManager = LocalModelManager(context, modelsTempDir)
        val localEngine = LocalInferenceEngine(modelManager, capabilityDetector, nativeRuntime)
        val ollamaClient = OllamaClient(ollamaHttpClient)
        val offlineEngine = OfflineAssistantEngine(context, memoryManager, settingsRepo)
        val reasoningHelper = ReasoningEngine(context, modelRouter, settingsRepo, NetworkMonitor(context), memoryManager)
        val ruleFallback = RuleBasedFallbackEngine(offlineEngine) { input, intent ->
            reasoningHelper.buildLocalFastPath(input, intent)
        }
        return UltraBrainRouter(
            settingsRepository = settingsRepo,
            modelRouter = modelRouter,
            localInferenceEngine = localEngine,
            ollamaClient = ollamaClient,
            healthManager = healthManager,
            networkMonitor = null,
            ruleFallbackEngine = ruleFallback,
            firebaseGeminiRunner = firebaseGeminiRunner
        )
    }

    // 1. Workers AI succeeds cleanly
    @Test
    fun `01 workers ai succeeds without requiring gemini or openai`() = runBlocking {
        settingsRepo.updateSettings {
            it.copy(
                workerAuthToken = "test-worker-token",
                localAiEnabled = false,
                workersAiEnabled = true,
                ollamaEnabled = false,
                geminiEnabled = false,
                openaiEnabled = false
            )
        }
        val router = createRouter(
            workerClient = buildClient { req, body ->
                assertTrue(req.url.encodedPath.endsWith("/api/voice"))
                assertTrue(body.contains("\"workers_ai\""))
                jsonResponse(req, 200, """{"ok":true,"provider":"Cloudflare Workers AI (@cf/meta/llama-3.1-8b-instruct)","reply":"Hello from free Workers AI!"}""")
            }
        )
        val res = router.reasonAndPlan("Explain gravity simply", emptyList(), "", "[]", "", "English")
        assertTrue(res.isSuccess)
        val (provider, decision) = res.getOrThrow()
        assertTrue(provider.contains("Workers AI", ignoreCase = true))
        assertEquals("Hello from free Workers AI!", decision.directReply)
    }

    // 2. Gemini quota exhausted falls back to Workers AI
    @Test
    fun `02 gemini quota exhausted falls back automatically to workers ai`() = runBlocking {
        settingsRepo.updateSettings {
            it.copy(
                workerAuthToken = "test-worker-token",
                enginePriorityOrder = listOf("GEMINI", "WORKERS_AI", "LOCAL_AI", "OLLAMA", "OPENAI", "RULE_FALLBACK"),
                geminiEnabled = true,
                workersAiEnabled = true,
                localAiEnabled = false,
                ollamaEnabled = false
            )
        }
        val health = ProviderHealthManager()
        val router = createRouter(
            healthManager = health,
            firebaseGeminiRunner = { _, _, _ ->
                throw BrainEngineException(BrainEngineId.GEMINI, BrainErrorType.QUOTA_EXHAUSTED, 429, "RESOURCE_EXHAUSTED quota")
            },
            workerClient = buildClient { req, _ ->
                jsonResponse(req, 200, """{"ok":true,"provider":"Cloudflare Workers AI","reply":"Answered after Gemini quota exhausted"}""")
            }
        )
        val res = router.reasonAndPlan("What is clean architecture?", emptyList(), "", "[]", "", "English")
        assertTrue(res.isSuccess)
        assertEquals("Answered after Gemini quota exhausted", res.getOrThrow().second.directReply)
        assertEquals(ProviderHealthStatus.QUOTA_EXHAUSTED, health.getRecord(BrainEngineId.GEMINI).status)
        assertEquals(ProviderHealthStatus.AVAILABLE, health.getRecord(BrainEngineId.WORKERS_AI).status)
    }

    // 3. OpenAI credit exhausted falls back to Workers AI / Rule fallback
    @Test
    fun `03 openai credit exhausted falls back to next free engine`() = runBlocking {
        settingsRepo.updateSettings {
            it.copy(
                workerAuthToken = "test-worker-token",
                enginePriorityOrder = listOf("OPENAI", "WORKERS_AI", "LOCAL_AI", "OLLAMA", "GEMINI", "RULE_FALLBACK"),
                openaiEnabled = true,
                workersAiEnabled = true,
                geminiEnabled = false,
                localAiEnabled = false,
                ollamaEnabled = false
            )
        }
        val health = ProviderHealthManager()
        val router = createRouter(
            healthManager = health,
            workerClient = buildClient { req, body ->
                val obj = JSONObject(body)
                if (obj.optString("provider") == "openai") {
                    jsonResponse(req, 429, """{"ok":false,"error":"insufficient_quota: billing limit reached","normalizedError":"QUOTA_EXHAUSTED"}""")
                } else {
                    jsonResponse(req, 200, """{"ok":true,"provider":"Cloudflare Workers AI","reply":"Free Workers AI rescued OpenAI outage"}""")
                }
            }
        )
        val res = router.reasonAndPlan("Summarize SOLID", emptyList(), "", "[]", "", "English")
        assertTrue(res.isSuccess)
        assertEquals("Free Workers AI rescued OpenAI outage", res.getOrThrow().second.directReply)
        assertEquals(ProviderHealthStatus.QUOTA_EXHAUSTED, health.getRecord(BrainEngineId.OPENAI).status)
        assertEquals(ProviderHealthStatus.AVAILABLE, health.getRecord(BrainEngineId.WORKERS_AI).status)
    }

    // 4. Local/LAN Ollama succeeds cleanly
    @Test
    fun `04 ollama endpoint responds successfully`() = runBlocking {
        settingsRepo.updateSettings {
            it.copy(
                ollamaEnabled = true,
                ollamaEndpoint = "http://192.168.1.50:11434/v1",
                ollamaModel = "llama3.2:3b",
                localAiEnabled = false,
                workersAiEnabled = false,
                geminiEnabled = false,
                openaiEnabled = false,
                enginePriorityOrder = listOf("OLLAMA", "RULE_FALLBACK")
            )
        }
        val router = createRouter(
            ollamaHttpClient = buildClient { req, _ ->
                assertEquals("http://192.168.1.50:11434/v1/chat/completions", req.url.toString())
                jsonResponse(req, 200, """{"choices":[{"message":{"content":"Hello from LAN Ollama"}}]}""")
            }
        )
        val res = router.reasonAndPlan("Say hi", emptyList(), "", "[]", "", "English")
        assertTrue(res.isSuccess)
        assertTrue(res.getOrThrow().first.contains("Ollama"))
        assertEquals("Hello from LAN Ollama", res.getOrThrow().second.directReply)
    }

    // 5. Modal DeepSeek endpoint OpenAI-compatible success & auth error detection
    @Test
    fun `05 modal deepseek endpoint succeeds with optional bearer token and classifies 401`() = runBlocking {
        settingsRepo.updateSettings {
            it.copy(
                ollamaEnabled = true,
                ollamaEndpoint = UltraSettings.DEFAULT_MODAL_DEEPSEEK_ENDPOINT,
                ollamaModel = UltraSettings.DEFAULT_MODAL_DEEPSEEK_MODEL,
                ollamaAuthToken = "test-modal-secret",
                localAiEnabled = false,
                workersAiEnabled = false,
                geminiEnabled = false,
                openaiEnabled = false,
                autoFallbackEnabled = false,
                enginePriorityOrder = listOf("OLLAMA", "RULE_FALLBACK")
            )
        }
        val health = ProviderHealthManager()
        val successRouter = createRouter(
            healthManager = health,
            ollamaHttpClient = buildClient { req, body ->
                assertTrue(req.url.toString().contains("modal.direct/v1/chat/completions"))
                assertEquals("Bearer test-modal-secret", req.header("Authorization"))
                assertTrue(body.contains("deepseek-v4.1-flash"))
                jsonResponse(req, 200, """{"choices":[{"message":{"content":"DeepSeek v4.1 Flash on Modal reporting in."}}]}""")
            }
        )
        val okRes = successRouter.reasonAndPlan("Ping DeepSeek", emptyList(), "", "[]", "", "English")
        assertTrue(okRes.isSuccess)
        assertTrue(okRes.getOrThrow().first.contains("Modal DeepSeek"))
        assertEquals("DeepSeek v4.1 Flash on Modal reporting in.", okRes.getOrThrow().second.directReply)

        val authFailRouter = createRouter(
            healthManager = health,
            ollamaHttpClient = buildClient { req, _ ->
                jsonResponse(req, 401, """{"error":{"message":"Unauthorized modal bearer token"}}""")
            }
        )
        val failRes = authFailRouter.reasonAndPlan("Ping DeepSeek", emptyList(), "", "[]", "", "English")
        assertTrue(failRes.isFailure)
        assertEquals(ProviderHealthStatus.AUTHENTICATION_FAILED, health.getRecord(BrainEngineId.OLLAMA).status)
    }

    // 6. Ollama unreachable -> falls back cleanly
    @Test
    fun `06 unreachable ollama falls back cleanly to workers ai`() = runBlocking {
        settingsRepo.updateSettings {
            it.copy(
                workerAuthToken = "test-worker-token",
                ollamaEnabled = true,
                ollamaEndpoint = "http://192.168.1.99:11434/v1",
                workersAiEnabled = true,
                localAiEnabled = false,
                geminiEnabled = false,
                openaiEnabled = false,
                enginePriorityOrder = listOf("OLLAMA", "WORKERS_AI", "RULE_FALLBACK")
            )
        }
        val router = createRouter(
            ollamaHttpClient = buildClient { _, _ -> throw IOException("Connection refused") },
            workerClient = buildClient { req, _ ->
                jsonResponse(req, 200, """{"ok":true,"provider":"Cloudflare Workers AI","reply":"Fallback worked cleanly"}""")
            }
        )
        val res = router.reasonAndPlan("Explain DNS", emptyList(), "", "[]", "", "English")
        assertTrue(res.isSuccess)
        assertEquals("Fallback worked cleanly", res.getOrThrow().second.directReply)
    }

    // 7. Gemini + OpenAI BOTH exhausted -> app keeps operating with Free Brain
    @Test
    fun `07 both gemini and openai exhausted still succeeds via free brain`() = runBlocking {
        settingsRepo.updateSettings {
            it.copy(
                workerAuthToken = "test-worker-token",
                geminiEnabled = true,
                openaiEnabled = true,
                workersAiEnabled = true,
                localAiEnabled = false,
                ollamaEnabled = false,
                enginePriorityOrder = listOf("GEMINI", "OPENAI", "WORKERS_AI", "RULE_FALLBACK")
            )
        }
        val health = ProviderHealthManager()
        val router = createRouter(
            healthManager = health,
            firebaseGeminiRunner = { _, _, _ ->
                throw BrainEngineException(BrainEngineId.GEMINI, BrainErrorType.QUOTA_EXHAUSTED, 429, "Gemini quota 0")
            },
            workerClient = buildClient { req, body ->
                if (JSONObject(body).optString("provider") == "openai") {
                    jsonResponse(req, 429, """{"ok":false,"error":"credit_balance_exhausted","normalizedError":"QUOTA_EXHAUSTED"}""")
                } else {
                    jsonResponse(req, 200, """{"ok":true,"provider":"Cloudflare Workers AI","reply":"Free tier keeps ULTRA running"}""")
                }
            }
        )
        val res = router.reasonAndPlan("Keep working without paid credits", emptyList(), "", "[]", "", "English")
        assertTrue(res.isSuccess)
        assertEquals("Free tier keeps ULTRA running", res.getOrThrow().second.directReply)
        assertEquals(ProviderHealthStatus.QUOTA_EXHAUSTED, health.getRecord(BrainEngineId.GEMINI).status)
        assertEquals(ProviderHealthStatus.QUOTA_EXHAUSTED, health.getRecord(BrainEngineId.OPENAI).status)
        assertEquals(ProviderHealthStatus.AVAILABLE, health.getRecord(BrainEngineId.WORKERS_AI).status)
    }

    // 8. Local AI succeeds with verified model + injectable native runtime
    @Test
    fun `08 local ai generates reply when model ready and runtime supported`() = runBlocking {
        writeValidGgufDummy("llama-3.2-1b-q4km")
        settingsRepo.updateSettings {
            it.copy(
                localAiEnabled = true,
                selectedLocalModelId = "llama-3.2-1b-q4km",
                workersAiEnabled = false,
                geminiEnabled = false,
                openaiEnabled = false,
                ollamaEnabled = false
            )
        }
        val fakeRuntime = FakeNativeRuntime(supported = true, outputText = "Hello from on-device Llama 3.2!")
        val router = createRouter(nativeRuntime = fakeRuntime)
        val res = router.reasonAndPlan("Hi offline", emptyList(), "", "[]", "", "English")
        assertTrue(res.isSuccess)
        assertTrue(res.getOrThrow().first.contains("Local AI"))
        assertEquals("Hello from on-device Llama 3.2!", res.getOrThrow().second.directReply)
    }

    // 9. Local AI unavailable/unsupported falls back smoothly without crashing
    @Test
    fun `09 local ai missing model or unsupported runtime degrades smoothly to workers ai`() = runBlocking {
        settingsRepo.updateSettings {
            it.copy(
                workerAuthToken = "test-worker-token",
                localAiEnabled = true,
                workersAiEnabled = true,
                geminiEnabled = false,
                openaiEnabled = false,
                ollamaEnabled = false
            )
        }
        val router = createRouter(
            nativeRuntime = FakeNativeRuntime(supported = false),
            workerClient = buildClient { req, _ ->
                jsonResponse(req, 200, """{"ok":true,"provider":"Cloudflare Workers AI","reply":"Graceful fallback to Workers AI"}""")
            }
        )
        val res = router.reasonAndPlan("Hello", emptyList(), "", "[]", "", "English")
        assertTrue(res.isSuccess)
        assertEquals("Graceful fallback to Workers AI", res.getOrThrow().second.directReply)
    }

    // 10. Corrupted GGUF checksum detection & auto-deletion
    @Test
    fun `10 corrupted gguf file is detected and deleted safely`() = runBlocking {
        val corrupted = writeValidGgufDummy("llama-3.2-1b-q4km")
        assertTrue(corrupted.exists())
        val mgr = LocalModelManager(context, modelsTempDir)
        val check = mgr.verifyModelIntegrity("llama-3.2-1b-q4km", deleteIfCorrupted = true)
        assertFalse(check.valid)
        assertTrue(check.reason.contains("mismatch", ignoreCase = true))
        assertFalse(corrupted.exists())
    }

    // 11. Insufficient storage rejects model download BEFORE downloading
    @Test
    fun `11 model download rejects immediately when free storage below 1_25x requirement`() = runBlocking {
        val hits = AtomicInteger(0)
        val dlClient = buildClient { req, _ ->
            hits.incrementAndGet()
            bytesResponse(req, 200, byteArrayOf(1, 2, 3))
        }
        val mgr = LocalModelManager(context, modelsTempDir)
        val capDetector = createCapabilityDetector(totalRamMb = 8192L, freeStorageBytes = 200L * 1024L * 1024L)
        val downloader = ModelDownloadManager(mgr, capDetector, dlClient)
        val res = downloader.downloadModel("llama-3.2-1b-q4km")
        assertTrue(res.isFailure)
        assertEquals(0, hits.get())
        assertEquals(DownloadStatus.FAILED, downloader.downloadState.value.status)
        assertTrue(downloader.downloadState.value.message.contains("Insufficient storage"))
    }

    // 12. Valid download verifies GGUF magic header & SHA-256 checksum cleanly + RAM recommendations
    @Test
    fun `12 ram tier recommendation matches low medium high devices and valid sha download commits file`() = runBlocking {
        val low = createCapabilityDetector(totalRamMb = 2800L, freeStorageBytes = 10L * 1024 * 1024 * 1024).detect()
        val med = createCapabilityDetector(totalRamMb = 6144L, freeStorageBytes = 10L * 1024 * 1024 * 1024).detect()
        val high = createCapabilityDetector(totalRamMb = 12288L, freeStorageBytes = 20L * 1024 * 1024 * 1024).detect()
        assertEquals("llama-3.2-1b-q4km", LocalModelCatalog.recommendFor(low).id)
        assertEquals("qwen-2.5-3b-q4km", LocalModelCatalog.recommendFor(med).id)
        assertEquals("llama-3.1-8b-q4km", LocalModelCatalog.recommendFor(high).id)

        val payload = byteArrayOf('G'.code.toByte(), 'G'.code.toByte(), 'U'.code.toByte(), 'F'.code.toByte(), 3, 1, 2, 3)
        val sha = MessageDigest.getInstance("SHA-256").digest(payload).joinToString("") { "%02x".format(it) }
        val mgr = LocalModelManager(context, modelsTempDir)
        val cap = createCapabilityDetector(totalRamMb = 8192L, freeStorageBytes = 20L * 1024 * 1024 * 1024)
        val dl = ModelDownloadManager(mgr, cap, buildClient { req, _ -> bytesResponse(req, 200, payload) })
        val result = dl.downloadModel("llama-3.2-1b-q4km", expectedSha256Override = sha)
        assertTrue(result.isSuccess)
        assertEquals(DownloadStatus.COMPLETED, dl.downloadState.value.status)
        assertTrue(result.getOrThrow().file.exists())
    }

    // 13. Provider cooldown marks exhausted engine and skips it on subsequent turn
    @Test
    fun `13 cooldown skips exhausted engine immediately without redundant call`() = runBlocking {
        settingsRepo.updateSettings {
            it.copy(
                workerAuthToken = "test-worker-token",
                enginePriorityOrder = listOf("GEMINI", "WORKERS_AI", "RULE_FALLBACK"),
                geminiEnabled = true,
                workersAiEnabled = true,
                localAiEnabled = false,
                ollamaEnabled = false,
                openaiEnabled = false
            )
        }
        val geminiCalls = AtomicInteger(0)
        var nowMs = 1_000_000L
        val health = ProviderHealthManager(timeProvider = { nowMs })
        val router = createRouter(
            healthManager = health,
            firebaseGeminiRunner = { _, _, _ ->
                geminiCalls.incrementAndGet()
                throw BrainEngineException(BrainEngineId.GEMINI, BrainErrorType.QUOTA_EXHAUSTED, 429, "Quota 0")
            },
            workerClient = buildClient { req, _ ->
                jsonResponse(req, 200, """{"ok":true,"provider":"Workers AI","reply":"Fast Workers AI response"}""")
            }
        )
        // Turn 1 hits Gemini once, records cooldown, falls back to Workers AI
        assertTrue(router.reasonAndPlan("Turn 1", emptyList(), "", "[]", "", "English").isSuccess)
        assertEquals(1, geminiCalls.get())
        // Turn 2 skips Gemini completely while inside cooldown window
        assertTrue(router.reasonAndPlan("Turn 2", emptyList(), "", "[]", "", "English").isSuccess)
        assertEquals(1, geminiCalls.get())
    }

    // 14. Cooldown expiry AND manual clearTemporaryErrors restore eligibility
    @Test
    fun `14 cooldown expiry and manual clear errors restore provider eligibility`() = runBlocking {
        var nowMs = 5_000_000L
        val health = ProviderHealthManager(timeProvider = { nowMs })
        health.recordFailure(BrainEngineId.GEMINI, BrainErrorType.QUOTA_EXHAUSTED, "Quota reached")
        assertTrue(health.isInCooldown(BrainEngineId.GEMINI))

        health.clearTemporaryErrors()
        assertFalse(health.isInCooldown(BrainEngineId.GEMINI))
        assertEquals(ProviderHealthStatus.CONFIGURED, health.getRecord(BrainEngineId.GEMINI).status)

        health.recordFailure(BrainEngineId.OPENAI, BrainErrorType.QUOTA_EXHAUSTED, "Credits depleted")
        assertTrue(health.isInCooldown(BrainEngineId.OPENAI))
        nowMs += BrainErrorType.QUOTA_EXHAUSTED.cooldownMs + 100L
        assertFalse(health.isInCooldown(BrainEngineId.OPENAI))
        assertEquals(ProviderHealthStatus.CONFIGURED, health.getRecord(BrainEngineId.OPENAI).status)
    }

    // 15. CancellationException always propagates cleanly (never triggers fallback)
    @Test
    fun `15 cancellation exception propagates instead of triggering fallback`() = runBlocking {
        settingsRepo.updateSettings {
            it.copy(
                workerAuthToken = "test-worker-token",
                enginePriorityOrder = listOf("GEMINI", "WORKERS_AI", "RULE_FALLBACK"),
                geminiEnabled = true,
                workersAiEnabled = true,
                localAiEnabled = false,
                ollamaEnabled = false
            )
        }
        val workersCalls = AtomicInteger(0)
        val router = createRouter(
            firebaseGeminiRunner = { _, _, _ -> throw CancellationException("User stopped") },
            workerClient = buildClient { req, _ ->
                workersCalls.incrementAndGet()
                jsonResponse(req, 200, """{"ok":true,"reply":"Should never run"}""")
            }
        )
        var cancelled = false
        try {
            router.reasonAndPlan("Cancel me", emptyList(), "", "[]", "", "English")
        } catch (_: CancellationException) {
            cancelled = true
        }
        assertTrue(cancelled)
        assertEquals(0, workersCalls.get())
    }

    // 16. Fallback does NOT cause duplicate side-effect tool execution in AgentManager
    @Test
    fun `16 fallback from failed provider does not duplicate tool execution side effects`() = runBlocking {
        settingsRepo.updateSettings {
            it.copy(
                workerAuthToken = "test-worker-token",
                enginePriorityOrder = listOf("GEMINI", "WORKERS_AI", "RULE_FALLBACK"),
                geminiEnabled = true,
                workersAiEnabled = true,
                localAiEnabled = false,
                ollamaEnabled = false,
                openaiEnabled = false
            )
        }
        val router = createRouter(
            firebaseGeminiRunner = { _, _, _ ->
                throw BrainEngineException(BrainEngineId.GEMINI, BrainErrorType.QUOTA_EXHAUSTED, 429, "Quota 0")
            },
            workerClient = buildClient { req, _ ->
                val json = """
                {
                  "ok": true,
                  "provider": "Cloudflare Workers AI",
                  "reply": "Saved your preference.",
                  "toolCalls": [
                    {
                      "toolId": "manage_memory",
                      "rationale": "Save fallback note once",
                      "argsJson": "{\"operation\":\"save\",\"category\":\"PREFERENCE\",\"title\":\"FavIDE\",\"content\":\"I prefer Kotlin DSL\"}"
                    }
                  ]
                }
                """.trimIndent()
                jsonResponse(req, 200, json)
            }
        )
        val mgr = AgentManager(
            context = context,
            memoryManager = memoryManager,
            settingsRepository = settingsRepo,
            brainEngine = router
        )
        val report = mgr.handleUserCommand("Note that I prefer Kotlin DSL in Android builds")
        val matches = memoryManager.searchMemories("Kotlin DSL", 10)
        assertEquals(1, matches.size)
        assertEquals(1, report.toolResults.size)
    }

    // 17. Connection test runs real inference and does NOT mark broken engine Available
    @Test
    fun `17 test all connections verifies real inference and rejects unreachable engines`() = runBlocking {
        settingsRepo.updateSettings {
            it.copy(
                workerAuthToken = "test-worker-token",
                localAiEnabled = false,
                workersAiEnabled = true,
                ollamaEnabled = true,
                ollamaEndpoint = "http://localhost:11434/v1",
                geminiEnabled = false,
                openaiEnabled = false
            )
        }
        val router = createRouter(
            workerClient = buildClient { req, _ ->
                jsonResponse(req, 200, """{"ok":true,"provider":"Workers AI","reply":"OK"}""")
            },
            ollamaHttpClient = buildClient { _, _ -> throw IOException("Ollama offline") }
        )
        val results = router.testAllConnections()
        val workersRes = results.first { it.engineId == BrainEngineId.WORKERS_AI }
        val ollamaRes = results.first { it.engineId == BrainEngineId.OLLAMA }
        assertTrue(workersRes.success)
        assertEquals(ProviderHealthStatus.AVAILABLE, workersRes.status)
        assertFalse(ollamaRes.success)
        assertEquals(ProviderHealthStatus.TEMPORARILY_UNAVAILABLE, ollamaRes.status)
    }

    // 18. Rule-based fallback answers deterministic commands cleanly when offline or all AI fail
    @Test
    fun `18 rule based fallback evaluates deterministic commands when all ai engines unavailable`() = runBlocking {
        settingsRepo.updateSettings {
            it.copy(
                operatingMode = AiOperatingMode.OFFLINE,
                localAiEnabled = false,
                ruleFallbackEnabled = true
            )
        }
        val router = createRouter()
        val res = router.reasonAndPlan("What is 25% of 400?", emptyList(), "", "[]", "", "English")
        assertTrue(res.isSuccess)
        assertTrue(res.getOrThrow().second.directReply.contains("100"))
    }

    // 19. Honest degraded error message when every AI engine fails for open-ended query
    @Test
    fun `19 all ai engines failing reports honest clear error without crash`() = runBlocking {
        settingsRepo.updateSettings {
            it.copy(
                workerAuthToken = "test-worker-token",
                localAiEnabled = false,
                workersAiEnabled = true,
                ollamaEnabled = false,
                geminiEnabled = false,
                openaiEnabled = false,
                ruleFallbackEnabled = true,
                enginePriorityOrder = listOf("WORKERS_AI", "RULE_FALLBACK")
            )
        }
        val router = createRouter(
            workerClient = buildClient { _, _ -> throw IOException("Network down") }
        )
        val res = router.reasonAndPlan("Explain quantum entanglement philosophy", emptyList(), "", "[]", "", "English")
        assertTrue(res.isSuccess)
        val (provider, decision) = res.getOrThrow()
        assertTrue(provider.contains("Rule Fallback"))
        assertTrue(decision.directReply.contains("Settings > ULTRA Free Brain"))
    }

    // 20. Settings DataStore persists toggles, priority order, Workers AI model, Ollama & Modal endpoints cleanly
    @Test
    fun `20 settings datastore persists engine toggles priority order modal and ollama config`() = runBlocking {
        settingsRepo.updateSettings {
            it.copy(
                localAiEnabled = false,
                workersAiEnabled = true,
                ollamaEnabled = true,
                geminiEnabled = false,
                openaiEnabled = false,
                autoFallbackEnabled = false,
                enginePriorityOrder = UltraSettings.CLOUD_FIRST_PRIORITY,
                selectedLocalModelId = "qwen-2.5-3b-q4km",
                ollamaEndpoint = "https://apumsw1--ep-deepseek-v4-1-flash-1017-server.us-west.modal.direct",
                ollamaModel = UltraSettings.DEFAULT_MODAL_DEEPSEEK_MODEL,
                workersAiModel = "@cf/qwen/qwen2.5-7b-instruct"
            )
        }
        val freshRepo = LocalSettingsRepository(context)
        val loaded = freshRepo.settingsFlow.first()
        assertFalse(loaded.localAiEnabled)
        assertTrue(loaded.workersAiEnabled)
        assertTrue(loaded.ollamaEnabled)
        assertFalse(loaded.geminiEnabled)
        assertFalse(loaded.openaiEnabled)
        assertFalse(loaded.autoFallbackEnabled)
        assertEquals(UltraSettings.CLOUD_FIRST_PRIORITY, loaded.enginePriorityOrder)
        assertEquals("qwen-2.5-3b-q4km", loaded.selectedLocalModelId)
        assertEquals(UltraSettings.DEFAULT_MODAL_DEEPSEEK_ENDPOINT, loaded.ollamaEndpoint)
        assertEquals("deepseek-v4.1-flash", loaded.ollamaModel)
        assertEquals("@cf/qwen/qwen2.5-7b-instruct", loaded.workersAiModel)
    }
}
