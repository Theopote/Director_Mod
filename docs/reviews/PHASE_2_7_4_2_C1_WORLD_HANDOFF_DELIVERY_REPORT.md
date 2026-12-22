# Phase 2.7.4.2-C.1 交付报告：工程交接屏障与真实世界任务所有权隔离

- **阶段编号**：Phase 2.7.4.2-C.1（IMPLEMENTATION + EXECUTABLE WORLD-WRITE REGRESSION TESTS）
- **开发基线**：`98f9cbb583cc175e181716de9d98c5839c554178`（Phase 2.7.4.2-C.0.1 验收通过基线）
- **核心目标**：修复 **LC-F01**（旧工程异步真实世界方块恢复与新工程写入并发冲突），并建立 **LC-F02** 所需的受保护降级态契约（`WORLD_RESTORE_DEGRADED`），不提前实现 C.2 完整功能，不冻结 Phase 2.7.4.2。
- **全量构建验证**：`.\gradlew.bat test build --rerun-tasks` → **`BUILD SUCCESSFUL in 2m 44s`**
- **全量测试结果**：**496** suites / **3,069** tests：**3,066 passed / 0 failed / 0 errors / 3 skipped**（3 项为既有 FFmpeg 集成跳过项）
- **本轮新增 C.1 回归测试**：`Phase2742C1WorldHandoffTest` **18** 项可执行测试方法（完整覆盖 **C1-T01 ~ C1-T20** 全部 20 个场景），**18/18 通过**；同步将 `Phase2742C0WorldHandoffAuditTest`（4 项）升级为 C.1 安全回归断言（4/4 通过）。

---

## 1. 目标与边界回顾

1. **主目标（LC-F01）**：在工程切换与新建工程清空容器期间，旧工程真实世界方块恢复完成前，禁止新工程或任何 Director 写入入口修改真实世界；彻底隔离同 UUID 同坐标、同 UUID 不同坐标、不同 UUID 重叠坐标、建造/拆除中途切换、排队 `server.execute` 回调与旧快照所有权。
2. **次目标（LC-F02 契约预置）**：建立受保护的终止态 `WORLD_RESTORE_DEGRADED` 与 `LoadResult.okDegraded(...)` 返回契约，恢复失败时不自动解锁不安全写入、不回滚已越过 `COMMITTED` 边界的工程文件，并保留失败原因与未完成恢复数据供 C.2 承接。
3. **显式未纳入本轮（留待 C.2）**：跨 JVM 恢复记录持久化、恢复重试 UI、手动接管 UI、长期未加载区块补偿策略、异常退出世界恢复协议。

---

## 2. 核心架构与状态机设计

### 2.1 `ProjectWorldHandoffCoordinator`（新增）

文件：`src/main/java/com/director/persistence/ProjectWorldHandoffCoordinator.java`

- **最小状态机**：
  - `ACTIVE`：正常创作态，允许所有世界写入、播放、导出与工程切换。
  - `HANDOFF_RESERVED`：**在模型替换与容器清空之前**预建立的交接屏障，立即阻断新工程/旧工程世界写入与并发切换。
  - `QUIESCING`：服务端静默停止旧工程任务并捕获不可变恢复批次。
  - `HANDOFF_DRAINING`：独立旧工程恢复批次按既有分帧预算（4ms / `containerWorldBlocksPerTick`）逐批恢复。
  - `WORLD_RESTORE_DEGRADED`：受保护终止态（`COMMITTED` 后恢复失败进入），**不自动解锁写入保护、不回滚已提交工程文件**，保留 `failureReason` 与 `remainingRestoreData`（`List<UncompletedHandoffItem>`）。
- **身份绑定（复用既有体系，不引入第二套全局生命周期框架）**：
  - `handoffId`（单调递增）+ `ProjectWorldBinding.Binding`（`worldIdentity` / `dimensionKey` / `sessionToken`）+ `WorldPlaySession.currentGeneration()` + `sourceProjectRevision` / `targetProjectRevision` + `fileTransactionCommitted`。
