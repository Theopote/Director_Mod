# Director Mod — Phase 2.10-G.2 交付报告
## 演员与灯光运行时性能优化（Actor & Lighting Runtime Performance Optimization）

---

## 1. 优化前基线 HEAD 与阶段状态

| 项目 | 值 |
|---|---|
| 阶段 | **Phase 2.10-G.2**（Actor & Lighting Runtime Performance Optimization） |
| 仓库 | `https://github.com/Theopote/Director_Mod` |
| 分支 | `main` |
| 优化前基线 HEAD | `d1682a7008df36b863b876dae99209f957cd59e8`（Phase 2.10-G.1，真机验收 21/21 全部通过，已标记 `PASS / SOFT FROZEN`） |
| 本轮结论 | 生产优化、行为回归测试、7 轮 Headless CPU A/B 基准与全量构建全部通过，待真机验收 |

---

## 2. 实际源码热点及调用链（`G2-A`）

完整调用链：
`END_CLIENT_TICK (20 Hz)` → `PointLightRuntime.update(model)` → `evaluateLightsIncremental(...)` → `LightTimelineSampler.sample(model, time)` → `LightAttachments.resolve(model, light)` → `ActorRuntimeController.poseFeedback(model, target)` → `LightTerrainRefresh.request(...)` → `LightBuildSnapshots` → 区块网格重建 / 实体渲染 / 离线导出调用 `PointLightRuntime.sample(...)` → `PointLightSampler.packed(...)` / `PointLightSampler.level(...)` → `LightGeometry.distanceSquared(...)`。

源码核实确认以下热点：
1. **`G0-P2-02`（含演员绑定灯光时缓存每 Tick 失效 + 嵌套 `O(T)` 轨道扫描）**：
   - `PointLightRuntime.java:84` 原有 `boolean attachmentMayMove = cachedHasAttachments;`，只要场景存在任意 1 盏绑定灯光，即使时间线暂停且演员/摄像机静止，每个 Tick 都会完全绕过缓存，重新执行 `LightTimelineSampler.sample` 并逐灯调用 `LightAttachments.resolve`。
   - `ActorRuntimeController.poseFeedback(source, actorId)` 每次均调用 `ActorTrackOwnership.resolveOwnerTrack(...)` 对全部轨道线性扫描 `O(T)`；当 60 盏灯光绑定同一演员时，每 Tick 执行 60 次全轨道扫描与 60 次重复姿态查询。
   - `LightAttachments.transform(...)` 对 `LINE` 灯光在锚点循环内重复计算 `sin/cos` 且每次调用 `withAnchor(i, ...)` 造成 `O(A^2)` 复制分配。
2. **`G0-P2-03`（`PointLightSampler` / `LightGeometry` 空间采样循环内重复数学运算）**：
   - `PointLightSampler.level(...)` 在区块重建期每个采样点（每 16×16×16 区块段 4,096 个方块）对全部灯光执行 `O(L)` 遍历，每盏聚光灯每点重复计算 `Math.toRadians`、`sin`、`cos`、内外锥角余弦；每盏 `AREA` 灯光每点重复计算旋转基底 `sin/cos`；每盏 `LINE` 灯光每点重复计算线段向量差与长度平方。
3. **`G0-P3-02`（高频查询与临时对象分配）**：
   - `PointLightRuntime.hasLights()` 每次调用构造 `Stream`；`LightTimelineSampler.activeClips()` 使用 `tracks.stream().anyMatch(...)` 并在无灯场景仍分配 `LinkedHashMap`；`TimelineModel.getPointLight(UUID)` 使用 `Stream` 查找；`PointLightRuntime.scheduleSodiumSections()` 使用 `HashSet<Long>` 导致大量 `Long` 装箱。

---

## 3. 修改文件清单

### 生产代码（11 个文件：10 修改 + 1 新增）

