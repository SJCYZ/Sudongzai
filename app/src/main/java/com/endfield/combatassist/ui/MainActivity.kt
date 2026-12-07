package com.endfield.combatassist.ui

import android.Manifest
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Intent
import android.content.pm.PackageManager
import android.media.projection.MediaProjectionConfig
import android.media.projection.MediaProjectionManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.TouchApp
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationBarItemDefaults
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import androidx.lifecycle.lifecycleScope
import com.endfield.combatassist.BuildConfig
import com.endfield.combatassist.data.ConfigRepository
import com.endfield.combatassist.data.ModelImporter
import com.endfield.combatassist.engine.EndAxisTimeline
import com.endfield.combatassist.input.PrivilegeHelper
import com.endfield.combatassist.input.PrivilegeStatus
import com.endfield.combatassist.model.CombatConfig
import com.endfield.combatassist.model.InferenceBackend
import com.endfield.combatassist.model.InputBackendType
import com.endfield.combatassist.model.SkillMode
import com.endfield.combatassist.service.AssistRuntimeBus
import com.endfield.combatassist.service.AssistRuntimeState
import com.endfield.combatassist.service.CombatAssistService
import com.endfield.combatassist.ui.theme.AppTheme
import com.endfield.combatassist.ui.theme.ControlShape
import com.endfield.combatassist.ui.theme.EnvBadge
import com.endfield.combatassist.ui.theme.MetricItem
import com.endfield.combatassist.ui.theme.SectionCard
import com.endfield.combatassist.ui.theme.UiColors
import com.endfield.combatassist.util.CrashLogger
import com.endfield.combatassist.vision.OnnxDetector
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import rikka.shizuku.Shizuku
import java.io.File
import kotlin.math.roundToInt

class MainActivity : ComponentActivity() {

    private lateinit var repo: ConfigRepository

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        repo = ConfigRepository(applicationContext)
        lifecycleScope.launch { repo.ensureMigrated() }

        setContent {
            AppTheme {
                MainRoot(repo = repo)
            }
        }
    }
}

