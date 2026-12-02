package com.ultra.assistant.data

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.floatPreferencesKey
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.ultra.assistant.BuildConfig
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map

private val Context.ultraDataStore: DataStore<Preferences> by preferencesDataStore(name = "ultra_preferences")

enum class AiProviderMode(val label: String, val workerProviderKey: String) {
    AUTO("Auto (Smart Routing)", "auto"),
    GEMINI("Gemini (Firebase AI + Worker)", "gemini"),
    OPENAI("OpenAI (via Worker)", "openai"),
    CLOUDFLARE_WORKER("Cloudflare Workers AI", "cloudflare");

    companion object {
        fun fromStored(raw: String?): AiProviderMode {
            val clean = raw?.trim().orEmpty()
            if (clean.equals("FIREBASE_AI", ignoreCase = true)) return GEMINI
            return entries.firstOrNull { it.name.equals(clean, ignoreCase = true) } ?: AUTO
        }
    }
}

enum class AiOperatingMode(val label: String) {
    AUTO("Auto (Online + Offline Fallback)"),
    ONLINE("Online AI Mode"),
    OFFLINE("Offline Local Mode")
}

enum class AiSpeedProfile(val label: String, val modelId: String) {
    TURBO("Turbo Speed (Instant)", "gemini-3.5-flash-lite"),
    BALANCED("Balanced (ChatGPT + Jarvis)", "gemini-3.8-flash"),
    DEEP_THINK("Deep Reasoning", "gemini-4-argon")
}

enum class VoiceGender(val label: String) {
    FEMALE("Female Voice"),
    MALE("Male Voice")
}

enum class AssistantPersonality(val label: String, val tagline: String) {
    JARVIS("JARVIS", "Composed, tactical, intelligent precision"),
    PROFESSIONAL("Professional", "Concise, structured, executive clarity"),
    FRIENDLY("Friendly", "Warm, empathetic, natural companion"),
    TECHNICAL("Technical Expert", "Deep engineering & code precision"),
    RESEARCH("Research Analyst", "Evidence-first, citations & trade-offs"),
    SIMPLE("Simple Explanation", "Plain language, clear everyday analogies")
}

enum class ChatBackgroundStyle(val label: String) {
    NEURAL_COSMOS("Neural Cosmos"),
    QUANTUM_GRID("Quantum Grid"),
    AURORA_SILK("Aurora Silk"),
    PURE_OBSIDIAN("Pure Obsidian")
}

enum class UltraThemeStyle(val label: String) {
    CYBER_CYAN("Cyber Cyan"),
    EMERALD_PULSE("Emerald Pulse"),
    AURORA_VIOLET("Aurora Violet")
}

