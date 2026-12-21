# Phase 2.7.0 — Render Baseline Freeze & Timeline Core Audit

## 1. 审查基准 Commit SHA 与自动化基线

- **Repository**: `https://github.com/Theopote/Director_Mod`
- **Audit Baseline Commit SHA**: `3570a18c023b08dcfe2d2525019a9a5ff56b32ec`
- **Production Code Changes in Phase 2.7.0**: **0**（纯架构审查阶段，仅新增本审查文档）
- **Full Verification Command**: `.\gradlew.bat test build --rerun-tasks`
- **Result**: `BUILD SUCCESSFUL`（耗时 1m 5s，退出码 `0`）
  - **Total**: `2,817`
  - **Passed**: `2,814`
  - **Failures**: `0`
  - **Errors**: `0`
  - **Skipped**: `3`（既有 `FFmpegVideoEncoderIntegrationTest`，因测试主机未将外部 `ffmpeg` 放入 `PATH` 而跳过）

---

## 2. 上一阶段（B.3-H）收尾核查

| # | 核查事项 | 结论 | 代码证据与说明 |
|---|---|---|---|
| B3H-1 | 视频捕获是否只排除了 `QUEUED`，未明确处理 `REQUESTED`/`FAILED`/`RELEASED` | `CONFIRMED` (`DIR-070-F01`) | `VideoRenderPipeline.java:353-355` 仅判断 `chunkStreamer.getRequestState() == RequestState.QUEUED`；未覆盖 `REQUESTED` 与 `FAILED`。 |
| B3H-2 | 相机区块请求失败时，是否可能因客户端已有区块而提前进入捕获 | `CONFIRMED` (`DIR-070-F01`) | 当 `requestState == FAILED` 时 `chunkStreamQueued` 为 `false`，若客户端当前恰好满足 `missing == 0`（如短距移动或旧区块尚未卸载），将提前通过就绪判定。 |
| B3H-3 | `APPLIED` 是否对应当前相机位置及当前请求 generation | `VERIFIED_NO_ISSUE` | `ExportCameraChunkStreamer.java:255, 302`：`updateForCamera` 在入队前先置 `REQUESTED -> QUEUED` 并递增 `latestRequestGen`；`applyCameraChunkOnServer` 仅当 `sessionId == activeSessionId && reqGen == latestRequestGen` 时才置 `APPLIED`。 |
| B3H-4 | 两次稳定检查是否真正代表不同的有效渲染阶段 | `VERIFIED_NO_ISSUE` | `VideoRenderPipeline#onRenderWorldTail`（及高级通道 `onGeometryRendered`）在每次 `GameRenderer.renderWorld` 帧内仅调用一次 `awaitScene`，故 `ExportSceneReadiness` 连续 2 次通过必然跨越 2 个独立渲染帧。 |
| B3H-5 | 旧票据释放失败、观察范围部分更新失败时是否存在资源残留 | `VERIFIED_NO_ISSUE` | `ExportCameraChunkStreamer.java:267-301`：`streamWatchFilter` 异常时立即回滚新加票据并恢复旧属主状态；旧票据 `removeTicket` 仅在旧世界已卸载时容错忽略。 |
| B3H-6 | `ServerChunkLoadingManagerMixin` 是否严格限制在有效导出会话 | `VERIFIED_NO_ISSUE` | `ServerChunkLoadingManagerMixin.java:43-44` 通过 `resolveActiveWatchOverride(this.world, player.getUuid())` 校验 `activeSessionId != 0 && ownedResourceSessionId == activeSessionId && world == activeWorld && playerId.equals(activePlayerId)`；会话释放后立即恢复原版。 |
| B3H-7 | 不安装 Sodium/Iris 时，所有可选依赖及 Mixin 是否安全加载 | `VERIFIED_NO_ISSUE` (`MANUAL_PENDING` 真机冒烟) | `DirectorMixinPlugin.java:56-60` 将 `com.director.mixin.sodium.*` 门控在 `FabricLoader.isModLoaded("sodium")`；Iris 无 Mixin，全部通过 `IrisTerrainCompat` 反射安全降级。无 Sodium/Iris 实机冒烟测试保留为 `MANUAL_PENDING`。 |

---

## 3. 实际时间轴架构图（`DIR-070-01`）

