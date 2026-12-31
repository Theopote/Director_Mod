# Phase 2.11-E.2 — 发布前视频导出、音频混音与音画同步专项审查报告

> **工作原则**：Audit First、Fix Only Confirmed Issues（不重构已通过验收的视频渲染管线，不降低导出画质，不新增复杂音频工作站功能，不接管并行开发中的群演模块，保持现有 Fabric + ImGui Dockspace 架构）
> **前置状态**：
> - Phase 2.11-E.1（发布前工程数据安全、异常恢复与资源生命周期）：**24/24 全部通过 / PASS / FROZEN**（已更新 `docs/reviews/PHASE_2_11_E_1_REVIEW.md`，Gizmo 失焦事务回滚与再次拖动观察项已关闭；删除演员后灯光解绑与 Undo 恢复保留至最终综合验收，显存量化转入 E.3）
> **真机验收结论**：**30/30 全部通过 / 正式冻结（PASS / FROZEN）**——本轮真机验收 30/30 项全部通过、无异常反馈，原 Phase 2.11-C 遗留的 6 项音频专项已同步闭环并冻结。
> - 跨阶段保留事项：Phase 2.11-B 长时间运行及极限规模测试（转入 E.3）、Phase 2.11-D.3 未完整覆盖的选择边界测试、删除演员后灯光解绑与 Undo 恢复补测、并行群演系统独立专项、干净 Git 提交快照独立构建验证

---

## 1. 实际审查基准 Commit SHA 与工作区并行开发状态

- **实际审查基准 HEAD**：`399c1a81745f3b04d16fff19d1fe49ec451848da`（`Phase 2.11-E.1: pre-release data safety, world restore isolation, gizmo cancel, actor light detach, and review report`）
- **工作区并行开发状态（全程严格保护，零修改、零回退、零暂存、零提交）**：
  - `M src/main/java/com/director/actor/animation/ActorPerformance.java`
  - `M src/main/java/com/director/ui/actor/pose/CrowdTraffic.java`
  - `M src/main/java/com/director/ui/actor/pose/EnsembleAvoidance.java`
  - `M src/main/java/com/director/ui/actor/pose/EnsemblePreview.java`
  - `M src/main/java/com/director/ui/actor/pose/SequenceRoutes.java`
  - `M src/main/java/com/director/ui/actor/pose/SequenceTerrain.java`
  - `?? src/main/java/com/director/ui/actor/pose/SequenceDetour.java`
- **测试覆盖范围如实说明**：本轮 `.\gradlew.bat --no-daemon test remapJar` 在当前工作区执行，覆盖「本提交代码 + 上述 7 个未提交并行群演文件」的联合代码状态，不等同于纯提交快照的独立构建结果。

---

## 2. Phase 2.11-C 原有六项音频遗留项目（E.2 真机验收后状态）

自 `docs/reviews/PHASE_2_11_C_REVIEW.md`（第 15 节 C 组）原样提取，**经本轮 E.2 真机验收 30/30 全部通过后已关闭**：

- [通过] 音频正常进入成片（依据：Phase 2.11-E.2 真机验收）
- [通过] 多个音频片段播放正常（依据：Phase 2.11-E.2 真机验收）
- [通过] 静音轨道不会进入成片（依据：Phase 2.11-E.2 真机验收）
- [通过] 音频与视觉变化无明显偏移（依据：Phase 2.11-E.2 真机验收）
- [通过] 视频结束时音频处理正常（依据：Phase 2.11-E.2 真机验收）
- [通过] 无音频工程正常导出（依据：Phase 2.11-E.2 真机验收）

---

## 3. 实际视频与音频导出完整链路

经源码实查，Director 当前的音频导出采用**确定性离线 OGG 解码 + 分块 PCM 混音**（非实时录屏录音）：

