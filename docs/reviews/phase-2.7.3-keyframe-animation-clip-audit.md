# Director — Phase 2.7.3 Keyframe & Animation Clip Correctness Audit

**审查阶段**: Phase 2.7.3（AUDIT ONLY — 仅审查，不修改生产代码）  
**仓库**: `Theopote/Director_Mod`  
**审查日期**: 2026-12-21  

---

## 1. 审查基准 Commit SHA

- **HEAD Commit**: `2d16f9a6d7e93fe78efe944b26944efd04be93cd` (`2d16f9a — 修复渲染过滤及光照缓存多项缺陷`)
- **工作区基线**: 审查前工作区干净，审查期间未修改任何生产代码或测试代码，仅新增本审查报告。

---

## 2. 实际审查文件及方法

### 2.1 审查方法
1. **源码逐行核验**：针对时间轴模型、全部 9 类轨道、所有关键帧与片段子类、插值/缓动实现、实时预览与离线导出调用链进行全量源码读取与交叉核验。
2. **区分三类行为**：严格区分（a）有意设计的艺术性超调（如 `EASE_OUT_BACK`、`EASE_OUT_ELASTIC`、`BezierEase` 超调）；（b）合法的轨道专属语义（如 `OrbitPathClip` 方向符号语义、`ExportCameraCoverage` 间隙保持、`Weather` 粒子导出裁剪）；（c）可复现的真实数值或逻辑缺陷。
3. **独立全量构建与 JUnit XML 统计**：在当前环境独立执行 `.\gradlew.bat test build --rerun-tasks`，并直接解析 `build/test-results/test/TEST-*.xml` 汇总精确测试数。

### 2.2 实际审查核心文件清单
| 领域 | 实际审查文件 |
|---|---|
| **时间轴核心模型与公共采样** | `TimelineModel.java`, `TimelineTrack.java`, `TimelineClip.java`, `TrackType.java`, `TimelineInterpolation.java`, `TimelineSelectable.java`, `ClipKeyframe.java`, `VisibilityKeyframe.java`, `KeyframeSamplingSupport.java`, `TrackKeyframeEditSupport.java`, `TimelineSamplingContext.java`, `TimelineSamplingPolicy.java`, `AbstractModelTimelinePlaybackController.java`, `AbstractTrackTimelinePlaybackController.java` |
| **插值与缓动** | `EasingFunction.java`, `BezierEase.java`, `InterpolationMode.java`, `KeyframeTrack.java`, `ChannelValueAdapters.java`, `AnimationAsset.java`, `BoneTrack.java`, `core/animation/container/Keyframe.java`, `WholeMotionCurves.java` |
| **相机与路径 (DIR-073-05)** | `CameraKeyframe.java`, `CameraViewportProfile.java`, `ViewportMath.java`, `CameraPathClip.java`, `DollyPathClip.java`, `OrbitPathClip.java`, `CranePathClip.java`, `CustomPathClip.java`, `FollowPathClip.java`, `RecordedPathClip.java`, `OrbitCenterResolver.java`, `CameraPathSample.java`, `CameraTrackSampler.java`, `CameraCurveChannels.java`, `CameraRuntime.java`, `CameraSample.java`, `FollowCameraBaker.java`, `TimelineCameraController.java`, `TimelineCameraPathManager.java`, `ExportCameraCoverage.java` |
| **方块/容器与体素动画 (DIR-073-06)** | `TimelineClipBlockController.java`, `PerBlockFrameRanges.java`, `SequenceVisibility.java`, `WholeContainerEffectCursor.java`, `BlockAnimationEngine.java`, `PerBlockAnimationTiming.java`, `PerBlockSchedule.java`, `PerBlockEffectTrigger.java`, `WholeContainerAnimation.java`, `ClipAnimationConfig.java`, `VoxelClip.java`, `VoxelKeyframe.java` |
| **演员与实体动画 (DIR-073-06)** | `ActorTrack.java`, `EntityClip.java`, `EntityTimelineClip.java`, `EntitySpawnClip.java`, `EntityDespawnClip.java`, `EntityTransformClip.java`, `EntityAnimationClip.java`, `EntityStateClip.java`, `EntityLookAtClip.java`, `EntityActionClip.java`, `ActorActionClip.java`, `ActorPoseClip.java`, `ActorRouteClip.java`, `ActorRelationClip.java`, `EntityClipKeyframe.java`, `EntityClipSampler.java`, `EntitySample.java`, `ActorRouteMotion.java`, `ActorRouteSampler.java`, `ActorEventSources.java`, `AnimationEventClock.java`, `AnimationData.java`, `AnimationDataSampler.java`, `DefaultAnimationPlayer.java`, `ActorRuntimeController.java`, `ActorPoseEvaluator.java`, `ActorTrackSampleCache.java`, `ActorRelationTimeResolver.java`, `ActorPresetClock.java` |
| **音频 / 灯光 / 时间 / 天气 / 季节** | `AudioTrack.java`, `AudioEvent.java`, `AudioTimelineClip.java`, `AudioClipKeyframe.java`, `AudioTrackSampler.java`, `TimelineAudioController.java`, `TimelineAudioPlaybackPolicy.java`, `TimelineAudioService.java`, `LightTimelineClip.java`, `LightKeyframe.java`, `LightTimelineSampler.java`, `LightTurnOn.java`, `LightEffect.java`, `PointLightSampler.java`, `PointLightRuntime.java`, `TimeKeyframe.java`, `TimeTrackSampler.java`, `TimelineWorldController.java`, `WeatherKeyframe.java`, `WeatherTrackSampler.java`, `WeatherSample.java`, `WeatherEffectSampler.java`, `WeatherEventController.java`, `WeatherParticleController.java`, `TimelineWeatherController.java`, `SeasonKeyframe.java`, `SeasonTrackSampler.java`, `TimelineSeasonController.java` |
| **预览与导出一致性 (DIR-073-07)** | `PlaybackOrchestrator.java`, `UIPlaybackBridge.java`, `TimelinePlaybackSampler.java`, `ExportTimelineSnapshot.java`, `ExportFrameSequence.java`, `VideoExportTask.java`, `VideoRenderPipeline.java`, `OffscreenVideoRenderer.java`, `TimelineAudioExporter.java`, `ScheduledAudioMixer.java`, `TimelineModelPersistence.java` |

---

## 3. 关键帧类型与采样器架构图

### 3.1 时间权威与采样数据流架构

```mermaid
flowchart TD
    TM["TimelineModel (double currentTime / float getCurrentTime)"]
    TM -->|"实时预览: UIPlaybackBridge -> PlaybackOrchestrator"| PREV["PREVIEW Context"]
    TM -->|"离线导出: ExportTimelineSnapshot -> ExportFrameSequence"| EXP["EXPORT Context"]

    PREV --> DISP["TimelinePlaybackSampler / 各子系统 Controller"]
    EXP --> DISP

    DISP --> CAM["CameraTrackSampler + TimelineCameraPathManager"]
    DISP --> BLK["TimelineClipBlockController -> BlockAnimationEngine / WholeContainerAnimation"]
    DISP --> ACT["ActorRuntimeController -> EntityClipSampler / AnimationAsset / AnimationDataSampler"]
    DISP --> LGT["PointLightRuntime -> LightTimelineSampler -> LightTimelineClip.sample"]
    DISP --> TIM["TimelineWorldController -> TimeTrackSampler"]
    DISP --> WTH["TimelineWeatherController -> WeatherTrackSampler + WeatherEffectSampler"]
    DISP --> SEA["TimelineSeasonController -> SeasonTrackSampler"]
    DISP --> AUD["TimelineAudioController -> AudioTrackSampler (预览) / TimelineAudioExporter (导出)"]
    DISP --> VOX["VoxelClip.sample (VOXEL 轨道)"]
```

### 3.2 关键帧类型与采样器完整对应表 (DIR-073-01)

| 关键帧类 | 所属轨道/容器 | 时间单位与精度 | 存储结构与排序机制 | 同时间戳策略 | 对应采样器 / 求值入口 |
|---|---|---|---|---|---|
| `CameraKeyframe` | `CAMERA` 轨道 `automationKeyframes` 或 `CustomPathClip.keyframes` | `float` 秒 | `ArrayList`；插入时按 `time` 排序；`TimelineCameraPathManager` 构建快照时按 `time` 排序 | 不去重；`findNextKeyframeIndex` 跳过同时间前帧，但邻帧仍参与 Catmull-Rom/Bezier（见 `DIR-073-F05`） | `TimelineCameraPathManager.sample(float)` / `CameraTrackSampler` |
| `TimeKeyframe` | `TIME` 轨道 `automationKeyframes` | `float` 秒 | `ArrayList`；采样器构建时按 `(time, String.valueOf(id))` 排序 | `KeyframeSamplingSupport.collapseSameTimeKeys`（**Last-wins**） | `TimeTrackSampler.sample(float)` |
| `WeatherKeyframe` | `WEATHER` 轨道 `automationKeyframes` | `float` 秒 | `ArrayList`；采样器构建时按 `(time, id.toString())` 排序 | `KeyframeSamplingSupport.collapseSameTimeKeys`（**Last-wins**） | `WeatherTrackSampler.sampleAt(float)` |
| `SeasonKeyframe` | `SEASON` 轨道 `automationKeyframes` | `float` 秒 | `ArrayList`；采样器构建时按 `(time, UUID)` 排序 | `KeyframeSamplingSupport.collapseSameTimeKeys`（**Last-wins**） | `SeasonTrackSampler.sampleAt(float)` |
| `ClipKeyframe` | `TimelineClip.clipKeyframes`（基类） | `float` 秒（全局时间） | `ArrayList`；添加/移动时按 `time` 排序 | `addKeyframe(float)` 有 `1e-4f` 去重；`addKeyframe(ClipKeyframe)` **未去重** | 子类专用采样器 |
| `VisibilityKeyframe` | `TimelineClip.visibilityKeyframes` | `float` 秒（相对片段起点局部时间） | `TreeSet<VisibilityKeyframe>`（按 `time` 排序） | 添加时按 `VISIBILITY_TIME_EPSILON = 1e-3f` 替换同槽位关键帧 | `TimelineClip.computeAlphaAt(float)` / `computeAlphaAtGlobalTime(float)` |
| `LightKeyframe` | `LightTimelineClip.clipKeyframes` | `float` 秒（全局时间） | `ArrayList`（继承 `TimelineClip`） | `addKeyframe(ClipKeyframe)` 未按时间戳去重（见 `DIR-073-R05`） | `LightTimelineClip.sample(PointLight, float)` |
| `AudioClipKeyframe` | `AudioTimelineClip.clipKeyframes` | `float` 秒（全局时间） | `ArrayList`（继承 `TimelineClip`） | `addKeyframe(float)` 有 `1e-4f` 去重 | `TimelineAudioService.computeVolumeForClipAtTime(...)`（仅预览生效，见 `DIR-073-F01`） |
| `AudioEvent` | `AudioTrack.events` | `float` 秒（全局时间） | `ArrayList`（按 `startTime` 排序，二分范围查询） | 允许同时间多事件并发触发（`ALLOW_MIXING`） | `AudioTrackSampler.sample` / `TimelineAudioExporter.collectEventClips` |
| `VoxelKeyframe` | `VoxelClip.clipKeyframes` | `float` 秒（全局时间） | `ArrayList`（继承 `TimelineClip`） | `addKeyframe(float)` 有 `1e-4f` 去重 | `VoxelClip.sample(float)` |
| `EntityClipKeyframe` | `EntitySpawnClip` / `EntityTransformClip` 的 `keyframes` | `float` 秒（全局时间） | `ArrayList`（按 `time` 排序，带通道掩码 `POSITION/ROTATION/SCALE`） | `findPrevKeyframe`/`findNextKeyframe` 按 `<=` 与 `>` 划分 | `EntityClipSampler.applyRootKeys(...)` |
| `ChannelKeyframe<T>` | `AnimationAsset` -> `BoneTrack` -> `KeyframeTrack<T>` | `float` 秒（资产局部时间） | `ArrayList`（二分定位 + `TIME_EPSILON = 1e-5f` 槽位替换） | 严格单槽位替换，不允许重复时间戳 | `KeyframeTrack.sample(float, T)` |
| `AnimationKeyframe` | `AnimationData`（内置骨骼动画） | `float` 秒（资产局部时间） | `ArrayList`（按 `time` 排序，二分下界查找） | 构造/排序后按二分下界求值 | `AnimationData.sampleAt(float)` / `AnimationDataSampler` |
| `core.animation.container.Keyframe<T>` | 遗留/容器泛型关键帧 DTO | `double` 秒 | 独立值对象 | 无容器级管理 | 非主时间轴采样器路径 |

