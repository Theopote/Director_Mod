# Phase 2.7.4.2-C.2-Final 验收收尾报告

- **阶段编号**：Phase 2.7.4.2-C.2-Final（持久化恢复最终安全收尾）
- **开发基线**：`2dc7d1b3490fc4939954dafabb2fd68018389dce`（C.2-R1 基线；8/8 方块实体真机验收通过并冻结）
- **全量构建验证**：`.\gradlew.bat test build --rerun-tasks` → **`BUILD SUCCESSFUL in 2m 17s`**
- **全量测试结果**：**503** suites / **3,126** tests：**3,123 passed / 0 failed / 0 errors / 3 skipped**（3 项为既有 FFmpeg 集成跳过项）
- **本轮新增收尾测试**：`Phase2742C2FinalSafetyTest` **6 / 6 passed**
- **边界声明**：本轮完成 C.2 最终收尾并**在此停止**，未进入 C.3。

---

## 1. F01–F04 实际代码核验结果

| 任务 | 核验结论 | 处理方式 |
|---|---|---|
| **F01：新建工程提交窗口** | **确认存在缺陷**：`TimelineModel.resetToEmpty()` 直接覆盖磁盘 `timeline_model.json`；原实现在 `resetToEmpty()` 后才写 `COMMITTED` 证明，期间崩溃会丢失恢复责任；且 `writeResetCommitProof / clearResetCommitProof` 未校验外部未解决事务与 `restoreBatchId` 归属。 | **已最小修复**：新增 `beginResetTransaction` 在 `resetToEmpty()` 前写入带 SHA-256 备份的 `IN_PROGRESS` 事务（并通过 `hasUnresolvedTransactionExcludingOwnReset` 隔离外部未解决事务），`writeResetCommitProof / clearResetCommitProof` 均校验 `restoreBatchId` 且绝不覆盖外部事务。 |
| **F02：未知 NBT 状态保护** | **确认存在缺陷**：`HandoffRestoreItem.applyOne` 在同 `BlockState` 且 `liveBe == null` 或 `liveNbt == null` 时未跳过覆盖；`hideBlockAt` 二次拒删判断未复查 `isPotentiallyIncompleteClientSnapshot`。 | **已最小修复**：同 `BlockState` 下无法取得 `BlockEntity` 或捕获 NBT 返回 `null` 时一律保守跳过并记录原因，绝不盲目覆盖；从 `AIR` 正常恢复路径零修改；`hideBlockAt` 补齐不完整快照拒删守卫。 |
| **F03：IO 屏障最终核验** | **字节码核验通过，无需重构**：通过 `javap -c` 核验 MC 1.21.10 `ServerChunkLoadingManager.save(boolean)` 确认 `save(false)` 在服务端线程同步序列化所有脏区块并调用 `setNbt` 入队 `StorageIoWorker`，不存在位于 `StorageIoWorker` 之前的异步序列化队列；`ioWorker.completeAll(true)` 覆盖全部已提交脏区块及多维度所有涉及的 `StorageIoWorker`；已卸载区块在卸载时已保存，未加载区块在 `waitingForChunks` 等待加载后写入保存；Future 取消/异常进入 `WORLD_RESTORE_DEGRADED` 并保留日志。 | **无需修改 IO 屏障核心**；仅在 `ProjectWorldHandoffCoordinator.completeHandoff` 中补充了日志删除失败时的状态栏明确提示，并通过 `f03_cancelled...` 与 `f03_multiDimension...` 补齐回归测试。 |
| **F04：冲突记录与日志清理** | **核验通过**：冲突跳过后明确记录 `lastConflictSummary()` 并通过状态栏提示“旧工程恢复完成，但有 N 个方块存在用户修改已保留未覆盖”，不静默宣称全部无冲突成功，不误删其他批次日志，重复启动受 R1-D/F02 保护绝不覆盖用户新修改。 | 无需重构，保持现有轻量状态栏与协调器实现。 |

---

## 2. 实际修改文件清单

