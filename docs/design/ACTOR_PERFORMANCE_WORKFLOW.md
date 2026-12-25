# Actor Performance Workflow

**Phase**: 2.8-D.0  
**HEAD**: `109a5177b56e97d2636617432632b0d3a85f4ec4`  
**原则**: 保留完整功能，减少重复入口，隐藏不成熟能力，简化常用操作。不重做 Dockspace。

---

## 1. 五层创作能力 ↔ 现有对象

| 层 | 用户意图 | 现有对象（勿新建五套面板） |
|---|---|---|
| 01 基础运动 | 出场、退场、TRS、路径 | Spawn / Despawn / Gizmo / `ActorRouteClip` |
| 02 身体动作 | 站走跑跳挥手、骨骼动画 | ActionClip / 预设 / AnimationAsset / 步态 |
| 03 局部动作 | 头、臂、上身、叠加 | Scope / bone mask / ADDITIVE / 副预设 |
| 04 对象交互 | 道具、注视、关系、握持 | Prop 事件 / LookAt / RelationClip |
| 05 集体演出 | 编队、延迟、同步 | `ActorGroup*` 命令 |

---

## 2. 推荐单演员演出路径（点击预算）

目标：第 5 秒路径行走 + 挥手 + 注视 + 道具（图示 4.2）≈ **≤12 次有意义点击**（不含精修）。

| 步 | 操作 | 入口 | 状态 |
|---|---|---|---|
| 1 | 创建并放置演员 | Actors → 创建 → 世界放置 | KEEP |
| 2 | 画 / 附着路径 | Path 工具 / 库 | KEEP（E） |
| 3 | 选 LOCOMOTION 或依赖自动步态 | Spawn 预设 / 仅路径 | KEEP |
| 4 | 副预设 Wave + UPPER | Spawn 预设「第二动作」 | KEEP（降级语义已稳） |
| 5 | 加注视区间 | 轨道 Performance / Look gizmo | PARTIAL（双存储） |
| 6 | 挂道具 | 动画事件或 Entity Action | PARTIAL（可发现性弱） |

**痛点**：步骤 5–6 入口不在同一「演出」心智；Dope 无事件泳道（审查挂账 D-06）。

---

## 3. 入口收敛建议（D.2 / D.3，本轮不改代码）

| 问题 | 证据 | 建议 |
|---|---|---|
| 主动作 / 副动作 / 手工层难区分 | 层条 + 多面板 | KEEP 层条；D.2 统一文案「下层预设 / 上层手工」 |
| 预设选择器仍为 beginCombo | `ActorSpawnPresetPropertyUI` | D.2：Purpose 分组 popup（审查 D-02） |
| LookAt 双存储 | Spawn lookTargets vs track clip | D.3：创作默认只暴露 Spawn 内嵌 |
| 道具无单一入口 | 事件面板 + EntityAction | D.3：Spawn「道具」分区 |
| MIRROR / PASS_OBJECT 在枚举中 | `ActorRelationClip.RelationType` | **隐藏**未实现项（`supportsRelation` 已拒） |
| PoseClip 肢角 LEGACY | `ActorPoseClip` + gizmo 仍可新建 | D.1：只读兼容 + 烘焙（审查 C-01） |
| 无 ACTOR_STUDIO PanelId | `PanelId.ACTORS` 多 Tab | D.2 可选；非阻塞 |

---

## 4. 实时预览契约（已实现 — KEEP）

| 检查项 | 结果 | 证据 |
|---|---|---|
| 拖动写临时可见值 | 是 | `publishLive` |
| ESC / cancel 恢复 | 是 | `cancel` → `writeState(before)` |
| 连续拖动一条 Undo | 是 | `manyLivePublishesCommitAsOneUndo` |
| 工程切换失效 | 是 | `contextRevision` / `isCurrent` |
| 污染采样 revision | 拖动中会 `samplingChanged`；提交一条历史 | 可接受；勿在 D.0 重构 |

---

## 5. 综合场景 S01–S06

| ID | 场景 | 当前能否完成 | 步骤摘要 | 主要缺口 |
|---|---|---|---|---|
| S01 | 路径行走 + 挥手 | **是**（自动化 PARTIAL；真机 MANUAL_REQUIRED） | 放置→路径→Walk/自动步态→Wave UPPER | 无 |
| S02 | 行走 + 注视摄像机 + 道具 | **基本可以** | S01 + LookAt CAMERA + ATTACH_PROP | 道具入口；头/注视优先级 |
| S03 | 两演员面对面不同动作 | **是** | 两轨 + FACE_TO_FACE 关系 + 各预设 | MIRROR 不可用（正确隐藏） |
| S04 | 站→走→跑→停 | **部分** | ActionClip 或速度自动切换 | 无内置 `run` 资产名；靠 RUN 语义/速度阈值 |
| S05 | 编队出场 + 顺序延迟 + 同步动作 | **是**（7de5bab 后） | 组放置→延迟→组动作/预设 | 成员偏离组定义无提示 |
| S06 | 非人形自定义模型骨骼动画 + 存档导出 | **是**（C.2 真机 + b46ac17/7035571） | 导入 bbmodel→绑 CUSTOM→关键帧→保存导出 | 外链未嵌入贴图导入失败 |

证据等级：自动化 = BEHAVIOR/CONTRACT；真机组合帧 = MANUAL_REQUIRED（D.R）。

---

## 6. D.1–D.R 路线调整（审查后）

| 阶段 | 调整后焦点 |
|---|---|
| **D.1** | 求值可观测性 + PoseClip LEGACY 收敛；**不**重写 Evaluator |
| **D.2** | 预设选择器 / 层语义文案 / 内置 run·sit（可选）/ 冲突提示 |
| **D.3** | LookAt 入口统一、注视 vs 头键优先级、道具入口、事件防 Seek 重复 |
| **D.4** | 组成员偏离、批量预设 UX；关系仅扩展已支持类型 |
| **D.R** | S01–S06 真机 + 导出；图示 4.2 为必过 |

已成熟 **KEEP**：路径+步态（E）、资产快照（C.2）、预设冲突降级、关系四类型、组事务（7de5bab）、实时预览 Undo。