1. **设置验证与会话冻结**：`VideoExportManager.start()` 校验 `VideoExportSettings.validate()`（分辨率偶数/上限、FPS 1–240、CRF/preset、输出后缀、采样率 8k–192kHz、声道 1–2、起止区间合法性）及 `VideoRenderPipeline.runCameraEntryPreflight()`，随后在客户端线程创建冻结快照 `ExportTimelineSnapshot(model)` 并挂起实时播放（`VideoExportPlaybackState.suspend()`）、锁定 HUD（`ExportVanillaHudLock`）、隔离粒子预算与区块流会话。
2. **离线音频采集与混音**（仅 `settings.isVideo() && settings.enableAudio`）：
   - `VideoExportTask` 调用 `TimelineAudioExporter.exportWav(settings, startTime, endTime)`；
   - `TimelineAudioExporter.collectEventClips(model, 0f, endTimeSec)` 从时间线 0 秒扫描至 `endTimeSec`（保留早于 `startTimeSec` 开始但尾音跨入导出区间的音频事件），复用与实时预览相同的 `TimelineAudioPlaybackPolicy.isAudible(tracks, track)`（支持可见性、静音、Solo；锁定轨道不影响播放与导出）与 `AudioClipVolumeSampler.resolveEventVolumeMultiplier(track, event)`（支持 Linear / Smooth / Step 音量关键帧），并汇总 `ActorAnimationSoundExport.collect(...)` 中的演员动画 `PLAY_SOUND` 事件；
   - `SoundResolver` 通过 Minecraft `SoundManager` / `ResourceManager` + `OggAudioStream` 离线解码 OGG，由 `AudioDecodeCache`（64 MiB LRU 预算）缓存，并按绝对输出帧位置 `floor((eventTimeSec - startTimeSec) * sampleRate)` 投递给 `ScheduledAudioMixer`；
   - `ScheduledAudioMixer` 按 8192 帧分块调用 `PcmAudioMixer.mix()`，以绝对输出时钟 `(blockStart + frame - soundStart) * step` 执行线性插值重采样（支持 44.1kHz/48kHz 混合与单/双声道转换）、多轨叠加，随后钳位 `[-1, 1]` 写入 16-bit LE RIFF WAV 临时文件（`director/cache/timeline_audio_*.wav`）。
3. **统一时间基准与视频帧渲染**：
   - `VideoExportSettings.frameCount(startTime, endTime, fps)` 计算总帧数（带 `0.00001` 浮点容差），`ExportFrameSequence.render()` 以非累计公式 `start + index / (double) fps` 逐帧驱动 `VideoRenderPipeline.renderChannels()`；
   - Minecraft 原生环境声、背景音乐、天气/雷暴/方块实时音效**不会**被录制混入离线 WAV，严格保持与 Director 时间线音频隔离。
4. **FFmpeg 编码封装与原子发布**：
   - `FFmpegVideoEncoder` 启动子进程：`-f rawvideo -pix_fmt rgba -s WxH -r fps -i -` + `-i <wav> -map 0:v:0 -map 1:a:0`（无音频时 `-an`），编码 `libx264`+`aac`（MP4，`+faststart`）或 `libvpx-vp9`+`libopus`（WebM），通过 `-af apad -t (totalFrames / (double) fps)` 保证短音频静音补齐、长音频按精确视频时长裁切；
   - 经 `ExportIoWatchdog` 监控管道 I/O、`StagedVideoOutput` 同目录临时文件仅在退出码为 0 时原子发布，失败或取消时保护既有文件并清理临时视频与临时 WAV；
   - `VideoExportManager` `finally` 块在客户端线程逐项独立恢复离屏目标、原工程绑定、摄像机、播放态、HUD 与季节持有锁。

---

## 4. 发现的问题、分级与修复方案

| 编号 | 级别 | 代码位置 | 问题描述 | 修复方案 | 状态 |
|---|---|---|---|---|---|
| **E2-P1-01** | **P1** | `TimelineAudioExporter.java` | `SoundResolver` 在遇到非法 `soundId`、未注册/缺失音效或 `OggAudioStream` 解码异常（损坏/截断文件）时静默 `catch (Exception ignored)` 返回 `null`，既无警告日志也无缺失计数，导致问题难以排查 | 新增 `LOGGER` 与按 `soundId` 去重的 `warnMissingOnce()`，对非法 ID、未注册音效与解码异常各输出一条明确 `WARN` 日志（防刷屏），并在混音结束后输出缺失素材汇总警告；同时抽出包级 `collectEventClips(TimelineModel, float, float)` 支撑完整行为单元测试 | **已修复** |
| **E2-P2-01** | **P2** | `ScheduledAudioMixer.java`、`PcmAudioMixer.java` | 未对异常 `channels <= 0`、`sampleRate <= 0`、`NaN/<=0` 增益或音高做防御检查，畸形音频数据可能触发除零或 `NaN` 污染整块混音缓冲 | 在 `ScheduledAudioMixer.mix()` 与 `PcmAudioMixer.mix()` 入口增加正数与 `Float.isFinite` 守卫，安全跳过畸形样本而不影响其他正常音轨 | **已修复** |

