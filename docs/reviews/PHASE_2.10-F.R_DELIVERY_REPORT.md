# Director Mod — Phase 2.10-F.R 视觉特效综合回归与冻结审查报告

> **阶段名称**：Phase 2.10-F.R — 视觉特效综合集成与回归（Visual Effects Integration & Regression）  
> **审查范围**：`FR-A`（完整运行时调用链）、`FR-B`（时间线采样与跳转）、`FR-C`（逐方块与整体容器特效组合）、`FR-D`（`a09b02a7` 时间参数补充审查 `FR-01..FR-04`）、`FR-E`（摄像机/镜头震动/景深）、`FR-F`（演员/灯光/环境协同）、`FR-G`（工程保存与生命周期）、`FR-H`（视频导出回归）、`FR-I`（F.0 原始审查问题逐项关闭矩阵）  
> **状态**：综合代码审查、最小化缺陷修复、全量自动化测试与 `remapJar` 构建完成；真机 40 秒综合创作验收 **待验收**

---

## 1. 基准提交

| 项目 | 信息 |
| --- | --- |
| 阶段基线 Commit | `a09b02a70bd76a2b56e427db5f58cbd423f8dcfe`（含 F.1 `11a90f24`、F.2 `ba126b32`、右键重置 `aea30754`、F.3 `505ed972`、景深对数插值 `3f7f7942`、F.4 `60c4a837` 与 `INSTANT` 百分比编辑修复 `a09b02a7`） |
| 目标分支 | `main` |
| 本轮收口 Commit | 见本报告提交记录（仅包含第 6 节所列 F.R 文件及对应语言 hunk；工作区中无关体素/方块库改动均未触碰、未暂存） |

---

## 2. 综合审查范围

本轮面向已独立验收或基本验收的 F.1–F.4 全部模块执行跨模块集成审查，涵盖：
- **逐方块 6 种视觉特效**（`DustBurst`、`FlashWhite`、`GlowPulse`、`ImpactRipple`、`MagicFlare`、`MotionTrail`）与 **6 套预设**；
- **整体容器 3 类特效**（扬尘/冲击波、3D 体素碎屑 `WholeContainerVoxelDebris`、联动镜头震动 `WholeContainerCameraShake`）；
- **共享粒子预算与事件游标**（`BlockParticleBudget`、`PerBlockEffectTrigger`、`EffectRuntimeGate`、`WholeContainerEffectCursor`）；
- **后处理景深与资源生命周期**（`CameraDepthOfField`、`CameraDepthOfFieldLifecycle`、`camera_dof.{vsh,fsh}`）；
- **属性编辑安全、剪贴板与生命周期**（`ClipEffectEditOperations`、`TimelineClipEditSession`、`TimelineClipPropertyUi`、`EffectClipboardManager`）。

---

## 3. 完整运行时调用链（`FR-A`）

```text
[时间线权威时钟 / 离线导出帧时钟]
  ├── 容器动画求值 (TimelineClipBlockController / BlockAnimationEngine)
  │     ├── 逐方块模式:
  │     │     Phase过滤(ENTER/EXIT/BOTH) -> endNorm = clamp(startNorm + durNorm, 0, 1)
  │     │     ├── ONE_SHOT: PerBlockEffectTrigger.crossed() + EffectRuntimeGate(scope, pos, uuid)
  │     │     └── CONTINUOUS: !isFinished && tRaw ∈ [startNorm, endNorm]
  │     │     -> EffectPositionResolver(世界/虚拟方块位置) -> IBlockEffect.render() -> BlockParticleBudget.acquire()
  │     └── 整体容器模式:
  │           ├── 粒子/冲击波: WholeContainerEffectCursor.crosses(triggerTime) -> BlockParticleBudget
  │           ├── 3D 碎屑: WholeContainerVoxelDebris.sample(...) [纯时间确定性，上限 MAX_SHARDS=72]
  │           └── 镜头震动: WholeContainerCameraShake.apply(source, baseSample, time) [纯时间叠加，不改关键帧]
  ├── 演员事件特效 (ActorRuntimeController -> ActorAnimationEventEffects)
  │     └── 粒子共享 BlockParticleBudget；镜头抖动经 ActorCameraShakeSampler 叠加
  ├── 世界渲染 (WorldRenderer.render)
  │     └── 虚拟方块、3D 碎屑、点光源与粒子渲染（辅助 Pass 跳过特效预算与景深）
  ├── 摄像机与景深 (GameRendererMixin.director$applyDepthOfField)
  │     └── CameraTrackSampler(对数焦距/光圈) -> WholeContainerCameraShake/ActorCameraShake -> CameraDepthOfField.render() [Iris 激活自动让出并立即释放显存]
  └── 输出分支
        ├── 离线视频导出: VideoRenderPipeline.onRenderWorldTail() 抓取含景深世界画面（不含 ImGui 与 Gizmo）
        └── 实时编辑预览: ImGui 编辑器界面叠加在世界画面之上，不受景深模糊影响
```

