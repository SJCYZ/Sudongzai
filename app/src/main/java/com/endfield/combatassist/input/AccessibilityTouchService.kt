package com.endfield.combatassist.input

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.content.Intent
import android.graphics.Path
import android.os.Handler
import android.os.Looper
import android.view.accessibility.AccessibilityEvent
import com.endfield.combatassist.observability.AppError
import com.endfield.combatassist.observability.AppLogger
import com.endfield.combatassist.observability.ErrorCode
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong

/**
 * Minimal-privilege AccessibilityService dedicated strictly to dispatching combat touch gestures
 * as a zero-ADB fallback channel (does NOT read window content or intercept accessibility events).
 */
class AccessibilityTouchService : AccessibilityService() {

    private val mainHandler = Handler(Looper.getMainLooper())
    private val gestureInFlight = AtomicBoolean(false)
    private val gestureGen = AtomicLong(0L)

    override fun onServiceConnected() {
        super.onServiceConnected()
        instance = this
        gestureGen.incrementAndGet()
        gestureInFlight.set(false)
        AppLogger.info("Accessibility", "AccessibilityTouchService connected")
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) = Unit

    override fun onInterrupt() {
        gestureGen.incrementAndGet()
        gestureInFlight.set(false)
    }

    override fun onUnbind(intent: Intent?): Boolean {
        if (instance === this) {
            instance = null
        }
        gestureGen.incrementAndGet()
        gestureInFlight.set(false)
        AppLogger.info("Accessibility", "AccessibilityTouchService unbound")
        return super.onUnbind(intent)
    }

    override fun onDestroy() {
        if (instance === this) {
            instance = null
        }
        gestureGen.incrementAndGet()
        gestureInFlight.set(false)
        AppLogger.info("Accessibility", "AccessibilityTouchService disconnected")
        super.onDestroy()
    }

    /**
     * Dispatches a single tap/hold gesture. When [preempt] is true (e.g. P0 Dodge),
     * intentionally supersedes any in-flight gesture (such as a 1.5s ultimate hold)
     * and tracks a generation ID so the cancelled callback cannot clobber the new gesture.
     */
    fun dispatchTapGesture(
        px: Float,
        py: Float,
        maxW: Int,
        maxH: Int,
        durationMs: Int,
        preempt: Boolean = false,
    ): Boolean {
        if (!px.isFinite() || !py.isFinite()) return false
        val safeW = (maxW - 1).coerceAtLeast(1).toFloat()
        val safeH = (maxH - 1).coerceAtLeast(1).toFloat()
        val clampedX = px.coerceIn(1f, safeW)
        val clampedY = py.coerceIn(1f, safeH)
        val safeDuration = durationMs.coerceIn(25, 3000).toLong()

        val myGen: Long
        if (preempt) {
            myGen = gestureGen.incrementAndGet()
            gestureInFlight.set(true)
        } else {
            if (!gestureInFlight.compareAndSet(false, true)) {
                return false
            }
            myGen = gestureGen.incrementAndGet()
        }

        val path = Path().apply { moveTo(clampedX, clampedY) }
        val stroke = GestureDescription.StrokeDescription(path, 0L, safeDuration)
        val gesture = GestureDescription.Builder().addStroke(stroke).build()
        mainHandler.post {
            if (gestureGen.get() != myGen) return@post
            val ok = runCatching {
                dispatchGesture(
                    gesture,
                    object : GestureResultCallback() {
                        override fun onCompleted(gestureDescription: GestureDescription?) {
                            if (gestureGen.get() == myGen) {
                                gestureInFlight.set(false)
                            }
                        }

                        override fun onCancelled(gestureDescription: GestureDescription?) {
                            val wasSuperseded = gestureGen.get() != myGen
                            if (!wasSuperseded) {
                                gestureInFlight.set(false)
                                AppLogger.logError(
                                    AppError(
                                        code = ErrorCode.ACCESSIBILITY_GESTURE_FAILED,
                                        module = "Accessibility",
                                        detail = "Gesture cancelled by system",
                                    ),
                                )
                            }
                        }
                    },
                    null,
                )
            }.getOrDefault(false)
            if (!ok) {
                if (gestureGen.get() == myGen) {
                    gestureInFlight.set(false)
                }
                AppLogger.warn("Accessibility", "dispatchGesture returned false", ErrorCode.ACCESSIBILITY_GESTURE_FAILED)
            }
        }
        return true
    }

    companion object {
        @Volatile
        var instance: AccessibilityTouchService? = null
            private set

        fun isConnected(): Boolean = instance != null
    }
}
