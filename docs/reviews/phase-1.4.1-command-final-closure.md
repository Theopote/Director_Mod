# Phase 1.4.1 — 命令事务安全、编辑会话与历史生命周期专项

## 1. 审查基线

| 项 | 值 |
|----|----|
| 任务书审查基线 | `1f1174e3b881b6978e7f373c2d5a8be90813a4b5` |
| 工作区起始 HEAD | `a5e137e7fee03d788d9ba4288d343d88497092cc`（演员面板布局提交，非本轮范围） |
| 前置报告 | `docs/reviews/phase-1.4-command-undo-redo.md` |
| 本轮范围 | DIR-013-01 … DIR-013-10 |
| 明确禁止 | 重写命令框架 / 第三方 Undo 库 / Track UUID / Camera Graph 插值 / Gizmo 数学 / Phase 1.5 |

本轮先审计真实调用链，再做最小必要修改；完成后停止，等待独立验收。

## 2. 任务结论总表

| ID | 主题 | 结论 | 代码修改 |
|----|------|------|----------|
| DIR-013-01 | 历史生命周期与模型隔离 | **已修复** | `TimelineCommandHistory.setModel`、`project_restored`、跨模型拒绝 |
| DIR-013-02 | 连续编辑与 Undo/Redo | **已修复** | undo/redo 前 `discardUncommittedEdits` |
| DIR-013-03 | 命令结果契约 | **已确认并文档化** | 基类 javadoc；不改 remapping 语义 |
| DIR-013-04 | 批量失败与局部补偿 | **部分加强** | `DeleteActor`/`DeleteTrack` compensate；BatchDelete 既有回滚已核实 |
| DIR-013-05 | 可变快照隔离 | **审查通过（有证据）** | Camera KF / Vec3d 既有拷贝；注释强化 |
| DIR-013-06 | 派生状态与编辑限制 | **审查有残留** | `markDurationDirty` 已有；UI Selection 不同步记入剩余风险 |
| DIR-013-07 | 历史容量与重入 | **已修复** | `trimToCapacity`、`mutatingHistory` |
| DIR-013-08 | 恢复保存弹窗 | **已修复** | sticky `ImBoolean`、Esc 取消、确认异常仍关闭 |
| DIR-013-09 | 生产路径回归测试 | **已补充** | 见第 9 节 |
| DIR-013-10 | 交付 | **本报告 + BUILD SUCCESSFUL** | — |

## 3. 真实调用链（审计证据）

```
UI / Shortcut / Gizmo / 属性面板
        │
        ▼
TimelineCommandBridge.execute(command)     // bind 仅赋值，不清历史
        │
        ▼
TimelineCommandHistory.executeCommand
        ├── acceptsCommandModel（同实例）
        ├── mutatingHistory 重入拒绝
        ├── command.executeResult()
        │     └── BaseTimelineCommand：compensate* → markDirty/markDurationDirty
        └── APPLIED && canUndo → undoStack；clear redo；trimToCapacity

Undo/Redo:
        discardUncommittedEdits()   // 先于命令执行
          ├── ActorGizmoController.cancelGizmoDrag()      // 草稿；不写源 clip
          ├── ActorBoneGizmoController.cancelDraft()
          ├── CameraPathEditController.discardUncommittedGizmoEdit()  // pendingGizmoUndo 先恢复
          └── TimelineClipEditSession.cancelAllPending()
        → command.undoResult()/executeResult()
        → 仅 APPLIED 后移动栈
```

| 路径 | 清历史？ | 证据 |
|------|----------|------|
| `setModel(same)` | 否 | early return |
| `setModel(other/null)` | 是 | `clear()` |
| `timeline_reset` | 是 | workspaceListener |
| `commitRestoredState` → `project_restored` | 是 | 本轮新增（覆盖 `reload`/`openProject`） |
| `TimelinePanel.clearWorkspaceEditingState` | 是 | `commandHistory.clear()` |
| `TimelineCommandBridge.bind` | 否 | 仅换引用 |

容器命令：`ContainerCommandBridge.bindHistory` 共用同一 `TimelineCommandHistory`，**无独立 Undo 栈**。

## 4. 各任务审查与修改

### DIR-013-01 历史生命周期与模型隔离 — FIXED

**已确认缺口（基线）：** `setModel` 仅换监听器不清栈；`reload`→`commitRestoredState` 不发 `timeline_reset`。

**修改后：**

1. `TimelineCommandHistory.setModel`：实例变化才 `clear()`；同实例保留。
2. `TimelineModel.commitRestoredState` 末尾 `notifyModelChanged("project_restored")`。
3. History 监听 `timeline_reset` **与** `project_restored`。
4. `executeCommand` 拒绝 `BaseTimelineCommand.model != history.model`（跨工程命令不入栈、不执行）。

### DIR-013-02 连续编辑与 Undo/Redo — FIXED

