#!/usr/bin/env python3
# -*- coding: utf-8 -*-
#
# 速冻仔 (Sudongzai) — Static FP16 & Qualcomm QNN HTP W8A16 Model Exporter
# Repository: https://github.com/neverclover/Sudongzai
#
# Copyright (C) 2026 neverclover
#
# This program is free software: you can redistribute it and/or modify
# it under the terms of the GNU Affero General Public License as published by
# the Free Software Foundation, either version 3 of the License, or
# (at your option) any later version.
#
# This program is distributed in the hope that it will be useful,
# but WITHOUT ANY WARRANTY; without even the implied warranty of
# MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE. See the
# GNU Affero General Public License for more details.
#
# You should have received a copy of the GNU Affero General Public License
# along with this program. If not, see <https://www.gnu.org/licenses/>.
#
# Upstream Model Attribution:
#   Input model `autofightv13.onnx` (22-class YOLO11s Endfield combat detector)
#   originates from the MaaEnd project (https://github.com/MaaEnd/MaaEnd),
#   Copyright (C) MaaEnd Contributors, licensed under GNU AGPL-3.0.
#   No `.onnx` model weights are bundled in the Sudongzai source repository.
#
# Installation Requirements (Python 3.10+):
#   pip install onnx onnxruntime onnxconverter-common numpy pillow
#
# Usage Examples:
#   # Export both 640x320 and 640x384 static FP16 + QNN W8A16 models into dist/:
#   python tools/export_qnn_models.py --input autofightv13.onnx --outdir dist
#
#   # Export using real gameplay screenshots for QDQ activation calibration:
#   python tools/export_qnn_models.py --input autofightv13.onnx --outdir dist \
#       --calib-dir ./screenshots --calib-samples 64

"""Reshape MaaEnd's YOLO11s `autofightv13.onnx` to landscape static resolutions
(`640x320` and `640x384`) and export both FP16 (`*_fp16.onnx`) and Qualcomm
Hexagon NPU (QNN HTP) friendly W8A16 QDQ (`*_qnn_w8a16.onnx`) models.

Why static `640x320` / `640x384` + `W8A16`?
  1. Landscape Android phones (20:9 / 19.5:9) waste ~50% of a square 640x640
     canvas on gray letterbox padding. Reshaping the YOLO11s graph to static
     `640x320` (2:1) or `640x384` (5:3) cuts MACs in half with zero horizontal
     resolution loss and lets intermediate activations fit inside Hexagon V69+
     VTCM (enabling fallback-free NPU execution even on Snapdragon 7+ Gen 2,
     and reaching ~440 FPS / ~2.2 ms on Snapdragon 8 Elite with Zero-Copy).
  2. `W8A16` QDQ (`QuantType.QInt8` weights + `QuantType.QUInt16` activations)
     preserves high dynamic range for YOLO11's post-DFL bounding-box regression
     and low-confidence dodge-ring flashes (`0.24f`), avoiding the box-jitter
     degradation commonly seen with naive INT8 (`W8A8`) quantization on YOLO heads.
  3. Both exported variants retain `FLOAT` (FP32) graph input `[1, 3, H, W]` and
     output `[1, 26, N]` tensors so `OnnxDetector.kt` + `jni_vision.cpp` can
     drive every backend through a single zero-allocation `FloatBuffer` path.
"""

from __future__ import annotations

import argparse
import copy
import sys
import tempfile
from functools import partial
from pathlib import Path
from typing import Callable, Iterator, List, Sequence, Tuple

YOLO_STRIDES: Tuple[int, int, int] = (8, 16, 32)
INSTALL_CMD = "pip install onnx onnxruntime onnxconverter-common numpy pillow"


