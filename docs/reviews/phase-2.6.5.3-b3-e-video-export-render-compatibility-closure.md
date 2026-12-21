# Phase 2.6.5.3-B.3-E 交付报告：视频导出与渲染兼容最终收尾

## 1. 基线与构建概览（Before / After）

- **阶段编号**：Phase 2.6.5.3-B.3-E（Video Export & Render Compatibility Closure）
- **基线提交（Before）**：`edb888f0f44a98540b61c5090d0e1f889d22ee3d`（B.3-D 收尾提交）
- **当前状态（After）**：本地工作区包含本次 9 个修改/新增源码、配置与测试文件及本报告，尚未推送远端（提交后补录最终 SHA）
- **验证环境**：Minecraft `1.21.10` / Fabric / Java 21 / Windows / Gradle `9.9.4`
- **全量验证命令**：`.\gradlew.bat test build --rerun-tasks` — **BUILD SUCCESSFUL**（1m 8s）
  - 总测试数：**2,794**（较基线 2,792 新增 2 项独立测试方法并扩展既有断言）
  - 通过：**2,791** | 失败：**0** | 错误：**0** | 跳过：**3**（既有外部 FFmpeg 环境依赖集成测试）

---

## 2. 各 DIR 审查结论总览

| 编号 | 优先级 | 审查主题 | 状态 | 核心结论 |
| --- | --- | --- | --- | --- |
| `DIR-066-01` | P3 | Iris 首次查询诊断状态收尾 | **FIXED** | 确认首次真实查询前 `computeCompatState()` 仍返回 `SHADER_DISABLED`；新增 `CompatState.UNOBSERVED` 并在 `SeasonRenderCompat` 中补齐映射，未改变渲染决策与反射频率。 |
| `DIR-066-02` | P3 | Sodium 诊断日志并发安全 | **FIXED** | 确认 `volatile boolean` 守卫在多线程区块构建下存在重复输出与晚到流体日志竞态；改为无锁 `AtomicBoolean` CAS + 线性化双检，补充 8 线程 40 轮并发回归测试。 |
| `DIR-066-03` | P2（由 P3 升级） | 异步流体/方块网格世界归属检查 | **FIXED** | 确认 Vanilla `BlockRenderManagerMixin` 读取 `MinecraftClient.getInstance().world` 而非 `ChunkRendererRegion` 的任务所属 `World`，存在世界切换期旧后台网格任务跨世界错配风险；新增 `ChunkRendererRegionAccessor` 并将 `director$onRenderBlock` 与 `director$onRenderFluid` 统一绑定到任务 `World`。 |
| `DIR-066-04` | P1 | 导出帧确定性专项 | **VERIFIED_NO_CHANGE** | 核查 `ExportFrameSequence`、`VideoExportSettings#frameCount`、`ExportTimelineSnapshot`、`VideoExportPlaybackState`、`VideoRenderPipeline#prepareExportFrame`，无累计浮点误差、无预览状态污染，端点与重复采样行为一致。 |
| `DIR-066-05` | P1 | 渲染就绪屏障专项 | **VERIFIED_NO_CHANGE** | 核查 `VideoRenderPipeline#awaitScene`、`ExportSceneReadiness`、`ExportCaptureWait`、`WholeContainerRenderSections#pendingCount`、`SeasonWorldEffects#awaitTerrain`、`PointLightRuntime#awaitTerrain`，所有子系统均在抓帧前门控且超时中止、每 100ms 轮询取消。 |
| `DIR-066-06` | P1 | 视频导出异常与资源恢复 | **FIXED** | 核心恢复/中止/Staging/Watchdog 链路均幂等健壮；确认缺口：`DirectorClient` 在世界卸载（`DISCONNECT`）与客户端退出（`CLIENT_STOPPING`）时未触发 `VideoExportManager.requestCancel()`，且退出时未调用 `VideoRenderPipeline.releaseRenderTargets()`，已定点补齐。 |
| `DIR-066-07` | P2 | 透明通道与光影兼容 | **VERIFIED_NO_CHANGE**（GPU 视觉 `MANUAL_PENDING`） | 核查 `VideoExportFogMixin`、全部透明导出 Mixin、`ExportGpuReadback#color/straight`、`VideoExportSettings#validationErrorKey`、`FFmpegVideoEncoder#buildCommand`，透明通道作用域严格、H.264 拒绝 Alpha、WebM 使用 `yuva420p`、直通 Alpha 仅在 `alpha=true` 解预乘。 |
| `DIR-066-08` | P2 | 长视频导出性能与内存 | **VERIFIED_NO_CHANGE** | 核查逐帧同步管线（无无界队列）、`MemoryUtil.memByteBuffer` 零堆拷贝借用、离屏 `Framebuffer` 跨帧复用、`FFmpegVideoEncoder` 8KB 有界日志排空线程、`ExportIoWatchdog` 2 分钟停滞保护与 `try-with-resources` 释放。 |

