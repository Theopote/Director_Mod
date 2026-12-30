# Director Mod — Phase 2.10-G.3 交付报告
## 摄像机景深 GPU 性能与显存资源生命周期优化

---

## 1. 优化前基线 HEAD 与前置状态

| 项目 | 值 |
|---|---|
| 阶段 | **Phase 2.10-G.3**（Camera Depth of Field GPU Performance & Resource Lifecycle Optimization） |
| 仓库 | `https://github.com/Theopote/Director_Mod` |
| 分支 | `main` |
| 优化前实际 HEAD | `5807b62cd310490113aab1790ac8fad094a17994`（完整保留 `417f3c9`、`ffc8f72`、`ab65d27` 及近期演员段级贴地与 3D A\* 寻路提交） |
| 前置阶段状态 | Phase 2.10-G.2 真机验收 34/34 全部通过，已标记 **`PASS / SOFT FROZEN`** |
| 本轮结论 | Shader 热路径优化、GPU 资源生命周期防竞态加固、导出异常清理、诊断闭环及全量构建全部通过；**真实 GPU 硬件耗时与驱动显存回收曲线标记为 `PENDING`（待客户端真机实测）** |

---

## 2. 实际景深渲染调用链（`G3-A`）

1. `TimelineCameraController` / `CameraTrackSampler` → 叠加 `WholeContainerCameraShake` → 写入 `CameraRenderOverride`（保存当前帧 `CameraSample` 与 `isTimelineOwner`）。
2. `GameRendererMixin.director$exportRenderTarget`（`@WrapMethod`）包裹 `VideoRenderPipeline.renderWorld(...)`（导出时切至离屏 `OffscreenVideoRenderer` 目标分辨率，普通预览用主帧缓冲）。
3. Minecraft `WorldRenderer.render(...)` 完成世界颜色缓冲与深度缓冲渲染。
4. `GameRendererMixin.director$applyDepthOfField`（`@Inject` after `WorldRenderer.render`）：
   - 先调用 `PointLightRuntime.onWorldRendered()` 与 `VideoRenderPipeline.onGeometryRendered()`；
   - 若 `VideoRenderPipeline.getInstance().auxiliaryPass()` 为 `true`（辅助 Pass），直接跳过；
   - 否则调用 `CameraDepthOfField.render(MinecraftClient.getInstance().getFramebuffer())`。
5. `CameraDepthOfField.render(...)`：
   - 查询 `IrisTerrainCompat.shaderPackInUse()` 与 `CameraRenderOverride`；
   - 经由 `CameraDepthOfFieldLifecycle.evaluateFrame(...)` 决定 `SKIP` / `KEEP_IDLE_AND_SKIP` / `RELEASE_AND_SKIP` / `CREATE_AND_RENDER` / `RESIZE_AND_RENDER` / `REUSE_AND_RENDER`；
   - 按需上传 16 字节 `Lens` UBO（仅参数变化或重建后上传）、执行单次 `copyTextureToTexture`（将主帧缓冲颜色拷贝至 `colorCopy`，避免同时读写同一颜色附件导致未定义反馈循环）、执行全屏三角形 `camera_dof` RenderPass。
6. `GameRendererMixin.director$onRenderWorldTail` → `VideoRenderPipeline.onRenderWorldTail()` 截取最终成片画面（导出时）或继续叠加 ImGui 编辑界面（实时预览时）。

---

## 3. 源码确认的性能热点与生命周期风险

1. **Fragment Shader 逐像素 12-tap 循环重复超越函数与不变量计算（`G3-D`）**：
   - 原 `camera_dof.fsh` 在 `for (int i = 0; i < 12; ++i)` 内对每个模糊像素重复计算 12 次 `sqrt`、12 次 `cos`、12 次 `sin`（合计 **36 次超越函数/模糊像素**），并在每次 `viewDepth(uv)` 内重复计算 `FarPlane - NearPlane`、`NearPlane * FarPlane` 及 `neighbor / distance` 除法。
2. **异步释放任务与新资源创建的生命周期竞态（`G3-E`）**：
   - 原 `CameraDepthOfField.requestCloseOnRenderThread(client)` 直接入队 `client.execute(CameraDepthOfField::close)`；若后台线程（关闭 Director / 工程切换 / 取消导出）入队后、渲染线程执行前已启动新工程或新一轮导出并重建了 DoF 资源，旧异步任务可能误释放新资源。
3. **导出资源释放顺序与异常保护（`G3-F`）**：
   - 原 `VideoRenderPipeline.releaseRenderTargets()` 先调用 `offscreen.close()` 再调用 `CameraDepthOfField.close()` 且无 `try/finally`；若 `offscreen.close()` 抛异常会跳过 `CameraDepthOfField.close()`。
