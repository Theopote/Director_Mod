# Director — Phase 2.6.5.3-B.2-I 专项审查报告
## 长时间运行、资源生命周期与内存稳定性专项审查及优化

- **实际审查基线 Commit**：`dca8d2cd0dee0060728238b20af2a1467161156a`（与任务书参考基线一致）
- **构建命令**：`.\gradlew.bat test build --rerun-tasks`
- **构建结果**：`BUILD SUCCESSFUL in 1m 17s`（2,757 项测试完成，2,754 通过，0 失败，0 错误，3 跳过；新增 5 项 B.2-I 长时间稳定性与资源生命周期专项测试）

---

## 1. 任务项逐项结论总览（DIR-059-01 ~ DIR-059-10）

| 任务编号 | 任务名称 | 状态 | 结论说明 |
| :--- | :--- | :--- | :--- |
| DIR-059-01 | COW 事务正确性专项 | **FIXED** | 发现并修复两处多容器共享坐标/归属转移缺陷：1) `ContainerCheckpoint.visualBefore` 升级为 `VisualSnapshot(state, previousOwner)`，容器 B 覆写容器 A 的共享坐标后回滚可精确恢复 A 的状态与归属；2) `trackOwner` / `trackRenderOwner` 在归属转移时同步从旧归属者的 `positionsByOwner` / `renderPositionsByOwner` 移除过期引用，消除残留。 |
| DIR-059-02 | AnimationBase 扫描开销 | **FIXED** | 确认 `ContainerCheckpoint` 构造中遍历全局 `animationBaseByLevel` 在多容器并发下为 O(C × totalAnimatedBlocks)；新增轻量 `basePositionsByOwner` 归属索引，将检查点构造收敛为严格 O(当前容器自身动画基线数)，10 容器 × 200 动画块并发压力测试通过。 |
| DIR-059-03 | Section 生命周期与历史记录清理 | **FIXED** | 验证 `pruneSettledGenerationsIfNeeded()` 在同世界 20,000 次不同 Section 请求/排空后将 `requestedGeneration` 严格控制在 `<= 8,192` 且 `pending == 0`；补充 `switchWorld()` 时重置诊断计数与 `trackedGenerationCount()` 可观测方法。 |
| DIR-059-04 | 多活跃容器缓存预算 | **FIXED** | 复现并修复“两个同时活跃超预算片段互相淘汰抖动”缺陷：`enforceClipCacheLimit()` 改为两阶段淘汰（Pass 1 优先淘汰非活跃历史片段，Pass 2 仅在超出片段数量硬上限或无活跃播放头时淘汰），保证双活跃超预算片段 20 帧连续播放 0 次抖动重建，且离开活跃窗口后可正常回收。 |
| DIR-059-05 | Director 会话生命周期 | **PASS** | 核实 `ContainerPanel`、`TimelinePanel` 均对称 `addListener` / `removeListener`；`TimelineClipBlockController` 单例构造仅注册一次监听且 `observedModel` 切换/断连时移除旧监听；100 次逻辑会话开关回归验证所有缓存与未关闭事务均归零。 |
| DIR-059-06 | 工程生命周期 | **PASS** | 核实 `TimelineModel.commitRestoredState()` 触发 `project_restored` 清理撤销历史、`TimelineClipBlockController.setTimelineModel()` 裁剪旧工程派生缓存、播放头 `currentTime` 持久化并在重开时保持暂停（`playing = false`）、`ExportTimelineSnapshot.identity()` 不受播放头位置影响；100 次工程切换回归通过。 |
| DIR-059-07 | 容器删除与资源释放 | **PASS** | 核实 `ContainerManager.removeContainer()` 联动 `TimelineClipBlockController.cleanupCacheForContainer()` 与 `BlockVisualStateManager.clearOverridesFor(container)`，100 次创建→采样→删除循环后所有容器缓存、序列缓存、水位线、视觉状态、RenderEntry 与未关闭事务均归零且不影响兄弟容器。 |
| DIR-059-08 | GPU 与渲染资源生命周期 | **PASS** | 核实 `StaticSectionMeshRenderer.release()` 在渲染线程幂等关闭 `SectionGpuBufferCache`（64 MiB 上限）并清理 `OcclusionSurfaceRenderer` / `VoxelRenderer` 缓存，挂载于 `WorldRendererMixin.setWorld()`、`reload()` 与 `DirectorClient.CLIENT_STOPPING`。 |
| DIR-059-09 | 异步任务与线程生命周期 | **PASS** | 全仓核查全部 `ExecutorService` / `ScheduledExecutorService` 均为有界单线程或固定小线程池（`1`~`2` 线程或 `CPU/2`），无无界线程池；`WorldPlaySession.bump()`、服务端 latest-wins 目标替换与 `WholeContainerRenderSections` 世界/代数隔离防止过期结果写回。 |
| DIR-059-10 | 视频导出资源释放 | **PASS** | 核实 `VideoExportManager` 与 `FFmpegVideoEncoder` 在 `finally` 中确保关闭 `ExportTimelineSnapshot`、强杀 FFmpeg 进程（含 `ExportIoWatchdog` 超时守护）、关闭管道并复位状态；重复导出与异常恢复均不污染预览状态。 |

