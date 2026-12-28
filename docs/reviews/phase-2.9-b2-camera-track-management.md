# Phase 2.9-B.2 — 多摄像机轨道管理与输出权专项审查报告

## 1. 审查基准提交

- **审查基准**：`fb26a5da`（`main`）
- **专项定位**：梳理并收口多摄像机轨道的激活、静音、Solo、锁定、选中、辅助显示、切点路由、生命周期持久化及导出一致性，确认并修复实际代码缺陷，不重复重构已稳定模块。

---

## 2. 当前摄像机输出权调用链

```text
TimelineModel (持久化 activeCameraTrackId + TimelineTrack.id)
       │
       ▼
TimelineCameraController (单一运行时输出权权威：activeTrack)
  ├─ resolveCameraCut(time)
  │    ├─ 扫描未静音 CAMERA 轨道的切点 (cameraCutTimes <= time)
  │    ├─ 有切点 → 选中最近切点所属未静音轨道
  │    └─ 无切点 → 使用 activeTrack（若 activeTrack 已静音则返回 null，释放控制权）
  ├─ 实时播放 / 拖动：updateOwnerAndSample() -> ensureCameraDataBuilt(cut) -> CameraTrackSampler
  ├─ 成片预览：PROGRAM_PREVIEW -> resolveExportSample(time) -> CameraTrackSampler + ExportCameraCoverage
  └─ 视频导出：
       ├─ VideoExportDialog.open() -> 默认同步当前激活摄像机轨道
       ├─ ExportCameraEntryPreflight -> 导出前校验选定轨道（静音/空轨/相对入点/全覆盖）
       ├─ ExportTimelineSnapshot -> 冻结工程快照（含 activeCameraTrackId 与轨道 UUID），结束/取消后恢复原激活轨道
       └─ VideoRenderPipeline.applyCamera() -> TimelineCameraController.applySampleForExport(time)
```

---

## 3. Active / Mute / Solo / Lock / Selected / Visible 行为矩阵

| 状态 | 权威存储位置 | 是否影响最终画面输出 | 交互与编辑语义 |
|---|---|---|---|
| **Active（激活）** | 运行时：`TimelineCameraController.activeTrack`；持久化：`TimelineModel.activeCameraTrackId`（匹配 `TimelineTrack.id`） | **是**（任意时刻最多 1 条激活摄像机轨道） | 与 UI 选中独立；轨道排序不改变激活对象；未激活不等于不可编辑 |
| **Mute（静音）** | `TimelineTrack.muted` | **是** | 激活轨道静音后停止输出并释放控制权（不静默切换其他轨道）；激活已静音轨道保持静音不自动取消静音；切点扫描跳过静音轨道 |
| **Solo（独奏）** | `TimelineTrack.solo`（轨道级字段，仅 AUDIO/LIGHT/VOXEL 等混音/叠加型轨道使用；UI 菜单已隐藏 CAMERA 的 Solo） | **否**（对 CAMERA 轨道不生效） | 摄像机本身是单轨激活模型，Solo 不会覆盖 `activeTrack`，非摄像机轨道 Solo 也不影响摄像机输出 |
| **Lock（锁定）** | `TimelineTrack.locked` | **否** | 仅禁止编辑/删除/移动轨道及其片段（延续灰度视觉反馈）；已锁定摄像机轨道仍可激活、播放、成片预览与导出 |
| **Selected（选中）** | `TimelineModel.selectedItems` / `DirectorServices.uiSelection()` | **否** | 仅决定属性面板与编辑目标；选中未激活轨道或其片段（含右键新建片段）不会切换激活输出轨道 |
| **Visible（辅助显示）** | `TimelineTrack.visible`（CAMERA 轨道头隐藏该按钮，改放激活圆点） | **否** | 绝不参与 `CameraTrackSampler` / `TimelineCameraController` / 导出输出判断；不影响其他轨道类型的可见性语义 |

---

## 4. 现有切点机制与激活轨道的关系

- 切点（`TimelineTrack.cameraCutTimes`）在 `TimelineCameraController.resolveCameraCut(time)` 中统一解析：
  - 任意时间点 `time` 若存在 `cut <= time` 的未静音摄像机轨道切点，取时间戳最晚的切点所属轨道作为当前输出；
  - 在首个切点之前或全工程无切点时，由当前 `activeTrack` 承担输出；
  - 若 `activeTrack` 被静音且无有效切点，返回空（释放相机控制权，不静默切往其他轨道）；
  - 实时播放、拖动、成片预览与视频导出均复用 `resolveCameraCut(time)`，保持切点语义与优先级一致。

