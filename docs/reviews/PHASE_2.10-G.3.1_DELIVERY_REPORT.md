# Phase 2.10-G.3.1 — Iris 光影景深兼容专项交付报告

> **阶段状态**：开发与全量自动化测试完成，待代码审查与真机 GPU 验收（不得在缺少真机验证前宣称 Iris + BSL 景深正式通过验收）
> **前置冻结基线**：Phase 2.10-G.1（PASS / SOFT FROZEN）、Phase 2.10-G.2（PASS / SOFT FROZEN）、Phase 2.10-G.3（PASS / SOFT FROZEN，真机 38/38 通过）

---

## 1. 开发前实际 HEAD

- **分支**：`main`（同步于 `origin/main`）
- **开发前基线 Commit**：`3adb8e828a270f51980cf0ece610edbcfb7e499a`
  - 包含 `4280a398`（G.3 景深优化与资源生命周期）、`fe4e3b4d`（演员片段左边缘缩放修复）、`3adb8e82`（景深准星对焦方块与实体射线修复）及此前全部已验收提交，未执行任何回退。

---

## 2. Minecraft、Sodium、Iris 实际版本

基于仓库 `gradle.properties` 及 `run/mods/` 实际安装产物核实：

| 组件 | 实际版本 | 来源 |
|---|---|---|
| Minecraft | `1.21.10` (`yarn_mappings=1.21.10+build.3`) | `gradle.properties` |
| Fabric Loader | `0.18.4` | `gradle.properties` |
| Fabric API | `0.138.4+1.21.10` | `gradle.properties` |
| Sodium | `0.7.3+mc1.21.10` | `run/mods/sodium-fabric-0.7.3+mc1.21.10.jar` |
| Iris | `1.9.7+mc1.21.10` | `run/mods/iris-fabric-1.9.7+mc1.21.10.jar` |
| Director Mod | `1.0.0` | `gradle.properties` |

---

## 3. Iris 源码 / 字节码审查结果（G31-A）

使用 `javap -c -p` 对 `run/mods/iris-fabric-1.9.7+mc1.21.10.jar` 的核心类进行了逐项核实：

1. **世界几何渲染结束位置**：`MixinLevelRenderer.iris$endLevelRender` 注入于 `WorldRenderer.render(...)` 尾部，渲染半透明手部后调用 `WorldRenderingPipeline.finalizeLevelRendering()`。
2. **Iris deferred / composite / final pass 执行顺序**：
   - `IrisRenderingPipeline.beginLevelRendering()` 将 `isRenderingWorld = true`，调用 `renderTargets.resizeIfNeeded(...)`。
   - 世界不透明/半透明几何与实体渲染写入 Iris G-Buffer 颜色目标，同时直接写入主场景深度缓冲。
   - `IrisRenderingPipeline.finalizeLevelRendering()` 依次执行：
     1. `this.isRenderingWorld = false`（此时 `shouldOverrideShaders()` 立即返回 `false`）
     2. `removePhaseIfNeeded()`
     3. `compositeRenderer.renderAll()`
     4. `finalPassRenderer.renderFinalPass()`
3. **最终颜色输出目标**：`FinalPassRenderer.renderFinalPass()` 读取当前 `MinecraftClient.getInstance().getFramebuffer()`，检测其 `iris$getColorBufferVersion()` 及 `getColorAttachment().iris$getGlId()`，并将 `final` pass 直接渲染到 `framebuffer.getColorAttachmentView()`（无 `finalPass` 时则通过 `copyTexSubImage2D` 从 `baseline` 复制到 `framebuffer.getColorAttachment()`）。
4. **可用深度纹理及其语义**：
   - `IrisRenderingPipeline.beginLevelRendering()` 将 `MinecraftClient.getInstance().getFramebuffer().getDepthAttachment()` 传入 `RenderTargets.resizeIfNeeded(...)`，`RenderTargets` 将该 `GpuTexture` 直接挂载至所有带深度的 G-Buffer `GlFramebuffer`，因此 `framebuffer.getDepthAttachment()` 即为当帧、同相机、同分辨率的主场景硬件深度（`depthtex0`）。
   - `RenderTargets` 同时维护 `noTranslucents`（`depthtex1`）与 `noHand`（`depthtex2`）副本。
