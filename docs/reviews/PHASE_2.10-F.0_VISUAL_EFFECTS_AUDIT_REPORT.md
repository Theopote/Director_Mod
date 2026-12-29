# Director_Mod — Phase 2.10-F.0 视觉特效系统全面代码审查报告

> **阶段**：Phase 2.10-F.0 — 视觉特效系统全面代码审查（纯代码审查 + 自动化基线确认，**零生产代码修改**）
> **状态**：**`AUDIT COMPLETE / PENDING REVIEW`**（审查完成，提交至 GitHub 等待评审确认后再进入 Phase 2.10-F.1）
> **前序冻结记录**：Phase 2.10-E.R 真机验收 **22 / 22（100%）**通过，已更新 `docs/reviews/PHASE_2.10-E.R_DELIVERY_REPORT.md` 为 **`PASS / FROZEN`**（灯光系统 A–E.R 正式冻结；Phase 2.10 总体继续推进 F / G / H）。

---

## 1. 审查摘要

Director 的视觉特效分布在五个既有子系统中，而非单一独立框架：**方块/容器动画粒子特效**（6 种实现 + 6 套预设）、**演员动作事件特效**（粒子/音效/镜头抖动）、**体素图形特效**（10 种入退场 + 材质/流动动画）、**环境/天气/季节视觉特效**（天空/云/雾色调与确定性闪电），以及 **GPU 景深后处理**（`CameraDepthOfField`）。

本轮审查确认：**核心特效运行时、时间游标与渲染交接机制整体健壮，无需新建特效框架**；但存在 **4 项高优先级 P1 缺陷**、**4 项 P2 体验/边界问题**与 **2 项 P3 清理项**，其中最突出的是：
1. **`EffectUIHelper` 反射查找 `UITheme.DarkTheme` 失败**，导致 6 种方块特效的独立参数滑条在属性面板中**完全不显示**（`F0-P1-01`）；
2. **6 种方块特效中有 5 种忽略虚拟方块变换矩阵**，在方块仍在空中运动时将粒子刷在空的最终网格位（`F0-P1-03`）；
3. **`BlockParticleBudget` 按真实挂钟 `System.nanoTime()` 限流**，离线视频导出时粒子量随单帧渲染耗时漂移，破坏预览与导出一致性（`F0-P1-04`）；
4. **`PostProcessingPropertyAdapter` 为完全未接线的孤儿占位适配器**，而真正已实现的 GPU 后处理仅有 `CameraDepthOfField`（`F0-P2-01`）。

---

## 2. 仓库基准提交

| 项目 | 值 |
| --- | --- |
| 当前分支 | `main` |
| 基准 Commit SHA | `23a488b8de984876675206aff97a36345ac895ea` |
| 基准说明 | 含 Phase 2.10-E.R 冻结基线（`78c360e`）、片段配色优化（`85f4620`）及通用场景对象选择工具（`b36525d`、`23a488b`） |
| 工作区保护 | 审查期间零生产代码修改；用户本地未提交的体素与方块库改动未触碰、未暂存 |

---

## 3. 视觉特效系统架构及调用链

```text
[时间线播放 / 离线导出]
  ├── 容器片段 (BlockAnimationEngine)
  │     ├── 单方块模式: PerBlockEffectTrigger.crossed() + EffectRuntimeGate -> BlockEffectRegistry -> IBlockEffect.render() -> BlockParticleBudget.acquire()
  │     └── 整体容器模式: WholeContainerEffectCursor.crosses() -> BlockEffectRegistry -> IBlockEffect.render()
  ├── 演员片段 (ActorRuntimeController)
  │     └── EntityActionEvent -> ActorAnimationEventEffects.dispatch() (SPAWN_PARTICLE 走 BlockParticleBudget; CAMERA_SHAKE 经 decorate() 叠加相机)
  ├── 体素片段 (VoxelClip / VoxelRenderer)
  │     └── VoxelEffects.frame() & paintAt() (纯函数无状态采样，直接驱动体素几何与材质)
  ├── 天气/季节/时间 (ClientWorld Mixins)
  │     └── WeatherEffectSampler (纯函数确定性闪电/云相位) + ClientWorldSkyEffects + ClientWorldTintEffects
  └── 摄像机景深后处理 (GameRendererMixin.director$applyDepthOfField)
        └── WorldRenderer.render() 之后 -> CameraDepthOfField.render(mainFramebuffer) [Iris 开启时自动让位] -> VideoRenderPipeline 截帧 -> ImGui 渲染
```

