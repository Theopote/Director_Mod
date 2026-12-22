# Director Mod — Phase 2.7.4.2-C.0 专项审计报告
## 真实世界恢复、任务所有权与工程交接安全审计（AUDIT ONLY）

---

## 1. 基线提交与审计约束核验

- **仓库**：`Theopote/Director_Mod`
- **基线提交**：`585e73d39e35852bb567715120385f4f0c6dc0e0`
- **前置相关提交**：`d809ab01d33623efd8b9a5bd3cb4c9f057365833`（ActiveProjectArchive + 音频脏标记）、`585e73d39e35852bb567715120385f4f0c6dc0e0`（方式 A 首次 `Ctrl+S` 另存为与未归档工作区提醒）
- **生产代码修改数量**：**`0`**（严格遵守 AUDIT ONLY，仅新增 2 个审计测试类与本审计报告）
- **阶段边界**：完成 C.0 审计后停止，**未进入 C.1**，未提前修改真实方块恢复算法或 UI 工作流。

---

## 2. 真实世界写入入口清单（C0-A）

全仓检索 `setBlockState(`、`server.execute(`、`showContainer(`、`hideContainer(`、`cancelTimelineWorkOnClose` 后，全部修改 Minecraft 真实 `ServerWorld` 方块或调度的生产入口如下：

| # | 类与方法 | 代码位置 | 写入类型 | 所属子系统 |
|---|---|---|---|---|
| W1 | `ContainerVisibilityService.hideBlockAt(...)` | `ContainerVisibilityService.java:1087-1127` (`L1111`) | `world.setBlockState(pos, AIR, BATCH)` | 容器隐藏（`VisibilityTask.HIDE` & `TimelineVisibilityWork`） |
| W2 | `ContainerVisibilityService.restoreBlockEntry(...)` | `ContainerVisibilityService.java:1129-1228` (`L1163, L1185, L1191`) | `world.setBlockState(pos, entry.state / AIR / restore, BATCH)` + BE NBT | 容器显示/释放/时间线追平（`SHOW` / `RESTORE` / `TimelineVisibilityWork`） |
| W3 | `ContainerVisibilityService.clearConfirmedHistoricalSnowOnServer(...)` | `ContainerVisibilityService.java:511-546` (`L529`) | `world.setBlockState(pos, AIR, BATCH)` | 用户确认的历史积雪清理 |
| W4 | `BlockStore.restore(...)` | `BlockStore.java:127` | `world.setBlockState(pos, targetState, BATCH)` | 容器方块同步恢复工具 |
| W5 | `DeleteWorldBlocksCommand.execute(...)` | `DeleteWorldBlocksCommand.java:104` | `world.setBlockState(pos, state, BATCH)` | 编辑命令（受 `busyForWorldDelete` 保护） |
| W6 | `PlaceVoxelCommand.execute(...)` | `PlaceVoxelCommand.java:98` | `world.setBlockState(pos, state, BATCH)` | 体素放置命令 |
| W7 | `SeasonSnowManager` | `SeasonSnowManager.java:1066, 1120, 1129, 1339, 1367, 1415` | `world.setBlockState(..., 3)` via `server.execute` | 季节积雪覆盖/恢复 |
| W8 | `WaterFreezeManager` | `WaterFreezeManager.java:911, 920, 937, 955` | `ownerWorld.setBlockState(..., 3)` | 季节结冰/解冻 |
| W9 | `WorldSnapshotManager.restore(...)` | `WorldSnapshotManager.java:149` | `world.setBlockState(pos, state, 3)` | 退出 DirectorScreen 世界快照恢复 |
| W10 | `WorldFocusService` / `PlayerCameraRecorder` / `ExportCameraChunkStreamer` | `WorldFocusService.java:559`、`PlayerCameraRecorder.java:257`、`ExportCameraChunkStreamer.java:557` | `server.execute(...)`（玩家传送 / 区块预加载，不直接写方块） | 定位 / 录制 / 视频导出 |

> 说明：`BlockVisualStateManager.setBlockState(...)` 与 `CustomModelPreviewRenderer` 仅操作客户端渲染覆盖或展示实体，不修改服务端真实世界方块。

