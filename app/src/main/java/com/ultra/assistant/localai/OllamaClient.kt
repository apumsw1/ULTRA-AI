package com.ultra.assistant.localai

import com.ultra.assistant.brain.BrainEngineException
import com.ultra.assistant.brain.BrainEngineId
import com.ultra.assistant.brain.BrainErrorClassifier
import com.ultra.assistant.brain.BrainErrorType
import com.ultra.assistant.data.UltraSettings
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.TimeUnit

class OllamaClient(
    private val httpClient: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(12, TimeUnit.SECONDS)
        .readTimeout(45, TimeUnit.SECONDS)
        .writeTimeout(20, TimeUnit.SECONDS)
        .build()
) {
    private val jsonMediaType = "application/json; charset=utf-8".toMediaType()

    suspend fun fetchAvailableModels(
        endpoint: String,
        authToken: String = ""
    ): Result<List<String>> = withContext(Dispatchers.IO) {
        val normalizedBase = UltraSettings.normalizeOpenAiCompatibleEndpoint(endpoint).trimEnd('/')
        val modelsUrl = "$normalizedBase/models"
        try {
            val reqBuilder = Request.Builder()
                .url(modelsUrl)
                .header("Accept", "application/json")
                .get()
            applyEndpointAuthHeaders(reqBuilder, normalizedBase, authToken)
            httpClient.newCall(reqBuilder.build()).execute().use { res ->
                val raw = res.body?.string().orEmpty()
                if (!res.isSuccessful) {
                    val err = parseErrorMessage(raw, "OpenAI-compatible /models HTTP ${res.code}")
                    return@withContext Result.failure(
                        BrainErrorClassifier.classifyHttpAndMessage(BrainEngineId.OLLAMA, res.code, err)
                    )
                }
                val parsed = JSONObject(raw)
                val data = parsed.optJSONArray("data") ?: JSONArray()
                val ids = mutableListOf<String>()
                for (i in 0 until data.length()) {
                    val id = data.optJSONObject(i)?.optString("id")?.trim().orEmpty()
                    if (id.isNotEmpty()) ids += id
                }
                Result.success(ids)
            }
        } catch (ce: CancellationException) {
            throw ce
        } catch (t: Throwable) {
            Result.failure(BrainErrorClassifier.classifyThrowable(BrainEngineId.OLLAMA, t))
        }
    }

    suspend fun chatCompletion(
        endpoint: String,
        model: String,
        authToken: String,
        systemPrompt: String,
        history: List<Pair<String, String>>,
        userMessage: String
    ): String = withContext(Dispatchers.IO) {
        val normalizedBase = UltraSettings.normalizeOpenAiCompatibleEndpoint(endpoint).trimEnd('/')
        val chatUrl = "$normalizedBase/chat/completions"
        val cleanModel = model.trim().ifBlank { "llama3.2:3b" }
        val cleanToken = UltraSettings.sanitizeOptionalApiToken(authToken)

        val messages = JSONArray().apply {
            if (systemPrompt.isNotBlank()) {
                put(JSONObject().put("role", "system").put("content", systemPrompt.take(4000)))
            }
            val recent = history.takeLast(16)
            for ((rawRole, rawContent) in recent) {
                val role = if (rawRole.equals("model", ignoreCase = true) || rawRole.equals("assistant", ignoreCase = true)) {
                    "assistant"
                } else {
                    "user"
                }
                if (rawContent.isNotBlank()) {
                    put(JSONObject().put("role", role).put("content", rawContent.take(4000)))
                }
            }
            val lastTurn = recent.lastOrNull()
            if (lastTurn == null || !lastTurn.first.equals("user", ignoreCase = true) || lastTurn.second.trim() != userMessage.trim()) {
                put(JSONObject().put("role", "user").put("content", userMessage.take(8000)))
            }
        }

        val payload = JSONObject()
            .put("model", cleanModel)
            .put("messages", messages)
            .put("temperature", 0.45)
            .put("max_tokens", 750)
            .put("stream", false)

        val reqBuilder = Request.Builder()
            .url(chatUrl)
            .header("Content-Type", "application/json")
            .header("Accept", "application/json")
            .post(payload.toString().toRequestBody(jsonMediaType))
        applyEndpointAuthHeaders(reqBuilder, normalizedBase, authToken)

        try {
            httpClient.newCall(reqBuilder.build()).execute().use { res ->
                val raw = res.body?.string().orEmpty()
                if (!res.isSuccessful) {
                    val err = parseErrorMessage(raw, "OpenAI-compatible HTTP ${res.code}")
                    throw BrainErrorClassifier.classifyHttpAndMessage(BrainEngineId.OLLAMA, res.code, err)
                }
                val obj = JSONObject(raw)
                val choices = obj.optJSONArray("choices")
                val first = choices?.optJSONObject(0)
                val msgContent = first?.optJSONObject("message")?.optString("content")?.trim().orEmpty()
                val text = msgContent
                    .ifBlank { first?.optString("text")?.trim().orEmpty() }
                    .ifBlank { obj.optJSONObject("message")?.optString("content")?.trim().orEmpty() }
                    .ifBlank { obj.optString("response").trim() }
                if (text.isBlank()) {
                    throw BrainEngineException(
                        BrainEngineId.OLLAMA,
                        BrainErrorType.INVALID_RESPONSE,
                        res.code,
                        "Endpoint returned an empty completion"
                    )
                }
                text
            }
        } catch (ce: CancellationException) {
            throw ce
        } catch (be: BrainEngineException) {
            throw be
        } catch (t: Throwable) {
            throw BrainErrorClassifier.classifyThrowable(BrainEngineId.OLLAMA, t)
        }
    }

    private fun applyEndpointAuthHeaders(
        reqBuilder: Request.Builder,
        endpoint: String,
        rawAuthToken: String
    ) {
        val cleanToken = UltraSettings.sanitizeOptionalApiToken(rawAuthToken)
        if (cleanToken.isEmpty()) return
        val colonIdx = cleanToken.indexOf(':')
        val isModalEndpoint = endpoint.contains("modal.direct", ignoreCase = true) ||
            endpoint.contains("modal.run", ignoreCase = true)
        if (colonIdx > 0 && colonIdx < cleanToken.length - 1 && (isModalEndpoint || cleanToken.startsWith("ak-"))) {
            val modalKey = cleanToken.substring(0, colonIdx).trim()
            val modalSecret = cleanToken.substring(colonIdx + 1).trim()
            if (modalKey.isNotEmpty() && modalSecret.isNotEmpty()) {
                reqBuilder.header("Modal-Key", modalKey)
                reqBuilder.header("Modal-Secret", modalSecret)
                return
            }
        }
        reqBuilder.header("Authorization", "Bearer $cleanToken")
    }

    private fun parseErrorMessage(rawBody: String, fallback: String): String {
        if (rawBody.isBlank()) return fallback
        return runCatching {
            val obj = JSONObject(rawBody)
            obj.optJSONObject("error")?.optString("message")?.takeIf { it.isNotBlank() }
                ?: obj.optString("error").takeIf { it.isNotBlank() }
                ?: obj.optString("message").takeIf { it.isNotBlank() }
                ?: fallback
        }.getOrDefault(fallback)
    }
}
