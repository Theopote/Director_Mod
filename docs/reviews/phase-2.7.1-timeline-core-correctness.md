# Phase 2.7.1 — Timeline Core Correctness & Environment Synchronization

## 1. 修改前后的 Commit SHA

- **审查基准 Commit SHA（修改前）**: `350f8c7c97409ebc77085d75844f67cf78aa2a6d`
- **工作区当前状态（修改后）**: 待提交（包含 `DIR-070-F01` ~ `DIR-070-F04` 最小定点修复、A~H 回归测试及本交付报告）

---

## 2. 每项问题的实际根因

| 编号 | 优先级 | 根因说明 |
|---|---|---|
| `DIR-070-F01` | P1 | `VideoRenderPipeline#awaitScene` 仅检查 `chunkStreamer.getRequestState() == RequestState.QUEUED`，未将活跃流式会话内的 `REQUESTED`、`FAILED` 以及与当前会话/相机区块不匹配的 `APPLIED` 视为未就绪。客户端若恰好仍缓存着周边区块（`missingChunks == 0`），可能在服务端流式更新尚未确认或失败待重试时提前抓帧。 |
| `DIR-070-F02` | P1 | `PlaybackOrchestrator#sampleEnvironment()` 仅在 `advanceTime()`（即 `model.isPlaying() == true`）内被调用。暂停态执行 `stop()`、`goToStart()`、`goToEnd()`、关键帧编辑、工程重载、世界切换或导出恢复时，播放头已变更但 `TimelineSeasonController` 与 `TimelineWeatherController` 未重新求值，导致画面停留在旧时间点。 |
| `DIR-070-F03` | P2 | `PlaybackCommandsImpl#seek(float time)` 直接计算 `Math.max(0f, Math.min(model.getDuration(), time))`。在 IEEE 754 下 `NaN` 会透传，虽然 `TimelineModel#setCurrentTime` 拒绝写入，但后续仍将 `NaN` 传入季节、天气与相机控制器，造成预览状态与权威播放头短暂失步。 |
| `DIR-070-F04` | P2 | (1) `TimelineWeatherController#onSingleTrackAutoActivated()` 直接调用 `sampler.sample(currentTime)` 绕过了更新 `sampledTime` 的 `sampleAt()`；(2) `TimelineWeatherController#tickEvents(float timelineTimeSeconds)` 忽略传入参数，仅用缓存的 `sampledTime` 驱动 `WeatherEventController`，导致 `WeatherSample`、`sampledTime`、雷暴事件、闪白亮度与渲染快照可能对应不同时间点。 |

---

## 3. 修改文件与方法清单

- `src/main/java/com/director/export/video/ExportCameraChunkStreamer.java`
  - 新增 `isAwaitingCameraChunk(ChunkCoord cameraChunk)`：在活跃会话内严格要求 `RequestState.APPLIED`、属主会话一致且已应用区块与当前相机区块一致；非活跃会话（`IDLE` 无请求 / `RELEASED` / 多人 / 玩家相机）直接返回 `false`。
- `src/main/java/com/director/export/video/VideoRenderPipeline.java`
  - 修改 `awaitScene(...)` 接入 `isCameraChunkStreamPending(...)` 与 `evaluateStreamingReadiness(...)`，确保 `waitForScene=true` 与 `waitForScene=false`（流式启用时）均受完整状态收敛门控，且保留 `waitForScene=false` 非流式既有契约。
- `src/main/java/com/director/ui/timeline/playback/PlaybackOrchestrator.java`
  - 在 `bindModel(...)` 挂载轻量 `envModelChangeListener`；新增 `invalidateEnvironmentSync()` 与 `syncEnvironmentIfNeeded()`；修改 `sampleEnvironment(...)` 仅在季节与天气均无异常时记录同步游标；在 `driveSubsystems(...)` 调用 `tickEvents` 之前执行 `syncEnvironmentIfNeeded()`。
- `src/main/java/com/director/ui/commands/impl/PlaybackCommandsImpl.java`
  - 在 `seek(float time)` 入口拒绝 `!Float.isFinite(time)`，并在 `model.setCurrentTime(clampedTime)` 后统一取 `effectiveTime = model.getCurrentTime()` 分发给下游子系统。
