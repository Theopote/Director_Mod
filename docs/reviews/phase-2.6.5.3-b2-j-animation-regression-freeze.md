# Director — Phase 2.6.5.3-B.2-J 专项审查与封版报告
## 动画系统综合回归、边界修复与阶段封版

- **实际审查基线 Commit**：`5f76d72b531972df93457ec818f98c90fb248a19`（与任务书参考基线一致）
- **构建命令**：`.\gradlew.bat test build --rerun-tasks`
- **构建结果**：`BUILD SUCCESSFUL in 1m 32s`（2,761 项测试完成，2,758 通过，0 失败，0 错误，3 跳过；新增 4 项 B.2-J 综合回归测试）

---

## 1. DIR-060-01 至 DIR-060-10 逐项结论

| 任务编号 | 任务名称 | 状态 | 结论说明 |
| :--- | :--- | :--- | :--- |
| DIR-060-01 | 多容器归属与事务一致性 | **FIXED** | 发现并修复一处真实边界缺陷：当原有视觉状态为“无归属（`previousOwner == null`）”时，容器 A 覆写并回滚后，`rollback()` 误将 `checkpoint.owner` 设为该状态的归属者（导致后续清理 A 时误删无归属状态）。现已修正为 `releaseOwner` + `setBlockState(key, state, null)` 保持原无归属语义；并补充 A→B→C 连续覆写、删除 A/B 与回滚 C 回归验证。 |
| DIR-060-02 | 活跃缓存与采样上下文一致性 | **FIXED** | 发现并修复 `collectActiveModelClips()` 在 `t = 0.0f` 暂停态或 `EXPORT` 第 0 帧时因 `model.isPlaying() || now > 0f` 为 `false` 而丢失活跃缓存保护的边界问题；通过 `activeUpdateSamplingTime` 绑定 `update()` 实际采样时间（`finally` 恢复），使暂停在 0 秒与 `EXPORT` 采样均严格按当前采样时间保护活跃片段。 |
| DIR-060-03 | 多活跃缓存压力与回收 | **PASS** | 验证 2、4、8 个同时活跃超预算片段（每片段 100 条、软预算 150 条）在暂停 `t=0` 与 `EXPORT` 下均零抖动复用缓存，删除容器后全部归零；软预算（1,000,000 条）与硬上限（200 片段）边界明确。 |
| DIR-060-04 | 异步任务积压与过期任务 | **PASS** | 完成 6 个后台任务系统队列类型、合并与取消机制的源码核查：`SelectionRenderer`（单线程 + `buildingMeshRevision` 去重 + `meshGeneration` 丢弃过期）、`MagicWandTool`（2 线程 + 新提交/停用 `cancel(true)` + 引用校验）、`ActorLibrarySaveQueue`（单线程调度 + `Map<Path,String>` 合并 + `scheduled.cancel`）、`ExportIoWatchdog`（单线程调度 + `close()` 取消）、`DirectorRuntimeResourcePack`（防抖单线程调度）；`SelectionBatchProcessor` 为无界队列低频批选池，诚实记录于风险清单。 |
| DIR-060-05 | 动画确定性综合测试 | **PASS** | 新增 `AnimationDeterminismRegressionTest.sevenPathDeterminismMatrixMatchesAcrossModesAndFlows()`，覆盖 5 种动画模式（`FALL_DOWN / GROW_UP / POP_IN / FADE_IN / INSTANT`）× 2 种序列流（`PLANAR / RANDOM`）× 7 条到达路径（A 连续播放 / B 直接 Seek / C 反向 Seek / D 暂停恢复 / E 循环回绕 / F 保存重开 / G 导出上下文），断言渲染集、世界集与透明度完全一致。 |
| DIR-060-06 | 动画时间边界 | **PASS** | 验证开始前、精确开始、中段、动画时长 > 片段长度（tail 延长区间 `effectiveEnd`）、精确结束、结束后及建造/拆除边界，建造不提前落地、拆除结束后不反弹残留。 |
| DIR-060-07 | 渲染交接综合回归 | **PASS** | 复用既有 `VisualHandoffContinuityTest` + `WholeContainerRenderSectionsTest` + `PlaybackSeekReplayContinuityTest`，保持 Vanilla `drainAndUpload` 精确交接与 Sodium 4 帧 / 250ms 宽限保护不变。 |
| DIR-060-08 | 工程恢复与导出一致性 | **PASS** | 复用 `TimelineSerializationRoundTripTest`、`ExportTimelineSnapshot` 及 `AnimationDeterminismRegressionTest`，确认播放头持久化、重开保持暂停、导出快照身份排除 `currentTime`、预览与导出状态隔离。 |
| DIR-060-09 | 性能基线冻结 | **PASS** | 复用 `PlaybackRenderPerformanceTest` 与 `LongRunningResourceLifecycleTest` 冻结 B.2-H/B.2-I 性能收益（100k COW 检查点 `P50=0.010ms / P95=0.019ms`，100k 连续播放采样 `P95=0.004ms`，双 200k `P95=0.064ms`），无任何性能回退。 |
| DIR-060-10 | 历史问题回归与阶段封版 | **PASS** | 全部 B.2 历史问题（左右键输入、建造波浪刷新、拆除反弹、暂停交接、100k 卡顿、多活跃抖动、共享坐标回滚、播放头持久化、导出矩阵修复、关闭资源释放）均已在全量 2,761 项自动化测试与多轮真机验收中完成闭环，B.2 动画系统正式封版。 |

