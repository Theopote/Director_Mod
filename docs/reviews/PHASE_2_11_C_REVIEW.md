# Phase 2.11-C — 视频导出系统最终审查与稳定性收尾报告

> **工作原则**：Audit First、Fix Only Confirmed Issues（不重构渲染管线、不新增无关导出格式、不降低分辨率/光影质量、不以固定 sleep 或丢帧掩盖同步与编码问题）
> **前置状态**：Phase 2.11-A（27/27 正式冻结）、Phase 2.11-B（粗略真机基本通过，条件性冻结）

---

## 1. 审查基准 Commit SHA

- **开发前实际 HEAD**：`6505c39d54ab5a6b8b22c0745690c0993e7a61a0`（`Phase 2.11-B: large-project stability audit, lightweight section/timeline diagnostics, stress tests, and review report`）
- **保留策略**：完整保留全部已有功能、Sodium/Iris/BSL 景深兼容、性能优化及并行推进的演员动画资产改动。

---

## 2. 视频导出完整链路

```text
VideoExportManager.start(settings)
  ├── Preflight & Freeze (Client Thread):
  │     ├── VideoExportSettings.validate() + VideoRenderPipeline.runCameraEntryPreflight()
  │     ├── ExportTimelineSnapshot(model)          [冻结工程副本，隔离运行时编辑]
  │     ├── VideoExportPlaybackState.capture()     [保存并暂停实时播放]
  │     ├── TimelineCameraController.saveStateForExport()
  │     ├── ExportVanillaHudLock.acquire()         [隐藏 HUD 与第一人称手部]
  │     └── PlaybackOrchestrator.onExportStarted()
  ├── VideoExportTask.run() (Worker Thread):
  │     ├── 1) 磁盘空间检查 ExportDiskSpace.require(...)
  │     ├── 2) 音频离线混音 TimelineAudioExporter.exportWav(settings, startTime, endTime)
  │     ├── 3) 编码器初始化 FFmpegVideoEncoder.init(...) -> StagedVideoOutput (同目录临时文件)
  │     ├── 4) ExportFrameSequence.render(startTime, totalFrames, fps):
  │     │       └── VideoRenderPipeline.renderChannels(t, settings)
  │     │             ├── OffscreenVideoRenderer.render() (自定义/4K 分辨率离屏目标 + Iris 深度版本防碰撞)
  │     │             ├── GameRendererMixin.director$onRenderWorldHead -> bindPlayheadOrThrow(t) + applyCamera + driveWorldAtBoundPlayhead
  │     │             ├── WorldRenderer.render() (含 Iris deferred/composite/final)
  │     │             ├── GameRendererMixin.director$applyDepthOfField -> CameraDepthOfField.render()
  │     │             └── GameRendererMixin.director$onRenderWorldTail -> awaitScene() -> captureMainFramebuffer()
  │     ├── 5) encoder.finish() -> 关闭 stdin -> waitForExitOrThrow() -> StagedVideoOutput.commit() 原子发布
  │     └── 6) finally: 失败/取消调用 encoder.abort() + 删除临时 WAV
  └── VideoExportManager finally (Client Thread, 逐项 try/catch 隔离恢复):
        ├── VideoRenderPipeline.releaseRenderTargets() (CameraDepthOfField.close + OffscreenVideoRenderer.close)
        ├── ExportTimelineSnapshot.close()
        ├── TimelineCameraController.restoreStateAfterExport()
        ├── VideoExportPlaybackState.restore()
        ├── PlaybackOrchestrator.onExportFinished()
        ├── RenderOverrideSnapshots.resyncAfterVideoExport()
        └── ExportVanillaHudLock.release()
```

---

## 3. 导出时间及帧数计算规则（A）

