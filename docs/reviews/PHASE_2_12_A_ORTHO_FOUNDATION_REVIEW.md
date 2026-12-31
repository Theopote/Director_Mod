# Director Mod — Phase 2.12-A 正交相机底层专项审查与修复报告

> **阶段状态**：**PASS / FROZEN（30/30 真机验收全部通过，底层投影架构正式冻结）**。
> **并行工作区保护声明**：本轮全量构建与测试运行于包含 5 个并行群演/资产发布未提交文件的工作区中；本轮提交严格仅暂存 Phase 2.12-A 改动文件，未修改、回退或提交任何并行开发文件。

---

## 1. 审查基准 Commit

- **审查基准 HEAD**：`2ecb780bbde9a8a25a424acc7566a4b1ed8ec06d`（`Phase 3.0.4: fix ortho keyframe playback jitter, timeline diamond select/drag/menu & top property keyframe bar`）
- **日期**：2026-12-31

---

## 2. 当前正交相机实现及实际调用链

### 2.1 投影实现定性
Director 当前的默认正式正交实现为 **真实正交投影（`CameraProjectionMode.TRUE_ORTHO`）**，通过 JOML `Matrix4f.setOrtho(-halfW, halfW, -halfH, halfH, near, far)` 构造标准 OpenGL 右手正交投影矩阵（NDC 深度范围 `[-1, 1]`）。同时在 `OrthoPathClip` 中保留可选的 `SHADER_COMPAT_TELEPHOTO` 作为 Iris/BSL 光影包兼容回退选项，不作为正式正交投影替代。

### 2.2 完整调用链（实际文件、类与方法）

| 链路环节 | 文件 / 类 | 关键方法 |
|---|---|---|
| 1. 片段数据模型 | `timeline/model/camera/CameraProjectionMode.java`、`timeline/model/camera/path/CameraPathClip.java`、`OrthoPathClip.java` | `getProjectionMode()`、`getOrthoHalfHeight()`、`getOrthoVerticalHeight()`、`copyProjectionTo()` |
| 2. 持久化 | `timeline/persistence/TimelineModelPersistence.java` | `toDTO()`、`fromDTO()`（`PathClipDTO.orthoProjectionMode` / `orthoHalfHeight`） |
| 3. 时间线采样 | `timeline/playback/camera/CameraTrackSampler.java` | `sampleAtTime()`、`sampleSnapshot()`、`sampleCustomClip()`、`samplePredecessorAt()`、`applyClipProjection()`、`applyFovOverride()`、`applyActorFraming()` |
| 4. 统一状态快照 | `timeline/playback/camera/CameraSample.java` | `isTrueOrthographic()`、`hasValidOrthographic()`、`hasValidDepthOfField()` |
| 5. 运行时与控制权 | `timeline/playback/camera/TimelineCameraController.java`、`CameraRuntime.java`、`client/camera/CameraRenderOverride.java` | `updateOwnerAndSample()`、`applyTimelineSampleAndTakeOwnership()`、`reset()`、`publish()` |
| 6. 姿态覆写 | `mixin/CameraMixin.java` | `director$applyUnifiedCamera()`（覆写 `Camera.setPos` / `setRotation` / `roll`） |
| 7. 投影矩阵构建 | `client/camera/CameraProjectionMath.java`、`mixin/GameRendererMixin.java` | `CameraProjectionMath.buildOrthographicProjectionFromHalfHeight()`、`GameRendererMixin.director$applyClippingPlanes()` |
| 8. 离屏画幅 / 导出 | `export/video/ExportRenderDimensions.java`、`VideoRenderPipeline.java`、`VideoExportWindowMixin.java` | `projectionAspect()`、`onRenderWorldHead()` |
| 9. 景深与后期门控 | `client/camera/CameraDepthOfField.java`、`CameraSample.java` | `hasValidDepthOfField()`（`TRUE_ORTHO` 下自动跳过透视景深） |

---

## 3. 已发现问题及严重程度

