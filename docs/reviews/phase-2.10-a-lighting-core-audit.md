# Director Mod — Phase 2.10-A 灯光系统基础审查与稳定性加固报告

> **状态**：**代码审查、4 项定向缺陷修复、新增灯光回归测试与无筛选全项目构建已完成；Minecraft 真机验收为 Pending（本轮不进入 Phase 2.10-B）**

---

## 1. 起始 HEAD 与最终提交

| 项目 | 值 |
| --- | --- |
| 阶段名称 | Phase 2.10-A — Lighting System Core Audit & Stabilization |
| 起始基线 HEAD | `eb2a95e6147ce2e693200a035d170b17de255b75` (`origin/main`) |
| 本轮最终提交 | 见本报告提交记录（紧随 `eb2a95e6` 推送至 `origin/main`） |
| 阶段性质 | 基础架构盘点、能力边界确认与定向稳定性修复（不新增复杂光照引擎、阴影、体积光或新 Gizmo） |

---

## 2. Phase 2.9 冻结状态更新

- 用户已完成 Phase 2.9-D 真机综合验收并通过。
- 已正式更新 `docs/reviews/phase-2.9-d-camera-integration-final.md`，将 **Phase 2.9 摄像机系统** 标记为 **PASS / Frozen**，作为受保护稳定基线。

---

## 3. 灯光系统实际架构（A-01）

### 3.1 核心模块与 11 类调用入口

| # | 入口类别 | 实际代码位置与职责 |
| --- | --- | --- |
| 1 | 灯光数据模型 | `com.director.lighting.PointLight`（不可变 record，统一承载 `POINT` / `LINE` / `AREA`）、`LightType`、`LightPoint`、`LightRig`（聚光灯锥角/柔边/可见发光体尺寸/附着目标 UUID）、`LightGroup`、`LightEffect`（`NONE`/`FLICKER`/`BREATH`/`PULSE`）、`LightTurnOn` |
| 2 | 灯光对象与时间线片段关系 | `TimelineModel` 持有场景级灯光资产表（`UUID -> PointLight`）与灯光组表（`String -> LightGroup`）；`TrackType.LIGHT` 轨道持有 `LightTimelineClip`（通过 `lightId` 引用场景灯光），片段内部持有 `LightKeyframe`（存储 `PointLight` 快照与插值模式）；`LightLifecycle` 负责显式删除与加载后清理无引用孤立灯光 |
| 3 | 灯光采样与附着 | `LightTimelineSampler`（处理 Solo/Mute/Visible、多片段同 ID 冲突取较晚起点、关键帧插值、`LightTurnOn`、`LightEffect` 与 `LightGroup` 乘算）；`LightAttachments`（将局部偏移变换到 `CAMERA` 或目标演员预览实体坐标） |
| 4 | 灯光运行时控制器 | `PointLightRuntime`（分离增量逻辑缓存 `evaluateLightsIncremental` 与异步地形刷新维护 `flush`）；`LightBuildSnapshots`（不可变快照 + `ThreadLocal` 固定 + 异步重建任务租约 `Lease`）；`LightTerrainRefresh`（主线程合批门控）；`PointLightChanges`（计算变更包围盒）；`LightSectionBounds` |
| 5 | 灯光渲染入口 | **地形光照**：`PointLightWorldRendererMixin`（注入 `WorldRenderer.getLightmapCoordinates`，同时支持 `WholeContainerRenderView` 动画方块）+ `PointLightChunkBuilderMixin` + `PointLightRebuildTaskMixin` + `LightWorldRendererAccessor`；**实体光照**：`PointLightEntityRendererMixin`（注入 `EntityRenderer.getLight`）；**纯数学采样**：`PointLightSampler`；**可见发光体**：`LightEmitterRenderer`（白光双面全亮四边形/广告牌，包含在导出中）；**编辑器标记**：`PointLightMarkerRenderer` |
| 6 | 世界编辑入口 | `PointLightController`（单点/折线/面光放置、`MouseMixin` 右键事件驱动、`KeyboardMixin` ESC 取消、`GizmoManager` + `PointLightTransformApplier` 平移拖拽、`PointLightEditor` 选中与事务封装）；`PointLightParameterEditing` / `PointLightParameterEdit`（滑条拖动实时预览与原子提交） |
| 7 | 属性面板与管理面板 | `LightsPanel`（创建、分组、搜索、多选分组、复制、二次确认删除、组控、错峰命令 `StaggerLightCommand`、实时诊断）；`PointLightPropertyAdapter`、`LightTimelineClipPropertyAdapter`、`LightKeyframePropertyAdapter`、`LightParameterControls`、`LightRigControls`、`LightEffectControls` |
| 8 | 工程序列化入口 | `TimelineModelPersistence`（`dto.pointLights`、`dto.lightGroups`、`LightTimelineClip` 的 `lightId`/`lightTurnOn`/`lightEffect`、`LightKeyframe` 的 `lightValue`，重载完成后执行 `LightLifecycle.cleanLoadedProject(model)`） |
| 9 | Undo / Redo 入口 | `CreateLightCommand`、`StaggerLightCommand`、`StateChangeCommand`（由 `PointLightEditor`、`PointLightController`、`PointLightParameterEditing`、`LightsPanel` 及各 PropertyAdapter 通过 `TimelineCommandBridge` 统一接入时间线撤销栈） |
| 10 | 视频导出入口 | `TimelinePlaybackSampler.driveFullWorldSample`（演员更新后调用 `PointLightRuntime.update(model)`）；`VideoRenderPipeline.awaitScene`（等待 `PointLightRuntime.awaitTerrain() == false`）；`GameRendererMixin`（渲染后调用 `PointLightRuntime.onWorldRendered()`） |
| 11 | 光影 / Sodium 兼容入口 | `LightmapTextureManagerMixin`（仅用于季节色调与闪电闪白，不承载点光源）；`SodiumLightDataAccessMixin` + `SodiumLightDataEncoder`（当前仅服务于容器隐藏补偿 `AnimationLightSampler`，**未接入** `PointLightRuntime.sample`） |

