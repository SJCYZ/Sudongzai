<div align="center">

<img src="./docs/assets/logo.png" alt="速冻仔" width="128" />

# 速冻仔 (Sudongzai)

《明日方舟：终末地》安卓端侧战斗辅助工具

[![Release](https://img.shields.io/badge/Release-v0.4.0-2ea44f?style=flat-square)](https://github.com/neverclover/Sudongzai/releases)
[![Platform](https://img.shields.io/badge/Android-10%2B%20%7C%20arm64--v8a-3DDC84?style=flat-square)](https://github.com/neverclover/Sudongzai)
[![License](https://img.shields.io/badge/License-GNU%20AGPL--3.0-blue?style=flat-square)](./LICENSE)

</div>

---

## 简介

**速冻仔 (`Sudongzai`)**（包名：`com.endfield.combatassist`）是面向《明日方舟：终末地》移动端的开源前台战斗辅助工具，项目名称取自干员伊冯（Yvonne）在战斗中部署的机器人「速冻仔」。

应用运行于 Android 10+ (`arm64-v8a`) 设备，通过系统屏幕采集接口（`MediaProjection`）在本地完成战斗画面目标检测，并结合 Linux `/dev/uinput` 多槽位触控混流（Root）或 Shizuku 输入注入（免 Root），在玩家手动控制走位与镜头的同时辅助执行闪避、连携、蓄力打断与技能排轴。工具仅工作在系统图像采集与输入层，不读取、不修改、不 Hook 游戏进程内存、安装包或网络数据。

作者水平不济,这个项目可能存在很多ai slop和未经充分测试的代码,所以欢迎提出任何问题(

## 核心功能

1. **自动闪避**：识别敌人红圈与地面范围蓄力预警自动触发闪避；支持打断终结技长按优先保命、攻击判定未消退时二段补按，以及无技力打断时的蓄力闪避兜底。
2. **连携、蓄力打断与技能循环**：自动响应连携技；检测敌人蓄力时自动释放战技打断（支持预留 0~2 格打断技力）；支持 1~4 号位独立设置循环/单次/禁用与自动终结技；大招特写动画与菜单界面自动暂停点击防误触。
3. **EndAxis 排轴与实时指示器**：兼容 [EndAxis (`www.end-axis.com`)](https://www.end-axis.com/) 排轴分享码，按帧序驱动干员技能轴；支持多配队排轴槽位保存/一键切换、1~4 号位泳道可视化时间轴详情以及可自由显隐的局内排轴实时悬浮指示器。
4. **移动与视角零断触**：Root 模式下通过 `/dev/uinput` 独立分配物理触控槽位（Slot 0~9）与辅助点击槽位（Slot 10~15），左手推摇杆走位、右手滑视角时不会被辅助点击打断；附带连按 3 次音量下键强制释放触控与进程存活保护。免 Root 设备可切换至 Shizuku 注入模式，内置触控测试面板。
5. **自由按键校准与多后端推理**：游戏内悬浮窗拖动对齐各按键位置，适配不同屏幕比例与刘海屏；支持高通 Hexagon NPU (QNN)、天玑 NPU（LiteRT / NeuroPilot）、WebGPU、NNAPI 与 CPU XNNPACK 推理及离线模型转换脚本 [`tools/export_qnn_models.py`](./tools/export_qnn_models.py)。

## 工作流程

```mermaid
flowchart LR
    Capture["屏幕采集 (MediaProjection / JNI)"] --> Infer["模型推理 (QNN / LiteRT / WebGPU / NNAPI / XNNPACK)"]
    Infer --> Engine["状态分析与动作决策 (闪避 / 连携 / 打断 / 排轴)"]
    Engine --> Input["触控混流与悬浮校准 (Root uinput / Shizuku)"]
```

## 使用说明

### 1. 安装与权限配置

1. 从 [GitHub Releases](https://github.com/neverclover/Sudongzai/releases) 按机型选择对应 `arm64-v8a` 安装包：
   - **`Sudongzai-v0.4.0-qnn-arm64.apk`**：内置高通 QNN 运行时，面向骁龙 NPU（Hexagon HTP）用户。
   - **`Sudongzai-v0.4.0-standard-arm64.apk`**：移除 QNN 运行库（体积减半以上），面向天玑 / 麒麟 / 猎户座 / 安卓模拟器用户。
2. 首次启动会进入 **4 步式新手引导向导**，自动完成悬浮窗、免 Root 触控与模型准备：
   - **免 Root 主力模式（推荐）**：启动并授权 Shizuku，可在应用内一键执行 `appops` 免录屏弹窗授权。
   - **零调试兜底模式**：开启「速冻仔」无障碍触控服务（适合模拟器/平板轻度体验）。
   - **Root 进阶增强（可选）**：已 Root 设备可在设置页展开启用内核级 `/dev/uinput` 零断触混流；运行期间 1.5 秒内连按 3 次音量下键可随时急停并释放物理触控（急停后不会自动重连）。
3. **隐私与联网说明**：应用零遥测、零后台上报；`INTERNET` 权限仅用于用户主动在应用内拉取官方开源模型清单 [`models/models.manifest.json`](./models/models.manifest.json) 中的模型文件（附强制 SHA-256 校验）。

### 2. 导入检测模型

本仓库已在 [`models/`](./models/) 目录随库提供基于上游 **[MaaEnd](https://github.com/MaaEnd/MaaEnd)** 原版模型（`GNU AGPL-3.0`）整理的原版及移动端衍生模型（`.onnx`、`.tflite`）（完整版权归属、修改记录与校验和见 [`models/README.md`](./models/README.md)）：

- **直接下载本仓库 `models/` 中的模型**：
  - 骁龙手机推荐：`models/autofightv13_640x320_qnn_w8a16.onnx`（9.4 MB）
  - 骁龙平板 / 折叠屏推荐：`models/autofightv13_640x384_qnn_w8a16.onnx`（9.4 MB）
  - 天玑 NPU 请选择 `models/autofightv13_640x320_mtk_fp32.tflite`（36.1 MiB），保存到设备后点击对应条目的「导入」。
  - 天玑 / Exynos / Tensor 使用 WebGPU 或 NNAPI 时，可选 `models/autofightv13_640x320_fp16.onnx`（18.1 MB）。
  - 原始上游基准：`models/autofightv13.onnx`（36.2 MB，未修改的 MaaEnd 原版）
- **从 MaaEnd APK 直接提取**：也可在应用控制台点击模型导入，直接选取从 [MaaEnd Releases](https://github.com/MaaEnd/MaaEnd/releases) 下载的 `MaaEnd-*.apk`（应用会自动流式提取其中的 `autofightv13.onnx`）。
- **自行本地转换**：运行下方 `tools/export_qnn_models.py` 即可基于 `models/autofightv13.onnx` 本地复现全部静态 FP16 / QNN W8A16 衍生模型。

### 天玑 NPU 检测与测速

在 Android 12 及以上天玑设备上，进入「设置 → 模型与推理 → 本地离线导入」，选择 `models/autofightv13_640x320_mtk_fp32.tflite`，然后选择「天玑 NPU (LiteRT)」。应用使用包内的 LiteRT 编译插件和 Dispatch 调用系统公开的 Neuron 适配库。ROM 需要向普通应用开放兼容的适配库。

如 ROM 没有向应用提供适配库，可以使用与目标芯片匹配的官方 NeuroPilot SDK 单独构建。将 Gradle 属性 `-Psudongzai.neuronAdapter=/absolute/path/libneuronusdk_adapter.mtk.so`（v8）或 `-Psudongzai.neuronAdapter=/absolute/path/libneuronusdk_adapter.so`（v9）加入构建命令。默认 APK 使用 ROM 中的适配库。

在后端测速中，`MediaTek-NPU (LiteRT)` 表示整图通过非 CPU 加速检查且预热返回有限检测值。此项失败时可查看原因。同一模型的 CPU 对照行标为 `LiteRT-CPU`。测速分别预热并连续测量 30 次，显示推理耗时。在自动模式下，NPU 初始化失败会记录原因并尝试 LiteRT CPU。

在电脑上验证实机时，构建并安装 `standardDebug` 的 fieldtest 应用与 androidTest APK，再运行：

```bash
./gradlew -Pfieldtest=true :app:installStandardDebug :app:installStandardDebugAndroidTest
python tools/test_mediatek_device.py models/autofightv13_640x320_mtk_fp32.tflite
```

该测试比较同一输入在 LiteRT CPU 和天玑 NPU 的原始检测输出，检查屏幕帧预处理、检测框解码及双方耗时。多设备可传 `--serial`。

### 3. 触控验证与按键校准

1. 打开「触控测试」面板，单指或多指持续滑动屏幕，确认辅助点击触发时轨迹不中断且 `ACTION_CANCEL` 计数为 `0`。
2. 返回控制台设置推理后端、目标帧率及各号位技能策略（如需按轴释放技能，启用 EndAxis 排轴并粘贴分享码），启动悬浮窗。
3. 进入游戏战斗界面，点击悬浮窗「校准」，将各虚拟锚点拖动至对应按键中心并保存，点击「开始」即可运行。

## 离线模型转换

上游 `autofightv13.onnx` 默认使用 `640x640` 输入。[`tools/export_qnn_models.py`](./tools/export_qnn_models.py) 可将网络输入重塑为更贴合横屏比例的静态 `640x320`（常见手机比例）与 `640x384`（16:9 / 16:10 平板与折叠屏比例），减少上下灰边无效计算，并导出 `*_fp16.onnx` 与高通 Hexagon NPU 适用的 `*_qnn_w8a16.onnx`（`QInt8` 权重 + `QUInt16` 激活，保留 FP32 输入/输出张量接口）。

```bash
# 安装 Python 依赖 (Python 3.10+)
pip install onnx onnxruntime onnxconverter-common numpy pillow

# 导出 640x320 与 640x384 的 FP16 及 QNN W8A16 模型
python tools/export_qnn_models.py --input autofightv13.onnx --outdir dist

# 可选：使用游戏战斗截图文件夹进行 W8A16 激活分布校准
python tools/export_qnn_models.py --input autofightv13.onnx --outdir dist \
    --calib-dir ./screenshots --calib-samples 64
```

选型参考：
- **高通骁龙机型（Hexagon V68~V85）**：优先导入 `autofightv13_640x320_qnn_w8a16.onnx`（尤其在骁龙 7+ Gen 2 等 VTCM 容量较小的平台上更易整图运行于 NPU）或 `autofightv13_640x320_fp16.onnx`，推理后端选择 `Hexagon NPU (QNN)` 或自动择优。
- **天玑 NPU** 使用 `autofightv13_640x320_mtk_fp32.tflite`，后端选择「天玑 NPU (LiteRT)」。同一模型支持 LiteRT CPU 对照。
- **WebGPU 或 NNAPI** 可使用 `autofightv13_640x320_fp16.onnx`，适用于天玑 / Exynos / Tensor 机型。
- **平板与折叠屏展开态**：可选用 `640x384` 对应模型以保留更多纵向画面信息。

## 从源码构建

环境要求：
- JDK 17+
- Android SDK（`compileSdk 37`、`targetSdk 36`、`minSdk 29`）
- Android NDK `29.0.13599879` 与 CMake `3.31.6`（构建时自动编译 `touch_mixer.cpp` 为 `libtouch_mixer.so` 并构建 `libvision_jni.so`）

```bash
git clone https://github.com/neverclover/Sudongzai.git
cd Sudongzai

# 运行标准版与 QNN 版 JVM 单元测试
./gradlew testStandardDebugUnitTest testQnnDebugUnitTest

# 分别构建 standard（精简版）与 qnn（骁龙 NPU 版）arm64-v8a Debug APK
./gradlew assembleStandardDebug assembleQnnDebug
```

目录结构：

```text
Sudongzai/
├── app/src/
│   ├── main/
│   │   ├── assets/endaxis_block_frames.json   # 干员技能动作帧时长表 (源自 MaaEnd)
│   │   ├── cpp/
│   │   │   ├── jni_vision.cpp                 # RGBA->NCHW 缩放预处理与 YOLO11 NMS 解码
│   │   │   └── touch_mixer.cpp                # Root EVIOCGRAB + /dev/uinput 16 槽位触控混流守护进程
│   │   └── java/com/endfield/combatassist/
│   │       ├── data/                          # DataStore 配置持久化与 APK/ZIP/ONNX 流式导入
│   │       ├── engine/                        # 战斗状态机、滑窗状态分析、EndAxis 排轴与旋转映射
│   │       ├── input/                         # Root uinput / Shizuku / 仅调试后端与权限辅助
│   │       ├── service/                       # 前台录屏与实时推理调度服务
│   │       ├── ui/                            # Compose 配置界面、触控测试面板与悬浮校准图层
│   │       └── vision/                        # ScreenCaptureManager 与 OnnxDetector 多后端推理封装
│   └── test/                                  # 状态机、分析器、时间轴与坐标映射单元测试
├── docs/assets/                               # 项目图标资源 (logo.svg / logo.png)
├── models/                                    # 战斗检测 ONNX 模型 (源自 MaaEnd 原版及衍生量化版，AGPL-3.0)
├── tools/export_qnn_models.py                 # 静态 640x320 / 640x384 FP16 & QNN W8A16 转换脚本
├── CONTRIBUTING.md                            # 贡献与开发规范
├── CONTRIBUTORS.md                            # 贡献者与 MaaEnd 上游贡献清单
├── LICENSE                                    # GNU AGPL-3.0 许可证全文
├── NOTICE                                     # 版权归属、上游致谢与免责声明摘要
└── THIRD_PARTY_NOTICES.md                     # 第三方组件与许可证清单
```

## 贡献者 (Contributors)

本项目遵循 GNU AGPL-3.0 协议，完整贡献归属请参阅 [`CONTRIBUTORS.md`](./CONTRIBUTORS.md)。特此单独列出上游核心贡献项目：

<table>
  <tr>
    <td align="center" width="130">
      <a href="https://github.com/MaaEnd/MaaEnd">
        <img src="https://avatars.githubusercontent.com/u/246811593?v=4" width="76" alt="MaaEnd" /><br />
        <strong>MaaEnd</strong>
      </a>
    </td>
    <td>
      <strong><a href="https://github.com/MaaEnd/MaaEnd">MaaEnd 原项目及全体贡献者 (Upstream Core Contributor)</a></strong><br />
      <sub>遵循 <a href="https://github.com/MaaEnd/MaaEnd/blob/v2/LICENSE">GNU AGPL-3.0</a> · <a href="https://github.com/MaaEnd/MaaEnd/graphs/contributors">MaaEnd 贡献者名单</a></sub><br />
      提供原版 YOLO11s 战斗目标检测模型 <code>models/autofightv13.onnx</code> 与 22 类检测标签体系、前台战斗滑动窗口状态分析参考设计，以及干员技能动作帧时长表 <code>app/src/main/assets/endaxis_block_frames.json</code>。
    </td>
  </tr>
</table>

## 版权归属、开源致谢与免责声明

### 1. 开源许可证

本项目（**速冻仔 / `Sudongzai`**，`Copyright (C) 2026 neverclover`）基于 [GNU Affero General Public License v3.0 (`GNU AGPL-3.0`)](./LICENSE) 开源发布。任何基于本项目的修改版本、衍生分发或网络服务部署，均须按照 GNU AGPL-3.0 条款开放对应源代码并保留完整的版权与上游归属声明（详见 [`NOTICE`](./NOTICE)、[`CONTRIBUTORS.md`](./CONTRIBUTORS.md) 与 [`THIRD_PARTY_NOTICES.md`](./THIRD_PARTY_NOTICES.md)）。

### 2. 上游项目致谢

- **[MaaEnd](https://github.com/MaaEnd/MaaEnd)**（Copyright (C) MaaEnd Contributors，遵循 **GNU AGPL-3.0**）：
  - 本项目在 [`models/`](./models/) 目录随库分发 MaaEnd 原版模型 `autofightv13.onnx` 及基于其静态重塑/量化转换的衍生模型（均以相同 **GNU AGPL-3.0** 协议发布，保留原始版权并在 [`models/README.md`](./models/README.md) 标明修改日期、变更内容与可复现转换脚本 [`tools/export_qnn_models.py`](./tools/export_qnn_models.py)）。
  - 同时复用了 MaaEnd 的 22 类战斗目标检测标签体系、滑动窗口状态分析参考设计及干员动作帧数据 [`app/src/main/assets/endaxis_block_frames.json`](./app/src/main/assets/endaxis_block_frames.json)。
- **[EndAxis](https://www.end-axis.com/)**：
  - 致谢 EndAxis 提供的社区排轴分享码格式规范，使本项目能够兼容并解析社区分享的干员技能轴。

### 3. 第三方开源组件与 SDK

- `onnxruntime-android`（MIT License，Copyright (C) Microsoft Corporation）
- `qnn-runtime` & `onnxruntime-android-qnn`（Qualcomm® AI Engine Direct SDK Maven Terms，Copyright (C) Qualcomm Technologies, Inc. —— 仅在 Gradle 构建期从 Maven Central 动态解析，本仓库不存储亦不分发相关专有二进制库）
- `Shizuku`（Apache-2.0，Copyright (C) RikkaApps）
- `libsu`（Apache-2.0，Copyright (C) John "topjohnwu" Wu）
- AndroidX / Jetpack Compose / Kotlinx（Apache-2.0，Copyright (C) Google LLC / AOSP & JetBrains s.r.o.）

完整依赖版本与协议说明见 [`THIRD_PARTY_NOTICES.md`](./THIRD_PARTY_NOTICES.md)。

### 4. 游戏知识产权与使用免责声明

1. **商标与著作权归属**：**《明日方舟：终末地》(Arknights: Endfield)**、**伊冯 (Yvonne)**、**速冻仔**及相关游戏名称、角色设定与标识均归 **上海鹰角网络科技有限公司 (Hypergryph) / GRYPHLINE** 所有。
2. **非官方独立项目**：本项目为个人发起的独立、非商业开源技术项目，与上海鹰角网络科技有限公司 (Hypergryph) 及 GRYPHLINE 不存在任何隶属、合作、授权、赞助或背书关系。
3. **无解包官方素材**：本仓库未包含、未分发任何从游戏客户端解包或提取的官方贴图、图标、模型或音频资源；项目图标 [`docs/assets/logo.svg`](./docs/assets/logo.svg) 为独立绘制的矢量图标。
4. **风险自担**：本软件仅在系统公开的屏幕采集与输入子系统层面运行，不修改游戏内存或网络通信；但使用第三方自动化输入工具仍可能违反游戏服务条款（Terms of Service）。本项目仅供个人学习研究与无障碍辅助技术交流，请勿用于商业用途或破坏游戏公平性的场景，使用者须自行承担由此产生的一切账号与合规风险。