| 文件 | 修改内容与原因 |
|---|---|
| `src/main/java/com/director/lighting/PreparedLightSnapshot.java` **[新增]** | 不可变、线程安全的空间采样快照，一次性预过滤 `enabled && brightness > 0` 活跃灯光，并预计算 `rangeSq`、`invRange`、保守 AABB、聚光灯单位方向与内外锥角余弦、`AREA` 旋转基底、`LINE` 线段扁平原始数组与 `invDen`。 |
| `src/main/java/com/director/lighting/PointLightSampler.java` | 新增 `prepare(List<PointLight>)` 与 `PreparedLightSnapshot` 重载的 `level(...)` / `packed(...)`（空灯光直接返回 `vanilla`，AABB 6 次比较快速剔除，`falloff==1/2` 精确快速路径，诊断启用时记录 `lightSpatialSamples`）。保留原有 `List<PointLight>` 公开 API 不变。 |
| `src/main/java/com/director/lighting/LightBuildSnapshots.java` | `Epoch` 与 `ThreadLocal` 固定快照升级为持有 `PreparedLightSnapshot`，提供 `samplingPrepared(...)` / `publishPrepared(...)`，与原有 `lights()` / `sampling(...)` 100% 兼容。 |
| `src/main/java/com/director/lighting/LightTerrainRefresh.java` | 持有 `volatile PreparedLightSnapshot requested`，仅在灯光列表实际变化时构建新快照，避免无变化帧重复预计算。 |
| `src/main/java/com/director/lighting/PointLightRuntime.java` | 实现双阶段增量缓存（Stage 1 时间线采样缓存 + Stage 2 每 Pass 去重绑定姿态解析与精确按位变更检测）；`hasLights()` 改为 `O(1)` 布尔读取；`sample(...)` 走 `PreparedLightSnapshot`；`scheduleSodiumSections` 改用 `LongOpenHashSet`；接入真实诊断指标与 `clear()` 完整释放。 |
| `src/main/java/com/director/lighting/LightAttachments.java` | 新增 `ResolvedPose`（精确 `Double.doubleToLongBits` / `Float.floatToIntBits` 比较，零取整/零阈值）、`PoseResolver` 接口；`transform(...)` 提升 `cos/sin` 并将 `LINE` 锚点变换由 `O(A^2)` 优化为 `O(A)` 单次构造。 |
| `src/main/java/com/director/actor/runtime/ActorRuntimeController.java` | 新增 `(source, timeBits, editRevision)` 键控的 `O(1)` 演员归属缓存 `cachedOwnerByActor`，复用 `update(windows)` 已有 `owners` 并在 `bind` / `releaseWorldResources` / `rebuildRuntimes` 中精确失效，消除 `poseFeedback` 高频 `O(T)` 轨道线性扫描。 |
| `src/main/java/com/director/lighting/LightTimelineSampler.java` | `activeClips` 消除 `.stream().anyMatch(...)`，无可见灯光轨道时直接返回 `List.of()`（零 `LinkedHashMap` 分配）。 |
| `src/main/java/com/director/timeline/model/TimelineModel.java` | `getPointLight(UUID)` 消除热路径 `Stream` 分配，改为零分配 `for` 循环。 |
| `src/main/java/com/director/client/debug/DirectorPerformanceDiagnostics.java` | 接入真实指标：`attachedLights`、`actorPoseSamples`、`actorPoseReuses`、`lightTransformUpdates`、`lightCacheRebuilds`、`lightSpatialSamples`（诊断关闭时零开销）。 |
| `src/main/java/com/director/ui/dialogs/PerformanceDiagnosticsDialog.java` | 紧凑展示一行真实灯光绑定与采样诊断计数。 |

### 自动化测试（2 个新增测试套件）

