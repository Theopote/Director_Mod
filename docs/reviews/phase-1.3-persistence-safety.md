# Phase 1.3 — 工程持久化安全与恢复专项

## 1. 修改前 HEAD

审查基线（任务书）：`b736b70dee9781685235b3d72907ad7f0c80f857`

工作区实际起始 HEAD：`8b640812b5d9ab036335d851a15f9412d03461e4`  
（其上已有 Phase 1.2 审查报告提交；本轮仅追加持久化安全改动。）

前置报告：`docs/reviews/phase-1.2-serialization-integrity.md`

本轮是数据安全专项，不是功能扩展。未引入数据库、跨文件 ACID 框架或 Project 聚合根。

## 2. 实际保存与加载调用链

| 入口 | 权威来源 | 线程 | 目标路径 | 世界身份 | 同步/异步 | Dirty | 失败处理 | 可能连锁 |
|------|----------|------|----------|----------|-----------|-------|----------|----------|
| `TimelineModel.markDirty` | TimelineModel | 客户端主线程 | `getTimelineFile()` → `…/director/timeline_model.json` | `WorldIdentifier.getWorldSavePath()`（执行时解析） | 同步；`MIN_SAVE_INTERVAL_MS` 节流 | 节流内调用 `save()` | `save()` 失败则不更新 `lastSaveTime` | 是：`save()` 同时 flush Actor/资产 |
| `TimelineModel.save` | Timeline + Actor + 资产库 | 主线程 | Timeline 文件 + bound Actor 文件 + 资产世界文件 | Timeline 执行时路径；Actor 用 `boundRegistryFile` | 同步 | 恢复态直接拒绝 | 任一失败 → 整体 `false`；不清除恢复 Dirty | 协调多模块 |
| `AutoSaveManager.tick/flushNow` | TimelineModel | 主线程 tick | 同上 | 同上 | 同步 | 仅成功时 `dirty=false` | 失败保留 dirty；节流重试 | 经 `model.save()` |
| `ProjectCommandsImpl.saveProject` | 同上 | UI 主线程 | 同上 | 同上 | 同步 | 恢复态：先 `acknowledgeRecoveredLoad` 再保存 | 日志 + PersistenceSaveStatus | 显式 Save = 覆盖确认 |
| `TimelinePanel.saveNow` | 同上 | UI | 同上 | 同上 | 同步 | 不自动 acknowledge | 关闭兜底；恢复态仍拒绝 | Actor flush |
| `TimelineModelPersistence.saveToFile` | TimelineDTO | 调用方线程 | 显式 Path 或当前世界 | 路径参数 / WorldIdentifier | 同步 | N/A | IO → false；`SAVE_GUARD`；报告 Failure | 无 |
| `TimelineModelPersistence.loadFromFile` | JSON → staging → commit | 调用方 | 当前/显式文件 | 文件所在世界目录 | 同步 | 部分恢复 → `recoveredPartialLoad` + `SAVE_GUARD.loadFailed` | 抛异常；live 不变（AtomicLoad 既有） | 旧 schema 全成功才迁移写回 |
| `ActorRegistryManager.save` | ActorRegistry | 主线程 | `boundRegistryFile` | **绑定创建时路径** | 本轮改为 `saveImmediately`/`flush` | N/A | false + Failure 灯 | 无队列谎报成功 |
| `ActorRegistryManager.scheduleSave` | 快照 | 主线程提交 / 队列线程写 | 提交时 Path | Path 键隔离 | 异步 debounce 1s | N/A | 失败保留 pending，3s 重试 | 仅刻意合并的调用方 |
| `ActorLibrarySaveQueue` | 字符串快照 | 守护线程 | Map 键 = 目标 Path | Path 隔离（测试覆盖 A≠B） | 异步 | N/A | 失败不删 pending | 多世界并发安全 |
| `ContainerPersistence` / CustomModel / Rig / Animation / ActorPath | 各自库 | 各入口 | 世界 `director/` 下独立文件 | WorldIdentifier / 绑定 Path | 多为同步；Path 库有队列 | SAVE_GUARD | PersistenceSaveStatus | 独立根 |

