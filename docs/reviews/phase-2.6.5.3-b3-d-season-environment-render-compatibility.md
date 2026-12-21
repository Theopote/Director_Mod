# Phase 2.6.5.3-B.3-D 交付报告：季节与环境特效渲染兼容专项

- **阶段编号**：Phase 2.6.5.3-B.3-D（Season & Environment Effects Render Compatibility）
- **基线提交（Before）**：`480d444390c1c5237b1704fe616e9324d9cc74a3`（B.3-C.1 收尾提交）
- **当前状态（After）**：本地工作区已包含本次 6 个源码/测试文件及本报告，尚未推送远端（提交后补录最终 SHA）
- **验证环境**：Minecraft `1.21.10` / Fabric API `0.138.4+` / Yarn `1.21.10+build.3` / Java 21 / Windows
- **全量构建与测试**：`.\gradlew.bat test build --rerun-tasks` — **BUILD SUCCESSFUL**（1m 4s）
  - 总测试数：**2,792**（较基线 2,788 新增 4 项专项回归测试）
  - 通过：**2,789** | 失败：**0** | 错误：**0** | 跳过：**3**（既有外部 FFmpeg 环境依赖集成测试）

---

## 一、专项检查与处理结论总览

| 编号 | 优先级 | 审查项 | 结论 | 说明 |
| --- | --- | --- | --- | --- |
| `DIR-065-01` | P2 | `SeasonRenderCompat` 类注释落后于 Sodium 流体抑制实际实现 | **FIXED** | 更新 `SeasonRenderCompat` 类 Javadoc，准确反映 Sodium 0.7.x `SodiumDefaultFluidRendererMixin`、`WaterSuppressStatus` 四态及 Vanilla / Iris 诊断链路。 |
| `DIR-065-02` | P2 | `SeasonRenderCompat.summaryLine()` 未复用 `IrisTerrainCompat.diagnostics()` | **FIXED** | 直接读取 `IrisTerrainCompat.diagnostics()`，输出 `irisState`、`irisRecoveryPending`、`irisPipelineMapping` 与细化后的 `irisTerrainBridge` 标签，不触发额外反射且不改变渲染开关；兼容既有日志字段。 |
| `DIR-065-03` | P2 | Sodium 流体抑制 Hook 运行期状态迁移缺少二次确认日志 | **FIXED** | 当首帧地形 Hook 汇总日志先于含水区块触发时，`SodiumRenderCompatState#confirmFluidRendererExecuted()` 补打一次性 `INFO` 确认日志，使 `SODIUM_PENDING -> SODIUM_MIXIN_APPLIED -> SODIUM_MIXIN_CONFIRMED` 在运行日志中完整可观测。 |
| `DIR-065-04` | P2 | 季节、容器与流体渲染组合关系审查 | **FIXED**（部分项 `VERIFIED_NO_CHANGE`） | 核查容器→季节失效链路、冰雪顺序、覆盖层绘制与 Sodium 流体抑制均已正确协调；发现并修复 Vanilla `BlockRenderManagerMixin#director$onRenderFluid` 缺少世界限定虚拟冰查询与容器流体抑制（补齐 Vanilla/Sodium 一致性）。 |
| `DIR-065-05` | P2 | 天气、雾效、粒子、视频导出与会话清理一致性 | **VERIFIED_NO_CHANGE** | 逐项核查 `VideoExportFogMixin`、`WeatherFogController`、`WeatherParticleController`、`WeatherRenderingMixin`、`VideoExportManager` 与 Director 退出清理链路，均未发现缺陷，补充 `SeasonBackend.holdForExport()` 回归测试。 |
| `DIR-064-01` | P3 | B.3-C.1 非阻塞维护：首次真实查询前 `hasObservedQuery` 区分 | **FIXED** | `IrisTerrainCompat` 增加 `hasObservedQuery` 标记，确保首次真实查询完成前 `diagnostics(...).shaderPackActive()` 永不误报 `true`。 |
| `DIR-064-02` | P3 | B.3-C.1 非阻塞维护：模拟 Iris 存在时正向验证 `shaderPackActive()==true` | **FIXED** | 开放包内 `IrisTerrainCompat.diagnostics(boolean irisPresent, boolean bridgePresent)` 测试入口，在 `IrisTerrainCompatTest` 中直接正向断言 `SHADER_ACTIVE` 与恢复前后 `shaderPackActive()` 的真值迁移。 |

