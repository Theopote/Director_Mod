# Director Phase 2.7.4.1 — 时间线持久化与数据完整性专项审查报告

## 1. 实际审查基线

- **审查基线 Commit SHA**：`0c93fa37a9621648fb4b4593b926809d9f21152c`
- **前置阶段状态**：Phase UX.1 与 UX.1-R1 已通过真机验收并进入冻结范围。
- **审查模式**：**AUDIT ONLY**（零生产代码修改；新增独立审计测试 `Phase2741TimelinePersistenceAuditTest` 并执行全量构建验证）。

---

## 2. 持久化模块结构

| 模块 / 文件 | 职责 |
|---|---|
| `com.director.timeline.persistence.TimelineModelPersistence` | 时间线 DTO 序列化/反序列化、Schema 迁移（v0→v1→v2）、部分恢复、原始文件备份与 `SAVE_GUARD` 保护 |
| `com.director.persistence.WorldJsonFile` | 面向全项目世界 JSON 的统一有界读写（`MAX_BYTES = 64 MiB` UTF-8 字节） |
| `com.director.persistence.AtomicFileWriter` | 128 桶路径级互斥锁、同目录 `.tmp` 写入、`.bak` 备份、5 次重试的 `ATOMIC_MOVE`（不支持时降级 `REPLACE_EXISTING`）及 `finally` 清理 |
| `com.director.persistence.ActorLibrarySaveGuard` | 路径级读取失败写保护锁（加载失败后禁止覆盖主文件，直至重新成功加载或显式放行） |
| `com.director.persistence.PersistenceSaveStatus` | 状态栏持久化保存失败红灯锁存（按 `Domain` + `source` 隔离） |
| `com.director.persistence.JsonRecoveryCopy` | 基于 SHA-256 的去重原始损坏 JSON 备份工具（当前尚未被 `TimelineModelPersistence` 采用） |
| `com.director.ui.timeline.state.AutoSaveManager` | 定时自动保存与 `dirty` 标记管理（保存失败时保持 `dirty = true`，仅更新 `lastSaveTime` 防止每帧重试） |
| `com.director.timeline.model.TimelineModel` | 时间线唯一内存权威、恢复态标志（`recoveredPartialLoad` / `recoveredOverwriteAuthorized` / `recoveredTimelineFile`）及跨领域协调保存入口 `save()` |

调用 `WorldJsonFile` 的 11 个持久化领域：
1. `TimelineModelPersistence`（时间线主存档）
2. `ContainerPersistence`（容器存档）
3. `ActorRegistryPersistence`（演员注册表）
4. `ActorPathPersistence`（演员路径库）
5. `AnimationAssetPersistence`（骨骼动画资产）
6. `CustomRigPersistence`（自定义骨骼绑定）
7. `CustomModelPersistence`（自定义模型）
8. `VoxelPresetLibrary`（体素预设库）
9. `ActorSavedPoseLibrary`（演员保存姿态库）
10. `BlockLibraryStore`（方块库）
11. `JsonRecoveryCopy`（损坏 JSON 备份写入）

---

## 3. 保存与加载完整调用链

### 保存链
1. `AutoSaveManager.tick()` / `TimelinePanel.saveNow()` → `TimelineModel.save()`
2. `TimelineModel.save()` 检查 `suppressPersistenceWrites` 与 `recoveredPartialLoad && !recoveredOverwriteAuthorized`；随后调用 `TimelineModelPersistence.saveToFile(model, viewportState, target)` 并协同保存演员注册表、路径库、动画资产、自定义骨骼与模型。
3. `TimelineModelPersistence.saveToFile(...)`：
   - 校验未确认部分恢复拦截 & 绑定文件一致性；
   - 非授权覆盖时调用 `SAVE_GUARD.requireWritable(absoluteTarget)`；
   - `toDTO(model, viewportState)` → `GSON.toJson(dto)`（Pretty Printing）→ `WorldJsonFile.write(absoluteTarget, json)` → `AtomicFileWriter.write(...)`；
   - 成功时上报 `PersistenceSaveStatus.reportSuccess(...)`（或 `model.completeRecoveredOverwrite(...)`）；失败时撤销授权并上报 `PersistenceSaveStatus.reportFailure(...)`，返回 `false`。

