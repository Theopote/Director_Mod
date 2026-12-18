# Phase 1.5 — 资产系统、引用完整性与资源生命周期专项

## 1. 审查基线

| 项 | 值 |
|----|----|
| 任务书审查基线 | `8d51b94ff86479f2ba9d7446cf0d2e6b01a77d66` |
| 工作区起始 HEAD | `9fbca9aafd386b445fb8acdc5b599d5cbfcfa33d`（属性面板过滤 UI，非本轮资产范围） |
| 前置报告 | `phase-1.4-command-undo-redo.md`、`phase-1.4.1-command-final-closure.md` |
| 本轮范围 | DIR-014-00 … DIR-014-13 |
| 明确禁止 | 统一 AssetManager / 第三方资产框架 / 重写命令或 Timeline / Camera·Gizmo 数学 / Animation Engine / 渲染导出 / Phase 1.6 |

先审计真实调用链，再做最小必要修改。完成后停止，等待独立验收。

## 2. 任务结论总表

| ID | 主题 | 结论 | 代码修改 |
|----|------|------|----------|
| DIR-014-00 | 前置遗留（弹窗/重入/测试/补偿） | **已修复** | DialogManager、History、DeleteTrack、真实测试 |
| DIR-014-01 | 资产系统盘点 | **审查完成** | 报告矩阵；无新架构 |
| DIR-014-02 | 身份与唯一性 | **已加强** | `addIfAbsent` / `addActorIfAbsent` |
| DIR-014-03 | 引用完整性 | **已加强** | 路径引用计数；诊断既有 |
| DIR-014-04 | 删除/替换/撤销 | **部分加强** | 路径删除拒引用；动画删除既有保护 |
| DIR-014-05 | 导入与路径 | **审查通过（证据）** | BbModel/Animation 导入既有校验 |
| DIR-014-06 | 骨骼/模型/动画兼容 | **审查通过** | RigDefinition 校验；Diagnostics |
| DIR-014-07 | 共享与实例隔离 | **审查通过** | Pose/草稿/定义分层既有 |
| DIR-014-08 | 异步与跨工程 | **审查通过（残留）** | Animation `bindWorld`；皮肤 `clearAll` |
| DIR-014-09 | 缓存与释放 | **审查通过（残留）** | Skin invalidate；RRP debounce |
| DIR-014-10 | 资产库保存加载 | **审查通过** | SaveGuard / 原子写 / 重复 ID |
| DIR-014-11 | 资产 UI 诊断 | **部分** | 路径删除可用性提示；其余审计 |
| DIR-014-12 | 回归测试 | **已补充** | 见第 9 节 |
| DIR-014-13 | 构建与交付 | **本报告 + BUILD SUCCESSFUL** | — |

## 3. DIR-014-00 前置遗留修复

### 3.1 恢复保存弹窗（R01）

`DialogManager` 现区分：

| 状态 | 职责 |
|------|------|
| `recoveredSaveOpenRequested` | 下一帧一次性 `ImGui.openPopup` |
| `recoveredSavePopupOpen` | 当前 modal 开闭（标题栏/Esc 可翻转） |
| `recoveredSaveAwaitingDecision` | 是否仍等待用户决定 |
| `PendingRecoveredSave` | revision + Path（`ProjectCommandsImpl`） |

确认/取消按钮在 `finally` 中调用 `ImGui.closeCurrentPopup()`；确认回调异常仍清理 Java 状态。

### 3.2 历史重入（R02）

`mutatingHistory` 现覆盖整个 `undo`/`redo`（含 `discardUncommittedEdits`）。  
`timeline_reset` / `project_restored` 在突变期间 **延后** `clear()`，避免 `removeLast` 撞空栈；结束后再清空。  
Undo/Redo 期间检测 `projectRevision` 变化则中止栈移动。

### 3.3 DeleteTrack 补偿（R03）

`compensateExecute`：若轨道仍在但音频已解绑，恢复 `restoreAudio`；不再因 `present` 提前空返回而漏补音频。

### 3.4 真实测试（R04）

