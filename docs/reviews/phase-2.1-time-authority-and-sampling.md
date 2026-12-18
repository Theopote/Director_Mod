# Phase 2.1 — 时间权威、播放时钟与时间采样

## 1. 审查基线

| 项 | 值 |
|----|----|
| 任务书审查基线 | `610e47caa0f7604b6098267ccab995d8ec0ecf72` |
| 工作区起始 HEAD | `57df5cc703897f96632bae00adb3324b08a294b1` |
| 前置阶段 | Phase 0–1.6 基础架构专项（已有条件通过收尾） |
| 本轮范围 | DIR-016-00 … DIR-016-12 |
| 明确禁止 | 重写 TimelineModel / 时间线 UI / Camera Graph / 动画·Gizmo·渲染·导出；引入 TimelineClockManager；进入 Phase 2.2 |

先审计真实调用链，再做最小必要修改。完成后停止，**不**进入 Phase 2.2。

## 2. 任务结论总表

| ID | 主题 | 结论 | 代码修改 |
|----|------|------|----------|
| DIR-016-00 | 前置遗留 | **已修复 / 测试加强** | 放置校验顺序、BbModel 作用域回滚、路径 deleteReason 一次、保存队列时序测试 |
| DIR-016-01 | 时间系统盘点 | **审查完成** | 见第 3 节矩阵 |
| DIR-016-02 | 时间权威 | **现有架构满足** | 不新增 TimelineClockManager |
| DIR-016-03 | 单位与精度 | **审查通过** | 未做 float→double 全量替换 |
| DIR-016-04 | 播放推进 | **审查通过** | 既有 debt + clamp；无证据要求改算法 |
| DIR-016-05 | 工程→片段局部时间 | **审查完成** | 见第 6 节 |
| DIR-016-06 | 边界语义 | **审查完成** | 闭区间 / 半开并存（按域） |
| DIR-016-07 | 预览与导出入口 | **审查完成** | 见第 8 节 |
| DIR-016-08 | 求值与副作用 | **无已确认时间层 Bug** | 见第 9 节 |
| DIR-016-09 | 生命周期隔离 | **审查通过** | 保留 projectRevision / 导出 restore |
| DIR-016-10 | 生产路径测试 | **已补充** | 见第 12 节 |
| DIR-016-11 | 范围限制 | **遵守** | — |
| DIR-016-12 | 构建与报告 | **本报告 + BUILD SUCCESSFUL** | — |

## 3. 时间系统架构（DIR-016-01 / 02）

### 3.1 权威结论

**工程权威时间是 `TimelineModel.currentTime`（秒，`float`）。**

| 角色 | 类 / 方法 | 说明 |
|------|-----------|------|
| 真相源 | `TimelineModel.getCurrentTime` / `setCurrentTime` / `advancePlaybackTime` | 播放推进用 `advancePlaybackTime`，**不**递增 `audioSeekRevision`；编辑 seek 用 `setCurrentTime` |
| 播放驱动 | `UIPlaybackBridge.tickFromRenderWorldHead` → `PlaybackOrchestrator.tick` | 渲染世界前按帧间隔推进 |
| 采样协调 | `PlaybackOrchestrator.driveSubsystems` / `TimelinePlaybackSampler.sampleWorldAt` | 子系统读 `model.getCurrentTime()` 或显式传入的采样时间 |
| UI 播放头 | `TimelineRenderer` / `TimelinePlayheadRenderer` | 显示并写入权威时间；不是独立时钟 |

同一次工程求值中，相机、演员、方块片段、天气/季节、世界时间轨道、点光源均消费同一工程时间样本（经 Orchestrator 或 Sampler 驱动）。

允许并存的**非权威**时钟（用途不同，已有转换关系）：

