package com.endfield.combatassist.model

import kotlinx.serialization.Serializable
import kotlin.math.abs

enum class ButtonKey(
    val shortLabel: String,
    val displayName: String,
    val isCore: Boolean = true,
) {
    DODGE("闪", "闪避", true),
    COMBO("连", "连携技", true),
    SKILL_1("技1", "1号战技/终结技", true),
    SKILL_2("技2", "2号战技/终结技", true),
    SKILL_3("技3", "3号战技/终结技", true),
    SKILL_4("技4", "4号战技/终结技", true),
    SWITCH_1("切1", "切1号干员", false),
    SWITCH_2("切2", "切2号干员", false),
    SWITCH_3("切3", "切3号干员", false),
    SWITCH_4("切4", "切4号干员", false),
    LOCK("锁", "锁定目标", false),
    ATTACK("攻", "普攻按钮", false),
}

@Serializable
data class NormPoint(
    val nx: Float,
    val ny: Float,
)

@Serializable
data class CalibrationProfile(
    val points: Map<ButtonKey, NormPoint> = defaultPoints(),
    val customizedKeys: Set<ButtonKey> = emptySet(),
) {
    fun pointOf(key: ButtonKey): NormPoint = points[key] ?: DEFAULT_POINTS.getValue(key)

    /**
     * Resolves button coordinates for the active screen aspect ratio.
     * User-calibrated keys are returned verbatim; uncustomized keys are anchored to the
     * right edge and scaled uniformly by screen height from MaaEnd's 1280x720 baseline.
     */
    fun resolvedPointOf(key: ButtonKey, screenW: Int, screenH: Int): NormPoint {
        val saved = pointOf(key)
        val def = DEFAULT_POINTS.getValue(key)
        val isLegacyCustomized = abs(saved.nx - def.nx) > 1e-4f || abs(saved.ny - def.ny) > 1e-4f
        if (key in customizedKeys || isLegacyCustomized) {
            return saved
        }
        if (screenW <= 0 || screenH <= 0 || screenW <= screenH) {
            return def
        }
        // >= 16:9 landscape phones (16:9, 19.5:9, 20:9, 21:9): right-anchored uniform height scaling.
        if (screenW.toLong() * 9L >= screenH.toLong() * 16L) {
            val x720 = def.nx * 1280f
            val rightOffsetH = (1280f - x720) / 720f
            val nx = (1f - rightOffsetH * (screenH.toFloat() / screenW.toFloat())).coerceIn(0.05f, 0.98f)
            return NormPoint(nx, def.ny)
        }
        // < 16:9 landscape tablets / unfolded foldables (16:10, 4:3, ~1.2:1): uniform width scaling,
        // top-anchoring top-right operator cards and bottom-anchoring bottom-right combat controls.
        val wOverH = screenW.toFloat() / screenH.toFloat()
        val isTopAnchored = key == ButtonKey.SWITCH_1 ||
            key == ButtonKey.SWITCH_2 ||
            key == ButtonKey.SWITCH_3 ||
            key == ButtonKey.SWITCH_4
        val ny = if (isTopAnchored) {
            ((def.ny * 720f / 1280f) * wOverH).coerceIn(0.02f, 0.98f)
        } else {
            (1f - (((1f - def.ny) * 720f / 1280f) * wOverH)).coerceIn(0.02f, 0.98f)
        }
        return NormPoint(def.nx, ny)
    }

    fun withPoint(key: ButtonKey, nx: Float, ny: Float): CalibrationProfile = copy(
        points = points + (key to NormPoint(nx.coerceIn(0.01f, 0.99f), ny.coerceIn(0.01f, 0.99f))),
        customizedKeys = customizedKeys + key,
    )

    companion object {
        /**
         * Initial defaults normalized from MaaEnd's 1280x720 resource_adb Action.json.
         * Uncalibrated devices derive aspect-ratio-adjusted right-anchored coordinates via resolvedPointOf.
         */
        private val DEFAULT_POINTS: Map<ButtonKey, NormPoint> = mapOf(
            ButtonKey.DODGE to NormPoint(1169f / 1280f, 625f / 720f),
            ButtonKey.COMBO to NormPoint(874f / 1280f, 423f / 720f),
            ButtonKey.SKILL_1 to NormPoint(926f / 1280f, 629f / 720f),
            ButtonKey.SKILL_2 to NormPoint(911f / 1280f, 525f / 720f),
            ButtonKey.SKILL_3 to NormPoint(975f / 1280f, 439f / 720f),
            ButtonKey.SKILL_4 to NormPoint(1072f / 1280f, 412f / 720f),
            ButtonKey.SWITCH_1 to NormPoint(913f / 1280f, 110f / 720f),
            ButtonKey.SWITCH_2 to NormPoint(1004f / 1280f, 110f / 720f),
            ButtonKey.SWITCH_3 to NormPoint(1102f / 1280f, 109f / 720f),
            ButtonKey.SWITCH_4 to NormPoint(1196f / 1280f, 111f / 720f),
            ButtonKey.LOCK to NormPoint(817f / 1280f, 648f / 720f),
            ButtonKey.ATTACK to NormPoint(1051f / 1280f, 554f / 720f),
        )

        fun defaultPoints(): Map<ButtonKey, NormPoint> = DEFAULT_POINTS
    }
}
