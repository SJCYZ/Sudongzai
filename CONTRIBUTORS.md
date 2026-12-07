# Contributors / 贡献者

本项目遵循 [GNU AGPL-3.0](./LICENSE) 开源协议，特此单独列出上游核心贡献项目与维护者的具体贡献归属。

## 核心上游贡献项目 (Upstream Core Contributor)

<table>
  <tr>
    <td align="center" width="140">
      <a href="https://github.com/MaaEnd/MaaEnd">
        <img src="https://avatars.githubusercontent.com/u/246811593?v=4" width="84" alt="MaaEnd" /><br />
        <strong>MaaEnd</strong>
      </a>
    </td>
    <td>
      <strong><a href="https://github.com/MaaEnd/MaaEnd">MaaEnd 原项目及全体贡献者 (MaaEnd Contributors)</a></strong><br />
      <sub>License: <a href="https://github.com/MaaEnd/MaaEnd/blob/v2/LICENSE">GNU AGPL-3.0</a> · <a href="https://github.com/MaaEnd/MaaEnd/graphs/contributors">查看 MaaEnd 完整贡献者列表</a></sub>
      <ul>
        <li><strong>战斗视觉检测模型与标签体系</strong>：提供原版 YOLO11s 战斗检测模型 <a href="./models/autofightv13.onnx"><code>models/autofightv13.onnx</code></a>（本仓库 <code>models/</code> 下全部 <code>640x320</code> / <code>640x384</code> FP16 与 QNN W8A16 量化模型均基于此衍生转换）及 22 类检测标签定义（<code>DetectionLabel.kt</code>）。</li>
        <li><strong>前台战斗分析思路参考</strong>：为滑动窗口状态平滑、HUD 空间聚类与状态机切换提供核心参考设计（<code>DynamicScreenAnalyzer.kt</code>）。</li>
        <li><strong>干员动作帧时长数据</strong>：提供干员技能阻塞帧率表 <a href="./app/src/main/assets/endaxis_block_frames.json"><code>app/src/main/assets/endaxis_block_frames.json</code></a>。</li>
      </ul>
    </td>
  </tr>
</table>

## 项目维护者 (Maintainer)

- **[neverclover](https://github.com/neverclover)**（Misaka No.10297）
  - Android 独立客户端与 Jetpack Compose 操作界面
  - Root `evdev` + `/dev/uinput` 16 槽位零断触混流守护进程（`touch_mixer.cpp`）与 Shizuku 注入后端
  - `MediaProjection` 硬件缩放采集、JNI 预处理与高通 QNN HTP / WebGPU / NNAPI / XNNPACK 推理封装
  - 静态 `640x320` / `640x384` FP16 与 QNN W8A16 离线模型转换脚本（`tools/export_qnn_models.py`）与前后台战斗状态机适配

## 生态协议致谢

- **[EndAxis 终末地排轴器](https://www.end-axis.com/)**：提供社区排轴分享码格式规范参考，支持在客户端内直接校验与执行排轴方案。
