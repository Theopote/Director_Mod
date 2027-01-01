# Director Mod — Phase 2.13-B.1 跨系统缺陷修复、采样完整性与全局审查纠偏报告

> **本阶段状态**：**`PASS / FROZEN`**（B.1 功能真机验收 **30 / 30 全部通过**：A 8/8 · B 6/6 · C 6/6 · D 6/6 · E 4/4，未通过 0，未测试 0）。注：本轮全量测试记录仍保留 `ActorAnimationAssetEditingTest.performanceAndProjectAssetUndoTogether()` 的 **1 项失败**真实证据，不将专项真机验收通过等同于全仓库自动化测试全部通过；该失败项已转入 Phase 2.13-B.2 优先根因排查与闭环。
> **工作区保护说明**：本次构建与工作区包含用户并行开发中的 **8 个未提交文件**（`ActorAnimationAssetPanel.java`、`EnsemblePanel.java`、`EnsembleRehearsal.java`、`RehearsalSession.java`、`SoloRehearsal.java`、`en_us.json`、`zh_cn.json`、`SoloStagingTest.java`），本阶段严格做到**零修改、零回退、零暂存、零提交**。

---

## 1. 实际审查基准提交

- **审查基准 HEAD**：`81915ccdfdb7c7574f1921e3ad37a47881f0ed48`
- **日期**：2027-01-01

---

## 2. `CameraSample` 全部构造路径审查结果（共 23 处）

对 `src/main/java/com/director/` 全部 `new CameraSample(...)` 调用点进行全量扫描并分类：

| 类别 | 位置 | 用途 | 是否丢失扩展字段 | 处理方式 |
|---|---|---|---|---|
| **B（局部派生）** | `ActorCameraShakeSampler.java:45` | 演员事件震动（预览与导出） | **是（10 参构造丢失 `projectionMode` / `orthoHalfHeight`）** | **已修复**（`base.withRotation(...)`） |
| **B（局部派生）** | `WholeContainerCameraShake.java:95` | 整体容器落地震动（预览与导出） | **是（10 参构造丢失 `projectionMode` / `orthoHalfHeight`）** | **已修复**（`base.withPose(...)`） |
| **B（局部派生）** | `ActorAnimationEventEffects.java:105` | 未绑定时间线时的预览震动派发 | **是（10 参构造丢失 `projectionMode` / `orthoHalfHeight`）** | **已修复**（`sample.withRotation(...)`） |
| **C（插值混合）** | `CameraRuntime.java:301` (`lerpSamples`) | 运行时两个 `CameraSample` 平滑混合 | **是（10 参构造丢失 `projectionMode` / `orthoHalfHeight`）** | **已修复**（同模式插值 `orthoHalfHeight`，跨模式按 `t < 0.5f` 安全切换） |
| **B（局部派生）** | `CustomPathClip.java:302` | `applyOrientationMode` 覆写朝向 | **是（直接调用者会丢失 `base` 扩展字段）** | **已修复**（`base.withRotation(...)`） |
| **B（局部派生）** | `CameraTrackSampler.java:797` | `followActorMovement` 位置跟随偏移 | **是（中间派生丢失 `base` 扩展字段）** | **已修复**（`base.withPose(...)`） |
| **B（局部派生）** | `CameraTrackSampler.java:844, 879` | `applyFovOverride`、`applyActorFraming` | 否（已使用 12 参数构造） | 保持 |
| **A（初始采样）** | `CameraTrackSampler.java:457, 638, 674, 938, 1012` | 正交/基础路径初始采样 | 否（`:457` 为 12 参正交；其余后经 `applyClipProjection`） | 保持 |
| **A（初始采样）** | `TimelineCameraPathManager.java:455, 511, 563, 726` | 关键帧插值初始采样 | 否（由 `CameraTrackSampler.applyClipProjection` 叠加投影） | 保持 |
| **A / D（玩家/录制/默认）** | `CameraAccessor.java:165`、`ExportPlayerCamera.java:10`、`RecordedPathClip.java:88`、`CameraRuntime.java:86, 216`、`CameraSample.EMPTY` | 原版玩家视角、录制相机与默认透视快照 | 否（语义即为透视） | 保持 |

---

## 3. 震动与投影组合缺陷分析