| 时钟 | 用途 | 与工程时间关系 |
|------|------|----------------|
| 片段局部时间 | `time - startTime` / `EntityClip.sourceTime` | 由工程时间推导 |
| 动画源时间 | `sourceOffset` + 局部时间；`AnimationDataSampler` | 由片段时钟推导 |
| Minecraft 世界时间 | `TimelineWorldController` 采样后写入/冻结 | 消费工程时间关键帧 |
| 渲染 tickDelta / partialTick | 相机 FOV 等插值 | 不推进工程时间 |
| 导出帧时间 | `ExportFrameSequence`：`start + index/fps` | 写入 `model.setCurrentTime` 后采样；结束后 restore |
| TakeClock（`PlayerCameraRecorder`） | 录制倒计时/暂停单调时钟（nano） | 控制录制节奏；工程播放仍走 TimelineModel |
| `DefaultAnimationPlayer` | 独立 delta 播放器 | **主工程路径未引用**；非 Timeline 权威竞争者 |
| `System.currentTimeMillis` | 保存节流等 | 非播放时钟 |

### 3.2 时间系统矩阵（节选，真实类）

| 类与方法 | 时间来源 | 单位 | 更新线程 | 更新频率 | 写入者 | 消费者 | 生命周期 |
|---|---|---|---|---|---|---|---|
| `TimelineModel.currentTime` | 权威工程时间 | 秒 float | 客户端主线程 | seek / 每播放帧 | UI、Orchestrator、Sampler、导出 | 全部子系统 | `resetInMemoryToDefaults`→0；导出 restore |
| `TimelineModel.playbackSpeed` | 播放倍率 | 无量纲 | 主线程 | 用户设置 | UI / settings | `PlaybackOrchestrator.advanceTime` | reset→1 |
| `TimelineModel.playing` / `scrubbing` | 播放/拖拽态 | bool | 主线程 | 事件 | UI / setPlaying / setScrubbing | Orchestrator、编辑门禁、相机 | reset→false；互斥 |
| `UIPlaybackBridge.resolveFrameDeltaSeconds` | `RenderTickCounter` tick→秒 | 秒 | 渲染线程/主线程 | 每渲染帧 | MC tick counter | Bridge debt / Orchestrator | 导出中清 debt |
| `PlaybackOrchestrator.advanceTime` | `current + delta*speed` | 秒 | 主线程 | 仅 playing | Orchestrator | `advancePlaybackTime` | bindModel 强制 pause |
| `TimelineCameraController` | `timelineModel.getCurrentTime()` 或静态预览时间 | 秒 | 主线程 | 每帧采样 | Model / preview API | 相机运行时 | stop→静态预览 |
| `ActorRuntimeController.update` | `timelineSource.getCurrentTime()` | 秒 | 主线程 | 每帧 | Model | 演员采样/事件窗 | 随模型绑定 |
| `EntityClipSampler` | 入参 `timeSeconds` | 秒 | 主线程 | 采样时 | 调用方 | 姿态/路径 | — |
| `EntityClip.sourceTime` | `sceneTime - start + sourceOffset` | 秒 | — | 纯函数 | — | 动画/路径 | — |
| `TimelineClipBlockController` | `model.getCurrentTime()` | 秒 | 主线程 | 需要时 | Model | 方块/容器效果 | 预览游标 |
| `TimelineWorldController` / Weather / Season | 工程时间样本 | 秒 | 主线程 | 每帧/采样 | Orchestrator/Sampler | MC 世界/渲染覆盖 | — |
| `TimelineAudioController.playWindow` | 播放窗口 `[prev, next)` | 秒 | 主线程 | 推进时 | Orchestrator | 音频触发 | export start/finish reset |
| `ExportFrameSequence.render` | `start + index/(double)fps` | 秒 | 导出任务 | 按帧 | 导出任务 | `sampleForExport` | 与墙钟无关 |
| `VideoExportPlaybackState` | 捕获的 time/playing/scrubbing | 秒/bool | 主线程 | 导出边界 | capture | restore | finally 恢复 |
| `TakeClock` | `System.nanoTime` | 纳秒 | 主线程 | 录制 | Recorder | 倒计时/暂停 | 录制会话 |

## 4. DIR-016-00 前置修复

### A. `ActorPlacementEditing` 异常安全

**问题（上轮 DIR-015-R01）：** Redo/Execute 中先 `addActorIfAbsent`，再检查“演员已有轨道”，失败时可留下无历史记录的 Registry 插入。

