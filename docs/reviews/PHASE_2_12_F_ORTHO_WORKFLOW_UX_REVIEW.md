# Director Mod — Phase 2.12-F 正交相机创作工作流、交互体验与 UI 收尾专项审查报告

> **前置阶段状态**：Phase 2.12-A（30/30）、Phase 2.12-B（40/40）、Phase 2.12-C.1（36/36）、Phase 2.12-D.1（44/44）、Phase 2.12-D.2（51/51）、Phase 2.12-E.2（A–G 组 54/54）均已冻结；Phase 2.12-E.1 文字验收 46/47 通过（基本通过，遗留项“指定摄像机轨道导出正确”纳入本阶段 E 组真机验收）。累计文字验收通过 **301 项**。
> **本阶段状态**：全链路工作流审查、4 项已确认边界与一致性问题修复（`F-P1-01` ~ `F-P1-03`、`F-P2-01`）、5 项专项回归测试与全量构建已完成；**真机验收待执行（PENDING）**。
> **工作区状态**：干净工作区构建，无未提交并行开发文件混入。

---

## 1. 实际审查基准提交

- **审查基准 HEAD**：`fab277a0becc6dd5705de49ac9c48eec9bb0b4bb`
- **日期**：2027-01-01

---

## 2. 前置阶段冻结状态

| 阶段 | 范围 | 验收记录 | 状态 |
|---|---|---|---|
| Phase 2.12-A | 基础投影与渲染接入 | 30 / 30 | `PASS / FROZEN` |
| Phase 2.12-B | 属性面板与世界空间编辑 | 40 / 40 | `PASS / FROZEN` |
| Phase 2.12-C.1 | 时间线、关键帧与动态运镜 | 36 / 36 | `PASS / FROZEN` |
| Phase 2.12-D.1 | 视锥、区块可见性与裁切 | 44 / 44 | `PASS / FROZEN` |
| Phase 2.12-D.2 | 光影与后处理兼容 | 51 / 51 | `PASS / FROZEN` |
| Phase 2.12-E.1 | 视频导出与离屏渲染 | 46 / 47 | 基本通过（保留“指定摄像机轨道导出”至本阶段 E 组） |
| Phase 2.12-E.2 | 高清 PNG 与蓝图输出 | 54 / 54（A–G 组） | `PASS / FROZEN`（已修订报告，明确 H 组为 E.1 独立补充项） |

---

## 3. 三条完整创作工作流审查

| 工作流 | 实际操作链路 | 审查结论 |
|---|---|---|
| **工作流 A：建筑展示** | 时间线新建正交片段（继承当前视线与目标）→ 选择轴测预设 → 自动构图适配建筑容器 → 微调相机端/目标端 Gizmo 与正交半高 → 通过 `StillExportDialog` 或属性面板一键导出高清原生 PNG | **顺畅**；新建不误激活非激活轨道，自动构图与预设均支持 Undo/Redo，不修改建筑本身 |
| **工作流 B：建筑剖面与图纸** | 创建正交相机 → 切换立面/剖面预设 → 调节 Section Offset / Near-Far 与 Water Section Fill → 开启建筑图纸（浅色/深蓝主题、自定义标题）→ 实时预览确认 → 导出高清图纸 PNG | **顺畅**；修复了极端放大比例尺失真、奇数档位中间刻度、预览与输出文字截断及单位统一 |
| **工作流 C：建筑演出视频** | 创建动态正交镜头并设置关键帧 → 组合透视镜头、容器动画、演员、灯光与音频 → 成片预览 → 通过 `VideoExportDialog` 指定摄像机轨道导出 MP4 | **顺畅**；指定轨道、多轨道镜头切换、空白区间保持与区块流式锚点一致，导出后原激活轨道自动恢复 |

---

## 4. 已确认问题及严重程度