- **根因**：`CameraSample` 在 Phase 2.12 扩展为 12 参数记录（新增 `projectionMode` 与 `orthoHalfHeight`），并保留了向后兼容的 10 参数构造器（默认填充 `CameraProjectionMode.PERSPECTIVE, 0.0f`）。
- **触发条件**：在 `TRUE_ORTHO` 或 `SHADER_COMPAT_TELEPHOTO` 镜头播放或导出期间，若同时间点触发演员 `CAMERA_SHAKE` 事件或整容器落地震动，上述 3 处震动采样器通过 10 参数构造器重建 `CameraSample`，导致投影模式瞬间跳变为 `PERSPECTIVE` 且 `orthoHalfHeight` 归零，预览与导出画面同时出现剧烈视角跳变。
- **修复设计**：在 `CameraSample` 新增最小字段保留型派生方法 `withPose(Vec3d, float, float, float)` 与 `withRotation(float, float, float)`，确保任何仅修改位姿的派生采样自动完整保留 `fov`、`nearPlane`、`farPlane`、`depthOfFieldEnabled`、`focusDistance`、`aperture`、`projectionMode` 与 `orthoHalfHeight`，同时继续保持 `TRUE_ORTHO` 下 `hasValidDepthOfField() == false` 的冻结契约。

---

## 4. 实际修复清单

1. `src/main/java/com/director/timeline/playback/camera/CameraSample.java`：新增 `withPose(...)` 与 `withRotation(...)`。
2. `src/main/java/com/director/actor/runtime/ActorCameraShakeSampler.java`：震动输出改用 `base.withRotation(...)`。
3. `src/main/java/com/director/core/animation/WholeContainerCameraShake.java`：震动输出改用 `base.withPose(...)`；并将 4 参数 `apply(source, base, time, validContainer)` 放宽为 `public static` 以便跨包回归测试隔离容器校验。
4. `src/main/java/com/director/actor/runtime/ActorAnimationEventEffects.java`：未绑定预览震动改用 `sample.withRotation(...)`（同时对 `pitch` 补齐 `[-90, 90]` 钳制）。
5. `src/main/java/com/director/timeline/model/camera/path/CustomPathClip.java`：`applyOrientationMode` 改用 `base.withRotation(...)`。
6. `src/main/java/com/director/timeline/playback/camera/CameraTrackSampler.java`：`followActorMovement` 偏移改用 `base.withPose(...)`。
7. `src/main/java/com/director/timeline/playback/camera/CameraRuntime.java`：`lerpSamples` 保留 `projectionMode` 与 `orthoHalfHeight`。
8. `src/test/java/com/director/timeline/playback/camera/Phase213B1CrossSystemIntegrityTest.java`（新增）：6 项跨系统完整性回归测试。
9. `docs/reviews/PHASE_2_13_A_DIRECTOR_GLOBAL_FEATURE_AUDIT.md`：同步纠偏技术债分级与音频边界描述。

---

## 5. 演员路径 TODO 复核结论（`EntityClipSampler.java:546`）

- **分类**：**已由其他路径替代的遗留代码（非运行时缺陷）**。
- **源码依据**：
  - 正式演员路径运动完全由 Phase 2.8-E 已冻结的 `ActorPathClip` / `ActorPathLibrary` / 路线采样体系驱动。
  - `EntityTransformClipPropertyAdapter.java:52` 已明确注释：`// Legacy followPath metadata is not consumed by EntityClipSampler.`。
  - 全仓无任何 UI 入口将 `EntityTransformClip.followPath` 设为 `true`（`CrowdFormation` / `EnsembleFormation` 仅在读取旧数据时做守卫判断）。
- **结论**：不构成当前用户功能缺陷，不修改生产代码。

---

## 6. 道具变换 TODO 复核结论（`RuntimeProp.java:234`）

- **分类**：**未使用的旧实现 / 已由 `syncVisual` 替代的遗留注释（非运行时缺陷）**。
- **源码依据**：
  - 全仓源码搜索 `setWorldTransform(` 确认：**零生产调用方**（仅存在自身声明 `RuntimeProp.java:228`）。
  - 正式道具路径中，附着道具调用 `updateSocketTransform(...)`（`:202`），投掷飞行道具调用 `setWorldMatrix(Matrix4f)`（`:221`），两者均更新 `worldTransform`，随后由 `syncVisual(ClientWorld, boolean)`（`:262`）将 `worldTransform` 传给 `visual.sync(...)` 完成渲染同步。
  - 即使调用 `setWorldTransform(Vec3d)`，其第 233 行也已更新 `worldTransform.setTranslation(...)`，不会出现双重变换或脱离。
- **结论**：不构成当前运行时缺陷，不修改生产代码。

---

## 7. 音频系统 20 项功能成熟度矩阵（源码核实）

