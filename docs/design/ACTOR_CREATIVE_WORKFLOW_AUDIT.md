# Actor Creative Workflow Audit — Phase 2.8-UX.0

**HEAD：** `f91d0f9d` · STRICT AUDIT · 无真机点击计数 → 复杂度标 **NOT_VERIFIED** / **MANUAL_REQUIRED**

---

## A. 片段体系（UX0-05）

| 类型 | 用户用途 | 创建入口 | 时间范围 | 父子 | 可移动/裁剪/重叠 | 独立属性 | 依赖 Spawn | Undo | 问题 |
|---|---|---|---|---|---|---|---|---|---|
| SPAWN | 出场/初始 TRS | 放置 / 右键 | 是 | 宿主嵌套区间 + 可选内嵌动画 | 是 | 是 | 自身 | 是 | 认知核心但过载 |
| TRANSFORM | 连续 TRS | **无生产 create** | 是 | track | 编辑若存在 | 有适配器路径 | 否 | 若有 | **BROKEN 创作闭环** |
| ANIMATION | 播骨骼动画 | 右键 / attach | 是 | track 或 spawn 内嵌 | 是 | 是 | 否/可 | 是 | 双挂载 |
| ACTION (Entity) | 瞬间事件/道具 | 右键 | 点或短窗 | track | 是 | 是 | 否 | 是 | 与 ACTOR_ACTION 易混 |
| STATE | 潜行等状态 | Spawn 区间创作 | 区间 | **spawn 子** | 区间编辑 | 经 spawn UI | 是 | 是 | |
| LOOK_AT | 注视 | Gizmo / 区间 / 右键 | 是 | **双：spawn 或 track** | 是 | 是 | 视模式 | 是 | 双模型 |
| DESPAWN | 退场 | 右键 | 是 | track | 是 | 有限 | 语义依赖 | 是 | |
| ACTOR_ACTION | 走跑等语义 | Track 按钮 / 画刷 | 区间 | 常 spawn 子 | 画刷规则 | 是 | 常是 | 是 | |
| ACTOR_POSE | 肢角覆盖 | Track / 区间 | 区间 | spawn 或 track | 是 | 是 | 常是 | 是 | LEGACY vs bone |
| ACTOR_ROUTE | 路径 | Path 工具 / 库 | 是 | track | 是 | 是 | 否 | 是 | 无右键创建 |
| ACTOR_RELATION | 相对关系 | 右键 | 是 | track | 是 | 是 | 否 | 是 | MIRROR/PASS 桩 |

**UI「子轨道」：** 非真实 `TimelineTrack` 子对象；`TimelineRenderer` behavior/spatial bands + `ActorBoneTimelineRows` / `ActorRootTimelineRows` 为视图展开。

**与用户五层映射建议（不改 Schema）：**

| 用户层 | 主要片段 |
|---|---|
| Presence | SPAWN、DESPAWN、Spawn TRS、（未来）TRANSFORM |
| Performance | ANIMATION、ACTOR_ACTION、ACTOR_POSE、ACTOR_ROUTE、预设 |
| Interaction | LOOK_AT、ACTOR_RELATION、Entity ACTION(道具) |

---

## B. 动画编辑真实流程（UX0-06）

**代码追踪路径：**

1. 创建/放置演员 → `ActorPlacementEditing.create`
2. 打开 Pose 工具或 Actors「动画」Tab → `ActorAnimationAssetPanel` / `EditorToolPropertyAdapter`
3. 创建或选择 `AnimationAsset` → `ActorAnimationAssetEditing.create*`
4. 绑定：`attach` → `EntityAnimationClip` **或** Spawn `boneAnimationId` / 内嵌
5. 选骨 → `ActorSelectionHub.selectBone` + `ActorBoneSelectionController`
6. 姿势/关键帧 → `ActorBoneGizmoController` / `ActorAnimationAuthoringService` / DopeSheet / Bone timeline rows
7. 预览 → 时间线播放 + 运行时控制器（MANUAL_REQUIRED 一致性）
8. 保存 → `TimelineModel.save` 触发 `AnimationAssetPersistence.saveToWorld`
9. 复用 → 多 clip 同 `animationId` + refcount
10. 独立化 → `makeIndependent` / `makePresetIndependent`
11. 退出 → `ActorAnimationEditingLifecycle.cancelTransientWork`（Hub 切演员时）

**问题：**