**UI 高频编辑：** `markDirty` 有节流；`AutoSaveManager` 另有间隔。拖动期间不会每帧无限制写盘，但 `markDirty→save` 与 AutoSave 可能叠加调用——两者都走 `save()`，无双写损坏（`AtomicFileWriter` 同路径锁），可能有重复 I/O（产品可接受，未强制合并为单一队列）。

## 3. 保存触发入口与线程模型

- **主线程同步写入：** Timeline、协调 `save()`、多数资产 `saveToWorld`。
- **异步队列：** `ActorLibrarySaveQueue`（ActorRegistry `scheduleSave`、ActorPath）。快照在提交时捕获；写入使用提交时的 `Path`，不回查 `MinecraftClient.world`。
- **不引入**新的通用异步保存框架。

## 4. Dirty 状态与队列行为

| 行为 | 结论 | 证据 |
|------|------|------|
| 高频 markDirty 节流 | 已有 | `MIN_SAVE_INTERVAL_MS` |
| AutoSave 失败保留 dirty | 正确 | `AutoSaveManager.flushNow` |
| 保存期间新编辑 | Timeline 同步快照在 `toDTO` 时捕获；Actor 队列 `flush` 覆盖同 Path 旧快照 | `ActorLibrarySaveQueueTest` |
| 旧快照覆盖新快照 | 同 Path：`flush`/`submit` 后写最新 pending | 既有测试 |
| 退出/关闭重复保存 | `saveNow` + exit `save` 可能重复；原子写安全 | 未强制去重 |
| 部分恢复阻塞 autosave | **本轮 FIXED** | `recoveredPartialLoad` + `SAVE_GUARD` |

## 5. 世界作用域隔离分析

| 模块 | 隔离方式 | 风险 |
|------|----------|------|
| ActorRegistry / ActorPath 队列 | **Path 键 + 快照内容** | 已有回归：失败重试不写入另一世界 |
| Timeline `saveToFile()` 无参 | **执行时** `WorldIdentifier.getWorldSavePath()` | 若存在“延迟 Runnable 仅调无参 save”且世界已切换，理论上可串世界。审计：当前 Timeline 延迟保存主要为 AutoSave/markDirty 同步路径，未见跨 tick 携带旧模型写当前世界的独立任务。 |
| `boundRegistryFile` | load 时绑定 | 正确；切换世界应 `setRegistry`/`clear` 再 load |
| DISCONNECT | `WorldPlaySession.bump`；Director 模式清理 | **未**在 disconnect 强制 flush Timeline（依赖关闭 UI `saveNow` / 用户 Save）。属既有产品行为；记为风险非本轮改断连协议。 |

**结论：** Actor 队列隔离已证实。Timeline 无参路径依赖执行时世界——在现有同步触发模型下可接受；不强制改为全异步绑定路径。

## 6. 单文件写入失败策略

`AtomicFileWriter` / `WorldJsonFile`：

1. 写临时文件 → 可选备份 `.bak` → `ATOMIC_MOVE`（不支持则降级 `REPLACE_EXISTING`）→ 删除临时文件。
2. 同路径 hash 分片锁，并发写串行化。
3. 写入中途失败：原文件保留（测试注入 IOException）。
4. 目录创建失败 / 权限 / JSON 过大：抛 IO，上层 `saveToFile` → false，**不**清 Dirty（AutoSave），**不**报告成功。

验收：失败不删有效原件；不把空工程当失败默认结果；测试调用生产 `AtomicFileWriter` / `saveToFile`。

## 7. 跨文件依赖与失败策略

`TimelineModel.save()` 顺序（本轮）：

1. Timeline JSON  
2. `ActorRegistryManager.saveImmediately()`（**不再**仅 `scheduleSave` 回报成功）  
3. AnimationAsset / CustomRig / CustomModel `saveToWorld`

返回 `timelineOk && actorOk && …`。任一步失败 → 整体 false；已成功写入的文件**不会回滚**（无跨文件事务）。

