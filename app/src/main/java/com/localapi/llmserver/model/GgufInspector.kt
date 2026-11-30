package com.localapi.llmserver.model

import com.localapi.llmserver.engine.EngineKind
import com.localapi.llmserver.engine.KvCacheType
import java.io.BufferedInputStream
import java.io.EOFException
import java.io.File
import java.io.InputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.roundToInt

data class GgufModelInfo(
    val primaryFilePath: String,
    val displayName: String,
    val architecture: String,
    val quantizationLabel: String,
    val fileSizeBytes: Long,
    val totalSizeBytes: Long,
    val foundShardCount: Int,
    val expectedShardCount: Int,
    val contextLength: Int?,
    val blockCount: Int?,
    val headCountKv: Int?,
    val keyLength: Int?,
    val valueLength: Int?,
    val expertCount: Int?,
    val expertUsedCount: Int?,
    val isValidGguf: Boolean
) {
    val isMoe: Boolean
        get() = (expertCount ?: 0) > 0

    val isMultiFile: Boolean
        get() = expectedShardCount > 1 || foundShardCount > 1

    val isCompleteShards: Boolean
        get() = foundShardCount >= expectedShardCount

    /**
     * Heuristic fit check for OnePlus 13T 16GB RAM:
     * - Large MoE models (>= 9 GiB or multi-file MoE >= 8 GiB) route to bmoe-server streaming.
     * - Smaller/dense models route to llama-server full resident execution.
     */
    val recommendedEngine: EngineKind
        get() = when {
            isMoe && totalSizeBytes >= 8L * 1024L * 1024L * 1024L -> EngineKind.BMOE
            totalSizeBytes >= 10L * 1024L * 1024L * 1024L -> EngineKind.BMOE
            else -> EngineKind.LLAMA_CPP
        }

    val isOversizedNonMoe: Boolean
        get() = !isMoe && totalSizeBytes >= 10L * 1024L * 1024L * 1024L

    fun estimateKvCacheMb(ctx: Int, kvType: KvCacheType): Int? {
        val layers = blockCount ?: return null
        val heads = headCountKv ?: return null
        val kDim = keyLength ?: 128
        val vDim = valueLength ?: kDim
        val bytes = layers.toDouble() * heads.toDouble() * (kDim + vDim).toDouble() *
            ctx.toDouble() * kvType.bytesPerElement
        return (bytes / (1024.0 * 1024.0)).roundToInt().coerceAtLeast(1)
    }
}

object GgufInspector {
    private const val GGUF_MAGIC = 0x46554747 // "GGUF" little-endian
    private const val MAX_KV_COUNT = 65_536L
    private const val MAX_KEEP_STRING_BYTES = 1024
    private const val MAX_VALID_STRING_BYTES = 16L * 1024L * 1024L

    private const val TYPE_UINT8 = 0
    private const val TYPE_INT8 = 1
    private const val TYPE_UINT16 = 2
    private const val TYPE_INT16 = 3
    private const val TYPE_UINT32 = 4
    private const val TYPE_INT32 = 5
    private const val TYPE_FLOAT32 = 6
    private const val TYPE_BOOL = 7
    private const val TYPE_STRING = 8
    private const val TYPE_ARRAY = 9
    private const val TYPE_UINT64 = 10
    private const val TYPE_INT64 = 11
    private const val TYPE_FLOAT64 = 12

    private val splitSuffixRegex = Regex("^(.+)-(\\d{4,5})-of-(\\d{4,5})\\.gguf$", RegexOption.IGNORE_CASE)
    private val filenameQuantRegex = Regex("(?i)(?:^|[-_.])((?:I?Q\\d_[0-9A-Z_]+)|F16|BF16|F32|MXFP4|TQ[0-9_]+)(?:[-_.]|$)")

    data class SplitShard(val baseKey: String, val index: Int, val total: Int)

    fun parseSplitShard(fileName: String): SplitShard? {
        val match = splitSuffixRegex.matchEntire(fileName) ?: return null
        val index = match.groupValues[2].toIntOrNull() ?: return null
        val total = match.groupValues[3].toIntOrNull() ?: return null
        if (total <= 0) return null
        return SplitShard(match.groupValues[1], index, total)
    }

