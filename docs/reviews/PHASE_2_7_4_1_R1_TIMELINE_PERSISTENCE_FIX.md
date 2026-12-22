# Director Phase 2.7.4.1-R1 — 时间线持久化缺陷定点修复与容量优化报告

## 1. 实际修复基线

- **实际修复基线 Commit SHA**：`ebc0dc1a34bc07c90c3f785252bdee3b5784a984`（原 Phase 2.7.4.1 审查基线 `0c93fa37a9621648fb4b4593b926809d9f21152c` + 审查报告与审计测试提交）
- **当前状态**：已完成六项授权修复与全量自动化构建验证（工作区待提交）。

---

## 2. 原审查问题对应关系

| 任务 | 原编号 | 优先级 | 状态 | 摘要 |
|---|---|---|---|---|
| 任务 A | `P274-F01` | P1 | **已修复** | 明确存在但无法识别的 `typeName` 转入现有 `recoverTracks` 部分恢复保护，不再静默强转为 `CONTAINER` |
| 任务 B | `P274-F02` | P2 | **已修复** | 正式确立 `AudioEvent.id` 为持久化稳定身份，反序列化经 `allocateUniqueId` 恢复并去重 |
| 任务 C | `P274-F03` | P2 | **已修复** | `TrackDTO` 新增可选 `Float audioTrackVolume`，精确保存/恢复多音轨音量（含 `0.0f`），旧存档缺省 `1.0f` |
| 任务 D | `P274-F04` / `F05` / `R04` | P1 | **已修复** | 工程新建/重置升级为事务式流程：先留存 `.pre-reset.bak` → 原子写入空工程 → 仅成功后才清空内存/工作区并解除目标路径 `SAVE_GUARD` |
| 任务 E | `P274-R03` | P1 | **已完成** | 移除 `TimelineModelPersistence` 主存档 Pretty Printing（不升 Schema、兼容旧格式），实测体积减少 **37.8%** |
| 任务 F | `R1-T01`–`R1-T28` | — | **已通过** | 原审计断言全部转为正向回归测试，新增 `Phase2741R1PersistenceFixTest` 完整覆盖故障注入与 10k/30k/50k 容量基准 |

---

## 3. 每项缺陷的根因

1. **`P274-F01`**：`TimelineModelPersistence.resolveTrackType()` 捕获 `TrackType.valueOf()` 的 `IllegalArgumentException` 后继续落入 `looksLikeAudioTrack ? AUDIO : CONTAINER`，未向外抛异常，从而绕过了 `restoreDTO` 的 `recoverTracks` 部分恢复、原始文件备份与 `SAVE_GUARD` 锁定。
2. **`P274-F02`**：`toDTO()` 已将 `AudioEvent.getId()` 写入 `kdto.id`，但 `AudioEvent` 缺少接收 `UUID` 的构造函数，`getAudioEvent()` 总是调用 `new AudioEvent(label, soundId, time)` 生成随机 UUID。
3. **`P274-F03`**：`TrackDTO` 未包含音频轨道音量字段，`toDTO()` 未写出 `AudioTrack.getTrackVolume()`，`getTimelineTrack()` 未恢复该值，导致重载后全部重置为 `1.0f`。
4. **`P274-F04` / `F05` / `R04`**：原 `TimelineModel.resetToEmpty()` 先执行不可逆的 `resetInMemoryToDefaults()`，再调用返回 `void` 且吞掉 `IOException` 的 `resetForCurrentWorld()` 删除旧文件，且未解除目标路径上的 `SAVE_GUARD`，既可能在磁盘失败时造成内存已空而旧档仍在的状态分裂，又会导致损坏工程重置后无法保存新工程。
5. **`P274-R03`**：`TimelineModelPersistence.GSON` 启用了 `setPrettyPrinting()`，导致含大量音频事件的大型工程缩进换行膨胀约 `1.61×`。

---

## 4. 修改文件及行号