```mermaid
flowchart TD
    subgraph Preview["预览路径（GameRendererMixin.renderWorld HEAD）"]
        GRH["GameRendererMixin.director$onRenderWorldHead"]
        RTC["RenderTickCounter.getDynamicDeltaTicks() / 20f\n(回退: System.nanoTime)"]
        UIB["UIPlaybackBridge\n(有界补帧债 <=0.5s, 单步 <=0.1s)"]
        PO["PlaybackOrchestrator.tick(delta)"]
        ADV["advanceTime() [仅 playing=true]\n-> model.advancePlaybackTimePrecise()\n-> sampleEnvironment(Season/Weather)"]
        DRV["driveSubsystems()\nBlock -> Camera -> WorldTime -> Audio -> Actor -> PointLight -> WeatherEvents"]
    end

    subgraph EditorSeek["编辑器跳转 / 拖动路径"]
        PC["PlaybackCommandsImpl\nseek() / stop() / goToStart() / goToEnd()"]
        UIH["TimelineInteractionHandler /\nTimelinePlayheadMarkerController"]
    end

    subgraph Export["视频导出路径（VideoExportTask 后台线程 + renderWorld HEAD/TAIL）"]
        EFS["ExportFrameSequence.render()\nt = (float)(start + index / (double)fps)"]
        VRP["VideoRenderPipeline.prepareExportFrame()"]
        TPS["TimelinePlaybackSampler\nbindPlayheadOrThrow() -> applyCamera() -> driveWorldAtBoundPlayhead()"]
        DFW["driveFullWorldSample()\nSeason -> Weather -> WorldTime -> Actor -> WeatherEvents -> PointLight -> Block"]
    end

    TM[("TimelineModel\n唯一时间权威: double currentTime\nplaying / scrubbing / loop / speed / in / out\nplaybackClockEpoch / playbackStateRevision / audioSeekRevision")]

    GRH --> RTC --> UIB --> PO
    PO --> ADV --> TM
    PO --> DRV
    PC --> TM
    UIH --> TM
    EFS --> VRP --> TPS --> TM
    TPS --> DFW
    TM -.读取 getCurrentTime().-> DRV
    TM -.读取 getCurrentTime().-> DFW
```

---

## 4. 时间来源及所有权矩阵（`DIR-070-01`）

| 时间来源 | 定义位置 | 写入者 | 读取者 | 更新频率 | 单位 | 所属线程 | 是否权威 | 竞争风险 |
|---|---|---|---|---|---|---|---|---|
| `TimelineModel.currentTime` (`double`) | `TimelineModel.java:54` | `PlaybackOrchestrator` (`advancePlaybackTimePrecise`), `TimelinePlaybackSampler`, `PlaybackCommandsImpl`, `TimelinePanel`, `VideoExportPlaybackState`, `PlayerCameraRecorder` | 所有采样器/控制器、UI 播放头 | 播放每渲染帧 / Seek / 导出每帧 | 秒 (`double`, 采样视图 `float`) | 客户端渲染线程 | **是（唯一时间权威）** | 低（导出期间 `ExportTimelineSnapshot` 冻结并挂起预览） |
| `RenderTickCounter` (`getDynamicDeltaTicks`) | MC 原版，读取于 `UIPlaybackBridge.java:248` | MC 客户端主循环 | `UIPlaybackBridge.resolveFrameDelta` | 每渲染帧 | Tick (`÷20f` 转秒) | 客户端渲染线程 | 否（仅预览增量源） | 无（导出时 `UIPlaybackBridge` 短路清债） |
| `UIPlaybackBridge.monoBaselineNanos` | `UIPlaybackBridge.java:35, 281` | `System.nanoTime()`（仅 `RenderTickCounter` 无效/缺失时） | `UIPlaybackBridge.readMonotonicDeltaSeconds` | 降级路径每帧 | 纳秒 -> 秒 | 客户端渲染线程 | 否（回退增量源） | 无 |
| `UIPlaybackBridge.playbackDebtSeconds` | `UIPlaybackBridge.java:34` | `UIPlaybackBridge.drivePreviewFrame` | `UIPlaybackBridge` | 播放每渲染帧 | 秒 (`<=0.5s`) | 客户端渲染线程 | 否（预览补帧债） | 无（seek/pause/speed/range 变动时随 `clockEpoch` 清零） |
| `ExportFrameSequence` 固定帧时钟 | `ExportFrameSequence.java:13` | `start + index / (double) fps` | `VideoExportTask` -> `VideoRenderPipeline` -> `TimelinePlaybackSampler` | 每导出帧 | 秒 (`double -> float`) | 导出工作线程生成，客户端线程写入 `TimelineModel` | 是（导出期驱动源，写入冻结快照 `TimelineModel`） | 无（导出期间预览冻结） |
| `TimelineWeatherController.sampledTime` | `TimelineWeatherController.java:24` | `sampleAt()`（仅 `updateForPlayback` / `previewAt`） | `tickEvents()` -> `WeatherEventController.tick()` | 仅环境采样时 | 秒 (`float`) | 客户端线程（`synchronized`） | 否（缓存副本） | **有（`CONFIRMED`: `DIR-070-F02` / `F04`）**：暂停下 `stop()`/`goToStart()`/`goToEnd()` 不刷新 `sampledTime` |
| `WeatherEventController.lastTimelineTime` | `WeatherEventController.java:77` | `WeatherEventController.tick()` | `WeatherEventController.tick()`（仅用于预览闪电区间 `[prev, cur]`） | 每渲染帧 | 秒 (`float`) | 客户端线程 | 否（事件游标） | 无（导出期禁用预览闪电粒子/声音，闪白亮度 `effects.flash(time)` 纯确定性） |
| `ActorRuntimeController.lastUpdateTime` | `ActorRuntimeController.java:149` | `ActorRuntimeController.update()` | 仅增量快照比较与事件窗口 | 每渲染帧 | 秒 (`float`) | 客户端线程 | 否（脏检查快照） | 无（`ActorTrackSampleCache` 与 `EntityClipSampler` 均按 `time` 确定性采样） |
| `TimelineSeasonController.lastRerenderTimestamp` | `TimelineSeasonController.java:26` | `System.currentTimeMillis()`（仅用于 100ms 区块重渲染节流） | `flushRerender()` | 节流检查时 | 毫秒 (`long`) | 客户端线程 | 否（渲染节流时钟） | 无（导出期强制 `force=true` 绕过节流） |
| `TimelineModel.lastSaveTime` | `TimelineModel.java:145` | `System.currentTimeMillis()`（1s 落盘节流） | `markDirty()` | 编辑变更时 | 毫秒 (`long`) | 客户端线程 | 否（IO 节流） | 无（导出快照 `suppressPersistenceWrites=true`） |

