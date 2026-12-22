# Director Mod — Phase 2.7.4.2-A
## 工程生命周期、世界状态隔离与异步任务所有权专项审计报告（AUDIT ONLY）

---

## 1. 审计基线

| 项目 | 值 |
| :--- | :--- |
| 仓库 | `Theopote/Director_Mod` |
| 执行模式 | **AUDIT ONLY**（`src/main` 生产代码修改：`0` 文件） |
| 审计基线 Commit SHA | `f35dd83190681f06bc528cd159831b14ff47f90d`（`perf(timeline): 引入类型感知序列化减少时间线关键帧输出体积`） |
| 重点回溯提交 | `55268fb`（容器原始世界状态恢复）、`dbe1883`（事务恢复与双域写保护）、`5ffc1b1`（Format v2 工程包与原子加载）、`0c93fa3`（异步定位与生命周期失效） |
| 新增审计测试 | `Phase2742LifecycleAuditTest`、`Phase2742AsyncIsolationAuditTest`、`Phase2742WorldRecoveryAuditTest`（共 14 个测试方法，覆盖 `LC-T01 ~ LC-T28`） |
| 冻结模块保护 | Schema v2、Archive Format v2、B.3 渲染管线、容器动画算法、音频/定位/导出/演员核心均 **0 修改** |

---

## 2. 工程生命周期总览

Director 当前存在三个耦合但生命周期边界并不完全对齐的状态域：
1. **持久化状态域**：`timeline_model.json`、`containers.dat`、`.director` 工程包、`.tx/pending_switch.json` + `.tx-bak`、6 个演员库 JSON。已通过 Phase 2.7.4.1-A-R2 建立强事务边界与双域写保护。
2. **运行时状态域**：进程级单例较多（`ContainerManager`、`TimelineAudioController`、`TimelineAudioService`、`TimelineClipBlockController`、`WorldFocusService`、`WorldIdentifier` 缓存等），部分重置动作分散在 `DirectorClient`（网络事件）、`DirectorMod`（服务端事件）、`DirectorScreen.close()`（界面事件）与 `DirectorUIManager.render()`（懒轮询 `WorldIdentifier.hasWorldChanged()`）。
3. **Minecraft 世界状态域**：真实方块修改经 `ContainerVisibilityService` 异步入队到服务端 `pendingTasks` / `timelineWork` 分帧执行；**磁盘事务 `COMMITTED` 仅标志持久化完成，不代表真实世界方块恢复已完成**。

---

## 3. 生命周期入口矩阵（全部 14 个入口）

