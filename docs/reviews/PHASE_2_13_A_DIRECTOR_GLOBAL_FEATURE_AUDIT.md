# Director Mod — Phase 2.13-A 全局功能盘点与主线开发路线规划报告

> **阶段定位**：全局只读代码盘点、成熟度评估、技术债识别与 Phase 2.13 后续开发路线规划。
> **交付边界**：本阶段**不修改任何生产代码、不新增功能、不修改 UI、不改动工程数据格式**；仅完成 Phase 2.12-R 最终冻结登记与本全局审查报告。
> **证据声明**：本报告所有结论均基于实际仓库源码（1,460 个 Java 源文件，21 个顶层包）及 `docs/reviews/` 历史验收报告，严格区分**已验证事实**、**代码静态推断**、**待真机验证项**与**路线建议**。
> **Phase 2.13-B.1 纠偏注记**：已根据 Phase 2.13-B.1 深度核查结果修正第 12 节技术债分级（主线程同步自动保存降级为待测量 P2 风险、`EntityClipSampler:546` 与 `RuntimeProp:234` 确认为已替代遗留代码/注释而非 P0 运行时缺陷），并明确音频系统历史验收与缺失边界（详见 `PHASE_2_13_B1_CROSS_SYSTEM_INTEGRITY_REVIEW.md`）。

---

## 1. 实际审查基准提交

- **审查基准 HEAD**：`1a94a96dcb00787b0a32677e955cb9b1b1c5f1bd`
- **日期**：2027-01-01
- **仓库规模**：`src/main/java/com/director/` 共 **1,460** 个 `.java` 文件（`ui`: 568、`core`: 234、`actor`: 217、`timeline`: 131、`client`: 91、`mixin`: 84、`export`: 45、`lighting`: 27、`i18n`: 16、`season`: 14、`persistence`: 12 等）；自动化测试基线为 **670 套件 / 4,723 项测试（4,719 通过，0 失败，0 错误，4 既有环境依赖跳过）**。

---

## 2. Phase 2.12 最终冻结记录

已正式更新 `docs/reviews/PHASE_2_12_R_ORTHOGRAPHIC_CAMERA_FINAL_REVIEW.md`，将 Phase 2.12-R 状态由 `FINAL REVIEW COMPLETE / LIVE ACCEPTANCE PENDING` 更新为 **`PASS / FROZEN`**。

- **Phase 2.12-R 最终综合真机验收**：**53 / 53 通过**（未通过 0，未测试 0）：
  - A. 投影与综合播放 6/6 · B. 跨系统组合创作 7/7 · C. 世界渲染与光影 7/7 · D. 最终视频导出 7/7 · E. 高清静帧与建筑图纸 7/7 · F. 工程管理与编辑安全 7/7 · G. 长期稳定性与状态恢复 7/7 · H. 最终创作体验 5/5。
- **Phase 2.12 全 9 阶段累计实际通过记录**：`352 (A–F) + 53 (R) = 405` 项（E.1 补充验收已计入 F 阶段，不重复累加）。
- **冻结边界**：Phase 2.12 全部 9 个子阶段正式进入冻结维护状态；保留 `TRUE_ORTHO` 禁用内置景深、不承诺兼容所有第三方光影内部算法、不开发 CAD/矢量/打印比例/8K 分块拼接等既有边界。

---

## 3. Director 全局系统地图

