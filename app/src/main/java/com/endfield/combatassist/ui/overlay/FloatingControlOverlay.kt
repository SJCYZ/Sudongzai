package com.endfield.combatassist.ui.overlay

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.drawable.GradientDrawable
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.widget.LinearLayout
import android.widget.TextView
import com.endfield.combatassist.engine.CombatState
import com.endfield.combatassist.model.CombatConfig
import kotlin.math.abs

class FloatingControlOverlay(
    private val context: Context,
    initialConfig: CombatConfig,
    private val onTogglePause: () -> Unit,
    private val onToggleDebugBoxes: () -> Unit,
    private val onOpenCalibration: () -> Unit,
    private val onUpdateConfig: (CombatConfig) -> Unit,
    private val onStopService: () -> Unit,
) {
    private val wm = context.getSystemService(WindowManager::class.java)
    private val mainHandler = Handler(Looper.getMainLooper())
    private var currentConfig = initialConfig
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
    private var btnDebug: TextView? = null

    private val layoutParams = WindowManager.LayoutParams(
        WindowManager.LayoutParams.WRAP_CONTENT,
        WindowManager.LayoutParams.WRAP_CONTENT,
        WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
        WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
        PixelFormat.TRANSLUCENT,
    ).apply {
        gravity = Gravity.TOP or Gravity.START
        x = 24
        y = 140
    }

    @SuppressLint("ClickableViewAccessibility")
    fun show() {
        mainHandler.post {
            if (rootView != null) return@post

            val root = LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                background = GradientDrawable().apply {
                    setColor(Color.argb(232, 13, 16, 22))
                    cornerRadius = 12f
                    setStroke(3, Color.rgb(245, 196, 0))
                }
                setPadding(18, 12, 18, 12)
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
            var touchX = 0f
            var touchY = 0f
            var dragging = false
            pillRow.setOnTouchListener { _, ev ->
                when (ev.actionMasked) {
                    MotionEvent.ACTION_DOWN -> {
                        startX = layoutParams.x
                        startY = layoutParams.y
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
                            layoutParams.x = startX + dx
                            layoutParams.y = startY + dy
                            runCatching { wm.updateViewLayout(root, layoutParams) }
                        }
                        true
                    }

                    MotionEvent.ACTION_UP -> {
                        if (!dragging) {
                            expanded = !expanded
                            drawerView?.visibility = if (expanded) View.VISIBLE else View.GONE
                        }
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
                val next = currentConfig.copy(enableDodge = !currentConfig.enableDodge)
                applyConfig(next)
            }
            btnCombo = makeChip("连携", activeColor(currentConfig.enableCombo)) {
                val next = currentConfig.copy(enableCombo = !currentConfig.enableCombo)
                applyConfig(next)
            }
            btnSkill = makeChip("战技", activeColor(currentConfig.enableSkill)) {
                val next = currentConfig.copy(enableSkill = !currentConfig.enableSkill)
                applyConfig(next)
            }
            btnUlt = makeChip("大招", activeColor(currentConfig.enableEndSkill)) {
                val next = currentConfig.copy(enableEndSkill = !currentConfig.enableEndSkill)
                applyConfig(next)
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
                val next = currentConfig.copy(enableEndAxis = !currentConfig.enableEndAxis)
                applyConfig(next)
            }
            btnDebug = makeChip("识别框", activeColor(currentConfig.showDebugBoxes)) {
                onToggleDebugBoxes()
            }
            val btnCalibrate = makeChip("校准", Color.rgb(37, 99, 235)) {
                onOpenCalibration()
            }
            val btnStop = makeChip("停止", Color.rgb(185, 28, 28)) {
                onStopService()
            }
            row2.addView(btnEndAxis)
            row2.addView(btnDebug)
            row2.addView(btnCalibrate)
            row2.addView(btnStop)

            drawer.addView(row1)
            drawer.addView(row2)
            drawerView = drawer
            root.addView(drawer)

            wm.addView(root, layoutParams)
            rootView = root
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
            (btnDebug?.background as? GradientDrawable)?.setColor(activeColor(config.showDebugBoxes))
        }
    }

    fun dismiss() {
        mainHandler.post {
            rootView?.let { v -> runCatching { wm.removeViewImmediate(v) } }
            rootView = null
        }
    }

    private fun applyConfig(updated: CombatConfig) {
        updateQuickToggles(updated)
        onUpdateConfig(updated)
    }

    private fun activeColor(enabled: Boolean): Int =
        if (enabled) Color.rgb(212, 162, 0) else Color.rgb(42, 50, 66)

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
                setStroke(1, Color.argb(110, 245, 196, 0))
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
