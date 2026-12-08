package com.endfield.combatassist.observability

enum class UiErrorSeverity {
    NON_BLOCKING_BANNER, // WARN
    ACTIONABLE_CARD,     // ERROR
    BLOCKING_DIALOG,     // CRITICAL
}

enum class ErrorFixAction(val label: String) {
    OPEN_OVERLAY_SETTINGS("开启悬浮窗"),
    OPEN_SHIZUKU("打开 Shizuku"),
    SWITCH_TO_SHIZUKU("切至 Shizuku"),
    OPEN_ACCESSIBILITY_SETTINGS("开启无障碍"),
    OPEN_MODEL_SETUP("前往模型设置"),
    OPEN_TOUCH_SETTINGS("检查触控设置"),
    OPEN_CALIBRATION("去校准按键"),
    EXPORT_LOGS("导出日志"),
    RETRY_START("重新启动"),
    NONE(""),
}

data class UiErrorPresentation(
    val title: String,
    val message: String,
    val code: String,
    val severity: UiErrorSeverity,
    val primaryAction: ErrorFixAction = ErrorFixAction.NONE,
    val allowLogExport: Boolean = false,
)

/**
 * Decouples raw technical errors from user-facing Chinese copy and actionable recovery guidance.
 */
object ErrorUiMapper {