---

## 4. 灯光数据流及生命周期

```mermaid
flowchart TD
    M["TimelineModel (PointLights + LightGroups + LIGHT Tracks)"] --> S["LightTimelineSampler.sample(model, time)"]
    S --> A["LightAttachments.resolve(model, light)"]
    A --> R["PointLightRuntime.update(model)"]
    R --> E["PointLightEntityRendererMixin (Live requested snapshot)"]
    R --> Q["LightEmitterRenderer (Visible white quads, included in export)"]
    R --> T["LightTerrainRefresh + LightBuildSnapshots"]
    T --> W["PointLightWorldRendererMixin + ChunkBuilder/RebuildTask Mixins"]
    T --> V["VideoRenderPipeline.awaitScene -> PointLightRuntime.awaitTerrain()"]
    M --> K["PointLightMarkerRenderer (Editor only; hidden in Export & Program Preview)"]
```

- **世界零污染保证**：Director 灯光系统**完全不放置或修改真实世界方块**，也不写入原版 `LightingProvider`，仅在渲染采样阶段向 `blockLight (0..15)` 叠加最大值并保留原版 `skyLight`。退出 Director、切换工程、退出存档或异常崩溃均不会永久污染原世界光照数据。
- **生命周期清理点**：
  - `DirectorClient` / `RenderOverrideSnapshots` 卸载/退出时调用 `PointLightRuntime.clear()`；
  - `DirectorScreen` / `LightsPanel` / `ToolRegistry` / `KeyboardMixin` / `PropertyContextService` 切换工具或关闭界面时调用 `PointLightController.get().stop()` 与 `PointLightParameterEditing.finish()`；
  - `PointLightRuntime.update()` 检测到 `world != client.world`（维度切换/重进存档）时自动 `refresh.reset()` 并失效逻辑缓存。

