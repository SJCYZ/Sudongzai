package com.endfield.combatassist.service

import android.app.Activity
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.IBinder
import android.os.Process
import androidx.core.app.NotificationCompat
import com.endfield.combatassist.R
import com.endfield.combatassist.data.ConfigRepository
import com.endfield.combatassist.engine.CombatEngine
import com.endfield.combatassist.engine.CombatState
import com.endfield.combatassist.engine.DynamicScreenAnalyzer
import com.endfield.combatassist.engine.EndAxisTimeline
import com.endfield.combatassist.input.NoOpTouchBackend
import com.endfield.combatassist.input.RootTouchMixerBackend
import com.endfield.combatassist.input.ShizukuTouchBackend
import com.endfield.combatassist.input.TouchBackend
import com.endfield.combatassist.model.CalibrationProfile
import com.endfield.combatassist.model.CombatConfig
import com.endfield.combatassist.model.InputBackendType
import com.endfield.combatassist.ui.MainActivity
import com.endfield.combatassist.ui.overlay.CalibrationOverlay
import com.endfield.combatassist.ui.overlay.DebugBoxOverlay
import com.endfield.combatassist.ui.overlay.FloatingControlOverlay
import com.endfield.combatassist.util.CrashLogger
import com.endfield.combatassist.vision.OnnxDetector
import com.endfield.combatassist.vision.ScreenCaptureManager
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.yield
import java.util.concurrent.Executors

class CombatAssistService : Service() {

    companion object {
        const val ACTION_START = "com.endfield.combatassist.START"
        const val ACTION_STOP = "com.endfield.combatassist.STOP"
        const val EXTRA_RESULT_CODE = "result_code"
        const val EXTRA_RESULT_DATA = "result_data"
        private const val CHANNEL_ID = "combat_assist_channel"
        private const val NOTIFICATION_ID = 1001

        fun start(context: Context, resultCode: Int, resultData: Intent) {
            val intent = Intent(context, CombatAssistService::class.java).apply {
                action = ACTION_START
                putExtra(EXTRA_RESULT_CODE, resultCode)
                putExtra(EXTRA_RESULT_DATA, resultData)
            }
            context.startForegroundService(intent)
        }

        fun stop(context: Context) {
            val intent = Intent(context, CombatAssistService::class.java).apply {
                action = ACTION_STOP
            }
            context.startService(intent)
        }
    }

    private val exceptionHandler = CoroutineExceptionHandler { _, throwable ->
        if (throwable is CancellationException) return@CoroutineExceptionHandler
        CrashLogger.record(applicationContext, "CombatAssistService", throwable)
        cleanupPipeline(keepOverlay = false)
        AssistRuntimeBus.resetStopped("运行异常: ${throwable.message ?: throwable.javaClass.simpleName}")
        runCatching { stopForeground(STOP_FOREGROUND_REMOVE) }
        runCatching { stopSelf() }
    }

