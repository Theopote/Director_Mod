# Phase 2.9-C.1 — 自定义路径与关键帧编辑专项审查报告

## 1. 审查基准提交

- **审查基准**：`eb9340f6bf5242fbb5cd89da532336bfb9161623`（`main`）
- **专项定位**：全面审查 `CustomPathClip` 与 `CameraKeyframe` 的生命周期、选择联动、时间线编辑、插值与缓动语义、`CameraGraphEditor` 曲线编辑器、采样一致性与事务安全；仅针对确认存在的真实缺陷做最小精准修复，不重写已验证稳定的插值算法，不提前进入 C.2。

---

## 2. Custom 关键帧数据模型及调用链

```text
TimelineTrack (TrackType.CAMERA, defaultInterpolation)
  └─ CustomPathClip (startTime, endTime, fovOverride, lookAtActorId/GroupId)
       ├─ keyframes: List<CameraKeyframe> (按 time 升序维护，UUID 唯一)
       ├─ pathManager: TimelineCameraPathManager (dirty 标志按需重建，避免每帧重排)
       └─ sampleCamera(t, track.defaultInterpolation)
            └─ TimelineCameraPathManager.sample(t)
                 ├─ 位置：LINEAR / CATMULL_ROM / BEZIER (自动或手动手柄) / STEP (HOLD)
                 ├─ 旋转：四元数 SLERP / SQUAD (Catmull-Rom) / 三次缓动 (Bezier) / STEP，最短弧跨 ±180° 与 Roll 连续性
                 └─ 镜头：FOV / Near / Far / DoF (Focus / Aperture) 安全限幅与插值
```

- **命令与事务链路**：`AddCameraPathKeyframeCommand` / `MoveCameraPathKeyframeCommand` / `RemoveCameraPathKeyframeCommand` / `BatchMoveKeyframeTimesCommand` / `SetCameraKeyframeChannelCommand` / `BatchSetCameraKeyframeChannelCommand` / `ApplyCameraKeyframeEasingCommand` / `ChangeBezierHandleCommand` → 修改模型 → `clip.onKeyframeChanged()` → `TimelineCameraController.onKeyframeChanged()`（清缓存并刷新预览）。

---

## 3. 时间线、属性、世界路径、曲线编辑器联动关系

| 区域 | 目标解析来源 | 选中同步机制 | 行为边界 |
|---|---|---|---|
| **时间线** | `TimelineModel.selectedItems` | 单选/多选/框选写入 `selectedItems` | 选中不切换激活轨道、不产生 Dirty |
| **属性面板** | `PropertyContextService` / `CameraKeyframePropertyAdapter` | 展示当前选中关键帧及所属轨道状态徽章 | 拖动参数实时预览（`previewKeyframeDirect`），松手 1 次 Undo |
| **世界路径** | `CameraPathRenderer.resolveOverlayTargetTrack(...)` | 优先显示选中对象所属轨道（含未激活轨道），高亮选中帧 | 成片预览与导出自动隐藏；不污染激活轨道播放缓存 |
| **曲线编辑器** | `CameraGraphEditor.resolveTargetTrack(model)`（本次增强） | 优先追踪选中摄像机轨道/片段/关键帧（含未激活轨道），并按 `actorEditContextRevision` 同步 `model.selectedItems` | 采样复用 `TimelineCameraPathManager`，曲线与真实运动一致 |

---

## 4. 插值与缓动实际支持矩阵

