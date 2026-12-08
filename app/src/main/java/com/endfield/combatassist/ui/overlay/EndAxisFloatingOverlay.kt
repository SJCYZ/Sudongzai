package com.endfield.combatassist.ui.overlay

import android.annotation.SuppressLint
import android.content.Context
import android.content.res.Configuration
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.text.TextUtils
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.widget.LinearLayout
import android.widget.TextView
import com.endfield.combatassist.engine.EndAxisHudPhase
import com.endfield.combatassist.engine.EndAxisHudSnapshot
import com.endfield.combatassist.util.fullDisplayBounds
import java.util.Locale
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/**
 * Compact, semi-transparent in-game floating HUD showing live EndAxis state, cycle progress,
 * next-action countdown, and 1-step lookahead.
 *
 * Attached to WindowManager strictly when EndAxis is enabled AND `showFloatingHud` is true.
 * Exposes live physical bounds for JNI pre-inference `114/255` pixel masking so YOLO can
 * never misdetect it as an in-game HUD element.
 */
class EndAxisFloatingOverlay(
    private val context: Context,
    private val onHideRequested: () -> Unit,
) {
    private val wm = context.getSystemService(WindowManager::class.java)
    private val mainHandler = Handler(Looper.getMainLooper())
    private val density = context.resources.displayMetrics.density.coerceAtLeast(1f)

    private fun dp(v: Float): Int = (v * density + 0.5f).toInt()

    @Volatile
    private var wantVisible: Boolean = false

    @Volatile
    private var servicePaused: Boolean = false

    private var rootView: LinearLayout? = null
    private var dotView: View? = null
    private var titleView: TextView? = null
    private var timeView: TextView? = null
    private var primarySeqView: TextView? = null
    private var lookaheadView: TextView? = null
    private var progressView: ProgressHairlineView? = null

    private var lastPostMs: Long = 0L
    private var lastPhase: EndAxisHudPhase? = null
    private var lastPrimaryKey: String = ""
    private var lastSnapshot: EndAxisHudSnapshot? = null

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
        y = 236
    }

    fun setVisible(visible: Boolean) {
        wantVisible = visible
        if (!visible) {
            lastPixelBounds = null
            prevPixelBounds = null
        }
        mainHandler.post {
            if (wantVisible) {
                ensureAttached()
                lastSnapshot?.let { renderSnapshotOnMain(it) }
            } else {
                detachOnMain()
            }
        }
    }

    fun setServicePaused(paused: Boolean) {
        if (servicePaused == paused) return
        servicePaused = paused
        mainHandler.post {
            lastSnapshot?.let { renderSnapshotOnMain(it) }
        }
    }

    fun updateSnapshot(snapshot: EndAxisHudSnapshot?) {
        lastSnapshot = snapshot
        if (!wantVisible || snapshot == null) return

        val now = SystemClock.uptimeMillis()
        val key = "${snapshot.phase}:${snapshot.nextAction?.operatorSlot}:${snapshot.nextAction?.isUltimate}:${snapshot.completedSteps}:${snapshot.detailText}:$servicePaused"
        if (key == lastPrimaryKey && snapshot.phase == lastPhase && now - lastPostMs < 65L) {
            return
        }
        lastPostMs = now
        lastPhase = snapshot.phase
        lastPrimaryKey = key

        mainHandler.post {
            if (!wantVisible) return@post
            ensureAttached()
            renderSnapshotOnMain(snapshot)
        }
    }

    fun dismiss() {
        wantVisible = false
        lastPixelBounds = null
        prevPixelBounds = null
        boundsUnionUntilMs = 0L
        lastMaskScreenW = 0
        lastMaskScreenH = 0
        lastMaskRotationDeg = -1
        mainHandler.post { detachOnMain() }
    }

    fun getNormalizedMaskRect(screenW: Int, screenH: Int, rotationDeg: Int = 0): FloatArray? {
        if (!wantVisible || screenW <= 0 || screenH <= 0) return null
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
        val margin = 10
        val nx1 = ((x1 - margin).toFloat() / screenW.toFloat()).coerceIn(0f, 1f)
        val ny1 = ((y1 - margin).toFloat() / screenH.toFloat()).coerceIn(0f, 1f)
        val nx2 = ((x2 + margin).toFloat() / screenW.toFloat()).coerceIn(0f, 1f)
        val ny2 = ((y2 + margin).toFloat() / screenH.toFloat()).coerceIn(0f, 1f)
        return if (nx2 > nx1 && ny2 > ny1) floatArrayOf(nx1, ny1, nx2, ny2) else null
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun ensureAttached() {
        if (rootView != null) return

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
                // Translucent slate glass (71% alpha) + 1px neutral hairline border: minimal visual occlusion, zero gold HUD mimicry.
                setColor(Color.argb(182, 13, 17, 24))
                cornerRadius = dp(8f).toFloat()
                setStroke(1, Color.argb(105, 148, 163, 184))
            }
            setPadding(dp(9f), dp(5f), dp(8f), dp(5f))
        }
        root.addOnLayoutChangeListener { v, _, _, _, _, _, _, _, _ ->
            refreshPixelBounds(v)
        }

        // Row 1: [phase dot] [phase · scenario name] [03.4/12.0s] [×]
        val headerRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }

        val dot = View(context).apply {
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(Color.rgb(20, 184, 166))
            }
            layoutParams = LinearLayout.LayoutParams(dp(6.5f), dp(6.5f)).apply {
                rightMargin = dp(5f)
            }
        }
        dotView = dot

        val title = TextView(context).apply {
            text = "排轴待机"
            setTextColor(Color.rgb(226, 232, 240))
            textSize = 10.5f
            typeface = Typeface.DEFAULT_BOLD
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            maxWidth = dp(138f)
            layoutParams = LinearLayout.LayoutParams(
                0,
                LinearLayout.LayoutParams.WRAP_CONTENT,
                1f,
            ).apply {
                rightMargin = dp(6f)
            }
        }
        titleView = title

        val timer = TextView(context).apply {
            text = "--/--"
            setTextColor(Color.rgb(148, 163, 184))
            textSize = 10f
            typeface = Typeface.MONOSPACE
            maxLines = 1
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT,
            ).apply {
                rightMargin = dp(4f)
            }
        }
        timeView = timer

        val hideBtn = TextView(context).apply {
            text = "×"
            setTextColor(Color.rgb(148, 163, 184))
            textSize = 12f
            typeface = Typeface.DEFAULT_BOLD
            setPadding(dp(4f), 0, dp(2f), 0)
            setOnClickListener { onHideRequested() }
        }

        headerRow.addView(dot)
        headerRow.addView(title)
        headerRow.addView(timer)
        headerRow.addView(hideBtn)

        // Row 2: [▶ 0.8s 2号战技] [ → 3号战技 [1/4]]
        val seqRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, dp(2f), 0, dp(3f))
        }

        val primarySeq = TextView(context).apply {
            text = "待进战自动启动时间轴"
            setTextColor(Color.rgb(94, 234, 212))
            textSize = 11f
            typeface = Typeface.MONOSPACE
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            maxWidth = dp(170f)
        }
        primarySeqView = primarySeq

        val lookahead = TextView(context).apply {
            text = ""
            setTextColor(Color.rgb(148, 163, 184))
            textSize = 10f
            typeface = Typeface.MONOSPACE
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            maxWidth = dp(105f)
            visibility = View.GONE
        }
        lookaheadView = lookahead

        seqRow.addView(primarySeq)
        seqRow.addView(lookahead)

        // Row 3: 2.5dp hairline cycle progress bar
        val prog = ProgressHairlineView(context).apply {
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                dp(2.5f).coerceAtLeast(3),
            )
        }
        progressView = prog

        root.addView(headerRow)
        root.addView(seqRow)
        root.addView(prog)

        // Drag support across the indicator pill
        var startX = 0
        var startY = 0
        var startScreenX = 0
        var startScreenY = 0
        var touchX = 0f
        var touchY = 0f
        var dragging = false
        root.setOnTouchListener { _, ev ->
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
                    root.post { refreshPixelBounds(root) }
                    mainHandler.postDelayed({ rootView?.let(::refreshPixelBounds) }, 48L)
                    true
                }

                else -> false
            }
        }

        runCatching {
            wm.addView(root, layoutParams)
            rootView = root
            root.post {
                clampLayoutParamsToDisplay(root)
                refreshPixelBounds(root)
            }
        }
    }

    private fun detachOnMain() {
        rootView?.let { v -> runCatching { wm.removeViewImmediate(v) } }
        rootView = null
        dotView = null
        titleView = null
        timeView = null
        primarySeqView = null
        lookaheadView = null
        progressView = null
        lastPixelBounds = null
        prevPixelBounds = null
    }

    private fun renderSnapshotOnMain(snap: EndAxisHudSnapshot) {
        val effectivePhase = if (servicePaused) EndAxisHudPhase.PAUSED else snap.phase
        val accentColor = when (effectivePhase) {
            EndAxisHudPhase.RUNNING -> Color.rgb(20, 184, 166)
            EndAxisHudPhase.HOLDING_ULTIMATE -> Color.rgb(192, 132, 252)
            EndAxisHudPhase.WAITING_RESOURCE,
            EndAxisHudPhase.WAITING_SELECT,
            EndAxisHudPhase.PAUSED -> Color.rgb(245, 158, 11)
            EndAxisHudPhase.STANDBY -> Color.rgb(148, 163, 184)
            EndAxisHudPhase.INVALID -> Color.rgb(248, 113, 113)
        }

        (dotView?.background as? GradientDrawable)?.setColor(accentColor)
        val badge = if (servicePaused) "暂停" else snap.phase.badgeText
        titleView?.text = "$badge · ${snap.title}"

        timeView?.text = if (snap.totalSec > 0.05f) {
            String.format(Locale.US, "%.1f/%.1fs", snap.elapsedSec, snap.totalSec)
        } else if (snap.totalSteps > 0) {
            "${snap.totalSteps}步"
        } else {
            "--"
        }

        val next = snap.nextAction
        val upcoming = snap.upcomingAction
        if (servicePaused) {
            primarySeqView?.setTextColor(Color.rgb(253, 224, 71))
            primarySeqView?.text = if (next != null) {
                "⏸ 待继续: ${next.shortLabel()}"
            } else {
                "⏸ 辅助已手动暂停"
            }
        } else if (next != null) {
            val primaryColor = if (next.isUltimate) {
                Color.rgb(216, 180, 254)
            } else if (snap.phase == EndAxisHudPhase.WAITING_RESOURCE) {
                Color.rgb(253, 224, 71)
            } else {
                Color.rgb(94, 234, 212)
            }
            primarySeqView?.setTextColor(primaryColor)
            primarySeqView?.text = when (snap.phase) {
                EndAxisHudPhase.HOLDING_ULTIMATE -> "⚡ 长按 ${next.shortLabel()}"
                EndAxisHudPhase.WAITING_RESOURCE -> "⚡ ${next.shortLabel()} · ${snap.detailText}"
                EndAxisHudPhase.PAUSED -> String.format(Locale.US, "⏸ %.1fs %s", next.etaSec, next.shortLabel())
                else -> {
                    val freeTag = if (next.noEnergyCost) "(免)" else ""
                    String.format(Locale.US, "▶ %.1fs %s%s", next.etaSec, next.shortLabel(), freeTag)
                }
            }
        } else {
            primarySeqView?.setTextColor(
                if (snap.phase == EndAxisHudPhase.INVALID) Color.rgb(252, 165, 165) else Color.rgb(203, 213, 225),
            )
            primarySeqView?.text = snap.detailText
        }

        val stepBadge = if (snap.totalSteps > 0 && next != null) {
            " [${snap.completedSteps}/${snap.totalSteps}]"
        } else {
            ""
        }
        val lookText = when {
            upcoming != null -> " → ${upcoming.shortLabel()}$stepBadge"
            stepBadge.isNotEmpty() -> stepBadge
            else -> ""
        }
        if (lookText.isNotEmpty()) {
            lookaheadView?.text = lookText
            lookaheadView?.visibility = View.VISIBLE
        } else {
            lookaheadView?.visibility = View.GONE
        }

        progressView?.update(snap.progress, accentColor)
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

    private class ProgressHairlineView(context: Context) : View(context) {
        private var progress: Float = 0f
        private var fillColor: Int = Color.rgb(20, 184, 166)

        private val trackPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.argb(95, 51, 65, 85)
            style = Paint.Style.FILL
        }
        private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = fillColor
            style = Paint.Style.FILL
        }

        fun update(nextProgress: Float, nextColor: Int) {
            val p = nextProgress.coerceIn(0f, 1f)
            if (abs(p - progress) < 0.005f && nextColor == fillColor) return
            progress = p
            fillColor = nextColor
            fillPaint.color = nextColor
            invalidate()
        }

        override fun onDraw(canvas: Canvas) {
            super.onDraw(canvas)
            val w = width.toFloat()
            val h = height.toFloat()
            if (w <= 0f || h <= 0f) return
            val r = h * 0.5f
            canvas.drawRoundRect(0f, 0f, w, h, r, r, trackPaint)
            if (progress > 0.005f) {
                val fw = (w * progress).coerceAtLeast(h)
                canvas.drawRoundRect(0f, 0f, fw, h, r, r, fillPaint)
            }
        }
    }
}
