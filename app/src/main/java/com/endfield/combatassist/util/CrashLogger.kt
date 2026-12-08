package com.endfield.combatassist.util

import android.content.Context
import com.endfield.combatassist.observability.AppError
import com.endfield.combatassist.observability.AppLogger
import com.endfield.combatassist.observability.ErrorCode
import com.endfield.combatassist.observability.LogLevel

/**
 * Compatibility facade delegating to the unified rotating [AppLogger].
 */
object CrashLogger {

    fun install(context: Context) {
        AppLogger.init(context)
    }

    fun record(context: Context, tag: String, throwable: Throwable) {
        AppLogger.init(context)
        AppLogger.logError(
            AppError(
                code = ErrorCode.UNEXPECTED_INTERNAL_ERROR,
                module = tag,
                detail = throwable.message ?: throwable.javaClass.simpleName,
                level = LogLevel.CRITICAL,
                cause = throwable,
            ),
        )
    }

    fun read(context: Context): String? {
        AppLogger.init(context)
        val recent = AppLogger.readRecentLogs(80)
        return recent.takeIf { it.isNotBlank() && AppLogger.hasErrorLogs() }
    }

    fun clear(context: Context) {
        AppLogger.init(context)
        AppLogger.clearLogs()
    }
}
