# Phase 2.8-G.1 性能审计与基线报告

- **阶段**: Phase 2.8-G.1 — 演员系统性能审计、压力测试与基线建立
- **开发基准**: `b5b60c3a52f2008a61845b7baf8ef130680c8b02`
- **阶段边界**: 仅完成审计、轻量级默认关闭统计、压力测试夹具、行为回归测试与 F.3 补丁小范围国际化收尾；**未进入 G.2**，未进行缓存/渲染/线程架构重构。

---

## 1. 实际审查的代码与完整求值调用链

已逐一审查：`ActorRuntime`、`ActorRuntimeController`、`ActorTrackSampleCache`、`BoundedTimeCache`、`ActorPoseEvaluator`、`ActorWorldPoseEvaluator`、`ActorPropTimelineSampler`、`ActorPropRuntime`、`ActorPropPreviewVisual`、`ActorPreviewResources`、`ActorRuntimeDiagnostics`、`CustomModelResourceCache`、`EntityClipSampler`。

### 演员每帧求值与渲染完整链路
```
TimelinePanel / ExportPipeline
  └─ ActorRuntimeController.update(windows)
       ├─ frameDirty / gazeHot 快速门控（静止且无热点注视直接早退）
       ├─ ActorTrackOwnership.resolveOwnersAt(tracks, time)        [O(tracks)]
       ├─ TrackRuntime.update(time, windows)                       [每个活跃演员轨道]
       │    ├─ ActorTrackSampleCache.sampleClips(...)              [PlaybackEntry(1) / historicalClips(64 LRU)]
       │    │    └─ EntityClipSampler.samplePlayback / sampleAt / sampleSnapshot
       │    ├─ applyGroundRoute(...)                               [GroundRoute 缓存按 revision]
       │    ├─ ActorRelationTimeResolver.resolveInto(...)          [FOLLOW / MIRROR / PASS_OBJECT]
       │    ├─ applyRigProfile(...) → ActorPoseEvaluator.evaluate  [基础步态 + 预设层 + 骨骼层]
       │    └─ ActorTrackSampleCache.propSnapshot(...)             [PropEntry(1) 单项缓存]
       │         └─ ActorPropTimelineSampler.sampleTransforms(...) [eventsUpTo(5s horizon) + eventsInCurrentPresence + new Replay()]
       │              └─ ActorPropRuntime.sync(snapshot)           [按 Attachment.equals 避免重复 attach]
       │                   └─ RuntimeProp.update() → ActorPropPreviewVisual.sync(...) [DisplayEntity 同步]
       └─ ActorPosePass.run(activePassRuntimes)                    [MIRROR 姿态镜像 + 双手握持 IK + 自定义模型同步]
```

---

## 2. 已有性能机制

| 模块 | 已有机制 | 失效条件 / 上限 |
|---|---|---|
| `ActorRuntimeController.update` | `frameDirty` + `gazeHot` 顶层帧门控 | 仅时间/编辑/采样/路径/资产/外观任一 revision 变化或注视拖拽时重算 |
| `ActorTrackSampleCache` | `PlaybackEntry`（1 项）、`historicalClips`（64 LRU）、`historicalPoses`（64 LRU）、`absentPoses`（64 LRU）、`PropEntry`（1 项） | `ClipEpoch` / `PoseEpoch` |
| `ActorPropTimelineSampler` | 5 秒前瞻 `CompiledEvents` 缓存（ThreadLocal WeakHashMap，上限 256 轨） | `Epoch(trackRev, assetRev, builtinRev, propRev, pathRev, clockStyle)` |
| `ActorPropRuntime.sync` | 对比 `Attachment.equals`，未变时保留已有 `RuntimeProp` 不重建 | 槽位道具参数或 ID 变化 |
| `ActorRuntimeController` 皮肤/模型 | `ActorPreviewResources` 统一管理与 `releaseWorld()` / `retainActors()` | 世界切换、工程切换、演员移除 |

---

## 3. 已确认的性能瓶颈（均附真实测量证据）

