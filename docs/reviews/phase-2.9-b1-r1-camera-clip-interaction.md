# Phase 2.9-B.1-R1 — 摄像机片段交互收尾专项审查报告

- **审查基线**：`5930c74e`（`main`）
- **专项定位**：基于 Phase 2.9-B.1 真机验收（28/30 通过、0 失败、2 待确认），按最终产品交互策略完成小范围收尾：禁止摄像机片段跨轨道拖拽、保留跨轨道复制粘贴并放开未激活（未锁定）摄像机轨道的编辑能力、完成 `FollowPathClip` 复制/持久化专项审计与自动化回归。
- **冻结边界确认**：未修改已冻结的 Phase 2.9-A（采样/控制权/成片预览/导出）、Phase 2.8 演员系统、容器渲染管线、时间线通用框架及摄像机单轨激活策略；未提前进入 Phase 2.9-B.2。

---

## 一、变更与代码审计结果

### 1. 禁止摄像机片段跨轨道拖拽（交互层收口）

| 检查项 | 实现方案 | 代码位置 |
|---|---|---|
| 同轨道水平拖动 | 保留原水平拖动、吸附、重叠冲突拦截与关键帧跟随预览 | `TimelinePathClipDragHandler.dragPathClip(...)` |
| 跨轨道垂直拖动拦截 | 透传实时 `mouseY / trackAreaTop / scrollY`，解析当前鼠标所在轨道；若目标轨道存在且与源轨道不同，标记 `crossTrackRejected = true`、将预览回退至原位置并展示阻塞提示 | `TimelineInteractionHandler.java`、`TimelinePathClipDragHandler.java` |
| 多选拖拽保护 | 多选摄像机片段拖拽同样受 `crossTrackRejected` 约束，任一指针落入异轨即整批取消预览与提交，无法绕过 | `TimelinePathClipDragHandler.dragPathClip(...)` / `finishInteraction(...)` |
| 零副作用取消 | 异轨松手后直接清理交互状态，**不产生 Undo 记录**、**不修改模型**、**不触发 Dirty / ModelChange** | `TimelinePathClipDragHandler.finishInteraction(...)` |
| 底层与非摄像机轨道保护 | 未破坏 `MovePathClipCommand` 底层能力，也未影响非摄像机 `TimelineClip` 的跨轨道移动 | `MoveClipCommand` / `MovePathClipCommand` |
| 无头环境安全 | `showCrossTrackBlockedHint()` 与 `showOverlapHint()` 均增加 `DirectorServices.isInitialized()` 及 `imgui.isInitialized()` 守卫，避免无头测试调用原生 `ImGui.setTooltip` 崩溃 | `TimelinePathClipDragHandler.java` |

### 2. 跨轨道复制粘贴 & 未激活摄像机轨道可编辑性

排查确认此前存在 **3 处 UI 拦截** 阻止用户编辑未激活（但未锁定）的摄像机轨道，本次统一放开并保留 `track.isLocked()` 锁定保护：

1. `TimelinePathClipDragHandler.onPathClipClicked(...)`：移除 `if (activeTrack != track) return;`，允许选中、拖动、缩放未激活且未锁定的摄像机轨道片段。
2. `TimelinePathClipDragHandler.updateResizeCursor(...)`：移除 `if (activeTrack != track) return;`，允许未激活摄像机轨道片段边缘缩放光标提示。
3. `TimelineContextMenuFactory.createPathClipMenu(...)`：移除对非激活轨道直接返回并提示「仅允许编辑当前激活摄像机轨道」的拦截，允许右键复制、粘贴、删除、编辑属性；锁定轨道仍保持拦截。

### 3. `FollowPathClip` 复制、粘贴与持久化专项审计

