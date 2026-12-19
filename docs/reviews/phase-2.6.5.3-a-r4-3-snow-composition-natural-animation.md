# Director — Phase 2.6.5.3-A-R4.3 验收报告
## 容器积雪污染修复与自然积雪动画系统

- **Review Baseline**: `1ea11d848879d2d66f465a4518cf185a2ff24e30`
- **Build & Test**: `gradlew.bat test build` — **BUILD SUCCESSFUL**（2,562 tests completed, 0 failed, 3 skipped）

---

## 1. 实际复现的根本原因

### 1.1 DIR-040-01：客户端与服务端积雪恢复集合不完整与异步任务被二次关闭取消（P0）

1. **客户端恢复消耗了服务端恢复集合**：
   在旧版 `SeasonSnowManager.restoreAll()` 中，第 1116 行根据 `sessionSeasonPlaced` 构建 `placedRestore`，随后在第 1131–1157 行遍历 `snowMap` 恢复客户端方块并执行 `placedRestore.remove(pos)`，最后把被删减后的 `placedRestore` 传给 `scheduleIntegratedServerSnowRestore()`。这意味着**所有仍在 `snowMap` 中的活跃积雪被客户端恢复后都从服务端恢复列表中移除了**，集成服务端根本收不到这些坐标。
2. **关闭链二次 `restoreAll(null)` 递增 `purgeToken` 导致服务端恢复任务自取消（新发现根因）**：
   `DirectorScreen.performCloseCleanup()` 依次调用 `exitDirectorMode() -> forceDeactivateDirectorMode() -> SeasonWorldEffects.clear()`（内部先调用 `TimelineSeasonController.clear() -> SeasonSnowManager.shutdown()`，再调用 `SeasonSnowManager.shutdown()`），紧接着第 571 行又调用 `TimelineSeasonController.clear() -> SeasonSnowManager.shutdown()`。第一次 `restoreAll(ownerWorld)` 递增 `purgeToken` 并向集成服务端投递异步恢复任务；紧随其后的 `restoreAll(null)` 再次执行 `purgeToken.incrementAndGet()`，导致集成服务端任务执行时 `expectedToken != purgeToken.get()` 而直接跳过！
3. **关闭期间容器时间线任务竞态**：
   播放过程中关闭 Director 时，`ContainerVisibilityService` 服务端队列（`submittedTargets` / `timelineWork` / `preparations`）仍可能继续写入方块，且 `clearSessionStateOnly()` 在客户端线程立即清空了 `sessionSeasonPlaced`，使尚未完成的服务端恢复期间容器失去季节所有权感知。

### 1.2 DIR-040-02：容器与快照入口未完全统一基础方块解析（P0）

除 `ContainerVisibilityService.restoreBlockEntry()` 外，排查发现多处入口绕过了统一的基础方块解析逻辑：
- `ContainerPersistence.encodeContainer()`：直接序列化 `BlockStore.raw()`，未经过 `SeasonComposition` 过滤当前会话临时积雪。
- `BlockStore.apply(ServerWorld)`：直接写回 `entry.state`，未拦截季节临时积雪也未通知 `SeasonComposition.notifyBaseBlockCommitted`。
- `WorldSnapshotManager.captureBlocks()` / `restoreBlocks()`：直接捕获和写回 `world.getBlockState(pos)`，未通过 `SeasonComposition.baseStateForCapture` / `rejectSnowAsContainerBase`。
- `ContainerVisibilityService.TimelinePreparation.process()`：仅以 `!world.getBlockState(pos).isAir()` 判定容器方块是否已显示，导致落在空气基线上的临时季节积雪被误判为“容器已显示方块”。

### 1.3 建筑内部误刷雪（新发现根因）

`SeasonSnowManager.findSnowPlacePosition()` 原实现从顶部向下扫描时，遇到上方非空气/非雪的屋顶方块会 `continue` 继续向下穿透扫描，最终在建筑室内地面找到上方为空气的位置并刷出积雪。现已修正为遇到流体、冰面、实体/有碰撞箱阻挡物或顶面被占据的屋顶即停止扫描并返回 `null`。

### 1.4 DIR-040-03 / DIR-040-04：条带状积雪的实际产生原因（P1）

