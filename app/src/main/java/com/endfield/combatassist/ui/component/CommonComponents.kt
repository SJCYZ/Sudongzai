package com.endfield.combatassist.ui.component

import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.endfield.combatassist.BuildConfig
import com.endfield.combatassist.data.DownloadMirror
import com.endfield.combatassist.data.RemoteModelEntry
import com.endfield.combatassist.model.InferenceBackend
import com.endfield.combatassist.observability.ErrorFixAction
import com.endfield.combatassist.observability.UiErrorPresentation
import com.endfield.combatassist.observability.UiErrorSeverity
import com.endfield.combatassist.ui.PreFlightIssue
import com.endfield.combatassist.ui.theme.ControlShape
import com.endfield.combatassist.ui.theme.OptionChip
import com.endfield.combatassist.ui.theme.UiColors
import com.endfield.combatassist.vision.MediaTekDevice
import com.endfield.combatassist.vision.OnnxDetector

@Composable
fun InferenceBackendGrid(
    selected: InferenceBackend,
    qnnIncluded: Boolean = BuildConfig.QNN_INCLUDED,
    onSelect: (InferenceBackend) -> Unit,
) {
    val items = InferenceBackend.entries.filter { backend ->
        when (backend) {
            InferenceBackend.QNN_HTP, InferenceBackend.QNN_GPU -> qnnIncluded
            InferenceBackend.MEDIATEK_NPU -> MediaTekDevice.isCandidate()
            else -> true
        }
    }
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Text(
            text = if (qnnIncluded) "推理加速后端（QNN 骁龙版）" else "推理加速后端（标准精简版）",
            color = UiColors.TextSecondary,
            fontSize = 12.sp,
            fontWeight = FontWeight.Medium,
        )
        items.chunked(2).forEach { row ->
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                row.forEach { ib ->
                    OptionChip(
                        text = ib.label,
                        selected = selected == ib,
                        onClick = { onSelect(ib) },
                        modifier = Modifier.weight(1f),
                    )
                }
                if (row.size == 1) {
                    Box(modifier = Modifier.weight(1f))
                }
            }
        }
    }
}

