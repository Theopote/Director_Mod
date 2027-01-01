# Director Mod — Phase 2.13-B.2 群演、多人编排、试演与事务完整性专项审查报告

> **本阶段状态**：**`IMPLEMENTATION COMPLETE / LIVE ACCEPTANCE PENDING`**（已解决上一轮 `ActorAnimationAssetEditingTest` 失败根因，修复群演碰撞 NaN 与生命周期主动清理缺陷，补齐 B.1 测试缺口，全量 **4,749** 项测试 **0 失败 / 0 错误** 通过；**等待用户真机验收**）。
> **工作区保护说明**：工作区存在用户并行开发中的 **8 个未提交文件**（`ActorAnimationAssetPanel.java`、`EnsemblePanel.java`、`EnsembleRehearsal.java`、`RehearsalSession.java`、`SoloRehearsal.java`、`en_us.json`、`zh_cn.json`、`SoloStagingTest.java`），本阶段全程**零修改、零回退、零暂存、零提交**。

---

## 1. 实际审查基准提交

- **审查基准 HEAD**：`76ad41fd8bb356696087b8a1d6d958d0cd89f5af`（重点含 `89e6044c` 与 `e7cd7547`）
- **日期**：2027-01-01

---

## 2. 工作区及并行开发状态

- 经 `git status` / `git diff --stat` 核实，工作区仍有 8 个群演/试演相关未提交修改（集中在 `SoloRehearsal`、`EnsembleRehearsal`、`RehearsalSession`、`EnsemblePanel`、`ActorAnimationAssetPanel`、`en_us/zh_cn` 与 `SoloStagingTest`）。
- 所有 8 个文件均被严格保护，未纳入本阶段提交；本阶段全量构建覆盖“本阶段修复 + 上述 8 个未提交并行文件”的当前工作区状态。

---

## 3. Phase 2.13-B.1 最终真机验收冻结记录

- 已更新 `docs/reviews/PHASE_2_13_B1_CROSS_SYSTEM_INTEGRITY_REVIEW.md` 为 **`PASS / FROZEN`**（真机验收 **30 / 30 全部通过**：A 8/8 · B 6/6 · C 6/6 · D 6/6 · E 4/4），并完整保留了上一轮全量测试存在 1 项失败的历史证据。

---

## 4. 已有失败测试根因及处理结果

- **失败用例**：`ActorAnimationAssetEditingTest.performanceAndProjectAssetUndoTogether()`（`expected: <1.6> but was: <0.0>`，位于 `:137`）。
- **精确根因（非并行未提交文件所致，系提交 `e7cd7547` 引入的真实生产逻辑缺陷）**：
  - 该测试将 `GREETING`（`repeats = 2`，`duration = 3.2s`，`unit = 1.6s`）在 `duration / 2`（`1.6s`，恰好为第 1 轮起点 `cycle = 1, phase = 0.0`）处添加了手动事件 `"Manual"`，随后替换为不同独立预设 `FAREWELL`（`repeats = 1`，`duration = 3.2s`）。
  - `PerformanceEventEdits.retime(...)` 对所有替换统一执行 `Math.min(cycle, after.repeats() - 1) + phase`：当 `cycle = 1, phase = 0.0` 折叠到 `after.repeats() = 1` 时变成 `Math.min(1, 0) + 0.0 = 0.0`，将原 50% 中点处的手动事件直接跳变至 `0.0s`！
- **根因修复（`B2-P1-01`）**：
  - 在 `PerformanceEventEdits.retime(...)` 中区分“跨不同独立预设切换（`before.preset() != after.preset()` 且双方 `customSteps` 为空）”与“同预设/序列增减轮次”：跨不同独立预设时按总原始时长比例 `local / before.rawDuration()` 映射至新预设时钟；同预设或含 `customSteps` 的序列保持原有按轮内相对进度映射（`SequenceMotionTest` 全部断言 100% 保持通过）。
  - **验证结果**：未修改 `ActorAnimationAssetEditingTest` 任何一行断言，该测试及全仓 4,749 项测试现已 **0 失败 / 0 错误**通过。

---

## 5. 群演与多人编排系统实际功能地图

| 模块 | 核心类 | UI 入口 | 状态 |
|---|---|---|---|
| **单人编排与试演** | `SoloStagingPanel`, `SoloSequenceEditor`, `SoloRehearsal`, `ActorMotionDrop` | `ActorsPanel -> Animation -> SOLO` | 已实现并接入试演/提交 |
| **多人编排（Ensemble）** | `EnsemblePanel`, `EnsembleFormation`, `EnsembleAvoidance`, `EnsemblePreview`, `EnsembleUpdate`, `EnsembleRehearsal` | `ActorsPanel -> Animation -> ENSEMBLE` | 已实现并接入避碰/事件审查 |
| **双人编排（Duet）** | `ActorDuet`, `ActorDuetBatch` | `ActorsPanel -> Animation -> DUET` | 已实现 |
| **群演舞台与批量编排（Crowd）** | `CrowdStagePanel`, `CrowdFormationPanel`, `CrowdFormation`, `CrowdTransit`, `CrowdTraffic`, `ActorCrowd`, `ActorCrowdBatch` | `ActorsPanel -> Animation -> STAGE / CAST` | 已实现并接入批量事务 |
| **逐角色事件审查（`89e6044c`）** | `CastEventReview`, `EventReviewPanel`, `PerformanceEventEdits.Batch` | 单人/多人/群演更新预览区 | 已实现并具备版本/角色集合校验 |