---

## 4. 完整特效资产清单（F0-01）

| 特效名称 / 类型 | 所属模块 | 触发方式 | 可编辑参数（默认值） | UI 入口 | 时间线支持 | 持久化 | 预览 | 导出 | Sodium / Iris 兼容 | 实现状态与已知问题 |
| --- | --- | --- | --- | --- | --- | --- | --- | --- | --- | --- |
| **DustBurst（落地烟尘）** | `core/animation/effect/impl` | `ONE_SHOT` / `CONTINUOUS` | `intensity`(1.0), `radius`(0.6) | `TimelineClipPropertyUi`（**参数区失效**） | 支持（归一化偏移/时长/阶段） | JSON 完整 | 支持 | 支持 | 兼容（原版粒子） | **部分失效**：`F0-P1-01` 导致 UI 无参数控件；`F0-P1-03` 忽略变换矩阵 |
| **FlashWhite（闪白高光）** | `core/animation/effect/impl` | `ONE_SHOT` / `CONTINUOUS` | `intensity`(1.0) | 同上（**参数区失效**） | 支持 | JSON 完整 | 支持 | 支持 | 兼容（`CRIT` 粒子） | **部分失效**：同上（UI 参数隐藏 + 网格坐标偏移） |
| **GlowPulse（脉冲发光）** | `core/animation/effect/impl` | `ONE_SHOT` / `CONTINUOUS` | `intensity`(0.6), `radius`(0.45), `pulseCount`(2), `cloud`(false) | 同上（**参数区失效**） | 支持 | JSON 完整 | 支持 | 支持 | 兼容（`TOTEM`+`CLOUD` 粒子） | **部分失效**：同上 |
| **ImpactRipple（落地涟漪）** | `core/animation/effect/impl` | `ONE_SHOT` / `CONTINUOUS` | `radius`(0.8), `intensity`(1.0), `heightOffset`(0.05) | 同上（**参数区失效**） | 支持 | JSON 完整 | 支持 | 支持 | 兼容（`CLOUD` 粒子） | **部分失效**：同上，且未用位置+时间确定性种子（用调用方 `Random`） |
| **MagicFlare（魔法光焰）** | `core/animation/effect/impl` | `ONE_SHOT` / `CONTINUOUS` | `intensity`(0.6), `radius`(0.5), `height`(0.45), `spinSpeed`(1.2) | 同上（**参数区失效**） | 支持 | JSON 完整 | 支持 | 支持 | 兼容（`ENCHANT` 粒子） | **部分失效**：同上 |
| **MotionTrail（位移尾迹）** | `core/animation/effect/impl` | `CONTINUOUS` | `intensity`(1.0), `density`(1.0) | 同上（**参数区失效**） | 支持 | JSON 完整 | 支持 | 支持 | 兼容（`ELECTRIC_SPARK`+`ASH`） | 唯一正确使用 `snapshot.getTransform()` 跟随虚拟方块；但受 `F0-P1-01` 影响 UI 无参数 |
| **NullBlockEffect** | `core/animation/effect/impl` | 空对象兜底 | 无 | 无 | N/A | N/A | N/A | N/A | 兼容 | 正常（防 NPE 兜底） |
| **6 套方块特效预设**（ConstructionDust / EarthRise / HeavyImpact / HolySummon / MagicSummon / SciFiAssemble） | `core/animation/effect/preset` | 一键写入 `ClipAnimationConfig` | 预设内置组合 | `TimelineClipPropertyUi` 预设库 | 支持 | 复用 `EffectInstance` | 支持 | 支持 | 兼容 | 可用，但 `applyTo` 直接清空/覆盖现有特效无确认且与 Undo 事务需核实 |
| **演员动作特效**（粒子/音效/镜头抖动） | `actor/runtime/ActorAnimationEventEffects` | 演员动作事件触发 + 镜头抖动时间采样 | `particle/count/spread/speed`, `soundId/pitch/volume`, `duration/intensity/frequency` | 演员动作事件面板 | 支持（绑定源确定性采样） | JSON 完整 | 支持 | 支持 | 兼容 | **可用且成熟**（粒子走 `BlockParticleBudget`；导出屏蔽实况音效、抖动确定性采样） |
| **体素图形特效**（10 种入退场 + Morph + Paint/Flow） | `core/voxel/VoxelEffects` | 纯 clip-local 时间求值 | `entrance/exit`（类型/时长/距离/反向）, `seed`, `morph`, `paint`, `flow` | `VoxelPropertyAdapter` | 完整时间线求值 | JSON 完整 | 支持 | 支持 | 兼容 | **可用且成熟**（纯函数无状态，正反向拖动/导出完全确定性） |
| **天空/云/雾与天气特效** | `ClientWorldSkyEffects`, `ClientWorldTintEffects`, `WeatherEffectSampler` | 纯时间函数采样 | 时间/天气/季节轨道关键帧 | 对应轨道属性面板 | 完整关键帧插值 | JSON 完整 | 支持 | 支持 | 兼容（部分光影接管天空/雾） | **可用且成熟**（`WeatherEffectSampler` 闪电与云相位为纯确定性函数） |
| **摄像机景深（DoF）** | `client/camera/CameraDepthOfField` + `camera_dof.{vsh,fsh}` | `GameRendererMixin` 世界渲染后全屏单 Pass | `dofEnabled`, `focusDistance`, `aperture`, `nearPlane`, `farPlane` | `CameraKeyframePropertyAdapter` | 支持关键帧插值 | JSON 完整 | 支持 | 支持 | **Iris 开启时自动停用并提示** | **可用**；单 Pass 12 采样 Vogel Disk 模糊；`gui.director.camera.dof_unsupported` 旧词条残留（`F0-P3-02`） |
| **后处理适配器（ToneMap / Bloom / SSAO / SSR）** | `ui/properties/adapters/PostProcessingPropertyAdapter` | **无任何运行时触发** | 反射探测 10+ 字段 | 注册为 `"PostProcessing"` 但**无任何选中入口** | 无 | 无 | 无 | 无 | N/A | **废弃/孤儿占位代码**（`F0-P2-01`） |
| **特效剪贴板** | `ui/util/EffectClipboardManager` | UI 复制/粘贴按钮 | 深拷贝 `EffectInstance` | `TimelineClipPropertyUi` | N/A | 仅会话内存 | N/A | N/A | N/A | 可用；未在切换工程/关闭 Director 时清空（`F0-P3-01`） |

