# Phase 2.8-D.3.2 — Actor Props, Grip & Performance Events

**Baseline:** `f242749a6b1b301f514efe9bd1e6bee08497ab0f`  
**Scope:** D.3.2-PRE（注视收尾）+ D.3.2-A–G（道具 / 握持 / 事件审查与收敛）；**未进入 D.4**。

---

## 1. D.3.2-PRE 注视收尾

| ID | 问题 | 结论 |
|---|---|---|
| PRE-01 | 注视淡入淡出 | **关闭** — `EntityLookAtClip.fadeIn/fadeOut`；`effectiveStrengthAt = strength × envelopeAt`；复用 `PoseBlendSettings` smoothstep；旧工程缺字段 → 0/0 瞬时；新建 `authored()` 默认 0.25s / 0.25s |
| PRE-02 | CAMERA 确定性 | **关闭** — `resolveClient` 仅用 `TimelineCameraController.sampleSnapshot`；无演出摄像机 → `null` + 诊断；**不再**回退编辑器自由观察相机 |
| PRE-03 | bodyApplied / 反馈 | **关闭** — 近零 yaw 增量不标 bodyApplied；头/身分别归因；反馈接入 i18n |
| PRE-04 | UI / 测试 | **关闭** — 窄面板分类用 `getItemRectMaxX`；删除恒真断言；零强度比最终姿态；Seek 乱序；PRE + D.3.1/D.2 回归 |

### 注视过渡语义

- 有效强度 = **authored strength × envelope**（确定性，不依赖上一帧）。
- 包络在可见片段 `[start, end]` 上计算；`fadeIn+fadeOut > duration` 时按比例收缩。
- 裁剪 / `sourceOffset`：强度仍相对片段可见窗；不产生负权重或 NaN。
- 持久化：`lookAtFadeIn` / `lookAtFadeOut` 可选字段；缺失保持旧行为。
- UI：属性面板滑块（右键重置到 0）；无独立曲线编辑器 / 关键帧轨道。

### CAMERA 调用链（修改后）

```
EntityClipSampler → lookAtMode=CAMERA
  → ActorRuntimeController.resolveGaze
      → ActorLookAtTargetResolver.resolveClient(mode, …, timeSeconds)
          → performanceCameraAt(time)
               → TimelineCameraController.sampleSnapshot(time).position
          → 无有效样本 → null（诊断：no_camera）
```

正式演出求值**不**读取 `gameRenderer.getCamera()`。

---

## 2. 道具与事件调用链（D.3.2-A）

```
TimelineModel.currentTime
  → EntityClipSampler.sample（姿态 / LookAt / 动作）
  → ActorRuntimeController
      → updateGaze → ActorGazeConstraint（头 / 身）
      → syncVisualsAfterGaze
           → ActorHandGripConstraint.applyWithStatus（BOTH_HANDS + grip）
           → ActorPropTimelineSampler.sampleTransforms
                → ActorEventSources.collect(ATTACH/DETACH/SWITCH/THROW)
                → Replay.advance（可回退重建）
           → ActorPropRuntime.sync → RuntimeProp 变换
      → dispatch occurrences（PLAY_SOUND 等，PlaybackWindow）
```

| 模块 | 状态 | 说明 |
|---|---|---|
| 道具数据模型 / `RuntimeProp` / `PropRegistry` | **COMPLETE / KEEP** | 注册表内置 block/item；无第二套资产库 |
| Spawn 内嵌 + 独立 `EntityActionClip` | **COMPLETE** | ATTACH / DETACH / SWITCH / THROW |
| `ActorPropTimelineSampler` Replay | **COMPLETE** | Seek 回退清空再建；事件 id 稳定 |
| `ActorPropSocketResolver` | **COMPLETE** | MAIN/OFF/BOTH/HEAD/BACK；非人形 → empty |
| 任意自定义骨骼挂点 | **UNSUPPORTED** | 槽位枚举固定；不支持自由骨名 |
| `ActorHandGripConstraint` | **COMPLETE** | 双手 IK；body 锚点目标，避免循环驱动 |
| `ActorPropRuntime` | **COMPLETE** | 无真实 MC Entity / 背包 / 掉落物 |
| 道具属性面板 | **COMPLETE / KEEP** | `EntityActionClipPropertyAdapter`；无独立 Dockspace |
| `ActorGripControls` | **COMPLETE** | 仅 BOTH_HANDS 显示握持参数 |
| 音效事件 | **COMPLETE** | `PLAY_SOUND` + 预设 markers；Occurrence 用 clip UUID |
| 粒子事件 | **PARTIAL** | 运行时分发存在；导出能力保持既有提示，不假装支持 |
| 事件触发时钟 | **COMPLETE** | `AnimationEventClock` + `ActionTriggerCache`；Seek→Play 不靠帧平滑 |
| 视频导出 | **KEEP** | 不改 FFmpeg；道具为预览姿态同步 |
| 工程保存 | **COMPLETE** | 参数经 DTO 往返 |