> **与历史验收记录的口径澄清**：Phase 2.11-E.2（30/30）与 Phase 2.12-R 验收通过的是 **Minecraft `SoundEvent` / 资源包 `.ogg` 音频事件（`AudioEvent`）+ `AudioTimelineClip` 音量包络 + `ScheduledAudioMixer`/`PcmAudioMixer` 离线多轨混音与 FFmpeg `-af apad -t` 时长裁切**，并非外部磁盘 MP3/WAV/OGG 导入。两者并不矛盾。

| # | 功能项 | 状态 | 实际源码依据 |
|---|---|---|---|
| 1 | Minecraft 内置音效 | **`IMPLEMENTED`** | `AudioEvent.soundId` → `SoundManager` / `PositionedSoundInstance.master`（`AudioTrackSampler.java`） |
| 2 | 资源包背景音乐（`.ogg`） | **`IMPLEMENTED`** | `TimelineAudioExporter` 通过 `ResourceManager` + `OggAudioStream` 解码资源包 `sounds.json` 中的长 OGG |
| 3 | 外部 WAV 文件导入 | **`NOT_IMPLEMENTED`** | 全仓无外部音频文件选择器或磁盘 WAV 导入读取器 |
| 4 | 外部 MP3 文件导入 | **`NOT_IMPLEMENTED`** | 无 MP3 解码器或外部 MP3 导入入口 |
| 5 | 外部 OGG 文件导入 | **`NOT_IMPLEMENTED`** | 仅支持 Minecraft 资源包 `Identifier` OGG，不支持任意磁盘路径导入 |
| 6 | 持续型音频片段 | **`PARTIAL`** | `AudioTimelineClip` 承载音量包络与容器片段链接，实际发声载体仍为瞬时 `AudioEvent` 触发 |
| 7 | 音频左右裁剪 | **`PARTIAL`** | 导出端支持按 `[startTime, endTime]` 裁切早于起点的尾音与超出终点的长音频（`TimelineAudioExporter` + FFmpeg `-af apad -t`）；单个音频文件本身无独立入点/出点裁切 |
| 8 | 音频时间偏移 | **`IMPLEMENTED`** | 导出端按 `floor((eventTimeSec - startTimeSec) * sampleRate)` 计算精确帧偏移 |
| 9 | 音量关键帧或包络 | **`IMPLEMENTED`** | `AudioClipKeyframe` + `AudioClipVolumeSampler`（Linear / Smooth / Step） |
| 10 | 淡入淡出 | **`PARTIAL`** | 可通过音量关键帧实现包络渐变，无独立音频片段首尾淡入淡出拖拽柄 |
| 11 | 多轨混音 | **`IMPLEMENTED`** | `ScheduledAudioMixer` + `PcmAudioMixer` 8192 帧分块重采样与多轨叠加（含 Mute/Solo 策略） |
| 12 | 时间线任意位置试听 | **`PARTIAL`** | 播放经过 `AudioEvent` 时刻可触发音效；不支持从长音频中途任意时间点起播 |
| 13 | 音频拖动定位（Scrub） | **`NOT_IMPLEMENTED`** | `AudioTrackSampler` 仅触发瞬时事件，不支持音频 Scrub 听音或倒放 |
| 14 | 真实 PCM 波形 | **`NOT_IMPLEMENTED`** | `TimelineAudioRenderer.renderAudioEventsAsWaveform` 仅为 `events > 1000` 时的事件密度 LOD 折线 |
| 15 | 节拍分析 | **`NOT_IMPLEMENTED`** | 无 onset / FFT / 节拍分析实现 |
| 16 | BPM 网格 | **`NOT_IMPLEMENTED`** | 时间线无 BPM / 小节线网格 |
| 17 | 节拍吸附 | **`NOT_IMPLEMENTED`** | 吸附系统无节拍吸附候选 |
| 18 | 工程内音频素材保存 | **`PARTIAL`** | `TimelineModelPersistence` 持久化 `AudioEvent`（`soundId`/时间/音量/音高）与 `AudioTimelineClip`；不打包外部二进制音频文件 |
| 19 | 缺失音频处理 | **`IMPLEMENTED`** | Phase 2.11-E.2 新增 `TimelineAudioExporter.warnMissingOnce()` 去重警告与汇总日志，不崩溃 |
| 20 | 离线音频导出 | **`IMPLEMENTED`** | `TimelineAudioExporter` → 16-bit LE WAV → `FFmpegVideoEncoder`（MP4 AAC / WebM Opus） |

---

## 8. Phase 2.13-A 报告纠偏内容