| # | 子系统 | 核心源码包 / 关键类 | 规模（文件数） |
|---|---|---|---|
| 1 | **Director 入口与生命周期** | `DirectorMod`, `DirectorClientController`, `DirectorServices`, `DirectorLifecycle` (`core/`, `client/`) | 325（合） |
| 2 | **ImGui Dockspace 与窗口管理** | `DirectorUIManager`, `UIPanelManager`, `DockSpaceLayoutBuilder`, `UIConfigurationBuilder`, `PanelFactory`, `DialogManager`, `ui-config.json` | 568（含全 UI） |
| 3 | **工程管理与持久化** | `persistence/`: `DirectorProjectArchive` (.director v2 ZIP), `ProjectLoadTransaction` (5 阶段事务), `WorldRestoreJournal`, `AtomicFileWriter`, `TimelineModelPersistence`, `ContainerPersistence` | 12 + 核心持久化 |
| 4 | **时间线与播放控制** | `timeline/playback/`: `PlaybackOrchestrator`, `TimelinePlaybackSampler`, `UIPlaybackBridge`, `TimelinePanel`, `TimelineRenderer` | 131（合） |
| 5 | **轨道、片段与关键帧** | `TrackType`（9 类：`CONTAINER`, `CAMERA`, `WEATHER`, `TIME`, `SEASON`, `AUDIO`, `LIGHT`, `ACTOR`, `VOXEL`）, `TimelineModel`, `TimelineTrack`, `TimelineCommandHistory` | 同上 |
| 6 | **容器管理与方块动画** | `core/container/`, `core/animation/`, `WholeContainerRenderSections`, `ContainerVisibilityService`, `BlockAnimationRenderer`, `TimelineClipBlockController` | 234（合） |
| 7 | **体素图形与动画** | `core/voxel/`: `VoxelGraphic`, `VoxelClip`, `VoxelKeyframe`, `VoxelEffects`, `VoxelAsset`, `VoxelPresetLibrary`, `VoxelRenderer`, `VoxelGraphicsPanel` | 含于 `core/` & `ui/` |
| 8 | **演员、骨骼、动作与道具** | `actor/`: 骨骼/自定义模型（`.bbmodel`）/皮肤/`ActorActionClip`/`ActorPoseClip`/道具系统 (`RuntimeProp`, `ActorPropEvent`) | 217（合） |
| 9 | **演员路径、注视与关系** | `actor/path/`, `ActorLookAt`, `ActorRelation`, `ActorPathLibraryPanel` | 同上 |
| 10 | **演员组、群演与试演** | `actor/group/`, `ui/actor/pose/`: `EnsemblePanel`, `EnsembleRehearsal`, `EnsembleFormation`, `EnsembleAvoidance`, `CrowdStagePanel`, `CrowdTraffic`, `SoloStagingPanel` | 含于 `actor/` & `ui/` |
| 11 | **摄像机与动态运镜** | `CustomPathClip`, `OrbitPathClip`, `DollyPathClip`, `CranePathClip`, `FollowCamera`, `RecordedCamera`, `CameraCut`, `TimelineCameraController`, `CameraTrackSampler` | 含于 `timeline/` & `client/` |
| 12 | **正交相机与建筑图纸** | `OrthoPathClip`, `OrthoViewPreset`, `CameraProjectionMath`, `BlueprintOverlayConfig`, `BlueprintOverlayLayout`, `BlueprintSheetCompositor`, `OrthoWaterFillRenderer` | 含于 `timeline/`、`client/`、`export/` |
| 13 | **灯光与灯光动画** | `lighting/`: `PointLight` (点/聚/线/面), `LightRig`, `LightTimelineClip`, `LightGroup`, `LightAnimationPresets`, `PointLightRuntime` | 27 |
| 14 | **环境与场景控制** | `TrackType.TIME` / `WEATHER` / `SEASON`, `season/`: `SeasonWorldEffects`, `SeasonSnowManager`, `WaterFreezeManager`, `TimelineWorldController`, `TimelineWeatherController` | 14 + `timeline/` |
| 15 | **粒子与视觉效果** | `core/animation/effect/`, `BlockParticleBudget`, `WeatherParticleController`, `ExportParticleControl`, `VideoExportParticleMixin`, `AnimationEventParticles` | 分散在 `core/`、`export/`、`actor/` |
| 16 | **音频与音效** | `timeline/model/audio/`: `AudioTrack`, `AudioEvent`, `AudioTimelineClip`, `AudioTrackSampler`, `TimelineAudioExporter`, `ScheduledAudioMixer`, `PcmAudioMixer` | 含于 `timeline/` & `export/` |
| 17 | **镜头效果与后处理** | `CameraDepthOfField` (`camera_dof.fsh`), `IrisDepthOfFieldCompat`, `ActorCameraShakeSampler`, `WholeContainerCameraShake`, `CameraViewportProfile` | 含于 `client/` & `actor/` |
| 18 | **素材、预设与资源管理** | `actor/asset/project/` (`ProjectAssetAuthority`), `GlobalAnimationPackStore` (`.dirpack`), `PersonalTemplates`, `VoxelPresetLibrary`, `BlockLibraryStore`, `EffectPresetRegistry` | 跨包分布 |
| 19 | **视频、静帧与序列导出** | `export/video/`: `VideoExportManager`, `VideoExportTask`, `VideoRenderPipeline`, `OffscreenVideoRenderer`, `FFmpegVideoEncoder` (MP4/WebM), `PngSequenceEncoder` (+EXR 深度), `PngStillEncoder`, `VideoExportQueue` | 45 |
| 20 | **国际化与用户配置** | `i18n/` (`DirectorI18n`, `DirectorLang`, `en_us.json` / `zh_cn.json` 对称), `config/DirectorConfig` | 17 |
| 21 | **性能、诊断与异常恢复** | `DirectorPerformanceDiagnostics`, `PerformanceDiagnosticsDialog`, `JsonRecoveryCopy`, `ProjectLoadTransaction` 回滚日志 | 含于 `client/`、`ui/`、`persistence/` |
| 22 | **自动化测试与构建** | JUnit 5（670 套件 / 4,723 测试）、Fabric Loom 1.14.10、Gradle `test remapJar` | `src/test/` |

---

## 4. 功能成熟度矩阵

> 分类标准：`FROZEN`（专项验收通过并冻结） · `IMPLEMENTED`（功能完整但缺少独立专项真机验收） · `PARTIAL`（部分实现或链路不完整） · `BACKEND_ONLY`（仅底层无创作入口） · `PLACEHOLDER`（占位/空实现/无领域模型） · `NOT_IMPLEMENTED`（未实现） · `UNKNOWN`（证据不足）。

