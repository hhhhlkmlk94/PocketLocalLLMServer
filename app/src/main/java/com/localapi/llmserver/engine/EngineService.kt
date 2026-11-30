package com.localapi.llmserver.engine

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.graphics.drawable.Icon
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.Message
import android.os.Messenger
import android.os.ParcelFileDescriptor
import android.os.PowerManager
import android.os.Process
import com.localapi.llmserver.MainActivity
import com.localapi.llmserver.R
import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedReader
import java.io.File
import java.io.InputStreamReader
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.CopyOnWriteArraySet
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference

/**
 * Isolated native inference host service running inside `android:process=":engine"`.
 */
class EngineService : Service() {

    companion object {
        const val ACTION_START = "com.localapi.llmserver.action.START_ENGINE"
        const val ACTION_STOP = "com.localapi.llmserver.action.STOP_ENGINE"

        const val EXTRA_ENGINE_ID = "engine_id"
        const val EXTRA_PORT = "port"
        const val EXTRA_API_KEY = "api_key"
        const val EXTRA_MODEL_NAME = "model_name"
        const val EXTRA_ARGS = "args"

        const val MSG_REGISTER_CLIENT = 1
        const val MSG_UNREGISTER_CLIENT = 2
        const val MSG_PROBE_DEVICES = 3
        const val MSG_START_ENGINE = 4
        const val MSG_STOP_ENGINE = 5
        const val MSG_GET_STATUS = 6

        const val EVT_STATE_CHANGED = 101
        const val EVT_LOG_LINE = 102
        const val EVT_PROBE_RESULT = 103

        const val KEY_STATE = "state"
        const val KEY_ENGINE_PID = "engine_pid"
        const val KEY_ENGINE_ID = "engine_id"
        const val KEY_PORT = "port"
        const val KEY_MODEL_NAME = "model_name"
        const val KEY_MESSAGE = "message"
        const val KEY_LOG_LINE = "log_line"
        const val KEY_LOG_HISTORY = "log_history"
        const val KEY_PROBE_JSON = "probe_json"

        private const val CHANNEL_ID = "local_llm_engine_channel"
        private const val NOTIF_ID = 7001
        private const val MAX_LOG_HISTORY = 800
    }

    private val mainHandler = Handler(Looper.getMainLooper())
    private val clients = CopyOnWriteArraySet<Messenger>()
    private val ioExecutor = Executors.newCachedThreadPool()
    private val logHistory = ArrayDeque<String>(MAX_LOG_HISTORY)

    private val currentState = AtomicReference(ServerState.STOPPED)
    private val stopRequested = AtomicBoolean(false)

    @Volatile
    private var activeEngine: EngineKind? = null

    @Volatile
    private var activePort: Int = 8765

    @Volatile
    private var activeModelName: String = ""

    @Volatile
    private var activeApiKey: String = ""

    @Volatile
    private var lastStatusMessage: String = "未启动"

    @Volatile
    private var engineWorkerThread: Thread? = null

    @Volatile
    private var cachedProbeJson: String? = null

    private var wakeLock: PowerManager.WakeLock? = null
    private var incomingMessenger: Messenger? = null

    private val incomingHandler = object : Handler(Looper.getMainLooper()) {
        override fun handleMessage(msg: Message) {
            when (msg.what) {
                MSG_REGISTER_CLIENT -> {
                    msg.replyTo?.let {
                        clients += it
                        sendStatusTo(it)
                    }
                }
                MSG_UNREGISTER_CLIENT -> {
                    msg.replyTo?.let { clients -= it }
                }
                MSG_PROBE_DEVICES -> {
                    runHardwareProbeAsync(msg.replyTo)
                }
                MSG_START_ENGINE -> {
                    val b = msg.data
                    val engine = EngineKind.fromId(b.getString(EXTRA_ENGINE_ID))
                    val port = b.getInt(EXTRA_PORT, 8765)
                    val apiKey = b.getString(EXTRA_API_KEY).orEmpty()
                    val modelName = b.getString(EXTRA_MODEL_NAME).orEmpty()
                    val args = b.getStringArray(EXTRA_ARGS) ?: emptyArray()
                    startNativeEngine(engine, port, apiKey, modelName, args)
                }
                MSG_STOP_ENGINE -> {
                    initiateGracefulStop(killProcessWhenDone = true)
                }
                MSG_GET_STATUS -> {
                    msg.replyTo?.let { sendStatusTo(it) }
                }
            }
        }
    }

    override fun onCreate() {
        super.onCreate()
        incomingMessenger = Messenger(incomingHandler)
        ensureNotificationChannel()
    }

