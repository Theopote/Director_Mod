# Phase 2.9-C.5 — Recorded Camera & Camera Clip Reuse 审查与交付报告

## 1. 起始 HEAD 与最终 HEAD
- **起始 HEAD**：`b23708fe` (`origin/main`，Phase 2.9-A / B / C.1 / C.2 / C.3 / C.4 均已真机验收通过并冻结)
- **最终 HEAD**：将在本次提交推送后于最终回执中提供

## 2. 现有实现审查结果（C5-01）
开发前完整审查了 `RecordedPathClip`、`PlayerCameraRecorder`、`RecordedPathClipSimplifier`、`RecordedPathClipPropertyAdapter`、`CameraPathRenderer`、`TimelineContextMenuFactory`、`CameraTrackSampler` 与 `TimelineModelPersistence`：
- **已具备并直接复用的能力**：
  - `RecordedPathClip` 已采用不可变采样点列表 `List<Frame>`（非破坏性设计）、Base64 二进制 `encode()/decode()`、裁剪 `trim(in, out)`、倒放 `reverse`、动态 FOV 开关及基于 5 点对称窗口的确定性平滑 `smooth(stabilization)`（按 `MathHelper.wrapDegrees` 处理 ±180°、首尾收缩半径保护端点、不依赖 FPS 或播放方向）。
  - `PlayerCameraRecorder` 已具备录制启动、暂停/继续、同步时间线录制、草稿定期自动保存、崩溃恢复、断线清理及单次原子 `AddPathClipCommand` 提交（含轨道重叠保护）。
  - `RecordedPathClipSimplifier` 已实现基于 Ramer-Douglas-Peucker（位置 + 旋转角误差约束）的非破坏性简化。
  - `CameraPathRenderer` 已复用运行时 `take.sampleCamera(...)` 绘制选中录制片段的轨迹并在成片预览/导出中自动隐藏。

## 3. 实际发现的问题
1. **缺少显式取消录制入口与跨工程清理**：`PlayerCameraRecorder` 此前没有 `cancel(...)`（退出即按帧数决定是否保存插入），且 `request(...)` 未拦截已在进行中的重复请求或已锁定轨道；工程切换时未清理挂起/残留录制状态。
2. **Recorded 世界轨迹缺少起终点与方向标记**：`CameraPathRenderer` 对选中的 `RecordedPathClip` 仅绘制折线，未标记起点、终点及初始运动方向。
3. **Recorded 转换为 Custom 未接入右键原地替换**：`ProceduralToCustomCameraConverter.isConvertibleType(...)` 未包含 `RecordedPathClip`，且 `RecordedPathClipSimplifier` 生成关键帧时未做连续 Yaw 展开（跨 ±180° 可能翻转）。
4. **Recorded 属性拖动缺少实时预览且 `copy()` 漏复制新基类字段**：`RecordedPathClipPropertyAdapter` 拖动裁剪/平滑/FOV 时未调用 `previewTrackAt`；`RecordedPathClip.copy()` 未保留 `motionEasing` 与 `keepLevelHorizon`。
5. **缺少轻量安全的镜头属性复制/粘贴复用入口**：右键菜单缺少“复制镜头属性 / 粘贴镜头属性”。

## 4. 修改文件清单
| 类型 | 文件路径 | 说明 |
|---|---|---|
| 修改 | `src/main/java/com/director/client/camera/PlayerCameraRecorder.java` | 新增 `cancel(client)`、`cancelForProjectSwitch()`、`bufferedSampleCount()` 及重复请求/锁轨拦截 |
| 修改 | `src/main/java/com/director/timeline/playback/camera/TimelineCameraController.java` | 工程清理时调用 `PlayerCameraRecorder.cancelForProjectSwitch()` |
| 修改 | `src/main/java/com/director/timeline/model/camera/path/RecordedPathClip.java` | `copy()` 补齐 `motionEasing` 与 `keepLevelHorizon` 拷贝 |
| 修改 | `src/main/java/com/director/timeline/playback/camera/RecordedPathClipSimplifier.java` | 相邻关键帧 Yaw 连续展开，完整保留 `enabled` / `OrientationMode` / `HorizonMode` / `keepLevelHorizon` |
| 修改 | `src/main/java/com/director/timeline/playback/camera/ProceduralToCustomCameraConverter.java` | 纳入 `RecordedPathClip`，支持右键原地转换为 `CustomPathClip` 并统计 41 点验证误差 |
| 新增 | `src/main/java/com/director/ui/properties/adapters/CameraClipPropertyClipboard.java` | 轻量安全的镜头属性复制/粘贴剪贴板（通用属性跨类型、专属属性仅同类型、零共享可变引用） |
| 修改 | `src/main/java/com/director/ui/properties/adapters/CameraInspectorSupport.java` | 暴露包内 `capturePathClipSnapshot` 供属性粘贴原子 Undo 复用 |
| 修改 | `src/main/java/com/director/ui/properties/adapters/RecordedPathClipPropertyAdapter.java` | 拖动裁剪/平滑/FOV 参数时实时刷新预览 |
| 修改 | `src/main/java/com/director/ui/timeline/menu/TimelineContextMenuFactory.java` | 右键菜单新增“复制镜头属性”与“粘贴镜头属性”（支持单次原子 Undo） |
| 修改 | `src/main/java/com/director/client/renderer/CameraPathRenderer.java` | 选中 `RecordedPathClip` 时绘制起点（亮绿十字）、终点（橙红十字）及起始方向线 |
| 修改 | `src/main/resources/assets/director/lang/en_us.json` & `zh_cn.json` | 新增 3 对完全对齐的中英文词条 |
| 新增 | `src/test/java/com/director/timeline/playback/camera/Phase29C5RecordedCameraReuseTest.java` | 7 项 Phase 2.9-C.5 专项自动化回归测试 |

