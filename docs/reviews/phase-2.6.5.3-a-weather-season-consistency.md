# Phase 2.6.5.3-A — 天气、季节与环境状态采样一致性

## 1. 基线

| 项 | 值 |
|----|----|
| Baseline HEAD | `4190c81858870a04847a77b7088a66877428d6ab` |
| 范围 | DIR-035-01 … DIR-035-05 |
| **不**进入 | Phase 2.6.5.3-B |
| 保留 | 相机预检/朝向修复、awaitTerrain、分批扫描、WorldRenderOverride、粒子种子场 |

## 2. 实际调用链

### 预览

```
PlaybackOrchestrator.sampleEnvironment(t)
  → TimelineSeasonController.onTimelineTick / previewAt
  → TimelineWeatherController.updateForPlayback
WorldRenderer → WeatherParticleController.tick (PREVIEW)
             → SeasonWorldEffects.tick → Snow/Ice managers
```

### 导出

```
prepareExportFrame(EXPORT)
  → driveWorldAtBoundPlayhead → season + weather samples
  → awaitScene → SeasonWorldEffects.awaitTerrain (+ flush apply budget)
WorldRenderer → WeatherParticleController：清空预览粒子池（不开放任意实时粒子）
雨雪梯度 / 天空：WorldRenderOverride（仍参与导出画面）
```

## 3. 问题结论

| ID | 结论 | 处理 |
|----|------|------|
| DIR-035-01 | 目标覆盖由采样+噪声决定；同采样短路；await 推进 apply | 已加强 |
| DIR-035-02 | 无方块→季节失效钩子 | **已补** `notifyExternalBlockChange` + 列失效 |
| DIR-035-03 | EXPORT 早退不清池 | **已修** 清空池并保留 sample |
| DIR-035-04 | `Owned.ground` 永不刷新 | **已修** 跨列 / terrainGen 刷新 |
| DIR-035-05 | `previewAt` 忽略 disabled/empty | **已修** 与 tick 对齐 |

未复现 / 真机项：完整 Minecraft 积雪视觉在 scrub vs 导出帧的像素差；离线确定性粒子几何绘制（当前导出依赖 Override 梯度 + 预览池隔离，`WeatherParticleField` 已具备确定性基础）。

## 4. 修改文件

| 文件 | 理由 |
|------|------|
| `TimelineSeasonController.java` | previewAt 统一 empty/disabled/equals |
| `SeasonSnowManager.java` | 列失效、apply 标志、flushPendingApplications |
| `WaterFreezeManager.java` | 同采样短路、列失效、apply 标志 |
| `SeasonWorldEffects.java` | notifyExternalBlockChange；await 推进 tick/flush |
| `ClientChunkReadinessMixin.java` | 方块写入通知季节缓存 |
| `WeatherParticleController.java` | 导出清池；地面高度生命周期 |
| `NoiseField.java` | `snowLayers` 公开供测试 |
| `SeasonSamplingConsistencyTest.java` | 季节确定性 / 入口一致性 |
| `WeatherParticleConsistencyTest.java` | 粒子场 / 导出隔离 / ground gen |
| 本报告 | 交付 |

## 5. 测试与断言

| 测试 | 核心断言 |
|------|----------|
| `samplerOrderIndependentAtSameTime` | 正/逆/冷启动 SeasonSample 相等 |
| `snowLayerTargetsAreDeterministicFromNoiseAndParams` | NoiseField 层数稳定 |
| `identicalSeasonSampleDoesNotCreatePendingWorkFromScratch` | 重复提交不扩大 pending |
| `previewAtClearsWhenSamplerEmptyLikeTimelineTick` | 删键后 preview 清 override |
| `muteUnmuteAndDisableClearAndRestore` | 静音往返 |
| `summerWinterTransitionMatchesForwardAndReverse` | 夏→冬正逆向一致 |
| `particleFieldIsOrderIndependent` | Field 点集全等 |
| `exportContextClearsParticlePoolWithoutDroppingSample` | EXPORT 空池、保留 sample |
| `clearWeatherDuringExportStillClearsPool` | 导出中 mute/解绑仍清池 |
| `invalidateGroundCacheBumpsGeneration` | 地形通知推进 generation |

既有 `SeasonSystemRegressionTest` / `WeatherSystemRegressionTest` 继续通过。

## 6. 导出等待与世界恢复

- `awaitTerrain` 仍检查 snow/ice pending、settleFrames、区块构建；**未删除**。
- await 循环内额外 `tick` + `flushPendingApplications`，加速目标层落地。
- `restoreAll` / `clearAll` 路径保留；季节自写方块通过 `applying*` 标志避免自触发全列失效。

## 7. 保护范围

未改：鼠标工具、DockSpace/状态栏、BlockPicker、相机 endpoint hold / lastSample / 导出预检、演员历史姿态、PNG 续导、五卡片 UI。雷暴离散事件留给 2.6.5.4。

## 8. 待真机验收

- [ ]  scrub 到冬季中点 vs 导出同帧积雪厚度观感
- [ ] 方块动画抬地后积雪是否跟到新表面
- [ ] 导出视频雨雪梯度与预览一致；无残留预览粒子
- [ ] 导出取消后预览雨雪粒子可恢复
- [ ] 静音季节轨后雪/冰完整恢复

## 9. 构建与最终 SHA

| 项 | 值 |
|----|----|
| 构建 | `.\gradlew.bat test build` → **BUILD SUCCESSFUL** |
| 最终 commit SHA | `93bda3f626ab6dc8a5340bff01e7eb348f21fb96` |
| 结论 | Phase 2.6.5.3-A 交付；停止；**不**进入 2.6.5.3-B |
