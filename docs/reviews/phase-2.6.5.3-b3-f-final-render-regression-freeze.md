# Phase 2.6.5.3-B.3-F 交付报告：渲染系统最终回归与稳定基线冻结

## 1. 审查前后 Commit SHA 与构建概览

- **阶段编号**：Phase 2.6.5.3-B.3-F（Final Render Regression & Freeze）
- **审查基线（Before）**：`cf306e804f5964432c71d8fea38d5b3603dd8996`
- **当前状态（After）**：本地工作区包含本次 2 个生产文件、2 个测试文件及本冻结交付报告，尚未推送远端（提交后补录最终 SHA）
- **构建环境**：Minecraft `1.21.10` / Fabric / Java 21 / Windows / Gradle `9.9.4`
- **全量验证命令**：`.\gradlew.bat test build --rerun-tasks`
  - **Build result**：`BUILD SUCCESSFUL`（1m 6s）
  - **Total tests**：`2,798`
  - **Passed**：`2,795`
  - **Failed**：`0`
  - **Errors**：`0`
  - **Skipped**：`3`（既有 `FFmpegVideoEncoderIntegrationTest`，因测试机未在系统 PATH 配置外部 `ffmpeg` 而跳过；真实 GPU 视觉验收不在纯 JUnit 覆盖范围内）

---

## 2. DIR-067-01 至 DIR-067-08 逐项审查结论

| 编号 | 优先级 | 审查项 | 状态 | 结论摘要 |
| --- | --- | --- | --- | --- |
| `DIR-067-01` | P1 | Sodium 季节渲染就绪机制 | **VERIFIED_NO_CHANGE** | 确认 Sodium 下容器区块由 `WholeContainerRenderSections.pendingCount()` 严格门控，而季节色调变更依赖 `settleFrames=2` 稳定帧窗口；不恢复无效的原版 `BuiltChunk` 轮询，配合 `DIR-067-03` 确保 2 个独立渲染帧的稳定等待。 |
| `DIR-067-02` | P1 | 导出世界生命周期安全 | **FIXED** | 确认 `VideoRenderPipeline#awaitScene()` 在 `client == null || client.world == null` 时可能误判就绪或在 `waitForScene` 分支空指针解引用 `client.world`/`gameRenderer.getCamera()`；新增入口守卫 `requireValidExportWorld(client)`，缺失世界/渲染器/相机时立即抛 `IllegalStateException` 中止并触发完整恢复。 |
| `DIR-067-03` | P2 | 稳定帧计数时序 | **FIXED** | 确认同一渲染帧内 `WorldRenderer#render(HEAD)` 调用 `SeasonWorldEffects#tick()`、随后 `GameRenderer#renderWorld(TAIL)` 调用 `awaitTerrain()` 会将 `settleFrames` 在单帧内连续扣减两次（`2 -> 1 -> 0`）；引入 `renderFrameCounter` 与 `lastSettleDecrementRenderFrame`，保证每帧最多递减 1 次。 |
| `DIR-067-04` | P2 | 冰层异步重建任务隔离 | **VERIFIED_NO_CHANGE** | 核查 `WaterFreezeManager$ClientVirtualWorldAccess#scheduleSectionRebuild()`：非渲染线程经 `client.execute(...)` 转发并校验 `client.world == world`，仅触发局部无害区块刷新、不修改任何季节状态或持有长期世界引用，无需引入额外 session token。 |
| `DIR-067-05` | P2 | 异常诊断安全 | **FIXED** | 确认 `VideoRenderPipeline#renderChannels()` 的 `TimeoutException` 分支在 `Director-VideoExport` 工作线程直接调用非线程安全的 `WholeContainerRenderSections#pendingCount()` 与 `SeasonSnowManager#hasPendingWork()`，且无异常吞并保护；改为在渲染线程写入 `CaptureRequest` 的 `volatile` 快照，工作线程仅读取 `volatile` 字段 + `SeasonWorldEffects.safeTimeoutDiagnostics()` 并用 `try/catch (Throwable)` 隔离，永不覆盖原始超时异常。 |
| `DIR-067-06` | P1 | 资源生命周期最终检查 | **VERIFIED_NO_CHANGE** | 完整核查 `OffscreenVideoRenderer`、`ExportGpuReadback`、`CapturedVideoFrame`、`FFmpegVideoEncoder`、`PngSequenceEncoder`、`VideoExportManager`、`DirectorClient`、`SeasonBackend`、`VideoExportFogMixin`、`LocalPlayerSuppressionPolicy`，全部清理/恢复路径均幂等、无重复释放、取消后可干净重新导出。 |
| `DIR-067-07` | P1 | 历史问题回归覆盖 | **FIXED** | 盘点既有 70+ 渲染/导出/季节专项测试文件，已覆盖 12 类历史问题的主体逻辑，本轮针对新确认的 `DIR-067-02`/`03`/`05` 补齐 3 项精准断言测试；真实 GPU 视觉表现诚实标注为 `MANUAL_VERIFIED` / `MANUAL_PENDING`。 |
| `DIR-067-08` | P2 | 渲染稳定基线冻结 | **FIXED** | 在本文第十节正式确立渲染模块稳定基线契约（模块边界、所有权、交接约定、兼容路径、回归门槛与非阻塞遗留项）。 |