| # | 入口 | 文件与行号 | 执行线程 | 世界/工程身份来源 | 事务边界 & 异步取消 | 运行时清理 & 异常处理 | 状态 |
|---|---|---|---|---|---|---|---|
| 1 | 打开 `.director` | `ProjectCommandsImpl.java:149-290` → `DirectorProjectArchive.java:272` → `ProjectLoadTransaction.java:178` | 后台守护线程选择 → Client 线程提交 → Server 线程异步恢复方块 | `ProjectWorldBinding` + `DialogSessionSnapshot` + `projectRevision` | 五阶段协调事务 + `COMMITTED` 标记；旧任务在 `FINALIZE` 取消并异步 `showContainer` | 复用 `TimelinePanel.onProjectSwitchedCleanup()`；失败回滚双域 | **CONFIRMED** (`LC-F01`, `LC-F02`, `LC-F08`) |
| 2 | 打开独立 `.json` | `ProjectCommandsImpl.java:149-290` → `DirectorProjectArchive.java:475` | 同上 | 校验当前容器域存在性；保留旧容器 | 走 `ProjectLoadTransaction`（`replaceContainers=false`） | `FINALIZE` 仅恢复非手动隐藏容器快照 | **PASS**（受 `LC-F02`/`LC-F08` 附带影响） |
| 3 | 新建工程 | `TimelinePanel.java:596-615` → `TimelineModel.resetToEmpty()` | Client 线程 → Server 异步恢复 | `recoveredTimelineFile` / `getTimelineFileForGuard()` | 磁盘事务 `.pre-reset.bak` + `hasUnresolvedTransaction` 拦截 | `restoreContainersToOriginalWorldState` + `clearWorkspaceEditingState` + 可选 `containers.clear()` | **PASS** |
| 4 | 重新加载当前世界 | `ProjectCommandsImpl.java:129-146` → `TimelineModel.reload()` | Client 线程 | `WorldIdentifier` | **无** `isExporting` 检查、**无**未保存确认、**未**重载 `ContainerPersistence`、**未**恢复世界方块 | 调用 `onProjectSwitchedCleanup()` | **CONFIRMED** (`LC-F04`) |
| 5 | 关闭 `DirectorScreen` | `DirectorScreen.java:525-636` | Client 线程 → Server 异步恢复 | `recordingWorldChanged` 标志 | 先 `persistWorkspaceBeforeShutdown()`，再 `restoreContainersToOriginalWorldState(..., false)` | 清理时间/天气/季节/相机/渲染/输入上下文 | **PASS**（真机异步完成需 `MANUAL_REQUIRED`） |
| 6 | 重新打开 Director | `DirectorClient.java:305-309` → `DirectorUIManager` 构造 | Client 线程 | `WorldIdentifier.getCurrentWorldId()` | 重建面板、同步加载布局与时间线 | 若世界未变则复用既有内存模型 | **PASS** |
| 7 | 世界断开连接 (`DISCONNECT`) | `DirectorClient.java:126-177` | Client 线程 | `WorldPlaySession.bump()` | 取消导出、停用选区、清动画/渲染/演员预览与季节 | **未**调用 `WorldIdentifier.clearCache()`、**未**轮换 `ProjectWorldBinding.sessionToken`、**未**停止 `TimelineAudioController` | **CONFIRMED** (`LC-F05`) |
| 8 | 进入其他世界 (`JOIN` / `SERVER_STARTED`) | `DirectorMod.java:323-330`（Server）+ `DirectorUIManager.java:813-835`（Client 渲染懒检测） | Server 线程加载容器；Client 渲染线程懒重载时间线 | `WorldIdentifier.hasWorldChanged()` | Server 启动先跑 `loadForCurrentWorldIfChanged` + `ContainerServices.init` | 若不打开 Director UI，Client 内存时间线不会切换，与新世界 `ContainerManager` 错位 | **CONFIRMED** (`LC-F06`) |
| 9 | 切换维度 | `WorldIdentifier.java:56, 102-104`（无独立事件监听） | Client / Server | `ProjectWorldBinding` 在打开工程包时校验 `dimensionKey` | 工程包/对话框校验拒绝跨维度 ✅；但运行时切维度无主动事件清理高亮或预览 | `WorldFocusHighlightOverlay` 仅按维度过滤显示 | **CONFIRMED** (`LC-F07`, P2) |
| 10 | 客户端关闭 (`CLIENT_STOPPING`) | `DirectorClient.java:182-212` + `DirectorMod.java:333-339` (`SERVER_STOPPING`) | Client / Server | `WorldPlaySession.bump()` | 取消导出、释放 GPU 缓冲、`flushPendingAutoSave`、`ContainerServices.shutdown()`、关闭线程池 | `ContainerVisibilityService.clearAll()` | **PASS** |
| 11 | 工程加载失败 | `DirectorProjectArchive.java:286-297` / `ProjectLoadTransaction.java:346-375` | Client 线程 | 预校验失败不入事务；提交失败回滚 | 回滚内存+磁盘+恢复上下文+`SAVE_GUARD`+`invalidateState()` | 保留原 dirty、编辑态与世界方块 | **PASS** |
| 12 | 文件选择取消 | `ProjectCommandsImpl.java:203-205, 360-362` | 后台线程 → Client 线程 | 释放 `FILE_DIALOG_OPEN` 后早退 | 零副作用 | 零副作用 | **PASS** |
| 13 | 自动保存与工程切换竞态 | `AutoSaveManager.java:26-62`（Client）+ `ContainerPersistence.java:366-382`（Server） | Client 渲染帧 / Server tick | **无**绑定 `worldSavePath` 或 `isTransactionActive()` 守卫 | `pendingAutoSave` 全局布尔跨世界切换时可能把世界 A 容器刷进世界 B | 竞态高危 | **CONFIRMED** (`LC-F03`, P0) |
| 14 | 导出期间工程/世界切换 | `ProjectCommandsImpl.java:151, 206, 252, 322, 363` + `DirectorClient.java:132` | Client / Export worker | `VideoExportManager.isExporting()` | 导出期间拦截打开/另存为；断连立即 `requestCancel()` | `VideoExportManager.java:260-347` 释放所有锁并尝试恢复 | **PASS** |