---

## 3. 真实世界任务所有权矩阵（C0-A）

| 入口 / 队列 | 运行线程 | 任务创建者 | 世界/维度归属 | 工程归属（现状） | 容器归属 | 允许取消 | 存在部分执行态 | 结果传播 | 切工程后是否仍可执行 |
|---|---|---|---|---|---|---|---|---|---|
| `VisibilityTask(SHOW)` via `pendingTasks` (`ContainerVisibilityService.java:450-480, 1234-1381`) | Integrated Server 线程（`tick()` `L183`） | `ProjectLoadTransaction.restoreContainersToOriginalWorldState` / `Container` / `ContainerManager` / `TimelineClipBlockController:2704` | 持有 `ServerWorld` 引用；`isForCurrentServerWorld()` (`L1327`) 仅检查 `server.getWorld(key) == world` | **无工程代次（NONE）** | `UUID containerId` | `cancelPendingTasks(id)` (`L1041`) **可被同 UUID 的新任务直接移除** | **是**（分帧 `budget` + `4ms` deadline，`index` 推进） | 仅写 `ContainerVisibilityFeedback` 或 `quarantineManual`；**不回传 `ProjectLoadTransaction`** | **是！旧工程任务会在新工程激活后继续执行，且同 UUID 会与新工程互抢/互删快照** |
| `VisibilityTask(HIDE)` via `pendingTasks` (`L412-448`) | Integrated Server 线程 | `Container` / `ContainerServices.syncLoadedHiddenContainers` / `requestHideAfterIntake` | 同上 | **无工程代次（NONE）** | `UUID containerId` | 同上 | **是** | 同上 | **是** |
| `VisibilityTask(RESTORE)` via `pendingTasks` (`L482-488, 548-565`) | Integrated Server 线程 | 释放方块操作 | 同上 | **无工程代次（NONE）** | `UUID containerId` | 同上 | **是** | 同上 | **是** |
| `TimelineVisibilityWork` via `timelineWork` (`L186-235`, `TimelineVisibilityWork.java`) | Integrated Server 线程（`tick()` `L186`） | `TimelineClipBlockController` → `showContainerBlocksForTimeline` (`L578`) → `submittedTargets` | 每次 tick 通过 `resolveWorld(container)` 解析；通过 `DirectorServices.get().containers().getContainer(id)` 反查 | **无工程代次（NONE）** | `UUID containerId` | `cancelTimelineWorkOnClose()` (`L695`) 可清空 | **是**（Phase 1a/1b/2/3 分帧） | 失败后进 `quarantined` (`L224`) | **是！切工程若同 UUID 存在，`L191` 甚至会查到新工程 B 的 `Container` 对象并用旧工程快照继续写！** |
| `TimelinePreparation` via `preparations` (`L135-151, 598-682`) | Integrated Server 线程 | `prepareContainerForTimeline` (`L591`) / `submittedTargets` (`L160`) | `resolveWorld(container)` | **无工程代次（NONE）** | `UUID containerId` | `cancelTimelineWorkOnClose()` (`L695`) | **是**（分帧扫描世界状态构建 `shown`） | 失败进 `quarantined` (`L147`) | **是！若工程 A 恢复尚未完成，工程 B 的 `TimelinePreparation` (`L665`) 会把工程 A 的半恢复空气误采样为初始状态！** |

---

## 4. 旧工程恢复任务状态转换图（C0-B）

调用链：`ProjectLoadTransaction.execute()` (`L412`) → `restoreContainersToOriginalWorldState(oldContainersSnapshot, replaceContainers)` (`L648-718`) → `visibility.cancelTimelineWorkOnClose()` (`L662`) → 循环 `visibility.showContainer(container)` (`L694`) → `runOnServer(() -> showContainerOnServer(container))` (`L454`) → `enqueueOrRun(createShowTask(...))` (`L479`) → `pendingTasks.addLast(task)` (`L1028`) → `DirectorMod.END_SERVER_TICK` → `ContainerVisibilityService.tick()` (`L183`) → `processPendingTasks(...)` (`L274-309`)。

