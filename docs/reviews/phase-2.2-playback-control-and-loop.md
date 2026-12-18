# Phase 2.2 — 播放、暂停、停止、跳转与循环

## 1. 审查基线

| 项 | 值 |
|----|----|
| 任务书审查基线 | `4ed78dca7593b9a97a16c100bb6879e3e2694b22` |
| 工作区起始 HEAD | `cb1a5009aee007d7f8fe1e5c044bef7ebebc4785`（相机路径 UI，非本轮范围） |
| 前置 | Phase 2.1 有条件通过；遗留 R01–R05 纳入本轮 |
| 本轮范围 | DIR-017-00 … DIR-017-13 |
| 明确禁止 | 重写 TimelineModel / 平行 ClockManager / 重写 UI·Camera Graph·音频·导出；进入 Phase 2.3 |

先审计真实调用链，再做最小必要修改。完成后停止，**不**进入 Phase 2.3。

## 2. 任务结论总表

| ID | 主题 | 结论 | 代码修改 |
|----|------|------|----------|
| DIR-017-00 | 2.1 遗留 | **已修复** | NaN 防护；BbModel 分项回滚；客户端资源失败可传播 |
| DIR-017-01 | 播放入口盘点 | **审查完成** | 见第 3 节矩阵 |
| DIR-017-02 | 状态转换 | **已修复互斥** | `setPlaying(true)` 清除 scrubbing |
| DIR-017-03 | 开始与恢复 | **审查通过** | 保留 debt；暂停清 debt |
| DIR-017-04 | 暂停与停止 | **已修复时序** | 先 `advancePlaybackTime` 再 `setPlaying(false)`；去掉重复 `onStop` |
| DIR-017-05 | Seek / Scrub | **审查通过** | seek 走 `setCurrentTime`（bump audioSeekRevision） |
| DIR-017-06 | In/Out | **已加强** | 非有限拒绝；等长区间不循环 |
| DIR-017-07 | 循环 | **已加强** | 最短区间、每 tick wrap 上限、Out 闭端 |
| DIR-017-08 | 事件窗口 | **审查完成** | 见第 8 节 |
| DIR-017-09 | 录制/导出隔离 | **审查通过** | tickTake / Export 状态恢复既有机制 |
| DIR-017-10 | 生命周期隔离 | **审查通过** | bindModel 强制 pause；bridge debt API |
| DIR-017-11 | 回归测试 | **已补充** | 见第 12 节 |
| DIR-017-12 | 范围 | **遵守** | — |
| DIR-017-13 | 构建与报告 | **本报告** | — |

## 3. 播放控制入口矩阵（DIR-017-01）

| 调用者 | API | 前置 | 目标 | 时间变化 | 副作用 |
|--------|-----|------|------|----------|--------|
| `PlaybackCommandsImpl.play` | `setPlaying(true)` | 可校正到 range | Playing | 若越界则 seek 到 In | 相机 `startPlayback` |
| `PlaybackCommandsImpl.pause` | `setPlaying(false)` | — | Paused | 保留播放头 | 相机 `stopPlayback` |
| `PlaybackCommandsImpl.stop` | pause + seek In | — | Stopped@In | → rangeStart | 同上 |
| `TimelineControlBar` | `togglePlay` | — | 切换 | 无 | 同上 |
| `TimelinePlayheadMarkerController` | `setScrubbing` | — | Scrubbing | 拖动中 seek | 开始 scrub 停播 |
| `TimelineRenderer` / 交互 | `setCurrentTime` | — | Seek | 任意合法时间 | `audioSeekRevision++` |
| `PlaybackOrchestrator.tick` | `advancePlaybackTime` | Playing | 推进 | +Δt×speed | 不 bump seek revision |
| `PlaybackOrchestrator.tickTake` | 同上 allowLoop=false | 录制 | 到 Out 停止 | 同播放 | **不改** loop 设置 |
| `PlayerCameraRecorder` | `setPlaying(true/false)` | 录制会话 | 录制驱动 | 受 TakeClock | 可 pause |
| `VideoExportPlaybackState` | suspend/restore | 导出 | 暂停后恢复 | 恢复捕获时间 | 清 scrub/playing |
| `TimelinePlaybackSampler` | set time + 子系统 | EXPORT/HEADLESS | 采样 | 显式时间 | Headless 可 restore |
| `PlaybackOrchestrator.bindModel` | `setPlaying(false)` | 换绑 | Paused | 保留新模型时间 | audio 换绑 |

未发现需要平行状态管理器的绕过入口；快捷键/按钮最终落到 `TimelineModel` / `PlaybackCommandsImpl`。

## 4. 状态转换矩阵（DIR-017-02）

