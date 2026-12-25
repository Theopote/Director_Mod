# Phase 2.8-D.2 — Actor Action Presets & Creative Workflow

**Baseline:** `9189ae747ed37e6a94dfa542a0b51e73c8d9a84f`  
**Scope:** D.2-PRE（D1-F01–F04）→ D.2-A–F；**未进入 D.3.1**。

---

## 1. PRE 问题关闭情况

| ID | 问题 | 结论 | 关键改动 |
|---|---|---|---|
| D1-F01 / PRE-01 | 任意手臂/腿即报「覆盖全身步态」 | **关闭** | `ActorControlAttribution.fullBodyPresetOverridesGait` 改为：全权重 OVERRIDE **且同时覆盖左右腿旋转**；`speed ≤ 0.05` 或路径终点不提示 |
| D1-F02 / PRE-02 | enabled+weight>0 即标 gripApplied | **关闭** | `ActorHandGripConstraint.applyWithStatus`；Runtime 仅在 `applied==true` 时标记；区分 unsupported / invalid_target / solve_no_improve |
| D1-F03 / PRE-03 | 同演员多 Spawn 串反馈 | **关闭** | `ActorSpawnPresetPropertyUI.renderLiveControlTips`：播放头 Spawn `id` 必须与当前编辑片段一致，否则仅显示「播放头不在当前片段内…」 |
| D1-F04 / PRE-04 | 测试证据偏高 / T12 复制算法 | **关闭** | T12 改为真实 `TimelineModelPersistence.entityClipToDTO/FromDTO`；新增 D.2 套件补齐路径+Wave 骨骼、握持求解、分类筛选等 |

本轮**未**改混合引擎、未改 IK、未删快速姿态、未强制迁移 PoseClip/TransformClip。

---

## 2. 预设能力清单（D.2-A）

来源：`AnimationLibrary` 内置注册 + `ActorPresetCapability.inventory()`。

| ID | 显示名 | 分类 | 状态 | 默认部位 | 时钟 | 备注 |
|---|---|---|---|---|---|---|
| walk | Walk | 移动 | COMPLETE | FULL（四肢） | DISTANCE | 既有 |
| run | Run | 移动 | COMPLETE | FULL | DISTANCE | D.0 曾误报缺失；已通过 `ActorActionType.RUN` 注册 |
| wave | Wave | 交流 | COMPLETE | UPPER | TIME | 选中时默认 UPPER 遮罩 |
| point | Point | 交流 | COMPLETE | UPPER | TIME | |
| nod | Nod | 交流 | COMPLETE | HEAD | TIME | |
| shake_head | Shake Head | 交流 | COMPLETE | HEAD | TIME | |
| attack | Attack | 工作 | COMPLETE | CUSTOM（右臂） | TIME | |
| carry | Carry | 工作 | COMPLETE | UPPER | TIME | |
| throw_prepare | Throw Prepare | 工作 | COMPLETE | UPPER | TIME | |
| dance | Dance | 表演 | COMPLETE | FULL | TIME | |
| celebrate | Celebrate | 表演 | COMPLETE | UPPER | TIME | |
| bow | Bow | 表演 | COMPLETE | UPPER | TIME | |
| jump | Jump | 表演 | COMPLETE | FULL | TIME | |
| cheer | Cheer | 表演 | COMPLETE | UPPER | TIME | |
| idle / sit / meditate / hold_item_idle | … | 姿态 | PARTIAL | — | — | `STATIC_POSE`；保留图库，**不**作为 Spawn 预设可选项暴露 |
| graze / roar | … | 表演 | PARTIAL | — | — | 四足拓扑；CUSTOM 演员 |

**未实现（不暴露）：** 挖掘/放置/使用工具/搬运/叉腰/抱臂等概念图中的额外动作——本轮不凑数量。

持久化 ID **未重命名**。

---

## 3. UI 修改前后对比（D.2-B / E）

| 区域 | 之前 | 之后 |
|---|---|---|
| 预设选择器 | 按 `Purpose` 标签罗列 | 增加创作者分类筛选（移动/交流/姿态/工作/表演/自定义）+ 名称搜索；兼容项过滤 |
| 普通参数 | 权重在外，淡入淡出在 Advanced | **动作、部位、速度、循环、强度、淡入淡出**在普通区 |
| 高级参数 | 混合模式 + 通道 + 淡入淡出 | **混合模式、通道、详细遮罩**保留在折叠 Advanced |
| 实时提示 | 仅按 ActorId 取 feedback | 校验当前 Spawn 与播放头 Spawn 一致 |
| 独立窗口 | — | **未**新增 Dockspace；复用既有属性卡与目录 |

缩略图：**未**做每帧实体渲染；本轮采用紧凑分类列表（符合「缩略图非阻塞」）。

---

## 4. 默认混合配置（D.2-C / D）