| 文件 | 修改内容 | 行数变化 |
|---|---|---|
| `src/main/java/com/director/persistence/ProjectLoadTransaction.java` | 新增 `beginResetTransaction`、`hasUnresolvedTransactionExcludingOwnReset`；加固 `writeResetCommitProof` 与 `clearResetCommitProof(dir, expectedRestoreBatchId)` 防止覆盖或误删外部事务 | +118 / -9 |
| `src/main/java/com/director/timeline/persistence/TimelineModelPersistence.java` | `resetProjectFile` 改用 `hasUnresolvedTransactionExcludingOwnReset`（阻断外部未解决事务，允许本线程新建工程自建备份事务） | +1 / -1 |
| `src/main/java/com/director/ui/panels/TimelinePanel.java` | `resetWorkspace` 在 `resetToEmpty()` 前调用 `beginResetTransaction`，校验 `writeResetCommitProof` 返回值并按 `restoreBatchId` 清理 | +23 / -5 |
| `src/main/java/com/director/core/container/visibility/ContainerVisibilityService.java` | `HandoffRestoreItem.applyOne` 在同 `BlockState` 且 `liveBe == null` / `liveNbt == null` 时保守跳过保护；`hideBlockAt` 补齐不完整快照拒删守卫 | +41 / -13 |
| `src/main/java/com/director/persistence/ProjectWorldHandoffCoordinator.java` | 清理磁盘恢复日志失败时通过 `ContainerStatusFeedback` 明确提示 | +1 / -0 |
| `src/test/java/com/director/persistence/Phase2742C2FinalSafetyTest.java` | 新增 6 项 F01–F04 故障注入与边界回归测试 | 新增 |

---

## 3. 实际故障注入测试结果（`Phase2742C2FinalSafetyTest`）

| 测试方法 | 覆盖任务 | 验证层级 | 结果 |
|---|---|---|---|
| `f01_crashAfterResetToEmptyBeforeCommitProofRollsBackTimelineToProjectAAndDiscardsPreparedJournal` | F01 | `MOCK_WORLD`（真实磁盘 `timeline_model.json` + `pending_switch.json` + `world_restore_journal.dat`） | PASS（`resetToEmpty` 后崩溃重启完整回滚至 42s 原工程 A 并清理未提交 `PREPARED` 日志） |
| `f01_resetTransactionHelpersRefuseToOverwriteOrDeleteForeignTransaction` | F01 | `UNIT_TEST` | PASS（拒绝覆盖或删除其他批次 `IN_PROGRESS` 事务） |
| `f02_unreadableBlockEntityNbtOnSameBlockStateConservativelySkipsOverwrite` | F02 | `MOCK_WORLD` | PASS（同方块但 NBT 无法读取时零写入并记录保守保留摘要） |
| `f02_normalRestoreFromAirStillRestoresChestAndInventoryCompletely` | F02 | `MOCK_WORLD` | PASS（从 `AIR` 正常恢复箱子及库存零回归） |
| `f03_cancelledChunkIoBarrierTransitionsToDegradedAndPreservesJournal` | F03 | `MOCK_WORLD` | PASS（IO 屏障取消转入 `WORLD_RESTORE_DEGRADED` 并保留磁盘日志） |
| `f03_multiDimensionRestoreCoversAllTouchedDimensionsInChunkIoBarrier` | F03 | `MOCK_WORLD` | PASS（多维度恢复覆盖 `overworld` + `the_nether` 全部相关 Worker） |

---

## 4. 发布前性能观察项（本阶段不重构）

以下为此前 `MOCK_WORLD` 基准数据（**非真实 Minecraft 环境性能**），列为发布前观察项：
- 100k 方块恢复日志编码 + 原子写入约 102 ms（仅在工程切换瞬间执行一次）。
- `MOCK_WORLD` 单 tick 最大耗时约 20.76 ms（生产真实 `ServerWorld` 受 `4ms` deadline 约束）。
- 真实 Minecraft 区块保存 IO 屏障（`StorageIoWorker.completeAll(true)`）等待耗时需在真机环境下观察。

---

## 5. 冻结模块保护证明与剩余真机验收项目

- **冻结模块保护证明**：本轮仅修改 5 个生产文件（+160/-25 行），零修改 B.3 渲染管线、Sodium/Iris 兼容、容器建拆视觉算法、已验收的 8 项方块实体正常捕获与恢复路径、音频/相机/视频导出、片段定位、Archive Format v2 / Schema v2、紧凑序列化、自动保存隔离、C.0.1 工程文件安全与 C.1 交接屏障；全量 503 个测试套件（3,123 通过 / 0 失败）一次通过。
- **剩余真机验收项目（`MANUAL_REQUIRED`）**：
  1. 新建工程（含已隐藏大容器）触发重置后观察正常恢复与异常强杀进程后重进恢复。
  2. 大容器切换完成瞬间强杀进程，验证 `StorageIoWorker.completeAll(true)` 真实区块落盘与重启恢复一致性。
  3. 恢复中途退出后修改箱子物品或告示牌文字，重进确认用户新修改未被覆盖且状态栏显示冲突提示。
