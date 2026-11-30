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
        // 系统内存与温控遥测
        Card(
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)
        ) {
            Column(
                modifier = Modifier.padding(14.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Text(
                    text = "系统内存与温控监控",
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
                        "物理内存: 已用 %.1f / 总计 %.1f GB（可用 %.1f GB）",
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
                            "ZRAM 压缩交换区: %.1f / %.1f GB",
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
                        "RSS ${telemetry.engineRssMb} MB（Swap ${telemetry.engineSwapMb ?: 0} MB）"
                    } else {
                        "0 MB（进程已退出）"
                    }
                    Column {
                        Text(
                            text = ":engine 推理进程内存",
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
                            text = "温控状态",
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

        // 本机 OpenAI API 闭环自测
        Card(
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)
        ) {
            Column(
                modifier = Modifier.padding(14.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Text(
                    text = "OpenAI 接口回环自测",
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold
                )
                Text(
                    text = "携带 Bearer Key 自动验证 http://127.0.0.1:$port/v1/models 与 /v1/chat/completions 是否可用。",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )

                Button(
                    enabled = serverState == ServerState.RUNNING && !smokeTest.running,
                    onClick = onRunSmokeTest,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text(if (smokeTest.running) "正在请求本地 API…" else "运行 /v1/chat/completions 连通测试")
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

        // 原生日志输出（已脱敏）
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
                        text = "原生引擎日志（${logs.size} 行 · 已脱敏）",
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.SemiBold
                    )
                    Row {
                        OutlinedButton(
                            enabled = logs.isNotEmpty(),
                            onClick = { clipboard.setText(AnnotatedString(logs.joinToString("\n"))) }
                        ) {
                            Text("复制")
                        }
                        TextButton(enabled = logs.isNotEmpty(), onClick = onClearLogs) {
                            Text("清空")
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
                                "[暂无引擎输出，启动服务后会实时显示日志。]"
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
