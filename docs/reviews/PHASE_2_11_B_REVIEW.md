# Phase 2.11-B — 大型工程性能与长时间稳定性专项审查报告

> **阶段状态**：**基本通过 / 条件性冻结（用户已进行粗略真机验收，反馈基本通过，允许进入 Phase 2.11-C；下方 30 项压力清单保留待后续补充观察，未标记为逐项通过）**
> **工作原则**：Audit First、Measure First、Fix Only Confirmed Issues（不新增无关创作功能、不降低成片画质、不以 `System.gc()` 或固定 `sleep` 掩盖问题、不将无头测试冒充真实 GPU 性能数据）
> **前置冻结基线**：Phase 2.11-A（27/27 真机验收通过，已正式关闭并冻结）

---

## 1. 审查基准 Commit SHA

- **开发前实际 HEAD**：`33aeec94635cc2bb1617c8ab3c8633bc6fdc4068`（`Phase 2.11-A: cross-module timeline consistency audit, regression tests, and review report`）
- **保留策略**：完整保留已有全部性能优化（G.1/G.2/G.3/G.3.1/G.4）及并行推进的演员动画资产改动，不回退、不改动无关模块。

---

## 2. 已冻结模块及保留策略

- **保持冻结且零逻辑改动**：容器建造与拆除核心管线、方块粒子预算与 `EffectRuntimeGate`（G.1）、演员运行时与骨骼/关系/道具系统（2.8 + G.2）、灯光运行时与 `PreparedLightSnapshot`（2.10 + G.2）、摄像机路径与光学景深/Iris 兼容管线（2.9 + G.3 + G.3.1 + G.4）、跨模块时间线调度顺序（2.11-A）、工程持久化与 Undo/Redo 架构。
- **本轮仅增量增强**：复用既有默认关闭的 `DirectorPerformanceDiagnostics` 与 `PerformanceDiagnosticsDialog` 补充工程规模（轨道/片段数）及容器区块异步任务积压/丢弃诊断，并新增三档规模自动化压力与生命周期回归测试。

---

## 3. 大型工程主要性能热点

1. **大型容器建造/拆除（A）**：多容器同时动画时涉及方块可见集更新与 Sodium/Vanilla 区块网格重建；已通过 `WholeContainerRenderSections`（每帧预览限流 16 区块、导出限流 32 区块、同区块脏请求合并 `sodiumDirtyCoalescedTotal`）与 `TimelineClipBlockController.needsClipBlockUpdate(model)`（暂停稳定态跳过更新）控制热路径开销。
2. **多演员与多绑定灯光（B / C）**：32–64 演员 + 32–64 灯光并发时，热点在于演员归属解析与多灯绑定同一演员时的重复姿态采样；G.2 已落地 O(1) 演员归属缓存、`PreparedLightSnapshot` 不可变预计算快照与同 Pass 姿态复用。
3. **密集时间线 UI（D）**：500–1,000 片段下，热点在于每帧遍历与 ImGui 绘制；`TimelineClipRenderer` 已通过 `math.getVisibleTimeRange()`（`visibleStart` / `visibleEnd`）与画布水平区间 `contentX..contentX+contentW` 对不可见片段与关键帧进行裁剪。
4. **高分辨率景深与视频导出（C / E）**：4K 景深单张 RGBA8 颜色副本理论容量约 `31.64 MiB`，已通过按需分配、3 秒空闲释放、Iris 借用深度零副本及 `OffscreenVideoRenderer` 目标复用/结束释放避免每帧分配。

---

## 4. 各模块计算复杂度分析

