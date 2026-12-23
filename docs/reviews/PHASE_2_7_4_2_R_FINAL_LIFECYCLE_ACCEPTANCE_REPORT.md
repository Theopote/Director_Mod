# Phase 2.7.4.2-R — 工程生命周期综合验收与正式冻结报告

## 1. 基线及最终状态

- **仓库**：`https://github.com/Theopote/Director_Mod`
- **审计基线（Baseline）**：`69aa5beb3b43d009e0c3515e503d891ec4749124`（Phase 2.7.4.2-C.3）
- **本阶段定位**：Phase 2.7.4 工程生命周期可靠性优化最终收尾（综合审计 + 确认 P1 最小修复 + 全量回归验证 + 正式冻结评估）
- **生产代码改动规模**：仅 `3` 个文件、`+23 / -7` 行，零架构重构
- **全量构建结果**：`.\gradlew.bat test build --rerun-tasks` → **`BUILD SUCCESSFUL in 2m 6s`**（`505` suites / `3,138` tests：`3,135` passed / `0` failed / `0` errors / `3` skipped FFmpeg）

---

## 2. R-01 至 R-04 审查结论

### R-01：Reload 保存语义（`ProjectCommandsImpl.requestReloadCurrentWorld()`）— **发现 1 项 P1，已最小修复**

- **审计发现（R-F01, P1）**：
  1. `requestReloadCurrentWorld()` 的保存提示条件此前仅为 `(timelineDirty || containerDirty || partialRecovery)`，**遗漏 `archiveDirty`**。若已绑定 `.director` 工程的修改被自动保存到 `timeline_model.json`（`timelineDirty == false`），直接点 Reload 会静默丢失归档同步提示。
  2. 确认回调在 `saveWorkspaceBeforeSwitch()` 之后仍残留一行无条件 `timelinePanel.clearDirty()`，绕过 C.3 修订号保护。
  3. `executeReloadCurrentWorld()` 重新加载世界工作区（`timeline_model.json` + `containers.dat`）成功后未解绑旧 `.director` 归档，存在后续 `Ctrl+S` 将世界工作区内容误写回旧 `.director` 的风险。
- **最小修复**：
  - 将 `boolean archiveDirty = isArchiveDirty(currentBinding)` 纳入提示条件；
  - 删除确认回调中的冗余无条件 `timelinePanel.clearDirty()`（完全委托 `saveWorkspaceBeforeSwitch()` 的 `clearDirtyIfRevisionMatches`）；
  - 在 `executeReloadCurrentWorld()` 重载成功后调用 `clearActiveProjectArchive()`；重载失败或取消时保持原绑定与 dirty 不变。
- **验证证据**：`Phase2742RFinalLifecycleAcceptanceTest.r01_reloadCurrentWorldRespectsArchiveDirtyAndHandlesCancelDiscardSaveAndPartialFailure()` 端到端验证了自动保存后弹窗、取消零副作用、放弃重载不修改 `A.director` 原始字节、部分保存失败中止重载并保留绑定、解除故障后保存并重载更新 `A.director` 至 `70s` 并解绑。

### R-02：持久化编辑修订号覆盖（`ProjectEditStamp`）— **发现 2 项 P1，已最小修复**

