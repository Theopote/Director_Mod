# Phase 2.8-UX.5 — Actor Creative Workflow Closure & UI Consolidation

**性质：** CONTROLLED PRODUCT CONSOLIDATION  
**基线：** `c733aa9f23bee8b740d3ad0ac56e439b4681f30b`  
**真机验收：** 未执行（见 `PHASE_2_8_UXR_MANUAL_ACCEPTANCE_PLAN.md`）  
**停止点：** 等待代码审查；不得宣称演员 UX 专项已冻结；未启动 C.2。

---

## 1. 基线

| 项 | 值 |
|---|---|
| Baseline | `c733aa9f`（UX.4 交付） |
| 前置阅读 | UX.0–UX.4 报告、UX.4 审查 UX4-F01–F05 |
| 禁止 | Schema/Archive v2、C.2、动画数学、渲染管线、Runtime 所有权重构 |

---

## 2. UX.4 前置问题处理

| ID | 问题 | 处理 | 结论 |
|---|---|---|---|
| UX4-F01 / PRE-01 | 属性仲裁两套逻辑 | `PropertiesPanel.renderInspector` 改为 `switch (ActorPropertyPanelArbitration.resolvePage())`；仲裁 TOOL 分支与真实面板一致（任意 TOOL 上下文） | **已修复** |
| UX4-F02 / PRE-02 | Make Unique 后旧 asset/context | 成功后 `cancelNumericDraft()` + `treePop`/`return`；`makeIndependent` 已 `invalidateActorEditContext` | **已修复**（真机再验草稿边界） |
| UX4-F03 / PRE-03 | 素材库跳转闭环 | `requestAnimationTab` 同时 `showPanel(ACTORS)`（有 UI facade 时）；应用预设后选中 Spawn；`attach` 聚焦新建 wrapper | **已加强**；关闭面板→打开 **MANUAL_REQUIRED** |
| UX4-F04 / PRE-04 | 测试质量 | 重写 UX4 弱断言；新增 `Phase28UX5ActorWorkflowClosureTest` T01–T18（BEHAVIOR / PARTIAL / MANUAL） | **已修正** |
| UX4-F05 / PRE-05 | 语义分类冗余 | 删除 `ActorClipCreationKind`；`ActorClipCreationSemantics` 仅保留被 authoring 消费的 Kind 助手；矩阵迁至设计文档；未知类型抛错 | **已清理** |

---

## 3. 最终面板职责

见用户审查图与 `ACTOR_FINAL_FUNCTION_ENTRY_MATRIX.md` §Panel final responsibilities。本阶段保留 Dockspace / 场景 / 时间线结构，只整理职责与入口。

---

## 4. 功能入口矩阵

完整表：`docs/design/ACTOR_FINAL_FUNCTION_ENTRY_MATRIX.md`。

摘要：名单管身份；动画标签为唯一完整素材库；姿态工具只跳转；属性面板编辑当前目标；时间线编排演出。

---

## 5. 重复入口清理

| 项 | 结果 |
|---|---|
| 姿态工具完整素材库 | 保持 UX.4 合并；跳转增强为可显示面板 |
| 属性仲裁镜像 | 取消双路径；生产与测试同一 `resolvePage()` |
| LookAt 菜单文案 | 「出场内嵌注视（看向摄像机）」vs 轨级保留 ADVANCED |
| Relation 未实现类型 | 禁用 +「未实现」标签（不删持久化枚举） |

---

## 6. 隐藏及删除清单

| 项 | 动作 | 证据 |
|---|---|---|
| `ActorClipCreationKind.java` | REMOVE_CODE | 零生产引用 |
| `ActorClipCreationSemantics.matrix/Entry` | MOVE → Markdown | `ACTOR_CLIP_CREATION_SEMANTICS_MATRIX.md` |
| Relation MIRROR/PASS_OBJECT | HIDE（禁用） | `ActorBehaviorCapabilities` + adapter 标签 |
| `ActorSelectorPanel` | KEEP fallback | 仅当工程适配器缺失时渲染；未删能力 |

未将「删除 UI」等同于删除底层命令或持久化类型。

---

## 7. 功能保护证据

- Make Unique / attach / applyPreset / place / relocate / track-menu intervals：既有命令路径保留。  
- 共享引用独立化 + Undo：`ActorAnimationAssetEditingTest` + UX5 T02–T04。  
- 骨架不兼容：UX5 T05（牛 + 人形资产）。  
- 非演员轨道：UX5 T17。

---

## 8. S01–S16 创作闭环