```mermaid
stateDiagram-v2
    [*] --> QUEUED_ON_SERVER_EXECUTOR : showContainer() -> server.execute()
    QUEUED_ON_SERVER_EXECUTOR --> REJECTED_NO_WORLD_OR_SNAPSHOT : resolveWorld==null 或 store==null (L459/469 -> quarantineManual)
    QUEUED_ON_SERVER_EXECUTOR --> PENDING_IN_QUEUE : enqueueOrRun() -> pendingTasks.addLast() (L1028)
    PENDING_IN_QUEUE --> PARTIALLY_EXECUTED : processPendingTasks() 消耗 budget/4ms deadline (L288)
    PARTIALLY_EXECUTED --> PARTIALLY_EXECUTED : 下一 tick 继续处理 positions/retries
    PARTIALLY_EXECUTED --> WAITING_FOR_CHUNKS : isChunkLoaded==false -> waitingForChunks (L1313, 每20 tick 无限轮询!)
    WAITING_FOR_CHUNKS --> PARTIALLY_EXECUTED : 区块重新加载
    WAITING_FOR_CHUNKS --> DROPPED_ON_SHUTDOWN : SERVER_STOPPING -> clearAll() (L945, 残留半恢复!)
    PARTIALLY_EXECUTED --> CANCELLED_MID_FLIGHT : 同 UUID 新任务调用 cancelPendingTasks(id) (L603/724/1018, 残留半恢复!)
    PARTIALLY_EXECUTED --> COMPLETED_OK : isComplete() && permanentFailures==0 -> finish() 清理 snapshots (L1369)
    PARTIALLY_EXECUTED --> COMPLETED_WITH_FAILURES : isComplete() && permanentFailures>0 -> quarantineManual() (L1363)
    PENDING_IN_QUEUE --> DROPPED_STALE_WORLD : !isForCurrentServerWorld() (L278)
```

### 各类任务的可取消性与收敛策略分类（C0-B）
| 任务状态 | 是否允许直接取消 | 正确处理策略 |
|---|---|---|
| **尚未开始的时间线动画任务**（`submittedTargets` / `preparations` / `timelineWork`） | **允许直接取消** | `QUIESCE A` 阶段立即清空，阻止旧时间线继续产生新的世界写入 |
| **尚未开始的 `VisibilityTask(SHOW)` 恢复任务**（`index == 0`） | **不可静默丢弃** | 必须完成以将旧工程隐藏/拆建中的容器还原为世界原始方块 |
| **已经开始并修改部分真实方块的恢复任务**（`0 < index < size`） | **严禁直接取消！** | 直接取消会永久留下半恢复残缺建筑；必须继续分帧收敛直至完成或进入显式故障恢复态 |
| **等待区块加载的任务**（`waitingForChunks` 非空） | **不可无限等待** | 当前代码 `L1281-1289` 无限每 20 tick 轮询；C.1/C.2 必须增加有界超时/尝试上限，超时后标记受保护的未完成恢复状态并通知用户，不得永久锁死交接屏障 |
| **已完成 / 已失败任务** | 已终结 | `COMPLETED_OK` 释放屏障；`COMPLETED_WITH_FAILURES` 必须将失败状态传播至工程生命周期与 UI（解决 `LC-F02`） |
| **世界已退出（`SERVER_STOPPING`）** | 不可无限阻塞 | `ContainerServices.shutdown()` 当前直接 `clearAll()` 丢弃半恢复任务；需在 C.2 评估有界收尾预算或明确持久化未完成恢复诊断 |

---

## 5. 工程交接调用链与 `COMMITTED` 前后失败语义（C0-E）