- **时间范围**：支持全时间线（`RANGE_TIMELINE`：`[0, timelineDuration)`）与自定义区间（`RANGE_CUSTOM`：`[customStartTime, customEndTime)`），区间采用左闭右开语义。
- **帧数计算公式**（`VideoExportSettings.frameCount(start, end, fps)`）：
  ```java
  double exactFrames = ((double) end - start) * fps;
  double nearest = Math.rint(exactFrames);
  double frames = Math.abs(exactFrames - nearest) <= 0.00001 ? nearest : Math.ceil(exactFrames);
  int totalFrames = Math.max(1, (int) frames); // 上限 MAX_EXPORT_FRAMES = 1_000_000
  ```
  - 浮点边界容差 `1e-5` 防止如 `10.0f * 30` 因浮点误差多出 1 帧；非整数时长（如 `1.05s @ 30fps = 31.5`）向上取整为 `32` 帧；极短有效区间（如 `0.01s`）安全产出 `1` 帧；`end <= start`、负时间、非有限值或非法帧率在启动前直接拒绝。
- **逐帧时间步进公式**（`ExportFrameSequence.render(start, count, fps)`）：
  - 第 `index` 帧（`0 <= index < totalFrames`）：`t(index) = (float) (start + index / (double) fps)`。
  - **首帧时间**：`start`（无首帧重复）。
  - **末帧时间**：`start + (totalFrames - 1) / (double) fps`（严格 `< start + totalFrames / (double) fps`，无末帧重复）。
  - **视频理论时长**：`totalFrames / (double) fps` 秒，与实时播放速度（`playbackSpeed`）完全解耦，且不同帧率（30/60 FPS）在共享时刻（如 `t = 1.0s, 2.0s`）产生完全一致的场景采样。

---

## 4. 场景就绪与抓帧机制（B / C / G）

- **单帧就绪门控**（`VideoRenderPipeline.awaitScene`）：综合检查 `PointLightRuntime.awaitTerrain()`、`SeasonWorldEffects.awaitTerrain()`、`WholeContainerRenderSections.pendingCount(world)`、`ExportCameraChunkStreamer` 收敛及两帧稳定门控 `ExportSceneReadiness`；等待期间每 1 秒回报进度并由 `ExportCaptureWait.await(...)` 轮询 `VideoExportManager::checkCanceled`，超时抛出明确带诊断信息的异常，不静默写入未就绪帧。
- **分辨率、宽高比与编码参数校验**：`VideoExportSettings.validationErrorKey()` 校验分辨率 `[16, 8192]`、H.264/WebM 偶数尺寸、CRF（H.264 `0..51` / WebM `0..63`）、x264 preset 白名单、采样率 `[8000, 192000]` 与声道数 `1..2`；`OffscreenVideoRenderer` 结合 `ExportRenderDimensions` 确保投影矩阵宽高比与离屏目标尺寸一致且与 Iris 深度版本不碰撞。
- **编辑辅助元素隔离（G）**：经代码核实，`DirectorRendererRegistry`、`GizmoRenderEvents`、`ActorSelectionOutline`、`ActorPathRenderer`、`CameraPathRenderer`、`CameraHudOverlayRenderer`、`VoxelGizmo`、`VoxelRenderer`（编辑网格/预览）、`WorldFocusHighlightOverlay` 均在 `isExporting() || isExportWorldPass()` 时隐藏编辑辅助，同时保留正式体素图形、演员、道具、灯光与粒子动画；`ExportVanillaHudLock` 隐藏 HUD 与第一人称手部。

---

## 5. 音频混合与同步机制（D）

- **离线解码与混音**（`TimelineAudioExporter`）：在导出帧渲染前将时间线音频事件（原版 OGG 音效，跳过静音轨道与禁用事件）离线解码并按 `(long) Math.floor(((double) ev.timeSec - startTimeSec) * sampleRate)` 调度混音至临时 16-bit PCM WAV（校验 RIFF WAV 4 GiB 上限）。
- **音画时长对齐**（`FFmpegVideoEncoder.buildCommand`）：启用音频时向 FFmpeg 传递 `-map 0:v:0 -map 1:a:0 -c:a aac -b:a 192k -af apad -t <totalFrames / (double) fps>`，确保音频短于视频时自动静音补齐（不截断视频）、音频长于视频时严格按视频理论时长裁切（不延长视频），无固定人工偏移量。
- **临时文件清理**：`TimelineAudioExporter.exportWav` 在异常退出时通过 `finally` 立即删除未完成 WAV；`VideoExportTask` 在结束、取消或失败的 `finally` 中通过 `Files.deleteIfExists(audioWav)` 清理临时 WAV。

