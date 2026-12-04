package com.ultra.assistant.brain

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

class ProviderHealthManager(
    private val timeProvider: () -> Long = { System.currentTimeMillis() }
) {
    private val lock = Any()
    private val records = linkedMapOf<BrainEngineId, ProviderHealthRecord>()
    private val _healthState = MutableStateFlow<Map<BrainEngineId, ProviderHealthRecord>>(emptyMap())
    val healthState: StateFlow<Map<BrainEngineId, ProviderHealthRecord>> = _healthState.asStateFlow()

    private val _activeEngine = MutableStateFlow<BrainEngineId?>(null)
    val activeEngine: StateFlow<BrainEngineId?> = _activeEngine.asStateFlow()

    private val _lastRoutingNote = MutableStateFlow("Ready")
    val lastRoutingNote: StateFlow<String> = _lastRoutingNote.asStateFlow()

    init {
        resetAll()
    }

    fun syncConfiguration(
        configuredMap: Map<BrainEngineId, Boolean>,
        modelMap: Map<BrainEngineId, String> = emptyMap()
    ) {
        synchronized(lock) {
            val now = timeProvider()
            for (engine in BrainEngineId.entries) {
                val configured = configuredMap[engine] ?: true
                val model = modelMap[engine].orEmpty()
                val existing = records[engine] ?: ProviderHealthRecord(engineId = engine)
                val expired = existing.cooldownUntilMs > 0L && now >= existing.cooldownUntilMs
                val updatedStatus = when {
                    !configured -> ProviderHealthStatus.DISABLED
                    expired && (existing.status == ProviderHealthStatus.QUOTA_EXHAUSTED ||
                        existing.status == ProviderHealthStatus.TEMPORARILY_UNAVAILABLE) ->
                        ProviderHealthStatus.CONFIGURED
                    existing.status == ProviderHealthStatus.DISABLED && configured ->
                        ProviderHealthStatus.CONFIGURED
                    else -> existing.status
                }
                records[engine] = existing.copy(
                    configured = configured,
                    status = updatedStatus,
                    activeModel = model.ifBlank { existing.activeModel },
                    cooldownUntilMs = if (expired || !configured) 0L else existing.cooldownUntilMs
                )
            }
            publishLocked()
        }
    }

    fun setActiveEngine(engineId: BrainEngineId?, note: String? = null) {
        _activeEngine.value = engineId
        if (!note.isNullOrBlank()) {
            _lastRoutingNote.value = BrainErrorClassifier.redactSensitive(note)
        }
    }

    fun recordSuccess(engineId: BrainEngineId, model: String = "", latencyMs: Long = 0L) {
        synchronized(lock) {
            val now = timeProvider()
            val prev = records[engineId] ?: ProviderHealthRecord(engineId = engineId)
            records[engineId] = prev.copy(
                configured = true,
                status = ProviderHealthStatus.AVAILABLE,
                activeModel = model.ifBlank { prev.activeModel },
                lastSuccessMs = now,
                lastErrorType = null,
                lastErrorMessage = "",
                cooldownUntilMs = 0L,
                consecutiveFailures = 0,
                latencyMs = latencyMs
            )
            _activeEngine.value = engineId
            publishLocked()
        }
    }

    fun recordFailure(
        engineId: BrainEngineId,
        errorType: BrainErrorType,
        message: String,
        model: String = ""
    ) {
        synchronized(lock) {
            val now = timeProvider()
            val prev = records[engineId] ?: ProviderHealthRecord(engineId = engineId)
            val status = when (errorType) {
                BrainErrorType.QUOTA_EXHAUSTED, BrainErrorType.RATE_LIMITED -> ProviderHealthStatus.QUOTA_EXHAUSTED
                BrainErrorType.AUTHENTICATION_FAILED -> ProviderHealthStatus.AUTHENTICATION_FAILED
                BrainErrorType.PROVIDER_DISABLED -> ProviderHealthStatus.DISABLED
                else -> ProviderHealthStatus.TEMPORARILY_UNAVAILABLE
            }
            val cooldownUntil = if (errorType.cooldownMs > 0L) now + errorType.cooldownMs else 0L
            records[engineId] = prev.copy(
                status = status,
                configured = errorType != BrainErrorType.PROVIDER_DISABLED,
                activeModel = model.ifBlank { prev.activeModel },
                lastErrorMs = now,
                lastErrorType = errorType,
                lastErrorMessage = BrainErrorClassifier.redactSensitive(message),
                cooldownUntilMs = cooldownUntil,
                consecutiveFailures = prev.consecutiveFailures + 1
            )
            publishLocked()
        }
    }

    fun isInCooldown(engineId: BrainEngineId): Boolean {
        synchronized(lock) {
            val now = timeProvider()
            val rec = records[engineId] ?: return false
            if (rec.cooldownUntilMs <= 0L) return false
            if (now >= rec.cooldownUntilMs) {
                records[engineId] = rec.copy(
                    cooldownUntilMs = 0L,
                    status = if (rec.configured) ProviderHealthStatus.CONFIGURED else ProviderHealthStatus.DISABLED
                )
                publishLocked()
                return false
            }
            return true
        }
    }

    fun getRecord(engineId: BrainEngineId): ProviderHealthRecord {
        isInCooldown(engineId)
        synchronized(lock) {
            return records[engineId] ?: ProviderHealthRecord(engineId = engineId)
        }
    }

    fun clearTemporaryErrors() {
        synchronized(lock) {
            for (engine in BrainEngineId.entries) {
                val prev = records[engine] ?: continue
                records[engine] = prev.copy(
                    status = if (prev.configured) ProviderHealthStatus.CONFIGURED else ProviderHealthStatus.DISABLED,
                    lastErrorType = null,
                    lastErrorMessage = "",
                    cooldownUntilMs = 0L,
                    consecutiveFailures = 0
                )
            }
            _lastRoutingNote.value = "Temporary provider errors & cooldowns cleared"
            publishLocked()
        }
    }

    fun resetAll() {
        synchronized(lock) {
            records.clear()
            for (engine in BrainEngineId.entries) {
                records[engine] = ProviderHealthRecord(engineId = engine)
            }
            _activeEngine.value = null
            _lastRoutingNote.value = "Ready"
            publishLocked()
        }
    }

    private fun publishLocked() {
        _healthState.value = records.toMap()
    }
}
