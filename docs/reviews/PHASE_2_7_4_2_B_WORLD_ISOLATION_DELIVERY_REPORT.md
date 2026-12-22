# Director Mod — Phase 2.7.4.2-B 交付报告
## 世界隔离、自动保存归属与工程生命周期加固（IMPLEMENTATION + REGRESSION TEST）

- **基线提交（Phase 2.7.4.2-A）**：`2e932ec8d4b0faa9c8925fa94529b01ca28c2cf5`
- **本阶段状态**：`IMPLEMENTED / READY FOR PHASE 2.7.4.2-B ACCEPTANCE`（**未标记 Phase 2.7.4.2 冻结，未进入 Phase 2.7.4.2-C**）
- **构建命令**：`.\gradlew.bat test build --rerun-tasks`
- **实测结果**：`BUILD SUCCESSFUL in 2m 28s`（491 个测试套件，共 3,022 项测试：**3,019 通过** / 0 失败 / 0 错误 / 3 跳过 FFmpeg 集成测试）

---

## 1. 修复范围与阶段边界

本阶段严格限定在已授权的 6 项生命周期/世界隔离缺陷（`LC-F03` ~ `LC-F08`）以及 `SelectionBatchProcessor` / `LassoSelectTask` 线程池重建审计，**明确不修改 `LC-F01` 与 `LC-F02`**（保留至 Phase 2.7.4.2-C 处理）：

| 编号 | 级别 | 修复内容 | 状态 |
|---|---|---|---|
| **LC-F03** | **P0** | 容器自动保存世界/会话/代次归属绑定；退出世界显式路径落盘；与 `ProjectLoadTransaction` 和 `VideoExportManager` 互斥 | 已修复 + 自动化回归验证 |
| **LC-F04** | **P1** | `ProjectCommandsImpl.reloadCurrentWorld()` 补齐导出保护、事务互斥、世界身份校验、未解决事务/恢复锁拦截、双域未保存确认与保存失败中止、双域同步重载 | 已修复 + 自动化回归验证 |
| **LC-F05** | **P1** | `WorldPlaySession.bump()` 与 `DirectorClient.cleanupSessionOnDisconnect()` 统一轮换 `ProjectWorldBinding.sessionToken`、清理 `WorldIdentifier` 缓存、幂等停止并解绑 `TimelineAudioController` | 已修复 + 自动化回归验证 |
| **LC-F06** | **P1** | 断连时主动解绑全局旧世界 `TimelineModel`（并暂停播放、清理点光源与方块控制器引用）；加入世界/路径就绪时通过 `DirectorClient.syncWorldContextIfReady()` 同步，不再依赖 `DirectorUIManager.render()` 懒轮询 | 已修复 + 自动化回归验证 |
| **LC-F07** | **P2** | `DirectorClient.observeClientDimension(...)` 在客户端 tick 监测同世界维度切换，主动调用 `WorldFocusService.onWorldChangedOrDeactivated()` 失效定位与高亮，不重载/清空工程 | 已修复 + 自动化回归验证 |
| **LC-F08** | **P1** | `ProjectLoadTransaction.java` 磁盘提交改为调用 `TimelineModelPersistence.toCompactJson(...)`；全仓 `TimelineDTO` 磁盘写入路径审查完成 | 已修复 + 50,000 AudioEvent 端到端实测通过 |
| **LC-F01** | **P0** | 旧工程异步真实方块恢复污染新工程方块 | **延期至 Phase 2.7.4.2-C（本阶段未修改）** |
| **LC-F02** | **P1** | 世界恢复失败仍提示加载成功 | **延期至 Phase 2.7.4.2-C（本阶段未修改）** |

---

## 2. LC-F03 修复详情（容器自动保存世界归属与事务/导出互斥）

