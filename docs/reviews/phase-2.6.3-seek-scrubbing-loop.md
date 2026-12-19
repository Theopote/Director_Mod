# Phase 2.6.3 — Seek / Scrubbing / Loop 专项审查

## 1. 审查基线

| 项 | 值 |
|----|----|
| 任务书基线 | `5e5fb2d7c88cbbd81d9509a9f151331cf98602f4` |
| 开发起点 HEAD | `4c281f2f310ab8041907e37c811cb34bbe53fdca`（含独立 UI 优化，晚于基线） |
| 本轮范围 | DIR-027-01…06；不进入 Phase 2.6.4；不改演员路径 / 鼠标路由 / UI 重构 |
| 构建 | `.\gradlew.bat test build` → 见文末 CI / 本地结果 |

## 2. 逐项结论

| ID | 结论 | 摘要 |
|----|------|------|
| DIR-027-01 | **已确认缺陷 · 已修复** | Scrub / 静态预览 / `sampleSnapshot` 禁用 runtime seed；不再在 `getCurrentSample()==null` 时发明 `CameraSample.EMPTY`。顺序播放仍可对齐当前相机（保留相对 Dolly 产品语义）。 |
| DIR-027-02 | **风险核实 · 最小加固** | `entries` / `entrySeed` 等缓存设计正确；前序片段参数变更后若不 `resetPathState` 会沿用旧入口。`TimelineCameraController.onKeyframeChanged()` 现显式调用 `sampler.resetPathState()`。 |
| DIR-027-03 | **已确认缺陷 · 已修复** | `HeadlessPlaybackState`、`VideoExportPlaybackState`、`TimelineCameraController.ExportState` 权威时间改为 `double` + precise API。`TakeClock` 为墙钟纳秒，非播放头权威时钟，未改。 |
| DIR-027-04 | **未确认产品缺陷 · 契约明确** | `sampleWorldHeadless` / `sampleHeadless` **无生产调用者**。HEADLESS 仅恢复播放头与 playing/scrubbing；连续世界状态不在快照内。未来调用方需自行在恢复后重采样，且不得借恢复触发离散事件。 |
| DIR-027-05 | **行为正确 · 补回归** | Orchestrator 在单次循环跨越时发出 Out 尾窗 + In 头窗；预算超限停止播放（非静默取模吞事件）。示例 `In=2,Out=10,9.8+0.5→2.3` 窗口与任务书一致。 |
| DIR-027-06 | **行为正确 · 补回归** | Seek bump `audioSeekRevision`/`getEventSeekRevision`；演员 `sampleSnapshot` 不批量触发动作事件；天气闪电要求 `isPlaying` + 正向短 dt。保留音频预听与 Phase 2.6.1-R 鼠标修复。 |

## 3. 已确认缺陷 vs 未确认风险

**已确认并处理**
- PathClip 冷启动 / scrub 可借玩家位姿或 `EMPTY` 发明入口（DIR-027-01）。
- Headless / 导出 / 相机导出状态用 `float` 捕获权威播放头（DIR-027-03）。
- 关键帧变更未统一清空 PathClip 入口缓存（DIR-027-02 加固）。

**核实后未改生产算法**
- 循环事件窗口拆分（DIR-027-05）——现有实现已符合预期，仅补测试。
- Scrub 与离散事件隔离（DIR-027-06）——现有 revision + snapshot/play 门控已覆盖，仅补测试。

**未确认 / 真机清单**
- HEADLESS 若未来接入离线抓帧，暂停态下世界连续状态是否需强制二次采样（DIR-027-04）。
- 无关键帧、无显式入口的相对 Dolly/Crane/Orbit：Seek 返回 empty 后的 UI 提示体验。
- 循环边界上音频 / 演员动作 / 天气事件的真机听感与画面。

## 4. 实际调用链

### 相机入口（DIR-027-01 / 02）

```
TimelineCameraController.updateOwnerAndSample / setStaticPreviewAt
  → ensureCameraDataBuilt (setScheduledEntry)
  → scrub/preview: setAllowRuntimeSeed(false)
  → CameraTrackSampler.sample / tick
       → resolvePathClipEnterContext
            1) 前序 PathClip 结束态
            2) 相机关键帧 @ entryTime
            3) entrySeed（调度切镜种子）
            4) allowRuntimeSeed ? CameraRuntime.currentSample : null
            5) null → 无法求值（empty）
```