| 系统 / 子功能 | 成熟度 | 依据说明 |
|---|---|---|
| 基础渲染与 Sodium/Iris 兼容底座 | **`FROZEN`** | Phase 2.6.5.3 / 2.7 / 2.10-G.3.1 / 2.11-A 专项验收通过 |
| 工程持久化与事务切换（`.director` v2） | **`FROZEN`** | Phase 2.7.4 / 2.11-E.1（24/24）验收通过 |
| 容器建造/拆除动画与选区管理 | **`FROZEN`** | Phase 2.6.5.3-b2 / 2.11-D.1 验收通过 |
| 演员基础、路径、注视、道具与演员组 | **`FROZEN`** | Phase 2.8 全系列（A–G、UX）专项冻结 |
| 群演编队、联合避碰与试演（Ensemble/Crowd/Rehearsal） | **`IMPLEMENTED`** | 已接入 `ActorsPanel -> ActorAnimationAssetPanel` 并有单元测试，但缺少独立专项真机验收，且静态 UI 状态清理存在隐患 |
| 摄像机运镜、镜头切换与属性编辑 | **`FROZEN`** | Phase 2.9 / 2.11-D.1–D.4 验收通过 |
| 正交相机与建筑图纸系统 | **`FROZEN`** | Phase 2.12 A–R 全 9 阶段累计 405 项真机验收通过 |
| 灯光系统与灯光动画（点/聚/线/面） | **`FROZEN`** | Phase 2.10 A–E / G.2（34/34）验收通过 |
| 景深（DoF）与 Iris+BSL 兼容 | **`FROZEN`** | Phase 2.10-G.3（38/38）/ G.3.1（40/40）/ G.4（22/22）验收通过 |
| 时间线编辑、快捷键与多选事务 | **`FROZEN`** | Phase 2.11-D.2（39/39）/ D.4 验收通过 |
| 视频导出（MP4 / WebM / PNG 序列 / EXR 深度 / 静帧） | **`FROZEN`** | Phase 2.11-C / E.2（30/30）/ 2.12-E.1–E.2 验收通过 |
| 体素图形（3D 字体/图片/结构/入场退场/形变/预设） | **`IMPLEMENTED`** | 完整数据模型、渲染器、UI 与导出支持，但无独立专项冻结报告 |
| 环境控制：世界时间（`TIME`）与季节（`SEASON`） | **`IMPLEMENTED`** | 完整时间线轨道 + 预览/导出一致，但 `MenuBarPanel` 缺失“添加轨道”入口 |
| 环境控制：天气（`WEATHER`）与云层 | **`PARTIAL`** | 降水/云/闪电闪烁预览与导出一致；但 `WeatherFogController` 禁用（空实现）、`SpecialWeatherType`/`puddleLevel` 无渲染 Pass、雷声音效仅预览不导出 |
| 音频与音效（`AUDIO`） | **`PARTIAL`** | Minecraft `SoundEvent`/资源包 OGG 触发、`AudioTimelineClip` 音量包络、离线多轨混音与 FFmpeg 时长裁切已通过 Phase 2.11-E.2（30/30）验收；**本地外部音频（WAV/MP3/OGG）导入、真实 PCM 波形、中途定位试听与 BPM/节拍网格尚未实现** |
| 镜头震动（Camera Shake） | **`PARTIAL`** | 仅通过演员事件或容器落地触发，无独立摄像机轨道震动；**与 `TRUE_ORTHO` / `SHADER_COMPAT_TELEPHOTO` 叠加导致投影模式重置的问题已于 Phase 2.13-B.1 定向修复** |
| 粒子系统 | **`PARTIAL`** | 容器/天气/演员事件粒子在视频导出中已实现确定性步进；但无独立粒子发射器轨道，且静帧 PNG 主动禁粒子 |
| 画面遮罩与构图辅助（Letterbox / Safe Area） | **`PARTIAL`** | 仅编辑期预览叠加，不烘焙至导出成片；无暗角（Vignette）或自定义遮罩 |
| 跨工程素材与预设复用 | **`PARTIAL`** | `.dirpack` 动作包、个人表演模板、体素资产/预设与方块调色板已支持全局跨工程复用；皮肤、`.bbmodel`、骨架、姿态、路径、容器、摄像机与灯光仍仅限单世界或内置预设 |
| 缺失素材恢复 | **`PARTIAL`** | 有 JSON 损坏备份与动作包断链修复；缺少统一缺失素材批量重链接面板 |
| 调色 / 曝光 / LUT / 环境属性面板 | **`PLACEHOLDER`** | `ProjectEnvironmentPropertyAdapter` / `PhysicsEnvironmentPropertyAdapter` / `MaterialLibraryPropertyAdapter` 均为无领域类的反射占位适配器 |
| 屏幕淡入淡出（黑场/白场）与镜头叠化转场 | **`NOT_IMPLEMENTED`** | 仅有硬切（`cameraCutTimes`），无屏幕淡入淡出或叠化转场 |
| 2D 字幕 / 文字叠加 / Lower Thirds | **`NOT_IMPLEMENTED`** | 仅支持 3D 体素文字（`VoxelGraphic`）与正交静帧图纸标题栏，无视频 2D 字幕轨道 |
| 音乐驱动 / BPM 节拍网格 / 波形对齐 | **`NOT_IMPLEMENTED`** | `renderAudioEventsAsWaveform` 仅为事件密度 LOD 折线，无真实 PCM 波形或节拍系统 |

