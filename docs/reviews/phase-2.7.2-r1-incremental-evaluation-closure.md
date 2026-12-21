# Phase 2.7.2-R1 — Incremental Evaluation & Dual-Pass Filtering Closure

## 1. 修改前基准 Commit SHA

- **Baseline Commit SHA**: `bb34600639bc2a910ef2824c92df1e4fe076c927`
- **工作区当前状态**: 待提交（仅包含 `DIR-072-R01`、`DIR-072-R02`、`DIR-072-R03` 最小修复、穷举回归测试与本收尾报告）

---

## 2. `DIR-072-R01` 缺陷复现及根因

- **目标位置**: `src/main/java/com/director/core/animation/BlockAnimationRenderer.java` — `renderEntries(..., RenderPassFilter)`
- **复现输入**: `[KEEP, KEEP, KEEP, SKIP, SKIP]`（所有保留条目位于前部，所有过滤条目位于尾部；或已完成交接桥接条目集中位于尾部）。
- **根因**: 原惰性分配逻辑在遍历前部保留条目时因 `anySkipped == false` 不创建 `filtered`，随后遍历尾部过滤条目将 `anySkipped = true`，但后方已无更多保留条目，导致循环结束时 `filtered == null`；最终 `if (anySkipped) { if (filtered == null || filtered.isEmpty()) return; }` 将前部所有有效保留条目全部丢弃。

---

## 3. 修复前后过滤结果对比

提取生产过滤函数 `BlockAnimationRenderer#filterActiveEntries(entries, filter, completedBridgeCheck)`，显式追踪 `keptCount` 与 `firstSkippedIdx`，严格区分三种情况：

| 输入排列 | 修复前结果 | 修复后结果 | 临时集合分配 |
|---|---|---|---|
| `[]`（空） | `[]` | `[]` | 0 |
| `[KEEP, KEEP, KEEP]`（全保留） | 原集合 | 原集合（同引用） | 0 |
| `[SKIP, SKIP, SKIP]`（全过滤） | `[]` | `List.of()` | 0 |
| `[KEEP, KEEP, KEEP, SKIP, SKIP]`（前缀保留 + 后缀过滤） | **错误返回 `[]`** | **`[KEEP, KEEP, KEEP]`** | 仅复制前缀 `[0, firstSkippedIdx)` |
| `[SKIP, SKIP, KEEP, KEEP]` | `[KEEP, KEEP]` | `[KEEP, KEEP]` | 按需分配一次 |
| `[KEEP, SKIP, KEEP, SKIP]` | `[KEEP, KEEP]` | `[KEEP, KEEP]` | 按需分配一次 |
| `[KEEP, KEEP, BRIDGE_TAIL]`（交接桥接在尾部） | **错误返回 `[]`** | **`[KEEP, KEEP]`** | 仅复制前缀 |

且每个条目的 `isTranslucentPassEntry` 与 `completedBridgeCheck` 均**只执行一次**（前缀直接复制，无二次重复判定）。

---

## 4. 生产方法回归测试结果

- `DualPassRenderPartitionTest` 直接调用生产方法 `BlockAnimationRenderer#filterActiveEntries` 与 `BlockAnimationRenderer#isTranslucentPassEntry`：
  - 覆盖全部 15 项必测命名模式（空、单保留、单过滤、全保留、全过滤、`KEEP/KEEP/SKIP/SKIP`、`SKIP/SKIP/KEEP/KEEP`、`KEEP/SKIP/KEEP/SKIP`、`SKIP/KEEP/SKIP/KEEP`、`KEEP/SKIP/SKIP`、`SKIP/SKIP/KEEP`、混合通道、交接桥接在头/中/尾部、`RenderPassFilter.ALL`、双通道并集无重复无遗漏）。
  - 新增**穷举测试**：枚举长度 `0..8` 共 `511` 种二进制保留/过滤排列，逐一与参考过滤结果及零分配引用不变量比对，全部通过。

