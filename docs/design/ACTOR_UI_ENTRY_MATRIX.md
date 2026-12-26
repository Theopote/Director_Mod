# Actor UI Entry Matrix — Phase 2.8-UX.0

**基线：** `d141a166` · **Audit only** · 目标架构见 `ACTOR_UI_INFORMATION_ARCHITECTURE_PROPOSAL.md`；放置三操作见 UX0-15

---

## 1. 选择与属性上下文所有者

| 所有者 | FQCN | 关键 API | 拥有状态 | 备注 |
|---|---|---|---|---|
| ActorSelectionHub | `com.director.ui.actor.selection.ActorSelectionHub` | `selectActor` / `selectWholeActor` / `selectBone` / `clearSelection` / `beginPlace` | `currentActorId`、PLACE、`pendingActor` | 广播时间线轨道、`SelectionManager`、gizmo/bone/look-at |
| SelectionManager | `com.director.ui.selection.SelectionManager` | `selectActor` / `clearSelection` | `SelectionType.ACTOR` | UI 选择总线 |
| PropertyContextService | `com.director.ui.properties.PropertyContextService` | `inspectActorObject` / `getActorInspection` / `inspectActorInterval` / `onTimelineSelectionChanged` / `onToolActivated` / `clear` | TOOL / TIMELINE / WORLD / NONE + `actorInspection` | `PropertiesPanel` 优先 actorInspection |
| BoneSelection | `ActorBoneSelectionController` | `activate` / `selectBone` / `deactivate` | 活动骨骼集 | Pose 工具 |
| LookAtSelection | `ActorLookAtSelectionContext` | `setActiveLookAtClip` | 活动注视片段 | Hub clear 时清理 |
| KeyframeSelection | `ActorKeyframeSelection` | `clear` … | 关键帧选择 | 整演员选择时清理 |
| PathLibrarySelection | `ActorPathLibraryPanel` | `selectedPathFor` | 面板局部 | **未进入 Hub** |

### Selection Context Matrix（入口 → 结果）

| 入口 | 输入 | Hub / SelectionManager | PropertyContext | 场景高亮 | 属性面板倾向 |
|---|---|---|---|---|---|
| 演员列表选演员 | Actor UUID | `selectActor` + `inspectActorObject`（适配器侧） | actorInspection=Actor | Outline | Actor 工程属性 |
| 世界点选 | preview entity | `selectWholeActor` | 经 SelectionManager 联动 | Outline + gizmo | 常为 Actor / LiveTransform（工具） |
| 选骨骼 | boneId | `selectBone` → 可切 Pose 工具 | 骨骼属性优先 | Bone gizmo | Bone / Dope |
| 时间线选轨道 | ACTOR track | Hub 对齐演员 | TIMELINE 轨道适配器 | 依赖工具 | ActorTrackPropertyAdapter |
| 时间线选片段 | EntityTimelineClip | 可能保留演员 | TIMELINE 片段适配器；清 actorInspection | 片段相关 | 对应 *ClipPropertyAdapter |
| 选 Spawn 子区间 | interval | PCS `inspectActorInterval` | 区间适配器 | Coordination 导航 | Look/State/Action/Pose 区间 |
| 取消选择 | — | `clearSelection` | 可 clear | 无 | 空/默认 |
| PLACE 模式（添加出场） | pending Actor | `beginPlace` → 提交 `place` | 放置中 | 预览实体 | 成功无跳播放头（UX-P01） |
| Undo/Redo 后选择 | — | **NOT_VERIFIED** 全路径 | 可能残留 | MANUAL_REQUIRED | 风险：旧引用 |
| 删演员后 | — | Hub/registry 校验 | `getActorInspection` 校验 registry | 应清除 | C.1 有校验，真机 MANUAL_REQUIRED |

**冲突风险：** Hub、TimelineModel.selection、SelectionManager、PCS.actorInspection、工具上下文五套信号并存；仲裁在 PCS，但路径库选择游离。

---

## 2. 面板与打开路径

