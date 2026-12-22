# Director Phase 2.7.4.1-A — Project Archive Safety Audit
## 工程包安全与工作区隔离专项审查报告（AUDIT ONLY）

---

## 1. 审查基线

| 项目 | 值 |
| :--- | :--- |
| 仓库 | `Theopote/Director_Mod` |
| 执行模式 | **AUDIT ONLY**（生产代码修改：`0` 文件） |
| 实际审查基线 Commit SHA | `6665d0fdfeb7c1b117ea7c8021995a16cc45cb9a` |
| 参考提交 | `6665d0fdfeb7c1b117ea7c8021995a16cc45cb9a`（`feat(project): 支持 .director 工程包的打开与另存为`） |
| 前序 R1 基线 Commit | `d7a013bb`（`fix(timeline-persistence): 修复时间线持久化缺陷并实现事务式重置`） |
| 新增文件 | `src/test/java/com/director/persistence/Phase2741ArchiveSafetyAuditTest.java`（25 项审计测试）、本报告 |
| 冻结范围核查 | B.3 渲染管线、Sodium/Iris、大型容器交接、容器唯一性/二维拖拽、音频 A2、相机、环境、UX.1、视频导出、演员系统、DTO 均 **0 修改** |

---

## 2. 工程包完整架构

当前 `.director` 工程包采用 **ZIP + JSON + 压缩 NBT** 格式（Format v1，定义于 `DirectorProjectArchive.java:45-65`）：

```
<project>.director (ZIP)
├── manifest.json        # Pretty JSON（上限 1 MiB）: formatVersion, createdAt, worldId,
│                        # timelineSchemaVersion, hasContainers, containerCount, trackCount
├── timeline_model.json  # Compact JSON（上限 64 MiB）: TimelineModelPersistence.TimelineDTO
└── containers.dat       # 可选，压缩 NBT（加载上限 256 MiB / 解压 NBT 追踪 512 MiB）:
                         # ContainerPersistence.exportToBytes()（仅 containerCount > 0 时写入）
```

同时 `DirectorProjectArchive.loadArchive()`（`L181-185`）兼容以 `.json` 结尾的独立时间线文件，路由至 `loadStandaloneTimelineJson()`（`L260-276`）。

---

## 3. 保存及加载调用链

### 3.1 另存为（Save Project As — `Ctrl+Shift+S`）

```
MenuBarPanel.renderFileMenu (L239-241) / ShortcutActions.PROJECT_SAVE_AS (L67-70)
  → ProjectCommandsImpl.saveProjectAs() (L215-274)
    ├─ 入口检查 VideoExportManager.getInstance().isExporting() (L216)
    ├─ AtomicBoolean FILE_DIALOG_OPEN 防重入 (L224)
    ├─ 后台守护线程 "director-save-project-as-dialog" 调用 TinyFileDialogs.tinyfd_saveFileDialog (L228-244)
    └─ runOnClientThread() (L248-270)
         ├─ 二次检查 isExporting() (L257)
         └─ DirectorProjectArchive.saveArchive() (L112-163)
              ├─ normalizeSavePath() 自动补全 .director (L98-106)
              ├─ TimelineModelPersistence.toDTO() + compact GSON (L121-126, 校验 <= 64 MiB)
              ├─ ContainerPersistence.exportToBytes() (L128-133, 仅 containerCount > 0)
              ├─ 生成 manifest.json (L135-143)
              └─ AtomicFileWriter.write() 原子写入 ZIP (L146-154)
```

### 3.2 打开项目（Open Project — `Ctrl+O`）

```
MenuBarPanel.renderFileMenu (L223-225) / ShortcutActions.PROJECT_RELOAD (L59-62)
  → ProjectCommandsImpl.openProject() (L72-148)
    ├─ 入口检查 isExporting() (L73) & FILE_DIALOG_OPEN (L81)
    ├─ 后台守护线程 "director-open-project-dialog" 调用 TinyFileDialogs.tinyfd_openFileDialog (L85-103)
    └─ runOnClientThread() (L107-144)
         ├─ 二次检查 isExporting() (L116)
         ├─ cancelPendingRecoveredSave() (L120)
         ├─ DirectorProjectArchive.loadArchive() (L123-124)
         │    ├─ 若 *.json → loadStandaloneTimelineJson() (L183-185, L260-276)
         │    ├─ 读取 ZIP 条目 manifest/timeline/containers (L192-207)
         │    ├─ 预校验 manifest.formatVersion <= 1, timelineDto != null, validateArchiveBytes() (L213-230)
         │    ├─ 暂存模型试加载: TimelineModelPersistence.fromDTO(dto, staging, ...) (L233-235)
         │    ├─ 提交容器: ContainerPersistence.importFromBytes() (L239-241, 仅 containerBytes != null)
         │    ├─ 提交时间线: TimelineModelPersistence.fromDTO(dto, liveModel, ...) (L242)
         │    └─ 计算 crossWorldWarning (L244-249) ← 晚于提交！
         ├─ containerTimeline().remapContainerReferences() (L130)
         ├─ timelineModel.save() (L133, 未检查返回值！)
         └─ if (result.containerCount() > 0) ContainerPersistence.saveForCurrentWorld() (L134-136)
```

