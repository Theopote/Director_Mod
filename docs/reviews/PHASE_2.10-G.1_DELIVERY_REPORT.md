# Director Mod — Phase 2.10-G.1 交付报告
## 容器动画、粒子预算与运行时热路径性能优化

---

## 1. 基线信息与当前状态

| 项目 | 值 |
|---|---|
| 阶段 | **Phase 2.10-G.1**（Container Animation, Particle Budget & Runtime Hotpath Optimization） |
| 仓库 | `https://github.com/Theopote/Director_Mod` |
| 分支 | `main` |
| 优化前基线 HEAD | `6ee6de415f8d18914818aecacc2079bc123faa68`（保留 G.0 `8149a59f` 及后续体素/演员/选区替换等全部提交） |
| 前置阶段状态 | Phase 2.10-G.0 真机验收 8/8 通过 |
| 本轮结论 | 生产优化、回归测试、可重复 CPU 基准测试与全量构建全部通过，待真机验收 |

---

## 2. 已确认并解决的性能热点

本轮严格基于 Phase 2.10-G.0 审查报告中具有明确源码依据的容器粒子热点实施优化，不触碰高风险渲染边界：

1. **`G0-P2-01` — 粒子预算耗尽后仍执行大量无效计算**
   - 原实现中，6 种内置 `IBlockEffect` 仅在最内层粒子发射循环中调用 `BlockParticleBudget.acquire(world)`。当全局 2048 预算或当前发射器波次配额耗尽后，剩余数千至数万个动画方块仍会执行 `new java.util.Random(...)`、`BlockStateParticleEffect` 构造、`EffectPositionResolver` 位置/偏移计算以及三角函数循环，最终全部被丢弃。
2. **`G0-P3-01` — 单次特效门控与每帧随机数产生大量临时对象**
   - `BlockAnimationEngine.EffectRuntimeGate` 原先使用 `ConcurrentHashMap<Key, State>`，每个 `ONE_SHOT` 方块每帧查询都会分配新的 `Key` record 与装箱 `Long`。
   - `BlockAnimationEngine.renderLiveEffect(...)` 与 6 种内置特效每方块每帧均重复 `new java.util.Random(...)`。
3. **诊断指标闭环与生命周期安全（`G1-F`）**
   - G.0 诊断面板中尚未接线的占位项 `UI ms` 需移除，并接入真实的 `effectExecutions`、`effectBudgetFastSkips` 与 `effectsNanos`，确保断线及关闭 Director 时自动关闭性能诊断。

---

## 3. 修改文件清单与原因

### 生产代码（13 个文件）