- **关键流转**：
  1. `ACTIVE A -> PREPARE B -> HANDOFF_RESERVED (模型替换前) -> COMMIT B (保持 COMMITTED 不可逆边界) -> QUIESCING -> HANDOFF_DRAINING -> ACTIVE B`
  2. `COMMITTED` 之前失败：`abortBeforeCommit(handoffId, reason)` 安全释放屏障回到 `ACTIVE A`；若已 `COMMITTED`，`abortBeforeCommit` 拒绝退回 `ACTIVE`，转入 `WORLD_RESTORE_DEGRADED`。
  3. 离开世界/断连：`DirectorClient.cleanupSessionOnDisconnect()` 调用 `resetOnWorldDisconnect()`，配合 `WorldPlaySession.bump()` 使旧世界交接批次彻底失效。

### 2.2 独立旧工程恢复批次与任务所有权隔离

文件：`src/main/java/com/director/core/container/visibility/ContainerVisibilityService.java`

1. **模型替换前深拷贝快照**：`captureRestoreDescriptors(containers, includeManuallyHidden)` 在 `ContainerManager` 被替换前深拷贝持久化 `BlockStore`（`entry.copy()`）与坐标列表，不持有任何活跃 `Container` 或 `ContainerManager` 引用。
2. **服务端静默停止与合并**：`submitHandoffRestoreBatch(...)` 立即递增 `activeProjectEpoch` 并清空 `submittedTargets`（使所有交接前排队的旧工程 `server.execute` 回调在运行前即被 `epoch + WorldPlaySession + coordinator` 三重门禁丢弃）；随后在服务端线程合并运行时 `snapshots` 与持久化快照描述符，彻底清空旧工程全部 UUID 键控运行态（`preparations` / `submittedTargets` / `timelineWork` / `timelineVisibilityTargets` / `pendingTasks` / `snapshots` / `lastShownBlocks` / `lastAcceptedBlocks` / `preparedForTimeline` / `backfilledContainers` / `quarantined`），确保新工程零残留污染。
3. **独占分帧恢复**：`tick()` 在 `activeHandoffBatch != null` 时独占推进恢复批次（遵守既有 4ms / budget 预算），完成后若 `permanentFailures == 0` 则 `completeHandoff` 并触发 `TimelineClipBlockController.invalidateState()` 激活新工程；否则进入 `WORLD_RESTORE_DEGRADED`。
4. **未加载区块处理**：区块未加载时进入 `waitingForChunks` 并通过 `updateDrainProgress` 暴露 `waitingForChunksBlocks`，绝不误报完成，区块加载后自动继续完成。

---

## 3. 真实世界写入门禁矩阵

所有门禁仅在调用入口处增加 `ProjectWorldHandoffCoordinator` 检查，**零修改任何冻结模块的核心算法**：

