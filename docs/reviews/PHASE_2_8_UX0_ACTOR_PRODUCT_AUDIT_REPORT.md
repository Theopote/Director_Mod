# Phase 2.8-UX.0 — Actor System Product, Functionality & Interaction Audit

**性质：STRICT AUDIT ONLY**  
**生产代码（`src/main/**`）修改数：0（本轮仅文档 + 必要时测试；实施前以构建核对为准）**  
**暂停：** Phase 2.8-C.2、Format v3、大规模 UI 重构、删除功能  

---

## 1. 审计基线

| 项 | 值 |
|---|---|
| 仓库 | https://github.com/Theopote/Director_Mod |
| **当前 UX.0 审计基线** | `d141a166edd28415e7b567b0bf30787e56cf45b4` |
| 相对 f91d0f9d 之后 | `97773a66` 导出 identity Gson 修复；`e18baa39` place≠relocate；`d141a166` 自动追加空闲时间 |
| f91d0f9d 真机 | **9/10 阶段性通过**（直立/预览/重放姿态/Undo/平滑肢导出/Iris·BSL/轮廓）；**组放置未验** → 后续回归 |
| f91d0f9d 冻结 | **是**（通过项禁止回归）；组放置纳入回归清单 |
| d141a16 出场逻辑 | **待综合审查**（本 UX0-15）；**本轮不改代码、不定最终交互** |
| 初版对照 | `0ecc78dd` |
| 本轮性质 | STRICT AUDIT；**`src/main/**` = 0**；不进 UX.1 / C.2 |

配套文档：

- `docs/design/ACTOR_FUNCTION_INVENTORY.md`
- `docs/design/ACTOR_UI_ENTRY_MATRIX.md`
- `docs/design/ACTOR_CREATIVE_WORKFLOW_AUDIT.md`
- `docs/design/ACTOR_UI_INFORMATION_ARCHITECTURE_PROPOSAL.md`
- `docs/design/ACTOR_PLACEMENT_AND_EXPORT_RENDER_AUDIT.md`（UX0-13 / UX0-14）
- `docs/design/ACTOR_PLACEMENT_WORKFLOW_UX0_15.md`（**UX0-15**）

---

## 2. 实际扫描范围

**起始包（并经引用扩展）：**

- `com.director.actor.**`
- `com.director.ui.actor.**`（约 168 个相关 Java 文件含测试）
- `com.director.ui.panels`（`ActorsPanel`、`ToolbarPanel`、`PropertiesPanel`、`TimelinePanel`、`MenuBarPanel`）
- `com.director.ui.properties` / adapters / actor property UI
- `com.director.timeline.model.entity`（`EntityClipType` 全套）
- `com.director.ui.timeline`（context menu、bands、actor rows）
- 导出：`ExportTimelineSnapshot`、`VideoExportManager` 演员绑定路径与 `isExporting()` 生命周期
- 诊断：`ActorProjectDiagnostics`、`ActorRuntimeDiagnosticsUI`
- **UX0-13：** 全部放置入口 + `ActorPlacementEditing`
- **UX0-14：** `ActorSelectionOutline`、`PlayerJointSeam`、`PlayerJointModel`、`PlayerJointConnectorMixin`、`PlayerActorModelMixin`
- **UX0-15：** `create`/`place`/`relocate`/`nextFreeSpawnStart`/`spawnRangeOverlaps`；Pick/Property/Group；`ActorTrack.findSpawnClipAt` 运行时边界

**方法：** 静态调用链 + 既有 C.0/C.1 报告交叉；**无 Minecraft 真机点击** → 体验项标 `MANUAL_REQUIRED` / `NOT_VERIFIED`。

---

## 3. 功能数量与成熟度统计

详见功能清单。摘要：

| 成熟度 | 约计（主功能行） |
|---|---|
| COMPLETE | ~14 |
| PARTIAL | ~18 |
| DUPLICATE_ENTRY（可并存） | ~8 |
| BROKEN / LEGACY | ~2（Transform 无创建；PoseClip 遗留） |
| UNREACHABLE | 1（`ActorSelectorPanel` 主路径） |
| 贯穿 MANUAL_REQUIRED | S01–S12 真机缺口 |

