package com.ultra.assistant.awareness

import android.app.ActivityManager
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.BatteryManager
import android.os.Build
import android.os.Environment
import android.os.StatFs
import com.ultra.assistant.VoiceAssistantService
import com.ultra.assistant.control.UltraAccessibilityService
import com.ultra.assistant.data.NetworkMonitor
import com.ultra.assistant.memory.PrivacyGuard
import com.ultra.assistant.permissions.PermissionAuditSnapshot
import com.ultra.assistant.permissions.PermissionManager
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.util.Locale

data class AwarenessSnapshot(
    val isOnline: Boolean = false,
    val batteryPercent: Int = -1,
    val isCharging: Boolean = false,
    val freeRamGb: Double = 0.0,
    val totalRamGb: Double = 0.0,
    val freeStorageGb: Double = 0.0,
    val totalStorageGb: Double = 0.0,
    val deviceModel: String = "${Build.MANUFACTURER} ${Build.MODEL}",
    val androidVersion: String = Build.VERSION.RELEASE ?: "14",
    val activePackage: String = "",
    val activeScreenSummary: String = "",
    val voiceState: String = "IDLE",
    val permissions: PermissionAuditSnapshot? = null,
    val adaptiveRecommendation: String = "Balanced AI mode ready.",
    val timestampMillis: Long = System.currentTimeMillis()
) {
    fun toCompactPromptSummary(): String {
        val parts = mutableListOf<String>()
        parts += if (isOnline) "Network=Online" else "Network=Offline"
        if (batteryPercent >= 0) {
            parts += "Battery=$batteryPercent%${if (isCharging) " (Charging)" else ""}"
        }
        if (totalRamGb > 0) {
            parts += String.format(Locale.US, "RAM=%.1f/%.1fGB free", freeRamGb, totalRamGb)
        }
        if (totalStorageGb > 0) {
            parts += String.format(Locale.US, "Storage=%.1f/%.1fGB free", freeStorageGb, totalStorageGb)
        }
        if (activePackage.isNotBlank()) {
            parts += "ActiveApp=$activePackage"
        }
        parts += "VoiceState=$voiceState"
        if (adaptiveRecommendation.isNotBlank()) {
            parts += "Hint=$adaptiveRecommendation"
        }
        return parts.joinToString(" | ")
    }
}

class AwarenessEngine(
    context: Context,
    private val networkMonitor: NetworkMonitor
) {
    private val appContext = context.applicationContext
    private val _snapshot = MutableStateFlow(AwarenessSnapshot())
    val snapshot: StateFlow<AwarenessSnapshot> = _snapshot.asStateFlow()

    fun refresh(): AwarenessSnapshot {
        val online = networkMonitor.checkCurrentConnectivity()
        val batteryPair = readBatteryState()
        val ramPair = readRamStats()
        val storagePair = readStorageStats()
        val screen = UltraAccessibilityService.latestSnapshotFlow.value
        val perms = PermissionManager.snapshot(appContext)
        val voiceState = VoiceAssistantService.currentState

        val activeScreenText = screen?.let { snap ->
            val preview = snap.elements.take(5).mapNotNull { el ->
                el.text.ifBlank { el.contentDescription }.takeIf { it.isNotBlank() }
            }.joinToString(", ")
            PrivacyGuard.redact(preview).take(160)
        }.orEmpty()

        val recommendation = when {
            !online -> "Offline detected: using local device agent & cached tools."
            batteryPair.first in 1..15 && !batteryPair.second -> "Low battery (${batteryPair.first}%): battery-conscious listening & concise replies recommended."
            !perms.microphoneGranted -> "Grant Microphone permission to enable hands-free voice control."
            !perms.accessibilityEnabled -> "Enable Accessibility Service for full multi-step UI automation."
            else -> "Systems nominal: Full JARVIS + Cloud AI ready."
        }

        val updated = AwarenessSnapshot(
            isOnline = online,
            batteryPercent = batteryPair.first,
            isCharging = batteryPair.second,
            freeRamGb = ramPair.first,
            totalRamGb = ramPair.second,
            freeStorageGb = storagePair.first,
            totalStorageGb = storagePair.second,
            activePackage = screen?.packageName.orEmpty(),
            activeScreenSummary = activeScreenText,
            voiceState = voiceState,
            permissions = perms,
            adaptiveRecommendation = recommendation,
            timestampMillis = System.currentTimeMillis()
        )
        _snapshot.value = updated
        return updated
    }

    private fun readBatteryState(): Pair<Int, Boolean> = runCatching {
        val intent = appContext.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
        val level = intent?.getIntExtra(BatteryManager.EXTRA_LEVEL, -1) ?: -1
        val scale = intent?.getIntExtra(BatteryManager.EXTRA_SCALE, 100) ?: 100
        val status = intent?.getIntExtra(BatteryManager.EXTRA_STATUS, -1) ?: -1
        val charging = status == BatteryManager.BATTERY_STATUS_CHARGING || status == BatteryManager.BATTERY_STATUS_FULL
        val pct = if (level >= 0 && scale > 0) (level * 100) / scale else -1
        pct to charging
    }.getOrDefault(-1 to false)

    private fun readRamStats(): Pair<Double, Double> = runCatching {
        val am = appContext.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager
        val mi = ActivityManager.MemoryInfo()
        am?.getMemoryInfo(mi)
        val avail = mi.availMem / (1024.0 * 1024.0 * 1024.0)
        val total = mi.totalMem / (1024.0 * 1024.0 * 1024.0)
        avail to total
    }.getOrDefault(0.0 to 0.0)

    private fun readStorageStats(): Pair<Double, Double> = runCatching {
        val stat = StatFs(Environment.getDataDirectory().path)
        val free = (stat.availableBlocksLong * stat.blockSizeLong) / (1024.0 * 1024.0 * 1024.0)
        val total = (stat.blockCountLong * stat.blockSizeLong) / (1024.0 * 1024.0 * 1024.0)
        free to total
    }.getOrDefault(0.0 to 0.0)
}