5. **深度纹理生命周期**：`FinalPassRenderer.renderFinalPass()` 与 `MixinLevelRenderer.iris$endLevelRender` 均不清空也不销毁 `framebuffer.getDepthAttachment()`；`GameRenderer.renderHand(...)` 在 `WorldRenderer.render(...)` 返回后才执行，因此在 `GameRendererMixin.director$applyDepthOfField` 处深度缓冲完好无损。
6. **天空、透明方块、水面、实体深度行为**：
   - 不透明地形、演员实体、虚拟容器方块均写入硬件深度缓冲；天空位于远平面深度（`1.0`）。
   - 水面、玻璃等半透明物体遵循 Iris 光影包对 `depthtex0` 的写入语义；若部分光影包/透明材质不写入深度或使用屏幕空间反射，将受光影包自身深度写入限制（已在第 12 节如实记录）。
7. **摄像机投影矩阵**：Iris 1.9.7 未覆写 `GameRenderer.getBasicProjectionMatrix`，Director 的 `GameRendererMixin.director$applyClippingPlanes` 注入的 `NearPlane` / `FarPlane` 对主场景深度仍然有效。
8. **TAA Jitter**：BSL 等光影包的 TAA 抖动在其自身 GLSL 着色器内处理；主场景硬件深度采用标准 OpenGL `[0, 1]` 透视深度编码，与 `camera_dof.fsh` 的线性化公式一致。
9. **视频导出离屏目标绑定与恢复**：
   - `OffscreenVideoRenderer.render(...)` 在 `worldRender.run()` 前将 `MinecraftClient.framebuffer` 替换为导出目标 `target`，结束后在 `RenderStateScope` 中恢复窗口目标。
   - **关键字节码发现**：`RenderTargets.resizeIfNeeded(...)` 仅在 `depthBufferVersion != cachedDepthBufferVersion` 或尺寸变化时重新绑定 `ownedFramebuffers` 的深度附件。若窗口与导出目标尺寸相同且碰巧拥有相同的 `iris$depthBufferVersion`（例如均经历过 1 次 `resize`），Iris 不会切换深度目标，导致颜色写入导出目标而深度留在窗口目标。
   - **已解决**：在 `OffscreenVideoRenderer.render(...)` 中通过 `IrisDepthOfFieldCompat.hasSameIrisDepthVersion(window, target)` 检测版本碰撞，仅在碰撞时对 `target` 执行一次 `resize(width, height)` 以递增其版本号，并在 `IrisDepthOfFieldCompat.validate(...)` 中二次校验深度目标归属。
10. **GUI 与 Director 编辑辅助渲染顺序**：`GameRendererMixin.director$applyDepthOfField` 位于 `WorldRenderer.render(...)` 返回后、`VideoRenderPipeline.onRenderWorldTail()` 与 `MixinGameRenderer.iris$runColorSpace` 之前，更远早于 HUD / ImGui / Director 界面绘制，确保编辑界面与 Gizmo 不被景深模糊，且导出抓帧必然获取景深处理后的结果。

---

## 4. 最终选定的渲染注入位置及依据（G31-B）

