#!/usr/bin/env python3
# SPDX-License-Identifier: AGPL-3.0-or-later
"""Export MaaEnd v13 to a static LiteRT model and compare it with ONNX Runtime.

Python 3.12 on Linux: pip install onnx2tf==2.6.9
From the repository root: python tools/export_mediatek_model.py
"""

import argparse
import hashlib
import os
from pathlib import Path
import subprocess
import sys
import tempfile

import numpy as np
import onnx
import onnxruntime as ort
from ai_edge_litert.interpreter import Interpreter

from export_qnn_models import (
    count_yolo_anchors,
    generate_calibration_batches,
    parse_size,
    reshape_yolo11_static,
)


def verify(onnx_path, lite_path, width, height, screenshots=None):
    options = ort.SessionOptions()
    options.intra_op_num_threads = 2
    session = ort.InferenceSession(
        str(onnx_path), sess_options=options, providers=["CPUExecutionProvider"]
    )
    lite = Interpreter(model_path=str(lite_path), num_threads=2)
    lite.allocate_tensors()
    (input_meta,) = lite.get_input_details()
    (output_meta,) = lite.get_output_details()
    anchors = count_yolo_anchors(width, height)
    for meta, expected in (
        (input_meta, (1, height, width, 3)),
        (output_meta, (1, 26, anchors)),
    ):
        if meta["dtype"] != np.float32 or tuple(meta["shape_signature"]) != expected:
            raise ValueError(f"Expected static FP32 {expected}, got {meta}")

    (reference_input,) = session.get_inputs()
    frames = generate_calibration_batches(width, height, 6, seed=42)
    if screenshots is not None:
        from itertools import chain
        frames = chain(frames, generate_calibration_batches(width, height, 16, 42, screenshots))

    for index, nchw in enumerate(frames, start=1):
        (reference,) = session.run(None, {reference_input.name: nchw})
        lite.set_tensor(input_meta["index"], np.ascontiguousarray(nchw.transpose(0, 2, 3, 1)))
        lite.invoke()
        result = lite.get_tensor(output_meta["index"])
        if result.shape != reference.shape or not np.isfinite(result).all() or not np.isfinite(reference).all():
            raise ValueError(f"Invalid inference output on sample {index}")
        delta = np.abs(result - reference)
        box_error = delta[:, :4].max()
        score_error = delta[:, 4:].max()
        print(f"Sample {index}: max abs box error {box_error:.6f} px, score error {score_error:.8f}")
        if box_error > 0.05 or score_error > 1e-4:
            raise ValueError(f"ONNX/LiteRT parity failed on sample {index}")


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--input", type=Path, default=Path("models/autofightv13.onnx"))
    parser.add_argument("--outdir", type=Path, default=Path("models"))
    parser.add_argument("--size", type=parse_size, default=(640, 320), metavar="WxH")
    parser.add_argument("--screenshots", type=Path, help="Also compare up to 16 gameplay screenshots")
    args = parser.parse_args()
    width, height = args.size
    stem = f"{args.input.stem}_{width}x{height}_mtk_fp32"
    args.outdir.mkdir(parents=True, exist_ok=True)
    # Keep the last verified model until conversion and both runtime checks succeed.
    with tempfile.TemporaryDirectory(prefix=".litert-export-", dir=args.outdir) as tmp:
        work = Path(tmp)
        onnx_path = work / "static.onnx"
        onnx.save(reshape_yolo11_static(onnx.load(args.input), width, height), onnx_path)
        subprocess.run(
            [sys.executable, "-m", "onnx2tf", "-i", str(onnx_path), "-o", str(work),
             "--tflite_backend", "flatbuffer_direct", "--not_use_onnxsim"],
            check=True,
        )
        lite_path = work / "static_float32.tflite"
        verify(onnx_path, lite_path, width, height, args.screenshots)
        with lite_path.open("rb") as model:
            digest = hashlib.file_digest(model, "sha256").hexdigest()
        destination = args.outdir / f"{stem}.tflite"
        os.replace(lite_path, destination)
        print(f"{destination}  {destination.stat().st_size} bytes  SHA-256 {digest}")


if __name__ == "__main__":
    main()