### 2.1 根因与核心改动
- **`ContainerPersistence.java`**：
  - 将无归属的 `volatile boolean pendingAutoSave` 替换为带完整归属信息的 `PendingAutoSaveRequest(targetFile, worldIdentity, worldSessionGen, containerRevision, requestSeq, requestedAtMs)`，并由 `AUTO_SAVE_LOCK` 与 `PERSISTENCE_WRITE_LOCK` 保护。
  - `requestAutoSave()` 必须绑定当前规范化 `containers.dat` 目标路径、持久化 `worldIdentity`、`WorldPlaySession` 代次、`CONTAINER_REVISION` 以及单调递增的 `requestSeq`；无有效世界路径时不注册无主请求。
  - `isPendingAutoSave()` 仅当待保存请求与当前 `CONTAINER_REVISION`、当前 `targetFile` 及当前 `worldIdentity` 匹配时才返回 `true`，彻底避免世界 A 的待保存请求在世界 B 显示为脏状态。
  - `tickAutoSave()` 与 `flushPendingAutoSave()` 在 `PERSISTENCE_WRITE_LOCK` 下检查 `ProjectLoadTransaction.isTransactionActive()` 与 `VideoExportManager.isExporting()`：进行中时**暂缓写入但不清除脏请求**，结束后在归属仍合法的前提下自动恢复；若检测到跨世界、跨会话或旧容器代次，则立即拦截并丢弃过期请求，绝不写入新世界 `containers.dat`，也绝不将新世界 `ContainerManager` 写回旧世界。
  - 写入失败时保留 `pendingAutoSaveRequest`（脏状态不丢失）并通过 `PersistenceSaveStatus.reportFailure(CONTAINER, ...)` 报告失败；成功写入后仅当 `requestSeq` 未被新编辑推进才清除待保存请求。
  - 新增 `flushPendingAutoSaveForWorld(ContainerManager, Path expectedContainersFile)` 供 `DirectorMod` `SERVER_STOPPING` 使用：即使 Fabric 单人退档时客户端 `DISCONNECT` 已先清理 `WorldIdentifier` 缓存并推进 `WorldPlaySession`，只要 `expectedContainersFile` 与 `req.targetFile()` 且 `CONTAINER_REVISION` 严格一致，仍能安全完成原世界 A 的待保存落盘。
  - 新增 `awaitActiveWriteCompletion()`：在 `ProjectLoadTransaction.execute()` 置位 `TRANSACTION_ACTIVE` 后立即作为写锁屏障调用，消除 `isTransactionActive()` 检查与自动保存写盘之间的 TOCTOU 并发窗口，且不引入客户端↔服务端死锁。
- **`AutoSaveManager.java`**：
  - `tick()` 与 `flushNow()` 在 `ProjectLoadTransaction.isTransactionActive()` 或 `VideoExportManager.isExporting()` 为 `true` 时直接暂缓返回，保留 `dirty` 标记不丢失。
- **`DirectorMod.java`**：
  - `SERVER_STOPPING` 优先从 `server.getSavePath(WorldSavePath.ROOT)` 解析权威 `containers.dat` 路径，调用 `ContainerPersistence.flushPendingAutoSaveForWorld(...)`。

---

## 3. LC-F04 修复详情（`ProjectCommandsImpl.reloadCurrentWorld()` 保护链）

- **`ProjectCommandsImpl.java`**：
  - 新增包级可见核心入口 `requestReloadCurrentWorld()` 与 `executeReloadCurrentWorld(...)`：
    1. 拦截视频导出进行中（`VideoExportManager.isExporting()`）与工程切换事务进行中（`ProjectLoadTransaction.isTransactionActive()`）。
    2. 校验 `ProjectWorldBinding.captureCurrent().reliable()`，多人无可靠世界身份或未进入世界时拒绝重载。
    3. 检查 `ProjectLoadTransaction.hasUnresolvedTransaction(worldDirectorDir)` 与 `ContainerPersistence.hasFailedLoadForCurrentWorld()`，存在未解决事务或恢复锁定时拒绝覆盖。
    4. 检测未保存修改（时间线 `dirty`、容器 `isPendingAutoSave()`、部分恢复态 `isRecoveredPartialLoad()`）：命中时弹出三态确认框（保存并继续 / 不保存并继续 / 取消）：
       - **保存并继续**：调用 `saveWorkspaceBeforeSwitch()` 同时保存时间线与容器双域，任一域失败立即中止重载并保留当前工作区；
       - **取消**：零副作用（不重载、不清除 `dirty`、不解除 `SAVE_GUARD`）。
    5. 确认后再次校验导出/事务/会话快照有效性，暂停播放，**不调用尚存在 `LC-F01` 竞态的异步方块拆除重建流程**，同步重载容器域（`ContainerPersistence.loadForCurrentWorld`）与时间线域（`timelineModel.reload()`），刷新引用映射、失效方块控制器与世界定位会话，并清理编辑态（`onProjectSwitchedCleanup()`）。

---

## 4. LC-F05 修复详情（断连会话令牌轮换与音频清理）

