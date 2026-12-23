# Phase 2.7.4.2-C.3 — 工程保存工作流与归档一致性专项交付报告

- **阶段编号**：`Phase 2.7.4.2-C.3`（Project Save Workflow & Archive Consistency）
- **开发基线**：`fc6106010597b079c20ff0b9b308efe563e911e8`（Phase 2.7.4.2-C.2-Final）
- **仓库**：`https://github.com/Theopote/Director_Mod`
- **构建结论**：`.\gradlew.bat test build --rerun-tasks` → **BUILD SUCCESSFUL in 3m 6s**（`504` suites / `3,135` tests：`3,132` passed / `0` failed / `0` errors / `3` skipped FFmpeg）

---

## 1. 专项范围与核心目标

本专项聚焦 Director 作为独立视频创作工具时的**工程文件管理体验与持久化一致性**，重点解决以下核心问题：

1. **工作区自动保存与 `.director` 归档 Dirty 状态解耦（C3-01）**：引入单调递增的持久化内容修订快照 `ProjectEditStamp(timelineEditRevision, containerManagerRevision, containerAutoSaveSeq)`，将「内存编辑状态」、「世界工作区落盘状态（`timeline_model.json` + `containers.dat`）」与「独立 `.director` 归档同步状态」三域彻底分离。
2. **`Ctrl+S` 与另存为语义收口（C3-02 / C3-03）**：按域独立记录已保存修订号；保存期间若发生新编辑，旧保存完成绝不抹掉新 dirty；部分域失败时明确区分并保留失败域 dirty。
3. **新建工程与打开工程工作流补齐（C3-04 / C3-05）**：已绑定且存在未同步归档修改的工程在「新建工程」与「打开工程」时均提供完整的「保存并继续 / 不保存 / 取消」闭环；默认空白工程新建不弹出无意义保存提示。
4. **跨维度归档绑定策略明确（C3-06）**：Format v2 `.director` 归档明确按 `(worldIdentity, dimensionKey, sessionToken)` 绑定；跨维度切换立即解绑，避免跨维度误覆盖或返回原维度后静默恢复过期绑定。
5. **O(1) 非空工程判定（C3-07）**：覆盖时长、帧率、时间单位、入/出点、循环、倍速、灯光组、标记、点光源、轨道与容器，零全量序列化开销。
6. **C.2-Final 遗留事务边界收尾（C3-09）**：消除 `writeResetCommitProof()` 失败时 `IN_PROGRESS` 与 `COMMITTED_PENDING_RESTORE` 的状态分裂；为 `ACTIVE_RESET_BATCH_ID` `ThreadLocal` 增加 `finally` 兜底清理；移除不安全的 1 参数 `clearResetCommitProof(Path)` 旧重载。
7. **轻量级标题提示与最小 i18n（C3-10 / C3-12）**：在既有 `MenuBarPanel` 右侧空间充足时紧凑显示当前工程名与 `*` 未保存标记，不新增复杂面板；本轮新增对话框/提示文案接入 `zh_cn.json` / `en_us.json`。

---

## 2. 冻结与保护范围核验

| 冻结/受保护模块 | 本轮是否修改 | 说明 |
|---|---|---|
| B.3 核心渲染管线 / Sodium & Iris 兼容 | 否 | 零改动 |
| 容器建造/拆除视觉算法与虚实交接 | 否 | 零改动 |
| BlockEntity 正常捕获与恢复（8/8 验收基线） | 否 | 零改动 |
| C.2 持久化恢复日志与区块 IO 屏障 | 否 | 仅对 C.2-Final 遗留的 3 项重置提交证明/ThreadLocal 边界进行收尾（C3-09） |
| 音频生成、相机插值、视频导出、世界定位 UX.1 | 否 | 零改动 |
| Timeline Schema v2 / Archive Format v2 / 紧凑序列化 | 否 | 格式零变更，完全向后兼容 |
| C.0.1 工程文件覆盖保护（`protectedTargetPath` / `ChainedSaveOperation`） | 保留并回归验证 | 原保护逻辑完整保留并通过 `C3-T20` 及既有 `Phase2742C01ProjectFileSafetyTest` |
| B / B-R1 容器自动保存跨存档隔离 | 仅新增只读 getter `getAutoSaveRequestSeq()` | 不改变任何自动保存/写锁/防串档语义 |

