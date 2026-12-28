# Phase 2.9-C.3 — Camera Orientation, Look At & Composition Control 审查与交付报告

## 1. 开发前 Commit Hash
- 基线 Commit：`64d284f3` (`origin/main`，Phase 2.9-A / B.1 / B.1-R1 / B.2 / B.3 / C.1 / C.2 均已真机验收通过并冻结)

## 2. 当前代码审查结果
开发前审查了 Custom 摄像机模型、路径采样器、演员绑定与采样、世界空间输入与辅助渲染、成片预览、画幅配置及持久化链路：
- `CustomPathClip` 已具备 C.1/C.2 的关键帧管理、等弧长 `SpeedMode` 与 `CameraPathClip.lookAtActorId/lookAtGroupId`，但缺少统一的四种朝向模式（特别是 `ALONG_PATH` 与 `LOOK_AT_POSITION`）及独立的地平线控制（`HorizonMode`）。
- `CameraTrackSampler` 已具备按时间轴确定性采样演员眼部锚点的 `resolveTargetEyeAt(...)` 与 `actorEyeAt` 入口，以及无副作用离线采样 `sampleSnapshot(...)`，可直接统一复用。
- `CameraHudOverlayRenderer` 与 `ViewportMath` / `CameraViewportProfile` 已实现基于导出画幅（16:9 / 9:16 / 21:9 / 1:1 / 自定义）的 Fit/Fill 视口矩形与导出期自动屏蔽，但缺少不产生工程 Dirty 的编辑器级轻量构图辅助线快速切换。
- `DirectorScreen` 已具备 `ActorWorldDragPlacer` 的帧级更新与关闭清理框架，可安全接入世界空间目标拾取工具并自动隔离 Gizmo 交互冲突。

## 3. 真实文件路径及类名
- `src/main/java/com/director/timeline/model/camera/path/CustomPathClip.java` (`CustomPathClip`, `OrientationMode`, `HorizonMode`)
- `src/main/java/com/director/timeline/playback/camera/TimelineCameraPathManager.java` (`TimelineCameraPathManager`)
- `src/main/java/com/director/timeline/playback/camera/CameraTrackSampler.java` (`CameraTrackSampler`)
- `src/main/java/com/director/timeline/playback/camera/TimelineCameraController.java` (`TimelineCameraController`)
- `src/main/java/com/director/ui/camera/path/CameraLookAtTargetPicker.java` (`CameraLookAtTargetPicker`)
- `src/main/java/com/director/ui/DirectorScreen.java` (`DirectorScreen`)
- `src/main/java/com/director/client/renderer/CameraPathRenderer.java` (`CameraPathRenderer`)
- `src/main/java/com/director/client/renderer/CameraHudOverlayRenderer.java` (`CameraHudOverlayRenderer`, `CompositionGuideMode`, `GuideLayout`)
- `src/main/java/com/director/ui/timeline/ui/TimelineControlBar.java` (`TimelineControlBar`)
- `src/main/java/com/director/ui/properties/adapters/CustomPathClipPropertyAdapter.java` (`CustomPathClipPropertyAdapter`)
- `src/main/java/com/director/ui/properties/adapters/CameraInspectorSupport.java` (`CameraInspectorSupport.PathClipSnapshot`)
- `src/main/java/com/director/timeline/persistence/TimelineModelPersistence.java` (`TimelineModelPersistence.PathClipDTO`)
- `src/main/resources/assets/director/lang/en_us.json` & `zh_cn.json`
- `src/test/java/com/director/timeline/playback/camera/Phase29C3CameraOrientationCompositionTest.java`

