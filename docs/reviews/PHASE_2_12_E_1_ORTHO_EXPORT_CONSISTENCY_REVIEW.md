# Director Mod — Phase 2.12-E.1 正交相机视频导出与离屏渲染一致性专项审查报告

> **前置阶段状态**：Phase 2.12-A（30/30）、Phase 2.12-B（40/40）、Phase 2.12-C.1（36/36）、Phase 2.12-D.1（44/44）、Phase 2.12-D.2（51/51）累计 **201 项**验收通过，均已标记为 `PASS / FROZEN`。
> **本阶段状态**：**基本通过（文字验收 46 / 47 通过，累计 247 项）**；1 项未明确报告项为 **“指定摄像机轨道导出正确”**——经核查 `VideoExportDialog` 存在独立的摄像机轨道选择入口（`cameraTrackIndex` / `cameraTrackName`），**保留为 Phase 2.12-E.2 补充验收项（不直接标记通过）**。
> **工作区状态**：干净工作区构建，无未提交并行开发文件混入。

---

## 1. 实际审查基准提交

- **审查基准 HEAD**：`861f1395eb6f75995be379b378983e1664a3f537`
- **日期**：2027-01-01

---

## 2. 导出渲染全链路数据流

```
VideoExportTask
  ├─ ExportFrameSequence.render(startTime, totalFrames, fps)
  │    └─ 确定性逐帧时间戳：t = (float)(startTime + frameIndex / (double) fps)（无步进累积误差）
  └─ VideoRenderPipeline.renderChannels(t, settings)
       ├─ applyCamera(t, settings)
       │    ├─ TimelineCameraController.applySampleForExport(t)
       │    │    ├─ resolveCameraCut(t) → 解析当帧实际生效轨道（支持多轨道镜头切换）
       │    │    ├─ sampler.sample(t) 或 ExportCameraCoverage.holdSample(...)（首段前 / 中段空白 / 末段后）
       │    │    └─ CameraRuntime.applyTimelineSampleAndTakeOwnership(...)
       │    └─ resolveChunkStreamingAnchor(resolveExportTrackAt(t), t, sample.position())
       │         └─ ExportCameraChunkStreamer.updateForCamera(chunkAnchor)
       ├─ awaitScene()
       │    └─ 同样使用 resolveExportTrackAt(t) + resolveChunkStreamingAnchor(...) 检查区块加载与容器重建就绪
       ├─ OffscreenVideoRenderer.render(renderW, renderH, settings.width / (float) settings.height, ...)
       │    ├─ 检查 GL_MAX_TEXTURE_SIZE、按分辨率复用 target / outline FBO、隔离 Iris depthBufferVersion
       │    ├─ ExportRenderDimensions.enter(renderW, renderH, projectionAspect)
       │    │    └─ GameRendererMixin.getBasicProjectionMatrix 读取 projectionAspect() 生成正交矩阵
       │    ├─ 世界渲染（DirectorClientController + PointLightMarkerRenderer + ExportVanillaHudLock 隐藏全部编辑辅助）
       │    └─ RenderStateScope 保证主窗口 FBO、尺寸钩子、GlobalSettings 在正常与异常路径下均恢复
       └─ 抓帧 → VideoEncoder（MP4 + 音画混流 / PNG 序列 / 静帧）
            └─ VideoExportManager finally：独立 try/catch 释放 FBO、DoF GPU 资源、冻结工程快照、相机/播放态与区块流会话
```

---

## 3. 前置阶段状态核对与 D.2 报告修订

已按要求更新 `docs/reviews/PHASE_2_12_D_2_ORTHO_SHADER_POST_COMPAT_REVIEW.md`：
1. 登记 Phase 2.12-D.2 真机验收 **51 / 51 通过**，状态更新为 **`PASS / FROZEN`**（累计 201 项）。
2. 明确说明：`TRUE_ORTHO` 模式下 Director 内置景深保持安全禁用，条件式景深验收仅验证安全让出与切回透视后恢复，不代表已实现真正交景深；本阶段不重新开发正交景深。
3. 修正 `SHADER_COMPAT_TELEPHOTO` 原文“与所有光影包 100% 兼容”的绝对化表述为“采用标准小 FOV 透视投影，兼容绝大多数第三方光影包”。

