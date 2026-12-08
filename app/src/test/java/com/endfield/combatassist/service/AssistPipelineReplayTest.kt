package com.endfield.combatassist.service

import com.endfield.combatassist.engine.CombatEngine
import com.endfield.combatassist.input.TouchBackend
import com.endfield.combatassist.model.AppConfig
import com.endfield.combatassist.model.CalibrationProfile
import com.endfield.combatassist.model.CombatStrategyConfig
import com.endfield.combatassist.model.DetectionBox
import com.endfield.combatassist.model.DetectionLabel
import com.endfield.combatassist.model.InferenceBackend
import com.endfield.combatassist.model.InputBackendType
import com.endfield.combatassist.model.InputConfig
import com.endfield.combatassist.observability.AppError
import com.endfield.combatassist.observability.ErrorCode
import com.endfield.combatassist.vision.FrameSource
import com.endfield.combatassist.vision.OnnxDetector
import com.endfield.combatassist.vision.ScreenCaptureManager
import com.endfield.combatassist.vision.VisionDetector
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.ByteBuffer

class AssistPipelineReplayTest {

    private class FakeVisionDetector : VisionDetector {
        override val activeBackendTag: String = "FakeEP"
        private var loaded = false
        override fun loadModel(modelPath: String, backend: InferenceBackend): Result<String> {
            loaded = true
            return Result.success(activeBackendTag)
        }
        override fun isLoaded(): Boolean = loaded
        override fun prepareFromRgba(
            rgbaBuffer: ByteBuffer,
            width: Int,
            height: Int,
            rowStride: Int,
            pixelStride: Int,
            maskNormRect: FloatArray?,
        ): Int = 0
        override fun runPrepared(srcW: Int, srcH: Int, confThreshold: Float): OnnxDetector.DetectResult =
            OnnxDetector.DetectResult(emptyList(), 0f, srcW, srcH, 0)
        override fun benchmarkAll(modelPath: String): List<OnnxDetector.BenchmarkEntry> = emptyList()
        override fun close() { loaded = false }
    }

    private class ScriptedFrameSource(
        private val frames: ArrayDeque<OnnxDetector.DetectResult>,
        private val onTickClock: () -> Unit,
    ) : FrameSource {
        override val metrics = ScreenCaptureManager.ScreenMetrics(
            screenW = 1920,
            screenH = 1080,
            capW = 640,
            capH = 360,
            densityDpi = 420,
            rotationDeg = 90,
        )
        private var running = false
        override fun isRunning(): Boolean = running
        override fun start() { running = true }
        override suspend fun detectLatestFrame(
            detector: VisionDetector,
            confThreshold: Float,
            maskNormRect: FloatArray?,
        ): OnnxDetector.DetectResult? {
            onTickClock()
            if (frames.isEmpty()) {
                running = false
                return null
            }
            return frames.removeFirst()
        }
        override suspend fun awaitNextFrame(timeoutMs: Long) = Unit
        override fun stop() { running = false }
    }

    private class RecordingTouchBackend : TouchBackend {
        override val name: String = "FakeTouch"
        val events = mutableListOf<String>()
        private var alive = false
        override suspend fun start(): Result<Unit> {
            alive = true
            return Result.success(Unit)
        }
        override fun tap(slot: Int, nx: Float, ny: Float, durationMs: Int, rotationDeg: Int) {
            events.add("tap:$slot:$durationMs")
        }
        override fun down(slot: Int, nx: Float, ny: Float, rotationDeg: Int) {
            events.add("down:$slot")
        }
        override fun move(slot: Int, nx: Float, ny: Float, rotationDeg: Int) = Unit
        override fun up(slot: Int) {
            events.add("up:$slot")
        }
        override fun releaseAll() {
            events.add("releaseAll")
        }
        override fun isAlive(): Boolean = alive
        override fun stop() { alive = false }
    }

    private fun box(label: DetectionLabel, cx: Float, cy: Float) = DetectionBox(
        label = label,
        score = 0.92f,
        nx1 = (cx - 0.02f).coerceAtLeast(0f),
        ny1 = (cy - 0.02f).coerceAtLeast(0f),
        nx2 = (cx + 0.02f).coerceAtMost(1f),
        ny2 = (cy + 0.02f).coerceAtMost(1f),
    )

    @Test
    fun `missing model reports MODEL_NOT_IMPORTED without starting capture`() = runTest {
        var finishedError: AppError? = null
        val controller = AssistPipelineController(
            configFlow = MutableStateFlow(AppConfig()),
            calibrationFlow = MutableStateFlow(CalibrationProfile()),
            modelPathProvider = { null },
            detectorFactory = { _ -> FakeVisionDetector() },
            frameSourceFactory = { error("Should not create FrameSource when model missing") },
            inputFactory = { _, _ -> RecordingTouchBackend() },
            blockFramesMap = emptyMap(),
            onFinish = { _, err -> finishedError = err },
        )
        controller.run()
        assertEquals(ErrorCode.MODEL_NOT_IMPORTED, finishedError?.code)
    }

