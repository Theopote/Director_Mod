# Director — Phase 2.7.3-R2 Camera & Camera Path Correctness 验收报告

**实施阶段**: Phase 2.7.3-R2（相机与镜头路径正确性 + R1 两项生命周期补充验证）  
**仓库**: `Theopote/Director_Mod`  
**完成日期**: 2026-12-21  

---

## 1. 基准 Commit

- **Baseline Commit**: `5372d5b8a22137e8936a06a998a2574012f87170`（Phase 2.7.3-R1 提交）

---

## 2. 当前 Commit 或待提交状态

- **当前状态**: 待提交工作区（基于 `5372d5b8a22137e8936a06a998a2574012f87170`）
- **变更统计**:
  - 修改生产文件：5 个（`+128 / -28` 行）
  - 新增专项测试文件：3 个（共 12 项测试）
  - 新增本验收报告：`docs/reviews/phase-2.7.3-r2-camera-path-correctness.md`

---

## 3. R1 两项补充验证结果

### 3.1 `DIR-073-R1-C01`：演员所有权生命周期补充验证
- **核查结论**: 核心所有权机制正确，发现并修复 1 处微边界状态残留（`TrackRuntime.yieldOwnership()` 未重置 `lastTime = -1f`）。
- **核查细节**:
  1. `pruneDeadTracks()` 重新收集所有未静音轨道中当前 `isPresentAt(currentTime)` 的 `actorId` 集合，再执行 `previewResources.retainActors(liveActors)`，不会因重复轨道删除误删仍在另一轨活跃的实体。
  2. `yieldOwnership()` 不触碰 `ActorPreviewManager` 与 `previewResources`，避免非胜出轨销毁共享实体；本轮补充 `lastTime = -1f;`，防止轨道让权后再重获所有权时使用过期 `lastTime` 计算出异常 `deltaTime` 跳变。
  3. 播放窗口跨越所有权切换点（`[0, 3.9]` -> `[4.0, 8.0]`）与重绑定（`setActorRef`）后，`ActorTrackOwnership` 与 `ActorAnimationSoundExport` 归属完全一致，已补充回归测试。

### 3.2 `DIR-073-R1-C02`：环境控制器基类回归（`AbstractTrackTimelinePlaybackController`）
- **子类盘点**: 全仓库仅 `TimelineWeatherController` 继承 `AbstractTrackTimelinePlaybackController`。
- **真实缺陷发现与修复**:
  - 核查所有 `setEnabled` 调用点时发现 `AddTrackCommand.java:108-109` 在 Undo「添加首条天气轨道」时执行：
    ```java
    controller.bindActiveTrack(previousActiveTrack); // null
    controller.setEnabled(previousWeatherEnabled);   // false
    ```
  - R1 中 `setEnabled(false)` 无条件置 `manuallyDisabled = true`，导致 Undo 添加首条天气轨后再 Redo 或新建天气轨时，`checkAndAutoActivate()` 误判为用户手动关闭而永久不再自动启用。
  - **最小修复**（`AbstractTrackTimelinePlaybackController.java:24`）：改为 `this.manuallyDisabled = !enabled && this.activeTrack != null;`。当 `activeTrack == null`（空状态 / Undo 恢复无轨）时调用 `setEnabled(false)` 不再标记为用户主动关闭；仅当存在活动天气轨且用户显式关闭时标记 `manuallyDisabled = true`。

---

## 4. 五项相机缺陷的源码复核结果

