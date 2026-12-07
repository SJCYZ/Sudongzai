package com.endfield.combatassist.service

import org.junit.Assert.assertEquals
import org.junit.Test

class FrameLatencyWindowTest {
    @Test
    fun reportsNearestRankForLatestFrames() {
        val window = FrameLatencyWindow()
        for (ms in 1..128) window.record(ms.toFloat())
        assertEquals(122f, window.percentile95(), 0f)
        repeat(128) { window.record(7f) }
        assertEquals(7f, window.percentile95(), 0f)
        window.clear()
        assertEquals(0f, window.percentile95(), 0f)
        window.record(10f)
        assertEquals(10f, window.percentile95(), 0f)
    }
}
