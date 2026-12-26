# Actor Function Inventory — Phase 2.8-UX.0

**审计 HEAD：** `f91d0f9dd1caec3e4995af8c5cb2e78b5ab95719`  
**对照基线：** `0ecc78dd7758a8cb56467cbc7d44a41191ec1a1c`（相差 1 commit：放置直立 yaw-only）  
**性质：** STRICT AUDIT — 功能存在性与入口盘点，非真机验收替代

成熟度说明：

| 等级 | 含义 |
|---|---|
| COMPLETE | UI + 生产调用链 + Undo/持久化证据齐全；真机未跑则另标 MANUAL_REQUIRED |
| PARTIAL | 主路径可用，但有缺口、双模型或未实现子类型 |
| BROKEN | 入口可达或明确拒绝/桩实现 |
| UNREACHABLE | 代码存在但正常启动不可达 |
| DUPLICATE_ENTRY | 多入口编辑同一能力 |
| LEGACY | 旧模型仍存活，被新路径部分替代 |
| NOT_VERIFIED | 代码存在但本轮无法证明运行结果 |

---

## 1. Actor（身份与外观）

| ID | 名称 | UI 入口 | 生产类/方法 | 数据所有者 | Undo | 保存 | 导出 | 重复入口 | 成熟度 | 限制 / 证据 |
|---|---|---|---|---|---|---|---|---|---|---|
| F-ACT-01 | 创建演员 | Actors 面板「创建」→ 放置预览 | `ActorProjectPropertyAdapter.createActorAndTrack` → `ActorPlacementController.startPlacement` → `ActorPlacementEditing.create` | `ActorRegistry` + `ActorTrack` + `EntitySpawnClip` | Place actor `StateChangeCommand` | 是 | 是 | Selector 回退路径 | COMPLETE | 需右键放置；MANUAL_REQUIRED |
| F-ACT-02 | 删除演员 | 列表右键/按钮 | `ActorDeletionService` → `DeleteActorCommand` | Registry + tracks | 是 | 是 | N/A | — | COMPLETE | C.1 已加固；MANUAL_REQUIRED |
| F-ACT-03 | 克隆演员 | 列表右键「克隆」 | `ActorProjectEditing.cloneActor` | 仅 Registry 新身份 | Clone actor 命令 | 是 | 是 | — | PARTIAL | **不创建时间线轨道**；需再放置 |
| F-ACT-04 | 重命名 | 属性/列表 | `ActorPropertyEditing.rename` | Actor | 是 | 是 | 是 | — | COMPLETE | |
| F-ACT-05 | 改类型 | 属性 | `ActorPropertyEditing.changeType` + `ActorRigCompatibility.canChangeType` | Actor + 兼容门控 | 是 | 是 | 是 | — | COMPLETE | C.1 CUSTOM 修复 |
| F-ACT-06 | 分组 CRUD | 工程列表 Groups | `ActorProjectEditing` / `ActorGroupPropertyAdapter` | `ActorGroup` | 是 | 是 | 是 | 工程适配器也有组操作 | DUPLICATE_ENTRY | |
| F-ACT-07 | 组队形放置 | 组操作 | `ActorGroupTimelineCommandService.placeGroup*` | Spawn TRS | `ActorGroupEditCommand` | 是 | 是 | — | COMPLETE | UX0 后 pitch 强制 0 |
| F-ACT-08 | 皮肤 | 选中演员外观 | `ActorAppearanceEditing` / 皮肤路径 | Actor skin | 是 | 世界皮肤文件 | 导出快照 | — | PARTIAL | Format v2 不嵌入；C.2 |
| F-ACT-09 | 自定义模型/骨架 | 项目适配器资产区 | `BbModelAssetEditing` / `CustomRigLibrary` / `CustomModelLibrary` | 世界共享库 | 导入命令 | 是 | 导出绑定 | 无独立「模型库」窗 | PARTIAL | 无独立 Model Library 面板 |
| F-ACT-10 | 外观体型/风格 | 属性 / RigProfile | `ActorAppearanceEditing` / `RigProfileStylePropertyUI` | Actor style | 是 | 是 | 是 | — | PARTIAL | MANUAL_REQUIRED |

## 2. Presence（出场与空间）