| 编号 | 复核结论 | 说明 |
|---|---|---|
| **`DIR-073-F02`** | **CONFIRMED & FIXED** | `TimelineCameraPathManager.quatToEuler` 缺少 `pitch = ±90°` 万向锁分支且未归一化输入四元数，在垂直俯仰处 `atan2(≈0, ≈0)` 产生 Yaw/Roll 噪声与跳变。 |
| **`DIR-073-F03`** | **`NOT_REPRODUCED`** | 经四元数点积与 Minecraft `Camera.setRotation(yaw, pitch) + CameraMixin.rotateZ(roll)` 实际矩阵核验：`(yaw=0, pitch=120, roll=0)` 与 `(yaw=180, pitch=60, roll=180)` 表示**完全等价的 3D 空间旋转**（`|dot| > 0.9999`，Forward 与 Up 向量误差 `< 1e-3`），无视觉翻转缺陷。按要求不强制钳制 `Pitch ∈ [-90°, 90°]`，保留创作者倒置/翻转镜头能力，并新增数学等价性回归测试。 |
| **`DIR-073-F05`** | **CONFIRMED & FIXED** | `sampleLinear`/`sampleCatmullRom`/`sampleBezier` 直接使用 `prevIndex - 1` 与 `nextIndex + 1` 计算自动切线与 SQUAD 旋转，跨同时间戳硬切边界泄漏位置与旋转切线。 |
| **`DIR-073-F06`** | **CONFIRMED & FIXED** | `CameraPathClip` 修改 `startTime`/`endTime`/`offsetTime` 未通知 `TimelineTrack`，导致 `cameraPathClips` 保持陈旧顺序，`findActivePathClip` 结果与保存重载后不一致。 |
| **`DIR-073-F07`** | **部分修复 + `NEEDS_PRODUCT_DECISION`** | (1) 零长度 `CameraPathClip` 阻塞 `hasCameraPathOverlap` — **CONFIRMED & FIXED**；(2) 同轨重叠相对路径（如 A `[0,8)` 与相对 B `[5,12)`）的交接语义 — **`NEEDS_PRODUCT_DECISION`**（见第 12 节影响分析，未擅自更改既有相对路径源时间语义）。 |

---

## 5. 修复前最小复现

在未修改生产代码的基线 `5372d5b` 上运行新增的 3 个测试套件（12 项测试）：
- **R1-C02**: `undoAddingFirstWeatherTrackDoesNotLockOutSubsequentAutoActivate` 失败（L97：`Redo` 后 `controller.isEnabled()` 为 `false`）。
- **F02**: `quaternionRoundTripAndGimbalLockPreserveRotationAndRoll`（L82）与 `continuousPassThroughVerticalPitchAndYawWrapStayContinuous`（L104）在 `pitch = ±90°` 处四元数点积与 Minecraft 朝向向量校验失败。
- **F03**: `pitchBeyond90DirectAndInterpolatedRepresentEquivalentSpatialRotation` **在基线上直接通过**，实证 `NOT_REPRODUCED`。
- **F05**: `sameTimestampHardCutIsolatesCatmullRomBezierAndSquadTangents`（L147）与 `threeSameTimestampKeyframesAndReloadPreserveHardCutSemantics`（L177）在 `t = 1.5s` / `t = 2.5s` 处出现显著位置与旋转超调污染。
- **F06**: `movingCameraPathClipUpdatesOrderAndMatchesReload`（L48）在 `clipA.offsetTime(6f)` 后 `getCameraPathClips().get(0)` 仍为 `clipA(6..11)` 而非 `clipB(5..10)`。
- **F07 (零长度)**: `zeroLengthCameraPathClipIsNeverActiveAndDoesNotBlockOverlapCheck`（L77）中 `[5, 5)` 导致 `hasCameraPathOverlap(0, 10, null)` 错误返回 `true`。

---

## 6. 实际根因

1. **R1-C01**: `TrackRuntime.yieldOwnership()` 未复位 `lastTime = -1f`。
2. **R1-C02**: `AbstractTrackTimelinePlaybackController.setEnabled(false)` 未区分 `activeTrack == null` 的内部/撤销恢复与 `activeTrack != null` 的用户显式禁用。
3. **F02**: `TimelineCameraPathManager.quatToEuler` 对 YXZ 旋转矩阵在 `cos(pitch) → 0` 时未做奇异分支，`R[1][0]/R[1][1]` 与 `R[0][2]/R[2][2]` 同时趋近 `0`。
4. **F05**: `TimelineCameraPathManager` 在取相邻切线控制点 `p0`/`p3` 时仅做索引 `prevIndex - 1` / `nextIndex + 1`，未检查相邻关键帧是否同时间戳（`dt <= 1e-6f`）。
5. **F06**: `CameraPathClip` 无时间变更回调，`TimelineTrack.cameraPathClips` 无 dirty 延迟重排标记。
6. **F07 (零长度)**: `TimelineTrack.hasCameraPathOverlap` 未跳过 `clipEnd <= clipStart` 的零长度失效片段。

---

## 7. 修改文件与修改理由