@Composable
fun BenchmarkSection(
    modelOk: Boolean,
    canBenchmark: Boolean,
    selectedBackend: InferenceBackend,
    benchmarkRunning: Boolean,
    benchmarkResults: List<OnnxDetector.BenchmarkEntry>,
    onRunBenchmark: () -> Unit,
    onSelectBackend: (InferenceBackend) -> Unit,
) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        OutlinedButton(
            onClick = onRunBenchmark,
            enabled = !benchmarkRunning && modelOk && canBenchmark,
            shape = ControlShape,
            border = BorderStroke(1.dp, UiColors.BorderStrong),
            modifier = Modifier.fillMaxWidth(),
        ) {
            Text(
                text = when {
                    benchmarkRunning -> "正在测试各后端推理速度..."
                    !modelOk -> "一键测速（需先准备模型）"
                    !canBenchmark -> "一键测速（请先停止服务）"
                    else -> "一键测速（30 帧 P50 / P95）"
                },
                color = if (modelOk && canBenchmark) UiColors.TextPrimary else UiColors.TextMuted,
                fontSize = 12.sp,
            )
        }
        if (benchmarkResults.isNotEmpty()) {
            Text(
                text = "合成输入，预热 5 帧后测 30 帧。耗时包含推理与输出读取；实战取帧至决策 P95 见「控制」页。",
                color = UiColors.TextSecondary,
                fontSize = 11.sp,
            )
            val maxFps = benchmarkResults.filter { it.error == null }.maxOfOrNull { it.fps }?.coerceAtLeast(1f) ?: 1f
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(ControlShape)
                    .background(UiColors.CardSubtle)
                    .border(1.dp, UiColors.Border, ControlShape)
                    .padding(10.dp),
                verticalArrangement = Arrangement.spacedBy(7.dp),
            ) {
                benchmarkResults.forEachIndexed { idx, entry ->
                    if (entry.error == null) {
                        val ratio = (entry.fps / maxFps).coerceIn(0.04f, 1f)
                        val barColor = if (idx == 0) UiColors.Accent else UiColors.Info
                        Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Text(
                                    text = "${entry.backend.label} · ${entry.activeTag}",
                                    color = if (selectedBackend == entry.backend) UiColors.Accent else UiColors.TextPrimary,
                                    fontSize = 11.sp,
                                    fontFamily = FontFamily.Monospace,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.weight(1f),
                                )
                                Text(
                                    text = "${"%.1f".format(entry.fps)} FPS",
                                    color = barColor,
                                    fontSize = 11.sp,
                                    fontFamily = FontFamily.Monospace,
                                    fontWeight = FontWeight.SemiBold,
                                    maxLines = 1,
                                    softWrap = false,
                                )
                            }
                            Text(
                                text = "平均 ${"%.1f".format(entry.avgMs)} ms · P50 ${"%.1f".format(entry.p50Ms)} ms · P95 ${"%.1f".format(entry.p95Ms)} ms",
                                color = UiColors.TextSecondary,
                                fontSize = 10.sp,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            Box(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .height(5.dp)
                                    .clip(ControlShape)
                                    .background(UiColors.Border),
                            ) {
                                Box(
                                    modifier = Modifier
                                        .fillMaxWidth(ratio)
                                        .fillMaxHeight()
                                        .background(barColor),
                                )
                            }
                        }
                    } else {
                        val compactErr = entry.error.replace('\n', ' ').replace('\r', ' ').trim()
                        Text(
                            text = "${entry.backend.label}: 不可用 ($compactErr)",
                            color = UiColors.TextMuted,
                            fontSize = 10.sp,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
                val fastest = benchmarkResults.firstOrNull { it.error == null }
                if (fastest != null && fastest.backend != selectedBackend) {
                    OutlinedButton(
                        onClick = { onSelectBackend(fastest.backend) },
                        shape = ControlShape,
                        border = BorderStroke(1.dp, UiColors.Accent),
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Text(
                            text = "采用最快后端: ${fastest.backend.label}",
                            color = UiColors.Accent,
                            fontSize = 12.sp,
                        )
                    }
                }
            }
        }
    }
}

@Composable
fun ModelDownloadCardContent(
    manifestModels: List<RemoteModelEntry>,
    recommendedId: String?,
    selectedMirror: DownloadMirror,
    busy: Boolean,
    downloadingId: String?,
    progress: Float?,
    onSelectMirror: (DownloadMirror) -> Unit,
    onDownload: (RemoteModelEntry) -> Unit,
    onPickLocalModel: () -> Unit,
    onCancel: () -> Unit,
) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(
            text = "下载源（仅用于拉取官方清单内的开源模型，零遥测）",
            color = UiColors.TextSecondary,
            fontSize = 11.sp,
        )
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            DownloadMirror.entries.forEach { m ->
                OptionChip(
                    text = m.label,
                    selected = selectedMirror == m,
                    onClick = { onSelectMirror(m) },
                    modifier = Modifier.weight(1f),
                )
            }
        }

        if (downloadingId != null && progress != null) {
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                LinearProgressIndicator(
                    progress = { progress },
                    modifier = Modifier.fillMaxWidth(),
                    color = UiColors.Accent,
                    trackColor = UiColors.Border,
                )
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = if (progress >= 0.97f) "正在执行 SHA-256 与推理验证…" else "下载进度 ${(progress * 100).toInt()}%",
                        color = UiColors.TextSecondary,
                        fontSize = 11.sp,
                    )
                    TextButton(onClick = onCancel) {
                        Text("取消", color = UiColors.Danger, fontSize = 11.sp)
                    }
                }
            }
        }

        manifestModels.forEach { item ->
            val isRec = item.id == recommendedId
            val isDownloadingThis = item.id == downloadingId
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(ControlShape)
                    .background(if (isRec) UiColors.AccentDim else UiColors.CardSubtle)
                    .border(1.dp, if (isRec) UiColors.Accent else UiColors.Border, ControlShape)
                    .padding(10.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text(
                        text = if (isRec) "★ ${item.displayName}" else item.displayName,
                        color = if (isRec) UiColors.Accent else UiColors.TextPrimary,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Medium,
                    )
                    Text(
                        text = item.description,
                        color = UiColors.TextSecondary,
                        fontSize = 10.sp,
                        lineHeight = 14.sp,
                    )
                }
                OutlinedButton(
                    onClick = { if (item.localImportOnly) onPickLocalModel() else onDownload(item) },
                    enabled = !busy,
                    shape = ControlShape,
                    border = BorderStroke(1.dp, if (isRec) UiColors.Accent else UiColors.BorderStrong),
                ) {
                    Text(
                        text = when {
                            item.localImportOnly -> "导入"
                            isDownloadingThis -> "下载中"
                            else -> "拉取"
                        },
                        color = if (isRec) UiColors.Accent else UiColors.TextPrimary,
                        fontSize = 11.sp,
                    )
                }
            }
        }
    }
}

