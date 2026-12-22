# Director Phase 2.7.4.1-A-R1 — Project Archive Safety Fix
## 工程包安全与工作区事务定点修复交付报告

---

## 1. 开发基线与提交信息

| 项目 | 值 |
| :--- | :--- |
| 仓库 | `Theopote/Director_Mod` |
| 执行模式 | **IMPLEMENTATION + REGRESSION TEST** |
| 实际开发基线 Commit SHA | `665c06d1b25b5fe63dc6f6e607c432675e694e89`（Phase 2.7.4.1-A 审计基线） |
| 审查依据 | `docs/reviews/PHASE_2_7_4_1_A_PROJECT_ARCHIVE_SAFETY_AUDIT.md` |
| 产品定位 | **World Workspace + Project Snapshot**（未引入 Active Project Path、跨世界迁移或演员资产打包） |

---

## 2. 修改与新增文件清单

### 生产代码（新增 2 文件 / 修改 10 文件）
- **新增** `src/main/java/com/director/persistence/ProjectWorldBinding.java` — 独立工程世界安全身份（持久化 `world_identity.id`、维度键、显示名、运行时 `sessionToken`、可靠性判定）
- **新增** `src/main/java/com/director/persistence/ProjectLoadTransaction.java` — 五阶段协调加载事务（`PREPARE → VALIDATE → BACKUP → COMMIT → FINALIZE` + `ROLLBACK` + 重启未完成事务恢复）
- **修改** `src/main/java/com/director/persistence/DirectorProjectArchive.java` — Format v2、前置世界/维度/空间维度校验、严格 ZIP/Manifest/容量对称性校验与只读 `prepareAndValidate()`
- **修改** `src/main/java/com/director/core/container/persistence/ContainerPersistence.java` — `validateArchiveBytesStrict()`（拒绝重复 ID、非法父级/环、无法解析方块状态）、`importFromBytesOrClear()`、`saveToFile()`、`exportToBytes()` 对称解码预算校验
- **修改** `src/main/java/com/director/timeline/persistence/TimelineModelPersistence.java` — 零全局副作用 `decodeToStagingStrict()`、`isSaveGuardBlocked()` / `setSaveGuardBlocked()`、加载入口接入 `ProjectLoadTransaction.recoverIncompleteTransaction()`
- **修改** `src/main/java/com/director/persistence/ActorLibrarySaveGuard.java` — 新增 `isBlocked(Path)` 查询
- **修改** `src/main/java/com/director/util/WorldIdentifier.java` — `clearCache()` 同步轮换 `ProjectWorldBinding.rotateSessionToken()`（**未改动既有存档目录命名规则**）
- **修改** `src/main/java/com/director/ui/timeline/state/AutoSaveManager.java` — 新增 `isDirty()` / `clearDirty()`
- **修改** `src/main/java/com/director/ui/panels/TimelinePanel.java` — 暴露 `isDirty()`、`clearDirty()` 与 `onProjectSwitchedCleanup()`（直接复用 `clearWorkspaceEditingState()`）
- **修改** `src/main/java/com/director/ui/dialogs/DialogManager.java` — 新增打开工程前未保存修改 / 部分恢复保护确认弹窗 `showOpenProjectConfirm()`
- **修改** `src/main/java/com/director/ui/commands/impl/ProjectCommandsImpl.java` — 异步文件对话框 `DialogSessionSnapshot` 会话守卫、未保存/恢复态确认流程（保存失败中止切换）、接入协调事务与依赖提示
- **修改** `src/main/java/com/director/ui/commands/impl/UICommandFacadeImpl.java` — 向 `ProjectCommandsImpl` 注入现有 `TimelinePanel` 实例

### 测试代码（新增 2 文件 / 修改 2 文件）
- **修改** `src/test/java/com/director/persistence/DirectorProjectArchiveTest.java` — 注入可信世界绑定验证往返
- **修改** `src/test/java/com/director/persistence/Phase2741ArchiveSafetyAuditTest.java` — 将全部 25 项原审计测试中的 `[DEFECT REPRODUCTION]` 全部转为修复后安全回归断言
- **新增** `src/test/java/com/director/persistence/Phase2741ArchiveSafetyFixTest.java` — 14 项核心事务、世界/维度、故障注入、崩溃恢复、容量对称性测试
- **新增** `src/test/java/com/director/ui/commands/impl/ProjectCommandsArchiveLifecycleTest.java` — 3 项 `ProjectCommandsImpl` 生产路径行为测试（未保存取消、保存失败中止切换、过期对话框回调拒绝）

---

## 3. 世界与维度绑定方案（ARC-01）

