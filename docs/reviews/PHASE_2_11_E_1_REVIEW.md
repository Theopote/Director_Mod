# Phase 2.11-E.1 — 发布前工程数据安全、异常恢复与资源生命周期审查报告

> **工作原则**：Audit First、Fix Only Confirmed Issues（不重构架构、不改动已通过验收的行为、不接管并行开发中的群演模块，保持现有 Fabric + ImGui Dockspace 架构）
> **前置状态**：
> - Phase 2.11-D.4（全局视觉、交互一致性与综合创作收口）：**PASS / FROZEN**（用户真机验收通过，正式冻结；已更新 `docs/reviews/PHASE_2_11_D_4_REVIEW.md`）
> **真机验收结论**：**24/24 全部通过 / 正式冻结（PASS / FROZEN）**——工程保存安全 6/6、工程加载与切换 5/5、世界状态恢复 6/6、编辑中断与资源清理 7/7 全部通过，Gizmo 失焦事务回滚及再次拖动观察项正式关闭。删除演员后灯光解绑与 Undo 恢复保留至最终综合验收，显存量化数据转入 Phase 2.11-E.3。
> - 跨阶段保留事项：Phase 2.11-B 长时间运行及极限规模测试、Phase 2.11-C 六项视频导出音频专项测试、Phase 2.11-D.3 未完整覆盖的选择边界测试（均保留原始状态，不自动标记为通过）

---

## 1. 实际审查基准 Commit SHA 与工作区并行开发状态

- **实际审查基准 HEAD**：`6bd8a0e0df497cde2a74b1ee2015b2536c40a92a`（`Phase 2.11-D.4: global consistency closure, search-scoped batch safety, multi-select snap, i18n, and review report`）
- **工作区并行开发状态（全程严格保护，零修改、零回退、零暂存、零提交）**：
  - `M src/main/java/com/director/actor/animation/ActorPerformance.java`
  - `M src/main/java/com/director/ui/actor/pose/CrowdTraffic.java`
  - `M src/main/java/com/director/ui/actor/pose/EnsembleAvoidance.java`
  - `M src/main/java/com/director/ui/actor/pose/EnsemblePreview.java`
  - `M src/main/java/com/director/ui/actor/pose/SequenceRoutes.java`
  - `M src/main/java/com/director/ui/actor/pose/SequenceTerrain.java`
  - `?? src/main/java/com/director/ui/actor/pose/SequenceDetour.java`
- **测试覆盖范围如实说明**：本轮 `.\gradlew.bat --no-daemon test remapJar` 在当前工作区上执行，因此全量测试结果覆盖的是「本提交代码 + 上述 7 个未提交并行开发文件」的联合代码状态，**不等同于纯提交快照的独立构建结果**。

---

## 2. 专项审计结论总览（Sections 2–9）

