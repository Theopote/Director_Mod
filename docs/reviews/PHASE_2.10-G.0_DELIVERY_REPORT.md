# Director Mod — Phase 2.10-G.0 性能基线与运行时热点审查报告

> **阶段名称**：Phase 2.10-G.0 — 全局性能基线与渲染兼容性审查  
> **前序阶段结论**：Phase 2.10-F 标记为 **`CONDITIONAL PASS / SOFT FROZEN`**（基本通过，有限真机验收；未充分覆盖的真机验收项保留至 `G.R`）  
> **本轮目标**：建立源码级全局运行时调用链与性能问题清单、补齐默认关闭的低开销性能诊断基础设施、关闭 F.R 三个自动化测试缺口（H.1 / H.2 / H.3），并制定 `G.1` 至 `G.R` 的实施顺序（本轮**不开展大规模性能重构**）

---

## 1. 基准提交

| 项目 | 信息 |
| --- | --- |
| 基准 Commit SHA | `aa57347dbe71ab0563f940d8e01db5e93b941417`（Phase 2.10-F.R） |
| 目标分支 | `main` |
| 本轮提交 | 见本报告提交记录（仅包含第 15 节 G.0 文件及对应语言 hunk；用户本地体素/方块库改动未触碰、未暂存） |

---

## 2. F.R 有限真机验收状态

- **Phase 2.10-F（视觉特效系统）状态**：**`CONDITIONAL PASS / SOFT FROZEN`**（基本通过 / 条件冻结）。
- **未充分覆盖的真机项**：40 秒多模块综合工程完整导出像素对比、1080p/4K 景深真实 FPS/VRAM 实测、Vanilla/Sodium/Iris+BSL 全矩阵实机回归，均保留至 **Phase 2.10-G.R** 最终综合回归验收，不提前宣称全面真机通过。
- **本轮已补齐的 F.R 自动化测试缺口**：H.1（真实触发镜头震动 + 景深保护）、H.2（粒子预算真实消耗与辅助 Pass 零消耗）、H.3（3D 碎屑逐项字段确定性）已全部落地通过（详见第 13 节）。

---

## 3. 全局运行时调用链（`G0-A`）

| 运行时入口 | 文件与方法 | 调用线程 | 执行频率 | 依赖时间线 | 修改运行时态 | 提前退出保护 |
| --- | --- | --- | --- | --- | --- | --- |
| 1. Client Tick | `DirectorClient.registerEventHandlers` (`END_CLIENT_TICK`) | 客户端主线程 | 20 Hz (Tick) | 是 | 是（灯光/演员世界同步/录音） | 仅 `world != null` 时同步 |
| 2. 世界渲染入口 | `GameRendererMixin.director$onRenderWorldHead` | 渲染线程 | 每 Frame / 导出 Frame | 是 | 是（推进预览/导出时钟） | 仅 `DirectorScreen` 或导出态 |
| 3. 时间线时钟 | `UIPlaybackBridge.tickFromRenderWorldHead` / `VideoRenderPipeline.onRenderWorldHead` | 渲染线程 | 每 Frame | 是 | 是（更新 `currentTime`） | 暂停且非导出时早退 |
| 4. 容器动画采样 | `TimelineClipBlockController` -> `BlockAnimationEngine.sample` / `samplePreview` | 渲染线程 | 每 Frame | 是 | 是（快照、特效门控） | 非活跃片段/隐藏轨道跳过 |
| 5. 虚拟方块渲染 | `DirectorRendererRegistry` -> `BlockAnimationRenderer` / `WholeContainerDebrisRenderer` | 渲染线程 | 每 Render Pass | 是 | 否（只读渲染） | 无活跃容器或非 Director/导出态早退 |
| 6. 演员采样与渲染 | `ActorRuntimeController.update` -> `ActorPosePass` / `ActorPreviewManager` | 渲染线程 / Tick | 每 Frame（受修订号门控） | 是 | 是（预览实体姿态/道具） | 同时间+同修订号缓存命中早退 |
| 7. 灯光采样与刷新 | `PointLightRuntime.update` (`END_CLIENT_TICK`) + `onWorldRendered` (`renderWorld`) | 主线程 / 渲染线程 | 20 Hz + 每世界渲染 | 是 | 是（区块重建调度） | 无绑定灯且修订号未变时缓存命中 |
| 8. 粒子特效触发 | `BlockAnimationEngine.applyEffectsSafe` / `ActorAnimationEventEffects` -> `BlockParticleBudget` | 渲染线程 | 每活跃块 / 每事件 | 是 | 是（预算计数/门控态） | `allowsParticles()`、辅助 Pass 零消耗 |
| 9. 摄像机与景深 | `CameraTrackSampler` -> `WholeContainerCameraShake` -> `CameraDepthOfField.render` | 渲染线程 | 每主世界渲染 | 是 | 是（DoF GPU 生命周期） | 辅助 Pass / Iris / 非时间线接管早退 |
| 10. ImGui 编辑器 | `DirectorScreen.render` -> `DialogManager.renderDialogs` | 渲染线程 | 每 Frame | 读 | 仅 UI 状态 | 仅 `DirectorScreen` 打开；导出屏蔽诊断窗 |
| 11. 离线视频导出 | `VideoExportManager`（后台） + `VideoRenderPipeline.renderWorld`（渲染线程） | 后台 + 渲染线程 | 每导出帧 | 是（模拟时钟） | 是（离屏 FBO、预算会话） | 有界超时 + 取消立即退出 |
| 12. 辅助 Render Pass | `VideoRenderPipeline.auxiliaryPass()` | 渲染线程 | 仅导出辅助通道 | 是 | 禁止修改预算/DoF | `GameRendererMixin` 与 `BlockParticleBudget` 显式跳过 |