### 未修改项及原因
- **视频渲染管线与 FFmpeg 封装参数**：经核查 `ExportFrameSequence`、`VideoExportSettings.frameCount`、`FFmpegVideoEncoder`（`-af apad -t`、`StagedVideoOutput`、`ExportIoWatchdog`）与 `VideoExportManager` 状态恢复链路均已正确闭环，遵循 Audit First 原则保持零改动。
- **并行群演模块（7 个未提交文件）**：按 0 节工作原则全程零修改、零暂存、零提交。

---

## 5. 修改文件列表

| 文件 | 类型 | 修改原因 |
|---|---|---|
| `docs/reviews/PHASE_2_11_E_1_REVIEW.md` | 修改 | 登记 E.1 真机验收 24/24 通过与 `PASS / FROZEN`，关闭 Gizmo 失焦观察项 |
| `src/main/java/com/director/export/video/TimelineAudioExporter.java` | 修改 | 缺失/损坏音效去重诊断日志与汇总警告（E2-P1-01），抽出可测 `collectEventClips(TimelineModel, ...)` |
| `src/main/java/com/director/export/video/ScheduledAudioMixer.java` | 修改 | 增加 `channels` / `sampleRate` / `gain` / `pitch` 合法性与有限值守卫（E2-P2-01） |
| `src/main/java/com/director/export/video/PcmAudioMixer.java` | 修改 | 增加输入缓冲与采样参数防御守卫（E2-P2-01） |
| `src/test/java/com/director/export/video/Phase211E2AudioSyncAndExportTest.java` | 新增 | 6 项 E.2 音频偏移/混音/多采样率/长时无漂移/Mute+Solo+Locked+关键帧与真实 FFmpeg 集成测试 |
| `docs/reviews/PHASE_2_11_E_2_REVIEW.md` | 新增 | 本审查报告 |

---

## 6. 新增行为测试与 FFmpeg / ffprobe 实际测试情况

- **新增测试文件**：`src/test/java/com/director/export/video/Phase211E2AudioSyncAndExportTest.java`（**6 / 6 通过，0 跳过**）：
  1. `nonZeroStartOffsetLeadingAndTrailingSilenceAreExact` — 验证非零导出起点 `[2.0s, 4.0s)`：早于起点事件正确截出尾音、事件间空白精确静音、事件结束后尾部精确静音；
  2. `multiRateAndMonoStereoMixingPreservesDurationAndChannelOrder` — 验证 44.1 kHz 立体声（L/R 非对称信号）与 48 kHz 单声道混入 48 kHz 立体声时，时长一致、声道叠加精确且左右声道未交换；
  3. `longDurationSamplingHasZeroCumulativeDriftAcross30And60Fps` — 验证 600 秒（10 分钟）处 30/60 FPS 视频帧时刻与 48 kHz 第 `28,800,000` 采样点严格对齐，零累计漂移；
  4. `collectEventClipsRespectsMuteSoloLockedTrackAndVolumeKeyframes` — 验证静音轨道排除、Solo 隔离、锁定轨道仍正常导出、轨道音量与线性音量关键帧（`AudioClipVolumeSampler`）乘数一致；
  5. `malformedSoundsAreSafelyIgnoredWithoutThrowingOrPoisoningBuffer` — 验证畸形声道/采样率/`NaN` 音高与增益不会抛异常或污染混音缓冲；
  6. `realFfmpegMuxesShortAndLongAudioMatchingExactVideoDurationAt30And60Fps` — 真实 FFmpeg 封装验证。
