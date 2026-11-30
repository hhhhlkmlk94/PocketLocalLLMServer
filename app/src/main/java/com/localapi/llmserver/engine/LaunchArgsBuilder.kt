package com.localapi.llmserver.engine

object LogRedactor {
    private val bearerRegex = Regex("(?i)(Bearer\\s+)([^\\s,;\"']+)")
    private val skTokenRegex = Regex("\\bsk-[A-Za-z0-9_-]{8,}\\b")
    private val apiKeyFlagRegex = Regex("(--api-key(?:=|[\\s]+))([^\\s\"']+)")

    fun redact(line: String, activeApiKey: String?): String {
        var result = line
        if (!activeApiKey.isNullOrBlank()) {
            result = result.replace(activeApiKey, "[REDACTED_KEY]")
        }
        result = bearerRegex.replace(result) { "${it.groupValues[1]}[REDACTED_KEY]" }
        result = skTokenRegex.replace(result, "[REDACTED_KEY]")
        result = apiKeyFlagRegex.replace(result) { "${it.groupValues[1]}[REDACTED_KEY]" }
        return result
    }
}

object AutoHardwareScheduler {
    /**
     * Resolves best llama-server offload device automatically from probed :engine devices.
     * Priority: Hexagon NPU (HTP*) -> Adreno OpenCL -> Vulkan -> CPU auto fallback.
     * Note: llama.cpp automatically falls back any unsupported ops to CPU for cooperative execution.
     */
    fun selectBestLlamaDevice(probeResult: ProbeResult?): String {
        val devs = probeResult?.devices.orEmpty()
        val hexagon = devs.firstOrNull { it.isHexagon }
        if (hexagon != null) return hexagon.name

        val openCl = devs.firstOrNull { it.isOpenCl }
        if (openCl != null) return openCl.name

        val vulkan = devs.firstOrNull { it.isVulkan }
        if (vulkan != null) return vulkan.name

        return "auto"
    }

    fun summarizeCapabilitiesZh(probeResult: ProbeResult?): String {
        if (probeResult == null) return "正在探测硬件加速能力…"
        if (!probeResult.rawError.isNullOrBlank()) return "硬件探测受限：${probeResult.rawError}"
        val parts = mutableListOf<String>()
        if (probeResult.devices.any { it.isHexagon }) parts += "Hexagon NPU"
        if (probeResult.devices.any { it.isOpenCl }) parts += "Adreno OpenCL GPU"
        if (probeResult.devices.any { it.isVulkan }) parts += "Vulkan GPU"
        if (probeResult.devices.any { it.type.equals("CPU", ignoreCase = true) }) parts += "Oryon CPU"
        return if (parts.isEmpty()) {
            "未识别到可用原生加速设备"
        } else {
            "已就绪（自动协同）：${parts.joinToString(" + ")}"
        }
    }
}

object LaunchArgsBuilder {
    data class BuildResult(
        val args: List<String>,
        val effectiveKvCacheType: KvCacheType,
        val warnings: List<String>
    )

    fun build(config: ServerLaunchConfig): BuildResult {
        require(config.modelPath.isNotBlank()) { "请先选择本地 GGUF 模型" }
        require(config.port in 1024..65535) { "端口范围必须在 1024 到 65535 之间" }
        require(config.apiKey.trim().length >= 8) { "必须设置至少 8 位的 API Key" }
        require(config.apiKeyFilePath.isNotBlank()) { "API Key 密钥文件路径不能为空" }
        require(config.contextSize >= 256) { "上下文长度必须不小于 256" }
        require(config.threads in 1..64) { "线程数必须在 1 到 64 之间" }

        val warnings = mutableListOf<String>()

        // Always keep KV cache HTP-safe (clamp Q4_0 -> Q8_0 when Hexagon HTP may run).
        var effectiveKv = config.kvCacheType
        val mayUseHexagon = config.engine == EngineKind.BMOE ||
            config.selectedDevice.startsWith("HTP", ignoreCase = true) ||
            config.selectedDevice.equals("auto", ignoreCase = true)
        if (mayUseHexagon && effectiveKv == KvCacheType.Q4_0) {
            effectiveKv = KvCacheType.Q8_0
            warnings += "已自动将 KV 缓存精度锁定为 Q8_0，确保 Hexagon NPU 稳定运行。"
        }

        val args = when (config.engine) {
            EngineKind.LLAMA_CPP -> buildLlamaArgs(config, effectiveKv)
            EngineKind.BMOE -> buildBmoeArgs(config, effectiveKv)
        }
        return BuildResult(args, effectiveKv, warnings)
    }

    private fun buildLlamaArgs(
        config: ServerLaunchConfig,
        effectiveKv: KvCacheType
    ): List<String> {
        val args = mutableListOf(
            "-m", config.modelPath,
            "--host", "127.0.0.1",
            "--port", config.port.toString(),
            "--api-key-file", config.apiKeyFilePath,
            "--no-webui",
            "--parallel", "1",
            "-lv", "4",
            "-c", config.contextSize.toString(),
            "-t", config.threads.toString(),
            "-fa", config.flashAttn.cliValue,
            "-ctk", effectiveKv.cliValue,
            "-ctv", effectiveKv.cliValue
        )

        val dev = config.selectedDevice.trim()
        when {
            dev.equals("none", ignoreCase = true) -> {
                args += listOf("--device", "none", "-ngl", "0")
            }
            dev.isNotEmpty() && !dev.equals("auto", ignoreCase = true) -> {
                args += listOf("--device", dev, "-ngl", config.nGpuLayers.coerceAtLeast(0).toString())
            }
            else -> {
                args += listOf("-ngl", config.nGpuLayers.coerceAtLeast(0).toString())
            }
        }
        return args
    }

    private fun buildBmoeArgs(
        config: ServerLaunchConfig,
        effectiveKv: KvCacheType
    ): List<String> {
        require(config.portFilePath.isNotBlank()) { "bmoe-server 缺少 port-file 路径" }
        require(config.bmoeDataDir.isNotBlank()) { "bmoe-server 缺少数据目录" }
        require(config.bmoeModelsDir.isNotBlank()) { "bmoe-server 缺少模型目录" }

        val args = mutableListOf(
            "-m", config.modelPath,
            "--host", "127.0.0.1",
            "--port", config.port.toString(),
            "--port-file", config.portFilePath,
            "--api-key-file", config.apiKeyFilePath,
            "--data-dir", config.bmoeDataDir,
            "--models-dir", config.bmoeModelsDir,
            "--chat-only",
            "--no-isolated-probes",
            "--autoload",
            if (config.bmoeAutoPlan) "--auto" else "--no-auto",
            "-c", config.contextSize.toString(),
            "-t", config.threads.toString(),
            "-ctk", effectiveKv.cliValue,
            "-ctv", effectiveKv.cliValue
        )
        if (config.bmoeScanDir.isNotBlank()) {
            args += listOf("--scan-dir", config.bmoeScanDir)
        }
        if (config.isMoeModel) {
            args += "--moe-stream"
        }
        return args
    }
}