### 5.1 当前 `ProjectLoadTransaction.execute()` 实际执行顺序（`ProjectLoadTransaction.java:204-447`）
1. **STAGE 2.5（L233-248）**：检查 `.tx/pending_switch.json`，存在未解决日志则拒绝覆盖。
2. **STAGE 3 BACKUP（L250-302）**：备份旧 `TimelineDTO`、旧容器字节流、磁盘原文件至 `.tx/*.tx-bak`（含长度与 SHA-256），写 `IN_PROGRESS` 日志。
3. **STAGE 4 COMMIT（L304-386）**：
   - `4.1`（L319-323）：`ContainerPersistence.importFromBytesOrClear(...)` 替换内存 `ContainerManager`；
   - `4.2`（L326-330）：`liveModel.commitRestoredState(...)` 替换内存 `TimelineModel`；
   - `4.3`（L333-348）：写入紧凑 `timeline_model.json`（已统一 `toCompactJson`）+ `containers.dat`，然后写入 **`STATUS_COMMITTED`** 不可逆提交标记（`L345-347`）。
   - 此前任意异常进入 `performRollback(...)`（L354），完整回滚内存与磁盘。
4. **STAGE 5 FINALIZE（L388-446，已越过 `COMMITTED` 不可逆边界）**：
   - 解除双域 `SAVE_GUARD`、清理 `.tx`；
   - **L412**：异步提交旧容器恢复 `restoreContainersToOriginalWorldState(oldContainersSnapshot, prepared.replaceContainers())`；
   - **L414**：`TimelineClipBlockController.getInstance().invalidateState()` — **立即允许下一帧新工程 B 开始驱动真实方块！**
   - **L436**：无条件返回 `LoadResult.ok(...)`（即使 `restoreSubmission.status() == FAILED`！）。

### 5.2 `COMMITTED` 前后失败语义与边界声明
- **核心约束**：**一旦磁盘双文件写入成功并落盘 `COMMITTED` 标记，绝不可因为后续真实世界恢复失败而回滚已提交的工程文件！**（否则破坏已冻结的 `COMMITTED` 不可逆原则）。
- **边界声明**：Minecraft 的世界区块持久化（Region/MCA）与 Director 的工程文件事务日志（`.tx/pending_switch.json`）属于**两个独立的持久化域**，Director 的文件事务**不覆盖也不等价于**真实世界方块事务。
- **推荐失败语义（C.2 实施）**：
  - **方案**：将旧工程恢复分为两个清晰态：
    1. **文件事务提交后（`COMMITTED`）→ 进入 `HANDOFF_DRAINING` 运行时屏障态**：新工程 B 的模型和磁盘文件已提交，但在旧工程 A 的真实方块恢复完成前，**冻结新工程 B 对冲突区域的真实世界写入、暂停播放/导出/重复切换**，仅由服务端分帧消费旧工程 A 的恢复任务。
    2. **若恢复全部成功** → 解除 `HANDOFF_DRAINING`，激活工程 B 正常运行（`ACTIVE B`）。
    3. **若恢复部分失败或区块卸载超时** → **绝不回滚已提交的工程 B 文件**，而是进入独立的 **`WORLD_RESTORE_DEGRADED`（运行时恢复保护状态）**：明确记录失败容器/原因、向用户展示明确降级警示（不再返回普通 `LoadResult.ok` 假象），并允许用户手动重试恢复或确认接管。

---

## 6. `LC-F01` 与 `LC-F02` 重新确认结果

| 缺陷 | 级别 | 审计状态 | 代码证据与实测复现 |
|---|---|---|---|
| **LC-F01** | **P0** | **CONFIRMED（源码 + 队列审计测试复现）** | 1) `ContainerVisibilityService.java:50, 583, 603, 1369-1375`：`snapshots`、`submittedTargets`、`timelineWork` 仅按 `UUID` 索引无工程代次；同 UUID 下新工程 `prepareContainerForTimelineOnServer` (`L603`) 会取消旧工程未完成的 `VisibilityTask(SHOW)`，或旧任务 `finish()` (`L1370`) 删除新工程快照。<br>2) `ContainerVisibilityService.java:183-235`：不同 UUID 但坐标重叠时，`pendingTasks`（旧 A 恢复）与 `timelineWork`/`preparations`（新 B 采样/施工）并发交叉写入同一坐标。<br>3) `ContainerVisibilityService.java:1281-1289, 1311-1315`：`waitingForChunks` 无限轮询无超时。<br>4) 见 `Phase2742C0WorldHandoffAuditTest.c0T01_c0T03_*` 与 `c0T11_*`。 |
| **LC-F02** | **P1** | **CONFIRMED（源码 + 生产路径测试复现）** | `ProjectLoadTransaction.java:412-441` 与 `L648-718`：即使 `restoreContainersToOriginalWorldState` 同步返回 `WorldRestoreStatus.FAILED`，`execute()` 仍返回无任何错误/降级标记的 `LoadResult.ok(...)`；且服务端线程异步执行中的 `quarantineManual`（`L471, L1365`）完全没有完成回调传播回工程生命周期。见 `Phase2742C0WorldHandoffAuditTest.c0T16_*`。 |

