package com.localapi.llmserver.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.localapi.llmserver.data.PersistedSettings
import com.localapi.llmserver.engine.AutoHardwareScheduler
import com.localapi.llmserver.engine.EngineKind
import com.localapi.llmserver.engine.KvCacheType
import com.localapi.llmserver.engine.ProbeResult
import com.localapi.llmserver.engine.ServerState
import com.localapi.llmserver.model.GgufModelInfo
import java.io.File
import java.util.Locale

data class PermissionStatusUi(
    val hasStorageAccess: Boolean,
    val hasNotificationPermission: Boolean,
    val isBatteryExempt: Boolean
)

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun ConsoleScreen(
    settings: PersistedSettings,
    models: List<GgufModelInfo>,
    scanningModels: Boolean,
    probeResult: ProbeResult?,
    probingHardware: Boolean,
    serverState: ServerState,
    statusMessage: String,
    enginePid: Int?,
    launchWarnings: List<String>,
    permissionStatus: PermissionStatusUi,
    onRequestStoragePermission: () -> Unit,
    onRequestNotificationPermission: () -> Unit,
    onRequestBatteryExemption: () -> Unit,
    onPickFolder: () -> Unit,
    onRescanModels: () -> Unit,
    onRefreshProbe: () -> Unit,
    onUpdateSettings: ((PersistedSettings) -> PersistedSettings) -> Unit,
    onRegenerateApiKey: () -> Unit,
    onRemoveFolder: (String) -> Unit,
    onStartServer: () -> Unit,
    onStopServer: () -> Unit
) {
    val clipboard = LocalClipboardManager.current
    val scroll = rememberScrollState()
    var showRawKey by remember { mutableStateOf(false) }
    var editingCustomKey by remember { mutableStateOf(false) }
    var customKeyDraft by remember(settings.apiKey) { mutableStateOf(settings.apiKey) }
    var portDraft by remember(settings.port) { mutableStateOf(settings.port.toString()) }

    val selectedModel = models.firstOrNull { it.primaryFilePath == settings.selectedModelPath }
    val isBusyOrRunning = serverState != ServerState.STOPPED && serverState != ServerState.ERROR
    val configLocked =
        serverState == ServerState.STARTING || serverState == ServerState.RUNNING || serverState == ServerState.STOPPING

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(scroll)
            .padding(14.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        if (!permissionStatus.hasStorageAccess || !permissionStatus.hasNotificationPermission || !permissionStatus.isBatteryExempt) {
            PermissionsCard(
                status = permissionStatus,
                onGrantStorage = onRequestStoragePermission,
                onGrantNotifications = onRequestNotificationPermission,
                onGrantBattery = onRequestBatteryExemption
            )
        }

        // 服务状态 + 客户端连接信息 + 一键启停
        Card(
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)
        ) {
            Column(
                modifier = Modifier.padding(14.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "服务状态：${serverState.labelZh}",
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.Bold,
                            color = when (serverState) {
                                ServerState.RUNNING -> MaterialTheme.colorScheme.secondary
                                ServerState.ERROR -> MaterialTheme.colorScheme.error
                                ServerState.STARTING, ServerState.STOPPING -> MaterialTheme.colorScheme.tertiary
                                ServerState.STOPPED -> MaterialTheme.colorScheme.onSurface
                            }
                        )
                        Text(
                            text = buildString {
                                append(statusMessage)
                                if (enginePid != null) append(" · 引擎 PID $enginePid")
                            },
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                    TextButton(
                        enabled = !probingHardware && !configLocked,
                        onClick = onRefreshProbe
                    ) {
                        Text(if (probingHardware) "探测中…" else "重测硬件")
                    }
                }

                Text(
                    text = AutoHardwareScheduler.summarizeCapabilitiesZh(probeResult),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.primary
                )

                val baseUrl = "http://127.0.0.1:${settings.port}/v1"
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "本机 OpenAI 接口地址（填入第三方客户端 Base URL）",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        Text(
                            text = baseUrl,
                            style = MaterialTheme.typography.bodyMedium,
                            fontFamily = FontFamily.Monospace
                        )
                    }
                    OutlinedButton(onClick = { clipboard.setText(AnnotatedString(baseUrl)) }) {
                        Text("复制地址")
                    }
                }

                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(
                        text = "访问密钥 API Key（强制鉴权）",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Text(
                        text = if (showRawKey) settings.apiKey else maskApiKey(settings.apiKey),
                        style = MaterialTheme.typography.bodyMedium,
                        fontFamily = FontFamily.Monospace,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        OutlinedButton(onClick = { clipboard.setText(AnnotatedString(settings.apiKey)) }) {
                            Text("复制密钥")
                        }
                        OutlinedButton(onClick = { showRawKey = !showRawKey }) {
                            Text(if (showRawKey) "隐藏" else "显示")
                        }
                        OutlinedButton(
                            enabled = !configLocked,
                            onClick = onRegenerateApiKey
                        ) {
                            Text("随机重置")
                        }
                        OutlinedButton(
                            enabled = !configLocked,
                            onClick = {
                                customKeyDraft = settings.apiKey
                                editingCustomKey = true
                            }
                        ) {
                            Text("自定义")
                        }
                    }
                }

                if (launchWarnings.isNotEmpty()) {
                    Card(
                        colors = CardDefaults.cardColors(
                            containerColor = MaterialTheme.colorScheme.surfaceVariant
                        )
                    ) {
                        Column(modifier = Modifier.padding(10.dp)) {
                            launchWarnings.forEach { warn ->
                                Text(
                                    text = warn,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.tertiary
                                )
                            }
                        }
                    }
                }

                if (isBusyOrRunning) {
                    Button(
                        onClick = onStopServer,
                        enabled = serverState != ServerState.STOPPING,
                        colors = ButtonDefaults.buttonColors(
                            containerColor = MaterialTheme.colorScheme.error,
                            contentColor = MaterialTheme.colorScheme.onError
                        ),
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(48.dp)
                    ) {
                        Text(
                            text = if (serverState == ServerState.STOPPING) {
                                "正在停止引擎并释放全部内存…"
                            } else {
                                "停止服务并彻底释放内存"
                            },
                            fontWeight = FontWeight.Bold
                        )
                    }
                } else {
                    val canStart = selectedModel != null &&
                        selectedModel.isCompleteShards &&
                        settings.apiKey.trim().length >= 8
                    Button(
                        onClick = onStartServer,
                        enabled = canStart,
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(48.dp)
                    ) {
                        Text(
                            text = "启动本地 LLM API 服务",
                            fontWeight = FontWeight.Bold
                        )
                    }
                }
            }
        }

        // 本地 GGUF 模型选择（无在线下载功能）
        Card(
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)
        ) {
            Column(
                modifier = Modifier.padding(14.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = "本地 GGUF 模型（已发现 ${models.size} 个）",
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.SemiBold
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        TextButton(enabled = !configLocked, onClick = onPickFolder) {
                            Text("+ 指定目录")
                        }
                        TextButton(
                            enabled = !scanningModels && settings.scanFolders.isNotEmpty(),
                            onClick = onRescanModels
                        ) {
                            Text(if (scanningModels) "扫描中…" else "重新扫描")
                        }
                    }
                }

                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    settings.scanFolders.forEach { folder ->
                        FilterChip(
                            selected = false,
                            enabled = !configLocked,
                            onClick = { onRemoveFolder(folder) },
                            label = { Text("${folder.substringAfterLast('/', folder)} ×") }
                        )
                    }
                }

                if (settings.scanFolders.isEmpty()) {
                    Text(
                        text = "尚未指定模型目录（不会自动全盘搜索）。请点击右上角「+ 指定目录」选择放置 GGUF 模型的文件夹。",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                } else if (models.isEmpty()) {
                    Text(
                        text = "当前指定目录中未找到 .gguf 文件。请将模型放入已选目录（多文件分片可放同级或子文件夹），或再添加其他目录。",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                } else {
                    models.forEach { model ->
                        val isSelected = model.primaryFilePath == settings.selectedModelPath
                        ModelRowCard(
                            model = model,
                            selected = isSelected,
                            enabled = !configLocked,
                            contextSize = settings.contextSize,
                            onSelect = {
                                onUpdateSettings { prev ->
                                    prev.copy(
                                        selectedModelPath = model.primaryFilePath,
                                        engineKind = model.recommendedEngine
                                    )
                                }
                            }
                        )
                    }
                }
            }
        }

        // 精简配置：仅保留 引擎模式 / 上下文 / 端口（其余全自动协同调优）
        Card(
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)
        ) {
            Column(
                modifier = Modifier.padding(14.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Text(
                    text = "基础服务配置（硬件与采样全自动）",
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold
                )

                Text("推理引擎（选模型后自动推荐，也可手动切换）", style = MaterialTheme.typography.labelMedium)
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    EngineKind.entries.forEach { kind ->
                        FilterChip(
                            selected = settings.engineKind == kind,
                            enabled = !configLocked,
                            onClick = { onUpdateSettings { it.copy(engineKind = kind) } },
                            label = { Text(kind.displayName) }
                        )
                    }
                    Text(
                        text = settings.engineKind.description,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }

                val estKvMb = selectedModel?.estimateKvCacheMb(settings.contextSize, KvCacheType.Q8_0)
                Text(
                    text = buildString {
                        append("上下文长度上限（客户端聊天长度不可超过此值）")
                        if (estKvMb != null) append(" · 约占 KV 内存 $estKvMb MB")
                    },
                    style = MaterialTheme.typography.labelMedium
                )
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    listOf(4096, 8192, 16384, 32768).forEach { ctx ->
                        FilterChip(
                            selected = settings.contextSize == ctx,
                            enabled = !configLocked,
                            onClick = { onUpdateSettings { it.copy(contextSize = ctx) } },
                            label = { Text("${ctx / 1024}K") }
                        )
                    }
                }

                val portValid = portDraft.toIntOrNull()?.let { it in 1024..65535 } == true
                OutlinedTextField(
                    value = portDraft,
                    onValueChange = { raw ->
                        val filtered = raw.filter { it.isDigit() }.take(5)
                        portDraft = filtered
                        val parsed = filtered.toIntOrNull()
                        if (parsed != null && parsed in 1024..65535) {
                            onUpdateSettings { it.copy(port = parsed) }
                        }
                    },
                    isError = !portValid,
                    enabled = !configLocked,
                    label = { Text("本地监听端口（1024 - 65535）") },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                    modifier = Modifier.fillMaxWidth()
                )
            }
        }

        Spacer(modifier = Modifier.height(12.dp))
    }

    if (editingCustomKey) {
        AlertDialog(
            onDismissRequest = { editingCustomKey = false },
            title = { Text("自定义 API Key") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        text = "本服务强制开启本地密钥鉴权，长度至少 8 个字符。",
                        style = MaterialTheme.typography.bodySmall
                    )
                    OutlinedTextField(
                        value = customKeyDraft,
                        onValueChange = { customKeyDraft = it },
                        singleLine = true,
                        label = { Text("API Key") }
                    )
                }
            },
            confirmButton = {
                Button(
                    enabled = customKeyDraft.trim().length >= 8,
                    onClick = {
                        onUpdateSettings { it.copy(apiKey = customKeyDraft.trim()) }
                        editingCustomKey = false
                    }
                ) {
                    Text("保存")
                }
            },
            dismissButton = {
                TextButton(onClick = { editingCustomKey = false }) {
                    Text("取消")
                }
            }
        )
    }
}