---

## 4. 异步任务所有权矩阵（A/B/C 分类）

- **A 类**：纯计算/只读任务，可直接丢弃；
- **B 类**：已产生真实世界副作用，必须完成或补偿，不能简单 `Future.cancel()`；
- **C 类**：必须等待事务或句柄完成才能释放的资源任务。

| 任务名称 | 类别 | 创建入口 | 执行线程 | 捕获数据 | 目标世界/工程校验 | 取消/失效机制 | 失败处理与风险 |
|---|---|---|---|---|---|---|---|
| `ContainerVisibilityService.pendingTasks` (`SHOW`/`HIDE`/`RESTORE`) | **B** | `showContainer()` / `hideContainer()` (`ContainerVisibilityService.java:412, 450`) | Server tick (`END_SERVER_TICK`) | `Container`, `ServerWorld`, `BlockStore` | 仅检查 `isForCurrentServerWorld()`，**无 `projectEpoch` 或坐标冲突保护** | 仅按同 UUID 取消 `cancelPendingTasks(id)` | **CONFIRMED P0 (`LC-F01`)**：跨工程同 UUID 或重叠坐标会被旧恢复任务覆盖 |
| `ContainerVisibilityService.timelineWork` | **B** | `showContainerBlocksForTimeline()` (`L578`) | Server tick | `containerId`, `LongSet target` | 每次 tick 查全局 `containers().getContainer(id)` | `cancelTimelineWorkOnClose()` | 切换工程时已取消；但与 `pendingTasks` 之间无跨工程代次屏障 |
| `ContainerPersistence.tickAutoSave` | **C** | `requestAutoSave()` (`ContainerPersistence.java:354`) → `DirectorMod.java:346` | Server tick | 无（仅全局 `pendingAutoSave` 标志） | **动态读取 `WorldIdentifier.getWorldSavePath()`，未绑定来源世界与事务锁** | 仅检查 `loading` | **CONFIRMED P0 (`LC-F03`)**：切档瞬间可把旧世界内存容器写入新世界 |
| `AutoSaveManager.tick` | **C** | `TimelinePanel` 渲染帧 (`AutoSaveManager.java:26`) | Client 线程 | `TimelineModel`, `dirty` | 受 `SAVE_GUARD` 保护，但未检查 `isTransactionActive()` / `isExporting()` | 无显式事务暂停钩子 | **POTENTIAL / 并入 `LC-F03`** |
| `ActorLibrarySaveQueue` | **C** | `ActorRegistryPersistence` 等 (`ActorLibrarySaveQueue.java:34`) | 守护 `ScheduledExecutorService` | `Map<Path, String>`（已按显式 `Path` 隔离） | 目标 `Path` 在提交时已捕获 ✅ | 重试退避 3s | `PASS`（按显式路径隔离，不会跨世界错写） |
| 原生文件对话框线程 (`TinyFileDialogs`) | **A** | `ProjectCommandsImpl.openProject / saveProjectAs` (`L169, L340`) | 独立守护线程 → `client.execute` | `DialogSessionSnapshot` | 回调校验 `worldIdentity + dimensionKey + sessionToken + projectRevision + screen` | `FILE_DIALOG_OPEN` + 快照失效 | `PASS`（但受 `LC-F05` 同世界重连未轮换 `sessionToken` 影响） |
| `WorldFocusService` 异步定位 | **B** | `WorldFocusService.java:559, 599` | `server.execute` → `client.execute` | `requestId`, `sessionEpoch` | 服务端与客户端双向校验 `isRequestStillValid(requestId, expectedEpoch)` | `onProjectSwitched()` / `onWorldChangedOrDeactivated()` 递增 `sessionEpoch` | `PASS`（`LC-T22` 实测通过） |
| `VideoExportManager` 导出线程 | **C** | `VideoExportManager.java:196` | `Director-VideoExport` 守护线程 → `client.execute` | `ExportTimelineSnapshot`（冻结快照） | 导出期间锁定编辑与工程切换；断连调用 `requestCancel()` | `AtomicBoolean cancelRequested` | `PASS`（`finally` 释放全部锁与离屏缓冲） |
| `SelectionRenderer` / `MagicWandTool` / `SelectionBatchProcessor` | **A** | 选区工具交互 | 独立线程池 → `client.execute` | 选区几何数据 | `DirectorMod.cleanupThreadPools()` 在 `SERVER_STOPPING` 关闭 | 断连时 `deactivateCurrentTool` | `POTENTIAL`（关闭服务端后线程池 `shutdown`，同进程再开新单人世界需确认是否重建线程池） |
| `DirectorRuntimeResourcePack` 重载防抖 | **A** | `DirectorRuntimeResourcePack.java:33, 184` | `ScheduledExecutorService` → `client.execute` | 资源包路径 | 无世界绑定 | 防抖合并 | `POTENTIAL`（仅演员自定义模型，不修改本阶段） |

