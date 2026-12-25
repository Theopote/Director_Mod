# Phase 2.8-D.0 — 演员动作表现与交互系统全面审查

**Repository**: Theopote/Director_Mod  
**Baseline / HEAD**: `109a5177b56e97d2636617432632b0d3a85f4ec4`  
**日期**: 2026-12-25  
**性质**: 审查 + 测试 + 设计文档；**无大规模生产代码修改**  
**前置**: Phase 2.8-C.2 真机 13/13 通过并阶段性冻结；E 路径专项已冻结  

配套交付：

- `docs/design/ACTOR_POSE_EVALUATION_CONTRACT.md`
- `docs/design/ACTOR_ACTION_COMPOSITION_MATRIX.md`
- `docs/design/ACTOR_PERFORMANCE_WORKFLOW.md`

---

## 0. 一句话结论

演员系统已具备「单轨多层」组合演出的运行时骨架（路径 → 步态 → 主/副预设 → 手工键 → 注视 → 道具），C.2 / E 冻结合理。D 阶段应聚焦**创作可预期性与入口收敛**，而非再造混合引擎。图示 4.2 场景在架构上可达成，缺口在道具/注视入口、LEGACY PoseClip、内置跑/坐资产与真机组合验收。

---

## 1. 完整构建证据

命令：`.\gradlew.bat test build --rerun-tasks`

| 指标 | 实测 |
|---|---|
| 结果 | **BUILD SUCCESSFUL** |
| 总耗时 | **2m 36s** |
| 测试总数 | **3660**（`build/reports/tests/test/index.html`） |
| 失败 | **0** |
| 错误 | **0** |
| 跳过 | **3**（仓库既有） |
| 通过 | **3657**（100% success rate） |
| 测试任务时长 | **1m 40.89s** |

相对 C.2.4-Final 报告的 3632：**+28**（含预设冲突/关系软加载/组事务/预览等后续提交测试）。  
**注意**：此结果是 **HEAD `109a517`** 的验收，**不能**等同于仅含 F01–F05 的 C.2.4-Final 报告数字。

---

## 2. PRE：C.2.4-Final 后额外提交

C.2.4-Final 封板提交：`ea2cf12d`。其后至 HEAD 约 **65 文件**量级变更（`git diff --stat ea2cf12d..109a5177`）。

| Commit | 主题 | 生产调用链 | 回归风险 | 测试 | D.0 判定 |
|---|---|---|---|---|---|
| e1195014 | 离开 CUSTOM 清模型 | `Actor.setType` → Appearance / PreviewRenderer | 低 | `ActorPropertyEditingTest` | KEEP |
| 1ff91c0e | 属性实时预览 | `publishLive` → 源字段；`commit` 单 Undo | 中（拖动采样噪声） | Clip/LookAt/Numeric sessions | KEEP；见专项 |
| bf4e0c66 | 跨动作 OVERRIDE 冲突 | `ActorPresetBinding.conflictsWith` | 低 | `ActorPresetConflictTest` | KEEP |
| fb2be5b4 | 冲突自动降级 | `reconcileSecondaryAgainstPrimary` | 低 | UI + lang | KEEP |
| 35967aba | 关系校验 + 软加载 | setters + `applyRelationFloat` | 低（修加载脆断） | `TimelineRelationSoftLoadTest` | KEEP |
| 7de5bab1 | 组朝向/延迟/撤销域 | `ActorGroupTimelineCommandService` / EditCommand | 中 | Group*Test 增补 | KEEP |
| c71a4b44 | bbmodel box_uv 等 | `BbModelImporter` | 低（导入） | 既有 bbmodel 测 | C 侧 KEEP |
| 6100e81b | 路径安全 Windows | PathSafety | 低 | 路径测 | E/C KEEP |
| 1c995e4b / b46ac175 / 7035571f / 109a5177 | 缩放旋转/非人形/预览/图集匹配 | Renderer + CustomModel | 中（渲染） | 相关 fix 测 | C 侧 KEEP；D 仅消费 |

