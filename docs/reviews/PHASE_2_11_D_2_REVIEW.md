# Phase 2.11-D.2 — 时间线与快捷操作效率专项审查报告

> **工作原则**：Audit First、Fix Only Confirmed Issues（不重写时间线、不重构 `TimelineModel`、不修改跨模块播放调度顺序与动画采样语义、不破坏全局鼠标右键分发及并行推进的演员表演试演/群演队形系统）
> **前置状态**：Phase 2.11-A（27/27 正式冻结）、Phase 2.11-B（粗略真机基本通过，条件性冻结）、Phase 2.11-C（26/32 真机通过，6 项音频待补验收，条件性冻结）、Phase 2.11-D.1（33/33 真机全部通过，正式冻结）

---

## 1. 实际审查基准 Commit SHA

- **开发前实际 HEAD**：`ac4519f35fcb9ba1ea6f5d97fe42f5e30c972b6f`（`feat(ensemble): 新增多角色联合避让与中点绕行`）
- **Phase 2.11-D.1 交付提交**：`f220a1c896d2640242d514130f9173b8e5d91f2f`

---

## 2. 并行演员试演及群演功能保留策略

以下并行开发提交及工作区未提交文件均已**完整保留、零侵入、零回退**：
- 已提交并行成果：`af56d6dd`（单人表演试演）、`722dbfc8`（双人及群演试演）、`29d10a90`（双人重排试演）、`4006741e..ac4519f3`（群演编排模板、自定义队形、世界走位预览、多角色联合避让与中点绕行）。
- 工作区并行未提交改动（`ActorPerformance.java`、`CrowdTraffic.java`、`EnsembleAvoidance.java`、`EnsemblePreview.java`、`SequenceRoutes.java`、`SequenceTerrain.java`、`SequenceDetour.java`）：本轮完全未触碰、未暂存、未提交。

---

## 3. D.1 遗留问题处理结果（A.1 / A.2 / A.3）

| 遗留编号 | 问题内容 | 本轮审查与处理结果 |
|---|---|---|
| **A.1** | 删除轨道/片段/关键帧及 Undo/Redo 后的选区裁剪与 `SelectionManager`/`PropertyContextService` 同步 | **已修复**：新增 `TimelineModel.containsSelectable()` 与 `pruneDetachedSelection()`，接入 `removeTrack()` 及 `TimelineCommandHistory` 的 `executeCommand()` / `undo()` / `redo()`，同步清理失效的 `uiSelection` 与 `PropertyContextService`，同时保留多选中仍有效的其他对象 |
| **A.2** | `Audio`、`CameraTrack`、`CameraKeyframe`、`Weather`、`Season`、`Time` 6 个适配器中断拖动时遗弃原点快照导致无 Undo 脏修改 | **已全部修复**：6 个适配器在切换目标、目标失效/删除、进入锁定/播放/拖动/导出禁用态时，自动将未提交的拖动草稿安全回滚到原点快照（并刷新对应控制器） |
| **A.3** | `TimelineTrackPropertyAdapter`、`CameraPropertyAdapter`、`VoxelPropertyAdapter` 缺少锁定/播放/拖动/导出/失效守卫 | **已全部修复**：`VoxelPropertyAdapter` 补齐 `isPlaying() || isScrubbing()`（含 `flowKeyControls`）；`TimelineTrackPropertyAdapter` 与 `CameraPropertyAdapter` 补齐 `isLocked()/isPlaying()/isScrubbing()/isExporting()` 及 `TimelineTrack` 归属校验 |

---

## 4. 各类型轨道及片段操作矩阵

*(边界守卫：`TimelineClip.setStartTime/setEndTime/setTimeRange` 强制有限值与非反向区间；拖拽/裁剪限制 `start >= 0f`、`MIN_CLIP_LENGTH = 0.05f`、`MIN_PATH_CLIP_LENGTH = 0.1f`。)*

