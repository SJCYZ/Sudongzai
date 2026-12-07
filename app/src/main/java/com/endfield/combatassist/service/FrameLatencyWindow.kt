package com.endfield.combatassist.service

/** Frame-thread only. The dashboard samples the percentile once per second. */
internal class FrameLatencyWindow {
    private val samples = FloatArray(128)
    private val sorted = FloatArray(samples.size)
    private var position = 0
    private var count = 0

    fun record(durationMs: Float) {
        samples[position] = durationMs
        position = (position + 1) % samples.size
        if (count < samples.size) count++
    }

    fun percentile95(): Float {
        if (count == 0) return 0f
        samples.copyInto(sorted, endIndex = count)
        sorted.sort(0, count)
        return sorted[(95 * count + 99) / 100 - 1]
    }

    fun clear() {
        position = 0
        count = 0
    }
}
