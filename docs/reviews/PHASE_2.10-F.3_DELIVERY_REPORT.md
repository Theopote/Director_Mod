# Director Mod — Phase 2.10-F.3 交付报告

> **阶段名称**：Phase 2.10-F.3 — 后处理与景深专项（Post-Processing & Depth of Field Refinement）  
> **交付范围**：`F3-01`（清理未实现的后处理占位代码）、`F3-02`（景深 GPU 资源按需创建/复用/3 秒延迟释放与显式生命周期释放）、`F3-03`（景深参数合法性、插值、切换与自由编辑模式验证）、`F3-04`（`camera_dof.fsh` / `camera_dof.vsh` 边缘钳制与深度安全检查）、`F3-05`（渲染顺序与 Iris 光影包让出/自动恢复验证）、`F3-06`（景深 UI 与过期翻译清理）、`F3-07`（生命周期/性能分析与自动化回归）  
> **状态**：代码修改、全量自动化测试与 `remapJar` 构建完成；真机验收与 GPU 实测 **待验收**

---

## 1. 基准及最终提交

| 项目 | 信息 |
| --- | --- |
| 阶段基线 Commit | `aea307549f42877d4c8c378d054d1d4ea141f943`（含 F.2 交付 `ba126b32` 与容器/特效滑块右键重置 `aea30754`，F.2 标记为阶段性基本通过） |
| 目标分支 | `main` |
| 本轮收口 Commit | 见本报告提交记录（仅包含下方第 2 节 F.3 改动文件；工作区中无关体素/方块库改动及 `en_us.json` / `zh_cn.json` 的无关 hunk 均保持未暂存） |

---

## 2. 本轮实际修改文件

### 生产代码与着色器（10 个文件，含 1 删除、1 新增、8 修改）
1. **[删除]** `src/main/java/com/director/ui/properties/adapters/PostProcessingPropertyAdapter.java` — 移除完全未接线的反射占位适配器（ToneMap / Exposure / Contrast / Saturation / Bloom / SSAO / SSR）
2. `src/main/java/com/director/ui/properties/PropertyAdapterBootstrap.java` — 移除 `PostProcessingPropertyAdapter` 的注册与 Javadoc 条目
3. `src/main/java/com/director/ui/properties/adapters/ProjectEnvironmentPropertyAdapter.java` — 移除未实现的 `"后处理效果"` 反射复选框，保留所有真实环境/天气/时间/渲染开关
4. `src/main/java/com/director/ui/panels/MenuBarPanel.java` — 从“支持的属性类型”帮助菜单中移除 `TYPE_POST_PROCESSING`
5. `src/main/java/com/director/i18n/DirectorLang.java` — 移除 `Properties.TYPE_POST_PROCESSING` 常量
6. **[新增]** `src/main/java/com/director/client/camera/CameraDepthOfFieldLifecycle.java` — 纯逻辑景深 GPU 资源生命周期状态机（按需创建、复用、分辨率变更缩放、3.0 秒空闲延迟释放、Iris 立即让出释放、辅助 Pass 跳过、Lens UBO 脏检测与重建后强制重传、诊断计数器）
7. `src/main/java/com/director/client/camera/CameraDepthOfField.java` — 接入 `CameraDepthOfFieldLifecycle`，补齐部分初始化失败清理（`try/catch -> close()`）、幂等 `close()`（`try/finally` 确保 `colorCopy` 与 `lensBuffer` 互不阻断释放）以及跨线程安全入口 `requestCloseOnRenderThread(MinecraftClient)`
8. `src/main/java/com/director/client/DirectorClient.java` — 在 `ClientPlayConnectionEvents.DISCONNECT` 的 `client.execute(...)` 渲染线程回调中调用 `CameraDepthOfField.close()`（原仅在 `CLIENT_STOPPING` 释放）
9. `src/main/java/com/director/client/DirectorClientController.java` — 在 `forceDeactivateDirectorMode()` 中通过 `CameraDepthOfField.requestCloseOnRenderThread(client)` 释放景深 GPU 资源
10. `src/main/java/com/director/export/video/VideoRenderPipeline.java` — 在 `releaseRenderTargets()` 中同步调用 `CameraDepthOfField.close()`，确保 4K/8K 导出结束、取消或异常后不长期滞留高分辨率 `colorCopy` 显存
11. `src/main/resources/assets/director/shaders/core/camera_dof.fsh` — 对 12 点 Vogel Disk 采样坐标增加半像素边界钳制（`clamp(..., halfTexel, 1.0 - halfTexel)`），并对深度采样与分母增加 `[0.0, 1.0]` 与 `max(..., 1e-5)` 数值保护；保持单 Pass 12-tap 算法不变

