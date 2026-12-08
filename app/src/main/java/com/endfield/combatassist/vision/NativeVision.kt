package com.endfield.combatassist.vision

import java.nio.ByteBuffer
import java.nio.FloatBuffer

object NativeVision {
    init {
        System.loadLibrary("vision_native")
    }

    external fun nativeRgbaToYoloTensor(
        rgbaBuffer: ByteBuffer,
        width: Int,
        height: Int,
        rowStride: Int,
        pixelStride: Int,
        outNchwBuffer: FloatBuffer,
        targetW: Int,
        targetH: Int,
        fillPadding: Boolean,
        outLetterboxMeta: FloatArray,
        maskNormRect: FloatArray? = null,
    )

    external fun nativeDecodeYolo11(
        outputBuffer: FloatBuffer,
        numClasses: Int,
        numAnchors: Int,
        confThreshold: Float,
        iouThreshold: Float,
        scale: Float,
        padLeft: Float,
        padTop: Float,
        srcW: Int,
        srcH: Int,
        outStats: FloatArray,
    ): FloatArray
}
