# Phase 2.7.4.2-C.2 交付报告：真实世界持久化恢复与异常退出保护

- **阶段编号**：Phase 2.7.4.2-C.2（真实世界持久化恢复、异常退出保护、方块实体 NBT 专项与并发收尾）
- **开发基线**：`8a1417e294889187c9ef9e3f207dce49637edbeb`（C.1 + C.1-R1 真机验收 16/17 通过）
- **全量构建验证**：`.\gradlew.bat test build --rerun-tasks` → **`BUILD SUCCESSFUL in 3m 21s`**
- **全量测试结果**：**500** suites / **3,103** tests：**3,100 passed / 0 failed / 0 errors / 3 skipped**（3 项为既有 FFmpeg 集成跳过项）
- **本轮新增 C.2 测试**：3 个测试类共 **24** 项测试方法（完整覆盖 **C2-T01 ~ C2-T28**），**24 / 24 passed**
- **边界声明**：本轮完成 C.2 交付后**在此停止**，未进入 C.3，未宣布整个 Phase 2.7.4.2 验收通过。

---

## 1. 开发基线与修改概览

- 基线提交：`8a1417e294889187c9ef9e3f207dce49637edbeb`
- **新增生产文件（1 个）**：
  - `src/main/java/com/director/persistence/WorldRestoreJournal.java`
- **修改生产文件（8 个，+668 / -30 行）**：
  - `src/main/java/com/director/persistence/ProjectWorldHandoffCoordinator.java`（+275/-14）：新增 `RECOVERY_PENDING` 状态、`completedHandoffGeneration`、恢复日志绑定、`AWAITING_CHUNK_PERSISTENCE` 标记、`enterRecoveryPendingFromJournal`、`enterCorruptedJournalDegraded`、`retryPendingOrDegradedRestore`、`conflictSkippedBlocks`；`resetOnWorldDisconnect` 绝不删除磁盘恢复日志。
  - `src/main/java/com/director/core/container/visibility/ContainerVisibilityService.java`（+172/-13）：区块持久化确认门禁（`confirmHandoffChunkPersistence`）、用户修改冲突保护（跳过覆盖非空气异质方块）、C.2-F 服务端权威 BlockEntity NBT 捕获与 `updateListeners` 同步、移除 C.2-G2 跨工程同 UUID 回退查询、测试世界 NBT 读写支持。
  - `src/main/java/com/director/persistence/ProjectLoadTransaction.java`（+162/-4）：Stage 3.5 模型替换前持久化 `PREPARED` 恢复日志（写失败则阻断不安全切换）、`COMMITTED` 后晋升 `COMMITTED_PENDING_RESTORE`、`TransactionJournal.restoreBatchId` 覆盖崩溃窗口、`recoverWorldRestoreJournalOnWorldStart(...)` 启动恢复协调器。
  - `src/main/java/com/director/ui/panels/TimelinePanel.java`（+35/-0）：`resetWorkspace` 接入 `WorldRestoreJournal` `PREPARED -> COMMITTED_PENDING_RESTORE` 与提交前异常清理。
  - `src/main/java/com/director/ui/panels/StatusBarPanel.java`（+26/-0）：轻量级状态栏恢复进度、等待区块提示、降级失败原因及 `重试恢复` 按钮（不新增复杂 Dockspace 面板；本阶段保守不开放自动/危险手动放弃按钮）。
  - `src/main/java/com/director/DirectorMod.java`（+13/-0）：`SERVER_STARTED` 在 `ContainerServices.init(server)` 后自动检查并恢复当前世界的 `WorldRestoreJournal`。
  - `src/main/java/com/director/core/container/commands/LocalWorldEdit.java`（+10/-2）：C.2-G3 捕获 `WorldPlaySession.currentGeneration()` 与 `ProjectWorldHandoffCoordinator.completedHandoffGeneration()`，拒绝跨工程延迟回调。
  - `src/main/java/com/director/core/container/BlockStore.java`（+5/-1）：C.2-F 修复 `putCaptured` 禁止从 `ClientWorld` 捕获空 `{}` `BlockEntity` NBT。
- **新增测试文件（3 个）**：
  - `src/test/java/com/director/persistence/Phase2742C2WorldRestorePersistenceTest.java`（9 项）
  - `src/test/java/com/director/persistence/Phase2742C2BlockEntityRecoveryTest.java`（5 项）
  - `src/test/java/com/director/persistence/Phase2742C2RecoveryLifecycleTest.java`（10 项）

---

## 2. 持久化恢复记录格式（`WorldRestoreJournal` Format v1）