---

## 3. 实际代码位置、方法名与调用链

### 3.1 兼容层收尾（`DIR-066-01` ~ `03`）
- `IrisTerrainCompat#computeCompatState(boolean)` → `diagnostics(boolean, boolean)` → `SeasonRenderCompat#formatSummaryLine(Diagnostics)` → `formatIrisBridgeLabel(Diagnostics)`。
- `SodiumRenderCompatState#confirm*Executed()` → `maybeLogConfirmedSummary()` / `maybeLogFluidConfirmed()`（无锁 `AtomicBoolean` CAS）。
- Vanilla 后台区块构建：`SectionBuilder#build` → `ChunkRendererRegion`（持有不可变 `World world`）→ `BlockRenderManager#renderBlock` / `renderFluid` → `BlockRenderManagerMixin#resolveTaskWorld(BlockRenderView)`（经 `ChunkRendererRegionAccessor#director$getWorld()`）→ `WaterFreezeManager#isVirtualIceAt(taskWorld, pos)` 与 `BlockVisualStateManager#isWorldRenderingSuppressedThreadSafe(taskWorld, taskWorld.getRegistryKey(), pos)`。
- Sodium 后台区块构建：`SodiumDefaultFluidRendererMixin#director$onSodiumRenderFluid` / `SodiumBlockRendererMixin` / `SodiumBlockOcclusionCacheMixin` / `SodiumLightDataAccessMixin` → `SodiumLevelSliceMixin#director$getClientWorld()`（已验证与任务世界绑定，无需修改）。

### 3.2 视频导出完整调用链（`DIR-066-04` ~ `08`）
1. **启动与预检**：`VideoExportManager#start(settings, listener)` → `settings.validate()` → `SeasonBackend.holdForExport()` → 客户端线程提交 `requireCameraTrack` → `runCameraEntryPreflight` → `new ExportTimelineSnapshot(model)` → `ActorEffectExportDiagnostics.requireSupported` → `VideoExportPlaybackState.capture/suspend` → `frozen.install()` → `ExportVanillaHudLock.acquire()` → `PlaybackOrchestrator#onExportStarted()`。
2. **逐帧时钟与采样**：`VideoExportTask#run()` → `VideoExportSettings.frameCount(startTime, endTime, fps)` → `ExportFrameSequence.render(startTime, totalFrames, fps, ...)` 以 `(float) (start + index / (double) fps)` 计算无漂移采样点 → `VideoRenderPipeline#renderChannels(t, settings, onWaiting)` → `FrameCaptureQueue#add(req)` → `ExportCaptureWait.await(req.future, timeoutNanos, checkCanceled, notifyWaiting)`（每 100ms 轮询取消）。
3. **渲染线程每帧执行顺序**：
   - `GameRenderer#renderWorld` 外层：`VideoRenderPipeline#renderWorld` 绑定 `activeWorldRequest`，若 `usesOffscreenRendering()` 则通过 `OffscreenVideoRenderer#render`（`RenderStateScope` 保护）切至离屏 `Framebuffer` 并在世界渲染后 blit 回窗口预览。
   - `GameRenderer#renderWorld(HEAD)`：`VideoRenderPipeline#onRenderWorldHead` → `prepareExportFrame` 在 `TimelineSamplingContext.EXPORT` 作用域内执行 `TimelinePlaybackSampler.bindPlayheadOrThrow(requestedTime)` → `applyCamera(effectiveTime, settings)` → `TimelinePlaybackSampler.driveWorldAtBoundPlayhead()`。
   - 世界几何结束（深度/透明模式）：`VideoRenderPipeline#onGeometryRendered` → `awaitScene` → `ExportGpuReadback.depth/color`（保存并恢复 GL `PACK_*` 与 `PBO` 绑定）。
   - `GameRenderer#renderWorld(TAIL)`（HUD 之前）：`VideoRenderPipeline#onRenderWorldTail` → `awaitScene` → `captureMainFramebuffer` → `RenderPassHandoff.completeAfter(req.future, renderPass, captured, CapturedVideoFrame::close)`。