| 编号 | 级别 | 位置 | 问题描述 | 处理状态 |
|---|---|---|---|---|
| **F-P1-01** | **P1** | `BlueprintOverlayLayout.pickFittingScaleBlocks` / `compute` | 当正交半高极小（如 0.5–2 格）导致最小标准档位 `1 blk` 仍超过 `maxBarPx` 时，旧代码回退到 `1` 再截断宽度，造成比例尺实际像素长度短于 1 格却仍标注 `1 blk`。 | **已修复**：无合适档位时返回 `0` 并自动隐藏比例尺 |
| **F-P1-02** | **P1** | `BlueprintOverlayLayout.compute` | 关闭比例尺（或极端缩放自动隐藏比例尺）时，标题栏中的 `scaleCaption` 仍因 `isTrueOrtho == true` 而输出 `"1 blk = 1m \| Bar: ..."`。 | **已修复**：`scaleCaption` 严格绑定 `effectiveShowScaleBar` |
| **F-P1-03** | **P1** | `BlueprintSheetCompositor.renderOverlayLayer` | 奇数比例尺档位（`5`、`25`）使用整数除法 `(scaleBlocks / 2) + " blk"`，导致中点误标为 `2 blk`、`12 blk`。 | **已修复**：新增 `formatScaleMidpointLabel`，奇数档位准确输出 `2.5 blk`、`12.5 blk` |
| **F-P2-01** | **P2** | `CameraHudOverlayRenderer` & `OrthoPathClipPropertyAdapter` | 1) 编辑期图纸预览比例尺单位仍为 `"m"`（与离线导出 `"blk"` 不一致），且长标题未做 `trimToWidth` 省略；<br>2) `OrthoPathClipPropertyAdapter` 在 `SHADER_COMPAT_TELEPHOTO` 模式下未禁用 `bpScaleBar` 复选框（与 `StillExportDialog` 不一致）。 | **已修复** |

---

## 5. 实际修改位置及原因

1. **`src/main/java/com/director/client/camera/BlueprintOverlayLayout.java`**：`pickFittingScaleBlocks` 无合适档位时返回 `0`；`effectiveShowScaleBar` 增加 `chosenBlocks > 0` 条件；`barWidthPx` 严格按 `chosenBlocks * pixelsPerBlock` 计算不再截断失真；`scaleCaption` 随 `effectiveShowScaleBar` 同步隐藏。
2. **`src/main/java/com/director/export/video/BlueprintSheetCompositor.java`**：新增 `formatScaleMidpointLabel(int)`，修正奇数档位（5/25）中间刻度整数除法误差。
3. **`src/main/java/com/director/client/renderer/CameraHudOverlayRenderer.java`**：预览比例尺单位统一为 `"blk"`；新增 `trimWithEllipsis(...)` 限制长标题/副标题在标题栏宽度内；`scaleCaption` 为空时跳过绘制。
4. **`src/main/java/com/director/ui/properties/adapters/OrthoPathClipPropertyAdapter.java`**：非 `TRUE_ORTHO`（如 `SHADER_COMPAT_TELEPHOTO`）模式下禁用 `bpScaleBar` 复选框，消除误导性控件状态。
5. **`docs/reviews/PHASE_2_12_E_2_STILL_AND_BLUEPRINT_EXPORT_REVIEW.md`**：更新 E.2 状态为 `54/54 PASS / FROZEN`（A–G 组），并明确 H 组为 E.1 独立补充项。
6. **`src/test/java/com/director/export/video/Phase212FOrthoWorkflowAndUxAuditTest.java`**（新增）：5 项专项回归测试。

---

## 6. 属性面板及 UI 整理结果

- 经全面核查，`OrthoPathClipPropertyAdapter` 已采用紧凑卡片折叠分组（投影与视图预设 / 构图与微调 / 裁切与渲染增强 / 关键帧 / 建筑图纸默认折叠），无重复参数或冗余标题，无需大规模重构。
- 本轮仅做最小上下文修正：在 `SHADER_COMPAT_TELEPHOTO` 模式下禁用 `bpScaleBar` 复选框；`TRUE_ORTHO` 模式不暴露透视景深参数；锁定轨道下全卡片自动禁用。
- 快捷导出入口保持明确分工：`StillExportDialog` 负责当前时间点统一静帧/图纸导出，`OrthoPathClipPropertyAdapter` 负责选中正交片段的一键图纸导出（经 OS 原生保存对话框带覆盖确认），`VideoExportDialog` 负责视频/序列导出。

---

## 7. 比例尺极端边界审查结果

- **极小正交半高（如 `0.5` 格 @ 4K、`2.0` 格 @ 9:16 竖屏）**：`1 blk` 投影像素超过 `maxBarPx` 时，`pickFittingScaleBlocks` 返回 `0`，自动隐藏比例尺与标题栏比例说明，杜绝截断后保留错误标注。
- **极大正交半高（`1024` 格 @ 16:9 / 9:16 / 1:1）**：自动匹配大档位且严格满足 `scaleBarRect.right() < titleBlockRect.x()`，无重叠。
- **关闭比例尺开关**：比例尺与标题栏 `scaleCaption` 同步隐藏。
- **奇数档位（5 / 25）**：中点标注准确显示 `2.5 blk`、`12.5 blk`。