---

## 3. 真实文件路径、方法名称与调用链

1. **季节与 Sodium 就绪（`DIR-067-01` / `DIR-067-03`）**：
   - `TimelineSeasonController#setCurrentSample()` → `SeasonWorldEffects#terrainChanged()`（置 `settleFrames = 2`、`lastSettleDecrementRenderFrame = -1L`）→ `TimelineSeasonController#flushRerender(force)`。
   - `WeatherWorldRendererMixin#director$sampleWeatherParticles()`（`WorldRenderer#render` HEAD）→ `SeasonWorldEffects#tick()`（递增 `renderFrameCounter`）→ `decrementSettleFramesOncePerRenderFrame(client)`。
   - `GameRenderer#renderWorld(TAIL)` / `onGeometryRendered()` → `VideoRenderPipeline#awaitScene()` → `SeasonWorldEffects#awaitTerrain()` → `decrementSettleFramesOncePerRenderFrame(client)`（同帧已递减则跳过）。
2. **导出世界有效性与超时诊断（`DIR-067-02` / `DIR-067-05`）**：
   - `VideoExportTask#run()`（`Director-VideoExport` 线程）→ `VideoRenderPipeline#renderChannels()` → `ExportCaptureWait#await()`；超时进入 `catch (TimeoutException)` → `try { LOGGER.warn(..., req.lastPendingSections, req.lastPointLightPending, req.lastSeasonPending, SeasonWorldEffects.safeTimeoutDiagnostics()); } catch (Throwable ignored) {}`。
   - 渲染线程 `VideoRenderPipeline#onRenderWorldTail()` / `onGeometryRendered()` → `awaitScene(head, client)` → `requireValidExportWorld(client)` → 写入 `head.lastPointLightPending` / `head.lastSeasonPending` / `head.lastPendingSections` → `WholeContainerRenderSections#pendingCount(world)` / `ExportSceneReadiness#missingChunks(..., world)`。
3. **冰层跨线程刷新（`DIR-067-04`）**：
   - `DirectorClient` `DISCONNECT`（`Netty Local Client IO #0`）→ `SeasonWorldEffects#clear()` → `WaterFreezeManager#clearAll()` → `ClientVirtualWorldAccess#scheduleSectionRebuild()` → `!client.isOnThread()` → `client.execute(() -> { if (client.worldRenderer != null && client.world == world) client.worldRenderer.scheduleBlockRenders(...); })`。

---

## 4. 确认存在的问题及修复证据