---

## 5. 时间线与运行时审查（F0-02）

- **持续型纯时间求值特效**（`VoxelEffects`、`WeatherEffectSampler`、`ClientWorldSkyEffects`、`ClientWorldTintEffects`、`CameraDepthOfField`、`ActorCameraShakeSampler`）：均严格基于当前时间 `t` 无状态求值，正向播放、暂停、反向拖动、任意跳转与重复采样结果完全确定性。
- **瞬时事件型粒子特效**（`PerBlockEffectTrigger`、`WholeContainerEffectCursor`、`ActorAnimationEventEffects`）：
  - `WholeContainerEffectCursor` 正确区分前进帧、循环窗口、暂停与拖动（拖动和倒退时 `shouldClearEffects(true)`，不重放爆裂）；
  - `PerBlockEffectTrigger.crossed()` 正确处理跳帧穿越与倒回重武装；
  - `BlockAnimationEngine` 已在 `isFinished` 时正确停止 `CONTINUOUS` 特效，并允许末段 `ONE_SHOT` 落地触发。
- **发现的问题**：`BlockParticleBudget`（`F0-P1-04`）采用墙钟 50ms 窗口，导致离线视频导出期间不同渲染耗时下粒子触发次数不稳定，无法保证导出与实时预览一致。

---

