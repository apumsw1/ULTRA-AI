package com.ultra.assistant.memory

import android.content.Context
import com.google.firebase.FirebaseApp
import com.google.firebase.appcheck.FirebaseAppCheck
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.auth.FirebaseUser
import com.ultra.assistant.BuildConfig
import com.ultra.assistant.brain.ModelRouter
import com.ultra.assistant.data.UltraSettings
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.tasks.await
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject
import java.util.concurrent.TimeUnit

enum class CloudMemorySyncStatus(val label: String) {
    DISABLED("Cloud Sync Off"),
    SIGN_IN_REQUIRED("Google Sign-In Required"),
    WORKER_TOKEN_MISSING("Worker Token Missing"),
    OFFLINE("Offline (Local Queued)"),
    D1_UNAVAILABLE("D1 Database Off"),
    PENDING_VERIFY("Verify Worker & D1"),
    SYNCING("Syncing Cloud Memory..."),
    ACTIVE("Cloud Memory Active"),
    ERROR("Cloud Sync Error")
}

data class CloudMemorySnapshot(
    val id: String,
    val category: String,
    val title: String,
    val contentRedacted: String,
    val encrypted: Boolean,
    val expiresAtMillis: Long,
    val updatedAtMillis: Long
)

/**
 * Encrypted, Firebase-UID-isolated Cloudflare D1 memory sync client targeting Worker POST /api/memory.
 * Never persists Firebase ID tokens or Worker tokens on disk inside this client.
 */
