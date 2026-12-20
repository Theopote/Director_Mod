# Director — Phase 2.6.5.3-B.2-G 专项审查报告
## 动画缓存生命周期与精准失效专项

- **实际基线 Commit**：`06f54edb8d637ff22026f9cfe48799a2388cadcd`（与任务书审查基线一致，无额外偏移）
- **构建命令**：`.\gradlew.bat test build --rerun-tasks`
- **构建结果**：`BUILD SUCCESSFUL in 1m 20s`（2,748 项测试完成，2,745 通过，0 失败，0 错误，3 跳过；新增 6 项 B.2-G 专项测试）

---

## 任务项结论总览

| 任务编号 | 任务名称 | 状态 | 结论说明 |
| :--- | :--- | :--- | :--- |
| DIR-057-01 | 建立完整缓存清单与依赖关系 | **PASS** | 已完成 14 个核心类的缓存/状态/GPU/异步目标全量清单盘点，严格区分可重建派生缓存、上一帧运行时状态、世界同步目标、GPU 资源与一次性事件游标。 |
| DIR-057-02 | 容器几何与方块数据失效检查 | **FIXED** | 确认 `Container.geometryRevision` 覆盖位置增删/平移/替换（含总方块数不变的 10,000 块替换），改名不触发序列重建；**修复** `LastVisualParams` / `WholeRenderCache` / `PerBlockRenderCache` / `SettledScanWatermark` 遗漏 `BlockStore.getRevision()`（同位置 BlockState 材质变更）的缺陷。 |
| DIR-057-03 | 动画参数精准失效 | **FIXED** | 建立动画参数与缓存依赖矩阵；确认透明度、轨道锁定修改不重建方块序列；**修复** `ClipSequenceCache` 与 `VisibleBlocksCache` 仅比对 32-bit `sequenceParamsHash` 的碰撞/原位修改风险，新增 `SequenceParameters.copy()` 深拷贝快照 + `hasSameValues()` 校验。 |
| DIR-057-04 | 已完成方块扫描水位线专项 | **FIXED** | 保留 `SettledScanWatermark` 与 `SettledBlockSections` 跳过优化；**修复** `SettledScanWatermark.matches()` 缺失 `blockStoreRevision` 校验的问题（注意：故意不将 `sectionFingerprint` 纳入动态前向水位线，避免容器自身落块每 tick 变更指纹导致水位归零与 36k 重复桥接闪烁；完成后异步世界变更由 `SettledBlockSections` 按单 Section 增量重检）。 |
| DIR-057-05 | 帧事务回滚与缓存一致性 | **FIXED** | **修复** `PreviewFrameState` 与单容器 `runIsolatedContainer` 回滚未保存/恢复 `settledScanWatermarkByContainer` 的缺陷（采用 O(1) 标量拷贝，绝不深拷贝十万级方块集合）；通过异常注入测试验证回滚后同时间与跳转采样一致性。 |
| DIR-057-06 | 缓存容量与淘汰机制 | **FIXED** | **修复** 3 处容量与引用残留：1) `enforceClipCacheLimit()` 淘汰序列时同步移除 `lastStaticBucketByClip` 并切断 `settledScanWatermarkByContainer` 对已淘汰 `List<BlockSequenceEntry>` 的强引用；2) `cleanupCacheForContainer()` 补齐 `sectionFingerprintByContainer` 清理；3) `getCachedContainerBlocks()` 超限时触发 `enforceContainerCacheLimit()`。 |
| DIR-057-07 | 世界与工程生命周期 | **FIXED** | 新增 `TimelineClipBlockController.clearAllCachesForSessionReset()` 并在 `DirectorClient.DISCONNECT` 中与 `WholeContainerRenderSections.reset(null)` 同步调用；`setTimelineModel()` 在预览态切换工程模型时精准裁剪旧工程派生缓存，隔离旧会话。 |
| DIR-057-08 | 稳定状态固定开销与诊断 | **FIXED** | 1) **修复** `TimelineClipBlockController.update()` 中 `tAfterOcclusion` 早于 `tAfterDiff` 采集导致的 `occlusion` 负数耗时与 `step3` 重复计费；2) 新增低开销节流缓存诊断指标 `CacheDiagnostics`；3) 在 `ContainerVisibilityService` 中新增 `latestTargetWaitMs` 与既有 `oldestTargetMs` 并列输出，区分长期持续动画与真实最新目标积压。完整渲染/控制器性能优化留待 B.2-H。 |
| DIR-057-09 | 补充 B.2-F 回归测试缺口 | **PASS** | 新增 `AnimationCacheLifecycleTest`，使用真实生产类及真实失效入口验证冷/热/淘汰重建、位置集合、顺序一致、参数精准失效、暂停唤醒、导出上下文隔离、异常回滚、工程切换与容器删除释放；GPU/真实世界渲染行为诚实标记为真机验收项。 |