### 加载链
1. `TimelinePanel.reloadForCurrentWorld()` → `TimelineModel.reloadForCurrentWorld()` → `TimelineModelPersistence.loadFromFile(model, viewportState, file)`
2. `WorldJsonFile.read(file)`（校验 ≤ 64 MiB）→ `GSON.fromJson(json, TimelineDTO.class)`
3. 软校验 `worldFingerprint`（不匹配仅告警，不删档）；若存在未知演员片段则先写出 `.unsupported-clips-<uuid>.json` 备份。
4. `restoreDTO(dto, liveModel, viewportState, recoverTracks=true, preserveOriginal)`：
   - 先在离线暂存模型 `TimelineModel` 中完整校验与恢复全部轨道/片段/关键帧/灯光/标记；
   - 任意轨道或演员片段恢复异常时，若 `recoverTracks=true` 则跳过损坏项，并在提交前调用 `preserveOriginal` 写出 `.recovered-tracks-<uuid>.json` 备份；
   - 校验通过后调用 `liveModel.commitRestoredState(model, viewportState)` 原子提交，随后触发 `audioHook.setTimelineModel(liveModel)`（期间保持 `suppressAutoCreate=true`）与 `WorldFocusService.onProjectSwitched()`；
   - 若发生部分恢复：`model.markRecoveredPartialLoad(file)` + `SAVE_GUARD.loadFailed(file)` + `PersistenceSaveStatus.reportFailure(...)`；
   - 若完整恢复：`model.clearRecoveryContext()` + `SAVE_GUARD.loaded(file)`；若 `persistedSchema < CURRENT_SCHEMA_VERSION` 则立即回写迁移结果。

### 重置 / 新建动画链
- `DirectorUIManager` 新建动画确认回调（`DirectorUIManager.java:444-456`）→ `TimelinePanel.resetWorkspace(true)` → `model.resetToEmpty()` → `resetInMemoryToDefaults()` → `TimelineModelPersistence.resetForCurrentWorld()` → `model.save()` → `containers().clear()` → `autoSave.markDirty()`。

---

## 4. 数据权威来源

- **运行时唯一时间线权威**：`TimelineModel`（轨道、片段、关键帧、灯光、标记、视口状态、恢复态标志）。
- **磁盘权威**：世界存档目录下的 `timeline_model.json`（由 `WorldIdentifier` 按世界隔离）。
- **音频生成关联权威**：`TimelineClip.clipId` ↔ `AudioTimelineClip.sourceClipId` + `boundContainerId`；加载期间 `TimelineAudioLoadHook` 保持 `suppressAutoCreate = true`，不会对用户已删除的音频重新生成。

---

## 5. Schema 及迁移机制

- 当前版本：`CURRENT_SCHEMA_VERSION = 2`。
- `migrate(TimelineDTO)`（`TimelineModelPersistence.java:1085-1103`）：
  - `schemaVersion < 0 || schemaVersion > 2`：抛出 `IllegalArgumentException`，拒绝不兼容未来版本并由 `SAVE_GUARD.loadFailed(file)` 锁定写保护。
  - `0 → 1`：补齐空 `tracks` / `pointLights` / `markers` 列表。
  - `1 → 2`：元版本推进（事件线格式兼容）。
- 仅在 **完整无损恢复（`!partialRecovery.get()`）** 时才会在加载后立即回写迁移结果（`L2690-2694`）；部分恢复时不会绕过保护覆盖主文件。

---

## 6. 稳定身份与引用关系（PERSIST-03 往返实测）

