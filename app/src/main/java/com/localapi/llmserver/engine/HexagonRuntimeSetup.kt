package com.localapi.llmserver.engine

import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.system.Os
import java.io.File

object HexagonRuntimeSetup {
    private const val ASSET_DIR = "hexagon"
    private const val TARGET_DIR_NAME = "hexagon-dsp"
    private const val STAMP_FILE = ".payload-stamp"
    private const val SYSTEM_ADSP_PATHS =
        "/vendor/lib/rfsa/adsp;/vendor/lib64/rfsa/adsp;/vendor/dsp/cdsp;/system/lib/rfsa/adsp;/system/vendor/lib/rfsa/adsp;/dsp"

    fun prepare(context: Context): String {
        val dspDir = File(context.filesDir, TARGET_DIR_NAME)
        val expectedStamp = buildStamp(context)
        val stampFile = File(dspDir, STAMP_FILE)

        val existingAssets = try {
            context.assets.list(ASSET_DIR)?.filter { it.endsWith(".so") }.orEmpty()
        } catch (_: Exception) {
            emptyList()
        }

        val currentStamp = if (stampFile.isFile) stampFile.readText().trim() else ""
        val needsExtract = existingAssets.isNotEmpty() &&
            (currentStamp != expectedStamp || existingAssets.any { !File(dspDir, it).isFile })

        if (needsExtract) {
            dspDir.mkdirs()
            for (assetName in existingAssets) {
                val outFile = File(dspDir, assetName)
                val tmpFile = File(dspDir, "$assetName.tmp")
                context.assets.open("$ASSET_DIR/$assetName").use { input ->
                    tmpFile.outputStream().use { output ->
                        input.copyTo(output)
                    }
                }
                if (outFile.exists()) {
                    outFile.delete()
                }
                check(tmpFile.renameTo(outFile)) { "Failed to stage $assetName" }
                outFile.setReadable(true, false)
            }
            stampFile.writeText(expectedStamp)
        } else {
            dspDir.mkdirs()
        }

        val combinedPath = "${dspDir.absolutePath};$SYSTEM_ADSP_PATHS"
        runCatching {
            Os.setenv("ADSP_LIBRARY_PATH", combinedPath, true)
            Os.setenv("GGML_HEXAGON_HOSTBUF", "0", true)
            Os.setenv("GGML_HEXAGON_OPPOLL", "0", true)
        }
        return dspDir.absolutePath
    }

    @Suppress("DEPRECATION")
    private fun buildStamp(context: Context): String {
        return try {
            val pkgInfo = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                context.packageManager.getPackageInfo(
                    context.packageName,
                    PackageManager.PackageInfoFlags.of(0)
                )
            } else {
                context.packageManager.getPackageInfo(context.packageName, 0)
            }
            val code = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                pkgInfo.longVersionCode
            } else {
                pkgInfo.versionCode.toLong()
            }
            "$code-${pkgInfo.lastUpdateTime}"
        } catch (_: Exception) {
            "unknown"
        }
    }
}