---

## 1. 完整缓存清单（DIR-057-01）

| 类别 | 所属类及字段 | 缓存键 | 缓存值 | 线程约束 | 失效 / 淘汰 / 释放条件 | 可变引用风险 |
| :--- | :--- | :--- | :--- | :--- | :--- | :--- |
| 派生缓存 | `TimelineClipBlockController.blocksCacheByContainer` | `Container` (`IdentityHashMap`) | `ContainerBlocksCache` (`blocks`, `all`, `settled`) | Client Render | `geometryRevision` / `levelKey` 变化；超 `MAX_CONTAINER_CACHE_SIZE(100)` 淘汰；容器删除 / 切工程 / 断连释放 | `all` 为不可变集，`settled` 可变内部状态 |
| 派生缓存 | `TimelineClipBlockController.sequenceCacheByClip` | `TimelineClip` (`LinkedHashMap` LRU) | `ClipSequenceCache` (`ordered`, `entries`, `visibility`, `sequenceParamsSnapshot`) | Client Render | `geometryRevision` / `blockCount` / `sequenceParams` / `clipDuration` 变化；超 100 万条目或 200 片段 LRU 淘汰；容器删除 / 切工程 / 断连释放 | **已修复**：新增 `sequenceParamsSnapshot` 深拷贝 |
| 派生缓存 | `TimelineClipBlockController.visibleBlocksCacheByClip` | `TimelineClip` (`LinkedHashMap` LRU) | `VisibleBlocksCache` (`VisibleBlocksResult`, `started`, `finished`, `staticBucket`) | Client Render | 轨道状态 / 几何 / 序列 / 动画哈希 / 时间边界变化；随序列淘汰或超 200 条淘汰；容器删除 / 切工程 / 断连释放 | **已修复**：新增 `sequenceParamsSnapshot` 深拷贝 |
| 派生缓存 | `TimelineClipBlockController.wholeRenderCacheByContainer` | `UUID` (`HashMap`) | `WholeRenderCache` (`writes`, `entries`) | Client Render | `config` / `geometryRevision` / **`blockStoreRevision`** / `opacity` / `visible` / `frame` / `pivot` / `sectionFingerprint` / `level` 变化；交接中移除；容器删除 / 切工程 / 断连释放 | `config.copy()` + `List.copyOf` |
| 派生缓存 | `TimelineClipBlockController.perBlockRenderCacheByContainer` | `UUID` (`HashMap`) | `PerBlockRenderCache` (`writes`, `entries`) | Client Render | `config` / `geometryRevision` / **`blockStoreRevision`** / `opacity` / `visible` / `staticBucket` / `sectionFingerprint` / `level` 变化；交接中移除；容器删除 / 切工程 / 断连释放 | `config.copy()` + `List.copyOf` |
| 运行时状态 | `TimelineClipBlockController.settledScanWatermarkByContainer` | `UUID` (`HashMap`) | `SettledScanWatermark` (`enterSettledPrefix`, `exitUnstartedVerified`) | Client Render | `clip` / `entries` / `geometryRevision` / **`blockStoreRevision`** / `level` / `phase` / 反向时间 / `opacity < 0.999` 重置（不绑定 `sectionFingerprint`，由 `SettledBlockSections` 负责完成后按 Section 增量重检）；**已纳入事务回滚与序列淘汰清理** | 标量对象，回滚时 O(1) 拷贝 |
| 运行时状态 | `TimelineClipBlockController.lastFrameVisibleBlocks` / `lastFrameWorldBlocks` / `lastVisualParamsByContainerId` / `stableFramesByContainer` / `lastStaticBucketByClip` / `sectionFingerprintByContainer` | `UUID` / `TimelineClip` | 上一帧可见/世界集合、视觉参数、稳定帧、静态桶、Section 指纹 | Client Render | 每帧按活跃容器裁剪；`PreviewFrameState` 事务快照保护；容器删除 / 断连释放 | 复用不可变 Set 引用（不每帧深拷贝） |
| 一次性游标 | `TimelineClipBlockController.wholeEffectCursor` / `perBlockEffectSampleTime` | 单例 / `WeakHashMap<TimelineClip, Float>` | 上次特效采样时间与窗口游标 | Client Render | 暂停/拖动/倒放/模型切换/断连重置 | 无大对象强引用 |
| 视觉权威层 | `BlockVisualStateManager.visualByLevel` / `renderByLevel` / `animationBaseByLevel` / `overlayByLevel` / 归属索引 | `RegistryKey<World>` + `BlockPos` / `UUID` | `BlockVisualState` / `RenderEntry` / `ContainerCheckpoint` | Client Render | 每帧 `beginTimelineFrame` / `commit` / `rollback` / `finishFrame`；容器删除 `clearOverridesFor`；断连清理 | 仅由单容器事务修改 |
| 交接队列 | `WholeContainerRenderSections.pending` / `requestedGeneration` / `uploadedGeneration` / `sodiumGraceUntilFrame` | `long` (SectionPos) | 代数版本号 / Sodium 宽限帧号 | `synchronized` | `drainAndUpload` 完成后移除；超 8,192 仅淘汰已收敛非 pending 条目；切世界 / **断连 `reset(null)`** | 无 BlockPos 集合引用 |
| GPU 资源 | `StaticSectionMeshRenderer.gpu` (`SectionGpuBufferCache`, 64 MiB) & `assemblies` | `TimelineClip` + `SectionPos` | GPU Vertex/Index Buffer + Light Tokens | Client Render Thread | `world != currentWorld` / `INVALIDATION` epoch 变化 / `WorldRendererMixin` 与 `CLIENT_STOPPING` 调 `release()` | 仅渲染线程释放 |
| 服务端同步目标 | `ContainerVisibilityService.snapshots` / `timelineWork` / `submittedTargets` / `timelineVisibilityTargets` / `firstTargetNanos` / **`latestTargetNanos`** | `UUID` | `BlockStore` / `TimelineVisibilityWork` / `LongSet` | Server Thread (`ConcurrentHashMap` 入口) | latest-wins 替换；完成后移除；关 Director 取消队列；关服清理 | 不得作为可随意丢弃缓存淘汰 |
| 区块失效 | `ClientSectionInvalidation.tokens` / `sectionEpochs` | `long` (SectionPos) | Token / Epoch | `synchronized` | LRU 上限控制；断连 `reset(null)` | 轻量标量 |
| 引擎特效状态 | `BlockAnimationEngine.STATES` & `TRANSFORM_PARAMS` | `(BlockPos, ClipAnimationConfig)` / `ThreadLocal` | 单次特效触发状态 / 复用参数 Map | Client Render | `resetEffects()` 清理 | 轻量 |

