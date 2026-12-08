package com.endfield.combatassist.ui.screen

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.displayCutoutPadding
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CheckboxDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.endfield.combatassist.BuildConfig
import com.endfield.combatassist.data.DownloadMirror
import com.endfield.combatassist.data.ModelCatalogAdvisor
import com.endfield.combatassist.data.RemoteModelEntry
import com.endfield.combatassist.model.InputBackendType
import com.endfield.combatassist.ui.MainUiState
import com.endfield.combatassist.ui.component.ModelDownloadCardContent
import com.endfield.combatassist.ui.theme.CollapsibleSectionCard
import com.endfield.combatassist.ui.theme.ControlShape
import com.endfield.combatassist.ui.theme.SectionCard
import com.endfield.combatassist.ui.theme.StatusDot
import com.endfield.combatassist.ui.theme.UiColors

/**
 * 4-Step First-Launch Welcome / Setup Wizard (Issue #4).
 * Supports both portrait and wide/landscape layouts, skippable, zero business logic inside UI.
 */
@Composable
fun OnboardingScreen(
    state: MainUiState,
    isWideOrLandscape: Boolean,
    isTabletAspect: Boolean,
    onOpenOverlayPerm: () -> Unit,
    onRequestShizukuOrOpen: () -> Unit,
    onGrantAppOpsViaShizuku: () -> Unit,
    onOpenAccessibilitySettings: () -> Unit,
    onRefreshPerms: () -> Unit,
    onSelectInputBackend: (InputBackendType) -> Unit,
    onSelectMirror: (DownloadMirror) -> Unit,
    onDownloadModel: (RemoteModelEntry) -> Unit,
    onCancelDownload: () -> Unit,
    onPickLocalModel: () -> Unit,
    onComplete: (legalAccepted: Boolean) -> Unit,
) {
    var step by rememberSaveable { mutableIntStateOf(0) }
    var legalChecked by rememberSaveable { mutableStateOf(state.config.onboarding.legalAccepted) }
    var rootFoldExpanded by rememberSaveable { mutableStateOf(false) }

    val recommendedModel = ModelCatalogAdvisor.recommendEntry(
        manifest = state.manifestModels,
        isQualcommSoc = state.isQualcommSoc,
        isMediaTekSoc = state.isMediaTekSoc,
        qnnIncluded = state.qnnIncluded,
        isTabletAspect = isTabletAspect,
    )

    val stepTitles = listOf(
        "1 / 4 · 欢迎与定位说明",
        "2 / 4 · 权限与免 Root 触控",
        "3 / 4 · 准备视觉模型",
        "4 / 4 · 进游戏校准示意",
    )

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(UiColors.BgMain)
            .statusBarsPadding()
            .navigationBarsPadding()
            .displayCutoutPadding()
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        // Header & progress
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = stepTitles[step],
                color = UiColors.TextPrimary,
                fontSize = 16.sp,
                fontWeight = FontWeight.SemiBold,
            )
            val canSkip = legalChecked || step > 0
            TextButton(
                onClick = { onComplete(legalChecked) },
                enabled = canSkip,
            ) {
                Text(
                    text = "跳过引导",
                    color = if (canSkip) UiColors.TextSecondary else UiColors.TextMuted,
                    fontSize = 12.sp,
                )
            }
        }
        LinearProgressIndicator(
            progress = { (step + 1) / 4f },
            modifier = Modifier.fillMaxWidth(),
            color = UiColors.Accent,
            trackColor = UiColors.Border,
        )

        // Step content (scrollable)
        Column(
            modifier = Modifier
                .weight(1f)
                .verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            when (step) {
                0 -> {
                    SectionCard(title = "工具定位（非全自动挂机）") {
                        Text(
                            text = "速冻仔是一款本地实时视觉识别与手操战斗辅助工具：在你正常手动走位、拉视角的同时，帮你完成自动闪避、蓄力打断、连携释放与 EndAxis 排轴执行。",
                            color = UiColors.TextPrimary,
                            fontSize = 13.sp,
                            lineHeight = 20.sp,
                        )
                        Text(
                            text = "• 全程本地推理，不上传画面，零遥测；\n• 免 Root（Shizuku / 无障碍）即可覆盖绝大多数手机、平板与模拟器；\n• 已 Root 设备可按需启用进阶零断触混控。",
                            color = UiColors.TextSecondary,
                            fontSize = 12.sp,
                            lineHeight = 19.sp,
                        )
                    }
                    SectionCard(title = "开源协议与免责确认") {
                        Text(
                            text = "本项目遵循 GNU AGPL-3.0 开源协议，战斗检测模型源自 MaaEnd 上游开源项目，与官方游戏及发行方无任何关联。请仅用于个人单机体验与技术研究，并自行承担使用风险。",
                            color = UiColors.TextSecondary,
                            fontSize = 12.sp,
                            lineHeight = 18.sp,
                        )
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Checkbox(
                                checked = legalChecked,
                                onCheckedChange = { legalChecked = it },
                                colors = CheckboxDefaults.colors(checkedColor = UiColors.Accent),
                            )
                            Text("我已阅读并了解以上开源协议与免责说明", color = UiColors.TextPrimary, fontSize = 12.sp)
                        }
                    }
                }

                1 -> {
                    SectionCard(title = "① 悬浮窗权限（必选）") {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            StatusDot(
                                ok = state.hasOverlayPerm,
                                text = if (state.hasOverlayPerm) "悬浮窗已开启" else "悬浮窗未开启",
                            )
                            OutlinedButton(onClick = onOpenOverlayPerm, shape = ControlShape) {
                                Text("去开启", fontSize = 12.sp)
                            }
                        }
                    }

                    SectionCard(title = "② 选择触控通道（推荐免 Root）") {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                StatusDot(
                                    ok = state.privStatus.shizukuGranted,
                                    text = "Shizuku（免 Root 主力推荐）",
                                )
                                Text(
                                    text = "低延迟、稳定支持 1.5s 大招长按，且可一键免录屏弹窗。",
                                    color = UiColors.TextSecondary,
                                    fontSize = 11.sp,
                                )
                            }
                            OutlinedButton(
                                onClick = {
                                    onSelectInputBackend(InputBackendType.SHIZUKU_INJECT)
                                    onRequestShizukuOrOpen()
                                },
                                shape = ControlShape,
                            ) {
                                Text(if (state.privStatus.shizukuGranted) "已就绪" else "配置", fontSize = 12.sp)
                            }
                        }
                        if (state.privStatus.shizukuGranted) {
                            OutlinedButton(
                                onClick = onGrantAppOpsViaShizuku,
                                shape = ControlShape,
                                border = BorderStroke(1.dp, UiColors.Accent),
                                modifier = Modifier.fillMaxWidth(),
                            ) {
                                Text("一键开启免录屏弹窗授权", color = UiColors.Accent, fontSize = 12.sp)
                            }
                        }

                        HorizontalDivider(color = UiColors.Border)

                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                StatusDot(
                                    ok = state.privStatus.accessibilityEnabled,
                                    text = "无障碍服务（免调试兜底）",
                                )
                                Text(
                                    text = "无需无线调试，适合模拟器/平板轻度体验（Android 13+ 需在应用信息中允许受限设置）。",
                                    color = UiColors.TextSecondary,
                                    fontSize = 11.sp,
                                )
                            }
                            OutlinedButton(
                                onClick = {
                                    onSelectInputBackend(InputBackendType.ACCESSIBILITY_GESTURE)
                                    onOpenAccessibilitySettings()
                                },
                                shape = ControlShape,
                            ) {
                                Text(if (state.privStatus.accessibilityEnabled) "已开启" else "去开启", fontSize = 12.sp)
                            }
                        }

                        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                            TextButton(onClick = onRefreshPerms) {
                                Text("刷新状态", color = UiColors.Accent, fontSize = 12.sp)
                            }
                        }
                    }

                    CollapsibleSectionCard(
                        title = "已 Root 进阶选项（可选）",
                        expanded = rootFoldExpanded,
                        onToggle = { rootFoldExpanded = !rootFoldExpanded },
                        summaryText = if (state.privStatus.hasRoot) "检测到 Root" else "非 Root 无需展开",
                    ) {
                        Text(
                            text = "重度搓玻璃手操若遇到物理手指与辅助点击并发断触，可在此切换为「Root 零断触代理」。",
                            color = UiColors.TextSecondary,
                            fontSize = 11.sp,
                        )
                        OutlinedButton(
                            onClick = {
                                onSelectInputBackend(InputBackendType.ROOT_TOUCH_MIXER)
                            },
                            shape = ControlShape,
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Text("切换为 Root 零断触代理", fontSize = 12.sp)
                        }
                    }
                }

                2 -> {
                    SectionCard(
                        title = "准备视觉检测模型",
                        rightText = if (state.modelReady) "已就绪" else "待拉取",
                    ) {
                        val hwHint = if (state.isMediaTekSoc) {
                            "天玑 NPU 使用配套的 .tflite 模型。可从下方本地导入，再在设置中测速。"
                        } else if (state.isQualcommSoc && state.qnnIncluded) {
                            "检测到高通骁龙设备（${BuildConfig.RUNTIME_FLAVOR} 版）：已为你标星推荐 QNN W8A16 量化模型。"
                        } else {
                            "当前为通用/标准运行环境（${BuildConfig.RUNTIME_FLAVOR} 版）：已为你标星推荐 FP16 半精度模型。"
                        }
                        Text(hwHint, color = UiColors.Accent, fontSize = 12.sp)

                        if (state.modelStatusMessage != null) {
                            Text(
                                text = state.modelStatusMessage,
                                color = if (state.modelStatusIsError) UiColors.Danger else UiColors.Ok,
                                fontSize = 11.sp,
                            )
                        }

                        val modelActionsBusy = state.modelBusy || state.runtime.serviceRunning || state.benchmarkRunning
                        ModelDownloadCardContent(
                            manifestModels = state.manifestModels,
                            recommendedId = recommendedModel?.id,
                            selectedMirror = state.selectedMirror,
                            busy = modelActionsBusy,
                            downloadingId = state.downloadingModelId,
                            progress = state.downloadProgress,
                            onSelectMirror = onSelectMirror,
                            onDownload = onDownloadModel,
                            onPickLocalModel = onPickLocalModel,
                            onCancel = onCancelDownload,
                        )

                        HorizontalDivider(color = UiColors.Border)
                        OutlinedButton(
                            onClick = onPickLocalModel,
                            enabled = !modelActionsBusy,
                            shape = ControlShape,
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Text("已有离线文件？从本地导入 (.onnx / .tflite / MaaEnd APK)", fontSize = 12.sp)
                        }
                    }
                }

                else -> {
                    SectionCard(title = "最后一步：进游戏后对齐按键坐标") {
                        val steps = listOf(
                            "1. 在控制台点击「启动悬浮控制窗」并允许录屏。",
                            "2. 切回游戏并进入任意战斗界面，让闪避 / 连携 / 1~4 号位战技按钮显示出来。",
                            "3. 展开左上角悬浮条，点击「校准」，把黄色圆点拖动对齐到各核心按键中心后点击「保存」。",
                            "4. 以后同一分辨率只需校准一次，后续启动即可直接开打！",
                        )
                        steps.forEach { line ->
                            Column(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(ControlShape)
                                    .background(UiColors.CardSubtle)
                                    .border(1.dp, UiColors.Border, ControlShape)
                                    .padding(10.dp),
                            ) {
                                Text(line, color = UiColors.TextPrimary, fontSize = 12.sp, lineHeight = 18.sp)
                            }
                        }
                    }
                    Spacer(Modifier.height(4.dp))
                }
            }
        }

        // Bottom wizard navigation bar
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            if (step > 0) {
                OutlinedButton(
                    onClick = { step -= 1 },
                    shape = ControlShape,
                    modifier = Modifier.weight(1f),
                ) {
                    Text("上一步", fontSize = 13.sp)
                }
            }
            if (step < 3) {
                Button(
                    onClick = { step += 1 },
                    enabled = step != 0 || legalChecked,
                    shape = ControlShape,
                    colors = ButtonDefaults.buttonColors(
                        containerColor = UiColors.Accent,
                        contentColor = UiColors.TextOnAccent,
                    ),
                    modifier = Modifier.weight(1.6f),
                ) {
                    Text("下一步", fontWeight = FontWeight.Bold, fontSize = 14.sp)
                }
            } else {
                Button(
                    onClick = { onComplete(legalChecked) },
                    shape = ControlShape,
                    colors = ButtonDefaults.buttonColors(
                        containerColor = UiColors.Accent,
                        contentColor = UiColors.TextOnAccent,
                    ),
                    modifier = Modifier.weight(1.6f),
                ) {
                    Text("进入控制台", fontWeight = FontWeight.Bold, fontSize = 14.sp)
                }
            }
        }
    }
}
