# Phase 2.8-D.3.1 — Actor LookAt & Gaze Coordination

**Baseline:** `49b591fb30656faeef1c0d9dfacf8e5792042050`  
**Scope:** D.3.1-PRE + D.3.1-A–F；**未进入 D.3.2**。

---

## 1. D.3.1-PRE 关闭情况

| ID | 问题 | 结论 |
|---|---|---|
| D2-F01 | 分类按钮 `sameLine` 横向溢出；空「姿态」分类 | **关闭** — `renderCategoryFilter` 按可用宽度换行，仅显示有兼容 Spawn 动作的分类 |
| D2-F02 | Capability 与生产行为不一致（graze/roar 拓扑等） | **关闭** — quadruped → `QuadrupedRig`；默认部位对齐 `select()` / 骨骼集；清单仍只读，不接管选择器 |
| D2-F03 | 握持 i18n / 单侧归因 | **登记 D.3.2** — 本轮不改 IK |
| D2-F04 | 宽松 OR 断言 | **关闭** — Wave 必须改手臂；Run 必须 `followsDistance` 且相位随路径变化 |

---

## 2. 现有注视系统调用链（D.3.1-A）

```
TimelineModel.currentTime
  → EntityClipSampler.sample
      → ActorTrack.findLookAtClipAt
           (track-level EntityLookAtClip ∪ Spawn.lookTargets)
      → EntitySample.lookAt* + gazeSettings
  → ActorRuntimeController (per track)
      → resolveGaze: ActorLookAtTargetResolver.resolveClient
      → updateGaze / applyLookAt
           → ActorGazeFrame.capture(pre-gaze pose)
           → ActorWorldPoseEvaluator.evaluate
                → ActorGazeConstraint.applyBody (optional)
                → ActorGazeConstraint.apply (head)
           → poseFeedback.withGaze(...)
      → syncVisualsAfterGaze (props / grip after gaze)
```

**入口（非重复权威，优先级 last-wins / strength）：**

| 入口 | 说明 |
|---|---|
| 独立 `EntityLookAtClip` | Actor 轨道上的 LookAt 片段 |
| Spawn 内嵌 `lookTargets` | 从属于出场片段的 interval |
| 属性卡 `EntityLookAtClipPropertyAdapter` | 编辑上述片段 |
| 世界拾取 / Gizmo | `ActorLookAtEditSession`、`ActorLookAtGizmoController` |

**目标类型（代码已实现）：**

| 模式 | 行为 |
|---|---|
| `WORLD_POINT` | 固定世界坐标 |
| `ENTITY_UUID` | **稳定 ActorId**（字段名遗留）；自指 → null |
| `CAMERA` | 演出摄像机样本，否则客户端相机 |

**缺失 / 字段现状：**

- LookAt **无独立淡入淡出字段**；仅有 `strength`（片段边缘平滑需作者手动或后续扩展）→ 报告为 PARTIAL
- `bodyShare==0` 默认关闭身体辅助；UI 现提供「允许身体辅助转向」开关
- 路径朝向 / Relation 根变换仍由既有 RootControl 管线决定；注视不写世界位置

---

## 3. 控制权关系（修改前后）

| 通道 | 修改前 | 修改后 |
|---|---|---|
| 世界位置 | Route / Transform / Relation / Spawn | **不变** |
| 腿部步态 | 混合引擎 | **不变**；注视不写腿 |
| 手臂预设 | Wave 等 OVERRIDE | **不变**；注视不写臂 |
| 头部 | LookAt 覆盖旋转 | **不变**；强度混合 |
| 身体辅助 | `slerp → pure Y`（会清 Pitch/Roll） | **`rotateLocalY` 增量**（ACT-A-05 回归） |
| 相互注视 | 预览眼位可能含对方注视 | **眼位取自 pre-gaze pose**（既有设计，测试锁定） |

---

## 4. 目标生命周期