---

## 5. 运行时状态所有权矩阵（19 项状态）

| # | 运行时状态 | 归属级别 | 跨工程切换是否清理 | 跨世界切换/断连是否清理 | 审计结论 |
|---|---|---|---|---|---|
| 1 | `TimelineModel`（轨道/片段/灯光/标记） | **PROJECT** | ✅ `commitRestoredState` | ⚠️ 仅在打开 Director UI 渲染时懒重载 (`LC-F06`) | **CONFIRMED** (`LC-F06`) |
| 2 | 播放状态与播放位置 (`playing`, `currentTime`) | **PROJECT** | ✅ `playing=false` + 恢复 `currentTime` | ⚠️ 依赖懒重载 | **PASS / 随 #1** |
| 3 | `TimelineClipBlockController` | **PROJECT** | ✅ `invalidateState()` | ✅ `DISCONNECT` 调 `clearAllCachesForSessionReset()` | **PASS** |
| 4 | `ContainerVisibilityService` 时间线任务 | **WORLD / TASK** | ✅ `cancelTimelineWorkOnClose()` | ✅ `SERVER_STOPPING` 调 `clearAll()` | **PASS** |
| 5 | `ContainerVisibilityService.pendingTasks` 恢复队列 | **WORLD / TASK** | ❌ 无 `projectEpoch` 与重叠坐标保护 (`LC-F01`) | ✅ `isForCurrentServerWorld()` + `clearAll()` | **CONFIRMED P0** (`LC-F01`) |
| 6 | 虚拟方块渲染缓存 (`WholeContainerRenderSections` / `BlockVisualStateManager`) | **WORLD / PROJECT** | ✅ `clearOverridesFor` + `finishFrame` | ✅ `DISCONNECT` 重置 | **PASS** |
| 7 | 演员与临时实体 (`ActorRuntimeController`) | **WORLD / PROJECT** | ⚠️ 仅清选中与编辑态，依赖 `TimelineModel` 结构事件 | ✅ `DISCONNECT` / `CLIENT_STOPPING` 调 `clearWorldPreviews()` | **POTENTIAL**（演员专项另行处理） |
| 8 | 灯光与体素图形缓存 (`PointLightRuntime` / `Voxel`) | **PROJECT** | ✅ 监听 `TimelineModel` 变更 | ✅ 随模型切换失效 | **PASS** |
| 9 | 相机控制状态 (`TimelineCameraController` / `PlayerCameraRecorder`) | **SESSION / PROJECT** | ✅ 随播放停止释放 | ✅ `DISCONNECT` + `DirectorScreen.close()` 清理 | **PASS** |
| 10 | 音频播放采样器 (`TimelineAudioController`) | **PROJECT** | ✅ 监听 `project_restored` 重建 (`LC-T23`) | ❌ `DISCONNECT` 未显式停止/解绑 (`LC-F05`) | **CONFIRMED** (`LC-F05`) |
| 11 | 自动生成音频链接 (`TimelineAudioService`) | **PROJECT** | ✅ `audioHook.setTimelineModel(liveModel)` 重建 | ⚠️ 依赖懒重载 | **PASS / 随 #1** |
| 12 | Undo / Redo 历史 (`TimelineCommandHistory`) | **PROJECT** | ✅ 监听 `project_restored` 清空 (`LC-T25`) | ✅ 监听 `timeline_reset` 清空 | **PASS** |
| 13 | Clipboard（剪贴板） | **PROJECT** | ✅ `onProjectSwitchedCleanup()` 清空 | ✅ `reloadForCurrentWorld` 清空 | **PASS** |
| 14 | 当前选中对象（时间线/容器/演员） | **PROJECT** | ✅ `commitRestoredState` + `clearWorkspaceEditingState` | ✅ 清空 | **PASS** |
| 15 | 拖拽临时状态 | **SESSION** | ✅ `cancelInteraction()` | ✅ 界面关闭销毁 | **PASS** |
| 16 | 世界定位高亮 (`WorldFocusService` / `HighlightOverlay`) | **PROJECT / SESSION** | ✅ `onProjectSwitched()` | ✅ `onClientDisconnect()` 调 `onWorldChangedOrDeactivated()` | **PASS** |
| 17 | 自动保存脏状态 (`AutoSaveManager` / `pendingAutoSave`) | **PROJECT / WORLD** | ✅ 成功后清 `dirty`；❌ `pendingAutoSave` 未绑世界 (`LC-F03`) | ❌ `pendingAutoSave` 跨世界未清空 (`LC-F03`) | **CONFIRMED P0** (`LC-F03`) |
| 18 | 持久化写保护 (`SAVE_GUARD` / `TRANSACTION_RECOVERY_BLOCKED`) | **WORLD**（按路径隔离） | ✅ 成功后解除；失败保留 | ✅ 按 `Path` 隔离不污染他世界 | **PASS** |
| 19 | 视频导出状态 (`VideoExportManager`) | **TASK / SESSION** | ✅ 导出中禁止切换 | ✅ `DISCONNECT` 立即 `requestCancel()` | **PASS** |

