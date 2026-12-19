# Phase 2.6.5.3-A-R2 — 季节系统与容器建造系统运行时方块协调

## 1. 基线

| 项 | 值 |
|----|-----|
| Baseline HEAD | `6890898747d2e5ddbcaa850659a0196a916ba0b0` |
| 上一轮 Hotfix | `dbca7be5029b795a9fec8c83dac0d358c0a5db16` |
| 范围 | DIR-037-01 … DIR-037-04 + 结冰同步 |
| **不**进入 | Phase 2.6.5.3-B |
| 保留 | 关闭/重开、会话恢复、鼠标工具、相机预检、mute/solo、awaitTerrain、PNG 续导 |

## 2. 实际故障根因

### 已确认

| ID | 结论 |
|----|------|
| **A+C** | 容器 `restoreBlockEntry` 以 `current.equals(entry.state)` 判定；季节叠层被当成错误状态反复写回基础方块，或 hide/show 包同步清掉客户端积雪。 |
| **D** | Hotfix 的 `displaced` 分支从动画队列移除后永不重激活：容器区域内无法按当前季节重新堆雪/融雪。 |
| **E** | `invalidateColumn` 置 `geometryCacheDirty` 且 `SeasonScanWindow.invalidate` 只删 visited、不入队 → 持续建造时全窗扫描被反复重启。 |
| **C (快照)** | `BlockStore.capture` / 时间线补洞可把季节临时雪/冰写入容器基础快照，融雪后容器 show 再引入旧雪。 |

### 非主因 / 放大器

| ID | 结论 |
|----|------|
| **B** | 季节写在雪位（通常为固体上方 AIR），不会把建筑写成空气作为主路径。 |
| **F** | 容器写在服务端、季节写在客户端；服务端 hide/show 经区块包放大闪烁，属确认放大器而非独立根因。 |

### 积雪不能消融（容器内）

`displaced=true` 后动画直接 `continue`：夏季 `targetLayers=0` 无法处理容器区内仍可见或已丢失所有权的雪；区外正常走融雪路径。

### 闪烁机制

```
容器 show/hide 写基础方块（或包同步）
  → 客户端积雪被清 / 季节 mark displaced
  → 季节若仍尝试写雪（或快照含雪再写回）
  → 容器再次认为状态不匹配并写入
  → 循环（主线程逻辑竞争，非多线程）
```

## 3. 真实写入调用链

### 容器（基础世界）

```
PlaybackOrchestrator → TimelineClipBlockController.update
  → ContainerVisibilityService.showContainerBlocksForTimeline (仅提交目标)
  → tick() → TimelineVisibilityWork
       → timelineHideAt → hideBlockAt → setBlockState(AIR)
       → timelineShowAt → sanitizeSeasonOverlayEntry → restoreBlockEntry
            → setBlockState(entry.state) 当 !SeasonComposition.baseSatisfied(...)
  → SeasonComposition.notifyBaseBlockCommitted(pos)
```

`BlockVisualStateManager` **不**写世界方块（仅视觉覆盖）。

### 季节（环境叠层）

```
PlaybackOrchestrator → TimelineSeasonController
  → SeasonWorldEffects.tick
       → flushDirtyColumns → invalidateColumn (列合并)
       → SeasonSnowManager.tick / WaterFreezeManager.tick
            → animateSnowLayers / evaluate
```

### 关闭路径（本轮未改语义）

仍保持 Hotfix：先停时间轴 → 快照 → `SeasonWorldEffects.clear` 会话恢复。

## 4. 协调规则（修改后）

| 层级 | 职责 |
|------|------|
| 容器 | 当前时间轴建筑基础状态 |
| 季节 | 基于**当前**基础表面的临时雪/冰 |
| 会话 `originalState` | **仅** Director 关闭恢复，不等于运行时融雪落点 |