### 瓶颈 B1（P1 · 最优先）：道具历史每帧从零重放（`ActorPropTimelineSampler` + `ActorTrackSampleCache`）
- **根因**：
  1. `ActorTrackSampleCache.props` 仅为单项 `PropEntry(time, epoch, snapshot)`，连续播放/拖动时时间每帧前进，缓存命中率为 **0%**。
  2. `ActorPropTimelineSampler.heldAt` 与 `sampleTransforms` 每次未命中均调用 `eventsInCurrentPresence(track, time, compiled.events)`，对 `0..time` 内**全部道具事件**逐条调用 `track.findSpawnClipAt(event.time)`（线性扫描轨道片段）并分配新 `ArrayList` + `List.copyOf`，随后创建全新 `new Replay()` 从 `cursor = 0` 重放所有事件（`CompiledEvents.replay` 虽保存但完全未被复用）。
  3. 实际复杂度：$O(E \cdot C + E)$ / 帧 / 演员（$E$ 为历史事件数，$C$ 为轨道片段数）。
- **实测证据（Task 03）**：单演员 1,000 个事件时，时间线 95% 处单次 `heldAt` 平均耗时从 10 事件的 `0.0374 ms` 上升至 `0.7454 ms`（**19.9× 退化**，P95 `0.9860 ms`，40 帧共重放 **38,120** 次事件）。

### 瓶颈 B2（P1）：全局缓存失效爆炸半径过大（`ActorTrackSampleCache`）
- **根因**：
  1. `PoseEpoch` 包含 `ActorTrack.globalSamplingRevision()`，导致编辑**演员 A** 的任意片段后，**全部无关系演员 B..N** 的 `historicalPoses`、`absentPoses` 与 `props` 100% 失效。
  2. `ClipEpoch` 包含 `AnimationAssetLibrary.getInstance().revision()`，注册或编辑一个**未被任何演员引用的独立动画资产**，导致场景中**全部演员**的 `clip`、`pose`、`prop` 缓存 100% 失效。
- **实测证据（Task 05，5 演员场景）**：
  - 修改演员 0 轨道 → 其余 4 名演员 `clipInv = 0`，`poseInv = 4`（100% 失效），`propMiss = 4`（100% 失效）。
  - 注册 1 个无关动画资产 → 全部 5 名演员 `clipInv = 5`、`poseInv = 5`、`propMiss = 5`（100% 失效）。

### 瓶颈 B3（P1 · 静态审查确认，真机渲染量待测）：`ActorPropPreviewVisual.sync()` 无脏检查与显隐销毁重建
- **根因**：
  - 每次调用 `sync(...)` 均无条件执行 `setItemDisplayContext(...)`、分配 2 个 `Vector3f` + 1 个 `Matrix4f` + 1 个 `AffineTransformation`，并调用 `entity.setPosition(...)` 与 `director$invokeSetTransformation(...)`，无变换未变早退。
  - 道具不可见时直接 `discard()` 销毁 `DisplayEntity`，恢复可见时重新 `create()` + `nextWorld.addEntity(entity)`。

---

## 4. 尚未确认的性能风险

- **`ActorRuntimeDiagnostics.report()`**：异常工程下（如 50+ 演员均缺资产）每次 `report` 都会做 `issues.contains(issue)` + `issues.stream().filter(...).count()`，正常工程零开销，异常工程需在 G.2/G.3 复测。
- **Minecraft 真机 GPU 渲染与 DisplayEntity 实体同步耗时**：本轮在无头 JVM 测试环境运行，GPU 帧耗时、GC 停顿与真机 FPS 标记为 `NOT_MEASURED`。

---

## 5. 压力测试场景及生成方式

新增可重复夹具 [`ActorPerformanceStressFixture.java`](../../src/test/java/com/director/actor/runtime/ActorPerformanceStressFixture.java)，固定随机种子 `DEFAULT_SEED = 20261226L`，覆盖多演员同台、每人 2 段 Spawn、路径行走与转向、主副骨骼动画混合、LookAt、FOLLOW/MIRROR/PASS_OBJECT 关系、道具拿取/切换/卸下、声音事件及摄像机轨道：

| 规模 | 演员数 | 道具事件数 | 时间线长度 |
|---|---:|---:|---:|
| **S** | 5 | 10 | 60 s |
| **M** | 20 | 40 | 180 s |
| **L** | 50 | 100 | 600 s |
| **XL** | 100 | 200 | 1,200 s |

