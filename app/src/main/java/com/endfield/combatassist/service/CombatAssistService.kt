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
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.Process
import androidx.core.app.NotificationCompat
import com.endfield.combatassist.R
import com.endfield.combatassist.data.ConfigRepository
import com.endfield.combatassist.engine.EndAxisTimeline
import com.endfield.combatassist.input.AccessibilityTouchBackend
import com.endfield.combatassist.input.NoOpTouchBackend
import com.endfield.combatassist.input.RootTouchMixerBackend
import com.endfield.combatassist.input.ShizukuTouchBackend
import com.endfield.combatassist.input.TouchBackend
import com.endfield.combatassist.model.InputBackendType
import com.endfield.combatassist.observability.AppError
import com.endfield.combatassist.observability.AppLogger
import com.endfield.combatassist.observability.ErrorCode
import com.endfield.combatassist.observability.LogLevel
import com.endfield.combatassist.ui.MainActivity
import com.endfield.combatassist.vision.FrameSource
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
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import java.util.concurrent.Executors

/**
 * Slim Android Foreground Service shell with serialized session IDs (eliminating stop/start races)
 * and Main-thread overlay teardown independent of CoroutineScope cancellation.
 */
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
            runCatching { context.startService(intent) }
                .onFailure { runCatching { context.stopService(Intent(context, CombatAssistService::class.java)) } }
        }
    }

    private val mainHandler = Handler(Looper.getMainLooper())
    private val exceptionHandler = CoroutineExceptionHandler { _, throwable ->
        if (throwable is CancellationException) return@CoroutineExceptionHandler
        val err = AppError(
            code = ErrorCode.UNCAUGHT_EXCEPTION,
            module = "CombatAssistService",
            detail = throwable.message ?: throwable.javaClass.simpleName,
            level = LogLevel.CRITICAL,
            cause = throwable,
        )
        AppLogger.logError(err)
        val failedSession = sessionId
        mainHandler.post {
            if (failedSession == sessionId) {
                loopJob?.cancel()
                overlayCoordinator?.dismissAll()
                AssistRuntimeBus.resetStopped("运行异常: ${err.detail}", err)
                runCatching { stopForeground(STOP_FOREGROUND_REMOVE) }
                runCatching { stopSelfResult(lastStartId) }
            }
        }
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
    private var controller: AssistPipelineController? = null
    private var overlayCoordinator: OverlayCoordinator? = null
    private var loopJob: Job? = null
    private var sessionId: Long = 0L
    private var lastStartId: Int = 0

    override fun onCreate() {
        super.onCreate()
        AppLogger.init(applicationContext)
        repo = ConfigRepository(applicationContext)
        createNotificationChannel()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        lastStartId = startId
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
                if (resultCode != Activity.RESULT_OK || resultData == null) {
                    val err = AppError(ErrorCode.MEDIA_PROJECTION_DENIED, "CombatAssistService", "录屏授权无效")
                    AppLogger.logError(err)
                    AssistRuntimeBus.resetStopped("屏幕录制权限无效", err)
                    stopSelfResult(startId)
                    return START_NOT_STICKY
                }
                startForegroundWithType()
                startAssistPipeline(resultCode, resultData)
            }
        }
        return START_NOT_STICKY
    }

    private fun startForegroundWithType() {
        val notification = buildNotification()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            startForeground(NOTIFICATION_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION)
        } else {
            startForeground(NOTIFICATION_ID, notification)
        }
    }

    private fun startAssistPipeline(resultCode: Int, resultData: Intent) {
        // Ignore duplicate start while an active non-cancelling session is already running.
        val prevJob = loopJob
        if (prevJob != null && prevJob.isActive && !prevJob.isCancelled && AssistRuntimeBus.state.value.serviceRunning) {
            return
        }

        val mySession = ++sessionId
        prevJob?.cancel()
        overlayCoordinator?.dismissAll()

        val overlays = OverlayCoordinator(
            context = applicationContext,
            onTogglePause = {
                val ctrl = controller ?: return@OverlayCoordinator
                ctrl.paused = !ctrl.paused
                if (ctrl.paused) {
                    scope.launch(inferenceDispatcher) { ctrl.releaseInputForPause() }
                }
                overlayCoordinator?.setPausedUi(ctrl.paused)
            },
            onRequestPauseForCalibration = {
                val ctrl = controller ?: return@OverlayCoordinator
                ctrl.paused = true
                scope.launch(inferenceDispatcher) { ctrl.releaseInputForPause() }
            },
            onToggleDebugBoxes = {
                scope.launch {
                    repo.updateAppConfig { cfg ->
                        cfg.copy(debug = cfg.debug.copy(showDebugBoxes = !cfg.debug.showDebugBoxes))
                    }
                }
            },
            onPatchConfig = { patch ->
                scope.launch { repo.updateAppConfig(patch) }
            },
            onSaveCalibration = { saved ->
                scope.launch { repo.saveCalibration(saved) }
            },
            onStopService = { shutdownAndStop() },
        )
        overlayCoordinator = overlays

        val blockFrames = EndAxisTimeline.loadBlockFramesFromAssets(applicationContext)
        val ctrl = AssistPipelineController(
            configFlow = repo.appConfigFlow,
            calibrationFlow = repo.calibrationFlow,
            modelPathProvider = {
                repo.ensureMigrated()
                repo.modelPathFlow.first()
            },
            detectorFactory = { enableCache ->
                OnnxDetector(
                    nativeLibraryDir = applicationContext.applicationInfo.nativeLibraryDir,
                    cacheDir = applicationContext.cacheDir,
                    enableQnnContextCache = enableCache,
                )
            },
            frameSourceFactory = {
                val mpm = getSystemService(MediaProjectionManager::class.java)
                val projection = runCatching { mpm.getMediaProjection(resultCode, resultData) }.getOrNull()
                projection?.let { ScreenCaptureManager(applicationContext, it) }
            },
            inputFactory = { type, cap -> makeInputBackend(type, cap) },
            blockFramesMap = blockFrames,
            overlayMaskProvider = { screenW, screenH, rot -> overlays.getInferenceMaskRects(screenW, screenH, rot) },
            onReadyOverlays = { cfg, cal ->
                mainHandler.post { if (mySession == sessionId) overlays.setup(cfg, cal) }
            },
            onConfigChanged = { updated ->
                mainHandler.post { if (mySession == sessionId) overlays.onConfigUpdated(updated) }
            },
            onCalibrationChanged = { updated ->
                mainHandler.post { if (mySession == sessionId) overlays.onCalibrationUpdated(updated) }
            },
            onDebugWaiting = { w, h, rot ->
                overlays.updateDebugWaiting(w, h, rot)
            },
            onFrameOverlays = { st, fps, inferMs, text, showDebug, boxes, capW, capH, rot, maxScore, tag, tapPt, tapLbl, axisHud ->
                overlays.updateFrameOverlays(st, fps, inferMs, text, showDebug, boxes, capW, capH, rot, maxScore, tag, tapPt, tapLbl, axisHud)
            },
            onFinish = { message, appErr ->
                finishService(mySession, message, appErr)
            },
        )
        controller = ctrl

        loopJob = scope.launch(inferenceDispatcher) {
            // Wait for any previous cancelling session to finish cleanup before grabbing new resources (C6).
            runCatching { prevJob?.join() }
            try {
                ctrl.run()
            } finally {
                mainHandler.post { overlays.dismissAll() }
            }
        }
    }

    private fun makeInputBackend(type: InputBackendType, cap: FrameSource): TouchBackend = when (type) {
        InputBackendType.ROOT_TOUCH_MIXER -> RootTouchMixerBackend(applicationContext)
        InputBackendType.SHIZUKU_INJECT -> ShizukuTouchBackend(applicationContext) {
            cap.metrics.let { it.screenW to it.screenH }
        }
        InputBackendType.ACCESSIBILITY_GESTURE -> AccessibilityTouchBackend {
            cap.metrics.let { it.screenW to it.screenH }
        }
        InputBackendType.VISUAL_ONLY -> NoOpTouchBackend()
    }

    private fun finishService(finishedSession: Long, message: String, appError: AppError? = null) {
        mainHandler.post {
            if (finishedSession != sessionId) return@post
            overlayCoordinator?.dismissAll()
            AssistRuntimeBus.resetStopped(message, appError)
            runCatching { stopForeground(STOP_FOREGROUND_REMOVE) }
            stopSelfResult(lastStartId)
        }
    }

    private fun shutdownAndStop() {
        sessionId++
        loopJob?.cancel()
        overlayCoordinator?.dismissAll()
        AssistRuntimeBus.resetStopped()
        runCatching { stopForeground(STOP_FOREGROUND_REMOVE) }
        stopSelfResult(lastStartId)
    }

    override fun onDestroy() {
        sessionId++
        loopJob?.cancel()
        overlayCoordinator?.dismissAll()
        if (AssistRuntimeBus.state.value.serviceRunning) AssistRuntimeBus.resetStopped()
        scope.cancel()
        val job = loopJob
        if (job == null) {
            inferenceDispatcher.close()
        } else {
            job.invokeOnCompletion { inferenceDispatcher.close() }
        }
        super.onDestroy()
    }

    private fun createNotificationChannel() {
        val nm = getSystemService(NotificationManager::class.java)
        val ch = NotificationChannel(CHANNEL_ID, "速冻仔辅助运行", NotificationManager.IMPORTANCE_LOW)
        nm.createNotificationChannel(ch)
    }

    private fun buildNotification(): Notification {
        val openIntent = PendingIntent.getActivity(
            this,
            0,
            Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val stopIntent = PendingIntent.getService(
            this,
            1,
            Intent(this, CombatAssistService::class.java).apply { action = ACTION_STOP },
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.mipmap.ic_launcher)
            .setContentTitle("速冻仔辅助运行中")
            .setContentText("点击返回控制台，或点停止释放全部触控")
            .setOngoing(true)
            .setContentIntent(openIntent)
            .addAction(0, "停止辅助", stopIntent)
            .build()
    }
}
