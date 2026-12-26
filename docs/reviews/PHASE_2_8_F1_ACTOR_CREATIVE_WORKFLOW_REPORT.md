# Phase 2.8-F.0 / F.1 交付报告：演员创作工作流与上下文属性面板

- **阶段**: Phase 2.8-F.0 / F.1 — Actor Creative Workflow & Contextual Inspector
- **基线提交**: `a523971948aff3ac336cb96988ae3195c35e6470`
- **增量审查范围**: `08a5d76d6267581310b9054e952db82dace3e0ca` → `a523971948aff3ac336cb96988ae3195c35e6470`（共 29 个提交）
- **状态**: 代码、文档与自动化测试已完成，等待复审（未进入 F.2）

---

## 1. F.0-PRE：验收期间 29 个提交回归审查结果

审查了 `08a5d76d..a5239719` 全部 29 个提交，重点核查了 PRE-01 至 PRE-04 四个域：

### PRE-01 全局动作包、导出与跨人形骨骼重定向（`b65c463a`, `084f79c6`, `64e76b4d`, `204108f9`）
- **已验证通过**：
  - `ProjectAssetSnapshotBuilder` 仅通过 `ProjectAssetDependencyCollector` 收集项目实际引用的资产，未引用的全局动作包不会污染归档工程。
  - `HumanoidRetargeting` 针对人形骨骼（`ArticulatedPlayerRig` 等）进行标准骨骼重定向，非人形不兼容骨架继续拒绝。
  - 预览与导出共享同一 `AnimationAssetLibrary` / `ProjectAssetViews` 资产解析链。
- **发现并修复的具体问题**：
  1. **C.2 项目资产快照优先级与隔离风险**：`GlobalAnimationPackStore.syncInto(AnimationAssetLibrary)` 原实现直接向传入的 `library` 注册缓存资产实例，若传入的是 `ProjectAssetViews` / `ExportResourceViews` 快照视图，存在覆盖或反向修改项目快照的风险；且直接共享对象引用会导致项目内编辑污染全局缓存。
     - **修复**（[`GlobalAnimationPackStore.java`](../../src/main/java/com/director/actor/animation/pack/GlobalAnimationPackStore.java)）：若传入视图不是编辑器主库，则重定向写入 `AnimationAssetLibrary.getEditorInstance()`（确保项目资产快照永远优先）；注册时使用深拷贝资产，彻底隔离全局缓存与项目资产。
  2. **安装文件名路径穿越边界**：`GlobalAnimationPackStore.installPack(...)` 新增文件名清洗与规范化目录边界检查，拒绝 `..` 与越界路径。

### PRE-02 群组 Gizmo 与关键帧（`8aa8f965`, `4edf504a`, `eded6f8c`, `e9ad60bd`, `023f7907`, `2004c7f2`, `709ff769`）
- **核查结果**：
  - `GROUP_CENTER`、`INDIVIDUAL_ORIGINS`、`ORBIT_ONLY` 三种旋转枢轴模式及群组关键帧写入逻辑一致。
  - `4edf504a` 已修复关系驱动成员在组拖拽时被错误覆盖的问题；`709ff769` 冻结了拖拽原点避免视觉更新抵消平移增量。
  - 拖拽实时预览、单次 Undo/Redo、取消拖拽恢复均由现有测试覆盖，未发现需改动的新回归。

### PRE-03 自动贴地（`e7ed972f`）
- **核查结果**：
  - 沿实体方块表面贴地保持在既有 E 路径采样体系内，未引入寻路或物理引擎；支持无碰撞装饰穿透、区块未加载安全降级、随机 Seek 与导出一致性，未发现阻塞性回归。

### PRE-04 渲染与名称标签（`9f1d1727`, `a5239719`, `66a376bb`）
- **核查结果**：
  - Gizmo 双 Pass X-ray 渲染在导出过滤器中已排除，不影响视频导出成片。
  - 头顶名称标签开关已接入演员及演员组属性面板，不破坏既有 Sodium / Iris 冻结基线。