| 面板 / 表面 | FQCN | 打开入口 | 编辑对象 | 命令/Undo | 重复职责 | 可达性 |
|---|---|---|---|---|---|---|
| Actors 宿主 | `ActorsPanel` | View 切换 / Dock / StatusBar ACTOR 域 | Tab 容器 | — | — | 可达 |
| 工程列表 | `ActorProjectPropertyAdapter` | Actors「项目」Tab；属性 inspect Actor | Registry 演员/组/外观/资产 | Property/Project/Appearance/Placement/Deletion/Group | **主入口** | 可达 |
| ActorSelector | `ActorSelectorPanel` | 仅当无 ACTOR_PROJECT 适配器 | 列表 CRUD | Placement / rename | 与工程适配器重叠 | **UNREACHABLE**（Bootstrap 恒注册适配器） |
| 动画工作台 | `ActorAnimationAssetPanel` | Actors「动画」Tab | AnimationAssetLibrary | Asset commands | Pose 工具内再嵌一次 | 双入口 |
| 路径库 | `ActorPathLibraryPanel` | Actors「路径」Tab | Path library | `ActorPathEditing` | Path 工具编辑 | 可达 |
| 诊断 | `ActorsPanel.renderSceneDiagnostics` | Actors「诊断」Tab | 只读扫描 | 无 | 与 RuntimeDiagnostics 重叠 | 可达 |
| Properties | `PropertiesPanel` | 常驻；优先级：RootKey → KeySelection → actorInspection → TOOL/TIMELINE | 当前上下文 | 各适配器 | — | 可达 |
| Toolbar 演员模式 | `ToolbarPanel.layoutActorModes` | 常驻 | 工具/gizmo 模式 | `onToolActivated` | — | 可达 |
| Timeline | `TimelinePanel` + actor rows | 时间线窗 | 轨道/片段/骨骼行 | Timeline + authoring | 片段创建与 Track 适配器重复 | 可达 |

---

## 3. 属性适配器

| 适配器 | 触发 | 编辑内容 | Undo | 重叠 |
|---|---|---|---|---|
| ActorProjectPropertyAdapter | Actor / ACTOR_PROJECT | 身份、外观、自定义资产、放置/克隆/删除、组 | 见功能清单 | — |
| ActorGroupPropertyAdapter | ActorGroup | 成员/队形 | ProjectEditing | 工程适配器组区 |
| ActorTrackPropertyAdapter | ACTOR track | 名称静音锁定；创建片段；路径运动 UI | Track cmds + Authoring | 时间线右键菜单 |
| EntitySpawnClipPropertyAdapter | Spawn | TRS/时间/可见；预设；区间导航 | Clip gesture | Gizmo / LiveTransform |
| EntityAnimationClipPropertyAdapter | Animation clip | id/loop/speed/blend/events | Gesture + EventPanel | AssetPanel 绑定 |
| EntityLookAtClipPropertyAdapter | LookAt | 注视参数 | Gesture / LookAt session | Look gizmo |
| ActorActionClipPropertyAdapter | Action | 类型/强度 | Gesture | 画刷 / EntityAction |
| ActorPoseClipPropertyAdapter | Pose clip | 肢角覆盖 | Gesture | Bone Pose 工具 |
| ActorRouteClipPropertyAdapter | Route | 速度/循环/路点 | Route session | Path 工具 |
| ActorRelationClipPropertyAdapter | Relation | 目标/类型 | Gesture | — |
| EditorToolPropertyAdapter | 活动演员工具 | Gallery、资产、骨骼、Dope、路径、注视、LiveTransform | 委托各服务 | **与 Actors 多 Tab 大面积重叠** |

Bootstrap：`PropertyAdapterBootstrap.initialize`。

---

## 4. 场景控制器

| 控制器 | 触发 | 数据 | Undo |
|---|---|---|---|
| ActorPlacementController | 新建放置 | 新 Actor+Track+Spawn | Place actor |
| ActorPickController | 点选 / PLACE 添加出场 | 选择 / **`place` 新 Spawn** | Hub / place |
| ActorGizmoController | Select 工具 TRS | 常写 Spawn | TransformEditSession |
| ActorBoneGizmoController | Pose 工具 | 骨骼/关键帧 | Pose/Keyframe cmds |
| ActorPathController | Path 工具 | Draft / Route | PathEditing |
| ActorLookAtGizmoController | Look 模式 | LookAt | LookAtEditSession |
| MarkerDragController | 拖注视点 | LookAt 目标 | LookAt session |

