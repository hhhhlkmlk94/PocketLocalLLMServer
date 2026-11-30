package com.localapi.llmserver.engine

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.os.Bundle
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.Message
import android.os.Messenger
import com.localapi.llmserver.data.PersistedSettings
import com.localapi.llmserver.data.ServerPreferences
import com.localapi.llmserver.model.GgufModelInfo
import com.localapi.llmserver.model.LocalModelScanner
import com.localapi.llmserver.monitor.SystemTelemetry
import com.localapi.llmserver.monitor.TelemetrySnapshot
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URL

data class SmokeTestResult(
    val running: Boolean = false,
    val success: Boolean? = null,
    val summary: String = "",
    val modelId: String = "",
    val latencyMs: Long = 0L
)

class EngineClientController(
    context: Context,
    private val preferences: ServerPreferences
) {
    private val appContext = context.applicationContext
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    private val _settings = MutableStateFlow(preferences.load())
    val settings: StateFlow<PersistedSettings> = _settings.asStateFlow()

    private val _models = MutableStateFlow<List<GgufModelInfo>>(emptyList())
    val models: StateFlow<List<GgufModelInfo>> = _models.asStateFlow()

    private val _scanningModels = MutableStateFlow(false)
    val scanningModels: StateFlow<Boolean> = _scanningModels.asStateFlow()

    private val _probeResult = MutableStateFlow<ProbeResult?>(null)
    val probeResult: StateFlow<ProbeResult?> = _probeResult.asStateFlow()

    private val _probingHardware = MutableStateFlow(false)
    val probingHardware: StateFlow<Boolean> = _probingHardware.asStateFlow()

    private val _serverState = MutableStateFlow(ServerState.STOPPED)
    val serverState: StateFlow<ServerState> = _serverState.asStateFlow()

    private val _statusMessage = MutableStateFlow("未启动 · 准备就绪")
    val statusMessage: StateFlow<String> = _statusMessage.asStateFlow()

    private val _enginePid = MutableStateFlow<Int?>(null)
    val enginePid: StateFlow<Int?> = _enginePid.asStateFlow()

    private val _launchWarnings = MutableStateFlow<List<String>>(emptyList())
    val launchWarnings: StateFlow<List<String>> = _launchWarnings.asStateFlow()

    private val _logs = MutableStateFlow<List<String>>(emptyList())
    val logs: StateFlow<List<String>> = _logs.asStateFlow()

    private val _telemetry = MutableStateFlow(SystemTelemetry.sample(appContext, null))
    val telemetry: StateFlow<TelemetrySnapshot> = _telemetry.asStateFlow()

    private val _smokeTest = MutableStateFlow(SmokeTestResult())
    val smokeTest: StateFlow<SmokeTestResult> = _smokeTest.asStateFlow()

    private var serviceMessenger: Messenger? = null
    private var serviceBound = false
    private var pendingProbeAfterBind = false
    private var telemetryJob: Job? = null

    private val clientHandler = object : Handler(Looper.getMainLooper()) {
        override fun handleMessage(msg: Message) {
            val b = msg.data
            when (msg.what) {
                EngineService.EVT_STATE_CHANGED -> {
                    val stateName = b.getString(EngineService.KEY_STATE) ?: ServerState.STOPPED.name
                    val state = runCatching { ServerState.valueOf(stateName) }.getOrDefault(ServerState.STOPPED)
                    _serverState.value = state
                    _statusMessage.value = b.getString(EngineService.KEY_MESSAGE).orEmpty()
                    val pid = b.getInt(EngineService.KEY_ENGINE_PID, -1).takeIf { it > 0 }
                    _enginePid.value = if (state == ServerState.STOPPED) null else pid

                    val history = b.getStringArray(EngineService.KEY_LOG_HISTORY)
                    if (history != null) {
                        _logs.value = history.toList()
                    }
                    if (state == ServerState.STOPPED) {
                        unbindEngineService()
                    }
                }
                EngineService.EVT_LOG_LINE -> {
                    val line = b.getString(EngineService.KEY_LOG_LINE) ?: return
                    _logs.value = (_logs.value + line).takeLast(800)
                }
                EngineService.EVT_PROBE_RESULT -> {
                    _probingHardware.value = false
                    val rawJson = b.getString(EngineService.KEY_PROBE_JSON).orEmpty()
                    if (rawJson.isNotEmpty()) {
                        val parsed = runCatching { NativeEngineBridge.parseProbeJson(rawJson) }
                            .getOrElse {
                                ProbeResult(emptyList(), emptyList(), it.message)
                            }
                        val errField = runCatching { JSONObject(rawJson).optString("error") }.getOrNull()
                        _probeResult.value = if (!errField.isNullOrBlank()) {
                            parsed.copy(rawError = errField)
                        } else {
                            parsed
                        }
                    }
                }
            }
        }
    }

    private val clientMessenger = Messenger(clientHandler)

    private val connection = object : ServiceConnection {
        override fun onServiceConnected(name: ComponentName?, service: IBinder?) {
            serviceMessenger = Messenger(service)
            serviceBound = true
            sendToService(EngineService.MSG_REGISTER_CLIENT)
            if (pendingProbeAfterBind) {
                pendingProbeAfterBind = false
                sendToService(EngineService.MSG_PROBE_DEVICES)
            }
        }

        override fun onServiceDisconnected(name: ComponentName?) {
            serviceMessenger = null
            serviceBound = false
            _enginePid.value = null
            if (_serverState.value == ServerState.STOPPING || _serverState.value == ServerState.RUNNING) {
                _serverState.value = ServerState.STOPPED
                _statusMessage.value = "已停止 · 内存已释放"
            }
        }
    }

    fun startObservers() {
        refreshModels()
        if (_probeResult.value == null) {
            bindAndProbeHardware()
        } else {
            bindEngineService()
        }
        if (telemetryJob == null) {
            telemetryJob = scope.launch(Dispatchers.IO) {
                while (isActive) {
                    _telemetry.value = SystemTelemetry.sample(appContext, _enginePid.value)
                    delay(1500L)
                }
            }
        }
    }

    fun stopObservers() {
        telemetryJob?.cancel()
        telemetryJob = null
        unbindEngineService()
    }

    fun updateSettings(transform: (PersistedSettings) -> PersistedSettings) {
        val next = transform(_settings.value)
        _settings.value = next
        if (next.apiKey.trim().length >= 8) {
            runCatching { preferences.save(next) }
        }
    }

    fun regenerateApiKey() {
        val fresh = preferences.regenerateApiKey()
        _settings.value = _settings.value.copy(apiKey = fresh)
    }

    fun refreshModels() {
        if (_scanningModels.value) return
        _scanningModels.value = true
        val folders = _settings.value.scanFolders
        scope.launch(Dispatchers.IO) {
            val scanned = LocalModelScanner.scanModels(folders)
            _models.value = scanned
            _scanningModels.value = false

            val currentSelected = _settings.value.selectedModelPath
            if (folders.isEmpty() && currentSelected.isNotEmpty()) {
                updateSettings { it.copy(selectedModelPath = "") }
            } else if ((currentSelected.isBlank() || scanned.none { it.primaryFilePath == currentSelected }) && scanned.isNotEmpty()) {
                val first = scanned.first()
                updateSettings {
                    it.copy(
                        selectedModelPath = first.primaryFilePath,
                        engineKind = first.recommendedEngine
                    )
                }
            }
        }
    }

    fun addScanFolder(folderPath: String) {
        val clean = folderPath.trim()
        if (clean.isEmpty()) return
        updateSettings { prev ->
            prev.copy(scanFolders = (prev.scanFolders + clean).distinct().sorted())
        }
        refreshModels()
    }

    fun removeScanFolder(folderPath: String) {
        updateSettings { prev ->
            prev.copy(scanFolders = prev.scanFolders.filterNot { it == folderPath })
        }
        refreshModels()
    }

    fun bindAndProbeHardware() {
        _probingHardware.value = true
        if (serviceBound && serviceMessenger != null) {
            sendToService(EngineService.MSG_PROBE_DEVICES)
        } else {
            pendingProbeAfterBind = true
            bindEngineService()
        }
    }

    fun startServer() {
        val cur = _settings.value
        if (cur.selectedModelPath.isBlank()) {
            _statusMessage.value = "请先选择一个本地 GGUF 模型"
            return
        }
        if (cur.apiKey.trim().length < 8) {
            _statusMessage.value = "API Key 长度至少需要 8 位字符"
            return
        }

        val selectedModel = _models.value.firstOrNull { it.primaryFilePath == cur.selectedModelPath }
        if (selectedModel != null && !selectedModel.isCompleteShards) {
            _statusMessage.value =
                "分片不完整：仅找到 ${selectedModel.foundShardCount}/${selectedModel.expectedShardCount} 个文件，无法启动"
            return
        }

        runCatching { preferences.save(cur) }.onFailure {
            _statusMessage.value = it.message ?: "保存配置失败"
            return
        }

        val engineDir = File(appContext.filesDir, "engine").apply { mkdirs() }
        val apiKeyFile = preferences.writeRuntimeApiKeyFile(cur.apiKey)
        val portFile = File(engineDir, "bmoe.port")
        if (portFile.exists()) portFile.delete()

        val bmoeDataDir = File(appContext.filesDir, "bmoe-data").apply { mkdirs() }
        val bmoeModelsDir = File(bmoeDataDir, "models").apply { mkdirs() }

        val autoDevice = if (cur.engineKind == EngineKind.LLAMA_CPP) {
            AutoHardwareScheduler.selectBestLlamaDevice(_probeResult.value)
        } else {
            "auto"
        }

        val bmoeScanDir = File(cur.selectedModelPath).parent.orEmpty()
        val config = ServerLaunchConfig(
            engine = cur.engineKind,
            modelPath = cur.selectedModelPath,
            port = cur.port,
            apiKey = cur.apiKey,
            apiKeyFilePath = apiKeyFile.absolutePath,
            portFilePath = portFile.absolutePath,
            bmoeDataDir = bmoeDataDir.absolutePath,
            bmoeModelsDir = bmoeModelsDir.absolutePath,
            bmoeScanDir = bmoeScanDir,
            isMoeModel = selectedModel?.isMoe ?: true,
            selectedDevice = autoDevice,
            nGpuLayers = if (autoDevice == "none") 0 else 99,
            contextSize = cur.contextSize,
            threads = 6,
            kvCacheType = KvCacheType.Q8_0,
            flashAttn = FlashAttnMode.AUTO,
            bmoeAutoPlan = true
        )

        val buildResult = runCatching { LaunchArgsBuilder.build(config) }.getOrElse { err ->
            _statusMessage.value = err.message ?: "启动参数无效"
            return
        }

        val allWarnings = buildList {
            addAll(buildResult.warnings)
            if (selectedModel?.isOversizedNonMoe == true && cur.engineKind == EngineKind.BMOE) {
                add("提示：该模型并非 MoE 架构且体积较大，外存流式推理速度会明显偏慢。")
            }
        }
        _launchWarnings.value = allWarnings
        _logs.value = emptyList()
        _smokeTest.value = SmokeTestResult()
        _serverState.value = ServerState.STARTING
        _statusMessage.value = "正在启动 ${cur.engineKind.shortLabel}…"

        val modelLabel = selectedModel?.displayName ?: File(cur.selectedModelPath).name

        val intent = Intent(appContext, EngineService::class.java).apply {
            action = EngineService.ACTION_START
            putExtra(EngineService.EXTRA_ENGINE_ID, cur.engineKind.id)
            putExtra(EngineService.EXTRA_PORT, cur.port)
            putExtra(EngineService.EXTRA_API_KEY, cur.apiKey)
            putExtra(EngineService.EXTRA_MODEL_NAME, modelLabel)
            putExtra(EngineService.EXTRA_ARGS, buildResult.args.toTypedArray())
        }
        appContext.startForegroundService(intent)
        bindEngineService()
    }

    fun stopServer() {
        _serverState.value = ServerState.STOPPING
        _statusMessage.value = "正在停止服务并回收内存…"
        if (serviceBound && serviceMessenger != null) {
            sendToService(EngineService.MSG_STOP_ENGINE)
        } else {
            val stopIntent = Intent(appContext, EngineService::class.java).setAction(EngineService.ACTION_STOP)
            appContext.startService(stopIntent)
        }
    }

    fun clearLogs() {
        _logs.value = emptyList()
    }

    fun runOpenAiSmokeTest() {
        val cur = _settings.value
        if (_serverState.value != ServerState.RUNNING) {
            _smokeTest.value = SmokeTestResult(
                running = false,
                success = false,
                summary = "服务尚未运行。"
            )
            return
        }
        _smokeTest.value = SmokeTestResult(running = true, summary = "正在请求 /v1/models 与 /v1/chat/completions…")

        scope.launch(Dispatchers.IO) {
            val startMs = System.currentTimeMillis()
            val outcome = runCatching {
                val baseUrl = "http://127.0.0.1:${cur.port}"
                val modelsConn = (URL("$baseUrl/v1/models").openConnection() as HttpURLConnection).apply {
                    requestMethod = "GET"
                    connectTimeout = 3000
                    readTimeout = 5000
                    setRequestProperty("Authorization", "Bearer ${cur.apiKey}")
                }
                val modelsCode = modelsConn.responseCode
                val modelsBody = modelsConn.inputStream.bufferedReader().readText()
                modelsConn.disconnect()
                check(modelsCode == 200) { "/v1/models 返回状态码 HTTP $modelsCode" }

                val dataArr = JSONObject(modelsBody).optJSONArray("data")
                val modelId = dataArr?.optJSONObject(0)?.optString("id")?.takeIf { it.isNotBlank() }
                    ?: "default"

                val payload = JSONObject().apply {
                    put("model", modelId)
                    put("stream", false)
                    put("max_tokens", 16)
                    put("temperature", 0.0)
                    put(
                        "messages",
                        JSONArray().put(
                            JSONObject().apply {
                                put("role", "user")
                                put("content", "Reply with OK.")
                            }
                        )
                    )
                }.toString()

                val chatConn = (URL("$baseUrl/v1/chat/completions").openConnection() as HttpURLConnection).apply {
                    requestMethod = "POST"
                    doOutput = true
                    connectTimeout = 5000
                    readTimeout = 60_000
                    setRequestProperty("Authorization", "Bearer ${cur.apiKey}")
                    setRequestProperty("Content-Type", "application/json")
                    outputStream.use { it.write(payload.toByteArray(Charsets.UTF_8)) }
                }
                val chatCode = chatConn.responseCode
                val chatBody = if (chatCode in 200..299) {
                    chatConn.inputStream.bufferedReader().readText()
                } else {
                    chatConn.errorStream?.bufferedReader()?.readText().orEmpty()
                }
                chatConn.disconnect()
                check(chatCode == 200) { "/v1/chat/completions 返回错误 HTTP $chatCode: $chatBody" }

                val chatJson = JSONObject(chatBody)
                val reply = chatJson.optJSONArray("choices")
                    ?.optJSONObject(0)
                    ?.optJSONObject("message")
                    ?.optString("content")
                    ?.trim()
                    .orEmpty()
                val elapsed = System.currentTimeMillis() - startMs
                SmokeTestResult(
                    running = false,
                    success = true,
                    modelId = modelId,
                    latencyMs = elapsed,
                    summary = "测试通过 200 OK ($elapsed ms) · 模型=$modelId · 返回=\"${reply.take(80)}\""
                )
            }.getOrElse { err ->
                SmokeTestResult(
                    running = false,
                    success = false,
                    latencyMs = System.currentTimeMillis() - startMs,
                    summary = "测试失败: ${err.message}"
                )
            }
            _smokeTest.value = outcome
        }
    }

    private fun bindEngineService() {
        if (serviceBound) return
        val intent = Intent(appContext, EngineService::class.java)
        appContext.bindService(intent, connection, Context.BIND_AUTO_CREATE)
    }

    private fun unbindEngineService() {
        if (!serviceBound) return
        sendToService(EngineService.MSG_UNREGISTER_CLIENT)
        runCatching { appContext.unbindService(connection) }
        serviceBound = false
        serviceMessenger = null
    }

    private fun sendToService(what: Int, payload: Bundle? = null) {
        val target = serviceMessenger ?: return
        val msg = Message.obtain(null, what).apply {
            replyTo = clientMessenger
            if (payload != null) data = payload
        }
        runCatching { target.send(msg) }
    }
}
