package com.endfield.combatassist.input

import android.annotation.SuppressLint
import android.os.SystemClock
import android.view.InputDevice
import android.view.InputEvent
import android.view.MotionEvent
import java.lang.reflect.Method
import java.util.concurrent.TimeUnit
import kotlin.system.exitProcess

/**
 * Shizuku UserService running in shell/root privileged process.
 * Fallback touch injector using InputManager.injectInputEvent when Root touch_mixer is disabled.
 */
@SuppressLint("PrivateApi", "DiscouragedPrivateApi")
class ShizukuInputService : IShizukuInputService.Stub() {

    companion object {
        const val ACTION_DOWN = 0
        const val ACTION_MOVE = 1
        const val ACTION_UP = 2
        private const val MAX_SLOTS = 6
        private const val POINTER_ID_BASE = 10
        private val PACKAGE_NAME_REGEX = Regex("^[A-Za-z0-9_.]+$")
    }

    private data class SlotPointer(
        val slot: Int,
        val pointerId: Int,
        var x: Float,
        var y: Float,
    )

    private val lock = Any()
    private val active = mutableListOf<SlotPointer>()
    private var downTime: Long = 0L

    private val propBuf = Array(MAX_SLOTS) {
        MotionEvent.PointerProperties().apply { toolType = MotionEvent.TOOL_TYPE_FINGER }
    }
    private val coordBuf = Array(MAX_SLOTS) { MotionEvent.PointerCoords() }

    private var managerObj: Any? = null
    private var injectMethod: Method? = null
    private var setDisplayIdMethod: Method? = null

    private fun ensureReflection(): Boolean {
        if (managerObj != null && injectMethod != null) return true
        return runCatching {
            val imClass = android.hardware.input.InputManager::class.java
            val instance = runCatching {
                imClass.getMethod("getInstance").invoke(null)
            }.getOrNull() ?: run {
                val imgClass = Class.forName("android.hardware.input.InputManagerGlobal")
                imgClass.getMethod("getInstance").invoke(null)
            }
            val inj = instance.javaClass.getMethod("injectInputEvent", InputEvent::class.java, Int::class.javaPrimitiveType)
            val setDisp = runCatching {
                InputEvent::class.java.getMethod("setDisplayId", Int::class.javaPrimitiveType)
            }.getOrNull()
            managerObj = instance
            injectMethod = inj
            setDisplayIdMethod = setDisp
            true
        }.getOrDefault(false)
    }

    override fun injectTouch(slot: Int, actionKind: Int, px: Float, py: Float): Boolean = synchronized(lock) {
        if (slot !in 0 until MAX_SLOTS || !ensureReflection()) return false
        val now = SystemClock.uptimeMillis()

        return when (actionKind) {
            ACTION_DOWN -> {
                val existing = active.indexOfFirst { it.slot == slot }
                if (existing >= 0) {
                    active[existing].x = px
                    active[existing].y = py
                    sendEvent(now, MotionEvent.ACTION_MOVE, -1)
                } else {
                    val wasEmpty = active.isEmpty()
                    if (wasEmpty) downTime = now
                    active.add(SlotPointer(slot, POINTER_ID_BASE + slot, px, py))
                    val action = if (wasEmpty) {
                        MotionEvent.ACTION_DOWN
                    } else {
                        MotionEvent.ACTION_POINTER_DOWN or ((active.size - 1) shl MotionEvent.ACTION_POINTER_INDEX_SHIFT)
                    }
                    sendEvent(now, action, -1)
                }
            }

            ACTION_MOVE -> {
                val idx = active.indexOfFirst { it.slot == slot }
                if (idx < 0) return true
                active[idx].x = px
                active[idx].y = py
                sendEvent(now, MotionEvent.ACTION_MOVE, -1)
            }

            ACTION_UP -> {
                val idx = active.indexOfFirst { it.slot == slot }
                if (idx < 0) return true
                active[idx].x = px
                active[idx].y = py
                val action = if (active.size == 1) {
                    MotionEvent.ACTION_UP
                } else {
                    MotionEvent.ACTION_POINTER_UP or (idx shl MotionEvent.ACTION_POINTER_INDEX_SHIFT)
                }
                val ok = sendEvent(now, action, idx)
                active.removeAt(idx)
                ok
            }

            else -> false
        }
    }

    override fun releaseAll(): Unit = synchronized(lock) {
        if (active.isEmpty() || !ensureReflection()) return
        val now = SystemClock.uptimeMillis()
        sendEvent(now, MotionEvent.ACTION_CANCEL, -1)
        active.clear()
    }

    override fun grantAppOps(packageName: String): Boolean {
        if (!PACKAGE_NAME_REGEX.matches(packageName)) return false
        return runAppOpsCommand(packageName, "PROJECT_MEDIA") &&
            runAppOpsCommand(packageName, "SYSTEM_ALERT_WINDOW")
    }

    private fun runAppOpsCommand(packageName: String, op: String): Boolean = runCatching {
        val proc = ProcessBuilder("appops", "set", packageName, op, "allow")
            .redirectErrorStream(true)
            .start()
        try {
            runCatching { proc.outputStream.close() }
            val finished = proc.waitFor(5L, TimeUnit.SECONDS)
            if (!finished) {
                proc.destroyForcibly()
                return false
            }
            runCatching { proc.inputStream.use { it.readBytes() } }
            proc.exitValue() == 0
        } finally {
            runCatching { proc.inputStream.close() }
            runCatching { proc.errorStream.close() }
            runCatching { proc.outputStream.close() }
        }
    }.getOrDefault(false)

    override fun destroy() {
        releaseAll()
        exitProcess(0)
    }

    private fun sendEvent(eventTime: Long, action: Int, liftingIndex: Int): Boolean {
        val count = active.size
        if (count == 0) return false
        val isCancel = (action and MotionEvent.ACTION_MASK) == MotionEvent.ACTION_CANCEL
        for (i in 0 until count) {
            val p = active[i]
            propBuf[i].id = p.pointerId
            coordBuf[i].x = p.x.coerceAtLeast(0f)
            coordBuf[i].y = p.y.coerceAtLeast(0f)
            coordBuf[i].pressure = if (isCancel || i == liftingIndex) 0f else 1f
            coordBuf[i].size = 1f
        }
        val ev = MotionEvent.obtain(
            downTime,
            eventTime,
            action,
            count,
            propBuf,
            coordBuf,
            0,
            0,
            1f,
            1f,
            0,
            0,
            InputDevice.SOURCE_TOUCHSCREEN,
            0,
        )
        return try {
            setDisplayIdMethod?.invoke(ev, 0)
            (injectMethod?.invoke(managerObj, ev, 0) as? Boolean) ?: false
        } catch (_: Throwable) {
            false
        } finally {
            ev.recycle()
        }
    }
}