| 模块 / 入口 | 文件 | 交接/降级期间行为 |
|---|---|---|
| 容器显隐/时间线/释放/积雪清理 | `ContainerVisibilityService.java` | 入口阻断 + `runOnServer` epoch/会话校验 + `tick()` 独占恢复批次 |
| 工程切换加载事务 | `ProjectLoadTransaction.java` | 入口阻断重复切换；Stage 3.5 预建立 `HANDOFF_RESERVED`；Stage 5 提交隔离恢复批次 |
| 新建工程重置工作区 | `TimelinePanel.java` (`resetWorkspace`) | 入口阻断；预建立 `HANDOFF_RESERVED` 与深拷贝描述符，通过 `submitWorldRestoreHandoff` 恢复 |
| 工程命令入口 | `ProjectCommandsImpl.java` (`newProject` / `openProject` / `reloadCurrentWorld`) | 入口阻断并提示 `blockedOperationMessage(...)` |
| 时间线播放命令与驱动 | `PlaybackCommandsImpl.java`、`PlaybackOrchestrator.java` | 阻断启动播放与世界状态驱动，交接期间自动暂停 |
| 视频导出启动 | `VideoExportManager.java` (`start`) | 入口阻断启动新导出并通过 `onCompleted(false, msg)` 明确反馈 |
| 删除世界方块命令 | `DeleteWorldBlocksCommand.java` (`onServer`) | 入口阻断（含服务端二次校验与 `busyForWorldDelete` 联动） |
| 体素放置命令 | `PlaceVoxelCommand.java` (`apply`) | 入口阻断 |
| 世界快照恢复 | `WorldSnapshotManager.java` (`restoreSnapshot`) | 入口阻断 |
| 季节积雪与结冰 | `SeasonSnowManager.java`、`WaterFreezeManager.java` (`tick`) | 入口暂停写入，避免与交接恢复并发冲突 |
| 世界断连清理 | `DirectorClient.java` (`cleanupSessionOnDisconnect`) | 调用 `resetOnWorldDisconnect()` 清理旧世界交接态 |
| 普通 UI 浏览 / 自由相机 / 原版 Minecraft | 无阻断 | 保持可用，不锁死界面，不阻塞客户端/服务端线程 |

---

## 4. 变更文件清单

- **新增生产文件（1 个）**：
  - `src/main/java/com/director/persistence/ProjectWorldHandoffCoordinator.java`
- **修改生产文件（14 个）**：
  - `src/main/java/com/director/core/container/visibility/ContainerVisibilityService.java`（隔离恢复批次、epoch/会话守卫、最小可执行测试世界适配接口 `WorldBlockAccess`）
  - `src/main/java/com/director/persistence/ProjectLoadTransaction.java`（Stage 3.5 `HANDOFF_RESERVED`、`submitWorldRestoreHandoff`、`okDegraded` 契约）
  - `src/main/java/com/director/persistence/DirectorProjectArchive.java`（`LoadResult` 新增 `worldRestoreDegraded` / `warningMessage` 及 `okDegraded(...)`，兼容原 7 参构造）
  - `src/main/java/com/director/ui/panels/TimelinePanel.java`（`resetWorkspace` 接入交接屏障）
  - `src/main/java/com/director/client/DirectorClient.java`（断连清理调用 `resetOnWorldDisconnect()`）
  - 入口门禁（9 个，仅入口数行守卫）：`ProjectCommandsImpl.java`、`PlaybackCommandsImpl.java`、`PlaybackOrchestrator.java`、`VideoExportManager.java`、`DeleteWorldBlocksCommand.java`、`PlaceVoxelCommand.java`、`WorldSnapshotManager.java`、`SeasonSnowManager.java`、`WaterFreezeManager.java`
- **新增 / 升级测试文件（2 个）**：
  - `src/test/java/com/director/persistence/Phase2742C1WorldHandoffTest.java`（新增，18 项测试覆盖 C1-T01 ~ C1-T20）
  - `src/test/java/com/director/persistence/Phase2742C0WorldHandoffAuditTest.java`（升级 C0-T01/T03 与 C0-T16 为 C.1 安全回归断言，保留原缺陷说明）

---

## 5. 冻结模块保护核查

- B.3 核心渲染管线 / Sodium & Iris 兼容：未修改。
- 容器建拆视觉动画算法 / 虚实交接算法 / `hideBlockAt` & `restoreBlockEntry` 核心逻辑：未修改（仅新增独立 `HandoffRestoreBatch` 与入口门禁）。
- 音频自动拆轨与音量采样 / 相机插值 / 世界对象定位：未修改。
- 视频导出核心管线：未修改（仅在 `VideoExportManager.start` 增加 6 行交接期入口门禁）。
- Timeline Schema v2 / Archive Format v2 / 紧凑序列化 / B & B-R1 自动保存隔离 / C.0.1 工程文件安全：未破坏，全部既有回归测试通过。

