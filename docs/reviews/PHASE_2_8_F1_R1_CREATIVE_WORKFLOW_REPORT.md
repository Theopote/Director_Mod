# Phase 2.8-F.1-R1 交付报告：演员创作工作流一致性修复

- **阶段**: Phase 2.8-F.1-R1 — 演员创作工作流一致性修复（Phase 2.8-F.1 收尾）
- **审查基线**: `45f1c1ff0da8002a9bf24c6473c75182c3a17965`
- **范围约束**: 仅修复 F1-R01 ～ F1-R05，不进入 F.2，不触碰容器、渲染冻结基线、导出主架构、骨骼动画运行时、群组运行时与工程快照主架构。

---

## 1. 实际修改文件清单

### 生产代码
- [`src/main/java/com/director/ui/actor/track/ActorEventTimeBounds.java`](../../src/main/java/com/director/ui/actor/track/ActorEventTimeBounds.java)（新增）：声音事件与演员有效出场（Spawn）时间约束的单一事实来源。
- [`src/main/java/com/director/actor/prop/SoundResourceDiagnostics.java`](../../src/main/java/com/director/actor/prop/SoundResourceDiagnostics.java)（新增）：非破坏性声音资源四态诊断工具（`EMPTY` / `INVALID_FORMAT` / `MISSING_RESOURCE` / `VALID`）。
- [`src/main/java/com/director/ui/actor/edit/ActorClipPropertyEditSession.java`](../../src/main/java/com/director/ui/actor/edit/ActorClipPropertyEditSession.java)：在 `publishLive()` 与 `validateBehavior()` 中统一执行声音事件 Spawn 时间约束与声音/道具跨类别隔离校验。
- [`src/main/java/com/director/ui/properties/adapters/EntityActionClipPropertyAdapter.java`](../../src/main/java/com/director/ui/properties/adapters/EntityActionClipPropertyAdapter.java)：拆分道具事件与声音事件 UI 布局、引入可单测的 `SoundIdFieldSync` 输入同步状态机、接入 `SoundResourceDiagnostics` 诊断与 Spawn 越界警示/一键对齐。
- [`src/main/java/com/director/ui/timeline/commands/MoveClipCommand.java`](../../src/main/java/com/director/ui/timeline/commands/MoveClipCommand.java)：移动声音事件至所有有效 Spawn 之外时拒绝执行并回滚预览状态。
- [`src/main/java/com/director/ui/timeline/commands/ResizeClipCommand.java`](../../src/main/java/com/director/ui/timeline/commands/ResizeClipCommand.java)：调整声音事件左边缘至所有有效 Spawn 之外时拒绝执行并回滚预览状态。
- [`src/main/java/com/director/ui/timeline/interaction/TimelineClipDragHandler.java`](../../src/main/java/com/director/ui/timeline/interaction/TimelineClipDragHandler.java)：声音事件拖动与左边缘缩放改用 `ActorEventTimeBounds.clampToNearestSpawn` / `findCoveringOrNearestSpawn`，支持多 Spawn 跨段移动并阻止落入无出场空隙。
- [`src/main/java/com/director/actor/animation/asset/AnimationAssetLibrary.java`](../../src/main/java/com/director/actor/animation/asset/AnimationAssetLibrary.java)：引入显式写入/快照契约 `markReadOnlySnapshot()` 与 `acceptsGlobalPackSync()`。
- [`src/main/java/com/director/actor/asset/project/ProjectAssetViews.java`](../../src/main/java/com/director/actor/asset/project/ProjectAssetViews.java)：`MergingAnimationLibrary` 覆写 `acceptsGlobalPackSync() -> false`，无论视图是否仍处于活动状态均拒绝全局包直接写入。
- [`src/main/java/com/director/export/video/ExportActorResources.java`](../../src/main/java/com/director/export/video/ExportActorResources.java)：导出资产快照捕获完成后调用 `animations.markReadOnlySnapshot()` 永久冻结。
- [`src/main/java/com/director/actor/animation/pack/GlobalAnimationPackStore.java`](../../src/main/java/com/director/actor/animation/pack/GlobalAnimationPackStore.java)：`syncInto` 改用 `library.acceptsGlobalPackSync()` 契约判断目标库，移除脆弱的活动实例等值判断。