## 6. 方块及容器特效审查（F0-03）

- **已验证良好机制**（保持冻结，禁止重构）：
  - 建造（`ENTER`）与拆除（`EXIT`）阶段过滤在 `BlockAnimationEngine.java:555-566` 逻辑清晰；
  - 粒子特效完全在渲染侧独立派发，不干涉 `HandoffWindowManager` 与虚拟/真实方块渲染交接；
  - `BlockParticleBudget.nextEmitter(remaining)` 在波次爆发时按剩余发射器均分预算，防止大型容器瞬间卡死。
- **确认缺陷**：
  1. **`F0-P1-01`**：`EffectUIHelper` 初始化恒失败，全部 6 种方块特效的参数 UI 不可见。
  2. **`F0-P1-03`**：除 `MotionTrailEffect` 外，其余 5 种特效均在 `snapshot.getPos()` 生成粒子而非 `snapshot.getTransform()` 变换后的虚拟方块位置（对于 `FlashWhite`、`GlowPulse`、`MagicFlare` 等在运动中触发的特效会导致粒子与方块明显错位）。
  3. **`F0-P2-03`**：`DustBurstEffect` 等在每个方块每帧调用 `new Random(seed)` 并在热路径中执行 `LOGGER.debug`/`LOGGER.warn`，且 `ImpactRippleEffect` 与其余 5 种特效的随机种子策略不统一。

---

## 7. 后处理系统审查（F0-04）

- **真实存在的唯一后处理**：`CameraDepthOfField`（`camera_dof.vsh` + `camera_dof.fsh`），挂载于 `GameRendererMixin.director$applyDepthOfField()`（`L89-95`）：
  - **执行时机正确**：位于 `WorldRenderer.render()` 之后、`VideoRenderPipeline.onRenderWorldTail()`（导出截帧）与 ImGui HUD 渲染之前，因此**不会模糊 ImGui**，且**实时预览与视频导出共享同一套 DoF Pass 与参数**；
  - **辅助渲染边界**：在 `VideoRenderPipeline.auxiliaryPass()` 时已正确跳过；
  - **Iris 兼容**：`CameraDepthOfField.isBlockedByIrisShader()` 在光影包启用时安全让位，并在 `CameraKeyframePropertyAdapter` 显示警告提示；
  - **GPU 资源释放**：`DirectorClient.java:219` 已在客户端退出/重载时调用 `CameraDepthOfField.close()` 释放 `SimpleFramebuffer` 与 `GpuBuffer`。
- **不存在的后处理**：色调映射（ACES/Reinhard/Filmic）、曝光、对比度、饱和度、Bloom、SSAO、SSR、暗角、屏幕闪光均**无任何着色器或渲染管线实现**。`PostProcessingPropertyAdapter` 与 `ProjectEnvironmentPropertyAdapter.java:295` 的相关反射代码属于历史残留占位（`F0-P2-01`）。

---

## 8. UI 与创作体验审查（F0-05）

- **最严重体验阻塞（`F0-P1-01`）**：用户在容器片段属性面板展开任意已添加方块特效时，看到“特效参数”小标题但下方为空白，无法调整强度、半径、脉冲次数等核心参数。
- **ImGui 栈安全缺口（`F0-P1-02`）**：`TimelineClipPropertyUi.java:1895-2045` 的预设列表 `beginChild/endChild`、`beginDisabled/endDisabled` 以及特效列表循环的 `pushID/popID`、`treeNodeEx/treePop` 均未使用 `try/finally` 保护。
- **无 Undo 风险（`F0-P2-04`）**：`TimelineClipPropertyUi.java:1873`（清空所有特效）、`1883`（粘贴特效）、`1902`（应用预设）直接原地修改 `config.getEffects()`，是否全部纳入上层 `ClipPropertyAdapter` 的原子撤销快照及 Dirty 标记需在 F.4 核实加固。