data class UltraSettings(
    val userDisplayName: String = "",
    val assistantName: String = "ULTRA AI",
    val appUiLanguage: String = "English",
    val language: String = "Auto",
    val languageAutoDetect: Boolean = true,
    val wakePhrase: String = "Hey Ultra",
    val voiceGender: VoiceGender = VoiceGender.FEMALE,
    val voiceSpeed: Float = 1.0f,
    val voicePitch: Float = 1.0f,
    val voiceVolume: Float = 0.95f,
    val autoSpeakChatReplies: Boolean = false,
    val personalityMode: AssistantPersonality = AssistantPersonality.JARVIS,
    val operatingMode: AiOperatingMode = AiOperatingMode.AUTO,
    val aiProviderMode: AiProviderMode = AiProviderMode.AUTO,
    val aiSpeedProfile: AiSpeedProfile = AiSpeedProfile.BALANCED,
    val geminiModel: String = "gemini-3.8-flash",
    val workerEndpoint: String = DEFAULT_WORKER_ENDPOINT,
    val workerAuthToken: String = "",
    val backgroundStyle: ChatBackgroundStyle = ChatBackgroundStyle.NEURAL_COSMOS,
    val uiThemeStyle: UltraThemeStyle = UltraThemeStyle.CYBER_CYAN,
    val floatingAssistantEnabled: Boolean = false,
    val continuousListening: Boolean = true,
    val ambientEdgeGlowEnabled: Boolean = true,
    val longTermMemoryEnabled: Boolean = true,
    val encryptLongTermMemory: Boolean = true,
    val autoResearchCitations: Boolean = true,
    val cloudSyncEnabled: Boolean = false,
    val encryptCloudMemory: Boolean = false,
    val memoryTtlDays: Int = 30,
    val allowNotificationContext: Boolean = false,
    val requireSmsConfirmation: Boolean = true,
    val requireCallConfirmation: Boolean = true,
    val directSmsEnabled: Boolean = false,
    val batteryConsciousListening: Boolean = true
) {
    companion object {
        const val DEFAULT_WORKER_ENDPOINT = "https://ultra-ai-voice.ultraloader.workers.dev/"
        private const val LEGACY_WORKER_HOST = "ultra-ai-assistant.ultraloader.workers.dev"

        fun normalizeWorkerEndpoint(raw: String?): String {
            var clean = raw?.trim().orEmpty()
                .substringBefore("?")
                .substringBefore("#")
                .trim()
            val suffixes = listOf(
                "/api/tools/validate",
                "/api/transcribe",
                "/api/automation",
                "/api/awareness",
                "/api/research",
                "/api/execute",
                "/api/memory",
                "/api/status",
                "/api/voice",
                "/api/tts",
                "/api/tools",
                "/api/tasks",
                "/api/audit",
                "/health"
            )
            var changed = true
            while (changed) {
                changed = false
                while (clean.endsWith("/")) {
                    clean = clean.dropLast(1)
                    changed = true
                }
                for (suffix in suffixes) {
                    if (clean.endsWith(suffix, ignoreCase = true)) {
                        clean = clean.dropLast(suffix.length)
                        changed = true
                    }
                }
            }
            val lower = clean.lowercase()
            val isLegacyOrInsecure = clean.isBlank() ||
                !lower.startsWith("https://") ||
                lower.contains(LEGACY_WORKER_HOST) ||
                lower.contains("example.workers.dev") ||
                lower.contains("your-worker")
            return if (isLegacyOrInsecure) DEFAULT_WORKER_ENDPOINT else "$clean/"
        }

        fun buildWorkerEndpointUrl(baseUrl: String?, path: String): String {
            val cleanBase = normalizeWorkerEndpoint(baseUrl).trimEnd('/')
            val cleanPath = path.trim().trimStart('/').trimEnd('/')
            return if (cleanPath.isEmpty()) "$cleanBase/" else "$cleanBase/$cleanPath"
        }

        private const val TOKEN_PLACEHOLDER = "ULTRA_AUTH_TOKEN_NOT_SET"

        fun sanitizeWorkerAuthToken(raw: String?): String {
            var clean = raw?.trim().orEmpty()
            while (clean.startsWith("Bearer ", ignoreCase = true)) {
                clean = clean.substring(7).trim()
            }
            return if (clean.isEmpty() || clean == TOKEN_PLACEHOLDER) "" else clean
        }

        fun isBuildTimeTokenConfigured(): Boolean =
            sanitizeWorkerAuthToken(BuildConfig.ULTRA_AUTH_TOKEN).isNotEmpty()

        fun resolveWorkerAuthToken(rawToken: String?): String {
            val explicit = sanitizeWorkerAuthToken(rawToken)
            if (explicit.isNotEmpty()) return explicit
            return sanitizeWorkerAuthToken(BuildConfig.ULTRA_AUTH_TOKEN)
        }

        fun hasWorkerAuthToken(rawToken: String?): Boolean =
            resolveWorkerAuthToken(rawToken).isNotEmpty()
    }
}

class LocalSettingsRepository(context: Context) {
    private val appContext = context.applicationContext
    private val prefs = appContext.getSharedPreferences("ultra_local_settings", Context.MODE_PRIVATE)

    // Synchronous accessors preserved for VoiceAssistantService & Broadcast/Overlay updates
    fun userDisplayName(): String = prefs.getString("user_display_name", "")?.trim().orEmpty()

    fun setUserDisplayNameSync(name: String) {
        prefs.edit().putString("user_display_name", name.trim().take(60)).apply()
    }

    fun assistantName(): String = prefs.getString("assistant_name", "ULTRA AI")?.trim().orEmpty().ifBlank { "ULTRA AI" }

    fun appUiLanguage(): String = prefs.getString("app_ui_language", "English") ?: "English"

    fun language(): String = prefs.getString("language", "Auto") ?: "Auto"

