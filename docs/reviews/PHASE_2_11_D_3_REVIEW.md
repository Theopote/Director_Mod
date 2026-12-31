# Phase 2.11-D.3 — 世界空间编辑体验与工具交互一致性专项审查报告

> **工作原则**：Audit First、Fix Only Confirmed Issues（不重构世界输入/全局鼠标右键分发/Gizmo/渲染管线，不接管并行开发的群演避碰绕行算法，保持现有 Fabric + ImGui Dockspace 架构）
> **前置状态**：Phase 2.11-A（27/27 正式冻结）、Phase 2.11-B（条件性冻结）、Phase 2.11-C（26/32 条件性冻结）、Phase 2.11-D.1（33/33 正式冻结）、Phase 2.11-D.2（39/39 正式冻结）
> **真机验收结论**：**基本通过 / 条件性冻结（CONDITIONAL PASS / CONDITIONAL FROZEN）**——核心世界空间编辑、放置、Gizmo、路径拾取与导出无辅助元素已验证通过，但部分选择操作（如搜索过滤后的边界选区及隐藏选区批量保护）未完整覆盖；未测试项保持 `[未测试]`，不标记为已通过，相关收口问题已转入 Phase 2.11-D.4 统一处理。

---

## 1. 实际审查基准 Commit SHA

- **开发前实际 HEAD**：`0fb8bde635d9437973888a24c5d1cacb9d1e124e`（`Phase 2.11-D.2: timeline editing consistency, selection pruning, draft rollback, and review report`）

---

## 2. 并行工作区状态及保护策略

审查与实施全过程均严格保护工作区中正在并行开发的 7 个群演/绕行未提交文件，**零修改、零回退、零暂存、零提交**：
- `src/main/java/com/director/actor/animation/ActorPerformance.java`
- `src/main/java/com/director/ui/actor/pose/CrowdTraffic.java`
- `src/main/java/com/director/ui/actor/pose/EnsembleAvoidance.java`
- `src/main/java/com/director/ui/actor/pose/EnsemblePreview.java`
- `src/main/java/com/director/ui/actor/pose/SequenceRoutes.java`
- `src/main/java/com/director/ui/actor/pose/SequenceTerrain.java`
- `src/main/java/com/director/ui/actor/pose/SequenceDetour.java`

已提交的并行成果（单人/双人/群演试演、自定义队形与贴地避碰、世界走位预览、多角色联合避让与中点绕行）亦完整保留。

---

## 3. 世界空间工具操作矩阵

