package com.ultra.assistant

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.ultra.assistant.localai.DeviceCapabilityDetector
import com.ultra.assistant.localai.DeviceMetricsProvider
import com.ultra.assistant.localai.DownloadStatus
import com.ultra.assistant.localai.LocalModelCatalog
import com.ultra.assistant.localai.LocalModelManager
import com.ultra.assistant.localai.ModelDownloadManager
import com.ultra.assistant.localai.OllamaClient
import com.ultra.assistant.localai.RawDeviceMetrics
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
import java.io.File
import java.io.IOException
import java.security.MessageDigest
import java.util.concurrent.atomic.AtomicInteger

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class LocalModelManagerTest {

    private lateinit var context: Context
    private lateinit var modelsDir: File

    @Before
    fun setUp() {
        UltraRuntime.resetForTests()
        context = ApplicationProvider.getApplicationContext()
        modelsDir = File(context.cacheDir, "local_model_test_${System.nanoTime()}").apply { mkdirs() }
    }

    @After
    fun tearDown() {
        modelsDir.deleteRecursively()
        UltraRuntime.resetForTests()
    }

    private fun createCapDetector(): DeviceCapabilityDetector = DeviceCapabilityDetector(
        context,
        DeviceMetricsProvider {
            RawDeviceMetrics(
                totalRamMb = 8192L,
                availableRamMb = 4096L,
                freeStorageBytes = 20L * 1024L * 1024L * 1024L,
                cpuCores = 8,
                supportedAbis = listOf("arm64-v8a"),
                sdkInt = 34
            )
        }
    )

    private fun buildClient(handler: (Request) -> Response): OkHttpClient =
        OkHttpClient.Builder()
            .addInterceptor(Interceptor { chain -> handler(chain.request()) })
            .build()

    @Test
    fun `unverified gguf without verified marker reports verifiedSha256 false until verified`() {
        val spec = LocalModelCatalog.findById("llama-3.2-1b-q4km")!!
        val target = File(modelsDir, spec.fileName)
        target.writeBytes(byteArrayOf('G'.code.toByte(), 'G'.code.toByte(), 'U'.code.toByte(), 'F'.code.toByte(), 3, 1, 2, 3))

        val mgr = LocalModelManager(context, modelsDir)
        val installed = mgr.installedModels.value[spec.id]
        assertTrue(installed != null)
        assertFalse(installed!!.verifiedSha256)

        mgr.markSha256Verified(spec, target, spec.sha256)

        val freshMgr = LocalModelManager(context, modelsDir)
        val verifiedInstalled = freshMgr.installedModels.value[spec.id]
        assertTrue(verifiedInstalled != null && verifiedInstalled.verifiedSha256)
    }

    @Test
    fun `resumable download completes from partial range 206 response and verifies full sha256`() = runBlocking {
        val spec = LocalModelCatalog.findById("llama-3.2-1b-q4km")!!
        val fullPayload = byteArrayOf(
            'G'.code.toByte(), 'G'.code.toByte(), 'U'.code.toByte(), 'F'.code.toByte(),
            3, 9, 8, 7, 6, 5, 4, 3, 2, 1
        )
        val sha = MessageDigest.getInstance("SHA-256").digest(fullPayload).joinToString("") { "%02x".format(it) }
        val mgr = LocalModelManager(context, modelsDir)

        // Seed partial file representing an interrupted download
        val partFile = File(modelsDir, "${spec.fileName}.part")
        partFile.writeBytes(fullPayload.copyOfRange(0, 6))

        val rangeSeen = mutableListOf<String?>()
        val client = buildClient { req ->
            val rangeHeader = req.header("Range")
            rangeSeen += rangeHeader
            assertEquals("bytes=6-", rangeHeader)
            val tail = fullPayload.copyOfRange(6, fullPayload.size)
            Response.Builder()
                .request(req)
                .protocol(Protocol.HTTP_1_1)
                .code(206)
                .message("Partial Content")
                .body(tail.toResponseBody("application/octet-stream".toMediaType()))
                .build()
        }

        val downloader = ModelDownloadManager(mgr, createCapDetector(), client)
        val res = downloader.downloadModel(spec.id, expectedSha256Override = sha)
        assertTrue(res.isSuccess)
        assertEquals(listOf("bytes=6-"), rangeSeen)
        assertEquals(DownloadStatus.COMPLETED, downloader.downloadState.value.status)
        assertTrue(res.getOrThrow().verifiedSha256)
        assertFalse(partFile.exists())
    }

    @Test
    fun `transient failure keeps partial file for future resume`() = runBlocking {
        val spec = LocalModelCatalog.findById("llama-3.2-1b-q4km")!!
        val mgr = LocalModelManager(context, modelsDir)
        val partFile = File(modelsDir, "${spec.fileName}.part")
        partFile.writeBytes(byteArrayOf('G'.code.toByte(), 'G'.code.toByte(), 'U'.code.toByte(), 'F'.code.toByte()))

        val attempts = AtomicInteger(0)
        val client = buildClient {
            attempts.incrementAndGet()
            throw IOException("Network reset")
        }

        val downloader = ModelDownloadManager(mgr, createCapDetector(), client)
        val res = downloader.downloadModel(spec.id)
        assertTrue(res.isFailure)
        assertEquals(1, attempts.get())
        assertTrue(partFile.exists())
    }

    @Test
    fun `ollama client sends Modal-Key and Modal-Secret headers when key-secret pair is provided for modal endpoint`() = runBlocking {
        val capturedModalKey = mutableListOf<String?>()
        val capturedModalSecret = mutableListOf<String?>()
        val capturedAuth = mutableListOf<String?>()
        val client = buildClient { req ->
            capturedModalKey += req.header("Modal-Key")
            capturedModalSecret += req.header("Modal-Secret")
            capturedAuth += req.header("Authorization")
            Response.Builder()
                .request(req)
                .protocol(Protocol.HTTP_1_1)
                .code(200)
                .message("OK")
                .body("""{"choices":[{"message":{"content":"Modal proxy auth ok"}}]}""".toResponseBody("application/json".toMediaType()))
                .build()
        }
        val ollama = OllamaClient(client)
        val reply = ollama.chatCompletion(
            endpoint = "https://apumsw1--ep-deepseek-v4-1-flash-1017-server.us-west.modal.direct/v1",
            model = "deepseek-v4.1-flash",
            authToken = "modal_key_demo:modal_secret_demo",
            systemPrompt = "Be concise",
            history = emptyList(),
            userMessage = "Hello"
        )
        assertEquals("Modal proxy auth ok", reply)
        assertEquals("modal_key_demo", capturedModalKey.first())
        assertEquals("modal_secret_demo", capturedModalSecret.first())
        assertEquals(null, capturedAuth.first())
    }
}
