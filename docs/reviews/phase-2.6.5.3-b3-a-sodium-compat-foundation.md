# Director Phase 2.6.5.3-B.3-A — Sodium 渲染兼容层基础加固专项交付报告

- **审查基线 Commit**: `c6827d104a07b172c1540ec60001444bb5ad9e6b`
- **目标版本契约**: Minecraft `1.21.10` / Fabric API `0.138.4+` / Sodium `0.7.x`（已核对 `sodium-fabric-0.7.3+mc1.21.10.jar`）
- **构建产物验证**: `.\gradlew.bat test build --rerun-tasks` → `BUILD SUCCESSFUL`（`build/libs/director-1.0.0.jar` 重映射字节码已通过 `javap` 核对）

---

## 1. DIR-061-01 至 DIR-061-10 逐项结论

| 编号 | 专项 | 状态 | 问题性质 | 核心结论 |
|---|---|---|---|---|
| `DIR-061-01` | Sodium Mixin 可靠性审查 | **FIXED** | 确认缺陷 | 核对 5 个 Sodium 0.7.3 目标类与重映射签名；`DirectorMixinPlugin#postApply` 改为校验转换后 `ClassNode` 中实际存在注入方法；新增 6 态 `CompatStatus`（`NOT_PRESENT` / `PENDING` / `APPLIED` / `HOOK_CONFIRMED` / `DEGRADED` / `UNSUPPORTED`）及版本号契约检测（`0.7.`）。 |
| `DIR-061-02` | 后台区块任务世界隔离 | **FIXED** | 确认缺陷 | 新增 `SodiumLevelSliceMixin` + `SodiumLevelSliceAccess`，直接从任务所属 `LevelSlice` 读取不可变 `ClientWorld` 实例；4 个 Sodium Mixin 全部移除 `MinecraftClient.getInstance().world` 读取；`BlockVisualStateManager` 增加 `activeClientWorldInstance` 身份校验，区分同维度不同存档。 |
| `DIR-061-03` | 抑制状态一致性与线程安全 | **FIXED** | 潜在风险 | 完善无锁索引在单坐标、批量、共享状态、归属转移、COW 回滚、跨存档切换及并发读取下的一致性边界，并补充验证读取结果与最终一致性的并发测试。 |
| `DIR-061-04` | 消除抑制索引高频全局扫描 | **FIXED** | 确认缺陷 | 在 `BlockVisualStateManager` 引入 `IdentityHashMap<BlockVisualState, Set<PositionKey>> positionsByState` 反向索引，消除 `syncSuppressedForState` 与 `rememberMutation` 的 O(N) 全表遍历；10 万视觉状态下 200 次单状态原地修改耗时 `0.260 ms`。 |
| `DIR-061-05` | 动画光照补偿策略修复 | **FIXED** | 确认缺陷 | 新增统一 `AnimationLightSampler`，移除三处基于 `hasSkyLight()` 强制注入 `skyLight=15` 的逻辑；向上探测遇到真实未抑制不透明顶棚时立即停止，同时避免地下/封闭空间异常变亮与露天容器全黑；Sodium 端改用 `LevelSlice.volume`（`BlockBox`）显式边界检查，移除 `RuntimeException` 边界控制。 |
| `DIR-061-06` | Sodium 光照数据编码验证 | **FIXED** | 潜在风险 | 对照 Sodium 0.7.3 `LightDataAccess` 字节码抽离 `SodiumLightDataEncoder`，显式定义 `BL/SL/LU/AO/EM/OP/FO/FC` 位掩码与位移，并增加位布局契约测试。 |
| `DIR-061-07` | 虚拟冰冻流体线程安全 | **FIXED** | 潜在风险 | 将 `WaterFreezeManager#ownerWorldIdentity` 升级为 `volatile`，并由 `SodiumDefaultFluidRendererMixin` 传入任务所属 `ClientWorld` 调用世界隔离版 `isVirtualIceAt(World, BlockPos)`。 |
| `DIR-061-08` | 兼容性状态报告修复 | **FIXED** | 确认缺陷 | `SeasonRenderCompat` 区分 `VANILLA_MIXIN_ASSUMED`、`SODIUM_PENDING`、`SODIUM_MIXIN_APPLIED`、`SODIUM_MIXIN_CONFIRMED` 与 `SODIUM_UNVERIFIED_GAP`，消除启动早于类加载时的误报警，并在核心钩子首次执行后输出一次性确认日志。 |
| `DIR-061-09` | 区块调度与交接诊断 | **FIXED** | 确认缺陷 | 修复 `WholeContainerRenderSections#drainSodiumDirtySections` 回调异常时丢弃剩余脏区块的缺陷（失败与未提交项自动重入队）；新增 `maxSingleHandoffGraceMs`、`sodiumDirtyQueuedTotal`、`sodiumDirtySubmittedTotal`、`sodiumDirtyPendingCount`、`sodiumDirtyScheduleFailures`、`maxSodiumDirtyDrainMs`、`oldestSodiumDirtyWaitMs` 诊断指标；保留 4 帧 / 250ms 宽限策略待 B.3-B 演进。 |
| `DIR-061-10` | 导出与预览隔离回归 | **PASS** | 回归验证 | 补充预览末尾/中途暂停 → 连续两次导出 → 中途取消导出 → 预览恢复回归测试，验证抑制索引、可见性、播放头及归属恢复一致且非破坏性导出零世界写入。 |