### 国际化资源（2 个文件，仅暂存 F.3 对应 hunk）
12. `src/main/resources/assets/director/lang/en_us.json` — 删除过期的 `gui.director.camera.dof_unsupported` 与已清理的 `gui.director.properties.type.post_processing`
13. `src/main/resources/assets/director/lang/zh_cn.json` — 删除过期的 `gui.director.camera.dof_unsupported` 与已清理的 `gui.director.properties.type.post_processing`

### 自动化测试（1 个文件）
14. **[新增]** `src/test/java/com/director/client/camera/Phase210F3DepthOfFieldTest.java` — 新增 9 项专项自动化测试，覆盖参数合法性、插值/离散切换/多片段切换、自由编辑恢复、JSON 持久化与 Undo/Redo、纯逻辑 GPU 生命周期全部状态转移、占位清理与着色器保护回归

### 交付文档（1 个文件）
15. **[新增]** `docs/reviews/PHASE_2.10-F.3_DELIVERY_REPORT.md` — 本 16 节交付报告

---

## 3. `F3-01` 清理结果（未实现的后处理占位代码）

- **审查结论**：
  - `PostProcessingPropertyAdapter` 仅通过类名包含 `postprocess` / `posteffect` 做反射匹配，整个仓库无任何运行时配置类、持久化字段、业务调用方或测试依赖它。
  - `ProjectEnvironmentPropertyAdapter` 中的 `"后处理效果"` 复选框反射读写 `postProcessing` 字段，提示“启用屏幕空间效果（泛光、景深等）”，实际无任何后端消费。
  - `MenuBarPanel` 帮助菜单展示了 `gui.director.properties.type.post_processing`，与当前实际能力不符。
- **执行结果**：
  - 已彻底删除 `PostProcessingPropertyAdapter.java` 及其在 `PropertyAdapterBootstrap` 中的注册。
  - 已移除 `ProjectEnvironmentPropertyAdapter` 中的死复选框，所有真实环境/天气/时间/阴影/可视层控件均保持不变。
  - 已同步移除 `MenuBarPanel`、`DirectorLang`、`en_us.json`、`zh_cn.json` 中的 `post_processing` 占位词条。
  - **未实现** Bloom、SSAO、SSR、Tone Mapping、Exposure、Vignette 等范围外后处理功能。

---

## 4. `F3-02` 景深 GPU 资源生命周期策略与实现