    fun setLanguage(v: String) {
        prefs.edit().putString("language", v).apply()
    }

    fun languageAutoDetect(): Boolean = prefs.getBoolean("language_auto_detect", true)

    fun wakePhrase(): String = prefs.getString("wake_phrase", "Hey Ultra") ?: "Hey Ultra"

    fun voiceGender(): VoiceGender =
        enumValues<VoiceGender>().firstOrNull { it.name == prefs.getString("voice_gender", VoiceGender.FEMALE.name) }
            ?: VoiceGender.FEMALE

    fun setVoiceGenderSync(gender: VoiceGender) {
        prefs.edit().putString("voice_gender", gender.name).apply()
    }

    fun voiceSpeed(): Float = prefs.getFloat("voice_speed", 1.0f).coerceIn(0.75f, 1.35f)

    fun voicePitch(): Float = prefs.getFloat("voice_pitch", 1.0f).coerceIn(0.75f, 1.35f)

    fun voiceVolume(): Float = prefs.getFloat("voice_volume", 0.95f).coerceIn(0.1f, 1.0f)

    fun personalityMode(): AssistantPersonality =
        enumValues<AssistantPersonality>().firstOrNull { it.name == prefs.getString("personality_mode", AssistantPersonality.JARVIS.name) }
            ?: AssistantPersonality.JARVIS

    fun continuousListening(): Boolean = prefs.getBoolean("continuous_listening", true)

    fun floatingAssistantEnabled(): Boolean = prefs.getBoolean("floating_assistant", false)

    fun ambientEdgeGlowEnabled(): Boolean = prefs.getBoolean("ambient_edge_glow", true)

    fun batteryConsciousListening(): Boolean = prefs.getBoolean("battery_conscious_listening", true)

    fun longTermMemoryEnabled(): Boolean = prefs.getBoolean("long_term_memory_enabled", true)

    fun encryptLongTermMemory(): Boolean = prefs.getBoolean("encrypt_long_term_memory", true)

    fun cloudSyncEnabled(): Boolean = prefs.getBoolean("cloud_sync_enabled", false)

    fun encryptCloudMemory(): Boolean = prefs.getBoolean("encrypt_cloud_memory", false)

    fun memoryTtlDays(): Int = prefs.getInt("memory_ttl_days", 30).coerceIn(1, 365)

    fun operatingMode(): AiOperatingMode =
        enumValues<AiOperatingMode>().firstOrNull { it.name == prefs.getString("operating_mode", AiOperatingMode.AUTO.name) }
            ?: AiOperatingMode.AUTO

    fun aiProviderMode(): AiProviderMode =
        AiProviderMode.fromStored(prefs.getString("ai_provider_mode", AiProviderMode.AUTO.name))

    fun workerEndpoint(): String = UltraSettings.normalizeWorkerEndpoint(prefs.getString("worker_endpoint", null))

    fun voiceName(): String? = prefs.getString("voice_name", null)

    fun setVoiceSpeedSync(speed: Float) {
        prefs.edit().putFloat("voice_speed", speed.coerceIn(0.75f, 1.35f)).apply()
    }

    fun setVoicePitchSync(pitch: Float) {
        prefs.edit().putFloat("voice_pitch", pitch.coerceIn(0.75f, 1.35f)).apply()
    }

    fun setFloatingAssistantEnabledSync(enabled: Boolean) {
        prefs.edit().putBoolean("floating_assistant", enabled).apply()
    }

    val settingsFlow: Flow<UltraSettings> = appContext.ultraDataStore.data.map { data ->
        parseSettings(data)
    }

    @androidx.annotation.VisibleForTesting
    suspend fun resetDefaultsForTests() {
        appContext.ultraDataStore.edit { it.clear() }
        prefs.edit().clear().commit()
    }

    suspend fun updateUserDisplayName(name: String) {
        val clean = name.trim().take(60)
        updateSettings { it.copy(userDisplayName = clean) }
    }

