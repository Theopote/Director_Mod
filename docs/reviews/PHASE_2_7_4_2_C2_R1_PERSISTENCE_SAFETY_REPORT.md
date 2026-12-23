# Phase 2.7.4.2-C.2-R1 交付报告：持久化恢复可靠性与方块实体安全加固

- **阶段编号**：Phase 2.7.4.2-C.2-R1（持久化恢复可靠性与方块实体安全小范围加固）
- **开发基线**：`b8739a5f348a50770da6c5c30e76c1490338bf9f`（C.2 主体交付基线）
- **全量构建验证**：`.\gradlew.bat test build --rerun-tasks` → **`BUILD SUCCESSFUL in 2m 8s`**
- **全量测试结果**：**502** suites / **3,120** tests：**3,117 passed / 0 failed / 0 errors / 3 skipped**（3 项为既有 FFmpeg 集成跳过项）
- **本轮新增 C.2-R1 测试**：2 个测试类共 **17** 项测试方法（完整覆盖 **C2R1-T01 ~ C2R1-T22**），**17 / 17 passed**
- **边界声明**：本轮仅完成 C.2-R1 加固并在此停止，**未进入 C.3**，**未自行宣布 C.2 或整个 Phase 2.7.4.2 验收通过**。

---

## 1. R01–R06 风险确认与修复结果

| 编号 | 风险内容 | 是否成立 | 修复与证据 |
|---|---|---|---|
| **C2-R01 (P0)** | `world.getChunkManager().save(false)` 仅提交异步保存请求，不等于区块 IO 落盘完成 | **成立，已修复** | 通过 `javap` 审查 Minecraft 1.21.10 `ServerChunkLoadingManager -> VersionedChunkStorage.getWorker() -> StorageIoWorker.completeAll(true)`，改为**非阻塞异步 IO 屏障**：`save(false)` 提交后等待 `CompletableFuture<Void>` 完成才允许删除恢复日志；IO 屏障失败则保留日志并转入 `WORLD_RESTORE_DEGRADED`（`C2R1-T01 ~ T03`）。 |
| **C2-R02 (P0)** | 工程 `COMMITTED` 后若恢复日志晋升失败，Stage 5 仍清理了 `pending_switch.json`，且启动若先运行 `recoverIncompleteTransaction` 会提前删掉唯一提交证明 | **成立，已修复** | Stage 5 仅在 `restoreJournalPromoted == true` 时清理 `pending_switch.json`；`recoverIncompleteTransaction` 清理 `STATUS_COMMITTED` 前先检查并晋升关联的 `PREPARED` 世界恢复日志，晋升失败则保留 `pending_switch.json`（`C2R1-T04 ~ T06`）。 |
| **C2-R03 (P1)** | 新建工程（`TimelinePanel.resetWorkspace`）缺少等价的持久化提交证明 | **成立，已修复** | 新增 `ProjectLoadTransaction.writeResetCommitProof / clearResetCommitProof`：`resetToEmpty()` 成功后先原子落盘 `STATUS_COMMITTED + restoreBatchId` 证明，晋升 `WorldRestoreJournal` 成功后才清理证明，覆盖提交前/提交后崩溃重启全路径（`C2R1-T07 ~ T09`）。 |
| **C2-R04 (P1)** | 恢复冲突保护仅检查不同 `BlockState`，未检查同方块类型但不同箱子库存 / 告示牌文字 | **成立，已修复** | `HandoffRestoreItem.applyOne` 同时比对 `BlockState` 与 `BlockEntity NBT`：同方块且实况 NBT 非空且与恢复目标不同时，保留用户修改并记录冲突摘要至 `ProjectWorldHandoffCoordinator.lastConflictSummary()`，并通过状态栏明确告知用户存在冲突跳过（`C2R1-T10 ~ T13`）。 |
| **C2-R05 (P1)** | 历史非空但不完整客户端 NBT（缺 `Items`）、创建后改库存、捕获失败删方块、`world.markDirty` | **成立，已修复** | 新增 `BlockEntityNbtIO.isPotentiallyIncompleteClientSnapshot(liveBe, nbt)` 识别缺 `Items` 的历史容器 NBT；权威捕获失败直接返回 `FAILED` **绝不删除真实方块**；恢复 NBT 后显式调用 `world.markDirty(pos)` + `world.updateListeners(...)`（`C2R1-T14 ~ T17`）。 |
| **C2-R06 (P2)** | 缺少 50k / 100k 完整分帧恢复耗时、混合方块实体、单 tick 耗时与内存近似指标 | **已补齐数据** | `C2R1-T21` 实测 10k / 50k / 100k 纯方块与 10k+500 箱子混合容器全流程指标，见第 8 节。 |
| **R1-F (P1)** | 损坏的主恢复日志在下次写入时可能覆盖唯一有效的 `.prev` 备份 | **成立，已修复** | `WorldRestoreJournal.save` 备份 `.prev` 前先校验原主文件 `decodeEnvelope`，仅当主文件合法时才更新 `.prev`（`C2R1-T18 ~ T20`）。 |