---

## 4. 世界身份及维度隔离（ARC-01）

- **状态：`CONFIRMED`（P1）**
- **源码证据**：
  1. `WorldIdentifier.getCurrentWorldId()`（`WorldIdentifier.java:43-98, 105-150`）：
     - 单人世界优先基于存档目录名 `getWorldSavePath().getFileName()` + `sanitizeWorldName()` 生成；若重命名目录或复制存档到新目录，世界 ID 会变化；若未连接世界/无头测试，返回 `"default"`。
     - 注释明确说明**同一存档的不同维度（主世界、下界、末地）故意共享同一个 `worldId`**（`WorldIdentifier.java:56, 102-104`），不区分维度。
     - 多人服务器无 `client.getServer()` 时，回退到 `worldKey` 的 `namespace + "_" + path`（如 `minecraft_overworld`，`L136-144`），不同服务器的主世界可能碰撞为同一 ID。
  2. `DirectorProjectArchive.loadArchive()`（`DirectorProjectArchive.java:237-253`）：
     - `ContainerPersistence.importFromBytes()`（`L240`）与 `TimelineModelPersistence.fromDTO()`（`L242`）均在 `crossWorld` 校验（`L244-249`）**之前**执行。
     - 检测到跨世界时仅设置 `crossWorldWarning = true` 并显示状态栏提示，**并未在提交前拒绝加载**。
  3. 维度隔离缺失：
     - `Container` 在 NBT 中记录了 `"level"` 维度键（`ContainerPersistence.java:730-732`），但 `Manifest`（`DirectorProjectArchive.java:57-65`）没有任何维度字段，`loadArchive()` 也未校验容器的 `levelKey` 与当前客户端世界维度是否匹配。
- **潜在影响**：在世界 B 或不同维度打开含容器坐标的工程包并播放建造/拆除动画，会针对当前世界相同坐标上的无关方块触发可见性/交接操作。
- **审计测试验证**：`ARC-T02`、`ARC-T03` 均已复现并证实。

---

## 5. 工程替换语义（ARC-02）

- **状态：`CONFIRMED`（P1）**
- **源码证据**：
  1. `DirectorProjectArchive.saveArchive()`（`L130-133, 150-152`）：仅在 `containerManager.getContainerCount() > 0` 时写入 `containers.dat`。
  2. `DirectorProjectArchive.loadArchive()`（`L239-241`）：仅在 `containerBytes != null && containerManager != null` 时调用 `ContainerPersistence.importFromBytes()`（其内部执行 `manager.clear()`）。
  3. `ProjectCommandsImpl.openProject()`（`L134-136`）：仅在 `result.containerCount() > 0` 时调用 `ContainerPersistence.saveForCurrentWorld(containerManager)`。
- **缺陷表现**：
  - 工程 A（含容器）→ 打开工程 B（空容器 `.director`）：内存中 `ContainerManager` 仍保留 A 的全部容器，后续保存 B 会将 A 的容器错误污染进 B。
  - 即使未来在 `loadArchive` 中清空空容器工程的内存 `ContainerManager`，若 `ProjectCommandsImpl.java:134` 仍保留 `if (result.containerCount() > 0)`，当前世界磁盘上的 `containers.dat` 仍会残留旧工程的容器，重启后旧容器复活。
  - 独立 `.json` 时间线加载（`L260-276`）保留当前容器是合理的，但状态栏仅提示“已加载项目：xxx（N 轨道 / 0 容器）”，未明确告知用户“仅导入时间线，当前容器保持不变”。
- **审计测试验证**：`ARC-T04` 已复现并证实；`ARC-T05` 验证非空容器工程间连续切换可正常替换。

---

## 6. 事务边界及失败路径（ARC-03）

