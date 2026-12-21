# Director — Phase 2.7.3-R1 Audio, Actor & Environment Correctness 验收报告

**实施阶段**: Phase 2.7.3-R1（定点修复与回归验证）  
**仓库**: `Theopote/Director_Mod`  
**完成日期**: 2026-12-21  

---

## 1. 基准 Commit SHA

- **Baseline Commit**: `85c9d757b812cd44a00fca0011c48afa670d188e`（Phase 2.7.3 关键帧与动画片段正确性审查报告提交）

---

## 2. 当前 Commit SHA 或待提交状态

- **当前状态**: 待提交工作区（基于 `85c9d757b812cd44a00fca0011c48afa670d188e`）
- **变更统计**:
  - 新增生产辅助类：2 个（`AudioClipVolumeSampler.java`, `ActorTrackOwnership.java`）
  - 修改生产类：8 个（`+117 / -119` 行）
  - 新增专项回归测试：5 个测试类，共 23 项测试
  - 新增本验收报告：`docs/reviews/phase-2.7.3-r1-audio-actor-environment-correctness.md`

---

## 3. 五项缺陷的源码复核结果

| 缺陷编号 | 优先级 | 复核结论 | 简要说明 |
|---|---|---|---|
| **`DIR-073-F01`** | P0 | **CONFIRMED & FIXED** | 核实 `TimelineAudioExporter.collectEventClips` 两处路径（`AudioTrack` 与兼容性 `TimelineTrack`）均依赖预览全局 `TimelineAudioService.getInstance().getVolumeMultiplierForEvent(e)`，经 `ExportTimelineSnapshot.copy` 克隆后 `AudioEvent` 获得新 UUID，导致音量倍率恒退化为 `1.0f`；同时发现 `ExportTimelineSnapshot.copy` 未复制 `AudioTrack.trackVolume`。 |
| **`DIR-073-F08`** | P1 | **CONFIRMED & FIXED** | 核实 `ActorRuntimeController.update` 按轨道顺序依次更新并允许非胜出轨道覆盖/销毁共享 `PreviewEntity`，而 `sampleCameraTarget`/`sampleRelationTarget` 取首条未静音轨道、`poseFeedback`/`refreshPosePreview` 遇双轨直接返回 `null`/`false`、`ActorAnimationSoundExport` 重复收集非胜出轨音效。 |
| **`DIR-073-F10`** | P1 | **CONFIRMED & FIXED** | 核实 `EntityClipSampler.java:238-252` 先调用 `applyAnimation` 采样独立 `EntityAnimationClip`，随后被 `presetOwner.getPreset()` 无条件覆盖。 |
| **`DIR-073-F12`** | P1 | **CONFIRMED & FIXED** | 核实 `ActorRouteMotion.once` 与 `EntityClipSampler.applyActorRoute` 在 `ONCE` 模式下将含 `sourceOffset` 的 `sourceTime` 除以裁剪后 `getLength()` 而非 `getSourceLength()`；同时核实 `EntityTransformClip` (`from/to`)、`ActorActionClip`、`ActorRelationClip` 忽略 `sourceOffset`，而 `ActorPoseClip` 与全局 `EntityClipKeyframe` 按设计不使用 `sourceOffset`。 |
| **`DIR-073-F13`** | P1 | **CONFIRMED & FIXED** | 核实 `AbstractTrackTimelinePlaybackController.checkAndAutoActivate` 在 `trackCount >= 2` 且 `activeTrack == null` 时未选中首条轨道；且用户显式 `setEnabled(false)` 会被后续 `checkAndAutoActivate()` 强制重新启用。 |

---

## 4. 修复前最小复现

