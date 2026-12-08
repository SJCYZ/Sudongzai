package com.endfield.combatassist.ui

import android.app.Application
import android.net.Uri
import android.provider.Settings
import androidx.core.content.FileProvider
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.endfield.combatassist.App
import com.endfield.combatassist.BuildConfig
import com.endfield.combatassist.data.DownloadMirror
import com.endfield.combatassist.data.InstalledModelEntry
import com.endfield.combatassist.data.ModelCatalogAdvisor
import com.endfield.combatassist.data.RemoteModelEntry
import com.endfield.combatassist.input.PrivilegeHelper
import com.endfield.combatassist.input.PrivilegeStatus
import com.endfield.combatassist.model.AppConfig
import com.endfield.combatassist.model.CalibrationProfile
import com.endfield.combatassist.model.InputBackendType
import com.endfield.combatassist.observability.AppError
import com.endfield.combatassist.observability.AppException
import com.endfield.combatassist.observability.AppLogger
import com.endfield.combatassist.observability.ErrorCode
import com.endfield.combatassist.observability.ErrorFixAction
import com.endfield.combatassist.observability.ErrorUiMapper
import com.endfield.combatassist.observability.LogLevel
import com.endfield.combatassist.observability.UiErrorPresentation
import com.endfield.combatassist.service.AssistRuntimeBus
import com.endfield.combatassist.service.AssistRuntimeState
import com.endfield.combatassist.service.CombatAssistService
import com.endfield.combatassist.vision.MediaTekDevice
import com.endfield.combatassist.vision.OnnxDetector
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

data class PreFlightIssue(
    val title: String,
    val detail: String,
    val action: ErrorFixAction,
)

data class EndAxisDraftUiState(
    val previewOpen: Boolean = false,
    val previewSlotId: String? = null,
    val previewDraftCode: String? = null,
    val shareCodeDraft: String = "",
    val slotNameDraft: String = "",
    val syncedConfigKey: String? = null,
)

data class MainUiState(
    val config: AppConfig = AppConfig(),
    val calibration: CalibrationProfile = CalibrationProfile(),
    val activeModelPath: String? = null,
    val modelReady: Boolean = false,
    val installedModels: List<InstalledModelEntry> = emptyList(),
    val manifestModels: List<RemoteModelEntry> = emptyList(),
    val selectedMirror: DownloadMirror = DownloadMirror.GHFAST,
    val isQualcommSoc: Boolean = false,
    val isMediaTekSoc: Boolean = false,
    val qnnIncluded: Boolean = BuildConfig.QNN_INCLUDED,
    val runtime: AssistRuntimeState = AssistRuntimeState(),
    val privStatus: PrivilegeStatus = PrivilegeStatus(),
    val hasOverlayPerm: Boolean = false,
    val modelStatusMessage: String? = null,
    val modelStatusIsError: Boolean = false,
    val modelBusy: Boolean = false,
    val downloadProgress: Float? = null,
    val downloadingModelId: String? = null,
    val benchmarkRunning: Boolean = false,
    val benchmarkResults: List<OnnxDetector.BenchmarkEntry> = emptyList(),
    val hasErrorLogs: Boolean = false,
    val recentLogsPreview: String = "",
    val backendMismatchWarning: AppError? = null,
    val preFlightIssues: List<PreFlightIssue> = emptyList(),
    val blockingError: UiErrorPresentation? = null,
    val hydrated: Boolean = false,
) {
    val activeInstalledModel: InstalledModelEntry?
        get() = installedModels.firstOrNull { it.filePath == activeModelPath }
            ?: installedModels.firstOrNull()

    val inputReady: Boolean
        get() = when (config.input.backend) {
            InputBackendType.SHIZUKU_INJECT -> privStatus.shizukuGranted
            InputBackendType.ACCESSIBILITY_GESTURE -> privStatus.accessibilityEnabled
            InputBackendType.ROOT_TOUCH_MIXER -> privStatus.hasRoot
            InputBackendType.VISUAL_ONLY -> true
        }

    val needsCalibration: Boolean
        get() = calibration.customizedKeys.isEmpty()
}