---

## 5. `DIR-072-R02` 附着式点光源缓存失效矩阵

在 `PointLightRuntime#evaluateLightsIncremental` 中，将 `attachmentMayMove` 由 `cachedHasAttachments && (model.isPlaying() || model.isScrubbing())` 修正为 **`cachedHasAttachments`**（仅当场景存在 `light.rig().actorId() != null` 的附着光源时重算附着位置，无附着静态光源仍 100% 命中暂停缓存）：

| # | 暂停态附着场景 | 失效/更新保障机制 | 结论 |
|---|---|---|---|
| 1 | 演员位置修改 | `cachedHasAttachments == true` 实时重算 `LightAttachments.resolve` | 已覆盖 |
| 2 | 演员旋转修改 | `cachedHasAttachments == true` 实时读取预览实体 `yaw/pitch` | 已覆盖 |
| 3 | 演员姿态修改 | `cachedHasAttachments == true` + `actorEditContextRevision` | 已覆盖 |
| 4 | 附着偏移修改 | `LIGHT_MODEL_LISTENER` + `cachedHasAttachments == true` | 已覆盖 |
| 5 | 附着对象替换 | `LIGHT_MODEL_LISTENER` + `cachedHasAttachments == true` | 已覆盖 |
| 6 | 演员删除 | `cachedHasAttachments == true`（`getPreview == null` 立即隐藏光源） | 已覆盖 |
| 7 | 演员重新创建 | `cachedHasAttachments == true`（新预览实体出现立即恢复光源） | 已覆盖 |
| 8 | 撤销与重做 | `LIGHT_MODEL_LISTENER` + `cachedHasAttachments == true` | 已覆盖 |
| 9 | 演员异步初始化完成 | `cachedHasAttachments == true` 下一帧立即解析到就绪实体 | 已覆盖 |
| 10 | 工程切换 | `bindModelListener(newModel)` + `projectRevision` | 已覆盖 |
| 11 | 世界切换 | `world != client.world` + `WorldPlaySession.bump()` | 已覆盖 |
| 12 | Director 退出与重新进入 | `RenderOverrideSnapshots -> PointLightRuntime.clear()` 解绑重置 | 已覆盖 |

---

## 6. `DIR-072-R03` 监听器生命周期审查结果

| 模块 | 监听器与模型引用 | 核查与修复结论 |
|---|---|---|
| `PointLightRuntime` | `cachedModel` + `LIGHT_MODEL_LISTENER` | **已修复**：`clear()` 补充调用 `bindModelListener(null)`，退出 Director / 卸载世界时立即解绑监听器并释放静态模型引用；切换模型时先解绑旧模型再绑定新模型（已通过 `dir072R02AndR03_clearDetachesModelListenerAndAttachedLightsReEvaluateWhilePaused` 验证）。 |
| `TimelineAudioController` | `timelineModel` + `structureListener` | **已核实无问题**：`setTimelineModel(null)` / 切换模型均先调用 `removeModelChangeListener(structureListener)` 再替换引用。 |
| `PlaybackOrchestrator` | `model` + `envModelChangeListener` | **已核实无问题**：`bindModel(null)` / 切换模型均先调用 `removeModelChangeListener(envModelChangeListener)` 再替换引用；导出起止调用 `invalidateEnvironmentSync()`。 |

---

## 7. 实际修改文件及方法

- `src/main/java/com/director/core/animation/BlockAnimationRenderer.java`
  - 新增并接入生产过滤方法 `filterActiveEntries(...)`，修复 `DIR-072-R01` 尾部过滤丢弃前缀保留条目缺陷。
- `src/main/java/com/director/lighting/PointLightRuntime.java`
  - `evaluateLightsIncremental(...)`：`attachmentMayMove = cachedHasAttachments`（`DIR-072-R02`）；
  - `clear()`：调用 `bindModelListener(null)` 并重置 `cachedHasAttachments = false`（`DIR-072-R03`）；
  - 新增 package-visible `cachedModelForTest()` 供生命周期单测校验。