| 片段类型 | 单选移动 | 左/右裁剪与缩放 | 复制 / 粘贴 (`Ctrl+C/V`) | 跨轨道拖动 | 多选移动 | 重叠规则 |
|---|---|---|---|---|---|---|
| **容器** (`CONTAINER`) | 2D 预览 + `MoveClipCommand` | 支持（最小 `0.05s`） | **仅复制/粘贴属性**（普通容器不可复制） | 允许（未锁定容器轨） | **已修复**：`BatchMoveSelectionCommand` 按方向排序 + 碰撞原子回滚 | 预览与 `MoveClipCommand` 均拒绝重叠 |
| **演员** (`EntityTimelineClip`) | 水平移动（子片段约束在 Spawn 内） | 左裁 `sourceOffset`（Spawn `offset==0` 向左延展）；右延展 | 深拷贝副本至播放头 | **禁止**（需轨道 payload 拥有该实体片段） | 水平批量移动（方向排序 + 原子回滚） | 单拖避让；子片段遵守 Spawn 包围规则 |
| **摄像机路径** (`CameraPathClip`) | `MovePathClipCommand` | 支持（最小 `0.1s`） | 支持多选复制/粘贴（拒绝重叠） | **禁止**（保持原有约束） | 专用 `MultiPathDragSession` 原子批量移动 | 移动、裁剪、多选、粘贴均严格禁止重叠 |
| **灯光** (`LightTimelineClip`) | `MoveClipCommand` | 支持（最小 `0.05s`） | 复制片段 + 独立灯光资产 | 允许（未锁定灯光轨） | 水平批量移动 | 单拖避让；右键菜单已补锁定守卫 |
| **体素图形** (`VoxelClip`) | `MoveClipCommand` | 支持（`ResizeClipCommand`，最小 `0.05s`） | 复制体素片段 | 允许（未锁定体素轨） | 水平批量移动 | 单拖避让；右键菜单已补锁定守卫 |
| **音频** (`AudioTimelineClip`) | 自由音频可移动；**绑定音频锁定同步** | 禁用（与容器同步） | 复制片段 + 关联音效事件 | 允许（同步迁移关联事件） | 仅自由音频（跳过绑定音频） | 绑定音频自动按 A2 规则拆轨 |

---

## 5. 时间线选择及编辑权限机制

- **选择与裁剪**：`TimelineModel.pruneDetachedSelection()` 按轨道、片段（校验 `tracks.contains(owner)` 防止已移除轨道的 `parentTrack` 残留误判）、摄像机路径片段、标记、片段关键帧、自动化关键帧、`CustomPathClip` 关键帧及 `EntityClip` 逐类验证存活性；`TimelineCommandHistory` 在每次命令执行、撤销、重做成功后统一触发裁剪并同步 `SelectionManager` 与 `PropertyContextService`。
- **右键与命令双层锁保护**：`DeleteClipCommand.doExecute()` 补齐 `ownerTrack.isLocked()` 拒绝保护（与 `doUndo()` 对称）；`TimelineContextMenuFactory` 的灯光、音频、体素右键菜单补齐 `!trackLocked` 禁用保护，且所有右键删除统一经由 `commandHistory.executeCommand(command)` 执行（纳入 Undo 历史并受导出锁保护）。
- **零误标脏与选区保留**：`TimelinePanel.cancelInteraction()`（ESC）不再调用 `autoSave.markDirty()`；`cutSelected()`、`paste()`、`deleteSelected()` 仅在命令真实生效时调用 `markDataChanged()`，锁定轨道上的选中项不再被无效删除误清。

---

## 6. 时间吸附及边界规则

- **当前支持的吸附目标**（`TimelineSnapping.java` + `TimelineSnapSettings.java`）：
  1. 同轨道片段起止边与关键帧（像素阈值 `pixelThreshold / pps`，默认 `8px`，命中后优先短路）；
  2. 全局时间网格（`gridInterval`，默认 `0.1s`）与跨轨道片段边界（含启用中的 `CameraPathClip` 及非静音演员子区间）与关键帧，按最近距离胜出。
