package com.endfield.combatassist.observability

import android.content.Context
import android.os.Build
import android.util.Log
import java.io.BufferedOutputStream
import java.io.File
import java.io.FileOutputStream
import java.io.PrintWriter
import java.io.StringWriter
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.atomic.AtomicInteger
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/**
 * Pure JVM-testable rotating `.log` file sink.
 * Never overwrites root-cause history with a single file; enforces bounded disk usage.
 */
internal class RotatingFileLogSink(
    private val logDir: File,
    private val maxFileBytes: Long = 2L * 1024L * 1024L,
    private val maxFiles: Int = 4,
    private val clockMs: () -> Long = { System.currentTimeMillis() },
) {
    private val writeLock = Any()
    private var rotateSeq: Int = 0

    fun appendLine(line: String, forceFlush: Boolean = false) {
        synchronized(writeLock) {
            runCatching {
                if (!logDir.exists()) logDir.mkdirs()
                val target = resolveActiveFile()
                FileOutputStream(target, true).use { fos ->
                    fos.write(line.toByteArray(Charsets.UTF_8))
                    fos.write('\n'.code)
                    if (forceFlush) {
                        fos.flush()
                        runCatching { fos.fd.sync() }
                    }
                }
                pruneOldFiles()
            }
        }
    }

    fun listLogFiles(): List<File> = synchronized(writeLock) {
        val activeName = "sudongzai-${dayStamp()}.log"
        logDir.listFiles { f -> f.isFile && f.name.startsWith("sudongzai-") && f.name.endsWith(".log") }
            ?.sortedWith(
                compareByDescending<File> { it.name == activeName }
                    .thenByDescending { it.lastModified() }
                    .thenByDescending { it.name },
            )
            ?: emptyList()
    }

    fun readRecentLines(maxLines: Int = 80): String = synchronized(writeLock) {
        val files = listLogFiles()
        if (files.isEmpty()) return ""
        val collected = ArrayDeque<String>(maxLines.coerceAtLeast(1))
        for (file in files) {
            if (collected.size >= maxLines) break
            val lines = runCatching { file.readLines(Charsets.UTF_8) }.getOrDefault(emptyList())
            val needed = maxLines - collected.size
            val slice = lines.takeLast(needed)
            for (i in slice.indices.reversed()) {
                collected.addFirst(slice[i])
            }
        }
        collected.joinToString("\n")
    }

    fun clearAll() {
        synchronized(writeLock) {
            listLogFiles().forEach { runCatching { it.delete() } }
        }
    }

    fun exportZip(destZip: File): Boolean = synchronized(writeLock) {
        val files = listLogFiles()
        if (files.isEmpty()) return false
        runCatching {
            destZip.parentFile?.mkdirs()
            ZipOutputStream(BufferedOutputStream(FileOutputStream(destZip))).use { zos ->
                for (f in files) {
                    zos.putNextEntry(ZipEntry(f.name))
                    val sanitized = sanitizeLogText(f.readText(Charsets.UTF_8))
                    zos.write(sanitized.toByteArray(Charsets.UTF_8))
                    zos.closeEntry()
                }
            }
            destZip.isFile && destZip.length() > 0L
        }.getOrDefault(false)
    }

    private fun dayStamp(): String = SimpleDateFormat("yyyy-MM-dd", Locale.US).format(Date(clockMs()))

    private fun resolveActiveFile(): File {
        val day = dayStamp()
        val base = File(logDir, "sudongzai-$day.log")
        if (!base.exists() || base.length() < maxFileBytes) return base
        // Avoid same-millisecond rotation collision with monotonic suffix (M-3).
        val ts = clockMs()
        var rotated: File
        do {
            rotateSeq++
            rotated = File(logDir, "sudongzai-$day-$ts-$rotateSeq.log")
        } while (rotated.exists())
        if (!base.renameTo(rotated)) {
            runCatching { base.delete() }
        }
        return base
    }

    private fun pruneOldFiles() {
        val all = listLogFiles()
        if (all.size > maxFiles) {
            all.drop(maxFiles).forEach { runCatching { it.delete() } }
        }
    }

    companion object {
        private val SHARE_CODE_PATTERN = Regex("""(shareCode=)([^\s|]{12,})""")
        private val ERROR_LEVEL_PATTERN = Regex("""\[(ERROR\s*|CRITICAL)]""")
        private val PURE_HEX_64 = Regex("""^[0-9a-fA-F]{64}$""")
        private val LONG_TOKEN_PATTERN = Regex("""(?<![/\\])[A-Za-z0-9+/_-]{64,}={0,2}""")

        fun containsErrorLevel(logText: String): Boolean = ERROR_LEVEL_PATTERN.containsMatchIn(logText)

        fun sanitizeLogText(raw: String): String = raw
            .replace(SHARE_CODE_PATTERN, "$1<redacted>")
            .replace(LONG_TOKEN_PATTERN) { m ->
                val v = m.value
                // Keep normal filesystem paths and 64-hex SHA-256 diagnostic checksums intact (M-3).
                if (v.contains('/') || PURE_HEX_64.matches(v) || v.startsWith("autofight")) {
                    v
                } else {
                    "${v.take(12)}...<redacted:${v.length}>"
                }
            }
    }
}