    override fun onBind(intent: Intent?): IBinder? = incomingMessenger?.binder

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP -> initiateGracefulStop(killProcessWhenDone = true)
            ACTION_START -> {
                val engine = EngineKind.fromId(intent.getStringExtra(EXTRA_ENGINE_ID))
                val port = intent.getIntExtra(EXTRA_PORT, 8765)
                val apiKey = intent.getStringExtra(EXTRA_API_KEY).orEmpty()
                val modelName = intent.getStringExtra(EXTRA_MODEL_NAME).orEmpty()
                val args = intent.getStringArrayExtra(EXTRA_ARGS) ?: emptyArray()
                startForegroundCompat("正在通过 ${engine.shortLabel} 加载模型…")
                startNativeEngine(engine, port, apiKey, modelName, args)
            }
        }
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        releaseWakeLock()
        ioExecutor.shutdownNow()
        super.onDestroy()
    }

    private fun startForegroundCompat(contentText: String) {
        val notification = buildNotification(contentText)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            startForeground(
                NOTIF_ID,
                notification,
                ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE
            )
        } else {
            startForeground(NOTIF_ID, notification)
        }
    }

    private fun runHardwareProbeAsync(replyTo: Messenger?) {
        ioExecutor.execute {
            val cached = cachedProbeJson
            val payloadJson = if (cached != null) {
                cached
            } else if (currentState.get() == ServerState.STARTING || currentState.get() == ServerState.RUNNING) {
                JSONObject().apply {
                    put("regs", JSONArray())
                    put("devices", JSONArray())
                    put("error", "服务运行期间暂缓重复探测")
                }.toString()
            } else {
                val nativeDir = applicationInfo.nativeLibraryDir.orEmpty()
                val dspDir = HexagonRuntimeSetup.prepare(this)
                val cacheDir = File(filesDir, "backend-cache").apply { mkdirs() }.absolutePath
                val result = NativeEngineBridge.probeDevices(nativeDir, dspDir, cacheDir)

                val root = JSONObject()
                root.put("regs", JSONArray(result.registries))
                val devArray = JSONArray()
                for (d in result.devices) {
                    devArray.put(
                        JSONObject().apply {
                            put("name", d.name)
                            put("description", d.description)
                            put("backend", d.backend)
                            put("type", d.type)
                            put("freeBytes", d.freeBytes)
                            put("totalBytes", d.totalBytes)
                        }
                    )
                }
                root.put("devices", devArray)
                if (result.rawError != null) {
                    root.put("error", result.rawError)
                }
                root.toString().also {
                    if (result.rawError == null) {
                        cachedProbeJson = it
                    }
                }
            }

            val message = Message.obtain(null, EVT_PROBE_RESULT).apply {
                data = Bundle().apply {
                    putString(KEY_PROBE_JSON, payloadJson)
                    putInt(KEY_ENGINE_PID, Process.myPid())
                }
            }
            if (replyTo != null) {
                runCatching { replyTo.send(message) }
            } else {
                broadcastMessage(message)
            }
        }
    }

    private fun startNativeEngine(
        engine: EngineKind,
        port: Int,
        apiKey: String,
        modelName: String,
        args: Array<String>
    ) {
        if (currentState.get() == ServerState.STARTING || currentState.get() == ServerState.RUNNING) {
            return
        }

        stopRequested.set(false)
        activeEngine = engine
        activePort = port
        activeApiKey = apiKey
        activeModelName = modelName
        synchronized(logHistory) {
            logHistory.clear()
        }

        startForegroundCompat("正在加载 ${modelName.ifBlank { engine.shortLabel }}…")
        acquireWakeLock()
        updateState(ServerState.STARTING, "正在使用 ${engine.shortLabel} 加载模型…")

        val nativeDir = applicationInfo.nativeLibraryDir.orEmpty()
        val dspDir = HexagonRuntimeSetup.prepare(this)
        val cacheDir = File(filesDir, "backend-cache").apply { mkdirs() }.absolutePath
        val bmoeDataDir = File(filesDir, "bmoe-data").apply { mkdirs() }
        File(bmoeDataDir, "models").mkdirs()

        val pipe = runCatching { ParcelFileDescriptor.createPipe() }.getOrNull()
        val readFd = pipe?.get(0)
        val writeFd = pipe?.get(1)
        val nativeLogFd = writeFd?.detachFd() ?: -1

        if (readFd != null) {
            ioExecutor.execute {
                runCatching {
                    BufferedReader(InputStreamReader(ParcelFileDescriptor.AutoCloseInputStream(readFd))).use { reader ->
                        var line: String?
                        while (reader.readLine().also { line = it } != null) {
                            appendAndBroadcastLog(line!!)
                        }
                    }
                }
            }
        }

        val worker = Thread(
            {
                appendAndBroadcastLog(
                    "[EngineService] 启动 ${engine.shortLabel} · 127.0.0.1:$port (PID=${Process.myPid()})"
                )
                val rc = try {
                    when (engine) {
                        EngineKind.LLAMA_CPP -> NativeEngineBridge.startLlamaServer(
                            nativeDir,
                            dspDir,
                            cacheDir,
                            nativeLogFd,
                            args
                        )
                        EngineKind.BMOE -> NativeEngineBridge.startBmoeServer(
                            nativeDir,
                            dspDir,
                            cacheDir,
                            nativeLogFd,
                            args
                        )
                    }
                } catch (t: Throwable) {
                    appendAndBroadcastLog("[EngineService] 原生进程异常: ${t.message}")
                    -1
                }

                appendAndBroadcastLog("[EngineService] ${engine.shortLabel} 已退出 (code=$rc)")
                engineWorkerThread = null
                releaseWakeLock()

                if (stopRequested.get()) {
                    updateState(ServerState.STOPPED, "已停止 · 内存已释放")
                    stopForeground(STOP_FOREGROUND_REMOVE)
                    stopSelf()
                    mainHandler.postDelayed({ Process.killProcess(Process.myPid()) }, 150L)
                } else {
                    val lastErr = lastNonEmptyLogLine() ?: "引擎异常退出（退出码 $rc）"
                    updateState(ServerState.ERROR, lastErr)
                    updateNotification("引擎异常停止 (code=$rc)")
                    stopForeground(STOP_FOREGROUND_DETACH)
                }
            },
            "pocket-native-server"
        )
        engineWorkerThread = worker
        worker.start()

        pollReadinessAsync(port, apiKey, engine, modelName)
    }

    private sealed interface HealthProbeStatus {
        data object Ready : HealthProbeStatus
        data object Loading : HealthProbeStatus
        data class Failed(val reason: String) : HealthProbeStatus
    }

    private fun pollReadinessAsync(
        port: Int,
        apiKey: String,
        engine: EngineKind,
        modelName: String
    ) {
        ioExecutor.execute {
            val deadlineMs = System.currentTimeMillis() + 300_000L
            while (!stopRequested.get() && currentState.get() == ServerState.STARTING) {
                if (engineWorkerThread == null) return@execute
                if (System.currentTimeMillis() > deadlineMs) {
                    updateState(ServerState.ERROR, "等待模型加载就绪超时")
                    return@execute
                }
                when (val status = probeHealthStatus(port, apiKey)) {
                    HealthProbeStatus.Ready -> {
                        updateState(ServerState.RUNNING, "运行中 · 127.0.0.1:$port")
                        updateNotification("${modelName.ifBlank { engine.shortLabel }} · 127.0.0.1:$port")
                        return@execute
                    }
                    is HealthProbeStatus.Failed -> {
                        appendAndBroadcastLog("[EngineService] 模型加载失败: ${status.reason}")
                        updateState(ServerState.ERROR, status.reason)
                        updateNotification("模型加载失败")
                        return@execute
                    }
                    HealthProbeStatus.Loading -> Unit
                }
                try {
                    Thread.sleep(350L)
                } catch (_: InterruptedException) {
                    return@execute
                }
            }
        }
    }

    private fun probeHealthStatus(port: Int, apiKey: String): HealthProbeStatus {
        return runCatching {
            val conn = (URL("http://127.0.0.1:$port/health").openConnection() as HttpURLConnection).apply {
                requestMethod = "GET"
                connectTimeout = 600
                readTimeout = 600
                if (apiKey.isNotBlank()) {
                    setRequestProperty("Authorization", "Bearer $apiKey")
                }
            }
            try {
                val code = conn.responseCode
                when (code) {
                    200 -> HealthProbeStatus.Ready
                    503 -> {
                        val errBody = conn.errorStream?.bufferedReader()?.readText().orEmpty()
                        if (errBody.isBlank() || errBody.contains("loading", ignoreCase = true)) {
                            HealthProbeStatus.Loading
                        } else {
                            val msg = runCatching {
                                JSONObject(errBody).optJSONObject("error")?.optString("message")
                            }.getOrNull()?.takeIf { it.isNotBlank() } ?: errBody.take(180)
                            HealthProbeStatus.Failed(msg)
                        }
                    }
                    else -> HealthProbeStatus.Loading
                }
            } finally {
                conn.disconnect()
            }
        }.getOrDefault(HealthProbeStatus.Loading)
    }

    private fun initiateGracefulStop(killProcessWhenDone: Boolean) {
        if (stopRequested.getAndSet(true)) return
        updateState(ServerState.STOPPING, "正在关闭引擎并释放全部物理内存…")

        val engine = activeEngine
        val worker = engineWorkerThread
        ioExecutor.execute {
            runCatching {
                when (engine) {
                    EngineKind.LLAMA_CPP -> NativeEngineBridge.stopLlamaServer()
                    EngineKind.BMOE -> NativeEngineBridge.stopBmoeServer()
                    null -> Unit
                }
            }
            if (worker != null) {
                runCatching { worker.join(2500L) }
            }
            releaseWakeLock()
            updateState(ServerState.STOPPED, "已停止 · 内存已释放")
            mainHandler.post {
                stopForeground(STOP_FOREGROUND_REMOVE)
                stopSelf()
                if (killProcessWhenDone) {
                    mainHandler.postDelayed({ Process.killProcess(Process.myPid()) }, 150L)
                }
            }
        }
    }

    private fun appendAndBroadcastLog(rawLine: String) {
        val redacted = LogRedactor.redact(rawLine, activeApiKey)
        synchronized(logHistory) {
            if (logHistory.size >= MAX_LOG_HISTORY) {
                logHistory.removeFirst()
            }
            logHistory.addLast(redacted)
        }
        val msg = Message.obtain(null, EVT_LOG_LINE).apply {
            data = Bundle().apply {
                putString(KEY_LOG_LINE, redacted)
            }
        }
        broadcastMessage(msg)
    }

    private fun lastNonEmptyLogLine(): String? = synchronized(logHistory) {
        logHistory.lastOrNull { it.isNotBlank() }
    }

    private fun updateState(newState: ServerState, message: String) {
        currentState.set(newState)
        lastStatusMessage = message
        broadcastMessage(buildStatusMessage(includeHistory = false))
    }

    private fun sendStatusTo(target: Messenger) {
        runCatching { target.send(buildStatusMessage(includeHistory = true)) }
    }

    private fun buildStatusMessage(includeHistory: Boolean): Message {
        return Message.obtain(null, EVT_STATE_CHANGED).apply {
            data = Bundle().apply {
                putString(KEY_STATE, currentState.get().name)
                putInt(KEY_ENGINE_PID, Process.myPid())
                putString(KEY_ENGINE_ID, activeEngine?.id.orEmpty())
                putInt(KEY_PORT, activePort)
                putString(KEY_MODEL_NAME, activeModelName)
                putString(KEY_MESSAGE, lastStatusMessage)
                if (includeHistory) {
                    val snapshot = synchronized(logHistory) { logHistory.toTypedArray() }
                    putStringArray(KEY_LOG_HISTORY, snapshot)
                }
            }
        }
    }

    private fun broadcastMessage(message: Message) {
        for (client in clients) {
            try {
                client.send(Message.obtain(message))
            } catch (_: Exception) {
                clients -= client
            }
        }
    }

    private fun acquireWakeLock() {
        if (wakeLock?.isHeld == true) return
        val pm = getSystemService(Context.POWER_SERVICE) as? PowerManager ?: return
        wakeLock = pm.newWakeLock(
            PowerManager.PARTIAL_WAKE_LOCK,
            "PocketLocalLLMServer:EngineWakeLock"
        ).apply {
            setReferenceCounted(false)
            acquire(6 * 60 * 60 * 1000L)
        }
    }

    private fun releaseWakeLock() {
        runCatching {
            if (wakeLock?.isHeld == true) {
                wakeLock?.release()
            }
        }
        wakeLock = null
    }

    private fun ensureNotificationChannel() {
        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        val channel = NotificationChannel(
            CHANNEL_ID,
            getString(R.string.channel_engine_name),
            NotificationManager.IMPORTANCE_LOW
        ).apply {
            description = getString(R.string.channel_engine_desc)
            setShowBadge(false)
        }
        nm.createNotificationChannel(channel)
    }

    private fun updateNotification(contentText: String) {
        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        nm.notify(NOTIF_ID, buildNotification(contentText))
    }

    private fun buildNotification(contentText: String): Notification {
        val openIntent = PendingIntent.getActivity(
            this,
            0,
            Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val stopIntent = PendingIntent.getService(
            this,
            1,
            Intent(this, EngineService::class.java).setAction(ACTION_STOP),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        return Notification.Builder(this, CHANNEL_ID)
            .setContentTitle(getString(R.string.app_name))
            .setContentText(contentText)
            .setSmallIcon(R.drawable.ic_stat_server)
            .setOngoing(true)
            .setContentIntent(openIntent)
            .addAction(
                Notification.Action.Builder(
                    Icon.createWithResource(this, R.drawable.ic_stat_server),
                    getString(R.string.notif_action_stop),
                    stopIntent
                ).build()
            )
            .build()
    }
}
