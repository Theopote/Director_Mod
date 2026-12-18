# Phase 2.4 — 关键帧求值与插值分发

## 1. 审查基线

| 项 | 值 |
|----|----|
| 任务书审查基线 | `b9075bfe00f076f94f09e839a9c5a30fa1d22f81` |
| 工作区完成时 HEAD | `b6335b339c8b9e72f6fc74295e953e77989fc8c3`（灯光 UI 提交；本轮逻辑改动为工作区未提交变更） |
| 前置 | Phase 2.3 有条件通过；DIR-018-R01…R05 纳入 DIR-019-00 |
| 本轮范围 | DIR-019-00 … DIR-019-14 |
| 明确禁止 | 重写 TimelineModel / 平行时间轴 / 第二套关键帧·插值引擎 / 大规模相机·演员·音频·导出重写；进入 Phase 2.5 |

先审计真实生产代码，再做最小必要修改。完成后停止，**不**进入 Phase 2.5。

## 2. 任务结论总表

| ID | 主题 | 结论 | 代码修改 |
|----|------|------|----------|
| DIR-019-00 | 2.3 遗留 | **已收口（核心）** | 时长协调 / Seek 当帧 / 环头窗口 / 纹理备份 / 播放边沿清债 |
| DIR-019-01 | 关键帧盘点 | **审查完成** | 见第 3 节矩阵 |
| DIR-019-02 | 排序与定位 | **审查完成** | Visibility 同时间策略已明确 |
| DIR-019-03 | 时间边界 | **审查完成** | 见第 5 节；按属性族记录差异 |
| DIR-019-04 | 插值分发 | **审查完成** | 见第 4 节；Time CATMULL_ROM 命名澄清 |
| DIR-019-05 | 标量/向量 | **审查通过（既有）** | KeyframeTrack + 测试 |
| DIR-019-06 | 角度/旋转 | **审查完成** | Voxel 保留多圈线性；Quat slerp 最短路径 |
| DIR-019-07 | 离散 vs 事件 | **审查完成** | PlaybackWindow vs 直接采样 |
| DIR-019-08 | 源时间映射 | **沿用 2.3** | 未见重复换算确认缺陷 |
| DIR-019-09 | 多入口一致性 | **部分通过** | 共用 `TimelinePlaybackSampler`；相机 Path onEnter 副作用见风险 |
| DIR-019-10 | 求值纯度 | **部分通过** | getDuration 已纯化；CameraTrackSampler 仍有生命周期副作用 |
| DIR-019-11 | 编辑与缓存 | **审查通过（既有）** | KeyframeTrack.replace / Track dirty |
| DIR-019-12 | 自动化测试 | **已补充** | 见第 12 节 |
| DIR-019-13 | 范围 | **遵守** | — |
| DIR-019-14 | 构建与报告 | **本报告** | `.\gradlew.bat test build` → BUILD SUCCESSFUL（约 35s） |

## 3. 关键帧能力矩阵（DIR-019-01）