class D1CloudMemoryClient(
    context: Context,
    private val httpClient: OkHttpClient = OkHttpClient.Builder()
        .cache(null)
        .connectTimeout(10, TimeUnit.SECONDS)
        .readTimeout(20, TimeUnit.SECONDS)
        .writeTimeout(15, TimeUnit.SECONDS)
        .build()
) {
    private val appContext = context.applicationContext

    private fun isFirebaseReady(): Boolean =
        runCatching { FirebaseApp.getApps(appContext).isNotEmpty() }.getOrDefault(false)

    private fun currentUser(): FirebaseUser? {
        if (!isFirebaseReady()) return null
        return runCatching { FirebaseAuth.getInstance().currentUser }.getOrNull()
    }

    fun isUserSignedIn(): Boolean = currentUser() != null

    fun signedInEmail(): String? = currentUser()?.email?.takeIf { it.isNotBlank() }

    fun signedInUid(): String? = currentUser()?.uid?.takeIf { it.isNotBlank() }

    suspend fun getFreshFirebaseIdToken(forceRefresh: Boolean = false): String? {
        val user = currentUser() ?: return null
        return runCatching {
            withTimeoutOrNull(3000L) { user.getIdToken(forceRefresh).await() }?.token
        }.getOrNull()?.takeIf { it.isNotBlank() }
    }

    private suspend fun getAppCheckTokenSafe(): String? {
        if (!isFirebaseReady()) return null
        return runCatching {
            withTimeoutOrNull(1200L) { FirebaseAppCheck.getInstance().getAppCheckToken(false).await() }?.token
        }.getOrNull()?.takeIf { it.isNotBlank() }
    }

    suspend fun saveSnapshot(
        baseUrl: String,
        workerAuthToken: String,
        id: String,
        category: String,
        title: String,
        content: String,
        encrypted: Boolean,
        ttlDays: Int
    ): Result<Unit> {
        val payload = JSONObject().apply {
            put("operation", "save")
            put("id", id)
            put("category", category)
            put("title", title)
            put("content", content)
            put("encrypted", encrypted)
            put("ttlDays", ttlDays.coerceIn(0, 365))
        }
        return postMemoryOperation(baseUrl, workerAuthToken, payload).map { Unit }
    }

    suspend fun searchSnapshots(
        baseUrl: String,
        workerAuthToken: String,
        query: String
    ): Result<List<CloudMemorySnapshot>> {
        val payload = JSONObject().apply {
            put("operation", "search")
            put("query", query)
        }
        return postMemoryOperation(baseUrl, workerAuthToken, payload).map(::parseSnapshots)
    }

    suspend fun listSnapshots(
        baseUrl: String,
        workerAuthToken: String
    ): Result<List<CloudMemorySnapshot>> {
        val payload = JSONObject().apply {
            put("operation", "list")
        }
        return postMemoryOperation(baseUrl, workerAuthToken, payload).map(::parseSnapshots)
    }

    suspend fun deleteSnapshot(
        baseUrl: String,
        workerAuthToken: String,
        id: String? = null,
        query: String? = null
    ): Result<Int> {
        val payload = JSONObject().apply {
            put("operation", "delete")
            if (!id.isNullOrBlank()) put("id", id)
            if (!query.isNullOrBlank()) put("query", query)
        }
        return postMemoryOperation(baseUrl, workerAuthToken, payload).map { it.optInt("deleted", 0) }
    }

    suspend fun clearAllSnapshots(
        baseUrl: String,
        workerAuthToken: String
    ): Result<Int> {
        val payload = JSONObject().apply {
            put("operation", "clear")
        }
        return postMemoryOperation(baseUrl, workerAuthToken, payload).map { it.optInt("deleted", 0) }
    }

    private fun parseSnapshots(obj: JSONObject): List<CloudMemorySnapshot> {
        val arr = obj.optJSONArray("memories") ?: return emptyList()
        val list = mutableListOf<CloudMemorySnapshot>()
        for (i in 0 until arr.length()) {
            val item = arr.optJSONObject(i) ?: continue
            val id = item.optString("id", "").trim()
            val title = item.optString("title", "").trim()
            val contentRedacted = item.optString("content_redacted", "").trim()
            if (id.isBlank() || title.isBlank() || contentRedacted.isBlank()) continue
            list += CloudMemorySnapshot(
                id = id,
                category = item.optString("category", "KNOWLEDGE").trim().ifBlank { "KNOWLEDGE" },
                title = title,
                contentRedacted = contentRedacted,
                encrypted = item.optBoolean("encrypted", false) || contentRedacted.startsWith("ENCv1:"),
                expiresAtMillis = item.optLong("expires_at", 0L),
                updatedAtMillis = item.optLong("updated_at", System.currentTimeMillis())
            )
        }
        return list
    }

    private suspend fun postMemoryOperation(
        baseUrl: String,
        workerAuthToken: String,
        payload: JSONObject
    ): Result<JSONObject> = withContext(Dispatchers.IO) {
        val effectiveBearer = UltraSettings.resolveWorkerAuthToken(workerAuthToken)
        if (effectiveBearer.isBlank()) {
            return@withContext Result.failure(IllegalStateException(ModelRouter.MISSING_WORKER_TOKEN_MSG))
        }
        val initialIdToken = getFreshFirebaseIdToken(forceRefresh = false)
            ?: return@withContext Result.failure(
                IllegalStateException("Google Sign-In required for Cloudflare D1 cloud memory sync.")
            )
        val endpoint = UltraSettings.buildWorkerEndpointUrl(baseUrl, "/api/memory")
        val appCheckToken = getAppCheckTokenSafe()
        val bodyStr = payload.toString()

        try {
            val firstAttempt = executeMemoryCall(endpoint, effectiveBearer, initialIdToken, appCheckToken, bodyStr)
            if (firstAttempt.isSuccess) return@withContext firstAttempt

            val firstErr = firstAttempt.exceptionOrNull()
            if (firstErr is MemoryHttpException && firstErr.statusCode == 401) {
                val refreshedToken = getFreshFirebaseIdToken(forceRefresh = true)
                if (!refreshedToken.isNullOrBlank() && refreshedToken != initialIdToken) {
                    return@withContext executeMemoryCall(
                        endpoint,
                        effectiveBearer,
                        refreshedToken,
                        appCheckToken,
                        bodyStr
                    )
                }
            }
            firstAttempt
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Result.failure(IllegalStateException(ModelRouter.scrubSensitiveErrorText(e.message ?: "Cloud memory request failed")))
        }
    }

    private fun executeMemoryCall(
        endpoint: String,
        bearerToken: String,
        firebaseIdToken: String,
        appCheckToken: String?,
        bodyStr: String
    ): Result<JSONObject> {
        val reqBuilder = Request.Builder()
            .url(endpoint)
            .post(bodyStr.toRequestBody("application/json; charset=utf-8".toMediaType()))
            .header("Authorization", "Bearer $bearerToken")
            .header("X-Firebase-Auth", firebaseIdToken)
            .header("X-Ultra-Client", "android/${BuildConfig.VERSION_NAME}")
        if (!appCheckToken.isNullOrBlank()) {
            reqBuilder.header("X-Firebase-AppCheck", appCheckToken)
        }
        httpClient.newCall(reqBuilder.build()).execute().use { response ->
            val raw = response.body?.string().orEmpty()
            if (!response.isSuccessful) {
                val msg = ModelRouter.parseWorkerHttpError(response.code, raw)
                return Result.failure(MemoryHttpException(response.code, msg))
            }
            val json = JSONObject(raw)
            if (!json.optBoolean("ok", true)) {
                val err = ModelRouter.scrubSensitiveErrorText(json.optString("error", "Cloud memory operation failed"))
                return Result.failure(IllegalStateException(err))
            }
            return Result.success(json)
        }
    }

    private class MemoryHttpException(
        val statusCode: Int,
        message: String
    ) : IllegalStateException(message)
}
