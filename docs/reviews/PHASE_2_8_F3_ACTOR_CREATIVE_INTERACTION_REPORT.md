# Phase 2.8-F.3 交付报告：演员系统创作交互与 UI 一致性收口

- **阶段**: Phase 2.8-F.3 — 演员系统创作交互与 UI 一致性收口
- **开发基准**: `b3c4a99482cceb31651c1306be973a0623f5b953`
- **回归保护**: 未重构容器建造拆除渲染、季节/积雪/天气系统、工程保存恢复、视频导出核心管线、Sodium / Iris / BSL 兼容层、骨骼动画求值核心、路径运动与道具事件求值核心。

---

## 1. 实际审查发现的问题及根因

| 编号 | 实际问题 | 根因 | 处理结果 |
|---|---|---|---|
| **F-UX-02** 多次出场道具归属不透明 | `EntitySpawnClipPropertyAdapter.renderPerformanceHub` 原使用松散时间重叠筛选道具，未按 `ActorTrack.findSpawnClipAt` 区分当前出场道具与其他出场道具；二次出场无道具时仅显示“未添加”，未解释道具不跨出场自动继承。 | 缺少基于真实 Spawn 归属规则的只读上下文汇总器。 | 新增 [`ActorSpawnContextSummary`](../../src/main/java/com/director/ui/properties/actor/ActorSpawnContextSummary.java)，在出场「演出内容」区显示多出场序号（第 N / M 次出场）、本次出场道具空态、其他出场道具数量提示与播放头实时持物，不修改底层道具归属规则。 |
| **F-UX-03** FOLLOW 关系覆盖自身路径缺少直接反馈 | `ActorControlAttribution.tipsForSpawn` 仅在默认折叠的 `spawnPresetCard` 中渲染，在出场属性面板主视图看不到当前位置由何驱动。 | 已有 `ActorPoseFeedback` 控制归因未透出到出场导航卡顶层。 | 在 [`ActorControlAttribution`](../../src/main/java/com/director/actor/runtime/ActorControlAttribution.java) 新增 `rootControlSummary(feedback, hasOwnRoute)`，在 `EntitySpawnClipPropertyAdapter` 直接读取已捕获的 `ActorPoseFeedback`（不重复求值）展示「当前位置控制」，当 `RELATION` 覆盖自身路径时明确提示原因并说明不会删除原路径。 |
| **F-UX-04 / F-UX-07** 世界工具状态与 LookAt 拾取反馈分散 | `StatusBarPanel` 底部状态栏未显示演员世界交互工具（放置演员、拾取注视目标、路径绘制/编辑、骨骼姿态）的当前模式与 Esc 取消提示；且 `EntityLookAtClipPropertyAdapter.pickingWorldPoint` 未接入 `ActorAnimationEditingLifecycle.cancelTransientWork()`。 | 缺少只读的世界工具状态聚合与生命周期挂载。 | 新增只读 [`ActorWorldToolStatus`](../../src/main/java/com/director/ui/properties/actor/ActorWorldToolStatus.java) 接入 `StatusBarPanel`（播放/导出时自动隐藏，不改变既有鼠标左右键绑定，不建第二套工具框架）；`EntityLookAtClipPropertyAdapter` 新增 `isAnyWorldPointPicking()` / `cancelActiveWorldPick()` 并挂入 `ActorAnimationEditingLifecycle.cancelTransientWork()`。 |
| **Task 04** 动画兼容性层级与演员类型切换失败缺少解释 | 动画列表仅显示“兼容 / 不兼容”，无法解释“跨骨架可试穿/播放但不可直接编辑”；演员类型切换被拒时仅显示笼统单行提示，未列出阻塞动画与非破坏性处理建议。 | `ActorRigCompatibility` 缺少分等级能力枚举与类型切换诊断结构。 | 在 [`ActorRigCompatibility`](../../src/main/java/com/director/actor/rig/ActorRigCompatibility.java) 新增 `CompatibilityLevel`（`DIRECT_EDITABLE` / `PLAYBACK_MAPPED` / `INCOMPATIBLE`）、`evaluateAsset` / `evaluateBuiltin` 与 `diagnoseTypeChange()`；接入 `ActorAnimationCatalog`、`ActorAnimationAssetPanel`、`ActorPropertyEditing` 与 `ActorProjectPropertyAdapter`，不放宽严格编辑边界，不自动删改动画。 |
| **F-UX-05** 中文 `AlwaysAutoResize` 弹窗可能偏窄挤压 | `ActorSelectorPanel`、`ActorPathLibraryPanel`、`ActorProjectPropertyAdapter`（删除确认）及 `ActorAnimationAssetPanel` 的 `AlwaysAutoResize` 弹窗缺少最小/最大宽度约束。 | 仅 Create Actor 弹窗设过固定宽度，其余弹窗沿用无约束 `AlwaysAutoResize`。 | 统一为上述演员相关弹窗补充 `ImGui.setNextWindowSizeConstraints(UITheme.scaled(340–400f), 0f, UITheme.scaled(520–580f), Float.MAX_VALUE)`。 |
| **F-UX-12** 摄像机跟随与注视摄像机组合缺少说明 | `EntityLookAtClipPropertyAdapter` 在 `CAMERA` 模式下仅显示标题，未说明其依赖时间线摄像机片段。 | 缺少简洁组合说明。 | 在 `CAMERA` 模式下补充一行 `textDisabled` 说明（优先追踪时间线激活的摄像机片段，含跟随/环绕镜头，无片段时回退视口镜头）。 |
| **Task 06** 临时状态清理入口一致性 | `TimelineModel.setPlaying(true)` 未直接触发 `ActorEditorOverrides.get().clearTransientPreviews()`，且 `UiActorEditorOverrideProvider.clearTransientPreviews()` 仅停了试穿和声音试听、未统一调用 `ActorAnimationEditingLifecycle.cancelTransientWork()`。 | 多个生命周期入口清理范围略有差异。 | `UiActorEditorOverrideProvider.clearTransientPreviews()` 统一委托 `ActorAnimationEditingLifecycle.cancelTransientWork()`（一并清理动画试穿、声音试听、LookAt 世界拾取、数值草稿、骨骼 Gizmo 与关键帧临时弹窗），并在 `TimelineModel.setPlaying(true)` 触发，确保切演员/切工具/播放/导出/切工程/关闭 Director 行为完全一致，且绝不撤销已提交编辑。 |

