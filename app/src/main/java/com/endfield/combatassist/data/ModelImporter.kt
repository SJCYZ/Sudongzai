package com.endfield.combatassist.data

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import java.io.File
import java.io.InputStream
import java.util.zip.ZipInputStream

object ModelImporter {

    private const val ONNX_ENTRY_SUFFIX = "autofightv13.onnx"
    private const val PI_ZIP_ENTRY = "assets/pi.zip"

    data class ImportResult(
        val success: Boolean,
        val outputPath: String? = null,
        val sizeBytes: Long = 0L,
        val message: String,
    )

    fun importFromUri(context: Context, uri: Uri): ImportResult {
        val displayName = resolveDisplayName(context, uri)
        val destDir = File(context.filesDir, "models").apply { mkdirs() }
        val destFile = File(destDir, "autofightv13.onnx")
        val tmpFile = File(destDir, "autofightv13.onnx.tmp")

        return runCatching {
            context.contentResolver.openInputStream(uri)?.use { input ->
                val ok = importFromStream(input, displayName, tmpFile)
                if (!ok) {
                    tmpFile.delete()
                    return@runCatching ImportResult(
                        success = false,
                        message = "未在所选文件中找到 $ONNX_ENTRY_SUFFIX（支持直接选 .onnx 或 MaaEnd APK / pi.zip）",
                    )
                }
            } ?: return@runCatching ImportResult(success = false, message = "无法打开所选文件")

            if (destFile.exists()) destFile.delete()
            check(tmpFile.renameTo(destFile)) { "保存模型文件失败" }

            ImportResult(
                success = true,
                outputPath = destFile.absolutePath,
                sizeBytes = destFile.length(),
                message = "模型已导入 (${destFile.length() / (1024 * 1024)} MB)",
            )
        }.getOrElse { e ->
            tmpFile.delete()
            ImportResult(success = false, message = "导入失败: ${e.message ?: e.javaClass.simpleName}")
        }
    }

    /**
     * Streams a direct .onnx file, a pi.zip archive, or a MaaEnd APK containing assets/pi.zip
     * without loading the entire archive into memory. Exposed internally for JVM unit testing.
     */
    internal fun importFromStream(input: InputStream, fileNameHint: String?, destFile: File): Boolean {
        val lower = fileNameHint?.lowercase().orEmpty()
        if (lower.endsWith(".onnx")) {
            destFile.outputStream().use { out -> input.copyTo(out) }
            return destFile.length() > 0L
        }

        // Treat anything else (.apk, .zip, or unknown) as a Zip stream first.
        val zipIn = ZipInputStream(input)
        while (true) {
            val entry = zipIn.nextEntry ?: break
            if (!entry.isDirectory) {
                val name = entry.name
                if (name.endsWith(ONNX_ENTRY_SUFFIX, ignoreCase = true)) {
                    destFile.outputStream().use { out -> zipIn.copyTo(out) }
                    return destFile.length() > 0L
                }
                if (name.equals(PI_ZIP_ENTRY, ignoreCase = true)) {
                    // Nested assets/pi.zip inside MaaEnd APK.
                    val nestedZip = ZipInputStream(zipIn)
                    while (true) {
                        val inner = nestedZip.nextEntry ?: break
                        if (!inner.isDirectory && inner.name.endsWith(ONNX_ENTRY_SUFFIX, ignoreCase = true)) {
                            destFile.outputStream().use { out -> nestedZip.copyTo(out) }
                            return destFile.length() > 0L
                        }
                    }
                    return false
                }
            }
        }
        return false
    }

    private fun resolveDisplayName(context: Context, uri: Uri): String? {
        context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)
            ?.use { cursor ->
                if (cursor.moveToFirst()) {
                    val idx = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                    if (idx >= 0) return cursor.getString(idx)
                }
            }
        return uri.lastPathSegment
    }
}