代码侧行为证据见 UX5 T01–T18 与既有专项测试。完整真机步骤与判据见 `PHASE_2_8_UXR_MANUAL_ACCEPTANCE_PLAN.md`。  
**不得仅因测试全绿宣称 S01–S16 真机通过。**

| ID | 自动化 | 真机 |
|---|---|---|
| S01 place | UX2/UX5 place | UX.R |
| S04 relocate | UX5 T18 | UX.R |
| S08 apply focus | UX5 T06 | UX.R |
| S09 Make Unique | UX5 T02–T04 | UX.R |
| S11 LookAt spawn | UX5 T12 + i18n | UX.R |
| S13 Undo | UX5 T04 | UX.R |
| S14 save/reopen | PARTIAL T14 | **必做** |
| S16 export | — | **必做** |

---

## 9. 草稿及生命周期

- Make Unique：取消数值草稿并结束本帧绘制；下一帧 `resolve` 新资产。  
- `invalidateActorEditContext` 使旧 `ActorAnimationEditContext.isCurrent()==false`。  
- 工程切换清放置反馈：UX5 T15。  
- 检查清理：UX5 T16。  
- 播放中资产编辑：`requireEditing` 拒绝（UX4 T03 加强）。

---

## 10. 性能检查

| 项 | 结论 |
|---|---|
| 姿态工具每帧完整素材列表 | 仍已去除（UX.4） |
| 重复属性仲裁 | 单一 `resolvePage()` |
| 无新通用框架 | 遵守 |
| 磁盘每帧扫描 | 未引入 |

---

## 11. 修改文件（主要）

- `PropertiesPanel.java` — 消费统一仲裁  
- `ActorPropertyPanelArbitration.java` — 唯一事实来源；TOOL 对齐  
- `ActorBonePropertiesPanel.java` — Make Unique 后刷新  
- `ActorsPanel.java` — showPanel + 请求标志 API  
- `ActorAnimationAssetEditing.java` — attach 聚焦  
- `ActorAnimationAssetPanel.java` — applyPreset 后选中 Spawn  
- `ActorClipCreationSemantics.java` — 精简；删除 Kind 枚举文件  
- `ActorTrackClipAuthoringService.java` — 消费 SPAWN_OWNED 语义  
- `TimelineContextMenuFactory.java` — LookAt 文案键  
- `ActorRelationClipPropertyAdapter.java` — 未实现标签  
- `NumericFieldReset.java` — 默认值短路径避免无意义 ImGui  
- `Phase28UX4ActorAnimationAssetTest.java` — 行为化弱测  
- `Phase28UX5ActorWorkflowClosureTest.java` — T01–T18  
- `zh_cn.json` / `en_us.json`  
- 设计/审查文档（本文件、入口矩阵、UX.R 计划、语义矩阵）

---

## 12. 自动化测试及真实覆盖

专项：

- `Phase28UX5ActorWorkflowClosureTest`（T01–T18）  
- `Phase28UX4ActorAnimationAssetTest`（修正后的行为/契约）  
- 复用：`ActorAnimationAssetEditingTest`、`ActorAnimationAuthoringServiceTest` 等

分类原则：禁止方法存在性冒充事务；区分 BEHAVIOR_VERIFIED / PARTIAL_CONTRACT / MANUAL_REQUIRED。

### 构建

```
.\gradlew.bat test build --rerun-tasks
BUILD SUCCESSFUL
tests = 3361
failures = 0
errors = 0
skipped = 3
```

---

## 13. 冻结边界

未修改：Timeline Schema v2、Archive Format v2、World Journal、Chunk barrier、BlockEntity NBT、COMMITTED、Actor Runtime 所有权、Sodium/Iris、容器、相机/音频核心、插值/混合/IK/LookAt/路径数学、导出快照。未进入 C.2。

---

## 14. 未解决问题

| 项 | 说明 |
|---|---|
| ImGui 真机手势 | 右键重置完整事务、素材库关闭→打开、草稿在跳转中的观感 | UX.R |
| 存档/导出 | T14 仅内存契约 | UX.R S14/S16 |
| ActorSelectorPanel 主路径 | 仍为 fallback；非本轮删除 | 后续若适配器永远存在可 REMOVE_UI |
| 双诊断面 | KEEP；未强行合并 | 后续 MOVE |
| 轨级 LookAt 主入口 | ADVANCED；未删持久化 | 产品确认后可 HIDE |

---

## 15. UX.R 真机验收计划

见 `docs/reviews/PHASE_2_8_UXR_MANUAL_ACCEPTANCE_PLAN.md`。

**完成后立即停止。等待审查。不得自行冻结演员 UX 专项。**