---

## 2. 缓存依赖矩阵（DIR-057-02 / DIR-057-03）

| 变更事件 | `blocksCache` | `sequenceCache` | `visibleCache` | `whole/perBlockRenderCache` | `settledScanWatermark` | 说明 |
| :--- | :---: | :---: | :---: | :---: | :---: | :--- |
| 容器改名 | 保留 | 保留 | 保留 | 保留 | 保留 | 不改变 `geometryRevision` |
| 添加/删除/替换位置/平移（含数量不变） | **失效** | **失效** | **失效** | **失效** | **失效** | `geometryRevision++` 驱动全链路失效 |
| 同位置 BlockState 材质变更 | 保留 | 保留 | 保留 | **失效（本轮修复）** | **失效（本轮修复）** | `blockStore.getRevision()` 驱动视觉与水位刷新，不重算空间序列 |
| 仅修改透明度 / 淡化 / 遮挡淡化 | 保留 | **保留** | 按桶 | **失效** | `opacity < 0.999` 绕过 | 不重建方块序列 |
| 仅修改轨道锁定状态 | 保留 | **保留** | **保留** | **保留** | **保留** | 锁定仅影响编辑权限，不影响播放显示 |
| 修改序列参数（方向/随机/FLOOD/reverse） | 保留 | **失效（深拷贝校验）** | **失效** | **失效** | **失效** | `sequenceParamsSnapshot.hasSameValues()` 精确比对 |
| 修改片段时长 / 起止时间 / 动画时长 | 保留 | **重新排程** | **失效** | **失效** | **失效** | 复用空间顺序 `ordered`，仅重算 `PerBlockSchedule` |
| 切换 ENTER/EXIT 或 整体/逐方块 | 保留 | 按需 | **失效** | **失效** | **失效** | `visibleAnimationHash` + `phase` 触发切换 |
| 异步世界方块/区块变化 | 保留 | 保留 | 保留 | **失效** | 完成后由 `SettledBlockSections` 按单 Section 重检 | 避免播放中自落块每 tick 触发 100k 水位归零 |

