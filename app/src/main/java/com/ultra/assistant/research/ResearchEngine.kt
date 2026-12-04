package com.ultra.assistant.research

import android.content.Context
import com.google.firebase.Firebase
import com.google.firebase.FirebaseApp
import com.google.firebase.ai.ai
import com.google.firebase.ai.type.Schema
import com.google.firebase.ai.type.generationConfig
import com.ultra.assistant.brain.IntentEngine
import com.ultra.assistant.data.AiOperatingMode
import com.ultra.assistant.data.LocalSettingsRepository
import com.ultra.assistant.data.NetworkMonitor
import com.ultra.assistant.data.UltraSettings
import com.ultra.assistant.memory.ResearchReportEntity
import com.ultra.assistant.memory.UltraDatabase
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID
import java.util.concurrent.TimeUnit

class ResearchEngine(
    context: Context,
    private val settingsRepository: LocalSettingsRepository,
    private val networkMonitor: NetworkMonitor
) {
    private val appContext = context.applicationContext
    private val dao = UltraDatabase.getInstance(appContext).researchReportDao()

    private val httpClient = OkHttpClient.Builder()
        .cache(null)
        .connectTimeout(12, TimeUnit.SECONDS)
        .readTimeout(45, TimeUnit.SECONDS)
        .writeTimeout(20, TimeUnit.SECONDS)
        .build()

    private val _uiState = MutableStateFlow<ResearchUiState>(ResearchUiState.Idle)
    val uiState: StateFlow<ResearchUiState> = _uiState.asStateFlow()

    val savedReportsFlow: Flow<List<ResearchReport>> = dao.observeRecent(30).map { list ->
        list.map { it.toDomain() }
    }

    private val researchSchema = Schema.obj(
        properties = mapOf(
            "executiveSummary" to Schema.string("Concise executive brief matching user language"),
            "detailedFindings" to Schema.string("Multi-paragraph verified findings and structured insights"),
            "contradictions" to Schema.string("Conflicting viewpoints, caveats, or ambiguities; empty if none"),
            "limitations" to Schema.string("Clear honesty about data cutoff, unverified gaps, or missing live web sources"),
            "recommendations" to Schema.string("Actionable recommendations or next steps")
        )
    )

    private val geminiResearchModel by lazy {
        Firebase.ai.generativeModel(
            modelName = "gemini-3.8-flash",
            generationConfig = generationConfig {
                responseMimeType = "application/json"
                responseSchema = researchSchema
            }
        )
    }

    suspend fun conductResearch(
        query: String,
        mode: ResearchMode = ResearchMode.DEEP,
        languageHint: String = "Auto"
    ): Result<ResearchReport> {
        val cleanQuery = query.trim().take(600)
        if (cleanQuery.isBlank()) {
            val err = "Please provide a research topic or question."
            _uiState.value = ResearchUiState.Failed(err)
            return Result.failure(IllegalArgumentException(err))
        }

        val settings = settingsRepository.settingsFlow.first()
        val offline = settings.operatingMode == AiOperatingMode.OFFLINE || !networkMonitor.checkCurrentConnectivity()
        if (offline) {
            val lang = IntentEngine.detectLanguage(cleanQuery)
            val msg = when (lang) {
                "bn" -> "ডিপ রিসার্চের জন্য ইন্টারনেট সংযোগ প্রয়োজন। অফলাইন মোডে লাইভ ওয়েব সোর্স যাচাই করা সম্ভব নয়।"
                "hi" -> "गहन रिसर्च के लिए इंटरनेट कनेक्शन आवश्यक है। ऑफलाइन मोड में लाइव स्रोतों की जांच नहीं हो सकती।"
                else -> "Deep research requires an active internet connection. Live sources cannot be verified while offline."
            }
            _uiState.value = ResearchUiState.Failed(msg)
            return Result.failure(IllegalStateException(msg))
        }

        _uiState.value = ResearchUiState.Running(cleanQuery, mode, "Fetching live web & knowledge sources...")

        // 1. Prefer Cloudflare Worker /api/research (fetches real Wikipedia, DuckDuckGo, and GitHub sources + synthesizes)
        val workerRes = executeWorkerResearch(
            baseUrl = settings.workerEndpoint,
            authToken = settings.workerAuthToken,
            query = cleanQuery,
            mode = mode,
            languageHint = languageHint
        )
        if (workerRes.isSuccess) {
            val report = workerRes.getOrThrow()
            persistReport(report)
            _uiState.value = ResearchUiState.Completed(report)
            return Result.success(report)
        }

        // 2. Fallback to Firebase AI Logic structured analytical research (transparently notes zero live web citations)
        val firebaseRes = executeGeminiResearchFallback(cleanQuery, mode, languageHint, workerRes.exceptionOrNull()?.message)
        if (firebaseRes.isSuccess) {
            val report = firebaseRes.getOrThrow()
            persistReport(report)
            _uiState.value = ResearchUiState.Completed(report)
            return Result.success(report)
        }

        // 3. Hybrid Free Brain fallback (Workers AI / Ollama / Modal DeepSeek / Local AI) if both Worker & Gemini failed
        val hybridRes = executeHybridBrainResearchFallback(
            query = cleanQuery,
            mode = mode,
            languageHint = languageHint,
            priorError = firebaseRes.exceptionOrNull()?.message ?: workerRes.exceptionOrNull()?.message
        )
        if (hybridRes.isSuccess) {
            val report = hybridRes.getOrThrow()
            persistReport(report)
            _uiState.value = ResearchUiState.Completed(report)
            return Result.success(report)
        }

        val errMsg = hybridRes.exceptionOrNull()?.message
            ?: firebaseRes.exceptionOrNull()?.message
            ?: workerRes.exceptionOrNull()?.message
            ?: "Research request failed."
        _uiState.value = ResearchUiState.Failed(errMsg)
        return Result.failure(IllegalStateException(errMsg))
    }

    suspend fun deleteReport(id: String) {
        runCatching { dao.deleteById(id) }
    }

    fun resetState() {
        _uiState.value = ResearchUiState.Idle
    }

    private suspend fun executeWorkerResearch(
        baseUrl: String,
        authToken: String,
        query: String,
        mode: ResearchMode,
        languageHint: String
    ): Result<ResearchReport> = withContext(Dispatchers.IO) {
        try {
            val endpoint = UltraSettings.buildWorkerEndpointUrl(baseUrl, "/api/research")
            val effectiveToken = UltraSettings.resolveWorkerAuthToken(authToken)
            if (effectiveToken.isBlank()) {
                return@withContext Result.failure(IllegalStateException(com.ultra.assistant.brain.ModelRouter.MISSING_WORKER_TOKEN_MSG))
            }
            val bodyJson = JSONObject().apply {
                put("query", query)
                put("mode", mode.name)
                put("language", languageHint)
            }
            val reqBuilder = Request.Builder()
                .url(endpoint)
                .post(bodyJson.toString().toRequestBody("application/json; charset=utf-8".toMediaType()))
            com.ultra.assistant.brain.ModelRouter.attachWorkerHeaders(reqBuilder, effectiveToken)
            httpClient.newCall(reqBuilder.build()).execute().use { response ->
                val raw = response.body?.string().orEmpty()
                if (!response.isSuccessful) {
                    val msg = com.ultra.assistant.brain.ModelRouter.parseWorkerHttpError(response.code, raw)
                    return@withContext Result.failure(IllegalStateException(msg))
                }
                val json = JSONObject(raw)
                if (!json.optBoolean("ok", true)) {
                    val cleanErr = com.ultra.assistant.brain.ModelRouter.scrubSensitiveErrorText(
                        json.optString("error", "Research failed")
                    )
                    return@withContext Result.failure(IllegalStateException(cleanErr))
                }
                val citationsArr = json.optJSONArray("citations") ?: JSONArray()
                val seenUrls = linkedSetOf<String>()
                val citations = mutableListOf<ResearchCitation>()
                for (i in 0 until citationsArr.length()) {
                    val c = citationsArr.optJSONObject(i) ?: continue
                    val title = c.optString("title").trim()
                    val url = c.optString("url").trim()
                    val normUrl = url.trimEnd('/').lowercase()
                    if (title.isNotBlank() && url.startsWith("https://") && seenUrls.add(normUrl)) {
                        citations += ResearchCitation(
                            title = title,
                            url = url,
                            snippet = c.optString("snippet", "").trim(),
                            sourceType = c.optString("sourceType", "web").trim()
                        )
                    }
                }
                val verificationObj = json.optJSONObject("verification")
                val sourceTypes = citations.map { it.sourceType.lowercase() }.distinct()
                val computedScore = verificationObj?.optInt("confidenceScore", 0)?.takeIf { it > 0 }
                    ?: if (citations.isEmpty()) 15 else (35 + citations.size.coerceAtMost(4) * 10 + (sourceTypes.size - 1).coerceAtLeast(0) * 15).coerceAtMost(95)
                val computedLevel = verificationObj?.optString("confidenceLevel")?.takeIf { it.isNotBlank() }
                    ?: when {
                        computedScore >= 75 -> "high"
                        computedScore >= 50 -> "medium"
                        else -> "low"
                    }
                val corroborated = verificationObj?.optBoolean("multiSourceCorroborated")
                    ?: (sourceTypes.size >= 2 && citations.size >= 2)
                val report = ResearchReport(
                    id = "res_${UUID.randomUUID().toString().replace("-", "").take(12)}",
                    query = query,
                    mode = mode,
                    executiveSummary = json.optString("executiveSummary", "").trim().ifBlank { "Research complete." },
                    detailedFindings = json.optString("detailedFindings", "").trim(),
                    citations = citations,
                    contradictions = json.optString("contradictions", "").trim(),
                    limitations = json.optString("limitations", "").trim(),
                    recommendations = json.optString("recommendations", "").trim(),
                    providerLabel = json.optString("provider", "Cloudflare Research Gateway"),
                    confidenceScore = computedScore,
                    confidenceLevel = computedLevel,
                    multiSourceCorroborated = corroborated
                )
                Result.success(report)
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    private suspend fun executeGeminiResearchFallback(
        query: String,
        mode: ResearchMode,
        languageHint: String,
        workerError: String?
    ): Result<ResearchReport> {
        val firebaseReady = runCatching { FirebaseApp.getInstance() }.isSuccess
        if (!firebaseReady) {
            return Result.failure(IllegalStateException(workerError ?: "Research providers unavailable"))
        }
        return try {
            _uiState.value = ResearchUiState.Running(query, mode, "Synthesizing deep brief via Gemini...")
            val prompt = """
Conduct ${mode.label} on: "$query"
Language preference: $languageHint (respond in the exact language or mixed style used in the query).
CRITICAL HONESTY RULE: You do NOT have live web browsing in this fallback path. Do NOT invent or fabricate any URLs or external citations. Explicitly note in `limitations` that this analysis comes from model knowledge only without live web source verification${if (!workerError.isNullOrBlank()) " (Gateway note: $workerError)" else ""}.
Mode guidance: ${mode.description}.
            """.trimIndent()

            val response = withTimeout(40_000L) { geminiResearchModel.generateContent(prompt) }
            val raw = response.text ?: return Result.failure(IllegalStateException("Empty research synthesis"))
            val obj = JSONObject(raw)
            val report = ResearchReport(
                id = "res_${UUID.randomUUID().toString().replace("-", "").take(12)}",
                query = query,
                mode = mode,
                executiveSummary = obj.optString("executiveSummary", "Analysis ready.").trim(),
                detailedFindings = obj.optString("detailedFindings", "").trim(),
                citations = emptyList(),
                contradictions = obj.optString("contradictions", "").trim(),
                limitations = obj.optString("limitations", "Synthesized from model knowledge; live web gateway unavailable.").trim(),
                recommendations = obj.optString("recommendations", "").trim(),
                providerLabel = "Firebase AI • Gemini Research"
            )
            Result.success(report)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    private suspend fun executeHybridBrainResearchFallback(
        query: String,
        mode: ResearchMode,
        languageHint: String,
        priorError: String?
    ): Result<ResearchReport> {
        return try {
            _uiState.value = ResearchUiState.Running(query, mode, "Synthesizing research via Hybrid Free Brain...")
            val router = com.ultra.assistant.UltraRuntime.ultraBrainRouter(appContext)
            val prompt = """
Conduct ${mode.label} analysis on: "$query".
Language preference: $languageHint.
Note: Live web gateway unavailable (${priorError.orEmpty()}). Do NOT fabricate URLs or citations. Provide clear executive summary, detailed findings, limitations, and recommendations.
            """.trimIndent()
            val (providerLabel, decision) = router.reasonAndPlanWithContext(
                userMessage = prompt,
                history = emptyList(),
                memoryContext = "",
                toolCatalogJson = "[]",
                screenContext = "",
                languageLabel = languageHint,
                isCompound = false
            ).getOrThrow()
            val report = ResearchReport(
                id = "res_${UUID.randomUUID().toString().replace("-", "").take(12)}",
                query = query,
                mode = mode,
                executiveSummary = decision.directReply.take(500).ifBlank { "Analysis ready." },
                detailedFindings = decision.directReply,
                citations = emptyList(),
                contradictions = "",
                limitations = "Synthesized via $providerLabel without live web gateway citations.",
                recommendations = decision.thoughtSummary,
                providerLabel = providerLabel
            )
            Result.success(report)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    private suspend fun persistReport(report: ResearchReport) {
        val citationsJson = JSONArray().apply {
            report.citations.forEach { c ->
                put(
                    JSONObject()
                        .put("title", c.title)
                        .put("url", c.url)
                        .put("snippet", c.snippet)
                        .put("sourceType", c.sourceType)
                )
            }
        }.toString()

        dao.upsert(
            ResearchReportEntity(
                id = report.id,
                query = report.query,
                mode = report.mode.name,
                executiveSummary = report.executiveSummary,
                detailedFindings = report.detailedFindings,
                citationsJson = citationsJson,
                contradictions = report.contradictions,
                limitations = report.limitations,
                recommendations = report.recommendations,
                sourceCount = report.citations.size,
                providerLabel = report.providerLabel,
                createdAtMillis = report.createdAtMillis
            )
        )
    }

    private fun ResearchReportEntity.toDomain(): ResearchReport {
        val citations = mutableListOf<ResearchCitation>()
        runCatching {
            val arr = JSONArray(citationsJson.ifBlank { "[]" })
            for (i in 0 until arr.length()) {
                val c = arr.optJSONObject(i) ?: continue
                citations += ResearchCitation(
                    title = c.optString("title"),
                    url = c.optString("url"),
                    snippet = c.optString("snippet"),
                    sourceType = c.optString("sourceType", "web")
                )
            }
        }
        val parsedMode = enumValues<ResearchMode>().firstOrNull { it.name == mode } ?: ResearchMode.DEEP
        return ResearchReport(
            id = id,
            query = query,
            mode = parsedMode,
            executiveSummary = executiveSummary,
            detailedFindings = detailedFindings,
            citations = citations,
            contradictions = contradictions,
            limitations = limitations,
            recommendations = recommendations,
            providerLabel = providerLabel,
            createdAtMillis = createdAtMillis
        )
    }
}
