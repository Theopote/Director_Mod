# Phase 2.5 — 时间轴编辑、命令与撤销重做

## 1. 审查基线

| 项 | 值 |
|----|----|
| 任务书审查基线 | `0e7d89bc2f754865a70e2a45255148495f972ff2` |
| 工作区完成时 HEAD | `e2a40e62c885b2862401a66e747ae5dddf3df2f8`（音频属性撤销支持提交；本轮逻辑为未提交工作区变更） |
| 前置 | Phase 2.4 有条件通过；DIR-019-R01…R04 / 时长协调 / 债务边沿纳入 DIR-020-00 |
| 本轮范围 | DIR-020-00 … DIR-020-14 |
| 明确禁止 | 重写 TimelineModel / 平行时间轴 / 第二套 CommandHistory / 大规模 UI / 进入 Phase 2.6 |

先审计生产代码，再做最小必要修改。完成后停止，**不**进入 Phase 2.6。

灯光 UI 重构与 `AudioClipKeyframePropertyAdapter` 工作区改动不纳入本轮专项验收说明（后者为并行提交痕迹）。

## 2. 任务结论总表

| ID | 主题 | 结论 | 代码修改 |
|----|------|------|----------|
| DIR-020-00 | 2.4 遗留 | **已收口（核心）** | setDuration 协调、playbackStateRevision、BbModel prior 事务、循环消费者验证 |
| DIR-020-01 | 编辑能力矩阵 | **审查完成** | 见第 3 节 |
| DIR-020-02 | 命令契约 | **审查通过（既有+加固）** | History 既有；BaseTimelineCommand 成功后 reconcile |
| DIR-020-03 | 拖拽事务 | **审查完成** | Begin→Preview→StateChangeCommit 既有 |
| DIR-020-04 | 移动裁剪 | **审查通过（既有）** | Track reconcile + 命令后 reconcile |
| DIR-020-05 | 分割 | **审查通过（既有门禁）** | 容器/演员禁用；测试覆盖 Undo |
| DIR-020-06 | 复制粘贴 | **审查通过（既有）** | TimelineClipCopies 深拷贝 Visibility |
| DIR-020-07 | 关键帧替换撤销 | **已修复** | `AddVisibilityKeyframeCommand` |
| DIR-020-08 | 多选批处理 | **审查通过（既有）** | Batch* 命令族 |
| DIR-020-09 | 删除完整性 | **部分通过** | 删除走命令+时长协调；Selection 清理依赖既有路径 |
| DIR-020-10 | 权限约束 | **审查完成** | History 拒绝导出中编辑；轨道锁定在具体命令 |
| DIR-020-11 | 编辑后同步 | **已改善** | 成功命令后 reconcilePlaybackBounds |
| DIR-020-12 | 自动化测试 | **已补充** | 见第 12 节 |
| DIR-020-13 | 范围 | **遵守** | — |
| DIR-020-14 | 构建与报告 | **本报告** | `.\gradlew.bat test build` → BUILD SUCCESSFUL（约 48s） |

## 3. 编辑能力矩阵（DIR-020-01）

| 操作 | 入口 | 模型方法 | 命令 | Undo | 持久化/缓存 |
|------|------|----------|------|------|-------------|
| Track 增删排序 | 菜单/命令 | addTrack/removeTrack/insertTrack | AddTrack/DeleteTrack/MoveTrack | 是 | markDirty + duration |
| Clip 增删 | 拖入/菜单 | track.add/removeClip | InsertClip/BatchDelete… | 是 | reconcile via Track |
| Clip 移动/裁剪 | DragHandler | setStart/End / restoreStateFrom | StateChangeCommand / MoveClip / ResizeClip | 松手一条 | 预览无磁盘；提交 markDirty |
| Clip 分割 | 菜单 | SplitClipCommand | SplitClipCommand | 是 | 容器/演员 **禁用** |
| Clip 复制 | 菜单 | TimelineClipCopies.copy | DuplicateClipCommand | 是 | 新 UUID；Visibility 深拷贝 |
| Automation KF | 面板/快捷键 | add/removeAutomationKeyframe | Add/Remove/Move/Batch* | 是 | List sort by time |
| Clip KF | 时间线 | addKeyframe | AddClipKeyframeCommand 等 | 是 | 同时间多 UUID |
| Visibility KF | **本轮命令** | addVisibilityKeyframe（同时间替换） | **AddVisibilityKeyframeCommand** | **恢复旧键** | TreeSet time 槽 |
| Path Clip | 相机 UI | path clips | Add/Move/Resize/DeletePathClip | 是 | |
| 灯光 Clip/KF | 灯光面板 | LightTimelineClip | StateChange / Light 命令 | 手势一条 | 拖拽事务既有 |
| Voxel | Voxel 编辑 | VoxelClip | EditVoxel / Split 门禁 | 是 | |
| 音频事件 | 音频轨 | AudioTrack.addEvent | 自动化 KF 路径 | 是 | |
| 演员片段 | 演员编辑 | EntityClip 树 | 专用编辑服务 | 部分 | 复杂；未重写 |