| 从 \ 到 | Playing | Paused/Stopped | Scrubbing |
|---------|---------|----------------|-----------|
| Playing | — | `setPlaying(false)` / 自然结束 | `setScrubbing(true)` 先停播 |
| Paused | `setPlaying(true)` | — | `setScrubbing(true)` |
| Scrubbing | `setPlaying(true)` **现清除 scrub** | 结束拖动 `setScrubbing(false)` | — |

Recording / Exporting：导出中 Bridge 不推进；`tickTake` 禁止循环。不新增枚举状态机。

## 5. 时间输入合法性（DIR-017-00 A）

| 字段 | 非法输入策略 |
|------|----------------|
| `currentTime` | 非有限 → **忽略**（不改写） |
| `duration` / `playbackSpeed` / `frameRate` | 非有限 → **忽略** |
| `inPoint` / `outPoint` | 非有限 → **忽略** |
| `clamp()` | 非有限或负上限 → 0 |
| `deltaSeconds`（Orchestrator / Bridge） | 非有限或负 → 0，再上限截断 |
| 反序列化 `playbackSpeed` / `frameRate` / `duration` | 非有限回退默认值 |

**不**依赖 `Math.clamp` / `Math.max` 消除 NaN。

## 6. 播放开始 / 暂停 / 停止（DIR-017-03 / 04）

- 暂停：`playing=false`，Orchestrator 不推进；Bridge 在未播放时清 debt。
- 恢复：仅用新帧 Δt，不计入暂停墙钟。
- 自然结束：先 `advancePlaybackTime(rangeEnd)`，再 `setPlaying(false)`，保证相机静态预览用最终时间。
- 去掉与 `setPlaying(false)` 重复的 `onStop()`→`onPlaybackStopped()`→`stopPlayback()` 二次调用。
- 用户 Stop：暂停并回到 In（`PlaybackCommandsImpl.stop`），约定未改。

## 7. Seek 与 Scrubbing（DIR-017-05）

- Seek：`setCurrentTime` → `audioSeekRevision++`；不是 PlaybackWindow 推进。
- Scrubbing 与 Playing 双向互斥（本轮补全 `setPlaying(true)` 清 scrub）。
- 拖动结束是否恢复播放：保持既有 UI 语义（不自动恢复）。

## 8. In/Out、循环与事件窗口（DIR-017-06 / 07 / 08）

| 规则 | 行为 |
|------|------|
| 未设置 In/Out | `[0, duration]` |
| In == Out | `getPlaybackRangeEnd` 长度 0 → **不循环**，停在边界 |
| Out 闭端 | `newTime >= rangeEnd`（且自区间内到达）即本帧 stop/loop |
| 最短循环长度 | `< 1e-3s` 视为不可循环，走停止 |
| 每 tick 完整环 | 最多 64 次事件窗；超出部分 `%` 折叠 |
| `tickTake` | `allowLoop=false`，不改 `loopEnabled` |

PlaybackWindow 语义：

| 场景 | 窗口 | includeStart / wrap |
|------|------|---------------------|
| 普通推进 | `[prev, next)` | 非 wrap |
| 到 Out 尾段 | `[prev, rangeEnd]` | 非 wrap |
| 完整环 | `[rangeStart, rangeEnd]` | wrap=true |
| 环后头部 | `[rangeStart, newTime]` | wrap=true |
| Seek | 无 PlaybackWindow | 仅 seek revision |
| 导出采样 | 无实时窗口 | EXPORT 上下文 |

## 9. 录制 / 导出 / 生命周期（DIR-017-09 / 10）

- 导出中：`isExporting` 时 Bridge/Orchestrator 不推进；`onExportStarted/Finished` 重置 audio 游标。
- `VideoExportPlaybackState` capture/suspend/restore 保持。
- `bindModel` 强制 pause；`UIPlaybackBridge.clearPlaybackDebt()` 可供切工程/关编辑器调用。
- 不改动 Phase 0 软退出与 FPS 保护。

## 10. BbModel 异常安全（DIR-017-00 B）

| 问题 | 处理 |
|------|------|
| `restoreTextures` 部分成功 | 逐文件记录；失败删除**本调用已写**路径 |
| 演员绑定后失败 | 先改 ID 并置 `actorBound`，再 `scheduleSave`；catch 恢复绑定 |
| `buildClientResources` | Fabric launcher 缺失 / 非 CLIENT / `MinecraftClient==null` 跳过；真实客户端失败 **向外抛** 以触发回滚 |
| Command 前已提取纹理 | `importFile` 在失败路径 `deleteExtractedTextures` |

未引入全局资产事务。

## 11. 已确认问题 vs 未确认风险

### 已确认并修复

