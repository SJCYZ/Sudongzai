package com.endfield.combatassist.ui.screen

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.RadioButton
import androidx.compose.material3.RadioButtonDefaults
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.endfield.combatassist.BuildConfig
import com.endfield.combatassist.data.DownloadMirror
import com.endfield.combatassist.data.InstalledModelEntry
import com.endfield.combatassist.data.ModelCatalogAdvisor
import com.endfield.combatassist.data.RemoteModelEntry
import com.endfield.combatassist.model.AppConfig
import com.endfield.combatassist.model.InputBackendType
import com.endfield.combatassist.observability.ErrorFixAction
import com.endfield.combatassist.observability.ErrorUiMapper
import com.endfield.combatassist.ui.MainUiState
import com.endfield.combatassist.ui.component.BenchmarkSection
import com.endfield.combatassist.ui.component.ErrorBannerCard
import com.endfield.combatassist.ui.component.InferenceBackendGrid
import com.endfield.combatassist.ui.component.ModelDownloadCardContent
import com.endfield.combatassist.ui.theme.CollapsibleSectionCard
import com.endfield.combatassist.ui.theme.ControlShape
import com.endfield.combatassist.ui.theme.OptionChip
import com.endfield.combatassist.ui.theme.ResponsivePaneLayout
import com.endfield.combatassist.ui.theme.SectionCard
import com.endfield.combatassist.ui.theme.StatusDot
import com.endfield.combatassist.ui.theme.SwitchRow
import com.endfield.combatassist.ui.theme.UiColors
import kotlin.math.roundToInt

/**
 * Tab 2: 设置 — Non-root-first permissions & touch, model catalog/download/inference,
 * diagnostics (.log export), onboarding replay, and license info.
 */