**修复：** 全部身份与轨道冲突检查在修改前完成；仅当本次 `createActor` 实际插入后，`addTrack` 失败才 `removeActor`。

### B. `BbModelAssetEditing` 导入异常安全

引入 `applyImport`：先 `contains` 预检 ID；按纹理→骨架→模型→绑定→客户端资源顺序执行；失败时仅回滚**本次**新增（绑定、模型、无动画引用的骨架、本次纹理），不引入全局资产事务。

`buildClientResources` 仍吞掉客户端缺失环境下的异常（单测/专用服务器）；客户端部分构建失败后的残留属**未故障注入确认**风险，见第 11 节。

### C. 路径引用检查

`ActorPathLibraryPanel.renderPathRow` 每行只计算一次 `editReason` / `deleteReason`。行为不变：被引用仍可打开/编辑/重命名，仅删除受限。

### D. 保存队列回归测试

`ActorLibrarySaveQueueOrderTest` 补充：

- 立即 flush 取消同 Path 延迟写入，避免旧 S1 覆盖 S2
- 不同 Path 隔离
- 失败后重试写入最新合并快照

队列本身仍为同步 `synchronized` + Path 合并；未重写框架。

## 5. 时间单位与精度（DIR-016-03）

| 字段 / API | 单位 | 备注 |
|------------|------|------|
| `TimelineModel.currentTime` / `duration` / in-out | 秒 | float；`setCurrentTime` clamp 到 `[0, duration]` |
| `playbackSpeed` | 倍率 | clamp `[0.1, 8]` |
| `frameRate` | Hz | clamp `[1, 240]` |
| `UIPlaybackBridge` delta | 秒 | tick/20；单帧硬上限 0.5s；步进上限 0.1s + debt |
| `PlaybackOrchestrator.MAX_DELTA_SECONDS` | 0.1s | 直接 `tick(大值)` 会截断；经 Bridge 的播放路径用 debt 补回 |
| `EntityClip.sourceTime` | 秒 | 内部用 `double` clamp 再转 float |
| `ExportFrameSequence` | 秒 | `index/(double)fps` 降低累计误差 |
| `TakeClock` | 纳秒 | 单调墙钟，仅录制 |

**未确认**需要全项目 float→double。导出帧索引路径已用 double 除法。长时间播放的 float 累计误差属理论风险，无本轮复现证据。

## 6. 工程时间 → 片段局部时间（DIR-016-05）

主要入口：

| 入口 | 公式 / 行为 | 证据 |
|------|-------------|------|
| `EntityClip.sourceTime(sceneTime)` | `clamp(sceneTime - start + sourceOffset)` | `EntityClip.java` |
| `EntityClipSampler` 变换插值 | `localTime = time - start`；`t = clamp(local/length)` | `EntityClipSampler.java` ~398 |
| 路由局部时间 | `active.sourceTime(timeSeconds)` 后再 LOOP/ONCE | 同文件 ~703 |
| `ActorAnimationKeyClock` | 与 `AnimationEventClock` / 资源 duration·speed·loop 对齐 | 编辑 seek 写回 `model.setCurrentTime` |
| `CameraPathClip.getNormalizedTime` | 半开区间内归一化到 `[0,1]` | `CameraPathClip.java` |
| `TimelineClip` 局部 | `globalTime - startTime` | `TimelineClip.java` ~668 |

**未发现**已证实的“重复减去 startTime”或“速度乘两次”生产路径 Bug。动画层 `sampleScaled(localTime, speed, loop)` 由采样器一次应用 speed。

## 7. 时间边界语义（DIR-016-06）

| 域 | 语义 | 证据 |
|----|------|------|
| `TimelineClip.containsTime` | **闭区间** `[start, end]` | `time >= start && time <= end` |
| `CameraPathClip.isActiveAt` | **半开** `[start, end)` | `time >= start && time < end` |
| `TimelineClip` 构造 | 最短长度 0.05s | 零时长输入会扩张 |
| 相邻 TimelineClip | 接点可同时 `containsTime` | last-wins 由采样器策略处理 |
| 超出工程 | `setCurrentTime` clamp | 不抛错 |

