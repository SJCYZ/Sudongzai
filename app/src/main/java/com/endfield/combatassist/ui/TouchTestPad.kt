package com.endfield.combatassist.ui

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.DashPathEffect
import android.graphics.Paint
import android.os.Build
import android.view.MotionEvent
import android.view.Surface
import android.view.View
import android.view.WindowManager
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import com.endfield.combatassist.input.AccessibilityTouchBackend
import com.endfield.combatassist.input.NoOpTouchBackend
import com.endfield.combatassist.input.RootTouchMixerBackend
import com.endfield.combatassist.input.ShizukuTouchBackend
import com.endfield.combatassist.input.TouchBackend
import com.endfield.combatassist.model.InputBackendType
import com.endfield.combatassist.service.AssistRuntimeBus
import com.endfield.combatassist.ui.theme.CardShape
import com.endfield.combatassist.ui.theme.ControlShape
import com.endfield.combatassist.ui.theme.MetricItem
import com.endfield.combatassist.ui.theme.SectionCard
import com.endfield.combatassist.ui.theme.UiColors
import com.endfield.combatassist.util.fullDisplayBounds
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Composable
fun TouchTestPadScreen(
    selectedBackend: InputBackendType,
    isWideOrLandscape: Boolean = false,
) {
    key(selectedBackend) {
        TouchTestPadForBackend(
            selectedBackend = selectedBackend,
            isWideOrLandscape = isWideOrLandscape,
        )
    }
}

