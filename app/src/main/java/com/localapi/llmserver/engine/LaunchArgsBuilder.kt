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

object CustomArgsParser {
    data class ParseResult(
        val acceptedArgs: List<String>,
        val strippedProtectedFlags: List<String>
    )

    private val protectedValueFlags = setOf(
        "--host", "--port", "--port-file", "--api-key", "--api-key-file",
        "-m", "--model", "--ui-dir", "--data-dir", "--models-dir", "--parent-pid"
    )

    private val protectedBooleanFlags = setOf(
        "-h", "--help", "--version", "--no-api-key", "--no-auth", "--open"
    )

    fun tokenize(raw: String): List<String> {
        val tokens = mutableListOf<String>()
        val current = StringBuilder()
        var inSingle = false
        var inDouble = false
        var escaping = false
        var hasToken = false

        for (ch in raw) {
            when {
                escaping -> {
                    current.append(ch)
                    escaping = false
                    hasToken = true
                }
                ch == '\\' && !inSingle -> {
                    escaping = true
                    hasToken = true
                }
                ch == '\'' && !inDouble -> {
                    inSingle = !inSingle
                    hasToken = true
                }
                ch == '"' && !inSingle -> {
                    inDouble = !inDouble
                    hasToken = true
                }
                ch.isWhitespace() && !inSingle && !inDouble -> {
                    if (hasToken) {
                        tokens += current.toString()
                        current.setLength(0)
                        hasToken = false
                    }
                }
                else -> {
                    current.append(ch)
                    hasToken = true
                }
            }
        }
        if (escaping) {
            throw IllegalArgumentException("Trailing backslash in custom arguments")
        }
        if (inSingle || inDouble) {
            throw IllegalArgumentException("Unclosed quote in custom arguments")
        }
        if (hasToken) {
            tokens += current.toString()
        }
        return tokens
    }

    fun parseAndSanitize(raw: String): ParseResult {
        if (raw.isBlank()) return ParseResult(emptyList(), emptyList())
        val rawTokens = tokenize(raw)
        val accepted = mutableListOf<String>()
        val stripped = mutableListOf<String>()

        var i = 0
        while (i < rawTokens.size) {
            val token = rawTokens[i]
            val flagName = token.substringBefore('=')
            val hasInlineEquals = token.contains('=')

            when {
                flagName in protectedBooleanFlags -> {
                    stripped += flagName
                    i++
                }
                flagName in protectedValueFlags -> {
                    stripped += flagName
                    i += if (hasInlineEquals || i + 1 >= rawTokens.size) 1 else 2
                }
                else -> {
                    accepted += token
                    i++
                }
            }
        }
        return ParseResult(accepted, stripped)
    }
}

object LaunchArgsBuilder {
    data class BuildResult(
        val args: List<String>,
        val effectiveKvCacheType: KvCacheType,
        val warnings: List<String>
    )

    fun build(config: ServerLaunchConfig): BuildResult {
        require(config.modelPath.isNotBlank()) { "Model path must not be blank" }
        require(config.port in 1024..65535) { "Port must be between 1024 and 65535" }
        require(config.apiKey.trim().length >= 8) { "API key is required (at least 8 characters)" }
        require(config.apiKeyFilePath.isNotBlank()) { "API key file path must not be blank" }
        require(config.contextSize >= 256) { "Context size must be >= 256" }
        require(config.threads in 1..64) { "Threads must be between 1 and 64" }

        val warnings = mutableListOf<String>()
        val customParsed = CustomArgsParser.parseAndSanitize(config.customArgsRaw)
        if (customParsed.strippedProtectedFlags.isNotEmpty()) {
            warnings += "Ignored protected flag(s): ${customParsed.strippedProtectedFlags.joinToString(", ")}"
        }

        val effectiveDeviceForHtpCheck = when (config.engine) {
            EngineKind.LLAMA_CPP -> config.selectedDevice
            EngineKind.BMOE -> config.bmoePrefillDevice
        }

        // Hexagon HTP DSP backends fail or corrupt quantized V Q4_0 KV buffers; clamp safely to Q8_0.
        var effectiveKv = config.kvCacheType
        if (effectiveDeviceForHtpCheck.startsWith("HTP", ignoreCase = true) && effectiveKv == KvCacheType.Q4_0) {
            effectiveKv = KvCacheType.Q8_0
            warnings += "Hexagon NPU does not safely support Q4_0 KV cache; clamped to Q8_0."
        }

        val args = when (config.engine) {
            EngineKind.LLAMA_CPP -> buildLlamaArgs(config, effectiveKv, customParsed.acceptedArgs)
            EngineKind.BMOE -> buildBmoeArgs(config, effectiveKv, customParsed.acceptedArgs)
        }
        return BuildResult(args, effectiveKv, warnings)
    }

    private fun buildLlamaArgs(
        config: ServerLaunchConfig,
        effectiveKv: KvCacheType,
        customArgs: List<String>
    ): List<String> {
        val args = mutableListOf(
            "-m", config.modelPath,
            "--host", "127.0.0.1",
            "--port", config.port.toString(),
            "--api-key-file", config.apiKeyFilePath,
            "--no-webui",
            "-c", config.contextSize.toString(),
            "-t", config.threads.toString(),
            "-fa", config.flashAttn.cliValue,
            "-ctk", effectiveKv.cliValue,
            "-ctv", effectiveKv.cliValue
        )

        if (config.modelAlias.isNotBlank()) {
            args += listOf("--alias", config.modelAlias.trim())
        }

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

        args += customArgs
        return args
    }

    private fun buildBmoeArgs(
        config: ServerLaunchConfig,
        effectiveKv: KvCacheType,
        customArgs: List<String>
    ): List<String> {
        require(config.portFilePath.isNotBlank()) { "Port file path is required for bmoe-server" }
        require(config.bmoeDataDir.isNotBlank()) { "bmoe data directory is required" }
        require(config.bmoeModelsDir.isNotBlank()) { "bmoe models directory is required" }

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
            "--moe-stream",
            "-c", config.contextSize.toString(),
            "-t", config.threads.toString(),
            "-ctk", effectiveKv.cliValue,
            "-ctv", effectiveKv.cliValue
        )

        if (config.bmoeDenseMode != BmoeDenseMode.AUTO) {
            args += listOf("--dense-weights", config.bmoeDenseMode.cliValue)
        }
        if (config.bmoeCacheMb > 0) {
            args += listOf("--cache-mb", config.bmoeCacheMb.toString())
        }
        val prefill = config.bmoePrefillDevice.trim()
        if (prefill.isNotEmpty() && !prefill.equals("auto", ignoreCase = true)) {
            args += listOf("--prefill-device", prefill)
        }

        args += customArgs
        return args
    }
}