---

## 6. 世界恢复与事务边界分析（重点回溯 `55268fb` / `dbe1883`）

1. **`COMMITTED` 前后边界**：`ProjectLoadTransaction.java:338-415` 正确区分了不可逆提交边界；提交前失败完整回滚内存与双域磁盘且零世界方块提前变更 ✅。
2. **提交后恢复失败被静默吞掉（`LC-F02`）**：`ProjectLoadTransaction.java:381-409` 获取 `WorldRestoreSubmission restoreSubmission`，但当 `restoreSubmission.status() == WorldRestoreStatus.FAILED` 时仅记录日志，仍返回 `LoadResult.ok(...)`，用户无法感知旧容器原始方块恢复失败。
3. **旧容器异步恢复与新工程激活并发竞态（`LC-F01`）**：`FINALIZE` 提交 `showContainer(oldContainer)` 后立即返回激活工程 B；若新旧工程存在同 UUID 或重叠空间坐标，服务端 `processPendingTasks`（在 `timelineWork` 之前执行）会让旧工程 A 的 `SHOW` 任务直接覆盖工程 B 的方块或取消工程 B 的新动画目标。
4. **恢复任务捕获快照安全性**：`oldContainersSnapshot` 在 `BACKUP` 阶段捕获了旧 `Container` 对象引用列表（未重读全局 `ContainerManager`），且 `ContainerVisibilityService.showContainerOnServer` 使用 `snapshots.get(container.getId())` 与 `container.getLevelKey()` 定位 `ServerWorld`（不依赖客户端 `MinecraftClient.world`）✅。但当新旧工程共享同一 `UUID` 时，`snapshots` 以 `UUID` 为键会发生键冲突！
5. **用户手动隐藏保护**：`DirectorScreen.close()` 与 `TimelinePanel.resetWorkspace(false)` 传入 `includeManuallyHidden = false`，仅恢复 `hasSnapshot(c) && !c.isHidden()` 的时间线临时快照，保护了手动隐藏容器 ✅（真机视觉需 `MANUAL_REQUIRED`）。

