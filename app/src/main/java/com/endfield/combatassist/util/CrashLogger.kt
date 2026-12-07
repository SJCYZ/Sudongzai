package com.endfield.combatassist.util

import android.content.Context
import java.io.File
import java.io.PrintWriter
import java.io.StringWriter
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

object CrashLogger {

    private const val FILE_NAME = "last_crash.txt"
    private const val MAX_CHARS = 16_384

    @Volatile
    private var installed = false

    fun install(context: Context) {
        if (installed) return
        installed = true
        val appCtx = context.applicationContext
        val previous = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, throwable ->
            record(appCtx, "UncaughtException[${thread.name}]", throwable)
            previous?.uncaughtException(thread, throwable)
        }
    }

    fun record(context: Context, tag: String, throwable: Throwable) {
        runCatching {
            val sw = StringWriter()
            throwable.printStackTrace(PrintWriter(sw))
            val ts = SimpleDateFormat("yyyy-MM-dd HH:mm:ss.SSS", Locale.US).format(Date())
            val body = buildString {
                append("[$ts] $tag\n")
                append(sw.toString())
            }.take(MAX_CHARS)
            File(context.filesDir, FILE_NAME).writeText(body, Charsets.UTF_8)
        }
    }

    fun read(context: Context): String? = runCatching {
        val f = File(context.filesDir, FILE_NAME)
        if (f.isFile && f.length() > 0L) f.readText(Charsets.UTF_8) else null
    }.getOrNull()

    fun clear(context: Context) {
        runCatching {
            File(context.filesDir, FILE_NAME).delete()
        }
    }
}