### 实时预览专项（Prompt §2）

| 检查 | 结论 | 证据 |
|---|---|---|
| 是否污染正式模型 | 拖动写源；cancel 还原；commit 一条历史 | `ActorClipPropertyEditSession` |
| ESC 恢复 | `cancel` → `writeState(before)` | 同左 |
| 拖 60 次一条 Undo | **是** | `manyLivePublishesCommitAsOneUndo` |
| 工程切换失效 session | `contextRevision` / `isCurrent` | 同左 |
| 预设自动降级语义 | 副 OVERRIDE 抢骨 → ADDITIVE；加载冲突丢副层 | `ActorSpawnPresetPropertyUI` / Persistence |
| 资源包重复构建 | C.2 warmup + hash 缓存；本轮无新回归证据 | CustomModelResource* |

对已冻结 C/E：**未发现必须立刻重构的回归**；渲染/导入提交记为消费方风险，不重开资产架构。

---

## 3. 动作能力清单

等级：COMPLETE / PARTIAL / BROKEN / DUPLICATE / LEGACY / NOT_IMPLEMENTED

| 能力 | 等级 | UI 入口 | 数据 / 运行时 | 备注 |
|---|---|---|---|---|
| Spawn 内嵌预设（主/副） | COMPLETE | Spawn 预设面板 | `EntitySpawnClip` → Sampler → Evaluator | 冲突降级已稳 |
| 独立动画片段 | COMPLETE | 资产 Attach / 菜单 | `EntityAnimationClip` | |
| 共享动画素材 | COMPLETE | Animation Tab | `AnimationAssetLibrary` + 工程快照 | C.2 KEEP |
| Make Unique / 预设独立 | COMPLETE | 骨骼面板 / 预设按钮 | `makeIndependent` / `makePresetIndependent` | |
| 骨骼关键帧 | COMPLETE | Pose 工具 / Dope / 骨骼属性 | AuthoringService | |
| 根节点 TransformClip | LEGACY / BROKEN create | 无生产 create | Sampler 仍读 | UX0 已记 |
| OVERRIDE / ADDITIVE | COMPLETE | 预设高级混合 | `PoseBlendSettings` / Composer | |
| 骨骼遮罩 / Scope | COMPLETE | Scope 按钮 | UPPER/LOWER/FULL | |
| 淡入淡出 | COMPLETE | 预设 fade 滑条 | envelope | |
| 速度 / 循环 | COMPLETE | 预设 / 动画属性 | 距离时钟时可禁用速度 | |
| 路径自动步态 | COMPLETE | 路径 + 速度语义 | `ActorRouteGait` | E KEEP |
| 内置 walk/wave/… | PARTIAL | 预设目录 | `BuiltInAnimations` | **无 run / sit_down 资产 id** |
| 手持道具 | PARTIAL | 事件 / EntityAction | `ActorProp*` | 无经典 Hand IK；有 grip |
| 手部握持约束 | PARTIAL | BOTH_HANDS + grip | `ActorHandGripConstraint` | |
| LookAt（世界/相机/实体） | COMPLETE | Gizmo / Spawn 区间 | Gaze pass | 双存储 DUPLICATE |
| 关系 FACE/FOLLOW/CIRCLE/RELATIVE | COMPLETE | Relation 属性 | `ActorRelationTimeResolver` | |
| 关系 MIRROR / PASS_OBJECT | NOT_IMPLEMENTED | 枚举仍在 | `supportsRelation` 拒绝 | **应隐藏 UI** |
| 演员组编队/延迟/批量动作路径预设 | COMPLETE | 组适配器 | GroupTimelineCommandService | 7de5bab |
| 声音/粒子/可见性事件 | PARTIAL | 事件面板 | `AnimationEventParameters` 8 种 | 无 SWITCH_PRESET；无事件泳道 |
| ActorPoseClip 肢角 | LEGACY | Pose 菜单 / gizmo 可新建 | Evaluator quick pose | C-01 挂账 |
| SWITCH_PRESET 事件 | NOT_IMPLEMENTED | — | 参数表无此类型 | E-02 |

