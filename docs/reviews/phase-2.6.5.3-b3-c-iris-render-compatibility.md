# Director Phase 2.6.5.3-B.3-C — Iris 光影渲染兼容与视频画面一致性专项交付报告

- **审查基线 Commit**: `df2381303e94ffd8654605d0aba02410684cce17`
- **验证目标环境**: Minecraft `1.21.10` / Fabric API `0.138.4+` / Sodium `0.7.3+mc1.21.10` / Iris `1.9.7+mc1.21.10` / BSL `v10.1.9`
- **构建验证**: `.\gradlew.bat test build --rerun-tasks` → `BUILD SUCCESSFUL`（`build/libs/director-1.0.0.jar` 已核对字节码）

---

## 1. Iris 1.9.7 真实调用链与版本签名（字节码核验）

直接检查 `run/mods/iris-fabric-1.9.7+mc1.21.10.jar`：

1. **`net.irisshaders.iris.api.v0.IrisApi`**：
   - `public static IrisApi getInstance()`
   - `public abstract boolean isShaderPackInUse()`
   - `public abstract boolean isRenderingShadowPass()`
   - `public abstract void assignPipeline(RenderPipeline, IrisProgram)`（仅映射主通道）
   - 核实 **无公开 API** 可在不重载整套光影包的前提下重置 TAA / Motion Blur / 自动曝光历史缓存。
2. **`net.irisshaders.iris.pipeline.IrisPipelines`**：
   - `private static final Map<RenderPipeline, Function<IrisRenderingPipeline, ShaderKey>> coreShaderMap`
   - `private static final Map<RenderPipeline, Function<IrisRenderingPipeline, ShaderKey>> coreShaderMapShadow`
   - `public static void copyPipeline(RenderPipeline source, RenderPipeline target)`：将 `source` 对应的无状态 `Function<IrisRenderingPipeline, ShaderKey>` 同时复制到 `coreShaderMap` 与 `coreShaderMapShadow`。
   - `public static ShaderKey getPipeline(IrisRenderingPipeline, RenderPipeline)`：根据 `ShadowRenderingState.areShadowsCurrentlyBeingRendered()` 在主通道表与阴影通道表之间切换。

---

## 2. Director 主通道、阴影通道与导出通道关系

- **地形主通道与阴影通道**：在 Sodium + Iris 环境下，真实世界方块由 Sodium `ChunkBuilderMeshingTask` 构建（经由 `SodiumBlockRendererMixin`、`SodiumBlockOcclusionCacheMixin`、`SodiumDefaultFluidRendererMixin`、`SodiumLightDataAccessMixin`、`ChunkOcclusionDataBuilderMixin`、`SodiumRenderSectionMixin`），Iris 阴影通道直接复用同一份 `RenderSection` 网格与 `WholeContainerRenderSections` Generation 状态。
- **自定义渐隐覆盖层通道**：`WholeContainerRenderLayers`（`FADED`：`depthWrite=true`；`FADED_NO_DEPTH`：`depthWrite=false`）通过 `IrisTerrainCompat#terrain` 调用 `IrisPipelines#copyPipeline(RenderPipelines.TRANSLUCENT, pipeline)` 同时继承主通道与阴影通道映射，且保持自定义混合与深度写状态。
- **自定义 Tiled 表面着色器**：`OcclusionSurfaceRenderer` 与 `StaticSectionMeshRenderer` 在 `IrisTerrainCompat#shaderPackInUse() == true` 时保守跳过自定义着色器路径，避免绕过光影管线。
- **视频导出通道**：`OffscreenVideoRenderer` 仅在 `worldRender.run()` 内通过 `RenderStateScope` 替换 `client.framebuffer` 与 `entityOutlineFramebuffer`，在 HUD/ImGui 绘制前立即恢复窗口目标，且仅释放 Director 自建的 `target` / `outline` 帧缓冲；`VideoRenderPipeline#onRenderWorldTail` 在光影合成完成后、HUD 绘制前抓取帧。