| 场景 | 默认行为 |
|---|---|
| 新选 PERFORMANCE（如 Wave/Point） | `ActorPresetBinding.select` → `PoseScope.UPPER`（若骨架支持） |
| 路径行走 + 挥手 | 上肢 OVERRIDE + 路径步态腿部；**不**提示全身冲突 |
| 路径奔跑 | 复用既有 locomotion + 距离时钟（`run`） |
| 打开属性面板 | `reconcile(..., false)` **不**改数据 |
| 切换预设 | 不同 ID 生成新 binding；同 ID 保留已有配置；不静默删其他层 |

未为每种组合新增专用求值分支。

---

## 5. 预览（D.2-F）

| 项 | 状态 |
|---|---|
| 正式应用 vs 草稿 | 沿用 `ActorClipPropertyEditSession` live publish；取消/不提交不落盘 |
| 取消 Dirty / Undo | 既有 gesture 边界；本轮无新预览管线 |
| 工程/演员切换清理 | 既有 Runtime unbind / preview teardown |
| 缩略图管线 | **未引入** |

T18–T20：**CONTRACT / MANUAL_REQUIRED**（ImGui 取消手势需真机点按确认）。

---

## 6. 自动化验收

套件：`Phase28D2ActorActionPresetTest`（+ D1 补强）

| ID | 内容 | 等级 |
|---|---|---|
| T01 | 路径 + Wave，腿保留步态；不提示全身冲突 | BEHAVIOR |
| T02 | 双腿全权重 OVERRIDE 提示冲突 | BEHAVIOR |
| T03 | 零/部分/ADDITIVE/仅手臂不误报 | CONTRACT |
| T04 | 路径终点 speed≈0 不提示 | BEHAVIOR |
| T05 | 非人形骨架 grip 不 applied | BEHAVIOR |
| T06 | 同演员多 Spawn 播放头隔离 | CONTRACT |
| T07 | 真实持久化保留降级副预设 | BEHAVIOR |
| T08 | 降级仅用户交互；被动打开不改 | BEHAVIOR |
| T09/T13 | 稳定 ID + 分类筛选 | BEHAVIOR |
| T10/T11 | Run locomotion / 距离时钟 | BEHAVIOR |
| T12/T15 | PERFORMANCE 默认 UPPER | BEHAVIOR |
| T14/T16/T17 | 切换保留无关；打开面板被动 | BEHAVIOR |
| T21 | 诊断只读姿态不变 | BEHAVIOR |
| T22 | 自定义资产 → CUSTOM 分类 | CONTRACT |
| T18–T20 | 预览取消 Dirty | MANUAL_REQUIRED |

---

## 7. 性能（JVM 单测范围）

**限制：** 非游戏内帧；单线程 `ActorPoseEvaluator` 循环；无渲染/实体同步。

| 场景 | 实测 |
|---|---|
| poseEvaluate 等价 1 / 20 / 50 次 | **0.656 / 8.607 / 12.655 ms** |
| tipsForSpawn ×200（诊断开） | **1.000 ms** |
| 预设目录首次 / 重复分类 filter | **4.063 / 0.021 ms** |

诊断读取不二次求值；归因仅格式化已有 `ActorPoseFeedback`。未做无关性能重构。

---

## 8. 尚未实现 / 真机验收

**尚未实现**

- 概念图中的额外工作/姿态动作资产
- 选择器静态 PNG 缩略图资源管线
- 注视优先级系统、新 IK、道具状态机、多人关系（冻结至 D.3+）

**真机清单**

1. 路径行走中选 Wave：腿走、手挥，属性卡无全身步态冲突提示  
2. 全权重 Jump/全身 OVERRIDE + 路径：出现冲突提示  
3. 路径终点站立：冲突提示消失  
4. CUSTOM 演员启用握持：不显示「握持已生效」  
5. 同演员 Spawn A/B：播放头在 A、编辑 B → 显示「播放头不在当前片段内…」  
6. 分类筛选：交流仅 Wave/Point/Nod/Shake；移动含 Walk/Run  
7. 打开冲突工程：副预设仍在，ADDITIVE≤0.5，有加载警告；Ctrl+Z 可撤用户侧降级  
8. Advanced 折叠默认收起；淡入淡出在普通区  

---

## 9. 构建结果

执行：`.\gradlew.bat test build --rerun-tasks` → **BUILD SUCCESSFUL**（约 4m 26s）。

| 项 | 值 |
|---|---|
| 基线 tests | 3674（3671 pass / 3 skip） |
| 本轮结果 | **3690** tests，**0** failures，**0** errors，**3** skipped |
| 增量 | +16（D.2 套件 + D1 T01b/T12 补强等） |
| 基线 HEAD | `9189ae747ed37e6a94dfa542a0b51e73c8d9a84f` |
| 交付状态 | 工作区已完成；**待审查后按需分提交**（本轮未自动 push） |

---

## 10. 冻结边界确认

保持：C.2 快照、工程事务、E 路径核心、自动步态、混合引擎、快速姿态、旧 TransformClip、自定义/容器渲染、摄像机/音频、Sodium/Iris、FFmpeg、Timeline Schema、Archive v2。

**未做：** 新 IK、注视优先级、道具状态重构、新多人关系、动作状态机、独立 Actor Studio、强制 PoseClip 迁移、D.3.1。
