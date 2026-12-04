package com.ultra.assistant.localai

import android.os.Build
import com.llamatik.library.platform.LlamaBridge
import com.ultra.assistant.brain.BrainEngineException
import com.ultra.assistant.brain.BrainEngineId
import com.ultra.assistant.brain.BrainErrorType
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

interface LocalNativeRuntime {
    fun isSupportedOnDevice(): Boolean
    fun loadModel(modelPath: String, contextLength: Int, threads: Int): Boolean
    fun generate(systemPrompt: String, contextBlock: String, userPrompt: String): String
    fun cancel()
    fun unload()
}

class LlamatikNativeRuntime : LocalNativeRuntime {
    override fun isSupportedOnDevice(): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return false
        return runCatching {
            LlamaBridge.hashCode()
            true
        }.getOrDefault(false)
    }

    override fun loadModel(modelPath: String, contextLength: Int, threads: Int): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return false
        return try {
            LlamaBridge.updateGenerateParams(
                temperature = 0.45f,
                maxTokens = 512,
                topP = 0.9f,
                topK = 40,
                repeatPenalty = 1.1f,
                contextLength = contextLength,
                numThreads = threads,
                useMmap = true,
                flashAttention = false,
                batchSize = 256,
                gpuLayers = 0
            )
            LlamaBridge.initGenerateModel(modelPath)
        } catch (_: Throwable) {
            false
        }
    }

    override fun generate(systemPrompt: String, contextBlock: String, userPrompt: String): String {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) {
            throw IllegalStateException("Local GGUF inference requires Android 8.0+ (API 26).")
        }
        return LlamaBridge.generateWithContext(systemPrompt, contextBlock, userPrompt)
    }

    override fun cancel() {
        runCatching { LlamaBridge.nativeCancelGenerate() }
    }

    override fun unload() {
        runCatching { LlamaBridge.shutdown() }
    }
}

class LocalInferenceEngine(
    private val modelManager: LocalModelManager,
    private val capabilityDetector: DeviceCapabilityDetector,
    private val runtime: LocalNativeRuntime = LlamatikNativeRuntime()
) {
    private val mutex = Mutex()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var autoUnloadJob: Job? = null

    private val _loadedModelId = MutableStateFlow<String?>(null)
    val loadedModelId: StateFlow<String?> = _loadedModelId.asStateFlow()

    fun isRuntimeAvailable(): Boolean = runtime.isSupportedOnDevice()

    suspend fun generateReply(
        selectedModelId: String?,
        systemPrompt: String,
        historyContext: String,
        userPrompt: String,
        autoUnloadMinutes: Int = 5
    ): String = withContext(Dispatchers.IO) {
        val ready = modelManager.resolveReadyModel(selectedModelId)
            ?: throw BrainEngineException(
                BrainEngineId.LOCAL_AI,
                BrainErrorType.MODEL_UNAVAILABLE,
                message = "No downloaded GGUF local model is ready."
            )
        val capabilities = capabilityDetector.detect()
        if (!capabilities.nativeRuntimeApiSupported || !runtime.isSupportedOnDevice()) {
            throw BrainEngineException(
                BrainEngineId.LOCAL_AI,
                BrainErrorType.MODEL_UNAVAILABLE,
                message = "Local GGUF runtime unavailable on this device/environment; using fallback engine."
            )
        }
        if (!capabilities.canSafelyRun(ready.spec.minRamMb)) {
            throw BrainEngineException(
                BrainEngineId.LOCAL_AI,
                BrainErrorType.MODEL_UNAVAILABLE,
                message = "${ready.spec.displayName} requires ~${ready.spec.minRamMb} MB RAM (device has ${capabilities.totalRamMb} MB)."
            )
        }
        if (!ready.file.exists() || ready.file.length() <= 0L) {
            throw BrainEngineException(
                BrainEngineId.LOCAL_AI,
                BrainErrorType.MODEL_UNAVAILABLE,
                message = "Local model file missing."
            )
        }

        mutex.withLock {
            try {
                if (_loadedModelId.value != ready.spec.id) {
                    if (_loadedModelId.value != null) {
                        runtime.unload()
                        _loadedModelId.value = null
                    }
                    val loaded = runtime.loadModel(
                        modelPath = ready.file.absolutePath,
                        contextLength = capabilities.recommendedContextTokens,
                        threads = capabilities.recommendedThreads
                    )
                    if (!loaded) {
                        throw BrainEngineException(
                            BrainEngineId.LOCAL_AI,
                            BrainErrorType.MODEL_UNAVAILABLE,
                            message = "Failed to load ${ready.spec.displayName} into local runtime."
                        )
                    }
                    _loadedModelId.value = ready.spec.id
                }

                val output = runtime.generate(
                    systemPrompt = systemPrompt.take(2400),
                    contextBlock = historyContext.take(1600),
                    userPrompt = userPrompt.take(4000)
                ).trim()

                if (output.isBlank()) {
                    throw BrainEngineException(
                        BrainEngineId.LOCAL_AI,
                        BrainErrorType.INVALID_RESPONSE,
                        message = "Local model returned empty output."
                    )
                }
                scheduleAutoUnloadLocked(autoUnloadMinutes)
                output
            } catch (ce: CancellationException) {
                runtime.cancel()
                throw ce
            } catch (be: BrainEngineException) {
                throw be
            } catch (t: Throwable) {
                _loadedModelId.value = null
                runtime.unload()
                throw BrainEngineException(
                    BrainEngineId.LOCAL_AI,
                    BrainErrorType.MODEL_UNAVAILABLE,
                    message = "Local inference error: ${t.message ?: t::class.java.simpleName}",
                    cause = t
                )
            }
        }
    }

    suspend fun unloadModel() {
        mutex.withLock {
            autoUnloadJob?.cancel()
            autoUnloadJob = null
            if (_loadedModelId.value != null) {
                runtime.unload()
                _loadedModelId.value = null
            }
        }
    }

    private fun scheduleAutoUnloadLocked(autoUnloadMinutes: Int) {
        autoUnloadJob?.cancel()
        val delayMs = autoUnloadMinutes.coerceIn(1, 60) * 60_000L
        autoUnloadJob = scope.launch {
            delay(delayMs)
            unloadModel()
        }
    }
}
