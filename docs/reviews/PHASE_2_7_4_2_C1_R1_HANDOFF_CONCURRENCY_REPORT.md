# Phase 2.7.4.2-C.1-R1 交付报告：工程交接屏障并发安全与异常路径加固

- **阶段编号**：Phase 2.7.4.2-C.1-R1（并发安全与异常路径小范围加固）
- **开发基线**：`9a89268aed61008832d9cda225d83c4a4d7502b6`（C.1 主体交付；C.0.1 已 6/6 真机验收通过并冻结）
- **全量构建验证**：`.\gradlew.bat test build --rerun-tasks` → **`BUILD SUCCESSFUL in 3m 46s`**
- **全量测试结果**：**497** suites / **3,079** tests：**3,076 passed / 0 failed / 0 errors / 3 skipped**（3 项为既有 FFmpeg 集成跳过项）
- **本轮新增 C.1-R1 确定性测试**：`Phase2742C1R1HandoffConcurrencyTest` **10 / 10 passed**（全部使用 `CountDownLatch` / `Future.get`，零 `Thread.sleep`）
- **边界声明**：本轮仅完成 C.1-R1 加固并在此停止，**未进入 C.2**，**未冻结 Phase 2.7.4.2**。

---

## 1. 各风险是否实际成立（实证复核结论）

| 编号 | 风险描述 | 是否实际成立 | 复核与处理结论 |
|---|---|---|---|
| **C1-R01-A** | 服务端已进入 `tick()` 旧任务循环时建立 `HANDOFF_RESERVED`，旧任务可能继续执行世界写入或调用 `task.finish()` 清理快照 | **成立（P0，已修复）** | 原 `tick()` 仅在入口检查一次 `isWorldMutationBlocked()`，已进入 `preparations` / `submittedTargets` / `processPendingTasks` / `VisibilityTask.process` / `TimelineVisibilityWork.process` 的循环会继续写入并可能执行 `task.finish()`。已在全部内部循环与 `task.finish()` 前增加无锁 `volatile` 门禁检查，零阻塞、零每方块锁。 |
| **C1-R01-B** | `timelineWork` 在工程替换后按 `UUID` 查询 `ContainerManager`，可能解析到新工程同 UUID 容器 | **成立（P0，已修复）** | 原 `tick()` 第 345 行调用 `DirectorServices.get().containers().getContainer(containerId)`。新增 `timelineWorkContainers` 在入队时绑定源 `Container` 实例，不再于交接窗口按 UUID 误解析到新工程容器。 |
| **C1-R01-C** | 非容器写入命令（`PlaceVoxelCommand`）仅在客户端入口检查交接门禁，已排队的 `server.submit(work)` 仍可在服务端执行 | **成立（P1，已修复）** | 原 `LocalWorldEdit.run(...)` 未在服务端 `work` 内二次检查。已在 `LocalWorldEdit.run(...)` 入口与服务端 `work` 执行前双重检查 `isWorldMutationBlocked()`，同时覆盖 `PlaceVoxelCommand` 与 `DeleteWorldBlocksCommand`。 |
| **C1-R02** | `ProjectLoadTransaction` Stage 3.5（`captureRestoreDescriptors`）与 `TimelinePanel.resetWorkspace` 位于 `try/finally` 之外，异常时泄漏 `TRANSACTION_ACTIVE` / `HANDOFF_RESERVED` / 事务日志 | **成立（P1，已修复）** | 已在 `ProjectLoadTransaction` Stage 3.5 与 Stage 5、`TimelinePanel.resetWorkspace` 补齐完整 `try/catch` 保护：提交前异常释放锁、屏障、清理 `IN_PROGRESS` 日志并恢复播放态；`COMMITTED` 后提交异常转入 `WORLD_RESTORE_DEGRADED` 且绝不回滚已提交文件。 |
| **C1-R03** | 交接期间退出世界，`resetOnWorldDisconnect` 仅清理内存态交接屏障，无法持久化旧存档剩余未恢复方块 | **成立（P1，按要求归入 C.2）** | 本轮不提前实现 C.2 持久化协议，第 8 节明确记录清理范围、丢失边界与 C.2 最小持久化需求，并通过 `C1R1-T09` 显式验证。 |
| **C1-R04** | C.1 报告测试编号与原始任务书存在偏差 | **成立（文档偏差，已修正）** | 第 6 节按原始任务书逐项重建映射表并如实标注覆盖度与验证层级。 |

---