| 文件 | 覆盖范围 |
|---|---|
| `src/test/java/com/director/lighting/Phase210G2ActorBoundLightingCacheTest.java` | 覆盖 `G2-G` 全部缓存、多灯绑定单/多演员、静止复用、1-ULP 移动即时失效、旋转与线灯变换等价、参数修改、解绑/重绑、演员删除/恢复、正反向/随机跳转、工程/世界/导出上下文隔离、诊断计数与 `clear()` 释放。 |
| `src/test/java/com/director/lighting/Phase210G2SpatialMathAndBenchmarkTest.java` | 覆盖 4 种灯光 + 退化边界值数值等价验证、多灯叠加等价、空场景快退，以及 `G2-H` 7 轮 Headless CPU A/B 压力基准测试。 |

---

## 4. 缓存设计及失效规则（`G2-B` / `G2-C`）

1. **双阶段分离缓存（`PointLightRuntime.evaluateLightsIncremental`）**：
   - **Stage 1（时间线灯光采样缓存 `cachedSampledLights`）**：依赖精确键 `(model == cachedModel, timeBits, projectRev, lightRev, !lightModelDirty, worldGen)`。不含演员实时实体坐标，因此暂停期间或仅演员移动时无需重跑 `LightTimelineSampler.sample`。
   - **Stage 2（每 Pass 绑定姿态去重与按位变更检测 `cachedAttachmentPoses`）**：
     - 同一 Pass 内每个唯一 `target` UUID（演员或 `CAMERA`）**最多解析一次**姿态，多盏灯光绑定同一演员直接复用本次解析结果。
     - 与上一 Pass 的 `cachedAttachmentPoses` 进行**精确按位比较**（`Double.doubleToLongBits` + `Float.floatToIntBits`，绝不做位置/旋转取整或阈值过滤），同时校验 `useExportCoverage == cachedExportCoverage`（严格隔离 Preview 与 Export / Program Preview 上下文）。
     - 若 Stage 1 命中且全部唯一绑定目标姿态逐比特未变，直接返回 `cachedResolvedLights`（0 次 `transform`、0 次 `PreparedLightSnapshot` 重建）。任意 1-ULP 位移、旋转、出现/消失、类型切换、参数编辑、解绑/重绑、Undo/Redo、世界/工程切换均立即失效重建。
2. **演员归属 `O(1)` 缓存（`ActorRuntimeController`）**：
   - 按精确 `(source, timeBits, editRevision)` 复用 `ActorTrackOwnership.resolveOwnersAt` 映射，在 `bind`、`rebuildRuntimes`、`releaseWorldResources` 立即清空，避免 60+ 绑定灯每 Tick 嵌套扫描全部轨道。
3. **内存边界与防泄漏**：
   - `cachedAttachmentPoses` 仅保留当前活跃绑定目标（按当前场景唯一绑定目标数严格有界）；`PointLightRuntime.clear()` 与世界切换时立即解绑 `TimelineModel` 监听器并清空所有快照引用，绝不持有已卸载世界或工程。

---

## 5. 数学优化与视觉等价证明（`G2-D`）

- `PreparedLightSnapshot.PreparedLight` 将以下与采样点 `(x, y, z)` 无关的量移出循环：
  - `rangeSq = range * range`、`invRange = 1.0 / range`
  - 精确保守 AABB `[minX..maxX, minY..maxY, minZ..maxZ]`（覆盖点光、线灯全锚点、面光旋转四角再外扩 `range`）
  - 聚光灯单位方向 `(sinY*cosP, -sinP, cosY*cosP)`、`outerCos`、`innerCos`、`invConeSpan`（处理 `lenSq < 1e-16`、`softness=0/1`、`innerCos <= outerCos` 边界，无 `NaN`/`Infinity`）
  - `AREA` 旋转基底 `(cosY, sinY, cosP, sinP, halfWidth, halfHeight)`
  - `LINE` 扁平原始数组 `(segAx/y/z, segVx/y/z, segInvDen)`（退化零长线段 `den < 1e-12` 映射 `invDen = 0` → `t = 0`）
  - `falloff == 1.0f` 直接使用 `u`，`falloff == 2.0f` 使用 `u * u`，其余保持精确 `Math.pow(u, falloff)`，不做任何低精度近似。