---

## 5. 已确认缺陷及代码位置

本次通过源码审计确认并关闭以下 **6 处真实缺陷**：

| 编号 | 级别 | 问题描述 | 代码位置 |
|---|---|---|---|
| B2-01 | P0 | `ExportTimelineSnapshot` 仅保存/恢复时间、季节、天气轨道，未保存和恢复 `activeCameraTrack`，导致导出结束或取消后当前激活摄像机被重置回首条轨道，且 `identity()` 未包含摄像机方案 | `export/video/ExportTimelineSnapshot.java` |
| B2-02 | P1 | `TimelineTrack` 缺少稳定 UUID，`TimelineModelPersistence` 未持久化激活摄像机轨道，工程保存重开后激活方案总是回退为首条摄像机轨道 | `timeline/model/TimelineTrack.java`、`TimelineModel.java`、`TimelineModelPersistence.java`、`TimelineCameraController.java` |
| B2-03 | P1 | `DeleteTrackCommand` 删除激活摄像机轨道后执行 Undo，仅恢复轨道对象，未恢复其激活输出状态（与 `AddTrackCommand` 不一致） | `ui/timeline/commands/DeleteTrackCommand.java` |
| B2-04 | P1 | 在未激活摄像机轨道右键菜单新建路径片段时，`addCameraPathSubmenu` 内 `ensureActive.run()` 会静默切换激活输出轨道，破坏“激活与编辑独立”原则 | `ui/timeline/menu/TimelineContextMenuFactory.java` |
| B2-05 | P1 | 打开视频导出弹窗时 `VideoExportDialog.open()` 未同步当前激活摄像机轨道，默认停留在索引 0，易与成片预览方案不一致 | `ui/video/VideoExportDialog.java` |
| B2-06 | P2 | `AbstractModelTimelinePlaybackController.activateTrack()` 未校验目标轨道是否属于当前模型（存在绑定异工程/已移除轨道风险）；`TimelineCameraController.activateTrack()` 切换轨道时需显式清空 `sampledTrack/sampledCut/scheduledSeed` 避免旧切点缓存残留；同时补强轨道头激活/静音视觉区分 | `AbstractModelTimelinePlaybackController.java`、`TimelineCameraController.java`、`TimelineTrackRenderer.java` |

---

## 6. 修改方案与文件清单

1. `src/main/java/com/director/timeline/model/TimelineTrack.java`：新增稳定 `UUID id`（向后兼容旧存档自动分配）。
2. `src/main/java/com/director/timeline/model/TimelineModel.java`：新增持久化字段 `activeCameraTrackId`（在 `commitRestoredState` 中传递、在清空重置时归零；不构成第二套运行时权威）。
3. `src/main/java/com/director/timeline/persistence/TimelineModelPersistence.java`：持久化 `TrackDTO.id` 与 `TimelineDTO.activeCameraTrackId`。
4. `src/main/java/com/director/timeline/playback/AbstractModelTimelinePlaybackController.java`：`activateTrack()` 拒绝不属于当前模型的轨道；新增 `findPreferredInitialTrack()` 钩子。
5. `src/main/java/com/director/timeline/playback/camera/TimelineCameraController.java`：复写 `findPreferredInitialTrack()` 优先按 `activeCameraTrackId` 恢复；切换激活轨道时同步 `activeCameraTrackId` 并彻底清空 `sampledTrack/sampledCut/scheduledSeed/previewSample/lastLiveProvenance`。
6. `src/main/java/com/director/export/video/ExportTimelineSnapshot.java`：捕获、纳入 `identity()` 并在 `install()` / `close()` 中恢复 `cameraTrack`。
7. `src/main/java/com/director/ui/video/VideoExportDialog.java`：`open()` 时默认同步当前激活摄像机轨道。
8. `src/main/java/com/director/ui/timeline/commands/DeleteTrackCommand.java`：删除激活摄像机轨道后 Undo 恢复原激活状态。
9. `src/main/java/com/director/ui/timeline/menu/TimelineContextMenuFactory.java`：移除右键新建摄像机路径片段时的 `ensureActive.run()` 静默切换。
10. `src/main/java/com/director/ui/timeline/render/TimelineTrackRenderer.java`：激活摄像机轨道头增加微弱蓝色高亮底色与加粗左指示条，静音时激活圆点降暗为琥珀灰以区分输出状态。
11. `src/test/java/com/director/timeline/playback/camera/Phase29B2CameraTrackManagementTest.java`：新增 16 项专项自动化测试。