@Composable
private fun MainRoot(repo: ConfigRepository) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()

    val config by repo.configFlow.collectAsState(initial = CombatConfig())
    val modelPath by repo.modelPathFlow.collectAsState(initial = null)
    val runtime by AssistRuntimeBus.state.collectAsState()

    var selectedTab by remember { mutableIntStateOf(0) }
    var showLegalDialog by remember { mutableStateOf(false) }
    var privStatus by remember { mutableStateOf(PrivilegeStatus()) }
    var hasOverlayPerm by remember { mutableStateOf(Settings.canDrawOverlays(context)) }
    var importMessage by remember { mutableStateOf<String?>(null) }
    var importing by remember { mutableStateOf(false) }
    var crashLog by remember { mutableStateOf(CrashLogger.read(context)) }
    var benchmarkRunning by remember { mutableStateOf(false) }
    var benchmarkResults by remember(modelPath) { mutableStateOf<List<OnnxDetector.BenchmarkEntry>>(emptyList()) }

    fun refreshPermissions() {
        hasOverlayPerm = Settings.canDrawOverlays(context)
        crashLog = CrashLogger.read(context)
        scope.launch {
            privStatus = withContext(Dispatchers.IO) { PrivilegeHelper.probeStatus() }
        }
    }

    LaunchedEffect(Unit) {
        refreshPermissions()
    }

    val notificationLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission(),
    ) { }

    val mediaProjectionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.StartActivityForResult(),
    ) { res ->
        val data = res.data
        if (res.resultCode == android.app.Activity.RESULT_OK && data != null) {
            CombatAssistService.start(context, res.resultCode, data)
        } else {
            Toast.makeText(context, "未授予屏幕录制权限", Toast.LENGTH_SHORT).show()
        }
    }

    val modelPickerLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocument(),
    ) { uri ->
        if (uri != null && !importing && !benchmarkRunning && !runtime.serviceRunning) {
            importing = true
            scope.launch {
                try {
                    importMessage = "正在导入模型并验证推理输出…"
                    val result = withContext(Dispatchers.IO) { ModelImporter.importFromUri(context, uri) }
                    importMessage = result.message
                } finally {
                    importing = false
                }
            }
        }
    }

    val activePath = modelPath
    val modelFile = remember(activePath) { activePath?.let { File(it) }?.takeIf { it.isFile } }
    val modelOk = modelFile != null
    val runBenchmark: () -> Unit = {
        if (runtime.serviceRunning) {
            Toast.makeText(context, "请先停止服务再测速", Toast.LENGTH_SHORT).show()
        } else {
            val path = activePath
            if (path.isNullOrBlank() || !File(path).isFile) {
                Toast.makeText(context, "请先导入模型文件", Toast.LENGTH_SHORT).show()
            } else {
                benchmarkRunning = true
                scope.launch {
                    val entries = runCatching {
                        withContext(Dispatchers.Default) {
                            OnnxDetector(context.applicationInfo.nativeLibraryDir).use { it.benchmarkAll(path) }
                        }
                    }.getOrElse { emptyList() }
                    benchmarkResults = entries
                    benchmarkRunning = false
                }
            }
        }
    }

    if (showLegalDialog) {
        LegalNoticeDialog(
            onDismiss = { showLegalDialog = false },
            onOpenGithub = {
                runCatching {
                    context.startActivity(
                        Intent(Intent.ACTION_VIEW, Uri.parse("https://github.com/neverclover/Sudongzai")),
                    )
                }
            },
        )
    }

    val tabTitles = listOf("控制台", "策略设置", "触控测试")

    Scaffold(
        containerColor = UiColors.BgMain,
        topBar = {
            MinimalControlTopBar(
                title = tabTitles[selectedTab],
                serviceRunning = runtime.serviceRunning,
                onOpenAbout = { showLegalDialog = true },
            )
        },
        bottomBar = {
            Column {
                HorizontalDivider(color = UiColors.Border)
                NavigationBar(
                    containerColor = UiColors.BgBar,
                    tonalElevation = 0.dp,
                ) {
                    val navColors = NavigationBarItemDefaults.colors(
                        selectedIconColor = UiColors.TextOnAccent,
                        selectedTextColor = UiColors.Accent,
                        indicatorColor = UiColors.Accent,
                        unselectedIconColor = UiColors.TextMuted,
                        unselectedTextColor = UiColors.TextMuted,
                    )
                    NavigationBarItem(
                        selected = selectedTab == 0,
                        onClick = { selectedTab = 0 },
                        icon = { Icon(Icons.Default.Home, contentDescription = null) },
                        label = { Text("控制台") },
                        colors = navColors,
                    )
                    NavigationBarItem(
                        selected = selectedTab == 1,
                        onClick = { selectedTab = 1 },
                        icon = { Icon(Icons.Default.Settings, contentDescription = null) },
                        label = { Text("策略设置") },
                        colors = navColors,
                    )
                    NavigationBarItem(
                        selected = selectedTab == 2,
                        onClick = { selectedTab = 2 },
                        icon = { Icon(Icons.Default.TouchApp, contentDescription = null) },
                        label = { Text("触控测试") },
                        colors = navColors,
                    )
                }
            }
        },
    ) { innerPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .background(UiColors.BgMain)
                .padding(innerPadding),
        ) {
            when (selectedTab) {
                0 -> DashboardTab(
                    config = config,
                    modelFile = modelFile,
                    importMessage = importMessage,
                    importing = importing,
                    privStatus = privStatus,
                    hasOverlayPerm = hasOverlayPerm,
                    runtime = runtime,
                    benchmarkRunning = benchmarkRunning,
                    benchmarkResults = benchmarkResults,
                    crashLog = crashLog,
                    onCopyCrashLog = {
                        val text = crashLog ?: return@DashboardTab
                        val cm = context.getSystemService(ClipboardManager::class.java)
                        cm?.setPrimaryClip(ClipData.newPlainText("CrashLog", text))
                        Toast.makeText(context, "已复制异常日志", Toast.LENGTH_SHORT).show()
                    },
                    onClearCrashLog = {
                        CrashLogger.clear(context)
                        crashLog = null
                    },
                    onRefreshPerms = { refreshPermissions() },
                    onRequestRootAppOps = {
                        scope.launch {
                            val ok = withContext(Dispatchers.IO) {
                                PrivilegeHelper.grantProjectMediaAndOverlayViaRoot(context)
                            }
                            refreshPermissions()
                            Toast.makeText(
                                context,
                                if (ok) "已通过 Root 放行录屏与悬浮窗权限" else "Root 授权失败",
                                Toast.LENGTH_SHORT,
                            ).show()
                        }
                    },
                    onRequestShizuku = {
                        if (Shizuku.pingBinder()) {
                            runCatching { Shizuku.requestPermission(100) }
                        } else {
                            Toast.makeText(context, "请先启动 Shizuku", Toast.LENGTH_SHORT).show()
                        }
                    },
                    onOpenOverlaySettings = {
                        context.startActivity(
                            Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:${context.packageName}")),
                        )
                    },
                    onSelectInferenceBackend = { ib ->
                        scope.launch { repo.saveConfig(config.copy(inferenceBackend = ib)) }
                    },
                    onRunBenchmark = runBenchmark,
                    onPickModel = {
                        modelPickerLauncher.launch(arrayOf("*/*"))
                    },
                    onSelectBackend = { backend ->
                        scope.launch { repo.saveConfig(config.copy(inputBackend = backend)) }
                    },
                    onStartAssist = {
                        if (!Settings.canDrawOverlays(context)) {
                            Toast.makeText(context, "请先开启悬浮窗权限", Toast.LENGTH_SHORT).show()
                            return@DashboardTab
                        }
                        if (modelPath.isNullOrBlank() || !File(modelPath).isFile) {
                            Toast.makeText(context, "请先导入模型文件", Toast.LENGTH_SHORT).show()
                            return@DashboardTab
                        }
                        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
                            ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
                        ) {
                            notificationLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
                        }
                        val mpm = context.getSystemService(MediaProjectionManager::class.java)
                        val captureIntent = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                            mpm.createScreenCaptureIntent(MediaProjectionConfig.createConfigForDefaultDisplay())
                        } else {
                            mpm.createScreenCaptureIntent()
                        }
                        mediaProjectionLauncher.launch(captureIntent)
                    },
                    onStopAssist = {
                        CombatAssistService.stop(context)
                    },
                )

                1 -> StrategyTab(
                    config = config,
                    modelOk = modelOk,
                    canBenchmark = !runtime.serviceRunning && !importing,
                    benchmarkRunning = benchmarkRunning,
                    benchmarkResults = benchmarkResults,
                    onRunBenchmark = runBenchmark,
                    onUpdateConfig = { updated ->
                        scope.launch { repo.saveConfig(updated) }
                    },
                )

                2 -> TouchTestPadScreen(selectedBackend = config.inputBackend)
            }
        }
    }
}

