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
        val existingOffset = if (partFile.exists() && partFile.isFile) partFile.length() else 0L

        _downloadState.value = ModelDownloadState(
            modelId = spec.id,
            status = DownloadStatus.DOWNLOADING,
            bytesDownloaded = existingOffset,
            totalBytes = spec.expectedSizeBytes,
            progress = if (spec.expectedSizeBytes > 0L) (existingOffset.toFloat() / spec.expectedSizeBytes.toFloat()).coerceIn(0f, 1f) else 0f,
            message = if (existingOffset > 0L) "Resuming ${spec.displayName}..." else "Downloading ${spec.displayName}..."
        )

        val requestBuilder = Request.Builder()
            .url(spec.downloadUrl)
            .header("User-Agent", "ULTRA-AI-Android/3.2")
            .get()
        if (existingOffset > 0L) {
            requestBuilder.header("Range", "bytes=$existingOffset-")
        }
        val call = httpClient.newCall(requestBuilder.build())
        activeCall = call

        try {
            call.execute().use { response ->
                if (!response.isSuccessful && response.code != 416) {
                    val msg = "Model download failed (HTTP ${response.code})"
                    _downloadState.value = ModelDownloadState(spec.id, DownloadStatus.FAILED, message = msg)
                    return@withContext Result.failure(IllegalStateException(msg))
                }

                if (response.code != 416) {
                    val body = response.body ?: run {
                        val msg = "Model server returned empty body"
                        _downloadState.value = ModelDownloadState(spec.id, DownloadStatus.FAILED, message = msg)
                        return@withContext Result.failure(IllegalStateException(msg))
                    }
                    val appendMode = existingOffset > 0L && response.code == 206
                    if (!appendMode && existingOffset > 0L) {
                        partFile.delete()
                    }
                    val startingBytes = if (appendMode) existingOffset else 0L
                    val remainingLen = body.contentLength().takeIf { it > 0L } ?: (spec.expectedSizeBytes - startingBytes).coerceAtLeast(1L)
                    val totalBytes = if (appendMode) startingBytes + remainingLen else (body.contentLength().takeIf { it > 0L } ?: spec.expectedSizeBytes)
                    var downloaded = startingBytes
                    val buffer = ByteArray(64 * 1024)
                    var lastEmitMs = 0L

                    body.byteStream().use { input ->
                        FileOutputStream(partFile, appendMode).use { output ->
                            while (true) {
                                if (!isActive || call.isCanceled()) {
                                    throw CancellationException("Model download cancelled")
                                }
                                val read = input.read(buffer)
                                if (read == -1) break
                                output.write(buffer, 0, read)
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
                }

                val finalSize = partFile.length()
                _downloadState.value = ModelDownloadState(
                    modelId = spec.id,
                    status = DownloadStatus.VERIFYING,
                    bytesDownloaded = finalSize,
                    totalBytes = finalSize,
                    progress = 1f,
                    message = "Verifying GGUF SHA-256 integrity..."
                )

                val expectedHash = expectedSha256Override?.takeIf { it.isNotBlank() } ?: spec.sha256
                val actualHash = modelManager.computeSha256(partFile)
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
                modelManager.markSha256Verified(spec, targetFile, actualHash)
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
            val msg = t.message ?: "Model download failed"
            _downloadState.value = ModelDownloadState(spec.id, DownloadStatus.FAILED, bytesDownloaded = partFile.length(), totalBytes = spec.expectedSizeBytes, message = msg)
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
