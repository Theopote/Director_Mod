# Phase 2.8-D.4 — Multi-Actor Coordination & Relationship Closure

**Baseline:** `93d5901dc7b05b0a5baf2db81a2109260d077c5e`  
**Scope:** D.4-PRE（D.3.2 遗留）+ D.4-A–F；**未进入 D.R / F**。  
演员动作系统最后一个主要功能专项。

---

## 1. D.4-PRE 遗留问题

| ID | 问题 | 结论 |
|---|---|---|
| PRE-01 | 多 Spawn 道具所有权 | **修复** — `ActorPropTimelineSampler` 按当前 Spawn 出场窗过滤事件；离场 / 间隙 held 为空；第二次出场不继承第一次 ATTACH；静音他轨不影响本轨 |
| PRE-02 | Seek→Play 仅测 collect | **补测** — `EntityClipSampler.samplePlayback` + `PlaybackWindow`；跨窗不重复；Seek 后重播一次；多演员事件 id 隔离 |
| PRE-03 | 握持允许求解失败通过 | **收紧** — 可达目标必须 `applied`；手误差下降；头/腿不变；`already_satisfied` 阈值随演员缩放 |
| PRE-04 | LookAt↔Camera 依赖 | **登记 KEEP** — CAMERA 仍仅 `sampleSnapshot`；相互注视≠根循环（既有）；Camera Follow↔LookAt 循环求值 **不重写摄像机**，真机/G 阶段继续观察 |
| PRE-05 | 证据等级虚高 | **已修正** — 更新 D.3.2 报告等级表 |

### 道具所有权语义（明确）

1. **出场窗作用域：** 独立道具事件与动画内嵌道具事件，仅在其开始时间所属的 **当前 Spawn** `[start,end]` 内参与 Replay。  
2. **离场：** `!present` → held / flights 为空（无可视残留）。  
3. **跨出场：** 第二次 Spawn **不会**自动继承第一次的 ATTACH；需在该出场内再次放置道具事件。  
4. **多轨：** 采样按 `ActorTrack` 隔离；静音一轨不清理另一有效轨的道具。

---

## 2. 关系能力清单（D.4-A）

| 类型 | 状态 | 行为 |
|---|---|---|
| `FACE_TO_FACE` | **COMPLETE** | 相对目标定位 + 朝向；可选 maintainLookAt |
| `FOLLOW` | **COMPLETE** | 目标身后；根朝向对齐目标 yaw |
| `RELATIVE_POSITION` | **COMPLETE** | 世界角偏移；体朝向跟目标；不强制 LookAt |
| `CIRCLE_AROUND` | **COMPLETE** | 角速度 × localTime；确定性重算 |
| `MIRROR` | **UNSUPPORTED** | UI 禁用；求值回退 + 诊断 |
| `PASS_OBJECT` | **UNSUPPORTED** | UI 禁用；求值回退 + 诊断 |

**群组：** `ActorGroup` + `ActorGroupTimelineCommandService` + `ActorGroupEditCommand` → **KEEP / COMPLETE**（原子 Undo、预检跳过、错峰、编队偏移）。不新建第二套身份。

---

## 3. 实际求值调用链

```
TimelineModel.currentTime
  → 各 ActorTrack EntityClipSampler.sampleSnapshot（基础姿态 / 路径 / 动作）
  → ActorRelationTimeResolver.resolveInto（显式 time + 样本源，无 preview 实体）
        → 目标样本递归（visiting 集防循环，>128 层回退）
        → 写 position / rootControl=RELATION / 可选 lookAt WORLD_POINT
  → ActorRuntimeController
        → LookAt（resolveClient；CAMERA=演出摄像机样本）
        → Grip / Props（syncVisualsAfterGaze）
  → 预览 / 导出
```

**原则：** 先基础状态，再关系约束；**不读上一帧**解循环。

---

## 4. 依赖与循环规则（D.4-B）

| 情况 | 行为 |
|---|---|
| 合法多层跟随 A→B→C | 按链解析位置 |
| 根变换双向 / 三环 | 检测 Cycle → 保留自身轨道位置 + 诊断 |
| 相互注视（姿态） | **允许**；不视为根循环 |
| 目标缺失 / 未激活 / 静音不可见 | 回退自身位置 |
| 自引用 | 编辑校验拒绝；运行时 Cycle/无效 |
| 轨道顺序变化 | 样本按 ActorId 解析，与注册顺序无关 |
| 乱序 Seek | 关系按显式 time 重算 |

根变换归因：`RootControl.RELATION`（既有 D.1）。

---

## 5. 群组事务语义（D.4-C）

- 批量出场 / 动作 / 路径 / 放置：`ActorGroupEditCommand.execute` **单次** Undo 条目。  
- 预检：`Preview` 列出 eligible / skipped（锁定、静音、冲突、缺失）；**不静默部分成功**。  
- 群组仅是编辑组织能力，不改变运行时身份。

既有测试：`ActorGroupTransactionsTest`、`ActorGroupTimelineCommandServiceTest`（T15–T18 级覆盖）。

---

## 6. UI 修改前后（D.4-E）