## 2. 线程所有权与同步时序（Happens-Before 证明）

1. **屏障可见性（Client → Server）**：`ProjectWorldHandoffCoordinator.currentState` 为 `volatile State`。客户端在模型替换前调用 `reserveHandoff(...)` 将其置为 `HANDOFF_RESERVED`；服务端在 `tick()` 入口、`preparations` / `submittedTargets` / `processPendingTasks` / `VisibilityTask.process` / `TimelineVisibilityWork.process` 每次迭代前、`task.finish()` 前、`runOnServer` 包装器内以及 `LocalWorldEdit.run` 服务端回调内读取该 `volatile` 字段，形成严格的 happens-before 可见性，**零客户端阻塞、零服务端阻塞、零每方块全局锁**。
2. **快照捕获与服务端单线程事件循环**：
   - 客户端在 Stage 3.5 调用 `captureRestoreDescriptors(...)` 读取 `Container.getBlockStore()`（底层为 `ConcurrentHashMap`）与不可变坐标副本，不会抛出 CME。
   - 服务端任何在 `HANDOFF_RESERVED` 生效前已写出的方块，均在单线程 `Server thread` 上先写入 `ContainerVisibilityService.snapshots`（`ConcurrentHashMap`），且在 `task.finish()` 前因 `isWorldMutationBlocked()` 门禁不会删除该快照。
   - 随后 `submitHandoffRestoreBatch(...)` 将 `beginHandoffDrainOnServer` 提交到同一 `Server thread` 队列；Minecraft 服务端事件循环保证 `beginHandoffDrainOnServer` 严格在任何进行中的 `tick()` 返回之后执行，从而无竞态地合并 `snapshots` + `persistentBlockStoreCopy`、清空旧工程全部 UUID 键控状态并进入 `HANDOFF_DRAINING`。
3. **非容器世界写入门禁分层核查**：
   - `DeleteWorldBlocksCommand` / `PlaceVoxelCommand`：客户端入口检查 + `LocalWorldEdit.run` 服务端 `work` 执行前二次检查（覆盖已排队回调）。
   - `PlaybackOrchestrator` / `PlaybackCommandsImpl`：客户端播放入口与每帧 `tick` 入口双重阻断并自动暂停播放。
   - `VideoExportManager`：`synchronized start(...)` 入口阻断。
   - `WorldSnapshotManager`：`restoreSnapshot()` 入口阻断。
   - `SeasonSnowManager` / `WaterFreezeManager`：客户端主线程 `tick(ClientWorld, Vec3d)` 入口阻断（二者均为客户端主线程同步驱动，与客户端 `reserveHandoff` 同线程，无跨线程竞态）。

---

## 3. 修改文件及方法

| 文件 | 修改方法 / 内容 | 行数变化 |
|---|---|---|
| `src/main/java/com/director/core/container/visibility/TimelineVisibilityWork.java` | `process(...)` 在入口及 Phase 1a / 1b / 2 / 3 循环内增加 `isWorldMutationBlocked()` 提前退出检查 | +14 / -1 |
| `src/main/java/com/director/core/container/visibility/ContainerVisibilityService.java` | 新增 `timelineWorkContainers` 绑定源容器；`tick()` / `processPendingTasks()` / `TimelinePreparation.process()` / `VisibilityTask.process()` 增加循环内与 `finish()` 前交接门禁检查；`clearActiveProjectStateLocked()` 同步清理 | +37 / -13 |
| `src/main/java/com/director/core/container/commands/LocalWorldEdit.java` | `run(...)` 入口及服务端 `work` 执行前增加 `isWorldMutationBlocked()` 门禁 | +3 / -0 |
| `src/main/java/com/director/persistence/ProjectLoadTransaction.java` | `CommitHooks` 新增 `beforeHandoffDescriptorCapture` / `beforeWorldRestoreHandoffSubmit`；Stage 3.5 与 Stage 5 完整异常保护（提交前清理锁/屏障/日志并恢复播放态；提交后转 `WORLD_RESTORE_DEGRADED`） | +51 / -18 |
| `src/main/java/com/director/ui/panels/TimelinePanel.java` | `resetWorkspace(boolean)` 补齐 `try/catch` 区分提交前失败（释放屏障与恢复播放态）与提交后失败（转入 `WORLD_RESTORE_DEGRADED`） | +55 / -26 |
| `src/test/java/com/director/persistence/Phase2742C1R1HandoffConcurrencyTest.java` | 新增 10 项确定性并发与异常路径回归测试（`C1R1-T01 ~ C1R1-T10`） | 新增文件 |

