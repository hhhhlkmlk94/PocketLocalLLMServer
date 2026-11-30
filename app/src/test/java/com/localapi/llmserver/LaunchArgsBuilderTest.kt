package com.localapi.llmserver

import com.localapi.llmserver.engine.AutoHardwareScheduler
import com.localapi.llmserver.engine.EngineKind
import com.localapi.llmserver.engine.HardwareDeviceInfo
import com.localapi.llmserver.engine.KvCacheType
import com.localapi.llmserver.engine.LaunchArgsBuilder
import com.localapi.llmserver.engine.ProbeResult
import com.localapi.llmserver.engine.ServerLaunchConfig
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LaunchArgsBuilderTest {

    private fun baseConfig(engine: EngineKind = EngineKind.LLAMA_CPP) = ServerLaunchConfig(
        engine = engine,
        modelPath = "/sdcard/Models/test.gguf",
        port = 8765,
        apiKey = "sk-local-1234567890",
        apiKeyFilePath = "/data/user/0/com.localapi.llmserver/files/engine/api_key.txt",
        portFilePath = "/data/user/0/com.localapi.llmserver/files/engine/bmoe.port",
        bmoeDataDir = "/data/user/0/com.localapi.llmserver/files/bmoe-data",
        bmoeModelsDir = "/data/user/0/com.localapi.llmserver/files/bmoe-data/models"
    )

    @Test
    fun autoSchedulerPrioritizesHexagonThenOpenClThenVulkan() {
        val allDevs = ProbeResult(
            registries = listOf("Hexagon", "OpenCL", "Vulkan", "CPU"),
            devices = listOf(
                HardwareDeviceInfo("CPU", "Oryon", "CPU", "CPU", 0, 0),
                HardwareDeviceInfo("Vulkan0", "Adreno 830", "Vulkan", "IGPU", 0, 0),
                HardwareDeviceInfo("GPUOpenCL", "Adreno 830", "OpenCL", "GPU", 0, 0),
                HardwareDeviceInfo("HTP0", "Hexagon", "Hexagon", "GPU", 0, 0)
            )
        )
        assertEquals("HTP0", AutoHardwareScheduler.selectBestLlamaDevice(allDevs))

        val gpuOnly = allDevs.copy(devices = allDevs.devices.filterNot { it.isHexagon })
        assertEquals("GPUOpenCL", AutoHardwareScheduler.selectBestLlamaDevice(gpuOnly))

        val empty = ProbeResult(emptyList(), emptyList())
        assertEquals("auto", AutoHardwareScheduler.selectBestLlamaDevice(empty))
    }

    @Test
    fun clampsQ4KvCacheAndForcesLoopbackAndApiKeyFile() {
        val cfg = baseConfig(EngineKind.LLAMA_CPP).copy(
            selectedDevice = "HTP0",
            kvCacheType = KvCacheType.Q4_0
        )
        val result = LaunchArgsBuilder.build(cfg)

        assertEquals(KvCacheType.Q8_0, result.effectiveKvCacheType)
        assertTrue(result.warnings.isNotEmpty())
        assertEquals("q8_0", result.args[result.args.indexOf("-ctk") + 1])
        assertEquals("q8_0", result.args[result.args.indexOf("-ctv") + 1])

        assertFalse(result.args.contains(cfg.apiKey))
        assertTrue(result.args.contains("--api-key-file"))
        assertEquals("127.0.0.1", result.args[result.args.indexOf("--host") + 1])
        assertTrue(result.args.contains("--no-webui"))
        assertEquals("1", result.args[result.args.indexOf("--parallel") + 1])
        assertEquals("4", result.args[result.args.indexOf("-lv") + 1])
    }

    @Test
    fun buildsBmoeStreamingArgsWithAutoPlannerAndStrictAuth() {
        val cfg = baseConfig(EngineKind.BMOE).copy(
            bmoeScanDir = "/sdcard/Models",
            isMoeModel = true,
            kvCacheType = KvCacheType.Q8_0
        )
        val result = LaunchArgsBuilder.build(cfg)

        assertEquals(KvCacheType.Q8_0, result.effectiveKvCacheType)
        assertTrue(result.args.contains("--moe-stream"))
        assertTrue(result.args.contains("--scan-dir"))
        assertEquals("/sdcard/Models", result.args[result.args.indexOf("--scan-dir") + 1])
        assertTrue(result.args.contains("--chat-only"))
        assertTrue(result.args.contains("--no-isolated-probes"))
        assertTrue(result.args.contains("--autoload"))
        assertTrue(result.args.contains("--auto"))
        assertFalse(result.args.contains(cfg.apiKey))

        val nonMoeResult = LaunchArgsBuilder.build(cfg.copy(isMoeModel = false))
        assertFalse(nonMoeResult.args.contains("--moe-stream"))
    }

    @Test(expected = IllegalArgumentException::class)
    fun rejectsShortOrMissingApiKey() {
        LaunchArgsBuilder.build(baseConfig().copy(apiKey = "short"))
    }

    @Test(expected = IllegalArgumentException::class)
    fun rejectsPrivilegedOrOutOfRangePort() {
        LaunchArgsBuilder.build(baseConfig().copy(port = 80))
    }
}
