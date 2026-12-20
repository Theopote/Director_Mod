# Director — Phase 2.6.5.3-B.2-F 专项审查报告
## 暂停、跳转、倒放与重复播放专项

- **实际基线 Commit**：`d14bd61b02b9a32ab22772ce357818861f434d8b`
- **构建命令**：`.\gradlew.bat test build --rerun-tasks`
- **构建结果**：`BUILD SUCCESSFUL in 1m 21s`（2,742 项测试完成，2,739 通过，0 失败，0 错误，3 跳过；新增 6 项 B.2-F 专项测试）

---

## 任务项结论总览

| 任务编号 | 任务名称 | 状态 | 结论说明 |
| :--- | :--- | :--- | :--- |
| DIR-056-01 | 时间轴控制调用链审查 | **PASS** | 已完整审查播放、暂停、恢复、跳转、反向拖动、停止、循环及导出 8 条生产调用链；确认 `PlaybackOrchestrator` 为预览唯一时钟驱动者，导出由 `TimelinePlaybackSampler` 隔离驱动，无双时钟冲突。 |
| DIR-056-02 | 暂停与恢复播放 | **FIXED** | 修复 `TimelineClipBlockController.update()` 暂停早退条件未与 `needsClipBlockUpdate()` 保持同步的缺陷：补齐 `!hasPendingHandoffSections()` 与 `!cameraOcclusionSignatureChanged()`，确保暂停期间后台 Section 交接与摄像机透视淡化刷新不被早退拦截。 |
| DIR-056-03 | 直接跳转与反向拖动 | **PASS** | 验证正向播放、直接跳转、反向拖动与导出采样在相同时间点 $T$ 对建造、拆除、随机序列（`FlowType.RANDOM`）与整体动画（`WholeContainerAnimation`）产生完全一致的可见集合与变换结果，不依赖历史播放帧。 |
| DIR-056-04 | 异步任务过期与目标版本管理 | **FIXED** | 1) 修复 `TimelineClipBlockController` 在 `invalidateContainerCache()` / `onContainerRemoved()` 中未清理 `settledScanWatermarkByContainer` 的状态残留；2) 修复 `WholeContainerRenderSections.pendingCount()` 在 Sodium 环境下忽略 `sodiumGraceUntilFrame` 的问题；3) 验证 `TimelineVisibilityWork` / `ContainerVisibilityService` 的 latest-wins 目标替换与删除/切世界保护已完备。 |
| DIR-056-05 | 停止、重复播放与循环播放 | **PASS** | 核实 `PlaybackCommandsImpl.stop()` / `seek()` / 循环回绕（`loopStart=true`）可完整重置时间、事件游标与容器状态，无旧 `RenderEntry`、旧抑制标记或旧透明度残留，随机序列多次重复播放完全可复现。 |
| DIR-056-06 | 粒子与音效事件触发语义 | **PASS** | 核实 `WholeContainerEffectCursor` 与 `perBlockEffectSampleTime` 将一次性事件与持续几何状态清晰分离：暂停期不重复触发，拖动/大跨度跳转不爆发历史事件风暴，循环回绕与重播正确重新武装触发资格。 |
| DIR-056-07 | 预览与导出时间采样回归 | **FIXED** | 导出路径 `TimelinePlaybackSampler` + `VideoRenderPipeline` 与预览共享同一核心采样器；修复 `WholeContainerRenderSections.pendingCount()` 在 Sodium 下的返回值，使导出就绪屏障同样尊重 Sodium 3 帧上传宽限窗口（已知 Sodium 底层限制如实记录）。 |
| DIR-056-08 | 性能与资源保护 | **PASS** | 完成 100 / 1,000 / 10,000 / 50,000 / 100,000 单容器与 2×50,000 双容器并发/反向跳转基准测试，100k 规模单次步进 0.08ms、三次 A→B→A 往返跳转总计 0.26ms，双 50k 反向跳转 0.80ms。 |

---

## 1. 生产调用链审查结果（DIR-056-01）

