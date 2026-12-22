# Director Mod — Phase 2.7.4.2-B-R1 加固交付报告
## 自动保存版本一致性与世界生命周期边界加固

- **仓库**：`Theopote/Director_Mod`
- **基线提交**：`8d7161871ade99ea81cf6bbdb07ae555865fb962`
- **本阶段状态**：`IMPLEMENTED / READY FOR B-R1 ACCEPTANCE`（**未自行冻结 Phase 2.7.4.2-B，未提前进入 Phase 2.7.4.2-C**）
- **构建命令**：`.\gradlew.bat test build --rerun-tasks`
- **实测结果**：`BUILD SUCCESSFUL in 3m 8s`（492 个测试套件，共 3,035 项测试：**3,032 通过** / 0 失败 / 0 错误 / 3 跳过 FFmpeg 集成测试）

---

## 1. 五项风险核实结果与分类

| 编号 | 风险描述 | 核实分类 | 修复状态 |
|---|---|---|---|
| **B-R1-01** | 导出/事务尚未结束时退出世界，`flushPendingAutoSaveForWorld` 返回 `false` 且下一次进入世界 B 时旧请求被无条件丢弃 | **CONFIRMED**（代码路径实证） | **已修复**（有界不可变退出快照 + 显式失败状态 + 调用方结果处理，保留导出与事务双守卫） |
| **B-R1-02** | `clearPendingRequestIfMatches` 在 `expected == null` 时仅凭 `savedTarget` 相同清除写盘期间新产生的请求；`requestAutoSave()` 序号递增与发布未在同一锁内原子化 | **CONFIRMED**（代码路径实证） | **已修复**（`AUTO_SAVE_LOCK` 内原子递增+发布；写盘完成严格按 `current.requestSeq() <= capturedSeq` 清除） |
| **B-R1-03** | `loadForCurrentWorld` / `importFromBytes` / `importFromBytesOrClear` / `exportToBytes` 未与 `PERSISTENCE_WRITE_LOCK` 统一，存在自动保存读取容器与容器集合替换并发交叉风险 | **CONFIRMED**（代码路径实证） | **已修复**（统一外层锁 `PERSISTENCE_WRITE_LOCK` 保护所有容器读写与替换，严格无环锁顺序） |
| **B-R1-04** | `reloadCurrentWorld()` 未处理单域失败回滚（容器成功+时间线失败留下混合态）、未拦截播放中/活动真实方块快照的危险重载、旧确认回调未在回调入口校验代次 | **CONFIRMED**（代码路径实证） | **已修复**（双域快照回滚 + 危险运行态拦截 + 确认回调入口即校验 `DialogSessionSnapshot`） |
| **B-R1-05** | `DirectorClient.cleanupSessionOnDisconnect()` 遗漏解绑 `PlaybackOrchestrator`；`syncWorldContextIfReady()` 在加载容器之前就置位 `lastSyncedWorldSavePath`，导致加载失败后被误标为已同步 | **CONFIRMED**（代码路径实证） | **已修复**（断连同步解绑 `PlaybackOrchestrator.bindModel(null)`；仅同步成功后才置位 `lastSyncedWorldSavePath`，损坏进入锁定态、可重试异常采用 2s 退避） |

> 注：真实 `ServerWorld` 中异步方块恢复与真机 Fabric 事件触发顺序仍归类为 **`MANUAL_REQUIRED`**（见第 8 节真机验收清单），真实方块交接屏障仍留待 Phase 2.7.4.2-C。

---

## 2. 实际调用链与线程归属分析