- **选定方案**：**路径 A** —— 在 `GameRendererMixin.director$applyDepthOfField`（`WorldRenderer.render(...)` 返回之后、`renderWorld` 尾部抓帧之前）复用 Director 现有全分辨率 12-tap `camera_dof` 管线。
- **选择依据**：
  - `IrisRenderingPipeline.finalizeLevelRendering()` 已在 `WorldRenderer.render(...)` 结束前完成 `composite` 与 `final` pass，并将 `isRenderingWorld` 置为 `false`（`shouldOverrideShaders() == false`），Blaze3D 可直接以原生管线执行 `director:pipeline/camera_dof`，无需第二次世界渲染，也不破坏 Iris 状态。
  - `framebuffer.getColorAttachment()` 已是最终光影合成颜色，`framebuffer.getDepthAttachment()` 已是同帧、同相机、同尺寸主场景深度。
  - 相比 Vanilla/Sodium 路径，**额外深度纹理为 0、额外深度复制为 0**，不增加显存占用与带宽压力。
  - 实时预览与 1080p / 1440p / 4K 导出共享同一注入点，导出抓帧（`onRenderWorldTail`）天然位于景深之后。

---

## 5. 颜色与深度来源

| 通道 | 来源 | 所有权 | 说明 |
|---|---|---|---|
| 颜色输入 (`ColorSampler`) | `CameraDepthOfField.colorCopy`（从 `framebuffer.getColorAttachment()` 复制） | **Director 自有** | 避免同一颜色纹理同时读写 |
| 深度输入 (`DepthSampler`) | `framebuffer.getDepthAttachmentView()`（经 `IrisDepthOfFieldCompat` 校验与 Iris `RenderTargets` 一致） | **借用（Minecraft / Iris）** | 仅在 `RenderPass` 期间只读绑定，Director 绝不保存或释放 |
| 输出目标 | `framebuffer.getColorAttachmentView()` | Minecraft / `OffscreenVideoRenderer` | 直接输出供实时预览与 `onRenderWorldTail` 抓帧 |

---

## 6. 投影矩阵及深度线性化处理

- 保留既有 `camera_dof.fsh`（全分辨率 12-tap 预计算 Vogel Disk + 深度防前景溢色权重 + `smoothstep(0.05, 0.5, radius)` 过渡），未降低分辨率或减少采样数。
- `Lens` UBO（16 字节：`NearPlane`, `FarPlane`, `FocusDistance`, `Aperture`）继续由时间线采样（含焦距/光圈对数插值、关键帧与镜头震动）驱动，并复用脏检查避免无变化帧重复上传。
- 深度线性化沿用标准透视公式：`viewDepth = (NearPlane * FarPlane) / max(FarPlane - depth * (FarPlane - NearPlane), 1e-5)`。

---

## 7. GPU 资源所有权（G31-H）

- **Director 自有资源**：仅 `SimpleFramebuffer colorCopy` 与 16 字节 `GpuBuffer lensBuffer`。
  - 按需创建、同分辨率复用、尺寸变化时 `resize`、禁用后 3 秒空闲释放、Iris 回退/关闭 Director/切换工程/切换世界/导出结束与取消时立即释放。
  - 切换或重载光影包时（`shaderPackRevision` 变化），`CameraDepthOfFieldLifecycle` 返回 `RECREATE_AND_RENDER`（激活态）或 `RELEASE_AND_SKIP`（非激活态），确保旧资源被彻底清理并重建。
  - 保留 `lifecycleEpoch` 防异步关闭竞态机制，旧异步释放任务不会误删新分配资源。
- **Iris / Minecraft 借用资源**：`framebuffer.getDepthAttachment()` / `getDepthAttachmentView()` 仅在单次 `RenderPass` 内只读绑定，`CameraDepthOfField.close()` 永远不会释放任何 Iris 纹理或 framebuffer。

---

## 8. 兼容能力检测及回退机制（G31-C / G31-J）

新增轻量可选适配层 `IrisDepthOfFieldCompat`（零 Iris 编译期依赖，Iris 未安装时无类加载风险）：