    fun inspectFile(
        file: File,
        allShardsTotalBytes: Long = file.length(),
        foundShardCount: Int = 1,
        expectedShardCount: Int = 1
    ): GgufModelInfo {
        if (!file.isFile || file.length() < 24L) {
            return invalidFallback(file, allShardsTotalBytes, foundShardCount, expectedShardCount)
        }
        return runCatching {
            file.inputStream().buffered(64 * 1024).use { stream ->
                inspectStream(
                    input = stream,
                    primaryPath = file.absolutePath,
                    fileName = file.name,
                    fileSizeBytes = file.length(),
                    totalSizeBytes = allShardsTotalBytes,
                    foundShardCount = foundShardCount,
                    expectedShardCount = expectedShardCount
                )
            }
        }.getOrElse {
            invalidFallback(file, allShardsTotalBytes, foundShardCount, expectedShardCount)
        }
    }

    fun inspectStream(
        input: InputStream,
        primaryPath: String,
        fileName: String,
        fileSizeBytes: Long,
        totalSizeBytes: Long = fileSizeBytes,
        foundShardCount: Int = 1,
        expectedShardCount: Int = 1
    ): GgufModelInfo {
        val reader = LeReader(if (input is BufferedInputStream) input else BufferedInputStream(input, 32 * 1024))
        val magic = reader.readInt32()
        if (magic != GGUF_MAGIC) {
            return invalidFallback(File(primaryPath), totalSizeBytes, foundShardCount, expectedShardCount, fileName, fileSizeBytes)
        }
        val version = reader.readUInt32()
        if (version !in 2L..3L) {
            return invalidFallback(File(primaryPath), totalSizeBytes, foundShardCount, expectedShardCount, fileName, fileSizeBytes)
        }
        reader.readInt64() // tensor_count
        val kvCount = reader.readInt64()
        if (kvCount < 0 || kvCount > MAX_KV_COUNT) {
            return invalidFallback(File(primaryPath), totalSizeBytes, foundShardCount, expectedShardCount, fileName, fileSizeBytes)
        }

        var generalArch: String? = null
        var generalName: String? = null
        var fileType: Int? = null
        val archInts = mutableMapOf<String, Int>()
        val genericKvInts = mutableMapOf<String, Int>()
        var headerSplitCount: Int? = null

        for (i in 0 until kvCount) {
            val key = reader.readStringBounded(MAX_KEEP_STRING_BYTES)
            val vtype = reader.readInt32()
            when {
                key == "general.architecture" && vtype == TYPE_STRING -> {
                    generalArch = reader.readStringBounded(MAX_KEEP_STRING_BYTES)
                }
                key == "general.name" && vtype == TYPE_STRING -> {
                    generalName = reader.readStringBounded(MAX_KEEP_STRING_BYTES)
                }
                key == "general.file_type" && isIntType(vtype) -> {
                    fileType = reader.readAnyInt(vtype)?.toInt()
                }
                key == "split.count" && isIntType(vtype) -> {
                    headerSplitCount = reader.readAnyInt(vtype)?.toInt()
                }
                key != null && isIntType(vtype) && (
                    key.endsWith(".context_length") ||
                        key.endsWith(".block_count") ||
                        key.endsWith(".attention.head_count_kv") ||
                        key.endsWith(".attention.key_length") ||
                        key.endsWith(".attention.value_length") ||
                        key.endsWith(".expert_count") ||
                        key.endsWith(".expert_used_count")
                    ) -> {
                    val value = reader.readAnyInt(vtype)?.toInt()
                    if (value != null) {
                        archInts[key] = value
                        val suffix = key.substringAfter('.')
                        genericKvInts.putIfAbsent(suffix, value)
                    }
                }
                else -> reader.skipValue(vtype)
            }
        }

        val arch = generalArch?.takeIf { it.isNotBlank() } ?: "unknown"
        fun resolveInt(suffix: String): Int? =
            archInts["$arch.$suffix"] ?: genericKvInts[suffix]

        val quantLabel = mapFileType(fileType) ?: detectQuantFromFileName(fileName) ?: "GGUF"
        val cleanName = generalName?.takeIf { it.isNotBlank() }
            ?: parseSplitShard(fileName)?.baseKey
            ?: fileName.removeSuffix(".gguf")
        val finalExpectedShards = maxOf(expectedShardCount, headerSplitCount ?: 1, foundShardCount)

        return GgufModelInfo(
            primaryFilePath = primaryPath,
            displayName = cleanName,
            architecture = arch,
            quantizationLabel = quantLabel,
            fileSizeBytes = fileSizeBytes,
            totalSizeBytes = totalSizeBytes,
            foundShardCount = foundShardCount,
            expectedShardCount = finalExpectedShards,
            contextLength = resolveInt("context_length"),
            blockCount = resolveInt("block_count"),
            headCountKv = resolveInt("attention.head_count_kv"),
            keyLength = resolveInt("attention.key_length"),
            valueLength = resolveInt("attention.value_length"),
            expertCount = resolveInt("expert_count"),
            expertUsedCount = resolveInt("expert_used_count"),
            isValidGguf = true
        )
    }

