package com.endfield.combatassist.data

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import android.system.Os
import android.system.OsConstants
import com.endfield.combatassist.model.InferenceBackend
import com.endfield.combatassist.vision.OnnxDetector
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.io.File
import java.io.FilterInputStream
import java.io.InputStream
import java.io.OutputStream
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.security.DigestOutputStream
import java.security.MessageDigest
import java.util.zip.ZipInputStream

object ModelImporter {
    private const val ONNX_ENTRY_SUFFIX = "autofightv13.onnx"
    private const val PI_ZIP_ENTRY = "assets/pi.zip"
    private val versionedModelName = Regex("autofightv13-[0-9a-f]{64}\\.onnx")
    private val importLock = Mutex()

    data class ImportResult(
        val success: Boolean,
        val outputPath: String? = null,
        val sizeBytes: Long = 0L,
        val message: String,
    )

    suspend fun importFromUri(context: Context, uri: Uri): ImportResult = importLock.withLock {
        try {
            val dir = File(context.filesDir, "models")
            check(dir.mkdirs() || dir.isDirectory) { "无法创建模型目录" }
            // A terminated process may leave an uncommitted staging file.
            dir.listFiles()?.filter { it.name.startsWith("import-") && it.name.endsWith(".tmp") }
                ?.forEach { it.delete() }

            val displayName = resolveDisplayName(context, uri)
            val installed = context.contentResolver.openInputStream(uri)?.use { input ->
                stageModel(input, displayName, dir) { staged ->
                    OnnxDetector(context.applicationInfo.nativeLibraryDir).use { detector ->
                        detector.loadModel(staged.absolutePath, InferenceBackend.AUTO).getOrThrow()
                    }
                }
            } ?: error("无法打开所选文件")

            val directoryFd = Os.open(dir.path, OsConstants.O_RDONLY, 0)
            try {
                Os.fsync(directoryFd)
            } finally {
                Os.close(directoryFd)
            }
            val previous = ConfigRepository(context).activateModelPath(installed.absolutePath)
            // Only prune after DataStore has committed. Keep the last working model as well.
            dir.listFiles()?.filter { it.name == ONNX_ENTRY_SUFFIX || versionedModelName.matches(it.name) }
                ?.filter { it != installed && it.absolutePath != previous }
                ?.forEach { it.delete() }
            ImportResult(
                success = true,
                outputPath = installed.absolutePath,
                sizeBytes = installed.length(),
                message = "模型已验证并导入 (${installed.length() / (1024 * 1024)} MB)",
            )
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (e: LinkageError) {
            ImportResult(success = false, message = "无法加载推理运行库: ${e.message ?: e.javaClass.simpleName}")
        } catch (e: Exception) {
            ImportResult(success = false, message = "导入失败: ${e.message ?: e.javaClass.simpleName}")
        }
    }

    internal fun stageModel(
        input: InputStream,
        fileNameHint: String?,
        directory: File,
        validate: (File) -> Unit,
    ): File {
        val stagingFile = File.createTempFile("import-", ".tmp", directory)
        try {
            val digest = MessageDigest.getInstance("SHA-256")
            stagingFile.outputStream().use { fileOut ->
                val output = DigestOutputStream(fileOut, digest)
                check(extractModel(input, fileNameHint, output)) {
                    "未找到非空的 $ONNX_ENTRY_SUFFIX（支持 .onnx、MaaEnd APK 或 pi.zip）"
                }
                fileOut.fd.sync()
            }
            validate(stagingFile)
            val hash = digest.digest().joinToString("") { "%02x".format(it) }
            val installed = File(directory, "autofightv13-$hash.onnx")
            Files.move(
                stagingFile.toPath(), installed.toPath(),
                StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING,
            )
            return installed
        } finally {
            stagingFile.delete()
        }
    }

    /** Extract just the selected model. The caller owns both streams. */
    private fun extractModel(input: InputStream, fileNameHint: String?, output: OutputStream): Boolean {
        if (fileNameHint?.endsWith(".onnx", ignoreCase = true) == true) {
            return input.copyTo(output) > 0L
        }
        return extractArchive(input, output, allowNested = true)
    }

    private fun extractArchive(input: InputStream, output: OutputStream, allowNested: Boolean): Boolean {
        // Release each ZIP inflater without closing the enclosing APK stream.
        val borrowed = object : FilterInputStream(input) {
            override fun close() = Unit
        }
        ZipInputStream(borrowed).use { zip ->
            var entry = zip.nextEntry
            while (entry != null) {
                if (!entry.isDirectory && entry.name.substringAfterLast('/').equals(ONNX_ENTRY_SUFFIX, ignoreCase = true)) {
                    return zip.copyTo(output) > 0L
                }
                if (allowNested && entry.name.equals(PI_ZIP_ENTRY, ignoreCase = true) &&
                    extractArchive(zip, output, allowNested = false)
                ) {
                    return true
                }
                entry = zip.nextEntry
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