## 5. C5-01 至 C5-08 完成情况
| 编号 | 任务 | 状态 |
|---|---|---|
| C5-01 | Recorded 现有实现审查 | 完成 |
| C5-02 | 录制生命周期、显式取消、锁轨/重复请求保护与跨工程清理 | 完成 |
| C5-03 | 世界空间 Recorded 路径、起终点与方向可视化（导出自动屏蔽） | 完成 |
| C5-04 | 非破坏性平滑、裁剪、原始路径恢复与实时拖动预览 | 完成 |
| C5-05 | Recorded 复用误差简化原地转换为 Custom（含连续 Yaw 展开与原子 Undo） | 完成 |
| C5-06 | 6 类摄像机深拷贝引用隔离验证 + 右键复制/粘贴镜头属性 | 完成 |
| C5-07 | 全部新增操作 Undo/Redo、取消零 Dirty 与持久化兼容验证 | 完成 |
| C5-08 | 正放/倒放/随机跳转/成片预览/导出统一权威采样验证 | 完成 |

## 6. 新增及修改测试
- 新增 `Phase29C5RecordedCameraReuseTest.java`（7 项专项测试）：
  - `t01_recordingLifecycleGuardsCancelAndProjectSwitchCleanup`
  - `t02_recordedSmoothingBoundariesAngleWrapAndNonDestructiveRestore`
  - `t03_recordedSamplingDeterminismForwardReverseRandomAndExportSnapshot`
  - `t04_recordedToCustomInPlaceConversionErrorBoundsYawUnwrapAndAtomicUndo`
  - `t05_deepCopyAndReferenceIsolationAcrossAllSixCameraTypes`
  - `t06_copyPasteCameraPropertiesSafeReuseAndAtomicUndo`
  - `t07_recordedPersistenceRoundTripAndLegacyCompatibility`

## 7. 完整测试结果（实测）
执行命令：
```powershell
.\gradlew.bat --no-daemon test --tests "*Phase29C5*Test" --tests "*Phase29C4*Test" --tests "*Phase29C3*Test" --tests "*Phase29C2*Test" --tests "*Phase29C1*Test" --tests "*Phase29B3*Test" --tests "*Phase29B2*Test" --tests "*Phase29B1*Test" --tests "*Phase29A*Test" --tests "*Recorded*Test" --tests "*Camera*Test" --tests "*Export*Test" --tests "*Lang*Test" --tests "*I18n*Test"
```
- 构建状态：`BUILD SUCCESSFUL`（17s）
- 测试套件数：52
- 测试总数：**396 / 396 通过**（失败 0 / 错误 0 / 跳过 0）
- 新增 C.5 专项测试：**7 / 7 通过**

## 8. 构建产物
执行 `.\gradlew.bat --no-daemon remapJar`：`BUILD SUCCESSFUL`（12s）
- `build/libs/director-1.0.0.jar`（22,549,535 bytes ≈ 21.5 MiB）

## 9. 已知风险与未完成事项
- **真机客户端实测状态**：**Pending**（需在实际 Minecraft 客户端中完成真机验收）。
- 仅修改录制与片段复用相关逻辑，未触及已冻结的演员系统、容器系统、视频导出管线与程序化运动算法。
- 本阶段完成后严格停止，未自行进入 Phase 2.9-D。

## 10. 真机验收清单（Pending）
- [ ] **录制全流程**：发起录制、自由运镜、正常结束生成 Recorded 片段、单次 `Ctrl+Z` 撤销。
- [ ] **录制取消与异常退出**：录制中取消/关闭/切世界不留下无效片段、输入光标正常释放、零 Dirty。
- [ ] **世界路径辅助**：选中 Recorded 片段显示粉红路径、亮绿起点、橙红终点与起始方向；切换片段清理；成片预览与视频导出中不可见。
- [ ] **非破坏性优化与恢复**：拖动裁剪 In/Out、平滑强度实时刷新画面；点击重置完整恢复原始录制路径；跨 ±180° 转向平滑无翻转。
- [ ] **Recorded 转换为 Custom**：右键 Recorded 片段点击“转换为自定义摄像机”，原地替换为可编辑关键帧 Custom 片段，视觉一致，单次 `Ctrl+Z` 恢复原 Recorded 片段。
- [ ] **6 类镜头复制与属性复用**：复制 Custom/Dolly/Orbit/Crane/Follow/Recorded 片段后修改副本不影响原片段；右键“复制镜头属性 / 粘贴镜头属性”支持撤销且遵守轨道锁定。
- [ ] **播放、成片预览、导出与持久化**：正向播放、反向拖动、随机跳转、成片预览与视频导出一致；保存重开后完整恢复。