- 新增 `ProjectWorldBinding` 将**工程安全身份**与 `WorldIdentifier` 的**工作区目录规则**彻底分离：
  1. `worldIdentity`：在 `<worldSave>/director/world_identity.id` 中原子持久化的 `world-uuid:<UUID>`，世界目录重命名后身份保持不变；显式拒绝 `default`、`minecraft_overworld`、`minecraft_the_nether`、`minecraft_the_end` 等占位符。
  2. `dimensionKey`：当前客户端维度注册键（如 `minecraft:overworld`），同时校验 Manifest 顶层 `dimensionKey` 与 `containers.dat` 内每个空间容器的 `levelKey`（`DirectorProjectArchive.java:451-458`）。
  3. `sessionToken`：独立于持久化世界身份的运行时会话令牌，在切档、`WorldIdentifier.clearCache()` 时自动轮换。
  4. 多人服务器无可靠本地存档路径时，`Binding.reliable == false`，直接拒绝打开/另存为世界关联工程包。

---

## 4. 工程包版本兼容策略（ARC-01 / ARC-05）

- 工程包升级至 **Format v2**（`DirectorProjectArchive.FORMAT_VERSION = 2`），新增 `worldIdentity`、`dimensionKey`、`worldDisplayName`、`containerSchemaVersion`、`snapshotNotice`。
- **对旧 Format v1 的显式兼容规则**：
  - `formatVersion < 1` 或 `> 2` → 直接拒绝；
  - `formatVersion == 1` 若缺失可信的 `worldIdentity` 或 `dimensionKey` → **拒绝加载并给出明确迁移提示**（禁止静默将未知来源工程绑定到当前世界，禁止无条件弹窗绕过）。

---

## 5. 工程加载事务架构（ARC-03 / ARC-NEW-03）

`ProjectLoadTransaction` 实现五阶段状态机：

```
PREPARE & VALIDATE（纯只读，零全局副作用）
  ↓
BACKUP（捕获旧 TimelineDTO + 旧容器字节 + 旧恢复上下文/SAVE_GUARD + 磁盘 .tx-bak + pending_switch.json）
  ↓
COMMIT（挂起自动保存 → 内存容器整体替换 → liveModel.commitRestoredState + audioHook → 磁盘 timeline_model.json + containers.dat 协调写入）
  ├─ 全部成功 → FINALIZE（清理 .tx → 解除新存档 SAVE_GUARD → 发布唯一一次 WorldFocusService.onProjectSwitched() 与工作区编辑态清理）
  └─ 任意异常 → ROLLBACK（回滚内存容器、内存时间线、旧恢复上下文、旧 SAVE_GUARD 与两份磁盘主文件；若回滚自身失败则保留 .tx 备份并锁定 SAVE_GUARD）
```

---

## 6. 跨文件提交与异常退出恢复机制（ARC-03）

- 提交磁盘前在 `<world>/director/.tx/` 下原子写入 `timeline_model.json.tx-bak`、`containers.dat.tx-bak` 与 `pending_switch.json`（`status = IN_PROGRESS`）。
- 若写入第一个文件成功、第二个文件失败，立即回滚内存与两份磁盘主文件（`R1-T16` 故障注入实测通过）。
- 若在跨文件提交窗口进程异常退出，下次启动进入 `TimelineModelPersistence.loadFromFile()` 时自动调用 `ProjectLoadTransaction.recoverIncompleteTransaction()` 从 `.tx` 备份恢复原两份主文件（`R1-T17` 实测通过）；若备份损坏则锁定 `SAVE_GUARD` 防止覆写（`R1-T18` 实测通过）。

---

## 7. SAVE_GUARD 与 dirty 状态处理（ARC-04 / ARC-06 / ARC-NEW-01）

- **打开工程前未保存/部分恢复确认**：`ProjectCommandsImpl.handleOpenProjectSelection()` 检测 `timelinePanel.isDirty()` 或 `timelineModel.isRecoveredPartialLoad()`，弹出 ImGui 模态窗口提供：
  - **保存并继续**：检查 `timelineModel.save()` 真实返回值，**保存失败立即中止切换**（`R1-T22` 实测通过）；
  - **不保存 / 保留备份并切换**：经受控协调事务先备份旧主文件再提交，不破坏损坏恢复备份；
  - **取消**：保持原工作区、`dirty` 与 `SAVE_GUARD` 100% 不变（`R1-T21` 实测通过）。
- 仅在合法新工程协调事务全部落盘成功后，才清理旧恢复上下文并解除对应路径 `SAVE_GUARD`（`R1-T20`）；任何加载失败均完整保留原 `dirty` 与 `SAVE_GUARD`（`ARC-T20`）。

---

## 8. 空容器工程替换语义（ARC-02）