---

## 4. 求值链（摘要）

详见 `ACTOR_POSE_EVALUATION_CONTRACT.md`。

实际顺序：

`time → EntityClipSampler → spawn lifecycle → ground route → relation → applySample(TRS) → ActorRouteGait → PoseEvaluator(preset→secondary→quick→manual→foot) → gaze → props/grip/custom model`

---

## 5. 冲突矩阵

详见 `ACTOR_ACTION_COMPOSITION_MATRIX.md`。

高优先级产品摩擦：

1. **LookAt 覆盖手工头键**（静默，后处理）。
2. **双手 grip 覆盖手部动画**（有意但不可见）。
3. **路径位置被关系覆盖**（有意；有诊断）。

---

## 6. 时间一致性

| 场景 | 结论 | 证据等级 |
|---|---|---|
| 播放 / 暂停 / 采样纯函数 | 姿态随 `time` 确定 | BEHAVIOR（既有） |
| Seek / 倒拖 | 采样无增量状态姿态 | BEHAVIOR |
| 循环边界 / 速度 | 预设时钟 + 资产 loopMode | PARTIAL |
| 多动作重叠 | Evaluator 层序 | CONTRACT |
| 视频导出 | C.2 冻结包 | BEHAVIOR（C.2 真机） |
| 事件 Seek 重复 | `ActionTriggerCache` 存在；组合场景需真机 | MANUAL_REQUIRED |

---

## 7. 道具与关系

| 项 | 状态 |
|---|---|
| 主手 / 副手 / 双手槽 | 有；`ActorPropSlot` |
| 道具局部变换 / 显隐 | 有（事件参数） |
| 投掷 | PARTIAL（THROW_PROP） |
| 注视三模式 | COMPLETE |
| 关系四类型 | COMPLETE；循环检测 COMPLETE |
| 目标未出场 | 诊断 + 保自身位置 | 
| 多关系同时 | Sampler 取活动片段；多 clip 叠加以采样器规则为准 | PARTIAL |
| MIRROR / PASS_OBJECT | **不要加伪 UI** | 

---

## 8. 演员组（7de5bab）

| 项 | 状态 |
|---|---|
| 创建/编辑/成员 | COMPLETE |
| 编队朝向 | 已修（测试断言 inward-facing） |
| 顺序/跟随延迟 | 已修 |
| 批量动作/预设/路径 | COMPLETE |
| Undo 作用域 | 已修（不误伤他轨） |
| 单成员独立改 | 可以；无「偏离组」提示 | P2 |
| 锁定隐藏 / 存档 | COMPLETE（C.2 注册表事务） |

---

## 9. UI / 工作流

详见 `ACTOR_PERFORMANCE_WORKFLOW.md`。

保留：Actors 多 Tab、层条、路径工具、组命令。  
收敛候选（D.2+）：LookAt 默认 Spawn 内嵌、道具分区、隐藏未实现关系、Preset popup。

---

## 10. 场景 S01–S06

| ID | 可完成？ | 证据 |
|---|---|---|
| S01 路径+挥手 | 是 | 架构 OK；MANUAL_REQUIRED 真机 |
| S02 走+看相机+道具 | 基本可以 | 道具入口弱 |
| S03 面对面双演员 | 是 | FACE_TO_FACE |
| S04 站走跑停 | 部分 | 缺内置 run；靠语义/速度 |
| S05 编队延迟同步 | 是 | 7de5bab 后 |
| S06 非人形+存导出 | 是 | C.2 + 近期渲染修复 |

---

## 11. 问题分级

### P0

*无阻断 D 开场的新 P0。* 预设跨动作冲突与关系 NaN 加载脆断已在 bf4e0c66–35967aba 修复。