---

## 2. 已确认问题与修复前后对比

| 编号 | 源码路径与方法 | 修改前问题 | 修改后逻辑 |
| :--- | :--- | :--- | :--- |
| DIR-059-01 | `BlockVisualStateManager.java`：`recordVisualBeforeMutation`、`trackOwner`、`trackRenderOwner`、`rollback` | 1) 容器 B 覆写容器 A 的共享坐标后回滚，`visualBefore` 记录为 `null` 导致误删 A 的有效状态；2) 归属转移未清理旧 Owner 的 `positionsByOwner` / `renderPositionsByOwner`。 | 1) `visualBefore` 存储 `VisualSnapshot(state, previousOwner)`，回滚时精确恢复 `(previousState, previousOwner)`；2) 归属变更时同步从旧 Owner 索引移除 `key`。 |
| DIR-059-02 | `BlockVisualStateManager.java`：`basePositionsByOwner`、`ContainerCheckpoint`、`setAnimatedBlockState`、`beginTimelineFrame`、`clearOwnedKeys` | `ContainerCheckpoint` 构造遍历全局 `animationBaseByLevel` 筛选归属条目，多容器并发动画时复杂度随其他容器增长。 | 维护 `basePositionsByOwner` 归属索引，检查点仅遍历当前容器自身动画基线。 |
| DIR-059-03 | `WholeContainerRenderSections.java`：`switchWorld`、`trackedGenerationCount` | `switchWorld()` 未重置诊断累计计数，且缺少可观测的历史代数表大小接口。 | `switchWorld()` 同步归零诊断计数；新增 `trackedGenerationCount()` 用于长期运行有界断言。 |
| DIR-059-04 | `TimelineClipBlockController.java`：`collectActiveModelClips`、`enforceClipCacheLimit`、`evictClipSequenceEntry` | 两个同时活跃且总量超预算的片段（如 2×60 万）每帧互相淘汰对方，造成反复全量重建抖动。 | `enforceClipCacheLimit` 先淘汰不在当前播放窗口内的非活跃历史片段；同时活跃片段保留免抖动，离开活跃窗口后自动恢复可淘汰状态。 |

---

## 3. 资源所有权与生命周期清单

| 资源类别 | 持有者 | 线程约束 | 创建 / 替换 | 释放入口 | 异常 / 边界保护 |
| :--- | :--- | :--- | :--- | :--- | :--- |
| 派生动画缓存（容器/序列/可见性/渲染/水位线） | `TimelineClipBlockController` | Client Render | 首次采样 / 版本失效重建 | 容器删除监听、工程切换裁剪、断连 `clearAllCachesForSessionReset()` | LRU + 活跃保护 + 事务回滚 |
| 视觉状态 / RenderEntry / 动画基线 | `BlockVisualStateManager` | Client Render | `setBlockState` / `setAnimatedBlockState` / `addRenderEntry` | `clearOverridesFor` / `beginTimelineFrame` / `clearAll` / 维度切换 | COW `ContainerCheckpoint` 异常回滚 |
| Section 交接队列与代数表 | `WholeContainerRenderSections` | `synchronized` | `request` / `requestSection` | `drainAndUpload` / `pruneSettledGenerationsIfNeeded`(<=8192) / `reset` | 世界切换清空、Sodium 4 帧/250ms 宽限 |
| GPU 静态网格缓存（64 MiB） | `StaticSectionMeshRenderer` (`SectionGpuBufferCache`) | Client Render Thread | `build()` 按 Section 延迟上传 | `release()`（切世界/重载/退出游戏）、`remove()` LRU 淘汰 | 失败冷却退避、幂等 `gpu.close()` |
| 后台线程池 | `SelectionRenderer`(1), `MagicWandTool`(2), `SelectionBatchProcessor`(CPU/2), `ExportIoWatchdog`(1), `ActorLibrarySaveQueue`(1), `DirectorRuntimeResourcePack`(1) | Daemon Worker Threads | 静态或服务初始化 | 守护线程随进程退出；导出看门狗按任务 `close()` | 均有界，无无界池 |
| 视频导出进程与快照 | `VideoExportManager` / `FFmpegVideoEncoder` / `ExportTimelineSnapshot` | Export Worker + Client Render | 每次导出创建独立快照与 FFmpeg 进程 | `finally` 关闭快照、关闭管道、取消/超时 `destroyForcibly()` | 失败后自动复位可再次导出 |

