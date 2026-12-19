# Phase 2.6.5.1 — 采样入口、时间基准与导出确定性

## 1. 审查基线

| 项 | 值 |
|----|----|
| 任务书基线 | `4ac4a75991dff65a46e8ccf596e77bc6d5d17340` |
| 本轮工作父提交 | `8fa3cea0` |
| 范围 | DIR-030-01…05；**不**进入 2.6.5.2 |
| 构建 | `.\gradlew.bat test build` → **BUILD SUCCESSFUL** |

## 2. 风险确认或排除

| ID | 结论 | 证据 |
|----|------|------|
| **DIR-030-01** | **已确认并修复** | 原 `applyCamera(requested)` 在 `setCurrentTime`/`getCurrentTime` 之前；相机无 TimelineModel clamp。现 `bindPlayheadOrThrow` → 同一 `effectiveTime` 喂相机与世界 |
| **DIR-030-02** | **已确认并修复** | 原相机在 EXPORT scope 外（默认 PREVIEW）。现 `prepareExportFrame` 用 try-with-resources 打开 EXPORT 覆盖相机+世界 |
| **DIR-030-03** | **差异确认；不改序** | 见 §5 依赖表。Follow/LookAt 用历史眼；灯光在演员之后（两边一致）；方块位置差异无错误依赖证据 |
| **DIR-030-04** | **已验证（无删等待）** | 同 t 重复 10 次相机位姿稳定；`WeatherEventController` 在 EXPORT/非 playing 不推进闪电；Actor `timeBits` 快照早退；方块 EXPORT 下 `effectsFrame=false` |
| **DIR-030-05** | **实现正确；补测试** | `index/fps` 双精度网格；覆盖 24–240 FPS、非整数起止、非法参数 |

附带：导出相机在 path clip **半开区间** `[start,end)` 上，当 `effectiveTime == end == duration` 时原采样为空。`applySampleForExport` 增加一次 `Math.nextDown` 回退持有末帧，**不**改变传入的 effectiveTime（世界仍用权威时钟）。

## 3. 修改前后调用链

### 修改前

```
onRenderWorldHead(requested)
  applyCamera(requested)          ← 无 clamp；上下文=PREVIEW
  sampleWorldForExport(requested)
    open(EXPORT)
      setCurrentTime → effective
      driveFullWorldSample(effective)
```

### 修改后

```
onRenderWorldHead(requested)
  prepareExportFrame(requested)
    open(EXPORT) try-with-resources
      effective = bindPlayheadOrThrow(requested)  // TimelineModel 权威 clamp
      applyCamera(effective)
      driveWorldAtBoundPlayhead()                 // 同 clock、同 EXPORT
```

## 4. 修改文件清单

| 文件 | 理由 |
|------|------|
| `VideoRenderPipeline.java` | `prepareExportFrame`：EXPORT scope + 统一 effectiveTime |
| `TimelinePlaybackSampler.java` | `bindPlayheadOrThrow` / `driveWorldAtBoundPlayhead` |
| `TimelineCameraController.java` | 导出半开区间末帧 `nextDown` 回退 |
| `ExportSamplingClockRegressionTest.java` | 01/02/04 生产路径回归 |
| `ExportFrameSequenceTest.java` / `VideoExportSettingsTest.java` | 05 帧序列边界 |
| 本报告 | 交付 |

未修改：鼠标/工具栏/五卡片/切镜规则/静音门控/PNG 续传/场景等待机制。未纳入本地 `CameraGraphEditor.java` 用户改动。

## 5. 子系统依赖关系表（DIR-030-03）

| 依赖 | 数据来源 | 依赖实时世界？ | 用历史采样？ | 结论 |
|------|----------|----------------|--------------|------|
| 方块 → 相机 | 无 | — | — | 无硬依赖 |
| 方块 → 演员 | 无直接 | — | — | 无硬依赖 |
| 方块 → 灯光 | 无直接 | 地形 mesh 可异步 | — | 导出 `awaitTerrain` 等待；非求值序问题 |
| 演员 → 相机目标 | `sampleHistoricalActorEye(id,t)` | 否 | **是** | 实时相机可在演员前 |
| 演员 → 绑定灯光 | `poseFeedback` / 预览实体 | 预览实体 | 部分 | 两边均演员→灯光 |
| 季节 → 天气 | 并行覆盖层 | 否 | 采样 | 顺序可保持 |
| 世界时间 → 环境渲染 | Mixin/覆盖缓存 | 否 | 采样 | OK |

**不调整** Orchestrator / `driveFullWorldSample` 顺序。

## 6. 新增测试及结果

| 测试 | 覆盖 |
|------|------|
| `ExportSamplingClockRegressionTest` | clamp 共用时钟；EXPORT scope；异常不泄漏；同 t×10 相机稳定；越界请求 |
| `ExportFrameSequenceTest` 参数化 FPS | 24/25/30/60/120/240；非整数起止；非法参数 |
| `VideoExportSettingsTest.frameCount…` | 常用 FPS / 自定义区间 / 非法端点 |
| 全量 `test build` | **BUILD SUCCESSFUL** |

## 7. 尚未验证的真实客户端行为

- [ ] 导出范围贴齐时间线终点：末帧相机/方块半开区间观感
- [ ] 等待场景稳定时同 t 重复渲染的画面 diff（GPU/资源进度除外）
- [ ] 自定义导出范围 + 非整数 start 的成片抽帧
- [ ] DIR-027-L01 / L02 / L03（仍打开）
- [ ] 灯光双入口性能（保留至 2.6.6）

## 8. 最终 commit SHA

| 项 | 值 |
|----|----|
| 最终 commit SHA | `c48b2ccf9f768348147619d05e9b179a1bf61d4e` |
| 阶段结论 | Phase 2.6.5.1 完成；停止等待独立审查；**不**进入 2.6.5.2 |