- **`WorldPlaySession.java`**：`bump()` 同步调用 `ProjectWorldBinding.rotateSessionToken()`，保证所有断连/停止入口统一轮换会话令牌。
- **`TimelineAudioController.java`**：新增幂等清理方法 `onWorldDisconnected()`（停止播放、重置并释放全部采样器、解除旧 `TimelineModel` 监听器绑定，绝不触发音频重新生成或修改用户已删除音频），并提供 `isPlaying()` / `getSamplerCount()` / `hasBoundTimelineModel()` 供行为回归断言。
- **`DirectorClient.java`**：新增统一幂等入口 `cleanupSessionOnDisconnect()`，在 `DISCONNECT` 与 `CLIENT_STOPPING` 中调用，统一完成 `WorldPlaySession.bump()`、`WorldIdentifier.clearCache()`、`TimelineAudioController.onWorldDisconnected()`、`WorldFocusService.onWorldChangedOrDeactivated()`。

---

## 5. LC-F06 修复详情（解耦 `DirectorUIManager.render()` 懒轮询）

- **`DirectorClient.java`**：
  - 断连时（`cleanupSessionOnDisconnect()`）主动暂停并从 `DirectorServices.get().containerTimeline()` 解绑旧世界 `TimelineModel`，同时解绑 `TimelineClipBlockController` 并调用 `PointLightRuntime.clear()`，确保从世界 A 切入世界 B 后即便全程不打开 Director UI，旧世界时间线也绝不会在新世界继续运行。
  - 新增 `syncWorldContextIfReady()`，在 `JOIN` 及世界路径首次就绪的 `END_CLIENT_TICK` 调用：
    - 存档路径尚未就绪时直接返回 `false`（零写入、零覆盖）；
    - 按规范化存档根目录 `lastSyncedWorldSavePath` 去重，同世界重复打开 Director 界面或同世界切换维度（存档根目录不变）绝不触发重复重载；
    - 切入新世界时同步容器存档，若已有绑定时间线模型则按新世界重载并刷新容器引用。

---

## 6. LC-F07 修复详情（维度切换主动失效定位与高亮）

- **`DirectorClient.java`**：
  - 新增 `observeClientDimension(RegistryKey<World>)`，在 `JOIN` 与 `END_CLIENT_TICK` 中观测客户端当前维度。
  - 仅当非空维度从旧维度切换为不同新维度时调用 `WorldFocusService.getInstance().onWorldChangedOrDeactivated()`，立即失效待执行定位请求并清理旧维度高亮；绝不重载工程、不清空时间线或容器。

---

## 7. LC-F08 修复详情与全仓 `TimelineDTO` 序列化审计

- **`ProjectLoadTransaction.java`**：
  - 第 336 行（磁盘协调提交）从 `GSON.toJson(TimelineModelPersistence.toDTO(...))` 替换为 `TimelineModelPersistence.toCompactJson(TimelineModelPersistence.toDTO(liveModel, viewportState))`。
  - `TransactionJournal` 仍继续使用 `ProjectLoadTransaction.GSON`，事务日志与备份格式零变更。
- **全仓 `TimelineDTO` / `AutomationKeyframeDTO` 序列化入口审计结果**：
  1. `TimelineModelPersistence.java`：已使用注册 `AutomationKeyframeDtoTypeAdapterFactory` 的 `GSON`（`toCompactJson`）。
  2. `DirectorProjectArchive.java`：已使用 `TimelineModelPersistence.toCompactJson(...)`。
  3. `ProjectLoadTransaction.java`：**本次已修复为 `TimelineModelPersistence.toCompactJson(...)`**。
  4. `ExportTimelineSnapshot.java`：仅用于导出期内存深拷贝（`copy()`）与 SHA-256 身份摘要（`identity()`），不落盘且位于冻结导出模块内，保持不动。
  5. `ExportActorResources.java`：只读扫描，不序列化写盘。
- **50,000 AudioEvent 端到端实测（`bT18_bT19_bT20`）**：
  - 完整执行 `saveArchive(.director)` → `ProjectLoadTransaction` 协调加载落盘 `timeline_model.json` → 校验磁盘体积 `< 20 MiB`（实测约 11 MiB，远低于 64 MiB 上限，旧非紧凑路径约 38.65 MiB）→ 确认不含 `rainStrength` / `dofEnabled` / `sunElevation` 冗余字段 → 从磁盘重载并验证全部 50,000 条音频事件的 UUID、时间与轨道音量 100% 往返一致。

---

## 8. Section 10：`SelectionBatchProcessor` 与 `LassoSelectTask` 线程池审计与修复