- **未纳入吸附的目标**（记录实际范围，不强制新增）：播放头 `currentTime`、标记 `TimelineMarker`、入/出点、`AudioTrack.getEvents()`。
- **清理机制**：`TimelineSnapGuideState` 在 `endInteractionIfNeeded()`、`endMarkerDrag()` 与 `cancelAllInteractionsSilently()` 中均正确清零。

---

## 7. 完整快捷键与上下文矩阵

*(统一前置守卫：`!VideoExportManager.blockEditingDuringExport()`、`!io.getWantTextInput()`，以及本轮新增的 `!ImGui.isPopupOpen("", AnyPopupId | AnyPopupLevel)` 弹窗拦截。)*

| 快捷键 | 动作 (`ShortcutAction`) | 触发上下文 | 允许长按重复 | 权限/状态守卫 |
|---|---|---|---|---|
| `Ctrl+N` / `O` / `S` / `Shift+S` | 新建 / 重载 / 保存 / 另存工程 | 全局 | 否 | 导出锁 + 文本输入 + 弹窗拦截 |
| `F1` | 快捷键帮助 | 全局 | 否 | 导出锁 + 文本输入 + 弹窗拦截 |
| `Enter` / `KP_Enter` | 播放 / 暂停 | 时间线聚焦 | 否 | 导出锁 + 文本输入 + 弹窗拦截 |
| `Home` / `End` | 跳至起点 / 终点 | 时间线聚焦 | 否 | 导出锁 + 文本输入 + 弹窗拦截 |
| `L` | 切换循环播放 | 全局 | 否 | 导出锁 + 文本输入 + 弹窗拦截 |
| `I` / `O` | 设置入点 / 出点 | 时间线聚焦 | 否 | 导出锁 + 文本输入 + 弹窗拦截 |
| `=` / `-` | 缩放（时间线聚焦）或选区加减（全局） | 上下文分流 | 否 | 导出锁 + 文本输入 + 弹窗拦截 |
| `Left` / `Right` | 单步后退 / 前进 | 时间线聚焦 | 是 | 导出锁 + 文本输入 + 弹窗拦截 |
| `Shift+Left` / `Right` | 上一编辑点 / 下一编辑点 | 时间线聚焦 | 是 | 导出锁 + 文本输入 + 弹窗拦截 |
| `Alt+Up` / `Down` | 上移 / 下移轨道 | 时间线聚焦 | 是 | 导出锁 + 轨道锁 + 弹窗拦截 |
| `Ctrl+K` | 分割片段 | 时间线聚焦 | 否 | 导出锁 + 轨道锁 + 弹窗拦截 |
| `M` / `[` / `]` | 添加标记 / 上一标记 / 下一标记 | 时间线聚焦 | 否 | 导出锁 + 文本输入 + 弹窗拦截 |
| `Ctrl+Q` / `Ctrl+[` / `Ctrl+]` | 演员姿态打关键帧 / 跳转关键帧 | 全局 | 否 | 导出锁 + 文本输入 + 弹窗拦截 |
| `Ctrl+Z` / `Ctrl+Y` | 撤销 / 重做 | 时间线或非容器树全局 | 否 | 导出锁 + 非控件激活 + 弹窗拦截 |
| `Ctrl+X` / `C` / `V` | 剪切 / 复制 / 粘贴 | 时间线聚焦 | 否 | 导出锁 + 轨道锁 + 弹窗拦截 |
| `Delete` / `Ctrl+Delete` | 删除选中项 | 时间线/容器/未聚焦有可删选区 | 否 | 导出锁 + 轨道锁 + 非控件激活 + 弹窗拦截 |
| `Esc` | 取消交互（优先）或清空选区 | 全局（次于灯光拖动） | 否 | 不关闭 `DirectorScreen`，零脏标记 |
| `1–5` / `V` / `B` / `Tab` / `0` | 世界选择工具与模式 | 全局 | 否 | 导出锁 + 文本输入 + 弹窗拦截 |

---

## 8. Undo/Redo 事务机制