---

## 3. DIR-063-01 至 DIR-063-10 逐项结论

| 编号 | 任务 | 状态 | 问题性质 | 核心结论 |
|---|---|---|---|---|
| `DIR-063-01` | Iris 兼容状态与异常恢复 | **FIXED** | 确认缺陷 | 重构 `IrisTerrainCompat` 增加 5 态 `CompatState`（`NOT_PRESENT` / `SHADER_DISABLED` / `SHADER_ACTIVE` / `TRANSIENT_QUERY_FAILURE` / `INCOMPATIBLE`）与 `Diagnostics`；新增 `onRendererLifecycleReset()` 在资源重载（F3+R）与世界切换时允许最多 `3` 次受控恢复，失败后保持保守降级且不每帧反射或刷日志。 |
| `DIR-063-02` | 光影管线映射生命周期 | **PASS** | 核验无缺陷 | 核对 Iris 1.9.7 `IrisPipelines#copyPipeline` 字节码确认映射存储于全局静态无状态表；`WholeContainerRenderLayers` 仅注册一次，跨光影开关/切换/F3+R/切存档持续有效且无旧世界/旧管线泄漏，无需改动。 |
| `DIR-063-03` | 自定义渲染管线语义保护 | **FIXED** | 核验与诊断加固 | 确认唯一调用者为 `WholeContainerRenderLayers`（`FADED` 与 `FADED_NO_DEPTH`）。正常映射时完全保留 `depthWrite` / `BlendFunction`；仅在 Iris 版本不兼容导致映射失败时回退 `RenderPipelines.TRANSLUCENT`（唯一被 Iris 识别的同顶点格式地形管线），并增加 `pipelineMappingFailures` 计数与 `depthWrite=false` 降级语义一次性告警。 |
| `DIR-063-04` | 容器动画与阴影一致性 | **PASS** | 核验无缺陷 | 地形主通道与阴影通道共享同一份 Sodium `RenderSection` 网格与 `WholeContainerRenderSections` Generation；自定义覆盖层经 `copyPipeline` 同步映射主/阴影通道；`VideoExportEntitiesMixin` 仅抑制本地玩家，不影响演员及其阴影，无独立阴影动画状态。 |
| `DIR-063-05` | 透明材质与深度排序 | **PASS** | 核验无缺陷 | 核对 `BlockAnimationRenderer#finalWorldLayer` 与 `SodiumDefaultFluidRendererMixin`（水/冰与容器流体同步抑制），保持已通过验收的不透明方块路径不变。 |
| `DIR-063-06` | 时间线跳转与光影历史状态 | **NOT_APPLICABLE** | 外部限制 | 核实 Iris 1.9.7 `IrisApi` 无公开 TAA/Motion Blur/自动曝光历史重置接口；按约束不猜私有 API、不重载光影包、不强关用户光影特效，记录为已知光影包限制。 |
| `DIR-063-07` | 视频导出与 Iris 帧缓冲隔离 | **PASS** | 核验无缺陷 | 核对 `OffscreenVideoRenderer` 与 `VideoRenderPipeline`：`RenderStateScope` 严格恢复主/轮廓帧缓冲，绝不释放 Iris 或 Minecraft 拥有的帧缓冲，导出捕获取材于 HUD 前、光影合成后，无 `glFinish`/`Thread.sleep`。 |
| `DIR-063-08` | Sodium 上传确认与场景就绪复核 | **FIXED** | 小幅加固 | 核实 `WholeContainerRenderSections` 已明确区分 `uploadAcknowledgements`（确认就绪）、`estimatedReadyCount`（估计就绪）与 `handoffTimeouts`（安全超时），且非相机方向 Section 经 150ms 防饥饿晋升不会被丢弃；补充将 `sectionMgr+uploadAck` 纳入 `SodiumRenderCompatState#adapterSummary/confirmedSummary`。 |
| `DIR-063-09` | 光影兼容生命周期 | **FIXED** | 生命周期补齐 | 在 `WorldRendererMixin#setWorld` 与 `WorldRendererMixin#reload` 接入 `IrisTerrainCompat#onRendererLifecycleReset()`，确保切存档/F3+R 后暂时查询异常可恢复，且不保留任何旧世界/旧管线引用。 |
| `DIR-063-10` | 诊断与自动化测试（含 `df23813` 核查） | **PASS** | 验证交付 | 核查 `df23813` 放宽 Windows CI 波动的同时保留 `150ms` 绝对上限与相对 `O(1)` 断言，仍能捕获真实 O(N) 退化；`IrisTerrainCompatTest` 新增缺失 Iris、暂时失败恢复、永久不兼容锁定与映射计数测试。 |