| 工具 / 控制器 | 启动入口 | 左键行为 | 右键行为 | ESC / 确认 / 取消 | 锁定 / 播放 / 导出守卫 | 切换 / 关闭 / 断连清理 |
|---|---|---|---|---|---|---|
| **通用场景选择** (`SceneObjectSelectTool` / `SceneObjectPickController`) | 工具栏默认工具 (`scene_select`) | 射线拾取（灯光 > 演员路径 > 摄像机路径 > 演员 > 体素）；点空清选 | 不拦截 | — | 导出禁用；避让放置/拾取/Gizmo | 断连清非选区工具与选择 |
| **选区与容器工具** (8 个 `SelectionTool`) | 工具栏 `ToolGroup.SELECTION` | 点击/拖拽选方块（Shift 累加）；盒选面手柄 | 工具语义确认/取消 | 工具语义取消 | `MouseMixin` 导出拦截；导出跳过渲染 | 断连 `deactivateCurrentTool` |
| **演员拖拽放置** (`ActorWorldDragPlacer`) | 演员/演员组列表左键拖拽 | 拖入世界松手提交 `placeBatch` | 取消 | ESC / 右键 / 失焦 / 导出取消 | 校验播放、拖动、导出、窗口聚焦、演员存活 | 关闭/断连统一 `cancel()` |
| **演员虚影放置** (`ActorPlacementController`) | `startPlacement(name, type)` | 跟随光标预览 | 放置演员+轨道+片段 | ESC 取消 | **本轮补齐**：导出拦截 + 工程修订号变更自动取消 | **本轮补齐**：关闭/切工具/断连/切维度均 `cancelPlacement()` |
| **演员/组/骨骼/注视 Gizmo** | 选中演员/组/骨骼姿态工具 | T/R/S 手柄拖动；注视模式左键点选 | — | ESC 取消拖动不入 Undo | 校验轨道锁、播放、拖动、导出；**本轮修复**：`ActorGroupGizmoController` 不再抢占路径/骨骼 Gizmo | 断连清 `ActorSelectionHub` 与 `ActorBoneGizmoController` |
| **演员路径工具** (`ActorPathTool` / `ActorPathController`) | 工具栏 (`actor_path`) 或通用拾取 | 航点拾取/Gizmo 拖动；贴地绘制；双击结束 | 锚点模式加点 | ESC 取消拖动/草稿 | 轨道锁 + 导出拒绝 | 切工具/断连 `deactivate()` |
| **摄像机路径编辑** (`CameraPathEditTool` / `CameraPathEditController`) | 工具栏 (`camera_path_edit`) | 关键帧/Orbit/Dolly/Crane 拾取、Gizmo 拖动、框选、双击插点 | 取消活跃 Gizmo 拖动 | ESC/右键恢复快照 | 轨道锁 + **本轮补齐**：`canDeleteKeyframes` 校验播放/拖动/导出 | 切工具/断连 `deactivate()` |
| **摄像机世界点拾取** (`CameraLookAtTargetPicker`) | 属性面板拾取按钮 | 左键确认（单步 Undo） | 取消 | ESC/右键取消 | 轨道锁 + 导出 + **本轮补齐**：播放/拖动/断连/失焦自动取消 | 关闭/切工具/断连/切维度均 `cancel()` |
| **灯光放置/瞄准/Gizmo** (`PointLightController`) | 灯光面板或选中灯光自动挂接 | 线灯确认/聚光瞄准/Gizmo 拖动 | 放置点光源/线灯端点或取消瞄准 | 分层 ESC：瞄准→放置→拖动→停止 | 权威校验单灯锁/组锁/多选/导出 | 切工具/关闭/断连统一 `stop()` |
| **体素 Gizmo 与放置** (`VoxelGizmo` / `VoxelPlacementDialog`) | 选中体素片段/关键帧自动激活 | T/R/S 单步提交 | — | 弹窗取消/ESC | 完整校验导出/播放/拖动/轨道锁/隐藏/静音/Solo | 关闭与录制前 `stop()` + `clearPreview()` |
| **世界定位** (`WorldFocusService`) | 时间线片段/路径/灯光 + **本轮新增：容器管理面板右键** | 只读 45° 自动取景 + 3s 高亮 | — | 请求 ID + epoch 自动失效 | 导出/播放/拍摄预览/世界/载具守卫，零 Undo 零脏标记 | 断连与切维度 `onWorldChangedOrDeactivated()` |

---

## 4. D.1 遗留搜索及定位问题处理结果（C & I）

- **容器管理面板世界定位（I）**：
  - 在 `WorldFocusTargetResolver` 中抽出公共 `resolveContainer(Container, float)`（被已有 `resolveContainer(TimelineClip, float)` 复用，零重复逻辑）；
  - 在 `WorldFocusService` 中新增 `focusContainer(TimelineModel, Container)`（复用同一套导出/播放/预览/世界/载具守卫与 45° 自动取景高亮管线）；
  - 在 `ContainerTreeInteractionHandler.renderContainerContextMenu()` 增加“在世界中定位”右键入口，空容器/导出中/播放中正确禁用。
- **搜索与范围选择（C）**：
  - `ContainerPanelController` 新增 `setFilteredVisibleOrder(List<Container>)`，由 `ContainerTreeRenderer` 在搜索/筛选启用时同步当前可见行顺序，使容器树 Shift 范围选择严格遵循过滤后的可见顺序，不再穿透选中隐藏容器；
  - `ActorProjectPropertyAdapter` 将易错位的裸索引 `lastClickedActorIndex` 替换为稳定锚点 `UUID lastClickedActorId`，并将“从选中项创建演员组”和 3D 拖拽批量放置严格限定在当前可见 `filtered` 选区子集内。

---

## 5. 世界选择及面板联动机制

- `SceneObjectPickController` 按 `LIGHT_OR_ANCHOR > ACTOR_PATH > CAMERA_PATH > ACTOR_ENTITY > VOXEL_GRAPHIC` 优先级拾取，导出期间禁用，并向活跃的放置/拾取/Gizmo 让位；
- 延续 D.1 / D.2 已修复的选区归属校验与失效选区裁剪机制；选定未激活摄像机轨道/片段不改变成片输出轨道。

---

## 6. 放置及拾取机制

