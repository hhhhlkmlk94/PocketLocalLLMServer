package com.localapi.llmserver

import com.localapi.llmserver.engine.EngineKind
import com.localapi.llmserver.engine.KvCacheType
import com.localapi.llmserver.model.GgufInspector
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder

class GgufInspectorTest {

    @Test
    fun parsesMoeMetadataAndMultiShards() {
        val kvEntries = listOf<Pair<String, (ByteArrayOutputStream) -> Unit>>(
            "general.architecture" to { writeStringVal(it, "qwen3moe") },
            "general.name" to { writeStringVal(it, "Qwen3-30B-A3B") },
            "general.file_type" to { writeUint32Val(it, 15) },
            "tokenizer.ggml.tokens" to { out ->
                writeInt32(out, 9) // ARRAY
                writeInt32(out, 8) // STRING
                writeInt64(out, 3)
                writeRawString(out, "<s>")
                writeRawString(out, "hello")
                writeRawString(out, "world")
            },
            "qwen3moe.context_length" to { writeUint32Val(it, 32768) },
            "qwen3moe.block_count" to { writeUint32Val(it, 48) },
            "qwen3moe.attention.head_count_kv" to { writeUint32Val(it, 4) },
            "qwen3moe.attention.key_length" to { writeUint32Val(it, 128) },
            "qwen3moe.attention.value_length" to { writeUint32Val(it, 128) },
            "qwen3moe.expert_count" to { writeUint32Val(it, 128) },
            "qwen3moe.expert_used_count" to { writeUint32Val(it, 8) }
        )

        val bytes = buildGgufHeader(version = 3, entries = kvEntries)
        val total18Gb = 18L * 1024L * 1024L * 1024L
        val info = GgufInspector.inspectStream(
            input = ByteArrayInputStream(bytes),
            primaryPath = "/sdcard/Models/Qwen3-30B-A3B-Q4_K_M-00001-of-00002.gguf",
            fileName = "Qwen3-30B-A3B-Q4_K_M-00001-of-00002.gguf",
            fileSizeBytes = total18Gb / 2,
            totalSizeBytes = total18Gb,
            foundShardCount = 2,
            expectedShardCount = 2
        )

        assertTrue(info.isValidGguf)
        assertEquals("qwen3moe", info.architecture)
        assertEquals("Qwen3-30B-A3B", info.displayName)
        assertEquals("Q4_K_M", info.quantizationLabel)
        assertEquals(32768, info.contextLength)
        assertEquals(48, info.blockCount)
        assertEquals(128, info.expertCount)
        assertEquals(8, info.expertUsedCount)
        assertTrue(info.isMoe)
        assertTrue(info.isMultiFile)
        assertTrue(info.isCompleteShards)
        assertEquals(EngineKind.BMOE, info.recommendedEngine)

        val kvMb = info.estimateKvCacheMb(8192, KvCacheType.Q8_0)
        assertNotNull(kvMb)
        assertTrue(kvMb!! > 300)
    }

    @Test
    fun detectsIncompleteShardsAnd4DigitNames() {
        val shard4 = GgufInspector.parseSplitShard("DeepSeek-MoE-Q4_K_M-0001-of-0004.gguf")
        assertNotNull(shard4)
        assertEquals(1, shard4!!.index)
        assertEquals(4, shard4.total)

        val partial = GgufInspector.inspectStream(
            input = ByteArrayInputStream("NOTGGUF0000000000000000".toByteArray()),
            primaryPath = "/sdcard/Models/DeepSeek-MoE-Q4_K_M-0001-of-0004.gguf",
            fileName = "DeepSeek-MoE-Q4_K_M-0001-of-0004.gguf",
            fileSizeBytes = 1024L,
            totalSizeBytes = 4096L,
            foundShardCount = 2,
            expectedShardCount = 4
        )
        assertFalse(partial.isCompleteShards)
        assertTrue(partial.isMultiFile)
        assertNull(GgufInspector.parseSplitShard("single-model.gguf"))
    }

    @Test
    fun recommendsLlamaCppForSmallDenseModelAndFlagsOversizedDense() {
        val bytes = buildGgufHeader(
            version = 3,
            entries = listOf(
                "general.architecture" to { writeStringVal(it, "llama") },
                "general.name" to { writeStringVal(it, "Qwen3-8B") },
                "general.file_type" to { writeUint32Val(it, 15) }
            )
        )
        val size5Gb = 5L * 1024L * 1024L * 1024L
        val infoSmall = GgufInspector.inspectStream(
            input = ByteArrayInputStream(bytes),
            primaryPath = "/sdcard/Models/Qwen3-8B-Q4_K_M.gguf",
            fileName = "Qwen3-8B-Q4_K_M.gguf",
            fileSizeBytes = size5Gb
        )
        assertFalse(infoSmall.isMoe)
        assertFalse(infoSmall.isOversizedNonMoe)
        assertEquals(EngineKind.LLAMA_CPP, infoSmall.recommendedEngine)

        val size16Gb = 16L * 1024L * 1024L * 1024L
        val infoHugeDense = infoSmall.copy(fileSizeBytes = size16Gb, totalSizeBytes = size16Gb)
        assertTrue(infoHugeDense.isOversizedNonMoe)
    }

    private fun buildGgufHeader(
        version: Int,
        entries: List<Pair<String, (ByteArrayOutputStream) -> Unit>>
    ): ByteArray {
        val out = ByteArrayOutputStream()
        out.write("GGUF".toByteArray(Charsets.US_ASCII))
        writeInt32(out, version)
        writeInt64(out, 0L)
        writeInt64(out, entries.size.toLong())
        for ((key, writer) in entries) {
            writeRawString(out, key)
            writer(out)
        }
        return out.toByteArray()
    }

    private fun writeStringVal(out: ByteArrayOutputStream, s: String) {
        writeInt32(out, 8)
        writeRawString(out, s)
    }

    private fun writeUint32Val(out: ByteArrayOutputStream, v: Int) {
        writeInt32(out, 4)
        writeInt32(out, v)
    }

    private fun writeRawString(out: ByteArrayOutputStream, s: String) {
        val b = s.toByteArray(Charsets.UTF_8)
        writeInt64(out, b.size.toLong())
        out.write(b)
    }

    private fun writeInt32(out: ByteArrayOutputStream, v: Int) {
        val bb = ByteBuffer.allocate(4).order(ByteOrder.LITTLE_ENDIAN).putInt(v)
        out.write(bb.array())
    }

    private fun writeInt64(out: ByteArrayOutputStream, v: Long) {
        val bb = ByteBuffer.allocate(8).order(ByteOrder.LITTLE_ENDIAN).putLong(v)
        out.write(bb.array())
    }
}