    suspend fun updateSettings(transform: (UltraSettings) -> UltraSettings) {
        appContext.ultraDataStore.edit { data ->
            val current = parseSettings(data)
            val next = transform(current)
            val cleanName = next.userDisplayName.trim().take(60)
            val cleanAssistantName = next.assistantName.trim().take(30).ifBlank { "ULTRA AI" }
            val normalizedWorker = UltraSettings.normalizeWorkerEndpoint(next.workerEndpoint)
            data[KEY_USER_DISPLAY_NAME] = cleanName
            data[KEY_ASSISTANT_NAME] = cleanAssistantName
            data[KEY_APP_UI_LANGUAGE] = next.appUiLanguage.ifBlank { "English" }
            data[KEY_LANGUAGE] = next.language.ifBlank { "Auto" }
            data[KEY_LANGUAGE_AUTO_DETECT] = next.languageAutoDetect
            data[KEY_WAKE_PHRASE] = next.wakePhrase.trim().ifBlank { "Hey Ultra" }
            data[KEY_VOICE_GENDER] = next.voiceGender.name
            data[KEY_VOICE_SPEED] = next.voiceSpeed.coerceIn(0.75f, 1.35f)
            data[KEY_VOICE_PITCH] = next.voicePitch.coerceIn(0.75f, 1.35f)
            data[KEY_VOICE_VOLUME] = next.voiceVolume.coerceIn(0.1f, 1.0f)
            data[KEY_AUTO_SPEAK_CHAT] = next.autoSpeakChatReplies
            data[KEY_PERSONALITY_MODE] = next.personalityMode.name
            data[KEY_OPERATING_MODE] = next.operatingMode.name
            data[KEY_AI_PROVIDER] = next.aiProviderMode.name
            data[KEY_AI_SPEED_PROFILE] = next.aiSpeedProfile.name
            data[KEY_GEMINI_MODEL] = next.geminiModel
            data[KEY_WORKER_ENDPOINT] = normalizedWorker
            data[KEY_WORKER_TOKEN] = UltraSettings.sanitizeWorkerAuthToken(next.workerAuthToken)
            data[KEY_BG_STYLE] = next.backgroundStyle.name
            data[KEY_THEME_STYLE] = next.uiThemeStyle.name
            data[KEY_FLOATING_ASSISTANT] = next.floatingAssistantEnabled
            data[KEY_CONTINUOUS_LISTENING] = next.continuousListening
            data[KEY_AMBIENT_EDGE_GLOW] = next.ambientEdgeGlowEnabled
            data[KEY_LONG_TERM_MEMORY] = next.longTermMemoryEnabled
            data[KEY_ENCRYPT_LONG_TERM] = next.encryptLongTermMemory
            data[KEY_AUTO_RESEARCH_CITATIONS] = next.autoResearchCitations
            data[KEY_CLOUD_SYNC] = next.cloudSyncEnabled
            data[KEY_ENCRYPT_CLOUD] = next.encryptCloudMemory
            data[KEY_MEMORY_TTL_DAYS] = next.memoryTtlDays.coerceIn(1, 365)
            data[KEY_ALLOW_NOTIF_CTX] = next.allowNotificationContext
            data[KEY_REQUIRE_SMS_CONFIRM] = next.requireSmsConfirmation
            data[KEY_REQUIRE_CALL_CONFIRM] = next.requireCallConfirmation
            data[KEY_DIRECT_SMS] = next.directSmsEnabled
            data[KEY_BATTERY_CONSCIOUS] = next.batteryConsciousListening

            prefs.edit()
                .putString("user_display_name", cleanName)
                .putString("assistant_name", cleanAssistantName)
                .putString("app_ui_language", next.appUiLanguage.ifBlank { "English" })
                .putString("language", next.language.ifBlank { "Auto" })
                .putBoolean("language_auto_detect", next.languageAutoDetect)
                .putString("wake_phrase", next.wakePhrase.trim().ifBlank { "Hey Ultra" })
                .putString("voice_gender", next.voiceGender.name)
                .putFloat("voice_speed", next.voiceSpeed.coerceIn(0.75f, 1.35f))
                .putFloat("voice_pitch", next.voicePitch.coerceIn(0.75f, 1.35f))
                .putFloat("voice_volume", next.voiceVolume.coerceIn(0.1f, 1.0f))
                .putString("personality_mode", next.personalityMode.name)
                .putString("operating_mode", next.operatingMode.name)
                .putString("ai_provider_mode", next.aiProviderMode.name)
                .putString("worker_endpoint", normalizedWorker)
                .putBoolean("continuous_listening", next.continuousListening)
                .putBoolean("floating_assistant", next.floatingAssistantEnabled)
                .putBoolean("ambient_edge_glow", next.ambientEdgeGlowEnabled)
                .putBoolean("long_term_memory_enabled", next.longTermMemoryEnabled)
                .putBoolean("encrypt_long_term_memory", next.encryptLongTermMemory)
                .putBoolean("cloud_sync_enabled", next.cloudSyncEnabled)
                .putBoolean("encrypt_cloud_memory", next.encryptCloudMemory)
                .putInt("memory_ttl_days", next.memoryTtlDays.coerceIn(1, 365))
                .putBoolean("battery_conscious_listening", next.batteryConsciousListening)
                .apply()
        }
    }

