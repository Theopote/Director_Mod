# Director_Mod 演员系统技术架构文档

> **模块**：Phase 2.8 演员创作与运行时系统  
> **适用基线**：Minecraft 1.21.10 / Fabric Loader 0.18.4 / Fabric API 0.138.4+1.21.10  
> **状态**：Phase 2.8 正式冻结（`PASS / FROZEN`，冻结代码基线 `ed7c45761c9fcc1ad964f29741ea8cfc878e3dca`）

---

## 1. 系统职责与模块边界

演员系统是 Director 时间轴驱动的非线性角色演出子系统，与周边核心模块的职责边界如下：

- **时间轴核心（`com.director.timeline`）**：提供时间主权（`TimelineModel`）、轨道/片段容器（`TimelineTrack` / `EntityClip`）、回放窗口（`ActorEventSources.PlaybackWindow`）与命令历史（`TimelineCommandBridge`）。演员系统不重写时间轴时钟。
- **工程与持久化（`com.director.persistence` / `com.director.actor.persistence`）**：工程级演员资产（`ActorRegistry`、自定义骨架、动画素材、路径库、道具库）随工程存档独立持久化，切换工程或存档时整体隔离，不污染原版世界存档。
- **客户端世界渲染（`com.director.actor.preview` / `com.director.client`）**：全部演员与道具均为客户端预览实体（不污染服务端实体与方块），兼容 Vanilla、Sodium 及 Sodium + Iris + BSL 光影管线。
- **视频导出（`com.director.export.video`）**：导出管线复用同一套时间采样与真实演员渲染管线，并自动屏蔽所有编辑辅助渲染（Gizmo、选择轮廓、路径/关系辅助线、拖拽落点圆环、动画试穿草稿）。

```mermaid
flowchart LR
    UI["Director UI (演员面板 / 时间线 / 属性面板 / Gizmo)"] --> CMD["编辑命令层 (ActorProjectEditing / ActorPlacementEditing / ActorGroupSubClipService)"]
    CMD --> MODEL["数据模型层 (ActorRegistry / ActorGroup / TimelineModel / ActorTrack)"]
    MODEL --> PERSIST["持久化层 (ActorRegistryPersistence / TimelineModelPersistence)"]
    MODEL --> SAMPLE["确定性采样与缓存 (EntityClipSampler / ActorGroupClipInheritance / ActorTrackSampleCache / ActorPropTimelineSampler)"]
    SAMPLE --> RUNTIME["运行时协调 (ActorRuntimeController / ActorPosePass / ActorPropRuntime)"]
    RUNTIME --> RENDER["真实演出渲染 (ActorPreviewManager / PlayerJointSeam / ActorPropPreviewVisual / CustomModelPreviewRenderer)"]
    RENDER --> PREVIEW["实时视口预览"]
    RENDER --> EXPORT["视频导出 (屏蔽编辑辅助元素)"]
```

---

## 2. 核心数据模型与所有权

| 类型 | 关键类 | 所有权与生命周期 |
|---|---|---|
| 演员对象 | `com.director.actor.Actor` | 归属项目级 `ActorRegistry`；保存 UUID、名称、类型（`ActorType`）、Classic/Slim、皮肤、自定义骨架/模型 ID、名称标签显隐开关 |
| 演员注册表 | `com.director.actor.ActorRegistry` / `ActorRegistryManager` | 单工程单实例，保存 `actors` 与 `groups`（`LinkedHashMap`）；工程切换时整体替换并清理运行时缓存 |
| 演员组 | `com.director.actor.ActorGroup` | 归属 `ActorRegistry`；持有成员有序集合 `actorIds`、编队策略（`FormationType` / `formationSpacing`）、延迟策略（`DelayPolicy`）及**组级子片段 `groupClips`**（单一数据源 + `groupClipsRevision`） |
| 演员轨道与引用 | `ActorTrack` / `ActorRef` / `TimelineTrack` | 归属 `TimelineModel`；轨道通过 `ActorRef(actorId)` 弱引用演员，支持锁（`locked`）、静音（`muted`）、地面跟随（`surfaceFollow`） |
| 出场片段 | `EntitySpawnClip` | 归属 `ActorTrack`；定义演员存活时间窗、基础位置/朝向/缩放、关键帧轨迹、主/副动作预设及内置骨骼动画 |
| 路径片段 | `ActorRouteClip` | 可归属 `ActorTrack` 或 `ActorGroup.groupClips`；引用共享 `ActorPathDefinition`（`ActorPathLibraryManager`）或本地航点，支持速度、循环、平滑转向与跳跃 |
| 关系片段 | `ActorRelationClip` | 支持 `FOLLOW`、`RELATIVE_POSITION`、`FACE_TO_FACE`、`ORBIT`、`MIRROR`、`PASS_OBJECT` 等多演员协同约束 |
| 注视片段 | `EntityLookAtClip` | 支持 `CAMERA`、`ENTITY_UUID`、`WORLD_POINT` 三种目标模式及头部/视线权重 |
| 动作与姿态片段 | `EntityAnimationClip` / `ActorActionClip` / `ActorPoseClip` | 引用内置动作（`AnimationLibrary`）或项目/全局动画素材（`AnimationAssetLibrary` / `GlobalAnimationPackStore`） |
| 道具与音效事件 | `EntityActionClip` | 离散状态转换事件：`ATTACH_PROP`、`SWITCH_PROP`、`DETACH_PROP`、`THROW_PROP`、`PLAY_SOUND`（支持 `MAIN_HAND` / `OFF_HAND` / `HEAD` / `BACK` 槽位与双手握持参数） |