| 文件 | 修改理由与内容 |
|---|---|
| `src/main/java/com/director/actor/runtime/ActorRuntimeController.java` | `yieldOwnership()` 补充 `lastTime = -1f;`（`DIR-073-R1-C01`）。 |
| `src/main/java/com/director/timeline/playback/AbstractTrackTimelinePlaybackController.java` | `setEnabled` 改为 `manuallyDisabled = !enabled && this.activeTrack != null;`（`DIR-073-R1-C02`）。 |
| `src/main/java/com/director/timeline/playback/camera/TimelineCameraPathManager.java` | (1) `quatToEuler(q, referenceRollDeg)` 增加归一化与 `pitch = ±90°` 万向锁分支（`DIR-073-F02`）；(2) 新增 `resolveTangentPrev`/`resolveTangentNext` 阻断 `dt <= 1e-6f` 同时间戳硬切切线传播，并在 `sampleBezier` 补齐 `KeyType.CORNER` 支点处理（`DIR-073-F05`）。 |
| `src/main/java/com/director/timeline/model/camera/path/CameraPathClip.java` | 新增 `transient Runnable timeChangeListener`，在 `setStartTime`/`setEndTime`/`offsetTime` 触发通知（`DIR-073-F06`）。 |
| `src/main/java/com/director/timeline/model/TimelineTrack.java` | (1) 新增 `cameraPathOrderDirty` + `ensureCameraPathOrder()` + `cameraPathTimeChanged()`，在添加/移除路径时绑定/解绑监听器，按需排序（无每帧排序开销）（`DIR-073-F06`）；(2) `hasCameraPathOverlap` 跳过 `clipEnd <= clipStart` 零长度片段（`DIR-073-F07`）。 |

---

## 8. 相机坐标系及旋转约定

经源码直接核实：
- **Director 关键帧四元数**（`TimelineCameraPathManager.eulerToQuat`, L574–585）：
  - `rot.x = pitch`, `rot.y = yaw`, `rot.z = roll`（单位：度）
  - 内旋顺序 **Y → X → Z**：`R = Ry(yaw) * Rx(pitch) * Rz(roll)`
- **Minecraft 实际渲染相机**（`CameraMixin.java:62-70`）：
  - `Camera.setRotation(yaw, pitch)` 构造 `rotationYXZ(π - yaw, -pitch, 0)`，不钳制 `pitch`；随后 `CameraMixin` 施加 `rotation.rotateZ(roll)`，即 `R_mc = Ry(π - yaw) * Rx(-pitch) * Rz(roll)`。
- **万向锁不变量一致性**：
  - 在 `pitch = +90°` 处，两者均满足 `yaw - roll = const`（`Director`: `atan2(-R[2][0], R[0][0])`；`MC`: `π - (yaw - roll)`）。
  - 在 `pitch = -90°` 处，两者均满足 `yaw + roll = const`。

---

## 9. 四元数转换验证矩阵

`quatToEuler(Quaternionf q, float referenceRollDeg)` 在 `|2(wx - yz)| >= 0.99999f` 时：
- `r00 = 1 - 2(y² + z²)`, `r20 = 2(xz - wy)`, `combined = deg(atan2(-r20, r00))`
- `pitch = +90°` → `roll = referenceRollDeg`, `yaw = wrapDegrees180(combined + roll)`
- `pitch = -90°` → `roll = referenceRollDeg`, `yaw = wrapDegrees180(combined - roll)`
- 测试矩阵覆盖：`pitch ∈ {0, ±45, ±89, ±89.999, ±90}` × `yaw ∈ {0, 45, -135, 179, -179}` × `roll ∈ {0, 25, -40}`（共 **135 组**）+ 垂直穿越连续采样（41 帧），全部满足：
  - `|eulerToQuat(quatToEuler(q)).dot(q)| > 0.9999`
  - Minecraft `Forward` 与 `Up` 方向向量误差 `< 1e-3`
  - 无 `NaN`/`Infinity`，保留用户设置的 `Roll`。

---

## 10. 硬切关键帧时间与切线语义

- **排序与硬切时间点**：`TimelineCameraPathManager.setKeyframes` 使用稳定排序 `Comparator.comparingDouble(CameraKeyframe::getTime)` 保留同时间戳关键帧的相对顺序；`findNextKeyframeIndex` 查找首个 `time < kf.time`，因此在硬切时刻 `t_cut` 精确切换至该时间戳的最后一帧（兼容 2 帧及 3+ 帧同时间戳）。
- **切线隔离**：`resolveTangentPrev`/`resolveTangentNext` 仅在相邻帧时间差 `<= 1e-6f` 时将邻接控制点钳至端点自身（`p0 = p1` 或 `p3 = p2`），同时作用于：
  - Catmull-Rom 位置曲线；
  - Bezier 自动手柄（`computeAutoOutHandle`/`computeAutoInHandle`），**不影响用户手动设置的 `FREE`/`ALIGNED` Bezier 手柄**；
  - SQUAD 旋转切线（`interpolateRotation`）。
