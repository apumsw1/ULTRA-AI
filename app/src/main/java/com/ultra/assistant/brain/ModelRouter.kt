package com.ultra.assistant.brain

import android.util.Base64
import android.util.Log
import com.google.firebase.Firebase
import com.google.firebase.FirebaseApp
import com.google.firebase.ai.ai
import com.google.firebase.ai.type.GenerativeBackend
import com.google.firebase.ai.type.InlineDataPart
import com.google.firebase.ai.type.PublicPreviewAPI
import com.google.firebase.ai.type.ResponseModality
import com.google.firebase.ai.type.Schema
import com.google.firebase.ai.type.SpeechConfig
import com.google.firebase.ai.type.Voice
import com.google.firebase.ai.type.content
import com.google.firebase.ai.type.generationConfig
import com.google.firebase.appcheck.FirebaseAppCheck
import com.google.firebase.auth.FirebaseAuth
import com.ultra.assistant.BuildConfig
import com.ultra.assistant.data.AiProviderMode
import com.ultra.assistant.data.AiSpeedProfile
import com.ultra.assistant.data.LocalSettingsRepository
import com.ultra.assistant.data.NetworkMonitor
import com.ultra.assistant.data.UltraSettings
import com.ultra.assistant.data.VoiceGender
import com.ultra.assistant.voice.VoiceAudioController
import com.ultra.assistant.voice.VoiceAudioMath
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.tasks.await
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.util.concurrent.TimeUnit

private const val TAG = "ModelRouter"

data class TtsAudioPayload(
    val pcmBytes: ByteArray,
    val sampleRate: Int = 24_000
) {
    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is TtsAudioPayload) return false
        return sampleRate == other.sampleRate && pcmBytes.contentEquals(other.pcmBytes)
    }

    override fun hashCode(): Int = 31 * pcmBytes.contentHashCode() + sampleRate
}

data class WorkerHealthSnapshot(
    val checked: Boolean = false,
    val workerConnected: Boolean = false,
    val authVerified: Boolean = false,
    val authConfiguredOnServer: Boolean = false,
    val geminiConnected: Boolean = false,
    val workersAiConnected: Boolean = false,
    val openaiConnected: Boolean = false,
    val d1DatabaseConnected: Boolean = false,
    val kvConnected: Boolean = false,
    val liveProbed: Boolean = false,
    val cloudMemoryReady: Boolean = false,
    val version: String = "",
    val statusMessage: String = "",
    val modalConnected: Boolean = false
)