| 场景 | 行为 |
|------|------|
| 建筑固体占据雪格 | 释放雪所有权；列失效发现新屋顶 |
| 格为 AIR 且冬季目标>0 | 重新放置积雪（displaced 重激活） |
| 格为雪且夏季目标=0 | 仅当实际为雪时写回会话/空气基础，不砸建筑 |
| 容器 restore | 季节拥有的雪/冰视为基础已满足，不强制重写 |
| 快照 capture | 季节拥有的临时叠层写成基础（AIR/水），不固化 |
| 列失效 | 仅重入队该列，不全窗 `geometryCacheDirty` |

## 5. displaced 运行时生命周期

```
放置雪 → snowMap + queue
  → 容器/包清掉雪 → displaced + currentLayers=0（仍保留记录）
  → 下一次 queue/onBaseBlockCommitted：
       actual=固体 → 释放 + 列扫描新表面
       actual=AIR 且 target>0 → 再放置
       actual=AIR 且 target=0 → 释放运行时记录
       actual=雪 → 采纳层数并应用目标（含融雪）
```

## 6. 缓存与队列收敛

- `SeasonScanWindow.invalidate`：visited 移除并 `pending.addFirst`。
- `invalidateColumn`：不再设 `geometryCacheDirty`；`resumeColumnScan` 处理 pending。
- 季节自身写入仍由 `applyingSeasonBlocks` / `applyingFreezeBlocks` 抑制自激。
- `hasPendingWork` 包含 `scanWindow.pending()`。

## 7. 修改文件清单

| 文件 | 理由 |
|------|------|
| `SeasonComposition.java` | 新建：基础/叠层协调、捕获净化、诊断 |
| `SeasonSnowManager.java` | displaced 重激活；列失效；runtimeAction；所有权 API |
| `SeasonScanWindow.java` | invalidate 重新入队 |
| `WaterFreezeManager.java` | 固体释放；水上重结冰；不因包同步丢所有权闪烁 |
| `BlockStore.java` | capture 使用 baseStateForCapture |
| `ContainerVisibilityService.java` | baseSatisfied；sanitize 快照；提交后通知季节 |
| `SeasonContainerCompositionTest.java` | DIR-037 决策/入队/收敛回归 |
| 本报告 | 交付 |

## 8. 自动化测试与核心断言

| 测试 | 断言 |
|------|------|
| `buildingSolidReleasesSnowOwnershipDecision` | 固体 → action=1 |
| `airWithWinterTargetReactivatesPlacement` | AIR+target>0 → action=0 |
| `airWithMeltTargetReleasesRuntimeRecord` | AIR+target=0 → action=1 |
| `columnInvalidateRequeuesWithoutFullWindowRestart` | invalidate 后仅一列 pending |
| `repeatedIdenticalSamplesDoNotGrowTrackedSnow` | 60 次重复采样不增记录 |
| `sessionCloseStillClearsTrackedSnow` | clear 后 tracked=0 |
| `iceOwnershipRetainedAcrossInvalidate...` | invalidate 不丢冰所有权 |
| 既有 Hotfix / SeasonSampling / SessionReopen | 关闭与确定性采样不回归 |

## 9. 构建结果

| 项 | 结果 |
|----|------|
| `gradlew.bat test build` | SUCCESS |
| Final commit SHA | `b83b7e4f7eb7aeead094daefc66802344c7357b9` |

## 10. 真机待验收

1. 冬季容器生长：旧屋顶雪让位，新屋顶及时积雪。
2. 建造中无积雪/建筑方块持续闪烁。
3. 容器内夏季融雪与容器外一致。
4. 夏→冬容器内外均可积雪。
5. 倒放/跳转后表面与季节一致。
6. 水面生成结冰、移除无悬空冰、变暖融化。
7. 关闭仍清理临时雪；可再打开。
8. 天然雪/冰不被误删。

## 11. 诊断

`SeasonComposition.setDiagnosticsEnabled(true)` / `watch(BlockPos)`：有限预算聚合日志（时间、来源、前后状态、snow/ice 所有权）。默认关闭。
