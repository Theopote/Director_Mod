# Phase 2.9-A.1 摄像机基础架构与采样一致性专项审查报告

## 1. 审查基线

| 项目 | 值 |
|---|---|
| 仓库 | `Theopote/Director_Mod` |
| 分支 | `main` |
| 审查基线 Commit | `8b9ebf968df87038b18efd884c9968ba5489d23d` |
| 关联前序实现 | Phase 2.9 Stage 1–4（`Phase29CameraStage1BoundaryTest`、无缝停播交接、全类型 FOV 覆写与 3D 视锥体、右键重置与轨道区菜单） |
| 演员系统状态 | Phase 2.8-G.3.5 已冻结（`PASS / FROZEN`），本轮未修改任何冻结的演员运行时逻辑 |

---

## 2. 摄像机架构与控制权状态转换矩阵（Task A.1.1）

### 2.1 分层架构

1. **编辑层**：时间线轨道与片段菜单（`TimelineContextMenuFactory`）、属性面板（`CameraKeyframePropertyAdapter` 及 6 类 `*PathClipPropertyAdapter`）、曲线编辑器（`CameraGraphEditor`）、世界路径工具（`CameraPathEditController`）。
2. **数据模型层**：`CameraKeyframe`、`CameraPathClip`（`Custom` / `Orbit` / `Dolly` / `Crane` / `Follow` / `Recorded`）、`CameraViewportProfile`。
3. **采样与运行时层**：`CameraTrackSampler`、`TimelineCameraPathManager`、`TimelineCameraController`、`CameraRuntime`、`CameraAccessor`。
4. **渲染与导出层**：`CameraMixin`、`CameraRenderOverride`、`CameraPathRenderer`、`CameraHudOverlayRenderer`、`CameraDepthOfField`、`ExportCameraCoverage`、`ExportCameraEntryPreflight`。

### 2.2 控制权状态转换矩阵

原则：任意时刻仅存在唯一权威控制源（`CameraRuntime.Owner.PLAYER` 或 `CameraRuntime.Owner.TIMELINE`）。

| 状态 / 事件 | 进入后 Owner | `timelineActive`（输入锁定） | `allowRuntimeSeed` | 退出 / 清理路径 |
|---|---|---|---|---|
| 玩家自由视角 | `PLAYER` | `false` | N/A | `CameraMixin` 每帧上报 `reportPlayerView` |
| 时间轴播放（有有效样本） | `TIMELINE` | `true` | `true`（非排期切点） | 播至无样本空档或停止播放 |
| 时间轴播放（前导/尾部空档） | `PLAYER` | `false` | `true`（非排期切点） | 进入下个片段自动切回 `TIMELINE` |
| 停止播放 / 结束拖动（有效片段内或右边界 `±0.15s`） | `TIMELINE`（静态预览） | `false` | `false` | 玩家输入 → `releaseCameraToPlayer(true)` 无缝交接 |
| 停止播放 / 结束拖动（失效/静音/禁用/远空档） | `PLAYER` | `false` | `false` | `releaseCameraToPlayer(false)`（不传送玩家） |
| 拖动播放头（Scrubbing） | 有样本 `TIMELINE`，无样本 `PLAYER` | 有样本 `true` | `false` | `endScrubbing()` 进入静态预览或释放 |
| 静态预览（`previewAt` / `jumpToTimeAsPlayer`） | 有样本 `TIMELINE`，无样本 `PLAYER` | `false` | `false` | 玩家鼠标/WASD → `releaseCameraToPlayer(true)` |
| 属性面板实时预览（`previewKeyframeDirect`） | `TIMELINE` | `false` | `false` | 玩家输入释放；播放/导出时自动屏蔽 |
| 摄像机录制（`PlayerCameraRecorder.active()`） | `PLAYER` | `false` | N/A | `updateOwnerAndSample` / `stopPlayback` 显式早退 |
| 视频导出（轨道模式 `applySampleForExport`） | `TIMELINE` | `true` | `false` | 导出结束/取消/异常 → `restoreStateAfterExport` |
| 视频导出（玩家模式 `preparePlayerCameraForExport`） | `PLAYER` | `false` | N/A | 导出结束后恢复原编辑器状态 |
| 工程切换（`init(newModel)`） | `PLAYER` | `false` | `false` | 清理 `sampledTrack`/`sampledCut`/`scheduledSeed`/路径缓存 |
| Director 关闭（`onTimelineUiClosed`） | `PLAYER` | `false` | `false` | 停止播放与拖动、清理缓存、重置控制权与准星 |
| 世界切换 / 模型解绑（`onModelDetached`） | `PLAYER` | `false` | `false` | 清理全部轨道引用、切点缓存、路径缓存与控制权 |

---

## 3. 各采样入口调用链（Task A.1.2）