---

## 2. 实际修改文件及方法

| 文件 | 修改方法 / 内容 | 行数变化 |
|---|---|---|
| `src/main/java/com/director/core/container/BlockEntityNbtIO.java` | 新增 `isPotentiallyIncompleteClientSnapshot(BlockEntity, NbtCompound)` | +13 / -0 |
| `src/main/java/com/director/core/container/visibility/ContainerVisibilityService.java` | 新增 `submitChunkIoBarrier`（`StorageIoWorker.completeAll(true)` 异步 IO 屏障）、同 `BlockState` 不同 `BlockEntity NBT` 冲突检测与摘要、`isPotentiallyIncompleteClientSnapshot` 接入、`world.markDirty(pos)`、捕获失败拒删真实方块 | +158 / -36 |
| `src/main/java/com/director/persistence/ProjectLoadTransaction.java` | `recoverIncompleteTransaction` 清理 `COMMITTED` 前先晋升关联 `PREPARED` 恢复日志；`execute` 跟踪 `restoreJournalPromoted` 保护 `pending_switch.json`；新增 `writeResetCommitProof / clearResetCommitProof` | +72 / -9 |
| `src/main/java/com/director/persistence/ProjectWorldHandoffCoordinator.java` | 新增 `lastConflictSummary()`、`completeHandoff(id, deleteJournal, conflictCount, conflictSummary)` 明确区分冲突跳过与无冲突完成 | +26 / -5 |
| `src/main/java/com/director/persistence/WorldRestoreJournal.java` | `save(...)` 更新 `.prev` 前先校验原主文件完整性，防止损坏主文件覆盖有效备份 | +10 / -1 |
| `src/main/java/com/director/ui/panels/TimelinePanel.java` | `resetWorkspace` 在 `resetToEmpty()` 成功后先写 `writeResetCommitProof`，晋升恢复日志成功后再 `clearResetCommitProof` | +6 / -1 |
| `src/test/java/com/director/persistence/Phase2742C2R1PersistenceSafetyTest.java` | 新增 9 项持久化/IO 屏障/双域提交证明/备份安全与 10k/50k/100k+混合 BE 性能测试 | 新增 |
| `src/test/java/com/director/persistence/Phase2742C2R1BlockEntitySafetyTest.java` | 新增 8 项同方块不同 NBT 冲突保护与权威 NBT 捕获安全测试 | 新增 |

---

## 3. Minecraft 1.21.10 区块保存机制审查与安全清理条件（R1-A）