sealed interface MainUiEffect {
    data class ShowToast(val message: String) : MainUiEffect
    data object RequestMediaProjection : MainUiEffect
    data class ShareLogZip(val uri: Uri) : MainUiEffect
}

class MainViewModel(application: Application) : AndroidViewModel(application) {

    private val app = application as App
    private val configRepo = app.container.configRepository
    private val modelRepo = app.container.modelCatalogRepository

    private val _uiState = MutableStateFlow(
        MainUiState(
            manifestModels = modelRepo.loadManifest().models,
            isQualcommSoc = modelRepo.isQualcommDevice(),
            isMediaTekSoc = MediaTekDevice.isCandidate(),
            qnnIncluded = BuildConfig.QNN_INCLUDED,
            hasOverlayPerm = Settings.canDrawOverlays(application),
        ),
    )
    val uiState: StateFlow<MainUiState> = _uiState.asStateFlow()

    private val _effects = MutableSharedFlow<MainUiEffect>(extraBufferCapacity = 8)
    val effects: SharedFlow<MainUiEffect> = _effects.asSharedFlow()

    private var downloadJob: Job? = null
    private var lastObservedCriticalTs: Long = 0L

    init {
        viewModelScope.launch {
            configRepo.ensureMigrated()
            // Perform one-time non-root-first auto-selection AFTER migration & first config read (H-V3).
            val initialCfg = configRepo.appConfigFlow.first()
            if (!initialCfg.onboarding.autoSelectedInputBackend) {
                val priv = withContext(Dispatchers.IO) { PrivilegeHelper.probeStatus(getApplication()) }
                val recommended = PrivilegeHelper.recommendDefaultBackend(priv)
                configRepo.updateAppConfig { current ->
                    if (current.onboarding.autoSelectedInputBackend) {
                        current
                    } else {
                        current.copy(
                            input = current.input.copy(backend = recommended),
                            onboarding = current.onboarding.copy(autoSelectedInputBackend = true),
                        )
                    }
                }
            }
        }
        viewModelScope.launch {
            combine(
                configRepo.appConfigFlow,
                configRepo.calibrationFlow,
                configRepo.modelPathFlow,
                AssistRuntimeBus.state,
            ) { cfg, cal, modelPath, rt ->
                Tuple4(cfg, cal, modelPath, rt)
            }.collect { (cfg, cal, modelPath, rt) ->
                // Keep logger debug flag synced even when foreground service is stopped (M-8).
                AppLogger.debugEnabled = cfg.debug.verboseLogging || cfg.debug.showDebugBoxes

                val prevPath = _uiState.value.activeModelPath
                val needsDiskCheck = prevPath != modelPath || !_uiState.value.hydrated
                val installed = if (needsDiskCheck) {
                    modelRepo.listInstalled(modelPath)
                } else {
                    _uiState.value.installedModels
                }
                val modelReady = if (needsDiskCheck) {
                    withContext(Dispatchers.IO) { !modelPath.isNullOrBlank() && File(modelPath).isFile }
                } else {
                    _uiState.value.modelReady
                }
                val activeEntry = installed.firstOrNull { it.filePath == modelPath }
                val mismatch = ModelCatalogAdvisor.checkBackendMismatch(
                    model = activeEntry,
                    backend = cfg.inference.backend,
                    qnnIncluded = BuildConfig.QNN_INCLUDED,
                )

                var nextBlocking = _uiState.value.blockingError
                val appErr = rt.lastAppError
                if (appErr != null &&
                    appErr.level == LogLevel.CRITICAL &&
                    appErr.timestampMs != lastObservedCriticalTs
                ) {
                    lastObservedCriticalTs = appErr.timestampMs
                    nextBlocking = ErrorUiMapper.map(appErr)
                }

                _uiState.update { st ->
                    st.copy(
                        config = cfg,
                        calibration = cal,
                        activeModelPath = modelPath,
                        modelReady = modelReady,
                        installedModels = installed,
                        runtime = rt,
                        benchmarkResults = if (prevPath != modelPath) emptyList() else st.benchmarkResults,
                        backendMismatchWarning = mismatch,
                        blockingError = nextBlocking,
                        hydrated = true,
                    )
                }
            }
        }
        refreshEnvironment()
    }