| 入口方法 | 运行线程 | 访问共享状态 | 锁策略 |
|---|---|---|---|
| `DirectorMod` `SERVER_STARTED` → `ContainerPersistence.loadForCurrentWorldIfChanged` | Integrated Server 线程 | `ContainerManager`、`encodedContainers`、`CONTAINER_REVISION`、`pendingAutoSaveRequest`、`DEFERRED_EXIT_SNAPSHOTS` | `PERSISTENCE_WRITE_LOCK` → `AUTO_SAVE_LOCK` / `ENCODE_LOCK` |
| `DirectorMod` `END_SERVER_TICK` → `ContainerPersistence.tickAutoSave` | Integrated Server 线程 | 同上 | `PERSISTENCE_WRITE_LOCK` → `AUTO_SAVE_LOCK` / `ENCODE_LOCK` |
| `DirectorMod` `SERVER_STOPPING` → `ContainerPersistence.flushPendingAutoSaveForWorld` | Integrated Server 线程 | 同上（导出活跃时捕获不可变压缩 NBT 字节流至 `DEFERRED_EXIT_SNAPSHOTS`） | `PERSISTENCE_WRITE_LOCK` → `AUTO_SAVE_LOCK` / `ENCODE_LOCK` |
| `ContainerManager` 编辑 → `ContainerPersistence.requestAutoSave` | Client 线程 / Server 线程 | `AUTO_SAVE_SEQ`、`pendingAutoSaveRequest` | 仅叶子锁 `AUTO_SAVE_LOCK`（永不嵌套 `PERSISTENCE_WRITE_LOCK`） |
| `ProjectLoadTransaction.execute` → `awaitActiveWriteCompletion` / `importFromBytesOrClear` / `saveToFile` | Client 线程 | `TRANSACTION_ACTIVE`、`ContainerManager`、磁盘双域 | 先置 `TRANSACTION_ACTIVE`，再通过 `PERSISTENCE_WRITE_LOCK` 串行化容器读写 |
| `DirectorClient` `DISCONNECT` / `CLIENT_STOPPING` → `cleanupSessionOnDisconnect` | Client 线程 | `WorldPlaySession`、`WorldIdentifier`、`PlaybackOrchestrator`、`TimelineAudioController`、`ContainerTimelineService`、`TimelineClipBlockController`、`PointLightRuntime`、`WorldFocusService` | 无阻塞，幂等 |
| `DirectorClient` `JOIN` / `END_CLIENT_TICK` → `syncWorldContextIfReady` / `observeClientDimension` | Client 线程 | `lastSyncedWorldSavePath`、`lockedSyncWorldSavePath`、`syncRetryAfterMs`、`lastObservedDimension` | 无阻塞，损坏锁定/异常 2s 退避 |

---

## 3. 保存版本机制与锁顺序说明（B-R1-01 ~ B-R1-03）

### 3.1 严格无环锁顺序
- **外层锁**：`ContainerPersistence.PERSISTENCE_WRITE_LOCK`
  - 保护所有读取或替换 `ContainerManager` 集合以及写入 `containers.dat` 的操作：`exportToBytes`、`saveToFile`、`saveToTargetInternal`、`executePendingAutoSave`、`drainDeferredExitSnapshots`、`importFromBytes`、`importFromBytesOrClear`、`loadForCurrentWorld`。
- **内层叶子锁**：
  - `ContainerPersistence.AUTO_SAVE_LOCK`：仅保护短小内存操作（`AUTO_SAVE_SEQ`、`CONTAINER_REVISION`、`pendingAutoSaveRequest`、`DEFERRED_EXIT_SNAPSHOTS`），**绝不在其内部获取 `PERSISTENCE_WRITE_LOCK` 或执行磁盘 I/O**。
  - `ContainerPersistence.ENCODE_LOCK`：仅保护 `encodedContainers` 编码缓存。
- **死锁安全性**：所有跨锁路径严格遵守 `PERSISTENCE_WRITE_LOCK -> AUTO_SAVE_LOCK / ENCODE_LOCK` 单向顺序，且锁内绝不调用 `MinecraftClient.execute` 或等待客户端/服务端线程。

### 3.2 请求版本一致性规则（B-R1-02）
- `requestAutoSave()` 在 `AUTO_SAVE_LOCK` 内原子完成 `seq = AUTO_SAVE_SEQ.incrementAndGet()` 与 `pendingAutoSaveRequest = new PendingAutoSaveRequest(..., seq, ...)` 发布，彻底杜绝并发版本倒退。
- `saveToFile` 与 `saveToTargetInternal` 在读取 `ContainerManager` 前于 `AUTO_SAVE_LOCK` 内捕获 `capturedSeq`；写盘成功后仅当 `current.requestSeq() <= capturedSeq && savedTarget.equals(current.targetFile())` 才清除 `pendingAutoSaveRequest`。
  - 写盘开始时 `expected == null`、写盘期间产生新编辑请求（`seq > capturedSeq`）→ **绝不清除**；
  - 保存失败 → **绝不清除**；
  - `isPendingAutoSave()` 在 `currentFile == null` 或世界身份暂不可用时返回 `false`，绝不把世界 A 的旧脏态误报给新世界。

### 3.3 退出世界有界不可变快照保护（B-R1-01）
- `flushPendingAutoSaveForWorld(manager, expectedTarget)` 保留事务守卫与导出守卫：
  - 若 `ProjectLoadTransaction.isTransactionActive()`：绝不绕过事务，记录 `PersistenceSaveStatus.reportFailure` 并返回 `false`。
  - 若 `VideoExportManager.isExporting()`（且无活跃事务）：仍返回 `false` 尊重导出守卫并报告状态，同时在 `PERSISTENCE_WRITE_LOCK` 下对原世界 `ContainerManager` 捕获不可变压缩 NBT 字节流 `DeferredExitSnapshot(targetFile, compressedNbtBytes, capturedSeq)` 存入有界表 `DEFERRED_EXIT_SNAPSHOTS`（上限 4 个世界，**不被切入世界 B 时的 `invalidatePendingAutoSaveOnContainerReplacement()` 清除**）。
  - 导出结束后，`drainDeferredExitSnapshots()`（在 `loadForCurrentWorld` / `tickAutoSave` / `flushPendingAutoSave` 自动触发）仅将快照原子写入各自的原始 `targetFile`（并检查恢复锁），绝不污染新世界。