**已确认缺口：** Undo 先执行命令再 `cancelActorTransformPreview`，有覆盖风险。

**修改后顺序：** 丢弃未提交会话 → 执行 undo/redo → 成功后移栈。取消失败则中止，不执行历史命令。

| 会话 | 取消语义 |
|------|----------|
| Actor Gizmo | `editingClip = draft`；cancel 只停会话+恢复预览 |
| Camera Path | 拖动中改 live KF；`discardUncommittedGizmoEdit` 先跑 `pendingGizmoUndo` |
| Clip 属性 | `TimelineClipEditSession.cancel()` 恢复 snapshot |

未改 Gizmo / Camera Graph 数学。

### DIR-013-03 命令结果契约 — DOCUMENTED（兼容保留）

`APPLIED && !canUndo() → NO_CHANGE` 保留为**既有兼容契约**：子类用 `canUndo`/成功标志表达「是否产生可记录变更」。不可逆且需 Dirty 的路径须显式 `setResult`。

概念区分写入 `TimelineCommand.Result` 与 `BaseTimelineCommand.executeResult` javadoc。**未**做会引发大量回归的基类语义重写。

### DIR-013-04 批量失败与局部补偿 — STRENGTHENED

| 命令 | 审查结论 |
|------|----------|
| `BatchMoveKeyframeTimesCommand` | 全量预校验；`compensateExecute` 反向 apply |
| `BatchDeleteSelectionCommand` | 子命令列表；抛错 `rollbackExecute`；锁定项跳过（有意非 all-or-nothing） |
| `DeleteActorCommand` | 执行前身份/轨道/分组校验；本轮补 `compensateExecute` |
| `DeleteTrackCommand` | 本轮补 `compensateExecute` 恢复已移除轨道 |

**未确认需改：** BatchDelete「锁定跳过仍部分成功」为产品语义，非事务缺口。

### DIR-013-05 可变快照隔离 — AUDIT PASS

- `CameraKeyframe.setPosition` 内部 `new Vector3f(position)`。
- Camera gizmo：`new Vector3f(before)` 捕获。
- `Vec3d` 不可变；Orbit/Dolly before 存局部引用即可。
- Actor transform：draft 隔离，commit 才写源。
- **禁止**全模型深拷贝；无新增。

### DIR-013-06 派生状态与编辑限制 — AUDIT + RESIDUAL

- 命令成功：`markDirty` + `markDurationDirty`。
- 播放/导出：`VideoExportManager.blockEditingDuringExport`；Gizmo 在 playing/scrubbing/locked/muted 时 cancel。
- **残留（未改）：** `TimelinePanel.undo/redo` 不刷新 `DirectorServices.uiSelection()`；删除/恢复后 Inspector 可能短暂陈旧。归 Phase 1.5 UI 同步，非本轮全量重建。

### DIR-013-07 历史容量与重入 — FIXED

- `setMaxHistorySize` 后立即 `trimToCapacity`（undo 优先；超额裁 redo）。
- `execute/undo/redo` 期间 `mutatingHistory` 拒绝重入。
- 容量下限仍为 10（既有 API）。

### DIR-013-08 恢复保存弹窗 — FIXED

- sticky `recoveredSavePopupOpen`；仅在 open 时 `ImGui.openPopup`，避免 Esc 后每帧重开。
- Esc/关窗：`ImBoolean` 变 false → `onRecoveredSaveCancel`。
- 确认回调异常：`finally` 仍 `closeRecoveredSaveConfirm`。
- `PendingRecoveredSave(revision, Path)` 契约保留；过期确认不回退普通 Save。
- 测试：同路径 `commitRestoredState` 后旧确认失效。

## 5. 实际修改文件

| 文件 | 变更摘要 |
|------|----------|
| `TimelineCommandHistory.java` | 模型隔离、discard 先于 undo、容量、重入、跨模型拒绝 |
| `TimelineModel.java` | `project_restored` 通知 |
| `CameraPathEditController.java` | `discardUncommittedGizmoEdit` |
| `TimelineClipEditSession.java` | `cancelAllPending` |
| `DialogManager.java` | 弹窗生命周期 / Esc / 异常关闭 |
| `BaseTimelineCommand.java` / `TimelineCommand.java` | Result/canUndo 契约文档 |
| `DeleteActorCommand.java` / `DeleteTrackCommand.java` | `compensateExecute` |
| 测试 ×4 + Clipboard 断言适配 | 见下节 |
| 本报告 | `docs/reviews/phase-1.4.1-command-final-closure.md` |

## 6. 修改前后行为差异