---

## 5. 播放状态转换矩阵（`DIR-070-02`）

当前真实实现由 `TimelineModel` 的两个互斥布尔标志（`playing`, `scrubbing`）与 `VideoExportManager.exporting`（`AtomicBoolean`）共同构成，未引入独立状态机框架（符合简单性原则）：

| 当前状态 | 触发事件 | 目标状态 | 关键副作用与核查结论 |
|---|---|---|---|
| `PAUSED` (`playing=F, scrubbing=F`) | `play()` / `togglePlay()` | `PLAYING` | 若游标超出 `[in, out]`，`PlaybackCommandsImpl#play` 先置 `in`；`playbackStateRevision++`；`TimelineCameraController#startPlayback()`；清补帧债。 |
| `PLAYING` (`playing=T, scrubbing=F`) | `play()`（重复播放） | `PLAYING` | `wasPlaying == playing`，幂等无副作用（`VERIFIED_NO_ISSUE`）。 |
| `PLAYING` | `pause()` | `PAUSED` | `playing=F`，`playbackStateRevision++`，`TimelineCameraController#stopPlayback()`，清补帧债。 |
| `PAUSED` | `stop()`（重复停止） | `PAUSED` @ `rangeStart` | `playing=F` + `setCurrentTime(rangeStart)`；**但 `stop()` 未触发 Season/Weather 重采样（`CONFIRMED`: `DIR-070-F02`）**。 |
| `PLAYING` | `setScrubbing(true)` | `SCRUBBING` | 自动置 `playing=F`（严格互斥），`playbackClockEpoch++`，`playbackStateRevision++`，`onPlaybackStopped()`。 |
| `SCRUBBING` | `setScrubbing(false)` | `PAUSED` | `playbackClockEpoch++`，`TimelineCameraController#endScrubbing(t)`。 |
| `PLAYING` | `advanceTime()` 抵达 `rangeEnd`（`loop=F`） | `PAUSED` @ `rangeEnd` | 发射尾段 `PlaybackWindow`，`advancePlaybackTimePrecise(rangeEnd)`，`setPlaying(false)`，清债，采样环境。 |
| `PLAYING` | `advanceTime()` 抵达 `rangeEnd`（`loop=T`） | `PLAYING` @ `rangeStart + rem` | 上限 `MAX_LOOP_WRAPS_PER_TICK=64`，超限自动降级停止防止循环风暴；退化区间（`<1e-3s`）强制停止（`VERIFIED_NO_ISSUE`）。 |
| 任意预览态 | `VideoExportManager#start()` | `EXPORTING` | `VideoExportPlaybackState.capture & suspend` 挂起预览，安装 `ExportTimelineSnapshot`，锁定 `SeasonBackend` 与 `ExportCameraChunkStreamer` 会话，`UIPlaybackBridge` 短路。 |
| `EXPORTING` | 导出完成 / 取消 / 异常 | 恢复导出前状态 | `finally` 恢复冻结快照、相机、`VideoExportPlaybackState`、`PlaybackOrchestrator#onExportFinished()`、`RenderOverrideSnapshots.resyncAfterVideoExport()`、释放区块会话/HUD锁/季节锁。 |
| 任意状态 | 工程重载 / 切档 (`resetInMemoryToDefaults`) | `PAUSED` @ `0.0` | `playing=F, scrubbing=F, currentTime=0.0`，`projectRevision++`，`playbackLifecycle.onTimelineMemoryReset()`；`DirectorClient` 取消在途导出并释放区块会话。 |