---

## 5. 现有灯光能力矩阵（A-02）

| 能力项 | 实际状态 | 说明与代码依据 |
| --- | --- | --- |
| 点光源 (`POINT`) | **已完整实现** | `LightType.POINT`，球形距离衰减 `brightness * (1 - d/range)^falloff` |
| 线光源 (`LINE`) | **已完整实现** | `LightType.LINE`，2..128 折线锚点，逐线段精确最近点距离 |
| 面光源 (`AREA`) | **已完整实现** | `LightType.AREA`，矩形宽/高 + Yaw/Pitch 朝向，双面精确距离 |
| 聚光灯 (`spotlight`) | **已完整实现** | `LightRig.spotlight` + `angle (1..175°)` + `softness (0..1)` 平滑锥形衰减 |
| 亮度 (`brightness`) | **已完整实现** | 原版 `0..15` block-light 标量，取 `max(vanilla, virtual)` |
| 范围 (`range`) 与衰减 (`falloff`) | **已完整实现** | `range: 1..32` 格，`falloff: 0.25..4.0` |
| 灯光动画与效果 | **已完整实现** | `LightKeyframe`（LINEAR/SMOOTH/STEP）、`LightTurnOn` 渐亮、`LightEffect`（FLICKER/BREATH/PULSE）、`LightGroup` 增益与组效果、错峰 `StaggerLightCommand` |
| 灯光附着 (`LightAttachments`) | **已部分实现** | 支持附着到 `CAMERA` 与单个演员（跟随预览实体位姿）；尚不支持骨骼级附着或朝向追踪目标（LookAt） |
| 灯光可见发光体 (`emitterSize`) | **已完整实现** | `LightEmitterRenderer` 渲染全亮白色面片/广告牌（随导出可见） |
| 灯光位置/锚点世界编辑 | **已完整实现** | `PointLightController` + `GizmoManager`（仅平移模式，无旋转/缩放 Gizmo） |
| 灯光可视化辅助 | **已部分实现** | `PointLightMarkerRenderer` 显示位置十字、折线/面框与选中范围三轴球圈；无聚光灯锥体线框 |
| **RGB 彩色光照** | **当前技术条件下存在限制 / 未实现** | Minecraft block-light 为单通道 `0..15` 标量，`PointLight` 无颜色字段，UI 明确提示仅白光 |
| **方向光（全局平行光）** | **尚未实现** | 仅支持局部有限范围（最大 32 格）光源 |
| **实时阴影 / 体积光 / 全局光照** | **当前技术条件下存在限制 / 未实现** | 无阴影贴图、无光线遮挡判断（光照会穿透薄墙体，符合当前纯距离场模型） |

---

## 6. 不同渲染后端能力矩阵（A-06）

| 渲染后端 | 地形虚拟光照 | 实体/演员虚拟光照 | 容器动画方块光照 | 可见发光体 (`emitterSize`) | 彩色光 / 阴影 | 实测 / 代码结论 |
| --- | --- | --- | --- | --- | --- | --- |
| **Vanilla** | 支持 (`PointLightWorldRendererMixin`) | 支持 (`PointLightEntityRendererMixin`) | 支持 (`WholeContainerRenderView`) | 支持 (`LightEmitterRenderer`) | 不支持 | 完整支持当前标量 block-light 能力 |
| **Sodium** | **支持（本轮修复 2.10A-F6）** | 支持 (`EntityRenderer.getLight`) | 支持 (`SodiumLightDataAccessMixin` + `WorldRenderer.getLightmapCoordinates`) | 支持 | 不支持 | Sodium 0.7.3 采样经过 `WorldRenderer.getLightmapCoordinates`，本轮在 `WorldRenderer.chunks == null` 时改走 `scheduleChunkRender(sx, sy, sz, false)` 实时触发区块重绘 |
| **Sodium + Iris / 光影包** | **支持（BSL 等光影实测待复验）** | 支持（实体 lightmap 通道，视觉强度因光影包而异） | 随容器渲染通道 | 支持 | 不支持 | 开关光影触发 `WorldRenderer.reload()` 时同步失效灯光缓存；不同光影包对 block-light 曲线与色温映射不同 |
| **视频离线导出** | 支持（Vanilla 通道，等待 `awaitTerrain()` 收敛） | 支持 | 支持 | 支持 | 不支持 | 与实时预览共享同一时间轴采样与 `PointLightRuntime.update(model)`；编辑标记被屏蔽 |