### P1

| ID | 问题 | 源码证据 | 复现 | 用户影响 | 最小修复 |
|---|---|---|---|---|---|
| D0-P1-01 | LookAt 静默覆盖头关键帧 | `applyLookAt` after FinalRigPose | 头键 + CAMERA 注视 | 关键帧「无效」 | D.3：来源提示或优先级开关 |
| D0-P1-02 | 道具/事件入口分散且无泳道 | EventPanel；grep EventLane=0 | 找 ATTACH_PROP | 完不成图示道具层 | D.3：Spawn 道具区 + 泳道 |
| D0-P1-03 | PoseClip 仍可新建（双轨） | Gizmo / TrackClipAuthoring `new ActorPoseClip` | 快速姿态 vs 资产键 | 两套姿态真相 | D.1：停新建 + 烘焙 |
| D0-P1-04 | 内置无 run（及 sit） | `BuiltInAnimations` 11 动作 | S04 找 run 预设 | 靠自动步态不直观 | D.2：补资产或文案引导 |

### P2

| ID | 问题 | 建议 |
|---|---|---|
| D0-P2-01 | MIRROR/PASS_OBJECT 仍在枚举/可能露出 | 属性枚举过滤 `supportsRelation` |
| D0-P2-02 | 预设选择器扁平 combo | D.2 popup + Purpose 分组 |
| D0-P2-03 | 组成员偏离无提示 | D.4 |
| D0-P2-04 | TransformClip 无生产 create | 隐藏或标明 LEGACY |
| D0-P2-05 | 演员快捷键仍 3 个 | 审查 D-05；非 D.0 阻塞 |
| D0-P2-06 | ui/actor 裸中文净增趋势 | 不扩大资产；D.2 顺手清演出 UI |

### P3

| ID | 问题 |
|---|---|
| D0-P3-01 | PanelId.ACTOR_STUDIO 缺席；仲裁包继续可用 |
| D0-P3-02 | SWITCH_PRESET 事件未做 |
| D0-P3-01 | 分段路径 vs `followsDistance` 需视觉回归（N-3，非代码缺陷） |

---

## 12. D.1–D.R 调整建议

| 阶段 | 做 | 不做 |
|---|---|---|
| D.1 | 姿态来源 HUD / PoseClip 收敛设计与小补丁 | 重写 Evaluator、动资产快照 |
| D.2 | 预设 UX、内置 run、冲突/层文案 | 新混合框架 |
| D.3 | 注视/道具/事件 | 伪实现 MIRROR |
| D.4 | 组偏离与协同打磨 | 新编队数学引擎 |
| D.R | S01–S06 + 图示 4.2 真机 | — |

**KEEP（勿重复实现）**：C.2 快照与事务、E 路径与步态、预设 conflictsWith+降级、关系四类型+软加载、组事务、实时预览单 Undo、自定义模型贴图有效加载。

---

## 13. 冻结边界遵守情况

本轮**未**主动重构：资产快照/归档、WorldRestoreJournal、路径曲线核心、容器、摄像机、音频、Sodium/Iris、FFmpeg、Timeline Schema、Archive v2。  
未新增大型框架。审查结束，**不进入 D.1 编码**。

---

## 14. 证据索引

| 主题 | 路径 |
|---|---|
| Evaluator | `actor/runtime/ActorPoseEvaluator.java` |
| Runtime 管线 | `actor/runtime/ActorRuntimeController.java` |
| 采样 | `timeline/playback/entity/EntityClipSampler.java` |
| 预设冲突 | `timeline/model/entity/ActorPresetBinding.java` |
| 关系能力门 | `actor/ActorBehaviorCapabilities.java` |
| 事件类型 | `actor/prop/AnimationEventParameters.java` |
| 内置动画 | `actor/animation/BuiltInAnimations.java` |
| 组修复 | `ui/actor/group/*` + tests |
| 构建报告 | `build/reports/tests/test/index.html` |
