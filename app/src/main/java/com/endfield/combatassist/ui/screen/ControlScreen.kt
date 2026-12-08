package com.endfield.combatassist.ui.screen

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.endfield.combatassist.model.AppConfig
import com.endfield.combatassist.model.InputBackendType
import com.endfield.combatassist.observability.ErrorFixAction
import com.endfield.combatassist.observability.ErrorUiMapper
import com.endfield.combatassist.ui.MainUiState
import com.endfield.combatassist.ui.component.ErrorBannerCard
import com.endfield.combatassist.ui.theme.ControlShape
import com.endfield.combatassist.ui.theme.MetricItem
import com.endfield.combatassist.ui.theme.ReadinessPill
import com.endfield.combatassist.ui.theme.ResponsivePaneLayout
import com.endfield.combatassist.ui.theme.SectionCard
import com.endfield.combatassist.ui.theme.SwitchRow
import com.endfield.combatassist.ui.theme.UiColors

/**
 * Tab 0: 控制 — Daily launchpad, compact readiness pills, runtime telemetry (incl. P95), and quick toggles.
 */
@Composable
fun ControlScreen(
    state: MainUiState,
    isWideOrLandscape: Boolean,
    onStartAssist: () -> Unit,
    onStopAssist: () -> Unit,
    onUpdateConfig: ((AppConfig) -> AppConfig) -> Unit,
    onNavigateToSettings: () -> Unit,
    onNavigateToStrategy: () -> Unit,
    onFixAction: (ErrorFixAction) -> Unit,
) {
    val cfg = state.config
    val runtime = state.runtime
    val inputLabel = when (cfg.input.backend) {
        InputBackendType.SHIZUKU_INJECT -> if (state.privStatus.shizukuGranted) "Shizuku" else "Shizuku 未授权"
        InputBackendType.ACCESSIBILITY_GESTURE -> if (state.privStatus.accessibilityEnabled) "无障碍" else "无障碍未开"
        InputBackendType.ROOT_TOUCH_MIXER -> if (state.privStatus.hasRoot) "Root 混控" else "Root 未就绪"
        InputBackendType.VISUAL_ONLY -> "仅视觉调试"
    }

    ResponsivePaneLayout(
        isWideOrLandscape = isWideOrLandscape,
        leftContent = {
            SectionCard(
                title = "运行控制",
                rightText = if (runtime.serviceRunning) "运行中" else "未启动",
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    MetricItem(
                        label = "当前状态",
                        value = if (runtime.serviceRunning) runtime.combatState.label else "未启动",
                        modifier = Modifier.weight(1f),
                    )
                    MetricItem(
                        label = "实时帧率",
                        value = if (runtime.serviceRunning) {
                            "${"%.1f".format(runtime.fps)} FPS"
                        } else if (cfg.inference.combatFps <= 0) {
                            "上限: 无限"
                        } else {
                            "上限: ${cfg.inference.combatFps}"
                        },
                        modifier = Modifier.weight(1f),
                    )
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    MetricItem(
                        label = "单帧耗时",
                        value = if (runtime.serviceRunning) "${runtime.inferMs} ms" else "--",
                        modifier = Modifier.weight(1f),
                    )
                    MetricItem(
                        label = "推理后端",
                        value = if (runtime.serviceRunning) runtime.activeInferenceTag else cfg.inference.backend.label,
                        modifier = Modifier.weight(1f),
                    )
                }

                if (runtime.serviceRunning) {
                    Text(
                        text = "触控 ${runtime.backendName} · 取帧至决策 P95 " +
                            if (runtime.frameP95Ms > 0f) "${"%.1f".format(runtime.frameP95Ms)} ms" else "采样中",
                        color = UiColors.TextSecondary,
                        fontSize = 11.sp,
                    )
                }

                val activeBanner = runtime.lastAppError ?: state.backendMismatchWarning
                if (activeBanner != null) {
                    ErrorBannerCard(
                        presentation = ErrorUiMapper.map(activeBanner),
                        onAction = onFixAction,
                    )
                }

                if (!runtime.serviceRunning) {
                    Button(
                        onClick = onStartAssist,
                        enabled = !state.modelBusy && !state.benchmarkRunning,
                        shape = ControlShape,
                        colors = ButtonDefaults.buttonColors(
                            containerColor = UiColors.Accent,
                            contentColor = UiColors.TextOnAccent,
                        ),
                        contentPadding = PaddingValues(vertical = 12.dp),
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Text(
                            text = "启动悬浮控制窗",
                            fontWeight = FontWeight.Bold,
                            fontSize = 15.sp,
                        )
                    }
                } else {
                    Button(
                        onClick = onStopAssist,
                        shape = ControlShape,
                        colors = ButtonDefaults.buttonColors(
                            containerColor = UiColors.Danger,
                            contentColor = UiColors.TextPrimary,
                        ),
                        contentPadding = PaddingValues(vertical = 12.dp),
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Text(
                            text = "停止辅助并释放触控",
                            fontWeight = FontWeight.Bold,
                            fontSize = 15.sp,
                        )
                    }
                }

                if (cfg.input.backend == InputBackendType.ROOT_TOUCH_MIXER) {
                    Text(
                        text = "Root 急停安全提示：连按 3 次音量下键可随时释放物理触控（急停后不会自动重连）。",
                        color = UiColors.TextMuted,
                        fontSize = 11.sp,
                        lineHeight = 16.sp,
                    )
                } else if (state.needsCalibration) {
                    Text(
                        text = "首次使用提示：进游戏战斗画面后，点击悬浮窗「校准」对齐核心按钮再开始战斗。",
                        color = UiColors.Accent,
                        fontSize = 11.sp,
                        lineHeight = 16.sp,
                    )
                }
            }
        },
        rightContent = {
            SectionCard(
                title = "环境就绪",
                rightText = if (state.hasOverlayPerm && state.inputReady && state.modelReady) "全部就绪" else "点击配置",
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    ReadinessPill(
                        label = "悬浮窗",
                        ready = state.hasOverlayPerm,
                        onClick = onNavigateToSettings,
                        modifier = Modifier.weight(1f),
                    )
                    ReadinessPill(
                        label = "模型",
                        ready = state.modelReady,
                        onClick = onNavigateToSettings,
                        modifier = Modifier.weight(1f),
                    )
                    ReadinessPill(
                        label = inputLabel,
                        ready = state.inputReady,
                        onClick = onNavigateToSettings,
                        modifier = Modifier.weight(1f),
                    )
                }
            }

            SectionCard(title = "常用快捷开关") {
                SwitchRow("自动闪避", cfg.combat.enableDodge) { v ->
                    onUpdateConfig { it.copy(combat = it.combat.copy(enableDodge = v)) }
                }
                SwitchRow("自动连携", cfg.combat.enableCombo) { v ->
                    onUpdateConfig { it.copy(combat = it.combat.copy(enableCombo = v)) }
                }
                SwitchRow("敌人蓄力自动打断", cfg.combat.enableBreakPower) { v ->
                    onUpdateConfig { it.copy(combat = it.combat.copy(enableBreakPower = v)) }
                }
                SwitchRow("启用 EndAxis 排轴模式", cfg.endAxis.enabled) { v ->
                    onUpdateConfig { it.copy(endAxis = it.endAxis.copy(enabled = v)) }
                }
                if (cfg.endAxis.enabled) {
                    SwitchRow("显示排轴实时悬浮指示器", cfg.endAxis.showFloatingHud) { v ->
                        onUpdateConfig { it.copy(endAxis = it.endAxis.copy(showFloatingHud = v)) }
                    }
                }
                SwitchRow("显示调试识别框", cfg.debug.showDebugBoxes) { v ->
                    onUpdateConfig { it.copy(debug = it.debug.copy(showDebugBoxes = v)) }
                }

                HorizontalDivider(color = UiColors.Border)
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(ControlShape)
                        .background(UiColors.CardSubtle)
                        .border(1.dp, UiColors.Border, ControlShape)
                        .clickable { onNavigateToStrategy() }
                        .padding(horizontal = 10.dp, vertical = 8.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    val activeSlot = cfg.endAxis.activeSlot
                    Text(
                        text = if (cfg.endAxis.enabled) {
                            when {
                                activeSlot != null -> "排轴槽位：${activeSlot.name}"
                                cfg.endAxis.shareCode.isNotBlank() -> "排轴：已配置分享码（未存槽位）"
                                else -> "排轴：未填写分享码"
                            }
                        } else {
                            "更多战斗策略与排轴槽位管理"
                        },
                        color = UiColors.TextSecondary,
                        fontSize = 12.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f),
                    )
                    Text(
                        text = "前往策略 →",
                        color = UiColors.Accent,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Medium,
                        maxLines = 1,
                        softWrap = false,
                    )
                }
            }

            if (state.hasErrorLogs) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(ControlShape)
                        .background(UiColors.DangerDim)
                        .border(1.dp, UiColors.Danger, ControlShape)
                        .clickable { onNavigateToSettings() }
                        .padding(horizontal = 12.dp, vertical = 10.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = "存在异常诊断日志，可一键打包导出排查",
                        color = UiColors.Danger,
                        fontSize = 12.sp,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f),
                    )
                    Text(
                        text = "查看 →",
                        color = UiColors.Danger,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                        softWrap = false,
                    )
                }
            }
        },
    )
}
