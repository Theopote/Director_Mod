# Actor Action Composition Matrix

**Phase**: 2.8-D.0  
**HEAD**: `109a5177b56e97d2636617432632b0d3a85f4ec4`  
**配套**: `ACTOR_POSE_EVALUATION_CONTRACT.md`

图示 4.2「第 5 秒同时路径 + Walk + Wave + LookAt + 道具」是 D 阶段核心验收场景；本矩阵记录**当前源码行为**，非理想产品承诺。

图例：

| 标记 | 含义 |
|---|---|
| OK | 可组合，语义可预期 |
| MASK | 靠骨骼/通道遮罩或部位范围共存 |
| LAST | 后处理或后层覆盖 |
| CONFLICT | 作者侧拒绝 / 自动降级 / 静默覆盖风险 |
| PARTIAL | 主路径可用，边界未验或类型受限 |
| N/A | 域不相交（根变换 vs 局部骨骼） |

---

## 1. 组合矩阵（审查要求的最小集）

| 组合 | 当前实际行为 | 符合预期？ | 谁解决 | 用户能否理解 | 静默覆盖？ | 建议 |
|---|---|---|---|---|---|---|
| 行走 + 挥手 | 路径/自动步态驱动腿；Wave 作主/副预设（常 UPPER）叠在上半身 | 是（MASK） | `ActorPoseEvaluator` + 预设 Scope | 需选上半身/副预设 | 全身 OVERRIDE Wave 会盖腿 | KEEP；D.2 强化 Scope 默认 |
| 行走 + LookAt | 步态写身体；Gaze 后处理头 | 是（LAST） | `applyLookAt` after pose | 较清晰 | 手工头关键帧可被注视盖 | D.3：头通道来源提示 |
| 行走 + 手持道具 | 道具挂 socket；双手 grip 可再写臂 | 是（PARTIAL） | `ActorProp*` + `HandGripConstraint` | 道具事件入口分散 | grip 可改手臂关键帧结果 | D.3 统一道具入口 |
| 行走 + 手动骨骼关键帧 | 手工层在预设之后；脚接触尊重 authoredWeights | 是（MASK） | Evaluator G→H | Make Unique 后才独立 | 共享资产串改 | KEEP |
| 基础动作 + 上半身预设 | ActionClip 定语义；预设 OVERRIDE UPPER | 是 | Sampler + Evaluator | 层条有主/副 | 预设全骨会盖步态臂腿 | KEEP |
| 两个 OVERRIDE | UI 副层改 ADDITIVE（仅用户交互）；**加载冲突降级为 ADDITIVE，不再丢弃** | 是（CONFLICT→降级） | `reconcileSecondary` / Persistence | inlineNotice + load warning | 否（保留 id） | KEEP（D.1-C） |
| OVERRIDE + ADDITIVE | compose 允许；ADDITIVE 相对 rest | 是 | `RigPoseComposer` | 高级面板有模式 | 否 | KEEP |
| 两不相交骨骼遮罩 | 无 `conflictsWith`；两层并存 | 是 | boneIds 交集为空 | 需懂遮罩 | 否 | KEEP |
| LookAt + 手动头部 | Gaze 在 FinalRigPose 后写头 → **注视赢** | 部分 | Gaze pass | 易困惑 | **是** | D.3 P1：优先级可切换或提示 |
| LookAt + 身体旋转 | 根/路径 yaw 与头角分离 | 是 | 根 TRS vs 头 | 清晰 | 否 | KEEP |
| 手部动画 + 道具 IK | grip 启用时双手约束最后写臂 | PARTIAL | `HandGripConstraint` | 弱 | grip 可盖手部动画 | D.3：grip 权重可视化 |
| 路径 + 根节点动画 | **Transform 覆盖路径**（清空 routeClip）；无生产 create（LEGACY） | PARTIAL | Sampler：Transform 后于 Route | 入口易误解 | 是（有意） | D.1：`rootControl` 诊断；KEEP 优先级 |
| 路径 + 演员关系 | 先路径贴地，再关系覆盖位置 | 是（LAST） | `resolveInto` after route | 关系像「吸」到目标 | 是（有意） | KEEP；诊断已有 |
| 组动作 + 单演员动作 | 组命令写入各成员 Spawn/Route；成员可再改 | PARTIAL | `ActorGroupTimelineCommandService` | 可接受 | 后改成员不回写组定义 | D.4：成员偏离提示 |

---

## 2. 图示 4.2 场景映射（S01 超集）

| 图示层 | 产品对象 | 成熟度 |
|---|---|---|
| Spawn 0–10s | `EntitySpawnClip` | COMPLETE |
| 沿路径移动 | `ActorRouteClip` + 贴地 | COMPLETE（E 冻结） |
| Walk | 自动步态 / LOCOMOTION 预设 / ActionClip | COMPLETE / PARTIAL（无独立 run 内置资产名时靠速度阈值） |
| Wave | 预设或 PERFORMANCE 资产 + UPPER | COMPLETE |
| LookAt | Spawn lookTargets / LookAt clip | COMPLETE |
| 持有道具 | ATTACH_PROP 事件 / EntityAction | PARTIAL（入口与事件泳道弱） |

**结论**：五层可同时采样；稳定组合依赖「腿=步态/路径、上身=预设、头=注视、手=道具」的遮罩约定。D.R 应用真机跑通该帧。

---

## 3. 非叠加原则

不默认所有动作无条件叠加：

1. **双全身 OVERRIDE** → 冲突，必须降级或拒绝（已实现）。
2. **关系 vs 路径位置** → 关系有意覆盖。
3. **注视 vs 头关键帧** → 注视后处理覆盖（待产品决策）。
4. **握持 vs 手关键帧** → grip 最后写（待可视化）。
