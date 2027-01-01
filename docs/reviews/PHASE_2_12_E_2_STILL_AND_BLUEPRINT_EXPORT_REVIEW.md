# Director Mod — Phase 2.12-E.2 高清 PNG 与建筑蓝图输出专项审查报告

> **前置阶段状态**：Phase 2.12-A（30/30）、Phase 2.12-B（40/40）、Phase 2.12-C.1（36/36）、Phase 2.12-D.1（44/44）、Phase 2.12-D.2（51/51）已冻结；Phase 2.12-E.1 文字验收 46/47 通过（基本通过，遗留项“指定摄像机轨道导出正确”转入 F 阶段补充验收，不标记为 N/A）。
> **本阶段状态**：**`PASS / FROZEN`**（A–G 组专项真机验收 **54 / 54 通过**，累计文字验收通过 **301 项**；注：清单 H 组“指定摄像机轨道导出正确”为 E.1 独立补充验收项，不计入 E.2 的 54/54 专项统计）。
> **工作区状态**：干净工作区构建，无未提交并行开发文件混入。

---

## 1. 实际审查基准提交

- **审查基准 HEAD**：`3f5b391a08437a75129ef888202dde3aad1254f0`
- **日期**：2027-01-01

---

## 2. 已有静帧与建筑图纸功能清单

| 模块 / 类 | 已有职责 |
|---|---|
| `VideoExportSettings` (`FORMAT_PNG_STILL`) | 单帧 PNG 导出格式、精确 `stillTime`、离屏分辨率与可选 `blueprintOverlayLayout` |
| `VideoExportManager` / `VideoExportTask` | 统一后台队列、单帧导出跳过音频与视频编码、独立 `try/catch` 资源恢复 |
| `VideoRenderPipeline` / `OffscreenVideoRenderer` | 离屏 FBO 复用、`ExportRenderDimensions` 输出画幅注入、E.1 已修复的区块流式锚点与多轨道镜头切换 |
| `PngStillEncoder` / `StagedVideoOutput` | 同目录临时文件原子写入（`.director-export-*.png`）、异常自动清理并保护既有 PNG |
| `BlueprintOverlayConfig` | 图框、比例尺、指北针、标题栏开关，浅色图纸（`LIGHT_DRAFT`）与深色蓝图（`DARK_BLUEPRINT`）双主题，自定义标题/副标题 |
| `BlueprintOverlayLayout` | 纯数学无头布局计算与偶数对齐多画幅分辨率计算（`computeExportDimensions`） |
| `BlueprintSheetCompositor` | Java2D 抗锯齿图纸叠加层渲染与 Alpha 混合合成到 `NativeImage` |
| `CameraHudOverlayRenderer` | 编辑期实时预览图纸叠加层 |
| `StillExportDialog` | 菜单/工具栏“导出当前帧 PNG”紧凑模态框 |
| `OrthoPathClipPropertyAdapter` | 正交片段属性面板内的图纸开关与“导出当前图纸”入口 |

---

## 3. 实际缺失功能与已确认缺陷

| 编号 | 级别 | 位置 | 问题描述 | 处理状态 |
|---|---|---|---|---|
| **E2-P1-01** | **P1** | `OrthoPathClipPropertyAdapter.exportBlueprintPng` | 1) 未设置 `settings.nativeResolution = true`，导致 `usesOffscreenRendering()` 为 `false`，4K 图纸实际仅抓取小窗口画面并放大；<br>2) 未设置 `settings.cameraTrackIndex` / `cameraTrackName`，导致导出非首条摄像机轨道上的 `OrthoPathClip` 时误导出轨道 0。 | **已修复** |
| **E2-P1-02** | **P1** | `BlueprintOverlayLayout.compute` | 1) 未区分 `CameraProjectionMode`，在 `SHADER_COMPAT_TELEPHOTO` / `PERSPECTIVE` 下仍绘制严格公制比例尺；<br>2) 比例尺宽度强制 `Math.max(36, Math.min(inner.width()/4, ...))` 截断，未联动调整档位 `chosenBlocks`，导致截断后比例尺像素长度与标注格数失真。 | **已修复** |
| **E2-P1-03** | **P1** | `BlueprintOverlayLayout.compute` | 指北针仅按 `180 - yaw` 旋转且不判断俯仰角与北向投影退化，在水平立面/剖面（`pitch = 0°`）上仍显示无意义的平面指北针；且 `"N"` 标签靠近上内边框时存在裁切风险。 | **已修复** |
| **E2-P1-04** | **P1** | `BlueprintSheetCompositor` | 长中/英文标题未做宽度截断省略，会溢出标题栏与图框；刻度文字与 `"N"` 标签使用粗略字号估算而非 `FontMetrics`。 | **已修复** |
| **E2-P1-05** | **P1** | `StillExportDialog` | 原先默认 `nativeResolution = false`、缺少 1440p/4K/4:3 预设、不支持在统一静帧弹窗中切换“纯净 PNG / 建筑图纸 PNG”，且存在硬编码中文文案未做国际化。 | **已修复** |

---

## 4. 静帧输出完整调用链