---

## 4. 并发与异常路径测试证据（`C1R1-T01 ~ C1R1-T10`）

| 编号 | 测试方法 | 同步机制 | 验证层级 | 结果 |
|---|---|---|---|---|
| C1R1-T01 | `c1r1T01_midLoopServerTaskStopsImmediatelyWhenHandoffBarrierIsReserved` | 双 `CountDownLatch` + `Future.get` | `MOCK_WORLD` | PASS（写完第 1 块即中止，剩余 5 块未写；交接批次精确恢复第 1 块为 `STONE`） |
| C1R1-T02 | `c1r1T02_concurrentDescriptorCaptureAndServerSnapshotMutationHasNoDataLossOrCME` | `CountDownLatch` + 双线程 `Future.get` | `MOCK_WORLD` | PASS（零 CME，40 块全部无损恢复至 `STONE`） |
| C1R1-T03 | `c1r1T03_timelineWorkUsesCapturedSourceContainerNeverResolvingReplacedSameUuidContainerB` | 确定性单步 `tick()` | `MOCK_WORLD` | PASS（替换同 UUID 容器至 `NETHER` 后，`timelineWork` 绝不解析或写入 `ReplacedB`） |
| C1R1-T04 | `c1r1T04_queuedWorldWriteCallbacksAndNonContainerMutatorsBlockedDuringHandoff` | 手动可控服务端队列 | `MOCK_WORLD` | PASS（已排队 `hide`/`restore` 回调零写入；`PlaybackOrchestrator` 与 `VideoExportManager` 均被阻断） |
| C1R1-T05 | `c1r1T05_descriptorCaptureExceptionCleansTransactionLockBarrierJournalAndRestoresPlayback` | `beforeHandoffDescriptorCapture` 注入异常 | `MOCK_WORLD` | PASS（释放 `TRANSACTION_ACTIVE`、`HANDOFF_RESERVED`、清理 tx 日志、恢复 `isPlaying=true`、后续切换成功） |
| C1R1-T06 | `c1r1T06_failureAfterBarrierBeforeCommittedRollsBackCleanlyWithoutWorldWrites` | `beforeContainerDiskWrite` 注入 `IOException` | `MOCK_WORLD` | PASS（完整回滚 A、释放锁与屏障、零世界写入） |
| C1R1-T07 | `c1r1T07_postCommitHandoffSubmitExceptionEntersDegradedWithoutRollingBackCommittedFiles` | `beforeWorldRestoreHandoffSubmit` 注入 `IOException` | `MOCK_WORLD` | PASS（不回滚已提交文件、释放 `TRANSACTION_ACTIVE`、返回 `okDegraded` 并进入 `WORLD_RESTORE_DEGRADED`） |
| C1R1-T08 | `c1r1T08_newProjectHandoffLifecycleProtectsPreCommitAbortAndPostCommitIrreversibility` | 状态机生命周期验证 | `MOCK_WORLD` | PASS（提交前 `abortBeforeCommit` 正常释放；提交后 `abortBeforeCommit` 拒绝解锁并转 `DEGRADED`） |
| C1R1-T09 | `c1r1T09_disconnectMidDrainPreventsCrossWorldPollutionAndDocumentsC2PersistenceBoundary` | 分帧截断 + `cleanupSessionOnDisconnect` | `MOCK_WORLD` | PASS（3/10 恢复后断连：新世界零写入；显式验证旧世界剩余 7 块仍为 `AIR` 的 C.2 边界） |
| C1R1-T10 | `c1r1T10_largeContainerRestoreRespectsPerTickBudgetWithoutStalling` | 10,000 方块 + `budget=500` | `MOCK_WORLD` | PASS（单 tick 写入 ≤ 500，多帧无阻塞收敛，10,000 方块全部恢复 `STONE`） |

---

## 5. 异常路径处理汇总