修复前先行编写 5 个专项回归测试套件并在未修改生产代码的基线上运行，全部命中预期断言失败：
1. **F01** (`Phase273R1ExportAudioAutomationTest`): 5/6 失败 — `frozenExportPreservesLinearSmoothStepAndZeroVolumeAutomation` (L112)、`overlappingAudioClipsUseDeterministicLastCoveringClip` (L161)、`multiTrackMuteSoloEnabledAndTrackVolumeRespected` (L190)、`mutatingOriginalAfterFreezeDoesNotAffectExportAndConsecutiveExportsStayIsolated` (L227)、`compatibilityNonAudioTrackSubclassResolvesVolumeAutomation` (L248) 全部返回默认倍率 `1.0f` 而非预期音量曲线值。
2. **F08** (`Phase273R1ActorOwnershipResolutionTest`): 3/4 失败 — Track 1 失效 / Track 2 生效时 `sampleCameraTarget(actorId, 7.0f)` 返回 `null` (L88)；`ActorAnimationSoundExport.collect` 重复输出 2 条音效而非 1 条 (L149)；重载后仍返回 `null` (L169)。
3. **F10** (`Phase273R1ActorAnimationPriorityTest`): 3/3 失败 — `[2, 5]` 区间内采样 `animationId` 返回 `"walk"` 而非 `"wave"` (L56, L88, L121)。
4. **F12** (`Phase273R1ActorTrimSourceTimeTest`): 4/5 失败 — 左裁剪 `[4, 10]` 的 `ONCE` 路线在 `t=6.0s` 处返回 `x=10.0`（提前到达终点）而非 `x=6.0` (L55, L72, L152)；裁剪后的 `EntityTransformClip`/`ActorActionClip`/`ActorRelationClip` 局部相位偏移丢失 (L130)。
5. **F13** (`Phase273R1WeatherTrackInitTest`): 3/5 失败 — 2 条天气轨道初始加载后 `activeTrack == null` (L67)；显式 `setEnabled(false)` 后被 `checkAndAutoActivate()` 强行重新启用 (L128)；切工程后 2 条轨道未自动激活 (L163)。

---

## 5. 实际根因

1. **DIR-073-F01**: 导出音频路径耦合了实时预览单例 `TimelineAudioService` 的内存 `linkedClipByEventId`（UUID 键控）映射，而 `ExportTimelineSnapshot.copy()` 经 DTO 重建 `AudioEvent` 时重新生成了随机 UUID，导致所有导出事件查表恒 miss。此外，`ExportTimelineSnapshot.copy()` 未将 `AudioTrack.trackVolume` 同步到冻结副本（持久化 DTO 不含该字段）。
2. **DIR-073-F08**: 缺乏统一的 `actorId -> winning TimelineTrack` 裁决器，导致 `update`（后轨覆盖并可能误删前轨实体）、`sampleCameraTarget`/`sampleRelationTarget`（首条未静音轨，忽略是否活跃）、`poseFeedback`/`refreshPosePreview`（双轨直接拒绝）以及 `ActorAnimationSoundExport`（全轨重复采集）各自采用互相冲突的策略。
3. **DIR-073-F10**: `EntityClipSampler` 中 `Spawn.preset` 赋值代码位于 `applyAnimation(result, animationClips, ...)` 之后，导致基础层覆写了显式独立动画层。
4. **DIR-073-F12**: `ActorRouteMotion.once` 与 `EntityClipSampler.applyActorRoute` 使用裁剪后窗口长度 `getLength()` 作为 `ONCE` 进度分母和速度基准，与 `sourceTime(timeSeconds)`（包含 `sourceOffset`）量纲不匹配；`EntityTransformClip` (`from/to`)、`ActorActionClip`、`ActorRelationClip` 未采用 `sourceTime` / `getSourceLength`。
5. **DIR-073-F13**: `AbstractTrackTimelinePlaybackController.checkAndAutoActivate` 的多轨分支只判断了 `activeTrack != null && !model.getTracks().contains(activeTrack)`，漏掉了 `activeTrack == null` 的初始加载情形；且缺少 `manuallyDisabled` 标志区分「无轨/未初始化」与「用户主动关闭」。

---

## 6. 修复方案及生产代码变更