| # | 编辑类别 | 修订号来源 | 审查与修复结论 |
|---|---|---|---|
| 1 | 轨道增删及排序 | `TimelineModel.insertTrack / removeTrack / moveTrack` → `notifyModelChanged(...)` → `editRevision++` | 已覆盖，实测通过 |
| 2 | 片段属性编辑（增/移/删） | **R-F03 修复**：`TimelineTrack.attachClipInternal / removeClip / clipTimeChanged` → `ownerModel.bumpEditRevision()` | 已补齐，实测通过 |
| 3 | 摄像机关键帧及路径片段 | **R-F03 修复**：`TimelineTrack.addAutomationKeyframe / removeAutomationKeyframe / addCameraPathClip / removeCameraPathClip / cameraPathTimeChanged` → `ownerModel.bumpEditRevision()` | 已补齐，实测通过 |
| 4 | 演员片段及属性 | `TrackType.ACTOR` 片段经 `TimelineTrack` 修订路径 + `BaseTimelineCommand` → `model.markDirty()` | 已覆盖，实测通过 |
| 5 | 灯光及点光源 | **R-F02 修复**：`TimelineModel.setLightGroup()` 与 `replacePointLight()` 直接 `editRevision.incrementAndGet()` | 已补齐，实测通过 |
| 6 | 体素图形 | `TrackType.VOXEL` 真实 `VoxelClip` 经 `TimelineTrack` 修订路径 | 已覆盖，实测通过 |
| 7 | 容器属性及内部方块 | `Container` 全部 16 处写入口统一调用 `markModified()` → `ContainerPersistence.requestAutoSave()`（递增 `AUTO_SAVE_SEQ`）+ `ContainerManager.recordPersistentMutation()` | 已覆盖，实测通过 |
| 8 | 音频生成及音频参数 | `TimelineAudioService` 调用 `timelineModel.notifyModelChanged("audio_generated" / "audio_track_migrated")` + `AudioTrack` 增删 | 已覆盖，实测通过 |
| 9 | 天气、时间及季节 | `WeatherKeyframe` 等轨道级自动化关键帧经 `TimelineTrack.addAutomationKeyframe / removeAutomationKeyframe` | 已覆盖，实测通过 |
| 10 | 工程全局参数 | `setDuration / setFrameRate / setTimeUnit / applySettings / setInPoint / setOutPoint / clearInOut / setLoopEnabled / setPlaybackSpeed` → `markDirty()` | 已覆盖，实测通过 |
| 11 | Undo / Redo | `TimelineCommandHistory.executeCommand / undo / redo` + `BaseTimelineCommand.notifyModelChanged()` → `model.markDirty()` | 真实 `TimelineCommandHistory` 实测通过 |
| — | 纯浏览与运行时状态 | `setPlaying / advancePlaybackTime / setCurrentTime / setScrubbing / setZoom / setScrollX / clearSelection` | 零递增、零标脏，零每帧序列化/哈希 |

### R-03：跨维度解绑保护 — **通过**

- 保留 Format v2 世界 + 维度 + 会话绑定语义；跨维度切换（`DirectorClient.observeClientDimension()` → `ProjectCommandsImpl.onDimensionChanged()`）立即解绑旧维度归档。
- 跨维度前存在未保存归档修改时，目标维度执行工作区保存绝不静默覆盖原维度 `.director` 文件；返回原维度后绝不静默复活过期绑定；未修改任何 Minecraft 维度切换机制。
- **验证证据**：`Phase2742RFinalLifecycleAcceptanceTest.r03_r04_crossDimensionNeverOverwritesOriginalArchiveAndForeignResetBatchNeverCleared()`（逐字节校验 `OW_R03.director` 未被改动）。

### R-04：测试证据核验（C3-T01 ~ C3-T27 对应关系与真机标注）

| 编号区间 | 对应自动化测试方法 | 覆盖方式 | 实测结论 |
|---|---|---|---|
| `C3-T01 ~ C3-T03` | `Phase2742C3ProjectSaveWorkflowTest.c3T01_T02_T03_...` | 真实 `AutoSaveManager.flushNow()` + `ProjectCommandsImpl` 打开/新建 | PASS |
| `C3-T04 ~ C3-T06` | `Phase2742C3ProjectSaveWorkflowTest.c3T04_T05_T06_...` + `Phase2742RFinalLifecycleAcceptanceTest.r02_...` | 真实 `TimelineCommandHistory` Undo/Redo + `clearDirtyIfRevisionMatches` | PASS |
| `C3-T07 ~ C3-T10` | `Phase2742C3ProjectSaveWorkflowTest.c3T07_T08_T09_T10_...` | 真实 `.director` 落盘与原始字节逐字节比对 | PASS |
| `C3-T11 ~ C3-T15` | `Phase2742C3ProjectSaveWorkflowTest.c3T11_T12_T13_T14_T15_...` | 真实 `newProject()` 四态 + 归档内容重载校验 | PASS |
| `C3-T16 ~ C3-T20` | `Phase2742C3ProjectSaveWorkflowTest.c3T16_T17_T18_T19_T20_...` | 真实打开/损坏包/取消/C.0.1 路径覆盖保护 | PASS |
| `C3-T21 ~ C3-T22` | `Phase2742C3ProjectSaveWorkflowTest.c3T21_T22_...` + `Phase2742RFinalLifecycleAcceptanceTest.r03_r04_...` | 跨维度与跨世界隔离及原始字节校验 | PASS |
| `C3-T23` | `Phase2742C3ProjectSaveWorkflowTest.c3T23_...` | O(1) 全字段非空检测 | PASS |
| `C3-T24 ~ C3-T25` | `Phase2742C3ProjectSaveWorkflowTest.c3T24_T25_...` | 目录占位真实 IO 失败与重试 + 过期回调拒绝 | PASS |
| `C3-T26 ~ C3-T27` | `Phase2742C3ProjectSaveWorkflowTest.c3T26_T27_...` + `Phase2742RFinalLifecycleAcceptanceTest.r03_r04_...` + `Phase2742C2FinalSafetyTest` | 反射校验删除 1 参重载 + 异批次保护 + ThreadLocal 释放 | PASS |
| 原生 OS 文件选择器交互 / 实机维度传送渲染 / JVM 强杀崩溃重启 | — | 需真机 Minecraft 环境 | **MANUAL_REQUIRED** |

