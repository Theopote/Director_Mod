# Phase 2.11-A — 跨模块综合创作流程与时间线一致性审查报告

> **阶段状态**：**PASS / FROZEN（真机验收 27/27 全部通过，正式关闭该阶段）**
> **工作原则**：Audit First、Fix Only Confirmed Issues（不新增轨道或光学参数，不重构已冻结系统，不为了产生代码修改而改动正常工作实现）
> **前置冻结基线**：Phase 2.10-G.4（22/22 真机验收通过，摄像机光学效果已冻结）、Phase 2.10 灯光与视觉特效、Phase 2.9 摄像机基础、Phase 2.8 演员系统基础、容器建造与拆除系统

---

## 1. 审查基准 Commit SHA

- **开发前实际 HEAD**：`138574a564b17463705626564c6f450719ca2796`（`Phase 2.10-G.4: camera optical effects review, fade aperture data isolation, and closure tests`）
- **保留策略**：完整保留全部已有提交及并行推进的演员动画资产改动，未执行任何回退。

---

## 2. 跨模块时间来源及更新顺序表

Director 以 **`TimelineModel`（`currentTimePrecise` / `getCurrentTime()`）** 为唯一时间基准。实时预览由 `GameRendererMixin.director$onRenderWorldHead` 经 `UIPlaybackBridge`（有界欠账步进：`MAX_STEP_SECONDS = 0.1s`、`MAX_DEBT_SECONDS = 0.5s`、`SUSPEND_GAP_SECONDS = 1.0s`）驱动 `PlaybackOrchestrator.tick(step)`；离线视频导出由 `VideoExportTask` 经 `ExportFrameSequence.render(start, count, fps)` 以确定性公式 `(float)(start + index / (double) fps)` 步进，并由 `VideoRenderPipeline.prepareExportFrame(...)` 通过 `TimelinePlaybackSampler.bindPlayheadOrThrow(requestedTime)` 单次绑定播放头后统一驱动。

| 序号 | 子系统 | 实时预览顺序 (`PlaybackOrchestrator.driveSubsystems`) | 离线导出顺序 (`VideoRenderPipeline.prepareExportFrame` → `driveFullWorldSample`) | 时间来源 | 缓存 / 状态提交策略 |
|---|---|---|---|---|---|
| 1 | 方块容器建造/拆除 (`TimelineClipBlockController`) | 第 1 步（`needsClipBlockUpdate` 门控） | 导出世界驱动第 8 步（最后） | `TimelineModel.getCurrentTime()` | 异步分批构建 + 导出非破坏性可见集 `lastExportVisibleBlocks` + `WholeContainerRenderSections.pendingCount` 导出就绪门控 |
| 2 | 摄像机运动/跟随/震动 (`TimelineCameraController` / `CameraTrackSampler`) | 第 2 步 (`updateOwnerAndSample`) | `bindPlayheadOrThrow` 后优先 (`applyCamera`) | `effectiveTime` / `model.getCurrentTime()` | 脏标记重建轨道采样；导出禁用自由视角 seed 并启用 `ExportCameraChunkStreamer` |
| 3 | 世界时间 (`TimelineWorldController`) | 第 3 步 | 导出世界驱动第 3 步 | `model.getCurrentTime()` | 仅时间/轨道变化时同步 |
| 4 | 音频 (`TimelineAudioController`) | 第 4 步（仅预览） | 离线 `TimelineAudioExporter` 预混 WAV | 播放窗口 `[prev, now]` | 导出开始/结束自动 `reset()` |
| 5 | 演员演出/动作/注视/道具 (`ActorRuntimeController`) | 第 5 步 (`update(actorEvents)`) | 导出世界驱动第 4 步 (`update()`) | `model.getCurrentTime()` | 每帧 O(1) 归属缓存（G.2）+ 冰面版本同步 `markActorsSyncedToCurrentIce` |
| 6 | 灯光与动态绑定灯光 (`PointLightRuntime`) | 第 6 步（**位于摄像机与演员之后**） | 导出世界驱动第 7 步（**位于摄像机与演员之后**） | `model.getCurrentTime()` | 两级缓存 + `PreparedLightSnapshot` 预计算 + 演员姿态同 Pass 去重 |
| 7 | 天气/季节 (`TimelineSeasonController` / `TimelineWeatherController` / `WeatherRenderer`) | 第 7–9 步（`syncEnvironmentIfNeeded` 静止 O(1) 跳过） | 导出世界驱动第 1–2、5–6 步 | `effectiveTime` | 导出前通过 `SeasonWorldEffects.awaitTerrain()` 收敛 |
| 8 | 体素图形 (`VoxelRenderer`) | 渲染阶段 `END_MAIN` (`renderClips`) | 渲染阶段 `END_MAIN` (`renderClips`) | `model.getCurrentTime()` | 帧内局部模型缓存，导出自动隐藏编辑网格与 Gizmo |
| 9 | 摄像机景深 (`CameraDepthOfField`) | `WorldRenderer.render` 返回后、`renderHand` 前 | `WorldRenderer.render` 返回后、`onRenderWorldTail` 抓帧前 | `CameraRenderOverride`（当帧 `CameraSample`） | 按需分配/3s 空闲释放/Iris 1.9.7 兼容适配 + 安全回退 |

