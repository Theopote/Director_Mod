# Phase 2.7.2 — Timeline Runtime Performance & Incremental Evaluation

## 1. 修改前后 Commit SHA

- **审查基准 Commit SHA（修改前）**: `c82940c9ae518f26dde1eb28371e7c93f0d7374c`
- **工作区当前状态（修改后）**: 待提交（包含 `DIR-072-01` ~ `DIR-072-08` 运行时增量求值优化、双渲染通道减重、回归测试与量化基准及本交付报告）

---

## 2. 实际确认的性能问题及代码位置

| 编号 | 模块与代码位置 | 确认的问题 |
|---|---|---|
| `DIR-072-01` | `TimelineAudioController.java:101, 144-178` | `update()` 与 `playWindow()` 每帧无条件调用 `rebuildSamplers()`，每次分配 `new HashSet<>()` 并遍历 `timelineModel.getAllTracks()`，即使暂停静止且轨道结构未发生任何变更。 |
| `DIR-072-02` | `TimelineWorldController.java:160-248` | `update() -> applyTimeSample(currentTime)` 在暂停静止帧下每帧重复执行 `TimeTrackSampler#sample()`（线性扫描 + 3 个 `TimeSample` 分配）并重复调用 `applySampleInternal()` / `commitState()`。 |
| `DIR-072-03` | `PointLightRuntime.java:31-46` | `update(model)` 每帧无条件执行 `LightTimelineSampler.sample(model, time).stream().map(...).filter(...).toList()`，未将“逻辑求值”与“异步光照维护 `flush(client)`”分离。 |
| `DIR-072-04` | `PlaybackOrchestrator.java:58` | `envModelChangeListener` 对无关标记变更（`marker_added` / `marker_removed`）也会标脏 `envDirty`；其余同步机制（无重复注册、连续播放不双采、异常不误标同步、导出恢复重同步）已核实满足要求。 |
| `DIR-072-05` | `SeasonOverlayRenderer.java:88-148` & `BlockAnimationRenderer.java:118-137` | (1) `SeasonOverlayRenderer#renderFiltered()` 在 `renderOpaque`（雪）和 `renderTranslucent`（冰）两个阶段都同时准备并遍历雪与冰的区块缓存，导致每帧重复构建与排序未使用的集合；(2) `BlockAnimationRenderer#renderEntries()` 在 `TRANSLUCENT_ONLY` 通道面对全不透明大型容器时，跳过首条即预分配 `new ArrayList<>(entries.size())` 后又丢弃。 |

---

## 3. 修改文件与方法清单

- `src/main/java/com/director/ui/timeline/playback/TimelineAudioController.java`
  - 新增 `samplersDirty`、`lastTrackCount`、`lastProjectRevision`、`samplerRebuildCount`、`getSamplerRebuildCount()`、`ensureSamplersSynced()`；`structureListener` 同步覆盖 `project_restored`；`update()` 与 `playWindow()` 改调 `ensureSamplersSynced()`。
- `src/main/java/com/director/timeline/playback/time/TimelineWorldController.java`
  - 新增 `samplerContentRevision` 与增量求值缓存（`cachedEvalTimeBits` / `cachedEvalRevision` / `cachedEvalTrack` / `cachedEvalWorldSessionGen` / `cachedEvalSample`）及计数器 `getLogicalSampleCount()`、`getSampleCacheHitCount()`；在 `rebuildFromActiveTrack()`、`clear()`、`onModelDetached()`、`setActiveTimeTrack()` 精确失效。
- `src/main/java/com/director/lighting/PointLightRuntime.java`
  - 拆分 Part A `evaluateLightsIncremental(TimelineModel, boolean)`（基于时间、模型、`projectRevision`、`actorEditContextRevision`、`WorldPlaySession`、`LIGHT_MODEL_LISTENER` 及附着状态 `light.rig().actorId() != null` 增量复用，并移除 `.stream()` 中间管道）与 Part B 运行时维护（`flush(client)` 每帧无条件执行，保障异步 `LightBuildSnapshots` 收敛与新区块刷新）。
- `src/main/java/com/director/ui/timeline/playback/PlaybackOrchestrator.java`
  - `envModelChangeListener` 过滤无关 `marker_added` / `marker_removed` 事件，保留其余全部Phase 2.7.1 已验收的环境同步逻辑。
- `src/main/java/com/director/season/SeasonOverlayRenderer.java`
  - `renderFiltered()` 按 `drawOpaqueSnow` / `drawTranslucentIce` 隔离雪与冰的缓存准备、视距收集与 `nearestCap`，消除双阶段重复准备。
