# Phase 2.11-E.3 — 发布前大型工程性能、资源占用与长期运行稳定性专项审查报告

> **工作原则**：Audit First、Measure Before Optimize、Fix Only Confirmed Issues（不重构已冻结模块，不牺牲视觉正确性与导出画质，不新增常驻复杂诊断面板，不以无头测试冒充真实 GPU/显存数据，不接管并行开发中的群演模块）
> **前置状态**：
> - Phase 2.11-E.2（视频导出、音频混音与音画同步）：**30/30 全部通过 / PASS / FROZEN**（已更新 `docs/reviews/PHASE_2_11_E_2_REVIEW.md`）
> - Phase 2.11-C（视频导出系统最终审查）：**32/32 全部通过 / PASS / FROZEN**（已更新 `docs/reviews/PHASE_2_11_C_REVIEW.md`，原 C 组 6 项音频专项依据 E.2 真机验收闭环）
> **真机验收结论**：**基本通过 / 条件性冻结（CONDITIONAL PASS / FROZEN）**——用户粗略真机验收基本通过、无新增阻断问题，允许进入 Phase 2.11-E.4；不虚构具体通过项目数量。E.3 无头灯光采样基准（仅覆盖灯光采样、快照构建与 1,024 次空间光照查询）不能替代整个 Director 的客户端综合性能测试，模拟 108,000 帧统计写入不能替代真实客户端 30 分钟连续运行测试。
> - 跨阶段保留事项：百万方块真实世界容器压力测试、64 演员实际渲染压力测试、4K + BSL 光影导出及驱动显存观察、30 分钟以上连续编辑、10 分钟以上循环播放、1,000 片段工程同步自动保存体感、超大时间线水平裁剪扫描性能、Java Heap/GPU 资源/队列长期变化、Phase 2.11-D.3 选择边界测试、删除演员后灯光解绑及 Undo 恢复真机补测、并行群演系统独立专项、干净 Git 提交快照独立构建验证

---

## 1. 实际审查基准 SHA、并行工作区状态与运行环境

- **实际审查基准 HEAD**：`d320ce295535b9fc0c814256d8f33d72b05e9ffd`（`Phase 2.11-E.2: audio export diagnostics, mixer guards, A/V sync & FFmpeg tests, and review report`）
- **并行开发工作区状态（全程严格保护，零修改、零回退、零暂存、零提交）**：
  - `M src/main/java/com/director/actor/animation/ActorPerformance.java`
  - `M src/main/java/com/director/ui/actor/pose/CrowdTraffic.java`
  - `M src/main/java/com/director/ui/actor/pose/EnsembleAvoidance.java`
  - `M src/main/java/com/director/ui/actor/pose/EnsemblePreview.java`
  - `M src/main/java/com/director/ui/actor/pose/SequenceRoutes.java`
  - `M src/main/java/com/director/ui/actor/pose/SequenceTerrain.java`
  - `?? src/main/java/com/director/ui/actor/pose/SequenceDetour.java`
- **硬件与 JVM / 构建环境**：
  - CPU：`13th Gen Intel(R) Core(TM) i7-13700KF`
  - 系统物理内存：`63.8 GiB`
  - OS：Windows
  - JVM：`OpenJDK 25.0.4.1 LTS (Eclipse Adoptium, 64-Bit Server VM)`
  - 构建链路：Gradle 9.9.4 + Fabric Loom 1.14.10（Minecraft 1.21.10 / Yarn `1.21.10+build.3-v2`）
- **测试覆盖状态如实说明**：全量测试在当前工作区执行，覆盖「本提交代码 + 7 个未提交并行群演文件」的联合代码状态；当前环境为无头自动化测试环境，**未运行真实 Minecraft 图形客户端**，因此不虚构真实游戏 FPS、GPU 耗时、驱动显存或 30 分钟客户端真机结果。

---

## 2. Phase 2.11-B 原有性能与长期稳定性遗留观察项

自 `docs/reviews/PHASE_2_11_B_REVIEW.md` 完整提取（未进行真机测量前保持未确认状态）：

