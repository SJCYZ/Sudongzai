package com.endfield.combatassist.vision

import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test

class DetectorShapeTest {
    @Test
    fun acceptsOriginalAndLandscapeInput() {
        assertEquals(640 to 320, DetectorShape.inputDimensions(longArrayOf(1, 3, 320, 640)))
        assertEquals(640 to 640, DetectorShape.inputDimensions(longArrayOf(-1, 3, -1, -1)))
        assertThrows(IllegalArgumentException::class.java) {
            DetectorShape.inputDimensions(longArrayOf(1, 640, 320, 3))
        }
    }

    @Test
    fun requiresAllDetectionClassesAndConcreteRuntimeShape() {
        DetectorShape.validateOutput(longArrayOf(1, 26, 4200), allowDynamic = false)
        DetectorShape.validateOutput(longArrayOf(-1, 26, -1), allowDynamic = true)
        for (shape in listOf(longArrayOf(1, 25, 4200), longArrayOf(1, 8400, 26), longArrayOf(-1, 26, -1))) {
            assertThrows(IllegalArgumentException::class.java) {
                DetectorShape.validateOutput(shape, allowDynamic = false)
            }
        }
    }
}
