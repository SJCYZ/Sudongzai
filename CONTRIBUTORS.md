# Contributors / 贡献者

本项目遵循 [GNU AGPL-3.0](./LICENSE) 开源协议，特此清晰列出上游核心贡献项目、社区贡献者与项目维护者的具体贡献归属。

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

## 社区核心贡献者 (Community Contributors)

<table>
  <tr>
    <td align="center" width="140">
      <a href="https://github.com/qzygr">
        <img src="https://avatars.githubusercontent.com/u/183802179?v=4" width="84" alt="qzygr" /><br />
        <strong>@qzygr</strong>
      </a>
    </td>
    <td>
      <strong><a href="https://github.com/qzygr">qzygr</a></strong> — <sub>系统架构设计、产品体验规划与工程规范顾问</sub>
      <ul>
        <li><strong>前端信息架构与横屏/大屏适配（Issue #1）</strong>：提出按频次重排三栏入口、消除跨页重复推理组件、降级触控测试为二级页以及平板/横屏双栏与 <code>NavigationRail</code> 方案。</li>
        <li><strong>第三方依赖与推理分发规范（Issue #2）</strong>：提出多变体模型目录与后端匹配校验、应用内一键拉取模型清单、<code>standard</code> / <code>qnn</code> 双 Flavor 减包及 QNN Context Cache 优化。</li>
        <li><strong>免 Root 权限与触控重心重构（Issue #3）</strong>：提出以免 Root（Shizuku 主力 + <code>appops</code> 放行 + 无障碍兜底）为默认重心、Root 下沉为进阶增强的产品架构方向。</li>
        <li><strong>新手引导与防呆设计（Issue #4）</strong>：提出 4 步式首次启动 Onboarding 向导、启动前统一自检弹窗与首次校准提示。</li>
        <li><strong>OOP 模块解耦路线图（Issue #5）与可观测性体系（Issue #7）</strong>：提出 <code>AppConfig</code> 领域配置拆分、<code>MainViewModel</code> / <code>CombatPolicy</code> / <code>AssistPipelineController</code> 解耦方案以及 6 位错误码（<code>AABBCC</code>）× 分级轮转 <code>.log</code> 日志体系。</li>
      </ul>
    </td>
  </tr>
  <tr>
    <td align="center" width="140">
      <a href="https://github.com/SJCYZ">
        <strong>@SJCYZ</strong>
      </a>
    </td>
    <td>
      <strong><a href="https://github.com/SJCYZ">SJCYZ</a></strong> — <sub>核心稳定性、原生安全与推理性能优化贡献者</sub>
      <ul>
        <li><strong>Root 触控急停与热切换安全（PR #6）</strong>：基于内核时间戳重构 <code>EmergencyStopKey</code> 及原生 C++ 单元测试，杜绝急停后自动重连，完善运行时输入后端热切换与纯视觉严格阻断。</li>
        <li><strong>ONNX 推理与原子模型导入（PR #6）</strong>：实现静态模型零分配 I/O 缓冲复用（<code>ModelSession</code>）、会话原子切换、SHA-256 原子化模型校验导入与 P50/P95 延迟统计（<code>FrameLatencyWindow</code>）。</li>
        <li><strong>跨版本兼容与 CI 工程化（PR #6）</strong>：修复 Android 10 屏幕尺寸获取兼容（<code>DisplayBounds</code>）、有界 5 帧分析窗口、模型导出器流式校准单元测试及 GitHub Actions 自动化构建验证。</li>
      </ul>
    </td>
  </tr>
</table>

## 项目维护者 (Maintainer)

- **[neverclover](https://github.com/neverclover)**（Misaka No.10297）
  - Android 独立客户端与 Jetpack Compose 响应式界面
  - Root `evdev` + `/dev/uinput` 16 槽位零断触混流守护进程（`touch_mixer.cpp`）、Shizuku 注入与无障碍兜底后端
  - `MediaProjection` 硬件缩放采集、JNI 预处理与高通 QNN HTP / WebGPU / NNAPI / XNNPACK 推理封装
  - 静态 `640x320` / `640x384` FP16 与 QNN W8A16 离线模型转换脚本（`tools/export_qnn_models.py`）与前后台战斗状态机适配

## 生态协议致谢

- **[EndAxis 终末地排轴器](https://www.end-axis.com/)**：提供社区排轴分享码格式规范参考，支持在客户端内直接校验与执行排轴方案。