---

## 9. 性能及生命周期审查（F0-06）

- **`BlockParticleBudget` 覆盖范围**：覆盖全部 6 种 `IBlockEffect` 以及 `ActorAnimationEventEffects.spawnParticles()`（上限 2048 粒子/50ms），使用 `WeakReference<Object>` 跟踪 `ClientWorld` 切换自动清零，无内存泄漏。
- **`EffectRuntimeGate` 生命周期**：`BlockAnimationEngine.clearEffectStates()` 在切换工程/清理时清空静态 `STATES` 表。
- **GPU 资源生命周期**：`CameraDepthOfField` 仅持有 1 个 `SimpleFramebuffer`（按视口尺寸自动 resize）和 1 个 16 字节 `GpuBuffer`（参数未变时不重复上传），在 `DirectorClient` 退出时调用 `close()` 释放；但**在切换至 Iris 光影或长期禁用 DoF 时不会主动回收 `colorCopy` 显存**（`F0-R02`，低风险待确认）。

---

## 10. 工程数据及编辑安全审查（F0-07）

- `EffectInstance` 参数通过 `EffectUIUtils.getFloat/getInt/getBoolean` 统一钳制合法区间并对非法/非有限值安全回退默认值，旧工程缺少特效字段时默认空列表，兼容安全。
- `EffectInstance.copy()` 深拷贝参数 `Map` 并分配新 UUID，复制片段与剪贴板粘贴均不共享可变引用。
- 仍需在 F.4 核实：容器片段所在轨道锁定或视频导出进行中时，`TimelineClipPropertyUi` 的特效清空/粘贴/应用预设按钮是否 100% 受禁用与后端拦截保护（`F0-R03`）。

---

## 11. 最新场景选择工具回归审查（F0-08：`b36525d`、`23a488b`）

对 `SceneObjectSelectTool`、`SceneObjectPickController`、`ToolbarPanel`、`ToolRegistry`、`PointLightController` 与 `ActorSelectionHub` 进行了有限范围源码审查：

- **良好实现**：
  - Gizmo 悬停/拖拽最高优先（`gm.isHot() || gm.isDraggingHandle()`），导出/放置/瞄准/UI 悬停期间不抢占输入；
  - `pickVisibleVoxelClip` 遵守轨道可见/静音/Solo 与时间区间；
  - `pickVisibleCameraPath` 遵守 `CameraPathRenderer.isEnabled()` 与 `!isProgramPreviewMode()`；
  - `SceneObjectPickControllerTest` 6/6 全部通过。
- **发现的边界问题（`F0-P2-02`）**：
  1. `SceneObjectPickController.pickVisibleCameraPath()`（`L317`）对每个 `CameraPathClip` 调用 `camCtrl.resolveExportSample(t)`，当存在多机位切点重定向到另一条摄像机轨道时，采样位置来自切点目标轨道而非当前遍历的 `clip`，可能误选错误片段；
  2. `PointLightController.selectFromWorld()`（`L174-184`）在播放头位于已打帧灯光片段外部时选中该 `LightTimelineClip`，属性面板按 E.1 规则正确进入 `ANIMATED_CLIP_OUTSIDE` 禁用状态，但同时仍调用 `attach(target)` 挂载世界 Gizmo（需真机确认拖拽是否被 `beginDrag` 拦截及视觉体验是否一致）；
  3. 默认工具改为 `SCENE_SELECT_TOOL_ID` 符合用户需求，但意味着首次打开 Director 需手动按 `1`/`V` 切到方块选择工具，需纳入真机回归核对。