---

## 6. FFmpeg 编码及输出文件安全机制（E）

- **路径解析**（`FFmpegLocator`）：依次查找 `-Ddirector.ffmpeg` JVM 属性 → 游戏目录相对路径（`ffmpeg.exe`、`ffmpeg/bin/ffmpeg.exe` 等）→ 系统 `PATH`，提供 `verifyExecutable` 验证。
- **流消费与背压防死锁**：`FFmpegVideoEncoder` 使用 `redirectErrorStream(true)` + 独立 `drainThread` 持续消费 FFmpeg 输出并保留尾部诊断日志；RGBA 帧经 1 MiB `BufferedOutputStream` 同步写入 stdin，天然形成背压，并由 `ExportIoWatchdog` 监控 I/O 停滞超时。
- **原子发布与原文件保护**（`StagedVideoOutput`）：始终写入目标同目录隐藏临时文件 `.director-export-*.mp4`，仅在 `encodedFrames == expectedFrames` 且 `ffmpegProcess.exitValue() == 0` 后执行 `ATOMIC_MOVE`（不支持时采用备份+回滚策略）；编码失败、超时或取消时绝不截断或删除用户原有的目标视频文件，并自动清理临时文件。
- **进程退出保护**：`requestAbort()` 与 `abort()` 调用 `process.destroyForcibly()` 并等待退出，防止僵尸 FFmpeg 进程残留。

---

## 7. 导出取消及异常恢复流程（F / H）

- **阶段可取消性**：准备、音频混音、场景就绪等待、逐帧渲染、编码写入与收尾均调用 `checkCanceled()`；取消具有幂等性，且导出期间禁止启动并发导出任务。
- **进度安全**：`VideoExportTask` 按 `audioWeight + (1 - audioWeight) * progress` 单调汇报进度，`seconds = Math.max(0.001, ...)` 防止除零，`onCompleted(true, ...)` 仅在 `encoder.finish()` 成功发布最终文件后触发。
- **逐项隔离恢复**：`VideoExportManager` 的 `finally` 块在客户端线程对 `releaseRenderTargets`、`ExportTimelineSnapshot.close`、`restoreStateAfterExport`、`VideoExportPlaybackState.restore`、`PlaybackOrchestrator.onExportFinished`、`RenderOverrideSnapshots.resyncAfterVideoExport`、`ExportVanillaHudLock.release` 逐一 `try/catch` 隔离，任一环节失败不阻断后续状态恢复。

---

## 8. 资源生命周期表

| 资源 | 创建时机 | 释放时机 | 异常/取消隔离 |
|---|---|---|---|
| `ExportTimelineSnapshot` | 导出启动冻结 | `VideoExportManager.finally` | 独立 `try/catch`，不污染原工程 |
| 临时音频 WAV (`timeline_audio_*.wav`) | `TimelineAudioExporter.exportWav` | `VideoExportTask.finally` | 混音失败亦由内部 `finally` 删除 |
| 暂存视频文件 (`.director-export-*.mp4`) | `StagedVideoOutput.video` | 成功则原子替换目标；失败/取消 `close()` 删除 | 保留用户原有文件 |
| FFmpeg 子进程 & `drainThread` & `ExportIoWatchdog` | `FFmpegVideoEncoder.init` | `finish()` 正常退出或 `abort()` 强杀 | UI 线程 `requestAbort()` 立即解阻写管道 |
| `OffscreenVideoRenderer` & `CameraDepthOfField` | 离屏/景深首帧按需创建 | `VideoRenderPipeline.releaseRenderTargets()` | 内部 `try/finally` 互不掩盖 |
| `BlockParticleBudget` 导出会话 | 导出启动 | 导出结束/取消 | 恢复实时预览预算窗口 |