| 类型 | 文件路径 | 变更位置与摘要 |
|---|---|---|
| 生产 | `src/main/java/com/director/timeline/persistence/TimelineModelPersistence.java` | `L76` 移除 `setPrettyPrinting()`；`L178-181` 新增 `TrackDTO.audioTrackVolume`；`L760-764` 序列化音轨音量；`L1326` 传入 `seenKeyframeIds`；`L2462-2481` `resolveTrackType` 未知类型抛异常进部分恢复；`L2509-2543` `getAudioEvent` 恢复稳定 UUID、`getTimelineTrack` 恢复音轨音量；`L2740-2805` 新增事务式 `resetProjectFile()` 并更新 `resetForCurrentWorld()` 返回 `boolean` |
| 生产 | `src/main/java/com/director/timeline/model/audio/AudioEvent.java` | `L67-80` 新增 `AudioEvent(UUID id, String label, String soundId, float time)` 构造 |
| 生产 | `src/main/java/com/director/timeline/model/audio/AudioTrack.java` | `L305-311` `setTrackVolume` 增加 `!Float.isFinite(v)` 防护 |
| 生产 | `src/main/java/com/director/timeline/model/TimelineModel.java` | `L614-637` `resetToEmpty()` / `resetToEmpty(Path)` 改为先提交磁盘重置再清空实时内存模型，返回 `boolean` |
| 生产 | `src/main/java/com/director/ui/panels/TimelinePanel.java` | `L582-596` `resetWorkspace(boolean)` 校验 `model.resetToEmpty()` 成功后才清空工作区编辑态与容器，失败时提示状态栏 |
| 生产 | `src/main/java/com/director/ui/DirectorUIManager.java` | `L449-453` 兜底重置路径先校验 `resetForCurrentWorld()` 成功再 `containers().clear()` |
| 测试 | `src/test/java/com/director/timeline/persistence/Phase2741TimelinePersistenceAuditTest.java` | 将 `P274-T03` / `T08` / `T12` / `T15` 转为验证修复后正确行为的回归测试 |
| 测试 | `src/test/java/com/director/timeline/persistence/Phase2741R1PersistenceFixTest.java` | 新增 `R1-T01`–`R1-T28` 专项回归、故障注入与 10k/30k/50k 容量基准测试 |

---

## 5. 修改前后行为对比

| 场景 | 修复前 | 修复后 |
|---|---|---|
| 存档含未知轨道 `FUTURE_PARTICLE_FX` | 静默强转为 `CONTAINER`，无备份、无写保护 | 跳过未知轨道进入部分恢复，生成原始 JSON 备份并锁定 `SAVE_GUARD`，阻断自动覆盖 |
| 旧存档缺失 `typeName` | 兼容推断 `AUDIO`/`CONTAINER` | 保持原有兼容推断不变 |
| `AudioEvent` Save → Load → Save | 每次加载生成新 UUID | 保留原持久化 UUID；缺失/重复时安全分配新 UUID |
| 音频轨道音量 `0.3` / `0.0` 重载 | 全部重置为 `1.0` | 精确恢复 `0.3` / `0.0`；旧存档缺省 `1.0` |
| 损坏工程加载失败后新建工程 | `SAVE_GUARD` 未清除导致后续保存持续失败 | 受控重置写入成功后清除目标路径 `SAVE_GUARD`，新工程可正常保存 |
| 重置时备份或写盘失败 | 内存已被提前清空，状态分裂 | 保留原模型、原文件、原 `SAVE_GUARD` 与容器，明确报错 |
| 10k 音频混合工程体积 | `15.97 MiB`（Pretty JSON） | `9.94 MiB`（Compact JSON，减少 `37.8%`） |

---

## 6. `AudioEvent` 稳定身份语义

- `AudioEvent.id` 正式定义为**持久化稳定身份**。
- 新建事件调用 `new AudioEvent(label, soundId, time)` 继续生成全新随机 UUID。
- 反序列化调用 `getAudioEvent(kdto, seenKeyframeIds)`，经 `allocateUniqueId(...)` 在**项目级 `seenKeyframeIds` 集合**内进行冲突检测（与相机/时间/天气/季节关键帧完全一致）：有效且不冲突的 UUID 原样恢复；缺失、格式非法或冲突时自动分配新 UUID，不改变事件时间、音量、音高、启用状态与生成规则，亦不再生用户已删除的音频。

---

