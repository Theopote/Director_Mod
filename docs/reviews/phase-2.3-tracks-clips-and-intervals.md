# Phase 2.3 — 轨道、片段与时间区间

## 1. 审查基线

| 项 | 值 |
|----|----|
| 任务书审查基线 | `76cee10fe08d4e4a33651fa946085c317f032d8a` |
| 工作区起始 HEAD | `6ffeca898753b5a74543959619a3d9b2f336d04f`（属性面板，非本轮范围） |
| 前置 | Phase 2.2 有条件通过；R01–R05 纳入 DIR-018-00 |
| 本轮范围 | DIR-018-00 … DIR-018-14 |
| 明确禁止 | 重写 TimelineModel / 平行时间轴 / 重写相机插值·动画·音频·导出；进入 Phase 2.4 |

先审计真实代码，再做最小必要修改。完成后停止，**不**进入 Phase 2.4。

## 2. 任务结论总表

| ID | 主题 | 结论 | 代码修改 |
|----|------|------|----------|
| DIR-018-00 | 2.2 遗留 | **已收口** | 循环降级、整周期端点、区间 Seek、债务闭环、BbModel 覆盖回滚 |
| DIR-018-01 | 轨道盘点 | **审查完成** | 见第 3 节矩阵 |
| DIR-018-02 | 所有权 | **审查通过** | `canAddClip` / 容器绑定唯一 |
| DIR-018-03 | 区间合法性 | **审查通过** | TimelineClip/EntityClip 既有 `requireFinite` |
| DIR-018-04 | 边界语义 | **审查完成** | 见第 4 节；保留域差异 |
| DIR-018-05 | 重叠策略 | **审查完成** | 见第 5 节 |
| DIR-018-06 | 移动裁剪 | **审查通过（既有命令）** | 未重写 UI |
| DIR-018-07 | 分割复制 | **N/A 部分 / 既有覆盖** | 未新增产品功能 |
| DIR-018-08 | 源时间映射 | **审查通过** | `EntityClip.sourceTime` 单次映射 |
| DIR-018-09 | 动态时长 | **已修复** | 用户地板不再被永久抬高；删除最长片段可收缩 |
| DIR-018-10 | 查询一致性 | **审查完成** | `containsTime` vs `findClipAtTime` 差异已记录 |
| DIR-018-11 | 持久化/命令 | **回归通过** | full `test build` |
| DIR-018-12 | 自动化测试 | **已补充** | 见第 12 节 |
| DIR-018-13 | 范围 | **遵守** | — |
| DIR-018-14 | 构建与报告 | **本报告** | BUILD SUCCESSFUL |

## 3. Phase 2.2 遗留处理（DIR-018-00）

### A. 循环窗口完整性

- 保留 `MIN_LOOP_LENGTH_SECONDS` 与 `MAX_LOOP_WRAPS_PER_TICK`。
- 超限：**不再静默取模丢事件**；发出已生成的窗口后，将播放头折入合法区间、写 warn、**停止播放**（有诊断的降级）。
- `remaining >= loopLength`：整周期倍数回到 In，不再停在 Out。
- 删除无调用者的 `PlaybackOrchestrator.onStop()`。

### B. 播放区间校正

- 播放头在 `[rangeStart, rangeEnd]` 之外时：先 `setCurrentTime`（Seek，bump `audioSeekRevision`），**不**用 `[previousTime, newTime]` 当 PlaybackWindow。
- `setInPoint` / `setOutPoint` 仍会校正播放头（既有）。

### C. 播放时间债务

- `PlaybackOrchestrator.setPlaybackDebtClear` 由 `DirectorUIManager` 接到 `UIPlaybackBridge.clearPlaybackDebt`。
- 调用：`onModelBound`、`onPause`、自然结束/超限停止、`onExportStarted/Finished`。
- Bridge 在 `!isPlaying` / 导出中仍每帧清 debt（既有）。

### D. BbModel 资产回滚