**调用链审查结论**：
1. 同一逻辑事件在暂停重绘、拖动或倒退时不重复触发（`PerBlockEffectTrigger` + `WholeContainerEffectCursor`）；
2. 辅助渲染 Pass 严格跳过 `CameraDepthOfField`（`GameRendererMixin.java:92`）且不消耗 `BlockParticleBudget`（`exportAuxiliaryPass == true` 直接返回 `false`）；
3. 已停用特效（`!inst.isEnabled()`）在 `BlockAnimationEngine.java:547` 直接跳过；
4. 片段结束后 `CONTINUOUS` 特效在 `isFinished` 时停止，允许末段 `ONE_SHOT` 触地触发；
5. 运行时采样零修改工程数据（`ClipAnimationConfig` / `CameraKeyframe` 全程只读）。

---

## 4. F.0 审查问题逐项关闭矩阵（`FR-I`）

| 原始编号 | 级别 | 所属阶段 | 修复提交 | 当前代码证据 | 自动化测试证据 | 真机验收状态 | 最终结论 |
| --- | --- | --- | --- | --- | --- | --- | --- |
| **F0-P1-01** | P1 | F.2 | `46c90d2c`, `ba126b32` | `EffectUIHelper` 修复 `UITheme$DarkTheme` 反射；`TimelineClipPropertyUi.renderEffectParams` 原生渲染全部 6 种特效参数 | `Phase210F2BlockEffectsTest` | 基本通过，待 F.R 复验 | **已解决，等待真机复验** |
| **F0-P1-02** | P1 | F.4 | `60c4a837` | `TimelineClipPropertyAdapter`、`EraseTimelineClipPropertyAdapter`、`TimelineClipPropertyUi` 全部 ImGui 栈补齐局部 `try/finally` | 代码级全量审查 + `Phase210F4EffectEditingSafetyTest` | 基本通过，待 F.R 复验 | **已解决，等待真机复验** |
| **F0-P1-03** | P1 | F.2 | `46c90d2c`, `ba126b32` | `EffectPositionResolver` 对空中光效跟随 `snapshot.getTransform()`，落地类保留接触面基准 | `Phase210F2BlockEffectsTest` | 基本通过，待 F.R 复验 | **已解决，等待真机复验** |
| **F0-P1-04** | P1 | F.1 | `11a90f24` | `BlockParticleBudget` 区分实时 50ms 墙钟窗口与离线导出隔离的 50ms 模拟时间窗口，辅助 Pass 零消耗 | `BlockParticleBudgetTest`、`Phase210FRVisualEffectsIntegrationTest` | 已通过（F.1） | **已解决** |
| **F0-P2-01** | P2 | F.3 | `505ed972` | 删除未实现的 `PostProcessingPropertyAdapter` 及其注册、环境面板死复选框与菜单/语言占位 | `Phase210F3DepthOfFieldTest` | 基本通过（F.3） | **已解决** |
| **F0-P2-02** | P2 | F.1 | `11a90f24` | 修复 `SceneObjectPickController` 多机位切点拾取与动画灯光片段外 Gizmo 边界 | `SceneObjectPickControllerTest` | 已通过（F.1） | **已解决** |
| **F0-P2-03** | P2 | F.2 | `46c90d2c`, `ba126b32` | 6 种特效统一按 `(pos, t, EffectInstance UUID)` 确定性去相关随机并清理热路径警告日志 | `Phase210F2BlockEffectsTest` | 基本通过，待 F.R 复验 | **已解决，等待真机复验** |
| **F0-P2-04** | P2 | F.4 | `60c4a837` | `ClipEffectEditOperations` 原子 Undo 事务 + 非空列表预设替换与清空内联确认条 | `Phase210F4EffectEditingSafetyTest` | 基本通过，待 F.R 复验 | **已解决，等待真机复验** |
| **F0-P3-01** | P3 | F.4 | `60c4a837` | `EffectClipboardManager.clear()` 接入 `timeline_reset`、`project_restored`、`forceDeactivateDirectorMode`、`cleanupSessionOnDisconnect` | `Phase210F4EffectEditingSafetyTest`、`Phase210FRVisualEffectsIntegrationTest` | 基本通过，待 F.R 复验 | **已解决，等待真机复验** |
| **F0-P3-02** | P3 | F.3 | `505ed972` | 删除 `en_us.json` / `zh_cn.json` 中过期的 `gui.director.camera.dof_unsupported` | `Phase210F3DepthOfFieldTest` | 基本通过（F.3） | **已解决** |
| **F0-R01** | 风险 | F.3 / G | — | 4K/8K 导出下单 Pass 12-tap 景深 GPU 帧率开销 | 无头环境无法测真实 GPU FPS | 未实测 | **延期至 G（性能实测）** |
| **F0-R02** | 风险 | F.3 / G | `505ed972` | `CameraDepthOfFieldLifecycle` 已实现按需创建、3 秒空闲释放、Iris/关界面/断连/导出结束立即释放 | `Phase210F3DepthOfFieldTest` | 基本通过，真实 VRAM 待实测 | **已解决（VRAM 实测留至 G）** |
| **F0-R03** | 风险 | F.4 | `60c4a837` | 轨道锁定与 fail-closed 视频导出双层防护（UI 禁用 + `ClipEffectEditOperations` / `TimelineClipEditSession` 后端拦截） | `Phase210F4EffectEditingSafetyTest` | 基本通过，待 F.R 复验 | **已解决，等待真机复验** |
| **F0-R04** | 风险 | F.2 / G | `ba126b32` | 大型容器（>5,000 方块）多 `CONTINUOUS` 特效 CPU 迭代与粒子预算满载后的早退开销 | 无头环境未测真机 5,000+ 方块 FPS | 未实测 | **延期至 G（性能实测）** |

