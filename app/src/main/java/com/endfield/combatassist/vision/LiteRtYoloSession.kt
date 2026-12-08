package com.endfield.combatassist.vision

import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer

internal class LiteRtYoloSession private constructor(
    private var handle: Long,
    override val width: Int,
    override val height: Int,
    private val anchors: Int,
) : YoloSession {
    // The camera preprocessor writes interleaved RGB directly into this NHWC buffer.
    override val input = floats(width * height * 3)
    private val output = floats(DetectorShape.channels * anchors)

    @Synchronized
    override fun <T> run(read: (FloatBuffer, Int) -> T): T {
        check(handle != 0L) { "LiteRT 会话已关闭" }
        nativeRun(handle, input, output)
        output.clear()
        return read(output, anchors)
    }

    @Synchronized
    override fun close() {
        if (handle != 0L) {
            nativeClose(handle)
            handle = 0L
        }
    }

    companion object {
        init {
            System.loadLibrary("sdz_litert")
        }

        fun open(file: File, nativeLibraryDir: String?, cacheDir: File?, npu: Boolean): LiteRtYoloSession {
            require(!npu || !nativeLibraryDir.isNullOrBlank()) { "缺少 MediaTek LiteRT 插件目录" }
            val dimensions = IntArray(3)
            val handle = nativeOpen(
                file.absolutePath, nativeLibraryDir, cacheDir?.absolutePath, npu,
                DetectorShape.channels, dimensions,
            )
            try {
                val session = LiteRtYoloSession(handle, dimensions[0], dimensions[1], dimensions[2])
                val grayRow = FloatArray(session.width * 3) { 114f / 255f }
                repeat(session.height) { session.input.put(grayRow) }
                session.input.rewind()
                session.run { data, _ ->
                    for (i in 0 until data.limit()) {
                        require(data.get(i).isFinite()) { "LiteRT 模型预热产生了非有限检测值" }
                    }
                }
                return session
            } catch (error: Throwable) {
                nativeClose(handle)
                throw error
            }
        }

        private fun floats(count: Int) =
            ByteBuffer.allocateDirect(count * Float.SIZE_BYTES).order(ByteOrder.nativeOrder()).asFloatBuffer()

        @JvmStatic private external fun nativeOpen(
            path: String, libraryDir: String?, cacheDir: String?, npu: Boolean,
            channels: Int, dimensions: IntArray,
        ): Long
        @JvmStatic private external fun nativeRun(handle: Long, input: FloatBuffer, output: FloatBuffer)
        @JvmStatic private external fun nativeClose(handle: Long)
    }
}
