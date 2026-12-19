# Director — Phase 2.6.5.3-A-R4.4 验收报告
## Virtual Ice System / 虚拟结冰系统（方案 A）

- **Review Baseline**: `44529c2f732b7a4fedc994a7d8ddfcaad3efe5b9`
- **Build & Test**: `gradlew.bat test build` — **BUILD SUCCESSFUL**（2,572 tests completed, 0 failed, 3 skipped）

---

## 1. 原有结冰调用链

改造前（LEGACY）：
1. `TimelineSeasonController.propagateToWorld()` -> `WaterFreezeManager.applySeasonSample(sample)`。
2. `SeasonWorldEffects.tick()` / `awaitTerrain()` -> `WaterFreezeManager.tick(client.world, cameraPos)`（此前排在 `SeasonSnowManager.tick` 之后）。
3. `WaterFreezeManager` 使用 `SeasonScanWindow(128)` 扫描水面后，在 `evaluate(pos)` 中直接执行 `ownerWorld.setBlockState(pos, Blocks.ICE.getDefaultState(), 3)` 与解冻时的 `ownerWorld.setBlockState(pos, water, 3)`，依赖 `originalWaterStates` / `ownedIceStates` 恢复真实世界方块。

---

## 2. 虚拟结冰数据模型（DIR-041-01）

在 `WaterFreezeManager` 中扩展轻量级虚拟冰面数据模型（保留 `LEGACY` 后端兼容）：
- `WaterSurfaceCell(pos, iceNoise, shoreDistance, threshold, originalWaterState)`：缓存暴露在天空下的静水水面几何属性。
- `waterSurfaceCache`（`ConcurrentHashMap<BlockPos, WaterSurfaceCell>`）+ `waterByColumn`（`XZ -> Set<BlockPos>`）实现 O(1) 局部列失效。
- `virtualIcePositions`（`ConcurrentHashMap.newKeySet()`）：线程安全供流体抑制 Mixin、虚拟积雪和演员地面碰撞读取。
- `virtualIceByChunk`（`ChunkKey -> Set<BlockPos>`）+ `dirtyVirtualIceChunks` + `iceDataVersion`（`AtomicLong`）：区块级增量渲染缓存索引，仅在成员实际变化时递增版本。
- **零写入保障**：`VIRTUAL` 模式下不调用 `setBlockState`、不修改 `FluidState`、不产生真实碰撞方块、不污染容器快照。

---

## 3. 自然结冰算法（DIR-041-02）

新增无状态确定性采样器 [`IceTargetSampler.java`](../../src/main/java/com/director/season/IceTargetSampler.java)：
- 复用 `NoiseField.iceCoverage(pos)` 固定世界坐标噪波，并结合**有界局部岸边距离**（`MAX_SHORE_SEARCH_RADIUS = 8` 格环形搜索，绝不无界搜索世界）：
  $$\text{threshold}(p) = \text{clamp}\left(0.45 \cdot \frac{d_{\text{shore}} - 1}{8} + 0.55 \cdot N_{\text{ice}}(p),\; 0,\; 0.98\right)$$
- 保留原最大有效结冰上限 `MAX_EFFECTIVE_FREEZE = 0.92f` 与 `MIN_ACTIVE_FREEZE = 0.01f`（结冰强度为 0 时虚拟冰面完全消失）。
- 效果特性：岸边（$d=1$）优先结冰并沿不规则噪波边界向湖心/河心扩张；小池塘易完全封冻，宽河流两岸先冻；解冻逆向收缩；正放/倒放/跳转/导出完全一致。
- 仅扫描 `Heightmap.Type.WORLD_SURFACE` 暴露静水水面（`fluidState.isStill()`），自动排除地下水体、瀑布与天然冰块。
- 评估队列按阈值 + `NoiseField.spatialOrderKey` 确定性排序，杜绝按扫描顺序或桶序产生的机械条带。

---

## 4. 渲染方案（DIR-041-04）

1. **原水面格精确覆盖（不高出水面）**：虚拟冰面严格渲染在原水方块坐标 `pos`（绝不在 `pos.up()`）。
2. **局部水面网格抑制**：在 [`BlockRenderManagerMixin.java`](../../src/main/java/com/director/mixin/BlockRenderManagerMixin.java) 中注入 `renderFluid(...)`，仅当 `WaterFreezeManager.get().isVirtualIceAt(pos)` 为 `true` 时取消原版水体烘焙（排除 `WholeContainerRenderView`），并按 `ChunkSectionPos` 合并触发受影响区块段的局部重建，彻底消除冰水双层重叠闪烁与 Z-fighting。
3. **半透明冰面统一渲染**：扩展 [`SeasonOverlayRenderer.java`](../../src/main/java/com/director/season/SeasonOverlayRenderer.java) 增加独立区块缓存 `iceEntriesByChunk` 与增量脏区块重建 `ensureIceEntryCache`。采用原生 `Blocks.ICE` 模型与 `virtualIceVisualState()`（`suppressWorldRendering = true`, `depthWrite = true`），经 `BlockAnimationRenderer` 自动路由至 `WholeContainerRenderLayers.FADED`（`BlendFunction.TRANSLUCENT` + 深度写入 + 原版光照/AO + 相邻冰面内部面剔除）。先渲染不透明虚拟积雪再渲染半透明虚拟冰面，保证冰面积雪深度排序正确。

---

## 5. 容器联动机制与演员冰面行走（DIR-041-03 & 方案 A）