### 顺带发现并修复的既有校验缺陷
- **`AnimationEventParameters.identifier(...)` 空字符串漏检**：Minecraft 1.21.10 中 `Identifier.tryParse("")` 返回非空 `minecraft:`（空 path），导致 `PLAY_SOUND` 缺少 `soundId` 时未被校验拦截。
  - **修复**（[`AnimationEventParameters.java`](../../src/main/java/com/director/actor/prop/AnimationEventParameters.java)）：显式校验 `value.isBlank()` 与 `parsed.getPath().isBlank()`，拒绝空或无路径的 `soundId`。

---

## 2. F.0 演员功能清单与真实入口盘点

已全面更新 `docs/design/` 下四份设计文档，按 `PRIMARY / SHORTCUT / ADVANCED / DUPLICATE / LEGACY / UNREACHABLE` 对所有演员功能与 UI 入口完成盘点：

1. [`ACTOR_FUNCTION_INVENTORY.md`](../design/ACTOR_FUNCTION_INVENTORY.md) — 全量演员底层能力清单与 UI 可达性状态。
2. [`ACTOR_UI_ENTRY_MATRIX.md`](../design/ACTOR_UI_ENTRY_MATRIX.md) — 真实 UI 入口矩阵（明确主入口、快捷入口、高级入口与重复入口）。
3. [`ACTOR_CREATIVE_WORKFLOW_AUDIT.md`](../design/ACTOR_CREATIVE_WORKFLOW_AUDIT.md) — 创作工作流审计、信息架构对照与 F.1 落地映射。
4. [`ACTOR_F_CREATIVE_UX_BACKLOG.md`](../design/ACTOR_F_CREATIVE_UX_BACKLOG.md) — F.1 完成项与 F.2/F.3 后续待办分层。

### 重复入口处理原则与理由
- **保留为 `SHORTCUT`（不强删）**：时间线右键菜单（添加道具/动作/姿势）与演员轨道属性卡的快捷创建按钮，为熟练用户提供高效直达路径，底层全部收敛至 `ActorTrackClipAuthoringService` 同一服务，确保创建结果、时间钳制、选中焦点与 Undo 语义完全一致。
- **确立为 `PRIMARY`**：选中 **出场片段（Spawn）** 后的右侧属性面板「**演出内容**」区，作为新用户与日常创作的统一总览和调度中心（移动路径 / 动作动画 / 注视目标 / 道具 / 声音事件 / 演员关系）。
- **标注为 `ADVANCED`**：动作素材面板、局部骨骼姿态编辑器、双足/双手 IK 细调与全局动作包管理器，避免阻塞主创作流。

---

## 3. F.1-A / F.1-B：属性面板优化前后对照

| 维度 | 优化前 | 优化后（F.1） |
|---|---|---|
| 上下文定位 | 选中 Spawn / 子片段 / 事件时缺少统一层级提示，用户难以判断当前处于“演员 / 出场 / 子项”哪一层 | 在 [`EntitySpawnClipPropertyAdapter.java`](../../src/main/java/com/director/ui/properties/adapters/EntitySpawnClipPropertyAdapter.java) 与 [`EntityActionClipPropertyAdapter.java`](../../src/main/java/com/director/ui/properties/adapters/EntityActionClipPropertyAdapter.java) 顶部统一接入 `ActorPropertyBreadcrumb` |
| 出场演出总览 | 移动、动作、注视、道具、声音、关系分散在轨道右键、工具栏与多个子面板中，出场属性面板无总览 | 在出场属性面板新增低饱和度 3 列表格「**演出内容**」卡，统一展示 6 类演出状态、摘要，并提供 `编辑` / `+` 入口 |
| 归属语义 | 用户容易混淆 Spawn 内嵌子区间与轨道独立片段 | 在「演出内容」区明确区分 Spawn 内嵌区间与轨道独立片段（路径/道具/声音/关系）的归属提示 |
| 被动浏览副作用 | — | 确认仅选中或切换上下文绝不修改模型、不增加 `editRevision`、不产生撤销点；删除/Undo/Redo/切档时通过 `PropertyContextService` 安全清理失效引用 |
| 无头/边界健壮性 | `PropertyContextService.getActorInspection()` 在 `DirectorServices` 未初始化时可能抛异常 | 增加 `DirectorServices.isInitialized()` 守卫，确保上下文清理安全 |

---

## 4. F.1-C：独立声音事件（`PLAY_SOUND`）完整操作说明