- `TimelineCommandHistory` 保持既有 100 条容量上限、重入保护（`mutatingHistory`）、工程身份变更丢弃保护（`projectIdentityChanged`）以及执行前丢弃未提交 Gizmo/属性会话（`discardUncommittedEdits`）。
- 本轮补齐了两条关键缺口：
  1. 右键删除片段统一走 `commandHistory.executeCommand(command)`，确保可撤销且清空 Redo 栈；
  2. `BatchMoveSelectionCommand` 的 `clipShifts` 与 `pathClipShifts` 对齐为按方向排序 + 碰撞原子回滚，避免多选拖动产生部分成功/部分失败的撕裂事务。

---

## 9. 试演与正式时间线隔离机制（J — 13 项全部通过审查）

经逐文件审计 `RehearsalSession`、`SoloRehearsal`、`EnsembleRehearsal`、`ActorRehearsalFrame`、`ActorDuetBatch`、`ActorRuntimeController`、`EntityClipSampler`、`ActorAnimationEditingLifecycle`、`TimelineModel`、`ExportTimelineSnapshot`、`DirectorScreen` 与 `DirectorClient`，全部 13 项隔离契约均成立（0 隔离缺陷）：
1. 独立试演时钟（`System::nanoTime`），不修改 `TimelineModel.currentTime` 与 `playing`；
2. 仅使用临时内存片段（`"preview:..."`），不注册正式资产、不添加正式时间线片段；
3. 不调用 `TimelineCommandBridge`、`markDirty()`、`bumpEditRevision()`，不触发正式动作事件，绕过 `ActorTrackSampleCache`；
4. 正式播放（`TimelineModel.setPlaying(true)`）与视频导出（`ExportTimelineSnapshot`）均显式调用 `clearTransientPreviews()` 停止试演；
5. 切换工程、断开世界、退出编辑器、关闭试演面板、删除关联轨道或演员均立即结束试演；
6. 双人重排试演采用只读预检 `validatePreview()`，取消后原批次完好恢复，`excluded` 屏蔽集合仅在当帧副本列表中生效并在 `finally` 重置，绝不泄漏到正式采样。

---

## 10. 已确认缺陷及潜在风险

| 编号 | 级别 | 位置 | 问题描述 | 本轮状态 |
|---|---|---|---|---|
| D2-P1-01 | P1 | `TimelineModel.java`、`TimelineCommandHistory.java` | 删除轨道/片段/关键帧及 Undo/Redo 后未裁剪 `selectedItems`、`lastClickedItem`、`uiSelection`、`PropertyContextService` | **已修复** |
| D2-P1-02 | P1 | `TimelineContextMenuFactory.java` | 右键菜单删除片段直接调用 `command.executeResult()`，绕过 `TimelineCommandHistory`（不可撤销、不清理 redo 栈、绕过导出锁） | **已修复** |
| D2-P1-03 | P1 | `TimelineContextMenuFactory.java`、`DeleteClipCommand.java` | 灯光/音频/体素右键菜单缺少 `!track.isLocked()` 守卫，且 `DeleteClipCommand.doExecute()` 未拦截锁定轨道 | **已修复** |
| D2-P1-04 | P1 | `ShortcutContext.java` | 模态框/右键弹窗打开时未拦截全局与时间线快捷键（`Delete`/`Ctrl+Z`/`Ctrl+S`/`Esc` 等可能穿透） | **已修复** |
| D2-P1-05 | P1 | `BatchMoveSelectionCommand.java` | 多选容器片段同向移动未按方向排序且忽略子命令 `REJECTED`，导致相邻片段部分失败腐化 | **已修复** |
| D2-P1-06 | P1 | `Audio`/`CameraTrack`/`CameraKeyframe`/`Weather`/`Season`/`Time` 6 个适配器 | 拖动滑条/数值中途切换目标、失效或进入锁定/播放/导出时遗弃原点快照，留下无 Undo 脏修改 | **已修复** |
| D2-P1-07 | P1 | `TimelineTrackPropertyAdapter`、`CameraPropertyAdapter`、`VoxelPropertyAdapter` | 缺少播放/拖动/锁定/导出/失效轨道编辑守卫 | **已修复** |
| D2-P2-01 | P2 | `TimelinePanel.java` | `cancelInteraction()`（ESC）无条件调用 `autoSave.markDirty()`；`cutSelected`/`paste`/`deleteSelected` 在无效或锁定轨道上仍标脏/清选区 | **已修复** |
| D2-P2-02 | P2 | `TimelineTrackController.java` | `moveTrackUp`/`moveTrackDown` 对不可变 `model.getTracks()` 调用 `Collections.swap` 导致 `UnsupportedOperationException` | **已修复** |
| D2-P2-03 | P2 | `ClipboardManager.java`、`TimelineClipDragHandler.java`、`ShortcutBindings.java` | 观察项：普通非路径片段粘贴在播放头允许重叠；多选吸附缓存仅排除锚点片段；右键菜单标注的 `Ctrl+D` 快捷键暂未在 `ShortcutBindings` 绑定（记录留待后续酌情收口，不擅自改动既有键位习惯） | **已记录** |

