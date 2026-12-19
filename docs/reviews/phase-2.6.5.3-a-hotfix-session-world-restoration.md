# Phase 2.6.5.3-A-Hotfix — 季节积雪残留、容器恢复冲突与编辑器无法重新打开

## 1. 基线

| 项 | 值 |
|----|-----|
| Baseline HEAD (hotfix 前) | `d384e016`（Phase 2.6.5.3-A final SHA 记录） |
| 回归引入 | `93bda3f6` Phase 2.6.5.3-A（`ClientChunkReadinessMixin` → 季节列失效） |
| 范围 | DIR-036-01 / DIR-036-02 / DIR-036-03 |
| **不**进入 | Phase 2.6.5.3-B |
| 保留 | 鼠标左右键工具、Toolbar/DockSpace、BlockPicker、mute/solo、PNG 续导、awaitTerrain、相机预检 |

## 2. 实际故障根因

### DIR-036-01 容器区域积雪残留

**已确认主因（假设 A + C 组合，非纯顺序臆测）：**

1. Phase 2.6.5.3-A 在每次 `WorldChunk#setBlockState` 上同步调用季节 `invalidate` / 动画评估。
2. 容器片段隐藏/显示会把世界方块写成 AIR 再写回（`ContainerVisibilityService` / timeline `showContainerBlocksForTimeline`），中间态与雪层漂移触发 `SeasonSnowManager.animateSnowLayers` 的 **放弃所有权** 分支：从 `snowMap` 删除记录且 **不恢复** `originalState`。
3. 关闭时 `restoreAll` 曾要求 **精确雪层匹配**（`LAYERS == currentLayers`）；层数被容器改写后直接 `continue`，积雪留在世界中。
4. 关闭调用链曾先清季节再停时间轴：时间轴/容器在季节 `snowMap` 已清空后仍可能写回 **含临时积雪的中间快照**。

容器外积雪仍在 `snowMap` 中且层数未漂，故能正常清除——与真机现象一致。

冰层：`WaterFreezeManager.invalidateColumn` 曾在不恢复的情况下删除 `ownedIceStates`，存在同类孤儿风险，已一并修复。

### DIR-036-02 Director 无法重新打开

**已确认因素：**

1. 热路径上的季节失效在关闭恢复期间可重入 `setBlockState`，提高清理异常 / CME 风险，导致关闭半完成后会话或 ImGui 状态异常。
2. 初始化失败屏仅 `render` 了「返回游戏」按钮，**未** `addDrawableChild`；且 `mouseClicked` 依赖 ImGui hover，失败路径下点击无效（ESC 仍可用）——与真机一致。
3. `MouseMixin` 在 Director Screen 打开时可能拦截原版点击，失败屏需放行。

两个问题 **有因果关系**：季节/容器关闭异常会抬高再次打开失败概率；但失败屏点击失灵是独立 UI 缺陷，即使世界恢复成功也可能出现。

## 3. 关闭流程调用链（修改前 → 修改后）

### 修改前

```
DirectorScreen.performCloseCleanup
  → exitDirectorMode
       → forceDeactivateDirectorMode → SeasonWorldEffects.clear (雪/冰 restore + 清空记录)
       → WorldSnapshotManager.restoreSnapshot
  → forceDeactivateDirectorMode (幂等)
  → TimelineCameraController.onTimelineUiClosed   ← 时间轴停在季节清理之后
  → TimelineWorld / Season / Weather clear
  → 渲染/输入/会话收尾
```

### 修改后

```
DirectorScreen.performCloseCleanup
  → TimelineCameraController.onTimelineUiClosed     ← 先停播放与采样提交
  → BlockVisualStateManager.finishFrame             ← 收束容器视觉帧
  → TimelineWorldController.clear
  → TimelineWeatherController.clear                 ← 停环境写入
  → exitDirectorMode
       → WorldSnapshotManager.restoreSnapshot       ← 会话级快照先于季节
       → forceDeactivateDirectorMode → SeasonWorldEffects.clear
            （suppressExternalInvalidate + restoreAll / clearAll）
  → forceDeactivateDirectorMode (幂等)
  → TimelineSeasonController.clear (幂等)
  → 渲染/输入/会话收尾
```