@Composable
private fun TouchTestPadForBackend(
    selectedBackend: InputBackendType,
    isWideOrLandscape: Boolean,
) {
    val allowInjection = selectedBackend != InputBackendType.VISUAL_ONLY
    val context = LocalContext.current
    val scope = rememberCoroutineScope()

    var standaloneBackend by remember { mutableStateOf<TouchBackend?>(null) }
    var startJob by remember { mutableStateOf<Job?>(null) }
    var burstJob by remember { mutableStateOf<Job?>(null) }
    var starting by remember { mutableStateOf(false) }
    var backendStatus by remember {
        mutableStateOf(if (allowInjection) "未启动独立测试通道" else "仅视觉模式，可手动测试触点")
    }
    var cancelCount by remember { mutableIntStateOf(0) }
    var maxConcurrentTouches by remember { mutableIntStateOf(0) }
    var testViewRef by remember { mutableStateOf<MultiTouchPadView?>(null) }

    DisposableEffect(Unit) {
        onDispose {
            burstJob?.cancel()
            startJob?.cancel()
            val toStop = standaloneBackend
            standaloneBackend = null
            if (toStop != null) {
                Thread({ runCatching { toStop.stop() } }, "touch-pad-stop").start()
            }
        }
    }

    fun activeBackend(): TouchBackend? = if (allowInjection) {
        AssistRuntimeBus.activeTouchBackend?.takeIf { it !is NoOpTouchBackend && it.isAlive() }
            ?: standaloneBackend?.takeIf { it.isAlive() }
    } else {
        null
    }

    @Suppress("DEPRECATION")
    fun readScreenInfo(): Triple<Int, Int, Int> {
        val wm = context.getSystemService(WindowManager::class.java)
        val b = wm?.fullDisplayBounds()
        val display = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            runCatching { context.display }.getOrNull() ?: wm?.defaultDisplay
        } else {
            wm?.defaultDisplay
        }
        val rot = when (display?.rotation) {
            Surface.ROTATION_90 -> 90
            Surface.ROTATION_180 -> 180
            Surface.ROTATION_270 -> 270
            else -> 0
        }
        val metrics = context.resources.displayMetrics
        return Triple(
            (b?.width() ?: metrics.widthPixels).coerceAtLeast(1),
            (b?.height() ?: metrics.heightPixels).coerceAtLeast(1),
            rot,
        )
    }

    fun targetNormCoords(): Triple<Float, Float, Int> {
        val (sw, sh, rot) = readScreenInfo()
        val v = testViewRef ?: return Triple(0.75f, 0.5f, rot)
        val loc = IntArray(2)
        v.getLocationOnScreen(loc)
        val px = loc[0] + v.width * 0.75f
        val py = loc[1] + v.height * 0.50f
        return Triple((px / sw).coerceIn(0.01f, 0.99f), (py / sh).coerceIn(0.01f, 0.99f), rot)
    }

    @Composable
    fun ControlCard() {
        SectionCard(title = "多指零断触测试") {
            Text(
                text = "左手按住画板左侧区域持续滑动不松手，同时点击下方按钮触发右侧靶心点击，观察断触次数是否为 0。",
                color = UiColors.TextSecondary,
                fontSize = 12.sp,
                lineHeight = 17.sp,
            )

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                MetricItem(
                    label = "断触 (ACTION_CANCEL)",
                    value = "$cancelCount 次",
                    modifier = Modifier.weight(1f),
                )
                MetricItem(
                    label = "最大并发触点",
                    value = "$maxConcurrentTouches 指",
                    modifier = Modifier.weight(1f),
                )
            }

            Text(
                text = "状态: $backendStatus",
                color = UiColors.TextSecondary,
                fontSize = 11.sp,
            )

            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(
                    enabled = allowInjection && !starting,
                    onClick = {
                        val liveSvcBackend = AssistRuntimeBus.activeTouchBackend?.takeIf { it !is NoOpTouchBackend && it.isAlive() }
                        if (liveSvcBackend != null) {
                            backendStatus = "正在复用运行中服务通道 (${liveSvcBackend.name})"
                            return@Button
                        }
                        val b: TouchBackend = when (selectedBackend) {
                            InputBackendType.SHIZUKU_INJECT -> ShizukuTouchBackend(context) {
                                val (w, h, _) = readScreenInfo()
                                w to h
                            }
                            InputBackendType.ROOT_TOUCH_MIXER -> RootTouchMixerBackend(context)
                            InputBackendType.ACCESSIBILITY_GESTURE -> AccessibilityTouchBackend {
                                val (w, h, _) = readScreenInfo()
                                w to h
                            }
                            InputBackendType.VISUAL_ONLY -> return@Button
                        }
                        val prev = standaloneBackend
                        standaloneBackend = b
                        starting = true
                        startJob = scope.launch(start = CoroutineStart.UNDISPATCHED) {
                            var ready = false
                            try {
                                if (prev != null) {
                                    withContext(Dispatchers.IO) { runCatching { prev.stop() } }
                                }
                                backendStatus = "正在启动 ${b.name}..."
                                val res = b.start()
                                ensureActive()
                                ready = res.isSuccess
                                backendStatus = if (ready) {
                                    "${b.name} 已就绪"
                                } else {
                                    "启动失败: ${res.exceptionOrNull()?.message}"
                                }
                            } finally {
                                if (!ready) {
                                    withContext(NonCancellable + Dispatchers.IO) { runCatching { b.stop() } }
                                    if (standaloneBackend === b) standaloneBackend = null
                                }
                                starting = false
                            }
                        }
                    },
                    shape = ControlShape,
                    colors = ButtonDefaults.buttonColors(
                        containerColor = UiColors.Accent,
                        contentColor = UiColors.TextOnAccent,
                    ),
                ) {
                    Text("启动测试", fontWeight = FontWeight.SemiBold, fontSize = 12.sp)
                }
                OutlinedButton(
                    enabled = allowInjection,
                    onClick = {
                        burstJob?.cancel()
                        startJob?.cancel()
                        val prev = standaloneBackend
                        standaloneBackend = null
                        if (prev != null) {
                            scope.launch(Dispatchers.IO) { runCatching { prev.stop() } }
                        }
                        backendStatus = "已停止独立测试通道"
                    },
                    shape = ControlShape,
                    border = BorderStroke(1.dp, UiColors.BorderStrong),
                ) {
                    Text("停止", fontSize = 12.sp)
                }
                OutlinedButton(
                    onClick = {
                        testViewRef?.resetCancels()
                        cancelCount = 0
                        maxConcurrentTouches = 0
                    },
                    shape = ControlShape,
                    border = BorderStroke(1.dp, UiColors.BorderStrong),
                ) {
                    Text("清零", fontSize = 12.sp)
                }
            }

            val canInjectNow = allowInjection && !starting && activeBackend() != null
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(
                    enabled = canInjectNow,
                    onClick = {
                        val b = activeBackend() ?: return@OutlinedButton
                        val (nx, ny, rot) = targetNormCoords()
                        scope.launch(Dispatchers.IO) { runCatching { b.tap(5, nx, ny, 60, rot) } }
                    },
                    shape = ControlShape,
                    border = BorderStroke(1.dp, UiColors.BorderStrong),
                    modifier = Modifier.weight(1f),
                ) {
                    Text("单次点击", fontSize = 12.sp)
                }
                OutlinedButton(
                    enabled = canInjectNow,
                    onClick = {
                        val b = activeBackend() ?: return@OutlinedButton
                        val (nx, ny, rot) = targetNormCoords()
                        scope.launch(Dispatchers.IO) { runCatching { b.tap(5, nx, ny, 1500, rot) } }
                    },
                    shape = ControlShape,
                    border = BorderStroke(1.dp, UiColors.BorderStrong),
                    modifier = Modifier.weight(1f),
                ) {
                    Text("1.5s 长按", fontSize = 12.sp)
                }
                OutlinedButton(
                    enabled = canInjectNow,
                    onClick = {
                        val b = activeBackend() ?: return@OutlinedButton
                        burstJob?.cancel()
                        burstJob = scope.launch {
                            repeat(5) {
                                ensureActive()
                                val (nx, ny, rot) = targetNormCoords()
                                withContext(Dispatchers.IO) { runCatching { b.tap(5, nx, ny, 55, rot) } }
                                delay(180)
                            }
                        }
                    },
                    shape = ControlShape,
                    border = BorderStroke(1.dp, UiColors.BorderStrong),
                    modifier = Modifier.weight(1f),
                ) {
                    Text("连点 5 次", fontSize = 12.sp)
                }
            }
        }
    }

    @Composable
    fun TouchCanvas(modifier: Modifier) {
        AndroidView(
            modifier = modifier
                .clip(CardShape)
                .border(1.dp, UiColors.Border, CardShape),
            factory = { ctx ->
                MultiTouchPadView(
                    context = ctx,
                    onStats = { cancels, concurrent ->
                        cancelCount = cancels
                        if (concurrent > maxConcurrentTouches) {
                            maxConcurrentTouches = concurrent
                        }
                    },
                ).also { testViewRef = it }
            },
        )
    }

    if (isWideOrLandscape) {
        Row(
            modifier = Modifier
                .fillMaxSize()
                .background(UiColors.BgMain)
                .padding(14.dp),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Column(
                modifier = Modifier
                    .weight(0.44f)
                    .fillMaxHeight()
                    .verticalScroll(rememberScrollState()),
            ) {
                ControlCard()
            }
            TouchCanvas(
                modifier = Modifier
                    .weight(0.56f)
                    .fillMaxHeight(),
            )
        }
    } else {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .background(UiColors.BgMain)
                .padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            ControlCard()
            TouchCanvas(
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f),
            )
        }
    }
}