- **`reserveHandoff` 拒绝（返回 `-1`）**：清理 Stage 3 刚创建的 `IN_PROGRESS` 事务临时文件并释放 `TRANSACTION_ACTIVE`，返回明确阻断提示。
- **Stage 3.5 `captureRestoreDescriptors` 异常**：恢复 `prevPlaying` → `abortBeforeCommit` 释放 `HANDOFF_RESERVED` → 清理 `IN_PROGRESS` 事务日志与备份 → 释放 `TRANSACTION_ACTIVE` → 返回失败，原工程完整保留。
- **Stage 4 `COMMITTED` 前异常**：执行既有的 `performRollback`（保留原工程恢复保护标志与内存/磁盘状态）→ `abortBeforeCommit` 释放 `HANDOFF_RESERVED` → 释放 `TRANSACTION_ACTIVE`。
- **Stage 5 `COMMITTED` 后恢复提交异常**：绝不回滚已提交磁盘文件与内存新工程；调用 `markDegraded` 进入 `WORLD_RESTORE_DEGRADED` 并保留 `handoffDescriptors`；在 `finally` 中释放 `TRANSACTION_ACTIVE`，返回 `LoadResult.okDegraded(...)`。
- **`TimelinePanel.resetWorkspace` 异常**：通过 `committedReset` 标志严格区分提交前（恢复播放态 + `abortBeforeCommit`）与提交后（`markDegraded`，绝不调用 `abortBeforeCommit` 破坏保护）。

---

## 6. 修正后的原始 C.1 验收覆盖矩阵（C1-T01 ~ C1-T20）

| 原始场景 | 原始关注点 | 实际映射测试方法 | 覆盖状态 | 验证层级 |
|---|---|---|---|---|
| 原始 T01 | 同 UUID 同坐标交接 | `Phase2742C1WorldHandoffTest.c1T01` | 已覆盖 | `MOCK_WORLD` |
| 原始 T02 | 同 UUID 不同坐标交接 | `Phase2742C1WorldHandoffTest.c1T02` | 已覆盖 | `MOCK_WORLD` |
| 原始 T03 | 不同 UUID 重叠坐标严格顺序 | `Phase2742C1WorldHandoffTest.c1T03` | 已覆盖 | `MOCK_WORLD` |
| 原始 T04 | 建造中途切换工程 | `Phase2742C1WorldHandoffTest.c1T04` | 已覆盖 | `MOCK_WORLD` |
| 原始 T05 | 拆除/隐藏中途切换工程 | `Phase2742C1WorldHandoffTest.c1T05` | 已覆盖 | `MOCK_WORLD` |
| 原始 T06 | 已排队 `server.execute` 旧回调丢弃 | `Phase2742C1WorldHandoffTest.c1T06` + `C1R1-T04` | 已覆盖 | `MOCK_WORLD` |
| 原始 T07 | 恢复批次独立快照所有权 | `Phase2742C1WorldHandoffTest.c1T07` + `C1R1-T02` | 已覆盖 | `MOCK_WORLD` |
| 原始 T08 | 模型替换前预建立 `HANDOFF_RESERVED` | `Phase2742C1WorldHandoffTest.c1T08` + `C1R1-T01` | 已覆盖 | `MOCK_WORLD` |
| 原始 T09 | `COMMITTED` 前失败回滚并释放屏障 | `Phase2742C1WorldHandoffTest.c1T09` + `C1R1-T05/T06` | 已覆盖 | `MOCK_WORLD` |
| 原始 T10 | `COMMITTED` 后恢复失败不回滚并进 `DEGRADED` | `Phase2742C1WorldHandoffTest.c1T10_c1T11` + `C1R1-T07` | 已覆盖 | `MOCK_WORLD` |
| 原始 T11 | `DEGRADED` 不自动解锁写入/播放/导出/切换 | `Phase2742C1WorldHandoffTest.c1T10_c1T11` | 已覆盖 | `MOCK_WORLD` |
| 原始 T12 | 非阻塞分帧预算恢复与进度诊断 | `Phase2742C1WorldHandoffTest.c1T12` + `C1R1-T10` | 已覆盖 | `MOCK_WORLD` |
| 原始 T13 | 未加载区块等待不误报完成，加载后完成 | `Phase2742C1WorldHandoffTest.c1T13` | 已覆盖 | `MOCK_WORLD` |
| 原始 T14 | 独立 JSON 导入保留手动隐藏容器 | `Phase2742C1WorldHandoffTest.c1T14` | 已覆盖 | `MOCK_WORLD` |
| 原始 T15 | 交接期阻止重复切换工程 | `Phase2742C1WorldHandoffTest.c1T15_c1T16` | 已覆盖 | `MOCK_WORLD` |
| 原始 T16 | 交接期阻止播放与视频导出，完成后恢复 | `Phase2742C1WorldHandoffTest.c1T15_c1T16` + `C1R1-T04` | 已覆盖 | `MOCK_WORLD` |
| 原始 T17 | 跨世界/断连会话失效丢弃旧交接批次 | `Phase2742C1WorldHandoffTest.c1T17` + `C1R1-T09` | 已覆盖 | `MOCK_WORLD` |
| 原始 T18 | 多线程并发门禁与服务端分帧推进 | `Phase2742C1WorldHandoffTest.c1T18` + `C1R1-T01/T02` | 已覆盖 | `MOCK_WORLD` |
| 原始 T19 | 新建工程路径 / 跨会话回调与维度不可用 | `C1R1-T08`（新建工程）+ `c1T17`（跨会话）+ `c1T19`（缺失维度） | 已覆盖（拆分映射） | `MOCK_WORLD` |
| 原始 T20 | `LoadResult` 降级契约与 C.0.1 回归 | `Phase2742C1WorldHandoffTest.c1T20` + `Phase2742C01ProjectFileSafetyTest` | 已覆盖 | `MOCK_WORLD` |
| 真实世界综合 | 真实 Minecraft `ServerWorld` / 方块实体 NBT / 真区块卸载 | 见第 9 节真机验收清单 | 待真机验收 | `MANUAL_REQUIRED` |