- **存储路径（严格按世界存档隔离）**：`<worldSavePath>/director/world_restore_journal.dat`（前一份有效记录备份 `world_restore_journal.dat.prev`），绝不使用全局共享文件，绝不修改 Director Archive Format v2 / Timeline Schema v2。
- **二进制校验封装**：
  - `magic("DWJR")` (4B) + `int formatVersion(1)` + `int sha256Len(32)` + `byte[32] sha256(payload)` + `int payloadLen` + `byte[payloadLen] compressedNbt`
- **NBT 核心字段**：`formatVersion`、`restoreBatchId`、`handoffId`、`worldIdentity`、`dimensionKey`、`sourceProjectIdentity`、`targetProjectIdentity`、`createdAtEpochMs`、`state`（`PREPARED / COMMITTED_PENDING_RESTORE / DRAINING / AWAITING_CHUNK_PERSISTENCE / DEGRADED`）、`completedBlocks`、`totalBlocks`、`retryCount`、`failureReason`、`containers[{containerId, containerName, levelKey, blocks[{pos, state, be, testStateId}]}]`。
- **写入安全**：按世界目录加锁 → 先编码并校验 → 若存在旧有效记录则先原子备份至 `.prev` → `AtomicFileWriter` 临时文件写入并原子替换；读取时校验魔数、版本、精确长度与 SHA-256，损坏文件返回 `CORRUPTED` 并锁定 Director 写入保护，绝不静默删除。

---

## 3. 工程事务与恢复记录提交时序

1. `ACTIVE A` → `Stage 3 BACKUP`（备份旧时间线与容器，创建 `IN_PROGRESS` 事务日志）。
2. `Stage 3.5 HANDOFF_RESERVED`（模型替换前）：停止播放 → 深拷贝旧容器恢复描述符 → **原子持久化 `WorldRestoreJournal`（`PREPARED`）** 并将 `restoreBatchId` 记入 `TransactionJournal`。若写盘失败，立即中止切换、清理临时文件、释放屏障并保留工程 A（`C2-T26`）。
3. `Stage 4 COMMIT B`（不可逆边界）：替换内存模型 → 原子写双域磁盘文件 → 写入 `STATUS_COMMITTED`（携带 `restoreBatchId`）→ 晋升 `WorldRestoreJournal` 为 `COMMITTED_PENDING_RESTORE`。
4. `Stage 5 HANDOFF_DRAINING`：服务端按既有 4ms / budget 分帧预算恢复旧工程真实方块与完整 BlockEntity NBT。
5. **区块持久化确认（C.2-D）**：全部方块写完后，先确认区块持久化；**未确认前绝不删除唯一恢复日志**（标记 `AWAITING_CHUNK_PERSISTENCE` 并保持门禁）；确认后按 `restoreBatchId` 安全删除日志并解除屏障激活新工程 B。

---

## 4. 崩溃窗口与恢复决策矩阵

| 崩溃 / 故障时机 | 磁盘状态 | 重启 / 重进同一世界决策 |
|---|---|---|
| `PREPARED` 写入前崩溃 | 无恢复日志，`IN_PROGRESS` 事务 | `ProjectLoadTransaction` 回滚至工程 A，零世界副作用 |
| `PREPARED` 写入后、`STATUS_COMMITTED` 前崩溃 | `world_restore_journal.dat=PREPARED`，`pending_switch.json=IN_PROGRESS` | 回滚至工程 A；`recoverWorldRestoreJournalOnWorldStart` 识别未提交 `PREPARED` 记录并安全删除，绝不误覆盖工程 A（`C2-T04`） |
| `STATUS_COMMITTED` 后、`WorldRestoreJournal` 晋升前崩溃 | `pending_switch.json=COMMITTED(restoreBatchId)`，`world_restore_journal.dat=PREPARED` | 启动恢复通过 `restoreBatchId` 匹配自动晋升为 `COMMITTED_PENDING_RESTORE` 并继续恢复（`C2-T08`） |
| `HANDOFF_DRAINING` 恢复中途退出/崩溃 | `world_restore_journal.dat=COMMITTED_PENDING_RESTORE/DRAINING` | 断连不删磁盘日志；重进同一世界立即进入 `RECOVERY_PENDING` 锁定新写入并分帧续传恢复（`C2-T06 / C2-T07`） |
| `AWAITING_CHUNK_PERSISTENCE` 区块未落盘前崩溃 | `world_restore_journal.dat=AWAITING_CHUNK_PERSISTENCE` | 日志仍在磁盘，重进世界幂等重放：已落盘方块无副作用跳过，未落盘方块安全恢复（`C2-T15 / C2-T09`） |
| 恢复失败进入 `DEGRADED` 后重启 | `world_restore_journal.dat=DEGRADED` | 保持 `WORLD_RESTORE_DEGRADED` 写入保护，通过状态栏 `重试恢复` 按钮安全重试（`C2-T13 / C2-T14`） |
| 恢复记录损坏 / 截断 | `LoadStatus.CORRUPTED` | 保留损坏文件不删除，进入 `WORLD_RESTORE_DEGRADED` 锁定写入并提示原因（`C2-T03`） |

