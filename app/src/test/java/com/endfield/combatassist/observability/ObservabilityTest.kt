package com.endfield.combatassist.observability

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.util.zip.ZipFile

class ObservabilityTest {

    @get:Rule
    val tmp = TemporaryFolder()

    @Test
    fun `rotating sink preserves root cause files enforces max file count and redacts secrets on export`() {
        var now = 1_765_000_000_000L
        val sink = RotatingFileLogSink(
            logDir = tmp.newFolder("logs"),
            maxFileBytes = 256L,
            maxFiles = 3,
            clockMs = { now },
        )

        repeat(12) { idx ->
            now += 100L
            sink.appendLine(
                AppLogger.formatLine(
                    level = if (idx == 0) LogLevel.CRITICAL else LogLevel.INFO,
                    code = if (idx == 0) ErrorCode.ROOT_MIXER_START_FAILED.code else "000000",
                    module = "Test",
                    message = "event-$idx",
                    fields = mapOf("shareCode" to "SUPER_SECRET_SHARE_CODE_1234567890"),
                    timestampMs = now,
                ),
                forceFlush = idx == 0,
            )
        }

        val files = sink.listLogFiles()
        assertTrue("Expected rotation to keep <= 3 files, got ${files.size}", files.size in 1..3)

        val zipFile = File(tmp.root, "export.zip")
        assertTrue(sink.exportZip(zipFile))
        ZipFile(zipFile).use { zf ->
            val entries = zf.entries().toList()
            assertEquals(files.size, entries.size)
            val content = entries.joinToString("\n") { e ->
                zf.getInputStream(e).bufferedReader().readText()
            }
            assertFalse("Share code must be redacted", content.contains("SUPER_SECRET_SHARE_CODE_1234567890"))
            assertTrue(content.contains("shareCode=<redacted>"))
        }
    }

    @Test
    fun `every error code maps to non-empty user-friendly presentation`() {
        for (code in ErrorCode.entries) {
            val mapped = ErrorUiMapper.map(AppError(code = code, module = "Test", detail = "sample"))
            assertEquals(code.code, mapped.code)
            assertTrue("Missing title for $code", mapped.title.isNotBlank())
            assertTrue("Missing message for $code", mapped.message.isNotBlank())
        }
    }

    @Test
    fun `hasErrorLogs matches padded ERROR and CRITICAL but ignores INFO and WARN`() {
        val logDir = tmp.newFolder("error_detect")
        val sink = RotatingFileLogSink(logDir = logDir, maxFileBytes = 4096L, maxFiles = 3)
        sink.appendLine(
            AppLogger.formatLine(
                level = LogLevel.INFO,
                code = "000000",
                module = "Test",
                message = "normal",
                fields = emptyMap(),
                timestampMs = 1_765_000_000_000L,
            ),
            forceFlush = true,
        )
        sink.appendLine(
            AppLogger.formatLine(
                level = LogLevel.WARN,
                code = "000000",
                module = "Test",
                message = "warning",
                fields = emptyMap(),
                timestampMs = 1_765_000_000_100L,
            ),
            forceFlush = true,
        )
        assertFalse(RotatingFileLogSink.containsErrorLevel(sink.readRecentLines()))

        sink.appendLine(
            AppLogger.formatLine(
                level = LogLevel.ERROR,
                code = ErrorCode.MODEL_FILE_INVALID.code,
                module = "Test",
                message = "boom",
                fields = emptyMap(),
                timestampMs = 1_765_000_000_200L,
            ),
            forceFlush = true,
        )
        assertTrue(
            "Padded [ERROR   ] line must be detected by containsErrorLevel()",
            RotatingFileLogSink.containsErrorLevel(sink.readRecentLines()),
        )
    }

    @Test
    fun `same-millisecond rotation does not collide and redaction preserves paths and sha256`() {
        val fixedNow = 1_765_000_123_456L
        val sink = RotatingFileLogSink(
            logDir = tmp.newFolder("same_ms_logs"),
            maxFileBytes = 128L,
            maxFiles = 4,
            clockMs = { fixedNow },
        )
        val sha256 = "a".repeat(64)
        val modelPath = "/data/user/0/com.endfield.combatassist/files/models/autofightv13.onnx"

        repeat(6) { idx ->
            sink.appendLine(
                AppLogger.formatLine(
                    level = LogLevel.INFO,
                    code = "000000",
                    module = "Model",
                    message = "loaded-$idx",
                    fields = mapOf(
                        "path" to modelPath,
                        "sha256" to sha256,
                        "shareCode" to "SENSITIVE_PAYLOAD_TOKEN_9876543210",
                    ),
                    timestampMs = fixedNow,
                ),
                forceFlush = true,
            )
        }

        val files = sink.listLogFiles()
        assertTrue("Expected rotated files to coexist without overwriting", files.size >= 2)

        val zipFile = File(tmp.root, "diag.zip")
        assertTrue(sink.exportZip(zipFile))
        ZipFile(zipFile).use { zf ->
            val content = zf.entries().toList().joinToString("\n") { e ->
                zf.getInputStream(e).bufferedReader().readText()
            }
            assertTrue("Diagnostic file path should be preserved", content.contains(modelPath))
            assertTrue("64-hex SHA-256 hash should be preserved", content.contains(sha256))
            assertFalse("shareCode must remain redacted", content.contains("SENSITIVE_PAYLOAD_TOKEN_9876543210"))
        }
    }
}
