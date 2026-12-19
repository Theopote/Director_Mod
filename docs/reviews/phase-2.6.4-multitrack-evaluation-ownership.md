# Phase 2.6.4 — 多轨道求值顺序、控制权与生命周期

## 1. 审查基线

| 项 | 值 |
|----|----|
| 任务书基线 | `c60c41e399a45f900d5ad257fa625a9b3e365e22` |
| 本轮范围 | DIR-028-01…06；记录 DIR-027-L01…L03；**不**进入 2.6.5 |
| 构建 | `.\gradlew.bat test build` → **BUILD SUCCESSFUL** |

## 2. 实际多轨道调用链

### 2.1 实时播放（`PlaybackOrchestrator`）

```
tick → (playing ? advanceTime : ∅)
  advanceTime 内 sampleEnvironment:
    01 Season.onTimelineTick
    02 Weather.updateForPlayback
  driveSubsystems:
    03 TimelineClipBlockController.update   (若 needsClipBlockUpdate)
    04 TimelineCameraController.updateOwnerAndSample
    05 TimelineWorldController.update
    06 TimelineAudioController.update
    07 ActorRuntimeController.update(windows)
    08 PointLightRuntime.update
    09 WeatherRenderer.tick
    10 Weather.tickEvents
```

另：`DirectorClient` END_CLIENT_TICK 可能再次调用 `PointLightRuntime.update`（与编排器双通道，见未证实风险）。

### 2.2 离线世界采样（`TimelinePlaybackSampler.sampleWorldAt`）

```
setCurrentTime → driveSubsystems:
  01 Season
  02 Weather sample
  03 World time
  04 Actors
  05 WeatherRenderer
  06 Weather events
然后:
  07 PointLightRuntime
  08 TimelineClipBlockController
```

**相机不在此路径**；导出由 `VideoRenderPipeline` 先 `applyCamera` 再 `sampleWorldForExport`。

### 2.3 模式对照

| 模式 | 入口 | 相机 | 世界子系统 |
|------|------|------|------------|
| Play | Orchestrator.tick | driveSubsystems 内 | 同上 |
| Pause | tick，无 advanceTime | 仍 updateOwnerAndSample（静态持有） | 以冻结播放头采样 |
| Scrub | Model scrubbing + camera tick | 同 play 采样，关 runtime seed | Orchestrator 不发事件窗 |
| Preview | setStaticPreviewAt | 静态 sample | 按需 |
| Export | VideoRenderPipeline | 先于世界 | sampleWorldForExport |
| Headless | sampleWorldHeadless | 无 | 时钟恢复；无生产调用者 |

## 3. 实际求值顺序图（逻辑依赖）

```
权威时间 (TimelineModel)
    ├─ 环境 (Season / Weather / Time)
    ├─ 方块 (CONTAINER)     ──实时可先于演员；离线在演员之后
    ├─ 演员 (ActorRuntime)  ──灯光依赖 poseFeedback / 预览实体
    ├─ 相机 (独立控制器)    ──Follow/LookAt 用 sampleHistoricalActorEye(time)
    ├─ 灯光 (PointLight)    ──须在演员之后（离线满足；实时亦在演员后）
    └─ 音频
         └─ 最终画面
```

**DIR-028-01 结论（已验证，未改顺序）：**  
Follow / Orbit / Look At Actor 通过 `sampleHistoricalActorEye(id, time)` 读取**工程姿态**，不依赖本帧 `ActorRuntimeController.update` 的 live 实体，故实时路径「相机在演员前」**不会**造成跟随一帧延迟。  
演员绑定灯光使用 `poseFeedback` + 预览实体，编排器与离线均在演员之后更新灯光——顺序正确。

## 4. TrackType 控制权矩阵

| 类型 | 多轨道 | 冲突规则 | Mute 生产生效 | Solo |
|------|--------|----------|---------------|------|
| CAMERA | 是 | 单 active；切镜取 ≤t 最新 cut（跳过 muted） | **是（本轮补齐 live）** | 否 |
| ACTOR | 是 | 各轨独立；同 actorId 多轨时 poseFeedback 歧义为 null | 是 | 否 |
| WEATHER | 是 | 单 active | **是（本轮）** | 否 |
| TIME | 是 | 单 active | **是（本轮）** | 否 |
| SEASON | 是 | 单 active | **是（本轮）** | 否 |
| LIGHT | 是 | 过滤 mute/visible/solo；同 lightId 取最晚开始 clip | 是 | 是 |
| AUDIO | 是 | TimelineAudioPlaybackPolicy | 是 | 是 |
| CONTAINER | 是 | visible + unlocked + **mute（本轮）** | **是（本轮）** | 否 |
| VOXEL | 是 | visible/mute/solo（渲染器） | 是 | 是 |

禁止统一 last-wins：相机用切镜/激活轨；环境用 active；灯光/音频可叠加过滤。