| 问题 | 证据 | 等级 |
|---|---|---|
| 编辑对象是「素材」还是「片段」不清晰 | 双挂载 + 双面板入口 | WORKFLOW P2 |
| 独立化可发现性弱 | 仅资产编辑路径 | UI P3 |
| 退出是否丢草稿 | Lifecycle cancelTransientWork | STATE P2；MANUAL_REQUIRED |
| 点击/模式切换次数 | 未真机计量 | NOT_VERIFIED |

**建议简化（设计，不实施）：** 单一「编辑此演员当前动画」入口；明确 Shared vs Independent 徽章；退出前提示未提交草稿。

---

## C. 路径 / 动作 / 交互工作流（UX0-07）

| ID | 工作流 | 创建 | 编辑 | 目标选择 | 场景反馈 | 时间线 | 预览 | 改删 | Undo | 保存 | 导出 | 缺口 |
|---|---|---|---|---|---|---|---|---|---|---|---|---|
| A | 沿路径走 | Path 工具 / 库 | PathEditing / Route 适配器 | — | 路点 | Route clip | 播放 | 是 | 是 | 是 | 是 | 右键无创建；步态间接 |
| B | 动作预设 | 预设 UI / 画刷 | SpawnPreset / Action | — | 有限 | Action 区间 | 播放 | 是 | 是 | 是 | 是 | 多入口 |
| C | 自定义骨骼动画 | 见 §B | 见 §B | 骨骼 | gizmo | bone rows | 播放 | 是 | 是 | 世界库 | 快照 | 素材/片段混淆 |
| D | 互视演员 | Look gizmo / 属性目标 | LookAt | 实体 ID | marker | Look clip/区间 | 播放 | 是 | 是 | 是 | 是 | 双存储 |
| E | 视相机/点 | Look 模式 / LOOK_AT_CAMERA | LookAt | 相机/世界点 | marker | 是 | 播放 | 是 | 是 | 是 | 是 | |
| F | 手持物品 | Entity Action / 事件 | Action+Prop sampler | 道具 | 握持约束 | Action/事件 | 播放 | 是 | 是 | 是 | 是 | **无 Hand IK** |
| G | 道具交互 | ATTACH/SWITCH/THROW | 同上 | — | 有限 | 是 | MANUAL | 是 | 是 | 是 | 是 | 完整度 MANUAL |
| H | 多演员协同 | 组命令 / 各自轨道 | GroupTimeline | 成员 | 组放置 | 多轨 | 播放 | 是 | GroupEdit | 是 | 是 | 克隆无轨 |

---

## D. 创作场景闭环（UX0-09）

证据等级：`CODE` = 调用链存在 · `TEST` = 有自动化 · `MANUAL_REQUIRED` = 需真机

| 场景 | 步骤（代码期望） | 面板/模式 | 闭环? | Undo | 缺陷 | 证据 |
|---|---|---|---|---|---|---|
| S01 创建玩家并放置 | create → PlacementController | Actors + 世界 | 是（码） | 是 | f91d0f9 真机过 | CODE+TEST+MANUAL |
| S01b 已有演员再放置 | beginPlace → `place`（可能 nextFreeSpawnStart） | Actors + 世界 | 部分 | 是 | 无反馈/不跳播放头（UX-P01） | CODE；真机连点 |
| S02 克隆并分设外观 | cloneActor → 再放置 → appearance | Actors | **半闭环** | 克隆是 | **克隆无轨道** | CODE |
| S03 定时出现消失 | Spawn 范围 ± Despawn | Spawn 属性 / 菜单 | 部分 | 是 | 退场语义易混 | CODE |
| S04 A→B 行走 | Path → attach Route | Path 工具 | 是（码） | 是 | — | CODE；MANUAL 手感 |
| S05 内置动作 | 预设 / Action | Spawn / 画刷 | 是（码） | 是 | 入口多 | CODE |
| S06 自定义骨骼动画 | §B 全链 | Pose + 动画 Tab | 部分 | 是 | 入口/共享语义 | CODE+TEST 资产；MANUAL 编辑 |
| S07 共享同一动画 | 同 animationId | 资产面板 | 是（码） | 是 | 用户不知共享副作用 | CODE C.1 |
| S08 独立化其一 | makeIndependent | 资产编辑 | 部分 | 是 | 可发现性 | CODE C.1 |
| S09 手持道具 | ATTACH_PROP / 事件 | Action / Event | 部分 | 是 | 非 IK | CODE |
| S10 互相注视 | 两 LookAt 目标互指 | Look 工具 | 部分 | 是 | 双存储 | CODE；MANUAL |
| S11 保存恢复 | TimelineModel.save / load | 工程 | 部分 | N/A | Format v2 资产世界侧 | CODE C.0/C.1 |
| S12 导出视频 | ExportTimelineSnapshot + bind | 导出 | 部分 | N/A | EXPORT-GAP；描边导出已跳过 | CODE；MANUAL |