@Composable
private fun MinimalControlTopBar(
    title: String,
    serviceRunning: Boolean,
    onOpenAbout: () -> Unit,
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .background(UiColors.BgBar)
            .statusBarsPadding(),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Text(
                text = title,
                color = UiColors.TextPrimary,
                fontSize = 17.sp,
                fontWeight = FontWeight.Bold,
            )
            Row(verticalAlignment = Alignment.CenterVertically) {
                val dotColor = if (serviceRunning) UiColors.Ok else UiColors.TextMuted
                Row(
                    modifier = Modifier
                        .clip(ControlShape)
                        .background(UiColors.CardSubtle)
                        .border(1.dp, UiColors.Border, ControlShape)
                        .padding(horizontal = 8.dp, vertical = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Box(
                        modifier = Modifier
                            .size(6.dp)
                            .clip(CircleShape)
                            .background(dotColor),
                    )
                    Spacer(Modifier.width(5.dp))
                    Text(
                        text = if (serviceRunning) "运行中" else "未启动",
                        color = if (serviceRunning) UiColors.Ok else UiColors.TextSecondary,
                        fontSize = 11.sp,
                    )
                }
                IconButton(onClick = onOpenAbout) {
                    Icon(
                        imageVector = Icons.Default.Info,
                        contentDescription = "关于与许可",
                        tint = UiColors.TextSecondary,
                    )
                }
            }
        }
        HorizontalDivider(color = UiColors.Border)
    }
}