Tick：`DirectorScreen` 约 1042–1060 行驱动更新。

---

## 5. 工具

| Tool ID | 类 | 属性面 |
|---|---|---|
| actor_select | ActorSelectTool | LiveTransform；Look 时注视 |
| actor_pose | ActorPoseTool | Gallery / assets / bones / dope |
| actor_path | ActorPathTool | 路径绘制 |

---

## 6. 菜单与时间线创作

| 表面 | 动作 | 代码 |
|---|---|---|
| 菜单 → 时间线 | 添加空演员轨道 | `TimelineCommandsImpl.addActorTrack` |
| 时间线右键 ACTOR | Spawn / 各类片段 / Relation / Transform 检查器 | `TimelineContextMenuFactory` + `ActorTrackClipAuthoringService` |
| 注意 | 「Transform」→ `openTransformInspector` | **不** `new EntityTransformClip` |
| 工程列表右键 | 放置、克隆、删除、编辑 | ProjectAdapter |

---

## 7. 重复入口分类（UX0-03）

| 候选项 | 类型 | 建议 | 理由 |
|---|---|---|---|
| ActorSelectorPanel | D 旧兼容 / E 死入口 | REMOVE_UI（后续） | 正常启动不可达；保留适配器主路径 |
| AnimationAssetPanel ×2 | B 入口重复 | MERGE | Actors Tab 与 Pose 工具各嵌一次 |
| 变换：Gizmo + LiveTransform + Spawn 属性 | B + C | KEEP 快捷 + MERGE 主入口到 Presence | 能力同一；需单一权威 |
| 注视：Gizmo + 适配器 + 菜单 | B + F 双存储 | MERGE 存储叙事 + KEEP 场景快捷 | Spawn 区间 vs track clip |
| 片段创建：Track 按钮 vs 右键 | C 合理快捷 | KEEP | 同 AuthoringService |
| 路径：库 Tab vs Path 工具 | C | KEEP；明确「库 vs 实例」 | |
| 工程诊断 vs RuntimeDiagnostics | B | MOVE | 诊断区统一，片段内仅摘要 |
| EntityTransformClip | F 不完整 | REPAIR（UX.5） | Sampler/持久化在，无 create UI |
| Relation MIRROR/PASS_OBJECT | F | REPAIR 或 HIDE 选项 | 枚举可选但拒绝/桩 |
| 相机处放置 vs 世界放置 | C | KEEP | 不同场景快捷 |
| Hand「IK」认知 | F 命名 | MOVE/文案 | 实为 `ActorHandGripConstraint` |

**禁止本轮删除。** 任何 REMOVE_CODE 须另轮调用图证明。

---

## 8. 当前 UI 关系图（现状）

```mermaid
flowchart TB
  subgraph Host["ActorsPanel Tabs"]
    Proj[Project Adapter]
    Anim[AnimationAssetPanel]
    Path[PathLibraryPanel]
    Diag[Diagnostics Scan]
  end
  subgraph Props["PropertiesPanel"]
    Insp[actorInspection]
    Tool[EditorToolPropertyAdapter]
    Clip[Clip Adapters]
    Key[Root/Key Selection UI]
  end
  Hub[ActorSelectionHub]
  SM[SelectionManager]
  PCS[PropertyContextService]
  TL[Timeline Selection]
  World[Pick / Gizmo / Bone / Look / Path]
  Proj --> Hub
  World --> Hub
  Hub --> SM
  Hub --> TL
  TL --> PCS
  Hub --> PCS
  PCS --> Insp
  PCS --> Tool
  PCS --> Clip
  Anim -.->|dup| Tool
  Path -.->|edit also| World
```

---

## 9. NOT_VERIFIED