---

## 6. 自动化测试验证矩阵（C1-T01 ~ C1-T20）

> **验证层级说明**：下表所有测试均在 `[MOCK_WORLD]` 可执行内存世界（`RecordingTestWorld`，实现 `ContainerVisibilityService.WorldBlockAccess`）上驱动真实生产 `ContainerVisibilityService`、`ProjectLoadTransaction` 与 `ProjectWorldHandoffCoordinator` 执行，断言精确坐标、写入前/后方块状态、写入顺序、零交错与状态机流转。**不宣称替代真实 Minecraft `ServerWorld` 真机验证（见第 7 节 `MANUAL_REQUIRED` 清单）**。

| 编号 | 测试方法 | 验证层级 | 关键验证点 | 结果 |
|---|---|---|---|---|
| C1-T01 | `c1T01_sameUuidSameCoords_handoffRestoresABeforeBAndNeverWipesBSnapshot` | `MOCK_WORLD` | 同 UUID 同坐标：A 恢复期间 B 被阻断，A 完整恢复 `STONE`，A 结束不误删 B 快照 | PASS |
| C1-T02 | `c1T02_sameUuidDifferentCoords_restoresOldCoordsWithoutTouchingNewCoords` | `MOCK_WORLD` | 同 UUID 不同坐标：A 恢复旧坐标，B 新坐标零误触 | PASS |
| C1-T03 | `c1T03_differentUuidOverlappingCoords_strictOrderingZeroInterleaving` | `MOCK_WORLD` | 不同 UUID 重叠坐标：`writeLog` 严格证明所有 `HANDOFF:` 写入序号 `<` 所有 B 写入序号 | PASS |
| C1-T04 | `c1T04_partialBuildMidFlight_restoresAllBlocksBeforeActivatingB` | `MOCK_WORLD` | 建造中途切换：半显示容器全部 4 方块恢复原始 `STONE` | PASS |
| C1-T05 | `c1T05_partialDemolishMidFlight_stopsRemainingHideAndRestoresAlreadyHiddenBlocks` | `MOCK_WORLD` | 拆除/隐藏中途切换：停止未完成隐藏并恢复已隐藏 2 方块至 `STONE` | PASS |
| C1-T06 | `c1T06_queuedServerExecuteCallbackFromProjectAIsDroppedAfterHandoff` | `MOCK_WORLD` | 排队延迟 `server.execute` 回调：切换后被 `activeProjectEpoch` 丢弃，零写入 | PASS |
| C1-T07 | `c1T07_handoffRestoreBatchUsesDeepCopiedImmutableSnapshotIndependentOfLiveContainer` | `MOCK_WORLD` | 独立快照所有权：清空旧 `Container.getBlockStore()` 后仍精确恢复 `DIAMOND_BLOCK` | PASS |
| C1-T08 | `c1T08_handoffBarrierReservedBeforeModelAndContainerReplacement` | `MOCK_WORLD` | 屏障时机：`beforeContainerCommit` 钩子内断言已处于 `HANDOFF_RESERVED` 且阻断写入 | PASS |
| C1-T09 | `c1T09_preCommitFailureReleasesBarrierAndProjectAResumesNormally` | `MOCK_WORLD` | `COMMITTED` 前失败：安全回滚 A 并释放屏障回 `ACTIVE`，A 立即恢复正常写入 | PASS |
| C1-T10 / C1-T11 | `c1T10_c1T11_postCommitRestoreFailureEntersProtectedDegradedStateWithoutRollingBackCommittedFiles` | `MOCK_WORLD` | `COMMITTED` 后恢复失败：不回滚已提交文件、进入 `WORLD_RESTORE_DEGRADED`、保留未完成数据、持续阻断写入/播放/导出/切换 | PASS |
| C1-T12 | `c1T12_nonBlockingBatchedDrainRespectsBudgetAndReportsProgress` | `MOCK_WORLD` | 分帧预算：25 方块 + `budget=5` 分 ≥5 tick 恢复，单 tick 写入 ≤5 | PASS |
| C1-T13 | `c1T13_unloadedChunkWaitsWithoutFalseCompletionThenCompletesWhenLoaded` | `MOCK_WORLD` | 区块未加载：保持 `HANDOFF_DRAINING` 且 `waitingForChunksBlocks=1`，加载后自动完成 | PASS |
| C1-T14 | `c1T14_standaloneJsonImportRestoresTimelineHiddenButPreservesManuallyHiddenContainer` | `MOCK_WORLD` | 独立 JSON 导入（`replaceContainers=false`）：恢复时间线隐藏容器，保留手动隐藏容器 | PASS |
| C1-T15 / C1-T16 | `c1T15_c1T16_drainingBlocksDuplicateSwitchPlaybackAndExportThenUnlocksOnActive` | `MOCK_WORLD` | `HANDOFF_DRAINING` 期间阻断重复切换、播放、视频导出；完成后自动恢复可用 | PASS |
| C1-T17 | `c1T17_worldDisconnectInvalidatesActiveHandoffBatchWithZeroCrossWorldWrites` | `MOCK_WORLD` | 世界断连后 `WorldPlaySession.bump()` + `resetOnWorldDisconnect()` 丢弃旧交接批次，零跨世界写入 | PASS |
| C1-T18 | `c1T18_concurrentClientWriteAttemptsAndServerDrainMaintainStrictOrdering` | `MOCK_WORLD` | 多线程并发（`CountDownLatch` + `Future.get`，零 `Thread.sleep`）：零异常、零交错写入 | PASS |
| C1-T19 | `c1T19_missingWorldDimensionDuringHandoffDegradesSafely` | `MOCK_WORLD` | 目标维度不可用时安全进入 `WORLD_RESTORE_DEGRADED` | PASS |
| C1-T20 | `c1T20_loadResultExplicitlyDistinguishesOkVsOkDegraded` | `MOCK_WORLD` | LC-F02 契约：`LoadResult.okDegraded` 明确标识 `worldRestoreDegraded=true` 与 `warningMessage` | PASS |