## 4. 已发现的问题及优先级
| 编号 | 优先级 | 问题 | 处理 |
|---|---|---|---|
| C3-01 | P0 | Custom 摄像机缺少统一朝向模式（沿路径切线、固定目标、动态演员）与独立地平线控制 | 已实现 `OrientationMode` 与 `HorizonMode` |
| C3-02 | P0 | `ALONG_PATH` 在 `TimeEasing.EASE_IN_OUT` 端点时间导数为 0 时若按时间差分会退化 | 已改为按空间曲线参数 `u` 直接单侧/中心差分求切线，端点数理稳定 |
| C3-03 | P1 | 观察固定坐标缺少世界空间拾取与 3D 观察目标/视线辅助显示 | 已实现 `CameraLookAtTargetPicker` 与 `CameraPathRenderer` 目标/视线叠加 |
| C3-04 | P1 | 构图辅助线此前绑定在工程级 `CameraViewportProfile`，缺少零 Dirty 的编辑器级快速切换及完整中心线模式 | 已在 `CameraHudOverlayRenderer` 与 `TimelineControlBar` 新增编辑器级构图辅助偏好 |
| C3-05 | P1 | 回归测试发现替换 `applyActorFraming` 后旧工程显式开启 `followActorMovement` 的位移兼容丢失 | 已在 `CameraTrackSampler.sampleCustomClip` 恢复 `followActorMovement` 兼容分支，全量回归通过 |

## 5. 已完成的修改
1. 在 `CustomPathClip` 新增 `OrientationMode`（`KEYFRAMED` / `ALONG_PATH` / `LOOK_AT_POSITION` / `LOOK_AT_ACTOR`）、`HorizonMode`（`KEYFRAMED_ROLL` / `LEVEL_HORIZON`）、`pathLookAheadSeconds`、`lookAtPosition`、`lookAtTargetHeightOffset`，以及确定性方向转换工具 `directionToYawPitch(...)` 与无副作用离线采样 `sampleCameraDetached(...)`。
2. 在 `TimelineCameraPathManager` 新增 `samplePositionOnly(...)` 与 `samplePathTangent(timeSeconds, lookAheadSeconds)`。
3. 在 `CameraTrackSampler` 统一 `sampleAtTime`、`sampleSnapshot`、`samplePredecessorAt` 三处入口全部走 `sampleCustomClip(...)`。
4. 新增 `CameraLookAtTargetPicker`，接入 `DirectorScreen` 帧更新、Gizmo 交互隔离与关闭清理，并在 `TimelineCameraController` 工程清理时自动取消。
5. 在 `CameraPathRenderer` 新增当前编辑 `CustomPathClip` 的固定/演员观察目标标记、观察视线及世界拾取悬停十字预览（成片预览与导出自动隐藏）。
6. 在 `CameraHudOverlayRenderer` 新增 `CompositionGuideMode`（默认 `OFF`，含三分线、中心线、安全框）与纯数学布局函数 `computeGuideLayout(...)`，在 `TimelineControlBar` 新增一键循环按钮（零 Dirty，绝不进入视频导出）。
7. 更新 `CustomPathClipPropertyAdapter`（朝向分组 + 条件显示观察目标分组）、`CameraInspectorSupport.PathClipSnapshot`、`TimelineModelPersistence`（含旧工程 `lookAtActorId` 自动迁移至 `LOOK_AT_ACTOR`）及中英文 27 对词条。

## 6. 已复用的功能
- 复用 `TimelineCameraPathManager` 的等弧长 LUT 与 `TimeEasing` 采样链路；
- 复用 `CameraTrackSampler.resolveTargetEyeAt(...)` 与 `ActorRuntimeController.sampleCameraTarget(...)` 的稳定 UUID O(1) 演员/组采样；
- 复用 `CameraLookAtActorProperty.render(...)` 的演员/演员组选择器与缺失提示；
- 复用 `DirectorInputSystem.raycastFromImGui()` 与 `CameraInspectorSupport.recordStateChange(...)` 的原子 Undo 事务；
- 复用 `ViewportMath.computeFit/computeFill` 与 `CameraViewportProfile` 的导出画幅配置及 `VideoExportManager.isExporting()` 导出屏蔽守卫。

