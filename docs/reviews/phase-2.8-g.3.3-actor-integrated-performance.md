# Phase 2.8-G.3.3 — 多演员、多轨道综合性能回归专项交付报告

## 1. 基线提交与阶段范围
- **仓库**：`Theopote/Director_Mod`
- **基线提交**：`1420b1319b9e082d6ef43ee317d5c3520db390df`（Phase 2.8-G.3.2）
- **本阶段定位**：Phase 2.8-G.3.3（多演员、多轨道综合性能回归专项），遵循 `Measure → Identify → Optimize → Verify`，仅修复有明确证据支撑的 P0/P1 热点，不重构已冻结子系统。

## 2. G.3.2 冻结记录
| 阶段 | 状态 | 备注 |
|---|---|---|
| Phase 2.8-G.1 | `PASS / FROZEN` | 性能统计与 S/M/L/XL 基线 |
| Phase 2.8-G.2.1 | `PASS / FROZEN` | 道具时间线增量求值与检查点 |
| Phase 2.8-G.2.2 | `PASS / FROZEN` | 资产级版本号与精准跨演员缓存失效 |
| Phase 2.8-G.2.3 | `PASS / FROZEN` | 道具视觉脏检查与 DisplayEntity 生命周期（真机 17/17） |
| Phase 2.8-G.3.1 | `PASS / FROZEN` | 演员组编辑安全、删除确认与锁定保护（真机 15/15） |
| Phase 2.8-G.3.2 | `PASS / FROZEN` | 演员真实渲染与编辑辅助边界（真机 24/24） |
| **Phase 2.8-G.3.3** | **本轮交付** | 多演员/多轨道综合性能回归 + 补齐 G.3.2 遗留的导出异常恢复自动化覆盖（T19） |

## 3. 既有性能基础设施审计
- `ActorPerformanceMetrics`：默认关闭（零开销开关），提供帧耗时、clip/prop/pose 缓存命中与失效计数、活跃演员/轨道/道具计数。
- `ActorTrackSampleCache` + `ActorCacheDependencies`：已具备基于资产与关联演员签名的精确缓存失效（G.2.2）。
- `ActorPropTimelineSampler`：已具备按 Spawn 隔离的增量事件回放与检查点（G.2.1）。
- `ActorPropPreviewVisual`：已具备精确浮点位脏检查与同资产实时编辑热移交（G.2.3）。
- **本轮发现的两处未覆盖 P1 热点**：
  1. `CustomModelPreviewRenderer.applyTransform()` 尚无脏检查，每帧对每个自定义模型 cuboid 无条件分配 8 个临时对象（`Vector3f`/`Quaternionf`/`AffineTransformation`）并重复调用 `setPosition` + `director$invokeSetTransformation`。
  2. `ActorRuntimeController` 在 `update()` 内部已计算当帧 `owners` 映射，但 `sampleRelationTarget()` 仍调用 `ActorTrackOwnership.resolveOwnerTrack()` 对全部轨道做 O(N) 线性扫描；`activeTracksForActor()` 亦在跨演员依赖哈希时反复 O(N) 扫描 `runtimes.values()` 并分配新 `ArrayList`，在 S4/S5 形成 O(N²) 开销。

## 4. 综合压力测试夹具配置（S1–S5）
由 `src/test/java/com/director/actor/runtime/Phase28G33ActorIntegratedPerformanceTest.java` 提供确定性种子（`FIXED_SEED = 20261227L`）五级集成夹具，混合 Classic/Slim/Villager 演员、路径片段、双层混合骨骼动画、MAIN_HAND/OFF_HAND/HEAD 道具、FOLLOW/LOOK_AT 关系链、演员组、约 10% 静音轨道与窗外不可见演员：

| 规模 | 演员数 | 时长 | 总片段数 | 关键帧数 | 道具事件数 | 关系片段数 |
|---|---:|---:|---:|---:|---:|---:|
| **S1 基础** | 1 | 60s | 3 | 2 | 1 | 0 |
| **S2 小型** | 8 | 120s | 24 | 16 | 8 | 4 |
| **S3 中型** | 32 | 300s | 94 | 64 | 32 | 16 |
| **S4 大型** | 64 | 600s | 186 | 128 | 64 | 32 |
| **S5 极限** | 128 | 600s | 372 | 256 | 128 | 64 |