---

## 7. `C-P01` 至 `C-P05` 与附加项审计结果（C0-F）

| 编号 | 级别 | 结论 | 具体源码位置与触发条件 |
|---|---|---|---|
| **C-P01** | **P1** | **CONFIRMED** | `ProjectCommandsImpl.java:781-796`（`handleSaveProjectAsSelection`）：导出 `.director` 成功后调用 `timelineModel.save()` 与 `ContainerPersistence.saveForCurrentWorld(...)` **未检查返回值**，直接 `timelinePanel.clearDirty()` 并执行 `onSaveSuccessContinuation.run()`。见 `ProjectCommandsC0WorkflowAuditTest.cP01_*`。 |
| **C-P02** | **P0** | **CONFIRMED** | `ProjectCommandsImpl.java:450-454` 与 `L758-776`：打开目标 `source`（如 `B.director`）触发「另存为并继续」时，未将 `source` 传入 `saveProjectAsWithContinuation` 做路径冲突拦截；用户误选 `B.director`（含大小写/规范化/自动补 `.director` 扩展名/符号链接别名）会直接覆盖即将打开的 `B.director`！见 `ProjectCommandsC0WorkflowAuditTest.cP02_*`。 |
| **C-P03** | **P1** | **CONFIRMED** | `ProjectCommandsImpl.java:149-151`（`newProject`）传入 `() -> dialogManager.invokeNewAnimationConfirmCallback()`，仅依赖 `DialogManager` 当前回调，未在 continuation 执行前再次校验 `DialogSessionSnapshot`（世界、维度、会话 Token、工程代次、命令会话 ID）。 |
| **C-P04** | **P1** | **CONFIRMED** | 全局缺少独立的 `archiveDirty` / `lastSyncedArchiveRevision` 状态：`AutoSaveManager` 自动保存世界工作区会清除 `timelinePanel.isDirty()`，或 `performSave()` 中工作区成功但 `.director` 同步失败后，若后续仅检查工作区 `dirty`，切换工程将无法准确提示 `.director` 尚未同步。 |
| **C-P05** | **P2** | **CONFIRMED（需明确策略）** | `ProjectCommandsImpl.java:43-55`（`ActiveProjectArchive.matches`）：Overworld → Nether 时 `matches()` 返回 `false`（防止跨维度误写，安全），但静态 `activeProjectArchive` 未在切维度时清除，返回 Overworld 后会静默重新激活旧绑定（见 `ProjectCommandsC0WorkflowAuditTest.cP05_*`）。建议在 C.3 明确跨维度策略与状态栏提示。 |
| **附加-1** | **P2** | **CONFIRMED** | `ProjectCommandsImpl.java:158-171`（`hasUnsavedArchiveWorkspace`）：仅检查轨道/标记/灯光/容器数量，只修改了工程时长、帧率、入出点、播放速度的工作区会被误判为空工作区。见 `ProjectCommandsC0WorkflowAuditTest.cP05_*`。 |
| **附加-2** | **P2** | **CONFIRMED** | `ProjectCommandsImpl.java:145-155`（`newProject`）：已绑定 `.director` 且存在未保存修改（`dirty == true`）时点击新建，未提供「先保存并新建」按钮。 |
| **附加-3** | **P3** | **CONFIRMED** | `DialogManager.java:582, 588, 796-835` 与 `ProjectCommandsImpl.java` 新增了硬编码中文文案，C.3 应统一收口至 `DirectorLang` / `DirectorI18n`。 |