---

## 3. 道具所有权与生命周期（B）

| 规则 | 行为 |
|---|---|
| 出场 | `present(track,t)` / Spawn 窗口内才采样 held |
| 有效时间 | ATTACH 起至 DETACH/THROW/SWITCH |
| 静音轨道 / 静音事件 | 不编译进 Replay → 无残留 |
| 删除演员 / 道具事件 | 轨道或 clip 移除后采样为空 |
| 工程 / 世界切换 | `ActorPropRuntime.dispose` / preview unbind |
| 所有权键 | **ActorTrack + ActorId + slot**；不用临时 Entity UUID |
| 真实背包 / 掉落物 | **不修改** |

多 Spawn：Replay 按时间线事件顺序；多演员各 `ActorPropRuntime` 隔离（T03/T04）。

---

## 4. 附着坐标空间（C）

```
演员世界矩阵
  → 骨骼世界变换（RigWorldPose）
  → 槽位 socket（手/头/背中点）
  → 道具局部偏移 / 旋转 / 缩放
  → 最终道具矩阵
```

- 握持目标：`gripSocket` 锚在 **BODY**，手臂求解不能移动自己的目标（避免循环）。
- Classic/Slim、路径、注视后：道具在 `syncVisualsAfterGaze` 用 **最终** `FinalRigPose`。
- 非有限偏移 / 旋转 → `Optional.empty()`；缺失人形拓扑 → 安全回退。

---

## 5. 握持控制关系（D/E）

| 项 | 行为 |
|---|---|
| 主控制 | 道具 socket（body 锚）→ 双手 IK 写手臂旋转 |
| 归因 | `applied` / `partial_right|left` / `already_satisfied` / `solve_no_improve` / `unsupported_rig` |
| 零权重 | `disabled`，姿态不变 |
| 反馈 | i18n（en/zh）；诊断不二次改姿 |
| 与动作 | 握持只写臂；不覆盖腿/头；LookAt 先于 grip |

Walk/Wave/Attack + 道具：沿用既有混合引擎；本轮不新增专用求值器。既有 `ActorPropSocketResolverTest` / D.2 预设测试覆盖协调。

---

## 6. 事件触发语义（F）

| 类型 | 语义 |
|---|---|
| 持续状态（held props） | 当前时间 Replay 结果 |
| 瞬时（SOUND 等） | `ActorEventSources.collect(from,to)` 跨越触发点 |
| 身份 | `EntityActionClip.getId()` 或 `animationId:index:time`；**不用列表索引作唯一长期 id** |
| Seek → Play | 仅对 PlaybackWindow 内新穿越触发；collect 本身无副作用 |
| 反向跳转后再播 | 从事件前窗口重新 collect → 一次 |
| 同时刻多事件 | 时间 → 类型序（ATTACH&lt;SWITCH&lt;DETACH&lt;THROW）→ id |

---

## 7. UI 修改前后（G）

| 项 | 之前 | 之后 |
|---|---|---|
| LookAt 过渡 | 仅强度 | **淡入 / 淡出**滑块 + 右键重置 |
| LookAt CAMERA | 可能回退自由相机 | **仅演出摄像机**；无样本时诊断 |
| 注视反馈 | 硬编码中文「含身体辅助」 | **头 / 身分别 i18n** |
| 握持反馈 | 硬编码 / 粗粒度 | **reason → i18n**；`already_satisfied` 需手近目标 |
| 道具面板 | 已有适配器 | **KEEP**；握持仅 BOTH_HANDS；无新 Dockspace |
| 分类按钮换行 | `availX` 可能误判 | **`getItemRectMaxX` 右缘判断** |

---

## 8. 自动化测试证据

套件：`Phase28D32LookAtPreTest` + `Phase28D32ActorPropsEventsTest` + D.3.1/D.2 收紧。