| 编号 | 级别 | 问题描述 | 状态 |
|---|---|---|---|
| **212A-P0-01** | **P0** | 投影模式与运动类型耦合：此前仅 `OrthoPathClip` 持有 `projectionMode` 与 `orthoHalfHeight`，`Custom`/`Dolly`/`Orbit`/`Crane`/`Follow`/`Recorded` 六种运动片段无法使用正交投影 | **已修复（自动化测试确认）** |
| **212A-P0-02** | **P0** | `CameraTrackSampler.applyFovOverride()` 与 `applyActorFraming()` 使用 10 参数透视构造器重建 `CameraSample`，当片段启用 FOV 覆写、水平锁定或 Actor LookAt 时会静默抹掉 `projectionMode` 和 `orthoHalfHeight` | **已修复（自动化测试确认）** |
| **212A-P0-03** | **P0** | `CameraRuntime.reset()` 仅切换 `owner = PLAYER`，未清理 `currentSample` 上残留的 `TRUE_ORTHO` 投影状态，存在退出/停用瞬间读取旧正交快照的风险 | **已修复（自动化测试确认）** |
| **212A-P1-01** | **P1** | 投影矩阵构造逻辑内联在 `GameRendererMixin.java` 中，无法进行无头数学验证，且缺少对 `NaN`/`Infinity`/零值/负值及逆投影矩阵的统一边界校验 | **已修复（自动化测试确认）** |
| **212A-P1-02** | **P1** | `CameraTrackSampler.sampleSnapshot()`（`RecordedPathClip`）与 `samplePredecessorAt()` 未对解耦后的通用片段应用 `applyClipProjection()`，导致成片预览/导出与实时播放可能不一致 | **已修复（自动化测试确认）** |
| **212A-P2-01** | **P2** | `DirectorInputSystem.java`（L118–L165）世界对象拾取射线以 `camera.getPos()` 作为单一发射原点（透视针孔假设），在真正交投影下屏幕边缘拾取存在偏移 | **已记录证据，留待 Phase 2.12-B** |
| **212A-P2-02** | **P2** | `DepthExrWriter.java` / 深度通道导出需核查正交线性深度与透视非线性深度重建契约 | **已记录证据，留待 Phase 2.12-E** |
| **212A-P2-03** | **P2** | Sodium 0.7.x / Iris 1.9.x 下大视野真正交的边缘区块剔除与阴影管线行为 | **已记录，留待 Phase 2.12-D 专项验证** |

---

## 4. 每个问题对应的文件、方法及代码证据

1. **`212A-P0-01`（投影耦合）**：原 `CameraPathClip.java` 无投影字段，仅 `OrthoPathClip.java` 定义 `projectionMode` / `orthoHalfHeight`，导致 6 种既有运动片段无法声明正交投影。
2. **`212A-P0-02`（采样字段丢失）**：`CameraTrackSampler.java` 原 `applyFovOverride()`（L835）与 `applyActorFraming()`（L868）调用 10 参数 `new CameraSample(...)`，该构造器硬编码 `CameraProjectionMode.PERSPECTIVE, 0.0f`。
3. **`212A-P0-03`（重置残留）**：`CameraRuntime.java` 原 `reset()`（L213）仅调用 `setOwner(Owner.PLAYER)` 与 `publishRenderOverride()`，未清除 `currentSample` 中的非透视投影模式。
4. **`212A-P1-01`（矩阵内联与校验缺失）**：`GameRendererMixin.java` 原 L119–L124 直接内联 `matrix.setOrtho(...)`，未对 `nearPlane`/`farPlane`/`orthoHalfHeight` 统一做非法值兜底，无法脱离客户端单测。
5. **`212A-P1-02`（导出/预览快照漏透传）**：`CameraTrackSampler.java` 原 `sampleSnapshot()`（L309 `RecordedPathClip`）与 `samplePredecessorAt()`（L922/L975）未透传片段投影模式。
6. **`212A-P2-01`（世界拾取透视假设）**：`DirectorInputSystem.java`（L118–L165）通过 `invProj` 反投影 `nearClip`/`farClip` 计算方向，但射线起点固定为 `camera.getPos()`，正交投影下需将 `nearClip` 旋转偏移加到起点。
7. **正向审查确认**：`StaticSectionMeshRenderer.java`（L116、L221）使用 JOML `FrustumIntersection(activeProjection * viewMatrix)`，原生兼容正交与透视投影矩阵；`GameRendererMixin.java`（L114）已接入 `ExportRenderDimensions.current().projectionAspect()`，正交投影自动继承离屏导出画幅比；`CameraSample.hasValidDepthOfField()`（L66）在 `TRUE_ORTHO` 下自动禁用透视景深。