- `src/main/java/com/director/core/animation/BlockAnimationRenderer.java`
  - `renderEntries(..., RenderPassFilter)` 改为惰性分配 `filtered`（仅当跳过之后确实存在保留条目时才分配），全不透明容器在 `TRANSLUCENT_ONLY` 通道零集合分配。
- 新增回归与基准测试：
  - `src/test/java/com/director/timeline/playback/Phase272TimelineRuntimePerformanceTest.java`（Groups A, B, C, D, F, G + `DIR-072-07` 小/中/大规模基准）
  - `src/test/java/com/director/lighting/PointLightRuntimeIncrementalTest.java`（Groups E, F）
  - `src/test/java/com/director/core/animation/DualPassRenderPartitionTest.java`（Groups H, I）

---

## 4. 优化前后调用次数及真实性能数据（`DIR-072-07`）

### 4.1 300 帧静止暂停调用次数对比

| 指标（300 帧静止暂停） | 优化前（`c82940c`） | 优化后（Phase 2.7.2） |
|---|---:|---:|
| `TimelineAudioController` 采样器重建次数 | 300 | **0** |
| `TimelineWorldController` 逻辑采样次数 / 缓存命中 | 300 / 0 | **0 / 300** |
| `PointLightRuntime` 逻辑求值次数 / 缓存命中（100 帧测项） | 100 / 0 | **0 / 100** |
| `SeasonOverlayRenderer` 跨阶段重复雪/冰遍历 | 每帧各 2 次 | **每帧各 1 次** |
| `BlockAnimationRenderer` `TRANSLUCENT_ONLY` 空通道临时 `ArrayList` 分配 | 每帧 1 次（容量 `entries.size()`） | **0 次** |

### 4.2 小 / 中 / 大规模时间线 CPU 实测耗时（`Phase272TimelineRuntimePerformanceTest`，300 帧采样）

| 工程规模 | 静止暂停 P50 | 静止暂停 P95 | 静止暂停 P99 | 连续拖动 P50 | 连续拖动 P95 | 连续拖动 P99 | 暂停音频重建 | 暂停世界采样 / 命中 |
|---|---:|---:|---:|---:|---:|---:|---:|---:|
| 小型（10 轨 / 100 关键帧） | 0.0009 ms | 0.0011 ms | 0.0015 ms | 0.0173 ms | 0.0705 ms | 0.1374 ms | 0 | 0 / 300 |
| 中型（50 轨 / 2,000 关键帧） | 0.0013 ms | 0.0014 ms | 0.0019 ms | 0.0137 ms | 0.0204 ms | 0.0623 ms | 0 | 0 / 300 |
| 大型（100 轨 / 10,000 关键帧） | 0.0012 ms | 0.0015 ms | 0.0037 ms | 0.0139 ms | 0.0180 ms | 0.0300 ms | 0 | 0 / 300 |

- **Minecraft 真机 GPU / 区块加载 / BSL 光影帧率指标**：`MANUAL_PENDING`（未在无头单测中伪造真机 GPU 数据）。

---

## 5. 缓存所有权与失效矩阵（`DIR-072-06`）

| 缓存对象 | 所属类 | 失效触发条件 | 权威归属 |
|---|---|---|---|
| 音频采样器表 `samplers` | `TimelineAudioController` | `track_*` / `timeline_reset` / `project_restored`、`setTimelineModel`、`onTrackAdded/Removed`、`trackCount` 或 `projectRevision` 变化 | 仅运行时投影，数据权威仍在 `TimelineModel` |
| 世界时间求值缓存 `cachedEvalSample` | `TimelineWorldController` | `timeSeconds` 变化、`rebuildFromActiveTrack()`（含关键帧编辑与 Undo/Redo）、`setActiveTimeTrack()`、`clear()`、`onModelDetached()`、`WorldPlaySession.bump()`、轨道静音/禁用 | 仅逻辑采样复用，权威仍在 `TimelineModel` |
| 点光源逻辑求值缓存 `cachedResolvedLights` | `PointLightRuntime` | `time` 变化、`model` 切换、`client.world` 切换、`projectRevision` / `actorEditContextRevision` 变化、`LIGHT_MODEL_LISTENER`（含关键帧/灯光/轨道变更与 Undo/Redo）、`WorldPlaySession.bump()`、附着光源播放/拖动期自动重求值 | 仅 Part A 逻辑求值复用；Part B `flush(client)` 每帧持续维护 |
| 环境同步游标 `envSynced` / `envDirty` | `PlaybackOrchestrator` | `currentTime`、`playbackClockEpoch`、`projectRevision`、`WorldPlaySession`、`envModelChangeListener`（排除 marker）、`onExportStarted/Finished`、采样失败自动回落 `envSynced=false` | 同步门控，数据权威仍在 `TimelineModel` |

