# Phase 2.6.5.3-B.3-G 交付报告：渲染系统生命周期最终闭环与基线冻结

## 1. 基线与构建概览（Before / After）

- **阶段编号**：Phase 2.6.5.3-B.3-G（Final Lifecycle Closure & Render Baseline Freeze）
- **审查基线（Before）**：`e9705c345e212348bf81365660055f0b86c3840f`
- **当前状态（After）**：本地工作区包含本次 3 个生产文件、2 个测试文件及本交付报告，尚未推送远端（提交后补录最终 SHA）
- **全量验证命令**：`.\gradlew.bat test build --rerun-tasks`
  - **Build result**：`BUILD SUCCESSFUL`（1m 3s）
  - **Total tests**：`2,803`（较基线 2,798 新增 5 项回归测试）
  - **Passed**：`2,800`
  - **Failed**：`0`
  - **Errors**：`0`
  - **Skipped**：`3`（既有 `FFmpegVideoEncoderIntegrationTest`，因测试环境无外部 `ffmpeg` PATH 而跳过；真实 GPU 渲染表现属人工实机验收项）

---

## 2. DIR-068-01 至 DIR-068-04 逐项审查结论

| 编号 | 优先级 | 审查项 | 状态 | 核心结论 |
| --- | --- | --- | --- | --- |
| `DIR-068-01` | P1 | 延迟重渲染任务世界隔离 | **FIXED** | `TimelineSeasonController#flushRerender()` 延迟任务绑定创建时的 `ClientWorld`、`WorldRenderer` 与既有 `WorldPlaySession.currentGeneration()`；执行前校验三者一致性，过期任务直接丢弃且不污染新会话状态。 |
| `DIR-068-02` | P1 | 重渲染请求生命周期 | **FIXED** | 将单一 `rerenderPending` 拆分为 `rerenderRequestedGeneration` / `rerenderEnqueuedGeneration` / `rerenderDispatchedGeneration`；仅在重建实际执行成功后推进 `dispatched`，防止提前清零、防止旧任务清除新请求、支持重复入队合并与失败重试，并接入 `SeasonWorldEffects#awaitTerrain()`。 |
| `DIR-068-03` | P2 | Sodium 重渲染范围审查 | **VERIFIED_NO_CHANGE** | 核查 `RERENDER_THROTTLE_MS=100` 节流、新增加的 `rerenderEnqueuedGeneration` 合并与 Sodium `scheduleBlockRenders` 视距覆盖；无性能劣化证据前不擅自缩小刷新半径，避免回退为 16×16 区块斑块。 |
| `DIR-068-04` | P2 | 稳定帧边界与测试真实性 | **FIXED** | `SeasonWorldEffects#terrainChanged()` 将 `lastSettleDecrementRenderFrame` 绑定到当前 `renderFrameCounter`（而非 `-1L`），杜绝同帧中途触发的新请求消费尚未完成的当前帧；删除重复的 `decrementSettleFramesForTest`，统一生产与测试共用 `decrementSettleFramesOncePerRenderFrame(boolean)`。 |

---

## 3. 真实文件路径、方法名称与调用链

1. **季节延迟重渲染生命周期（`DIR-068-01` / `DIR-068-02`）**：
   - `WorldPlaySession#currentGeneration()` / `bump()`（`src/main/java/com/director/client/WorldPlaySession.java`）：`DirectorClient` 在 `DISCONNECT` 与 `CLIENT_STOPPING` 递增会话代次。
   - `TimelineSeasonController#setCurrentSample()` → `markRerenderRequested()`（递增 `rerenderRequestedGeneration`）→ `SeasonWorldEffects#terrainChanged()` → `flushRerender(false)`。
   - `TimelineSeasonController#flushRerender(boolean force, RerenderDispatchHost host, long nowMs)`：
     - 校验 `requested > dispatched`、`requested > enqueued`（同代合并）与 `100ms` 节流；
     - 捕获 `expectedWorld`、`expectedRenderer`、`expectedSession = WorldPlaySession.currentGeneration()` 与 `requestGen`；
     - 置 `rerenderEnqueuedGeneration = requestGen`（此时 `hasPendingRerender()` 仍为 `true`）；
     - 渲染线程执行 `rebuild`：校验 `session / world / renderer` 一致 → 执行 `reloadColor()` + Vanilla/Sodium 重建 → 成功后仅当 `requestGen > rerenderDispatchedGeneration` 推进 `dispatched`（绝不覆盖更新的 `requestGen + 1`）；异常时回退 `enqueued = dispatched` 允许下次重试。
   - `SeasonWorldEffects#awaitTerrain()` → `TimelineSeasonController.getInstance().flushRerender(true)` → 将 `TimelineSeasonController.getInstance().hasPendingRerender()` 纳入 `seasonPending`。