| 文件 | 变更说明 |
|---|---|
| `src/main/java/com/director/timeline/audio/AudioClipVolumeSampler.java` *(新增)* | 提取纯无状态音量采样器：`sampleClipVolume(clip, time)`（预览与导出共用）与 `resolveEventVolumeMultiplier(track, event)`（基于冻结轨道内音频片段解析，last-covering-clip 规则与 `TimelineAudioService.rebuildAudioLinksFromTimeline` 一致）。 |
| `src/main/java/com/director/ui/timeline/audio/TimelineAudioService.java` | `computeVolumeForClipAtTime` 改为直接委托 `AudioClipVolumeSampler.sampleClipVolume`，消除重复插值实现。 |
| `src/main/java/com/director/export/video/TimelineAudioExporter.java` | 正常 `AudioTrack` 路径与兼容性 `TimelineTrack` 路径均改用 `AudioClipVolumeSampler.resolveEventVolumeMultiplier(t, e)`，彻底解除对 `TimelineAudioService.getInstance()` 的依赖。 |
| `src/main/java/com/director/export/video/ExportTimelineSnapshot.java` | 在 `copy(TimelineModel)` 内存中同步 `AudioTrack.trackVolume` 至冻结副本，不修改工程文件格式。 |
| `src/main/java/com/director/timeline/actor/ActorTrackOwnership.java` *(新增)* | 提取共享、确定性的多轨归属裁决器 `resolveOwnerTrack(tracks, actorId, time)` 与 `resolveOwnersAt(tracks, time)`（活跃优先，轨道列表顺序打破平局，不依赖 `HashMap`）。 |
| `src/main/java/com/director/actor/runtime/ActorRuntimeController.java` | 在 `update`（非胜出轨调用 `yieldOwnership()` 不触碰共享 `PreviewEntity`/props 且不进入 `ActorPosePass`）、`sampleCameraTarget`、`sampleRelationTarget`、`poseFeedback`（服务附着光源 `LightAttachments`）及 `refreshPosePreview` 统一接入 `ActorTrackOwnership`。 |
| `src/main/java/com/director/export/video/ActorAnimationSoundExport.java` | 收集演员 `PLAY_SOUND` 时按 `ActorTrackOwnership.resolveOwnerTrack(model.getTracks(), actorId, event.time()) == track` 过滤，防止非胜出重复轨产生双倍音效。 |
| `src/main/java/com/director/timeline/playback/entity/EntityClipSampler.java` | (1) 将 `Spawn.preset` 移至 `applyAnimation(result, animationClips, ...)` 之前作为基础层，保留 `secondaryPreset` 与 `Spawn.boneAnimation` 顶层覆盖；(2) `applyActorRoute` (`ONCE`)、`applyTransformClip` (`from/to`)、`sampleAction`、`applyActorRelation` 统一使用 `sourceTime` / `getSourceLength`，同时保持 `applyRootKeys` 全局关键帧时间不重复偏移。 |
| `src/main/java/com/director/timeline/playback/entity/ActorRouteMotion.java` | `once(route, localTime)` 分母由 `route.getLength()` 改为 `route.getSourceLength()`。 |
| `src/main/java/com/director/timeline/playback/AbstractTrackTimelinePlaybackController.java` | 新增 `manuallyDisabled` 标志；`setEnabled` 记录用户显式开关；`checkAndAutoActivate` 多轨分支将 `activeTrack != null && ...` 修正为 `activeTrack == null \|\| ...`，且仅在 `!manuallyDisabled` 时自动启用；`activeTrackCleared()`（`clear()` 路径）复位 `manuallyDisabled = false`。 |

---

## 7. 音频快照关联与隔离策略

- **数据权威**: 离线导出完全基于 `ExportTimelineSnapshot` 冻结后的 `TimelineModel` 内部 `AudioTrack` / `TimelineTrack` 及其 `AudioTimelineClip` 与 `AudioClipKeyframe` 求值，不再读取实时预览的 `TimelineAudioService` 可变映射表。
- **关联规则**: `AudioClipVolumeSampler.resolveEventVolumeMultiplier(track, event)` 按轨道内已按 `startTime` 排序的 `track.getClips()` 遍历音频片段（`AudioTimelineClip` 或含 `AudioClipKeyframe` 的片段），采用 `[start - 0.0005f, end + 0.0005f]` 容差与 last-covering-clip 规则，与 `TimelineAudioService.rebuildAudioLinksFromTimeline()` 的持久化重建语义完全一致。
- **语义确认**: 现有 `AudioClipKeyframe` 为事件触发时刻的瞬时音量倍率 `[0, 1]`（非播放期间动态包络），本阶段严格保持预览与导出语义一致，未重复相乘，保留 `event.volume`、`trackVolume`、`pitch`、`mute`、`solo`、`enabled` 及预卷/尾部逻辑。
- **隔离保证**: 冻结后修改原工程关键帧或连续执行多次导出均互不污染。

