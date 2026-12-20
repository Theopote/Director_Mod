# Director — Phase 2.6.5.3-B.2-C 审查报告
## 容器片段编辑语义与轨道状态专项修复

- **Commit 1 (DIR-053-01 自动淡化修复)**: `7e5b8af5b182aa6c4884834346a8133e794fc730`
- **Commit 2 (DIR-053-02 容器片段属性复制与粘贴)**: `8da4e5572478ce86fdce259c11a1634efb16f275`
- **Commit 3 (DIR-053-03 轨道锁定与隐藏解耦)**: `259a44dd4699609b11ea6a9eb736eb3c82b038b1`
- **Build & Test**: `gradlew.bat test build --rerun-tasks` — **BUILD SUCCESSFUL**（总计 2,687 个测试：通过 2,684，失败 0，跳过 3）

---

## 1. 三个问题的实际根因

### 1.1 DIR-053-01：自动淡化之前片段失效
1. **强制叠加多重前置条件**：`TimelineClipBlockController.applyOcclusionOverrides()` 原本强制要求 `BlockOcclusionResolver.resolveOccludingContainers(...)` 判定为遮挡，且要求之前片段额外开启 `occlusionTransparencyEnabled`，否则完全不应用 `autoFadeOpacity`。
2. **已完成容器的 `SettledBlockSections` 睡眠缓存未感知透明度变化**：之前已播放完成的容器走 `registerSettledContainerEntries()`，`SettledBlockSections.visit()` 仅检测 `(world, visibleBlocks, blockStoreRevision)`，导致透明度从 `1.0` 变为 `0.35` 时直接跳过该分区、未生成半透明 `RenderEntry`。
3. **跨出片段结束时间时静态分桶未唤醒**：`staticTimeBucket()` 对 `time >= completion` 统一返回 `3`，未区分 `time <= end` 与 `time > end`，导致提前完成动画的片段在越过 `endTime` 时未触发恢复不透明。
4. **多触发源非确定性覆写与暂停编辑刷新缺口**：原实现使用 `currentFrameOpacity.put(id, fadeOpacity)` 直接覆写，受遍历顺序影响且可能抬高原本更低的透明度；`EraseTimelineClipPropertyAdapter` 仅在 `timeChanged` 时调用 `markDirty()`，暂停调整透明度不会触发重算。

### 1.2 DIR-053-02：容器片段无效“复制片段”与缺少属性复制
- 上一阶段（B.2-B）已在 `DuplicateClipCommand` 底层拒绝绑定容器的片段复制（返回 `REJECTED`），但 `TimelineContextMenuFactory.createClipMenu()` 仍为容器片段展示“复制片段 (Ctrl+D)”无效入口；`ClipboardManager.copy()` 也未对容器片段切换为属性白名单复制。

### 1.3 DIR-053-03：轨道锁定与隐藏耦合
- `TimelineClipBlockController` 在 5 处播放/采样路径（`needsClipBlockUpdate`、`blockTrackGateHash`、`update`、`registerWholeContainerEntries`、`applyOcclusionOverrides`）错误地使用了 `!track.isLocked()` 作为播放启用条件，导致锁定轨道会隐藏或冻结 Minecraft 中的方块动画。
- 同时，`MoveClipCommand`、`ResizeClipCommand`、`SetClipLengthCommand`、`DeleteTrackCommand`、`BindClipToContainerCommand`、`RenameClipCommand`、`DuplicateClipCommand` 缺少命令层锁定校验，属性面板（`TimelineClipPropertyAdapter` / `EraseTimelineClipPropertyAdapter`）也缺少锁定只读态保护。

---

## 2. 修改前后的调用链

### DIR-053-01 自动淡化
- **修改前**：属性面板修改 -> `markDirty()`（拆除适配器未调用）-> `applyOcclusionOverrides()`（强依赖遮挡检测 + 目标开关 + `!track.isLocked()` + 覆写透明度）-> `registerSettledContainerEntries()`（被 `SettledBlockSections` 睡眠跳过）。
- **修改后**：属性面板修改 -> `markDirty()` + `TimelineClipBlockController.requestPreviewResync()` -> `applyOcclusionOverrides()`（默认淡化同轨之前已完成且可见容器，可选 `autoFadeOnlyOccluding` 走遮挡过滤，`Math.min` 合成）-> `visualParamsChanged` / `opacity < 0.999f` 重置 `settled` -> `registerSettledContainerEntries()` / `registerWholeContainerEntries()` 提交半透明 `RenderEntry` -> 越过 `endTime` 时 `staticTimeBucket` 从 `3` 切到 `4` 自动恢复。

### DIR-053-02 属性复制与粘贴
- **修改前**：右键容器片段 -> “复制片段” -> `DuplicateClipCommand` -> `REJECTED`。
- **修改后**：右键容器片段 / `Ctrl+C` -> `ClipboardManager.copyContainerClipProperties()` -> 捕获深拷贝 `ContainerClipPropertiesSnapshot` -> 右键目标容器片段 / `Ctrl+V` -> `PasteClipPropertiesCommand`（校验轨道未锁 + 建造/拆除相位兼容）-> 深拷贝写入白名单字段 + 单条 Undo/Redo 记录 + `requestPreviewResync()`。

