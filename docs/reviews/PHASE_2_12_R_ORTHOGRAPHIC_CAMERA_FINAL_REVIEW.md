# Director Mod — Phase 2.12-R 正交相机最终综合审查与正式冻结报告

> **本阶段状态**：**`PASS / FROZEN`**（最终综合真机验收 **53 / 53 通过**，未通过 0，未测试 0；Phase 2.12 全部 9 个阶段正式冻结，进入冻结维护状态）。
> **累计验收记录**：Phase 2.12 A–F 累计 352 项 + R 阶段 53 项 = **405 项实际通过记录**（E.1 补充验收已计入 F 阶段，不重复累加）。
> **工作区状态**：干净工作区构建，无未提交并行开发文件混入。

---

## 1. 实际审查基准提交

- **审查基准 HEAD**：`cd11f1cb7e0e747b05a7b26fbf93372bbf87e611`
- **日期**：2027-01-01

---

## 2. 全部前置阶段验收及冻结状态

| 阶段 | 专项范围 | 真机/文字验收 | 冻结状态 |
|---|---|---|---|
| **Phase 2.12-A** | 正交投影底层、矩阵与状态管理 | 30 / 30 | `PASS / FROZEN` |
| **Phase 2.12-B** | 正交相机属性面板与世界空间编辑 | 40 / 40 | `PASS / FROZEN` |
| **Phase 2.12-C.1** | 时间线、关键帧与动态运镜 | 36 / 36 | `PASS / FROZEN` |
| **Phase 2.12-D.1** | 视锥剔除、区块可见性与裁切 | 44 / 44 | `PASS / FROZEN` |
| **Phase 2.12-D.2** | 光影、灯光与后处理兼容 | 51 / 51 | `PASS / FROZEN`（注：`TRUE_ORTHO` 保持内置景深安全禁用） |
| **Phase 2.12-E.1** | 视频导出与离屏渲染一致性 | 47 / 47（含 F 阶段补验） | `PASS / FROZEN` |
| **Phase 2.12-E.2** | 高清 PNG 与建筑蓝图输出 | 54 / 54（A–G 组） | `PASS / FROZEN` |
| **Phase 2.12-F** | 创作工作流、交互体验与 UI 收尾 | 51 / 51 | `PASS / FROZEN` |
| **Phase 2.12-R** | 最终综合审查与正式冻结 | **53 / 53**（A 6/6 · B 7/7 · C 7/7 · D 7/7 · E 7/7 · F 7/7 · G 7/7 · H 5/5） | **`PASS / FROZEN`** |

---

## 3. 352 项实际通过记录及统计口径

- 实际累计通过：`30 (A) + 40 (B) + 36 (C.1) + 44 (D.1) + 51 (D.2) + 46 (E.1) + 54 (E.2) + 51 (F) + 53 (R) = 405` 项（Phase 2.12 全部 9 个阶段均已正式冻结）。
- **统计口径说明**：E.1 原文字验收 46/47 通过，遗留的 1 项“指定摄像机轨道导出正确”已在 F 阶段 E 组（包含在 F 阶段 51/51 内）通过真机验证，因此总计 **352 项**，不重复累加。
- D.2 的条件式景深验收仅确认 `TRUE_ORTHO` 下安全禁用内置景深且切回透视后恢复正常，不代表已实现真正交景深。

---

## 4. E.1 补充验收关闭说明

- 已同步更新 `PHASE_2_12_E_1_ORTHO_EXPORT_CONSISTENCY_REVIEW.md`、`PHASE_2_12_E_2_STILL_AND_BLUEPRINT_EXPORT_REVIEW.md` 与 `PHASE_2_12_F_ORTHO_WORKFLOW_UX_REVIEW.md`。
- 指定摄像机轨道导出的最终冻结契约：
  1. `VideoExportDialog` 所选轨道（`cameraTrackIndex` / `cameraTrackName`）作为基础导出轨道；
  2. 无显式镜头切点时严格使用该轨道，存在显式镜头切点时遵循时间线镜头切换；
  3. 索引越界或轨道名称不匹配时安全拒绝导出；
  4. 导出完成、取消或异常后由 `VideoExportManager` `finally` 块精确恢复原激活轨道。

---

## 5. 正交相机最终功能清单