**核心结论：** 能力面宽，但 **信息架构按技术模块堆叠**，导致「能做」与「好做」脱节；重复入口与双存储模型放大混乱感。

---

## 4. 当前 UI 架构

Actors 面板 Tab 承载：工程列表、动画工作台、路径库、诊断。  
属性面板由 `PropertyContextService` 仲裁 TOOL / TIMELINE / WORLD，并优先 `actorInspection`。  
场景侧：Select / Pose / Path 三工具 + 多 Controller。  
选择：`ActorSelectionHub` + `SelectionManager` + Timeline 选区 + PCS + 路径面板局部选择。

关系图与入口表见 `ACTOR_UI_ENTRY_MATRIX.md`。

**相对用户目标布局：** 现状把 **Assets + Diagnostics + 部分 Performance 编辑** 塞进同一 Actors 宿主，且 Pose 工具属性再次嵌入动画库 → 违反「单主入口」。

---

## 5. 功能闭环问题

| 闭环 | 状态 | 说明 |
|---|---|---|
| 创建→外观→放置→编辑→删除 | 基本闭环 | 码上完整；真机 MANUAL |
| 克隆→独立编排 | **缺口** | `ActorProjectEditing.cloneActor` **不建轨道** |
| 骨骼动画创作复用独立化 | 部分 | 双入口 + 共享语义难懂 |
| 路径行走 | 基本闭环 | 无右键创建 Route |
| 道具 /「手 IK」 | 部分 | 握持约束非 IK；`ActorHandGripConstraint` |
| 互视对话 | 部分 | LookAt 双存储 |
| 保存恢复 | 部分 | Format v2 资产在世界侧（C.2） |
| 导出 | 部分 | 快照绑定存在；C0-EXPORT-GAP / G；真机 MANUAL |

---

## 6. 重复入口清单

| 项 | 分类 | 建议 |
|---|---|---|
| AnimationAssetPanel × Actors Tab + Pose 工具 | B | MERGE |
| 变换：Gizmo + LiveTransform + Spawn 属性 | B/C | KEEP 快捷 + MERGE 主入口 |
| 注视：Gizmo + 适配器 + 菜单；spawn vs track | B/F | MERGE 叙事 |
| 片段创建：Track 按钮 vs 右键 | C | KEEP |
| 路径库 vs Path 工具 | C | KEEP + 文案区分 |
| 工程诊断 vs RuntimeDiagnostics | B | MOVE 统一诊断 |
| 相机放置 vs 世界放置 | C | KEEP |
| ActorSelectorPanel | D/死 | 后续 REMOVE_UI |

---

## 7. 参数冗余清单（摘要）

- Spawn 页同时堆 Presence + Performance + 导航 → 应色块分组。  
- EditorTool 属性 ≈ 第二动画工作台 → 应收缩。  
- Relation 暴露 MIRROR/PASS_OBJECT（`ActorClipPropertyEditSession` 抛「尚未实现」；runtime `ActorRelationTimeResolver` 诊断）→ HIDE/禁用。  
- Blend/clock 等 → ADVANCED。  
- 详表留给 UX.1/UX.3 按适配器展开。

---

## 8. 选择状态问题

| ID | 问题 | 证据 | 级 |
|---|---|---|---|
| SEL-01 | 多总线并存 | Hub / SM / Timeline / PCS / Path 局部 | P2 STATE |
| SEL-02 | 演员 vs 片段易混 | 切片段清 actorInspection；列表 inspect 又抬演员 | P2 |
| SEL-03 | 骨骼选择改变工具 | `selectBone` 激活 Pose | P3（或预期） |
| SEL-04 | Undo 后选择合法性 | 未全路径证明 | P2 NOT_VERIFIED |
| SEL-05 | 删演员后 inspection | `getActorInspection` registry 校验（改善） | 缓解；MANUAL |