| 入口 | 调用链 | 是否改写运行状态 | `allowRuntimeSeed` | 空档策略 |
|---|---|---|---|---|
| `CameraTrackSampler.sample(t)` | `sampleAtTime(t)` → PathClip / Keyframes → `applyActorFraming`（含 `fovOverride`） | 是（更新 `lastActivePathClip`/`lastSample`） | 遵循当前标志 | 夹心空档 `sampleGap()` 保持前序终点；前导/尾部空档返回 `empty` |
| `CameraTrackSampler.tick(model)` | 播放/拖动 → `sampleAtTime(t)`；停止 → `onStop()` | 是 | 遵循当前标志 | 同上 |
| `CameraTrackSampler.sampleSnapshot(track, frames, t, seed)` | 创建脱离实例的临时 `CameraTrackSampler` + 深拷贝 clips/keys → `sample(t)` | **否（零副作用）** | 强制 `false` | 同上 |
| `TimelineCameraController.applySampleAtTime(t)` | `sampler.sample(t)` → `runtime.applyTimelineSample` | 是 | 由调用方设定 | 同上 |
| `TimelineCameraController.applySampleForExport(t)` | `resolveCameraCut` → `ensureCameraDataBuilt` → `sampler.sample(t)` → 缺省时 `ExportCameraCoverage.holdSample` → `runtime.applyTimelineSampleAndTakeOwnership` | 是（导出独占） | 强制 `false` | 全空档确定性保持；无法解析则抛异常 |
| `TimelineCameraController.resolveExportSample(t)` | `resolveCameraCut` → `sampler.sampleSnapshot` → 缺省时独立 `offlineProbe` 调用 `ExportCameraCoverage.holdSample` | **否（本轮已修复 A-05）** | 强制 `false` | 与 `applySampleForExport` 完全一致 |
| 路径可视化采样（`CameraPathRenderer.resolveCurrentRenderSample`） | `controller.sampleSnapshot(t)` → 运行态只读回退 → `pathManager.sample(t)` | **否（零副作用）** | 强制 `false` | 覆盖全部 6 类 PathClip 与关键帧 |
| 导出预检采样（`ExportCameraEntryPreflight`） | 独立 `new CameraTrackSampler()` → `relativeEntryIssue` + `ExportCameraCoverage.canResolve` | **否（零副作用）** | 强制 `false` | 与 `applySampleForExport` 完全一致 |

---

## 4. 已确认问题及源码位置

| 编号 | 级别 | 结论 | 源码位置 | 问题描述与处理状态 |
|---|---|---|---|---|
| **A-01** | P1 | **源码确认**（待交互确认） | `TimelineCameraController.java` L407–445, L704–737 | 实时播放/拖动在前导空档与尾部空档释放回 `PLAYER`，而视频导出通过 `ExportCameraCoverage.holdSample()` 保持确定性镜头姿态（夹心空档两者均保持前序终点）。按任务规范，涉及用户交互语义变更，**本轮不直接改交互，已在第 10 节提出拟议方案**。 |
| **A-02** | P1 | **源码确认 · 本轮已修复** | `TimelineCameraController.java` L578–618 | `setStaticPreviewAt()` 之前无条件沿用 `fallbackLiveSample`，在轨道静音、片段禁用或远离片段的纯空档停播时可能残留旧镜头画面。本轮新增 `canRetainFallbackLiveSample()` 严格限定仅在有效未静音轨道的激活片段内或已启用片段右边界 `±0.15s` 内才允许保留。 |
| **A-03** | P2 | **基准实测 · 当前无瓶颈** | `TimelineCameraController.java` L227–266 | `resolveCutSeed()` 会按时间顺序回溯历史切点。本轮 10 / 100 / 500 切点实测（见第 8 节）：500 切点冷回溯 `3.534 ms`、热播放 `0.0177 ms/帧`，当前无性能瓶颈，按要求暂不引入复杂缓存架构。 |
| **A-04** | P2 | **源码确认 · 本轮已修复** | `docs/camera_system_behavior.md` | 旧文档仍称轨道导出空档使用玩家视角，与 `ExportCameraCoverage` 实际代码矛盾。本轮已全面同步文档。 |
| **A-05** | P1 | **源码确认 · 本轮已修复** | `TimelineCameraController.java` L742–764 | `resolveExportSample()` 原本调用 `ensureCameraDataBuilt(cut)` 与 `sampler.setAllowRuntimeSeed(false)`，在离线查询时意外修改实时播放状态与切点缓存。本轮已重构为纯离线零副作用查询。 |
| **A-06** | P2 | **源码确认 · 本轮已修复** | `TimelineCameraController.java` L99–113, L145–155, L373–392 | `onModelDetached()`、`init()`、`onTimelineUiClosed()` 未清空 `sampledCut` 与 `scheduledSeed`，工程切换可能短暂持有旧工程轨道/样本引用。本轮已补齐彻底清理。 |

---

## 5. 尚未确认的风险（推测风险）