4. **编码与发布**：`VideoExportTask` `try (RenderedExportFrame frame = ...)` → `FFmpegVideoEncoder#encodeFrame`（借用 `NativeImage` 指针经 `MemoryUtil.memByteBuffer` 写入 1MB `BufferedOutputStream` + `ExportIoWatchdog`）或 `PngSequenceEncoder#encodeFrame`（每帧原子写入 `.png`/`.exr`/`.json` 校验）→ `encoder.finish()`（`StagedVideoOutput#commit()` 原子发布）。
5. **收尾恢复**：`VideoExportTask` `finally` 中失败时调用 `encoder.abort()`、`registerEncoder(null)`、删除临时音频；`VideoExportManager` `finally` 投递 `restore` 至客户端线程，分段 `try/catch` 释放 `releaseRenderTargets()`、`frozen.close()`、`restoreStateAfterExport`、`playback.restore()`、`onExportFinished()`、`resyncAfterVideoExport()`，最后在 `finally` 释放 `ExportVanillaHudLock` 与 `SeasonBackend.releaseExportHold()`。

---

## 4. 已确认缺陷 vs 待验证风险区分

### 4.1 已确认并定点修复的缺陷
1. **`DIR-066-01`**：`IrisTerrainCompat.computeCompatState()` 未检查 `hasObservedQuery`，在首次真实查询前将未知状态报告为 `SHADER_DISABLED`。
2. **`DIR-066-02`**：`SodiumRenderCompatState` 日志一次性标志使用 `volatile boolean`，多线程同时触发 Hook 存在重复打印与晚到流体日志丢失竞态。
3. **`DIR-066-03`**：Vanilla `BlockRenderManagerMixin` 在后台区块网格线程读取 `MinecraftClient.getInstance().world` 而非 `ChunkRendererRegion#world`，世界切换时可能跨世界错配。
4. **`DIR-066-06`**：`DirectorClient` 在世界卸载（`DISCONNECT`）和客户端退出（`CLIENT_STOPPING`）时未立即取消运行中的导出任务，且退出时未释放离屏 `Framebuffer`。

### 4.2 核查通过但需保留实机 GPU 验收的项目（未修改生产代码）
- `DIR-066-04`、`DIR-066-05`、`DIR-066-07`、`DIR-066-08` 经源码逐行审计未发现逻辑/资源缺陷，保留现有已验证实现；其中涉及 Sodium + Iris + BSL 光影视觉一致性、透明通道 WebM/PNG 视觉边缘、4K/60FPS 长时间 GPU 显存表现的项目标记为 `MANUAL_PENDING`。

---

## 5. 修改文件清单与理由

| 文件 | 变更理由 |
| --- | --- |
| `src/main/java/com/director/core/animation/IrisTerrainCompat.java` | 新增 `CompatState.UNOBSERVED`，在 `!hasObservedQuery` 时返回 `UNOBSERVED`（`DIR-066-01`）。 |
| `src/main/java/com/director/season/SeasonRenderCompat.java` | `formatIrisBridgeLabel` 增加 `UNOBSERVED -> "unobserved"` 分支（`DIR-066-01`）。 |
| `src/main/java/com/director/compat/SodiumRenderCompatState.java` | `confirmedSummaryLogged` / `fluidConfirmedLogged` 改为 `AtomicBoolean` CAS + 线性化双检，新增测试可观测计数（`DIR-066-02`）。 |
| `src/main/java/com/director/mixin/accessor/ChunkRendererRegionAccessor.java` | 新增 `@Accessor("world")` 暴露 Vanilla `ChunkRendererRegion` 的不可变任务世界（`DIR-066-03`）。 |
| `src/main/resources/director.client.mixins.json` | 注册 `accessor.ChunkRendererRegionAccessor`（`DIR-066-03`）。 |
| `src/main/java/com/director/mixin/BlockRenderManagerMixin.java` | `director$onRenderBlock` 与 `director$onRenderFluid` 改用 `resolveTaskWorld(world)` 与世界限定线程安全查询（`DIR-066-03`）。 |
| `src/main/java/com/director/client/DirectorClient.java` | 在 `DISCONNECT` 与 `CLIENT_STOPPING` 调用 `VideoExportManager.getInstance().requestCancel()`，并在 `CLIENT_STOPPING` 调用 `VideoRenderPipeline.getInstance().releaseRenderTargets()`（`DIR-066-06`）。 |
| `src/test/java/com/director/core/animation/IrisTerrainCompatTest.java` | 补充 `UNOBSERVED -> SHADER_DISABLED -> SHADER_ACTIVE -> TRANSIENT_QUERY_FAILURE -> recoveryPending -> SHADER_ACTIVE` 全状态断言（`DIR-066-01`）。 |
| `src/test/java/com/director/season/SeasonExportReadinessTest.java` | 补充 `UNOBSERVED` 摘要断言、8 线程 40 轮 Sodium 并发日志顺序测试、跨世界实例流体/方块抑制隔离测试（`DIR-066-01`/`02`/`03`）。 |