    fun map(error: AppError): UiErrorPresentation {
        val severity = when (error.level) {
            LogLevel.DEBUG, LogLevel.INFO, LogLevel.WARN -> UiErrorSeverity.NON_BLOCKING_BANNER
            LogLevel.ERROR -> UiErrorSeverity.ACTIONABLE_CARD
            LogLevel.CRITICAL -> UiErrorSeverity.BLOCKING_DIALOG
        }
        val code = error.code.code
        val detailSuffix = error.detail?.takeIf { it.isNotBlank() }?.let { "（$it）" }.orEmpty()

        return when (error.code) {
            ErrorCode.OVERLAY_PERMISSION_MISSING -> UiErrorPresentation(
                title = "缺少悬浮窗权限",
                message = "请先在系统设置中允许速冻仔显示在其他应用上层，以便展示战斗控制条与校准框。",
                code = code,
                severity = severity,
                primaryAction = ErrorFixAction.OPEN_OVERLAY_SETTINGS,
            )

            ErrorCode.TOUCH_CHANNEL_SWITCH_FAILED -> UiErrorPresentation(
                title = "触控切换失败，已切回纯视觉",
                message = "新的触控通道未能就绪，已安全降级为仅识别不点击$detailSuffix。",
                code = code,
                severity = UiErrorSeverity.NON_BLOCKING_BANNER,
                primaryAction = ErrorFixAction.OPEN_TOUCH_SETTINGS,
            )

            ErrorCode.SHIZUKU_NOT_RUNNING -> UiErrorPresentation(
                title = "Shizuku 服务未运行",
                message = "请先打开 Shizuku 并通过无线调试启动服务，再返回本应用授权即可免 Root 触控。",
                code = code,
                severity = severity,
                primaryAction = ErrorFixAction.OPEN_SHIZUKU,
            )

            ErrorCode.SHIZUKU_NOT_GRANTED -> UiErrorPresentation(
                title = "未授予 Shizuku 权限",
                message = "Shizuku 已运行，但尚未允许速冻仔访问，请点击下方按钮重新申请授权。",
                code = code,
                severity = severity,
                primaryAction = ErrorFixAction.OPEN_SHIZUKU,
            )

            ErrorCode.SHIZUKU_CHANNEL_DISCONNECTED -> UiErrorPresentation(
                title = "Shizuku 通道重连中",
                message = "触控服务连接暂时中断，正在自动恢复连接$detailSuffix。",
                code = code,
                severity = UiErrorSeverity.NON_BLOCKING_BANNER,
            )

            ErrorCode.SHIZUKU_APPOPS_FAILED -> UiErrorPresentation(
                title = "免录屏弹窗授权未生效",
                message = "Shizuku 未能自动放行录屏权限，启动时手动点击系统确认弹窗仍可正常使用。",
                code = code,
                severity = UiErrorSeverity.NON_BLOCKING_BANNER,
            )

            ErrorCode.ROOT_MIXER_START_FAILED -> UiErrorPresentation(
                title = "Root 零断触通道启动失败",
                message = "未能启动内核级触控代理，请检查 Root 授权、/dev/uinput 及音量键节点，或改用免 Root（Shizuku）模式$detailSuffix。",
                code = code,
                severity = severity,
                primaryAction = ErrorFixAction.EXPORT_LOGS,
                allowLogExport = true,
            )

            ErrorCode.ROOT_EMERGENCY_STOP -> UiErrorPresentation(
                title = "已触发音量键急停",
                message = "物理触控已完全恢复。为确保安全，辅助不会自动重连，需要时请手动重新启动。",
                code = code,
                severity = UiErrorSeverity.NON_BLOCKING_BANNER,
                primaryAction = ErrorFixAction.RETRY_START,
            )

            ErrorCode.ROOT_MIXER_EXITED -> UiErrorPresentation(
                title = "Root 触控通道已退出",
                message = "物理触控已释放，请检查设备权限或切换至 Shizuku 后手动重启。",
                code = code,
                severity = severity,
                primaryAction = ErrorFixAction.RETRY_START,
                allowLogExport = true,
            )

            ErrorCode.ACCESSIBILITY_NOT_ENABLED -> UiErrorPresentation(
                title = "未开启无障碍服务",
                message = "请在系统「无障碍」设置中启用速冻仔触控服务（Android 13+ 侧载应用需先在应用信息右上角允许受限设置）。",
                code = code,
                severity = severity,
                primaryAction = ErrorFixAction.OPEN_ACCESSIBILITY_SETTINGS,
            )

            ErrorCode.ACCESSIBILITY_GESTURE_FAILED -> UiErrorPresentation(
                title = "无障碍手势被系统打断",
                message = "当前触控并发冲突较高，如需更低延迟与大招长按稳定，建议切换至 Shizuku 或 Root 模式。",
                code = code,
                severity = UiErrorSeverity.NON_BLOCKING_BANNER,
            )

            ErrorCode.MODEL_NOT_IMPORTED -> UiErrorPresentation(
                title = "尚未准备视觉模型",
                message = "请先在「设置 → 模型与推理」一键在线拉取模型，或从本地导入 .onnx / .tflite / MaaEnd APK。",
                code = code,
                severity = severity,
                primaryAction = ErrorFixAction.OPEN_MODEL_SETUP,
            )

            ErrorCode.MODEL_FILE_INVALID -> UiErrorPresentation(
                title = "模型文件校验未通过",
                message = "所选文件无法被推理引擎加载或输出签名不匹配，已保留原有可用模型$detailSuffix。",
                code = code,
                severity = severity,
                primaryAction = ErrorFixAction.OPEN_MODEL_SETUP,
            )

            ErrorCode.MODEL_DOWNLOAD_FAILED -> UiErrorPresentation(
                title = "模型下载失败",
                message = "网络连接中断或镜像不可达，请切换下载源重试，或使用本地离线导入$detailSuffix。",
                code = code,
                severity = severity,
                primaryAction = ErrorFixAction.OPEN_MODEL_SETUP,
            )

            ErrorCode.MODEL_CHECKSUM_MISMATCH -> UiErrorPresentation(
                title = "模型完整性校验失败",
                message = "下载文件的 SHA-256 哈希与官方清单不一致，已自动丢弃以防损坏，请更换镜像重试。",
                code = code,
                severity = severity,
                primaryAction = ErrorFixAction.OPEN_MODEL_SETUP,
            )

            ErrorCode.MODEL_BACKEND_MISMATCH -> UiErrorPresentation(
                title = "模型与后端未达最佳匹配",
                message = error.detail ?: "建议骁龙 NPU (QNN) 搭配 W8A16 模型，WebGPU/通用设备搭配 FP16 模型以获得最佳帧率。",
                code = code,
                severity = UiErrorSeverity.NON_BLOCKING_BANNER,
                primaryAction = ErrorFixAction.OPEN_MODEL_SETUP,
            )

            ErrorCode.INFERENCE_BACKEND_FALLBACK -> UiErrorPresentation(
                title = "推理后端已自动降级",
                message = "首选加速后端在当前机型不可用，已自动切至备用引擎继续运行$detailSuffix。",
                code = code,
                severity = UiErrorSeverity.NON_BLOCKING_BANNER,
            )

            ErrorCode.INFERENCE_BACKEND_UNAVAILABLE -> UiErrorPresentation(
                title = "推理引擎初始化失败",
                message = "所有候选推理后端均无法加载当前模型，请导出日志排查或更换标准 FP16/FP32 模型$detailSuffix。",
                code = code,
                severity = severity,
                primaryAction = ErrorFixAction.EXPORT_LOGS,
                allowLogExport = true,
            )

            ErrorCode.QNN_CACHE_CORRUPTED -> UiErrorPresentation(
                title = "已重置 NPU 编译缓存",
                message = "检测到旧版或不兼容的 QNN 缓存，已自动清理并重新编图。",
                code = code,
                severity = UiErrorSeverity.NON_BLOCKING_BANNER,
            )

            ErrorCode.INFERENCE_FRAME_FAILED -> UiErrorPresentation(
                title = "单帧识别异常",
                message = "本帧已安全跳过并释放触控，等待下一帧恢复$detailSuffix。",
                code = code,
                severity = UiErrorSeverity.NON_BLOCKING_BANNER,
            )

            ErrorCode.INFERENCE_CIRCUIT_BREAKER -> UiErrorPresentation(
                title = "连续识别异常，已自动停止",
                message = "连续多帧识别失败触发安全熔断，辅助已停止运行。建议导出日志反馈排查$detailSuffix。",
                code = code,
                severity = severity,
                primaryAction = ErrorFixAction.EXPORT_LOGS,
                allowLogExport = true,
            )

            ErrorCode.MEDIA_PROJECTION_DENIED -> UiErrorPresentation(
                title = "未授予屏幕录制权限",
                message = "视觉识别需要读取游戏画面，请重新点击启动并在系统弹窗中允许。",
                code = code,
                severity = severity,
                primaryAction = ErrorFixAction.RETRY_START,
            )

            ErrorCode.MEDIA_PROJECTION_START_FAILED -> UiErrorPresentation(
                title = "屏幕采集启动失败",
                message = "系统未能创建录屏会话，请重新授权或重启应用后再试$detailSuffix。",
                code = code,
                severity = severity,
                primaryAction = ErrorFixAction.EXPORT_LOGS,
                allowLogExport = true,
            )

            ErrorCode.MEDIA_PROJECTION_STOPPED -> UiErrorPresentation(
                title = "系统已中断屏幕录制",
                message = "检测到系统停止了录屏投屏，辅助已安全停止，需要时请重新启动。",
                code = code,
                severity = severity,
                primaryAction = ErrorFixAction.RETRY_START,
            )

            ErrorCode.ENDAXIS_CODE_EMPTY -> UiErrorPresentation(
                title = "排轴分享码为空",
                message = "请先粘贴来自 EndAxis 排轴器的有效分享码后再启用排轴模式。",
                code = code,
                severity = UiErrorSeverity.NON_BLOCKING_BANNER,
            )

            ErrorCode.ENDAXIS_PARSE_FAILED -> UiErrorPresentation(
                title = "排轴分享码解析失败",
                message = "分享码格式不完整或不受支持，请重新复制完整分享码$detailSuffix。",
                code = code,
                severity = severity,
            )

            ErrorCode.CALIBRATION_NOT_DONE -> UiErrorPresentation(
                title = "尚未校准按键坐标",
                message = "首次使用请先进入游戏战斗界面，点击悬浮窗「校准」对齐闪避/连携/战技等核心按钮。",
                code = code,
                severity = UiErrorSeverity.NON_BLOCKING_BANNER,
                primaryAction = ErrorFixAction.OPEN_CALIBRATION,
            )

            ErrorCode.UNCAUGHT_EXCEPTION,
            ErrorCode.UNEXPECTED_INTERNAL_ERROR -> UiErrorPresentation(
                title = "发生未预期异常",
                message = "已自动记录完整诊断日志，建议导出日志反馈以协助修复$detailSuffix。",
                code = code,
                severity = severity,
                primaryAction = ErrorFixAction.EXPORT_LOGS,
                allowLogExport = true,
            )
        }
    }
}