| 维度 | 支持选项 | 归属与优先级 | 作用通道 |
|---|---|---|---|
| **位置段插值 (`SegmentPathType`)** | `DEFAULT` / `LINEAR` / `CATMULL_ROM` / `BEZIER` / `STEP` / `HOLD` | 属于**前序关键帧 `k0`**；`DEFAULT` 时若任一端为 `MANUAL_BEZIER` 用 `BEZIER`，否则回退轨道 `cameraDefaultInterpolation`（默认 `CATMULL_ROM`） | 位置 `X / Y / Z` |
| **关键帧类型 (`KeyType`)** | `STANDARD` / `CORNER` / `HOLD` / `SMOOTH` / `MANUAL_BEZIER` | 属于关键帧本身；`HOLD` 强制阶梯保持；`CORNER` 打断 Catmull-Rom/Bezier 切线形成锐角；`MANUAL_BEZIER` 启用手动手柄 | 位置切线 / 保持跳切 |
| **旋转插值 (`RotationInterpolation`)** | `DEFAULT` / `LINEAR` / `CATMULL_ROM` / `BEZIER` / `STEP` | 属于**前序关键帧 `k0`**；`DEFAULT` 自动跟随位置段类型；内部使用四元数最短弧 SLERP/SQUAD，安全跨越 ±180° 并保持 Roll 连续 | `Yaw / Pitch / Roll` |
| **Bezier 手柄 (`HandleMode`)** | `AUTO` / `ALIGNED` / `FREE` | 仅在 `MANUAL_BEZIER` 或 `SegmentPathType.BEZIER` 时生效 | 位置控制柄与曲线速度分布 |
| **FOV / 裁剪面 / 景深** | 关键帧线性（Catmull-Rom 段 Near/Far/DoF 样条） | **片段级 `fovOverride` 优先于关键帧 FOV**；DoF 开关按中点 `t > 0.5` 切换 | `FOV / Near / Far / DoF` |

---

## 5. 已确认缺陷、优先级及代码位置

| 编号 | 级别 | 缺陷描述 | 代码位置 |
|---|---|---|---|
| C1-01 | P1 | `AddCameraPathKeyframeCommand`、`MoveCameraPathKeyframeCommand`、`RemoveCameraPathKeyframeCommand` 缺少轨道锁定检查，且 `Add`/`Move` 未校验 `Float.isFinite(time)` 与所属片段时间范围 `[start, end]`；`BatchMoveKeyframeTimesCommand` 缺少锁定检查，且 `CAMERA_PATH` 范围判断使用严格 `<` / `>`，错误拒绝将关键帧移动到片段精确首尾边界 | `AddCameraPathKeyframeCommand.java`、`MoveCameraPathKeyframeCommand.java`、`RemoveCameraPathKeyframeCommand.java`、`BatchMoveKeyframeTimesCommand.java` |
| C1-02 | P1 | `CustomPathClip.addKeyframe()` 未过滤 `NaN`/`Infinity` 时间戳，非有限时间会破坏关键帧排序与采样 | `CustomPathClip.java` |
| C1-03 | P1 | `CameraGraphEditor` 仅读取激活轨道且未同步 `TimelineModel` 选区，导致编辑未激活摄像机轨道的关键帧时曲线编辑器无法跟随 | `CameraGraphEditor.java` |
| C1-04 | P2 | `TimelineCameraPathManager.sampleBezier()` 的 `focusDistance` / `aperture` 缺少 `Float.isFinite` 与下界限幅（与 `sampleLinear`/`sampleCatmullRom` 不一致） | `TimelineCameraPathManager.java` |

---

## 6. 修改文件与实现说明

1. `src/main/java/com/director/timeline/model/camera/path/CustomPathClip.java`：`addKeyframe()` 拒绝非有限时间。
2. `src/main/java/com/director/ui/timeline/commands/AddCameraPathKeyframeCommand.java`：增加锁定轨道校验、非有限时间及片段 `[start, end]` 越界拒绝。
3. `src/main/java/com/director/ui/timeline/commands/MoveCameraPathKeyframeCommand.java`：增加锁定轨道校验、非有限时间及片段 `[start, end]` 越界拒绝。
4. `src/main/java/com/director/ui/timeline/commands/RemoveCameraPathKeyframeCommand.java`：增加锁定轨道校验。
5. `src/main/java/com/director/ui/timeline/commands/BatchMoveKeyframeTimesCommand.java`：增加锁定轨道校验，并将 `CAMERA_PATH` 边界放宽为闭区间 `[start, end]`（允许拖到首尾端点）。
6. `src/main/java/com/director/timeline/playback/camera/TimelineCameraPathManager.java`：`sampleBezier()` 为 `focusDistance` 与 `aperture` 补齐 `Float.isFinite` 与下界限幅。
7. `src/main/java/com/director/ui/timeline/ui/CameraGraphEditor.java`：新增 `resolveTargetTrack(model)`（支持编辑未激活轨道而不切换激活输出）与 `syncSelectionFromModel(...)`（同步时间线选区）。
8. `src/test/java/com/director/timeline/playback/camera/Phase29C1CustomCameraKeyframeEditingTest.java`：新增 13 项专项回归与性能基线测试。

---