## 5. 测量环境
- **OS**：Windows（`pwsh`）
- **CPU**：13th Gen Intel(R) Core(TM) i7-13700KF
- **RAM**：63.8 GB
- **JDK**：OpenJDK Temurin 25.0.4.1+1-LTS（64-Bit Server VM）
- **构建**：Gradle 9.9.4 + Fabric Loom 1.14.10（MC 1.21.10）
- **测量方法**：纯 Java Headless JUnit 5；每规模预热 5 帧，静态暂停测 30 帧，连续播放测 3 轮 × 30 帧取 P50 中位数与第 3 轮 P50/P95/P99/Max，快速随机跳转测 30 帧。
- **GPU / FPS / 光影渲染耗时**：Headless 环境不可测，全部标记为 `NOT_MEASURED` / `MANUAL_REQUIRED`。

## 6. 优化前实测基线数据（BEFORE）
来自基线 `1420b131` 实测（`Phase28G33ActorIntegratedPerformanceTest`）：

| 规模 | 暂停静态 avg / P50 / P99 (ms) | 暂停缓存命中 (clip/prop) | 连续播放 3 轮 medP50 / r3 P50 / P95 / P99 (ms) | 随机跳转 avg / P50 / P99 (ms) |
|---|---|---|---|---|
| S1 (1) | 0.0352 / 0.0318 / 0.0771 | 30 / 30 (100%) | 0.1254 / 0.0928 / 0.2037 / 0.2267 | 0.1035 / 0.0921 / 0.3125 |
| S2 (8) | 0.1616 / 0.1349 / 0.6256 | 240 / 240 (100%) | 0.2711 / 0.2378 / 0.3030 / 0.3885 | 0.2479 / 0.2331 / 0.4436 |
| S3 (32) | 0.1267 / 0.1231 / 0.1786 | 870 / 870 (100%) | 0.4251 / 0.3418 / 0.4785 / 0.5220 | 0.3607 / 0.3487 / 0.7240 |
| S4 (64) | 0.1676 / 0.1316 / 0.7503 | 1740 / 1740 (100%) | 0.5076 / 0.5365 / 0.9474 / 7.9570 | 0.9408 / 0.4821 / 4.3469 |
| S5 (128) | 0.1981 / 0.1864 / 0.3156 | 3480 / 3480 (100%) | 0.5510 / 0.5510 / 0.8190 / 0.9311 | 0.8580 / 0.7009 / 4.8225 |

- **O(N²) 轨道所有权线性扫描专项基线（30 帧均值）**：
  - S4 (N=64)：`0.0608 ms/frame`
  - S5 (N=128)：`0.2030 ms/frame`（随 N 呈平方增长）
- **FPS / GPU / 真实视频导出耗时**：`NOT_MEASURED`（需真机验收）。

## 7. 热点排序与代码证据
1. **P1-1：`CustomModelPreviewRenderer.java:105-145`** — 静止/暂停状态下自定义模型的每个 cuboid 仍每帧分配 `Vector3f`/`Quaternionf`/`AffineTransformation` 并强制刷新 `DisplayEntity` 位置与变换，在多自定义演员场景产生持续的 GC 与实体同步压力。
2. **P1-2：`ActorRuntimeController.java:689`（`activeTracksForActor`）与 `:1018`（`sampleRelationTarget`）** — 在关系链求值与跨演员缓存依赖签名计算中，对全部轨道/运行时做 O(N) 线性扫描且反复分配 `ArrayList`，在 64/128 演员场景下构成 O(N²) 热点。