| 类型 | 所属轨道/容器 | 时间单位 | 数据 | UUID | 排序 | 插值 | 边界策略 | 求值入口 | 持久化 | UI |
|------|---------------|----------|------|------|------|------|----------|----------|--------|-----|
| `CameraKeyframe` | CAMERA automation | 秒（全局） | 位姿/FOV/DOF… | 是 | List+sort by time；同时间靠 id | SegmentPathType + RotationInterpolation | 首前保持首；尾后保持尾 | `TimelineCameraPathManager` / `CameraTrackSampler` | Automation DTO | CameraKeyframePropertyAdapter / Graph |
| Path Clip 采样 | CAMERA path clips | 秒 | 路径参数 | Clip UUID | path startTime | 路径专有 + 轨默认 | 半开激活 | `CameraPathClip.sample` / `sampleCamera` | Path DTO | Path 属性适配器 |
| `TimeKeyframe` | TIME | 秒 | dayTime / 太阳角 | 是 | automation List | TimeInterpolation（DEFAULT→标为 CATMULL_ROM，实为 smoothstep） | 单键保持；区间插值 | `TimeTrackSampler` | Automation DTO | Time 属性 |
| `WeatherKeyframe` | WEATHER | 秒 | 天气连续/离散字段 | 是 | compareTo(time,id) | Timeline 风格连续字段；类型离散 | 首尾保持 | `WeatherTrackSampler` | Automation DTO | Weather 属性 |
| `SeasonKeyframe` | SEASON | 秒 | 湿度/积雪/色调 | 是 | compareTo(time,id) | LINEAR/SMOOTH/CATMULL_ROM(Hermite) | 首尾保持 | `SeasonTrackSampler` | Automation DTO | Season 属性 |
| `ClipKeyframe` | CONTAINER clip 内 | 秒（全局） | 标记点 + TimelineInterpolation | 是 | List + time；同时间允许多 ID | LINEAR/SMOOTH/STEP | 由块动画调度消费 | ClipBlock / 效果调度 | Clip DTO | Clip 关键帧命令 |
| `VisibilityKeyframe` | CONTAINER clip 内 | 秒（相对 clip） | alpha + mode | 否（time 唯一） | TreeSet by time | 线性 alpha | 空=1；单键全区间保持 | `TimelineClip.computeAlphaAt` | Visibility DTO | Clip 属性 |
| `EntityClipKeyframe` / `EntityKeyframe` | ACTOR | 秒 | 实体属性 | 是 | time+id | 按属性 | 按采样器 | EntityClipSampler 族 | Entity DTO | Entity 属性 |
| `ChannelKeyframe` | 演员动画资产通道 | 秒（资产本地） | Vector3/Quat/Scale | 否（time 槽） | 有序 List；同时间 replace | InterpolationMode STEP/LINEAR/SMOOTH/BEZIER | 首前/尾后保持端点 | `KeyframeTrack.sample` | Animation asset | ActorKeyframe* UI |
| `AnimationKeyframe` | 内置/导入动画 | 资产时间 | 骨骼姿态 | 资产定义 | 资产排序 | 资产插值 | `AnimationDataSampler` | 动画资产 | Pose 编辑 |
| `VoxelKeyframe` | VOXEL clip | 秒 | `VoxelGraphic.Pose` | clip 内 | clip 键列表 | Pose 线性（含多圈 yaw） | clip.sample | `VoxelClip` / `VoxelMorph` | Voxel DTO | Voxel 属性 |
| `Light` clip keys | LIGHT | 秒 | PointLight 状态 | clip/key | clip 键 | 灯光插值 | PointLightRuntime | Light DTO | LightKeyframePropertyAdapter |
| Audio clip keys | AUDIO | 秒 | 音量等 | — | clip | TimelineInterpolation | TimelineAudioController | Audio DTO | Audio 属性 |

**不得假设语义统一：** Visibility 用相对 clip 时间；ClipKeyframe 用全局时间；演员通道用资产本地时间。

## 4. 插值类型及分发矩阵（DIR-019-04）

| 枚举/模式 | 运行时行为 | 主要调用者 | 归属约定 | 未知回退 |
|-----------|------------|------------|----------|----------|
| `TimelineInterpolation` LINEAR/SMOOTH/STEP | 片段/音频等 | Clip/Audio 命令与采样 | 前一关键帧 | 默认 LINEAR |
| `InterpolationMode` STEP/LINEAR/SMOOTH/BEZIER | `KeyframeTrack.sample` 用 **from** 的 mode | 演员通道 | **前一关键帧** | put 时校验 |
| `CameraKeyframe.SegmentPathType` | PathManager 段插值 | 相机 | 关键帧/轨默认 | DEFAULT→轨 CATMULL_ROM |
| `CameraKeyframe.RotationInterpolation` | 旋转专用 | PathManager | 解析 prev/next | 有专用解析 |
| `TimeKeyframe.TimeInterpolation` | STEP/LINEAR；**CATMULL_ROM→smoothstep**；BEZIER→smootherstep | `TimeTrackSampler.applyInterpolation` | 左关键帧 | DEFAULT→CATMULL_ROM 标签 |
| `SeasonKeyframe.Interpolation` | LINEAR/SMOOTH；CATMULL_ROM→Hermite `blend` | `SeasonTrackSampler` | 左关键帧 | DEFAULT→SMOOTH |
| Voxel `Pose.interpolate` | 分量线性（**非**最短角） | VoxelClip/Morph | — | t≤0/≥1 端点 |

UI 所选插值进入运行时的路径：命令改模型字段 → 采样器读取同一字段。未新建第二套插值引擎。

## 5. 关键帧边界语义矩阵（DIR-019-03）

| 场景 | Visibility | KeyframeTrack | TimeTrackSampler | ClipKeyframe 集合 |
|------|------------|---------------|------------------|-------------------|
| 空集合 | alpha=1 | 返回 fallback 拷贝 | Optional.empty | 空 List |
| 单关键帧 | 全时间保持该值 | 端点外保持 | toSample(唯一) | 仅标记存在 |
| 首前 | 保持首 | 保持首 | 保持首 | — |
| 尾后 | 保持尾 | 保持尾 | 保持尾 | — |
| 精确落点 | 该键 alpha | 端点精确 | 区间端点 | 可共存同时间 |
| 相邻之间 | 线性 | 按 from.mode | 按 pathInterp | — |
| 同时间 | **后写替换**（本轮） | **replace** | 排序后 span=0→t=0 | **多 ID 保留** |
| 极短间隔 | 线性（注意除零保护） | ε 合并 locate | span==0→t=0 | — |
| 非有限时间 | 构造拒绝 | put 抛异常 | 采样侧钳制 t | 构造/setTime 拒绝 |
| 负/越界 | add 拒绝越界 | put 拒负时间 | 按列表外推保持 | add 要求 containsTime |