---

## 8. 演员多轨归属裁决矩阵

由 `ActorTrackOwnership` 统一提供给实时渲染、相机跟随、演员关系、附着点光源 (`LightAttachments` -> `poseFeedback`) 及离线导出 (`ActorAnimationSoundExport`)：

| 轨道 1 状态 | 轨道 2 状态 | 胜出轨道 | 预览实体 / 相机 / 关系 / 光源 / 导出音效行为 |
|---|---|---|---|
| 活跃 (`isPresentAt == true`) | 非活跃 (`isPresentAt == false`) | **轨道 1** | 轨道 2 执行 `yieldOwnership()`，不得销毁轨道 1 的 `PreviewEntity` 或触发事件 |
| 非活跃 (`isPresentAt == false`) | 活跃 (`isPresentAt == true`) | **轨道 2** | 轨道 2 接管所有子系统；轨道 1 静默让权 |
| 活跃 | 活跃 | **轨道列表先者**（确定性，不依赖 `HashMap`） | 先者唯一驱动实体、事件、相机、关系与音效；后者让权 |
| 非活跃 | 非活跃 | **轨道列表先者**（用于单次安全清理） | 统一返回 `null` / 销毁状态，无重复操作 |
| 静音 (`isMuted == true`) | 活跃 | **轨道 2** | 静音轨道退出竞争，立即由未静音轨道接管 |
| 被删除 | 活跃 | **轨道 2** | 剩余轨道无缝接管 |
| 轨道重排 (`moveTrack`) | 均活跃 | **新列表先者** | 裁决随列表顺序确定性切换，保存重载后完全一致 |

---

## 9. 演员动画层叠优先级矩阵

由低到高的最终层叠顺序（`EntityClipSampler` + `ActorPoseEvaluator`）：

| 层级 | 来源 | 字段 / 载体 | 生效与覆盖规则 |
|---|---|---|---|
| 1（最低） | 基础程序化步态 / 关节动作 | `ActorRouteGait` + `ActorRouteTurnPose` | 始终作为基底姿态 |
| 2（基础预设） | `EntitySpawnClip.preset` | `result.animationId` (`animationIsPreset = true`) | 在无活跃独立 `EntityAnimationClip` 时作为主预设播放 |
| 3（显式覆盖） | 独立 `EntityAnimationClip` | `result.animationId` (`animationIsPreset = true`) | 在有效区间内覆盖 `Spawn.preset` 的 `id`/`loop`/`speed`/`blend`/`localTime`/`envelope`；静音或离开区间后恢复 `Spawn.preset`；多独立片段重叠按 `(startTime, UUID)` 后者胜出 |
| 4（次预设叠加） | `EntitySpawnClip.secondaryPreset` | `result.secondaryPresetAnimation` | 独立槽位混合叠加在主预设之上 |
| 5（快速姿态） | `ActorPoseClip` | `result.poseOverride*` | 按身体部位覆盖 |
| 6（手工骨骼） | `EntitySpawnClip.boneAnimation` | `result.animationId` (`animationIsPreset = false`)，原主预设退入 `result.presetAnimation` | 始终叠在 `Spawn.preset` 与独立 `EntityAnimationClip` 之上 |
| 7（最高） | 脚底接触 IK 修正 | `ActorRouteFootContact` | 最终落地接触修正 |

---

## 10. 各类演员片段源时间映射矩阵

