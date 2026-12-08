package com.endfield.combatassist.vision

/**
 * Abstraction over screen capture frame sources (MediaProjection or JVM mock frame sequences).
 */
interface FrameSource {
    val metrics: ScreenCaptureManager.ScreenMetrics
    fun isRunning(): Boolean
    fun setTargetLongSide(longSide: Int) {}
    fun start()
    suspend fun detectLatestFrame(
        detector: VisionDetector,
        confThreshold: Float,
        maskNormRect: FloatArray? = null,
    ): OnnxDetector.DetectResult?
    suspend fun awaitNextFrame(timeoutMs: Long)
    fun stop()
}