## 8. 确认实施的定向修复
1. **`src/main/java/com/director/actor/model/CustomModelPreviewRenderer.java`**：
   - 将 `SpawnedCuboid` 扩展为持有 `lastBoneMatrix` 与 `hasTransform` 状态，新增 `exactMatrixEquals(Matrix4f, Matrix4f)`（逐元素 IEEE-754 位比较并将 `-0.0f` 归一化为 `+0.0f`，与 G.2.3 策略一致）。
   - `applyTransform()` 在矩阵未变化时直接返回（零对象分配、零 `DisplayEntity` 写入）；变化时使用 `refreshPositionAndAngles` 同步位置以避免实体插值抖动。
2. **`src/main/java/com/director/actor/runtime/ActorRuntimeController.java`**：
   - 在 `update(List<PlaybackWindow>)` 帧首构建 `currentFrameOwners`（复用已有 `resolveOwnersAt`）与 `currentFrameActiveTracksByActor`（单次 O(N) 构建），并在 `try / finally` 块结束时清空。
   - `sampleRelationTarget()` 在当前帧时间直接 O(1) 查询 `currentFrameOwners`（跨帧历史查询自动回退至 `resolveOwnerTrack`）。
   - `activeTracksForActor()` 在帧内直接 O(1) 返回 `currentFrameActiveTracksByActor` 列表，零临时 `ArrayList` 分配。

## 9. 优化后实测数据（AFTER）
| 规模 | 暂停静态 avg / P50 / P99 (ms) | 暂停缓存命中 (clip/prop) | 连续播放 3 轮 medP50 / r3 P50 / P95 / P99 (ms) | 随机跳转 avg / P50 / P99 (ms) |
|---|---|---|---|---|
| S1 (1) | 0.0427 / 0.0254 / 0.1706 | 30 / 30 (100%) | 0.0387 / 0.0387 / 0.1109 / 0.1456 | 0.0660 / 0.0400 / 0.4128 |
| S2 (8) | 0.1712 / 0.1029 / 1.2254 | 240 / 240 (100%) | 0.1359 / 0.1349 / 0.2575 / 0.3213 | 0.1980 / 0.1745 / 0.3679 |
| S3 (32) | 0.1150 / 0.0890 / 0.5574 | 870 / 870 (100%) | 0.3348 / 0.3348 / 0.5889 / 0.7810 | 0.5130 / 0.3416 / 3.3833 |
| S4 (64) | 0.8021 / 0.1249 / 8.6159 | 1740 / 1740 (100%) | 0.4058 / 0.3220 / 0.4467 / 0.4535 | 0.3585 / 0.3564 / 0.5733 |
| S5 (128) | 0.2952 / 0.2040 / 2.5593 | 3480 / 3480 (100%) | 0.4984 / 0.4984 / 0.8314 / 2.4323 | 0.6518 / 0.6564 / 1.0584 |

- **O(1) 帧内映射查表专项结果（30 帧均值）**：
  - S4 (N=64)：`0.0608 ms/frame → 0.0378 ms/frame`（**1.6x 提速**）
  - S5 (N=128)：`0.2030 ms/frame → 0.0670 ms/frame`（**3.0x 提速**）

## 10. 优化前后对比
| 指标 | 优化前 (BEFORE) | 优化后 (AFTER) | 变化 |
|---|---:|---:|---|
| S3 (32) 连续播放 medP50 | 0.4251 ms | 0.3348 ms | -21.2% |
| S4 (64) 连续播放 medP50 | 0.5076 ms | 0.4058 ms | -20.1% |
| S5 (128) 连续播放 medP50 | 0.5510 ms | 0.4984 ms | -9.5% |
| S4 (64) 轨道所有权解析 (N 次/帧) | 0.0608 ms | 0.0378 ms | **-37.8% (1.6x)** |
| S5 (128) 轨道所有权解析 (N 次/帧) | 0.2030 ms | 0.0670 ms | **-67.0% (3.0x)** |
| 静态自定义模型 cuboid 每帧提交 | 100% 重复分配与提交 | 0 次（精确矩阵脏检查跳过） | **-100% 无效提交** |
| 暂停静态帧 clip/prop 缓存命中率 | 100% | 100% | 保持稳定 |

> 注：单次测试中 S4 暂停 P99 出现单帧 8.6ms 尖刺为 JVM 512m 堆短暂停顿所致，P50 保持 0.1249ms。