| 场景 | 策略 | 分类 |
|------|------|------|
| Timeline 成功、Actor 失败 | 整体失败；Actor SAVE_GUARD/灯；用户可重试 | 确认行为；非 ACID |
| Actor 部分损坏加载 | 禁止写回；有效条目可提交；0 有效则不覆盖 | 既有 + Failure 上报补强 |
| 删除演员清轨道 | 调用方 + `saveImmediately` | 既有 |
| 通用跨文件 ACID | **未实现** | 有意移交后续独立方案 |

不建议本轮上数据库；最小修复是协调 flush + 恢复写保护 + 状态灯。

## 8. 恢复工程保护策略

| 结果 | 行为 |
|------|------|
| 正常加载 | `acknowledgeRecoveredLoad`；`SAVE_GUARD.loaded`；旧 schema 可迁移写回 |
| 部分恢复（跳过损坏轨） | `.recovered-tracks-*.json` 备份原 JSON；`markRecoveredPartialLoad`；**拒绝**主文件 overwrite（含 autosave / schema 迁移写回）；`PersistenceSaveStatus` TIMELINE Failure |
| 文件损坏 / 非法 JSON / 不支持 schema | 抛错；live 不变；`SAVE_GUARD.loadFailed`（既有 AtomicLoad） |
| 用户确认覆盖 | **显式** `ProjectCommandsImpl.saveProject` → `acknowledgeRecoveredLoad` 再 `save`；或测试/`acknowledgeRecoveredLoad` API |
| 关闭 UI `saveNow` | **不**自动 acknowledge（避免静默覆盖） |

最小状态：`boolean recoveredPartialLoad`，无大型状态机。

## 9. UUID 与引用完整性检查

| 对象 | 策略 | 本轮 |
|------|------|------|
| Camera / Time / Weather / Season / Path 内相机 KF | `allocateUniqueId`：缺省生成；合法唯一保留；**重复则告警并为后者分配新 UUID**（不静默 Map 覆盖） | **FIXED** + 测试 |
| 合法共享引用（多处引用同一对象） | 不在 keyframe 列表内重复身份；引用字段另论 | 区分保留 |
| 非法 UUID 字符串 | `ParseUtils.uuidOrNull` → 当缺失处理 | 既有 |
| ActorRef / Container 绑定 | 不自动绑第一项；重复 container 拒绝 | 既有 |
| Track UUID | 仍无；无强制需求 | → Phase 1.4 |
| Marker / EntityClip / Light id | 既有路径 | 抽查保留 |

**禁止项遵守：** 未把全部重复 UUID 盲目全部重随机；仅对冲突的**后到者**换新身份并打日志，保留第一个身份以降低引用断裂面。

## 10. 已确认问题及其代码证据

| ID | 优先级 | 证据 | 状态 |
|----|--------|------|------|
| DIR-009-R05 / DIR-010-07 | P1 | 加载层原无重复 KF UUID 检测；`addAutomationKeyframe` 可并存同 id | **FIXED** `allocateUniqueId` |
| DIR-009-R07 / DIR-010-05 | P1 | 部分恢复后 schema 迁移/`save` 可覆盖主文件 | **FIXED** recovered hold + SAVE_GUARD |
| DIR-010-03 Actor `save()` 谎报 | P1 | 原 `save()` 仅 `scheduleSave` 即 true | **FIXED** → `saveImmediately` |
| DIR-009-R06 测试缺口 | P2 | Season/Time/Weather/生产 save 路径断言不足 | **部分 FIXED** 新测试 + 加强 mixedTracks |
| DIR-009-R08 跨文件非事务 | P1 | 多根独立写 | **风险保留**；协调 flush，无 ACID |
| DIR-010-04 Timeline 无参路径 | P1 | 执行时解析世界 | **现有正确/低风险**（同步触发）；未改断连 flush 协议 |
| DIR-010-08 Actor 加载失败仅日志 | P2 | catch 无 Status | **FIXED** reportFailure |

## 11. 已修复问题

1. 部分恢复写保护（`recoveredPartialLoad` + guard + 状态灯）。  
2. 手动 Save 作为覆盖确认；autosave/关闭兜底不静默覆盖。  
3. 重复关键帧 UUID 分配新身份（告警）。  
4. 协调保存强制 ActorRegistry 落盘。  
5. ActorRegistry 加载/解析失败进入 PersistenceSaveStatus。  
6. 生产 `saveToFile(Path)` 测试入口与失败不毁原件回归。