/**
 * Structured, non-blocking application logger wired to the unified 6-digit ErrorCode contract.
 */
object AppLogger {

    private const val QUEUE_CAPACITY = 512
    private const val LOGCAT_TAG_PREFIX = "Sudongzai/"

    private val queue = ArrayBlockingQueue<String>(QUEUE_CAPACITY)
    private val droppedCount = AtomicInteger(0)

    @Volatile
    private var sink: RotatingFileLogSink? = null

    @Volatile
    private var initialized = false

    @Volatile
    var debugEnabled: Boolean = false

    @Volatile
    private var runtimeContextSummary: String = ""

    fun init(context: Context) {
        if (initialized) return
        synchronized(this) {
            if (initialized) return
            val appCtx = context.applicationContext
            sink = RotatingFileLogSink(File(appCtx.filesDir, "logs"))
            initialized = true

            val writerThread = Thread({
                while (true) {
                    try {
                        val line = queue.take()
                        val dropped = droppedCount.getAndSet(0)
                        if (dropped > 0) {
                            sink?.appendLine(
                                formatLine(
                                    level = LogLevel.WARN,
                                    code = "000000",
                                    module = "Logger",
                                    message = "Dropped queued log lines under load",
                                    fields = mapOf("dropped" to dropped),
                                ),
                                forceFlush = false,
                            )
                        }
                        sink?.appendLine(line, forceFlush = false)
                    } catch (_: InterruptedException) {
                        break
                    } catch (_: Throwable) {
                        // Never crash background writer thread.
                    }
                }
            }, "SudongzaiLogger").apply {
                isDaemon = true
                priority = Thread.MIN_PRIORITY
            }
            writerThread.start()

            val previous = Thread.getDefaultUncaughtExceptionHandler()
            Thread.setDefaultUncaughtExceptionHandler { thread, throwable ->
                drainQueue(forceFlush = false)
                logError(
                    AppError(
                        code = ErrorCode.UNCAUGHT_EXCEPTION,
                        module = "Uncaught[${thread.name}]",
                        detail = throwable.message ?: throwable.javaClass.simpleName,
                        level = LogLevel.CRITICAL,
                        cause = throwable,
                    ),
                )
                previous?.uncaughtException(thread, throwable)
            }

            info(
                module = "App",
                message = "Logger initialized",
                fields = mapOf(
                    "device" to "${Build.MANUFACTURER} ${Build.MODEL}",
                    "sdk" to Build.VERSION.SDK_INT,
                    "abi" to (Build.SUPPORTED_ABIS.firstOrNull() ?: "unknown"),
                ),
            )
        }
    }

    fun updateRuntimeSnapshot(summary: String) {
        runtimeContextSummary = summary
    }

    fun debug(module: String, message: String, fields: Map<String, Any?> = emptyMap()) {
        if (!debugEnabled) return
        emit(LogLevel.DEBUG, "000000", module, message, fields, null)
    }

    fun info(module: String, message: String, fields: Map<String, Any?> = emptyMap()) {
        emit(LogLevel.INFO, "000000", module, message, fields, null)
    }

    fun warn(module: String, message: String, code: ErrorCode? = null, fields: Map<String, Any?> = emptyMap()) {
        emit(LogLevel.WARN, code?.code ?: "000000", module, message, fields, null)
    }