| 审查域 | 结论 | 关键核查依据 |
|---|---|---|
| **2. 工程保存与原子写入安全** | **安全基线完好** | `AtomicFileWriter`（临时文件 + `ATOMIC_MOVE` 安全替换）覆盖 `TimelineModelPersistence`、`ContainerPersistence`、`DirectorProjectArchive`、`WorldJsonFile`、`WorldRestoreJournal`、`ProjectLoadTransaction`；`AutoSaveManager` 在保存失败时保留 `dirty = true`，仅当 `editRevision` 匹配时清脏，且在工程切换事务或视频导出期间自动暂缓；`ContainerPersistence.awaitActiveWriteCompletion()` 防止自动保存与事务备份 TOCTOU 并发。 |
| **3. 工程加载与切换事务安全** | **发现 1 项 P1（已修复）** | `DirectorProjectArchive.prepareAndValidate()` + `ProjectLoadTransaction` 五阶段状态机（`PREPARE -> VALIDATE -> BACKUP -> COMMIT -> FINALIZE` + SHA-256 校验与回滚）保证损坏工程预校验失败不修改实时状态；但 `TimelinePanel.clearWorkspaceEditingState()` 在工程切换/新建/重载时遗漏了世界拾取器、放置器、灯光控制器、体素 Gizmo、待确认弹窗与 UI 选区清理（**E1-P1-02 已修复**）。 |
| **4. 工程对象引用完整性** | **发现 1 项 P1（已修复）** | `DeleteActorCommand.findTargetReferences()` 已覆盖摄像机 LookAt/Follow、演员关系/注视片段并在 Undo 时恢复，但遗漏了 `PointLight.rig().actorId()`，导致删除演员后绑定灯光残留悬空 `actorId` 且无法随 Undo 恢复绑定（**E1-P1-03 已修复**）。 |
| **5. 世界状态恢复与数据污染防护** | **发现 1 项 P0（已修复）** | `DirectorScreen.performCloseCleanup()` 具备 `closeCleanupDone` 幂等保护，先停时间线与可见性任务再恢复季节/时间/容器且不破坏用户原始方块与自然积雪；但静态 `DirectorScreen.pendingRestoreState`（40 tick 延迟世界时间与 `DO_DAYLIGHT_CYCLE` 恢复）未绑定世界/会话标识，且退出存档或切换维度时未清理，存在退出世界 A 后 2 秒内进入世界 B 覆盖世界 B 时间与游戏规则的跨世界污染风险（**E1-P0-01 已修复**）。 |
| **6. 异步任务生命周期** | **发现 1 项 P2（已修复）** | 区块/选区网格/景深/导出管线均具备 `sessionEpoch`、daemon 线程与边界限制；但 `PlayerCameraRecorder.checkpoint()` 异步写入 `.draft` 时未做录制代际校验，`finish()` / `disconnect()` 删草稿后在途异步写盘可能重新生成已删除的 `.draft` 文件（**E1-P2-01 已修复**）。 |
| **7. 渲染及原生资源生命周期** | **安全基线完好** | `CameraDepthOfField` 仅释放 Director 自有 `colorCopy` 与 `lensBuffer`（不触碰 Minecraft/Iris 共享帧缓冲），通过 `closeIfEpochUnchanged()` 调度到渲染线程且 `close()` 幂等；`FFmpegVideoEncoder` 使用 daemon 日志排空线程、`ExportIoWatchdog` 超时监控与临时文件原子发布。 |
| **8. 编辑事务与异常中断（含 D.4 Gizmo 复查）** | **发现 1 项 P1（已修复）** | 逐一核查 6 个控制器取消接口及 `GizmoInteractionController`：D.4 新增的 `GizmoRenderEvents.cancelActiveWorldGizmoDrag()` 在失焦时调用 `gm.getController().clearHover()`，但 `clearHover()` 在 `state == DRAGGING` 时直接 `return`（空操作），导致失焦后 `GizmoInteractionController` 仍卡在 `DRAGGING` 状态且未取消 `VoxelGizmo`（**E1-P1-01 已修复**，并补充真实拖拽→取消→再次拖拽行为测试）。 |
| **9. 日志与错误反馈** | **安全基线完好** | 保存/加载/导出失败均通过 `ContainerStatusFeedback` / 结果对象与结构化日志反馈，无每帧刷屏或无意义底层堆栈弹窗；本轮未引入新诊断面板。 |

---

## 3. 发现的问题、分级与修复方案

| 编号 | 级别 | 代码位置 | 问题描述 | 修复方案 | 状态 |
|---|---|---|---|---|---|
| **E1-P0-01** | **P0** | `DirectorScreen.java`、`DirectorClient.java` | 静态 `pendingRestoreState` 未绑定世界/会话代际，且断连/切换维度时未清理，退出世界 A 后 40 tick 内进入世界 B 会将世界 A 的时间与 `DO_DAYLIGHT_CYCLE` 规则写入世界 B | 为 `PendingRestoreState` 绑定 `WorldPlaySession.currentGeneration()` 与 `WorldIdentifier.getCurrentWorldId()` 并在 `tickPendingRestore()` 中校验失效；新增 `DirectorScreen.clearPendingRestore()`，在 `DirectorClient.cleanupSessionOnDisconnect()` 与 `observeClientDimension()` 顶层（`try` 块外）无条件调用 | **已修复** |
| **E1-P1-01** | **P1** | `GizmoInteractionController.java`、`GizmoRenderEvents.java` | `GizmoInteractionController.clearHover()` 在 `DRAGGING` 状态下刻意直接返回（供 ImGui 悬停时保活手势），导致 D.4 失焦取消调用成为空操作，状态机卡在 `DRAGGING` 且遗漏 `VoxelGizmo.stop()` | 新增 `GizmoInteractionController.cancelDrag()` 复位 `IDLE` / 句柄 / 拖拽状态且绝不调用 `endDrag()`（零 Undo）；`GizmoRenderEvents.cancelActiveWorldGizmoDrag()` 补充调用 `VoxelGizmo.stop()` 与 `gm.getController().cancelDrag()` | **已修复** |
| **E1-P1-02** | **P1** | `TimelinePanel.java` | 工程新建/切换/重载时 `clearWorkspaceEditingState()` 未清理世界拾取器、演员放置器、拖拽放置器、灯光控制器、体素/世界 Gizmo、动画资产弹窗回调与属性/UI 选区 | 在 `clearWorkspaceEditingState()` 中补齐上述幂等清理调用 | **已修复** |
| **E1-P1-03** | **P1** | `DeleteActorCommand.java` | 删除演员时未解除绑定在该演员上的 `PointLight.rig().actorId()`，导致悬空引用且 Undo 无法恢复绑定 | 在 `findTargetReferences()` 中纳入 `model.getPointLights()` 中匹配 `actorId` 的灯光刚体引用，删除时置 `null`、Undo 时精确恢复原绑定 | **已修复** |
| **E1-P2-01** | **P2** | `PlayerCameraRecorder.java` | `checkpoint()` 异步写 `.draft` 与 `finish()`/`disconnect()` 删除 `.draft` 存在竞态，在途写入可能重建草稿 | 引入 `AtomicLong recordingEpoch` 代际校验，写盘前二次校验代际，并在 `finish()` 中通过 `checkpoint.whenComplete(...)` 确保延迟清理 | **已修复** |