| ID | 内容 | 等级（D.4-PRE-05 修正） |
|---|---|---|
| PRE-01 | fade 包络 × 强度；持久化缺省 0 | BEHAVIOR |
| PRE-02 | CAMERA 注入样本；无自由相机回退 | BEHAVIOR |
| PRE-03 | bodyApplied 需有效 yaw；保留 pitch/roll | BEHAVIOR |
| PRE-04 | 零强度姿态不变；乱序 Seek 强度一致 | BEHAVIOR |
| T01/T02 | 道具事件静音、删除 | **PARTIAL** |
| T03/T04 | 多 Spawn 采样（含间隙与第二次出场）+ 多演员；跨 Spawn 泄漏已在 D.4-PRE 修复 | **BEHAVIOR**（修正后） |
| T05 | 单独 `Runtime.dispose` | **PARTIAL** |
| T06/T07 | 世界变换使挂点位移 | **PARTIAL** |
| T08/T09 | 缺失骨骼及非法偏移 | BEHAVIOR |
| T10/T13/T14 | 不支持骨架；零权重 | BEHAVIOR |
| T11/T12 | 可达目标收敛；无关骨不变（D.4-PRE 收紧） | **BEHAVIOR**（修正后） |
| T18/T19 | DTO 往返（非 Undo/Redo） | **PARTIAL** |
| T20–T23 | 原仅 collect；运行时分发见 D.4-PRE `samplePlayback` | **PARTIAL** → D.4 **BEHAVIOR** |
| T24 | 同时 ATTACH+DETACH 排序 | BEHAVIOR |
| T25 | 重新采样确定性 | **PARTIAL** |
| T26 | 禁用握持时单骨不变 | **PARTIAL** |
| T15–T17 动作组合 | 既有 D.2 / LookAt 套件 | PARTIAL / 既有 BEHAVIOR |
| 导出取消恢复 / 真机粒子 | — | MANUAL_REQUIRED |

已删除恒真断言。D.4-PRE 起不以测试数量作为主要衡量指标。

---

## 9. 性能（JVM）

范围：**无渲染、无实体同步**；`ActorPropTimelineSampler.sample`。

| 场景 | 实测 |
|---|---|
| propSample 1 / 20 / 50 | **0.058 / 0.531 / 1.311 ms** |

无本轮性能重构；多演员目标解析 O(N²) 风险仍登记 **G 阶段**。

---

## 10. 真机验收清单

### 注视（D.3.1 + PRE）

1. 固定世界点 / 演员目标 / 演出摄像机  
2. 淡入淡出可见；旧工程瞬时行为不变  
3. 无演出摄像机时不跟随编辑视角  
4. 身体辅助保留倾斜；零强度恢复基础姿态  
5. Seek / 反向播放姿态一致  

### 道具与事件

1. 拿起 / 持有 / 放下时间正确；静音无残留  
2. 左/右手 / 双手 / 头 / 背附着稳定  
3. 双手握持反馈与实际手臂一致  
4. Walk + 单手；Wave + 另一只手持物  
5. LookAt + 道具最终变换正确  
6. 声音跨越触发一次；Seek→Play 不重复  
7. 保存重开 / Undo / 工程切换无残留  
8. Sodium + Iris 下预览与导出一致（MANUAL）  

---

## 11. 构建结果

执行：`.\gradlew.bat test build --rerun-tasks` → **BUILD SUCCESSFUL**（约 4m 15s）。

| 项 | 值 |
|---|---|
| 基线 | 3705 tests / 3702 pass / 3 skip |
| 本轮 | **3723** tests，**0** failures，**0** errors，**3** skipped（约 **3720** pass） |
| 增量 | +18 |
| 基线 HEAD | `f242749a6b1b301f514efe9bd1e6bee08497ab0f` |
| 交付状态 | 工作区已完成；**待审查后按需分提交** |

主要变更文件：`EntityLookAtClip`、`EntityClipSampler`、`TimelineModelPersistence`、`ActorLookAtTargetResolver`、`ActorGazeConstraint`、`ActorHandGripConstraint`、`ActorRuntimeController`、LookAt/道具属性 UI、i18n、`Phase28D32*` 测试。

---

## 12. 冻结边界

**保持：** C.2 资产快照、工程事务、E 路径、自动步态、D.1 混合、D.2 预设、D.3.1 注视主体、自定义模型 / 容器渲染、摄像机核心、音频核心、Sodium/Iris、FFmpeg、Timeline Schema、Archive Format v2。

**禁止已遵守：** 无新状态机 / Actor Studio / 物理 / 重写 IK / 新道具资产体系 / 强制迁移 / 多人交接 / **未进入 D.4**。

**允许的最小扩展：** LookAt `fadeIn`/`fadeOut` 可选字段；握持诊断 reason 细化。
