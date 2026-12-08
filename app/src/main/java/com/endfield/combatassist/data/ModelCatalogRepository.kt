package com.endfield.combatassist.data

import android.content.Context
import android.net.Uri
import android.os.Build
import android.provider.OpenableColumns
import android.system.Os
import android.system.OsConstants
import com.endfield.combatassist.model.InferenceBackend
import com.endfield.combatassist.observability.AppError
import com.endfield.combatassist.observability.AppException
import com.endfield.combatassist.observability.AppLogger
import com.endfield.combatassist.observability.ErrorCode
import com.endfield.combatassist.vision.OnnxDetector
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.isActive
import kotlinx.coroutines.job
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.security.DigestOutputStream
import java.security.MessageDigest
import java.util.concurrent.atomic.AtomicReference

/**
 * Multi-variant model catalog manager supporting:
 * - Atomic SHA-256 staging & ONNX Runtime validation (bounded against Zip Bombs)
 * - Multiple coexisting variants (QNN W8A16 / FP16 / FP32) with catalog metadata
 * - Hardened HTTPS-only in-app download with mandatory SHA-256 verification and instant cancel
 */
class ModelCatalogRepository(
    private val context: Context,
    private val configRepository: ConfigRepository,
) {
    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
        prettyPrint = true
    }

    private val mutex = Mutex()
    private val modelsDir: File get() = File(context.filesDir, "models").apply { mkdirs() }
    private val catalogFile: File get() = File(modelsDir, "catalog.json")

    fun loadManifest(): ModelManifest = runCatching {
        context.assets.open("models_manifest.json").bufferedReader().use { reader ->
            json.decodeFromString<ModelManifest>(reader.readText())
        }
    }.getOrElse {
        AppLogger.warn("ModelCatalog", "Failed to read embedded manifest: ${it.message}")
        ModelManifest()
    }

    fun isQualcommDevice(): Boolean {
        val soc = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            "${Build.SOC_MANUFACTURER} ${Build.SOC_MODEL} ${Build.HARDWARE} ${Build.BOARD}"
        } else {
            "${Build.HARDWARE} ${Build.BOARD}"
        }.lowercase()
        return soc.contains("qualcomm") || soc.contains("qcom") || soc.contains("snapdragon") ||
            soc.contains("sm8") || soc.contains("sm7") || soc.contains("sm6") || soc.contains("kona") ||
            soc.contains("lahaina") || soc.contains("taro") || soc.contains("kalama") || soc.contains("pineapple") ||
            SUN_BOARD_REGEX.containsMatchIn(soc)
    }

    suspend fun listInstalled(activeModelPath: String? = null): List<InstalledModelEntry> = withContext(Dispatchers.IO) {
        mutex.withLock {
            val manifestBySha = loadManifest().models.associateBy { it.sha256.lowercase() }
            val store = readCatalogStore()
            val byPath = LinkedHashMap<String, InstalledModelEntry>()
            for (entry in store.entries) {
                val f = File(entry.filePath)
                if (f.isFile && f.length() > 0L) {
                    byPath[f.absolutePath] = entry.copy(sizeBytes = f.length())
                }
            }

            val diskModels = modelsDir.listFiles { f ->
                f.isFile && ModelFormat.acceptsName(f.name)
            } ?: emptyArray()
            var changed = byPath.size != store.entries.size
            for (file in diskModels) {
                if (byPath.containsKey(file.absolutePath)) continue
                val sha = computeFileSha256(file)
                val known = manifestBySha[sha]
                val (w, h) = known?.let { it.inputW to it.inputH }
                    ?: ModelCatalogAdvisor.inferDimensionsFromName(file.name)
                val entry = InstalledModelEntry(
                    sha256 = sha,
                    fileName = known?.fileName ?: file.name,
                    displayName = known?.displayName ?: formatFriendlyName(file.name, sha),
                    variant = known?.variant ?: ModelCatalogAdvisor.inferVariantFromName(file.name),
                    inputW = w,
                    inputH = h,
                    sizeBytes = file.length(),
                    filePath = file.absolutePath,
                    source = if (known != null) "manifest" else "local",
                    installedAtMs = file.lastModified(),
                )
                byPath[file.absolutePath] = entry
                changed = true
            }

            if (!activeModelPath.isNullOrBlank()) {
                val activeFile = File(activeModelPath)
                if (activeFile.isFile && !byPath.containsKey(activeFile.absolutePath)) {
                    val sha = computeFileSha256(activeFile)
                    val known = manifestBySha[sha]
                    val (w, h) = known?.let { it.inputW to it.inputH }
                        ?: ModelCatalogAdvisor.inferDimensionsFromName(activeFile.name)
                    byPath[activeFile.absolutePath] = InstalledModelEntry(
                        sha256 = sha,
                        fileName = known?.fileName ?: activeFile.name,
                        displayName = known?.displayName ?: formatFriendlyName(activeFile.name, sha),
                        variant = known?.variant ?: ModelCatalogAdvisor.inferVariantFromName(activeFile.name),
                        inputW = w,
                        inputH = h,
                        sizeBytes = activeFile.length(),
                        filePath = activeFile.absolutePath,
                        source = "local",
                        installedAtMs = activeFile.lastModified(),
                    )
                    changed = true
                }
            }

            val result = byPath.values.sortedByDescending { it.installedAtMs }
            if (changed) {
                writeCatalogStore(ModelCatalogStore(result))
            }
            result
        }
    }

    suspend fun selectInstalled(entry: InstalledModelEntry): Boolean = withContext(Dispatchers.IO) {
        mutex.withLock {
            val file = File(entry.filePath)
            if (!file.isFile || file.length() <= 0L) return@withLock false
            configRepository.activateModelPath(file.absolutePath)
            AppLogger.info(
                module = "ModelCatalog",
                message = "Switched active model",
                fields = mapOf("file" to entry.fileName, "variant" to entry.variant.name),
            )
            true
        }
    }

    suspend fun deleteInstalled(entry: InstalledModelEntry): Boolean = withContext(Dispatchers.IO) {
        mutex.withLock {
            val liveActivePath = configRepository.modelPathFlow.first()
            if (entry.filePath == liveActivePath) return@withLock false
            val target = File(entry.filePath)
            val canonicalTarget = runCatching { target.canonicalFile }.getOrNull() ?: return@withLock false
            val canonicalModelsDir = runCatching { modelsDir.canonicalFile }.getOrNull() ?: return@withLock false
            if (!canonicalTarget.path.startsWith(canonicalModelsDir.path + File.separator)) {
                return@withLock false
            }
            val deleted = !canonicalTarget.exists() || canonicalTarget.delete()
            if (deleted) {
                val remaining = readCatalogStore().entries.filterNot { it.filePath == entry.filePath }
                writeCatalogStore(ModelCatalogStore(remaining))
            }
            deleted
        }
    }

    suspend fun importFromUri(uri: Uri): Result<InstalledModelEntry> = withContext(Dispatchers.IO) {
        mutex.withLock {
            runCatching {
                val dir = modelsDir
                cleanupTmpFiles(dir)
                val displayName = resolveDisplayName(uri)
                val manifestBySha = loadManifest().models.associateBy { it.sha256.lowercase() }

                var validatedW = 640
                var validatedH = 640
                val staged = context.contentResolver.openInputStream(uri)?.use { input ->
                    ModelImporter.stageModelWithMeta(input, displayName, dir) { stagedFile ->
                        // Use CPU_XNNPACK for fast (<300ms) structural/shape validation without
                        // stalling in uncached QNN HTP O3 compilation that would be discarded.
                        OnnxDetector(context.applicationInfo.nativeLibraryDir).use { detector ->
                            detector.loadModel(stagedFile.absolutePath, InferenceBackend.CPU_XNNPACK).getOrThrow()
                            validatedW = detector.modelInputW
                            validatedH = detector.modelInputH
                        }
                    }
                } ?: throw AppException(AppError(ErrorCode.MODEL_FILE_INVALID, "ModelCatalog", "无法打开所选文件"))

                fsyncDir(dir)
                val sha = staged.sha256
                val known = manifestBySha[sha.lowercase()]
                val resolvedName = known?.fileName
                    ?: listOfNotNull(staged.extractedEntryName, displayName).firstOrNull {
                        it.endsWith(".${staged.file.extension}", ignoreCase = true)
                    }
                    ?: staged.file.name
                val entry = InstalledModelEntry(
                    sha256 = sha,
                    fileName = resolvedName,
                    displayName = known?.displayName ?: formatFriendlyName(resolvedName, sha),
                    variant = known?.variant ?: ModelCatalogAdvisor.inferVariantFromName(resolvedName),
                    inputW = known?.inputW ?: validatedW,
                    inputH = known?.inputH ?: validatedH,
                    sizeBytes = staged.file.length(),
                    filePath = staged.file.absolutePath,
                    source = "local",
                    installedAtMs = System.currentTimeMillis(),
                )
                upsertCatalogEntry(entry)
                configRepository.activateModelPath(staged.file.absolutePath)
                AppLogger.info(
                    module = "ModelCatalog",
                    message = "Imported and verified model",
                    fields = mapOf("file" to entry.fileName, "variant" to entry.variant.name, "size" to entry.sizeBytes),
                )
                entry
            }.onFailure { err ->
                if (err is CancellationException) throw err
                AppLogger.logError(
                    AppError(
                        code = ErrorCode.MODEL_FILE_INVALID,
                        module = "ModelCatalog",
                        detail = err.message ?: err.javaClass.simpleName,
                        cause = err,
                    ),
                )
            }
        }
    }

    suspend fun downloadFromManifest(
        remote: RemoteModelEntry,
        mirror: DownloadMirror,
        onProgress: (Float) -> Unit,
    ): Result<InstalledModelEntry> = withContext(Dispatchers.IO) {
        mutex.withLock {
            if (!SHA256_REGEX.matches(remote.sha256)) {
                val err = AppError(
                    code = ErrorCode.MODEL_CHECKSUM_MISMATCH,
                    module = "ModelCatalog",
                    detail = "模型清单缺少合法的 64 位 SHA-256 校验值",
                )
                AppLogger.logError(err)
                return@withLock Result.failure(AppException(err))
            }

            val dir = modelsDir
            cleanupTmpFiles(dir)
            val manifest = loadManifest()
            val initialUrl = ModelCatalogAdvisor.buildDownloadUrl(manifest.baseRawUrl, remote.fileName, mirror)
            val maxBytes = if (remote.sizeBytes > 0L) remote.sizeBytes else ModelImporter.MAX_MODEL_BYTES
            val tmpFile = File.createTempFile("download-", ".tmp", dir)

            val activeConn = AtomicReference<HttpURLConnection?>(null)
            val cancelReg = currentCoroutineContext().job.invokeOnCompletion { cause ->
                if (cause is CancellationException) {
                    runCatching { activeConn.get()?.disconnect() }
                }
            }

            try {
                AppLogger.info(
                    module = "ModelCatalog",
                    message = "Downloading model",
                    fields = mapOf("id" to remote.id, "mirror" to mirror.name),
                )
                val conn = openHttpsWithRedirects(initialUrl, onConnect = { activeConn.set(it) })
                activeConn.set(conn)
                val code = conn.responseCode
                if (code !in 200..299) {
                    throw AppException(
                        AppError(ErrorCode.MODEL_DOWNLOAD_FAILED, "ModelCatalog", "HTTP $code (${mirror.label})"),
                    )
                }

                val declaredLen = conn.contentLengthLong
                if (declaredLen > maxBytes) {
                    throw AppException(
                        AppError(ErrorCode.MODEL_DOWNLOAD_FAILED, "ModelCatalog", "远端文件体积超出预期上限"),
                    )
                }
                val expectedBytes = declaredLen.takeIf { it > 0L } ?: remote.sizeBytes
                val digest = MessageDigest.getInstance("SHA-256")
                var downloaded = 0L
                val buf = ByteArray(32 * 1024)
                conn.inputStream.use { input ->
                    tmpFile.outputStream().use { fileOut ->
                        val digestOut = DigestOutputStream(fileOut, digest)
                        while (true) {
                            currentCoroutineContext().ensureActive()
                            val n = input.read(buf)
                            if (n < 0) break
                            downloaded += n
                            if (downloaded > maxBytes) {
                                throw AppException(
                                    AppError(ErrorCode.MODEL_DOWNLOAD_FAILED, "ModelCatalog", "下载流超出安全上限"),
                                )
                            }
                            digestOut.write(buf, 0, n)
                            if (expectedBytes > 0L) {
                                onProgress((downloaded.toFloat() / expectedBytes.toFloat()).coerceIn(0f, 0.96f))
                            }
                        }
                        digestOut.flush()
                        fileOut.fd.sync()
                    }
                }

                val actualSha = digest.digest().joinToString("") { "%02x".format(it) }
                if (!actualSha.equals(remote.sha256, ignoreCase = true)) {
                    throw AppException(
                        AppError(
                            code = ErrorCode.MODEL_CHECKSUM_MISMATCH,
                            module = "ModelCatalog",
                            detail = "期望 ${remote.sha256.take(12)}，实际 ${actualSha.take(12)}",
                        ),
                    )
                }

                onProgress(0.98f)
                var validatedW = remote.inputW
                var validatedH = remote.inputH
                try {
                    // Use CPU_XNNPACK for fast structural/shape validation (avoids uncached QNN compile stall).
                    OnnxDetector(context.applicationInfo.nativeLibraryDir).use { detector ->
                        detector.loadModel(tmpFile.absolutePath, InferenceBackend.CPU_XNNPACK).getOrThrow()
                        validatedW = detector.modelInputW
                        validatedH = detector.modelInputH
                    }
                } catch (valErr: Throwable) {
                    if (valErr is CancellationException) throw valErr
                    throw AppException(
                        AppError(
                            code = ErrorCode.MODEL_FILE_INVALID,
                            module = "ModelCatalog",
                            detail = valErr.message ?: valErr.javaClass.simpleName,
                            cause = valErr,
                        ),
                    )
                }

                val targetFile = File(dir, "autofightv13-$actualSha.${ModelFormat.detect(tmpFile).extension}")
                moveReplaceSafe(tmpFile, targetFile)
                fsyncDir(dir)

                val entry = InstalledModelEntry(
                    sha256 = actualSha,
                    fileName = remote.fileName,
                    displayName = remote.displayName,
                    variant = remote.variant,
                    inputW = validatedW,
                    inputH = validatedH,
                    sizeBytes = targetFile.length(),
                    filePath = targetFile.absolutePath,
                    source = mirror.name.lowercase(),
                    installedAtMs = System.currentTimeMillis(),
                )
                upsertCatalogEntry(entry)
                configRepository.activateModelPath(targetFile.absolutePath)
                onProgress(1f)
                AppLogger.info(
                    module = "ModelCatalog",
                    message = "Downloaded and verified model",
                    fields = mapOf("file" to entry.fileName, "sha" to actualSha.take(12)),
                )
                Result.success(entry)
            } catch (ce: CancellationException) {
                tmpFile.delete()
                throw ce
            } catch (ae: AppException) {
                tmpFile.delete()
                AppLogger.logError(ae.error)
                Result.failure(ae)
            } catch (t: Throwable) {
                tmpFile.delete()
                if (!currentCoroutineContext().isActive) {
                    throw CancellationException("Download cancelled", t)
                }
                val err = AppError(
                    code = ErrorCode.MODEL_DOWNLOAD_FAILED,
                    module = "ModelCatalog",
                    detail = t.message ?: t.javaClass.simpleName,
                    cause = t,
                )
                AppLogger.logError(err)
                Result.failure(AppException(err))
            } finally {
                cancelReg.dispose()
                runCatching { activeConn.get()?.disconnect() }
            }
        }
    }

    private suspend fun openHttpsWithRedirects(
        startUrl: String,
        onConnect: (HttpURLConnection) -> Unit,
    ): HttpURLConnection {
        var currentUrl = URL(startUrl)
        for (hop in 0..MAX_REDIRECT_HOPS) {
            currentCoroutineContext().ensureActive()
            if (!currentUrl.protocol.equals("https", ignoreCase = true)) {
                throw AppException(
                    AppError(ErrorCode.MODEL_DOWNLOAD_FAILED, "ModelCatalog", "仅允许 HTTPS 安全下载链接"),
                )
            }
            val conn = (currentUrl.openConnection() as HttpURLConnection).apply {
                connectTimeout = 15_000
                readTimeout = 30_000
                instanceFollowRedirects = false
                setRequestProperty("User-Agent", "Sudongzai-Android")
            }
            onConnect(conn)
            if (!currentCoroutineContext().isActive) {
                runCatching { conn.disconnect() }
                currentCoroutineContext().ensureActive()
            }
            val code = conn.responseCode
            if (code in setOf(301, 302, 303, 307, 308)) {
                val loc = conn.getHeaderField("Location")
                conn.disconnect()
                if (loc.isNullOrBlank() || hop == MAX_REDIRECT_HOPS) {
                    throw AppException(
                        AppError(ErrorCode.MODEL_DOWNLOAD_FAILED, "ModelCatalog", "重定向次数超限或目标为空"),
                    )
                }
                currentUrl = URL(currentUrl, loc)
                continue
            }
            return conn
        }
        throw AppException(AppError(ErrorCode.MODEL_DOWNLOAD_FAILED, "ModelCatalog", "重定向次数超限"))
    }

    private fun readCatalogStore(): ModelCatalogStore {
        if (!catalogFile.isFile) return ModelCatalogStore()
        return runCatching {
            json.decodeFromString<ModelCatalogStore>(catalogFile.readText(Charsets.UTF_8))
        }.getOrDefault(ModelCatalogStore())
    }

    private fun writeCatalogStore(store: ModelCatalogStore) {
        val tmp = File(modelsDir, "catalog.json.tmp")
        runCatching {
            tmp.writeText(json.encodeToString(store), Charsets.UTF_8)
            moveReplaceSafe(tmp, catalogFile)
        }.onFailure { err ->
            tmp.delete()
            AppLogger.warn("ModelCatalog", "Failed to persist catalog.json: ${err.message}")
        }
    }

    private fun moveReplaceSafe(src: File, dst: File) {
        runCatching {
            Files.move(src.toPath(), dst.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
        }.getOrElse {
            Files.move(src.toPath(), dst.toPath(), StandardCopyOption.REPLACE_EXISTING)
        }
    }

    private fun upsertCatalogEntry(entry: InstalledModelEntry) {
        val current = readCatalogStore().entries.filterNot {
            it.sha256.equals(entry.sha256, ignoreCase = true) || it.filePath == entry.filePath
        }
        writeCatalogStore(ModelCatalogStore(listOf(entry) + current))
    }

    private fun cleanupTmpFiles(dir: File) {
        dir.listFiles()?.filter { it.name.endsWith(".tmp") }?.forEach { runCatching { it.delete() } }
    }

    private fun fsyncDir(dir: File) {
        runCatching {
            val fd = Os.open(dir.path, OsConstants.O_RDONLY, 0)
            try {
                Os.fsync(fd)
            } finally {
                Os.close(fd)
            }
        }
    }

    private fun computeFileSha256(file: File): String {
        val digest = MessageDigest.getInstance("SHA-256")
        file.inputStream().use { input ->
            val buf = ByteArray(32 * 1024)
            while (true) {
                val n = input.read(buf)
                if (n < 0) break
                digest.update(buf, 0, n)
            }
        }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }

    private fun formatFriendlyName(rawName: String, sha: String): String {
        val stripped = rawName.substringBeforeLast('.', rawName)
        return if (stripped.startsWith("autofightv13-") && stripped.length > 40) {
            "autofightv13 · ${sha.take(8)}"
        } else {
            stripped
        }
    }

    private fun resolveDisplayName(uri: Uri): String? {
        context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)
            ?.use { cursor ->
                if (cursor.moveToFirst()) {
                    val idx = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                    if (idx >= 0) return cursor.getString(idx)
                }
            }
        return uri.lastPathSegment
    }

    companion object {
        private val SHA256_REGEX = Regex("^[0-9a-fA-F]{64}$")
        private val SUN_BOARD_REGEX = Regex("""\bsun\b""")
        private const val MAX_REDIRECT_HOPS = 5
    }
}