并非缺少噪波，而是**三个因素叠加导致**：
1. **`snowAnimationQueue` 按 `ConcurrentHashMap` 桶序分批提交（最主要原因）**：`BlockPos.hashCode()` 为 `(y + 31*z)*31 + x`，相邻 X 坐标落在相邻桶内。每 tick 预算 512 格按桶序排空时，画面呈现明显的宽条带/铺地毯式推进。
2. **`SeasonScanWindow.moveTo()` 按同心方形环逐边入队**：按 `r = 0..128` 方形边依次扫描，每 tick 512 列导致首次扫描呈矩形波纹向外扩张。
3. **`meltDelay` 为死代码且缺少统一连续厚度采样**：`SnowRecord.meltDelay` 赋值后从未在 `animateSnowLayers()` 中读取，且未按噪波等高线顺序调度更新。

---

## 2. 客户端与服务端恢复调用链

修改后恢复调用链：
1. `DirectorScreen.performCloseCleanup()`
   - 首先调用 `ContainerVisibilityService.cancelTimelineWorkOnClose()`，立即清空 `submittedTargets` 并在服务端线程取消在途 `timelineWork` / `timelineVisibilityTargets` / `preparations`。
   - 调用 `exitDirectorMode()` -> `WorldSnapshotManager.restoreSnapshot()`（跳过被 `rejectSnowAsContainerBase` 拦截的季节临时积雪）-> `DirectorClientController.forceDeactivateDirectorMode()` -> `SeasonWorldEffects.clear()` -> `SeasonSnowManager.shutdown()` -> `restoreAll(ownerWorld)`。
2. `SeasonSnowManager.restoreAll(ClientWorld world)`
   - 构建完整且不可变的 `SnowRestorePlan`（含 `planId`、`sessionGeneration`、`worldKey`、不可变 `entries` 映射，合并 `sessionSeasonPlaced` 与非 VIRTUAL 活跃 `snowMap`，绝不包含仅有 `sessionTouched` 的坐标）。
   - 将 `plan` 登记至 `inFlightServerPlans`，保持跨线程季节所有权可见直至服务端完成。
   - **客户端恢复**：只读遍历 `plan.entries()`，校验 `SnowRestorePlan.shouldApplyRestore(...)`，标记 `plan.markClientCompleted(clientRestored)`，绝不修改或消耗 `plan`。
   - **服务端恢复**：`scheduleIntegratedServerSnowRestore(world, plan, token)` 将同一份完整 `plan` 投递到集成服务端，逐格校验世界身份、区块加载、新会话抢占（`isReclaimedByNewerSession`）及当前方块仍为 `Blocks.SNOW`（不覆盖用户后续编辑），恢复至 `entry.resolvedRestoreState()`（保留天然雪基线），标记 `plan.markServerCompleted(cleared)` 后移出 `inFlightServerPlans`。
   - 后续幂等调用 `restoreAll(null)` 在无残留会话数据时不再递增 `purgeToken`，不会误取消正在排队的服务端恢复任务。

---

## 3. 容器污染的具体写入路径与统一治理

| 入口 | 修改内容 |
|---|---|
| `BlockStore.putCaptured` | 经 `SeasonComposition.baseStateForCapture(world, pos, raw, null, side)` 解析基础方块，临时积雪不进入快照 |
| `BlockStore.apply` | 写回前经 `rejectSnowAsContainerBase` 拦截并解析基线，写入后通知 `notifyBaseBlockCommitted` |
| `ContainerPersistence.encodeContainer` | 序列化前经 `SeasonComposition.baseStateForPersistence` 过滤当前会话临时积雪，防止写入 `containers.dat` |
| `ContainerVisibilityService.TimelinePreparation` | 通过 `isTemporarySeasonSnowOnAir` 避免将空气上的临时积雪误判为已显示容器方块 |
| `ContainerVisibilityService.hideBlockAt` / `restoreBlockEntry` | 统一基线解析、`mayClearSeasonLeftoverSnow`（含 `inFlightServerPlans`）、写入追踪与 `notifyBaseBlockCommitted` |
| `WorldSnapshotManager.captureBlocks` / `restoreBlocks` | 捕获走 `baseStateForCapture`，恢复跳过 `rejectSnowAsContainerBase` |
| `DirectorScreen.performCloseCleanup` | 关闭前调用 `visibility.cancelTimelineWorkOnClose()` 阻断关闭期容器写回 |