@Composable
private fun DashboardTab(
    config: CombatConfig,
    modelFile: File?,
    importMessage: String?,
    importing: Boolean,
    privStatus: PrivilegeStatus,
    hasOverlayPerm: Boolean,
    runtime: AssistRuntimeState,
    benchmarkRunning: Boolean,
    benchmarkResults: List<OnnxDetector.BenchmarkEntry>,
    crashLog: String?,
    onCopyCrashLog: () -> Unit,
    onClearCrashLog: () -> Unit,
    onRefreshPerms: () -> Unit,
    onRequestRootAppOps: () -> Unit,
    onRequestShizuku: () -> Unit,
    onOpenOverlaySettings: () -> Unit,
    onSelectInferenceBackend: (InferenceBackend) -> Unit,
    onRunBenchmark: () -> Unit,
    onPickModel: () -> Unit,
    onSelectBackend: (InputBackendType) -> Unit,
    onStartAssist: () -> Unit,
    onStopAssist: () -> Unit,
) {
    val modelOk = modelFile != null
    val modelDescription = remember(modelFile) {
        modelFile?.let { file ->
            val id = file.nameWithoutExtension.removePrefix("autofightv13-")
            val label = if (id.length == 64) "autofightv13 · ${id.take(12)}" else file.name
            "$label (${file.length() / (1024 * 1024)} MiB)"
        }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(14.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        // 1. Service Control & Live Status
        SectionCard(
            title = "运行控制",
            rightText = "v${BuildConfig.VERSION_NAME}",
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                MetricItem(
                    label = "当前状态",
                    value = if (runtime.serviceRunning) runtime.combatState.label else "未启动",
                    modifier = Modifier.weight(1f),
                )
                MetricItem(
                    label = "实时帧率",
                    value = if (runtime.serviceRunning) "${"%.1f".format(runtime.fps)} FPS" else if (config.combatFps <= 0) "上限: 无限" else "上限: ${config.combatFps}",
                    modifier = Modifier.weight(1f),
                )
            }
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                MetricItem(
                    label = "单帧耗时",
                    value = if (runtime.serviceRunning) "${runtime.inferMs} ms" else "--",
                    modifier = Modifier.weight(1f),
                )
                MetricItem(
                    label = "推理后端",
                    value = if (runtime.serviceRunning) runtime.activeInferenceTag else config.inferenceBackend.label,
                    modifier = Modifier.weight(1f),
                )
            }

            if (runtime.lastError != null) {
                Text(
                    text = "异常: ${runtime.lastError}",
                    color = UiColors.Danger,
                    fontSize = 12.sp,
                )
            }

            if (runtime.serviceRunning) {
                Text(
                    text = "触控 ${runtime.backendName} · 取帧至决策 P95 " +
                        if (runtime.frameP95Ms > 0f) "${"%.1f".format(runtime.frameP95Ms)} ms" else "采样中",
                    color = UiColors.TextSecondary,
                    fontSize = 12.sp,
                )
            }

            if (!runtime.serviceRunning) {
                Button(
                    onClick = onStartAssist,
                    enabled = !importing && !benchmarkRunning,
                    shape = ControlShape,
                    colors = ButtonDefaults.buttonColors(
                        containerColor = UiColors.Accent,
                        contentColor = UiColors.TextOnAccent,
                    ),
                    contentPadding = PaddingValues(vertical = 12.dp),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text(
                        text = "启动悬浮控制窗",
                        fontWeight = FontWeight.Bold,
                        fontSize = 15.sp,
                    )
                }
            } else {
                Button(
                    onClick = onStopAssist,
                    shape = ControlShape,
                    colors = ButtonDefaults.buttonColors(
                        containerColor = UiColors.Danger,
                        contentColor = Color.White,
                    ),
                    contentPadding = PaddingValues(vertical = 12.dp),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text(
                        text = "停止辅助服务 (${runtime.statusText})",
                        fontWeight = FontWeight.Bold,
                        fontSize = 14.sp,
                    )
                }
            }

            Text(
                text = "进入游戏后点击悬浮窗「校准」拖动对齐按键；Root 模式下连按 3 次音量下键可随时释放触控。",
                color = UiColors.TextSecondary,
                fontSize = 12.sp,
                lineHeight = 17.sp,
            )
        }

        // 2. Permissions
        SectionCard(title = "权限状态") {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                EnvBadge(
                    label = "Root",
                    status = if (privStatus.hasRoot) "已获取" else "未获取",
                    ready = privStatus.hasRoot,
                    modifier = Modifier.weight(1f),
                )
                EnvBadge(
                    label = "Shizuku",
                    status = when {
                        !privStatus.shizukuRunning -> "未运行"
                        privStatus.shizukuGranted -> "已授权"
                        else -> "未授权"
                    },
                    ready = privStatus.shizukuGranted,
                    modifier = Modifier.weight(1f),
                )
            }
            EnvBadge(
                label = "悬浮窗权限",
                status = if (hasOverlayPerm) "已开启" else "未开启",
                ready = hasOverlayPerm,
                modifier = Modifier.fillMaxWidth(),
            )
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(
                    onClick = onRefreshPerms,
                    shape = ControlShape,
                    border = BorderStroke(1.dp, UiColors.BorderStrong),
                ) {
                    Text("刷新", color = UiColors.TextPrimary, fontSize = 12.sp)
                }
                OutlinedButton(
                    onClick = onRequestRootAppOps,
                    shape = ControlShape,
                    border = BorderStroke(1.dp, UiColors.BorderStrong),
                    modifier = Modifier.weight(1f),
                ) {
                    Text("Root 放行录屏与悬浮窗", color = UiColors.TextPrimary, fontSize = 12.sp)
                }
            }
            if (!hasOverlayPerm || !privStatus.shizukuGranted) {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (!hasOverlayPerm) {
                        OutlinedButton(
                            onClick = onOpenOverlaySettings,
                            shape = ControlShape,
                            modifier = Modifier.weight(1f),
                        ) {
                            Text("悬浮窗设置", fontSize = 12.sp)
                        }
                    }
                    if (!privStatus.shizukuGranted) {
                        OutlinedButton(
                            onClick = onRequestShizuku,
                            shape = ControlShape,
                            modifier = Modifier.weight(1f),
                        ) {
                            Text("授权 Shizuku", fontSize = 12.sp)
                        }
                    }
                }
            }
        }

        // 3. Model & Inference Backend
        SectionCard(title = "模型与推理后端") {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(ControlShape)
                    .background(UiColors.CardSubtle)
                    .border(1.dp, UiColors.Border, ControlShape)
                    .padding(10.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                Text(
                    text = if (modelDescription != null) {
                        "当前模型 $modelDescription"
                    } else {
                        "未导入模型（支持选择 .onnx 或从 MaaEnd APK 提取）"
                    },
                    color = if (modelOk) UiColors.Ok else UiColors.Accent,
                    fontSize = 12.sp,
                    fontWeight = FontWeight.Medium,
                )
                if (importMessage != null) {
                    Text(importMessage, color = UiColors.TextSecondary, fontSize = 11.sp)
                }
            }

            OutlinedButton(
                onClick = onPickModel,
                enabled = !runtime.serviceRunning && !importing && !benchmarkRunning,
                shape = ControlShape,
                border = BorderStroke(1.dp, UiColors.Accent),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Text("选择 .onnx 或 MaaEnd APK 导入", color = UiColors.Accent, fontWeight = FontWeight.SemiBold)
            }

            Text(
                text = "骁龙 NPU (QNN) 推荐导入 *_qnn_w8a16.onnx；WebGPU 推荐 *_fp16.onnx。",
                color = UiColors.TextSecondary,
                fontSize = 11.sp,
            )

            InferenceBackendGrid(
                selected = config.inferenceBackend,
                onSelect = onSelectInferenceBackend,
            )

            BenchmarkSection(
                modelOk = modelOk,
                canBenchmark = !runtime.serviceRunning && !importing,
                selectedBackend = config.inferenceBackend,
                benchmarkRunning = benchmarkRunning,
                benchmarkResults = benchmarkResults,
                onRunBenchmark = onRunBenchmark,
                onSelectBackend = onSelectInferenceBackend,
            )
        }

        // 4. Input Backend
        SectionCard(title = "触控方式") {
            InputBackendType.entries.forEach { b ->
                val selected = config.inputBackend == b
                val desc = when (b) {
                    InputBackendType.ROOT_TOUCH_MIXER -> "物理触控与辅助点击分槽独立，左手移动与滑动视角不断触"
                    InputBackendType.SHIZUKU_INJECT -> "免 Root 通过系统接口注入点击"
                    InputBackendType.VISUAL_ONLY -> "仅显示画面识别框与状态，不执行点击"
                }
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(ControlShape)
                        .background(if (selected) UiColors.AccentDim else UiColors.CardSubtle)
                        .border(
                            width = 1.dp,
                            color = if (selected) UiColors.Accent else UiColors.Border,
                            shape = ControlShape,
                        )
                        .clickable { onSelectBackend(b) }
                        .padding(10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Box(
                        modifier = Modifier
                            .size(8.dp)
                            .clip(CircleShape)
                            .background(if (selected) UiColors.Accent else UiColors.BorderStrong),
                    )
                    Spacer(Modifier.width(10.dp))
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = b.label,
                            color = if (selected) UiColors.Accent else UiColors.TextPrimary,
                            fontWeight = FontWeight.SemiBold,
                            fontSize = 13.sp,
                        )
                        Text(
                            text = desc,
                            color = UiColors.TextSecondary,
                            fontSize = 11.sp,
                        )
                    }
                }
            }
        }

        // 5. Crash Diagnostics
        if (!crashLog.isNullOrBlank()) {
            SectionCard(title = "最近异常日志") {
                Text(
                    text = crashLog.take(1200),
                    color = UiColors.TextSecondary,
                    fontSize = 11.sp,
                    fontFamily = FontFamily.Monospace,
                )
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(onClick = onCopyCrashLog, shape = ControlShape) { Text("复制日志") }
                    OutlinedButton(onClick = onClearCrashLog, shape = ControlShape) { Text("清除") }
                }
            }
        }
    }
}

