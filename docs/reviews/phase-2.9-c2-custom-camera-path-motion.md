# Phase 2.9-C.2 — Custom Camera Path Refinement & Motion Control 审查与交付报告

## 1. 基线信息

| 项目 | 值 |
|---|---|
| 阶段 | Phase 2.9-C.2 — Custom Camera Path Refinement & Motion Control |
| 基线 Commit | `fb937fc3` (`origin/main`，Phase 2.9-A / B.1 / B.1-R1 / B.2 / B.3 / C.1 已验收冻结) |
| 运行环境 | Windows / OpenJDK 25 / Gradle 9.9.4 / Minecraft 1.21.10 / Fabric Loader 0.18.4 / Loom 1.14.10 |
| 冻结范围 | 未修改 `TimelineCameraController` 播放架构、时间线核心、视频导出、Undo/Redo 框架、Curve Editor 核心、程序化镜头（Dolly/Orbit/Crane/Follow/Recorded）、演员系统、容器系统及季节/天气系统 |

## 2. 开发前代码审查与发现的问题

开发前对 Custom 摄像机模型、采样器、世界空间编辑器、路径渲染器、属性面板、曲线编辑器及持久化链路进行了系统审查，确认以下缺口：

1. **空间路径、旋转与时间缓动耦合**：`CameraKeyframe` 仅有空间段类型 (`SegmentPathType`) 与旋转插值 (`RotationInterpolation`)，缺少独立于空间路径形状的 `TimeEasing`；且 `RotationInterpolation.BEZIER` 内部无条件应用了三次 `smoothstep`，在叠加时间缓动时会造成双重缓动。
2. **非线性曲线参数速度不均匀**：`CATMULL_ROM` / `BEZIER` 曲线仅按参数 `u` 采样，控制点或相邻关键帧间距不均时会出现明显加速/减速；缺少近似等弧长采样模式及按段懒加载缓存 LUT。
3. **跨区间均速编辑缺失**：缺少主动执行的“按空间距离重分布关键帧时间”命令（保持首尾时间固定、不改空间几何、原子 Undo/Redo、最小时间间隔保护）。
4. **世界空间编辑取消与无变化脏标记**：`CameraPathEditController` 在 Gizmo 拖动中缺少 ESC / 右键直接取消并还原快照的快捷键路径；且 `wasGizmoDragging && !draggingNow` 在零位移拖动后仍无条件调用 `model.markDirty()`。
5. **Bezier 控制柄视觉杂乱**：`CameraPathRenderer.renderBezierHandles(...)` 绘制所有段的全部 `P0-C1`、`C1-C2`、`C2-P3` 连线，未按当前选中关键帧过滤，且多余的 `C1-C2` 横线干扰视野。
6. **测试阶段额外拦截的 3 处实现缺陷（已同步修复）**：
   - `TimelineModelPersistence.AutomationKeyframeDtoTypeAdapterFactory` 对 `CameraKeyframe` 采用显式字段写出，补齐了 `cameraTimeEasing` 的写出，避免磁盘丢字段。
   - `CameraTrackSampler.sampleSnapshot(...)`（成片预览与视频导出共用离线采样入口）原本未把 `CustomPathClip.SpeedMode.UNIFORM_ARC_LENGTH` 传入 `sampleDetachedKeys(...)`，已补齐确保实时预览 / 成片预览 / 导出三端完全一致。
   - `TimelineCameraPathManager.getPathPointsForDebug()` 原本按时间步进调用 `sample(t)`，会导致修改 `TimeEasing` 时改变调试折线顶点分布，已改为按纯空间参数 `u` 采样 `evaluateSegmentPosition(seg, u)`，并补齐 `setDefaultInterpolation(null)` 空安全保护。

## 3. 核心架构与实现摘要

### 3.1 空间路径、旋转与时间缓动三者解耦
- **`CameraKeyframe.TimeEasing`**：新增 `LINEAR`（默认）、`EASE_IN`、`EASE_OUT`、`EASE_IN_OUT` 枚举及 `timeEasing` 字段，并在 `copy()` / `copyFrom()` 中完整保留。
- **单次缓动应用**：`TimelineCameraPathManager.sample(float)` 在计算归一化时间 `u` 后仅对非 `STEP`/`HOLD` 段应用一次 `TimeEasing`，并将 `externalEasingApplied` 传入 `interpolateRotation(...)`；当 `externalEasingApplied == true` 时，`RotationInterpolation.BEZIER` 不再二次应用 `smoothstep`，彻底消除双重缓动。
- **空间几何不变性**：`getPathPointsForDebug()` 直接按纯空间参数 `u` 调用 `evaluateSegmentPosition(seg, u)`，修改 `TimeEasing` 或 `SpeedMode` 不会改变空间路径几何形状。