@Composable
fun ErrorBannerCard(
    presentation: UiErrorPresentation,
    onAction: (ErrorFixAction) -> Unit,
) {
    val borderColor = when (presentation.severity) {
        UiErrorSeverity.NON_BLOCKING_BANNER -> UiColors.Accent
        UiErrorSeverity.ACTIONABLE_CARD,
        UiErrorSeverity.BLOCKING_DIALOG -> UiColors.Danger
    }
    val bgColor = when (presentation.severity) {
        UiErrorSeverity.NON_BLOCKING_BANNER -> UiColors.AccentDim
        UiErrorSeverity.ACTIONABLE_CARD,
        UiErrorSeverity.BLOCKING_DIALOG -> UiColors.DangerDim
    }
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(ControlShape)
            .background(bgColor)
            .border(1.dp, borderColor, ControlShape)
            .padding(10.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = presentation.title,
                color = borderColor,
                fontSize = 12.sp,
                fontWeight = FontWeight.SemiBold,
            )
            Text(
                text = "#${presentation.code}",
                color = UiColors.TextMuted,
                fontSize = 10.sp,
                fontFamily = FontFamily.Monospace,
            )
        }
        Text(
            text = presentation.message,
            color = UiColors.TextPrimary,
            fontSize = 11.sp,
            lineHeight = 16.sp,
        )
        if (presentation.primaryAction != ErrorFixAction.NONE) {
            OutlinedButton(
                onClick = { onAction(presentation.primaryAction) },
                shape = ControlShape,
                border = BorderStroke(1.dp, borderColor),
            ) {
                Text(presentation.primaryAction.label, color = borderColor, fontSize = 11.sp)
            }
        }
    }
}

@Composable
fun PreFlightDialog(
    issues: List<PreFlightIssue>,
    onAction: (ErrorFixAction) -> Unit,
    onDismiss: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = UiColors.BgCard,
        titleContentColor = UiColors.TextPrimary,
        textContentColor = UiColors.TextSecondary,
        title = { Text("启动前环境检查", fontWeight = FontWeight.SemiBold, fontSize = 16.sp) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("以下前置条件尚未就绪，完成后即可一键启动：", fontSize = 12.sp)
                issues.forEach { issue ->
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(ControlShape)
                            .background(UiColors.CardSubtle)
                            .border(1.dp, UiColors.Border, ControlShape)
                            .padding(10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(issue.title, color = UiColors.Accent, fontSize = 12.sp, fontWeight = FontWeight.Medium)
                            Text(issue.detail, color = UiColors.TextSecondary, fontSize = 11.sp, lineHeight = 15.sp)
                        }
                        TextButton(onClick = {
                            onDismiss()
                            onAction(issue.action)
                        }) {
                            Text(issue.action.label, color = UiColors.Accent, fontSize = 11.sp)
                        }
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) {
                Text("知道了", color = UiColors.TextPrimary)
            }
        },
    )
}