### 本地化资源
- [`src/main/resources/assets/director/lang/zh_cn.json`](../../src/main/resources/assets/director/lang/zh_cn.json)（新增 9 键，共 3,999 键）
- [`src/main/resources/assets/director/lang/en_us.json`](../../src/main/resources/assets/director/lang/en_us.json)（新增 9 键，共 3,999 键，差集为 0）

### 自动化测试
- [`src/test/java/com/director/ui/actor/Phase28F1R1CreativeWorkflowRegressionTest.java`](../../src/test/java/com/director/ui/actor/Phase28F1R1CreativeWorkflowRegressionTest.java)（新增 10 项行为回归测试）

---

## 2. 逐项问题根因与处理结果

| 编号 | 根因分析 | 处理结果 |
|---|---|---|
| **F1-R01** 统一声音事件时间约束 | 创建入口限制在活动 Spawn 内，但属性编辑会话仅校验 `start >= 0 && end > start`，且时间线拖动被锁死在创建时的单个 Spawn、`MoveClipCommand`/`ResizeClipCommand` 未校验 Spawn 存在性。 | 新增 [`ActorEventTimeBounds`](../../src/main/java/com/director/ui/actor/track/ActorEventTimeBounds.java) 统一规则，覆盖创建、属性编辑（含实时预览与提交）、时间线拖动、移动与缩放命令。支持多 Spawn 跨段移动，禁止落入无出场间隙；Spawn 缩短/移动/删除后绝不静默删除已有声音事件，而是在属性面板弹出 `WARNING` 并提供「对齐至最近出场」按钮；Undo/Redo 完整恢复时间范围。 |
| **F1-R02** 声音属性编辑状态同步 | `EntityActionClipPropertyAdapter` 原先仅在 `lastSource != source` 与切换预设时更新 `soundCustomId`，Undo/Redo 或外部修改后输入框会显示旧文本；清空输入框被静默忽略；切换工程未检查 `lastModel != model`。 | 引入纯 Java 状态机 `EntityActionClipPropertyAdapter.SoundIdFieldSync`：输入激活期间绝不每帧覆盖用户输入；非激活时若模型值变化（Undo/Redo/外部修改）自动同步；空值或非法格式提交失败时显式报错并提供「恢复当前值」按钮；增加 `lastModel != model` 检测，在切档/删片段/切选中时清理失效会话。 |
| **F1-R03** 区分道具事件与声音事件 | 属性面板将 `PLAY_SOUND` 与道具类型混在同一个下拉框中，允许跨类别转换导致参数语义混乱或丢失。 | 保留 `EntityActionClip` 底层结构与序列化兼容性；UI 层完全拆分为独立「声音事件」布局（无类型下拉框）与「道具事件」布局（下拉框仅含 `ATTACH_PROP`/`DETACH_PROP`/`SWITCH_PROP`/`THROW_PROP`）；`ActorClipPropertyEditSession` 同步拒绝声音与道具跨类别提交。 |
| **F1-R04** 声音资源诊断 | 原先仅有 `Identifier` 语法校验，无法区分空值、格式非法、资源包缺失与有效资源。 | 新增 [`SoundResourceDiagnostics`](../../src/main/java/com/director/actor/prop/SoundResourceDiagnostics.java)，区分 `EMPTY`、`INVALID_FORMAT`、`MISSING_RESOURCE`（查 `Registries.SOUND_EVENT` 与 `SoundManager`）、`VALID` 四态；缺失资源时仅提示警告并完整保留用户原始 ID（可保存与重载）。 |
| **F1-R05** 全局动作包快照隔离 | `syncInto` 原判断依赖 `library == AnimationAssetLibrary.getInstance() && library != getEditorInstance()`，无法防御已退出活动状态但仍被外部引用的 `ProjectAssetViews` 或已关闭的导出快照。 | 在 `AnimationAssetLibrary` 建立显式契约 `markReadOnlySnapshot()` 与 `acceptsGlobalPackSync()`：`MergingAnimationLibrary` 恒返回 `false`，导出快照永久只读，`syncInto` 统一按契约重定向至 `getEditorInstance()`，彻底消除快照污染与越界异常。 |

---

## 3. 未复现问题与证据

