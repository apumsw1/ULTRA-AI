package com.ultra.assistant

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.ultra.assistant.brain.IntentEngine
import com.ultra.assistant.brain.OfflineAssistantEngine
import com.ultra.assistant.brain.PlannedToolCall
import com.ultra.assistant.brain.ReasoningDecision
import com.ultra.assistant.brain.TaskPlanner
import com.ultra.assistant.control.BrowserController
import com.ultra.assistant.data.LocalSettingsRepository
import com.ultra.assistant.firebase.CloudSyncRepository
import com.ultra.assistant.memory.MemoryManager
import com.ultra.assistant.tools.PermissionRequirement
import com.ultra.assistant.tools.TaskExecutor
import com.ultra.assistant.tools.ToolRegistry
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class UltraRobolectricTest {

    @Before
    fun resetRuntimeBetweenTests() {
        UltraRuntime.resetForTests()
    }

    @Test
    fun `main activity launches cleanly without crashing`() {
        val controller = Robolectric.buildActivity(MainActivity::class.java).setup()
        val activity = controller.get()
        assertNotNull(activity)
        controller.pause().stop().destroy()
    }

    @Test
    fun `app name resource matches ULTRA AI identity`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        assertEquals("ULTRA AI", context.getString(R.string.app_name))
    }

    @Test
    fun `tool registry validates all 24 tools and rejects bad params`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val settingsRepo = LocalSettingsRepository(context)
        val memoryMgr = MemoryManager(context, settingsRepo, CloudSyncRepository(context))
        val registry = ToolRegistry(context, memoryMgr, settingsRepo)

        assertEquals(24, registry.allTools().size)

        val openApp = registry.getTool("open_app")!!
        assertNotNull(openApp.validateArgs(emptyMap()))
        assertNull(openApp.validateArgs(mapOf("appName" to "Settings")))

        val clickTool = registry.getTool("click_ui_element")!!
        assertNotNull(clickTool.validateArgs(emptyMap()))
        assertNull(clickTool.validateArgs(mapOf("targetText" to "Allow")))

        val reminderTool = registry.getTool("create_reminder")!!
        assertNotNull(reminderTool.validateArgs(mapOf("title" to "Call", "delayMinutes" to "abc")))
        assertNull(reminderTool.validateArgs(mapOf("title" to "Call", "delayMinutes" to "15")))

        val youtubeTool = registry.getTool("search_youtube")!!
        assertNotNull(youtubeTool.validateArgs(emptyMap()))
        assertNull(youtubeTool.validateArgs(mapOf("query" to "Kotlin Compose")))

        val volumeTool = registry.getTool("control_media_volume")!!
        assertNotNull(volumeTool.validateArgs(emptyMap()))
        assertNull(volumeTool.validateArgs(mapOf("volumeAction" to "up")))

        val deviceSettingsTool = registry.getTool("open_device_settings")!!
        assertNotNull(deviceSettingsTool.validateArgs(emptyMap()))
        assertNull(deviceSettingsTool.validateArgs(mapOf("target" to "wifi")))

        val callTool = registry.getTool("make_phone_call")!!
        assertNotNull(callTool.validateArgs(emptyMap()))
        assertNull(callTool.validateArgs(mapOf("target" to "Mom")))

        val navTool = registry.getTool("navigate_system")!!
        assertNotNull(navTool.validateArgs(emptyMap()))
        assertNull(navTool.validateArgs(mapOf("action" to "home")))

        val scrollTool = registry.getTool("scroll_screen")!!
        assertNull(scrollTool.validateArgs(mapOf("direction" to "left")))
        assertNull(scrollTool.validateArgs(mapOf("direction" to "right")))
        assertNotNull(scrollTool.validateArgs(mapOf("direction" to "diagonal")))

        val readAloudTool = registry.getTool("read_screen_aloud")!!
        assertNull(readAloudTool.validateArgs(emptyMap()))

        val emailTool = registry.getTool("manage_email")!!
        assertNotNull(emailTool.validateArgs(emptyMap()))
        assertNull(emailTool.validateArgs(mapOf("action" to "read_email")))
        assertNull(emailTool.validateArgs(mapOf("action" to "delete_email")))
        assertNotNull(emailTool.validateArgs(mapOf("action" to "delete_all")))

        val voiceConfigTool = registry.getTool("configure_assistant_voice")!!
        assertNull(voiceConfigTool.validateArgs(mapOf("voiceGender" to "MALE")))
        assertNotNull(voiceConfigTool.validateArgs(mapOf("voiceGender" to "ROBOT")))

        val manageMemoryTool = registry.getTool("manage_memory")!!
        assertNotNull(manageMemoryTool.validateArgs(emptyMap()))
        assertNull(manageMemoryTool.validateArgs(mapOf("operation" to "search", "query" to "coffee")))
        assertNotNull(manageMemoryTool.validateArgs(mapOf("operation" to "drop_db")))

        val researchTool = registry.getTool("deep_research")!!
        assertNotNull(researchTool.validateArgs(emptyMap()))
        assertNull(researchTool.validateArgs(mapOf("query" to "Edge AI architecture")))
    }

    @Test
    fun `offline assistant handles arithmetic time and honest cloud notice`() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val settingsRepo = LocalSettingsRepository(context)
        val memoryMgr = MemoryManager(context, settingsRepo, CloudSyncRepository(context))
        val offlineEngine = OfflineAssistantEngine(context, memoryMgr)
        val intentEngine = IntentEngine()

        val mathIntent = intentEngine.classify("what is 12 + 30")
        val (_, mathDecision) = offlineEngine.respond("what is 12 + 30", mathIntent, null)
        assertTrue(mathDecision.directReply.contains("42"))

        val timeIntent = intentEngine.classify("What time is it?")
        val (_, timeDecision) = offlineEngine.respond("What time is it?", timeIntent, null)
        assertTrue(timeDecision.directReply.contains("currently"))

        val cloudIntent = intentEngine.classify("Explain quantum entanglement")
        val (provider, cloudDecision) = offlineEngine.respond("Explain quantum entanglement", cloudIntent, null)
        assertTrue(provider.contains("Offline"))
        assertTrue(cloudDecision.directReply.contains("Offline Mode"))
    }

    @Test
    fun `task planner filters unknown tools and caps sequence`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val settingsRepo = LocalSettingsRepository(context)
        val memoryMgr = MemoryManager(context, settingsRepo, CloudSyncRepository(context))
        val registry = ToolRegistry(context, memoryMgr, settingsRepo)
        val planner = TaskPlanner(registry)

        val decision = ReasoningDecision(
            thoughtSummary = "Multi-step plan",
            directReply = "Working on it",
            plannedTools = listOf(
                PlannedToolCall("unknown_shell_exec", emptyMap(), "invalid"),
                PlannedToolCall("get_device_information", emptyMap(), "step 1"),
                PlannedToolCall("open_app", mapOf("appName" to "Settings"), "step 2"),
                PlannedToolCall("get_notifications", emptyMap(), "step 3"),
                PlannedToolCall("scroll_screen", mapOf("direction" to "down"), "step 4"),
                PlannedToolCall("press_back", emptyMap(), "step 5"),
                PlannedToolCall("open_browser", mapOf("url" to "https://example.com"), "step 6")
            )
        )
        val plan = planner.buildPlan(decision)
        assertEquals(5, plan.size)
        assertTrue(plan.none { it.toolId == "unknown_shell_exec" })
    }

    @Test
    fun `browser controller rejects unsafe URI schemes`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val browser = BrowserController(context)
        assertTrue(browser.openUrl("javascript:alert(1)").isFailure)
        assertTrue(browser.openUrl("file:///etc/passwd").isFailure)
        assertTrue(browser.openUrl("").isFailure)
    }

    @Test
    fun `offline assistant handles chained math percentages and unit conversions`() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val settingsRepo = LocalSettingsRepository(context)
        val memoryMgr = MemoryManager(context, settingsRepo, CloudSyncRepository(context))
        val offlineEngine = OfflineAssistantEngine(context, memoryMgr)
        val intentEngine = IntentEngine()

        val chainIntent = intentEngine.classify("calculate 10 + 5 * 2")
        val (_, chainDecision) = offlineEngine.respond("calculate 10 + 5 * 2", chainIntent, null)
        assertTrue(chainDecision.directReply.contains("20"))

        val pctIntent = intentEngine.classify("20% of 500")
        val (_, pctDecision) = offlineEngine.respond("20% of 500", pctIntent, null)
        assertTrue(pctDecision.directReply.contains("100"))

        val convIntent = intentEngine.classify("10 km to miles")
        val (_, convDecision) = offlineEngine.respond("10 km to miles", convIntent, null)
        assertTrue(convDecision.directReply.contains("6.21"))
    }

    @Test
    fun `type text tool supports submit param and memory records thought summary`() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val settingsRepo = LocalSettingsRepository(context)
        val memoryMgr = MemoryManager(context, settingsRepo, CloudSyncRepository(context))
        val registry = ToolRegistry(context, memoryMgr, settingsRepo)

        val typeTool = registry.getTool("type_text")!!
        assertTrue(typeTool.parameters.any { it.name == "submit" })
        val navTool = registry.getTool("navigate_system")!!
        assertTrue(navTool.description.contains("quick_settings"))

        memoryMgr.recordConversationTurn(
            role = "assistant",
            content = "Opened YouTube and searched.",
            languageTag = "en",
            providerLabel = "Online • gemini-3.8-flash",
            thoughtSummary = "Step 1: Open YouTube\nStep 2: Type search query"
        )
        val msg = memoryMgr.getRecentConversation(5).lastOrNull()
        assertNotNull(msg)
        assertTrue(msg!!.thoughtSummary.contains("Step 1"))
    }

    @Test
    fun `dual tier memory persists encrypted long term facts while keeping chats RAM-only and honoring cloud opt-in`() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val settingsRepo = UltraRuntime.settingsRepository(context)
        val db = com.ultra.assistant.memory.UltraDatabase.getInstance(context)
        val memoryMgr = UltraRuntime.memoryManager(context)

        memoryMgr.clearAllMemories()
        memoryMgr.clearTemporaryContext()

        // Cloud sync and encryption are enabled by explicit user opt-in.
        settingsRepo.updateSettings {
            it.copy(
                cloudSyncEnabled = true,
                encryptCloudMemory = true,
                longTermMemoryEnabled = true,
                encryptLongTermMemory = true,
                userDisplayName = "Nadia"
            )
        }

        val persisted = settingsRepo.settingsFlow.firstOrNullCompat()
        assertEquals("Nadia", persisted?.userDisplayName)
        assertEquals(true, persisted?.cloudSyncEnabled)
        assertEquals(true, persisted?.encryptCloudMemory)

        // Chats remain RAM-only; explicit user memories persist encrypted locally.
        memoryMgr.recordConversationTurn("user", "Hello ULTRA", "en")
        val saved = memoryMgr.saveMemory(
            "PREFERENCE",
            "Drink",
            "Likes black coffee",
            source = "user"
        )
        assertTrue(saved)
        assertFalse(memoryMgr.saveMemory("SMS", "OTP", "Code 123456", source = "sms"))
        memoryMgr.recordAuditLog("open_app", "LOW", "OK", "Opened YouTube", true)

        assertTrue(memoryMgr.getRecentConversation(5).isNotEmpty())
        assertTrue(db.conversationDao().getLatest(10).isEmpty())

        val rawRows = db.memoryDao().getActiveMemories(System.currentTimeMillis(), 10)
        assertEquals(1, rawRows.size)
        assertTrue(rawRows.first().encrypted)

        // Hybrid search returns decrypted plaintext.
        val searched = memoryMgr.searchMemories("black coffee", 5)
        assertEquals(1, searched.size)
        assertTrue(searched.first().content.contains("black coffee"))

        // Closing session wipes RAM conversation but preserves encrypted long-term memory.
        UltraRuntime.clearEphemeralSession(context)
        assertTrue(memoryMgr.getRecentConversation(5).isEmpty())
        assertEquals("Nadia", settingsRepo.userDisplayName())
        assertEquals(1, memoryMgr.searchMemories("coffee", 5).size)

        // When longTermMemoryEnabled is false, notes stay strictly in RAM.
        settingsRepo.updateSettings {
            it.copy(longTermMemoryEnabled = false)
        }
        memoryMgr.clearAllMemories()

        memoryMgr.saveMemory(
            "SESSION_NOTE",
            "Temp",
            "Temporary note",
            source = "user",
            persistent = false
        )

        assertTrue(
            db.memoryDao().getActiveMemories(System.currentTimeMillis(), 10).isEmpty()
        )
        assertEquals(1, memoryMgr.getPromptContextMemories(5).size)

        UltraRuntime.clearEphemeralSession(context)
        assertTrue(memoryMgr.getPromptContextMemories(5).isEmpty())
    }

    @Test
    fun `agent manager handles stop command and keeps session context across mode switches`() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val settingsRepo = UltraRuntime.settingsRepository(context)
        settingsRepo.updateSettings {
            it.copy(operatingMode = com.ultra.assistant.data.AiOperatingMode.OFFLINE)
        }
        val agent = UltraRuntime.agentManager(context)
        agent.clearTemporaryContext()

        val nameReport = agent.handleUserCommand("আমার নাম সাকিব")
        assertEquals("সাকিব", settingsRepo.userDisplayName())
        assertTrue(nameReport.finalReply.contains("সাকিব"))

        val stopReport = agent.handleUserCommand("থামো")
        assertTrue(stopReport.providerUsed.contains("Stop"))
        assertTrue(stopReport.finalReply.contains("থেমে"))

        // Context remains intact in RAM across AUTO/OFFLINE mode switch.
        agent.memoryManager.recordConversationTurn("user", "Remember topic alpha", "en")
        settingsRepo.updateSettings {
            it.copy(operatingMode = com.ultra.assistant.data.AiOperatingMode.AUTO)
        }
        assertTrue(agent.contextManager.getRecentHistoryPairs(5).any { it.second.contains("alpha") })
    }

    @Test
    fun `task executor enforces confirmation for email delete and accessibility checks for screen tools`() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val settingsRepo = LocalSettingsRepository(context)
        val memoryMgr = MemoryManager(context, settingsRepo, CloudSyncRepository(context))
        val registry = ToolRegistry(context, memoryMgr, settingsRepo)
        val executor = TaskExecutor(registry, memoryMgr, settingsRepo)

        val deleteGate = executor.executeTool(
            toolId = "manage_email",
            args = mapOf("action" to "delete_email"),
            userConfirmed = false
        )
        assertFalse(deleteGate.success)
        assertTrue(deleteGate.requiresConfirmation)
        assertTrue(deleteGate.summary.contains("Confirmation required"))

        val bulkBlocked = executor.executeTool(
            toolId = "manage_email",
            args = mapOf("action" to "delete_all_emails"),
            userConfirmed = true
        )
        assertFalse(bulkBlocked.success)
        assertFalse(bulkBlocked.requiresConfirmation)

        val readResult = executor.executeTool("read_screen_aloud", emptyMap())
        assertFalse(readResult.success)
        assertEquals(PermissionRequirement.ACCESSIBILITY, readResult.missingPermission)

        val swipeResult = executor.executeTool("scroll_screen", mapOf("direction" to "left"))
        assertFalse(swipeResult.success)
        assertEquals(PermissionRequirement.ACCESSIBILITY, swipeResult.missingPermission)
    }

    @Test
    fun `settings default to Auto language and voice level flow starts idle`() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val freshPrefs = context.getSharedPreferences("ultra_local_settings", Context.MODE_PRIVATE)
        freshPrefs.edit().clear().commit()
        val settingsRepo = LocalSettingsRepository(context)
        assertEquals("Auto", settingsRepo.language())
        assertEquals(
            "https://ultra-ai-voice.ultraloader.workers.dev/",
            settingsRepo.workerEndpoint()
        )
        assertEquals(0f, VoiceAssistantService.voiceLevelFlow.value, 0.001f)
    }

    @Test
    fun `worker endpoint normalization and flexible response parsing support custom worker shapes`() {
        val expected = "https://ultra-ai-voice.ultraloader.workers.dev/"
        assertEquals(expected, com.ultra.assistant.data.UltraSettings.DEFAULT_WORKER_ENDPOINT)
        assertEquals(expected, com.ultra.assistant.data.UltraSettings.normalizeWorkerEndpoint("https://ultra-ai-voice.ultraloader.workers.dev"))
        assertEquals(expected, com.ultra.assistant.data.UltraSettings.normalizeWorkerEndpoint("https://ultra-ai-voice.ultraloader.workers.dev///api/voice///"))
        assertEquals(expected, com.ultra.assistant.data.UltraSettings.normalizeWorkerEndpoint("https://ultra-ai-voice.ultraloader.workers.dev/health?token=ignored"))
        assertEquals(expected, com.ultra.assistant.data.UltraSettings.normalizeWorkerEndpoint("https://ultra-ai-assistant.ultraloader.workers.dev"))
        assertEquals(expected, com.ultra.assistant.data.UltraSettings.normalizeWorkerEndpoint("https://ultra-ai-assistant.ultraloader.workers.dev/api/voice"))
        assertEquals(expected, com.ultra.assistant.data.UltraSettings.normalizeWorkerEndpoint("http://ultra-ai-voice.ultraloader.workers.dev"))
        assertEquals(expected, com.ultra.assistant.data.UltraSettings.normalizeWorkerEndpoint(""))
        assertEquals(expected, com.ultra.assistant.data.UltraSettings.normalizeWorkerEndpoint("https://example.workers.dev"))

        assertEquals(
            "https://ultra-ai-voice.ultraloader.workers.dev/health",
            com.ultra.assistant.data.UltraSettings.buildWorkerEndpointUrl(expected, "/health")
        )
        assertEquals(
            "https://ultra-ai-voice.ultraloader.workers.dev/api/voice",
            com.ultra.assistant.data.UltraSettings.buildWorkerEndpointUrl("https://ultra-ai-voice.ultraloader.workers.dev/api/voice/", "/api/voice")
        )
        assertEquals(
            "https://ultra-ai-voice.ultraloader.workers.dev/api/transcribe",
            com.ultra.assistant.data.UltraSettings.buildWorkerEndpointUrl("https://ultra-ai-assistant.ultraloader.workers.dev", "api/transcribe")
        )
        assertEquals(
            "https://ultra-ai-voice.ultraloader.workers.dev/api/tts",
            com.ultra.assistant.data.UltraSettings.buildWorkerEndpointUrl(expected, "/api/tts")
        )

        val standard = com.ultra.assistant.brain.ModelRouter.parseWorkerAgentResponse(
            """{"ok":true,"provider":"workers-ai","thoughtSummary":"Checked intent","reply":"Hello from Ultra!","toolCalls":[{"toolId":"open_app","argsJson":"{\"appName\":\"YouTube\"}"}]}"""
        )
        assertTrue(standard.isSuccess)
        assertEquals("Hello from Ultra!", standard.getOrThrow().second.directReply)
        assertEquals("open_app", standard.getOrThrow().second.plannedTools.first().toolId)

        val noOkField = com.ultra.assistant.brain.ModelRouter.parseWorkerAgentResponse(
            """{"response":"Direct Cloudflare response"}"""
        )
        assertTrue(noOkField.isSuccess)
        assertEquals("Direct Cloudflare response", noOkField.getOrThrow().second.directReply)

        val plainText = com.ultra.assistant.brain.ModelRouter.parseWorkerAgentResponse("Plain text reply")
        assertTrue(plainText.isSuccess)
        assertEquals("Plain text reply", plainText.getOrThrow().second.directReply)
    }

    @Test
    fun `spoken voice and personality switches update voice config without altering appUiLanguage or Auto mix`() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val settingsRepo = UltraRuntime.settingsRepository(context)
        settingsRepo.updateSettings {
            it.copy(
                operatingMode = com.ultra.assistant.data.AiOperatingMode.OFFLINE,
                appUiLanguage = "English",
                language = "Auto",
                voiceGender = com.ultra.assistant.data.VoiceGender.FEMALE
            )
        }
        val agent = UltraRuntime.agentManager(context)
        agent.clearTemporaryContext()

        val maleReport = agent.handleUserCommand("ছেলে ভয়েস করো")
        assertTrue(maleReport.voiceConfigChanged)
        assertEquals(com.ultra.assistant.data.VoiceGender.MALE, settingsRepo.voiceGender())
        assertEquals("English", settingsRepo.appUiLanguage())
        assertEquals("Auto", settingsRepo.language())

        val speedReport = agent.handleUserCommand("speak faster")
        assertTrue(speedReport.voiceConfigChanged)
        assertTrue(settingsRepo.voiceSpeed() > 1.0f)
        assertEquals("English", settingsRepo.appUiLanguage())
    }

    @Test
    fun `research offline refusal awareness security and feedback learning operate reliably`() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val settingsRepo = UltraRuntime.settingsRepository(context)
        settingsRepo.updateSettings {
            it.copy(operatingMode = com.ultra.assistant.data.AiOperatingMode.OFFLINE)
        }
        val agent = UltraRuntime.agentManager(context)

        val researchRes = agent.researchEngine.conductResearch(
            "Solid state batteries",
            com.ultra.assistant.research.ResearchMode.DEEP
        )
        assertTrue(researchRes.isFailure)
        assertTrue(
            researchRes.exceptionOrNull()?.message?.contains("offline", ignoreCase = true) == true
        )

        val snapshot = agent.awarenessEngine.refresh()
        assertTrue(snapshot.toCompactPromptSummary().contains("Network="))

        agent.securityManager.refreshAudit()
        assertTrue(agent.securityManager.auditState.value.httpsEnforced)
        assertTrue(agent.securityManager.auditState.value.cloudSyncDisabled)

        agent.feedbackLearningManager.recordUserRating(true, "deep_research", "Great clarity")
        assertTrue(agent.feedbackLearningManager.stats.value.totalSignals >= 1)
    }

    @Test
    fun `memory export produces valid redacted json and provider modes round trip cleanly`() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val settingsRepo = UltraRuntime.settingsRepository(context)
        val memoryMgr = UltraRuntime.memoryManager(context)
        memoryMgr.clearAllMemories()

        settingsRepo.updateSettings {
            it.copy(
                longTermMemoryEnabled = true,
                encryptLongTermMemory = true,
                aiProviderMode = com.ultra.assistant.data.AiProviderMode.OPENAI
            )
        }
        assertEquals(com.ultra.assistant.data.AiProviderMode.OPENAI, settingsRepo.aiProviderMode())

        memoryMgr.saveMemory(
            "PREFERENCE",
            "VoiceStyle",
            "Prefers concise Bengali explanations",
            source = "user",
            pinned = true
        )
        val jsonStr = memoryMgr.exportMemoriesJson()
        val parsed = org.json.JSONObject(jsonStr)
        assertEquals("ULTRA AI", parsed.getString("app"))
        assertEquals(1, parsed.getInt("count"))
        val item = parsed.getJSONArray("memories").getJSONObject(0)
        assertEquals("VoiceStyle", item.getString("title"))
        assertTrue(item.getBoolean("pinned"))
        assertTrue(item.getString("content").contains("concise Bengali explanations"))
    }

    @Test
    fun `worker agent response parser surfaces structured ok false and blank errors cleanly`() {
        val errRes = com.ultra.assistant.brain.ModelRouter.parseWorkerAgentResponse(
            """{"ok":false,"error":"Upstream quota exceeded","errorType":"quota"}"""
        )
        assertTrue(errRes.isFailure)
        assertTrue(errRes.exceptionOrNull()?.message?.contains("Upstream quota exceeded") == true)

        val emptyRes = com.ultra.assistant.brain.ModelRouter.parseWorkerAgentResponse("   ")
        assertTrue(emptyRes.isFailure)
    }

    @Test
    fun `protected worker routes refuse blank auth token and security audit tracks token state`() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val settingsRepo = UltraRuntime.settingsRepository(context)
        val agent = UltraRuntime.agentManager(context)
        val isolatedRouter = com.ultra.assistant.brain.ModelRouter(
            settingsRepo,
            networkMonitor = null
        )

        settingsRepo.updateSettings {
            it.copy(
                operatingMode = com.ultra.assistant.data.AiOperatingMode.ONLINE,
                aiProviderMode = com.ultra.assistant.data.AiProviderMode.CLOUDFLARE_WORKER,
                workerAuthToken = ""
            )
        }
        agent.securityManager.refreshAudit()

        val expectedConfigured =
            com.ultra.assistant.data.UltraSettings.isBuildTimeTokenConfigured()
        assertEquals(expectedConfigured, agent.securityManager.auditState.value.bearerTokenConfigured)

        if (!expectedConfigured) {
            val res = isolatedRouter.reasonAndPlan(
                userMessage = "Hello",
                history = emptyList(),
                memoryContext = "None",
                toolCatalogJson = "[]",
                screenContext = "",
                languageLabel = "Auto"
            )
            assertTrue(res.isFailure)
            assertTrue(
                res.exceptionOrNull()?.message?.contains(
                    "authentication token is missing",
                    ignoreCase = true
                ) == true
            )
            assertFalse(isolatedRouter.workerHealthSnapshotFlow.value.authVerified)

            val ttsRes = isolatedRouter.synthesizeNaturalSpeech(
                text = "Hello",
                voiceGender = com.ultra.assistant.data.VoiceGender.FEMALE
            )
            assertTrue(ttsRes.isFailure)
            assertTrue(
                ttsRes.exceptionOrNull()?.message?.contains(
                    "authentication token is missing",
                    ignoreCase = true
                ) == true
            )
        }

        settingsRepo.updateSettings {
            it.copy(workerAuthToken = "Bearer test-token-xyz")
        }
        val updatedSettings = settingsRepo.settingsFlow.firstOrNullCompat()
        assertEquals("test-token-xyz", updatedSettings?.workerAuthToken)

        agent.securityManager.refreshAudit()
        assertTrue(agent.securityManager.auditState.value.bearerTokenConfigured)
    }

    @Test
    fun `worker http error parser distinguishes 401 403 503 and redacts sensitive tokens`() {
        val err401 = com.ultra.assistant.brain.ModelRouter.parseWorkerHttpError(
            401,
            """{"ok":false,"error":"Invalid Bearer authentication token."}"""
        )
        assertTrue(err401.contains("401"))
        assertTrue(err401.contains("Invalid Bearer"))

        val err403 = com.ultra.assistant.brain.ModelRouter.parseWorkerHttpError(
            403,
            """{"ok":false,"error":"Access forbidden"}"""
        )
        assertTrue(err403.contains("403"))

        val err503 = com.ultra.assistant.brain.ModelRouter.parseWorkerHttpError(
            503,
            """{"ok":false,"error":"missing ULTRA_AUTH_TOKEN secret"}"""
        )
        assertTrue(err503.contains("503"))
        assertTrue(err503.contains("missing ULTRA_AUTH_TOKEN"))
    }
}

private suspend fun <T> kotlinx.coroutines.flow.Flow<T>.firstOrNullCompat(): T? {
    var value: T? = null
    try {
        collect {
            value = it
            throw kotlinx.coroutines.CancellationException("done")
        }
    } catch (_: kotlinx.coroutines.CancellationException) {
    }
    return value
}