@Composable
private fun PermissionsCard(
    status: PermissionStatusUi,
    onGrantStorage: () -> Unit,
    onGrantNotifications: () -> Unit,
    onGrantBattery: () -> Unit
) {
    Card(
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.primaryContainer)
    ) {
        Column(
            modifier = Modifier.padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Text(
                text = "首次使用请完成以下授权",
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.Bold
            )
            if (!status.hasStorageAccess) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = "允许读取手机存储中的本地 GGUF 模型文件",
                        style = MaterialTheme.typography.bodySmall,
                        modifier = Modifier.weight(1f)
                    )
                    Spacer(Modifier.width(8.dp))
                    Button(onClick = onGrantStorage) { Text("授权") }
                }
            }
            if (!status.hasNotificationPermission) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = "允许前台常驻通知（含一键停止按钮）",
                        style = MaterialTheme.typography.bodySmall,
                        modifier = Modifier.weight(1f)
                    )
                    Spacer(Modifier.width(8.dp))
                    Button(onClick = onGrantNotifications) { Text("允许") }
                }
            }
            if (!status.isBatteryExempt) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = "加入 ColorOS 电池优化白名单（防止切去客户端时被冻结）",
                        style = MaterialTheme.typography.bodySmall,
                        modifier = Modifier.weight(1f)
                    )
                    Spacer(Modifier.width(8.dp))
                    Button(onClick = onGrantBattery) { Text("去设置") }
                }
            }
        }
    }
}