---

## 11. 实际修改文件及原因

| 文件 | 类型 | 修改原因 |
|---|---|---|
| `src/main/java/com/director/timeline/model/TimelineModel.java` | 修改 | 新增 `containsSelectable()` 与 `pruneDetachedSelection()`，接入 `removeTrack()`（D2-P1-01） |
| `src/main/java/com/director/ui/timeline/commands/TimelineCommandHistory.java` | 修改 | 命令执行/撤销/重做成功后裁剪失效选区并同步 `uiSelection`/`PropertyContextService`（D2-P1-01） |
| `src/main/java/com/director/ui/timeline/menu/TimelineContextMenuFactory.java` | 修改 | 右键删除改走 `commandHistory.executeCommand()`，灯光/音频/体素菜单补 `!trackLocked` 守卫（D2-P1-02/03） |
| `src/main/java/com/director/ui/timeline/commands/DeleteClipCommand.java` | 修改 | `doExecute()` 补齐 `ownerTrack.isLocked()` 拒绝保护（D2-P1-03） |
| `src/main/java/com/director/ui/input/ShortcutContext.java` | 修改 | 弹窗打开时拦截全局与时间线快捷键（D2-P1-04） |
| `src/main/java/com/director/ui/timeline/commands/BatchMoveSelectionCommand.java` | 修改 | `clipShifts` 按移动方向排序，碰撞拒绝时原子回滚（D2-P1-05） |
| `src/main/java/com/director/ui/timeline/interaction/TimelineTrackController.java` | 修改 | `moveTrackUp`/`Down` 改用 `model.moveTrack()` 修复不可变列表异常（D2-P2-02） |
| `src/main/java/com/director/ui/panels/TimelinePanel.java` | 修改 | ESC 取消不标脏；剪切/粘贴/删除仅在实际变更时标脏并保留锁定项选区（D2-P2-01） |
| `src/main/java/com/director/ui/properties/adapters/AudioTimelineClipPropertyAdapter.java` | 修改 | 中断音效偏移拖动时回滚原点并刷新音频事件（D2-P1-06） |
| `src/main/java/com/director/ui/properties/adapters/CameraTrackPropertyAdapter.java` | 修改 | 中断拖动时回滚视口配置与默认插值（D2-P1-06） |
| `src/main/java/com/director/ui/properties/adapters/CameraKeyframePropertyAdapter.java` | 修改 | 中断拖动回滚关键帧快照并拦截已删除关键帧（D2-P1-06） |
| `src/main/java/com/director/ui/properties/adapters/WeatherKeyframePropertyAdapter.java` | 修改 | 中断拖动回滚天气关键帧快照并重建采样器（D2-P1-06） |
| `src/main/java/com/director/ui/properties/adapters/SeasonKeyframePropertyAdapter.java` | 修改 | 中断拖动回滚季节关键帧快照并重建采样器（D2-P1-06） |
| `src/main/java/com/director/ui/properties/adapters/TimeKeyframePropertyAdapter.java` | 修改 | 中断拖动回滚时间关键帧快照并重建采样器（D2-P1-06） |
| `src/main/java/com/director/ui/properties/adapters/TimelineTrackPropertyAdapter.java` | 修改 | 补齐锁定/播放/拖动/导出与已删除轨道守卫（D2-P1-07） |
| `src/main/java/com/director/ui/properties/adapters/CameraPropertyAdapter.java` | 修改 | 补齐播放/拖动/导出编辑守卫（D2-P1-07） |
| `src/main/java/com/director/ui/properties/adapters/VoxelPropertyAdapter.java` | 修改 | 补齐 `model.isPlaying() || model.isScrubbing()` 守卫（D2-P1-07） |
| `src/test/java/com/director/ui/timeline/Phase211D2TimelineEditingConsistencyTest.java` | 新增 | 6 项 D.2 时间线编辑一致性回归测试 |
| `docs/reviews/PHASE_2_11_D_1_REVIEW.md` | 修改 | 记录 2.11-D.1 33/33 全部通过并正式冻结关闭 |
| `docs/reviews/PHASE_2_11_D_2_REVIEW.md` | 新增 | 本审查报告 |