- **FFmpeg / ffprobe 实际环境说明**：
  - 本机存在 `D:\development\DC\director\run\ffmpeg.exe`，**不存在 `ffprobe.exe`**（不引入新的强制依赖）。
  - 上述第 6 项测试**已真实调用 `run/ffmpeg.exe` 执行并通过**，并使用 `run/ffmpeg.exe -hide_banner -i` 探测验证两类边界成片：
    - **短音频补齐**：`2.0s @ 60 FPS`（120 帧）视频 + `0.5s` 48 kHz 立体声 WAV → 成片含 `h264`（`60 fps`）+ `aac`，`Duration: 00:00:02.xx`；
    - **长音频裁切与重采样**：`1.0s @ 30 FPS`（30 帧）视频 + `2.5s` 44.1 kHz 单声道 WAV → 成片含 `h264`（`30 fps`）+ `aac`，`Duration: 00:00:01.xx`。

---

## 7. 全量测试及构建结果

执行命令：`.\gradlew.bat --no-daemon test remapJar`

- **构建结果**：`BUILD SUCCESSFUL in 2m 17s`
- **全量自动化测试**（解析 `build/test-results/test/TEST-*.xml`）：
  - 测试套件总数：**658**
  - 测试用例总数：**4,615**（较 E.1 增加 +6 项）
  - 通过：**4,611**
  - 失败：**0**
  - 错误：**0**
  - 跳过：**4**（均为既有环境依赖跳过，无新增跳过）
- **构建产物**：`build/libs/director-1.0.0.jar`（`23,567,939 bytes` / **22.48 MiB**）
- **测试覆盖实际工作区状态**：包含本提交修改与工作区中 7 个未提交并行群演文件。

---

## 8. 无法通过自动化验证的项目

- 真实 Minecraft 客户端内通过 `SoundManager` / `OggAudioStream` 解码真实资源包音效并与画面动作/镜头切换主观对齐听感；
- 30 秒完整创作工程在 30 FPS / 60 FPS、完整区间与非零自定义区间导出后的真实播放器音画同步体验；
- 导出期间与导出取消/完成后客户端原版声音系统的实时听感隔离与恢复；
- Sodium + Iris + BSL 环境下带多轨音频的完整 MP4/WebM 成片播放验证。

---

## 9. Phase 2.11-E.2 真机验收清单

### A. Phase 2.11-C 遗留六项音频专项（原样保留，待本次真机验收闭环）
- [未确认] 音频正常进入成片
- [未确认] 多个音频片段播放正常
- [未确认] 静音轨道不会进入成片
- [未确认] 音频与视觉变化无明显偏移
- [未确认] 视频结束时音频处理正常
- [未确认] 无音频工程正常导出

### B. E.2 音画同步、混音与边界专项
- [未确认] 30 秒工程完整区间（0–30s）在 30 FPS 与 60 FPS 导出后，第 5/10/20/25 秒短音效与画面镜头/建造/拆除变化同步无明显漂移
- [未确认] 非零自定义区间（如 8–22s）导出时，早于起点开始的音频保留正确尾音偏移，晚于起点开始的音频前置静音准确
- [未确认] 多条音频轨道重叠播放正确混音，无丢轨、爆音或削波失真
- [未确认] 音量关键帧与轨道音量变化在导出成片中与时间线预览一致
- [未确认] 轨道 Solo 与锁定轨道行为正确（Solo 仅输出独奏轨，锁定轨道仍正常导出声音）
- [未确认] 音频片段早于视频结束时尾部保持静音且视频完整输出；音频超出视频结尾时按视频时长裁切
- [未确认] 导出期间缺失或无效 `soundId` 不会导致客户端崩溃，日志记录清晰警告且其余正常音轨不受影响
- [未确认] 音频导出/编码阶段点击取消不发布损坏成片、无残留 `ffmpeg.exe` 进程、临时 WAV 清理干净且可立即恢复编辑与重新导出

---

## 10. 阶段收口结论

- Phase 2.11-E.2 音频导出链路审计、确认问题修复、6 项行为与真实 FFmpeg 集成测试及全量构建均已完成。
- **用户真机验收 30/30 全部通过，阶段状态更新为 PASS / FROZEN**；原 Phase 2.11-C 六项音频遗留项已同步关闭并更新为 32/32 PASS / FROZEN；已进入 Phase 2.11-E.3（大型工程性能、资源占用与长期运行稳定性专项审查）。