- **能力与状态校验**（不依赖光影包名称，全部基于运行时真实资源）：
  1. Iris 是否安装、反射桥是否就绪（`IRIS_BRIDGE_UNAVAILABLE`）
  2. 是否处于阴影 Pass（`SHADOW_PASS`）
  3. Iris `IrisRenderingPipeline` 是否存在、未销毁且已结束世界渲染（`PIPELINE_UNAVAILABLE` / `PIPELINE_DESTROYED` / `WORLD_RENDERING_ACTIVE`）
  4. `RenderTargets` 是否存在、未销毁且尺寸与 `framebuffer` 一致（`RENDER_TARGETS_UNAVAILABLE` / `RENDER_TARGETS_DESTROYED` / `DIMENSION_MISMATCH`）
  5. 颜色与深度附件非空、未关闭、尺寸一致且深度归属匹配（`MISSING_COLOR` / `MISSING_DEPTH` / `DEPTH_TARGET_MISMATCH`）
  6. 帧身份单调递增、拒绝过期帧与同帧重复执行（`STALE_FRAME` / `DUPLICATE_FRAME_PASS`）
  7. 拒绝辅助导出 Pass（`AUXILIARY_PASS`）
  8. GPU 资源创建或 Pass 异常捕获后安全释放并回退（`GPU_RESOURCE_FAILURE`）
- **回退行为**：
  - 跳过不安全景深 Pass，立即释放 Director 自有 `colorCopy`/`lensBuffer`，不黑屏、不崩溃、不修改用户已保存的焦距/光圈/关键帧。
  - 日志按 `(FallbackReason, shaderPackRevision)` 去重，杜绝每帧刷屏。
  - 导出期间若时间线请求景深却发生 Iris 回退，通过 `recordExportFallbackNotice(...)` 记录一次性明确警告，不静默丢弃。
  - 关闭光影包后自动恢复原生 `NATIVE` 景深。

---

## 9. 实时预览与导出调用链（G31-I）

```text
GameRenderer.renderWorld(ticks)
  ├── [Export offscreen] OffscreenVideoRenderer.render()
  │     ├── swap MinecraftClient.framebuffer -> exportTarget
  │     └── ensureDistinctIrisDepthVersion(window, exportTarget)
  ├── GameRendererMixin.director$onRenderWorldHead
  │     ├── advance preview/export timeline & camera
  │     └── CameraDepthOfField.onMainWorldFrameStart()  [if !auxiliaryPass]
  ├── WorldRenderer.render(...)
  │     ├── Iris beginLevelRendering() -> RenderTargets.resizeIfNeeded()
  │     ├── G-Buffer world/actor/container/particle rendering
  │     └── Iris endLevelRender() -> finalizeLevelRendering()
  │           ├── isRenderingWorld = false (shouldOverrideShaders() = false)
  │           ├── compositeRenderer.renderAll()
  │           └── finalPassRenderer.renderFinalPass() -> writes final color to framebuffer
  ├── GameRendererMixin.director$applyDepthOfField
  │     ├── PointLightRuntime.onWorldRendered()
  │     ├── VideoRenderPipeline.onGeometryRendered()
  │     └── CameraDepthOfField.render(framebuffer)       [if !auxiliaryPass]
  │           ├── IrisDepthOfFieldCompat.evaluate(...)
  │           ├── copy framebuffer color -> Director colorCopy
  │           └── 12-tap camera_dof pass (colorCopy + borrowed depth -> framebuffer)
  ├── GameRenderer.renderHand(...)
  └── GameRendererMixin.director$onRenderWorldTail
        └── VideoRenderPipeline.onRenderWorldTail()      [captures post-DoF frame]
```

---

## 10. 修改文件及原因