---

## 12. 修改前后的操作流程对比

- **右键删除灯光/音频/体素片段**：修改前在锁定轨道上点击删除会永久删除且无法 `Ctrl+Z` 撤销；修改后锁定轨道菜单灰显禁用，后端命令亦拒绝执行，未锁定轨道删除可通过 `Ctrl+Z` 一键撤销。
- **多选相邻容器片段右移**：修改前 `[0..2]` 与 `[2..4]` 一起右移会导致左侧片段被拒、右侧移动造成间距撕裂；修改后按移动方向有序移动全部成功，遇未选中障碍则整体原子回滚。
- **打开弹窗时按 Delete / Ctrl+Z / Esc**：修改前可能穿透弹窗误删背景时间线对象；修改后弹窗打开期间全局与时间线快捷键被安全屏蔽。
- **拖动属性滑块中途切换对象或开始播放**：修改前遗弃未提交原点快照，留下无法撤销的脏值；修改后自动无痕回滚到拖动前状态。
- **按 ESC 取消时间线交互**：修改前会错误标记工程为未保存；修改后零脏标记。

---

## 13. 新增及调整的测试

- **新增**：`src/test/java/com/director/ui/timeline/Phase211D2TimelineEditingConsistencyTest.java`（**6 / 6 通过**）：
  1. `removeTrackAndUndoPruneDetachedSelectionsWhileKeepingValidItems`
  2. `lockedTrackRejectsDeleteClipCommandWithoutPollutingUndoOrSelection`
  3. `batchMoveAdjacentContainerClipsSucceedsInDirectionAndRollsBackAtomicallyOnCollision`
  4. `trackControllerMoveUpAndDownUseMutableModelApiWithoutThrowing`
  5. `interruptedDragDraftsRevertCleanlyAcrossAudioCameraAndWeatherAdapters`
  6. `formalPlaybackClearsTransientRehearsalWithoutPollutingUndoOrDirty`

---

## 14. 全量测试及构建结果

执行命令：`.\gradlew.bat --no-daemon test remapJar`

- **构建结果**：`BUILD SUCCESSFUL in 2m 25s`
- **全量自动化测试**（解析 `build/test-results/test/TEST-*.xml`）：
  - 测试套件总数：**654**
  - 测试用例总数：**4,594**
  - 通过：**4,590**
  - 失败：**0**
  - 错误：**0**
  - 跳过：**4**（均为既有环境依赖跳过，无新增跳过）
- **构建产物**：`build/libs/director-1.0.0.jar`（`23,558,685 bytes` / **22.47 MiB**）

---

## 15. 无法通过自动化验证的项目

以下项目需依赖真实 Minecraft + GLFW + Dear ImGui 交互环境进行真机验收：
- 真实鼠标拖拽片段移动/左右裁剪、框选、吸附辅助线视觉反馈与不同缩放比例手感；
- 真实 GLFW 键盘焦点、文本输入框、右键菜单/弹窗打开期间的快捷键拦截与 ESC 优先级；
- 真实世界中的单人/双人/群演表演试演、双人重排试演及切换正式播放时的即时停止表现。