class ModelRouter(
    private val settingsRepository: LocalSettingsRepository,
    private val networkMonitor: NetworkMonitor? = null,
    // Zero HTTP disk cache to minimize storage usage and preserve strict session privacy.
    private val httpClient: OkHttpClient = OkHttpClient.Builder()
        .cache(null)
        .connectTimeout(10, TimeUnit.SECONDS)
        .readTimeout(40, TimeUnit.SECONDS)
        .writeTimeout(20, TimeUnit.SECONDS)
        .build()
) : AIEngine {

    private val _onlineDiagnostic = MutableStateFlow("")
    val onlineDiagnosticFlow: StateFlow<String> = _onlineDiagnostic.asStateFlow()

    private val _lastStreamProvider = MutableStateFlow("Online • Gemini")
    val lastStreamProviderFlow: StateFlow<String> = _lastStreamProvider.asStateFlow()

    private val _lastUsedProvider = MutableStateFlow("Auto")
    val lastUsedProviderFlow: StateFlow<String> = _lastUsedProvider.asStateFlow()

    private val _workerHealthSnapshot = MutableStateFlow(WorkerHealthSnapshot())
    val workerHealthSnapshotFlow: StateFlow<WorkerHealthSnapshot> = _workerHealthSnapshot.asStateFlow()

    @Volatile
    private var firebaseAiRejectedForSession: Boolean = false

    @Volatile
    private var firebaseNeuralTtsRejectedForSession: Boolean = false

    @Volatile
    private var workerTtsUnavailableForSession: Boolean = false

    fun clearTransientDiagnostic() {
        _onlineDiagnostic.value = ""
        workerTtsUnavailableForSession = false
    }

    fun resetSessionRoutingCaches() {
        _onlineDiagnostic.value = ""
        firebaseAiRejectedForSession = false
        firebaseNeuralTtsRejectedForSession = false
        workerTtsUnavailableForSession = false
        _workerHealthSnapshot.value = WorkerHealthSnapshot()
    }

    fun shouldAttemptNeuralSpeech(mode: AiProviderMode): Boolean {
        val workerEligible = !workerTtsUnavailableForSession
        val firebaseReady = runCatching { FirebaseApp.getInstance() }.isSuccess
        val firebaseEligible = (mode == AiProviderMode.AUTO || mode == AiProviderMode.GEMINI) &&
            firebaseReady &&
            !firebaseAiRejectedForSession &&
            !firebaseNeuralTtsRejectedForSession
        return workerEligible || firebaseEligible
    }

    private fun requireWorkerToken(rawToken: String?): String {
        val token = UltraSettings.resolveWorkerAuthToken(rawToken)

        if (token.isBlank() || token == "ULTRA_AUTH_TOKEN_NOT_SET") {
            throw IllegalStateException(
                "ULTRA AI authentication token is missing. " +
                    "Configure the Worker token in Settings or rebuild the APK " +
                    "with the GitHub Secret ULTRA_AUTH_TOKEN."
            )
        }

        return token
    }

    private val decisionSchema = Schema.obj(
        properties = mapOf(
            "thoughtSummary" to Schema.string(description = "Analytical step-by-step reasoning behind the plan and answer"),
            "reply" to Schema.string(description = "Natural, warm, ChatGPT-like human conversational response in the user's language without Markdown"),
            "toolCalls" to Schema.array(
                items = Schema.obj(
                    properties = mapOf(
                        "toolId" to Schema.string(description = "Registered tool id"),
                        "rationale" to Schema.string(description = "Why this tool is needed"),
                        "argsJson" to Schema.string(description = "JSON object string of arguments")
                    )
                ),
                description = "Zero or more ordered tool calls to execute right now"
            ),
            "nextActionNeeded" to Schema.boolean(description = "Set true ONLY if after executing these tools the assistant must observe the newly opened app screen and execute follow-up UI actions")
        ),
        optionalProperties = listOf("nextActionNeeded")
    )

    private val transcriptionSchema = Schema.obj(
        properties = mapOf(
            "transcript" to Schema.string(description = "Verbatim speech transcript in original spoken script(s): Bengali, Hindi, English, or mixed Banglish/Hinglish. Empty string if only noise or silence."),
            "detectedLanguage" to Schema.string(description = "Detected language code: bn, hi, en, or mixed")
        )
    )

    private val defaultGeminiPlanner by lazy { createPlannerModel("gemini-3.8-flash") }
    private val liteGeminiPlanner by lazy { createPlannerModel("gemini-3.5-flash-lite") }
    private val argonGeminiPlanner by lazy { createPlannerModel("gemini-4-argon") }

    private val audioTranscriberModel by lazy {
        Firebase.ai.generativeModel(
            modelName = "gemini-3.5-flash-lite",
            generationConfig = generationConfig {
                responseMimeType = "application/json"
                responseSchema = transcriptionSchema
            }
        )
    }

    private val defaultStreamingModel by lazy { createStreamingModel("gemini-3.8-flash") }
    private val liteStreamingModel by lazy { createStreamingModel("gemini-3.5-flash-lite") }
    private val argonStreamingModel by lazy { createStreamingModel("gemini-4-argon") }

    private fun createPlannerModel(modelName: String) = Firebase.ai.generativeModel(
        modelName = modelName,
        generationConfig = generationConfig {
            responseMimeType = "application/json"
            responseSchema = decisionSchema
        }
    )

    private fun createStreamingModel(modelName: String) = Firebase.ai.generativeModel(
        modelName = modelName,
        systemInstruction = content {
            text(
                "You are ULTRA AI, a highly intelligent, analytical, and warm voice + chat assistant combining ChatGPT depth with Jarvis autonomy. " +
                    "For thoughtful, analytical, or multi-part questions, begin with <thought>1-2 concise sentences of logical reasoning</thought> followed immediately by a natural, warm conversational reply in the user's exact language (English, Bengali, Hindi, or mixed Banglish/Hinglish). " +
                    "Remember prior conversation turns from this session and avoid Markdown formatting (no **, #, or code fences) so voice output sounds completely human."
            )
        }
    )

    private val femaleNeuralTtsModel by lazy { createNeuralTtsModel(selectGeminiTtsVoiceName(VoiceGender.FEMALE)) }
    private val maleNeuralTtsModel by lazy { createNeuralTtsModel(selectGeminiTtsVoiceName(VoiceGender.MALE)) }

    @OptIn(PublicPreviewAPI::class)
    private fun createNeuralTtsModel(voiceName: String) = Firebase.ai(backend = GenerativeBackend.googleAI()).generativeModel(
        modelName = GEMINI_TTS_MODEL,
        generationConfig = generationConfig {
            responseModalities = listOf(ResponseModality.AUDIO)
            speechConfig = SpeechConfig(voice = Voice(voiceName))
        }
    )

    suspend fun synthesizeNaturalSpeech(
        text: String,
        voiceGender: VoiceGender,
        languageHint: String = "Auto"
    ): Result<TtsAudioPayload> {
        val cleanText = text.trim().take(900)
        if (cleanText.isBlank()) {
            return Result.failure(IllegalArgumentException("Empty speech text"))
        }
        if (networkMonitor != null && !networkMonitor.checkCurrentConnectivity()) {
            return Result.failure(IllegalStateException("Offline"))
        }
        val settings = settingsRepository.settingsFlow.first()
        val firebaseReady = runCatching { FirebaseApp.getInstance() }.isSuccess
        val preferFirebaseTts = settings.aiProviderMode == AiProviderMode.AUTO ||
            settings.aiProviderMode == AiProviderMode.GEMINI

        // 1. Try Firebase AI neural TTS (gemini-3.8-flash-tts) first in AUTO or GEMINI mode
        if (preferFirebaseTts &&
            firebaseReady &&
            !firebaseAiRejectedForSession &&
            !firebaseNeuralTtsRejectedForSession
        ) {
            val firebaseTts = try {
                val model = if (voiceGender == VoiceGender.FEMALE) femaleNeuralTtsModel else maleNeuralTtsModel
                val prompt = "Read aloud in a warm, natural, human conversational voice matching the script/language ($languageHint): $cleanText"
                val response = withTimeout(25_000L) {
                    model.generateContent(prompt)
                }
                val audioPart = response.candidates
                    .firstOrNull()
                    ?.content
                    ?.parts
                    ?.filterIsInstance<InlineDataPart>()
                    ?.firstOrNull()
                val rawPcm = audioPart?.inlineData
                if (rawPcm == null || rawPcm.isEmpty()) {
                    Result.failure(IllegalStateException("Empty Gemini TTS audio"))
                } else {
                    val mimeRate = Regex("rate=(\\d{4,5})", RegexOption.IGNORE_CASE)
                        .find(audioPart.mimeType)
                        ?.groupValues
                        ?.getOrNull(1)
                        ?.toIntOrNull()
                        ?: VoiceAudioController.GEMINI_TTS_SAMPLE_RATE
                    val (cleanPcm, resolvedRate) = VoiceAudioMath.unwrapWavIfPresent(rawPcm, mimeRate)
                    Result.success(TtsAudioPayload(cleanPcm, resolvedRate))
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (isAuthOrAppCheckError(e)) {
                    firebaseNeuralTtsRejectedForSession = true
                }
                Log.w(TAG, "Gemini neural TTS unavailable, checking Worker /api/tts fallback", e)
                Result.failure(IllegalStateException(sanitizeOnlineError(e.localizedMessage ?: "Neural TTS failed")))
            }
            if (firebaseTts.isSuccess) {
                return firebaseTts
            }
        }

        // 2. Fallback (or direct route in OPENAI / CLOUDFLARE_WORKER mode) to Cloudflare Worker /api/tts
        if (!workerTtsUnavailableForSession) {
            val ttsProvider = when (settings.aiProviderMode) {
                AiProviderMode.OPENAI -> "openai"
                AiProviderMode.GEMINI -> "gemini"
                else -> "auto"
            }
            return synthesizeViaCloudflareWorker(
                baseUrl = settings.workerEndpoint,
                authToken = settings.workerAuthToken,
                text = cleanText,
                gender = voiceGender,
                languageHint = languageHint,
                providerKey = ttsProvider
            )
        }

        return Result.failure(IllegalStateException("Neural TTS unavailable"))
    }

    private suspend fun synthesizeViaCloudflareWorker(
        baseUrl: String,
        authToken: String,
        text: String,
        gender: VoiceGender,
        languageHint: String,
        providerKey: String = "auto"
    ): Result<TtsAudioPayload> = withContext(Dispatchers.IO) {
        try {
            val endpoint = UltraSettings.buildWorkerEndpointUrl(baseUrl, "/api/tts")
            val effectiveToken = runCatching { requireWorkerToken(authToken) }.getOrElse { err ->
                workerTtsUnavailableForSession = true
                return@withContext Result.failure(err)
            }
            val bodyJson = JSONObject().apply {
                put("text", text)
                put("gender", gender.name)
                put("language", languageHint)
                put("provider", providerKey)
            }
            val reqBuilder = Request.Builder()
                .url(endpoint)
                .post(bodyJson.toString().toRequestBody("application/json; charset=utf-8".toMediaType()))
            attachWorkerHeaders(reqBuilder, effectiveToken)
            httpClient.newCall(reqBuilder.build()).execute().use { response ->
                val raw = response.body?.string().orEmpty()
                if (!response.isSuccessful) {
                    if (response.code in setOf(401, 403, 404, 405, 501, 503)) {
                        workerTtsUnavailableForSession = true
                    }
                    val parsedErr = parseWorkerError(response.code, raw)
                    if (response.code == 401 || response.code == 403) {
                        _workerHealthSnapshot.value = _workerHealthSnapshot.value.copy(
                            checked = true,
                            workerConnected = true,
                            authVerified = false,
                            statusMessage = parsedErr
                        )
                    }
                    return@withContext Result.failure(IllegalStateException(parsedErr))
                }
                val obj = JSONObject(raw)
                val audioB64 = obj.optString("audioBase64", "").trim()
                if (!obj.optBoolean("ok", true) || audioB64.isBlank()) {
                    val errorType = obj.optString("errorType", "")
                    if (obj.optBoolean("fallback", false) &&
                        errorType in setOf("config", "auth", "unsupported")
                    ) {
                        workerTtsUnavailableForSession = true
                    }
                    return@withContext Result.failure(IllegalStateException("Worker TTS empty"))
                }
                val decoded = Base64.decode(audioB64, Base64.DEFAULT)
                if (decoded.isEmpty()) {
                    Result.failure(IllegalStateException("Decoded TTS empty"))
                } else {
                    val hintRate = obj.optInt("sampleRate", VoiceAudioController.GEMINI_TTS_SAMPLE_RATE)
                        .coerceIn(8_000, 48_000)
                    val (cleanPcm, resolvedRate) = VoiceAudioMath.unwrapWavIfPresent(decoded, hintRate)
                    Result.success(TtsAudioPayload(cleanPcm, resolvedRate))
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    suspend fun transcribeMultilingualAudio(
        wavBytes: ByteArray,
        languageHint: String = "Auto"
    ): Result<Pair<String, String>> {
        if (wavBytes.size <= 44) {
            return Result.failure(IllegalArgumentException("Empty audio buffer"))
        }
        if (networkMonitor != null && !networkMonitor.checkCurrentConnectivity()) {
            val msg = "No internet connection"
            _onlineDiagnostic.value = msg
            return Result.failure(IllegalStateException(msg))
        }
        val settings = settingsRepository.settingsFlow.first()
        val firebaseReady = runCatching { FirebaseApp.getInstance() }.isSuccess
        val preferFirebase = settings.aiProviderMode == AiProviderMode.AUTO ||
            settings.aiProviderMode == AiProviderMode.GEMINI

        // In AUTO or GEMINI, prioritize Firebase AI Logic multilingual transcription first, falling back to Worker
        if (preferFirebase && firebaseReady && !firebaseAiRejectedForSession) {
            val firebaseRes = transcribeViaFirebaseAi(wavBytes, languageHint)
            if (firebaseRes.isSuccess) {
                return firebaseRes
            }
        }

        return transcribeViaCloudflareWorker(
            baseUrl = settings.workerEndpoint,
            authToken = settings.workerAuthToken,
            wavBytes = wavBytes,
            languageHint = languageHint,
            providerKey = settings.aiProviderMode.workerProviderKey
        )
    }

    private suspend fun transcribeViaFirebaseAi(
        wavBytes: ByteArray,
        languageHint: String
    ): Result<Pair<String, String>> {
        return try {
            val response = withTimeout(30_000L) {
                audioTranscriberModel.generateContent(
                    content {
                        inlineData(wavBytes, "audio/wav")
                        text(
                            "Transcribe this user voice command verbatim in the exact spoken language(s) " +
                                "(English, Bengali in Bengali script or Banglish, Hindi in Devanagari or Hinglish, or mixed code-switching). " +
                                "User language preference hint: $languageHint. " +
                                "If the clip contains only background noise, fan hum, silence, or unclear audio, return an empty transcript string."
                        )
                    }
                )
            }
            val raw = response.text ?: return Result.failure(IllegalStateException("Empty transcription"))
            val obj = JSONObject(raw)
            val transcript = obj.optString("transcript", "").trim()
            val lang = obj.optString("detectedLanguage", "en").trim().ifBlank { "en" }
            _onlineDiagnostic.value = "Connected (Multilingual Audio)"
            Result.success(transcript to lang)
        } catch (e: CancellationException) {
            throw e
        } catch (e: TimeoutCancellationException) {
            val msg = "Audio transcription timed out"
            _onlineDiagnostic.value = msg
            Result.failure(IllegalStateException(msg))
        } catch (e: Exception) {
            if (isAuthOrAppCheckError(e)) {
                firebaseAiRejectedForSession = true
            }
            val msg = sanitizeOnlineError(e.localizedMessage ?: "Audio transcription failed")
            _onlineDiagnostic.value = msg
            Result.failure(IllegalStateException(msg))
        }
    }

    private suspend fun transcribeViaCloudflareWorker(
        baseUrl: String,
        authToken: String,
        wavBytes: ByteArray,
        languageHint: String,
        providerKey: String = "auto"
    ): Result<Pair<String, String>> = withContext(Dispatchers.IO) {
        try {
            val endpoint = UltraSettings.buildWorkerEndpointUrl(baseUrl, "/api/transcribe")
            val effectiveToken = runCatching { requireWorkerToken(authToken) }.getOrElse { err ->
                val msg = sanitizeOnlineError(err.message ?: MISSING_WORKER_TOKEN_MSG)
                _onlineDiagnostic.value = msg
                _workerHealthSnapshot.value = _workerHealthSnapshot.value.copy(
                    checked = true,
                    authVerified = false,
                    statusMessage = msg
                )
                return@withContext Result.failure(err)
            }
            val audioB64 = Base64.encodeToString(wavBytes, Base64.NO_WRAP)
            val bodyJson = JSONObject().apply {
                put("audioBase64", audioB64)
                put("mimeType", "audio/wav")
                put("language", languageHint)
                put("provider", providerKey)
            }
            val reqBuilder = Request.Builder()
                .url(endpoint)
                .post(bodyJson.toString().toRequestBody("application/json; charset=utf-8".toMediaType()))
            attachWorkerHeaders(reqBuilder, effectiveToken)
            httpClient.newCall(reqBuilder.build()).execute().use { response ->
                val raw = response.body?.string().orEmpty()
                if (!response.isSuccessful) {
                    val friendlyErr = parseWorkerError(response.code, raw)
                    _onlineDiagnostic.value = friendlyErr
                    if (response.code == 401 || response.code == 403) {
                        _workerHealthSnapshot.value = _workerHealthSnapshot.value.copy(
                            checked = true,
                            workerConnected = true,
                            authVerified = false,
                            statusMessage = friendlyErr
                        )
                    }
                    return@withContext Result.failure(IllegalStateException(friendlyErr))
                }
                val obj = JSONObject(raw)
                if (!obj.optBoolean("ok", true)) {
                    val err = sanitizeOnlineError(obj.optString("error", "Gateway transcribe error"))
                    _onlineDiagnostic.value = err
                    return@withContext Result.failure(IllegalStateException(err))
                }
                val transcript = obj.optString("transcript", obj.optString("text", "")).trim()
                val lang = obj.optString("detectedLanguage", "en").trim().ifBlank { "en" }
                _onlineDiagnostic.value = "Connected (Worker Audio)"
                Result.success(transcript to lang)
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            val msg = sanitizeOnlineError(e.message ?: "Worker transcribe failed")
            _onlineDiagnostic.value = msg
            Result.failure(IllegalStateException(msg))
        }
    }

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
        awarenessContext: String = ""
    ): Result<Pair<String, ReasoningDecision>> {
        if (networkMonitor != null && !networkMonitor.checkCurrentConnectivity()) {
            val msg = "No internet connection"
            _onlineDiagnostic.value = msg
            return Result.failure(IllegalStateException(msg))
        }
        val settings = settingsRepository.settingsFlow.first()
        val effectiveModel = resolveEffectiveModel(settings.aiSpeedProfile, settings.geminiModel)
        val timeoutMs = resolveTimeoutMs(settings.aiSpeedProfile)
        val prompt = buildPlannerPrompt(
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

        return routePlannerCall(
            mode = settings.aiProviderMode,
            effectiveModel = effectiveModel,
            timeoutMs = timeoutMs,
            prompt = prompt,
            workerUrl = settings.workerEndpoint,
            workerToken = settings.workerAuthToken,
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

    suspend fun planNextInAppStep(
        goal: String,
        completedSteps: List<String>,
        screenContext: String,
        toolCatalogJson: String,
        languageLabel: String
    ): Result<Pair<String, ReasoningDecision>> {
        if (networkMonitor != null && !networkMonitor.checkCurrentConnectivity()) {
            val msg = "No internet connection"
            _onlineDiagnostic.value = msg
            return Result.failure(IllegalStateException(msg))
        }
        val settings = settingsRepository.settingsFlow.first()
        val effectiveModel = resolveEffectiveModel(settings.aiSpeedProfile, settings.geminiModel)
        val timeoutMs = resolveTimeoutMs(settings.aiSpeedProfile)
        val prompt = """
You are ULTRA AI's autonomous Jarvis In-App Control Agent.
User Goal: $goal
Preferred Language: $languageLabel
Completed Steps So Far:
${if (completedSteps.isEmpty()) "None" else completedSteps.joinToString("\n") { "- $it" }}

Current Live Screen UI Elements:
$screenContext

Available Registered Tools (JSON):
$toolCatalogJson

Instructions:
- Examine the live UI elements carefully to decide the NEXT immediate in-app action (`click_ui_element`, `type_text` with `submit=true` for search/send boxes, `scroll_screen`, `press_back`, or `navigate_system`).
- If the user goal is now satisfied or cannot proceed further safely, return an empty `toolCalls` array (`[]`), set `nextActionNeeded = false`, and explain the result warmly in `reply`.
- If another screen observation + step is needed after executing your chosen tool(s), set `nextActionNeeded = true`.
        """.trimIndent()

        return routePlannerCall(
            mode = settings.aiProviderMode,
            effectiveModel = effectiveModel,
            timeoutMs = timeoutMs,
            prompt = prompt,
            workerUrl = settings.workerEndpoint,
            workerToken = settings.workerAuthToken,
            userMessage = "Continue autonomous task: $goal\nCompleted: ${completedSteps.joinToString("; ")}\nScreen: $screenContext",
            history = emptyList(),
            toolCatalogJson = toolCatalogJson,
            screenContext = screenContext,
            languageLabel = languageLabel
        )
    }

    private suspend fun routePlannerCall(
        mode: AiProviderMode,
        effectiveModel: String,
        timeoutMs: Long,
        prompt: String,
        workerUrl: String,
        workerToken: String,
        userMessage: String,
        history: List<Pair<String, String>>,
        toolCatalogJson: String,
        screenContext: String,
        languageLabel: String,
        personalityDirective: String = "",
        memoryContext: String = "",
        awarenessContext: String = ""
    ): Result<Pair<String, ReasoningDecision>> {
        return when (mode) {
            AiProviderMode.CLOUDFLARE_WORKER,
            AiProviderMode.OPENAI -> {
                callCloudflareWorkerAgent(
                    baseUrl = workerUrl,
                    authToken = workerToken,
                    effectiveModel = effectiveModel,
                    userMessage = userMessage,
                    history = history,
                    toolCatalogJson = toolCatalogJson,
                    screenContext = screenContext,
                    languageLabel = languageLabel,
                    personalityDirective = personalityDirective,
                    memoryContext = memoryContext,
                    awarenessContext = awarenessContext,
                    providerKey = mode.workerProviderKey
                )
            }
            AiProviderMode.GEMINI,
            AiProviderMode.AUTO -> {
                val firebaseReady = runCatching { FirebaseApp.getInstance() }.isSuccess
                if (firebaseReady && !firebaseAiRejectedForSession) {
                    val firebaseRes = callFirebaseAiPlanner(effectiveModel, timeoutMs, prompt)
                    if (firebaseRes.isSuccess) {
                        return firebaseRes
                    }
                    if (networkMonitor != null && !networkMonitor.checkCurrentConnectivity()) {
                        return firebaseRes
                    }
                    return callCloudflareWorkerAgent(
                        baseUrl = workerUrl,
                        authToken = workerToken,
                        effectiveModel = effectiveModel,
                        userMessage = userMessage,
                        history = history,
                        toolCatalogJson = toolCatalogJson,
                        screenContext = screenContext,
                        languageLabel = languageLabel,
                        personalityDirective = personalityDirective,
                        memoryContext = memoryContext,
                        awarenessContext = awarenessContext,
                        providerKey = mode.workerProviderKey
                    ).recoverCatching { gwErr ->
                        val fbErr = firebaseRes.exceptionOrNull()?.message ?: "Firebase AI unavailable"
                        throw IllegalStateException("Online AI unavailable ($fbErr; Worker: ${gwErr.message})")
                    }
                }
                callCloudflareWorkerAgent(
                    baseUrl = workerUrl,
                    authToken = workerToken,
                    effectiveModel = effectiveModel,
                    userMessage = userMessage,
                    history = history,
                    toolCatalogJson = toolCatalogJson,
                    screenContext = screenContext,
                    languageLabel = languageLabel,
                    personalityDirective = personalityDirective,
                    memoryContext = memoryContext,
                    awarenessContext = awarenessContext,
                    providerKey = mode.workerProviderKey
                )
            }
        }
    }

    suspend fun callFirebaseGeminiTyped(
        configuredModel: String,
        timeoutMs: Long,
        prompt: String
    ): Pair<String, ReasoningDecision> {
        val firebaseReady = runCatching { FirebaseApp.getInstance() }.isSuccess
        if (!firebaseReady || firebaseAiRejectedForSession) {
            throw BrainEngineException(
                BrainEngineId.GEMINI,
                BrainErrorType.PROVIDER_DISABLED,
                message = if (firebaseAiRejectedForSession) "Firebase Gemini rejected for this session" else "Firebase AI not initialized"
            )
        }
        val model = when (configuredModel) {
            "gemini-3.5-flash-lite" -> liteGeminiPlanner
            "gemini-4-argon" -> argonGeminiPlanner
            else -> defaultGeminiPlanner
        }
        return try {
            val response = withTimeout(timeoutMs) {
                model.generateContent(prompt)
            }
            val rawJson = response.text ?: throw BrainEngineException(
                BrainEngineId.GEMINI,
                BrainErrorType.INVALID_RESPONSE,
                message = "Gemini returned an empty response."
            )
            val decision = parseDecisionJson(rawJson)
            val label = "Online • $configuredModel"
            _lastUsedProvider.value = "Gemini ($configuredModel)"
            _onlineDiagnostic.value = "Connected ($label)"
            label to decision
        } catch (e: TimeoutCancellationException) {
            val msg = "Gemini timed out after ${timeoutMs / 1000}s"
            _onlineDiagnostic.value = msg
            throw BrainEngineException(BrainEngineId.GEMINI, BrainErrorType.TIMEOUT, message = msg, cause = e)
        } catch (e: CancellationException) {
            throw e
        } catch (be: BrainEngineException) {
            throw be
        } catch (e: Throwable) {
            if (isAuthOrAppCheckError(e)) {
                firebaseAiRejectedForSession = true
            }
            val classified = BrainErrorClassifier.classifyThrowable(BrainEngineId.GEMINI, e)
            _onlineDiagnostic.value = classified.message
            throw classified
        }
    }

    suspend fun callWorkerProviderTyped(
        providerKey: String,
        workerUrl: String,
        authToken: String,
        effectiveModel: String,
        userMessage: String,
        history: List<Pair<String, String>>,
        toolCatalogJson: String,
        screenContext: String,
        languageLabel: String,
        personalityDirective: String = "",
        memoryContext: String = "",
        awarenessContext: String = ""
    ): Pair<String, ReasoningDecision> = withContext(Dispatchers.IO) {
        val engineId = when (providerKey.lowercase()) {
            "openai" -> BrainEngineId.OPENAI
            "gemini" -> BrainEngineId.GEMINI
            "modal", "deepseek", "openai_compatible" -> BrainEngineId.OLLAMA
            else -> BrainEngineId.WORKERS_AI
        }
        val endpoint = UltraSettings.buildWorkerEndpointUrl(workerUrl, "/api/voice")
        val effectiveToken = try {
            requireWorkerToken(authToken)
        } catch (err: Throwable) {
            throw BrainEngineException(
                engineId,
                BrainErrorType.AUTHENTICATION_FAILED,
                401,
                BrainErrorClassifier.redactSensitive(err.message ?: MISSING_WORKER_TOKEN_MSG),
                err
            )
        }
        val trimmedMessage = userMessage.trim()
        val dedupedHistory = history.takeLast(10).let { list ->
            val last = list.lastOrNull()
            if (last != null && last.first.equals("user", ignoreCase = true) && last.second.trim() == trimmedMessage) {
                list.dropLast(1)
            } else list
        }
        val historyArray = JSONArray().apply {
            dedupedHistory.forEach { (role, content) ->
                put(JSONObject().put("role", role).put("content", content.take(1500)))
            }
        }
        val bodyJson = JSONObject().apply {
            put("message", userMessage)
            put("prompt", userMessage)
            put("provider", providerKey.ifBlank { "workers_ai" })
            put("freeFirst", providerKey == "workers_ai" || providerKey == "modal")
            put("model", effectiveModel)
            put("language", languageLabel)
            put("history", historyArray)
            put("tools", toolCatalogJson)
            if (screenContext.isNotBlank()) put("screenContext", screenContext)
            if (personalityDirective.isNotBlank()) put("personality", personalityDirective)
            if (memoryContext.isNotBlank() && memoryContext != "None") put("memoryContext", memoryContext)
            if (awarenessContext.isNotBlank()) put("awarenessContext", awarenessContext)
        }
        val reqBuilder = Request.Builder()
            .url(endpoint)
            .post(bodyJson.toString().toRequestBody("application/json; charset=utf-8".toMediaType()))
        attachWorkerHeaders(reqBuilder, effectiveToken)
        try {
            httpClient.newCall(reqBuilder.build()).execute().use { response ->
                val raw = response.body?.string().orEmpty()
                if (!response.isSuccessful) {
                    val obj = runCatching { JSONObject(raw) }.getOrNull()
                    val normHint = obj?.optString("normalizedError", "").orEmpty()
                    val msg = parseWorkerError(response.code, raw)
                    _onlineDiagnostic.value = msg
                    throw BrainErrorClassifier.classifyHttpAndMessage(engineId, response.code, msg, normHint)
                }
                val parsed = parseWorkerAgentResponse(raw)
                return@use parsed.getOrElse { err ->
                    throw BrainEngineException(
                        engineId,
                        BrainErrorType.INVALID_RESPONSE,
                        response.code,
                        BrainErrorClassifier.redactSensitive(err.message ?: "Invalid worker response"),
                        err
                    )
                }.also { (label, _) ->
                    _lastUsedProvider.value = label.removePrefix("Online • ")
                    _lastStreamProvider.value = label
                    _onlineDiagnostic.value = "Connected ($label)"
                }
            }
        } catch (ce: CancellationException) {
            throw ce
        } catch (be: BrainEngineException) {
            throw be
        } catch (t: Throwable) {
            throw BrainErrorClassifier.classifyThrowable(engineId, t)
        }
    }

    fun buildSharedPlannerPrompt(
        userMessage: String,
        history: List<Pair<String, String>>,
        memoryContext: String,
        toolCatalogJson: String,
        screenContext: String,
        languageLabel: String,
        speedProfile: AiSpeedProfile,
        userDisplayName: String,
        personalityDirective: String = "",
        awarenessContext: String = ""
    ): String = buildPlannerPrompt(
        userMessage = userMessage,
        history = history,
        memoryContext = memoryContext,
        toolCatalogJson = toolCatalogJson,
        screenContext = screenContext,
        languageLabel = languageLabel,
        speedProfile = speedProfile,
        userDisplayName = userDisplayName,
        personalityDirective = personalityDirective,
        awarenessContext = awarenessContext
    )

    fun parseDecisionFromTextOrJson(rawOutput: String, providerLabel: String): Pair<String, ReasoningDecision> {
        val trimmed = rawOutput.trim()
        val parsed = runCatching {
            val jsonCandidate = when {
                trimmed.startsWith("{") -> trimmed
                trimmed.contains("{") && trimmed.contains("}") -> {
                    val start = trimmed.indexOf('{')
                    val end = trimmed.lastIndexOf('}')
                    if (start in 0 until end) trimmed.substring(start, end + 1) else ""
                }
                else -> ""
            }
            if (jsonCandidate.isNotBlank()) {
                val obj = JSONObject(jsonCandidate)
                if (obj.has("reply") || obj.has("toolCalls")) {
                    return@runCatching parseDecisionJson(jsonCandidate)
                }
            }
            null
        }.getOrNull()
        val decision = parsed ?: ReasoningDecision(
            thoughtSummary = "Analyzed via $providerLabel",
            directReply = trimmed.ifBlank { "Ready." },
            plannedTools = emptyList(),
            nextActionNeeded = false
        )
        return providerLabel to decision
    }

    private suspend fun callFirebaseAiPlanner(
        configuredModel: String,
        timeoutMs: Long,
        prompt: String
    ): Result<Pair<String, ReasoningDecision>> {
        val firebaseReady = runCatching { FirebaseApp.getInstance() }.isSuccess
        if (!firebaseReady) {
            val msg = "Firebase AI not initialized"
            _onlineDiagnostic.value = msg
            return Result.failure(IllegalStateException(msg))
        }
        val model = when (configuredModel) {
            "gemini-3.5-flash-lite" -> liteGeminiPlanner
            "gemini-4-argon" -> argonGeminiPlanner
            else -> defaultGeminiPlanner
        }
        return try {
            val response = withTimeout(timeoutMs) {
                model.generateContent(prompt)
            }
            val rawJson = response.text ?: return Result.failure(IllegalStateException("Gemini returned an empty response."))
            val decision = parseDecisionJson(rawJson)
            val label = "Online • $configuredModel"
            _lastUsedProvider.value = "Gemini ($configuredModel)"
            _onlineDiagnostic.value = "Connected ($label)"
            Result.success(label to decision)
        } catch (e: TimeoutCancellationException) {
            val msg = "Online AI timed out after ${timeoutMs / 1000}s"
            _onlineDiagnostic.value = msg
            Log.e(TAG, msg, e)
            Result.failure(IllegalStateException(msg))
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            if (isAuthOrAppCheckError(e)) {
                firebaseAiRejectedForSession = true
            }
            val msg = sanitizeOnlineError(e.localizedMessage ?: "Firebase AI error")
            _onlineDiagnostic.value = msg
            Log.e(TAG, "Firebase AI Logic request failed", e)
            Result.failure(IllegalStateException(msg))
        }
    }

    private suspend fun callCloudflareWorkerAgent(
        baseUrl: String,
        authToken: String,
        effectiveModel: String,
        userMessage: String,
        history: List<Pair<String, String>>,
        toolCatalogJson: String,
        screenContext: String,
        languageLabel: String,
        personalityDirective: String = "",
        memoryContext: String = "",
        awarenessContext: String = "",
        providerKey: String = "auto"
    ): Result<Pair<String, ReasoningDecision>> = withContext(Dispatchers.IO) {
        val trimmedMessage = userMessage.trim()
        val dedupedHistory = history
            .takeLast(10)
            .let { list ->
                val last = list.lastOrNull()
                if (last != null &&
                    last.first.equals("user", ignoreCase = true) &&
                    last.second.trim() == trimmedMessage
                ) {
                    list.dropLast(1)
                } else {
                    list
                }
            }
        val endpoint = UltraSettings.buildWorkerEndpointUrl(baseUrl, "/api/voice")
        val effectiveToken = runCatching { requireWorkerToken(authToken) }.getOrElse { err ->
            val msg = sanitizeOnlineError(err.message ?: MISSING_WORKER_TOKEN_MSG)
            _onlineDiagnostic.value = msg
            _workerHealthSnapshot.value = _workerHealthSnapshot.value.copy(
                checked = true,
                authVerified = false,
                statusMessage = msg
            )
            return@withContext Result.failure(err)
        }
        val historyArray = JSONArray().apply {
            dedupedHistory.forEach { (role, content) ->
                put(JSONObject().put("role", role).put("content", content.take(1500)))
            }
        }
        val bodyJson = JSONObject().apply {
            put("message", userMessage)
            put("prompt", userMessage)
            put("provider", providerKey.ifBlank { "auto" })
            put("model", effectiveModel)
            put("language", languageLabel)
            put("history", historyArray)
            put("tools", toolCatalogJson)
            if (screenContext.isNotBlank()) {
                put("screenContext", screenContext)
            }
            if (personalityDirective.isNotBlank()) {
                put("personality", personalityDirective)
            }
            if (memoryContext.isNotBlank() && memoryContext != "None") {
                put("memoryContext", memoryContext)
            }
            if (awarenessContext.isNotBlank()) {
                put("awarenessContext", awarenessContext)
            }
        }
        val bodyStr = bodyJson.toString()

        var attempt = 0
        val maxAttempts = 2 // 1 initial attempt + 1 bounded retry strictly for transient network/5xx errors
        while (attempt < maxAttempts) {
            attempt++
            try {
                val reqBuilder = Request.Builder()
                    .url(endpoint)
                    .post(bodyStr.toRequestBody("application/json; charset=utf-8".toMediaType()))
                attachWorkerHeaders(reqBuilder, effectiveToken)
                httpClient.newCall(reqBuilder.build()).execute().use { response ->
                    val raw = response.body?.string().orEmpty()
                    if (!response.isSuccessful) {
                        val transientStatus = response.code in setOf(500, 502, 504)
                        if (transientStatus && attempt < maxAttempts &&
                            (networkMonitor == null || networkMonitor.checkCurrentConnectivity())
                        ) {
                            delay(350L)
                            return@use
                        }
                        val friendlyErr = parseWorkerError(response.code, raw)
                        _onlineDiagnostic.value = friendlyErr
                        if (response.code == 401 || response.code == 403 || response.code == 503) {
                            _workerHealthSnapshot.value = _workerHealthSnapshot.value.copy(
                                checked = true,
                                workerConnected = true,
                                authVerified = false,
                                statusMessage = friendlyErr
                            )
                        }
                        return@withContext Result.failure(IllegalStateException(friendlyErr))
                    }
                    val parsed = parseWorkerAgentResponse(raw)
                    parsed.onSuccess { (label, _) ->
                        _lastUsedProvider.value = label.removePrefix("Online • ")
                        _lastStreamProvider.value = label
                        _onlineDiagnostic.value = "Connected ($label)"
                        _workerHealthSnapshot.value = _workerHealthSnapshot.value.copy(
                            checked = true,
                            workerConnected = true,
                            authVerified = true
                        )
                    }.onFailure { err ->
                        _onlineDiagnostic.value = sanitizeOnlineError(err.message ?: "Gateway error")
                    }
                    return@withContext parsed
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: IOException) {
                if (attempt < maxAttempts &&
                    (networkMonitor == null || networkMonitor.checkCurrentConnectivity())
                ) {
                    delay(350L)
                    continue
                }
                val msg = sanitizeOnlineError("Cloudflare Worker unreachable: ${e.message ?: "network error"}")
                _onlineDiagnostic.value = msg
                _workerHealthSnapshot.value = _workerHealthSnapshot.value.copy(
                    checked = true,
                    workerConnected = false,
                    authVerified = false,
                    statusMessage = msg
                )
                Log.w(TAG, msg)
                return@withContext Result.failure(IllegalStateException(msg))
            } catch (e: Exception) {
                val msg = sanitizeOnlineError("Cloudflare Worker error: ${e.message ?: "unexpected error"}")
                _onlineDiagnostic.value = msg
                Log.w(TAG, msg)
                return@withContext Result.failure(IllegalStateException(msg))
            }
        }
        return@withContext Result.failure(IllegalStateException("Cloudflare Worker unreachable"))
    }

    suspend fun testWorkerHealth(baseUrl: String, authToken: String): Result<String> = withContext(Dispatchers.IO) {
        runCatching {
            val healthUrl = UltraSettings.buildWorkerEndpointUrl(baseUrl, "/health")
            val statusUrl = "${UltraSettings.buildWorkerEndpointUrl(baseUrl, "/api/status")}?probe=true"

            var version = "3.x"
            var statusText = "online"
            var authReady = false
            var aiReady = false
            var geminiReady = false
            var openAiReady = false
            var kvReady = false

            val healthReq = Request.Builder().url(healthUrl).get().build()
            httpClient.newCall(healthReq).execute().use { response ->
                val raw = response.body?.string().orEmpty()
                if (!response.isSuccessful) {
                    val errMsg = parseWorkerError(response.code, raw)
                    _workerHealthSnapshot.value = WorkerHealthSnapshot(
                        checked = true,
                        workerConnected = false,
                        authVerified = false,
                        statusMessage = errMsg
                    )
                    throw IllegalStateException(errMsg)
                }
                val json = runCatching { JSONObject(raw) }.getOrNull()
                if (json != null) {
                    val providers = json.optJSONObject("providers")
                    aiReady = json.optBoolean("workersAiConfigured", json.optBoolean("aiConfigured", providers?.optBoolean("workersAi") ?: false))
                    geminiReady = json.optBoolean("geminiConfigured", providers?.optBoolean("gemini") ?: false)
                    openAiReady = json.optBoolean("openaiConfigured", providers?.optBoolean("openai") ?: false)
                    kvReady = json.optBoolean("kvConfigured", false)
                    authReady = json.optBoolean("authConfigured", false)
                    version = json.optString("version", "").ifBlank { "3.x" }
                    statusText = json.optString("status", "online").ifBlank { "online" }
                }
            }

            val effectiveToken = runCatching { requireWorkerToken(authToken) }.getOrElse { err ->
                val msg = sanitizeOnlineError(err.message ?: "Worker v$version reachable, but authentication token missing")
                _workerHealthSnapshot.value = WorkerHealthSnapshot(
                    checked = true,
                    workerConnected = true,
                    authVerified = false,
                    authConfiguredOnServer = authReady,
                    geminiConnected = geminiReady,
                    workersAiConnected = aiReady,
                    openaiConnected = openAiReady,
                    kvConnected = kvReady,
                    version = version,
                    statusMessage = msg
                )
                throw err
            }

            val statusReqBuilder = Request.Builder().url(statusUrl).get()
            attachWorkerHeaders(statusReqBuilder, effectiveToken)
            httpClient.newCall(statusReqBuilder.build()).execute().use { authResponse ->
                val authRaw = authResponse.body?.string().orEmpty()
                if (!authResponse.isSuccessful) {
                    val errMsg = parseWorkerError(authResponse.code, authRaw)
                    _workerHealthSnapshot.value = WorkerHealthSnapshot(
                        checked = true,
                        workerConnected = true,
                        authVerified = false,
                        authConfiguredOnServer = authReady,
                        geminiConnected = geminiReady,
                        workersAiConnected = aiReady,
                        openaiConnected = openAiReady,
                        kvConnected = kvReady,
                        version = version,
                        statusMessage = errMsg
                    )
                    throw IllegalStateException(errMsg)
                }
                val parsedStatus = parseWorkerStatusSnapshot(
                    rawBody = authRaw,
                    fallbackVersion = version,
                    fallbackStatusText = statusText,
                    fallbackAuthConfigured = authReady,
                    fallbackAi = aiReady,
                    fallbackGemini = geminiReady,
                    fallbackOpenAi = openAiReady,
                    fallbackKv = kvReady
                )
                if (!parsedStatus.authVerified) {
                    _workerHealthSnapshot.value = parsedStatus
                    throw IllegalStateException(parsedStatus.statusMessage)
                }
                _workerHealthSnapshot.value = parsedStatus
                _onlineDiagnostic.value = "Connected (Worker v${parsedStatus.version} • Auth Verified)"
                return@runCatching parsedStatus.statusMessage
            }
        }.onFailure { err ->
            val cleanErr = sanitizeOnlineError(err.message ?: "Health check failed")
            _onlineDiagnostic.value = cleanErr
            if (!_workerHealthSnapshot.value.checked) {
                _workerHealthSnapshot.value = WorkerHealthSnapshot(
                    checked = true,
                    workerConnected = false,
                    authVerified = false,
                    statusMessage = cleanErr
                )
            }
        }
    }

    override fun streamConversation(
        prompt: String,
        history: List<Pair<String, String>>,
        languageLabel: String
    ): Flow<String> = flow {
        if (networkMonitor != null && !networkMonitor.checkCurrentConnectivity()) {
            val msg = "No internet connection"
            _onlineDiagnostic.value = msg
            throw IllegalStateException(msg)
        }
        val settings = settingsRepository.settingsFlow.first()
        val effectiveModel = resolveEffectiveModel(settings.aiSpeedProfile, settings.geminiModel)
        val timeoutMs = resolveTimeoutMs(settings.aiSpeedProfile)
        val firebaseReady = runCatching { FirebaseApp.getInstance() }.isSuccess
        val preferFirebase = settings.aiProviderMode == AiProviderMode.AUTO ||
            settings.aiProviderMode == AiProviderMode.GEMINI

        // Prioritize Firebase AI Logic in AUTO and GEMINI; fall back to Cloudflare Worker (or route directly in OPENAI/CLOUDFLARE)
        if (preferFirebase && firebaseReady && !firebaseAiRejectedForSession) {
            try {
                streamFromGemini(effectiveModel, timeoutMs, prompt, history, languageLabel).collect { emit(it) }
                return@flow
            } catch (e: Exception) {
                if (e is CancellationException && e !is TimeoutCancellationException) throw e
                Log.w(TAG, "Primary Gemini stream failed, failing over to Cloudflare Worker", e)
            }
        }

        val workerRes = callCloudflareWorkerAgent(
            baseUrl = settings.workerEndpoint,
            authToken = settings.workerAuthToken,
            effectiveModel = effectiveModel,
            userMessage = prompt,
            history = history,
            toolCatalogJson = "[]",
            screenContext = "",
            languageLabel = languageLabel,
            providerKey = settings.aiProviderMode.workerProviderKey
        )
        workerRes.fold(
            onSuccess = { (providerLabel, decision) ->
                _lastStreamProvider.value = providerLabel
                _lastUsedProvider.value = providerLabel.removePrefix("Online • ")
                val prefix = if (decision.thoughtSummary.isNotBlank()) "<thought>${decision.thoughtSummary}</thought>" else ""
                emit(prefix + decision.directReply)
            },
            onFailure = { err -> throw err }
        )
    }

    fun streamFirebaseGemini(
        configuredModel: String,
        timeoutMs: Long,
        prompt: String,
        history: List<Pair<String, String>>,
        languageLabel: String
    ): Flow<String> {
        val firebaseReady = runCatching { FirebaseApp.getInstance() }.isSuccess
        if (!firebaseReady || firebaseAiRejectedForSession) {
            return flow {
                throw BrainEngineException(
                    BrainEngineId.GEMINI,
                    BrainErrorType.PROVIDER_DISABLED,
                    message = "Firebase Gemini unavailable"
                )
            }
        }
        return streamFromGemini(configuredModel, timeoutMs, prompt, history, languageLabel)
    }

    private fun streamFromGemini(
        configuredModel: String,
        timeoutMs: Long,
        prompt: String,
        history: List<Pair<String, String>>,
        languageLabel: String
    ): Flow<String> = flow {
        val model = when (configuredModel) {
            "gemini-3.5-flash-lite" -> liteStreamingModel
            "gemini-4-argon" -> argonStreamingModel
            else -> defaultStreamingModel
        }
        val chatHistory = history.takeLast(12).map { (role, text) ->
            content(if (role == "user") "user" else "model") { text(text) }
        }
        val chat = model.startChat(chatHistory)
        val fullPrompt = "Language preference: $languageLabel (reply in the exact language or mixed style the user uses).\n$prompt"
        val buffer = StringBuilder()
        try {
            withTimeout(timeoutMs) {
                chat.sendMessageStream(fullPrompt).collect { chunk ->
                    val delta = chunk.text.orEmpty()
                    if (delta.isNotEmpty()) {
                        buffer.append(delta)
                        emit(buffer.toString())
                    }
                }
            }
            if (buffer.isBlank()) {
                throw IllegalStateException("Gemini returned an empty stream")
            }
            val label = "Online • $configuredModel"
            _lastStreamProvider.value = label
            _lastUsedProvider.value = "Gemini ($configuredModel)"
            _onlineDiagnostic.value = "Connected ($label)"
        } catch (e: Exception) {
            if (e is CancellationException && e !is TimeoutCancellationException) throw e
            if (isAuthOrAppCheckError(e)) {
                firebaseAiRejectedForSession = true
            }
            throw e
        }
    }

    private fun resolveEffectiveModel(profile: AiSpeedProfile, savedModel: String): String {
        return if (savedModel.isNotBlank()) savedModel else profile.modelId
    }

    private fun resolveTimeoutMs(profile: AiSpeedProfile): Long = when (profile) {
        AiSpeedProfile.TURBO -> 35_000L
        AiSpeedProfile.BALANCED -> 45_000L
        AiSpeedProfile.DEEP_THINK -> 60_000L
    }

    private fun parseWorkerError(code: Int, rawBody: String): String =
        parseWorkerHttpError(code, rawBody)

    private fun sanitizeOnlineError(raw: String): String =
        scrubSensitiveErrorText(raw)

    private fun parseDecisionJson(rawJson: String): ReasoningDecision {
        val json = JSONObject(rawJson)
        val toolCalls = mutableListOf<PlannedToolCall>()
        val array = json.optJSONArray("toolCalls")
        if (array != null) {
            for (i in 0 until array.length()) {
                val obj = array.optJSONObject(i) ?: continue
                val toolId = obj.optString("toolId", "").trim()
                if (toolId.isNotBlank()) {
                    toolCalls += PlannedToolCall(
                        toolId = toolId,
                        args = parseArgsJson(obj.optString("argsJson", "{}")),
                        rationale = obj.optString("rationale", "")
                    )
                }
            }
        }
        return ReasoningDecision(
            thoughtSummary = json.optString("thoughtSummary", ""),
            directReply = json.optString("reply", "").trim().ifBlank { "Ready." },
            plannedTools = toolCalls,
            memoryCandidateTitle = "",
            memoryCandidateContent = "",
            nextActionNeeded = json.optBoolean("nextActionNeeded", false)
        )
    }

    private fun parseArgsJson(argsJson: String): Map<String, String> {
        val map = mutableMapOf<String, String>()
        runCatching {
            val obj = JSONObject(argsJson.ifBlank { "{}" })
            val keys = obj.keys()
            while (keys.hasNext()) {
                val key = keys.next()
                map[key] = obj.opt(key)?.toString().orEmpty()
            }
        }
        return map
    }

    private fun buildPlannerPrompt(
        userMessage: String,
        history: List<Pair<String, String>>,
        memoryContext: String,
        toolCatalogJson: String,
        screenContext: String,
        languageLabel: String,
        speedProfile: AiSpeedProfile,
        userDisplayName: String,
        personalityDirective: String = "",
        awarenessContext: String = ""
    ): String {
        val historyBlock = if (history.isEmpty()) "None" else history.takeLast(10).joinToString("\n") { "${it.first}: ${it.second}" }
        val userNameNote = if (userDisplayName.isNotBlank()) "User's given name: $userDisplayName\n" else ""
        val reasoningInstruction = when (speedProfile) {
            AiSpeedProfile.TURBO -> "Reason crisply and respond rapidly."
            AiSpeedProfile.BALANCED -> "Think analytically and verify dependencies before acting."
            AiSpeedProfile.DEEP_THINK -> "Perform thorough multi-step analysis in thoughtSummary before concluding or planning actions."
        }
        val personaBlock = if (personalityDirective.isNotBlank()) "$personalityDirective\n" else ""
        val awarenessBlock = if (awarenessContext.isNotBlank()) "Device Awareness: $awarenessContext\n" else ""
        return """
You are ULTRA AI, a warm, intelligent, human-like Android assistant and autonomous Jarvis task agent similar to ChatGPT.
${userNameNote}${personaBlock}Voice/Chat Language Mode: $languageLabel.
CRITICAL MIXED-LANGUAGE RULE: Automatically match the exact language or mixed code-switching (English, Bengali বাংলা, Banglish, Hindi हिन्दी, Hinglish) of the User Request, just like ChatGPT. Avoid Markdown symbols like ** or # so voice playback sounds natural.
$reasoningInstruction
$awarenessBlock
For tasks inside an app (e.g. "open YouTube and search...", "open Facebook and scroll...", "open Settings and turn on..."):
- First call `open_app` (or `open_device_settings`) AND set `nextActionNeeded = true` so ULTRA AI waits for the app window, inspects Accessibility nodes, and executes follow-up clicks/typing/scrolling autonomously.
- Use `configure_assistant_voice` if the user asks to change male/female voice, speech rate, personality mode, or assistant name.
- Use `manage_memory` if the user explicitly asks to remember or forget a preference or note.
- Use `deep_research` if the user asks for verified multi-source research with citations.
- Use `read_screen_aloud` when asked to read what is on screen or summarize the visible page/email.
- Use `scroll_screen` with `'down'`, `'up'`, `'left'`, or `'right'`.
- Email safety rules: use `manage_email` (`open_email`, `read_email`, `next_email`, `go_back`, `delete_email`). NEVER delete emails proactively and NEVER bulk-delete emails; only schedule `delete_email` when the user explicitly asks to delete a specific open email (the system will enforce confirmation).
- Context-aware "Next": if user is in an email screen, advance to the next email; if listening to media, skip track; if browsing feeds/videos, scroll or tap Next.
- Never claim you completed a device action unless you schedule the corresponding tool in toolCalls.

Relevant Memory Context:
$memoryContext

Current Screen Context:
$screenContext

Recent Session Conversation:
$historyBlock

Available Registered Tools (JSON):
$toolCatalogJson

User Request:
$userMessage
        """.trimIndent()
    }

    private fun isAuthOrAppCheckError(e: Throwable): Boolean {
        val msg = e.localizedMessage.orEmpty().lowercase()
        return msg.contains("app check") ||
            msg.contains("appcheck") ||
            msg.contains("403") ||
            msg.contains("401") ||
            msg.contains("permission_denied") ||
            msg.contains("unauthenticated") ||
            msg.contains("api key") ||
            msg.contains("not enabled") ||
            msg.contains("firebase app")
    }

    companion object {
        const val GEMINI_TTS_MODEL = "gemini-3.8-flash-tts"
        const val MISSING_WORKER_TOKEN_MSG = "Worker authentication token missing (configure ULTRA_AUTH_TOKEN in Settings or build secrets)"

        suspend fun attachWorkerHeaders(reqBuilder: Request.Builder, bearerToken: String) {
            reqBuilder.header("Authorization", "Bearer $bearerToken")
            reqBuilder.header("X-Ultra-Client", "android/${BuildConfig.VERSION_NAME}")
            val firebaseReady = runCatching { FirebaseApp.getApps(FirebaseApp.getInstance().applicationContext).isNotEmpty() }
                .getOrElse { runCatching { FirebaseApp.getInstance() }.isSuccess }
            if (!firebaseReady) return
            val idToken = runCatching {
                val user = FirebaseAuth.getInstance().currentUser ?: return@runCatching null
                withTimeoutOrNull(1500L) { user.getIdToken(false).await() }?.token
            }.getOrNull()
            if (!idToken.isNullOrBlank()) {
                reqBuilder.header("X-Firebase-Auth", idToken)
            }
            val appCheckToken = runCatching {
                withTimeoutOrNull(1500L) { FirebaseAppCheck.getInstance().getAppCheckToken(false).await() }?.token
            }.getOrNull()
            if (!appCheckToken.isNullOrBlank()) {
                reqBuilder.header("X-Firebase-AppCheck", appCheckToken)
            }
        }

        fun scrubSensitiveErrorText(raw: String): String {
            val clean = raw
                .replace(Regex("Bearer\\s+[A-Za-z0-9._~+/=-]+", RegexOption.IGNORE_CASE), "Bearer [REDACTED]")
                .replace(Regex("\\bAIza[0-9A-Za-z_-]{12,}"), "[REDACTED_KEY]")
                .replace(Regex("\\bsk-[A-Za-z0-9_-]{10,}"), "[REDACTED_KEY]")
                .replace(Regex("\\s+"), " ")
                .trim()
            return clean.take(160).ifBlank { "Online connection error" }
        }

        fun parseWorkerStatusSnapshot(
            rawBody: String,
            fallbackVersion: String = "3.x",
            fallbackStatusText: String = "online",
            fallbackAuthConfigured: Boolean = false,
            fallbackAi: Boolean = false,
            fallbackGemini: Boolean = false,
            fallbackOpenAi: Boolean = false,
            fallbackKv: Boolean = false
        ): WorkerHealthSnapshot {
            val authJson = runCatching { JSONObject(rawBody) }.getOrNull()
            val version = authJson?.optString("version", "")?.ifBlank { fallbackVersion } ?: fallbackVersion
            val statusText = authJson?.optString("status", "")?.ifBlank { fallbackStatusText } ?: fallbackStatusText
            val verified = authJson?.optBoolean("ok", true) ?: true
            val bindings = authJson?.optJSONObject("bindings")
            val probe = authJson?.optJSONObject("probe")
            val hasProbe = probe != null
            val probeProviders = probe?.optJSONObject("providers")

            val d1Connected = if (hasProbe) {
                probe?.optJSONObject("d1")?.optBoolean("ok", false) ?: false
            } else {
                bindings?.optBoolean("d1Database", false) ?: false
            }
            val kvConnected = if (hasProbe) {
                probe?.optJSONObject("kv")?.optBoolean("ok", false) ?: false
            } else {
                bindings?.optBoolean("kvRateLimit", fallbackKv) ?: fallbackKv
            }
            val geminiVerified = if (hasProbe) {
                probeProviders?.optJSONObject("gemini")?.optBoolean("ok", false) ?: false
            } else {
                bindings?.optBoolean("geminiConfigured", fallbackGemini) ?: fallbackGemini
            }
            val openAiVerified = if (hasProbe) {
                probeProviders?.optJSONObject("openai")?.optBoolean("ok", false) ?: false
            } else {
                bindings?.optBoolean("openaiConfigured", fallbackOpenAi) ?: fallbackOpenAi
            }
            val workersAiVerified = if (hasProbe) {
                probeProviders?.optJSONObject("workers_ai")?.optBoolean("ok", false) ?: false
            } else {
                bindings?.optBoolean("workersAi", fallbackAi) ?: fallbackAi
            }
            val modalVerified = if (hasProbe) {
                probeProviders?.optJSONObject("modal")?.optBoolean("ok", false) ?: false
            } else {
                bindings?.optBoolean("modalConfigured", false) ?: false
            }
            val cloudMemoryReady = (bindings?.optBoolean("cloudMemoryReady", false) ?: false) && d1Connected

            if (!verified) {
                val errMsg = scrubSensitiveErrorText(
                    authJson?.optString("error", "Authentication verification failed")
                        ?: "Authentication verification failed"
                )
                return WorkerHealthSnapshot(
                    checked = true,
                    workerConnected = true,
                    authVerified = false,
                    authConfiguredOnServer = fallbackAuthConfigured,
                    geminiConnected = geminiVerified,
                    workersAiConnected = workersAiVerified,
                    openaiConnected = openAiVerified,
                    d1DatabaseConnected = d1Connected,
                    kvConnected = kvConnected,
                    liveProbed = hasProbe,
                    cloudMemoryReady = cloudMemoryReady,
                    version = version,
                    statusMessage = errMsg,
                    modalConnected = modalVerified
                )
            }

            val probeTag = if (hasProbe) "Live Verified" else "Bindings"
            val summary = "v$version, Status=$statusText, Auth=Verified, Mode=$probeTag, AI=$workersAiVerified, Modal=$modalVerified, Gemini=$geminiVerified, OpenAI=$openAiVerified, D1=$d1Connected, KV=$kvConnected"
            return WorkerHealthSnapshot(
                checked = true,
                workerConnected = true,
                authVerified = true,
                authConfiguredOnServer = fallbackAuthConfigured,
                geminiConnected = geminiVerified,
                workersAiConnected = workersAiVerified,
                openaiConnected = openAiVerified,
                d1DatabaseConnected = d1Connected,
                kvConnected = kvConnected,
                liveProbed = hasProbe,
                cloudMemoryReady = cloudMemoryReady,
                version = version,
                statusMessage = "Health OK • Auth Verified ($summary)",
                modalConnected = modalVerified
            )
        }

        fun parseWorkerHttpError(code: Int, rawBody: String): String {
            val jsonMsg = runCatching {
                val obj = JSONObject(rawBody)
                val err = obj.optString("error").trim()
                val errType = obj.optString("errorType").trim()
                val detail = obj.optString("provider_message").ifBlank { obj.optString("detail") }.trim()
                val pCode = obj.optString("provider_code").trim()
                when {
                    code == 401 -> "Authentication failed (HTTP 401): ${err.ifBlank { "invalid or missing ULTRA_AUTH_TOKEN" }}"
                    code == 403 -> "Authentication forbidden (HTTP 403): ${err.ifBlank { "access denied" }}"
                    code == 503 -> "Worker configuration error (HTTP 503): ${err.ifBlank { "missing server secret or binding" }}"
                    code == 504 -> "Gateway upstream timeout (HTTP 504): ${err.ifBlank { "try again" }}"
                    pCode == "credit_balance_exhausted" || (code == 429 && errType != "rate_limit") ->
                        "AI provider quota exhausted (HTTP $code)${if (err.isNotBlank()) ": $err" else ""}"
                    code == 429 && errType == "rate_limit" ->
                        "Rate limit exceeded (HTTP 429): ${err.ifBlank { "please wait and retry" }}"
                    err.isNotBlank() && detail.isNotBlank() -> "$err: ${detail.take(90)}"
                    err.isNotBlank() -> "$err (HTTP $code)"
                    else -> "Gateway HTTP $code"
                }
            }.getOrNull()
            val fallback = when (code) {
                401 -> "Authentication failed (HTTP 401): invalid or missing ULTRA_AUTH_TOKEN"
                403 -> "Authentication forbidden (HTTP 403): access denied"
                429 -> "Rate limit or provider quota reached (HTTP 429)"
                503 -> "Worker configuration error (HTTP 503)"
                504 -> "Gateway upstream timeout (HTTP 504)"
                else -> "Gateway HTTP $code"
            }
            return scrubSensitiveErrorText(jsonMsg ?: fallback)
        }

        fun selectGeminiTtsVoiceName(gender: VoiceGender): String = when (gender) {
            VoiceGender.FEMALE -> "Sulafat"
            VoiceGender.MALE -> "Puck"
        }

        fun parseWorkerAgentResponse(rawBody: String): Result<Pair<String, ReasoningDecision>> {
            val trimmed = rawBody.trim()
            if (trimmed.isBlank()) {
                return Result.failure(IllegalStateException("Cloudflare Worker returned an empty response"))
            }
            val json = runCatching { JSONObject(trimmed) }.getOrNull()
                ?: return Result.success(
                    "Online • Cloudflare Worker" to ReasoningDecision(
                        thoughtSummary = "Analyzed via Cloudflare Worker",
                        directReply = trimmed.take(2000),
                        plannedTools = emptyList(),
                        nextActionNeeded = false
                    )
                )

            if (json.has("ok") && !json.optBoolean("ok", true)) {
                val err = json.optString("error", "Gateway error").replace(Regex("\\s+"), " ").trim().take(140)
                return Result.failure(IllegalStateException(err.ifBlank { "Gateway error" }))
            }
            val explicitError = json.optString("error", "").trim()
            val nestedResult = json.optJSONObject("result")
            val nestedData = json.optJSONObject("data")
            val openAiReply = json.optJSONArray("choices")
                ?.optJSONObject(0)
                ?.optJSONObject("message")
                ?.optString("content", "")
                ?.trim()
                .orEmpty()

            val replyText = sequenceOf(
                json.optString("reply", ""),
                json.optString("response", ""),
                json.optString("answer", ""),
                json.optString("text", ""),
                json.optString("message", ""),
                json.optString("output_text", ""),
                nestedResult?.optString("response", "").orEmpty(),
                nestedResult?.optString("reply", "").orEmpty(),
                nestedData?.optString("reply", "").orEmpty(),
                nestedData?.optString("response", "").orEmpty(),
                openAiReply
            ).map { it.trim() }.firstOrNull { it.isNotEmpty() }.orEmpty()

            if (replyText.isEmpty() && explicitError.isNotEmpty()) {
                return Result.failure(IllegalStateException(explicitError.take(140)))
            }

            val toolCalls = mutableListOf<PlannedToolCall>()
            val toolArray = json.optJSONArray("toolCalls")
            if (toolArray != null) {
                for (i in 0 until toolArray.length()) {
                    val obj = toolArray.optJSONObject(i) ?: continue
                    val toolId = obj.optString("toolId", "").trim()
                    if (toolId.isBlank()) continue
                    val argsObj = obj.optJSONObject("args")
                    val argsObjStr = when {
                        obj.has("argsJson") -> obj.optString("argsJson", "{}")
                        argsObj != null -> argsObj.toString()
                        else -> "{}"
                    }
                    val argsMap = mutableMapOf<String, String>()
                    runCatching {
                        val a = JSONObject(argsObjStr.ifBlank { "{}" })
                        val keys = a.keys()
                        while (keys.hasNext()) {
                            val k = keys.next()
                            argsMap[k] = a.opt(k)?.toString().orEmpty()
                        }
                    }
                    toolCalls += PlannedToolCall(
                        toolId = toolId,
                        args = argsMap,
                        rationale = obj.optString("rationale", "Worker planned tool")
                    )
                }
            }

            val providerName = json.optString("provider", "Cloudflare Worker").ifBlank { "Cloudflare Worker" }
            val thought = sequenceOf(
                json.optString("thoughtSummary", ""),
                json.optString("thought", ""),
                json.optString("reasoning", "")
            ).map { it.trim() }.firstOrNull { it.isNotEmpty() } ?: "Analyzed via $providerName"

            val decision = ReasoningDecision(
                thoughtSummary = thought,
                directReply = replyText.ifBlank { "Done." },
                plannedTools = toolCalls,
                nextActionNeeded = json.optBoolean("nextActionNeeded", false)
            )
            return Result.success("Online • Cloudflare ($providerName)" to decision)
        }
    }
}