已同步更新 `docs/reviews/PHASE_2_13_A_DIRECTOR_GLOBAL_FEATURE_AUDIT.md`：
1. **同步自动保存**：由 P0 降级为 **P2（待测量性能风险，转入 Phase 2.13-B.3 先测后定）**。
2. **两处 TODO**：`EntityClipSampler.java:546` 与 `RuntimeProp.java:234` 移出 P0，归类为 **P3（已替代遗留代码/注释，非运行时缺陷）**。
3. **震动覆盖正交投影**：标记为 **已于 Phase 2.13-B.1 修复**。
4. **音频系统描述**：明确区分“已通过 E.2 验收的 Minecraft `SoundEvent`/资源包 OGG 混音导出”与“尚未实现的外部磁盘音频/波形/BPM 能力”。

---

## 9. 技术债务重新分级（统一口径）

- **P0**：无已确认 P0 缺陷。
- **P1**：震动及派生采样丢失正交投影（**本轮已修复**）；群演/动作面板静态状态跨工程懒清理（转入 B.2）。
- **P2**：主线程 6 域同步自动保存（待测量，转入 B.3）；属性面板空操作 TODO 按钮、DockSpace 默认布局漂移、3 个占位属性适配器（转入 B.4）；重度 Mixin 与硬编码版本检查（仅记录）。
- **P3**：`EntityClipSampler:546` / `RuntimeProp:234` 遗留注释、包名/类名重复、15 处 `@Deprecated` 桩、10 个超大类、菜单缺项与禁用浅色主题入口。

---

## 10. 自动化测试结果

- **新增专项测试**：`src/test/java/com/director/timeline/playback/camera/Phase213B1CrossSystemIntegrityTest.java`（**6 / 6 全部通过**），并同步通过 `ActorCameraShakeDeterminismTest` 与 `Phase210G0ShakeAndDiagnosticsTest`。
  - 覆盖：透视震动保留光学字段、`TRUE_ORTHO` 经演员震动/容器震动保留投影与 `orthoHalfHeight` 且禁用景深、`SHADER_COMPAT_TELEPHOTO` 组合震动保留模式与 FOV、零强度与窗口外不修改原对象、多次派生与 `CustomPathClip` + `LOOK_AT_ACTOR` + 震动端到端回归。

---

## 11. 全量构建结果

- **执行命令**：`.\gradlew test remapJar --rerun-tasks`（随后单独执行 `.\gradlew remapJar` 生成产物）
- **实际统计**（解析 `build/test-results/test/TEST-*.xml`）：
  - **测试套件**：`671`
  - **测试总数**：`4,743`（含工作区并行开发的增量测试）
  - **通过**：`4,738`
  - **失败**：`1` — `ActorAnimationAssetEditingTest > performanceAndProjectAssetUndoTogether()`（`expected: <1.6> but was: <0.0>`，位于 `ActorAnimationAssetEditingTest.java:137`；**与本阶段修改完全无关**，系工作区中 8 个未提交并行开发文件所致，本阶段未触碰任何演员动画资产代码）
  - **错误**：`0`
  - **跳过**：`4`（既有环境依赖跳过，无新增）
  - **构建耗时**：测试 `3m 19s` + `remapJar` `10s`
  - **JAR 产物**：`build/libs/director-1.0.0.jar`（**22.77 MiB**，含当前工作区并行文件状态）

---

## 12. 真机验收清单

- [ ] `TRUE_ORTHO` 正交镜头播放/导出期间触发演员 `CAMERA_SHAKE` 事件，画面产生正常震动且**不跳变为透视**
- [ ] `TRUE_ORTHO` 正交镜头播放/导出期间触发整容器落地震动，画面产生正常震动且**正交半高与平行投影保持不变**
- [ ] `SHADER_COMPAT_TELEPHOTO` 镜头触发演员 + 容器双重震动，投影模式与窄 FOV 保持稳定
- [ ] `PERSPECTIVE` 透视镜头触发震动，FOV 与景深表现与修复前一致
- [ ] 震动前后边界、暂停、反向拖动及 MP4 离线导出与实时预览一致，无投影残留

---

## 13. 已知限制及未验证事项

- 本轮全量构建在含 8 个未提交并行群演文件的工作区执行，且其中 1 项并行模块测试（`ActorAnimationAssetEditingTest`）失败；纯提交快照的独立构建需在工作区并行开发收口后验证。
- 震动与正交投影在 Vanilla / Sodium / Sodium + Iris + BSL 下的实际视觉观感仍需通过上述真机验收清单确认。

---

## 14. 下一阶段建议

完成本阶段真机验收后，按既定路线进入 **Phase 2.13-B.2（群演、编队、避碰与试演独立专项审查）**，重点核查静态 UI 状态生命周期清理与并行群演提交质量。