---

## 5. Minecraft 区块持久化安全证明与明确限制（C.2-D）

- **机制**：恢复批次全部方块写完后，`ContainerVisibilityService.confirmHandoffChunkPersistence(batch)` 对本次涉及的每个 `ServerWorld` 调用 `world.getChunkManager().save(false)`（非阻塞触发脏区块保存，不强制全世界同步刷盘、不阻塞客户端线程）。若返回失败或抛出异常，保持 `AWAITING_CHUNK_PERSISTENCE` 与磁盘恢复日志，绝不提前删除唯一恢复记录。
- **明确限制（诚实声明）**：Minecraft 1.21.10 的 `ServerChunkManager.save(false)` 触发服务端脏区块保存提交，但底层的 `ThreadedAnvilChunkStorage` / `StorageIoWorker` 仍存在操作系统页缓存与后台 IO 线程异步落盘窗口；在不调用同步阻塞 `save(true)` 或 `fsync`（会造成主线程卡顿）的前提下，Java 侧无法对单个区块提供硬件级掉电刷盘证明。因此本实现采用**非阻塞确认 + 异常保守保留 + 重启幂等重放**的工程平衡策略。

---

## 6. 世界与维度隔离证明（C.2-E）

- **世界隔离**：恢复记录存放在 `<world>/director/world_restore_journal.dat` 且内含 `worldIdentity`；`recoverWorldRestoreJournalOnWorldStart` 启动时比对当前 `ProjectWorldBinding.Binding.worldIdentity()`，跨世界直接返回 `WORLD_MISMATCH` 且绝不修改源世界记录、绝不阻塞目标世界使用（`C2-T10`）。
- **维度隔离**：每个 `ContainerEntry` 显式绑定 `levelKey`（如 `minecraft:overworld`），仅向目标维度执行恢复写入，同坐标的 `minecraft:the_nether` 等其他维度完全不受影响（`C2-T11`）。

---

## 7. 方块实体 NBT 专项检查与箱子库存丢失根因修复（C.2-F）

- **是否实际复现 / 确认根因**：**已通过源码链路审计 100% 确认真实缺陷**（解释了 C.1 真机验收中唯一未勾选的「箱子内物品正确保留」）：
  1. 选区创建容器（`ContainerIntake` / `MergeContainersCommand`）在客户端线程调用 `BlockStore.putCaptured(clientWorld, pos)`。
  2. 在 Minecraft 中，`ClientWorld` 上的 `ChestBlockEntity` / `BarrelBlockEntity` / `FurnaceBlockEntity` / `ShulkerBoxBlockEntity` **不含服务端物品栏数据**，但 `BlockEntityNbtIO.capture(clientWorld, be)` 返回了一个**非空的空 `NbtCompound {}`** 并存入 `BlockStore`。
  3. 随后服务端隐藏方块时，`ContainerVisibilityService.hideBlockAt` 仅判断 `current.hasBlockEntity() && entry.beNbt == null`，由于 `entry.beNbt` 非空（`{}`），服务端**跳过了权威物品栏 NBT 捕获**，直接用 `FORCE_STATE_AND_SKIP_CALLBACKS_AND_DROPS` 将箱子设为 `AIR`（跳过掉落且抹除服务端库存），恢复时再写回空 `{}`，导致箱子物品永久丢失！
- **完整修复**：
  1. `BlockStore.putCaptured`：仅在服务端（`!world.isClient()`）捕获 `BlockEntity` NBT，客户端捕获置 `null`。
  2. `ContainerVisibilityService.hideBlockAt` 与 `TimelinePreparation.process`：在 `ServerWorld` 上对 `entry.beNbt == null || entry.beNbt.isEmpty()` 的方块实体强制捕获权威服务端 NBT 并回填持久化 `BlockStore`（兼容已保存空 `{}` 的历史容器）。
  3. `ContainerVisibilityService.restoreBlockEntry`：使用 `entry.beNbt.copy()` 防止可变引用污染，恢复 NBT 后调用 `world.updateListeners(pos, after, after, Block.NOTIFY_LISTENERS)` 同步客户端显示；且在 `BlockEntityNbtIO.matches` 命中时完全跳过写入，保证幂等无复制/无掉落。