@Composable
private fun ModelRowCard(
    model: GgufModelInfo,
    selected: Boolean,
    enabled: Boolean,
    contextSize: Int,
    onSelect: () -> Unit
) {
    val sizeGb = String.format(Locale.US, "%.2f GB", model.totalSizeBytes / 1073741824.0)
    val estKvMb = model.estimateKvCacheMb(contextSize, KvCacheType.Q8_0)

    Card(
        onClick = { if (enabled) onSelect() },
        colors = CardDefaults.cardColors(
            containerColor = if (selected) {
                MaterialTheme.colorScheme.primaryContainer
            } else {
                MaterialTheme.colorScheme.surfaceVariant
            }
        )
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(10.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = model.displayName,
                    style = MaterialTheme.typography.bodyMedium,
                    fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
                    modifier = Modifier.weight(1f),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Spacer(Modifier.width(8.dp))
                Text(
                    text = sizeGb,
                    style = MaterialTheme.typography.labelMedium,
                    fontFamily = FontFamily.Monospace
                )
            }

            val metaParts = buildList {
                add(model.architecture)
                add(model.quantizationLabel)
                if (model.isMoe) {
                    add("MoE(${model.expertCount}专家/${model.expertUsedCount ?: "?"}激活)")
                } else {
                    add("稠密模型")
                }
                if (model.isMultiFile) {
                    add("多分片 ${model.foundShardCount}/${model.expectedShardCount}")
                }
                if (estKvMb != null) add("KV约${estKvMb}MB")
                add("推荐:${model.recommendedEngine.shortLabel}")
            }
            Text(
                text = metaParts.joinToString(" · "),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            if (!model.isCompleteShards) {
                Text(
                    text = "⚠ 分片不完整：仅找到 ${model.foundShardCount}/${model.expectedShardCount} 个文件，请补全分片",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.error
                )
            } else if (model.isOversizedNonMoe) {
                Text(
                    text = "⚠ 非 MoE 超大稠密模型在 16GB 手机流式运行会非常慢",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.tertiary
                )
            }
            Text(
                text = File(model.primaryFilePath).parent.orEmpty(),
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
    }
}

private fun maskApiKey(key: String): String {
    if (key.length <= 12) return "••••••••"
    return key.take(9) + "••••••••" + key.takeLast(4)
}