---

## 2. Backlog 处理状态总览（已同步更新 `ACTOR_F_CREATIVE_UX_BACKLOG.md`）

| 编号 | 优先级 | 状态 | 处理说明 |
|---|---|---|---|
| **F-UX-02** | P1 | ✅ 已闭环 | 多出场序号、本次出场道具空态、其他出场道具提示、播放头实时持物 |
| **F-UX-03** | P1 | ✅ 已闭环 | 读取既有 `ActorPoseFeedback` 展示位置控制来源与 `RELATION` 覆盖路径说明 |
| **F-UX-04** | P2 | ✅ 已闭环 | LookAt 拾取状态接入底部状态栏与统一生命周期清理 |
| **F-UX-05** | P2 | ✅ 已闭环 | 演员相关 `AlwaysAutoResize` 中文弹窗统一补充宽幅约束 |
| **F-UX-07** | P2 | ✅ 已闭环 | 底部状态栏统一显示当前演员世界工具名称、真实按键与 Esc 取消提示 |
| **F-UX-09** | P2 | ✅ 已核实（既有已达标） | 核实 `bodyShare` 已译为「身体分担」、`envelope_hint` 已给出导演向说明，无需重复开发 |
| **F-UX-11** | P1 | ⏳ 按路线留待 G 阶段 | 长演出多道具预览缓存优化按路线图归属 G 阶段，本轮不重构 |
| **F-UX-12** | P2 | ✅ 已闭环 | 注视摄像机模式补充时间线摄像机切片组合说明 |
| **新增：骨架类型切换反馈** | P1 | ✅ 已闭环 | 失败时列出阻塞动画名称/ID 及非破坏性建议，零 Undo / 零 Dirty |
| **新增：动画兼容性与可编辑性反馈** | P1 | ✅ 已闭环 | 列表与详情明确区分「可编辑 / 跨骨架可播放 / 不兼容」 |

---

## 3. 已存在而无需重复开发的功能

- **F-UX-09 参数导演向文案**：`zh_cn.json` 已将 `bodyShare` 译为「身体分担」并附说明，混合权重/包络曲线已有 `gui.director.actor.blend.envelope_hint` 解释，核实后保留未重复修改。
- **F-UX-01 / F-UX-06 / F-UX-08 / F-UX-10**：已在 F.1 及 D.R 后闭环（六类演出导航卡、集中式 `ActorPropertyBreadcrumb`、创建后聚焦反馈、`MIRROR` / `PASS_OBJECT`），本轮直接复用。
- **根运动控制归因底层**：`ActorPoseFeedback` 与 `ActorControlAttribution` 已在运行时捕获 `RootControl`，本轮仅读取展示，未在 UI 侧重复求值。

