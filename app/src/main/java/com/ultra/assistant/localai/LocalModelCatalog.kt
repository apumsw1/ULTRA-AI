package com.ultra.assistant.localai

data class LocalModelSpec(
    val id: String,
    val displayName: String,
    val family: String,
    val quantization: String,
    val fileName: String,
    val downloadUrl: String,
    val sha256: String,
    val expectedSizeBytes: Long,
    val minRamMb: Long,
    val tier: DeviceRamTier,
    val summary: String
) {
    val approximateSizeLabel: String
        get() {
            val gb = expectedSizeBytes.toDouble() / (1024.0 * 1024.0 * 1024.0)
            return if (gb >= 1.0) String.format(java.util.Locale.US, "%.2f GB", gb)
            else String.format(java.util.Locale.US, "%.0f MB", expectedSizeBytes.toDouble() / (1024.0 * 1024.0))
        }
}

object LocalModelCatalog {
    val models: List<LocalModelSpec> = listOf(
        LocalModelSpec(
            id = "llama-3.2-1b-q4km",
            displayName = "Llama 3.2 1B Instruct",
            family = "Llama-3.2",
            quantization = "Q4_K_M",
            fileName = "Llama-3.2-1B-Instruct-Q4_K_M.gguf",
            downloadUrl = "https://huggingface.co/bartowski/Llama-3.2-1B-Instruct-GGUF/resolve/main/Llama-3.2-1B-Instruct-Q4_K_M.gguf",
            sha256 = "6f85a640a97cf2bf5b8e764087b1e83da0fdb51d7c9fab7d0fece9385611df83",
            expectedSizeBytes = 807_694_464L,
            minRamMb = 2500L,
            tier = DeviceRamTier.LOW_1B,
            summary = "Fastest compact assistant model for 3–4 GB RAM phones."
        ),
        LocalModelSpec(
            id = "qwen-2.5-1.5b-q4km",
            displayName = "Qwen 2.5 1.5B Instruct",
            family = "Qwen-2.5",
            quantization = "Q4_K_M",
            fileName = "qwen2.5-1.5b-instruct-q4_k_m.gguf",
            downloadUrl = "https://huggingface.co/Qwen/Qwen2.5-1.5B-Instruct-GGUF/resolve/main/qwen2.5-1.5b-instruct-q4_k_m.gguf",
            sha256 = "6a1a2eb6d15622bf3c96857206351ba97e1af16c30d7a74ee38970e434e9407e",
            expectedSizeBytes = 1_117_320_736L,
            minRamMb = 3000L,
            tier = DeviceRamTier.LOW_1B,
            summary = "Strong multilingual & coding quality for <= 4 GB RAM."
        ),
        LocalModelSpec(
            id = "qwen-2.5-3b-q4km",
            displayName = "Qwen 2.5 3B Instruct",
            family = "Qwen-2.5",
            quantization = "Q4_K_M",
            fileName = "Qwen2.5-3B-Instruct-Q4_K_M.gguf",
            downloadUrl = "https://huggingface.co/bartowski/Qwen2.5-3B-Instruct-GGUF/resolve/main/Qwen2.5-3B-Instruct-Q4_K_M.gguf",
            sha256 = "9c9f56a391a3abbd5b89d0245bf6106081bcc3173119d4229235dd9d23253f94",
            expectedSizeBytes = 1_929_912_448L,
            minRamMb = 4500L,
            tier = DeviceRamTier.MEDIUM_3B,
            summary = "Balanced reasoning & multilingual fluency for 6 GB RAM phones."
        ),
        LocalModelSpec(
            id = "llama-3.2-3b-q4km",
            displayName = "Llama 3.2 3B Instruct",
            family = "Llama-3.2",
            quantization = "Q4_K_M",
            fileName = "llama-3.2-3b-instruct-q4_k_m.gguf",
            downloadUrl = "https://huggingface.co/hugging-quants/Llama-3.2-3B-Instruct-Q4_K_M-GGUF/resolve/main/llama-3.2-3b-instruct-q4_k_m.gguf",
            sha256 = "c55a83bfb6396799337853ca69918a0b9bbb2917621078c34570bc17d20fd7a1",
            expectedSizeBytes = 2_019_377_696L,
            minRamMb = 4500L,
            tier = DeviceRamTier.MEDIUM_3B,
            summary = "Strong tool planning & English conversation for 4–8 GB RAM."
        ),
        LocalModelSpec(
            id = "llama-3.1-8b-q4km",
            displayName = "Meta Llama 3.1 8B Instruct",
            family = "Llama-3.1",
            quantization = "Q4_K_M",
            fileName = "Meta-Llama-3.1-8B-Instruct-Q4_K_M.gguf",
            downloadUrl = "https://huggingface.co/bartowski/Meta-Llama-3.1-8B-Instruct-GGUF/resolve/main/Meta-Llama-3.1-8B-Instruct-Q4_K_M.gguf",
            sha256 = "7b064f5842bf9532c91456deda288a1b672397a54fa729aa665952863033557c",
            expectedSizeBytes = 4_920_739_232L,
            minRamMb = 7600L,
            tier = DeviceRamTier.HIGH_8B,
            summary = "High-capability local intelligence for flagship >= 8 GB RAM devices."
        )
    )

    fun findById(id: String?): LocalModelSpec? =
        models.firstOrNull { it.id.equals(id?.trim(), ignoreCase = true) }

    fun recommendFor(capabilities: DeviceCapabilities): LocalModelSpec {
        return when (capabilities.ramTier) {
            DeviceRamTier.UNSUPPORTED_LOW_RAM -> models.first()
            DeviceRamTier.LOW_1B -> models.first { it.id == "llama-3.2-1b-q4km" }
            DeviceRamTier.MEDIUM_3B -> models.first { it.id == "qwen-2.5-3b-q4km" }
            DeviceRamTier.HIGH_8B -> models.first { it.id == "llama-3.1-8b-q4km" }
        }
    }
}
