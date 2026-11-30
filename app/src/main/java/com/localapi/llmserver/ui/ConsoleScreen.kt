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
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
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
import com.localapi.llmserver.engine.BmoeDenseMode
import com.localapi.llmserver.engine.EngineKind
import com.localapi.llmserver.engine.FlashAttnMode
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
    var showCustomArgs by remember { mutableStateOf(settings.customArgsRaw.isNotBlank()) }

    val selectedModel = models.firstOrNull { it.primaryFilePath == settings.selectedModelPath }
    val isBusyOrRunning = serverState != ServerState.STOPPED && serverState != ServerState.ERROR
    val configLocked = serverState == ServerState.STARTING || serverState == ServerState.RUNNING || serverState == ServerState.STOPPING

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

        // Primary control + OpenAI client endpoint info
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
                            text = "Status: ${serverState.name}",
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
                                if (enginePid != null) append(" · PID $enginePid")
                            },
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }

                val baseUrl = "http://127.0.0.1:${settings.port}/v1"
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "Loopback OpenAI Endpoint",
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
                        Text("Copy URL")
                    }
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "API Key (Always Required)",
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
                    }
                }

                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    OutlinedButton(onClick = { clipboard.setText(AnnotatedString(settings.apiKey)) }) {
                        Text("Copy Key")
                    }
                    OutlinedButton(onClick = { showRawKey = !showRawKey }) {
                        Text(if (showRawKey) "Hide" else "Reveal")
                    }
                    OutlinedButton(
                        enabled = !configLocked,
                        onClick = onRegenerateApiKey
                    ) {
                        Text("Random")
                    }
                    OutlinedButton(
                        enabled = !configLocked,
                        onClick = {
                            customKeyDraft = settings.apiKey
                            editingCustomKey = true
                        }
                    ) {
                        Text("Custom")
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
                                    text = "Note: $warn",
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
                                "Stopping Engine & Releasing RAM…"
                            } else {
                                "Stop Server & Free 100% RAM"
                            },
                            fontWeight = FontWeight.Bold
                        )
                    }
                } else {
                    Button(
                        onClick = onStartServer,
                        enabled = settings.selectedModelPath.isNotBlank() && settings.apiKey.trim().length >= 8,
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(48.dp)
                    ) {
                        Text(
                            text = "Start Pure LLM API Server",
                            fontWeight = FontWeight.Bold
                        )
                    }
                }
            }
        }

        // Hardware Probe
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
                        text = "Hardware Backends (:engine sphal probe)",
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.SemiBold
                    )
                    TextButton(enabled = !probingHardware && !configLocked, onClick = onRefreshProbe) {
                        Text(if (probingHardware) "Probing…" else "Re-probe")
                    }
                }

                if (probeResult == null) {
                    Text(
                        text = if (probingHardware) "Probing NPU / OpenCL / Vulkan / CPU…" else "Probe pending",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                } else if (!probeResult.rawError.isNullOrBlank()) {
                    Text(
                        text = "Probe info: ${probeResult.rawError}",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error
                    )
                } else {
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        if (probeResult.devices.isEmpty()) {
                            Text(
                                text = "No native device entries reported yet (check native libs in APK).",
                                style = MaterialTheme.typography.bodySmall
                            )
                        }
                        probeResult.devices.forEach { dev ->
                            val memGb = if (dev.totalBytes > 0) {
                                String.format(Locale.US, " · %.1f GB", dev.totalBytes / 1073741824.0)
                            } else {
                                ""
                            }
                            FilterChip(
                                selected = dev.isHexagon || dev.isOpenCl,
                                onClick = {},
                                label = {
                                    Text("${dev.name} [${dev.backend}$memGb]")
                                }
                            )
                        }
                    }
                }
            }
        }

        // Local GGUF Model Library (Zero downloader)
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
                        text = "Local GGUF Models (${models.size})",
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.SemiBold
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        TextButton(enabled = !configLocked, onClick = onPickFolder) {
                            Text("+ Folder")
                        }
                        TextButton(enabled = !scanningModels, onClick = onRescanModels) {
                            Text(if (scanningModels) "Scanning…" else "Rescan")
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

                if (models.isEmpty()) {
                    Text(
                        text = "No .gguf models found in selected folders. Place GGUF files in /sdcard/Models or tap + Folder.",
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
                            kvType = settings.kvCacheType,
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

        // Engine & Launch Options
        Card(
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)
        ) {
            Column(
                modifier = Modifier.padding(14.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Text(
                    text = "Engine & Tuning (OnePlus 13T · 16GB)",
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold
                )

                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    EngineKind.entries.forEach { kind ->
                        FilterChip(
                            selected = settings.engineKind == kind,
                            enabled = !configLocked,
                            onClick = { onUpdateSettings { it.copy(engineKind = kind) } },
                            label = { Text(kind.displayName) }
                        )
                    }
                }

                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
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
                        label = { Text("Port (1024-65535)") },
                        singleLine = true,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                        modifier = Modifier.weight(1f)
                    )
                    OutlinedTextField(
                        value = settings.modelAlias,
                        onValueChange = { alias ->
                            onUpdateSettings { it.copy(modelAlias = alias) }
                        },
                        enabled = !configLocked && settings.engineKind == EngineKind.LLAMA_CPP,
                        label = { Text("Model Alias (opt.)") },
                        singleLine = true,
                        modifier = Modifier.weight(1f)
                    )
                }

                Text("Context Size (-c)", style = MaterialTheme.typography.labelMedium)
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

                val estKvMb = selectedModel?.estimateKvCacheMb(settings.contextSize, settings.kvCacheType)
                Text(
                    text = buildString {
                        append("KV Cache Precision (-ctk/-ctv)")
                        if (estKvMb != null) append(" · est. $estKvMb MB")
                    },
                    style = MaterialTheme.typography.labelMedium
                )
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    KvCacheType.entries.forEach { kv ->
                        FilterChip(
                            selected = settings.kvCacheType == kv,
                            enabled = !configLocked,
                            onClick = { onUpdateSettings { it.copy(kvCacheType = kv) } },
                            label = { Text(kv.label) }
                        )
                    }
                }

                Text("CPU Threads (-t)", style = MaterialTheme.typography.labelMedium)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    listOf(2, 4, 6, 8).forEach { t ->
                        FilterChip(
                            selected = settings.threads == t,
                            enabled = !configLocked,
                            onClick = { onUpdateSettings { it.copy(threads = t) } },
                            label = { Text(if (t == 6) "6 (Oryon Rec.)" else "$t") }
                        )
                    }
                }

                HorizontalDivider()

                if (settings.engineKind == EngineKind.LLAMA_CPP) {
                    val dynamicDevices = buildList {
                        add("auto")
                        probeResult?.devices
                            ?.map { it.name }
                            ?.filter { it.isNotBlank() && !it.equals("CPU", ignoreCase = true) }
                            ?.distinct()
                            ?.forEach { add(it) }
                        if (!any { it.equals("HTP0", ignoreCase = true) }) add("HTP0")
                        add("none")
                    }
                    Text("Offload Device (--device)", style = MaterialTheme.typography.labelMedium)
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        dynamicDevices.forEach { dev ->
                            val label = when {
                                dev == "auto" -> "Auto"
                                dev == "none" -> "CPU Only"
                                else -> dev
                            }
                            FilterChip(
                                selected = settings.selectedDevice == dev,
                                enabled = !configLocked,
                                onClick = {
                                    onUpdateSettings { prev ->
                                        prev.copy(
                                            selectedDevice = dev,
                                            nGpuLayers = if (dev == "none") 0 else 99
                                        )
                                    }
                                },
                                label = { Text(label) }
                            )
                        }
                    }

                    Text("Flash Attention (-fa)", style = MaterialTheme.typography.labelMedium)
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        FlashAttnMode.entries.forEach { fa ->
                            FilterChip(
                                selected = settings.flashAttn == fa,
                                enabled = !configLocked,
                                onClick = { onUpdateSettings { it.copy(flashAttn = fa) } },
                                label = { Text(fa.label) }
                            )
                        }
                    }
                } else {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text("BMOE Hardware Auto Planner (--auto)", style = MaterialTheme.typography.bodyMedium)
                            Text(
                                text = "Pins dense weights (O_DIRECT/AHB) & tunes MADV_FREE expert cache to fit 16GB RAM",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        Switch(
                            checked = settings.bmoeAutoPlan,
                            enabled = !configLocked,
                            onCheckedChange = { checked ->
                                onUpdateSettings { it.copy(bmoeAutoPlan = checked) }
                            }
                        )
                    }

                    Text("Dense Weights Strategy", style = MaterialTheme.typography.labelMedium)
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        BmoeDenseMode.entries.forEach { mode ->
                            FilterChip(
                                selected = settings.bmoeDenseMode == mode,
                                enabled = !configLocked,
                                onClick = { onUpdateSettings { it.copy(bmoeDenseMode = mode) } },
                                label = { Text(mode.label) }
                            )
                        }
                    }

                    Text("Prefill Device (--prefill-device)", style = MaterialTheme.typography.labelMedium)
                    val prefillOpts = buildList {
                        add("auto")
                        probeResult?.devices
                            ?.map { it.name }
                            ?.filter { it.isNotBlank() && !it.equals("CPU", ignoreCase = true) }
                            ?.distinct()
                            ?.forEach { add(it) }
                        if (!any { it.equals("HTP0", ignoreCase = true) }) add("HTP0")
                        add("none")
                    }
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        prefillOpts.forEach { dev ->
                            FilterChip(
                                selected = settings.bmoePrefillDevice == dev,
                                enabled = !configLocked,
                                onClick = { onUpdateSettings { it.copy(bmoePrefillDevice = dev) } },
                                label = {
                                    Text(
                                        when (dev) {
                                            "auto" -> "Auto"
                                            "none" -> "CPU Only"
                                            else -> dev
                                        }
                                    )
                                }
                            )
                        }
                    }

                    OutlinedTextField(
                        value = if (settings.bmoeCacheMb == 0) "" else settings.bmoeCacheMb.toString(),
                        onValueChange = { raw ->
                            val mb = raw.filter { it.isDigit() }.toIntOrNull() ?: 0
                            onUpdateSettings { it.copy(bmoeCacheMb = mb) }
                        },
                        enabled = !configLocked,
                        label = { Text("Expert Cache MiB (--cache-mb, blank/0 = Auto)") },
                        singleLine = true,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                        modifier = Modifier.fillMaxWidth()
                    )
                }

                TextButton(onClick = { showCustomArgs = !showCustomArgs }) {
                    Text(if (showCustomArgs) "Hide Custom Extra CLI Flags" else "Show Custom Extra CLI Flags")
                }

                if (showCustomArgs) {
                    OutlinedTextField(
                        value = settings.customArgsRaw,
                        onValueChange = { raw -> onUpdateSettings { it.copy(customArgsRaw = raw) } },
                        enabled = !configLocked,
                        label = { Text("Extra Flags (host/port/auth/model remain protected)") },
                        placeholder = { Text("--temp 0.6 --top-p 0.95") },
                        modifier = Modifier.fillMaxWidth()
                    )
                }
            }
        }

        Spacer(modifier = Modifier.height(12.dp))
    }

    if (editingCustomKey) {
        AlertDialog(
            onDismissRequest = { editingCustomKey = false },
            title = { Text("Custom API Key") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        text = "Keyless mode is disabled. Minimum 8 characters.",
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
                    Text("Save")
                }
            },
            dismissButton = {
                TextButton(onClick = { editingCustomKey = false }) {
                    Text("Cancel")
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
                text = "One-Time Setup Required",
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
                        text = "Allow reading local GGUF folders (/sdcard/Models)",
                        style = MaterialTheme.typography.bodySmall,
                        modifier = Modifier.weight(1f)
                    )
                    Spacer(Modifier.width(8.dp))
                    Button(onClick = onGrantStorage) { Text("Grant") }
                }
            }
            if (!status.hasNotificationPermission) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = "Allow foreground status notification (with Stop button)",
                        style = MaterialTheme.typography.bodySmall,
                        modifier = Modifier.weight(1f)
                    )
                    Spacer(Modifier.width(8.dp))
                    Button(onClick = onGrantNotifications) { Text("Allow") }
                }
            }
            if (!status.isBatteryExempt) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = "Exempt from ColorOS background freeze while serving",
                        style = MaterialTheme.typography.bodySmall,
                        modifier = Modifier.weight(1f)
                    )
                    Spacer(Modifier.width(8.dp))
                    Button(onClick = onGrantBattery) { Text("Exempt") }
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
    kvType: KvCacheType,
    onSelect: () -> Unit
) {
    val sizeGb = String.format(Locale.US, "%.2f GB", model.totalSizeBytes / 1073741824.0)
    val estKvMb = model.estimateKvCacheMb(contextSize, kvType)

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
                if (model.isMoe) add("MoE ${model.expertCount}E/${model.expertUsedCount ?: "?"}A")
                if (model.shardCount > 1) add("${model.shardCount} shards")
                if (estKvMb != null) add("KV~${estKvMb}MB")
                add("Rec: ${model.recommendedEngine.shortLabel}")
            }
            Text(
                text = metaParts.joinToString(" · "),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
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