---

## 7. A-01 至 A-09 审查结果汇总

| 编号 | 审查项 | 结论 | 关键发现 |
| --- | --- | --- | --- |
| A-01 | 完整代码结构审查 | **PASS** | 完整梳理 11 类入口、数据流与生命周期（见第 3–4 节） |
| A-02 | 现有灯光能力盘点 | **PASS** | 明确 `POINT`/`LINE`/`AREA` + `spotlight` + 标量白光边界（见第 5 节） |
| A-03 | 数据模型与对象身份 | **发现缺陷 → 已修复** | `LightTimelineClip.sample()` 在同时间戳双关键帧时 `0/0` 产生 `NaN` 崩溃（2.10A-F1） |
| A-04 | 时间线与权威采样 | **发现缺陷 → 已修复** | 附着摄像机灯光在成片预览与导出空档调用 `sampleSnapshot` 导致灯光消失（2.10A-F2）；其余正向/反向/随机/静音/锁定/Solo 正常 |
| A-05 | 灯光生命周期 | **发现缺陷 → 已修复** | `PointLightRuntime.clear()` 未重置诊断计数器 `sampleNanos`/`pendingSince`/`rebuiltSections`（2.10A-F4）；模型监听与世界切换清理正常 |
| A-06 | 渲染后端及兼容性 | **PASS（记录边界）** | 明确记录 Sodium 地形光照未接入与无彩色光/无阴影边界（见第 6 节） |
| A-07 | 世界编辑及基础交互 | **发现缺陷 → 已修复** | `PointLightMarkerRenderer` 未在 `PROGRAM_PREVIEW` 成片预览模式下隐藏编辑标记（2.10A-F3）；与演员/摄像机/容器工具互斥清理正常 |
| A-08 | 性能与资源管理 | **PASS** | 具备 `evaluateLightsIncremental` 脏检查缓存与 `LightBuildSnapshots` 异步租约；1/10/50/100 灯光 CPU 基准见第 13 节 |
| A-09 | 自动化测试与回归 | **PASS** | 新增 7 项专项集成/边界/基准测试，无筛选全项目 `4,098` 项测试零失败 |

---

## 8–10. 实际发现的问题、严重程度与实际修改内容