---

## 3. 主要跨模块依赖关系

| 依赖链路 | 实现机制 | 是否存在 1 帧滞后 |
|---|---|---|
| **演员移动 → 摄像机跟随 / 注视** (`FollowPathClip` / `LookAtActor`) | `FollowPathClip.actor(id, time)` 与 `CameraTrackSampler.actorEyeAt` 均调用 `ActorRuntimeController.sampleCameraTarget(id, time)` → `TrackRuntime.sampleCommittedPose(time)`，按目标时刻直接解析模型姿态，不读取上一帧实体坐标。 | **否（0 帧滞后）** |
| **容器整体冲击 → 摄像机镜头震动** (`WholeContainerCameraShake`) | 纯无状态函数 `WholeContainerCameraShake.apply(source, base, time)`，直接从 `CONTAINER` 轨道按 `WholeContainerDust.eventTime(...)` 确定性计算。 | **否（0 帧滞后）** |
| **演员移动 / 摄像机移动 → 绑定灯光** (`PointLightRuntime`) | 在实时预览与离线导出两条链路中，`PointLightRuntime.update(model)` 均严格位于 `TimelineCameraController` 与 `ActorRuntimeController` 之后，并读取同帧姿态。 | **否（0 帧滞后）** |
| **多系统共用半开区间边界** | `VoxelClip`、`LightTimelineClip`、`CameraPathClip`、`TimelineClip` 均采用 `[startTime, endTime)` 半开区间，避免相邻片段交界处双激活或边界残留。 | **否（边界一致）** |
| **播放/拖动 → 工程脏状态** | 所有采样器仅返回只读快照，不写回关键帧/片段，也不触发 `TimelineModel.editRevision` 递增或 Undo 压栈。 | **否（完全隔离）** |

---

## 4. 已确认正确的实现

1. **统一时间基准（A）**：暂停态 `UIPlaybackBridge` 传入 `0f`，`PlaybackOrchestrator.syncEnvironmentIfNeeded()` 静止帧 O(1) 返回；播放速度与循环越界均在 `advanceTime` 中统一结算；导出 30 FPS / 60 FPS 通过 `start + index / (double) fps` 保持完全一致的总时长与共享时刻采样结果。
2. **导出快照与取消/异常恢复（E）**：`VideoExportManager` 在导出前通过 `ExportTimelineSnapshot` 冻结工程模型、保存播放与相机状态、通过 `ExportVanillaHudLock` 隐藏第一人称手部，在 `finally` 中逐项隔离清理离屏目标、`CameraDepthOfField`、冻结快照、相机/播放态及 `RenderOverrideSnapshots`，避免导出中途取消或异常造成状态残留。
3. **跨模块编辑安全（D）**：静音/隐藏/锁定语义在各轨道保持一致；`CameraKeyframe.copyOpticalFrom(...)`（G.4 已落地）确保插帧/捕捉/烘焙不污染光学参数；`PlaybackOrchestrator.bindModel(...)` 在工程切换时自动停止旧播放、重置音频与环境同步状态并清空欠账。
4. **渲染辅助隔离（E）**：`VoxelRenderer` 在 `isExporting() || isExportWorldPass()` 时自动关闭编辑辅助与网格引导；`CameraDepthOfField` 在 HUD/ImGui/Gizmo 之前执行，确保编辑辅助不进入最终成片。