| 片段类型 | 全局时间 | 片段局部时间 | 源时间 (`sourceTime`) | 源长度 (`getSourceLength`) | 裁剪后长度 (`getLength`) | Speed / Loop | 关键帧时间基准 | 裁剪语义结论 |
|---|---|---|---|---|---|---|---|---|
| `ActorRouteClip` (`ONCE`) | `t` | `t - start` | `t - start + sourceOffset` | 原始路线时长 | 裁剪后可见时长 | 路线长度 / `sourceLength`；不循环 | 无关键帧 | **已修复**：使用 `sourceTime / sourceLength`，左/右/双端/多次裁剪不重新缩放速度与进度 |
| `ActorRouteClip` (`LOOP` / `PING_PONG`) | `t` | `t - start` | `t - start + sourceOffset` | 原始时长 | 裁剪后可见时长 | `speed` 控制周期 `curveLen / speed` | 无关键帧 | 原已使用 `sourceTime`，裁剪前后相位完全一致 |
| `EntitySpawnClip` / `EntityAnimationClip` | `t` | `t - start` | `t - start + sourceOffset` | 原始时长 | 裁剪后可见时长 | `speed` + `loop` | `EntityClipKeyframe` 为**全局时间** | 动画/包络使用 `sourceTime` + `sourceLength`；根关键帧保持全局时间不重复偏移 |
| `EntityTransformClip` | `t` | `t - start` | `t - start + sourceOffset` | 原始时长 | 裁剪后可见时长 | 无 Speed/Loop | `EntityClipKeyframe` 为**全局时间** | **已修复**：`from/to` 插值使用 `sourceTime / sourceLength`，`applyRootKeys` 保持全局时间避免重复偏移 |
| `ActorActionClip` | `t` | `t - start` | `t - start + sourceOffset` | 原始时长 | 裁剪后可见时长 | 程序化相位 | 无关键帧 | **已修复**：`actionLocalTime` 使用 `sourceTime`，保持左裁剪前后动作相位连续 |
| `ActorRelationClip` | `t` | `t - start` | `t - start + sourceOffset` | 原始时长 | 裁剪后可见时长 | `angularSpeed` (`CIRCLE_AROUND`) | 无关键帧 | **已修复**：`relationLocalTime` 使用 `sourceTime`，保持左裁剪前后环绕角度相位连续 |
| `ActorPoseClip` | `t` | `t - start` | 不适用 | 不适用 | 过渡时长 `end - start` | 无 Speed/Loop | 无关键帧 | **按设计保留区间语义**：其 Javadoc 明确定义在前一姿态与当前目标姿态间沿当前片段时长线性过渡 |

---

## 11. 天气轨道初始化状态矩阵

| 场景 | 天气轨数量 | `activeTrack` 前态 | `manuallyDisabled` | `checkAndAutoActivate()` 后 `activeTrack` | `enabled` 后态 |
|---|---|---|---|---|---|
| 空工程 | `0` | `null` 或旧轨 | 保持不变 (`false`) | `null` | `false`（不标记为 `manuallyDisabled`） |
| 单轨首次加载 / 新增 | `1` | `null` | `false` | `firstTrack` | `true` |
| 多轨首次加载 (`>= 2`) | `>= 2` | `null` | `false` | **`firstTrack`**（修复前为 `null`） | **`true`**（修复前为 `false`） |
| 已有有效活动轨再增轨 | `>= 2` | 有效 `w2` | `false` | 保留 `w2` | `true` |
| 活动轨被删除 | `>= 1` | 已删旧轨 | `false` | 切换至 `firstTrack` | `true` |
| 用户显式关闭天气后编辑关键帧 | `>= 1` | 有效 `w1` | `true` | 保留 `w1`（并重建采样器） | **`false`**（不再被强行重新启用） |
| 工程切换 / `clear()` 后加载新工程 | `>= 1` | `null` | 复位为 `false` | 新工程 `firstTrack` | `true` |

---

## 12. 新增测试及覆盖范围