**禁止**新增第二套全局选择管理器；UX.1 应 **收敛仲裁文档化 + 修缺口**。

---

## 9. 片段体系问题

1. **用户必须理解多种技术片段** 才能完成「走到桌前拿东西看镜头」。  
2. **LOOK_AT / ACTION** 存在 track 级与 spawn 区间双模型。  
3. **EntityTransformClip** 有采样与持久化，**无生产 create**（`openTransformInspector` 不等于创建）。  
4. **ACTOR_POSE** 与骨骼 Pose 工具并行（LEGACY）。  
5. 视图 bands 已接近 Presence/Performance/Interaction，但命名仍偏技术。

禁止本轮改 Timeline Schema。

---

## 10. 动画编辑流程问题

见 `ACTOR_CREATIVE_WORKFLOW_AUDIT.md` §B：素材 vs 片段、双入口、独立化可发现性、退出草稿 **MANUAL_REQUIRED**。

---

## 11. 路径与交互流程问题

- Route 依赖 Path 工具（可接受）但与菜单体系不一致。  
- 步态挂在预设/运行时，非一等公民片段。  
- 道具完整；「Hand IK」名实不符。  
- Relation 子集可用；镜像/传物桩。

---

## 12. 性能与反馈问题

- 无新的 profiling 证据 → 多数 NOT_VERIFIED。  
- 导出描边溢出缓解：`ActorSelectionOutline` 跳过导出 — **方向正确**。  
- **同提交将 `PlayerJointSeam.render` 一并跳过导出 — 见 §12b / UX0-14；可能用正确性换稳定性。**  
- 诊断 Tab 同步 `scan` 可能卡顿 → MANUAL。

### 12b. UX0-13 / UX0-14 摘要

**UX0-13：** f91d0f9d 后 Editing 含 `upright()`；单人 create/place 走 Editing。组放置仍旁路。真机直立项已通过。

**UX0-14：** 真机未复现平滑肢/Iris/轮廓异常 → **f91d0f9d 导出保护阶段性接受**；Seam 仍非「纯辅助」认知。回归：组放置 + 弯曲肢抽检。

### 12c. UX0-15 出场与放置工作流

详件：`docs/design/ACTOR_PLACEMENT_WORKFLOW_UX0_15.md`。

- API：`create` / `place` / `relocate` 三分 **合理**。
- UI：仍标「放置」→ 实为添加出场；`relocate` 无主按钮；**组放置改写当前 Spawn**（UX-P05）。
- 自动追加：无跳播放头、无选中、无成功提示 → UX-P01/P06；方案 A/B/C **待产品确认**。
- 交界：运行时 last-wins **不双激活**（UX-P04 核实）；静音忽略（UX-P03）；64 次上限（UX-P02）。

---

## 13. P0—P4 缺陷清单