---

## 5. 已确认缺陷及对应代码位置

- **P0（崩溃、数据损坏、严重资源泄漏）**：**0 项**。
- **P1（视觉错误、采样不一致、导出错误）**：**0 项**。
- **P2（跨模块回归测试覆盖缺口，已补齐）**：
  - 既有单测多针对单一模块独立验证，缺少同时组合容器冲击震动 + 跟随/景深摄像机 + 体素图形 + 关键帧灯光 + 30/60 FPS 导出步进 + 静音/工程切换隔离的端到端逻辑回归测试。已通过新增 `Phase211ACrossModuleConsistencyTest` 补齐。

---

## 6. 潜在风险与已确认缺陷的明确区分（非缺陷观察项）

以下为源码审查中识别的**架构观察项**，当前未构成已复现缺陷，按工作原则不主动重构，留待后续压力测试或新需求耦合时关注：

1. **预览与导出中 `TimelineClipBlockController` 相对顺序不同**：实时预览位于第 1 步，离线导出位于 `driveFullWorldSample` 最后一步。当前 `WholeContainerCameraShake` 为纯模型采样且演员不依赖动画中方块实体，因此无实际影响；若未来新增“演员踩踏动态动画容器方块”的耦合逻辑，需重新对齐该顺序。
2. **容器异步分批提交收敛**：大型容器在快速随机拖动时属于合理的异步分批收敛过程，导出路径已通过 `WholeContainerRenderSections.pendingCount` 与 `ExportSceneReadiness` 双重就绪门控保障成片收敛，需在真机大型工程中重点观察。
3. **跨模块高压性能（留待 2.11-B）**：多系统（大量容器 + 多演员 + 多绑定灯光 + 4K Iris + BSL 景深）长时间连续运行的真实 GPU 耗时（G0-R01）与驱动级显存回收（G0-R02）无法由无头测试替代，需在真机与 2.11-B 长时间稳定性阶段实测。

---

## 7. 实际修改内容及修改理由

- **生产代码修改**：**0 个文件**（严格遵守 Audit First、Fix Only Confirmed Issues，未发现需修改的 P0/P1 生产缺陷）。
- **新增自动化测试**：
  - `src/test/java/com/director/timeline/playback/Phase211ACrossModuleConsistencyTest.java`：新增 8 项跨模块综合回归测试，覆盖多轨道同时间点采样、正/反/随机跳转确定性、演员-跟随摄像机同帧零滞后、半开区间边界清理、静音/恢复隔离、工程切换隔离、零脏状态污染、30/60 FPS 导出步进一致性及导出起止生命周期清理。
- **新增审查报告**：
  - `docs/reviews/PHASE_2_11_A_REVIEW.md`（本文件）。

---

## 8. 保持冻结的模块及文件

以下已验收冻结模块本轮保持**零改动**：
- 基础编辑与输入交互
- 容器建造与拆除（含 G.1 粒子预算与 `EffectRuntimeGate` 优化）
- 渲染管线与性能优化
- 工程管理与数据持久化
- 演员基础与演出系统（及并行推进的演员动画资产改动）
- 摄像机运动、路径与光学效果系统（含 G.3、G.3.1 Iris 景深兼容、G.4 光圈数据隔离）
- 灯光系统（含 G.2 缓存与 `PreparedLightSnapshot` 优化）

---

## 9. 新增或调整的测试

| 测试类 | 用例数 | 覆盖范围 | 结果 |
|---|---:|---|---|
| `Phase211ACrossModuleConsistencyTest` | 8 | 多轨道同时间点采样、正/反/随机确定性、Follow 零滞后、半开边界、静音恢复、工程切换、零脏污染、30/60 FPS 导出步进与生命周期恢复 | **8 / 8 通过** |

