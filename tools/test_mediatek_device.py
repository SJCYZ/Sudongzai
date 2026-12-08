#!/usr/bin/env python3
"""Run the instrumented Dimensity tests with the standard fieldtest APK and test APK installed."""

import argparse
from pathlib import Path
import subprocess
import sys


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("model", type=Path)
    parser.add_argument("--serial", help="adb serial if multiple devices are connected")
    parser.add_argument("--package", default="com.endfield.combatassist.fieldtest")
    args = parser.parse_args()
    adb = ["adb"] + (["-s", args.serial] if args.serial else [])
    target = args.package
    runner = f"{target}.test/androidx.test.runner.AndroidJUnitRunner"
    test_class = "com.endfield.combatassist.vision.MediaTekInferenceTest"
    cache_file = "cache/mediatek-test.tflite"
    subprocess.run(adb + ["get-state"], check=True)
    subprocess.run(adb + ["shell", "run-as", target, "mkdir", "-p", "cache"], check=True)
    try:
        with args.model.open("rb") as model:
            subprocess.run(adb + ["exec-in", "run-as", target, "dd", f"of={cache_file}"], stdin=model, check=True)
        result = subprocess.run(
            adb + ["shell", "am", "instrument", "-w", "-e", "class", test_class, runner],
            capture_output=True, text=True,
        )
        print(result.stdout, result.stderr)
        subprocess.run(adb + ["logcat", "-d", "-s", "SudongzaiMtkTest:I", "*:S"], check=True)
        return 0 if result.returncode == 0 and "OK (2 tests)" in result.stdout else 1
    finally:
        subprocess.run(adb + ["shell", "run-as", target, "rm", "-f", cache_file])


if __name__ == "__main__":
    sys.exit(main())