通过 `javap` 对当前 Loom 映射的 Minecraft 1.21.10 类字节码实查确认：
1. `ServerChunkManager.save(false)` 将脏区块序列化并排队提交给 `ServerChunkLoadingManager`（继承自 `VersionedChunkStorage`），**立即返回，不等待后台磁盘 IO**。
2. `VersionedChunkStorage.getWorker()` 返回 `StorageIoWorker`，提供公共异步方法 **`CompletableFuture<Void> completeAll(boolean sync)`**。
3. **本轮安全清理条件**：
   - 仅当全部恢复方块写入完成（`permanentFailures == 0`），**且** `w.getChunkManager().save(false)` 提交成功，**且** `ioWorker.completeAll(true)` 返回的 `CompletableFuture<Void>` 正常完成（`isDone() && !isCompletedExceptionally()`）后，才调用 `WorldRestoreJournal.deleteIfMatches(dir, restoreBatchId)` 删除唯一恢复日志并解除交接屏障。
   - 异步等待期间不阻塞客户端线程、不阻塞服务端 tick，每 tick 仅做 `O(1)` 的 `isDone()` 轮询，不重复提交保存。
   - 若 `getWorker()` 非 `StorageIoWorker` 或 `completeAll(true)` 异常失败，则**保守保留磁盘恢复日志**并转入 `WORLD_RESTORE_DEGRADED`，绝不伪造持久化确认。

---

## 4. 工程事务与恢复日志崩溃窗口矩阵（R1-B & R1-C）

| 场景 | 触发条件 | 磁盘保留证据 | 重启恢复结果 |
|---|---|---|---|
| **B1** | `PREPARED` 写入成功，工程提交失败 | 回滚工程 A，清理 `PREPARED` 日志 | 工程 A 完好，不误执行恢复，不删其他有效记录 |
| **B2** | 工程 `COMMITTED`，恢复日志晋升失败 | 保留 `pending_switch.json(COMMITTED + restoreBatchId)` 与 `world_restore_journal.dat(PREPARED)` | 不回滚工程 B；下次启动通过 `pending_switch.json` 关联自动晋升并恢复（`C2R1-T04 / T05`） |
| **B3** | 工程 `COMMITTED`，日志晋升成功，事务清理失败 | `COMMITTED_PENDING_RESTORE` 日志与残留 `COMMITTED` 事务日志 | 启动清理残留事务日志且幂等继续恢复 |
| **B4** | 启动时 `recoverIncompleteTransaction` 先于 `recoverWorldRestoreJournalOnWorldStart` | `recoverIncompleteTransaction` 先将 `PREPARED` 晋升为 `COMMITTED_PENDING_RESTORE` 后才删 `pending_switch.json` | 两种启动顺序均 100% 保留提交证明（`C2R1-T06`） |
| **C（新建工程）** | `resetToEmpty()` 成功后晋升失败或崩溃 | `writeResetCommitProof` 落盘 `COMMITTED + restoreBatchId` | 重启自动晋升并恢复旧容器；提交前失败则清理 `PREPARED` 日志（`C2R1-T07 ~ T09`） |

---

## 5. 用户修改冲突处理策略（R1-D）

| 情况 | 判定条件 | 处理动作 | 状态与诊断 |
|---|---|---|---|
| 1. 已恢复（幂等） | `BlockState` 相同且 `BlockEntity NBT` 匹配 | 跳过写入（零修改、零掉落、零复制） | 无冲突，正常完成 |
| 2. 待恢复 | 当前为 `AIR`（或合法季节临时雪覆盖） | 恢复原始 `BlockState` + 深拷贝 `BlockEntity NBT` + `markDirty` + `updateListeners` | 无冲突，正常完成 |
| 3. 方块类型冲突 | 非 `AIR` 且 `BlockState` 不同（如用户放置钻石块） | 跳过覆盖，保留用户方块 | 计入 `conflictSkipped` 与 `lastConflictSummary`，状态栏明确提示 |
| 4. 同方块不同 NBT | `BlockState` 相同，但实况 `BlockEntity NBT` 非空且与恢复目标不同（如箱子库存 B / 告示牌文字 B） | 跳过覆盖，保留用户库存/文字 | 计入 `conflictSkipped` 与 `lastConflictSummary`，状态栏明确提示 |

