package com.ultra.assistant.memory

import android.content.Context
import com.ultra.assistant.data.LocalSettingsRepository
import com.ultra.assistant.firebase.CloudSyncRepository
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID
import com.ultra.assistant.data.UltraSettings
import kotlinx.coroutines.flow.first

class MemoryManager(
    context: Context,
    private val settingsRepository: LocalSettingsRepository = LocalSettingsRepository(context),
    @Suppress("UNUSED_PARAMETER")
    private val cloudSync: CloudSyncRepository? = null,
    private val d1CloudMemoryClient: D1CloudMemoryClient? = null
) {
    private val db = UltraDatabase.getInstance(context)
    private val memoryDao = db.memoryDao()
    private val legacyConversationDao = db.conversationDao()
    private val legacyAuditLogDao = db.auditLogDao()
    private val automationRuleDao = db.automationRuleDao()

    private val ioScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private val _activeSessionId = MutableStateFlow("default")
    val activeSessionIdFlow: StateFlow<String> = _activeSessionId.asStateFlow()

    private val _ephemeralMemories = MutableStateFlow<List<MemoryRecordEntity>>(emptyList())

    val memoriesFlow: Flow<List<MemoryRecordEntity>> = combine(
        memoryDao.observeAll(),
        _ephemeralMemories
    ) { persisted, ephemeral ->
        val decryptedPersisted = persisted.map { decryptRecordIfNeeded(it) }
        val seenIds = decryptedPersisted.map { it.id }.toSet()
        decryptedPersisted + ephemeral.filterNot { it.id in seenIds }
    }

    private val _ephemeralSessions = MutableStateFlow<List<ConversationSessionEntity>>(emptyList())
    val sessionsFlow: Flow<List<ConversationSessionEntity>> = _ephemeralSessions.asStateFlow()

    private val _ephemeralMessages =
        MutableStateFlow<Map<String, List<ConversationMessageEntity>>>(emptyMap())

    @OptIn(ExperimentalCoroutinesApi::class)
    val conversationFlow: Flow<List<ConversationMessageEntity>> =
        combine(_activeSessionId, _ephemeralMessages) { sid, bySession ->
            bySession[sid].orEmpty().takeLast(MAX_SESSION_MESSAGES)
        }

    private val _ephemeralAuditLogs = MutableStateFlow<List<AuditLogEntity>>(emptyList())
    val auditLogsFlow: Flow<List<AuditLogEntity>> = _ephemeralAuditLogs.asStateFlow()

    val automationRulesFlow: Flow<List<AutomationRuleEntity>> = automationRuleDao.observeAll()

    init {
        ioScope.launch {
            purgeLegacySessionTables()
            purgeExpiredMemories()
        }
    }

    private suspend fun purgeLegacySessionTables() {
        runCatching {
            legacyConversationDao.clearAll()
            legacyConversationDao.clearAllSessions()
            legacyAuditLogDao.clearAll()
        }
    }

    suspend fun startNewSession(): String {
        val newId = "chat_${System.currentTimeMillis()}_${UUID.randomUUID().toString().take(6)}"
        val now = System.currentTimeMillis()
        val session = ConversationSessionEntity(
            id = newId,
            title = "Active Session",
            createdAtMillis = now,
            updatedAtMillis = now
        )
        _ephemeralSessions.value =
            (listOf(session) + _ephemeralSessions.value.filterNot { it.id == newId })
                .take(MAX_RAM_SESSIONS)
        _activeSessionId.value = newId
        return newId
    }

    fun selectSession(sessionId: String) {
        _activeSessionId.value = sessionId
    }

    suspend fun deleteSession(sessionId: String) {
        _ephemeralMessages.value = _ephemeralMessages.value - sessionId
        _ephemeralSessions.value = _ephemeralSessions.value.filterNot { it.id == sessionId }
        if (_activeSessionId.value == sessionId) {
            _activeSessionId.value = "default"
        }
    }

    suspend fun saveMemory(
        category: String,
        title: String,
        content: String,
        source: String = "user",
        ttlDaysOverride: Int? = null,
        importance: Int = 6,
        persistent: Boolean = settingsRepository.longTermMemoryEnabled(),
        pinned: Boolean = false
    ): Boolean {
        if (!PrivacyGuard.isEligibleForAutoMemory(source, content)) {
            return false
        }

        val now = System.currentTimeMillis()
        val safeTitle = PrivacyGuard.redact(title).trim().take(80).ifBlank { "Memory" }
        val safeContent = PrivacyGuard.redact(content).trim().take(500)
        if (safeContent.isBlank()) return false

        val normalizedCategory = category.trim().uppercase().ifBlank { "KNOWLEDGE" }
        val vectorStr = MemorySemanticIndex.serializeVector(
            MemorySemanticIndex.embed("$safeTitle $safeContent")
        )

        if (!persistent || !settingsRepository.longTermMemoryEnabled()) {
            val ramExisting = _ephemeralMemories.value.map { it to it.content }
            val dup = MemorySemanticIndex.findDuplicateOrContradiction(
                ramExisting,
                normalizedCategory,
                safeTitle,
                safeContent
            )

            val record = MemoryRecordEntity(
                id = dup?.id ?: "tmp_${UUID.randomUUID().toString().replace("-", "").take(12)}",
                category = normalizedCategory,
                title = safeTitle,
                content = safeContent,
                createdAtMillis = dup?.createdAtMillis ?: now,
                expiresAtMillis = 0L,
                syncedToCloud = false,
                importance = importance.coerceIn(1, 10),
                accessCount = (dup?.accessCount ?: 0) + 1,
                lastAccessedMillis = now,
                updatedAtMillis = now,
                embeddingVector = vectorStr,
                encrypted = false,
                confidence = 0.9f,
                pinned = pinned || (dup?.pinned == true)
            )

            _ephemeralMemories.value =
                (listOf(record) + _ephemeralMemories.value.filterNot { it.id == record.id })
                    .take(MAX_SESSION_NOTES)

            return true
        }

        val currentRows = memoryDao.getActiveMemories(now, 150)
        val decryptedRows = currentRows.map { row ->
            val plain = decryptRecordIfNeeded(row)
            row to plain.content
        }

        val existingMatch = MemorySemanticIndex.findDuplicateOrContradiction(
            existing = decryptedRows,
            newCategory = normalizedCategory,
            newTitle = safeTitle,
            newContent = safeContent
        )

        val ttlDays = (ttlDaysOverride ?: settingsRepository.memoryTtlDays()).coerceIn(0, 3650)
        val expiresAt =
            if (ttlDaysOverride == 0 || pinned) 0L
            else now + ttlDays.toLong() * 86_400_000L

        val shouldEncrypt = settingsRepository.encryptLongTermMemory()
        val storedContent =
            if (shouldEncrypt) MemoryCrypto.encrypt(safeContent) else safeContent

        val entity = MemoryRecordEntity(
            id = existingMatch?.id
                ?: "mem_${UUID.randomUUID().toString().replace("-", "").take(14)}",
            category = normalizedCategory,
            title = safeTitle,
            content = storedContent,
            createdAtMillis = existingMatch?.createdAtMillis ?: now,
            expiresAtMillis = expiresAt,
            syncedToCloud = false,
            importance = maxOf(importance.coerceIn(1, 10), existingMatch?.importance ?: 5),
            accessCount = (existingMatch?.accessCount ?: 0) + 1,
            lastAccessedMillis = now,
            updatedAtMillis = now,
            embeddingVector = vectorStr,
            encrypted = shouldEncrypt,
            confidence = 0.92f,
            pinned = pinned || (existingMatch?.pinned == true)
        )

        memoryDao.upsert(entity)

        val settings = runCatching {
            settingsRepository.settingsFlow.first()
        }.getOrNull()

        val syncAllowed =
            settings?.cloudSyncEnabled == true || settingsRepository.cloudSyncEnabled()

        // FIX: Capture nullable property in a local val before checking it.
        val cloudClient = d1CloudMemoryClient

        if (syncAllowed && cloudClient?.isUserSignedIn() == true) {
            val baseUrl = settings?.workerEndpoint ?: settingsRepository.workerEndpoint()
            val workerToken = settings?.workerAuthToken.orEmpty()
            val encryptForCloud =
                settings?.encryptCloudMemory ?: settingsRepository.encryptCloudMemory()

            val payloadContent =
                if (encryptForCloud) MemoryCrypto.encrypt(safeContent) else safeContent

            val syncResult = runCatching {
                cloudClient.saveSnapshot(
                    baseUrl = baseUrl,
                    workerAuthToken = workerToken,
                    id = entity.id,
                    category = entity.category,
                    title = entity.title,
                    content = payloadContent,
                    encrypted = encryptForCloud,
                    ttlDays = ttlDays
                )
            }.getOrElse { Result.failure(it) }

            if (syncResult.isSuccess) {
                runCatching {
                    memoryDao.upsert(entity.copy(syncedToCloud = true))
                }
            }
        }

        return true
    }

    suspend fun searchMemories(
        query: String,
        limit: Int = 8
    ): List<MemoryRecordEntity> {
        val now = System.currentTimeMillis()
        val cleanQuery = query.trim()
        val persistedRows = memoryDao.getActiveMemories(now, 150)

        val ftsMatchedIds = if (cleanQuery.isNotBlank()) {
            val ftsQuery = MemorySemanticIndex.buildSafeFtsQuery(cleanQuery)
            if (ftsQuery.isNotBlank()) {
                runCatching {
                    memoryDao.searchFts(ftsQuery, now, 30).map { it.id }.toSet()
                }.getOrDefault(emptySet())
            } else {
                emptySet()
            }
        } else {
            emptySet()
        }

        val allRecords = (
            persistedRows.map { decryptRecordIfNeeded(it) } +
                _ephemeralMemories.value
            ).distinctBy { it.id }

        if (cleanQuery.isBlank()) {
            return allRecords
                .sortedWith(
                    compareByDescending<MemoryRecordEntity> { it.pinned }
                        .thenByDescending { it.importance }
                        .thenByDescending { it.updatedAtMillis }
                )
                .take(limit.coerceIn(1, 30))
        }

        val queryVec = MemorySemanticIndex.embed(cleanQuery)

        val ranked = allRecords
            .map { rec ->
                val score = MemorySemanticIndex.hybridScore(
                    query = cleanQuery,
                    queryVec = queryVec,
                    record = rec,
                    plainContent = rec.content,
                    nowMillis = now,
                    ftsMatched = rec.id in ftsMatchedIds
                )
                rec to score
            }
            .filter { it.second > 0.18 || it.first.pinned }
            .sortedByDescending { it.second }
            .take(limit.coerceIn(1, 30))
            .map { it.first }

        ranked.forEach { rec ->
            if (!rec.id.startsWith("tmp_")) {
                runCatching {
                    memoryDao.markAccessed(rec.id, now)
                }
            }
        }

        return ranked
    }

    suspend fun getPromptContextMemories(
        limit: Int = 8,
        queryHint: String = ""
    ): List<MemoryRecordEntity> {
        return if (queryHint.isNotBlank()) {
            searchMemories(queryHint, limit)
        } else {
            val now = System.currentTimeMillis()
            val persisted = memoryDao.getActiveMemories(now, limit.coerceIn(1, 20))
                .map { decryptRecordIfNeeded(it) }

            (persisted + _ephemeralMemories.value)
                .distinctBy { it.id }
                .take(limit.coerceIn(1, 20))
        }
    }

    suspend fun forgetMatching(query: String): Int {
        val clean = query.trim().lowercase()
        if (clean.isBlank()) return 0

        val now = System.currentTimeMillis()
        val persisted = memoryDao.getActiveMemories(now, 200)
            .map { decryptRecordIfNeeded(it) }

        val tokens = MemorySemanticIndex.tokenize(clean)
        var removed = 0

        for (rec in persisted) {
            val hay = "${rec.title} ${rec.content} ${rec.category}".lowercase()
            val match = hay.contains(clean) ||
                (tokens.isNotEmpty() && tokens.all { hay.contains(it) })

            if (match) {
                memoryDao.deleteById(rec.id)
                removed++
            }
        }

        val beforeRam = _ephemeralMemories.value.size

        _ephemeralMemories.value = _ephemeralMemories.value.filterNot { rec ->
            val hay = "${rec.title} ${rec.content}".lowercase()
            hay.contains(clean) ||
                (tokens.isNotEmpty() && tokens.all { hay.contains(it) })
        }

        removed += beforeRam - _ephemeralMemories.value.size

        // FIX: Capture nullable property in a local val before checking it.
        val cloudClient = d1CloudMemoryClient

        if (
            removed > 0 &&
            settingsRepository.cloudSyncEnabled() &&
            cloudClient?.isUserSignedIn() == true
        ) {
            val settings = runCatching {
                settingsRepository.settingsFlow.first()
            }.getOrNull()

            runCatching {
                cloudClient.deleteSnapshot(
                    baseUrl = settings?.workerEndpoint
                        ?: settingsRepository.workerEndpoint(),
                    workerAuthToken = settings?.workerAuthToken.orEmpty(),
                    query = query
                )
            }
        }

        return removed
    }

    suspend fun togglePinMemory(id: String) {
        if (id.startsWith("tmp_")) {
            _ephemeralMemories.value = _ephemeralMemories.value.map {
                if (it.id == id) it.copy(pinned = !it.pinned) else it
            }
            return
        }

        val existing = memoryDao.getById(id) ?: return
        memoryDao.setPinned(id, !existing.pinned, System.currentTimeMillis())
    }

    suspend fun deleteMemory(id: String) {
        _ephemeralMemories.value =
            _ephemeralMemories.value.filterNot { it.id == id }

        runCatching {
            memoryDao.deleteById(id)
        }

        // FIX: Capture nullable property in a local val before checking it.
        val cloudClient = d1CloudMemoryClient

        if (
            !id.startsWith("tmp_") &&
            settingsRepository.cloudSyncEnabled() &&
            cloudClient?.isUserSignedIn() == true
        ) {
            val settings = runCatching {
                settingsRepository.settingsFlow.first()
            }.getOrNull()

            runCatching {
                cloudClient.deleteSnapshot(
                    baseUrl = settings?.workerEndpoint
                        ?: settingsRepository.workerEndpoint(),
                    workerAuthToken = settings?.workerAuthToken.orEmpty(),
                    id = id
                )
            }
        }
    }

    suspend fun clearAllMemories() {
        _ephemeralMemories.value = emptyList()

        runCatching {
            memoryDao.clearAll()
        }

        // FIX: Capture nullable property in a local val before checking it.
        val cloudClient = d1CloudMemoryClient

        if (
            settingsRepository.cloudSyncEnabled() &&
            cloudClient?.isUserSignedIn() == true
        ) {
            val settings = runCatching {
                settingsRepository.settingsFlow.first()
            }.getOrNull()

            runCatching {
                cloudClient.clearAllSnapshots(
                    baseUrl = settings?.workerEndpoint
                        ?: settingsRepository.workerEndpoint(),
                    workerAuthToken = settings?.workerAuthToken.orEmpty()
                )
            }
        }
    }

    suspend fun purgeExpiredMemories(): Int {
        return runCatching {
            memoryDao.purgeExpired(System.currentTimeMillis())
        }.getOrDefault(0)
    }

    suspend fun pendingCloudSyncCount(): Int {
        val now = System.currentTimeMillis()
        return runCatching {
            memoryDao.getActiveMemories(now, 200).count { !it.syncedToCloud }
        }.getOrDefault(0)
    }

    suspend fun syncPendingMemoriesToCloud(
        baseUrl: String,
        workerToken: String
    ): Result<Int> {
        val client = d1CloudMemoryClient
            ?: return Result.failure(
                IllegalStateException("Cloud memory client unavailable")
            )

        val settings = runCatching {
            settingsRepository.settingsFlow.first()
        }.getOrNull()

        val syncEnabled =
            settings?.cloudSyncEnabled ?: settingsRepository.cloudSyncEnabled()

        if (!syncEnabled) {
            return Result.success(0)
        }

        if (!client.isUserSignedIn()) {
            return Result.failure(
                IllegalStateException(
                    "Google Sign-In required for Cloudflare D1 sync."
                )
            )
        }

        val effectiveUrl = UltraSettings.normalizeWorkerEndpoint(baseUrl)
        val now = System.currentTimeMillis()

        val encryptForCloud =
            settings?.encryptCloudMemory ?: settingsRepository.encryptCloudMemory()

        val defaultTtl =
            settings?.memoryTtlDays ?: settingsRepository.memoryTtlDays()

        val pending = memoryDao.getActiveMemories(now, 100)
            .filter { !it.syncedToCloud }

        var syncedCount = 0

        for (row in pending) {
            val plain = decryptRecordIfNeeded(row)

            if (!PrivacyGuard.isEligibleForAutoMemory("user", plain.content)) {
                continue
            }

            val safeTitle =
                PrivacyGuard.redact(plain.title).trim().take(80).ifBlank { "Memory" }

            val safeContent =
                PrivacyGuard.redact(plain.content).trim().take(500)

            if (safeContent.isBlank()) continue

            val payloadContent =
                if (encryptForCloud) MemoryCrypto.encrypt(safeContent)
                else safeContent

            val ttlDays =
                if (row.expiresAtMillis <= 0L) {
                    0
                } else {
                    ((row.expiresAtMillis - now) / 86_400_000L)
                        .toInt()
                        .coerceIn(1, 365)
                }

            val res = client.saveSnapshot(
                baseUrl = effectiveUrl,
                workerAuthToken = workerToken,
                id = row.id,
                category = row.category,
                title = safeTitle,
                content = payloadContent,
                encrypted = encryptForCloud,
                ttlDays = if (row.expiresAtMillis > 0L) ttlDays else defaultTtl
            )

            if (res.isFailure) {
                return Result.failure(
                    res.exceptionOrNull()
                        ?: IllegalStateException("Cloud sync failed")
                )
            }

            memoryDao.upsert(row.copy(syncedToCloud = true))
            syncedCount++
        }

        return Result.success(syncedCount)
    }

    suspend fun pullCloudMemories(
        baseUrl: String,
        workerToken: String
    ): Result<Int> {
        val client = d1CloudMemoryClient
            ?: return Result.failure(
                IllegalStateException("Cloud memory client unavailable")
            )

        if (!client.isUserSignedIn()) {
            return Result.failure(
                IllegalStateException(
                    "Google Sign-In required for Cloudflare D1 pull."
                )
            )
        }

        val effectiveUrl = UltraSettings.normalizeWorkerEndpoint(baseUrl)
        val listRes = client.listSnapshots(effectiveUrl, workerToken)

        if (listRes.isFailure) {
            return Result.failure(
                listRes.exceptionOrNull()
                    ?: IllegalStateException("Cloud pull failed")
            )
        }

        val snapshots = listRes.getOrDefault(emptyList())
        val now = System.currentTimeMillis()
        val encryptLocal = settingsRepository.encryptLongTermMemory()

        var imported = 0

        for (snap in snapshots) {
            val decrypted =
                if (snap.contentRedacted.startsWith("ENCv1:")) {
                    MemoryCrypto.decrypt(snap.contentRedacted)
                } else {
                    snap.contentRedacted
                }

            if (
                decrypted == "[Encrypted on another device]" ||
                !PrivacyGuard.isEligibleForAutoMemory("user", decrypted)
            ) {
                continue
            }

            val safeContent =
                PrivacyGuard.redact(decrypted).trim().take(500)

            if (safeContent.isBlank()) continue

            val existing = memoryDao.getById(snap.id)

            if (existing == null || snap.updatedAtMillis > existing.updatedAtMillis) {
                val stored =
                    if (encryptLocal) MemoryCrypto.encrypt(safeContent)
                    else safeContent

                val vectorStr = MemorySemanticIndex.serializeVector(
                    MemorySemanticIndex.embed("${snap.title} $safeContent")
                )

                memoryDao.upsert(
                    MemoryRecordEntity(
                        id = snap.id,
                        category = snap.category,
                        title = PrivacyGuard.redact(snap.title)
                            .trim()
                            .take(80)
                            .ifBlank { "Memory" },
                        content = stored,
                        createdAtMillis =
                            existing?.createdAtMillis ?: snap.updatedAtMillis,
                        expiresAtMillis = snap.expiresAtMillis,
                        syncedToCloud = true,
                        importance = existing?.importance ?: 6,
                        accessCount = existing?.accessCount ?: 1,
                        lastAccessedMillis = now,
                        updatedAtMillis = snap.updatedAtMillis,
                        embeddingVector = vectorStr,
                        encrypted = encryptLocal,
                        confidence = 0.9f,
                        pinned = existing?.pinned ?: false
                    )
                )

                imported++
            }
        }

        return Result.success(imported)
    }

    suspend fun exportMemoriesJson(): String {
        val now = System.currentTimeMillis()

        val persisted = runCatching {
            memoryDao.getActiveMemories(now, 500)
                .map { decryptRecordIfNeeded(it) }
        }.getOrDefault(emptyList())

        val combined = (persisted + _ephemeralMemories.value)
            .distinctBy { it.id }
            .sortedWith(
                compareByDescending<MemoryRecordEntity> { it.pinned }
                    .thenByDescending { it.updatedAtMillis }
            )

        val arr = JSONArray()

        for (item in combined) {
            val safeTitle = PrivacyGuard.redact(item.title)
            val safeContent = PrivacyGuard.redact(item.content)

            arr.put(
                JSONObject().apply {
                    put("id", item.id)
                    put("category", item.category)
                    put("title", safeTitle)
                    put("content", safeContent)
                    put("pinned", item.pinned)
                    put("encrypted", item.encrypted)
                    put("updatedAtMillis", item.updatedAtMillis)
                }
            )
        }

        return JSONObject().apply {
            put("app", "ULTRA AI")
            put("exportedAtMillis", now)
            put("count", arr.length())
            put("memories", arr)
        }.toString(2)
    }

    suspend fun recordConversationTurn(
        role: String,
        content: String,
        languageTag: String,
        providerLabel: String = "",
        thoughtSummary: String = ""
    ) {
        val sid = _activeSessionId.value
        val now = System.currentTimeMillis()
        val safeContent = PrivacyGuard.redact(content).take(2500)

        val currentList = _ephemeralMessages.value[sid].orEmpty()

        if (role == "user") {
            val existingSession =
                _ephemeralSessions.value.firstOrNull { it.id == sid }

            val title = existingSession?.title
                ?.takeIf {
                    it != "Active Session" && it != "Temporary Session"
                }
                ?: safeContent.trim().take(42).ifBlank { "Active Session" }

            val updatedSession = ConversationSessionEntity(
                id = sid,
                title = title,
                createdAtMillis = existingSession?.createdAtMillis ?: now,
                updatedAtMillis = now
            )

            _ephemeralSessions.value =
                (listOf(updatedSession) +
                    _ephemeralSessions.value.filterNot { it.id == sid })
                    .take(MAX_RAM_SESSIONS)
        }

        val entry = ConversationMessageEntity(
            id = now + currentList.size,
            sessionId = sid,
            role = role,
            content = safeContent,
            languageTag = languageTag,
            providerLabel = providerLabel,
            thoughtSummary = PrivacyGuard.redact(thoughtSummary).take(400),
            timestampMillis = now
        )

        val updatedMessages =
            (currentList + entry).takeLast(MAX_SESSION_MESSAGES)

        _ephemeralMessages.value =
            (_ephemeralMessages.value + (sid to updatedMessages))
                .let { map ->
                    if (map.size <= MAX_RAM_SESSIONS) {
                        map
                    } else {
                        map.entries
                            .toList()
                            .takeLast(MAX_RAM_SESSIONS)
                            .associate { it.toPair() }
                    }
                }
    }

    suspend fun getRecentConversation(
        limit: Int = 14
    ): List<ConversationMessageEntity> {
        val sid = _activeSessionId.value
        return _ephemeralMessages.value[sid]
            .orEmpty()
            .takeLast(limit.coerceIn(1, MAX_SESSION_MESSAGES))
    }

    suspend fun clearConversationHistory() {
        _ephemeralMessages.value = emptyMap()
        _ephemeralSessions.value = emptyList()
        _activeSessionId.value = "default"

        runCatching {
            legacyConversationDao.clearAll()
            legacyConversationDao.clearAllSessions()
        }
    }

    suspend fun recordAuditLog(
        toolId: String,
        riskLevel: String,
        status: String,
        summary: String,
        verified: Boolean
    ) {
        val id = "log_${UUID.randomUUID().toString().replace("-", "").take(12)}"
        val sanitized =
            PrivacyGuard.redact(summary).take(300).ifBlank { "Action executed" }

        val logEntry = AuditLogEntity(
            id = id,
            toolId = toolId,
            riskLevel = riskLevel,
            status = status,
            summary = sanitized,
            verified = verified
        )

        _ephemeralAuditLogs.value =
            (listOf(logEntry) + _ephemeralAuditLogs.value).take(MAX_AUDIT_LOGS)
    }

    suspend fun clearAuditLogs() {
        _ephemeralAuditLogs.value = emptyList()
        runCatching {
            legacyAuditLogDao.clearAll()
        }
    }

    fun clearTemporaryContext() {
        _ephemeralMessages.value = emptyMap()
        _ephemeralSessions.value = emptyList()
        _ephemeralMemories.value = emptyList()
        _ephemeralAuditLogs.value = emptyList()
        _activeSessionId.value = "default"

        ioScope.launch {
            purgeLegacySessionTables()
        }
    }

    suspend fun saveAutomationRule(
        name: String,
        description: String,
        triggerType: String,
        actionTool: String,
        actionArgsJson: String,
        enabled: Boolean = true
    ): AutomationRuleEntity {
        val id = "rule_${UUID.randomUUID().toString().replace("-", "").take(16)}"

        val entity = AutomationRuleEntity(
            id = id,
            name = name.trim().take(100),
            description = description.trim().take(500),
            triggerType = triggerType,
            actionTool = actionTool,
            actionArgsJson = actionArgsJson.take(1000),
            enabled = enabled
        )

        automationRuleDao.upsert(entity)
        return entity
    }

    suspend fun toggleAutomationRule(rule: AutomationRuleEntity) {
        val updated = rule.copy(enabled = !rule.enabled)
        automationRuleDao.upsert(updated)
    }

    suspend fun deleteAutomationRule(id: String) {
        automationRuleDao.deleteById(id)
    }

    suspend fun getEnabledAutomationRules(): List<AutomationRuleEntity> =
        automationRuleDao.getEnabledRules()

    private fun decryptRecordIfNeeded(
        record: MemoryRecordEntity
    ): MemoryRecordEntity {
        if (!record.encrypted && !record.content.startsWith("ENCv1:")) {
            return record
        }

        return record.copy(
            content = MemoryCrypto.decrypt(record.content)
        )
    }

    companion object {
        const val MAX_SESSION_MESSAGES = 36
        const val MAX_RAM_SESSIONS = 6
        const val MAX_SESSION_NOTES = 15
        const val MAX_AUDIT_LOGS = 30
    }
}