# Director Mod — Phase 2.12-B 正交相机属性与世界编辑交互专项审查与修改报告

> **前置阶段状态**：Phase 2.12-A（30/30 真机验收全部通过）已正式标记为 `PASS / FROZEN`，底层投影架构保持冻结未动。
> **本阶段状态**：代码审查、针对性修改与自动化测试已完成；**真机验收尚未执行（PENDING）**。
> **并行工作区保护声明**：本轮全量构建与测试运行于包含 5 个并行群演/资产发布未提交文件的工作区中；本轮提交严格仅暂存 Phase 2.12-B 改动文件，未修改、回退或提交任何并行开发文件。

---

## 1. 审查基准 Commit

- **审查基准 HEAD**：`fe1bd042`（包含 Phase 2.12-A 底层交付 `6292c665` 及后续画幅联动/紧凑图框/轻量水体填充）
- **日期**：2026-12-31

---

## 2. 实际审查文件及方法

| 模块 | 审查文件 | 审查方法 |
|---|---|---|
| 摄像机属性面板与快照 | `ui/properties/adapters/CameraInspectorSupport.java`、`Custom/Dolly/Orbit/Crane/Follow/RecordedPathClipPropertyAdapter.java` | `renderPathClipFovCard()`、`PathClipSnapshot`、`isEditingDisabled()` |
| 视角预设 | `timeline/model/camera/path/OrthoViewPreset.java` | 枚举预设与 Minecraft 欧拉角约定 |
| 世界空间辅助 | `client/renderer/CameraPathRenderer.java` | `computeFrustumCorners()`、`renderCameraFrustum()`、`renderCurrentSample()`、`renderSelectedPathClipFrustum()` |
| 世界拾取与投影 | `client/input/DirectorInputSystem.java`、`client/camera/CameraProjectionMath.java` | `getBlockHitResultFromImGui()`、`computeImGuiRay()`、`projectWorldToFramebuffer()` |
| 国际化 | `assets/director/lang/en_us.json`、`zh_cn.json` | 键名完整性与中英文对称性 |

---

## 3. 已有功能及其实现情况

- **Phase 2.12-A 底层解耦**：`CameraPathClip` 基类已支持 `projectionMode`、`orthoHalfHeight` / `orthoVerticalHeight`，且 `CameraTrackSampler`、`TimelineModelPersistence`、`CameraProjectionMath` 与 `GameRendererMixin` 已打通全链路。
- **`OrthoPathClipPropertyAdapter`**：已具备独立建筑图纸预设、关键帧、图框预览与水体填充。
- **`DirectorInputSystem.projectWorldToFramebuffer()`**：已直接读取 `gr.getBasicProjectionMatrix(fov)`，天然兼容真正交世界坐标到屏幕坐标投影。
- **`CameraPathRenderer`**：导出期间已自动跳过所有辅助线渲染，且已有未激活轨道独立缓存机制。

---

## 4. 发现的问题及代码证据

1. **通用摄像机属性面板未暴露投影切换与正交参数（P0）**：`CameraInspectorSupport.renderPathClipFovCard()` 此前仅渲染 FOV 覆写，6 种运动片段（`Custom`/`Dolly`/`Orbit`/`Crane`/`Follow`/`Recorded`）在 UI 层无法切换透视/正交，且 `PathClipSnapshot` 未记录 `projectionMode`、`orthoHalfHeight` 与 `CustomPathClip` 关键帧朝向。
2. **缺少 45° 俯视及通用片段的仅朝向预设（P1）**：`OrthoViewPreset` 缺少 `TOP_45 (Yaw 45°, Pitch 45°)`；通用片段缺少不修改位置/尺寸/路径的紧凑视角预设入口，也缺少动态朝向模式禁用提示。
3. **正交相机世界空间辅助仍绘制透视锥形（P0）**：`CameraPathRenderer.java` L770、L825、L845 无条件调用 `renderCameraFrustum(...)` 绘制单点发散的透视椎体，未区分正交矩形空间体。
4. **正交模式下世界拾取射线使用透视单一原点且未拦截黑边区域（P0）**：`DirectorInputSystem.java` L118–L165 与 `computeImGuiRay()` 固定以 `camera.getPos()` 作为射线起点，在真正交下点击屏幕边缘产生偏移；且 FIT Letterbox 黑边外点击未被拦截。
5. **缺少通用自动构图（适配对象）算法（P1）**：缺少支持任意 `yaw`/`pitch`/`roll`、多画幅比例、多对象包围盒合并与每侧 `5%` 边距的一次性自动构图计算器。

---

## 5. 实际修改内容