---

## 7. 已确认缺陷清单（CONFIRMED）

| 缺陷编号 | 严重等级 | 文件路径与行号 | 根本原因与复现证据 | 最小修复建议（留待 Phase 2.7.4.2-B） | 涉及冻结模块 |
|---|---|---|---|---|---|
| **LC-F01** | **P0** | `ProjectLoadTransaction.java:381-383`, `ContainerVisibilityService.java:183, 274-309, 450-480, 1016-1033` | 工程 A→B 切换后，旧工程 A 的异步 `showContainer` 任务与新工程 B 并发运行；`VisibilityTask` 无 `projectEpoch` 与坐标排他检查，且同 UUID 会在 `snapshots`/`enqueueOrRun` 中冲突覆盖新工程 B 状态（源码确认 + `LC-T17/T18` 分析；真实世界方块竞态 `MANUAL_REQUIRED`） | 为 `ProjectLoadTransaction` 切换增加轻量 `projectEpoch` 屏障，或对即将被工程 B 接管的同 UUID / 重叠坐标先处理交接顺序，避免旧 `SHOW` 任务覆盖新工程 B 控制区域 | 需极小公开接口协调 `ContainerVisibilityService`（不动方块交接算法） |
| **LC-F02** | **P1** | `ProjectLoadTransaction.java:381-409` | `FINALIZE` 中 `WorldRestoreSubmission.status() == FAILED` 未向用户提示，直接返回成功状态 | 在 `LoadResult` 或状态栏显式透出 `worldRestoreFailed` 警告提示，不掩盖世界恢复异常 | 无 |
| **LC-F03** | **P0** | `ContainerPersistence.java:54, 354-382`, `DirectorMod.java:346`, `AutoSaveManager.java:26-62` | `ContainerPersistence.pendingAutoSave` 为无世界归属的全局布尔；`LC-T12` 自动化实测复现：在世界 A 修改容器后切至世界 B，`flushPendingAutoSave()` 将世界 A 容器写入世界 B 的 `containers.dat`！且 `tickAutoSave` / `AutoSaveManager.tick` 未检查 `ProjectLoadTransaction.isTransactionActive()` | 将 `pendingAutoSave` 绑定为 `pendingAutoSaveWorldFile`（捕获请求时的目标路径，切档不匹配直接丢弃），并在 `tickAutoSave` / `AutoSaveManager.tick` 中跳过 `isTransactionActive()` / `isExporting()` | 无 |
| **LC-F04** | **P1** | `ProjectCommandsImpl.java:129-146` | `reloadCurrentWorld()` 缺少 `isExporting()` 检查、缺少未保存修改确认、未重载 `ContainerPersistence`、未调用 `restoreContainersToOriginalWorldState` | 补齐导出守卫、未保存确认、容器重载与时间线临时方块恢复 | 无 |
| **LC-F05** | **P1** | `DirectorClient.java:126-177` | `DISCONNECT` 仅调 `WorldPlaySession.bump()`，未调用 `WorldIdentifier.clearCache()`、未轮换 `ProjectWorldBinding.sessionToken`（`LC-T10` 自动化复现），也未解绑/停止 `TimelineAudioController` | 在 `DISCONNECT` 显式调用 `WorldIdentifier.clearCache()`（自动轮换 `sessionToken`）与 `TimelineAudioController.getInstance().setTimelineModel(null)` | 无 |
| **LC-F06** | **P1** | `DirectorUIManager.java:813-835`, `TimelineModel.java:519-552` | 世界切换重载时间线仅在打开 Director UI 渲染时懒触发，未在 `JOIN`/`DISCONNECT` 同步清理，导致不打开 UI 时内存时间线与已重载的新世界 `ContainerManager` 错位；且 `reloadForCurrentWorld` 未通知 `WorldFocusService` | 在 `DISCONNECT` 清理旧内存时间线或在 `JOIN` 统一协调重载，并补齐 `WorldFocusService.onProjectSwitched()` | 无 |
| **LC-F07** | **P2** | `DirectorClient.java:126-273`, `WorldIdentifier.java:56` | 运行时跨维度传送无独立事件钩子主动失效高亮/预览态（工程包加载与文件对话框已通过 `ProjectWorldBinding.dimensionKey` 保护） | 在客户端 tick 检测维度变化时调用 `WorldFocusService.getInstance().onWorldChangedOrDeactivated()` | 无 |
| **LC-F08** | **P2** | `ProjectLoadTransaction.java:45, 336` | `ProjectLoadTransaction` 磁盘提交仍使用自身 `GSON.toJson(...)` 而非 Phase 2.7.4.1-R2 的 `TimelineModelPersistence.toCompactJson(...)`（`lcF08` 自动化复现）；含 80,000+ 音频事件的合法 `.director` 切换落盘时可能误触 64 MiB 上限 | 将 `ProjectLoadTransaction.java:336` 改为 `TimelineModelPersistence.toCompactJson(...)` | 无 |

