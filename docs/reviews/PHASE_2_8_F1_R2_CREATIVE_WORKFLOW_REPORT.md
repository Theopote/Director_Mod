# Phase 2.8-F.1-R2 交付报告：边界条件与回归风险收尾

- **阶段**: Phase 2.8-F.1-R2 — F.1-R1 代码审查发现修复与回归收尾
- **基线提交**: `b445b6fe77d67a22f103484e469afd03ace38784`
- **范围约束**: 仅关闭 R2-01 ～ R2-05，不触碰已冻结的容器、B.3 渲染、视频导出主架构、工程快照主架构与骨骼/群组运行时。

---

## 1. 实际修改文件清单

- [`src/main/java/com/director/ui/actor/track/ActorEventTimeBounds.java`](../../src/main/java/com/director/ui/actor/track/ActorEventTimeBounds.java)
- [`src/main/java/com/director/ui/timeline/interaction/TimelineClipDragHandler.java`](../../src/main/java/com/director/ui/timeline/interaction/TimelineClipDragHandler.java)
- [`src/main/java/com/director/ui/properties/adapters/EntityActionClipPropertyAdapter.java`](../../src/main/java/com/director/ui/properties/adapters/EntityActionClipPropertyAdapter.java)
- [`src/test/java/com/director/ui/actor/Phase28F1R1CreativeWorkflowRegressionTest.java`](../../src/test/java/com/director/ui/actor/Phase28F1R1CreativeWorkflowRegressionTest.java)
- [`src/test/java/com/director/ui/actor/Phase28F1R2CreativeWorkflowRegressionTest.java`](../../src/test/java/com/director/ui/actor/Phase28F1R2CreativeWorkflowRegressionTest.java)（新增）

---

## 2. 逐项问题根因与修复结果

| 编号 | 根因 | 修复方案 |
|---|---|---|
| **R2-01** 声音事件左边缘缩放非法区间 | `TimelineClipDragHandler.resizeClipEdge()` 直接以 `targetSpawn.getStartTime()` 为下界、`Math.min(targetSpawn.getEndTime(), originalEnd - minLength)` 为上界调用 `Math.clamp`，当已有越界声音片段的 `originalEnd - minLength < targetSpawn.getStartTime()` 时会抛出 `IllegalArgumentException`。 | 在 `ActorEventTimeBounds` 新增 `resolveSoundResizeStart(payload, candidateStart, minAllowedStart, maxAllowedStart)`：逐个计算活动 Spawn 与合法缩放范围的交集 `[lo, hi]`，仅在 `lo <= hi` 时执行吸附，无交集时返回 `NaN`；`TimelineClipDragHandler` 收到 `NaN` 时直接保留原状态，永不向 UI 渲染循环抛异常。 |
| **R2-02** 道具事件切换类型旧参数回写 | `EntityActionClipPropertyAdapter` 在类型下拉框前构造局部 `params`，切换类型时只清理了 `clip.setParams(...)`，末尾 `clip.setParams(params)` 会把旧类型字段重新写回。 | 新增 `EntityActionClipPropertyAdapter.switchPropType(draft, nextType, authoritativeParams)`：切换类型并经 `PropEventParameters.sanitizeForTypeSwitch` 清理后，立即就地同步 `authoritativeParams`（`clear` + `putAll`），确立唯一权威参数副本，彻底阻断旧字段回写；同时保持声音与道具类别隔离。 |
| **R2-03** 声音事件瞬时触发语义 | `clampToNearestSpawn` 中存在恒不成立的 `maxStart < target.getStartTime()` 判断和未生效的 `duration` 参数。 | 删除无效计算，确立 `clampTriggerTimeToNearestSpawn(payload, candidateStart)` 瞬时触发语义：只要触发时刻 `startTime` 落在任意活动 Spawn 的闭区间 `[spawnStart, spawnEnd]` 内即有效（允许声音尾音或视觉条超出 Spawn 末尾），与 `ActorTrack.findSpawnClipAt` 及 `ActorEventSources.present` 完全一致；静音/零有效 Spawn 时返回 `NaN` 且绝不静默删除已有声音事件。 |
| **R2-04** 拖动吸附与碰撞约束互斥 | 原先先调用 `TimelineClipLayoutResolver.resolveNearestStartSorted` 再调用 Spawn 吸附，后者可能将片段重新推入冲突区间。 | 新增 `ActorEventTimeBounds.resolveSoundDragStart(payload, occupied, candidateStart, length, minTime)`：在每个活动 Spawn 内剔除被 `occupied` 阻挡的起点区间，联合求解同时满足 Spawn 边界、非重叠碰撞与最小时间约束的最近合法起点；无合法位置时返回 `NaN` 并保持原位不产生错误撤销记录。不改变其他轨道的重叠策略。 |
| **R2-05** 面包屑导航回归验证 | 验证 `b445b6fe` 将面包屑集中至 `PropertiesPanel` 后的行为一致性。 | 新增行为回归测试覆盖 `Actor → Track → Clip → Interval` 段结构、`clearActorInterval()` 返回 Spawn、未提交编辑会话取消、工程切换清理与被动导航零 Dirty / 零 Undo。 |

---

## 3. 自动化测试真实统计

- **命令**：`.\gradlew.bat test build --rerun-tasks`
- **构建结果**：`BUILD SUCCESSFUL in 3m 4s`
- **全量测试统计**（来自 `build/test-results/test/*.xml`）：559 个测试套件，共 **3,837** 项测试，通过 **3,833**，失败 **0**，错误 **0**，跳过 **4**（既有外部环境依赖跳过）。
- **新增专项回归测试**（[`Phase28F1R2CreativeWorkflowRegressionTest.java`](../../src/test/java/com/director/ui/actor/Phase28F1R2CreativeWorkflowRegressionTest.java)，6 项纯行为测试）：
  1. `soundResizeNeverThrowsWhenNearestSpawnStartsAfterMaxAllowedStart`
  2. `soundResizeRecoversOrphanedClipIntoEarlierSpawnWithoutCrashingOnLaterSpawn`
  3. `propTypeSwitchClearsStaleFieldsAcrossAllPropTypesAndSurvivesUndoAndPersistence`
  4. `soundInstantaneousTriggerAllowsTailPastSpawnEndAndMatchesActorEventSources`
  5. `soundDragSimultaneouslySatisfiesSpawnBoundsAndOccupiedIntervals`
  6. `breadcrumbSegmentsAndContextCleanupNeverDirtyModelOrLeakAcrossProjects`

---

## 4. 真机验收状态

- 本阶段遵循“代码审查与真机验收并行”策略，所有游戏内视觉与鼠标手势验证项继续保留为 `MANUAL_REQUIRED`，不在本报告中标记为已通过。