- **状态：`CONFIRMED`（P1）**
- **源码证据**：
  1. **暂存阶段存在全局副作用**：`DirectorProjectArchive.java:233-235` 调用 `TimelineModelPersistence.fromDTO(timelineDto, staging, ...)`，而 `restoreDTO()` 在 `TimelineModelPersistence.java:1815` 无条件调用 `WorldFocusService.getInstance().onProjectSwitched()`；若后续提交失败，全局定位会话状态已被重置。
  2. **跨领域提交非原子（容器先于时间线提交且无回滚）**：
     - `DirectorProjectArchive.java:240` 先调用 `ContainerPersistence.importFromBytes()`（执行 `clearEncodedCache()` → `manager.clear()` → `manager.restoreHierarchyBulk()`），**此时旧容器已在内存中销毁**。
     - `L242` 再调用 `TimelineModelPersistence.fromDTO(timelineDto, liveModel, viewportState)`。虽然 `staging` 已跑过一次 `fromDTO`，但 `staging` 使用 `TimelineAudioLoadHook.NOOP`，而 `liveModel` 挂有真实的 `TimelineAudioService` hook（`TimelineModelPersistence.java:1127, 1834`）以及真实的 `ModelChangeListener` / `TrackStructureListener`。
     - 若 `liveModel` 提交阶段（例如 `audioHook.setTimelineModel(liveModel)`）抛出异常，`loadArchive()` 捕获异常并返回 `LoadResult.fail()`，但 `containerManager` 与 `liveModel` 已被部分替换且**无任何回滚**。
  3. **`ContainerPersistence.importFromBytes()` 内部若 `restoreHierarchyBulk()` 异常**：`manager.clear()`（`ContainerPersistence.java:150`）已清空旧容器，无旧容器快照回滚。
  4. **工程切换后的工作区编辑态未完整清理**：`ProjectCommandsImpl.openProject()`（`L120-143`）未像 `TimelinePanel.resetWorkspace()`（`TimelinePanel.java:589, 599-605`）那样调用 `cancelInteraction()`、`clipboard.clear()`、`ActorSelectionHub.clearSelection()`、`ActorAnimationEditingLifecycle.cancelTransientWork()`。（注：`TimelineCommandHistory` 通过监听 `project_restored` 事件会自动清空撤销栈，见 `TimelineCommandHistory.java:37`；`TimelineModel.commitRestoredState` 会停止播放 `playing = false` 并递增 `projectRevision` / `audioSeekRevision`。）
  5. **不会修改世界方块**：`ContainerPersistence.importFromBytes()` 在 `loading = true` 保护下执行 `manager.clear()`，`ContainerManager.clear()`（`ContainerManager.java:1640, 1656, 1662`）在 `isLoading() == true` 时跳过世界方块恢复与时间线片段删除。
- **审计测试验证**：`ARC-T06`、`ARC-T08` 通过（解析预校验失败不破坏原状态）；`ARC-T07` 成功复现“容器已提交、时间线 hook 失败后容器残留半提交状态”。

---

## 7. 统一时间线恢复语义、SAVE_GUARD 与 dirty 状态（ARC-04 & ARC-06）

### 7.1 ARC-04：统一时间线恢复语义

- **状态：`CONFIRMED`（P1）**
- **对比矩阵**：

| 行为项 | `loadFromFile()` (`L2652`) | `loadArchive()` (`L169`) | `loadStandaloneTimelineJson()` (`L260`) |
| :--- | :--- | :--- | :--- |
| Schema 版本校验 (`0..2`) | ✅ `migrate()` | ✅ `migrate()` | ✅ `migrate()` |
| 内部暂存模型 (`restoreDTO`) | ✅ | ✅（双重暂存） | ✅（`fromDTO` 内部暂存，**注：并非直接修改 `liveModel`**） |
| 未知轨道不转 `CONTAINER` | ✅ 抛异常 → 局部恢复 | ✅ 抛异常 → 整包拒绝 | ✅ 抛异常 → 整文件拒绝 |
| 局部恢复 + 原始备份 + `SAVE_GUARD` | ✅ (`recoverTracks=true`) | ❌ (`recoverTracks=false`) | ❌ (`recoverTracks=false`) |
| `hasUnknownActorClips` 备份 | ✅ (`L2669-2674`) | ❌ 跳过 | ❌ 跳过 |
| `AudioEvent.id` 稳定 UUID | ✅ | ✅ | ✅ |
| `AudioTrack.trackVolume`（含 `0.0f`） | ✅ | ✅ | ✅ |
| 容器唯一所有权拒绝重复片段 | ✅ (`L1557-1568`) | ✅ | ✅ |
| 用户删除音频不自动重生 | ✅ (`TimelineAudioService.java:388-396`) | ✅ | ✅ |

- **关键发现**：
  - 纠正一点细节：`loadStandaloneTimelineJson()` 调用的 `TimelineModelPersistence.fromDTO()` 内部**确实**在 `restoreDTO()` 中使用了暂存 `TimelineModel`（`L1125`），因此 JSON 合法性校验失败不会直接污染 `liveModel`（`ARC-T09` 证实）。
  - 但 `loadArchive()` 与 `loadStandaloneTimelineJson()` 均绕过了 `loadFromFile()` 的恢复上下文管理（`clearRecoveryContext()` / `markRecoveredPartialLoad()` / `SAVE_GUARD`），带来与 `SAVE_GUARD` 的状态撕裂（见 7.2）。

