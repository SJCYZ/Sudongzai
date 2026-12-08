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

    @Volatile
    private var activeGestureLowPriority: Boolean = false

    override fun onServiceConnected() {
        super.onServiceConnected()
        instance = this
        cancelActiveState()
        AppLogger.info("Accessibility", "AccessibilityTouchService connected")
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) = Unit

    override fun onInterrupt() {
        cancelActiveState()
    }

    override fun onUnbind(intent: Intent?): Boolean {
        if (instance === this) {
            instance = null
        }
        cancelActiveState()
        AppLogger.info("Accessibility", "AccessibilityTouchService unbound")
        return super.onUnbind(intent)
    }

    override fun onDestroy() {
        if (instance === this) {
            instance = null
        }
        cancelActiveState()
        AppLogger.info("Accessibility", "AccessibilityTouchService disconnected")
        super.onDestroy()
    }

    fun cancelActiveState() {
        gestureGen.incrementAndGet()
        activeGestureLowPriority = false
        gestureInFlight.set(false)
    }

    /**
     * Dispatches a single tap/hold gesture.
     * - [preempt] (e.g. P0 Dodge) supersedes any in-flight gesture including a 1.5s ultimate hold.
     * - Normal combat actions ([lowPriority] == false: Combo, Skill, Break, Ultimate) automatically
     *   supersede an in-flight [lowPriority] basic-attack pulse so periodic basic attacks never drop skills.
     */
    fun dispatchTapGesture(
        px: Float,
        py: Float,
        maxW: Int,
        maxH: Int,
        durationMs: Int,
        preempt: Boolean = false,
        lowPriority: Boolean = false,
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
            activeGestureLowPriority = false
            gestureInFlight.set(true)
        } else if (!lowPriority) {
            if (gestureInFlight.compareAndSet(false, true)) {
                myGen = gestureGen.incrementAndGet()
                activeGestureLowPriority = false
            } else if (activeGestureLowPriority) {
                // Supersede short basic-attack pulse immediately so Combo/Skill/Ultimate is never dropped.
                myGen = gestureGen.incrementAndGet()
                activeGestureLowPriority = false
                gestureInFlight.set(true)
            } else {
                return false
            }
        } else {
            if (!gestureInFlight.compareAndSet(false, true)) {
                return false
            }
            myGen = gestureGen.incrementAndGet()
            activeGestureLowPriority = true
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
                                activeGestureLowPriority = false
                                gestureInFlight.set(false)
                            }
                        }

                        override fun onCancelled(gestureDescription: GestureDescription?) {
                            val wasSuperseded = gestureGen.get() != myGen
                            if (!wasSuperseded) {
                                activeGestureLowPriority = false
                                gestureInFlight.set(false)
                                if (!lowPriority) {
                                    AppLogger.logError(
                                        AppError(
                                            code = ErrorCode.ACCESSIBILITY_GESTURE_FAILED,
                                            module = "Accessibility",
                                            detail = "Gesture cancelled by system",
                                        ),
                                    )
                                }
                            }
                        }
                    },
                    null,
                )
            }.getOrDefault(false)
            if (!ok) {
                if (gestureGen.get() == myGen) {
                    activeGestureLowPriority = false
                    gestureInFlight.set(false)
                }
                if (!lowPriority) {
                    AppLogger.warn("Accessibility", "dispatchGesture returned false", ErrorCode.ACCESSIBILITY_GESTURE_FAILED)
                }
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