---

## 二、已确认缺陷 vs 未复现/需实机验证风险

### 2.1 已确认并修复的代码问题
1. **`SeasonRenderCompat` 文档漂移（`DIR-065-01`）**：旧注释声称未提供 Sodium 流体 Mixin，与已落地的 `SodiumDefaultFluidRendererMixin` 及 `WaterSuppressStatus` 枚举矛盾。
2. **`SeasonRenderCompat` 诊断割裂（`DIR-065-02`）**：`summaryLine()` 硬编码 `IRIS ? "optional-bridge" : "n/a"`，无法从季节诊断行识别 `TRANSIENT_QUERY_FAILURE`、`recoveryPending`、`PARTIAL_MAPPED` 或 `INCOMPATIBLE`。
3. **Sodium 晚到流体区块确认日志缺失（`DIR-065-03`）**：`SodiumRenderCompatState#maybeLogConfirmedSummary()` 在 `block+occlusion+light+slice` 确认后即置位 `confirmedSummaryLogged = true`；若含水区块稍后才进行网格构建，后续 `confirmFluidRendererExecuted()` 完成 `APPLIED -> HOOK_CONFIRMED` 与 `SODIUM_MIXIN_APPLIED -> SODIUM_MIXIN_CONFIRMED` 迁移时不再输出任何日志。
4. **Vanilla / Sodium 流体抑制不一致（`DIR-065-04`）**：`SodiumDefaultFluidRendererMixin` 同时抑制虚拟冰水体与容器隐藏/动画期间被抑制的流体方块，而 Vanilla `BlockRenderManagerMixin#director$onRenderFluid` 此前仅检查非世界限定的 `isVirtualIceAt(pos)`，未检查 `BlockVisualStateManager.isWorldRenderingSuppressedThreadSafe(...)`。
5. **Iris 首次查询前状态与测试覆盖缺口（`DIR-064-01` / `DIR-064-02`）**：补充 `hasObservedQuery` 标记与包内 `diagnostics(boolean, boolean)` 入口，使单元测试无需 Iris 运行时依赖即可正向验证 `shaderPackActive() == true`。

### 2.2 经源码核查确认无需修改的链路（`VERIFIED_NO_CHANGE`）
- **容器写入 → 季节/天气失效链路**：`ContainerVisibilityService` 经 `SeasonComposition.notifyBaseBlockCommitted()` 入队 `SeasonWorldEffects.noteExternalBlockWrite(pos)`（线程安全 `ConcurrentHashMap` 列合并），在渲染线程 `SeasonWorldEffects#flushDirtyColumns()` 统一触发 `SeasonSnowManager#invalidateColumn`、`WaterFreezeManager#invalidateColumn` 与 `WeatherParticleController#invalidateGroundCache()`。
- **冰雪评估与演员同步顺序**：`SeasonWorldEffects#tick()` 与 `awaitTerrain()` 均先执行 `WaterFreezeManager#tick`，再执行 `SeasonSnowManager#tick`；导出屏障 `awaitTerrain()` 在冰面评估后严格校验 `syncActorsToIceVersion(requiresStrictActorSample())`。
- **虚拟覆盖层渲染顺序与预览/导出一致性**：`SeasonOverlayRenderer#render()` 先绘制不透明虚拟积雪（写深度），再绘制半透明虚拟冰（`WholeContainerRenderLayers.FADED`，写深度），预览与导出共享同一视锥筛选与安全上限（`65536`）。
- **透明通道雾效隔离**：`VideoExportFogMixin` 仅在 `VideoRenderPipeline.getInstance().transparentPass() == true` 时将 `FogRenderer#getFogBuffer` 切为 `FogType.NONE`，对普通预览与非透明导出零影响；`WeatherFogController` 当前为显式禁用空操作。
- **天气粒子导出隔离与时间轴确定性**：`WeatherParticleController#particlesBlocked()` 在 `EXPORT`/`HEADLESS` 采样上下文或 `VideoExportManager.isExporting()` 期间清空并阻断实时粒子池，避免预览粒子残留进导出帧；预览粒子位置由 `WeatherParticleField.sample(effects, sampledTime)` 按时间轴确定性重构。
- **导出期季节后端锁定与退出清理**：`VideoExportManager` 在导出启动时调用 `SeasonBackend.holdForExport()`，且在全部 3 条退出/恢复路径的 `finally` 块中仅于 `restore` 完成后调用 `SeasonBackend.releaseExportHold()`；退出 Director 或切换存档时通过 `DirectorClientController` / `DirectorClient` / `DirectorScreen` 调用 `SeasonWorldEffects.clear()`（含 `ClearOutcome` 重试语义）与 `TimelineWeatherController.getInstance().clear()`。