### 1.1 正常播放 / 循环播放
```
ClientTick → DirectorLifecycle → UIPlaybackBridge.tick()
  → PlaybackOrchestrator.tick(deltaSeconds)
    ├─ advanceTime()（仅当 model.isPlaying() == true；到达区间终点时根据 loopMode 回绕并标记 loopStart=true）
    └─ driveSubsystems(time, isPlaying=true, actorEvents)
         ├─ TimelineCameraController / TimelineSeasonController / TimelineWeatherController
         ├─ TimelineAudioController / ActorPlaybackEngine / VoxelPlaybackEngine
         └─ TimelineClipBlockController.update(world, time, isPlaying=true)
              ├─ sampleClipFrame()（基于当前时间 T 无状态计算几何与可见性）
              ├─ ContainerVisibilityService.showContainerBlocksForTimeline()（服务端 latest-wins 差集同步）
              └─ BlockVisualStateManager + WholeContainerRenderSections（渲染抑制与网格交接）
```

### 1.2 暂停 / 恢复
```
暂停：PlaybackCommandsImpl.pause() → model.setPlaying(false)
  └─ PlaybackOrchestrator.tick()
       ├─ 不调用 advanceTime()，冻结时间轴时钟
       └─ driveSubsystems(time, isPlaying=false, List.of())
            └─ TimelineClipBlockController.needsClipBlockUpdate() → update()
                 └─ 仅在模型变更 / 后台交接待收敛 / 摄像机透视签名变化时执行收尾刷新

恢复：PlaybackCommandsImpl.play() → model.setPlaying(true)
  └─ 下一 tick 从当前冻结时间 T 继续推进，无时间跳跃与重复初始化
```

### 1.3 跳转 / 反向拖动 / 停止
```
跳转 / 拖动：TimelinePlayheadMarkerController / UIPlaybackBridge
  → PlaybackCommandsImpl.seek(targetTime)
    ├─ model.setCurrentTime(clampedTime)
    └─ 立即触发 TimelineSeasonController / Weather / Camera / TimelineClipBlockController.update()

停止：PlaybackCommandsImpl.stop()
  ├─ model.setPlaying(false)
  └─ seek(model.getPlaybackRangeStart())（复位至播放区间起点并同步世界与视觉状态）
```

### 1.4 离线视频导出采样
```
VideoRenderPipeline.renderFrame(frameIndex, frameTime)
  → TimelinePlaybackSampler.sampleOffline(model, frameTime, TimelineSamplingContext.EXPORT)
    ├─ bindPlayheadOrThrow(frameTime)
    ├─ driveWorldAtBoundPlayhead()（独立于预览播放状态，不消费预览增量队列）
    └─ 等待就绪屏障：ContainerVisibilityService.isIdle() && WholeContainerRenderSections.pendingCount(world) == 0 && SeasonWorldEffects.awaitTerrain()
```

---

## 2. 本轮确认并修复的代码缺陷

### 缺陷 1：暂停期间 `TimelineClipBlockController.update()` 早退条件与唤醒条件不一致（DIR-056-02）
- **代码位置**：`src/main/java/com/director/timeline/playback/block/TimelineClipBlockController.java`（`needsClipBlockUpdate()` 与 `update()` 第 940–965 行附近）
- **修改前**：
  - `needsClipBlockUpdate()` 在 B.2-E-R1 后会因 `WholeContainerRenderSections.pendingCount(world) > 0` 或摄像机透视签名变化而返回 `true`，唤醒 `update()`。
  - 但 `update()` 内部的暂停早退判断仅检查 `!forceUpdate && !isPlaying && !modelChanged && !sameTime && !hasActiveBlocks`，**缺少 `!hasPendingHandoffSections()` 与 `!cameraOcclusionSignatureChanged()`**，导致被唤醒后立即 `return`，暂停期间的 Section 交接收尾或摄像机移动后的透视淡化更新被跳过。
- **修改后**：
  - 抽出共享判定方法 `hasPendingHandoffSections()` 与 `cameraOcclusionSignatureChanged(model, currentTime)`，在 `needsClipBlockUpdate()` 与 `update()` 早退门控中保持严格一致。