- `src/test/java/com/director/core/animation/DualPassRenderPartitionTest.java`
  - 新增命名模式、交接桥接（头/中/尾）、双通道并集及长度 0–8 全排列穷举测试。
- `src/test/java/com/director/lighting/PointLightRuntimeIncrementalTest.java`
  - 新增 `dir072R02AndR03_clearDetachesModelListenerAndAttachedLightsReEvaluateWhilePaused`。

---

## 8. 性能回归数据（`DIR-072-R04`）

| 工程规模（300 帧实测） | 静止暂停 P50 / P95 / P99 | 连续拖动 P50 / P95 / P99 | 音频重建 | 世界逻辑采样 / 命中 |
|---|---|---|---|---|
| 小型（10 轨 / 100 关键帧） | `0.0009 / 0.0012 / 0.0017 ms` | `0.0171 / 0.0822 / 0.1371 ms` | `0` | `0 / 300` |
| 中型（50 轨 / 2,000 关键帧） | `0.0014 / 0.0016 / 0.0023 ms` | `0.0138 / 0.0249 / 0.0457 ms` | `0` | `0 / 300` |
| 大型（100 轨 / 10,000 关键帧） | `0.0013 / 0.0014 / 0.0020 ms` | `0.0129 / 0.0165 / 0.0356 ms` | `0` | `0 / 300` |

- 全保留 / 全过滤方块条目：零临时集合分配（已通过引用不变量测试）。
- 季节雪/冰准备：保持每阶段仅准备各自集合，无回退。
- 真实 Minecraft GPU 帧率与显存数据：`MANUAL_PENDING`。

---

## 9. JUnit XML 精确统计

- **执行命令**: `.\gradlew.bat test build --rerun-tasks`
- **构建结果**: **`BUILD SUCCESSFUL`**（耗时 `1m 10s`，退出码 `0`）
- **Total**: `2,835`（较 `bb34600` 的 `2,831` 新增 **4** 项回归测试）
- **Passed**: `2,832`
- **Failures**: `0`
- **Errors**: `0`
- **Skipped**: `3`（既有 `FFmpegVideoEncoderIntegrationTest`，因主机未安装外部 `ffmpeg`）

---

## 10. 未解决风险及真机待验收事项

- 无 Sodium/Iris 纯原版 Minecraft 1.21.10 完整实机冒烟测试（`MANUAL_PENDING`）。
- 暂停态移动附着光源的演员/相机实机验证（确认光源实时跟随，`MANUAL_PENDING`）。
- BSL 光影雨天 + 大型容器建造/拆除（含不透明与半透明混合方块）实机验证（`MANUAL_PENDING`）。
- 大视距（12 / 24 / 32）远距离运镜导出实机 GPU/TPS 量化验收（`MANUAL_PENDING`）。

---

## 11. B.3 冻结基线确认

本轮仅定点修复了 `BlockAnimationRenderer#filterActiveEntries` 的列表过滤边界缺陷，**零改动**以下全部冻结模块：`WholeContainerRenderSections`、Sodium 区块提交、Iris/BSL 兼容层、天气双通道阶段（`AFTER_ENTITIES` / `END_MAIN`）、大型容器建造与拆除、真实↔虚拟方块交接、导出相机区块流式加载、FFmpeg 编码器、`MusicTrackerMixin`、本地玩家及阴影隐藏、鼠标工具、工程文件格式与 UI 布局。

`c82940c` + 本轮 R01 修复已满足正式冻结条件。

---

## 12. 是否具备进入 Phase 2.7.3 的条件

**具备条件**（待独立代码审查及真机验收通过后启动 Phase 2.7.3：关键帧与动画片段专项）。本阶段在此停止，未提前进入 Phase 2.7.3。