新增 5 个专项回归测试类（共 23 项测试，全部直接调用真实生产逻辑）：
1. [Phase273R1ExportAudioAutomationTest.java](file:///d:/development/DC/director/src/test/java/com/director/export/video/Phase273R1ExportAudioAutomationTest.java)（6 项）：覆盖倍率 `0.0/0.2/0.5/0.8`、`LINEAR/SMOOTH/STEP`、无关键帧、多片段重叠、多音频轨、`Mute/Solo/Enabled/trackVolume/pitch`、冻结前后与预览一致性、冻结后改原工程隔离、连续导出无污染、兼容性非 `AudioTrack` 轨道路径。
2. [Phase273R1ActorOwnershipResolutionTest.java](file:///d:/development/DC/director/src/test/java/com/director/actor/runtime/Phase273R1ActorOwnershipResolutionTest.java)（4 项）：覆盖双轨同 `actorId`（一有效二无效、一无效二有效、双有效、双无效）、胜出轨静音/删除/重排、音频导出防重复、序列化重载与快照一致性。
3. [Phase273R1ActorAnimationPriorityTest.java](file:///d:/development/DC/director/src/test/java/com/director/timeline/playback/entity/Phase273R1ActorAnimationPriorityTest.java)（3 项）：覆盖 `Walk [0,10]` + `Wave [2,5]` 前/中/后切换、静音保底、`Blend/Speed/Loop/LocalTime`、手工 `boneAnimation` 顶层叠加、连续播放/直接 Seek/导出快照一致性。
4. [Phase273R1ActorTrimSourceTimeTest.java](file:///d:/development/DC/director/src/test/java/com/director/timeline/playback/entity/Phase273R1ActorTrimSourceTimeTest.java)（5 项）：覆盖 `ONCE` 左/右/双端/连续多次裁剪及裁剪后移动、`LOOP`/`PING_PONG` 多速度（`0.5x/2.0x`）、`EntityTransformClip`/`ActorActionClip`/`ActorRelationClip` 裁剪相位一致、保存重载、反向拖动、直接 Seek 与导出一致。
5. [Phase273R1WeatherTrackInitTest.java](file:///d:/development/DC/director/src/test/java/com/director/timeline/playback/weather/Phase273R1WeatherTrackInitTest.java)（5 项）：覆盖 `0/1/2+` 天气轨、保留有效活动轨、删除活动轨回退、用户主动禁用不被覆写、工程切换复位自动激活。

---

## 13. 全量测试与构建结果

执行命令：
```powershell
.\gradlew.bat test build --rerun-tasks
```

- **构建结果**: `BUILD SUCCESSFUL in 1m 3s`（9 actionable tasks: 9 executed）
- **JUnit XML 精确统计**（提取自 `build/test-results/test/TEST-*.xml`，共 469 份报告）：
  - **Total**: `2,858`（较基线 `2,835` 新增 `+23`）
  - **Passed**: `2,855`（较基线 `2,832` 新增 `+23`）
  - **Failures**: `0`
  - **Errors**: `0`
  - **Skipped**: `3`（均为 `FFmpegVideoEncoderIntegrationTest`，未计入 Passed）

---

## 14. 冻结模块完整性检查

经 `git status` 与 `git diff --stat` 核查，以下全部冻结模块均**零修改**：
- B.3 渲染管线、`WholeContainerRenderSections`、Sodium 区块提交、Iris/BSL 兼容层、天气双通道渲染、大型容器建拆与虚拟/真实方块交接、`BlockAnimationRenderer.filterActiveEntries`、导出相机区块流式加载、FFmpeg 编码器、`MusicTrackerMixin`、本地玩家与阴影隐藏、鼠标工具交互、Phase 2.7.1 环境同步、Phase 2.7.2 增量求值机制、工程文件格式、UI 布局。
- 本阶段未触碰 `F02/F03/F04/F05/F06/F07/F09/F11/F14` 或 `R01–R12`。

---

## 15. 尚未解决的问题及真机验证事项

1. **留待 Phase 2.7.3-R2（相机专项）**：`DIR-073-F02`（万向锁）、`F03`（Pitch 约定与范围）、`F05`（同时间硬切切线污染）、`F06`（路径移动重排）、`F07`（重叠交接与零长度）。
2. **留待 Phase 2.7.3-R3（边界加固）**：`DIR-073-F04`、`F11`、`F14` 及待明确产品语义的 `F09`。
3. **真机专项回归事项**：
   - 在客户端带多音频关键帧淡入淡出曲线导出 MP4，实听确认导出音轨与预览音量曲线一致。
   - 在客户端对含双条绑定同一 `actorId` 的演员轨道工程验证：实时实体、相机跟随与附着点光源三者位置同步，且非胜出轨不销毁实体。
   - 保留 Phase 2.7.2-R1 的附着点光源真机移动回归验证。

---

## 16. 是否具备进入 Phase 2.7.3-R2 的条件

**具备进入条件（待独立代码审查通过后即可进入 Phase 2.7.3-R2）**：
- 本阶段 5 项授权缺陷（`F01`、`F08`、`F10`、`F12`、`F13`）均已完成「源码核实 → 失败复现 → 最小修复 → 专项与全量回归通过」完整闭环；
- 2,855 项测试全部通过，0 失败 / 0 错误，冻结模块保持 100% 完整。