---

## 3. 运行时调用链

单帧更新由 `ActorRuntimeController.update(List<PlaybackWindow>)` 统一驱动：

```mermaid
flowchart TD
    T["时间线当前时间 t + PlaybackWindows"] --> DIRTY["帧脏检查 (time / editRev / samplingRev / pathRev / assetRev / globalGroupClipsRev / appearance)"]
    DIRTY --> OWN["1. 轨道控制权解析 ActorTrackOwnership.resolveOwnersAt(tracks, t)"]
    OWN --> INH["2. 组级片段继承 + 成员覆盖 ActorGroupClipInheritance.withInheritedClipsAt()"]
    INH --> SAMPLE["3. 单轨片段采样 EntityClipSampler.sampleAt() (Spawn → Route/CompletedGroupRoute → Transform → Animation/Preset → State → LookAt → Relation)"]
    SAMPLE --> REL["4. 多演员关系求解与地形贴合 (FOLLOW / RELATIVE_POSITION / ORBIT / MIRROR / SurfaceFollow)"]
    REL --> POSE["5. 骨骼姿态合成与跨人形重定向 ActorPosePass / RigPoseComposer / ActorRigCompatibility"]
    POSE --> GAZE["6. 实时注视求解 (CAMERA / ENTITY_UUID / WORLD_POINT)"]
    GAZE --> PROP["7. 道具增量重放与显示实体同步 ActorPropTimelineSampler → ActorPropRuntime → ActorPropPreviewVisual"]
    PROP --> MODEL["8. 预览实体与自定义模型渲染 ActorPreviewManager / CustomModelPreviewRenderer"]
```

### 组级继承与成员覆盖规则（`ActorGroupClipInheritance`）
1. **按通道正交**：`LOOK_AT`、`ROUTE`、`ANIMATION/ACTION/POSE`、`RELATION`、`PROP`（按槽位 `MAIN_HAND/OFF_HAND/HEAD/BACK` 隔离）、`PLAY_SOUND` 互不干扰。
2. **按时间窗口局部覆盖**：成员在 `[t1, t2]` 添加个人片段时，仅该通道在该时间段优先采用成员片段，前后自动无缝恢复组级片段。
3. **多组共享成员确定性裁决**：`findOwningGroups()` 按 `groupId` UUID 升序排序；同通道竞争由较低 UUID 组确定性胜出，异通道自由组合，删除优先组后自动移交下一组。
4. **编队路径偏移与终点保持**：`offsetRouteForMember()` 为 `LINE` / `CIRCLE` / `GRID` / `FOLLOW_LEADER` 计算编队偏移（`FREE` 回退为 `LINE`/`GRID` 避免重叠）；路径结束后通过 `findLastCompletedGroupRoute()` 保持在编队终点。

---

## 4. 编辑命令、撤销重做与安全语义

- **所有工程写操作均通过 `TimelineCommandBridge` / `StateChangeCommand` / `ActorGroupEditCommand` 提交**，保证原子 Undo/Redo：
  - 演员与组管理：`ActorProjectEditing`（`createGroup`、`updateGroup`、`deleteGroup`、`deleteGroupWithMembers`、`addMembers`、`removeMemberAndTimelineTracks`、`moveMember`、`createAndAddMembers`、`cloneAndAddMembers`）。
  - 演员放置：`ActorPlacementEditing`（`create` 新建放置、`place` 单演员追加出场、`placeBatch` 拖拽批量原子放置、`relocate` 重定位）。
  - 组级子片段：`ActorGroupSubClipService`（`applyGroupPath`、`applyGroupLookAt`、`applyGroupAnimation`、`applyGroupProp`、`shiftGroupSubClip`、`resizeGroupSubClip`、`deleteGroupSubClip`、`updateGroup*`）。
  - 组时间线批操作：`ActorGroupTimelineCommandService`（`shiftGroupTime`、`adjustGroupSpawnEnd`、`setGroupSpawnDuration`、`setGroupTracksMuted`、`setGroupTracksLocked`、`setGroupSurfaceFollow`、组关键帧操作）。
