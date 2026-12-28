# Phase 2.9-A.2-R1 摄像机采样来源、性能及边界测试收口报告

## 1. 审查基线

| 项目 | 值 |
|---|---|
| 仓库 | `Theopote/Director_Mod` |
| 分支 | `main` |
| 基线 Commit | `2ef1a4d82d5a95f567e233f766cf699b1b02cf72` |
| 前置报告 | `docs/reviews/phase-2.9-a2-camera-program-preview.md` |
| 冻结模块 | 演员系统、容器系统零改动 |

---

## 2. 实际发现的问题及代码位置

| 编号 | 级别 | 发现来源 | 代码位置 | 问题描述与处理 |
|---|---|---|---|---|
| **A2-01 (R1.1)** | P1 | 代码审查 + 单测确认 | `TimelineCameraController.java` (`resolveDeterministicClipEndSample`, `isProvenanceValidForStaticFallback`) | `LiveSampleProvenance.sampleTime` 未参与校验，同一片段内部若从 `2.0s` 非连续跳到 `10.0s` 停播、或关键帧轨道任意时间停播，可能错误沿用旧时间样本。**已修复**：强制校验时间连续性 `|time - prov.sampleTime| <= 0.10s` 且采样时间位于片段/关键帧有效范围内。 |
| **A2-02 (R1.2)** | P1 | 实测基准确认 | `TimelineCameraController.java` (`updateOwnerAndSample` `PROGRAM_PREVIEW` 分支) | 之前每帧直接调用无状态 `resolveExportSample()`，导致 500 切点场景下每帧重复回溯全量切点与深拷贝片段（均值 `1.4466 ms/帧`，`P99 = 3.3438 ms`）。**已做最小局部优化**：复用 `applySampleForExport` 已有的 `ensureCameraDataBuilt(cut)` 切点缓存与 `ExportCameraCoverage.holdSample()`，均值降至 `0.0131 ms/帧`（**-99.1%**），未引入新全局缓存。 |
| **R1.4-01** | P1 | 源码检查新发现 | `TimelineCameraController.java` (`updateOwnerAndSample`) | 成片预览模式下暂停后，若用户通过鼠标/WASD/定位世界对象手动释放控制权（`previewing = false`），原代码下一帧仍无条件进入成片预览分支把摄像机抢回 `TIMELINE`。**已修复**：暂停态仅在 `playing \|\| scrubbing \|\| previewing` 为真时接管，且暂停态若 `model.getCurrentTime()` 变化自动刷新采样。 |
| **R1.4-02** | P2 | 源码检查新发现 | `TimelineCameraController.java` (`setWorkMode`, `activateTrack`) | 导出进行中调用 `setWorkMode` 原本仍会改写 `workMode` 字段；成片预览暂停态切换激活轨道时未刷新预览画面。**已修复**：导出期间忽略模式切换，切换轨道时在成片预览暂停态自动刷新。 |
| **A2-03 (R1.3)** | P2 | 代码审查确认 | `Phase29A2CameraProgramPreviewTest.java` | 原测试缺少同片段非连续跳转、切点移动/删除及 Undo/Redo、动态禁用/删除/静音恢复、成片预览运行时与导出全参数对比、真实 `PlayerCameraRecorder.request()` 互斥及相对路径跨轨道离线查询隔离测试。**已补齐 `t11`–`t16`（共 16 项）**。 |

---

## 3. 实际修改文件