def parse_size(spec: str) -> Tuple[int, int]:
    """Parse a 'WxH' resolution string (e.g. '640x320') and verify stride-32 alignment."""
    cleaned = spec.strip().lower()
    if "x" not in cleaned:
        raise argparse.ArgumentTypeError(
            f"Invalid resolution '{spec}': expected WxH format such as 640x320 or 640x384."
        )
    w_str, h_str = cleaned.split("x", 1)
    try:
        w, h = int(w_str), int(h_str)
    except ValueError as exc:
        raise argparse.ArgumentTypeError(f"Invalid integer dimensions in '{spec}'.") from exc

    if w < 128 or h < 128 or w > 1920 or h > 1920:
        raise argparse.ArgumentTypeError(
            f"Resolution {w}x{h} out of supported bounds [128..1920]."
        )
    if w % 32 != 0 or h % 32 != 0:
        raise argparse.ArgumentTypeError(
            f"Resolution {w}x{h} must have both width and height divisible by 32 (YOLO11 max stride)."
        )
    return w, h


def build_arg_parser() -> argparse.ArgumentParser:
    epilog = f"""\
Requirements (Python 3.10+):
  {INSTALL_CMD}
  (Note: 'pillow' is only required when --calib-dir is used with image files.)

Output Files (for --input autofightv13.onnx --outdir dist):
  dist/autofightv13_640x320_fp16.onnx       (FP16 weights/activations, FP32 I/O)
  dist/autofightv13_640x320_qnn_w8a16.onnx  (QNN HTP QDQ: QInt8 weights + QUInt16 activations)
  dist/autofightv13_640x384_fp16.onnx       (16:9 / 16:10 tablet & foldable aspect ratio)
  dist/autofightv13_640x384_qnn_w8a16.onnx  (16:9 / 16:10 QNN HTP W8A16 QDQ)

Recommended Device Pairing in Sudongzai:
  * Snapdragon 8 Elite / 8 Gen 3 / 8 Gen 2 (Hexagon V79/V75/V73):
      640x320_qnn_w8a16.onnx or 640x320_fp16.onnx  (Hexagon-HTP-ZeroCopy)
  * Snapdragon 7+ Gen 2 / 8+ Gen 1 (Hexagon V69, smaller VTCM):
      640x320_qnn_w8a16.onnx or 640x320_fp16.onnx  (fits VTCM without graph fallback)
  * Non-Qualcomm SoCs (Dimensity / Exynos / Tensor via WebGPU or NNAPI FP16):
      640x320_fp16.onnx or 640x384_fp16.onnx
"""
    parser = argparse.ArgumentParser(
        prog="export_qnn_models.py",
        description=(
            "Sudongzai offline model converter: reshapes MaaEnd's YOLO11s "
            "autofightv13.onnx to static landscape inputs (640x320 / 640x384) and "
            "exports FP16 (*_fp16.onnx) and Qualcomm QNN HTP W8A16 QDQ (*_qnn_w8a16.onnx) models."
        ),
        epilog=epilog,
        formatter_class=argparse.RawDescriptionHelpFormatter,
    )
    parser.add_argument(
        "--input",
        "-i",
        type=Path,
        default=Path("autofightv13.onnx"),
        help="Path to source MaaEnd YOLO11s ONNX model (default: autofightv13.onnx).",
    )
    parser.add_argument(
        "--outdir",
        "-o",
        type=Path,
        default=Path("dist"),
        help="Directory to write converted .onnx models (default: dist).",
    )
    parser.add_argument(
        "--sizes",
        nargs="+",
        type=parse_size,
        default=[(640, 320), (640, 384)],
        metavar="WxH",
        help="Target static input resolutions divisible by 32 (default: 640x320 640x384).",
    )
    parser.add_argument(
        "--formats",
        nargs="+",
        choices=["fp16", "w8a16", "fp32"],
        default=["fp16", "w8a16"],
        help="Target precision formats to export (default: fp16 w8a16).",
    )
    parser.add_argument(
        "--calib-dir",
        type=Path,
        default=None,
        help=(
            "Optional folder of Endfield gameplay screenshots (.png/.jpg/.webp) "
            "used for W8A16 QDQ activation range calibration. When omitted, "
            "deterministic synthetic combat-HUD calibration frames are used."
        ),
    )
    parser.add_argument(
        "--calib-samples",
        type=int,
        default=32,
        help="Number of calibration frames for W8A16 QDQ quantization (default: 32).",
    )
    parser.add_argument(
        "--per-channel",
        action="store_true",
        default=False,
        help="Use per-channel QInt8 weight quantization (default: per-tensor for broad Hexagon V68-V85 compatibility).",
    )
    parser.add_argument(
        "--seed",
        type=int,
        default=42,
        help="Deterministic random seed for synthetic calibration frames (default: 42).",
    )
    parser.add_argument(
        "--skip-verify",
        action="store_true",
        default=False,
        help="Skip post-export ONNX Runtime CPU inference verification.",
    )
    return parser