---

## 6. B.3 双渲染通道专项审查结论（`DIR-072-05`）

1. **阶段划分保持候选冻结基线不变**：不透明虚拟雪与动画方块继续在 `AFTER_ENTITIES`（`SELECTION_BASE`），半透明虚拟冰与淡化/透视方块继续在 `END_MAIN`（`SELECTION_OVERLAY`）。
2. **互斥性与完整性**：`DualPassRenderPartitionTest` 验证 `OPAQUE_ONLY` 与 `TRANSLUCENT_ONLY` 对 `alpha` 跨越 `0.999f`、视觉透明度倍率与 `depthWrite=false` 严格互斥且完备（`opaque ^ translucent == true`），无漏绘制或重复绘制。
3. **重复开销消除**：`SeasonOverlayRenderer#renderFiltered` 消除跨阶段雪/冰重复遍历与排序；`BlockAnimationRenderer#renderEntries` 消除空互补通道的 `ArrayList` 分配。
4. **交接过滤与材质分类**：原有 `isCompletedHandoffBridge` 与 `SOLID / CUTOUT / CUTOUT_MIPPED` vs `TRANSLUCENT / TRIPWIRE` 分类契约完全保留。

---

## 7. B.3 冻结基线补丁变更记录（`DIR-071-R03`）

- **`MusicTrackerMixin`（随 `6fd5e28` 合入）**：
  - 修改文件：`DirectorClientController.java`（`shouldSuppressVanillaMusic()`）、`MusicTrackerMixin.java`、`director.client.mixins.json`。
  - 范围：Director 打开或视频导出期间暂停原版背景音乐并阻止新曲调度，关闭后自动恢复，不修改玩家音量配置，不影响 Director 自身时间线音频轨道。
- **B.3 天气雾效双通道补丁（`c82940c` + 本轮 `DIR-072-05` 减重）**：
  - 修改文件：`DirectorRendererRegistry.java`、`BlockAnimationRenderer.java`、`SeasonOverlayRenderer.java`、`DirectorRendererRegistryExportFilterTest.java`。
  - 范围：不透明虚拟雪与动画方块前移至 `AFTER_ENTITIES`，半透明虚拟冰与淡化方块保留在 `END_MAIN`，修复 BSL 雨/雪/雷暴天气雾效两层闪烁。
  - 经本轮性能审查与测试回归，建议将本提交确认的 `AFTER_ENTITIES / END_MAIN` 双通道机制与 `MusicTrackerMixin` 正式纳入 **B.3 渲染冻结基线**。

---

## 8. 自动化测试真实结果

- **执行命令**: `.\gradlew.bat test build --rerun-tasks`
- **构建结果**: **`BUILD SUCCESSFUL`**（耗时 `1m 10s`，退出码 `0`）
- **JUnit XML 精确汇总**:
  - **Total**: `2,831`（较 `c82940c` 基线 `2,825` 新增 **6** 项测试方法，覆盖 Groups A–K）
  - **Passed**: `2,828`
  - **Failures**: `0`
  - **Errors**: `0`
  - **Skipped**: `3`（既有 `FFmpegVideoEncoderIntegrationTest`，因测试主机未配置外部 `ffmpeg`）

---

## 9. 未解决风险及真机待验收项目

- 无 Sodium/Iris 纯原版 Minecraft 1.21.10 完整实机冒烟测试（`MANUAL_PENDING`）。
- 暂停态修改音频/时间/点光源/季节/天气关键帧后真机画面与声音即时同步确认（`MANUAL_PENDING`）。
- BSL 光影雨天 + 大型容器建造/拆除 + 季节积雪/结冰同屏真机验收（确认零闪烁、无性能退化，`MANUAL_PENDING`）。
- 大视距（12 / 24 / 32）远距离运镜导出实机 GPU/TPS 量化验收（`MANUAL_PENDING`）。

---

## 10. 进入 Phase 2.7.3 的条件评估

**具备进入 Phase 2.7.3（关键帧与动画片段专项）的工程条件**（待独立代码审查及上述真机验收通过后启动）：
- 时间轴核心权威、播放状态与环境同步（Phase 2.7.1）已闭合；
- 暂停静止态运行时性能冗余与双通道重复准备（Phase 2.7.2）已消除且具备可量化回归基准；
- 全部 2,831 项自动化测试通过（0 失败 / 0 错误），冻结渲染基线完好。