工程级「基础相机状态」：未新增序列化字段。现有等效机制为轨道自动化关键帧 + `AddPathClipCommand` 写入的入口关键帧。

### Headless（DIR-027-03 / 04）

```
TimelinePlaybackSampler.sampleWorldHeadless
  → HeadlessPlaybackState.captureAndSuspend (precise time)
  → setCurrentTime(query) + driveSubsystems + lights/blocks
  → finally restore precise time + playing/scrubbing
```

生产调用者：无（仅 API 与 Orchestrator 转发）。

### 循环窗口（DIR-027-05）

```
PlaybackOrchestrator.advanceTime
  → 跨越 Out：playWindow(prev, Out) + PlaybackWindow(prev, Out, loopStart=false)
  → remaining 折叠到 In：emitLoopHeadWindow(In, newTime)
  → wraps≥64：snap + stop playing（降级：停止，非静默吞事件）
```

### Scrub / Seek（DIR-027-06）

```
TimelineModel.setCurrentTimePrecise → audioSeekRevision++
  → 消费者：ActorRuntime (getEventSeekRevision)、音频 seek 预听
WeatherEventController.tick → 要求 isPlaying && 正向短窗口
EntityClipSampler.sampleSnapshot → actionEvents 恒空
```

## 5. 修改文件

| 文件 | 变更 |
|------|------|
| `CameraTrackSampler.java` | `setAllowRuntimeSeed`；null 不发明 EMPTY |
| `TimelineCameraController.java` | scrub/preview 关 runtime seed；`onKeyframeChanged` 清 Path 缓存；ExportState→double |
| `TimelinePlaybackSampler.java` | HeadlessPlaybackState→double + precise API |
| `VideoExportPlaybackState.java` | time→double + precise API |
| 测试 ×6 + `VideoExportPlaybackStateTest` 扩展 | 见下节 |
| 本报告 | `docs/reviews/phase-2.6.3-seek-scrubbing-loop.md` |

## 6. 测试

**修改前可失败的确认点（逻辑）**
- Headless/`VideoExport` 用 `float` 捕获 `1/3` 秒会丢精度（`HeadlessPlaybackStatePrecisionTest` / export 扩展用例证明 float 不等价）。
- Scrub 开启 runtime seed 时相对 Dolly 会吃玩家位姿（`CameraPathSeekDeterminismTest`）。

**修改后通过**
- `CameraPathSeekDeterminismTest`
- `CameraEntryCacheInvalidationTest`
- `HeadlessPlaybackStatePrecisionTest`
- `HeadlessSamplingRestoreTest`
- `LoopBoundaryEventRegressionTest`
- `ScrubbingEventIsolationTest`
- 既有 `CameraSystemRegressionTest.restartingRelativeDollyUsesFreshEntryPosition`（顺序播放对齐当前相机）

相机比较字段：position / yaw / pitch / FOV（roll 在相关样例中保持默认）。

## 7. 保留的产品语义

- 相对 Dolly/Crane 在**顺序播放**且 `allowRuntimeSeed=true` 时可对齐当前相机（含显式 EMPTY→原点）。
- `sampleSnapshot` / scrub / 静态预览 / 调度离线路径不借玩家位姿。
- 循环上限 64、极短循环保护、Take 禁止循环、双精度播放时钟。
- Seek 不批量触发离散事件；音频预听策略不变。
- 不回滚 `audioSeekRevision` / `playbackClockEpoch`。

## 8. 真机测试清单

- [ ] 无入口关键帧的相对 Dolly：顺序播放对齐玩家；直接 Seek 到片段中应 empty 或提示，而非瞬移到错误位姿
- [ ] 修改前序 Dolly 距离后，后续 Crane/Orbit 预览立即更新
- [ ] Undo/Redo 相机片段后入口一致
- [ ] 循环跨越 Out 时边界音效 / 演员动作不双响、不漏响
- [ ] 快速拖动 5s→30s：连续状态正确，无雷电/一次性音效风暴
- [ ] 视频导出结束恢复播放头（含非 float 可表示时间）与播放状态
- [ ] 工程切换后旧相机 Path 缓存不串扰

## 9. CI / 构建与最终 SHA

| 项 | 值 |
|----|----|
| 本地 | `.\gradlew.bat test build` → **BUILD SUCCESSFUL** |
| 最终 commit SHA | `6fbcf986746a01dd6b9d2af71c63c7b5301c9922` |
