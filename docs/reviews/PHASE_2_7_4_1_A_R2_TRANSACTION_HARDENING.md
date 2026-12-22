# Director Phase 2.7.4.1-A-R2 — Project Transaction & World State Hardening
## 工程事务与真实世界状态加固交付报告

---

## 1. 实际开发基线

| 项目 | 值 |
| :--- | :--- |
| 仓库 | `Theopote/Director_Mod` |
| 执行模式 | **TARGETED FIX + REGRESSION TEST** |
| 实际开发基线 Commit SHA | `55268fbac42d692026216e169aeab728698a12e4`（`fix(container): 关闭或切换工程时恢复容器方块为原始状态`） |
| 参考报告 | `docs/reviews/PHASE_2_7_4_1_A_R1_PROJECT_ARCHIVE_SAFETY_FIX.md` |

---

## 2. 修改与新增文件清单

### 生产代码（修改 6 文件，0 冻结渲染/交接内部改动）
- `src/main/java/com/director/persistence/ProjectLoadTransaction.java` — 严格事务日志（`schemaVersion=1` + 包装布尔 + 备份长度/SHA-256）、`RecoveryOutcome` 枚举、`COMMITTED` 不可逆提交边界、禁止覆盖未解决 `.tx`、将真实世界方块恢复移至不可逆提交后的 `FINALIZE` 阶段、`WorldRestoreSubmission` 异步提交状态、回滚阶段 `TimelineClipBlockController.invalidateState()` 重收敛与关键音频回滚失败显式上报
- `src/main/java/com/director/core/container/persistence/ContainerPersistence.java` — 按世界路径隔离的 `TRANSACTION_RECOVERY_BLOCKED` 写保护、`isPendingAutoSave()`、`loadForCurrentWorld()` 入口先执行未完成事务恢复再读盘
- `src/main/java/com/director/timeline/persistence/TimelineModelPersistence.java` — `loadFromFile()` 区分 `RecoveryOutcome.RECOVERY_FAILED` 并阻断半提交加载、`resetProjectFile()` 在存在未解决事务时拒绝重置
- `src/main/java/com/director/ui/commands/impl/ProjectCommandsImpl.java` — 未保存检查覆盖 `ContainerPersistence.isPendingAutoSave()`；「保存并继续」与 `Ctrl+S` 同步保存时间线+容器双域，任一失败即中止工程切换
- `src/main/java/com/director/ui/DirectorScreen.java` — 关闭界面调用 `restoreContainersToOriginalWorldState(..., false)`，仅恢复时间线临时快照，不破坏用户手动隐藏容器状态
- `src/main/java/com/director/ui/panels/TimelinePanel.java` — 新建工程按 `clearContainers` 区分是否包含手动隐藏容器恢复

### 测试代码（新增 1 文件 / 修改 2 文件）
- **新增** `src/test/java/com/director/persistence/Phase2741ArchiveTransactionHardeningTest.java` — 10 项事务日志、双域保护、不可逆提交边界、世界复制会话隔离与回滚故障注入测试
- **修改** `src/test/java/com/director/ui/commands/impl/ProjectCommandsArchiveLifecycleTest.java` — 新增 `r2T16_r2T17` 仅容器修改触发未保存确认 + 容器保存失败中止切换
- **修改** `src/test/java/com/director/persistence/Phase2741ArchiveSafetyFixTest.java` — 同步 `r1T17` 到严格 Schema v1 + SHA-256 事务日志校验

---

## 3. ARC-R1-01 至 ARC-R1-08 逐项结论