| 文件 | 类型 | 修改原因 |
|---|---|---|
| `src/main/java/com/director/client/camera/IrisDepthOfFieldCompat.java` | 新增 | 轻量可选 Iris 1.9.x 景深兼容适配层：运行时能力探测、帧/尺寸/深度归属校验、去重日志、导出回退提示与离屏深度版本碰撞检测 |
| `src/main/java/com/director/client/camera/CameraDepthOfFieldLifecycle.java` | 修改 | 扩展 `BackendMode`、`FallbackReason`、`shaderPackRevision` 失效重建（`RECREATE_AND_RENDER`）、同帧重复执行保护及诊断统计字段（保持既有 7 参 `FrameContext` 向后兼容） |
| `src/main/java/com/director/client/camera/CameraDepthOfField.java` | 修改 | 接入 `IrisDepthOfFieldCompat` 验证与 `onMainWorldFrameStart()` 帧计数，支持 `NATIVE` / `IRIS_COMPAT` / `IRIS_FALLBACK` 三态、GPU 异常安全回退及状态查询 API |
| `src/main/java/com/director/mixin/GameRendererMixin.java` | 修改 | 在 `renderWorld(HEAD)` 对非辅助主世界 Pass 递增 `CameraDepthOfField.onMainWorldFrameStart()` |
| `src/main/java/com/director/export/video/OffscreenVideoRenderer.java` | 修改 | 在离屏导出绑定 `target` 前检测并规避 Iris `iris$depthBufferVersion` 碰撞 |
| `src/main/java/com/director/export/video/VideoRenderPipeline.java` | 修改 | 导出开始/结束/取消清理时重置 `IrisDepthOfFieldCompat` 导出回退提示状态 |
| `src/main/java/com/director/ui/properties/adapters/CameraKeyframePropertyAdapter.java` | 修改 | 在既有景深卡片内紧凑展示 Iris 兼容运行提示（建议关闭光影包自带景深）或回退原因，不新增面板 |
| `src/main/java/com/director/ui/dialogs/PerformanceDiagnosticsDialog.java` | 修改 | 展示景深后端模式、回退次数、颜色/深度复制次数与最近回退原因，保持 `GPU: N/A` 与理论估算标注诚实 |
| `src/main/resources/assets/director/lang/en_us.json` | 修改 | 补充 Iris 兼容景深与全部回退原因英文文案 |
| `src/main/resources/assets/director/lang/zh_cn.json` | 修改 | 补充 Iris 兼容景深与全部回退原因中文文案 |
| `src/test/java/com/director/client/camera/Phase210G31IrisDepthOfFieldCompatTest.java` | 新增 | 覆盖 G31-L 全部 18 项场景的行为与生命周期自动化测试 |

---

## 11. 自动化测试及构建结果

执行命令：`.\gradlew.bat --no-daemon test remapJar`

- **构建结果**：`BUILD SUCCESSFUL in 2m 20s`
- **全量自动化测试**（解析 `build/test-results/test/TEST-*.xml`）：
  - 测试套件总数：**637**（较 G.3 基线 636 新增 1 个套件）
  - 测试用例总数：**4,431**（较 G.3 基线 4,413 新增 **+18** 项）
  - 通过：**4,427**
  - 失败：**0**
  - 错误：**0**
  - 跳过：**4**（均为既有环境依赖跳过，无新增跳过）
- **新增专项测试**：`Phase210G31IrisDepthOfFieldCompatTest` **18 / 18 通过**
- **既有景深回归测试**：`Phase210F3DepthOfFieldTest`、`Phase210G3DepthOfFieldLifecycleAndShaderTest`、`Phase210FRVisualEffectsIntegrationTest` 全部通过
- **历史偶发测试记录**：`Phase2742C1R1HandoffConcurrencyTest` 本次全量构建直接通过（保留 G.R 关注记录）
- **最终构建产物**：`build/libs/director-1.0.0.jar`（`23,151,622 bytes` / **22.08 MiB**）

> 注：无头自动化测试无法验证真实 GPU 渲染画面、实际显存占用及帧率；真机视觉与性能验证需通过第 13 节清单实测确认。

---

## 12. 已知限制及未解决事项