### 7.2 ARC-06：工程保存归属、`SAVE_GUARD` 与 dirty 状态

- **状态：`CONFIRMED`（P1）**
- **操作归属矩阵**：

| 操作 | 读取路径 | 写入路径 | dirty / 保护状态 |
| :--- | :--- | :--- | :--- |
| `AutoSaveManager` (`AutoSaveManager.java:26-62`) | 内存 `TimelineModel` | 当前世界 `saves/<w>/director/timeline_model.json` | 仅在 `model.save()` 返回 `true` 时清 `dirty`；受 `SAVE_GUARD` 保护 |
| `Save (Ctrl+S)` (`ProjectCommandsImpl.java:151-163`) | 内存 `TimelineModel` + Actor 域 | 当前世界目录 | 若 `isRecoveredPartialLoad()` 弹出覆盖确认 |
| `Save As (Ctrl+Shift+S)` (`ProjectCommandsImpl.java:215-274`) | 内存 `TimelineModel` + `ContainerManager` | 用户选择的 `*.director` | **不修改**当前世界主存档（`ARC-T19` 通过）；**但未阻断 `isRecoveredPartialLoad()` 下的另存为提示**（属于 `RISK`） |
| `Open Project (Ctrl+O)` (`ProjectCommandsImpl.java:72-148`) | 用户选择的 `*.director` / `*.json` | 立即调用 `timelineModel.save()`（`L133`）与 `ContainerPersistence.saveForCurrentWorld()`（`L135`） | **缺陷 1**：打开前**未检查未保存修改（dirty）**也无确认提示；**缺陷 2**：未检查 `timelineModel.save()` 返回值——若原世界处于 `recoveredPartialLoad` 或 `SAVE_GUARD` 锁定状态，加载新工程后 `recoveredPartialLoad` 未清理，`timelineModel.save()` 静默返回 `false`，导致内存是新工程而磁盘仍是损坏旧工程，且状态栏仍提示“已加载项目”！ |
| `Reload Current World` (`ProjectCommandsImpl.java:55-69`) | 当前世界目录 | 无 | 仅重载 `timelineModel.reload()`，未显式重载容器 |
| `New Project (Ctrl+N)` (`TimelinePanel.java:582-594`) | 无 | 事务式写入空工程 + `.pre-reset.bak` | 完整事务保护 |

---

## 8. 工程包完整性、ZIP 安全与容量对称性（ARC-05, ARC-07, ARC-10）

### 8.1 ARC-05：工程包完整性校验

- **状态：`CONFIRMED`（P1）**
- **逐项核查结果**：

| 校验项 | 当前行为 (`DirectorProjectArchive.java`) | 结论 |
| :--- | :--- | :--- |
| `manifest.json` 缺失 | `manifestBytes == null` 时允许继续加载 (`L214`) | `CONFIRMED` (`ARC-T12`) |
| `manifest.json` 为 `null` / 空对象 `{}` | `manifest == null` 或 `formatVersion == 0` 均允许 (`L215-218`) | `CONFIRMED` (`ARC-T10`) |
| `manifest.formatVersion <= 0` | 仅检查 `> FORMAT_VERSION`，未检查 `< 1` (`L216`) | `CONFIRMED` (`ARC-T10`) |
| `timeline_model.json` 缺失 | 拒绝 (`L209-211`) | `PASS` |
| 未来时间线 / 容器 NBT Schema | 均拒绝 (`TimelineModelPersistence.java:1091`, `ContainerPersistence.java:453`) | `PASS` (`ARC-T10`) |
| 重复 ZIP 条目 | 无去重集合，后出现条目静默覆盖前者 (`L194-206`) | `CONFIRMED` (`ARC-T13`) |
| Manifest 统计与实际数据不一致 (`hasContainers`, `containerCount`, `trackCount`, `timelineSchemaVersion`) | 完全未校验 | `CONFIRMED` (`ARC-T14`) |
| 损坏 NBT / 截断 ZIP | 拒绝 (`validateArchiveBytes`, `ZipInputStream`) | `PASS` (`ARC-T06`, `ARC-T08`) |
| 容器 ID 冲突 / 循环父节点 | `ContainerPersistence.decodeContainers()` (`L529-581`) 自动修复/隔离为根，但在 `.director` 校验中未向用户报告 | `RISK` |
| 时间线容器片段引用不存在的容器 (`boundContainerId`) | 完全未校验，静默接受悬空引用 | `CONFIRMED` (`ARC-T15`) |
| 同一容器多个动画片段 | `TimelineTrack.addClip` 拒绝 (`TimelineModelPersistence.java:1557-1568`) | `PASS` (`ARC-T16`) |