| 模块 | 核心热路径 | 当前时间复杂度 | 空间 / 缓存边界 |
|---|---|---|---|
| `WholeContainerRenderSections` | 区块脏队列与代数就绪追踪 | O(1) 每区块登记/合并；O(K) 每帧限流排水（K≤16/32） | `MAX_TRACKED_GENERATIONS = 8192`，`MAX_INFLIGHT_TASKS_PER_SECTION = 8` |
| `BlockParticleBudget` + `EffectRuntimeGate` | 方块连续/ONE_SHOT 粒子预算 | 预算耗尽后 O(1) 快速退出（G.1） | 50ms 模拟窗口固定上限 2,048 粒子 |
| `ActorRuntimeController` | 多演员更新与外部姿态查询 | 帧内 O(1) 归属缓存（G.2） | 随活跃轨道数线性增长，世界/工程重置时清理 |
| `LightTimelineSampler` + `PreparedLightSnapshot` | 活跃灯光采样与空间光照查询 | 活跃灯数 O(L) + AABB 快速剔除 + 预计算聚光参数 | 不可变快照复用，静止态不重建 |
| `VoxelRenderer` | 体素图形每帧渲染 | O(可见片段 × 暴露面)，按 `visibleTime` 与视锥裁剪 | 帧内局部模型缓存，无跨帧残留 |
| `TimelineClipRenderer` | 密集时间线绘制 | O(N) 线性扫描 + 水平时间/像素裁剪（仅绘制视口内片段/关键帧） | 无常驻缓存增长 |
| `TimelineCommandHistory` | Undo / Redo 历史管理 | O(1) 压栈/裁剪 | 严格有界：`maxHistorySize = 100`，工程切换自动清空 |

---

## 5. 异步任务生命周期及积压风险

- **工程/世界归属与过期丢弃**：`WholeContainerRenderSections` 使用单调递增的 `sessionEpoch` 与每区块 `requestedGen / submittedGen / readyGen` 代数；旧时间点或旧工程的异步网格结果在到达时因代数/纪元不匹配被直接丢弃（计入 `staleResultsDiscarded`），不会覆盖最新状态。
- **防任务堆积**：同一区块在单帧内多次标脏会被合并（`sodiumDirtyCoalescedTotal`），且每区块并发在途任务上限 `MAX_INFLIGHT_TASKS_PER_SECTION = 8`。
- **导出收敛与取消**：`VideoRenderPipeline.awaitScene(...)` 门控 `WholeContainerRenderSections.pendingCount(world)`、`PointLightRuntime.awaitTerrain()`、`SeasonWorldEffects.awaitTerrain()` 及 `ExportCameraChunkStreamer`，并由 `ExportCaptureWait.await(...)` 轮询 `VideoExportManager::checkCanceled` 与超时上限，确保取消或异常时立即退出并释放离屏目标。

---

## 6. 内存及 GPU 资源生命周期表

