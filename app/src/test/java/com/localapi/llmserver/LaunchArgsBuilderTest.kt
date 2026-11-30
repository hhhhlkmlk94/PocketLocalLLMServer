package com.localapi.llmserver

import com.localapi.llmserver.engine.BmoeDenseMode
import com.localapi.llmserver.engine.EngineKind
import com.localapi.llmserver.engine.FlashAttnMode
import com.localapi.llmserver.engine.KvCacheType
import com.localapi.llmserver.engine.LaunchArgsBuilder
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
    fun clampsQ4KvCacheWhenHexagonHtpSelected() {
        val cfg = baseConfig(EngineKind.LLAMA_CPP).copy(
            selectedDevice = "HTP0",
            kvCacheType = KvCacheType.Q4_0,
            flashAttn = FlashAttnMode.ON
        )
        val result = LaunchArgsBuilder.build(cfg)

        assertEquals(KvCacheType.Q8_0, result.effectiveKvCacheType)
        assertTrue(result.warnings.any { it.contains("Hexagon NPU") })

        val ctkIdx = result.args.indexOf("-ctk")
        val ctvIdx = result.args.indexOf("-ctv")
        assertEquals("q8_0", result.args[ctkIdx + 1])
        assertEquals("q8_0", result.args[ctvIdx + 1])

        // API key never appears directly in argv; only api-key-file is passed.
        assertFalse(result.args.contains(cfg.apiKey))
        assertTrue(result.args.contains("--api-key-file"))
        assertTrue(result.args.contains("--host"))
        assertEquals("127.0.0.1", result.args[result.args.indexOf("--host") + 1])
        assertTrue(result.args.contains("--no-webui"))
    }

    @Test
    fun buildsBmoeStreamingArgsWithChatOnlyAndStrictAuth() {
        val cfg = baseConfig(EngineKind.BMOE).copy(
            bmoeAutoPlan = true,
            bmoeDenseMode = BmoeDenseMode.PINNED,
            bmoeCacheMb = 4096,
            bmoePrefillDevice = "HTP0",
            kvCacheType = KvCacheType.Q4_0
        )
        val result = LaunchArgsBuilder.build(cfg)

        assertEquals(KvCacheType.Q8_0, result.effectiveKvCacheType)
        assertTrue(result.args.contains("--moe-stream"))
        assertTrue(result.args.contains("--chat-only"))
        assertTrue(result.args.contains("--no-isolated-probes"))
        assertTrue(result.args.contains("--autoload"))
        assertTrue(result.args.contains("--auto"))
        assertEquals("pinned", result.args[result.args.indexOf("--dense-weights") + 1])
        assertEquals("4096", result.args[result.args.indexOf("--cache-mb") + 1])
        assertEquals("HTP0", result.args[result.args.indexOf("--prefill-device") + 1])
        assertFalse(result.args.contains(cfg.apiKey))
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
