package com.endfield.combatassist.engine

import com.endfield.combatassist.input.TouchBackend
import com.endfield.combatassist.model.AppConfig
import com.endfield.combatassist.model.ButtonKey
import com.endfield.combatassist.model.CalibrationProfile
import com.endfield.combatassist.model.CombatConfig
import com.endfield.combatassist.model.DetectionBox
import com.endfield.combatassist.model.InputConfig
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
    val endAxisHud: EndAxisHudSnapshot? = null,
)

/**
 * Foreground semi-auto combat orchestrator.
 * Delegates defensive decisions to [DefensiveOverride] and offensive strategy to
 * [FreeCombatPolicy] / [EndAxisCombatPolicy], enforcing mutual exclusion, pause propagation,
 * ultimate preemption recovery, and touch dispatch.
 */
class CombatEngine(
    private val analyzer: DynamicScreenAnalyzer,
    private val blockFramesMap: Map<String, Int> = emptyMap(),
    private val clockMs: () -> Long = { System.nanoTime() / 1_000_000L },
    private val random: Random = Random.Default,
    private val defensiveOverride: DefensiveOverride = DefensiveOverride(),
    private val freePolicy: CombatPolicy = FreeCombatPolicy(),
    private val endAxisPolicy: EndAxisCombatPolicy = EndAxisCombatPolicy(blockFramesMap, clockMs),
) {
    companion object {
        const val SLOT_DODGE = CombatTimingDefaults.SLOT_DODGE
        const val SLOT_COMBO = CombatTimingDefaults.SLOT_COMBO
        const val SLOT_SKILL = CombatTimingDefaults.SLOT_SKILL
        const val SLOT_ULTIMATE = CombatTimingDefaults.SLOT_ULTIMATE
        const val SLOT_ATTACK = CombatTimingDefaults.SLOT_ATTACK
        private const val NO_TIMESTAMP = -60_000L
    }

    private var state: CombatState = CombatState.IDLE
    private var pauseStartMs: Long = 0L
    private var lastFightHudSeenMs: Long = NO_TIMESTAMP
    private var lastVictoryExitAtMs: Long = NO_TIMESTAMP
    private var characterCount: Int = 0
    private val skillSelector = SkillRotationSelector()

    private var lastDodgeAtMs: Long = NO_TIMESTAMP
    private var dodgeRetryArmed: Boolean = false
    private var lastComboAtMs: Long = NO_TIMESTAMP
    private var lastBreakAtMs: Long = NO_TIMESTAMP
    private var lastSkillAtMs: Long = NO_TIMESTAMP
    private var lastSwitchAtMs: Long = NO_TIMESTAMP
    private var lastLockAtMs: Long = NO_TIMESTAMP
    private var actionBusyUntilMs: Long = NO_TIMESTAMP
    private var ultimateBusyUntilMs: Long = NO_TIMESTAMP
    private var ultimateCooldownUntilMs: Long = NO_TIMESTAMP

    private var pendingEnergySpendCount: Int = 0
    private var pendingEnergyDecayAtMs: Long = 0L
    private var pendingEnergyBaselineRaw: Int = 0

    private var attackHeld: Boolean = false
    private var lastAttackReassertMs: Long = NO_TIMESTAMP
    private var lastAttackPulseAtMs: Long = NO_TIMESTAMP

    fun reset(touchBackend: TouchBackend? = null) {
        analyzer.clear()
        state = CombatState.IDLE
        pauseStartMs = 0L
        lastFightHudSeenMs = NO_TIMESTAMP
        characterCount = 0
        skillSelector.reset()
        lastDodgeAtMs = NO_TIMESTAMP
        dodgeRetryArmed = false
        lastComboAtMs = NO_TIMESTAMP
        lastBreakAtMs = NO_TIMESTAMP
        lastSkillAtMs = NO_TIMESTAMP
        lastSwitchAtMs = NO_TIMESTAMP
        lastLockAtMs = NO_TIMESTAMP
        actionBusyUntilMs = NO_TIMESTAMP
        ultimateBusyUntilMs = NO_TIMESTAMP
        ultimateCooldownUntilMs = NO_TIMESTAMP
        pendingEnergySpendCount = 0
        pendingEnergyDecayAtMs = 0L
        pendingEnergyBaselineRaw = 0
        lastAttackReassertMs = NO_TIMESTAMP
        lastAttackPulseAtMs = NO_TIMESTAMP
        releaseAttackIfHeld(touchBackend)
        freePolicy.reset()
        endAxisPolicy.reset()
    }

    /** Backwards-compatible overload for legacy flat [CombatConfig]. */
    fun step(
        detections: List<DetectionBox>,
        screenW: Int,
        screenH: Int,
        rotationDeg: Int,
        config: CombatConfig,
        calibration: CalibrationProfile,
        touchBackend: TouchBackend,
    ): CombatStepOutcome = step(
        detections = detections,
        screenW = screenW,
        screenH = screenH,
        rotationDeg = rotationDeg,
        config = AppConfig.fromLegacy(config),
        calibration = calibration,
        touchBackend = touchBackend,
    )

    fun step(
        detections: List<DetectionBox>,
        screenW: Int,
        screenH: Int,
        rotationDeg: Int,
        config: AppConfig,
        calibration: CalibrationProfile,
        touchBackend: TouchBackend,
    ): CombatStepOutcome {
        val now = clockMs()
        analyzer.pushFrame(detections)
        val hasActiveTimeline = endAxisPolicy.syncShareCode(config.endAxis.enabled, config.endAxis.shareCode)
        val activePolicy: CombatPolicy = if (hasActiveTimeline) endAxisPolicy else freePolicy
        val slotName = config.endAxis.activeSlot?.name
        fun currentEndAxisHud(st: CombatState, ultHolding: Boolean = false): EndAxisHudSnapshot? =
            if (config.endAxis.enabled) endAxisPolicy.buildHudSnapshot(st, ultHolding, slotName) else null

        val actions = ArrayList<String>(4)
        var lastTapPt: Pair<Float, Float>? = null
        var lastTapLbl: String? = null
        val idleDelay = (1000L / config.inference.idleFps.coerceIn(5, 30)).coerceAtLeast(25L)
        val combatDelay = if (config.inference.combatFps <= 0) {
            0L
        } else {
            (1000L / config.inference.combatFps.coerceIn(10, 120)).coerceAtLeast(1L)
        }

        // 1. Entry / exit state machine
        if (state == CombatState.IDLE) {
            val inPostVictoryGrace = lastVictoryExitAtMs != NO_TIMESTAMP &&
                now - lastVictoryExitAtMs < CombatTimingDefaults.POST_EXIT_REENTRY_COOLDOWN_MS
            val canEnter = config.debug.forceCombatActive ||
                analyzer.hasImmediateCombatTrigger() ||
                (!inPostVictoryGrace && analyzer.isInCombatEntry())
            if (!canEnter) {
                return CombatStepOutcome(
                    state = CombatState.IDLE,
                    energyLevel = analyzer.getEnergyLevel(false),
                    characterCount = 0,
                    statusText = "等待进入战斗",
                    recommendedDelayMs = idleDelay,
                    triggeredActions = actions,
                    endAxisHud = currentEndAxisHud(CombatState.IDLE),
                )
            }
            enterCombat(now, config, calibration, rotationDeg, screenW, screenH, touchBackend, actions)
        }

        val selectedOp = analyzer.getSelectedOperator(calibration, screenW, screenH)
        // Active combat HUD is visible when combat HUD / operator selection is present.
        // Ultimate cutscenes and full-screen menus naturally hide all combat HUD elements -> PAUSED.
        // (Note: MENU_LIST / MENU_OPERATORS are always-on HUD shortcut icons in gameplay, NOT pause menus!)
        val inFightHud = config.debug.forceCombatActive ||
            analyzer.isInFightHud() ||
            selectedOp > 0

        val effectiveLastHudMs = max(lastFightHudSeenMs, analyzer.latestLiveFightHudSeenMs())
        if (!inFightHud) {
            if (pauseStartMs == 0L) pauseStartMs = now
            // Debounce brief (<280ms since last actual HUD detection) high-FPS VFX flashes so we do not flicker
            // PAUSED or drop held basic-attack combos, while genuine cutscenes/menus pause promptly at >=280ms.
            if (effectiveLastHudMs != NO_TIMESTAMP && now - effectiveLastHudMs < CombatTimingDefaults.PAUSE_CONFIRM_MS) {
                state = CombatState.COMBAT
                return CombatStepOutcome(
                    state = CombatState.COMBAT,
                    energyLevel = analyzer.getEnergyLevel(false),
                    characterCount = if (characterCount in 1..4) characterCount else 0,
                    statusText = if (actions.isNotEmpty()) actions.joinToString(" + ") else "战斗监控中",
                    recommendedDelayMs = combatDelay,
                    triggeredActions = actions,
                    endAxisHud = currentEndAxisHud(CombatState.COMBAT, now < ultimateBusyUntilMs),
                )
            }
            // Release held attack immediately on confirmed pause/menu/cutscene (H-E3)
            releaseAttackIfHeld(touchBackend)
            // Freeze EndAxis timeline clock during pause/cutscene (C1)
            activePolicy.setExternalPaused(true)
            if (now - pauseStartMs >= CombatTimingDefaults.PAUSE_TIMEOUT_MS) {
                exitCombat(touchBackend)
                return CombatStepOutcome(
                    state = CombatState.IDLE,
                    energyLevel = -1,
                    characterCount = 0,
                    statusText = "脱离战斗（HUD 超时）",
                    recommendedDelayMs = idleDelay,
                    triggeredActions = actions,
                    endAxisHud = currentEndAxisHud(CombatState.IDLE),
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
                endAxisHud = currentEndAxisHud(CombatState.PAUSED),
            )
        }

        pauseStartMs = 0L
        state = CombatState.COMBAT

        val comboFull = analyzer.getComboFullSlots(calibration, screenW, screenH)
        if (!config.debug.forceCombatActive &&
            analyzer.hasCharacterLevel() &&
            !analyzer.hasAnyEnemySignal() &&
            comboFull.isEmpty()
        ) {
            exitCombat(touchBackend)
            lastVictoryExitAtMs = now
            return CombatStepOutcome(
                state = CombatState.IDLE,
                energyLevel = -1,
                characterCount = 0,
                statusText = "战斗结束",
                recommendedDelayMs = idleDelay,
                triggeredActions = actions,
                endAxisHud = currentEndAxisHud(CombatState.IDLE),
            )
        }

        val detectedCount = analyzer.estimateCharacterCount(calibration, screenW, screenH)
        if (detectedCount > characterCount) {
            characterCount = detectedCount
        }
        val activeCount = if (characterCount in 1..4) characterCount else 4

        val rawEnergy = analyzer.getEnergyLevel(unusedOnly = false)
        val energyLevel = effectiveEnergy(rawEnergy, now)
        val endSkillReady = analyzer.getEndSkillReadySlots(
            unusedOnly = true,
            calibration = calibration,
            screenW = screenW,
            screenH = screenH,
        )
        val diedSlots = analyzer.getDiedSlots(
            calibration = calibration,
            screenW = screenW,
            screenH = screenH,
        ).toSet()

        val ultimateInFlight = now < ultimateBusyUntilMs
        // Keep EndAxis timeline paused while an ultimate hold is in flight (C1).
        activePolicy.setExternalPaused(ultimateInFlight)
        if (!ultimateInFlight) {
            activePolicy.onUltimateCompleted()
        }

        // Optional basic attack hold for multi-slot backends (skip reassert while ultimate hold is active, H-E3)
        if (!ultimateInFlight) {
            if (touchBackend.supportsConcurrentHold) {
                updateBasicAttackHold(now, config, calibration, screenW, screenH, rotationDeg, touchBackend, actions)
            } else if (attackHeld) {
                releaseAttackIfHeld(touchBackend)
            }
        }

        val policyCtx = CombatPolicyContext(
            nowMs = now,
            analyzer = analyzer,
            config = config,
            calibration = calibration,
            screenW = screenW,
            screenH = screenH,
            activeCount = activeCount,
            detectedCharacterCount = characterCount,
            selectedOp = selectedOp,
            rawEnergy = rawEnergy,
            energyLevel = energyLevel,
            comboFull = comboFull,
            endSkillReady = endSkillReady,
            diedSlots = diedSlots,
            lastDodgeAtMs = lastDodgeAtMs,
            lastBreakAtMs = lastBreakAtMs,
            lastComboAtMs = lastComboAtMs,
            lastSkillAtMs = lastSkillAtMs,
            lastSwitchAtMs = lastSwitchAtMs,
            lastLockAtMs = lastLockAtMs,
            actionBusyUntilMs = actionBusyUntilMs,
            ultimateBusyUntilMs = ultimateBusyUntilMs,
            ultimateCooldownUntilMs = ultimateCooldownUntilMs,
            dodgeRetryArmed = dodgeRetryArmed,
            skillSelector = skillSelector,
        )

        var statusMsg = when {
            config.endAxis.enabled && !hasActiveTimeline && !endAxisPolicy.lastLoadError.isNullOrBlank() ->
                "排轴异常已降级自由战斗: ${endAxisPolicy.lastLoadError}"
            analyzer.isEnemyGroundCharging() -> "监测到地面范围蓄力预警"
            else -> "战斗监控中"
        }

        // Layer 1 (P0): Defensive dodge (may preempt active ultimate hold)
        val dodgeDecision = defensiveOverride.decideDodge(policyCtx)
        if (dodgeDecision != null) {
            dodgeDecision.nextDodgeRetryArmed?.let { dodgeRetryArmed = it }
            dodgeDecision.action?.let { act ->
                val pt = dispatchAction(
                    action = act,
                    now = now,
                    rawEnergy = rawEnergy,
                    inputConfig = config.input,
                    calibration = calibration,
                    screenW = screenW,
                    screenH = screenH,
                    rotationDeg = rotationDeg,
                    touchBackend = touchBackend,
                    activePolicy = activePolicy,
                )
                lastTapPt = pt
                lastTapLbl = act.label
                actions.add(act.label)
            }
        } else if (ultimateInFlight) {
            // Protect ultimate long-press from any overlapping non-dodge taps
            return CombatStepOutcome(
                state = CombatState.COMBAT,
                energyLevel = energyLevel,
                characterCount = activeCount,
                statusText = "释放终结技长按中",
                recommendedDelayMs = combatDelay,
                triggeredActions = actions,
                endAxisHud = currentEndAxisHud(CombatState.COMBAT, ultHolding = true),
            )
        } else {
            // Layer 2 (P1): Defensive break-power, then Layer 3 (P2-P5): Active offensive policy
            val decision = defensiveOverride.decideBreakPower(policyCtx)
                ?: activePolicy.decide(policyCtx)

            decision.statusMessage?.let { statusMsg = it }
            decision.action?.let { act ->
                val pt = dispatchAction(
                    action = act,
                    now = now,
                    rawEnergy = rawEnergy,
                    inputConfig = config.input,
                    calibration = calibration,
                    screenW = screenW,
                    screenH = screenH,
                    rotationDeg = rotationDeg,
                    touchBackend = touchBackend,
                    activePolicy = activePolicy,
                )
                lastTapPt = pt
                lastTapLbl = act.label
                actions.add(act.label)
                if (act is CombatAction.Hold) {
                    activePolicy.setExternalPaused(true)
                }
            }
        }

        // Single-gesture backends (AccessibilityService) cannot hold basic attack concurrently with skills;
        // pulse non-blocking short taps on idle offensive ticks so basic attack combos chain reliably.
        if (!touchBackend.supportsConcurrentHold &&
            config.combat.enableAttack &&
            lastTapPt == null &&
            now >= ultimateBusyUntilMs &&
            now >= actionBusyUntilMs &&
            now - lastAttackPulseAtMs >= CombatTimingDefaults.ACCESSIBILITY_ATTACK_INTERVAL_MS
        ) {
            val pt = calibration.resolvedPointOf(ButtonKey.ATTACK, screenW, screenH)
            val (jx, jy) = jitterNorm(pt.nx, pt.ny, config.input.jitterPx, screenW, screenH)
            touchBackend.tap(
                slot = SLOT_ATTACK,
                nx = jx,
                ny = jy,
                durationMs = CombatTimingDefaults.ACCESSIBILITY_ATTACK_TAP_MS,
                rotationDeg = rotationDeg,
            )
            lastAttackPulseAtMs = now
            lastTapPt = jx to jy
            lastTapLbl = "普攻"
            actions.add("连点普攻")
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
            endAxisHud = currentEndAxisHud(CombatState.COMBAT, now < ultimateBusyUntilMs),
        )
    }

    private fun dispatchAction(
        action: CombatAction,
        now: Long,
        rawEnergy: Int,
        inputConfig: InputConfig,
        calibration: CalibrationProfile,
        screenW: Int,
        screenH: Int,
        rotationDeg: Int,
        touchBackend: TouchBackend,
        activePolicy: CombatPolicy,
    ): Pair<Float, Float> = when (action) {
        is CombatAction.Tap -> {
            if (action.preemptsUltimate && now < ultimateBusyUntilMs) {
                touchBackend.up(SLOT_ULTIMATE)
                ultimateBusyUntilMs = NO_TIMESTAMP
                // Clear ultimate cooldown too so an aborted ultimate isn't locked out for 2.4s (C3).
                ultimateCooldownUntilMs = NO_TIMESTAMP
                activePolicy.onUltimatePreempted()
                activePolicy.setExternalPaused(false)
            }
            val pt = tapButton(
                key = action.key,
                slot = action.slot,
                inputConfig = inputConfig,
                calibration = calibration,
                screenW = screenW,
                screenH = screenH,
                rotationDeg = rotationDeg,
                touchBackend = touchBackend,
                minDurationMs = action.minDurationMs,
            )
            if (action.spendsEnergy) recordOptimisticEnergySpend(rawEnergy, now)
            if (action.isDodge) lastDodgeAtMs = now
            if (action.isBreakPower) lastBreakAtMs = now
            if (action.isCombo) lastComboAtMs = now
            if (action.isSkill) lastSkillAtMs = now
            if (action.isSwitch) lastSwitchAtMs = now
            if (action.isLock) lastLockAtMs = now
            actionBusyUntilMs = max(actionBusyUntilMs, now + action.busyMs)
            pt
        }

        is CombatAction.Hold -> {
            // Clamp once so hold duration and busy/cooldown timers always agree (M8).
            val clampedHoldMs = action.holdMs.coerceIn(200, 3000)
            val pt = holdButton(
                key = action.key,
                slot = action.slot,
                holdMs = clampedHoldMs,
                inputConfig = inputConfig,
                calibration = calibration,
                screenW = screenW,
                screenH = screenH,
                rotationDeg = rotationDeg,
                touchBackend = touchBackend,
            )
            if (action.consumesEndSkill) {
                // Slot-scoped consumption preserves other party members' ready ultimates (H-E4).
                analyzer.markEndSkillSlotUsed(action.operatorSlot, calibration, screenW, screenH)
            }
            ultimateBusyUntilMs = now + clampedHoldMs + action.busyBufferMs
            ultimateCooldownUntilMs = now + clampedHoldMs + action.cooldownBufferMs
            pt
        }
    }

    private fun releaseAttackIfHeld(touchBackend: TouchBackend?) {
        if (attackHeld) {
            touchBackend?.up(SLOT_ATTACK)
            attackHeld = false
        }
    }

    private fun updateBasicAttackHold(
        now: Long,
        config: AppConfig,
        calibration: CalibrationProfile,
        screenW: Int,
        screenH: Int,
        rotationDeg: Int,
        touchBackend: TouchBackend,
        actions: MutableList<String>,
    ) {
        if (config.combat.enableAttack) {
            if (!attackHeld) {
                val pt = calibration.resolvedPointOf(ButtonKey.ATTACK, screenW, screenH)
                val (jx, jy) = jitterNorm(pt.nx, pt.ny, config.input.jitterPx, screenW, screenH)
                touchBackend.down(SLOT_ATTACK, jx, jy, rotationDeg)
                attackHeld = true
                lastAttackReassertMs = now
                actions.add("按住普攻")
            } else if (now - lastAttackReassertMs >= CombatTimingDefaults.ATTACK_REASSERT_MS) {
                val pt = calibration.resolvedPointOf(ButtonKey.ATTACK, screenW, screenH)
                val (jx, jy) = jitterNorm(pt.nx, pt.ny, config.input.jitterPx, screenW, screenH)
                touchBackend.up(SLOT_ATTACK)
                touchBackend.down(SLOT_ATTACK, jx, jy, rotationDeg)
                lastAttackReassertMs = now
                actions.add("补按普攻")
            }
        } else {
            releaseAttackIfHeld(touchBackend)
        }
    }

    private fun effectiveEnergy(rawEnergy: Int, now: Long): Int {
        if (rawEnergy < 0) {
            pendingEnergySpendCount = 0
            pendingEnergyBaselineRaw = 0
            return -1
        }
        if (pendingEnergySpendCount > 0) {
            if (now >= pendingEnergyDecayAtMs) {
                pendingEnergySpendCount = 0
                pendingEnergyBaselineRaw = 0
            } else if (rawEnergy < pendingEnergyBaselineRaw) {
                // Proportional decrement preserves second pending spend during back-to-back casts (H-E5).
                val observedDrop = pendingEnergyBaselineRaw - rawEnergy
                pendingEnergySpendCount = (pendingEnergySpendCount - observedDrop).coerceAtLeast(0)
                pendingEnergyBaselineRaw = if (pendingEnergySpendCount > 0) rawEnergy else 0
            }
        }
        return (rawEnergy - pendingEnergySpendCount).coerceAtLeast(0)
    }

    private fun recordOptimisticEnergySpend(rawEnergy: Int, now: Long) {
        if (pendingEnergySpendCount == 0 || rawEnergy > pendingEnergyBaselineRaw) {
            pendingEnergyBaselineRaw = rawEnergy.coerceAtLeast(0)
        }
        pendingEnergySpendCount++
        pendingEnergyDecayAtMs = now + CombatTimingDefaults.ENERGY_OPTIMISTIC_DECAY_MS
    }

    private fun enterCombat(
        now: Long,
        config: AppConfig,
        calibration: CalibrationProfile,
        rotationDeg: Int,
        screenW: Int,
        screenH: Int,
        touchBackend: TouchBackend,
        actions: MutableList<String>,
    ) {
        state = CombatState.COMBAT
        pauseStartMs = 0L
        lastFightHudSeenMs = now
        characterCount = 0
        skillSelector.reset()
        lastDodgeAtMs = NO_TIMESTAMP
        dodgeRetryArmed = false
        lastComboAtMs = NO_TIMESTAMP
        lastBreakAtMs = NO_TIMESTAMP
        lastSkillAtMs = NO_TIMESTAMP
        lastSwitchAtMs = NO_TIMESTAMP
        lastLockAtMs = NO_TIMESTAMP
        actionBusyUntilMs = NO_TIMESTAMP
        ultimateBusyUntilMs = NO_TIMESTAMP
        ultimateCooldownUntilMs = NO_TIMESTAMP
        pendingEnergySpendCount = 0
        pendingEnergyDecayAtMs = 0L
        pendingEnergyBaselineRaw = 0
        lastAttackPulseAtMs = NO_TIMESTAMP
        freePolicy.reset()
        endAxisPolicy.reset()

        if (config.combat.enableAttack && touchBackend.supportsConcurrentHold && !attackHeld) {
            val pt = calibration.resolvedPointOf(ButtonKey.ATTACK, screenW, screenH)
            val (jx, jy) = jitterNorm(pt.nx, pt.ny, config.input.jitterPx, screenW, screenH)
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

    private fun tapButton(
        key: ButtonKey,
        slot: Int,
        inputConfig: InputConfig,
        calibration: CalibrationProfile,
        screenW: Int,
        screenH: Int,
        rotationDeg: Int,
        touchBackend: TouchBackend,
        minDurationMs: Int = 25,
    ): Pair<Float, Float> {
        val pt = calibration.resolvedPointOf(key, screenW, screenH)
        val (jx, jy) = jitterNorm(pt.nx, pt.ny, inputConfig.jitterPx, screenW, screenH)
        val durJitter = if (inputConfig.tapJitterMs > 0) {
            random.nextInt(-inputConfig.tapJitterMs, inputConfig.tapJitterMs + 1)
        } else {
            0
        }
        val dur = (inputConfig.tapDurationMs + durJitter).coerceIn(minDurationMs, 300)
        touchBackend.tap(slot, jx, jy, dur, rotationDeg)
        return jx to jy
    }

    private fun holdButton(
        key: ButtonKey,
        slot: Int,
        holdMs: Int,
        inputConfig: InputConfig,
        calibration: CalibrationProfile,
        screenW: Int,
        screenH: Int,
        rotationDeg: Int,
        touchBackend: TouchBackend,
    ): Pair<Float, Float> {
        val pt = calibration.resolvedPointOf(key, screenW, screenH)
        val (jx, jy) = jitterNorm(pt.nx, pt.ny, inputConfig.jitterPx, screenW, screenH)
        touchBackend.tap(slot, jx, jy, holdMs, rotationDeg)
        return jx to jy
    }

    private fun jitterNorm(nx: Float, ny: Float, jitterPx: Int, screenW: Int, screenH: Int): Pair<Float, Float> {
        if (jitterPx <= 0 || screenW <= 0 || screenH <= 0) return nx to ny
        val dx = (random.nextFloat() * 2f - 1f) * (jitterPx.toFloat() / screenW.toFloat())
        val dy = (random.nextFloat() * 2f - 1f) * (jitterPx.toFloat() / screenH.toFloat())
        return (nx + dx).coerceIn(0.01f, 0.99f) to (ny + dy).coerceIn(0.01f, 0.99f)
    }
}