| ID | 名称 | UI 入口 | 生产类/方法 | 数据所有者 | Undo | 保存 | 导出 | 重复入口 | 成熟度 | 限制 |
|---|---|---|---|---|---|---|---|---|---|---|
| F-PRE-01 | 创建并首次放置 | 创建后右键世界 | `ActorPlacementController` → `ActorPlacementEditing.create` | 新 Track+Spawn | 是 | 是 | 是 | — | COMPLETE | yaw-only；f91d0f9 真机过 |
| F-PRE-02 | 添加出场（面板「放置」） | 列表放置 / Hub PLACE | `ActorPickController` → `ActorPlacementEditing.place` | **新** Spawn；不改旧段 | 是 | 是 | 是 | 文案仍叫放置 | PARTIAL | 自动追加缺反馈（UX-P01）；d141a16 |
| F-PRE-03 | 相机处添加出场 | 属性「放置到相机」 | `placeActorAtCamera` → `place` | 新 Spawn | 是 | 是 | 是 | F-PRE-02 | DUPLICATE_ENTRY | 同 place 语义 |
| F-PRE-03b | 调整位置 | 无主按钮；Gizmo/属性/`relocate` | `ActorPlacementEditing.relocate` | 改当前可编辑片段 | 是 | 是 | 是 | 与 F-PRE-02 易混 | PARTIAL | API 有、UI 弱（UX0-P3-07） |
| F-PRE-04 | 出场窗口 | Spawn 时间范围 | `EntitySpawnClip` + Spawn 适配器 | Spawn | Gesture/session | 是 | 是 | — | COMPLETE | |
| F-PRE-05 | 退场 | Despawn 片段 / 出场结束 | `EntityDespawnClip` 上下文菜单 | Track clip | `AddEntityClipCommand` | 是 | 是 | 依赖 Spawn 存在语义 | PARTIAL | 与 Spawn 时间窗关系易混淆 |
| F-PRE-06 | 位置/旋转/缩放 | Gizmo / LiveTransform / Spawn 属性 | `ActorGizmoController` / `ActorTransformEditSession` / Spawn 适配器 | Spawn（常） | Transform session | 是 | 是 | **三入口** | DUPLICATE_ENTRY | Gizmo 注释写 TransformClip 但多写 Spawn |
| F-PRE-07 | TransformClip 连续运动 | （应有） | `EntityTransformClip` + Sampler | Track clip | 编辑 session 若已有 | 是 | 若工程含有 | 菜单「Transform」= `openTransformInspector` **不创建** | BROKEN / LEGACY | **无生产 create 路径**（仅测试 `new`） |

## 3. Performance（表演）

| ID | 名称 | UI 入口 | 生产类/方法 | 数据所有者 | Undo | 保存 | 导出 | 重复入口 | 成熟度 | 限制 |
|---|---|---|---|---|---|---|---|---|---|---|
| F-PRF-01 | 动作预设 | Spawn 预设 UI / 画刷 | `ActorSpawnPresetPropertyUI` / `ActorAnimationAssetEditing.applyPreset` / `ActionBrushState` | Spawn presets + `ActorActionClip` | 是 | 是 | 是 | 轨道按钮 + 画刷 + 组预设 | DUPLICATE_ENTRY | |
| F-PRF-02 | 语义动作片段 | Track 属性 ACTION / 画刷 | `ActorActionClip` + `TimelineActionPaintHandler` | Spawn 区间或 track | 是 | 是 | 是 | 与 EntityAction 并列 | PARTIAL | 双存储模型 |
| F-PRF-03 | 骨骼动画资产 | Actors「动画」Tab + Pose 工具属性 | `ActorAnimationAssetPanel` / `ActorAnimationAssetEditing` | `AnimationAssetLibrary` | Asset commands | 世界库 | 导出快照 | **双入口同面板** | DUPLICATE_ENTRY | C.1 共享库语义 |
| F-PRF-04 | 绑定到片段/出场 | 资产面板 Attach / Spawn bone id | `attach` / `EntitySpawnClip.setBoneAnimationId` | Clip / embedded | 是 | 是 | 是 | Spawn 内嵌 vs track ANIMATION | PARTIAL | 用户难区分素材/片段 |
| F-PRF-05 | 关键帧编辑 | Pose 工具 + Dope + 骨骼行 | `ActorBoneGizmoController` / `ActorAnimationAuthoringService` / `ActorBoneTimelineRows` | Asset keys | Pose/Keyframe cmds | 是 | 是 | 属性面板骨骼数值 | COMPLETE | MANUAL_REQUIRED 手感 |
| F-PRF-06 | 动画独立化 | 资产编辑 `makeIndependent` | `ActorAnimationAssetEditing.makeIndependent` | 新资产 + 重绑 | 是 | 是 | 是 | — | PARTIAL | 可发现性弱 |
| F-PRF-07 | 混合/时钟 | Animation 适配器 | `ActorAnimationBlendPropertyUI` | Animation clip | Gesture | 是 | 是 | — | PARTIAL | 高级参数多 |
| F-PRF-08 | 旧 PoseClip 肢角 | Pose 适配器 | `ActorPoseClip` | Clip / spawn interval | 是 | 是 | 是 | 与骨骼 Pose 工具重叠 | LEGACY | |
| F-PRF-09 | 路径行走 | Path 工具 + 库 Tab | `ActorPathController` / `ActorPathEditing.attach` → `ActorRouteClip` | Route clip + library | 是 | 是 | 是 | 库 CRUD vs 工具编辑 | COMPLETE | 上下文菜单无 Route 创建 |
| F-PRF-10 | 步态 | Spawn 预设 / gait UI | `ActorRouteGait` / `ActorJointGait` | 运行时 + preset | 随预设 | 是 | 是 | — | PARTIAL | 非独立片段；MANUAL_REQUIRED |
| F-PRF-11 | 动画事件 | `ActorAnimationEventPanel` | events on animation | Clip events | 是 | 是 | SFX/道具 | — | PARTIAL | |

