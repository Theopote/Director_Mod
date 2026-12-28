# Director Mod — Phase 2.9-D 摄像机系统综合集成审查与最终稳定报告

> **状态**：**代码审查、定向加固与无筛选全项目自动化回归已完成；Minecraft 真机综合验收为 Pending（尚未冻结，不推进至 Phase 2.10）**

---

## 1. 阶段概览与审查基线

| 项目 | 值 |
| --- | --- |
| 阶段名称 | Phase 2.9-D — Camera System Integration Review & Final Stabilization |
| 起始基线 Commit | `dcada8764728d4dc96f13f42e50cf5dc53c91f16` (`origin/main`) |
| 阶段性质 | 跨系统集成审查、稳定性收口、无筛选全项目回归与最终冻结准备（非新功能开发） |
| 受保护冻结基线 | Phase 2.8 演员系统、容器动画系统、Phase 2.9-A / B / C.1 / C.2 / C.3 / C.4 / C.5 |
| Minecraft / Fabric | Minecraft `1.21.10` / Fabric Loader `0.18.4` / Loom `1.14.10` / Gradle `9.9.4` |

---

## 2. Phase 2.9 完整阶段进度索引

| 阶段 | 专项范围 | 真机验收结果 | 当前状态 |
| --- | --- | --- | --- |
| Phase 2.9-A | 摄像机基础采样、控制权与成片预览 | 41/41 (100%) | PASS / Frozen |
| Phase 2.9-B.1 / B.1-R1 | 摄像机片段编辑、同轨拖动、跨轨复制粘贴 | 28+10 (100%) | PASS / Frozen |
| Phase 2.9-B.2 | 多摄像机轨道管理与激活机制 | 26/26 (100%) | PASS / Frozen |
| Phase 2.9-B.3 | 属性面板统一与世界空间辅助显示解耦 | 35/35 (100%) | PASS / Frozen |
| Phase 2.9-C.1 | Custom 关键帧基础编辑与三向联动 | 36/36 (100%) | PASS / Frozen |
| Phase 2.9-C.2 | Custom 路径精细编辑与运动速度控制 | 37/37 (100%) | PASS / Frozen |
| Phase 2.9-C.3 | 摄像机朝向模式、观察目标与构图辅助 | 55/55 (100%) | PASS / Frozen |
| Phase 2.9-C.4 | Dolly / Orbit / Crane / Follow 程序化运镜与转换 | 52/52 (100%) | PASS / Frozen |
| Phase 2.9-C.5 | Recorded 录制生命周期、路径优化与镜头属性复用 | 41/41 (100%) | PASS / Frozen |
| **Phase 2.9-D** | **六种摄像机跨系统集成审查与最终稳定** | **Pending（待用户真机验收）** | **In Review / Pending Acceptance** |

---

## 3. D-01 最终架构审查（六种摄像机与 10 项风险检查矩阵）

覆盖核心类：`TimelineCameraController`、`CameraTrackSampler`、`TimelineCameraPathManager`、`RecordedPathClip`、`PlayerCameraRecorder`、`ProceduralToCustomCameraConverter`、`CameraPathRenderer`、`CameraHudOverlayRenderer`、`CameraClipPropertyClipboard`、`TimelineModelPersistence`、`PlaybackOrchestrator`、`TimelinePlaybackSampler`、`VideoRenderPipeline`、`ExportCameraCoverage`。

| # | 风险检查项 | 审查结果 | 关键代码依据 |
| --- | --- | --- | --- |
| 1 | 是否存在重复的权威采样器 | **PASS** | 实时预览、成片预览与导出均收敛至 `CameraTrackSampler` + `ExportCameraCoverage.holdSample(...)` |
| 2 | 实时预览与视频导出分叉 | **PASS** | `PROGRAM_PREVIEW` 直接调用 `TimelineCameraController.resolveExportSample()`，与 `applySampleForExport()` 共享统一规则 |
| 3 | 依赖播放历史的隐式状态 | **PASS** | 离线查询与导出全部使用 `sampleSnapshot` 及确定性时间轴求值，无逐帧 Lerp 污染 |
| 4 | 脏缓存与失效遗漏 | **PASS** | `onKeyframeChanged()` 清理 `sampler.resetPathState()` 与 `lastLiveProvenance`；`CameraPathRenderer` 使用 `editRevision` 校验 |
| 5 | 跨工程静态状态泄漏 | **发现缺陷 → 已修复 (D-01-F1)** | `CameraClipPropertyClipboard` 未在工程切换/卸载时清理；且 `TimelineCameraController.init(modelB)` 直接切换模型时未调用 `onModelDetached()` 中的静态清理逻辑 |
| 6 | 无效演员 / 组引用处理 | **PASS** | `ActorRuntimeController.sampleHistoricalActorEye(id, time)` 缺目标返回 `null`，`CameraTrackSampler` 安全退化且保持有限值 |
| 7 | `NaN` / `Infinity` / 边界时间 | **PASS** | `TimelinePlaybackSampler.requireFiniteNonNegativeTime` 及各 `CameraPathClip` 对时间、FOV、角度、0 长度片段均做有限值保护 |
| 8 | 编辑器状态与运行时状态混杂 | **发现缺陷 → 已修复 (D-01-F2)** | `CameraClipPropertyClipboard.pasteTo()` 捕获 `before` 后未做差分比较，导致无变化重复粘贴返回 `true` 并产生冗余 Undo/Dirty |
| 9 | 副本可变引用共享 | **PASS** | `CameraClipPropertyClipboard` 深拷贝 `Vec3d`；各 `CameraPathClip` 克隆均独立持有列表/键表 |
| 10 | 异常退出/取消导出恢复 | **PASS** | `VideoRenderPipeline.renderWorld` 在 `try/finally` 中恢复目标；`TimelineCameraController.restoreStateAfterExport` 在 `finally` 恢复时间轴状态 |