---

## 4. CPU 热点候选（源码证实）

1. **`G0-P2-01`（`F0-R04` 确认）— 粒子预算耗尽后的逐方块无效计算**：
   - `BlockAnimationEngine.java:638` 在 `renderLiveEffect` 为每个方块 × 每个启用特效分配 `new java.util.Random(...)`，而 6 种内建特效均忽略该参数（`Random ignored`），转而在各自 `render()` 中重新调用 `EffectPositionResolver.deterministicRandom(...)`、`new BlockStateParticleEffect(...)`、`resolveBlockBase(...)`，并进入 `for (int i = 0; i < count; i++)` 循环计算三角函数与随机数之后才调用 `BlockParticleBudget.acquire(world)`。
   - 5,000+ 方块容器启用 3 种 `CONTINUOUS` 特效时，2,048 预算耗尽后剩余 ~4,850 方块仍执行 ~14,550 次对象分配与三角函数循环。
2. **`G0-P2-02`（`DR-R03` 确认）— 含演员绑定灯光时缓存每 Tick 失效 + 嵌套扫描**：
   - `PointLightRuntime.java:83` 中 `boolean attachmentMayMove = cachedHasAttachments;` 导致只要场景存在任意 1 盏演员绑定灯光，即使时间线暂停且演员未动，每个 Client Tick（20 Hz）都会完整绕过增量缓存，重新执行 `LightTimelineSampler.sample(model, time)` 并对每盏绑定灯调用 `LightAttachments.resolve()` -> `ActorRuntimeController.poseFeedback()`（`L206` 执行 `O(T)` 轨道线性扫描）。
3. **`G0-P2-03` — `PointLightSampler.level()` 区块重建期每点 `O(L)` 重计算**：
   - `PointLightSampler.java:8-31` 在区块网格光照采样热路径上对全部活跃灯光执行 `O(L)` 遍历，每盏聚光灯在每个方块采样点重复计算 `Math.toRadians`、`Math.sin`、`Math.cos`、`Math.sqrt` 与 `Math.pow`。
4. **`G0-P3-01` — `EffectRuntimeGate.Key` 逐方块高频短生命周期对象分配**：
   - `BlockAnimationEngine.java:81` 每次查询 `ONE_SHOT` 门控均构造新 `new Key(scope, posLong, effectId)` 记录对象。
5. **`G0-P3-02` — `PointLightRuntime.hasLights()` 每次调用构造 Stream**：
   - `PointLightRuntime.java:51` 使用 `stream().anyMatch(...)`，可替换为零分配循环。

---

## 5. GPU 热点候选

1. **`G0-R01`（`F0-R01`）**：`CameraDepthOfField.render()` 在 1440p / 4K 下每帧执行全屏 `copyTextureToTexture` + 12-tap Vogel Disk 片元采样，真实 GPU 帧耗时待真机实测（计划 `G.3` 评估）。
2. **`G0-R02`（`F0-R02`）**：4K 导出结束及关闭景深 3 秒后 `colorCopy`（~31.64 MiB 理论 RGBA8）真实 VRAM 回收需真机图形诊断工具确认（计划 `G.3`）。
3. **`G0-R03`**：64–128 盏动态灯光高频移动触发的 Sodium / Vanilla 区块网格重建吞吐与帧时间尖刺（P95/P99）需真机实测（计划 `G.2` / `G.4`）。