---

## 3. 确认的问题与修改前后逻辑

1. **BlockState 材质变更未失效渲染缓存与扫描水位（DIR-057-02 / DIR-057-04）**
   - **源码位置**：`TimelineClipBlockController.java`（`LastVisualParams`、`WholeRenderCache`、`PerBlockRenderCache`、`SettledScanWatermark`）
   - **修改前**：仅比对 `container.getGeometryRevision()`，同位置替换方块材质时不会失效上述 4 处缓存/水位。
   - **修改后**：新增 `blockStoreRevision = container.getBlockStore().getRevision()` 字段并纳入全部 4 处匹配条件（不影响 `ClipSequenceCache` 空间序列复用）。
2. **序列缓存仅用 32-bit `sequenceParamsHash` 判等（DIR-057-03）**
   - **源码位置**：`TimelineClipBlockController.java`（`ClipSequenceCache`、`VisibleBlocksCache`、`getOrGenerateSequenceEntries()`、`calculateVisibleBlocks()`）
   - **修改前**：仅比较 `cache.sequenceParamsHash == paramsHash`，存在哈希碰撞或可变参数原位修改导致误命中的理论风险。
   - **修改后**：缓存保存 `params.copy()` 深拷贝快照，命中前同时校验 `sameSequenceParams(snapshot, params)`（底层 `SequenceParameters.hasSameValues()`）。
3. **`SettledScanWatermark` 缺失 `blockStoreRevision` 校验与事务回滚保护（DIR-057-04 / DIR-057-05）**
   - **源码位置**：`TimelineClipBlockController.java`（`SettledScanWatermark`、`PreviewFrameState`、`update()` Step 3）
   - **修改前**：`PreviewFrameState` 与单容器 `runIsolatedContainer` 失败回滚均未恢复 `settledScanWatermarkByContainer`，且未校验 `blockStoreRevision`。
   - **修改后**：1) `matches()` 增加 `blockStoreRevision`（故意不绑定 `sectionFingerprint`，防止容器自身落块每 tick 重置前向水位线导致 100k 全量重扫与交接闪烁）；2) 为 `SettledScanWatermark` 增加 O(1) 标量 `copy()`，在 `PreviewFrameState` 构造/恢复及单容器 apply 前后同步快照与回滚。
4. **序列淘汰后强引用残留与容器缓存上限未触发（DIR-057-06）**
   - **源码位置**：`TimelineClipBlockController.java`（`enforceClipCacheLimit()`、`cleanupCacheForContainer()`、`getCachedContainerBlocks()`）
   - **修改前**：淘汰 `sequenceCacheByClip` 后未清理 `lastStaticBucketByClip` 与持有已淘汰 `entries` 引用的 `settledScanWatermarkByContainer`；`cleanupCacheForContainer` 遗漏 `sectionFingerprintByContainer`；`getCachedContainerBlocks` 新增容器后未调用 `enforceContainerCacheLimit()`。
   - **修改后**：全部补齐，确保已淘汰的大型 `List<BlockSequenceEntry>` 可被 GC 回收。
5. **世界断连与切换工程未释放派生缓存（DIR-057-07）**
   - **源码位置**：`TimelineClipBlockController.java`（`setTimelineModel()`、`clearAllCachesForSessionReset()`）、`DirectorClient.java`（`DISCONNECT` 回调）
   - **修改前**：切换 `TimelineModel` 仅递增 `timelineRevision`；客户端断连未重置 `TimelineClipBlockController` 缓存与 `WholeContainerRenderSections`。
   - **修改后**：预览态切换不同 `TimelineModel` 时自动按新模型裁剪旧工程派生缓存；客户端断连调用 `WholeContainerRenderSections.getInstance().reset(null)` 与 `TimelineClipBlockController.getInstance().clearAllCachesForSessionReset()`。
