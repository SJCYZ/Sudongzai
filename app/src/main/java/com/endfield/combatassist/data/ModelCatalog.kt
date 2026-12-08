package com.endfield.combatassist.data

import com.endfield.combatassist.model.InferenceBackend
import com.endfield.combatassist.observability.AppError
import com.endfield.combatassist.observability.ErrorCode
import kotlinx.serialization.Serializable

@Serializable
enum class ModelVariant(val label: String) {
    QNN_W8A16("QNN W8A16 量化"),
    FP16("FP16 半精度"),
    FP32("FP32 完整精度"),
    UNKNOWN("自定义变体"),
    TFLITE("天玑 LiteRT"),
}

enum class DownloadMirror(val label: String, val prefix: String) {
    GHFAST("国内加速 1 (ghfast)", "https://ghfast.top/"),
    GHPROXY("国内加速 2 (gh-proxy)", "https://gh-proxy.com/"),
    GITHUB_DIRECT("GitHub 直连", ""),
}

@Serializable
data class RemoteModelEntry(
    val id: String,
    val fileName: String,
    val displayName: String,
    val variant: ModelVariant = ModelVariant.UNKNOWN,
    val inputW: Int = 640,
    val inputH: Int = 640,
    val sizeBytes: Long = 0L,
    val sha256: String = "",
    val recommendedBackends: List<String> = emptyList(),
    val description: String = "",
    val localImportOnly: Boolean = false,
)

@Serializable
data class ModelManifest(
    val schemaVersion: Int = 1,
    val upstreamProject: String = "",
    val license: String = "GNU AGPL-3.0",
    val baseRawUrl: String = "",
    val models: List<RemoteModelEntry> = emptyList(),
)

@Serializable
data class InstalledModelEntry(
    val sha256: String,
    val fileName: String,
    val displayName: String,
    val variant: ModelVariant = ModelVariant.UNKNOWN,
    val inputW: Int = 640,
    val inputH: Int = 640,
    val sizeBytes: Long = 0L,
    val filePath: String,
    val source: String = "local",
    val installedAtMs: Long = 0L,
)

@Serializable
internal data class ModelCatalogStore(
    val entries: List<InstalledModelEntry> = emptyList(),
)

/**
 * Pure JVM-testable variant inference, hardware recommendation, and backend compatibility checks.
 */
object ModelCatalogAdvisor {

    fun inferVariantFromName(fileName: String?): ModelVariant {
        val lower = fileName?.lowercase().orEmpty()
        return when {
            lower.endsWith(".tflite") -> ModelVariant.TFLITE
            lower.contains("w8a16") || lower.contains("qnn") || lower.contains("int8") -> ModelVariant.QNN_W8A16
            lower.contains("fp16") -> ModelVariant.FP16
            lower.contains("fp32") || lower == "autofightv13.onnx" -> ModelVariant.FP32
            else -> ModelVariant.UNKNOWN
        }
    }

    fun inferDimensionsFromName(fileName: String?): Pair<Int, Int> {
        val lower = fileName?.lowercase().orEmpty()
        val match = Regex("""(\d{3,4})x(\d{3,4})""").find(lower)
        if (match != null) {
            val w = match.groupValues[1].toIntOrNull()
            val h = match.groupValues[2].toIntOrNull()
            if (w != null && h != null && w in 128..1920 && h in 128..1920) {
                return w to h
            }
        }
        return 640 to 640
    }

    fun buildDownloadUrl(baseRawUrl: String, fileName: String, mirror: DownloadMirror): String {
        val cleanBase = if (baseRawUrl.endsWith("/")) baseRawUrl else "$baseRawUrl/"
        return "${mirror.prefix}$cleanBase$fileName"
    }

    fun recommendEntry(
        manifest: List<RemoteModelEntry>,
        isQualcommSoc: Boolean,
        qnnIncluded: Boolean,
        isTabletAspect: Boolean = false,
        isMediaTekSoc: Boolean = false,
    ): RemoteModelEntry? {
        if (manifest.isEmpty()) return null
        val preferredH = if (isTabletAspect) 384 else 320
        if (isMediaTekSoc) {
            val liteRt = manifest.filter { it.variant == ModelVariant.TFLITE }
            (liteRt.firstOrNull { it.inputH == preferredH } ?: liteRt.firstOrNull())?.let { return it }
        }
        val wantQnn = isQualcommSoc && qnnIncluded
        return manifest.firstOrNull { entry ->
            entry.inputH == preferredH &&
                if (wantQnn) entry.variant == ModelVariant.QNN_W8A16 else entry.variant == ModelVariant.FP16
        } ?: manifest.firstOrNull { entry ->
            if (wantQnn) entry.variant == ModelVariant.QNN_W8A16 else entry.variant == ModelVariant.FP16
        } ?: manifest.first()
    }

    fun checkBackendMismatch(
        model: InstalledModelEntry?,
        backend: InferenceBackend,
        qnnIncluded: Boolean,
    ): AppError? {
        if (model == null) return null
        if (!qnnIncluded && (backend == InferenceBackend.QNN_HTP || backend == InferenceBackend.QNN_GPU)) {
            return AppError(
                code = ErrorCode.MODEL_BACKEND_MISMATCH,
                module = "ModelCatalog",
                detail = "当前安装的是标准精简版（不含 QNN 运行库），请切至 WebGPU/自动，或改安装 QNN 骁龙版 APK。",
            )
        }
        return when {
            backend == InferenceBackend.MEDIATEK_NPU && !model.filePath.endsWith(".tflite", ignoreCase = true) ->
                AppError(ErrorCode.MODEL_BACKEND_MISMATCH, "ModelCatalog", "天玑 NPU 需要导入配套的 .tflite 检测模型。")

            model.filePath.endsWith(".tflite", ignoreCase = true) &&
                backend !in setOf(InferenceBackend.AUTO, InferenceBackend.MEDIATEK_NPU, InferenceBackend.CPU_XNNPACK) ->
                AppError(ErrorCode.MODEL_BACKEND_MISMATCH, "ModelCatalog", "此 .tflite 模型支持天玑 NPU、自动或 CPU 后端。")

            backend == InferenceBackend.QNN_HTP && model.variant == ModelVariant.FP32 -> AppError(
                code = ErrorCode.MODEL_BACKEND_MISMATCH,
                module = "ModelCatalog",
                detail = "当前为 FP32 模型，在 Hexagon NPU (QNN) 上编图耗时高；推荐拉取 *_qnn_w8a16.onnx 以获得数倍帧率提升。",
            )

            backend == InferenceBackend.QNN_HTP && model.variant == ModelVariant.FP16 -> AppError(
                code = ErrorCode.MODEL_BACKEND_MISMATCH,
                module = "ModelCatalog",
                detail = "当前为 FP16 模型，在 Hexagon NPU 上推荐切换为 *_qnn_w8a16.onnx 以解锁最佳 NPU 吞吐。",
            )

            (backend == InferenceBackend.WEBGPU || backend == InferenceBackend.QNN_GPU) &&
                model.variant == ModelVariant.QNN_W8A16 -> AppError(
                code = ErrorCode.MODEL_BACKEND_MISMATCH,
                module = "ModelCatalog",
                detail = "当前为 QNN W8A16 量化模型，在 GPU 后端上会额外反量化导致变慢；建议改选 *_fp16.onnx。",
            )

            else -> null
        }
    }
}