### 8.2 ARC-07：ZIP 安全与容量限制

- **状态：`CONFIRMED`（P2）**
- **源码证据**（`DirectorProjectArchive.java:51-53, 192-207, 285-298`）：
  - ✅ 已知条目分别有单条目解压上限：`manifest.json` ≤ 1 MiB、`timeline_model.json` ≤ 64 MiB、`containers.dat` ≤ 256 MiB；NBT 解码有 `NbtSizeTracker.of(512 MiB)` 与方块数上限（`MAX_CONTAINERS=10,000`, `MAX_TOTAL_BLOCK_ENTRIES=4,000,000`）。
  - ❌ **无 ZIP 条目总数上限**，攻击性或损坏 ZIP 可包含数万个条目拖慢遍历。
  - ❌ **无全部条目累计解压字节上限**，且对未知条目直接跳过（`L199-205`），不检查条目名合法性或数量（`ARC-T23` 证实 200 个未知条目被静默接受）。
  - ❌ **无重复条目检测**（`ARC-T13`）。
  - ❌ **无高压缩比（ZIP Bomb）早期拦截**，虽在单条目达到 64/256 MiB 时中断，但重复同名条目可多次触发分配。
  - ✅ 临时文件通过 `AtomicFileWriter.write()` 在 `finally` 中 `Files.deleteIfExists(temp)`（`AtomicFileWriter.java:49`），清理正确。

### 8.3 ARC-10：保存与加载对称性

- **状态：`CONFIRMED`（P2）**
- **源码证据**（`DirectorProjectArchive.java:120-144`）：
  - `timelineBytes.length > MAX_TIMELINE_BYTES`（64 MiB）：保存端已校验（`L124`），对称 ✅。
  - `containerBytes.length > MAX_CONTAINERS_BYTES`（256 MiB）：**保存端缺失校验**（`L130-133`），极端大型容器可能导出成功却在加载端 `L204` 被拒绝 ❌。
  - `manifestBytes.length > MAX_MANIFEST_BYTES`（1 MiB）：保存端缺失校验（`L143`，正常极小但建议补齐对称检查）。
  - `ContainerPersistence.exportToBytes()`（`ContainerPersistence.java:102-119`）未调用 `validateDecodeBudget(list)`（对比世界保存 `writeVerified` 在 `L464` 调用了 `validateDecodeBudget`），存在导出超预算容器后加载被 `validateDecodeBudget` 拒绝的不对称风险 ❌。

---

## 9. 异步文件对话框生命周期（ARC-08）

- **状态：`CONFIRMED`（P1）**
- **源码证据**（`ProjectCommandsImpl.java:29, 72-148, 215-274`）：
  1. `FILE_DIALOG_OPEN` 为 `static final AtomicBoolean`（`L29`），能防止同进程内并发弹出两个文件框 ✅。
  2. `openProject()` 与 `saveProjectAs()` 在弹出系统文件框期间，**未捕获以下会话令牌**：
     - 当前世界标识 `WorldIdentifier.getCurrentWorldId()` / `WorldIdentifier.getWorldSavePath()`；
     - 当前时间线工程代次 `timelineModel.getProjectRevision()`；
     - Director 界面是否仍处于打开状态。
  3. 后台线程结束后切回 `runOnClientThread()`（`L107, L248`），仅重新校验了 `VideoExportManager.getInstance().isExporting()`（`L116, L257`）：
     - 若用户在文件框打开期间**切换世界、新建工程、退出 Director 或断连**，选定文件后的回调仍会继续执行，将旧世界选中的 `.director` 写入新世界，或把新世界数据导出到旧世界触发的另存为路径。
  4. `ARC-T21` 已从类结构证实无对话框会话/世界/代次守卫字段；`ARC-T22` 确认导出态检查点存在。

---

## 10. 外部资源依赖矩阵（ARC-09）

- **状态：`RISK`（P2 — 已完整盘点，本轮不开发资源打包）**