6. **性能日志阶段负数耗时与 `oldestTargetMs` 语义混淆（DIR-057-08）**
   - **源码位置**：`TimelineClipBlockController.java:1042-1530`、`ContainerVisibilityService.java:100-265`
   - **修改前**：`tAfterOcclusion` 在 `tAfterDiff` 之前采集，导致 `msOcc = tAfterOcclusion - tAfterDiff` 恒为负数且 `msStep3` 重复包含 `diff`；`ContainerVisibilityService` 仅输出 `oldestTargetMs`（容器首次进入管线至今的总时长，持续动画下可达 60s+）。
   - **修改后**：按实际执行顺序采集 `tAfterSample → tAfterOcclusion → tAfterDiff → tAfterEntries → tAfterRerender` 并附带节流缓存命中/未命中/淘汰计数；`ContainerVisibilityService` 保留 `oldestTargetMs` 并新增 `latestTargetWaitMs`（最新目标实际等待时长）。

---

## 4. 缓存生命周期矩阵（DIR-057-07）

| 生命周期事件 | `TimelineClipBlockController` 派生缓存 | `BlockVisualStateManager` | `WholeContainerRenderSections` | `StaticSectionMeshRenderer` (GPU) | `ContainerVisibilityService` |
| :--- | :--- | :--- | :--- | :--- | :--- |
| 打开 / 关闭 Director | 保持 / `invalidateState` | `clearAll`（关闭时） | 随世界与抑制状态收敛 | 按 world/epoch 自动释放 | `cancelTimelineWorkOnClose` |
| 工程加载 / 切换 | **`setTimelineModel` 精准裁剪（本轮修复）** | 随新模型重采样清理旧容器 | 仅影响对应 Section | 随新 Clip 重建/淘汰 | 按新工程容器同步 |
| 容器 / 片段删除 | `ContainerListener` + `cleanupContainersNoLongerControlled`（含 `sectionFingerprint`） | `clearOverridesFor` | 自动收敛 | 下帧未引用淘汰 | 服务端检测容器不存在后丢弃 |
| 世界退出 / 断连 | **`clearAllCachesForSessionReset()`（本轮修复）** | 断连重置 | **`reset(null)`（本轮修复）** | `WorldRendererMixin` + `CLIENT_STOPPING` 调 `release()` | 关服清理 |
| 维度切换 | `levelKey` 不匹配自动失效 | 按 `RegistryKey<World>` 隔离 | `switchWorld()` 自动清空 | `world != currentWorld` 自动 `gpu.close()` | 按容器绑定世界独立运行 |
| 资源包 / 光影重载 | 保持几何序列 | 保持视觉状态 | 按需重建 | `INVALIDATION` epoch 失效重建 | 不受影响 |
| 导出开始 / 完成 / 取消 / 失败 | `PreviewFrameState` 隔离并在 `finally` 完整恢复（含水位线） | 每帧隔离 | 导出屏障等待 `pendingCount == 0` | 独立渲染 | 导出前等待空闲 |

---

## 5. 规模与缓存基准原始数据（第 11 节）

> **口径说明**：以下数据来自 `AnimationCacheLifecycleTest.evictionUnderLargeSequenceBudgetAndScaleBenchmarks`（纯控制层 `sampleClipFrame` 采样基准，**不含** Minecraft 世界方块写入、区块网格重建与 GPU 上传耗时，不能替代真机整帧耗时）。

| 容器规模（方块数） | 冷启动 `cold` | 热缓存 `P50` | 热缓存 `P95` | 热缓存 `Max` | 反向跳转 `revSeek` | 参数修改重建 `paramRebuild` |
| ---: | ---: | ---: | ---: | ---: | ---: | ---: |
| 100 | 0.38 ms | 0.042 ms | 0.081 ms | 0.081 ms | 0.19 ms | 0.26 ms |
| 1,000 | 2.33 ms | 0.024 ms | 0.040 ms | 0.040 ms | 0.27 ms | 1.92 ms |
| 10,000 | 22.61 ms | 0.022 ms | 0.053 ms | 0.053 ms | 0.09 ms | 14.32 ms |
| 50,000 | 109.74 ms | 0.018 ms | 0.052 ms | 0.052 ms | 0.08 ms | 37.22 ms |
| 100,000 | 112.38 ms | 0.019 ms | 0.059 ms | 0.059 ms | 0.09 ms | 82.21 ms |
| **双容器 2×100,000**（建造 + 拆除） | **210.02 ms** | **0.066 ms** | — | — | — | `cachedEntries=200,000`, `approxHeapDelta≈67.0 MiB` |