    private fun invalidFallback(
        file: File,
        totalSizeBytes: Long,
        foundShardCount: Int,
        expectedShardCount: Int,
        fileName: String = file.name,
        fileSizeBytes: Long = file.length()
    ): GgufModelInfo = GgufModelInfo(
        primaryFilePath = file.absolutePath,
        displayName = parseSplitShard(fileName)?.baseKey ?: fileName.removeSuffix(".gguf"),
        architecture = "unknown",
        quantizationLabel = detectQuantFromFileName(fileName) ?: "未知",
        fileSizeBytes = fileSizeBytes,
        totalSizeBytes = totalSizeBytes,
        foundShardCount = foundShardCount,
        expectedShardCount = maxOf(expectedShardCount, foundShardCount),
        contextLength = null,
        blockCount = null,
        headCountKv = null,
        keyLength = null,
        valueLength = null,
        expertCount = null,
        expertUsedCount = null,
        isValidGguf = false
    )

    private fun isIntType(vtype: Int): Boolean = when (vtype) {
        TYPE_UINT8, TYPE_INT8, TYPE_UINT16, TYPE_INT16, TYPE_UINT32, TYPE_INT32, TYPE_UINT64, TYPE_INT64 -> true
        else -> false
    }

    fun detectQuantFromFileName(fileName: String): String? =
        filenameQuantRegex.find(fileName)?.groupValues?.getOrNull(1)?.uppercase()

    fun mapFileType(fileType: Int?): String? = when (fileType) {
        0 -> "F32"
        1 -> "F16"
        2 -> "Q4_0"
        3 -> "Q4_1"
        7 -> "Q8_0"
        8 -> "Q5_0"
        9 -> "Q5_1"
        10 -> "Q2_K"
        11 -> "Q3_K_S"
        12 -> "Q3_K_M"
        13 -> "Q3_K_L"
        14 -> "Q4_K_S"
        15 -> "Q4_K_M"
        16 -> "Q5_K_S"
        17 -> "Q5_K_M"
        18 -> "Q6_K"
        19 -> "IQ2_XXS"
        20 -> "IQ2_XS"
        21 -> "Q2_K_S"
        22 -> "IQ3_XS"
        23 -> "IQ3_XXS"
        24 -> "IQ1_S"
        25 -> "IQ4_NL"
        26 -> "IQ3_S"
        27 -> "IQ3_M"
        28 -> "IQ2_S"
        29 -> "IQ2_M"
        30 -> "IQ4_XS"
        31 -> "IQ1_M"
        32 -> "BF16"
        36 -> "TQ1_0"
        37 -> "TQ2_0"
        38 -> "MXFP4"
        else -> null
    }