### 缺陷 2：`WholeContainerRenderSections.pendingCount()` 在 Sodium 下返回 0（DIR-056-04 / DIR-056-07）
- **代码位置**：`src/main/java/com/director/core/animation/WholeContainerRenderSections.java`（`pendingCount(Object currentWorld)` 第 198–207 行）
- **修改前**：
  - Sodium 环境下 `request()` 将待交接 Section 写入 `sodiumGraceUntilFrame`（3 帧上传宽限窗口），而非 Vanilla 的 `pending` 集合。
  - `pendingCount()` 直接返回 `pending.size()`（恒为 `0`），导致 Sodium 环境下暂停交接唤醒与 `VideoRenderPipeline` 导出等待无法感知尚未度过宽限期的 Section。
- **修改后**：
  - 当 `SODIUM_LOADED` 为 `true` 时，先清理 `renderFrameIndex >= until` 的已到期条目，再返回 `sodiumGraceUntilFrame.size()`。

### 缺陷 3：容器缓存失效或移除时未清理 `settledScanWatermarkByContainer`（DIR-056-04）
- **代码位置**：`src/main/java/com/director/timeline/playback/block/TimelineClipBlockController.java`（`invalidateContainerCache()` 与 `onContainerRemoved()`）
- **修改前**：
  - 两处清理入口移除了序列缓存与隐藏集合，但未执行 `settledScanWatermarkByContainer.remove(containerId)`，容器被删除或结构变更后可能残留过期的休眠扫描水位。
- **修改后**：
  - 在 `invalidateContainerCache()` 与 `onContainerRemoved()` 中同步移除 `settledScanWatermarkByContainer` 条目。

---

## 3. 关键机制核查说明

### 3.1 暂停与后台任务的协作关系
- 暂停时 `PlaybackOrchestrator` 严格冻结时间轴时钟，不推进 `currentTime`。
- 服务端 `ContainerVisibilityService.tick()` 与客户端 `WorldRendererMixin` Section 重建队列不受暂停影响，继续将已提交目标收敛至最终世界与网格状态。
- 暂停期间修改片段动画/序列/透明度参数或切换轨道可见性会递增模型版本号（`modelChanged`），立即触发当前时间点重采样。

### 3.2 异步任务过期与版本管理
- `ContainerVisibilityService` + `TimelineVisibilityWork` 采用 **latest-wins** 语义：快速从时间 A 跳转至时间 B 时，`submittedTargets` 与 `work.updateLatestTarget(targetLongs)` 原子替换目标集合，旧目标 A 的未完成写入不会覆盖 B。
- 容器删除后，服务端 tick 检测到 `getContainer(id) == null` 自动丢弃任务；关闭 Director 时 `cancelTimelineWorkOnClose()` 清空待处理队列。
- `WholeContainerRenderSections` 通过 `requestedGeneration` / `uploadedGeneration` 防止过期重建清除新请求，`pruneSettledGenerationsIfNeeded()` 仅淘汰已收敛且非 pending 的条目（保留待处理状态），世界切换时 `switchWorld()` 自动清空旧世界队列。

### 3.3 粒子与音效事件触发规则
- 持续视觉状态（位置、旋转、缩放、透明度、可见集合）完全由时间点 $T$ 独立采样决定。
- 一次性音效/粒子通过 `WholeContainerEffectCursor` 与 `perBlockEffectSampleTime` 按播放窗口跨越触发：
  - 暂停期间 `beginFrame(..., isPlaying=false)` 不触发任何事件。
  - 快速拖动/大跨度跳转（`scrubbing=true`）仅推进游标而不触发跨过的历史事件。
  - 正常恢复播放后，未来事件按序触发；循环回绕（`loopStart=true`）或重播时正确重新武装，允许下一轮再次触发。

---

## 4. 修改文件清单

| 文件路径 | 变更说明 |
| :--- | :--- |
| `src/main/java/com/director/timeline/playback/block/TimelineClipBlockController.java` | 对齐暂停早退条件与唤醒条件（`hasPendingHandoffSections` / `cameraOcclusionSignatureChanged`）；补齐 `settledScanWatermarkByContainer` 清理。 |
| `src/main/java/com/director/core/animation/WholeContainerRenderSections.java` | `pendingCount()` 在 `SODIUM_LOADED` 模式下统计并清理未到期的 `sodiumGraceUntilFrame` 条目。 |
| `src/test/java/com/director/timeline/playback/block/PlaybackSeekReplayContinuityTest.java` | 新增 B.2-F 专项回归与大规模基准测试（正向/跳转/反向/导出一致性、暂停/停止语义、整体动画反向重播、事件游标、100~100k 单容器与 2×50k 双容器基准）。 |