| 测试 | 真实性 |
|------|--------|
| `armPendingKeyframeGizmoForTests` + discard/undo | 真实 `pendingGizmoUndo` |
| `commitGizmoUndoTransaction(model)` | 真实提交路径 |
| `setMaxHistorySize(50→15)` 裁剪 | 真实动态缩容 |
| `projectRestoredDuringUndoDefersClear…` | 突变中 restore |
| Dialog one-shot / Esc dismiss | 状态机断言 |

## 4. 资产系统清单（DIR-014-01）

| 资产 | 权威所有者 | ID | 持久化 | 主要引用方 | 缓存/运行时 |
|------|------------|----|--------|------------|-------------|
| Actor / ActorGroup | `ActorRegistry` / `ActorRegistryManager` | UUID | `ActorRegistryPersistence` | Timeline `ActorRef`、关系/注视 | Preview、Skin |
| Custom Model | `CustomModelLibrary` | String | `CustomModelPersistence` | Actor `customModelId` | RRP / Preview cuboids |
| Custom Rig | `CustomRigLibrary` + `RigDefinitions` | String | `CustomRigPersistence` | Actor `customRigId`、Model `rigId`、Animation | Pose 采样 |
| Animation Asset | `AnimationAssetLibrary` | String | `AnimationAssetPersistence` | EntityAnimationClip / Spawn 层 | 采样缓存 |
| Built-in Animation | `AnimationLibrary` | String | 内置 | 同上 | — |
| Actor Path | `ActorPathLibrary` / `ActorPathLibraryManager` | UUID | `ActorPathPersistence` | `ActorRouteClip.sourcePathId` | Path 编辑草稿 |
| Saved Pose | `ActorSavedPoseLibrary` | 索引/名称 | 世界文件 | 姿态库 UI | 缩略图 |
| Skin Texture | 演员字段 `skinFileName` | Actor UUID 缓存键 | 世界皮肤目录 | Preview | `ActorSkinTextureManager` |
| Voxel Preset | `VoxelPresetLibrary` | 名称 | 预设文件 | Voxel 工具 | — |
| Container | `ContainerManager` | UUID | `ContainerPersistence` | Timeline clip 绑定 | 序列缓存 |
| Audio | Clip 内嵌事件 / 声音 ID | 事件名 | Timeline JSON | AudioTrack | 音频服务缓冲 |

**不**引入统一 AssetManager。持久化资产 / 临时草稿 / 派生 Pose / GPU 纹理已在上表区分。

## 5. 身份与唯一性（DIR-014-02）

| 库 | 加载重复 ID | 编辑插入 | 本轮变更 |
|----|-------------|---------|----------|
| ActorRegistry | `seenActors` 跳过；部分加载禁写 | `registerActor` 可替换（load/undo） | 新增 `addActorIfAbsent` |
| AnimationAssetLibrary | 加载抛 Duplicate | `addIfAbsent` | 既有 |
| CustomModelLibrary | 加载抛 Duplicate | 原 `register` 可覆盖 | 新增 `addIfAbsent` |
| CustomRigLibrary | 加载抛 Duplicate | 原 `register` 可覆盖 | 新增 `addIfAbsent` |
| ActorPath | Persistence 拒绝非法/重复 | `generateUniqueName`；复制新 UUID | 既有 |
| BbModel 导入 | — | `requireNewId` / `requireNewModelId` | 既有 |

重命名：路径/动画改名保留 UUID/String id；引用按 id 不解绑。  
Undo 恢复：DeleteActor / 动画删除 / 路径删除均按对象身份恢复。

## 6. 引用关系与删除语义（DIR-014-03 / 04）

```
TimelineTrack(Actor) ──ActorRef──► Actor
Actor ──customRigId──► RigDefinition
Actor ──customModelId──► CustomModelDefinition ──rigId──► Rig
EntityAnimationClip / Spawn ──animationId──► AnimationAsset | Built-in
ActorRouteClip ──sourcePathId──► ActorPathDefinition
Camera/Light look-at ──actor UUID──► Actor
Container clip ──containerId──► Container
```

诊断：`ActorProjectDiagnostics.scan` 报告 MISSING_* / INCOMPATIBLE_RIG / MODEL_RIG_MISMATCH 等，**不**按名称静默改绑。

