package com.endfield.combatassist.data

import java.io.File

internal enum class ModelFormat(val extension: String) {
    ONNX("onnx"), TFLITE("tflite");

    companion object {
        fun acceptsName(name: String): Boolean =
            entries.any { name.endsWith("." + it.extension, ignoreCase = true) }

        // SAF display names are optional and validation runs before a .tmp file is renamed.
        // TFLite FlatBuffers carry their identifier after the 4-byte root table offset.
        fun detect(file: File): ModelFormat = file.inputStream().use { stream ->
            val header = ByteArray(8)
            if (stream.read(header) == header.size &&
                header[4] == 'T'.code.toByte() && header[5] == 'F'.code.toByte() &&
                header[6] == 'L'.code.toByte() && header[7] == '3'.code.toByte()
            ) TFLITE else ONNX
        }
    }
}