---

## 6. 确定性场景重建与预览/导出调用链（`DIR-070-03` & `DIR-070-04`）

### 6.1 预览 vs 导出调用链对比

- **预览路径（`GameRendererMixin.renderWorld` HEAD）**：
  `UIPlaybackBridge.tickFromRenderWorldHead(tickCounter)` -> `PlaybackOrchestrator.tick(step)` ->
  1. 若 `playing == true`：`advanceTime()` -> `model.advancePlaybackTimePrecise()` -> `sampleEnvironment()`（`TimelineSeasonController.onTimelineTick` + `TimelineWeatherController.updateForPlayback`）
  2. `driveSubsystems()`：`TimelineClipBlockController` -> `TimelineCameraController` -> `TimelineWorldController` -> `TimelineAudioController` -> `ActorRuntimeController` -> `PointLightRuntime` -> `WeatherRenderer` -> `TimelineWeatherController.tickEvents`
- **导出路径（`VideoExportTask` -> `VideoRenderPipeline`）**：
  `ExportFrameSequence.render(start, count, fps)` -> `VideoRenderPipeline.onRenderWorldHead` -> `prepareExportFrame(t, settings)`：
  1. 打开 `TimelineSamplingContext.EXPORT`
  2. `TimelinePlaybackSampler.bindPlayheadOrThrow(t)`（写入冻结快照 `TimelineModel` 并取 clamp 后有效时间）
  3. `applyCamera(effectiveTime, settings)` -> `ExportCameraChunkStreamer.updateForCamera(...)`
  4. `TimelinePlaybackSampler.driveWorldAtBoundPlayhead()` -> `driveFullWorldSample()`：`TimelineSeasonController`（+ 虚拟冰预算步进） -> `TimelineWeatherController.updateForPlayback` -> `TimelineWorldController` -> `ActorRuntimeController`（+ `markActorsSyncedToCurrentIce`） -> `WeatherRenderer` -> `TimelineWeatherController.tickEvents` -> `PointLightRuntime` -> `TimelineClipBlockController`

### 6.2 场景到达路径一致性对照矩阵（`DIR-070-03`）

| 场景子系统 | 正向播放到 `t` | `seek(t)` | `stop()`/`goToStart()`/`goToEnd()` | 反向/重复跳转 | 视频导出 `@ t` | 状态 |
|---|---|---|---|---|---|---|
| 相机位置与旋转 | 确定性（`CameraTrackSampler`） | 确定性 | 确定性（下一帧 `driveSubsystems`） | 确定性（`CameraPathSeekDeterminismTest` 覆盖） | 确定性 | `VERIFIED_NO_ISSUE` |
| 容器建造/拆除 & 方块可见性 | 确定性 | 确定性 | 确定性（`needsClipBlockUpdate` 响应） | 确定性（`PlaybackSeekReplayContinuityTest` 覆盖） | 确定性（导出前 `awaitScene` 等待交接） | `VERIFIED_NO_ISSUE` |
| 演员实体姿态/路径 | 确定性 | 确定性 | 确定性 | 确定性 | 确定性（冰面同步后采样） | `VERIFIED_NO_ISSUE` |
| 世界时间 / 太阳角 | 确定性 | 确定性 | 确定性 | 确定性 | 确定性 | `VERIFIED_NO_ISSUE` |
| 点光源 | 确定性 | 确定性 | 确定性 | 确定性 | 确定性（`PointLightRuntime.awaitTerrain`） | `VERIFIED_NO_ISSUE` |
| **季节（色调/积雪/结冰）** | `advanceTime -> onTimelineTick` | `seek -> onTimelineTick` | **未重新采样（残留旧时间）** | `seek` 正常；`stop`/`goToStart` 残留 | `driveFullWorldSample -> onTimelineTick` | **`CONFIRMED` (`DIR-070-F02`)** |
| **天气（雨雪/云/闪白）** | `advanceTime -> updateForPlayback` | `seek -> previewAt` | **未重新采样（残留旧时间）** | `seek` 正常；`stop`/`goToStart` 残留 | `driveFullWorldSample -> updateForPlayback` | **`CONFIRMED` (`DIR-070-F02` / `F04`)** |