## 7. 自动化测试结果

执行命令：
```powershell
.\gradlew.bat --no-daemon test --tests "*Phase29C1*Test" --tests "*Phase29B3*Test" --tests "*Phase29B2*Test" --tests "*Phase29B1*Test" --tests "*Phase29A*Test" --tests "*Camera*Test" --tests "*Export*Test" --tests "*Lang*Test" --tests "*I18n*Test"
```

- **构建结果**：`BUILD SUCCESSFUL`（`23s`）
- **测试统计**：**354 / 354 通过**，0 失败，0 错误，0 跳过
- **新增专项测试**（`Phase29C1CustomCameraKeyframeEditingTest`，13/13 通过）：
  - `t01_createAndOwnershipBoundsAndNonFiniteGuard`
  - `t02_duplicateTimestampHandledConsistently`
  - `t03_singleAndBatchKeyframeMovePreservesRelativeSpacing`
  - `t04_invalidOperationsProduceZeroUndoAndZeroDirty`
  - `t05_lockedTrackRejectsAddMoveBatchMoveAndRemove`
  - `t06_deleteCopyIndependenceAndUndoRedo`
  - `t07_singleKeyframeEndpointsAndTinyIntervalSampling`
  - `t08_rotationWrapAcrossPlusMinus180AndRollContinuity`
  - `t09_interpolationModesHoldStepAndDegenerateBezier`
  - `t10_graphEditorResolvesSelectedInactiveTrackWithoutChangingActive`
  - `t11_editingKeyframeInvalidatesSamplingCacheImmediately`
  - `t12_persistenceSaveAndReloadPreservesAllCustomKeyframes`
  - `t13_fiveKeyframePathConsistencyAcrossAllEntriesAndPerfBaseline`

---

## 8. 性能影响

- 在 `t13_fiveKeyframePathConsistencyAcrossAllEntriesAndPerfBaseline`（5 个关键帧，混合 `LINEAR / CATMULL_ROM / BEZIER / HOLD`，不同位置/朝向/FOV/时间间隔）上执行 1,000 次无头采样基线实测：
  - **平均单次采样耗时**：`0.00446 ms/sample`（远低于 60 FPS 单帧 16.67 ms 预算）。
- `CustomPathClip` 维持 `dirty` 按需重建，`TimelineCameraPathManager` 维持 `pathDirty` 可视化点缓存，本次修复未引入任何每帧重排或全量复制开销。

---

## 9. 未解决事项

- 世界空间三维控制点操纵器与 Bezier 手柄交互体验优化留待 **Phase 2.9-C.2**。
- Orbit 模式折叠整合留待 **Phase 2.9-C.3**，Follow 偏移关键帧时间线可视化留待 **Phase 2.9-C.4**。

---

## 10. 对已冻结模块的影响

- **零侵入**：未修改摄像机轨道激活机制、切点路由、控制权基础架构、视频导出架构、已验收的片段拖动/缩放/复制粘贴与属性面板布局、程序化运镜算法（Dolly/Orbit/Crane/Follow/Recorded）、演员系统及容器渲染系统。

---

## 11. 真机验收清单

### 关键帧创建、移动与事务
- [ ] 在 Custom 片段首尾及中间位置创建、插入、删除单个及多个关键帧正常，Undo/Redo 完整恢复
- [ ] 在时间线上单选与多选拖动关键帧，无法越出所属片段起止范围，多选保持相对间距，且可精准拖至片段首尾边界
- [ ] 拖动关键帧到已有关键帧相同时间点时不会静默覆盖原有关键帧
- [ ] 锁定摄像机轨道后，时间线、属性面板与曲线编辑器均无法添加/移动/删除关键帧

### 插值、联动与一致性
- [ ] 同一 Custom 片段内混合 Linear / Catmull-Rom / Bezier / Hold 关键帧，以及 Yaw 跨越 ±180° 时画面平滑无反转
- [ ] 在未激活轨道的 Custom 片段中选中关键帧，属性面板、世界路径高亮与曲线编辑器同步定位到该轨道与关键帧，且不切换激活输出轨道
- [ ] 5 关键帧多插值路径在正常播放、正向/反向拖动、暂停预览、成片预览及视频导出下画面一致
- [ ] 保存并重新打开工程后，关键帧位置、旋转、FOV、插值类型与 Bezier 手柄完整恢复