@Composable
private fun StrategyTab(
    config: CombatConfig,
    modelOk: Boolean,
    canBenchmark: Boolean,
    benchmarkRunning: Boolean,
    benchmarkResults: List<OnnxDetector.BenchmarkEntry>,
    onRunBenchmark: () -> Unit,
    onUpdateConfig: (CombatConfig) -> Unit,
) {
    val context = LocalContext.current
    val blockFrames = remember { EndAxisTimeline.loadBlockFramesFromAssets(context) }
    var shareCodeDraft by remember(config.endAxisShareCode) { mutableStateOf(config.endAxisShareCode) }
    var shareCodeCheckMsg by remember { mutableStateOf<String?>(null) }

    val sliderColors = SliderDefaults.colors(
        thumbColor = UiColors.Accent,
        activeTrackColor = UiColors.Accent,
        inactiveTrackColor = UiColors.Border,
    )

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(14.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        SectionCard(title = "自动闪避") {
            SwitchRow("自动闪避（最高优先级，可打断终结技长按）", config.enableDodge) {
                onUpdateConfig(config.copy(enableDodge = it))
            }
            SwitchRow("闪避兼容模式（忽略人物中心自身特效区）", config.enableDodgeCompat) {
                onUpdateConfig(config.copy(enableDodgeCompat = it))
            }
            Text(
                text = "闪避冷却间隔: ${config.dodgeCooldownMs} ms",
                color = UiColors.TextSecondary,
                fontSize = 12.sp,
            )
            Slider(
                value = config.dodgeCooldownMs.coerceIn(120L, 500L).toFloat(),
                onValueChange = { onUpdateConfig(config.copy(dodgeCooldownMs = it.toLong())) },
                valueRange = 120f..500f,
                steps = 37,
                colors = sliderColors,
            )
        }

        SectionCard(title = "技能与打断") {
            SwitchRow("自动连携技", config.enableCombo) { onUpdateConfig(config.copy(enableCombo = it)) }
            SwitchRow("自动打断敌人蓄力（无技力时自动闪避兜底）", config.enableBreakPower) {
                onUpdateConfig(config.copy(enableBreakPower = it))
            }
            SwitchRow("自动释放终结技", config.enableEndSkill) { onUpdateConfig(config.copy(enableEndSkill = it)) }
            SwitchRow("自动释放战技", config.enableSkill) { onUpdateConfig(config.copy(enableSkill = it)) }

            HorizontalDivider(color = UiColors.Border)
            Text(
                text = "预留打断技力格数: ${config.reserveSkillLevel} 格",
                color = UiColors.TextPrimary,
                fontSize = 13.sp,
            )
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                listOf(0, 1, 2).forEach { lvl ->
                    OptionChip(
                        label = "$lvl 格",
                        selected = config.reserveSkillLevel == lvl,
                        onClick = { onUpdateConfig(config.copy(reserveSkillLevel = lvl)) },
                    )
                }
            }

            Text(
                text = "各号位战技模式（未启用 EndAxis 排轴时）",
                color = UiColors.TextSecondary,
                fontSize = 12.sp,
            )
            SkillModeSelector("1号位", config.skillMode1) { onUpdateConfig(config.copy(skillMode1 = it)) }
            SkillModeSelector("2号位", config.skillMode2) { onUpdateConfig(config.copy(skillMode2 = it)) }
            SkillModeSelector("3号位", config.skillMode3) { onUpdateConfig(config.copy(skillMode3 = it)) }
            SkillModeSelector("4号位", config.skillMode4) { onUpdateConfig(config.copy(skillMode4 = it)) }
        }

        SectionCard(title = "EndAxis 排轴") {
            SwitchRow("启用 EndAxis 排轴", config.enableEndAxis) {
                onUpdateConfig(config.copy(enableEndAxis = it))
            }
            SwitchRow("不等待连携冷却", config.skipComboCooldown) {
                onUpdateConfig(config.copy(skipComboCooldown = it))
            }
            OutlinedTextField(
                value = shareCodeDraft,
                onValueChange = { shareCodeDraft = it },
                label = { Text("EndAxis 排轴分享码 (www.end-axis.com)") },
                modifier = Modifier.fillMaxWidth(),
                maxLines = 4,
            )
            Button(
                onClick = {
                    val tl = EndAxisTimeline(blockFramesMap = blockFrames)
                    val res = tl.setTimelineCode(shareCodeDraft)
                    shareCodeCheckMsg = if (res.ok) {
                        onUpdateConfig(config.copy(endAxisShareCode = shareCodeDraft.trim()))
                        val warn = if (!res.hasUltimateFreeScenario) "（提示：缺少无终结技循环方案）" else ""
                        "校验通过: ${res.scenarioCount} 套排轴方案$warn"
                    } else {
                        res.errorMessage ?: "校验失败"
                    }
                },
                shape = ControlShape,
                colors = ButtonDefaults.buttonColors(
                    containerColor = UiColors.Accent,
                    contentColor = UiColors.TextOnAccent,
                ),
            ) {
                Text("校验并保存排轴", fontWeight = FontWeight.SemiBold)
            }
            if (shareCodeCheckMsg != null) {
                Text(
                    text = shareCodeCheckMsg!!,
                    color = UiColors.Info,
                    fontSize = 12.sp,
                )
            }
        }

        SectionCard(title = "识别与帧率参数") {
            InferenceBackendGrid(
                selected = config.inferenceBackend,
                onSelect = { ib -> onUpdateConfig(config.copy(inferenceBackend = ib)) },
            )
            BenchmarkSection(
                modelOk = modelOk,
                canBenchmark = canBenchmark,
                selectedBackend = config.inferenceBackend,
                benchmarkRunning = benchmarkRunning,
                benchmarkResults = benchmarkResults,
                onRunBenchmark = onRunBenchmark,
                onSelectBackend = { ib -> onUpdateConfig(config.copy(inferenceBackend = ib)) },
            )

            HorizontalDivider(color = UiColors.Border)

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = "战斗推理帧率: ${if (config.combatFps <= 0) "无限 (不限帧)" else "${config.combatFps} FPS"}",
                    color = UiColors.TextPrimary,
                    fontSize = 13.sp,
                )
                OptionChip(
                    label = "无限",
                    selected = config.combatFps <= 0,
                    onClick = {
                        onUpdateConfig(
                            config.copy(combatFps = if (config.combatFps <= 0) 45 else 0),
                        )
                    },
                )
            }
            Slider(
                value = if (config.combatFps <= 0 || config.combatFps > 120) {
                    121f
                } else {
                    config.combatFps.coerceAtLeast(15).toFloat()
                },
                onValueChange = { raw ->
                    val v = raw.roundToInt()
                    onUpdateConfig(config.copy(combatFps = if (v >= 121) 0 else v))
                },
                valueRange = 15f..121f,
                steps = 105,
                colors = sliderColors,
            )

            Text(
                text = "置信度阈值: ${"%.2f".format(config.confThreshold)}",
                color = UiColors.TextSecondary,
                fontSize = 12.sp,
            )
            Slider(
                value = config.confThreshold,
                onValueChange = { onUpdateConfig(config.copy(confThreshold = it)) },
                valueRange = 0.2f..0.65f,
                colors = sliderColors,
            )

            Text(
                text = "终结技长按时长: ${config.ultimateHoldMs} ms",
                color = UiColors.TextSecondary,
                fontSize = 12.sp,
            )
            Slider(
                value = config.ultimateHoldMs.toFloat(),
                onValueChange = { onUpdateConfig(config.copy(ultimateHoldMs = it.toLong())) },
                valueRange = 1000f..2000f,
                steps = 9,
                colors = sliderColors,
            )

            SwitchRow("显示调试识别框", config.showDebugBoxes) {
                onUpdateConfig(config.copy(showDebugBoxes = it))
            }
            SwitchRow("强制保持战斗高频模式（调试用）", config.forceCombatActive) {
                onUpdateConfig(config.copy(forceCombatActive = it))
            }
        }

        SectionCard(title = "手操辅助选项") {
            Text(
                text = "默认关闭以避免干扰手动走位与目标切换，可按需开启。",
                color = UiColors.TextSecondary,
                fontSize = 12.sp,
            )
            SwitchRow("自动切换低血量干员", config.enableHealthSwitch) {
                onUpdateConfig(config.copy(enableHealthSwitch = it))
            }
            SwitchRow("自动按住普攻", config.enableAttack) {
                onUpdateConfig(config.copy(enableAttack = it))
            }
            SwitchRow("进入战斗自动锁定目标", config.enableLockTarget) {
                onUpdateConfig(config.copy(enableLockTarget = it))
            }
        }
    }
}