    private fun parseSettings(data: Preferences): UltraSettings {
        val provider = AiProviderMode.fromStored(data[KEY_AI_PROVIDER])
        val speedProfile = enumValues<AiSpeedProfile>().firstOrNull { it.name == data[KEY_AI_SPEED_PROFILE] }
            ?: AiSpeedProfile.BALANCED
        val opMode = enumValues<AiOperatingMode>().firstOrNull { it.name == data[KEY_OPERATING_MODE] }
            ?: operatingMode()
        val gender = enumValues<VoiceGender>().firstOrNull { it.name == data[KEY_VOICE_GENDER] }
            ?: voiceGender()
        val personality = enumValues<AssistantPersonality>().firstOrNull { it.name == data[KEY_PERSONALITY_MODE] }
            ?: personalityMode()
        val bg = enumValues<ChatBackgroundStyle>().firstOrNull { it.name == data[KEY_BG_STYLE] }
            ?: ChatBackgroundStyle.NEURAL_COSMOS
        val theme = enumValues<UltraThemeStyle>().firstOrNull { it.name == data[KEY_THEME_STYLE] }
            ?: UltraThemeStyle.CYBER_CYAN
        return UltraSettings(
            userDisplayName = (data[KEY_USER_DISPLAY_NAME] ?: userDisplayName()).trim().take(60),
            assistantName = (data[KEY_ASSISTANT_NAME] ?: assistantName()).trim().take(30).ifBlank { "ULTRA AI" },
            appUiLanguage = data[KEY_APP_UI_LANGUAGE] ?: appUiLanguage(),
            language = data[KEY_LANGUAGE] ?: language(),
            languageAutoDetect = data[KEY_LANGUAGE_AUTO_DETECT] ?: languageAutoDetect(),
            wakePhrase = data[KEY_WAKE_PHRASE] ?: wakePhrase(),
            voiceGender = gender,
            voiceSpeed = (data[KEY_VOICE_SPEED] ?: voiceSpeed()).coerceIn(0.75f, 1.35f),
            voicePitch = (data[KEY_VOICE_PITCH] ?: voicePitch()).coerceIn(0.75f, 1.35f),
            voiceVolume = (data[KEY_VOICE_VOLUME] ?: voiceVolume()).coerceIn(0.1f, 1.0f),
            autoSpeakChatReplies = data[KEY_AUTO_SPEAK_CHAT] ?: false,
            personalityMode = personality,
            operatingMode = opMode,
            aiProviderMode = provider,
            aiSpeedProfile = speedProfile,
            geminiModel = data[KEY_GEMINI_MODEL] ?: speedProfile.modelId,
            workerEndpoint = UltraSettings.normalizeWorkerEndpoint(data[KEY_WORKER_ENDPOINT]),
            workerAuthToken = data[KEY_WORKER_TOKEN] ?: "",
            backgroundStyle = bg,
            uiThemeStyle = theme,
            floatingAssistantEnabled = data[KEY_FLOATING_ASSISTANT] ?: floatingAssistantEnabled(),
            continuousListening = data[KEY_CONTINUOUS_LISTENING] ?: continuousListening(),
            ambientEdgeGlowEnabled = data[KEY_AMBIENT_EDGE_GLOW] ?: ambientEdgeGlowEnabled(),
            longTermMemoryEnabled = data[KEY_LONG_TERM_MEMORY] ?: longTermMemoryEnabled(),
            encryptLongTermMemory = data[KEY_ENCRYPT_LONG_TERM] ?: encryptLongTermMemory(),
            autoResearchCitations = data[KEY_AUTO_RESEARCH_CITATIONS] ?: true,
            cloudSyncEnabled = data[KEY_CLOUD_SYNC] ?: cloudSyncEnabled(),
            encryptCloudMemory = data[KEY_ENCRYPT_CLOUD] ?: encryptCloudMemory(),
            memoryTtlDays = (data[KEY_MEMORY_TTL_DAYS] ?: memoryTtlDays()).coerceIn(1, 365),
            allowNotificationContext = data[KEY_ALLOW_NOTIF_CTX] ?: false,
            requireSmsConfirmation = data[KEY_REQUIRE_SMS_CONFIRM] ?: true,
            requireCallConfirmation = data[KEY_REQUIRE_CALL_CONFIRM] ?: true,
            directSmsEnabled = data[KEY_DIRECT_SMS] ?: false,
            batteryConsciousListening = data[KEY_BATTERY_CONSCIOUS] ?: true
        )
    }