- **正常曲线保护**：时间戳间隔 `> 1e-6f` 的正常曲线完全保持原有 Catmull-Rom 艺术超调与 Bezier 手柄表现。

---

## 11. 路径排序及重叠裁决规则

- **延迟重排**：`CameraPathClip` 修改 `startTime`/`endTime`/`offsetTime` 后回调 `TimelineTrack.cameraPathTimeChanged()`，仅置 `cameraPathOrderDirty = true` 并更新模型动态时长；仅在 `getCameraPathClips()`/`findActivePathClip()`/`findCustomPathClipAt()`/`hasCameraPathOverlap()` 读取且 dirty 为 `true` 时执行一次稳定排序（`Comparator.comparingDouble(CameraPathClip::getStartTime)`），零每帧排序开销。
- **确定性裁决**：同轨存在多个有效路径覆盖同一时间时，按 `startTime` 升序（同 `startTime` 保持稳定插入顺序）首个匹配胜出，内存态与保存重载后完全一致，不依赖 `HashMap`。
- **零长度路径**：`clipEnd <= clipStart` 在 `isActiveAt` 中恒为 `false`，且现已在 `hasCameraPathOverlap` 中跳过，不再阻塞编辑拖拽。

---

## 12. 相对路径交接语义（含 `NEEDS_PRODUCT_DECISION` 说明）

- **相邻路径（无重叠）**：A `[0, 4)` + 相对 B `[4, 8)`，`resolvePathClipEnterContext(B)` 在 `entryTime = 4.0` 取 `A(nextDown(4.0))` 对齐起点，衔接完全连续，且正向/反向/直接 Seek/多 FPS 一致。
- **同轨重叠相对路径（如 A `[0, 8)` 与相对 B `[5, 12)`）— `NEEDS_PRODUCT_DECISION`**：
  - 现有 UI 通过 `hasCameraPathOverlap` + `resolvePathClipStartTime` 默认避免同轨路径重叠，因此重叠仅出现在程序化构造或历史工程中。
  - 若确实发生重叠且 B 在 `t = 8` 才接管控制权，存在三种互斥产品策略：
    - **策略 A（现状）**：B 在 `t = 5` 处采样参考姿态，并按自身源时间 `(t - 5) / 7` 推进；优点是不篡改 B 的源时间/速度，缺点是 `t = 8` 接管瞬间存在硬切位置跳变。
    - **策略 B（接管时刻对齐但保持源进度）**：在 `t = 8` 采样参考姿态；但因 `t_norm(8) = 3/7 ≠ 0`，`Dolly.sample(8)` 仍会瞬移 `3/7 * distance`，无法实现无缝接续，除非同时重新定义相对偏移基准。
    - **策略 C（模型层禁止同轨 `CameraPathClip` 重叠）**：在 `TimelineTrack.addCameraPathClip` 强制互斥；清晰无歧义，但需确认是否允许历史重叠工程加载兼容。
  - 按审查原则，本轮未擅自改动重叠相对路径的创作语义，交由产品/审阅方决定后再实施。

---

## 13. 预览与导出一致性验证

- **相机关键帧（含硬切与 `±90°` 垂直俯仰）与相邻路径**：全部基于确定性时间 `float timeSeconds` 与无状态快照采样，正向连续播放、直接 Seek、反向拖动、离线导出采样、重复同时间采样与多 FPS 同时间采样结果在浮点容差内完全一致。
- **历史相关行为说明**：仅预览未排期自由视角播放时的 `allowRuntimeSeed`（允许捕获当前玩家视角作为相对路径起点）及路径间隙释放玩家控制权为既有有意设计（DIR-046-01），导出固定禁用 runtime seed 并由 `ExportCameraCoverage` 保持确定性姿态。

---

## 14. 新增测试及全量构建结果