@Composable
private fun BenchmarkSection(
    modelOk: Boolean,
    canBenchmark: Boolean,
    selectedBackend: InferenceBackend,
    benchmarkRunning: Boolean,
    benchmarkResults: List<OnnxDetector.BenchmarkEntry>,
    onRunBenchmark: () -> Unit,
    onSelectBackend: (InferenceBackend) -> Unit,
) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        OutlinedButton(
            onClick = onRunBenchmark,
            enabled = !benchmarkRunning && modelOk && canBenchmark,
            shape = ControlShape,
            border = BorderStroke(1.dp, UiColors.BorderStrong),
            modifier = Modifier.fillMaxWidth(),
        ) {
            Text(
                text = when {
                    benchmarkRunning -> "正在测试各后端推理速度..."
                    !modelOk -> "一键测速（需先导入模型）"
                    else -> "一键测速"
                },
                color = if (modelOk) UiColors.TextPrimary else UiColors.TextMuted,
                fontSize = 12.sp,
            )
        }
        if (benchmarkResults.isNotEmpty()) {
            Text(
                text = "合成输入，预热 5 帧后测 30 帧。耗时包含模型推理和输出读取。实战取帧至决策耗时见运行控制。",
                color = UiColors.TextSecondary,
                fontSize = 11.sp,
            )
            val maxFps = benchmarkResults.filter { it.error == null }.maxOfOrNull { it.fps }?.coerceAtLeast(1f) ?: 1f
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(ControlShape)
                    .background(UiColors.CardSubtle)
                    .border(1.dp, UiColors.Border, ControlShape)
                    .padding(10.dp),
                verticalArrangement = Arrangement.spacedBy(7.dp),
            ) {
                benchmarkResults.forEachIndexed { idx, entry ->
                    if (entry.error == null) {
                        val ratio = (entry.fps / maxFps).coerceIn(0.04f, 1f)
                        val barColor = if (idx == 0) UiColors.Accent else UiColors.Info
                        Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                            ) {
                                Text(
                                    text = "${entry.backend.label} [${entry.activeTag}]",
                                    color = UiColors.TextPrimary,
                                    fontSize = 11.sp,
                                    fontFamily = FontFamily.Monospace,
                                )
                                Text(
                                    text = "${"%.1f".format(entry.fps)} FPS",
                                    color = barColor,
                                    fontSize = 11.sp,
                                    fontFamily = FontFamily.Monospace,
                                )
                            }
                            Text(
                                text = "平均 ${"%.1f".format(entry.avgMs)} ms · P50 ${"%.1f".format(entry.p50Ms)} ms · P95 ${"%.1f".format(entry.p95Ms)} ms",
                                color = UiColors.TextSecondary,
                                fontSize = 11.sp,
                            )
                            Box(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .height(4.dp)
                                    .background(UiColors.Border),
                            ) {
                                Box(
                                    modifier = Modifier
                                        .fillMaxWidth(ratio)
                                        .fillMaxHeight()
                                        .background(barColor),
                                )
                            }
                        }
                    } else {
                        Text(
                            text = "${entry.backend.label}: 不可用 (${entry.error.take(120)})",
                            color = UiColors.Danger,
                            fontSize = 11.sp,
                        )
                    }
                }
            }
            val fastest = benchmarkResults.firstOrNull { it.error == null }
            if (fastest != null && fastest.backend != selectedBackend) {
                OutlinedButton(
                    onClick = { onSelectBackend(fastest.backend) },
                    shape = ControlShape,
                    border = BorderStroke(1.dp, UiColors.Ok),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text(
                        text = "选用最快后端 (${fastest.activeTag})",
                        color = UiColors.Ok,
                        fontSize = 12.sp,
                    )
                }
            }
        }
    }
}

