# Phase 1.4 — 命令系统与 Undo / Redo 专项

## 1. 修改前 HEAD

审查基线（任务书）：`caa6ef505152510fef09ba5d4e59bf9664b7ca1b`

工作区实际起始 HEAD：`5fec4bac82240c5e8e6e5dab155e5f8be9cb90b3`  
（其上已有演员面板交互提交，非本轮命令专项范围。）

前置报告：`docs/reviews/phase-1.3.1-persistence-final-closure.md`

本轮先审计真实调用链，再修复已确认问题；未重写命令框架、未引入第三方 Undo 库、未进入 Phase 1.5。

## 2. 命令系统真实结构

```
UI / Gizmo / 属性面板 / Camera Graph
        │
        ▼
TimelineCommandBridge.execute(command)
        │
        ▼
TimelineCommandHistory.executeCommand
        │
        ├── TimelineCommand.executeResult()
        │     └── BaseTimelineCommand：模板方法 + compensate*
        │
        └── APPLIED && canUndo → push undoStack；clear redoStack
```

| 组件 | 路径 | 职责 |
|------|------|------|
| `TimelineCommand` | `ui/timeline/commands/TimelineCommand.java` | 接口；`Result{APPLIED,NO_CHANGE,REJECTED}` |
| `BaseTimelineCommand` | 同包 | execute/undo 模板；失败补偿 `compensateExecute/Undo`；成功后 `markDirty` |
| `TimelineCommandHistory` | 同包 | undo/redo 栈；`timeline_reset` 清空；容量限制 |
| `TimelineCommandBridge` | 同包 | 全局绑定的执行入口 |
| `StateChangeCommand` | 同包 | Before/After Runnable 手势提交 |
| EditSession 族 | `ui/actor/**`、`TimelineClipEditSession` | 拖动捕获 Before，结束时提交一条命令 |

容器命令另有 `core/container/commands/*`（独立栈，本轮抽查未改架构）。

## 3. 命令与调用者清单（摘要）

| 域 | 代表类 | Execute | Undo | 历史 | Dirty | 保存 |
|----|--------|---------|------|------|-------|------|
| Timeline 轨/片 | `AddTrack`/`DeleteTrack`/`MoveClip`/`ResizeClip`/… | ✓ | ✓ | History | markDirty | 节流 autosave |
| 关键帧批量 | `BatchMoveKeyframeTimes`/`BatchDeleteSelection` | ✓ | ✓ + 子命令回滚 | 单条 | ✓ | 同上 |
| Camera Graph | `CameraPathEditController` → `StateChangeCommand` | 拖动结束提交 | ✓ | ✓ | ✓ | 同上 |
| Actor 属性 | `ActorProjectEditing`/`Appearance` + `StateChangeCommand` | ✓ | ✓ | ✓ | ✓ | scheduleSave |
| Actor 结构 | `DeleteActor`/`Placement` | ✓ | ✓ | ✓ | ✓ | saveImmediately |
| Gizmo | `ActorTransformEditSession` | 草稿预览，commit 一条 | ✓ | ✓ | ✓ | schedule/immediate 按操作 |
| 绕过命令 | 少量 UI 直接改模型（运行时选择、viewport） | — | 不进历史 | — | 视入口 | 不强制 |

完整类文件位于 `src/main/java/com/director/ui/timeline/commands/`（约 60+ 命令实现）。

## 4. Undo / Redo 状态转换

| 事件 | 行为 | 证据 |
|------|------|------|
| Execute APPLIED | clear redo；可撤销则 push undo | `executeCommand` |
| Execute NO_CHANGE/REJECTED | 不改栈 | 同上 + `TimelineCommandResultTest` |
| Execute 抛异常 | 不 clear redo、不入栈；Base 先 compensate | 既有补偿测试 |
| Undo APPLIED | pop undo → push redo | `undo()` |
| Undo REJECTED | **保留** undo 栈顶 | 本轮加强日志 + 测试 |
| Undo 抛异常 | 尚未 `removeLast`，命令保留 | 既有 `assertThrows` 契约 |
| Redo 对称 | 同上 | `redo()` |
| `timeline_reset` | clear 双栈 | `setModel` 监听器 |
| 新有效编辑 | clear redo | 标准 |

## 5. 已确认问题及优先级

| ID | 优先级 | 证据 | 状态 |
|----|--------|------|------|
| DIR-011-R01 确认弹窗未绑工程身份 | P2→本轮 P1 收尾 | `ProjectCommandsImpl` 旧回调可在 reload 后仍 `performSave` | **FIXED** |
| DIR-011-R03 自动化关键帧跳过未计入有损 | P2 | `kdto==null/type==null/default/catch` 曾不触发保护 | **FIXED** |
| DIR-012-02 Undo REJECTED 可观测性 | P1 | 失败仅 return false | **FIXED**（日志 + 回归） |
| Track UUID | P2 | `DeleteTrackCommand` 持对象引用；reset 清历史 | **无需新增** |
| 跨文件部分保存 | P2 | Timeline 成功后 Actor 可能失败 | **延后 1.6** |
| `ActorDeletionService` 忽略 flush 失败 | P2 | `saveImmediately()` 返回值未检查 | **FIXED**（告警日志） |
| Vec3d gizmo 快照 | — | Minecraft `Vec3d` 不可变；Camera KF 已 `new Vector3f(copy)` | **现有正确** |