    private companion object {
        val KEY_USER_DISPLAY_NAME = stringPreferencesKey("user_display_name")
        val KEY_ASSISTANT_NAME = stringPreferencesKey("assistant_name")
        val KEY_APP_UI_LANGUAGE = stringPreferencesKey("app_ui_language")
        val KEY_LANGUAGE = stringPreferencesKey("language")
        val KEY_LANGUAGE_AUTO_DETECT = booleanPreferencesKey("language_auto_detect")
        val KEY_WAKE_PHRASE = stringPreferencesKey("wake_phrase")
        val KEY_VOICE_GENDER = stringPreferencesKey("voice_gender")
        val KEY_VOICE_SPEED = floatPreferencesKey("voice_speed")
        val KEY_VOICE_PITCH = floatPreferencesKey("voice_pitch")
        val KEY_VOICE_VOLUME = floatPreferencesKey("voice_volume")
        val KEY_AUTO_SPEAK_CHAT = booleanPreferencesKey("auto_speak_chat_replies")
        val KEY_PERSONALITY_MODE = stringPreferencesKey("personality_mode")
        val KEY_OPERATING_MODE = stringPreferencesKey("operating_mode")
        val KEY_AI_PROVIDER = stringPreferencesKey("ai_provider_mode")
        val KEY_AI_SPEED_PROFILE = stringPreferencesKey("ai_speed_profile")
        val KEY_GEMINI_MODEL = stringPreferencesKey("gemini_model")
        val KEY_WORKER_ENDPOINT = stringPreferencesKey("worker_endpoint")
        val KEY_WORKER_TOKEN = stringPreferencesKey("worker_auth_token")
        val KEY_BG_STYLE = stringPreferencesKey("background_style")
        val KEY_THEME_STYLE = stringPreferencesKey("ui_theme_style")
        val KEY_FLOATING_ASSISTANT = booleanPreferencesKey("floating_assistant")
        val KEY_CONTINUOUS_LISTENING = booleanPreferencesKey("continuous_listening")
        val KEY_AMBIENT_EDGE_GLOW = booleanPreferencesKey("ambient_edge_glow")
        val KEY_LONG_TERM_MEMORY = booleanPreferencesKey("long_term_memory_enabled")
        val KEY_ENCRYPT_LONG_TERM = booleanPreferencesKey("encrypt_long_term_memory")
        val KEY_AUTO_RESEARCH_CITATIONS = booleanPreferencesKey("auto_research_citations")
        val KEY_CLOUD_SYNC = booleanPreferencesKey("cloud_sync_enabled")
        val KEY_ENCRYPT_CLOUD = booleanPreferencesKey("encrypt_cloud_memory")
        val KEY_MEMORY_TTL_DAYS = intPreferencesKey("memory_ttl_days")
        val KEY_ALLOW_NOTIF_CTX = booleanPreferencesKey("allow_notification_context")
        val KEY_REQUIRE_SMS_CONFIRM = booleanPreferencesKey("require_sms_confirmation")
        val KEY_REQUIRE_CALL_CONFIRM = booleanPreferencesKey("require_call_confirmation")
        val KEY_DIRECT_SMS = booleanPreferencesKey("direct_sms_enabled")
        val KEY_BATTERY_CONSCIOUS = booleanPreferencesKey("battery_conscious_listening")
    }
}