N/A（本阶段不新增）：通用多对象「智能粘贴到任意轨道类型」框架、全类型统一 Split。

## 4. 命令执行契约（DIR-020-02）

`TimelineCommandHistory.executeCommand`：

1. 导出中 → REJECTED  
2. 重入 mutatingHistory → REJECTED  
3. 跨工程 acceptsCommandModel → REJECTED  
4. 仅 `APPLIED` 入 Undo 栈并清 Redo  
5. Undo/Redo 失败保留栈（既有 Safety 测试）  
6. 工程切换 timeline_reset / project_restored 清历史  

**未**新建第二套 History。

## 5. 拖拽事务状态图（DIR-020-03）

```
Begin: snapshot gestureState (TimelineDragHandles)
  → Preview: mutate live clip / keyframe（无命令）
  → Commit: StateChangeCommand(before=restore snapshot, after=apply final)
  → Cancel: restoreStateFrom(gestureState)，无历史
```

证据：`TimelineClipDragHandler`、`TimelineKeyframeDragHandler`、灯光 resize 使用 `StateChangeCommand`。  
要求核对项：无变化不提交、工程切换取消——依赖既有 InteractionHandler；本轮未重写拖拽。

## 6. DIR-020-00 遗留收口

### A. 动态时长协调

- `setDuration` → `markDurationDirtyAndReconcile()`（手动缩短会 Seek 播放头并 bump revision）。
- `getDuration` 仍纯。
- `TimelineTrack` 增删/时间变更 → `markDurationDirtyAndReconcile`。
- `BaseTimelineCommand.notifyModelChanged` 在成功后 `reconcilePlaybackBounds()`。
- Fade 参数变更 → `notifyParentTrackTimeChanged()`。
- **不**在每次普通 `markDirty` 全量扫描：仅 dirty 标记；reconcile 时若 dirty 才重算缓存。

### B. 播放时间债务

- `TimelineModel.playbackStateRevision`：`setPlaying` 边沿与 scrub 强制停播时递增。
- `PlaybackOrchestrator.tick`：revision 变化即 `clearPlaybackDebt()`，覆盖两次 Tick 间 pause→resume。

### C. BbModel 纹理事务

- `extractTextures`：`claimed` 集合保证 **每路径只快照一次导入前状态**；同批 sanitize 碰撞不把第一次写入当 prior。
- `BbModelImportResult.texturePriorBytes` 传入编辑层。
- Undo / 命令失败：`rollbackTextureWrites(paths, importPriors)`，不再盲目 `delete` 覆盖文件。
- `restoreTextures(textures, importPriors)`：以导入前所有权为回滚基线。

### D. 循环事件消费者

- 音频：`sampleWindow(from,to,includeStart)` 在 `from==to` 且 `includeStart` 时 lowerBound..upperBound 可包含精确时刻事件（单测验证不抛错）。
- 演员：`collectPlayback` 在 `loopStart` 时保留 In 点语义；Orchestrator 零长度窗口测试保留。

## 7. 已确认缺陷与修复

| 缺陷 | 修复 |
|------|------|
| setDuration 不协调播放头 | reconcile |
| 两次 Tick 间 pause/resume 丢债务清理 | playbackStateRevision |
| sanitize 碰撞错误备份本批写入 | claimed 一次快照 |
| 纹理 prior 未进入编辑事务 | texturePriorBytes + rollback |
| Visibility 同时间替换 Undo 丢旧值 | AddVisibilityKeyframeCommand |
| 成功命令后可能不协调时长边界 | BaseTimelineCommand reconcile |
| Fade 改有效尾不通知轨道 | notifyParentTrackTimeChanged |

## 8. 尚未确认 / 遗留风险

| 风险 | 说明 | 建议 |
|------|------|------|
| Selection 在所有删除路径上的清理 | 依赖菜单/BatchDelete；未穷尽所有入口 | Phase 2.6 协调或 UI 专项 |
| 拖拽中途工程切换 | 既有 cancel 路径需真机点验 | 人工清单 |
| 属性面板仍可能直接 `addVisibilityKeyframe` 绕过命令 | 目前无 UI 引用；若后续接线须走命令 | 接线时强制 |
| 音频零长度窗口在真机触发次数 | 单测无 Minecraft SoundManager | 真机听 In 点 |
| Time 插值 UI 命名 | 2.4 已记录；UI 改名属 Phase 8 | 不改引擎 |