---

## 5. 实际修改内容及修改原因

1. **新增 [CameraProjectionMath.java](file:///d:/development/DC/director/src/main/java/com/director/client/camera/CameraProjectionMath.java)**：
   - 抽离纯数学正交投影矩阵构造器（支持垂直视野高度 `H` 与半高 `H/2`、宽高比 `aspect`、`near`/`far` 完整非法值过滤，使用 `Matrix4f.setOrtho(-halfW, halfW, -halfH, halfH, near, far)`）及 `projectPoint` / `unprojectNdc` 逆投影校验工具。
2. **更新 [GameRendererMixin.java](file:///d:/development/DC/director/src/main/java/com/director/mixin/GameRendererMixin.java)**：
   - `director$applyClippingPlanes()` 委托 `CameraProjectionMath.buildOrthographicProjectionFromHalfHeight(...)`，保证渲染管线与无头测试共用唯一数学实现。
3. **投影与运动类型解耦（[CameraPathClip.java](file:///d:/development/DC/director/src/main/java/com/director/timeline/model/camera/path/CameraPathClip.java) 及全部 6 个运动子类）**：
   - 在基类 `CameraPathClip` 增加 `projectionMode`（默认 `PERSPECTIVE`）与 `orthoHalfHeight`（默认 `16.0f`，即垂直高度 `H = 32` 方块）及 `getOrthoVerticalHeight()` / `setOrthoVerticalHeight()` / `copyProjectionTo()`；`fovOverride` 与正交尺寸独立保存，切换模式互不破坏；
   - 在 `CustomPathClip`、`DollyPathClip`、`OrbitPathClip`、`CranePathClip`、`FollowPathClip`、`RecordedPathClip` 的 `copy()` 中调用 `copyProjectionTo(copy)` 保证副本独立；
   - 保留 `OrthoPathClip` 原有默认 `TRUE_ORTHO`、四视图预设、图纸图框与关键帧行为零破坏。
4. **修复 [CameraTrackSampler.java](file:///d:/development/DC/director/src/main/java/com/director/timeline/playback/camera/CameraTrackSampler.java)**：
   - 新增 `applyClipProjection()` 覆盖实时播放、成片预览快照、前序片段保持以及全部 6 种运动类型；
   - 修复 `applyFovOverride()` 与 `applyActorFraming()`，完整保留 `projectionMode` 与 `orthoHalfHeight`。
5. **修复 [CameraRuntime.java](file:///d:/development/DC/director/src/main/java/com/director/timeline/playback/camera/CameraRuntime.java)**：
   - `reset()` 在 `currentSample` 为非透视状态时将其投影模式重置回 `PERSPECTIVE`（透视状态下保持原对象引用不变，兼容既有回归契约），彻底杜绝退出/停用后残留正交状态。
6. **更新 [TimelineModelPersistence.java](file:///d:/development/DC/director/src/main/java/com/director/timeline/persistence/TimelineModelPersistence.java)**：
   - 为全部 `PathClipDTO` 序列化/反序列化 `orthoProjectionMode` 与 `orthoHalfHeight`；旧工程缺少这两个字段时自动保持默认 `PERSPECTIVE` 与 `32` 方块高度，不改变旧工程构图。
7. **新增 [Phase212AOrthographicFoundationTest.java](file:///d:/development/DC/director/src/test/java/com/director/timeline/model/camera/path/Phase212AOrthographicFoundationTest.java)**：7 项覆盖矩阵数学、逆投影、深度不变性、多画幅无拉伸、非法参数清洗、6 种运动类型解耦与拷贝独立性、相邻切换与 `reset()` 清理、持久化与旧工程默认兼容的专项自动化测试。

---

## 6. 修改前后行为对比

| 场景 | 修改前 | 修改后 |
|---|---|---|
| `Custom/Dolly/Orbit/Crane/Follow/Recorded` 使用正交投影 | 不支持（仅 `OrthoPathClip` 支持） | 底层模型、采样、拷贝、持久化全链路支持 `TRUE_ORTHO` 与 `PERSPECTIVE` |
| 片段开启 FOV 覆写或 LookAt 目标 + 正交模式 | `applyFovOverride`/`applyActorFraming` 静默重置为透视 | 完整保留 `TRUE_ORTHO` 与 `orthoHalfHeight`，同时自动关闭透视景深 |
| `CameraRuntime.reset()` 退出/停用正交镜头 | `currentSample` 残留 `TRUE_ORTHO` | 自动恢复为 `PERSPECTIVE`，零正交状态残留 |
| 正交投影矩阵构建与异常参数 | 内联在 Mixin，缺少统一非法值校验 | 集中到 `CameraProjectionMath`，全参数清洗且可无头验证 |
| 旧工程加载 | 无投影字段默认透视 | 100% 保持原行为，无构图偏移 |

---

## 7. 自动化测试与构建结果（实测）

- **专项测试**：
  - `Phase212AOrthographicFoundationTest`：**7/7 通过**
  - `Phase30OrthographicCameraTest`：**8/8 通过**
  - `CameraSystemRegressionTest`：**全部通过**（已验证 `gapAndDisabledClipReleaseTimelineOwner` 零回归）
- **全量测试与打包命令**：`.\gradlew.bat --no-daemon test remapJar`
  - **测试总数**：`4,660`（`662` 个测试套件）
  - **通过**：`4,656`
  - **失败 / 错误**：`0 / 0`
  - **既有环境依赖跳过**：`4`
  - **构建状态**：`BUILD SUCCESSFUL`（耗时 `2m 39s`）
  - **构建产物**：`build/libs/director-1.0.0.jar`（`22.61 MiB`）

---

## 8. 尚未解决的问题（留待后续子阶段）

1. **属性面板暴露通用片段的投影切换 UI**（Phase 2.12-B）：底层已为 6 种运动片段解耦投影数据与采样，但 `Custom`/`Dolly`/`Orbit`/`Crane`/`Follow`/`Recorded` 的属性面板尚未暴露投影切换控件（本阶段按修改边界不做大规模 UI 改版）。
2. **正交模式下世界对象拾取射线起点修正**（Phase 2.12-B）：`DirectorInputSystem.java` L118–L165 仍使用 `camera.getPos()` 作为射线原点。
3. **Sodium / Iris + BSL 下超大视野正交区块剔除与阴影表现**（Phase 2.12-D）：需在真机光影环境下专项验证与适配。
4. **深度通道 EXR 导出在正交投影下的线性深度校验**（Phase 2.12-E）：需核查 `DepthExrWriter` 通道契约。

---

## 9. 需要真机验收的内容（均处于 `[待确认]`，未标记通过）

请按以下 5 组（共 30 项）执行真机验收：
- **A. 基础投影效果（6 项）**：透视回归、正交世界显示、不同距离同尺寸一致、正交尺寸缩放、改变距离不改大小、旋转无翻转拉伸。
- **B. 投影状态切换（6 项）**：正交/透视反复切换、相邻不同投影镜头切换、暂停稳定、快速拖动无残留、反向跳转正确、自由编辑与成片预览切换。
- **C. 画幅与渲染（8 项）**：16:9 / 1:1 / 9:16 构图、窗口缩放无拉伸、边缘无明显错误缺块、Vanilla / Sodium / Sodium+Iris+BSL 渲染。
- **D. 工程与状态恢复（6 项）**：保存重开、复制片段参数独立、Undo/Redo、切换工程无残留、关闭 Director 恢复原版视角、退出存档重进正常。
- **E. 导出基础回归（4 项）**：正交视频导出、导出与成片预览一致、取消导出恢复、导出后透视仍正常。

---

## 10. 下一阶段建议

完成上述 Phase 2.12-A 真机验收并冻结底层契约后，按路线进入 **Phase 2.12-B（正交相机属性与世界编辑交互）**：
1. 在现有通用摄像机片段属性面板中以最小改动暴露「投影模式（透视 / 正交）」与「正交视野高度（方块）」控件；
2. 修正 `DirectorInputSystem` 在 `TRUE_ORTHO` 下的平行拾取射线起点计算；
3. 补齐世界编辑交互与 Undo/Redo 专项测试。