### 3.2 速度控制与等弧长缓存 LUT
- **`CustomPathClip.SpeedMode`**：新增 `ORIGINAL`（默认，100% 兼容既有行为）与 `UNIFORM_ARC_LENGTH`（近似等弧长匀速）。
- **按段懒加载缓存 LUT**：`TimelineCameraPathManager` 为每个段维护 `ARC_LENGTH_SAMPLES = 32` 的累积弧长查找表 `segmentArcLengths`，仅在首次 `UNIFORM_ARC_LENGTH` 采样命中该段时按需构建，重复采样与切换 `SpeedMode` 均直接复用缓存（零逐帧重建），仅在关键帧/几何变更时失效重建。
- **三端一致**：`CustomPathClip.sampleCamera(...)`、`CameraTrackSampler.sampleSnapshot(...)`（成片预览 + 导出）及 `CameraGraphEditor.GraphSampler` 全部同步 `uniformArcLength`。
- **边界安全**：零长度段、重合关键帧、单关键帧、极小时间区间均安全降级为端点/原始参数，绝不产生 `NaN` 或 `Infinity`，起止端点精确命中。

### 3.3 按空间距离重分布关键帧时间命令
- 新增 [`RedistributeCameraKeyframesByDistanceCommand.java`](file:///d:/development/DC/director/src/main/java/com/director/ui/timeline/commands/RedistributeCameraKeyframesByDistanceCommand.java)：
  - 主动触发，支持全片段或连续子区间 `[startIndex, endIndex]`；
  - 首尾关键帧时间戳严格固定，范围外关键帧及所有空间坐标/旋转/FOV 不受影响；
  - 强制最小间隔 `MIN_INTERVAL_SECONDS = 0.05f`；局部零长度段安全分配最小间隔，全零长度、跨度过短、关键帧不足、轨道锁定均拒绝执行并返回 `Result.REJECTED` 与本地化原因键；
  - 单次执行对应单次原子 Undo / Redo。

### 3.4 世界空间编辑安全与路径可视化收敛
- [`CameraPathEditController.java`](file:///d:/development/DC/director/src/main/java/com/director/ui/camera/path/CameraPathEditController.java)：
  - Gizmo 拖动期间按 `ESC` 或鼠标右键立即调用 `discardUncommittedGizmoEdit()` 还原拖前快照，零 Undo 记录、零脏标记；
  - 新增 `lastGizmoCommitHadChange` 守卫，零位移拖动结束时不再误触 `model.markDirty()`。
- [`CameraPathRenderer.java`](file:///d:/development/DC/director/src/main/java/com/director/client/renderer/CameraPathRenderer.java)：
  - `renderBezierHandles(...)` 仅在存在选中关键帧时渲染，且只绘制与选中关键帧相连的切线手柄（`P0-C1`、`C2-P3` 及手柄端十字标记），移除干扰视野的 `C1-C2` 横线。

### 3.5 属性面板、快照与持久化兼容
- [`CustomPathClipPropertyAdapter.java`](file:///d:/development/DC/director/src/main/java/com/director/ui/properties/adapters/CustomPathClipPropertyAdapter.java)：在“运动控制”分区提供速度模式切换与“按距离重分布时间”按钮及拒绝提示。
- [`CameraKeyframePropertyAdapter.java`](file:///d:/development/DC/director/src/main/java/com/director/ui/properties/adapters/CameraKeyframePropertyAdapter.java)：在插值分区提供独立的 `TimeEasing` 下拉框。
- [`CameraInspectorSupport.java`](file:///d:/development/DC/director/src/main/java/com/director/ui/properties/adapters/CameraInspectorSupport.java)：`PathClipSnapshot` 同步捕获与还原 `customSpeedMode`。
- [`TimelineModelPersistence.java`](file:///d:/development/DC/director/src/main/java/com/director/timeline/persistence/TimelineModelPersistence.java)：Schema 保持 v2，新增 `customSpeedMode` 与 `cameraTimeEasing` 字段持久化；加载缺失新字段的旧工程自动回退至 `ORIGINAL` 与 `LINEAR`。
- [`en_us.json`](file:///d:/development/DC/director/src/main/resources/assets/director/lang/en_us.json) 与 [`zh_cn.json`](file:///d:/development/DC/director/src/main/resources/assets/director/lang/zh_cn.json)：新增 19 对完全对齐的中英文本地化键。

## 4. 修改文件清单

| 类型 | 文件路径 | 说明 |
|---|---|---|
| 修改 | `src/main/java/com/director/timeline/model/camera/CameraKeyframe.java` | 新增 `TimeEasing` 枚举及拷贝支持 |
| 修改 | `src/main/java/com/director/timeline/model/camera/path/CustomPathClip.java` | 新增 `SpeedMode`、`measureSegmentArcLength` 及采样透传 |
| 修改 | `src/main/java/com/director/timeline/playback/camera/TimelineCameraPathManager.java` | 懒加载等弧长 LUT、单次 `TimeEasing`、消除双重旋转缓动、调试轨迹几何解耦 |
| 修改 | `src/main/java/com/director/timeline/playback/camera/CameraTrackSampler.java` | `sampleSnapshot` 透传 `uniformArcLength`，保证成片预览与导出一致 |
| 修改 | `src/main/java/com/director/timeline/persistence/TimelineModelPersistence.java` | `customSpeedMode` 与 `cameraTimeEasing` 读写与旧工程兼容 |
| 新增 | `src/main/java/com/director/ui/timeline/commands/RedistributeCameraKeyframesByDistanceCommand.java` | 按距离重分布关键帧时间原子命令 |
| 修改 | `src/main/java/com/director/ui/properties/adapters/CustomPathClipPropertyAdapter.java` | 速度模式与按距离重分布时间 UI |
| 修改 | `src/main/java/com/director/ui/properties/adapters/CameraKeyframePropertyAdapter.java` | 独立 `TimeEasing` 下拉控件 |
| 修改 | `src/main/java/com/director/ui/properties/adapters/CameraInspectorSupport.java` | `PathClipSnapshot` 捕获/还原 `customSpeedMode` |
| 修改 | `src/main/java/com/director/ui/timeline/ui/CameraGraphEditor.java` | `GraphSampler` 同步 `uniformArcLength` |
| 修改 | `src/main/java/com/director/ui/camera/path/CameraPathEditController.java` | Gizmo 拖动 ESC/右键取消及零位移脏标记守卫 |
| 修改 | `src/main/java/com/director/client/renderer/CameraPathRenderer.java` | Bezier 控制柄按选中关键帧过滤并隐藏 `C1-C2` 横线 |
| 修改 | `src/main/resources/assets/director/lang/en_us.json` | 英文 i18n 键（+19） |
| 修改 | `src/main/resources/assets/director/lang/zh_cn.json` | 中文 i18n 键（+19） |
| 新增 | `src/test/java/com/director/timeline/playback/camera/Phase29C2CustomCameraPathMotionTest.java` | 12 项 Phase 2.9-C.2 自动化回归测试 |

## 5. 自动化测试结果（实测）

执行命令：
```powershell
.\gradlew.bat --no-daemon test --tests "*Phase29C2*Test" --tests "*Phase29C1*Test" --tests "*Phase29B3*Test" --tests "*Phase29B2*Test" --tests "*Phase29B1*Test" --tests "*Phase29A*Test" --tests "*Camera*Test" --tests "*Export*Test" --tests "*Lang*Test" --tests "*I18n*Test"
```

| 指标 | 结果 |
|---|---|
| 构建状态 | `BUILD SUCCESSFUL`（19s） |
| 测试套件数 | 49 |
| 测试总数 | 368 |
| 通过 | 368 |
| 失败 / 错误 / 跳过 | 0 / 0 / 0 |
| 新增 C.2 专项测试 | 12 / 12 通过 |

新增 12 项测试覆盖：`t01` 线性路径等弧长与端点精确性、`t02` Catmull-Rom/Bezier 非线性曲线等弧长降方差、`t03` 零长度/重合关键帧/极短间隔安全、`t04` `TimeEasing` 与空间几何解耦及无双重旋转缓动、`t05` 等弧长与 `TimeEasing` 组合、`t06` 按距离重分布比例/固定首尾/原子 Undo+Redo、`t07` 子区间重分布隔离、`t08` 锁定/跨度过短/全零长度拒绝及局部零长度安全、`t09` 等弧长 LUT 按段懒加载复用与失效重建、`t10` 正向/反向/随机采样确定性、`t11` 持久化往返与旧 JSON 回退兼容、`t12` 默认 `ORIGINAL`+`LINEAR` 及 Gizmo 取消/零位移零脏标记安全。

## 6. 真机验收建议清单

1. **速度模式对比**：创建包含长短不均关键帧的 Catmull-Rom / Bezier 自定义镜头，在 `原始时间插值` 与 `区间等弧长匀速` 之间切换，验证播放、成片预览与导出速度一致且无卡顿。
2. **时间缓动独立性**：选中关键帧切换 `Linear / Ease In / Ease Out / Ease In Out`，确认世界空间轨迹线形状不变，起步/收尾加减速自然，且 Bezier 旋转无明显过缓。
3. **按距离重分布时间**：对不等距关键帧点击“按距离重分布时间”，确认首尾时间不变、中间关键帧按距离重排，单次 `Ctrl+Z` / `Ctrl+Y` 完整撤销重做；在锁定轨道点击应拒绝并提示原因。
4. **世界空间编辑与控制柄**：选中 Bezier 关键帧确认仅显示相邻切线控制柄（无多余 `C1-C2` 连线）；Gizmo 拖动中按 `ESC` 或右键取消，确认位置还原且不产生 Undo 记录。
5. **工程保存重载**：保存含新速度模式与时间缓动的工程并重新打开，确认设置完整保留。

## 7. 阶段边界声明

本阶段严格止步于 Phase 2.9-C.2 交付与验证，**未**提前推进 Phase 2.9-C.3（摄像机朝向与构图控制）或任何程序化镜头/冻结模块改动。
