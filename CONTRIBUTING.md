# Contributing to 速冻仔 (Sudongzai)

感谢参与 **速冻仔 (`Sudongzai`)** 的开发与维护。在提交 Issue 或 Pull Request 前，请阅读以下构建说明、工程约束与开源合规规范。

---

## 1. 开发环境要求

| 工具 / 组件 | 版本要求 | 说明 |
| :--- | :--- | :--- |
| **JDK** | Java 17+ | Gradle 构建与 Kotlin `jvmTarget = 17` 依赖 |
| **Android SDK** | `compileSdk 37` / `targetSdk 36` / `minSdk 29` | Android 10 (API 29) 及以上系统 |
| **Android NDK** | `29.0.13599879` | 编译 JNI 预处理库 (`jni_vision.cpp`) 与 Root 触控守护程序 (`touch_mixer.cpp`) |
| **CMake** | `3.31.6` | 构建 `libvision_jni.so` |
| **目标架构 (ABI)** | `arm64-v8a` | 64 位 ARM 安卓设备 |
| **Python** *(可选)* | Python 3.10+ | 离线运行 `tools/export_qnn_models.py` 转换静态 FP16 / QNN W8A16 模型时使用 |

请在项目根目录下的 `local.properties`（已被 `.gitignore` 忽略，请勿提交）中配置本地 Android SDK 路径，或设置环境变量 `ANDROID_HOME`：

```properties
sdk.dir=/path/to/your/Android/Sdk
```

---

## 2. 构建与测试

提交代码变更前，请确认 JVM 单元测试与 Debug APK（含原生 C++ 产物）均能正常通过编译与测试：

```bash
# 1. 运行 JVM 单元测试（状态机、滑窗分析器、EndAxis 时间轴、旋转坐标映射、模型流式导入等）
./gradlew testDebugUnitTest

# 2. 编译原生守护程序 (libtouch_mixer.so)、JNI 视觉库 (libvision_jni.so) 并打包 Debug APK
./gradlew assembleDebug
```

说明：`app/build.gradle.kts` 中的 `buildTouchMixer` 任务会在 `preBuild` 阶段调用 NDK `clang++` 将 `src/main/cpp/touch_mixer.cpp` 编译为 `arm64-v8a/libtouch_mixer.so`，以适配 Android 10+ `nativeLibraryDir` 执行权限约束并由 `su` 进程直接拉起。

---

## 3. 核心工程约束

1. **Root 触控安全机制 (`touch_mixer.cpp`)**：
   - 任何涉及 `EVIOCGRAB` 接管物理触摸屏的修改，必须完整保留两项安全退出机制：
     1. **连按 3 次音量下键强制退出**（1500 ms 内检测到 3 次 `KEY_VOLUMEDOWN` 立即释放全部虚拟触点、解除 `EVIOCGRAB` 并退出进程）；
     2. **父进程存活保护 (`STDIN` `EPOLLHUP` / `read == 0`)**：主应用退出或异常终止时，守护进程必须自动释放物理屏并销毁 `uinput` 设备。
   - 保持真实手指触控槽位（Slot 0~9，保留压力与触面参数透传）与辅助点击槽位（Slot 10~15）的严格隔离及 `BTN_TOUCH` 引用计数同步。

2. **屏幕采集与推理路径 (`ScreenCaptureManager.kt` + `jni_vision.cpp` + `OnnxDetector.kt`)**：
   - 推理热路径中避免分配临时 `Bitmap` 或产生额外数组拷贝，保持 `ImageReader` RGBA 缓冲区经 JNI 单趟缩放与归一化直写 `FloatBuffer` 的数据流。
   - 调整 `OnnxDetector` 推理后端回退逻辑时，需区分底层驱动初始化失败与算子级回退，避免不可用的硬件后端静默退化至低效混合执行。

3. **状态机确定性与单元测试 (`CombatEngine.kt` + `DynamicScreenAnalyzer.kt`)**：
   - `CombatEngine` 通过注入的 `clockMs: () -> Long` 控制冷却、闪避打断终结技长按、二段补按、大招特写/菜单界面暂停点击与排轴时序。
   - 修改战斗决策或滑窗滤波逻辑时，请在 `app/src/test/` 中补充对应的确定性单元测试。

4. **非侵入客户端边界**：
   - 本项目严格限定在系统公开的屏幕图像采集（`MediaProjection`）与系统输入接口（Linux `uinput` / Shizuku `InputManager`）范围内运行。严禁提交任何读取或修改游戏进程内存、Hook 客户端二进制文件或拦截网络通信的代码。

---

## 4. 版权、模型权重与资源规范

所有提交至本仓库的代码与资源须遵守以下合规要求：

- **模型权重合规与二进制管理**：
  - 仓库仅在 `models/` 目录维护经 AGPL-3.0 合规声明与 SHA-256 校验登记的模型文件（源自上游 [MaaEnd](https://github.com/MaaEnd/MaaEnd) 原版及通过 `tools/export_qnn_models.py` 生成的衍生模型）；任何对模型的修改或新增都须同步更新 `models/README.md` 的修改日期、说明与校验和，严禁提交来历不明的闭源权重或 `.apk` 构建产物。
- **禁止提交任何解包或提取的官方游戏资源**：
  严禁引入从《明日方舟：终末地》客户端解包或提取的贴图、图标、字体、模型、音频或数据文件。仓库中的图标与图形资源（如 `docs/assets/logo.svg`）须为独立绘制的原创矢量图形。
- **维护第三方开源归属声明**：
  新增第三方库或参考上游算法与数据时，须同步更新 [`NOTICE`](./NOTICE) 与 [`THIRD_PARTY_NOTICES.md`](./THIRD_PARTY_NOTICES.md)，且所引入组件的许可证必须与 **GNU AGPL-3.0** 兼容。

---

## 5. Issue 与 Pull Request 说明

- **反馈推理或触控兼容性问题时**，建议附上：
  1. 设备型号与 SoC 平台（如骁龙 8 Elite、骁龙 8 Gen 3、骁龙 7+ Gen 2、天玑机型等）；
  2. Android 系统版本及权限环境（Magisk / KernelSU / APatch / Shizuku）；
  3. 应用内测速显示的推理后端名称、单帧耗时及所导入的模型分辨率（`640x320` / `640x384` / `640x640`）；
  4. 「触控测试」面板中的多指滑动与辅助点击并发测试结果。
- **开源协议确认**：
  向本仓库提交 Pull Request 即表示你确认所提交内容为本人原创（或具备合法开源授权），并同意按照 [`LICENSE`](./LICENSE) 中的 **GNU Affero General Public License v3.0 (`GNU AGPL-3.0`)** 条款发布。
