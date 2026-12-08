# 战斗视觉检测模型与 GNU AGPL-3.0 合规说明

本目录包含用于 **速冻仔 (`Sudongzai`)** 的战斗目标检测 ONNX 与 LiteRT 模型文件，全部遵循 **[GNU Affero General Public License v3.0 (`GNU AGPL-3.0`)](../LICENSE)** 发布。

## 版权归属与上游贡献声明

- **原始上游项目**：**[MaaEnd](https://github.com/MaaEnd/MaaEnd)**
- **上游版权**：Copyright (C) MaaEnd Contributors
- **上游许可**：GNU Affero General Public License v3.0 (`GNU AGPL-3.0`)
- **ONNX 衍生模型转换修改者**：`neverclover`（遵循 GNU AGPL-3.0 第 5 条款完整保留原始版权声明、标明修改日期与修改内容，并以相同 AGPL-3.0 协议分发）

## 修改记录与文件清单（GNU AGPL-3.0 Section 5(a)）

| 文件名 | 类型与来源说明 | 修改日期 | 体积 | 适用场景 | SHA-256 |
| :--- | :--- | :--- | :--- | :--- | :--- |
| `autofightv13.onnx` | **MaaEnd 上游原版**（未修改，640×640 FP32） | 原版未改 | 36.2 MB | 原始上游对照基准与离线再量化输入源 | `84E3322E37A475E8729132D5F0B3C212B669F09E686DF9EC2C8788C1D139572D` |
| `autofightv13_640x320_qnn_w8a16.onnx` | **基于 MaaEnd 原版修改**：静态输入重塑为 `640×320` + QDQ `W8A16` 量化（`QInt8` 权重 / `QUInt16` 激活） | `2026-12-07` | 9.4 MB | **骁龙手机首选**（Hexagon NPU / QNN HTP V68–V85，含 8 Elite 与 7+ Gen 2） | `880DB55A1E023172F32EDCFFBF58CF89673E59613B002F1C3DEEFC05CC44D06C` |
| `autofightv13_640x384_qnn_w8a16.onnx` | **基于 MaaEnd 原版修改**：静态输入重塑为 `640×384` + QDQ `W8A16` 量化 | `2026-12-07` | 9.4 MB | 骁龙平板 / 折叠屏展开态（16:9 / 16:10 比例，Hexagon NPU） | `C43AADEAC15F3810CCB805B8B7ACBE0793EA4E84C598AB5B8ED8A5CA2C640667` |
| `autofightv13_640x320_fp16.onnx` | **基于 MaaEnd 原版修改**：静态输入重塑为 `640×320` + 内部 FP16 转换（保留 FP32 输入输出） | `2026-12-07` | 18.1 MB | 天玑 / Exynos / Tensor 手机（WebGPU / NNAPI） | `303B8B0B9D473D1941CCADA6C69CEA7FF829A687A3DF8F8B31ED409EAC5691C4` |
| `autofightv13_640x384_fp16.onnx` | **基于 MaaEnd 原版修改**：静态输入重塑为 `640×384` + 内部 FP16 转换 | `2026-12-07` | 18.1 MB | 非骁龙平板 / 折叠屏（WebGPU / NNAPI） | `FCC8466C3B2D78F890DD5F705067765B6F9CFD1CA5544CCFF8E74206EB629B7D` |
| `autofightv13_640x320_mtk_fp32.tflite` | MaaEnd 原版重塑后转换为静态 FP32，NHWC 图像输入、26 通道输出 | `2026-12-08` | 37,860,348 B | MediaTek LiteRT NPU / LiteRT CPU | `fe7871cff025e6a7d2ef794172195440c01f0340bf8c8373b2acb6d524c754f8` |

## 可复现的对应源码（Corresponding Source）

- ONNX 衍生模型的转换逻辑完整开源于 [`tools/export_qnn_models.py`](../tools/export_qnn_models.py)，可基于本目录下的上游原版 `autofightv13.onnx` 本地复现导出。
- 原始模型训练与上游维护代码请参阅 [MaaEnd 官方仓库](https://github.com/MaaEnd/MaaEnd)。

天玑版由本次适配基于 `autofightv13.onnx` 转换，沿用 MaaEnd 的 AGPL-3.0 许可和 22 类标签顺序。Linux Python 3.12 下安装 `onnx2tf==2.6.9`，执行 `python tools/export_mediatek_model.py` 可重建该文件。脚本在相同输入上比较 ONNX 和 LiteRT 的坐标与置信度，并可使用 `--screenshots` 加入实战截图。
