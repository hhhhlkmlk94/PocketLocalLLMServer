package com.localapi.llmserver.engine

import org.json.JSONObject

object NativeEngineBridge {
    @Volatile
    private var commonLoaded = false

    @Volatile
    private var llamaLoaded = false

    @Volatile
    private var probeLoaded = false

    @Volatile
    private var llamaSrvLoaded = false

    @Volatile
    private var bmoeSrvLoaded = false

    @Synchronized
    private fun loadCommonDeps(withLlama: Boolean) {
        if (!commonLoaded) {
            runCatching { System.loadLibrary("c++_shared") }
            System.loadLibrary("ggml-base")
            System.loadLibrary("ggml")
            commonLoaded = true
        }
        if (withLlama && !llamaLoaded) {
            System.loadLibrary("llama")
            llamaLoaded = true
        }
    }

    @Synchronized
    fun ensureProbeLoaded() {
        loadCommonDeps(withLlama = false)
        if (!probeLoaded) {
            System.loadLibrary("probe_jni")
            probeLoaded = true
        }
    }

    @Synchronized
    fun ensureLlamaServerLoaded() {
        loadCommonDeps(withLlama = true)
        if (!llamaSrvLoaded) {
            System.loadLibrary("llama_srv_jni")
            llamaSrvLoaded = true
        }
    }

    @Synchronized
    fun ensureBmoeServerLoaded() {
        loadCommonDeps(withLlama = true)
        if (!bmoeSrvLoaded) {
            System.loadLibrary("bmoe_srv_jni")
            bmoeSrvLoaded = true
        }
    }

    fun probeDevices(nativeDir: String, dspDir: String, cacheDir: String): ProbeResult {
        return runCatching {
            ensureProbeLoaded()
            val raw = nativeListDevices(nativeDir, dspDir, cacheDir)
            parseProbeJson(raw)
        }.getOrElse { err ->
            ProbeResult(
                registries = emptyList(),
                devices = emptyList(),
                rawError = "${err.javaClass.simpleName}: ${err.message}"
            )
        }
    }

    fun parseProbeJson(rawJson: String): ProbeResult {
        val root = JSONObject(rawJson)
        val regsArr = root.optJSONArray("regs")
        val devsArr = root.optJSONArray("devices")

        val regs = buildList {
            if (regsArr != null) {
                for (i in 0 until regsArr.length()) {
                    add(regsArr.optString(i))
                }
            }
        }
        val devices = buildList {
            if (devsArr != null) {
                for (i in 0 until devsArr.length()) {
                    val obj = devsArr.optJSONObject(i) ?: continue
                    add(
                        HardwareDeviceInfo(
                            name = obj.optString("name"),
                            description = obj.optString("description"),
                            backend = obj.optString("backend"),
                            type = obj.optString("type"),
                            freeBytes = obj.optLong("freeBytes", 0L),
                            totalBytes = obj.optLong("totalBytes", 0L)
                        )
                    )
                }
            }
        }
        return ProbeResult(registries = regs, devices = devices)
    }

    external fun nativeListDevices(
        nativeDir: String,
        dspDir: String,
        cacheDir: String
    ): String

    external fun nativeStartLlamaServer(
        nativeDir: String,
        dspDir: String,
        cacheDir: String,
        logFd: Int,
        args: Array<String>
    ): Int

    external fun nativeStopLlamaServer()

    external fun nativeStartBmoeServer(
        nativeDir: String,
        dspDir: String,
        cacheDir: String,
        logFd: Int,
        args: Array<String>
    ): Int

    external fun nativeStopBmoeServer()
}