## 4. Interaction（交互）

| ID | 名称 | UI 入口 | 生产类/方法 | 数据所有者 | Undo | 保存 | 导出 | 重复入口 | 成熟度 | 限制 |
|---|---|---|---|---|---|---|---|---|---|---|
| F-INT-01 | 注视（世界/相机/实体） | Look gizmo + Spawn 区间 + 上下文菜单 | `ActorLookAtGizmoController` / `ActorLookAtEditSession` / `EntityLookAtClip` | **Spawn lookTargets 或 track LookAt** | 是 | 是 | 是 | 双存储 | PARTIAL | 创作心智负担高 |
| F-INT-02 | 注视标记拖拽 | 场景 marker | `MarkerDragController` | LookAt | session | 是 | 是 | — | COMPLETE | MANUAL_REQUIRED |
| F-INT-03 | 关系约束 | 上下文 Relation | `ActorRelationClip` + `ActorRelationTimeResolver` | Clip | 是 | 是 | 部分类型 | — | PARTIAL | **MIRROR / PASS_OBJECT 桩**（属性拒绝 / runtime 诊断） |
| F-INT-04 | 道具附着/切换/投掷 | Entity Action + 动画事件 | `EntityActionClip` ATTACH_* / `ActorPropTimelineSampler` / `ActorHandGripConstraint` | Action + events | 是 | 是 | 是 | — | PARTIAL | **无经典 Hand IK**；握持约束 |
| F-INT-05 | 实体瞬间动作 | 上下文 Entity Action | `EntityActionClip` | Track | AddEntityClip | 是 | 是 | 与 ACTOR_ACTION 语义易混 | PARTIAL | |
| F-INT-06 | 组协同预设/路径 | 组命令 | `ActorGroupTimelineCommandService` | 多 track | GroupEdit | 是 | 是 | — | PARTIAL | MANUAL_REQUIRED |

## 5. Assets（素材）

| ID | 名称 | UI 入口 | 生产类/方法 | 成熟度 | 限制 |
|---|---|---|---|---|---|
| F-AST-01 | 动画资产库 | Actors Animation Tab / Pose 工具 | `AnimationAssetLibrary` + Panel | DUPLICATE_ENTRY | 世界共享；Format v2 不入包 |
| F-AST-02 | 路径库 | Actors Paths Tab | `ActorPathLibrary` + `ActorPathLibraryPanel` | COMPLETE | |
| F-AST-03 | 自定义 Rig/Model | 演员资产区导入 | Custom*Library + BbModel | PARTIAL | 无独立浏览器 |
| F-AST-04 | 皮肤文件 | 外观 | SkinTextureManager | PARTIAL | C.2 嵌入 |
| F-AST-05 | 姿势画廊 | Pose 工具 | `ActorPoseGallery` / SavedPose | PARTIAL | |

## 6. 预览 / 诊断 / 系统

| ID | 名称 | UI 入口 | 生产类/方法 | 成熟度 | 限制 |
|---|---|---|---|---|---|
| F-SYS-01 | 场景点选演员 | Actor 工具 + LMB | `ActorPickController` → Hub | COMPLETE | |
| F-SYS-02 | 选择描边/接缝 | 自动 | `ActorSelectionOutline` / `PlayerJointSeam` | COMPLETE | 导出时跳过（防溢出） |
| F-SYS-03 | 工程诊断 | Actors Diagnostics Tab | `ActorProjectDiagnostics.scan` | COMPLETE | C.1 分类 |
| F-SYS-04 | 运行时诊断 | 片段属性内 | `ActorRuntimeDiagnosticsUI` | PARTIAL | 与工程诊断职责重叠 |
| F-SYS-05 | 保存工程 | 工程保存 | `TimelineModel.save` + registry/path/anim/rig/model | PARTIAL | 资产世界侧；C.2 |
| F-SYS-06 | 视频导出含演员 | 导出 | `ExportTimelineSnapshot` + `ActorRuntimeController.bind` | PARTIAL | C0-EXPORT-GAP / G；MANUAL_REQUIRED |
| F-SYS-07 | ActorSelectorPanel | （设计为工程 Tab） | `ActorSelectorPanel` | UNREACHABLE | Bootstrap 恒注册 ProjectAdapter |

