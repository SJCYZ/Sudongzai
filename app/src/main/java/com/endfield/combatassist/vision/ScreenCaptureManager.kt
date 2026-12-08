package com.endfield.combatassist.vision

import android.content.Context
import android.graphics.PixelFormat
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.Image
import android.media.ImageReader
import android.media.projection.MediaProjection
import android.os.Handler
import android.os.HandlerThread
import android.view.Display
import android.view.Surface
import android.view.WindowManager
import com.endfield.combatassist.util.fullDisplayBounds
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.withTimeoutOrNull
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.max
import kotlin.math.roundToInt

class ScreenCaptureManager(
    private val context: Context,
    private val projection: MediaProjection,
) : FrameSource {
    data class ScreenMetrics(
        val screenW: Int,
        val screenH: Int,
        val capW: Int,
        val capH: Int,
        val densityDpi: Int,
        val rotationDeg: Int,
    )

    private val captureLock = Any()
    private val displayManager: DisplayManager? = context.getSystemService(DisplayManager::class.java)
    private var handlerThread: HandlerThread? = null
    private var handler: Handler? = null
    private var imageReader: ImageReader? = null
    private var virtualDisplay: VirtualDisplay? = null

    private val orientationDirty = AtomicBoolean(true)
    private val frameSignal = Channel<Unit>(Channel.CONFLATED)
    private var lastRawRotation: Int = -1
    private var lastMetricsCheckMs: Long = 0L

    @Volatile
    private var targetLongSide: Int = OnnxDetector.INPUT_SIZE

    @Volatile
    override var metrics: ScreenMetrics = readScreenMetrics()
        private set

    override fun setTargetLongSide(longSide: Int) {
        val clamped = longSide.coerceIn(320, 1920)
        if (targetLongSide != clamped) {
            targetLongSide = clamped
            orientationDirty.set(true)
        }
    }

    private val running = AtomicBoolean(false)

    private val displayListener = object : DisplayManager.DisplayListener {
        override fun onDisplayAdded(displayId: Int) = Unit
        override fun onDisplayRemoved(displayId: Int) = Unit
        override fun onDisplayChanged(displayId: Int) {
            if (displayId == Display.DEFAULT_DISPLAY) {
                orientationDirty.set(true)
            }
        }
    }

    private val projectionCallback = object : MediaProjection.Callback() {
        override fun onStop() {
            stop()
        }

        override fun onCapturedContentResize(width: Int, height: Int) {
            orientationDirty.set(true)
            refreshOrientationIfChanged()
        }
    }

    override fun isRunning(): Boolean = running.get()

    override fun start(): Unit = synchronized(captureLock) {
        if (!running.compareAndSet(false, true)) return
        val thread = HandlerThread("ScreenCapture").apply { start() }
        val h = Handler(thread.looper)
        handlerThread = thread
        handler = h

        // Android 14+ requires registering callback before createVirtualDisplay,
        // and forbids calling createVirtualDisplay more than once per MediaProjection token.
        projection.registerCallback(projectionCallback, h)
        runCatching { displayManager?.registerDisplayListener(displayListener, h) }

        val m = readScreenMetrics()
        metrics = m
        orientationDirty.set(false)
        lastMetricsCheckMs = System.currentTimeMillis()
        lastRawRotation = displayManager?.getDisplay(Display.DEFAULT_DISPLAY)?.rotation ?: Surface.ROTATION_0
        val reader = ImageReader.newInstance(m.capW, m.capH, PixelFormat.RGBA_8888, 3)
        reader.setOnImageAvailableListener({ frameSignal.trySend(Unit) }, h)
        imageReader = reader
        virtualDisplay = projection.createVirtualDisplay(
            "EndfieldCombatCapture",
            m.capW,
            m.capH,
            m.densityDpi,
            DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR,
            reader.surface,
            null,
            h,
        )
    }

    /**
     * Checks live display dimensions/rotation and resizes the existing VirtualDisplay in place
     * without recreating it (recreating VirtualDisplay throws SecurityException on Android 14+).
     * Returns true if the capture surface was resized during this check.
     */
    fun refreshOrientationIfChanged(): Boolean = synchronized(captureLock) {
        if (!running.get()) return false
        val vd = virtualDisplay ?: return false

        val nowMs = System.currentTimeMillis()
        val curRotation = displayManager?.getDisplay(Display.DEFAULT_DISPLAY)?.rotation ?: Surface.ROTATION_0
        val dirty = orientationDirty.getAndSet(false)
        if (!dirty && curRotation == lastRawRotation && nowMs - lastMetricsCheckMs < 1000L) {
            return false
        }
        lastRawRotation = curRotation
        lastMetricsCheckMs = nowMs

        val current = readScreenMetrics()
        val prev = metrics
        metrics = current

        if (current.capW != prev.capW || current.capH != prev.capH || current.densityDpi != prev.densityDpi) {
            val oldReader = imageReader
            var newReader: ImageReader? = null
            try {
                vd.surface = null
                imageReader = null
                runCatching { oldReader?.close() }
                vd.resize(current.capW, current.capH, current.densityDpi)
                newReader = ImageReader.newInstance(current.capW, current.capH, PixelFormat.RGBA_8888, 3)
                handler?.let { h -> newReader.setOnImageAvailableListener({ frameSignal.trySend(Unit) }, h) }
                imageReader = newReader
                vd.surface = newReader.surface
                return true
            } catch (_: Throwable) {
                runCatching { newReader?.close() }
                imageReader = null
                stop()
                return false
            }
        }
        return false
    }

    /**
     * Acquires the latest hardware-scaled frame, copies/normalizes pixels into detector's buffer
     * while holding captureLock, closes Image immediately, then executes ONNX inference lock-free.
     */
    override suspend fun detectLatestFrame(
        detector: VisionDetector,
        confThreshold: Float,
        maskNormRect: FloatArray?,
    ): OnnxDetector.DetectResult? {
        var imgW = 0
        var imgH = 0
        var prepErr = 0

        synchronized(captureLock) {
            if (!running.get()) return null
            if (refreshOrientationIfChanged()) {
                // Skip this transition frame so the new ImageReader receives a fresh rotated frame next tick.
                return null
            }
            val reader = imageReader ?: return null
            frameSignal.tryReceive()
            var image: Image? = null
            try {
                image = reader.acquireLatestImage() ?: return null
                val plane = image.planes.firstOrNull() ?: return null
                imgW = image.width
                imgH = image.height
                prepErr = detector.prepareFromRgba(
                    rgbaBuffer = plane.buffer,
                    width = imgW,
                    height = imgH,
                    rowStride = plane.rowStride,
                    pixelStride = plane.pixelStride,
                    maskNormRect = maskNormRect,
                )
            } catch (_: IllegalStateException) {
                return null
            } catch (_: UnsupportedOperationException) {
                return null
            } finally {
                runCatching { image?.close() }
            }
        }

        if (prepErr != 0) {
            return OnnxDetector.DetectResult(emptyList(), 0f, imgW, imgH, errorCode = prepErr)
        }
        return detector.runPrepared(imgW, imgH, confThreshold)
    }

    override suspend fun awaitNextFrame(timeoutMs: Long) {
        withTimeoutOrNull(timeoutMs) {
            frameSignal.receive()
        }
    }

    override fun stop(): Unit = synchronized(captureLock) {
        if (!running.compareAndSet(true, false)) return
        runCatching { displayManager?.unregisterDisplayListener(displayListener) }
        runCatching { projection.unregisterCallback(projectionCallback) }
        runCatching { virtualDisplay?.release() }
        runCatching { imageReader?.close() }
        runCatching { projection.stop() }
        runCatching { handlerThread?.quitSafely() }
        virtualDisplay = null
        imageReader = null
        handler = null
        handlerThread = null
    }

    private fun readScreenMetrics(): ScreenMetrics {
        val defaultDisplay = displayManager?.getDisplay(Display.DEFAULT_DISPLAY)
        val displayCtx = defaultDisplay?.let { context.createDisplayContext(it) } ?: context
        val wm = displayCtx.getSystemService(WindowManager::class.java)

        val rotation = defaultDisplay?.rotation ?: Surface.ROTATION_0
        val rotDeg = when (rotation) {
            Surface.ROTATION_90 -> 90
            Surface.ROTATION_180 -> 180
            Surface.ROTATION_270 -> 270
            else -> 0
        }

        val bounds = wm?.fullDisplayBounds()
        val mode = defaultDisplay?.mode
        val (w, h) = resolveOrientedDimensions(
            boundsW = bounds?.width() ?: 0,
            boundsH = bounds?.height() ?: 0,
            physicalW = mode?.physicalWidth ?: 0,
            physicalH = mode?.physicalHeight ?: 0,
            rotDeg = rotDeg,
        )

        val (capW, capH) = resolveCaptureDimensions(w, h, targetLongSide)
        val dpi = displayCtx.resources.displayMetrics.densityDpi.coerceAtLeast(160)

        return ScreenMetrics(
            screenW = w,
            screenH = h,
            capW = capW,
            capH = capH,
            densityDpi = dpi,
            rotationDeg = rotDeg,
        )
    }

    companion object {
        internal fun resolveCaptureDimensions(
            screenW: Int,
            screenH: Int,
            targetLongSide: Int = OnnxDetector.INPUT_SIZE,
        ): Pair<Int, Int> {
            val clampedTarget = targetLongSide.coerceIn(320, 1920)
            val longSide = max(screenW, screenH).coerceAtLeast(1).toFloat()
            val scale = (clampedTarget.toFloat() / longSide).coerceAtMost(1f)
            val capW = ((screenW * scale).roundToInt() and 0xFFFE).coerceAtLeast(2)
            val capH = ((screenH * scale).roundToInt() and 0xFFFE).coerceAtLeast(2)
            return capW to capH
        }

        internal fun resolveOrientedDimensions(
            boundsW: Int,
            boundsH: Int,
            physicalW: Int,
            physicalH: Int,
            rotDeg: Int,
        ): Pair<Int, Int> {
            val swapped = rotDeg == 90 || rotDeg == 270
            val modeW: Int
            val modeH: Int
            if (physicalW > 0 && physicalH > 0) {
                if (swapped) {
                    modeW = physicalH
                    modeH = physicalW
                } else {
                    modeW = physicalW
                    modeH = physicalH
                }
            } else {
                modeW = 0
                modeH = 0
            }

            if (boundsW > 0 && boundsH > 0 && modeW > 0 && modeH > 0) {
                val boundsLandscape = boundsW >= boundsH
                val modeLandscape = modeW >= modeH
                return if (boundsLandscape == modeLandscape) {
                    boundsW.coerceAtLeast(1) to boundsH.coerceAtLeast(1)
                } else {
                    // Some OEM ROMs lag updating Service WindowMetrics bounds across portrait/landscape transitions.
                    boundsH.coerceAtLeast(1) to boundsW.coerceAtLeast(1)
                }
            }

            if (modeW > 0 && modeH > 0) {
                return modeW.coerceAtLeast(1) to modeH.coerceAtLeast(1)
            }
            return boundsW.coerceAtLeast(1) to boundsH.coerceAtLeast(1)
        }
    }
}
