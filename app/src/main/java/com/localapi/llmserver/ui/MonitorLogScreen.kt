package com.localapi.llmserver.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.localapi.llmserver.engine.ServerState
import com.localapi.llmserver.engine.SmokeTestResult
import com.localapi.llmserver.monitor.TelemetrySnapshot
import java.util.Locale

@Composable
fun MonitorLogScreen(
    serverState: ServerState,
    port: Int,
    telemetry: TelemetrySnapshot,
    smokeTest: SmokeTestResult,
    logs: List<String>,
    onRunSmokeTest: () -> Unit,
    onClearLogs: () -> Unit
) {
    val clipboard = LocalClipboardManager.current
    val outerScroll = rememberScrollState()

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(outerScroll)
            .padding(14.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        // Memory & Thermal Telemetry
        Card(
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)
        ) {
            Column(
                modifier = Modifier.padding(14.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Text(
                    text = "System Memory & Thermal Telemetry",
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold
                )

                val ramFraction = if (telemetry.totalRamMb > 0) {
                    (telemetry.usedRamMb.toFloat() / telemetry.totalRamMb.toFloat()).coerceIn(0f, 1f)
                } else {
                    0f
                }
                Text(
                    text = String.format(
                        Locale.US,
                        "Device RAM: %.1f / %.1f GB (Available %.1f GB)",
                        telemetry.usedRamMb / 1024.0,
                        telemetry.totalRamMb / 1024.0,
                        telemetry.availableRamMb / 1024.0
                    ),
                    style = MaterialTheme.typography.bodySmall
                )
                LinearProgressIndicator(
                    progress = { ramFraction },
                    modifier = Modifier.fillMaxWidth()
                )

                if (telemetry.zramTotalMb > 0) {
                    val zramFraction = (telemetry.zramUsedMb.toFloat() / telemetry.zramTotalMb.toFloat()).coerceIn(0f, 1f)
                    Text(
                        text = String.format(
                            Locale.US,
                            "ZRAM Swap: %.1f / %.1f GB",
                            telemetry.zramUsedMb / 1024.0,
                            telemetry.zramTotalMb / 1024.0
                        ),
                        style = MaterialTheme.typography.bodySmall
                    )
                    LinearProgressIndicator(
                        progress = { zramFraction },
                        modifier = Modifier.fillMaxWidth()
                    )
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    val rssText = if (telemetry.enginePid != null && telemetry.engineRssMb != null) {
                        "RSS ${telemetry.engineRssMb} MB (Swap ${telemetry.engineSwapMb ?: 0} MB)"
                    } else {
                        "0 MB (Stopped)"
                    }
                    Column {
                        Text(
                            text = ":engine Process RAM",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        Text(
                            text = rssText,
                            style = MaterialTheme.typography.bodyMedium,
                            fontFamily = FontFamily.Monospace
                        )
                    }
                    Column(horizontalAlignment = Alignment.End) {
                        Text(
                            text = "Thermal Status",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        Text(
                            text = buildString {
                                append(telemetry.thermalStatusLabel)
                                telemetry.socTempCelsius?.let {
                                    append(String.format(Locale.US, " (%.1f°C)", it))
                                }
                            },
                            style = MaterialTheme.typography.bodyMedium,
                            fontFamily = FontFamily.Monospace
                        )
                    }
                }
            }
        }

        // OpenAI API Smoke Test
        Card(
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)
        ) {
            Column(
                modifier = Modifier.padding(14.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Text(
                    text = "Local OpenAI API Self-Test",
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold
                )
                Text(
                    text = "Verifies GET /v1/models and POST /v1/chat/completions on http://127.0.0.1:$port/v1 with Bearer Key.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )

                Button(
                    enabled = serverState == ServerState.RUNNING && !smokeTest.running,
                    onClick = onRunSmokeTest,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text(if (smokeTest.running) "Testing Loopback OpenAI API…" else "Run /v1/chat/completions Smoke Test")
                }

                if (smokeTest.summary.isNotBlank()) {
                    Text(
                        text = smokeTest.summary,
                        style = MaterialTheme.typography.bodySmall,
                        fontFamily = FontFamily.Monospace,
                        color = when (smokeTest.success) {
                            true -> MaterialTheme.colorScheme.secondary
                            false -> MaterialTheme.colorScheme.error
                            null -> MaterialTheme.colorScheme.onSurface
                        }
                    )
                }
            }
        }

        // Redacted Native Logs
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
                        text = "Native Logs (${logs.size} lines · Keys Redacted)",
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.SemiBold
                    )
                    Row {
                        OutlinedButton(
                            enabled = logs.isNotEmpty(),
                            onClick = { clipboard.setText(AnnotatedString(logs.joinToString("\n"))) }
                        ) {
                            Text("Copy")
                        }
                        TextButton(enabled = logs.isNotEmpty(), onClick = onClearLogs) {
                            Text("Clear")
                        }
                    }
                }

                Card(
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.background),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    val logScroll = rememberScrollState()
                    SelectionContainer {
                        Text(
                            text = if (logs.isEmpty()) {
                                "[No engine output yet. Start server to stream live stdout/stderr.]"
                            } else {
                                logs.joinToString("\n")
                            },
                            style = MaterialTheme.typography.bodySmall.copy(
                                fontFamily = FontFamily.Monospace,
                                fontSize = 11.sp,
                                lineHeight = 15.sp
                            ),
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(280.dp)
                                .verticalScroll(logScroll)
                                .padding(10.dp)
                        )
                    }
                }
            }
        }

        Spacer(modifier = Modifier.height(12.dp))
    }
}