---

## 4. 修改文件清单及修改原因

### 新增文件
- [`src/main/java/com/director/ui/properties/actor/ActorSpawnContextSummary.java`](../../src/main/java/com/director/ui/properties/actor/ActorSpawnContextSummary.java)：F-UX-02 多出场序号与 Spawn 级道具归属只读汇总。
- [`src/main/java/com/director/ui/properties/actor/ActorWorldToolStatus.java`](../../src/main/java/com/director/ui/properties/actor/ActorWorldToolStatus.java)：F-UX-04 / F-UX-07 演员世界工具状态与按键提示只读聚合。
- [`src/test/java/com/director/ui/actor/Phase28F3ActorCreativeInteractionTest.java`](../../src/test/java/com/director/ui/actor/Phase28F3ActorCreativeInteractionTest.java)：Phase 2.8-F.3 行为回归测试套件（6 项行为测试）。

### 修改文件
- [`src/main/java/com/director/actor/runtime/ActorControlAttribution.java`](../../src/main/java/com/director/actor/runtime/ActorControlAttribution.java)：新增 `rootControlSummary(...)` 区分 `RELATION` 覆盖自身路径提示。
- [`src/main/java/com/director/actor/rig/ActorRigCompatibility.java`](../../src/main/java/com/director/actor/rig/ActorRigCompatibility.java)：新增 `CompatibilityLevel`、`evaluateAsset` / `evaluateBuiltin` 与 `diagnoseTypeChange()`。
- [`src/main/java/com/director/ui/actor/pose/ActorAnimationCatalog.java`](../../src/main/java/com/director/ui/actor/pose/ActorAnimationCatalog.java)：`Entry` 透出真实 `CompatibilityLevel` 与 `editable()`。
- [`src/main/java/com/director/ui/actor/pose/ActorAnimationAssetPanel.java`](../../src/main/java/com/director/ui/actor/pose/ActorAnimationAssetPanel.java)：列表与详情展示兼容性/可编辑性标识，并为两个 `AlwaysAutoResize` 弹窗补充宽幅约束。
- [`src/main/java/com/director/ui/actor/ActorPropertyEditing.java`](../../src/main/java/com/director/ui/actor/ActorPropertyEditing.java)：`changeType` 失败异常复用 `diagnoseTypeChange().reason()`。
- [`src/main/java/com/director/ui/properties/adapters/ActorProjectPropertyAdapter.java`](../../src/main/java/com/director/ui/properties/adapters/ActorProjectPropertyAdapter.java)：类型切换失败展示具体阻塞动画与非破坏性建议；删除确认弹窗补充宽幅约束。
- [`src/main/java/com/director/ui/properties/adapters/EntitySpawnClipPropertyAdapter.java`](../../src/main/java/com/director/ui/properties/adapters/EntitySpawnClipPropertyAdapter.java)：接入 `ActorSpawnContextSummary` 与 `ActorControlAttribution.rootControlSummary`。
- [`src/main/java/com/director/ui/properties/adapters/EntityLookAtClipPropertyAdapter.java`](../../src/main/java/com/director/ui/properties/adapters/EntityLookAtClipPropertyAdapter.java)：暴露世界拾取活动状态与取消入口，并在 `CAMERA` 模式补充组合提示。
- [`src/main/java/com/director/ui/actor/pose/ActorAnimationEditingLifecycle.java`](../../src/main/java/com/director/ui/actor/pose/ActorAnimationEditingLifecycle.java)：`cancelTransientWork()` 补充清理 LookAt 世界拾取。
- [`src/main/java/com/director/ui/actor/UiActorEditorOverrideProvider.java`](../../src/main/java/com/director/ui/actor/UiActorEditorOverrideProvider.java)：`clearTransientPreviews()` 统一委托 `ActorAnimationEditingLifecycle.cancelTransientWork()`。
- [`src/main/java/com/director/timeline/model/TimelineModel.java`](../../src/main/java/com/director/timeline/model/TimelineModel.java)：`setPlaying(true)` 触发 `clearTransientPreviews()`。
- [`src/main/java/com/director/ui/panels/StatusBarPanel.java`](../../src/main/java/com/director/ui/panels/StatusBarPanel.java)：渲染 `ActorWorldToolStatus` 工具提示段。
- [`src/main/java/com/director/ui/actor/ActorSelectorPanel.java`](../../src/main/java/com/director/ui/actor/ActorSelectorPanel.java) & [`src/main/java/com/director/ui/actor/path/ActorPathLibraryPanel.java`](../../src/main/java/com/director/ui/actor/path/ActorPathLibraryPanel.java)：为 `AlwaysAutoResize` 中文弹窗补充宽幅约束。
- [`src/main/resources/assets/director/lang/zh_cn.json`](../../src/main/resources/assets/director/lang/zh_cn.json) & [`src/main/resources/assets/director/lang/en_us.json`](../../src/main/resources/assets/director/lang/en_us.json)：双侧各新增 24 键（共 4,044 键，差集为 0）。
- [`docs/design/ACTOR_F_CREATIVE_UX_BACKLOG.md`](../design/ACTOR_F_CREATIVE_UX_BACKLOG.md)：同步更新 Backlog 关闭状态。