| 资源类型 | 是否内嵌于 `.director` | 是否外部引用 | 缺失时行为 | 跨世界/跨机可移植性 | 源码位置 |
| :--- | :--- | :--- | :--- | :--- | :--- |
| 容器方块快照 & 坐标 | ✅ 内嵌 (`containers.dat`) | 依赖世界维度与方块注册表 | 容器加载按注册表解析；未知方块回退空气/默认 | 仅同世界同模组环境安全 | `ContainerPersistence.java:678-736` |
| Minecraft 音效事件 (`AudioEvent.soundId`) | 仅存字符串 ID (`timeline_model.json`) | 外部引用游戏/资源包音效注册表 | 播放/导出跳过无法解析的声音 | 依赖相同资源包/模组音效 | `AudioEvent.java:46`, `TimelineModelPersistence.java:2516` |
| 用户导入的外部音频文件 | ❌ 当前版本无外部音频文件模型（`AudioTrack` 仅存 `AudioEvent`） | 无 | N/A | N/A | `AudioTrack.java`, `AudioEvent.java` |
| 体素图形 (`VoxelGraphic`) | ✅ 内嵌位图/mask/structure (`timeline_model.json`) | 依赖方块材质/注册表（不依赖本机字体，`VoxelGraphic.java:7`） | 缺失方块状态回退默认 | 较高（需同方块注册表） | `VoxelGraphic.java:7-10` |
| 灯光参数 (`PointLight` / `LightGroup`) | ✅ 内嵌 (`timeline_model.json`) | 依赖世界坐标；附着光源引用演员 UUID | 附着目标缺失时按静态坐标/忽略 | 依赖同世界坐标 | `PointLight.java:7-10` |
| 摄像机路径 (`CameraKeyframe` / `PathClip`) | ✅ 内嵌 (`timeline_model.json`) | `FollowPathClip` / `lookAtActorId` 引用演员 UUID | 缺失目标回退 `fallback` | 依赖同世界坐标 | `TimelineModelPersistence.java:960-1047` |
| 演员配置、路径、自定义模型/骨骼/皮肤/动画资产 | ❌ **未内嵌**（仅存 `actorTrackPayload` 引用 ID） | 外部引用 `ActorRegistry`、`ActorPathLibrary`、`AnimationAssetLibrary`、`CustomRigLibrary`、`CustomModelLibrary` 及皮肤文件（均按世界存于 `saves/<world>/director/...`） | 跨世界打开后演员实体/模型/动画资产/皮肤可能缺失 | **低**（依赖原世界 `director/` 下 6 个演员域持久化文件） | `TimelineModel.java:293-300`, `ActorSkinTextureManager.java:164` |
| 世界与维度绑定 | 仅 `manifest.worldId`（无维度） | 强依赖原 Minecraft 存档地形与维度 | 跨世界坐标错位风险 | **低**（v1 应限制同世界） | `WorldIdentifier.java:43-150`, `DirectorProjectArchive.java:60` |
| 资源包 / 模组 / 方块注册表 | ❌ 未记录依赖清单 | 外部运行环境 | 缺失模组方块无法正确还原 | 依赖相同模组列表 | `ContainerPersistence.java:691-710` |

---

## 11. ARC-01 至 ARC-10 逐项结论总表

| 编号 | 审查项 | 优先级 | 结论标记 | 核心事实摘要 |
| :--- | :--- | :--- | :--- | :--- |
| **ARC-01** | 跨世界及维度安全 | P1 | **CONFIRMED** | 跨世界检查在容器与时间线提交之后（`L240-249`），且未默认拒绝；Manifest 缺失维度信息 |
| **ARC-02** | 完整工程替换语义 | P1 | **CONFIRMED** | 空容器工程不写 `containers.dat`，加载时不清空旧 `ContainerManager`（`L239`），磁盘也不清空（`ProjectCommandsImpl.java:134`） |
| **ARC-03** | 加载事务与失败回滚 | P1 | **CONFIRMED** | 容器先于 `liveModel` 提交且无回滚（`ARC-T07` 复现）；暂存加载会触发 `WorldFocusService.onProjectSwitched()` 副作用 |
| **ARC-04** | 统一时间线恢复语义 | P1 | **CONFIRMED** | `loadStandaloneTimelineJson` 虽经 `fromDTO` 内部暂存，但与 `loadArchive` 均绕过 `loadFromFile` 的恢复/备份/`SAVE_GUARD` 语义 |
| **ARC-05** | 工程包完整性校验 | P1 | **CONFIRMED** | 允许缺失/空/0 版本 Manifest、允许重复 ZIP 条目、未校验 Manifest 统计一致性与悬空容器引用 |
| **ARC-06** | 保存归属、`SAVE_GUARD` 与 dirty | P1 | **CONFIRMED** | `openProject()` 不提示未保存修改、忽略 `timelineModel.save()` 失败返回值，在原工程处于 `recoveredPartialLoad` 时会导致内存与磁盘静默分裂 |
| **ARC-07** | ZIP 安全与容量限制 | P2 | **CONFIRMED** | 缺少 ZIP 条目总数上限、累计解压字节上限、重复条目拒绝及未知条目限制 |
| **ARC-08** | 异步文件对话框生命周期 | P1 | **CONFIRMED** | 后台文件选择线程未绑定世界 ID 与 `projectRevision`，切换世界/新建工程/退出界面后旧回调仍会执行 |
| **ARC-09** | 外部资源依赖清单 | P2 | **RISK** | 演员注册表/路径/自定义模型/骨骼/动画资产/皮肤均未内嵌于 `.director`，跨世界不可移植 |
| **ARC-10** | 保存与加载对称性 | P2 | **CONFIRMED** | `saveArchive` 缺失 `containerBytes > 256 MiB` 检查，`exportToBytes` 缺失 `validateDecodeBudget` 检查 |