---

## 12. P0–P3 问题汇总

> 严格区分**已证实源码缺陷**与**尚未复现的潜在风险**。

### 已确认问题列表

| 编号 | 级别 | 文件路径与行号 | 相关方法 | 代码证据 | 触发条件 | 实际影响 | 建议修改方向 | 回归风险 | 推荐阶段 |
| --- | --- | --- | --- | --- | --- | --- | --- | --- | --- |
| **F0-P1-01** | **P1** | `core/animation/effect/ui/EffectUIHelper.java:29` | `initialize()` | `uiThemeClass.getField("DarkTheme")` 对嵌套类 `UITheme.DarkTheme` 必抛 `NoSuchFieldException`，导致 `initialized` 恒为 `false` | 选中任意带方块特效的容器片段并展开特效节点 | **全部 6 种方块特效的参数滑条彻底不可见** | 改为 `Class.forName("com.director.ui.theme.UITheme$DarkTheme")` 或直接将 UI 渲染移至 `ui` 包适配器（消除每帧反射） | 低（纯 UI 修复） | **F.2 / F.4** |
| **F0-P1-02** | **P1** | `ui/properties/adapters/TimelineClipPropertyUi.java:1895-2045` | 特效库与特效列表渲染 | `beginChild/endChild`、`beginDisabled/endDisabled`、`pushID/popID`、`treeNodeEx/treePop` 均无 `try/finally` | 特效 UI 渲染途中发生异常或提前分支返回 | 可能导致 ImGui 栈失衡崩溃 | 统一按 ImGui 契约补齐 `try/finally` 栈保护 | 低 | **F.4** |
| **F0-P1-03** | **P1** | `core/animation/effect/impl/{DustBurst,FlashWhite,GlowPulse,ImpactRipple,MagicFlare}Effect.java` | `render()` | 均直接使用 `snapshot.getPos()` 生成粒子，未像 `MotionTrailEffect.java:49-58` 那样通过 `snapshot.getTransform()` 计算虚拟方块中心 | 运动中（下落/升起/飞入）的方块触发闪白/脉冲/魔法光焰 | 粒子刷在空的最终网格位而非运动中的方块上，视觉明显错位 | 抽离公共 `EffectPositionResolver`：落地类（Dust/Ripple）保留地面基准或可选跟随，空中光效（Flash/Glow/Magic）跟随 `snapshot.getTransform()` | 中（需验证不干扰交接） | **F.2** |
| **F0-P1-04** | **P1** | `core/animation/effect/BlockParticleBudget.java:14` | `acquire(ClientWorld)` | 使用墙钟 `System.nanoTime() / 50_000_000L` 重置 2048 粒子窗口 | 离线视频导出（单帧渲染 >50ms 或快于 20fps） | 导出粒子密度与实时预览不一致、且随机器性能波动 | 导出上下文按帧推进预算窗口（或基于时间线帧序号），实时预览保持 50ms 墙钟窗口 | 低 | **F.1** |
| **F0-P2-01** | **P2** | `ui/properties/adapters/PostProcessingPropertyAdapter.java`；`PropertyAdapterBootstrap.java:283`；`ProjectEnvironmentPropertyAdapter.java:295` | 整类 / 引导注册 | 注册了 `"PostProcessing"` 反射适配器，但仓库无对应模型与 ToneMap/Bloom/SSAO/SSR 渲染管线 | 维护与排查后处理功能时 | 误导开发者与审查，且含 400+ 行死代码与硬编码中文 | 在 F.3 明确清理或隔离未实现占位，聚焦完善真实存在的 `CameraDepthOfField` | 极低 | **F.3** |
| **F0-P2-02** | **P2** | `ui/tools/SceneObjectPickController.java:317`；`ui/lighting/PointLightController.java:174-184` | `pickVisibleCameraPath()`, `selectFromWorld()` | 多机位切点下 `resolveExportSample(t)` 可能返回非当前 `clip` 位姿；有帧灯光片段外选中时仍挂载 Gizmo | 多机位切点场景点选路径，或播放头在动画灯片段外点选灯光 | 边缘场景拾取目标偏差或 Gizmo 交互预期不一致 | 改为按单片段采样或校验样本归属；片段外只高亮不误导拖拽 | 低 | **F.1** |
| **F0-P2-03** | **P2** | `core/animation/effect/impl/ImpactRippleEffect.java:53-68`；`DustBurstEffect.java:80-86` | `render()` | `ImpactRippleEffect` 未与其他 5 种特效统一确定性种子逻辑；`DustBurstEffect` 在粒子为 0 时热路径打 `LOGGER.warn` | 大型容器高频触发特效 | 涟漪随机性不一致 + 日志刷屏风险 | 统一使用 `pos.asLong() ^ (long)(t * 1_000_000L)` 确定性随机并降级热路径日志 | 极低 | **F.2** |
| **F0-P2-04** | **P2** | `ui/properties/adapters/TimelineClipPropertyUi.java:1873,1883,1902` | 清空/粘贴/应用预设 | 按钮直接调用 `config.getEffects().clear()` / `preset.applyTo(config)` 无二次确认 | 用户误点“清空全部”或切换预设覆盖已有手工调参 | 容易意外丢失多个已配置特效 | 补充统一撤销事务核查与覆盖确认/提示 | 低 | **F.4** |
| **F0-P3-01** | **P3** | `ui/util/EffectClipboardManager.java:15` | 静态字段 `copiedEffect` | 切换工程或关闭 Director 时未主动清空 | 跨工程操作 | 低风险（已深拷贝，不污染原工程） | 在工程切换/关闭清理钩子中按需重置 | 极低 | **F.4** |
| **F0-P3-02** | **P3** | `lang/zh_cn.json:473`, `lang/en_us.json:473` | 词条 `gui.director.camera.dof_unsupported` | 仍写着“当前版本尚未实现景深渲染”，但 `CameraDepthOfField` 已实装 | 查阅语言文件或误引用该词条 | 与实际已实现功能矛盾 | 核查无引用后移除或更新说明 | 极低 | **F.3** |