---

## 6. 单人、多人及群演试演调用链

```
ActorAnimationAssetPanel (SOLO / ENSEMBLE / DUET / CAST)
  └─ SoloRehearsal / EnsembleRehearsal (extends RehearsalSession)
       ├─ DirectorScreen.render(): SoloRehearsal.beginPass() → uiManager.render() → endPass()（标签页隐藏即自动停止）
       ├─ UiActorEditorOverrideProvider → ActorEditorOverrides → ActorRuntimeController (仅预览态消费)
       └─ 导出三重隔离：!exportSessionActive && TimelineSamplingContext.current().isPreview() && RehearsalSession.valid()
```
- **核查结论**：试演仅生成内存临时片段与 `"preview:..."` 资产，不修改正式时间线、不产生工程脏标记、导出时三重门控严格排除。

---

## 7. 生命周期及状态隔离审查

- **已确认问题（`B2-P1-02`）**：
  - `CrowdStagePanel`、`CrowdFormationPanel`、`PerformancePackPanel`（含 `PersonalTemplatePanel`）与 `SequenceRoutePreview` 的静态状态原先未在工程切换（`TimelinePanel.clearWorkspaceEditingState`）、世界断连（`DirectorClient`）及维度切换（`DirectorClient.observeClientDimension`）时主动清理，存在关闭动画标签页后静态持有旧模型/旧预览引用的风险。
  - **已修复**：新增 `ActorAnimationEditingLifecycle.resetProjectScopedPanels()`，统一停止 `SoloRehearsal`、清理 `SequenceRoutePreview` 并调用 `CrowdStagePanel.reset()`、`CrowdFormationPanel.reset()`、`PerformancePackPanel.clear()`，并接入 `TimelinePanel.clearWorkspaceEditingState()`、`DirectorClient` 断连与 `observeClientDimension()`。
- **并行文件保护留存项**：`ActorAnimationAssetPanel.java` 内部自身的静态字段（`ownerModel`、`ensemble`、`castReview` 等）位于受保护的 8 个并行未提交文件之一，本阶段未修改该文件，待并行修改提交后补充接入 `resetProjectScopedPanels()`。

---

## 8. 编队与联合避碰审查

- **确定性与边界**：`ActorCrowd.assignment()`、`CrowdFormation.build()`、`CrowdTraffic` 与 `EnsembleAvoidance` 均采用固定种子/确定性排序与有界搜索预算；暂停时 `RehearsalSession` 抑制音效/粒子触发。
- **已确认缺陷（`B2-P2-01`）**：`CrowdTraffic.at(Key a, Key b, float t)` 未对 `b.time <= a.time` 做守卫；当出现重复时间戳（零时长段）时 `(t - a.time) / (b.time - a.time)` 产生 `0.0 / 0.0 = NaN`，导致 `CrowdTraffic.contact()` 静默跳过碰撞检测。
- **已修复**：在 `CrowdTraffic.at(...)` 增加 `span <= 1e-6f` 守卫与 `[0, 1]` 夹紧。

---

## 9. 批量事务与逐角色事件恢复审查（含 `89e6044c`）

- **核查通过**：
  - `CastEventReview` 按 `EntityAnimationClip` 独立隔离每个角色的 `EventReviewPanel` 与恢复勾选，修改角色 A 不影响角色 B。
  - `PerformanceEventEdits.Batch.requireCast()` 严格校验提交角色集合完整性；`Review.matches()` 校验源资产身份、`revision` 版本号与目标配方，过期编辑或资产变更时拒绝提交。
  - `ActorCrowdBatch.apply()` 与 `EnsembleUpdate.apply()` 均在 `preflight` 校验锁定/静音轨道与只读快照，并通过单次 `ActorAnimationAssetCommand` 提交实现统一 Undo/Redo（含对已尝试步骤的幂等回滚，经 `ActorAnimationAssetLifecycleTest`、`ActorDuetTest`、`CrowdStageTest` 验证）。

---

## 10. 已确认缺陷及严重程度