---

## 6. 容器性能审查（`G0-B`）

- **动画引擎**：`BlockAnimationEngine` 已使用 `ThreadLocal` 复用 `TRANSFORM_PARAMS` 与 `TRANSFORM_RANDOM`，且非播放/拖动预览走 `samplePreview` 不触发粒子；已完成方块在 `INSTANT` 及终态直接返回 `transform = null`（identity），避免额外矩阵计算。
- **粒子热点**：确认 `G0-P2-01`（预算耗尽后未提前跳过昂贵的粒子参数/对象构造，且 `renderLiveEffect` 分配被忽略的 `Random`）。后续 `G.1` 优化时须先更新 `PerBlockEffectTrigger` / `EffectRuntimeGate` 游标状态，再检查预算，严禁粗暴跳过动画循环或破坏 `ONE_SHOT` 消费语义。
- **真实/虚拟方块交接**：本轮仅审查保护基线（`HandoffWindowManager`、建造完成交接、拆除清除、跨区块可见性），零改动，保持受保护回归状态。

---

## 7. 演员性能审查（`G0-C`）

- **已有良好基础**：`ActorRuntimeController` 已具备 Phase 2.8-G.3.3 的帧级 `O(1)` 归属缓存（`currentFrameOwners`、`currentFrameActiveTracksByActor`）、多维度修订号缓存早退，以及默认关闭的 `ActorPerformanceMetrics`。
- **规模化瓶颈（64–128 演员）**：外部调用 `poseFeedback(source, actorId)`（尤其是 `LightAttachments.resolve`）不经过帧级 `currentFrameOwners`，每次均执行 `ActorTrackOwnership.resolveOwnerTrack` 线性扫描；建议在 `G.2` 复用已有缓存映射。

---

## 8. 灯光性能审查（`G0-D`）

- **已有良好基础**：`PointLightRuntime` 已实现无绑定灯时的修订号增量缓存、`LightTerrainRefresh` 合并更新、以及 Sodium 视距裁剪后的 `scheduleSodiumSections`。
- **确认瓶颈（`DR-R03`）**：`G0-P2-02`（绑定灯光存在时每 Tick 全量绕过缓存）与 `G0-P2-03`（`PointLightSampler` 聚光灯三角函数与 `Math.pow` 逐点重复计算），均归属 `G.2` 针对性优化，不减少有效灯光数量。

---

## 9. 景深及资源生命周期审查（`G0-E`）

- 已核实 `CameraDepthOfField` + `CameraDepthOfFieldLifecycle`：
  - 按需创建、同分辨率复用、分辨率变化 `resize`、Lens UBO 脏检测（参数未变 0 上传）、3.0 秒空闲释放、Iris 立即释放、关闭 Director/断连/导出结束/取消导出均在渲染线程安全释放；
  - 辅助 Pass 在 `GameRendererMixin.java:92` 显式跳过；
  - `CameraDepthOfField.diagnostics()` 已直接接入本轮 `DirectorPerformanceDiagnostics`，可在真机实时观测 `create / resize / release / ubo` 次数与当前分辨率。

---

## 10. 性能诊断工具说明（`G0-F`）