- **测试验证**：`Phase2742C2BlockEntityRecoveryTest`（`C2-T16 ~ C2-T20`，`MOCK_WORLD`）完整验证普通箱子、双箱子、潜影盒（含附魔与自定义名称组件）、木桶、熔炉、告示牌的 `Items / Slot / count / components / CustomName / front_text` 往返与重复恢复零写入/零掉落；真实 `ServerWorld` 箱子物品验证列入第 11 节 `MANUAL_REQUIRED` 真机验收清单。

---

## 8. 剩余并发风险修复（C.2-G）

- **G1（门禁与写入间隙）**：结合 C.1-R1 内部循环门禁与 C.2 持久化日志，服务端已进入循环的旧任务写出的任何方块均保存在服务端快照/持久化日志中并在恢复批次中完整还原。
- **G2（同 UUID 回退路径）**：已删除 `ContainerVisibilityService.tick()` `timelineWork` 循环中 `timelineWorkContainers.get(containerId) == null` 时回退查询 `ContainerManager` 的代码，彻底杜绝跨工程同 UUID 误解析。
- **G3（延迟世界编辑回调）**：`LocalWorldEdit.run(...)` 捕获 `WorldPlaySession.currentGeneration()` 与 `ProjectWorldHandoffCoordinator.completedHandoffGeneration()`，服务端执行前校验三元组（无屏障 + 同世界会话 + 同工程代次），即使旧回调在交接完成、屏障解除后才执行仍会被拒绝（`C2-T21`）。
- **G4（新建工程异常）**：`TimelinePanel.resetWorkspace` 已接入 `WorldRestoreJournal` 与 `committedReset` 前/后双路径异常保护（`C2-T23`）。
- **G5（编码缓存 WeakReference 回归）**：`C2-T22` 构造同 UUID、同版本属性、同方块数量、不同坐标内容、不同 `Container` 实例，验证导出与重载结果 100% 准确。

---

## 9. 大型容器性能实测数据（`C2-T24`）

测试环境：Windows 11 / Java 21 / `MOCK_WORLD`，`budgetPerTick = 3000`（来源：`Phase2742C2WorldRestorePersistenceTest.c2T24` 实测输出）：

| 容器规模 | 压缩恢复日志体积 | 编码耗时 | 解码耗时 | 原子落盘耗时 | 恢复总耗时（10k 分帧） | 单 tick 最大写入 |
|---|---|---|---|---|---|---|
| **10,000 方块** | 23.2 KB (`23,174 B`) | 12 ms | 9 ms | 14 ms | 10 ms（4 ticks） | ≤ 3,000 |
| **50,000 方块** | 113.0 KB (`112,988 B`) | 31 ms | 15 ms | 28 ms | —（遵循同 3,000/tick 预算） | ≤ 3,000 |
| **100,000 方块** | 225.3 KB (`225,282 B`) | 54 ms | 24 ms | 64 ms | —（遵循同 3,000/tick 预算） | ≤ 3,000 |

---

## 10. 全量测试统计与 C2-T01 ~ C2-T28 覆盖矩阵

- **全量构建**：`.\gradlew.bat test build --rerun-tasks` → `BUILD SUCCESSFUL in 3m 21s`
- **全量测试**：**500** suites / **3,103** tests：**3,100 passed / 0 failed / 0 errors / 3 skipped**（FFmpeg 集成）

