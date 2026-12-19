# Director — Phase 2.6.5.3-A-R4.4-R1 审查与修复报告
## 虚拟冰面缓存生命周期与运行时一致性

- **Review Baseline**: `cb79770b9252506c083de395e51e15a934da04ec`（核心实现 `1e5ea76ecb7c3fd1dd3ca5d77c521627ad2b18f1`）
- **Build & Test**: `gradlew.bat test build` — **BUILD SUCCESSFUL**（2,580 tests completed, 0 failed, 3 skipped）

---

## 1. 六项审查问题的逐项结论

| 编号 | 问题 | 结论 | 处理方式 |
|---|---|---|---|
| **DIR-042-01** | 水面失效后孤立虚拟冰面 | **确认缺陷，已修复** | 分离 `waterByColumn`（几何索引）与 `virtualIceByColumn`（活跃冰面索引）；每次列扫描均执行 `reconcileColumnVirtualIce(x, z, surface)` 差集清理 |
| **DIR-042-02** | 退出扫描窗口时水面网格未恢复 | **确认缺陷，已修复** | `retireVirtualOutsideWindow()` 区分区块卸载（仅释放内存）与区块仍加载（释放冰面并请求局部区块段重建）；按 `ownerWorldIdentity` 隔离世界重建请求 |
| **DIR-042-03** | 岸线变化未更新周围结冰阈值 | **确认缺陷，已修复** | `invalidateColumn()` 增加有界半径 8 格邻域检查，仅失效邻域内**已有水面缓存**列，合并去重、零全湖扫描、无循环失效 |
| **DIR-042-04** | 连续季节变化评估队列重建开销与饥饿风险 | **确认优化项，已修复并补齐统计** | `rebuildVirtualEvalQueue()` 改为仅入队状态实际翻转的增量（delta）单元，并新增 `SeasonPerfStats` 队列/排序/状态变更/区块重建统计 |
| **DIR-042-05** | 演员虚拟冰面支撑与导出/跳转采样顺序 | **确认时序缺口，已修复** | 为 `ActorGroundTerrain` 增加世界身份校验 `isVirtualIceAt(world, pos)`；在 `TimelinePlaybackSampler.driveFullWorldSample()` 中推进虚拟冰面后再执行演员更新；在 `SeasonWorldEffects.awaitTerrain()` 中若虚拟冰面版本变化则刷新演员 |
| **DIR-042-06** | 自动化测试未覆盖生产状态转换路径 | **确认并补全** | 抽取轻量 `VirtualWorldAccess` 适配层，新增 8 个直走生产状态机 `tickVirtualWithAccess` 的回归测试 |

---

## 2. 实际调用链与确认缺陷证据

### 2.1 虚拟冰面缓存生命周期调用链
1. 外部/容器修改方块 -> `SeasonComposition.notifyBaseBlockCommitted(pos)` -> `SeasonWorldEffects.noteExternalBlockWrite(pos)` -> `flushDirtyColumns()` -> `WaterFreezeManager.invalidateColumn(pos)`：
   - 删除该列及 8 格半径内已有水面缓存列的 `waterByColumn` / `waterSurfaceCache` 并入队 `scanWindow`；
   - **保留 `virtualIceByColumn` / `virtualIcePositions`**，避免水面未变时出现 1 帧闪烁。
2. 下一 tick `WaterFreezeManager.tickVirtualWithAccess()` 扫描该列：
   - 调用 `reconcileColumnVirtualIce(x, z, discoveredSurface)`：
     - 若水面消失（`discoveredSurface == null`）或水面高度变化（`!existing.equals(discoveredSurface)`）：从 `virtualIcePositions`、`virtualIceByColumn`、`virtualIceByChunk` 同步移除，标记 `dirtyVirtualIceChunks`、递增 `iceDataVersion`、请求局部区块段重建并通知 `SeasonSnowManager.invalidateColumn(oldPos)`。
     - 若水面仍在原位且目标仍结冰：`addVirtualIce` 幂等返回 `false`，零闪烁、零多余版本递增、零多余区块段重建。
3. 相机移动或区块卸载 -> `retireVirtualOutsideWindow(access)`：
   - 区块已卸载（`!loaded`）：仅清理内存缓存与索引，不请求重建。
   - 区块仍加载但离开 128 格扫描窗（`loaded && !scanWindow.contains(pos)`）：移除虚拟冰面并调用 `markSectionForRebuild(pos)`，恢复原版水体网格烘焙。
4. 世界/维度切换：
   - `ownerWorldIdentity != worldId` 时先清空 `pendingSectionRebuilds`（不应用到新世界），再切换身份。

### 2.2 演员冰面支撑与导出采样调用链（DIR-042-05）
- **原时序缺口**：在 `TimelinePlaybackSampler.driveFullWorldSample()` 中，`TimelineSeasonController.onTimelineTick(t)` 仅标记 `WaterFreezeManager.virtualCoverageDirty = true`，紧接着 `ActorRuntimeController.update()` 便调用 `ActorGroundTerrain` 查询虚拟冰面，而 `WaterFreezeManager.tick()` 直到渲染帧或 `VideoRenderPipeline.awaitScene() -> SeasonWorldEffects.awaitTerrain()` 才运行。随机跳转（夏↔冬）或导出首帧时，演员可能读到上一帧的旧冰面状态。
- **最小修复**：
  1. `TimelinePlaybackSampler.driveFullWorldSample()` 在 `TimelineSeasonController.onTimelineTick(t)` 后、`ActorRuntimeController.update()` 前，若处于 `VIRTUAL` 模式且 `WaterFreezeManager.hasPendingWork()`，先推进一次纯内存的 `WaterFreezeManager.tick()`。
  2. `SeasonWorldEffects.awaitTerrain()` 记录 `iceDataVersion` 前后变化，若导出等待期间虚拟冰面状态有更新，自动刷新一次 `ActorRuntimeController.update()`。
  3. `ActorGroundTerrain` 改用 `WaterFreezeManager.isVirtualIceAt(world, pos)`，校验世界身份，杜绝跨维度误支撑。

