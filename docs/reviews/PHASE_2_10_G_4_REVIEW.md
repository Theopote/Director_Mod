# Phase 2.10-G.4 — 摄像机光学效果综合审查与最终收尾报告

> **阶段定位**：摄像机光学效果综合审查、编辑一致性核实与最终收尾（不重构已通过 40/40 真机验收的 G.3.1 Iris 景深渲染管线，不新增后处理特效或摄影学参数）
> **前置冻结基线**：Phase 2.10-G.3.1（真机验收 40/40 全部通过，已冻结）、commit `2ab172156355864e9a8b5ced90230da6e99f842a`（景深启用/关闭平滑光学插值）

---

## 1. 审查基准 Commit SHA

- **审查参考基线（光学模块最新提交）**：`2ab172156355864e9a8b5ced90230da6e99f842a`（`fix(camera): smoothly fade DoF optical strength across disabled-to-enabled keyframe transitions`）
- **开发前仓库实际 HEAD**：`40a3f7455ebc91e8ec53c6310d34fec6bf84f99d`（包含 `2ab17215` 及并行推进的演员动画资产提交；本轮严格保持原有全部提交，不回退、不改动无关模块）

---

## 2. 审查涉及的文件

- `src/main/java/com/director/timeline/playback/camera/TimelineCameraPathManager.java`
- `src/main/java/com/director/timeline/playback/camera/CameraRuntime.java`
- `src/main/java/com/director/timeline/playback/camera/CameraSample.java`
- `src/main/java/com/director/timeline/model/camera/CameraKeyframe.java`
- `src/main/java/com/director/timeline/playback/camera/TimelineCameraController.java`
- `src/main/java/com/director/timeline/playback/camera/FollowCameraBaker.java`
- `src/main/java/com/director/timeline/playback/camera/ProceduralToCustomCameraConverter.java`
- `src/main/java/com/director/ui/camera/path/CameraPathEditController.java`
- `src/main/java/com/director/client/camera/CameraDepthOfField.java`
- `src/main/java/com/director/client/camera/CameraDepthOfFieldLifecycle.java`
- `src/main/java/com/director/client/camera/IrisDepthOfFieldCompat.java`
- `src/main/resources/assets/director/shaders/core/camera_dof.fsh`
- `src/main/java/com/director/ui/properties/adapters/CameraKeyframePropertyAdapter.java`
- `src/main/java/com/director/ui/properties/adapters/CameraInspectorSupport.java`
- `src/main/java/com/director/export/video/OffscreenVideoRenderer.java`
- `src/main/java/com/director/export/video/VideoRenderPipeline.java`
- `src/test/java/com/director/client/camera/Phase210F3DepthOfFieldTest.java`
- `src/test/java/com/director/client/camera/Phase210G31IrisDepthOfFieldCompatTest.java`

---

## 3. 已确认正确的实现

### G.4-A 景深插值与运行时安全
1. **统一插值入口**：`TimelineCameraPathManager` 的 Linear、Catmull-Rom、Bezier 三条路径以及 `CameraRuntime.blend(...)` 均统一调用 `TimelineCameraPathManager.interpolateDof(...)`，四态语义一致：
   - `OFF → OFF`：`depthOfFieldEnabled = false`，不触发 GPU 景深 Pass。
   - `OFF → ON` / `ON → OFF`：锁定启用端焦距（避免关闭端未编辑默认值拉偏焦点），通过 Hermite `smoothstep` 将等效模糊强度（`1 / aperture`）平滑渐入/渐出。
   - `ON → ON`：保持既有对数焦距（rack-focus）与几何 f-stop 光圈插值。
2. **光圈数值上限与 Shader 安全性**：
   - `CameraSample.hasValidDepthOfField()` 仅校验 `Float.isFinite(aperture) && aperture > 0f`，无隐式上限截断，不破坏渐入/渐出末端曲线。
   - `CameraDepthOfField.render()` 将 `sample.aperture()` 原样写入 16 字节 `Lens` UBO；在 `camera_dof.fsh` 中，当 `smooth = 1e-4f` 时 `effectiveAperture = targetAperture / 1e-4f`（约 `14,000 ~ 220,000`），对应 `radius = min(defocus * 12.0 / Aperture, 16.0) <= 0.00086 << 0.05`，安全命中早退并返回原色，实现与 `dofEnabled = false` 的连续衔接。
   - 渐变到达关闭端点（`smooth <= 1e-4f` 或 `1 - smooth <= 1e-4f`）时返回 `enabled = false`，`CameraDepthOfFieldLifecycle` 立即跳过 GPU Pass，并在 3 秒空闲宽限期后释放 `colorCopy` / `lensBuffer`。
