package com.endfield.combatassist.vision

import com.endfield.combatassist.model.InferenceBackend
import java.nio.ByteBuffer

/**
 * Abstraction for YOLO combat frame detection so the runtime pipeline
 * can be tested deterministically on JVM with fake detectors.
 */
interface VisionDetector : AutoCloseable {
    val activeBackendTag: String
    val preferredCaptureLongSide: Int
        get() = OnnxDetector.INPUT_SIZE
    fun loadModel(modelPath: String, backend: InferenceBackend): Result<String>
    fun isLoaded(): Boolean
    fun prepareFromRgba(
        rgbaBuffer: ByteBuffer,
        width: Int,
        height: Int,
        rowStride: Int,
        pixelStride: Int,
        maskNormRect: FloatArray? = null,
    ): Int
    fun runPrepared(srcW: Int, srcH: Int, confThreshold: Float): OnnxDetector.DetectResult
    fun benchmarkAll(modelPath: String): List<OnnxDetector.BenchmarkEntry>
}