---

## 3. 修改文件及原因

- [`WaterFreezeManager.java`](../../src/main/java/com/director/season/WaterFreezeManager.java)：修复 DIR-042-01/02/03/04，引入 `VirtualWorldAccess` 生产适配层、`virtualIceByColumn` 独立索引、`reconcileColumnVirtualIce`、加载态区分退窗重建、8 格有界岸线邻域失效与增量评估队列。
- [`SeasonPerfStats.java`](../../src/main/java/com/director/season/SeasonPerfStats.java)：新增 `iceWaterCacheSize`、`iceEvalQueueRebuilds`、`iceEvalQueueSortNanos`、`iceEvalQueueRemaining`、`iceStateChanges`、`iceSectionRebuilds` 统计项。
- [`ActorGroundTerrain.java`](../../src/main/java/com/director/actor/path/ActorGroundTerrain.java)：改用世界限定的 `isVirtualIceAt(world, pos)`。
- [`TimelinePlaybackSampler.java`](../../src/main/java/com/director/timeline/playback/TimelinePlaybackSampler.java)：在季节采样后、演员更新前同步推进虚拟冰面（VIRTUAL 模式）。
- [`SeasonWorldEffects.java`](../../src/main/java/com/director/season/SeasonWorldEffects.java)：`awaitTerrain()` 检测到虚拟冰面版本变化时刷新 `ActorRuntimeController`。
- [`SeasonVirtualIceLifecycleTest.java`](../../src/test/java/com/director/season/SeasonVirtualIceLifecycleTest.java)：新增 8 个直走生产状态机的生命周期与边界回归测试。

---

## 4. 新增生产路径测试（DIR-042-06）

[`SeasonVirtualIceLifecycleTest.java`](../../src/test/java/com/director/season/SeasonVirtualIceLifecycleTest.java) 通过 `SimulatedWaterWorld` 实现 `VirtualWorldAccess`，直接驱动生产 `tickVirtualWithAccess` / `invalidateColumn` / `applySeasonSample`：
1. `dir042_01_invalidateAndRescanEvictsOrphanedIceWhenWaterReplacedBySolid`：验证结冰 -> 容器替换为固体 -> `invalidateColumn` -> 复扫驱逐孤立冰面、触发区块段重建与雪列失效，且 `iceWorldWrites == 0`。
2. `dir042_01_waterHeightChangeInSameColumnEvictsOldHeightAndFreezesNewHeight`：验证同列水面由 `y=62` 变为 `y=65` 时旧高度冰面彻底清除、新高度结冰。
3. `dir042_01_invalidateWhenWaterStillExistsDoesNotFlickerOrRebuildUnnecessarily`：验证水面未变时复扫不递增 `iceDataVersion`、不触发多余区块重建。
4. `dir042_02_retiringOutsideScanWindowWhileChunkLoadedRestoresVanillaWaterMesh`：验证相机移出 128 格但区块仍加载时，移除冰面并向原区块段派发重建请求。
5. `dir042_02_unloadedChunkRetiresWithoutSchedulingSectionRebuild`：验证区块卸载时仅释放缓存，不派发无效重建。
6. `dir042_03_shorelineChangeUpdatesNeighboringWaterThresholdWithinBoundedRadius`：验证湖中建岛后 2 格内邻近水面重算 `shoreDistance=2` 且阈值降低，而 20 格外远端水面缓存不受打扰。
7. `dir042_04_deltaEvalQueueOnlyProcessesThresholdCrossingCells`：验证连续变化时增量队列排空无残留且零世界写入。
8. `dir042_02_worldSwitchDoesNotLeakOldWorldSectionRebuilds`：验证切换世界后旧世界重建请求不泄露到新世界。

---

## 5. 性能统计与待真机验收事项

- **性能统计**：增量评估队列仅对状态翻转的格进行排序，配合 `SeasonPerfStats` 中 6 项新增计数器可在真机大水域场景下直接观测排序耗时与队列残留。
- **待真机验收事项**：
  1. 容器在结冰湖泊中生成建筑/填埋水面/改变水池高度时，确认无孤立悬空冰面与残留积雪。
  2. 长距离高速运镜飞离结冰湖泊再飞回，确认退出 128 格范围后原版水面立即恢复无空洞。
  3. 在湖中央用容器生成/移除小岛，确认周围岸边结冰自然适应新岸线。
  4. 在时间轴从夏季直接跳转冬季并导出视频，确认演员在冰面上的贴地位置与实时预览完全一致。

---

## 6. 构建结果与最终 Commit SHA

- **命令**：`.\gradlew.bat test build`
- **结果**：`BUILD SUCCESSFUL`（2,580 tests passed, 0 failed, 3 skipped）
- **Commit SHA**：`807be19371bd339c3fc27261bb940de06c153ff0`（实现与测试提交）