- **问题根因**：原 `CameraDepthOfField` 一旦创建 `colorCopy`（`SimpleFramebuffer`）和 `lensBuffer`（`GpuBuffer`），在关闭景深、切回玩家自由编辑、开启 Iris 光影包、关闭 Director 界面、切换存档或 4K/8K 视频导出结束后均不会释放，直到关闭 Minecraft 客户端才调用 `close()`。
- **新生命周期机制（`CameraDepthOfFieldLifecycle` + `CameraDepthOfField`）**：
  - **按需创建**：从未启用有效景深时不分配任何 GPU 资源（`SKIP`）。
  - **连续复用**：同分辨率连续启用帧直接复用已有 `colorCopy` 与 `lensBuffer`（`REUSE_AND_RENDER`），且仅当 `nearPlane / farPlane / focusDistance / aperture` 原始位模式变化时才上传 16 字节 `Lens` UBO。
  - **3.0 秒空闲延迟释放**：`DEFAULT_IDLE_RELEASE_GRACE_NANOS = 3_000_000_000L`（无多余用户设置项）。相邻片段短暂切换（< 3 秒）或来回拖动时间线时保持资源（`KEEP_IDLE_AND_SKIP`），避免频繁销毁/重建抖动；持续停用 ≥ 3 秒后在渲染线程自动调用 `close()` 释放显存（`RELEASE_AND_SKIP`）。
  - **显式生命周期立即释放（渲染线程安全）**：
    1. Iris 光影包启用：`render()` 检测到 `isBlockedByIrisShader() == true` 时立即返回 `RELEASE_AND_SKIP` 并释放资源，不等待 3 秒。
    2. 切换世界 / 断开连接：`DirectorClient` `DISCONNECT` 经 `client.execute(CameraDepthOfField::close)` 释放。
    3. 关闭 Director 界面：`DirectorClientController.forceDeactivateDirectorMode()` 经 `CameraDepthOfField.requestCloseOnRenderThread(client)` 释放。
    4. 视频导出结束 / 取消 / 异常：`VideoRenderPipeline.releaseRenderTargets()` 同步调用 `CameraDepthOfField.close()`，立即释放 4K/8K 导出期间的高分辨率 `colorCopy`。
    5. 客户端关闭：`DirectorClient` `CLIENT_STOPPING` 保留 `CameraDepthOfField.close()`。
  - **异常与幂等保护**：
    - `close()` 完全幂等，使用 `try/finally` 保证 `colorCopy.delete()` 与 `lensBuffer.close()` 互不阻断，并复位 `allocated = false`、`lensUploaded = false`。
    - 创建或 `resize()` 发生异常时在 `catch (Throwable)` 中调用 `close()` 清理半初始化资源并重新抛出，不残留泄漏。
    - 释放后再次启用景深时，`onCreated()` 强制 `lensUploaded = false`，确保新 `lensBuffer` 必执行一次 UBO 上传，即使参数与释放前完全一致。

---

## 5. `F3-03` 景深参数、采样与边界行为验证

- **参数校验**：
  - `CameraSample.hasValidDepthOfField()` 严格校验 `depthOfFieldEnabled && Float.isFinite(...) && nearPlane > 0 && farPlane > nearPlane && focusDistance >= 0 && aperture > 0`，对 `NaN`、`Infinity`、零/负光圈、非法近远裁剪面全部安全拒绝。
  - `CameraKeyframe.setFocusDistance(float)` 忽略非有限值并钳制 `>= 0f`；`setAperture(float)` 忽略非有限值并钳制 `[0.01f, 64.0f]`。
- **插值与切换**：
  - `TimelineCameraPathManager`（Linear / Catmull-Rom / Bezier）与 `CameraRuntime.lerpSamples` 均对 `focusDistance` 和 `aperture` 连续插值，对 `depthOfFieldEnabled` 在中点执行离散切换；多片段/切点处按当前激活片段即时切换，正反向与随机跳转采样严格确定。
- **自由编辑模式隔离**：
  - `CameraRenderOverride.releaseToPlayerOnUserInput()` / `clear()` 将 `timelineOwner` 置为 `false`，`CameraDepthOfField` 立即跳过景深渲染（并在 3 秒空闲后释放资源），自由编辑无残留景深。
- **持久化与 Undo/Redo**：
  - `TimelineModelPersistence` 完整保存与恢复 `dofEnabled`、`focusDistance`、`aperture`、`nearPlane`、`farPlane`；关键帧编辑通过快照 `copy()` / `copyFrom()` 支持原子 Undo/Redo。

---

## 6. `F3-04` 着色器检查结果（`camera_dof.fsh` / `camera_dof.vsh`）

- **顶点着色器 `camera_dof.vsh`**：无顶点缓冲的全屏三角形生成（`gl_VertexID` 0..2，`texCoord` 覆盖 `[0, 2]` 在视口内线性映射 `[0, 1]`），无缺陷，保持不变。
- **片元着色器 `camera_dof.fsh`**：
  - **深度还原公式核对**：Minecraft 1.21.10 标准深度缓冲范围 `[0, 1]` 下，`z_view = (NearPlane * FarPlane) / (FarPlane - depth * (FarPlane - NearPlane))` 在 `depth = 0` 得 `NearPlane`、在 `depth = 1` 得 `FarPlane`，数学正确。
  - **发现并修复的实际问题**：
    1. 原 12 点 Vogel Disk 采样坐标 `texCoord + vec2(cos, sin) * ring * pixelRadius` 未做边界钳制，在高模糊半径下靠近屏幕四边时可能越出 `[0, 1]` 引发边缘回绕或边界伪影；现已钳制到 `[halfTexel, 1.0 - halfTexel]`。
    2. 对 `texture(DepthSampler, uv).r` 增加 `clamp(..., 0.0, 1.0)`，对 `denom` 与 `distance` 增加 `max(..., 1e-5)` 保护，防止极端裁剪面或异常深度值导致除零 / `NaN`。
  - **未改动**：保留单 Pass 12-tap Vogel Disk 算法与前景防渗色权重 `smoothstep(0.65, 0.98, neighbor / distance)`，未引入多 Pass 散景重构。

