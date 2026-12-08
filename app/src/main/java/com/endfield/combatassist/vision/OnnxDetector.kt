package com.endfield.combatassist.vision

import ai.onnxruntime.OnnxJavaType
import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtException
import ai.onnxruntime.OrtEpDevice
import ai.onnxruntime.OrtHardwareDevice
import ai.onnxruntime.OrtProvider
import ai.onnxruntime.OrtSession
import ai.onnxruntime.TensorInfo
import ai.onnxruntime.providers.NNAPIFlags
import android.os.Build
import android.system.Os
import com.endfield.combatassist.data.ModelFormat
import com.endfield.combatassist.BuildConfig
import com.endfield.combatassist.model.DetectionBox
import com.endfield.combatassist.model.DetectionLabel
import com.endfield.combatassist.model.InferenceBackend
import com.endfield.combatassist.observability.AppLogger
import com.endfield.combatassist.observability.ErrorCode
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer
import java.security.MessageDigest
import java.util.EnumSet

class OnnxDetector(
    private val nativeLibraryDir: String? = null,
    private val cacheDir: File? = null,
    private val enableQnnContextCache: Boolean = true,
) : VisionDetector {

    data class DetectResult(
        val boxes: List<DetectionBox>,
        val maxRawScore: Float,
        val capW: Int,
        val capH: Int,
        val errorCode: Int = 0,
    )

    data class BenchmarkEntry(
        val backend: InferenceBackend,
        val activeTag: String,
        val avgMs: Float,
        val fps: Float,
        val error: String? = null,
        val p50Ms: Float = 0f,
        val p95Ms: Float = 0f,
    )

    private enum class CandidateEp {
        QNN_HTP_SHMEM_STRICT,
        QNN_HTP_STRICT,
        QNN_HTP_HYBRID,
        QNN_GPU_STRICT,
        QNN_GPU_HYBRID,
        WEBGPU_NHWC_GC,
        WEBGPU_NHWC,
        WEBGPU,
        NNAPI_FP16_NO_CPU,
        NNAPI_FP16,
        XNNPACK,
        CPU,
    }

    private data class QnnDevices(
        val npu: List<OrtEpDevice> = emptyList(),
        val gpu: List<OrtEpDevice> = emptyList(),
        val all: List<OrtEpDevice> = emptyList(),
    )

    companion object {
        private const val MTK_TAG = "MediaTek-NPU (LiteRT)"
        private const val LITERT_CPU_TAG = "LiteRT-CPU"
        const val INPUT_SIZE = 640
        const val IOU_THRESHOLD = 0.45f
        const val DODGE_MIN_CONF = 0.24f

        private val qnnLock = Any()

        @Volatile
        private var qnnRegistered = false

        @Volatile
        private var qnnInitError: String? = null

        private fun ensureQnnDevices(env: OrtEnvironment, nativeLibDir: String?): QnnDevices {
            if (!BuildConfig.QNN_INCLUDED) {
                return QnnDevices()
            }
            synchronized(qnnLock) {
                if (!nativeLibDir.isNullOrBlank()) {
                    runCatching {
                        Os.setenv(
                            "ADSP_LIBRARY_PATH",
                            "$nativeLibDir;/vendor/lib64/rfsa/adsp;/vendor/dsp/cdsp;/vendor/lib/rfsa/adsp;/system/lib/rfsa/adsp;/dsp",
                            true,
                        )
                    }
                }

                val existingQnn = runCatching {
                    env.epDevices.filter { it.epName.contains("QNN", ignoreCase = true) }
                }.getOrDefault(emptyList())

                if (existingQnn.isNotEmpty()) {
                    qnnRegistered = true
                    qnnInitError = null
                } else if (!qnnRegistered) {
                    val pluginPath = nativeLibDir
                        ?.let { File(it, "libonnxruntime_providers_qnn.so") }
                        ?.takeIf { it.isFile }
                        ?.absolutePath
                        ?: "libonnxruntime_providers_qnn.so"
                    val regRes = runCatching {
                        env.registerExecutionProviderLibrary("QNNExecutionProvider", pluginPath)
                    }
                    if (regRes.isSuccess) {
                        qnnRegistered = true
                        qnnInitError = null
                    } else {
                        qnnInitError = regRes.exceptionOrNull()?.let { it.message ?: it.javaClass.simpleName }
                    }
                }
            }

            val all = runCatching {
                env.epDevices.filter { it.epName.contains("QNN", ignoreCase = true) }
            }.getOrDefault(emptyList())
            val npu = all.filter { it.device.type == OrtHardwareDevice.OrtHardwareDeviceType.NPU }
            val gpu = all.filter { it.device.type == OrtHardwareDevice.OrtHardwareDeviceType.GPU }
            return QnnDevices(npu = npu, gpu = gpu, all = all)
        }

        /**
         * Distinguishes QNN backend initialization/library failures from partial-graph op fallback
         * so broken DSP/OpenCL setup never silently falls through to 100% CPU hybrid mode.
         */
        private fun isBackendSetupFailure(t: Throwable): Boolean {
            val msg = t.message?.lowercase().orEmpty()
            return msg.contains("setupbackend") ||
                msg.contains("unable to load") ||
                msg.contains("dlopen") ||
                msg.contains("not accessible") ||
                msg.contains("createdevice") ||
                msg.contains("failed to initialize") ||
                msg.contains("createunsignedpd") ||
                msg.contains("fastrpc") ||
                msg.contains("cdsprpc") ||
                msg.contains("opencl")
        }
    }

    private val env: OrtEnvironment by lazy { OrtEnvironment.getEnvironment() }
    private var session: YoloSession? = null

    @Volatile
    override var activeBackendTag: String = "-"
        private set

    @Volatile
    var modelInputW: Int = INPUT_SIZE
        private set

    @Volatile
    var modelInputH: Int = INPUT_SIZE
        private set

    override val preferredCaptureLongSide: Int
        get() = maxOf(modelInputW, modelInputH).coerceIn(320, 1920)

    private val letterboxMeta = FloatArray(3)
    private val decodeStats = FloatArray(1)
    private var lastPreparedW: Int = 0
    private var lastPreparedH: Int = 0
    private val lock = Any()

    override fun loadModel(modelPath: String, backend: InferenceBackend): Result<String> = synchronized(lock) {
        runCatching {
            val file = File(modelPath)
            require(file.isFile && file.length() > 0L) { "模型文件不存在: $modelPath" }

            if (ModelFormat.detect(file) == ModelFormat.TFLITE) {
                return@runCatching loadLiteRt(file, backend)
            }

            val xnnThreads = (Runtime.getRuntime().availableProcessors() * 3 / 4).coerceIn(4, 6)
            val available = runCatching { OrtEnvironment.getAvailableProviders() }.getOrElse { emptySet() }
            val qnnDevices = if (backend in setOf(InferenceBackend.AUTO, InferenceBackend.QNN_HTP, InferenceBackend.QNN_GPU, InferenceBackend.WEBGPU)) {
                ensureQnnDevices(env, nativeLibraryDir)
            } else {
                QnnDevices()
            }

            val candidates = when (backend) {
                InferenceBackend.MEDIATEK_NPU -> error("天玑 NPU 需要导入 .tflite 检测模型")
                InferenceBackend.AUTO -> listOf(
                    CandidateEp.QNN_HTP_SHMEM_STRICT,
                    CandidateEp.QNN_HTP_STRICT,
                    CandidateEp.QNN_HTP_HYBRID,
                    CandidateEp.WEBGPU_NHWC_GC,
                    CandidateEp.WEBGPU_NHWC,
                    CandidateEp.WEBGPU,
                    CandidateEp.QNN_GPU_STRICT,
                    CandidateEp.QNN_GPU_HYBRID,
                    CandidateEp.NNAPI_FP16_NO_CPU,
                    CandidateEp.NNAPI_FP16,
                    CandidateEp.XNNPACK,
                    CandidateEp.CPU,
                )

                InferenceBackend.QNN_HTP -> listOf(
                    CandidateEp.QNN_HTP_SHMEM_STRICT,
                    CandidateEp.QNN_HTP_STRICT,
                    CandidateEp.QNN_HTP_HYBRID,
                    CandidateEp.WEBGPU_NHWC_GC,
                    CandidateEp.WEBGPU_NHWC,
                    CandidateEp.XNNPACK,
                    CandidateEp.CPU,
                )

                InferenceBackend.QNN_GPU -> listOf(
                    CandidateEp.QNN_GPU_STRICT,
                    CandidateEp.QNN_GPU_HYBRID,
                    CandidateEp.WEBGPU_NHWC_GC,
                    CandidateEp.WEBGPU_NHWC,
                    CandidateEp.XNNPACK,
                    CandidateEp.CPU,
                )

                InferenceBackend.WEBGPU -> listOf(
                    CandidateEp.WEBGPU_NHWC_GC,
                    CandidateEp.WEBGPU_NHWC,
                    CandidateEp.WEBGPU,
                    CandidateEp.QNN_HTP_SHMEM_STRICT,
                    CandidateEp.QNN_HTP_STRICT,
                    CandidateEp.QNN_GPU_STRICT,
                    CandidateEp.NNAPI_FP16_NO_CPU,
                    CandidateEp.XNNPACK,
                    CandidateEp.CPU,
                )

                InferenceBackend.NNAPI -> listOf(
                    CandidateEp.NNAPI_FP16_NO_CPU,
                    CandidateEp.NNAPI_FP16,
                    CandidateEp.XNNPACK,
                    CandidateEp.CPU,
                )

                InferenceBackend.CPU_XNNPACK -> listOf(
                    CandidateEp.XNNPACK,
                    CandidateEp.CPU,
                )
            }

            var lastErr: Throwable? = null
            var htpSetupFailed = false
            var gpuSetupFailed = false
            for (ep in candidates) {
                if (ep == CandidateEp.QNN_HTP_HYBRID && htpSetupFailed) continue
                if (ep == CandidateEp.QNN_GPU_HYBRID && gpuSetupFailed) continue
                if (!isProviderAvailable(ep, available, qnnDevices)) continue
                var opts: OrtSession.SessionOptions? = null
                val cacheEntryDir = resolveQnnContextCacheDir(file, ep)
                val cacheFile = cacheEntryDir?.let { File(it, "model_ctx.onnx") }
                var usingCachedCtx = false
                try {
                    usingCachedCtx = cacheFile != null && cacheFile.isFile && cacheFile.length() > 0L
                    if (cacheEntryDir != null && !usingCachedCtx) {
                        // Clean any 0-byte or stale partial sidecar files before generating (H-V2).
                        runCatching { cacheEntryDir.deleteRecursively() }
                        cacheEntryDir.mkdirs()
                    }
                    val loadPath = if (usingCachedCtx) cacheFile!!.absolutePath else file.absolutePath
                    val (builtOpts, tag) = buildSessionOptions(
                        ep = ep,
                        xnnThreads = xnnThreads,
                        available = available,
                        qnnDevices = qnnDevices,
                        qnnContextCacheFile = cacheFile,
                        generatingCache = cacheFile != null && !usingCachedCtx,
                    )
                    opts = builtOpts
                    val candidate = try {
                        openModelSession(loadPath, builtOpts)
                    } catch (cachedErr: Throwable) {
                        if (usingCachedCtx && cacheEntryDir != null) {
                            runCatching { cacheEntryDir.deleteRecursively() }
                            AppLogger.warn(
                                module = "OnnxDetector",
                                message = "Corrupted QNN context cache deleted; recompiling",
                                code = ErrorCode.QNN_CACHE_CORRUPTED,
                                fields = mapOf("cacheDir" to cacheEntryDir.name, "err" to cachedErr.message),
                            )
                            runCatching { builtOpts.close() }
                            usingCachedCtx = false
                            val (freshOpts, _) = buildSessionOptions(
                                ep = ep,
                                xnnThreads = xnnThreads,
                                available = available,
                                qnnDevices = qnnDevices,
                                qnnContextCacheFile = null,
                                generatingCache = false,
                            )
                            opts = freshOpts
                            openModelSession(file.absolutePath, freshOpts)
                        } else {
                            if (!usingCachedCtx && cacheEntryDir != null) {
                                // Delete partially generated cache directory on warmup/shape failure (H-V2).
                                runCatching { cacheEntryDir.deleteRecursively() }
                            }
                            throw cachedErr
                        }
                    }
                    if (cacheEntryDir != null && !usingCachedCtx && cacheFile != null && cacheFile.isFile) {
                        pruneQnnContextCaches(cacheEntryDir.parentFile)
                    }
                    return@runCatching activate(candidate, if (usingCachedCtx) "$tag(Cache)" else tag)
                } catch (t: Throwable) {
                    if (!usingCachedCtx && cacheEntryDir != null) {
                        runCatching { cacheEntryDir.deleteRecursively() }
                    }
                    lastErr = t
                    if (ep == CandidateEp.QNN_HTP_STRICT) {
                        htpSetupFailed = isBackendSetupFailure(t)
                    }
                    if (ep == CandidateEp.QNN_GPU_STRICT) {
                        gpuSetupFailed = isBackendSetupFailure(t)
                    }
                } finally {
                    runCatching { opts?.close() }
                }
            }
            throw lastErr ?: IllegalStateException("没有可用的推理执行器")
        }
    }

    private fun activate(candidate: YoloSession, tag: String): String {
        val old = session
        session = candidate
        modelInputW = candidate.width
        modelInputH = candidate.height
        activeBackendTag = tag
        lastPreparedW = 0
        lastPreparedH = 0
        letterboxMeta[0] = 0f
        old?.close()
        return tag
    }

    private fun loadLiteRt(file: File, backend: InferenceBackend): String {
        if (backend == InferenceBackend.MEDIATEK_NPU) {
            return activate(openLiteRt(file, npu = true), MTK_TAG)
        }
        require(backend == InferenceBackend.AUTO || backend == InferenceBackend.CPU_XNNPACK) {
            "此 .tflite 模型支持天玑 NPU、自动或 CPU 后端"
        }
        if (backend == InferenceBackend.AUTO && MediaTekDevice.isCandidate()) {
            try {
                return activate(openLiteRt(file, npu = true), MTK_TAG)
            } catch (e: Exception) {
                AppLogger.warn("LiteRT", "天玑 NPU 初始化失败，切换 LiteRT CPU: ${e.message}")
            } catch (e: LinkageError) {
                AppLogger.warn("LiteRT", "天玑 NPU 运行库加载失败，切换 LiteRT CPU: ${e.message}")
            }
        }
        return activate(openLiteRt(file, npu = false), LITERT_CPU_TAG)
    }

    private fun openLiteRt(file: File, npu: Boolean): YoloSession {
        require(!npu || MediaTekDevice.isCandidate()) { "天玑 NPU 需要 Android 12+ 联发科设备" }
        return LiteRtYoloSession.open(file, nativeLibraryDir, cacheDir, npu)
    }

    override fun isLoaded(): Boolean = synchronized(lock) { session != null }

    /**
     * Converts a locked ImageReader RGBA frame into the active session’s reusable RGB tensor.
     * Callers may close Image and release capture locks immediately after this returns.
     */
    override fun prepareFromRgba(
        rgbaBuffer: ByteBuffer,
        width: Int,
        height: Int,
        rowStride: Int,
        pixelStride: Int,
        maskNormRect: FloatArray?,
    ): Int = synchronized(lock) {
        val active = session ?: return -100
        rgbaBuffer.rewind()
        val fillPadding = width != lastPreparedW || height != lastPreparedH

        NativeVision.nativeRgbaToYoloTensor(
            rgbaBuffer = rgbaBuffer,
            width = width,
            height = height,
            rowStride = rowStride,
            pixelStride = pixelStride,
            outTensorBuffer = active.input,
            interleaved = active is LiteRtYoloSession,
            targetW = active.width,
            targetH = active.height,
            fillPadding = fillPadding,
            outLetterboxMeta = letterboxMeta,
            maskNormRect = maskNormRect,
        )
        if (letterboxMeta[0] <= 0f) {
            lastPreparedW = 0
            lastPreparedH = 0
            return letterboxMeta[0].toInt().takeIf { it != 0 } ?: -1
        }
        lastPreparedW = width
        lastPreparedH = height
        return 0
    }

    override fun runPrepared(srcW: Int, srcH: Int, confThreshold: Float): DetectResult = synchronized(lock) {
        val activeSession = session ?: return DetectResult(emptyList(), 0f, srcW, srcH, errorCode = -100)
        if (letterboxMeta[0] <= 0f) {
            val code = letterboxMeta[0].toInt().takeIf { it != 0 } ?: -1
            return DetectResult(emptyList(), 0f, srcW, srcH, errorCode = code)
        }
        return activeSession.run { output, anchors ->
            decodeOutput(output, anchors, srcW, srcH, confThreshold)
        }
    }

    private fun decodeOutput(
        directBuf: FloatBuffer,
        numAnchors: Int,
        srcW: Int,
        srcH: Int,
        confThreshold: Float,
    ): DetectResult {
        decodeStats[0] = 0f
        val decodeThreshold = minOf(confThreshold, DODGE_MIN_CONF)
        val packed = NativeVision.nativeDecodeYolo11(
            outputBuffer = directBuf,
            numClasses = DetectionLabel.entries.size,
            numAnchors = numAnchors,
            confThreshold = decodeThreshold,
            iouThreshold = IOU_THRESHOLD,
            scale = letterboxMeta[0],
            padLeft = letterboxMeta[1],
            padTop = letterboxMeta[2],
            srcW = srcW,
            srcH = srcH,
            outStats = decodeStats,
        )

        val stat = decodeStats[0]
        if (stat < 0f) {
            return DetectResult(emptyList(), 0f, srcW, srcH, errorCode = stat.toInt())
        }

        val count = packed.size / 6
        val boxes = ArrayList<DetectionBox>(count)
        for (i in 0 until count) {
            val base = i * 6
            val label = DetectionLabel.fromIndex(packed[base].toInt()) ?: continue
            val score = packed[base + 1]
            val minRequired = when (label) {
                DetectionLabel.ENEMY_ATTACK_GROUND_DODGE -> minOf(confThreshold, 0.24f)
                DetectionLabel.ENEMY_DODGE -> minOf(confThreshold, 0.26f)
                DetectionLabel.ENEMY_ATTACK_GROUND_CHARGING,
                DetectionLabel.ENEMY_ACCUMULATING_POWER -> minOf(confThreshold, 0.28f)
                else -> confThreshold
            }
            if (score < minRequired) continue
            boxes.add(
                DetectionBox(
                    label = label,
                    score = score,
                    nx1 = packed[base + 2],
                    ny1 = packed[base + 3],
                    nx2 = packed[base + 4],
                    ny2 = packed[base + 5],
                )
            )
        }
        return DetectResult(boxes, stat, srcW, srcH, errorCode = 0)
    }

    fun detectFromRgba(
        rgbaBuffer: ByteBuffer,
        width: Int,
        height: Int,
        rowStride: Int,
        pixelStride: Int,
        confThreshold: Float,
    ): DetectResult = synchronized(lock) {
        val err = prepareFromRgba(rgbaBuffer, width, height, rowStride, pixelStride)
        if (err != 0) {
            return DetectResult(emptyList(), 0f, width, height, errorCode = err)
        }
        return runPrepared(width, height, confThreshold)
    }

    /**
     * Benchmarks Hexagon QNN HTP, Adreno QNN GPU, WebGPU, NNAPI (FP16), and CPU XNNPACK independently
     * without cross-EP fallback so the user can compare true hardware latency and pick the fastest backend.
     */
    override fun benchmarkAll(modelPath: String): List<BenchmarkEntry> = synchronized(lock) {
        val file = File(modelPath)
        require(file.isFile && file.length() > 0L) { "模型文件不存在: $modelPath" }

        if (ModelFormat.detect(file) == ModelFormat.TFLITE) {
            val targets = listOf(InferenceBackend.MEDIATEK_NPU to MTK_TAG, InferenceBackend.CPU_XNNPACK to LITERT_CPU_TAG)
            return targets.map { (backend, tag) ->
                try {
                    openLiteRt(file, npu = backend == InferenceBackend.MEDIATEK_NPU).use {
                        measureSession(it, backend, tag)
                    }
                } catch (e: Exception) {
                    BenchmarkEntry(backend, "失败", Float.MAX_VALUE, 0f, e.message ?: e.javaClass.simpleName)
                } catch (e: LinkageError) {
                    BenchmarkEntry(backend, "失败", Float.MAX_VALUE, 0f, e.message ?: e.javaClass.simpleName)
                }
            }.sortedBy { it.avgMs }
        }
        val xnnThreads = (Runtime.getRuntime().availableProcessors() * 3 / 4).coerceIn(4, 6)
        val available = runCatching { OrtEnvironment.getAvailableProviders() }.getOrElse { emptySet() }
        val qnnDevices = ensureQnnDevices(env, nativeLibraryDir)

        val targets = buildList {
            if (BuildConfig.QNN_INCLUDED) {
                add(
                    InferenceBackend.QNN_HTP to listOf(
                        CandidateEp.QNN_HTP_SHMEM_STRICT,
                        CandidateEp.QNN_HTP_STRICT,
                        CandidateEp.QNN_HTP_HYBRID,
                    ),
                )
                add(
                    InferenceBackend.QNN_GPU to listOf(
                        CandidateEp.QNN_GPU_STRICT,
                        CandidateEp.QNN_GPU_HYBRID,
                    ),
                )
            }
            add(
                InferenceBackend.WEBGPU to listOf(
                    CandidateEp.WEBGPU_NHWC_GC,
                    CandidateEp.WEBGPU_NHWC,
                    CandidateEp.WEBGPU,
                ),
            )
            add(InferenceBackend.NNAPI to listOf(CandidateEp.NNAPI_FP16_NO_CPU))
            add(InferenceBackend.CPU_XNNPACK to listOf(CandidateEp.XNNPACK))
        }

        val entries = ArrayList<BenchmarkEntry>(targets.size)
        for ((backend, chain) in targets) {
            entries.add(benchmarkChain(file.absolutePath, backend, chain, xnnThreads, available, qnnDevices))
        }
        return entries.sortedWith(compareBy<BenchmarkEntry> { it.error != null }.thenBy { it.avgMs })
    }

    private fun benchmarkChain(
        modelPath: String,
        backend: InferenceBackend,
        chain: List<CandidateEp>,
        xnnThreads: Int,
        available: Set<OrtProvider>,
        qnnDevices: QnnDevices,
    ): BenchmarkEntry {
        var lastError: String? = null
        var htpSetupFailed = false
        var gpuSetupFailed = false
        for (ep in chain) {
            if (ep == CandidateEp.QNN_HTP_HYBRID && htpSetupFailed) continue
            if (ep == CandidateEp.QNN_GPU_HYBRID && gpuSetupFailed) continue
            if (!isProviderAvailable(ep, available, qnnDevices)) {
                lastError = when (ep) {
                    CandidateEp.QNN_HTP_SHMEM_STRICT,
                    CandidateEp.QNN_HTP_STRICT,
                    CandidateEp.QNN_HTP_HYBRID,
                    CandidateEp.QNN_GPU_STRICT,
                    CandidateEp.QNN_GPU_HYBRID -> qnnInitError ?: "${backend.label} 当前设备不可用"
                    else -> "${ep.name} 当前设备不可用"
                }
                continue
            }
            var opts: OrtSession.SessionOptions? = null
            var tempSession: ModelSession? = null
            try {
                val (builtOpts, tag) = buildSessionOptions(ep, xnnThreads, available, qnnDevices)
                opts = builtOpts
                val candidate = openModelSession(modelPath, builtOpts)
                tempSession = candidate
                return measureSession(candidate, backend, tag)
            } catch (t: Throwable) {
                lastError = t.message ?: t.javaClass.simpleName
                if (ep == CandidateEp.QNN_HTP_STRICT) {
                    htpSetupFailed = isBackendSetupFailure(t)
                }
                if (ep == CandidateEp.QNN_GPU_STRICT) {
                    gpuSetupFailed = isBackendSetupFailure(t)
                }
            } finally {
                runCatching { tempSession?.close() }
                runCatching { opts?.close() }
            }
        }
        return BenchmarkEntry(
            backend = backend,
            activeTag = "失败",
            avgMs = Float.MAX_VALUE,
            fps = 0f,
            error = lastError ?: "初始化失败",
        )
    }

    private fun measureSession(candidate: YoloSession, backend: InferenceBackend, tag: String): BenchmarkEntry {
        // Opening already ran one validated frame. Use the same I/O path as live inference.
        repeat(4) { candidate.run { _, _ -> Unit } }
        val samples = LongArray(30) {
            val start = System.nanoTime()
            candidate.run { _, _ -> Unit }
            System.nanoTime() - start
        }
        samples.sort()
        val avgMs = (samples.average() / 1_000_000.0).toFloat()
        val fps = if (avgMs > 0f) 1000f / avgMs else 0f
        return BenchmarkEntry(
            backend, tag, avgMs, fps,
            p50Ms = samples[(samples.size * 50 + 99) / 100 - 1] / 1_000_000f,
            p95Ms = samples[(samples.size * 95 + 99) / 100 - 1] / 1_000_000f,
        )
    }

    private fun isProviderAvailable(
        ep: CandidateEp,
        available: Set<OrtProvider>,
        qnnDevices: QnnDevices,
    ): Boolean = when (ep) {
        CandidateEp.QNN_HTP_SHMEM_STRICT,
        CandidateEp.QNN_HTP_STRICT,
        CandidateEp.QNN_HTP_HYBRID -> qnnDevices.npu.isNotEmpty() || qnnDevices.all.isNotEmpty()
        CandidateEp.QNN_GPU_STRICT,
        CandidateEp.QNN_GPU_HYBRID -> nativeLibraryDir?.let { File(it, "libQnnGpu.so").isFile } == true &&
            (qnnDevices.gpu.isNotEmpty() || qnnDevices.all.isNotEmpty() || available.contains(OrtProvider.QNN))
        CandidateEp.WEBGPU_NHWC_GC,
        CandidateEp.WEBGPU_NHWC,
        CandidateEp.WEBGPU -> available.isEmpty() || available.contains(OrtProvider.WEBGPU)
        CandidateEp.NNAPI_FP16_NO_CPU,
        CandidateEp.NNAPI_FP16 -> available.isEmpty() || available.contains(OrtProvider.NNAPI)
        CandidateEp.XNNPACK -> available.isEmpty() || available.contains(OrtProvider.XNNPACK)
        CandidateEp.CPU -> true
    }

    private fun resolveQnnContextCacheDir(modelFile: File, ep: CandidateEp): File? {
        if (!BuildConfig.QNN_INCLUDED || !enableQnnContextCache || cacheDir == null) return null
        if (ep != CandidateEp.QNN_HTP_SHMEM_STRICT && ep != CandidateEp.QNN_HTP_STRICT) return null
        val root = File(cacheDir, "qnn_ctx").apply { mkdirs() }
        val keyMaterial = "${modelFile.name}|${modelFile.length()}|${modelFile.lastModified()}|" +
            "${Build.FINGERPRINT}|${BuildConfig.VERSION_CODE}|${ep.name}|qnn_ctx_v1"
        val hash = MessageDigest.getInstance("SHA-256")
            .digest(keyMaterial.toByteArray(Charsets.UTF_8))
            .take(8)
            .joinToString("") { "%02x".format(it) }
        return File(root, "ctx_$hash")
    }

    private fun pruneQnnContextCaches(ctxRoot: File?) {
        val dirs = ctxRoot?.listFiles { f -> f.isDirectory && f.name.startsWith("ctx_") }
            ?.sortedByDescending { it.lastModified() }
            ?: return
        if (dirs.size > 4) {
            dirs.drop(4).forEach { runCatching { it.deleteRecursively() } }
        }
    }

    private fun buildSessionOptions(
        ep: CandidateEp,
        xnnThreads: Int,
        available: Set<OrtProvider>,
        qnnDevices: QnnDevices,
        qnnContextCacheFile: File? = null,
        generatingCache: Boolean = false,
    ): Pair<OrtSession.SessionOptions, String> {
        val opts = OrtSession.SessionOptions()
        try {
            opts.setExecutionMode(OrtSession.SessionOptions.ExecutionMode.SEQUENTIAL)
            opts.setOptimizationLevel(OrtSession.SessionOptions.OptLevel.ALL_OPT)
            runCatching { opts.addConfigEntry("session.intra_op.allow_spinning", "0") }
            runCatching { opts.addConfigEntry("session.inter_op.allow_spinning", "0") }

            val tag = when (ep) {
                CandidateEp.QNN_HTP_SHMEM_STRICT,
                CandidateEp.QNN_HTP_STRICT,
                CandidateEp.QNN_HTP_HYBRID -> {
                    val targetDevices = qnnDevices.npu.ifEmpty {
                        qnnDevices.all.filter { it.device.type != OrtHardwareDevice.OrtHardwareDeviceType.CPU }
                            .ifEmpty { qnnDevices.all }
                    }
                    require(targetDevices.isNotEmpty()) { "未发现可用的 QNN HTP 设备" }
                    val selected = targetDevices.take(1)
                    val preset = selected.first().epOptions
                    val qnnOpts = HashMap<String, String>()
                    if (!preset.containsKey("backend_type") && !preset.containsKey("backend_path")) {
                        val htpSo = nativeLibraryDir
                            ?.let { File(it, "libQnnHtp.so") }
                            ?.takeIf { it.isFile }
                        if (htpSo != null) {
                            qnnOpts["backend_path"] = htpSo.absolutePath
                        } else {
                            qnnOpts["backend_type"] = "htp"
                        }
                    }
                    qnnOpts["htp_performance_mode"] = "burst"
                    qnnOpts["qnn_context_priority"] = "high"
                    qnnOpts["enable_htp_fp16_precision"] = "1"
                    qnnOpts["htp_graph_finalization_optimization_mode"] =
                        if (ep == CandidateEp.QNN_HTP_SHMEM_STRICT) "3" else "2"
                    if (ep == CandidateEp.QNN_HTP_SHMEM_STRICT) {
                        qnnOpts["enable_htp_shared_memory_allocator"] = "1"
                    }
                    if (qnnContextCacheFile != null && generatingCache) {
                        runCatching {
                            opts.addConfigEntry("ep.context_enable", "1")
                            opts.addConfigEntry("ep.context_embed_mode", "0")
                            opts.addConfigEntry("ep.context_file_path", qnnContextCacheFile.absolutePath)
                        }
                    }
                    opts.addExecutionProvider(selected, qnnOpts)
                    if (ep != CandidateEp.QNN_HTP_HYBRID) {
                        opts.addConfigEntry("session.disable_cpu_ep_fallback", "1")
                        opts.setIntraOpNumThreads(1)
                    } else {
                        opts.setIntraOpNumThreads(2)
                    }
                    opts.setInterOpNumThreads(1)
                    when (ep) {
                        CandidateEp.QNN_HTP_SHMEM_STRICT -> "Hexagon-HTP-ZeroCopy"
                        CandidateEp.QNN_HTP_STRICT -> "Hexagon-HTP"
                        else -> "Hexagon-HTP*"
                    }
                }

                CandidateEp.QNN_GPU_STRICT,
                CandidateEp.QNN_GPU_HYBRID -> {
                    val gpuSo = nativeLibraryDir
                        ?.let { File(it, "libQnnGpu.so") }
                        ?.takeIf { it.isFile }
                        ?: error("未找到 libQnnGpu.so")
                    val gpuOpts = HashMap<String, String>()
                    when {
                        qnnDevices.gpu.isNotEmpty() -> {
                            val selected = qnnDevices.gpu.take(1)
                            val preset = selected.first().epOptions
                            if (!preset.containsKey("backend_type") && !preset.containsKey("backend_path")) {
                                gpuOpts["backend_path"] = gpuSo.absolutePath
                            }
                            opts.addExecutionProvider(selected, gpuOpts)
                        }
                        qnnDevices.all.isNotEmpty() && !qnnDevices.all.first().epOptions.containsKey("backend_type") -> {
                            gpuOpts["backend_path"] = gpuSo.absolutePath
                            opts.addExecutionProvider(qnnDevices.all.take(1), gpuOpts)
                        }
                        else -> {
                            gpuOpts["backend_path"] = gpuSo.absolutePath
                            opts.addQnn(gpuOpts)
                        }
                    }
                    if (ep == CandidateEp.QNN_GPU_STRICT) {
                        opts.addConfigEntry("session.disable_cpu_ep_fallback", "1")
                        opts.setIntraOpNumThreads(1)
                    } else {
                        opts.setIntraOpNumThreads(2)
                    }
                    opts.setInterOpNumThreads(1)
                    if (ep == CandidateEp.QNN_GPU_STRICT) "Adreno-QNN" else "Adreno-QNN*"
                }

                CandidateEp.WEBGPU_NHWC_GC -> {
                    opts.setIntraOpNumThreads(1)
                    opts.setInterOpNumThreads(1)
                    opts.addWebGPU(
                        mapOf(
                            "preferredLayout" to "NHWC",
                            "enableGraphCapture" to "1",
                            "storageBufferCacheMode" to "bucket",
                        )
                    )
                    "WebGPU-NHWC+GC"
                }

                CandidateEp.WEBGPU_NHWC -> {
                    opts.setIntraOpNumThreads(1)
                    opts.setInterOpNumThreads(1)
                    opts.addWebGPU(
                        mapOf(
                            "preferredLayout" to "NHWC",
                            "storageBufferCacheMode" to "bucket",
                        )
                    )
                    "WebGPU-NHWC"
                }

                CandidateEp.WEBGPU -> {
                    opts.setIntraOpNumThreads(1)
                    opts.setInterOpNumThreads(1)
                    opts.addWebGPU(emptyMap())
                    "WebGPU"
                }

                CandidateEp.NNAPI_FP16_NO_CPU -> {
                    opts.setIntraOpNumThreads(1)
                    opts.setInterOpNumThreads(1)
                    opts.addNnapi(EnumSet.of(NNAPIFlags.USE_FP16, NNAPIFlags.CPU_DISABLED))
                    "NNAPI-FP16"
                }

                CandidateEp.NNAPI_FP16 -> {
                    opts.setIntraOpNumThreads(1)
                    opts.setInterOpNumThreads(1)
                    opts.addNnapi(EnumSet.of(NNAPIFlags.USE_FP16))
                    if (available.isEmpty() || available.contains(OrtProvider.XNNPACK)) {
                        runCatching { opts.addXnnpack(mapOf("intra_op_num_threads" to xnnThreads.toString())) }
                    }
                    "NNAPI-FP16*"
                }

                CandidateEp.XNNPACK -> {
                    opts.setIntraOpNumThreads(1)
                    opts.setInterOpNumThreads(1)
                    opts.addXnnpack(mapOf("intra_op_num_threads" to xnnThreads.toString()))
                    "XNN-${xnnThreads}T"
                }

                CandidateEp.CPU -> {
                    opts.setIntraOpNumThreads(xnnThreads)
                    opts.setInterOpNumThreads(1)
                    "CPU-${xnnThreads}T"
                }
            }
            return opts to tag
        } catch (t: Throwable) {
            runCatching { opts.close() }
            throw t
        }
    }

    private fun openModelSession(path: String, options: OrtSession.SessionOptions): ModelSession {
        val ort = env.createSession(path, options)
        var candidate: ModelSession? = null
        try {
            val name = ort.inputNames.singleOrNull() ?: error("模型需要单个图像输入")
            val info = ort.inputInfo[name]?.info as? TensorInfo ?: error("图像输入必须为张量")
            require(info.type == OnnxJavaType.FLOAT) { "模型输入必须为 FP32" }
            val (width, height) = DetectorShape.inputDimensions(info.shape)
            val outputName = ort.outputNames.firstOrNull() ?: error("模型缺少检测输出")
            val out = ort.outputInfo[outputName]?.info as? TensorInfo ?: error("检测输出必须为张量")
            require(out.type == OnnxJavaType.FLOAT) {
                "模型的检测输出必须为 FP32 浮点张量（当前: ${out.type}）"
            }
            DetectorShape.validateOutput(out.shape, allowDynamic = true)
            val model = ModelSession(ort, name, outputName, width, height)
            candidate = model
            model.warmup(out)
            return model
        } catch (failure: Throwable) {
            if (candidate == null) runCatching { ort.close() } else candidate.close()
            throw failure
        }
    }

    private inner class ModelSession(
        private val ort: OrtSession,
        inputName: String,
        private val outputName: String,
        override val width: Int,
        override val height: Int,
    ) : YoloSession {
        override val input = allocateDirectFloatBuffer(3 * width * height)
        private val inputTensor = OnnxTensor.createTensor(env, input, longArrayOf(1, 3, height.toLong(), width.toLong()))
        private val inputs = mapOf(inputName to inputTensor)
        private val outputs = setOf(outputName)
        private var pinnedOutputs: Map<String, OnnxTensor> = emptyMap()
        private var pinnedBuffer: FloatBuffer? = null
        private var pinnedAnchors = 0
        private var copyBuffer: FloatBuffer? = null

        fun warmup(info: TensorInfo) {
            // Match the letterbox background during the synthetic dry run.
            val row = FloatArray(3 * width) { 114f / 255f }
            repeat(height) { input.put(row) }
            input.rewind()
            val shape = info.shape
            if (info.type == OnnxJavaType.FLOAT && shape.all { it > 0 }) {
                val anchors = shape[2].toInt()
                val buffer = allocateDirectFloatBuffer(DetectorShape.channels * anchors)
                val tensor = OnnxTensor.createTensor(env, buffer, shape)
                val binding = mapOf(outputName to tensor)
                try {
                    ort.run(inputs, binding).close()
                } catch (_: OrtException) {
                    // Some EPs can return this output only in their own allocation.
                    tensor.close()
                    run { data, _ -> validateWarmup(data) }
                    return
                } catch (failure: Throwable) {
                    tensor.close()
                    throw failure
                }
                pinnedOutputs = binding
                pinnedBuffer = buffer
                pinnedAnchors = anchors
                validateWarmup(buffer)
            } else {
                run { data, _ -> validateWarmup(data) }
            }
        }

        private fun validateWarmup(data: FloatBuffer) {
            for (i in 0 until data.limit()) {
                require(data.get(i).isFinite()) { "模型预热产生了非有限检测值" }
            }
        }

        override fun <T> run(read: (FloatBuffer, Int) -> T): T {
            val pinned = pinnedBuffer
            if (pinned != null) {
                ort.run(inputs, pinnedOutputs).use { return read(pinned, pinnedAnchors) }
            }
            ort.run(inputs, outputs).use { result ->
                val tensor = result[0] as? OnnxTensor ?: error("模型检测输出必须为张量")
                val shape = tensor.info.shape
                DetectorShape.validateOutput(shape, allowDynamic = false)
                val raw = tensor.floatBuffer ?: error("无法读取模型的浮点检测输出")
                val anchors = shape[2].toInt()
                if (raw.isDirect) return read(raw, anchors)
                val size = DetectorShape.channels * anchors
                val buffer = copyBuffer?.takeIf { it.capacity() >= size }
                    ?: allocateDirectFloatBuffer(size).also { copyBuffer = it }
                buffer.clear()
                buffer.put(raw)
                buffer.flip()
                return read(buffer, anchors)
            }
        }

        override fun close() {
            runCatching { pinnedOutputs[outputName]?.close() }
            runCatching { inputTensor.close() }
            runCatching { ort.close() }
        }
    }

    private fun allocateDirectFloatBuffer(floatCount: Int): FloatBuffer = ByteBuffer
        .allocateDirect(floatCount * Float.SIZE_BYTES)
        .order(ByteOrder.nativeOrder())
        .asFloatBuffer()

    override fun close() = synchronized(lock) {
        runCatching { session?.close() }
        session = null
        activeBackendTag = "-"
    }
}
