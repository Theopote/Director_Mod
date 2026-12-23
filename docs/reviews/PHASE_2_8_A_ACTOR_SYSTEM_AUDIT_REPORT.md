# Phase 2.8-A — Director 演员系统全面架构与能力审计报告

---

## 1. 审计基线与实际 HEAD

- **仓库**：`https://github.com/Theopote/Director_Mod`
- **指定审计基线**：`e5b9a6bf3659caa626d4317adec599de535ff43b`
- **实际 HEAD**：`e5b9a6bf3659caa626d4317adec599de535ff43b`（与指定基线完全一致，无差异提交）
- **审计模式**：**STRICT AUDIT ONLY（零生产代码修改：`src/main/` 修改文件数 = `0`）**
- **新增文件**：仅本报告与审计测试类 [Phase28AActorSystemAuditTest.java](file:///d:/development/DC/director/src/test/java/com/director/actor/runtime/Phase28AActorSystemAuditTest.java)

---

## 2. 演员系统代码规模及包结构

经仓库文件统计，演员系统并非空白模块，而是已经具备完整分层的成熟子系统：

- **生产源码文件数**：约 `315` 个演员相关 Java 文件
- **既有自动化测试文件数**：`192` 个演员相关测试文件（本轮新增 `1` 个审计测试类）
- **主要包结构分布（按文件数降序）**：

| 包路径 | 文件数 | 核心职责 |
|---|---|---|
| `com.director.ui.actor.pose` | 58 | 骨骼姿态、动画资产、关键帧、预设与混合编辑 UI 及命令 |
| `com.director.actor.runtime` | 34 | `ActorRuntimeController`、姿态求解、注视、IK、步态、缓存 |
| `com.director.actor.rig.skeleton` | 26 | `RigDefinition`、`RigPose`、`RigPoseComposer`、`ArticulatedPlayerRig`、自定义骨架 |
| `com.director.timeline.model.entity` | 21 | `ActorTrack`、`EntityClip`、`EntitySpawnClip`、`ActorRouteClip`、`EntityActionClip` 等 |
| `com.director.actor.preview` | 19 | `ActorPreviewManager`、`PreviewActorEntity`、`PreviewPlayerActorEntity`、原版生物预览 |
| `com.director.ui.properties.adapters` / `actor` | 32 | 演员与实体片段属性面板适配器及编辑会话 |
| `com.director.actor.prop` | 13 | 道具注册、时间线重放、插槽解算、运行时道具视觉 |
| `com.director.actor.animation.asset` / `animation` | 19 | 动画资产库、持久化、内置动画库、通道采样 |
| `com.director.actor.model` / `texture` / `bbmodel` | 23 | 自定义方块拼接/BBModel 模型库、纹理与预览渲染 |
| `com.director.actor` / `rig` / `path` / `skin` | 30 | `Actor`、`ActorRegistry`、`ActorRef`、`ActorRigProfile`、路径库、皮肤纹理 |
| `com.director.timeline.playback.entity` | 10 | `EntityClipSampler`、`ActorEventSources`、`ActorRouteSampler`、`ActorRouteMotion` |
| `com.director.ui.actor.*`（`path`/`edit`/`gizmo`/`pick`/`selection` 等） | 25 | 放置、拾取、Gizmo、路径编辑、选择同步中心 |

---

## 3. 现有功能能力矩阵

| 能力模块 | 代码实现现状 | 自动化验证等级 | 真机验证需求 |
|---|---|---|---|
| 虚拟演员与 `ActorRegistry` | 已实现（纯数据，独立于 MC 实体） | UNIT | 常规核验 |
| 原版生物演员（Zombie/Skeleton/Villager/Cow/Sheep） | 已实现（客户端专用无 AI 实体） | UNIT | MANUAL_REQUIRED |
| 玩家皮肤与模型（Classic / Slim / LimbBend） | 已实现（本地皮肤纹理管理） | UNIT | MANUAL_REQUIRED |
| 自定义骨架与自定义模型（含 BBModel） | 已实现（库 + 持久化 + Display 渲染） | UNIT | MANUAL_REQUIRED（宿主网格抑制与拾取） |
| 骨骼关键帧动画与内嵌/共享资产 | 已实现（支持独立化、引用计数保护） | UNIT | 常规核验 |
| 动画源时间裁剪与滑移（`sourceOffset`/`sourceLength`） | 已实现（但 `ActorRouteGait` 存在裁剪缺陷） | UNIT | MANUAL_REQUIRED |
| 演员路径运动（Linear / Smooth / Catmull-Rom / PingPong） | 已实现（弧长参数化 + 原地转身） | UNIT | MANUAL_REQUIRED |
| 道具挂载、切换、卸下、投掷 | 已实现（纯确定性时间线重放） | UNIT | MANUAL_REQUIRED |
| 双手抓握 IK（`BOTH_HANDS`） | 已实现（12 轮 5 轴近似，仅限带前臂人形骨架） | UNIT | MANUAL_REQUIRED（外观质量） |
| 注视目标、头部限位与身体分担 | 已实现（但 `applyBody` 会覆盖原有身体俯仰/翻滚） | UNIT | MANUAL_REQUIRED |
| 演员事件（声音、镜头震动、可见性、粒子） | 声音/震动/可见性已实现；粒子仅预览支持、导出显式阻断 | UNIT | MANUAL_REQUIRED |
| 自定义模型精确拾取 | 已实现（逐立方体骨骼局部空间射线检测） | UNIT | MANUAL_REQUIRED |
| Undo / Redo 事务 | 已实现（绝大多数 UI 走 `BaseTimelineCommand`，删除重做选区有缺陷） | UNIT / INTEGRATION | 常规核验 |

---

## 4. 实际架构与调用关系图

```mermaid
flowchart TD
    A["TimelineModel / ActorTrack / EntityClip\nActorRegistry / Path / AnimationAsset / CustomRig / CustomModel"] --> B["ActorTrackSampleCache & EntityClipSampler\n(sampleSnapshot / samplePlayback / ActorEventSources)"]
    B --> C["ActorRelationTimeResolver & ActorRouteSampler\n(路径弧长 / 相对位置 / 步态相位)"]
    C --> D["ActorPoseEvaluator\n(基础姿态 -> 步态 -> 预设1/2 -> 快速姿态 -> 手工层 -> 脚底IK)"]
    D --> E["ActorRootPlacementEvaluator\n(消费 root 局部平移 -> 实体脚底位置)"]
    E --> F["ActorPosePass 4阶段屏障\n(1.恢复预注视态 -> 2.解析注视目标 -> 3.身体/头部注视 -> 4.双手IK/自定义模型/道具)"]
    F --> G["客户端表现层（非持久化）\nActorPreviewManager / PreviewPlayerActorEntity / CustomModelPreviewRenderer / ActorPropRuntime"]
    B --> H["导出路径（ExportTimelineSnapshot + ExportResourceViews）\nVideoRenderPipeline -> TimelineSamplingContext.EXPORT -> ActorRuntimeController.update()"]
```

---

## 5. 演员生命周期状态图

```mermaid
stateDiagram-v2
    [*] --> Unbound: Mod启动
    Unbound --> BoundDisabled: ActorRuntimeController.bind(model, registry)
    BoundDisabled --> ActiveIdle: DirectorScreen.enterDirectorMode() -> setEnabled(true)
    ActiveIdle --> PreviewSpawned: update() && sample.active && !muted
    PreviewSpawned --> PreviewDespawned: 时间超出Spawn区间 / 轨道静音 / 删除演员
    PreviewDespawned --> PreviewSpawned: 回到Spawn区间 / 取消静音
    PreviewSpawned --> ExportFrozen: VideoExportManager.start() -> ExportTimelineSnapshot.install()
    ExportFrozen --> PreviewSpawned: 导出结束/取消/异常 -> frozen.close()
    PreviewSpawned --> BoundDisabled: DirectorScreen.close() -> setEnabled(false) [注意A02-D1]
    PreviewSpawned --> WorldReleased: 切换维度 / 断开世界 -> releaseWorldResources()
    WorldReleased --> PreviewSpawned: 重进有效ClientWorld -> update()
```

---

## 6. 动画采样及约束求解顺序（代码实证）

1. **片段采样**：`ActorTrackSampleCache.sampleClips` → `EntityClipSampler.samplePlayback` / `sampleSnapshot`（位置、旋转、缩放、路径、动作、可见性、`SET_VISIBILITY` 粘性事件）。
2. **关系位置解算**：`ActorRelationTimeResolver.resolveInto()`（带 128 深度与环检测保护）。
3. **程序化步态基础态**：`ActorRouteGait.sample` → `ActorRouteGait.settle`。
4. **纯姿态合成（`ActorPoseEvaluator.evaluate`）**：
   - 4a. `LegacyMobPoseAdapter.convert`（基础姿态）
   - 4b. 玩家分节步态 `ActorRouteGait.applyJoints` + 端点转身 `ActorRouteTurnPose.apply`
   - 4c. 主预设动画层 `RigPoseComposer.compose`
   - 4d. 次预设动画层 `RigPoseComposer.compose`
   - 4e. 快速姿态 `ActorPoseClip`（`applyQuickPose`）
   - 4f. 捕获 `authoringInput = pose.copy()`（防止首帧烘焙注视/IK）→ 叠加手工动画/骨骼草稿层（支持 `OVERRIDE` 与 `ADDITIVE`）
   - 4g. 应用 `limbBendMode`
   - 4h. 脚底接触 IK（`ActorRouteFootContact.apply` → `ActorLegContactIk.solve`，按手工权重渐进释放）
5. **根平移消费**：`ActorRootPlacementEvaluator.evaluate` 将 `root` 局部平移变换叠加至实体脚底并清零 `root` 平移，避免二次叠加。
6. **预注视快照**：`gazeFrame.capture(finalRigPose)`。
7. **多演员同步屏障（`ActorPosePass.run`）**：
   - 7a. `restoreAnimation()`（暂停热路径防重复烘焙）
   - 7b. `resolveGaze()`（所有演员根位置落定后统一解析，防互相注视递归）
   - 7c. `updateGaze()`：`ActorGazeConstraint.applyBody()`（最大 `±45°`）→ 重算世界姿态 → `ActorGazeConstraint.apply()`（头部限位 + `rotationYXZ`）
   - 7d. `syncVisualsAfterGaze()`：双手抓握 IK（`ActorHandGripConstraint.apply`，目标锚定躯干无反馈环）→ `CustomModelPreviewRenderer.syncActor` → `ActorPropRuntime.sync` → 渲染器读取 `FinalRigPose`。

---

## 7. 历史 N01—N09、G01—G04 复核结果

| 编号 | 历史问题摘要 | 复核结论 | 当前代码依据 |
|---|---|---|---|
| **N01** | 延长 Spawn 后超出旧资产尾端关键帧被夹紧 | **当前代码仍然正确** | `ActorAnimationEditContext.java:43-67` + `ActorAnimationAuthoringService.java:349-363` |
| **N02** | 首帧烘焙注视后可见姿态回动画层 | **当前代码仍然正确** | `ActorPoseEvaluator.java:67`（`authoringInput`）+ `ActorEmbeddedAnimation.java:20-25,100-104` |
| **N03** | 暂停时切换静音未失效缓存 | **当前代码仍然正确**（缺客户端视觉实证） | `ActorRuntimeController.java:415-422`（`appearanceFingerprint` 含 `isMuted()`） |
| **N04** | 新增/移动无关轨道重建所有运行时并重放事件 | **当前代码仍然正确** | `ActorRuntimeController.java:476-499`（增量 `computeIfAbsent`） |
| **N05** | 窗口事件丢失发生时刻、过期震动滞后重放 | **当前代码仍然正确** | `ActorRuntimeController.java:1326-1340` + `ActorCameraShakeSampler.java:11-45` |
| **N06** | 自定义模型用 `setInvisible(true)` 破坏暂停注视 | **当前代码仍然正确**（缺客户端视觉实证） | `CustomModelPreviewRenderer.java:63-114` + `ActorScaleRendererMixin.java:25` |
| **N07** | 自定义模型拾取仅测宿主 AABB | **当前代码仍然正确**（缺客户端实机拾取实证） | `ActorPickController.java:193-195` → `ActorModelPicking.java:11-31` |
| **N08** | 事件可变 params Map 绕过修订号 | **当前代码仍然正确** | `EntityActionEvent.java:18-24` + `EntityActionClip.java:108-112`（深拷贝不可变 Map） |
| **N09** | 解绑内嵌动画内存残留隐藏子片段 | **当前代码仍然正确** | `EntitySpawnClip.java:47-54,68-76` + `ActorEmbeddedAnimation.java:14-19` |
| **G01** | 镜头震动与粒子离线导出 | **部分实现 / 历史限制仍存在** | 震动已实现确定性采样；粒子导出仍不支持且在 `ActorEffectExportDiagnostics.java:35-38` 显式阻断 |
| **G02** | 非破坏性左裁剪与源时间偏移 | **当前代码仍然正确**（路径步态存在关联缺陷 `ACT-A-06`） | `EntityClip.java:46-73` + `EntitySpawnClip.java:81-91` |
| **G03** | 双手抓握 IK | **部分实现（有界近似）** | `ActorHandGripConstraint.java:8-69`（仅限带前臂人形骨架） |
| **G04** | 注视限位与身体分担 | **已实现（存在缺陷 `ACT-A-05`）** | `ActorGazeConstraint.java:33-60` |

---

## 8. A01—A10 逐项审查结论

| 专项 | 审查结论 | 关键发现 |
|---|---|---|
| **A01 演员数据模型** | 基本稳定，发现 3 项缺陷 | `Actor` 保持纯数据与 MC 世界隔离；但复制 Spawn 时遗漏 `spawnBoneAnimation` UUID 重分配（`ACT-A-08`），`changeType` 覆写自定义 `RigProfileStyle`（`ACT-A-09`），`canChangeType` 误拦切回 `CUSTOM`（`ACT-A-12`）。 |
| **A02 生命周期与运行时** | 非持久化隔离可靠，发现 5 项缺陷 | 确认演员绝不会成为真实世界持久化实体；但关闭 UI 导出中误清演员（`ACT-A-02`）、静音 LookAt 持续触发热路径（`ACT-A-10`）、同 UUID 替换 `PreviewPlayerActorEntity` 残留旧 `Actor` 引用（`ACT-A-03`）、`resetToEmpty` 未通知 `trackStructureListeners`（`ACT-A-11`）、`syncWorldContextIfReady` 未重绑 `ActorRegistry`（`ACT-A-04`）。 |
| **A03 采样确定性** | 核心纯采样设计优秀，存在少量缓存边界 | 纯快照采样与事件消费分离清晰；`clockStyle` 读全局单例而非绑定注册表，`appearanceStamp` 漏哈希部分字段。 |
| **A04 动画资产与骨架** | 缓存失效与删除保护完善，存在归档与重置缺口 | `.director` Format v2 未打包演员/路径/动画/骨架/模型/皮肤库且加载时未校验演员引用（`ACT-A-01B`）；`resetToEmpty` 仅内存清空 `AnimationAssetLibrary` 未落盘且未清理其他演员库（`ACT-A-13`）。 |
| **A05 姿态与约束** | 求解顺序与防反馈环设计合理，发现 1 项缺陷 | `ActorGazeConstraint.applyBody()` 朝纯 Y 旋转插值，抹掉原有身体俯仰/翻滚（`ACT-A-05`）。 |
| **A06 路径与空间运动** | 弧长参数化与不改原动画资产均达标，发现 2 项缺陷 | `ActorRouteGait.motionWeight()` 错用裁剪后 `getLength()` 导致裁剪/滑移 `ONCE` 路径冻结为 `IDLE` 滑步（`ACT-A-06`）；属性面板 `effectiveSpeed` 同步算错（`ACT-A-14`）。 |
| **A07 道具与事件** | 道具确定性重放与粒子导出阻断完善，发现 1 项缺陷 | 暂停→Seek 至事件时刻→按 Play 会导致同一 `PLAY_SOUND`/`SPAWN_PARTICLE` 触发两次（`ACT-A-07`）；动画/预设事件 occurrence ID 基于列表索引。 |
| **A08 UI 与编辑事务** | 活跃 UI 均走命令、无拖拽历史爆炸，发现 2 项缺陷 | 删除演员 Undo→选中→Redo 残留失效选区与 `pendingActor`（`ACT-A-15`）；`ActorAnimationBlendPropertyUI` 混合权重预览错用裁剪后时长（`ACT-A-16`）。 |
| **A09 工程保存与 Dirty** | **发现 1 项高危 P1 缺陷** | `TimelineModel.markDirty()` 的 1 秒节流叠加 `TimelinePanel` 忽略 `"model_changed"`，导致 1 秒内的演员/资产编辑既不触发自动保存又使 `isWorkspaceDirty()==false`（`ACT-A-01A`）；`hasMeaningfulProjectContent()` 忽略演员/资产/路径库（`ACT-A-17`）；`Actor` 直接 setter 不递增修订号。 |
| **A10 导出与性能** | 时间基准一致、无 GPU/纹理泄漏，存在重复求解与主线程 IO | `FollowPathClip` 跟踪演员时每帧完整求解 2 次姿态、道具/自定义模型重复 `RigWorldPose.resolve`（`ACT-A-18`）；自定义皮肤与模型预热在主线程执行同步磁盘 IO（`ACT-A-19`）。 |

---

## 9. 当前确认缺陷清单（均附 9 项代码实证）

### `ACT-A-01A`（P1 · 高危数据丢失风险）— `markDirty()` 1 秒节流与 `TimelinePanel` 过滤导致工作区编辑静默未落盘
- **文件路径及方法**：`TimelineModel.java:240-255`（`markDirty`）、`TimelinePanel.java:307-316`、`ProjectCommandsImpl.java:369-373,458-463`
- **实际调用链**：`ActorPropertyEditing` / `ActorAnimationAssetEditing` / `BaseTimelineCommand.notifyModelChanged()` → `TimelineModel.markDirty()` → 发射 `"model_changed"` → 1 秒内跳过 `save()` → `TimelinePanel` 监听器忽略 `"model_changed"` → `autoSave.dirty` 保持 `false`
- **触发条件**：距上次保存不足 `1000ms` 时修改演员属性/动画资产/关键帧，随后关闭界面或未绑定归档时点击 Reload
- **代码证据**：`TimelineModel.java:248` `if (currentTime - lastSaveTime >= MIN_SAVE_INTERVAL_MS)`；`TimelinePanel.java:307-316` 仅对 `track_added`/`track_removed`/`track_moved`/`audio_generated` 调用 `markDataChanged()`
- **影响范围**：演员重命名、类型切换、动画资产/关键帧/注视/IK 编辑可能静默丢失，且 `isWorkspaceDirty()` 误报 `false`
- **最小修复建议**：`TimelinePanel` 监听器对 `"model_changed"` 同样调用 `autoSave.markDirty()`（或 `TimelineModel` 节流跳过 `save()` 时通知 `AutoSaveManager` 置脏）
- **推荐处理阶段**：**Phase 2.8-B / 2.8-C**（优先）

### `ACT-A-01B`（P1 · 归档完整性与预期偏差）— `.director` Format v2 未打包演员/路径/动画/骨架/模型/皮肤库且加载无引用校验
- **文件路径及方法**：`DirectorProjectArchive.java:61-67,355-374,456`、`ProjectCommandsImpl.java:963-1046`
- **实际调用链**：`performSave()` → `DirectorProjectArchive.saveArchive()` 仅写 `manifest.json`、`timeline_model.json`、`containers.dat` → 仍清除 `archiveDirty` 并提示归档已同步
- **触发条件**：在 `.director` 工程中编辑演员/动画/路径/模型后另存为，或删除世界目录资产后加载旧 `.director`
- **代码证据**：`DirectorProjectArchive.java:65` 仅允许 3 个 ZIP 条目；`prepareAndValidate()` 仅调用 `validateContainerBindings()`
- **影响范围**：跨工程快照无法还原被修改/删除的演员与资产库，且无缺失资产诊断
- **最小修复建议**：保持 Format v2 不变前提下，在加载预校验中增加演员/路径/动画/骨架/模型悬空引用诊断提示；如需完整打包资产则单独评估 Format v3 方案
- **推荐处理阶段**：**Phase 2.8-C**

### `ACT-A-02`（P1 · 导出画面损坏）— 视频导出期间关闭 `DirectorScreen` 清空全部演员预览
- **文件路径及方法**：`DirectorScreen.java:479,767-778`（`close` / `exitDirectorMode`）、`ExportTimelineSnapshot.java:115`
- **实际调用链**：`DirectorScreen.close()` → `performCloseCleanup()` → `exitDirectorMode()` → `ActorRuntimeController.getInstance().setEnabled(false)` → 清除全部预览实体/模型/道具
- **触发条件**：后台视频导出进行中按 Esc 或点击右上角关闭 Director 界面
- **代码证据**：`DirectorScreen.java:778` 未检查 `VideoExportManager.getInstance().isExporting()`
- **影响范围**：导出剩余帧中所有演员与道具全部消失
- **最小修复建议**：`exitDirectorMode()` 在 `VideoExportManager.getInstance().isExporting()` 为 `true` 时保留 `ActorRuntimeController` 启用态；`ExportTimelineSnapshot.install()` 显式固定启用
- **推荐处理阶段**：**Phase 2.8-B / 2.8-G**

### `ACT-A-03`（P1）— 同 UUID 演员跨工程/导出快照替换时 `PreviewPlayerActorEntity` 持有过期 `Actor` 引用
- **文件路径及方法**：`ActorPreviewManager.java:95-103`（`ensurePreview`）、`PreviewPlayerActorEntity.java:17`、`ActorRuntimeController.java:277-281`（`bind`）
- **实际调用链**：`ExportTimelineSnapshot.install()` / 工程切换 → `ActorRuntimeController.bind()` 仅清 `props` 不清 `previews` → `ensurePreview(actor)` 仅比对 `EntityType` → 复用旧 `PreviewPlayerActorEntity`
- **触发条件**：已有玩家演员预览存在时启动视频导出或切换至含相同 UUID 演员的工程
- **代码证据**：`PreviewPlayerActorEntity.java:17` `private final Actor actor`；`ActorPreviewManager.java:95` 仅判断 `existing.getType() != expected`
- **影响范围**：导出或新工程读取到旧 `Actor` 的 `playerModel`、`limbBendMode`、`customName`
- **最小修复建议**：`ensurePreview()` 对 `PreviewPlayerActorEntity` 校验 `existing.getActor() == actor`（不一致则重建），并在 `ActorRuntimeController.bind()` 清理预览实体
- **推荐处理阶段**：**Phase 2.8-B**

### `ACT-A-04`（P1）— `DirectorClient.syncWorldContextIfReady()` 重建 `ActorRegistry` 后未重绑 `ActorRuntimeController`
- **文件路径及方法**：`DirectorClient.java:620-625`、`ActorRegistryManager.java:25-29`
- **实际调用链**：加入新世界 → `syncWorldContextIfReady()` → `boundModel.reloadForCurrentWorld()` → `ActorRegistryManager.createNewRegistry()` → `ActorRuntimeController.actorRegistry` 仍指向旧世界实例
- **触发条件**：切换存档后在 `TimelinePanel.reloadForCurrentWorld()` 执行前触发 `ActorRuntimeController.update()`
- **代码证据**：`DirectorClient.java:624` 未调用 `ActorRuntimeController.getInstance().bind(boundModel, ActorRegistryManager.getInstance())`
- **影响范围**：新世界运行时短暂读取旧世界 `ActorRegistry`
- **最小修复建议**：在 `syncWorldContextIfReady()` 调用 `reloadForCurrentWorld()` 后同步重绑 `ActorRuntimeController`
- **推荐处理阶段**：**Phase 2.8-B**

### `ACT-A-05`（P1）— `ActorGazeConstraint.applyBody()` 覆盖原有身体俯仰与翻滚姿态
- **文件路径及方法**：`ActorGazeConstraint.java:44-60`（`applyBody`）
- **实际调用链**：`ActorPosePass.updateGaze()` → `ActorWorldPoseEvaluator.evaluate()` → `ActorGazeConstraint.applyBody()`
- **触发条件**：注视启用 `bodyShare > 0` 且演员当前存在身体前倾/侧倾动画或快速姿态
- **代码证据**：`ActorGazeConstraint.java:57-58` `var desired=new Quaternionf().rotationY(angle); ... current.rotation().slerp(desired, strength)`
- **影响范围**：身体原有 pitch/roll 被压平甚至在正视前方（`angle==0`）时被清除
- **最小修复建议**：改为在 `current.rotation()` 上叠加局部/父空间 Y 轴偏航增量（`new Quaternionf().rotationY(angle * strength).mul(current.rotation())`）而非向纯 Y 四元数插值
- **推荐处理阶段**：**Phase 2.8-D**

### `ACT-A-06`（P1）— 裁剪/滑移 `ONCE` 路径片段导致演员步态冻结为 `IDLE` 滑步
- **文件路径及方法**：`ActorRouteGait.java:20-26`（`motionWeight`）
- **实际调用链**：`ActorRuntimeController.applyRigProfile()` → `ActorRouteGait.sample/settle()` + `ActorPresetClock.resolve()` → `ActorRouteGait.motionWeight()`
- **触发条件**：对 `LoopMode.ONCE` 路径片段执行左/右裁剪（`sourceOffset > 0` 或 `getLength() < getSourceLength()`）
- **代码证据**：`ActorRouteGait.java:21-22` 用 `routeClip.getLength()` 与 `sample.routeLocalTime`（实为 `sourceTime`）比较，越界即返回 `0`
- **影响范围**：演员沿路径移动但完全丧失行走动画，呈 `IDLE` 滑行
- **最小修复建议**：将 `ActorRouteGait.motionWeight()` 中的 `routeClip.getLength()` 改为 `routeClip.getSourceLength()`
- **推荐处理阶段**：**Phase 2.8-E**

### `ACT-A-07`（P1）— 暂停 Seek 至事件时刻后按 Play 导致声音/粒子事件重复触发
- **文件路径及方法**：`ActorRuntimeController.java:401-410,1338`、`EntityClipSampler.java:110-118`
- **实际调用链**：暂停 Seek 至 `t` → `sampleAt(t, true)` + `applyActionEvents`（`0.1s` 容差内立即播放）→ 按 Play → `preparePlaybackEvents` 因 `seekRevision` 变化清空缓存 → `samplePlayback` 升级为左闭区间 `[t, t+dt]` 再次触发
- **触发条件**：暂停状态下将播放头跳转至 `PLAY_SOUND` / `SPAWN_PARTICLE` 事件时刻后立即按播放
- **代码证据**：`ActorRuntimeController.java:403-408` `clearAllCaches()`；`EntityClipSampler.java:115` `new PlaybackWindow(t, ... , true)`
- **影响范围**：同一音效/粒子在起播瞬间双响/双生
- **最小修复建议**：暂停 Seek 不应消费瞬态 `PLAY_SOUND`/`SPAWN_PARTICLE`（或记录已消费的 `occurrenceId + seekRevision` 避免起播首帧重复）
- **推荐处理阶段**：**Phase 2.8-D**

### `ACT-A-08`（P2）— 复制含内嵌骨骼动画的 `EntitySpawnClip` 未重分配子片段 UUID
- **文件路径及方法**：`TimelineClipCopies.java:10-14`（`assignCopyIds`）
- **实际调用链**：复制/粘贴或 Duplicate 含 `spawnBoneAnimation` 的 `EntitySpawnClip` → DTO 序列化拷贝 → `assignCopyIds()` 遗漏 `clip.spawnBoneAnimation`
- **触发条件**：复制绑定了内嵌骨骼动画的出场片段
- **代码证据**：`TimelineClipCopies.java:10-14` 仅遍历 `clip.keyframes` 与 `clip.spawnIntervals`，未递归 `clip.spawnBoneAnimation`
- **影响范围**：副本与原片段共享子片段 UUID 及同一 `project:actor_*` 资产，编辑互相污染且破坏 `canExtend()`
- **最小修复建议**：`assignCopyIds()` 递归处理 `clip.spawnBoneAnimation` 并按需克隆独立内嵌资产或显式提示共享
- **推荐处理阶段**：**Phase 2.8-C**

### `ACT-A-09`（P2）— `ActorPropertyEditing.changeType()` 覆写用户自定义 `RigProfileStyle`
- **文件路径及方法**：`ActorPropertyEditing.java:46,55-56`
- **实际调用链**：UI 切换演员类型 → `actor.setType(type)`（已保留旧 Style）→ 紧接着 `actor.setRigProfile(new Actor("preview", type).getRigProfile())` 将其覆盖
- **触发条件**：修改过骨架表现风格（`motionScale`/`tempo` 等）的演员切换类型
- **代码证据**：`ActorPropertyEditing.java:56`
- **影响范围**：自定义骨架风格参数丢失
- **最小修复建议**：移除多余的 `setRigProfile(nextProfile)` 覆盖，直接复用 `Actor.setType(type)` 内部保留风格的逻辑
- **推荐处理阶段**：**Phase 2.8-F**

### `ACT-A-10`（P2）— 静音含 `CAMERA`/`ENTITY_UUID` 注视的演员轨道仍每帧触发 `ActorPosePass`
- **文件路径及方法**：`ActorRuntimeController.java:622,925-929`
- **实际调用链**：轨道静音 → `TrackRuntime.update()` 直接 `return` 未清 `spawned`/`lastSample` → `needsLiveGazeRefresh()` 未检查 `ownerTrack.isMuted()`
- **触发条件**：轨道含相机/实体注视片段且被静音
- **代码证据**：`ActorRuntimeController.java:622` 与 `:925-929`
- **影响范围**：暂停态与导出等待帧持续空跑 `ActorPosePass`
- **最小修复建议**：`TrackRuntime.update()` 静音分支重置 `spawned = false; lastSample = null;` 并在 `needsLiveGazeRefresh()` 排除静音轨道
- **推荐处理阶段**：**Phase 2.8-B**

### `ACT-A-11` ~ `ACT-A-19`（P2/P3 汇总）
- **`ACT-A-11`（P2, `TimelineModel.java:184,602`）**：`resetInMemoryToDefaults()` 发射 `"timeline_reset"` 未通知 `trackStructureListeners`，`TrackRuntime` 清理延迟至下次 `update()` → 推荐 **2.8-B**。
- **`ACT-A-12`（P3, `ActorRigCompatibility.java:32,127-143`）**：`canChangeType()` 对 `CUSTOM` 硬编码返回 `false`，阻断切回已有 `customRigId` 的自定义演员 → 推荐 **2.8-C**。
- **`ACT-A-13`（P2, `TimelineModel.java:460-467`）**：`resetToEmpty()` 仅内存清空 `AnimationAssetLibrary`（未落盘），其余演员/路径/骨架/模型库均未清理 → 推荐 **2.8-C**。
- **`ACT-A-14`（P3, `ActorRouteClipPropertyAdapter.java:138-139`）**：属性面板 `effectiveSpeed` 除以裁剪后 `getLength()` 而非 `getSourceLength()` → 推荐 **2.8-E / 2.8-F**。
- **`ACT-A-15`（P2, `ActorDeletionService.java:16-30` + `DeleteActorCommand.java:40,61`）**：删除演员 Undo → 选中 → Redo 残留失效选区与 `pendingActor` → 推荐 **2.8-F**。
- **`ACT-A-16`（P3, `ActorAnimationBlendPropertyUI.java:105`）**：实时混合权重预览使用 `time - startTime` / `getLength()` 而非 `sourceTime` / `getSourceLength()` → 推荐 **2.8-F**。
- **`ACT-A-17`（P2, `ProjectCommandsImpl.java:376-399`）**：`hasMeaningfulProjectContent()` 未检查仅含演员/路径/动画资产/自定义骨架/模型的工作区 → 推荐 **2.8-B / 2.8-C**。
- **`ACT-A-18`（P2, `VideoRenderPipeline.java:242-243` + `ActorRuntimeController.java:479,738,964`）**：`FollowPathClip` 跟踪演员时每帧求解 2 次完整姿态，且道具/自定义模型重复 `RigWorldPose.resolve` → 推荐 **2.8-G**。
- **`ACT-A-19`（P2, `ActorSkinTextureManager.java:70-85` + `CustomModelResourceWarmup.java:33-66`）**：自定义皮肤加载与模型资源预热在主线程执行同步磁盘 IO → 推荐 **2.8-G**。

---

## 10. 潜在风险与证据不足项

1. **非均匀缩放剪切丢失**：`CustomModelPreviewRenderer.applyTransform()`（`:113-130`）与 `ActorGazeConstraint`（`:28,52`）在父骨骼非均匀缩放下存在剪切丢失或视角偏移风险。
2. **`ActorHandGripConstraint.score()`**：`ActorPropSocketResolver.resolve(...).orElseThrow()`（`:62`）在非有限矩阵极端边界下可能抛出 `NoSuchElementException`。
3. **基于索引的 occurrence ID**：`ActorEventSources.java:60-61,97-101` 对动画/预设事件使用列表索引，插入/删除靠前标记会导致后续事件 ID 漂移。
4. **`CustomRigPersistence` / `CustomModelPersistence`**：缺少类似 `AnimationAssetPersistence.belongsTo(file)` 的世界文件归属校验。
5. **死代码残留**：`ActorProjectPropertyAdapter.createActorAndTrack()` 与 `ActorSelectorPanel.updateActorTrackDisplayName()` 为未引用的私有遗留方法（绕过命令）。
6. **缺乏真机客户端验证**：IK 最终外观、自定义模型宿主网格抑制（`ActorScaleRendererMixin`）、自定义模型鼠标拾取、多演员 GPU 渲染帧率均为 `MANUAL_REQUIRED`。

---

## 11. 当前能力限制（非缺陷）

1. **演员粒子事件离线导出不支持**：`ActorEffectExportDiagnostics.requireSupported()` 在导出前显式抛出 `IllegalStateException` 阻断，防止静默缺失（符合设计，不得擅自移除保护）。
2. **双手抓握 IK 适用范围**：仅支持具备 `RIGHT_FOREARM` / `LEFT_FOREARM` 的人形骨架，不覆盖四足/原版无肘部生物。
3. **`.director` Format v2 快照边界**：设计上为世界关联快照，不包含 Minecraft 地形、模组、资源包及外部皮肤/模型原文件。

---

## 12. 新增审计测试及真实覆盖等级（A-T01 ~ A-T20）

新增测试类：[Phase28AActorSystemAuditTest.java](file:///d:/development/DC/director/src/test/java/com/director/actor/runtime/Phase28AActorSystemAuditTest.java)（8 个测试方法完整覆盖 `A-T01 ~ A-T20`，零弱化既有测试，未将缺陷行为固化为正确契约）：

| 编号 | 覆盖场景 | 对应测试方法 | 真实覆盖等级 | 结果 |
|---|---|---|---|---|
| `A-T01 ~ A-T02` | Actor 身份隔离、注册创建与移除 | `aT01_aT02_actorIdentityIsolationAndRegistryLifecycle` | **UNIT** | PASS |
| `A-T03 ~ A-T05` | 同时间戳重复采样、连续播放 vs 直接跳转、反向跳转与循环 | `aT03_aT04_aT05_samplingDeterminismForwardReverseSeekAndLoop` | **UNIT** | PASS |
| `A-T06 ~ A-T09` | 暂停编辑缓存失效、轨道静音所有权、工程切换替换、同 UUID 跨工程缓存隔离 | `aT06_aT07_aT08_aT09_cacheInvalidationMuteOwnershipAndSameUuidCrossProjectIsolation` | **UNIT** | PASS |
| `A-T10 ~ A-T12` | 动画资产引用计数、骨架类型兼容、左裁剪源时间映射 | `aT10_aT11_aT12_assetReferencesRigCompatibilityAndSourceTimeTrim` | **UNIT** | PASS |
| `A-T13 ~ A-T14` | 连续播放窗口事件防重复消费、道具挂载/卸下与确定性回退 | `aT13_aT14_eventConsumptionProtectionAndDeterministicPropReplay` | **UNIT** | PASS |
| `A-T15 ~ A-T18` | 真实 Undo/Redo、`editRevision` 传播、DTO 往返、`.director` ZIP 实际条目核验 | `aT15_aT16_aT17_aT18_undoRedoDirtyPropagationDtoRoundTripAndArchiveContents` | **INTEGRATION** | PASS |
| `A-T19` | Preview vs Export 采样一致性与粒子导出显式阻断 | `aT19_previewAndExportSamplingParityAndParticleExportFailFast` | **UNIT** | PASS |
| `A-T20` | 1 / 10 / 50 / 100 演员纯模型层采样耗时观察 | `aT20_multiActorModelLayerSamplingBenchmark_1_10_50_100` | **UNIT (MODEL-LAYER)** | PASS |

---

## 13. 性能观察结果（纯模型层基准，非客户端渲染 FPS）

> **重要说明**：以下数据来自 `A-T20` 在测试 JVM 中对 `EntityClipSampler.sampleSnapshot()`（含 `EntitySpawnClip` + 3 路点 `ActorRouteClip`）连续采样 `60` 帧的实测结果，**仅反映模型层 CPU 采样耗时，不代表 Minecraft 客户端渲染 FPS 或显存占用**。

| 演员数量 | 采样帧数 | 总耗时（ms） | 平均单帧模型采样耗时（ms/frame） |
|---:|---:|---:|---:|
| 1 | 60 | `3.434` | `0.0572` |
| 10 | 60 | `8.894` | `0.1482` |
| 50 | 60 | `37.456` | `0.6243` |
| 100 | 60 | `28.084` *(JIT 预热后)* | `0.4681` |

**模型层结论**：纯时间线采样在 100 演员规模下仍低于 `0.7 ms/frame`，当前主要性能热点位于运行时层的重复姿态求解（`ACT-A-18`）、静音注视热路径（`ACT-A-10`）以及主线程同步皮肤/模型 IO（`ACT-A-19`）。

---

## 14. 冻结模块保护检查

- `git status --short` 实证：**`src/main/` 下修改文件数为 `0`**。
- 所有已冻结模块（B.3 渲染管线、Sodium/Iris、容器虚实交接与建拆动画、音频生成、摄像机、视频导出管线、世界定位、Timeline Schema v2、Archive Format v2、紧凑序列化、工程事务/世界交接/持久化恢复/BlockEntity NBT、工程 Dirty 与归档绑定）**100% 零改动**。

---

## 15. Phase 2.8-B—G 建议实施范围

| 后续阶段 | 建议目标（仅修确认缺陷，不推倒重构） |
|---|---|
| **Phase 2.8-B（生命周期与运行时）** | 修复 `ACT-A-02`（导出期间关闭 UI 保护）、`ACT-A-03`（同 UUID 预览实体旧 `Actor` 引用）、`ACT-A-04`（切档重绑 `ActorRegistry`）、`ACT-A-10`（静音轨道注视热路径）、`ACT-A-11`（`resetToEmpty` 立即通知清理）、`ACT-A-01A`（工作区 `model_changed` 置脏） |
| **Phase 2.8-C（动画资产与骨架）** | 修复 `ACT-A-08`（复制 Spawn 重分配 `spawnBoneAnimation` UUID）、`ACT-A-12`（切回 `CUSTOM` 兼容判断）、`ACT-A-13`（`resetToEmpty` 资产库一致性）、`ACT-A-01B`（加载时演员/资产悬空引用诊断） |
| **Phase 2.8-D（动作编排与约束）** | 修复 `ACT-A-05`（`applyBody` 保留俯仰/翻滚）、`ACT-A-07`（暂停 Seek → Play 事件双触发） |
| **Phase 2.8-E（路径与空间运动）** | 修复 `ACT-A-06`（裁剪 `ONCE` 路径 `motionWeight` 冻结滑步）、`ACT-A-14`（属性面板 `effectiveSpeed`） |
| **Phase 2.8-F（创作工作流与 UI）** | 修复 `ACT-A-09`（`changeType` 保留 `RigProfileStyle`）、`ACT-A-15`（删除 Redo 残留选区）、`ACT-A-16`（混合权重预览） |
| **Phase 2.8-G（导出一致性与性能）** | 优化 `ACT-A-18`（复用 `CommittedPose` 与 `RigWorldPose` 消除重复求解）、`ACT-A-19`（主线程皮肤/模型 IO 异步化或缓存优化） |

---

## 16. 必须进行的真机验收项目（MANUAL_REQUIRED）

1. 双手抓握 IK 与脚底接触 IK 在各种地形、坡度与极端目标点下的最终视觉外观。
2. 自定义方块拼接 / BBModel 模型的宿主网格抑制（`ActorScaleRendererMixin`）与实际鼠标精确拾取。
3. 玩家皮肤加载、Classic/Slim 切换与跨维度返回后的纹理重建表现。
4. 后台视频导出期间关闭 Director 界面后的演员画面完整性（复现/验收 `ACT-A-02`）。
5. 裁剪后的 `ONCE` 路径步态表现与身体分担注视叠加身体倾斜动画的视觉效果（验收 `ACT-A-05` / `ACT-A-06`）。
6. 10 / 50 演员同屏时的真实客户端 FPS、显存占用与离线视频导出画面一致性。

---

## 17. 全量构建验证记录

- **执行命令**：`.\gradlew.bat test build --rerun-tasks`
- **构建结果**：**`BUILD SUCCESSFUL in 4m 32s`**（`9 actionable tasks: 9 executed`）
- **测试统计（JUnit XML 实测）**：
  - 测试套件总数：`506`
  - 测试用例总数：`3,146`（新增 `8` 个审计测试方法）
  - 通过数量：`3,143`
  - 失败数量：`0`
  - 错误数量：`0`
  - 跳过数量：`3`（均为既有 FFmpeg 集成测试）
- **构建产物**：
  - `build/libs/director-1.0.0.jar`（`21,785,776` bytes）
  - `build/libs/director-1.0.0-sources.jar`（`11,073,670` bytes）
- **停止条件确认**：生产代码修改数量为 **`0`**，已停止于 Phase 2.8-A，未提前进入 Phase 2.8-B。