---

## 3. 审计发现与定点修复矩阵（C3-01 ~ C3-12）

| 编号 | 级别 | 审计发现 | 修复实现 | 状态 |
|---|---|---|---|---|
| **C3-01** | P1 | `ProjectCommandsImpl` 仅依赖 `timelinePanel.isDirty()` 与 `ContainerPersistence.isPendingAutoSave()`，世界工作区自动保存后会清空两者，导致 `.director` 归档过时却不再提示保存；且保存期间的新编辑会被无条件 `clearDirty()` 抹掉 | 在 `TimelineModel` 新增 `editRevision`、`ContainerManager` 新增 `mutationRevision`、`ContainerPersistence` 暴露只读 `getAutoSaveRequestSeq()`；`ProjectCommandsImpl` 引入 `ProjectEditStamp` 与 `ActiveProjectArchive.savedArchiveStamp`，`AutoSaveManager` / `TimelinePanel` 新增 `clearDirtyIfRevisionMatches(long)` | 已修复 |
| **C3-02** | P1 | `performSave()` 未按修订号分域更新，部分失败提示笼统且在 `timelineOk=false` 时直接跳过归档同步或无差别清 dirty | `performSave()` 在保存前捕获 `beforeSave` 快照，按域独立落盘并仅在各域成功时更新对应已保存状态；明确区分全部成功 / 归档成功但工作区失败 / 工作区成功但归档失败 / 全部失败 | 已修复 |
| **C3-03** | P1 | `handleSaveProjectAsSelection()` 未捕获 `beforeSave` 修订号，且在保存期间发生编辑时仍可能被 `clearDirty()` 清除 | 捕获 `beforeSave`，仅在 `DirectorProjectArchive.saveArchive` 成功时以 `beforeSave` 绑定新归档；失败/取消时保持原归档绑定与 dirty 不变 | 已修复 |
| **C3-04** | P1 | `newProject()` 仅检查未归档工作区，对「已绑定 `.director` 且存在未保存修改」的工程直接退化为无保存选项的普通重置弹窗；默认空白工程仍弹出无意义确认 | `newProject()` 区分四态：未归档非空（另存为并新建）、已绑定且 dirty（保存并新建 / 不保存 / 取消）、默认空白无脏（直接重置无多余提示）、已绑定且干净（普通重置确认） | 已修复 |
| **C3-05** | P1 | `handleOpenProjectSelection()` 的 `dirty` 未纳入 `isArchiveDirty()`，导致工作区自动保存后打开新工程跳过保存提示 | `dirty = timelineDirty \|\| containerDirty \|\| archiveDirty`；确认「保存并继续」时通过 `saveWorkspaceBeforeSwitch()` 统一校验三域，任一失败即中止切换；新 `.director` 加载成功后以当前快照绑定为 clean | 已修复 |
| **C3-06** | P1 | 跨维度移动后 `ActiveProjectArchive` 仅临时不匹配但未清理，返回原维度时会静默复活旧绑定 | 明确 `.director` Format v2 按维度绑定；在 `DirectorClient.observeClientDimension()` 调用 `ProjectCommandsImpl.onDimensionChanged()`，并在 `resolveActiveArchive()` 检测到可靠上下文不匹配时主动清理 `activeProjectArchive` | 已修复 |
| **C3-07** | P2 | `hasUnsavedArchiveWorkspace()` 仅检查轨道/标记/点光源/容器数量，仅修改时长、帧率、入出点、循环、倍速或灯光组的工程被误判为空 | 新增 O(1) 的 `ProjectCommandsImpl.hasMeaningfulProjectContent(TimelineModel)`，覆盖全部持久化全局参数与内容，默认空白工程返回 `false` | 已修复 |
| **C3-08** | P1 | 部分域失败后缺乏独立脏状态保留与重试闭环验证 | 保留失败域 dirty 与 `PersistenceSaveStatus` 可观测状态，阻塞破坏性 continuation，解除故障后重试可完整恢复 | 已修复 |
| **C3-09** | P1 | C.2-Final 遗留 3 项边界：(a) `writeResetCommitProof()` 返回 `false` 时 `WorldRestoreJournal` 晋升为 `COMMITTED_PENDING_RESTORE` 却遗留 `IN_PROGRESS` `pending_switch.json`；(b) `ACTIVE_RESET_BATCH_ID` 缺少 `finally` 释放；(c) 存在无 `batchId` 校验的 1 参数 `clearResetCommitProof(Path)` | (a) `WorldRestoreJournal.save(..., COMMITTED_PENDING_RESTORE)` 成功后统一按 `restoreBatchId` 清理 `pending_switch.json`，双失败时标记 `DEGRADED`；(b) `TimelinePanel.resetWorkspace()` 增加 `finally { ProjectLoadTransaction.clearActiveResetBatchThreadLocal(); }`；(c) 删除 1 参数旧重载并拒绝空 `expectedRestoreBatchId` | 已修复 |
| **C3-10** | P2 | 缺少轻量级当前工程名与未保存状态显示 | 在 `MenuBarPanel.renderRightSideControls()` 右侧空间充足时紧凑显示 `<文件名> *` / `<文件名>` / `未归档工作区 *`，零新增面板 | 已实现 |
| **C3-12** | P2 | 新增新建工程对话框文案存在硬编码中文 | 在 `zh_cn.json` 与 `en_us.json` 新增 `gui.director.project.*` 5 组词条，接入 `DialogManager` 与 `MenuBarPanel` | 已实现 |