## 6. 各求值入口及调用链（DIR-019-09）

```
正常播放 / 拖动 / 逐帧预览
  UIPlaybackBridge / TimelinePanel
    → PlaybackOrchestrator.tick / sampleAt(PREVIEW)
      → advanceTime（仅 playing）
      → TimelinePlaybackSampler.sampleWorldAt(time, context)
        → Camera / Actor / Block / Weather / Time / Season / Light …

视频导出
  VideoRenderPipeline
    → TimelinePlaybackSampler.sampleWorldForExport(time)
      → Orchestrator.sampleAt(EXPORT) 路径族

无头采样
  sampleAt(HEADLESS)
```

连续属性在相同工程状态、相同采样时间下应走同一 Sampler；**例外：** 依赖 PlaybackWindow 的离散事件（音频/演员事件）仅在播放推进窗口触发，Seek/Scrub 不得误触发（2.2/2.3 已约束）。  
相机 PathClip `onEnter` 仍可能在采样路径上产生生命周期副作用（见风险）。

## 7. Phase 2.3 遗留处理（DIR-019-00）

### A. 动态时长与播放状态（DIR-018-R01）

- `getDuration()` **仅**返回 `max(userFloor, cachedDynamic)`，不再改写播放头/In/Out。
- `reconcilePlaybackBounds()` 通过 `setCurrentTime` 校正播放头（bump `audioSeekRevision` / `actorEditContextRevision`）。
- `markDurationDirtyAndReconcile()`：`TimelineTrack.add/remove/clipTimeChanged`、`removeTrack`。
- 避免在 getter 内调用 `setCurrentTime`（防递归）。

### B. 区间外 Seek（DIR-018-R02）

- 播放头在区间外：**当帧只 Seek**（`setCurrentTime` + 环境采样），返回空窗口；**下一帧**再正常推进并发事件。

### C. 循环端点事件（DIR-018-R03）

- `emitLoopHeadWindow`：`remaining==0` 时发出 `(In,In,loopStart=true)`，避免整周期漏 In。
- 保留 wrap 预算与超限停播。

### D. BbModel 纹理所有权（DIR-018-R04）

- `extractTextures`：覆盖前备份 prior bytes；原子写；失败批次回滚。
- `importFile` catch：`rollbackTextureWrites(written, priorBytes)`，不再盲目 `deleteIfExists` 覆盖文件。
- 目录仍按 sanitize(modelId) 隔离。

### E. 时间债务（DIR-018-R05）

- `onPlay` / `onPause` / 自然结束 / 超限 / 导出起止 / bind 清债保留。
- 播放边沿 `onPlay` 额外清债，覆盖「两次 render tick 之间 pause/resume」的债务残留。
- P2：未新增分散状态机；真实跨 tick 暂停仍依赖 `lastPlaying` 边沿检测。

## 8. 已确认缺陷与未确认风险

### 本轮已修复

1. Getter 隐式改播放状态（R01）→ reconcile 路径。
2. Seek 后同帧丢正常窗口（R02）→ seek-only 当帧。
3. 整周期 In 零长度窗口缺失（R03）→ emitLoopHeadWindow。
4. extractTextures 无 prior 备份（R04）→ TextureExtraction + rollback。
5. Visibility 同时间第二次 add 被 TreeSet 静默丢弃 → **同时间替换**策略。
6. Time `CATMULL_ROM` 被误认为几何样条 → 文档/注释澄清（行为保持，兼容已存工程）。

### 记录但不在本轮重写

| 风险 | 说明 | 建议阶段 |
|------|------|----------|
| `CameraTrackSampler.sampleAtTime` 调用 PathClip `onEnter` | 采样路径含生命周期副作用，影响纯度/导出一致性 | Phase 2.7 / 相机专项 |
| Time CATMULL_ROM≠几何样条 | 若产品要真样条，需邻域点 Hermite（Season 已有参考），勿 silently 改默认 | 产品确认后 |
| Voxel Euler 线性 | **有意**支持多圈；与 Quat 最短路径并存 | 保持 |
| 暂停边沿跨 tick | `lastPlaying` 可能漏一次 onPause | 真机验证 / 必要时统一债务桥 |
| 导出完整一致性 | 任务书明确留给 2.7 / Phase 7 | 后续 |

## 9. 修改文件及原因