- `DirectorMod.java` `SERVER_STOPPING` 显式接收并检查 `flushPendingAutoSaveForWorld(...)` 返回值，为 `false` 时记录明确警告日志。

---

## 4. 修改文件及方法清单

| 文件 | 修改方法 / 新增内容 | 对应项 |
|---|---|---|
| `src/main/java/com/director/core/container/persistence/ContainerPersistence.java` | 统一 `PERSISTENCE_WRITE_LOCK` 覆盖 `exportToBytes` / `importFromBytes` / `importFromBytesOrClear` / `loadForCurrentWorld`；新增 `DeferredExitSnapshot` 与 `drainDeferredExitSnapshots()`；重构 `requestAutoSave()`、`clearPendingRequestIfCapturedVersionMatches(...)`、`isPendingAutoSave()` | B-R1-01, B-R1-02, B-R1-03 |
| `src/main/java/com/director/DirectorMod.java` | `SERVER_STOPPING` 检查 `flushPendingAutoSaveForWorld(...)` 返回值并显式记录未立即落盘日志 | B-R1-01 |
| `src/main/java/com/director/ui/timeline/state/AutoSaveManager.java` | 新增 `setExportActiveCheckerForTests(...)` 支持真实导出守卫确定性回归 | B-T07 / BR1-T14 |
| `src/main/java/com/director/ui/commands/impl/ProjectCommandsImpl.java` | `requestReloadCurrentWorld` / `executeReloadCurrentWorld`：新增 `hasUnsafeReloadRuntimeState()`、双域预备份与单域失败回滚（`rollbackReloadDualDomains`）、确认回调入口即校验 `DialogSessionSnapshot` | B-R1-04 |
| `src/main/java/com/director/client/DirectorClient.java` | `cleanupSessionOnDisconnect()` 增加 `PlaybackOrchestrator.get().bindModel(null)` 与同步锁状态重置；`syncWorldContextIfReady()` 仅在成功后置位 `lastSyncedWorldSavePath`，区分锁定态（`lockedSyncWorldSavePath`）与 2s 退避重试 | B-R1-05 |
| `src/main/java/com/director/core/selection/pipeline/SelectionBatchProcessor.java` | 新增 `submit(Callable<T>)` 供实际任务执行回归验证 | BR1-T16 / B-T22 |

---

## 5. 自动化回归测试结果（BR1-T01 ~ BR1-T16 + B-T07, B-T22）

