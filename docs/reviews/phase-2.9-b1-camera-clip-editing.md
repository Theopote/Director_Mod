# Phase 2.9-B.1 摄像机片段编辑与事务安全专项审查报告

## 1. 审查基准提交

| 项目 | 值 |
|---|---|
| 仓库 | `Theopote/Director_Mod` |
| 分支 | `main` |
| 审查基准 Commit | `a66ca90b` |
| Phase 2.9-A 状态 | 已通过 41/41 真机验收并冻结 |
| Phase 2.8 演员系统 / 容器系统 | 均保持冻结 |

---

## 2. 现有功能实现情况

1. **拖拽与缩放预览**：`TimelinePathClipDragHandler` 已具备同轨道水平移动、左右边缘缩放、时间吸附（`TimelineSnapping`）、重叠提示（`gui.director.camera.path_overlap`）与 `TimelineClipLayoutResolver.clampResizeStart/End` 夹紧；提交 `9f569ea` 已实现 `CustomPathClip` 关键帧随拖动/缩放实时归一化预览，与 `CustomPathClip.remapKeyframes` 语义一致。
2. **六类路径缩放语义梳理**：
   - `CustomPathClip`：左右缩放按 `[oldStart, oldEnd]` → `[newStart, newEnd]` 对内部关键帧做归一化时间重映射（`remapKeyframes`）。
   - `RecordedPathClip`：左右缩放调整播放区间时长（改变播放速率），不丢弃原始录制帧，裁剪由属性面板 `in/out` 控制。
   - `OrbitPathClip` / `DollyPathClip` / `CranePathClip` / `FollowPathClip`：基于归一化进度 `t = (time - start) / duration` 采样，左右缩放自然重映射整段运动时长（`Orbit` 的 `SPEED` 模式除外，按角速度随时间推进）。
3. **路径深拷贝基础**：6 类 `CameraPathClip.copy()` 已具备独立 UUID、独立路径参数、关键帧深拷贝及 `FollowPathClip` 演员目标引用保留。
4. **旧工程重叠兼容**：`TimelineModelPersistence.loadFromFile()` 直接恢复存档中的片段，不静默删除历史重叠数据；新建/移动/缩放/粘贴入口统一遵循同轨半开区间 `[start, end)` 不重叠、首尾相接合法、不同摄像机轨道允许重叠。

---

## 3. 发现的问题及代码位置

| 编号 | 级别 | 代码位置 | 问题描述与处理状态 |
|---|---|---|---|
| **B1-01** | **P0** | `MovePathClipCommand.java` | 原实现仅支持单轨道，不支持跨摄像机轨道移动；缺少源/目标轨道锁定检查、非摄像机轨道检查、负时间/NaN/无限值校验；执行/撤销后未调用 `TimelineCameraController.onKeyframeChanged()` 刷新缓存与成片预览。**已修复**。 |
| **B1-02** | **P0** | `ResizePathClipCommand.java` | 原实现缺少轨道锁定与合法时间校验；对 `CustomPathClip` 的 Undo 依赖反向再次调用 `remapKeyframes`，连续缩放后可能产生浮点精度漂移；执行/撤销后未刷新摄像机缓存。**已修复**（Undo 改为精确快照还原每个关键帧原始浮点时间戳）。 |
| **B1-03** | **P0** | `AddPathClipCommand.java`, `DeletePathClipCommand.java` | 缺少轨道锁定、轨道类型及合法区间校验；`AddPathClipCommand` 缺少严格防重叠拒绝模式（供粘贴使用）；执行/撤销后未刷新摄像机缓存。**已修复**。 |
| **B1-04** | **P1** | `ClipboardManager.java`, `TimelinePanel.java`, `TimelineContextMenuFactory.java` | 剪贴板、`Ctrl+C / Ctrl+V` 与右键菜单此前完全不支持 `CameraPathClip` 复制粘贴（含单选/多选、跨摄像机轨道、冲突拒绝）。**已修复**。 |
| **B1-05** | **P1** | `BatchMoveSelectionCommand.java` | 批量移动命令此前仅支持普通 `TimelineClip` 和关键帧，不支持多选 `CameraPathClip` 的原子批量移动与冲突回滚。**已修复**（新增 `PathClipShift`，按移动方向排序避免相邻自碰撞，任一拒绝则全批原子回滚）。 |

---

## 4. 问题优先级汇总

- **P0（已全部关闭）**：B1-01、B1-02、B1-03（命令层合法性校验、锁定保护、跨轨道事务、Undo 零漂移与缓存刷新）
- **P1（已全部关闭）**：B1-04、B1-05（摄像机片段复制粘贴与多选批量移动原子事务）

---

## 5. 修改内容

1. **命令层事务加固**：
   - `MovePathClipCommand`：新增跨摄像机轨道构造器与原子移轨逻辑，保持片段 UUID 身份、防止双轨同时持有、拒绝非摄像机轨道/锁定源或目标轨道/负时间/NaN/重叠；同步刷新 `TimelineCameraController.onKeyframeChanged()`。
   - `ResizePathClipCommand`：增加锁定与区间合法性校验；对 `CustomPathClip` 在首次执行前精确快照 `Map<UUID, Float>` 关键帧时间，确保 Undo 零浮点漂移；同步刷新摄像机缓存。
   - `AddPathClipCommand` / `DeletePathClipCommand`：补齐锁定与区间合法性校验、`strictNoOverlap` 严格拒绝模式与摄像机缓存刷新。
   - `BatchMoveSelectionCommand`：新增 `PathClipShift` 支持多个 `CameraPathClip` 单次 Undo 原子批量移动，冲突时自动回滚整批。