- **调用链**：`DirectorMod.registerServerLifecycleEvents()` → `SERVER_STOPPING` → `cleanupThreadPools()` → `SelectionBatchProcessor.get().shutdown()` + `LassoSelectTask.shutdown()`。
- **审计结论**：
  - **`LassoSelectTask`**：原实现已在 `shutdown()` 中置 `executor = null` 并在 `submitBatch()` 中按需重建守护线程池；本次补充 `executor.isShutdown() || executor.isTerminated()` 防御判断。
  - **`SelectionBatchProcessor`（存在真实生命周期缺陷）**：原实现使用 `private final ExecutorService pool = Executors.newFixedThreadPool(...)`（非守护线程、`final` 不可重建），`SERVER_STOPPING` 调用 `shutdown()` 后线程池永久终止。本次将其重构为懒加载守护线程池 `getOrCreatePool()`，`shutdown()` 置 `pool = null` 且幂等，支持退出世界后再次进入安全重建。

---

## 9. 审计测试升级与 B-T01 ~ B-T22 覆盖矩阵

### 9.1 Phase 2.7.4.2-A 既有审计测试修正
- `Phase2742LifecycleAuditTest.lcT10`：由 `[DEFECT REPRODUCTION LC-F05]` 转为修复后断言（`assertNotEquals(tokenBefore, tokenAfter)`）。
- `Phase2742AsyncIsolationAuditTest.lcT12`：由 `[DEFECT REPRODUCTION LC-F03]` 转为修复后断言（世界 B 既不显示脏状态，也不生成 `containers.dat`）。
- `Phase2742AsyncIsolationAuditTest.lcT13`：修复子线程异常传播问题，改用 `ExecutorService` + `Future.get(2, TimeUnit.SECONDS)` 将子线程异常直接传播至 JUnit 主线程。
- `Phase2742WorldRecoveryAuditTest.lcF08`：由 `[DEFECT REPRODUCTION LC-F08]` 转为修复后断言（确认落盘 JSON 不含 `rainStrength` 与 `dofEnabled`）。

### 9.2 新增行为回归测试矩阵（`Phase2742BWorldIsolationFixTest` & `ProjectCommandsReloadGuardTest`）

| 场景编号 | 测试类与方法 | 验证内容 | 结论 |
|---|---|---|---|
| **B-T01** | `Phase2742BWorldIsolationFixTest.bT01_*` | 世界 A 待保存容器切入世界 B 后不污染世界 B 已有 `containers.dat`（校验原始字节未变 + 真实解码 UUID/名称/方块） | PASS |
| **B-T02** | `Phase2742BWorldIsolationFixTest.bT02_*` | 切入世界 B 加载容器后，显式定向世界 A 落盘被 `CONTAINER_REVISION` 拦截，世界 A 文件字节不变 | PASS |
| **B-T03** | `Phase2742BWorldIsolationFixTest.bT03_*` | 正常退出世界 A（模拟客户端 `DISCONNECT` 先清缓存与轮换会话后 `SERVER_STOPPING` 触发）成功落盘并准确解码容器 UUID/名称/方块 | PASS |
| **B-T04** | `Phase2742BWorldIsolationFixTest.bT04_*` | 容器保存失败（目标路径被目录阻塞）保留 `isPendingAutoSave() == true` 并记录 `PersistenceSaveStatus` 失败 | PASS |
| **B-T05 / B-T06** | `Phase2742BWorldIsolationFixTest.bT05_bT06_*` | 事务进行中 `AutoSaveManager` 与 `ContainerPersistence` 均暂缓写入且保留脏状态；提交新工程后旧代次待保存自动失效 | PASS |
| **B-T08** | `ProjectCommandsReloadGuardTest.bT08_*` | `reloadCurrentWorld()` 拒绝不可信世界绑定与存在未解决 `.tx` 日志的世界 | PASS |
| **B-T09** | `ProjectCommandsReloadGuardTest.bT09_*` | 未保存修改触发确认弹窗；取消零副作用；保存并继续时容器域写入失败中止重载并保留原工作区 | PASS |
| **B-T10** | `ProjectCommandsReloadGuardTest.bT10_*` | 干净重载同步恢复磁盘时间线与容器域 | PASS |
| **B-T11 / B-T12** | `Phase2742BWorldIsolationFixTest.bT11_bT12_*` | 断连统一轮换 `sessionToken`、停止并解绑 `TimelineAudioController`（采样器归零、停止播放）、多次调用幂等且不重新生成音频 | PASS |
| **B-T13 / B-T14 / B-T15** | `Phase2742BWorldIsolationFixTest.bT13_bT14_bT15_*` | 断连解绑旧世界 `TimelineModel`（不依赖 UI 打开）；路径未就绪时不覆盖；同世界重复同步不重载 | PASS |
| **B-T16 / B-T17** | `Phase2742BWorldIsolationFixTest.bT16_bT17_*` | 同世界维度切换（Overworld → Nether）推进 `WorldFocusService` 代次、不重载/清空工程；同维度观测不误触发 | PASS |
| **B-T18 / B-T19 / B-T20** | `Phase2742BWorldIsolationFixTest.bT18_bT19_bT20_*` | 50,000 AudioEvent 端到端 `.director` 导出 → `ProjectLoadTransaction` 加载落盘 → 体积与冗余字段断言 → 重载往返一致性 | PASS |
| **B-T21** | `ProjectCommandsReloadGuardTest.bT21_*` | 真实调用 `handleOpenProjectSelection(null / blank)` 验证文件选择取消零副作用（替代原代理用例 `LC-T05`） | PASS |
| **Section 10** | `Phase2742BWorldIsolationFixTest.section10_*` | `SelectionBatchProcessor` 与 `LassoSelectTask` 关闭后幂等安全且可重建 | PASS |