## 9. 修改文件清单

| 文件 | 原因 |
|------|------|
| `TimelineModel.java` | setDuration reconcile；playbackStateRevision |
| `PlaybackOrchestrator.java` | revision 债务清理 |
| `BbModelImportResult.java` / `BbModelImporter.java` | prior 传递与 claimed 快照 |
| `BbModelAssetEditing.java` | 事务回滚用 import priors |
| `TimelineClip.java` | fade 通知轨道 |
| `BaseTimelineCommand.java` | 成功后 reconcile |
| `AddVisibilityKeyframeCommand.java` | 同时间替换可撤销 |
| 测试若干 | 见第 12 节 |
| 本报告 | DIR-020-14 |

## 10. 修改前后行为差异

| 场景 | 修改前 | 修改后 |
|------|--------|--------|
| 手动时长 60→20，播放头 50 | 可能仍停在 50 | 协调至 20 并 Seek |
| Tick 间 pause/resume | 可能不清债务 | revision 变化清债务 |
| 同名 sanitize 双纹理后失败 | 可能留下第一次写入 | 回滚到「导入前不存在」 |
| 导入 Undo | 可能删掉覆盖前的文件 | 恢复 prior / 删新建 |
| Visibility 同时间改值后 Undo | 可能只剩空/错值 | 恢复被替换的旧关键帧 |

## 11. 生产调用链（摘要）

```
UI 手势 / 菜单
  → TimelineCommandBridge.execute / History.executeCommand
    → Command.doExecute
    → BaseTimelineCommand.notifyModelChanged
      → markDirty + reconcilePlaybackBounds

片段拖拽
  → DragHandler preview
  → StateChangeCommand(commit)

播放
  → setPlaying → playbackStateRevision++
  → Orchestrator.tick → debt clear on revision / onPlay|onPause
  → advanceTime → PlaybackWindow → Audio/Actor consumers
```

## 12. 自动化测试（DIR-020-12）

| 测试 | 断言 |
|------|------|
| `setDurationReconcilesPlayheadWhenEffectiveLengthShrinks` | 手动缩短 Seek |
| `getDurationDoesNotSilentlyMutatePlayhead` | getter 纯 |
| `pauseResumeBetweenTicksClearsDebtViaPlaybackStateRevision` | 跨 Tick 债务 |
| `exactLoopLandingProducesZeroLengthLoopStartWindow` | In 零长度窗口 |
| `zeroLengthIncludeStartWindowIsAcceptedByAudioSampler` | 音频消费者接受 |
| `sanitizeCollisionDoesNotTreatFirstWriteAsPrior` | 碰撞回滚删除新建 |
| `replaceSameTimeVisibilityUndoesToPreviousValue` | Undo/Redo 旧值 |
| `identicalReplaceIsNoOp` | 无历史污染 |
| `splitCreatesDistinctClipIdentityAndRestoresOnUndo` | 分割 Undo/Redo |
| `duplicateIsolatesVisibilityKeyframes` | 可变数据隔离 |
| 既有 `TimelineCommandHistorySafetyTest` | 失败不污染 / 重入等 |

不适用：完整灯光拖拽工程切换真机（人工）；全量多选中途失败矩阵（既有 Batch 补偿测试部分覆盖）。

## 13. 实际构建结果

```
.\gradlew.bat test build
BUILD SUCCESSFUL in 48s
```

不能仅凭构建成功宣称全部业务逻辑正确；本轮未做 Minecraft 真机验证。

## 14. Minecraft 人工测试清单

1. 工程时长手动从长改短，播放头与 In/Out 立即合法，音频 Seek 正常。  
2. 播放中快速暂停再恢复（同帧卡顿），时间无异常跳跃。  
3. 循环 In 点放音频事件，整周期回到 In 只触发一次。  
4. 导入 BbModel 覆盖已有贴图后 Undo → 原贴图恢复。  
5. 故意构造 sanitize 冲突双贴图，导入失败后目录干净。  
6. Visibility 同时间改透明度 → Undo 回旧值 → Redo 回新值。  
7. 分割普通片段 → Undo 恢复单片段；容器片段 Split 不可用。  
8. 复制片段后改 Visibility，不影响原片段。  
9. 拖拽片段松手一条 Undo；Esc 取消无历史。  
10. 导出过程中编辑被拒绝。

## 15. 下一阶段遗留

- Phase 2.6：多轨道协调与执行顺序。  
- Selection / Inspector 在所有删除路径上的统一清理审计。  
- Time 插值 UI 命名对齐实际算法（Phase 8）。  
- 相机 Path `onEnter` 与纯采样分离（2.7）。  

---

**Phase 2.5 完成，停止并等待独立验收。**