### 未修改的观察项及原因
- **并行群演模块（7 个未提交文件）**：按 0 节工作原则全程只保护不触碰，待并行开发完成后独立专项审查。
- **既有架构边界**：不重构 `ProjectLoadTransaction`、`DirectorMouseRouting`、`AutoSaveManager` 或 OpenGL 渲染管线；已验证无缺陷的模块保持零改动。

---

## 4. 实际修改文件列表

| 文件 | 类型 | 修改原因 |
|---|---|---|
| `docs/reviews/PHASE_2_11_D_4_REVIEW.md` | 修改 | 登记 D.4 为 `PASS / FROZEN` 并保留既有跨阶段未测项 |
| `src/main/java/com/director/ui/DirectorScreen.java` | 修改 | `PendingRestoreState` 绑定世界/会话代际并新增 `clearPendingRestore()`（E1-P0-01） |
| `src/main/java/com/director/client/DirectorClient.java` | 修改 | 断连与切维度顶层无条件调用 `DirectorScreen.clearPendingRestore()`（E1-P0-01） |
| `src/main/java/com/director/client/gizmo/GizmoInteractionController.java` | 修改 | 新增不触发提交的 `cancelDrag()` 状态机复位接口（E1-P1-01） |
| `src/main/java/com/director/client/gizmo/GizmoRenderEvents.java` | 修改 | 失焦取消接入 `VoxelGizmo.stop()` 与 `GizmoInteractionController.cancelDrag()`（E1-P1-01） |
| `src/main/java/com/director/ui/panels/TimelinePanel.java` | 修改 | `clearWorkspaceEditingState()` 补齐工程切换全链路工具与选区清理（E1-P1-02） |
| `src/main/java/com/director/ui/timeline/commands/DeleteActorCommand.java` | 修改 | 删除演员同步解绑 `PointLight.rig().actorId()` 并在 Undo 时恢复（E1-P1-03） |
| `src/main/java/com/director/client/camera/PlayerCameraRecorder.java` | 修改 | 异步 `.draft` 写入增加 `recordingEpoch` 代际护栏与收尾清理（E1-P2-01） |
| `src/test/java/com/director/client/gizmo/GizmoInteractionControllerTest.java` | 修改 | 新增 `cancelDragAbortsWithoutCommittingAndAllowsCleanNextDrag` 真实拖拽回滚与重启测试 |
| `src/test/java/com/director/persistence/Phase211E1DataSafetyAndLifecycleTest.java` | 新增 | 新增 4 项 E.1 跨世界恢复失效、演员删灯解绑/Undo、损坏包保活/保存失败保脏、重复清理幂等行为测试 |
| `docs/reviews/PHASE_2_11_E_1_REVIEW.md` | 新增 | 本审查报告 |

---

## 5. 新增自动化行为测试