## 7. 朝向采样流程
1. `CameraTrackSampler` 通过单一权威入口 `sampleCustomClip(custom, time, interp, detached)` 求值；
2. 位置、基础关键帧旋转、FOV/DoF 先由 `TimelineCameraPathManager.sample(time)` 计算（实时复用缓存，离线/成片/导出使用 `sampleCameraDetached` 零副作用）；
3. `CustomPathClip.applyOrientationAndHorizon(...)` 根据 `OrientationMode` 覆盖 `(yaw, pitch)`，根据 `HorizonMode` 决定 `roll`（`LEVEL_HORIZON` 输出 `0f` 且不修改关键帧原始 Roll）；
4. 最后统一应用 `applyFovOverride(...)`。全链路零逐帧 Lerp、零上一帧状态依赖，正向播放、反向拖动、随机跳转、暂停预览、成片预览与视频导出结果完全一致。

## 8. 旋转退化及回退策略
- **Yaw 跨越 ±180°**：`KEYFRAMED` 复用四元数最短路径插值；方向向量转欧拉角使用 `atan2(-dx, dz)` 连续无跳变。
- **Pitch 接近 ±90°（垂直向上/向下）**：`horizontal < 1e-5` 时安全钳制 `pitch = ±89.5°`，`yaw` 采用确定性关键帧回退角，避免万向锁翻转与 `NaN`。
- **零长度路径 / HOLD 段 / 摄像机与目标重合 / 目标未设置或非有限值**：`lengthSquared < 1e-10` 或空目标时确定性回退至基础关键帧 `(yaw, pitch)`。
- **Roll 保留**：`LEVEL_HORIZON` 仅在输出样本阶段置 `0f`，切换回 `KEYFRAMED_ROLL` 完整恢复原始关键帧 Roll。

## 9. 演员目标采样与绑定机制
- 复用 `CameraPathClip.lookAtActorId` / `lookAtGroupId`（稳定 UUID，演员重命名不失效）。
- 通过 `CameraTrackSampler.resolveTargetEyeAt(clip, time)` 按当前时间轴时间确定性查询 `actorEyeAt`（底层对接 `ActorRuntimeController.sampleCameraTarget` O(1) 索引，不遍历全量演员、不依赖上一帧实体位置、不建独立时钟）。
- 支持 `lookAtTargetHeightOffset` 相对眼部锚点微调观察高度。
- 演员缺失、未出场、已离场或轨道静音导致返回 `null` 时，确定性回退至关键帧朝向；属性面板复用 `CameraLookAtActorProperty` 的缺失警告提示。

## 10. 世界空间拾取事务
- 属性面板点击“世界拾取目标”进入 `CameraLookAtTargetPicker` 临时状态（锁定轨道拒绝启动）；
- `DirectorScreen` 在拾取期间屏蔽 Gizmo 与体素工具，避免误触；
- 悬停世界显示橙色落点十字，左键确认写入 `lookAtPosition` 并通过 `CameraInspectorSupport.recordStateChange(...)` 记录单次原子 Undo（坐标未变化不记录 Undo、不标脏）；
- `ESC`、右键、切换片段、切换模式、轨道锁定、关闭 Director 或切换工程均自动 `cancel()`，零 Undo、零 Dirty、不修改世界方块。

## 11. 构图辅助实现
- `CameraHudOverlayRenderer.CompositionGuideMode`（`OFF` 默认 / `RULE_OF_THIRDS` / `CENTER_LINES` / `SAFE_FRAME`）作为编辑器内存显示偏好管理，切换不修改 `TimelineModel`（零 Dirty）。
- `computeGuideLayout(...)` 直接复用 `activeCameraTrack.getCameraViewportProfile()` 的输出画幅与 `ViewportMath.computeFit/computeFill`，天然适配 16:9、9:16、21:9、1:1、窗口缩放与 Dockspace 布局变化。
- `CameraHudOverlayRenderer.render(...)` 顶部已由 `VideoExportManager.getInstance().isExporting()` 拦截，确保构图辅助线绝不进入最终视频导出。