此前底层 `ActorEventSources`、`ActorAnimationEventEffects`、`ActorAnimationSoundExport` 已完整支持 `EntityActionClip(ActionType.PLAY_SOUND)`，但 UI 与编辑会话未开放入口。本轮补齐完整闭环：

1. **创作入口**：
   - **主入口**：选中演员的出场片段（Spawn）→ 属性面板「演出内容」→「声音事件」行点击 `+`。
   - **快捷入口**：选中演员轨道 → 属性面板「交互与道具」卡 → 点击「添加声音事件」。
   - 若播放头位于出场范围外，创建服务会自动将触发时间钳制到出场区间内，并自动选中新建的声音事件，在属性面板中直接展开编辑界面。
2. **编辑参数**（[`EntityActionClipPropertyAdapter.java`](../../src/main/java/com/director/ui/properties/adapters/EntityActionClipPropertyAdapter.java) + [`ActorClipPropertyEditSession.java`](../../src/main/java/com/director/ui/actor/edit/ActorClipPropertyEditSession.java)）：
   - **触发时间（Trigger Time）**：支持拖拽与精确输入，支持完整 Undo/Redo 恢复。
   - **常用 Minecraft 声音预设**：内置 11 个高频演出预设（采石、放置木块、铁砧敲击、挥剑、脚步、村民、爆炸、钟声、开关门、落水），一键填入。
   - **自定义 `soundId`**：支持输入任意合法 Minecraft 声音 ID（如 `minecraft:block.stone.break`），非法或空 ID 会被拒绝且不污染撤销栈。
   - **音量（Volume, `0.0–4.0`）与音调（Pitch, `0.1–4.0`）**：实时校验与提交。
3. **与动画循环声音的明确区分**：
   - **独立声音事件**：在演出时间轴指定时间点触发一次（例如第 5 秒施工敲击声），不依赖骨骼动画。
   - **动画素材内部声音**：绑定在动作资产循环中，动作每循环一次触发一次（例如挥镐动作每次挥下发声）。
   - 声音事件属性面板内置说明提示，明确二者语义。

---

## 5. F.1-D：握持参数与「施工动作 + 持物 + 注视」组合指导

- **双手握持上下文提示**（[`ActorGripControls.java`](../../src/main/java/com/director/ui/actor/pose/ActorGripControls.java)）：
  - 当道具槽位非 `BOTH_HANDS` 时，显示清晰提示，引导用户将槽位切换为「双手（`BOTH_HANDS`）」以展开双手握持 IK 与偏移参数，消除“找不到握持参数”的困惑。
- **组合演出指导**（[`docs/user-guide/ACTOR_QUICK_START_ZH.md`](../user-guide/ACTOR_QUICK_START_ZH.md)）：
  - 提供从创建演员、设置出场、绑定路径、添加挥镐动作、装备铁镐、配置世界点注视目标、添加施工声音事件，到调整双手握持与导出视频的完整图文步骤（完全对照真实按钮与面板名称）。

---

## 6. F.1-E / F.1-F：统一视觉、i18n 与创建后反馈

- **视觉克制**：出场「演出内容」区采用低饱和度分组表格与轻量标签，避免高饱和彩色按钮堆砌。
- **i18n 严格对齐**：[`zh_cn.json`](../../src/main/resources/assets/director/lang/zh_cn.json) 与 [`en_us.json`](../../src/main/resources/assets/director/lang/en_us.json) 同步新增 45 个键，双侧键数均为 **3,990**，差集为 **0**。
- **创建后选中与非静默反馈**：
  - 通过 [`ActorTrackClipAuthoringService.java`](../../src/main/java/com/director/ui/actor/track/ActorTrackClipAuthoringService.java) 新增 `createSoundEvent(...)` 与 `focusCreatedSoundEvent(...)`。
  - 在 `EntitySpawnClipPropertyAdapter` 中，所有 `+` / `编辑` 操作均带 `InlineNotice` 明确反馈，无静默失败。

---

## 7. 自动化测试与构建验证

### 全量构建与测试命令
```powershell
.\gradlew.bat test build --rerun-tasks
```
- **执行结果**：`BUILD SUCCESSFUL in 4m 18s`
- **测试统计**（来自 `build/test-results/test/*.xml`）：557 个测试套件，共 **3,821** 项测试，通过 **3,817**，失败 **0**，错误 **0**，跳过 **4**（既有外部环境依赖跳过）。