---

## 16. Phase 2.11-D.2 真机验收清单

> **真机验收结论（2026-12-31）**：**全部通过，正式冻结（PASS / FROZEN）** — 合计 **39 / 39 通过，0 失败，0 未测试**（A: 6/6、B: 7/7、C: 7/7、D: 7/7、E: 6/6、F: 6/6）。Phase 2.11-D.2 正式关闭，进入 Phase 2.11-D.3。此前记录的 3 项时间线观察项（非路径片段粘贴重叠、多选吸附排除全选集、`Ctrl+D` 快捷键绑定）保留至 D.4 或发布前专项确认。

### A. 时间线选择（6 / 6 通过）
- [通过] 轨道、片段及关键帧单选正常
- [通过] Ctrl多选及已有范围选择正常
- [通过] 框选及取消选择正常
- [通过] 删除部分选中对象后其他选择正确
- [通过] 删除轨道后无无效属性及选择残留
- [通过] Undo/Redo后选择状态正确

### B. 片段编辑（7 / 7 通过）
- [通过] 各类型片段移动正常
- [通过] 左右裁剪及已有缩放功能正常
- [通过] 多选片段移动保持相对时间
- [通过] 复制粘贴及副本数据正确
- [通过] 跨轨道移动遵守原有规则
- [通过] 无效拖动及ESC取消正确恢复
- [通过] 锁定轨道无法被错误编辑

### C. 吸附与关键帧（7 / 7 通过）
- [通过] 吸附开启及关闭正常
- [通过] 片段吸附位置与最终结果一致
- [通过] 不同缩放比例下吸附正常
- [通过] 关键帧创建、移动及删除正常
- [通过] 多选关键帧编辑正常
- [通过] 关键帧与属性及曲线编辑器联动正常
- [通过] 取消关键帧拖动后无数据污染

### D. 导航及快捷键（7 / 7 通过）
- [通过] 横向缩放及滚动正常
- [通过] 纵向滚动及轨道高度调整正常
- [通过] 播放头拖动及时间刻度跳转正常
- [通过] 播放暂停快捷键正常
- [通过] 复制粘贴及删除快捷键正常
- [通过] 文本输入不会误触发全局快捷键
- [通过] 右键菜单及ESC上下文正常

### E. Undo与编辑安全（6 / 6 通过）
- [通过] 单次拖动只产生一次合理Undo
- [通过] 批量编辑Undo/Redo正常
- [通过] 无效操作不产生未保存标记
- [通过] 切换编辑目标后无旧草稿污染
- [通过] 播放及导出期间编辑保护正常
- [通过] 保存重开及切换工程正常

### F. 演员试演回归（6 / 6 通过）
- [通过] 单人表演试演正常
- [通过] 双人及群演试演正常
- [通过] 双人表演重排试演正常
- [通过] 试演不污染正式时间线及Undo
- [通过] 开始正式播放后试演正确结束
- [通过] 取消试演后原工程状态正确

---

## 17. 留待 D.3 和 D.4 的事项

- **留待 D.3（世界空间编辑体验）**：
  - 世界对象放置、Gizmo、路径绘制、世界拾取与时间线/管理列表的双向定位联动；
  - 容器与演员搜索过滤状态下的选区范围提示；
  - `ActorAnimationAssetPanel` 工程切换时的待确认弹窗回调清理（待并行群演开发稳定后统一收口）。
- **留待 D.4（全局视觉及中英文收口）**：
  - 剩余属性适配器（`Audio`/`Weather`/`Season`/`Time`）及管理面板的中英文国际化补齐；
  - 清理右键菜单与 `ShortcutBindings` 中 `Ctrl+D` 快捷键标注一致性、导出期间重复“导出锁定”提示及多选拖动吸附排除全选集细节。

---

## 18. 是否建议进入 Phase 2.11-D.3

- **结论**：**已于 2026-12-31 完成 39/39 全项真机验收并正式冻结关闭 Phase 2.11-D.2，现正式进入 Phase 2.11-D.3（世界空间编辑体验专项）**。