1. **`DIR-067-02`（[VideoRenderPipeline.java](../../src/main/java/com/director/export/video/VideoRenderPipeline.java)）**：
   - 修复前：`cf306e8` 仅防御了 `client == null`，但当 `client.world == null` 或 `client.gameRenderer == null` 时，`waitForScene == false` 会错误返回 `false`（视为就绪），`waitForScene == true` 会对 `client.world.getChunkManager()` 抛出空指针。
   - 修复后：新增 `requireValidExportWorld(client)` 在 `awaitScene()` 顶部校验 `client / world / gameRenderer / camera / worldRenderer` 非空，缺失时立即抛出 `IllegalStateException` 中止帧捕获并触发 `VideoExportManager` 完整恢复；并将 `client.world` 绑定为局部 `final ClientWorld world`。
2. **`DIR-067-03`（[SeasonWorldEffects.java](../../src/main/java/com/director/season/SeasonWorldEffects.java)）**：
   - 修复前：单次渲染帧内 `tick()` 与 `awaitTerrain()` 相继执行 `settleFrames--`，导致 `settleFrames = 2` 在 1 个渲染帧内就被扣减至 `0`。
   - 修复后：引入 `renderFrameCounter`（每次 `tick()` 递增）与 `lastSettleDecrementRenderFrame`，`decrementSettleFramesOncePerRenderFrame(client)` 保证每个渲染帧最多扣减 1 次。
3. **`DIR-067-05`（[VideoRenderPipeline.java](../../src/main/java/com/director/export/video/VideoRenderPipeline.java)、[SeasonWorldEffects.java](../../src/main/java/com/director/season/SeasonWorldEffects.java)）**：
   - 修复前：工作线程超时分支直接调用 `WholeContainerRenderSections#pendingCount()`（遍历渲染线程 `HashMap`）和 `SeasonWorldEffects#awaitDiagnostics()`（读取 `SeasonSnowManager#scanWindow`），存在 `ConcurrentModificationException` 风险且未包裹 `try/catch`。
   - 修复后：渲染线程在 `awaitScene()` 中写入 `CaptureRequest` 的 3 个 `volatile` 字段；工作线程在 `try/catch (Throwable)` 中仅读取 `volatile` 字段与 `SeasonWorldEffects#safeTimeoutDiagnostics()`（仅读 `volatile` / `ConcurrentHashMap.size()` / `AtomicLong`）。

---

## 5. 未修改项目的理由（`VERIFIED_NO_CHANGE`）

- **`DIR-067-01`**：Sodium 环境下容器区块已有真实 GPU 上传确认（`WholeContainerRenderSections`），季节草地/树叶染色依赖 `settleFrames = 2`（经 `DIR-067-03` 修正为真实 2 个渲染帧）；按阶段约束不恢复无效的 Vanilla `BuiltChunk` 轮询，也不引入全图强制等待。
- **`DIR-067-04`**：`WaterFreezeManager#scheduleSectionRebuild()` 仅向客户端线程投递无状态副作用的 `scheduleBlockRenders`，且以 `client.world == world` 隔离旧世界，不触碰任何季节会话数据。
- **`DIR-067-06`**：所有 GPU 目标、像素缓冲、编码进程、临时文件、季节 `exportHold`、透明通道、HUD 锁与玩家隐藏均已在 B.3-E 验证完毕并具备幂等清理与独立 `try/catch` 恢复。

---

## 6. 新增测试及断言说明

| 测试类 | 测试方法 | 覆盖编号 | 断言内容 |
| --- | --- | --- | --- |
| `ExportSceneReadinessTest` | `dir067_02_nullClientIsRejectedRatherThanTreatedAsSceneReady` | `DIR-067-02` | 断言 `VideoRenderPipeline.requireValidExportWorld(null)` 抛出 `IllegalStateException`，绝不将无世界状态视为就绪。 |
| `SeasonExportReadinessTest` | `dir067_03_settleFramesDecrementAtMostOncePerRenderFrame` | `DIR-067-03` | 断言 `terrainChanged()` 置 `2` 后，同帧两次调用递减仅降至 `1`；下一帧未就绪时不递减、就绪后两次调用仅降至 `0`。 |
| `SeasonExportReadinessTest` | `dir067_05_safeTimeoutDiagnosticsIsWorkerThreadSafe` | `DIR-067-05` | 在后台线程异步调用 `SeasonWorldEffects.safeTimeoutDiagnostics()`，断言无异常且包含 `dirtyCols=`、`settleFrames=2`、`actorsSynced=`。 |