### DIR-053-03 轨道锁定与隐藏
- **修改前**：`locked=true` 直接使 `trackEnabled=false`，导致方块不显示且停止动画；但部分编辑命令与属性面板未拒绝修改。
- **修改后**：播放路径仅由 `track.isVisible() && !track.isMuted()` 决定；`locked` 仅控制编辑权限，在 UI（灰显只读 + 禁用菜单项）与全部编辑命令层双重拦截。

---

## 3. 修改文件及具体方法

- [`TimelineClip.java`](../../src/main/java/com/director/timeline/model/TimelineClip.java)：新增 `autoFadeOnlyOccluding` 字段及读写/快照/比较方法。
- [`TimelineModelPersistence.java`](../../src/main/java/com/director/timeline/persistence/TimelineModelPersistence.java)：持久化 `autoFadeOnlyOccluding`（默认 `false` 向后兼容）。
- [`SettledBlockSections.java`](../../src/main/java/com/director/timeline/playback/block/SettledBlockSections.java)：新增 `reset()` 方法供透明度/视觉参数变化时唤醒睡眠分区。
- [`TimelineClipBlockController.java`](../../src/main/java/com/director/timeline/playback/block/TimelineClipBlockController.java)：
  - `requestPreviewResync()`、`staticTimeBucket()`、`registerSettledContainerEntries()`、`applyOcclusionOverrides()`、`collectPreviousContainers()`；
  - `needsClipBlockUpdate()`、`blockTrackGateHash()`、`update()`、`registerWholeContainerEntries()` 移除 `!track.isLocked()`。
- [`TimelineClipPropertyUi.java`](../../src/main/java/com/director/ui/properties/adapters/TimelineClipPropertyUi.java)：透明度滑块扩展至 `0.0f–1.0f`，新增“仅淡化遮挡容器”复选框。
- [`TimelineClipPropertyAdapter.java`](../../src/main/java/com/director/ui/properties/adapters/TimelineClipPropertyAdapter.java) & [`EraseTimelineClipPropertyAdapter.java`](../../src/main/java/com/director/ui/properties/adapters/EraseTimelineClipPropertyAdapter.java)：修改触发 `requestPreviewResync()`；轨道锁定时显示只读提示并用 `ImGui.beginDisabled(true)` 保护全部编辑控件。
- [`ContainerClipPropertiesSnapshot.java`](../../src/main/java/com/director/ui/timeline/state/ContainerClipPropertiesSnapshot.java)：白名单深拷贝快照与建造/拆除兼容性校验。
- [`PasteClipPropertiesCommand.java`](../../src/main/java/com/director/ui/timeline/commands/PasteClipPropertiesCommand.java)：支持 Undo/Redo、锁轨校验与兼容校验的属性粘贴命令。
- [`ClipboardManager.java`](../../src/main/java/com/director/ui/timeline/state/ClipboardManager.java)：复用现有剪贴板管理容器片段属性，`Ctrl+C`/`Ctrl+V` 路由至属性复制/粘贴。
- [`TimelineContextMenuFactory.java`](../../src/main/java/com/director/ui/timeline/menu/TimelineContextMenuFactory.java)：容器片段移除“复制片段”，新增“复制片段属性 / 粘贴片段属性”，并按轨道锁定状态禁用编辑项。
- 编辑命令锁轨校验：[`MoveClipCommand.java`](../../src/main/java/com/director/ui/timeline/commands/MoveClipCommand.java)、[`ResizeClipCommand.java`](../../src/main/java/com/director/ui/timeline/commands/ResizeClipCommand.java)、[`SetClipLengthCommand.java`](../../src/main/java/com/director/ui/timeline/commands/SetClipLengthCommand.java)、[`DeleteTrackCommand.java`](../../src/main/java/com/director/ui/timeline/commands/DeleteTrackCommand.java)、[`BindClipToContainerCommand.java`](../../src/main/java/com/director/ui/timeline/commands/BindClipToContainerCommand.java)、[`RenameClipCommand.java`](../../src/main/java/com/director/ui/timeline/commands/RenameClipCommand.java)、[`DuplicateClipCommand.java`](../../src/main/java/com/director/ui/timeline/commands/DuplicateClipCommand.java)。
- 本地化资源：[`zh_cn.json`](../../src/main/resources/assets/director/lang/zh_cn.json)、[`en_us.json`](../../src/main/resources/assets/director/lang/en_us.json)。

---

## 4. 自动淡化的最终计算规则

