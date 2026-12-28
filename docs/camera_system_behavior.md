# 摄像机运行规则与验收规范

> 同步基线：Phase 2.9-A.1（`8b9ebf96` 及本阶段提交）

## 1. 控制权规则（CameraRuntime.Owner）

- 任意时刻仅存在单一权威控制权：`PLAYER`（玩家自由控制）或 `TIMELINE`（时间线播放 / 拖动 / 静态预览 / 视频导出）。
- `CameraRuntime` 使用单一 `volatile CameraSample` 与 `volatile Owner` 并在切换点做原子写入（`applyTimelineSampleAndTakeOwnership`），避免 `PLAYER ↔ TIMELINE` 交接期间产生单帧回弹。
- 播放、拖动播放头与视频导出期间，通过 `CameraRenderOverride.publishTimelineActive(true)` 锁定玩家移动并隐藏准星；静态预览期间 `timelineActive = false`，玩家任意鼠标移动或 WASD 输入会通过 `CameraRenderOverride.releaseToPlayerOnUserInput()` / `releaseToPlayerOnMovementInput()` 立即接管。
- 释放到玩家控制时（`releaseCameraToPlayer(true)`），若玩家具备飞行权限（创造 / 旁观 / `allowFlying`），将玩家视角与位置无缝同步至停驻镜头位置（含单人集成服务端 `requestTeleport`）；生存无飞行权限时仅同步朝向。关闭编辑器、切换工程或 `clear()` 仅走 `releaseCameraToPlayer(false)`，不传送玩家。
- 模型解绑（`onModelDetached`）、工程切换（`init`）与界面关闭（`onTimelineUiClosed`）均会彻底清空 `sampledTrack`、`sampledCut`、`scheduledSeed`、路径入口缓存及 `CameraRuntime` 控制权，杜绝跨工程残留。

## 2. 镜头空档策略

- 镜头片段统一采用半开区间 `[startTime, endTime)`；相邻片段在切点由后一个片段接管，零时长或禁用片段不接管。
- **实时播放 / 拖动播放头**：
  - 两个有效片段之间的**夹心空档**：`CameraTrackSampler.sampleGap()` 自动保持前序片段终点姿态。
  - 首片段之前的**前导空档**与末片段之后的**尾部空档**：无有效采样时释放控制权回到 `PLAYER` 自由视角。
- **视频导出（轨道摄像机模式）**：
  - 由 `ExportCameraCoverage.holdSample()` 与 `TimelineCameraController.applySampleForExport()` 统一执行**确定性镜头保持**：
    - 夹心空档 / 尾部空档 → 保持最近前序有效片段的最后一个可采样时刻（`Math.nextDown(endTime)`）；
    - 前导空档 → 保持最早有效片段的起始姿态（`first.getStartTime()`）；
    - 若整条轨道无任何可采样镜头或激活片段自身采样失败，则直接抛出异常（导出预检 `ExportCameraEntryPreflight` 会在开始编码前拦截）。
  - 玩家视角导出模式明确释放时间线接管（`preparePlayerCameraForExport`）。

## 3. 镜头终点保持规则

- 正常播放到达片段右边界 `endTime` 或相对路径停止时，`stopPlayback()` / `endScrubbing()` 允许将上一帧实时 `CameraSample` 保留为静态预览画面，避免松手/停播瞬间弹回玩家旧位置。
- **有效范围限制（A-02）**：仅当目标摄像机轨道有效且未静音，且当前时间处于已启用片段内或紧邻某已启用片段右边界（`±0.15s`）时，才允许沿用 `fallbackLiveSample`。轨道已删除、已静音、片段已禁用或停在远离片段的纯空档上，绝不沿用旧样本。

## 4. 多轨道切换规则（Camera Cuts）

- `TimelineCameraController.resolveCameraCut(time)` 按 `model.getTracks()` 顺序扫描所有有效且未静音的 `CAMERA` 轨道，选取 `cut <= time` 中最新的切点。
- **同时间戳切点优先级**：采用严格大于（`cut > latest`），因此多条轨道在同一时刻存在切点时，**轨道列表中靠前的轨道确定性胜出**。
- **轨道静音 / 删除**：静音轨道自动从切点竞争中剔除；若所有切点均失效且当前激活轨道已静音，则释放摄像机控制权。删除激活轨道后自动安全回退。
- 切点入口姿态通过 `resolveCutSeed(cut)` 按时间顺序递归解析前序轨道的离线快照，不依赖实时播放历史。

## 5. 相对路径入口规则

- 推拉（`Dolly`）、升降（`Crane`）、环绕（`Orbit`）支持基于前序片段或关键帧锚点按时间线递归解析入口姿态；在有确定性锚点时，顺序播放、跳转、倒序拖动与随机采样结果完全一致。
- 仅实时播放（非拖动、非排期切点、非离线导出）允许 `allowRuntimeSeed = true`，用于“无前序镜头时对齐当前玩家视角”的创作语义；拖动、静态预览、离线快照与视频导出强制 `allowRuntimeSeed = false`，禁止借用临时玩家视角。
- 所有 6 类路径片段（`Custom` / `Orbit` / `Dolly` / `Crane` / `Follow` / `Recorded`）均支持可选的片段级 `fovOverride`（`5°–170°`，默认 `null` 沿用关键帧 / 录制 / 默认 `70°`）。

## 6. 导出预检与实际导出规则

- `ExportCameraEntryPreflight` 在启动 FFmpeg / 音频编码前执行一次完整预检，校验：轨道存在且未静音、相对路径是否具备确定性入口、以及导出窗口内的全覆盖（含 `ExportCameraCoverage` 保持区间）。
- `TimelineCameraController.resolveExportSample(time)` 为纯离线无副作用查询（不修改 `sampledTrack` / `sampledCut` / `scheduledSeed` 与 `sampler.allowRuntimeSeed`），与 `applySampleForExport(time)` 共享完全一致的切点与空档保持规则。
- 导出期间屏蔽普通播放与属性面板实时预览；导出结束、取消或异常后，通过 `saveStateForExport()` / `restoreStateAfterExport()` 在客户端线程恢复原激活轨道、播放头、静态预览及播放状态（若工程已切换则不恢复旧工程）。

## 7. 渲染与 Iris 景深兼容边界

- 原版及 Sodium 渲染管线已接入位置、旋转（含 Roll）、FOV、自定义近远裁剪面（`GameRendererMixin`）及景深后处理（`CameraDepthOfField`）。
- 检测到 **Iris 光影包启用**（`IrisTerrainCompat.shaderPackInUse()`）时，`CameraDepthOfField` 自动暂停独立主缓冲景深后处理以防深度缓冲冲突，并在关键帧属性面板提示用户（已保存的焦距与光圈参数保留不丢失）。
- 摄像机轨迹线与 3D 视锥体线框（`CameraPathRenderer`）复用 Iris 兼容管线 `RenderLayers.getGizmoLinesVisible()`，与构图叠加层（`CameraHudOverlayRenderer`）在视频导出期间均强制静默。
- 同条摄像机轨道上的路径片段在创建、拖动、缩放与属性面板编辑时强制互不重叠。
