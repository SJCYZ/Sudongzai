package com.endfield.combatassist.ui.screen

import android.content.ClipboardManager
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.endfield.combatassist.engine.EndAxisTimeline
import com.endfield.combatassist.model.AppConfig
import com.endfield.combatassist.model.EndAxisConfig
import com.endfield.combatassist.model.SkillMode
import com.endfield.combatassist.ui.theme.CollapsibleSectionCard
import com.endfield.combatassist.ui.theme.ControlShape
import com.endfield.combatassist.ui.theme.OptionChip
import com.endfield.combatassist.ui.theme.ResponsivePaneLayout
import com.endfield.combatassist.ui.theme.SectionCard
import com.endfield.combatassist.ui.theme.SwitchRow
import com.endfield.combatassist.ui.theme.UiColors
import java.util.UUID
import kotlin.math.roundToInt

/**
 * Tab 1: 策略 — Dedicated combat policy, manual co-op switches, EndAxis timeline, and collapsible fine-tuning.
 */
@Composable
fun StrategyScreen(
    config: AppConfig,
    isWideOrLandscape: Boolean,
    shareCodeDraft: String,
    slotNameDraft: String,
    onSyncEndAxisDraft: (activeSlotId: String?, shareCode: String, activeSlotName: String) -> Unit,
    onShareCodeDraftChange: (String) -> Unit,
    onSlotNameDraftChange: (String) -> Unit,
    onUpdateConfig: ((AppConfig) -> AppConfig) -> Unit,
    onOpenEndAxisPreview: (slotId: String?, draftCode: String?) -> Unit,
) {
    val context = LocalContext.current
    val blockFramesMap = remember(context) { EndAxisTimeline.loadBlockFramesFromAssets(context) }
    val combat = config.combat
    val endAxis = config.endAxis
    val activeSlot = endAxis.activeSlot
    LaunchedEffect(endAxis.activeSlotId, endAxis.shareCode, activeSlot?.name) {
        onSyncEndAxisDraft(endAxis.activeSlotId, endAxis.shareCode, activeSlot?.name.orEmpty())
    }
    var endAxisMsg by rememberSaveable { mutableStateOf<String?>(null) }
    var endAxisMsgIsError by rememberSaveable { mutableStateOf(false) }
    var tuningExpanded by rememberSaveable { mutableStateOf(false) }
    var dodgeCdDraft by remember(combat.dodgeCooldownMs) { mutableFloatStateOf(combat.dodgeCooldownMs.toFloat()) }
    var ultHoldDraft by remember(combat.ultimateHoldMs) { mutableFloatStateOf(combat.ultimateHoldMs.toFloat()) }

    val sliderColors = SliderDefaults.colors(
        thumbColor = UiColors.Accent,
        activeTrackColor = UiColors.Accent,
        inactiveTrackColor = UiColors.BorderStrong,
    )

    ResponsivePaneLayout(
        isWideOrLandscape = isWideOrLandscape,
        leftContent = {
            SectionCard(title = "核心战斗与手操开关") {
                SwitchRow("自动闪避", combat.enableDodge) { v ->
                    onUpdateConfig { it.copy(combat = it.combat.copy(enableDodge = v)) }
                }
                SwitchRow("闪避兼容模式（降低白光误触发）", combat.enableDodgeCompat) { v ->
                    onUpdateConfig { it.copy(combat = it.combat.copy(enableDodgeCompat = v)) }
                }
                SwitchRow("自动连携", combat.enableCombo) { v ->
                    onUpdateConfig { it.copy(combat = it.combat.copy(enableCombo = v)) }
                }
                SwitchRow("敌人蓄力自动打断", combat.enableBreakPower) { v ->
                    onUpdateConfig { it.copy(combat = it.combat.copy(enableBreakPower = v)) }
                }
                SwitchRow("自动战技", combat.enableSkill) { v ->
                    onUpdateConfig { it.copy(combat = it.combat.copy(enableSkill = v)) }
                }
                SwitchRow("自动终结技（长按）", combat.enableEndSkill) { v ->
                    onUpdateConfig { it.copy(combat = it.combat.copy(enableEndSkill = v)) }
                }

                HorizontalDivider(color = UiColors.Border)
                Text(
                    text = "手操协同（默认关闭，按需开启）",
                    color = UiColors.TextSecondary,
                    fontSize = 12.sp,
                    fontWeight = FontWeight.Medium,
                )
                SwitchRow("自动普攻（长按 / 无障碍智能连点）", combat.enableAttack) { v ->
                    onUpdateConfig { it.copy(combat = it.combat.copy(enableAttack = v)) }
                }
                SwitchRow("残血自动切人", combat.enableHealthSwitch) { v ->
                    onUpdateConfig { it.copy(combat = it.combat.copy(enableHealthSwitch = v)) }
                }
                SwitchRow("自动锁定敌人", combat.enableLockTarget) { v ->
                    onUpdateConfig { it.copy(combat = it.combat.copy(enableLockTarget = v)) }
                }
            }
        },
        rightContent = {
            SectionCard(
                title = "排轴与号位模式",
                rightText = when {
                    endAxis.enabled && activeSlot != null -> activeSlot.name
                    endAxis.enabled -> "EndAxis 排轴"
                    else -> "常规战技"
                },
            ) {
                SwitchRow("启用 EndAxis 排轴模式", endAxis.enabled) { v ->
                    onUpdateConfig { it.copy(endAxis = it.endAxis.copy(enabled = v)) }
                }
                SwitchRow("显示排轴实时悬浮指示器", endAxis.showFloatingHud) { v ->
                    onUpdateConfig { it.copy(endAxis = it.endAxis.copy(showFloatingHud = v)) }
                }
                SwitchRow("忽略干员连携冷却", endAxis.skipComboCooldown) { v ->
                    onUpdateConfig { it.copy(endAxis = it.endAxis.withSkipComboCooldown(v)) }
                }

                // Saved EndAxis Preset Slots
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = "排轴配置槽位（${endAxis.savedSlots.size}/${EndAxisConfig.MAX_SAVED_SLOTS}，点击切换）",
                        color = UiColors.TextSecondary,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Medium,
                    )
                }

                if (endAxis.savedSlots.isEmpty()) {
                    Text(
                        text = "暂无已保存槽位。在下方粘贴 EndAxis 分享码后点击「存为新槽位」，即可多配队一键切换与查看时间轴详情。",
                        color = UiColors.TextMuted,
                        fontSize = 11.sp,
                        lineHeight = 16.sp,
                    )
                } else {
                    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        endAxis.savedSlots.forEach { slot ->
                            val isActive = slot.id == endAxis.activeSlotId
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(ControlShape)
                                    .background(if (isActive) UiColors.AccentDim else UiColors.CardSubtle)
                                    .border(1.dp, if (isActive) UiColors.Accent else UiColors.Border, ControlShape)
                                    .clickable {
                                        onUpdateConfig { it.copy(endAxis = it.endAxis.selectSlot(slot.id)) }
                                        endAxisMsgIsError = false
                                        endAxisMsg = "已切换至槽位「${slot.name}」"
                                    }
                                    .padding(start = 10.dp, end = 4.dp, top = 6.dp, bottom = 6.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                Column(
                                    modifier = Modifier.weight(1f),
                                    verticalArrangement = Arrangement.spacedBy(2.dp),
                                ) {
                                    Text(
                                        text = if (isActive) "● ${slot.name}" else slot.name,
                                        color = if (isActive) UiColors.Accent else UiColors.TextPrimary,
                                        fontSize = 12.sp,
                                        fontWeight = if (isActive) FontWeight.SemiBold else FontWeight.Medium,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                    Text(
                                        text = buildString {
                                            append(if (slot.scenarioCount > 0) "${slot.scenarioCount} 套方案" else "已保存排轴")
                                            if (slot.skipComboCooldown) append(" · 忽略连携")
                                        },
                                        color = UiColors.TextMuted,
                                        fontSize = 10.sp,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                }
                                TextButton(onClick = { onOpenEndAxisPreview(slot.id, null) }) {
                                    Text("详情 ▸", color = UiColors.Accent, fontSize = 11.sp, fontWeight = FontWeight.Medium)
                                }
                            }
                        }
                    }
                }

                HorizontalDivider(color = UiColors.Border)

                OutlinedTextField(
                    value = slotNameDraft,
                    onValueChange = { onSlotNameDraftChange(it.take(EndAxisConfig.MAX_SLOT_NAME_CHARS)) },
                    label = { Text("槽位名称（留空自动取方案名）") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                OutlinedTextField(
                    value = shareCodeDraft,
                    onValueChange = onShareCodeDraftChange,
                    label = { Text("EndAxis 分享码") },
                    trailingIcon = {
                        TextButton(
                            onClick = {
                                val cm = context.getSystemService(ClipboardManager::class.java)
                                val clip = cm?.primaryClip
                                    ?.takeIf { it.itemCount > 0 }
                                    ?.getItemAt(0)
                                    ?.coerceToText(context)
                                    ?.toString()
                                    ?.trim()
                                if (!clip.isNullOrEmpty()) {
                                    onShareCodeDraftChange(clip)
                                    endAxisMsgIsError = false
                                    endAxisMsg = "已从剪贴板粘贴分享码"
                                }
                            },
                        ) {
                            Text("粘贴", color = UiColors.Accent, fontSize = 11.sp)
                        }
                    },
                    singleLine = false,
                    maxLines = 3,
                    modifier = Modifier.fillMaxWidth(),
                )
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    OutlinedButton(
                        enabled = endAxis.savedSlots.size < EndAxisConfig.MAX_SAVED_SLOTS,
                        onClick = {
                            val res = EndAxisTimeline.inspect(shareCodeDraft, blockFramesMap)
                            if (res.ok) {
                                val newId = UUID.randomUUID().toString()
                                val targetName = slotNameDraft.trim().ifEmpty { res.suggestedName.orEmpty() }
                                onUpdateConfig {
                                    it.copy(
                                        endAxis = it.endAxis.saveAsNewSlot(
                                            id = newId,
                                            rawName = targetName,
                                            rawShareCode = shareCodeDraft,
                                            skipComboCooldown = it.endAxis.skipComboCooldown,
                                            scenarioCount = res.scenarios.size,
                                        ),
                                    )
                                }
                                endAxisMsgIsError = false
                                endAxisMsg = "已保存并应用槽位：共 ${res.scenarios.size} 套方案" +
                                    if (res.totalSkippedCasts > 0) "（跳过 ${res.totalSkippedCasts} 条动作）" else ""
                            } else {
                                endAxisMsgIsError = true
                                endAxisMsg = "校验失败：${res.errorMessage}"
                            }
                        },
                        shape = ControlShape,
                        border = BorderStroke(1.dp, UiColors.Accent),
                        modifier = Modifier.weight(1f),
                    ) {
                        Text("存为新槽位", color = UiColors.Accent, fontSize = 12.sp, maxLines = 1, softWrap = false)
                    }
                    if (activeSlot != null) {
                        OutlinedButton(
                            onClick = {
                                val res = EndAxisTimeline.inspect(shareCodeDraft, blockFramesMap)
                                if (res.ok) {
                                    val targetName = slotNameDraft.trim().ifEmpty { activeSlot.name }
                                    onUpdateConfig {
                                        it.copy(
                                            endAxis = it.endAxis.updateSlot(
                                                slotId = activeSlot.id,
                                                rawName = targetName,
                                                rawShareCode = shareCodeDraft,
                                                skipComboCooldown = it.endAxis.skipComboCooldown,
                                                scenarioCount = res.scenarios.size,
                                            ),
                                        )
                                    }
                                    endAxisMsgIsError = false
                                    endAxisMsg = "已更新槽位「$targetName」：共 ${res.scenarios.size} 套方案"
                                } else {
                                    endAxisMsgIsError = true
                                    endAxisMsg = "校验失败：${res.errorMessage}"
                                }
                            },
                            shape = ControlShape,
                            border = BorderStroke(1.dp, UiColors.BorderStrong),
                            modifier = Modifier.weight(1f),
                        ) {
                            Text("覆盖当前槽位", color = UiColors.TextPrimary, fontSize = 12.sp, maxLines = 1, softWrap = false)
                        }
                    } else {
                        OutlinedButton(
                            enabled = shareCodeDraft.isNotBlank(),
                            onClick = {
                                val res = EndAxisTimeline.inspect(shareCodeDraft, blockFramesMap)
                                if (res.ok) {
                                    onUpdateConfig {
                                        it.copy(endAxis = it.endAxis.applyDirectShareCode(shareCodeDraft))
                                    }
                                    endAxisMsgIsError = false
                                    endAxisMsg = "已应用分享码：共 ${res.scenarios.size} 套方案"
                                } else {
                                    endAxisMsgIsError = true
                                    endAxisMsg = "校验失败：${res.errorMessage}"
                                }
                            },
                            shape = ControlShape,
                            border = BorderStroke(1.dp, UiColors.BorderStrong),
                            modifier = Modifier.weight(1f),
                        ) {
                            Text("直接应用", color = UiColors.TextPrimary, fontSize = 12.sp, maxLines = 1, softWrap = false)
                        }
                    }
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    val canPreview = shareCodeDraft.isNotBlank() || activeSlot != null
                    OutlinedButton(
                        enabled = canPreview,
                        onClick = {
                            val trimmed = shareCodeDraft.trim()
                            if (activeSlot != null && trimmed == activeSlot.shareCode) {
                                onOpenEndAxisPreview(activeSlot.id, null)
                            } else {
                                onOpenEndAxisPreview(null, trimmed.ifEmpty { activeSlot?.shareCode })
                            }
                        },
                        shape = ControlShape,
                        border = BorderStroke(1.dp, if (canPreview) UiColors.Info else UiColors.Border),
                        modifier = Modifier.weight(1f),
                    ) {
                        Text(
                            text = "查看时间轴详情",
                            color = if (canPreview) UiColors.Info else UiColors.TextMuted,
                            fontSize = 12.sp,
                            maxLines = 1,
                            softWrap = false,
                        )
                    }
                    OutlinedButton(
                        onClick = {
                            onShareCodeDraftChange("")
                            onSlotNameDraftChange("")
                            onUpdateConfig { it.copy(endAxis = it.endAxis.clearActiveSelection()) }
                            endAxisMsgIsError = false
                            endAxisMsg = "已清空当前排轴（已保存槽位保留）"
                        },
                        shape = ControlShape,
                        border = BorderStroke(1.dp, UiColors.BorderStrong),
                        modifier = Modifier.weight(0.65f),
                    ) {
                        Text("清空", color = UiColors.TextPrimary, fontSize = 12.sp, maxLines = 1, softWrap = false)
                    }
                }
                if (endAxisMsg != null) {
                    Text(
                        text = endAxisMsg!!,
                        color = when {
                            endAxisMsgIsError -> UiColors.Danger
                            endAxisMsg!!.startsWith("已保存") || endAxisMsg!!.startsWith("已更新") || endAxisMsg!!.startsWith("已切换") -> UiColors.Ok
                            else -> UiColors.TextSecondary
                        },
                        fontSize = 11.sp,
                    )
                }

                HorizontalDivider(color = UiColors.Border)
                if (endAxis.enabled) {
                    Text(
                        text = "当前由 EndAxis 排轴接管干员战技与终结技释放；关闭排轴模式后可单独配置 1~4 号位战技模式。",
                        color = UiColors.TextSecondary,
                        fontSize = 11.sp,
                        lineHeight = 16.sp,
                    )
                } else {
                    Text(
                        text = "1~4 号位常规战技释放模式",
                        color = UiColors.TextSecondary,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Medium,
                    )
                    listOf(
                        1 to combat.skillMode1,
                        2 to combat.skillMode2,
                        3 to combat.skillMode3,
                        4 to combat.skillMode4,
                    ).forEach { (slot, mode) ->
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                text = "${slot}号位",
                                color = UiColors.TextPrimary,
                                fontSize = 12.sp,
                                modifier = Modifier.weight(0.55f),
                            )
                            SkillMode.entries.forEach { m ->
                                OptionChip(
                                    text = m.label,
                                    selected = mode == m,
                                    onClick = {
                                        onUpdateConfig { cur ->
                                            val c = cur.combat
                                            val updated = when (slot) {
                                                1 -> c.copy(skillMode1 = m)
                                                2 -> c.copy(skillMode2 = m)
                                                3 -> c.copy(skillMode3 = m)
                                                else -> c.copy(skillMode4 = m)
                                            }
                                            cur.copy(combat = updated)
                                        }
                                    },
                                    modifier = Modifier.weight(1f),
                                )
                            }
                        }
                    }
                }
            }

            CollapsibleSectionCard(
                title = "战斗微调参数",
                expanded = tuningExpanded,
                onToggle = { tuningExpanded = !tuningExpanded },
                summaryText = "冷却 ${combat.dodgeCooldownMs}ms · 留${combat.reserveSkillLevel}格 · 长按 ${combat.ultimateHoldMs}ms",
            ) {
                Text(
                    text = "闪避冷却: ${dodgeCdDraft.roundToInt()} ms",
                    color = UiColors.TextSecondary,
                    fontSize = 12.sp,
                )
                Slider(
                    value = dodgeCdDraft,
                    onValueChange = { dodgeCdDraft = it },
                    onValueChangeFinished = {
                        onUpdateConfig { it.copy(combat = it.combat.copy(dodgeCooldownMs = dodgeCdDraft.roundToInt().toLong())) }
                    },
                    valueRange = 120f..800f,
                    colors = sliderColors,
                )

                Text(
                    text = "预留技力格数（为蓄力打断留格）: ${combat.reserveSkillLevel}",
                    color = UiColors.TextSecondary,
                    fontSize = 12.sp,
                )
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    (0..3).forEach { lvl ->
                        OptionChip(
                            text = "$lvl 格",
                            selected = combat.reserveSkillLevel == lvl,
                            onClick = { onUpdateConfig { it.copy(combat = it.combat.copy(reserveSkillLevel = lvl)) } },
                            modifier = Modifier.weight(1f),
                        )
                    }
                }

                Text(
                    text = "终结技长按时长: ${ultHoldDraft.roundToInt()} ms",
                    color = UiColors.TextSecondary,
                    fontSize = 12.sp,
                )
                Slider(
                    value = ultHoldDraft,
                    onValueChange = { ultHoldDraft = it },
                    onValueChangeFinished = {
                        onUpdateConfig { it.copy(combat = it.combat.copy(ultimateHoldMs = ultHoldDraft.roundToInt().toLong())) }
                    },
                    valueRange = 1000f..2200f,
                    colors = sliderColors,
                )
            }
        },
    )
}