    fun refreshEnvironment() {
        val ctx = getApplication<Application>()
        val overlayOk = Settings.canDrawOverlays(ctx)
        viewModelScope.launch {
            val priv = withContext(Dispatchers.IO) { PrivilegeHelper.probeStatus(ctx) }
            val initialPath = configRepo.modelPathFlow.first()
            val installed = modelRepo.listInstalled(initialPath)
            // Re-read active path after acquiring modelRepo.mutex so concurrent import/download
            // cannot be clobbered with a stale `modelReady = false`.
            val livePath = configRepo.modelPathFlow.first()
            val probedModelReady = withContext(Dispatchers.IO) { !livePath.isNullOrBlank() && File(livePath).isFile }
            val (logs, hasErr) = withContext(Dispatchers.IO) { AppLogger.readTailSummary(80) }

            _uiState.update { st ->
                val effectiveReady = if (st.activeModelPath == livePath) probedModelReady else st.modelReady
                val activeEntry = installed.firstOrNull { it.filePath == st.activeModelPath }
                st.copy(
                    hasOverlayPerm = overlayOk,
                    privStatus = priv,
                    modelReady = effectiveReady,
                    installedModels = installed,
                    hasErrorLogs = hasErr,
                    recentLogsPreview = logs,
                    backendMismatchWarning = ModelCatalogAdvisor.checkBackendMismatch(
                        model = activeEntry,
                        backend = st.config.inference.backend,
                        qnnIncluded = BuildConfig.QNN_INCLUDED,
                    ),
                )
            }
        }
    }

    fun updateConfig(transform: (AppConfig) -> AppConfig) {
        viewModelScope.launch {
            configRepo.updateAppConfig(transform)
        }
    }

    fun selectInputBackend(backend: InputBackendType) {
        updateConfig { cfg ->
            cfg.copy(
                input = cfg.input.copy(backend = backend),
                onboarding = cfg.onboarding.copy(autoSelectedInputBackend = true),
            )
        }
    }

    fun setMirror(mirror: DownloadMirror) {
        _uiState.update { it.copy(selectedMirror = mirror) }
    }

    fun importModelFromUri(uri: Uri) {
        val st = _uiState.value
        if (st.modelBusy || st.benchmarkRunning || st.runtime.serviceRunning) {
            emitToast("请先停止辅助服务或等待当前任务结束")
            return
        }
        // Flip busy synchronously before launch to prevent double-tap races (H-V5).
        _uiState.update {
            it.copy(
                modelBusy = true,
                modelStatusIsError = false,
                modelStatusMessage = "正在解析并验证模型输出…",
                downloadProgress = null,
            )
        }
        viewModelScope.launch {
            try {
                val res = modelRepo.importFromUri(uri)
                val activePath = configRepo.modelPathFlow.first()
                val installed = modelRepo.listInstalled(activePath)
                val ready = withContext(Dispatchers.IO) { !activePath.isNullOrBlank() && File(activePath).isFile }
                if (res.isSuccess) {
                    val entry = res.getOrThrow()
                    _uiState.update {
                        it.copy(
                            installedModels = installed,
                            modelReady = ready,
                            modelStatusIsError = false,
                            modelStatusMessage = "已验证并导入：${entry.displayName} (${entry.sizeBytes / (1024 * 1024)} MiB)",
                        )
                    }
                } else {
                    val msg = res.exceptionOrNull()?.message ?: "导入失败"
                    _uiState.update {
                        it.copy(
                            installedModels = installed,
                            modelReady = ready,
                            modelStatusIsError = true,
                            modelStatusMessage = "导入失败：$msg",
                        )
                    }
                }
            } finally {
                _uiState.update { it.copy(modelBusy = false) }
            }
        }
    }