1. 真实 GPU 帧率、4K + BSL 光影导出耗时及驱动级显存长期占用趋势；
2. 30 分钟以上连续编辑、10 分钟以上循环播放的长时间客户端稳定性；
3. 大型真实世界容器（10 万–100 万方块）在 Sodium + Iris 下的实际区块重建吞吐与视觉交接表现；
4. 1,000 片段极限工程触发 `AutoSaveManager.flushNow()` 同步写盘时的主观交互流畅度；
5. `TimelineClipRenderer` O(N) 水平视口裁剪扫描在超大工程下的实际帧时间表现；
6. 2.11-B 原 30 项真机压力清单（大型工程播放 / 密集时间线编辑 / 长时间稳定性 / 资源生命周期 / 高负载视频导出）均未在真机逐项测完，统一并入本阶段分级压力真机清单。

---

## 3. 已有性能测量机制与指标区分

复用仓库既有默认关闭的 `DirectorPerformanceDiagnostics` 与 `PerformanceDiagnosticsDialog`（不重复造轮子，不增加常驻面板）：

| 指标类别 | 具体指标 | 数据来源性质 |
|---|---|---|
| **实际测量值** | FPS、Last / Avg / P95 / P99 帧时间（120 帧固定原始 `long[]` 环形缓冲）、Java Heap Used / Max、容器/演员/灯光/特效/相机/UI/导出 CPU 耗时、轨道数、片段数、区块待处理/峰值/过期丢弃数、粒子请求/接受/拒绝与快速跳过数 | 运行时真实测量（默认关闭零开销，按需 0.25s 聚合） |
| **理论估算值** | `CameraDepthOfFieldLifecycle.Stats`（Director 自有 `colorCopy` + `lensBuffer` 尺寸估算 `~X.X MiB est.`） | 基于分辨率与格式计算，**不等同于驱动级实际 GPU 显存** |
| **当前环境无法获取** | 真实 GPU 渲染耗时、驱动级显存回收曲线、真实 Minecraft + Sodium + Iris + BSL 游戏 FPS 与 30 分钟实机表现 | 须通过真机验收结合诊断面板与显卡监控获取 |

---

## 4. 全模块性能与资源边界审计（Sections 3–11）

| 审查域 | 审计结论 | 关键核查依据 |
|---|---|---|
| **静止编辑与时间线采样** | **基线完好** | `TimelineClipBlockController.needsClipBlockUpdate(model)` 暂停稳定态跳过方块更新；`PreparedLightSnapshot` 不可变快照静止态复用；只读采样不修改 `editRevision`。 |
| **大型容器与区块更新** | **基线完好** | `WholeContainerRenderSections` 严格有界（预览限流 16 区块/帧、导出 32 区块/帧、单区块在途上限 8、代数追踪上限 8,192、`sessionEpoch` 过期结果丢弃与同帧脏合并）；`BlockParticleBudget` 50ms 窗口上限 2,048 且预算耗尽 O(1) 快速退出。 |
| **多演员与缓存** | **基线完好（含 1 项 P2 已修）** | `ActorPropTimelineSampler.CACHE`、`ActorCacheDependencies.CACHE`（含 `MAX_CACHED_TRACKS` 上限）、`ActorSelectionOutline`、`NativeActorRenderPoses`、`PlayerActorRenderPoses`、`ActorRouteSampler` 均使用 `WeakHashMap`；`ActorSkinTextureManager.clearAll()` 在工程切换与资源清理时销毁动态纹理并清空正负缓存。**唯一确认缺口**：`ActorProjectDiagnostics.LOGGED` 静态 `ConcurrentHashMap` 无上限且断连未清理（**E3-P2-01 已修复**）。 |
| **摄像机、灯光、景深与导出** | **基线完好** | `CameraDepthOfField` 按需创建 + 3s 空闲释放 + `lifecycleEpoch` 线程安全释放；`OffscreenVideoRenderer` 复用目标且 `try/finally` 释放；`VideoRenderPipeline` 逐帧同步传递所有权（`RenderedExportFrame` `try-with-resources` 立即关闭 `NativeImage`，不驻留全片帧）；`TimelineAudioExporter` 8192 帧分块流式混音 + 64 MiB LRU `AudioDecodeCache`。 |
| **ImGui 界面与 Undo 历史** | **基线完好** | `TimelineClipRenderer` 按 `visibleStart..visibleEnd` 水平裁剪不可见片段/关键帧；`TimelineCommandHistory` 严格有界 `maxHistorySize = 100` 且切工程清空；`DirectorPerformanceDiagnostics` 固定 120 帧原始数组无每帧分配。 |