- 演员拖拽放置（`ActorWorldDragPlacer`）、演员虚影放置（`ActorPlacementController`）、灯光放置（`PointLightController`）、体素放置（`VoxelPlacementDialog`）与世界点拾取（`CameraLookAtTargetPicker`）均验证落点有效性与 UI 指针遮挡（`isPointerOverDirectorUi()`）；
- 本轮补齐了 `ActorPlacementController` 的导出锁拦截与工程修订号变更取消，以及 `CameraLookAtTargetPicker` 的播放/拖动/断连/失焦自动取消。

---

## 7. Gizmo 编辑事务

- 所有 Gizmo（演员、演员组、骨骼、摄像机路径、灯光、体素）均采用“开始捕获快照 → 拖动预览 → 释放单步 Undo / ESC 回滚”事务；
- 本轮修复了 `ActorGroupGizmoController` 在 `CameraPathEditController` / `ActorPathController` / `ActorBoneSelectionController` 活跃时每帧抢占 `GizmoManager` 的冲突，并在 `GizmoRenderEvents.pollInteraction()` 中增加窗口失焦安全收口。

---

## 8. 路径及目标拾取规则

- 演员路径与摄像机路径（Custom / Bezier / Dolly / Orbit / Crane / Follow / Recorded）保持既有采样与插值算法不变；
- `ToolRegistry.activate()` 切换工具时同步终止上一工具的 `PointLightController`、`ActorPlacementController` 与 `CameraLookAtTargetPicker`，防止连续工具切换后残留输入捕获。

---

## 9. 世界输入捕获及工具生命周期

- 全局鼠标右键分发架构（`MouseMixin` / `DirectorMouseRouting`）保持冻结不变；
- 补齐窗口失焦（Alt-Tab）保护：`MouseMixin.onCursorPos()` 在 `!client.isWindowFocused()` 时自动释放中键镜头拖动 `director$isDragging`；`GizmoRenderEvents.pollInteraction()` 在失焦时收口 Gizmo 拖动状态；
- `DirectorScreen.performCloseCleanup()`、`DirectorClient.cleanupSessionOnDisconnect()` 与 `observeClientDimension()` 统一清理 `ActorPlacementController`、`ActorWorldDragPlacer`、`CameraLookAtTargetPicker`、`CameraPathEditController`、`ActorPathController`、`ActorBoneGizmoController`、`PointLightController`、`ActorAnimationAssetPanel` 待确认弹窗回调及 `ToolRegistry` 非选区工具。

---

## 10. 世界辅助元素隔离

- 经源码核实，`DirectorRendererRegistry.shouldSkipInExport()` 在 `VideoExportManager.isExporting() || VideoRenderPipeline.isExportWorldPass()` 期间严格跳过全部编辑辅助层（`CameraPath`、`CameraPathDebug`、`Gizmo`、`ToolPreview`、`Selection*`、`HoverHighlight`、`InteractionHints`、`ContainerBounds`、`WorldFocusHighlightOverlay`、`ContainerHighlight`、`BlockVisualOverlay`、`SelectionReplacementPreview`、`ActorPath`、`ActorLookAtVisualizer`、`ActorBoneOverlay`、`PointLights`）；
- `VoxelRenderer.renderClips()` 与 `CameraHudOverlayRenderer.render()` 各自独立校验导出标志；
- 本轮补齐 `ActorPlacementController` 导出自动取消，彻底消除虚影实体进入导出画面的可能。

---

## 11. 群演预览隔离机制（Section 13 / L）

- **只读与草稿隔离**：`EnsembleUpdate.inspect()` 与 `EnsemblePreview.validate()` 严格只读，采纳建议仅更新 `EnsemblePanel` 本地草稿不改动正式时间线；`DirectorScreen.render()` 每帧清零 `SequenceRoutePreview`；
- **本轮修复两项隔离缺口**：
  1. `ActorAnimationAssetPanel` 改为同时检测 `ownerModel != model || ownerProjectRevision != model.getProjectRevision()`，解决同实例 `TimelineModel` 内部新建/切换工程未触发重置的问题，并新增 `clearPendingModals()` 在工程切换、演员切换和编辑器关闭时清空 `pendingConfirmAction` / `openConfirmModal` / `openSavePackModal` / `pendingPack`；
  2. `SoloStagingPanel.draw()` 在 `model.isPlaying() || model.isScrubbing()` 时跳过 `SequenceRoutePreview.show(...)`，防止正式播放期间残留单人走位预览线。

---

## 12. 已确认缺陷及潜在风险