**不**强制全局左闭右开；相机路径与事件/持续片段保持既有差异。

## 8. 实时预览与导出时间入口（DIR-016-07）

| 入口 | 时间来源 | 调用链 |
|------|----------|--------|
| 普通播放 | Bridge 帧间隔 → Orchestrator `advanceTime` | `GameRendererMixin` → `UIPlaybackBridge` → `PlaybackOrchestrator` |
| 拖动播放头 | UI 计算时间 → `model.setCurrentTime` | `TimelineRenderer` |
| 静止预览 | `getCurrentTime` 或相机 `previewTimeSeconds` | `TimelineCameraController` |
| 录制 | TakeClock + 工程播放 | `PlayerCameraRecorder`；可 `setPlaying(true)` |
| 离线导出 | `ExportFrameSequence` 帧索引时间 | `VideoExportTask` → `sampleForExport` / Sampler EXPORT 上下文 |

导出：

- **不**依赖实时 FPS 决定采样时间（固定 fps 索引）。
- `VideoExportPlaybackState.capture/suspend/restore` 恢复编辑器 time/playing/scrubbing。
- `PlaybackOrchestrator.onExportStarted/Finished` 重置音频与 lifecycle 游标；导出中 Bridge 不推进播放。

## 9. 求值与副作用（DIR-016-08）

- 连续状态（姿态、相机、光照采样）可按同一时间重复求值。
- 离散音频/演员事件依赖 `PlaybackWindow` 与 `audioSeekRevision`：播放推进不 bump seek revision；编辑 seek 会 bump，避免误触发。
- **本轮无已确认**的“暂停仍重复生成实体 / 求值写回关键帧”时间层 Bug。方块效果游标等业务细节留待 Phase 2.x 对应模块。

## 10. 时间生命周期与工程隔离（DIR-016-09）

| 操作 | 时间状态 |
|------|----------|
| New / `resetInMemoryToDefaults` | `currentTime=0`，`playing=false`，`speed=1`，`projectRevision++` |
| Open / Reload | 反序列化恢复 `playbackSpeed` 等；revision++ |
| Director 关闭软退出 | 既有 Phase 1 机制；不另造身份系统 |
| 切世界 | 内存 reset + 重载；Orchestrator `bindModel` 强制 pause |
| 导出 | suspend 时钟态 → 采样写 time → finally restore |

未新增第二套工程身份。

## 11. 已确认问题 vs 尚未确认风险

### 已确认并已修复（本轮）

1. 演员放置先改 Registry 再拒命令（DIR-016-00 A）。
2. BbModel 导入失败回滚不完整（DIR-016-00 B，按执行序补齐作用域回滚）。
3. 路径行重复 `deleteReason` 扫描（DIR-016-00 C）。

### 尚未确认 / 保留回归

| 风险 | 说明 |
|------|------|
| BbModel `buildClientResources` 吞异常 | 客户端半成品资源残留未经故障注入证明 |
| 跨文件 save 抛异常路径 | Phase 1.6 R05：仍建议回归测试，不做跨文件原子事务 |
| 异步资源跨工程隔离 | Phase 1.6 待真机验证 |
| float 长时间累计 | 理论风险；导出路径已用 double 帧索引 |
| `TimelineClip` 闭区间接点双命中 | 设计如此；依赖 last-wins，非本轮强制改语义 |

**无证据**表明需要引入新的全局时间管理框架。

## 12. 测试名称与断言（DIR-016-10）