@Composable
fun SettingsScreen(
    state: MainUiState,
    isWideOrLandscape: Boolean,
    isTabletAspect: Boolean,
    onUpdateConfig: ((AppConfig) -> AppConfig) -> Unit,
    onSelectInputBackend: (InputBackendType) -> Unit,
    onOpenOverlayPerm: () -> Unit,
    onRequestShizukuOrOpen: () -> Unit,
    onGrantAppOpsViaShizuku: () -> Unit,
    onOpenAccessibilitySettings: () -> Unit,
    onGrantAppOpsViaRoot: () -> Unit,
    onRefreshPerms: () -> Unit,
    onOpenTouchTest: () -> Unit,
    onPickLocalModel: () -> Unit,
    onSelectMirror: (DownloadMirror) -> Unit,
    onDownloadModel: (RemoteModelEntry) -> Unit,
    onCancelDownload: () -> Unit,
    onSelectInstalledModel: (InstalledModelEntry) -> Unit,
    onDeleteInstalledModel: (InstalledModelEntry) -> Unit,
    onRunBenchmark: () -> Unit,
    onExportLogsZip: () -> Unit,
    onClearLogs: () -> Unit,
    onReopenOnboarding: () -> Unit,
    onOpenLegal: () -> Unit,
    onFixAction: (ErrorFixAction) -> Unit,
) {
    val cfg = state.config
    val priv = state.privStatus
    var downloadExpanded by rememberSaveable { mutableStateOf(!state.modelReady) }
    var rootAdvancedExpanded by rememberSaveable {
        mutableStateOf(cfg.input.backend == InputBackendType.ROOT_TOUCH_MIXER || priv.hasRoot)
    }
    var debugExpanded by rememberSaveable { mutableStateOf(state.hasErrorLogs) }

    val sliderColors = SliderDefaults.colors(
        thumbColor = UiColors.Accent,
        activeTrackColor = UiColors.Accent,
        inactiveTrackColor = UiColors.BorderStrong,
    )

    val recommendedModel = ModelCatalogAdvisor.recommendEntry(
        manifest = state.manifestModels,
        isQualcommSoc = state.isQualcommSoc,
        isMediaTekSoc = state.isMediaTekSoc,
        qnnIncluded = state.qnnIncluded,
        isTabletAspect = isTabletAspect,
    )

    ResponsivePaneLayout(
        isWideOrLandscape = isWideOrLandscape,
        leftContent = {
            // 1. Non-Root-First Permissions
            SectionCard(title = "基础权限与免 Root 通道") {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    StatusDot(
                        ok = state.hasOverlayPerm,
                        text = "悬浮窗权限：${if (state.hasOverlayPerm) "已允许" else "未允许"}",
                        modifier = Modifier.weight(1f),
                    )
                    OutlinedButton(onClick = onOpenOverlayPerm, shape = ControlShape) {
                        Text("去开启", fontSize = 12.sp)
                    }
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    val shizukuText = when {
                        priv.shizukuGranted -> "Shizuku：已就绪（免 Root 推荐）"
                        priv.shizukuRunning -> "Shizuku：已运行（待授权）"
                        priv.shizukuInstalled -> "Shizuku：已安装（未启动服务）"
                        else -> "Shizuku：未安装（点击前往官网）"
                    }
                    StatusDot(ok = priv.shizukuGranted, text = shizukuText, modifier = Modifier.weight(1f))
                    OutlinedButton(onClick = onRequestShizukuOrOpen, shape = ControlShape) {
                        Text(
                            text = when {
                                priv.shizukuGranted -> "已授权"
                                priv.shizukuRunning -> "立即授权"
                                priv.shizukuInstalled -> "打开"
                                else -> "获取"
                            },
                            fontSize = 12.sp,
                        )
                    }
                }

                if (priv.shizukuGranted) {
                    OutlinedButton(
                        onClick = onGrantAppOpsViaShizuku,
                        shape = ControlShape,
                        border = BorderStroke(1.dp, UiColors.Accent),
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Text("Shizuku 一键免录屏弹窗授权 (appops)", color = UiColors.Accent, fontSize = 12.sp)
                    }
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    StatusDot(
                        ok = priv.accessibilityEnabled,
                        text = "无障碍服务（免调试兜底）：${if (priv.accessibilityEnabled) "已开启" else "未开启"}",
                        modifier = Modifier.weight(1f),
                    )
                    OutlinedButton(onClick = onOpenAccessibilitySettings, shape = ControlShape) {
                        Text("去开启", fontSize = 12.sp)
                    }
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.End,
                ) {
                    TextButton(onClick = onRefreshPerms) {
                        Text("刷新权限状态", color = UiColors.TextSecondary, fontSize = 12.sp)
                    }
                }
            }

            // 2. Touch Backend Selector (Non-root primary)
            SectionCard(title = "触控注入方案") {
                val primaryBackends = listOf(
                    InputBackendType.SHIZUKU_INJECT,
                    InputBackendType.ACCESSIBILITY_GESTURE,
                    InputBackendType.VISUAL_ONLY,
                )
                primaryBackends.forEach { b ->
                    TouchBackendRow(
                        backend = b,
                        selected = cfg.input.backend == b,
                        onSelect = { onSelectInputBackend(b) },
                    )
                }
            }

            // 3. Collapsible Root Advanced & Multi-Touch Pad
            CollapsibleSectionCard(
                title = "进阶触控与多指测试（Root 可选）",
                expanded = rootAdvancedExpanded,
                onToggle = { rootAdvancedExpanded = !rootAdvancedExpanded },
                summaryText = if (priv.hasRoot) "已检测 Root" else "非 Root 可忽略",
            ) {
                StatusDot(
                    ok = priv.hasRoot,
                    text = "Root 状态：${if (priv.hasRoot) "已获取" else "未获取（普通用户无需 Root）"}",
                )
                TouchBackendRow(
                    backend = InputBackendType.ROOT_TOUCH_MIXER,
                    selected = cfg.input.backend == InputBackendType.ROOT_TOUCH_MIXER,
                    onSelect = { onSelectInputBackend(InputBackendType.ROOT_TOUCH_MIXER) },
                )
                if (priv.hasRoot) {
                    OutlinedButton(
                        onClick = onGrantAppOpsViaRoot,
                        shape = ControlShape,
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Text("Root 一键免录屏弹窗授权", fontSize = 12.sp)
                    }
                }
                HorizontalDivider(color = UiColors.Border)
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(ControlShape)
                        .background(UiColors.CardSubtle)
                        .border(1.dp, UiColors.Border, ControlShape)
                        .clickable { onOpenTouchTest() }
                        .padding(horizontal = 12.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text("多指零断触测试画板", color = UiColors.TextPrimary, fontSize = 13.sp, fontWeight = FontWeight.Medium)
                        Text("验证手动滑动与辅助点击并发是否触发 ACTION_CANCEL", color = UiColors.TextSecondary, fontSize = 11.sp)
                    }
                    Icon(
                        imageVector = Icons.AutoMirrored.Filled.KeyboardArrowRight,
                        contentDescription = null,
                        tint = UiColors.Accent,
                    )
                }
            }

            // 4. Onboarding replay & Legal
            SectionCard(
                title = "引导与关于",
                rightText = "v${BuildConfig.VERSION_NAME} · ${BuildConfig.RUNTIME_FLAVOR}",
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(ControlShape)
                        .background(UiColors.CardSubtle)
                        .border(1.dp, UiColors.Border, ControlShape)
                        .clickable { onReopenOnboarding() }
                        .padding(horizontal = 12.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text("重新查看新手引导向导", color = UiColors.TextPrimary, fontSize = 13.sp)
                        Text("快速回顾权限、模型拉取与进游戏校准步骤", color = UiColors.TextSecondary, fontSize = 11.sp)
                    }
                    Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, contentDescription = null, tint = UiColors.TextSecondary)
                }
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(ControlShape)
                        .background(UiColors.CardSubtle)
                        .border(1.dp, UiColors.Border, ControlShape)
                        .clickable { onOpenLegal() }
                        .padding(horizontal = 12.dp, vertical = 11.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Text(
                        text = "应用许可与致谢",
                        color = UiColors.TextPrimary,
                        fontSize = 13.sp,
                        modifier = Modifier.weight(1f),
                    )
                    Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, contentDescription = null, tint = UiColors.TextSecondary)
                }
            }
        },
        rightContent = {
            // 5. Model Catalog, In-App Downloader & Inference Engine (Single Source of Truth)
            SectionCard(title = "模型与推理引擎") {
                val activeEntry = state.activeInstalledModel
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(ControlShape)
                        .background(UiColors.CardSubtle)
                        .border(1.dp, UiColors.Border, ControlShape)
                        .padding(10.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    Text(
                        text = if (activeEntry != null && state.modelReady) {
                            "当前模型：${activeEntry.displayName}"
                        } else {
                            "未准备视觉模型（支持下方一键在线拉取或本地导入）"
                        },
                        color = if (state.modelReady) UiColors.Ok else UiColors.Accent,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Medium,
                    )
                    if (activeEntry != null && state.modelReady) {
                        Text(
                            text = "${activeEntry.variant.label} · ${activeEntry.inputW}×${activeEntry.inputH} · ${activeEntry.sizeBytes / (1024 * 1024)} MiB · ${activeEntry.sha256.take(10)}",
                            color = UiColors.TextSecondary,
                            fontSize = 10.sp,
                            fontFamily = FontFamily.Monospace,
                        )
                    }
                    if (state.modelStatusMessage != null) {
                        Text(
                            text = state.modelStatusMessage,
                            color = if (state.modelStatusIsError) UiColors.Danger else UiColors.TextSecondary,
                            fontSize = 11.sp,
                        )
                    }
                }

                if (state.backendMismatchWarning != null) {
                    ErrorBannerCard(
                        presentation = ErrorUiMapper.map(state.backendMismatchWarning),
                        onAction = onFixAction,
                    )
                }

                val canManageModels = !state.modelBusy && !state.benchmarkRunning && !state.runtime.serviceRunning
                if (state.installedModels.size > 1 || (state.installedModels.isNotEmpty() && !state.modelReady)) {
                    Text("本地已共存变体（点击切换）", color = UiColors.TextSecondary, fontSize = 11.sp)
                    state.installedModels.forEach { entry ->
                        val isActive = entry.filePath == state.activeModelPath
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(ControlShape)
                                .background(if (isActive) UiColors.AccentDim else UiColors.CardSubtle)
                                .border(1.dp, if (isActive) UiColors.Accent else UiColors.Border, ControlShape)
                                .clickable(enabled = !isActive && canManageModels) { onSelectInstalledModel(entry) }
                                .padding(horizontal = 10.dp, vertical = 7.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween,
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = if (isActive) "● ${entry.displayName}" else entry.displayName,
                                    color = if (isActive) UiColors.Accent else UiColors.TextPrimary,
                                    fontSize = 11.sp,
                                )
                                Text(
                                    text = "${entry.variant.label} · ${entry.sizeBytes / (1024 * 1024)} MiB",
                                    color = UiColors.TextMuted,
                                    fontSize = 10.sp,
                                )
                            }
                            if (!isActive) {
                                TextButton(
                                    enabled = canManageModels,
                                    onClick = { onDeleteInstalledModel(entry) },
                                ) {
                                    Text(
                                        text = "删除",
                                        color = if (canManageModels) UiColors.Danger else UiColors.TextMuted,
                                        fontSize = 11.sp,
                                    )
                                }
                            }
                        }
                    }
                }

                CollapsibleSectionCard(
                    title = "在线一键拉取官方模型",
                    expanded = downloadExpanded,
                    onToggle = { downloadExpanded = !downloadExpanded },
                    summaryText = recommendedModel?.variant?.label ?: "${state.manifestModels.size} 个官方变体",
                ) {
                    ModelDownloadCardContent(
                        manifestModels = state.manifestModels,
                        recommendedId = recommendedModel?.id,
                        selectedMirror = state.selectedMirror,
                        busy = state.modelBusy || state.runtime.serviceRunning || state.benchmarkRunning,
                        downloadingId = state.downloadingModelId,
                        progress = state.downloadProgress,
                        onSelectMirror = onSelectMirror,
                        onDownload = onDownloadModel,
                        onPickLocalModel = onPickLocalModel,
                        onCancel = onCancelDownload,
                    )
                }

                OutlinedButton(
                    onClick = onPickLocalModel,
                    enabled = !state.modelBusy && !state.runtime.serviceRunning && !state.benchmarkRunning,
                    shape = ControlShape,
                    border = BorderStroke(1.dp, UiColors.Accent),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text("本地离线导入 (.onnx / .tflite / MaaEnd APK / pi.zip)", color = UiColors.Accent, fontSize = 12.sp)
                }

                HorizontalDivider(color = UiColors.Border)

                InferenceBackendGrid(
                    selected = cfg.inference.backend,
                    qnnIncluded = state.qnnIncluded,
                    onSelect = { ib -> onUpdateConfig { it.copy(inference = it.inference.copy(backend = ib)) } },
                )

                if (state.qnnIncluded) {
                    SwitchRow("启用 QNN HTP 编译缓存（加速二次冷启动）", cfg.inference.enableQnnContextCache) { v ->
                        onUpdateConfig { it.copy(inference = it.inference.copy(enableQnnContextCache = v)) }
                    }
                }

                BenchmarkSection(
                    modelOk = state.modelReady,
                    canBenchmark = !state.runtime.serviceRunning && !state.modelBusy,
                    selectedBackend = cfg.inference.backend,
                    benchmarkRunning = state.benchmarkRunning,
                    benchmarkResults = state.benchmarkResults,
                    onRunBenchmark = onRunBenchmark,
                    onSelectBackend = { ib -> onUpdateConfig { it.copy(inference = it.inference.copy(backend = ib)) } },
                )
            }

            // 6. Collapsible Advanced Debug & Diagnostics (.log export)
            CollapsibleSectionCard(
                title = "高级参数与诊断日志",
                expanded = debugExpanded,
                onToggle = { debugExpanded = !debugExpanded },
                summaryText = if (cfg.inference.combatFps <= 0) "帧率无限 · 阈值 ${"%.2f".format(cfg.inference.confThreshold)}" else "${cfg.inference.combatFps} FPS · 阈值 ${"%.2f".format(cfg.inference.confThreshold)}",
            ) {
                var fpsDraft by remember(cfg.inference.combatFps) {
                    mutableFloatStateOf(
                        if (cfg.inference.combatFps <= 0 || cfg.inference.combatFps > 120) 121f
                        else cfg.inference.combatFps.coerceAtLeast(15).toFloat(),
                    )
                }
                val fpsPreview = fpsDraft.roundToInt()
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = if (fpsPreview >= 121) "战斗识别帧率上限：无限" else "战斗识别帧率上限：$fpsPreview FPS",
                        color = UiColors.TextSecondary,
                        fontSize = 12.sp,
                    )
                    OptionChip(
                        text = "无限",
                        selected = fpsPreview >= 121,
                        onClick = {
                            val next = if (cfg.inference.combatFps <= 0) 45 else 0
                            fpsDraft = if (next <= 0) 121f else next.toFloat()
                            onUpdateConfig {
                                it.copy(inference = it.inference.copy(combatFps = next))
                            }
                        },
                    )
                }
                Slider(
                    value = fpsDraft,
                    onValueChange = { fpsDraft = it },
                    onValueChangeFinished = {
                        val v = fpsDraft.roundToInt()
                        onUpdateConfig { it.copy(inference = it.inference.copy(combatFps = if (v >= 121) 0 else v)) }
                    },
                    valueRange = 15f..121f,
                    steps = 105,
                    colors = sliderColors,
                )

                var confDraft by remember(cfg.inference.confThreshold) {
                    mutableFloatStateOf(cfg.inference.confThreshold.coerceIn(0.2f, 0.65f))
                }
                Text(
                    text = "检测置信度阈值：${"%.2f".format(confDraft)}",
                    color = UiColors.TextSecondary,
                    fontSize = 12.sp,
                )
                Slider(
                    value = confDraft,
                    onValueChange = { confDraft = it },
                    onValueChangeFinished = {
                        onUpdateConfig { it.copy(inference = it.inference.copy(confThreshold = confDraft)) }
                    },
                    valueRange = 0.2f..0.65f,
                    colors = sliderColors,
                )

                SwitchRow("显示调试识别框", cfg.debug.showDebugBoxes) { v ->
                    onUpdateConfig { it.copy(debug = it.debug.copy(showDebugBoxes = v)) }
                }
                SwitchRow("强制保持战斗高频模式（调试用）", cfg.debug.forceCombatActive) { v ->
                    onUpdateConfig { it.copy(debug = it.debug.copy(forceCombatActive = v)) }
                }
                SwitchRow("记录 DEBUG 级运行日志", cfg.debug.verboseLogging) { v ->
                    onUpdateConfig { it.copy(debug = it.debug.copy(verboseLogging = v)) }
                }

                HorizontalDivider(color = UiColors.Border)
                Text("运行诊断日志（.log 自动轮转，导出时自动脱敏）", color = UiColors.TextSecondary, fontSize = 12.sp)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(
                        onClick = onExportLogsZip,
                        shape = ControlShape,
                        border = BorderStroke(1.dp, UiColors.Accent),
                    ) {
                        Text("一键导出日志 (.zip)", color = UiColors.Accent, fontSize = 12.sp)
                    }
                    OutlinedButton(onClick = onClearLogs, shape = ControlShape) {
                        Text("清空日志", fontSize = 12.sp)
                    }
                }
                if (state.recentLogsPreview.isNotBlank()) {
                    Text(
                        text = state.recentLogsPreview.takeLast(900),
                        color = UiColors.TextMuted,
                        fontSize = 10.sp,
                        fontFamily = FontFamily.Monospace,
                        lineHeight = 14.sp,
                    )
                }
            }
        },
    )
}