| 资源类型 | 分类 | 创建时机 | 释放 / 清理时机 | 边界 / 所有权说明 |
|---|---|---|---|---|
| 容器方块与可见集缓存 (`TimelineClipBlockController`) | 有界缓存 | 播放/导出采样容器片段 | 删除容器、导出结束、会话/工程重置 (`clearAllCachesForSessionReset`) | 导出使用独立 `lastExportVisibleBlocks`，不污染预览 |
| 容器区块异步任务 (`WholeContainerRenderSections`) | 有界任务追踪 | 容器可见性变更 | 区块上传确认、世界/工程切换递进 `sessionEpoch` | `MAX_TRACKED_GENERATIONS = 8192` |
| 演员模型/皮肤/姿态缓存 (`ActorRuntimeController`) | 合理长期缓存 + 每帧缓存 | 演员加载与帧更新 | `previews.pruneDiscarded()`、`clearWorldPreviews()`、工程/世界切换 | 帧内查找表在 `finally` 中清空 |
| 灯光运行时快照 (`PointLightRuntime` / `PreparedLightSnapshot`) | 合理缓存 | 灯光参数/绑定变化 | 灯光删除、静音、工程切换 | 静止态复用不可变快照 |
| 体素渲染缓冲与模型缓存 (`VoxelRenderer`) | 单例 `BufferAllocator` + 帧内局部缓存 | 首次渲染体素 | 帧内 `Map<VoxelSurface, Model>` 随帧回收 | 固定大小 `BufferAllocator(786432)` |
| 景深 GPU 资源 (`CameraDepthOfField`) | Director 自有 GPU 资源 | 景深激活按需创建 | 禁用 3s 空闲、Iris 回退、切换光影/工程/世界、关闭 Director、导出结束/取消 | 仅自有 `colorCopy` + 16B `lensBuffer`；深度视图只读借用绝不释放；`lifecycleEpoch` 防异步误删 |
| 视频导出离屏目标 (`OffscreenVideoRenderer`) | Director 自有 GPU 资源 | 离屏/高分辨率导出启动 | 导出完成/取消/异常在 `VideoRenderPipeline.releaseRenderTargets()` 中释放 | `try/finally` 确保与 DoF 互不掩盖释放 |
| 音频缓冲区与编码器 (`TimelineAudioExporter` / `FFmpegVideoEncoder`) | 导出期临时资源 | 导出任务启动 | 导出完成/取消/异常 `finally` 关闭进程与临时文件 | 取消时主动终止 FFmpeg 进程 |
| Undo / Redo 历史 (`TimelineCommandHistory`) | 有界历史栈 | 编辑命令执行 | 超过 `maxHistorySize = 100` 裁剪；`timeline_reset` / `project_restored` / 切工程清空 | 严格有界，拒绝跨工程命令 |
| 诊断环形缓冲 (`DirectorPerformanceDiagnostics`) | 有界原始数组 | 默认关闭；开启后固定复用 | 关闭/重置时清空计数 | 固定 120 帧 `long[]`，零每帧对象分配 |

> **内存说明**：JVM 堆内存（Java Heap）在 GC 后可能不会立即归还操作系统；GPU 显存由驱动按延迟策略回收。诊断面板严格区分 Java Heap 与 Director 自有理论纹理容量（`est.`），不伪造真实驱动显存。

---

## 7. 已确认缺陷与潜在风险的区分

- **已确认 P0 缺陷**：**0 项**。
- **已确认 P1 缺陷**：**0 项**。
- **已确认 P2 缺口（已补齐）**：
  1. 现有 `PerformanceDiagnosticsDialog` 缺少当前工程轨道/片段总数以及 `WholeContainerRenderSections` 待处理区块、积压峰值与过期丢弃数展示 → **已复用现有面板补齐**（关闭态零开销）。
  2. 缺少覆盖普通（100 片段）/大型（500 片段）/极限（1,000 片段）三档规模及 250 步 Undo 裁剪、10 轮工程切换、5 轮 4K 导出生命周期循环的自动化回归测试 → **已补齐**。
- **P3 架构观察项（非已确认缺陷，不主动重构）**：
  1. `AutoSaveManager.flushNow()` 在到达自动保存间隔时于渲染线程同步执行 `model.save()`；正常工程耗时极短，但 1,000 片段极限工程在机械硬盘上可能出现偶发自动保存卡顿，建议在真机 B 组清单中实测观察。
  2. `TimelineClipRenderer` 对片段执行 O(N) 水平视口裁剪扫描；1,000 片段下 Java 侧仅做简单浮点比较，若未来工程超过数千片段再考虑按时间排序二分裁剪。

---

## 8. 实际修改文件及原因

| 文件 | 类型 | 修改原因 |
|---|---|---|
| `src/main/java/com/director/client/debug/DirectorPerformanceDiagnostics.java` | 修改 | 在 `Snapshot` 中新增按需读取的 `trackCount`、`clipCount`、`containerPendingSections`、`containerMaxPendingSections`、`containerStaleDiscarded`（关闭诊断时零开销） |
| `src/main/java/com/director/ui/dialogs/PerformanceDiagnosticsDialog.java` | 修改 | 复用既有诊断窗口展示轨道/片段总数及区块异步待处理/峰值/过期丢弃计数，不新增面板 |
| `src/test/java/com/director/timeline/playback/Phase211BLargeProjectStressAndLifecycleTest.java` | 新增 | 覆盖普通/大型/极限三档规模压力、Undo 有界裁剪、反复工程切换、对象删除释放、4K 导出循环及诊断有界性 |
| `docs/reviews/PHASE_2_11_A_REVIEW.md` | 修改 | 更新 Phase 2.11-A 真机验收状态为 **27/27 通过，正式关闭该阶段**（未改动历史构建数据） |
| `docs/reviews/PHASE_2_11_B_REVIEW.md` | 新增 | 本审查报告 |

