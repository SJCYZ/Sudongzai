package com.endfield.combatassist.vision

import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.endfield.combatassist.model.InferenceBackend
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.abs

@RunWith(AndroidJUnit4::class)
class MediaTekInferenceTest {
    @Test
    fun rgbaProducesIdenticalPixelsInBothLayouts() {
        // Strided source, neutral padding, masked overlay and both native resize paths.
        val rgba = ByteBuffer.allocateDirect(64 * 3)
        repeat(rgba.capacity()) { rgba.put(it, (it * 31).toByte()) }
        for ((w, h) in listOf(8 to 5, 4 to 7)) {
            val planar = directFloats(3 * w * h)
            val rgb = directFloats(3 * w * h)
            val metas = listOf(FloatArray(3), FloatArray(3))
            for ((index, buf) in listOf(planar, rgb).withIndex()) {
                NativeVision.nativeRgbaToYoloTensor(
                    rgba, 8, 3, 64, 4, buf, w, h, true, metas[index],
                    floatArrayOf(0.2f, 0.1f, 0.5f, 0.8f), index == 1,
                )
            }
            assertTrue(metas[0][0] > 0f)
            assertArrayEquals(metas[0], metas[1], 0f)
            for (i in 0 until w * h) {
                for (c in 0..2) assertEquals(planar.get(c * w * h + i), rgb.get(i * 3 + c), 0f)
            }
        }
    }

    @Test
    fun dimensityRunsTheSameDetectorAsCpu() {
        val ctx = InstrumentationRegistry.getInstrumentation().targetContext
        check(MediaTekDevice.isCandidate()) { "此项验收需要 Android 12+ 天玑设备" }
        val model = File(ctx.cacheDir, "mediatek-test.tflite")
        check(model.isFile) { "请使用 tools/test_mediatek_device.py 传入测试模型" }
        val dir = ctx.applicationInfo.nativeLibraryDir
        LiteRtYoloSession.open(model, dir, ctx.cacheDir, false).use { cpu ->
            LiteRtYoloSession.open(model, dir, ctx.cacheDir, true).use { npu ->
                assertEquals(640, npu.width)
                assertEquals(320, npu.height)
                for (seed in 1..3) {
                    val random = java.util.Random(seed.toLong())
                    for (i in 0 until npu.input.capacity()) {
                        val value = random.nextFloat()
                        cpu.input.put(i, value)
                        npu.input.put(i, value)
                    }
                    cpu.run { expected, anchors ->
                        assertEquals(4200, anchors)
                        npu.run { result, n ->
                            assertEquals(anchors, n)
                            var boxError = 0f
                            var scoreError = 0f
                            for (i in 0 until 26 * n) {
                                val delta = abs(result.get(i) - expected.get(i))
                                assertTrue("non-finite output at $i", delta.isFinite())
                                if (i < 4 * n) boxError = maxOf(boxError, delta)
                                else scoreError = maxOf(scoreError, delta)
                            }
                            Log.i("SudongzaiMtkTest", "sample=$seed boxMaxPx=$boxError scoreMax=$scoreError")
                            // Accept limited reduced-precision drift in the vendor compiler.
                            assertTrue("box maximum error $boxError px", boxError <= 5f)
                            assertTrue("score maximum error $scoreError", scoreError <= 0.02f)
                        }
                    }
                }
            }
        }
        OnnxDetector(dir, ctx.cacheDir).use { detector ->
            val tag = detector.loadModel(model.path, InferenceBackend.MEDIATEK_NPU).getOrThrow()
            assertEquals("MediaTek-NPU (LiteRT)", tag)
            val rgba = ByteBuffer.allocateDirect(640 * 320 * 4)
            val frame = detector.detectFromRgba(rgba, 640, 320, 640 * 4, 4, 0.35f)
            assertEquals(0, frame.errorCode)
            val timings = detector.benchmarkAll(model.path)
            assertTrue(timings.any { it.activeTag == tag && it.error == null && it.p95Ms > 0 })
            for (result in timings) {
                Log.i("SudongzaiMtkTest", "${result.activeTag} mean=${result.avgMs} p50=${result.p50Ms} p95=${result.p95Ms} ms")
            }
        }
    }

    private fun directFloats(size: Int) =
        ByteBuffer.allocateDirect(size * Float.SIZE_BYTES).order(ByteOrder.nativeOrder()).asFloatBuffer()
}