    private val inferenceDispatcher = Executors.newSingleThreadExecutor { runnable ->
        Thread(
            {
                runCatching { Process.setThreadPriority(Process.THREAD_PRIORITY_DISPLAY) }
                runnable.run()
            },
            "EndfieldInference",
        )
    }.asCoroutineDispatcher()

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default + exceptionHandler)
    private lateinit var repo: ConfigRepository
    private var config: CombatConfig = CombatConfig()
    private var calibration: CalibrationProfile = CalibrationProfile()

    @Volatile
    private var currentModelPath: String? = null

    private var touchBackend: TouchBackend? = null
    private var captureManager: ScreenCaptureManager? = null
    private var detector: OnnxDetector? = null
    private var engine: CombatEngine? = null
    private var loopJob: Job? = null

    private var floatingOverlay: FloatingControlOverlay? = null
    private var debugOverlay: DebugBoxOverlay? = null
    private var calibrationOverlay: CalibrationOverlay? = null

    @Volatile
    private var paused: Boolean = false

    override fun onCreate() {
        super.onCreate()
        repo = ConfigRepository(applicationContext)
        createNotificationChannel()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP -> {
                shutdownAndStop()
                return START_NOT_STICKY
            }

            ACTION_START -> {
                val resultCode = intent.getIntExtra(EXTRA_RESULT_CODE, Activity.RESULT_CANCELED)
                val resultData = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    intent.getParcelableExtra(EXTRA_RESULT_DATA, Intent::class.java)
                } else {
                    @Suppress("DEPRECATION")
                    intent.getParcelableExtra(EXTRA_RESULT_DATA)
                }

                // Android 14+ requires startForeground with mediaProjection type BEFORE getMediaProjection.
                val notification = buildNotification()
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    startForeground(
                        NOTIFICATION_ID,
                        notification,
                        ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION,
                    )
                } else {
                    startForeground(NOTIFICATION_ID, notification)
                }

                if (resultCode != Activity.RESULT_OK || resultData == null) {
                    AssistRuntimeBus.resetStopped("未获得屏幕录制权限")
                    stopSelf()
                    return START_NOT_STICKY
                }

                startAssistPipeline(resultCode, resultData)
            }
        }
        return START_NOT_STICKY
    }

    private fun startAssistPipeline(resultCode: Int, resultData: Intent) {
        loopJob?.cancel()
        cleanupPipeline(keepOverlay = false)

        loopJob = scope.launch(inferenceDispatcher) {
            repo.ensureMigrated()
            config = repo.configFlow.first()
            calibration = repo.calibrationFlow.first()
            val modelPath = repo.modelPathFlow.first()
            currentModelPath = modelPath

            if (modelPath.isNullOrBlank()) {
                AssistRuntimeBus.resetStopped("请先导入 autofightv13.onnx 模型（支持从 MaaEnd APK 提取）")
                stopForeground(STOP_FOREGROUND_REMOVE)
                stopSelf()
                return@launch
            }

            val det = OnnxDetector(applicationContext.applicationInfo.nativeLibraryDir)
            val loadRes = det.loadModel(modelPath, config.inferenceBackend)
            if (loadRes.isFailure) {
                det.close()
                AssistRuntimeBus.resetStopped("加载模型失败: ${loadRes.exceptionOrNull()?.message}")
                stopForeground(STOP_FOREGROUND_REMOVE)
                stopSelf()
                return@launch
            }
            detector = det

            val mpm = getSystemService(MediaProjectionManager::class.java)
            val projection = runCatching { mpm.getMediaProjection(resultCode, resultData) }.getOrNull()
            if (projection == null) {
                det.close()
                AssistRuntimeBus.resetStopped("创建 MediaProjection 失败")
                stopForeground(STOP_FOREGROUND_REMOVE)
                stopSelf()
                return@launch
            }

            val cap = ScreenCaptureManager(applicationContext, projection)
            val capStartRes = runCatching { cap.start() }
            if (capStartRes.isFailure) {
                val err = capStartRes.exceptionOrNull()!!
                CrashLogger.record(applicationContext, "ScreenCaptureStart", err)
                cap.stop()
                det.close()
                AssistRuntimeBus.resetStopped("启动屏幕采集失败: ${err.message}")
                stopForeground(STOP_FOREGROUND_REMOVE)
                stopSelf()
                return@launch
            }
            captureManager = cap

            val backend: TouchBackend = when (config.inputBackend) {
                InputBackendType.ROOT_TOUCH_MIXER -> RootTouchMixerBackend(applicationContext)
                InputBackendType.SHIZUKU_INJECT -> ShizukuTouchBackend(applicationContext) {
                    val m = cap.metrics
                    m.screenW to m.screenH
                }
                InputBackendType.VISUAL_ONLY -> NoOpTouchBackend()
            }

            val backendRes = backend.start()
            if (backendRes.isFailure) {
                cap.stop()
                det.close()
                AssistRuntimeBus.resetStopped("输入后端启动失败: ${backendRes.exceptionOrNull()?.message}")
                stopForeground(STOP_FOREGROUND_REMOVE)
                stopSelf()
                return@launch
            }
            touchBackend = backend
            AssistRuntimeBus.activeTouchBackend = backend

            val blockFrames = EndAxisTimeline.loadBlockFramesFromAssets(applicationContext)
            val eng = CombatEngine(
                analyzer = DynamicScreenAnalyzer(),
                blockFramesMap = blockFrames,
            )
            engine = eng

            launch(Dispatchers.Main) {
                setupOverlays()
            }

            // Watch live config & calibration updates while running.
            val cfgWatch = launch(Dispatchers.Default) {
                repo.configFlow.collect { updated ->
                    val prevDebug = config.showDebugBoxes
                    val prevBackend = config.inferenceBackend
                    config = updated
                    if (prevDebug != updated.showDebugBoxes) {
                        launch(Dispatchers.Main) {
                            debugOverlay?.setVisible(updated.showDebugBoxes)
                        }
                    }
                    if (prevBackend != updated.inferenceBackend) {
                        val activePath = currentModelPath
                        if (!activePath.isNullOrBlank()) {
                            launch(inferenceDispatcher) {
                                val reloadRes = det.loadModel(activePath, updated.inferenceBackend)
                                AssistRuntimeBus.update { st ->
                                    if (reloadRes.isSuccess) {
                                        st.copy(
                                            activeInferenceTag = det.activeBackendTag,
                                            statusText = "已切换推理引擎: ${det.activeBackendTag}",
                                            lastError = null,
                                        )
                                    } else {
                                        st.copy(
                                            lastError = "切换推理引擎失败: ${reloadRes.exceptionOrNull()?.message}",
                                        )
                                    }
                                }
                            }
                        }
                    }
                    floatingOverlay?.updateQuickToggles(updated)
                }
            }
            val calWatch = launch(Dispatchers.Default) {
                repo.calibrationFlow.collect { updated ->
                    calibration = updated
                    launch(Dispatchers.Main) {
                        debugOverlay?.updateCalibration(updated)
                    }
                }
            }

            AssistRuntimeBus.update {
                it.copy(
                    serviceRunning = true,
                    paused = false,
                    statusText = "辅助已就绪 (${det.activeBackendTag})",
                    backendName = backend.name,
                    activeInferenceTag = det.activeBackendTag,
                    lastError = null,
                )
            }

            runInferenceLoop(cap, det, eng, backend)
            cfgWatch.cancel()
            calWatch.cancel()
        }
    }

    private suspend fun runInferenceLoop(
        cap: ScreenCaptureManager,
        det: OnnxDetector,
        eng: CombatEngine,
        backend: TouchBackend,
    ) {
        var fpsWindowStart = System.currentTimeMillis()
        var framesInWindow = 0
        var lastFps = 0f
        var consecutiveErrors = 0
        var lastFrameMs = System.currentTimeMillis()
        var lastWaitingHudMs = 0L

        while (scope.isActive) {
            if (!cap.isRunning()) {
                cleanupPipeline(keepOverlay = false)
                AssistRuntimeBus.resetStopped("系统停止了屏幕录制，请重新启动")
                stopForeground(STOP_FOREGROUND_REMOVE)
                stopSelf()
                return
            }

            if (paused) {
                eng.reset(backend)
                AssistRuntimeBus.update {
                    it.copy(
                        paused = true,
                        statusText = "已暂停",
                        latestDetections = emptyList(),
                    )
                }
                delay(200)
                continue
            }

            if (!backend.isAlive() && config.inputBackend != InputBackendType.VISUAL_ONLY) {
                AssistRuntimeBus.update {
                    it.copy(statusText = "输入通道断开，尝试重连中...", lastError = "输入后端已断开")
                }
                backend.start()
                delay(300)
                continue
            }

            val t0 = System.currentTimeMillis()
            var waitMs = 16L
            try {
                val result = cap.detectLatestFrame(det, config.confThreshold)
                val inferMs = System.currentTimeMillis() - t0

                if (result == null) {
                    val now = System.currentTimeMillis()
                    if (config.showDebugBoxes && now - lastFrameMs > 500L && now - lastWaitingHudMs >= 500L) {
                        val m = cap.metrics
                        debugOverlay?.updateWaiting(m.capW, m.capH, m.rotationDeg)
                        lastWaitingHudMs = now
                    }
                    cap.awaitNextFrame(if (config.combatFps <= 0) 16L else 25L)
                    continue
                }

                lastFrameMs = System.currentTimeMillis()
                val boxes = result.boxes
                val metrics = cap.metrics
                val outcome = eng.step(
                    detections = boxes,
                    screenW = metrics.screenW,
                    screenH = metrics.screenH,
                    rotationDeg = metrics.rotationDeg,
                    config = config,
                    calibration = calibration,
                    touchBackend = backend,
                )

                consecutiveErrors = 0
                framesInWindow++
                val now = System.currentTimeMillis()
                val elapsed = now - fpsWindowStart
                if (elapsed >= 1000L) {
                    lastFps = framesInWindow * 1000f / elapsed.toFloat()
                    framesInWindow = 0
                    fpsWindowStart = now
                }

                val errMsg = if (result.errorCode != 0) "识别错误(${result.errorCode})" else null
                AssistRuntimeBus.update {
                    it.copy(
                        serviceRunning = true,
                        paused = false,
                        combatState = outcome.state,
                        fps = lastFps,
                        inferMs = inferMs,
                        energyLevel = outcome.energyLevel,
                        characterCount = outcome.characterCount,
                        statusText = errMsg ?: outcome.statusText,
                        activeInferenceTag = det.activeBackendTag,
                        lastError = errMsg,
                        latestDetections = if (config.showDebugBoxes) boxes else emptyList(),
                    )
                }

                if (config.showDebugBoxes) {
                    debugOverlay?.updateDetections(
                        boxes = boxes,
                        fps = lastFps,
                        inferMs = inferMs,
                        stateLabel = outcome.state.label,
                        capW = result.capW,
                        capH = result.capH,
                        rotationDeg = metrics.rotationDeg,
                        maxRawScore = result.maxRawScore,
                        errorCode = result.errorCode,
                        backendTag = det.activeBackendTag,
                        tapPoint = outcome.lastTapPoint,
                        tapLabel = outcome.lastTapLabel,
                    )
                }
                floatingOverlay?.updateStatus(outcome.state, lastFps, inferMs, errMsg ?: outcome.statusText)

                val targetDelayMs = if (config.showDebugBoxes && outcome.state == CombatState.IDLE) {
                    val debugTarget = if (config.combatFps <= 0) 0L else (1000L / config.combatFps.coerceIn(10, 120)).coerceAtLeast(1L)
                    minOf(outcome.recommendedDelayMs, debugTarget, 100L)
                } else {
                    outcome.recommendedDelayMs
                }
                val spent = System.currentTimeMillis() - t0
                waitMs = (targetDelayMs - spent).coerceAtLeast(0L)
            } catch (ce: CancellationException) {
                throw ce
            } catch (t: Throwable) {
                consecutiveErrors++
                CrashLogger.record(applicationContext, "InferenceLoop[$consecutiveErrors]", t)
                AssistRuntimeBus.update {
                    it.copy(
                        statusText = "识别帧异常($consecutiveErrors): ${t.message ?: t.javaClass.simpleName}",
                        lastError = t.message ?: t.javaClass.simpleName,
                    )
                }
                if (consecutiveErrors > 20) {
                    cleanupPipeline(keepOverlay = false)
                    AssistRuntimeBus.resetStopped("连续识别异常过多，已自动停止: ${t.message}")
                    stopForeground(STOP_FOREGROUND_REMOVE)
                    stopSelf()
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

    private fun setupOverlays() {
        if (debugOverlay == null) {
            debugOverlay = DebugBoxOverlay(applicationContext).apply {
                updateCalibration(calibration)
                setVisible(config.showDebugBoxes)
            }
        }
        if (floatingOverlay == null) {
            floatingOverlay = FloatingControlOverlay(
                context = applicationContext,
                initialConfig = config,
                onTogglePause = {
                    paused = !paused
                    if (paused) {
                        engine?.reset(touchBackend)
                        touchBackend?.releaseAll()
                    }
                    floatingOverlay?.setPausedUi(paused)
                },
                onToggleDebugBoxes = {
                    val next = config.copy(showDebugBoxes = !config.showDebugBoxes)
                    config = next
                    scope.launch { repo.saveConfig(next) }
                    debugOverlay?.setVisible(next.showDebugBoxes)
                },
                onOpenCalibration = {
                    openCalibrationOverlay()
                },
                onUpdateConfig = { updated ->
                    config = updated
                    scope.launch { repo.saveConfig(updated) }
                },
                onStopService = {
                    shutdownAndStop()
                },
            ).apply { show() }
        }
    }

    private fun openCalibrationOverlay() {
        if (calibrationOverlay != null) return
        paused = true
        engine?.reset(touchBackend)
        touchBackend?.releaseAll()
        floatingOverlay?.setPausedUi(true)

        calibrationOverlay = CalibrationOverlay(
            context = applicationContext,
            initialProfile = calibration,
            onSave = { updated ->
                calibration = updated
                scope.launch { repo.saveCalibration(updated) }
                debugOverlay?.updateCalibration(updated)
                calibrationOverlay?.dismiss()
                calibrationOverlay = null
            },
            onCancel = {
                calibrationOverlay?.dismiss()
                calibrationOverlay = null
            },
        ).apply { show() }
    }

    private fun cleanupPipeline(keepOverlay: Boolean) {
        runCatching { engine?.reset(touchBackend) }
        runCatching { touchBackend?.stop() }
        runCatching { captureManager?.stop() }
        runCatching { detector?.close() }
        engine = null
        touchBackend = null
        captureManager = null
        detector = null
        if (!keepOverlay) {
            runCatching { calibrationOverlay?.dismiss() }
            runCatching { debugOverlay?.dismiss() }
            runCatching { floatingOverlay?.dismiss() }
            calibrationOverlay = null
            debugOverlay = null
            floatingOverlay = null
        }
    }

    private fun shutdownAndStop() {
        loopJob?.cancel()
        cleanupPipeline(keepOverlay = false)
        AssistRuntimeBus.resetStopped()
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    override fun onDestroy() {
        loopJob?.cancel()
        cleanupPipeline(keepOverlay = false)
        AssistRuntimeBus.resetStopped()
        scope.cancel()
        runCatching { inferenceDispatcher.close() }
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    private fun createNotificationChannel() {
        val nm = getSystemService(NotificationManager::class.java)
        val ch = NotificationChannel(
            CHANNEL_ID,
            getString(R.string.notification_channel_name),
            NotificationManager.IMPORTANCE_LOW,
        )
        nm.createNotificationChannel(ch)
    }

    private fun buildNotification(): Notification {
        val openAppIntent = PendingIntent.getActivity(
            this,
            0,
            Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val stopIntent = PendingIntent.getService(
            this,
            1,
            Intent(this, CombatAssistService::class.java).setAction(ACTION_STOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle(getString(R.string.notification_title))
            .setContentText(getString(R.string.notification_text))
            .setContentIntent(openAppIntent)
            .addAction(0, "停止", stopIntent)
            .setOngoing(true)
            .build()
    }
}
