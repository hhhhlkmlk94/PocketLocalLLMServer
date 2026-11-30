package com.localapi.llmserver

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.os.PowerManager
import android.provider.Settings
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.core.content.ContextCompat
import com.localapi.llmserver.data.ServerPreferences
import com.localapi.llmserver.engine.EngineClientController
import com.localapi.llmserver.model.LocalModelScanner
import com.localapi.llmserver.ui.ConsoleScreen
import com.localapi.llmserver.ui.MonitorLogScreen
import com.localapi.llmserver.ui.PermissionStatusUi
import com.localapi.llmserver.ui.PocketServerTheme

class MainActivity : ComponentActivity() {

    private lateinit var preferences: ServerPreferences
    private lateinit var controller: EngineClientController

    private var permissionUiState by mutableStateOf(
        PermissionStatusUi(
            hasStorageAccess = false,
            hasNotificationPermission = true,
            isBatteryExempt = false
        )
    )

    private val folderPickerLauncher = registerForActivityResult(
        ActivityResultContracts.OpenDocumentTree()
    ) { uri: Uri? ->
        if (uri == null) return@registerForActivityResult
        runCatching {
            contentResolver.takePersistableUriPermission(
                uri,
                Intent.FLAG_GRANT_READ_URI_PERMISSION
            )
        }
        val resolvedPath = LocalModelScanner.resolveTreeUriToPath(uri)
        if (resolvedPath != null) {
            controller.addScanFolder(resolvedPath)
        } else {
            Toast.makeText(
                this,
                "Please select a folder on phone internal storage (/sdcard).",
                Toast.LENGTH_LONG
            ).show()
        }
    }

    private val requestLegacyStorageLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) {
        recheckPermissions()
        controller.refreshModels()
    }

    private val requestNotificationLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) {
        recheckPermissions()
    }

    private val settingsActivityLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) {
        recheckPermissions()
        controller.refreshModels()
    }

    @OptIn(ExperimentalMaterial3Api::class)
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        preferences = ServerPreferences(this)
        controller = EngineClientController(this, preferences)
        recheckPermissions()

        setContent {
            PocketServerTheme {
                var selectedTab by remember { mutableIntStateOf(0) }

                val settings by controller.settings.collectAsState()
                val models by controller.models.collectAsState()
                val scanningModels by controller.scanningModels.collectAsState()
                val probeResult by controller.probeResult.collectAsState()
                val probingHardware by controller.probingHardware.collectAsState()
                val serverState by controller.serverState.collectAsState()
                val statusMessage by controller.statusMessage.collectAsState()
                val enginePid by controller.enginePid.collectAsState()
                val launchWarnings by controller.launchWarnings.collectAsState()
                val logs by controller.logs.collectAsState()
                val telemetry by controller.telemetry.collectAsState()
                val smokeTest by controller.smokeTest.collectAsState()

                Scaffold(
                    topBar = {
                        TopAppBar(
                            title = { Text("PocketLocalLLMServer") }
                        )
                    },
                    bottomBar = {
                        NavigationBar {
                            NavigationBarItem(
                                selected = selectedTab == 0,
                                onClick = { selectedTab = 0 },
                                icon = { Text("API") },
                                label = { Text("Console") }
                            )
                            NavigationBarItem(
                                selected = selectedTab == 1,
                                onClick = { selectedTab = 1 },
                                icon = { Text("LOG") },
                                label = { Text("Monitor & Logs") }
                            )
                        }
                    }
                ) { innerPadding ->
                    Box(modifier = Modifier.padding(innerPadding)) {
                        if (selectedTab == 0) {
                            ConsoleScreen(
                                settings = settings,
                                models = models,
                                scanningModels = scanningModels,
                                probeResult = probeResult,
                                probingHardware = probingHardware,
                                serverState = serverState,
                                statusMessage = statusMessage,
                                enginePid = enginePid,
                                launchWarnings = launchWarnings,
                                permissionStatus = permissionUiState,
                                onRequestStoragePermission = ::requestStorageAccess,
                                onRequestNotificationPermission = ::requestNotifications,
                                onRequestBatteryExemption = ::requestBatteryExemption,
                                onPickFolder = { folderPickerLauncher.launch(null) },
                                onRescanModels = controller::refreshModels,
                                onRefreshProbe = controller::bindAndProbeHardware,
                                onUpdateSettings = controller::updateSettings,
                                onRegenerateApiKey = controller::regenerateApiKey,
                                onRemoveFolder = controller::removeScanFolder,
                                onStartServer = controller::startServer,
                                onStopServer = controller::stopServer
                            )
                        } else {
                            MonitorLogScreen(
                                serverState = serverState,
                                port = settings.port,
                                telemetry = telemetry,
                                smokeTest = smokeTest,
                                logs = logs,
                                onRunSmokeTest = controller::runOpenAiSmokeTest,
                                onClearLogs = controller::clearLogs
                            )
                        }
                    }
                }
            }
        }
    }

    override fun onStart() {
        super.onStart()
        controller.startObservers()
    }

    override fun onResume() {
        super.onResume()
        recheckPermissions()
    }

    override fun onStop() {
        controller.stopObservers()
        super.onStop()
    }

    private fun recheckPermissions() {
        val hasStorage = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            Environment.isExternalStorageManager()
        } else {
            ContextCompat.checkSelfPermission(
                this,
                Manifest.permission.READ_EXTERNAL_STORAGE
            ) == PackageManager.PERMISSION_GRANTED
        }

        val hasNotif = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            ContextCompat.checkSelfPermission(
                this,
                Manifest.permission.POST_NOTIFICATIONS
            ) == PackageManager.PERMISSION_GRANTED
        } else {
            true
        }

        val pm = getSystemService(POWER_SERVICE) as? PowerManager
        val batteryExempt = pm?.isIgnoringBatteryOptimizations(packageName) ?: true

        permissionUiState = PermissionStatusUi(
            hasStorageAccess = hasStorage,
            hasNotificationPermission = hasNotif,
            isBatteryExempt = batteryExempt
        )
    }

    private fun requestStorageAccess() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            val intent = Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION).apply {
                data = Uri.parse("package:$packageName")
            }
            settingsActivityLauncher.launch(intent)
        } else {
            requestLegacyStorageLauncher.launch(Manifest.permission.READ_EXTERNAL_STORAGE)
        }
    }

    private fun requestNotifications() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            requestNotificationLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
        }
    }

    private fun requestBatteryExemption() {
        val intent = Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS).apply {
            data = Uri.parse("package:$packageName")
        }
        runCatching { settingsActivityLauncher.launch(intent) }
    }
}