---

## 6. 导出生命周期与资源所有权说明

| 资源 / 状态 | 所有者 | 获取时机 | 释放 / 恢复时机 |
| --- | --- | --- | --- |
| 离屏 `Framebuffer`（`target` / `outline`） | `OffscreenVideoRenderer` | `ensureTargets`（同分辨率跨帧复用） | `VideoExportManager` `restore` → `releaseRenderTargets()` & `CLIENT_STOPPING` |
| 每帧像素 `NativeImage` / `float[] depth` | `CapturedVideoFrame` → `RenderedExportFrame` | `captureMainFramebuffer` / `onGeometryRendered` | `VideoExportTask` `try-with-resources`；超时/取消时 `future.thenAccept(CapturedVideoFrame::close)` |
| 深度读回临时 `FloatBuffer` | `ExportGpuReadback#depth` | `MemoryUtil.memAllocFloat` | 同方法 `finally` 内 `MemoryUtil.memFree` |
| FFmpeg 子进程、管道、临时输出文件 | `FFmpegVideoEncoder` / `StagedVideoOutput` | `encoder.init` | 正常 `finish()` 原子 `commit()`；取消/失败 `abort()` 强杀进程、关 stdin、删临时文件 |
| 冻结时间轴快照 / 播放态 / 相机态 | `VideoExportManager` | `start()` 客户端预备任务 | `restore` 逐项独立 `try/catch` 恢复；客户端不可用时 `frozen.releaseResources()` |
| HUD 锁 & 季节后端锁 | `ExportVanillaHudLock` / `SeasonBackend` | `start()` | `VideoExportManager` 全部 3 条退出分支的 `finally`（确保晚于 `restore`） |
| 透明导出标志 `transparentPass()` | `VideoRenderPipeline` | `renderWorld` 设置 `activeWorldRequest` | `renderWorld` `finally` 必然置 `null` |

---

## 7. 帧就绪屏障实际执行顺序（`VideoRenderPipeline#awaitScene`）

每帧在世界渲染完成（`onGeometryRendered` 或 `onRenderWorldTail`）后按以下顺序评估：
1. `PointLightRuntime.awaitTerrain()`：检查点光源烘焙任务与区块就绪。
2. `SeasonWorldEffects.awaitTerrain()`：推进一帧有界虚拟冰评估 → 严格同步演员至最新 `iceDataVersion()`（导出期异常直接中止而非静默出帧）→ 推进一帧有界虚拟积雪评估与队列刷新。
3. `WholeContainerRenderSections.getInstance().pendingCount(client.world) > 0`：检查 Vanilla 脏/构建中 Section 与 Sodium `requestedGen > readyGen` GPU 上传确认代次（对普通、透明、深度导出全部生效）。
4. 若 `settings.waitForScene == true`：检查 `DirectorRuntimeResourcePack.awaitingReload()` 与圆形视距内缺失区块数 `ExportSceneReadiness.missingChunks(...)`，并要求连续 2 帧全部就绪（`ExportSceneReadiness#ready`）。
5. 任意一项未就绪则返回 `waiting=true`，不抓取当前帧、不移除队列请求，下一渲染帧在相同时间点继续推进；若超过 `sceneTimeoutSeconds`（或默认 10s），`ExportCaptureWait.await` 抛出 `TimeoutException` 终止导出。

---

## 8. 正常完成、主动取消与异常失败恢复路径