1. **真实 GPU 视觉与性能待真机验证**：Iris + BSL 的实际景深模糊效果、4K 导出画质、实际 GPU 耗时（G0-R01）及驱动级显存回收（G0-R02）尚未在真实 GPU 上运行验证。
2. **光影包自身景深状态自动探测**：当前 Iris 1.9.7 公开 API 不提供统一的跨光影包“光影包内置 DoF 开关”查询接口；系统不自动修改用户光影包配置，而是在属性面板给出非阻塞提示，建议用户关闭 BSL 自带 DoF 以避免双重模糊。
3. **透明物体与屏幕空间反射深度语义**：若光影包对水面、玻璃、粒子或反射采用自定义深度写入策略或屏幕空间后处理，景深对半透明边缘的表现将受光影包 `depthtex0` 语义约束。
4. **Iris 内部反射版本依赖**：`IrisDepthOfFieldCompat.Bridge` 针对 Iris 1.9.x 字节码核实；若未来 Iris 大版本重命名内部字段，将自动触发 `IRIS_BRIDGE_UNAVAILABLE` 安全回退，不会导致崩溃或黑屏。
5. **非 BSL 光影包**：运行时按实际渲染资源能力校验而非按光影包名称白名单，但第一阶段仅将 BSL 作为正式真机验收目标。

---

## 13. Phase 2.10-G.3.1 真机验收清单

### A. 光影与景深基础兼容
- [未确认] 启用 BSL 后可以使用 Director 景深
- [未确认] BSL 原有光照及阴影正常
- [未确认] Director 景深开启关闭正常
- [未确认] 轻微及强景深效果正常
- [未确认] 前景、中景、远景模糊关系正确
- [未确认] 天空及远景无异常模糊
- [未确认] 准星对焦方块及实体正常

### B. 特殊场景视觉
- [未确认] 水面及反射无明显异常
- [未确认] 玻璃及透明方块无明显异常
- [未确认] 演员景深效果正确
- [未确认] 容器建造拆除时景深正确
- [未确认] 粒子及发光物体无异常色块
- [未确认] Gizmo 与编辑界面不被模糊

### C. 时间线与摄像机
- [未确认] 焦距关键帧正常
- [未确认] 光圈关键帧正常
- [未确认] 焦点转移自然连续
- [未确认] 镜头震动与景深组合正常
- [未确认] 暂停修改焦距立即生效
- [未确认] 快速拖动时间线无旧画面
- [未确认] 反向跳转后焦点正确

### D. 视频导出
- [未确认] 1080p 光影景深视频正常
- [未确认] 4K 光影景深视频正常
- [未确认] 预览与导出视觉一致
- [未确认] 导出无景深闪烁
- [未确认] 取消导出后预览正常
- [未确认] 连续导出无异常
- [未确认] 导出后预览资源尺寸正确

### E. 生命周期及安全回退
- [未确认] 连续开关 Director 景深正常
- [未确认] 连续开关 Iris 光影包正常
- [未确认] 切换光影包无黑屏
- [未确认] 不兼容时安全回退
- [未确认] 回退后原有镜头参数保留
- [未确认] 关闭光影包后景深恢复
- [未确认] 切换工程及世界无资源残留

### F. 原有功能回归
- [未确认] Vanilla 景深正常
- [未确认] Sodium 景深正常
- [未确认] 演员及灯光正常
- [未确认] 大型容器动画正常
- [未确认] 性能诊断正常
- [未确认] 高分辨率场景无明显异常卡顿

---

## 14. 是否具备进入 G.4 的条件

- **当前结论**：**暂不进入 G.4**。
- **原因**：代码实现、18 项新增自动化测试、4,427 项全量回归测试与 `remapJar` 构建均已通过，但 Iris + BSL 的真实 GPU 视觉效果、4K 导出一致性及 40 项真机验收清单尚待实机验证。待代码审查及真机验收通过后，再正式冻结 G.3.1 并推进 Phase 2.10-G.4。