- **F1-R02（Undo/Redo 后 ImGui 输入框视觉残留）** 与 **F1-R06（六类演出真实游戏内操作体验）**：由于自动化测试运行在无头 JVM 环境下（无 OpenGL/ImGui 窗口），本轮通过纯 Java 行为测试验证了 `SoundIdFieldSync` 的全部状态转移（Undo/Redo、输入中保护、空值与非法值拒绝、恢复），但真实 ImGui 渲染帧中的光标焦点切换与视觉表现仍标记为 **待真机验收（`MANUAL_REQUIRED`）**。

---

## 4. 自动化测试真实统计

- **命令**：`.\gradlew.bat test build --rerun-tasks`
- **构建结果**：`BUILD SUCCESSFUL in 3m 51s`
- **全量测试统计**（来自 `build/test-results/test/*.xml`）：558 个测试套件，共 **3,831** 项测试，通过 **3,827**，失败 **0**，错误 **0**，跳过 **4**（既有外部环境依赖跳过）。
- **新增专项测试**（[`Phase28F1R1CreativeWorkflowRegressionTest.java`](../../src/test/java/com/director/ui/actor/Phase28F1R1CreativeWorkflowRegressionTest.java)）：全部为真实行为测试，零源码字符串检查，覆盖：
  1. `editSessionRejectsMovingSoundOutsideSpawnAndPreservesState`
  2. `moveAndResizeCommandsRejectMovingSoundOutsideSpawnAndAllowInsideSpawn`
  3. `multiSpawnAllowsMovingSoundToSecondSpawnAndRejectsDeadGap`
  4. `shorteningSpawnDoesNotSilentlyDeleteSoundAndAllowsRealignment`
  5. `soundIdFieldSyncHandlesUndoRedoPresetTypingFailureAndRevert`
  6. `soundResourceDiagnosticsDistinguishesAllFourStatesAndPreservesMissingResourceId`
  7. `editSessionBlocksCrossCategoryConversionBetweenSoundAndProp`
  8. `soundEventCoexistsWithAnimationSoundAndRespectsMuteDespawnAndReverseSeek`
  9. `soundEventSurvivesPersistenceRoundTripIncludingMissingResourceId`
  10. `globalPackSyncIsolatesActiveInactiveProjectViewsAndReadOnlyExportSnapshots`

---

## 5. 仍需真机验收的内容（`MANUAL_REQUIRED`）

1. **六类演出完整创作验收（F1-R06）**：在游戏内从 Spawn 属性面板「演出内容」依次添加并编辑移动路径、动作动画、注视目标、道具（含双手握持）、独立声音事件与演员关系。
2. **声音事件属性面板交互**：验证修改自定义 `soundId` 后按 `Ctrl+Z` / `Ctrl+Y` 输入框文本即时回退/前进；输入空值或非法 ID 显示错误提示并可点击「恢复当前值」；输入未加载资源包 ID 显示黄色警告且原值保留。
3. **多 Spawn 拖动与越界警告**：创建两段 Spawn，将声音事件从 Spawn1 拖入 Spawn2 验证跨段成功且无法落入间隙；缩短 Spawn 使声音事件越界，验证声音事件不被删除且面板出现越界警告与「对齐至最近出场」按钮。
4. **声音与道具布局分离**：分别选中道具事件与声音事件，确认声音事件无类型切换下拉框、道具事件下拉框不含 `PLAY_SOUND`。

---

## 6. 对 F.2 后续开发的影响

- **正面基础**：
  - `SoundResourceDiagnostics` 与 `SoundIdFieldSync` 已将声音校验、资源存在性判断与输入同步从 ImGui 渲染中解耦，F.2 实现“声音试听按钮”和“注册表关键字搜索下拉”时可直接复用，无需重写校验或同步逻辑。
  - `ActorEventTimeBounds` 统一了创建、编辑、拖动与命令层的 Spawn 存在性边界，F.2 扩展动画事件模板或批量声音事件时可直接调用。
  - `AnimationAssetLibrary.acceptsGlobalPackSync()` / `markReadOnlySnapshot()` 确立了清晰的资产库所有权边界，F.2 优化动作素材库与全局动作包 UI 时不会再引入 C.2 快照污染风险。
