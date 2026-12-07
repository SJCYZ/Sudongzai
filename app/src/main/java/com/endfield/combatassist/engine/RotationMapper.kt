package com.endfield.combatassist.engine

/**
 * Maps screen-space normalized coordinates [0..1] (current UI orientation)
 * to raw physical touchscreen panel normalized coordinates [0..1],
 * matching touch_mixer.cpp::mapNormalizedToPanel.
 */
object RotationMapper {

    fun mapToPanel(nx: Float, ny: Float, rotationDeg: Int): Pair<Float, Float> {
        val x = nx.coerceIn(0f, 1f)
        val y = ny.coerceIn(0f, 1f)
        return when (normalizeRotation(rotationDeg)) {
            90 -> (1f - y) to x
            180 -> (1f - x) to (1f - y)
            270 -> y to (1f - x)
            else -> x to y
        }
    }

    fun normalizeRotation(rotationDeg: Int): Int {
        val m = ((rotationDeg % 360) + 360) % 360
        return when (m) {
            90, 180, 270 -> m
            else -> 0
        }
    }
}