---

## 5. 本轮实际发现的问题（`FR-01` 至 `FR-04`）

经对最新提交 `a09b02a7` 与 `BlockAnimationEngine` 的逐行核查，确认 3 项小范围 UI/精度/边界显示问题并已完成最小化修复，另 1 项已完成契约核实：

| 编号 | 级别 | 实际发现 | 处理结果 |
| --- | --- | --- | --- |
| **FR-01** | P3 | 百分比模式（`INSTANT` 或窗口 `<= 0.005s`）下，滑条标签与 Tooltip 仍复用 `effects.start_seconds` / `effects.duration_seconds`（显示“(秒)”） | **已修复**：新增 `start_percent`、`start_percent_tooltip`、`duration_percent`、`duration_percent_tooltip` 中英文词条，单位与说明与百分比模式一致 |
| **FR-02** | P3 | 极短有效时间窗口（`0.005s < animLen < 0.1s`）滑条使用 `%.3fs`，但卡片标题 `formatEffectTimingSummary` 仍为 `%.2f-%.2fs` | **已修复**：`formatEffectTimingSummary` 在 `animLen < 0.1f` 时同步采用 `%.3f-%.3fs` |
| **FR-03** | P2 | `startOffset + duration > 1.0` 时，`BlockAnimationEngine` 运行时将 `endNorm` 钳制到 `1.0f`，但秒数模式下卡片标题与时间摘要未钳制导致显示超出 `animLen`（如 `0.80-1.30s`） | **已修复**：秒数模式与百分比模式统一使用 `endNorm = min(1.0f, startNorm + durNorm)`，标题、摘要、预览条与运行时完全一致 |
| **FR-04** | P2 | 核实 `INSTANT` 模式下 `BlockAnimationEngine` 行为：方块无持续单块动画窗口（`isFinished=true` 时跳过 `CONTINUOUS`，`ONE_SHOT` 仅在阈值穿越时触发） | **已核实并在 Tooltip 明确说明**：保留归一化参数以便切换带时长动画模式时自动生效，不假定 `INSTANT` 具备持续动画窗口 |

---

## 6. 实际修改文件及原因

1. `src/main/java/com/director/ui/properties/adapters/TimelineClipPropertyUi.java` — 修复 `FR-01`（百分比模式使用百分比标签与提示）、`FR-02`（极短窗口 3 位小数标题一致）与 `FR-03`（秒数模式终点钳制对齐运行时 `endNorm`）
2. `src/main/resources/assets/director/lang/en_us.json` — 新增 4 条百分比模式英文词条（仅暂存 F.R hunk）
3. `src/main/resources/assets/director/lang/zh_cn.json` — 新增 4 条百分比模式中文词条（仅暂存 F.R hunk）
4. **[新增]** `src/test/java/com/director/ui/properties/adapters/Phase210FRVisualEffectsIntegrationTest.java` — 新增 4 项跨模块组合与生命周期回归测试
5. **[新增]** `docs/reviews/PHASE_2.10-F.R_DELIVERY_REPORT.md` — 本 16 节综合审查与交付报告

