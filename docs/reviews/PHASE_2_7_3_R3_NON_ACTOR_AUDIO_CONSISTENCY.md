# Director Mod — Phase 2.7.3-R3 非演员系统收尾与音频多轨一致性验收报告

**实施阶段**: Phase 2.7.3-R3  
**基准 Commit**: `d9d1f95c38f4f6213d5a4ce6bc56b652274c922d`  
**当前状态**: 待提交工作区（仅修改 5 个授权生产文件 + 新增 2 个测试类 + 本交付文档）  
**演员系统 (Actor) 状态**: **`DEFERRED`**（暂缓验收，不计入本阶段通过条件，留待后续独立专项推进）  
**完成日期**: 2026-12-22  

---

## 1. 四项问题的实际代码验证结果

| 编号 | 优先级 | 代码验证结论 | 简要说明 |
|---|---|---|---|
| **`DIR-073-R3-01`** | P1 | **CONFIRMED & FIXED** | 核实 `TimelineAudioService.findAudioClipForContainerClip()` 在 `matchCount == 1` 时直接按 `boundContainerId` 匹配，当同一容器存在多个动画片段时，第二个动画片段会错误抢占第一个动画片段的 `AudioTimelineClip`；同时 `onClipRemoved` 在片段已从父轨移除后再调用时因 `isContainerClip(clip)` 返回 `false` 会残留孤立音频片段。 |
| **`DIR-073-R3-02`** | P1 | **CONFIRMED & FIXED** | 核实 `updateLinkedAudioClipTimeRange`、`syncAudioClipRange` 与 `onClipTimeRangeChanged(isAudio)` 仅更新 `setTimeRange`，未执行 A2 重叠检测与轨道迁移；且 `refreshAutoSoundEventsIfNeeded` 在 `suppressAutoCreate == true` 且事件为空时直接返回，未同步延迟/时长改变导致的实际音频区间扩展。 |
| **`DIR-073-R3-03`** | P2 | **CONFIRMED & FIXED** | 核实 `rebuildAudioLinksFromTimeline()` 使用全局 `hasPersistedEvents = getAllAudioTracks().stream().anyMatch(AudioTrack::hasEvents)`：当全部音轨事件被用户清除为空时，重载会误触发 `collectAndAddSoundEvents` 擅自恢复用户已删除的声音。 |
| **`DIR-073-R3-04`** | P3 | **CONFIRMED & FIXED** | 核实 `VideoExportProgressOverlay.openContainingFolder` 路径解析与进程启动耦合在匿名异步回调中，无法独立单测，且对不存在路径或非 Windows 平台进程非零退出缺乏用户可见反馈。 |

---

## 2. 根因分析

1. **`DIR-073-R3-01`（音频关联身份冲突）**：
   - `TimelineClip` 原无稳定持久化 `UUID`，`AudioTimelineClip` 仅保存 `boundContainerId`，无法区分引用同一容器的不同动画片段。
   - `findAudioClipForContainerClip` 与 `getContainerClipForAudioClip` 均未检查候选片段是否已被另一对双向映射占用，导致 `matchCount == 1` 抢占既有所有权。
2. **`DIR-073-R3-02`（后续时间编辑缺少 A2 冲突迁移）**：
   - A2 仅接入首次生成路径 `resolveAudioTrackForContainerClip`，而移动/缩放容器、修改动画延迟/时长以及直接移动音频片段均直接调用 `setTimeRange`，跳过冲突检测与跨轨迁移。
3. **`DIR-073-R3-03`（全局 `hasPersistedEvents` 语义偏差）**：
   - 旧逻辑假设「事件为空 = 未落盘的旧工程」，导致无法区分「用户主动清除音频」与「部分音轨有事件、部分音轨无事件」，从而在重载时误再生已删除事件。
4. **`DIR-073-R3-04`（导出目录打开缺少纯逻辑与失败反馈）**：
   - 路径解析、平台命令构造与进程执行内联耦合，非零退出码未检测，也未通过状态栏向用户反馈失败原因。

---

## 3. 修改文件清单