- 完整 `.director` 始终 `replaceContainers = true`：即使归档不含 `containers.dat`（且 Manifest 声明 `hasContainers=false, containerCount=0`），提交阶段也会调用 `ContainerPersistence.importFromBytesOrClear(null, containerManager)` 清空内存容器（`loading=true`，不改动世界方块），并在磁盘协调提交阶段**无条件写入空 `containers.dat`**，确保重启进入世界后旧容器不会复活（`R1-T06` / `R1-T07` 实测通过）。
- 独立 `.json` 时间线导入 `replaceContainers = false`，保留当前世界容器域，但强制校验所有 `boundContainerId` 在当前容器域有效，并在状态栏明确告知“仅导入时间线，当前世界容器保持不变”（`R1-T08` / `R1-T09`）。

---

## 9. 文件对话框会话保护（ARC-08）

- `ProjectCommandsImpl.DialogSessionSnapshot` 在弹出原生系统文件框前捕获 `(worldIdentity, dimensionKey, sessionToken, projectRevision, commandSessionId, screenWasDirector)`。
- 回调回到客户端线程后，在 `handleOpenProjectSelection()` / `handleSaveProjectAsSelection()` 以及确认弹窗后的 `executeProjectSwitch()` 中均重新校验该快照与 `VideoExportManager.isExporting()`，拦截切档、新建工程、重连、关开界面、导出中启动的过期回调（`ARC-T21`、`R1-T23` 实测通过）。

---

## 10. 暂存零副作用证明（ARC-NEW-03）

- `TimelineModelPersistence.decodeToStagingStrict()` 通过 `restoreDTOInternal(..., notifyGlobalServices = false)` 在独立暂存 `TimelineModel` 上执行校验，**绝不调用 `WorldFocusService.onProjectSwitched()`、不绑定真实 `TimelineAudioLoadHook`、不修改 `SAVE_GUARD`**。
- `R1-T10` 通过比对 `WorldFocusService.getInstance().currentSessionEpoch()` 前后不变，证实暂存解码零全局副作用；`R1-T32/T33` 证实工作区清理回调仅在正式提交成功后触发一次，失败时不触发。

---

## 11. Manifest 与 ZIP 安全限制（ARC-05 / ARC-07）

- 强制要求 `manifest.json` 存在且非空、`formatVersion` 合法、`timelineSchemaVersion` 与原始 DTO 一致、`trackCount` / `hasContainers` / `containerCount` 与实际解码结果完全一致。
- ZIP 读取严格拒绝：未知条目、目录条目、重复条目、超条目数（默认 16）、超单条目上限（1 / 64 / 256 MiB）、超累计解压上限（**321 MiB = 1 + 64 + 256 MiB**，与合法组合严格相容）。
- 容器严格校验拒绝：重复容器 ID、悬空/自引用/循环父级、无法解析的方块状态名、悬空 `boundContainerId`、同容器多动画片段以及未知演员片段（`R1-T28`、`R1-T31`、`ARC-T12..T16`）。

---

## 12. 保存加载容量对称性（ARC-10）

- `DirectorProjectArchive.saveArchive()` 使用与加载端同一套 `ArchiveLimits`，对称校验 `manifestBytes`、`timelineBytes`、`containerBytes` 及累计解压体积，且 `ContainerPersistence.exportToBytes()` 在压缩前执行 `validateDecodeBudget()`（`R1-T29/T30`、`ARC-T24` 实测通过）。

---

## 13. ARC-01 至 ARC-10 修复状态

| 编号 | 审查项 | 优先级 | 状态 | 关键验证 |
| :--- | :--- | :--- | :--- | :--- |
| ARC-01 | 世界与维度前置校验 | P1 | **FIXED** | `ARC-T02/T03`, `R1-T01..T04` |
| ARC-02 | 空容器整体替换与持久化 | P1 | **FIXED** | `ARC-T04/T05`, `R1-T06..T09` |
| ARC-03 | 工程加载协调事务与回滚 | P0 | **FIXED** | `ARC-T07`, `R1-T10..T18` |
| ARC-04 | 统一恢复上下文与严格校验 | P1 | **FIXED** | `ARC-T09..T11`, `R1-T20/T31` |
| ARC-05 | Manifest 与归档完整性 | P1 | **FIXED** | `ARC-T10/T12..T16`, `R1-T28` |
| ARC-06 | 未保存确认、保存失败中止与 `SAVE_GUARD` | P0 | **FIXED** | `ARC-T19/T20`, `R1-T20..T22` |
| ARC-07 | ZIP 条目/未知条目/累计容量限制 | P2 | **FIXED** | `ARC-T13/T23`, `R1-T29` |
| ARC-08 | 异步文件对话框会话保护 | P1 | **FIXED** | `ARC-T21`, `R1-T23` |
| ARC-09 | 世界关联快照依赖声明与不可解析方块拒绝 | P2 | **FIXED**（按范围：声明+安全拒绝，不开发资产打包） | `DirectorProjectArchive.SNAPSHOT_DEPENDENCY_NOTICE`, `ContainerPersistence.validateArchiveRawEntries` |
| ARC-10 | 保存加载容量与预算对称 | P2 | **FIXED** | `ARC-T24`, `R1-T29/T30` |