## 12. 数据兼容性说明
- 工程 Schema 保持 `v2`，所有新字段均为可选扩展并带安全默认值（`KEYFRAMED` / `KEYFRAMED_ROLL` / `0f` / `null` / `0f`）。
- 旧工程无 `customOrientationMode` 时默认保持 `KEYFRAMED` 原有效果；若旧工程已绑定 `lookAtActorId` 或 `lookAtGroupId` 但无 `customOrientationMode`，加载时自动迁移为 `LOOK_AT_ACTOR`。
- 切换朝向模式不删除关键帧旋转数据；复制片段后朝向、目标与地平线配置完全独立。

## 13. 性能分析
- 修改朝向模式、目标坐标、前视时间、高度偏移或地平线模式均不触发 `CustomPathClip.dirty`，**零等弧长 LUT 重建**（已由 `t06` 自动化断言验证）。
- `LOOK_AT_ACTOR` 复用 UUID 索引与确定性时间采样，无每帧遍历演员列表、无后台线程。
- 世界空间观察目标辅助仅在选中当前编辑 `CustomPathClip`（或其关键帧）时绘制，且零每帧集合扫描开销。

## 14. 自动化测试结果（实测）
执行命令：
```powershell
.\gradlew.bat --no-daemon test --tests "*Phase29C3*Test" --tests "*Phase29C2*Test" --tests "*Phase29C1*Test" --tests "*Phase29B3*Test" --tests "*Phase29B2*Test" --tests "*Phase29B1*Test" --tests "*Phase29A*Test" --tests "*Camera*Test" --tests "*Export*Test" --tests "*Lang*Test" --tests "*I18n*Test"
```
- 构建状态：`BUILD SUCCESSFUL`（18s）
- 测试套件：50
- 测试总数：**379 / 379 通过**（失败 0 / 错误 0 / 跳过 0）
- 新增 C.3 专项测试：**11 / 11 通过**（覆盖关键帧与 ±180° 跨越、线性/Bezier 沿路径与端点切线/前视、零长度回退、固定目标/重合/垂直上下观察、地平线 Roll 保留、模式切换零 LUT 重建、动态演员/高度偏移/缺失回退、正放/倒放/随机确定性、世界拾取锁定/取消/原子 Undo、持久化往返/复制/旧工程迁移、跨画幅构图布局与零 Dirty 偏好）。

## 15. 尚未完成的问题
- 本阶段需求已全部闭环；真机视觉与手感体验（建筑环绕、急转弯前视、不同画幅构图辅助、世界拾取与光影兼容）待真机验收确认。

## 16. 真机验收清单
1. **关键帧朝向回归**：旧工程或新建自定义镜头保持原有旋转插值与跨越 ±180° 平滑过渡。
2. **沿路径朝向**：线性/Catmull-Rom/Bezier + 等弧长 + 缓动路径下首尾切线自然；调节“前视时间”可平滑急转弯；反向拖动时间线朝向不反转。
3. **固定目标观察与世界拾取**：切换至“观察固定目标”，点击“世界拾取目标”，悬停显示橙色十字，左键确认后镜头稳定注视目标、显示观察辅助线；按 ESC/右键取消零 Undo 零脏标记；单次 Undo 还原目标；锁定轨道禁止拾取。
4. **动态演员观察**：切换至“观察动态演员”，镜头沿独立路径运动而朝向持续追踪移动演员；调节“观察高度偏移”生效；演员未出场/删除/静音时平滑回退且不崩溃。
5. **地平线控制**：关键帧含 Roll 时切换“保持水平地平线”画面水平，切回“使用关键帧 Roll”恢复原倾斜角度。
6. **构图辅助线**：点击时间线控制栏“构图”按钮依次切换 关闭 / 三分线 / 中心线 / 安全框，确认紧贴导出画幅（测试 16:9 / 9:16 / 21:9 / 1:1 及缩放窗口），不产生工程未保存标记，且导出视频中不包含任何辅助线。
7. **成片预览、导出与持久化**：四种朝向模式在播放、拖动、成片预览与导出中完全一致；保存重开后所有朝向与目标配置完整恢复。

## 17. 最新 Commit Hash
- 将在紧随本次提交推送后写入最终回执（本阶段严格止步于 Phase 2.9-C.3，未进入 Phase 2.9-C.4）。