---

## 9. 修改前后可获得的性能证据

- 本轮未修改冻结模块的热路径算法（既有 G.1 方块粒子热路径 -93.8% 与 G.2 灯光空间采样 -77.9% 成果均完整保留）。
- 无头三档规模压力测试（`Phase211BLargeProjectStressAndLifecycleTest`，含 `NORMAL` 100 片段、`LARGE` 500 片段、`EXTREME` 1,000 片段，每档执行 25 采样点正向 + 25 点反向 + 100 次随机跳转 + `PreparedLightSnapshot` 构建 + `WholeContainerCameraShake` 采样 + 250 次 Undo 压栈 + 10 次工程切换 + 5 次 4K 导出生命周期）总计 **7 项测试在 7 秒内全部通过**，且 `editRevision` 全程零变化、Undo 栈严格保持 `<= 100`、诊断缓冲严格保持 `<= 120`。
- 真实 GPU 帧率、驱动级显存曲线与 30 分钟长时间编辑稳定性须由第 14 节真机压力测试获取，不在本报告中虚构。

---

## 10. 新增诊断工具及使用方式

- **复用现有窗口**：`PerformanceDiagnosticsDialog`（默认关闭，仅在用户主动打开性能诊断面板时启用，0.25 秒低频聚合刷新，关闭窗口立即停用）。
- **新增指标行**：
  - `Java Heap: X / Y MiB | Timeline: T tracks / C clips`
  - `Sections: pending=P (peak=M) | staleDropped=D`
- 仍保持 `GPU: N/A` 与 `~X.X MiB est.` 诚实标注，不逐帧刷日志，不引入阻塞式 GPU 同步。

---

## 11. 新增自动化测试

- `src/test/java/com/director/timeline/playback/Phase211BLargeProjectStressAndLifecycleTest.java`（**7 / 7 通过**）：
  1. `NORMAL`（3 容器 / 8 演员 / 8 灯光 / 100 片段 / 60s）正/反/100 次随机跳转确定性与零污染。
  2. `LARGE`（10 容器 / 32 演员 / 32 灯光 / 500 片段 / 300s）正/反/100 次随机跳转确定性与零污染。
  3. `EXTREME`（20 容器 / 64 演员 / 64 灯光 / 1,000 片段 / 900s）正/反/100 次随机跳转确定性与零污染。
  4. 250 次编辑下 Undo 历史严格有界（`<= 100`）且工程切换自动清空。
  5. 10 轮大型工程 A↔B 反复切换及批量删除灯光后的引用清理。
  6. 5 轮 4K 导出生命周期循环（含 `BlockParticleBudget`、`CameraDepthOfFieldLifecycle`、`IrisDepthOfFieldCompat`、`PlaybackOrchestrator`）零残留。
  7. `DirectorPerformanceDiagnostics` 默认关闭零开销、开启后 120 帧有界环形缓冲及 `WholeContainerRenderSections` 诊断计数安全读取。

---

## 12. 全量测试及构建结果

执行命令：`.\gradlew.bat --no-daemon test remapJar`

- **构建结果**：`BUILD SUCCESSFUL in 2m 33s`
- **全量自动化测试**（解析 `build/test-results/test/TEST-*.xml`）：
  - 测试套件总数：**644**
  - 测试用例总数：**4,488**
  - 通过：**4,484**
  - 失败：**0**
  - 错误：**0**
  - 跳过：**4**（均为既有环境依赖跳过，无新增跳过）