---

## 7. 大型容器性能保护

- 全部循环内新增的 `ProjectWorldHandoffCoordinator.isWorldMutationBlocked()` 仅为单次 `volatile` 字段读取，不加锁、不分配对象。
- `C1R1-T10` 验证 10,000 方块容器在 `budget=500` 下分帧恢复，单 tick 写入严格 ≤ 500，无主线程阻塞。
- 此前实机日志验证 61,462 方块容器交接在约 1 秒（28 ticks）内完成，服务端单 tick 峰值 `maxTickMs=4.09ms`。

---

## 8. C1-R03 退出世界边界与 C.2 剩余风险

- **`resetOnWorldDisconnect()` 当前清理范围**：将 `ProjectWorldHandoffCoordinator` 内存态重置回 `ACTIVE`，清空 `currentHandoffId`、`failureReason`、`remainingRestoreData`；配合 `WorldPlaySession.bump()` 使 `ContainerVisibilityService.activeHandoffBatch` 在下一次 `tick()` 时被直接丢弃。
- **当前明确存在的 C.2 边界（零跨世界污染 ≠ 旧世界完整恢复）**：
  1. 若旧工程交接恢复进行到一半（如 10 万方块恢复 3 万后）玩家退出世界，剩余 7 万方块的内存 `HandoffRestoreBatch` 会丢失，旧存档中该 7 万方块会保持未恢复状态（`C1R1-T09` 已显式复现验证）。
  2. 服务端 `SERVER_STOPPING` 前若存在短暂窗口，也不应无界阻塞服务端关服；完整方案需由 C.2 通过持久化恢复日志承接。
- **C.2 最小持久化需求**：需按世界存档目录持久化 `pending_world_restore`（包含 `worldIdentity`、`dimensionKey`、`containerId`、`remainingPositions` 对应的原始 `BlockState` / 方块实体 NBT、失败原因与重试状态），并在下次进入同一世界时提供恢复重试 / 手动接管 UI。

---

## 9. 真机验收清单（`MANUAL_REQUIRED`）

1. 大型容器（>10,000 方块）建造/拆除动画播放中途触发打开另一工程，确认无卡死、无残缺方块、交接期间播放/导出被温和阻断并在完成后恢复。
2. 同坐标/重叠坐标双工程连续切换（A → B → A），确认包含箱子/告示牌等方块实体 NBT 的容器无状态丢失。
3. 远离旧容器使区块卸载后切换工程，确认不误报完成，飞回加载区块后自动恢复。
4. 交接恢复中途直接退出当前世界并进入另一个世界，确认新世界零跨存档方块污染。

---

## 10. 冻结模块保护证明

- 本轮仅修改 5 个生产文件（`TimelineVisibilityWork`、`ContainerVisibilityService`、`LocalWorldEdit`、`ProjectLoadTransaction`、`TimelinePanel`），**零修改** B.3 核心渲染管线、Sodium/Iris 兼容、容器动画视觉算法、音频、相机、视频导出核心算法、Schema v2 / Archive Format v2、紧凑序列化、B/B-R1 自动保存隔离及 C.0.1 工程文件安全逻辑。
- 全量 497 个测试套件（3,076 通过 / 0 失败 / 0 错误 / 3 FFmpeg 跳过）一次通过。