- **容器水面联动**：复用 `SeasonWorldEffects.dirtyColumns` -> `WaterFreezeManager.invalidateColumn(pos)`。列失效时清除该列水体缓存并优先重新入队扫描（不提前闪烁移除仍存在的水面），下一 tick 确认水面消失或被固体替换后立即驱逐该格虚拟冰面并触发局部区块段重建，同时单向通知 `SeasonSnowManager` 刷新该列。
- **演员虚拟冰面行走（方案 A）**：在 [`ActorGroundTerrain.java`](../../src/main/java/com/director/actor/path/ActorGroundTerrain.java) 的世界碰撞查询中读取 `WaterFreezeManager.get().isVirtualIceAt(pos)`，对活跃虚拟冰面返回只读的 `[x, y, z]..[x+1, y+1, z+1]` 支撑盒，使动画中的演员可在虚拟冰面上自然行走，同时保持世界零方块写入、零真实碰撞体污染。

---

## 6. 冰面积雪组合规则（DIR-041-05）

- 在 [`SeasonWorldEffects.java`](../../src/main/java/com/director/season/SeasonWorldEffects.java) 的 `tick()` 与 `awaitTerrain()` 中确立严格执行顺序：**先 `WaterFreezeManager.tick` -> 再 `SeasonSnowManager.tick` -> 统一渲染**，确保实时预览与视频导出一致。
- 在 [`SeasonSnowManager.java`](../../src/main/java/com/director/season/SeasonSnowManager.java) 的 `findSnowPlacePosition` 中，若扫描遇到 `FluidBlock` 且 `SeasonBackend.isVirtual() && WaterFreezeManager.get().isVirtualIceAt(mutable)` 且上方为空气/雪，则返回 `mutable.up()` 作为有效虚拟积雪支撑面；未结冰水面仍返回 `null`。
- 虚拟冰面解冻或消失时单向调用 `SeasonSnowManager.invalidateColumn(pos)`，同步移除其上虚拟积雪，绝不形成循环依赖，也不允许雪漂浮在解冻水面上。

---

## 7. 性能统计与实际世界写入次数（DIR-041-06）

- 在 [`SeasonPerfStats.java`](../../src/main/java/com/director/season/SeasonPerfStats.java) 新增 `totalIceCells`、`visibleIceCells`、`iceDataVersionBumps`、`iceMeshRebuilds`、`iceWorldWrites` 计数器并汇总至 `summaryLine()`（默认无刷屏日志）。
- **实际世界写入次数（VIRTUAL 模式）**：`iceWorldWrites = 0`，`worldWrites = 0`（经自动化回归测试断言验证）。

---

## 8. 自动化测试结果

新增 [`SeasonVirtualIceSystemTest.java`](../../src/test/java/com/director/season/SeasonVirtualIceSystemTest.java)（9 个用例）：
- `zeroFreezeStrengthProducesNoVirtualIce`：断言结冰强度为 0/低于阈值/无效水面时零虚拟冰面。
- `fixedSeedIsDeterministicAndMatchesAcrossForwardReverseSeekAndExport`：断言固定种子在正放、跳转、倒放、导出采样完全一致。
- `shoreCellsFreezeEarlierThanOpenWaterCenterAndGrowMonotonically`：断言岸边阈值低于中心且随强度递增单调扩张、递减单调收缩至 0。
- `changingScanOrderOrBudgetDoesNotChangeFinalVirtualIceDistribution`：断言扫描顺序与每 tick 预算（512 vs 19）不改变最终分布。
- `containerWaterCreationHideAndSolidReplacementUpdateVirtualIceWithZeroWorldWrites`：断言容器水池生成/隐藏/替换固体时局部失效与脏区块更新正确，且 `iceWorldWrites == 0`。
- `thawingVirtualIceClearsOverlayAndNotifiesSnowColumnWithoutWorldWrites`：断言解冻后虚拟冰面清空并触发雪列失效通知。
- `lifecycleClearCloseAndReopenReleaseVirtualIceWithZeroWorldWrites`：断言关闭与重开 Director 释放并重建虚拟冰面且零世界写入。
- `virtualIceVisualStateUsesDepthWriteAndWorldSuppression`：断言虚拟冰面渲染状态启用深度写入与世界抑制。
- `actorGroundTerrainWalksOnVirtualIceWhenFrozenAndDropsWhenThawed`：断言方案 A 下演员在结冰时可于 `y + 1.0` 行走、解冻后支撑消失。

---

## 9. 待真机验收事项

1. 观察湖泊/河流在冬季过渡时是否由岸边向水面中心不规则结冰、夏季自然解冻，且冰面严格处于原水面高度无凸起、无冰水双层闪烁或 Z-fighting。
2. 冬季结冰后观察冰面上的虚拟积雪是否正常生成，春季解冻后冰面与冰面积雪是否同步消失、无悬空积雪。
3. 测试容器生成/隐藏/替换水池时虚拟冰面是否同步更新，关闭 Director 后水面立即恢复原版渲染且无残留冰块。
4. 测试演员路径经过冬季结冰水面时是否可稳稳走在冰面上（方案 A）。
5. 对比预览与视频导出中同一时间点的冰面与积雪形态一致性。

---

## 10. 构建结果与最终 Commit SHA

- **命令**：`.\gradlew.bat test build`
- **结果**：`BUILD SUCCESSFUL`（2,572 tests passed, 0 failed, 3 skipped）
- **Commit SHA**：`1e5ea76ecb7c3fd1dd3ca5d77c521627ad2b18f1`（实现与测试提交）