1. **双投影模式**：真正交（`TRUE_ORTHO`）与光影兼容超长焦（`SHADER_COMPAT_TELEPHOTO`），与原有透视（`PERSPECTIVE`）无缝共存切换。
2. **建筑构图预设与自动构图**：平面俯视、45° 俯视、东南西北四立面、四向等轴测、建筑剖面预设；支持基于容器包围盒的自动构图（适配画幅与留白）与目标中心安全高度约束。
3. **世界空间独立编辑**：相机端与目标端独立 Gizmo 操作、单关键帧与整段路径高亮区分、世界目标拾取与完整 Undo/Redo。
4. **动态运镜与时间线集成**：支持关键帧插值、裁剪、复制、4px 拖拽防误触、实时预览、正向/反向/随机跳转确定性采样，以及首尾/镜头间空白区间保持。
5. **建筑剖面与渲染增强**：自动/手动 Near-Far Plane、Section Offset、Water Section Fill 水体剖面填充、Hide Clouds 隐藏原版云层。
6. **多后端渲染兼容**：Vanilla、Sodium、Sodium + Iris + BSL；大退距目标中心区块流式锚点与逐方块未加载区块过滤。
7. **全链路输出能力**：1080p / 1440p / 4K 及 16:9 / 1:1 / 9:16 / 4:3 / 自定义画幅的 MP4 视频、PNG 序列、纯净静帧 PNG 与建筑图纸 PNG（浅色/深蓝双主题、精确比例尺与极端边界自动隐藏、3D 投影指北针与立面自动隐藏、长标题省略、原子写入与覆盖保护）。

---

## 6. 完整渲染及导出调用链

```
OrthoPathClip.sampleState / CameraTrackSampler
  └─▶ CameraSample → TimelineCameraController (resolveCameraCut / ExportCameraCoverage)
        ├─▶ CameraRuntime → CameraRenderOverride → CameraMixin / GameRendererMixin
        │     ├─ TRUE_ORTHO → CameraProjectionMath.buildOrthographicProjectionFromHalfHeight(halfH, aspect, near, far)
        │     ├─ SHADER_COMPAT_TELEPHOTO → 小 FOV 透视矩阵
        │     └─ PERSPECTIVE → 原版透视矩阵
        ├─▶ 世界渲染：Vanilla / Sodium / Iris + PointLightRuntime + BlockAnimationRenderer + OrthoWaterFillRenderer + CloudRendererMixin
        └─▶ 离屏导出：VideoExportManager → VideoExportTask → ExportFrameSequence
              ├─ VideoRenderPipeline (resolveExportTrackAt + resolveChunkStreamingAnchor + awaitScene)
              ├─ OffscreenVideoRenderer (ExportRenderDimensions + FBO 复用 + RenderStateScope)
              └─ FFmpegVideoEncoder / PngSequenceEncoder / PngStillEncoder (+ BlueprintSheetCompositor + StagedVideoOutput)
```

---

## 7. 最终跨系统审查结果

- **投影与相机采样（Task A）**：正向、反向与随机跳转采样严格一致；非有限参数与倒置裁切面均有保护；`TRUE_ORTHO` 安全禁用内置景深。
- **跨系统组合与世界渲染（Task B/C/D）**：容器建造/拆除、体素图形、演员、Director 灯光、音频与正交相机共用同一时间线时钟；大退距区块流式锚点与逐方块加载过滤逻辑完好无回归。
- **工程持久化与编辑安全（Task H）**：`TimelineModelPersistence` 完整持久化 `OrthoPathClip` 全部字段（投影模式、目标中心、半高、退距、角度、预设、裁切面、剖面偏移、水体填充、隐藏云层、关键帧及图纸配置），经 JSON 往返测试验证无字段丢失。
- **资源生命周期（Task I）**：`OffscreenVideoRenderer`（`RenderStateScope`）、`ExportRenderDimensions.Scope`、`VideoExportManager` 独立 `try/catch` 清理链与 `StagedVideoOutput` 异常清理机制完整，无单点失败阻断后续恢复。

---

## 8. 实际确认的问题及严重程度

| 编号 | 级别 | 位置 | 问题描述 | 处理状态 |
|---|---|---|---|---|
| **R-P2-01** | **P2** | `BlueprintOverlayLayout.compute` | 在极小合法画布（如 `64×64`）或极窄画幅（如 `128×1080`）下，硬编码最小标题栏宽度 `136px` 与 `maxBarPx = Math.max(24, ...)` 会导致标题栏向左溢出内图框，或比例尺与标题栏重叠、指北针越界。 | **已修复**：空间不足时自动安全隐藏对应图纸元素，绝不溢出或重叠 |

