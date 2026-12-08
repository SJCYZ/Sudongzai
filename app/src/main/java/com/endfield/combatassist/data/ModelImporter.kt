package com.endfield.combatassist.data

import java.io.BufferedInputStream
import java.io.File
import java.io.FilterInputStream
import java.io.InputStream
import java.io.OutputStream
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.security.DigestOutputStream
import java.security.MessageDigest
import java.util.zip.ZipInputStream

/**
 * Atomic SHA-256 model extractor with strict decompression byte & entry limits (C8)
 * and ZIP magic-byte sniffing + multi-variant ONNX archive support (H-V6).
 */
object ModelImporter {
    private const val MODEL_ENTRY_PREFIX = "autofightv13"
    private const val PI_ZIP_ENTRY = "assets/pi.zip"
    const val MAX_MODEL_BYTES: Long = 128L * 1024L * 1024L
    private const val MAX_ZIP_ENTRIES: Int = 4096

    data class StagedModel(
        val file: File,
        val sha256: String,
        val extractedEntryName: String?,
    )

    internal fun stageModel(
        input: InputStream,
        fileNameHint: String?,
        directory: File,
        maxBytes: Long = MAX_MODEL_BYTES,
        validate: (File) -> Unit,
    ): File = stageModelWithMeta(input, fileNameHint, directory, maxBytes, validate).file

    internal fun stageModelWithMeta(
        input: InputStream,
        fileNameHint: String?,
        directory: File,
        maxBytes: Long = MAX_MODEL_BYTES,
        validate: (File) -> Unit,
    ): StagedModel {
        val stagingFile = File.createTempFile("import-", ".tmp", directory)
        try {
            val digest = MessageDigest.getInstance("SHA-256")
            var extractedName: String? = null
            stagingFile.outputStream().use { fileOut ->
                val output = DigestOutputStream(fileOut, digest)
                extractedName = extractModel(input, fileNameHint, output, maxBytes)
                check(extractedName != null) {
                    "未找到视觉模型（支持 .onnx、.tflite、ZIP 或 MaaEnd APK）"
                }
                output.flush()
                fileOut.fd.sync()
            }
            validate(stagingFile)
            val hash = digest.digest().joinToString("") { "%02x".format(it) }
            val format = ModelFormat.detect(stagingFile)
            val installed = File(directory, "autofightv13-$hash.${format.extension}")
            Files.move(
                stagingFile.toPath(),
                installed.toPath(),
                StandardCopyOption.ATOMIC_MOVE,
                StandardCopyOption.REPLACE_EXISTING,
            )
            return StagedModel(installed, hash, extractedName)
        } finally {
            stagingFile.delete()
        }
    }

    /** Extract just the selected model. Returns extracted entry/file name, or null if none found. */
    private fun extractModel(
        input: InputStream,
        fileNameHint: String?,
        output: OutputStream,
        maxBytes: Long,
    ): String? {
        val buffered = if (input.markSupported()) input else BufferedInputStream(input, 16 * 1024)
        val isZip = peekIsZipHeader(buffered)
        if (!isZip || fileNameHint?.endsWith(".onnx", ignoreCase = true) == true) {
            val written = copyToWithLimit(buffered, output, maxBytes)
            return if (written > 0L) (fileNameHint ?: "model.onnx") else null
        }
        val counter = IntArray(1)
        return extractArchive(buffered, output, allowNested = true, maxBytes = maxBytes, entriesVisited = counter)
    }

    private fun peekIsZipHeader(stream: InputStream): Boolean {
        stream.mark(4)
        val header = ByteArray(4)
        var read = 0
        while (read < 4) {
            val n = stream.read(header, read, 4 - read)
            if (n < 0) break
            read += n
        }
        stream.reset()
        return read == 4 &&
            header[0] == 0x50.toByte() &&
            header[1] == 0x4B.toByte() &&
            (header[2] == 0x03.toByte() || header[2] == 0x05.toByte() || header[2] == 0x07.toByte())
    }

    private fun extractArchive(
        input: InputStream,
        output: OutputStream,
        allowNested: Boolean,
        maxBytes: Long,
        entriesVisited: IntArray,
    ): String? {
        val borrowed = object : FilterInputStream(input) {
            override fun close() = Unit
        }
        ZipInputStream(borrowed).use { zip ->
            var entry = zip.nextEntry
            while (entry != null) {
                entriesVisited[0]++
                check(entriesVisited[0] <= MAX_ZIP_ENTRIES) { "压缩包条目过多，已中止解压" }
                if (!entry.isDirectory) {
                    val norm = entry.name.replace('\\', '/')
                    val base = norm.substringAfterLast('/')
                    val lower = base.lowercase()
                    if (ModelFormat.acceptsName(lower) && (lower.startsWith(MODEL_ENTRY_PREFIX) || !allowNested)) {
                        val written = copyToWithLimit(zip, output, maxBytes)
                        if (written > 0L) return base
                    }
                    if (allowNested && norm.equals(PI_ZIP_ENTRY, ignoreCase = true)) {
                        val nested = extractArchive(zip, output, allowNested = false, maxBytes = maxBytes, entriesVisited = entriesVisited)
                        if (nested != null) return nested
                    }
                }
                entry = zip.nextEntry
            }
        }
        return null
    }

    internal fun copyToWithLimit(input: InputStream, output: OutputStream, maxBytes: Long): Long {
        val buf = ByteArray(32 * 1024)
        var total = 0L
        while (true) {
            val n = input.read(buf)
            if (n < 0) break
            total += n
            check(total <= maxBytes) { "模型体积超出安全上限 (${maxBytes / (1024 * 1024)} MiB)" }
            output.write(buf, 0, n)
        }
        return total
    }
}