3. **正常播放/拖动/保存的数据隔离**：
   - 播放、拖动与导出仅产生只读 `CameraSample`，不修改任何 `CameraKeyframe`，不触发 Undo 记录，不递增 `TimelineModel.getEditRevision()`（不产生未保存标记）。
   - `TimelineModelPersistence` 仅序列化 `CameraKeyframe` 原始字段，关闭景深不会覆盖用户保存的 `focusDistance` 与 `aperture`。

### G.4-B 摄像机光学效果组合
- 景深、FOV、近远裁剪面、Roll 与镜头震动（`ActorCameraShakeSampler`、`WholeContainerCameraShake`）在 `CameraSample` 层面解耦传递，震动与景深采样均不依赖历史播放顺序，同时间点重复及反向采样结果严格一致，片段切点不继承前一片段不应保留的光学状态。

### G.4-C 编辑体验与准星对焦
- `CameraKeyframePropertyAdapter` 保持紧凑布局，明确区分用户关闭景深、Vanilla/Sodium 原生景深、Iris 兼容景深（`INFO` 提示建议关闭光影包自带景深）以及 Iris 安全回退（`WARNING` 展示本地化回退原因）。
- `CameraInspectorSupport.pickFocusDistanceFromCrosshair(...)` 沿当前激活摄像机中心射线先做方块命中再以方块命中距离为上限做实体/演员射线检测（天然保证方块遮挡优先级），命中天空返回 `Float.NaN` 不覆写参数；Roll 绕前向轴旋转不改变中心射线方向，镜头震动已反映于当前渲染相机姿态；属于显式按钮触发的单次编辑操作。

### G.4-D 预览与导出一致性
- `GameRendererMixin.director$applyDepthOfField` 位于 `WorldRenderer.render(...)` 之后、`VideoRenderPipeline.onRenderWorldTail()` 之前，确保 1080p/4K 导出与实时预览共享同一渲染顺序、不模糊 HUD/ImGui/Gizmo、`OffscreenVideoRenderer` 已规避 Iris `iris$depthBufferVersion` 碰撞、释放操作具备幂等性与 `lifecycleEpoch` 防异步竞态保护。

---

## 4. 实际发现的问题与潜在风险区分

| 编号 | 级别 | 类别 | 对应代码位置 | 详情与结论 |
|---|---|---|---|---|
| **G4-P1-01** | **P1（已确认缺陷，已修复）** | 数据隔离 | `CameraPathEditController.java:1089-1091`、`TimelineCameraController.java:1197-1199`、`FollowCameraBaker.java:56-58`、`ProceduralToCustomCameraConverter.java:289-291` | 上述 4 处“从运行时 `CameraSample` 生成持久化 `CameraKeyframe`”的入口直接调用 `keyframe.setAperture(sample.aperture())`。若用户在 `OFF → ON` 或 `ON → OFF` 渐变段内插帧、捕捉视角或烘焙曲线，运行时临时放大光圈（如 `386.0` 或 `14000.0`）会被 `CameraKeyframe.setAperture` 截断为 `64.0` 并写入关键帧及工程文件，超出属性面板 `[1.4, 22.0]` 范围，且在视觉上已完全锐利的尾段（`aperture >= 240.0`）误写入 `depthOfFieldEnabled = true`。 |
| **G4-P2-01** | **P2（测试覆盖缺口，已补齐）** | 测试覆盖 | `Phase210F3DepthOfFieldTest.java` | 既有单测未对 **Bezier** 路径的 `OFF → ON → OFF` 独立参数化验证，且缺少极短关键帧间隔（如 `2ms`）、`OFF → OFF` 生命周期跳过、临时光圈写入隔离与 `NaN/Infinity/0` 非法参数回归测试。 |
| **G4-P3-01** | **P3（潜在微优化，按规则保留）** | 性能微优化 | `TimelineCameraPathManager.java:784` (`DOF_FADE_EPSILON = 1e-4f`) | 在 `OFF → ON` 极早期（例如 `u ≈ 0.01`，`aperture > 240`）Shader 内所有像素均命中 `radius < 0.05` 早退，但仍执行一次全屏 `colorCopy` + Shader 分发。鉴于该区间极短且可保证零跳变过渡，遵循 G.4 “不为了产生提交而修改正常工作代码”原则，保持现状。 |

---

## 5. 修改内容及修改理由

1. **`src/main/java/com/director/timeline/model/camera/CameraKeyframe.java`**
   - 新增 `copyOpticalFrom(CameraSample sample)`：在将运行时 `CameraSample` 持久化为 `CameraKeyframe` 时，若 `aperture >= 240.0f`（在 `camera_dof.fsh` 中对远景 `defocus <= 1` 恒有 `radius <= 0.05`，视觉完全锐利）或 `!depthOfFieldEnabled` / 非有限值，记为 `depthOfFieldEnabled = false`；否则将持久化光圈规范至作者可控的 UI f-stop 区间 `[1.4, 22.0]`，彻底阻断运行时临时渐变光圈泄露到关键帧和工程文件。