---

## 9. 已确认缺陷及潜在风险

- **已确认 P0 缺陷**：**0 项**。
- **已确认 P1 缺陷**：**0 项**。
- **已确认 P2 缺口（已补齐）**：
  - 新增综合收尾测试 `Phase211CVideoExportClosureTest`，覆盖帧数/非整数时长/非零起点/30-60 FPS 共享时刻、非法参数拒绝、FFmpeg 参数构造（CRF/preset/apad/-t/+faststart）、中文与空格路径、编码失败保护原文件、取消幂等、冻结快照隔离、重复导出生命周期，以及基于本地真实 `run/ffmpeg.exe` 的合成 MP4+WAV 真实编码与流校验。
- **P3 观察项（非缺陷，暂不修改）**：
  1. `VideoExportTask` 在调用 `encoder.finish()` 前将进度条置为 `1.0f`（文案为「正在编码封装」），仅在 `encoder.finish()` 成功后切换为「完成」并触发 `onCompleted`；用户感知清晰，无提前宣称完成问题。
  2. 真实 Minecraft 客户端下的 30/60 FPS 视觉-音频主观同步误差与 4K + Sodium + Iris + BSL 成片画质须由真机实测确认。

---

## 10. 实际修改文件及原因

| 文件 | 类型 | 修改原因 |
|---|---|---|
| `src/test/java/com/director/export/video/Phase211CVideoExportClosureTest.java` | 新增 | 覆盖 Phase 2.11-C 视频导出收尾全部 8 组回归场景（含真实 `run/ffmpeg.exe` 合成媒体编码验证） |
| `docs/reviews/PHASE_2_11_B_REVIEW.md` | 修改 | 更新 2.11-B 验收状态为「粗略真机基本通过，条件性冻结并进入 2.11-C」，保留 30 项压力清单待补充观察 |
| `docs/reviews/PHASE_2_11_C_REVIEW.md` | 新增 | 本审查报告 |

> 生产代码修改：**0 个文件**（严格遵守 Audit First、Fix Only Confirmed Issues）。

---

## 11. 保持冻结的模块

容器建造与拆除、渲染管线与性能优化、演员基础系统、摄像机与光学景深（含 Iris 1.9.7 兼容）、灯光系统、跨模块时间线调度及视频导出核心实现本轮均保持**零改动冻结**。

---

## 12. 新增自动化测试

- `src/test/java/com/director/export/video/Phase211CVideoExportClosureTest.java`（**8 / 8 通过，0 跳过**）：
  1. 帧数计算、非整数时长、非零起点及 30/60 FPS 共享时刻一致性。
  2. 非法导出设置（奇数尺寸、零长区间、越界 CRF、错误后缀）启动前拦截。
  3. FFmpeg 命令参数构造（CRF、preset、`-af apad`、`-t`、`+faststart`、中文与空格路径）。
  4. 编码非零退出失败时完整保留用户原有输出文件并清理临时文件。
  5. 取消幂等性与后续帧写入阻断。
  6. `ExportTimelineSnapshot` 冻结隔离与原工程零脏标记。
  7. 连续 3 轮导出起止生命周期资源清理。
  8. 真实 `run/ffmpeg.exe` 合成 64×64 @ 30 FPS RGBA + 48 kHz 立体声 WAV 编码为中文空格路径 MP4 并经 `ffmpeg -i` 验证流信息。

---

## 13. 真实 FFmpeg 测试结果