| 审计项 | 结论 | 说明 |
|---|---|---|
| 独立 ID 与参数深拷贝 | 通过 | `FollowPathClip.copy()` 生成独立 UUID，完整复制 `lookAtActorId`、`lookAtGroupId`、`aimActorId`、`entityId`、`anchor`、`aim`、`positionBone`、`aimBone`、`smoothing`、`easing`、`local`、`offset`、`fallback`、`fovOverride`、`keys`、`motion`，无运行时共享可变状态 |
| 粘贴到空白摄像机轨道（真实缺陷修复） | **已修复** | `AddPathClipCommand.doExecute()` 此前仅将 `RecordedPathClip` 与 `CustomPathClip` 排除在 `"Camera entry"` 关键帧捕获之外，导致自包含的 `FollowPathClip` 在粘贴到空白摄像机轨道且无实时镜头样本时被错误拒绝（或在有镜头时写入多余的 `Camera entry` 关键帧）。本次已将 `FollowPathClip` 纳入自包含排除列表 |
| 保存 / 重载持久化 | 通过 | `TimelineModelPersistence` 完整保存与恢复 `FollowPathClip` 的全部字段与 offset 关键帧 |
| 目标演员缺失安全降级 | 通过 | 当 `lookAtActorId` 对应演员不存在时，`FollowPathClip.sample(...)` 安全回退至 `fallback` 坐标，不抛异常、不返回 `NaN` |
| Undo / Redo 完整性 | 通过 | 跨轨道粘贴 `FollowPathClip` 后 Undo 彻底移除副本，Redo 准确恢复 |

---

## 二、修改文件清单

1. `src/main/java/com/director/ui/timeline/interaction/TimelineInteractionHandler.java`
2. `src/main/java/com/director/ui/timeline/interaction/TimelinePathClipDragHandler.java`
3. `src/main/java/com/director/ui/timeline/menu/TimelineContextMenuFactory.java`
4. `src/main/java/com/director/ui/timeline/commands/AddPathClipCommand.java`
5. `src/main/resources/assets/director/lang/en_us.json`（新增 `gui.director.camera.cross_track_drag_blocked`）
6. `src/main/resources/assets/director/lang/zh_cn.json`（新增 `gui.director.camera.cross_track_drag_blocked`）
7. `src/test/java/com/director/ui/timeline/interaction/Phase29B1R1CameraClipInteractionTest.java`（新增 7 项专项回归测试）

---

## 三、自动化测试验证

执行命令：
```powershell
.\gradlew.bat --no-daemon test --tests "*Phase29B1*Test" --tests "*Phase29A*Test" --tests "*Camera*Test" --tests "*Export*Test" --tests "*Lang*Test" --tests "*I18n*Test"
```

- **构建结果**：`BUILD SUCCESSFUL`（`13s`）
- **总计**：**313 / 313 通过**，0 失败，0 错误，0 跳过
- **新增专项测试**（`Phase29B1R1CameraClipInteractionTest`，7/7 通过）：
  - `t01_sameTrackHorizontalDragValid`：同轨道水平拖动正常提交与 Undo/Redo
  - `t02_crossTrackDragRejectedWithZeroSideEffects`：跨轨道拖动预览回退、松手取消、0 Undo、0 模型变更
  - `t03_multiSelectDragCannotBypassCrossTrackRestriction`：多选摄像机片段跨轨道拖动被整批拦截
  - `t04_crossTrackCopyPasteOntoInactiveUnlockedCameraTrack`：未激活且未锁定摄像机轨道支持跨轨道复制粘贴及副本独立性
  - `t05_followClipCopyPastePersistenceUndoAndMissingTargetFallback`：`FollowPathClip` 跨轨道粘贴到空白轨道、独立 ID/参数隔离、Undo/Redo、保存重载持久化及缺失演员安全回退
  - `t06_lockedTrackStillBlocksEditingAndPaste`：锁定摄像机轨道仍严格禁止拖动与粘贴
  - `t07_nonCameraClipCrossTrackMoveUnaffected`：非摄像机 `TimelineClip` 跨轨道移动不受影响

---

## 四、建议真机复核清单（精简版）

1. **同轨拖动 / 异轨拦截**：将摄像机片段向另一条摄像机轨道拖动时，片段保持原位并显示禁止跨轨提示；松手后无撤销记录、工程无未保存星号；多选多个片段拖向异轨同样被拦截。
2. **跨轨复制粘贴 & 未激活轨道编辑**：在未激活（未锁定）的摄像机轨道上可直接点击、拖动、缩放及右键复制/粘贴片段，且不自动切换激活轨道。
3. **`FollowPathClip` 复制粘贴**：复制一个绑定了演员的 `FollowPathClip` 并粘贴到另一条空白摄像机轨道，检查副本独立可调、保存重开后目标演员与参数完整。