2. **`CameraPathEditController.java`、`TimelineCameraController.java`、`FollowCameraBaker.java`、`ProceduralToCustomCameraConverter.java`**
   - 统一改用 `keyframe.copyOpticalFrom(sample)`，修复 G4-P1-01。
3. **`src/test/java/com/director/client/camera/Phase210G4CameraOpticsClosureTest.java`**（新增）
   - 完整覆盖 G.4-E 全部 12 项场景：Linear / Catmull-Rom / Bezier 参数化 `OFF → ON → OFF` 渐入渐出、极短间隔（`2ms`）、精确关键帧边界、同时间点重复采样、正反向采样一致性、多片段切点不串态、采样不触发脏标记 + `copyOpticalFrom` 数据隔离、非法参数安全处理以及关闭态 GPU 生命周期跳过与释放。

---

## 6. 未修改内容及保留理由

- **已冻结的 G.3 / G.3.1 景深渲染管线**（`CameraDepthOfField.java`、`CameraDepthOfFieldLifecycle.java`、`IrisDepthOfFieldCompat.java`、`camera_dof.fsh`、`GameRendererMixin.java`、`OffscreenVideoRenderer.java`、`VideoRenderPipeline.java`）：审查确认实现正确且已通过 40/40 真机验收，严格保持零改动。
- **`TimelineCameraPathManager.interpolateDof(...)` 与 `CameraRuntime.blend(...)`**：四态逻辑、数学稳定性与无上限临时光圈传参均核实正确，保持不变。
- **`CameraKeyframePropertyAdapter.java` 与 `CameraInspectorSupport.java`**：布局紧凑、中英文文案完整、准星对焦逻辑正确，无需改动。

---

## 7. 自动化测试与构建结果

执行命令：`.\gradlew.bat --no-daemon test remapJar`

- **构建结果**：`BUILD SUCCESSFUL in 2m 45s`
- **全量自动化测试**（解析 `build/test-results/test/TEST-*.xml`）：
  - 测试套件总数：**642**
  - 测试用例总数：**4,473**
  - 通过：**4,469**
  - 失败：**0**
  - 错误：**0**
  - 跳过：**4**（均为既有环境依赖跳过，无新增跳过）
- **新增 G.4 专项测试**：`Phase210G4CameraOpticsClosureTest` **9 / 9 通过**（含 3 组路径参数化用例，覆盖 G.4-E 全部 12 项场景）
- **构建产物**：`build/libs/director-1.0.0.jar`（`23,258,026 bytes` / **22.18 MiB**）

> 注：无头自动化测试无法验证真实 GPU 渲染画面、光影视觉连续性及实际视频导出画质；下列真机验收清单需在真实客户端中实测确认。

---

## 8. 需要真机验证的项目（Phase 2.10-G.4 真机验收清单）

### A. 景深渐入渐出
- [未验收/待确认] 关闭到开启自然过渡
- [未验收/待确认] 开启到关闭自然过渡
- [未验收/待确认] 连续开启关键帧焦点转移正常
- [未验收/待确认] Linear、Catmull-Rom、Bezier 路径表现正常
- [未验收/待确认] 极短关键帧间隔无异常闪烁
- [未验收/待确认] 反向拖动后景深强度正确

### B. 摄像机组合效果
- [未验收/待确认] FOV 与景深同时动画正常
- [未验收/待确认] 镜头震动与景深组合正常
- [未验收/待确认] Roll 与景深组合正常
- [未验收/待确认] 多个摄像机片段切换正常
- [未验收/待确认] 自由编辑与成片预览切换正常

### C. 编辑及数据安全
- [未验收/待确认] 准星对焦方块及实体正常
- [未验收/待确认] 暂停修改光学参数立即生效
- [未验收/待确认] 播放及拖动不产生未保存标记
- [未验收/待确认] Undo/Redo 正常
- [未验收/待确认] 保存重开后原始关键帧参数正确

### D. 光影与导出回归
- [未验收/待确认] Vanilla 景深渐变正常
- [未验收/待确认] Sodium + Iris + BSL 景深渐变正常
- [未验收/待确认] 1080p 导出正常
- [未验收/待确认] 4K 导出正常
- [未验收/待确认] 取消导出后预览正常
- [未验收/待确认] 连续开关 Director 无异常

---

## 9. 是否建议冻结摄像机光学效果模块

- **结论**：**建议在完成上述 22 项 G.4 真机验收通过后，正式冻结摄像机光学效果模块**。
- **依据**：代码审查仅发现 1 项数据隔离边界问题（G4-P1-01，已以最小范围修复），全部 12 项 G.4-E 测试及 4,469 项全量回归测试均已通过，核心渲染管线与 Iris 兼容层保持零侵入冻结状态。待真机验收确认后，即可结束摄像机光学效果专项并转入跨模块综合创作与稳定性审查。