### Phase 2.8-F.1 专项测试清单（`Phase28F1CreativeWorkflowTest.java`，20/20 通过）

| 编号 | 测试方法 | 覆盖目标 | 验证类别 |
|---|---|---|---|
| T01 | `t01_globalPackSyncDoesNotMutateProjectSnapshotAndIsolatesEdits` | PRE-01 全局动作包同步不覆盖/污染 C.2 项目资产快照，编辑隔离 | `BEHAVIOR` |
| T02 | `t02_globalPackInstallRejectsPathTraversal` | PRE-01 安装路径穿越防御 | `BEHAVIOR` |
| T03 | `t03_passiveContextSwitchDoesNotDirtyModel` | F.1-A 被动浏览/切换选中上下文不触发模型 Dirty 与撤销点 | `BEHAVIOR` |
| T04 | `t04_deletingFocusedClipClearsStaleInspectionContext` | F.1-A 删除/切档清理失效上下文引用 | `BEHAVIOR` |
| T05 | `t05_createSoundEventFromSpawnClampsToSpawnAndFocuses` | F.1-C 出场内创建独立声音事件、自动钳制时间与选中聚焦 | `BEHAVIOR` |
| T06 | `t06_soundEventEditSessionCommitsAndUndoesTriggerTimeAndParams` | F.1-C 声音事件触发时间、soundId、音量、音调编辑与 Undo/Redo | `BEHAVIOR` |
| T07 | `t07_soundEventValidationRejectsInvalidSoundIdAndOutOfRange` | F.1-C 空/非法 `soundId` 及越界音量/音调拦截 | `BEHAVIOR` |
| T08 | `t08_soundEventPersistsThroughTimelineDtoRoundTrip` | F.1-C 声音事件持久化序列化往返 | `BEHAVIOR` |
| T09 | `t09_independentSoundEventDispatchesAndExportsWithoutBoneAnimation` | F.1-C 独立声音事件无需骨骼动画即可采集与导出 | `BEHAVIOR` |
| T10 | `t10_loopingAnimationSoundAndIndependentSoundCoexist` | F.1-C 动画循环声音与独立声音事件并存互不干扰 | `BEHAVIOR` |
| T11 | `t11_spawnPerformanceHubCreatesPathActionLookAtPropSoundRelation` | F.1-B 六类演出内容统一创建链路与归属验证 | `BEHAVIOR` |
| T12 | `t12_constructionComboActionPropWorldLookAtAndSoundCoexist` | F.1-D 施工动作 + 持物 + 世界点注视 + 声音组合共存 | `BEHAVIOR` |
| T13 | `t13_twoHandGripValidationRequiresBothHandsSlot` | F.1-D 双手握持参数与槽位语义契约 | `CONTRACT` |
| T14 | `t14_undoRedoAfterSoundAndPropCreationRestoresCleanState` | F.1-F 创建后连续 Undo/Redo 状态一致性 | `BEHAVIOR` |
| T15 | `t15_projectSwitchClearsActorInspectionWithoutException` | F.1-A 切换工程清理检查上下文无异常 | `BEHAVIOR` |
| T16 | `t16_i18nZhAndEnKeysAreInStrictParity` | F.1-E `zh_cn.json` 与 `en_us.json` 键集合零差集 | `CONTRACT` |
| T17 | `t17_allNewF1I18nKeysExistInBothLocales` | F.1-E 本轮新增 i18n 键双语齐全且非空 | `CONTRACT` |
| T18 | `t18_designDocsAndQuickStartGuideExistAndNonEmpty` | F.0/F.1 设计文档与快速上手手册存在性检查 | `CONTRACT` |
| T19 | `t19_actorActionClipAdapterSupportsPlaySoundInUiMetadata` | F.1-C UI 适配器事件类型支持契约 | `PARTIAL`（ImGui 视觉布局需 `MANUAL_REQUIRED`） |
| T20 | `t20_soundEventCreationOutsideSpawnClampsIntoSpawnWindow` | F.1-C 播放头在出场外时自动钳制到出场边界内 | `BEHAVIOR` |