---

## 7. `F3-05` 渲染顺序与 Iris 光影包兼容性验证

- **渲染管线顺序（`GameRendererMixin.java` 核实，保持不变）**：
  1. `WorldRenderer.render(...)` 完成世界颜色缓冲与深度缓冲绘制；
  2. `PointLightRuntime.onWorldRendered()`；
  3. `VideoRenderPipeline.getInstance().onGeometryRendered()`；
  4. `if (VideoRenderPipeline.getInstance().auxiliaryPass()) return;` — 辅助 Pass 严格跳过景深；
  5. `CameraDepthOfField.render(mc.getFramebuffer())` — 对主世界画面执行景深；
  6. `VideoRenderPipeline.getInstance().onRenderWorldTail()` — 抓取已含景深的世界画面用于离线视频导出；
  7. ImGui 编辑器界面在 `renderWorld` 之外叠加绘制，完全不受景深模糊影响。
- **Iris 兼容性**：
  - 当 Iris 光影包激活时，`CameraDepthOfField.isBlockedByIrisShader()` 返回 `true`，景深自动让出并立即释放缓存 GPU 资源，不清空用户的关键帧景深参数，不修改任何 Iris 设置，且 `CameraKeyframePropertyAdapter` 显示清晰的 `gui.director.camera.dof.iris_paused_notice` 提示。
  - 当用户关闭 Iris 光影包后，下一帧自动按需重建 GPU 资源并恢复景深渲染。

---

## 8. `F3-06` 景深 UI 与翻译清理

- 已核实 `CameraKeyframePropertyAdapter.depthOfFieldSection()` 控件完整且无误导提示：包含启用开关、Iris 暂停提示、对数焦距拖动 + 准星测距按钮 + 右键重置 `10.00`、光圈拖动（`f/1.4`–`f/22.0`）+ 右键重置 `f/2.8`。
- 已删除 `en_us.json` 与 `zh_cn.json` 中零引用的过期翻译键 `gui.director.camera.dof_unsupported` 以及已移除适配器的 `gui.director.properties.type.post_processing`。
- 保留了 `aea30754` 新增的滑块右键重置默认值交互。

---

## 9. `F3-07` 性能与显存生命周期评估（不含伪造实测数据）

- **代码级静态与逻辑核实**：
  - 渲染热路径零每帧 Java 对象堆分配（`MemoryStack.stackPush()` 仅在 Lens 参数变更时执行 16 字节栈分配，参数不变时 0 UBO 写入）；零热路径日志输出。
  - `colorCopy`（RGBA8 单张全分辨率颜色纹理）在停用 ≥ 3 秒、Iris 启用、关闭 Director、切换世界或导出结束后自动释放，避免 4K（~31.64 MiB 理论值）/ 8K（~126.56 MiB 理论值）显存长期滞留。
- **实机 GPU 指标说明**：
  - 本次验证运行于无头 Gradle JUnit 环境，**未获取**真实 GPU 帧率（FPS）、1080p/4K 导出耗时或显存（VRAM）实测数据；上述指标均标记为 **待真机测量**，不作推测或编造。

---

## 10. 自动化测试结果（本次全量实测）

执行命令：`.\gradlew.bat --no-daemon test remapJar`

