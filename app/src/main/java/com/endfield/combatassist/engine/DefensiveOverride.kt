package com.endfield.combatassist.engine

import com.endfield.combatassist.model.ButtonKey

/**
 * Highest-priority defensive interceptor layered above every offensive CombatPolicy.
 * Handles P0 Auto Dodge (can preempt active ultimate hold) and P1 Break Enemy Accumulating Power.
 */
class DefensiveOverride {

    fun decideDodge(ctx: CombatPolicyContext): PolicyDecision? {
        val combat = ctx.config.combat
        if (!combat.enableDodge) return null

        val now = ctx.nowMs
        val analyzer = ctx.analyzer
        val effectiveDodgeCd = combat.dodgeCooldownMs.coerceAtLeast(120L)
        val canBreakWithSkill = combat.enableBreakPower &&
            ctx.energyLevel >= 1 &&
            ctx.skillSelector.canPick(combat.skillModes(), ctx.activeCount, ctx.diedSlots)
        val accumDur = analyzer.accumPowerActiveDurationMs()
        val accumStart = analyzer.accumPowerCurrentWaveStartMs()
        val triedBreakThisWave = accumStart > 0L && ctx.lastBreakAtMs >= accumStart
        val shouldFallbackDodgeAccum = analyzer.canDodgeAccumPowerFallback() && (
            (accumDur >= CombatTimingDefaults.ACCUM_NO_BREAK_DODGE_MS && !canBreakWithSkill) ||
                (accumDur >= CombatTimingDefaults.ACCUM_UNBROKEN_DODGE_MS &&
                    triedBreakThisWave &&
                    now - ctx.lastBreakAtMs >= CombatTimingDefaults.ACCUM_UNBROKEN_DODGE_MS)
            )

        var nextRetryArmed: Boolean? = null
        val dodgeLabel = when {
            now - ctx.lastDodgeAtMs >= effectiveDodgeCd &&
                analyzer.hasUnconsumedImmediateDodge(combat.enableDodgeCompat) -> {
                analyzer.consumeImmediateDodgeSignals()
                nextRetryArmed = true
                "闪避"
            }

            ctx.dodgeRetryArmed &&
                effectiveDodgeCd <= 300L &&
                (now - ctx.lastDodgeAtMs in CombatTimingDefaults.DODGE_FOLLOWUP_RETRY_MS..(effectiveDodgeCd + 120L)) &&
                analyzer.hasLiveFlashEnemyDodgeOnLatestFrame(combat.enableDodgeCompat) -> {
                analyzer.consumeImmediateDodgeSignals()
                nextRetryArmed = false
                "闪避(补发)"
            }

            now - ctx.lastDodgeAtMs >= effectiveDodgeCd &&
                analyzer.shouldDodgeGroundCharging() -> {
                analyzer.markGroundChargingDodged()
                nextRetryArmed = false
                "闪避(地面蓄力)"
            }

            now - ctx.lastDodgeAtMs >= effectiveDodgeCd &&
                shouldFallbackDodgeAccum -> {
                analyzer.markAccumPowerDodged()
                nextRetryArmed = false
                "闪避(蓄力兜底)"
            }

            else -> null
        } ?: return null

        return PolicyDecision(
            action = CombatAction.Tap(
                key = ButtonKey.DODGE,
                slot = CombatTimingDefaults.SLOT_DODGE,
                label = dodgeLabel,
                minDurationMs = CombatTimingDefaults.DODGE_MIN_HOLD_MS,
                busyMs = CombatTimingDefaults.DODGE_RECOVERY_MS,
                isDodge = true,
                preemptsUltimate = true,
            ),
            nextDodgeRetryArmed = nextRetryArmed,
        )
    }

    fun decideBreakPower(ctx: CombatPolicyContext): PolicyDecision? {
        val combat = ctx.config.combat
        val now = ctx.nowMs
        if (now < ctx.actionBusyUntilMs) return null
        if (!combat.enableBreakPower || ctx.energyLevel < 1) return null
        if (now - ctx.lastBreakAtMs < CombatTimingDefaults.BREAK_COOLDOWN_MS) return null
        if (!ctx.analyzer.isEnemyAccumulatingPower(unusedOnly = false)) return null

        val picked = ctx.skillSelector.pick(combat.skillModes(), ctx.activeCount, ctx.diedSlots) ?: return null
        return PolicyDecision(
            action = CombatAction.Tap(
                key = skillButtonForOperator(picked),
                slot = CombatTimingDefaults.SLOT_SKILL,
                label = "打断蓄力(技$picked)",
                busyMs = CombatTimingDefaults.SKILL_BUSY_MS,
                spendsEnergy = true,
                isBreakPower = true,
                isSkill = true,
            ),
        )
    }
}