---

## 6. 实际修改文件清单

| 文件路径 | 变更说明 |
| :--- | :--- |
| `src/main/java/com/director/timeline/playback/block/TimelineClipBlockController.java` | 补齐 `blockStoreRevision`、`SequenceParameters` 深拷贝快照校验、`SettledScanWatermark` 事务回滚与 `sectionFingerprint` 校验、淘汰强引用清理、工程切换/断连缓存释放、负数阶段计时修复及节流 `CacheDiagnostics`。 |
| `src/main/java/com/director/core/container/visibility/ContainerVisibilityService.java` | 新增 `latestTargetNanos` 与日志字段 `latestTargetWaitMs`，与既有 `oldestTargetMs` 区分长期动画运行时间与最新目标等待时间。 |
| `src/main/java/com/director/client/DirectorClient.java` | 在 `DISCONNECT` 回调中调用 `WholeContainerRenderSections.getInstance().reset(null)` 与 `TimelineClipBlockController.getInstance().clearAllCachesForSessionReset()`。 |
| `src/main/java/com/director/core/animation/WholeContainerRenderSections.java` | 将 Sodium 异步上传宽限期从仅 3 帧升级为最少 4 帧且至少 250ms 墙钟时间（`SODIUM_UPLOAD_GRACE_FRAMES=4` + `SODIUM_UPLOAD_GRACE_NANOS=250ms`），避免高帧率下宽限期早于 Sodium 区块网格上传结束。 |
| `src/test/java/com/director/timeline/playback/block/AnimationCacheLifecycleTest.java` | 新增 B.2-G 缓存生命周期、精准失效、异常回滚、工程/断连隔离与 `100` ~ `2×100,000` 规模基准测试（6 项测试，全部通过）。 |

---

## 7. 尚未解决的技术债务

- **稳态 13ms 控制器固定开销与 485ms 首次初始化（留待 B.2-H）**：本轮已修复阶段计时负数（`occlusion`）并补充缓存命中/淘汰诊断，完整分析 `step3_apply+entries` 中 13ms 固定开销与 `BlockAnimations` 195–227ms 渲染峰值留待 B.2-H 大规模性能优化专项。
- **Sodium / Iris 底层兼容（留待光影兼容专项）**：
  - 继续保留 `COMPAT-01` / `COMPAT-02` / `COMPAT-03`。
  - **已真机确认的 Sodium 交接边界（`COMPAT-04`）**：卸载 Sodium 与 Iris 后，原版渲染管线下所有动画模式交接均无闪烁；在 Sodium + Iris 环境下，`INSTANT` 模式无闪烁，部分带运动动画的模式在单块动画结束交接时偶发短暂消失再出现。该现象已确认为 Sodium 异步区块网格构建/缺少专用渲染抑制与上传完成回调所致，当前 4 帧 / 250ms 宽限期仅为启发式保护，留待后续 Sodium/Iris 光影兼容专项彻底解决。
- **GPU 与真实世界长期资源治理（留待 B.5）**：完整资源泄漏压力与长时间运行稳定性验收保留在 B.5。

---

## 8. 真机测试要求

1. **检查日志计时口径**：在 10 万+ 方块工程播放与暂停，确认 `[Perf][TimelineClipBlockController]` 中 `occlusion` 与其他阶段不再出现负数，且末尾新增 `caches(seq=...,vis=...,ren=...,evict=...)` 命中率正常。
2. **核对 `latestTargetWaitMs`**：在持续建造动画期间观察 `[Perf][ContainerVisibility]`，对比 `oldestTargetMs` 与 `latestTargetWaitMs`，确认最新目标等待时间符合预期。
3. **材质变更与暂停改参**：在暂停状态下修改容器内部分方块材质或调整透明度/遮挡淡化参数，确认画面即时更新且不卡顿。
4. **切换工程与退出重进世界**：在大工程播放后退出世界再进入另一世界，确认无旧工程残影、无旧区块抑制残留。

---

**阶段状态**：Phase 2.6.5.3-B.2-G 已完成审查、定向修复、全量验证与报告输出；**已停止推进，等待独立源码审查与真机验收**（未提前进入 B.2-H）。