---

## 6. 测试环境、JVM 配置与测量方法

- **OS / JVM**：Windows / Eclipse Adoptium JDK 25 (`-Xmx1G`, Fabric Loom 1.14.10, Minecraft 1.21.10)
- **测量类**：[`Phase28G1ActorPerformanceAuditBenchmarkTest.java`](../../src/test/java/com/director/actor/runtime/Phase28G1ActorPerformanceAuditBenchmarkTest.java)（纯 Java 求值，无 Minecraft 客户端渲染窗口；已开启 `ActorPerformanceMetrics`）
- **真机客户端 FPS / GPU 耗时 / DisplayEntity 实测创建销毁数**：`NOT_MEASURED`（需真机执行）

---

## 7. S / M / L / XL 纯 Java 求值实测基线（每档 3 帧预热 + 30 帧连续播放步进）

| 场景 | 演员 | 道具事件 | 时长 | Avg (ms/帧) | P50 (ms) | P95 (ms) | Max (ms) | 采样帧数 | Clip 命中/未命中 | Prop 命中/未命中 | Prop 重建/重放事件 |
|---|---:|---:|---:|---:|---:|---:|---:|---:|---|---|---|
| **S** | 5 | 10 | 60 s | 0.4780 | 0.4232 | 0.9636 | 1.8346 | 30 | 0 / 150 | 0 / 150 | 150 / 150 |
| **M** | 20 | 40 | 180 s | 0.5360 | 0.4355 | 1.6832 | 1.8458 | 30 | 0 / 600 | 0 / 600 | 600 / 590 |
| **L** | 50 | 100 | 600 s | 0.7451 | 0.7603 | 1.3088 | 1.4413 | 30 | 0 / 1,500 | 0 / 1,500 | 1,500 / 1,440 |
| **XL** | 100 | 200 | 1,200 s | 0.8354 | 0.9158 | 1.5392 | 2.1071 | 30 | 0 / 3,000 | 0 / 3,000 | 3,000 / 2,879 |

---

## 8. 缓存命中率与失效统计（Task 05 实测）

| 操作场景（5 演员） | 无关演员 Clip 失效 | 无关演员 Pose 失效 | 无关演员 Prop 未命中 | 结论 |
|---|---:|---:|---:|---|
| 连续正向播放（S~XL） | — | — | 100% 未命中 | `PlaybackEntry` / `PropEntry` 均为单时间点缓存 |
| 修改演员 0 轨道片段 | 0 / 4 | **4 / 4 (100%)** | **4 / 4 (100%)** | `globalSamplingRevision` 导致无关系演员全量失效 |
| 注册无关动画资产 | **5 / 5 (100%)** | **5 / 5 (100%)** | **5 / 5 (100%)** | `AnimationAssetLibrary.revision` 导致全局全量失效 |

---

## 9. 道具历史重建成本实测（Task 03，600 s 单 Spawn，每点 40 次采样）

| 事件总数 | 采样位置 | Avg (ms) | P50 (ms) | P95 (ms) | Max (ms) | 重建次数 | 重放事件总数 |
|---:|---|---:|---:|---:|---:|---:|---:|
| 10 | start (5%) | 0.0658 | 0.0478 | 0.2197 | 0.2286 | 40 | 40 |
| 10 | mid (50%) | 0.0592 | 0.0481 | 0.1166 | 0.1496 | 40 | 240 |
| 10 | end (95%) | 0.0374 | 0.0240 | 0.1365 | 0.1856 | 40 | 400 |
| 100 | start (5%) | 0.1051 | 0.0970 | 0.1705 | 0.2125 | 40 | 200 |
| 100 | mid (50%) | 0.0801 | 0.0740 | 0.1817 | 0.2014 | 40 | 2,040 |
| 100 | end (95%) | 0.0769 | 0.0624 | 0.1639 | 0.1905 | 40 | 3,840 |
| 500 | start (5%) | 0.1952 | 0.1987 | 0.3037 | 0.3262 | 40 | 1,000 |
| 500 | mid (50%) | 0.1956 | 0.1746 | 0.3408 | 0.3989 | 40 | 10,040 |
| 500 | end (95%) | 0.1868 | 0.1788 | 0.2554 | 0.2860 | 40 | 19,080 |
| **1,000** | start (5%) | 0.5071 | 0.4478 | 0.7448 | 0.7522 | 40 | 2,000 |
| **1,000** | mid (50%) | 0.7669 | 0.8005 | 0.8914 | 0.9321 | 40 | 20,070 |
| **1,000** | **end (95%)** | **0.7454** | **0.7931** | **0.9860** | **1.0593** | **40** | **38,120** |

