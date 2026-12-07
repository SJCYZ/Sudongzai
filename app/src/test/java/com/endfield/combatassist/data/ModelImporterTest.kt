package com.endfield.combatassist.data

import org.junit.Assert.assertEquals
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
    fun `extracts autofightv13 onnx from nested pi_zip inside APK stream`() {
        val fakeModelBytes = "FAKE_ONNX_PAYLOAD_12345".toByteArray()

        val piZipBytes = ByteArrayOutputStream().apply {
            ZipOutputStream(this).use { zos ->
                zos.putNextEntry(ZipEntry("resource/model/detect/AutoFight/autofightv13.onnx"))
                zos.write(fakeModelBytes)
                zos.closeEntry()
            }
        }.toByteArray()

        val apkBytes = ByteArrayOutputStream().apply {
            ZipOutputStream(this).use { zos ->
                zos.putNextEntry(ZipEntry("AndroidManifest.xml"))
                zos.write(byteArrayOf(1, 2, 3))
                zos.closeEntry()
                zos.putNextEntry(ZipEntry("assets/pi.zip"))
                zos.write(piZipBytes)
                zos.closeEntry()
            }
        }.toByteArray()

        val outFile = tmp.newFile("imported.onnx")
        val ok = ModelImporter.importFromStream(ByteArrayInputStream(apkBytes), "MaaEnd-android-universal.apk", outFile)
        assertTrue(ok)
        assertEquals("FAKE_ONNX_PAYLOAD_12345", outFile.readText())
    }
}