---

## 统计（本清单）

| 成熟度 | 约计 |
|---|---|
| COMPLETE | 14 |
| PARTIAL | 18 |
| DUPLICATE_ENTRY（兼） | 8 |
| BROKEN / LEGACY | 2 |
| UNREACHABLE | 1 |
| NOT_VERIFIED（需真机） | 贯穿 MANUAL_REQUIRED 项 |

**说明：** DUPLICATE_ENTRY 可与 COMPLETE/PARTIAL 并存（能力可用但入口冗余）。


---

## Phase 2.8-F.0/F.1 增量更新（基线 `a5239719` + F.1 实施）

| ID | 名称 | 分类 | 当前主要入口 | 快捷入口 | 所需选中 / 条件 | 执行命令 / Undo | 状态 |
|---|---|---|---|---|---|---|---|
| F-ACT-11 | 头顶名称显示开关 | PRIMARY | 演员属性「显示头顶名称」/ 演员组「全组显示头顶名称」 | — | 选中演员或演员组，暂停态 | `StateChangeCommand` / 是 | COMPLETE |
| F-PRE-06 | 沿实体方块表面移动（贴地） | PRIMARY | 演员轨道「沿实体方块表面移动（贴地）」/ 演员组「全组沿实体方块表面移动（贴地）」 | — | 选中轨道或演员组，暂停态 | `StateChangeCommand` / `ActorGroupEditCommand` / 是 | COMPLETE |
| F-PER-01 | 出场演出内容总览导航 | PRIMARY | 选中 Spawn 片段 → 属性面板「演出内容」卡片 | — | 选中 Spawn 片段 | 复用 `ActorTrackClipAuthoringService` / 是 | COMPLETE |
| F-SND-01 | 独立演出声音事件（无需骨骼动画） | PRIMARY | Spawn「演出内容 → 声音事件 +」或 演员轨道「添加声音事件」 | 选中 `EntityActionClip(PLAY_SOUND)` 编辑触发时间/常用音效/音量/音调 | 播放头在 Spawn 内（Spawn Hub 会自动钳入），非锁定/静音 | `AddEntityClipCommand` + `ActorClipPropertyEditSession` / 是 | COMPLETE |
| F-SND-02 | 动画内部循环声音事件 | ADVANCED | 动画资产库「预设音效」或动画事件面板 | — | 选中 `AnimationAsset` | `ActorAnimationAssetEditing.changeSoundMarker` / 是 | COMPLETE |
| F-PRP-02 | 双手握持参数 (`BOTH_HANDS`) | PRIMARY | 选中道具事件 → 槽位切「双手」→ `ActorGripControls`（非双手时显示上下文切换提示） | — | 选中 `ATTACH_PROP`/`SWITCH_PROP` | `ActorClipPropertyEditSession` / 是 | COMPLETE |
| F-REL-02 | MIRROR 与 PASS_OBJECT 关系 | PRIMARY | Spawn「演出内容 → 演员关系 +」或 轨道「添加关系」→ 选 `MIRROR`/`PASS_OBJECT` | `PASS_OBJECT` 一键生成双轨道具交接事件 | 播放头在 Spawn 内 | `AddEntityClipCommand` + `StateChangeCommand` / 是 | COMPLETE |
| F-GRP-02 | 演员组批量新建 / 模板克隆 / 级联删除 | PRIMARY | 演员组属性「成员管理」与底部删除确认 | — | 选中演员组，暂停态 | `ActorProjectEditing` / 是 | COMPLETE |
| F-GRP-03 | 演员组时间线复合轨 + 双击钻入 + 组关键帧 + 3D 整组 Gizmo | PRIMARY | 主时间线默认 1 行复合组轨（`◆` 打帧 / 拖拽平移 / 右边缘调时长 / 双击钻入隔离视图）；3D 视口支持编队转向/各自自转/仅公转 | 属性面板「时间线整组控制」 | 选中演员组，暂停态 | `ActorGroupEditCommand` / 是 | COMPLETE |
| F-PCK-01 | 跨人形全局动作包（`.dirpack`） | PRIMARY | 动画资产库「将当前演员动作保存为动作包」「导入动作包」（支持安装至全局库） | — | 暂停态（未选中资产亦可达） | `GlobalAnimationPackStore` + `AnimationPackIO` / C.2 快照隔离 | COMPLETE |