| ID | 级 | 类型 | 摘要 | 路径/方法 | 触发 | 证据 |
|---|---|---|---|---|---|---|
| UX0-P1-01 | P1 | WORKFLOW | TransformClip 无法从 UI 创建 | `ActorTrackClipAuthoringService.openTransformInspector`；无生产 `new EntityTransformClip` | 菜单 Transform | CODE |
| UX0-P1-02 | P1 | WORKFLOW | 克隆不形成可编排分身（无轨） | `ActorProjectEditing.cloneActor` | 克隆后期望分轨表演 | CODE |
| UX0-P1-03 | P1→**缓解** | FUNCTION | 导出跳过 JointSeam（曾标高风险） | 同左 | 弯曲肢导出 | **f91d0f9 真机未复现异常**；保留认知，组放置等回归 |
| UX-P01 | P2 | WORKFLOW | 自动追加无反馈，易误判失败并重复放置 | `nextFreeSpawnStart` / `addSpawnAppearance` | 播放头在旧 Spawn 上点放置 | CODE；真机连点日志 |
| UX-P02 | P3 | FUNCTION | 空闲搜索最多 64 次 | `nextFreeSpawnStart` | 密集阻塞段 | CODE |
| UX-P03 | P2 | STATE | 静音 Spawn 不参与重叠；unmute 后冲突 | `spawnRangeOverlaps` / `findSpawnClipAt` | 静音后放置再 unmute | CODE |
| UX-P04 | P2 | FUNCTION | 放置半开 vs 运行时闭区间 | `spawnRangeOverlaps` vs `findSpawnClipAt` | 交界时刻 | CODE：交界 **last-wins 单激活** |
| UX-P05 | P2 | WORKFLOW | 组放置改写当前 Spawn，与单人 place 不一致 | `ActorGroupTimelineCommandService.placeGroup` | 组放置到相机 | CODE |
| UX-P06 | P2 | WORKFLOW | 追加后播放头不跟随，当前帧看不到新出场 | `place` 不 `setCurrentTime` | 自动追加后 | CODE |
| UX0-P2-01 | P2 | STATE/UI | LookAt 双存储 | Gizmo session vs track LookAt vs spawn intervals | 创建注视 | CODE |
| UX0-P2-02 | P2 | FUNCTION | Relation MIRROR/PASS_OBJECT 未实现仍可选 | `ActorRelationClip`；`ActorClipPropertyEditSession`；`ActorRelationTimeResolver` | 选类型 | CODE + i18n hint |
| UX0-P2-03 | P2 | WORKFLOW | 动画素材/片段/共享副作用难理解 | AssetPanel + attach + spawn bone | 复用动画 | CODE + C.1 |
| UX0-P2-04 | P2 | UI | Actors 宿主职责过载 + Pose 再嵌库 | `ActorsPanel`；`EditorToolPropertyAdapter` | 日常创作 | CODE |
| UX0-P2-05 | P2 | STATE | 选择多总线 | Hub/PCS/Timeline/SM | 交叉选择 | CODE |
| UX0-P2-06 | P2 | FUNCTION | 「Hand IK」实为握持约束 | `ActorHandGripConstraint`；无 HandIk | 道具交互预期 | CODE |
| UX0-P2-07 | P2→**部分缓解** | WORKFLOW | 直立规则曾分散；现 `upright()` 在 Editing | `ActorPlacementEditing.upright`；组仍旁路 | 放置 | CODE（d141a16） |
| UX0-P3-07 | P3 | UI | 「放置」文案≠添加出场；relocate 无主入口 | ProjectAdapter PLACE 标签 | 日常 | CODE |
| UX0-P3-01 | P3 | UI | Animation 双入口 | `ActorAnimationAssetPanel.renderInTab` + Pose 工具 | 打开动画 | CODE |
| UX0-P3-02 | P3 | UI | 变换三入口 | Gizmo / LiveTransform / Spawn | 改位置 | CODE |
| UX0-P3-03 | P3 | UI | ActorSelectorPanel 死入口 | `ActorsPanel` + Bootstrap | 正常启动 | CODE |
| UX0-P3-04 | P3 | UI | 独立化可发现性弱 | `makeIndependent` | 改共享动画 | CODE |
| UX0-P3-05 | P3 | DIAGNOSTIC | 双诊断面 | Diagnostics Tab vs RuntimeDiagnosticsUI | 查错 | CODE |
| UX0-P3-06 | P3 | UI | 单人 place 已有单测；组放置真机与导出抽检仍缺 | `ActorPlacementEditingTest`；组 MANUAL | CI/真机 | 部分缓解 |
| UX0-P4-01 | P4 | UI | 技术片段名暴露 | EntityClipType 显示名 | 菜单 | CODE |
| UX0-P4-02 | P4 | UI | 参数分组/色块未统一 | 多适配器 | 属性滚动 | 设计缺口 |

**非本轮新发现但冻结相关：** Format v2 资产不入包（C.2）、EXPORT-GAP（G）— 记入保护/后续，不在此擅改。  
**放置直立策略本身：** KEEP（符合创作习惯）；**不**禁止属性面板事后改 Pitch/Roll。

---

