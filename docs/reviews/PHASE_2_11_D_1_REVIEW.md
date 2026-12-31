# Phase 2.11-D.1 — 全局管理面板、属性面板与交互一致性审查报告

> **工作原则**：Audit First、Fix Only Confirmed Issues（继续沿用现有 Fabric + ImGui Dockspace 架构，不重设计全局主题，不开展时间线快捷键/世界空间工具专项重构，不破坏已冻结模块及并行推进的演员表演试演功能）
> **前置状态**：Phase 2.11-A（27/27 正式冻结）、Phase 2.11-B（粗略真机基本通过，条件性冻结）、Phase 2.11-C（26/32 真机通过，0 失败，6 项音频专项待发布前补充验收，条件性冻结）

---

## 1. 实际审查基准 Commit SHA

- **开发前实际 HEAD**：`29d10a90d5f33d078084a656ab970e5900e7ac2c`（`feat(duet): 为双人表演重排添加试演预览`）
- **Phase 2.11-C 专项提交**：`c7dff1db1e7e653ecd5015a885c5066bf001cd09`
- **工作区基线状态**：开始审查时工作树干净（0 未提交改动）。

---

## 2. 最新并行修复及保留策略

以下在 Phase 2.11-C 之后落地的修复与并行功能均已**完整保留**，未发生任何回退：
- `996b36a1`：导出期间暂停实时粒子 Tick 及新生成效果粒子同帧提交（`VideoExportParticleMixin`、`ExportParticleControl`）。
- `2166e4b6`：音频参数刷新保留音效事件及降雪渲染增强（另在全量回归中发现并修复 `WeatherKeyframe.setWeatherType()` 在持久化/Undo 恢复从 `CUSTOM` 切回时覆写参数的回归，保持 `applyWeatherPreset()` 为显式预设应用入口）。
- `17c02db9`：导出雪花粒子与实时预览一致及动画方块邻格 AO 暗面修复。
- `03af081f..29d10a90`：并行推进的演员单人/双人/群演表演试演预览、起步转身、贴地移动与视口拾取功能。

---

## 3. 全局面板操作矩阵

图例：`已实现` = 已实现且正常；`不一致` = 已实现但存在不一致或局部缺口；`已修复` = 本轮确认缺陷并已修复；`不适用` = 该模块语义不适用；`未来项` = 当前未实现，按路线图归属后续阶段。

