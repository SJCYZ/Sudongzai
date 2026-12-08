package com.endfield.combatassist.data

import com.endfield.combatassist.model.InferenceBackend
import com.endfield.combatassist.observability.ErrorCode
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class ModelCatalogAdvisorTest {

    private val json = Json { ignoreUnknownKeys = true }

    @Test
    fun `embedded manifest parses cleanly with six valid sha256 entries`() {
        val assetFile = File("src/main/assets/models_manifest.json")
        assertTrue("Missing assets/models_manifest.json", assetFile.isFile)
        val manifest = json.decodeFromString<ModelManifest>(assetFile.readText())
        assertEquals(6, manifest.models.size)
        assertEquals(
            listOf("autofightv13_640x320_mtk_fp32.tflite"),
            manifest.models.filter { it.localImportOnly }.map { it.fileName },
        )
        for (m in manifest.models) {
            assertEquals("Expected 64-char sha256 for ${m.id}", 64, m.sha256.length)
            assertTrue(m.sizeBytes > 0L)
        }
    }

    @Test
    fun `recommends qnn w8a16 for qualcomm qnn build and fp16 for standard build`() {
        val manifest = json.decodeFromString<ModelManifest>(
            File("src/main/assets/models_manifest.json").readText(),
        ).models

        val dimensity = ModelCatalogAdvisor.recommendEntry(manifest, false, false, isMediaTekSoc = true)
        assertEquals(ModelVariant.TFLITE, dimensity?.variant)

        val qnnPhone = ModelCatalogAdvisor.recommendEntry(manifest, isQualcommSoc = true, qnnIncluded = true, isTabletAspect = false)
        assertEquals("autofightv13_640x320_qnn_w8a16", qnnPhone?.id)

        val qnnTablet = ModelCatalogAdvisor.recommendEntry(manifest, isQualcommSoc = true, qnnIncluded = true, isTabletAspect = true)
        assertEquals("autofightv13_640x384_qnn_w8a16", qnnTablet?.id)

        val stdPhone = ModelCatalogAdvisor.recommendEntry(manifest, isQualcommSoc = true, qnnIncluded = false, isTabletAspect = false)
        assertEquals("autofightv13_640x320_fp16", stdPhone?.id)

        val nonQcomTablet = ModelCatalogAdvisor.recommendEntry(manifest, isQualcommSoc = false, qnnIncluded = true, isTabletAspect = true)
        assertEquals("autofightv13_640x384_fp16", nonQcomTablet?.id)
    }

    @Test
    fun `detects mismatched backend and variant combinations`() {
        val w8a16 = InstalledModelEntry("a".repeat(64), "m_qnn_w8a16.onnx", "w8a16", ModelVariant.QNN_W8A16, 640, 320, 9_000_000L, "/m.onnx")
        val fp32 = InstalledModelEntry("b".repeat(64), "autofightv13.onnx", "fp32", ModelVariant.FP32, 640, 640, 37_000_000L, "/m2.onnx")

        val lite = fp32.copy(filePath = "/m.tflite", variant = ModelVariant.TFLITE)
        assertNull(ModelCatalogAdvisor.checkBackendMismatch(lite, InferenceBackend.MEDIATEK_NPU, false))
        assertNotNull(ModelCatalogAdvisor.checkBackendMismatch(fp32, InferenceBackend.MEDIATEK_NPU, false))
        assertNotNull(ModelCatalogAdvisor.checkBackendMismatch(lite, InferenceBackend.WEBGPU, false))

        assertNull(ModelCatalogAdvisor.checkBackendMismatch(w8a16, InferenceBackend.QNN_HTP, qnnIncluded = true))
        assertEquals(
            ErrorCode.MODEL_BACKEND_MISMATCH,
            ModelCatalogAdvisor.checkBackendMismatch(fp32, InferenceBackend.QNN_HTP, qnnIncluded = true)?.code,
        )
        assertEquals(
            ErrorCode.MODEL_BACKEND_MISMATCH,
            ModelCatalogAdvisor.checkBackendMismatch(w8a16, InferenceBackend.WEBGPU, qnnIncluded = true)?.code,
        )
        assertNotNull(ModelCatalogAdvisor.checkBackendMismatch(w8a16, InferenceBackend.QNN_HTP, qnnIncluded = false))
    }
}