---

## 三、修改文件清单

| 文件 | 变更摘要 |
| --- | --- |
| `src/main/java/com/director/season/SeasonRenderCompat.java` | 更新类 Javadoc（`DIR-065-01`）；`summaryLine()` 复用 `IrisTerrainCompat.diagnostics()` 并新增包内 `formatSummaryLine(Diagnostics)`（`DIR-065-02`）。 |
| `src/main/java/com/director/compat/SodiumRenderCompatState.java` | 新增 `fluidConfirmedLogged` 一次性守卫，在晚到流体 Hook 确认时输出确认日志，并在 `resetForTest()` 重置（`DIR-065-03`）。 |
| `src/main/java/com/director/mixin/BlockRenderManagerMixin.java` | `director$onRenderFluid` 改用世界限定 `isVirtualIceAt(clientWorld, pos)` 并补齐容器流体抑制，与 `SodiumDefaultFluidRendererMixin` 对齐（`DIR-065-04`）。 |
| `src/main/java/com/director/core/animation/IrisTerrainCompat.java` | 新增 `hasObservedQuery` 与包内 `diagnostics(boolean, boolean)` 测试入口（`DIR-064-01` / `DIR-064-02`）。 |
| `src/test/java/com/director/season/SeasonExportReadinessTest.java` | 新增 3 项测试覆盖 `DIR-065-02`、`DIR-065-03`、`DIR-065-05`；`cleanup()` 增加 `releaseExportHold()` 与 `SodiumRenderCompatState.resetForTest()`。 |
| `src/test/java/com/director/core/animation/IrisTerrainCompatTest.java` | 新增 1 项测试覆盖 `DIR-064-01` 与 `DIR-064-02` 的正向 `shaderPackActive()` 及恢复状态迁移。 |

---

## 四、Sodium / Iris 季节与环境兼容矩阵

| 环境组合 | 虚拟积雪 / 虚拟冰覆盖层 | 水体 / 容器流体抑制路径 | 天气 / 雾效 | 当前验证级别 |
| --- | --- | --- | --- | --- |
| **Vanilla** | `SeasonOverlayRenderer` → `BlockAnimationRenderer` | `BlockRenderManagerMixin#renderFluid`（虚拟冰 + 容器抑制） | `WeatherRenderingMixin` + `WeatherParticleController` + `VideoExportFogMixin` | 单元逻辑通过；实机视觉 `MANUAL_PENDING` |
| **Sodium 0.7.x（无 Iris）** | `SeasonOverlayRenderer` → `BlockAnimationRenderer` | `SodiumDefaultFluidRendererMixin` + `SodiumLevelSliceMixin`（`SODIUM_PENDING -> APPLIED -> CONFIRMED`） | 同上 | 状态机单元测试通过；实机 GPU `MANUAL_PENDING` |
| **Sodium 0.7.x + Iris 1.9.x（无光影 / 有光影）** | `SeasonOverlayRenderer` 复用 `WholeContainerRenderLayers.FADED`（`IrisTerrainCompat` 映射主通道与阴影通道） | 同上；`SeasonRenderCompat` 同步报告 `irisState`、`irisRecoveryPending`、`irisPipelineMapping` | 同上；透明导出仅在 `transparentPass()` 关闭雾 | 模拟 Bridge 单元测试通过；实机光影 GPU `MANUAL_PENDING` |
| **不支持的 Sodium 版本 / Mixin 注入失败** | 虚拟积雪/冰正常渲染 | `WaterSuppressStatus.SODIUM_UNVERIFIED_GAP`，`SeasonRenderCompat.logOnce()` 输出显式告警 | 正常降级 | 单元测试通过 |

---

## 五、测试覆盖分类与诚实边界