## 12. 未修复问题及原因

| 项 | 原因 |
|----|------|
| 跨文件 ACID / 两阶段提交 | 超出本轮；现有方案用协调 flush + 状态灯；需独立设计 |
| Track 稳定 UUID | 无命令系统强制需求 → Phase 1.4 |
| ActorRef / 真实 Container 绑定完整端到端真机断言 | 单元侧有 container 绑定拒绝测试；完整 Actor 动画片段往返仍薄 → 候选补测 |
| Disconnect 强制 flush 全部模块 | 改生命周期风险高；依赖 UI saveNow；记真机验证 |
| 专用「恢复确认」对话框 | 最小策略：菜单 Save = 确认；未新做 UI 状态机 |

## 13. 新增测试与实际断言

`TimelinePersistenceSafetyTest`：

- `productionSaveToFileThenLoadPreservesCameraKeyframeId` — 生产 `saveToFile` + `loadFromFile`
- `failedSaveDoesNotDestroyCommittedFile` — AtomicFileWriter 注入失败
- `partialRecoveryBlocksPrimaryOverwriteUntilAcknowledged` — 恢复 hold + Status + acknowledge 后可写
- `duplicateCameraKeyframeUuidGetsNewIdentityWithoutSilentReplace`
- `seasonTimeWeatherRoundTripPreservesIdsAndParameters`
- `multipleCameraKeyframesKeepStableOrderAndIds`

另加强 `TimelineSerializationRoundTripTest.mixedTracks…`：Time ticks、Weather 类型、LightTimelineClip 引用、Audio 时间。

保留 Phase 1.2 / AtomicLoad / AtomicFileWriter / ActorLibrarySaveQueue / ActorRegistry 测试。

## 14. 实际构建结果

```text
.\gradlew.bat test build
BUILD SUCCESSFUL in 33s
9 actionable tasks: 5 executed, 4 up-to-date
```

全量 `test` + `build` 通过。未做 Minecraft 真机测试，**不宣称真机通过**。

## 15. Minecraft 真机测试要求

1. 故意损坏一条轨道 JSON：加载后应看到 Timeline 保存灯失败/提示；自动保存不得覆盖主文件；`.recovered-tracks-` 存在；菜单 Save 后才允许覆盖。  
2. 构造重复相机关键帧 UUID 工程：两者均可见且身份不互相覆盖。  
3. 编辑演员后立即切世界：新世界不得出现旧世界 Actor 内容；旧世界文件保持。  
4. 保存中途断权限/占文件：原工程仍可加载；Dirty/灯保持失败态。  
5. 正常工程：Phase 1.2 关键帧 UUID 与 Graph 选择仍稳定。

## 16. Phase 1.4 候选任务

1. 命令系统与 Track/Clip 稳定身份（若撤销/多选需要）。  
2. 跨文件保存编排（清单式 commit / 失败补偿）独立方案。  
3. 恢复工程专用确认 UI（与 Status 灯联动）。  
4. Disconnect/世界切换统一 flush 契约。  
5. ActorRef + 动画片段 + Container 真绑定往返补测。

## 17. 本轮修改文件

| 文件 | 变更 |
|------|------|
| `TimelineModel.java` | recoveredPartialLoad；save 拒绝；acknowledge；协调 Actor flush |
| `TimelineModelPersistence.java` | allocateUniqueId；恢复 hold；saveToFile(Path)；Status |
| `ActorRegistryManager.java` | save → saveImmediately；scheduleSave 分离 |
| `ActorRegistryPersistence.java` | 加载失败 reportFailure |
| `ProjectCommandsImpl.java` | 手动 Save 确认恢复覆盖 |
| `TimelinePersistenceSafetyTest.java` | 新增 |
| `TimelineSerializationRoundTripTest.java` | 断言加强 |
| `phase-1.3-persistence-safety.md` | 本报告 |

## 18. 本轮结束

Phase 1.3 完成。**停止修改**，等待独立验收，**不**自动进入 Phase 1.4。