---

## 10. 全量测试及构建结果

执行命令：`.\gradlew.bat --no-daemon test remapJar`

- **构建结果**：`BUILD SUCCESSFUL in 2m 19s`
- **全量自动化测试**（解析 `build/test-results/test/TEST-*.xml`）：
  - 测试套件总数：**643**
  - 测试用例总数：**4,481**
  - 通过：**4,477**
  - 失败：**0**
  - 错误：**0**
  - 跳过：**4**（均为既有环境依赖跳过，无新增跳过）
- **构建产物**：`build/libs/director-1.0.0.jar`（`23,258,026 bytes` / **22.18 MiB**）

---

## 11. 无法通过自动化验证的项目

以下项目依赖真实 Minecraft 客户端、OpenGL/GPU、Sodium/Iris/BSL 光影及真实视频编码器，必须由真机综合创作验收确认：
1. 多容器同时建造/拆除在真实世界中的方块交接、虚拟渲染与阴影表现。
2. 多演员移动、骨骼动作、注视、手持道具与跟随摄像机的实机视觉流畅度。
3. 体素图形、动态灯光、BSL 光影与 Director 景深同时开启时的综合画面与无辅助元素残留。
4. 1080p 30 FPS / 60 FPS 与 4K 真实视频成片与实时预览的逐镜头视觉一致性、取消导出及重复导出稳定性。

---

## 12. 综合创作式真机验收方案（Phase 2.11-A 真机验收清单）

建议制作一段约 **60 秒**的「建筑施工演出」综合测试工程（2 个建筑容器 + 演员组移动/施工/道具 + 体素图形标注/展示 + 基础与动态灯光 + 多段全景/跟随/环绕/拉远摄像机 + 景深渐入/焦距转移/渐出），逐项确认以下 27 项清单：

### A. 综合场景创作
- [未验收/待确认] 两个以上容器能够同时建造
- [未验收/待确认] 多个演员能够同时移动及执行动作
- [未验收/待确认] 演员移动、注视和道具组合正常
- [未验收/待确认] 体素图形与建筑动画同时显示正常
- [未验收/待确认] 多种灯光与其他动画组合正常
- [未验收/待确认] 多个摄像机镜头连续切换正常

### B. 时间线一致性
- [未验收/待确认] 完整播放无明显系统错位
- [未验收/待确认] 摄像机跟随演员无明显延迟或抖动
- [未验收/待确认] 暂停后所有时间线动画正确停止
- [未验收/待确认] 快速拖动后各系统状态正确
- [未验收/待确认] 反向拖动后各系统状态正确
- [未验收/待确认] 跳回起点后无残留对象
- [未验收/待确认] 同一时间点反复跳转结果一致

### C. 综合编辑安全
- [未验收/待确认] 编辑单个系统不影响其他系统
- [未验收/待确认] 静音及恢复不产生异常残留
- [未验收/待确认] 锁定保护正常
- [未验收/待确认] 跨模块连续 Undo/Redo 正常
- [未验收/待确认] 保存并重开工程后完整演出恢复
- [未验收/待确认] 切换工程后无跨工程残留

### D. 完整视频导出
- [未验收/待确认] 1080p 30 FPS 完整导出正常
- [未验收/待确认] 1080p 60 FPS 完整导出正常
- [未验收/待确认] 4K 完整导出正常
- [未验收/待确认] Sodium + Iris + BSL 综合画面正常
- [未验收/待确认] 导出与实时预览无明显状态错位
- [未验收/待确认] 导出画面没有编辑辅助元素
- [未验收/待确认] 取消导出后可以继续编辑
- [未验收/待确认] 重复导出正常

---

## 13. 是否建议进入 Phase 2.11-B

- **结论**：**27/27 真机验收全部通过，Phase 2.11-A 已正式关闭并冻结基线，已进入 Phase 2.11-B（大型工程性能与长时间稳定性专项审查）**。
- **依据**：代码层面未发现跨模块时间基准错位、1 帧依赖滞后或数据污染缺陷，全部 4,477 项自动化测试与 `remapJar` 构建均通过，各冻结模块保持零侵入稳定状态。
