package com.endfield.combatassist.ui.overlay

import android.annotation.SuppressLint
import android.content.Context
import android.content.res.Configuration
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.drawable.GradientDrawable
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.widget.LinearLayout
import android.widget.TextView
import com.endfield.combatassist.engine.CombatState
import com.endfield.combatassist.model.AppConfig
import com.endfield.combatassist.model.CombatConfig
import com.endfield.combatassist.observability.AppError
import com.endfield.combatassist.observability.AppLogger
import com.endfield.combatassist.observability.ErrorCode
import com.endfield.combatassist.util.fullDisplayBounds
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

class FloatingControlOverlay(
    private val context: Context,
    initialConfig: CombatConfig,
    private val onTogglePause: () -> Unit,
    private val onToggleDebugBoxes: () -> Unit,
    private val onOpenCalibration: () -> Unit,
    private val onPatchConfig: ((AppConfig) -> AppConfig) -> Unit,
    private val onStopService: () -> Unit,
) {
    private val wm = context.getSystemService(WindowManager::class.java)
    private val mainHandler = Handler(Looper.getMainLooper())
    @Volatile
    private var currentConfig = initialConfig
    @Volatile
    private var paused = false
    private var expanded = false
    private var lastUiPostMs: Long = 0L
    private var lastPostedState: CombatState? = null
    private var lastPostedText: String = ""
    private var lastPostedPaused: Boolean = false

    private var rootView: LinearLayout? = null
    private var dotView: View? = null
    private var statusView: TextView? = null
    private var pauseBtn: TextView? = null
    private var drawerView: LinearLayout? = null

    private var btnDodge: TextView? = null
    private var btnCombo: TextView? = null
    private var btnSkill: TextView? = null
    private var btnUlt: TextView? = null
    private var btnEndAxis: TextView? = null
    private var btnAxisHud: TextView? = null
    private var btnDebug: TextView? = null
    private var calibrationHintView: TextView? = null
    private var needsCalibrationHint: Boolean = false
    private val screenLoc = IntArray(2)

    @Volatile
    private var lastPixelBounds: IntArray? = null

    @Volatile
    private var prevPixelBounds: IntArray? = null

    @Volatile
    private var boundsUnionUntilMs: Long = 0L

    @Volatile
    private var lastMaskScreenW: Int = 0

    @Volatile
    private var lastMaskScreenH: Int = 0

    @Volatile
    private var lastMaskRotationDeg: Int = -1

    @SuppressLint("RtlHardcoded")
    private val layoutParams = WindowManager.LayoutParams(
        WindowManager.LayoutParams.WRAP_CONTENT,
        WindowManager.LayoutParams.WRAP_CONTENT,
        WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
        WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
        PixelFormat.TRANSLUCENT,
    ).apply {
        gravity = Gravity.TOP or Gravity.LEFT
        x = 24
        y = 140
    }

    @SuppressLint("ClickableViewAccessibility")
    fun show() {
        mainHandler.post {
            if (rootView != null) return@post

            val root = object : LinearLayout(context) {
                override fun onConfigurationChanged(newConfig: Configuration?) {
                    super.onConfigurationChanged(newConfig)
                    post {
                        clampLayoutParamsToDisplay(this)
                        refreshPixelBounds(this)
                    }
                    mainHandler.postDelayed({ refreshPixelBounds(this) }, 80L)
                }
            }.apply {
                orientation = LinearLayout.VERTICAL
                background = GradientDrawable().apply {
                    setColor(Color.argb(224, 15, 19, 26))
                    cornerRadius = 14f
                    // Neutral hairline border — avoids mimicking Endfield's #F5C400 gold HUD frames.
                    setStroke(1, Color.argb(120, 148, 163, 184))
                }
                setPadding(16, 10, 16, 10)
            }
            root.addOnLayoutChangeListener { v, _, _, _, _, _, _, _, _ ->
                refreshPixelBounds(v)
            }

            // Compact top pill row (draggable)
            val pillRow = LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
            }

            val dot = View(context).apply {
                background = GradientDrawable().apply {
                    shape = GradientDrawable.OVAL
                    setColor(Color.rgb(34, 197, 94))
                }
                layoutParams = LinearLayout.LayoutParams(22, 22).apply { rightMargin = 12 }
            }
            dotView = dot

            val status = TextView(context).apply {
                text = "待机"
                setTextColor(Color.rgb(242, 245, 250))
                typeface = android.graphics.Typeface.MONOSPACE
                textSize = 11.5f
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                ).apply { rightMargin = 14 }
            }
            statusView = status

            val pause = makeChip("暂停", Color.rgb(55, 65, 81)) {
                onTogglePause()
            }
            pauseBtn = pause

            val expandBtn = makeChip("▾", Color.rgb(55, 65, 81)) {
                expanded = !expanded
                drawerView?.visibility = if (expanded) View.VISIBLE else View.GONE
            }

            pillRow.addView(dot)
            pillRow.addView(status)
            pillRow.addView(pause)
            pillRow.addView(expandBtn)
            root.addView(pillRow)

            // Drag listener on pillRow
            var startX = 0
            var startY = 0
            var startScreenX = 0
            var startScreenY = 0
            var touchX = 0f
            var touchY = 0f
            var dragging = false
            pillRow.setOnTouchListener { _, ev ->
                when (ev.actionMasked) {
                    MotionEvent.ACTION_DOWN -> {
                        clampLayoutParamsToDisplay(root)
                        startX = layoutParams.x
                        startY = layoutParams.y
                        root.getLocationOnScreen(screenLoc)
                        startScreenX = screenLoc[0]
                        startScreenY = screenLoc[1]
                        touchX = ev.rawX
                        touchY = ev.rawY
                        dragging = false
                        true
                    }

                    MotionEvent.ACTION_MOVE -> {
                        val dx = (ev.rawX - touchX).toInt()
                        val dy = (ev.rawY - touchY).toInt()
                        if (abs(dx) > 8 || abs(dy) > 8) dragging = true
                        if (dragging) {
                            val disp = wm.fullDisplayBounds()
                            val maxX = (disp.width() - root.width).coerceAtLeast(0)
                            val maxY = (disp.height() - root.height).coerceAtLeast(0)
                            val nextX = (startX + dx).coerceIn(0, maxX)
                            val nextY = (startY + dy).coerceIn(0, maxY)
                            val appliedDx = nextX - startX
                            val appliedDy = nextY - startY
                            layoutParams.x = nextX
                            layoutParams.y = nextY
                            runCatching { wm.updateViewLayout(root, layoutParams) }
                            updateOptimisticBounds(
                                view = root,
                                screenX = (startScreenX + appliedDx).coerceIn(0, maxX),
                                screenY = (startScreenY + appliedDy).coerceIn(0, maxY),
                            )
                            root.postOnAnimation { refreshPixelBounds(root) }
                        }
                        true
                    }

                    MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                        if (ev.actionMasked == MotionEvent.ACTION_UP && !dragging) {
                            expanded = !expanded
                            drawerView?.visibility = if (expanded) View.VISIBLE else View.GONE
                        }
                        root.post { refreshPixelBounds(root) }
                        mainHandler.postDelayed({ rootView?.let(::refreshPixelBounds) }, 48L)
                        true
                    }

                    else -> false
                }
            }

            // Expandable quick drawer
            val drawer = LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                visibility = View.GONE
                setPadding(0, 12, 0, 4)
            }

            val row1 = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL }
            btnDodge = makeChip("闪避", activeColor(currentConfig.enableDodge)) {
                val nextVal = !currentConfig.enableDodge
                updateQuickToggles(currentConfig.copy(enableDodge = nextVal))
                onPatchConfig { it.copy(combat = it.combat.copy(enableDodge = nextVal)) }
            }
            btnCombo = makeChip("连携", activeColor(currentConfig.enableCombo)) {
                val nextVal = !currentConfig.enableCombo
                updateQuickToggles(currentConfig.copy(enableCombo = nextVal))
                onPatchConfig { it.copy(combat = it.combat.copy(enableCombo = nextVal)) }
            }
            btnSkill = makeChip("战技", activeColor(currentConfig.enableSkill)) {
                val nextVal = !currentConfig.enableSkill
                updateQuickToggles(currentConfig.copy(enableSkill = nextVal))
                onPatchConfig { it.copy(combat = it.combat.copy(enableSkill = nextVal)) }
            }
            btnUlt = makeChip("大招", activeColor(currentConfig.enableEndSkill)) {
                val nextVal = !currentConfig.enableEndSkill
                updateQuickToggles(currentConfig.copy(enableEndSkill = nextVal))
                onPatchConfig { it.copy(combat = it.combat.copy(enableEndSkill = nextVal)) }
            }
            row1.addView(btnDodge)
            row1.addView(btnCombo)
            row1.addView(btnSkill)
            row1.addView(btnUlt)

            val row2 = LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                setPadding(0, 10, 0, 0)
            }
            btnEndAxis = makeChip("排轴", activeColor(currentConfig.enableEndAxis)) {
                val nextVal = !currentConfig.enableEndAxis
                updateQuickToggles(currentConfig.copy(enableEndAxis = nextVal))
                onPatchConfig { it.copy(endAxis = it.endAxis.copy(enabled = nextVal)) }
            }
            btnAxisHud = makeChip("轴显", activeColor(currentConfig.showEndAxisHud)) {
                val nextVal = !currentConfig.showEndAxisHud
                updateQuickToggles(currentConfig.copy(showEndAxisHud = nextVal))
                onPatchConfig { it.copy(endAxis = it.endAxis.copy(showFloatingHud = nextVal)) }
            }.apply {
                visibility = if (currentConfig.enableEndAxis) View.VISIBLE else View.GONE
            }
            btnDebug = makeChip("识别框", activeColor(currentConfig.showDebugBoxes)) {
                val nextVal = !currentConfig.showDebugBoxes
                updateQuickToggles(currentConfig.copy(showDebugBoxes = nextVal))
                onToggleDebugBoxes()
            }
            val btnCalibrate = makeChip("校准", Color.rgb(37, 99, 235)) {
                onOpenCalibration()
            }
            val btnStop = makeChip("停止", Color.rgb(185, 28, 28)) {
                onStopService()
            }
            row2.addView(btnEndAxis)
            row2.addView(btnAxisHud)
            row2.addView(btnDebug)
            row2.addView(btnCalibrate)
            row2.addView(btnStop)

            drawer.addView(row1)
            drawer.addView(row2)

            val calHint = TextView(context).apply {
                text = "提示：尚未手动校准按键，如点击偏移可点「校准」微调"
                setTextColor(Color.rgb(148, 163, 184))
                textSize = 10.5f
                setPadding(4, 8, 4, 2)
                visibility = if (needsCalibrationHint) View.VISIBLE else View.GONE
                setOnClickListener { onOpenCalibration() }
            }
            calibrationHintView = calHint
            drawer.addView(calHint)

            drawerView = drawer
            root.addView(drawer)

            runCatching {
                wm.addView(root, layoutParams)
                rootView = root
                root.post { refreshPixelBounds(root) }
            }.onFailure { err ->
                AppLogger.logError(
                    AppError(
                        code = ErrorCode.OVERLAY_PERMISSION_MISSING,
                        module = "FloatingControlOverlay",
                        detail = err.message ?: err.javaClass.simpleName,
                        cause = err,
                    ),
                )
            }
        }
    }

    fun updateStatus(state: CombatState, fps: Float, inferMs: Long, text: String) {
        val now = System.currentTimeMillis()
        if (paused == lastPostedPaused &&
            state == lastPostedState &&
            text == lastPostedText &&
            now - lastUiPostMs < 100L
        ) {
            return
        }
        lastUiPostMs = now
        lastPostedState = state
        lastPostedText = text
        lastPostedPaused = paused
        mainHandler.post {
            val color = when {
                paused -> Color.rgb(234, 179, 8)
                state == CombatState.COMBAT -> Color.rgb(16, 185, 129)
                state == CombatState.PAUSED -> Color.rgb(245, 158, 11)
                else -> Color.rgb(148, 163, 184)
            }
            (dotView?.background as? GradientDrawable)?.setColor(color)
            val label = if (paused) "已暂停" else "${state.label} | ${fps.toInt()}fps ${inferMs}ms"
            statusView?.text = if (text.isNotBlank() && state == CombatState.COMBAT) "$label ($text)" else label
        }
    }

    fun setPausedUi(isPaused: Boolean) {
        paused = isPaused
        mainHandler.post {
            pauseBtn?.text = if (isPaused) "继续" else "暂停"
            (pauseBtn?.background as? GradientDrawable)?.setColor(
                if (isPaused) Color.rgb(22, 163, 74) else Color.rgb(55, 65, 81),
            )
            if (isPaused) {
                (dotView?.background as? GradientDrawable)?.setColor(Color.rgb(234, 179, 8))
                statusView?.text = "已暂停"
            }
        }
    }

    fun updateQuickToggles(config: CombatConfig) {
        currentConfig = config
        mainHandler.post {
            (btnDodge?.background as? GradientDrawable)?.setColor(activeColor(config.enableDodge))
            (btnCombo?.background as? GradientDrawable)?.setColor(activeColor(config.enableCombo))
            (btnSkill?.background as? GradientDrawable)?.setColor(activeColor(config.enableSkill))
            (btnUlt?.background as? GradientDrawable)?.setColor(activeColor(config.enableEndSkill))
            (btnEndAxis?.background as? GradientDrawable)?.setColor(activeColor(config.enableEndAxis))
            btnAxisHud?.visibility = if (config.enableEndAxis) View.VISIBLE else View.GONE
            (btnAxisHud?.background as? GradientDrawable)?.setColor(activeColor(config.showEndAxisHud))
            (btnDebug?.background as? GradientDrawable)?.setColor(activeColor(config.showDebugBoxes))
            rootView?.let { refreshPixelBounds(it) }
        }
    }

    fun setCalibrationHintVisible(show: Boolean) {
        needsCalibrationHint = show
        mainHandler.post {
            calibrationHintView?.visibility = if (show) View.VISIBLE else View.GONE
            rootView?.let { refreshPixelBounds(it) }
        }
    }

    /**
     * Returns the live normalized [nx1, ny1, nx2, ny2] screen rectangle of this floating window
     * so capture preprocessing can mask it with neutral letterbox gray before YOLO runs.
     */
    fun getNormalizedMaskRect(screenW: Int, screenH: Int, rotationDeg: Int = 0): FloatArray? {
        if (screenW <= 0 || screenH <= 0) return null
        if (screenW != lastMaskScreenW || screenH != lastMaskScreenH || rotationDeg != lastMaskRotationDeg) {
            lastMaskScreenW = screenW
            lastMaskScreenH = screenH
            lastMaskRotationDeg = rotationDeg
            mainHandler.post {
                rootView?.let { v ->
                    clampLayoutParamsToDisplay(v)
                    refreshPixelBounds(v)
                }
            }
        }
        val cur = lastPixelBounds ?: return null
        val prev = prevPixelBounds
        val x1: Int
        val y1: Int
        val x2: Int
        val y2: Int
        if (prev != null && SystemClock.uptimeMillis() < boundsUnionUntilMs) {
            x1 = min(cur[0], prev[0])
            y1 = min(cur[1], prev[1])
            x2 = max(cur[2], prev[2])
            y2 = max(cur[3], prev[3])
        } else {
            x1 = cur[0]
            y1 = cur[1]
            x2 = cur[2]
            y2 = cur[3]
        }

        // 10px margin covers >= 2.5 downsampled YOLO pixels at 2400->640, preventing bilinear edge bleed.
        val margin = 10
        val nx1 = ((x1 - margin).toFloat() / screenW.toFloat()).coerceIn(0f, 1f)
        val ny1 = ((y1 - margin).toFloat() / screenH.toFloat()).coerceIn(0f, 1f)
        val nx2 = ((x2 + margin).toFloat() / screenW.toFloat()).coerceIn(0f, 1f)
        val ny2 = ((y2 + margin).toFloat() / screenH.toFloat()).coerceIn(0f, 1f)
        return if (nx2 > nx1 && ny2 > ny1) floatArrayOf(nx1, ny1, nx2, ny2) else null
    }

    private fun clampLayoutParamsToDisplay(view: View) {
        val w = view.width
        val h = view.height
        if (w <= 0 || h <= 0) return
        val disp = wm.fullDisplayBounds()
        val maxX = (disp.width() - w).coerceAtLeast(0)
        val maxY = (disp.height() - h).coerceAtLeast(0)
        val clampedX = layoutParams.x.coerceIn(0, maxX)
        val clampedY = layoutParams.y.coerceIn(0, maxY)
        if (clampedX != layoutParams.x || clampedY != layoutParams.y) {
            layoutParams.x = clampedX
            layoutParams.y = clampedY
            runCatching { wm.updateViewLayout(view, layoutParams) }
        }
    }

    private fun publishBounds(next: IntArray) {
        val old = lastPixelBounds
        if (old != null && !old.contentEquals(next)) {
            prevPixelBounds = old
            boundsUnionUntilMs = SystemClock.uptimeMillis() + 80L
        }
        lastPixelBounds = next
    }

    private fun updateOptimisticBounds(view: View, screenX: Int, screenY: Int) {
        val w = view.width
        val h = view.height
        if (w <= 0 || h <= 0) return
        val x1 = screenX.coerceAtLeast(0)
        val y1 = screenY.coerceAtLeast(0)
        publishBounds(intArrayOf(x1, y1, x1 + w, y1 + h))
    }

    private fun refreshPixelBounds(view: View) {
        val w = view.width
        val h = view.height
        if (w <= 0 || h <= 0 || !view.isShown) return
        view.getLocationOnScreen(screenLoc)
        val x1 = screenLoc[0]
        val y1 = screenLoc[1]
        publishBounds(intArrayOf(x1, y1, x1 + w, y1 + h))
    }

    fun dismiss() {
        lastPixelBounds = null
        prevPixelBounds = null
        boundsUnionUntilMs = 0L
        lastMaskScreenW = 0
        lastMaskScreenH = 0
        lastMaskRotationDeg = -1
        mainHandler.post {
            rootView?.let { v -> runCatching { wm.removeViewImmediate(v) } }
            rootView = null
            lastPixelBounds = null
            prevPixelBounds = null
        }
    }

    private fun activeColor(enabled: Boolean): Int =
        if (enabled) Color.rgb(15, 118, 110) else Color.rgb(42, 50, 66)

    private fun makeChip(label: String, bgColor: Int, onClick: () -> Unit): TextView {
        return TextView(context).apply {
            text = label
            setTextColor(Color.WHITE)
            textSize = 11.5f
            typeface = android.graphics.Typeface.DEFAULT_BOLD
            setPadding(16, 7, 16, 7)
            background = GradientDrawable().apply {
                setColor(bgColor)
                cornerRadius = 6f
                setStroke(1, Color.argb(95, 148, 163, 184))
            }
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT,
            ).apply {
                rightMargin = 8
            }
            setOnClickListener { onClick() }
        }
    }
}