4. **不完整帧缓冲附件防御与工程切换清理（`G3-C` / `G3-E`）**：
   - 原 `CameraDepthOfField.render()` 仅检查了 `getDepthAttachmentView() != null`，未校验 `getColorAttachment()` 与 `getColorAttachmentView()` 非空；工程新建/切换时也未主动触发 DoF 资源释放。
5. **GPU 硬件计时能力边界（`G3-B`）**：
   - Minecraft 1.21.10 Blaze3D 抽象层（`GpuDevice` / `CommandEncoder`）未暴露跨后端异步 GPU Timestamp / Timer Query API；遵循不绕过后端抽象、不调用 `glFinish` 阻塞的原则，本轮接入真实 CPU 提交耗时（`lastCpuSubmitNanos`），并将硬件 GPU 耗时明确标注为 `GPU: N/A`（建议真机配合 RenderDoc / Nsight 实测）。

---

## 4. 修改文件及修改原因

### 生产代码（6 个文件）

| 文件 | 修改内容与原因 |
|---|---|
| `src/main/resources/assets/director/shaders/core/camera_dof.fsh` | 预计算 12-tap Vogel Disk 单位偏移常量表 `VOGEL_OFFSETS[12]`（每模糊像素减少 12 `sqrt` + 12 `cos` + 12 `sin`）；将 `nearTimesFar`、`depthRange`、`invTexSize`、`uvMax`、`invDistance` 全部提升至循环外。保持 12 采样点、全分辨率、模糊半径与视觉语义 100% 不变。 |
| `src/main/java/com/director/client/camera/CameraDepthOfFieldLifecycle.java` | 新增单调递增 `lifecycleEpoch` 与 `matchesEpoch(long)` 防异步释放竞态；`Stats` 补充 `colorCopyCount`、`lastCpuSubmitNanos`、`theoreticalColorCopyBytes`（及 `lastCpuSubmitMillis()` / `theoreticalColorCopyMiB()` 辅助方法）。 |
| `src/main/java/com/director/client/camera/CameraDepthOfField.java` | 校验颜色与深度附件完整非空（`G3-C`）；`requestCloseOnRenderThread` 捕获 `lifecycleEpoch` 并通过 `closeIfEpochUnchanged(targetEpoch)` 防止旧异步任务误删新资源；诊断开启时记录真实 CPU 提交耗时（关闭时零 `System.nanoTime()`）。 |
| `src/main/java/com/director/export/video/VideoRenderPipeline.java` | `releaseRenderTargets()` 改为 `try { CameraDepthOfField.close(); } finally { offscreen.close(); }`，确保异常路径下景深资源必然先于离屏目标释放。 |
| `src/main/java/com/director/ui/panels/TimelinePanel.java` | 在新建/切换工程的 `rebindActorRuntimeAfterReset()` 中调用 `CameraDepthOfField.requestCloseOnRenderThread(...)`，防止旧工程高分辨率 DoF 资源滞留。 |
| `src/main/java/com/director/ui/dialogs/PerformanceDiagnosticsDialog.java` | 展示真实的 DoF 状态、分辨率、单张 RGBA8 理论容量估算（显式标注 `est.`）、`pass / skip / copy / ubo`、CPU 提交耗时（`submit`）及 `GPU: N/A`。 |

### 自动化测试（1 个新增测试套件）

| 文件 | 覆盖范围 |
|---|---|
| `src/test/java/com/director/client/camera/Phase210G3DepthOfFieldLifecycleAndShaderTest.java` | 覆盖 `G3-H` 全部生命周期状态机（禁用/复用/UBO 脏检测/1080p→1440p→4K 调整/3s 空闲边界/Iris 让出与恢复/辅助 Pass 隔离/幂等关闭/异步 epoch 防竞态/导出清理）及 1080p/1440p/4K/8K Shader 数学等价验证。 |

---

## 5. GPU 资源生命周期状态及释放路径（`G3-E` / `G3-F` / `G3-G`）