- **实测数值等价结果**（`Phase210G2SpatialMathAndBenchmarkTest`）：
  - 36 盏混合灯光（POINT / SPOTLIGHT / LINE 含退化零长段 / AREA 任意旋转 + 禁用/零亮度/硬边/软边/最小范围边界）× 2,036 个采样点（含全部光源原点与 2,000 个随机 3D 网格点）：
  - **最大绝对浮点误差**：**`5.884e-15`**（IEEE-754 机器精度量级）
  - **打包 Minecraft 光照值差异**：**`0 / 2,036`**（100% 逐位一致）

---

## 6. A/B 性能测试数据（`G2-H`，7 轮中位数与波动范围）

> **重要说明**：以下数据来自 Windows 无头 JUnit 环境下的 **Headless CPU 微基准测试**（3 轮 JVM 预热 + 7 轮正式测量，报告中位数及 `[min..max]` 范围），**不等同于真实 Minecraft 客户端 GPU FPS 或显存占用**。

### 6.1 空间光照采样（每轮 4,096 个方块采样点 = 1 个完整 16×16×16 区块段）

| 灯光数量 | Legacy 中位数 (ms) | Legacy 范围 `[min..max]` | Optimized 中位数 (ms) | Optimized 范围 `[min..max]` | 相对提速 | 4096 点总和误差 |
|---:|---:|---|---:|---|---:|---:|
| 0 | 0.102 | `[0.101..0.136]` | 0.097 | `[0.095..0.136]` | 1.05x | `0.000e+00` |
| 16 | 1.669 | `[1.510..2.074]` | 0.492 | `[0.386..0.569]` | **3.39x** | `7.276e-12` |
| 32 | 2.950 | `[2.927..8.574]` | 0.702 | `[0.691..1.653]` | **4.20x** | `0.000e+00` |
| 60 | 5.616 | `[5.599..5.664]` | 1.240 | `[1.237..1.241]` | **4.53x** | `0.000e+00` |
| 128 | 12.875 | `[12.821..17.565]` | 3.234 | `[3.225..3.244]` | **3.98x** | `0.000e+00` |

### 6.2 演员绑定灯光求值（每轮 60 Ticks，承接 `DR-R03`）

| 场景 | Legacy 中位数 (ms) | Legacy 范围 `[min..max]` | Optimized 中位数 (ms) | Optimized 范围 `[min..max]` | Opt 姿态解析数（Legacy=3600） | Opt 变换数（Legacy=3600） | Opt 缓存重建数（Legacy=60） |
|---|---:|---|---:|---|---:|---:|---:|
| 60L → 1A（暂停静止） | 0.944 | `[0.925..2.847]` | **0.073** | `[0.058..0.156]` | **60**（降 60x） | **60**（降 60x） | **1**（降 60x） |
| 60L → 1A（持续运动） | 0.947 | `[0.934..2.112]` | **0.843** | `[0.795..1.381]` | **60**（降 60x） | 3,600 | 60 |
| 60L → 8A（持续运动） | 1.101 | `[0.633..1.947]` | **1.018** | `[0.481..1.340]` | **480**（降 7.5x） | 3,600 | 60 |
| 60L → 32A（持续运动） | 1.777 | `[0.670..1.860]` | **0.950** | `[0.561..2.598]` | **1,920**（降 1.88x） | 3,600 | 60 |
| 60L → 64A（持续运动） | 0.801 | `[0.749..2.188]` | **0.577** | `[0.560..0.865]` | 3,600 | 3,600 | 60 |

> 注：上述基准中 `PoseResolver` 为内存 `HashMap` 模拟，因此运动态单次解析本身极轻；在真实客户端运行时，每次 `poseFeedback` 原本还附带 `O(T)` 全轨道扫描，叠加 `ActorRuntimeController` 的 `O(1)` 归属缓存后，高演员数场景的实际 CPU 节省会更显著。