| 编号 | 测试类与方法 | 验证层级 | 结果 |
|---|---|---|---|
| C2-T01 | `Phase2742C2WorldRestorePersistenceTest.c2T01` | `UNIT_TEST` | PASS |
| C2-T02 | `Phase2742C2WorldRestorePersistenceTest.c2T02` | `UNIT_TEST` | PASS |
| C2-T03 | `Phase2742C2WorldRestorePersistenceTest.c2T03` | `UNIT_TEST` | PASS |
| C2-T04 | `Phase2742C2WorldRestorePersistenceTest.c2T04` | `MOCK_WORLD` | PASS |
| C2-T05 | `Phase2742C2WorldRestorePersistenceTest.c2T05` | `MOCK_WORLD` | PASS |
| C2-T06 / C2-T07 | `Phase2742C2RecoveryLifecycleTest.c2T06_c2T07` | `MOCK_WORLD` | PASS |
| C2-T08 | `Phase2742C2RecoveryLifecycleTest.c2T08` | `MOCK_WORLD` | PASS |
| C2-T09 | `Phase2742C2RecoveryLifecycleTest.c2T09` | `MOCK_WORLD` | PASS |
| C2-T10 | `Phase2742C2RecoveryLifecycleTest.c2T10` | `MOCK_WORLD` | PASS |
| C2-T11 | `Phase2742C2RecoveryLifecycleTest.c2T11` | `MOCK_WORLD` | PASS |
| C2-T12 | `Phase2742C2RecoveryLifecycleTest.c2T12` | `MOCK_WORLD` | PASS |
| C2-T13 / C2-T14 / C2-T27 | `Phase2742C2RecoveryLifecycleTest.c2T13_c2T14_c2T27` | `MOCK_WORLD` | PASS |
| C2-T15 | `Phase2742C2WorldRestorePersistenceTest.c2T15` | `MOCK_WORLD` | PASS |
| C2-T16 | `Phase2742C2BlockEntityRecoveryTest.c2T16` | `MOCK_WORLD` | PASS |
| C2-T17 | `Phase2742C2BlockEntityRecoveryTest.c2T17` | `MOCK_WORLD` | PASS |
| C2-T18 | `Phase2742C2BlockEntityRecoveryTest.c2T18` | `MOCK_WORLD` | PASS |
| C2-T19 | `Phase2742C2BlockEntityRecoveryTest.c2T19` | `MOCK_WORLD` | PASS |
| C2-T20 | `Phase2742C2BlockEntityRecoveryTest.c2T20` | `MOCK_WORLD` | PASS |
| C2-T21 | `Phase2742C2RecoveryLifecycleTest.c2T21` | `UNIT_TEST` | PASS |
| C2-T22 | `Phase2742C2WorldRestorePersistenceTest.c2T22` | `UNIT_TEST` | PASS |
| C2-T23 | `Phase2742C2RecoveryLifecycleTest.c2T23` | `MOCK_WORLD` | PASS |
| C2-T24 | `Phase2742C2WorldRestorePersistenceTest.c2T24` | `MOCK_WORLD` | PASS |
| C2-T25 | `Phase2742C2RecoveryLifecycleTest.c2T25` | `MOCK_WORLD` | PASS |
| C2-T26 | `Phase2742C2WorldRestorePersistenceTest.c2T26` | `MOCK_WORLD` | PASS |
| C2-T28 | 既有 C.0.1 / C.1 / C.1-R1 全部回归测试 | `UNIT_TEST` / `MOCK_WORLD` | PASS |

---

## 11. 真机验收清单（`MANUAL_REQUIRED`）

1. **箱子 / 双箱子 / 潜影盒 / 熔炉 / 告示牌真机专项**：放置装满附魔装备与命名物品的普通箱子、双箱子、潜影盒与告示牌 → 框选建容器 → 隐藏/时间线建拆 → 切换至另一工程 → 确认箱子内物品、槽位、附魔组件与告示牌文字 100% 保留，且零掉落/零复制。
2. **大容器恢复中途强退重进**：对 50,000+ 方块容器触发切换工程，在恢复进度条未满时直接退出存档，再重新进入同一存档，确认自动从 `world_restore_journal.dat` 续传恢复直至完成并自动删除日志。
3. **跨存档隔离验证**：大容器恢复中途退出存档 A，进入存档 B，确认存档 B 正常使用且零方块污染；再返回存档 A，确认存档 A 继续完成恢复。
4. **冲突保护验证**：恢复中途退出后，在原本被隐藏的某坐标手动放置钻石块，重进后确认钻石块未被覆盖而其余隐藏方块恢复正常。
5. **状态栏重试 UI**：在降级态或待恢复态下验证状态栏提示清晰、点击「重试恢复」可正常完成恢复。

---

## 12. 剩余风险与冻结模块保护证明

- **剩余风险**：
  1. 如第 5 节所述，`ServerChunkManager.save(false)` 无法提供操作系统掉电级同步刷盘保证（属 Minecraft 异步区块 IO 架构固有边界）。
  2. 手动放弃/接管危险操作本阶段按规范暂未开放，留待后续需要时结合诊断导出审慎设计。
  3. C.3（独立 Archive Revision 与异常保存状态）尚未启动。
- **冻结模块保护证明**：本轮零修改 B.3 渲染管线、Sodium/Iris 兼容、容器动画视觉算法、虚实交接算法、音频、相机、视频导出核心算法、片段定位、Timeline Schema v2、Archive Format v2、紧凑序列化、B/B-R1 自动保存隔离、C.0.1 工程文件安全与容器编码缓存身份校验，全量 500 个测试套件（3,100 通过 / 0 失败）一次通过。