> 注：以上涉及 ImGui 实际渲染布局、按钮点击交互、游戏内音效听感与视频成片音画同步的部分均标记为 `MANUAL_REQUIRED`，不以源码存在替代真机验收。

---

## 8. 真机手工验收清单（`MANUAL_REQUIRED`）

1. **出场属性面板「演出内容」区**：选中任意演员的 Spawn 片段，确认顶部面包屑正常显示，下方「演出内容」6 行（移动路径 / 动作动画 / 注视目标 / 道具 / 声音事件 / 演员关系）排版整洁、低饱和度、无文字截断。
2. **从出场一键添加 6 类演出**：分别点击各行 `+` 与 `编辑`，确认自动选中对应对象并给出 `InlineNotice` 提示，无静默无反应。
3. **独立声音事件（补验收项）**：
   - 不创建任何骨骼动画，仅选中 Spawn → 声音事件 `+`。
   - 选择预设（如采石 `minecraft:block.stone.break`），调整触发时间、音量、音调，按 `Ctrl+Z` / `Ctrl+Y` 验证撤销重做。
   - 预览播放确认在指定秒数发声；导出视频确认音频正确写入成片。
4. **握持参数（补验收项）**：
   - 装备铁镐在 `MAIN_HAND` 时，查看握持区是否出现“切换至双手（`BOTH_HANDS`）以调整双手握持”的提示。
   - 切换为 `BOTH_HANDS` 后，确认双手握持参数可调且实时生效。
5. **施工动作 + 持物 + 世界点注视组合（补验收项）**：
   - 按 [`ACTOR_QUICK_START_ZH.md`](../user-guide/ACTOR_QUICK_START_ZH.md) 步骤组合挥镐动作、铁镐道具、世界坐标注视与敲击声音，确认预览与导出一致。
6. **被动浏览不脏工程**：依次点击演员、出场、声音事件、道具事件后关闭，确认未产生多余撤销记录。

---

## 9. 变更文件清单

- **生产代码**：
  - `src/main/java/com/director/actor/animation/pack/GlobalAnimationPackStore.java`
  - `src/main/java/com/director/actor/prop/AnimationEventParameters.java`
  - `src/main/java/com/director/ui/actor/edit/ActorClipPropertyEditSession.java`
  - `src/main/java/com/director/ui/actor/pose/ActorGripControls.java`
  - `src/main/java/com/director/ui/actor/track/ActorTrackClipAuthoringService.java`
  - `src/main/java/com/director/ui/properties/PropertyContextService.java`
  - `src/main/java/com/director/ui/properties/adapters/ActorTrackPropertyAdapter.java`
  - `src/main/java/com/director/ui/properties/adapters/EntityActionClipPropertyAdapter.java`
  - `src/main/java/com/director/ui/properties/adapters/EntitySpawnClipPropertyAdapter.java`
- **本地化资源**：
  - `src/main/resources/assets/director/lang/zh_cn.json`
  - `src/main/resources/assets/director/lang/en_us.json`
- **测试**：
  - `src/test/java/com/director/ui/actor/Phase28F1CreativeWorkflowTest.java`
- **文档**：
  - `docs/design/ACTOR_FUNCTION_INVENTORY.md`
  - `docs/design/ACTOR_UI_ENTRY_MATRIX.md`
  - `docs/design/ACTOR_CREATIVE_WORKFLOW_AUDIT.md`
  - `docs/design/ACTOR_F_CREATIVE_UX_BACKLOG.md`
  - `docs/user-guide/ACTOR_QUICK_START_ZH.md`
  - `docs/reviews/PHASE_2_8_F1_ACTOR_CREATIVE_WORKFLOW_REPORT.md`

---

## 10. 留待 F.2 / F.3 处理的开放 UX 项

- **F.2（动作、道具、声音与动画素材编辑体验）**：
  - 动作库试穿预览（Hover/Try-on）与常用动画事件模板化。
  - 声音事件支持直接在面板试听（Play Preview Button）与按关键字过滤 Minecraft 声音注册表。
  - 道具握持姿态与动作素材的更紧密联动提示。
- **F.3（群组、世界工具、时间线交互统一）**：
  - 群组与单个演员属性面板的视觉节奏进一步统一，时间线快捷键补全与剩余硬编码中文清理。
