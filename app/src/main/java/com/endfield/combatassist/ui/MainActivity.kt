package com.endfield.combatassist.ui

import android.Manifest
import android.app.Activity
import android.content.ClipData
import android.content.Intent
import android.content.pm.PackageManager
import android.media.projection.MediaProjectionManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.displayCutoutPadding
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Build
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationBarItemDefaults
import androidx.compose.material3.NavigationRail
import androidx.compose.material3.NavigationRailItem
import androidx.compose.material3.NavigationRailItemDefaults
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.VerticalDivider
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.endfield.combatassist.input.PrivilegeHelper
import com.endfield.combatassist.model.InputBackendType
import com.endfield.combatassist.observability.ErrorFixAction
import com.endfield.combatassist.service.CombatAssistService
import com.endfield.combatassist.ui.component.BlockingErrorDialog
import com.endfield.combatassist.ui.component.LegalNoticeDialog
import com.endfield.combatassist.ui.component.PreFlightDialog
import com.endfield.combatassist.ui.screen.ControlScreen
import com.endfield.combatassist.ui.screen.EndAxisPreviewScreen
import com.endfield.combatassist.ui.screen.OnboardingScreen
import com.endfield.combatassist.ui.screen.SettingsScreen
import com.endfield.combatassist.ui.screen.StrategyScreen
import com.endfield.combatassist.ui.theme.AppTheme
import com.endfield.combatassist.ui.theme.UiColors
import rikka.shizuku.Shizuku

class MainActivity : ComponentActivity() {

    private lateinit var viewModel: MainViewModel

    private val shizukuPermissionListener = Shizuku.OnRequestPermissionResultListener { requestCode, grantResult ->
        if (requestCode != 1001 || isFinishing || isDestroyed) return@OnRequestPermissionResultListener
        val ok = grantResult == PackageManager.PERMISSION_GRANTED
        Toast.makeText(
            this,
            if (ok) "Shizuku 授权成功" else "Shizuku 授权被拒绝",
            Toast.LENGTH_SHORT,
        ).show()
        viewModel.refreshEnvironment()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        viewModel = ViewModelProvider(this)[MainViewModel::class.java]
        runCatching { Shizuku.addRequestPermissionResultListener(shizukuPermissionListener) }

        setContent {
            AppTheme {
                MainAppShell(viewModel = viewModel)
            }
        }
    }

    override fun onDestroy() {
        runCatching { Shizuku.removeRequestPermissionResultListener(shizukuPermissionListener) }
        super.onDestroy()
    }
}

private data class NavDestination(val label: String, val icon: ImageVector)