| 删除入口 | 引用检查 | Undo |
|----------|----------|------|
| `ActorDeletionService` → `DeleteActorCommand` | 执行前身份/轨道校验；清理外引用 | 恢复演员、轨道、引用、选择 |
| `ActorAnimationAssetEditing.delete` | `referenceCount > 0` 拒绝 | StateChange 恢复资产 |
| `ActorPathEditing.remove` | **本轮** `ActorPathReferences` 拒绝 | StateChange 恢复路径 |
| `DeleteTrackCommand` | 不删 Actor；本轮补偿音频 | 恢复轨道/灯/音频 |

共享资源：删单个 Actor 不删 Custom Model/Rig/Animation（资产库独立）。

## 7. 导入、兼容、隔离、异步、缓存、持久化（DIR-014-05…10）

**导入（审查）：**  
`BbModelImporter` / `BbModelAssetEditing`：解析成功后再入命令；失败不入库；ID 冲突抛错。  
`AnimationAssetPersistence.importAsset`：格式/版本/大小限制；先解析再改库。  
损坏文件：加载失败 `SAVE_GUARD.loadFailed`，保留原库或禁写（Phase 1.2/1.3 机制）。

**兼容（审查）：**  
`RigDefinition` 拒绝环与重复骨；`ActorRigCompatibility`；Diagnostics 报告不兼容。  
**未改**插值/IK/混合数学。

**实例隔离（审查）：**  
共享定义 + Actor 实例配置 + 运行时 Pose + Gizmo draft。  
`PlayerActorRenderPoses` 用 `pose.copy()`；Camera KF `setPosition` 拷贝 Vector3f。

**异步（审查）：**  
`AnimationAssetLibrary.bindWorld` 换世界清库；`ActorSkinTextureManager.clearAll` 切世界；RRP debounce `cancel`。  
**残留：** 部分纹理/网格异步完成帧与 revision 绑定需真机抽查（未确认污染路径未改）。

**缓存（审查）：**  
Skin `invalidate`/`clearAll`；`CustomModelResourceCache` 按 content key；Preview `remove(actorId)`。  
**残留：** 删模型后 GPU 条目是否立即释放依赖客户端资源包重载，真机清单覆盖。

**持久化（审查）：**  
各库 `ActorLibrarySaveGuard` + `WorldJsonFile` 原子写；部分恢复禁回写；schema 版本校验。  
跨文件工程协调 → Phase 1.6。

## 8. 资产 UI（DIR-014-11）

- 路径删除：`ActorPathEditAvailability` 增加 in-use 提示。  
- 动画删除：既有引用拒绝文案。  
- Diagnostics 面板可显示缺失引用（既有）。  
- **残留：** Undo 后 Inspector/Selection 同步（Phase 1.4.1 R05）仍归业务 UI，非本轮全量重构。

## 9. 测试与断言（DIR-014-12）

| 类.方法 | 断言 |
|---------|------|
| `DialogManagerRecoveredSavePopupTest.showSetsOneShotOpenRequest` | 一次性 open 请求 |
| `…titleBarOrEscDismissCancelsPendingDecision` | Esc/关窗取消 |
| `TimelineCommandHistoryLifecycleTest.shrinkingCapacityTrimsOldestUndo` | 50→15 裁到 15 |
| `…projectRestoredDuringUndoDefersClearWithoutCrashing` | 突变中 restore 后清栈 |
| `TimelineCommandEditSessionSafetyTest.pendingGizmoDiscardRestoresPreDragSnapshot` | 真实 pending 恢复 |
| `…discardUncommittedCameraEditBeforeUndoDoesNotOverwriteHistory` | discard→undo 顺序 |
| `…continuousDragGestureCommitsSingleHistoryEntry` | 一次提交一条历史 |
| `ActorPathReferencesTest.referenceCountCountsRouteClips` | 引用计数 |
| `…deleteReferencedPathIsRejectedWithoutMutation` | 拒删、无历史 |
| `…deleteUnreferencedPathSucceeds` | 可删 + Undo 恢复 |
| `AssetIdentityIsolationTest.addActorIfAbsent…` | 不覆盖异实例 |
| `…customModelAddIfAbsentDoesNotOverwrite` | 模型 ID |
| `…customRigAddIfAbsentDoesNotOverwrite` | 骨骼 ID |
| 既有 `ActorProjectDiagnosticsTest` / `AnimationAsset*` / `ActorRegistryPersistence*` / `BbModel*` | 继续通过 |

