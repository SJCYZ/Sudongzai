package com.endfield.combatassist.engine

/**
 * Centralized combat engine timing and cooldown constants.
 */
object CombatTimingDefaults {
    const val SLOT_DODGE = 0
    const val SLOT_COMBO = 1
    const val SLOT_SKILL = 2
    const val SLOT_ULTIMATE = 3
    const val SLOT_ATTACK = 4

    const val PAUSE_CONFIRM_MS = 280L
    const val PAUSE_TIMEOUT_MS = 10_000L
    const val POST_EXIT_REENTRY_COOLDOWN_MS = 600L
    const val ATTACK_REASSERT_MS = 5_000L
    const val ACCESSIBILITY_ATTACK_INTERVAL_MS = 210L
    const val ACCESSIBILITY_ATTACK_TAP_MS = 45
    const val BREAK_COOLDOWN_MS = 600L
    const val SKILL_COOLDOWN_MS = 450L
    const val SWITCH_COOLDOWN_MS = 800L
    const val LOCK_COOLDOWN_MS = 1_800L
    const val LOCK_LOST_CONFIRM_MS = 1_100L
    const val DODGE_RECOVERY_MS = 260L
    const val DODGE_FOLLOWUP_RETRY_MS = 170L
    const val DODGE_WAVE_REPEAT_MS = 650L
    const val DODGE_MIN_HOLD_MS = 55
    const val ACCUM_NO_BREAK_DODGE_MS = 260L
    const val ACCUM_UNBROKEN_DODGE_MS = 380L
    const val SKILL_BUSY_MS = 180L
    const val COMBO_BUSY_MS = 150L
    const val LOCK_BUSY_MS = 120L
    const val ENERGY_OPTIMISTIC_DECAY_MS = 280L
    const val ULTIMATE_BUSY_BUFFER_MS = 120L
    const val ULTIMATE_COOLDOWN_BUFFER_MS = 900L
}
