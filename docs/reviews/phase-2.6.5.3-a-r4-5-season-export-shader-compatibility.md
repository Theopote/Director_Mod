# Director — Phase 2.6.5.3-A-R4.5 审查与实现报告
## 虚拟季节系统视频导出与光影兼容专项

- **Review Baseline**: `684a5f3934fd4fab7635098331719d34ecb8bfb4`
- **Core implementation (R4.4-R1)**: `807be19371bd339c3fc27261bb940de06c153ff0`
- **Build & Test**: `gradlew.bat test build` — **BUILD SUCCESSFUL**（2,591 tests completed, 0 failed, 3 skipped）

---

## 1. 实际生产调用链（导出一帧）

```
VideoExportManager.start()
  └─ VideoExportTask.run()
       └─ VideoRenderPipeline.renderChannels(time, settings)
            ├─ (worker) ExportCaptureWait.await(future)  ← 可取消 / 超时
            └─ (client render thread)
                 GameRenderer.renderWorld
                   ├─ HEAD → VideoRenderPipeline.onRenderWorldHead
                   │         prepareExportFrame(requestedTime)
                   │           TimelineSamplingContext.EXPORT {
                   │             bindPlayheadOrThrow → effectiveTime
                   │             applyCamera(effectiveTime)
                   │             driveWorldAtBoundPlayhead()
                   │               driveFullWorldSample:
                   │                 1. TimelineSeasonController.onTimelineTick
                   │                 2. WaterFreezeManager.tick()  // 最多 1 个预算批次，≠ 收敛
                   │                 3. weather / world time
                   │                 4. ActorRuntimeController.update()
                   │                    + SeasonWorldEffects.markActorsSyncedToCurrentIce()
                   │                 5. lights / block clips
                   │           }
                   ├─ World render (vanilla / offscreen)
                   │    DirectorRendererRegistry.SeasonVirtualSnow
                   │      → SeasonOverlayRenderer (雪→冰，导出 UI 隐藏仍绘制)
                   │    BlockRenderManagerMixin.renderFluid 抑制虚拟冰处原版水体
                   ├─ onGeometryRendered (高级通道) / TAIL → onRenderWorldTail
                   │    awaitScene():
                   │      PointLightRuntime.awaitTerrain()
                   │      SeasonWorldEffects.awaitTerrain()   // 就绪屏障核心
                   │        flushDirtyColumns
                   │        WaterFreezeManager.tick (再推进 1 个预算批次)
                   │        syncActorsToIceVersion(strict=exporting|EXPORT|HEADLESS)
                   │        SeasonSnowManager.tick + flushPendingApplications
                   │        pending = snow|ice|dirty|actors|settle|!terrainSettled
                   │      chunks / resources / container sections
                   │      ExportSceneReadiness.ready → 连续 2 次无 pending 才放行
                   └─ captureMainFramebuffer → encoder
```

**原则**：单次 `WaterFreezeManager.tick()` 永不等同于结冰完成；导出依赖 `hasPendingWork()` + 演员↔冰面版本同步 + `ExportSceneReadiness` 双稳态，而不是固定等待帧数或取消预算。

---

## 2. 导出就绪屏障条件

| # | 条件 | 实现位置 |
|---|---|---|
| 1 | 唯一时间轴采样时间 | `bindPlayheadOrThrow` → `TimelineModel` effectiveTime |
| 2 | 积雪/结冰使用当前 `SeasonSample` | `TimelineSeasonController.onTimelineTick` |
| 3 | 容器脏列已处理 | `flushDirtyColumns` → invalidate snow/ice |
| 4 | 几何扫描推进必要工作 | budgeted `tick` + `hasPendingWork` |
| 5 | 季节目标收敛 | `!hasPendingWork` 连续两遍 |
| 6 | 水体网格重建 | section rebuild 调度 + `settled()` / `settleFrames` |
| 7 | 渲染缓存更新 | `SeasonOverlayRenderer` 按 version/dirty chunk |
| 8 | 演员与最终冰面一致 | `actorsSyncedIceVersion == iceDataVersion` |
| 9 | 全部满足后才抓帧 | `ExportSceneReadiness` + `awaitScene` |