| 文件 | 变更内容 |
|---|---|
| `src/main/java/com/director/timeline/model/TimelineClip.java` | 新增稳定标识 `UUID clipId`（拷贝构造生成新 UUID，`snapshot()`/`restoreStateFrom()` 保留原 ID）。 |
| `src/main/java/com/director/timeline/model/audio/AudioTimelineClip.java` | 新增 `UUID sourceClipId`（指向源容器 `TimelineClip.getClipId()`；独立浅拷贝不继承 `sourceClipId` 以保留剪贴板独立音频语义，`snapshot()`/`restoreStateFrom()` 保留）。 |
| `src/main/java/com/director/timeline/persistence/TimelineModelPersistence.java` | 在 `ClipDTO` 中新增可选、向后兼容的 `clipId` 与 `sourceClipId` 序列化/反序列化字段（旧存档缺省为 `null` 时安全兼容）。 |
| `src/main/java/com/director/ui/timeline/audio/TimelineAudioService.java` | (1) `linkAudioClip` 维护严格 1 对 1 双向映射并写入 `sourceClipId`；(2) `findAudioClipForContainerClip` 与 `getContainerClipForAudioClip` 优先按 `sourceClipId` 匹配且严禁抢占已归属其他片段的音频；(3) 新增 `reconcileAudioClipTrackAfterTimeChange`、`isMixCompatible`、`copyMixProperties`、`migrateAudioClipToTrack`，接入移动/缩放/延迟变更与音频片段移动；(4) 重构 `rebuildAudioLinksFromTimeline()` 为三阶段按轨独立恢复，彻底移除全局 `hasPersistedEvents` 误再生；(5) 加固 `onClipRemoved` 与 `refreshAutoSoundEventsIfNeeded`。 |
| `src/main/java/com/director/ui/video/VideoExportProgressOverlay.java` | 提取纯可测的 `ResolvedOutputTarget resolveOutputTarget(String)` 与 `List<String> buildOpenCommand(String, ResolvedOutputTarget)`；增加无效路径与非 Windows 非零退出的状态栏失败提示。 |
| `src/test/java/com/director/ui/timeline/audio/Phase273R3AudioConsistencyTest.java` *(新增)* | 覆盖 `R3-T01` ～ `R3-T15` 全部音频一致性与多轨恢复测试场景。 |
| `src/test/java/com/director/ui/video/Phase273R3VideoExportOutputPathTest.java` *(新增)* | 覆盖 `R3-T16` 路径解析、中文/空格路径、OS 命令生成与连续导出状态重置。 |

---

## 4. 修改前后行为对比

| 场景 | 修改前 | 修改后 |
|---|---|---|
| 同容器 2 个动画片段生成音频 | 第二个片段可能抢占第一个片段的 `AudioTimelineClip` | 按稳定 `sourceClipId` 与严格 1 对 1 所有权各自独立生成与绑定 |
| 删除其中一个动画片段 | 可能误删或遗留孤立音频片段 | 精确移除被删片段的音频与事件，另一片段完全不受影响 |
| 移动/缩放容器或修改动画延迟引发重叠 | 音频片段留在原轨相互重叠 | 正式提交时自动迁移至无冲突且混音属性一致的音频轨，或新建继承相同混音属性的新轨 |
| 鼠标拖动预览阶段 | 不建轨 | 保持不建轨，仅在正式提交时执行迁移 |
| 用户清空音频事件后保存重载 | 全局 `hasPersistedEvents == false` 触发误再生 | 保持为空，不再恢复用户主动删除的声音 |
| 多音轨部分有事件、部分无事件 | 依赖全局标志，存在跨轨语义混淆 | 按轨独立恢复关联，重复重载 100% 幂等 |
| 导出完成后打开目录失败 | 仅记录日志，界面无反馈，路径逻辑无法单测 | 纯逻辑完整覆盖测试，失败时通过状态栏提示用户 |

---

## 5. 音频关联身份与迁移策略

### 5.1 三层身份区分
1. **Container ID** (`boundContainerId`): 指向场景中的方块容器资源（可被多个动画片段引用）。
2. **源动画片段 ID** (`TimelineClip.clipId`): 单个容器动画片段的稳定身份；拷贝产生新 ID，`snapshot()`/Undo/持久化保留原 ID。
3. **音频片段 ID & 源关联** (`AudioTimelineClip.clipId` + `AudioTimelineClip.sourceClipId`): `sourceClipId` 精确指向所属容器动画片段；双向内存映射 `linkedAudioClipsByClip` ↔ `linkedContainerClipsByAudioClip` 始终保持严格 1 对 1。