1. **高密度相对路径串联多轨切点（100+ 连续相对 Dolly/Crane/Orbit）**：本轮 500 切点基准使用的是自包含 `CustomPathClip`；若极端工程中 500 个切点全部是互相依赖前序的相对路径且每帧跨切点随机拖动，冷解析耗时可能高于 `3.5 ms`（常规创作场景极少出现，留待后续性能阶段观察）。
2. **录制与多机位切点并发触发边界**：`PlayerCameraRecorder.active()` 期间 `updateOwnerAndSample()` 直接早退，但真机中若用户在录制开始前恰好处于排期切点边缘，需真机核验录制起止帧是否完全无跳变。
3. **跨世界切换后客户端 `MinecraftClient.player` 重建瞬间**：无缝交接 `handoffCameraToPlayer` 在服务端线程执行 `requestTeleport` 时已检查 `isRemoved()`、世界边界与区块加载状态，仍建议在跨维度切换时做真机抽检。

---

## 6. 实际修改内容

1. [TimelineCameraController.java](file:///d:/development/DC/director/src/main/java/com/director/timeline/playback/camera/TimelineCameraController.java)
   - 修复 **A-02**：新增 `canRetainFallbackLiveSample()` 守卫 `setStaticPreviewAt()` 的 `fallbackLiveSample` 回退分支。
   - 修复 **A-05**：重写 `resolveExportSample()` 为纯离线无副作用查询（使用独立 `offlineProbe` 传入 `ExportCameraCoverage.holdSample`）。
   - 修复 **A-06**：在 `onModelDetached()`、`init()`、`onTimelineUiClosed()` 同步清空 `sampledCut = null` 与 `scheduledSeed = null`。
2. [Phase29A1CameraCoreAuditTest.java](file:///d:/development/DC/director/src/test/java/com/director/timeline/playback/camera/Phase29A1CameraCoreAuditTest.java)
   - 新增 8 项 A.1 专项回归与基准测试（`t01`–`t08`）。
3. [docs/camera_system_behavior.md](file:///d:/development/DC/director/docs/camera_system_behavior.md)
   - 修复 **A-04**：完整更新 7 大运行规则与边界规范。

---

## 7. 自动化测试结果（自动化验证）

- 新增专项套件：`Phase29A1CameraCoreAuditTest` — **8 / 8 通过**（0 失败，0 跳过）。
- 摄像机与导出相关回归套件：`*Camera*Test`、`*Export*Test` — **全部通过**（具体全量结果见本次交付汇报）。

---

## 8. 性能测试结果（纯 Java Headless 基准，Task A.1.4）

测试夹具：`Phase29A1CameraCoreAuditTest.t08_multiTrackCutBenchmark10_100_500`（双摄像机轨道交替切点，尾部切点冷解析 + 连续 60 帧热播放均值）：

| 切点规模 | 尾部切点冷解析 (`coldTailResolve`) | 热播放单帧均值 (`warmPerFrame`) | 结论 |
|---|---:|---:|---|
| **10 个切点** | `0.075 ms` | `0.0223 ms` | 极低开销 |
| **100 个切点** | `0.853 ms` | `0.0122 ms` | 极低开销 |
| **500 个切点** | `3.534 ms` | `0.0177 ms` | 远低于 16.6 ms 帧预算，无需复杂缓存重构 |

---

## 9. 尚需真机验收的项目（真机验证）

1. 在片段末尾停止播放后移动鼠标/WASD，验证无缝原地起飞自由移动；对比在禁用片段或静音轨道时停播，确认不会锁死旧画面。
2. 多摄像机轨道同时间戳切点与静音切换时，观察主视口与时间线顶部激活色带一致。
3. 导出含前导空档、夹心空档、尾部空档的序列，核对导出视频画面与 `ExportCameraCoverage` 保持规则一致，且取消导出后编辑器状态完整恢复。
4. Sodium + Iris + BSL 光影下验证：关键帧景深自动提示暂停且不黑屏、路径线与 3D 视锥体可见且导出画面中无辅助线残留。

---

## 10. 下一阶段建议 & A-01 交互方案待确认

### 针对 A-01 的拟议方案（等待确认后再实施）
为了在不破坏现有自由编辑体验的前提下消除「编辑预览」与「导出成片」在前导/尾部空档上的差异，建议在时间线控制栏提供一个轻量级切换开关（默认关闭，保持自由编辑）：
- **自由编辑模式（默认）**：沿用当前行为——前导/尾部空档释放回 `PLAYER`，方便导演随时移动构图、放置演员或补录关键帧；夹心空档保持前序镜头。
- **成片预览模式（Program Preview）**：开启后，`updateOwnerAndSample()` 在空档时直接复用 `ExportCameraCoverage.holdSample()`，使时间线播放与最终导出的每一帧画面 100% 一致。

### 下一阶段推进建议
待确认 A-01 方案及本轮代码复审后，建议按既定路线进入 **Phase 2.9-B（镜头片段与多轨道管理）**，重点收口多机位切点编辑、片段重叠/静音边界及轨道管理交互一致性。