---

## 8. 图纸预览与导出一致性

- `CameraHudOverlayRenderer`（编辑期 HUD 预览）与 `BlueprintSheetCompositor`（离线 Java2D PNG 合成）共享同一 `BlueprintOverlayLayout.compute(...)` 布局、比例尺、指北针与自动隐藏契约。
- 本轮统一了两端的比例尺单位（`blk`）、长标题省略行为以及空 `scaleCaption` 跳过绘制逻辑；正交相机不支持 Roll，无需新增 Roll 指北针逻辑。

---

## 9. 指定摄像机轨道导出专项结论

- **入口确认**：`VideoExportDialog` 提供独立的摄像机轨道下拉选择（`cameraTrackIndex`、`cameraTrackName`），并在每帧打开时与当前轨道列表同步。
- **校验与安全**：`VideoRenderPipeline.requireCameraTrack(model, settings)` 对越界索引（轨道被删）与名称不匹配（轨道被重命名或重排导致索引错位）均安全报错拒绝，防止误导导出。
- **与自动镜头切换的优先级**：导出启动时将 `activeCameraTrack` 临时设为指定轨道；采样与区块流式锚点均走 `resolveCameraCut(t)`（无切点时严格锁定指定轨道，存在显式镜头切点时按时间线切点切换）；导出结束/取消/异常后由 `VideoExportManager` `finally` 块通过 `restoreStateAfterExport` 精确恢复原激活轨道。
- **非首条轨道图纸导出**：已在 E.2 补齐 `OrthoPathClipPropertyAdapter.exportBlueprintPng` 的 `cameraTrackIndex` / `cameraTrackName` 绑定。

---

## 10. 国际化审查结果

- `en_us.json` 与 `zh_cn.json` 键集合完全一致（经 `Phase212FOrthoWorkflowAndUxAuditTest` 精确断言 `en.keySet().equals(zh.keySet())`），无缺键或多余键，自定义名称不受语言切换影响。

---

## 11. 自动化测试及构建实际结果

- **新增专项测试**：`src/test/java/com/director/export/video/Phase212FOrthoWorkflowAndUxAuditTest.java`（5/5 通过）
- **全量构建命令**：`.\gradlew test remapJar --rerun-tasks`
- **实际结果**：
  - 测试套件：**669**
  - 测试总数：**4,720**
  - 通过：**4,716**
  - 失败 / 错误：**0 / 0**
  - 既有环境依赖跳过：**4**
  - 构建状态：**`BUILD SUCCESSFUL`**（耗时 `2m 47s`）
  - 构建产物：`build/libs/director-1.0.0.jar`（**22.71 MiB**）

---

## 12. 真机验收建议

请按 **Phase 2.12-F 真机验收清单（A–G 组）** 重点验证：
1. **D 组（图纸边界与预览）**：将正交半高调至极小（1–2 格）验证比例尺自动隐藏；关闭比例尺验证标题栏无残留说明；对比编辑期 HUD 预览与导出 PNG 的长标题省略与刻度文字一致性。
2. **E 组（指定摄像机轨道导出 — 同步关闭 E.1 遗留项）**：创建两条摄像机轨道，分别指定第 1 条、第 2 条（非激活）、重命名/排序/删除轨道后的导出，以及从第 2 条轨道的正交属性面板导出图纸，并确认导出后原激活轨道恢复。
3. **A/B/C/F/G 组**：走通三条完整创作工作流（轴测展示 PNG、剖面建筑图纸、动态正交+透视+演员+灯光视频），确认 Sodium + Iris + BSL 综合创作与保存/重开生命周期稳定。

---

## 13. 剩余风险

- 实际 GPU 离屏渲染表现、窄面板在极端 DPI 缩放下的 ImGui 布局以及多轨道切换的真机视觉验证，仍需通过本轮真机验收清单与最终 **Phase 2.12-R** 综合验收确认。

---

## 14. 最终提交 SHA

- 本报告随 Phase 2.12-F 提交一并入库（详见当前分支最新 commit）。