---

## 2. 本轮确认并修复的 2 处边界缺陷

### 缺陷 1：无归属视觉状态被回滚后错误绑定归属者（DIR-060-01）
- **源码位置**：`src/main/java/com/director/core/container/visibility/BlockVisualStateManager.java`（`rollback(ContainerCheckpoint)`）
- **复现方式**：对某坐标写入无归属视觉状态（`owner == null`），容器 A 开启事务覆写该坐标后回滚，随后调用 `clearOverridesFor(ownerA)`。
- **修复前**：`rollback()` 将 `snap.previousOwner() == null` 回退为 `checkpoint.owner`（即 A），导致原本无归属的状态被归属给 A，后续清理 A 时误删该状态。
- **修复后**：当 `snap.previousOwner() == null` 时先调用 `releaseOwner(key, checkpoint.owner, true)` 再以 `null` 归属恢复原状态，严格保持无归属语义。

### 缺陷 2：暂停在 `t = 0.0f` 或 `EXPORT` 第 0 帧时活跃缓存保护失效（DIR-060-02）
- **源码位置**：`src/main/java/com/director/timeline/playback/block/TimelineClipBlockController.java`（`activeUpdateSamplingTime`、`collectActiveModelClips()`、`update()`）
- **复现方式**：多个起始时间为 `0.0f` 且总量超预算的片段在暂停态 `t = 0.0f` 或 `EXPORT` 第 0 帧触发 `update()`。
- **修复前**：`collectActiveModelClips()` 仅判断 `model.isPlaying() || now > 0f`，在 `t = 0.0f` 暂停或导出时返回空集，活跃片段失去保护。
- **修复后**：`update()` 在 `try/finally` 内绑定 `activeUpdateSamplingTime = currentTime`，`collectActiveModelClips()` 在 `update()` 期间直接使用该实际采样时间。

---

## 3. 动画确定性测试矩阵（DIR-060-05）

测试类：`AnimationDeterminismRegressionTest.sevenPathDeterminismMatrixMatchesAcrossModesAndFlows`（`targetT = 3.25s`，片段 `[1.0s, 5.0s]`，`duration = 0.6s`）：

| 动画模式 | 序列流 | A 连续播放 | B 直接 Seek | C 反向 Seek | D 暂停恢复 | E 循环回绕 | F 保存重开 | G EXPORT 采样 | 结论 |
| :--- | :--- | :---: | :---: | :---: | :---: | :---: | :---: | :---: | :---: |
| `FALL_DOWN` | `PLANAR` / `RANDOM` | 基准 | 一致 | 一致 | 一致 | 一致 | 一致 | 一致 | **PASS** |
| `GROW_UP` | `PLANAR` / `RANDOM` | 基准 | 一致 | 一致 | 一致 | 一致 | 一致 | 一致 | **PASS** |
| `POP_IN` | `PLANAR` / `RANDOM` | 基准 | 一致 | 一致 | 一致 | 一致 | 一致 | 一致 | **PASS** |
| `FADE_IN` | `PLANAR` / `RANDOM` | 基准 | 一致 | 一致 | 一致 | 一致 | 一致 | 一致 | **PASS** |
| `INSTANT` | `PLANAR` / `RANDOM` | 基准 | 一致 | 一致 | 一致 | 一致 | 一致 | 一致 | **PASS** |

---

## 4. 冻结性能基线数据（DIR-060-09，同口径参考 B.2-H）