| 编号 | 审查项 | 优先级 | 最终状态 | 说明 |
| :--- | :--- | :--- | :--- | :--- |
| **ARC-R1-01** | 真实世界方块恢复纳入事务一致性 | P0 | **FIXED**（代码路径） / **MANUAL REQUIRED**（真实世界方块建造/拆除视觉验证） | 旧容器方块恢复移至不可逆提交后的 `FINALIZE` 阶段，提交失败时世界零提前变更并调用 `TimelineClipBlockController.invalidateState()` 收敛原播放头；区分手动隐藏与时间线临时隐藏 |
| **ARC-R1-02** | 异步方块恢复任务完成与提交语义 | P1 | **FIXED**（语义与取消隔离） / **MANUAL REQUIRED**（大型容器真机异步恢复观察） | 引入 `WorldRestoreSubmission(NONE / SUBMITTED / FAILED)` 明确区分异步入队与完成，先 `cancelTimelineWorkOnClose()` 取消旧任务再提交恢复，绝不在客户端线程阻塞等待 |
| **ARC-R1-03** | 严格事务日志校验与备份摘要 | P0 | **FIXED** | `schemaVersion=1`、包装 `Boolean` 拒绝缺失字段、`status ∈ {IN_PROGRESS, COMMITTED}`、64 KiB 读取上限、全量备份长度 + SHA-256 预校验，损坏/空 `{}` 日志绝不删除主文件 |
| **ARC-R1-04** | 显式恢复结果与双域写入保护 | P1 | **FIXED** | 引入 `RecoveryOutcome (NO_PENDING / RECOVERED / RECOVERY_FAILED)`；恢复失败同时锁定该世界 `timeline_model.json`（`SAVE_GUARD`）与 `containers.dat`（`TRANSACTION_RECOVERY_BLOCKED`），不影响其他正常世界 |
| **ARC-R1-05** | 禁止新事务覆盖未解决恢复点 & `COMMITTED` 遗留处理 | P1 | **FIXED** | 新事务启动前检查 `.tx/pending_switch.json`：非 `COMMITTED` 直接拒绝；双文件落盘后写入 `COMMITTED` 标记，清理失败重启时仅清理绝不回滚已提交工程 |
| **ARC-R1-06** | 事务恢复早于时间线与容器正式加载 | P1 | **FIXED** | `ContainerPersistence.loadForCurrentWorld()` 与 `TimelineModelPersistence.loadFromFile()` 均在读盘前优先调用 `recoverIncompleteTransaction()` |
| **ARC-R1-07** | 完整保存链与容器 dirty 状态 | P1 | **FIXED** | `handleOpenProjectSelection()` 同时检测时间线 `isDirty()` 与容器 `isPendingAutoSave()`；「保存并继续」与 `Ctrl+S` 同时保存双域，任一失败中止切换 |
| **ARC-R1-08** | 复制 Minecraft 存档的世界 UUID 与会话隔离 | P2 | **ALREADY PROTECTED**（已补充 `R2-T20` 测试验证） | 复制存档继承 `world_identity.id`（作为来源世界分支支持备份工作流），切档/断连自动轮换 `sessionToken` 隔离运行时会话与异步回调，未改动目录规则 |

---

## 4. 真实世界方块恢复调用链（Task A）

1. **打开其他项目**（`ProjectLoadTransaction.execute`）：
   - `PREPARE / VALIDATE / BACKUP / COMMIT`（内存容器 → 内存时间线 → 磁盘双文件 → `COMMITTED` 标记）全部完成后，才进入 `FINALIZE` 调用 `restoreContainersToOriginalWorldState(oldContainersSnapshot, prepared.replaceContainers())` + `TimelineClipBlockController.invalidateState()`。
   - **提交失败进入 `ROLLBACK`**：因尚未触发 `showContainer()`，旧世界方块未被提前改写；回滚旧容器与旧时间线后调用 `TimelineClipBlockController.invalidateState()`，下一帧即按原播放头位置收敛建造/拆除状态。
2. **新建项目**（`TimelinePanel.resetWorkspace(clearContainers)`）：
   - 磁盘事务重置成功后调用 `restoreContainersToOriginalWorldState(..., clearContainers)`：`clearContainers=true` 恢复全部容器（含手动隐藏），`false` 仅恢复时间线临时快照。
3. **关闭 Director**（`DirectorScreen.close()`）：
   - 保存工作区后（非切档关闭）调用 `restoreContainersToOriginalWorldState(..., false)`：仅恢复 `hasSnapshot(c) && !c.isHidden()` 的时间线临时隐藏/半拆建容器，保留用户面板手动隐藏状态。

---

## 5. 异步任务完成与取消语义（Task B）

- `ContainerVisibilityService.showContainer(container)` 经 `runOnServer()` 入队服务端分帧 `pendingTasks`，属于异步执行。
- `restoreContainersToOriginalWorldState()` 返回 `WorldRestoreSubmission(WorldRestoreStatus, int)`：
  - `NONE`：无待恢复容器；
  - `SUBMITTED`：已取消旧时间线任务并向服务端提交异步恢复任务（日志与语义明确表述为“已提交异步恢复任务”，不伪装为同步完成）；
  - `FAILED`：提交阶段发生异常。
- 整个路径零 `join()` / `get()` / `sleep()`，零每帧全容器扫描。

---

## 6. 事务日志严格校验机制（Task C）

- `TransactionJournal` 必填校验：`schemaVersion == 1`、`status ∈ {"IN_PROGRESS", "COMMITTED"}`、`timelineExisted != null`、`containersExisted != null`、`replaceContainers != null`；读取上限 `64 KiB`。
- `IN_PROGRESS` 恢复前先全量预校验所有涉及备份的存在性、字节长度与 SHA-256 摘要；任一失败直接中止，**修改主文件数 = 0**（`R2-T01 ~ R2-T04` 实测通过）。

---

## 7. 恢复失败双域保护（Task D）

- `lockBothDomainsForWorld(timelineFile, containersFile, msg)` 同时锁定该世界的 `TimelineModelPersistence.SAVE_GUARD` 与 `ContainerPersistence.TRANSACTION_RECOVERY_BLOCKED`（按规范化路径隔离，其他正常世界不受影响，`R2-T05` 实测通过）。
- `TimelineModelPersistence.resetProjectFile()` 与 `ProjectLoadTransaction.execute()` 均在存在未解决事务时直接拒绝操作，保留原恢复备份（`R2-T06`）。

---

## 8. 提交完成边界及异常处理（Task E & Task H）

