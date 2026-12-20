# Director — Phase 2.6.5.3-B.2-H 专项审查报告
## 完整播放链路与渲染性能专项审查及优化

- **实际审查基线 Commit**：`92438d4836b8401c6ce48c9a6ca5094f5bfe76c1`（相对任务书参考基线 `18e29b03e602e4eb9fbb02c82d8eab723604d317` 包含用户确认的关闭/重开播放头持久化提交）
- **构建命令**：`.\gradlew.bat test build --rerun-tasks`
- **构建结果**：`BUILD SUCCESSFUL in 53s`（2,752 项测试完成，2,749 通过，0 失败，0 错误，3 跳过；新增 4 项 B.2-H 专项测试）

---

## 任务项结论总览

| 任务编号 | 任务名称 | 状态 | 结论说明 |
| :--- | :--- | :--- | :--- |
| DIR-058-01 | 冷启动与序列重建 | **PASS / DEFERRED (异步化)** | 确认 `getOrGenerateSequenceEntries()` 已将空间排序 `ordered` 与时间调度 `PerBlockSchedule.create()` 分离，片段时长变更不重跑空间排序；100k 单容器冷启动 83.45ms、双容器 200k 125.49ms。后台异步预计算按“先证据后实施”原则暂缓，避免在无真实编辑卡顿反馈前引入异步快照复杂度。 |
| DIR-058-02 | Sodium 与 Section 交接诊断 | **FIXED** | 保留最少 4 帧且至少 250ms 宽限期机制；在 `WholeContainerRenderSections` 新增节流诊断 `Diagnostics`（`totalRequests`、`sodiumGraceRefreshes`、`sodiumGraceExpirations`、`maxPendingObserved`、`maxSodiumGraceHoldMs`）并接入 `WorldRendererMixin` 5 秒节流日志。 |
| DIR-058-03 | 缓存预算 | **FIXED** | 保持生产默认预算（1,000,000 序列条目 / 200 片段 / 100 容器），明确“单活跃超大容器超预算时保留避免每帧重建抖动”策略，并在 `CacheDiagnostics` 新增 `overBudgetActiveClips` 诊断计数与包级测试预算入口。 |
| DIR-058-04 | 真实淘汰回归测试 | **FIXED** | 新增 `PlaybackRenderPerformanceTest.realLruEvictionReleasesAssociatedCachesAndRebuildsIdentically()`，使用测试预算 250 条触发**真实 LRU 淘汰**（不调用 `clearAllCachesForSessionReset()`），验证 LRU 顺序、关联 `SettledScanWatermark` 释放、`RANDOM` 序列重建完全一致，以及单活跃超预算容器保留不抖动。 |
| DIR-058-05 | 真实帧事务回滚 | **FIXED** | 在 `TimelineClipBlockController.update()` 生产 apply 路径新增可控测试故障注入点 `postApplyFaultInjectorForTesting`，实测在水位线推进 + 视觉状态写入后抛异常时：水位线与 COW `ContainerCheckpoint` 同时精确回滚、健康兄弟容器正常提交、下一帧恢复成功、且 `EXPORT` 异常不污染预览态。 |
| DIR-058-06 | 连续播放性能基准 | **FIXED** | 新增 `continuousPlaybackAndMultiScaleBenchmarkSuite()`，按明确预热 + 最近秩分位数公式（`ceil(p * N) - 1`）输出 `100` ~ `100,000` 及双容器 `200,000` 规模下连续时间推进播放与随机/反向跳转的 `P50 / P95 / P99 / Max`，严格区分采样层与事务检查点层口径。 |
| DIR-058-07 | 控制器与渲染固定开销 | **FIXED** | 定位并彻底消除稳态 `13ms` 固定开销根因：`BlockVisualStateManager.ContainerCheckpoint` 每帧急切拷贝 `positionsByOwner` 全量 10 万条 `PositionKey` 并执行 30 万次 HashMap 查找；重构为 **O(mutated + activeRenderEntries) Copy-on-Write Undo Log**，10 万方块稳态检查点耗时从实机 ~13ms 降至 **P50=0.010ms / P95=0.019ms**。 |

---

## 1. 定位到的真实瓶颈与源码位置

### 瓶颈 1：稳态每帧 `13ms` 固定开销（DIR-058-07 — 核心修复）
- **源码位置**：`src/main/java/com/director/core/container/visibility/BlockVisualStateManager.java`（`ContainerCheckpoint`、`setBlockState`、`removeVisual`、`setAnimatedBlockState`、`rollback`）
- **调用链**：
  `PlaybackOrchestrator.driveSubsystems()` → `TimelineClipBlockController.update()` → `BlockVisualStateManager.beginContainerUpdate(containerId)` → `new ContainerCheckpoint(owner)`
