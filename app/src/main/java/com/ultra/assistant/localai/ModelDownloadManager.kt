package com.ultra.assistant.localai

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withContext
import okhttp3.Call
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.FileOutputStream
import java.security.MessageDigest
import java.util.concurrent.TimeUnit

enum class DownloadStatus {
    IDLE,
    DOWNLOADING,
    VERIFYING,
    COMPLETED,
    FAILED,
    CANCELLED
}

data class ModelDownloadState(
    val modelId: String = "",
    val status: DownloadStatus = DownloadStatus.IDLE,
    val bytesDownloaded: Long = 0L,
    val totalBytes: Long = 0L,
    val progress: Float = 0f,
    val message: String = ""
)

class ModelDownloadManager(
    private val modelManager: LocalModelManager,
    private val capabilityDetector: DeviceCapabilityDetector,
    private val httpClient: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(20, TimeUnit.SECONDS)
        .readTimeout(60, TimeUnit.SECONDS)
        .followRedirects(true)
        .build()
) {
    private val _downloadState = MutableStateFlow(ModelDownloadState())
    val downloadState: StateFlow<ModelDownloadState> = _downloadState.asStateFlow()

    @Volatile
    private var activeCall: Call? = null

    fun cancelDownload() {
        activeCall?.cancel()
        val current = _downloadState.value
        if (current.status == DownloadStatus.DOWNLOADING || current.status == DownloadStatus.VERIFYING) {
            _downloadState.value = current.copy(
                status = DownloadStatus.CANCELLED,
                message = "Download cancelled"
            )
        }
    }

    suspend fun downloadModel(
        modelId: String,
        expectedSha256Override: String? = null
    ): Result<InstalledLocalModel> = withContext(Dispatchers.IO) {
        val spec = LocalModelCatalog.findById(modelId)
            ?: return@withContext Result.failure(IllegalArgumentException("Unknown local model '$modelId'"))
        val capabilities = capabilityDetector.detect()
        if (!capabilities.hasSufficientStorageFor(spec.expectedSizeBytes)) {
            val needMb = (spec.expectedSizeBytes * 1.25 / (1024.0 * 1024.0)).toLong()
            val freeMb = capabilities.freeStorageBytes / (1024L * 1024L)
            val errMsg = "Insufficient storage: need ~${needMb} MB free, only ${freeMb} MB available."
            _downloadState.value = ModelDownloadState(
                modelId = spec.id,
                status = DownloadStatus.FAILED,
                message = errMsg
            )
            return@withContext Result.failure(IllegalStateException(errMsg))
        }

        val partFile = modelManager.partialFileFor(spec)
        val targetFile = modelManager.modelFileFor(spec)
        if (partFile.exists()) partFile.delete()

        _downloadState.value = ModelDownloadState(
            modelId = spec.id,
            status = DownloadStatus.DOWNLOADING,
            bytesDownloaded = 0L,
            totalBytes = spec.expectedSizeBytes,
            progress = 0f,
            message = "Downloading ${spec.displayName}..."
        )

        val request = Request.Builder()
            .url(spec.downloadUrl)
            .header("User-Agent", "ULTRA-AI-Android/3.2")
            .get()
            .build()
        val call = httpClient.newCall(request)
        activeCall = call

        try {
            call.execute().use { response ->
                if (!response.isSuccessful) {
                    val msg = "Model download failed (HTTP ${response.code})"
                    _downloadState.value = ModelDownloadState(spec.id, DownloadStatus.FAILED, message = msg)
                    return@withContext Result.failure(IllegalStateException(msg))
                }
                val body = response.body ?: run {
                    val msg = "Model server returned empty body"
                    _downloadState.value = ModelDownloadState(spec.id, DownloadStatus.FAILED, message = msg)
                    return@withContext Result.failure(IllegalStateException(msg))
                }
                val totalBytes = body.contentLength().takeIf { it > 0L } ?: spec.expectedSizeBytes
                val digest = MessageDigest.getInstance("SHA-256")
                var downloaded = 0L
                val buffer = ByteArray(64 * 1024)
                var lastEmitMs = 0L

                body.byteStream().use { input ->
                    FileOutputStream(partFile).use { output ->
                        while (true) {
                            if (!isActive || call.isCanceled()) {
                                throw CancellationException("Model download cancelled")
                            }
                            val read = input.read(buffer)
                            if (read == -1) break
                            output.write(buffer, 0, read)
                            digest.update(buffer, 0, read)
                            downloaded += read

                            val now = System.currentTimeMillis()
                            if (now - lastEmitMs >= 150L) {
                                lastEmitMs = now
                                val pct = if (totalBytes > 0L) (downloaded.toFloat() / totalBytes.toFloat()).coerceIn(0f, 1f) else 0f
                                _downloadState.value = ModelDownloadState(
                                    modelId = spec.id,
                                    status = DownloadStatus.DOWNLOADING,
                                    bytesDownloaded = downloaded,
                                    totalBytes = totalBytes,
                                    progress = pct,
                                    message = "Downloading ${spec.displayName} (${(pct * 100).toInt()}%)"
                                )
                            }
                        }
                        output.fd.sync()
                    }
                }

                _downloadState.value = ModelDownloadState(
                    modelId = spec.id,
                    status = DownloadStatus.VERIFYING,
                    bytesDownloaded = downloaded,
                    totalBytes = totalBytes,
                    progress = 1f,
                    message = "Verifying GGUF SHA-256 integrity..."
                )

                val expectedHash = expectedSha256Override?.takeIf { it.isNotBlank() } ?: spec.sha256
                val actualHash = digest.digest().joinToString("") { "%02x".format(it) }
                if (!actualHash.equals(expectedHash, ignoreCase = true)) {
                    partFile.delete()
                    val msg = "Downloaded file checksum mismatch (${actualHash.take(12)}). Corrupted file deleted."
                    _downloadState.value = ModelDownloadState(spec.id, DownloadStatus.FAILED, message = msg)
                    return@withContext Result.failure(IllegalStateException(msg))
                }
                if (!modelManager.hasValidGgufMagicHeader(partFile)) {
                    partFile.delete()
                    val msg = "Downloaded file does not have a valid GGUF header. Deleted."
                    _downloadState.value = ModelDownloadState(spec.id, DownloadStatus.FAILED, message = msg)
                    return@withContext Result.failure(IllegalStateException(msg))
                }

                if (targetFile.exists()) targetFile.delete()
                if (!partFile.renameTo(targetFile)) {
                    partFile.copyTo(targetFile, overwrite = true)
                    partFile.delete()
                }
                modelManager.refreshInstalledModels()
                val installed = InstalledLocalModel(
                    spec = spec,
                    file = targetFile,
                    sizeBytes = targetFile.length(),
                    verifiedSha256 = true
                )
                _downloadState.value = ModelDownloadState(
                    modelId = spec.id,
                    status = DownloadStatus.COMPLETED,
                    bytesDownloaded = installed.sizeBytes,
                    totalBytes = installed.sizeBytes,
                    progress = 1f,
                    message = "${spec.displayName} verified and ready."
                )
                Result.success(installed)
            }
        } catch (ce: CancellationException) {
            partFile.delete()
            _downloadState.value = ModelDownloadState(spec.id, DownloadStatus.CANCELLED, message = "Download cancelled")
            throw ce
        } catch (t: Throwable) {
            partFile.delete()
            val msg = t.message ?: "Model download failed"
            _downloadState.value = ModelDownloadState(spec.id, DownloadStatus.FAILED, message = msg)
            Result.failure(t)
        } finally {
            activeCall = null
        }
    }

    fun resetForTests() {
        cancelDownload()
        _downloadState.value = ModelDownloadState()
    }
}
