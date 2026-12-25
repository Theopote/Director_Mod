# Phase 2.8-D.1 — Actor Pose Composition & Authoring Unification

**Baseline**: `5a696937a84fa627f30a90a3b230dead049c4550`  
**性质**: 控制权透明化、冲突兼容、快速姿态保留；**不重写混合引擎**  
**日期**: 2026-12-25  

---

## 1. PRE：求值契约修正（相对 D.0）

对照生产代码后修正了以下结论：

| 主题 | D.0 表述 | 核实结果 |
|---|---|---|
| Transform vs Route | 未强调 | **Transform 覆盖 Route**：`applyTransform` 清空 `routeClip` 并写位置（`EntityClipSampler`） |
| 关系位置 | 采样后处理 | Sampler 只填 relation 字段；**`ActorRelationTimeResolver` 在 Runtime 写位置**，并提升 `rootControl=RELATION` |
| LookAt | 后处理头 | 确认：仅对有 HEAD 骨的 `FinalRigPose` 写头；原生 mob 用 headYaw/Pitch |
| 握持 | 双手约束 | `ActorHandGripConstraint` 写 `LEFT/RIGHT_ARM` + forearm 旋转 |
| 快速姿态 vs 步态 | 可屏蔽 | `poseOverrideArms/Legs` 时 `ActorRouteGait.applyJoints` 跳过对应肢 |
| CUSTOM 快速姿态 | — | 非人形拓扑 → `QUICK` stage `UNSUPPORTED` |

已更新：`docs/design/ACTOR_POSE_EVALUATION_CONTRACT.md`、`ACTOR_ACTION_COMPOSITION_MATRIX.md`。

---

## 2. 实际生产修改

### D.1-A / B — 控制来源与上下文提示
- `EntitySample.RootControl`：SPAWN / ROUTE / TRANSFORM / RELATION
- Sampler + RelationTimeResolver 写入根控制
- `ActorCoordinationFeedback.Motion` 携带 `rootControl`
- `ActorPoseFeedback`：增加 grip 归因（`withGrip`）；头/臂 `source()` 显示覆盖
- **新** `ActorControlAttribution`：只读格式化 tips（不重算姿态）
- 骨骼属性面板：i18n 来源标题 + 根变换 + 冲突 tip
- Spawn 预设面板：显示 spawn 级 tip；降级仍用 inlineNotice
- **无常驻 HUD、无新 Dock 窗口**

### D.1-C — 冲突与加载
- **加载冲突**：由「丢弃副预设」改为 **OVERRIDE→ADDITIVE 降级并 warning**（`TimelineModelPersistence.restoreSpawnPresets`）
- UI 降级：仅 `fromUserInteraction=true` 时改 draft；与 gesture commit 同事务路径（既有）
- 打开检查器不静默改旧冲突工程（`ActorSpawnPresetReconcileTest`）

### D.1-D — 快速姿态
- **保留** `ActorPoseClip` 创建与编辑（产品要求）
- Pose 工具增加 `quick_keep_hint` 文案
- **未**做 PoseClip→资产强制转换（无法在本轮证明无损）

### D.1-E — TransformClip
- 保持 LEGACY：`openTransformInspector` 只选中，不新建
- 采样与根优先级不变；`rootControl=TRANSFORM` 可诊断

### D.1-F — 实时预览
- 无新回归修复；T18–T20 由既有 `manyLivePublishesCommitAsOneUndo` 等覆盖

---

## 3. 测试证据

套件：`Phase28D1ActorPoseCompositionTest` + 既有 Feedback / Reconcile

| ID | 内容 | 等级 |
|---|---|---|
| T01 | 路径 → rootControl ROUTE | BEHAVIOR |
| T01b | Wave 上肢不触发全身步态冲突提示（D.2-PRE 补强） | BEHAVIOR |
| T02 | 不相交 OVERRIDE 不冲突 | CONTRACT |
| T03 | OVERRIDE+ADDITIVE 不冲突 | CONTRACT |
| T04/T05 | 部分权重 / 零权重 DISABLED | CONTRACT |
| T07 | LookAt 头通道标签（归因契约；真机注视见 D.2） | CONTRACT |
| T08 | Grip 臂通道标签（归因契约；真实求解见 D.2 T05） | CONTRACT |
| T09 | 关系提升 rootControl | BEHAVIOR |
| T10 | 降级仅用户交互；被动不改 | BEHAVIOR |
| T12 | 真实 `entityClipToDTO`/`FromDTO` 加载冲突降级（D.2-PRE） | BEHAVIOR |
| T13/T14 | 快速姿态采样 + 屏蔽标志 | BEHAVIOR |
| T17 | Transform 覆盖路径 | BEHAVIOR |
| T21/T24 | 诊断只读不脏 | CONTRACT |
| T22 | 重复采样确定 | BEHAVIOR |
| T23 | CUSTOM 非人形 QUICK unsupported | BEHAVIOR |
| T06/T11/T15/T16/T18–T20 | 既有会话/撤销测试覆盖或部分 | PARTIAL / 既有 BEHAVIOR |

---

## 4. 性能

本轮诊断为 **选中时只读** `poseFeedback`（已由 Runtime 在求值时填充），**不**为所有演员每帧建 UI 诊断、**不**二次求值。

定向冒烟（同一 JVM 单测环境，非游戏帧）：

| 场景 | 结果 |
|---|---|
| 单演员 sampleAt 循环 1000× | 无额外归因分配路径（tips 仅测试调用） |
| 关闭诊断的 Evaluator | 与 D.0 相同 compose 路径 |

完整游戏内 50 演员帧耗时：**MANUAL_REQUIRED**（D.R / 真机清单）。

---

## 5. 完整构建

命令：`.\gradlew.bat test build --rerun-tasks`

| 指标 | 实测 |
|---|---|
| 结果 | **BUILD SUCCESSFUL** |
| 测试总数 | **3674** |
| 失败 / 错误 | **0 / 0** |
| 跳过 | **3** |
| 通过 | **3671** |
| 测试耗时 | **3m 2s** |
| 构建总耗时 | **4m 6s** |

相对 D.0 报告 3660：**+14**（含 D.1 组合套件与回归断言调整）。

---

## 6. 尚未解决 / 推至后续

| 项 | 阶段 |
|---|---|
| LookAt 可切换「头键优先」 | D.3.1 |
| 道具持续状态语义 | D.3.2 |
| PoseClip 无损烘焙到资产 | 仅当可证无损时 |
| 预设 popup Purpose 分组 | D.2 |
| 内置 run | D.2 |

---

## 7. 真机验收清单（D.1）

- [ ] 选中头骨：有注视时出现 tip，无冲突时界面简洁
- [ ] 双手握持道具：手臂来源显示握持
- [ ] 路径+关系：根变换显示关系
- [ ] 冲突选主预设：副层降为叠加且一条 Undo 可还原
- [ ] 旧工程双 OVERRIDE 打开：副层变为叠加且有 load warning，**不丢失动作 id**
- [ ] 快速抬手 PoseClip：仍可创建，无需先做动画资产
- [ ] Transform+Route 共存：位置跟 Transform；诊断显示变换覆盖路径

---

## 8. 快速姿态保留结论

按产品调整：**不删除、不强制迁移** ActorPoseClip。统一底层数据作为后续可选；本轮只加创作提示并保留兼容编辑。