## 5. 环境属性所有权矩阵

| 属性 | 目标/插值 | 渲染覆盖 | 世界写入 | 退出恢复 |
|------|-----------|----------|----------|----------|
| 天气强度等 | WeatherTrackSampler | WorldRenderOverride / WeatherRenderer | 预览侧覆盖；服务端原版可共存 | Controller.clear / onDisabled |
| 季节 | SeasonSampler | 季节效果传播 | propagateToWorld | disabled sample + cleanup |
| 世界时间 | TimeTrackSampler | Mixin 读缓存 / freeze | applyTimeSample | clear / shouldFreezeTime=false |
| 原版天气 | 服务端 | Director 覆盖优先于显示 | forceDisableVanilla 为空操作 | 清除覆盖后回服务端 |

未发现「每帧强制重置整个世界环境」；存在覆盖层与原版并行的设计。Mute 后清除 override，避免残留。

## 6. 生命周期状态恢复矩阵

| 操作 | 相机 | 演员 | 灯光 | 环境 | 方块 | 音频 |
|------|------|------|------|------|------|------|
| Pause | 保持 TIMELINE 采样（若有） | 冻结时间更新 | 继续采样 | 继续 | 可见性停驻 | pause 清理债务 |
| Stop play | stopPlayback → 静态预览 | 同上 | 同上 | 同上 | 同上 | — |
| Scrub | 更新连续态 | 更新 | 更新 | 更新 | 更新 | seek revision |
| Track mute | 释放 ownership | 跳过轨 | 过滤 | clearOverride | 跳过轨 | 静音 |
| Project switch | init 重绑 | bind 重建 | 模型驱动 | 重建 | 模型驱动 | reset |
| Director close | reset + 释放 | clear previews | clear | clear | cleanup | — |
| Export begin/end | save/restore ExportState | 冻结时间线 | 再同步 | sampleWorld | 再同步 | onExport* reset |

Pause ≠ Close：pause 不 teardown。

## 7. 已确认缺陷与修复

| ID | 位置 | 修复 |
|----|------|------|
| DIR-028-03 Camera live mute | `CameraTrackSampler.sampleAtTime` 无 mute；`updateOwnerAndSample` 可对 muted active 采样 | sample/live/export 拒 muted；resolveCut 无 unmuted cut 时清空 |
| DIR-028-03 Weather mute | `updateForPlayback` 忽略 mute | mute → clearOverride |
| DIR-028-03 Time/Season mute | 仅 isValidTrack | `isPlaybackTrackLive` |
| DIR-028-03 Container mute | 仅 visible/locked | 同步检查 `!isMuted()` |

**未改求值顺序**（DIR-028-01 无缺陷证据）。

## 8. 未证实风险

| 项 | 说明 |
|----|------|
| 双通道灯光 tick | Orchestrator + END_CLIENT_TICK |
| 同 actor 多轨 | 历史眼取首个非 mute 轨；live poseFeedback 多轨失败 |
| 灯光 seek 首帧 | 预览实体未就绪时 actor-bound light 可能空一帧 |
| DIR-027-L01 | lastSample 朝向回退 |
| DIR-027-L02 | 相对相机无确定性入口无法导出 |
| DIR-027-L03 | 音频/天气事件消费者完整真机 |

## 9. 修改文件

- `CameraTrackSampler.java` / `TimelineCameraController.java`
- `AbstractModelTimelinePlaybackController.java` / `AbstractTrackTimelinePlaybackController.java`
- `TimelineWeatherController`（经基类）/ `TimelineSeasonController.java` / `TimelineWorldController.java`
- `TimelineClipBlockController.java`
- `MultitrackEvaluationOwnershipTest.java`
- 本报告

## 10. 回归测试

- `MultitrackEvaluationOwnershipTest`：muted camera 释放；weather mute；snapshot 灯光契约；同时间重采样稳定
- 既有 Camera / Weather / Light / Actor mute 测试保留

## 11. 性能影响

- 每帧额外 `isMuted()` 布尔判断；无全局缓存清理；未调整子系统顺序

## 12. 真机验收清单

- [ ] 静音激活相机轨：画面立即回玩家相机；取消静音恢复
- [ ] 静音天气/时间/季节：覆盖清除，原版恢复
- [ ] 静音容器轨：方块片段停止驱动
- [ ] Follow 相机 + 演员路径：无明显一帧滞后
- [ ] 演员绑定点光源：跟随演员，Seek 后尽快恢复
- [ ] 多相机切镜 + 静音非激活轨
- [ ] 工程切换无残留相机 ownership
- [ ] 导出结束恢复编辑器播放头与相机

## 13. CI 与最终 SHA

| 项 | 值 |
|----|----|
| 本地 | `.\gradlew.bat test build` → **BUILD SUCCESSFUL** |
| 最终 commit SHA | `a66abd1cfba7072e67bb3e78eddaa2bff3a5d27b` |