- **正常完成**：`ExportFrameSequence.render` 完成全部帧 → `encoder.finish()` 等待 FFmpeg 正常退出（exitCode == 0）并原子提交 `StagedVideoOutput` → `VideoExportManager` `restore` 释放离屏目标、恢复原工程/相机/播放态/渲染覆盖、释放 HUD 锁与 `SeasonBackend.exportHold` → 回调 `onCompleted(true, null)`。
- **主动取消（UI 按钮 / `DISCONNECT` / `CLIENT_STOPPING`）**：`requestCancel()` 置位 `cancelRequested` 并立即对 `activeEncoder` 调用 `requestAbort()`（强杀 FFmpeg 解除阻塞写）→ `ExportCaptureWait`（≤100ms）或 `encodeRgbaFrame` 抛出 `CancellationException` → `VideoExportTask` `finally` 执行 `encoder.abort()`（清理临时视频，PNG 序列保留已完成帧以支持续导）与删除临时 WAV → `VideoExportManager` `restore` 完整恢复编辑环境 → 回调 `onCanceled(...)`。
- **异常失败（FFmpeg 不存在/启动失败/非零退出/写入停滞/目录不可写/渲染抛错/超时）**：捕获异常记录真实原因（不吞异常、不伪报成功）→ `encoder.abort()` 清理临时产物与进程 → `restore` 恢复全部状态；若 `restore` 自身抛错则将结果覆盖为 `restore_failed` 报错，确保上一次失败后可干净发起下一次导出。

---

## 9. 新增回归测试与全量构建结果

- **新增 / 扩展测试**：
  - `IrisTerrainCompatTest#simulatedIrisPresentDiagnosticsVerifyPositiveActiveAndRecoveryTransitions`（扩展）：验证 `UNOBSERVED -> SHADER_DISABLED -> SHADER_ACTIVE -> TRANSIENT_QUERY_FAILURE -> recoveryPending -> SHADER_ACTIVE`。
  - `SeasonExportReadinessTest#dir065_02_seasonRenderCompatReusesIrisDiagnosticsWithoutReflection`（扩展）：验证 `UNOBSERVED` 在 `SeasonRenderCompat` 摘要中的输出。
  - `SeasonExportReadinessTest#dir066_02_sodiumDiagnosticLoggingIsExactOnceAcrossConcurrentWorkersAndBothOrders`（新增）：验证流体先/后确认两种顺序及 8 线程 × 40 轮并发下一次性日志精确触发、绝不重复。
  - `SeasonExportReadinessTest#dir066_03_worldIdentityIsolationPreventsCrossWorldFluidSuppression`（新增）：验证不同 `World` 实例在相同维度键与坐标下互不误抑制。
- **全量构建**：`.\gradlew.bat test build --rerun-tasks` → **BUILD SUCCESSFUL**（2,794 总计 / 2,791 通过 / 0 失败 / 0 错误 / 3 既有 FFmpeg 跳过）。

---

## 10. 仍需真机验证的项目（`MANUAL_PENDING`）

1. **Vanilla / Sodium / Sodium+Iris（关光影）/ Sodium+Iris+BSL**：对比同一 1080p 冬季含容器建造+拆除+水体场景的预览与导出 MP4 画面一致性（无闪烁、无黑影、无玩家自身阴影、无 UI 泄漏）。
2. **透明通道导出（WebM `yuva420p` 与 PNG 序列）**：确认天空/雾效/云层被正确剥离、透明边缘无黑边、透明导出完成后立即恢复原版雾效，且紧接着进行普通 MP4 导出不会继承透明状态。
3. **导出中途世界退出与取消**：在导出进度 30%~50% 时直接“保存并退出到标题界面”，确认后台导出立即中止、无 FFmpeg 残留进程、重新进入存档后可正常再次导出。
4. **长视频 / 高分辨率（1440p 或 4K / 60FPS）**：开启任务管理器观察 JVM 堆与进程常驻内存是否平稳收敛、无持续增长。

---

## 11. 性能数据与测试环境

- 本阶段以稳定性与生命周期审计为主，未修改编码器像素通路或渲染调度算法，未新增独立性能基准。
- 全量测试套件构建环境：Windows / Java 21 / Gradle 9.9.4，2,794 项测试全量重跑（`--rerun-tasks`）耗时 **1m 8s**。

---

## 12. 已知限制与进入 B.3-F 条件判断

- **已知限制**：
  - 自动化测试覆盖状态机、并发日志、世界实例隔离、帧时间序列、就绪屏障、FFmpeg 进程桩与资源作用域，但**无法替代**真实 GPU + Iris + BSL 光影及真实 FFmpeg 二进制的画面像素验收（3 项真实 FFmpeg 集成测试在无系统 `ffmpeg` PATH 时跳过）。
  - `WeatherFogController` 保持历史禁用状态（按约束未重新启用）。
- **是否具备进入 B.3-F（渲染子系统最终回归与阶段封板）条件**：
  - 代码侧 `DIR-066-01` 至 `DIR-066-08` 已全部完成审计、定点修复与 2,794 项全量构建验证（0 失败）。
  - **已按要求停止在 B.3-E 收尾，等待独立代码审查与第十节真机验收通过后再进入 B.3-F。**