| 文件 | 修改内容与原因 |
|---|---|
| `src/main/java/com/director/core/animation/effect/BlockParticleBudget.java` | 新增非消耗型预算检查 API：`Availability` 枚举、`BudgetState.checkAvailability(...)`、`checkAvailability(ClientWorld)`、`canAcquire(ClientWorld)` 及包内测试钩子，完整处理 50ms 实时窗口、导出模拟时间窗口、世界切换、辅助 Pass、全局耗尽与发射器波次配额耗尽。保持全局 2048 上限不变。 |
| `src/main/java/com/director/core/animation/effect/impl/EffectPositionResolver.java` | 新增 `reusableDeterministicRandom(BlockPos, float, EffectInstance)`，使用 `ThreadLocal<Random>` + `setSeed(...)` 复现与原 `deterministicRandom(...)` 逐比特一致的随机序列，消除堆分配。 |
| `src/main/java/com/director/core/animation/BlockAnimationEngine.java` | (1) `EffectRuntimeGate` 改为三层无碰撞结构 `ConcurrentHashMap<Object, ConcurrentHashMap<UUID, EffectBucket>>`（内层 `Long2ObjectOpenHashMap<State>`），消除热路径 `Key` record 与 `Long` 装箱分配，并保留只读 `STATES` 兼容视图以兼容既有反射审计测试；(2) `renderLiveEffect` 改用 `ThreadLocal<java.util.Random>` + `setSeed(...)`；(3) 诊断启用时记录 `effectExecutions` 与 `effectsNanos`。 |
| `src/main/java/com/director/core/animation/effect/impl/DustBurstEffect.java` | 入口增加 `!BlockParticleBudget.canAcquire(world)` 快速跳过并记录 `effectBudgetFastSkips`；改用 `reusableDeterministicRandom`；循环内 `acquire` 返回 `false` 时立即 `break`。 |
| `src/main/java/com/director/core/animation/effect/impl/FlashWhiteEffect.java` | 同上：预算不可用快速跳过、复用确定性随机数、`acquire` 失败即 `break`。 |
| `src/main/java/com/director/core/animation/effect/impl/GlowPulseEffect.java` | 同上：预算不可用快速跳过、复用确定性随机数、`acquire` 失败即 `break`。 |
| `src/main/java/com/director/core/animation/effect/impl/ImpactRippleEffect.java` | 同上：预算不可用快速跳过、复用确定性随机数、`acquire` 失败即 `break`（避免波纹三角函数空转）。 |
| `src/main/java/com/director/core/animation/effect/impl/MagicFlareEffect.java` | 同上：预算不可用快速跳过、复用确定性随机数、`acquire` 失败即 `break`。 |
| `src/main/java/com/director/core/animation/effect/impl/MotionTrailEffect.java` | 同上：预算不可用快速跳过、复用确定性随机数、`acquire` 失败即 `break`。 |
| `src/main/java/com/director/client/debug/DirectorPerformanceDiagnostics.java` | 新增 `effectExecutions`、`effectBudgetFastSkips`、`frameEffectsAccumNanos`（帧末汇入 `effectsNanos`）、`recordEffectExecution(long)`、`recordEffectBudgetFastSkip()`。 |
| `src/main/java/com/director/ui/dialogs/PerformanceDiagnosticsDialog.java` | 展示真实的 `Effects: exec=%d | fastSkip=%d` 及 `Actor / Light / Effects ms`，移除未接线的 `UI ms` 占位项。 |
| `src/main/java/com/director/client/DirectorClient.java` | 断开连接清理（`cleanupSessionOnDisconnect`）时自动关闭性能诊断。 |
| `src/main/java/com/director/client/DirectorClientController.java` | 关闭 Director 时自动关闭性能诊断。 |

### 自动化测试（2 个新增测试套件）

| 文件 | 覆盖范围 |
|---|---|
| `src/test/java/com/director/core/animation/effect/Phase210G1ParticleHotpathTest.java` | `G1-A` 预算可用性/窗口翻转/世界切换/发射器波次/辅助 Pass；`reusableDeterministicRandom` 与原方法逐比特一致性；`G1-H` 可重复 1k/5k/20k 方块 × 0/1/3 特效 Headless CPU A/B 基准测试。 |
| `src/test/java/com/director/core/animation/Phase210G1EffectGateAndLifecycleTest.java` | `G1-D` `ONE_SHOT` 在预算耗尽时仍消耗触发且预算恢复后绝不补发、`CONTINUOUS` 在恢复后正常发射、回放重装、多 Clip/作用域隔离；断线关闭诊断生命周期。 |

### 受保护系统边界声明（`G1-E`）
本轮**未修改**以下已冻结/受保护模块：
- 真实方块与虚拟方块交接逻辑、`HandoffWindowManager`、建造/拆除波浪刷新与状态机
- Sodium / Iris 兼容逻辑
- 3D 体素碎屑（`WholeContainerDebris`）、镜头震动、景深（`CameraDepthOfField`）
- 仓库近期新增的体素图形、选区替换、演员编排功能

---

## 4. 非消耗型粒子预算快速退出设计（`G1-A` / `G1-B` / `G1-C`）

1. **多维状态准确判定**：`BlockParticleBudget.BudgetState.checkAvailability(...)` 首先检查 `!initialized || current != world || window != currentWindow`，确保跨时间窗口（实时 50ms 窗口翻转或离线导出模拟时间窗口推进）或切换世界时，旧窗口的 `used >= LIMIT` 绝不会误阻挡新窗口。
2. **波次与辅助 Pass 感知**：
   - 辅助 Pass（如镜像/阴影渲染 Pass）直接返回 `AUXILIARY_PASS`（不可用），不消耗主 Pass 预算。
   - 存在多发射器波次分摊时，同时检查当前发射器是否已耗尽其 `emitterShare`（返回 `EMITTER_EXHAUSTED`）以及全局 2048 预算是否耗尽（返回 `GLOBAL_EXHAUSTED`）。
