# Phase 2.6.4-R2 — 播放门控一致性与回归测试闭环

## 1. 审查基线

| 项 | 值 |
|----|----|
| 审查 HEAD（任务书） | `60e91d393b4fc17f0d8b523117463427b8669da2` |
| R1 核心提交 | `c5c9399faa98554d253ef725c99084f68138881a` |
| 本轮工作父提交 | `a0ed7d0d`（含无关导出锁定提交；未改五卡片/鼠标） |
| 范围 | DIR-029-01…05；**不**进入 2.6.5；不删灯光双入口 |
| 构建 | `.\gradlew.bat test build` → **BUILD SUCCESSFUL** |

## 2. 实际缺陷及源码证据

| ID | 证据 | 处理 |
|----|------|------|
| **DIR-029-01** | `needsClipBlockUpdate` 已比 `lastBlockTrackGateHash`，但 `update()` 暂停 early-return（约原 878–889 行）**未**检查 gate → mute 唤醒后每帧进 update 又立刻 return，gate 永不提交 | early-return 增加 `blockTrackGateHash(activeModel) == lastBlockTrackGateHash`；`PreviewFrameState` 回滚含 gate |
| **DIR-029-02** | `offlineDriveSubsystemsRecordsActorsBeforeLights` 测试内手工 `PREVIEW.run("点光源"/"方块片段")` | 改为真实 `sampleWorldAt(…, PREVIEW)`；生产侧抽出 `driveFullWorldSample` 供 sampleWorldAt 唯一调用 |
| **DIR-029-03** | 公开 `applyTimeSample` / `previewAtKeyframeTime` / `rebuildFromActiveTrack` 可在 mute 后重获世界时间副作用 | 上述入口统一 `isPlaybackTrackLive` + `releaseOverrideIfHeld` |
| **DIR-029-04** | `seasonMuteClearsEnabledSample` 只调 `onTimelineTick`，未覆盖本轮改的 `previewAt` | 新增 `seasonPreviewAtReleasesAndRestoresOnMuteToggle` |
| **DIR-029-05** | `Objects.hash` 装箱；`previewAt` mute 打 WARN | 原始类型 gate hash；mute/失败 preview 降为 debug |

## 3. 修改前后调用链

### 3.1 容器 Mute（Pause）

**修改前**

```
Mute → needsClipBlockUpdate=true
  → update() → paused early-return（无 gate 检查）
  → lastBlockTrackGateHash 未提交 → 每帧重复唤醒
```

**修改后**

```
Mute → needsClipBlockUpdate=true
  → update() → gate 不等 → 走差分采样（muted 轨 trackEnabled=false）
  → 成功后提交 lastBlockTrackGateHash → needsClipBlockUpdate=false
```

离线/导出（`!preview`）仍不提交 preview gate；`PreviewFrameState` 在非 preview 失败回滚时恢复 gate，避免污染实时预览。

### 3.2 离线世界采样顺序

```
sampleWorldAt
  → driveFullWorldSample（生产唯一编排）
       季节 → 天气 → 世界时间 → 演员 → WeatherRenderer → 天气事件
       → 点光源 → 方块片段
```

测试只调用 `sampleWorldAt`，不再手工追加标签。

### 3.3 时间控制权

```
update / applyTimeSample / previewAt / previewAtKeyframeTime / rebuildFromActiveTrack
  → !isPlaybackTrackLive → releaseOverrideIfHeld() → clear（resume + sync）
```

## 4. 修改文件及理由

| 文件 | 理由 |
|------|------|
| `TimelineClipBlockController.java` | 内外门控一致；gate 提交/回滚；无装箱 hash |
| `TimelineWorldController.java` | 底层采样/关键帧预览/重建 mute 门控；降噪 |
| `TimelinePlaybackSampler.java` | `driveFullWorldSample` 生产与测试共用 |
| `PlaybackOrchestrator.java` | 统一 `PlaybackSubsystemTrace.record` |
| `PlaybackSubsystemTrace.java` | 去掉对外 `current()`，仅 `record` |
| `OwnershipReleaseRegressionTest.java` | 真实 update 闭环、sampleWorldAt 顺序、季节 preview、时间 apply |
| 本报告 | 交付 |

未修改：鼠标左右键、工具栏、五卡片 UI、相机切镜、灯光双入口、PlaybackOrchestrator 子系统顺序。

## 5. 真实回归测试覆盖

| 测试 | 断言 |
|------|------|
| `containerMuteCompletesPausedUpdateAndSettlesGate` | Pause + Mute → `update()` → gate 提交且 settle；Unmute 同样；不测仅 needs 返回值 |
| `offlineSampleWorldAtRecordsActorsBeforeLightsAndBlocks` | 真实 `sampleWorldAt`：演员 &lt; 点光源 &lt; 方块 |
| `realtimeTickRecordsActorsBeforePointLights` | 真实 `orchestrator.tick` |
| `timeMuteReleasesOverride…` | `applyTimeSample` + muted `previewAtKeyframeTime` 不接管 |
| `seasonPreviewAtReleasesAndRestoresOnMuteToggle` | preview → mute → preview → unmute → preview |
| 全量 `test build` | **BUILD SUCCESSFUL** |

## 6. 已排除风险及证据

| 风险 | 结论 |
|------|------|
| 全局清空 `BlockVisualStateManager` | 未使用；muted 轨仅 `trackEnabled=false` 差分 |
| 每帧全量重建 | 未引入；gate 提交后 pause 可 settle |
| 统一实时/离线全部顺序 | 未做；仅保证离线测试读生产编排 |
| 删除灯光双入口 | 保留至 2.6.6 |
| DIR-027-L01/L02/L03 | **仍打开** |
| 用户本地 `TimelineControlBar.java` 改动 | **未纳入本提交** |

## 7. 性能影响

- Gate hash：去掉 `Objects.hash` 临时装箱
- Trace：生产未 `begin()` 时单次 ThreadLocal get 后早退
- 时间/季节 mute preview：不再每帧 WARN

## 8. 完整构建结果

`.\gradlew.bat test build` → **BUILD SUCCESSFUL**

## 9. 尚未完成的 Minecraft 真机测试

- [ ] Pause 下容器 Mute/Unmute：遮挡/透明立即收敛
- [ ] 静音时间轨编辑关键帧：不冻结太阳、原版昼夜正常
- [ ] 季节 preview mute 真机积雪/结冰清除
- [ ] 导出帧灯光/方块顺序与画面一致性
- [ ] DIR-027-L01/L02/L03；灯光双入口性能（2.6.6）

## 10. 最终 commit SHA

| 项 | 值 |
|----|----|
| 最终 commit SHA | `7b7d2e587cf0a0d9af71e97ef95495c9b9df86cb` |
| 阶段结论 | Phase 2.6.4-R2 完成；停止等待独立验收；不进入 2.6.5 |