## 7. 音频轨道音量兼容策略

- `TrackDTO.audioTrackVolume` 为可空包装类型 `Float`：
  - 旧存档缺失该字段时反序列化为 `null`，不覆盖 `AudioTrack` 默认值 `1.0f`。
  - 用户主动设置 `0.0f` 时序列化为 `0.0`，非 `null` 且有限，准确恢复为 `0.0f`。
  - 非法值（`NaN` / `Infinity`）由 `AudioTrack.setTrackVolume` 忽略，越界有限值按原有 `[0.0f, 1.0f]` 规则钳制。
  - 目前 UI 尚未暴露轨道音量滑块，后续新增 UI 控件时需在修改回调中同步触发 `autoSave.markDirty()`。

---

## 8. 工程重置事务流程

```text
用户确认新建动画
  └─► TimelinePanel.resetWorkspace(clearContainers)
        └─► TimelineModel.resetToEmpty(targetFile)
              ├─ 1. 若旧文件存在：读取原始字节并原子写入 <file>.pre-reset.bak
              │     └─ 失败 -> 上报失败，保留原文件/原模型/原 SAVE_GUARD，返回 false
              ├─ 2. 在离线暂存 TimelineModel 构造空工程并序列化为紧凑 JSON
              ├─ 3. 受控授权原子写入目标文件（WorldJsonFile.write）
              │     └─ 失败 -> 上报失败，保留原文件/原模型/原 SAVE_GUARD，返回 false
              ├─ 4. 仅磁盘提交成功后：SAVE_GUARD.loaded(targetFile) + reportSuccess
              └─ 5. 提交内存重置 resetInMemoryToDefaults() + onProjectSwitched()
        └─► 仅 resetToEmpty() 返回 true 时：clearWorkspaceEditingState() + containers().clear()
```

---

## 9. 单文件与跨文件失败处理

- **单文件时间线重置**：由 `.pre-reset.bak` 备份 + `AtomicFileWriter` 保证失败时原时间线文件与内存模型 100% 完好。
- **跨文件边界说明**：时间线文件（`timeline_model.json`）与容器数据（`containers.json`）分属不同持久化文件；本实现保证「时间线磁盘提交失败时绝不清空容器」，但**不宣称单文件原子写提供跨文件两阶段提交事务**（若时间线重置已成功而后续容器保存失败，用户仍可通过 `.pre-reset.bak` 恢复时间线）。

---

## 10. `SAVE_GUARD` 状态转换

| 状态 / 事件 | `SAVE_GUARD` 对目标文件的状态 | 说明 |
|---|---|---|
| 损坏/非法 JSON 加载失败 | **已锁定（blocked）** | 普通 `saveToFile` / 自动保存被拒绝 |
| 授权重置中途备份或写盘失败 | **保持锁定（blocked）** | 失败绝不解除写保护 |
| 授权重置磁盘提交成功 | **已解锁（loaded）** | 仅解除该 `absoluteTarget`，不影响其他世界或领域 |
| 普通自动保存（损坏状态下） | **无权限绕过** | 仍走 `SAVE_GUARD.requireWritable()` 被拒 |

---

## 11. 大型工程容量与性能实测（实际执行数据）

### A. 与审查报告相同混合大型工程前后对比（`P274-T03`：20 容器 + 10k 音频事件 + 2k 相机关键帧 + 50 灯光 + 50 标记）

| 格式 | 实际文件体积 | 压缩比 | 保存耗时 | 加载耗时 |
|---|---|---|---|---|
| 修复前（Pretty JSON） | `16,746,882 B`（`15.97 MiB`） | 基准 | `255.0 ms` | `281.5 ms` |
| 修复后（Compact JSON） | **`10,420,113 B`（`9.94 MiB`）** | **`-37.8%`（`1.61×`）** | **`69.6 ms`** | **`107.8 ms`** |

### B. 纯音频事件规模梯度实测（`R1-T21`：Compact JSON）

