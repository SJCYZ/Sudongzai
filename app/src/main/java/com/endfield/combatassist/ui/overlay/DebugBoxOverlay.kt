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
import com.endfield.combatassist.util.fullDisplayBounds
import java.util.Locale

class DebugBoxOverlay(context: Context) {

    private val wm = context.getSystemService(WindowManager::class.java)
    private val mainHandler = Handler(Looper.getMainLooper())
    private val view = DebugCanvasView(context)
    @Volatile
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

    fun getHudNormalizedMaskRect(screenW: Int, screenH: Int): FloatArray? {
        if (!attached || screenW <= 0 || screenH <= 0) return null
        return view.getHudNormalizedMaskRect(screenW, screenH)
    }

    private class DebugCanvasView(context: Context) : View(context) {
        @Volatile
        private var boxes: List<DetectionBox> = emptyList()

        @Volatile
        private var calibration: CalibrationProfile = CalibrationProfile()

        @Volatile
        private var hudText: String = ""

        private data class TapMarker(
            val point: Pair<Float, Float>,
            val label: String?,
            val atMs: Long,
        )

        @Volatile
        private var lastTap: TapMarker? = null

        @Volatile
        private var lastHudPixelBounds: IntArray? = null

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

        private val boxPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = 1.6f
        }
        private val textBgPaint = Paint().apply {
            color = Color.argb(110, 10, 14, 20)
            style = Paint.Style.FILL
        }
        private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.argb(200, 241, 245, 249)
            textSize = 19f
        }
        private val anchorPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.argb(115, 56, 189, 248)
            style = Paint.Style.STROKE
            strokeWidth = 1.5f
        }
        private val tapRipplePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.rgb(57, 255, 20)
            style = Paint.Style.STROKE
            strokeWidth = 2.5f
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
                lastTap = TapMarker(tapPoint, tapLabel, System.currentTimeMillis())
            }
            val tagPart = if (backendTag.isNotBlank()) " [$backendTag]" else ""
            hudText = if (errorCode != 0) {
                "${stateLabel} | ${capW}x${capH} r${rotationDeg}${tagPart} | ERR:${errorCode}"
            } else {
                String.format(
                    Locale.US,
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

            // Draw minimal crosshair ticks for button anchors (avoids covering skill/operator icons in capture)
            for (key in ButtonKey.entries) {
                val pt = calibration.resolvedPointOf(key, screenWi, screenHi)
                val ax = pt.nx * fullW - off.first
                val ay = pt.ny * fullH - off.second
                canvas.drawLine(ax - 9f, ay, ax + 9f, ay, anchorPaint)
                canvas.drawLine(ax, ay - 9f, ax, ay + 9f, anchorPaint)
            }

            // Draw live YOLO detections; omit opaque text pills inside cramped top-right operator cards
            // and bottom-center energy pips so Lv.xx, combo rings, and SP bars stay 100% unobstructed.
            for (b in boxes) {
                boxPaint.color = colorForLabel(b.label)
                boxPaint.alpha = 145
                rect.set(
                    b.nx1 * fullW - off.first,
                    b.ny1 * fullH - off.second,
                    b.nx2 * fullW - off.first,
                    b.ny2 * fullH - off.second,
                )
                canvas.drawRect(rect, boxPaint)

                val inCrampedOperatorStrip = b.cx >= 0.46f && b.ny1 <= 0.30f
                val inCrampedEnergyBar = b.cy >= 0.78f && b.cx in 0.28f..0.72f
                if (!inCrampedOperatorStrip && !inCrampedEnergyBar) {
                    val tag = shortTagForLabel(b.label)
                    val tw = textPaint.measureText(tag)
                    val top = (rect.top - 23f).coerceAtLeast(2f)
                    canvas.drawRect(rect.left, top, rect.left + tw + 8f, top + 21f, textBgPaint)
                    canvas.drawText(tag, rect.left + 4f, top + 16f, textPaint)
                }
            }

            // Draw subtle AI tap ripple ring for 450 ms (no opaque banner over skill/ultimate badges)
            val marker = lastTap
            val tapAge = if (marker != null) System.currentTimeMillis() - marker.atMs else -1L
            if (marker != null && tapAge in 0L..450L) {
                val tap = marker.point
                val tx = tap.first * fullW - off.first
                val ty = tap.second * fullH - off.second
                val alpha = ((1f - tapAge / 450f) * 140f).toInt().coerceIn(25, 140)
                tapRipplePaint.alpha = alpha
                val r = 20f + tapAge * 0.06f
                canvas.drawCircle(tx, ty, r, tapRipplePaint)
                canvas.drawLine(tx - 16f, ty, tx + 16f, ty, tapRipplePaint)
                canvas.drawLine(tx, ty - 16f, tx, ty + 16f, tapRipplePaint)
                postInvalidateOnAnimation()
            }

            if (hudText.isNotEmpty()) {
                val tw = textPaint.measureText(hudText)
                val hudTop = (h - 42f).coerceAtLeast(8f)
                val leftPx = (18f + off.first).toInt()
                val topPx = (hudTop + off.second).toInt()
                val rightPx = (34f + tw + off.first).toInt()
                val botPx = (hudTop + 28f + off.second).toInt()
                lastHudPixelBounds = intArrayOf(leftPx, topPx, rightPx, botPx)
                canvas.drawRect(18f, hudTop, 34f + tw, hudTop + 28f, textBgPaint)
                canvas.drawText(hudText, 26f, hudTop + 21f, textPaint)
            } else {
                lastHudPixelBounds = null
            }
        }

        fun getHudNormalizedMaskRect(screenW: Int, screenH: Int): FloatArray? {
            val b = lastHudPixelBounds ?: return null
            val margin = 8
            val nx1 = ((b[0] - margin).toFloat() / screenW.toFloat()).coerceIn(0f, 1f)
            val ny1 = ((b[1] - margin).toFloat() / screenH.toFloat()).coerceIn(0f, 1f)
            val nx2 = ((b[2] + margin).toFloat() / screenW.toFloat()).coerceIn(0f, 1f)
            val ny2 = ((b[3] + margin).toFloat() / screenH.toFloat()).coerceIn(0f, 1f)
            return if (nx2 > nx1 && ny2 > ny1) floatArrayOf(nx1, ny1, nx2, ny2) else null
        }

        private fun shortTagForLabel(label: DetectionLabel): String = when (label) {
            DetectionLabel.CHARACTER_COMBO_ACTIVE -> "连携触发"
            DetectionLabel.CHARACTER_COMBO_EMPTY -> "连携冷"
            DetectionLabel.CHARACTER_COMBO_FULL -> "连携满"
            DetectionLabel.CHARACTER_DIED -> "阵亡"
            DetectionLabel.CHARACTER_HEALTH_DANGEROUS -> "残血"
            DetectionLabel.CHARACTER_HEALTH_NORMAL -> "血量"
            DetectionLabel.CHARACTER_LEVEL -> "等级"
            DetectionLabel.CHARACTER_SELECT -> "当前"
            DetectionLabel.END_SKILL_FULL,
            DetectionLabel.END_SKILL_FULL_ADB -> "大招满"
            DetectionLabel.ENEMY_ACCUMULATING_POWER -> "蓄力"
            DetectionLabel.ENEMY_ATTACK_GROUND_CHARGING -> "地面蓄力"
            DetectionLabel.ENEMY_ATTACK_GROUND_DODGE -> "地面闪避"
            DetectionLabel.ENEMY_BOSS_HEALTH -> "首领"
            DetectionLabel.ENEMY_DODGE -> "闪避"
            DetectionLabel.ENEMY_FACING -> "朝向"
            DetectionLabel.ENEMY_LOCKED -> "已锁定"
            DetectionLabel.ENEMY_TARGET -> "目标"
            DetectionLabel.ENERGY_LEVEL_EMPTY -> "技力空"
            DetectionLabel.ENERGY_LEVEL_FULL -> "技力满"
            DetectionLabel.MENU_LIST,
            DetectionLabel.MENU_OPERATORS -> "顶栏图标"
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