---

## 4. 本轮确认缺陷与最小修复记录

本轮严格遵循「有实证缺陷才修改、通过项不重构」原则，仅实施 2 处定向修复：

1. **D-01-F1 (P1) — 跨工程切换时静态剪贴板与编辑态清理补齐**
   - **文件**：`src/main/java/com/director/timeline/playback/camera/TimelineCameraController.java`
   - **问题**：
     - `onModelDetached()` 未调用 `CameraClipPropertyClipboard.clear()`，导致工程 A 复制的 `lookAtActorId` / `lookAtGroupId` 残留至工程 B；
     - `AbstractModelTimelinePlaybackController.init(modelB)` 在直接从工程 A 切换至工程 B（未经过 `init(null)`）时不触发 `onModelDetached()`，导致 `CameraPathRenderer.clearOverlayCache()`、`CameraLookAtTargetPicker.cancel()`、`PlayerCameraRecorder.cancelForProjectSwitch()` 及 `CameraClipPropertyClipboard.clear()` 在直切路径下被跳过。
   - **修复**：在 `onModelDetached()` 中补充 `CameraClipPropertyClipboard.clear()`，并在 `init(TimelineModel model)` 检测到 `this.timelineModel != null` 切换前统一执行上述 4 项跨工程清理。

2. **D-01-F2 (P2) — 镜头属性粘贴无变化时的真 no-op 保护**
   - **文件**：`src/main/java/com/director/ui/properties/adapters/CameraClipPropertyClipboard.java`
   - **问题**：`pasteTo(CameraPathClip target)` 原先仅返回 `before != null`，连续两次粘贴或粘贴完全相同属性时仍返回 `true`，在 `TimelineContextMenuFactory` 中产生空 Undo 记录并标脏工程。
   - **修复**：逐字段对比目标片段粘贴前后状态（通用字段 + Custom/Recorded 专属字段），仅当至少一项属性发生实质变化时返回 `true`。

---

## 5. D-02 多镜头剪辑与多轨道切换验证

- **自动化验证**：`Phase29DCameraIntegrationTest#t02_multiTrackEditingGapsDisabledMutedLockedAndUndoRedo`
- **验证内容**：
  - 同轨空档（`20–40s`）在导出与成片预览下确定性保持前序镜头终点姿态；
  - 禁用片段（Dolly `enabled=false`）被跳过且前导空档退化至首个有效片段起点；
  - 静音摄像机轨道输出为空；锁定摄像机轨道仍可正常播放与导出；
  - 程序化片段原位转换为 Custom 后单步 Undo/Redo 精确恢复原片段与采样结果。

---

## 6. D-03 摄像机与演员协同验证

- **架构核验**：`VideoRenderPipeline.prepareExportFrame(requestedTime, settings)` 先通过 `TimelinePlaybackSampler.bindPlayheadOrThrow(requestedTime)` 绑定唯一 `effectiveTime`，随后 `applyCamera(effectiveTime, settings)` 与 `driveWorldAtBoundPlayhead()` 使用同一时间戳；且 `ActorRuntimeController.sampleHistoricalActorEye(actorId, time)` 直接从 `TimelineModel` 确定性求值演员提交姿态，不存在依赖上一帧实体位置的 1 帧滞后问题。
- **自动化验证**：`Phase29DCameraIntegrationTest#t03_cameraActorSynergyMovingTurningAndMissingTargetFallback`（移动/转向演员、演员缺席/消失安全退化、多次同时间点采样完全一致）。