---

## 5. 已确认问题与修复方案

| 编号 | 级别 | 代码位置 | 问题描述 | 修复方案 | 状态 |
|---|---|---|---|---|---|
| **E3-P2-01** | **P2** | `ActorProjectDiagnostics.java`、`DirectorClient.java` | 静态 `ConcurrentHashMap<String, Long> LOGGED` 用于 30 秒日志去重，但从未淘汰过期条目且生产路径从未调用 `clearLogDedup()`；长时间跨工程编辑含缺失素材场景下可能无界增长 | 在 `ActorProjectDiagnostics.logOnce()` 增加 `MAX_LOG_DEDUP_ENTRIES = 512` 上限（满时先淘汰过期条目，仍满则清空），新增 `logDedupSize()` 供测试验证，并在 `DirectorClient.cleanupSessionOnDisconnect()` 与 `observeClientDimension()` 中调用 `clearLogDedup()` | **已修复** |

- **P0 / P1 已确认缺陷**：**0 项**。
- **未修改项及原因**：已冻结的容器、演员、灯光、摄像机、景深、时间线与视频导出核心管线均经核实具备明确边界且无新的已确认热点或泄漏，按工作原则保持零不必要改动。

---

## 6. 实际执行的无头分级压力测试与 CPU 基准

测试文件：`src/test/java/com/director/timeline/playback/Phase211E3PerformanceAndStabilityTest.java`（**3 / 3 通过**）
测量方法：每档执行 3 轮预热 + 7 轮正式测量（`LightTimelineSampler.sample()` + `PreparedLightSnapshot.of()` + 1,024 次 `PointLightSampler.level()` 空间采样），记录中位数与最大值，同时校验正/反/重复采样确定性与零 `editRevision` 污染：

| 压力档位 | 负载（演员 / 灯光 / 片段 / 时长） | 7 轮中位数 CPU 耗时 | 7 轮最大 CPU 耗时 | 备注 |
|---|---|---|---|---|
| **BASIC** | 8 演员 / 4 灯光 / 50 片段 / 60s | **0.104 ms** | **0.170 ms** | Headless JVM CPU 基准（非游戏 FPS） |
| **LARGE** | 32 演员 / 16 灯光 / 200 片段 / 180s | **0.228 ms** | **0.328 ms** | Headless JVM CPU 基准（非游戏 FPS） |
| **EXTREME** | 64 演员 / 32 灯光 / 500 片段 / 300s | **0.125 ms** | **0.277 ms** | JIT 充分预热后测得；Headless CPU 基准 |

另外验证：
- `actorProjectDiagnosticsLogDedupIsStrictlyBoundedAndClearedOnDisconnect`：连续写入 700 条不同指纹后 `logDedupSize() <= 512`，断连后归零；
- `performanceDiagnosticsRingBufferRemainsBoundedUnderLongRunSimulation`：模拟 30 分钟 @ 60 FPS（`108,000` 帧）写入后 `sampleCount == 120` 严格有界，P99 ≥ P95。

---

## 7. 修改文件列表

