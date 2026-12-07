package com.endfield.combatassist.vision

import com.endfield.combatassist.model.DetectionLabel

internal object DetectorShape {
    val channels = 4 + DetectionLabel.entries.size

    fun inputDimensions(shape: LongArray): Pair<Int, Int> {
        require(shape.size == 4 && (shape[0] == 1L || shape[0] < 0) && (shape[1] == 3L || shape[1] < 0)) {
            "模型输入应为 [1,3,H,W]，实际为 ${shape.contentToString()}"
        }
        fun dimension(axis: Long): Int {
            if (axis < 0) return OnnxDetector.INPUT_SIZE
            require(axis in 128L..1920L) { "图像输入尺寸超出支持范围: $axis" }
            return axis.toInt()
        }
        return dimension(shape[3]) to dimension(shape[2])
    }

    fun validateOutput(shape: LongArray, allowDynamic: Boolean) {
        fun matches(actual: Long, expected: Int) = actual == expected.toLong() || (allowDynamic && actual < 0)
        // Maximum YOLO11 anchors across the stride-8, 16 and 32 heads at 1920 × 1920.
        val maxAnchors = 240 * 240 + 120 * 120 + 60 * 60
        require(shape.size == 3 && matches(shape[0], 1) && matches(shape[1], channels) &&
            (shape[2] in 1L..maxAnchors.toLong() || (allowDynamic && shape[2] < 0))) {
            "模型检测输出应为 [1,$channels,N]，实际为 ${shape.contentToString()}"
        }
    }
}
