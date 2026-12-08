package com.endfield.combatassist.ui.overlay

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.widget.Button
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import com.endfield.combatassist.model.ButtonKey
import com.endfield.combatassist.model.CalibrationProfile
import com.endfield.combatassist.observability.AppError
import com.endfield.combatassist.observability.AppLogger
import com.endfield.combatassist.observability.ErrorCode
import com.endfield.combatassist.util.fullDisplayBounds
import java.util.Locale
import kotlin.math.hypot

class CalibrationOverlay(
    private val context: Context,
    initialProfile: CalibrationProfile,
    private val onSave: (CalibrationProfile) -> Unit,
    private val onCancel: () -> Unit,
) {
    private val wm = context.getSystemService(WindowManager::class.java)
    private val mainHandler = Handler(Looper.getMainLooper())
    private var profile: CalibrationProfile = initialProfile
    private var rootView: FrameLayout? = null

    private val layoutParams = WindowManager.LayoutParams(
        WindowManager.LayoutParams.MATCH_PARENT,
        WindowManager.LayoutParams.MATCH_PARENT,
        WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
        WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
            WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
            WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
        PixelFormat.TRANSLUCENT,
    ).apply {
        gravity = Gravity.TOP or Gravity.START
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
            fitInsetsTypes = 0
        } else {
            layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
        }
    }

    fun show() {
        mainHandler.post {
            if (rootView != null) return@post
            val container = FrameLayout(context).apply {
                setBackgroundColor(Color.argb(95, 0, 0, 0))
            }

            val infoText = TextView(context).apply {
                setTextColor(Color.WHITE)
                textSize = 14f
                text = "拖动圆圈对齐游戏按钮（完成后点保存）"
                setPadding(24, 14, 24, 14)
                background = GradientDrawable().apply {
                    setColor(Color.argb(200, 22, 26, 34))
                    cornerRadius = 24f
                }
            }

            val canvasView = CalibrationCanvasView(context, profile) { key, nx, ny ->
                profile = profile.withPoint(key, nx, ny)
                infoText.text = String.format(Locale.US, "%s: (%.3f, %.3f)", key.displayName, nx, ny)
            }
            container.addView(
                canvasView,
                FrameLayout.LayoutParams(
                    FrameLayout.LayoutParams.MATCH_PARENT,
                    FrameLayout.LayoutParams.MATCH_PARENT,
                ),
            )

            val topBar = LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(24, 24, 24, 12)
            }
            topBar.addView(infoText)

            val btnReset = makeButton("重置默认", Color.rgb(75, 85, 99)) {
                profile = CalibrationProfile()
                canvasView.setProfile(profile)
                infoText.text = "已恢复自适应默认键位"
            }
            val btnCancel = makeButton("取消", Color.rgb(185, 28, 28)) {
                dismiss()
                onCancel()
            }
            val btnSave = makeButton("保存", Color.rgb(16, 185, 129)) {
                val snapshot = profile
                dismiss()
                onSave(snapshot)
            }

            val barParams = FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.WRAP_CONTENT,
                FrameLayout.LayoutParams.WRAP_CONTENT,
                Gravity.TOP or Gravity.CENTER_HORIZONTAL,
            )
            topBar.addView(btnReset)
            topBar.addView(btnCancel)
            topBar.addView(btnSave)
            container.addView(topBar, barParams)

            runCatching {
                wm.addView(container, layoutParams)
                rootView = container
            }.onFailure { err ->
                AppLogger.logError(
                    AppError(
                        code = ErrorCode.OVERLAY_PERMISSION_MISSING,
                        module = "CalibrationOverlay",
                        detail = err.message ?: err.javaClass.simpleName,
                        cause = err,
                    ),
                )
            }
        }
    }

    fun dismiss() {
        mainHandler.post {
            rootView?.let { v -> runCatching { wm.removeViewImmediate(v) } }
            rootView = null
        }
    }

    private fun makeButton(label: String, bgColor: Int, onClick: () -> Unit): Button {
        return Button(context).apply {
            text = label
            setTextColor(Color.WHITE)
            textSize = 13f
            isAllCaps = false
            setPadding(24, 8, 24, 8)
            background = GradientDrawable().apply {
                setColor(bgColor)
                cornerRadius = 18f
            }
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT,
            ).apply {
                leftMargin = 14
            }
            setOnClickListener { onClick() }
        }
    }

    @SuppressLint("ViewConstructor")
    private class CalibrationCanvasView(
        context: Context,
        private var currentProfile: CalibrationProfile,
        private val onMovePoint: (ButtonKey, Float, Float) -> Unit,
    ) : View(context) {

        private var activeKey: ButtonKey? = null
        private val radiusPx = 44f
        private val screenLoc = IntArray(2)

        private fun resolvePhysicalBounds(): Triple<Float, Float, Pair<Float, Float>> {
            val bounds = context.getSystemService(WindowManager::class.java)?.fullDisplayBounds()
            var bw = (bounds?.width() ?: width).coerceAtLeast(1)
            var bh = (bounds?.height() ?: height).coerceAtLeast(1)
            if (width > 0 && height > 0 && (bw >= bh) != (width >= height)) {
                val tmp = bw
                bw = bh
                bh = tmp
            }
            getLocationOnScreen(screenLoc)
            return Triple(bw.toFloat(), bh.toFloat(), screenLoc[0].toFloat() to screenLoc[1].toFloat())
        }

        private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.FILL
        }
        private val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = 4f
            color = Color.WHITE
        }
        private val labelPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE
            textSize = 28f
            textAlign = Paint.Align.CENTER
        }

        fun setProfile(profile: CalibrationProfile) {
            currentProfile = profile
            invalidate()
        }

        override fun onDraw(canvas: Canvas) {
            super.onDraw(canvas)
            val w = width.toFloat()
            val h = height.toFloat()
            if (w <= 0f || h <= 0f) return
            val (fullW, fullH, off) = resolvePhysicalBounds()
            val wi = fullW.toInt()
            val hi = fullH.toInt()

            for (key in ButtonKey.entries) {
                val pt = currentProfile.resolvedPointOf(key, wi, hi)
                val cx = pt.nx * fullW - off.first
                val cy = pt.ny * fullH - off.second
                val isSelected = key == activeKey
                fillPaint.color = when {
                    isSelected -> Color.argb(210, 245, 196, 0)
                    key.isCore -> Color.argb(170, 0, 180, 216)
                    else -> Color.argb(140, 100, 116, 139)
                }
                canvas.drawCircle(cx, cy, radiusPx, fillPaint)
                canvas.drawCircle(cx, cy, radiusPx, strokePaint)
                canvas.drawText(key.shortLabel, cx, cy + 10f, labelPaint)
            }
        }

        @SuppressLint("ClickableViewAccessibility")
        override fun onTouchEvent(event: MotionEvent): Boolean {
            if (width <= 0 || height <= 0) return false
            val (fullW, fullH, off) = resolvePhysicalBounds()
            val wi = fullW.toInt()
            val hi = fullH.toInt()
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    activeKey = ButtonKey.entries.minByOrNull { key ->
                        val pt = currentProfile.resolvedPointOf(key, wi, hi)
                        hypot((event.x - (pt.nx * fullW - off.first)).toDouble(), (event.y - (pt.ny * fullH - off.second)).toDouble())
                    }?.takeIf { key ->
                        val pt = currentProfile.resolvedPointOf(key, wi, hi)
                        hypot((event.x - (pt.nx * fullW - off.first)).toDouble(), (event.y - (pt.ny * fullH - off.second)).toDouble()) <= radiusPx * 1.8f
                    }
                    invalidate()
                    return activeKey != null
                }

                MotionEvent.ACTION_MOVE -> {
                    val key = activeKey ?: return false
                    val nx = ((event.x + off.first) / fullW).coerceIn(0.01f, 0.99f)
                    val ny = ((event.y + off.second) / fullH).coerceIn(0.01f, 0.99f)
                    currentProfile = currentProfile.withPoint(key, nx, ny)
                    onMovePoint(key, nx, ny)
                    invalidate()
                    return true
                }

                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    activeKey = null
                    invalidate()
                    return true
                }
            }
            return super.onTouchEvent(event)
        }
    }
}