---

## 7. 真机专项验证清单（`MANUAL_REQUIRED`）

以下场景依赖真实 Minecraft `ServerWorld`、Fabric 服务端线程调度、真实区块卸载与客户端渲染，需在真机验收中执行：

1. **大型容器建造/拆除中途切换工程**：观察交接期间播放/导出/再次打开工程被温和阻断并显示进度反馈，完成后无方块残留、无明显卡顿。
2. **重叠坐标双工程连续切换（A → B → A）**：确认重叠区域方块状态完全正确且无方块实体（箱子/告示牌）NBT 丢失。
3. **跨区块未加载场景切换工程**：远离旧容器所在区块触发切换，确认不误报完成，飞回加载区块后自动恢复并激活新工程。
4. **交接进行中直接退出世界并进入另一存档**：确认旧恢复批次立即丢弃，绝不污染新存档。

---

## 8. 交付边界与后续衔接（C.2 契约）

- 本阶段（Phase 2.7.4.2-C.1）交付完毕并**在此停止**，未进入 C.2，未冻结 Phase 2.7.4.2。
- **为 C.2 预留的明确契约**：
  - `ProjectWorldHandoffCoordinator.State.WORLD_RESTORE_DEGRADED`
  - `ProjectWorldHandoffCoordinator.currentStatusSnapshot()`（含 `failureReason`、`waitingForChunksBlocks`、`remainingBlocks`、`hasRemainingRestoreData`）
  - `ProjectWorldHandoffCoordinator.getRemainingRestoreData()`（`List<ContainerVisibilityService.UncompletedHandoffItem>`）
  - `DirectorProjectArchive.LoadResult.worldRestoreDegraded()` / `warningMessage()`