无法收敛时：外层 `sceneTimeoutSeconds` / `ExportCaptureWait` 超时并报告等待原因；用户可 `requestCancel()`。

---

## 3. DIR-043-01 ~ DIR-043-03 逐项结论

| 编号 | 问题 | 结论 | 处理 |
|---|---|---|---|
| **DIR-043-01** | 单次结冰推进 ≠ 完成 | **确认缺口，已加强** | 明确文档与调用链；`awaitTerrain` 继续按预算推进；新增 `actorsSyncedIceVersion` 屏障；`driveFullWorldSample` 成功采样后标记同步版本；测试覆盖跨预算收敛 |
| **DIR-043-02** | `awaitTerrain` 吞掉演员异常 | **确认缺陷，已修复** | 导出/`EXPORT`/`HEADLESS`/`isExporting` 严格失败并禁止抓帧；预览记录 WARN 并保留 pending 以便重试 |
| **DIR-043-03** | 增量结冰队列性能 | **保留观测，不改算法** | 扩展 `SeasonPerfStats`（waterCache / evalQ / flips / exportAwait / actorIceSync）；待大湖真机数据 |

---

## 4. 确认缺陷与修复证据

### 4.1 DIR-043-02（演员刷新静默失败）
- **原代码**：`catch (Exception ignored)` 于 `SeasonWorldEffects.awaitTerrain`
- **修复**：`syncActorsToIceVersion(strict)`；严格模式抛出 `IllegalStateException("导出场景采样失败：…")`，不更新 `actorsSyncedIceVersion`
- **注意**：`prepareExportFrame` 结束后 EXPORT 上下文已关闭，故严格判定同时检查 `VideoExportManager.isExporting()`

### 4.2 DIR-043-01（演员与冰面时序）
- 导出等待期间冰面版本变化 → 强制演员同步，否则屏障不放行
- `driveFullWorldSample` 仍只推进 **一个** 预算批次（防卡顿回归）

### 4.3 R4.5.3（导出时 UI 隐藏导致季节不绘制）
- **缺陷**：`renderSeasonVirtualSnow` / `renderBlockAnimations` 仅在 `isDirectorActive()` 时绘制
- **修复**：导出中 (`isExporting`) 同样允许绘制，保证 framebuffer 含虚拟雪/冰与容器动画

### 4.4 R4.5.5（取消与恢复）
- 既有路径保留：`VideoExportPlaybackState` / `ExportTimelineSnapshot.close` / 相机 restore / `RenderOverrideSnapshots.resyncAfterVideoExport`（`sampleWorldAt` 重采样季节）
- 本轮未改取消状态机；自动化覆盖见既有 `VideoExportPlaybackStateTest`、`PngSequenceResumeTest`、gametest 取消路径

---

## 5. 原版 / Sodium / Iris 兼容性矩阵

| 环境 | 虚拟雪/冰叠加绘制 | 原版水体抑制 | 阴影/半透明 | 状态 |
|---|---|---|---|---|
| 原版 | `SeasonOverlayRenderer` → `BlockAnimationRenderer` | `BlockRenderManagerMixin.renderFluid` | 深度写 + translucent | **代码路径已实现**；真机视觉已在 R4.4 验收雪/冰 |
| Iris | 复用 `IrisTerrainCompat` 管线桥（容器淡入淡出同源） | 依赖原版/Sodium 流体路径 | 不关光影、无 per-pack 分支 | **桥接存在**；季节+光影组合 **待真机** |
| Sodium | 叠加层仍走 Fabric WorldRenderEvents | **未验证**：Sodium mesher 可能绕过 `BlockRenderManager.renderFluid` | — | **明确限制**：`SeasonRenderCompat` 启动时 WARN；不宣称兼容 |

`SeasonRenderCompat.logOnce()` 在客户端启动时打印矩阵摘要。