1. **触发条件**：当前容器轨道 `track.isVisible() && !track.isMuted()`（不受 `locked` 影响），且 `activeClip.isAutoFadePreviousClips() == true` 且 `currentTime ∈ [startTime, endTime]`。
2. **候选范围**：默认当前容器轨道上 `clip.startTime < activeClip.startTime`、已完成演出（`currentTime >= min(clip.endTime, effectiveEnd)`）且当前帧存在可见方块的容器（排除自身）。
3. **可选遮挡模式**：当 `autoFadeOnlyOccluding == true` 时，经 `BlockOcclusionResolver` 过滤并检查目标片段 `isOcclusionTransparencyEnabled()`；默认 `false` 直接淡化全部候选容器。
4. **合成规则**：`mergedOpacity = Math.min(existingOpacity, clamp(autoFadeOpacity, 0, 1))`。不抬高原本更低的透明度，不使不可见容器重新出现，多片段同时触发与遍历顺序无关，片段结束后恢复原透明度。

---

## 5. 属性复制白名单

| 允许复制（深拷贝隔离） | 禁止复制（保持目标原值） |
|---|---|
| `ClipAnimationConfig`（动画类型/模式/作用域/阶段/时长/延迟/缓动/参数/整体容器配置） | Clip UUID / 标签名称 |
| 序列模式与序列参数（`SequenceMode`、`SequenceParameters`） | 绑定容器 UUID / 容器名称 |
| 粒子/灰尘等特效实例列表（`EffectInstance` 深拷贝） | 容器方块集合与几何位置 |
| 自动淡化参数（`autoFadePreviousClips`、`autoFadeOpacity`、`autoFadeOnlyOccluding`） | 片段起止时间（`startTime`、`endTime`） |
| 遮挡透明开关（`occlusionTransparencyEnabled`） | 所属轨道（`parentTrack`） |
| 动画后淡化参数（`postAnimationFadeEnabled`、`postAnimationFadeStart`、`postAnimationFadeEnd`） | 关键帧集合与运行时动画缓存 |

---

## 6. 锁定与隐藏状态矩阵

| `locked` | `visible` | 片段编辑 / 粘贴 / 删除 | 选中查看 / 复制属性 | Minecraft 显示与播放 / 导出 |
|---|---|---|---|---|
| 否 | 是 | 允许 | 允许 | 正常显示与播放 |
| 是 | 是 | **禁止**（UI 只读 + 命令 `REJECTED`） | 允许 | **正常显示与播放（含自动淡化）** |
| 否 | 否 | 允许 | 允许 | 隐藏 |
| 是 | 否 | **禁止** | 允许 | 隐藏 |

---

## 7. 新增测试及实际运行结果

新增 [`ContainerClipEditingSemanticsTest.java`](../../src/test/java/com/director/timeline/playback/block/ContainerClipEditingSemanticsTest.java)（4 个端到端生产路径测试方法）：
- `dir053_01_autoFadeFadesPreviousCompletedContainersWithoutMandatoryOcclusionAndRestoresAfterEnd`：**PASS**
- `dir053_01_multipleTriggersUseDeterministicMinimumAndNeverRaiseLowerOpacityOrRevealHidden`：**PASS**
- `dir053_02_containerDuplicateRejectedAndPropertyCopyPasteIsDeepCopiedWithUndoRedo`：**PASS**
- `dir053_03_lockedAndVisibleMatrixDecoupledInPlaybackAndEditCommands`：**PASS**

全量运行 `.\gradlew.bat test build --rerun-tasks`：**BUILD SUCCESSFUL**（总计 **2,687**，通过 **2,684**，失败 **0**，跳过 **3**）。

---

## 8. 尚未解决的问题

- `TimelineClipPropertyUi` 中部分非基础字段的实时滑块拖动（如特效子面板内的自定义参数）与 ImGui 的 `beginDisabled(true)` 视觉样式在极端缩放 DPI 下的对比度建议在真机中一并目视确认。
- 跨轨道自动淡化范围目前按设计默认限定在当前容器轨道；如需“跨所有容器轨道淡化”开关，可在后续阶段按需求扩展。

---

## 9. 真机验收清单

1. **自动淡化**：同轨放置地基（0–2s）与墙体（2–5s），开启墙体自动淡化并暂停在 3s 拖动透明度滑块（0.0–1.0），确认地基实时变化且无须重新播放；播过 5s 后地基自动恢复 100% 不透明；勾选“仅淡化遮挡容器”确认遮挡模式仍正常。
2. **属性复制/粘贴**：右键容器片段确认已无“复制片段”，仅显示“复制片段属性 / 粘贴片段属性”；复制 A 片段属性粘贴到 B 片段后修改 B 的动画参数，确认 A 不受影响，且 `Ctrl+Z`/`Ctrl+Y` 一次撤销/重做；尝试将建造片段属性粘贴到拆除容器片段确认被拒绝。
3. **轨道锁定与隐藏**：锁定容器轨道后确认时间线片段变灰、属性面板显示“只读：请先解锁轨道”且控件禁用、无法拖动/缩放/删除/粘贴，但播放与导出时 Minecraft 中的方块动画和自动淡化依然正常显示；切换眼睛图标隐藏/显示轨道确认与锁定状态完全独立。