@Composable
private fun TouchBackendRow(
    backend: InputBackendType,
    selected: Boolean,
    onSelect: () -> Unit,
) {
    val desc = when (backend) {
        InputBackendType.SHIZUKU_INJECT -> "免 Root 主力推荐：通过 Shizuku 注入系统触控，适合模拟器、平板及绝大多数免 Root 机型"
        InputBackendType.ACCESSIBILITY_GESTURE -> "零调试兜底：通过无障碍手势点击，适合模拟器/轻度体验（1.5s 长按与重度手操推荐 Shizuku/Root）"
        InputBackendType.ROOT_TOUCH_MIXER -> "进阶增强（需 Root）：内核级 16 槽位混流，解决重度搓玻璃手操并发断触"
        InputBackendType.VISUAL_ONLY -> "仅显示画面识别框与状态，不执行任何真实点击"
    }
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(ControlShape)
            .background(if (selected) UiColors.AccentDim else UiColors.CardSubtle)
            .border(1.dp, if (selected) UiColors.Accent else UiColors.Border, ControlShape)
            .clickable { onSelect() }
            .padding(10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        RadioButton(
            selected = selected,
            onClick = onSelect,
            colors = RadioButtonDefaults.colors(
                selectedColor = UiColors.Accent,
                unselectedColor = UiColors.TextMuted,
            ),
        )
        Column(modifier = Modifier.padding(start = 6.dp)) {
            Text(backend.label, color = UiColors.TextPrimary, fontSize = 13.sp, fontWeight = FontWeight.Medium)
            Text(desc, color = UiColors.TextSecondary, fontSize = 11.sp, lineHeight = 15.sp)
        }
    }
}
