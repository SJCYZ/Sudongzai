package com.endfield.combatassist.service

import com.endfield.combatassist.engine.CombatEngine
import com.endfield.combatassist.engine.CombatState
import com.endfield.combatassist.engine.DynamicScreenAnalyzer
import com.endfield.combatassist.engine.EndAxisHudSnapshot
import com.endfield.combatassist.input.AccessibilityTouchBackend
import com.endfield.combatassist.input.NoOpTouchBackend
import com.endfield.combatassist.input.RootTouchMixerBackend
import com.endfield.combatassist.input.ShizukuTouchBackend
import com.endfield.combatassist.input.TouchBackend
import com.endfield.combatassist.model.AppConfig
import com.endfield.combatassist.model.CalibrationProfile
import com.endfield.combatassist.model.DetectionBox
import com.endfield.combatassist.model.InputBackendType
import com.endfield.combatassist.observability.AppError
import com.endfield.combatassist.observability.AppLogger
import com.endfield.combatassist.observability.ErrorCode
import com.endfield.combatassist.observability.LogLevel
import com.endfield.combatassist.vision.FrameSource
import com.endfield.combatassist.vision.VisionDetector
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.yield

/**
 * Pure orchestration controller for the capture -> inference -> combat policy loop.
 * Handles hot-switching input/inference backends safely inside the loop (never starving pause),
 * enforces Root emergency-stop non-reconnect, and detects dead Accessibility/Shizuku channels.
 */