- **优化前逻辑**：
  - 每帧对每个参与更新的容器，`new ContainerCheckpoint(owner)` 都会执行：
    - `new HashSet<>(positionsByOwner.get(owner))`（100,000 条）
    - 遍历全部 100,000 个 `PositionKey`，对 `visualByLevel`、`animationBaseByLevel`、`renderByLevel` 各查一次并写入 100,000 条 `visuals` Map。
  - 随后在 `commitContainerUpdate(owner)` 中立即丢弃全部对象，导致即使 `sequenceVisits=2, settledChecks=0, settledSkipped=100000`，`step3_apply+entries` 仍固定消耗 **12.8–14.5ms/帧**，并在 60 FPS 下制造约 **720 MB/s** 临时对象垃圾。
- **优化后逻辑（Copy-on-Write Undo Log）**：
  - `new ContainerCheckpoint(owner)` 仅急切快照体量极小的 `renderPositionsByOwner`（当前活跃虚拟块，通常 0–200 条）与 `animationBaseByLevel` 中归属该容器的条目，**不再遍历 10 万级的 `positionsByOwner`**。
  - 对 `visualByLevel` 的写操作（`setBlockState`、`removeVisual`、`setAnimatedBlockState`）在首次修改某 `PositionKey` 前通过 `recordVisualBeforeMutation()` 惰性记录修改前基线值（`visualBefore.putIfAbsent`）。
  - `commitContainerUpdate(owner)` 保持 O(1)；`rollback(checkpoint)` 精确还原 `visualBefore`、`savedEntries/renderTouched` 与 `savedBases/baseTouched`，回滚语义 100% 等价。

### 瓶颈 2：Sodium 宽限期缺少可观测性（DIR-058-02）
- **源码位置**：`src/main/java/com/director/core/animation/WholeContainerRenderSections.java`、`src/main/java/com/director/mixin/WorldRendererMixin.java`
- **优化前**：仅输出 `rebuilt / pending / maxBatchMs`，无法判断同 Section 连续请求是否持续刷新宽限期或实际最长保持时长。
- **优化后**：新增 `Diagnostics`（`totalRequests`、`sodiumGraceRefreshes`、`sodiumGraceExpirations`、`maxPendingObserved`、`maxSodiumGraceHoldMs`），每 5 秒节流输出到 `[Perf][ContainerSections]`。

### 瓶颈 3：单活跃超预算容器与测试覆盖缺口（DIR-058-03 / 04 / 05）
- **源码位置**：`src/main/java/com/director/timeline/playback/block/TimelineClipBlockController.java`
- **优化前**：1) `CacheDiagnostics` 未显式统计单活跃超预算容器数量；2) 缓存淘汰与事务回滚缺少可配置预算与生产 apply 后故障注入点。
- **优化后**：1) 新增 `overBudgetActiveClips` 统计；2) 新增仅包级可见的 `setCacheBudgetForTesting()` 与 `postApplyFaultInjectorForTesting`（生产默认行为零变更）。

---

## 2. 性能测试原始数据（DIR-058-06 / DIR-058-07）

### 2.1 统计口径
- **分位数算法**：排序后最近秩法（Nearest-Rank），`index = clamp(ceil(p * N) - 1, 0, N - 1)`。
- **测量分层**：严格区分 **视觉事务检查点层（`BlockVisualStateManager`）** 与 **采样层（`TimelineClipBlockController.sampleClipFrame`）**；两者均**不包含** Minecraft 服务端方块写入、客户端区块网格重建及 GPU 上传耗时。

### 2.2 100,000 方块稳态事务检查点层（优化前后对比）
| 场景 | 优化前（实机日志 `step3_apply+entries`，100k 稳定态） | 优化后（`PlaybackRenderPerformanceTest` 50 帧稳态，10 帧预热） |
| :--- | :--- | :--- |
| 100,000 归属方块，每帧 2 块动画更新 + 提交 | 约 `12.89 ~ 14.96 ms`（全量复制 100k HashSet/HashMap） | **`P50 = 0.010 ms` / `P95 = 0.019 ms` / `P99 = 0.021 ms` / `Max = 0.021 ms`** |