| 文件 | 类型 | 修改原因 |
|---|---|---|
| `docs/reviews/PHASE_2_11_E_2_REVIEW.md` | 修改 | 登记 E.2 真机验收 30/30 通过与 `PASS / FROZEN` |
| `docs/reviews/PHASE_2_11_C_REVIEW.md` | 修改 | 依据 E.2 验收结果关闭原 6 项音频遗留并更新为 `32/32 PASS / FROZEN` |
| `src/main/java/com/director/actor/query/ActorProjectDiagnostics.java` | 修改 | 为静态日志去重表 `LOGGED` 增加 512 上限与过期淘汰（E3-P2-01） |
| `src/main/java/com/director/client/DirectorClient.java` | 修改 | 断连与切维度时清理 `ActorProjectDiagnostics.clearLogDedup()`（E3-P2-01） |
| `src/test/java/com/director/timeline/playback/Phase211E3PerformanceAndStabilityTest.java` | 新增 | 3 项 E.3 分级压力基准、日志去重有界性与 30 分钟模拟环形缓冲回归测试 |
| `docs/reviews/PHASE_2_11_E_3_REVIEW.md` | 新增 | 本审查报告 |

---

## 8. 全量测试及构建结果

执行命令：`.\gradlew.bat --no-daemon test remapJar`

- **构建结果**：`BUILD SUCCESSFUL in 2m 24s`
- **全量自动化测试**（解析 `build/test-results/test/TEST-*.xml`）：
  - 测试套件总数：**659**
  - 测试用例总数：**4,618**（较 E.2 增加 +3 项）
  - 通过：**4,614**
  - 失败：**0**
  - 错误：**0**
  - 跳过：**4**（均为既有环境依赖跳过，无新增跳过）
- **构建产物**：`build/libs/director-1.0.0.jar`（`23,568,376 bytes` / **22.48 MiB**）
- **测试覆盖状态声明**：包含本提交修改与工作区 7 个未提交并行群演文件。

---

## 9. 无法自动验证的项目与 Phase 2.11-E.3 真机压力测试清单

以下项目需在真实 Minecraft 客户端（建议开启 `PerformanceDiagnosticsDialog` 观察 FPS、P95/P99、Java Heap、`Sections` 积压与 `est.` 资源）分级实测：

### A. 分级压力测试（建议按基础 → 大型 → 极限逐级观察）
- [未确认] **基础规模**（10,000 容器方块 / 8 演员 / 4 灯光 / 50 片段 / 1080p 导出 / 连续运行 5 分钟）：静止编辑、实时播放与导出流畅，无明显帧时间恶化
- [未确认] **大型规模**（100,000 容器方块 / 32 演员 / 16 灯光 / 200 片段 / 1440p 导出 / 连续运行 15 分钟）：建造/拆除无波浪二次刷新、交接无闪烁、快速拖动后可正确收敛
- [未确认] **极限规模**（最高至 1,000,000 方块 / 64 演员 / 32 灯光 / 500 片段 / 4K 导出，按实际硬件如实记录负载）：无崩溃、无异步任务无限积压、成片无缺块

### B. 30 分钟长时间稳定性与资源回收
- [未确认] 连续 30 分钟混合操作（静止编辑、播放、暂停、快速拖动、反向跳转、属性修改、Undo/Redo、自动/手动保存、工程切换、导出与取消、开关 Director）无崩溃与卡死
- [未确认] 相同静止与播放场景下，FPS 与 P95/P99 帧时间无持续单调恶化
- [未确认] Java Heap 随 GC 正常波动，无持续无界单调攀升
- [未确认] 连续开关 Director 10 次、交替 1080p/4K 导出与多次开关景深后，驱动显存与 Director 自有 GPU 资源无持续泄漏
- [未确认] 1,000 片段级工程触发自动保存时无严重不可接受的主线程冻结

---

## 10. 尚未关闭的性能风险与阶段收口结论

- **尚未关闭项（待真机实测）**：百万方块真实世界容器压力、64 演员实际渲染压力、4K + BSL 光影导出及驱动级显存长期趋势、30 分钟以上连续编辑、10 分钟以上循环播放、1,000 片段同步自动保存体感、超大时间线水平裁剪扫描性能，以及 Java Heap / GPU 资源 / 异步队列长期变化。
- **阶段收口**：**用户粗略真机验收基本通过，阶段状态更新为 CONDITIONAL PASS / FROZEN，已进入 Phase 2.11-E.4（兼容性、独立构建、安装环境与发布准备专项审查）**。
