package com.endfield.combatassist.engine

/**
 * Compact, immutable telemetry snapshot for the in-game EndAxis floating timing indicator.
 * Emitted only while EndAxis timeline mode is enabled.
 */
enum class EndAxisHudPhase(val badgeText: String) {
    STANDBY("待机"),
    WAITING_SELECT("待触发"),
    RUNNING("执行中"),
    WAITING_RESOURCE("待条件"),
    HOLDING_ULTIMATE("大招中"),
    PAUSED("已冻结"),
    INVALID("未就绪"),
}

data class EndAxisHudActionItem(
    val operatorSlot: Int, // 1..4
    val isUltimate: Boolean,
    val noEnergyCost: Boolean,
    val triggerSec: Float,
    val etaSec: Float,
) {
    fun shortLabel(): String = "${operatorSlot}号${if (isUltimate) "大招" else "战技"}"
}

data class EndAxisHudSnapshot(
    val phase: EndAxisHudPhase,
    val title: String,
    val detailText: String,
    val elapsedSec: Float = 0f,
    val totalSec: Float = 0f,
    val completedSteps: Int = 0,
    val totalSteps: Int = 0,
    val nextAction: EndAxisHudActionItem? = null,
    val upcomingAction: EndAxisHudActionItem? = null,
) {
    val progress: Float
        get() = if (totalSec > 0.05f) (elapsedSec / totalSec).coerceIn(0f, 1f) else 0f
}