---

## 5. 规模基准测试数据（DIR-056-08）

测试类：`PlaybackSeekReplayContinuityTest.rapidABAAndMultiContainerScaleBenchmarkStaysFast`（`FlowType` 默认序列化 + `FALL_DOWN`，覆盖冷启动、单步推进与 A(0.5s)→B(4.9s)→A(2.5s) 三连跳校验）：

| 容器规模（方块数） | 首次冷启动 `cold` | 稳态步进 `step` | 三次快速往返跳转 `ABA_3seeks` | `t=2.5s` 可见方块数 |
| ---: | ---: | ---: | ---: | ---: |
| 100 | 22.12 ms | 0.05 ms | 0.16 ms | 51 |
| 1,000 | 9.93 ms | 0.35 ms | 0.22 ms | 501 |
| 10,000 | 24.55 ms | 0.09 ms | 0.18 ms | 5,001 |
| 50,000 | 93.67 ms | 0.10 ms | 0.30 ms | 25,001 |
| 100,000 | 82.18 ms | 0.08 ms | 0.26 ms | 50,001 |
| **双容器并发 2×50,000**（建造 + 拆除） | **63.47 ms** | — | **反向跳转 `revSeek`：0.80 ms** | 前后采样完全一致 |

> 说明：上述为纯控制层采样基准（不含 Minecraft 渲染线程与 GPU 上传耗时）；`n=100` 首次冷启动包含 JVM 预热。

---

## 6. 遗留技术债务与已知边界

- **性能专项（留待 B.2-H）**：沿用 B.2-E-R1 记录的 `PERF-01` ~ `PERF-05`（首次初始化 477ms、首次进界面帧率抖动、运行期控制采样峰值 64ms、渲染峰值 227ms、个别阶段计时负数）。
- **渲染后端兼容（留待光影兼容专项）**：
  - `COMPAT-01` / `COMPAT-02` / `COMPAT-03` 保持记录，未在本轮掩盖或删除。
  - **Sodium 宽限期说明**：`WholeContainerRenderSections` 在 Sodium 下的 3 帧宽限窗口是经验启发式保护，并非 Sodium 内部区块网格上传完成回调；在极高负载下仍不具备 Vanilla `drainAndUpload` 同等级别的精确上传确认。
- **粒子历史模拟**：持续粒子（如长生命周期烟尘轨迹）不强行改造为无状态时间函数，维持“跨越触发点发射”的既有契约。

---

## 7. 真机验收清单

1. **建造 + 拆除混合时间线**：正常播放到中段 $T$，暂停后观察画面静止且后台交接无闪烁/残留；随后快速前后拖动播放头并回到同一时间 $T$，确认画面与首次到达 $T$ 一致。
2. **暂停改参**：在暂停状态下修改容器透明度、动画类型或轨道可见性，确认画面立即刷新而无需重新播放。
3. **停止与循环重播**：完整播放结束 → 点击停止 → 再次播放，以及开启循环连续播放 3 轮，确认随机序列（`RANDOM`）顺序一致，无残留方块、无残留透明度、无音效/粒子风暴。
4. **快速 A→B→A 跳转**：在 5 万+ 方块大型容器上，先跳至建造终点立即跳回起点（或拆除终点），等待后台队列收敛后确认世界方块状态严格符合最终目标，无旧任务回写。
5. **视频导出核对**：截取时间 $T$ 的预览帧与导出帧（Vanilla 与 Sodium+Iris 环境分别核对），确认建造/拆除几何状态与透明度一致。

---

**阶段状态**：Phase 2.6.5.3-B.2-F 已完成代码审查、定向修复、全量自动化验证与报告输出；**已停止推进，等待独立代码审查与真机验收**（未进入 B.2-G 或 B.2-H）。