| 场景 | 实际行为 |
|---|---|
| 首次启用景深 | `CREATE_AND_RENDER`：按需创建 `colorCopy` + `lensBuffer`，`lifecycleEpoch++`，强制上传 `Lens` UBO |
| 同分辨率连续帧 | `REUSE_AND_RENDER`：零重建、零 resize；Lens 参数未变时 0 次 UBO 上传 |
| 1080p ↔ 1440p ↔ 4K 切换 | `RESIZE_AND_RENDER`：`colorCopy.resize(w, h)`，`lifecycleEpoch++`；若 resize 异常则 `catch` 立即 `close()` 清理避免脏状态 |
| 辅助 Pass（阴影/镜像等） | `GameRendererMixin` 与 `evaluateFrame(auxiliaryPass=true)` 双重拦截，绝不创建/调整/释放主 Pass 资源 |
| 景深关闭（< 3.0s / ≥ 3.0s） | 3.0s 宽限期内 `KEEP_IDLE_AND_SKIP`（避免相邻片段反复重建）；满 3.0s 后 `RELEASE_AND_SKIP` 立即释放 |
| Iris 光影包启用 / 关闭 | 启用时立即 `RELEASE_AND_SKIP` 释放独立 DoF 资源（不丢失关键帧参数）；关闭后自动 `CREATE_AND_RENDER` 恢复 |
| 导出结束 / 取消 / 异常 | `VideoRenderPipeline.releaseRenderTargets()` 通过 `try/finally` 先释放 DoF 再释放离屏目标，不触碰 Minecraft 主帧缓冲 |
| 关闭 Director / 切换工程 / 断线 | 通过 `requestCloseOnRenderThread`（带 `lifecycleEpoch` 校验）或渲染线程 `close()` 幂等释放 |

---

## 6. Shader 优化与视觉等价说明（`G3-D`）

- 保持原有 **12-tap Vogel Disk**、**全分辨率输出**、`radius < 0.05` 清晰区早退、`smoothstep(0.05, 0.5, radius)` 混合曲线与 `smoothstep(0.65, 0.98, neighbor / distance)` 前景防渗色权重完全不变。
- `Phase210G3DepthOfFieldLifecycleAndShaderTest.precomputedVogelDiskAndHoistedShaderMathMatchOriginalFormulas()` 在 `1080p / 1440p / 4K / 8K` 四档分辨率下对比优化前后公式：
  - `VOGEL_OFFSETS[12]` 单位偏移最大误差：`1.460e-06`（源于 32-bit `float(i) * 2.399963f` 与双精度预计算常量尾数差异）
  - 最终纹理采样 UV 最大误差：**`0.000e+00`**
  - 线性化深度最大误差：**`0.000e+00`**
  - 无 `NaN` / `Infinity`，视觉完全等价。

---

## 7. 性能诊断指标的真实来源（`G3-H`）

全部来自 `CameraDepthOfFieldLifecycle` 真实生产调用链：
- `allocated / allocatedWidth / allocatedHeight`：真实资源分配状态与尺寸
- `theoreticalColorCopyMiB`：按 `width * height * 4` 计算的**单张 RGBA8 颜色副本理论容量估算**（界面显式标注 `est.`）
- `createCount / resizeCount / releaseCount / renderCount / skipCount / colorCopyCount / uniformUploadCount`：真实操作计数
- `lastCpuSubmitMillis`：仅在 `DirectorPerformanceDiagnostics.get().isEnabled()` 为 `true` 时采集的 CPU 渲染命令提交耗时（关闭时零计时开销）
- `GPU: N/A`：明确标记 Blaze3D 抽象层暂不提供硬件 GPU 计时查询，绝不以 CPU 耗时冒充 GPU 耗时。

---

## 8. 自动化测试及构建结果（`G3-K`）

执行命令：`.\gradlew.bat --no-daemon test remapJar`

| 指标 | 实测结果 |
|---|---|
| 测试套件总数 | **636** |
| 测试用例总数 | **4,413** |
| 通过 | **4,409** |
| 失败 / 错误 | **0 / 0** |
| 跳过 | **4**（既有环境依赖跳过） |
| G.3 新增测试 | **3**（`Phase210G3DepthOfFieldLifecycleAndShaderTest` 3/3 通过） |
| 构建状态与耗时 | **BUILD SUCCESSFUL**（`2m 20s`） |
| 构建产物 | `build/libs/director-1.0.0.jar` — **23,131,921 bytes (22.06 MiB)** |

> 历史跟踪记录：Phase 2.10-G.2 交付报告记录的 `Phase2742C1R1HandoffConcurrencyTest` 偶发并发时序波动在本轮全量构建中未复现（通过），但仍保留至 **Phase 2.10-G.R** 专项多轮压力复测，不直接视为彻底解决。

---

## 9. 实际 GPU 测量结果及环境限制（`G3-I`）