| 对象标识 | 序列化 | 反序列化恢复 | Save → Load 往返结果 | 结论 |
|---|---|---|---|---|
| `Container ID` (`boundContainerId`) | 是 | 是 | 保持一致 | 稳定持久化身份 |
| `Animation Clip ID` (`TimelineClip.clipId`) | 是 | 是 | 保持一致 | 稳定持久化身份 |
| `Audio Clip ID` (`AudioTimelineClip.clipId`) | 是 | 是 | 保持一致 | 稳定持久化身份 |
| `Source Clip ID` (`AudioTimelineClip.sourceClipId`) | 是 | 是 | 保持一致 | 稳定持久化身份 |
| `CameraKeyframe.id` | 是 | 是（含重复 UUID 去重） | 保持一致 | 稳定持久化身份 |
| `Time / Weather / Season Keyframe.id` | 是 | 是（含重复 UUID 去重） | 保持一致 | 稳定持久化身份 |
| `TimelineMarker.id` | 是 | 是 | 保持一致 | 稳定持久化身份 |
| `PointLight.id` & 灯光组 | 是 | 是 | 保持一致 | 稳定持久化身份 |
| **`AudioEvent.id`** | 是（`L769-771` 写入 `kdto.id`） | **否**（`L2514` `new AudioEvent(...)` 重新生成随机 UUID） | **不一致** | **已确认缺陷 `P274-F02`** |
| **`AudioTrack.trackVolume`** | **否**（`TrackDTO` 无此字段） | **否**（重置为 `1.0f`） | **丢失用户轨道混音音量** | **已确认缺陷 `P274-F03`** |

---

## 7. 容量与性能测量结果（PERSIST-01 实测）

实测用例 `P274-T03`（20 条容器轨道 / 20 个容器片段 + 2 条音频轨道 / 10,000 个 `AudioEvent` / 20 个 `AudioTimelineClip` + 2,000 个相机关键帧 + 50 个灯光 + 50 个标记）：

| 指标 | 实测值 | 说明 |
|---|---|---|
| Pretty-Print JSON（当前生产格式） | **16,746,820 bytes（15.97 MiB）** | 单条 `AudioEvent` 平均约 **1.45 KB** |
| Compact JSON（无缩进） | **10,420,067 bytes（9.94 MiB）** | Pretty 体积膨胀 **1.61×**（节省 37.8%） |
| 完整 `saveToFile` 耗时 | **255.0 ms** | 含 DTO 构建 + Pretty 序列化 + 原子落盘 |
| 完整 `loadFromFile` 耗时 | **281.5 ms** | 含 64 MiB 校验读入 + 反序列化 + 暂存模型恢复 |
| DTO + 双格式序列化耗时 | **470.8 ms** | — |

**根因与容量风险分析**：
1. `WorldJsonFile.MAX_BYTES = 64 MiB` 针对 **UTF-8 字节数**（`json.getBytes(StandardCharsets.UTF_8).length`）。
2. 体积膨胀的最大来源是 **`AutomationKeyframeDTO` 采用扁平大联合体（~50 个原始类型字段）**，每条 `AudioEvent` 都会将大量默认 `0` / `0.0` / `false` 的相机/天气/季节/时间字段一并 Pretty-Print 写出。按实测约 1.45 KB/事件估算，约 **44,000 个音频事件**（多栋大型建筑工程完全可能达到）就会触发 64 MiB 上限导致保存失败！
3. 内存峰值：保存瞬间同时持有 `TimelineModel` + `TimelineDTO` + 完整 `String json`（UTF-16 约 2×）+ `byte[]`（UTF-8 1×），16 MiB 文件对应瞬时额外分配约 50+ MiB 堆内存。
4. 保护验证：超过 64 MiB 时 `WorldJsonFile.write` 在调用 `AtomicFileWriter` 前即抛出明确 `IOException`，旧有效存档 100% 完好，`AutoSaveManager.flushNow()` 保持 `dirty = true`（未被错误清除）。

---

## 8. 原子保存及故障注入结果（PERSIST-05 实测）