---

## 8. 工程 A/B 冲突矩阵（C0-T01 ~ C0-T16）

| ID | 场景 | 当前行为 | 竞态 | 破坏真实方块 | 污染新工程 | 自动化条件 | 真机验证 |
|---|---|---|---|---|---|---|---|
| **C0-T01** | A/B 容器 UUID 相同，坐标相同 | 共享 `snapshots.get(uuid)`，新 B `prepare` 取消旧 A 恢复，或旧 A `finish()` 删新 B 快照 | **是** | **可能** | **是** | 生产队列可测（已复现） | **必须** |
| **C0-T02** | A/B 容器 UUID 相同，坐标不同 | 同 C0-T01，`snapshots` 按 UUID 冲突覆盖 | **是** | **可能** | **是** | 生产队列可测 | **必须** |
| **C0-T03** | A/B 容器 UUID 不同，坐标重叠 | `pendingTasks`(A) 与 `timelineWork`/`preparations`(B) 并发读写重叠坐标 | **是** | **是** | **是** | 生产队列可测（已复现） | **必须** |
| **C0-T04** | A/B 容器 UUID 不同，坐标不重叠 | 分帧并发写不同坐标，无坐标冲突但共享 tick 预算 | 低 | 否 | 否 | 生产队列可测 | 建议 |
| **C0-T05** | A 正在建造时打开 B | `cancelTimelineWorkOnClose` 取消 A 施工，再提交 `showContainer(A)`，立即激活 B | **是** | **可能** | **可能** | 模拟/队列可测 | **必须** |
| **C0-T06** | A 正在拆除时打开 B | 同 C0-T05（部分方块已变空气，A 恢复与 B 激活重叠） | **是** | **可能** | **可能** | 模拟/队列可测 | **必须** |
| **C0-T07** | A 暂停于动画中间时打开 B | A 存在活动 `snapshots` 与部分空气方块，切 B 后异步恢复未完成即激活 B | **是** | **可能** | **可能** | 模拟/队列可测 | **必须** |
| **C0-T08** | A 手动隐藏容器后打开 B | `includeManuallyHidden=true` 提交 `showContainer(A)`，恢复未完成即激活 B | **是** | **可能** | **可能** | 模拟/队列可测 | **必须** |
| **C0-T09** | A 恢复过程中立即打开 C | 连续二次提交，A 的 `VisibilityTask` 仍在 `pendingTasks`，B 的快照还未建完又切 C | **是** | **是** | **是** | 生产队列可测 | **必须** |
| **C0-T10** | A 恢复过程中关闭 Director | `DirectorScreen` 调用 `cancelTimelineWorkOnClose()`（不取消 `pendingTasks`），但 `WorldSnapshotManager` 可能同时恢复 | **可能** | **可能** | 否 | 部分可测 | **必须** |
| **C0-T11** | A 恢复过程中退出世界 | `SERVER_STOPPING` → `ContainerServices.shutdown()` → `clearAll()` 直接丢弃剩余 `pendingTasks` | **是** | **是（永久半恢复）** | 否 | 生产队列可测（已复现） | **必须** |
| **C0-T12** | 恢复区域跨区块边界 | 按坐标分批处理，已加载区块立即写，未加载区块进 `waitingForChunks` | 中 | 否（全加载时） | 否 | 需 `MANUAL_REQUIRED` | **必须** |
| **C0-T13** | 恢复过程中区块卸载 | `waitingForChunks` 每 20 tick 无限轮询，任务永不完成 | **是** | 暂留半恢复 | 阻塞交接 | 需 `MANUAL_REQUIRED` | **必须** |
| **C0-T14** | 恢复任务部分执行后失败 | `finish()` 进入 `quarantineManual`，但不通知 `ProjectLoadTransaction` | 否 | 残留部分方块 | 无提示 | 队列/模拟可测 | **必须** |
| **C0-T15** | 工程切换失败后继续播放 A | 提交前失败未触碰真实世界，回滚完整 | 否 | 否 | 否 | 已自动化验证 | 建议 |
| **C0-T16** | 工程提交成功但旧世界恢复失败 | 返回普通 `LoadResult.ok()`，用户无感知（`LC-F02`） | 否 | 残留旧方块 | **是（静默降级）** | 已复现（`c0T16`） | **必须** |

