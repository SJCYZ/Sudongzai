package com.endfield.combatassist.engine

import com.endfield.combatassist.input.TouchBackend
import com.endfield.combatassist.model.ButtonKey
import com.endfield.combatassist.model.CalibrationProfile
import com.endfield.combatassist.model.CombatConfig
import com.endfield.combatassist.model.DetectionBox
import com.endfield.combatassist.model.DetectionLabel
import com.endfield.combatassist.model.SkillMode
import kotlin.math.max
import kotlin.random.Random

enum class CombatState(val label: String) {
    IDLE("巡检待机"),
    COMBAT("战斗辅助中"),
    PAUSED("动画/暂停"),
}

data class CombatStepOutcome(
    val state: CombatState,
    val energyLevel: Int,
    val characterCount: Int,
    val statusText: String,
    val recommendedDelayMs: Long,
    val triggeredActions: List<String>,
    val lastTapPoint: Pair<Float, Float>? = null,
    val lastTapLabel: String? = null,
)

/**
 * Foreground semi-auto combat decision engine.
 * Dispatches at most one mutually-exclusive tap action per frame with dodge recovery protection
 * and ultimate long-press protection so human controls and skills never collide or cancel each other.
 */
class CombatEngine(
    private val analyzer: DynamicScreenAnalyzer,
    private val blockFramesMap: Map<String, Int> = emptyMap(),
    private val clockMs: () -> Long = { System.nanoTime() / 1_000_000L },
    private val random: Random = Random.Default,
) {
    companion object {
        const val SLOT_DODGE = 0
        const val SLOT_COMBO = 1
        const val SLOT_SKILL = 2
        const val SLOT_ULTIMATE = 3
        const val SLOT_ATTACK = 4

        private const val PAUSE_TIMEOUT_MS = 10_000L
        private const val ATTACK_REASSERT_MS = 5_000L
        private const val BREAK_COOLDOWN_MS = 600L
        private const val SKILL_COOLDOWN_MS = 450L
        private const val SWITCH_COOLDOWN_MS = 800L
        private const val LOCK_COOLDOWN_MS = 1_000L
        private const val DODGE_RECOVERY_MS = 260L
        private const val DODGE_FOLLOWUP_RETRY_MS = 170L
        private const val DODGE_MIN_HOLD_MS = 55
        private const val ACCUM_NO_BREAK_DODGE_MS = 260L
        private const val ACCUM_UNBROKEN_DODGE_MS = 380L
        private const val SKILL_BUSY_MS = 180L
        private const val COMBO_BUSY_MS = 150L
        private const val ENERGY_OPTIMISTIC_DECAY_MS = 280L
    }

    private var state: CombatState = CombatState.IDLE
    private var pauseStartMs: Long = 0L
    private var characterCount: Int = 0
    private var skillCycleIndex: Int = 1
    private val usedOnce = BooleanArray(4)

    private var lastDodgeAtMs: Long = 0L
    private var dodgeRetryArmed: Boolean = false
    private var lastComboAtMs: Long = 0L
    private var lastBreakAtMs: Long = 0L
    private var lastSkillAtMs: Long = 0L
    private var lastSwitchAtMs: Long = 0L
    private var lastLockAtMs: Long = 0L
    private var actionBusyUntilMs: Long = 0L
    private var ultimateBusyUntilMs: Long = 0L
    private var ultimateCooldownUntilMs: Long = 0L

    private var pendingEnergySpendCount: Int = 0
    private var pendingEnergyDecayAtMs: Long = 0L
    private var pendingEnergyBaselineRaw: Int = 0

    private var attackHeld: Boolean = false
    private var lastAttackReassertMs: Long = 0L

    private var loadedShareCode: String = ""
    private var timeline: EndAxisTimeline? = null

    fun reset(touchBackend: TouchBackend? = null) {
        analyzer.clear()
        state = CombatState.IDLE
        pauseStartMs = 0L
        characterCount = 0
        skillCycleIndex = 1
        usedOnce.fill(false)
        dodgeRetryArmed = false
        actionBusyUntilMs = 0L
        ultimateBusyUntilMs = 0L
        ultimateCooldownUntilMs = 0L
        pendingEnergySpendCount = 0
        pendingEnergyDecayAtMs = 0L
        pendingEnergyBaselineRaw = 0
        if (attackHeld) {
            touchBackend?.up(SLOT_ATTACK)
            attackHeld = false
        }
        timeline?.reset()
    }

    fun step(
        detections: List<DetectionBox>,
        screenW: Int,
        screenH: Int,
        rotationDeg: Int,
        config: CombatConfig,
        calibration: CalibrationProfile,
        touchBackend: TouchBackend,
    ): CombatStepOutcome {
        val now = clockMs()
        analyzer.pushFrame(detections)
        syncTimelineConfig(config)

        val actions = ArrayList<String>(4)
        var lastTapPt: Pair<Float, Float>? = null
        var lastTapLbl: String? = null
        val idleDelay = (1000L / config.idleFps.coerceIn(5, 30)).coerceAtLeast(25L)
        val combatDelay = if (config.combatFps <= 0) {
            0L
        } else {
            (1000L / config.combatFps.coerceIn(10, 120)).coerceAtLeast(1L)
        }

        // 1. Entry / exit state machine
        if (state == CombatState.IDLE) {
            if (!config.forceCombatActive && !analyzer.isInCombatEntry()) {
                return CombatStepOutcome(
                    state = CombatState.IDLE,
                    energyLevel = analyzer.getEnergyLevel(false),
                    characterCount = 0,
                    statusText = "等待进入战斗",
                    recommendedDelayMs = idleDelay,
                    triggeredActions = actions,
                )
            }
            enterCombat(now, config, calibration, rotationDeg, screenW, screenH, touchBackend, actions)
        }

        val selectedOp = analyzer.getSelectedOperator(calibration, screenW, screenH)
        val inFightHud = analyzer.isInFightHud() || selectedOp > 0 || config.forceCombatActive

        if (!inFightHud) {
            if (pauseStartMs == 0L) pauseStartMs = now
            if (now - pauseStartMs >= PAUSE_TIMEOUT_MS) {
                exitCombat(touchBackend)
                return CombatStepOutcome(
                    state = CombatState.IDLE,
                    energyLevel = -1,
                    characterCount = 0,
                    statusText = "脱离战斗（HUD 超时）",
                    recommendedDelayMs = idleDelay,
                    triggeredActions = actions,
                )
            }
            state = CombatState.PAUSED
            return CombatStepOutcome(
                state = CombatState.PAUSED,
                energyLevel = analyzer.getEnergyLevel(false),
                characterCount = characterCount,
                statusText = "大招动画/菜单暂停中",
                recommendedDelayMs = combatDelay,
                triggeredActions = actions,
            )
        }

        pauseStartMs = 0L
        state = CombatState.COMBAT

        val comboFull = analyzer.getComboFullSlots(calibration, screenW, screenH)
        if (!config.forceCombatActive &&
            analyzer.hasCharacterLevel() &&
            !analyzer.hasAnyEnemySignal() &&
            comboFull.isEmpty()
        ) {
            exitCombat(touchBackend)
            return CombatStepOutcome(
                state = CombatState.IDLE,
                energyLevel = -1,
                characterCount = 0,
                statusText = "战斗结束",
                recommendedDelayMs = idleDelay,
                triggeredActions = actions,
            )
        }

        val detectedCount = analyzer.estimateCharacterCount(calibration, screenW, screenH)
        if (detectedCount > characterCount) {
            characterCount = detectedCount
        }
        val activeCount = if (characterCount in 1..4) characterCount else 4

        val rawEnergy = analyzer.getEnergyLevel(unusedOnly = false)
        val energyLevel = effectiveEnergy(rawEnergy, now)
        val endSkillReady = analyzer.getEndSkillReadySlots(unusedOnly = true, calibration = calibration, screenW = screenW, screenH = screenH)

        // Optional basic attack hold (OFF by default in foreground assist)
        if (config.enableAttack) {
            if (!attackHeld) {
                val pt = calibration.resolvedPointOf(ButtonKey.ATTACK, screenW, screenH)
                val (jx, jy) = jitterNorm(pt.nx, pt.ny, config.jitterPx, screenW, screenH)
                touchBackend.down(SLOT_ATTACK, jx, jy, rotationDeg)
                attackHeld = true
                lastAttackReassertMs = now
                actions.add("按住普攻")
            } else if (now - lastAttackReassertMs >= ATTACK_REASSERT_MS) {
                val pt = calibration.resolvedPointOf(ButtonKey.ATTACK, screenW, screenH)
                val (jx, jy) = jitterNorm(pt.nx, pt.ny, config.jitterPx, screenW, screenH)
                touchBackend.up(SLOT_ATTACK)
                touchBackend.down(SLOT_ATTACK, jx, jy, rotationDeg)
                lastAttackReassertMs = now
                actions.add("补按普攻")
            }
        } else if (attackHeld) {
            touchBackend.up(SLOT_ATTACK)
            attackHeld = false
        }

        var dispatched = false
        var statusMsg = if (analyzer.isEnemyGroundCharging()) "监测到地面范围蓄力预警" else "战斗监控中"

        // P0: Auto Dodge (highest priority — even preempts an active ultimate hold when an attack threatens)
        if (config.enableDodge) {
            val effectiveDodgeCd = config.dodgeCooldownMs.coerceAtLeast(120L)
            val canBreakWithSkill = config.enableBreakPower &&
                config.enableSkill &&
                energyLevel >= 1 &&
                canPickSkillOperator(config.skillModes(), activeCount)
            val accumDur = analyzer.accumPowerActiveDurationMs()
            val accumStart = analyzer.accumPowerCurrentWaveStartMs()
            val triedBreakThisWave = accumStart > 0L && lastBreakAtMs >= accumStart
            val shouldFallbackDodgeAccum = analyzer.canDodgeAccumPowerFallback() && (
                (accumDur >= ACCUM_NO_BREAK_DODGE_MS && !canBreakWithSkill) ||
                    (accumDur >= ACCUM_UNBROKEN_DODGE_MS && triedBreakThisWave && now - lastBreakAtMs >= ACCUM_UNBROKEN_DODGE_MS)
                )

            val dodgeLabel = when {
                now - lastDodgeAtMs >= effectiveDodgeCd &&
                    analyzer.hasUnconsumedImmediateDodge(config.enableDodgeCompat) -> {
                    analyzer.consumeImmediateDodgeSignals()
                    dodgeRetryArmed = true
                    "闪避"
                }

                dodgeRetryArmed &&
                    (now - lastDodgeAtMs in DODGE_FOLLOWUP_RETRY_MS..(effectiveDodgeCd + 120L)) &&
                    analyzer.hasLiveImmediateDodgeOnLatestFrame(config.enableDodgeCompat) -> {
                    analyzer.consumeImmediateDodgeSignals()
                    dodgeRetryArmed = false
                    "闪避(补发)"
                }

                now - lastDodgeAtMs >= effectiveDodgeCd &&
                    analyzer.shouldDodgeGroundCharging() -> {
                    analyzer.markGroundChargingDodged()
                    dodgeRetryArmed = false
                    "闪避(地面蓄力)"
                }

                now - lastDodgeAtMs >= effectiveDodgeCd &&
                    shouldFallbackDodgeAccum -> {
                    analyzer.markAccumPowerDodged()
                    dodgeRetryArmed = false
                    "闪避(蓄力兜底)"
                }

                else -> null
            }

            if (dodgeLabel != null) {
                if (now < ultimateBusyUntilMs) {
                    touchBackend.up(SLOT_ULTIMATE)
                    ultimateBusyUntilMs = 0L
                }
                lastTapPt = tapButton(
                    key = ButtonKey.DODGE,
                    slot = SLOT_DODGE,
                    config = config,
                    calibration = calibration,
                    screenW = screenW,
                    screenH = screenH,
                    rotationDeg = rotationDeg,
                    touchBackend = touchBackend,
                    minDurationMs = DODGE_MIN_HOLD_MS,
                )
                lastTapLbl = dodgeLabel
                lastDodgeAtMs = now
                actionBusyUntilMs = max(actionBusyUntilMs, now + DODGE_RECOVERY_MS)
                actions.add(dodgeLabel)
                dispatched = true
            }
        }

        // Protect ultimate long-press from any overlapping non-dodge taps
        if (!dispatched && now < ultimateBusyUntilMs) {
            return CombatStepOutcome(
                state = CombatState.COMBAT,
                energyLevel = energyLevel,
                characterCount = activeCount,
                statusText = "释放终结技长按中",
                recommendedDelayMs = combatDelay,
                triggeredActions = actions,
            )
        }

        // P1: Auto Break Enemy Accumulating Power (executes immediately once dodge recovery ends)
        if (!dispatched &&
            now >= actionBusyUntilMs &&
            config.enableBreakPower &&
            energyLevel >= 1 &&
            now - lastBreakAtMs >= BREAK_COOLDOWN_MS &&
            analyzer.isEnemyAccumulatingPower(unusedOnly = false)
        ) {
            val picked = pickSkillOperator(config.skillModes(), activeCount)
            if (picked != null) {
                lastTapPt = tapButton(skillButton(picked), SLOT_SKILL, config, calibration, screenW, screenH, rotationDeg, touchBackend)
                lastTapLbl = "打断蓄力(技$picked)"
                recordOptimisticEnergySpend(rawEnergy, now)
                lastBreakAtMs = now
                lastSkillAtMs = now
                actionBusyUntilMs = now + SKILL_BUSY_MS
                actions.add("打断蓄力(技$picked)")
                dispatched = true
            }
        }

        // P2: Auto Combo
        if (!dispatched &&
            now >= actionBusyUntilMs &&
            config.enableCombo &&
            now - lastComboAtMs >= config.comboCooldownMs &&
            analyzer.isComboActive()
        ) {
            lastTapPt = tapButton(ButtonKey.COMBO, SLOT_COMBO, config, calibration, screenW, screenH, rotationDeg, touchBackend)
            lastTapLbl = "连携"
            lastComboAtMs = now
            actionBusyUntilMs = now + COMBO_BUSY_MS
            actions.add("连携")
            dispatched = true
        }

        // P3: Optional dangerous HP switch
        if (!dispatched &&
            now >= actionBusyUntilMs &&
            config.enableHealthSwitch &&
            selectedOp > 0 &&
            now - lastSwitchAtMs >= SWITCH_COOLDOWN_MS
        ) {
            val dangerous = analyzer.getHealthDangerousSlots(calibration, screenW, screenH)
            val normal = analyzer.getHealthNormalSlots(calibration, screenW, screenH)
            if (selectedOp in dangerous && normal.isNotEmpty()) {
                val targetOp = normal.first()
                lastTapPt = tapButton(switchButton(targetOp), SLOT_SKILL, config, calibration, screenW, screenH, rotationDeg, touchBackend)
                lastTapLbl = "切${targetOp}号"
                lastSwitchAtMs = now
                actionBusyUntilMs = now + SKILL_BUSY_MS
                actions.add("残血切${targetOp}号")
                dispatched = true
            }
        }

        // P4: EndAxis timeline OR default ultimate / skill rules (mutually exclusive per frame)
        val activeTimeline = if (config.enableEndAxis) timeline else null
        if (!dispatched && now >= actionBusyUntilMs) {
            if (activeTimeline != null) {
                if (activeTimeline.isActionFinished()) {
                    val sel = activeTimeline.selectScenario(
                        characterCount = activeCount,
                        characterComboFull = comboFull,
                        endSkillFull = endSkillReady,
                        skipComboCooldown = config.skipComboCooldown,
                    )
                    statusMsg = sel.statusMessage
                } else {
                    statusMsg = "排轴运行中"
                }

                val nextAct = activeTimeline.frontAction()
                if (nextAct != null) {
                    val op = nextAct.trackIdx + 1
                    if (op !in 1..activeCount) {
                        activeTimeline.popFrontAction()
                    } else {
                        when (nextAct.type) {
                            "ultimate" -> {
                                if (op in endSkillReady && now >= ultimateCooldownUntilMs) {
                                    lastTapPt = holdButton(
                                        key = skillButton(op),
                                        slot = SLOT_ULTIMATE,
                                        holdMs = config.ultimateHoldMs.toInt(),
                                        config = config,
                                        calibration = calibration,
                                        screenW = screenW,
                                        screenH = screenH,
                                        rotationDeg = rotationDeg,
                                        touchBackend = touchBackend,
                                    )
                                    lastTapLbl = "排轴终结技$op"
                                    analyzer.markLabelUsed(DetectionLabel.END_SKILL_FULL_ADB)
                                    analyzer.markLabelUsed(DetectionLabel.END_SKILL_FULL)
                                    ultimateBusyUntilMs = now + config.ultimateHoldMs + 120L
                                    ultimateCooldownUntilMs = now + config.ultimateHoldMs + 900L
                                    activeTimeline.popFrontAction()
                                    actions.add("排轴终结技$op")
                                    dispatched = true
                                }
                            }

                            "skill" -> {
                                if ((energyLevel >= 1 || nextAct.noEnergyCost) && now - lastSkillAtMs >= SKILL_COOLDOWN_MS) {
                                    lastTapPt = tapButton(skillButton(op), SLOT_SKILL, config, calibration, screenW, screenH, rotationDeg, touchBackend)
                                    lastTapLbl = "排轴战技$op"
                                    if (!nextAct.noEnergyCost) {
                                        recordOptimisticEnergySpend(rawEnergy, now)
                                    }
                                    lastSkillAtMs = now
                                    actionBusyUntilMs = now + SKILL_BUSY_MS
                                    activeTimeline.popFrontAction()
                                    actions.add("排轴战技$op")
                                    dispatched = true
                                }
                            }
                        }
                    }
                }
            } else {
                if (config.enableEndSkill && endSkillReady.isNotEmpty() && now >= ultimateCooldownUntilMs) {
                    val validOp = endSkillReady.firstOrNull { it in 1..activeCount }
                    if (validOp != null) {
                        lastTapPt = holdButton(
                            key = skillButton(validOp),
                            slot = SLOT_ULTIMATE,
                            holdMs = config.ultimateHoldMs.toInt(),
                            config = config,
                            calibration = calibration,
                            screenW = screenW,
                            screenH = screenH,
                            rotationDeg = rotationDeg,
                            touchBackend = touchBackend,
                        )
                        lastTapLbl = "终结技$validOp"
                        analyzer.markLabelUsed(DetectionLabel.END_SKILL_FULL_ADB)
                        analyzer.markLabelUsed(DetectionLabel.END_SKILL_FULL)
                        ultimateBusyUntilMs = now + config.ultimateHoldMs + 120L
                        ultimateCooldownUntilMs = now + config.ultimateHoldMs + 900L
                        actions.add("终结技$validOp")
                        dispatched = true
                    }
                }

                if (!dispatched &&
                    config.enableSkill &&
                    energyLevel > config.reserveSkillLevel &&
                    now - lastSkillAtMs >= SKILL_COOLDOWN_MS
                ) {
                    val picked = pickSkillOperator(config.skillModes(), activeCount)
                    if (picked != null) {
                        lastTapPt = tapButton(skillButton(picked), SLOT_SKILL, config, calibration, screenW, screenH, rotationDeg, touchBackend)
                        lastTapLbl = "战技$picked"
                        recordOptimisticEnergySpend(rawEnergy, now)
                        lastSkillAtMs = now
                        actionBusyUntilMs = now + SKILL_BUSY_MS
                        actions.add("战技$picked")
                        dispatched = true
                    }
                }
            }
        }

        // Optional low-priority target lock (only when no higher-priority action fired)
        if (!dispatched &&
            now >= actionBusyUntilMs &&
            config.enableLockTarget &&
            !analyzer.isEnemyLocked() &&
            now - lastLockAtMs >= LOCK_COOLDOWN_MS
        ) {
            lastTapPt = tapButton(ButtonKey.LOCK, SLOT_SKILL, config, calibration, screenW, screenH, rotationDeg, touchBackend)
            lastTapLbl = "锁定"
            lastLockAtMs = now
            actionBusyUntilMs = now + 120L
            actions.add("锁定")
        }

        return CombatStepOutcome(
            state = CombatState.COMBAT,
            energyLevel = energyLevel,
            characterCount = activeCount,
            statusText = if (actions.isNotEmpty()) actions.joinToString(" + ") else statusMsg,
            recommendedDelayMs = combatDelay,
            triggeredActions = actions,
            lastTapPoint = lastTapPt,
            lastTapLabel = lastTapLbl,
        )
    }

    private fun effectiveEnergy(rawEnergy: Int, now: Long): Int {
        if (rawEnergy < 0) {
            pendingEnergySpendCount = 0
            pendingEnergyBaselineRaw = 0
            return -1
        }
        if (pendingEnergySpendCount > 0) {
            if (rawEnergy < pendingEnergyBaselineRaw || now >= pendingEnergyDecayAtMs) {
                pendingEnergySpendCount = 0
                pendingEnergyBaselineRaw = 0
            }
        }
        return (rawEnergy - pendingEnergySpendCount).coerceAtLeast(0)
    }

    private fun recordOptimisticEnergySpend(rawEnergy: Int, now: Long) {
        if (pendingEnergySpendCount == 0 || rawEnergy != pendingEnergyBaselineRaw) {
            pendingEnergyBaselineRaw = rawEnergy.coerceAtLeast(0)
        }
        pendingEnergySpendCount++
        pendingEnergyDecayAtMs = now + ENERGY_OPTIMISTIC_DECAY_MS
    }

    private fun enterCombat(
        now: Long,
        config: CombatConfig,
        calibration: CalibrationProfile,
        rotationDeg: Int,
        screenW: Int,
        screenH: Int,
        touchBackend: TouchBackend,
        actions: MutableList<String>,
    ) {
        state = CombatState.COMBAT
        pauseStartMs = 0L
        characterCount = 0
        skillCycleIndex = 1
        usedOnce.fill(false)
        dodgeRetryArmed = false
        actionBusyUntilMs = 0L
        ultimateBusyUntilMs = 0L
        ultimateCooldownUntilMs = 0L
        pendingEnergySpendCount = 0
        pendingEnergyDecayAtMs = 0L
        pendingEnergyBaselineRaw = 0
        timeline?.reset()

        if (config.enableAttack && !attackHeld) {
            val pt = calibration.resolvedPointOf(ButtonKey.ATTACK, screenW, screenH)
            val (jx, jy) = jitterNorm(pt.nx, pt.ny, config.jitterPx, screenW, screenH)
            touchBackend.down(SLOT_ATTACK, jx, jy, rotationDeg)
            attackHeld = true
            lastAttackReassertMs = now
            actions.add("按住普攻")
        }
    }

    private fun exitCombat(touchBackend: TouchBackend) {
        reset(touchBackend)
        touchBackend.releaseAll()
    }

    private fun syncTimelineConfig(config: CombatConfig) {
        if (!config.enableEndAxis) {
            if (loadedShareCode.isNotEmpty()) {
                loadedShareCode = ""
                timeline = null
            }
            return
        }
        val code = config.endAxisShareCode.trim()
        if (code != loadedShareCode) {
            loadedShareCode = code
            if (code.isEmpty()) {
                timeline = null
            } else {
                val tl = EndAxisTimeline(blockFramesMap = blockFramesMap, clockMs = clockMs)
                timeline = if (tl.setTimelineCode(code).ok) tl else null
            }
        }
    }

    private fun canPickSkillOperator(modes: List<SkillMode>, activeCount: Int): Boolean {
        val n = activeCount.coerceIn(1, 4)
        for (i in 0 until n) {
            when (modes[i]) {
                SkillMode.NEVER -> continue
                SkillMode.ONCE -> if (!usedOnce[i]) return true
                SkillMode.CYCLE -> return true
            }
        }
        return false
    }

    private fun pickSkillOperator(modes: List<SkillMode>, activeCount: Int): Int? {
        val n = activeCount.coerceIn(1, 4)
        for (offset in 0 until n) {
            val candidate = ((skillCycleIndex - 1 + offset) % n + n) % n
            when (modes[candidate]) {
                SkillMode.NEVER -> continue
                SkillMode.ONCE -> {
                    if (usedOnce[candidate]) continue
                    usedOnce[candidate] = true
                }
                SkillMode.CYCLE -> {}
            }
            skillCycleIndex = candidate + 2
            return candidate + 1
        }
        return null
    }

    private fun tapButton(
        key: ButtonKey,
        slot: Int,
        config: CombatConfig,
        calibration: CalibrationProfile,
        screenW: Int,
        screenH: Int,
        rotationDeg: Int,
        touchBackend: TouchBackend,
        minDurationMs: Int = 25,
    ): Pair<Float, Float> {
        val pt = calibration.resolvedPointOf(key, screenW, screenH)
        val (jx, jy) = jitterNorm(pt.nx, pt.ny, config.jitterPx, screenW, screenH)
        val durJitter = if (config.tapJitterMs > 0) {
            random.nextInt(-config.tapJitterMs, config.tapJitterMs + 1)
        } else {
            0
        }
        val dur = (config.tapDurationMs + durJitter).coerceIn(minDurationMs, 300)
        touchBackend.tap(slot, jx, jy, dur, rotationDeg)
        return jx to jy
    }

    private fun holdButton(
        key: ButtonKey,
        slot: Int,
        holdMs: Int,
        config: CombatConfig,
        calibration: CalibrationProfile,
        screenW: Int,
        screenH: Int,
        rotationDeg: Int,
        touchBackend: TouchBackend,
    ): Pair<Float, Float> {
        val pt = calibration.resolvedPointOf(key, screenW, screenH)
        val (jx, jy) = jitterNorm(pt.nx, pt.ny, config.jitterPx, screenW, screenH)
        touchBackend.tap(slot, jx, jy, holdMs.coerceIn(200, 3000), rotationDeg)
        return jx to jy
    }

    private fun jitterNorm(nx: Float, ny: Float, jitterPx: Int, screenW: Int, screenH: Int): Pair<Float, Float> {
        if (jitterPx <= 0 || screenW <= 0 || screenH <= 0) return nx to ny
        val dx = (random.nextFloat() * 2f - 1f) * (jitterPx.toFloat() / screenW.toFloat())
        val dy = (random.nextFloat() * 2f - 1f) * (jitterPx.toFloat() / screenH.toFloat())
        return (nx + dx).coerceIn(0.01f, 0.99f) to (ny + dy).coerceIn(0.01f, 0.99f)
    }

    private fun skillButton(op: Int): ButtonKey = when (op) {
        1 -> ButtonKey.SKILL_1
        2 -> ButtonKey.SKILL_2
        3 -> ButtonKey.SKILL_3
        else -> ButtonKey.SKILL_4
    }

    private fun switchButton(op: Int): ButtonKey = when (op) {
        1 -> ButtonKey.SWITCH_1
        2 -> ButtonKey.SWITCH_2
        3 -> ButtonKey.SWITCH_3
        else -> ButtonKey.SWITCH_4
    }
}