@Composable
private fun InferenceBackendGrid(
    selected: InferenceBackend,
    onSelect: (InferenceBackend) -> Unit,
) {
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        InferenceBackend.entries.chunked(2).forEach { row ->
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                row.forEach { ib ->
                    OptionChip(
                        label = ib.label,
                        selected = selected == ib,
                        onClick = { onSelect(ib) },
                        modifier = Modifier.weight(1f),
                    )
                }
                if (row.size == 1) {
                    Spacer(modifier = Modifier.weight(1f))
                }
            }
        }
    }
}

@Composable
private fun OptionChip(
    label: String,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    FilterChip(
        selected = selected,
        onClick = onClick,
        shape = ControlShape,
        colors = FilterChipDefaults.filterChipColors(
            containerColor = UiColors.CardSubtle,
            labelColor = UiColors.TextSecondary,
            selectedContainerColor = UiColors.Accent,
            selectedLabelColor = UiColors.TextOnAccent,
        ),
        border = FilterChipDefaults.filterChipBorder(
            enabled = true,
            selected = selected,
            borderColor = UiColors.Border,
            selectedBorderColor = UiColors.Accent,
        ),
        label = {
            Text(
                text = label,
                maxLines = 2,
                fontSize = 12.sp,
                fontWeight = if (selected) FontWeight.Bold else FontWeight.Normal,
            )
        },
        modifier = modifier,
    )
}