```
StillExportDialog（或 OrthoPathClipPropertyAdapter.exportBlueprintPng）
  └─ VideoExportSettings(format = FORMAT_PNG_STILL, stillTime = currentTime, nativeResolution = true, enableAudio = false)
       └─ VideoExportManager.start(settings, listener)
            └─ VideoExportTask (totalFrames = 1，跳过音频混合与 FFmpeg 视频编码)
                 ├─ VideoRenderPipeline.renderChannels(stillTime, settings)
                 │    ├─ applyCamera + resolveExportTrackAt(stillTime) + resolveChunkStreamingAnchor(...)
                 │    ├─ awaitScene()（等待区块、光照、容器网格就绪）
                 │    └─ OffscreenVideoRenderer.render(width, height, width/(float)height, ...)
                 └─ PngStillEncoder
                      ├─ StagedVideoOutput.still(target)（同目录临时文件）
                      ├─ 可选：BlueprintSheetCompositor.composeInPlace(image, blueprintOverlayLayout)
                      ├─ image.writeTo(staging)
                      └─ output.commit()（原子替换；异常或取消时 abort() 清理临时文件）
```

---

## 5. 图纸叠加实现方式

- **纯净 PNG**：`settings.blueprintOverlayLayout == null`，`PngStillEncoder` 直接将离屏世界画面写入 PNG，不叠加任何图框或编辑辅助。
- **建筑图纸 PNG**：世界画面以完整输出分辨率渲染（`worldViewportHeightPx = settings.height`），再由 `BlueprintSheetCompositor.renderOverlayLayer(layout)` 在独立 ARGB `BufferedImage` 上使用 Java2D 抗锯齿绘制双线图框、4 段黑白/蓝白比例尺、指北针与右下角紧凑标题栏，并按 Alpha 混合合成到 `NativeImage`；零侵入 Minecraft 3D 渲染管线。
- **主题**：完整支持 `LIGHT_DRAFT`（浅色建筑图纸）与 `DARK_BLUEPRINT`（深蓝工程蓝图），不篡改世界方块材质，不生成伪矢量线稿。

---

## 6. 比例尺与指北针数学定义

- **比例尺（严格正交模式）**：
  - `pixelsPerBlock = worldViewportHeightPx / (2.0 * orthoHalfHeight)`（显式区分实际世界画面高度 `worldViewportHeightPx` 与整张图纸高度 `canvasHeight`）。
  - 从标准档位 `{1, 2, 5, 10, 20, 25, 50, 100, 200, 500}` 中选出满足 `step * pixelsPerBlock <= maxBarPx`（且保证 `scaleBarRect.right() < titleBlockRect.x()`）并最接近 `canvasWidth * 0.13` 的档位 `chosenBlocks`，绘制像素宽度 `round(chosenBlocks * pixelsPerBlock)`，不产生强制拉伸/截断误差。
  - 在 `PERSPECTIVE` 与 `SHADER_COMPAT_TELEPHOTO` 模式下自动禁用严格比例尺并清空公制标注，不显示 `1:100` 等无打印 DPI 契约的纸面比例。
- **指北针（Minecraft 坐标约定：北 `-Z`、南 `+Z`、东 `+X`、西 `-X`）**：
  - 将世界北向 `N = (0, 0, -1)` 投影至当前相机屏幕平面 `(right, up)`：
    - `nx = sin(yaw)`
    - `ny = -cos(yaw) * sin(pitch)`
    - `northProjLen = hypot(nx, ny)`
  - 当 `|pitch| < 15°`（水平立面/剖面）或 `northProjLen < 0.15`（北向投影退化）时自动隐藏指北针；否则顺时针偏转角为 `normalizeDegrees(atan2(nx, ny))`（正北朝上为 `0°`）。
  - 预留顶部 `"N"` 标签边距，防止与上内边框冲突。

---

## 7. 实际代码修改及原因

1. **`src/main/java/com/director/client/camera/BlueprintOverlayLayout.java`**：新增带 `worldViewportHeightPx`、`cameraPitchDegrees`、`CameraProjectionMode` 的完整 `compute(...)` 重载（保留旧 8 参重载兼容）；修复比例尺无失真档位选择与防标题栏重叠约束；实现基于 3D 屏幕投影的指北针角度与立面/退化自动隐藏；为 `"N"` 标签预留顶部内边距。
2. **`src/main/java/com/director/export/video/BlueprintSheetCompositor.java`**：新增基于 `FontMetrics` 的 `ellipsize(...)` 截断省略方法；使用精确 `FontMetrics.stringWidth` 排布比例尺文字与 `"N"` 标签；非真正交模式下省略空比例尺说明行。
3. **`src/main/java/com/director/ui/properties/adapters/OrthoPathClipPropertyAdapter.java`**：`exportBlueprintPng(...)` 补齐 `settings.nativeResolution = true`、`settings.enableAudio = false`、所属摄像机轨道索引与名称绑定，以及完整俯仰角/投影模式透传。
4. **`src/main/java/com/director/client/renderer/CameraHudOverlayRenderer.java`**：编辑期图纸预览同步传入 `state.pitch()` 与 `activeOrtho.getProjectionMode()`，确保预览与导出 1:1 一致。
5. **`src/main/java/com/director/ui/video/StillExportDialog.java`**：复用既有紧凑弹窗，默认开启 `nativeResolution = true`，补充 1080p/1440p/4K 与 1:1/9:16/4:3 快捷预设，新增“纯净 PNG / 建筑图纸 PNG”切换及非破坏性图纸选项（不修改工程数据、不标记工程脏状态），全部文案国际化。
6. **`src/main/resources/assets/director/lang/en_us.json` & `zh_cn.json`**：对称新增 25 组 `gui.director.still_export.*` 中英文文案。
7. **`docs/reviews/PHASE_2_12_E_1_ORTHO_EXPORT_CONSISTENCY_REVIEW.md`**：更新 E.1 验收状态为 46/47 基本通过，并保留“指定摄像机轨道导出正确”为待补充验收项。
8. **`src/test/java/com/director/export/video/Phase212E2StillAndBlueprintExportAuditTest.java`**（新增）：6 项专项自动化测试。

