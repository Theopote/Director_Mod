# Phase 2.9-A.2 摄像机采样一致性收口与成片预览模式审查报告

## 1. 审查基线

| 项目 | 值 |
|---|---|
| 仓库 | `Theopote/Director_Mod` |
| 分支 | `main` |
| 基线 Commit | `71833ff306c6d04ac45c90a652724eb21ad655e0` |
| 前置报告 | `docs/reviews/phase-2.9-a1-camera-core-audit.md` |
| 演员系统 / 容器系统 | 均保持冻结，本阶段零改动 |

---

## 2. 实际修改文件

1. [TimelineCameraController.java](file:///d:/development/DC/director/src/main/java/com/director/timeline/playback/camera/TimelineCameraController.java) — 新增 `CameraWorkMode`（`FREE_EDIT` / `PROGRAM_PREVIEW`）、`LiveSampleProvenance` 样本来源验证、`resolveDeterministicClipEndSample` 确定性片段终点采样、`ExportState` 模式保存与恢复。
2. [PlayerCameraRecorder.java](file:///d:/development/DC/director/src/main/java/com/director/client/camera/PlayerCameraRecorder.java) — 录制请求时调用 `exitProgramPreviewForRecording()` 自动退出成片预览。
3. [TimelineControlBar.java](file:///d:/development/DC/director/src/main/java/com/director/ui/timeline/ui/TimelineControlBar.java) — 在时间线控制栏增加紧凑的「自由编辑 / 成片预览」切换按钮与双语提示（无独立面板、无第二预览窗口）。
4. [zh_cn.json](file:///d:/development/DC/director/src/main/resources/assets/director/lang/zh_cn.json) / [en_us.json](file:///d:/development/DC/director/src/main/resources/assets/director/lang/en_us.json) — 新增成片预览中英文文案与提示键位。
5. [Phase29A2CameraProgramPreviewTest.java](file:///d:/development/DC/director/src/test/java/com/director/timeline/playback/camera/Phase29A2CameraProgramPreviewTest.java) — 新增 10 项专项回归测试。
6. [Phase29CameraStage1BoundaryTest.java](file:///d:/development/DC/director/src/test/java/com/director/timeline/playback/camera/Phase29CameraStage1BoundaryTest.java) — 更新 `stopPlaybackAtClipEndRetainsLastLiveCameraFrameInsteadOfSnappingBack` 断言，校验精确确定性终点姿态（`x = 10.0`）。
7. [docs/camera_system_behavior.md](file:///d:/development/DC/director/docs/camera_system_behavior.md) — 同步成片预览模式与样本来源验证规范。

---

## 3. 旧样本来源验证方案（A.2.1）

不引入重复的全局状态管理器，在 `TimelineCameraController` 内部维护轻量不可变记录 `LiveSampleProvenance(model, track, clip, cutTime, sampleTime, sample)`：

1. **写入时机**：仅在 `FREE_EDIT` 实时播放/拖动产出有效采样时写入当前 `model`、`cut.track()`、`activeClip`、`cut.time()` 与 `sampleTime`。
2. **清理时机**：在 `onModelDetached()`、`init()`、`onTimelineUiClosed()`、`activateTrack()`、`onKeyframeChanged()`、`releaseCameraToPlayer()`、`setWorkMode()` 全部立即置 `null`。
3. **停播解析顺序（`setStaticPreviewAt`）**：
   - 第一优先：离线确定性采样 `applySampleAtTime(timeSeconds)`；
   - 第二优先：`resolveDeterministicClipEndSample(cut, prov, timeSeconds)` — 当来源证明刚刚结束于同一模型/轨道/切点的同一已启用片段右边界时，直接以 `ExportCameraCoverage.holdInstantForClipEnd(clip)` 进行离线确定性采样；
   - 第三优先（仅用于无前序锚点的相对路径停播）：`isProvenanceValidForStaticFallback()` 严格核验 `model == timelineModel`、`track == cut.track()`、`!track.isMuted()`、`cutTime == cut.time()`、`clip.isEnabled() && track.getCameraPathClips().contains(clip)` 且时间处于该片段内或紧贴其右边界 `[endTime, endTime + 0.05s]`；
   - 不满足以上任一条件时，直接 `releaseCameraToPlayer(false)`，绝不沿用跨轨道/已删除/已禁用/静音样本。

---

## 4. 两种模式的状态转换矩阵（A.2.2）

| 场景 | `FREE_EDIT`（默认） | `PROGRAM_PREVIEW`（成片预览） |
|---|---|---|
| 首个镜头之前（前导空档） | 释放回 `PLAYER` 自由视角 | 保持首个有效镜头起点（`TIMELINE`） |
| 镜头片段内部 | 正常采样（`TIMELINE`） | 确定性离线采样（`TIMELINE`，`allowRuntimeSeed = false`） |
| 两镜头之间（夹心空档） | `sampleGap()` 保持前序终点 | `ExportCameraCoverage.holdSample()` 保持前序终点 |
| 最后镜头之后（尾部空档） | 释放回 `PLAYER` 自由视角 | 保持末镜头终点（`TIMELINE`） |
| 播放 / 暂停 / 拖动 / 反向跳转 | 遵循自由编辑规则 | 统一复用 `resolveExportSample(time)` |
| 无有效镜头（空轨道 / 全静音） | `PLAYER` | 安全释放回 `PLAYER` 且置 `programPreviewUnavailable = true` |
| 启动摄像机录制 | 允许 | 自动退出至 `FREE_EDIT` 并释放控制权 |
| 视频导出完成 / 取消 | 恢复 `FREE_EDIT` | 通过 `ExportState.workMode` 恢复 `PROGRAM_PREVIEW` |
| 切换工程 / 关闭 Director / 切换世界 | `FREE_EDIT` + 清理状态 | 重置为 `FREE_EDIT` + 清理状态 |
| 模式切换对工程 Dirty 影响 | 零修改、零 Dirty | 零修改、零 Dirty |

---

## 5. 预览与导出共用的采样调用链

```text
TimelineControlBar (切换 PROGRAM_PREVIEW)
        │
        ▼
TimelineCameraController.updateOwnerAndSample() / setStaticPreviewAt()
        │ (PROGRAM_PREVIEW 分支直接调用)
        ▼
TimelineCameraController.resolveExportSample(time)   ◄── ExportCameraEntryPreflight / 离线一致查询
        │
        ├── resolveCameraCut(time)（多轨道同时间戳优先靠前轨道，自动跳过静音轨道）
        ├── sampler.sampleSnapshot(track, frames, time, seed)（零副作用，allowRuntimeSeed = false）
        └── ExportCameraCoverage.holdSample(offlineProbe, track, frames, time)
                ▲
                └── TimelineCameraController.applySampleForExport(time)（视频导出实际逐帧入口共用同一覆盖规则）
```

---

## 6. 自动化测试数量及结果

执行命令：`.\gradlew.bat --no-daemon test --tests "*Camera*Test" --tests "*Export*Test" --tests "*Lang*Test" --tests "*I18n*Test"`

| 测试范围 | 结果 |
|---|---|
| `Phase29A2CameraProgramPreviewTest`（新增 `t01`–`t10`） | **10 / 10 通过** |
| 全部摄像机、导出、语言回归（含 `Phase29A1CameraCoreAuditTest`、`Phase29CameraStage1BoundaryTest` 等） | **290 / 290 通过（0 失败，0 跳过）** |
| Gradle 构建状态 | `BUILD SUCCESSFUL`（12s） |

`Phase29A2CameraProgramPreviewTest` 覆盖矩阵：
- `t01`：两种模式空档行为 + 播放/拖动/暂停/反向跳转与导出全参数一致（Pos X/Y/Z、Yaw 周期性、Pitch、Roll、FOV、Near、Far）
- `t02`：跨轨道旧样本严格隔离（A 轨道样本绝不泄漏到 B 轨道）
- `t03`：片段终点确定性保持精度与越界安全释放
- `t04`：无有效镜头时成片预览安全回退与不可用标志
- `t05`：模式切换控制权恢复 + `ModelChangeListener` 零事件（不产生工程 Dirty）
- `t06`：工程 A → B → A 切换与关闭 Director 重置模式
- `t07`：录制启动自动退出成片预览
- `t08`：导出保存/恢复保持 `PROGRAM_PREVIEW` 模式
- `t09`：Custom→Dolly / Custom→Crane / Custom→Orbit / 多轨道相对路径 / 同时间戳切点 / 静音恢复 / Undo-Redo / 正向反向随机全参数一致性
- `t10`：播放 A 轨道期间离线查询 B 轨道相对路径对 A 实时播放零污染

---

## 7. 已确认问题与未确认风险

- **已确认并关闭**：A-01（引入成片预览模式统一预览与导出覆盖）、A-02（引入 `LiveSampleProvenance` 与确定性终点采样，消除宽泛容差与跨轨道泄漏）、A-05（离线查询零副作用及多机位相对路径全参数覆盖）。
- **未确认风险（待真机核验）**：
  1. 在较窄游戏窗口分辨率下，时间线控制栏新增按钮后需确认小屏是否出现拥挤或裁切。
  2. 真机使用 `PlayerCameraRecorder` 录制快捷键触发录制时，需确认从「成片预览」自动退回「自由编辑」的交互手感流畅无卡顿。

---

## 8. 尚需真机验收的项目

1. 点击时间线控制栏「自由编辑 / 成片预览」按钮，在前导空档、片段内、夹心空档、尾部空档分别播放、暂停与拖动，核对两种模式表现符合矩阵定义且未触发工程未保存（Dirty）星号。
2. 成片预览下拖动时间线或播放，对比同一时间线导出视频的前导/夹心/尾部画面是否一致。
3. 在成片预览模式下启动摄像机录制，确认自动退出成片预览并恢复玩家自由控制。
4. 切换到无镜头的空轨道开启成片预览，确认按钮呈警告高亮且鼠标悬停提示无可用镜头，不残留旧画面。
5. Sodium + Iris + BSL 光影环境下验证轨迹线与 3D 视锥体不进入导出画面。