共新增 **5 项**行为测试（全部通过）：
1. `GizmoInteractionControllerTest.cancelDragAbortsWithoutCommittingAndAllowsCleanNextDrag` — 验证真实拖拽启动→移动→`cancelDrag()` 后状态复位 `IDLE`、句柄清空、零 `endDragSession()` 提交，且下一次拖拽正常启动与提交；
2. `Phase211E1DataSafetyAndLifecycleTest.pendingWorldRestoreIsClearedOnDisconnectAndDimensionSwitch` — 验证断连及切换维度立即清除挂起的延迟世界时间恢复任务；
3. `Phase211E1DataSafetyAndLifecycleTest.deleteActorCommandDetachesPointLightRigAndRestoresOnUndo` — 验证删除演员清除绑定灯光的悬空 `actorId` 且 Undo 精确恢复原绑定；
4. `Phase211E1DataSafetyAndLifecycleTest.corruptedArchiveLoadPreservesLiveProjectAndFailedSavePreservesDirty` — 验证损坏 `.director` 加载失败后实时工程完好无损，保存失败不清除 `AutoSaveManager` 脏标记；
5. `Phase211E1DataSafetyAndLifecycleTest.repeatedCleanupOperationsAreIdempotent` — 验证断连清理、`CameraDepthOfField.close()` 与 `GizmoRenderEvents.cancelActiveWorldGizmoDrag()` 重复调用安全幂等。

---

## 6. 全量测试及构建结果

执行命令：`.\gradlew.bat --no-daemon test remapJar`

- **构建结果**：`BUILD SUCCESSFUL in 2m 39s`
- **全量自动化测试**（解析 `build/test-results/test/TEST-*.xml`）：
  - 测试套件总数：**657**
  - 测试用例总数：**4,609**（较 D.4 增加 +5 项）
  - 通过：**4,605**
  - 失败：**0**
  - 错误：**0**
  - 跳过：**4**（均为既有环境依赖跳过，无新增跳过）
- **构建产物**：`build/libs/director-1.0.0.jar`（`23,566,662 bytes` / **22.47 MiB**）
- **测试代码状态声明**：上述结果在包含工作区 7 个未提交并行群演文件的状态下执行。

---

## 7. 无法通过自动化验证的项目与真机验收清单

以下依赖真实 Minecraft 服务端/客户端世界、GLFW 窗口焦点、OpenGL 上下文与真实磁盘 I/O 的项目需由真机验收确认：

- [未确认] **跨世界时间恢复隔离**：在存档 A 打开并关闭 Director 后立刻（2 秒内）退出并进入存档 B，存档 B 的时间与 `doDaylightCycle` 规则不被存档 A 覆盖
- [未确认] **维度切换清理**：从主世界切换至下界/末地后，无旧维度延迟时间恢复、定位高亮或世界拾取残留
- [未确认] **Gizmo 失焦真实回滚与再拖拽**：在世界中拖动演员/灯光/体素/摄像机路径 Gizmo 过程中 Alt-Tab 切出再切回，对象恢复原位、Undo 栈无新增条目，且立即再次点击手柄可正常拖动
- [未确认] **工程切换全链路清理**：在开启拾取/灯光/放置/Gizmo 状态下执行新建或切换工程，旧工程选区、辅助元素与弹窗无残留
- [未确认] **删除绑定演员与 Undo**：删除绑定有聚光灯/点光源的演员后灯光正常解绑可见且不报错，按 Ctrl+Z 撤销后演员与灯光绑定均恢复
- [未确认] **保存失败与损坏工程恢复**：加载损坏 `.director` 文件时弹出明确错误提示且当前工程不受影响；目标只读/占用导致保存失败后不丢脏标记，解除后可正常重新保存
- [未确认] **连续开关与异常退出恢复**：播放中、拖动时间线中、工具操作中关闭 Director 或退出存档，原始世界方块与自然积雪完好，玩家移动/视角/输入控制完全恢复
- [未确认] **原生/GPU 资源长期稳定性**：多次开关景深与取消视频导出后，无显存持续泄漏或 FFmpeg 残留子进程

---

## 8. 阶段收口结论

- Phase 2.11-E.1 审查与 5 项已确认问题（1 P0 / 3 P1 / 1 P2）修复、行为测试与全量构建均已完成。
- **用户真机验收 24/24 全部通过，阶段状态更新为 PASS / FROZEN**，Gizmo 失焦事务回滚及再次拖动观察项正式关闭；已进入 Phase 2.11-E.2（视频导出与音频专项收口）。删除演员后灯光解绑与 Undo 恢复保留至最终综合验收，显存量化转入 Phase 2.11-E.3。