本机检测到 `run/ffmpeg.exe`，`realFfmpegEncodesSyntheticRgbaAndWavToPlayableMp4WithChineseSpacePath` **已真实执行并通过**：
- 成功在含中文与空格路径（`中文 目录/合成 验收 30fps.mp4`）生成可解析 MP4 文件（体积 > 1 KB）。
- `ffmpeg -hide_banner -i` 探测确认：
  - 视频流：`h264`，分辨率 `64x64`，帧率 `30 fps`。
  - 音频流：`aac`（来自 48 kHz 立体声 16-bit PCM WAV 1 kHz 同步脉冲）。
  - 封装时长：`Duration: 00:00:01.xx`，与 30 帧 @ 30 FPS 理论时长 `1.0s` 一致。

> 注：合成媒体测试仅验证 FFmpeg 编码与封装链路，不替代真实 Minecraft GPU 渲染、光影与游戏内音画同步真机验收。

---

## 14. 全量测试及构建结果

执行命令：`.\gradlew.bat --no-daemon test remapJar`

- **构建结果**：`BUILD SUCCESSFUL in 2m 21s`
- **全量自动化测试**（解析 `build/test-results/test/TEST-*.xml`）：
  - 测试套件总数：**645**
  - 测试用例总数：**4,496**
  - 通过：**4,492**
  - 失败：**0**
  - 错误：**0**
  - 跳过：**4**（均为既有环境依赖跳过，无新增跳过）
- **新增 2.11-C 专项测试**：`Phase211CVideoExportClosureTest` **8 / 8 通过（0 跳过）**
- **构建产物**：`build/libs/director-1.0.0.jar`（`23,259,373 bytes` / **22.18 MiB**）

---

## 15. Phase 2.11-C 真机视频导出验收清单

> **真机验收结论（2026-12-30）**：**条件性冻结（PASS WITH AUDIO PENDING）** — 已测试 **26 / 26 通过（0 失败）**，**6 项音频相关项目未测试**（总体验收覆盖率 81.25%）。视频画面输出及导出生命周期验收通过，音频专项（C 组 6 项）列入最终发布前补充验收清单，不作为进入 Phase 2.11-D 的阻塞项。

### A. 基础视频输出（6 / 6 通过）
- [通过] 1080p 30 FPS导出正常
- [通过] 1080p 60 FPS导出正常
- [通过] 4K导出正常
- [通过] 视频分辨率及帧率符合设置
- [通过] 视频首尾及总时长正常
- [通过] 导出文件能够正常播放

### B. 成片视觉质量（7 / 7 通过）
- [通过] 视频画面无拉伸或异常裁切
- [通过] 画面无明显颜色异常
- [通过] 容器建造拆除无缺块或闪烁
- [通过] 演员动作、注视及道具正常
- [通过] 灯光、摄像机及景深效果正常
- [通过] Sodium + Iris + BSL成片正常
- [通过] 成片无编辑辅助元素

### C. 音频及同步（0 / 6 已测试，6 项未测试 — 列入发布前补充验收）
- [未测试] 音频正常进入成片
- [未测试] 多个音频片段播放正常
- [未测试] 静音轨道不会进入成片
- [未测试] 音频与视觉变化无明显偏移
- [未测试] 视频结束时音频处理正常
- [未测试] 无音频工程正常导出

### D. 输出与异常处理（6 / 6 通过）
- [通过] 中文及空格路径导出正常
- [通过] 已有文件覆盖处理正常
- [通过] 导出进度显示正常
- [通过] 导出过程中取消正常
- [通过] 取消后重新导出正常
- [通过] 无效输出路径能够正确提示

### E. 导出后状态恢复（7 / 7 通过）
- [通过] 导出后时间线及摄像机状态正常
- [通过] HUD及编辑辅助正确恢复
- [通过] 导出后可以继续编辑工程
- [通过] 导出不会意外产生未保存标记
- [通过] 连续多次导出正常
- [通过] 不同分辨率交替导出正常
- [通过] 关闭并重开Director后状态正常

---

## 16. 是否建议进入 Phase 2.11-D

- **结论**：**已于 2026-12-30 完成真机画面输出及导出生命周期验收（26/32 通过，0 失败，6 项音频专项待发布前补充验收），视频导出系统条件性冻结，正式进入 Phase 2.11-D（全局编辑体验与创作效率）**。