---

## 14. ARC-NEW-01 至 ARC-NEW-03 修复状态

| 编号 | 问题 | 状态 |
| :--- | :--- | :--- |
| ARC-NEW-01 | 打开工程忽略 `save()` 失败导致内存与磁盘分裂 | **FIXED**（统一经 `ProjectLoadTransaction` 协调双文件提交与失败回滚） |
| ARC-NEW-02 | 工程切换后未清理拖拽/剪贴板/选中等编辑态 | **FIXED**（复用 `TimelinePanel.onProjectSwitchedCleanup()` → `clearWorkspaceEditingState()`） |
| ARC-NEW-03 | 暂存阶段触发全局 `WorldFocusService.onProjectSwitched()` | **FIXED**（`decodeToStagingStrict` 零全局副作用，`R1-T10` 验证） |

---

## 15. 原有缺陷复现测试转换情况

`Phase2741ArchiveSafetyAuditTest.java` 中全部 10 项原 `[DEFECT REPRODUCTION]` 测试（`ARC-T02`, `T03`, `T04`, `T07`, `T10`, `T12`, `T13`, `T14`, `T15`, `T21`, `T23`）均已完整转换为**修复后的正向安全断言**，未删除任何测试或降低覆盖范围，25/25 全部通过。

---

## 16. 新增测试与真实构建结果

执行命令：`.\gradlew.bat test build --rerun-tasks`

| 指标 | 实测结果 |
| :--- | :--- |
| 构建状态 | **`BUILD SUCCESSFUL`**（耗时 `1m 29s`） |
| 测试套件 (Suites) | **483** |
| 测试总数 (Total) | **2,967** |
| 通过 (Passed) | **2,964** |
| 失败 / 错误 | **0 / 0** |
| 跳过 (Skipped) | **3**（原有 FFmpeg 集成测试） |
| `DirectorProjectArchiveTest` | 2 / 2 通过（0.019s） |
| `Phase2741ArchiveSafetyAuditTest` | 25 / 25 通过（0.356s） |
| `Phase2741ArchiveSafetyFixTest` | 14 / 14 通过（1.149s） |
| `ProjectCommandsArchiveLifecycleTest` | 3 / 3 通过（0.231s） |
| `Phase2741R1PersistenceFixTest`（原有 R1 回归） | 7 / 7 通过（2.329s） |

---

## 17. 冻结模块保护情况

未修改任何冻结模块：B.3 渲染管线、Sodium/Iris 兼容、大型容器虚实方块交接、容器动画算法、容器唯一性与二维拖拽核心、音频 A2 自动拆轨、摄像机插值与硬切、天气/季节/灯光运行时、UX.1 定位算法、视频导出核心、演员系统运行时及 `AutomationKeyframeDTO` 均 **0 修改**。

---

## 18. 真机验收清单

1. **同世界另存为与打开**：世界 A 主世界另存为 `.director` → 修改工程 → 重新打开该 `.director`，确认完整恢复且状态栏显示世界关联快照提示。
2. **世界重命名兼容**：在 Minecraft 存档列表重命名世界 A 后打开原 `.director`，确认因 `world_identity.id` 不变仍可正常打开。
3. **跨世界 / 跨维度拦截**：在世界 B 或世界 A 的下界尝试打开世界 A 主世界的 `.director`，确认前置拒绝且当前世界容器与方块零变化。
4. **空容器替换与重进验证**：有容器的世界打开空容器 `.director` → 退出世界再重进，确认旧容器不会复活。
5. **未保存修改弹窗**：修改时间线后点击打开其他工程 → 分别测试「取消」「不保存」「保存并继续」。
6. **原生文件框会话过期**：弹出文件选择框后先关闭 Director 或切换世界，再点选文件确定，确认旧回调被忽略。

---

## 19. 尚未解决的问题及已知限制

- **多人服务器**：因客户端无可靠持久化世界标识，本版本主动禁用多人环境下的 `.director` 打开/另存为（符合 Task A 第 9 条要求）。
- **外部资产依赖（ARC-09）**：`.director` 定位为世界关联工程快照，不包含世界地形、完整演员资产库及模组/资源包；演员资产持久化将继续按原计划留待演员独立专项处理。
- **Phase 2.7.4.1-R2（序列化容量重构）**：按指令暂缓，未提前展开。