| 操作项 | ContainerPanel (+嵌入式属性/分组面板) | ActorsPanel (ProjectAdapter / PathLib) | LightsPanel (E.3 基线参考) | VoxelGraphicsPanel (Scene + Assets) | ActorAnimationAssetPanel | MenuBarPanel + DialogManager |
|---|---|---|---|---|---|---|
| 1. 创建入口 | 已实现（工具栏/选区接入） | 已实现 / 已实现 | 已实现 | 已实现 | 已实现 | 已实现（新建/打开/保存） |
| 2. 删除入口 | 已修复（`ConfirmClearAll` 作用域）；释放 vs 擦除 | 已修复（右键菜单补播放禁用） / 已实现 | 已实现 | 已实现（场景/资产） | 已实现（未引用资产） | 不适用 |
| 3. 重命名入口 | 已修复（GroupProps 同步与 Undo 合并） | 已实现 / 已实现 | 已实现（已修复跨灯污染） | 已实现 | 已实现 | 不适用 |
| 4. 复制入口 | 不适用（普通容器唯一性）；组支持复制粘贴 | 已实现（克隆）/ 已实现 | 已实现 | 已实现 | 已实现 | 不适用 |
| 5. 搜索及筛选 | 不一致（搜索隐藏选区留待后续统一） | 不一致（筛选与多选联动待统一） / 未来项 | 已实现（`LightSelectionScope`） | 已修复（批量替换遵循筛选 + 切工程重置） | 已实现 | 不适用 |
| 6. 单选 | 已实现 | 已实现 / 已实现 | 已实现 | 已实现 | 已实现 | 不适用 |
| 7. 多选 | 已实现（Ctrl + Alt 框选） | 已实现（Ctrl + 框选）/ 不适用 | 已实现（Ctrl） | 已实现（Ctrl，场景） | 不适用 | 不适用 |
| 8. 范围选择 | 不一致（Shift 范围未过滤隐藏节点） | 不一致（筛选切换锚点索引） / 不适用 | 已实现（Shift） | 未来项 | 不适用 | 不适用 |
| 9. 分组 | 已实现（树状层级组） | 已实现（`ActorGroup`）/ 不适用 | 已实现（轻量分组） | 已实现（按类型/按轨道视图） | 不适用（分类/货架） | 不适用 |
| 10. 锁定保护 | 已修复（`ContainerPropertyAdapter` 播放/拖动禁用） | 已修复（右键菜单与上下文禁用） / 已实现 | 已实现 | 已实现（`VoxelEdits` 校验轨道锁） | 已实现（只读/导出/引用保护） | 已实现（导出锁 + `SAVE_GUARD`） |
| 11. 右键菜单 | 已修复（同组名 ID 冲突 + 清空弹窗） | 已修复（补播放/拖动禁用） / 不适用 | 已实现 | 已实现 | 不适用（卡片按钮） | 不适用 |
| 12. 世界定位 | 不一致（时间线片段定位，无独立世界聚焦） | 已实现（放置/重定位）/ 已实现 | 已实现 | 已实现（定位 + 世界聚焦） | 不适用（试穿预览） | 不适用 |
| 13. 属性编辑 | 已修复（外部改名同步、空名不误脏、栈保护） | 已修复（去重标题、栈保护、切人清草稿） | 已实现（已修跨灯重命名污染） | 已实现 | 已实现 | 已实现（设置/布局/快捷键） |
| 14. Undo/Redo | 已修复（GroupProps 描述改失焦提交） | 已实现 / 已实现 | 已实现 | 已实现 | 已实现 | 已实现 |
| 15. 中英文支持 | 不一致（部分工具栏/树硬编码，归 D.4） | 已实现 / 不一致（归 D.4） | 已实现 | 已实现 | 不一致（归 D.4） | 不一致（部分确认弹窗，归 D.4） |
| 16. 窄面板适配 | 已实现（窄宽度隐藏图标 + 折叠） | 基本正常 / 已实现 | 已实现（双列表格） | 基本正常 | 已实现（响应式网格） | 已实现（窄屏隐藏徽章） |

> 注：音频、天气、季节、时间均以时间线自动化轨道/关键帧/片段适配器形式存在于 `PropertiesPanel` 中，本轮同步审查了 `AudioTimelineClipPropertyAdapter`、`WeatherKeyframePropertyAdapter`、`SeasonKeyframePropertyAdapter`、`TimeKeyframePropertyAdapter`、`CameraTrackPropertyAdapter`、`CameraKeyframePropertyAdapter`、`TimelineSelectionProperties` 与 `SelectionManager`。

---

## 4. 已确认的交互及布局问题