---

## 8. UI 修改及中英文文案

- 未新增独立 Dockspace 面板；完全复用既有 `StillExportDialog` 与 `OrthoPathClipPropertyAdapter`。
- 纯净 PNG 模式下自动隐藏图纸参数；非真正交模式下禁用严格比例尺开关并显示提示（`gui.director.still_export.scale_bar_ortho_only`）。
- `en_us.json` 与 `zh_cn.json` 键数严格对称（由单元测试自动断言）。

---

## 9. 分辨率与渲染后端支持范围

- 支持 1080p（`1920×1080`）、1440p（`2560×1440`）、4K（`3840×2160`）、`1:1`、`9:16`、`4:3` 及自定义偶数分辨率；超出 `GL_MAX_TEXTURE_SIZE` 时由 `OffscreenVideoRenderer` 明确报错并安全中止。
- 复用已冻结的 Vanilla / Sodium / Sodium + Iris + BSL 离屏渲染管线；不开发 8K 分块拼接与透明背景伪抠图。

---

## 10. 文件输出及异常恢复

- `StagedVideoOutput.still(...)` 在目标同目录创建 `.director-export-*.png` 临时文件，完整写入后原子提交；支持中文目录与中文文件名；取消或写入失败时自动清理临时文件并保留原有有效 PNG 不受破坏。
- `StillExportDialog` 对既有文件要求显式勾选覆盖确认，避免静默覆盖。
- 静帧导出不修改当前工程数据、时间线位置、选中对象、Undo/Redo 历史或未保存标记。

---

## 11. 自动化测试与构建实际结果

- **新增专项测试**：`src/test/java/com/director/export/video/Phase212E2StillAndBlueprintExportAuditTest.java`（6/6 通过）
- **测试边界声明**：无头 JUnit 测试仅验证比例尺/指北针数学、Java2D 叠加层渲染与截断、临时文件原子写入与异常清理、配置校验及国际化对称性，**不能替代真实 GPU 离屏渲染、Vanilla / Sodium / Sodium + Iris + BSL 真机成片视觉验收**。
- **全量构建命令**：`.\gradlew test remapJar --rerun-tasks`
- **实际结果**：
  - 测试套件：**668**
  - 测试总数：**4,715**
  - 通过：**4,711**
  - 失败 / 错误：**0 / 0**
  - 既有环境依赖跳过：**4**
  - 构建状态：**`BUILD SUCCESSFUL`**（耗时 `3m 7s`）
  - 构建产物：`build/libs/director-1.0.0.jar`（**22.71 MiB**）

---

## 12. 真机验收建议

请按 **Phase 2.12-E.2 真机验收清单（A–H 组）** 重点验证：
1. A/B 组：1080p / 1440p / 4K 与 16:9 / 1:1 / 9:16 下，真正交、透视、超长焦及空白区间的静帧 PNG 构图一致性与原生分辨率清晰度。
2. C/D 组：纯净 PNG 无任何叠加；建筑图纸浅色/深蓝主题、中英文长标题省略、比例尺准确度、透视/超长焦禁用比例尺、俯视图旋转指北针与立面/剖面自动隐藏指北针。
3. E/F/G/H 组：轴测/立面/平面/剖面 + Section Offset + Water Section Fill + Vanilla/Sodium/Iris+BSL；中文路径与覆盖保护；**并补充验收 E.1 遗留项“指定摄像机轨道导出正确”**。

---

## 13. 剩余风险与限制

- Java2D 离线图纸文字依赖宿主系统 `SansSerif` 逻辑字体对 CJK 字符的映射，极少数精简 Linux 无中文字体环境可能出现字体回退差异（Windows/macOS 常规环境正常）。
- 4K + Iris + BSL 离屏静帧仍受显卡 `GL_MAX_TEXTURE_SIZE` 与显存容量约束，高负载场景需以真机验收为准。

---

## 14. 最终提交 SHA

- 本报告随 Phase 2.12-E.2 提交一并入库（详见当前分支最新 commit）。