---

## 7. 自动化测试结果

执行命令：
```powershell
.\gradlew.bat --no-daemon test --tests "*Phase29B2*Test" --tests "*Phase29B1*Test" --tests "*Phase29A*Test" --tests "*Camera*Test" --tests "*Export*Test" --tests "*Lang*Test" --tests "*I18n*Test"
```

- **构建结果**：`BUILD SUCCESSFUL`（`21s`）
- **测试统计**：**331 / 331 通过**，0 失败，0 错误，0 跳过
- **新增专项测试**（`Phase29B2CameraTrackManagementTest`，16/16 通过）：
  - `t01_activeCameraTrackUniquenessAndForeignRejection`
  - `t02_activationIndependentFromSelection`
  - `t03_trackReorderingPreservesActiveTrack`
  - `t04_switchActiveTrackUpdatesSamplingAndClearsCache`
  - `t05_muteAndActiveCombinations`
  - `t06_soloDoesNotOverrideActiveCameraAndNonCameraSoloUnaffected`
  - `t07_lockedCameraTrackCanActivateAndSample`
  - `t08_inactiveUnlockedCameraTrackRemainsEditableWithoutHijackingActive`
  - `t09_deleteActiveCameraTrackAndUndoRedoRestoresActivation`
  - `t10_deleteLastCameraTrackReleasesOwnershipSafely`
  - `t11_activeCameraTrackIdAndTrackUuidPersistAcrossReload`
  - `t12_projectSwitchClearsPreviousActiveTrackAndCache`
  - `t13_cameraSamplingCacheIsolatedAcrossTrackSwitch`
  - `t14_livePlaybackAndProgramPreviewConsistencyAcrossActiveSwitch`
  - `t15_programPreviewAndExportConsistencyAndCuts`
  - `t16_visibleFlagDoesNotAffectFinalCameraOutput`

---

## 8. 尚需产品决策的事项

1. **删除激活摄像机轨道时的回退策略**：目前沿用既有 `AbstractModelTimelinePlaybackController` 行为——删除激活轨道后自动回退至剩余第一条摄像机轨道，Undo 时恢复原激活轨道。若未来希望改为“删除激活轨道后进入无激活状态，等待用户显式点击激活”，可在后续版本中一行切换。
2. **世界路径可视化（`CameraPathRenderer`）是否显示未激活轨道**：当前仅渲染当前激活轨道的路径线；若后续 Phase 2.9-C 需要“多机位同时显示（主轨高亮、副轨半透）”，可在 2.9-C 专项统一规划。

---

## 9. 对已冻结阶段的影响

- **无侵入**：未修改 Phase 2.8 演员系统、容器渲染管线、摄像机底层插值/Follow/Dolly/Orbit/Crane/录制算法、已验收的 B.1/B.1-R1 拖拽/缩放/复制粘贴交互与 2.9-A 控制权基础架构；既有 2.9-A / B.1 / B.1-R1 / 导出回归全部通过。

---

## 10. 真机验收清单

### 激活与编辑独立
- [ ] 多条摄像机轨道（A/B）中，激活轨道头有明确蓝色高亮与实心圆点，未激活轨道清晰区分
- [ ] 选中未激活轨道 B 或在 B 上右键新建/编辑片段时，激活输出仍保持为 A
- [ ] 拖拽调整摄像机轨道上下顺序后，原激活轨道保持不变
- [ ] 切换激活轨道（A ↔ B）后，成片预览与播放画面立即切换为目标轨道，无旧轨道缓存残留

### 锁定、静音与生命周期
- [ ] 锁定轨道 B 后，仍可将其设为激活轨道并正常播放/成片预览/导出
- [ ] 删除当前激活轨道后，回退至剩余轨道；按 Undo 后原轨道及其激活状态正确恢复
- [ ] 删除最后一条摄像机轨道后，安全释放控制权，无报错；Undo 恢复正常
- [ ] 激活轨道 B 并保存工程，重开工程/存档后激活状态仍为 B

### 播放、成片预览与导出一致性
- [ ] 激活轨道 B 时打开视频导出弹窗，默认选中摄像机轨道 B
- [ ] 导出视频（及带切点的多机位导出）与成片预览画面一致；导出完成或取消后原激活轨道不被重置