| 测试 | 断言要点 |
|------|----------|
| `TimelineTimeAuthorityTest.initialProjectTimeIsZeroAndFinite` | 初始 0、未播放、速度 1 |
| `advancePlaybackTimeDoesNotBumpAudioSeekRevision` | 播放推进 ≠ 编辑 seek |
| `editorSeekBumpsAudioSeekRevision` | seek 递增 revision |
| `currentTimeClampsToDurationAndRejectsNegativeViaClamp` | 边界 clamp |
| `pauseDoesNotAdvanceProjectTime` | 暂停不推进 |
| `playingAdvancesByDeltaTimesSpeed` | `Δt * speed` |
| `equalElapsedTimeAtDifferentStepSizesReachesSameTime` | 不同步进同历时 |
| `oversizedDeltaIsClampedByOrchestrator` | 直接 tick 大 delta→0.1 |
| `resumeAfterPauseDoesNotApplyPausedGap` | 暂停间隙不计入 |
| `playbackSpeedChangeAffectsSubsequentAdvancementOnly` | 速度只影响后续 |
| `entityClipSourceTimeAppliesStartAndOffsetOnce` | 源时间映射稳定 |
| `timelineClipUsesClosedInterval` / `cameraPathClipUsesHalfOpenInterval` | 边界语义 |
| `adjacentTimelineClipsShareClosedEndpoint` | 接点双包含 |
| `minimumLengthClipStillContainsStartAndExpandedEnd` | 最小长度 0.05 |
| `resetInMemoryClearsClockState` | reset 清时钟 |
| `reboundModelStopsPlayingClock` | 换绑隔离 |
| `ActorLibrarySaveQueueOrderTest.*` | 延迟取消、Path 隔离、失败重试最新快照 |
| `ExportFrameSequenceTest`（既有） | 固定 fps 与墙钟无关；取消不推进后续帧 |
| `VideoExportPlaybackStateTest`（既有） | 成功/取消/失败 restore |
| `ActorPlacementEditingSafetyTest` | 非当前 Registry 拒绝创建 |

## 13. 修改文件及理由

| 文件 | 理由 |
|------|------|
| `ActorPlacementEditing.java` | 校验先于 Registry 修改；仅回滚本次插入 |
| `BbModelAssetEditing.java` | ID 预检 + 作用域回滚 |
| `ActorPathLibraryPanel.java` | 每行一次 deleteReason |
| `ActorLibrarySaveQueueOrderTest.java` | 真实时序/隔离/重试 |
| `TimelineTimeAuthorityTest.java` | 权威时间与推进生产路径 |
| `ActorPlacementEditingSafetyTest.java` | 放置门禁回归 |
| `docs/reviews/phase-2.1-time-authority-and-sampling.md` | 本报告 |

## 14. 修改前后行为差异

| 场景 | 之前 | 之后 |
|------|------|------|
| 放置时轨道已存在 | 可能已插入演员后抛错 | 抛错前不插入；仅本次插入在 addTrack 失败时回滚 |
| BbModel 导入中途失败 | 纹理/绑定等可能残留 | 本次新增按标志位回滚 |
| 路径库行渲染 | 每行两次引用扫描 | 一次 |
| 保存队列 | 仅有同 Path 合并基础测 | 覆盖延迟取消、多 Path、失败重试 |

时间权威路径：**行为保持**；测试锁定既有语义。

## 15. 构建结果

```text
.\gradlew.bat test build
BUILD SUCCESSFUL in 33s
```

（随后强制 `compileJava --rerun-tasks` 亦成功。）

## 16. Minecraft 人工测试清单

本轮**未**进行真机测试。建议验收时手测：

1. 播放 / 暂停 / 恢复后时间连续，无跳跃吞暂停时间。
2. 拖动播放头后音频与演员事件不误触发整段重放。
3. 2x 速度播放观感与时间码一致。
4. 导出后编辑器播放头与播放状态恢复。
5. 导入 BbModel 时故意冲突 ID，确认无残留文件/库项。
6. 放置重名/已有轨道演员时 Registry 无孤儿。
7. 被引用路径可重命名、不可删除。

## 17. 下一阶段待处理问题

- Phase 1.6 遗留：异步资源跨工程隔离真机验证；save 抛异常与 Dirty 一致性回归（不做跨文件事务）。
- BbModel 客户端资源构建失败的故障注入（若真机出现残留再改吞异常策略）。
- Phase 2.2：播放/暂停/停止/跳转与循环专项（本轮停止于此）。

**Phase 2.1 完成，等待独立验收。**