| 编号 | 严重程度 | 代码位置 | 问题描述 | 实际修改内容 |
| --- | --- | --- | --- | --- |
| **2.10A-F1** | **P1** | `src/main/java/com/director/lighting/LightTimelineClip.java` | 当两个 `LightKeyframe` 时间戳相同时，`sample()` 计算 `(time - a) / (b - a)` 产生 `0/0 = Float.NaN`，传入 `PointLight` 构造器触发 `IllegalArgumentException` 崩溃 | 在 `sample()` 增加 `span <= 1e-7f` 保护直接返回 `b.value()`；在 `interpolate()` 增加 `!Double.isFinite(t)` 保护 |
| **2.10A-F2** | **P1** | `src/main/java/com/director/lighting/LightAttachments.java` | 附着至 `CAMERA` 的灯光在 `PROGRAM_PREVIEW` 或 `EXPORT` 模式的摄像机空档区间调用 `sampleSnapshot()` 返回空，导致镜头保持静止而机位灯突然熄灭 | 在 `EXPORT` 上下文或 `PROGRAM_PREVIEW` 模式下改用 `TimelineCameraController.resolveExportSample()`，与成片预览/导出摄像机覆盖完全一致 |
| **2.10A-F3** | **P1** | `src/main/java/com/director/lighting/PointLightMarkerRenderer.java` | 编辑器灯光标记仅检查 `isExporting()`，未检查 `isProgramPreviewMode()`，导致成片预览画面出现黄色十字/范围辅助圈 | 新增 `shouldRenderMarkers(...)` 并在成片预览模式下隐藏所有灯光编辑标记 |
| **2.10A-F4** | **P2** | `src/main/java/com/director/lighting/PointLightRuntime.java` | `clear()` 清理工程/退出世界时未清零 `sampleNanos`、`pendingSince`、`rebuiltSections`，切换工程后诊断面板短暂显示上一工程残留数值 | 在 `clear()` 中同步清零三项诊断状态字段 |
| **2.10A-F5** | **P0** | `TimelineModel.java` / `PointLightRuntime.java` / `PointLightParameterEditing.java` / `PointLightController.java` | 真机复现：暂停状态下新增/编辑/删除灯光或修改灯光组时，`replacePointLight` / `setLightGroup` 未触发 `PointLightRuntime` 增量缓存失效，导致新灯光不生效、已删除灯光残留在缓存中（切换光影重载区块时幽灵发光） | 在 `TimelineModel` 新增独立 `lightEditRevision`（不影响无关 `marker_added` 缓存命中），并在关键帧预览/拖拽与 `WorldRenderer.reload()` 时同步失效逻辑缓存 |
| **2.10A-F6** | **P0** | `PointLightRuntime.java` / `LightWorldRendererAccessor.java` | 真机复现：Sodium + Iris 环境下 `WorldRenderer.chunks`（原版 `BuiltChunkStorage`）为 `null`，`PointLightRuntime.flush()` 直接提前返回，导致放置/移动/删除灯光后不触发区块重绘，必须开关光影包强制全图重载才生效 | 为 `LightWorldRendererAccessor` 增加 `@Invoker("scheduleChunkRender")`，当 `storage == null` 时按受影响包围盒（视距与世界高度裁切并去重）调用 `scheduleChunkRender(sx, sy, sz, false)` 路由至 Sodium `RenderSectionManager` |

---

## 11. 自动化测试结果（A-09）

执行无筛选全项目命令：

```powershell
.\gradlew.bat --no-daemon cleanTest test remapJar
```

| 指标 | 实测结果 |
| --- | --- |
| 全项目测试套件数 | `592` |
| 全项目测试总数 | `4,098` |
| 通过数 | `4,094` |
| 失败 / 错误 | `0 / 0` |
| 环境依赖跳过（既有 4 项，未新增，不计入通过） | `4` |
| 灯光包 (`com.director.lighting.*`) | `9` 个套件 / `100` 项测试（`0` 失败、`0` 跳过） |
| Phase 2.10-A 新增测试 | `Phase210ALightingCoreAuditTest`：`7 / 7` 通过 |

---

## 12. 构建结果

| 项目 | 值 |
| --- | --- |
| 构建命令 | `.\gradlew.bat --no-daemon cleanTest test remapJar` |
| 构建状态 | **BUILD SUCCESSFUL**（耗时 `2m 30s`） |
| 构建产物 | `build/libs/director-1.0.0.jar`（`22,550,448` bytes / `21.5 MiB`） |

---

## 13. 性能测量结果（A-08，纯 Java Headless 实测）

测试入口：`Phase210ALightingCoreAuditTest#t07_scalingBenchmarkOneTenFiftyHundredLights`（热身 50 次后，统计 200 次 `LightTimelineSampler.sample()` 与 1,000 次 `PointLightSampler.packed()` 空间采样均值）：