1. [TimelineCameraController.java](file:///d:/development/DC/director/src/main/java/com/director/timeline/playback/camera/TimelineCameraController.java) — R1.1 采样时间连续性验证、R1.2 成片预览复用 `ensureCameraDataBuilt(cut)` 热路径、R1.4 暂停手动释放/导出锁/轨道切换控制权修复。
2. [Phase29A2CameraProgramPreviewTest.java](file:///d:/development/DC/director/src/test/java/com/director/timeline/playback/camera/Phase29A2CameraProgramPreviewTest.java) — 新增 `t11`–`t16`（6 项新测试方法，含 R1.2 性能基准与全部 R1.3 场景，总计 16 项）。
3. [docs/reviews/phase-2.9-a2-r1-camera-preview-hardening.md](file:///d:/development/DC/director/docs/reviews/phase-2.9-a2-r1-camera-preview-hardening.md) — 本审查报告。

---

## 4. 样本时间验证规则（R1.1）

定义连续交接最大单步步长 `MAX_CONTINUOUS_HANDOFF_GAP = 0.10f`（对应正常播放/拖动停住时的单帧时间推进，不扩大固定容差）：

1. **优先确定性采样**：`setStaticPreviewAt()` 始终先尝试当前时间离线采样 `applySampleAtTime(timeSeconds)`。
2. **次优先确定性片段终点采样（`resolveDeterministicClipEndSample`）**：仅当 `prov` 同时满足：
   - 同模型、同轨道、同切点、同已启用片段实例；
   - `prov.sampleTime()` 严格位于 `[clip.getStartTime(), clip.getEndTime())`；
   - `|timeSeconds - prov.sampleTime()| <= 0.10f`（连续播放至终点，拒绝非连续跳转）；
   - `timeSeconds` 位于 `[clip.getEndTime(), clip.getEndTime() + 0.05f]`；
   才调用 `ExportCameraCoverage.holdInstantForClipEnd(clip)` 获取精确确定性终点姿态。
3. **末优先实时回退（`isProvenanceValidForStaticFallback`，用于无前序锚点相对路径正常暂停）**：
   - 必须满足 `|timeSeconds - prov.sampleTime()| <= 0.10f`、同模型/同轨道/未静音/同切点；
   - 片段轨道：片段已启用且在轨道中，`prov.sampleTime()` 落在片段内，且停播时间在片段内或紧贴右边界 `[endTime, endTime + 0.05f]`；
   - 纯关键帧轨道：关键帧列表非空，且 `prov.sampleTime()` 与 `timeSeconds` 均落在关键帧时间覆盖区间 `[firstT, lastT + 0.05f]` 内。

---

## 5. R1.2 成片预览性能测试结果及优化前后对比

测试夹具：`Phase29A2CameraProgramPreviewTest.t16_programPreviewPerformanceBenchmarksR12`（纯 Java Headless 基准，每场景冷启动 1 次 + 连续 60 帧播放统计 `avg / P95 / P99` + 20 次随机跳转均值 `rndAvg`）：

| 场景 | 优化前 `avg` | 优化后 `avg` | 降幅 | 优化前 `P95` | 优化后 `P95` | 优化后 `P99` | 优化后 `cold` | 优化后 `rndAvg` |
|---|---:|---:|---:|---:|---:|---:|---:|---:|
| `CustomCuts_10` | `0.1186 ms` | `0.0266 ms` | **-77.6%** | `0.2768 ms` | `0.0637 ms` | `0.4052 ms` | `0.303 ms` | `0.1266 ms` |
| `CustomCuts_100` | `0.4556 ms` | `0.0237 ms` | **-94.8%** | `0.8770 ms` | `0.0923 ms` | `0.2367 ms` | `1.078 ms` | `0.2867 ms` |
| `CustomCuts_500` | `1.4466 ms` | `0.0131 ms` | **-99.1%** | `2.4145 ms` | `0.0550 ms` | `0.1501 ms` | `4.174 ms` | `1.2619 ms` |
| `MixedRelativeMultiTrack` | `0.1289 ms` | `0.0048 ms` | **-96.3%** | `0.3214 ms` | `0.0087 ms` | `0.0264 ms` | `0.529 ms` | `0.0898 ms` |
| `FollowPath` | `0.0040 ms` | `0.0018 ms` | **-55.0%** | `0.0127 ms` | `0.0031 ms` | `0.0175 ms` | `0.034 ms` | `0.0042 ms` |

**瓶颈分析与局部优化说明**：
- 优化前 `PROGRAM_PREVIEW` 在 `updateOwnerAndSample()` 中每帧调用无状态 `resolveExportSample()`，导致每帧重复扫描全量切点（500 切点下 `avg = 1.4466 ms`）、重复收集排序关键帧并深拷贝轨道片段。
- 优化后在 `PROGRAM_PREVIEW` 热路径直接复用 `applySampleForExport` 既有的 `ensureCameraDataBuilt(cut)` 切点缓存 + `sampler.sample()` + `ExportCameraCoverage.holdSample()`，**未新增任何全局缓存**，连续播放不再重复回溯前序切点，同时离线查询 `resolveExportSample()` 仍保持 100% 零副作用。

---

## 6. R1.4 成片预览模式控制权状态转换结果

| 操作 | 成片预览模式下的控制权行为 | 状态 |
|---|---|---|
| 暂停后手动操作摄像机（鼠标/WASD） | `releaseCameraToPlayer()` 置 `previewing = false, owner = PLAYER`，下一帧 `updateOwnerAndSample()` 不再抢回控制权 | 已修复并单测验证（`t14`） |
| 进入及退出单帧关键帧预览（`previewKeyframeDirect`） | `previewing = true, previewSample = toSample(kf)`，保持直通预览直至玩家输入释放或再次播放/拖动 | 已核查 |
| 定位到世界对象（`WorldFocusService`） | 释放静态预览交由玩家移动至目标对象，下一帧不再被成片预览抢回 | 已修复 |
| 切换当前摄像机轨道（`activateTrack`） | 暂停且 `previewing = true` 时自动按新激活轨道刷新成片预览画面 | 已修复 |
| 启动摄像机录制（`PlayerCameraRecorder.request`） | 立即自动退出成片预览切回 `FREE_EDIT` 并释放控制权 | 已单测验证（`t14`） |
| 导出过程中切换模式 | `setWorkMode()` 在 `VideoExportManager.isExporting()` 为真时直接忽略 | 已修复 |
| 关闭 Director / 切换工程 / 切换世界 | 重置为 `FREE_EDIT`、清空 `lastLiveProvenance`/`sampledCut`/`scheduledSeed`、释放控制权 | 已单测验证（`t06`） |

---

## 7. 自动化测试结果

- `Phase29A2CameraProgramPreviewTest`：**16 / 16 通过**（本轮新增 6 项 `t11`–`t16`）。
- 全量摄像机、导出、时间线及国际化回归测试结果见本次交付运行输出（0 失败，0 跳过）。

---

## 8. 无法通过 Headless 自动化测试确认的真机验收项目

以下涉及真实 Minecraft 客户端渲染循环、窗口输入、服务端传送与真实 FFmpeg 编码器进程，明确列为真机验收项（不以 Headless 模拟替代）：

1. **真实录屏起止生命周期**：在成片预览模式下通过游戏内菜单/快捷键启动并取消/完成 `PlayerCameraRecorder` 录制，验证视角切换流畅且无控制权残留。
2. **真实视频导出完成与取消恢复**：在成片预览模式下发起真实 MP4 导出，分别测试导出完成与中途取消，确认导出后自动恢复成片预览模式且画面无辅助线残留。
3. **成片预览暂停后手动移动与世界工具交互**：在成片预览暂停状态下移动鼠标/WASD、使用世界定位、放置演员/灯光与右键取消，确认摄像机不被抢回且工具交互正常。
4. **小分辨率窗口下时间线控制栏排版**：确认控制栏「自由编辑 / 成片预览」按钮在不同 GUI Scale 下无裁切或重叠。
5. **Sodium + Iris + BSL 光影兼容**：确认光影下路径线、3D 视锥体及导出成片画质均正常。
