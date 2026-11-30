package com.localapi.llmserver.engine

enum class EngineKind(val id: String, val displayName: String, val shortLabel: String) {
    LLAMA_CPP("llama_cpp", "llama-server (NPU / GPU / CPU)", "llama-server"),
    BMOE("bmoe", "bmoe-server (MoE Streaming >16GB)", "bmoe-server");

    companion object {
        fun fromId(id: String?): EngineKind = entries.firstOrNull { it.id == id } ?: LLAMA_CPP
    }
}

enum class KvCacheType(val cliValue: String, val label: String, val bytesPerElement: Double) {
    F16("f16", "F16 (Max Quality)", 2.0),
    Q8_0("q8_0", "Q8_0 (NPU Safe)", 1.0625),
    Q4_0("q4_0", "Q4_0 (Low RAM, CPU/GPU)", 0.5625);

    companion object {
        fun fromCli(value: String?): KvCacheType = entries.firstOrNull { it.cliValue == value } ?: Q8_0
    }
}

enum class FlashAttnMode(val cliValue: String, val label: String) {
    AUTO("auto", "Auto"),
    ON("on", "On"),
    OFF("off", "Off");

    companion object {
        fun fromCli(value: String?): FlashAttnMode = entries.firstOrNull { it.cliValue == value } ?: AUTO
    }
}

enum class BmoeDenseMode(val cliValue: String, val label: String) {
    AUTO("auto", "Auto Planner"),
    PINNED("pinned", "Pinned (O_DIRECT / AHB)"),
    ODIRECT("odirect", "O_DIRECT"),
    MMAP("mmap", "mmap");

    companion object {
        fun fromCli(value: String?): BmoeDenseMode = entries.firstOrNull { it.cliValue == value } ?: AUTO
    }
}

data class HardwareDeviceInfo(
    val name: String,
    val description: String,
    val backend: String,
    val type: String,
    val freeBytes: Long,
    val totalBytes: Long
) {
    val isHexagon: Boolean
        get() = name.startsWith("HTP", ignoreCase = true) || backend.contains("hexagon", ignoreCase = true)

    val isOpenCl: Boolean
        get() = name.contains("OpenCL", ignoreCase = true) || backend.contains("opencl", ignoreCase = true)

    val isVulkan: Boolean
        get() = name.contains("Vulkan", ignoreCase = true) || backend.contains("vulkan", ignoreCase = true)
}

data class ProbeResult(
    val registries: List<String>,
    val devices: List<HardwareDeviceInfo>,
    val rawError: String? = null
)

data class ServerLaunchConfig(
    val engine: EngineKind,
    val modelPath: String,
    val port: Int,
    val apiKey: String,
    val apiKeyFilePath: String,
    val portFilePath: String,
    val bmoeDataDir: String,
    val bmoeModelsDir: String,
    val modelAlias: String = "",
    val selectedDevice: String = "auto",
    val nGpuLayers: Int = 99,
    val contextSize: Int = 8192,
    val threads: Int = 6,
    val kvCacheType: KvCacheType = KvCacheType.Q8_0,
    val flashAttn: FlashAttnMode = FlashAttnMode.AUTO,
    val bmoeAutoPlan: Boolean = true,
    val bmoeDenseMode: BmoeDenseMode = BmoeDenseMode.AUTO,
    val bmoeCacheMb: Int = 0,
    val bmoePrefillDevice: String = "auto",
    val customArgsRaw: String = ""
)

enum class ServerState {
    STOPPED,
    STARTING,
    RUNNING,
    STOPPING,
    ERROR
}