---

## 4. 三域持久化与状态机设计

```
[内存编辑域] ProjectEditStamp(timelineEditRevision, containerManagerRevision, containerAutoSaveSeq)
   ├── 仅在持久化内容/参数变更时递增（轨道、片段、关键帧、时长、帧率、入出点、灯光、容器增删改重命名等）
   └── 纯浏览操作（play / pause / seek / scrub / zoom / scroll / selection）绝不递增

[世界工作区域] timeline_model.json + containers.dat
   ├── AutoSaveManager.flushNow() 捕获 revisionBeforeSave -> 仅在保存成功且版本未前进时清 workspace dirty
   └── 自动保存成功绝不修改 ActiveProjectArchive.savedArchiveStamp

[独立归档域] *.director (Archive Format v2)
   ├── 加载或保存成功时记录 savedArchiveStamp = beforeSave
   ├── isArchiveDirty() := boundArchive != null && !currentStamp.equals(savedArchiveStamp)
   └── 跨维度 / 跨世界 / 新建 / 加载独立 JSON 时显式 clearActiveProjectArchive()
```

---

## 5. 跨维度归档绑定策略说明（C3-06）

- **结论**：Director 的 `.director` 归档（Format v2）是**世界 + 维度强绑定快照**（`manifest.json` 显式写入 `dimensionKey`，`DirectorProjectArchive.loadArchive` 强校验 `matchesWorldAndDimension`，因为容器存储该维度内的真实 Minecraft 方块坐标）。
- **行为约束**：
  1. 在主世界绑定 `OW.director` 后传送至下界，`DirectorClient.observeClientDimension()` 主动触发 `ProjectCommandsImpl.onDimensionChanged()` 解除绑定；`resolveActiveArchive()` 也会在可靠绑定不匹配时主动清理。
  2. 在下界执行 `Ctrl+S` 绝不会静默覆盖主世界的 `OW.director`，而是按未归档工作区走另存为流程。
  3. 返回主世界后**不会**静默复活此前已解绑的 `OW.director`，避免跨维度操作期间产生误覆盖。

---

## 6. 变更文件清单

### 生产代码（10 个 Java 文件 + 2 个语言文件）

