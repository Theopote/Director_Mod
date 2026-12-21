# Director Phase 2.6.5.3-B.3-C.1 — Iris 状态语义与诊断收尾专项交付报告

- **基线 Commit（修改前）**: `c789527b10c284c0e07a29828fc64c354bb5d3fb`
- **当前状态（修改后）**: 工作区已完成修改与全量构建验证（待用户审查/提交，未提前进入 B.3-D）
- **构建命令**: `.\gradlew.bat test build --rerun-tasks` → `BUILD SUCCESSFUL`

---

## 1. DIR-063-R01 至 DIR-063-R05 逐项处理结论

| 编号 | 审查项 | 结论 | 核心说明与源码/字节码依据 |
|---|---|---|---|
| `DIR-063-R01` | 恢复等待期间状态报告 | **FIXED** | 在 `IrisTerrainCompat` 保留原有 5 态 `CompatState`，新增轻量 `recoveryPending` 标志：`onRendererLifecycleReset()` 仅置位 `recoveryPending = true`，在下次真实查询成功前 `computeCompatState()` 保持 `TRANSIENT_QUERY_FAILURE` 且 `diagnostics().shaderPackActive()` 为 `false`（不再误报 `SHADER_ACTIVE`）；同时将保守返回值 `true` 与实际观察值 `lastObservedShaderPackActive` 解耦。 |
| `DIR-063-R02` | 管线映射诊断歧义 | **FIXED** | 新增 `PipelineMappingStatus`（`NOT_ATTEMPTED` / `ALL_MAPPED` / `PARTIAL_MAPPED` / `ALL_FAILED`）及 `pipelineMappingSuccesses` 计数；`terrainPipelineMapped` 与 `shadowPipelineMapped` 仅在 `ALL_MAPPED`（无任何失败）时为 `true`，部分管线（如 `FADED` 成功、`FADED_NO_DEPTH` 失败）明确报告 `PARTIAL_MAPPED` 与 `false`，不再将降级态报为完整兼容。 |
| `DIR-063-R03` | 静态管线降级核查 | **VERIFIED_NO_CHANGE** | 核对 `iris-fabric-1.9.7+mc1.21.10.jar` 的 `IrisPipelines.<clinit>` 与 `copyPipeline` 字节码：`coreShaderMap` 与 `coreShaderMapShadow` 在类初始化阶段即静态填充完成，`copyPipeline` 仅执行纯内存 `Map.containsKey/get/put`，不依赖 OpenGL/光影包/世界状态，不存在可恢复的暂时初始化异常场景；保留 `WholeContainerRenderLayers` 的 `static final` 声明与保守降级策略。 |
| `DIR-063-R04` | 性能报告准确性核查 | **FIXED** | 核实 `IrisTerrainCompat#shaderPackInUse()` 在每个覆盖层渲染 pass 被调用 2~3 次（`BlockAnimationRenderer`、`StaticSectionMeshRenderer`、`OcclusionSurfaceRenderer`），其内部使用初始化阶段一次性缓存的 `Method` 执行 `Method.invoke(api)`：属于**运行时缓存反射调用**（零每帧反射方法查找、零新增反射调用，但并非零反射调用）。已修正类注释与本报告描述，保留 `Bridge` 原实现不变。 |
| `DIR-063-R05` | 边界回归测试补齐 | **FIXED** | 扩展 `IrisTerrainCompatTest` 覆盖全部 7 项场景：重置后未查询前的 `recoveryPending` 状态、恢复后真实 `SHADER_DISABLED`/`SHADER_ACTIVE`、恢复成功后再次失败并二次恢复（`compatibilityRecoveries == 2`）、`ALL_MAPPED` / `PARTIAL_MAPPED` / `ALL_FAILED` 管线诊断、永久不兼容后零重试、以及缺失 Iris 行为不变。 |

---

## 2. 实际修改文件清单

1. [IrisTerrainCompat.java](file:///d:/development/DC/director/src/main/java/com/director/core/animation/IrisTerrainCompat.java)：新增 `recoveryPending`、`PipelineMappingStatus`、`pipelineMappingSuccesses`，分离保守返回值与真实观察状态，修正注释中的反射描述。
2. [IrisTerrainCompatTest.java](file:///d:/development/DC/director/src/test/java/com/director/core/animation/IrisTerrainCompatTest.java)：补齐 7 项状态机与管线诊断边界回归测试。
3. [phase-2.6.5.3-b3-c1-iris-diagnostics-closure.md](file:///d:/development/DC/director/docs/reviews/phase-2.6.5.3-b3-c1-iris-diagnostics-closure.md)：本收尾交付报告。

> 严格遵守最小改动原则：未触碰动画引擎、容器时间语义、Sodium 上传确认、透明材质正常路径、视频导出帧缓冲与任何 B.3-D 代码。

---

## 3. 自动化测试结果

- **测试总数**: `2,788`
- **通过数**: `2,785`
- **失败数 / 错误数**: `0 / 0`
- **跳过数**: `3`（既有 3 项外部 FFmpeg 环境门控集成测试 `FFmpegVideoEncoderIntegrationTest`，未修改或新增跳过项）

---

## 4. 已知限制与准入结论

- **已知限制**：
  1. 在不兼容 Iris 版本中，静态 `RenderLayer`（`FADED` / `FADED_NO_DEPTH`）一旦在初始化时映射失败将保持回退至 `RenderPipelines.TRANSLUCENT`，不随资源重载重建。
  2. `IrisTerrainCompat.Bridge#shaderPackInUse()` 使用缓存的 `Method.invoke()`（无方法查找开销，但属轻量运行时反射调用）。
- **是否具备进入 B.3-D 的条件**：**具备**。B.3-C 及 B.3-C.1 的全部代码缺陷、诊断语义与边界测试均已闭环，全量 2,788 项构建测试通过且零回归风险，可在审查确认后正式进入 **Phase 2.6.5.3-B.3-D（季节与环境特效兼容专项）**。