| 文件 | 原因 |
|------|------|
| `TimelineModel.java` | 纯化 getDuration；reconcilePlaybackBounds；removeTrack 协调 |
| `PlaybackOrchestrator.java` | seek-only 当帧；emitLoopHeadWindow；onPlay 清债 |
| `BbModelImporter.java` | extractTextures 备份/原子写/回滚 |
| `TimelineClip.java` | Visibility 同时间替换 |
| `VisibilityKeyframe.java` | 注释：time-only 排序契约 |
| `TimeTrackSampler.java` / `TimeKeyframe.java` | CATMULL_ROM 命名澄清 |
| 测试若干 | 见第 12 节 |
| 本报告 | DIR-019-14 |

## 10. 修改前后行为差异

| 场景 | 修改前 | 修改后 |
|------|--------|--------|
| 删除最长片段后读 getDuration | 可能静默把播放头钳到新时长且不 bump Seek | 仅返回时长；协调经 reconcile/`setCurrentTime` |
| 区间外播放头 + tick | 可能 Seek 后同帧继续推进却丢窗口 | 当帧只 Seek；下帧正常窗口 |
| 整周期精确回 In | 可能无 In 窗口 | 发出零长度 includeStart 窗口 |
| 导入覆盖已有纹理后失败 | 可能 delete 掉原文件 | 恢复 prior bytes |
| 同时间第二次 Visibility add | TreeSet 返回 false，旧值残留 | 替换为新键 |

## 11. 角度与离散分离要点（DIR-019-06 / 07）

- **Quat（演员通道）：** slerp 最短路径（已有 `KeyframeTrackTest.quaternionSlerpUsesShortestRotationPath`）。
- **Voxel yaw：** 线性，保留作者多圈（本轮测试 `voxelPoseInterpolationPreservesMultiTurnYaw`）。
- **时间/太阳方位：** `lerpAngle` 最短路径 wrap。
- **离散：** 天气类型、可见性 mode、音频/演员 **PlaybackWindow** 事件；Seek 不走连续播放窗口。

## 12. 自动化测试（DIR-019-12）

新增/强化（均调用生产实现）：

| 测试 | 断言要点 |
|------|----------|
| `TimelineDurationAndSourceTimeTest.currentTimeClampsWhenEffectiveDurationShrinks` | 删除最长片段后时长与播放头收缩，且 Seek/Edit revision 递增 |
| `…getDurationDoesNotSilentlyMutatePlayhead` | setDuration 缩短后 getter 不改播放头；reconcile 才 Seek |
| `TimelinePlaybackControlTest.rangeSeekDoesNotEmitGapAsPlaybackWindow` | 当帧空窗口；下帧 5→5.1 发出窗口 |
| `…exactLoopLandingEmitsIncludeStartWindowAtIn` | 整周期落地 `(1,1,loopStart)` |
| `BbModelTextureExtractSafetyTest.*` | prior 备份、新建回滚删除、rollback 契约 |
| `KeyframeEvaluationConsistencyTest.*` | 空/单/同时间 Visibility；KeyframeTrack Step/Linear/Smooth/非有限；Clip 同时间双 ID；Time smoothstep 端点；Voxel 多圈 |

任务书第 1–30 项中不适用者：完整导出逐帧一致性（→2.7）；重建贝塞尔引擎（N/A）；Minecraft 真机（见清单）。

## 13. 实际构建结果

```
.\gradlew.bat test build
BUILD SUCCESSFUL in 35s
```

不能仅凭 CI/本地构建宣称全部业务逻辑正确；本轮未做 Minecraft 真机验证。

## 14. Minecraft 人工测试清单

1. 工程时长 20s + 长片段至 60s，播放头 50s，删除长片段 → 时长回到 max(20,剩余)；播放头到新尾；音频/演员 Seek 一致。
2. In=10，播放头 8，按播放 → 先跳到 10（无中间事件），再正常推进并触发 10+ 事件。
3. 循环 In/Out 整数周期 → In 点事件触发一次、不双触发。
4. 覆盖导入同 model 目录已有 PNG，中途失败 → 原 PNG 内容恢复。
5. 同时间改 Visibility → 仅新值生效。
6. 同一时间点：播放 / 拖动播放头 / 导出预览一帧 → 连续相机/时间/季节外观一致（记录 PathClip 入口差异）。
7. Voxel 720° 旋转片段 → 中点约 360°，非最短角折叠。
8. 暂停与恢复跨卡顿帧 → 无异常时间跳跃（债务）。

## 15. 下一阶段遗留

- Phase 2.5：命令/撤销专项（分割复制等）。
- Phase 2.7 / 7：导出采样与预览完全一致；Camera Path `onEnter` 与纯采样分离。
- 若产品要求 Time 真 Catmull-Rom：移植 Season Hermite `blend`，并做一次持久化兼容说明。
- UI 属性面板/灯光布局改动：不在本轮验收范围。

---

**Phase 2.4 完成，停止并等待独立验收。**
