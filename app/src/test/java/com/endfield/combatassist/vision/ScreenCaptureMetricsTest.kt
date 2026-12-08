package com.endfield.combatassist.vision

import org.junit.Assert.assertEquals
import org.junit.Test

class ScreenCaptureMetricsTest {

    @Test
    fun `portrait phone keeps portrait dimensions at rotDeg 0`() {
        val (w, h) = ScreenCaptureManager.resolveOrientedDimensions(
            boundsW = 1080,
            boundsH = 2400,
            physicalW = 1080,
            physicalH = 2400,
            rotDeg = 0,
        )
        assertEquals(1080, w)
        assertEquals(2400, h)
    }

    @Test
    fun `portrait phone rotated 90 or 270 returns landscape even when bounds lag`() {
        // Case 1: WindowMetrics already updated to landscape
        val updated90 = ScreenCaptureManager.resolveOrientedDimensions(
            boundsW = 2400,
            boundsH = 1080,
            physicalW = 1080,
            physicalH = 2400,
            rotDeg = 90,
        )
        assertEquals(2400 to 1080, updated90)

        // Case 2: Service WindowMetrics bounds lagged in portrait dimensions
        val lagged90 = ScreenCaptureManager.resolveOrientedDimensions(
            boundsW = 1080,
            boundsH = 2400,
            physicalW = 1080,
            physicalH = 2400,
            rotDeg = 90,
        )
        assertEquals(2400 to 1080, lagged90)

        val lagged270 = ScreenCaptureManager.resolveOrientedDimensions(
            boundsW = 1080,
            boundsH = 2400,
            physicalW = 1080,
            physicalH = 2400,
            rotDeg = 270,
        )
        assertEquals(2400 to 1080, lagged270)
    }

    @Test
    fun `native landscape tablet resolves rotDeg 0 and rotDeg 90 accurately`() {
        val nat0 = ScreenCaptureManager.resolveOrientedDimensions(
            boundsW = 2560,
            boundsH = 1600,
            physicalW = 2560,
            physicalH = 1600,
            rotDeg = 0,
        )
        assertEquals(2560 to 1600, nat0)

        val nat90Lagged = ScreenCaptureManager.resolveOrientedDimensions(
            boundsW = 2560,
            boundsH = 1600,
            physicalW = 2560,
            physicalH = 1600,
            rotDeg = 90,
        )
        assertEquals(1600 to 2560, nat90Lagged)
    }

    @Test
    fun `falls back to physical mode when bounds are unavailable`() {
        val fallback = ScreenCaptureManager.resolveOrientedDimensions(
            boundsW = 0,
            boundsH = 0,
            physicalW = 1080,
            physicalH = 2400,
            rotDeg = 90,
        )
        assertEquals(2400 to 1080, fallback)
    }

    @Test
    fun `resolves capture dimensions dynamically for 640 and 1280 model long sides`() {
        assertEquals(640 to 288, ScreenCaptureManager.resolveCaptureDimensions(2400, 1080, 640))
        assertEquals(1280 to 576, ScreenCaptureManager.resolveCaptureDimensions(2400, 1080, 1280))
        assertEquals(960 to 540, ScreenCaptureManager.resolveCaptureDimensions(960, 540, 1280))
    }
}