2. **稳定帧计数唯一消费（`DIR-068-04`）**：
   - `WeatherWorldRendererMixin#director$sampleWeatherParticles()`（`WorldRenderer#render` HEAD）→ `SeasonWorldEffects#tick()`（递增 `renderFrameCounter`）→ `decrementSettleFramesOncePerRenderFrame(settled(client))`。
   - `VideoRenderPipeline#awaitScene()`（`GameRenderer#renderWorld` TAIL / `onGeometryRendered`）→ `SeasonWorldEffects#awaitTerrain()` → `decrementSettleFramesOncePerRenderFrame(settled(client))`。
   - 帧中任何时刻调用 `SeasonWorldEffects#terrainChanged()` 均置 `settleFrames = 2` 且 `lastSettleDecrementRenderFrame = renderFrameCounter`，保证当前未完成帧不可消费新稳定窗口。

---

## 4. 修改前后行为差异

| 场景 | 修改前（`e9705c3`） | 修改后（B.3-G） |
| --- | --- | --- |
| 世界切换 / 断连快进时延迟重渲染执行 | `rebuild` 直接操作当前 `client.world` 与 `client.worldRenderer`，可能刷新新世界 | 校验 `WorldPlaySession`、`ClientWorld`、`WorldRenderer` 三重身份，过期任务直接丢弃且不清除新会话请求 |
| 非渲染线程入队但尚未执行 | `rerenderPending` 入队前即置 `false`，`awaitTerrain` 无法感知未执行的入队任务 | `hasPendingRerender()` 在实际执行完成前保持 `true`，且纳入 `awaitTerrain()`；同代重复调用自动合并 |
| 旧任务执行期间产生新季节请求 | 旧任务已完成清零，可能丢失或提前结束 | `dispatched` 仅推进至旧 `requestGen`，`requested > dispatched` 保持 `true`，下一次 flush 继续调度新请求 |
| 重建执行抛异常 | `rerenderPending` 已清零，刷新请求永久丢失 | 捕获异常并回退 `enqueued = dispatched`，保持待刷新状态以便重试 |
| 同帧 `tick() -> terrainChanged() -> awaitTerrain()` | `terrainChanged()` 重置 `lastSettleDecrementRenderFrame = -1L`，同帧再次扣减 `settleFrames` | `terrainChanged()` 绑定 `lastSettleDecrementRenderFrame = renderFrameCounter`，同帧 `awaitTerrain()` 不再消费未完成帧 |
| 稳定帧单元测试 | `decrementSettleFramesForTest` 复制生产 `if` 条件 | 直接调用生产方法 `decrementSettleFramesOncePerRenderFrame(boolean)` |

---

## 5. 未修改项目的理由（`VERIFIED_NO_CHANGE`）

- **`DIR-068-03`（Sodium `scheduleBlockRenders` 范围）**：
  - 视距 `rd = clamp(viewDistance, 2, 32)`、`blockRadius = (rd + 1) << 4` 与原版 `BuiltChunkStorage` 覆盖半径一致，且 Sodium 内部会自动跳过未加载/空区段；
  - 现有 `RERENDER_THROTTLE_MS = 100ms` 节流配合 `DIR-068-02` 的同代请求合并已限制拖动期间的提交频率，且停止拖动后由 `SeasonWorldEffects#tick()` 自动补刷最终状态；
  - 在没有实际性能瓶颈证据前缩小范围会重新引入 16×16 边界季节斑块风险，因此保留现有覆盖半径。

---

## 6. 新增测试与实际断言

