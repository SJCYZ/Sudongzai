"""Run from the repository root with python -m unittest discover -s tools."""
from functools import partial
from pathlib import Path
import tempfile
import unittest
from unittest.mock import patch
from types import SimpleNamespace

import numpy as np
from PIL import Image

import export_qnn_models as exporter


class ExportTests(unittest.TestCase):
    def test_calibration_reader_streams_and_rewinds(self):
        produced = []

        def frames():
            for frame in exporter.generate_calibration_batches(128, 64, 3, seed=42):
                produced.append(1)
                yield frame

        # Only the optional ORT base class is replaced; the reader and frames are real.
        quantization = SimpleNamespace(CalibrationDataReader=object)
        with patch.dict("sys.modules", {"onnxruntime.quantization": quantization}):
            reader = exporter._make_calibration_reader("images", frames)
        self.assertFalse(produced)
        first = reader.get_next()["images"]
        self.assertEqual(len(produced), 1)
        self.assertEqual(first.shape, (1, 3, 64, 128))
        self.assertEqual(first.dtype, np.float32)
        self.assertTrue(np.isfinite(first).all())
        reader.get_next()
        reader.get_next()
        self.assertIsNone(reader.get_next())
        reader.rewind()
        np.testing.assert_array_equal(reader.get_next()["images"], first)

    def test_screenshot_selection_covers_both_ends(self):
        with tempfile.TemporaryDirectory() as tmp:
            directory = Path(tmp)
            for i in range(5):
                Image.new("RGB", (128, 64), (i * 40, 0, 0)).save(directory / f"{i}.png")
            generate = partial(exporter.generate_calibration_batches, 128, 64, 2, 42, directory)
            stream = generate()
            samples = [round(float(frame[0, 0, 0, 0]) * 255) for frame in stream]
            self.assertEqual(samples, [0, 160])

    def test_verification_checks_channel_count_and_type(self):
        width, height = 64, 32
        anchors = exporter.count_yolo_anchors(width, height)
        input_info = SimpleNamespace(name="images", type="tensor(float)", shape=[1, 3, height, width])
        output_info = SimpleNamespace(name="boxes", type="tensor(float)", shape=[1, 26, anchors])
        session = SimpleNamespace(
            get_inputs=lambda: [input_info],
            get_outputs=lambda: [output_info],
            run=lambda names, inputs: [np.zeros(output_info.shape, dtype=np.float32)],
        )
        ort = SimpleNamespace(SessionOptions=SimpleNamespace, InferenceSession=lambda *args, **kwargs: session)
        with tempfile.TemporaryDirectory() as tmp, patch.dict("sys.modules", {"onnxruntime": ort}):
            model = Path(tmp, "fixture.onnx")
            model.touch()
            exporter.verify_exported_model(model, width, height)
            output_info.shape[1] = 25
            with self.assertRaisesRegex(RuntimeError, "signature"):
                exporter.verify_exported_model(model, width, height)
            output_info.shape[1] = 26
            output_info.type = "tensor(float16)"
            with self.assertRaisesRegex(RuntimeError, "signature"):
                exporter.verify_exported_model(model, width, height)

    def test_cpu_session_on_generated_onnx(self):
        try:
            import onnx
            import onnxruntime
        except ImportError:
            self.skipTest("Install onnx and onnxruntime for the CPU integration test")

        from onnx import TensorProto, helper, numpy_helper

        width, height = 64, 32
        with tempfile.TemporaryDirectory() as tmp:
            model_path = Path(tmp, "fixture.onnx")
            for channels in (26, 25):
                shape = [1, channels, exporter.count_yolo_anchors(width, height)]
                constant = numpy_helper.from_array(np.zeros(shape, dtype=np.float32))
                node = helper.make_node("Constant", [], ["boxes"], value=constant)
                graph = helper.make_graph(
                    [node], "detector-signature",
                    [helper.make_tensor_value_info("images", TensorProto.FLOAT, [1, 3, height, width])],
                    [helper.make_tensor_value_info("boxes", TensorProto.FLOAT, shape)],
                )
                model = helper.make_model(graph, opset_imports=[helper.make_opsetid("", 13)])
                model.ir_version = 8
                onnx.save(model, model_path)
                if channels == 26:
                    exporter.verify_exported_model(model_path, width, height)
                else:
                    with self.assertRaisesRegex(RuntimeError, "signature"):
                        exporter.verify_exported_model(model_path, width, height)


if __name__ == "__main__":
    unittest.main()