- `src/main/java/com/director/timeline/playback/weather/TimelineWeatherController.java`
  - `sampledTime` 初始化及重置为 `Float.NaN`（`getSampledTime()` 对非有限值返回 `0f`）；`onSingleTrackAutoActivated()` 改用 `sampleAt(currentTime)`；`tickEvents(float)` 在 `effectiveTime != sampledTime` 时先通过 `applySample(sampleAt(effectiveTime))` 对齐后再执行事件与快照发布。
- `src/test/java/com/director/export/video/ExportCameraChunkStreamerTest.java`
  - 新增 Group A 回归测试 `dir070F01_readinessGatesRequestedQueuedFailedAndStaleChunkEvenWhenMissingIsZero`。
- `src/test/java/com/director/timeline/playback/Phase271TimelineCoreCorrectnessTest.java`
  - 新增 Groups B–H 回归测试套件（7 项测试）。

---

## 4. 时间轴环境同步调用链

```mermaid
flowchart LR
    T["任意时间/状态变更\n(Play / Pause / Stop / GoToStart / GoToEnd / Seek / Scrub / 关键帧编辑 / 工程重载 / 切档 / 导出恢复)"]
    TM["TimelineModel\n唯一权威: currentTime / playbackClockEpoch / projectRevision\n+ ModelChangeListener + WorldPlaySession"]
    PO["PlaybackOrchestrator.driveSubsystems()\n-> syncEnvironmentIfNeeded()"]
    FAST["静止暂停快路径\n(全部游标一致 -> O(1) 返回)"]
    SYNC["sampleEnvironment(model.getCurrentTime())\n1. TimelineSeasonController.onTimelineTick(t)\n2. TimelineWeatherController.updateForPlayback(t)\n(两者均成功才更新同步游标)"]
    EVT["TimelineWeatherController.tickEvents(t)\n-> WeatherEventController.tick(sample, sampledTime)\n-> WorldRenderOverride.publishWeather(...)"]

    T --> TM --> PO
    PO -->|无变化| FAST
    PO -->|任一维度变化或 envDirty| SYNC --> EVT
```

---

## 5. 导出区块就绪状态转换表（`DIR-070-F01`）

| `ExportCameraChunkStreamer` 状态 | `isActive()` | `isAwaitingCameraChunk(camChunk)` | `awaitScene` 行为 |
|---|---|---|---|
| `IDLE`（未发起请求，`lastRequestedChunk == null`） | `false` | `false` | 不阻塞（兼容多人与玩家相机导出） |
| `REQUESTED`（活跃会话，等待入队） | `true` | `true` | 等待（`wait_chunks`），不提前抓帧 |
| `QUEUED`（活跃会话，服务端队列中） | `true` | `true` | 等待（`wait_chunks`），不提前抓帧 |
| `FAILED`（活跃会话，服务端应用失败或回滚） | `true` | `true` | 等待并在下一渲染帧 `applyCamera` 自动重试，或由既有超时/取消机制干净退出 |
| `APPLIED`（但 `ownedResourceSessionId != activeSessionId` 或 `activeTicketPos != camChunk`） | `true` | `true` | 等待当前会话与当前相机区块匹配 |
| `APPLIED`（当前会话 + `activeTicketPos == lastRequestedChunk == camChunk`） | `true` | `false` | 放行至 `ExportSceneReadiness`（仍需 `missingChunks == 0` 且无 pending terrain 连续两帧稳定） |
| `RELEASED`（会话已释放，`activeSessionId == 0`） | `false` | `false` | 不阻塞 |

---

## 6. 天气采样与事件时间一致性说明（`DIR-070-F04`）

- 所有天气采样入口（`updateForPlayback`、`previewAt`、`onRebuildComplete`、`onSingleTrackAutoActivated`、`tickEvents` 自愈重采样）现均统一经由 `TimelineWeatherController#sampleAt(effectiveTime)`，确保 `currentSample` 与 `sampledTime` 原子对齐。
- `disposeSampler()` 与 `onDisabled()` 将 `sampledTime` 复位为 `Float.NaN`，避免新轨道在 `t=0` 激活时误判已采样。
- `WeatherEventController#tick(sample, sampledTime)` 既有保护完全保留：暂停静止、Seek/反向拖动（`time <= previous || time - previous > 0.25f`）、导出期（`!allowsLiveAudio || isExporting`）均不触发预览雷声或粒子，仅计算确定性闪白亮度并发布 `WorldRenderOverride`。

---

## 7. 新增测试及真实执行结果