1. **统一投影与镜头属性卡片（[CameraInspectorSupport.java](file:///d:/development/DC/director/src/main/java/com/director/ui/properties/adapters/CameraInspectorSupport.java)）**：
   - 在 `renderPathClipFovCard()` 中为全部 6 种运动片段统一增加「投影类型（透视 / 正交）」切换，透视仅显 FOV、正交仅显垂直视野高度 `H (blocks)` 与当前画幅对应的世界范围（`W × H blocks`），切换模式保留各自参数；
   - 新增紧凑 7 视角预设（标准等轴测 / 45° 俯视 / 正俯视 / 正面 / 背面 / 左侧 / 右侧），仅修改朝向数据，动态朝向/路径跟随模式自动禁用并提示；
   - 新增「适配选中对象」一次性自动构图入口；
   - `PathClipSnapshot` 补充 `projectionMode`、`orthoHalfHeight` 及 `CustomPathClip` 关键帧朝向快照，确保单次操作单次 Undo/Redo。
2. **补充 45° 俯视预设（[OrthoViewPreset.java](file:///d:/development/DC/director/src/main/java/com/director/timeline/model/camera/path/OrthoViewPreset.java)）**：新增 `TOP_45(45.0f, 45.0f, "top_45")`。
3. **正交矩形世界空间辅助（[CameraPathRenderer.java](file:///d:/development/DC/director/src/main/java/com/director/client/renderer/CameraPathRenderer.java)）**：
   - 新增纯数学 `computeOrthoHelperCorners(...)` 与 `renderOrthoCameraHelper(...)`，在 `sample.hasValidOrthographic()` 或 `selected.isOrthographicProjection()` 时绘制近框 + 远框 + 4 条平行棱线 + 顶部朝向角标 + 中心投影方向轴；显示深度解耦为 `clamp(halfH * 1.8, 6, 40)`，避免超长辅助线，导出期间自动隐藏。
4. **正交平行拾取射线与黑边拦截（[CameraProjectionMath.java](file:///d:/development/DC/director/src/main/java/com/director/client/camera/CameraProjectionMath.java)、[DirectorInputSystem.java](file:///d:/development/DC/director/src/main/java/com/director/client/input/DirectorInputSystem.java)）**：
   - 抽离无头可测的 `CameraProjectionMath.computePickRay(...)`（透视共享相机原点；真正交按近平面反投影偏移作为起点并沿平行方向发射）与 `isInsideActiveViewport(...)`；
   - `DirectorInputSystem` 在时间线预览且启用 FIT Letterbox 黑边遮罩时自动拦截画幅外点击；自由编辑透视模式行为零改动。
5. **纯数学自动构图器（[OrthoAutoFraming.java](file:///d:/development/DC/director/src/main/java/com/director/client/camera/OrthoAutoFraming.java)）**：实现 `mergeBounds(...)` 与 `computeFit(...)`，完整支持旋转与 Roll、多画幅、每侧默认 `5%` 边距及非法/退化包围盒安全返回 `Optional.empty()`。
6. **中英文国际化**：[en_us.json](file:///d:/development/DC/director/src/main/resources/assets/director/lang/en_us.json) 与 [zh_cn.json](file:///d:/development/DC/director/src/main/resources/assets/director/lang/zh_cn.json) 新增 14 对对称词条。

---

## 6. 自动构图算法及适用范围

- **算法流程**（`OrthoAutoFraming.computeFit`）：
  1. 校验目标包围盒（过滤 `null`、`NaN`/`Infinity` 与零尺寸退化盒）；
  2. 按 Minecraft 相机约定构建含 `yaw`/`pitch`/`roll` 的正交观察基 `(right, up, forward)`；
  3. 将包围盒 8 个顶点投影至 `(right, up, forward)`，计算投影宽高 `projW`、`projH` 与中心 `targetCenter`；
  4. 按 `H = max(projH, projW / aspect) * (1 + 2 * margin)`（默认 `margin = 0.05`）计算并清洗垂直视野高度。
- **适用范围**：当前直接复用选中容器与世界选区集合的既有包围盒（禁止扫描全场景方块）；应用于 `OrbitPathClip` 时同时更新 `center` 与 `lookAt`，应用于其他动态片段时仅更新 `orthoVerticalHeight` 而不覆盖既有路径/动画。

---

## 7. 编辑安全检查结果

- 所有属性面板编辑均通过 `CameraInspectorSupport.isEditingDisabled(ownerTrack)` 统一受控（轨道锁定、播放中、拖动 Scrubbing、视频导出中全部禁用）；
- 视角预设在动态朝向（`hasLookAtTarget()`、`ALONG_PATH`、`LOOK_AT_ACTOR`、`Orbit`/`Follow`/`Recorded`）下明确禁用并显示提示，不会出现静默覆盖；
- 空/非法包围盒时「适配对象」按钮禁用且不写入 Undo 历史；有效修改均作为单次 `PathClipSnapshot` Undo 事务提交。

---

## 8. 自动化测试及构建结果（实测）

- **新增专项测试**：[Phase212BOrthoInteractionAndFramingTest.java](file:///d:/development/DC/director/src/test/java/com/director/ui/properties/adapters/Phase212BOrthoInteractionAndFramingTest.java)（**5/5 通过**）
- **全量回归与打包命令**：`.\gradlew.bat --no-daemon test remapJar`
  - **测试总数**：`4,665`（`663` 个测试套件）
  - **通过**：`4,661`
  - **失败 / 错误**：`0 / 0`
  - **既有环境依赖跳过**：`4`
  - **构建状态**：`BUILD SUCCESSFUL`（耗时 `2m 19s`）
  - **构建产物**：`build/libs/director-1.0.0.jar`（`22.64 MiB`）

---

## 9. 待真机验收项目（均处于 `[待确认]`，未标记通过）

请按 Phase 2.12-B 真机验收清单 A–F 组执行验收：
- **A. 属性面板（7 项）**
- **B. 视角预设（7 项）**
- **C. 世界空间辅助（6 项）**
- **D. 世界编辑与拾取（6 项）**
- **E. 自动构图（8 项）**
- **F. 编辑安全与回归（6 项）**

---

## 10. 尚未解决的问题

1. **体素图形 / 演员 / 演员组包围盒在「适配对象」中的多源聚合**：当前 `resolveAutoFramingTargetBounds()` 已接入选中容器与世界选区集合，后续可在真机反馈后按需补齐选中体素图形与演员/演员组的实时包围盒快捷聚合（不扫描全场景）。
2. **正交视野尺寸关键帧曲线与不同运动类型组合优化**：按路线留待 **Phase 2.12-C** 专项推进。
