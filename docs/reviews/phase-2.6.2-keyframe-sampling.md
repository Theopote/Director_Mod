# Phase 2.6.2 — 关键帧采样与插值一致性

## 1. 审查基线

| 项 | 值 |
|----|----|
| 任务书基线 | `ceb49155f1ec289031e9972d40dc14d766da74c6` |
| 开发起点 HEAD | `c4eca8d3cb97f3012649674840bfea6b778efd0c`（含菜单增强，晚于基线） |
| 本轮范围 | DIR-026-01…06；保留 Phase261R 鼠标回归测试；**不**进入 2.6.3 |
| 构建 | `.\gradlew.bat test build` → **BUILD SUCCESSFUL** |

## 2. DIR-026-01…06 验证结果

| ID | 结论 | 摘要 |
|----|------|------|
| DIR-026-01 | **已修复** | Weather / Season 区间改为半开 `[a,b)`；Weather STEP 固定取左关键帧；精确命中中间关键帧立即切换。TimeTrack 本已半开，补 sanitize。三关键帧 STEP 回归测试通过。 |
| DIR-026-02 | **已修正语义** | 保留 `CATMULL_ROM` / `BEZIER` 序列化名与 smoothstep / smootherstep 运行时；UI 改为「平滑（Smoothstep）」「更平滑（Smootherstep）」；注释与对应表更新。未替换算法，旧工程视觉不变。Season 仍为真 Hermite Catmull-Rom（轨道差异保留）。 |
| DIR-026-03 | **已测试·未改算法** | 关键帧-only 轨道：顺序播放 / 反向拖动 / 直接跳转 / `sampleSnapshot` 在 t=15s 位置·Yaw·Pitch·FOV 一致；snapshot 不污染播放状态；24/30/60/120 FPS 同墙钟命中一致。PathClip 入口种子依赖属设计行为，未发现必须改代码的确定性故障。 |
| DIR-026-04 | **已修复** | `sampleWorldAt`：`setCurrentTime` 后以 `model.getCurrentTime()` 驱动子系统与点光源/方块片段。 |
| DIR-026-05 | **已优化（有上限自适应）** | 短缓区段保持 ≥12 采样；长距离/高弯曲按弦长与中点偏离加密，上限 48。缓存机制保留。弧长相对 64 点参考误差 &lt; 2%。 |
| DIR-026-06 | **已加强** | 公共 `KeyframeSamplingSupport.sanitizeSampleTime`；Weather/Time 入口使用；Weather/Time 排序 `time then id`；重复时间确定性测试通过。 |

## 3. 已确认问题 vs 未复现风险

**已确认并处理**
- Weather 闭区间 + STEP 在中间关键帧的语义脆弱（现统一半开 + 左持有）。
- 采样时间 pre-clamp 与 post-clamp 双源。
- Time 轨道 UI 将 smoothstep 标为 Catmull-Rom。

**测试通过、未改实现**
- 相机关键帧轨道确定性（PathClip 入口状态仍依赖种子；导出/预览应继续走 `sampleSnapshot` / 显式入口）。

**未解决问题 / 后续**
- 各轨道插值枚举仍不完全统一（TimelineInterpolation vs TimeInterpolation vs Season vs Camera）——本轮只对齐文档/UI，不强制合并。
- PathClip（Dolly/Crane/Orbit）跨“无入口种子的冷启动 seek”仍可能 empty；属既有契约。
- 音频离散事件与天气事件窗口规则未改（按任务禁止混入纯状态采样）。

## 4. 修改前后算法差异

| 区域 | 修改前 | 修改后 |
|------|--------|--------|
| Weather 区间 | `[a,b]` 闭区间 | `[a,b)`；末关键帧单独 |
| Weather STEP | `t<1 ? a : b` | 始终 `a`（与半开配合） |
| Season 区间 | 闭区间查找后再边界返回 | 先边界，再半开查找 |
| sampleWorldAt | 子系统用原始 `timeSeconds` | 用 clamp 后 `effectiveTime` |
| Actor 曲线密度 | 固定 12 | 自适应 8…48，基线 12 |
| Time UI 标签 | Catmull-Rom / 贝塞尔 | Smoothstep / Smootherstep（枚举名不变） |

## 5. 插值模式对应表

| 枚举 / 持久化名 | UI 显示（本轮） | 运行时算法 | 典型轨道 |
|-----------------|-----------------|------------|----------|
| `TimelineInterpolation.LINEAR` | 线性 | lerp | 天气、方块、通用 |
| `TimelineInterpolation.SMOOTH` | 平滑 | smoothstep | 天气 |
| `TimelineInterpolation.STEP` | 阶梯 | 持有左关键帧 `[a,b)` | 天气 |
| `TimeInterpolation.LINEAR` | 线性 | lerp | 世界时间 |
| `TimeInterpolation.CATMULL_ROM` | 平滑（Smoothstep） | smoothstep（历史名） | 世界时间 |
| `TimeInterpolation.BEZIER` | 更平滑（Smootherstep） | smootherstep（历史名） | 世界时间 |
| `TimeInterpolation.STEP` | 阶梯 | t→0 持有左 | 世界时间 |
| `SeasonKeyframe.CATMULL_ROM` | 曲线 (Catmull-Rom) | Hermite / 邻帧切线 | 季节（真样条） |
| `SeasonKeyframe.SMOOTH` | 平滑 | smoothstep | 季节 |
| `CameraKeyframe.SegmentPathType.CATMULL_ROM` | （相机曲线） | 几何 Catmull-Rom / Squad | 相机 |
| `ActorRouteClip.CATMULL_ROM` | — | 几何 Catmull-Rom | 演员路径 |
| `InterpolationMode`（骨骼） | — | STEP/LINEAR/SMOOTH | 演员动画 |

**角度：** TimeTrack `lerpAngle` 走最短弧（±180）；相机旋转有独立 LINEAR/BEZIER/CATMULL_ROM/STEP。

## 6. 自动化测试

新增/扩展：
- `KeyframeBoundaryRegressionTest` — STEP 三帧、重复时间、sanitize、半开助手
- `CameraSamplingDeterminismTest` — 顺序/反向/快照/多 FPS
- `ActorRouteSamplingAccuracyTest` — 密度策略与弧长误差
- `KeyframeEvaluationConsistencyTest` — BEZIER=smootherstep 行为
- `TimelineSamplingContextTest` — 有效时钟 clamp

保留：`Phase261RMouseRoutingRegressionTest`。

## 7. 性能测试

Actor 路径：自适应仅提高长/弯区段采样数（≤48），短路径仍约 12；`WeakHashMap` 曲线缓存保留。未观察到全量固定升密。

## 8. 修改文件清单

- `KeyframeSamplingSupport.java`（新）
- `WeatherTrackSampler.java` / `WeatherSample.java`
- `SeasonTrackSampler.java`
- `TimeTrackSampler.java` / `TimeKeyframe.java`
- `TimeKeyframePropertyAdapter.java`
- `TimelinePlaybackSampler.java`
- `ActorRouteSampler.java`
- 测试与本报告

## 9. 最终提交

- 完成提交 SHA：`d5a76ca56545f9c9e87dde35de079601ea431642`
- 基线：`ceb49155f1ec289031e9972d40dc14d766da74c6`

**停止于此，等待代码审查验收。不进入 Phase 2.6.3。**