---

## 5. 已冻结系统清单

依据 `docs/reviews/` 历史验收报告，以下系统处于正式冻结或条件冻结维护状态（不主动重构）：
1. **基础渲染与 Sodium/Iris 兼容**（Phase 2.6.5.3 / 2.11-A）
2. **工程持久化、存档隔离与生命周期**（Phase 2.7.4 / 2.11-E.1）
3. **容器建造与拆除动画系统**（Phase 2.6.5.3-b2 / 2.11-A）
4. **演员基础、骨骼姿态、路径、注视、道具与演员组**（Phase 2.8 全系列）
5. **摄像机运镜、路径编辑与光学景深**（Phase 2.9 / 2.10-G.3–G.4）
6. **灯光与灯光动画系统**（Phase 2.10 A–E / G.2）
7. **全局管理面板、时间线编辑与世界交互**（Phase 2.11-D.1–D.4）
8. **视频与既有音轨导出系统**（Phase 2.11-C / E.2）
9. **正交相机与建筑蓝图输出系统**（Phase 2.12 A–R，本轮正式冻结）

*(注：Phase 2.11-B/E.3 大型工程长时间运行与极限规模压测为条件冻结，保留真机长时显存观察项。)*

---

## 6. 部分实现、占位及缺失功能清单

- **占位/空实现（需清理或决策）**：
  - `ProjectEnvironmentPropertyAdapter`、`PhysicsEnvironmentPropertyAdapter`、`MaterialLibraryPropertyAdapter`（均注册在 `PropertyAdapterBootstrap`，但无对应领域类）。
  - `TimelineProjectPropertyAdapter`（4 处 `// TODO` 按钮）、`TimelineSequencePropertyAdapter:415`、`TimelineTrackPropertyAdapter:180` 为空操作按钮。
  - `WeatherFogController`（方法全为空实现）；`WeatherSkyController`（空壳门面）。
  - `MenuBarPanel:536` 浅色主题菜单项永久禁用；`ToolPropertiesPanel` 已废弃但仍留在 `PanelFactory`/`PanelId`。
- **部分实现（已有底座但链路不完整）**：
  - **音频系统**：无外部 BGM 文件（MP3/WAV/OGG）导入、无时间线拖拽定位试听、无真实 PCM 波形、无环境/雷声导出混音。
  - **跨工程素材复用**：缺少统一的资产浏览器与缺失素材重链接，皮肤/模型/路径/镜头/灯光配置无法跨工程导出复用。
  - **群演与试演系统（Ensemble/Crowd）**：功能已落地但缺少独立真机专项验收，且静态 UI 状态在跨工程切换时存在懒清理风险。
  - **天气高级视觉**：`WeatherKeyframe` 中的 `fogDensity`、`SpecialWeatherType`、`puddleLevel` 尚未接入渲染管线。
  - **大型工程效率**：时间线缺轨道搜索/过滤与通用轨道文件夹，6 域自动保存仍在渲染主线程同步执行。
- **尚未实现（创作表达空白）**：
  - 屏幕黑场淡入淡出 / 镜头叠化转场。
  - 视频 2D 字幕 / 片头片尾文字叠加。
  - 音乐驱动创作（外部音乐 + 波形 + BPM 节拍吸附）。
  - 独立摄像机震动轨道与基础色调/暗角/烘焙遮罩后处理。

---

## 7. 五条真实创作工作流分析

| 工作流 | 已有入口与可用能力 | 重复操作 / 缺失环节 | 生产阻塞风险 | 验收证据与待验证项 |
|---|---|---|---|---|
| **A. 建筑建造展示视频** | 容器生成 → 建造/拆除动画 → 摄像机运镜/正交镜头 → 灯光/景深 → MP4 导出 | 容器片段不支持直接复制（`DuplicateClipCommand` 明确拒绝）；大型工程缺少轨道文件夹与轨道搜索；60s 主线程自动保存可能引发偶发卡顿 | **低**（已可稳定生产） | Phase 2.11-A/C/E.2、2.12-R 已验证；极限规模长时显存待实际创作持续观察 |
| **B. 城市或建筑群漫游视频** | 多摄像机轨道 + `cameraCutTimes` 硬切 + 时间/天气/季节轨道 + 大退距正交/透视导出 | 无画面黑场淡入淡出/转场（只能硬切或导出后进外部剪辑软件）；天气雾效 `WeatherFogController` 禁用；无外部 BGM 同步预览 | **中低**（画面可完成，后期衔接需外部剪辑） | Phase 2.9、2.12-R 已验证；多轨道长时间连续运镜 + 季节/天气混合待组合压测 |
| **C. 多演员剧情演出视频** | 演员模型/皮肤/骨骼/动作包（`.dirpack`）+ 路径/注视/道具 + 演员组 + 群演试演（Ensemble/Crowd） | 皮肤与 `.bbmodel` 模型需按世界逐一重新导入；群演模块缺少独立真机专项验收；`EntityClipSampler:546` 与 `RuntimeProp:234` 存在未完成 TODO | **中**（基础剧情可用，群演与跨世界复用需加固） | Phase 2.8 已冻结基础与演员组；群演/编队/联合避碰需独立专项真机验收 |
| **D. 音乐驱动的建筑及视觉演出** | `TrackType.AUDIO` 仅支持 Minecraft 资源包 `SoundEvent` 瞬时触发 + 容器/灯光/体素/相机时间线 | **核心缺失**：无法导入本地 BGM（WAV/MP3/OGG）、无法在时间线任意位置听音乐对齐节奏、无真实波形显示、无 BPM/节拍网格与吸附 | **高（当前阻塞生产）** | 仅验证过 Minecraft 内置音效导出混音（Phase 2.11-E.2），音乐驱动工作流尚未闭环 |
| **E. 建筑轴测、立面及剖面图纸输出** | 正交相机四视图预设 + 自动构图 + 剖面偏移/水体填充 + 浅色/深蓝蓝图叠加 + `StillExportDialog` / 属性面板一键 4K PNG | 常规建筑展示与图纸已闭环；单帧静帧不渲染粒子（设计如此） | **极低**（已完备） | Phase 2.12-E.2（54/54）与 2.12-R（53/53）已正式冻结 |