### 2.3 连续播放与随机/反向跳转采样层基准（60 帧连续推进 + 30 次随机/反向跳转，10 帧预热）
| 容器规模（方块数） | 冷启动 `cold` | 连续播放 `P50` | 连续播放 `P95` | 连续播放 `P99` | 连续播放 `Max` | 随机/反向跳转 `P50` | 随机/反向跳转 `P95` | 随机/反向跳转 `Max` |
| ---: | ---: | ---: | ---: | ---: | ---: | ---: | ---: | ---: |
| 100 | 10.26 ms | 0.025 ms | 0.061 ms | 0.132 ms | 0.132 ms | 0.017 ms | 0.030 ms | 0.035 ms |
| 1,000 | 3.64 ms | 0.011 ms | 0.030 ms | 0.104 ms | 0.104 ms | 0.007 ms | 0.016 ms | 0.030 ms |
| 10,000 | 12.29 ms | 0.004 ms | 0.009 ms | 0.015 ms | 0.015 ms | 0.005 ms | 0.011 ms | 0.017 ms |
| 50,000 | 58.41 ms | 0.005 ms | 0.005 ms | 0.013 ms | 0.013 ms | 0.005 ms | 0.014 ms | 0.035 ms |
| 100,000 | 83.45 ms | 0.003 ms | 0.004 ms | 0.009 ms | 0.009 ms | 0.003 ms | 0.019 ms | 0.022 ms |
| **双容器 200,000**（建造 + 拆除） | **125.49 ms** | **0.013 ms** | **0.064 ms** | **0.098 ms** | **0.098 ms** | — | — | — |

---

## 3. 实际修改文件清单

| 文件路径 | 变更说明 |
| :--- | :--- |
| `src/main/java/com/director/core/container/visibility/BlockVisualStateManager.java` | 将 `ContainerCheckpoint` 从 O(N) 急切复制重构为 O(mutated + activeRenderEntries) Copy-on-Write Undo Log，消除 10 万方块稳态每帧 ~13ms 固定开销与 GC 压力。 |
| `src/main/java/com/director/core/animation/WholeContainerRenderSections.java` | 新增 `Diagnostics` 统计（请求数、Sodium 宽限刷新次数、过期次数、峰值 pending 与最长保持时间）。 |
| `src/main/java/com/director/mixin/WorldRendererMixin.java` | 将 `WholeContainerRenderSections.Diagnostics` 接入 5 秒节流 `[Perf][ContainerSections]` 日志。 |
| `src/main/java/com/director/timeline/playback/block/TimelineClipBlockController.java` | 新增 `overBudgetActiveClips` 诊断计数，以及包级测试预算与 post-apply 故障注入入口（不改变生产默认逻辑）。 |
| `src/test/java/com/director/timeline/playback/block/PlaybackRenderPerformanceTest.java` | 新增 B.2-H 专项测试（真实 LRU 淘汰、水位线+视觉状态故障回滚、10 万方块 COW 检查点基准、100~200k 连续播放分位数基准）。 |

---

## 4. 自动化测试结果

- 命令：`.\gradlew.bat test build --rerun-tasks`
- 结果：**`BUILD SUCCESSFUL in 53s`**
- 统计：**2,752** 项测试，**2,749** 通过，**0** 失败，**0** 错误，**3** 跳过。

---

## 5. 尚未验证的真实世界与 GPU 行为

- **真机实测 `step3_apply+entries` 降幅**：单元测试已验证 100k `BlockVisualStateManager` COW 检查点降至 `0.010ms`，需在真机 10 万方块工程中确认 `[Perf][TimelineClipBlockController]` 的 `step3_apply+entries` 是否从 `~13ms` 显著下降至 `< 2ms`。
- **Sodium + Iris + BSL 下的 `BlockAnimations` GPU 峰值（195–235ms）与偶发交接闪烁（`COMPAT-01..04`）**：需依赖真机日志中新增的 `sodiumRefreshes / maxHoldMs` 指标观测，并在后续光影兼容专项中统一处理。
- **冷启动异步预计算**：当前未引入后台线程序列预计算，若真机打开 20 万方块工程首次点击播放仍感明显卡顿，再单独评估基于不可变快照的后台预热。

---

## 6. 下一轮真机验收步骤

1. 打开 10 万+ 方块工程，正常播放进入稳态后观察 `[Perf][TimelineClipBlockController]`：确认 `step3_apply+entries` 已从之前的 `13–15ms` 明显下降，且无新异常日志。
2. 观察 `[Perf][ContainerSections]` 新增字段 `maxPending / req / sodiumRefreshes / sodiumExpired / maxHoldMs`，确认播放结束后 `pending` 归零、无长期积压。
3. 执行建造、拆除、暂停、快速前后拖动、循环播放与关闭重开 Director（确认播放头位置保持不变），确认无波浪闪烁、无拆除残留、无右键框选异常。

---

**阶段状态**：Phase 2.6.5.3-B.2-H 已完成审查、核心固定开销优化、补齐真实淘汰/回滚/连续播放基准测试与全量构建验证；**已停止扩大修改范围，等待外部审查与用户真机验收**。