- 写入中途抛 `IOException`（`P274-T16`）：原文件 100% 保持原内容，`.tmp` 文件在 `finally` 中被干净删除。
- 目标路径不可写/为目录（`P274-T17`）：`saveToFile` 返回 `false`，`PersistenceSaveStatus` 正确锁存 `TIMELINE` 失败；后续成功保存后清除红灯锁存。
- 连续 10 次快速重复保存（`P274-T18`）：零 `.tmp` 残留，最终存档可完整重新加载且数值精确。
- `ATOMIC_MOVE` 降级：`AtomicFileWriter.moveWithRetry()` 明确捕获 `AtomicMoveNotSupportedException` 并降级 `REPLACE_EXISTING`（含 5 次 × 50ms 重试）。

---

## 9. 已确认缺陷清单

### `P274-F01`（P1）— 明确存在但无法识别的 `typeName` 被静默强转为 `CONTAINER` 轨道
- **位置**：`src/main/java/com/director/timeline/persistence/TimelineModelPersistence.java:2462-2481`（`resolveTrackType`）及 `L1195`
- **触发条件**：存档中轨道的 `typeName` 非空且不属于当前 `TrackType` 枚举（例如未来版本新增轨道类型 `"FUTURE_PARTICLE_TRACK"`）。
- **实际行为**：捕获 `IllegalArgumentException` 仅打日志，随后回退为 `looksLikeAudioTrack ? AUDIO : CONTAINER`；不触发部分恢复，不写出原始备份，不锁定 `SAVE_GUARD`，后续自动保存可能静默覆盖原始数据。
- **预期行为**：仅当 `typeName == null || typeName.isBlank()`（旧版本缺失字段）时允许推断；若 `typeName` 明确存在且无法识别，应抛出异常进入现有 `recoverTracks` 部分恢复流程（保留原始备份并锁定 `SAVE_GUARD`）。
- **复现证据**：`Phase2741TimelinePersistenceAuditTest.p274T08_and_T09_auditUnknownTrackTypeCoercionAndLegacyMissingTypeFallback` 已实测复现。

### `P274-F02`（P2）— `AudioEvent` 持久化 UUID 未在反序列化时恢复
- **位置**：`src/main/java/com/director/timeline/persistence/TimelineModelPersistence.java:2509-2519`（`getAudioEvent`）与 `src/main/java/com/director/timeline/model/audio/AudioEvent.java:67-72`
- **触发条件**：对包含任意 `AudioEvent` 的工程执行 Save → Load。
- **实际行为**：`toDTO()`（`L769-771`）已写出 `kdto.id`，但 `getAudioEvent()` 调用 `new AudioEvent(label, soundId, kdto.time)` 强制生成全新随机 UUID。
- **预期行为**：确认是否将 `AudioEvent.id` 定义为持久化稳定身份；若是，应新增 `AudioEvent(UUID id, ...)` 构造并在 `getAudioEvent()` 经 `allocateUniqueId` 恢复 `kdto.id`。
- **复现证据**：`Phase2741TimelinePersistenceAuditTest.p274T12_stableIdsRoundTripAndAuditAudioEventIdAndTrackVolume` 已实测复现。

### `P274-F03`（P2）— `AudioTrack.trackVolume` 未持久化，重载后重置为 `1.0f`
- **位置**：`src/main/java/com/director/timeline/persistence/TimelineModelPersistence.java:755-763`（`toDTO`）与 `L2521-2543`（`getTimelineTrack`）
- **触发条件**：用户修改音频轨道混音音量（如 `0.45f`）后执行 Save → Load。
- **实际行为**：`TrackDTO` 缺少 `trackVolume` 字段，重载后所有音频轨道音量恢复默认 `1.0f`。
- **预期行为**：在 `TrackDTO` 增加可选向后兼容字段 `Float audioTrackVolume`（缺省回退 `1.0f`），在保存与恢复时同步 `AudioTrack.getTrackVolume()` / `setTrackVolume(...)`。
- **复现证据**：`Phase2741TimelinePersistenceAuditTest.p274T12_stableIdsRoundTripAndAuditAudioEventIdAndTrackVolume` 已实测复现。

