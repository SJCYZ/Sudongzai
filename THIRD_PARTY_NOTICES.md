# Third-Party Notices & Open-Source Attributions

**速冻仔 (`Sudongzai`)**
- **Repository**: <https://github.com/neverclover/Sudongzai>
- **Version**: `v0.4.0` (`standard` & `qnn` flavors)
- **Package ID**: `com.endfield.combatassist`
- **Copyright**: `Copyright (C) 2026 neverclover`
- **Primary License**: [GNU Affero General Public License v3.0 (`GNU AGPL-3.0`)](./LICENSE)

This document details upstream open-source attributions, third-party runtime SDKs and build-time libraries, offline Python model-conversion dependencies, and intellectual property disclaimers applicable to **速冻仔 (`Sudongzai`)**.

---

## 1. Upstream Open-Source Projects & Community Specifications

### 1.1 MaaEnd

- **Project URL**: <https://github.com/MaaEnd/MaaEnd>
- **Copyright**: Copyright (C) MaaEnd Contributors
- **License**: [GNU Affero General Public License v3.0 (`GNU AGPL-3.0`)](https://www.gnu.org/licenses/agpl-3.0.html)
- **Attributed Contributions & Scope (Upstream Core Contributor — see [`CONTRIBUTORS.md`](./CONTRIBUTORS.md))**:
  1. **Combat Detection Model & 22-Class Labels (`models/autofightv13.onnx`)**: Verbatim upstream YOLO11s combat model plus class label definitions (`0..21`, implemented in `DetectionLabel`).
  2. **Sliding-Window Combat State Analysis Design Reference**: Multi-frame temporal filtering and spatial HUD clustering design adapted in `app/src/main/java/com/endfield/combatassist/engine/DynamicScreenAnalyzer.kt`.
  3. **Operator Skill Frame Data**: Action frame duration metadata located at `app/src/main/assets/endaxis_block_frames.json` for timeline execution alignment.
- **Model Redistribution & Modification Notice (GNU AGPL-3.0 Sections 4 & 5)**:
  > `models/autofightv13.onnx` is redistributed verbatim under **GNU AGPL-3.0**. The optimized mobile variants under `models/` (`640x320` / `640x384` `FP16` and `QNN W8A16`) were modified on `2026-12-07` by `neverclover` via [`tools/export_qnn_models.py`](./tools/export_qnn_models.py) and are conveyed under **GNU AGPL-3.0** with prominent modification notices and SHA-256 checksums in [`models/README.md`](./models/README.md).

### 1.2 EndAxis

- **Website URL**: <https://www.end-axis.com/>
- **Attribution Scope**: Share-code format compatibility. `EndAxisTimeline.kt` implements clean-room parsing and real-time playback compatibility for EndAxis share codes so users can run community-authored operator skill timelines.

---

## 2. Third-Party Android Runtime SDKs & Libraries

All third-party dependencies below are resolved at build time via Gradle from Google Maven, Maven Central, or JitPack (`gradle/libs.versions.toml`). No proprietary SDK binaries are committed to this source repository.

| Component | Maven Artifact(s) | Version | License / Terms | Copyright Holder |
| :--- | :--- | :--- | :--- | :--- |
| **Google LiteRT and MediaTek NPU compiler/dispatch** | `com.google.ai.edge.litert:litert`, `com.google.ai.edge.litert:litert-npu-runtime-mediatek` | `2.3.0` | Apache-2.0 per Maven metadata. See the included notices for bundled components. | Google AI Edge / LiteRT contributors |
| **ONNX Runtime for Android** | `com.microsoft.onnxruntime:onnxruntime-android` | `1.32.0` | MIT License | Microsoft Corporation |
| **ONNX Runtime QNN Execution Provider** | `com.qualcomm.qti:onnxruntime-android-qnn` | `2.8.0` | Qualcomm® AI Engine Direct SDK Maven Terms *(resolved at build time)* | Qualcomm Technologies, Inc. |
| **Qualcomm® AI Engine Direct (QNN) Runtime** | `com.qualcomm.qti:qnn-runtime` | `2.52.0` | Qualcomm® AI Engine Direct SDK Maven Terms *(resolved at build time)* | Qualcomm Technologies, Inc. |
| **Shizuku API & Provider** | `dev.rikka.shizuku:api`<br>`dev.rikka.shizuku:provider` | `13.1.5` | Apache-2.0 | RikkaApps |
| **libsu** | `com.github.topjohnwu.libsu:core` | `6.0.0` | Apache-2.0 | John "topjohnwu" Wu |
| **AndroidX Core, Lifecycle, Activity & DataStore** | `androidx.core:core-ktx`<br>`androidx.lifecycle:lifecycle-*`<br>`androidx.activity:activity-compose`<br>`androidx.datastore:datastore-preferences` | `1.19.0`<br>`2.10.0`<br>`1.13.0`<br>`1.2.1` | Apache-2.0 | The Android Open Source Project / Google LLC |
| **Jetpack Compose & Material 3** | `androidx.compose:compose-bom`<br>`androidx.compose.ui:*`<br>`androidx.compose.material3:material3` | `2026.05.01` | Apache-2.0 | The Android Open Source Project / Google LLC |
| **Kotlin & Kotlinx Serialization / Coroutines** | `org.jetbrains.kotlin:*`<br>`org.jetbrains.kotlinx:kotlinx-serialization-json`<br>`org.jetbrains.kotlinx:kotlinx-coroutines-test` *(test)* | `2.3.21`<br>`1.11.0`<br>`1.10.2` | Apache-2.0 | JetBrains s.r.o. and contributors |
| **JUnit 4** *(Unit Test Only)* | `junit:junit` | `4.13.2` | EPL-1.0 | JUnit Team |

### 2.1 Microsoft ONNX Runtime (`MIT License`)

- **Upstream**: <https://github.com/microsoft/onnxruntime>
- **Copyright**: Copyright (c) Microsoft Corporation. All rights reserved.
- **License Summary**:
  Permission is hereby granted, free of charge, to any person obtaining a copy of this software and associated documentation files (the "Software"), to deal in the Software without restriction, including without limitation the rights to use, copy, modify, merge, publish, distribute, sublicense, and/or sell copies of the Software, subject to the preservation of the copyright notice and permission notice.

### 2.2 Qualcomm® AI Engine Direct (QNN) SDK Maven Artifacts

- **Artifacts**: `com.qualcomm.qti:qnn-runtime` & `com.qualcomm.qti:onnxruntime-android-qnn`
- **Copyright**: Copyright (C) Qualcomm Technologies, Inc. and/or its affiliated companies. All rights reserved.
- **Distribution & Licensing Note**:
  - Qualcomm® AI Engine Direct, Qualcomm® Hexagon™, Snapdragon®, and Adreno™ are trademarks or registered trademarks of Qualcomm Incorporated / Qualcomm Technologies, Inc.
  - These artifacts are governed by the **Qualcomm® AI Engine Direct SDK License / Maven Terms** published alongside the Maven Central packages.
  - **Source Repository Notice**: None of the Qualcomm QNN `.aar` or `.so` binaries (`libQnnHtp.so`, `libQnnGpu.so`, `libQnnHtpV*Stub.so`, `libQnnHtpV*Skel.so`, `libonnxruntime_providers_qnn.so`) are stored or redistributed in this source repository; Gradle resolves them dynamically from Maven Central only for the `qnn` product flavor (`standard` builds exclude QNN entirely).

### 2.3 Shizuku (`Apache-2.0`)

- **Upstream**: <https://github.com/RikkaApps/Shizuku-API>
- **Copyright**: Copyright (C) RikkaApps
- **License**: [Apache License, Version 2.0](https://www.apache.org/licenses/LICENSE-2.0)

### 2.4 libsu (`Apache-2.0`)

- **Upstream**: <https://github.com/topjohnwu/libsu>
- **Copyright**: Copyright (C) 2018–2026 John "topjohnwu" Wu
- **License**: [Apache License, Version 2.0](https://www.apache.org/licenses/LICENSE-2.0)

### 2.5 AndroidX, Jetpack Compose & Kotlinx (`Apache-2.0`)

- **Upstreams**:
  - <https://developer.android.com/jetpack/androidx>
  - <https://github.com/Kotlin/kotlinx.serialization>
- **Copyright**: Copyright (C) The Android Open Source Project / Google LLC; Copyright (C) JetBrains s.r.o.
- **License**: [Apache License, Version 2.0](https://www.apache.org/licenses/LICENSE-2.0)

---

## 3. Offline Python Model Conversion Tooling (`tools/export_qnn_models.py`)

The standalone desktop conversion script `tools/export_qnn_models.py` is licensed under **GNU AGPL-3.0** and invokes the following open-source Python packages installed in the user's local Python environment (none of which are bundled in this repository or the Android APK):

| Python Package | License | Upstream |
| :--- | :--- | :--- |
| `onnx` | Apache-2.0 | <https://github.com/onnx/onnx> |
| `onnxruntime` | MIT License | <https://github.com/microsoft/onnxruntime> |
| `onnxconverter-common` | MIT License | <https://github.com/microsoft/onnxconverter-common> |
| `numpy` | BSD-3-Clause | <https://github.com/numpy/numpy> |
| `Pillow` *(optional, for `--calib-dir` screenshots)* | MIT-CMU | <https://github.com/python-pillow/Pillow> |

---

## 4. Game IP & Trademark Disclaimer

1. **Trademarks & Settings**:
   **《明日方舟：终末地》(Arknights: Endfield)**, **伊冯 (Yvonne)**, **速冻仔**, and all associated game titles, character names, emblems, and settings are trademarks and copyrighted works of **上海鹰角网络科技有限公司 (Hypergryph)** and/or **GRYPHLINE**.
2. **Non-Affiliation**:
   **速冻仔 (`Sudongzai`)** is an independent, non-commercial open-source technical project. It is **not** affiliated with, endorsed by, sponsored by, or officially connected to Hypergryph or GRYPHLINE in any way.
3. **Zero Extracted Official Game Assets**:
   This repository distributes **zero** unpacked, extracted, or ripped official game textures, UI sprites, 3D models, fonts, or audio files. The project logo (`docs/assets/logo.svg`) is an independently drawn vector icon.
4. **Technical Scope & Responsible Use**:
   Sudongzai operates strictly on system-level `MediaProjection` screen frames and Linux `uinput` / Shizuku input events; it never reads, modifies, injects into, or hooks the game client's memory, APK files, or network packets. Because third-party input automation may conflict with game Terms of Service, this project is published solely for on-device computer-vision research, Linux multi-touch input experimentation, and personal study. Users bear sole responsibility for adhering to applicable game Terms of Service.

The MediaTek backend follows the LiteRT/Neuron integration described by [DreamFekk/YoloTouchHelp](https://github.com/DreamFekk/YoloTouchHelp). Its JNI bridge uses the official [LiteRT C API](https://github.com/google-ai-edge/LiteRT). The Neuron adapter is supplied by the device. The FP32 TFLite model derives from MaaEnd under AGPL-3.0. See the [model modification record](models/README.md).