---

## 4. 已确认问题与严重程度

| 编号 | 级别 | 位置 | 问题描述 | 处理状态 |
|---|---|---|---|---|
| **E1-P1-01** | **P1** | `VideoRenderPipeline.resolveChunkStreamingAnchor`、`applyCamera`、`awaitScene`、`TimelineCameraController` | 1) **空白区间保持不一致**：在首段之前、镜头间空白区间（如 12–14s）或末段之后，`applySampleForExport` 按 `ExportCameraCoverage` 保持相邻 `OrthoPathClip` 的姿态，但 `resolveChunkStreamingAnchor` 仅检查 `findActivePathClip(t)`，导致空白帧锚点骤然跳回数百格外的物理退距相机坐标，触发无谓区块流式抖动或目标建筑未加载；<br>2) **多轨道镜头切换不一致**：`applyCamera` 与 `awaitScene` 传入 `getActiveCameraTrack()` 而非 `resolveCameraCut(t).track()`，当镜头切换到另一条轨道的正交片段时无法锚定其 `targetCenter`。 | **已修复并覆盖单元测试** |

其余审查项（输出画幅与分辨率解耦、离屏 FBO 复用与尺寸上限校验、固定帧率无累积误差时间戳、编辑辅助纯净度、光影与景深安全让出、高分辨率资源释放、取消与异常恢复）经代码核查均符合契约，未发现其他 P0 / P1 缺陷。

---

## 5. 本轮代码改动与原因

1. **`src/main/java/com/director/timeline/playback/camera/TimelineCameraController.java`**
   - 新增只读方法 `resolveExportTrackAt(float timeSeconds)`，复用 `resolveCameraCut(timeSeconds)` 解析导出在指定时刻实际生效的摄像机轨道（不修改激活轨道或播放状态）。
2. **`src/main/java/com/director/export/video/VideoRenderPipeline.java`**
   - `applyCamera(...)` 与 `awaitScene(...)` 统一改用 `cameraController.resolveExportTrackAt(...)` 传入 `resolveChunkStreamingAnchor(...)`。
   - `resolveChunkStreamingAnchor(...)` 补齐与 `ExportCameraCoverage` 一致的首段前、中段空白及末段后保持语义，并正确处理静音轨道与非有限时间戳回退。
3. **`docs/reviews/PHASE_2_12_D_2_ORTHO_SHADER_POST_COMPAT_REVIEW.md`**
   - 登记 D.2 `51/51 PASS / FROZEN` 状态、补充正交景深禁用说明并修正超长焦兼容表述。
4. **`src/test/java/com/director/export/video/Phase212E1OrthoExportConsistencyAuditTest.java`**（新增）
   - 覆盖输出画幅与多分辨率构图不变性、空白区间与多轨道镜头切换下的区块流式锚点一致性、30/60fps 非零起点导出时间戳确定性、真正交/超长焦投影与景深安全状态及导出清理。

---

## 6. 任务逐项审查结论（Tasks A–J）

