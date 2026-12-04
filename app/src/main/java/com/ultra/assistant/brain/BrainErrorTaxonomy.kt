package com.ultra.assistant.brain

import kotlinx.coroutines.CancellationException
import java.io.IOException
import java.net.ConnectException
import java.net.SocketTimeoutException
import java.net.UnknownHostException

enum class BrainEngineId(
    val id: String,
    val displayName: String,
    val isFreeOrLocal: Boolean
) {
    LOCAL_AI("LOCAL_AI", "Local On-Device AI", true),
    WORKERS_AI("WORKERS_AI", "Cloudflare Workers AI", true),
    OLLAMA("OLLAMA", "Ollama / OpenAI Endpoint", true),
    GEMINI("GEMINI", "Google Gemini", false),
    OPENAI("OPENAI", "OpenAI", false),
    RULE_FALLBACK("RULE_FALLBACK", "Rule-Based Fallback", true);

    companion object {
        fun fromKey(raw: String?): BrainEngineId? {
            val clean = raw?.trim()?.uppercase().orEmpty()
            return entries.firstOrNull { it.name == clean || it.id == clean }
        }
    }
}

enum class BrainErrorType(val retrySameEngineOnce: Boolean, val cooldownMs: Long) {
    QUOTA_EXHAUSTED(false, 5 * 60_000L),
    RATE_LIMITED(false, 60_000L),
    AUTHENTICATION_FAILED(false, 2 * 60_000L),
    NETWORK_ERROR(true, 30_000L),
    TIMEOUT(true, 30_000L),
    MODEL_UNAVAILABLE(false, 2 * 60_000L),
    INVALID_RESPONSE(false, 20_000L),
    PROVIDER_DISABLED(false, 0L)
}

enum class ProviderHealthStatus(val label: String) {
    CONFIGURED("Configured"),
    AVAILABLE("Available"),
    QUOTA_EXHAUSTED("Quota Exhausted"),
    TEMPORARILY_UNAVAILABLE("Temporarily Unavailable"),
    AUTHENTICATION_FAILED("Auth Failed"),
    DISABLED("Disabled")
}

enum class BrainCircuitState(val label: String) {
    CLOSED("Closed"),
    OPEN("Open"),
    HALF_OPEN("Half-Open")
}

enum class BrainTaskType(val label: String) {
    SIMPLE_CHAT("Simple Chat"),
    COMPLEX_REASONING("Complex Reasoning"),
    CODING("Coding & Engineering"),
    RESEARCH("Research"),
    DEVICE_CONTROL("Device Control"),
    APP_AUTOMATION("App Automation"),
    MEMORY("Memory"),
    SELF_EVOLUTION("Self-Evolution")
}

enum class PromptComplexity(val label: String) {
    LOW("Low"),
    MEDIUM("Medium"),
    HIGH("High")
}

data class ProviderHealthRecord(
    val engineId: BrainEngineId,
    val status: ProviderHealthStatus = ProviderHealthStatus.CONFIGURED,
    val circuitState: BrainCircuitState = BrainCircuitState.CLOSED,
    val configured: Boolean = true,
    val activeModel: String = "",
    val lastSuccessMs: Long = 0L,
    val lastErrorMs: Long = 0L,
    val lastErrorType: BrainErrorType? = null,
    val lastErrorMessage: String = "",
    val cooldownUntilMs: Long = 0L,
    val consecutiveFailures: Int = 0,
    val latencyMs: Long = 0L,
    val sessionCallCount: Int = 0
) {
    fun cooldownRemainingSec(nowMs: Long = System.currentTimeMillis()): Long =
        if (cooldownUntilMs > nowMs) ((cooldownUntilMs - nowMs + 999L) / 1000L) else 0L
}

class BrainEngineException(
    val engineId: BrainEngineId,
    val errorType: BrainErrorType,
    val httpCode: Int = 0,
    override val message: String,
    cause: Throwable? = null
) : Exception(message, cause)

object BrainErrorClassifier {
    fun redactSensitive(text: String?): String {
        val raw = text.orEmpty().trim()
        if (raw.isEmpty()) return ""
        return raw
            .replace(Regex("Bearer\\s+[A-Za-z0-9._~+/=-]+", RegexOption.IGNORE_CASE), "Bearer [REDACTED]")
            .replace(Regex("\\b(?:AIza[0-9A-Za-z_-]{12,}|sk-[A-Za-z0-9_-]{10,}|(?:ak|as)-[A-Za-z0-9_-]{10,}|ghp_[0-9A-Za-z]{12,})"), "[REDACTED_KEY]")
            .take(260)
    }