**时间权威结论 (DIR-073-01 #9–#10)**:
- `TimelineModel`（内部 `double currentTime`，对外兼容 `float getCurrentTime()`，配合 `audioSeekRevision`、`playbackClockEpoch`、`playbackStateRevision`）是所有连续采样器的**唯一时间权威**。
- 发现的次级时钟/非时间轴定时器（详见第 9 节与风险项）：
  1. `UIPlaybackBridge` 读取 `RenderTickCounter` / `System.nanoTime()` 仅用于预览推进 `TimelineModel`（含 `0.5s` 债务上限），导出不使用。
  2. `TimelineSeasonController.flushRerender` 使用 `System.currentTimeMillis()` 做 `100ms` 区块重绘节流（仅预览，导出由 `awaitTerrain()` 等待收敛）。
  3. `OffscreenVideoRenderer.refreshGlobals`（L69）将 `client.world.getTime()` 传给着色器全局 `GameTime`，未锁定到时间轴时间（`DIR-073-R07`）。

---

## 4. 动画片段类型与时间语义矩阵 (DIR-073-03)

| 片段类型 | 区间语义 | `start` / `end` / `duration` 约束 | 局部时间、速度、偏移、循环、裁剪、反向 | 零长度行为 | 片段前 / 片段后状态 |
|---|---|---|---|---|---|
| **`TimelineClip` (容器 — 整容器模式)** | 活动区间 **`[start, end)`**；模型 `containsTime` 为 **`[clipStart, clipEnd]`** | 构造/resize 最小 `0.05f`；`setTimeRange` 允许 `0`（`DIR-073-R03`） | `start = min(clipEnd, clipStart + delay)`，`end = min(clipEnd, start + duration)`；无速度/循环/反向 | `end <= start` 时 `time >= start` 直接跳到终态 `progress=1` | Build: 前隐藏 / 后**保持显示**；Demolish: 前保持显示 / 后**保持隐藏**；可选 `postAnimationFade`（见 `DIR-073-F09`） |
| **`TimelineClip` (容器 — 逐块模式)** | 单块动画 **`[blockStart, blockEnd)`**；总有效尾端 `effectiveEnd = (ALL_AT_ONCE ? start : end) + delay + duration`（不裁剪至 `clipEnd`） | `sequenceSpan = max(0, end - start)`；`duration = INSTANT ? 0 : config.duration` | `blockStart = start + delay + globalDelay + n * sequenceSpan`；无速度/循环 | `clipLength == 0` 时所有块 `n = 0` 同时触发 | Build: 前空 / 后**保持全量**；Demolish: 前全量 / 后**保持全空** |
| **`CameraPathClip` (Dolly/Orbit/Crane/Custom/Follow/Recorded)** | 严格半开 **`[startTime, endTime)`** (`isActiveAt`) | 构造/`setStartTime`/`setEndTime` **未校验有限性或 `>= 0`**（`DIR-073-F04`） | `t = clamp01((time - start) / duration)`；`Orbit` 支持多圈/`degreesPerSecond`；`Recorded` 支持 `trim`、`reverse`、`smooth` | `isActiveAt` 恒为 `false`，但仍阻塞 `hasCameraPathOverlap`（`DIR-073-F07`） | 预览：首前/末后释放给玩家，中间间隙保持；导出：`ExportCameraCoverage` 保持首帧或 `nextDown(end)` |
| **`LightTimelineClip`** | 严格半开 **`[startTime, endTime)`** (`LightTimelineSampler.java:31`) | 继承 `TimelineClip` | `localTime = time - startTime` 驱动 `LightEffect`；`LightTurnOn` 在 `[start, end]` smoothstep；关键帧按全局时间采样 | `isActiveAt` 不可覆盖 | 片段外不激活（无光源贡献）；关键帧首前贴首帧、末后贴末帧 |
| **`AudioTimelineClip` / `AudioEvent`** | `AudioEvent` 为点事件；`getEventsInRange` 闭区间 `[from, to]`；`sampleWindow` 为 `(from, to]` 或 `[from, to]` | 继承 `TimelineClip`；`AudioEvent` 点时间 `float` | 无速度/循环/倒放；反向拖动 `AudioTrackSampler` 直接跳过不发声 | 点事件自身为零长度 | 触发后由 MC 音效引擎/离线混音器自然播完（导出带 `0..endTime` 预卷） |
| **`VoxelClip`** | `TimelineTrack.findClipAtTime` 半开 `[start, end)`；`VoxelClip.sample` 夹持在 `[start, end]` | 继承 `TimelineClip` | 关键帧间线性/平滑/阶梯插值，无速度/循环 | `end <= start` 时 `between()` 返回起始姿态 `a` | 片段前贴 `graphic.from()`，片段后贴 `graphic.to()` |
| **`EntitySpawnClip`** | 闭区间 **`[startTime, endTime]`** (`ActorTrack.findSpawnClipAt`) | `EntityClip` 基类 | `sourceTime = clamp(time - startTime + sourceOffset, 0, MAX)` 驱动内置 `preset`/`secondaryPreset`/`boneAnimation`；支持 `speed`、`loop` | 仅在 `time == startTime` 覆盖 | 片段外 `active = false`（销毁预览实体），不保持 |
| **`EntityDespawnClip`** | 覆盖闭区间 `[start, end]` + **持久后效 `time >= endTime`** | `despawn.startTime >= spawn.startTime` | `REMOVE` 销毁实体，`HIDE` 置 `visibility = 0` | `time >= endTime` 立即持久生效 | 片段结束后**持久保持**，直到更晚的 `EntitySpawnClip` 接管 |
| **`EntityTransformClip`** | 闭区间 **`[startTime, endTime]`** | `EntityClip` 基类 | `localTime = time - startTime`（**忽略 `sourceOffset`**，`DIR-073-F12`）；无循环 | `clipLength <= 0` 时提前返回丢弃自身关键帧但仍清除路线（`DIR-073-F11`） | 片段外恢复 Spawn 基础变换 |
| **`ActorRouteClip`** | 闭区间 **`[startTime, endTime]`** | `EntityClip` 基类 | `sourceTime` 驱动 `ONCE`/`LOOP`/`PING_PONG`；`ONCE` 误用裁剪后 `getLength()`（`DIR-073-F12`） | `duration <= 0` 时 `t = 1` | 片段外恢复 Spawn 基础位置 |
| **`EntityAnimationClip`** | 闭区间 **`[startTime, endTime]`** | `EntityClip` 基类 | `sourceTime` + `speed` + `loop`；被 `Spawn.preset` 无条件覆盖（`DIR-073-F10`） | `sourceTime = sourceOffset` | 片段外不保持 |
| **`ActorPoseClip` / `ActorActionClip` / `EntityStateClip` / `EntityLookAtClip` / `ActorRelationClip`** | 闭区间 **`[startTime, endTime]`** | `EntityClip` 基类 | `ActorPoseClip` 与前一姿态线性过渡；`ActorRelationClip` `CIRCLE_AROUND` 按 `relationLocalTime` 旋转；均忽略 `sourceOffset`（`DIR-073-F12`） | `ActorPoseClip` `duration <= 1e-5f` 立即置 `blend=1` | 片段外不保持，恢复基础状态 |
| **`EntityActionClip`** | 播放窗口 `(from, to]`（循环/起点为 `[from, to]`） | 点/区间事件触发 | 在 `action.startTime` 一次性触发 | 正常在 `startTime` 触发 | 无状态保持（一次性事件） |

---

## 5. 插值算法及边界行为矩阵 (DIR-073-02)

### 5.1 实际支持的插值与缓动算法全集

| 算法/曲线 | 实现位置 | 数学定义 | 首前/末后边界 | 零长度/同时间区间 | 非有限数 (`NaN`/`Inf`) | 分类判定 |
|---|---|---|---|---|---|---|
| `TimelineInterpolation.LINEAR` | `Weather/Light/Audio/Voxel/Entity` | `a + (b - a) * t` | 贴首/贴末 | 多数返回 `a`（`Light` 见 `R05`） | `Weather/Time/Season` 清洗为 `0f`；`VoxelClip` 传播 `NaN`（`F14`） | 标准线性 |
| `TimelineInterpolation.SMOOTH` | `Weather/Light/Audio/Voxel/Entity` | `t²(3 - 2t)`（三次 Smoothstep） | 贴首/贴末 | 返回 `a` | 同上 | 标准缓入缓出 |
| `TimelineInterpolation.STEP` | `Weather/Light/Audio/Voxel/Entity/Camera` | 区间 `[a, b)` 内保持 `a`，到 `b` 跳变 | 贴首/贴末 | 返回 `a` | 注意：`EntitySample.lerpFrom` 在 `t < 0.5f` 切换（`R09`），其余在 `b` 切换 | 轨道/工具差异 |
| `TimeInterpolation.CATMULL_ROM` | `TimeTrackSampler.java:288-290` | **实际为三次 Smoothstep `t²(3 - 2t)`**（非 4 点样条） | 贴首/贴末 | `collapseSameTimeKeys` 消除 | `sanitizeSampleTime` 清洗 | 合法轨道简化实现（命名易误解） |
| `TimeInterpolation.BEZIER` | `TimeTrackSampler.java:291` | **实际为五次 Smootherstep `t³(t(6t-15)+10)`** | 贴首/贴末 | 同上 | 同上 | 合法轨道简化实现 |
| `SeasonKeyframe.Interpolation.CATMULL_ROM` | `SeasonTrackSampler.java:257-269` | 真实 4 点 Hermite Catmull-Rom 样条（结果 clamp 到字段范围） | 贴首/贴末 | `collapseSameTimeKeys` 消除 | `sanitizeSampleTime` 清洗 | 真实 4 点样条 |
| `CameraKeyframe` `CATMULL_ROM` + SQUAD | `TimelineCameraPathManager.java:197-263, 526-573` | 位置：均匀 4 点 Catmull-Rom；旋转：四元数 SQUAD；FOV：线性 | 贴首/贴末 | 同时间帧漏入邻帧切线（**`DIR-073-F05`**） | `sample(NaN)` 误返末帧（**`DIR-073-F04`**） | 存在真实缺陷 (`F02/F04/F05`) |
| `CameraKeyframe` `BEZIER` | `TimelineCameraPathManager.java:270-311` | 三次 Bezier 位置曲线 + 自动/手动手柄；旋转支持 SLERP/SQUAD | 贴首/贴末 | 同时间帧污染自动手柄（**`DIR-073-F05`**） | 同上 | 存在真实缺陷 (`F05`, `R01`) |
| `EasingFunction` (12 种) | `EasingFunction.java:52-105` | `LINEAR`, `QUAD`, `CUBIC`, `QUART`, `QUINT`, `BOUNCE`, `BACK`, `ELASTIC` | 输入 clamp `[0, 1]` | `t=0 -> 0`, `t=1 -> 1` | 非有限输入归 `0.0f` | **`EASE_OUT_BACK`/`ELASTIC` 允许艺术性超调（有意设计 DIR-055-06）** |
| `BezierEase` + `KeyframeTrack<T>` | `BezierEase.java`, `KeyframeTrack.java:86-104`, `ChannelValueAdapters.java` | 20 步二分求时间根；位置 `lerp`、旋转 `slerp`、缩放 `lerp`（正缩放下限 `1e-4f` 防翻转） | `<= first` 贴首，`>= last` 贴末 | `TIME_EPSILON = 1e-5f` 槽位替换 | `KeyframeTrack.sample(NaN)` 传播 `NaN`（**`DIR-073-F14`**） | `y1/y2` 允许艺术性超调；直接调用 `sample(NaN)` 为缺陷 |
| `OrbitPathClip.interpolateOrbitAngle` | `OrbitPathClip.java:604-629` | `|sweep| >= 359.9°` 保持多圈；部分扫过归一化到 `[-180°, 180°]` 后按 `clockwise` 强加正负号 | `t` clamp `[0, 1]` | `0` 扫过返回 `start` | 未校验 `start`/`end` 有限性 | **有意设计的轨道专属语义**（已被 `OrbitPathClipAngleInterpolationTest` 锁定），但对 `>180°` 部分扫过存在 UX 风险（`R02`） |

---

## 6. 各类轨道的重叠策略矩阵 (DIR-073-04)

| 轨道类型 (`TrackType`) | 同轨道多片段/关键帧重叠 | 多轨道控制同一目标 | 同起始时间 / 完全包含裁决 | 静音 (`isMuted`) / 隐藏 (`isVisible`) / 独奏 (`isSolo`) | 遍历顺序稳定性 | 审查策略分类 |
|---|---|---|---|---|---|---|
| **`CONTAINER`** | 不同容器可重叠；同容器由 `canAddClip`/`setBoundContainerId` 拒绝 | 跨轨道同容器被拒绝；若遗留恢复出现重复，运行期按列表顺序 last-write-wins（含静音轨覆盖，见 `R04`） | 编辑期唯一约束；运行期后遍历覆盖前遍历 | 检查 `isVisible() && !isMuted()`；**忽略 `isSolo()`** | `ArrayList` + `LinkedHashMap`（确定） | **`EXCLUSIVE`**（产品不变式） / 运行期兜底 **`ALLOW_OVERRIDE`** |
| **`CAMERA`** | 允许同轨多个 `CameraPathClip` 重叠；`findActivePathClip` 返回列表首个匹配（`startTime` 修改后不重排，见 `F06`） | 多 `CAMERA` 轨通过 `cameraCutTimes` 裁决唯一胜出轨道（最新 `cut <= t`，同时间列表先者胜），否则取 `activeTrack` | 同轨先匹配覆盖后者（并导致交接上下文错误 `F07`） | 仅检查 `!isMuted()`；**忽略 `isVisible()` 与 `isSolo()`** | `ArrayList` + `TreeMap`（确定） | 同轨 **`ALLOW_OVERRIDE`**（修改 `startTime` 后退化为 **`UNDEFINED`**）；多轨 **`EXCLUSIVE`**；路径 vs 关键帧 **`ALLOW_OVERRIDE` + `ALLOW_MIXING`**（镜头属性） |
| **`ACTOR`** | 同轨按 `EntityClip.compareTo` `(startTime, UUID)` 排序：`Spawn/Transform/Route/ActorAction/ActorPose/ActorRelation` 后者覆盖；`State` 按字段叠加；`LookAt` 按最高 `strength`；`Despawn/EntityAction` 累积 | **多轨绑定同一 `actorId` 存在冲突**（实时渲染后者覆盖甚至销毁，相机/关系查询取前者，见 **`DIR-073-F08`**） | `(startTime, UUID)` 完全确定；完全包含按排序决定 | 仅检查 `!isMuted()`；**忽略 `isVisible()` 与 `isSolo()`** | `LinkedHashMap` + 有序列表（确定） | 同轨依片段类型分别为 **`ALLOW_OVERRIDE`** / **`ALLOW_MIXING`**；多轨同 `actorId` 为 **`UNDEFINED`** |
| **`AUDIO`** | 允许任意事件/片段重叠并发混音 | 所有可听 `AUDIO` 轨并发混音 | 全部并发，无互斥 | `TimelineAudioPlaybackPolicy.isAudible` 完整支持 `isVisible() && !isMuted()` + **`isSolo()`** | 导出按轨道+时间排序（确定）；预览 `TimelineAudioController.samplers` 使用 `HashMap`（触发顺序不稳定，`R06`） | **`ALLOW_MIXING`** |
| **`LIGHT`** | 同 `lightId` 允许重叠，最新 `startTime` 胜出；不同 `lightId` 取光照最大值 `Math.max` | 跨轨道同 `lightId` 同样按最新 `startTime` 胜出 | 同 `startTime` 时轨道/片段列表先者胜出 | `LightTimelineSampler` 完整支持 `isVisible() && !isMuted()` + **`isSolo()`** | `ArrayList`（确定） | 同 `lightId` **`ALLOW_OVERRIDE`**；不同 `lightId` **`ALLOW_MIXING`** |
| **`TIME`** | 同时间戳关键帧经 `collapseSameTimeKeys` 后者胜出 | `TimelineWorldController` 仅驱动单一 `activeTrack` | `(time, String.valueOf(id))` 后者胜出 | 仅检查 `!isMuted()`；**忽略 `isVisible()` 与 `isSolo()`** | 确定 | 同轨 **`ALLOW_OVERRIDE`**；多轨 **`EXCLUSIVE`** |
| **`WEATHER`** | 同时间戳关键帧经 `collapseSameTimeKeys` 后者胜出 | `TimelineWeatherController` 仅驱动单一 `activeTrack`（加载 `>= 2` 轨时 `activeTrack` 为 `null` 缺陷，见 **`DIR-073-F13`**） | `(time, id.toString())` 后者胜出 | 仅检查 `!isMuted()`；**忽略 `isVisible()` 与 `isSolo()`** | 确定 | 同轨 **`ALLOW_OVERRIDE`**；多轨 **`EXCLUSIVE`** |
| **`SEASON`** | 同时间戳关键帧经 `collapseSameTimeKeys` 后者胜出 | `TimelineSeasonController` 仅驱动单一 `activeTrack` | `(time, UUID)` 后者胜出 | 仅检查 `!isMuted()`；**忽略 `isVisible()` 与 `isSolo()`** | 确定 | 同轨 **`ALLOW_OVERRIDE`**；多轨 **`EXCLUSIVE`** |
| **`VOXEL`** | 同轨多 `VoxelClip` 允许重叠；`findClipAtTime` 返回首个半开匹配 | 独立渲染各个 `VoxelClip` | 同轨首个匹配胜出 | 依赖调用方过滤 | `ArrayList`（确定） | **`ALLOW_OVERRIDE`**（同轨查询） / **`ALLOW_MIXING`**（跨轨并存） |

---

## 7. 相机关键帧专项审查 (DIR-073-05)

1. **Yaw 跨越 ±180° 连续性**：**通过**。`TimelineCameraPathManager` 使用 YXZ 四元数 SLERP/SQUAD，且 `relativeRotationLog`（L565–572）正确处理 `w < 0` 双覆盖最短弧；`CameraRuntime.lerpAngle`、`FollowPathClip`（先解缠再加权平均）及 `RecordedPathClip` 均正确使用 `wrapDegrees`。
2. **Pitch 合法范围与万向锁奇点**：**存在两项确认缺陷**。
   - `TimelineCameraPathManager.quatToEuler`（L587–609）在 `pitch = ±90°`（`|t2| ≈ 1`）时缺少万向锁分支，`atan2(≈0, ≈0)` 会引起 Yaw/Roll 突跳（**`DIR-073-F02`**）。
   - `CameraKeyframe.setRotation` 与 `CameraCurveChannels.write` 未将 Pitch 限制在 `[-90°, 90°]`，导致精确关键帧/`STEP` 返回原始越界 Pitch，而四元数插值帧经 `asin` 折叠并翻转 Yaw/Roll 180°（**`DIR-073-F03`**）。
3. **Roll 连续性**：在非万向锁区间内随四元数 SLERP/SQUAD 连续过渡；万向锁处受 `DIR-073-F02` 影响。
4. **FOV 插值与范围**：`CameraKeyframe.setFov` 校验有限性并限制合理范围；`sampleCatmullRom`/`sampleBezier` 中 FOV 始终使用线性 `lerpFloat`（无超调越界风险）。
5. **硬切镜头 vs 非预期跳变**：
   - 创作者通过 `cameraCutTimes`（多轨硬切）或 `KeyType.HOLD` / `SegmentPathType.STEP` 构造的硬切工作正常；但 `HOLD`/`STEP` 会提前返回 `toSample(k0)` 从而覆盖显式设置的 `rotationInterpolation`（`DIR-073-R01`）。
   - 若创作者通过「同时间戳双关键帧」制造硬切，前帧会污染后续 `CATMULL_ROM` / `BEZIER` 切线，引发非预期大幅甩动（**`DIR-073-F05`**）。
6. **路径片段边界、重叠与排序**：
   - 半开区间 `[startTime, endTime)` 在相邻片段交接处完全一致。
   - 但 `CameraPathClip.setStartTime`/`offsetTime` 不触发 `TimelineTrack.cameraPathClips` 重排（**`DIR-073-F06`**），且重叠片段的 `resolvePathClipEnterContext` 在被遮挡的 `startTime` 采样而非实际交接时刻，导致交接跳变（**`DIR-073-F07`**）。
   - `OrbitPathClip.centerOnActor` 在 `onEnter` 中以静态 `orbit.center` 而非演员位置计算半径与起始角（**`DIR-073-F06` 关联，独立编号 `DIR-073-F07` 旁之 `DIR-073-F07`/见第 11 节完整编号**）。
7. **跟随目标丢失与重现**：`FollowPathClip.evaluate`（L132–137）在目标缺失时直接退回 `fallback`（默认 `Vec3d.ZERO`），重现时再瞬移回目标位置（`DIR-073-R08`）。
8. **直接跳转、连续播放与不同 FPS 一致性**：所有相机采样器（包括 `FollowPathClip` 固定时间窗滤波与 `RecordedPathClip` 5 点对称时间窗平滑）均严格以时间 `float timeSeconds` 为自变量，**与 FPS 和播放历史无关**。

---

## 8. 方块动画与演员动画时间映射 (DIR-073-06)

### 8.1 方块/容器动画时间映射（逻辑层，未触及 B.3 渲染交接）
- **整容器 (`WholeContainerAnimation`)**：`start = min(clipEnd, clipStart + delay)`，`end = min(clipEnd, start + duration)`，活动区间 `[start, end)`，退出相位反转 `ELASTIC`/`BOUNCE` 曲线相位 `phase = 1 - raw`。所有非有限与反转边界均有防护，纯函数幂等。
- **逐块 (`PerBlockAnimationTiming` + `BlockAnimationEngine`)**：`blockStart = start + delay + globalDelay + n * sequenceSpan`，`blockEnd = blockStart + duration`（允许延伸至 `clipEnd` 之后，`TimelineModel.calculateDynamicDuration` 已纳入 `getEffectiveAnimationEndTime()`）。原生退出变换（`FADE_OUT`, `EXPLODE`, `IMPLODE`, `FLY_OUT`, `SHRINK_OUT`, `GRAVITY_FALL`）直接使用 `tEased`，进入类变换在退出相位反转 `1 - tEased`。
- **建造 vs 拆除起止状态**：Build（`ENTER`）前隐藏、后保持全量；Demolish（`EXIT`）前保持全量、后保持全空。
- **发现的问题**：
  1. `TimelineClip.computeAlphaAtGlobalTime` 在 `fadeEnd` 处存在透明度阶跃跳变，且 `isInPostAnimationFade(fadeEnd)` 与 `isFullyRestored(fadeEnd)` 同时为 `true`（**`DIR-073-F09`**）。
  2. `TimelineClip.computeAlphaAtGlobalTime(Float.NaN)` 未清洗 `NaN`，会调用 `new VisibilityKeyframe(NaN, ...)` 抛出 `IllegalArgumentException`（**`DIR-073-F14`**）。
  3. 建造/拆除相位判定在可见性层依据 `ContainerType.DEMOLITION`，在渲染变换层依据 `ClipAnimationConfig.phase == EXIT`，存在数据源分裂风险（`DIR-073-R03`）。
- **特效幂等性**：`WholeContainerEffectCursor` 与 `PerBlockEffectTrigger` 在暂停、拖动与反向 Seek 时正确复位并抑制重复触发，逻辑采样完全幂等。

### 8.2 演员动画时间映射
- **主时钟链**：`TimelineModel.getCurrentTime()` → `ActorRuntimeController.update(time, windows)` → `EntityClipSampler.sampleAt` / `sampleSnapshot` → `ActorPoseEvaluator`（调用 `AnimationAsset.sampleScaled` / `AnimationDataSampler` / `ActorPresetClock`）。
- **发现的确认缺陷**：
  1. **多轨道同 `actorId` 冲突 (`DIR-073-F08`)**：实时预览遍历 `runtimes.values()` 使后轨覆盖前轨（甚至在后轨未激活时销毁前轨激活的预览实体），而 `sampleCameraTarget`/`sampleRelationTarget` 返回首个匹配未静音轨道。
  2. **独立 `EntityAnimationClip` 被 `Spawn.preset` 静默覆盖 (`DIR-073-F10`)**：`EntityClipSampler.java:238-252` 先采样 `animationClips`，随后若 `presetOwner.getPreset() != null` 直接覆写 `result.animationId` 等全部字段。
  3. **零长度 `EntityTransformClip` 丢失关键帧但仍清除路线 (`DIR-073-F11`)**：`applyTransformClip` 在 `clipLength <= 0` 时提前返回，跳过 `applyRootKeys`，但外层 `applyTransform` 仍置 `result.routeClip = null`。
  4. **裁剪 (`trimTimeRange`) 后 `sourceOffset` 映射不一致 (`DIR-073-F12`)**：`ActorRouteClip` (`ONCE`) 将含 `sourceOffset` 的 `sourceTime` 除以裁剪后的 `getLength()` 而非 `getSourceLength()`；同时 `EntityTransformClip`、`ActorActionClip`、`ActorPoseClip`、`ActorRelationClip` 完全忽略 `sourceOffset`。
  5. **`EntityClipSampler.sampleAt(time, true)` 首帧与反向 Seek 事件非幂等 (`DIR-073-R10`)**：非窗口路径在 `lastEventSample == NaN` 时 `eventFrom = -Infinity`（仅对 `PLAY_SOUND`/`SPAWN_PARTICLE` 过滤过期事件），反向步进时 `eventFrom = Math.nextDown(time)` 会重触发恰好落在 `time` 的事件。

---

## 9. 预览与导出调用链对照 (DIR-073-07)

### 9.1 逐子系统对照表

| 场景属性 | 实时预览调用链 | 视频导出调用链 | 一致性判定 |
|---|---|---|---|
| **相机位置与旋转** | `PlaybackOrchestrator` → `TimelineCameraController.updateOwnerAndSample()`（允许未排期自由视角 seed；间隙释放） | `VideoRenderPipeline.applyCamera` → `TimelineCameraController.applySampleForExport()`（禁止 runtime seed；间隙由 `ExportCameraCoverage` 保持） | 片段内完全一致；间隙与相对入场 seed 存在有意设计差异（DIR-046-01，`R08`） |
| **容器动画进度与逻辑状态** | `PlaybackOrchestrator` → `TimelineClipBlockController.update(windows)`（`PREVIEW`，含粒子） | `TimelinePlaybackSampler.driveFullWorldSample` → `TimelineClipBlockController.update()`（`EXPORT`，无粒子，等待 `WholeContainerRenderSections` 就绪） | 逻辑进度与方块状态完全一致；粒子/世界写入按 `TimelineSamplingContext` 隔离 |
| **演员姿态** | `ActorRuntimeController.update(windows)` | `ActorRuntimeController.update()`（空窗口）+ `SeasonWorldEffects.markActorsSyncedToCurrentIce()` | 姿态完全一致；动画音效由 `ActorAnimationSoundExport` 离线合成 |
| **世界时间** | `TimelineWorldController.update()` → `TimeTrackSampler` | `TimelineWorldController.update()` → `TimeTrackSampler` | **完全一致** |
| **季节** | `TimelineSeasonController.onTimelineTick(t)`（`100ms` 节流重绘） | `TimelineSeasonController.onTimelineTick(t)` + `awaitTerrain()` 等待收敛 | 逻辑采样一致；导出消除预览重绘滞后 |
| **天气** | `TimelineWeatherController.updateForPlayback(t)` + `tickEvents(t)` + `WeatherParticleController.tick()` | `updateForPlayback(t)` + `tickEvents(t)`（`EXPORT` 禁用雷声、闪电实体与 `WeatherParticleController` 粒子） | 降雨/降雪梯度与闪电闪光一致；**天气粒子与雷声在导出中缺失**（`DIR-073-R11`，需确认是否符合预期） |
| **点光源逻辑状态** | `PointLightRuntime.update(model)` | `PointLightRuntime.update(model)` + `awaitTerrain()` | **完全一致** |
| **音频** | `TimelineAudioController` → `AudioTrackSampler`（应用 `TimelineAudioService.getVolumeMultiplierForEvent`） | `TimelineAudioExporter.exportWav`（经 `ExportTimelineSnapshot` 克隆后 `AudioEvent` UUID 刷新，音量自动化查找恒失败返回 `1.0f`） | **不一致 — 确认 HIGH 缺陷 (`DIR-073-F01`)** |

### 9.2 A–F 六种求值方式一致性结论
- **A (从起点连续播放) vs B (直接 Seek) vs C (反向拖动)**：所有连续状态采样器（相机路径/关键帧、容器/逐块动画、演员姿态、世界时间、季节、天气连续量、点光源）均为无状态纯函数，A/B/C 结果一致。历史依赖事件（音频、粒子、雷电、演员一次性动作）在 B/C 模式下按设计抑制或复位。
- **D (导出采样器)**：除 `DIR-073-F01`（音频音量自动化丢失）、天气粒子/雷声差异、`ExportCameraCoverage` 间隙保持及 `OffscreenVideoRenderer` 着色器 `GameTime` 未锁定时间轴外，与预览共享同一套确定性采样器。
- **E (同时间连续求值多次)**：所有连续采样器与缓存层（`TimelineWorldController`, `PointLightRuntime`, `ActorTrackSampleCache`, `AudioTrackSampler`）均保证幂等，不会重复触发副作用。
- **F (不同 FPS 导出采样同一时刻)**：`ExportFrameSequence.render` 使用 `(float)(start + index / (double) fps)`，无累计浮点漂移；在 `t = 1.0s` 处 30 FPS (`index=30`) 与 60 FPS (`index=60`) 生成位级相同的 `float`，全部确定性采样器输出完全一致。

---

## 10. 自动化测试覆盖矩阵 (DIR-073-08)

| 风险场景 | 覆盖状态 | 现有代表性测试类 | 缺口说明 |
|---|---|---|---|
| 1. 无关键帧 | **已覆盖** | `KeyframeBoundaryRegressionTest`, `KeyframeTrackTest`, `CameraSamplingDeterminismTest` | 覆盖充分 |
| 2. 单关键帧 | **已覆盖** | `KeyframeBoundaryRegressionTest`, `KeyframeEvaluationConsistencyTest`, `AnimationDataSamplerTest` | 覆盖充分 |
| 3. 双关键帧 | **已覆盖** | `KeyframeEvaluationConsistencyTest`, `LightTimelineTest`, `VoxelClipTest` | 覆盖充分 |
| 4. 多关键帧 | **已覆盖** | `CameraPathConsistencyMatrixTest`, `SeasonSamplingConsistencyTest`, `ActorMotionSamplingTest` | 覆盖充分 |
| 5. 重复时间 | **部分覆盖** | `KeyframeBoundaryRegressionTest`（Time/Weather/Season）, `KeyframeTrackTest` | **缺失**：相机 Catmull-Rom/Bezier 同时间戳硬切 (`F05`)、`LightKeyframe` 同时间戳 (`R05`) |
| 6. 无序输入 | **部分覆盖** | `KeyframeBoundaryRegressionTest`, `ActorClipOrderingTest` | **缺失**：`CameraPathClip.setStartTime` 后未重排 (`F06`) |
| 7. 极短时间间隔 | **部分覆盖** | `KeyframeBoundaryRegressionTest`, `AnimationTimeBoundaryTest` | **缺失**：零长度 `EntityTransformClip` (`F11`)、零长度 `CameraPathClip` 重叠检查 (`F07`) |
| 8. 非有限输入 (`NaN`/`Inf`) | **部分覆盖** | `EasingValidationTest`, `BlockAnimationSamplingDeterminismTest`, `TimelineTimeAuthorityTest` | **缺失**：`TimelineCameraPathManager.sample(NaN)` (`F04`)、`KeyframeTrack.sample(NaN)` / `VoxelClip.sample(NaN)` / `TimelineClip.computeAlphaAtGlobalTime(NaN)` (`F14`) |
| 9. 片段起始边界 | **已覆盖** | `TimelineClipIntervalSemanticsTest`, `ContainerClipBoundaryTest`, `AnimationTimeBoundaryTest` | 覆盖充分 |
| 10. 片段结束边界 | **部分覆盖** | `ContainerClipBoundaryTest`, `ExportCameraEndpointHoldTest`, `ActorLifecycleAndTrimTest` | **缺失**：`TimelineClip` `fadeEnd` 透明度跳变与谓词重叠 (`F09`) |
| 11. 相邻片段 | **已覆盖** | `TimelineClipIntervalSemanticsTest`, `CameraPathConsistencyMatrixTest`, `LightTimelineTest` | 覆盖充分 |
| 12. 重叠片段 | **部分覆盖** | `TimelineClipCompositionDeterminismTest`, `MultitrackEvaluationOwnershipTest`, `ActorAnimationLayerStackTest` | **缺失**：同轨相机重叠交接 (`F07`)、多轨同 `actorId` (`F08`)、Spawn `preset` 覆盖 `EntityAnimationClip` (`F10`)、多轨天气首次加载 (`F13`) |
| 13. 反向 Seek | **已覆盖** | `PlaybackSeekReplayContinuityTest`, `CameraPathSeekDeterminismTest`, `ScrubbingEventIsolationTest` | 缺少非窗口 `EntityClipSampler.sampleAt(t, true)` 反向精确命中测试 (`R10`) |
| 14. 循环边界 | **已覆盖** | `LoopBoundaryEventRegressionTest`, `PlaybackDebtAndLoopConsumerTest`, `ActorRouteTraversalTest` | 覆盖充分 |
| 15. 暂停状态编辑 | **已覆盖** | `Phase271TimelineCoreCorrectnessTest`, `PointLightRuntimeIncrementalTest`, `ContainerClipEditingSemanticsTest` | 覆盖充分 |
| 16. 工程切换 | **已覆盖** | `TimelineModelOwnershipTest`, `PointLightRuntimeIncrementalTest`, `ActorSamplingIsolationTest` | 覆盖充分 |
| 17. 预览与导出一致性 | **部分覆盖** | `ExportCameraSamplingConsistencyTest`, `ExportSamplingClockRegressionTest`, `ExportTimelineSnapshotTest` | **缺失**：导出 `AudioClipKeyframe` 音量自动化一致性 (`F01`) |
| 18. 相机角度跨越 ±180° | **部分覆盖** | `CameraOrientationHistoryDependencyTest`, `OrbitPathClipAngleInterpolationTest`, `CameraAuditRegressionTest` | **缺失**：Pitch `±90°` 万向锁 (`F02`) 与越界 Pitch 连续性 (`F03`) |

---

## 11. 已确认缺陷清单

### `DIR-073-F01`：视频导出静默丢失 `AudioClipKeyframe` 音量自动化曲线
- **文件路径**: `src/main/java/com/director/export/video/ExportTimelineSnapshot.java`, `src/main/java/com/director/timeline/persistence/TimelineModelPersistence.java`, `src/main/java/com/director/export/video/TimelineAudioExporter.java`
- **类名及方法**: `ExportTimelineSnapshot.copy(TimelineModel)`, `TimelineModelPersistence.getAudioEvent(AutomationKeyframeDTO)`, `TimelineAudioExporter.collectEventClips(float, float)`
- **对应代码证据**:
  - `ExportTimelineSnapshot.java:29-41` 通过 `TimelineModelPersistence.toDTO/fromDTO` 克隆冻结模型。
  - `TimelineModelPersistence.java:2473`：`AudioEvent ae = new AudioEvent(label, soundId, kdto.time);` 生成全新的 `UUID.randomUUID()`，未保留原 UUID。
  - `ExportTimelineSnapshot.java:95-116` 未重新绑定 `TimelineAudioService`。
  - `TimelineAudioExporter.java:234`：`e.getVolume() * TimelineAudioService.getInstance().getVolumeMultiplierForEvent(e)` 以新 UUID 查询 `linkedClipByEventId`（`TimelineAudioService.java:1191`），恒返回 `1.0f`。
- **触发条件**: 工程包含绑定 `AudioTimelineClip` 及 `AudioClipKeyframe` 音量淡入/淡出或静音曲线的 `AudioEvent`，执行视频导出。
- **最小复现步骤**: (1) 创建带 `AudioTimelineClip` 音量关键帧（如 `0.0f`）的工程；(2) 调用 `ExportTimelineSnapshot.copy(model)` 并安装快照；(3) 调用 `TimelineAudioExporter.collectEventClips(0f, duration)`。
- **预期结果**: 导出音频事件的音量应与预览一致，乘以对应 `AudioTimelineClip` 在 `e.getTime()` 处的插值音量。
- **实际结果**: 所有导出音频事件的音量倍率恒为 `1.0f`，音量自动化曲线完全失效。
- **影响范围**: 所有使用音频片段音量自动化的视频导出。
- **严重程度**: **HIGH (P0)**
- **推荐的最小修复方案**: 在 `TimelineAudioExporter.collectEventClips` 中直接基于当前冻结 `model` 的 `AudioTimelineClip` 区间与关键帧计算音量（或持久化/拷贝 `AudioEvent` UUID 并在导出快照中按冻结模型解析），消除对全局预览 `TimelineAudioService` 映射表的隐式依赖。
- **建议新增的回归测试**: `ExportAudioVolumeAutomationConsistencyTest` — 构造含 `AudioClipKeyframe`（如 `0.2f -> 0.8f`）的 `TimelineModel`，经 `ExportTimelineSnapshot.copy` 后验证 `TimelineAudioExporter.collectEventClips` 输出音量与预览 `TimelineAudioService.computeVolumeForClipAtTime` 一致。

---

### `DIR-073-F02`：相机四元数转欧拉角在 `pitch = ±90°` 处缺少万向锁处理
- **文件路径**: `src/main/java/com/director/timeline/playback/camera/TimelineCameraPathManager.java`
- **类名及方法**: `TimelineCameraPathManager.quatToEuler(Quaternionf)` (L587–609)
- **对应代码证据**:
  - L594–596: `t0 = 2(wz + xy)`, `t1 = 1 - 2(x² + z²)`, `roll = atan2(t0, t1)`
  - L599–601: `t2 = clamp(2(wx - zy), -1, 1)`, `pitch = asin(t2)`
  - L604–606: `t3 = 2(wy + zx)`, `t4 = 1 - 2(x² + y²)`, `yaw = atan2(t3, t4)`
  - 无 `Math.abs(t2) >= 1.0f - eps` 万向锁分支。
- **触发条件**: 相机关键帧插值经过或停留在垂直俯视/仰视（`pitch = ±90°`）。
- **最小复现步骤**: 在 `TimelineCameraPathManager` 中设置 `k0(t=0, yaw=45, pitch=90, roll=0)`、`k1(t=2, yaw=45, pitch=90, roll=0)`，采样 `t=1.0f`。
- **预期结果**: 返回 `pitch=90°, yaw=45°, roll=0°`（或与旋转矩阵等价的连续角）。
- **实际结果**: `t0≈0, t1≈0, t3≈0, t4≈0`，`atan2` 输出浮点噪声或归零，画面在俯拍/仰拍时发生 Yaw/Roll 突跳。
- **影响范围**: 所有俯视/仰视相机运镜与经过天顶/天底的镜头。
- **严重程度**: **MEDIUM (P1)**
- **推荐的最小修复方案**: 当 `Math.abs(t2) > 0.99999f` 时启用万向锁分支：固定 `roll = 0f`，由旋转矩阵第一行/第一列直接求解 `yaw = atan2(-R[2][0], R[0][0])`（按 YXZ 约定核验符号），确保 `eulerToQuat(quatToEuler(q))` 与 `q` 等价且无噪声跳变。
- **建议新增的回归测试**: 在 `CameraOrientationHistoryDependencyTest` 新增 `pitch = ±90°` 往返转换与插值连续性测试，断言采样前后四元数点积 `|dot| > 0.9999f` 且无 Yaw 归零跳变。

---

### `DIR-073-F03`：相机关键帧 Pitch 未限制在 `[-90°, 90°]` 导致精确帧与插值帧发生 180° 翻转跳变
- **文件路径**: `src/main/java/com/director/timeline/model/camera/CameraKeyframe.java`, `src/main/java/com/director/timeline/playback/camera/CameraCurveChannels.java`, `src/main/java/com/director/timeline/playback/camera/TimelineCameraPathManager.java`
- **类名及方法**: `CameraKeyframe.setRotation(float, float, float)` (L146–148), `CameraCurveChannels.write` (L57–71), `TimelineCameraPathManager.toSample` (L464–484)
- **对应代码证据**: `setRotation` 直接赋值未 clamp `pitch`；`toSample(k0)` 与 `STEP` 直接透传原始 `pitch`，而插值路径经 `eulerToQuat -> quatToEuler` 将 `pitch` 限制在 `[-90°, 90°]`。
- **触发条件**: 关键帧 `pitch` 被设为超出 `[-90°, 90°]`（如 `120°`）。
- **最小复现步骤**: 创建 `k0(t=0, pitch=120, yaw=0)`、`k1(t=1, pitch=120, yaw=0)`，比较 `sample(0.0f)` 与 `sample(0.5f)`。
- **预期结果**: `t=0` 与 `t=0.5` 姿态一致。
- **实际结果**: `t=0` 返回 `(pitch=120, yaw=0, roll=0)`，`t=0.5` 返回 `(pitch=60, yaw=180, roll=180)`，产生瞬间翻转。
- **影响范围**: 通过曲线编辑器或脚本写入越界 Pitch 的相机轨道。
- **严重程度**: **LOW–MEDIUM (P1)**
- **推荐的最小修复方案**: 在 `CameraKeyframe.setRotation` 与 `CameraCurveChannels.write(PITCH)` 中校验有限性并将 `pitch` clamp 至 `[-90f, 90f]`（与 Minecraft 视角物理范围一致）。
- **建议新增的回归测试**: `CameraKeyframePitchClampTest` — 验证写入 `±120°` 或 `NaN` 时被合法钳制或拒绝，且 `sample(0f)` 与 `sample(0.5f)` 连续。

---

### `DIR-073-F04`：相机关键帧与路径片段缺少非有限/负时间防护，`TimelineCameraPathManager.sample(NaN)` 误返末帧
- **文件路径**: `src/main/java/com/director/timeline/model/camera/CameraKeyframe.java`, `src/main/java/com/director/timeline/model/camera/path/CameraPathClip.java`, `src/main/java/com/director/timeline/model/camera/path/CustomPathClip.java`, `src/main/java/com/director/timeline/playback/camera/TimelineCameraPathManager.java`
- **类名及方法**: `CameraKeyframe(UUID, String, float)` (L89–92), `CameraPathClip` 构造与 `setStartTime`/`setEndTime`/`offsetTime` (L62–67, L105–122), `CustomPathClip.offsetTime` (L96–114), `TimelineCameraPathManager.sample(float)` (L94–161)
- **对应代码证据**:
  - `TimelineCameraPathManager.java:154-161`: `findNextKeyframeIndex(Float.NaN)` 中所有 `NaN < t` 均为 `false`，返回 `keyframes.size()`，随后 L114–117 静默返回 `keyframes.getLast()`。
  - `CameraKeyframe` 构造函数与 `setPosition`/`setRotation` 未检验 `Float.isFinite`；`CameraPathClip.offsetTime` 允许负 `startTime`，而 `CustomPathClip.offsetKeyframes` 将关键帧 clamp 到 `>= 0`，导致片段与内部关键帧脱节。
- **触发条件**: 传入 `NaN`/`Infinity` 采样时间、构造非法关键帧，或向负方向 `offsetTime` 移动 `CustomPathClip`。
- **最小复现步骤**: 构造含 2 个关键帧的 `TimelineCameraPathManager`，调用 `sample(Float.NaN)`。
- **预期结果**: `sample(NaN)` 应统一清洗为 `0f`（与 `KeyframeSamplingSupport.sanitizeSampleTime` 一致）或返回 `Optional.empty()`；构造/setter 应拒绝非有限值，偏移不得使片段与关键帧时间范围脱节。
- **实际结果**: `sample(NaN)` 返回最后一帧；非法数值可直接污染 `CameraSample`。
- **影响范围**: 相机采样鲁棒性与边界编辑安全性。
- **严重程度**: **MEDIUM (P1)**
- **推荐的最小修复方案**: 在 `TimelineCameraPathManager.sample` 入口使用 `KeyframeSamplingSupport.sanitizeSampleTime(timeSeconds)`；在 `CameraKeyframe` 构造/setter 和 `CameraPathClip` 时间 setter 中增加 `Float.isFinite` 与 `>= 0f` 校验；`CustomPathClip.offsetTime` 统一先钳制 `delta >= -startTime`。
- **建议新增的回归测试**: 针对 `TimelineCameraPathManager.sample(NaN/±Inf/-1f)` 及 `CustomPathClip.offsetTime(-100f)` 的边界回归测试。

---

### `DIR-073-F05`：同时间戳相机关键帧在 Catmull-Rom / Bezier 下污染后续段切线
- **文件路径**: `src/main/java/com/director/timeline/playback/camera/TimelineCameraPathManager.java`
- **类名及方法**: `sampleCatmullRom(int, int, float)` (L197–263), `sampleBezier(int, int, float)` (L270–311), `autoHandle` (L446–460)
- **对应代码证据**: `sampleCatmullRom` 直接取 `keyframes.get(prevIndex - 1)` 作为 `p0`（未检查 `k0.time - p0.time <= 1e-6f`），且均匀 Catmull-Rom 与自动 Bezier 手柄完全忽略 `dt`，导致同时间戳的切前帧以全权重拉扯切后段 `[k1, k2]` 的位置和 SQUAD 旋转。
- **触发条件**: 创作者在 `t = 2.0s` 放置两个不同姿态的关键帧 `k0, k1` 实现硬切，后接 `k2(t = 4.0s)`，段插值为 `CATMULL_ROM` 或 `BEZIER`。
- **最小复现步骤**: 添加 `k0(2.0s, x=0)`, `k1(2.0s, x=100)`, `k2(4.0s, x=100)`，采样 `t = 2.5s`。
- **预期结果**: `k1 -> k2` 均为 `x=100`，`t=2.5s` 应保持 `x=100`。
- **实际结果**: 因 `p0=0` 引入巨大正向切线，`t=2.5s` 处 `x` 大幅超调偏离 `100`。
- **影响范围**: 使用同时间戳关键帧做相机硬切的工程。
- **严重程度**: **MEDIUM (P1)**
- **推荐的最小修复方案**: 在构建 `sampleCatmullRom`/`sampleBezier` 的邻接控制点 `p0`/`p3`（及 SQUAD `qPrev`/`qNext`）时，若相邻关键帧时间差 `<= 1e-6f`（同时间戳切点），将其视为端点/拐点（令 `p0 = p1` 或 `p3 = p2`），阻断跨硬切的切线泄漏。
- **建议新增的回归测试**: 同时间戳硬切 `[k0(2s,0), k1(2s,100), k2(4s,100)]` 在 `CATMULL_ROM` 与 `BEZIER` 下采样 `t∈[2,4]` 恒为 `x=100`。

---

### `DIR-073-F06`：`CameraPathClip` 修改 `startTime` 后 `TimelineTrack.cameraPathClips` 未重新排序
- **文件路径**: `src/main/java/com/director/timeline/model/TimelineTrack.java`, `src/main/java/com/director/timeline/model/camera/path/CameraPathClip.java`
- **类名及方法**: `TimelineTrack.addCameraPathClip` (L558–564), `TimelineTrack.findActivePathClip` (L576–583), `CameraPathClip.setStartTime` (L105–110), `CameraPathClip.offsetTime` (L116–122)
- **对应代码证据**: `addCameraPathClip` 仅在添加时排序一次；`CameraPathClip` 不持有父轨道引用，修改 `startTime` 后列表保持陈旧顺序；`findActivePathClip` 线性返回首个匹配项。
- **触发条件**: 同轨添加 Clip A `[0,5)` 与 Clip B `[5,10)` 后，通过 `setStartTime`/`offsetTime` 将 A 移至 `[6,11)`。
- **最小复现步骤**: 按上述步骤操作，随后调用 `track.findActivePathClip(7.0f)`。
- **预期结果**: 列表按 `startTime` 有序，`[6, 10)` 重叠区返回起始更早的 B（或与重载存档后结果一致）。
- **实际结果**: 内存中返回 A，保存重载后按 `startTime` 排序又变成返回 B，造成运行期与重载后行为不一致。
- **影响范围**: 相机路径片段拖动、重叠解析与持久化一致性。
- **严重程度**: **MEDIUM (P1)**
- **推荐的最小修复方案**: 为 `TimelineTrack` 维护 `cameraPathClips` 的按需排序机制（或在 `findActivePathClip` / `getCameraPathClips` 中确保按 `startTime` 排序，类似 `TimelineTrack.clipOrderDirty` 模式）。
- **建议新增的回归测试**: 移动 `CameraPathClip` 越过另一片段后验证 `getCameraPathClips()` 顺序与 `findActivePathClip` 裁决与重载后一致。

---

### `DIR-073-F07`：相机路径重叠交接上下文采样时刻错误，且零长度路径阻塞重叠检测
- **文件路径**: `src/main/java/com/director/timeline/playback/camera/CameraTrackSampler.java`, `src/main/java/com/director/timeline/model/TimelineTrack.java`
- **类名及方法**: `CameraTrackSampler.resolvePathClipEnterContext` (L632–659), `TimelineTrack.hasCameraPathOverlap` (L624–637)
- **对应代码证据**:
  - `CameraTrackSampler.java:632-659`: 当 Clip A `[0,5)` 与相对路径 Clip B `[3,8)` 重叠时，B 在 `t=5.0` 才接管，但 `resolvePathClipEnterContext(B)` 在 `B.getStartTime() = 3.0` 采样 A 作为入场位置，随后 `B.sample(5.0)` 以 `t_norm=0.4` 立即跳变。
  - `TimelineTrack.java:632`: `end > clipStart && start < clipEnd` 对零长度片段 `[5,5)` 与 `[0,10)` 返回 `true`，而 `isActiveAt` 对 `[5,5)` 恒为 `false`。
- **触发条件**: 同轨存在重叠相机路径片段或零长度路径片段。
- **最小复现步骤**: (1) 添加 Dolly A `[0,5)` 与相对 Dolly B `[3,8)`，采样 `t=4.999f` 与 `t=5.0f`；(2) 添加零长度路径 `[5,5)`，调用 `track.hasCameraPathOverlap(0f, 10f, null)`。
- **预期结果**: (1) 相对路径交接上下文应与实际接管时刻一致；(2) 零长度失效片段不应阻塞拖拽放置。
- **实际结果**: (1) `t=5.0` 发生明显位置跳变；(2) `hasCameraPathOverlap` 返回 `true`。
- **影响范围**: 相机路径重叠编辑与相对路径衔接。
- **严重程度**: **LOW–MEDIUM (P1)**
- **推荐的最小修复方案**: `hasCameraPathOverlap` 跳过 `clipEnd <= clipStart` 的零长度片段；对重叠路径交接记录或明确禁止同轨路径重叠（模型层防重叠）或在交接处使用有效接管时刻。
- **建议新增的回归测试**: 零长度 `CameraPathClip` 不触发 `hasCameraPathOverlap` 回归测试 + 相对路径交接连续性测试。

---

### `DIR-073-F08`：多条演员轨道绑定同一 `actorId` 时，实时预览与相机/关系查询的胜出规则互相冲突
- **文件路径**: `src/main/java/com/director/actor/runtime/ActorRuntimeController.java`
- **类名及方法**: `update(float, List<PlaybackWindow>)` (L391–393), `sampleCameraTarget(UUID, float, boolean)` (L444–470), `sampleRelationTarget` (L703–719)
- **对应代码证据**:
  - L391–393: `for (TrackRuntime rt : runtimes.values()) rt.update(time, windows);` — 按轨道顺序依次写入共享 `PreviewEntity`，**最后一条未静音轨道胜出**；若后轨当前无活跃 Spawn 而前轨活跃，后轨会调用 `handleSpawnLifecycle(disabled)` 直接销毁该演员。
  - L446–468 & L706–717: `sampleCameraTarget` 与 `sampleRelationTarget` 遍历 `timelineSource.getTracks()` 返回**第一条**匹配的未静音轨道。
- **触发条件**: 工程中存在两条未静音 `ACTOR` 轨道绑定了同一个 `actorId`。
- **最小复现步骤**: 为同一 `actorId` 创建 Track1（Spawn `[0,10]` 在 x=0）和 Track2（Spawn `[5,10]` 在 x=10），在 `t=2.0s` 更新 `ActorRuntimeController` 并调用 `sampleCameraTarget(actorId, 2.0f)`。
- **预期结果**: 实时预览、相机跟随与多演员关系应对同一 `actorId` 达成一致的唯一裁决（或拒绝重复绑定）。
- **实际结果**: `t=2.0s` 时相机查询返回 Track1 (`x=0`)，但实时预览被 Track2 销毁不可见；`t=7.0s` 时相机仍看 Track1 (`x=0`) 而实体渲染在 Track2 (`x=10`)。
- **影响范围**: 多轨引用同一演员时的渲染、相机跟随与演员关系。
- **严重程度**: **MEDIUM–HIGH (P1)**
- **推荐的最小修复方案**: 统一同一 `actorId` 的多轨裁决策略（建议在 `ActorRuntimeController` 统一提取 `resolveOwnerTrack(actorId, time)`，或产品层约束一个 `actorId` 同时仅允许一条活跃轨道）。
- **建议新增的回归测试**: 双 `ACTOR` 轨道绑定同 `actorId` 时，验证预览实体、相机跟随目标与关系目标三者坐标及存活状态完全一致。

---

### `DIR-073-F09`：容器 `postAnimationFade` 在 `fadeEnd` 边界存在透明度跳变与状态谓词重叠
- **文件路径**: `src/main/java/com/director/timeline/model/TimelineClip.java`
- **类名及方法**: `isInPostAnimationFade(float)` (L574–578), `isFullyRestored(float)` (L586–588), `computeAlphaAtGlobalTime(float)` (L757–783)
- **对应代码证据**:
  - L577: `isInPostAnimationFade` 使用闭区间 `time >= fadeStart && time <= fadeEnd`。
  - L587: `isFullyRestored` 使用 `time >= getRestoreTime()`（即 `time >= fadeEnd`），两者在 `time == fadeEnd` 同时返回 `true`。
  - L767–774: `globalTime == fadeEnd` 时不满足 `globalTime > fadeEnd`，进入 `globalTime >= fadeStart`，算得 `fadeT = 1.0f`，返回 `finalAlpha * autoFadeOpacity`；下一刻 `globalTime > fadeEnd` 瞬间跳回 `finalAlpha`。
- **触发条件**: 启用 `postAnimationFadeEnabled = true` 且 `autoFadeOpacity < 1.0f`，在 `fadeEnd` 处求值。
- **最小复现步骤**: 创建容器片段开启 `postAnimationFade`（`autoFadeOpacity = 0.35f`），分别调用 `computeAlphaAtGlobalTime(fadeEnd)` 与 `computeAlphaAtGlobalTime(Math.nextUp(fadeEnd))`。
- **预期结果**: `isInPostAnimationFade` 与 `isFullyRestored` 在 `fadeEnd` 处互斥，透明度边界连续无瞬间回弹。
- **实际结果**: `fadeEnd` 返回 `0.35f`，`nextUp(fadeEnd)` 突变为 `1.0f`，且两状态谓词同时为 `true`。
- **影响范围**: 启用动画后淡化的容器片段。
- **严重程度**: **LOW–MEDIUM (P1)**
- **推荐的最小修复方案**: 明确 `postAnimationFade` 语义——将 `isInPostAnimationFade` 改为半开 `[fadeStart, fadeEnd)`，并确认 `fadeEnd` 后应保持 `autoFadeOpacity` 还是淡回 `finalAlpha`（若是渐淡后保持，则 `> fadeEnd` 应返回 `finalAlpha * autoFadeOpacity`；若是到达 `restoreTime` 即恢复，则在 `globalTime >= fadeEnd` 统一返回 `finalAlpha`）。
- **建议新增的回归测试**: 针对 `fadeStart`、中点、`fadeEnd`、`nextUp(fadeEnd)` 的 `computeAlphaAtGlobalTime` 与谓词互斥测试。

---

### `DIR-073-F10`：独立的 `EntityAnimationClip` 被 `EntitySpawnClip.preset` 无条件静默覆盖
- **文件路径**: `src/main/java/com/director/timeline/playback/entity/EntityClipSampler.java`
- **类名及方法**: `sampleAt` / 内部核心采样路径 (L238–252)
- **对应代码证据**:
  - L238: `applyAnimation(result, animationClips, timeSeconds, emitEvents);` 采样独立 `EntityAnimationClip`。
  - L245–252: `if (presetOwner != null && presetOwner.getPreset() != null)` 无条件覆盖 `result.animationId`, `animationLoop`, `animationSpeed`, `animationBlendSettings`, `animationLocalTime`, `animationBlendEnvelope`。
- **触发条件**: 演员的 `EntitySpawnClip` 配置了默认 `preset`，同时轨道上重叠放置了独立的 `EntityAnimationClip`。
- **最小复现步骤**: 创建带 `preset = "walk"` 的 `EntitySpawnClip [0, 10]`，并添加 `EntityAnimationClip("wave") [2, 5]`，采样 `t = 3.0s`。
- **预期结果**: 显式放置的 `EntityAnimationClip("wave")` 应覆盖基础 `Spawn.preset`（或按明确层叠规则混合）。
- **实际结果**: `result.animationId` 仍为 `"walk"`，`"wave"` 被完全丢弃。
- **影响范围**: 使用默认预设的同时在轨道上编排独立动画片段的演员。
- **严重程度**: **MEDIUM (P1)**
- **推荐的最小修复方案**: 先应用 `presetOwner.getPreset()` 作为基础层，再由 `applyAnimation(result, animationClips, ...)` 覆盖（仅在有活跃未静音 `EntityAnimationClip` 时覆盖 `animationId` 等字段）。
- **建议新增的回归测试**: 在 `EntityClipSamplerAnimationTest` 中新增「Spawn 含 `preset` + 叠加 `EntityAnimationClip`」用例，验证覆盖区间内播放独立动画片段、区间外恢复 `preset`。

---

### `DIR-073-F11`：零长度 `EntityTransformClip` 提前返回丢弃自身关键帧，但仍清除 `ActorRouteClip`
- **文件路径**: `src/main/java/com/director/timeline/playback/entity/EntityClipSampler.java`
- **类名及方法**: `applyTransform(EntitySample, List<EntityTransformClip>, float)` (L342–362), `applyTransformClip(EntitySample, EntityTransformClip, float)` (L388–441)
- **对应代码证据**:
  - L393–396: `float clipLength = clip.getLength(); if (clipLength <= 0) { return; }` — 跳过 `from/to` 与 L437 的 `applyRootKeys`。
  - L359: 外层仍执行 `result.routeClip = null;`。
- **触发条件**: 轨道上存在零长度 `EntityTransformClip`（`startTime == endTime`）且采样时间恰好等于 `startTime`。
- **最小复现步骤**: 添加 `ActorRouteClip [0,5]` 与零长度 `EntityTransformClip [2,2]`（含 `toPos` 或关键帧），采样 `t=2.0f`。
- **预期结果**: 零长度变换片段应至少应用其 `toPos`/关键帧，或若视为无效则不应清除已采样的 `routeClip`。
- **实际结果**: 路线被清空且变换未应用，演员在 `t=2.0f` 瞬移回 Spawn 初始点。
- **影响范围**: 零长度 `EntityTransformClip` 瞬时传送/关键帧打点。
- **严重程度**: **LOW–MEDIUM (P2)**
- **推荐的最小修复方案**: `clipLength <= 0` 时应用 `toPos/toRot/toScale` 并继续执行 `applyRootKeys(result, clip.getKeyframes(), time)`。
- **建议新增的回归测试**: 零长度 `EntityTransformClip` 在 `t == startTime` 处的采样断言测试。

---

### `DIR-073-F12`：裁剪 (`trimTimeRange`) 后 `ActorRouteClip (ONCE)` 与多类 `EntityClip` 的 `sourceOffset` 时间映射错误
- **文件路径**: `src/main/java/com/director/timeline/playback/entity/ActorRouteMotion.java`, `src/main/java/com/director/timeline/playback/entity/EntityClipSampler.java`
- **类名及方法**: `ActorRouteMotion.once` (L7–15), `EntityClipSampler.applyActorRoute` (L702–710), `applyTransform` (L361, L398), `sampleAction` (L613), `applyActorPose` (L664), `applyActorRelation` (L754)
- **对应代码证据**:
  - `EntityClipSampler.java:703`: `localTime = active.sourceTime(timeSeconds)`（已加 `sourceOffset`），但 `ActorRouteMotion.once` 除以裁剪后的 `route.getLength()` 而非原始 `route.getSourceLength()`，导致裁剪左端后的 `ONCE` 路线提前到达 `t=1` 并长时间停滞。
  - `EntityTransformClip` / `ActorActionClip` / `ActorPoseClip` / `ActorRelationClip` 直接用 `time - startTime`，完全忽略 `sourceOffset`。
- **触发条件**: 对 `ActorRouteClip (ONCE)` 或上述其他 `EntityClip` 执行左端裁剪（`trimTimeRange` 增大 `startTime` 产生 `sourceOffset > 0`）。
- **最小复现步骤**: 创建 `ActorRouteClip [0, 10]` (`ONCE`)，左裁剪为 `[4, 10]`（`sourceOffset=4, length=6, sourceLength=10`），采样 `t=6.0s`。
- **预期结果**: `t=6.0s` 对应原路线 `6s / 10s = 0.6` 进度。
- **实际结果**: `sourceTime = 6s` 除以裁剪后 `length = 6s`，在 `t=6.0s` 即提前到达终点 `1.0`（剩余 `4s` 静止）。
- **影响范围**: 演员路线与演出片段的左端裁剪编辑。
- **严重程度**: **MEDIUM (P1)**
- **推荐的最小修复方案**: `ActorRouteMotion.once` 分母改为 `route.getSourceLength()`（与 `Spawn.preset` 一致）；其余支持 `trimTimeRange` 的 `EntityClip` 统一明确是否使用 `sourceTime(time)` / `getSourceLength()`。
- **建议新增的回归测试**: 在 `ActorLifecycleAndTrimTest` 中新增左裁剪 `ActorRouteClip(ONCE)` 进度比例断言测试。

---

### `DIR-073-F13`：加载含 `>= 2` 条天气轨道的工程时，`TimelineWeatherController` 未自动激活任何轨道
- **文件路径**: `src/main/java/com/director/timeline/playback/AbstractTrackTimelinePlaybackController.java`
- **类名及方法**: `checkAndAutoActivate()` (L119–128)
- **对应代码证据**:
  - L120: `if (activeTrack != null && !model.getTracks().contains(activeTrack)) { activeTrack = firstTrack; ... }`
  - 当 `trackCount >= 2` 且初始加载 `activeTrack == null` 时，该 `if` 条件为 `false`，`activeTrack` 保持 `null` 且 `enabled` 保持 `false`。对照 `AbstractModelTimelinePlaybackController.java:106-108`（用于 Time/Season/Camera）检查的是 `!isValidTrack(activeTrack)`（含 `null`）。
- **触发条件**: 打开或重载包含 2 条及以上 `WEATHER` 轨道的工程。
- **最小复现步骤**: 向 `TimelineModel` 添加 2 条 `WEATHER` 轨道并初始化 `TimelineWeatherController`，调用 `updateForPlayback(t)`。
- **预期结果**: 自动选中首条有效天气轨道并启用天气采样（与 Time/Season 控制器行为一致）。
- **实际结果**: `activeTrack` 为 `null`，整条工程天气系统失效直到用户手动切换轨道。
- **影响范围**: 多天气轨道工程的预览与导出初始化。
- **严重程度**: **MEDIUM (P1)**
- **推荐的最小修复方案**: 将 `AbstractTrackTimelinePlaybackController.java:120` 条件由 `activeTrack != null && !model.getTracks().contains(activeTrack)` 改为 `activeTrack == null || !model.getTracks().contains(activeTrack)`。
- **建议新增的回归测试**: 在 `WeatherSystemRegressionTest` 新增双 `WEATHER` 轨道初始化自动激活测试。

---

### `DIR-073-F14`：`KeyframeTrack.sample`、`VoxelClip.sample` 与 `TimelineClip.computeAlphaAtGlobalTime` 对 `Float.NaN` 缺乏防护
- **文件路径**: `src/main/java/com/director/actor/animation/asset/KeyframeTrack.java`, `src/main/java/com/director/core/voxel/VoxelClip.java`, `src/main/java/com/director/timeline/model/TimelineClip.java`
- **类名及方法**: `KeyframeTrack.sample(float, T)` (L86–104), `VoxelClip.sample(float)` / `between(...)` (L159–181), `TimelineClip.computeAlphaAtGlobalTime(float)` / `computeAlphaAt(float)` (L716–783)
- **对应代码证据**:
  - `KeyframeTrack.java:88-89`: `NaN <= first` 与 `NaN >= last` 均为 `false`，`amount = (NaN - from) / (to - from) = NaN` 直接传入 `ChannelValueAdapters`（`VECTOR3`/`QUATERNION`/`SCALE` 全部输出 `NaN`，且 `BezierEase.map(NaN)` 反而收敛到 `~0`，行为不一致）。
  - `VoxelClip.java:165, 175-178`: `NaN` 穿透所有比较，算出 `t = NaN` 传入 `Pose.interpolate`。
  - `TimelineClip.java:722, 759`: `localTime = NaN` 穿透 `< 0` 与 `> length` 判断，调用 `new VisibilityKeyframe(NaN, ...)` 抛出 `IllegalArgumentException`。
- **触发条件**: 上游或外部调用方传入 `Float.NaN` 采样时间。
- **最小复现步骤**: 在含至少 1 个关键帧的 `KeyframeTrack` / `VoxelClip` / `TimelineClip(含VisibilityKeyframe)` 上直接传入 `Float.NaN`。
- **预期结果**: 返回安全首帧/默认回退值（与 `KeyframeSamplingSupport.sanitizeSampleTime` 及 `EasingFunction.apply` 一致），不传播 `NaN` 或意外崩溃。
- **实际结果**: 前两者传播 `NaN` 污染变换矩阵，后者抛出 `IllegalArgumentException`。
- **影响范围**: 骨骼动画通道、体素动画与容器可见性采样的健壮性。
- **严重程度**: **LOW–MEDIUM (P2)**
- **推荐的最小修复方案**: 在三个方法入口增加 `if (!Float.isFinite(time))` 守卫（`NaN` 返回首帧/默认值；`±Inf` 夹持至首/末帧）。
- **建议新增的回归测试**: 分别向 `KeyframeTrack.sample`、`VoxelClip.sample`、`TimelineClip.computeAlphaAtGlobalTime` 传入 `NaN`/`±Infinity` 断言返回有限值且不抛异常。

---

## 12. 潜在风险及未验证事项

| 编号 | 风险/事项 | 位置与说明 |
|---|---|---|
| **`DIR-073-R01`** | 相机 `KeyType.HOLD`/`STEP` 覆盖显式 `RotationInterpolation`；`KeyType.CORNER` 在 `sampleLinear`/`sampleBezier` 未约束邻帧；`HandleMode.ALIGNED` 方向互换怪癖 | `TimelineCameraPathManager.java:137-139, 170-172, 293, 690-721`。属曲线编辑高级语义边界，修改需兼顾既有镜头兼容。 |
| **`DIR-073-R02`** | `OrbitPathClip.interpolateOrbitAngle` 部分扫过 `>180°` 被折叠，且 `OrbitPathClip.centerOnActor` 以静态 `orbit.center` 计算半径与起始角 | `OrbitPathClip.java:362-406, 604-629`。角度方向符号语义已被 `OrbitPathClipAngleInterpolationTest` 锁定为有意设计，但 `centerOnActor` 使用静态 `orbit.center` 在角色偏离原点时会产生预期外半径（建议确认后修补）。 |
| **`DIR-073-R03`** | 建造/拆除相位数据源分裂（`ContainerType.DEMOLITION` vs `ClipAnimationConfig.phase == EXIT`）及 `TimelineClip.setTimeRange` 绕过 `MINIMUM_LENGTH` | `TimelineClipBlockController.java:1993, 2379`, `TimelineClip.java:187-200`。正常 UI 流程保持同步，但异常配置或脚本编辑可触发不一致。 |
| **`DIR-073-R04`** | 遗留恢复出现重复容器绑定时，静音/隐藏轨道上的副本会覆盖活跃轨道的可见块映射 | `TimelineClipBlockController.java:1246-1290, 1302-1314`。正常编辑受 `EXCLUSIVE` 约束保护，仅影响 `forceBoundContainerId` 恢复场景。 |
| **`DIR-073-R05`** | `TimelineClip.addKeyframe(ClipKeyframe)` 未按时间戳去重；`LightTimelineClip.sample` 在同时间戳双 `LightKeyframe` 时存在瞬时切换点与出段源不一致 | `TimelineClip.java:358-367`, `LightTimelineClip.java:68-82`。不会产生 `0/0 NaN`，但同时间多键表现依赖列表顺序。 |
| **`DIR-073-R06`** | `TimelineAudioController.samplers` 使用 `HashMap` 迭代触发多轨音效 | `TimelineAudioController.java:46, 147`。不影响最终混音音频内容，但同时刻触发顺序非确定性（可改为 `LinkedHashMap`）。 |
| **`DIR-073-R07`** | `OffscreenVideoRenderer.refreshGlobals` 使用 `client.world.getTime()` 而非时间轴时间 | `OffscreenVideoRenderer.java:69`。附魔光效或依赖原版 `GameTime` 的光影着色器在多次导出间可能存在细微相位差。 |
| **`DIR-073-R08`** | 相机 `FollowPathClip` 目标丢失时瞬移至 `fallback` (`Vec3d.ZERO`)；且预览与导出在相机路径间隙行为不同（释放 vs `ExportCameraCoverage` 保持） | `FollowPathClip.java:132-137`, `CameraTrackSampler.java:725-742`, `ExportCameraCoverage.java:35-62`。间隙差异为 DIR-046-01 有意设计；目标丢失建议考虑保持最后有效位置。 |
| **`DIR-073-R09`** | `isVisible()` 与 `isSolo()` 在各轨道间策略不统一（Audio/Light 全支持；Container 支持 `isVisible` 忽略 `isSolo`；Camera/Actor/Time/Weather/Season 仅支持 `isMuted`）；`EntitySample.lerpFrom` 的 `STEP` 在 `t=0.5` 切换 | `AbstractModelTimelinePlaybackController.java:125-127`, `ActorRuntimeController.java:516`, `EntitySample.java:223`。 |
| **`DIR-073-R10`** | `EntityClipSampler.sampleAt(time, true)`（非窗口路径）首次采样 `eventFrom = -Infinity` 且反向精确命中重触发 | `EntityClipSampler.java:141-145, 308-314`。主播放路径已改用 `PlaybackWindow`，仅直接调用旧接口时暴露。 |
| **`DIR-073-R11`** | 导出中 `WeatherParticleController` 天气粒子与雷声被抑制，且 `PlaybackOrchestrator` 暂停 Seek 时环境同步顺序与导出相反 | `WeatherParticleController.java:51, 67-77`, `WeatherEventController.java:90-93`, `PlaybackOrchestrator.java:397-426`。属预期导出确定性取舍，但若用户期望视频包含自定义天气粒子与雷声，需专项评估。 |
| **`DIR-073-R12`** | 3 项 FFmpeg 真实编解码集成测试在当前环境跳过，及真机视觉回归未在本轮执行 | `FFmpegVideoEncoderIntegrationTest`（3 项跳过）；本轮为纯代码审查，真机专项回归仍需按 Phase 2.7.2-R1 要求保留。 |

---

## 13. 推荐修复方案与优先级

| 优先级 | 缺陷编号 | 核心修复内容 | 预计改动面 |
|---|---|---|---|
| **P0（必须优先修复）** | `DIR-073-F01` | 修复导出音频 `AudioClipKeyframe` 音量自动化丢失（直接从冻结模型计算音量，解除全局 `TimelineAudioService` UUID 依赖） | 极小（`TimelineAudioExporter`） |
| **P1（核心创作正确性）** | `DIR-073-F02`, `DIR-073-F03`, `DIR-073-F05`, `DIR-073-F06` | 相机四元数转欧拉角 `±90°` 万向锁分支、Pitch 合法范围钳制、同时间戳硬切阻断切线泄漏、`cameraPathClips` 修改时间后自动重排 | 小（相机模型与采样器内部） |
| **P1（演员与环境正确性）** | `DIR-073-F08`, `DIR-073-F10`, `DIR-073-F12`, `DIR-073-F13` | 统一多轨同 `actorId` 裁决、修复 `Spawn.preset` 覆盖独立 `EntityAnimationClip`、修复 `ActorRouteClip(ONCE)` 左裁剪分母为 `getSourceLength()`、修复多天气轨初始化激活条件 | 小（演员采样器与天气控制器） |
| **P2（边界加固与健壮性）** | `DIR-073-F04`, `DIR-073-F07`, `DIR-073-F09`, `DIR-073-F11`, `DIR-073-F14` | `NaN`/`Inf` 全链路清洗守卫、零长度 `CameraPathClip`/`EntityTransformClip` 边界修复、`postAnimationFade` `fadeEnd` 连续性与谓词互斥修复 | 小（纯边界防御） |

---

## 14. 实际构建及测试结果

本轮于基准 Commit `2d16f9a6d7e93fe78efe944b26944efd04be93cd` 上独立执行：

```powershell
.\gradlew.bat test build --rerun-tasks
```

- **构建结果**: `BUILD SUCCESSFUL in 1m 1s`（9 actionable tasks: 9 executed）
- **JUnit XML 精确统计**（提取自 `build/test-results/test/TEST-*.xml`，共 464 个 XML 报告文件）：
  - **Total**: `2,835`
  - **Passed**: `2,832`
  - **Failures**: `0`
  - **Errors**: `0`
  - **Skipped**: `3`
- **跳过的 3 项测试明细**:
  1. `com.director.export.video.FFmpegVideoEncoderIntegrationTest#actualH264AacRoundTripPreservesFrameCountPadsAudioAndWritesFaststartMetadata`
  2. `com.director.export.video.FFmpegVideoEncoderIntegrationTest#webmRetainsActualAlphaWhenDecodedWithLibvpx`
  3. `com.director.export.video.FFmpegVideoEncoderIntegrationTest#sixtyFpsOutputKeepsEveryFrameWhenInputArrivesAtFortyFps`

---

## 15. 冻结模块完整性确认

本轮严格遵循 **AUDIT ONLY** 与冻结约束，通过 `git status` 确认**未修改任何生产代码与冻结模块**：
- B.3 渲染管线、`WholeContainerRenderSections`、Sodium 区块提交逻辑、Iris/BSL 兼容层、天气双通道渲染阶段、大型容器渲染交接、导出相机区块流式加载、FFmpeg 编码器、`MusicTrackerMixin`、本地玩家与阴影隐藏、鼠标工具交互、Phase 2.7.1 环境同步机制、Phase 2.7.2 增量求值机制、工程文件格式、UI 布局 — **全部保持零改动**。

---

## 16. 下一阶段实施建议

1. **先评审本报告，再进入 Phase 2.7.3-R1 定点修复**：
   - 第一批（P0 + 高价值 P1）：`F01`（导出音频音量自动化）、`F02/F03/F05/F06`（相机万向锁/Pitch/硬切切线/路径排序）、`F08/F10/F12/F13`（演员多轨裁决/动画覆盖/裁剪映射/多天气轨激活）。
   - 第二批（P2 边界加固）：`F04/F07/F09/F11/F14`，同步补齐第 10 节覆盖矩阵中缺失的边界自动化回归测试。
2. **明确产品决策项（避免盲目改行为）**：
   - `DIR-073-F09`：`postAnimationFade` 到达 `fadeEnd` 后应保持 `autoFadeOpacity` 还是恢复 `finalAlpha`。
   - `DIR-073-R02`：`OrbitPathClip.centerOnActor` 是否应以演员眼部/脚部位置而非静态 `orbit.center` 计算初始半径。
   - `DIR-073-R11`：视频导出是否保持当前「仅保留渲染渐变与闪光、不含自定义天气粒子与雷声」的确定性策略。
3. **待 Phase 2.7.3-R1 修复验收通过后，再进入 Phase 2.8（编辑事务、撤销与重做）**。