    fun downloadModel(remote: RemoteModelEntry) {
        val st = _uiState.value
        if (st.modelBusy || st.benchmarkRunning || st.runtime.serviceRunning) {
            emitToast("请先停止辅助服务或等待当前任务结束")
            return
        }
        val mirror = st.selectedMirror
        // Set busy synchronously before launch (H-V5).
        _uiState.update {
            it.copy(
                modelBusy = true,
                modelStatusIsError = false,
                downloadingModelId = remote.id,
                downloadProgress = 0f,
                modelStatusMessage = "正在通过 ${mirror.label} 拉取 ${remote.fileName}…",
            )
        }
        downloadJob = viewModelScope.launch {
            try {
                val res = modelRepo.downloadFromManifest(remote, mirror) { p ->
                    _uiState.update { it.copy(downloadProgress = p) }
                }
                val activePath = configRepo.modelPathFlow.first()
                val installed = modelRepo.listInstalled(activePath)
                val ready = withContext(Dispatchers.IO) { !activePath.isNullOrBlank() && File(activePath).isFile }
                if (res.isSuccess) {
                    val entry = res.getOrThrow()
                    _uiState.update {
                        it.copy(
                            installedModels = installed,
                            modelReady = ready,
                            modelStatusIsError = false,
                            modelStatusMessage = "下载并校验通过：${entry.displayName}",
                        )
                    }
                    emitToast("模型下载完成并已设为当前模型")
                } else {
                    val err = (res.exceptionOrNull() as? AppException)?.error
                        ?: AppError(ErrorCode.MODEL_DOWNLOAD_FAILED, "ModelCatalog", res.exceptionOrNull()?.message)
                    val ui = ErrorUiMapper.map(err)
                    _uiState.update {
                        it.copy(
                            installedModels = installed,
                            modelReady = ready,
                            modelStatusIsError = true,
                            modelStatusMessage = "${ui.title} [#${ui.code}]：${ui.message}",
                        )
                    }
                }
            } catch (_: CancellationException) {
                _uiState.update {
                    it.copy(modelStatusIsError = false, modelStatusMessage = "已取消模型下载")
                }
            } finally {
                _uiState.update {
                    it.copy(
                        modelBusy = false,
                        downloadingModelId = null,
                        downloadProgress = null,
                    )
                }
            }
        }
    }

    fun cancelDownload() {
        downloadJob?.cancel()
        downloadJob = null
    }

    fun selectInstalledModel(entry: InstalledModelEntry) {
        val st = _uiState.value
        if (st.runtime.serviceRunning) {
            emitToast("请先停止运行中的辅助服务再切换模型")
            return
        }
        if (st.modelBusy || st.benchmarkRunning) {
            emitToast("正在导入、下载或测速中，请稍候切换模型")
            return
        }
        viewModelScope.launch {
            if (modelRepo.selectInstalled(entry)) {
                _uiState.update {
                    it.copy(
                        modelStatusIsError = false,
                        modelStatusMessage = "已切换至：${entry.displayName}",
                    )
                }
            }
        }
    }

    fun deleteInstalledModel(entry: InstalledModelEntry) {
        viewModelScope.launch {
            val ok = modelRepo.deleteInstalled(entry)
            if (ok) {
                val activePath = configRepo.modelPathFlow.first()
                val updated = modelRepo.listInstalled(activePath)
                _uiState.update { it.copy(installedModels = updated) }
            } else {
                emitToast("无法删除当前正在使用的模型")
            }
        }
    }