| 编号 | 级别 | 位置 | 问题描述 | 本轮处理 |
|---|---|---|---|---|
| D1-P0-01 | P0 | `ActorsPanel.java`、`DialogManager.java` | `ImGui.beginChild()` 返回 `false` 时跳过了 `ImGui.endChild()`，违反 Dear ImGui 栈配对契约，存在窗口折叠/裁剪时崩溃风险 | **已修复** |
| D1-P0-02 | P0 | `ContainerTreeInteractionHandler.java`、`ContainerDialogs.java`、`ContainerPanelState.java` | 容器右键“清空全部”在子窗口+右键弹窗内调用 `openPopup("ConfirmClearAll")`，与根级 `beginPopupModal("ConfirmClearAll")` 作用域不匹配，导致弹窗永远无法打开 | **已修复** |
| D1-P1-01 | P1 | `LightRigControls.java` | 正在编辑灯光 A 名称时切换到灯光 B，因 `if (!nameActive)` 阻断重置且未按灯光 ID 隔离 `inputText`，灯光 A 的名称草稿可能覆盖写入灯光 B | **已修复** |
| D1-P1-02 | P1 | `DirectorClient.java` | 世界断开连接时未清理 `SelectionManager`、`PropertyContextService`、`ActorSelectionHub`，残留旧世界悬空引用 | **已修复** |
| D1-P1-03 | P1 | `CameraInspectorSupport.java`、`CameraTrackPropertyAdapter.java`、`AudioTimelineClipPropertyAdapter.java` | 已删除/撤销的摄像机关键帧与路径片段在 `findOwnerTrack()` 中错误回退到 `active` 轨道；已删除的摄像机轨道与音频片段仍可继续在属性面板编辑 | **已修复** |
| D1-P1-04 | P1 | `ActorGroupPropertyAdapter.java`、`ContainerPropertyAdapter.java`、`ContainerPropertiesPanel.java`、`GroupPropertiesPanel.java` | `beginDisabled/endDisabled` 及 `beginChild/endChild` 缺少 `try/finally` 栈保护；`ContainerPropertyAdapter` 临时取消禁用未受 `try/finally` 保护 | **已修复** |
| D1-P1-05 | P1 | `GroupPropertiesPanel.java` | 描述多行输入框每次按键即压入一条 Undo 命令；Enter 键未限定到输入控件作用域；外部改名/Undo 后输入缓冲不同步 | **已修复** |
| D1-P1-06 | P1 | `VoxelGraphicsPanel.java` | 资产右键“替换/样式”批量操作忽略当前搜索与类型筛选，误改搜索隐藏的已选体素片段；切换工程后未重置筛选状态 | **已修复** |
| D1-P1-07 | P1 | `ActorProjectPropertyAdapter.java` | 演员列表右键菜单（放置/克隆/删除）缺少播放/拖动禁用保护；切换演员未清空 `bbModelRigId`/`bbModelModelId`；重复点选当前类型误标工程 dirty | **已修复** |
| D1-P1-08 | P1 | `WeatherKeyframe.java`（全量测试回归捕获） | `setWeatherType()` 在从 `CUSTOM` 切回预设时调用 `applyWeatherDefaults()` 导致持久化反序列化与 Undo 快照恢复覆写自定义参数 | **已修复** |
| D1-P2-01 | P2 | `ContainerTreeInteractionHandler.java` | “移动到组”子菜单直接使用组名作为 ImGui ID，同名分组产生控件 ID 冲突 | **已修复** |
| D1-P2-02 | P2 | `SelectionManager.java` | `setCurrentSelection(Actor)` 推断为 `SelectionType.ACTOR` 但将 `Actor` 对象本身而非 `UUID` 写入负载，导致 `getSelectedActorId()` 返回 `null` | **已修复** |
| D1-P2-03 | P2 | `ActorGroupPropertyAdapter.java`、`TimelineSelectionProperties.java` | `ActorGroup` 顶部渲染两次相同主标题；非摄像机多选关键帧时同时渲染 `TimelineSelectionProperties` 与 `TimelineKeyframeMultiSelectionPropertyAdapter` 两套重复多选 UI | **已修复** |
| D1-P2-04 | P2 | `ContainerPropertyAdapter.java` | 外部改名/Undo 后名称缓冲不同步；清空名称未修改容器却仍返回 `modified = true` 误标未保存；缺少播放/拖动禁用保护 | **已修复** |

---

## 5. 不同模块合理的语义差异（严格保留）

1. **容器（Containers）**：普通容器拥有 Minecraft 世界真实方块的独占所有权，**严禁开放复制**；仅 `GROUP` 层级结构允许复制/粘贴。删除区分“释放归属（保留世界方块）”与“二次确认擦除世界方块”。时间线已引用的容器除默认动画预设种子外保持只读。
2. **演员（Actors）**：演员是工程级资产，与时间线轨道解耦；克隆生成新的演员外观 UUID，不自动创建轨道。演员组支持多演员编排与子片段，路径库强制路径名唯一且禁止删除被引用路径。
3. **灯光（Lights）**：采用轻量级字符串分组，解散分组仅解除成员归属不删除灯光；搜索隐藏选区采用显式提示与授权模型（`LightSelectionScope`）。
4. **体素图形（Voxel Graphics）**：双域面板（场景时间线片段 + 工程/本地/内置资产库），锁定由所属时间线轨道控制。
5. **摄像机（Camera）**：选中摄像机片段/轨道仅切换属性检查上下文，不自动切换当前激活摄像机输出轨道。

---

## 6. 实际修改文件及原因