---

## 8. 潜在风险（POTENTIAL）

1. **`DirectorMod.cleanupThreadPools()`（`DirectorMod.java:357-375`）**：`SERVER_STOPPING` 关闭 `SelectionBatchProcessor` / `LassoSelectTask` 线程池；单人游戏退出存档后在同一客户端进程进入新存档，需核实这两个线程池是否会在下次使用时安全重建，否则可能抛 `RejectedExecutionException`。
2. **`ActorRuntimeController` 跨工程实体清理**：当前切换工程依赖 `TimelineModel` 结构事件更新演员实体，留待演员独立专项与 Phase 2.7.4.2-B 联动确认。

---

## 9. 自动化测试与构建结果

执行命令：`.\gradlew.bat test build --rerun-tasks`

| 指标 | 实测结果 |
| :--- | :--- |
| 构建状态 | **`BUILD SUCCESSFUL`**（耗时 `2m 4s`） |
| 测试套件 (Suites) | **489** |
| 测试总数 (Total) | **3,008** |
| 通过 (Passed) | **3,005** |
| 失败 / 错误 | **0 / 0** |
| 跳过 (Skipped) | **3**（原有 FFmpeg 集成测试） |
| 新增审计测试总数 | **14 个测试方法**（覆盖 `LC-T01 ~ LC-T28`，其中 **3 项明确为 `[DEFECT REPRODUCTION]`**：`LC-T10/LC-F05`、`LC-T12/LC-F03`、`LC-F08`） |
| `src/main` 改动 | **0 文件**（严格遵守 AUDIT ONLY） |

### 场景矩阵（`LC-T01 ~ LC-T28`）

| 场景 ID | 审计结论 | 覆盖测试 / 证据 |
|---|---|---|
| `LC-T01 ~ LC-T05`, `LC-T06 ~ LC-T08`, `LC-T25`, `LC-T27` | **PASS** | `Phase2742LifecycleAuditTest` + 既有 `ProjectCommandsArchiveLifecycleTest` |
| `LC-T09`, `LC-T11` | **PASS**（归档与对话框层面）；运行时切维见 `LC-F07` | `Phase2742LifecycleAuditTest` |
| `LC-T10` | **CONFIRMED** (`LC-F05`) | `Phase2742LifecycleAuditTest.lcT09_lcT10_lcT11` 复现 `sessionToken` 未轮换 |
| `LC-T12` | **CONFIRMED** (`LC-F03`, **P0**) | `Phase2742AsyncIsolationAuditTest.lcT12` 复现跨世界容器自动保存串档 |
| `LC-T13`, `LC-T22`, `LC-T23`, `LC-T24`, `LC-T28` | **PASS** | `Phase2742AsyncIsolationAuditTest` |
| `LC-T14`, `LC-T15`, `LC-T16`, `LC-T19`, `LC-T26` | **CONFIRMED** (`LC-F01` P0, `LC-F02` P1) / **MANUAL_REQUIRED**（真实 ServerWorld 竞态） | 源码证据 + `Phase2742WorldRecoveryAuditTest` |
| `LC-T17`, `LC-T18`, `LC-T20`, `LC-T21` | 内存/幂等 **PASS**；真实世界重叠方块竞态 **CONFIRMED** (`LC-F01`) / **MANUAL_REQUIRED** | `Phase2742WorldRecoveryAuditTest` |

