# Actor Pose Evaluation Contract

**Phase**: 2.8-D.1（相对 D.0 已按生产代码修正）  
**HEAD**: 见 `PHASE_2_8_D1_ACTOR_POSE_COMPOSITION_REPORT.md`  
**性质**: 源码求证的**当前实际**求值顺序（非目标重写规格）

---

## 1. 端到端流水线

| 阶段 | 生产入口 | 输出 |
|---|---|---|
| ① 时间输入 | `ActorRuntimeController.ActorBinding.update(time, windows)` | 当前导演时间 |
| ② Clip 采样 | `EntityClipSampler.sample`（经 `sampleCache`） | `EntitySample` + `rootControl`（SPAWN→ROUTE→**TRANSFORM 覆盖路径**） |
| ③ 激活 / 退场 | `handleSpawnLifecycle` | PreviewEntity 生成或移除 |
| ④ 贴地路径 | `applyGroundRoute` | 可能修正 `sample.position` / 速度 |
| ⑤ 关系约束 | `ActorRelationTimeResolver.resolveInto` | 覆盖位置 / 朝向；`rootControl=RELATION` |
| ⑥ 应用到实体 | `applySample` → 根 TRS、可见性、State | 世界根变换 |
| ⑦ 骨架合成 | `applyRigProfile` → `ActorPoseEvaluator.evaluate` | `FinalRigPose` |
| ⑧ 注视 | `resolveGaze` / `updateGaze` → `applyLookAt` | 头 / 眼朝向（后处理） |
| ⑨ 视觉同步 | `syncVisualsAfterGaze` | 自定义模型 + 道具 + 双手握持约束 |

采样声明：`applyRigProfile` 注释明确「Sampling is a pure function of the timeline phase, including paused/rewound frames.」

---

## 2. `EntitySample` 填充要点（采样器）

来源：`EntityClipSampler`

1. **存在性**：仅 Spawn / Despawn 决定 `active`；动作 / 路径不能单独重生。
2. **根变换**：Transform / Spawn 位置；路由 `ActorRouteClip` 可覆盖位置、速度、`routeLocalTime`。
3. **语义动作**：`ActorActionClip` → `action` / intensity / `actionExplicit`；否则 `resolveAutoAction`（路径速度驱动 IDLE/WALK/RUN）。
4. **预设层**：Spawn `preset` → `presetAnimation`（可 `animationIsPreset`）；`secondaryPreset` → `secondaryPresetAnimation`。
5. **手工骨骼层**：Spawn `boneAnimationId` / 独立 `EntityAnimationClip` → `animationId` + blend。
6. **快速姿态**：`ActorPoseClip` 肢角覆盖标志与角度。
7. **注视**：Spawn `lookTargets` 或轨道 LookAt → `lookAt*` 字段。
8. **关系**：活动 `ActorRelationClip` → `relation*` 字段（运行时再解算）。
9. **事件**：动画事件 / EntityAction 进入 `actionEvents`（按窗口触发，非每帧姿态）。

---

## 3. `ActorPoseEvaluator.evaluate` 层序（PLAYER / 现代骨架）

源码：`ActorPoseEvaluator.evaluate(..., preset, secondary, manual, bendMode)`

| 序 | 阶段 | 类 / 方法 | 说明 |
|---|---|---|---|
| A | 基座 | `LegacyMobPoseAdapter.convert(base)` | 自 `ActorRouteGait.sample` + `settle` |
| B | 关节步态 | `ActorRouteGait.applyJoints` | 仅 `ActorType.PLAYER`；快速姿态可屏蔽手臂/腿 |
| C | 端点转身 | `ActorRouteTurnPose.apply` | 路径 ONCE 端点 |
| D | 主预设 | `applyLayer(preset)` | OVERRIDE/ADDITIVE + 骨骼/通道遮罩 + envelope |
| E | 副预设 | `applyLayer(secondary)` | 同 D；冲突由作者层 / UI 降级处理 |
| F | 快速姿态 | `applyQuickPose` | 人形肢角；非人形 → UNSUPPORTED stage |
| G | 手工关键帧 | `applyLayer(manual)` | Spawn 内嵌 / 独立动画资产采样 |
| H | 脚底接触 | `ActorRouteFootContact.apply` | 按类型 + 骨架腿拓扑门控；尊重 authoredWeights |

**注视不在 Evaluator 内**：在 FinalRigPose 写回后由 gaze pass 修改头 / 原生 mob 头角。

**道具握持**：`ActorHandGripConstraint.apply` 在 `syncVisualsAfterGaze` 中，于 FinalRigPose 之上再写双手骨骼（BOTH_HANDS + grip）。

---

## 4. 根变换 vs 骨骼

| 控制域 | 谁赢 | 证据 |
|---|---|---|
| 世界位置 / 根 yaw | Spawn → Route → **Transform 覆盖 Route** → Runtime **Relation 覆盖**；Gizmo 拖动跳过写回 | `EntitySample.rootControl` |
| 路径速度 / 自动步态语义 | `routeClip`（Transform 生效时为 null）+ `resolveAutoAction` | `EntityClipSampler` |
| 局部骨骼 | Evaluator 层序 D→H，后层在遮罩内覆盖前层 | `RigPoseComposer.compose` |
| 头部注视 | Gaze 后处理可覆盖头部通道 | `applyLookAt` |
| 双手道具 IK | 握持约束最后写手臂 | `ActorHandGripConstraint` |

同一骨骼被多层 OVERRIDE 抢占时：**后应用的层在 compose 中按权重混合**；作者侧用 `conflictsWith` 拒绝 / 降级副预设，避免静默双 OVERRIDE 全身互抢。

---

## 5. 预览与导出

| 路径 | 行为 |
|---|---|
| 属性拖动预览 | `publishLive` 写源字段；`commit` 前若已是 after 则先还原再一条 Undo（`ActorClipPropertyEditSession`） |
| 骨骼草稿 | `ActorEditorOverrides.boneDraft` 注入 Evaluator |
| 导出冻结 | `ExportResourceViews` + `ProjectAssetBinaryBundle` 固定皮肤/纹理字节（C.2 冻结） |
| 工程切换 | `contextRevision` / `isCurrent` 使未提交 session 失效 |

---

## 6. 确定性契约（D.0 结论）

对同一 Timeline 状态 + 同一时间 `t`（无未提交草稿、无 Gizmo 拖动）：

- Clip 采样与 Evaluator 为纯函数 → **姿态确定性**（BEHAVIOR 级由既有 seek/scrub 测试覆盖）。
- 事件（音效/粒子）依赖 `PlaybackWindow` 遍历，Seek 需单独防重复（既有 `ActionTriggerCache`；D.3 再验）。
- 关系循环：`visiting` + 128 层上限 → 回退自身轨道位置并诊断。