    fun logError(error: AppError, fields: Map<String, Any?> = emptyMap()) {
        val merged = LinkedHashMap<String, Any?>(fields.size + 2)
        merged.putAll(fields)
        if (error.level == LogLevel.CRITICAL && runtimeContextSummary.isNotBlank()) {
            merged["ctx"] = runtimeContextSummary
        }
        emit(
            level = error.level,
            code = error.code.code,
            module = error.module,
            message = error.detail ?: error.code.name,
            fields = merged,
            cause = error.cause,
        )
    }

    fun drainQueue(forceFlush: Boolean = true) {
        val activeSink = sink ?: return
        val batch = ArrayList<String>()
        queue.drainTo(batch)
        for (i in batch.indices) {
            activeSink.appendLine(batch[i], forceFlush = forceFlush && i == batch.lastIndex)
        }
    }

    fun readRecentLogs(maxLines: Int = 120): String = sink?.readRecentLines(maxLines).orEmpty()

    /** Single-read helper avoiding double full-file reads on ON_RESUME (C7 + M-3). */
    fun readTailSummary(maxLines: Int = 80): Pair<String, Boolean> {
        drainQueue(forceFlush = false)
        val text = readRecentLogs(maxLines)
        return text to RotatingFileLogSink.containsErrorLevel(text)
    }

    fun hasErrorLogs(): Boolean = RotatingFileLogSink.containsErrorLevel(readRecentLogs(120))

    fun clearLogs() {
        queue.clear()
        sink?.clearAll()
    }

    fun exportLogsZip(context: Context): File? {
        val activeSink = sink ?: return null
        drainQueue(forceFlush = true)
        val exportDir = File(context.cacheDir, "log_exports").apply { mkdirs() }
        // Prune stale exported zips to keep cache bounded (M-3).
        exportDir.listFiles { f -> f.isFile && f.name.endsWith(".zip") }
            ?.sortedByDescending { it.lastModified() }
            ?.drop(2)
            ?.forEach { runCatching { it.delete() } }
        val stamp = SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US).format(Date())
        val zipFile = File(exportDir, "sudongzai-logs-$stamp.zip")
        return if (activeSink.exportZip(zipFile)) zipFile else null
    }

    internal fun formatLine(
        level: LogLevel,
        code: String,
        module: String,
        message: String,
        fields: Map<String, Any?> = emptyMap(),
        timestampMs: Long = System.currentTimeMillis(),
    ): String {
        val ts = SimpleDateFormat("yyyy-MM-dd HH:mm:ss.SSS", Locale.US).format(Date(timestampMs))
        val levelPadded = level.tag.padEnd(8, ' ')
        val modClean = module.replace('\n', ' ').trim()
        val msgClean = RotatingFileLogSink.sanitizeLogText(message.replace('\n', ' ').trim())
        val sb = StringBuilder(160)
        sb.append(ts)
            .append(" [").append(levelPadded).append("] ")
            .append('[').append(code).append("] ")
            .append('[').append(modClean).append("] ")
            .append(msgClean)
        if (fields.isNotEmpty()) {
            sb.append(" |")
            for ((k, v) in fields) {
                if (v != null) {
                    val safeV = RotatingFileLogSink.sanitizeLogText(v.toString().replace('\n', ' '))
                    sb.append(' ').append(k).append('=').append(safeV)
                }
            }
        }
        return sb.toString()
    }

    private fun emit(
        level: LogLevel,
        code: String,
        module: String,
        message: String,
        fields: Map<String, Any?>,
        cause: Throwable?,
    ) {
        val line = formatLine(level, code, module, message, fields)
        val fullPayload = if (cause != null) {
            val sw = StringWriter()
            cause.printStackTrace(PrintWriter(sw))
            "$line\n${sw.toString().trimEnd()}"
        } else {
            line
        }

        runCatching {
            val tag = (LOGCAT_TAG_PREFIX + module).take(23)
            when (level) {
                LogLevel.DEBUG -> Log.d(tag, line, cause)
                LogLevel.INFO -> Log.i(tag, line, cause)
                LogLevel.WARN -> Log.w(tag, line, cause)
                LogLevel.ERROR -> Log.e(tag, line, cause)
                LogLevel.CRITICAL -> Log.wtf(tag, line, cause)
            }
        }

        val activeSink = sink ?: return
        if (level == LogLevel.CRITICAL) {
            activeSink.appendLine(fullPayload, forceFlush = true)
            return
        }
        if (!queue.offer(fullPayload)) {
            queue.poll()
            droppedCount.incrementAndGet()
            queue.offer(fullPayload)
        }
    }
}
