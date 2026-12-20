# Director Phase 2.6.5.3-B.3-B — Sodium 异步网格调度与渲染交接专项交付报告

- **审查基线 Commit**: `f2e4a56e7789f32ba27e4b5def8e5f4b064226a0`
- **验证目标**: Minecraft `1.21.10` / Fabric API `0.138.4+` / Sodium `0.7.3+mc1.21.10`
- **构建产物验证**: `.\gradlew.bat test build --rerun-tasks` → `BUILD SUCCESSFUL`（`build/libs/director-1.0.0.jar` 重映射字节码已通过 `javap` 核对）

---

## 1. Sodium 0.7.3 真实异步网格调用链（DIR-062-01）

通过直接反编译核对 `sodium-fabric-0.7.3+mc1.21.10.jar` 字节码，确认完整调用链与线程归属如下：

1. **脏区块重建请求（Client Render Thread）**：
   `WorldRenderer#scheduleChunkRender(int x, int y, int z, boolean important)` → `LevelRendererMixin` → `SodiumWorldRenderer#scheduleRebuildForChunk` → `RenderSectionManager#scheduleRebuild(int x, int y, int z, boolean important)`。
2. **任务创建与世界快照（Client Render Thread）**：
   `RenderSectionManager#submitSectionTasks` → `RenderSectionManager#createRebuildTask(RenderSection section, int frame)`：在渲染线程快照 `LevelSlice` 并构造 `ChunkBuilderMeshingTask(section, frame, ...)`（`frame` 即 `BuilderTaskOutput.submitTime`）。
   - **关键同步语义**：`createRebuildTask` 执行于渲染线程且早于工作线程启动，因此此时 Director 的 `requestedGen` 即该网格任务所看到的精确抑制版本。
3. **后台网格生成（Sodium `Chunk Render Task Executor` Worker Threads）**：
   `ChunkBuilderMeshingTask#execute(ChunkBuildContext, CancellationToken)` → 调用 `BlockRenderer#renderModel`、`BlockOcclusionCache#shouldDrawSide`、`DefaultFluidRenderer#render`、`LightDataAccess#compute` 与 `ChunkOcclusionDataBuilder#markClosed`，产出 `ChunkBuildOutput`。
4. **过期过滤、GPU 上传与可渲染激活（Client Render Thread）**：
   `RenderSectionManager#uploadChunks()` → `RenderSectionManager#processChunkBuildResults(ArrayList<BuilderTaskOutput>)`：
   - 先调用 `filterChunkBuildResults` 丢弃过期/已释放/被覆盖的旧结果；
   - 再调用 `RenderRegionManager#uploadResults(CommandList, Collection)` 上传 GPU 顶点与索引缓冲；
   - 遍历已接受的结果调用 `updateSectionInfo(RenderSection, BuiltSectionInfo)`（同步处理非空网格与拆除后的空网格 `BuiltSectionInfo.EMPTY`，更新 `renderableSectionTree`）；
   - 最后在同一循环尾部调用 **`RenderSection#setLastUploadFrame(output.submitTime)`**。
5. **卸载与销毁（Client Render Thread）**：
   `RenderSectionManager#onChunkRemoved(int, int)` → `onSectionRemoved(int x, int y, int z)`；世界切换或重载时调用 `RenderSectionManager#destroy()`。

---

## 2. DIR-062-01 至 DIR-062-11 逐项结论