---

## 7. 自动化测试及构建结果

执行命令：`.\gradlew.bat --no-daemon test remapJar`

| 指标 | 实测结果 |
|---|---|
| 测试套件总数 | **634** |
| 测试用例总数 | **4,406** |
| 通过 | **4,402** |
| 失败 / 错误 | **0 / 0** |
| 跳过 | **4**（既有环境依赖跳过） |
| G.2 新增测试 | **5**（`Phase210G2ActorBoundLightingCacheTest`: 3，`Phase210G2SpatialMathAndBenchmarkTest`: 2） |
| 构建状态与耗时 | **BUILD SUCCESSFUL**（`2m 12s`） |
| 构建产物 | `build/libs/director-1.0.0.jar` — **23,108,765 bytes (22.04 MiB)** |

> 回归记录：首轮全量测试捕获 `PointLightRuntimeIncrementalTest` 对 `logicalSampleCount()` 的既有断言，通过拆分 `timelineSampleCount()` 与保持 `logicalSampleCount()` 语义解决（未修改任何既有测试）。另记录 `Phase2742C1R1HandoffConcurrencyTest` 在并发高负载下出现 1 次偶发时序波动，单独复测与二次全量构建均 100% 通过。

---

## 8. 未解决问题及风险

- 本轮未引入空间分桶/空间索引（AABB 预剔除 + 预计算常数已将 60–128 灯光单区块段 CPU 采样降至 `1.24–3.23 ms`，暂无需高风险空间网格重构）。
- 64–128 盏动态灯光高频移动触发的 Vanilla/Sodium 区块重建吞吐与帧时间尖峰（`G0-R03`）留待 **G.4** 多渲染后端矩阵验证。
- 高分辨率景深 GPU 耗时与显存回收（`G0-R01` / `G0-R02`）留待 **G.3**，本轮未触碰景深渲染策略。

---

## 9. 真机验收清单

```text
Phase 2.10-G.2 真机验收结果

演员绑定灯光与缓存行为
[未确认] 多盏灯光绑定同一演员，暂停状态下无重复闪烁或无意义区块重建
[未确认] 演员移动、旋转时，绑定的点光/聚光/线灯/面光源实时跟随，无延迟、抖动或漂移
[未确认] 暂停状态下编辑演员位置或灯光参数，灯光位置与亮度立即更新
[未确认] 解绑、重新绑定其他演员、删除演员及 Undo/Redo 恢复均准确无残留
[未确认] 正向播放、反向拖动、随机跳转时间线，灯光效果确定一致

四种灯光视觉等价与性能
[未确认] 点光源、聚光灯（含柔边与张角动画）、线形灯光、面光源光照范围与衰减无视觉变化
[未确认] 多灯光（32～60+ 盏）叠加混合场景播放流畅，无明显卡顿加剧
[未确认] 性能诊断面板开启后可见 Lights: bound / pose (reuse) / rebuild / spatial 实时计数，关闭后零明显开销

上下文隔离与回归保护
[未确认] 切换工程、切换世界/维度、关闭重开 Director 无旧灯光残留
[未确认] 实时预览与离线视频导出（含摄像机/演员绑定灯光）画面一致
[未确认] G.1 容器粒子、真实/虚拟方块交接、演员动作/持物/注视、景深、体素图形与选区替换无回归
```

---

## 10. Phase 2.10-G.3 建议

待 Phase 2.10-G.2 真机验收通过后，进入 **Phase 2.10-G.3 — 景深 GPU 性能与显存生命周期优化**：
1. 基于 1080p / 1440p / 4K 真机实测评估 `CameraDepthOfField`（`G0-R01`）与 4K 导出后 GPU 纹理释放曲线（`G0-R02`）。
2. 在不降低景深视觉质量前提下，针对实测证实的 GPU 热点与高分辨率导出显存峰值实施最小化优化。