### 14.1 新增专项测试（3 个测试类，12 项测试）
1. [Phase273R2CameraRotationAndHardCutTest.java](file:///d:/development/DC/director/src/test/java/com/director/timeline/playback/camera/Phase273R2CameraRotationAndHardCutTest.java)（6 项）：覆盖 135 组四元数往返与 `±90°` 万向锁、垂直穿越与 Yaw `±180°` 连续性、Pitch `120°` 空间旋转等价性（F03）、Catmull-Rom/Bezier/SQUAD 双帧与三帧同时间硬切隔离与重载一致、正常 Catmull-Rom 超调与手动 Bezier 手柄保真。
2. [Phase273R2CameraPathSortAndOverlapTest.java](file:///d:/development/DC/director/src/test/java/com/director/timeline/playback/camera/Phase273R2CameraPathSortAndOverlapTest.java)（4 项）：覆盖 `offsetTime`/`setStartTime` 延迟重排与重载一致、零长度路径不阻塞 `hasCameraPathOverlap`、相邻相对路径无缝交接（Seek/反向拖动一致）、移除路径解绑监听器安全。
3. [Phase273R2R1SupplementaryVerificationTest.java](file:///d:/development/DC/director/src/test/java/com/director/timeline/playback/Phase273R2R1SupplementaryVerificationTest.java)（2 项）：覆盖 `AddTrackCommand` Undo/Redo 天气轨道不误锁 `manuallyDisabled`（R1-C02）、跨所有权切换窗口的演员音效导出与重绑定一致性（R1-C01）。

### 14.2 全量构建与 JUnit XML 统计
执行命令：
```powershell
.\gradlew.bat test build --rerun-tasks
```
- **构建结果**: `BUILD SUCCESSFUL in 1m`（9 actionable tasks: 9 executed）
- **JUnit XML 精确统计**（提取自 `build/test-results/test/TEST-*.xml`，共 472 份报告）：
  - **Total**: `2,870`（较 R1 `2,858` 新增 `+12`）
  - **Passed**: `2,867`（较 R1 `2,855` 新增 `+12`）
  - **Failures**: `0`
  - **Errors**: `0`
  - **Skipped**: `3`（`FFmpegVideoEncoderIntegrationTest`，未计入 Passed）

---

## 15. 冻结模块完整性

经 `git status` 与 `git diff --stat` 核查，本轮仅修改 5 个授权生产文件，**零修改**以下全部冻结模块：
- B.3 渲染管线、`WholeContainerRenderSections`、Sodium 区块刷新、Iris/BSL 兼容层、天气双通道渲染、大型容器建拆与虚拟/真实方块交接、`BlockAnimationRenderer.filterActiveEntries`、导出相机区块流式加载、FFmpeg 编码器、`MusicTrackerMixin`、本地玩家与阴影隐藏、鼠标工具交互、Phase 2.7.1 环境同步、Phase 2.7.2 增量求值、Phase 2.7.3-R1 已验收功能、工程文件格式、UI 布局。
- 未提前处理 `F04`、`F09`、`F11`、`F14` 或进入 Phase 2.8。

---

## 16. 未解决风险与真机验收项目

1. **待产品决策**：`DIR-073-F07` 同轨重叠相对相机路径交接策略（见第 12 节策略 A/B/C）。
2. **留待 Phase 2.7.3-R3（边界加固）**：`DIR-073-F04`、`F11`、`F14` 及待明确语义的 `F09`。
3. **真机专项验收建议**：
   - 客户端内制作垂直俯拍/仰拍（`pitch = ±90°`）带非零 `Roll` 的镜头路径，目视确认无万向锁抖动或翻转；
   - 制作同时间戳相机硬切镜头，目视确认硬切前后静止段无甩动超调；
   - 拖动已存在的相机路径越过另一路径后，确认时间线采样顺序与重启重载后一致。

---

## 17. 是否具备进入 Phase 2.7.3-R3 的条件

**具备进入条件（待独立代码审查通过后即可进入 Phase 2.7.3-R3）**：
- R1 两项补充验证全部闭环（且通过真实复现修复了 `AddTrackCommand` Undo 误锁 `manuallyDisabled` 的隐患与 `yieldOwnership` `lastTime` 残留）；
- 五项相机缺陷中 3 项完全修复（`F02`, `F05`, `F06`）、1 项数学实证 `NOT_REPRODUCED`（`F03`）、1 项零长度缺陷已修复且重叠相对路径标记 `NEEDS_PRODUCT_DECISION`（`F07`）；
- 全量 2,867 项测试通过，0 失败 / 0 错误，冻结模块 100% 完整。