### 潜在风险列表（尚未证实为已复现缺陷）
- **`F0-R01`**：`CameraDepthOfField` 在高分辨率（4K）视频导出时单 Pass 12 采样与全屏纹理拷贝的帧率开销（归属 F.3 / G 阶段实测）。
- **`F0-R02`**：开启 Iris 或长期关闭 DoF 后，`CameraDepthOfField.colorCopy` 显存仅在退出客户端时释放，未在停用时按需回收。
- **`F0-R03`**：需在 F.4 逐项核实容器轨道锁定与导出期间，特效库预设/粘贴/清空按钮是否全部受禁用及后端保护。
- **`F0-R04`**：大型容器（>5,000 方块）同时启用 3+ 种 `CONTINUOUS` 粒子特效时，虽有 2048 粒子预算保护，但每方块 `new Random()` 与空跑循环的 CPU 开销需在 F.2 / G 阶段实测评估。

---

## 13. 自动化测试及构建结果（F0-09，本轮实测）

| 执行项 | 命令 | 实际结果 |
| --- | --- | --- |
| **视觉特效 + 场景选择专项基线** | `.\gradlew.bat --no-daemon test --tests "com.director.core.animation.effect.*" ...`（11 套件） | **11 套件、46 / 46 通过**（失败 0、错误 0、跳过 0，耗时 8s） |
| **全量项目测试 + `remapJar`** | `.\gradlew.bat --no-daemon test remapJar` | **`BUILD SUCCESSFUL in 2m 12s`**；**612 套件、4,250 总测试、4,246 通过、0 失败、0 错误、4 既有环境依赖跳过**（1 项 Windows 符号链接权限 + 3 项本地 FFmpeg 编码器依赖） |
| **构建产物** | `build/libs/director-1.0.0.jar` | `22,796,481` 字节（约 `21.74 MiB`） |
| **基准 Commit SHA** | — | `23a488b8de984876675206aff97a36345ac895ea` |