@Composable
private fun SwitchRow(label: String, checked: Boolean, onCheckedChange: (Boolean) -> Unit) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = label,
            color = UiColors.TextPrimary,
            fontSize = 13.sp,
            modifier = Modifier
                .weight(1f)
                .padding(end = 8.dp),
        )
        Switch(
            checked = checked,
            onCheckedChange = onCheckedChange,
            colors = SwitchDefaults.colors(
                checkedThumbColor = UiColors.TextOnAccent,
                checkedTrackColor = UiColors.Accent,
                uncheckedThumbColor = UiColors.TextSecondary,
                uncheckedTrackColor = UiColors.CardSubtle,
                uncheckedBorderColor = UiColors.BorderStrong,
            ),
        )
    }
}

@Composable
private fun SkillModeSelector(label: String, mode: SkillMode, onSelect: (SkillMode) -> Unit) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = label,
            color = UiColors.TextPrimary,
            fontSize = 12.sp,
            modifier = Modifier.weight(1f),
        )
        SkillMode.entries.forEach { m ->
            OptionChip(
                label = m.label,
                selected = mode == m,
                onClick = { onSelect(m) },
            )
        }
    }
}

@Composable
private fun LegalNoticeDialog(
    onDismiss: () -> Unit,
    onOpenGithub: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = UiColors.CardBg,
        titleContentColor = UiColors.TextPrimary,
        textContentColor = UiColors.TextSecondary,
        title = {
            Text(
                text = "开源许可与版权说明",
                fontWeight = FontWeight.Bold,
                fontSize = 16.sp,
            )
        },
        text = {
            Column(
                modifier = Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Text(
                    text = "速冻仔 (Sudongzai) v${BuildConfig.VERSION_NAME}\nCopyright © 2026 neverclover",
                    color = UiColors.TextPrimary,
                    fontWeight = FontWeight.SemiBold,
                    fontSize = 12.sp,
                    fontFamily = FontFamily.Monospace,
                )
                Text(
                    text = "1. 开源协议 (GNU AGPL-3.0)\n本程序遵循 GNU Affero General Public License v3.0 开源发布，按「原样」提供，不附带任何明示或暗示担保。",
                    fontSize = 12.sp,
                    lineHeight = 17.sp,
                )
                Text(
                    text = "2. 开源致谢\n• MaaEnd (github.com/MaaEnd/MaaEnd, GNU AGPL-3.0)：22 类战斗视觉标签体系、状态分析参考及干员动作帧表 (endaxis_block_frames.json)。本仓库不内置 .onnx 权重文件。\n• EndAxis (www.end-axis.com)：兼容排轴分享码格式。\n• 依赖组件：ONNX Runtime (MIT)、Qualcomm QNN Runtime (Maven SDK Terms)、Shizuku (Apache-2.0)、libsu (Apache-2.0)、AndroidX/Compose (Apache-2.0)。",
                    fontSize = 12.sp,
                    lineHeight = 17.sp,
                )
                Text(
                    text = "3. 游戏知识产权声明\n《明日方舟：终末地》(Arknights: Endfield)、伊冯 (Yvonne) 及「速冻仔」相关名称与设定版权均归上海鹰角网络科技有限公司 (Hypergryph / GRYPHLINE) 所有。本项目为独立非商用技术研究项目，与官方无关联，亦未分发任何解包游戏资源。",
                    fontSize = 12.sp,
                    lineHeight = 17.sp,
                )
            }
        },
        confirmButton = {
            TextButton(onClick = onOpenGithub) {
                Text("GitHub 仓库", color = UiColors.Info)
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text("关闭", color = UiColors.Accent)
            }
        },
    )
}