### 6.3 多帧率导出一致性（`DIR-070-04`）

- `VideoExportSettings.frameCount(start, end, fps)` 使用 `double exactFrames = ((double) end - start) * fps`，对 `<= 1e-5` 浮点边界贴齐取整，其余 `Math.ceil`，保证 24 / 25 / 30 / 50 / 60 FPS 下 `10s` 动画严格产出 `240 / 250 / 300 / 500 / 600` 帧。
- `ExportFrameSequence.render` 采用 `(float)(start + index / (double) fps)`（非累加 `t += dt`），消除长时间导出的浮点漂移，且动画持续时间严格与 FPS 无关（`VERIFIED_NO_ISSUE`）。
- 导出模式始终共用相同的 `TimelineTrack` / `KeyframeSamplingSupport` / 各类 `*TrackSampler`，未复制另一套插值实现。

---

## 7. 异步任务归属与跳转隔离矩阵（`DIR-070-05`）

| 异步/延迟任务 | 创建位置 | 运行线程 | 提交目标 | 工程/世界/会话隔离机制 | 取消/过期丢弃机制 | 审查结论 |
|---|---|---|---|---|---|---|
| 导出相机区块流式加载/释放 | `ExportCameraChunkStreamer.java:220, 344` | 集成服务端线程 | `ServerWorld` / `ServerPlayerEntity` | `exportSessionId` + `requestGen` + `WorldPlaySession` + `server`/`playerId` | 过期任务直接返回；旧会话释放不触碰新会话 | `VERIFIED_NO_ISSUE` |
| 季节区块颜色重渲染 | `TimelineSeasonController.java:332` | 客户端渲染线程 | `ClientWorld` / `WorldRenderer` | 绑定 `ClientWorld` + `WorldRenderer` + `WorldPlaySession` + 3 代 generation | 过期任务丢弃，不清除新请求 | `VERIFIED_NO_ISSUE` |
| 虚拟冰层区块重建调度 | `WaterFreezeManager.java:160` | 客户端渲染线程 | `WorldRenderer` | 校验 `client.world == targetWorld` | 仅触发无害区块刷新，跨世界丢弃 | `VERIFIED_NO_ISSUE` |
| LEGACY 积雪服务端恢复 | `SeasonSnowManager.java:1415` | 集成服务端线程 | `ServerWorld` | `sessionGeneration` + 仅 LEGACY 模式使用 | 非默认后端（默认 `VIRTUAL`） | `VERIFIED_NO_ISSUE` |
| 容器真实方块后台写入 | `ContainerVisibilityService.java:322` | 集成服务端线程 | `ServerWorld` | `submittedTargets` 目标签名 + 校验让路 | 新目标覆盖旧队列，按 tick 预算推进 | `VERIFIED_NO_ISSUE` |
| 点光源区块快照构建 | `LightBuildSnapshots.java:61` | ForkJoin 异步 | 客户端光影快照 | 不可变快照 + `activeJobs` 计数 + `world` 切换重置 | 导出期 `PointLightRuntime.awaitTerrain()` 等待 `activeJobs == 0` | `VERIFIED_NO_ISSUE` |
| 视频导出主任务 & 编码看门狗 | `VideoExportManager.java:196`, `ExportIoWatchdog.java:8` | `Director-VideoExport` / Watchdog | 离屏抓帧 & FFmpeg/PNG | `exporting` 互斥 + `cancelRequested` + `DirectorClient` 断线取消 | `checkCanceled()` 立即中止，全路径 `finally` 清理 | `VERIFIED_NO_ISSUE` |
| 选区网格/工具异步任务 | `SelectionRenderer`, `MagicWandTool`, `LassoSelectTask`, `FaceSelectTask`, `ProgressiveFloodController` | 独立 Worker 池 | 编辑器选区状态 | `cancelled` 标志 + 导出期 `DirectorRendererRegistry` 隐藏选区 | 不参与时间轴采样或视频导出渲染 | `VERIFIED_NO_ISSUE` |
| 运行时资源包重载防抖 | `DirectorRuntimeResourcePack.java:33, 184` | `Director-RuntimePackReload` | 客户端资源重载 | 导出期 `awaitingReload()` 门控（`waitForScene=true`） | `waitForScene=false` 时不等待资源重载（预期设计） | `VERIFIED_NO_ISSUE` |