| 任务项 | 审查结果 | 关键实现依据 |
|---|---|---|
| **A. 导出相机选择与采样** | **通过** | `applySampleForExport` + `resolveExportTrackAt` 统一走 `resolveCameraCut(t)` 与 `ExportCameraCoverage.holdSample` |
| **B. 投影矩阵与输出画幅** | **通过** | `OffscreenVideoRenderer` 注入 `settings.width / (float) settings.height` 至 `ExportRenderDimensions`，`GameRendererMixin` 使用 `projectionAspect()`，与窗口/ImGui 宽高比完全解耦；同画幅升级分辨率（1080p→1440p→4K）投影矩阵严格一致 |
| **C. 离屏 Framebuffer** | **通过** | `OffscreenVideoRenderer` 按分辨率复用 `target`/`outline` FBO，校验 `GL_MAX_TEXTURE_SIZE`，处理 Iris `depthBufferVersion` 冲突，异常时由 `RenderStateScope` 恢复主窗口 FBO |
| **D. 区块流式加载锚点** | **已修复（E1-P1-01）** | `resolveChunkStreamingAnchor` 与 `applySampleForExport` 在片段内、首段前、中段空白、末段后及多轨道切换下保持严格一致 |
| **E. 固定帧率确定性** | **通过** | `ExportFrameSequence.render` 使用 `(float)(start + index / (double) fps)`，无帧间增量累积漂移 |
| **F. 光影与后处理** | **通过** | `TRUE_ORTHO` 下 `CameraSample.hasValidDepthOfField()` 安全禁用内置景深；`SHADER_COMPAT_TELEPHOTO` 沿用冻结的透视/Iris 兼容路径 |
| **G. 成片纯净度** | **通过** | `DirectorClientController`、`PointLightMarkerRenderer` 与 `ExportVanillaHudLock` 在导出期间隐藏所有选中框、Gizmo、相机路径、正交辅助框、灯光标记与第一人称手部 |
| **H. 音画同步与导出区间** | **通过** | `VideoExportTask` 与 `TimelineAudioExporter` 共享 `[startTime, endTime]` 范围与 `VideoExportSettings.frameCount`，非零起点自定义区间一致 |
| **I. 高分辨率显存与生命周期** | **通过** | 复用单套离屏目标不逐帧重建；导出结束由 `VideoExportManager` 释放 FBO 与 `CameraDepthOfField` 缓冲；暂不引入 8K 分块渲染 |
| **J. 取消与异常恢复** | **通过** | `VideoExportManager` `finally` 中以独立 `try/catch` 依次恢复离屏目标、冻结工程快照、相机态、播放态、渲染覆盖、区块流会话、粒子预算、HUD 锁与季节后台 |

---

## 7. 自动化测试与构建实际结果

- **新增专项测试**：`src/test/java/com/director/export/video/Phase212E1OrthoExportConsistencyAuditTest.java`（5/5 通过）
- **测试边界声明**：无头 JUnit 测试仅验证导出投影数学、画幅/分辨率不变性、区块锚点与镜头切换逻辑、帧时间戳与状态恢复，**不能替代真实 GPU 离屏渲染、Vanilla / Sodium / Sodium + Iris + BSL 成片对比及实际 MP4/音频封装播放验收**。
- **全量构建命令**：`.\gradlew test remapJar --rerun-tasks`
- **实际结果**：
  - 测试套件：**667**
  - 测试总数：**4,709**
  - 通过：**4,705**
  - 失败 / 错误：**0 / 0**
  - 既有环境依赖跳过：**4**
  - 构建状态：**`BUILD SUCCESSFUL`**（耗时 `4m 42s`）
  - 构建产物：`build/libs/director-1.0.0.jar`（**22.70 MiB**）

---

## 8. 真机验收建议

请使用约 30 秒综合工程（含透视 → 正交运镜 → 12–14s 空白区间 → 建筑剖面 → 超长焦 → 透视，叠加演员、灯光与音频）执行 **Phase 2.12-E.1 真机验收清单**：
1. **构图与画幅**：分别导出 16:9（1080p / 1440p / 4K）、1:1、9:16、4:3，确认成片与预览构图一致，且 1080p/4K 仅清晰度变化、建筑大小不变。
2. **空白区间与多轨道切换**：重点观察 12–14s 空白区间与多轨道切入正交镜头时，目标建筑区块是否保持完整加载、无闪缺。
3. **成片纯净度与恢复**：确认成片无任何 Gizmo/路径/辅助框/手部残留；中途取消导出后窗口画幅、自由相机、时间线与后续再次导出均恢复正常。
4. **渲染兼容与音画**：在 Vanilla、Sodium、Sodium + Iris + BSL 下确认导出成片画面与音频同步稳定。

---

## 9. 剩余风险与边界说明

- **第三方光影包离屏表现**：在 4K + Iris + BSL 等高负载环境下，实际显存峰值与驱动稳定性取决于 GPU 显存容量与光影包内部缓冲数量，需通过真机验收确认。
- **图纸图框 / 建筑导出专项**：静帧图纸、比例尺/指北针/标题栏排版与批量图纸输出留待后续专项，不在本阶段范围内。

---

## 10. 最终提交 SHA

- 本报告随 Phase 2.12-E.1 提交一并入库（详见当前分支最新 commit）。