---

## 7. D-04 摄像机与容器动画协同验证

- **架构核验**：`PlaybackOrchestrator.driveSubsystems` 与 `TimelinePlaybackSampler.driveFullWorldSample` 均以 `TimelineModel.getCurrentTime()` 为唯一时钟源；导出阶段 `VideoRenderPipeline.awaitScene` 同时等待 `WholeContainerRenderSections.pendingCount(world) == 0`、`ExportCameraChunkStreamer` 区块收敛与双通稳定性（`ExportSceneReadiness`），确保容器建造/拆除动画与远距离运动镜头同步就绪后再抓帧。
- **真机项**：容器建造/拆除动画叠加多镜头切点导出纳入下方真机验收清单（Pending）。

---

## 8. D-05 摄像机与环境、灯光协同及导出隔离验证

- **导出与成片预览隔离**：
  - `CameraPathRenderer.shouldRenderEditingOverlay()` 显式拒绝 `VideoExportManager.isExporting()` 与 `isProgramPreviewMode()`；
  - `CameraHudOverlayRenderer.render()` 在 `VideoExportManager.isExporting()` 时直接返回，构图辅助线绝不进入导出帧；
  - `ActorPathRenderer` 与 `DirectorRendererRegistry` 均具备导出期编辑辅助拦截。
- **自动化验证**：`Phase29DCameraIntegrationTest#t04_programPreviewOverlayIsolationAndCompositionGuideNonDirty`（验证成片预览关闭编辑辅助线，切换构图辅助线不产生 `editRevision` 变化 / 不标脏工程）。

---

## 9. D-06 成片预览与视频导出一致性验证

- **自动化验证**：`Phase29DCameraIntegrationTest#t01_sixtySecondSixCameraIntegrationDemoDeterministicConsistency`
- **覆盖维度**：
  - 在 60 秒 6 种摄像机综合时间线上，针对 `24 FPS`、`30 FPS`、`60 FPS` 帧时刻及全部片段/切点边界（`0s, 8s, 20s, 30s, 40s, 50s, 60s`）；
  - 对比正向导出采样、反向导出采样、随机跳转 `PROGRAM_PREVIEW` 实时采样，逐项校验 `Position (X/Y/Z)`、`Yaw`（含 `±180°` 跨越）、`Pitch`、`Roll`（含 `LEVEL_HORIZON` 强制 0）、`FOV`；
  - 全部通过，最大误差 `< 1e-3`（位置）/ `< 0.05°`（角度与 FOV）。

---

## 10. D-07 长时间编辑与性能稳定性评估

- **自动化验证**：`Phase29DCameraIntegrationTest#t06_longSessionHighFrequencySeekAndProjectSwitchStability`
- **结果**：
  - 在 60 秒 6 摄像机工程上执行 `2,000` 次高频率随机时间点采样，全部返回有限有效样本且无异常、无每帧路径重建风暴；
  - 连续执行 `50` 次工程切换（Project A ↔ Project B）+ 录制发起/取消循环，退出后 `PlayerCameraRecorder.active() == false`、`bufferedSampleCount() == 0`、`CameraClipPropertyClipboard.hasData() == false`，无残留状态。

---

## 11. D-08 工程持久化与跨工程隔离验证

- **自动化验证**：
  - `Phase29DCameraIntegrationTest#t05_clipboardNoOpGuardAndCrossProjectLeakPrevention`：验证首次粘贴生效、重复粘贴 no-op、直接切换工程与卸载工程均清空剪贴板；
  - `Phase29DCameraIntegrationTest#t07_sixtySecondSixCameraFullPersistenceRoundTripAndSamplingParity`：完整序列化并反序列化包含全部 6 种摄像机与非默认激活轨道（Camera 2）的 60 秒工程，验证恢复后 `activeCameraTrackId`、所有片段数量与参数以及 `0–60s` 采样结果与保存前完全一致。

---

## 12. 60 秒六种摄像机综合创作验收工程搭建指南

供真机综合验收使用（工程名建议：`Director Camera Integration Demo`，时长 `60s`）：

