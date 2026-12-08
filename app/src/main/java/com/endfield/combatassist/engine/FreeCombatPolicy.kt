package com.endfield.combatassist.engine

import com.endfield.combatassist.model.ButtonKey

/**
 * Shared P2 Combo, P3 Dangerous-HP Switch, and P5 Target Lock helpers used by offensive policies.
 */
internal object SharedSupportRules {

    fun decideComboOrSwitch(ctx: CombatPolicyContext): PolicyDecision? {
        val combat = ctx.config.combat
        val now = ctx.nowMs
        if (now < ctx.actionBusyUntilMs) return null

        // P2: Auto Combo
        if (combat.enableCombo &&
            now - ctx.lastComboAtMs >= combat.comboCooldownMs &&
            ctx.analyzer.isComboActive()
        ) {
            return PolicyDecision(
                action = CombatAction.Tap(
                    key = ButtonKey.COMBO,
                    slot = CombatTimingDefaults.SLOT_COMBO,
                    label = "连携",
                    busyMs = CombatTimingDefaults.COMBO_BUSY_MS,
                    isCombo = true,
                ),
            )
        }

        // P3: Optional dangerous HP switch
        if (combat.enableHealthSwitch &&
            ctx.selectedOp > 0 &&
            now - ctx.lastSwitchAtMs >= CombatTimingDefaults.SWITCH_COOLDOWN_MS
        ) {
            val dangerous = ctx.analyzer.getHealthDangerousSlots(ctx.calibration, ctx.screenW, ctx.screenH)
            val normal = ctx.analyzer.getHealthNormalSlots(ctx.calibration, ctx.screenW, ctx.screenH)
            val targetOp = normal.firstOrNull { it != ctx.selectedOp && it !in ctx.diedSlots }
            if (ctx.selectedOp in dangerous && targetOp != null) {
                return PolicyDecision(
                    action = CombatAction.Tap(
                        key = switchButtonForOperator(targetOp),
                        slot = CombatTimingDefaults.SLOT_SKILL,
                        label = "残血切${targetOp}号",
                        busyMs = CombatTimingDefaults.SKILL_BUSY_MS,
                        isSwitch = true,
                    ),
                )
            }
        }

        return null
    }

    fun decideTargetLock(ctx: CombatPolicyContext): PolicyDecision? {
        val combat = ctx.config.combat
        val now = ctx.nowMs
        if (now < ctx.actionBusyUntilMs) return null
        if (!combat.enableLockTarget) return null
        if (!ctx.analyzer.hasAnyEnemySignal()) return null
        if (ctx.analyzer.isEnemyLockedOrRecentlySeen(CombatTimingDefaults.LOCK_LOST_CONFIRM_MS)) return null
        if (now - ctx.lastLockAtMs < CombatTimingDefaults.LOCK_COOLDOWN_MS) return null

        return PolicyDecision(
            action = CombatAction.Tap(
                key = ButtonKey.LOCK,
                slot = CombatTimingDefaults.SLOT_SKILL,
                label = "锁定",
                busyMs = CombatTimingDefaults.LOCK_BUSY_MS,
                isLock = true,
            ),
        )
    }
}

/**
 * Default free-combat offensive strategy when EndAxis timeline mode is disabled.
 */
class FreeCombatPolicy : CombatPolicy {

    override fun decide(ctx: CombatPolicyContext): PolicyDecision {
        SharedSupportRules.decideComboOrSwitch(ctx)?.let { return it }

        val combat = ctx.config.combat
        val now = ctx.nowMs
        if (now >= ctx.actionBusyUntilMs) {
            // P4a: Ultimate
            if (combat.enableEndSkill &&
                ctx.endSkillReady.isNotEmpty() &&
                now >= ctx.ultimateCooldownUntilMs
            ) {
                val validOp = ctx.endSkillReady.firstOrNull { it in 1..ctx.activeCount && it !in ctx.diedSlots }
                if (validOp != null) {
                    return PolicyDecision(
                        action = CombatAction.Hold(
                            key = skillButtonForOperator(validOp),
                            slot = CombatTimingDefaults.SLOT_ULTIMATE,
                            operatorSlot = validOp,
                            holdMs = combat.ultimateHoldMs.toInt(),
                            label = "终结技$validOp",
                        ),
                    )
                }
            }

            // P4b: Operator skill respecting reserve energy level
            if (combat.enableSkill &&
                ctx.energyLevel > combat.reserveSkillLevel &&
                now - ctx.lastSkillAtMs >= CombatTimingDefaults.SKILL_COOLDOWN_MS
            ) {
                val picked = ctx.skillSelector.pick(combat.skillModes(), ctx.activeCount, ctx.diedSlots)
                if (picked != null) {
                    return PolicyDecision(
                        action = CombatAction.Tap(
                            key = skillButtonForOperator(picked),
                            slot = CombatTimingDefaults.SLOT_SKILL,
                            label = "战技$picked",
                            busyMs = CombatTimingDefaults.SKILL_BUSY_MS,
                            spendsEnergy = true,
                            isSkill = true,
                        ),
                    )
                }
            }
        }

        SharedSupportRules.decideTargetLock(ctx)?.let { return it }
        return PolicyDecision()
    }
}