新增默认关闭、有界输出（预算可配 + 256 条环形缓冲）的方块级诊断追踪 `SeasonComposition.traceWrite(...)` / `BlockWriteTrace`，记录 `BlockPos`、写入来源、`Side`（CLIENT/SERVER）、原始/当前/目标 `BlockState`、容器 ID、季节所有权状态、会话 ID 与时间轴时间。

---

## 4. 历史污染与新污染的区别

`SeasonComposition.SnowCategory` 明确区分三类雪层：
- **A 类（`NEW_SESSION_TEMPORARY`）**：本次会话产生的临时季节积雪（具备 `ownsPosition` / `sessionSeasonPlaced` / `inFlightServerPlans` / 非雪基线覆雪证明），自动拦截、自动恢复。
- **B 类（`HISTORICAL_POLLUTION_CANDIDATE`）**：旧版本已写入容器快照、本次会话无季节来源记录的雪层。通过 `SeasonComposition.auditContainerSnow(container)` 非破坏性审计识别，仅在用户显式确认目标坐标后调用 `cleanConfirmedHistoricalSnow(container, confirmedPositions)` 做局部清理，禁止全区域无条件删除 `Blocks.SNOW`。
- **C 类（`NATURAL_OR_USER_SNOW`）**：原始基线为雪层或天然/用户放置的雪层，永久保留，不被清理。

---

## 5. 修改前后所有权模型

- **修改前**：客户端与服务端共享可变 `placedRestore` 且客户端恢复后删除条目；`clearSessionStateOnly()` 立即清空记录导致服务端恢复前所有权丢失；二次空关闭递增 `purgeToken` 取消服务端恢复。
- **修改后**：确立三层模型（Layer 1 真实世界 / Layer 2 容器动画有效表面 / Layer 3 季节视觉层）。恢复阶段由不可变 `SnowRestorePlan` 独立追踪 `clientCompleted` 与 `serverCompleted`，`inFlightServerPlans` 在服务端完成前持续向容器可见性提供所有权与基线信息。

---

## 6. 新噪波算法与时间轴采样规则

1. **三尺度空间噪波（`NoiseField`）**：
   $$N(p) = 0.55 N_1(p) + 0.30 N_2(p) + 0.15 N_3(p)$$
   - 低频 $N_1$：尺度 `48` 格，权重 `0.55`（大片积雪区域）
   - 中频 $N_2$：尺度 `12` 格，权重 `0.30`（不规则斑块）
   - 高频 $N_3$：尺度 `3` 格，权重 `0.15`（边缘细节）
   - 全部基于固定世界坐标与固定种子，无每帧随机。
2. **统一确定性采样器（`SnowTargetSampler`）**：
   - 输入：世界坐标、季节覆盖率、季节厚度、雪线高度、固定覆盖/厚度噪波、表面类型（`SOLID_FLAT` / `SLOPE_OR_STAIR` / `LEAVES` / `NONE`）、有效表面标记。
   - 计算：`altitudeFactor = smoothstep(snowline-12, snowline+12, y)`，`localCoverage = smoothstep(threshold, threshold + 0.14, effectiveCoverage)`，厚度按 `localCoverage` 与 `localThickness` 连续变化并量化至 `0..8` 层（树冠限 1 层，台阶/半砖限 4 层且阈值偏移 +0.06）。
   - 覆盖率为 0 或厚度为 0 或表面无效时严格返回 `SnowTarget.NONE`。
   - 正常播放、跳转、倒放、导出共用同一无状态函数，结果完全一致。
3. **无条带确定性调度**：
   - `SeasonScanWindow` 在 16 格距离壳层内按 `NoiseField.spatialOrderKey(x, z)` 交错排序。
   - `SeasonSnowManager.selectOrderedAnimationBatch` 按噪波等高线优先级（增雪时斑块中心优先向外扩张，融雪时斑块边缘优先向内收缩）+ `spatialOrderKey` 确定性调度，彻底消除 `HashMap` 桶序条带。
   - VIRTUAL 模式更新预算提升至 `8192/tick`，并配合 `dirtyVirtualChunks` 在 `SeasonOverlayRenderer` 中实现按脏区块局部缓存重建。