| 时间段 | 轨道 | 镜头类型 | 创作配置建议 |
| --- | --- | --- | --- |
| `0–8s` | Camera 1 | **Dolly** | 从建筑外部缓慢向前推进，开启 `EASE_IN_OUT`，自定义 FOV（如 `65°`） |
| `8–20s` | Camera 1 | **Orbit** | 围绕正在建造的建筑环绕 `240°`，开启水平地平线 |
| `20–30s` | Camera 2 | **Crane** | 通过轨道切换/切点切至 Camera 2，从地面升至建筑顶部 |
| `30–40s` | Camera 2 | **Follow** | 跟随沿路径行走/转身的演员，叠加偏移关键帧与平滑参数 |
| `40–50s` | Camera 1 | **Recorded** | 切回 Camera 1，使用自由录制穿行镜头并设置裁切与平滑 |
| `50–60s` | Camera 1 | **Custom** | Bezier 曲线 + 等弧长匀速 + 观察建筑中心 + 水平地平线收尾 |
| `5–30s` / `45–58s` | Container | 建造 / 拆除动画 | 与 Orbit / Crane / Recorded / Custom 镜头重叠播放 |
| `10–45s` | Actor | 演员路径与动作 | 与 Follow 镜头及 Custom 观察目标联动 |
| `0–60s` | Environment / Light | 昼夜、天气、季节与点光源 | 覆盖镜头切点与高光/暗场变化 |

---

## 13. 无筛选全项目自动化测试与构建实测数据

执行命令：

```powershell
.\gradlew.bat --no-daemon cleanTest test remapJar
```

| 指标 | 实测结果 |
| --- | --- |
| 构建状态 | **BUILD SUCCESSFUL**（耗时 `2m 16s`） |
| 全项目测试套件数 | `591` |
| 全项目测试总数 | `4,091` |
| 通过数 | `4,087` |
| 失败 / 错误 | `0 / 0` |
| 跳过数（环境依赖，不计入通过） | `4` |
| 摄像机相关套件 / 用例 | `38` 套件 / `329` 用例（`0` 失败、`0` 跳过） |
| Phase 2.9-D 新增集成用例 | `Phase29DCameraIntegrationTest`：`7 / 7` 通过 |
| 构建产物 | `build/libs/director-1.0.0.jar`（`22,549,914` bytes / `21.5 MiB`） |

4 项既有环境依赖跳过用例明细（未新增任何跳过项）：
1. `com.director.actor.asset.Phase28C24FinalSealTest#t02_sharedModelTexturePathSecurityRefusesArchive()`（Windows 符号链接创建权限依赖）
2. `com.director.export.video.FFmpegVideoEncoderIntegrationTest#actualH264AacRoundTripPreservesFrameCountPadsAudioAndWritesFaststartMetadata()`（本地 FFmpeg 可执行文件依赖）
3. `com.director.export.video.FFmpegVideoEncoderIntegrationTest#webmRetainsActualAlphaWhenDecodedWithLibvpx()`（本地 FFmpeg 可执行文件依赖）
4. `com.director.export.video.FFmpegVideoEncoderIntegrationTest#sixtyFpsOutputKeepsEveryFrameWhenInputArrivesAtFortyFps()`（本地 FFmpeg 可执行文件依赖）

---

## 14. Minecraft 客户端真机验收清单（状态：Pending）

> 以下所有真机项当前均为 **Pending**，须由用户在真实 Minecraft 客户端中完成验证后方可签署最终冻结。

- [ ] **A. 60 秒六种摄像机完整播放与切点**：`0–8s Dolly` → `8–20s Orbit` → `20–30s Crane` → `30–40s Follow` → `40–50s Recorded` → `50–60s Custom` 连续播放、暂停、反向拖动及随机跳转画面稳定无跳变。
- [ ] **B. 跨系统协同（演员 + 容器 + 灯光 + 环境）**：Follow 与 Custom 追踪移动演员无 1 帧滞后；容器建造/拆除动画与摄像机运动同步；昼夜/天气/季节/点光源与镜头切点协同正常。
- [ ] **C. 成片预览与视频导出一致性**：开启成片预览核对构图与切点后导出 MP4（测试 24/30/60 FPS），确认成片画面与成片预览一致，且无路径线、控制柄、构图辅助线或本地玩家模型混入导出视频。
- [ ] **D. 剪贴板与跨工程隔离**：复制含演员绑定的镜头属性，重复粘贴至同一片段不产生多余 Undo；切换至另一工程后粘贴按钮不可用且不带入旧工程演员 UUID。
- [ ] **E. 工程保存重开与异常恢复**：保存并重新打开 60 秒工程、另存为新工程、取消导出及退出重进世界后，激活轨道、全部 6 种摄像机参数及世界环境状态恢复完整。
- [ ] **F. 长时间编辑稳定性与光影兼容**：连续拖动、切换模式、录制/取消、Undo/Redo 与 Iris 光影开关切换无明显掉帧或状态卡死。

---

## 15. 冻结前提与后续边界

- 当前 **不将 Phase 2.9-D 标记为最终 PASS**，亦 **不提前推进至 Phase 2.10**。
- 待用户完成第 14 节真机验收且无 P0/P1 阻塞缺陷后，即可正式冻结 Phase 2.9 摄像机系统基线。