2. **复制与粘贴全入口打通**：
   - `ClipboardManager` 新增 `copyPathClip` / `copyPathClips` / `pastePathClipsToTrack` / `paste(model, history)`：深拷贝独立 ID 与参数/关键帧、保留 Follow 演员引用、多选保持相对时间间距、冲突时整批拒绝且零模型修改、单次 Undo 原子撤销。
   - `TimelinePanel` 接入 `Ctrl+C` / `Ctrl+V`；`TimelineContextMenuFactory` 在摄像机片段右键菜单与摄像机轨道空白右键菜单接入「复制摄像机片段 / 粘贴摄像机片段」。
3. **测试与持久化验证**：
   - 新增 `Phase29B1CameraClipEditingTest`（`t01`–`t10`），开放 `TimelineModelPersistence.loadFromFile(model, viewport, file)` 为 `public` 以便真实文件往返测试。

---

## 6. 修改文件清单

1. [MovePathClipCommand.java](file:///d:/development/DC/director/src/main/java/com/director/ui/timeline/commands/MovePathClipCommand.java)
2. [ResizePathClipCommand.java](file:///d:/development/DC/director/src/main/java/com/director/ui/timeline/commands/ResizePathClipCommand.java)
3. [AddPathClipCommand.java](file:///d:/development/DC/director/src/main/java/com/director/ui/timeline/commands/AddPathClipCommand.java)
4. [DeletePathClipCommand.java](file:///d:/development/DC/director/src/main/java/com/director/ui/timeline/commands/DeletePathClipCommand.java)
5. [BatchMoveSelectionCommand.java](file:///d:/development/DC/director/src/main/java/com/director/ui/timeline/commands/BatchMoveSelectionCommand.java)
6. [ClipboardManager.java](file:///d:/development/DC/director/src/main/java/com/director/ui/timeline/state/ClipboardManager.java)
7. [TimelinePanel.java](file:///d:/development/DC/director/src/main/java/com/director/ui/panels/TimelinePanel.java)
8. [TimelineContextMenuFactory.java](file:///d:/development/DC/director/src/main/java/com/director/ui/timeline/menu/TimelineContextMenuFactory.java)
9. [TimelineModelPersistence.java](file:///d:/development/DC/director/src/main/java/com/director/timeline/persistence/TimelineModelPersistence.java)
10. [zh_cn.json](file:///d:/development/DC/director/src/main/resources/assets/director/lang/zh_cn.json) / [en_us.json](file:///d:/development/DC/director/src/main/resources/assets/director/lang/en_us.json)
11. [Phase29B1CameraClipEditingTest.java](file:///d:/development/DC/director/src/test/java/com/director/timeline/playback/camera/Phase29B1CameraClipEditingTest.java)

---

## 7. 自动化测试结果

执行命令：
`.\gradlew.bat --no-daemon test --tests "*Phase29B1CameraClipEditingTest" --tests "*Phase29A*Test" --tests "*Camera*Test" --tests "*Export*Test" --tests "*Lang*Test" --tests "*I18n*Test"`

| 测试套件 | 结果 |
|---|---|
| `Phase29B1CameraClipEditingTest`（新增 `t01`–`t10`） | **10 / 10 通过** |
| 全部摄像机、Phase 2.9-A、导出与国际化回归测试 | **306 / 306 通过（0 失败，0 跳过）** |
| Gradle 构建状态 | `BUILD SUCCESSFUL`（14s） |

---

## 8. 尚未解决的问题

- **鼠标垂直跨摄像机轨道拖拽 UI 交互**：命令层 `MovePathClipCommand` 已完整支持跨摄像机轨道移动、锁定目标轨道拒绝、防重叠与 Undo/Redo；时间线 UI 的垂直跨轨拖拽视觉引导与非激活摄像机轨道直接编辑权限将在 **Phase 2.9-B.2（多摄像机轨道管理）** 中统一收口。

---

## 9. Phase 2.9-A 冻结范围影响评估

- **零影响**。本阶段未修改 `CameraRuntime`、`TimelineCameraController`、`CameraTrackSampler`、`ExportCameraCoverage`、`CameraMixin`、`MouseMixin`、演员系统或容器渲染管线。全部 Phase 2.9-A 回归测试（`Phase29A1CameraCoreAuditTest`、`Phase29A2CameraProgramPreviewTest`、`Phase29CameraStage1BoundaryTest`）100% 通过。

---

## 10. 真机验收清单

1. **移动与缩放**：左右拖动 `CustomPathClip` 与拉伸左右边缘，确认内部关键帧实时跟随且松开后与预览一致；`Ctrl+Z` / `Ctrl+Y` 单次撤销/重做完整还原。
2. **重叠与首尾衔接**：拖动或缩放片段紧贴相邻片段（首尾相接）允许通过；尝试重叠时拒绝并显示重叠提示，不破坏相邻镜头。
3. **复制与粘贴**：右键菜单与 `Ctrl+C / Ctrl+V` 复制单/多个摄像机片段，在当前时间或另一条摄像机轨道粘贴；修改副本 FOV / 关键帧 / Recorded 裁剪不影响原片段；目标位置已有片段时拒绝粘贴且不产生脏标记。
4. **锁定保护**：锁定摄像机轨道后，轨道片段灰度显示，无法拖动、缩放、删除或粘贴到该轨道。
5. **成片预览联动**：在成片预览暂停状态下移动、缩放、粘贴或撤销摄像机片段，视口画面立即刷新。
6. **保存重开**：编辑后的多轨摄像机片段保存并重新打开工程后完全一致。