---

## 6. 修改文件及原因

| 文件 | 原因 |
|---|---|
| `SeasonWorldEffects.java` | 导出就绪屏障、演员↔冰版本同步、DIR-043-02 严格/预览分流 |
| `TimelinePlaybackSampler.java` | 标注单次 tick ≠ 收敛；成功演员采样后 `markActorsSyncedToCurrentIce` |
| `SeasonPerfStats.java` | 导出等待 / 演员同步 / 结冰队列观测字段 |
| `SeasonRenderCompat.java` | Sodium/Iris 兼容矩阵与启动诊断 |
| `DirectorRendererRegistry.java` | 导出时仍渲染季节叠加与容器动画 |
| `DirectorClient.java` | 启动调用 `SeasonRenderCompat.logOnce` |
| `VideoRenderPipeline.java` | 文档化就绪屏障与 DIR-043 失败传播 |
| `SeasonExportReadinessTest.java` | 11 项生产路径回归（DIR-043 / 跳转 / 相机窗 / 零写入） |
| `phase-2.6.5.3-a-r4-5-….md` | 本报告 |

---

## 7. 自动化测试结果

- **命令**：`.\gradlew.bat test build`
- **结果**：BUILD SUCCESSFUL
- **计数**：2,591 completed / 0 failed / 3 skipped（相对 R4.4-R1 的 2,580 新增 11）
- **新增重点**：
  1. 单预算 ≠ 全场景收敛
  2. 夏↔冬跳转收敛到同一冰集合
  3. 同时间重复采样幂等
  4. 演员同步追踪 `iceDataVersion`
  5. 严格导出传播演员失败
  6. 预览失败可重试
  7. EXPORT 上下文要求严格采样
  8. 容器失效保持 pending
  9. 相机移动更新扫描窗
  10. `SeasonRenderCompat` 摘要稳定
  11. VIRTUAL 零季节世界写入

---

## 8. 性能测量结果 / 待测量事项

**已记录（代码计数器）**：
- `iceWaterCacheSize`、`iceEvalQueueRebuilds`、`iceEvalQueueSortNanos`、`iceEvalQueueRemaining`、`iceStateChanges`、`iceSectionRebuilds`
- `exportAwaitCalls`、`exportAwaitNanos`、`exportActorIceSyncs`
- `worldWrites` / `iceWorldWrites`（VIRTUAL 应为 0）

**待真机大湖/导出测量后再决定是否改算法（DIR-043-03）**：
- 水面缓存总量 N vs 翻转量 K
- 队列构建耗时、季节扫描耗时、导出等待次数与耗时
- 区块段重建次数、渲染缓存命中率、每帧准备耗时

---

## 9. 真机测试清单

1. 夏季直接跳冬季后导出短片：首帧起演员贴地与冰面一致，无半结冰错位帧
2. 冬季跳夏季导出：冰面消失后演员回落正确，无静默错帧
3. 大湖（>2k 水面）导出：观察等待提示与超时，确认最终帧冰面完整且无卡顿尖刺回归
4. 容器改水面后导出：屏障等待脏列/重扫，无孤立冰
5. 导出中取消 / 等待中取消：播放头、季节、演员、相机、UI 恢复正确
6. 静态 PNG 与 PNG 序列断点续导
7. Director UI 隐藏或仅导出模式：帧内仍有虚拟雪/冰
8. 原版无光影：水体抑制与冰叠加无双画
9. Iris + 常用光影：开关/重载后季节叠加；记录任何 Missing program / 深度异常
10. Sodium（若安装）：对比水体是否仍可见于虚拟冰坐标；若双画，确认 WARN 日志并记为已知限制
11. VIRTUAL 模式导出前后世界方块无季节写入

---

## 10. 最终 Commit SHA

- **实现与测试提交**：`aaf93fadb38fbe7d85101cfd00d32e7537876ec5`

---

**停止点**：不进入 R4.6；等待独立代码审查与真机验收。