## 14. 保留 / 合并 / 移动 / 隐藏 / 删除候选

| 候选 | 建议 | 影响 |
|---|---|---|
| 放置默认直立（yaw-only） | KEEP | f91d0f9 真机通过；属性仍可改 pitch/roll |
| create / place / relocate API | KEEP | UI 露出三操作（UX.1） |
| 自动追加 nextFreeSpawnStart | 待产品确认（A/B/C） | 勿本轮删；须反馈若保留 |
| 组放置 | KEEP；语义对齐或文案 | UX.2/5 |
| 导出跳过 Outline | KEEP | 真机通过 |
| 导出跳过 JointSeam | KEEP（真机接受）+ 回归 | 认知：非纯辅助 |
| 新 PlacementManager | **禁止** | 复用 Editing |
| 三工具 Select/Pose/Path | KEEP | — |
| Animation 双嵌 | MERGE | UX.4 |
| 变换多入口 | MERGE 叙事 + KEEP 场景快捷 | UX.2/3 |
| LookAt 双模型 | MERGE（优先 spawn 区间或 track 单一权威） | UX.5；慎改数据 |
| Relation 未实现项 | HIDE | UX.5 |
| ActorSelectorPanel | REMOVE_UI（后轮） | 无用户影响 |
| EntityTransformClip | REPAIR 或正式废弃迁根关键帧 | UX.5 |
| 诊断 | MOVE 为抽屉 | UX.1 |
| 调试向参数 | ADVANCED | UX.3 |
| 有效能力底层 | 禁止 REMOVE_CODE 本轮 | — |

---

## 15. 功能保护矩阵（摘要）

| 功能 | 当前入口 | 目标入口 | 实现 | 保留 | 调整 | 兼容 | Undo | 导出 | 验收 |
|---|---|---|---|---|---|---|---|---|---|
| 创建放置 | Actors+世界 | 同左 | Placement* | 是 | 文案 | 是 | 是 | 是 | S01 |
| 克隆 | 列表 | 列表+强制引导放置 | ProjectEditing | 是 | 补轨或向导 | 是 | 是 | 是 | S02 |
| 外观/皮肤/模型 | 属性 | Actor 色块 | Appearance/BbModel | 是 | 分组 | 世界资产 | 是 | 是 | S02/S11 |
| Spawn TRS | 多 | Presence 主+Gizmo 快捷 | Spawn/Gizmo | 是 | MERGE 叙事 | 是 | 是 | 是 | S01 |
| 预设/动作 | 多 | Performance | Action/Preset | 是 | 减入口 | 是 | 是 | 是 | S05 |
| 骨骼动画 | Tab+Pose | 素材库+片段「编辑」 | Asset* / Authoring | 是 | MERGE | 是 | 是 | 是 | S06–8 |
| 路径 | 工具+库 | 同 | Path* / Route | 是 | 命名 | 是 | 是 | 是 | S04 |
| 注视 | 多 | Interaction 主+Gizmo | LookAt* | 是 | 单存储叙事 | 是 | 是 | 是 | S10 |
| 道具 | Action/事件 | Interaction | Prop sampler | 是 | 更名非 IK | 是 | 是 | 是 | S09 |
| 关系 | 菜单 | Interaction | Relation* | 是 | 隐藏桩 | 是 | 是 | 部分 | UX.5 |
| 组 | 列表 | Actor 层 | Group* | 是 | — | 是 | 是 | 是 | H |
| 诊断 | Tab | 抽屉 | ProjectDiagnostics | 是 | MOVE | — | — | — | C.1 |
| 导出绑定 | 导出管线 | 同 | ExportSnapshot | 是 | 不本轮改 | — | — | 是 | S12 MANUAL |

---

## 16. 目标 UI 架构

见 `ACTOR_UI_INFORMATION_ARCHITECTURE_PROPOSAL.md`：五层产品分类、单主入口、属性随选中变化、色块分组、时间线用户行标签、素材库与动画编辑分离。

---

## 17. UX.1—UX.R 实施建议