    fun runBenchmark() {
        val st = _uiState.value
        if (st.runtime.serviceRunning) {
            emitToast("请先停止服务再测速")
            return
        }
        val path = st.activeModelPath
        if (path.isNullOrBlank() || !st.modelReady) {
            emitToast("请先导入或下载模型文件")
            return
        }
        if (st.benchmarkRunning || st.modelBusy) return

        // Flip synchronously before launch to prevent double-tap concurrent benchmarks (H-V5).
        _uiState.update { it.copy(benchmarkRunning = true) }
        viewModelScope.launch {
            try {
                val ctx = getApplication<Application>()
                val res = withContext(Dispatchers.IO) {
                    OnnxDetector(ctx.applicationInfo.nativeLibraryDir, ctx.cacheDir, st.config.inference.enableQnnContextCache).use {
                        it.benchmarkAll(path)
                    }
                }
                _uiState.update {
                    if (it.activeModelPath == path) it.copy(benchmarkResults = res) else it
                }
            } catch (ce: CancellationException) {
                throw ce
            } catch (t: Throwable) {
                val err = AppError(
                    code = ErrorCode.INFERENCE_BACKEND_UNAVAILABLE,
                    module = "Benchmark",
                    detail = t.message ?: t.javaClass.simpleName,
                    cause = t,
                )
                AppLogger.logError(err)
                emitToast("测速失败：${err.detail}")
            } finally {
                _uiState.update { it.copy(benchmarkRunning = false) }
            }
        }
    }

    fun grantAppOpsViaShizuku() {
        viewModelScope.launch {
            val ok = PrivilegeHelper.grantProjectMediaAndOverlayViaShizuku(getApplication())
            emitToast(if (ok) "Shizuku 已放行悬浮窗与免录屏弹窗权限" else "Shizuku 放行失败，请先确认 Shizuku 已授权")
            refreshEnvironment()
        }
    }

    fun grantAppOpsViaRoot() {
        viewModelScope.launch {
            val ok = withContext(Dispatchers.IO) {
                PrivilegeHelper.grantProjectMediaAndOverlayViaRoot(getApplication())
            }
            emitToast(if (ok) "Root 已放行悬浮窗与免录屏弹窗权限" else "Root 放行失败，请确认已授予 Root 权限")
            refreshEnvironment()
        }
    }

    fun requestStartAssist() {
        val st = _uiState.value
        if (st.modelBusy || st.benchmarkRunning) {
            emitToast("请等待模型导入/测速完成")
            return
        }
        val missing = buildList {
            if (!st.hasOverlayPerm) {
                add(
                    PreFlightIssue(
                        title = "未开启悬浮窗权限",
                        detail = "悬浮控制条与按键校准需要显示在其他应用上层",
                        action = ErrorFixAction.OPEN_OVERLAY_SETTINGS,
                    ),
                )
            }
            if (!st.modelReady) {
                add(
                    PreFlightIssue(
                        title = "尚未准备视觉模型",
                        detail = "请在「设置 → 模型与推理」一键在线拉取或导入本地 .onnx / .tflite",
                        action = ErrorFixAction.OPEN_MODEL_SETUP,
                    ),
                )
            }
            when (st.config.input.backend) {
                InputBackendType.SHIZUKU_INJECT -> if (!st.privStatus.shizukuGranted) {
                    add(
                        PreFlightIssue(
                            title = if (st.privStatus.shizukuRunning) "未授予 Shizuku 权限" else "Shizuku 服务未运行",
                            detail = "免 Root 推荐通道需要先在 Shizuku 中启动无线调试并授权速冻仔",
                            action = ErrorFixAction.OPEN_SHIZUKU,
                        ),
                    )
                }

                InputBackendType.ACCESSIBILITY_GESTURE -> if (!st.privStatus.accessibilityEnabled) {
                    add(
                        PreFlightIssue(
                            title = "未开启无障碍触控服务",
                            detail = "请在系统无障碍设置中启用「速冻仔」触控服务",
                            action = ErrorFixAction.OPEN_ACCESSIBILITY_SETTINGS,
                        ),
                    )
                }

                InputBackendType.ROOT_TOUCH_MIXER -> if (!st.privStatus.hasRoot) {
                    add(
                        PreFlightIssue(
                            title = "未获取 Root 权限",
                            detail = "当前未检测到 Root，建议一键切至免 Root（Shizuku）模式",
                            action = ErrorFixAction.SWITCH_TO_SHIZUKU,
                        ),
                    )
                }

                InputBackendType.VISUAL_ONLY -> Unit
            }
        }

        if (missing.isNotEmpty()) {
            _uiState.update { it.copy(preFlightIssues = missing) }
            return
        }

        _uiState.update { it.copy(preFlightIssues = emptyList()) }
        viewModelScope.launch {
            _effects.emit(MainUiEffect.RequestMediaProjection)
        }
    }

