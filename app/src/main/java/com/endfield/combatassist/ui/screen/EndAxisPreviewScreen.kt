package com.endfield.combatassist.ui.screen

import android.content.ClipData
import android.content.ClipboardManager
import android.widget.Toast
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.displayCutoutPadding
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.endfield.combatassist.engine.EndAxisTimeline
import com.endfield.combatassist.model.AppConfig
import com.endfield.combatassist.model.EndAxisConfig
import com.endfield.combatassist.model.EndAxisPresetSlot
import com.endfield.combatassist.ui.theme.ControlShape
import com.endfield.combatassist.ui.theme.MetricItem
import com.endfield.combatassist.ui.theme.OptionChip
import com.endfield.combatassist.ui.theme.ResponsivePaneLayout
import com.endfield.combatassist.ui.theme.SectionCard
import com.endfield.combatassist.ui.theme.SwitchRow
import com.endfield.combatassist.ui.theme.UiColors
import java.util.Locale
import java.util.UUID

/**
 * Secondary screen for inspecting EndAxis preset slots & share-code timelines:
 * - Slot switcher strip, rename/copy/apply/delete operations
 * - Scenario switcher, 1~4 operator visual swimlane timeline, and chronological action schedule
 */
@Composable
fun EndAxisPreviewScreen(
    endAxis: EndAxisConfig,
    initialSlotId: String?,
    initialDraftCode: String?,
    isWideOrLandscape: Boolean,
    onUpdateConfig: ((AppConfig) -> AppConfig) -> Unit,
    onBack: () -> Unit,
) {
    val context = LocalContext.current
    val blockFramesMap = remember(context) { EndAxisTimeline.loadBlockFramesFromAssets(context) }

    var selectedSlotId by rememberSaveable(initialSlotId) { mutableStateOf(initialSlotId) }
    val selectedSlot: EndAxisPresetSlot? = selectedSlotId?.let { id ->
        endAxis.savedSlots.firstOrNull { it.id == id }
    }
    val draftCodeTrimmed = initialDraftCode?.trim().orEmpty()
    val effectiveCode = selectedSlot?.shareCode ?: draftCodeTrimmed.ifEmpty { endAxis.shareCode }
    val isSlotActive = selectedSlot != null && selectedSlot.id == endAxis.activeSlotId

    val inspection = remember(effectiveCode, blockFramesMap) {
        EndAxisTimeline.inspect(effectiveCode, blockFramesMap)
    }

    var selectedScenarioIdx by rememberSaveable(effectiveCode) { mutableIntStateOf(0) }
    val safeScenarioIdx = if (inspection.scenarios.isEmpty()) {
        0
    } else {
        selectedScenarioIdx.coerceIn(0, inspection.scenarios.lastIndex)
    }
    val activeScenario = inspection.scenarios.getOrNull(safeScenarioIdx)

    var showRenameDialog by remember { mutableStateOf(false) }
    var renameDraft by remember { mutableStateOf("") }
    var showSaveDraftDialog by remember { mutableStateOf(false) }
    var saveDraftName by remember { mutableStateOf("") }
    var showDeleteConfirm by remember { mutableStateOf(false) }

    if (showRenameDialog && selectedSlot != null) {
        AlertDialog(
            onDismissRequest = { showRenameDialog = false },
            containerColor = UiColors.CardBg,
            title = { Text("重命名排轴槽位", color = UiColors.TextPrimary, fontSize = 16.sp, fontWeight = FontWeight.SemiBold) },
            text = {
                OutlinedTextField(
                    value = renameDraft,
                    onValueChange = { renameDraft = it.take(EndAxisConfig.MAX_SLOT_NAME_CHARS) },
                    label = { Text("槽位名称") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        val id = selectedSlot.id
                        val name = renameDraft
                        onUpdateConfig { it.copy(endAxis = it.endAxis.renameSlot(id, name)) }
                        showRenameDialog = false
                        Toast.makeText(context, "已重命名槽位", Toast.LENGTH_SHORT).show()
                    },
                ) {
                    Text("确定", color = UiColors.Accent)
                }
            },
            dismissButton = {
                TextButton(onClick = { showRenameDialog = false }) {
                    Text("取消", color = UiColors.TextSecondary)
                }
            },
        )
    }

    if (showSaveDraftDialog) {
        AlertDialog(
            onDismissRequest = { showSaveDraftDialog = false },
            containerColor = UiColors.CardBg,
            title = { Text("保存为新排轴槽位", color = UiColors.TextPrimary, fontSize = 16.sp, fontWeight = FontWeight.SemiBold) },
            text = {
                OutlinedTextField(
                    value = saveDraftName,
                    onValueChange = { saveDraftName = it.take(EndAxisConfig.MAX_SLOT_NAME_CHARS) },
                    label = { Text("槽位名称（留空自动命名）") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        if (endAxis.savedSlots.size >= EndAxisConfig.MAX_SAVED_SLOTS) {
                            Toast.makeText(context, "最多保存 ${EndAxisConfig.MAX_SAVED_SLOTS} 个槽位", Toast.LENGTH_SHORT).show()
                        } else if (inspection.ok) {
                            val newId = UUID.randomUUID().toString()
                            val chosenName = saveDraftName.trim().ifEmpty { inspection.suggestedName.orEmpty() }
                            onUpdateConfig {
                                it.copy(
                                    endAxis = it.endAxis.saveAsNewSlot(
                                        id = newId,
                                        rawName = chosenName,
                                        rawShareCode = effectiveCode,
                                        skipComboCooldown = it.endAxis.skipComboCooldown,
                                        scenarioCount = inspection.scenarios.size,
                                    ),
                                )
                            }
                            selectedSlotId = newId
                            Toast.makeText(context, "已保存并应用新槽位", Toast.LENGTH_SHORT).show()
                        }
                        showSaveDraftDialog = false
                    },
                ) {
                    Text("保存", color = UiColors.Accent)
                }
            },
            dismissButton = {
                TextButton(onClick = { showSaveDraftDialog = false }) {
                    Text("取消", color = UiColors.TextSecondary)
                }
            },
        )
    }

    if (showDeleteConfirm && selectedSlot != null) {
        AlertDialog(
            onDismissRequest = { showDeleteConfirm = false },
            containerColor = UiColors.CardBg,
            title = { Text("删除排轴槽位", color = UiColors.TextPrimary, fontSize = 16.sp, fontWeight = FontWeight.SemiBold) },
            text = {
                Text(
                    text = "确定删除槽位「${selectedSlot.name}」吗？删除后无法恢复。",
                    color = UiColors.TextSecondary,
                    fontSize = 13.sp,
                )
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        val idToDelete = selectedSlot.id
                        val fallbackSlot = endAxis.savedSlots.firstOrNull { it.id != idToDelete }
                        onUpdateConfig { it.copy(endAxis = it.endAxis.deleteSlot(idToDelete)) }
                        showDeleteConfirm = false
                        if (fallbackSlot != null) {
                            selectedSlotId = fallbackSlot.id
                        } else {
                            onBack()
                        }
                    },
                ) {
                    Text("删除", color = UiColors.Danger)
                }
            },
            dismissButton = {
                TextButton(onClick = { showDeleteConfirm = false }) {
                    Text("取消", color = UiColors.TextSecondary)
                }
            },
        )
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(UiColors.BgMain)
            .statusBarsPadding()
            .navigationBarsPadding()
            .displayCutoutPadding(),
    ) {
        // Top App Bar
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .background(UiColors.BgCard)
                .padding(horizontal = 4.dp, vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            IconButton(onClick = onBack) {
                Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "返回", tint = UiColors.TextPrimary)
            }
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = selectedSlot?.name ?: "排轴时间轴详情",
                    color = UiColors.TextPrimary,
                    fontSize = 15.sp,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    text = when {
                        isSlotActive -> "当前生效槽位"
                        selectedSlot != null -> "已保存槽位（未激活）"
                        else -> "当前未保存草稿"
                    },
                    color = if (isSlotActive) UiColors.Accent else UiColors.TextMuted,
                    fontSize = 11.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            if (selectedSlot != null && !isSlotActive) {
                Button(
                    onClick = {
                        onUpdateConfig { it.copy(endAxis = it.endAxis.selectSlot(selectedSlot.id)) }
                        Toast.makeText(context, "已切换至：${selectedSlot.name}", Toast.LENGTH_SHORT).show()
                    },
                    shape = ControlShape,
                    colors = ButtonDefaults.buttonColors(
                        containerColor = UiColors.Accent,
                        contentColor = UiColors.TextOnAccent,
                    ),
                    modifier = Modifier.padding(end = 8.dp),
                ) {
                    Text("应用此槽位", fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                }
            } else if (selectedSlot == null && inspection.ok) {
                Button(
                    onClick = {
                        saveDraftName = inspection.suggestedName.orEmpty()
                        showSaveDraftDialog = true
                    },
                    shape = ControlShape,
                    colors = ButtonDefaults.buttonColors(
                        containerColor = UiColors.Accent,
                        contentColor = UiColors.TextOnAccent,
                    ),
                    modifier = Modifier.padding(end = 8.dp),
                ) {
                    Text("存为槽位", fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                }
            }
        }
        HorizontalDivider(color = UiColors.Border)

        // Horizontal slot comparison switcher strip
        if (endAxis.savedSlots.isNotEmpty()) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(UiColors.BgBar)
                    .horizontalScroll(rememberScrollState())
                    .padding(horizontal = 12.dp, vertical = 8.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                if (draftCodeTrimmed.isNotEmpty() && initialSlotId == null) {
                    OptionChip(
                        text = "当前草稿",
                        selected = selectedSlotId == null,
                        onClick = { selectedSlotId = null },
                    )
                }
                endAxis.savedSlots.forEach { slot ->
                    val activeMark = if (slot.id == endAxis.activeSlotId) "● " else ""
                    OptionChip(
                        text = "$activeMark${slot.name}",
                        selected = selectedSlotId == slot.id,
                        onClick = { selectedSlotId = slot.id },
                    )
                }
            }
            HorizontalDivider(color = UiColors.Border)
        }

        Box(modifier = Modifier.weight(1f)) {
            ResponsivePaneLayout(
                isWideOrLandscape = isWideOrLandscape,
                leftContent = {
                    SectionCard(
                        title = "槽位配置与操作",
                        rightText = if (inspection.ok) inspection.sourceKind else "解析失败",
                    ) {
                        if (selectedSlot != null) {
                            SwitchRow(
                                label = "此槽位忽略干员连携冷却",
                                checked = selectedSlot.skipComboCooldown,
                            ) { v ->
                                onUpdateConfig {
                                    it.copy(endAxis = it.endAxis.updateSlot(slotId = selectedSlot.id, skipComboCooldown = v))
                                }
                            }
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                OutlinedButton(
                                    onClick = {
                                        renameDraft = selectedSlot.name
                                        showRenameDialog = true
                                    },
                                    shape = ControlShape,
                                    border = BorderStroke(1.dp, UiColors.BorderStrong),
                                    modifier = Modifier.weight(1f),
                                ) {
                                    Text("重命名", color = UiColors.TextPrimary, fontSize = 12.sp)
                                }
                                OutlinedButton(
                                    onClick = {
                                        val cm = context.getSystemService(ClipboardManager::class.java)
                                        cm?.setPrimaryClip(ClipData.newPlainText("EndAxis ShareCode", selectedSlot.shareCode))
                                        Toast.makeText(context, "已复制分享码", Toast.LENGTH_SHORT).show()
                                    },
                                    shape = ControlShape,
                                    border = BorderStroke(1.dp, UiColors.BorderStrong),
                                    modifier = Modifier.weight(1f),
                                ) {
                                    Text("复制分享码", color = UiColors.TextPrimary, fontSize = 12.sp)
                                }
                                OutlinedButton(
                                    onClick = { showDeleteConfirm = true },
                                    shape = ControlShape,
                                    border = BorderStroke(1.dp, UiColors.Danger.copy(alpha = 0.6f)),
                                    modifier = Modifier.weight(1f),
                                ) {
                                    Text("删除", color = UiColors.Danger, fontSize = 12.sp)
                                }
                            }
                        } else if (effectiveCode.isNotBlank()) {
                            OutlinedButton(
                                onClick = {
                                    val cm = context.getSystemService(ClipboardManager::class.java)
                                    cm?.setPrimaryClip(ClipData.newPlainText("EndAxis ShareCode", effectiveCode))
                                    Toast.makeText(context, "已复制分享码", Toast.LENGTH_SHORT).show()
                                },
                                shape = ControlShape,
                                border = BorderStroke(1.dp, UiColors.BorderStrong),
                                modifier = Modifier.fillMaxWidth(),
                            ) {
                                Text("复制当前分享码", color = UiColors.TextPrimary, fontSize = 12.sp)
                            }
                        }

                        if (!inspection.ok) {
                            Column(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(ControlShape)
                                    .background(UiColors.DangerDim)
                                    .border(1.dp, UiColors.Danger, ControlShape)
                                    .padding(10.dp),
                                verticalArrangement = Arrangement.spacedBy(4.dp),
                            ) {
                                Text("排轴分享码无法解析", color = UiColors.Danger, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
                                Text(inspection.errorMessage ?: "未知格式错误", color = UiColors.TextPrimary, fontSize = 12.sp)
                            }
                        } else if (activeScenario != null) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                MetricItem(
                                    label = "可执行方案",
                                    value = "${inspection.scenarios.size} 套",
                                    modifier = Modifier.weight(1f),
                                )
                                MetricItem(
                                    label = "无大招兜底",
                                    value = if (inspection.hasUltimateFreeScenario) "已包含" else "无兜底",
                                    modifier = Modifier.weight(1f),
                                )
                            }
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                MetricItem(
                                    label = "当前循环时长",
                                    value = "${String.format(Locale.US, "%.1f", activeScenario.durationSec)} s",
                                    modifier = Modifier.weight(1f),
                                )
                                MetricItem(
                                    label = "编队与动作",
                                    value = "${activeScenario.requiredPartySize}人 · ${activeScenario.actions.size}动作",
                                    modifier = Modifier.weight(1f),
                                )
                            }

                            if (!inspection.hasUltimateFreeScenario) {
                                Text(
                                    text = "提示：该分享码所有方案均依赖终结技就绪，若实战全员大招冷却中将等待就绪后再启动循环。",
                                    color = UiColors.Accent,
                                    fontSize = 11.sp,
                                    lineHeight = 16.sp,
                                )
                            }
                            if (inspection.totalSkippedCasts > 0) {
                                Text(
                                    text = "注意：共有 ${inspection.totalSkippedCasts} 条动作因无法定位起始帧而被自动忽略。",
                                    color = UiColors.Danger,
                                    fontSize = 11.sp,
                                    lineHeight = 16.sp,
                                )
                            }
                        }
                    }

                    if (inspection.ok && inspection.scenarios.isNotEmpty() && activeScenario != null) {
                        SectionCard(
                            title = "方案列表与触发条件",
                            rightText = "${safeScenarioIdx + 1}/${inspection.scenarios.size}",
                        ) {
                            inspection.scenarios.forEachIndexed { idx, sc ->
                                val isSel = idx == safeScenarioIdx
                                val reqText = if (sc.requiredUltimates.isEmpty()) {
                                    "无终结技前置（自动兜底）"
                                } else {
                                    "需终结技就绪：${sc.requiredUltimates.joinToString("、") { "${it}号位" }}"
                                }
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .clip(ControlShape)
                                        .background(if (isSel) UiColors.AccentDim else UiColors.CardSubtle)
                                        .border(1.dp, if (isSel) UiColors.Accent else UiColors.Border, ControlShape)
                                        .clickable { selectedScenarioIdx = idx }
                                        .padding(horizontal = 10.dp, vertical = 8.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                ) {
                                    Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                        Text(
                                            text = if (isSel) "● ${sc.name}" else sc.name,
                                            color = if (isSel) UiColors.Accent else UiColors.TextPrimary,
                                            fontSize = 12.sp,
                                            fontWeight = FontWeight.Medium,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                        )
                                        Text(
                                            text = reqText,
                                            color = UiColors.TextSecondary,
                                            fontSize = 10.sp,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                        )
                                    }
                                    Text(
                                        text = "${String.format(Locale.US, "%.1f", sc.durationSec)}s · ${sc.actions.size}动",
                                        color = UiColors.TextMuted,
                                        fontSize = 11.sp,
                                        fontFamily = FontFamily.Monospace,
                                        maxLines = 1,
                                        softWrap = false,
                                    )
                                }
                            }
                        }
                    }
                },
                rightContent = {
                    if (inspection.ok && activeScenario != null) {
                        SectionCard(
                            title = "1~4 号位时间轴泳道图",
                            rightText = "${String.format(Locale.US, "%.1f", activeScenario.durationSec)} s",
                        ) {
                            // Legend
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(12.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                LegendDot(color = UiColors.Accent, label = "终结技")
                                LegendDot(color = UiColors.Info, label = "常规战技")
                                LegendDot(color = UiColors.Ok, label = "零耗能战技")
                            }

                            TimelineSwimlaneChart(scenario = activeScenario)
                        }

                        SectionCard(
                            title = "按时间顺序动作明细",
                            rightText = "共 ${activeScenario.actions.size} 条",
                        ) {
                            activeScenario.actions.forEachIndexed { idx, action ->
                                val tagColor = actionColor(action)
                                val tagText = when {
                                    action.type == "ultimate" -> "终结技"
                                    action.noEnergyCost -> "零耗能"
                                    else -> "战技"
                                }
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .clip(ControlShape)
                                        .background(UiColors.CardSubtle)
                                        .border(1.dp, UiColors.Border, ControlShape)
                                        .padding(horizontal = 10.dp, vertical = 7.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                ) {
                                    Text(
                                        text = String.format(Locale.US, "%02d", idx + 1),
                                        color = UiColors.TextMuted,
                                        fontSize = 10.sp,
                                        fontFamily = FontFamily.Monospace,
                                    )
                                    Text(
                                        text = String.format(Locale.US, "%.2fs", action.startSec),
                                        color = UiColors.TextPrimary,
                                        fontSize = 11.sp,
                                        fontFamily = FontFamily.Monospace,
                                        fontWeight = FontWeight.SemiBold,
                                        maxLines = 1,
                                        softWrap = false,
                                    )
                                    Box(
                                        modifier = Modifier
                                            .clip(ControlShape)
                                            .background(UiColors.BgCard)
                                            .border(1.dp, UiColors.BorderStrong, ControlShape)
                                            .padding(horizontal = 6.dp, vertical = 2.dp),
                                    ) {
                                        Text(
                                            text = "${action.operatorSlot}号位",
                                            color = UiColors.TextPrimary,
                                            fontSize = 10.sp,
                                            maxLines = 1,
                                            softWrap = false,
                                        )
                                    }
                                    Box(
                                        modifier = Modifier
                                            .clip(ControlShape)
                                            .background(tagColor.copy(alpha = 0.16f))
                                            .border(1.dp, tagColor.copy(alpha = 0.55f), ControlShape)
                                            .padding(horizontal = 6.dp, vertical = 2.dp),
                                    ) {
                                        Text(
                                            text = tagText,
                                            color = tagColor,
                                            fontSize = 10.sp,
                                            fontWeight = FontWeight.Medium,
                                            maxLines = 1,
                                            softWrap = false,
                                        )
                                    }
                                    Text(
                                        text = action.skillName,
                                        color = UiColors.TextSecondary,
                                        fontSize = 11.sp,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                        modifier = Modifier.weight(1f),
                                    )
                                    if (action.durationSec > 0f) {
                                        Text(
                                            text = String.format(Locale.US, "%.1fs", action.durationSec),
                                            color = UiColors.TextMuted,
                                            fontSize = 10.sp,
                                            fontFamily = FontFamily.Monospace,
                                            maxLines = 1,
                                            softWrap = false,
                                        )
                                    }
                                }
                            }
                        }
                    }
                },
            )
        }
    }
}