| 编号 | 级别 | 位置 | 问题描述 | 本轮状态 |
|---|---|---|---|---|
| D3-P1-01 | P1 | `ActorPlacementController.java`、`DirectorScreen.java`、`DirectorClient.java`、`ToolRegistry.java` | 缺少导出守卫与工程修订号检查，关闭/断连/切工具/切维度未取消虚影实体 | **已修复** |
| D3-P1-02 | P1 | `ActorGroupGizmoController.java` | 未检查 `CameraPathEditController` / `ActorPathController` / `ActorBoneSelectionController`，每帧抢占 `GizmoManager` | **已修复** |
| D3-P1-03 | P1 | `ActorAnimationAssetPanel.java`、`DirectorScreen.java` | 仅比对 `ownerModel != model` 漏检同实例切工程；`pendingConfirmAction` 等弹窗回调在切工程/切演员/关闭时未清理 | **已修复** |
| D3-P1-04 | P1 | `ContainerPanelController.java`、`ContainerTreeRenderer.java`、`ActorProjectPropertyAdapter.java` | D.1 遗留 C：容器树 Shift 范围选择忽略搜索筛选；演员列表裸索引锚点易错位且多选建组/拖拽放置包含搜索隐藏演员 | **已修复** |
| D3-P2-01 | P2 | `WorldFocusTargetResolver.java`、`WorldFocusService.java`、`ContainerTreeInteractionHandler.java` | D.1 遗留 I：容器管理面板缺少独立世界定位入口 | **已修复** |
| D3-P2-02 | P2 | `SoloStagingPanel.java` | 正式播放期间仍发布 `SequenceRoutePreview` 辅助线 | **已修复** |
| D3-P2-03 | P2 | `CameraLookAtTargetPicker.java`、`CameraPathEditController.java` | 拾取器在播放/断连/失焦未自动取消；摄像机路径删除缺少播放/拖动/导出检查 | **已修复** |
| D3-P2-04 | P2 | `MouseMixin.java`、`GizmoRenderEvents.java` | 窗口失焦（Alt-Tab）后中键镜头拖动与 Gizmo 拖动可能卡在持续拖动状态 | **已修复** |
| D3-P2-05 | P2 | `DirectorMouseRouting.java` / `ContainerTreeInteractionHandler.java` | 观察项：选区工具激活时与部分模态世界工具的左键并存优先级、容器右键批量操作隐藏项提示横幅留待 D.4 评估收口（避免本轮触碰全局鼠标路由） | **已记录** |

---

## 13. 实际修改文件及原因

| 文件 | 类型 | 修改原因 |
|---|---|---|
| `src/main/java/com/director/client/focus/WorldFocusTargetResolver.java` | 修改 | 抽出公共 `resolveContainer(Container, float)`（D3-P2-01） |
| `src/main/java/com/director/client/focus/WorldFocusService.java` | 修改 | 新增 `focusContainer(TimelineModel, Container)`（D3-P2-01） |
| `src/main/java/com/director/ui/container/ContainerTreeInteractionHandler.java` | 修改 | 容器右键菜单新增世界定位入口（D3-P2-01） |
| `src/main/java/com/director/ui/container/ContainerPanelController.java` | 修改 | 新增 `setFilteredVisibleOrder()` 让 Shift 范围选择遵循搜索过滤（D3-P1-04） |
| `src/main/java/com/director/ui/container/ContainerTreeRenderer.java` | 修改 | 渲染树时同步过滤后的可见容器顺序（D3-P1-04） |
| `src/main/java/com/director/ui/properties/adapters/ActorProjectPropertyAdapter.java` | 修改 | 稳定 `UUID lastClickedActorId` 锚点 + 可见选区限定建组与 3D 拖拽放置（D3-P1-04） |
| `src/main/java/com/director/ui/actor/placement/ActorPlacementController.java` | 修改 | 补导出锁与工程修订号变更自动取消（D3-P1-01） |
| `src/main/java/com/director/ui/actor/group/ActorGroupGizmoController.java` | 修改 | 避让摄像机路径/演员路径/骨骼姿态工具的 Gizmo（D3-P1-02） |
| `src/main/java/com/director/ui/actor/pose/ActorAnimationAssetPanel.java` | 修改 | 追踪 `ownerProjectRevision` + 新增 `clearPendingModals()` 清理弹窗回调（D3-P1-03） |
| `src/main/java/com/director/ui/actor/pose/SoloStagingPanel.java` | 修改 | 正式播放/拖动期间不再发布 `SequenceRoutePreview`（D3-P2-02） |
| `src/main/java/com/director/ui/camera/path/CameraLookAtTargetPicker.java` | 修改 | 播放/拖动/断连/失焦自动取消拾取（D3-P2-03） |
| `src/main/java/com/director/ui/camera/path/CameraPathEditController.java` | 修改 | `canDeleteKeyframes()` 补播放/拖动/导出守卫（D3-P2-03） |
| `src/main/java/com/director/mixin/MouseMixin.java` | 修改 | 窗口失焦自动释放中键镜头拖动（D3-P2-04） |
| `src/main/java/com/director/client/gizmo/GizmoRenderEvents.java` | 修改 | 窗口失焦安全收口 Gizmo 拖动（D3-P2-04） |
| `src/main/java/com/director/ui/DirectorScreen.java` | 修改 | 关闭界面清理 `ActorPlacementController` 与 `ActorAnimationAssetPanel` 待确认弹窗（D3-P1-01/03） |
| `src/main/java/com/director/client/DirectorClient.java` | 修改 | 断连与切维度统一清理世界空间工具与拾取器（D3-P1-01/P2-03） |
| `src/main/java/com/director/ui/tools/ToolRegistry.java` | 修改 | 切换工具时终止 `ActorPlacementController` 与 `CameraLookAtTargetPicker`（D3-P1-01） |
| `src/test/java/com/director/client/focus/Phase211D3WorldEditingConsistencyTest.java` | 新增 | 5 项 D.3 世界空间编辑一致性回归测试 |
| `docs/reviews/PHASE_2_11_D_2_REVIEW.md` | 修改 | 记录 2.11-D.2 39/39 全部通过并正式冻结关闭 |
| `docs/reviews/PHASE_2_11_D_3_REVIEW.md` | 新增 | 本审查报告 |

