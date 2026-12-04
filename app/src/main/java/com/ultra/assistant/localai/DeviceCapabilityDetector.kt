package com.ultra.assistant.localai

import android.app.ActivityManager
import android.content.Context
import android.os.Build
import android.os.StatFs
import java.io.File

enum class DeviceRamTier(val label: String) {
    UNSUPPORTED_LOW_RAM("Low RAM (< 2 GB)"),
    LOW_1B("Low RAM (<= 4 GB • Best: 1B–1.5B)"),
    MEDIUM_3B("Balanced (4–8 GB • Best: 3B)"),
    HIGH_8B("High RAM (>= 8 GB • Best: 7B–8B)")
}

data class DeviceCapabilities(
    val totalRamMb: Long,
    val availableRamMb: Long,
    val freeStorageBytes: Long,
    val cpuCores: Int,
    val supportedAbis: List<String>,
    val sdkInt: Int,
    val is64BitSupported: Boolean,
    val nativeRuntimeApiSupported: Boolean,
    val ramTier: DeviceRamTier,
    val recommendedContextTokens: Int,
    val recommendedThreads: Int
) {
    val freeStorageGb: Double
        get() = freeStorageBytes / (1024.0 * 1024.0 * 1024.0)

    fun hasSufficientStorageFor(modelBytes: Long, safetyFactor: Double = 1.25): Boolean {
        if (modelBytes <= 0L) return false
        val required = (modelBytes * safetyFactor).toLong()
        return freeStorageBytes >= required
    }

    fun canSafelyRun(minRamMb: Long): Boolean {
        if (minRamMb <= 0L) return true
        return totalRamMb >= (minRamMb * 0.85).toLong()
    }
}

fun interface DeviceMetricsProvider {
    fun read(): RawDeviceMetrics
}

data class RawDeviceMetrics(
    val totalRamMb: Long,
    val availableRamMb: Long,
    val freeStorageBytes: Long,
    val cpuCores: Int,
    val supportedAbis: List<String>,
    val sdkInt: Int
)

class DeviceCapabilityDetector(
    context: Context,
    private val metricsProvider: DeviceMetricsProvider = DefaultMetricsProvider(context.applicationContext)
) {
    fun detect(): DeviceCapabilities {
        val raw = metricsProvider.read()
        val is64Bit = raw.supportedAbis.any { it.contains("64") }
        val apiSupported = raw.sdkInt >= Build.VERSION_CODES.O && (is64Bit || raw.supportedAbis.isNotEmpty())
        val ramTier = when {
            raw.totalRamMb < 2048L -> DeviceRamTier.UNSUPPORTED_LOW_RAM
            raw.totalRamMb <= 4608L -> DeviceRamTier.LOW_1B
            raw.totalRamMb < 7680L -> DeviceRamTier.MEDIUM_3B
            else -> DeviceRamTier.HIGH_8B
        }
        val contextTokens = when (ramTier) {
            DeviceRamTier.UNSUPPORTED_LOW_RAM -> 1024
            DeviceRamTier.LOW_1B -> 1536
            DeviceRamTier.MEDIUM_3B -> 2048
            DeviceRamTier.HIGH_8B -> 4096
        }
        val threads = (raw.cpuCores / 2).coerceIn(2, 6)
        return DeviceCapabilities(
            totalRamMb = raw.totalRamMb,
            availableRamMb = raw.availableRamMb,
            freeStorageBytes = raw.freeStorageBytes,
            cpuCores = raw.cpuCores,
            supportedAbis = raw.supportedAbis,
            sdkInt = raw.sdkInt,
            is64BitSupported = is64Bit,
            nativeRuntimeApiSupported = apiSupported,
            ramTier = ramTier,
            recommendedContextTokens = contextTokens,
            recommendedThreads = threads
        )
    }

    private class DefaultMetricsProvider(private val appContext: Context) : DeviceMetricsProvider {
        override fun read(): RawDeviceMetrics {
            val am = appContext.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager
            val memInfo = ActivityManager.MemoryInfo()
            am?.getMemoryInfo(memInfo)
            val totalMb = (memInfo.totalMem / (1024L * 1024L)).coerceAtLeast(0L)
            val availMb = (memInfo.availMem / (1024L * 1024L)).coerceAtLeast(0L)
            val dir: File = appContext.filesDir
            if (!dir.exists()) dir.mkdirs()
            val freeBytes = runCatching { StatFs(dir.absolutePath).availableBytes }.getOrDefault(0L)
            val abis = (Build.SUPPORTED_ABIS ?: emptyArray()).toList()
            val cores = Runtime.getRuntime().availableProcessors().coerceAtLeast(1)
            return RawDeviceMetrics(
                totalRamMb = totalMb,
                availableRamMb = availMb,
                freeStorageBytes = freeBytes,
                cpuCores = cores,
                supportedAbis = abis,
                sdkInt = Build.VERSION.SDK_INT
            )
        }
    }
}