---

## 8. 素材及复用能力审查

- **已成熟跨工程复用**：
  - 全局动作包 `.dirpack`（`GlobalAnimationPackStore`，支持封面、依赖图、断链修复、导入/发布）。
  - 个人表演模板（`PersonalTemplates`：单人/双人/群演/卡司）。
  - 体素资产与预设库（`VoxelAssetFiles`、`VoxelPresetLibrary` 支持链接/独立实例）。
  - 便携方块调色板（`BlockPaletteFile`，含图片取色与世界扫描）。
- **仅限单世界或内置预设（跨工程复用断层）**：
  - 演员皮肤（`ActorSkinStorage`）、自定义 `.bbmodel` 与骨架（`CustomModelLibrary` / `CustomRigLibrary`）、保存姿态（`ActorSavedPoseLibrary`）、演员路径库（`ActorPathLibrary`）均绑定在 `saves/<world>/director/`，缺少全局库或一键导入导出。
  - 容器动画预设与灯光动画预设仅内置固定条目，不支持用户保存自定义预设；摄像机无自定义镜头/运镜预设库。
  - 音频无外部文件导入与资产打包机制。
- **缺失素材恢复**：`ProjectAssetDiagnosis` 具备完整损坏/缺失/哈希校验诊断码，但缺少统一“缺失素材一键重链接”界面。

---

## 9. 环境及场景演出审查

- **已接入时间线且预览/导出一致**：
  - **`TrackType.TIME`**（`TimeKeyframe`）：自然昼夜 tick 与自定义太阳高度/方位角，完整预览与导出一致。
  - **`TrackType.SEASON`**（`SeasonKeyframe`）：四季/气候预设、草叶/天空/雾色染色、虚拟积雪与结冰，`VideoRenderPipeline` 通过 `SeasonWorldEffects.awaitTerrain()` 保证导出就绪。
  - **`TrackType.WEATHER` + 云层**（`WeatherKeyframe`）：降水强度/类型、云量/云速/云亮度与闪电天光闪烁支持预览与导出。
- **已确认缺口**：
  1. `MenuBarPanel -> Timeline -> Add Track` 遗漏 `TIME`、`SEASON`（及 `CONTAINER`、`LIGHT`、`VOXEL`），入口不统一。
  2. `WeatherFogController` 被整体禁用（空操作），导致天气面板的雾浓度/雾色参数实际不生效。
  3. `SpecialWeatherType`（沙尘暴/暴风雪/浓雾爆发/热浪）与 `puddleLevel` 无对应渲染 Pass。
  4. 雷声与天气环境音仅实时预览播放，未接入 `TimelineAudioExporter` 离线混音。

---

## 10. 镜头效果及成片表达审查

- **已具备能力**：
  - 12-tap Vogel Disk **景深（DoF）**（含 Iris+BSL 兼容层与准星测距，`TRUE_ORTHO` 自动安全禁用）。
  - 多摄像机轨道**硬切**（`cameraCutTimes`）与多画幅输出（16:9 / 9:16 / 1:1 / 4:3 / 21:9 / 自定义）。
  - **4 类世界空间灯光**与 9 种内置灯光动画预设（基于 Minecraft 0..15 标量光照，无 RGB 彩色光发射）。
  - **3D 体素图形**（支持 3D 字体、图片、结构与多种入场/退场/形变特效）。
  - 预览期构图参考线与 Letterbox 遮罩（不烘焙进成片）。
- **已确认缺陷与空白**：
  - **潜在跨系统 Bug（代码已确认）**：`ActorCameraShakeSampler` 与 `WholeContainerCameraShake` 构造 10 参数 `CameraSample`，若在 `TRUE_ORTHO` 镜头期间触发震动，会意外将投影模式重置为 `PERSPECTIVE`。
  - **成片表达缺口**：无屏幕黑场/白场淡入淡出、无镜头叠化转场、无 2D 字幕/片名叠加轨道、无色调/曝光/暗角后处理（`ProjectEnvironmentPropertyAdapter` 仅为占位空壳）。