| 场景 | 修改前 | 修改后 |
|------|--------|--------|
| History 换到另一 `TimelineModel` | 旧命令可能残留 | 清空 |
| 同模型重复 `setModel` | （无 early return） | 保留历史 |
| `reload`/`commitRestoredState` | 历史可能保留旧对象命令 | `project_restored` 清空 |
| Bridge 执行外工程命令 | 可能改错模型并入栈 | `REJECTED`，不执行 |
| Undo 时 Camera 拖动中 | 先 Undo 再取消，可能覆盖 | 先 discard 草稿再 Undo |
| 动态缩小容量 | 仅入栈时裁剪 | `setMaxHistorySize` 立即 trim |
| Esc 关闭恢复保存弹窗 | 可能每帧 `openPopup` | sticky ImBoolean，取消清 pending |

## 7. 已确认问题 vs 未确认风险

| 类型 | 项 |
|------|-----|
| 已确认并修复 | R01 模型切换不清历史；R02 Undo/Gizmo 顺序；R05 容量；R06 弹窗；跨模型 Bridge |
| 已确认并文档化 | R04 APPLIED/canUndo 混用（兼容保留） |
| 机制缺口已局部补 | R03 空 compensate — Actor/Track 删除已补；Batch* 既有回滚 |
| 未确认 / 残留 | UI Selection 与 Undo 不同步；BatchDelete 锁定跳过的产品语义；真机 Esc/ImGui 帧级行为；属性面板滑动条与 History 的集成仅通过 `cancelAllPending` 单测外路径 |

## 8. 生产测试及真实断言

| 类 / 方法 | 断言要点 |
|-----------|----------|
| `TimelineCommandHistoryLifecycleTest.switchingModelInstanceClearsHistory` | A→B 清栈 |
| `…rebindingSameModelKeepsHistory` | 同实例保留 |
| `…unbindingModelClearsHistory` | null 清栈 |
| `…projectRestoredClearsHistoryOnSameModelInstance` | `commitRestoredState` 清栈 |
| `…oldModelCommandRejectedByBoundHistory` | 跨模型 `REJECTED`、零轨道 |
| `…rejectedRedoKeepsCommandOnRedoStack` | Redo REJECTED 留栈 |
| `…shrinkingCapacityTrimsOldestUndo` | 容量裁剪 |
| `…noChangeDoesNotClearRedo` | NO_CHANGE 保留 redo |
| `TimelineCommandEditSessionSafetyTest.cameraKeyframeSnapshotIsIsolated…` | Vector3f 拷贝不被外部污染 |
| `…discardUncommittedCameraEditBeforeUndo…` | discard 不覆盖 Undo 结果 |
| `…continuousStateChangeProducesSingleHistoryEntry` | 单条 StateChange |
| `ProjectCommandsRecoveredSaveTest.samePathReloadInvalidates…` | revision 变化后确认不写盘 |
| `DialogManagerRecoveredSavePopupTest` | 取消回调；确认异常仍关闭 |
| 既有 `TimelineCommandHistorySafetyTest` / `TimelineClipCommandCompensationTest` / `ProjectCommandsRecoveredSaveTest` | 继续通过 |
| `ClipboardAudioBindingTest.crossModelPaste…` | 适配为拒绝且无残留（不再要求抛异常） |

## 9. 构建结果

```text
.\gradlew.bat test build
BUILD SUCCESSFUL in 31s
9 actionable tasks: 4 executed, 5 up-to-date
```

（完整回归约 2227 tests；本轮无失败。）

Minecraft 真机测试：**未进行**，不宣称真机通过。

## 10. Minecraft 人工测试清单

1. 打开工程 A 编辑若干步 → Reload / Open 同世界工程 → Undo 应不可用或不再作用于旧对象。  
2. Actor Gizmo 拖动中按 Undo：预览回到拖前，历史一步生效，不被草稿覆盖。  
3. Camera Graph 拖动关键帧中 Undo：位置回到命令前，非拖动中点。  
4. 属性面板拖动 clip 数值中 Undo：草稿取消，历史正确。  
5. 恢复工程 Save 弹窗：Cancel / Esc / 标题栏关闭均不写盘；Reload 后旧确认无效。  
6. 删除多选（含锁定轨）→ 一步 Undo；中途失败无半删残留。  
7. 删除 Actor → Undo → 轨道、引用、选择恢复。  
8. 播放 / 导出中尝试 Undo 或编辑：应拒绝。

## 11. 剩余风险与后续归属

| 风险 | 优先级 | 归属 |
|------|--------|------|
| Undo 后 UI Selection / Inspector 陈旧 | P2 | Phase 1.5 或专项 UI 同步 |
| 跨文件保存协调（Timeline vs Actor 库） | P2 | Phase 1.6 |
| BatchDelete 锁定跳过的产品确认 | P3 | 产品/验收抽查 |
| ImGui Esc 帧级行为真机验证 | P2 | 人工清单 #5 |
| 不可逆 APPLIED 若未来需要 Dirty | P3 | 显式 `setResult`，勿改 remapping |

## 12. 本轮结束

Phase 1.4.1 完成。**停止修改**，等待独立验收，**不**自动进入 Phase 1.5。