---

## 2. 修改文件清单与原因

- [SodiumRenderCompatState.java](file:///d:/development/DC/director/src/main/java/com/director/compat/SodiumRenderCompatState.java)：引入 6 态 `CompatStatus`、版本前缀契约（`0.7.`）及各钩子 `applied`/`confirmed` 双阶段追踪。
- [SodiumLevelSliceAccess.java](file:///d:/development/DC/director/src/main/java/com/director/compat/SodiumLevelSliceAccess.java) / [SodiumLevelSliceMixin.java](file:///d:/development/DC/director/src/main/java/com/director/mixin/sodium/SodiumLevelSliceMixin.java)：暴露 `LevelSlice.level`（任务所属 `ClientWorld`）与 `LevelSlice.volume`（`BlockBox`）。
- [SodiumLightDataEncoder.java](file:///d:/development/DC/director/src/main/java/com/director/compat/SodiumLightDataEncoder.java)：封装并验证 Sodium 0.7.3 `LightDataAccess` 32 位打包编码契约。
- [DirectorMixinPlugin.java](file:///d:/development/DC/director/src/main/java/com/director/mixin/DirectorMixinPlugin.java) / [director.client.mixins.json](file:///d:/development/DC/director/src/main/resources/director.client.mixins.json)：注册 `SodiumLevelSliceMixin`，在 `postApply` 校验字节码中实际存在目标注入方法，失败时降级标记 `DEGRADED`/`UNSUPPORTED`。
- [SodiumBlockRendererMixin.java](file:///d:/development/DC/director/src/main/java/com/director/mixin/sodium/SodiumBlockRendererMixin.java)、[SodiumBlockOcclusionCacheMixin.java](file:///d:/development/DC/director/src/main/java/com/director/mixin/sodium/SodiumBlockOcclusionCacheMixin.java)、[SodiumDefaultFluidRendererMixin.java](file:///d:/development/DC/director/src/main/java/com/director/mixin/sodium/SodiumDefaultFluidRendererMixin.java)、[SodiumLightDataAccessMixin.java](file:///d:/development/DC/director/src/main/java/com/director/mixin/sodium/SodiumLightDataAccessMixin.java)：全面切换至 `SodiumLevelSliceAccess` 世界实例绑定、首次执行确认、`AnimationLightSampler` 与 `SodiumLightDataEncoder`。
- [BlockVisualStateManager.java](file:///d:/development/DC/director/src/main/java/com/director/core/container/visibility/BlockVisualStateManager.java) / [WorldRendererMixin.java](file:///d:/development/DC/director/src/main/java/com/director/mixin/WorldRendererMixin.java)：增加 `activeClientWorldInstance` 跨存档世界实例隔离；新增 `positionsByState` 反向索引消除 O(N) 全局扫描；更新 5 秒节流诊断日志。
- [AnimationLightSampler.java](file:///d:/development/DC/director/src/main/java/com/director/core/animation/AnimationLightSampler.java)、[WholeContainerRenderView.java](file:///d:/development/DC/director/src/main/java/com/director/core/animation/WholeContainerRenderView.java)、[BlockAnimationRenderer.java](file:///d:/development/DC/director/src/main/java/com/director/core/animation/BlockAnimationRenderer.java)：统一有界光照回退策略，移除所有基于 `hasSkyLight()` 的强制 `skyLight=15`。
- [WaterFreezeManager.java](file:///d:/development/DC/director/src/main/java/com/director/season/WaterFreezeManager.java) / [SeasonRenderCompat.java](file:///d:/development/DC/director/src/main/java/com/director/season/SeasonRenderCompat.java)：`ownerWorldIdentity` 改为 `volatile`；修复兼容状态时序报告。
- [WholeContainerRenderSections.java](file:///d:/development/DC/director/src/main/java/com/director/core/animation/WholeContainerRenderSections.java)：增强 `drainSodiumDirtySections` 异常重入队保护与完整诊断统计。
- 测试：[SodiumRenderSuppressionCompatTest.java](file:///d:/development/DC/director/src/test/java/com/director/compat/SodiumRenderSuppressionCompatTest.java)、[AnimationLightSamplingRegressionTest.java](file:///d:/development/DC/director/src/test/java/com/director/core/animation/AnimationLightSamplingRegressionTest.java)、[AnimationDeterminismRegressionTest.java](file:///d:/development/DC/director/src/test/java/com/director/timeline/playback/block/AnimationDeterminismRegressionTest.java)。

---

## 3. Sodium 0.7.3 目标方法与重映射产物契约

已通过 `javap -cp build/libs/director-1.0.0.jar -p` 核对最终 `remapJar` 产物，所有 Intermediary 签名与 `sodium-fabric-0.7.3+mc1.21.10.jar` 一致：

| Mixin | Sodium 目标类 | 校验成员 / 注入签名（Intermediary） |
|---|---|---|
| `SodiumLevelSliceMixin` | `net.caffeinemc.mods.sodium.client.world.LevelSlice` | 字段 `level:Lnet/minecraft/class_638;`、`volume:Lnet/minecraft/class_3341;` |
| `SodiumBlockRendererMixin` | `...compile.pipeline.BlockRenderer` | `renderModel(Lnet/minecraft/class_1087;Lnet/minecraft/class_2680;Lnet/minecraft/class_2338;Lnet/minecraft/class_2338;)V` |
| `SodiumBlockOcclusionCacheMixin` | `...compile.pipeline.BlockOcclusionCache` | `shouldDrawSide(Lnet/minecraft/class_2680;Lnet/minecraft/class_1922;Lnet/minecraft/class_2338;Lnet/minecraft/class_2350;)Z` |
| `SodiumDefaultFluidRendererMixin` | `...compile.pipeline.DefaultFluidRenderer` | `render(@Coerce, class_2680, class_3610, class_2338, class_2338, @Coerce x4, class_1058[])V` |
| `SodiumLightDataAccessMixin` | `...model.light.data.LightDataAccess` | 字段 `level:Lnet/minecraft/class_1920;`，方法 `compute(III)I` |

---

## 4. 抑制索引规模基准数据（DIR-061-04）

测试环境：JUnit 5 同口径基准（`SodiumRenderSuppressionCompatTest#suppressionReverseIndexEliminatesGlobalScanAt10k50k100kScale`），引入 `IdentityHashMap` 反向索引后：

| 视觉状态规模 | 批量写入（ms） | 200 次单状态原地修改（ms） | 10,000 次工作线程查询（ms） | 全量清理（ms） |
|---:|---:|---:|---:|---:|
| 10,000 | 86.46 | 0.529 | 1.277 | 0.67 |
| 50,000 | 237.68 | 0.381 | 1.634 | 3.69 |
| 100,000 | 38.55 | 0.260 | 0.564 | 2.33 |

> 注：改造前单状态原地修改在 100,000 状态规模下需线性扫描全表（O(N)）；改造后为 O(共享该状态坐标数)，200 次单状态修改在 10 万规模下仅 `0.260 ms`（约 `1.3 µs/次`）。

---

## 5. 自动化测试汇总

- **执行命令**: `.\gradlew.bat test build --rerun-tasks`
- **测试总数**: `2,775`
- **通过数**: `2,772`
- **失败数 / 错误数**: `0 / 0`
- **跳过数**: `3`
  - `FFmpegVideoEncoderIntegrationTest#actualH264AacRoundTripPreservesFrameCountPadsAudioAndWritesFaststartMetadata()`
  - `FFmpegVideoEncoderIntegrationTest#webmRetainsActualAlphaWhenDecodedWithLibvpx()`
  - `FFmpegVideoEncoderIntegrationTest#sixtyFpsOutputKeepsEveryFrameWhenInputArrivesAtFortyFps()`
  - **跳过原因**：集成测试依赖外部系统路径下可执行的 `ffmpeg` 环境门控，未修改或新增跳过项。

---

## 6. 真机兼容矩阵（GPU 验收）

| 环境 | 组合 | 状态 | 备注 |
|---|---|---|---|
| A | Director + Fabric API（无 Sodium / 无 Iris） | `MANUAL_PENDING` | 需实机确认原版路径无回归与零 Sodium 类加载 |
| B | Director + Sodium 0.7.3 | `MANUAL_PENDING` | 需实机确认 `HOOK_CONFIRMED`、地下室暗度及多容器导出 |
| C | Director + Sodium 0.7.3 + Iris 1.9.7（关闭光影） | `MANUAL_PENDING` | 需实机确认交接与水面虚拟结冰 |
| D | Director + Sodium 0.7.3 + Iris 1.9.7 + BSL v10.1.9 | `MANUAL_PENDING` | 基线曾通过播放与导出，B.3-A 加固后需复验地下/室内光照与启动日志 |

---

## 7. B.3-B 后续任务建议（暂停等待验收，未提前实施）

1. 为 `WholeContainerRenderSections#drainSodiumDirtySections` 引入单帧重建调度预算与优先级队列，避免大容器跳转时单帧集中提交大量 `important = true` 任务。
2. 研究 Sodium 区块网格真实 GPU 上传完成信号（替代当前 4 帧 / 250ms 经验宽限期），并与 `VideoRenderPipeline#awaitScene` 对齐。
3. 基于 B.3-A 新增的 `cumHoldMs` / `singleHoldMs` / `dirtySubmitted` 实机采样日志确定合理的 B.3-B 阈值。