| 指标 | 基线（F.2 `ba126b32`） | 本次实测（F.3） | 变化 |
| --- | --- | --- | --- |
| 测试套件数（XML 统计） | 614 | **615** | +1（新增 `Phase210F3DepthOfFieldTest`） |
| 总测试数 | 4,289 | **4,298** | +9 |
| 通过数 | 4,285 | **4,294** | +9 |
| 失败 / 错误数 | 0 / 0 | **0 / 0** | 0 |
| 跳过数 | 4 | **4** | 0（既有环境依赖跳过） |
| F.3 专项套件结果 | — | **9 / 9 通过** | 0 失败、0 跳过 |
| 构建状态与耗时 | SUCCESS（2m 32s） | **BUILD SUCCESSFUL（2m 21s）** | 通过 |

---

## 11. 构建产物信息

| 项目 | 数值 |
| --- | --- |
| 产物路径 | `build/libs/director-1.0.0.jar` |
| 精确字节大小 | `22,851,748 bytes` |
| MiB 大小 | `21.79 MiB` |
| 任务结果 | `:remapJar` SUCCESS |

---

## 12. 保护基线与边界遵守情况

- **受保护基线零破坏**：未重构 Phase 2.8 演员系统、Phase 2.9 摄像机系统、Phase 2.10-A–E.R 灯光系统、Phase 2.10-F.1/F.2 粒子预算与方块/容器特效、容器渲染交接、视频导出架构或 `aea30754` 滑块右键重置功能。
- **工作区隔离**：用户本地未提交的体素/方块库改动及 `en_us.json` / `zh_cn.json` 中非 F.3 词条均完整保留未修改、未暂存。

---

## 13. 遗留项与风险记录

| 编号 | 说明 | 级别 | 计划处理阶段 |
| --- | --- | --- | --- |
| F3-R01 | 真实 GPU 下 1080p / 4K 景深开启前后的帧率、边缘表现及显存释放需真机实测确认 | P2 | F.3 真机验收 / 2.10-G |
| F3-R02 | `ProjectEnvironmentPropertyAdapter` 仍含少量历史反射占位（如阴影/抗锯齿复选框），因属于环境模块而非后处理模块，本轮未越界改动 | P3 | Phase 2.11 环境专项 |

---

## 14. 真机验收清单（全部 `[待验收]`）

### A. 占位清理与 UI
- `[待验收]` 打开项目环境属性面板与帮助菜单“支持的属性类型”，无未实现的“后处理”占位开关或条目
- `[待验收]` 选中摄像机关键帧展开景深卡片：启用开关、焦距（含准星测距与右键重置）、光圈（含右键重置）显示与交互正常，无“景深未实现”过时提示

### B. 景深效果与边缘质量
- `[待验收]` 开启景深并调整焦距与光圈，近景聚焦 / 主体聚焦画面实时变化正常，UI 界面不被模糊
- `[待验收]` 大光圈强模糊下观察画面四条屏幕边缘，无颜色回绕或异常黑边/色带伪影
- `[待验收]` 切换自由编辑模式（释放时间线接管）后，世界画面立即恢复清晰无景深残留

### C. 片段切换与导出一致性
- `[待验收]` 相邻摄像机片段在景深开/关之间切换及来回拖动时间线，状态切换准确且无明显卡顿
- `[待验收]` 离线视频导出（1080p / 4K）包含景深效果，与成片预览一致，导出完成或取消后继续编辑正常

### D. Iris 兼容与资源生命周期
- `[待验收]` 启用 Iris 光影包时景深自动让出并显示提示，关键帧景深参数不丢失；关闭光影包后自动恢复景深
- `[待验收]` 关闭景深超过 3 秒、关闭 Director 界面或切换世界重进后重新开启景深，无崩溃、无黑屏、无异常模糊

---

## 15. 与后续阶段衔接建议

- 本阶段完成后按计划 **停止**，等待审阅与上述真机验收反馈；确认通过后再进入 **Phase 2.10-F.4（特效属性面板、ImGui 栈保护与撤销/剪贴板收口）**。

---

## 16. 交付结论

Phase 2.10-F.3 全部 7 项任务（`F3-01` 至 `F3-07`）已完成开发与全量自动化回归验证（615 套件 / 4,298 用例 / 4,294 通过 / 0 失败 / 4 跳过，`remapJar` 成功，产物 `21.79 MiB`），无越界改动，等待真机验收。