1. NaN 可写入 speed/duration/time/delta（R01）。
2. Playing/Scrubbing 单向互斥（R02）。
3. 循环无最短长度与 wrap 上限（R03）。
4. 自然结束先停播再改时间 + 重复 stop 回调（R04）。
5. BbModel 部分纹理写入无法回滚（R05）。
6. 恰好落在 Out 时用 `>` 导致晚一帧才 stop/loop。

### 未确认 / 保留

| 风险 | 说明 |
|------|------|
| 真机画面在自然结束时是否曾跳动 | 时序已修；待 Minecraft 验收 |
| 极短 In/Out 的产品语义 | 现按“不可循环→停止”处理 |
| 导出恢复 playing+scrubbing 双真历史脏状态 | `setPlaying(true)` 现会清 scrub |

## 12. 测试名称与断言（DIR-017-11）

| 测试 | 断言要点 |
|------|----------|
| `TimelinePlaybackControlTest.nonFiniteSpeedDurationFrameRateAndTimeAreRejected` | NaN/Inf 不污染 |
| `nanDeltaDoesNotAdvanceOrPolluteTime` | NaN delta |
| `playingClearsScrubbingAndScrubbingStopsPlaying` | 双向互斥 |
| `pauseDoesNotAdvanceAndResumeIgnoresPausedGap` | 暂停/恢复 |
| `naturalEndStopsAtOutPointWithFinalTimeCommitted` | 自然结束最终时间 |
| `seekDoesNotAdvanceLikePlaybackWindow` | Seek 不推进 |
| `equalInOutDisablesLoopAndStopsAtBoundary` | 零长区间 |
| `singleLoopWrapsToRangeStart` | 单次循环 |
| `tinyLoopIntervalDoesNotHangOnWrapStorm` | 极短区间不挂死 |
| `tickTakeStopsAtOutWithoutRequiringSavedLoopOff` | Take 不改 loop |
| `rebindingModelClearsPlayingClock` | 换绑隔离 |
| `BbModelTextureRestoreSafetyTest.partialRestoreFailureDeletesOnlySuccessfullyWrittenTextures` | 部分纹理回滚 |
| `TimelineTimeAuthorityTest.*` | 既有权威时间回归 |

## 13. 修改文件及理由

| 文件 | 理由 |
|------|------|
| `TimelineModel.java` | 非有限拒绝；Playing↔Scrubbing 互斥 |
| `PlaybackOrchestrator.java` | delta NaN；Out 闭端；循环保护；停止时序 |
| `UIPlaybackBridge.java` | delta/debt NaN；`clearPlaybackDebt` |
| `TimelineModelPersistence.java` | 反序列化非有限回退 |
| `BbModelAssetEditing.java` | 分项回滚；客户端失败传播 |
| `TimelinePlaybackControlTest.java` | 播放控制回归 |
| `BbModelTextureRestoreSafetyTest.java` | 纹理故障注入 |
| `docs/reviews/phase-2.2-playback-control-and-loop.md` | 本报告 |

## 14. 修改前后行为差异

| 场景 | 之前 | 之后 |
|------|------|------|
| `setPlaybackSpeed(NaN)` 等 | 可能写入 NaN | 忽略，保留原值 |
| Scrub 中按播放 | 可 Playing∧Scrubbing | 开始播放清除 scrub |
| 落在 Out 点 | 可能再等一帧才停/环 | 本帧处理 |
| 自然结束 | 先停播再改时间；重复 stop | 先改到 Out 再停播；单次相机停止 |
| 极短循环 | 可能大量 while | 停止或 wrap 上限 |
| BbModel 纹理写到一半失败 | 已写文件可能残留 | 删除本批已写文件 |
| 真实客户端资源构建失败 | 可能被吞掉 | 触发导入回滚 |

## 15. 构建结果

```text
.\gradlew.bat test build
BUILD SUCCESSFUL in 34s
```

## 16. Minecraft 人工测试清单

本轮**未**进行真机测试。建议验收：

1. 播放到 Out：停在终点，相机无旧时间闪一下。
2. 循环开启：到 Out 立即回到 In，音频/演员事件无整段漏触或明显双触。
3. 拖动播放头时按空格：进入播放且退出 scrub。
4. 播放中拖动：进入 scrub 并停止推进。
5. 暂停很久再恢复：时间连续，无巨跳。
6. Take 录制到 Out 结束，工程 loop 开关不变。
7. 导出取消/成功后播放头与播放状态恢复。
8. 导入 BbModel 制造磁盘失败（只读目录等）无残留贴图/库项。

## 17. 下一阶段遗留

- Phase 2.3：轨道、片段与时间区间逻辑专项。
- 真机验证自然结束相机与循环边界事件。
- 可选：切世界/关编辑器显式调用 `clearPlaybackDebt()`。

**Phase 2.2 完成，等待独立验收。**