---

## 5. 自动化测试与构建结果

- **命令**：`.\gradlew.bat test build --rerun-tasks`
- **构建与测试统计**：`BUILD SUCCESSFUL in 2m 43s` — 562 个测试套件，共 **3,855** 项测试，通过 **3,851**，失败 **0**，错误 **0**，跳过 **4**（既有外部环境依赖跳过）。
- **新增专项测试**（[`Phase28F3ActorCreativeInteractionTest.java`](../../src/test/java/com/director/ui/actor/Phase28F3ActorCreativeInteractionTest.java)，6 项纯行为测试）：
  1. `multiSpawnContextDistinguishesOwnedPropsOtherSpawnPropsAndLiveHeldProps`
  2. `rootControlAttributionExplainsRelationOverridingOwnRoute`
  3. `worldToolStatusResolvesPriorityAndSuppressesDuringPlaybackOrExport`
  4. `animationCapabilitiesDistinguishEditableMappedAndIncompatible`
  5. `typeChangeRejectionReportsBlockingAnimationsWithoutMutatingOrDirtying`
  6. `startingPlaybackCancelsTransientTryOnWithoutDirtyOrUndo`

---

## 6. 尚未解决的问题

- **F-UX-11**（长演出多道具事件预览缓存优化）按既定路线图留待 **G 阶段** 处理，本轮未做底层性能重构。
- 本轮所有 ImGui 视觉排版、弹窗宽度、状态栏文字截断与游戏内交互手感尚未执行真机验收，保留为 `MANUAL_REQUIRED`。

---

## 7. 真机验收清单（`MANUAL_REQUIRED`）

1. **多次出场道具归属（F-UX-02）**：为同一演员创建两段 Spawn，仅在第 1 次出场挂道具；选中第 2 次出场，确认显示「第 2 / 2 次出场」与「本次出场未配置」提示，且说明其他出场有 1 个道具事件、不自动继承。
2. **FOLLOW 覆盖路径控制权（F-UX-03）**：为已有路径的演员添加 `FOLLOW` 关系片段，播放头移入重叠区间并选中 Spawn，确认显示「当前位置控制：演员关系」及“自身路径暂不生效”的提示；关系结束后路径自动恢复。
3. **底部状态栏世界工具提示（F-UX-04 / F-UX-07）**：依次进入放置演员、拾取注视目标、绘制路径、路径编辑、骨骼姿态工具，确认底部状态栏显示对应工具名与真实按键提示；按 `Esc`、切换工具、点击播放或开始导出后提示立即消失。
4. **动画兼容性与类型切换失败反馈**：
   - 选中村民打开动画资产库，确认村民原生动作标「可编辑」、玩家人形动作标「跨骨架可播放」并提示不可直接编辑源骨架、四足动作标「不兼容」。
   - 为已绑定玩家动作的演员尝试切换类型为 `牛`，确认拒绝切换并给出具体阻塞动画名与非破坏性处理建议，且不产生撤销点或工程未保存标记。
5. **中文弹窗宽度与摄像机注视说明（F-UX-05 / F-UX-12）**：打开重命名演员、删除演员、删除路径、保存动作包弹窗，确认中文文字与按钮无挤压截断；在注视片段选择「摄像机」模式，确认显示时间线摄像机片段组合提示。
6. **Sodium + Iris + BSL 回归**：确认渲染与导出基线无回归。