@SuppressLint("ViewConstructor")
private class MultiTouchPadView(
    context: Context,
    private val onStats: (cancels: Int, maxConcurrent: Int) -> Unit,
) : View(context) {

    private data class ActiveTouch(
        val id: Int,
        val x: Float,
        val y: Float,
    )

    private val touches = mutableListOf<ActiveTouch>()
    private var cancels = 0

    fun resetCancels() {
        cancels = 0
        invalidate()
    }

    private val bgPaint = Paint().apply { color = Color.rgb(17, 20, 27) }
    private val gridPaint = Paint().apply {
        color = Color.rgb(30, 36, 48)
        strokeWidth = 1.5f
    }
    private val zonePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.argb(90, 148, 163, 184)
        style = Paint.Style.STROKE
        strokeWidth = 2.5f
        pathEffect = DashPathEffect(floatArrayOf(12f, 10f), 0f)
    }
    private val targetPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.rgb(56, 189, 248)
        style = Paint.Style.STROKE
        strokeWidth = 3f
    }
    private val touchPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
    }
    private val touchRingPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 3.5f
    }
    private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.rgb(203, 213, 225)
        textSize = 26f
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val w = width.toFloat()
        val h = height.toFloat()
        canvas.drawRect(0f, 0f, w, h, bgPaint)

        val step = 72f
        var gx = step
        while (gx < w) {
            canvas.drawLine(gx, 0f, gx, h, gridPaint)
            gx += step
        }
        var gy = step
        while (gy < h) {
            canvas.drawLine(0f, gy, w, gy, gridPaint)
            gy += step
        }

        val jx = w * 0.25f
        val jy = h * 0.52f
        canvas.drawCircle(jx, jy, minOf(w, h) * 0.25f, zonePaint)
        canvas.drawText("左手滑动区", jx - 68f, jy + minOf(w, h) * 0.25f + 34f, textPaint)

        val tx = w * 0.75f
        val ty = h * 0.50f
        canvas.drawCircle(tx, ty, 56f, targetPaint)
        canvas.drawLine(tx - 76f, ty, tx + 76f, ty, targetPaint)
        canvas.drawLine(tx, ty - 76f, tx, ty + 76f, targetPaint)
        canvas.drawText("注入靶心", tx - 52f, ty - 70f, textPaint)

        touches.forEachIndexed { idx, t ->
            val c = if (idx == 0) Color.rgb(16, 185, 129) else Color.rgb(245, 196, 0)
            touchPaint.color = Color.argb(110, Color.red(c), Color.green(c), Color.blue(c))
            touchRingPaint.color = c
            canvas.drawCircle(t.x, t.y, 44f, touchPaint)
            canvas.drawCircle(t.x, t.y, 52f, touchRingPaint)
            canvas.drawText("#${t.id}", t.x - 18f, t.y - 62f, textPaint)
        }
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (event.actionMasked == MotionEvent.ACTION_CANCEL) {
            cancels++
            touches.clear()
            onStats(cancels, 0)
            invalidate()
            return true
        }

        val upIndex = when (event.actionMasked) {
            MotionEvent.ACTION_UP, MotionEvent.ACTION_POINTER_UP -> event.actionIndex
            else -> -1
        }
        touches.clear()
        for (i in 0 until event.pointerCount) {
            if (i == upIndex) continue
            touches.add(ActiveTouch(event.getPointerId(i), event.getX(i), event.getY(i)))
        }
        onStats(cancels, touches.size)
        invalidate()
        return true
    }
}
