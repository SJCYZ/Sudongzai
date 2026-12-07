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