---

## 12. 新发现缺陷（补充）

1. **ARC-NEW-01（P1，`CONFIRMED`）**：`ProjectCommandsImpl.openProject()`（`L133`）调用 `timelineModel.save()` 未检查返回值，且加载 `.director` 成功前未处理原工程的 `recoveredPartialLoad` 保护状态，可能导致“内存已切换到新工程，但当前世界主存档因旧 `SAVE_GUARD` 锁定而保存失败，UI 仍提示加载成功”。
2. **ARC-NEW-02（P2，`CONFIRMED`）**：`ProjectCommandsImpl.openProject()`（`L120-143`）加载新工程后未清理交互态、剪贴板与演员选中态（对比 `TimelinePanel.resetWorkspace()` 的 `clearWorkspaceEditingState()`）。
3. **ARC-NEW-03（P2，`CONFIRMED`）**：`TimelineModelPersistence.restoreDTO()`（`L1815`）在暂存试加载阶段即触发全局 `WorldFocusService.getInstance().onProjectSwitched()`，违反“暂存阶段零全局副作用”原则。

---

## 13. 自动化测试与构建验证结果

执行命令：`.\gradlew.bat test build --rerun-tasks`

| 指标 | 实测结果 |
| :--- | :--- |
| 构建状态 | **`BUILD SUCCESSFUL`**（耗时 `1m 6s`） |
| 测试套件 (Suites) | **481** |
| 测试总数 (Total) | **2,950** |
| 通过 (Passed) | **2,947** |
| 失败 (Failures) | **0** |
| 错误 (Errors) | **0** |
| 跳过 (Skipped) | **3**（原有 FFmpeg 集成测试） |
| R1 回归套件 (`Phase2741R1PersistenceFixTest`) | **7 / 7 通过**（未被削弱） |
| 本轮审计套件 (`Phase2741ArchiveSafetyAuditTest`) | **25 / 25 通过**（含明确标记 `[DEFECT REPRODUCTION]` 的缺陷复现用例） |

### 审计用例（`ARC-T01` ~ `ARC-T25`）明细

| 用例 | 覆盖内容 | 结果 | 用途类型 |
| :--- | :--- | :--- | :--- |
| `ARC-T01` | 同世界完整工程往返（容器+灯光+相机+标记） | PASS | 正向验证 |
| `ARC-T02` | 跨世界加载在提交后才检查 `worldId` | PASS | `[DEFECT REPRODUCTION]` (ARC-01) |
| `ARC-T03` | Manifest v1 缺失维度字段 | PASS | `[DEFECT REPRODUCTION]` (ARC-01) |
| `ARC-T04` | 非空容器工程切换为空容器工程残留旧容器 | PASS | `[DEFECT REPRODUCTION]` (ARC-02) |
| `ARC-T05` | 连续切换多个非空工程 | PASS | 正向验证 |
| `ARC-T06` | 损坏容器 NBT 在预校验阶段拦截 | PASS | 正向验证 |
| `ARC-T07` | 容器提交后时间线 hook 失败导致容器半提交 | PASS | `[DEFECT REPRODUCTION]` (ARC-03) |
| `ARC-T08` | 截断 ZIP 失败保留原工程与容器 | PASS | 正向验证 |
| `ARC-T09` | 独立 JSON 非法片段范围被拒且不污染实时模型 | PASS | 正向验证 |
| `ARC-T10` | 未来 Schema 被拒，但 `formatVersion=0` 未被拒 | PASS | 正向 + `[DEFECT REPRODUCTION]` (ARC-05) |
| `ARC-T11` | 未知轨道在归档中硬失败（不转为 `CONTAINER`） | PASS | 语义差异记录 (ARC-04) |
| `ARC-T12` | 缺失 `manifest.json` 当前被允许 | PASS | `[DEFECT REPRODUCTION]` (ARC-05) |
| `ARC-T13` | 重复 ZIP 条目静默后写覆盖 | PASS | `[DEFECT REPRODUCTION]` (ARC-05/07) |
| `ARC-T14` | Manifest 统计/Schema 与实际内容不一致未被拦截 | PASS | `[DEFECT REPRODUCTION]` (ARC-05) |
| `ARC-T15` | 悬空容器引用 `boundContainerId` 未被拦截 | PASS | `[DEFECT REPRODUCTION]` (ARC-05) |
| `ARC-T16` | 同容器多动画片段在归档加载时被拒绝 | PASS | 正向验证 |
| `ARC-T17` | `AudioEvent` 稳定 UUID 二次往返一致 | PASS | 正向验证 |
| `ARC-T18` | 音轨音量（含 `0.0f`）往返一致 | PASS | 正向验证 |
| `ARC-T19` | 另存为不改动当前世界 `timeline_model.json` / `containers.dat` | PASS | 正向验证 |
| `ARC-T20` | 加载失败不清除 `AutoSaveManager` dirty 与 `recoveredPartialLoad` | PASS | 正向验证 |
| `ARC-T21` | `ProjectCommandsImpl` 缺失对话框世界/代次守卫 | PASS | `[DEFECT REPRODUCTION]` (ARC-08) |
| `ARC-T22` | 导出状态检查入口核验 | PASS | 结构核验 |
| `ARC-T23` | Manifest 超 1 MiB 被拒，但 200 个未知条目无限制 | PASS | 正向 + `[DEFECT REPRODUCTION]` (ARC-07) |
| `ARC-T24` | 2000 音频事件 + 500 方块容器大型工程往返 | PASS | 正向验证 |
| `ARC-T25` | 用户主动删除的音频在加载后不会自动重生 | PASS | 正向验证 |

