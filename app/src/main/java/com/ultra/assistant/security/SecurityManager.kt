package com.ultra.assistant.security

import android.content.Context
import com.ultra.assistant.data.LocalSettingsRepository
import com.ultra.assistant.data.UltraSettings
import com.ultra.assistant.memory.MemoryManager
import com.ultra.assistant.memory.PrivacyGuard
import com.ultra.assistant.memory.UltraDatabase
import com.ultra.assistant.tools.RiskLevel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first

data class SecurityAuditState(
    val httpsEnforced: Boolean = true,
    val workerEndpointSafe: Boolean = true,
    val bearerTokenConfigured: Boolean = false,
    val localMemoryEncrypted: Boolean = true,
    val cloudSyncDisabled: Boolean = true,
    val cloudMemoryEncrypted: Boolean = false,
    val privacyGuardActive: Boolean = true,
    val retentionDays: Int = 30,
    val highRiskGateEnabled: Boolean = true,
    val blockedInputCount: Int = 0,
    val lastAuditMillis: Long = System.currentTimeMillis()
)

class SecurityManager(
    context: Context,
    private val settingsRepository: LocalSettingsRepository,
    private val memoryManager: MemoryManager
) {
    private val appContext = context.applicationContext
    private val db = UltraDatabase.getInstance(appContext)

    private val _auditState = MutableStateFlow(SecurityAuditState())
    val auditState: StateFlow<SecurityAuditState> = _auditState.asStateFlow()

    suspend fun refreshAudit() {
        val settings = settingsRepository.settingsFlow.first()
        val resolvedToken = UltraSettings.resolveWorkerAuthToken(settings.workerAuthToken)
        val endpoint = settings.workerEndpoint.trim()
        _auditState.value = _auditState.value.copy(
            httpsEnforced = true,
            workerEndpointSafe = endpoint.startsWith("https://", ignoreCase = true),
            bearerTokenConfigured = resolvedToken.isNotBlank(),
            localMemoryEncrypted = settings.encryptLongTermMemory,
            cloudSyncDisabled = !settings.cloudSyncEnabled,
            cloudMemoryEncrypted = settings.encryptCloudMemory,
            privacyGuardActive = true,
            retentionDays = settings.memoryTtlDays,
            highRiskGateEnabled = settings.requireCallConfirmation || settings.requireSmsConfirmation,
            lastAuditMillis = System.currentTimeMillis()
        )
    }

    fun isSafeHttpsUrl(rawUrl: String): Boolean {
        val trimmed = rawUrl.trim().lowercase()
        return trimmed.startsWith("https://") &&
            !trimmed.contains("127.0.0.1") &&
            !trimmed.contains("localhost") &&
            !trimmed.contains("169.254.")
    }

    fun sanitizeUserInput(raw: String): String {
        return raw.replace("\u0000", "").trim().take(4000)
    }

    fun validateMemoryCandidate(source: String, content: String): Boolean {
        val ok = PrivacyGuard.isEligibleForAutoMemory(source, content)
        if (!ok) {
            _auditState.value = _auditState.value.copy(
                blockedInputCount = _auditState.value.blockedInputCount + 1,
                lastAuditMillis = System.currentTimeMillis()
            )
        }
        return ok
    }

    fun redactSensitive(text: String): String = PrivacyGuard.redact(text)

    fun requiresExplicitConfirmation(
        toolId: String,
        riskLevel: RiskLevel,
        settings: UltraSettings
    ): Boolean {
        return when (toolId) {
            "make_phone_call" -> settings.requireCallConfirmation
            "prepare_sms" -> settings.requireSmsConfirmation
            "manage_email" -> false // email confirmation handled selectively for delete_email
            else -> riskLevel == RiskLevel.HIGH
        }
    }

    suspend fun enforceRetentionPolicies(): Int {
        val expiredMem = memoryManager.purgeExpiredMemories()
        val cutoff = System.currentTimeMillis() - (settingsRepository.memoryTtlDays().toLong() * 86_400_000L)
        val prunedFeedback = runCatching { db.feedbackSignalDao().pruneOlderThan(cutoff) }.getOrDefault(0)
        refreshAudit()
        return expiredMem + prunedFeedback
    }
}