## 6. 问题证据（调用链）

1. **恢复确认身份**  
   `saveProject` → 弹窗 → `saveAfterRecoveredOverwriteConfirmed` 旧实现在 `!isRecoveredPartialLoad` 时仍 `performSave()`。  
   现改为：`PendingRecoveredSave(projectRevision, recoveredFile)`；不匹配则直接取消，**禁止**回退普通保存。

2. **自动化关键帧有损**  
   `restoreDTO` 循环内 null/缺 type/未知 type/`catch` 现置 `skippedAutomationKeyframes` → `preserveOriginal` → 恢复写保护。

3. **历史失败**  
   `undo()/redo()` 仅在 `APPLIED` 后 `removeLast`；抛异常或 REJECTED 均保留命令。

## 7. 实际修改文件

| 文件 | 变更 |
|------|------|
| `ProjectCommandsImpl.java` | 确认请求绑定 revision+Path；取消/失效不保存 |
| `DialogManager.java` | 取消/Esc 回调；确认与取消分流 |
| `TimelineModelPersistence.java` | 自动化关键帧有损计数 |
| `TimelineCommandHistory.java` | REJECTED undo/redo 明确保留并打日志 |
| `ActorDeletionService.java` | flush 失败告警 |
| `ProjectCommandsRecoveredSaveTest.java` | 新增 |
| `TimelineCommandHistorySafetyTest.java` | 新增 |
| `TimelinePersistenceSafetyTest.java` | 未知关键帧类型 → 恢复保护 |

## 8. 修改前后行为差异

| 场景 | 修改前 | 修改后 |
|------|--------|--------|
| 恢复确认后工程已切换 | 可能普通保存 | 失效，不保存 |
| 用户取消确认 | 仅关窗 | 清除 pending |
| 未知自动化关键帧类型 | 可能视为完整加载 | 进入部分恢复保护 |
| Undo 返回 REJECTED | 静默 false | 警告日志 + 测确保留栈 |

## 9. Track UUID 结论

**本轮不引入 Track UUID。**

依据：

- `DeleteTrackCommand` / `MoveTrackCommand` 持有 `TimelineTrack` 实例。
- 工程 `reload`/`reset` 触发 `timeline_reset` 清空历史，过期命令不会跨工程复用。
- Clip/Keyframe 通过对象包含关系与 UUID（关键帧级）定位。
- 无证据表明需要跨重建持久化定位「同名新轨道」。

若 Phase 1.4 之后出现延迟跨会话轨道引用需求，再单独立项。

## 10. 测试清单及真实断言

| 测试 | 断言 |
|------|------|
| `ProjectCommandsRecoveredSaveTest` | 取消保持保护；确认成功解除；身份变化后确认 no-op；不回退普通 save |
| `TimelineCommandHistorySafetyTest` | 往返；新命令清 redo；execute 失败保留 redo；undo/redo 抛错或 REJECTED 留栈；NO_CHANGE 不入栈；reset 清历史 |
| `TimelinePersistenceSafetyTest.unknownAutomation…` | 未知类型 → recovered + 拒写 |
| 既有 `TimelineCommandResultTest` / `*Compensation*` / Actor EditSession 测试 | 全量通过 |

## 11. 构建结果

```text
.\gradlew.bat test build
BUILD SUCCESSFUL in 34s
9 actionable tasks: 7 executed, 2 up-to-date
```

未做 Minecraft 真机测试，**不宣称真机通过**。

## 12. 剩余问题

| 项 | 优先级 | 去向 |
|----|--------|------|
| 跨文件部分成功协调 | P2 | Phase 1.6 |
| Disconnect 统一 flush | P2 | Phase 1.6 |
| 部分 UI 仍可能绕过命令改模型 | P3 | 按入口审计继续登记 |
| Undo 抛异常时 UI 体验 | P3 | 产品层 catch；栈已安全 |
| 连续拖动合并覆盖面 | P2 | 主要入口已有 EditSession；真机抽查 |

## 13. Minecraft 人工测试清单

1. 部分恢复工程：Save → 取消；再 Save → 确认；中途 Reload 后旧弹窗确认应无效。  
2. 拖动多关键帧一次松开 → 一步 Undo 全部恢复。  
3. Camera Graph 拖动控制点 → 一步 Undo；与 Timeline 同一关键帧对象。  
4. 删除 Actor → Undo → 轨道与引用恢复；磁盘 Actor 库一致。  
5. 播放中尝试编辑：应拒绝且不污染历史。  
6. 锁定轨道上的删除/移动：跳过或拒绝，历史正确。

## 14. Phase 1.6 待处理事项

- 工程级保存结果协调（Timeline 成功 ≠ 工程成功）  
- 退出世界 / disconnect flush 契约  
- 工程 Dirty 跨模块语义  
- 不引入数据库或两阶段提交框架于本阶段之前的临时方案评估  

## 15. 本轮结束

Phase 1.4 完成。**停止修改**，等待独立验收，**不**自动进入 Phase 1.5。