- 双文件磁盘写入完成后原子写入 `status = "COMMITTED"`，此后置 `committed = true` 退出回滚域进入 `FINALIZE`：
  - 清理 `.tx` 失败不回滚，下次启动见 `COMMITTED` 仅清理残留（`R2-T07`）；
  - `WorldFocusService.onProjectSwitched()` 或 `onWorkspaceSwitched` 抛异常不回滚已提交工程（`R2-T21`）；
  - 回滚期间 `audioHook.setTimelineModel(liveModel)` 抛异常标记 `rollbackOk = false`，显式上报“回滚不完整”并锁定双域写入（`R2-T22`）；
  - 所有退出路径在 `finally` 中释放 `TRANSACTION_ACTIVE`。

---

## 9. 保存与 dirty 状态验证（Task F）

- 仅修改容器（未动时间线）触发 `ContainerPersistence.isPendingAutoSave() == true`，打开其他工程时弹出未保存确认（`R2-T16`）；
- 「保存并继续」同步保存时间线与容器，容器保存失败或时间线保存失败均立即中止工程切换（`R2-T17`、`R2-T18`）；
- 回滚后保留原 `AutoSaveManager` dirty 状态（`R2-T19`）。

---

## 10. 故障注入测试结果与覆盖说明

- 自动化已实测通过：`R2-T01 ~ R2-T08`、`R2-T16 ~ R2-T22` 及 R1 全部 44 项归档测试（含连续切换 `ARC-T05`、导出期间拒绝 `ARC-T22`）。
- 明确标注 **MANUAL REQUIRED**（无头 JUnit 无真实 Minecraft `ServerWorld` 方块读写循环，不以无头空值测试替代）：`R2-T09`（建造中途切换成功）、`R2-T10`（拆除中途切换成功）、`R2-T11`（建造中途切换失败回滚收敛）、`R2-T12`（拆除中途切换失败回滚收敛）、`R2-T13`（大型容器旧异步任务不污染新工程）、`R2-T15`（关闭 Director 时真实方块异步恢复完成）。

---

## 11. 完整 Gradle 构建结果

执行命令：`.\gradlew.bat test build --rerun-tasks`

| 指标 | 实测结果 |
| :--- | :--- |
| 构建状态 | **`BUILD SUCCESSFUL`**（耗时 `59s`） |
| 测试套件 (Suites) | **484** |
| 测试总数 (Total) | **2,979** |
| 通过 (Passed) | **2,976** |
| 失败 / 错误 | **0 / 0** |
| 跳过 (Skipped) | **3**（原有 FFmpeg 集成测试） |
| `Phase2741ArchiveTransactionHardeningTest` | 10 / 10 通过（0.108s） |
| `Phase2741ArchiveSafetyFixTest` | 15 / 15 通过（0.111s） |
| `Phase2741ArchiveSafetyAuditTest` | 25 / 25 通过（0.167s） |
| `ProjectCommandsArchiveLifecycleTest` | 4 / 4 通过（0.223s） |
| `DirectorProjectArchiveTest` | 2 / 2 通过（0.042s） |

---

## 12. 冻结模块保护情况

B.3 渲染管线、Sodium/Iris 兼容、大型容器虚实方块交接、容器动画算法、容器唯一性与二维拖拽核心、音频 A2 自动拆轨、摄像机插值、天气/季节/灯光运行时、UX.1 世界定位、视频导出核心及演员系统运行时均 **0 修改**，仅调用公开生命周期接口（`cancelTimelineWorkOnClose`、`hasSnapshot`、`showContainer`、`clearOverridesFor`、`invalidateState`）。

---

## 13. 真机验收清单（MANUAL REQUIRED 专项）

1. **建造中途切换成功（R2-T09）**：项目 A 建造进度停在 50% → 打开项目 B → 确认项目 A 的建筑完整还原回 Minecraft 原始方块，无半建残留。
2. **拆除中途切换成功（R2-T10）**：项目 A 拆除进度停在 50% → 打开项目 B → 确认项目 A 被拆掉一半的建筑完整还原。
3. **建造/拆除中途切换失败回滚（R2-T11 / R2-T12）**：在建造或拆除 50% 时打开跨世界或损坏工程包 → 确认被拒且无需拖动时间线，世界仍保持 50% 画面。
4. **手动隐藏 vs 时间线隐藏（R2-T15）**：面板手动隐藏容器 X，时间线建造 50% 容器 Y → 关闭 Director → 确认容器 Y 还原为原始方块，容器 X 保持手动隐藏状态。
5. **仅修改容器触发未保存确认（R2-T16）**：不改时间线、仅增删容器方块 → 打开其他工程 → 确认弹出未保存修改确认框。

---

## 14. 已知限制

- 真实世界方块恢复依赖 `ContainerVisibilityService` 服务端分帧队列异步完成；大型容器（数万方块）在提交恢复后需数个服务端 tick 逐步追平，期间 UI 不阻塞。
- 全面自动保存调度与 Phase 2.7.4.1-R2 序列化容量重构均按计划暂缓，未在本阶段展开。