- **锁定与静音语义**：
  - **锁定（`locked`）**：禁止一切破坏性及参数修改（包括解组 `deleteGroup`、删组删成员、改编队/间距/名称、增删/重排成员、编辑/拖拽/删除组级子片段、拖拽覆盖放置）；仅允许只读查看、展开/折叠、静音与解锁。
  - **静音（`muted`）**：仅屏蔽运行时视觉/声音输出，不阻止轨道/组管理删除。

---

## 5. 缓存与性能架构（Phase 2.8-G.1 – G.3.4）

- **结构化精确缓存键（`ActorTrackSampleCache` / `ActorCacheDependencies`）**：
  - `ClipEpoch` 组合 `trackRevision`、`pathSig`、`assetSig`、`builtinSig`、`rigSig`、`GroupCacheKey(membershipHash, clipsRevision)`、`clockStyle`。
  - 修改 A 组子片段或共享动画/路径资源时，仅失效引用该资源或属于 A 组的演员缓存，**无关演员 0 失效**。
- **道具增量重放与检查点（`ActorPropTimelineSampler`）**：
  - 按 `EntitySpawnClip` 隔离事件索引与 `Replay` 游标；正向播放 O(Δevents) 增量推进，反向拖动 O(log N) 二分回滚到稀疏检查点（每 32 事件 1 个检查点），历史查询（`historicalHeldAt`）与实时游标完全隔离；`Epoch` 采用独立 `GroupCacheKey` 字段无 XOR 碰撞风险。
- **帧内 O(1) 控制权查表（`ActorRuntimeController`）**：
  - 每帧构建 `currentFrameOwners` 与 `currentFrameActiveTracksByActor` 临时索引并在 `finally` 中释放，消除多演员关系求解的线性扫描。
- **显示实体脏检查与复用（`ActorPropPreviewVisual` / `CustomModelPreviewRenderer`）**：
  - 变换/姿态未变化时跳过 `DisplayEntity` 提交与临时矩阵分配；实时调参时复用同一视觉实例消除闪烁。
- **必须实时更新的热路径**：摄像机注视（`needsGazeHotPath`）、活跃拖拽预览（Gizmo / 拖拽落点圆环）。

---

## 6. 渲染边界（真实演出 vs 编辑辅助）

| 类别 | 组件 | 实时视口 | 视频导出 |
|---|---|---|---|
| **真实演出内容** | 演员本体模型（Player Classic/Slim、Mob、Custom Model） | ✅ 渲染 | ✅ 渲染 |
| **真实演出内容** | 弯曲肢体平滑关节网格（`PlayerJointSeam`） | ✅ 渲染 | ✅ 渲染 |
| **真实演出内容** | 真实附着与投掷道具（`ActorPropPreviewVisual`） | ✅ 渲染 | ✅ 渲染 |
| **编辑辅助元素** | 变换 Gizmo（`ActorGizmoController` / `ActorGroupGizmoController`） | ✅ 渲染 | ❌ 屏蔽 |
| **编辑辅助元素** | 选中轮廓、骨骼控制器、路径/关系辅助线 | ✅ 渲染 | ❌ 屏蔽 |
| **编辑辅助元素** | 演员拖拽落点圆环（`ActorWorldDragPlacer.renderPreview`） | ✅ 渲染 | ❌ 屏蔽 |
| **临时编辑草稿** | 动画试穿会话（`ActorAnimationTryOnSession`）、声音试听 | ✅ 预览 | ❌ 开始导出前统一通过 `ActorAnimationEditingLifecycle.cancelTransientWork()` 清理 |

---

## 7. 持久化与状态恢复

- **演员库与组级片段**：`ActorRegistryPersistence` 写入 `saves/<world>/director/actor_registry.json`（含 `actors`、`groups` 及可选 `groupClips` 数组，向后兼容无 `groupClips` 字段的旧工程）；常规编辑走异步防抖队列 `scheduleSave()`，破坏性/结构性操作走同步 `saveImmediately()`。
- **时间线数据**：`TimelineModelPersistence` 持久化 `ActorTrack` 与所有 `EntityClip`（含旧版 `groupBatchId` 兼容字段）。
- **状态清理边界**：
  - 工程切换 / 新建工程：`ActorRegistryManager.setRegistry()` 自动取消拖拽状态并清空线程缓存；
  - 世界/维度切换：`ActorRuntimeController.synchronizePreviewWorld()` 释放旧世界预览与道具实体；
  - `DirectorScreen.performCloseCleanup()`：取消拖拽、停止 Gizmo/灯光、清理临时预览；
  - 视频导出完成/取消/异常：`VideoExportManager` 恢复空闲状态并清理临时预览。