---

## 11. 大型工程创作效率审查

- **已有良好基础**：`TimelineTrack.getClipsInRange` 已实现前缀最大二分索引；容器、灯光、体素与动作库已有搜索框；时间线支持框选与批量移动/删除事务；`DirectorPerformanceDiagnostics` 已实现零分配环形缓冲统计。
- **代码识别的潜在瓶颈（无真机压测数据，标注为静态推断）**：
  1. **主线程同步 6 域自动保存**：`AutoSaveManager.tick()`（`AutoSaveManager.java:35-48`）直接调用 `TimelineModel.save()`（`TimelineModel.java:313-348`），在渲染线程同步串行落盘时间线 + 5 个演员库 JSON，绕过了已有的 `ActorLibrarySaveQueue` 后台线程池。
  2. **时间线缺少组织与搜索**：无轨道搜索/类型过滤、无通用轨道文件夹（仅有演员组折叠文件夹）；`ActorSelectorPanel` 与 `ActorPathLibraryPanel` 缺少搜索框。
  3. **残余高复杂度扫描**：`TimelineModel.pruneDetachedSelection()` 在每次命令/Undo/Redo 时对每个选中项调用 `containsSelectable`（`O(S·T·C)`）；`TimelineTrack.findClipAtTime()` 仍为线性扫描未复用二分索引。
  4. **同步工程加载**：`ProjectLoadTransaction` 在调用线程同步缓冲最高 64 MiB 时间线 + 256 MiB 容器字节并计算 SHA-256，无进度反馈。
  5. **诊断面板信息未全量暴露**：`PerformanceDiagnosticsDialog` 未展示已采集的 `containerSampleMs`、`cameraSampleMs`、`uiMs`、`exportCpuMs`。

---

## 12. 技术债务与维护风险

### P0（崩溃 / 数据丢失 / 核心功能完全不可用）
- **无已确认 P0 缺陷**（原列于 P0 的同步自动保存缺乏实际性能测量证据，已降级为 P2 待测量性能风险；原列于 P0 的 `EntityClipSampler:546` 与 `RuntimeProp:234` 经 B.1 复核确认为已替代遗留代码/注释，不构成运行时缺陷）。

### P1（明确影响创作的功能缺陷 / 状态污染 / 跨系统 Bug）
1. **震动及派生采样覆盖正交投影模式**（**已于 Phase 2.13-B.1 修复**）：`ActorCameraShakeSampler`、`WholeContainerCameraShake`、`ActorAnimationEventEffects`、`CameraRuntime.lerpSamples`、`CustomPathClip` 与 `CameraTrackSampler` 原 10 参数构造路径会丢失 `projectionMode` / `orthoHalfHeight`。
2. **群演/动作面板静态状态懒清理**（**B.2 部分收口**）：`CrowdStagePanel`、`CrowdFormationPanel`、`PerformancePackPanel` 与 `SequenceRoutePreview` 已于 Phase 2.13-B.2 接入 `ActorAnimationEditingLifecycle.resetProjectScopedPanels()` 主动清理；`ActorAnimationAssetPanel.java` 自身静态字段因属受保护并行开发文件，待并行开发提交后补接。

### P2（局部功能异常 / 待测量性能风险 / 误导性 UI / 维护风险）
3. **主线程 6 域同步自动保存（待测量性能风险，转入 B.3 先测后定）**：`AutoSaveManager.java:35-48` → `TimelineModel.java:313-348`，无实际压测数据前不贸然异步化。
4. **已注册属性面板中的空操作 TODO 按钮（转入 B.4 清理）**：`TimelineProjectPropertyAdapter.java:365,379,590,603`、`TimelineSequencePropertyAdapter.java:415`、`TimelineTrackPropertyAdapter.java:180`。
5. **默认 DockSpace 与面板配置漂移（转入 B.4）**：`LightsPanel` 与 `VoxelGraphicsPanel` 在 `UIConfigurationBuilder.java:369-378` 强制添加但未写入 `DockSpaceLayoutBuilder.buildDefaultLayout()`；4 个已注册面板被 `ui-config.json` 遮蔽。
6. **重度 Mixin 与硬编码版本检查（仅记录）**：84 个 Mixin（含 7 个 Sodium 内部类 Mixin）；`VersionCompatibilityChecker.java:25-30` 硬编码 `MINECRAFT_MAX_VERSION = "1.21.10"`。
7. **3 个无领域模型的占位属性适配器（转入 B.4 核查）**：`ProjectEnvironmentPropertyAdapter`、`PhysicsEnvironmentPropertyAdapter`、`MaterialLibraryPropertyAdapter`。