1. [TimelineModel.java](file:///d:/development/DC/director/src/main/java/com/director/timeline/model/TimelineModel.java)（+16 / -1）：新增 `DEFAULT_DURATION`、`editRevision`、`getEditRevision()`、`bumpEditRevision()`。
2. [AutoSaveManager.java](file:///d:/development/DC/director/src/main/java/com/director/ui/timeline/state/AutoSaveManager.java)（+14 / -1）：新增 `clearDirtyIfRevisionMatches(long)`，并在 `flushNow()` 保存前后校验 `editRevision` 防止并发编辑被抹掉。
3. [ContainerManager.java](file:///d:/development/DC/director/src/main/java/com/director/core/container/ContainerManager.java)（+14 / -0）：新增 `mutationRevision` 与 `recordPersistentMutation()`（接入 `fireContainerAdded/Removed/Moved/Renamed`）。
4. [ContainerPersistence.java](file:///d:/development/DC/director/src/main/java/com/director/core/container/persistence/ContainerPersistence.java)（+5 / -0）：只读暴露 `getAutoSaveRequestSeq()`。
5. [ProjectCommandsImpl.java](file:///d:/development/DC/director/src/main/java/com/director/ui/commands/impl/ProjectCommandsImpl.java)（+233 / -82）：实现 `ProjectEditStamp`、独立 `isArchiveDirty()`、`hasMeaningfulProjectContent()`、四态 `newProject()`、归档感知 `handleOpenProjectSelection()`、分域修订 `performSave()` / `handleSaveProjectAsSelection()`、跨维度解绑 `onDimensionChanged()`。
6. [DialogManager.java](file:///d:/development/DC/director/src/main/java/com/director/ui/dialogs/DialogManager.java)（+38 / -7）：新建工程弹窗支持 `boundDirtyWarning`（「保存并新建」/「不保存」/「取消」）及测试辅助方法，接入 i18n。
7. [MenuBarPanel.java](file:///d:/development/DC/director/src/main/java/com/director/ui/panels/MenuBarPanel.java)（+36 / -1）：在右侧控制区紧凑渲染当前工程标题及 `*` 未保存标记。
8. [TimelinePanel.java](file:///d:/development/DC/director/src/main/java/com/director/ui/panels/TimelinePanel.java)（+26 / -5）：`markDataChanged()` 递增 `editRevision`、新增 `clearDirtyIfRevisionMatches()`；`resetWorkspace()` 补齐 `finally` ThreadLocal 清理与 `proofWritten=false` 状态一致性收尾。
9. [ProjectLoadTransaction.java](file:///d:/development/DC/director/src/main/java/com/director/persistence/ProjectLoadTransaction.java)（+24 / -17）：新增 `clearActiveResetBatchThreadLocal()`，移除无 `batchId` 校验的 1 参数 `clearResetCommitProof(Path)` 重载，拒绝空 `expectedRestoreBatchId`。
10. [DirectorClient.java](file:///d:/development/DC/director/src/main/java/com/director/client/DirectorClient.java)（+2 / -0）：`observeClientDimension()` 维度切换时调用 `ProjectCommandsImpl.onDimensionChanged()`。
11. [zh_cn.json](file:///d:/development/DC/director/src/main/resources/assets/director/lang/zh_cn.json) / [en_us.json](file:///d:/development/DC/director/src/main/resources/assets/director/lang/en_us.json)（各 +6 / -1）：新增 5 组 `gui.director.project.*` 词条。

### 自动化测试（1 个新增 + 1 个审计复现转正）

1. [Phase2742C3ProjectSaveWorkflowTest.java](file:///d:/development/DC/director/src/test/java/com/director/ui/commands/impl/Phase2742C3ProjectSaveWorkflowTest.java)（新增，9 个测试方法完整覆盖 `C3-T01 ~ C3-T27`）。
2. [ProjectCommandsC0WorkflowAuditTest.java](file:///d:/development/DC/director/src/test/java/com/director/ui/commands/impl/ProjectCommandsC0WorkflowAuditTest.java)（将原 C.0 审计复现用例 `cP05_andAdditional_...` 转为 C.3 回归断言，验证跨维度解绑不静默复活与仅改时长判非空）。

---

## 7. 专项回归测试矩阵（C3-T01 ~ C3-T27）

| 用例编号 | 覆盖场景 | 真实文件/归档内容校验 | 结果 |
|---|---|---|---|
| `C3-T01 ~ C3-T03` | 工作区自动保存后 `autoSave.isDirty()==false` 但 `isArchiveDirty()==true`；此时打开 B 与新建工程均仍弹窗提示保存 | 真实 `AutoSaveManager.flushNow()` 落盘 `timeline_model.json` | PASS |
| `C3-T04 ~ C3-T06` | 纯播放/暂停/seek/scrub/缩放/滚动/选区不递增 `editRevision` 也不标脏；持久化编辑标脏；保存期间新编辑不被旧保存 `clearDirtyIfRevisionMatches` 抹掉 | 直接校验 `editRevision` 与 `AutoSaveManager` 脏标记 | PASS |
| `C3-T07 ~ C3-T10` | 未归档取消/另存为绑定；已绑定 `Ctrl+S` 更新归档并清脏；`A -> 另存为 B -> 编辑 -> Ctrl+S` 更新 B 且 A 原始字节 100% 不变；另存为失败保留 B 绑定与脏状态 | 重新读取 `.director` 归档时长并逐字节比对 A 原始字节 | PASS |
| `C3-T11 ~ C3-T15` | 默认空白新建无多余提示；仅改时长未归档新建提示另存为；已绑定 dirty 新建的「保存并新建 / 不保存 / 取消」三分支 | 逐字节校验 A 归档未改动 / 重新加载 A 确认写入 99s | PASS |
| `C3-T16 ~ C3-T20` | 打开工程「保存并继续 / 不保存 / 损坏包失败保留 A / 取消」及 C.0.1 覆盖目标 B 保护 | 逐字节校验 A、B 原始字节并重新加载确认内容 | PASS |
| `C3-T21 ~ C3-T22` | 跨维度切换解绑且返回原维度不静默复活；跨世界切换立即解绑 | 切换 `WORLD_A_OW / WORLD_A_NETHER / WORLD_B_OW` 验证 | PASS |
| `C3-T23` | 默认空白返回 `false`；时长/帧率/入出点/循环/倍速/灯光组/容器单字段变更均返回 `true` | O(1) 直接调用 `hasMeaningfulProjectContent` | PASS |
| `C3-T24 ~ C3-T25` | 工作区目录阻塞（归档成功、工作区失败）与归档目录阻塞（工作区成功、归档失败）均保留失败域脏状态且解除后重试成功；过期确认回调零副作用 | 真实目录占位触发 IO 失败 + 重新加载归档验证 | PASS |
| `C3-T26 ~ C3-T27` | 反射验证 1 参数 `clearResetCommitProof(Path)` 已删除；空/错 `batchId` 拒绝删除 `pending_switch.json`；`ACTIVE_RESET_BATCH_ID` ThreadLocal 释放验证 | 真实 `pending_switch.json` 文件与 ThreadLocal 状态检查 | PASS |

---

## 8. 实测构建与全量测试结果

- **执行命令**：`.\gradlew.bat test build --rerun-tasks`
- **构建结果**：`BUILD SUCCESSFUL in 3m 6s`（`9 actionable tasks: 9 executed`）
- **JUnit XML 汇总**：
  - 测试套件总数：`504`（较 C.2-Final 新增 `1` 个测试类）
  - 测试用例总数：`3,135`（较 C.2-Final 新增 `9` 个测试方法，覆盖 `C3-T01 ~ C3-T27`）
  - 通过：`3,132`
  - 失败：`0`
  - 错误：`0`
  - 跳过：`3`（均为既有 FFmpeg 集成测试）

---

## 9. 剩余观察项与真机验收建议

1. **真机验收建议（短清单）**：
   - 打开已有 `.director` 工程 A，编辑后等待自动保存完成，观察 MenuBar 右侧仍显示 `A.director *`，点击「新建工程」与「打开工程」均会弹出保存提示。
   - 仅播放/拖动时间轴/缩放视图，观察 `A.director` 不出现 `*`。
   - `A.director` → 另存为 `B.director` → 修改后按 `Ctrl+S` → 验证 `B.director` 已更新、`A.director` 保持原样。
   - 传送至下界再返回主世界，观察工程名解绑，按 `Ctrl+S` 引导另存为而不会静默覆盖主世界归档。
2. **阶段收口边界**：按指令本阶段止步于 **Phase 2.7.4.2-C.3**，未提前进入 R 综合验收阶段，也未触碰任何冻结模块或演员系统。