---

## 14. 真机验收建议（自动化无法完全覆盖部分）

1. **跨世界真实存档切换**：在单人世界 A 另存为 `A.director`，退出进入世界 B 后尝试打开 `A.director`，确认被前置拦截且世界 B 现有容器与方块零改动。
2. **文件对话框期间切档/退界面**：在 Windows/macOS 原生文件选择框弹出后，不关闭对话框先切换或关闭 Director，再点击确定，确认旧回调被丢弃且不报错。
3. **空容器工程替换后重启游戏**：世界内有容器 A → 打开空容器 `Empty.director` → 关闭并重进世界，确认容器 A 不会复活。
4. **导出进行中菜单与快捷键拦截**：视频导出期间按 `Ctrl+O` / `Ctrl+Shift+S` 及点击文件菜单，确认均被拒绝。

---

## 15. 最小修复方案及优先级建议（待授权后实施）

建议作为 **Phase 2.7.4.1-A-R1（工程包安全定点修复）** 实施，保持现有 `.director` Format v1 架构与 `World Workspace + Project Snapshot` 语义，不做大重构：

1. **P1（首轮必修）**：
   - **ARC-01**：在 `DirectorProjectArchive.loadArchive()` 提交前执行 `worldId`（及可选维度提示/校验）检查，v1 默认拒绝跨世界 `.director` 加载。
   - **ARC-02**：空容器 `.director` 始终采用整体替换语义——提交时清空 `ContainerManager`，并在 `ProjectCommandsImpl.openProject()` 中对完整工程包无条件同步落盘 `ContainerPersistence.saveForCurrentWorld(containerManager)`；独立 `.json` 保持仅导入时间线并在状态栏明确提示。
   - **ARC-03**：在提交容器前先用 `ContainerPersistence.exportToBytes()` 捕获旧容器内存快照，若后续 `liveModel` 提交抛异常则立即回滚容器；并确保 `TimelineModelPersistence` 暂存阶段不触发 `WorldFocusService.onProjectSwitched()`。
   - **ARC-05**：强制要求 `manifest.json` 存在且 `formatVersion == FORMAT_VERSION`；拒绝重复 ZIP 条目；校验 `manifest.hasContainers`、`containerCount`、`trackCount`、`timelineSchemaVersion` 一致性；校验非空容器引用存在性（悬空引用拒绝或明确报错）。
   - **ARC-06 / ARC-NEW-01**：采用 `World Workspace + Project Snapshot` 语义；打开工程前若存在未保存修改或 `recoveredPartialLoad` 提供明确阻断/确认；检查 `timelineModel.save()` 返回值并在失败时报告用户。
   - **ARC-08**：在 `ProjectCommandsImpl.openProject()` 与 `saveProjectAs()` 启动对话框线程前捕获 `(worldId, worldSavePath, projectRevision)`，回调回到客户端线程时先校验三者一致且界面仍活动，否则静默取消并提示会话已过期。
2. **P2（同批低风险加固）**：
   - **ARC-07**：为 ZIP 读取增加条目数上限（如 64）、累计解压上限（如 320 MiB）、拒绝未知条目或限制其大小与数量。
   - **ARC-10**：在 `saveArchive()` 中补齐 `containerBytes.length > MAX_CONTAINERS_BYTES`、`manifestBytes.length > MAX_MANIFEST_BYTES` 检查，并在 `ContainerPersistence.exportToBytes()` 中调用 `validateDecodeBudget()`。

---

*本轮严格遵守 AUDIT ONLY 约束，未修改任何生产代码。请复核本报告并下发 Phase 2.7.4.1-A-R1 修复授权。*