- `restoreTextures`：覆盖前备份 prior bytes；失败时恢复原内容，仅删除本次新建路径。
- `BbModelImporter`：`extractTextures` 之后若 `buildCuboids` 失败，Importer 内删除已提取纹理。
- 纹理目录按 `modelId` 隔离（`custom_model_textures/{sanitizedModelId}/`）；新导入要求新 model ID。
- 未引入全局事务。

## 4. 轨道与片段能力矩阵（DIR-018-01 / 02）

| TrackType | 片段/载荷 | 关键帧 | 重叠 | 求值入口（代表） | 备注 |
|-----------|-----------|------|------|------------------|------|
| CONTAINER | `TimelineClip` + 容器绑定 | Clip 内 KF | 允许时间重叠；**同容器 ID 全局唯一** | ClipBlockController | `canAddClip` 拒重复绑定 |
| CAMERA | Path clips + automation KF | 是 | Path 半开区间 | CameraTrackSampler | |
| WEATHER | automation KF | 是 | — | TimelineWeatherController | |
| TIME | automation KF | 是 | — | TimelineWorldController | |
| SEASON | automation KF | 是 | — | TimelineSeasonController | |
| AUDIO | Audio events / AudioTimelineClip | 事件 | 事件驱动 | TimelineAudioController | |
| LIGHT | LightTimelineClip | 是 | 类型门禁 | PointLightRuntime | |
| ACTOR | EntityTimelineClip / EntityClip 树 | 是 | Action 等有重叠检查 | ActorRuntimeController | |
| VOXEL | VoxelClip | 是 | 类型门禁 | Voxel 采样 | |

所有权要点：

- `canAddClip`：禁止同一实例重复添加；Voxel/Light/Container 类型门禁。
- 复制命令应生成新 ID（既有命令层；本轮未改）。
- 外部 `track.addClip` / `removeClip` 现会 `markDurationDirty`（若已绑定 ownerModel）。

## 5. 区间语义矩阵（DIR-018-04）

| API | 语义 | 证据 |
|-----|------|------|
| `TimelineClip.containsTime` | 闭区间 `[start, end]` | `time >= start && time <= end` |
| `TimelineTrack.findClipAtTime` | 正长度半开 `[start, end)`；零长度点匹配 | 接点优先后段 |
| `CameraPathClip.isActiveAt` | 半开 `[start, end)` | |
| `EntityClip` 范围 | 有限、非负、有序；`sourceTime` 独立 | |
| PlaybackWindow | 播放推进 / 环尾 / 整环 / 环头 | Orchestrator |
| Seek | `setCurrentTime` / 区间外校正 | 无连续窗口 |

**不**强制全局统一为一种区间；相邻 TimelineClip 在闭端点可双 `containsTime`，查询层用半开消歧。

## 6. 重叠策略（DIR-018-05）

| 域 | 策略 |
|----|------|
| CONTAINER 时间重叠 | 允许；同 container UUID 禁止第二片段 |
| ACTOR Action 等 | `overlapsAction` 等生产检查 |
| CAMERA Path | 半开减少接点双激活 |
| 保存顺序 | 按 startTime 排序（addClip） |

## 7. 源时间映射（DIR-018-08）

```
Timeline Time
  → EntityClip.sourceTime = clamp(scene - start + sourceOffset)
  → EntityClipSampler / AnimationDataSampler.sampleScaled(local, speed, loop)
```

未发现生产路径上重复减 start 或重复乘 speed 的已确认 Bug。

## 8. 动态时长（DIR-018-09）

**已确认问题：** `getDuration()` 曾把动态扩张写回用户 `duration` 地板，导致删除最长片段后时长无法收缩。

**修复：** `effective = max(userFloor, cachedDynamic)`；不再抬高地板；收缩时钳制 `currentTime` / In / Out。  
`TimelineTrack.addClip/removeClip/clipTimeChanged` → `ownerModel.markDurationDirty()`。

## 9. 已确认问题 vs 未确认风险

### 已确认并修复

1. 循环超限静默丢事件（R01）。
2. 整周期剩余停在 Out（R02）。
3. 区间外 previousTime 当 PlaybackWindow（R03）。
4. debt 清理未接入生命周期（R04）。
5. 纹理 REPLACE 失败误删原文件（R05）。
6. Importer 提取后失败纹理泄漏。
7. 动态时长无法随最长片段删除收缩。