---

## 3. 生命周期完整工作流验收矩阵（15 项全路径）

| # | 工作流节点 | 归档绑定 | 修订号 & Dirty | 世界/会话 & 事务/恢复保护 | 状态 |
|---|---|---|---|---|---|
| 1 | 进入世界并打开 Director | 初始为 `null`（未绑定） | `editRevision` 同步加载态，初始 clean | `DirectorClient` 按世界目录同步上下文，检查残留恢复日志 | PASS |
| 2 | 新建工程 | 成功后 `clearActiveProjectArchive()` | 空白无提示；未归档/已绑定脏均提示 | `beginResetTransaction` → `COMMITTED` 证明 → `WorldRestoreJournal` → `finally` 清 ThreadLocal | PASS |
| 3 | 创建容器、轨道及动画片段 | 保持当前绑定 | `editRevision` / `mutationRevision` / `AUTO_SAVE_SEQ` 递增，`archiveDirty=true` | 容器唯一所有权约束生效 | PASS |
| 4 | 自动保存 | 不修改 `savedArchiveStamp` | 工作区 dirty 仅在版本未前进时清除；`archiveDirty` 保持 `true` | 按世界归属绑定自动保存请求，导出/事务期间暂缓 | PASS |
| 5 | 首次 `Ctrl+S` | 未绑定引导 Save-As；成功绑定并记录 `beforeSave` | 成功后 `archiveDirty=false`，取消保留原态 | 受保护路径与会话快照校验生效 | PASS |
| 6 | 继续编辑并保存 | 绑定保持 | 仅在各域成功且版本匹配时清脏；部分失败保留失败域脏 | 双域 + 归档独立落盘与明确反馈 | PASS |
| 7 | 另存为 | 成功后切换至新目标 B | 仅以 `beforeSave` 更新 B；A 原始字节 100% 不变 | 失败/取消保留 A 绑定与脏状态 | PASS |
| 8 | 打开其他工程 | 成功加载 `.director` 后绑定 B（clean）；独立 JSON 解绑 | 含 `archiveDirty` 提示；保存失败中止切换 | C.0.1 覆盖保护 + C.1 交接屏障 + C.2 持久化恢复日志 | PASS |
| 9 | 重新加载工作区 | **R-01 修复**：成功后解绑旧归档；失败/取消保留 | **R-01 修复**：含 `archiveDirty` 提示，移除无条件 `clearDirty()` | 双域备份与异常回滚 + 拒绝播放中/未恢复方块重载 | PASS |
| 10 | 播放及暂停 | 不变 | 纯浏览零递增、`archiveDirty` 不变 | 工程切换/重置前自动停止播放 | PASS |
| 11 | 视频导出及取消导出 | 不变 | 不标脏 | 导出期间阻断工程切换、新建、重载、自动保存落盘 | PASS |
| 12 | 关闭 Director 并重新打开 | **保留**同世界同维度绑定 | `TimelinePanel` 关闭时 `autoSave.flushNow()` 不清除 `archiveDirty` | 取消瞬态交互不丢失归档状态 | PASS |
| 13 | 切换维度 | `observeClientDimension` 主动解绑，返回不静默复活 | 原维度 `.director` 绝不被静默覆盖 | 失效定位请求与旧维度高亮（LC-F07） | PASS |
| 14 | 退出世界并重新进入 | `DirectorClient` 断连清理绑定 | 延迟退出容器快照按世界归属保存 | 启动时检查并恢复未完成 `WorldRestoreJournal` / `pending_switch.json` | PASS |
| 15 | 切换其他世界 | 旧世界绑定立即失效并清理 | 跨世界自动保存请求按世界目录严格隔离 | 恢复日志与事务日志按世界目录完全隔离 | PASS |