- 各 View 菜单 i18n 确切文案
- 播放中 mute/lock 对每个右键项的禁用矩阵
- Undo 后选择/高亮完整恢复
- `ActorPathMovementPropertyUI` / `ActorLiveTransformPropertyUI` 每个控件的命令名


---

## Phase 2.8-F.0/F.1 实际操作入口矩阵（18 项核心操作）

分类标准：`PRIMARY`（主推荐入口）/ `SHORTCUT`（快捷入口）/ `ADVANCED`（高级/精修入口）/ `DUPLICATE`（重复入口）/ `LEGACY`（旧路径）/ `UNREACHABLE`（不可达）。

| 操作 | 分类 | 当前主要入口 | 快捷入口 | 所需选中对象 | 所需工具模式 | 播放头条件 | 锁定/静音限制 | 实际执行命令 | 创建后选中状态 | Undo/Redo | 重复/问题说明 |
|---|---|---|---|---|---|---|---|---|---|---|---|
| 1. 创建演员 | PRIMARY | 演员面板「新建演员」 | 演员组「组内批量新建 / 模板克隆」 | 无（或演员组） | 无（放置态可选） | 无 | 暂停态 | `ActorProjectEditing.createIdentity` / `createAndAddMembers` | 选中新演员或保留组 | 是 | `ActorSelectorPanel` 为 UNREACHABLE |
| 2. 放置及重新定位 | PRIMARY | 演员属性「放置到世界 / 摄像机处添加出场」；调整位置用 3D Gizmo | 演员列表行「放置」 | 演员（或演员组） | 放置工具 / Gizmo | 任意 `t>=0` | 暂停态、未锁定 | `ActorPlacementEditing.place` / `relocate` | 选中新 Spawn 或保留目标 | 是 | — |
| 3. 添加出场 | PRIMARY | 演员属性「在摄像机处添加出场」/ 世界点击放置 | 演员组「在摄像机前放置编队」 | 演员 / 演员组 | 无 / 放置工具 | `t>=0`（冲突自动后移） | 暂停态、非锁定/静音 | `ActorPlacementEditing.place` / `placeGroupAppearances` | 选中新 Spawn | 是 | — |
| 4. 调整出场时间 | PRIMARY | 选中 Spawn → 属性「时间范围」或时间线拖拽边缘 | 演员组复合条拖拽 / 右边缘拖拽 | Spawn 片段 / 演员组 | 无 | 无 | 暂停态、未锁定 | `ActorClipPropertyEditSession` / `shiftGroupTime` | 保持选中 | 是 | — |
| 5. 创建路径 | PRIMARY | Spawn「演出内容 → 移动路径 +」→ 轨道「沿路径移动」 | 演员路径工具（世界点选） | Spawn / 演员轨道 | 演员路径工具 | 任意 | 暂停态、未锁定 | `ActorPathEditing` + `AddEntityClipCommand` | 选中新路线片段 | 是 | 轨道级独立片段 |
| 6. 添加动作 | PRIMARY | Spawn「演出内容 → 动作动画 +」 | 演员轨道「动作」按钮 / 画刷 | Spawn / 演员轨道 | 无 / 画刷 | Spawn 内（Hub 自动钳入） | 暂停态、非锁定/静音 | `ActorTrackClipAuthoringService.createClip(ACTION)` | 打开新动作区间编辑 | 是 | Spawn 归属区间 |
| 7. 编辑骨骼关键帧 | ADVANCED | 姿态工具（选中骨骼）+ 时间线骨骼子行 / DopeSheet | 双击演员组钻入后展开骨骼行 | 演员 + 骨骼 | Pose 工具 | Spawn 内 | 暂停态、非锁定/静音 | `ActorAnimationAuthoringService` | 选中关键帧/骨骼 | 是 | — |
| 8. 应用动画素材 | PRIMARY | 动画资产库 →「作为当前演员片段的动作预设」 | Spawn 属性「出场与动画」预设下拉 | 演员 / Spawn | 无 | Spawn 内 | 暂停态、非锁定/静音 | `ActorAnimationAssetEditing.applyPreset` | 选中 Spawn | 是 | 跨人形自动重定向 |
| 9. 添加注视 | PRIMARY | Spawn「演出内容 → 注视目标 +」 | 演员轨道「注视摄像机」/ LookAt 工具 | Spawn / 演员轨道 | 无 / LookAt 工具 | Spawn 内（Hub 自动钳入） | 暂停态、非锁定/静音 | `ActorTrackClipAuthoringService.createClip(LOOK_AT_CAMERA)` | 打开新注视区间编辑 | 是 | Spawn 归属区间 |
| 10. 添加道具 | PRIMARY | Spawn「演出内容 → 道具 +」 | 演员轨道「装备道具」/ 轨道 `+` 菜单 / 演员组「批量装备道具」 | Spawn / 演员轨道 / 组 | 无 | Spawn 内 | 暂停态、非锁定/静音 | `ActorTrackClipAuthoringService.createPropEvent` | 选中并聚焦新道具事件 | 是 | 轨道级独立片段 |
| 11. 双手握持 | PRIMARY | 选中道具事件 → 槽位切「双手 (`BOTH_HANDS`)」→ 勾选启用握持 | 非双手槽位时显示切换提示 | `EntityActionClip(ATTACH/SWITCH_PROP)` | 无 | 无 | 暂停态、未锁定 | `ActorClipPropertyEditSession` | 保持选中 | 是 | 与普通附着共享参数面板 |
| 12. 添加声音 | PRIMARY | Spawn「演出内容 → 声音事件 +」或 演员轨道「添加声音事件」 | 动画资产库「预设音效」（循环动画音） | Spawn / 演员轨道 | 无 | Spawn 内（Hub 自动钳入） | 暂停态、非锁定/静音 | `ActorTrackClipAuthoringService.createSoundEvent` | 选中并聚焦新声音事件 | 是 | 无需先建骨骼动画 |
| 13. 添加其他事件 | ADVANCED | 动画事件面板（粒子 / 相机震动 / 显隐） | 动作包标记导入 | `EntityAnimationClip` | 无 | 动画片段内 | 暂停态、未锁定 | `ActorAnimationEventEditing` | 选中事件 | 是 | — |
| 14. 创建关系 | PRIMARY | Spawn「演出内容 → 演员关系 +」 | 演员轨道「添加关系」/ 演员组「按编队绑定领队关系」 | Spawn / 演员轨道 / 组 | 无 | Spawn 内 | 暂停态、非锁定/静音 | `ActorTrackClipAuthoringService.createRelation` | 选中新关系片段 | 是 | 轨道级独立片段 |
| 15. 创建群组 | PRIMARY | 演员面板顶部「新建组」→ 组内批量新建 / 模板克隆 | — | 无 | 无 | 无 | 暂停态 | `ActorProjectEditing.createGroup` | 选中新演员组 | 是 | — |
| 16. 群组关键帧 | PRIMARY | 主时间线复合组轨左侧 `◆` / 属性「在播放头记录组关键帧」 | 已有关键帧时拖 3D 整组 Gizmo 自动写帧 | 演员组 | 无 / 3D 整组 Gizmo | Spawn 内 | 暂停态、非锁定/静音 | `ActorGroupTimelineCommandService.recordGroupKeyframeAtPlayhead` | 保持组选中 | 是 | 聚合单步 Undo |
| 17. 保存动作包 | PRIMARY | 动画资产库「将当前演员动作保存为动作包」弹窗 | 「导出动作包」（导出整个工程） | 演员（有骨骼动作/预设） | 无 | 动作覆盖处 | 暂停态 | `ActorActionPackExporter` + `GlobalAnimationPackStore` / `AnimationPackIO` | 选中导出资产 | 不入时间线 Undo | 支持全局库与 `.dirpack` |
| 18. 导入动作包 | PRIMARY | 动画资产库「导入动作包」（可勾选安装到全局库） | — | 无（空工程亦可达） | 无 | 无 | 暂停态 | `GlobalAnimationPackStore.installPack` / `ActorAnimationAssetEditing.importPack` | 选中首条导入资产 | 工程导入可 Undo | 不污染 C.2 快照 |