---

## 9. 工程交接屏障方案对比与推荐方案（C0-D）

### 9.1 三种方案对比
| 维度 | 方案 A：纯工程级交接屏障 | 方案 B：按容器/坐标区域写入锁 | 方案 C（推荐）：工程级交接屏障 + 隔离旧恢复批次 |
|---|---|---|---|
| **同 UUID 冲突保护** | 强（旧恢复全部收敛后才允许新工程写入） | 需同时处理 UUID 与坐标，复杂度高 | **强（旧恢复任务持有独立不可变 `BlockStore` 快照，不与新工程共享 `snapshots` map）** |
| **不同 UUID 坐标重叠保护** | 强（全局屏障天然覆盖所有坐标重叠） | 需维护空间索引/区块锁，开销大 | **强（无需空间索引与逐方块锁，零每 tick 全量扫描）** |
| **不阻塞渲染/服务端线程** | 服务端分帧 drain + 客户端轮询/回调通知 | 同左 | **完全非阻塞，复用现有 `4ms / budget` 分帧机制** |
| **大容器性能影响** | 零稳态开销（仅在工程切换期间生效） | 每 tick 写入需查区域归属表 | **零稳态开销，完整保留大型容器分批能力** |
| **复杂度与回归风险** | 低 | 高（易引入死锁、漏解锁、跨维度键错误） | **低且边界最清晰** |

### 9.2 推荐方案（方案 C）：轻量级 `WorldHandoffBarrier` + 独立不可变恢复批次
1. **增加独立归属的 `HandoffRestoreBatch`（在 `ContainerVisibilityService` 内部）**：
   - 当工程切换/重置提交后，`ContainerVisibilityService.beginProjectHandoffRestore(handoffId, oldContainers, includeManuallyHidden, onComplete)` 在服务端线程**一次性原子快照**旧工程需要恢复的容器（把旧 `snapshots.remove(id)` 转移给 `HandoffRestoreBatch` 独占持有，**彻底解除旧恢复任务与 `snapshots` map 的 UUID 耦合**！）。
   - 同时推进 `activeHandoffId`（进入 `HANDOFF_DRAINING` 状态）。
2. **交接屏障门禁（非阻塞、零全局方块锁）**：
   - 在 `HANDOFF_DRAINING` 期间：
     - `ContainerVisibilityService` **拒绝/暂缓**接收新工程的 `showContainerBlocksForTimeline` / `prepareContainerForTimeline` / `hideContainer`；
     - `PlaybackCommandsImpl`、`VideoExportManager.start`、`ProjectCommandsImpl.openProject/newProject/reloadCurrentWorld` 拦截播放、导出与重复切换（提示「正在恢复旧工程世界方块，请稍候…」）；
     - 服务端 `tick()` 照常按现有 `4ms / budget` 分帧消费 `HandoffRestoreBatch`，**绝不阻塞客户端渲染线程，也不阻塞服务端线程**。
3. **有界超时与失败收敛（解决 `LC-F02` 与 `C0-T13`）**：
   - `HandoffRestoreBatch` 对 `waitingForChunks` 增加有界等待上限（例如累计等待超过 N tick 或壁钟超时，如 10 秒），不再无限轮询；
   - 全部恢复完成 → 清除 `HANDOFF_DRAINING`，触发 `TimelineClipBlockController.invalidateState()` 正式激活工程 B；
   - 若出现永久失败或区块等待超时 → 解除 `HANDOFF_DRAINING` 并进入独立 **`WORLD_RESTORE_DEGRADED`** 状态（绝不回滚已 `COMMITTED` 的工程 B 文件），通过状态栏/提示明确告知用户受影响容器并保留重试入口。
   - 若在 `HANDOFF_DRAINING` 期间发生 `SERVER_STOPPING` → 在关闭前给予有界同步收尾预算（如 500ms）尽量完成剩余少量恢复，超出预算则记录明确日志警告。