---

## 7. 自动化测试及实际断言

新增回归测试套件：
- [`SeasonSnowWorldSafetyRegressionTest.java`](../../src/test/java/com/director/season/SeasonSnowWorldSafetyRegressionTest.java)（9 个用例）：
  - 客户端已恢复但服务端未恢复：断言客户端 `SimBlock.AIR`、服务端仍为 `SNOW_3/SNOW_5`，二次 `restoreAll(null)` 后 `inFlightServerPlans` 仍在且服务端执行同一 `SnowRestorePlan` 后恢复全部坐标为 `AIR`。
  - 异步服务端恢复不覆盖用户编辑：断言用户改为 `STONE` 的格保持 `STONE`，仅 `SNOW_2` 恢复为 `AIR`。
  - 天然雪基线保护：断言 `SNOW_6` 恢复至原始 `SNOW_2`，未触及的天然雪保持 `SNOW_2`。
  - `sessionTouched` 单独不进入 `SnowRestorePlan`。
  - 关闭后立即重开保护新会话：旧计划对新会话已重新声明的坐标写入 0 格。
  - A/B/C 三类雪层来源分类断言。
  - 播放中关闭取消待处理容器可见性目标（`submitted == 0`, `working == 0`）。
  - 方块级诊断追踪默认关闭、开启后严格遵守输出预算并记录完整字段。
  - VIRTUAL 模式零真实写入、`buildRestorePlan` 为空、增量脏区块追踪及关闭清空。
- [`SeasonNaturalSnowAnimationTest.java`](../../src/test/java/com/director/season/SeasonNaturalSnowAnimationTest.java)（7 个用例）：
  - 固定种子重复分布一致；
  - 覆盖率/厚度为 0 及无效表面零积雪；
  - 覆盖率递增单调扩张变厚、递减单调变薄收缩至 0；
  - 正放、跳转、倒放、导出采样完全一致；
  - 不同扫描顺序（正序/倒序/随机）与不同每 tick 预算（512/64/17）收敛至完全相同的最终分布；
  - 海拔与表面类型（平顶/台阶/树叶）行为断言；
  - 动画批调度确定性且空间跨度覆盖全场（非窄条带）。

---

## 8. 性能影响

- `SeasonScanWindow` 仅在玩家跨区块移动时按 16 格壳层排序一次，稳态无额外开销。
- `selectOrderedAnimationBatch` 仅在 `snowAnimationQueue` 非空时运行，静止/暂停时队列为空、零开销。
- `SeasonOverlayRenderer` 改为按 `dirtyVirtualChunks` 增量重建脏区块分区，容器局部建筑变化时不再全量重建所有区块渲染条目。
- 诊断追踪默认关闭，热路径仅一次 `volatile boolean` 判断。

---

## 9. 待真机验证项目

1. LEGACY 模式下：冬季建筑生成 -> 过渡至夏季 -> 关闭 Director -> 重进存档，验证容器选区无残留可破坏积雪且天然雪完整保留。
2. 播放中（大容器 44K 方块）直接关闭并立即重新打开 Director，验证无服务端残留雪与无崩溃。
3. 夏季 -> 冬季 -> 夏季全流程观察积雪是否呈不规则有机斑块自然扩张与消融、无宽条带扫过现象，且建筑室内无误刷雪。
4. 切换 `seasonBackend = VIRTUAL` 验证建筑生成/消失时屋顶虚拟积雪同步出现与消失、零真实世界积雪写入、关闭 Director 即释放。
5. 视频导出与实时预览在同一时间点对比积雪形态一致性。

---

## 10. 构建结果与最终 Commit SHA

- **命令**：`.\gradlew.bat test build`
- **结果**：`BUILD SUCCESSFUL`（2,562 tests passed, 0 failed, 3 skipped）
- **Commit SHA**：`cb5d6085c08d688c25c217823bde7175a05e8758`（实现与测试提交）