---

## 10. 道具渲染实体创建/销毁与资源生命周期检查

- **道具渲染实体创建/销毁统计**：已接入 `ActorPerformanceMetrics.propVisualSyncCount` / `displayEntityCreatedCount` / `displayEntityDiscardedCount`（真机运行统计标记为 `NOT_MEASURED`）。
- **资源生命周期**：`ActorPreviewResources.releaseWorld()` 释放 props、自定义模型与皮肤纹理；`ActorRuntimeController.bind()` 切换工程/注册表时清空 `runtimes`、`props` 与预览实体并触发 `clearTransientPreviews()`；`BoundedTimeCache` 具备明确容量上限（64）。
- **Task 08（F.3 补丁 `b5b60c3` 核查与国际化修复）**：
  - 已核实不兼容动画无法试穿或绑定 Spawn、切换演员清理旧提示、工具按键提示与真实绑定（右键放置 / Enter 完成路径）一致。
  - 修复了 `ActorRigCompatibility.diagnoseTypeChange(...)` 中 6 处硬编码中文，迁移至 `zh_cn.json` / `en_us.json`（双侧各 4,050 键，差集 0）。

---

## 11. G.2 推荐修改顺序（基于实测证据）

1. **G.2-01（最高优先级）**：优化 `ActorPropTimelineSampler` — 按 Spawn 预分组事件 + 稀疏检查点快照（如每 32/64 事件一个检查点）或按 Spawn 复用的正向增量 `Replay`，彻底消除每帧 `eventsInCurrentPresence` 线性 `findSpawnClipAt` 与从零重放。
2. **G.2-02（高优先级）**：收窄 `ActorTrackSampleCache` 失效范围 — 无跨演员关系（无 `FOLLOW`/`MIRROR`/`PASS_OBJECT` 且不被他人引用）的轨道不依赖 `globalSamplingRevision`；资产版本按轨道实际引用的 `animationId` 局部校验而非全库 `AnimationAssetLibrary.revision()`。
3. **G.2-03（中高优先级）**：优化 `ActorPropPreviewVisual.sync()` — 增加 `socket`/scale/`itemPose`/`slot` 脏比较与复用的临时矩阵/向量，静止或暂停时零分配提前退出（不引入跨世界实体池）。
4. **G.2-04（低优先级）**：优化 `ActorRuntimeDiagnostics.report()` — 用 `Map<UUID, Integer>` 计数替代每条 `report` 时的 `issues.stream().filter(...).count()`。

---

## 12. 构建与自动化测试结果

- **全量命令**：`.\gradlew.bat test build --rerun-tasks`
- **构建与测试统计**：`BUILD SUCCESSFUL in 3m 18s` — 564 个测试套件，共 **3,864** 项测试，通过 **3,860**，失败 **0**，错误 **0**，跳过 **4**（既有外部环境依赖跳过）。

---

## 13. 真机验收清单（`MANUAL_REQUIRED`）与尚未执行的测试

- **尚未执行的测试**：真机 S/M/L/XL 渲染 FPS、GPU 帧耗时、GC 分配率、`DisplayEntity` 实际创建/销毁频次（全部标记为 `NOT_MEASURED`）。
- **真机验收清单**：
  1. 确认开启/关闭 `ActorPerformanceMetrics` 不影响任何画面、不产生未保存标记或撤销点。
  2. 在包含 20+ 演员和多个道具的工程中，验证暂停/播放/快速拖动时间线及视频导出无异常回归。
  3. 验证 Sodium + Iris + BSL 环境下演员与道具渲染正常。