| 音频事件数 | 实际文件体积 | 占 64 MiB 上限比例 | 保存耗时 | 加载耗时 |
|---|---|---|---|---|
| `10,000` | `7,967,611 B`（`7.60 MiB`） | `11.9%` | `121.5 ms` | `68.2 ms` |
| `30,000` | `23,963,292 B`（`22.85 MiB`） | `35.7%` | `172.9 ms` | `118.8 ms` |
| `50,000` | `39,959,522 B`（`38.11 MiB`） | `59.5%` | `294.3 ms` | `215.6 ms` |

- 超限测试（`P274-T04` / `R1-T22`）：65 MiB 写入立即被 `WorldJsonFile` 拒绝，原存档 100% 完好，`AutoSaveManager` 保持 `dirty = true`。

---

## 12. 故障注入真实结果

- **已真实注入并验证通过**：
  - 临时文件写中途抛 `IOException`（`P274-T16` / `R1-T25`）：原文件完好，零 `.tmp` 残留。
  - 目标文件替换为目录导致失败（`P274-T17` / `R1-T15` / `R1-T27`）：保留原模型、`SAVE_GUARD` 有效、状态栏锁存失败。
  - 备份路径为非空目录导致预重置备份失败（`R1-T14`）：重置中止，原文件与原模型完全保留。
  - 4 线程 12 次并发写同一文件（`R1-T28`）：全部成功，零 `.tmp` 残留，最终 JSON 可完整读取。
- **无法在单一本地 NTFS 文件系统可靠强制注入的项**：
  - `R1-T26`（底层文件系统原生抛出 `AtomicMoveNotSupportedException`）：Windows 本地 NTFS 支持 `ATOMIC_MOVE`，无法在纯本地盘无 mock 地触发该异常；已通过源码审查确认 `AtomicFileWriter.java:87-89` 显式捕获 `AtomicMoveNotSupportedException` 并降级为 `Files.move(source, target, StandardCopyOption.REPLACE_EXISTING)`，未虚构通过结果。

---

## 13. 全量构建及测试结果

执行命令：`.\gradlew.bat test build --rerun-tasks`

| 指标 | 实际结果 |
|---|---|
| 构建状态 | `BUILD SUCCESSFUL in 1m 29s` |
| Test Suites | `479` |
| Total | `2,923` |
| Passed | `2,920` |
| Failures | `0` |
| Errors | `0` |
| Skipped | `3`（均为 `FFmpegVideoEncoderIntegrationTest`，未计入通过数） |

---

## 14. 冻结范围保护证明

`git status --short` 核验仅涉及持久化模型与重置调用链的 6 个生产文件，未触碰任何冻结模块（B.3 核心渲染管线、Sodium/Iris、大型容器虚实交接、容器唯一性/二维拖拽、音频 A2 自动拆轨与播放、摄像机插值与硬切、天气/季节/灯光运行时、视频导出核心管线、UX.1/UX.1-R1 世界对象定位、演员运行时与动画系统）。

---

## 15. 剩余风险

1. `AutomationKeyframeDTO` 扁平联合体字段精简按计划暂缓至后续专项，极大规模工程（>80,000 音频事件）仍可能触及 64 MiB 上限。
2. `TimelineModelPersistence.loadFromFile` 多次重载同一损坏文件仍按 UUID 命名备份（`P274-R01`，P3 暂缓）。
3. `AtomicFileWriter` 的 `fsync` 断电耐久性改造（`P274-R02`，P3 暂缓）。

---

## 16. 用户真机验收清单

1. **旧工程兼容加载**：直接打开已有世界中的旧 Pretty-Print `timeline_model.json`，确认全部轨道/关键帧/容器/音频正常加载，再次保存后文件自动转为紧凑 JSON 且体积显著缩小。
2. **音频轨道混音音量**：将多条音频轨道分别设为不同音量（如 30%、70%、0%），保存退出并重新进入世界，确认各轨道音量准确恢复且无变化。
3. **新建工程与快照保护**：点击「新建动画」确认重置后，检查存档目录下生成 `timeline_model.json.pre-reset.bak` 备份且新工程可继续正常编辑与自动保存。
4. **未知轨道保护**：手动在测试存档中插入 `"typeName": "FUTURE_TEST"` 轨道后加载，确认触发部分恢复告警、保留 `.recovered-tracks-*.json` 原始备份、且自动保存不会静默覆盖主文件。