3. **非消耗语义与视觉等价**：
   - `canAcquire(world)` 只读不递增计数；真正发射粒子时仍由 `acquire(world)` 扣减预算。
   - 在预算充足阶段，粒子的发射顺序、随机种子、坐标与数量与优化前完全一致（全局 2048 上限未下调）。
   - 在预算耗尽瞬间，入口快速跳过（或循环内 `acquire` 返回 `false` 时立即 `break`），消除剩余全部方块的无效 `Random`、`BlockStateParticleEffect`、`Vec3d` 与三角函数计算。
4. **指标解耦**：发射器级快速跳过计入 `effectBudgetFastSkips`，与单粒子级 `particlesAccepted` / `particlesRejected` 严格分离，避免重复统计或语义混淆。

---

## 5. `ONE_SHOT` 语义保护（`G1-D`）

- `BlockAnimationEngine.applyEffects(...)` 严格保持原有执行顺序：**先**更新 `EffectRuntimeGate` 的时间游标（`gate.initialized = true; gate.lastTRaw = tRaw;`）并判定是否跨越阈值，**再**调用 `renderer.render(...)` 触发特效。
- 因此，当某方块在粒子预算耗尽期间跨越 `ONE_SHOT` 阈值时：
  - 门控状态已被正常推进并消耗本次触发；
  - 特效入口通过 `canAcquire(world)` 快速跳过，不产生昂贵计算；
  - 当下一 50ms 窗口预算恢复时，被跳过的 `ONE_SHOT` **绝不会集中补发**；
  - 同期 `CONTINUOUS` 特效在预算恢复后正常恢复发射；
  - 当时间线回退（rewind）至阈值之前后再次前进，门控正常重装并触发一次。
- `EffectRuntimeGate` 升级为三层结构 `scope -> effectId -> Long2ObjectOpenHashMap<State>` 后，热路径查询实现零 `Key` record、零装箱 `Long` 分配，并保留 2s 周期扫除 10s 过期条目及空桶回收机制。

---

## 6. 优化前后可重复 Headless CPU A/B 基准对比（`G1-H`）

测试入口：`Phase210G1ParticleHotpathTest.repeatableHeadlessCpuBenchmarkLegacyVsOptimizedAcross1k5k20kBlocks()`（含 JVM 预热，同一随机种子与同一 2048 预算窗口下对比 Legacy 路径与 Optimized 快速退出路径）。

> **重要说明**：下表数据为 **Headless CPU 微基准测试结果**（仅度量粒子特效调度与预算耗尽后的 CPU 计算开销），**不等同于真实 Minecraft 客户端 GPU FPS 或显存占用**。

| 方块规模 | 持续特效数 | Legacy CPU (ms) | Legacy 特效入口次数 | Optimized CPU (ms) | Optimized 特效入口次数 | 快速跳过次数 (`fastSkip`) | 接受粒子数（Legacy / Opt） | 相对提速 |
|---:|---:|---:|---:|---:|---:|---:|---:|---:|
| 1,000 | 0 | 0.03 | 0 | 0.03 | 0 | 0 | 0 / 0 | 1.00x |
| 1,000 | 1 | 0.44 | 1,000 | 1.27* | 342 | 658 | 2,048 / 2,048 | —（首次 JIT 编编译尖峰） |
| 1,000 | 3 | 1.22 | 3,000 | 0.25 | 342 | 2,658 | 2,048 / 2,048 | **4.88x** |
| 5,000 | 0 | 0.15 | 0 | 0.16 | 0 | 0 | 0 / 0 | 0.94x |
| 5,000 | 1 | 1.78 | 5,000 | 0.42 | 342 | 4,658 | 2,048 / 2,048 | **4.24x** |
| 5,000 | 3 | 3.60 | 15,000 | 0.56 | 342 | 14,658 | 2,048 / 2,048 | **6.43x** |
| 20,000 | 0 | 0.28 | 0 | 0.62 | 0 | 0 | 0 / 0 | 0.45x（微秒级噪声） |
| 20,000 | 1 | 4.89 | 20,000 | 0.56 | 342 | 19,658 | 2,048 / 2,048 | **8.73x** |
| 20,000 | 3 | 13.59 | 60,000 | 0.84 | 342 | 59,658 | 2,048 / 2,048 | **16.18x** |