| 文件 | 类型 | 修改原因 |
|---|---|---|
| `src/main/java/com/director/ui/panels/ActorsPanel.java` | 修改 | 无条件调用 `ImGui.endChild()`，修复栈配对风险（D1-P0-01） |
| `src/main/java/com/director/ui/dialogs/DialogManager.java` | 修改 | 修复快捷键列表与布局列表 `beginChild/endChild` 栈配对（D1-P0-01） |
| `src/main/java/com/director/ui/container/ContainerPanelState.java` | 修改 | 新增 `pendingClearAllRequested` 弹窗状态标志（D1-P0-02） |
| `src/main/java/com/director/ui/container/ContainerTreeInteractionHandler.java` | 修改 | 修复 `ConfirmClearAll` 弹窗作用域（D1-P0-02）及“移动到组”同名分组 `pushID(uuid)`（D1-P2-01） |
| `src/main/java/com/director/ui/container/ContainerDialogs.java` | 修改 | 在顶层作用域打开并 `try/finally` 管理 `ConfirmClearAll` 弹窗（D1-P0-02） |
| `src/main/java/com/director/ui/properties/adapters/LightRigControls.java` | 修改 | 目标灯光切换强制重置名称草稿并按灯光 UUID 隔离 `inputText`（D1-P1-01） |
| `src/main/java/com/director/client/DirectorClient.java` | 修改 | 世界断开连接清理 `SelectionManager`、`PropertyContextService` 与 `ActorSelectionHub`（D1-P1-02） |
| `src/main/java/com/director/ui/properties/adapters/CameraInspectorSupport.java` | 修改 | `findOwnerTrack()` 对已删除关键帧/路径片段返回 `null`，不再回退激活轨道（D1-P1-03） |
| `src/main/java/com/director/ui/properties/adapters/CameraTrackPropertyAdapter.java` | 修改 | 拦截已从时间线删除的摄像机轨道编辑并重置撤销草稿（D1-P1-03） |
| `src/main/java/com/director/ui/properties/adapters/AudioTimelineClipPropertyAdapter.java` | 修改 | 拦截已从时间线删除的音频片段编辑（D1-P1-03） |
| `src/main/java/com/director/ui/panels/ContainerPropertiesPanel.java` | 修改 | `beginChild/endChild` 加 `try/finally` 保护（D1-P1-04） |
| `src/main/java/com/director/ui/panels/GroupPropertiesPanel.java` | 修改 | `beginChild` 加 `try/finally`，描述失焦提交单步 Undo，去未限定 Enter，外部改名/Undo 同步（D1-P1-04/05） |
| `src/main/java/com/director/ui/properties/adapters/ContainerPropertyAdapter.java` | 修改 | 补播放/拖动禁用保护、修复临时 `endDisabled` `try/finally`、外部改名同步、空名不误标 dirty（D1-P1-04/P2-04） |
| `src/main/java/com/director/ui/properties/adapters/ActorGroupPropertyAdapter.java` | 修改 | 去重顶部标题、`beginDisabled` 加 `try/finally` 保护（D1-P1-04/P2-03） |
| `src/main/java/com/director/ui/panels/VoxelGraphicsPanel.java` | 修改 | 资产替换/样式遵循当前筛选、切换工程重置筛选状态（D1-P1-06） |
| `src/main/java/com/director/ui/properties/adapters/ActorProjectPropertyAdapter.java` | 修改 | 右键菜单补播放/拖动禁用、切演员清 Blockbench 草稿、同类型重复点击不误标 dirty（D1-P1-07） |
| `src/main/java/com/director/ui/selection/SelectionManager.java` | 修改 | `setCurrentSelection(Actor)` 归一化存入 `actorId` UUID（D1-P2-02） |
| `src/main/java/com/director/ui/properties/TimelineSelectionProperties.java` | 修改 | 非摄像机多选关键帧不再落入重复的多选适配器（D1-P2-03） |
| `src/main/java/com/director/timeline/model/weather/WeatherKeyframe.java` | 修改 | 恢复 `setWeatherType()` 从 `CUSTOM` 切回时不覆写参数的反序列化/Undo 契约（D1-P1-08） |
| `src/test/java/com/director/ui/properties/adapters/Phase211DPanelAndSelectionConsistencyTest.java` | 新增 | 6 项 D.1 面板与选择一致性回归测试 |
| `src/test/java/com/director/timeline/playback/weather/WeatherParticleConsistencyTest.java` | 修改 | 预设测试改用显式 `applyWeatherPreset()` |
| `docs/reviews/PHASE_2_11_C_REVIEW.md` | 修改 | 更新 2.11-C 真机验收结论（26/32 通过，0 失败，6 项音频待补验收，条件性冻结） |
| `docs/reviews/PHASE_2_11_D_1_REVIEW.md` | 新增 | 本审查报告 |