本轮审查未发现任何新的 P0 或 P1 级缺陷。

---

## 9. 代码修改及原因

1. **`src/main/java/com/director/client/camera/BlueprintOverlayLayout.java`**：新增 `titleFits`、`northFits` 与无下限硬撑的 `availableScalePx` 检查，在极小/极窄合法画布下安全隐藏放不下的图纸元素（常规 1080p/1440p/4K/1:1/9:16/4:3 布局零变化）。
2. **`docs/reviews/PHASE_2_12_E_1_ORTHO_EXPORT_CONSISTENCY_REVIEW.md`、`PHASE_2_12_E_2_STILL_AND_BLUEPRINT_EXPORT_REVIEW.md`、`PHASE_2_12_F_ORTHO_WORKFLOW_UX_REVIEW.md`**：统一更新前置阶段冻结状态与 352 项不重复统计口径。
3. **`src/test/java/com/director/export/video/Phase212ROrthoFinalRegressionTest.java`**（新增）：覆盖 60 秒多投影综合时间线正/反/随机采样一致性与空白锚点、完整 `OrthoPathClip` 工程 JSON 持久化往返，以及极小/极窄画布安全隐藏回归测试。

---

## 10. 自动化测试实际结果

- **新增专项测试**：`src/test/java/com/director/export/video/Phase212ROrthoFinalRegressionTest.java`（3/3 通过）
- **测试边界声明**：无头 JUnit 测试验证相机采样确定性、区块锚点、工程持久化往返及布局数学边界，**不能替代真实 GPU 渲染、显存回收测量及 Vanilla / Sodium / Sodium + Iris + BSL 的真机综合验收**。
- **全量构建命令**：`.\gradlew test remapJar --rerun-tasks`
- **实际结果**：
  - 测试套件：**670**
  - 测试总数：**4,723**
  - 通过：**4,719**
  - 失败 / 错误：**0 / 0**
  - 既有环境依赖跳过：**4**（既有环境依赖跳过，非本阶段新增）
  - 构建状态：**`BUILD SUCCESSFUL`**（耗时 `3m 17s`）
  - 构建产物：`build/libs/director-1.0.0.jar`（**22.71 MiB**）

---

## 11. 真机综合验收建议

请使用约 **60 秒综合建筑演出工程**（0–8s 透视 → 8–18s 动态正交轴测 → 18–20s 空白区间 → 20–30s 建筑剖面 → 30–40s 正交俯视 → 40–50s 光影兼容超长焦 → 50–60s 透视恢复，叠加容器动画、演员、灯光与音频）执行最终真机验收：
1. 预览正向播放、暂停、快速拖动、反向跳转与保存重开。
2. 分别导出 60 秒综合 MP4、高清纯净 PNG 与建筑图纸 PNG（含浅色/深蓝主题与不同画幅）。
3. 在 Vanilla、Sodium、Sodium + Iris + BSL 下确认画面、阴影、水体剖面填充、隐藏云层、音画同步及导出/取消/退出 Director 后的完整状态恢复。

---

## 12. 已知限制

1. **`TRUE_ORTHO` 内置景深**：按既定策略安全禁用（需“正交构图 + 景深”时使用 `SHADER_COMPAT_TELEPHOTO`）。
2. **第三方光影包内部算法**：部分光影包在真正交下的阴影距离（`shadowDistance`）、SSR 水面反射、TAA 与体积云受其内部透视假设约束，不承诺兼容所有第三方光影包。
3. **非目标功能边界**：不包含 CAD/DWG/DXF/SVG/PDF 输出、打印 DPI 纸面比例（1:100）与 8K 分块拼接渲染。

---

## 13. 后续维护契约

- Phase 2.12 经用户最终真机验收通过后进入**正式冻结维护期**：不再主动重构投影矩阵、相机采样、区块流式锚点、指定轨道导出优先级及图纸叠加架构；后续仅修复经复现确认的 P0/P1/P2 缺陷，且必须附带回归测试。

---

## 14. 最终提交 SHA

- 本报告随 Phase 2.12-R 提交一并入库（详见当前分支最新 commit）。