    private class LeReader(private val input: BufferedInputStream) {
        private val buf = ByteArray(8)
        private val bb = ByteBuffer.wrap(buf).order(ByteOrder.LITTLE_ENDIAN)

        fun readByte(): Int {
            val b = input.read()
            if (b < 0) throw EOFException("Unexpected EOF")
            return b
        }

        fun readInt16(): Short {
            readFully(2)
            return bb.getShort(0)
        }

        fun readInt32(): Int {
            readFully(4)
            return bb.getInt(0)
        }

        fun readUInt32(): Long = readInt32().toLong() and 0xFFFF_FFFFL

        fun readInt64(): Long {
            readFully(8)
            return bb.getLong(0)
        }

        fun readAnyInt(vtype: Int): Long? = when (vtype) {
            TYPE_UINT8 -> readByte().toLong()
            TYPE_INT8 -> readByte().toByte().toLong()
            TYPE_UINT16 -> readInt16().toLong() and 0xFFFFL
            TYPE_INT16 -> readInt16().toLong()
            TYPE_UINT32 -> readUInt32()
            TYPE_INT32 -> readInt32().toLong()
            TYPE_UINT64, TYPE_INT64 -> readInt64()
            else -> null
        }

        fun readStringBounded(maxKeepBytes: Int): String? {
            val len = readInt64()
            if (len < 0 || len > MAX_VALID_STRING_BYTES) {
                throw IllegalStateException("Invalid GGUF string length: $len")
            }
            if (len > maxKeepBytes) {
                skipExact(len)
                return null
            }
            val bytes = ByteArray(len.toInt())
            readFully(bytes)
            return String(bytes, Charsets.UTF_8)
        }

        fun skipValue(vtype: Int) {
            when (vtype) {
                TYPE_UINT8, TYPE_INT8, TYPE_BOOL -> skipExact(1)
                TYPE_UINT16, TYPE_INT16 -> skipExact(2)
                TYPE_UINT32, TYPE_INT32, TYPE_FLOAT32 -> skipExact(4)
                TYPE_UINT64, TYPE_INT64, TYPE_FLOAT64 -> skipExact(8)
                TYPE_STRING -> {
                    val len = readInt64()
                    if (len < 0 || len > MAX_VALID_STRING_BYTES) {
                        throw IllegalStateException("Invalid GGUF skip string length: $len")
                    }
                    skipExact(len)
                }
                TYPE_ARRAY -> {
                    val elemType = readInt32()
                    val count = readInt64()
                    if (count < 0 || count > 10_000_000L) {
                        throw IllegalStateException("Invalid GGUF array count: $count")
                    }
                    val fixedElemSize = fixedTypeSize(elemType)
                    if (fixedElemSize > 0) {
                        skipExact(fixedElemSize * count)
                    } else {
                        for (i in 0 until count) {
                            skipValue(elemType)
                        }
                    }
                }
                else -> throw IllegalStateException("Unsupported GGUF value type: $vtype")
            }
        }

        private fun fixedTypeSize(vtype: Int): Long = when (vtype) {
            TYPE_UINT8, TYPE_INT8, TYPE_BOOL -> 1L
            TYPE_UINT16, TYPE_INT16 -> 2L
            TYPE_UINT32, TYPE_INT32, TYPE_FLOAT32 -> 4L
            TYPE_UINT64, TYPE_INT64, TYPE_FLOAT64 -> 8L
            else -> -1L
        }

        private fun readFully(length: Int) {
            readFully(buf, length)
        }

        private fun readFully(dest: ByteArray, length: Int = dest.size) {
            var offset = 0
            while (offset < length) {
                val read = input.read(dest, offset, length - offset)
                if (read < 0) throw EOFException("Unexpected EOF")
                offset += read
            }
        }

        private fun skipExact(bytes: Long) {
            var remaining = bytes
            while (remaining > 0L) {
                val skipped = input.skip(remaining)
                if (skipped > 0L) {
                    remaining -= skipped
                } else {
                    if (input.read() < 0) throw EOFException("Unexpected EOF while skipping")
                    remaining--
                }
            }
        }
    }
}