---

## 14. 修改前后的操作流程对比

- **容器管理面板定位**：修改前需先找时间线片段再定位（未上时间线的容器无法一键世界聚焦）；修改后直接在容器右键菜单点击“在世界中定位”即可 45° 自动取景高亮。
- **搜索后 Shift 范围选 & 演员批量拖拽**：修改前容器树 Shift 选会把隐藏项一起选中，演员搜索后建组/拖拽会静默带入隐藏演员；修改后均严格限定在当前可见列表内。
- **连续切换世界工具 / 断连 / 失焦**：修改前切换工具或 Alt-Tab 后可能残留虚影演员、拾取态、抢占 Gizmo 或持续旋转视角；修改后自动干净退场，无状态残留。
- **同实例切换工程与正式播放**：修改前 `ActorAnimationAssetPanel` 在同实例切工程时可能保留旧草稿与待确认弹窗回调，单人走位预览在正式播放时残留；修改后自动按工程修订号重置并随正式播放隐藏预览。

---

## 15. 新增及调整的测试

- **新增**：`src/test/java/com/director/client/focus/Phase211D3WorldEditingConsistencyTest.java`（**5 / 5 通过**）：
  1. `worldFocusTargetResolverResolvesContainerDirectlyAndRejectsEmptyContainer`
  2. `focusContainerRejectsPlaybackAndNeverMutatesTimelineRevision`
  3. `containerTreeShiftRangeSelectRespectsFilteredVisibleOrder`
  4. `actorAnimationAssetPanelClearPendingModalsDropsStaleCallbacks`
  5. `disconnectClearsWorldPickersPlacementAndNonSelectionTool`

---

## 16. 全量测试及构建结果

执行命令：`.\gradlew.bat --no-daemon test remapJar`

- **构建结果**：`BUILD SUCCESSFUL in 2m 45s`
- **全量自动化测试**（解析 `build/test-results/test/TEST-*.xml`）：
  - 测试套件总数：**655**
  - 测试用例总数：**4,599**
  - 通过：**4,595**
  - 失败：**0**
  - 错误：**0**
  - 跳过：**4**（均为既有环境依赖跳过，无新增跳过）
- **构建产物**：`build/libs/director-1.0.0.jar`（`23,561,648 bytes` / **22.47 MiB**）

---

## 17. 无法通过自动化验证的项目

以下项目依赖真实 Minecraft 渲染、GLFW 输入与 GPU 光影，需由真机验收确认：
- 真实世界射线拾取、方块/坡道/台阶表面落点精度与 3D 拖拽放置手感；
- Gizmo XYZ 单轴/旋转/缩放拖拽手感、Alt-Tab 失焦恢复及连续切换世界工具交互；
- Sodium + Iris + BSL 下的辅助渲染表现与视频导出无辅助元素回归；
- 群演自定义队形、朝向箭头、分色路径、冲突位置及绕行建议的实际视觉与交互体验。

