# Phase 2.8-F.2-R 审查与交付报告：动画试穿与跨骨架兼容性收口

- **阶段**: Phase 2.8-F.2-R — 动画试穿与跨骨架兼容性收口
- **审查基准**: `a17d76d22edbe51d0753704edecb2f84689004be`
- **回归保护**: 未修改已冻结的容器渲染管线、季节系统、天气控制、工程保存恢复机制及 Sodium / Iris / BSL 兼容层，未引入第二套骨骼动画运行时。

---

## 1. 实际发现的问题及其根因

| 编号 | 实际问题 | 根因 | 处理结果 |
|---|---|---|---|
| **P1-01** 动画兼容性层级语义 | `ActorRigCompatibility` 中存在 `accepts`、`acceptsForPlayback`、`acceptsBuiltin`、`canChangeType` 多套方法，缺乏统一的资产+内置播放兼容入口；同时 `canChangeType` 的 `CUSTOM` 校验仅比对 `rig.id()`，未校验 `sameLayout`。 | 试穿、播放、编辑、类型切换四个层级的边界未在 `ActorRigCompatibility` 中集中抽象。 | 新增 `acceptsForPlayback(RigDefinition, RigDefinition)` 与 `acceptsAnimationForPlayback(Actor, String)` 统一试穿与播放兼容规则；保持 `accepts` / `requireCompatible` 严格编辑边界与 `canChangeType` 严格类型切换边界（避免静默丢失关节或破坏内嵌骨骼动画），并在 `CUSTOM` 类型切换中补充 `RigPoseComposer.sameLayout` 校验。 |
| **P1-02** 试穿会话无效激活 | `ActorAnimationTryOnSession.start()` 仅检查非空与非播放/导出状态，未在启动时校验演员存在、骨架可解析、动画存在及播放兼容，导致无效输入可进入 `isActive() == true` 的空试穿状态。 | 有效性验证被推迟到 `previewDraft()` 阶段。 | `start()` 前置执行 `ActorRegistryManager` 查找与 `ActorRigCompatibility.acceptsAnimationForPlayback(actor, animationId)`，任一条件不满足直接 `stop()` 并返回 `false`，不留下无效会话、不修改工程、不产生 Undo。 |
| **P1-03** 骨架布局判定与快路径 | 试穿代码曾用 `targetRig.id().equals(asset.rig().id())` 跳过映射；同时 `RigPoseComposer.promoteByBoneId()` 在 `sameLayout(source.rig(), target)` 为真时直接返回 `source`，即使 `source.rig()` 与 `target` 是不同实例也会导致输出姿态绑定到旧 `RigDefinition`。 | 仅按 ID 相等或布局相等判断而未区分实例引用相等。 | 移除 `rig.id().equals(...)` 判断，试穿与正式播放统一走 `RigPoseComposer.promoteByBoneId(sampled, targetRig)`；`promoteByBoneId` 仅在 `source.rig() == target` 时零拷贝返回 `source`，同布局不同实例按索引拷贝绑定至 `target`，异布局按骨骼 ID 映射（明确为按骨骼 ID 映射，非完整任意骨架重定向），保留 `limbBendMode`、精确变换与 `authoredChannels`。 |
| **P2-01** 试穿中断后意外恢复 | `previewDraft()` 此前在播放、拖动、导出期间仅返回 `null` 未终止会话，播放/导出结束后旧试穿可能按旧启动时间重新出现。 | 试穿会话未在失效事件发生时主动 `stop()`，也未绑定 `TimelineModel.getActorEditContextRevision()`。 | `start()` 记录 `startContextRevision`，新增 `validateOrStop()` 在 `isActive()` / `isTrying()` / `previewDraft()` 统一校验：开始正式播放、拖动时间线（含播放→暂停后 revision 递增）、导出、删除演员、删除动画资产或修改骨架导致不兼容时立即 `stop()`，永不意外恢复。 |

---

## 2. 修改文件清单