| 场景 ID | 测试类与方法 | 验证方式与断言要点 | 结果 |
|---|---|---|---|
| **BR1-T01** | `Phase2742BR1LifecycleHardeningTest.br1T01_*` | 导出活跃时退出世界 A 捕获不可变快照、返回 `false` 并报状态；导出结束后切入世界 B，快照自动落盘至世界 A（完整解码 UUID/名称/方块），世界 B 字节与内容 100% 不受污染 | PASS |
| **BR1-T02 / BR1-T03** | `Phase2742BR1LifecycleHardeningTest.br1T02_br1T03_*` | 活跃事务钩子内调用退出落盘返回 `false` 不破事务；阻塞目标路径的退出保存返回 `false` 并记录 `PersistenceSaveStatus` 失败 | PASS |
| **BR1-T04 / BR1-T07** | `Phase2742BR1LifecycleHardeningTest.br1T04_br1T07_*` | `CountDownLatch` + `Future.get` 构造 `expected == null` 手动保存写盘期间并发新编辑，验证旧写盘绝不清除新请求 | PASS |
| **BR1-T05** | `Phase2742BR1LifecycleHardeningTest.br1T05_*` | 8 线程并发 400 次 `requestAutoSave()` 无异常且不发生版本倒退 | PASS |
| **BR1-T06** | `Phase2742BR1LifecycleHardeningTest.br1T06_*` | `CountDownLatch` 阻塞写盘线程，验证并发 `importFromBytesOrClear` 被 `PERSISTENCE_WRITE_LOCK` 串行化，落盘文件解码仅含纯净 Project A 数据 | PASS |
| **BR1-T08** | `ProjectCommandsReloadGuardTest.br1T08_*` | 磁盘容器损坏 + 时间线正常时重载失败，绝不激活新时间线，原内存容器与时间线完整保留 | PASS |
| **BR1-T09** | `ProjectCommandsReloadGuardTest.br1T09_*` | 磁盘容器正常 + 时间线损坏时重载失败，双域回滚至原内存容器与原时间线，无混合状态 | PASS |
| **BR1-T10** | `ProjectCommandsReloadGuardTest.br1T10_*` | 打开重载确认弹窗后切换新工程，过期确认回调被拦截，绝不覆盖或重载新工程 | PASS |
| **BR1-T11** | `Phase2742BR1LifecycleHardeningTest.br1T11_*` | 损坏世界初始化返回 `false`、`isWorldContextSyncedFor == false`、`isWorldContextLockedFor == true`，后续 tick 不重复重载 | PASS |
| **BR1-T12 / BR1-T13** | `Phase2742BR1LifecycleHardeningTest.br1T12_br1T13_*` | 断连后 `TimelinePlaybackSampler.resolveModel()`、`PlaybackOrchestrator.getBoundModel()`、`TimelineAudioController` 全部失效归零；同世界重入后音频正常重绑且不重新生成事件 | PASS |
| **BR1-T14 / B-T07** | `Phase2742BR1LifecycleHardeningTest.br1T14_bT07_*` | 导出守卫激活期间容器与时间线双域自动保存均暂缓且保留脏状态；导出结束后双域均成功恢复落盘 | PASS |
| **BR1-T15** | `Phase2742BR1LifecycleHardeningTest.br1T15_*` | A → B → C 连续跨世界切换不积累过期请求、不产生跨世界文件、暂存快照数为 0 | PASS |
| **BR1-T16 / B-T22** | `Phase2742BR1LifecycleHardeningTest.br1T16_bT22_*` | `SelectionBatchProcessor` 执行真实任务 → `shutdown()` → 重建并再次执行真实任务返回预期结果 | PASS |
| **50,000 AudioEvent 容量回归** | `Phase2742BWorldIsolationFixTest.bT18_bT19_bT20_*` | 完整保留并通过（端到端导出 → 事务落盘 → 体积/字段断言 → 重载一致性） | PASS |

---

## 6. 完整构建统计

- **命令**：`.\gradlew.bat test build --rerun-tasks`
- **结果**：`BUILD SUCCESSFUL in 3m 8s`
- **JUnit XML 统计**：
  - 测试套件数：`492`
  - 测试总数：`3,035`（较 B 阶段 `3,022` 净增 `13` 项）
  - 通过：`3,032`
  - 失败：`0`
  - 错误：`0`
  - 跳过：`3`（本机 FFmpeg 集成测试）

---

## 7. 冻结模块保护证明

本轮仅修改上述 6 个生命周期/持久化/命令/线程池生产文件，**零修改**以下冻结范围：
- Schema v2、Archive Format v2、事务日志与备份格式、`COMMITTED` 不可逆提交边界、双域写保护机制；
- B.3 渲染管线、容器建拆动画算法、虚实方块交接算法；
- 音频生成算法、A2 自动拆轨；
- 视频导出核心（`VideoExportManager` / `VideoRenderPipeline` / `ExportTimelineSnapshot` 未修改）；
- `LC-F01`、`LC-F02` 未提前实施。

---

## 8. 真机验收清单（`MANUAL_REQUIRED`）

1. **导出中途退档保护**：世界 A 编辑容器（未手动保存）→ 开始视频导出 → 导出进行中立即点击退出至主菜单 → 进入世界 B → 返回世界 A，确认世界 A 修改未丢失且世界 B 容器无串档。
2. **维度切换高亮清理**：在主世界使用「在世界中定位」产生临时高亮 → 通过传送门进入下界 → 确认旧维度高亮立即清除且工程时间线/容器未被重载。
3. **危险运行态重载拦截**：在时间线播放中或容器建造到 50% 时点击「重新加载当前世界」→ 确认弹出保护提示并拒绝危险重载。
4. **损坏存档打开保护**：手工破坏测试存档的 `containers.dat` 后进入世界 → 确认进入明确锁定提示且不出现每 tick 掉帧卡顿。

---

## 9. 剩余风险（交接至 Phase 2.7.4.2-C）

- **LC-F01（P0）**：旧工程容器异步方块恢复与新工程容器激活/动画之间的真实世界交接屏障，留待 Phase 2.7.4.2-C 专项解决。
- **LC-F02（P1）**：`WorldRestoreStatus.FAILED` 时的部分降级加载结果与 UI 反馈，留待 Phase 2.7.4.2-C 与 LC-F01 联动解决。