| 编号 | 开发任务 | 状态 | 性质 | 核心结论 |
|---|---|---|---|---|
| `DIR-062-01` | Sodium 异步渲染调用链审查 | **PASS** | 架构核验 | 已基于 `sodium-fabric-0.7.3+mc1.21.10.jar` 字节码确认完整调用链、线程归属、空网格与卸载入口。 |
| `DIR-062-02` | 脏区块单帧调度预算 | **FIXED** | 确认缺陷 | `WholeContainerRenderSections#drainSodiumDirtySections` 改为双约束有界调度（数量预算：预览 16 / 导出 32；时间预算：2 ms），超预算保留余项并计数 `schedulingBudgetExhausted`，保留回调异常重入队。 |
| `DIR-062-03` | 调度优先级与防饥饿机制 | **FIXED** | 确认缺陷 | 3 级桶选（零全队列排序）：Tier 0（导出/防饥饿 >= 150ms，`important=true`）> Tier 1（相机 5 个 Section 内，`important=true`）> Tier 2（远景背景 FIFO，`important=false`），不再无差别将全部区块标为 `important=true`。 |
| `DIR-062-04` | Section Generation 版本管理 | **FIXED** | 确认缺陷 | 统一 `SodiumSectionState` 维护 `world`、`sessionEpoch`、`requestedGen`、`submittedGen`、`inFlightTaskGenByFrame(submitFrame -> meshGen)`、`readyGen`，乱序旧结果无法提前确认新版本。 |
| `DIR-062-05` | 真实网格就绪确认 | **FIXED** | 确认缺陷 | 新增可选 `SodiumRenderSectionManagerMixin` + `SodiumRenderSectionMixin` 关联 `createRebuildTask` 与 `setLastUploadFrame`，覆盖非空与拆除空网格；未知 Sodium 版本自动降级至 4 帧 / 250ms 估计就绪并独立统计 `estimatedReadyCount`。 |
| `DIR-062-06` | 虚拟与真实方块无缝交接 | **PASS** | 架构保护 | `isSectionPending` 严格要求 `!dirtyQueued && readyGen >= requestedGen`，在最新网格上传就绪前保留临时覆盖，同时 1.5s 安全超时防止远景被剔除 Section 死锁。 |
| `DIR-062-07` | 快速拖动与反向播放 | **PASS** | 回归验证 | 同 Section 重复请求按最新 Generation 合并，旧任务乱序完成计入 `staleResultsDiscarded` 且不解除新版本等待。 |
| `DIR-062-08` | 视频导出场景就绪屏障 | **FIXED** | 潜在风险 | `VideoRenderPipeline#awaitScene` 在普通、透明背景、深度与高级导出路径中统一受 `WholeContainerRenderSections#pendingCount > 0` 门控，并记录 `exportSceneWaitMs`。 |
| `DIR-062-09` | 异步任务生命周期与资源清理 | **FIXED** | 潜在风险 | `TimelineClipBlockController#clearAllCachesForSessionReset` 推进 `sessionEpoch`；`onSodiumSectionUnloaded` / `onSodiumRendererDestroyed` / `reset` 清理状态并释放 `ClientWorld` 引用；已就绪记录在 8,192 上限内有界回收。 |
| `DIR-062-10` | 本地玩家隐藏回归 | **PASS** | 回归补充 | 抽离 `LocalPlayerSuppressionPolicy` 并新增 `LocalPlayerSuppressionRegressionTest`，验证 Director/导出隐藏、演员保留、退出/取消恢复及复用 `EntityRenderState` 清理。 |
| `DIR-062-11` | 性能诊断与完整回归测试 | **PASS** | 验证交付 | 补齐全部 15 项诊断字段与 5 秒节流日志；完成 1 万 / 5 万 / 10 万方块多预算同口径基准与确定性乱序/卸载/超时/跨世界测试。 |

---

## 3. 修改文件清单与原因