- **核心类**：[DirectorPerformanceDiagnostics.java](file:///d:/development/DC/director/src/main/java/com/director/client/debug/DirectorPerformanceDiagnostics.java)
  - **默认关闭**：`enabled = false`，关闭时全部采样入口仅为单次 `volatile boolean` 判断（零 `System.nanoTime()`、零分配、零排序、零日志）。
  - **固定容量环形缓冲**：120 帧 `long[]` 原始数组，仅在 `snapshot()` 被调用时对预分配 `scratchSort` 排序计算 `avg / P95 / P99 / FPS`（UI 限频 4 Hz 刷新）。
  - **指标覆盖**：帧率/帧耗时（avg/P95/P99）、活跃演员/灯光/容器数、粒子请求/通过/拒绝数（接入 `BlockParticleBudget`）、CPU 分段耗时、Java Heap（明确标注非实测 VRAM）与 DoF GPU 资源对象状态/计数。
- **UI 入口**：帮助菜单 →「性能诊断 / Performance Diagnostics」（[MenuBarPanel.java](file:///d:/development/DC/director/src/main/java/com/director/ui/panels/MenuBarPanel.java)），弹出紧凑不可停靠浮动窗口 [PerformanceDiagnosticsDialog.java](file:///d:/development/DC/director/src/main/java/com/director/ui/dialogs/PerformanceDiagnosticsDialog.java)，**视频导出期间强制隐藏**，关闭窗口自动停用采集，不触发 Dirty/Undo/持久化。

---

## 11. 标准压力测试方案（`G0-G`）

| 场景 | 规模与配置 | 当前状态 |
| --- | --- | --- |
| **S0 基础场景** | 空场景对比 Director 开/关 | **待用户真机测试** |
| **S1 容器压力** | 1,000 / 5,000 / 20,000 方块，无特效 vs 3 种连续特效 | 1,000 / 5,000 方块采样已完成**自动化无头模拟**；完整渲染与 20k 方块**待用户真机测试** |
| **S2 演员压力** | 8 / 32 / 64 / 128 演员，行走/动作/注视/道具/FOLLOW | 既有 `ActorPerformanceMetrics` 单元测试覆盖；真机渲染**待用户真机测试** |
| **S3 灯光压力** | 16 / 32 / 64 / 128 灯光 + 60+ 演员绑定灯光 | 128 灯光采样已完成**自动化无头模拟**；区块重建与真机帧率**待用户真机测试** |
| **S4 景深压力** | 1080p / 1440p / 4K 开关与连续拉焦 | 生命周期状态机已自动化验证；真实 GPU FPS/VRAM **待用户真机测试** |
| **S5 综合创作压力** | 大型建造+拆除+多演员+动态灯光+震动+3D碎屑+景深+环境 | 跨模块逻辑已自动化验证；完整真机帧率**待用户真机测试** |
| **S6 视频导出压力** | 1080p/4K 连续导出、中途取消、重导与恢复编辑 | 导出预算/取消恢复已自动化验证；真实编码耗时与显存**待用户真机测试** |

---

## 12. 实际测量结果及环境限制

- **环境限制**：本轮运行于 Windows 无头 Gradle JUnit 环境，**未获取**真实客户端 OpenGL 帧率（FPS）、GPU 渲染耗时、真实显存占用（VRAM）或 FFmpeg 4K 实机导出耗时；绝不以 Java 堆内存冒充 VRAM，绝不编造实机 FPS。
- **已实际运行的无头验证**：
  - `Phase210G0ShakeAndDiagnosticsTest.headlessCpuMicroBenchmarksForContainersAndLightsCompleteCleanly`（S1 1k/5k 方块采样 + S3 128 灯光时间线与空间采样）正常运行通过。
  - `DirectorPerformanceDiagnostics` 120 帧环形缓冲 wrap-around 及 P95/P99 计算精度验证通过。

---

## 13. F.R 补充测试结果（`G0-H`）

全部 3 项 F.R 覆盖缺口均已补齐并通过：
1. **H.1（`Phase210G0ShakeAndDiagnosticsTest.activeWholeContainerCameraShakeMovesPoseWhilePreservingDoFAndKeyframes`）**：构造带真实绑定容器 UUID 的整体容器片段，验证触发窗口内摄像机位姿**确实发生非零偏移**，同时 `fov / nearPlane / farPlane / depthOfFieldEnabled / focusDistance / aperture` 与原始 `CameraKeyframe` 100% 不变，震动结束后精确恢复基础采样。
2. **H.2（`Phase210G0BudgetAndDebrisTest.exportBudgetActualConsumptionAuxiliaryZeroCostWindowResetAndIsolation`）**：直接调用 `BlockParticleBudget.acquireObject(...)`，验证辅助 Pass 消耗 **0** 预算、主 Pass 精确消耗 **2048** 并拒绝第 2049 次请求、同 50ms 窗口不重置、跨 50ms 窗口恢复全额预算、与实时预览隔离且结束后零残留，同时验证 `DirectorPerformanceDiagnostics` 正确记录通过/拒绝数。
3. **H.3（`Phase210G0BudgetAndDebrisTest.wholeContainer3dDebrisPerShardFieldsAreDeterministicAcrossTimeAndRewind`）**：逐一比对每个 `ShardPose` 的 `sourcePos / x / y / z / rotX / rotY / rotZ / scale`，验证不同时间点物理位移变化、窗口前后为空无残留、倒回同一时间点逐位一致。

---

## 14. P0 / P1 / P2 / P3 / R 问题清单（`G0-I`）

| 编号 | 级别 | 文件与位置 | 触发条件与源码证据 | 影响范围 | 建议方案与回归风险 | 计划阶段 |
| --- | --- | --- | --- | --- | --- | --- |
| **G0-P2-01** | **P2** | `BlockAnimationEngine.java:638`；`core/animation/effect/impl/*Effect.java` | 5,000+ 方块多 `CONTINUOUS` 特效：预算耗尽后仍分配 `Random`/`BlockStateParticleEffect`/`Vec3d` 并跑三角函数循环 | 大型容器建造/拆除 CPU 帧耗时 | 消除 `renderLiveEffect` 废弃 `Random`；在 `IBlockEffect.render` 入口增加预算可用快速检查（不跳过上游游标更新）。视觉风险极低 | **G.1** |
| **G0-P2-02** | **P2** | `PointLightRuntime.java:83-109`；`LightAttachments.java:30`；`ActorRuntimeController.java:206` | 含 1+ 演员绑定灯光时 `attachmentMayMove=true` 每 Tick 全量重采样并对每盏灯做 `O(T)` 轨道扫描 | 60+ 演员绑定灯光场景（`DR-R03`） | 仅重解析动态绑定灯并缓存演员变换/归属索引，静态灯与未移动绑定灯复用快照。视觉风险低 | **G.2** |
| **G0-P2-03** | **P2** | `PointLightSampler.java:8-31` | 64–128 灯光触发区块光照重建：每采样点 `O(L)` 重算聚光灯 `sin/cos/sqrt/pow` | 大量动态灯光区块重建 CPU 耗时 | 预计算聚光灯单位朝向向量与内外锥角余弦、区块边界粗剔除。视觉风险低（需保持数学等价） | **G.2** |
| **G0-P3-01** | **P3** | `BlockAnimationEngine.java:81` | 大型容器 `ONE_SHOT` 特效每块每次查询分配 `new Key(...)` | 轻微 GC 压力 | 改用无装箱嵌套映射或复用键对象 | **G.1** |
| **G0-P3-02** | **P3** | `PointLightRuntime.java:51` | `hasLights()` 每次调用构造 `Stream` | 微小 GC 分配 | 改为简单 `for` 循环 | **G.2** |
| **G0-R01** | **R** | `CameraDepthOfField.java` / `camera_dof.fsh` | 1440p / 4K 景深开启帧率开销（`F0-R01`） | 高分辨率预览与导出 | 真机实测后再决定是否需要优化 | **G.3** |
| **G0-R02** | **R** | `CameraDepthOfField.java` / `VideoRenderPipeline.java` | 4K 导出与关闭景深后真实 VRAM 回收（`F0-R02`） | 长时间多分辨率导出 | 真机图形工具验证释放曲线 | **G.3** |
| **G0-R03** | **R** | `PointLightRuntime.java` / Sodium / Iris | Vanilla、Sodium、Iris+BSL 多环境动态灯光与景深协同 | 渲染兼容性与帧稳态 | 跨渲染后端矩阵真机实测 | **G.4** |

> 注：本轮未发现新的 P0 或 P1 阻塞缺陷。

---

## 15. 实际修改文件及原因

### 生产代码（8 个文件，含 2 新增、6 修改）
1. **[新增]** `src/main/java/com/director/client/debug/DirectorPerformanceDiagnostics.java` — 默认关闭、固定 120 帧环形缓冲的性能诊断核心
2. **[新增]** `src/main/java/com/director/ui/dialogs/PerformanceDiagnosticsDialog.java` — 紧凑不可停靠浮动诊断窗（导出强制隐藏、关闭即停用）
3. `src/main/java/com/director/core/animation/effect/BlockParticleBudget.java` — 启用诊断时记录粒子请求/通过/拒绝计数（关闭时单次 volatile 判断）
4. `src/main/java/com/director/mixin/GameRendererMixin.java` — 启用诊断且非辅助 Pass 时在 `onRenderWorldTail` 记录帧边界
5. `src/main/java/com/director/ui/commands/HelpCommands.java` — 增加 `togglePerformanceDiagnostics()` 与 `isPerformanceDiagnosticsOpen()` 接口方法
6. `src/main/java/com/director/ui/commands/impl/HelpCommandsImpl.java` — 转发至 `DialogManager`
7. `src/main/java/com/director/ui/dialogs/DialogManager.java` — 管理并渲染 `PerformanceDiagnosticsDialog`
8. `src/main/java/com/director/ui/panels/MenuBarPanel.java` — 在帮助菜单中提供「性能诊断」开关条目

### 国际化资源（2 个文件，仅暂存 G.0 hunk）
9. `src/main/resources/assets/director/lang/en_us.json` — 新增 13 条性能诊断英文词条
10. `src/main/resources/assets/director/lang/zh_cn.json` — 新增 13 条性能诊断中文词条

### 自动化测试（2 个文件，均为新增）
11. **[新增]** `src/test/java/com/director/core/animation/effect/Phase210G0BudgetAndDebrisTest.java` — 补齐 H.2 与 H.3（2 项测试）
12. **[新增]** `src/test/java/com/director/core/animation/Phase210G0ShakeAndDiagnosticsTest.java` — 补齐 H.1、诊断工具验证与 S1/S3 无头 CPU 基准（3 项测试）

### 交付文档（1 个文件）
13. **[新增]** `docs/reviews/PHASE_2.10-G.0_DELIVERY_REPORT.md` — 本 18 节审查与交付报告

---

## 16. 全量测试及构建结果

执行命令：`.\gradlew.bat --no-daemon test remapJar`

| 指标 | F.R 基线（`aa57347d`） | 本次实测（G.0，含工作区本地测试） | 说明 |
| --- | --- | --- | --- |
| 测试套件数（XML 统计） | 617 | **624** | 含 G.0 新增 **+2 套件**（另含工作区未提交的本地体素/方块库测试） |
| 总测试数 | 4,310 | **4,362** | 含 G.0 新增 **+5 测试**（`Phase210G0BudgetAndDebrisTest` 2/2 + `Phase210G0ShakeAndDiagnosticsTest` 3/3） |
| 通过数 | 4,306 | **4,358** | 0 失败、0 错误 |
| 跳过数 | 4 | **4** | 既有环境依赖跳过 |
| 构建状态与耗时 | SUCCESS（2m 20s） | **BUILD SUCCESSFUL（2m 24s）** | 通过 |
| 构建产物 | `21.80 MiB` | `22,993,318 bytes`（`21.93 MiB`） | `build/libs/director-1.0.0.jar` |

---

## 17. G.1 至 G.R 的建议实施顺序

1. **G.1（大型容器与粒子特效优化）**：落地 `G0-P2-01`（预算耗尽后早退避免无用分配与三角函数循环、删除被忽略的 `Random`）与 `G0-P3-01`（`EffectRuntimeGate` 零装箱优化），严守事件游标与方块交接契约。
2. **G.2（演员与动态灯光优化）**：落地 `G0-P2-02`（分离绑定灯增量更新与演员归属 O(1) 复用）、`G0-P2-03`（聚光灯预计算向量/余弦 + 区块边界粗剔除）与 `G0-P3-02`。
3. **G.3（景深、GPU 资源与高分辨率导出）**：基于真机 1080p/1440p/4K 实测结果评估 `G0-R01` 与 `G0-R02`，仅针对证实的瓶颈做最小优化。
4. **G.4（Vanilla / Sodium / Iris 渲染兼容性矩阵）**：真机逐项核验三种后端下灯光、景深、虚拟方块交接与导出画面。
5. **G.5（长时运行、内存与资源生命周期）**：验证长时多工程切换、连续导出与取消后的堆内存和 GPU 对象稳态。
6. **G.R（综合压力与最终回归验收）**：合并执行 S0–S6 压力场景与 F.R 遗留的真机验收项，完成 Phase 2.10-G 冻结。

---

## 18. 真机验收清单

- `[未确认]` Director 正常打开与关闭
- `[未确认]` 性能诊断功能可以开启与关闭
- `[未确认]` 诊断界面不会明显影响正常编辑
- `[未确认]` 播放及拖动时间线正常
- `[未确认]` 大型容器动画没有出现新的视觉异常
- `[未确认]` 演员、灯光、摄像机及景深正常
- `[未确认]` 视频导出不包含性能诊断界面
- `[未确认]` 关闭诊断后没有明显额外性能开销

> 本轮按约定在此停止，等待代码审查与真机反馈，暂不进入 Phase 2.10-G.1。