### 9.3 覆盖边界诚实说明（与 Phase 2.7.4.2-A 复核对齐）
- `LC-T20` / `LC-T21`（真实 `ServerWorld` 异步方块恢复幂等性与手动隐藏方块保护）：无头单测不含真实 `ServerWorld`，**仍标记为 `MANUAL_REQUIRED`，并留待 Phase 2.7.4.2-C 专项处理**。
- `LC-T24`（真实视频导出进程中的 UI/自动保存互斥）：代码级已接入 `VideoExportManager.getInstance().isExporting()` 守卫，真实 FFmpeg 导出并发仍列为真机回归项。

---

## 10. 冻结模块保护核验

本次修改严格限于以下 10 个生产文件（均为持久化、命令、生命周期与线程池边界）：
- `DirectorMod.java`
- `DirectorClient.java`
- `WorldPlaySession.java`
- `ContainerPersistence.java`
- `ProjectLoadTransaction.java`
- `ProjectCommandsImpl.java`
- `TimelineAudioController.java`
- `AutoSaveManager.java`
- `SelectionBatchProcessor.java`
- `LassoSelectTask.java`

**零修改**以下已冻结模块：
- Schema v2 / Archive Format v2 / 事务日志与备份格式 / `COMMITTED` 不可逆边界 / 双域写保护机制；
- B.3 核心渲染管线 / 虚实方块交接 / 容器建拆动画算法；
- 音频生成算法 / A2 自动拆轨；
- 视频导出核心管线 / 世界对象定位取景算法 / 演员运行时与 DTO。

---

## 11. 遗留风险与 Phase 2.7.4.2-C 交接清单

1. **LC-F01（P0，延期至 Phase 2.7.4.2-C）**：旧工程容器异步恢复任务（`ContainerVisibilityService.showContainer`）与新工程容器激活/动画任务之间尚无真实世界交接屏障，同 UUID 或空间坐标重叠容器在真实服务端中仍存在异步方块写入竞争风险。
2. **LC-F02（P1，延期至 Phase 2.7.4.2-C）**：`ProjectLoadTransaction` 在 `WorldRestoreStatus.FAILED` 时仍返回 `LoadResult.ok(...)`，需在 C 阶段建立明确的部分降级状态与 UI 反馈。
3. **真机专项回归建议（可在进入 C 阶段前或与 C 阶段合并执行）**：
   - 世界 A 修改容器后立即保存并退出至主菜单，再进入世界 B → 确认世界 A 保存成功且世界 B 容器无串档；
   - 主世界开启对象定位高亮后进入下界 → 确认旧维度高亮立即消失且工程未重载；
   - 存在未保存修改时点击「重新加载当前世界」→ 验证确认弹窗、取消零副作用与保存失败中止行为。

---

## 12. 自动化构建与测试证据

- **执行命令**：`.\gradlew.bat test build --rerun-tasks`
- **构建结果**：`BUILD SUCCESSFUL in 2m 28s`
- **JUnit XML 汇总**：
  - 测试套件数：`491`
  - 测试总数：`3,022`（较 Phase 2.7.4.2-A 基线 `3,008` 净增 `14` 项）
  - 通过：`3,019`
  - 失败：`0`
  - 错误：`0`
  - 跳过：`3`（均为依赖本机 FFmpeg 的既有集成测试）