| 阶段 | 焦点 | 输入 | 产出约束 |
|---|---|---|---|
| **UX.1** | 信息架构与选择仲裁文档化/最小接线 | 本报告 + IA 提案 | 仍避免大改视觉；定面板职责与选择矩阵 |
| **UX.2** | 演员管理与场景交互 | 三操作 UI、放置反馈/组语义、克隆引导 | 不改 f91d0f9 通过项；不未经确认砍自动追加 |
| **UX.3** | 时间线命名/属性分组/删重复入口 | MERGE 列表 | 不改 Schema |
| **UX.4** | 动画编辑与素材库 | 单库入口、独立化可见、退出草稿 | 不改混合数学 |
| **UX.5** | 闭环补全 | Transform、LookAt 叙事、Relation 隐藏/实现、道具文案 | 不改 Format v3 |
| **UX.R** | 真机 12 场景验收 | S01–S12 | 通过后再恢复 C.2/D/E；F 可按成果缩减 |

**恢复 C.2 条件：** UX.R 或至少 UX.1+产品确认完成，避免 Format 升级与 UX 重构互相打架。

---

## 18. 真机验证缺口

用户 C.1：6/10 已勾选，4 未确认。  
本轮新增：**全部 S01–S12 体验、选择联动、动画退出草稿、诊断卡顿、点击数** → `MANUAL_REQUIRED`。  
**导出专项（UX0-14）：** f91d0f9 真机已覆盖大部分；保留组放置 + 弯曲肢抽检回归。  
**放置专项（UX0-15）：** 自动追加反馈、组放置语义、unmute 冲突、交界采样 — MANUAL / UX.2。  
禁止用测试代理冒充真机体验。

---

## 19. 冻结模块保护情况

| 冻结项 | 本轮 |
|---|---|
| B / B-R1 生命周期 | 未改 |
| C.1 修复 | 未回滚 |
| 渲染 / Sodium / Iris | 未改 |
| 世界交接 / Journal / Chunk / BE NBT | 未改 |
| 工程事务 / Schema v2 / Archive v2 | 未改 |
| 相机 / 音频 / 容器 / 片段定位 | 未改 |
| 动画混合 / 路径 / IK·注视数学 | 未改 |
| C.2 / Format v3 | **暂停** |
| 大规模 UI / 删生产代码 | **未做** |

放置直立与 Outline/Seam 导出保护属于 **`f91d0f9d` 生产提交**；本轮 UX.0 **只审计、不修改** `src/main/**`。

---

## 20. 测试与构建结果

初版 UX.0 文档轮次：

```
.\gradlew.bat test build --rerun-tasks
```

| 项 | 结果 |
|---|---|
| `src/main/**` UX.0 审计轮次修改 | **0** |
| 结果 | **BUILD SUCCESSFUL**（约 3m 35s） |
| 测试 | **3202** 通过 / **0** 失败 / **3** 跳过 |

本补充轮次（UX0-13/14 文档更新）同样 **零生产代码**；不要求为审计重跑全量除非审查方需要。

---

## 21. 总判（给产品）

演员系统 **不是功能贫乏**，而是：

1. **界面按代码模块生长**（Actors Tab 成杂物间，工具属性再嵌一套）；  
2. **同一用户意图多条技术路径**（注视、动作、变换、动画绑定、**放置直立规则**）；  
3. **关键闭环缺口**（克隆无轨、Transform 无创建、关系桩、资产包外）；  
4. **选择与属性上下文过载**，创作者被迫先学内部名词；  
5. **`f91d0f9d`：** 真机 9/10 阶段性冻结；导出/直立通过项禁回归。  
6. **`e18baa39`/`d141a166`：** API 三分合理；自动追加缺反馈与组语义不一致是 UX.0 核心新债（UX-P01…P06）。

UX.0（含 UX0-13/14/15，基线 `d141a166`）审计完成。  
**停止；等待审查。禁止提前 UX.1 / C.2；禁止本轮再改放置生产代码。**