### `P274-F04`（P2）— `resetForCurrentWorld()` 静默吞掉删除失败且无返回值
- **位置**：`src/main/java/com/director/timeline/persistence/TimelineModelPersistence.java:2742-2753` 与 `src/main/java/com/director/timeline/model/TimelineModel.java:614-620`
- **触发条件**：新建动画 / 重置工程时，旧 `timeline_model.json` 因被占用或权限不足导致 `Files.delete(file)` 抛出 `IOException`。
- **实际行为**：`resetForCurrentWorld()` 返回 `void` 仅记日志；`resetToEmpty()` 已先清空内存模型，调用方无法得知删除失败，且无重置前备份。
- **预期行为**：返回 `boolean`（或结果对象）通知调用方，失败时上报状态并避免产生内存与磁盘状态分裂。

### `P274-F05`（P2）— 加载失败后执行新建/重置工程未清除 `SAVE_GUARD`，导致后续保存被永久阻断
- **位置**：`src/main/java/com/director/timeline/persistence/TimelineModelPersistence.java:2742-2753` 与 `src/main/java/com/director/timeline/model/TimelineModel.java:614-620`
- **触发条件**：原时间线文件损坏导致 `loadFromFile` 失败（`SAVE_GUARD.loadFailed(file)` 锁定该路径），随后用户选择「新建动画」执行 `resetToEmpty()`。
- **实际行为**：`resetForCurrentWorld()` 删除文件后未调用 `SAVE_GUARD.loaded(file)`，紧随其后的 `save()` 被 `SAVE_GUARD.requireWritable(file)` 拒绝，新工程无法落盘。
- **预期行为**：确认重置/删除旧损坏文件成功后，显式调用 `clearSaveGuard(file)` 并清理 `model.clearRecoveryContext()`。
- **复现证据**：`Phase2741TimelinePersistenceAuditTest.p274T15_auditResetAfterLoadFailureSaveGuardInteraction` 已实测复现。

---

## 10. 尚未证实的潜在风险

| 编号 | 风险描述 | 说明 |
|---|---|---|
| `P274-R01` | 损坏文件重复加载导致备份文件不断增长 | `TimelineModelPersistence.loadFromFile`（`L2658-2667`）使用 `UUID.randomUUID()` 命名 `.recovered-tracks-<uuid>.json` 与 `.unsupported-clips-<uuid>.json`，未复用基于 SHA-256 去重的 `JsonRecoveryCopy.preserve(...)` |
| `P274-R02` | `AtomicFileWriter` 缺乏 `fsync` 且 `finally` 删除异常可能掩盖主异常 | `AtomicFileWriter.java:49` 的 `Files.deleteIfExists(temp)` 若抛 `IOException` 可能覆盖 `try` 块中的原始写入异常；未调用 `FileChannel.force(true)`（仅防进程崩溃，不防整机突然断电） |
| `P274-R03` | 超大规模建筑工程触及 64 MiB 限制 | 实测 10,000 音频事件已占 15.97 MiB；若工程达到 ~44,000 音频事件将触发 64 MiB 上限 |
| `P274-R04` | 重置工程缺少未保存修改二次确认与重置前快照 | 当前新建工程仅依赖通用确认对话框，重置前未自动保留 `.pre-reset.bak` |

---

## 11. 已经具备保护机制、无需修改的部分

- **原子写入与路径互斥锁**：`AtomicFileWriter` 的 128 桶锁、临时文件写入、`.bak` 备份与 `ATOMIC_MOVE` 降级重试机制工作正常。
- **部分恢复与未确认覆盖保护**：损坏已知轨道进入部分恢复时，正确生成原始备份、设置 `recoveredPartialLoad`、锁定 `SAVE_GUARD` 并拦截自动保存。
- **未来 Schema 与非法/截断 JSON 防护**：全部原子拒绝、保持实时模型不变并锁定 `SAVE_GUARD`。
- **失败保存不误清 `dirty`**：`AutoSaveManager.flushNow()` 在 `model.save()` 返回 `false` 时保持 `dirty = true` 且节流重试。
- **容器与生成音频关联及用户删音保护**：Save → Load → Save 保持 `clipId` / `sourceClipId` / `boundContainerId` 与 A2 自动拆轨结果一致，且不再生用户主动删除的音频。

