package com.endfield.combatassist.ui.overlay

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.RectF
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import com.endfield.combatassist.model.ButtonKey
import com.endfield.combatassist.model.CalibrationProfile
import com.endfield.combatassist.model.DetectionBox
import com.endfield.combatassist.model.DetectionLabel

class DebugBoxOverlay(context: Context) {

    private val wm = context.getSystemService(WindowManager::class.java)
    private val mainHandler = Handler(Looper.getMainLooper())
    private val view = DebugCanvasView(context)
    private var attached = false

    private val layoutParams = WindowManager.LayoutParams(
        WindowManager.LayoutParams.MATCH_PARENT,
        WindowManager.LayoutParams.MATCH_PARENT,
        WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
        WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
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

    fun setVisible(visible: Boolean) {
        mainHandler.post {
            if (visible && !attached) {
                runCatching { wm.addView(view, layoutParams) }
                    .onSuccess { attached = true }
            } else if (!visible && attached) {
                runCatching { wm.removeViewImmediate(view) }
                attached = false
            }
        }
    }

    fun updateDetections(
        boxes: List<DetectionBox>,
        fps: Float,
        inferMs: Long,
        stateLabel: String,
        capW: Int,
        capH: Int,
        rotationDeg: Int,
        maxRawScore: Float,
        errorCode: Int = 0,
        backendTag: String = "",
        tapPoint: Pair<Float, Float>? = null,
        tapLabel: String? = null,
    ) {
        view.postUpdate(
            boxes,
            fps,
            inferMs,
            stateLabel,
            capW,
            capH,
            rotationDeg,
            maxRawScore,
            errorCode,
            backendTag,
            tapPoint,
            tapLabel,
        )
    }

    fun updateWaiting(capW: Int, capH: Int, rotationDeg: Int) {
        view.postWaiting(capW, capH, rotationDeg)
    }

    fun updateCalibration(profile: CalibrationProfile) {
        view.updateCalibration(profile)
    }

    fun dismiss() {
        setVisible(false)
    }

    private class DebugCanvasView(context: Context) : View(context) {
        @Volatile
        private var boxes: List<DetectionBox> = emptyList()

        @Volatile
        private var calibration: CalibrationProfile = CalibrationProfile()

        @Volatile
        private var hudText: String = ""

        @Volatile
        private var lastTapPt: Pair<Float, Float>? = null

        @Volatile
        private var lastTapLabel: String? = null

        @Volatile
        private var lastTapAtMs: Long = 0L

        private val screenLoc = IntArray(2)

        private fun resolvePhysicalBounds(): Triple<Float, Float, Pair<Float, Float>> {
            val fullW: Float
            val fullH: Float
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                val b = context.getSystemService(WindowManager::class.java)?.maximumWindowMetrics?.bounds
                fullW = (b?.width() ?: width).toFloat().coerceAtLeast(1f)
                fullH = (b?.height() ?: height).toFloat().coerceAtLeast(1f)
            } else {
                fullW = width.toFloat().coerceAtLeast(1f)
                fullH = height.toFloat().coerceAtLeast(1f)
            }
            getLocationOnScreen(screenLoc)
            return Triple(fullW, fullH, screenLoc[0].toFloat() to screenLoc[1].toFloat())
        }

        private val boxPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = 3f
        }
        private val textBgPaint = Paint().apply {
            color = Color.argb(170, 0, 0, 0)
            style = Paint.Style.FILL
        }
        private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE
            textSize = 26f
        }
        private val anchorPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.argb(180, 0, 229, 255)
            style = Paint.Style.STROKE
            strokeWidth = 2.5f
        }
        private val tapRipplePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.rgb(57, 255, 20)
            style = Paint.Style.STROKE
            strokeWidth = 4.5f
        }
        private val rect = RectF()

        fun postUpdate(
            newBoxes: List<DetectionBox>,
            fps: Float,
            inferMs: Long,
            stateLabel: String,
            capW: Int,
            capH: Int,
            rotationDeg: Int,
            maxRawScore: Float,
            errorCode: Int,
            backendTag: String,
            tapPoint: Pair<Float, Float>?,
            tapLabel: String?,
        ) {
            boxes = newBoxes
            if (tapPoint != null) {
                lastTapPt = tapPoint
                lastTapLabel = tapLabel
                lastTapAtMs = System.currentTimeMillis()
            }
            val tagPart = if (backendTag.isNotBlank()) " [$backendTag]" else ""
            hudText = if (errorCode != 0) {
                "${stateLabel} | ${capW}x${capH} r${rotationDeg}${tagPart} | ERR:${errorCode}"
            } else {
                String.format(
                    "%s | %.1f FPS | %dms%s | %dx%d r%d | 框:%d max:%.2f",
                    stateLabel,
                    fps,
                    inferMs,
                    tagPart,
                    capW,
                    capH,
                    rotationDeg,
                    newBoxes.size,
                    maxRawScore,
                )
            }
            postInvalidateOnAnimation()
        }

        fun postWaiting(capW: Int, capH: Int, rotationDeg: Int) {
            hudText = "等待画面 | ${capW}x${capH} r${rotationDeg}"
            postInvalidateOnAnimation()
        }

        fun updateCalibration(profile: CalibrationProfile) {
            calibration = profile
            postInvalidateOnAnimation()
        }

        override fun onDraw(canvas: Canvas) {
            super.onDraw(canvas)
            val w = width.toFloat()
            val h = height.toFloat()
            if (w <= 0f || h <= 0f) return

            val (fullW, fullH, off) = resolvePhysicalBounds()
            val screenWi = fullW.toInt()
            val screenHi = fullH.toInt()

            // Draw aspect-ratio-resolved button anchor markers
            for (key in ButtonKey.entries) {
                val pt = calibration.resolvedPointOf(key, screenWi, screenHi)
                val ax = pt.nx * fullW - off.first
                val ay = pt.ny * fullH - off.second
                canvas.drawCircle(ax, ay, 18f, anchorPaint)
                canvas.drawText(key.shortLabel, ax - 14f, ay - 22f, textPaint)
            }

            // Draw live YOLO detections
            for (b in boxes) {
                boxPaint.color = colorForLabel(b.label)
                rect.set(
                    b.nx1 * fullW - off.first,
                    b.ny1 * fullH - off.second,
                    b.nx2 * fullW - off.first,
                    b.ny2 * fullH - off.second,
                )
                canvas.drawRect(rect, boxPaint)

                val tag = "${b.label.name} ${(b.score * 100).toInt()}%"
                val tw = textPaint.measureText(tag)
                val top = (rect.top - 30f).coerceAtLeast(0f)
                canvas.drawRect(rect.left, top, rect.left + tw + 8f, top + 28f, textBgPaint)
                canvas.drawText(tag, rect.left + 4f, top + 22f, textPaint)
            }

            // Draw recent AI tap ripple marker for 450 ms
            val tap = lastTapPt
            val tapAge = System.currentTimeMillis() - lastTapAtMs
            if (tap != null && tapAge in 0L..450L) {
                val tx = tap.first * fullW - off.first
                val ty = tap.second * fullH - off.second
                val alpha = ((1f - tapAge / 450f) * 255f).toInt().coerceIn(40, 255)
                tapRipplePaint.alpha = alpha
                val r = 22f + tapAge * 0.08f
                canvas.drawCircle(tx, ty, r, tapRipplePaint)
                canvas.drawLine(tx - 24f, ty, tx + 24f, ty, tapRipplePaint)
                canvas.drawLine(tx, ty - 24f, tx, ty + 24f, tapRipplePaint)
                val lbl = lastTapLabel
                if (!lbl.isNullOrBlank()) {
                    val tw = textPaint.measureText(lbl)
                    val bx = (tx - tw * 0.5f).coerceIn(8f, (w - tw - 16f).coerceAtLeast(8f))
                    val by = (ty - r - 38f).coerceAtLeast(8f)
                    canvas.drawRect(bx, by, bx + tw + 12f, by + 30f, textBgPaint)
                    canvas.drawText(lbl, bx + 6f, by + 23f, textPaint)
                }
                postInvalidateOnAnimation()
            }

            if (hudText.isNotEmpty()) {
                val tw = textPaint.measureText(hudText)
                canvas.drawRect(24f, 24f, 44f + tw, 64f, textBgPaint)
                canvas.drawText(hudText, 34f, 52f, textPaint)
            }
        }

        private fun colorForLabel(label: DetectionLabel): Int = when (label) {
            DetectionLabel.ENEMY_DODGE,
            DetectionLabel.ENEMY_ATTACK_GROUND_DODGE -> Color.RED

            DetectionLabel.ENEMY_ATTACK_GROUND_CHARGING -> Color.rgb(255, 193, 7)

            DetectionLabel.CHARACTER_COMBO_ACTIVE -> Color.YELLOW
            DetectionLabel.END_SKILL_FULL_ADB,
            DetectionLabel.END_SKILL_FULL -> Color.MAGENTA

            DetectionLabel.ENEMY_ACCUMULATING_POWER -> Color.rgb(255, 140, 0)
            DetectionLabel.ENERGY_LEVEL_FULL -> Color.CYAN
            DetectionLabel.CHARACTER_HEALTH_DANGEROUS -> Color.rgb(255, 80, 120)
            else -> Color.GREEN
        }
    }
}