| 测试类 | 测试方法 | 覆盖编号 | 实际断言 |
| --- | --- | --- | --- |
| `TimelineSeasonRerenderLifecycleTest` | `dir068_01_worldSwitchDiscardsStaleQueuedRebuildWithoutTouchingNewWorld` | `DIR-068-01` | 切至 `worldB` 后执行 `worldA` 队列任务：`rebuiltWorlds` 为空，`hasPendingRerender()` 收敛为 `false`。 |
| `TimelineSeasonRerenderLifecycleTest` | `dir068_01_disconnectAndFastReentryDiscardsPriorSessionTaskAndPreservesNewSessionRequest` | `DIR-068-01` | 递增 `sessionGen` 并发起新请求后，旧任务执行被丢弃且不清除新会话 `hasPendingRerender()`；新任务执行后仅重建 `newWorld` 并收敛。 |
| `TimelineSeasonRerenderLifecycleTest` | `dir068_02_enqueuedTaskStaysPendingCoalescesAndNeverClearsNewerRequest` | `DIR-068-02` | 同代重复 `flushRerender` 队列长度仍为 1；入队期间 `hasPendingRerender()==true`；新请求入队后旧任务完成仍保持 `hasPendingRerender()==true`，随后新请求被完整调度。 |
| `TimelineSeasonRerenderLifecycleTest` | `dir068_02_failedRebuildKeepsPendingAndRetriesCleanly` | `DIR-068-02` | `performRebuild` 抛异常后 `hasPendingRerender()` 仍为 `true`，下一次 flush 重试成功并收敛。 |
| `SeasonExportReadinessTest` | `dir068_04_midFrameTerrainChangedDoesNotConsumeInProgressRenderFrame` | `DIR-068-04` | 复现同帧 `tick() -> terrainChanged() -> awaitTerrain()`，直接调用生产方法 `decrementSettleFramesOncePerRenderFrame(true)`，断言同帧 `settleFrames` 保持 `2`，随后两个独立渲染帧依次降至 `1`、`0`。 |

---

## 7. 构建结果与性能影响

- **构建结果**：`.\gradlew.bat test build --rerun-tasks` → **`BUILD SUCCESSFUL`**（1m 3s），**2,803 总测试 / 2,800 通过 / 0 失败 / 0 错误 / 3 跳过**（既有外部 FFmpeg 集成测试）。
- **性能影响**：仅增加 3 个 `long` 代次比较与 1 次 `WorldPlaySession.currentGeneration()` `volatile` 读取，零对象分配（非入队路径）、无全局锁、无客户端线程阻塞等待，且同代重复请求合并进一步减少冗余排队。

---

## 8. 真机验收清单（`MANUAL_PENDING`）

1. **Sodium + Iris + BSL 季节切换与拖动**：连续拖动季节时间线并在夏↔冬间切换，确认无 16×16 区块斑块、停止拖动后视野内草地/树叶颜色完整更新。
2. **季节切换期快速切存档 / 断连重进**：触发季节色调刷新后立刻退出存档并快速重进，确认日志零异常、无旧世界残留刷新。
3. **冬季容器建造 + 拆除视频导出**：在 Sodium + Iris + BSL 下完整导出含季节色调过渡的片段，确认无超时、无浮空雪、无新刷原生怪物、退出恢复干净。

---

## 9. 剩余风险与渲染基线冻结建议

- **剩余已知非阻塞风险**：
  - 32 区块极端视距下快速拖动季节滑块时，Sodium 全视距重建开销取决于显卡与 CPU 线程数（受 100ms 节流与同代合并约束，后续如有实机性能数据再专项评估）；
  - 冬季大面积虚拟积雪在光影下的预览耗时（约 60–75ms）属后续性能专项；
  - 3 项外部 FFmpeg 集成测试与 GPU 像素级光影验证依赖真实运行环境。
- **渲染基线冻结建议**：
  - `DIR-068-01` 至 `DIR-068-04` 全部闭环，2,800 项自动化测试全通过。**建议正式结束 Phase 2.6.5.3-B.3 渲染兼容专项，以本次 B.3-G 为最终冻结基线**。
  - **已按要求停止在 B.3-G**，等待独立代码审查与真机验收确认后再进入后续时间线/编辑专项。