- [SodiumRenderSectionAccess.java](file:///d:/development/DC/director/src/main/java/com/director/compat/SodiumRenderSectionAccess.java)、[SodiumRenderSectionMixin.java](file:///d:/development/DC/director/src/main/java/com/director/mixin/sodium/SodiumRenderSectionMixin.java)、[SodiumRenderSectionManagerMixin.java](file:///d:/development/DC/director/src/main/java/com/director/mixin/sodium/SodiumRenderSectionManagerMixin.java)：可选 Sodium 0.7.3 任务创建、GPU 上传完成、Section 卸载与渲染器销毁回调。
- [SodiumRenderCompatState.java](file:///d:/development/DC/director/src/main/java/com/director/compat/SodiumRenderCompatState.java)、[DirectorMixinPlugin.java](file:///d:/development/DC/director/src/main/java/com/director/mixin/DirectorMixinPlugin.java)、[director.client.mixins.json](file:///d:/development/DC/director/src/main/resources/director.client.mixins.json)：注册并校验新增的两个可选 Sodium Mixin（`sectionManagerApplied` / `uploadAckApplied`）。
- [WholeContainerRenderSections.java](file:///d:/development/DC/director/src/main/java/com/director/core/animation/WholeContainerRenderSections.java)：升级为统一 Generation 状态机、有界分级调度、上传确认/估计就绪双轨与 15 项完整诊断。
- [WorldRendererMixin.java](file:///d:/development/DC/director/src/main/java/com/director/mixin/WorldRendererMixin.java)：接入有界分级调度（传入相机 Section 坐标与导出模式）与更新 5 秒节流诊断日志。
- [TimelineClipBlockController.java](file:///d:/development/DC/director/src/main/java/com/director/timeline/playback/block/TimelineClipBlockController.java)：导出期抑制变化标记 `exportPriority = true`；会话重置时调用 `advanceSessionEpoch()`。
- [VideoRenderPipeline.java](file:///d:/development/DC/director/src/main/java/com/director/export/video/VideoRenderPipeline.java)：统一全部导出路径的 `WholeContainerRenderSections` 就绪屏障与 `exportSceneWaitMs` 采样。
- [LocalPlayerSuppressionPolicy.java](file:///d:/development/DC/director/src/main/java/com/director/client/LocalPlayerSuppressionPolicy.java) / [VideoExportEntitiesMixin.java](file:///d:/development/DC/director/src/main/java/com/director/mixin/VideoExportEntitiesMixin.java)：抽离纯逻辑策略支持单元测试回归。
- 测试：[SodiumAsyncMeshHandoffTest.java](file:///d:/development/DC/director/src/test/java/com/director/core/animation/SodiumAsyncMeshHandoffTest.java)、[LocalPlayerSuppressionRegressionTest.java](file:///d:/development/DC/director/src/test/java/com/director/mixin/LocalPlayerSuppressionRegressionTest.java)。

---

## 4. 调度预算基准数据（DIR-062-02 / DIR-062-11）

预热条件：2,000 方块请求 + 单次 `budget=16 / 2ms` 排空。测量范围：`WholeContainerRenderSections` 入队合并与按帧有界排空调度耗时（不含 Sodium GPU 实际上传耗时）：

| 方块规模 | 预算（Section/帧） | 入队耗时（ms） | 合并重复请求数 | 实际提交 Section | 排空帧数 | 调度总耗时（ms） |
|---:|---:|---:|---:|---:|---:|---:|
| 10,000 | 8 | 7.59 | 22,914 | 144 | 18 | 2.009 |
| 10,000 | 16 | 14.80 | 22,914 | 144 | 9 | 0.872 |
| 10,000 | 32 | 6.61 | 22,914 | 144 | 5 | 0.554 |
| 50,000 | 8 | 42.20 | 73,674 | 144 | 18 | 1.531 |
| 50,000 | 16 | 33.02 | 73,674 | 144 | 9 | 0.768 |
| 50,000 | 32 | 33.92 | 73,674 | 144 | 5 | 0.658 |
| 100,000 | 8 | 70.62 | 136,836 | 144 | 18 | 1.204 |
| 100,000 | 16 | 77.48 | 136,836 | 144 | 9 | 2.118 |
| 100,000 | 32 | 79.42 | 136,836 | 144 | 5 | 0.453 |

**默认值依据**：预览默认 `16 Section / 2ms`（在 9 帧内平滑排空 10 万方块对应的 144 个 Section，单帧调度均值 `< 0.25 ms` 且避免一次性挤爆 Sodium 队列）；导出模式默认 `32 Section / 2ms`（加速单帧收敛，5 帧完成 144 个 Section 提交）。

---

## 5. 自动化测试与 remapJar 验证

- **测试总数**: `2,784`（通过 `2,781` / 失败 `0` / 错误 `0` / 跳过 `3`）
- **跳过项**: 仅既有 3 项 `FFmpegVideoEncoderIntegrationTest`（依赖外部系统 PATH 中的 `ffmpeg` 环境门控）。
- **重映射契约验证**：`javap -cp build/libs/director-1.0.0.jar -p` 已核对 `SodiumRenderSectionMixin`（`chunkX/Y/Z:I`、`setLastUploadFrame(I)V`、`delete()V`）与 `SodiumRenderSectionManagerMixin`（`level:Lnet/minecraft/class_638;`、`createRebuildTask`、`onSectionRemoved(III)V`、`destroy()V`）全部精确匹配 Sodium 0.7.3。

---

## 6. 未完成的 GPU 真机验收（`MANUAL_PENDING`）与后续边界

- `MANUAL_PENDING`：在 Sodium 0.7.3 + Iris 1.9.7 + BSL v10.1.9 实机中验证 `[Perf][ContainerSections]` 输出 `ackActive=true`、`ack > 0`、`timeouts=0`，以及快速拖动、多容器并发、大型容器导出与退出 Director 后第三人称玩家阴影恢复。
- **已知限制**：`RenderSection#setLastUploadFrame` 确认 GPU 缓冲已提交至 OpenGL 命令流且 `renderableSectionTree` 已更新（与 Sodium 自身渲染管线同步），但不做 `glFinish` 阻塞；未知 Sodium 版本若签名变化则自动回退到 4 帧 / 250ms 估计就绪并明确记录 `estimatedReadyCount`。
- **下一阶段（待验收后启动）**：B.3-C Iris 与光影渲染兼容专项（本轮未提前实施）。