---

## 7. 修改前后的操作流程对比

- **容器右键清空全部**：修改前点击后无任何反应（弹窗因作用域错位永远打不开）；修改后稳定弹出二次确认框，取消清理标志且不产生未保存标记。
- **灯光快速切换重命名**：修改前在灯光 A 输入框处于聚焦态时点选灯光 B 可能将 A 的名称覆盖写入 B；修改后切换目标立即重置缓冲并隔离控件 ID。
- **删除/撤销后属性编辑**：修改前删除摄像机轨道/关键帧/音频片段后，若属性面板仍停留在旧引用上，会误回退到激活摄像机轨道或继续修改孤立片段；修改后立即阻断并提示无效状态。
- **体素资产批量应用**：修改前在搜索过滤状态下右键替换/应用样式会悄悄修改被搜索隐藏的已选体素片段；修改后仅作用于当前可见筛选范围内的选中目标，切换工程自动清理旧筛选。
- **多选关键帧与演员组视图**：修改前存在两套重复的多选提示/重复主标题；修改后页面结构紧凑单一。

---

## 8. 保持冻结的模块

容器建造与拆除运行时、渲染管线与性能优化、演员基础与表演试演系统、摄像机运动与光学景深（含 Iris 兼容）、灯光核心动画系统、跨模块时间线调度、视频导出管线及全局鼠标右键分发架构均保持冻结未重构。

---

## 9. 新增及调整的测试

- **新增**：`src/test/java/com/director/ui/properties/adapters/Phase211DPanelAndSelectionConsistencyTest.java`（**6 / 6 通过**）：
  1. `selectionManagerNormalizesActorObjectToUuidPayload`：验证 `SelectionManager.setCurrentSelection(Actor)` 正确存储 UUID 负载。
  2. `worldDisconnectClearsUiSelectionPropertyContextAndActorHub`：验证世界断开清理三处选择状态。
  3. `deletedCameraKeyframeAndPathClipDoNotFallbackToActiveTrack`：验证已删除摄像机关键帧/路径片段不再回退到激活轨道。
  4. `containerPanelStateTracksPendingClearAllRequestCleanly`：验证清空全部弹窗标志生命周期。
  5. `containerPropertyAdapterResyncsBufferAfterExternalRenameAndTargetSwitch`：验证外部改名与切换目标时的输入缓冲同步。
  6. `lightRigControlsResetsNameDraftWhenTargetLightChangesEvenWhileNameActive`：验证跨灯光切换身份守卫逻辑。
- **调整**：`WeatherParticleConsistencyTest.weatherPresetSwitchingClearsStaleSnowStrengthAndAppliesFromCustom` 改用显式 `applyWeatherPreset()` 匹配持久化/Undo 契约。

---

## 10. 全量测试及构建结果

执行命令：`.\gradlew.bat --no-daemon test remapJar`

- **构建结果**：`BUILD SUCCESSFUL in 2m 17s`
- **全量自动化测试**（解析 `build/test-results/test/TEST-*.xml`）：
  - 测试套件总数：**650**
  - 测试用例总数：**4,543**
  - 通过：**4,539**
  - 失败：**0**
  - 错误：**0**
  - 跳过：**4**（均为既有环境依赖跳过，无新增跳过）
- **构建产物**：`build/libs/director-1.0.0.jar`（`23,347,582 bytes` / **22.27 MiB**）

---

## 11. 无法通过自动化验证的项目

以下项目依赖真实 Minecraft + GLFW + Dear ImGui 帧循环与人工交互，需由真机验收确认：
- 缩窄各管理面板与属性面板后的实际像素排版、长名称截断与控件防重叠表现；
- ImGui 文本输入焦点与全局 Delete / ESC / 世界鼠标右键分发的真实按键交互；
- 拖拽列表、右键弹窗、分组折叠滚动与跨面板视觉联动反馈；
- 近期 `996b36a1` / `2166e4b6` / `17c02db9`（粒子、雪花导出一致性、动画方块光照）在综合编辑中的持续回归观察。

