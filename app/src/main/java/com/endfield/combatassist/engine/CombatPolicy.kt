package com.endfield.combatassist.engine

import com.endfield.combatassist.model.AppConfig
import com.endfield.combatassist.model.ButtonKey
import com.endfield.combatassist.model.CalibrationProfile
import com.endfield.combatassist.model.SkillMode

/**
 * Tracks operator skill slot selection across CYCLE / ONCE / NEVER modes.
 */
class SkillRotationSelector {
    private var cycleIndex: Int = 1
    private val usedOnce = BooleanArray(4)

    fun reset() {
        cycleIndex = 1
        usedOnce.fill(false)
    }

    fun canPick(modes: List<SkillMode>, activeCount: Int, diedSlots: Set<Int> = emptySet()): Boolean {
        val n = minOf(activeCount, modes.size).coerceIn(0, 4)
        for (i in 0 until n) {
            if ((i + 1) in diedSlots) continue
            when (modes[i]) {
                SkillMode.NEVER -> continue
                SkillMode.ONCE -> if (!usedOnce[i]) return true
                SkillMode.CYCLE -> return true
            }
        }
        return false
    }

    fun pick(modes: List<SkillMode>, activeCount: Int, diedSlots: Set<Int> = emptySet()): Int? {
        val n = minOf(activeCount, modes.size).coerceIn(0, 4)
        if (n == 0) return null
        for (offset in 0 until n) {
            val candidate = ((cycleIndex - 1 + offset) % n + n) % n
            if ((candidate + 1) in diedSlots) continue
            when (modes[candidate]) {
                SkillMode.NEVER -> continue
                SkillMode.ONCE -> {
                    if (usedOnce[candidate]) continue
                    usedOnce[candidate] = true
                }
                SkillMode.CYCLE -> Unit
            }
            cycleIndex = candidate + 2
            return candidate + 1
        }
        return null
    }
}

sealed interface CombatAction {
    val key: ButtonKey
    val slot: Int
    val label: String

    data class Tap(
        override val key: ButtonKey,
        override val slot: Int,
        override val label: String,
        val minDurationMs: Int = 25,
        val busyMs: Long = CombatTimingDefaults.SKILL_BUSY_MS,
        val spendsEnergy: Boolean = false,
        val isDodge: Boolean = false,
        val isBreakPower: Boolean = false,
        val isCombo: Boolean = false,
        val isSkill: Boolean = false,
        val isSwitch: Boolean = false,
        val isLock: Boolean = false,
        val preemptsUltimate: Boolean = false,
    ) : CombatAction

    data class Hold(
        override val key: ButtonKey,
        override val slot: Int,
        val operatorSlot: Int,
        val holdMs: Int,
        override val label: String,
        val busyBufferMs: Long = CombatTimingDefaults.ULTIMATE_BUSY_BUFFER_MS,
        val cooldownBufferMs: Long = CombatTimingDefaults.ULTIMATE_COOLDOWN_BUFFER_MS,
        val consumesEndSkill: Boolean = true,
    ) : CombatAction
}

data class CombatPolicyContext(
    val nowMs: Long,
    val analyzer: DynamicScreenAnalyzer,
    val config: AppConfig,
    val calibration: CalibrationProfile,
    val screenW: Int,
    val screenH: Int,
    val activeCount: Int,
    val detectedCharacterCount: Int,
    val selectedOp: Int,
    val rawEnergy: Int,
    val energyLevel: Int,
    val comboFull: List<Int>,
    val endSkillReady: List<Int>,
    val diedSlots: Set<Int> = emptySet(),
    val lastDodgeAtMs: Long,
    val lastBreakAtMs: Long,
    val lastComboAtMs: Long,
    val lastSkillAtMs: Long,
    val lastSwitchAtMs: Long,
    val lastLockAtMs: Long,
    val actionBusyUntilMs: Long,
    val ultimateBusyUntilMs: Long,
    val ultimateCooldownUntilMs: Long,
    val dodgeRetryArmed: Boolean,
    val skillSelector: SkillRotationSelector,
)

data class PolicyDecision(
    val action: CombatAction? = null,
    val statusMessage: String? = null,
    val nextDodgeRetryArmed: Boolean? = null,
)

interface CombatPolicy {
    fun decide(ctx: CombatPolicyContext): PolicyDecision
    fun setExternalPaused(paused: Boolean) = Unit
    fun onUltimateCompleted() = Unit
    fun onUltimatePreempted() = Unit
    fun reset() = Unit
}

internal fun skillButtonForOperator(op: Int): ButtonKey = when (op) {
    1 -> ButtonKey.SKILL_1
    2 -> ButtonKey.SKILL_2
    3 -> ButtonKey.SKILL_3
    else -> ButtonKey.SKILL_4
}

internal fun switchButtonForOperator(op: Int): ButtonKey = when (op) {
    1 -> ButtonKey.SWITCH_1
    2 -> ButtonKey.SWITCH_2
    3 -> ButtonKey.SWITCH_3
    else -> ButtonKey.SWITCH_4
}