---

## 7. 时间参数补充审查（`FR-D`）

- **时间窗口覆盖**：`INSTANT` → `0f`（百分比模式）、`<= 0.005s` → `0f`（百分比模式）、`(0.005s, 0.1s)` → 3 位小数秒数、`>= 0.1s` → 2 位小数秒数；`NaN` / `Infinity` / 负数均安全回退，无除零风险。
- **边界对齐**：`startOffset = 0`、`startOffset = 1`、`duration = 0`（继承全长 `1.0`）、`startOffset + duration > 1`（终点钳制至 `1.0`）全部与 `BlockAnimationEngine` 一致。
- **模式切换数据保持**：`INSTANT` ↔ `FALL_DOWN` 切换时，`startOffset`、`duration` 与实例 `UUID` 完整保持且不产生意外 Dirty。

---

## 8. 多模块组合回归（`FR-B / C / E / F`）

- **多容器并行**：容器 A（逐方块 Dust + Glow + Trail）与容器 B（整体容器 Shockwave + 3D 碎屑 + 镜头震动）独立配置与采样，互不干扰。
- **摄像机、震动与景深**：`CameraTrackSampler` 对数焦距/光圈插值与 `WholeContainerCameraShake.apply` 叠加验证通过——震动仅叠加瞬时位姿偏移，不破坏 `fov`、`nearPlane`、`farPlane`、`depthOfFieldEnabled`、`focusDistance`、`aperture`，且绝不修改原始 `CameraKeyframe`。
- **确定性边界区分**：
  - 可确定性采样的场景状态：容器几何变换、3D 体素碎屑位姿、镜头震动偏移、景深光学参数、体素与天气采样；
  - 可确定性触发的瞬时事件：`PerBlockEffectTrigger`、`WholeContainerEffectCursor`、`BlockParticleBudget` 导出窗口；
  - 原版粒子自然生命周期：由 Minecraft 客户端粒子引擎驱动，不虚假宣称反向拖动可逐像素重建已发射的原版粒子。

---

## 9. 工程生命周期回归（`FR-G`）

- 自动化验证覆盖：保存工程 A（含逐方块预设 + 整体容器三类特效 + 摄像机景深）→ 切换至空白工程 B（`resetInMemoryToDefaults`，自动清空剪贴板与 Undo 历史）→ 重新加载工程 A（所有特效类型、参数、启用态、整体容器开关完整恢复）→ 退出世界断连清理（`cleanupSessionOnDisconnect` 清理剪贴板、挂起编辑会话与运行时缓存）→ `CameraDepthOfFieldLifecycle` 释放与幂等关闭。

---

## 10. 视频导出回归（`FR-H`）

- 自动化验证覆盖：`BlockParticleBudget` 离线导出会话与实时预览彻底隔离，按 50ms 模拟时间窗口推进且辅助 Pass 零消耗；导出结束清理会话无状态泄漏；导出期间 `ClipEffectEditOperations`（fail-closed）阻止所有特效编辑；`VideoRenderPipeline.releaseRenderTargets()` 同步释放景深高分辨率 GPU 缓存。
- **诚实说明**：真实 GPU 像素级成片对比（1080p/4K、Vanilla/Sodium/Iris+BSL）无法在无头 JUnit 环境中执行，已完整列入第 15 节真机综合验收清单。

---

## 11. 自动化测试结果（本次全量实测）

执行命令：`.\gradlew.bat --no-daemon test remapJar`

| 指标 | F.4 主交付基线（`60c4a837`） | 本次实测（F.R） | 变化 |
| --- | --- | --- | --- |
| 测试套件数（XML 统计） | 616 | **617** | +1（新增 `Phase210FRVisualEffectsIntegrationTest`） |
| 总测试数 | 4,305 | **4,310** | +5（含 `a09b02a7` +1 与 F.R +4） |
| 通过数 | 4,301 | **4,306** | +5 |
| 失败 / 错误数 | 0 / 0 | **0 / 0** | 0 |
| 跳过数 | 4 | **4** | 0（既有环境依赖跳过） |
| F.R 专项套件结果 | — | **4 / 4 通过** | 0 失败、0 跳过 |

---

## 12. 全量构建结果