---

## 12. Phase 2.11-D.1 真机验收清单

> **真机验收结论（2026-12-31）**：**全部通过，正式冻结（PASS / FROZEN）** — 合计 **33 / 33 通过，0 失败，0 未测试**（A: 6/6、B: 7/7、C: 6/6、D: 7/7、E: 7/7）。Phase 2.11-D.1 正式关闭，进入 Phase 2.11-D.2。

### A. 管理面板布局（6 / 6 通过）
- [通过] 各对象管理面板布局清晰
- [通过] 创建入口容易发现
- [通过] 对象列表具有足够空间
- [通过] 缩窄面板后控件无明显重叠
- [通过] 长名称不会遮挡重要操作
- [通过] 列表滚动及分组折叠正常

### B. 选择与属性联动（7 / 7 通过）
- [通过] 管理面板选择与属性正确联动
- [通过] 世界对象选择与管理列表联动正常
- [通过] 时间线片段选择与属性联动正常
- [通过] 切换对象后无旧属性残留
- [通过] 多选时属性上下文正确
- [通过] 删除对象后无错误选择残留
- [通过] 切换工程后无旧工程选择残留

### C. 属性面板体验（6 / 6 通过）
- [通过] 属性分组清晰且布局紧凑
- [通过] 无明显重复参数及重复标题
- [通过] 不同对象类型显示正确参数
- [通过] 基础属性与动画属性范围明确
- [通过] 锁定对象具有正确编辑限制
- [通过] 中英文界面显示正常

### D. 对象管理与编辑安全（7 / 7 通过）
- [通过] 创建、重命名及删除正常
- [通过] 支持复制的对象复制正常
- [通过] 搜索及筛选正常
- [通过] 搜索隐藏对象不会被意外批量修改
- [通过] 分组及多选操作正常
- [通过] Undo/Redo正常
- [通过] 取消操作不产生错误未保存标记

### E. 输入及综合回归（7 / 7 通过）
- [通过] 文本输入不会触发错误快捷键
- [通过] ESC取消行为正常
- [通过] 世界鼠标右键功能正常
- [通过] ImGui面板输入不会穿透世界
- [通过] 演员及灯光放置正常
- [通过] 摄像机选择不改变原有输出语义
- [通过] 连续打开关闭Director正常

---

## 13. 留待 D.2、D.3、D.4 及后续处理的事项

- **留待 D.2（时间线与快捷操作效率）**：
  - `TimelineModel.removeTrack()` / `TimelineCommandHistory.undo()/redo()` 删除选中项后的自动选区裁剪；
  - 时间线片段/关键帧拖拽未完成时切换目标的 Undo 草稿回滚统一（`Audio/Camera/Weather/Season/Time` 适配器）；
  - `TimelineTrackPropertyAdapter` / `CameraPropertyAdapter` / `VoxelPropertyAdapter` 统一播放/拖动禁用守卫与批量快捷操作。
- **留待 D.3（世界空间编辑体验）**：
  - 容器管理面板增加世界聚焦定位入口；
  - 演员列表与容器树在搜索过滤状态下的 Shift 范围选择与多选范围提示（参考 `LightSelectionScope`）；
  - `ActorAnimationAssetPanel` 切换工程时清理待确认弹窗与打包回调状态（待并行演员资产开发稳定后统一收口）。
- **留待 D.4（全局视觉及中英文收口）**：
  - 补齐 `AudioTimelineClipPropertyAdapter`、`WeatherKeyframePropertyAdapter`、`SeasonKeyframePropertyAdapter`、`TimeKeyframePropertyAdapter`、`ContainerPanel`、`MenuBarPanel`、`DialogManager` 的剩余中英文国际化词条；
  - 统一清理导出期间 `PropertiesPanel` 与各子适配器同时显示“导出锁定”提示的冗余项；
  - 统一为剩余未包裹 `try/finally` 的 `Card.begin()/Card.end()` 加固栈保护。

---

## 14. 是否建议进入 Phase 2.11-D.2

- **结论**：**已于 2026-12-31 完成 33/33 全项真机验收并正式冻结关闭 Phase 2.11-D.1，现正式进入 Phase 2.11-D.2（时间线与快捷操作效率专项）**。