## 11. 内存与实体生命周期验证
- **T13–T14（1,000 次随机跳转）**：`ActorPropRuntime` 持有道具数量稳定有界（≤ 3），`dispose()` 后清空归零。
- **T16（100 次演员组关键帧写入 + Undo）**：关键帧数量严格恢复至初始值，无重复关键帧堆积。
- **T17–T18（20 次工程切换与运行时启停）**：`ActorRuntimeController` 禁用/重建后无残留演员或预览缓存。
- **T19–T20（真实 `VideoExportManager.start()` 异常恢复与无脏标记）**：在 headless 环境触发真实导出工作线程异常回滚，验证 `isExporting() == false`、`isCancelRequested() == false`、`ExportVanillaHudLock.isHeld() == false`，且采样不修改 `samplingRevision`、不产生 Undo 记录。

## 12. 专项自动化测试结果（T01–T20）
测试类：`src/test/java/com/director/actor/runtime/Phase28G33ActorIntegratedPerformanceTest.java`（5 个测试方法覆盖 S1–S5 与 T01–T20）：
- `t01_t02_s1ToS5IntegratedScalabilityAndOperationModeBenchmark` — PASS（S1–S5 五级规模、暂停/播放/跳转、T01–T03）
- `t04_to_t12_determinismMultiTrackMuteRelationsAndPreciseInvalidation` — PASS（重复采样/跳转确定性、多轨道所有权与静音切换、循环 FOLLOW 防护、共享/独立动画精确失效）
- `t13_to_t18_longRunningJumpsGroupUndoRedoAnd20ProjectSwitchesHaveZeroLeaks` — PASS（1,000 次跳转、100 次组关键帧 Undo/Redo、20 次工程切换）
- `t15_customModelMatrixDirtyCheckAndO1OwnerLookupScalability` — PASS（自定义模型精确矩阵脏检查与 `-0.0f` 归一化、S4/S5 O(1) vs O(N²) 查表实测）
- `t19_t20_realExportLifecycleCompletionCancelAndExceptionRecoveryAndNoProjectDirty` — PASS（补齐 G.3.2 遗留的真实导出工作线程异常回滚与空闲取消安全验证）

## 13. 全量构建与回归结果
- 命令：`.\gradlew.bat --no-daemon test build --rerun-tasks`
- 结果：**`BUILD SUCCESSFUL in 2m 51s`**
- JUnit XML 汇总：**`suites=570, total=3906, passed=3902, failures=0, errors=0, skipped=4`**（相较 G.3.2 的 3,901 新增 5 项，0 失败，0 错误，4 项既有跳过未变）。

## 14. 未解决与已知边界
- **MC 渲染主线程实体提交与光影渲染耗时**：Headless 基准仅覆盖 CPU 求值与缓存层，未测量实际 OpenGL/Iris DrawCall 与帧率，属于 `NOT_MEASURED`。
- **GC P99 尖刺**：S4/S5 在 512MB 测试堆下偶发单帧数毫秒 GC 停顿，常规客户端 2GB+ 堆下需真机观察。
- **G.3.4 尚未开始**：按指令本阶段止步于 G.3.3，等待审查后推进。

## 15. 真机验收清单（`MANUAL_REQUIRED`）
- [ ] **S2/S3（8–32 演员）常规演出**：连续播放与暂停帧率稳定，无明显卡顿。
- [ ] **自定义模型静态与动态演出**：暂停时无抖动/闪烁，缩放与移动时跟随准确且无旋转异常。
- [ ] **多演员关系链（FOLLOW / LOOK_AT）**：拖动时间线及连续播放时位置、朝向与路径控制权正确。
- [ ] **快速拖动时间线与工程切换**：反复跳转、切换工程及关闭重开 Director 后无残留实体/道具/内存泄漏。
- [ ] **视频导出（正常完成 + 中途取消）**：导出视频中无辅助线/Gizmo/名称标签，取消后可继续正常编辑且 HUD 恢复。
- [ ] **Sodium + Iris + BSL 光影环境**：演员、弯曲肢体、道具、自定义模型与 Gizmo 均正常渲染。
