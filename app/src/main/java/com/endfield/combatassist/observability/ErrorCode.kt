package com.endfield.combatassist.observability

enum class LogLevel(val tag: String, val priority: Int) {
    DEBUG("DEBUG", 0),
    INFO("INFO", 1),
    WARN("WARN", 2),
    ERROR("ERROR", 3),
    CRITICAL("CRITICAL", 4),
}

/**
 * Unified 6-digit segmented error code contract (AABBCC):
 * - 10xxxx: Permissions & touch input (1001 generic / 1002 Shizuku / 1003 Root / 1004 Accessibility)
 * - 20xxxx: Model & inference (2001 model file & download / 2002 EP setup / 2003 frame inference)
 * - 30xxxx: Screen capture & MediaProjection
 * - 40xxxx: Combat engine, EndAxis timeline & calibration
 * - 90xxxx: System uncaught exceptions & internal errors
 */
enum class ErrorCode(val code: String, val defaultLevel: LogLevel) {
    // 10xxxx: Permissions & Touch Input
    OVERLAY_PERMISSION_MISSING("100101", LogLevel.ERROR),
    TOUCH_CHANNEL_SWITCH_FAILED("100102", LogLevel.WARN),
    SHIZUKU_NOT_RUNNING("100201", LogLevel.ERROR),
    SHIZUKU_NOT_GRANTED("100202", LogLevel.ERROR),
    SHIZUKU_CHANNEL_DISCONNECTED("100203", LogLevel.WARN),
    SHIZUKU_APPOPS_FAILED("100204", LogLevel.WARN),
    ROOT_MIXER_START_FAILED("100301", LogLevel.CRITICAL),
    ROOT_EMERGENCY_STOP("100302", LogLevel.WARN),
    ROOT_MIXER_EXITED("100303", LogLevel.ERROR),
    ACCESSIBILITY_NOT_ENABLED("100401", LogLevel.ERROR),
    ACCESSIBILITY_GESTURE_FAILED("100402", LogLevel.WARN),

    // 20xxxx: Model & Inference
    MODEL_NOT_IMPORTED("200101", LogLevel.ERROR),
    MODEL_FILE_INVALID("200102", LogLevel.ERROR),
    MODEL_DOWNLOAD_FAILED("200103", LogLevel.ERROR),
    MODEL_CHECKSUM_MISMATCH("200104", LogLevel.ERROR),
    MODEL_BACKEND_MISMATCH("200105", LogLevel.WARN),
    INFERENCE_BACKEND_FALLBACK("200201", LogLevel.WARN),
    INFERENCE_BACKEND_UNAVAILABLE("200202", LogLevel.CRITICAL),
    QNN_CACHE_CORRUPTED("200203", LogLevel.WARN),
    INFERENCE_FRAME_FAILED("200301", LogLevel.WARN),
    INFERENCE_CIRCUIT_BREAKER("200302", LogLevel.CRITICAL),

    // 30xxxx: Capture & MediaProjection
    MEDIA_PROJECTION_DENIED("300101", LogLevel.ERROR),
    MEDIA_PROJECTION_START_FAILED("300102", LogLevel.CRITICAL),
    MEDIA_PROJECTION_STOPPED("300103", LogLevel.CRITICAL),

    // 40xxxx: Engine & Timeline
    ENDAXIS_CODE_EMPTY("400101", LogLevel.WARN),
    ENDAXIS_PARSE_FAILED("400102", LogLevel.ERROR),
    CALIBRATION_NOT_DONE("400201", LogLevel.WARN),

    // 90xxxx: System & Uncaught
    UNCAUGHT_EXCEPTION("900001", LogLevel.CRITICAL),
    UNEXPECTED_INTERNAL_ERROR("900002", LogLevel.ERROR),
}

data class AppError(
    val code: ErrorCode,
    val module: String,
    val detail: String? = null,
    val level: LogLevel = code.defaultLevel,
    val cause: Throwable? = null,
    val timestampMs: Long = System.currentTimeMillis(),
) {
    val formattedTag: String get() = "[${code.code}]"
}

class AppException(val error: AppError) : RuntimeException(
    buildString {
        append(error.formattedTag)
        append(' ')
        append(error.module)
        if (!error.detail.isNullOrBlank()) {
            append(": ")
            append(error.detail)
        }
    },
    error.cause,
)