| 编号 | 级别 | 位置 | 问题描述 | 状态 |
|---|---|---|---|---|
| **B2-P1-01** | **P1** | `PerformanceEventEdits.retime` | 跨不同独立表演预设且轮次缩减时（如 `GREETING(2)` → `FAREWELL(1)`），中点手动事件被折叠至 `0.0s`，并导致 `ActorAnimationAssetEditingTest` 失败 | **已修复** |
| **B2-P1-02** | **P1** | `ActorAnimationEditingLifecycle`、`DirectorClient`、`TimelinePanel` | 工程切换、世界断连与维度切换未主动清理 `CrowdStagePanel`/`CrowdFormationPanel`/`PerformancePackPanel`/`SequenceRoutePreview` 静态状态 | **已修复**（`ActorAnimationAssetPanel` 内部字段待并行开发收口后补接） |
| **B2-P2-01** | **P2** | `CrowdTraffic.at` | 零时长/重复时间戳片段产生 `0/0 = NaN`，导致碰撞检测被静默跳过 | **已修复** |

---

## 11. 实际修改文件及原因

1. `src/main/java/com/director/ui/actor/pose/PerformanceEventEdits.java`：修复跨不同独立预设切换时 `retime` 轮次折叠导致手动事件跳变到 `0.0` 的问题（`B2-P1-01`）。
2. `src/main/java/com/director/ui/actor/pose/CrowdTraffic.java`：为 `at(Key, Key, float)` 增加零时长/非有限守卫防 `NaN` 漏检碰撞（`B2-P2-01`）。
3. `src/main/java/com/director/ui/actor/pose/ActorAnimationEditingLifecycle.java`、`src/main/java/com/director/client/DirectorClient.java`、`src/main/java/com/director/ui/panels/TimelinePanel.java`：新增并接入 `resetProjectScopedPanels()` 主动清理群演/编队/动作包/路径预览静态状态（`B2-P1-02`）。
4. `src/main/java/com/director/timeline/playback/camera/CameraRuntime.java`：将 `lerpSamples` 放宽为包级可见以支撑 B.1 覆盖补齐测试（零行为改动）。
5. `src/test/java/com/director/timeline/playback/camera/Phase213B1CrossSystemIntegrityTest.java`：补齐超长焦组合震动（同时调用演员与容器震动）、零强度容器震动与 `CameraRuntime.lerpSamples` 同模式/跨模式投影混合回归测试。
6. `src/test/java/com/director/ui/actor/pose/Phase213B2EnsembleCrowdIntegrityTest.java`（新增）：5 项 B.2 专项回归测试。
7. `docs/reviews/PHASE_2_13_B1_CROSS_SYSTEM_INTEGRITY_REVIEW.md`、`PHASE_2_13_A_DIRECTOR_GLOBAL_FEATURE_AUDIT.md`、`PHASE_2_13_B2_ENSEMBLE_CROWD_REHEARSAL_REVIEW.md`：冻结 B.1、同步 2.13-A 技术债并输出本报告。

---

## 12. 自动化测试与全量构建结果

- **执行命令**：`.\gradlew test remapJar --rerun-tasks`
- **工作区状态**：本阶段修改 + 8 个受保护的并行未提交群演/试演文件
- **实际结果**：
  - **测试套件**：`672`
  - **测试总数**：`4,749`
  - **通过**：**`4,745`**
  - **失败**：**`0`**（原 `ActorAnimationAssetEditingTest` 失败已彻底消除）
  - **错误**：**`0`**
  - **跳过**：`4`（既有环境依赖跳过，无新增）
  - **构建状态**：**`BUILD SUCCESSFUL`**（耗时 `2m 50s`）
  - **构建产物**：`build/libs/director-1.0.0.jar`（**22.77 MiB**）

---

## 13. 真机验收清单

请按 **Phase 2.13-B.2 真机验收清单（A–G 组）** 在 8–16 演员综合工程下重点验证：
- A/F 组：单人/多人/群演试演隔离、取消恢复、关闭面板后跨工程切换与维度切换无残留。
- B/C 组：多人编队预设、成员间距、相向/交叉避碰、暂停与反向跳转。
- D/E 组：逐角色独立事件审查与恢复、资产重载拒绝过期提交、批量创建/更新的单步 Undo/Redo 与动作资产联合撤销。
- G 组：8–16 演员 + 路径/道具/灯光/摄像机组合在 Sodium 与 Sodium + Iris + BSL 下的预览与视频导出一致性。

---

## 14. 已知限制及未验证事项

- `ActorAnimationAssetPanel.java` 内部静态字段（如 `ownerModel`、`ensemble`、`castReview`）因属受保护的并行开发文件，暂未改动其源码；待用户并行修改收口提交后，建议将其补接入 `ActorAnimationEditingLifecycle.resetProjectScopedPanels()`。
- 本轮全量构建在含 8 个未提交并行文件的工作区完成，待并行工作提交后可再做纯提交快照构建复核。

---

## 15. 下一阶段建议

完成 Phase 2.13-B.2 真机验收后，按既定路线进入 **Phase 2.13-B.3（大型工程性能与自动保存测量优先评估）**。