@Composable
private fun LegendDot(color: Color, label: String) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(5.dp),
    ) {
        Box(
            modifier = Modifier
                .size(8.dp)
                .clip(CircleShape)
                .background(color),
        )
        Text(text = label, color = UiColors.TextSecondary, fontSize = 11.sp)
    }
}

@Composable
private fun TimelineSwimlaneChart(scenario: EndAxisTimeline.PreviewScenario) {
    val totalSec = maxOf(
        scenario.durationSec,
        scenario.actions.maxOfOrNull { it.startSec + it.durationSec.coerceAtLeast(0.5f) } ?: 1f,
        1f,
    )
    val trackCount = scenario.requiredPartySize.coerceIn(1, 4)

    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        for (slot in 1..trackCount) {
            val laneActions = scenario.actions.filter { it.operatorSlot == slot }
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Text(
                    text = "${slot}号位",
                    color = UiColors.TextSecondary,
                    fontSize = 11.sp,
                    fontFamily = FontFamily.Monospace,
                    modifier = Modifier.width(38.dp),
                )
                Box(
                    modifier = Modifier
                        .weight(1f)
                        .height(22.dp)
                        .clip(ControlShape)
                        .background(UiColors.CardSubtle)
                        .border(1.dp, UiColors.Border, ControlShape),
                ) {
                    Canvas(modifier = Modifier.fillMaxSize()) {
                        val w = size.width
                        val h = size.height
                        // Subtle quarter grid lines
                        for (q in 1..3) {
                            val gx = w * (q / 4f)
                            drawLine(
                                color = Color(0xFF232936),
                                start = Offset(gx, 0f),
                                end = Offset(gx, h),
                                strokeWidth = 1f,
                            )
                        }
                        val minBlockW = 6.dp.toPx()
                        val padY = 3.dp.toPx()
                        val blockH = (h - padY * 2f).coerceAtLeast(4f)
                        for (act in laneActions) {
                            val xStart = ((act.startSec / totalSec).coerceIn(0f, 1f)) * w
                            val rawW = ((act.durationSec.coerceAtLeast(0.45f) / totalSec) * w)
                            val bw = rawW.coerceAtLeast(minBlockW).coerceAtMost((w - xStart).coerceAtLeast(minBlockW))
                            val clampedX = xStart.coerceAtMost((w - bw).coerceAtLeast(0f))
                            drawRoundRect(
                                color = actionColor(act),
                                topLeft = Offset(clampedX, padY),
                                size = Size(bw, blockH),
                                cornerRadius = CornerRadius(3.dp.toPx(), 3.dp.toPx()),
                            )
                        }
                    }
                }
            }
        }
        // Ruler ticks
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = 46.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Text("0.0s", color = UiColors.TextMuted, fontSize = 10.sp, fontFamily = FontFamily.Monospace)
            Text(
                String.format(Locale.US, "%.1fs", totalSec * 0.5f),
                color = UiColors.TextMuted,
                fontSize = 10.sp,
                fontFamily = FontFamily.Monospace,
            )
            Text(
                String.format(Locale.US, "%.1fs", totalSec),
                color = UiColors.TextMuted,
                fontSize = 10.sp,
                fontFamily = FontFamily.Monospace,
            )
        }
    }
}

private fun actionColor(action: EndAxisTimeline.PreviewAction): Color = when {
    action.type == "ultimate" -> UiColors.Accent
    action.noEnergyCost -> UiColors.Ok
    else -> UiColors.Info
}