### 历史问题回归测试矩阵（`DIR-067-07`）
- 建造波浪式刷新 / 拆除残留 / 交接连续性：`VisualHandoffContinuityTest`、`SodiumAsyncMeshHandoffTest`、`WholeContainerRenderSectionsTest`（逻辑自动验证 + GPU `MANUAL_VERIFIED`）。
- 反向跳转 / 快速拖动收敛：`PlaybackSeekReplayContinuityTest`、`ExportSamplingClockRegressionTest`。
- 多大型容器并发与长时运行：`LongRunningResourceLifecycleTest`、`PlaybackRenderPerformanceTest`、`BlockSequenceCacheLimitTest`。
- 跨区块边界与 Sodium/Iris 兼容：`SodiumRenderSuppressionCompatTest`、`IrisTerrainCompatTest`（模拟 Bridge 自动验证 + 光影 GPU `MANUAL_VERIFIED`）。
- 季节冰雪与容器组合 / 导出隔离：`SeasonExportReadinessTest`、`SeasonContainerCompositionTest`、`SeasonLifecycleFinalAuditTest`、`SeasonVirtualIceLifecycleTest`。
- 导出超时、取消、透明通道与玩家阴影隐藏：`ExportCaptureWaitTest`、`ExportSceneReadinessTest`、`RenderPassHandoffTest`、`VideoExportPlaybackStateTest`、`LocalPlayerSuppressionRegressionTest`。

---

## 7. 完整构建结果

```text
Command : .\gradlew.bat test build --rerun-tasks
Result  : BUILD SUCCESSFUL in 1m 6s (9 actionable tasks: 9 executed)
Tests   : TOTAL=2798  PASSED=2795  FAILURES=0  ERRORS=0  SKIPPED=3
```

> 3 项跳过均为 `FFmpegVideoEncoderIntegrationTest`（依赖系统 PATH 中的外部 `ffmpeg` 可执行文件）；GPU 光影视觉表现不在无头单元测试覆盖范围内。

---

## 8. 性能影响说明

- 本轮仅新增 3 个 `volatile` 标量写入（`CaptureRequest` 每帧 3 次字段赋值，零对象分配）和 1 个 `long` 比较（`lastSettleDecrementRenderFrame != renderFrameCounter`），**对预览 FPS、容器动画吞吐和导出编码吞吐均无任何可测性能开销**，未引入任何锁或同步等待。

---

## 9. 真机验收清单（收尾抽检，`MANUAL_PENDING`）

1. **Sodium + Iris + BSL 冬季完整导出**：播放头停在时间线中间启动导出，确认积雪/冰面实时跟随容器建造与拆除、无浮空雪、无新刷僵尸/骷髅、跨过季节染色帧无 10 秒超时。
2. **导出中途断开世界 / 取消后重导**：导出进行中直接退出到标题界面或点击取消，确认导出立即中止无报错、重进世界可正常再次导出。
3. **透明通道 WebM / PNG 导出后切回普通 MP4**：确认雾效/天空正常恢复、普通导出无透明状态泄漏。

---

## 10. 渲染稳定基线冻结契约（`DIR-067-08`）

本阶段完成后，以下渲染子系统契约正式冻结为稳定基线（后续仅允许针对已复现缺陷做定点修复，禁止无目标重构）：

