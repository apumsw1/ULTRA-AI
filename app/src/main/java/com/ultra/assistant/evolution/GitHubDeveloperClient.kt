package com.ultra.assistant.evolution

import android.content.Context
import com.ultra.assistant.data.LocalSettingsRepository
import com.ultra.assistant.data.UltraSettings
import com.ultra.assistant.memory.MemoryCrypto
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.TimeUnit

/**
 * Worker-proxied GitHub repository client for ULTRA Evolution.
 * NEVER embeds any GitHub PAT in APK source or BuildConfig; uses Worker Secrets (`GITHUB_TOKEN`)
 * by default or an optional AES-256-GCM encrypted user-entered runtime token via `X-GitHub-Token`.
 * Only proposes isolated Draft PRs on `ultra-evo/<slug>` targeting `main`.
 */
class GitHubDeveloperClient(
    context: Context,
    private val settingsRepository: LocalSettingsRepository,
    private val httpClient: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(12, TimeUnit.SECONDS)
        .readTimeout(20, TimeUnit.SECONDS)
        .writeTimeout(20, TimeUnit.SECONDS)
        .build()
) {
    private val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
    private val jsonMediaType = "application/json; charset=utf-8".toMediaType()

    fun hasRuntimeGitHubToken(): Boolean = loadRuntimeGitHubToken().isNotBlank()

    fun saveRuntimeGitHubToken(rawToken: String) {
        val clean = UltraSettings.sanitizeOptionalApiToken(rawToken)
        if (clean.isBlank()) {
            clearRuntimeGitHubToken()
            return
        }
        val encrypted = MemoryCrypto.encrypt(clean)
        prefs.edit().putString(KEY_RUNTIME_GH_TOKEN, encrypted).apply()
    }

    fun clearRuntimeGitHubToken() {
        prefs.edit().remove(KEY_RUNTIME_GH_TOKEN).apply()
    }

    private fun loadRuntimeGitHubToken(): String {
        val stored = prefs.getString(KEY_RUNTIME_GH_TOKEN, "").orEmpty()
        if (stored.isBlank()) return ""
        val decrypted = MemoryCrypto.decrypt(stored)
        return if (decrypted == "[Encrypted on another device]") "" else decrypted.trim()
    }

    suspend fun fetchRepoStatus(): GitHubRepoStatus = withContext(Dispatchers.IO) {
        val settings = settingsRepository.settingsFlow.first()
        val authToken = UltraSettings.resolveWorkerAuthToken(settings.workerAuthToken)
        if (authToken.isBlank()) {
            return@withContext GitHubRepoStatus(
                checked = true,
                configured = false,
                hasRuntimeToken = hasRuntimeGitHubToken(),
                message = "Worker authentication token missing (ULTRA_AUTH_TOKEN)."
            )
        }
        val url = UltraSettings.buildWorkerEndpointUrl(settings.workerEndpoint, "/api/github/status")
        val reqBuilder = Request.Builder()
            .url(url)
            .get()
            .addHeader("Authorization", "Bearer $authToken")
        val runtimeGh = loadRuntimeGitHubToken()
        if (runtimeGh.isNotBlank()) {
            reqBuilder.addHeader("X-GitHub-Token", runtimeGh)
        }

        return@withContext runCatching {
            httpClient.newCall(reqBuilder.build()).execute().use { resp ->
                val raw = resp.body?.string().orEmpty()
                val json = runCatching { JSONObject(raw) }.getOrNull() ?: JSONObject()
                val ok = resp.isSuccessful && json.optBoolean("ok", false)
                val writeConfigured = json.optBoolean("writeConfigured", false)
                val repoName = json.optString("repository", "apumsw1/ULTRA-AI").ifBlank { "apumsw1/ULTRA-AI" }
                val defaultBranch = json.optString("defaultBranch", "main").ifBlank { "main" }
                val sha = json.optString("latestCommitSha", "")
                val tokenSource = when {
                    runtimeGh.isNotBlank() -> "runtime"
                    writeConfigured -> "worker_secret"
                    else -> "none"
                }
                val summary = if (ok) {
                    buildString {
                        append("Connected to $repoName ($defaultBranch)")
                        if (sha.isNotBlank()) append(" • HEAD $sha")
                        append(if (writeConfigured) " • Draft-PR enabled ($tokenSource)" else " • Read-only (set GITHUB_TOKEN on Worker or runtime token)")
                    }
                } else {
                    json.optString("error").ifBlank { "GitHub proxy HTTP ${resp.code}" }
                }
                GitHubRepoStatus(
                    checked = true,
                    configured = ok && writeConfigured,
                    repo = repoName,
                    defaultBranch = defaultBranch,
                    tokenSource = tokenSource,
                    hasRuntimeToken = runtimeGh.isNotBlank(),
                    message = summary
                )
            }
        }.getOrElse { err ->
            GitHubRepoStatus(
                checked = true,
                configured = false,
                hasRuntimeToken = runtimeGh.isNotBlank(),
                message = err.message ?: "Unable to reach GitHub Worker proxy"
            )
        }
    }

    suspend fun readRepoFile(path: String, ref: String = "main"): Result<String> = withContext(Dispatchers.IO) {
        val cleanPath = path.trim().trimStart('/')
        if (cleanPath.contains("..") || !isSafePath(cleanPath)) {
            return@withContext Result.failure(IllegalArgumentException("Restricted repository path: $cleanPath"))
        }
        val settings = settingsRepository.settingsFlow.first()
        val authToken = UltraSettings.resolveWorkerAuthToken(settings.workerAuthToken)
        if (authToken.isBlank()) {
            return@withContext Result.failure(IllegalStateException("Worker authentication token missing."))
        }
        val url = UltraSettings.buildWorkerEndpointUrl(settings.workerEndpoint, "/api/github/read")
        val payload = JSONObject().apply {
            put("path", cleanPath)
            put("ref", ref.ifBlank { "main" })
        }.toString()
        val reqBuilder = Request.Builder()
            .url(url)
            .post(payload.toRequestBody(jsonMediaType))
            .addHeader("Authorization", "Bearer $authToken")
        val runtimeGh = loadRuntimeGitHubToken()
        if (runtimeGh.isNotBlank()) {
            reqBuilder.addHeader("X-GitHub-Token", runtimeGh)
        }
        runCatching {
            httpClient.newCall(reqBuilder.build()).execute().use { resp ->
                val raw = resp.body?.string().orEmpty()
                val json = runCatching { JSONObject(raw) }.getOrNull() ?: JSONObject()
                if (!resp.isSuccessful || !json.optBoolean("ok", false)) {
                    throw IllegalStateException(json.optString("error").ifBlank { "GitHub read HTTP ${resp.code}" })
                }
                json.optString("content", "")
            }
        }
    }

    suspend fun proposeDraftPullRequest(
        title: String,
        description: String,
        branchSlug: String,
        changes: List<ProposedPatchChange>
    ): EvolutionProposalResult = withContext(Dispatchers.IO) {
        val cleanTitle = title.trim().take(120)
        if (cleanTitle.isBlank() || changes.isEmpty()) {
            return@withContext EvolutionProposalResult(
                ok = false,
                message = "Proposal title and at least one validated file change are required."
            )
        }
        val unsafe = changes.firstOrNull { !isSafePath(it.path) }
        if (unsafe != null) {
            return@withContext EvolutionProposalResult(
                ok = false,
                message = "Blocked protected file path: ${unsafe.path}"
            )
        }
        val settings = settingsRepository.settingsFlow.first()
        val authToken = UltraSettings.resolveWorkerAuthToken(settings.workerAuthToken)
        if (authToken.isBlank()) {
            return@withContext EvolutionProposalResult(
                ok = false,
                message = "Worker authentication token missing."
            )
        }
        val url = UltraSettings.buildWorkerEndpointUrl(settings.workerEndpoint, "/api/github/propose-pr")
        val changesJson = JSONArray()
        for (ch in changes.take(8)) {
            changesJson.put(
                JSONObject().apply {
                    put("path", ch.path.trim().trimStart('/'))
                    put("content", ch.content)
                    put("message", ch.rationale.ifBlank { "chore(ultra-evo): $cleanTitle" }.take(120))
                }
            )
        }
        val bodyJson = JSONObject().apply {
            put("title", cleanTitle)
            put("description", description.trim().take(2800))
            put("branchSlug", branchSlug.lowercase().replace(Regex("[^a-z0-9-]+"), "-").take(36).ifBlank { "evolution" })
            put("changes", changesJson)
        }.toString()

        val reqBuilder = Request.Builder()
            .url(url)
            .post(bodyJson.toRequestBody(jsonMediaType))
            .addHeader("Authorization", "Bearer $authToken")
        val runtimeGh = loadRuntimeGitHubToken()
        if (runtimeGh.isNotBlank()) {
            reqBuilder.addHeader("X-GitHub-Token", runtimeGh)
        }

        return@withContext runCatching {
            httpClient.newCall(reqBuilder.build()).execute().use { resp ->
                val raw = resp.body?.string().orEmpty()
                val json = runCatching { JSONObject(raw) }.getOrNull() ?: JSONObject()
                if (!resp.isSuccessful || !json.optBoolean("ok", false)) {
                    return@use EvolutionProposalResult(
                        ok = false,
                        branch = json.optString("branch", ""),
                        message = json.optString("error").ifBlank { "GitHub PR HTTP ${resp.code}" }
                    )
                }
                EvolutionProposalResult(
                    ok = true,
                    prNumber = json.optInt("prNumber", 0),
                    prUrl = json.optString("prUrl", ""),
                    branch = json.optString("branch", ""),
                    draft = json.optBoolean("draft", true),
                    autoMerged = json.optBoolean("autoMerged", false),
                    message = "Draft PR #${json.optInt("prNumber", 0)} created on ${json.optString("branch", "")}"
                )
            }
        }.getOrElse { err ->
            EvolutionProposalResult(
                ok = false,
                message = err.message ?: "Draft PR creation failed"
            )
        }
    }

    private fun isSafePath(path: String): Boolean {
        val clean = path.trim().trimStart('/').lowercase()
        if (clean.isBlank() || clean.contains("..") || clean.contains("\\")) return false
        val forbidden = listOf(".env", "keystore", ".jks", "google-services.json", ".git/", "secrets", "private_key")
        return forbidden.none { clean.contains(it) }
    }

    private companion object {
        const val PREFS_NAME = "ultra_evolution_prefs"
        const val KEY_RUNTIME_GH_TOKEN = "runtime_github_pat_enc"
    }
}