---

## 4. 新增长期稳定性测试与断言（`LongRunningResourceLifecycleTest`）

文件：`src/test/java/com/director/timeline/playback/block/LongRunningResourceLifecycleTest.java`（5 项测试全部通过）：

1. `cowTransactionSharedCoordinatesOwnerTransferAndRollback`：验证空坐标回滚、共享坐标跨容器覆写回滚恢复原归属与状态、50 次反复归属转移无残留、未关闭事务在 `clearAll()` 时归零。
2. `ownerIndexedAnimationBaseCheckpointsScaleAcross10ConcurrentContainers`：验证 10 容器 × 200 动画块（全局 2,000 条 `animationBase`）并发建检查点与单容器回滚。
3. `sectionGenerationHistoryStaysBoundedAcross20kSectionsInSameWorld`：同世界 20,000 次不同 Section 请求+排空（不调用 `reset()`），断言 `pending == 0` 且 `trackedGenerationCount <= 8192`。
4. `twoSimultaneouslyActiveOverBudgetClipsDoNotThrashWhileInactiveClipsEvict`：测试预算 250 下双活跃片段（150+150=300 > 250）+ 历史片段 H（100），断言 H 被淘汰、A/B 连续播放 20 帧 0 次重建抖动、离开活跃窗口后可回收。
5. `longRunningStability10kTicks100Projects100Sessions100Containers`：执行 100 次容器增删、100 次工程切换（含播放头持久化与暂停恢复校验）、100 次会话开关与 10,000 次连续播放+导出循环，断言所有缓存/视觉状态/未关闭事务计数保持恒定或归零。

---

## 5. 实际修改文件清单

| 文件路径 | 变更说明 |
| :--- | :--- |
| `src/main/java/com/director/core/container/visibility/BlockVisualStateManager.java` | 完善 COW `VisualSnapshot(state, previousOwner)` 共享坐标回滚、归属转移清理旧索引、新增 `basePositionsByOwner` 消除全局 `animationBaseByLevel` 扫描及可观测计数方法。 |
| `src/main/java/com/director/core/animation/WholeContainerRenderSections.java` | `switchWorld()` 同步重置诊断计数，新增 `trackedGenerationCount()`。 |
| `src/main/java/com/director/timeline/playback/block/TimelineClipBlockController.java` | `enforceClipCacheLimit()` 实现活跃播放窗口保护 + 非活跃优先淘汰，消除双活跃超预算容器逐帧抖动。 |
| `src/test/java/com/director/timeline/playback/block/LongRunningResourceLifecycleTest.java` | 新增 B.2-I 长时间运行与资源生命周期回归测试套件（5 项测试）。 |

---

## 6. 尚未验证的真机与 GPU 行为

- 连续多次（如 10+ 次）打开/关闭 Director UI 与 ImGui 上下文重建后的原生内存（DirectBuffer / OpenGL VBO）占用趋势需真机长时间运行观察。
- 连续多次视频导出（含中途取消与失败重试）在真机 GPU 驱动与 FFmpeg 子进程退出下的资源释放表现需真机抽检。

---

## 7. 下一轮真机验收步骤

1. 连续打开/关闭 Director 20 次并反复使用左右键框选工具，确认无事件重复触发、无鼠标键位污染、无播放头归零。
2. 连续导出视频 3 次（含 1 次正常完成、1 次中途取消、取消后再导出 1 次），确认无残留 FFmpeg 进程且导出画面建造/拆除正常。
3. 在同一存档内连续创建、播放并删除多个大型容器，观察 `[Perf][TimelineClipBlockController]` 与 `[Perf][ContainerSections]` 缓存与 pending 计数保持平稳。

---

**阶段状态**：Phase 2.6.5.3-B.2-I 已完成全面审查、定向修复、长期稳定性回归测试与全量构建验证；**已停止扩大修改范围，等待外部代码审查与用户真机验收**。