| 项目 | 数值 |
| --- | --- |
| 构建命令 | `.\gradlew.bat --no-daemon test remapJar` |
| 构建状态与耗时 | **BUILD SUCCESSFUL（2m 20s）** |
| 产物路径 | `build/libs/director-1.0.0.jar` |
| 精确字节大小 | `22,863,125 bytes` |
| MiB 大小 | `21.80 MiB` |

---

## 13. 未解决问题及测试限制

- **无头环境限制**：本轮未在真实 OpenGL / Minecraft 客户端下执行像素级导出对比、真实 GPU FPS/VRAM 测量、Sodium / Iris+BSL 实机画面检查以及 ImGui 真实鼠标交互验证。
- **无新增 P0/P1 缺陷**；所有 F.0 代码级缺陷（`P1-01..04`、`P2-01..04`、`P3-01..02`）均已修复并通过自动化回归。

---

## 14. Phase 2.10-G 性能优化候选清单

供下一阶段（Phase 2.10-G 渲染兼容性与性能专项）作为实测输入，本轮未提前实施：
1. **`F0-R01` 景深高分辨率性能实测**：在 1080p / 4K 实时预览与视频导出下实测 `CameraDepthOfField` 单 Pass 12-tap 与全屏颜色拷贝耗时；
2. **`F0-R02` 景深显存实测**：使用渲染诊断工具验证 4K 导出结束及关闭景深 3 秒后 `colorCopy` VRAM 实际回收情况；
3. **`F0-R04` 大规模容器粒子热路径评估**：实测 >5,000 方块容器同时开启 3+ `CONTINUOUS` 特效在预算耗尽后的 CPU 空转开销与按块早退优化空间；
4. **`DR-R03` 大规模演员绑定灯光性能**：延续自 Phase 2.10-E.R 记录的 60+ 演员绑定灯光场景性能基线测量。

---

## 15. 真机综合验收清单（40 秒综合创作工程，全部 `[待验收]`）

### A. 40 秒综合工程协同（建筑生成 + 演员 + 灯光 + 景深 + 昼夜）
- `[待验收]` 0–12s：Dolly 镜头下容器 A 逐方块建造（扬尘 + 辉光 + 运动拖尾），粒子紧跟虚拟方块，无错位
- `[待验收]` 12–27s：Orbit 镜头下容器 B 整体建造（3D 碎屑 + 扬尘/冲击波 + 镜头震动）与演员移动、白天→黄昏变化同步正常
- `[待验收]` 27–40s：Custom 镜头下夜间灯光演出 + 景深焦距平滑过渡（无跳变）+ 容器 B 拆除，收尾无残留震动或异常残影

### B. 时间线跳转与时间参数（含 `FR-01..04`）
- `[待验收]` 正放、暂停/恢复、正向/反向拖动、快速跨片段跳转与循环播放无重复爆发、无错位震动、无意外 Dirty
- `[待验收]` `INSTANT` 模式下特效时间参数显示百分比单位与正确提示；切回普通动画模式后恢复秒数且原归一化值不丢失
- `[待验收]` 极短动画窗口（`< 0.1s`）卡片标题与滑条均显示 3 位小数；`开始 + 持续 > 100%` 时标题与摘要终点对齐窗口上限

### C. 工程生命周期与渲染兼容
- `[待验收]` 保存重开、工程 A→B→A 切换、新建工程、关闭重开 Director、切换存档后无特效游标/剪贴板/景深残留
- `[待验收]` Vanilla、Sodium、Sodium + Iris（关光影 / 开 BSL 光影）下特效与景深让位/恢复表现正常
- `[待验收]` 编辑 UI（ImGui）始终清晰不被景深模糊，世界 Gizmo 与辅助线不进入成片

### D. 视频导出一致性
- `[待验收]` 40 秒综合工程 1080p 与 4K 离线导出成功，成片与预览一致，连续两次导出与取消重导均正常，导出结束可继续编辑

---

## 16. 是否满足视觉特效系统冻结条件

- **代码与自动化回归层面**：**满足** — F.0 全部 10 项确认缺陷（4 P1 / 4 P2 / 2 P3）及 F.R 发现的 3 项补充细节均已修复；全量 **617 套件 / 4,310 测试 / 4,306 通过 / 0 失败 / 4 跳过**，`remapJar` 成功（`21.80 MiB`）；所有受保护冻结模块零破坏。
- **最终冻结前提**：需等待用户完成上方第 15 节 **真机综合验收** 后再正式将 **Phase 2.10-F（视觉特效系统）** 标记为 `PASS / FROZEN`，随后进入 Phase 2.10-G。本轮按约定在此停止，不自行进入 Phase 2.10-G。