- **新增 2.11-B 专项测试**：`Phase211BLargeProjectStressAndLifecycleTest` **7 / 7 通过**
- **构建产物**：`build/libs/director-1.0.0.jar`（`23,259,373 bytes` / **22.18 MiB**）

---

## 13. 无法通过自动化验证的项目

1. 真实 GPU 帧率、4K + BSL 光影导出耗时及驱动级显存长期占用趋势。
2. 30 分钟以上连续编辑、10 分钟以上循环播放的长时间客户端稳定性。
3. 大型真实世界容器（30 万–100 万方块）在 Sodium + Iris 下的实际区块重建吞吐与视觉交接表现。
4. 1,000 片段工程触发真实磁盘自动保存（`AutoSaveManager.flushNow`）时的主观交互流畅度。

---

## 14. 真机压力测试方案（Phase 2.11-B 真机验收清单）

建议使用大型综合工程（约 10 个容器、32 个演员、32 盏灯光、500 片段，时长 3–5 分钟），开启性能诊断面板观察 `Sections` 积压与 `Java Heap` 趋势，逐项完成以下 30 项验收：

### A. 大型工程播放
- [未确认通过] 多个大型容器同时建造及拆除
- [未确认通过] 32个左右演员同时移动及执行动作
- [未确认通过] 多灯光与演员绑定运行正常
- [未确认通过] 体素图形与其他动画同时显示正常
- [未确认通过] 光影与景深开启后画面无异常
- [未确认通过] 大型工程完整播放无明显持续性性能下降

### B. 密集时间线编辑
- [未确认通过] 大量片段下横向缩放正常
- [未确认通过] 横向及纵向滚动流畅
- [未确认通过] 快速拖动时间线后场景能够正确收敛
- [未确认通过] 连续正反向跳转无异常残留
- [未确认通过] 多选及批量编辑无明显异常阻塞
- [未确认通过] Undo/Redo及自动保存正常

### C. 长时间稳定性
- [未确认通过] 连续编辑30分钟以上无崩溃
- [未确认通过] 循环播放10分钟以上状态正常
- [未确认通过] 暂停较长时间后恢复播放正常
- [未确认通过] 相同场景运行性能未持续明显下降
- [未确认通过] 未出现持续增加的异步任务积压
- [未确认通过] 未出现明显的内存或显存耗尽问题

### D. 资源生命周期
- [未确认通过] 连续打开关闭Director 10次正常
- [未确认通过] 大型工程A与B反复切换正常
- [未确认通过] 删除大型容器后无残留
- [未确认通过] 删除大量演员及灯光后无残留
- [未确认通过] 退出并重新进入存档正常
- [未确认通过] 切换工程后旧工程任务不再影响当前场景

### E. 高负载视频导出
- [未确认通过] 大型工程1080p导出正常
- [未确认通过] 大型工程4K导出正常
- [未确认通过] Sodium + Iris + BSL环境导出正常
- [未确认通过] 连续导出3次无明显性能恶化
- [未确认通过] 取消导出后重新导出正常
- [未确认通过] 导出完成后继续编辑及播放正常

---

## 15. 是否建议进入 Phase 2.11-C

- **结论**：**用户已进行粗略真机验收，反馈基本通过，允许条件性冻结 Phase 2.11-B 并进入 Phase 2.11-C（视频导出系统最终审查）**；极限规模（64 演员 / 100 万方块）、30 分钟以上连续编辑稳定性、真实 GPU 耗时及驱动显存长期趋势继续保留为后续实际创作中的观察项。
- **依据**：代码审查确认异步区块任务、粒子预算、Undo 历史、景深/离屏 GPU 资源与诊断环形缓冲均具备严格边界与清理路径，全量 4,484 项自动化测试与 `remapJar` 构建全部通过；真实 GPU、显存与 30 分钟长时运行表现待真机实测确认。