- **当前状态**：**`PENDING`（未在真实 GPU 客户端完成测量）**。
- **环境说明**：本轮构建运行于无头 Gradle JUnit 环境，无可用 OpenGL 渲染上下文，因此**未获取**真实客户端 1080p / 1440p / 4K 的 GPU 景深 Pass 耗时、帧时间中位数/P95 及 4K 导出后驱动级显存回收曲线，**不虚构任何 GPU 性能数据**，暂不将 `G0-R01` / `G0-R02` 标记为完全关闭。
- **建议真机实测步骤**：
  1. 在 Vanilla / Sodium（关闭 Iris 光影包）下分别切换 `1920×1080`、`2560×1440`、`3840×2160`（关闭 VSync 与帧率限制），打开「帮助 → 性能诊断」并配合 RenderDoc 或 NVIDIA Nsight Graphics 抓取单帧，记录 `Director depth of field` GPU Pass 耗时与整体帧时间中位数/P95。
  2. 在同一时间线位置对比关闭景深、轻微景深、强景深与 4K 导出前后，观察诊断面板 `DoF` 释放计数与显卡监控工具中的专用显存变化。

---

## 10. 显存理论容量与真实显存测量的区别

- **Java Heap**：JVM 托管内存，**绝不等于 GPU VRAM**。
- **Director 理论 GPU 资源容量**（`theoreticalColorCopyBytes = width × height × 4`）：仅代表单张未压缩 RGBA8 `colorCopy` 纹理的理论像素容量（1080p `7.91 MiB`、1440p `14.06 MiB`、4K `31.64 MiB`、8K `126.56 MiB`），不含驱动对齐、压缩元数据、管线缓存或 Minecraft 主帧缓冲。
- **真实驱动驻留显存**：调用 `copy.delete()` / `buffer.close()` 仅释放 Director 对 GPU 对象的所有权，操作系统与显卡驱动可能出于内存池复用策略延迟归还专用显存，因此不能仅凭 `releaseCount` 宣称真实 VRAM 已立即下降。

---

## 11. 剩余风险及未解决事项

- **`G0-R01`（高分辨率景深真实 GPU Pass 耗时）**：仍为 `PENDING`，待真机 1080p/1440p/4K 实测确认是否需要进一步优化。
- **`G0-R02`（4K 导出后驱动级真实 VRAM 释放）**：仍为 `PENDING`，待真机显卡监控确认。
- **`Phase2742C1R1HandoffConcurrencyTest` 偶发并发时序波动**：保留至 G.R 多轮并发复测。

---

## 12. 真机验收清单

```text
Phase 2.10-G.3 真机验收清单

A. 景深视觉效果
[未确认] 景深开启及关闭正常
[未确认] 轻微景深效果正常
[未确认] 强景深效果正常
[未确认] 前景、中景及远景模糊关系正确
[未确认] 焦距关键帧连续变化正常
[未确认] 光圈关键帧连续变化正常
[未确认] 焦点边缘无新增光晕或异常色块
[未确认] 镜头震动与景深组合正常

B. 时间线与编辑
[未确认] 正向播放景深正常
[未确认] 暂停后画面稳定
[未确认] 快速拖动时间线无旧画面残留
[未确认] 反向跳转后焦点正确
[未确认] 暂停时修改焦距立即生效
[未确认] 暂停时修改光圈立即生效
[未确认] 切换摄像机片段后景深正确

C. 分辨率与资源生命周期
[未确认] 1080p 景深正常
[未确认] 1440p 景深正常
[未确认] 4K 景深正常
[未确认] 调整窗口尺寸后无黑屏
[未确认] 连续开启关闭景深正常
[未确认] 关闭景深后资源释放指标正常
[未确认] 关闭重开 Director 后景深恢复正常
[未确认] 切换工程及世界无资源状态残留

D. 视频导出
[未确认] 1080p 视频导出景深正常
[未确认] 4K 视频导出景深正常
[未确认] 导出画面与预览视觉一致
[未确认] 导出过程中取消正常
[未确认] 取消导出后预览恢复正常
[未确认] 连续多次导出无异常
[未确认] 4K 导出后普通预览资源尺寸正确

E. 兼容性与性能
[未确认] Vanilla 环境景深正常
[未确认] Sodium 环境景深正常
[未确认] Iris + BSL 启用时 Director 景深正确让出
[未确认] 关闭 Iris 光影包后景深正常恢复
[未确认] 性能诊断指标正常更新
[未确认] 关闭诊断后无明显额外开销
[未确认] 高分辨率场景无明显新增卡顿
[未确认] 演员、灯光及容器动画未受影响
```

---

## 13. Phase 2.10-G.4 建议

待 Phase 2.10-G.3 真机验收通过后，进入 **Phase 2.10-G.4 — Vanilla / Sodium / Iris 多渲染后端兼容性与帧稳定性审查**：
1. 集中验证 Vanilla、Sodium、Iris+BSL 三种环境下动态灯光、景深让出/恢复、虚拟方块交接、Gizmo 与轮廓渲染的兼容性与帧稳态（`G0-R03`）。
2. 在不破坏既有受保护模块的前提下，排查跨后端帧时间尖刺与状态泄漏问题。