---

## 12. 优先级分类与推荐最小修复方案

| 优先级 | 编号 | 建议修改文件 | 推荐最小修复方案 |
|---|---|---|---|
| **P1** | `P274-F01` | `TimelineModelPersistence.java` | 在 `resolveTrackType()` 中：仅 `typeName == null \|\| typeName.isBlank()` 时走旧格式推断；明确非空但无法识别的 `typeName` 抛出 `IllegalArgumentException`，自然接入现有 `recoverTracks` 部分恢复与 `SAVE_GUARD` |
| **P1** | `P274-R03` | `TimelineModelPersistence.java` | 下一阶段对 `TimelineModelPersistence` 采用紧凑 JSON（立即节省 ~38%）或按类型精简 `AutomationKeyframeDTO` 空字段（可节省 >80%），无需盲目取消 64 MiB 保护 |
| **P2** | `P274-F02` | `AudioEvent.java`, `TimelineModelPersistence.java` | 为 `AudioEvent` 增加 `AudioEvent(UUID id, ...)` 并在 `getAudioEvent()` 经 `allocateUniqueId` 恢复 `kdto.id` |
| **P2** | `P274-F03` | `TimelineModelPersistence.java` | 在 `TrackDTO` 新增可选 `Float audioTrackVolume`，兼容旧存档缺省 `1.0f` |
| **P2** | `P274-F04` / `F05` | `TimelineModelPersistence.java`, `TimelineModel.java` | `resetForCurrentWorld()` 返回 `boolean` 并在成功删除后调用 `clearSaveGuard(file)`；`resetToEmpty()` 清理 `clearRecoveryContext()` |
| **P3** | `P274-R01` / `R02` | `TimelineModelPersistence.java`, `AtomicFileWriter.java` | 备份改用 `JsonRecoveryCopy.preserve(...)` 去重；`AtomicFileWriter` 的 `finally` 删除异常以 `addSuppressed` 附加而非覆盖主异常 |

---

## 13. 自动化测试真实结果

执行命令：`.\gradlew.bat test build --rerun-tasks`

| 指标 | 实际结果 |
|---|---|
| 构建状态 | `BUILD SUCCESSFUL in 1m 23s` |
| Test Suites | `478` |
| Total | `2,916` |
| Passed | `2,913` |
| Failures | `0` |
| Errors | `0` |
| Skipped | `3`（均为 `FFmpegVideoEncoderIntegrationTest`，未计入通过数） |

新增独立审计测试文件：`src/test/java/com/director/timeline/persistence/Phase2741TimelinePersistenceAuditTest.java`（11 个测试方法覆盖全部 `P274-T01` 至 `P274-T18`，全部通过并保留对 `P274-F01`、`P274-F02`、`P274-F03`、`P274-F05` 的真实复现断言）。

---

## 14. 冻结范围保护证明

`git status --short` 核验结果：
- 仅新增 1 个测试文件与本审查报告；
- **零生产代码文件被修改**，所有冻结模块（B.3 渲染管线、Sodium/Iris、大型容器虚实交接、容器唯一性/二维拖拽、音频 A2、摄像机插值、天气灯光、视频导出、UX.1/UX.1-R1 世界定位、演员系统）100% 保持原样。

---

## 15. 下一阶段建议

本轮审查已完整定位时间线持久化的 5 项已确认缺陷（1 项 P1 + 4 项 P2）及大型工程 JSON 体积膨胀的实测数据。建议进入 **Phase 2.7.4.1-R1 定点修复**，按上述最小修复方案依次解决 `P274-F01`、`P274-F02`、`P274-F03`、`P274-F04/F05` 及紧凑序列化优化，完成后再推进 Phase 2.7.4.2（工程加载与世界隔离）。