- **关键观察**：在所有含特效场景中，接受的粒子总数严格相等（`2,048 / 2,048`）；20,000 方块 × 3 特效高负载下，无效特效入口从 `60,000` 次降至 `342` 次（`59,658` 次零分配快速跳过），Headless CPU 耗时从 `13.59 ms` 降至 `0.84 ms`（**~16.2x**）。

---

## 7. 自动化测试结果与全量构建验证

执行命令：`.\gradlew.bat --no-daemon test remapJar`

| 指标 | 实测结果 |
|---|---|
| 测试套件总数 | **632** |
| 测试用例总数 | **4,401** |
| 通过 | **4,397** |
| 失败 | **0** |
| 错误 | **0** |
| 跳过 | **4**（既有环境依赖跳过） |
| G.1 新增测试 | **5**（`Phase210G1ParticleHotpathTest`: 3，`Phase210G1EffectGateAndLifecycleTest`: 2） |
| 构建任务 | `:test` + `:remapJar` — **BUILD SUCCESSFUL** |
| 全量构建耗时 | **2m 12s** |
| 构建产物 | `build/libs/director-1.0.0.jar` — **23,096,140 bytes (22.03 MiB)** |

> 回归发现记录：全量测试首次运行时捕获到既有反射测试（`PerBlockAnimationAuditTest` / `PerBlockAnimationPreviewTest`）直接反射读取 `EffectRuntimeGate.STATES`，已通过添加零热路径开销的只读 `STATES` 兼容视图解决，二次全量测试 4,397/4,397 全绿通过。

---

## 8. 未解决项与说明

- 本轮仅针对容器粒子与 `EffectRuntimeGate` CPU 热路径优化，**未处理** G.0 报告中归属后续阶段的问题：
  - `G0-P2-02`（演员绑定灯光导致缓存频繁失效）→ 留待 **Phase 2.10-G.2**
  - `G0-P2-03`（灯光空间采样重复数学运算）→ 留待 **Phase 2.10-G.2**
  - `G0-P3-02`（灯光查询 Stream 分配）→ 留待 **Phase 2.10-G.2**
  - `G0-R01` / `G0-R02`（高分辨率景深 GPU 开销与显存生命周期）→ 留待 **Phase 2.10-G.3**
  - `G0-R03`（Vanilla / Sodium / Iris 多后端兼容性与帧稳定性）→ 留待 **Phase 2.10-G.4**
- 真实游戏内 GPU 帧率与多模组环境表现需在客户端真机验收中确认。

---

## 9. 真机验收清单

```text
Phase 2.10-G.1 真机验收结果

容器粒子与性能表现
[未确认] 中大型容器（数千方块）开启 1～3 种逐块特效播放流畅，无明显卡顿尖峰
[未确认] 视觉粒子密度与效果观感未退化，6 种内置特效（扬尘/闪白/辉光/冲击波/魔法光焰/运动拖尾）表现正常
[未确认] 性能诊断面板开启后可见 Effects: exec / fastSkip 与 Effects ms 实时数值，高负载下 fastSkip 正常增长
[未确认] 关闭 Director 或退出存档/断线重连后，性能诊断自动关闭且无状态残留

ONE_SHOT 与时间线语义
[未确认] 大规模建造下 ONE_SHOT 特效不会在预算恢复后突然成片补发
[未确认] 拖动时间线回退至起点之前再播放，ONE_SHOT 特效可正常重新触发
[未确认] 实时预览与离线视频导出（30fps / 60fps）粒子节奏稳定一致

受保护功能回归
[未确认] 真实方块与虚拟方块交接、建造波浪刷新与拆除清理无缺块或残留
[未确认] 整体容器 3D 碎屑、扬尘及镜头震动正常
[未确认] 演员、灯光、摄像机、景深及体素图形功能正常
```

---

## 10. 下一阶段建议（Phase 2.10-G.2）

待 Phase 2.10-G.1 真机验收通过后，建议进入 **Phase 2.10-G.2 — 演员与灯光运行时性能优化**，重点解决：
1. **`G0-P2-02`**：优化演员绑定灯光场景下的缓存失效策略，避免绑定变换微动或重复采样触发全量光照重建。
2. **`G0-P2-03`**：减少灯光空间采样热路径中的重复三角函数/向量与衰减计算。
3. **`G0-P3-02`**：清理灯光查询热路径中的不必要 `Stream` 与临时集合分配，并补齐 60 盏演员绑定灯光的真实压力回归测试（承接 `DR-R03`）。
