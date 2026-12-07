package com.endfield.combatassist.engine

import org.junit.Assert.assertEquals
import org.junit.Test

class RotationMapperTest {

    @Test
    fun `maps coordinates accurately across all 4 rotations`() {
        val (x0, y0) = RotationMapper.mapToPanel(0.2f, 0.8f, 0)
        assertEquals(0.2f, x0, 1e-5f)
        assertEquals(0.8f, y0, 1e-5f)

        val (x90, y90) = RotationMapper.mapToPanel(0.2f, 0.8f, 90)
        assertEquals(0.2f, x90, 1e-5f)
        assertEquals(0.2f, y90, 1e-5f)

        val (x180, y180) = RotationMapper.mapToPanel(0.2f, 0.8f, 180)
        assertEquals(0.8f, x180, 1e-5f)
        assertEquals(0.2f, y180, 1e-5f)

        val (x270, y270) = RotationMapper.mapToPanel(0.2f, 0.8f, 270)
        assertEquals(0.8f, x270, 1e-5f)
        assertEquals(0.8f, y270, 1e-5f)
    }

    @Test
    fun `clamps out-of-range normalized inputs`() {
        val (x, y) = RotationMapper.mapToPanel(-0.5f, 1.5f, 0)
        assertEquals(0f, x, 1e-5f)
        assertEquals(1f, y, 1e-5f)
    }
}