> 口径说明：采样层为纯 `sampleClipFrame` 耗时；事务层为 `BlockVisualStateManager` COW 检查点耗时；两者均不含 Minecraft 服务端方块写入、客户端区块网格重建及 GPU 上传耗时。

| 测量层与规模 | 冷启动 `cold` | `P50` | `P95` | `P99` | `Max` |
| :--- | ---: | ---: | ---: | ---: | ---: |
| 100k 方块 COW 事务检查点（2 块变更稳态） | — | 0.010 ms | 0.019 ms | 0.021 ms | 0.021 ms |
| 10k 方块连续播放采样（60 帧） | 12.29 ms | 0.004 ms | 0.009 ms | 0.015 ms | 0.015 ms |
| 50k 方块连续播放采样（60 帧） | 58.41 ms | 0.005 ms | 0.005 ms | 0.013 ms | 0.013 ms |
| 100k 方块连续播放采样（60 帧） | 83.45 ms | 0.003 ms | 0.004 ms | 0.009 ms | 0.009 ms |
| 双容器 200k 连续播放采样（40 帧） | 125.49 ms | 0.013 ms | 0.064 ms | 0.098 ms | 0.098 ms |

---

## 5. 实际修改文件清单

| 文件路径 | 变更说明 |
| :--- | :--- |
| `src/main/java/com/director/core/container/visibility/BlockVisualStateManager.java` | `rollback()` 在 `snap.previousOwner() == null` 时释放当前事务归属并以 `null` 归属恢复原状态（DIR-060-01）。 |
| `src/main/java/com/director/timeline/playback/block/TimelineClipBlockController.java` | 新增 `activeUpdateSamplingTime` 并在 `update()` `try/finally` 内维护，修正 `collectActiveModelClips()` 在 `t = 0.0f` 暂停及 `EXPORT` 下的活跃保护（DIR-060-02）。 |
| `src/test/java/com/director/timeline/playback/block/AnimationDeterminismRegressionTest.java` | 新增 B.2-J 综合回归套件（7 路径确定性矩阵、时间边界、多容器无归属回滚、0 秒/导出及 2/4/8 多活跃缓存压力）。 |

---

## 6. 全量构建与跳过测试明细

- **命令**：`.\gradlew.bat test build --rerun-tasks`
- **结果**：**`BUILD SUCCESSFUL in 1m 32s`**
- **汇总**：总计 **2,761** 项测试，**2,758** 通过，**0** 失败，**0** 错误，**3** 跳过。
- **3 项跳过测试具体清单与原因**（均为 `FFmpegVideoEncoderIntegrationTest` 中依赖宿主机 `PATH` 可执行 `ffmpeg`/`ffprobe` 的外部进程集成测试，在无全局 `PATH` ffmpeg 的单元测试环境通过 JUnit `Assumptions` 自动跳过）：
  1. `com.director.export.video.FFmpegVideoEncoderIntegrationTest#actualH264AacRoundTripPreservesFrameCountPadsAudioAndWritesFaststartMetadata()`
  2. `com.director.export.video.FFmpegVideoEncoderIntegrationTest#webmRetainsActualAlphaWhenDecodedWithLibvpx()`
  3. `com.director.export.video.FFmpegVideoEncoderIntegrationTest#sixtyFpsOutputKeepsEveryFrameWhenInputArrivesAtFortyFps()`

---

## 7. 尚未验证的真机、GPU 与 FFmpeg 行为

- 真实 `FFmpeg` 子进程编码（H.264/AAC、WebM Alpha、帧率重采样）需在游戏真机导出流程中验收（上述 3 项集成测试在单测环境被跳过）。
- 已知 Sodium + Iris + BSL 光影兼容限制（`COMPAT-01` ~ `COMPAT-04`：Sodium 绕过原版 `BlockRenderManagerMixin`、运动方块延迟阴影管线阶段差异、Sodium 异步上传偶发单块交接闪烁）保持既有记录，不虚报通过。
- `SelectionBatchProcessor` 使用默认无界队列固定线程池（低频手动批选工具），未在动画热路径上；记录备查。

---

## 8. 下一阶段建议

**Phase 2.6.5.3-B.2 动画系统综合回归与封版（B.2-A ~ B.2-J）已全部完成**。建议外部代码审查与真机抽检确认后，将当前基线冻结，正式转入 **Phase 2.6.5.3-B.3：Sodium / Iris / 光影兼容专项**，集中攻克 `COMPAT-01` ~ `COMPAT-04`（Sodium 专用渲染抑制、上传完成信号与 Iris 阴影管线阶段适配）。