---

## 4. 修改文件清单

- [IrisTerrainCompat.java](file:///d:/development/DC/director/src/main/java/com/director/core/animation/IrisTerrainCompat.java)：新增 `CompatState`、`Diagnostics`、受控生命周期恢复 `onRendererLifecycleReset()` 与降级语义告警。
- [WorldRendererMixin.java](file:///d:/development/DC/director/src/main/java/com/director/mixin/WorldRendererMixin.java)：在 `setWorld` 与 `reload` 中调用 `IrisTerrainCompat#onRendererLifecycleReset()`。
- [SodiumRenderCompatState.java](file:///d:/development/DC/director/src/main/java/com/director/compat/SodiumRenderCompatState.java)：`adapterSummary()` / `confirmedSummary()` 纳入 `sectionMgr` 与 `uploadAck`。
- [IrisTerrainCompatTest.java](file:///d:/development/DC/director/src/test/java/com/director/core/animation/IrisTerrainCompatTest.java)：新增 4 项 Iris 缺失/恢复/永久降级/映射诊断测试。

---

## 5. 光影兼容矩阵与性能影响

| 环境组合 | 状态 | 备注 |
|---|---|---|
| 原版 Fabric（无 Sodium、无 Iris） | `MANUAL_PENDING` | 自动化已确认零 Iris 类加载、`CompatState.NOT_PRESENT` |
| Sodium 0.7.3 + Iris 1.9.7（关闭光影） | `MANUAL_PENDING` | 需实机验证光影开关切换与玻璃/水体表现 |
| Sodium 0.7.3 + Iris 1.9.7 + BSL v10.1.9 | `MANUAL_PENDING` | B.3-B 曾 18/18 通过，B.3-C 需复验 F3+R 重载、透明材质、透明背景/深度导出 |

- **性能影响**：零新增每帧反射调用、零每帧日志、零新增 GPU 同步阻塞；`IrisTerrainCompat#shaderPackInUse()` 维持缓存方法直调。

---

## 6. 自动化测试结果

- **执行命令**: `.\gradlew.bat test build --rerun-tasks`
- **测试总数**: `2,788`（通过 `2,785` / 失败 `0` / 错误 `0` / 跳过 `3`）
- **跳过原因**: 仅既有 3 项 `FFmpegVideoEncoderIntegrationTest`（依赖外部系统 PATH 中 `ffmpeg` 的环境门控）。

---

## 7. 已知限制与未完成真机验收

- **已知限制**：Iris 1.9.7 未暴露重置 TAA / Motion Blur / 自动曝光历史缓存的公开 API，极快速时间线大跨度跳转的首帧可能出现光影包自身 1~2 帧历史残影（属光影包自身时间累积特性，不建议通过重载光影包规避）。
- **待真机验收（`MANUAL_PENDING`）**：玻璃/染色玻璃/玻璃板/水体/冰/树叶/发光方块混合容器在 BSL 光影下的主通道与阴影通道表现、F3+R 光影重载与切换光影包后的持续映射、以及普通/透明背景/深度导出在光影下的画面一致性。
- **下一阶段（待验收后启动）**：B.3-D 季节与环境特效兼容专项（本轮未提前实施）。
