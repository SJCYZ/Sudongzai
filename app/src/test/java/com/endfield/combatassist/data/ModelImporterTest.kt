package com.endfield.combatassist.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class ModelImporterTest {
    @get:Rule
    val tmp = TemporaryFolder()

    @Test
    fun `TFLite import uses payload format across SAF and ZIP and cleans up rejected models`() {
        val bytes = byteArrayOf(8, 0, 0, 0) + "TFL3fixture".toByteArray()
        val fromSaf = ModelImporter.stageModel(bytes.inputStream(), null, tmp.root) {
            assertEquals(ModelFormat.TFLITE, ModelFormat.detect(it))
        }
        val zipped = archive("models/autofightv13_mtk.tflite" to bytes)
        assertEquals(fromSaf, ModelImporter.stageModel(zipped.inputStream(), "model.zip", tmp.root) {})
        assertEquals("tflite", fromSaf.extension)
        assertThrows(IllegalStateException::class.java) {
            ModelImporter.stageModel(bytes.inputStream(), null, tmp.root) { error("unsupported tensors") }
        }
        assertEquals(listOf(fromSaf), tmp.root.listFiles()!!.toList())
    }

    @Test
    fun `same model gets one identity from nested APK and direct import`() {
        val modelBytes = "FAKE_ONNX_PAYLOAD_12345".toByteArray()
        val piZip = archive("resource/model/detect/AutoFight/autofightv13.onnx" to modelBytes)
        val apk = archive("AndroidManifest.xml" to byteArrayOf(1, 2, 3), "assets/pi.zip" to piZip)
        val imported = ModelImporter.stageModel(ByteArrayInputStream(apk), "MaaEnd.apk", tmp.root) {}
        val direct = ModelImporter.stageModel(modelBytes.inputStream(), "new-name.onnx", tmp.root) {}
        assertEquals(modelBytes.toList(), imported.readBytes().toList())
        assertEquals(imported, direct)
        assertEquals(listOf(imported), tmp.root.listFiles()!!.toList())
    }

    @Test
    fun `failure during validation leaves installed model intact and removes stage`() {
        val active = ModelImporter.stageModel("first".byteInputStream(), "first.onnx", tmp.root) {}
        assertThrows(IllegalStateException::class.java) {
            ModelImporter.stageModel("other".byteInputStream(), "other.onnx", tmp.root) {
                assertTrue(it.isFile)
                error("unsupported graph")
            }
        }
        assertEquals("first", active.readText())
        assertEquals(listOf(active), tmp.root.listFiles()!!.toList())
    }

    @Test
    fun `empty ONNX is rejected before validation`() {
        var validated = false
        assertThrows(IllegalStateException::class.java) {
            ModelImporter.stageModel(ByteArray(0).inputStream(), "empty.onnx", tmp.root) { validated = true }
        }
        assertFalse(validated)
        assertTrue(tmp.root.listFiles()!!.isEmpty())
    }

    @Test
    fun `rejects oversized onnx exceeding maxBytes zip bomb guard`() {
        val payload = ByteArray(1024) { 0x42 }
        val zip = archive("autofightv13.onnx" to payload)
        assertThrows(IllegalStateException::class.java) {
            ModelImporter.stageModel(
                input = ByteArrayInputStream(zip),
                fileNameHint = "bomb.zip",
                directory = tmp.root,
                maxBytes = 512L,
            ) {}
        }
        assertTrue(tmp.root.listFiles()!!.isEmpty())
    }

    @Test
    fun `supports variant onnx names windows backslashes decoy zero byte entries and magic byte sniffing`() {
        val modelBytes = "REAL_VARIANT_QNN_ONNX_MODEL".toByteArray()
        val zipWithDecoyAndBackslash = archive(
            "decoy\\autofightv13_empty.onnx" to ByteArray(0),
            "models\\autofightv13_640x320_qnn_w8a16.onnx" to modelBytes,
        )
        // Extensionless name relies on ZIP magic bytes sniffing (PK\x03\x04)
        val result = ModelImporter.stageModelWithMeta(
            input = ByteArrayInputStream(zipWithDecoyAndBackslash),
            fileNameHint = "document_without_extension",
            directory = tmp.root,
        ) {}
        assertEquals("autofightv13_640x320_qnn_w8a16.onnx", result.extractedEntryName)
        assertEquals(modelBytes.toList(), result.file.readBytes().toList())
    }

    private fun archive(vararg files: Pair<String, ByteArray>): ByteArray =
        ByteArrayOutputStream().use { output ->
            ZipOutputStream(output).use { zip ->
                for ((path, bytes) in files) {
                    zip.putNextEntry(ZipEntry(path))
                    zip.write(bytes)
                    zip.closeEntry()
                }
            }
            output.toByteArray()
        }
}