---

## E. 参数面要点（UX0-08 摘要）

| 区域 | 观察 | 建议（不实施） |
|---|---|---|
| Actor 工程属性 | 身份/外观/资产/组操作混一页 | 按 Actor / Assets 折叠色块 |
| Spawn 属性 | TRS + 预设 + 区间导航 + 诊断入口堆叠 | Presence vs Performance 分组 |
| EditorTool 属性 | 几乎第二套「动画工作台」 | 工具只留场景操作；库进素材 |
| Animation 适配器 | blend/clock 偏高级 | ADVANCED 折叠 |
| Relation | 展示未实现类型 | HIDE 或禁用 + 说明 |
| 中英混用 | 代码异常中文；i18n 键齐全处较好 | UX.3 统一 |

完整逐控件表体量大；实施 UX.1 时按适配器逐文件展开。本轮以分组与重复为主。

---

## F. 交互性能与反馈（UX0-10）

| 检查项 | 结论 | 证据 |
|---|---|---|
| 打开演员面板卡顿 | NOT_VERIFIED | 无 profiling |
| 属性每帧构造 | 风险：ImGui 每帧 render* | 代码结构；需测量 |
| 诊断扫描 | `ActorsPanel` Tab 内 scan | 可能同步重；MANUAL |
| 皮肤/模型重复加载 | C.1 有路径解析；缓存深度 NOT_VERIFIED | |
| 导出时描边顶点爆炸 | **已修** | SelectionOutline / JointSeam skip if exporting |
| 滑条延迟反馈 | NOT_VERIFIED | |

区分：真实性能 / 状态同步 / 反馈 / 纯视觉 — 本轮无 P0 性能新证；导出描边属已修复历史 P1。


---

## Phase 2.8-F.0/F.1 审计更新

1. **创作心智闭环已打通**：
   - `EntitySpawnClipPropertyAdapter` 顶部接入 `ActorPropertyBreadcrumb`，并新增「演出内容（Performance Content）」导航卡，将移动路径、动作动画、注视目标、道具、声音事件、演员关系六大创作意图收敛到出场属性中，避免用户先猜测底层片段类型。
   - 卡片明确区分所有权（动作/注视归属当前 Spawn；路径/道具/声音/关系为演员轨道上的独立片段），且不复制任何子编辑器。
2. **独立声音事件闭环已补齐**：
   - 复用已有的 `EntityActionClip(ActionType.PLAY_SOUND)`、`ActorEventSources.collect`、`ActorAnimationEventEffects.dispatch` 与 `ActorAnimationSoundExport.collect`。
   - 新增 `ActorTrackClipAuthoringService.createSoundEvent` 与 `EntityActionClipPropertyAdapter` 的 `PLAY_SOUND` 编辑表单（含 11 种常用 Minecraft 音效中文预设、自定义 Sound ID、触发时间、音量、音调），无需创建骨骼动画即可直接添加演出声音。
3. **双手握持上下文提示已补齐**：
   - `ActorGripControls` 在非 `BOTH_HANDS` 槽位下明确提示切换至「双手」以展开握持 IK 参数（`gripEnabled`、`gripWeight`、`rightGrip`、`leftGrip`、`elbowPole`）。
4. **验收期间新增功能回归结论（PRE-01～PRE-04）**：
   - **PRE-01**：修复了 `GlobalAnimationPackStore.syncInto` 在 C.2 `ProjectAssetViews` 激活时可能写入快照视图的隐患，并改为注册深拷贝；`installPack` 增加文件名规范化与路径穿越防线。
   - **PRE-02**：群组 3D Gizmo 三种旋转模式、实时跟随、关系驱动成员隔离与单步原子 Undo/Redo 回归通过。
   - **PRE-03**：`ActorSurfaceFollowEvaluator` 无状态 5 点空间采样确保随机 Seek、预览与导出高度完全一致。
   - **PRE-04**：Gizmo 双 Pass X-Ray 渲染位于 `"Gizmo"` 阶段（导出自动过滤）；单演员与群组头顶名称标签开关完整持久化并即时同步。