@Composable
fun BlockingErrorDialog(
    presentation: UiErrorPresentation,
    onAction: (ErrorFixAction) -> Unit,
    onExportLogs: () -> Unit,
    onDismiss: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = UiColors.BgCard,
        titleContentColor = UiColors.Danger,
        textContentColor = UiColors.TextSecondary,
        title = { Text("${presentation.title} [#${presentation.code}]", fontWeight = FontWeight.SemiBold, fontSize = 15.sp) },
        text = {
            Text(presentation.message, fontSize = 12.sp, lineHeight = 18.sp, color = UiColors.TextPrimary)
        },
        confirmButton = {
            if (presentation.allowLogExport) {
                Button(
                    onClick = {
                        onDismiss()
                        onExportLogs()
                    },
                    colors = ButtonDefaults.buttonColors(containerColor = UiColors.Accent, contentColor = UiColors.TextOnAccent),
                ) {
                    Text("导出诊断日志 (.zip)", fontWeight = FontWeight.SemiBold)
                }
            } else if (presentation.primaryAction != ErrorFixAction.NONE) {
                TextButton(onClick = {
                    onDismiss()
                    onAction(presentation.primaryAction)
                }) {
                    Text(presentation.primaryAction.label, color = UiColors.Accent)
                }
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text("关闭", color = UiColors.TextSecondary)
            }
        },
    )
}

@Composable
fun LegalNoticeDialog(onDismiss: () -> Unit) {
    val context = LocalContext.current
    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = UiColors.BgCard,
        titleContentColor = UiColors.TextPrimary,
        textContentColor = UiColors.TextSecondary,
        title = { Text("应用许可与致谢", fontWeight = FontWeight.SemiBold, fontSize = 16.sp) },
        text = {
            Column(
                modifier = Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Text("速冻仔 (Sudongzai) v${BuildConfig.VERSION_NAME} · ${BuildConfig.RUNTIME_FLAVOR}", color = UiColors.TextPrimary, fontSize = 12.sp, fontWeight = FontWeight.Medium)
                Text("版权与协议：Copyright © 2026 neverclover (Misaka No.10297) · GNU AGPL-3.0", color = UiColors.Accent, fontSize = 11.5.sp)
                Text(
                    "上游核心致谢：战斗视觉检测模型（autofightv13）及部分前台战斗分析与动作帧数据源自 MaaEnd 原项目及全体贡献者（GNU AGPL-3.0）；排轴分享码兼容 EndAxis 终末地排轴器格式。",
                    fontSize = 11.sp,
                    lineHeight = 16.sp,
                )
                Text(
                    "社区贡献者：感谢 @qzygr（系统架构与交互体验设计）及 @SJCYZ（急停安全、推理缓冲与工程化贡献）。",
                    fontSize = 11.sp,
                    lineHeight = 16.sp,
                )
                Text(
                    "隐私与联网说明：本应用零遥测、零账号收集；INTERNET 权限仅在用户主动点击下载官方清单内的开源模型时使用。",
                    fontSize = 11.sp,
                    lineHeight = 16.sp,
                )
                Text(
                    "非官方声明：本项目为独立开源技术研究与本地画面识别辅助工具，与《明日方舟：终末地》及鹰角网络 / HYPERGRYPH 无任何关联。",
                    fontSize = 11.sp,
                    lineHeight = 16.sp,
                )
                HorizontalDivider(color = UiColors.Border)
                Text(
                    text = "访问开源仓库：github.com/neverclover/Sudongzai",
                    color = UiColors.Info,
                    fontSize = 12.sp,
                    modifier = Modifier.clickable {
                        runCatching {
                            context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("https://github.com/neverclover/Sudongzai")))
                        }
                    },
                )
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) {
                Text("关闭", color = UiColors.Accent)
            }
        },
    )
}