### P3（轻度 UI 细节 / 已替代遗留注释 / 代码整洁度）
8. **已替代遗留 TODO（非运行时缺陷）**：`EntityClipSampler.java:546`（`followPath` 已被 `ActorPathClip` 替代且无 UI 创建入口）；`RuntimeProp.java:234`（`setWorldTransform` 零调用方，实际走 `updateSocketTransform`/`setWorldMatrix` → `syncVisual`）。
9. **包名与类名重复 / 超大类（暂不主动重构）**：`com.director.compat` 与 `com.director.compatibility` 并存；存在两个不同包下的 `SelectionManager`；残留 15 处 `@Deprecated` 兼容桩；10 个文件超过 2,000 行。
10. `MenuBarPanel.java:352-366` 缺少 5 类轨道的“添加轨道”入口；`MenuBarPanel.java:536` 浅色主题菜单永久灰置；`ToolPropertiesPanel` 废弃未移除。

---

## 13. 候选开发专项及优先级

| # | 候选专项 | 当前状态 | 缺失能力 | 创作价值 | 涉及系统与文件 | 对已冻结系统影响 | 复杂度 | 回归风险 | 建议优先级 | 建议验收方式 |
|---|---|---|---|---|---|---|---|---|---|---|
| **C1** | **外部音频导入、波形与音乐驱动时间线** | `PARTIAL` / `NOT_IMPLEMENTED` | 本地 WAV/OGG/MP3 导入、时间线任意点定位试听、真实 PCM 波形显示、BPM 节拍网格与吸附、音频裁切/淡入淡出、PNG 序列伴随 WAV 导出 | **极高**（直接打通工作流 D 与所有配乐建筑/剧情大片） | `timeline/model/audio/`, `ui/timeline/audio/`, `export/video/TimelineAudioExporter`, `ScheduledAudioMixer` | 低（扩展 `AudioTrack` 与混音输入，不动渲染/相机/容器） | 中高 | 中 | **P0（首选）** | 导入真实 BGM 试听/拖动/30&60fps 导出音画同步真机验收 + 混音单测 |
| **C2** | **群演/编队/试演独立专项审查与稳定性收口** | `IMPLEMENTED`（未专项验收） | 清除 `ActorAnimationAssetPanel`/`CrowdStagePanel` 静态状态跨工程泄漏；修复 `EntityClipSampler`/`RuntimeProp` TODO；完成群演/编队/避碰全链路真机验收 | **高**（盘活已投入大量开发的群演系统，消除 P1 内存/状态残留风险） | `ui/actor/pose/*`, `actor/group/`, `EntityClipSampler`, `RuntimeProp` | 低（局限于演员与群演子系统） | 中 | 中低 | **P0 / P1** | 群演多角色编队 + 跨工程切换 + Undo/Redo + 导出真机验收 |
| **C3** | **基础成片后期：屏幕淡入淡出与轻量化 2D 字幕/遮罩** | `NOT_IMPLEMENTED` / `PARTIAL` | 屏幕黑/白场淡入淡出、可选烘焙 Letterbox 遮罩、基础 2D 字幕/片名叠加（预览与导出一致）；顺手修复震动覆盖 `TRUE_ORTHO` 缺陷 | **高**（大幅减少成片出片后必须进外部剪辑软件的次数） | `GameRendererMixin` / `VideoRenderPipeline` / `CameraHudOverlayRenderer` / `ActorCameraShakeSampler` / `WholeContainerCameraShake` | 低至中（后处理末端叠加，不改动核心 3D 渲染与景深） | 中 | 中 | **P1** | Vanilla/Sodium/Iris+BSL 下预览与 MP4 导出成片一致性验收 |
| **C4** | **大型工程效率与核心技术债清理** | `PARTIAL` | 自动保存异步化（解除渲染主线程 6 域同步阻塞）、时间线轨道搜索/过滤与通用轨道文件夹、清理 3 个占位适配器与空 TODO 按钮、修复 `DockSpace` 初始停靠与菜单缺项 | **中高**（直接提升中大型工程流畅度与交互完整性） | `AutoSaveManager`, `TimelineModel`, `TimelinePanel`, `MenuBarPanel`, `DockSpaceLayoutBuilder`, `PropertyAdapterBootstrap` | 中低（需谨慎回归保存/撤销与布局恢复） | 中 | 中 | **P1** | 大型工程编辑/自动保存无卡顿 + 轨道过滤/折叠 + 工程保存回归 |
| **C5** | **跨工程素材复用与缺失素材重链接** | `PARTIAL` | 将皮肤、`.bbmodel`、骨架、路径、相机与灯光预设纳入统一跨工程导入/导出，并提供缺失素材批量重链接面板 | **中**（多工程系列视频创作者收益显著） | `actor/asset/`, `actor/skin/`, `actor/model/`, `actor/path/`, `lighting/`, `ui/dialogs/` | 低（增量资产工具，不改变 `.director` v2 兼容） | 中 | 低 | **P2** | A/B 跨世界工程复用素材 + 断链修复真机验收 |
| **C6** | **环境渲染补完（天气雾效、特效天气与环境音导出）** | `PARTIAL` | 恢复/重审 `WeatherFogController`、补齐雷声/雨雪环境音导出混音、评估 `SpecialWeatherType` 留存或精简 | **中低**（已有时间/季节/雨雪云层基础，属于锦上添花） | `WeatherFogController`, `WeatherEventController`, `TimelineAudioExporter`, `BackgroundRendererMixin` | 中（涉及雾效与 Iris/BSL 兼容） | 中 | 中 | **P2** | Vanilla/Sodium/Iris+BSL 天气雾效与雷声导出验收 |

