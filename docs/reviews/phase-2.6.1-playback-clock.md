# Phase 2.6.1 — 播放时钟与时间推进机制

## 1. 审查基线

| 项 | 值 |
|----|----|
| 任务书基线 HEAD | `1b3efc11f814ec2351a621d9a351e2f217125b11` |
| 前置 | Phase 2.5.3 有条件通过；进入 Phase 2.6 |
| 本轮范围 | DIR-024-01…07；**不**进入 2.6.2；不新建第二套时间权威 |

## 2. 逐项处理结果

| ID | 结论 | 处理摘要 |
|----|------|----------|
| DIR-024-01 | **已修复** | 直接调用 `RenderTickCounter.getDynamicDeltaTicks()` / `getFixedDeltaTicks()`（Loom 重映射）；禁止固定 1/60 作为常规时钟；不可用时用单调 `System.nanoTime()` |
| DIR-024-02 | **已修复** | 预览债务上限 `MAX_DEBT_SECONDS=0.5`；超限丢弃墙钟时间并打 warn；挂起间隙 ≥1s 不追赶；导出仍走固定帧时钟 |
| DIR-024-03 | **已修复** | `FrameDelta` 区分 OK / ZERO / INVALID / UNAVAILABLE；合法 0 不发明时间 |
| DIR-024-04 | **已修复** | 新增 `playbackClockEpoch`（Seek / Speed / Range / Scrub）；Bridge `syncDebtLifecycle` 在累债前清旧债；Play/Pause 仍用 `playbackStateRevision` |
| DIR-024-05 | **已修复（局部）** | `TimelineModel.currentTime` 改为 `double`；`advancePlaybackTimePrecise` 保持高精度累加；采样仍暴露 `float getCurrentTime()` |
| DIR-024-06 | **已修复** | 零长度区间禁止持续播放；非循环在 Out 上零 delta 停止；`END_EPSILON` 兼容 float 入点 |
| DIR-024-07 | **已修复** | 删除未使用的 `getRenderDeltaFallback` / `renderDelta`；更新 Orchestrator / GameRendererMixin / UIManager 架构注释 |

## 3. 时间债务降级策略（预览）

| 场景 | 行为 |
|------|------|
| 偶发掉帧（≤0.5s 帧间隔） | 累入债务，每帧最多偿还 0.1s |
| 持续低帧率 | 债务封顶 0.5s；超出墙钟时间丢弃；`catchUpDegraded` + 单次 warn |
| 挂起 / 断点（≥1s） | 清债务；仅推进最多 0.1s；不偿还挂起时长 |
| Seek / Speed / Range / Scrub / Pause-Resume | 清债务与单调基准 |
| 导出 | Bridge 直接 return；不走预览债务 |

**说明：** 预览允许性能降级（丢弃超出预算的墙钟时间，不在丢弃区间合成离散事件）。离线导出使用固定帧时钟，不受 Minecraft FPS 影响。

## 4. 修改文件

- `UIPlaybackBridge.java`
- `PlaybackOrchestrator.java`
- `TimelineModel.java`
- `GameRendererMixin.java`
- `DirectorUIManager.java`
- `Phase261PlaybackClockRegressionTest.java`（新）

## 5. 测试

`Phase261PlaybackClockRegressionTest` 覆盖：多 FPS 等墙钟、5 FPS 债务有界、偶发卡顿、挂起、零 delta、非法 delta、Pause/Resume、Seek、Speed、区间变更、double 精度、零长度区间、精确 Out、clock epoch 语义。

既有 `PlaybackDebtAndLoopConsumerTest` / `TimelineTimeAuthorityTest` / `TimelinePlaybackControlTest` 保持通过。

```
.\gradlew.bat test build
BUILD SUCCESSFUL
```

## 6. 剩余风险

| 项 | 说明 |
|----|------|
| 真机反射/映射 | 已改为直接 Yarn API；仍需 Minecraft 客户端确认 |
| 音频在债务降级后对齐 | 依赖既有 `TimelineAudioController.update()`；真机需听感验收 |
| float 采样接口 | 关键帧/控制器仍为 float；超长工程采样边界可能有 float 量化 |
| `PlaybackCommandsImpl.tick` | 仍保留 Facade 入口，非 renderWorld 主路径 |

## 7. Minecraft 人工测试清单

1. 30 / 60 / 144 / 240 FPS 下同一段 10s 预览时长观感接近。  
2. 复杂场景强制低 FPS：时间线应变慢且不在恢复后疯狂追赶。  
3. 调试断点恢复后不跳过整段挂起时间。  
4. Seek / 改倍率后无“旧债务加速”。  
5. 非循环到达 Out 停止；零长度 In=Out 不能空转播放。  
6. 导出时长与预览工程长度一致（不受 FPS 影响）。

## 8. 最终提交

- 完成提交 SHA：`bf89352192e0d99b11ef75b27638372d65fa79fd`
- 基线：`1b3efc11f814ec2351a621d9a351e2f217125b11`

**停止于此，等待验收。不进入 Phase 2.6.2。**
