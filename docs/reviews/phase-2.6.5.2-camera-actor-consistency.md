# Phase 2.6.5.2 — 相机与演员动画采样一致性专项

## 1. 基线

| 项 | 值 |
|----|----|
| 任务书 HEAD（2.6.5.1-R1 验收） | `f1954b2755abc681e24de8982a25e347139c4e54` |
| 本轮工作父提交 | `e203546e473278ff2accc562e2aeee8985672a97` |
| 范围 | DIR-032-01 … DIR-032-05；**不**进入 2.6.5.3 |
| 构建 | `.\gradlew.bat test build` → 见文末 |

## 2. 已确认问题与未复现风险

### DIR-032-01（已确认并修复）

`CameraTrackSampler` 在 PathClip `lookAt == null`（Dolly/Crane 保持构图）时，若 `entryOrientationClip` 未绑定，会无条件读取 `lastSample` 朝向。

复现：先以 `allowRuntimeSeed=true` 用玩家姿态进入锚定 Dolly，再 `setAllowRuntimeSeed(false)`（丢弃 RUNTIME 入口与 `entryOrientation`，但保留 `lastSample`），同刻再采样 → 朝向仍为污染值；冷启动确定性采样则为默认/入口值。

`onStop()` 保留 `lastSample` 的实时预览语义保留；确定性路径不再使用该回退。

### DIR-032-02（功能完善）

相对 Dolly/Crane/Orbit 在无前序镜头、无切镜种子、无固定锚点时，导出采样为空（正确拒绝玩家姿态）。属性面板与时间线菜单已有固定起点（`AlignStartToCurrentPosition=false` + start position）。缺口是导出预检未提前报错。

本轮新增 `ExportCameraEntryPreflight`，并接入 `VideoRenderPipeline.requireCameraTrack`。**禁止**将玩家实时相机作为离线隐式入口。

### DIR-032-03（测试覆盖）

对照矩阵测试覆盖 Custom / Recorded / Dolly / Crane / Orbit / Follow（录制运动）及空隙：顺序、逆序、乱序、重复×10、冷启动、`sampleSnapshot`。角度比较含周期等价。

### DIR-032-04（调用链检查，无新缺陷）

| 环节 | 结论 |
|------|------|
| `TimelineCameraController` → `sampleHistoricalActorEye` | 相机采样注入历史眼睛锚点 |
| `ActorRuntimeController.sampleCameraTarget` | 使用请求时间 `sampleCommittedPose`，非 playhead |
| `ActorWorldPoseEvaluator` | 显式目标输入 + 骨骼复制；既有测试充分 |
| Follow / LookAt | 同时间、不同访问顺序姿态一致；静音/缺失目标已有覆盖 |

未发现读取上一帧实体或 UI 草稿作为相机目标的旁路。仅补充对照测试，未重构。

### DIR-032-05（回归验证，算法未改）

`ActorCameraShakeSampler` 按绑定时间线 + 事件时间采样。新增：重复不累积、乱序一致、倒退恢复、结束后无残留、静音轨无震动、`decorate` 与 sampler 一致。

## 3. 实际调用链

```
TimelineModel（权威时间）
  ├─ CameraTrackSampler.sample / sampleSnapshot
  │    PathClip 位置/朝向/FOV
  │    lookAt=null → 入口朝向（确定性 rebound）或 RUNTIME lastSample（仅预览）
  │    LookAtActor → actorEyeAt(time) ← sampleHistoricalActorEye
  ├─ ActorRuntimeController.sampleCommittedPose(time)
  │    → ActorWorldPoseEvaluator.resolve / eyePosition
  └─ ActorAnimationEventEffects.decorate(sample, time)
       → ActorCameraShakeSampler.sample(source, sample, time)

导出：prepareExportFrame → applySampleForExport → 同上（禁止 RUNTIME 入口）
预检：requireCameraTrack → ExportCameraEntryPreflight.blockingIssue
```

## 4. 修改文件及理由

| 文件 | 理由 |
|------|------|
| `CameraTrackSampler.java` | DIR-032-01：确定性朝向优先 rebound 入口 / 关键帧 / 默认；`lastSample` 仅 `allowRuntimeSeed`；暴露 `needsRelativeDeterministicEntry` |
| `ExportCameraEntryPreflight.java` | DIR-032-02：导出前识别无确定性入口的相对镜头 |
| `VideoRenderPipeline.java` | 在 `requireCameraTrack` 接入预检 |
| `CameraOrientationHistoryDependencyTest.java` | 证实 lastSample 污染并锁定修复 |
| `ExportCameraEntryPreflightTest.java` | 相对/锚定/前序/ requireCameraTrack |
| `CameraPathConsistencyMatrixTest.java` | DIR-032-03 多路径对照 |
| `CameraActorTargetConsistencyTest.java` | DIR-032-04 LookAt/Follow 时间一致性 |
| `ActorCameraShakeDeterminismTest.java` | DIR-032-05 震动确定性 |
| 本报告 | 交付 |

## 5. 未修改模块（保护范围）

鼠标左右键工具、工具栏/Dockspace、曲线编辑器、历史面板、导出编辑锁定、物理/后处理五卡片、相机末帧保持（`holdExportEndpointSample`）、多轨静音/所有权、PNG 续传、导出取消恢复、场景资源等待、震动算法参数、镜头插值与切镜优先级。

未改动工作区无关脏文件：`BlockPicker.java` / `BlockThumbnail.java`。

## 6. DIR-027-L01 / L02 状态

| ID | 状态 |
|----|------|
| DIR-027-L01（朝向历史依赖） | **本轮关闭路径**：确定性/导出不再无条件用 `lastSample`；实时预览仍可用 |
| DIR-027-L02 / L03 | **仍打开**（真机/后续专项） |

## 7. 待 Minecraft 真机验证

- [ ] 锚定 Dolly/Crane：停止播放后再导出，朝向与预览切镜一致
- [ ] 仅相对 Dolly（可预览、无锚点）：导出预检明确报错；固定锚点后可导出
- [ ] Follow / Orbit / LookAt 跟踪演员路径与骨骼时，拖动时间轴与导出同帧姿态
- [ ] 演员震动：静音轨后导出无震动；倒退进震动窗观感正确
- [ ] 回归：末帧终点保持、多轨静音、PNG 续传

## 8. 最终 commit SHA

| 项 | 值 |
|----|----|
| 最终 commit SHA | `b9b2ec54b612f3986b6b77c10be13d3bf0b620ad` |
| 构建 | `.\gradlew.bat test build` → **BUILD SUCCESSFUL** |
| 结论 | Phase 2.6.5.2 代码交付完成；停止等待独立审查；**不**进入 2.6.5.3 |