---

## 10. 预计修改文件与 C.1 / C.2 / C.3 开发边界

| 子阶段 | 核心目标 | 预计修改文件 | 明确不做 |
|---|---|---|---|
| **Phase 2.7.4.2-C.1** | **工程交接屏障实现**（解决 `LC-F01` 核心竞态） | `ContainerVisibilityService.java`、`ProjectLoadTransaction.java`、`ProjectCommandsImpl.java`、`TimelinePanel.java`、`PlaybackCommandsImpl.java` | 不改 B.3 渲染管线、不改容器建拆动画算法、不改 `.director` 格式 |
| **Phase 2.7.4.2-C.2** | **恢复失败、区块卸载超时与降级状态**（解决 `LC-F02`、`C0-T11/T13/T14/T16`） | `ContainerVisibilityService.java`、`ProjectLoadTransaction.java`、`DirectorProjectArchive.java`（仅结果状态字段）、`ContainerServices.java` | 绝不破坏 `COMMITTED` 不可逆回滚边界 |
| **Phase 2.7.4.2-C.3** | **保存工作流加固与交接集成**（解决 `C-P01 ~ C-P05` 及附加项） | `ProjectCommandsImpl.java`、`DialogManager.java`、`TimelinePanel.java`、`DirectorLang.java`（国际化收口） | 不改时间线 Schema v2 / 紧凑序列化 |

---

## 11. 自动化测试统计与全量构建证据

- **新增审计测试类**（严格 AUDIT ONLY，0 生产代码修改）：
  1. `src/test/java/com/director/persistence/Phase2742C0WorldHandoffAuditTest.java`（4 项：`c0T01_c0T03` 生产队列、`c0T11` 生产队列、`c0T16` LC-F02 复现、`c0T15` 提交前失败回滚）
  2. `src/test/java/com/director/ui/commands/impl/ProjectCommandsC0WorkflowAuditTest.java`（3 项：`cP01`、`cP02`、`cP05` 及仅时长判空复现）
- **构建命令**：`.\gradlew.bat test build --rerun-tasks`
- **构建结果**：`BUILD SUCCESSFUL in 4m`
- **JUnit XML 统计**：
  - 测试套件数：`494`
  - 测试总数：`3,044`（较基线 `3,037` 净增 `7` 项审计测试）
  - 通过：`3,041`
  - 失败：`0`
  - 错误：`0`
  - 跳过：`3`（本机 FFmpeg 集成测试）

---

## 12. 真机验收计划（待 C.1 ~ C.3 完成后执行）

1. **重叠坐标工程切换（C0-T01 / C0-T03）**：同一建筑区域制作工程 A（建造动画）与工程 B（不同/相同 UUID 容器），在 A 播放至 50% 时切换打开 B，验证交接屏障期间提示等待、旧建筑完整恢复后 B 才开始接管，无残缺或叠加方块。
2. **快速连切（C0-T09）**：A 恢复中尝试立即打开 C，验证交接期间被安全拦截。
3. **跨区块大容器恢复与中途退档（C0-T11 / C0-T12 / C0-T13）**：万级方块跨区块容器切换时验证分帧恢复不卡死客户端，远离卸载区块时有界超时进入 `WORLD_RESTORE_DEGRADED` 并清晰提示。
4. **链式另存为防覆盖目标（C-P02）**：未归档工程 A 点击打开 `B.director` → 选择「另存为并继续」→ 故意选择 `B.director`（含大小写变体），验证明确拒绝覆盖 `B.director`。

---

## 13. 冻结模块保护证明

- `git status --short` 确认 **0 个 `src/main/java` 文件被修改**，所有已冻结模块（B.3 渲染管线、Sodium/Iris 兼容、容器动画、虚实交接、音频生成、视频导出、对象定位、Schema v2、Archive Format v2、紧凑序列化、自动保存世界归属、COMMITTED 边界、双域恢复保护）100% 保持原样。