- **执行命令**: `.\gradlew.bat test build --rerun-tasks`
- **构建结果**: **`BUILD SUCCESSFUL`**（耗时 `1m 2s`，退出码 `0`）
- **JUnit XML 精确汇总**:
  - **Total**: `2,825`（较基线 `2,817` 新增 **8** 项专项回归测试）
  - **Passed**: `2,822`
  - **Failures**: `0`
  - **Errors**: `0`
  - **Skipped**: `3`（既有 `FFmpegVideoEncoderIntegrationTest`，因测试主机未配置外部 `ffmpeg`）
- **新增测试覆盖分组**:
  - Group A (`ExportCameraChunkStreamerTest`): `REQUESTED`/`QUEUED`/`FAILED`/错区块 `APPLIED` 在 `missingChunks == 0` 时均门控；`IDLE`/`RELEASED` 不阻塞；匹配 `APPLIED` 经两帧稳定放行。
  - Group B (`Phase271TimelineCoreCorrectnessTest`): `Stop` / `GoToStart` / `GoToEnd` 后季节与天气即时同步。
  - Group C (`Phase271TimelineCoreCorrectnessTest`): 连续播放、直接 Seek、反向跳转与导出采样在同一目标时间逻辑状态一致。
  - Group D (`Phase271TimelineCoreCorrectnessTest`): `NaN`/`+Inf`/`-Inf` 零副作用拒绝，负数/超界/边界/合法中值正确 clamp。
  - Group E (`Phase271TimelineCoreCorrectnessTest`): 天气单轨道自动激活与 `tickEvents` 对齐 `WeatherSample`、`sampledTime` 与 `WorldRenderOverride`。
  - Group F (`Phase271TimelineCoreCorrectnessTest`): 暂停态修改季节/天气关键帧后下一帧预览即时更新。
  - Group G (`Phase271TimelineCoreCorrectnessTest`): 导出恢复与 `WorldPlaySession.bump()` 后预览环境自动重同步。
  - Group H (`Phase271TimelineCoreCorrectnessTest`): 连续 50 帧暂停静止不触发重复 `季节采样` / `天气采样`。

---

## 8. 渲染冻结基线影响分析

本次修改严格限定于上述 5 个生产文件，**零改动**以下全部 12 项冻结基线模块：大型容器建造/拆除、虚拟↔真实方块交接、`WholeContainerRenderSections`、Sodium 可选 Mixin、Iris/BSL 兼容、季节虚拟积雪/结冰渲染后端、本地玩家及阴影隐藏、鼠标左右键工具、导出编辑器辅助元素过滤、FFmpeg 编码器、工程文件格式与时间轴 UI 布局。

---

## 9. 尚未解决的风险

- 无 Sodium/Iris 纯原版 Minecraft 1.21.10 环境完整实机冒烟测试（`MANUAL_PENDING`）。
- 大视距（12 / 24 / 32）远距离运镜导出实机 GPU/TPS/磁盘 IO 量化数据（`MANUAL_PENDING`）。
- 外部 `ffmpeg` 集成测试 3 项仍依赖主机安装 `ffmpeg`（`MANUAL_PENDING`）。

---

## 10. 真机验收清单

1. 四季 + 天气工程：播放至冬季雷暴后点击 **Stop**、**GoToStart**、**GoToEnd**，确认季节色调/积雪/雨雪立即恢复对应时间点，无残留。
2. 暂停状态下修改季节或天气关键帧参数，确认画面即时更新且静止时不反复闪烁重建区块。
3. 导出视频结束后（正常完成、手动取消、异常中止），确认预览画面自动恢复到导出前播放头的季节与天气状态。
4. 远距离运镜单人导出：确认不会因区块流式请求尚未 `APPLIED` 而出现提前抓帧空洞，且非流式（玩家相机 / 多人）导出不受阻塞。
5. 雷暴预览与导出：暂停静止、拖动/反向跳转不重复播放雷声；连续播放与导出闪白表现正常。

---

## 11. `DIR-070-F05` 延后处理说明

按 Phase 2.7.1 范围约束，以下暂停态性能优化项未混入本轮正确性修复，明确延后至 **Phase 2.7.2**：
- `TimelineAudioController#update()` 每帧重复 `rebuildSamplers()` 优化；
- `TimelineWorldController#update()` 暂停静止重复采样与 `TimeSample` 分配优化；
- `PointLightRuntime#update()` 逻辑采样与运行时维护（区块加载/异步光照刷新）分离优化。
