package com.localapi.llmserver.engine

enum class EngineKind(
    val id: String,
    val displayName: String,
    val shortLabel: String,
    val description: String
) {
    LLAMA_CPP(
        id = "llama_cpp",
        displayName = "llama-server（手机常规/轻量模型）",
        shortLabel = "llama-server",
        description = "全量常驻内存，自动协同 Hexagon NPU / Adreno GPU / CPU"
    ),
    BMOE(
        id = "bmoe",
        displayName = "bmoe-server（电脑端 MoE 大模型）",
        shortLabel = "bmoe-server",
        description = "面向多文件超内存 MoE 模型：自动规划缓存 + NPU 预填充 / CPU 流式解码"
    );

    companion object {
        fun fromId(id: String?): EngineKind = entries.firstOrNull { it.id == id } ?: LLAMA_CPP
    }
}

enum class KvCacheType(val cliValue: String, val label: String, val bytesPerElement: Double) {
    F16("f16", "F16", 2.0),
    Q8_0("q8_0", "Q8_0", 1.0625),
    Q4_0("q4_0", "Q4_0", 0.5625);

    companion object {
        fun fromCli(value: String?): KvCacheType = entries.firstOrNull { it.cliValue == value } ?: Q8_0
    }
}

enum class FlashAttnMode(val cliValue: String) {
    AUTO("auto"),
    ON("on"),
    OFF("off")
}

enum class BmoeDenseMode(val cliValue: String) {
    AUTO("auto"),
    PINNED("pinned"),
    ODIRECT("odirect"),
    MMAP("mmap")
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
    val bmoeScanDir: String = "",
    val isMoeModel: Boolean = true,
    val selectedDevice: String = "auto",
    val nGpuLayers: Int = 99,
    val contextSize: Int = 8192,
    val threads: Int = 6,
    val kvCacheType: KvCacheType = KvCacheType.Q8_0,
    val flashAttn: FlashAttnMode = FlashAttnMode.AUTO,
    val bmoeAutoPlan: Boolean = true
)

enum class ServerState(val labelZh: String) {
    STOPPED("已停止"),
    STARTING("正在加载模型"),
    RUNNING("运行中"),
    STOPPING("正在释放内存"),
    ERROR("启动异常")
}