def require_dependencies(need_fp16: bool, need_quant: bool) -> None:
    """Validate required Python packages upfront with actionable install hints."""
    missing: List[str] = []
    for pkg, import_name in [
        ("numpy", "numpy"),
        ("onnx", "onnx"),
        ("onnxruntime", "onnxruntime"),
    ]:
        try:
            __import__(import_name)
        except ImportError:
            missing.append(pkg)

    if need_fp16:
        try:
            __import__("onnxconverter_common")
        except ImportError:
            missing.append("onnxconverter-common")

    if missing:
        sys.stderr.write(
            f"[ERROR] Missing required Python package(s): {', '.join(missing)}\n"
            f"Please install the conversion toolchain first:\n\n"
            f"    {INSTALL_CMD}\n\n"
        )
        sys.exit(1)


def count_yolo_anchors(width: int, height: int, strides: Sequence[int] = YOLO_STRIDES) -> int:
    return sum((height // s) * (width // s) for s in strides)


def build_yolo11_anchors_and_strides(width: int, height: int, strides: Sequence[int] = YOLO_STRIDES):
    """Build Ultralytics YOLO11 `make_anchors(..., grid_cell_offset=0.5)` tensors:
    - anchor_points: float32 array of shape [1, 2, N] (x-centers in row 0, y-centers in row 1)
    - stride_tensor: float32 array of shape [1, N]
    """
    import numpy as np

    anchor_xs: List["np.ndarray"] = []
    anchor_ys: List["np.ndarray"] = []
    stride_chunks: List["np.ndarray"] = []

    for s in strides:
        hs, ws = height // s, width // s
        sx = np.arange(ws, dtype=np.float32) + 0.5
        sy = np.arange(hs, dtype=np.float32) + 0.5
        gy, gx = np.meshgrid(sy, sx, indexing="ij")
        anchor_xs.append(gx.reshape(-1))
        anchor_ys.append(gy.reshape(-1))
        stride_chunks.append(np.full(hs * ws, float(s), dtype=np.float32))

    anchors = np.stack([np.concatenate(anchor_xs), np.concatenate(anchor_ys)], axis=0)[None, :, :]
    stride_vec = np.concatenate(stride_chunks)[None, :]
    return anchors.astype(np.float32), stride_vec.astype(np.float32)


def _rewrite_yolo11_tensor_proto(
    tensor_proto,
    src_w: int,
    src_h: int,
    dst_w: int,
    dst_h: int,
    anchors_1x2xn,
    strides_1xn,
) -> bool:
    """Rewrite simplified static YOLO11s C2PSA/DFL Reshape constants and folded
    anchor/stride tensors in-place when resizing from `(src_w, src_h)` to `(dst_w, dst_h)`.
    Returns True if `tensor_proto` was updated.
    """
    import numpy as np
    import onnx
    from onnx import TensorProto, numpy_helper

    arr = numpy_helper.to_array(tensor_proto)
    src_anchors = count_yolo_anchors(src_w, src_h)
    dst_anchors = count_yolo_anchors(dst_w, dst_h)
    src_h32, src_w32 = src_h // 32, src_w // 32
    dst_h32, dst_w32 = dst_h // 32, dst_w // 32
    src_tokens = src_h32 * src_w32
    dst_tokens = dst_h32 * dst_w32

    # 1. INT64 1-D shape vectors feeding Reshape ops in C2PSA attention & Detect/DFL head
    if tensor_proto.data_type == TensorProto.INT64 and arr.ndim == 1 and arr.size in (3, 4):
        vals = [int(v) for v in arr.tolist()]
        new_vals = None

        # C2PSA spatial restore: [1, C, src_h32, src_w32] -> [1, C, dst_h32, dst_w32]
        if len(vals) == 4 and vals[0] == 1 and vals[2] == src_h32 and vals[3] == src_w32:
            new_vals = [1, vals[1], dst_h32, dst_w32]
        # C2PSA multi-head flatten: [1, heads, head_dim, src_tokens] -> [1, heads, head_dim, dst_tokens]
        elif len(vals) == 4 and vals[0] == 1 and vals[3] == src_tokens and vals[1] in (1, 2, 4, 8, 16):
            new_vals = [1, vals[1], vals[2], dst_tokens]
        # DFL 4-D reshape: [1, 4, reg_max(16), src_anchors] -> [1, 4, reg_max, dst_anchors]
        elif len(vals) == 4 and vals[0] == 1 and vals[3] == src_anchors:
            new_vals = [1, vals[1], vals[2], dst_anchors]
        # DFL / Detect 3-D reshape: [1, C, src_anchors] -> [1, C, dst_anchors]
        elif len(vals) == 3 and vals[0] == 1 and vals[2] == src_anchors:
            new_vals = [1, vals[1], dst_anchors]
        else:
            # Pyramid per-scale explicit flatten if not using -1
            for s in YOLO_STRIDES:
                s_old = (src_h // s) * (src_w // s)
                s_new = (dst_h // s) * (dst_w // s)
                if len(vals) == 3 and vals[0] == 1 and vals[2] == s_old and vals[1] >= 16:
                    new_vals = [1, vals[1], s_new]
                    break

        if new_vals is not None and new_vals != vals:
            updated = numpy_helper.from_array(
                np.asarray(new_vals, dtype=np.int64), name=tensor_proto.name
            )
            tensor_proto.CopyFrom(updated)
            return True

    # 2. FLOAT folded anchor-point grid: [1, 2, src_anchors] or [2, src_anchors]
    if tensor_proto.data_type == TensorProto.FLOAT:
        if arr.shape == (1, 2, src_anchors):
            updated = numpy_helper.from_array(anchors_1x2xn, name=tensor_proto.name)
            tensor_proto.CopyFrom(updated)
            return True
        if arr.shape == (2, src_anchors):
            updated = numpy_helper.from_array(anchors_1x2xn[0], name=tensor_proto.name)
            tensor_proto.CopyFrom(updated)
            return True

        # 3. FLOAT folded stride vector: [1, src_anchors], [1, 1, src_anchors], or [src_anchors]
        if arr.shape in ((1, src_anchors), (1, 1, src_anchors), (src_anchors,)):
            uniq = set(np.unique(np.round(arr, 3)).tolist())
            if uniq.issubset({8.0, 16.0, 32.0}):
                reshaped_strides = strides_1xn.reshape(
                    tuple(dst_anchors if d == src_anchors else d for d in arr.shape)
                )
                updated = numpy_helper.from_array(reshaped_strides, name=tensor_proto.name)
                tensor_proto.CopyFrom(updated)
                return True

    return False


def reshape_yolo11_static(model, dst_w: int, dst_h: int):
    """Create a deep-copied YOLO11 ONNX model statically reshaped to `[1, 3, dst_h, dst_w]`."""
    import onnx

    reshaped = copy.deepcopy(model)
    graph = reshaped.graph
    if not graph.input:
        raise ValueError("ONNX graph has no input tensors.")

    in_tensor = graph.input[0]
    in_dims = in_tensor.type.tensor_type.shape.dim
    if len(in_dims) != 4:
        raise ValueError(f"Expected 4-D NCHW input tensor, got {len(in_dims)}-D.")

    src_h = in_dims[2].dim_value or 640
    src_w = in_dims[3].dim_value or 640
    dst_anchors = count_yolo_anchors(dst_w, dst_h)

    if (src_w, src_h) != (dst_w, dst_h):
        anchors_1x2xn, strides_1xn = build_yolo11_anchors_and_strides(dst_w, dst_h)
        rewritten_count = 0

        for init in graph.initializer:
            if _rewrite_yolo11_tensor_proto(
                init, src_w, src_h, dst_w, dst_h, anchors_1x2xn, strides_1xn
            ):
                rewritten_count += 1

        for node in graph.node:
            if node.op_type == "Constant":
                for attr in node.attribute:
                    if attr.name == "value" and attr.type == onnx.AttributeProto.TENSOR:
                        if _rewrite_yolo11_tensor_proto(
                            attr.t, src_w, src_h, dst_w, dst_h, anchors_1x2xn, strides_1xn
                        ):
                            rewritten_count += 1

        print(
            f"  [reshape] {src_w}x{src_h} -> {dst_w}x{dst_h} "
            f"(anchors: {count_yolo_anchors(src_w, src_h)} -> {dst_anchors}, "
            f"rewrote {rewritten_count} static shape/anchor tensors)"
        )

    # Set static NCHW input dimensions: [1, 3, dst_h, dst_w]
    for idx, val in enumerate((1, 3, dst_h, dst_w)):
        in_dims[idx].ClearField("dim_param")
        in_dims[idx].dim_value = val

    # Update output dimensions: [1, 4 + num_classes (26), dst_anchors]
    for out_tensor in graph.output:
        out_dims = out_tensor.type.tensor_type.shape.dim
        if len(out_dims) == 3:
            out_dims[0].ClearField("dim_param")
            out_dims[0].dim_value = 1
            out_dims[2].ClearField("dim_param")
            out_dims[2].dim_value = dst_anchors

    # Clear stale intermediate value_info before running ONNX shape inference
    del graph.value_info[:]
    reshaped = onnx.shape_inference.infer_shapes(
        reshaped, check_type=True, strict_mode=False, data_prop=True
    )
    onnx.checker.check_model(reshaped)
    return reshaped


def _letterbox_image_to_nchw(rgb_uint8, dst_w: int, dst_h: int):
    """Match `jni_vision.cpp` single-pass bilinear letterbox (`pad = 114/255.0f`, RGB `[0..1]`)."""
    import numpy as np
    from PIL import Image

    src_h, src_w = rgb_uint8.shape[:2]
    scale = min(dst_w / float(src_w), dst_h / float(src_h))
    scaled_w = max(1, min(dst_w, int(round(src_w * scale))))
    scaled_h = max(1, min(dst_h, int(round(src_h * scale))))
    pad_left = (dst_w - scaled_w) // 2
    pad_top = (dst_h - scaled_h) // 2

    canvas = np.full((dst_h, dst_w, 3), 114, dtype=np.uint8)
    resized = np.asarray(
        Image.fromarray(rgb_uint8).resize((scaled_w, scaled_h), Image.Resampling.BILINEAR),
        dtype=np.uint8,
    )
    canvas[pad_top : pad_top + scaled_h, pad_left : pad_left + scaled_w, :] = resized
    nchw = np.transpose(canvas.astype(np.float32) / 255.0, (2, 0, 1))[None, :, :, :]
    return np.ascontiguousarray(nchw, dtype=np.float32)


def generate_calibration_batches(
    dst_w: int,
    dst_h: int,
    num_samples: int,
    seed: int,
    calib_dir: Path | None = None,
) -> Iterator["np.ndarray"]:
    """Load real Endfield screenshots from `calib_dir` if supplied; otherwise synthesize
    structured combat-HUD & dodge-flash frames matching `[0.0, 1.0]` RGB NCHW statistics.
    """
    import numpy as np

    if calib_dir is not None:
        if not calib_dir.is_dir():
            raise FileNotFoundError(f"Calibration directory does not exist: {calib_dir}")
        try:
            from PIL import Image
        except ImportError as exc:
            raise RuntimeError(
                f"Pillow is required when using --calib-dir. Run: {INSTALL_CMD}"
            ) from exc

        exts = {".png", ".jpg", ".jpeg", ".webp", ".bmp"}
        image_paths = sorted(p for p in calib_dir.iterdir() if p.suffix.lower() in exts)
        if not image_paths:
            raise RuntimeError(f"No calibration images ({', '.join(exts)}) found in {calib_dir}")

        count = min(len(image_paths), max(1, num_samples))
        indices = np.linspace(0, len(image_paths) - 1, count, dtype=int)
        selected = [image_paths[index] for index in indices]
        print(f"  [calib] Loading {len(selected)} real screenshot(s) from {calib_dir}")
        for img_path in selected:
            with Image.open(img_path) as im:
                rgb = np.asarray(im.convert("RGB"), dtype=np.uint8)
            yield _letterbox_image_to_nchw(rgb, dst_w, dst_h)
        return

    print(
        f"  [calib] Generating {num_samples} deterministic synthetic Endfield combat-HUD "
        f"calibration frames ({dst_w}x{dst_h}, seed={seed})"
    )
    rng = np.random.default_rng(seed)
    yy, xx = np.meshgrid(
        np.linspace(0.0, 1.0, dst_h, dtype=np.float32),
        np.linspace(0.0, 1.0, dst_w, dtype=np.float32),
        indexing="ij",
    )

    for i in range(max(1, num_samples)):
        # Base dark-industrial Talos-II terrain lighting gradient + mild sensor noise
        bg_level = rng.uniform(0.08, 0.38)
        grad = bg_level + 0.14 * (0.6 * (1.0 - yy) + 0.4 * xx)
        frame = np.stack(
            [
                grad * rng.uniform(0.90, 1.08),
                grad * rng.uniform(0.92, 1.06),
                grad * rng.uniform(0.88, 1.12),
            ],
            axis=0,
        ).astype(np.float32)
        frame += rng.normal(0.0, 0.035, size=frame.shape).astype(np.float32)

        # Simulated operator / enemy silhouettes & high-contrast HUD bars (HP / SP / Ultimate)
        for _ in range(6):
            bh = int(rng.integers(max(6, dst_h // 32), max(12, dst_h // 5)))
            bw = int(rng.integers(max(8, dst_w // 32), max(20, dst_w // 5)))
            y0 = int(rng.integers(0, max(1, dst_h - bh)))
            x0 = int(rng.integers(0, max(1, dst_w - bw)))
            color = rng.uniform(0.15, 0.95, size=(3, 1, 1)).astype(np.float32)
            frame[:, y0 : y0 + bh, x0 : x0 + bw] = color

        # Simulated high-luminance red/amber dodge warning ring & Endfield golden skill glow
        cx = float(rng.uniform(0.22, 0.82))
        cy = float(rng.uniform(0.22, 0.80))
        rad = float(rng.uniform(0.04, 0.16))
        dist = np.sqrt((xx - cx) ** 2 + ((yy - cy) * (dst_h / float(dst_w))) ** 2)
        ring_mask = np.abs(dist - rad) < 0.012
        if i % 2 == 0:
            # Crimson dodge indicator flash
            frame[0, ring_mask] = 0.98
            frame[1, ring_mask] = 0.24
            frame[2, ring_mask] = 0.18
        else:
            # Endfield tactical amber/yellow combo & ultimate readiness highlight
            frame[0, ring_mask] = 1.00
            frame[1, ring_mask] = 0.84
            frame[2, ring_mask] = 0.16

        # Mimic letterbox top/bottom gray bars (114/255 = 0.447) on half of frames
        if i % 3 == 0:
            pad = max(4, dst_h // 20)
            frame[:, :pad, :] = 114.0 / 255.0
            frame[:, dst_h - pad :, :] = 114.0 / 255.0

        yield np.ascontiguousarray(np.clip(frame, 0.0, 1.0)[None, :, :, :], dtype=np.float32)


def export_fp16(reshaped_model, out_path: Path) -> None:
    """Convert internal graph weights & ops to FP16 while preserving FP32 input/output tensors."""
    import onnx
    from onnxconverter_common import float16

    fp16_model = float16.convert_float_to_float16(
        copy.deepcopy(reshaped_model),
        keep_io_types=True,
    )
    onnx.save(fp16_model, str(out_path))


def _make_calibration_reader(input_name: str, batch_factory: Callable[[], Iterator["np.ndarray"]]):
    from onnxruntime.quantization import CalibrationDataReader

    class BatchDataReader(CalibrationDataReader):
        def __init__(self) -> None:
            self.rewind()

        def get_next(self):
            batch = next(self._iter, None)
            return None if batch is None else {input_name: batch}

        def rewind(self):
            self._iter = batch_factory()

    return BatchDataReader()


def export_qnn_w8a16(
    reshaped_model,
    out_path: Path,
    batch_factory: Callable[[], Iterator["np.ndarray"]],
    per_channel: bool = False,
) -> None:
    """Export QNN HTP-optimized W8A16 QDQ model (`QuantType.QInt8` weights + `QuantType.QUInt16` activations)."""
    import onnx
    from onnxruntime.quantization import (
        CalibrationMethod,
        QuantFormat,
        QuantType,
        quantize,
        quantize_static,
    )

    input_name = reshaped_model.graph.input[0].name

    with tempfile.TemporaryDirectory(prefix="sudongzai_qnn_") as tmp_dir:
        tmp_dir_path = Path(tmp_dir)
        raw_fp32_path = tmp_dir_path / "reshaped_fp32.onnx"
        prep_fp32_path = tmp_dir_path / "preprocessed_fp32.onnx"
        onnx.save(reshaped_model, str(raw_fp32_path))

        # Run ORT quantization graph pre-processing (fusion & symbolic shape cleanup)
        quant_input_path = raw_fp32_path
        try:
            from onnxruntime.quantization.shape_inference import quant_pre_process

            quant_pre_process(
                input_model_path=str(raw_fp32_path),
                output_model_path=str(prep_fp32_path),
                skip_symbolic_shape=True,
            )
            if prep_fp32_path.is_file():
                quant_input_path = prep_fp32_path
        except Exception as exc:
            print(f"  [quant] Note: quant_pre_process skipped ({exc}); using reshaped graph directly.")

        # Prefer official ONNX Runtime QNN Execution Provider QDQ configuration helper
        # so 100% of nodes partition cleanly onto Hexagon HTP (`disable_cpu_ep_fallback=1`).
        used_qnn_helper = False
        try:
            from onnxruntime.quantization.execution_providers.qnn import get_qnn_qdq_config

            reader = _make_calibration_reader(input_name, batch_factory)
            qnn_config = get_qnn_qdq_config(
                model_input=str(quant_input_path),
                calibration_data_reader=reader,
                calibrate_method=CalibrationMethod.MinMax,
                activation_type=QuantType.QUInt16,
                weight_type=QuantType.QInt8,
                per_channel=per_channel,
            )
            quantize(
                model_input=str(quant_input_path),
                model_output=str(out_path),
                quant_config=qnn_config,
            )
            used_qnn_helper = True
        except ImportError:
            pass

        if not used_qnn_helper:
            reader = _make_calibration_reader(input_name, batch_factory)
            quantize_static(
                model_input=str(quant_input_path),
                model_output=str(out_path),
                calibration_data_reader=reader,
                quant_format=QuantFormat.QDQ,
                activation_type=QuantType.QUInt16,
                weight_type=QuantType.QInt8,
                per_channel=per_channel,
                calibrate_method=CalibrationMethod.MinMax,
                extra_options={
                    "ActivationSymmetric": False,
                    "WeightSymmetric": True,
                    "MinimumRealRange": 1e-4,
                },
            )


def verify_exported_model(model_path: Path, expected_w: int, expected_h: int) -> None:
    """Run a 1-frame ONNX Runtime CPU sanity pass to confirm FP32 I/O shapes & finite scores."""
    import numpy as np
    import onnxruntime as ort

    sess_opts = ort.SessionOptions()
    sess_opts.log_severity_level = 3
    sess = ort.InferenceSession(
        str(model_path), sess_options=sess_opts, providers=["CPUExecutionProvider"]
    )
    inputs, outputs = sess.get_inputs(), sess.get_outputs()
    if len(inputs) != 1 or len(outputs) != 1:
        raise RuntimeError(f"Expected one input and one output in {model_path.name}")
    in_meta, out_meta = inputs[0], outputs[0]
    expected_input = (1, 3, expected_h, expected_w)
    expected_output = (1, 26, count_yolo_anchors(expected_w, expected_h))
    for meta, expected in ((in_meta, expected_input), (out_meta, expected_output)):
        if meta.type != "tensor(float)" or tuple(meta.shape) != expected:
            raise RuntimeError(
                f"Unexpected signature for {model_path.name} tensor {meta.name}: "
                f"{meta.type} {meta.shape}; expected float32 {expected}."
            )

    dummy = np.full(expected_input, 114.0 / 255.0, dtype=np.float32)
    out_arr = sess.run([out_meta.name], {in_meta.name: dummy})[0]
    if out_arr.dtype != np.float32 or out_arr.shape != expected_output:
        raise RuntimeError(
            f"Unexpected output {out_arr.dtype} {out_arr.shape} in {model_path.name}; "
            f"expected float32 {expected_output}."
        )
    if not np.isfinite(out_arr).all():
        raise RuntimeError(f"Non-finite values detected in output of {model_path.name}!")

    size_mb = model_path.stat().st_size / (1024.0 * 1024.0)
    print(
        f"  [ok] {model_path.name:<40s} | size={size_mb:5.2f} MB | "
        f"in={tuple(dummy.shape)} fp32 -> out={tuple(out_arr.shape)} {out_arr.dtype}"
    )


def main(argv: Sequence[str] | None = None) -> int:
    parser = build_arg_parser()
    args = parser.parse_args(argv)

    need_fp16 = "fp16" in args.formats
    need_quant = "w8a16" in args.formats
    require_dependencies(need_fp16=need_fp16, need_quant=need_quant)

    import onnx

    input_path: Path = args.input.expanduser().resolve()
    if not input_path.is_file():
        sys.stderr.write(
            f"[ERROR] Input ONNX model not found: {input_path}\n"
            f"Obtain `autofightv13.onnx` from official MaaEnd releases "
            f"(https://github.com/MaaEnd/MaaEnd/releases) and pass --input <path>.\n"
        )
        return 1

    outdir: Path = args.outdir.expanduser().resolve()
    outdir.mkdir(parents=True, exist_ok=True)
    stem = input_path.stem

    print(f"=== 速冻仔 (Sudongzai) — QNN & FP16 Static Model Exporter ===")
    print(f"Source model : {input_path} ({input_path.stat().st_size / (1024 * 1024):.2f} MB)")
    print(f"Output dir   : {outdir}")
    print(f"Resolutions  : {', '.join(f'{w}x{h}' for w, h in args.sizes)}")
    print(f"Formats      : {', '.join(args.formats)}")

    base_model = onnx.load(str(input_path))
    exported_files: List[Tuple[Path, int, int]] = []

    for dst_w, dst_h in args.sizes:
        print(f"\n--- Processing target resolution {dst_w}x{dst_h} ---")
        reshaped = reshape_yolo11_static(base_model, dst_w=dst_w, dst_h=dst_h)

        if "fp32" in args.formats:
            fp32_out = outdir / f"{stem}_{dst_w}x{dst_h}_fp32.onnx"
            print(f"  [export] Writing static FP32 -> {fp32_out.name}")
            onnx.save(reshaped, str(fp32_out))
            exported_files.append((fp32_out, dst_w, dst_h))

        if "fp16" in args.formats:
            fp16_out = outdir / f"{stem}_{dst_w}x{dst_h}_fp16.onnx"
            print(f"  [export] Converting to static FP16 (FP32 I/O) -> {fp16_out.name}")
            export_fp16(reshaped, fp16_out)
            exported_files.append((fp16_out, dst_w, dst_h))

        if "w8a16" in args.formats:
            w8a16_out = outdir / f"{stem}_{dst_w}x{dst_h}_qnn_w8a16.onnx"
            batch_factory = partial(
                generate_calibration_batches,
                dst_w=dst_w,
                dst_h=dst_h,
                num_samples=args.calib_samples,
                seed=args.seed,
                calib_dir=args.calib_dir,
            )
            print(
                f"  [export] Quantizing to QNN HTP W8A16 QDQ "
                f"(QInt8 weights + QUInt16 activations) -> {w8a16_out.name}"
            )
            export_qnn_w8a16(
                reshaped,
                w8a16_out,
                batch_factory=batch_factory,
                per_channel=args.per_channel,
            )
            exported_files.append((w8a16_out, dst_w, dst_h))

    if not args.skip_verify and exported_files:
        print("\n--- Verifying exported ONNX models ---")
        for path, w, h in exported_files:
            verify_exported_model(path, expected_w=w, expected_h=h)

    print(f"\nDone! Exported {len(exported_files)} model(s) to {outdir}")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