---

## 8. 时间精度、边界语义与性能审查（`DIR-070-06` & `DIR-070-07`）

### 8.1 时间精度与边界语义（`DIR-070-06`）

- **核心时钟精度**：`TimelineModel.currentTime` 已升级为 `double`（`TimelineModel.java:54`），`PlaybackOrchestrator.advanceTime` 使用 `double` 步进（`END_EPSILON = 1e-5`），导出使用 `start + index / (double) fps`，有效防止长时间播放/导出累计漂移。
- **关键帧区间语义**：`KeyframeSamplingSupport` 统一采用半开区间 `[a, b)`，精确命中中间关键帧落入右段（STEP 立即切换），末关键帧单独闭合；同时间点重复关键帧经稳定排序（`time -> id`）后按 last-wins 折叠（不删除用户数据）。
- **异常输入防御**：`TimelineModel.setCurrentTimePrecise` / `setPlaybackSpeed` / `setDuration` / `setInPoint` / `setOutPoint` 与 `KeyframeSamplingSupport.sanitizeSampleTime` 均拒绝 `NaN`/`Infinity`；**唯一缺口为 `PlaybackCommandsImpl.seek(float)`（`CONFIRMED`: `DIR-070-F03`）**。

### 8.2 时间轴求值性能审查（`DIR-070-07`）

- **已具备良好优化的路径**：
  - `TimelineClipBlockController.needsClipBlockUpdate()` 具备多维度脏检查、休眠水位线跳过与 `revision` 门控。
  - `ActorRuntimeController` 具备 `lastUpdateTimeBits` + 5 项 revision 脏检查。
  - `TimelineSeasonController.onTimelineTick` 在 `currentSample.equals(sample)` 时提前返回，不触发重渲染。
- **已确认的冗余开销（`CONFIRMED`: `DIR-070-F05`）**：
  - `TimelineAudioController.update()`（`line 101`）每渲染帧无条件调用 `rebuildSamplers()`，分配 `new HashSet<>()` 并遍历全轨道，即使暂停且轨道未变更。
  - `TimelineWorldController.update()`（`line 180`）在暂停静止时仍每帧执行 `TimeTrackSampler.sample()`（`O(N)` 线性扫描 + 每次 3 个 `TimeSample` 分配）。
  - `PointLightRuntime.update()`（`line 41`）在暂停静止时仍每帧执行 `LightTimelineSampler.sample(...).stream().map(...).filter(...).toList()`。
- **实机量化性能指标（`MANUAL_PENDING`）**：
  - 大型工程（100+ 轨道、10,000+ 关键帧）快速拖动时的主线程耗时、GC 分配速率及 UI 绘制 vs 采样占比均标记为 `MANUAL_PENDING`，待实机 profiler 测量后再决定是否需要二分查找或额外缓存（当前不引入未经验证的复杂缓存）。

---

## 9. 渲染冻结基线清单（`DIR-070-08`）

以下 12 项已完成真机验收的渲染与导出能力正式纳入 **B.3 渲染冻结基线**（禁止无依据架构重构，仅允许针对确认缺陷做最小定点修复）：

1. 大型容器建造与拆除（`TimelineClipBlockController` / `ContainerVisibilityService`）
2. 虚拟方块与真实方块交接（`BlockVisualStateManager` / `WholeContainerRenderSections`）
3. `WholeContainerRenderSections` 代次调度与上传确认
4. Sodium 区块刷新与 7 个可选 Mixin（`DirectorMixinPlugin` 门控）
5. Iris 与 BSL 光影兼容状态机（`IrisTerrainCompat` / `WholeContainerRenderLayers`）
6. 季节系统（虚拟积雪/虚拟结冰/色调三代次刷新/稳定帧计数）
7. 本地玩家及阴影隐藏（Director 模式与导出期）
8. 视频导出相机区块流式加载（独立非持久化票据 + `ServerChunkLoadingManagerMixin`）
9. `ExportCameraChunkStreamer` 会话隔离与按会话释放
10. 视频导出全路径资源释放（`VideoExportManager` / `DirectorClient`）
11. 鼠标左键与右键选区/工具交互
12. 编辑器辅助元素不进入导出视频（`DirectorRendererRegistry#shouldSkipInExport`）

---

## 10. 已确认问题清单（`CONFIRMED`）