### 5.2 A2 迁移与混音无损保护
- **冲突检测统一基准**：所有容器音频区间统一使用 `PerBlockAnimationTiming.completionLimit(config, start, end)`，且 `hasClipOverlap(start, end, audioClip)` 严格排除自身。
- **混音属性守恒**：迁移目标轨道必须满足 `isMixCompatible(currentTrack, candidate)`（`muted`、`visible`、`solo`、`trackVolume` 完全一致）；若无混音兼容的空闲轨，则自动新建 `Audio N` 并通过 `copyMixProperties` 完整继承原轨混音设置，确保迁移前后混音结果无损一致。
- **原子迁移**：保持同一 `AudioTimelineClip` 对象实例（`clipId`、`sourceClipId`、`AudioClipKeyframe`s 全部保留），同步迁移该片段全部关联 `AudioEvent` 并调用 `sortEvents()`，随后通知 `timelineModel.notifyModelChanged("audio_track_migrated")` 刷新播放采样器缓存；**不自动删除空轨道**。

---

## 6. 持久化兼容性分析

- **向后兼容（旧存档加载）**：旧版本 JSON 中 `ClipDTO.clipId` 与 `ClipDTO.sourceClipId` 为 `null`。加载时：
  - `TimelineClip` 自动生成内存 `clipId`；
  - `rebuildAudioLinksFromTimeline()` 第一轮按 `sourceClipId` 精确匹配，第二轮对旧数据执行严格 1 对 1 回退（不抢占已归属其他动画片段的音频，仅在时间匹配 `<= 0.01f` 或全时间线该容器仅 1 个动画片段时恢复）；
  - 下次保存时自动写入 `clipId` / `sourceClipId`，平滑升级无数据丢失。
- **零破坏性变更**：未删除或重命名任何既有 JSON 字段，未改变工程文件主版本号。
- **已知持久化限制记录**：现有 `TrackDTO` 尚未持久化 `AudioTrack.trackVolume`（此前 R1 已记录，导出快照已在内存中同步）；若用户在多轨下调整了单轨音量，建议在 Phase 2.9（工程持久化与恢复阶段）统一补齐 `AudioTrack.trackVolume` 落盘，本阶段不擅自扩展轨道持久化结构。

---

## 7. 自动化测试实际执行结果