1. **模块边界**：
   - 动画采样与视觉状态：`TimelineClipBlockController` → `BlockVisualStateManager`（客户端视觉覆盖层，不写世界方块）；
   - 世界实体同步（仅预览）：`ContainerVisibilityService`（服务端分帧预算写入，`EXPORT` 模式下关闭）；
   - 渲染交接：`WholeContainerRenderSections`（Vanilla 同步排空 + Sodium 异步代次上传确认）；
   - 季节覆盖层：`SeasonWorldEffects` / `SeasonSnowManager` / `WaterFreezeManager` / `SeasonOverlayRenderer`（默认 `VIRTUAL`，读有效视觉方块状态）；
   - 视频导出：`VideoExportManager` / `VideoExportTask` / `VideoRenderPipeline` / `OffscreenVideoRenderer` / `FFmpegVideoEncoder`。
2. **世界方块与虚拟方块所有权**：
   - 真实世界仅在 `PREVIEW` 下由 `ContainerVisibilityService` 写入；`EXPORT` 全程非破坏性冻结真实世界，由 `BlockVisualStateManager` 承担视觉替换，`SeasonSnowManager` / `WaterFreezeManager` 通过 `resolveEffectiveVisualBlockState` 对齐。
3. **容器渲染交接约定**：
   - Vanilla 路径按每帧 2 Section / 2ms 预算重建并等待就绪；
   - Sodium 0.7.x 路径通过 `SodiumRenderSectionManagerMixin` + `SodiumRenderSectionMixin` 跟踪 `requestedGen -> submittedGen -> readyGen`，预览 16 / 导出 32 Section 每帧 2ms 调度预算；未就绪期间保留虚拟覆盖层防闪烁。
4. **Sodium / Iris 兼容路径**：
   - 全部 Sodium 7 个 Mixin 与 `ChunkRendererRegionAccessor` 均绑定任务所属不可变 `World` 实例，隔离跨存档/维度切换；
   - `IrisTerrainCompat` 6 态（`NOT_PRESENT` / `UNOBSERVED` / `SHADER_DISABLED` / `SHADER_ACTIVE` / `TRANSIENT_QUERY_FAILURE` / `INCOMPATIBLE`）受控恢复，零每帧反射查找，不强制关闭光影、不写光影包硬编码分支。
5. **导出资源与状态恢复约定**：
   - `OffscreenVideoRenderer` 跨帧复用并在 `restore` 与 `CLIENT_STOPPING` 释放；`NativeImage` 由 `try-with-resources` 与 `future.thenAccept(close)` 兜底；`ExportVanillaHudLock` 与 `SeasonBackend.exportHold` 仅在 `restore` 完成后释放；`DISCONNECT` 与 `CLIENT_STOPPING` 主动触发 `requestCancel()`。
6. **后续修改回归门槛**：
   - 任何涉及渲染、季节或导出的改动必须全量通过 `.\gradlew.bat test build --rerun-tasks`（0 失败），并在 Vanilla + Sodium + Iris + BSL 环境下复验预览与导出一致性。

---

## 11. 已知限制与非阻塞遗留风险

- **已知限制**：
  - Sodium 下季节草地/树叶全图染色重建未接入全图级 GPU 上传栅栏（仅等待 2 个独立渲染帧），属于性能与稳定性之间的有意权衡；
  - 冬季大面积虚拟积雪在光影环境下预览渲染耗时约 60–75ms（`SeasonVirtualSnow`），属后续性能专项（非渲染正确性阻塞项）；
  - `WeatherFogController` 保持历史禁用状态；
  - 3 项外部 FFmpeg 集成测试与 GPU 像素级光影验证依赖真实运行环境。

---

## 12. 渲染专项关闭条件评估

- **满足渲染专项关闭条件**：`DIR-067-01` 至 `DIR-067-08` 全部闭环，确认的 3 处边界缺陷（`DIR-067-02` / `03` / `05`）已最小修复并补齐测试，全量 **2,798 项测试（2,795 通过 / 0 失败 / 3 既有 FFmpeg 跳过）** 构建通过，稳定基线文档已落地。
- **已按要求停止在 B.3-F 收尾**，等待独立审查确认后即可正式关闭 B.3 渲染兼容专项并进入后续时间线/编辑专项。