### 未确认 / 保留

| 风险 | 说明 |
|------|------|
| 全部 UI 入口是否都会在改 In 时先校正播放头 | Model setter 会；Orchestrator 已兜底 |
| 分割/粘贴各类型专有属性 | 既有命令覆盖；未本轮穷尽每类手工测 |
| 真机循环超限停止体验 | 需人工确认是否接受“停止”降级 |

## 10. 修改文件及理由

| 文件 | 理由 |
|------|------|
| `PlaybackOrchestrator.java` | 循环降级、整周期、区间 Seek、债务、删 onStop |
| `DirectorUIManager.java` | 接线 `clearPlaybackDebt` |
| `UIPlaybackBridge.java` | （既有 clear API，本轮被接线） |
| `BbModelAssetEditing.java` | 覆盖备份回滚 |
| `BbModelImporter.java` | 提取后失败清理 |
| `TimelineModel.java` | 动态时长语义 |
| `TimelineTrack.java` | add/remove/clip 变更标脏 |
| 测试若干 | 见下 |
| `docs/reviews/phase-2.3-tracks-clips-and-intervals.md` | 本报告 |

## 11. 修改前后行为差异

| 场景 | 之前 | 之后 |
|------|------|------|
| 单 tick 循环 >64 次 | 取模丢事件仍播放 | warn + 停播 + 时间折入区间 |
| 剩余整周期 | 可能停在 Out | 回到 In |
| 播放头在 In 左侧仍 playing | 可能把间隙当地推进 | Seek 校正，无间隙窗口 |
| 暂停/换工程/导出 | debt 接口可能无人调用 | Orchestrator 生命周期清理 |
| 纹理覆盖后失败 | 删除目标文件 | 恢复 prior bytes |
| 删除最长片段 | 时长粘在旧最大值 | 回到 max(用户地板, 动态) |

## 12. 测试名称与断言

| 测试 | 断言要点 |
|------|----------|
| `TimelinePlaybackControlTest.exactIntegerLoopCyclesLandOnInNotOut` | 整周期→In |
| `rangeSeekDoesNotEmitGapAsPlaybackWindow` | 区间外 Seek |
| `wrapBudgetExceededStopsInsteadOfSilentEventFold` | 超限停播 |
| 既有 loop/pause/take/互斥/NaN 测试 | 回归 |
| `BbModelTextureRestoreSafetyTest.overwriteFailureRestoresPriorFileBytes` | 覆盖回滚 |
| `textureOutputRootsAreIsolatedByModelId` | 路径隔离 |
| `TimelineClipIntervalSemanticsTest.*` | 闭/半开、最小长度、容器唯一 |
| `TimelineDurationAndSourceTimeTest.*` | 时长收缩、sourceTime |
| `PerBlockAnimationAuditTest.dynamicDurationIncludesEnabledFadeAndShrinksAfterItIsDisabled` | 随 fade 收缩 |

## 13. 构建结果

```text
.\gradlew.bat test build
BUILD SUCCESSFUL in 38s
```

## 14. Minecraft 人工测试清单

本轮**未**真机测试。建议：

1. 循环到 Out：回到 In；整秒周期无停在 Out。
2. 极短 In/Out + 高倍速：超限后停止并有日志，不卡死。
3. 播放中拖大 In：播放头跳入新区，旧区音频不扫过。
4. 暂停/切世界/导出后恢复：无异常时间追赶。
5. 删除最长片段：工程时长与播放头收缩合理。
6. 导入 BbModel 覆盖同路径失败场景：原贴图仍在。

## 15. 下一阶段遗留

- Phase 2.4：关键帧求值与插值分发。
- 真机确认循环超限“停止”降级是否符合创作习惯（可改为限速推进，但需产品确认）。
- 分割/粘贴各片段类型的穷尽矩阵可在 2.5 命令专项加深。

**Phase 2.3 完成，等待独立验收。**