| 情况 | 行为 |
|---|---|
| 目标移动 | 每帧按 ActorId 解析当前眼位 |
| 未出场 / 不可见 / 删除 | `resolve` → null；不朝向原点；保留片段上的 ActorId |
| 轨道静音 | Runtime 跳过 gaze |
| 自指 | null |
| 工程切换 | 控制器 unbind 清理；不跨工程缓存目标 |
| 相互注视 | 各自用对方 pre-gaze 眼位，无递归求值 |

---

## 5. UI 修改前后

| 项 | 之前 | 之后 |
|---|---|---|
| 普通区 | 目标 + 强度 + 全部角度限制平铺 | 目标、强度、**身体辅助开关** |
| 高级区 | — | 角度限制（yaw/pitch/bodyShare）折叠 |
| 演员目标 | 常显示 UUID | **显示名称**；缺失目标橙色提示；UUID 进高级 |
| 独立窗口 | 无 | **仍无** |

---

## 6. 自动化测试

套件：`Phase28D31ActorLookAtTest` + `ActorGazeConstraintTest` 增补 + D.2 断言收紧

| ID | 内容 | 等级 |
|---|---|---|
| T01 | 世界点改变头部 | BEHAVIOR |
| T02 | 演员目标稳定 ID | BEHAVIOR |
| T03/T04 | 缺失/自指安全回退 | BEHAVIOR |
| T06/T07 | 相互注视无递归 | BEHAVIOR |
| T08/T09 | 路径+注视：位置与腿不变 | BEHAVIOR |
| T10 | Wave+注视：手臂不变 | BEHAVIOR |
| T12 | 身体辅助保留 Pitch/Roll | BEHAVIOR |
| T13 | 零权重保持姿态 | BEHAVIOR |
| T15/T16 | ±180 / 重合数值稳定 | BEHAVIOR |
| T18/T19 | Seek 确定性 | BEHAVIOR |
| T20 | 保存重开 | BEHAVIOR |
| T22 | 诊断不改姿态 | BEHAVIOR |
| T05/T11/T14/T17/T21/T23/T24 | 静音删除 Undo、头部动画混合、淡入、裁剪、工程切换、UI 反馈隔离 | PARTIAL / MANUAL_REQUIRED / 既有会话测试 |
| PRE Wave/Run | 手臂差分；距离时钟相位 | BEHAVIOR |

---

## 7. 性能（JVM）

范围：**无渲染、无实体同步**；同一样本重复求值。

| 场景 | 实测 |
|---|---|
| gazeEvaluate 1 / 20 / 50 | **0.037 / 0.773 / 1.714 ms** |
| mutual-style 50 gazes（预计算眼位） | **1.029 ms** |

注视目标按 ActorId 查 preview / registry，不为每个演员重求所有其他演员姿态。

---

## 8. 真机验收清单

1. 看向世界坐标：头转向目标  
2. 看向另一演员：跟随移动  
3. 看向摄像机：随镜头  
4. 边走边看：路径与步态保留  
5. 双方对视：无抖动 / 无递归卡顿  
6. 身体辅助开：躯干微转且不丢俯仰  
7. 目标删除：头回退，不看原点  
8. 零强度：与无注视一致  
9. 保存重开：目标与参数保留  
10. Sodium+Iris 预览与导出一致  

---

## 9. 构建结果

执行：`.\gradlew.bat test build --rerun-tasks` → **BUILD SUCCESSFUL**（约 4m 17s）。

| 项 | 值 |
|---|---|
| 基线 | 3690 tests / 3687 pass / 3 skip |
| 本轮 | **3705** tests，**0** failures，**0** errors，**3** skipped |
| 增量 | +15 |
| 基线 HEAD | `49b591fb30656faeef1c0d9dfacf8e5792042050` |
| 交付状态 | 工作区已完成；**待审查后按需分提交** |

---

## 10. 冻结边界

保持 D.1 混合引擎、D.2 分类、路径/步态、道具 IK、C.2、Schema v2 等。  
**未做：** 新状态机、Actor Studio、新多人关系、重写 IK、D.3.2 道具专项。