---

## 14. 推荐的后续开发路线

基于实际代码现状与投入产出比，推荐 **Phase 2.13** 按以下顺序推进（每阶段独立验收并冻结）：

1. **Phase 2.13-B（质量与债务底座）**：**核心技术债清理 + 群演/试演专项收口（C2 + C4 核心项）**
   - 先行消除主线程 6 域同步自动保存、群演静态状态跨工程泄漏、震动覆盖 `TRUE_ORTHO`、空操作 TODO 按钮与占位适配器，同时正式验收并冻结已开发完成的群演/编队/试演系统。
2. **Phase 2.13-C（最大创作短板）**：**外部音频/BGM 导入、真实波形与音乐驱动时间线（C1）**
   - 彻底打通“工作流 D（音乐驱动建筑与视觉演出）”，让 Director 具备独立的音乐配乐与卡点创作闭环。
3. **Phase 2.13-D（成片表达闭环）**：**基础成片后期：屏幕淡入淡出、2D 字幕与烘焙遮罩（C3）**
   - 保持轻量化定位（不做复杂非线性剪辑软件），但让导出成片直接具备片头/片尾、黑场转场与基础字幕能力。
4. **Phase 2.13-E（多工程生产效率）**：**时间线组织增强（搜索/文件夹）+ 跨工程素材复用与重链接（C4 剩余 + C5）**
   - 面向长期多集系列创作者提升资产复用与复杂工程管理效率。

---

## 15. 仍需用户确认的产品设计决策

在启动 **Phase 2.13-B** 之前，建议由你拍板以下 4 项产品方向：
1. **下一阶段顺序**：先做 **「技术债清理 + 群演专项验收」** 夯实底座，还是优先攻克 **「外部音频/BGM + 波形 + 节拍」** 补齐最大创作短板？
2. **外部音频存储策略**：导入的本地 BGM（WAV/OGG/MP3）应采用**工程内嵌（打入 `.director` 归档）**还是**外部路径引用 + 缺失重链接**（避免 `.director` 归档体积暴涨）？
3. **成片后期定位边界**：是否希望在 Director 内内置**屏幕淡入淡出与基础 2D 字幕**，还是坚持纯 3D 渲染出片、把转场与字幕留给外部剪辑软件（如 Premiere / 剪映 / DaVinci）？
4. **未完成天气字段处理**：`WeatherKeyframe` 中已声明但未渲染的 `SpecialWeatherType`（沙尘暴/热浪等）与已禁用的 `WeatherFogController`，是计划后续补齐渲染，还是从 UI 隐藏/精简以保持界面诚实？

---

## 16. 实际检查的代码文件及依据

- **核心与 UI**：`DirectorUIManager.java`, `UIConfigurationBuilder.java`, `DockSpaceLayoutBuilder.java`, `MenuBarPanel.java`, `DialogManager.java`, `PanelFactory.java`, `PropertyAdapterBootstrap.java`, `DirectorPerformanceDiagnostics.java`, `PerformanceDiagnosticsDialog.java`, `ui-config.json`
- **时间线与持久化**：`TrackType.java`, `TimelineModel.java`, `TimelineTrack.java`, `TimelineCommandHistory.java`, `AutoSaveManager.java`, `DirectorProjectArchive.java`, `ProjectLoadTransaction.java`, `ContainerPersistence.java`, `TimelineModelPersistence.java`
- **演员、群演与素材**：`ProjectAssetAuthority.java`, `GlobalAnimationPackStore.java`, `PersonalTemplates.java`, `ActorSkinStorage.java`, `CustomModelLibrary.java`, `ActorPathLibrary.java`, `ActorAnimationAssetPanel.java`, `CrowdStagePanel.java`, `EntityClipSampler.java`, `RuntimeProp.java`
- **环境、灯光与体素**：`TimeKeyframe.java`, `SeasonKeyframe.java`, `WeatherKeyframe.java`, `WeatherFogController.java`, `WeatherEventController.java`, `SeasonWorldEffects.java`, `PointLightRuntime.java`, `LightAnimationPresets.java`, `VoxelGraphic.java`, `VoxelPresetLibrary.java`
- **相机、效果与导出**：`CameraDepthOfField.java`, `IrisDepthOfFieldCompat.java`, `ActorCameraShakeSampler.java`, `WholeContainerCameraShake.java`, `CameraViewportProfile.java`, `CameraHudOverlayRenderer.java`, `VideoExportSettings.java`, `FFmpegVideoEncoder.java`, `PngSequenceEncoder.java`, `PngStillEncoder.java`, `TimelineAudioExporter.java`, `AudioTrackSampler.java`, `TimelineAudioRenderer.java`
- **历史审查报告**：`docs/reviews/PHASE_2_12_R_ORTHOGRAPHIC_CAMERA_FINAL_REVIEW.md` 及 `docs/reviews/` 全量阶段报告目录

---

## 17. 最终提交 SHA

- 本报告随 Phase 2.13-A 文档提交一并入库（详见当前分支最新 commit）。