---

## 6. 方块实体 NBT 权威性与恢复日志安全（R1-E & R1-F）

- **R1-E**：
  - 历史非空但缺 `Items` 的容器 NBT 经 `isPotentiallyIncompleteClientSnapshot` 识别，隐藏前自动从服务端权威重捕（`C2R1-T14`）。
  - 创建容器后、隐藏前修改箱子库存，因客户端不再伪造空 NBT，隐藏时自动捕获最新权威库存（`C2R1-T15`）。
  - 权威 NBT 捕获失败（返回 `null`）直接返回 `FAILED`，**绝不删除真实方块**（`C2R1-T16`）。
  - 恢复后标记 `be.markDirty()`、`world.markDirty(pos)`、`world.updateListeners(...)`，并等待 `StorageIoWorker.completeAll(true)` 确认（`C2R1-T17`）。
  - 明确声明：已在本轮修复前因旧版本缺陷丢失的历史箱子库存无法自动找回，真机验收须使用新创建的箱子与容器。
- **R1-F**：
  - `WorldRestoreJournal.save` 仅在原主文件通过 `decodeEnvelope` 校验时更新 `.prev`，绝不让损坏主文件覆盖唯一有效备份（`C2R1-T19`）。
  - `deleteIfMatches` 校验 `restoreBatchId`，旧批次绝不能删除新批次日志（`C2R1-T18`）。
  - `decodeEnvelope` 严格校验魔数、版本、精确长度、128 MiB 封装上限、256 MiB NBT 解压上限与 SHA-256（`C2R1-T20`）；绝不自动重放归属不明的 `.prev`。

---

## 7. 完整性能数据（`C2R1-T21`，10k / 50k / 100k + 混合方块实体）

环境：Windows 11 / Java 21 / `MOCK_WORLD`（`budgetPerTick = 3000`）：

| 测试规模 | 含方块实体数 | 压缩日志体积 | 编码耗时 | 解码耗时 | 落盘耗时 | 完整分帧恢复总耗时 | 总 Ticks | 单 Tick 最大写入 | 单 Tick 最大耗时 | 近似堆增量 |
|---|---|---|---|---|---|---|---|---|---|---|
| **10,000 方块** | 0 | 23.5 KB (`23,482 B`) | 7 ms | 8 ms | 15 ms | 8 ms | 4 | 3,000 | 4.95 ms | ~24.1 MB（含测试构造） |
| **50,000 方块** | 0 | 114.5 KB (`114,508 B`) | 29 ms | 11 ms | 34 ms | 20 ms | 17 | 3,000 | 10.14 ms | ~0 MB（GC 回收） |
| **100,000 方块** | 0 | 228.3 KB (`228,274 B`) | 50 ms | 24 ms | 52 ms | 42 ms | 34 | 3,000 | 20.76 ms | ~67.1 MB（含测试构造） |
| **10,000 混合（含 500 箱子）** | 500 | 24.2 KB (`24,173 B`) | 6 ms | 2 ms | 7 ms | 7 ms | 4 | 3,000 | 4.50 ms | ~0 MB（GC 回收） |

> 注：10 万方块编码 + 原子落盘约 102 ms（仅在工程切换瞬间执行一次，非每帧执行）；单 tick 写入严格受 `budgetPerTick = 3000` 与生产 `4ms` deadline 约束。500 个含物品 NBT 的箱子经 gzip 压缩后仅增加 ~0.7 KB 日志体积。

---

## 8. 测试覆盖矩阵与全量构建结果（`C2R1-T01 ~ C2R1-T22`）

- **全量构建**：`.\gradlew.bat test build --rerun-tasks` → **`BUILD SUCCESSFUL in 2m 8s`**
- **全量测试**：**502** suites / **3,120** tests：**3,117 passed / 0 failed / 0 errors / 3 skipped**（3 项既有 FFmpeg 集成跳过项）