---

## 10. 真机测试需求（MANUAL_REQUIRED）

1. **大型容器建造/拆除中途连续切工程（`LC-T14 ~ LC-T18`）**：构造同坐标重叠容器的工程 A 与工程 B，在工程 A 建造 50% 时切换工程 B 并立即播放工程 B 动画，验证旧工程 A 的异步 `SHOW` 任务是否覆盖工程 B 的方块。
2. **退出单人世界再进入同一世界（`LC-T10`）**：验证选区工具线程池、音频播放、旧文件对话框与世界方块状态。
3. **跨世界快速切换（`LC-T09`, `LC-T12`）**：在世界 A 修改容器后 1 秒内退出并进入世界 B，确认世界 B 的 `containers.dat` 不被世界 A 数据污染。
4. **手动隐藏容器保护（`LC-T21`）**：手动隐藏容器 X，时间线隐藏容器 Y，关闭 Director 验证 X 保持隐藏、Y 还原为原始方块。

---

## 11. Phase 2.7.4.2-B 最小修复建议

建议按优先级在 **Phase 2.7.4.2-B** 实施定点修复（不动 B.3 渲染管线与方块交接算法）：
1. **P0 — 修复 `LC-F03`**：将 `ContainerPersistence.pendingAutoSave` 绑定至来源 `Path`（切档即丢弃过期请求），并在 `tickAutoSave` 与 `AutoSaveManager.tick` 增加 `!ProjectLoadTransaction.isTransactionActive()` 与 `!VideoExportManager.getInstance().isExporting()` 守卫。
2. **P0 — 修复 `LC-F01`**：为 `ContainerVisibilityService` 的 `pendingTasks` 与 `ProjectLoadTransaction` 切换建立轻量代次/重叠过滤机制，避免旧工程 A 的异步恢复任务在工程 B 激活后覆盖同 UUID 或重叠坐标方块。
3. **P1 — 修复 `LC-F02`, `LC-F04`, `LC-F05`, `LC-F06`**：透出 `WorldRestoreStatus.FAILED` 提示；补齐 `reloadCurrentWorld()` 守卫与容器/世界恢复；在 `DISCONNECT` 清理 `WorldIdentifier.clearCache()` 与 `TimelineAudioController`；消除 `DirectorUIManager.render()` 懒重载带来的跨世界内存时间线错位。
4. **P2 — 修复 `LC-F07`, `LC-F08`**：补齐维度切换高亮失效与 `ProjectLoadTransaction.java:336` 改用 `TimelineModelPersistence.toCompactJson()`。

---

## 12. 是否需要进一步拆分专项

建议保持原定路线，**无需再细分更多子阶段**：
- **Phase 2.7.4.2-B** 集中修复 `LC-F03`、`LC-F05`、`LC-F06`、`LC-F04`、`LC-F07`、`LC-F08`（世界隔离、自动保存归属、断连清理与事务序列化一致性）；
- **Phase 2.7.4.2-C** 集中处理 `LC-F01`、`LC-F02`（跨工程同 UUID/重叠坐标的异步方块恢复协调与失败反馈）及真机验收。

---

*本轮严格遵守 AUDIT ONLY 约束，`src/main` 生产代码修改为 0 文件。现已停止，等待代码复核与 Phase 2.7.4.2-B 修复授权。*