    @Test
    fun `replays ultimate hold preempted by dodge and ignores errored frame before stopping`() = runTest {
        var nowMs = 5_000L
        val backend = RecordingTouchBackend()
        val frames = ArrayDeque<OnnxDetector.DetectResult>().apply {
            // Frame 1: enter combat + ultimate ready on slot 1
            add(
                OnnxDetector.DetectResult(
                    boxes = listOf(
                        box(DetectionLabel.ENEMY_TARGET, 0.5f, 0.3f),
                        box(DetectionLabel.END_SKILL_FULL_ADB, 0.72f, 0.90f),
                    ),
                    maxRawScore = 0.92f,
                    capW = 640,
                    capH = 360,
                    errorCode = 0,
                ),
            )
            // Frame 2: immediate dodge arrives during ultimate hold -> must release SLOT_ULTIMATE and tap SLOT_DODGE
            add(
                OnnxDetector.DetectResult(
                    boxes = listOf(
                        box(DetectionLabel.ENEMY_TARGET, 0.5f, 0.3f),
                        box(DetectionLabel.ENEMY_DODGE, 0.15f, 0.35f),
                    ),
                    maxRawScore = 0.95f,
                    capW = 640,
                    capH = 360,
                    errorCode = 0,
                ),
            )
            // Frame 3: native error frame must NOT dispatch a tap and must release touches
            add(
                OnnxDetector.DetectResult(
                    boxes = listOf(box(DetectionLabel.ENEMY_DODGE, 0.15f, 0.35f)),
                    maxRawScore = 0f,
                    capW = 640,
                    capH = 360,
                    errorCode = -3,
                ),
            )
        }

        var finishError: AppError? = null
        val cfg = AppConfig(
            input = InputConfig(backend = InputBackendType.VISUAL_ONLY, jitterPx = 0, tapJitterMs = 0),
            combat = CombatStrategyConfig(enableDodge = true, enableEndSkill = true, ultimateHoldMs = 1500L),
        )
        val controller = AssistPipelineController(
            configFlow = MutableStateFlow(cfg),
            calibrationFlow = MutableStateFlow(CalibrationProfile()),
            modelPathProvider = { "/fake/model.onnx" },
            detectorFactory = { _ -> FakeVisionDetector() },
            frameSourceFactory = { ScriptedFrameSource(frames) { nowMs += 100L } },
            inputFactory = { _, _ -> backend },
            blockFramesMap = emptyMap(),
            monotonicMs = { nowMs },
            monotonicNs = { nowMs * 1_000_000L },
            onFinish = { _, err -> finishError = err },
        )

        controller.run()

        val ultIdx = backend.events.indexOfFirst { it.startsWith("tap:${CombatEngine.SLOT_ULTIMATE}:") }
        val upUltIdx = backend.events.indexOf("up:${CombatEngine.SLOT_ULTIMATE}")
        val dodgeIdx = backend.events.indexOfFirst { it.startsWith("tap:${CombatEngine.SLOT_DODGE}:") }
        assertTrue("Expected ultimate hold before dodge preemption, got ${backend.events}", ultIdx >= 0)
        assertTrue("Expected ultimate release before dodge, got ${backend.events}", upUltIdx > ultIdx)
        assertTrue("Expected dodge tap after ultimate release, got ${backend.events}", dodgeIdx > upUltIdx)
        assertEquals(ErrorCode.MEDIA_PROJECTION_STOPPED, finishError?.code)
    }

    @Test
    fun `overlayMaskProvider filters out false-positive detections inside floating overlay bounds`() = runTest {
        var nowMs = 5_000L
        val backend = RecordingTouchBackend()
        val frames = ArrayDeque<OnnxDetector.DetectResult>().apply {
            // Fake ENEMY_DODGE and ENERGY_LEVEL_FULL inside floating overlay top-left pill [0.01..0.25, 0.10..0.24]
            add(
                OnnxDetector.DetectResult(
                    boxes = listOf(
                        box(DetectionLabel.ENEMY_DODGE, 0.12f, 0.16f),
                        box(DetectionLabel.ENERGY_LEVEL_FULL, 0.15f, 0.18f),
                    ),
                    maxRawScore = 0.85f,
                    capW = 640,
                    capH = 360,
                    errorCode = 0,
                ),
            )
        }

        val controller = AssistPipelineController(
            configFlow = MutableStateFlow(AppConfig()),
            calibrationFlow = MutableStateFlow(CalibrationProfile()),
            modelPathProvider = { "/fake/model.onnx" },
            detectorFactory = { _ -> FakeVisionDetector() },
            frameSourceFactory = { ScriptedFrameSource(frames) { nowMs += 100L } },
            inputFactory = { _, _ -> backend },
            blockFramesMap = emptyMap(),
            monotonicMs = { nowMs },
            monotonicNs = { nowMs * 1_000_000L },
            overlayMaskProvider = { _, _, _ -> floatArrayOf(0.01f, 0.10f, 0.25f, 0.24f) },
            onFinish = { _, _ -> },
        )

        controller.run()
        assertTrue("Detections inside floating overlay mask must never trigger combat taps, got ${backend.events}", backend.events.none { it.startsWith("tap:") })
    }
}