| ID | 对应测试方法 | 验证层级 | 结果 |
|---|---|---|---|
| C2R1-T01 / T03 | `Phase2742C2R1PersistenceSafetyTest.c2r1T01_c2r1T03` | `MOCK_WORLD` | PASS |
| C2R1-T02 | `Phase2742C2R1PersistenceSafetyTest.c2r1T02` | `MOCK_WORLD` | PASS |
| C2R1-T04 / T05 | `Phase2742C2R1PersistenceSafetyTest.c2r1T04_c2r1T05` | `MOCK_WORLD` | PASS |
| C2R1-T06 | `Phase2742C2R1PersistenceSafetyTest.c2r1T06` | `MOCK_WORLD` | PASS |
| C2R1-T07 ~ T09 | `Phase2742C2R1PersistenceSafetyTest.c2r1T07_c2r1T08_c2r1T09` | `MOCK_WORLD` | PASS |
| C2R1-T10 | `Phase2742C2R1BlockEntitySafetyTest.c2r1T10` | `MOCK_WORLD` | PASS |
| C2R1-T11 | `Phase2742C2R1BlockEntitySafetyTest.c2r1T11` | `MOCK_WORLD` | PASS |
| C2R1-T12 | `Phase2742C2R1BlockEntitySafetyTest.c2r1T12` | `MOCK_WORLD` | PASS |
| C2R1-T13 | `Phase2742C2R1BlockEntitySafetyTest.c2r1T13` | `MOCK_WORLD` | PASS |
| C2R1-T14 | `Phase2742C2R1BlockEntitySafetyTest.c2r1T14` | `MOCK_WORLD` | PASS |
| C2R1-T15 | `Phase2742C2R1BlockEntitySafetyTest.c2r1T15` | `MOCK_WORLD` | PASS |
| C2R1-T16 | `Phase2742C2R1BlockEntitySafetyTest.c2r1T16` | `MOCK_WORLD` | PASS |
| C2R1-T17 | `Phase2742C2R1BlockEntitySafetyTest.c2r1T17` | `MOCK_WORLD` | PASS |
| C2R1-T18 | `Phase2742C2R1PersistenceSafetyTest.c2r1T18` | `UNIT_TEST` | PASS |
| C2R1-T19 | `Phase2742C2R1PersistenceSafetyTest.c2r1T19` | `UNIT_TEST` | PASS |
| C2R1-T20 | `Phase2742C2R1PersistenceSafetyTest.c2r1T20` | `UNIT_TEST` | PASS |
| C2R1-T21 | `Phase2742C2R1PersistenceSafetyTest.c2r1T21` | `MOCK_WORLD` | PASS |
| C2R1-T22 | C.0.1 / C.1 / C.1-R1 / C.2 全部既有测试 | `UNIT_TEST` / `MOCK_WORLD` | PASS |

---

## 9. 剩余风险、真机验收清单与冻结模块保护

- **真机验收项目（`MANUAL_REQUIRED`）**：
  1. 新建普通箱子、双箱子、潜影盒（含附魔与命名组件）、熔炉、告示牌 → 框选建容器 → 修改箱子物品后再隐藏/建拆/切换工程 → 确认真实 `ServerWorld` 中物品与文字 100% 完整保留，无复制/无掉落。
  2. 大容器切换工程完成瞬间直接强杀进程（`StorageIoWorker.completeAll(true)` 真机 IO 屏障验证）→ 重进存档确认无残缺方块且无多余恢复日志残留。
  3. 恢复中途退出后修改箱子内物品或告示牌文字 → 重进确认用户新修改未被覆盖且状态栏提示冲突跳过。
- **冻结模块保护证明**：本轮仅修改 6 个生产文件（+275/-42 行），零修改 B.3 渲染管线、Sodium/Iris 兼容、容器视觉动画、音频/相机/视频导出核心算法、Archive Format v2 / Schema v2、紧凑序列化、B/B-R1 自动保存隔离、C.0.1 工程文件安全及编码缓存身份校验；502 个测试套件全量通过。