专项 11 套件实测明细：
- `BlockEffectRegistryTest`: 1/1 (`0.002s`)
- `BlockParticleBudgetTest`: 6/6 (`0.005s`)
- `EffectDefaultContractTest`: 1/1 (`0.002s`)
- `LandingEffectPresetTest`: 2/2 (`0.208s`)
- `PerBlockEffectTriggerTest`: 3/3 (`0.002s`)
- `PerBlockEffectPlaybackTest`: 3/3 (`0.006s`)
- `WholeContainerEffectCursorTest`: 10/10 (`0.006s`)
- `VoxelEffectsTest`: 5/5 (`0.347s`)
- `ActorAnimationEventEffectsTest`: 7/7 (`0.065s`)
- `BlockEffectExportDiagnosticsTest`: 2/2 (`0.005s`)
- `SceneObjectPickControllerTest`: 6/6 (`0.057s`)

**缺失的关键测试覆盖**：
1. `EffectUIHelper` 可用性测试（此前因未测，导致 `NoSuchFieldException` 长期未被发现）；
2. 离线导出模式下 `BlockParticleBudget` 帧级确定性测试；
3. 方块特效跟随虚拟方块 `Transform` 坐标的测试；
4. `CameraDepthOfField` 开关/Iris 让位/多片段边界条件回归测试。

---

## 14. 建议的 Phase 2.10-F.1 至 F.R 实施路线

基于上述实测发现，建议精简、聚焦地推进 F 阶段（不新建框架、不盲目扩展未实现后处理）：

| 子阶段 | 建议范围 | 对应问题 |
| --- | --- | --- |
| **Phase 2.10-F.1** | 特效运行时确定性与边界收口：`BlockParticleBudget` 导出帧级窗口化 + `SceneObjectPickController` 多机位路径采样与片段外灯光边界修复 | `F0-P1-04`, `F0-P2-02` |
| **Phase 2.10-F.2** | 方块与容器特效专项：修复 `EffectUIHelper` 让 6 种特效参数恢复可见、补齐空中特效虚拟方块坐标跟随、统一确定性随机与清理热路径日志 | `F0-P1-01`, `F0-P1-03`, `F0-P2-03` |
| **Phase 2.10-F.3** | 后处理专项：清理/隔离孤儿占位 `PostProcessingPropertyAdapter` 与过期 `dof_unsupported` 词条，完善 `CameraDepthOfField` 边界条件与显存按需释放评估 | `F0-P2-01`, `F0-P3-02`, `F0-R02` |
| **Phase 2.10-F.4** | 特效属性 UI 与编辑安全：为 `TimelineClipPropertyUi` 特效区补齐 `try/finally` ImGui 栈保护、核实轨道锁/导出拦截与清空/预设撤销确认、清理 `EffectClipboardManager` 生命周期 | `F0-P1-02`, `F0-P2-04`, `F0-P3-01`, `F0-R03` |
| **Phase 2.10-F.R** | 视觉特效综合创作真机验收（建造/拆除特效 + 演员事件特效 + 体素特效 + 景深 + 天气/季节 + 导出一致性） | 综合收口 |

---

## 15. 需要保持冻结的系统及风险边界

以下已验收系统在 Phase 2.10-F 全程保持 **FROZEN**，禁止主动重构：
- **灯光系统（Phase 2.10-A 至 E.R）**；
- **摄像机底层采样、成片预览与路径编辑（Phase 2.9）**；
- **演员系统（Phase 2.8）**；
- **方块建造/拆除核心引擎与渲染交接（`HandoffWindowManager`、Sodium/Iris 兼容层）**；
- **体素图形特效（`VoxelEffects`）与天气确定性采样（`WeatherEffectSampler`）**；
- **视频导出管线与工程序列化格式**。