原则：关闭后恢复到 **打开 Director 前** 的世界状态；动画中间快照不得覆盖会话所有权恢复。

## 4. 快照与方块所有权

| 系统 | 所有权语义 | 关闭行为 |
|------|------------|----------|
| 季节 `snowMap` / `ownedIceStates` | 会话期临时视觉；保留 `originalState` | `restoreAll` / `restoreOwned`；失败不得静默丢记录 |
| 容器 BlockStore / Visibility | 容器结构与 timeline 显隐；可能含中间积雪 | 先停止 timeline 写入，再让季节按保留记录清临时雪 |
| `WorldSnapshotManager` | 打开时粗粒度捕获（非季节权威） | 在季节 clear 前恢复；不代替季节所有权 |

## 5. 修改文件清单

| 文件 | 变更 |
|------|------|
| `ClientChunkReadinessMixin.java` | 热路径改为 `noteExternalBlockWrite`（延迟合并） |
| `SeasonWorldEffects.java` | 脏列合并、`suppressExternalInvalidate`、clear 防护 |
| `SeasonSnowManager.java` | `displaced` 保留所有权；层漂移采纳；`restoreAll` 不要求精确层数；测试钩子 |
| `WaterFreezeManager.java` | invalidate 不再丢弃已拥有冰；无世界写入 |
| `DirectorScreen.java` | 关闭顺序；失败屏可点击关闭 |
| `MouseMixin.java` | 初始化失败时不拦截原版点击 |
| `SeasonWorldRestorationHotfixTest.java` | 所有权 / 合并失效 / clear 回归 |
| `DirectorSessionReopenHotfixTest.java` | 关闭清理隔离与 10 次开关会话 |
| 本报告 | 交付 |

## 6. 回归测试与核心断言

| 测试 | 核心断言 |
|------|----------|
| `displacedOwnershipIsRetainedInSnowMap` | 位移/层漂移记录仍计入 `trackedSnowCount` |
| `waterFreezeInvalidateDoesNotDropOwnedIce` | invalidate 后 `hasOwnedIceForTest` 仍为 true |
| `externalBlockWritesAreCoalescedUntilFlush` | note 不抛错；flush 可重复 |
| `seasonClearSuppressesThenReleasesExternalInvalidate` | clear 后 suppress=false 且 tracked=0 |
| `multipleContainerOverlapPositionsRetainIndependentOwnership` | 多点独立所有权；clear 清空 |
| `openCloseOpenSessionCycle` / `tenCloseOpenCyclesLeaveSessionActive` | 会话可反复激活 |
| `seasonStillRunsWhenEarlierStepsFail` | 前序失败不跳过季节清理 |
| `seasonCleanupFailureLeavesPendingButAllowsRetryThenActivate` | pending 可重试后 reopen |

既有 `SeasonSamplingConsistencyTest` / `SeasonSystemRegressionTest` / `DirectorModeCleanupTest` 继续通过。

## 7. 构建结果

执行：`gradlew.bat test build`

（构建完成后填入下方）

| 项 | 结果 |
|----|------|
| `test` | SUCCESS |
| `build` | SUCCESS (`gradlew.bat test build`) |
| Final commit SHA | `dbca7be5029b795a9fec8c83dac0d358c0a5db16` |

## 8. 真机待验收

1. 冬季采样积雪后关闭 Director：容器片段内/外积雪均消失。
2. 先激活容器再积雪、先积雪再激活容器：关闭后均无临时雪残留。
3. 水面结冰后关闭：无残留冰。
4. 原始地形天然积雪：关闭后仍保留。
5. 打开 → 关闭 → 再右键打开：ImGui 编辑器正常。
6. 若故意制造初始化失败：「返回游戏」可点，不残留不可交互空白屏。
7. 播放/暂停/季节扫描中关闭后仍可再打开。
8. 连续开关十次无会话卡死。

## 9. 两个问题是否存在因果关系

**是，部分因果：** 关闭期季节/容器重入与所有权丢失是积雪残留的直接原因，也会破坏清理完整性从而影响再次打开。失败屏按钮不可点是并行缺陷，已单独修复。
