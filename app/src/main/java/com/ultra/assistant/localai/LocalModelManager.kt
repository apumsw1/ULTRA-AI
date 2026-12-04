package com.ultra.assistant.localai

import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileInputStream
import java.security.MessageDigest

data class InstalledLocalModel(
    val spec: LocalModelSpec,
    val file: File,
    val sizeBytes: Long,
    val verifiedSha256: Boolean
)

data class ModelIntegrityResult(
    val modelId: String,
    val valid: Boolean,
    val computedSha256: String = "",
    val reason: String = ""
)

class LocalModelManager(
    context: Context,
    private val modelsDir: File = File(context.applicationContext.filesDir, "local_models")
) {
    private val _installedModels = MutableStateFlow<Map<String, InstalledLocalModel>>(emptyMap())
    val installedModels: StateFlow<Map<String, InstalledLocalModel>> = _installedModels.asStateFlow()

    init {
        if (!modelsDir.exists()) {
            modelsDir.mkdirs()
        }
        refreshInstalledModels()
    }

    fun getModelsDirectory(): File {
        if (!modelsDir.exists()) modelsDir.mkdirs()
        return modelsDir
    }

    fun modelFileFor(spec: LocalModelSpec): File = File(getModelsDirectory(), spec.fileName)

    fun partialFileFor(spec: LocalModelSpec): File = File(getModelsDirectory(), "${spec.fileName}.part")

    private fun markerFileFor(spec: LocalModelSpec): File = File(getModelsDirectory(), "${spec.fileName}.sha256.verified")

    fun markSha256Verified(spec: LocalModelSpec, file: File, sha256: String) {
        if (!file.exists() || sha256.isBlank()) return
        runCatching {
            markerFileFor(spec).writeText("${sha256.lowercase()}|${file.length()}|${file.lastModified()}")
        }
        refreshInstalledModels()
    }

    private fun hasVerifiedMarker(spec: LocalModelSpec, file: File): Boolean {
        val marker = markerFileFor(spec)
        if (!marker.exists() || !marker.isFile) return false
        return runCatching {
            val parts = marker.readText().trim().split("|")
            if (parts.size < 3) return false
            val recordedSha = parts[0]
            val recordedLen = parts[1].toLongOrNull() ?: return false
            val recordedMtime = parts[2].toLongOrNull() ?: return false
            recordedSha.equals(spec.sha256, ignoreCase = true) &&
                recordedLen == file.length() &&
                recordedMtime == file.lastModified()
        }.getOrDefault(false)
    }

    fun refreshInstalledModels() {
        val current = linkedMapOf<String, InstalledLocalModel>()
        for (spec in LocalModelCatalog.models) {
            val file = modelFileFor(spec)
            if (file.exists() && file.isFile && file.length() > 0L) {
                current[spec.id] = InstalledLocalModel(
                    spec = spec,
                    file = file,
                    sizeBytes = file.length(),
                    verifiedSha256 = hasValidGgufMagicHeader(file) && hasVerifiedMarker(spec, file)
                )
            }
        }
        _installedModels.value = current
    }

    fun resolveReadyModel(selectedModelId: String?): InstalledLocalModel? {
        refreshInstalledModels()
        val map = _installedModels.value
        val preferred = selectedModelId?.let { map[it] }
        if (preferred != null && preferred.verifiedSha256) return preferred
        return map.values.firstOrNull { it.verifiedSha256 }
    }

    suspend fun verifyModelIntegrity(
        modelId: String,
        deleteIfCorrupted: Boolean = true,
        requireGgufHeader: Boolean = true
    ): ModelIntegrityResult = withContext(Dispatchers.IO) {
        val spec = LocalModelCatalog.findById(modelId)
            ?: return@withContext ModelIntegrityResult(modelId, false, reason = "Unknown model ID: $modelId")
        val file = modelFileFor(spec)
        if (!file.exists() || !file.isFile || file.length() == 0L) {
            markerFileFor(spec).delete()
            refreshInstalledModels()
            return@withContext ModelIntegrityResult(modelId, false, reason = "Model file missing or empty")
        }
        if (requireGgufHeader && !hasValidGgufMagicHeader(file)) {
            markerFileFor(spec).delete()
            if (deleteIfCorrupted) file.delete()
            refreshInstalledModels()
            return@withContext ModelIntegrityResult(modelId, false, reason = "Invalid GGUF header signature")
        }
        val sha = computeSha256(file)
        if (!sha.equals(spec.sha256, ignoreCase = true)) {
            markerFileFor(spec).delete()
            if (deleteIfCorrupted) file.delete()
            refreshInstalledModels()
            return@withContext ModelIntegrityResult(
                modelId = modelId,
                valid = false,
                computedSha256 = sha,
                reason = "SHA-256 mismatch (expected ${spec.sha256.take(12)}, got ${sha.take(12)})"
            )
        }
        markSha256Verified(spec, file, sha)
        ModelIntegrityResult(modelId, true, computedSha256 = sha, reason = "Verified")
    }

    fun deleteModel(modelId: String): Boolean {
        val spec = LocalModelCatalog.findById(modelId) ?: return false
        val mainDeleted = modelFileFor(spec).let { !it.exists() || it.delete() }
        partialFileFor(spec).delete()
        markerFileFor(spec).delete()
        refreshInstalledModels()
        return mainDeleted
    }

    fun hasValidGgufMagicHeader(file: File): Boolean {
        if (!file.exists() || file.length() < 4L) return false
        return runCatching {
            FileInputStream(file).use { fis ->
                val header = ByteArray(4)
                val read = fis.read(header)
                read == 4 &&
                    header[0] == 'G'.code.toByte() &&
                    header[1] == 'G'.code.toByte() &&
                    header[2] == 'U'.code.toByte() &&
                    header[3] == 'F'.code.toByte()
            }
        }.getOrDefault(false)
    }

    fun computeSha256(file: File): String {
        val digest = MessageDigest.getInstance("SHA-256")
        val buffer = ByteArray(64 * 1024)
        FileInputStream(file).use { input ->
            while (true) {
                val read = input.read(buffer)
                if (read <= 0) break
                digest.update(buffer, 0, read)
            }
        }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }
}