    fun stopAssist() {
        CombatAssistService.stop(getApplication())
    }

    fun dismissPreFlight() {
        _uiState.update { it.copy(preFlightIssues = emptyList()) }
    }

    fun dismissBlockingError() {
        _uiState.update { it.copy(blockingError = null) }
    }

    fun completeOnboarding(legalAccepted: Boolean = true) {
        updateConfig { cfg ->
            cfg.copy(
                onboarding = cfg.onboarding.copy(
                    completed = true,
                    legalAccepted = legalAccepted || cfg.onboarding.legalAccepted,
                ),
            )
        }
    }

    fun reopenOnboarding() {
        updateConfig { cfg ->
            cfg.copy(onboarding = cfg.onboarding.copy(completed = false))
        }
    }

    fun exportLogsZip() {
        viewModelScope.launch {
            val ctx = getApplication<Application>()
            val zip = withContext(Dispatchers.IO) { AppLogger.exportLogsZip(ctx) }
            if (zip == null) {
                emitToast("暂无可导出的运行日志")
                return@launch
            }
            val uri = runCatching {
                FileProvider.getUriForFile(ctx, "${ctx.packageName}.fileprovider", zip)
            }.getOrNull()
            if (uri != null) {
                _effects.emit(MainUiEffect.ShareLogZip(uri))
            } else {
                emitToast("无法生成日志分享链接")
            }
        }
    }

    fun clearLogs() {
        viewModelScope.launch {
            withContext(Dispatchers.IO) { AppLogger.clearLogs() }
            _uiState.update { it.copy(hasErrorLogs = false, recentLogsPreview = "") }
            emitToast("已清除本地日志")
        }
    }

    private val _endAxisDraft = MutableStateFlow(EndAxisDraftUiState())
    val endAxisDraft: StateFlow<EndAxisDraftUiState> = _endAxisDraft.asStateFlow()

    fun syncStrategyEndAxisDraftIfConfigChanged(activeSlotId: String?, shareCode: String, activeSlotName: String) {
        val key = "${activeSlotId.orEmpty()}::${shareCode.hashCode()}::$activeSlotName"
        _endAxisDraft.update { cur ->
            if (cur.syncedConfigKey == key) {
                cur
            } else {
                cur.copy(
                    shareCodeDraft = shareCode,
                    slotNameDraft = activeSlotName,
                    syncedConfigKey = key,
                )
            }
        }
    }

    fun updateStrategyShareCodeDraft(value: String) {
        _endAxisDraft.update { it.copy(shareCodeDraft = value) }
    }

    fun updateStrategySlotNameDraft(value: String) {
        _endAxisDraft.update { it.copy(slotNameDraft = value) }
    }

    fun openEndAxisPreview(slotId: String?, draftCode: String?) {
        _endAxisDraft.update {
            it.copy(
                previewOpen = true,
                previewSlotId = slotId,
                previewDraftCode = draftCode,
            )
        }
    }

    fun closeEndAxisPreview() {
        _endAxisDraft.update { it.copy(previewOpen = false) }
    }

    private fun emitToast(message: String) {
        viewModelScope.launch {
            _effects.emit(MainUiEffect.ShowToast(message))
        }
    }

    private data class Tuple4<A, B, C, D>(val a: A, val b: B, val c: C, val d: D)
}