| 测试类别 | 具体测试项 | 验证内容 | 局限性 |
| --- | --- | --- | --- |
| **纯逻辑 / 状态机单元测试** | `SeasonExportReadinessTest#dir065_02_seasonRenderCompatReusesIrisDiagnosticsWithoutReflection` | 覆盖 `NOT_PRESENT` / `SHADER_ACTIVE` / `TRANSIENT_QUERY_FAILURE(recoveryPending=true)` / `INCOMPATIBLE` / `PARTIAL_MAPPED` 诊断格式 | 不涉及真实 GPU / 光影管线 |
| **纯逻辑 / 状态机单元测试** | `SeasonExportReadinessTest#dir065_03_sodiumFluidSuppressionTransitionsPendingAppliedConfirmedAndGap` | 覆盖 `VANILLA_MIXIN_ASSUMED` → `SODIUM_PENDING` → `SODIUM_MIXIN_APPLIED` → 晚到流体 `SODIUM_MIXIN_CONFIRMED` → `SODIUM_UNVERIFIED_GAP` | 通过 `SodiumRenderCompatState` 测试环境覆写驱动，不加载 Sodium JAR |
| **纯逻辑 / 会话生命周期测试** | `SeasonExportReadinessTest#dir065_05_seasonBackendExportHoldPinsSessionOwnerUntilRelease` | 覆盖导出期 `exportHold` 维持季节会话所有权及释放行为 | 不启动真实 FFmpeg/客户端渲染循环 |
| **模拟反射 Bridge 单元测试** | `IrisTerrainCompatTest#simulatedIrisPresentDiagnosticsVerifyPositiveActiveAndRecoveryTransitions` | 覆盖首次查询前 `hasObservedQuery=false`、查询为 `true` 时 `shaderPackActive()==true`、瞬态失败、重载 `recoveryPending=true` 与恢复确认 | 使用测试桩 `Api` / `Pipelines`，非真实 Iris 1.9.7 运行时 |
| **Mixin 字节码注入校验** | `DirectorMixinPlugin` + `:build` 编译期校验 | 校验 Mixin 签名与打包 | 运行期目标类注入需在含 Sodium/Iris 的真实客户端确认 |
| **实机 GPU 视觉验收** | 见第六节清单 | Vanilla / Sodium / Iris + 光影（如 BSL）下的积雪、冰面、水体抑制、容器建造/拆除与视频导出画面 | **`MANUAL_PENDING`**（自动化测试不能替代实机 GPU 渲染验收） |

---

## 六、实机验收清单（`MANUAL_PENDING`）

1. **日志诊断检查**：
   - 启用 Sodium 0.7.3 + Iris 1.9.7 进入含水世界，确认日志输出 `[SeasonRenderCompat]` 包含 `irisState=`、`irisRecoveryPending=`、`irisPipelineMapping=`；
   - 首次加载含水区块后，确认日志输出 `[SodiumRenderCompat] Fluid suppression hook confirmed at runtime`（若首次汇总已先于含水区块触发）或主汇总中包含 `fluid`。
2. **冬季容器建造 / 拆除 + 水体组合（Vanilla 与 Sodium + Iris）**：
   - 在含水面与岸线的冬季时间线中，同时播放容器建造与拆除动画；确认积雪与虚拟冰无 Z-fighting、无水体与冰面重绘、容器隐藏水体时无残留水网格。
3. **快速跳转 / 倒放 / 暂停**：
   - 在夏↔冬之间反复拖动播放头与暂停，确认积雪/虚拟冰/雨雪粒子及时收敛，无残留。
4. **视频导出与取消恢复**：
   - 导出含冬季容器建造/拆除与雨雪天气的片段，核对导出视频与预览一致且无预览粒子泄漏；
   - 测试中途取消导出及退出 Director / 切换存档，确认世界与原版天气/水体完全恢复原状。

---

## 七、已知局限与进入 B.3-E 前置判断

- **已知局限**：
  - 自动化测试覆盖逻辑状态机、模拟反射 Bridge 与会话生命周期，**不覆盖**真实 GPU 光影渲染、透明排序或 FFmpeg 像素级对比；
  - `WeatherFogController` 目前保持历史禁用状态，本阶段按边界约束不重新启用。
- **是否具备进入下一阶段（B.3-E）条件**：
  - 代码侧 `DIR-065-01` 至 `DIR-065-05` 及 `DIR-064-01`/`02` 已全部完成审计、定点修复与全量测试（2,789 通过 / 0 失败 / 3 既有 FFmpeg 跳过）。
  - **已按要求停止在 B.3-D 收尾，等待代码审查与上述实机 GPU 验收确认后再决定是否进入 B.3-E。**