class AssistPipelineController(
    private val configFlow: Flow<AppConfig>,
    private val calibrationFlow: Flow<CalibrationProfile>,
    private val modelPathProvider: suspend () -> String?,
    private val detectorFactory: (enableQnnContextCache: Boolean) -> VisionDetector,
    private val frameSourceFactory: () -> FrameSource?,
    private val inputFactory: (InputBackendType, FrameSource) -> TouchBackend,
    private val blockFramesMap: Map<String, Int>,
    private val monotonicMs: () -> Long = { System.nanoTime() / 1_000_000L },
    private val monotonicNs: () -> Long = { System.nanoTime() },
    private val overlayMaskProvider: (screenW: Int, screenH: Int, rotationDeg: Int) -> FloatArray? = { _, _, _ -> null },
    private val onReadyOverlays: (AppConfig, CalibrationProfile) -> Unit = { _, _ -> },
    private val onConfigChanged: (AppConfig) -> Unit = {},
    private val onCalibrationChanged: (CalibrationProfile) -> Unit = {},
    private val onDebugWaiting: (Int, Int, Int) -> Unit = { _, _, _ -> },
    private val onFrameOverlays: (
        state: CombatState,
        fps: Float,
        inferMs: Long,
        statusText: String,
        showDebugBoxes: Boolean,
        boxes: List<DetectionBox>,
        capW: Int,
        capH: Int,
        rotationDeg: Int,
        maxRawScore: Float,
        backendTag: String,
        lastTapPoint: Pair<Float, Float>?,
        lastTapLabel: String?,
        endAxisHud: EndAxisHudSnapshot?,
    ) -> Unit = { _, _, _, _, _, _, _, _, _, _, _, _, _, _ -> },
    private val onFinish: (String, AppError?) -> Unit,
) {
    @Volatile
    private var config: AppConfig = AppConfig()

    @Volatile
    private var calibration: CalibrationProfile = CalibrationProfile()

    @Volatile
    var paused: Boolean = false

    @Volatile
    private var touchBackend: TouchBackend? = null

    @Volatile
    private var frameSource: FrameSource? = null

    @Volatile
    private var detector: VisionDetector? = null

    @Volatile
    private var engine: CombatEngine? = null

    fun releaseInputForPause() {
        runCatching { engine?.reset(touchBackend) }
        runCatching { touchBackend?.releaseAll() }
    }

    suspend fun run() {
        try {
            runInternal()
        } finally {
            cleanup()
        }
    }

    private suspend fun runInternal() = coroutineScope {
        config = configFlow.first()
        calibration = calibrationFlow.first()
        AppLogger.debugEnabled = config.debug.verboseLogging || config.debug.showDebugBoxes
        val modelPath = modelPathProvider()

        if (modelPath.isNullOrBlank()) {
            val err = AppError(ErrorCode.MODEL_NOT_IMPORTED, "Pipeline", "模型路径为空")
            AppLogger.logError(err)
            onFinish("请先导入或下载视觉模型", err)
            return@coroutineScope
        }

        val initialCacheEnabled = config.inference.enableQnnContextCache
        val det = detectorFactory(initialCacheEnabled)
        val loadRes = det.loadModel(modelPath, config.inference.backend)
        if (loadRes.isFailure) {
            det.close()
            val err = AppError(
                code = ErrorCode.INFERENCE_BACKEND_UNAVAILABLE,
                module = "OnnxDetector",
                detail = loadRes.exceptionOrNull()?.message,
                cause = loadRes.exceptionOrNull(),
            )
            AppLogger.logError(err)
            onFinish("加载模型失败: ${err.detail}", err)
            return@coroutineScope
        }
        detector = det
        currentCoroutineContext().ensureActive()

        val cap = frameSourceFactory()
        if (cap == null) {
            val err = AppError(ErrorCode.MEDIA_PROJECTION_START_FAILED, "ScreenCapture", "无法创建 MediaProjection")
            AppLogger.logError(err)
            onFinish("创建屏幕采集失败", err)
            return@coroutineScope
        }
        frameSource = cap
        cap.setTargetLongSide(det.preferredCaptureLongSide)
        val capStartRes = runCatching { cap.start() }
        if (capStartRes.isFailure) {
            val cause = capStartRes.exceptionOrNull()
            val err = AppError(
                code = ErrorCode.MEDIA_PROJECTION_START_FAILED,
                module = "ScreenCapture",
                detail = cause?.message,
                cause = cause,
            )
            AppLogger.logError(err)
            onFinish("启动屏幕采集失败: ${err.detail}", err)
            return@coroutineScope
        }

        val initialInput = config.input.backend
        val backend = inputFactory(initialInput, cap)
        touchBackend = backend
        val backendRes = backend.start()
        currentCoroutineContext().ensureActive()
        if (backendRes.isFailure) {
            val cause = backendRes.exceptionOrNull()
            val code = classifyInputStartError(initialInput, cause?.message)
            val err = AppError(code = code, module = backend.name, detail = cause?.message, cause = cause)
            AppLogger.logError(err)
            onFinish("输入后端启动失败: ${err.detail}", err)
            return@coroutineScope
        }
        AssistRuntimeBus.activeTouchBackend = backend

        val eng = CombatEngine(
            analyzer = DynamicScreenAnalyzer(clockMs = monotonicMs),
            blockFramesMap = blockFramesMap,
            clockMs = monotonicMs,
        )
        engine = eng

        AppLogger.updateRuntimeSnapshot("in=${backend.name},ep=${det.activeBackendTag}")
        AppLogger.info(
            module = "Pipeline",
            message = "Assist pipeline started",
            fields = mapOf(
                "input" to initialInput.name,
                "ep" to det.activeBackendTag,
                "combatFps" to config.inference.combatFps,
                "qnnCache" to initialCacheEnabled,
            ),
        )

        onReadyOverlays(config, calibration)

        // Lightweight config/calibration watchers: never run heavy loadModel() here (M1).
        val cfgWatch = launch {
            configFlow.collect { updated ->
                config = updated
                AppLogger.debugEnabled = updated.debug.verboseLogging || updated.debug.showDebugBoxes
                onConfigChanged(updated)
            }
        }
        val calWatch = launch {
            calibrationFlow.collect { updated ->
                calibration = updated
                onCalibrationChanged(updated)
            }
        }

        currentCoroutineContext().ensureActive()
        AssistRuntimeBus.update {
            it.copy(
                serviceRunning = true,
                paused = false,
                statusText = "辅助已就绪 (${det.activeBackendTag})",
                backendName = backend.name,
                activeInferenceTag = det.activeBackendTag,
                lastError = null,
                lastAppError = null,
            )
        }

        try {
            runLoop(cap, det, eng, backend, initialInput, modelPath, initialCacheEnabled)
        } finally {
            cfgWatch.cancel()
            calWatch.cancel()
        }
    }

    private suspend fun runLoop(
        cap: FrameSource,
        initialDet: VisionDetector,
        eng: CombatEngine,
        initialBackend: TouchBackend,
        initialInput: InputBackendType,
        modelPath: String,
        initialCacheEnabled: Boolean,
    ) {
        var det = initialDet
        var backend = initialBackend
        var selectedInput = initialInput
        var selectedInference = config.inference.backend
        var selectedCacheEnabled = initialCacheEnabled
        var inputWarning: AppError? = null
        var inferenceWarning: AppError? = null
        val latency = FrameLatencyWindow()
        var frameP95Ms = 0f
        var previousMetrics = cap.metrics
        var fpsWindowStart = monotonicMs()
        var framesInWindow = 0
        var lastFps = 0f
        var consecutiveErrors = 0
        var shizukuReconnectAttempts = 0
        var lastFrameMs = monotonicMs()
        var lastWaitingHudMs = 0L
        var releasedOnFrameStall = false
        var releasedWhilePaused = false

        while (currentCoroutineContext().isActive) {
            if (!cap.isRunning()) {
                val err = AppError(ErrorCode.MEDIA_PROJECTION_STOPPED, "ScreenCapture", "系统停止了屏幕录制")
                AppLogger.logError(err)
                onFinish("系统停止了屏幕录制，请重新启动", err)
                return
            }

            // Safety invariant (PR #6): NEVER reacquire exclusive physical input after Root daemon exits.
            if (backend is RootTouchMixerBackend && !backend.isAlive()) {
                val err = if (backend.emergencyStopped) {
                    AppError(ErrorCode.ROOT_EMERGENCY_STOP, "RootMixer", "音量下键三连按急停")
                } else {
                    AppError(ErrorCode.ROOT_MIXER_EXITED, "RootMixer", "守护进程已退出")
                }
                AppLogger.logError(err)
                val msg = if (backend.emergencyStopped) "音量键紧急停止，请手动重新启动" else "Root 触控通道已退出，请手动重新启动"
                onFinish(msg, err)
                return
            }

            // Detect dead AccessibilityTouchService instead of silently dropping touches forever (H-P5).
            if (backend is AccessibilityTouchBackend && !backend.isAlive()) {
                eng.reset(backend)
                val err = AppError(ErrorCode.ACCESSIBILITY_NOT_ENABLED, "Accessibility", "无障碍服务已断开")
                AppLogger.logError(err)
                onFinish("无障碍触控服务已断开，请重新开启无障碍权限后再启动", err)
                return
            }

            // Hot-switch inference backend or QNN cache toggle safely on IO dispatcher (M1 + H-V1).
            val reqInference = config.inference.backend
            val reqCache = config.inference.enableQnnContextCache
            if (reqInference != selectedInference || reqCache != selectedCacheEnabled) {
                eng.reset(backend)
                backend.releaseAll()
                selectedInference = reqInference
                val cacheChanged = reqCache != selectedCacheEnabled
                selectedCacheEnabled = reqCache
                val reloadResult = withContext(Dispatchers.IO) {
                    if (cacheChanged) {
                        val replacement = detectorFactory(reqCache)
                        val res = replacement.loadModel(modelPath, reqInference)
                        if (res.isSuccess) {
                            val old = det
                            det = replacement
                            detector = replacement
                            runCatching { old.close() }
                        } else {
                            runCatching { replacement.close() }
                        }
                        res
                    } else {
                        det.loadModel(modelPath, reqInference)
                    }
                }
                currentCoroutineContext().ensureActive()
                cap.setTargetLongSide(det.preferredCaptureLongSide)
                lastFrameMs = monotonicMs()
                releasedOnFrameStall = false
                inferenceWarning = reloadResult.exceptionOrNull()?.let { cause ->
                    AppError(
                        code = ErrorCode.INFERENCE_BACKEND_FALLBACK,
                        module = "OnnxDetector",
                        detail = cause.message,
                        cause = cause,
                    ).also { AppLogger.logError(it) }
                }
                latency.clear()
                frameP95Ms = 0f
                AssistRuntimeBus.update { st ->
                    st.copy(
                        activeInferenceTag = det.activeBackendTag,
                        statusText = inferenceWarning?.let { "切换推理引擎失败: ${it.detail}" }
                            ?: "已切换推理引擎: ${det.activeBackendTag}",
                        lastError = inferenceWarning?.detail,
                        lastAppError = inferenceWarning,
                    )
                }
                continue
            }

            val requested = config.input.backend
            if (requested != selectedInput) {
                eng.reset(backend)
                backend.releaseAll()
                AssistRuntimeBus.activeTouchBackend = null
                backend.stop()
                selectedInput = requested
                shizukuReconnectAttempts = 0
                val next = inputFactory(requested, cap)
                // Publish reference before start() so cancellation during/after start() always stops `next`.
                touchBackend = next
                val result = next.start()
                currentCoroutineContext().ensureActive()
                backend = if (result.isSuccess) {
                    inputWarning = null
                    AppLogger.info("Pipeline", "Hot-switched input backend", mapOf("backend" to next.name))
                    next
                } else {
                    next.stop()
                    val err = AppError(
                        code = ErrorCode.TOUCH_CHANNEL_SWITCH_FAILED,
                        module = next.name,
                        detail = result.exceptionOrNull()?.message,
                        cause = result.exceptionOrNull(),
                    )
                    AppLogger.logError(err)
                    inputWarning = err
                    NoOpTouchBackend()
                }
                touchBackend = backend
                AssistRuntimeBus.activeTouchBackend = backend
                AssistRuntimeBus.update {
                    it.copy(
                        backendName = backend.name,
                        lastError = inputWarning?.detail,
                        lastAppError = inputWarning,
                    )
                }
                latency.clear()
                frameP95Ms = 0f
                lastFrameMs = monotonicMs()
                releasedOnFrameStall = false
                continue
            }

            if (paused) {
                latency.clear()
                frameP95Ms = 0f
                eng.reset(backend)
                if (!releasedWhilePaused) {
                    backend.releaseAll()
                    releasedWhilePaused = true
                }
                lastFrameMs = monotonicMs()
                releasedOnFrameStall = false
                AssistRuntimeBus.update {
                    it.copy(
                        paused = true,
                        statusText = "已暂停",
                        frameP95Ms = 0f,
                        latestDetections = emptyList(),
                    )
                }
                delay(200)
                continue
            }
            releasedWhilePaused = false

            if (backend is ShizukuTouchBackend && !backend.isAlive()) {
                eng.reset(backend)
                backend.releaseAll()
                shizukuReconnectAttempts++
                val backoffMs = (1000L shl (shizukuReconnectAttempts - 1).coerceAtMost(2))
                val warn = AppError(
                    code = ErrorCode.SHIZUKU_CHANNEL_DISCONNECTED,
                    module = "Shizuku",
                    detail = "第 $shizukuReconnectAttempts 次重连",
                )
                AppLogger.logError(warn, mapOf("attempt" to shizukuReconnectAttempts, "backoffMs" to backoffMs))
                AssistRuntimeBus.update {
                    it.copy(
                        statusText = "Shizuku 通道断开，重连中 ($shizukuReconnectAttempts/3)...",
                        lastError = warn.detail,
                        lastAppError = warn,
                    )
                }
                val reconnected = backend.start()
                if (reconnected.isSuccess) {
                    shizukuReconnectAttempts = 0
                    inputWarning = null
                    AppLogger.info("Shizuku", "Input channel reconnected")
                } else if (shizukuReconnectAttempts >= 3) {
                    val err = AppError(
                        code = ErrorCode.SHIZUKU_NOT_RUNNING,
                        module = "Shizuku",
                        detail = reconnected.exceptionOrNull()?.message ?: "多次重连失败",
                    )
                    AppLogger.logError(err)
                    onFinish("Shizuku 触控通道断开且重连失败，请检查 Shizuku 状态后重启", err)
                    return
                } else {
                    delay(backoffMs)
                }
                continue
            }

            val t0 = monotonicMs()
            var waitMs = 16L
            try {
                val beforeCapture = cap.metrics
                val maskRect = overlayMaskProvider(beforeCapture.screenW, beforeCapture.screenH, beforeCapture.rotationDeg)
                val frameStartNs = monotonicNs()
                val result = cap.detectLatestFrame(det, config.inference.confThreshold, maskRect)
                val inferMs = (monotonicMs() - t0).coerceAtLeast(0L)

                if (result == null) {
                    val now = monotonicMs()
                    if (!releasedOnFrameStall && now - lastFrameMs >= FRAME_STALL_RELEASE_MS) {
                        eng.reset(backend)
                        backend.releaseAll()
                        releasedOnFrameStall = true
                    }
                    if (config.debug.showDebugBoxes && now - lastFrameMs > 500L && now - lastWaitingHudMs >= 500L) {
                        val m = cap.metrics
                        onDebugWaiting(m.capW, m.capH, m.rotationDeg)
                        lastWaitingHudMs = now
                    }
                    cap.awaitNextFrame(16L)
                    continue
                }

                currentCoroutineContext().ensureActive()
                if (paused || config.input.backend != selectedInput) continue
                check(result.errorCode == 0) { "识别返回错误码 ${result.errorCode}" }
                lastFrameMs = monotonicMs()
                releasedOnFrameStall = false
                val boxes = if (maskRect != null && maskRect.size >= 4) {
                    result.boxes.filterNot { b ->
                        var masked = false
                        var i = 0
                        while (i + 3 < maskRect.size) {
                            if (b.cx in maskRect[i]..maskRect[i + 2] && b.cy in maskRect[i + 1]..maskRect[i + 3]) {
                                masked = true
                                break
                            }
                            i += 4
                        }
                        masked
                    }
                } else {
                    result.boxes
                }
                val metrics = cap.metrics
                if (metrics != previousMetrics || beforeCapture != metrics) {
                    eng.reset(backend)
                    backend.releaseAll()
                    previousMetrics = metrics
                    if (beforeCapture != metrics) continue
                }

                val outcome = eng.step(
                    detections = boxes,
                    screenW = metrics.screenW,
                    screenH = metrics.screenH,
                    rotationDeg = metrics.rotationDeg,
                    config = config,
                    calibration = calibration,
                    touchBackend = backend,
                )

                latency.record((monotonicNs() - frameStartNs) / 1_000_000f)
                currentCoroutineContext().ensureActive()
                consecutiveErrors = 0
                framesInWindow++
                val now = monotonicMs()
                val elapsed = now - fpsWindowStart
                if (elapsed >= 1000L) {
                    frameP95Ms = latency.percentile95()
                    lastFps = framesInWindow * 1000f / elapsed.toFloat()
                    framesInWindow = 0
                    fpsWindowStart = now
                }

                val activeErr = inputWarning ?: inferenceWarning
                AssistRuntimeBus.update {
                    it.copy(
                        serviceRunning = true,
                        paused = false,
                        combatState = outcome.state,
                        fps = lastFps,
                        inferMs = inferMs,
                        frameP95Ms = frameP95Ms,
                        energyLevel = outcome.energyLevel,
                        characterCount = outcome.characterCount,
                        statusText = outcome.statusText,
                        activeInferenceTag = det.activeBackendTag,
                        lastError = activeErr?.detail,
                        lastAppError = activeErr,
                        latestDetections = if (config.debug.showDebugBoxes) boxes else emptyList(),
                        endAxisHud = outcome.endAxisHud,
                    )
                }

                onFrameOverlays(
                    outcome.state,
                    lastFps,
                    inferMs,
                    outcome.statusText,
                    config.debug.showDebugBoxes,
                    boxes,
                    metrics.capW,
                    metrics.capH,
                    metrics.rotationDeg,
                    result.maxRawScore,
                    det.activeBackendTag,
                    outcome.lastTapPoint,
                    outcome.lastTapLabel,
                    outcome.endAxisHud,
                )

                val targetDelayMs = if (config.debug.showDebugBoxes && outcome.state == CombatState.IDLE) {
                    val debugTarget = if (config.inference.combatFps <= 0) {
                        0L
                    } else {
                        (1000L / config.inference.combatFps.coerceIn(10, 120)).coerceAtLeast(1L)
                    }
                    minOf(outcome.recommendedDelayMs, debugTarget, 100L)
                } else {
                    outcome.recommendedDelayMs
                }
                val spent = (monotonicMs() - t0).coerceAtLeast(0L)
                waitMs = (targetDelayMs - spent).coerceAtLeast(0L)
            } catch (ce: CancellationException) {
                throw ce
            } catch (t: Throwable) {
                consecutiveErrors++
                val frameErr = AppError(
                    code = ErrorCode.INFERENCE_FRAME_FAILED,
                    module = "Pipeline",
                    detail = t.message ?: t.javaClass.simpleName,
                    cause = t,
                )
                if (consecutiveErrors == 1) {
                    latency.clear()
                    frameP95Ms = 0f
                    eng.reset(backend)
                    backend.releaseAll()
                    AppLogger.logError(frameErr, mapOf("consecutive" to consecutiveErrors))
                }
                AssistRuntimeBus.update {
                    it.copy(
                        latestDetections = emptyList(),
                        frameP95Ms = 0f,
                        statusText = "识别帧异常($consecutiveErrors): ${frameErr.detail}",
                        lastError = frameErr.detail,
                        lastAppError = frameErr,
                    )
                }
                if (consecutiveErrors > 20) {
                    val cbErr = AppError(
                        code = ErrorCode.INFERENCE_CIRCUIT_BREAKER,
                        module = "Pipeline",
                        detail = t.message ?: t.javaClass.simpleName,
                        level = LogLevel.CRITICAL,
                        cause = t,
                    )
                    AppLogger.logError(cbErr, mapOf("count" to consecutiveErrors))
                    onFinish("连续识别异常过多，已自动停止: ${cbErr.detail}", cbErr)
                    return
                }
                waitMs = 250L
            }

            if (waitMs > 0L) {
                delay(waitMs)
            } else {
                yield()
            }
        }
    }

    private fun classifyInputStartError(type: InputBackendType, msg: String?): ErrorCode = when (type) {
        InputBackendType.ROOT_TOUCH_MIXER -> ErrorCode.ROOT_MIXER_START_FAILED
        InputBackendType.SHIZUKU_INJECT -> {
            if (msg?.contains("权限") == true) ErrorCode.SHIZUKU_NOT_GRANTED else ErrorCode.SHIZUKU_NOT_RUNNING
        }
        InputBackendType.ACCESSIBILITY_GESTURE -> ErrorCode.ACCESSIBILITY_NOT_ENABLED
        InputBackendType.VISUAL_ONLY -> ErrorCode.UNEXPECTED_INTERNAL_ERROR
    }

    private fun cleanup() {
        runCatching { engine?.reset(touchBackend) }
        runCatching { touchBackend?.releaseAll() }
        runCatching { touchBackend?.stop() }
        runCatching { frameSource?.stop() }
        runCatching { detector?.close() }
        AssistRuntimeBus.activeTouchBackend = null
        touchBackend = null
        frameSource = null
        detector = null
        engine = null
        AppLogger.info("Pipeline", "Assist pipeline cleaned up")
    }

    companion object {
        internal const val FRAME_STALL_RELEASE_MS = 650L
    }
}
