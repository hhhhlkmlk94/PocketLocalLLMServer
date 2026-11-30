package com.localapi.llmserver.monitor

import android.content.Context
import android.os.Build
import android.os.PowerManager
import java.io.File

data class TelemetrySnapshot(
    val totalRamMb: Long,
    val availableRamMb: Long,
    val zramTotalMb: Long,
    val zramUsedMb: Long,
    val enginePid: Int?,
    val engineRssMb: Long?,
    val engineSwapMb: Long?,
    val socTempCelsius: Float?,
    val thermalStatusLabel: String
) {
    val usedRamMb: Long
        get() = (totalRamMb - availableRamMb).coerceAtLeast(0L)
}

object SystemTelemetry {
    fun sample(context: Context, enginePid: Int?): TelemetrySnapshot {
        val mem = readMemInfoKb()
        val procMem = enginePid?.takeIf { it > 0 }?.let { readProcStatusKb(it) }
        val totalRamMb = (mem["MemTotal"] ?: 0L) / 1024L
        val availRamMb = (mem["MemAvailable"] ?: 0L) / 1024L
        val swapTotalMb = (mem["SwapTotal"] ?: 0L) / 1024L
        val swapFreeMb = (mem["SwapFree"] ?: 0L) / 1024L

        return TelemetrySnapshot(
            totalRamMb = totalRamMb,
            availableRamMb = availRamMb,
            zramTotalMb = swapTotalMb,
            zramUsedMb = (swapTotalMb - swapFreeMb).coerceAtLeast(0L),
            enginePid = enginePid?.takeIf { it > 0 && procMem != null },
            engineRssMb = procMem?.get("VmRSS")?.div(1024L),
            engineSwapMb = procMem?.get("VmSwap")?.div(1024L),
            socTempCelsius = readSocTempCelsius(),
            thermalStatusLabel = readThermalStatus(context)
        )
    }

    private fun readMemInfoKb(): Map<String, Long> {
        val result = mutableMapOf<String, Long>()
        runCatching {
            File("/proc/meminfo").forEachLine { line ->
                val colon = line.indexOf(':')
                if (colon > 0) {
                    val key = line.substring(0, colon).trim()
                    val numStr = line.substring(colon + 1).trim().substringBefore(' ')
                    numStr.toLongOrNull()?.let { result[key] = it }
                }
            }
        }
        return result
    }

    private fun readProcStatusKb(pid: Int): Map<String, Long>? {
        val statusFile = File("/proc/$pid/status")
        if (!statusFile.isFile || !statusFile.canRead()) return null
        val result = mutableMapOf<String, Long>()
        return runCatching {
            statusFile.forEachLine { line ->
                if (line.startsWith("VmRSS:") || line.startsWith("VmSwap:") || line.startsWith("RssAnon:")) {
                    val key = line.substringBefore(':').trim()
                    val value = line.substringAfter(':').trim().substringBefore(' ').toLongOrNull()
                    if (value != null) {
                        result[key] = value
                    }
                }
            }
            if (result.isEmpty()) null else result
        }.getOrNull()
    }

    private fun readSocTempCelsius(): Float? {
        val base = File("/sys/class/thermal")
        val zones = base.listFiles { f -> f.name.startsWith("thermal_zone") } ?: return null
        var fallbackMax: Float? = null
        for (zone in zones) {
            val type = runCatching { File(zone, "type").readText().trim().lowercase() }.getOrNull() ?: continue
            val rawTemp = runCatching { File(zone, "temp").readText().trim().toFloatOrNull() }.getOrNull() ?: continue
            val celsius = if (rawTemp > 1000f) rawTemp / 1000f else rawTemp
            if (celsius !in 5f..125f) continue

            if (type.contains("soc") || type.contains("cpu") || type.contains("ap") || type.contains("tsens")) {
                return celsius
            }
            if (fallbackMax == null || celsius > fallbackMax) {
                fallbackMax = celsius
            }
        }
        return fallbackMax
    }

    private fun readThermalStatus(context: Context): String {
        val pm = context.getSystemService(Context.POWER_SERVICE) as? PowerManager ?: return "Unknown"
        return when (pm.currentThermalStatus) {
            PowerManager.THERMAL_STATUS_NONE -> "Normal"
            PowerManager.THERMAL_STATUS_LIGHT -> "Light"
            PowerManager.THERMAL_STATUS_MODERATE -> "Moderate"
            PowerManager.THERMAL_STATUS_SEVERE -> "Severe"
            PowerManager.THERMAL_STATUS_CRITICAL -> "Critical"
            PowerManager.THERMAL_STATUS_EMERGENCY -> "Emergency"
            PowerManager.THERMAL_STATUS_SHUTDOWN -> "Shutdown"
            else -> if (Build.VERSION.SDK_INT >= 30) "Status(${pm.currentThermalStatus})" else "Normal"
        }
    }
}
