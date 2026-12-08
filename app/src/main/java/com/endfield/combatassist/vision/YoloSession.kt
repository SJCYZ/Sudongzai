package com.endfield.combatassist.vision

import java.nio.FloatBuffer

internal interface YoloSession : AutoCloseable {
    val width: Int
    val height: Int
    val input: FloatBuffer
    fun <T> run(read: (FloatBuffer, Int) -> T): T
}
