package com.endfield.combatassist.model

/**
 * Exact class indices (0..21) from MaaEnd's autofightv13.onnx metadata.
 */
enum class DetectionLabel(val index: Int) {
    CHARACTER_COMBO_ACTIVE(0),
    CHARACTER_COMBO_EMPTY(1),
    CHARACTER_COMBO_FULL(2),
    CHARACTER_DIED(3),
    CHARACTER_HEALTH_DANGEROUS(4),
    CHARACTER_HEALTH_NORMAL(5),
    CHARACTER_LEVEL(6),
    CHARACTER_SELECT(7),
    END_SKILL_FULL(8),
    END_SKILL_FULL_ADB(9),
    ENEMY_ACCUMULATING_POWER(10),
    ENEMY_ATTACK_GROUND_CHARGING(11),
    ENEMY_ATTACK_GROUND_DODGE(12),
    ENEMY_BOSS_HEALTH(13),
    ENEMY_DODGE(14),
    ENEMY_FACING(15),
    ENEMY_LOCKED(16),
    ENEMY_TARGET(17),
    ENERGY_LEVEL_EMPTY(18),
    ENERGY_LEVEL_FULL(19),
    MENU_LIST(20),
    MENU_OPERATORS(21);

    companion object {
        private val byIndex = entries.associateBy { it.index }
        fun fromIndex(index: Int): DetectionLabel? = byIndex[index]
    }
}

/**
 * Bounding box in normalized [0..1] screen coordinates.
 */
data class DetectionBox(
    val label: DetectionLabel,
    val score: Float,
    val nx1: Float,
    val ny1: Float,
    val nx2: Float,
    val ny2: Float,
) {
    val cx: Float get() = (nx1 + nx2) * 0.5f
    val cy: Float get() = (ny1 + ny2) * 0.5f
    val nw: Float get() = (nx2 - nx1).coerceAtLeast(0f)
    val nh: Float get() = (ny2 - ny1).coerceAtLeast(0f)
}