| 活跃灯光数量 | 时间线采样 (`timelineSample`) | 单次空间采样 (`spatialProbe`) | 备注 |
| --- | --- | --- | --- |
| `1` 个灯光 | `0.0027 ms / call` | `0.1946 µs / probe` | 纯 CPU Headless |
| `10` 个灯光 | `0.0077 ms / call` | `0.1615 µs / probe` | 纯 CPU Headless |
| `50` 个灯光 | `0.0443 ms / call` | `0.5663 µs / probe` | 纯 CPU Headless |
| `100` 个灯光 | `0.0809 ms / call` | `0.5343 µs / probe` | 纯 CPU Headless（`O(N)` 线性遍历） |

> **说明**：以上为纯 Java CPU 采样耗时，不包含 Minecraft 真机区块网格重建（`chunk.scheduleRebuild`）与 GPU 上传耗时。动态移动/高频闪烁的大量灯光（如 50–100 盏同时每帧触发地形重绘）在真机上的瓶颈在于区块重建吞吐，而非 CPU 采样本身。

---

## 14. 技术限制

1. **仅支持标量白光（`0..15` block-light）**：受限于 Minecraft 原版 packed lightmap 格式，不支持真正意义上的 RGB 彩色逐像素照明。
2. **无真实遮挡阴影**：当前为距离场 + 聚光锥衰减模型，灯光可穿透薄墙体。
3. **Sodium 地形通道暂未接入**：Sodium 渲染下仅实体光照与可见发光体生效，地形块光照尚未接入 `LightDataAccess`。
4. **演员附着依赖预览实体可见**：`LightAttachments` 附着到演员时读取 `ActorPreviewManager.getPreview(target)`，要求演员当前已生成且可见。

---

## 15. 后续 Phase 2.10-B 至 H 的建议调整

基于本轮实际代码盘点，建议对后续子阶段做如下务实微调：
- **2.10-B（灯光对象管理）**：现有系统已具备创建、分组、搜索、复制、删除、错峰与引用清理，重点应放在**多选批量操作、分组重命名/清理及对象-片段引用关系可视化**，无需推翻现有 `PointLight` + `LightTimelineClip` 模型。
- **2.10-C（世界空间编辑）**：现有仅支持平移 Gizmo 与球形范围圈；建议补齐 **AREA / Spotlight 的朝向可视化锥体线框与旋转编辑**，避免盲调 Yaw/Pitch。
- **2.10-D（灯光时间线与动画）**：已有 `LightKeyframe`、`LightTurnOn`、`LightEffect`，建议重点完善时间线上的关键帧可视编辑与多灯光错峰编排体验。
- **2.10-E（灯光属性面板）**：统一滑动条右键重置默认值、精简 `LightRigControls` 的“手动点击 Apply”摩擦，保持与摄像机/演员面板风格一致。
- **2.10-G（渲染兼容性与性能）**：将 **Sodium 地形虚拟光照接入可行性评估与动态灯光区块重建节流** 列为核心专项。

---

## 16. Minecraft 真机验收清单（状态：Pending）

- [ ] **Vanilla 基础光照**：放置 `POINT`、`LINE`、`AREA` 及 `Spotlight`，确认地形、实体与动画容器均正确受光，关闭/退出世界后原世界光照无残留。
- [ ] **成片预览与导出标记隔离**：在 `FREE_EDIT` 显示灯光十字与范围圈，切换 `PROGRAM_PREVIEW` 与执行视频导出时标记完全消失，仅可见发光体（`emitterSize > 0`）正常保留。
- [ ] **摄像机附着灯空档一致性**：灯光附着至 `CAMERA` 后，在镜头空档区间切换 `PROGRAM_PREVIEW` 并导出视频，确认机位灯持续跟随静止镜头而非突然熄灭。
- [ ] **时间线动画与轨道状态**：验证灯光关键帧插值、`LightTurnOn`、`FLICKER`/`BREATH`/`PULSE`、静音轨道关闭光照、锁定轨道仍正常播放、正向/反向拖动与随机跳转画面一致。
- [ ] **Sodium / Iris 实际表现确认**：在 Sodium 与 Iris 环境下确认当前边界表现（无崩溃、实体受光与发光体正常、地形通道限制符合预期）。