### `DIR-070-F01`（P1 · B.3-H Follow-up）
- **状态**: `CONFIRMED`
- **位置**: `src/main/java/com/director/export/video/VideoRenderPipeline.java` — `VideoRenderPipeline#awaitScene`（L353–355）
- **代码证据**: `boolean chunkStreamQueued = chunkStreamer.isActive() && chunkStreamer.getRequestState() == ExportCameraChunkStreamer.RequestState.QUEUED;`
- **触发条件**: 导出相机跨区块后服务端任务尚未入队（`REQUESTED`）或临时失败（`FAILED`），而客户端恰好已持有目标半径内旧区块（`missing == 0`）。
- **影响范围**: 单人导出可能未等待失败重试完成即提前抓帧。
- **最小修复方案**: 将门控条件改为 `chunkStreamer.isActive() && chunkStreamer.getRequestState() != ExportCameraChunkStreamer.RequestState.APPLIED`。
- **回归测试方案**: 在 `ExportCameraChunkStreamerTest` / `VideoRenderPipeline` 单元测试中断言 `REQUESTED` 与 `FAILED` 均阻止就绪，`APPLIED` 才放行。

### `DIR-070-F02`（P1 · `DIR-070-02` / `DIR-070-03`）
- **状态**: `CONFIRMED`
- **位置**: `src/main/java/com/director/ui/timeline/playback/PlaybackOrchestrator.java` — `tick` / `advanceTime` / `driveSubsystems`（L147, L295–300, L332–357）；`PlaybackCommandsImpl.java` — `stop` / `goToStart` / `goToEnd`（L59–64, L140–147）
- **代码证据**: `sampleEnvironment()` 仅在 `advanceTime()`（即 `playing == true`）内被调用；`stop()`/`goToStart()`/`goToEnd()` 仅调用 `model.setCurrentTime(...)` 而未刷新季节/天气控制器。
- **触发条件**: 播放到冬季/雨天时间点后点击停止、回到开头或跳至结尾。
- **影响范围**: 季节与天气画面停留在旧时间点，破坏“任意路径到达同一时间点场景一致”的核心不变量。
- **最小修复方案**: 在 `PlaybackOrchestrator#driveSubsystems()` 中增加基于 `(currentTime, playbackClockEpoch)` 变化检测的环境同步（调用 `TimelineSeasonController#onTimelineTick` 与 `TimelineWeatherController#updateForPlayback`），暂停静止时零开销。
- **回归测试方案**: 新增 `PlaybackOrchestrator` 单元测试验证 `play -> stop()`、`goToStart()`、`goToEnd()` 后季节与天气采样时间与 `model.getCurrentTime()` 一致。

### `DIR-070-F03`（P2 · `DIR-070-06`）
- **状态**: `CONFIRMED`
- **位置**: `src/main/java/com/director/ui/commands/impl/PlaybackCommandsImpl.java` — `seek(float time)`（L180–208）
- **代码证据**: `float clampedTime = Math.max(0f, Math.min(model.getDuration(), time));` 对 `NaN` 透传 `NaN`，导致 `model.setCurrentTime(NaN)` 拒绝写入，但下游 `Season`/`Weather`/`Camera` 控制器仍收到 `NaN`（天气被 sanitize 为 `0f`）。
- **触发条件**: 外部或 UI 传入非有限时间 `NaN`。
- **影响范围**: 预览环境状态与 `TimelineModel` 播放头短暂失步。
- **最小修复方案**: 在 `seek(float time)` 入口增加 `if (!Float.isFinite(time)) return;`，下游统一读取 `model.getCurrentTime()`。
- **回归测试方案**: 新增单元测试验证 `seek(Float.NaN)` / `seek(Float.POSITIVE_INFINITY)` 不污染 `TimelineModel` 或子系统状态。

### `DIR-070-F04`（P2 · `DIR-070-01` / `DIR-070-03`）
- **状态**: `CONFIRMED`
- **位置**: `src/main/java/com/director/timeline/playback/weather/TimelineWeatherController.java` — `tickEvents(float timelineTimeSeconds)`（L129–141）
- **代码证据**: 方法参数 `timelineTimeSeconds` 未被使用，内部固定传给 `WeatherEventController.tick(currentSample, sampledTime)`。
- **触发条件**: `model.setCurrentTime()` 更新但 `updateForPlayback` 未执行时调用 `tickEvents(currentTime)`。
- **影响范围**: 雷暴闪白亮度按过期 `sampledTime` 求值。
- **最小修复方案**: 随 `DIR-070-F02` 由 `PlaybackOrchestrator` 保证 `updateForPlayback(currentTime)` 在 `tickEvents` 之前执行，并在 `tickEvents` 中对有效 `timelineTimeSeconds` 保持一致。
- **回归测试方案**: 单元测试验证跳转后 `tickEvents(t)` 使用目标时间 `t` 的闪白状态。