## 10. 实际修改文件

| 文件 | 变更 |
|------|------|
| `DialogManager.java` | 一次性 open；Esc；closeCurrentPopup finally |
| `TimelineCommandHistory.java` | 重入覆盖 discard；延后 clear；revision 检查 |
| `DeleteTrackCommand.java` | 轨道仍在时恢复音频 |
| `CameraPathEditController.java` | 测试钩子；commit(model) |
| `ActorPathReferences.java` | **新增** |
| `ActorPathEditing.java` / `ActorPathEditAvailability.java` | 引用保护 |
| `ActorRegistry.java` | `addActorIfAbsent` / `addGroupIfAbsent` |
| `CustomModelLibrary.java` / `CustomRigLibrary.java` | `addIfAbsent` |
| 测试若干 | DIR-014-00 + 身份/路径 |
| 本报告 | `docs/reviews/phase-1.5-asset-integrity-lifecycle.md` |

## 11. 修改前后行为差异

| 场景 | 修改前 | 修改后 |
|------|--------|--------|
| 恢复保存弹窗每帧 | `openPopup` 每帧 | 仅 openRequested 一帧 |
| Undo 时 discard 重入 | discard 外无守卫 | 整段 mutatingHistory |
| 执行中 project_restored | 可能边 undo 边 clear | 延后 clear |
| 删仍被引用的路径 | 可删导致 MISSING_PATH | 拒绝并提示 |
| 模型/骨骼编辑插入 | 仅 register 覆盖 | 可用 addIfAbsent |
| Camera 拖动 Undo 测试 | 未建 pending | 真实 pending 事务 |

## 12. 已确认问题 vs 未确认风险

| 类型 | 项 |
|------|-----|
| 已确认并修复 | 弹窗每帧 open；History discard 重入；路径可删在用资源；DeleteTrack 音频补偿缺口；弱测试 |
| 已确认机制（未改架构） | Diagnostics 缺失引用；动画删前引用检查；加载重复 ID 拒绝；SaveGuard |
| 未确认 / 残留 | RRP/纹理异步与切世界竞态真机验证；删模型后 GPU 释放时效；Undo 后 UI Selection；路径删除后 clip 仍可手动清引用的产品流程；跨文件保存 → 1.6 |

## 13. 构建结果

```text
.\gradlew.bat test build
BUILD SUCCESSFUL in 34s
9 actionable tasks: 7 executed, 2 up-to-date
```

Minecraft 真机测试：**未进行**。

## 14. Minecraft 人工测试清单

1. 恢复工程 Save → Esc/关窗/取消：不写盘；确认异常后弹窗不再卡住。  
2. Camera 关键帧拖动中 Undo：先回拖前再撤销上一步。  
3. 路径绑定到 Route Clip 后库内删除：应禁用/报错；解绑后再删成功，Undo 恢复。  
4. 动画仍被引用时删除：拒绝。  
5. Blockbench 导入冲突 ID：拒绝且不污染库。  
6. 切换存档：旧皮肤/自定义模型预览不串到新档。  
7. 删除自定义模型后切档再开：无残留错误网格（抽查）。  
8. Diagnostics：缺失模型/动画/路径有提示且不改绑。

## 15. 剩余问题与后续归属

| 风险 | 优先级 | 归属 |
|------|--------|------|
| 跨文件工程保存协调 | P2 | Phase 1.6 |
| Undo 后 UI Selection/Inspector | P2 | 业务 UI 专项 |
| 异步纹理/RRP 与切世界 | P2 | 真机 + 必要时最小补丁 |
| 模型/骨骼删除的引用查询 UI | P3 | 资产库面板增强 |

## 16. 本轮结束

Phase 1.5 完成。**停止修改**，等待独立验收，**不**自动进入 Phase 1.6。