---

## 18. Phase 2.11-D.3 真机验收清单

### A. 世界选择及定位
- [未测试] 世界对象选择及取消正常
- [未测试] 世界选择与管理列表及属性联动正常
- [未测试] 容器管理面板世界定位正常
- [未测试] 各类型片段原有世界定位正常
- [未测试] 搜索过滤后的范围选择正常
- [未测试] 隐藏选择的批量操作范围明确
- [未测试] 定位及选择不产生未保存标记

### B. 对象放置
- [未测试] 单个演员拖拽放置正常
- [未测试] 多演员及演员组放置正常
- [未测试] 四种灯光放置正常
- [未测试] 体素图形放置正常
- [未测试] 落点预览与最终位置一致
- [未测试] 无效落点及拖回UI不会错误放置
- [未测试] ESC及右键取消无残留
- [未测试] 批量放置Undo/Redo正常

### C. Gizmo空间编辑
- [未测试] XYZ位置调整正常
- [未测试] 已有旋转及缩放操作正常
- [未测试] Gizmo与属性面板双向联动正常
- [未测试] 单轴约束及拖动预览正常
- [未测试] 取消拖动正确恢复原始状态
- [未测试] 切换对象后无旧Gizmo残留
- [未测试] 锁定对象无法错误变换

### D. 路径与目标拾取
- [未测试] 演员路径绘制及控制点编辑正常
- [未测试] 摄像机路径及Bezier控制柄正常
- [未测试] Dolly、Orbit及Crane世界拾取正常
- [未测试] 演员注视及摄像机目标拾取正常
- [未测试] 聚光灯瞄准及线灯端点编辑正常
- [未测试] 取消拾取不会修改原有数据
- [未测试] 连续切换不同世界工具正常

### E. 群演世界预览
- [未测试] 自定义队形及站位预览正常
- [未测试] 朝向箭头及分色路径显示正常
- [未测试] 冲突位置及绕行建议显示正常
- [未测试] 切换或刷新方案后无旧预览残留
- [未测试] 放弃建议不会修改正式工程
- [未测试] 试演及正式播放切换正常
- [未测试] 切换工程后无旧群演预览残留

### F. 输入及生命周期
- [未测试] ImGui输入不会穿透世界
- [未测试] 世界鼠标右键功能正常
- [未测试] ESC优先取消当前世界操作
- [未测试] 窗口失去焦点后无持续拖动
- [未测试] 删除编辑目标后状态正确清理
- [未测试] 关闭重开及切换世界正常
- [未测试] 空间编辑Undo/Redo及保存重开正常

### G. 辅助渲染及导出回归
- [未测试] 选择轮廓及各类辅助元素显示正确
- [未测试] 取消编辑及切换对象后辅助元素正确清理
- [未测试] Sodium + Iris + BSL环境下世界编辑正常
- [未测试] 导出视频无世界编辑辅助元素
- [未测试] 导出完成后世界编辑功能正确恢复

---

## 19. 留待 D.4 及发布前阶段的事项

- **留待 D.4（全局视觉、中英文与综合收口）**：
  - 剩余属性适配器（`Audio`/`Weather`/`Season`/`Time`）与管理面板中英文词条补齐；
  - D.2 留存的 3 项时间线观察项（非路径片段粘贴重叠语义、多选吸附排除全选集、`Ctrl+D` 快捷键绑定一致性）；
  - 导出期间重复“导出锁定”提示去重；
  - 容器树激活筛选时右键菜单隐藏选区提示评估。
- **留待发布前补充验收**：
  - Phase 2.11-C 的 6 项视频导出音频专项真机验收；
  - Phase 2.11-B 的长时间极限压力与显存观察项。

---

## 20. 是否建议进入 Phase 2.11-D.4

- **结论**：**Phase 2.11-D.3 已按「基本通过 / 条件性冻结（CONDITIONAL PASS / CONDITIONAL FROZEN）」收口，已进入 Phase 2.11-D.4（全局视觉、交互一致性与综合创作收口）**。未测试项保留 `[未测试]` 状态，不标记为已通过；复审中确认的 3 项收口问题（`CameraLookAtTargetPicker` 失焦取消、搜索隐藏对象批量操作保护、Gizmo 失焦取消语义与重聚焦防跳变）均已在 D.4 中统一修复并纳入综合回归。