### 7.1 新增回归测试覆盖表（`R3-T01` ～ `R3-T16`）
- [Phase273R3AudioConsistencyTest.java](file:///d:/development/DC/director/src/test/java/com/director/ui/timeline/audio/Phase273R3AudioConsistencyTest.java)（12 个测试方法，完整覆盖 `R3-T01` ～ `R3-T15`）
- [Phase273R3VideoExportOutputPathTest.java](file:///d:/development/DC/director/src/test/java/com/director/ui/video/Phase273R3VideoExportOutputPathTest.java)（2 个测试方法，完整覆盖 `R3-T16` 与连续导出状态重置）

### 7.2 全量构建与 JUnit XML 统计
执行命令：
```powershell
.\gradlew.bat test build --rerun-tasks
```
- **构建结果**: `BUILD SUCCESSFUL in 1m 28s`（9 actionable tasks: 9 executed）
- **JUnit XML 精确统计**（提取自 `build/test-results/test/TEST-*.xml`，共 475 份报告）：
  - **Total**: `2,885`
  - **Passed**: `2,882`
  - **Failures**: `0`
  - **Errors**: `0`
  - **Skipped**: `3`（`FFmpegVideoEncoderIntegrationTest`，未计入 Passed）

---

## 8. 未解决风险

1. **演员系统（Actor）**：按本阶段策略保持 **`DEFERRED`**，待后续独立专项审查与验收。
2. **`AudioTrack.trackVolume` 持久化**：`TrackDTO` 尚未落盘单轨音量（导出快照已内存同步），留待 Phase 2.9 持久化专项统一处理。
3. **Undo 不删除自动新建的空音频轨**：按要求「不得在用户未要求时自动删除空音频轨道」，执行移动触发自动拆轨后若再 Undo，片段与事件准确回到原时间，但新建的空音频轨会保留供用户手动管理。
4. **Windows `explorer.exe` 退出码特性**：Windows 上 `explorer.exe /select,...` 成功时也可能返回退出码 `1`，因此仅在进程启动异常时向用户报错，在 macOS/Linux 上额外校验非零退出码。

---

## 9. 冻结模块未被修改的证明

经 `git status --short` 与 `git diff --stat` 核查，本轮仅改动 5 个授权生产文件：
- `TimelineClip.java`
- `AudioTimelineClip.java`
- `TimelineModelPersistence.java`
- `TimelineAudioService.java`
- `VideoExportProgressOverlay.java`

以下全部冻结模块 **零修改**：
- Actor 演员系统及其内部运行时（`DEFERRED`）；
- B.3 渲染管线、Sodium / Iris 兼容逻辑；
- 容器建造、拆除及虚实方块交接；
- 季节、天气及光照渲染；
- 相机插值算法与硬切逻辑；
- 鼠标输入与工具交互逻辑；
- 视频导出核心渲染与 FFmpeg 编码流程。

---

## 10. 真机验收清单

1. **容器移动/缩放自动拆轨**：在时间轴放置两个不重叠容器 A/B 并生成音频（同在 `Audio 1`），拖动 B 的时间区间使其与 A 重叠，松手提交后确认：
   - 拖动过程中不反复创建音轨；
   - 松手后 B 的音频片段与事件自动迁移至 `Audio 2`，状态栏出现提示，音量关键帧完整保留；
   - 按 `Ctrl+Z` 撤销与 `Ctrl+Y` 重做，音频位置与声音事件正常同步。
2. **修改动画延迟触发拆轨**：调大容器 A 的动画 `Delay` 使实际动画完成时间覆盖到容器 B 的音频区段，确认自动拆轨且播放声音时机准确。
3. **清除音频后重载**：清空某条音频轨道事件，保存并重新进入世界，确认被清除的声音不会重新出现。
4. **导出完成后打开目录**：分别导出含中文与空格路径的 MP4 与 PNG 序列，点击「打开文件夹」确认系统资源管理器正确定位到目标文件/目录；连续进行第二次导出确认按钮状态无残留。


---

## 11. Phase 2.7.3-R3 修订与补充指令验收（Container Unique Ownership & Free 2D Dragging）

- **修订基线 Commit**：`82eec4b5`（基于 `d9d1f95c` 的初版 R3 提交）
- **当前状态**：已实现并通过全量自动化构建与回归测试（工作区待提交）
- **演员系统状态**：`DEFERRED`（未修改，继续延期至后续专项）

### 11.1 修订核心变更与设计对齐

1. **撤销同一容器多动画片段假设，确立工程级容器唯一所有权**：
   - 一个 `Container ID` 在整个工程时间线的所有 `CONTAINER` 轨道上最多拥有 **1 个** 动画片段（与时间是否重叠、建造或拆除类型无关）。
   - 一个容器最多拥有 **1 个** 自动生成的 `AudioTimelineClip`（重复生成音频保持幂等更新，不重复创建）；普通用户导入音频不受此约束。
   - 已撤销 `Phase273R3AudioConsistencyTest` 中原先依赖 `forceBoundContainerId` 构造「同容器两片段」的测试用例（`R3-T01`、`R3-T02`、`R3-T04`），改为验证**不同容器**在同轨/跨轨下的音频独立性、A2 自动分轨与删除隔离。
2. **全入口唯一性与禁止复制**：
   - `TimelineTrack.canAddClip()` / `TimelineClip.setBoundContainerId()`：模型层强制唯一性（跨所有 `CONTAINER` 轨道），移动已有片段自身时自动排除自身。
   - `DuplicateClipCommand` / `SplitClipCommand` / `ClipboardManager`：禁止对容器片段执行复制、粘贴、Duplicate 与拆分（`Ctrl+C/V` 仍仅复制/粘贴白名单动画属性）；普通非容器片段（如用户音频片段）复制能力不受影响；`ClipboardManager.canPasteToTrack` 加强为仅扫描 `CONTAINER` 轨道且无论是否 `isCut` 均不得绕过唯一性。
   - `TimelineDragAndDropHandler` + `ContainerTreeInteractionHandler`：禁止将已在时间线上的容器重复拖入时间线，并提供明确状态栏反馈。
3. **容器管理面板（On Timeline 与 Locate Clip）**：
   - `ContainerTimelineService.getContainersOnTimeline()` 保留引用复用缓存（满足 `ContainerTimelineServiceTest`），同时在 `TimelineTrack.attachClipInternal` / `removeClip` 增删容器片段时即时失效缓存，保证「On Timeline」状态严格派生自真实 `TimelineModel`，绝不失同步。
   - 新增 `ContainerTimelineService.locateClipForContainer(UUID)` 并在 `ContainerTreeInteractionHandler` 右键菜单中提供轻量级 **「定位时间线片段 (Locate Clip)」**，一键选中并滚动时间轴视口定位至已有片段。
4. **历史工程重复容器片段诊断与兼容**：
   - `TimelineModel.findDuplicateContainerClipConflicts()` / `hasDuplicateContainerClipConflicts()` 提供实时冲突诊断（纯派生，无易失状态）。
   - `TimelineModelPersistence.fromDTO()` 遇到历史工程中同一容器存在多个动画片段时，记录详细错误日志与状态栏告警并原子拒绝提交，**不静默删除用户数据、不篡改原文件、不破坏实时模型**（与既有 `TimelineModelPersistenceAtomicLoadTest` 原子加载契约保持一致）。
   - `TimelineClipBlockController` 采样循环顶部增加冲突防护：若内存中通过历史恢复路径出现同一容器多个绑定片段，自动暂停该冲突容器的动画控制并输出错误日志，防止多个片段同时控制同一容器，待用户删除多余片段后立即恢复。
5. **保持身份的跨轨道移动与自由二维拖拽（Free 2D Dragging）**：
   - `TimelineTrack.addMovedClip()`：跨轨道移动已有片段时保持原 `TimelineClip` 实例、`clipId`、`boundContainerId`、动画参数、关键帧及音频关联，**不触发 `clipSoundCollector.collectAndAddSoundEvents`**。
   - `MoveClipCommand`：纯跨轨道移动（时间未变）不调用 `onClipTimeRangeChanged`、不重新生成音频；对 `CONTAINER` 轨道执行同轨时间重叠检查（排除自身，允许首尾相接）；仅对音频片段/音频轨道调用 `moveLinkedEventsToTrack`。
   - `TimelineClipDragHandler` + `TimelineRenderer` + `TimelineInteractionHandler` + `TimelinePanel`：
     - 容器片段拖拽改为纯轻量级 `ContainerDragPreview` 候选状态，同时支持横向时间与纵向目标容器轨道自由变化；保留按下偏移量，完整适配缩放与滚动；保留吸附且不锁定原始时间。
     - 拖拽预览期间**零模型修改、零音频事件生成、零音频轨道创建、零方块刷新**；原位置显示淡化虚影，候选位置实时绘制预览，发生重叠/目标非容器轨/锁定轨时清晰标红提示 `[冲突]`。
     - 非法位置松手、按 `Esc` 或取消拖拽时干净恢复原状且**不产生撤销记录**；合法位置松手后仅提交 **1 个原子 `MoveClipCommand`**（同时改变时间与轨道时同步移动音频并按需触发 A2 自动分轨），支持单步原子撤销与重做。

### 11.2 修订阶段变更文件清单

| 类型 | 文件路径 | 说明 |
|---|---|---|
| 生产 | `src/main/java/com/director/timeline/model/TimelineTrack.java` | 新增 `addMovedClip`、`addLegacyRestoredClip`、`hasTimeOverlap`；容器片段增删时失效 `ContainerTimelineService` 缓存 |
| 生产 | `src/main/java/com/director/timeline/model/TimelineModel.java` | 新增 `findDuplicateContainerClipConflicts` 与 `hasDuplicateContainerClipConflicts` |
| 生产 | `src/main/java/com/director/timeline/container/ContainerTimelineService.java` | 新增 `locateClipForContainer`；开放 `invalidateContainerIdCache` |
| 生产 | `src/main/java/com/director/timeline/persistence/TimelineModelPersistence.java` | 历史工程重复容器片段加载失败时输出明确日志与状态栏诊断 |
| 生产 | `src/main/java/com/director/timeline/playback/block/TimelineClipBlockController.java` | 仅在循环入口新增冲突容器防护，避免重复片段同时控制同一容器（未改动 B.3 渲染管线） |
| 生产 | `src/main/java/com/director/ui/timeline/commands/MoveClipCommand.java` | 使用 `addMovedClip` 避免纯跨轨移动重生成音频；容器轨重叠拒绝；仅时间变化时同步音频 |
| 生产 | `src/main/java/com/director/ui/timeline/state/ClipboardManager.java` | 收紧 `canPasteToTrack` 容器唯一性检查至 `CONTAINER` 轨道 |
| 生产 | `src/main/java/com/director/ui/timeline/interaction/TimelineDragAndDropHandler.java` | 拒绝重复拖入已在时间线上的容器并提示状态栏反馈 |
| 生产 | `src/main/java/com/director/ui/container/ContainerTreeInteractionHandler.java` | 禁止拖拽已上时间线容器；右键菜单新增「定位时间线片段 (Locate Clip)」 |
| 生产 | `src/main/java/com/director/ui/container/ContainerTreeRenderer.java` | 优化已上时间线容器的提示文案 |
| 生产 | `src/main/java/com/director/ui/timeline/interaction/TimelineClipDragHandler.java` | 实现容器片段自由二维拖拽轻量级 `ContainerDragPreview`、实时冲突检测与原子提交 |
| 生产 | `src/main/java/com/director/ui/timeline/interaction/TimelineInteractionHandler.java` | 暴露 `getDraggedContainerClipPreview`；增加 `Esc` 取消拖拽处理 |
| 生产 | `src/main/java/com/director/ui/timeline/render/TimelineRenderer.java` | 扩展 `DragStateQuery` 并绘制原位虚影与候选位置预览（冲突标红） |
| 生产 | `src/main/java/com/director/ui/panels/TimelinePanel.java` | 接入 `getDraggedContainerClipPreview` 查询 |
| 测试 | `src/test/java/com/director/ui/timeline/audio/Phase273R3AudioConsistencyTest.java` | 按容器唯一所有权修订 `R3-T01`/`R3-T02`/`R3-T04`/`R3-T10` |
| 测试 | `src/test/java/com/director/ui/timeline/interaction/Phase273R3ContainerOwnershipAnd2DDragTest.java` | 新增容器唯一性、禁止复制、On Timeline/Locate Clip、历史冲突诊断、跨轨移动与自由二维拖拽全量专项测试（7 项） |

### 11.3 全量构建与 JUnit XML 实际执行统计

执行命令：`.\gradlew.bat test build --rerun-tasks`

| 指标 | 实际结果 |
|---|---|
| 构建状态 | `BUILD SUCCESSFUL in 1m` |
| Test Suites | `476` |
| Total | `2,892` |
| Passed | `2,889` |
| Failures | `0` |
| Errors | `0` |
| Skipped | `3`（均为 `FFmpegVideoEncoderIntegrationTest`，未计入通过数） |

### 11.4 冻结模块完整性证明

- **未触碰**：Actor 演员系统（`DEFERRED`）、B.3 渲染管线、`WholeContainerRenderSections`、Sodium / Iris 兼容层、虚实方块渲染交接、`BlockAnimationRenderer.filterActiveEntries`、季节/天气/光照渲染、相机插值与硬切逻辑、鼠标工具交互、视频导出核心渲染与 FFmpeg 编码。
- **唯一最小边界改动**：`TimelineClipBlockController.java` 仅增加 13 行重复容器冲突容器过滤（采样入口前置短路），未修改任何动画求值、区块提交或虚实交接逻辑。

### 11.5 补充真机验收清单

5. **容器面板 On Timeline 与 Locate Clip**：将容器拖入时间线后，确认容器树显示 On Timeline 标识且无法再次拖出；右键点击「定位时间线片段」确认时间线选中并滚动到该片段；删除片段后确认状态自动恢复且可重新拖入。
6. **自由二维拖拽与冲突提示**：在两条容器轨道间同时横向+纵向拖动片段绕过目标轨道已有片段，确认：
   - 拖动到重叠区域或音频轨/锁定轨时出现红色 `[冲突]` 预览，松手后恢复原位且无法撤销；
   - 拖动过程中按 `Esc` 立即取消且不产生撤销记录；
   - 拖到目标轨道合法位置（含首尾相接）松手后一次性提交，单次 `Ctrl+Z` / `Ctrl+Y` 同步恢复轨道、时间及音频状态；
   - 仅纵向切换容器轨道不触发音频重生成与方块闪烁；同时移动时间导致音频重叠时自动分轨至新音频轨。