### `DIR-070-F05`（P2 · `DIR-070-07`）
- **状态**: `CONFIRMED`
- **位置**: `TimelineAudioController.java:101, 144-173`；`TimelineWorldController.java:160-181`；`PointLightRuntime.java:31-46`
- **代码证据**: 暂停静止播放头下每渲染帧仍执行 `TimelineAudioController#rebuildSamplers()`（分配 `HashSet` + 全轨道遍历）、`TimeTrackSampler#sample()`（线性扫描 + 3 对象分配）、`PointLightRuntime#update()`（Stream + List 分配）。
- **触发条件**: 打开 Director 面板且时间轴暂停静止。
- **影响范围**: 暂停态不必要的每帧 CPU/GC 开销。
- **最小修复方案**: `TimelineAudioController` 仅在结构监听器标脏或模型变更时 `rebuildSamplers()`；`TimelineWorldController` 与 `PointLightRuntime` 增加 `(currentTime, revision, world)` 相等快路径。
- **回归测试方案**: 单元测试验证静止暂停连续 100 帧不重复重建音频采样器且轨道增删后立即生效。

---

## 11. 待验证风险清单（`RISK_UNVERIFIED` / `MANUAL_PENDING`）

| 编号 | 状态 | 描述 |
|---|---|---|
| `DIR-070-R01` | `MANUAL_PENDING` | 无 Sodium/Iris 纯原版 Minecraft 1.21.10 环境的完整实机冒烟测试（渲染、季节、视频导出、区块流式加载）。 |
| `DIR-070-R02` | `MANUAL_PENDING` | 大视距（12 / 24 / 32）远距离运镜导出时的实机 GPU/TPS/磁盘 IO 量化数据。 |
| `DIR-070-R03` | `MANUAL_PENDING` | 超大型工程（100+ 轨道、10,000+ 关键帧）快速拖动时间轴的实机帧耗时剖析。 |
| `DIR-070-R04` | `RISK_UNVERIFIED` | `TimelineModel#markDirty()` 在主线程同步触发节流（1s）全工程落盘（`save()`）；高频编辑大工程时可能造成 1s 周期性主线程卡顿，留待工程文件与持久化专项排查。 |
| `DIR-070-R05` | `MANUAL_PENDING` | 外部 `ffmpeg` 集成测试（`FFmpegVideoEncoderIntegrationTest` 当前 3 项因环境无 `ffmpeg` 跳过）。 |

---

## 12. 现有测试覆盖与 Phase 2.7.1 最小修复建议

### 现有测试覆盖概况
仓库已有相当扎实的自动化测试覆盖（`2,817` 项，涵盖 `TimelineTimeAuthorityTest`、`PlaybackDebtAndLoopConsumerTest`、`Phase261PlaybackClockRegressionTest`、`LoopBoundaryEventRegressionTest`、`ScrubbingEventIsolationTest`、`KeyframeBoundaryRegressionTest`、`KeyframeEvaluationConsistencyTest`、`CameraPathSeekDeterminismTest`、`PlaybackSeekReplayContinuityTest`、`ExportCameraChunkStreamerTest` 等）。

### 建议新增的回归测试（Phase 2.7.1）
1. `VideoRenderPipeline` 区块流式状态门控测试（覆盖 `REQUESTED` / `QUEUED` / `FAILED` / `APPLIED`）。
2. `PlaybackOrchestrator` 暂停态 `stop()` / `goToStart()` / `goToEnd()` 环境（季节/天气）同步确定性测试。
3. `PlaybackCommandsImpl#seek(NaN / Infinity / -1)` 防御测试。
4. `TimelineAudioController` 静止暂停不重复重建采样器 + 轨道增删即时同步测试。

### Phase 2.7.1 最小修复任务建议（等待独立审查确认后实施）
1. 修复 `DIR-070-F01`（`VideoRenderPipeline#awaitScene` 区块流式状态门控涵盖 `REQUESTED`/`FAILED`）。
2. 修复 `DIR-070-F02` & `DIR-070-F04`（`PlaybackOrchestrator` 统一在播放头变化时同步 Season/Weather，消除 `stop()`/`goToStart()`/`goToEnd()` 环境残留）。
3. 修复 `DIR-070-F03`（`PlaybackCommandsImpl#seek` 过滤非有限时间）。
4. 修复 `DIR-070-F05`（消除暂停静止帧的音频采样器重建与世界时间/点光源冗余分配）。
5. 补齐上述 4 组回归测试并保持 B.3 渲染冻结基线零破坏。
