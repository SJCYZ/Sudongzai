#!/usr/bin/env python3
# SPDX-License-Identifier: AGPL-3.0-or-later
"""Check MediaTek host compilation for a YOLO LiteRT model (Linux x86_64).

Run in a separate Python environment from export_mediatek_model.py:
pip install ai-edge-litert==2.3.0 ai-edge-litert-sdk-mediatek==2.4.1
python tools/test_mediatek_aot.py models/autofightv13_640x320_mtk_fp32.tflite
"""

import argparse
import os
import re
import subprocess
import tempfile
from pathlib import Path

def main():
    import ai_edge_litert
    import ai_edge_litert_sdk_mediatek as neuropilot
    from ai_edge_litert import schema_py_generated as schema

    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("model", type=Path)
    parser.add_argument("--soc", nargs="+", default=[
        "mt6878", "mt6897", "mt6983", "mt6985", "mt6989", "mt6991", "mt6993"
    ])
    args = parser.parse_args()
    model = args.model.resolve(strict=True)
    package = Path(ai_edge_litert.__file__).resolve().parent
    compiler = package / "tools/apply_plugin_main"
    plugins = package / "vendors/mediatek/compiler"
    # The Linux compiler wheel looks up its NeuronAdapter at a relative path.
    # Resolve that path inside a temporary directory; host libraries stay in the wheel.
    with tempfile.TemporaryDirectory(prefix="mediatek-aot-") as tmp:
        work = Path(tmp)
        search = work / "external/neuro_pilot"
        search.mkdir(parents=True)
        for version in ("v8", "v9"):
            lib_dir = neuropilot.path_to_sdk_libs(version)
            if lib_dir is None or not (lib_dir / "libneuron_adapter.so").is_file():
                raise FileNotFoundError(f"Install the MediaTek host SDK ({version}) on x86_64 Linux")
            (search / f"{version}_latest").symlink_to(lib_dir.parents[1], target_is_directory=True)

        for soc in args.soc:
            version = "v9" if soc == "mt6993" else "v8"
            sdk_libs = neuropilot.path_to_sdk_libs(version)
            output = work / "compiled.tflite"
            result = subprocess.run(
                [str(compiler), "--cmd=apply", f"--model={model}", f"--o={output}",
                 "--soc_manufacturer=MediaTek", f"--soc_model={soc}", f"--libs={plugins}",
                 f"--mediatek_sdk_version_type=version{version[1:]}", "--err=--"],
                env={**os.environ, "LD_LIBRARY_PATH": os.pathsep.join((str(sdk_libs), str(package)))},
                cwd=work, text=True, stdout=subprocess.PIPE, stderr=subprocess.STDOUT,
            )
            if result.returncode:
                raise RuntimeError(f"{soc} compiler exit {result.returncode}\n{result.stdout[-6000:]}")
            stats = re.search(r"selected (\d+) ops, from a total of (\d+) ops.*?in (\d+) partitions", result.stdout)
            if not stats:
                raise RuntimeError(f"{soc}: missing compiler partition statistics")
            selected, total, partitions = map(int, stats.groups())
            if total == 0 or selected != total or partitions != 1:
                raise ValueError(f"{soc}: expected a full partition, saw {selected}/{total}, {partitions} partitions")
            compiled = schema.Model.GetRootAsModel(output.read_bytes(), 0)
            graph = compiled.Subgraphs(0)
            ops = [
                compiled.OperatorCodes(graph.Operators(i).OpcodeIndex()).CustomCode()
                for i in range(graph.OperatorsLength())
            ]
            if ops != [b"DISPATCH_OP"]:
                raise ValueError(f"{soc}: expected one dispatch operation, got {ops}")
            print(f"{soc}: {selected}/{total} operators, one DISPATCH_OP, {output.stat().st_size} bytes")


if __name__ == "__main__":
    main()