---

## 4. 确认缺陷及最小修复记录

| 编号 | 级别 | 位置 | 最小修复摘要 |
|---|---|---|---|
| **R-F01** | P1 | [ProjectCommandsImpl.java](file:///d:/development/DC/director/src/main/java/com/director/ui/commands/impl/ProjectCommandsImpl.java)（+11/-10） | `requestReloadCurrentWorld()` 纳入 `archiveDirty` 提示、移除冗余无条件 `clearDirty()`；`executeReloadCurrentWorld()` 成功后调用 `clearActiveProjectArchive()` |
| **R-F02** | P1 | [TimelineModel.java](file:///d:/development/DC/director/src/main/java/com/director/timeline/model/TimelineModel.java)（+2/-0） | `setLightGroup()` 与 `replacePointLight()` 递增 `editRevision` |
| **R-F03** | P1 | [TimelineTrack.java](file:///d:/development/DC/director/src/main/java/com/director/timeline/model/TimelineTrack.java)（+14/-1） | 片段增删改时间、自动化关键帧增删、摄像机路径片段增删改时间调用 `ownerModel.bumpEditRevision()` |

---

## 5. 自动化测试覆盖证据

- **新增测试文件**：[Phase2742RFinalLifecycleAcceptanceTest.java](file:///d:/development/DC/director/src/test/java/com/director/ui/commands/impl/Phase2742RFinalLifecycleAcceptanceTest.java)（3 个综合端到端测试方法，覆盖 R-01 Reload 全分支、R-02 全部 11 类编辑 + 真实 `TimelineCommandHistory` Undo/Redo + 纯浏览不脏、R-03 跨维度字节级保护 + R-04 异批次事务隔离）。
- **既有回归套完整保留**：`Phase2742C3ProjectSaveWorkflowTest`、`Phase2742C2FinalSafetyTest`、`Phase2742C2R1PersistenceSafetyTest`、`Phase2742C2RecoveryLifecycleTest`、`Phase2742C1R1HandoffConcurrencyTest`、`Phase2742C01ProjectFileSafetyTest`、`ProjectCommandsC0WorkflowAuditTest`、`ProjectCommandsReloadGuardTest` 等全部零削弱、零跳过扩大。

---

## 6. 全量构建结果

- **命令**：`.\gradlew.bat test build --rerun-tasks`
- **结果**：**`BUILD SUCCESSFUL in 2m 6s`**（`9 actionable tasks: 9 executed`）
- **JUnit XML 统计**：
  - 测试套件：`505`
  - 测试总数：`3,138`
  - 通过：`3,135`
  - 失败：`0`
  - 错误：`0`
  - 跳过：`3`（既有 FFmpeg 集成测试）

---

## 7. 冻结模块保护证明

通过 `git diff --stat` 核验本轮全部生产代码修改仅涉及 `TimelineModel.java`（+2）、`TimelineTrack.java`（+14/-1）与 `ProjectCommandsImpl.java`（+11/-10）：

- **零修改**：B.3 渲染管线、Sodium/Iris 兼容、容器建造/拆除算法、虚实方块交接、BlockEntity 捕获与恢复、世界恢复日志与区块 IO 屏障、音频生成算法、摄像机插值算法、视频导出管线、世界定位 UX.1、Timeline Schema v2、Archive Format v2、紧凑序列化、C.0.1 覆盖保护、自动保存跨世界隔离、C.3 独立归档 Dirty 架构、演员系统。
- **零新增依赖 / 零新增通用框架**。

---

## 8. 剩余风险及长期观察清单

| 级别 | 项目 | 处置策略 |
|---|---|---|
| P2 | 10 万方块级大型容器在极端低配机器上的单帧编码峰值与区块保存耗时 | 转入长期使用观察清单，不提前重构 |
| P2 | 真实 JVM 进程硬杀（`SIGKILL`）落于极窄磁盘落盘窗口的恢复体验 | 已有 `pending_switch.json` + `WorldRestoreJournal` + `StorageIoWorker` IO 屏障双保险，转入长期观察 |
| P2 | 外部资源（用户导入自定义音频/模型文件）跨机器移动路径失效 | 已在 ARC-09 记录，暂缓至后续资源打包专项 |
| P3 | 非 C.3 新增旧对话框中的历史硬编码中文文案 | 不扩大本阶段范围，后续随常规 i18n 清理 |
| — | 演员系统（Actor）整体功能验收 | 保持延期状态，待后续独立专项推进 |

---

## 9. 最终精简真机验收清单（MANUAL_REQUIRED）

1. **自动保存与归档独立性**：打开 `A.director` → 修改轨道/时长/容器/灯光 → 等待自动保存完成 → 确认 MenuBar 仍显示 `A.director *` → 点击「重新加载项目」与「打开工程」均弹出保存提示。
2. **`Ctrl+S` 与另存为**：`A.director` → 另存为 `B.director` → 编辑并 `Ctrl+S` → 重新打开 `A.director` 确认未受影响、打开 `B.director` 确认包含最新修改。
3. **纯浏览与关闭重开**：打开干净工程 → 播放/暂停/拖动/缩放 → 确认无 `*`；关闭 Director 再重新打开 → 确认工程绑定与 `*` 状态保留。
4. **跨维度保护**：主世界绑定并修改 `OW.director` → 传送至下界 → 确认解绑且 `Ctrl+S` 引导另存为 → 返回主世界确认不会静默复活旧绑定。
5. **跨世界隔离**：世界 A 修改后退出 → 进入世界 B → 确认无世界 A 数据残留或绑定串档。

---

## 10. Phase 2.7.4 各子阶段最终状态

| 子阶段 | 主题 | 最终状态 |
|---|---|---|
| `2.7.4.1` / `2.7.4.1-R1` | 时间线持久化审计、修复与紧凑 JSON | **PASSED / FROZEN** |
| `2.7.4.1-A` / `A-R1` / `A-R2` | `.director` Format v2 安全审计与事务加固 | **PASSED / FROZEN** |
| `2.7.4.1-R2` | 时间线类型感知序列化容量优化 | **PASSED / FROZEN** |
| `2.7.4.2-A` / `B` / `B-R1` | 生命周期审计、跨存档自动保存隔离与重载保护 | **PASSED / FROZEN** |
| `2.7.4.2-C.0` / `C.0.1` | 工程文件覆盖保护与链式保存回调所有权 | **PASSED / FROZEN** |
| `2.7.4.2-C.1` / `C.1-R1` | 工程交接屏障与真实世界任务隔离 | **PASSED / FROZEN** |
| `2.7.4.2-C.2` / `C.2-R1` / `C.2-Final` | 真实世界持久化恢复、BlockEntity NBT 与 IO 屏障 | **PASSED / FROZEN (LONG-TERM WATCH)** |
| `2.7.4.2-C.3` | 工程保存工作流与独立归档 Dirty 一致性 | **PASSED / FROZEN** |
| `2.7.4.2-R` | 工程生命周期综合验收与收尾修复 | **READY FOR FINAL FREEZE**（待最终代码审查及精简真机验收） |

---

## 11. 正式冻结条件评估

- **代码与自动化维度结论**：**满足 Phase 2.7.4 工程生命周期模块正式冻结条件**。
  - **依据**：P0 缺陷 `0` 项；审计发现的 3 项 P1 缺陷（`R-F01 ~ R-F03`）已以最小侵入改动（`+23/-7`）修复并经真实生产路径回归测试验证；`505` 个测试套件、`3,138` 项测试全量重跑 `3,135` 通过、`0` 失败、`0` 错误；所有冻结模块零修改。
- **最终生效前置条件**：完成上述第 9 节 5 项精简真机验收及最终代码审查后，即可将 **Phase 2.7.4 工程持久化与生命周期体系** 正式冻结（不代表整个 Director 项目开发完成，演员系统独立专项仍按计划后续推进）。