| 项 | 之前 | 之后 |
|---|---|---|
| 关系时间/时长标签 | 硬编码中文 | **i18n** Common.TIME_RANGE / DURATION |
| 缺失目标 | 硬编码灰字 | **橙色 i18n** `relation.target_missing` |
| 关系类型 | 未实现项已禁用 | **KEEP** |
| 目标显示 | 演员名称优先 | **KEEP** |
| 独立关系编辑器 | 无 | **仍无** |

---

## 7. 四个综合演出场景（D.4-D）

| 场景 | 验证方式 | 等级 |
|---|---|---|
| A 共同移动（路径 + FOLLOW） | 关系求值 + 既有路径/步态套件 | BEHAVIOR / 既有 |
| B 交流（FACE_TO_FACE + maintainLookAt + 预设） | T10 + D.2/D.3.1 | BEHAVIOR |
| C 施工（多演员道具 + 声音） | PRE-01/02 + T22 | BEHAVIOR |
| D 群组与单独编辑 | 既有 Group Undo 测试 | BEHAVIOR |

未新增专用场景求值器。

---

## 8. 自动化测试证据

套件：`Phase28D4MultiActorCoordinationTest` + 既有 Relation/Group/EventSeek 套件。

| ID | 内容 | 等级 |
|---|---|---|
| PRE-01 | Spawn 间隙空；二出场不泄漏；静音他轨 | BEHAVIOR |
| PRE-02 | samplePlayback Seek/续播；多演员 id 隔离 | BEHAVIOR |
| PRE-03 | 可达握持收敛；缩放阈值有限 | BEHAVIOR |
| PRE-04 | 根循环回退；CAMERA null | BEHAVIOR / CONTRACT |
| T01/T02 | FOLLOW / RELATIVE_POSITION | BEHAVIOR |
| T03/T04/T06 | 缺失/未激活/自指回退 | BEHAVIOR |
| T07–T09 | 双环回退；合法链 | BEHAVIOR |
| T10 | 相互注视≠根循环 | BEHAVIOR |
| T11/T12 | 乱序 Seek 位置一致 | BEHAVIOR |
| T13 | rootControl=RELATION | BEHAVIOR |
| T19 | 关系 DTO 往返 | **PARTIAL**（非 Undo） |
| T15–T18 群组 | 既有 Group 事务测试 | BEHAVIOR |
| T21 | 多演员声音 occurrence 隔离 | BEHAVIOR |
| T22 | 多演员道具隔离 | BEHAVIOR |
| T23 | CAMERA 无样本 null | BEHAVIOR |
| T24 | 诊断不改位置 | BEHAVIOR |
| T05/T14/T20/T25 | 删除 Undo、步态协调、工程切换、导出快照 | PARTIAL / MANUAL_REQUIRED / 既有 |

禁止：恒真断言；collect 冒充分发；DTO 冒充 Undo。

---

## 9. 性能

**独立演员对象**上的关系求值（非单样本重复）：

| 场景 | 实测 |
|---|---|
| relationResolve 1 / 20 / 50 **独立演员** | **0.141 / 0.048 / 0.176 ms**（含 JIT；非单样本重复冒充多演员） |

无本轮性能重构；复杂 O(N²) 仍登记 **G 阶段**。

---

## 10. 真机验收清单

1. A 路径行走，B FOLLOW 相对位置与步态正常  
2. FACE_TO_FACE 交流 + Wave；无抖动  
3. 多演员持道具出场/离场无残留；二出场需重新 ATTACH  
4. Seek→Play 声音不重复；暂停恢复符合既有规则  
5. 群组移动单次 Undo；锁定成员预检提示  
6. 演员看向演出摄像机；无镜头时不跟编辑视角  
7. Camera Follow + LookAt 组合无卡死（观察）  
8. 保存重开关系与群组；工程切换无旧目标  
9. Sodium+Iris 预览与导出一致  

---

## 11. 尚未支持

- `MIRROR` / `PASS_OBJECT`（明确禁用）  
- 复杂多人道具交接  
- 行为树 / AI / 物理 / 自动寻路  
- LookAt↔Camera Follow 循环求值的专项硬化（不改摄像机核心）  

---

## 12. 构建结果

执行：`.\gradlew.bat test build --rerun-tasks` → **BUILD SUCCESSFUL**（约 4m 12s）。

| 项 | 值 |
|---|---|
| 基线 | 3723 tests / 3720 pass / 3 skip |
| 本轮 | **3740** tests，**0** failures，**0** errors，**3** skipped（约 **3737** pass） |
| 增量 | +17 |
| 基线 HEAD | `93d5901dc7b05b0a5baf2db81a2109260d077c5e` |
| 交付状态 | 工作区完成；**待审查后按需分提交** |

---

## 13. 冻结边界

**保持：** 工程事务、C.2、E 路径、步态、D.1–D.3.2、容器/自定义模型、摄像机/音频核心、Sodium/Iris、FFmpeg、Schema、Archive v2。

**禁止已遵守：** 无行为树/AI/物理/重写 IK/寻路/道具交接/重写求值架构/新 Dockspace/**未进入 D.R 或 F**。