    fun classifyHttpAndMessage(
        engineId: BrainEngineId,
        httpCode: Int,
        rawMessage: String?,
        normalizedHint: String? = null
    ): BrainEngineException {
        val hint = normalizedHint?.trim()?.uppercase().orEmpty()
        val msg = redactSensitive(rawMessage).ifBlank { "${engineId.displayName} HTTP $httpCode" }
        val lower = msg.lowercase()
        val type = when {
            hint == BrainErrorType.QUOTA_EXHAUSTED.name -> BrainErrorType.QUOTA_EXHAUSTED
            hint == BrainErrorType.RATE_LIMITED.name -> BrainErrorType.RATE_LIMITED
            hint == BrainErrorType.AUTHENTICATION_FAILED.name -> BrainErrorType.AUTHENTICATION_FAILED
            hint == BrainErrorType.TIMEOUT.name -> BrainErrorType.TIMEOUT
            hint == BrainErrorType.MODEL_UNAVAILABLE.name -> BrainErrorType.MODEL_UNAVAILABLE
            hint == BrainErrorType.INVALID_RESPONSE.name -> BrainErrorType.INVALID_RESPONSE
            hint == BrainErrorType.PROVIDER_DISABLED.name -> BrainErrorType.PROVIDER_DISABLED
            httpCode == 401 || httpCode == 403 || lower.contains("unauthorized") || lower.contains("invalid api key") ||
                lower.contains("authentication") || lower.contains("invalid bearer") -> BrainErrorType.AUTHENTICATION_FAILED
            lower.contains("insufficient_quota") || lower.contains("quota") || lower.contains("billing") ||
                lower.contains("credit") || lower.contains("resource_exhausted") -> BrainErrorType.QUOTA_EXHAUSTED
            httpCode == 429 || lower.contains("rate limit") || lower.contains("too many requests") -> BrainErrorType.RATE_LIMITED
            httpCode == 504 || lower.contains("timed out") || lower.contains("timeout") -> BrainErrorType.TIMEOUT
            httpCode == 404 || (lower.contains("model") && (lower.contains("not found") || lower.contains("pull") || lower.contains("does not exist"))) ->
                BrainErrorType.MODEL_UNAVAILABLE
            httpCode == 503 && (lower.contains("not configured") || lower.contains("disabled")) -> BrainErrorType.PROVIDER_DISABLED
            lower.contains("empty response") || lower.contains("empty output") || lower.contains("invalid json") ->
                BrainErrorType.INVALID_RESPONSE
            else -> BrainErrorType.NETWORK_ERROR
        }
        return BrainEngineException(engineId, type, httpCode, msg)
    }

    fun classifyThrowable(engineId: BrainEngineId, t: Throwable): BrainEngineException {
        if (t is CancellationException) throw t
        if (t is BrainEngineException) return t
        val msg = redactSensitive(t.message).ifBlank { t::class.java.simpleName }
        val lower = msg.lowercase()
        val type = when {
            t is SocketTimeoutException || lower.contains("timeout") || lower.contains("timed out") -> BrainErrorType.TIMEOUT
            t is UnknownHostException || t is ConnectException || t is IOException -> BrainErrorType.NETWORK_ERROR
            lower.contains("quota") || lower.contains("resource_exhausted") || lower.contains("billing") || lower.contains("429") ->
                BrainErrorType.QUOTA_EXHAUSTED
            lower.contains("api key") || lower.contains("401") || lower.contains("403") || lower.contains("permission") ||
                lower.contains("unauthorized") || lower.contains("unauthenticated") -> BrainErrorType.AUTHENTICATION_FAILED
            lower.contains("model") && (lower.contains("not found") || lower.contains("unavailable") || lower.contains("not installed")) ->
                BrainErrorType.MODEL_UNAVAILABLE
            lower.contains("runtime") || lower.contains("unsatisfiedlink") || lower.contains("not initialized") ->
                BrainErrorType.MODEL_UNAVAILABLE
            else -> BrainErrorType.NETWORK_ERROR
        }
        return BrainEngineException(engineId, type, 0, msg, t)
    }
}