@Composable
private fun MainAppShell(viewModel: MainViewModel) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val configuration = LocalConfiguration.current
    val isWideOrLandscape = configuration.screenWidthDp >= 600 ||
        configuration.screenWidthDp > configuration.screenHeightDp
    val shortDp = minOf(configuration.screenWidthDp, configuration.screenHeightDp).coerceAtLeast(1)
    val longDp = maxOf(configuration.screenWidthDp, configuration.screenHeightDp)
    val isTabletAspect = (longDp.toFloat() / shortDp.toFloat()) <= 1.82f

    val state by viewModel.uiState.collectAsState()
    val endAxisDraft by viewModel.endAxisDraft.collectAsState()
    val tabStateHolder = rememberSaveableStateHolder()
    var selectedTab by rememberSaveable { mutableIntStateOf(0) }
    var showTouchTest by rememberSaveable { mutableStateOf(false) }
    var showLegalDialog by remember { mutableStateOf(false) }
    var pendingProjectionRequest by rememberSaveable { mutableStateOf(false) }

    BackHandler(enabled = showTouchTest) { showTouchTest = false }
    BackHandler(enabled = endAxisDraft.previewOpen) { viewModel.closeEndAxisPreview() }

    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                viewModel.refreshEnvironment()
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    val mediaProjectionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.StartActivityForResult(),
    ) { res ->
        val data = res.data
        if (res.resultCode == Activity.RESULT_OK && data != null) {
            CombatAssistService.start(context, res.resultCode, data)
        } else {
            Toast.makeText(context, "未授予屏幕录制权限", Toast.LENGTH_SHORT).show()
        }
    }

    fun launchMediaProjection() {
        val mpm = context.getSystemService(MediaProjectionManager::class.java)
        mediaProjectionLauncher.launch(mpm.createScreenCaptureIntent())
    }

    val notificationLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission(),
    ) {
        if (pendingProjectionRequest) {
            pendingProjectionRequest = false
            launchMediaProjection()
        }
    }

    val modelPickerLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocument(),
    ) { uri ->
        if (uri != null) viewModel.importModelFromUri(uri)
    }

    LaunchedEffect(viewModel) {
        viewModel.effects.collect { effect ->
            when (effect) {
                is MainUiEffect.ShowToast -> Toast.makeText(context, effect.message, Toast.LENGTH_SHORT).show()
                MainUiEffect.RequestMediaProjection -> {
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
                        ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
                    ) {
                        pendingProjectionRequest = true
                        notificationLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
                    } else {
                        launchMediaProjection()
                    }
                }
                is MainUiEffect.ShareLogZip -> {
                    val share = Intent(Intent.ACTION_SEND).apply {
                        type = "application/zip"
                        putExtra(Intent.EXTRA_STREAM, effect.uri)
                        clipData = ClipData.newRawUri("", effect.uri)
                        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                    }
                    runCatching { context.startActivity(Intent.createChooser(share, "导出速冻仔诊断日志")) }
                }
            }
        }
    }

    fun openOverlaySettings() {
        val intent = Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:${context.packageName}"))
        runCatching { context.startActivity(intent) }
    }

    fun requestShizukuOrOpen() {
        val running = runCatching { Shizuku.pingBinder() }.getOrDefault(false)
        if (running) {
            runCatching { Shizuku.requestPermission(1001) }
        } else {
            PrivilegeHelper.openShizukuOrGuide(context)
        }
    }

    fun handleFixAction(action: ErrorFixAction) {
        when (action) {
            ErrorFixAction.OPEN_OVERLAY_SETTINGS -> openOverlaySettings()
            ErrorFixAction.OPEN_SHIZUKU -> requestShizukuOrOpen()
            ErrorFixAction.SWITCH_TO_SHIZUKU -> {
                viewModel.selectInputBackend(InputBackendType.SHIZUKU_INJECT)
                requestShizukuOrOpen()
            }
            ErrorFixAction.OPEN_ACCESSIBILITY_SETTINGS -> PrivilegeHelper.openAccessibilitySettings(context)
            ErrorFixAction.OPEN_TOUCH_SETTINGS -> selectedTab = 2
            ErrorFixAction.OPEN_MODEL_SETUP -> selectedTab = 2
            ErrorFixAction.OPEN_CALIBRATION -> Toast.makeText(context, "请在启动后展开悬浮窗点击「校准」", Toast.LENGTH_SHORT).show()
            ErrorFixAction.EXPORT_LOGS -> viewModel.exportLogsZip()
            ErrorFixAction.RETRY_START -> viewModel.requestStartAssist()
            ErrorFixAction.NONE -> Unit
        }
    }

    // Dialogs
    if (showLegalDialog) {
        LegalNoticeDialog(onDismiss = { showLegalDialog = false })
    }
    if (state.preFlightIssues.isNotEmpty()) {
        PreFlightDialog(
            issues = state.preFlightIssues,
            onAction = ::handleFixAction,
            onDismiss = viewModel::dismissPreFlight,
        )
    }
    state.blockingError?.let { err ->
        BlockingErrorDialog(
            presentation = err,
            onAction = ::handleFixAction,
            onExportLogs = viewModel::exportLogsZip,
            onDismiss = viewModel::dismissBlockingError,
        )
    }

    // Wait for persisted config hydration before deciding Onboarding vs MainShell
    if (!state.hydrated) {
        Box(modifier = Modifier.fillMaxSize().background(UiColors.BgMain))
        return
    }

    // First-launch 4-step Onboarding
    if (!state.config.onboarding.completed) {
        OnboardingScreen(
            state = state,
            isWideOrLandscape = isWideOrLandscape,
            isTabletAspect = isTabletAspect,
            onOpenOverlayPerm = ::openOverlaySettings,
            onRequestShizukuOrOpen = ::requestShizukuOrOpen,
            onGrantAppOpsViaShizuku = viewModel::grantAppOpsViaShizuku,
            onOpenAccessibilitySettings = { PrivilegeHelper.openAccessibilitySettings(context) },
            onRefreshPerms = viewModel::refreshEnvironment,
            onSelectInputBackend = viewModel::selectInputBackend,
            onSelectMirror = viewModel::setMirror,
            onDownloadModel = viewModel::downloadModel,
            onCancelDownload = viewModel::cancelDownload,
            onPickLocalModel = { modelPickerLauncher.launch(arrayOf("*/*")) },
            onComplete = { legalOk -> viewModel.completeOnboarding(legalOk) },
        )
        return
    }

    // Secondary EndAxis Slot & Timeline Preview Screen (state held in ViewModel to survive rotation without Binder bloat)
    if (endAxisDraft.previewOpen) {
        EndAxisPreviewScreen(
            endAxis = state.config.endAxis,
            initialSlotId = endAxisDraft.previewSlotId,
            initialDraftCode = endAxisDraft.previewDraftCode,
            isWideOrLandscape = isWideOrLandscape,
            onUpdateConfig = viewModel::updateConfig,
            onBack = viewModel::closeEndAxisPreview,
        )
        return
    }

    // Secondary Touch Test Screen
    if (showTouchTest) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .background(UiColors.BgMain)
                .statusBarsPadding()
                .navigationBarsPadding()
                .displayCutoutPadding(),
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(UiColors.BgCard)
                    .padding(horizontal = 4.dp, vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                IconButton(onClick = { showTouchTest = false }) {
                    Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "返回", tint = UiColors.TextPrimary)
                }
                Text("多指零断触测试", color = UiColors.TextPrimary, fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
            }
            HorizontalDivider(color = UiColors.Border)
            Box(modifier = Modifier.weight(1f)) {
                TouchTestPadScreen(
                    selectedBackend = state.config.input.backend,
                    isWideOrLandscape = isWideOrLandscape,
                )
            }
        }
        return
    }

    val destinations = listOf(
        NavDestination("控制", Icons.Filled.PlayArrow),
        NavDestination("策略", Icons.Filled.Build),
        NavDestination("设置", Icons.Filled.Settings),
    )

    @Composable
    fun ActiveTabContent() {
        tabStateHolder.SaveableStateProvider(selectedTab) {
            when (selectedTab) {
                0 -> ControlScreen(
                    state = state,
                    isWideOrLandscape = isWideOrLandscape,
                    onStartAssist = viewModel::requestStartAssist,
                    onStopAssist = viewModel::stopAssist,
                    onUpdateConfig = viewModel::updateConfig,
                    onNavigateToSettings = { selectedTab = 2 },
                    onNavigateToStrategy = { selectedTab = 1 },
                    onFixAction = ::handleFixAction,
                )
                1 -> StrategyScreen(
                    config = state.config,
                    isWideOrLandscape = isWideOrLandscape,
                    shareCodeDraft = endAxisDraft.shareCodeDraft,
                    slotNameDraft = endAxisDraft.slotNameDraft,
                    onSyncEndAxisDraft = viewModel::syncStrategyEndAxisDraftIfConfigChanged,
                    onShareCodeDraftChange = viewModel::updateStrategyShareCodeDraft,
                    onSlotNameDraftChange = viewModel::updateStrategySlotNameDraft,
                    onUpdateConfig = viewModel::updateConfig,
                    onOpenEndAxisPreview = viewModel::openEndAxisPreview,
                )
                else -> SettingsScreen(
                    state = state,
                    isWideOrLandscape = isWideOrLandscape,
                    isTabletAspect = isTabletAspect,
                    onUpdateConfig = viewModel::updateConfig,
                    onSelectInputBackend = viewModel::selectInputBackend,
                    onOpenOverlayPerm = ::openOverlaySettings,
                    onRequestShizukuOrOpen = ::requestShizukuOrOpen,
                    onGrantAppOpsViaShizuku = viewModel::grantAppOpsViaShizuku,
                    onOpenAccessibilitySettings = { PrivilegeHelper.openAccessibilitySettings(context) },
                    onGrantAppOpsViaRoot = viewModel::grantAppOpsViaRoot,
                    onRefreshPerms = viewModel::refreshEnvironment,
                    onOpenTouchTest = { showTouchTest = true },
                    onPickLocalModel = { modelPickerLauncher.launch(arrayOf("*/*")) },
                    onSelectMirror = viewModel::setMirror,
                    onDownloadModel = viewModel::downloadModel,
                    onCancelDownload = viewModel::cancelDownload,
                    onSelectInstalledModel = viewModel::selectInstalledModel,
                    onDeleteInstalledModel = viewModel::deleteInstalledModel,
                    onRunBenchmark = viewModel::runBenchmark,
                    onExportLogsZip = viewModel::exportLogsZip,
                    onClearLogs = viewModel::clearLogs,
                    onReopenOnboarding = viewModel::reopenOnboarding,
                    onOpenLegal = { showLegalDialog = true },
                    onFixAction = ::handleFixAction,
                )
            }
        }
    }

    if (isWideOrLandscape) {
        Row(
            modifier = Modifier
                .fillMaxSize()
                .background(UiColors.BgMain)
                .statusBarsPadding()
                .navigationBarsPadding()
                .displayCutoutPadding(),
        ) {
            NavigationRail(
                containerColor = UiColors.BgCard,
                modifier = Modifier.fillMaxHeight(),
            ) {
                Spacer(Modifier.weight(1f))
                destinations.forEachIndexed { idx, dest ->
                    NavigationRailItem(
                        selected = selectedTab == idx,
                        onClick = { selectedTab = idx },
                        icon = { Icon(dest.icon, contentDescription = dest.label) },
                        label = { Text(dest.label, fontSize = 11.sp) },
                        colors = NavigationRailItemDefaults.colors(
                            selectedIconColor = UiColors.Accent,
                            selectedTextColor = UiColors.Accent,
                            unselectedIconColor = UiColors.TextMuted,
                            unselectedTextColor = UiColors.TextMuted,
                            indicatorColor = UiColors.AccentDim,
                        ),
                    )
                }
                Spacer(Modifier.weight(1f))
            }
            VerticalDivider(color = UiColors.Border)
            Box(modifier = Modifier.weight(1f).fillMaxHeight()) {
                ActiveTabContent()
            }
        }
    } else {
        Scaffold(
            containerColor = UiColors.BgMain,
            topBar = {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(UiColors.BgCard)
                        .statusBarsPadding(),
                ) {
                    Text(
                        text = destinations[selectedTab].label,
                        color = UiColors.TextPrimary,
                        fontSize = 17.sp,
                        fontWeight = FontWeight.SemiBold,
                        modifier = Modifier.padding(horizontal = 16.dp, vertical = 12.dp),
                    )
                    HorizontalDivider(color = UiColors.Border)
                }
            },
            bottomBar = {
                Column {
                    HorizontalDivider(color = UiColors.Border)
                    NavigationBar(containerColor = UiColors.BgCard, tonalElevation = 0.dp) {
                        destinations.forEachIndexed { idx, dest ->
                            NavigationBarItem(
                                selected = selectedTab == idx,
                                onClick = { selectedTab = idx },
                                icon = { Icon(dest.icon, contentDescription = dest.label) },
                                label = { Text(dest.label) },
                                colors = NavigationBarItemDefaults.colors(
                                    selectedIconColor = UiColors.Accent,
                                    selectedTextColor = UiColors.Accent,
                                    unselectedIconColor = UiColors.TextMuted,
                                    unselectedTextColor = UiColors.TextMuted,
                                    indicatorColor = UiColors.AccentDim,
                                ),
                            )
                        }
                    }
                }
            },
        ) { innerPadding ->
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(UiColors.BgMain)
                    .padding(innerPadding),
            ) {
                ActiveTabContent()
            }
        }
    }
}