- [`src/main/java/com/director/actor/rig/ActorRigCompatibility.java`](../../src/main/java/com/director/actor/rig/ActorRigCompatibility.java)
- [`src/main/java/com/director/actor/rig/skeleton/RigPoseComposer.java`](../../src/main/java/com/director/actor/rig/skeleton/RigPoseComposer.java)
- [`src/main/java/com/director/ui/actor/pose/ActorAnimationTryOnSession.java`](../../src/main/java/com/director/ui/actor/pose/ActorAnimationTryOnSession.java)
- [`src/test/java/com/director/ui/actor/Phase28F2CreativeEfficiencyTest.java`](../../src/test/java/com/director/ui/actor/Phase28F2CreativeEfficiencyTest.java)
- [`src/test/java/com/director/ui/actor/Phase28F2RAnimationTryOnCompatibilityTest.java`](../../src/test/java/com/director/ui/actor/Phase28F2RAnimationTryOnCompatibilityTest.java)（新增）

---

## 3. 验证状态区分（代码审查 / 自动化测试 / 真机验收）

| 验证维度 | 状态 | 说明 |
|---|---|---|
| **代码实现与静态自查** | ✅ 通过 | P1-01 ～ P1-03、P2-01 全部落地，未破坏冻结系统边界 |
| **自动化构建与测试** | ✅ 通过（`BUILD SUCCESSFUL in 2m 59s`） | `.\gradlew.bat test build --rerun-tasks`：561 套件，共 **3,849** 项测试，通过 **3,845**，失败 **0**，错误 **0**，跳过 **4**（既有外部环境依赖） |
| **真机验收** | ⏳ `MANUAL_REQUIRED`（本轮尚未执行） | 需实机确认视觉表现与交互手感 |

### 新增专项自动化测试（[`Phase28F2RAnimationTryOnCompatibilityTest.java`](../../src/test/java/com/director/ui/actor/Phase28F2RAnimationTryOnCompatibilityTest.java)，6 项行为测试）
1. `playerToPlayerPreservesTransformsChannelsAndZeroCopySameRig`（`PLAYER → PLAYER` 多时间点旋转/平移/缩放/`authoredChannels` 与零拷贝快路径）
2. `playerToVillagerMapsSharedBonesPreservesChannelsAndIgnoresPlayerOnlyJoints`（`PLAYER → VILLAGER` 共享骨骼多时间点变换、通道选择性、源独有骨骼忽略、目标独有骨骼默认、源资产不被修改）
3. `villagerToPlayerAndPlayerToZombieMapSharedBonesAndLeaveExtraJointsDefault`（`VILLAGER → PLAYER` 与 `PLAYER → ZOMBIE`）
4. `playerToCowAndInvalidInputsRejectedUpFrontAtStart`（`PLAYER → COW`、不存在演员、不存在动画、未绑定骨架 `CUSTOM` 演员均在 `start()` 拒绝）
5. `promoteByBoneIdHandlesSameIdDifferentLayoutAndDistinctSameLayoutInstances`（同 ID 异布局、同布局异实例、同实例零拷贝、`limbBendMode` 保留）
6. `tryOnTerminatesCleanlyOnAssetDeleteActorDeleteRigChangeScrubAndStop`（删动画、拖动、改骨架不兼容、删演员、停止恢复）

---

## 4. 尚未解决的问题

- 当前跨骨架播放/试穿属于 **按骨骼 ID 映射（bone-ID mapping）**，仅适用于共享标准骨骼 ID 的人形/类人形骨架，尚不包含任意拓扑（如人形 ↔ 四足）的通用重定向求解器。
- 如需在 `PLAYER` 等演员已绑定特定骨架预设时一键切换至 `ZOMBIE` / `VILLAGER` 并自动重绑或降级关节，目前仍遵循严格 `canChangeType()` 保护策略，需用户先清空/调整不兼容预设；后续如有需要可在 F.3 交互阶段提供明确确认提示。

---

## 5. 真机验收建议（`MANUAL_REQUIRED`）

1. **跨人形试穿视觉核对**：选中 `VILLAGER` 或 `ZOMBIE` 演员，试穿玩家人形动作包，观察头部、身体、腿部旋转方向与节奏是否自然，点击「停止试穿」后立即恢复时间线原始姿态。
2. **中断不恢复验证**：试穿期间按空格播放再暂停，或拖动时间线播放头，或发起视频导出再取消，确认试穿状态已自动结束且不会在暂停/导出结束后意外恢复。
3. **非法目标防护**：选中 `COW` 或未绑定骨架的 `CUSTOM` 演员点击人形动作「试用预览」，确认 UI 不会进入“正在试用”状态。
