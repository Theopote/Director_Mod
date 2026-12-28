# Director_Mod — Phase 2.9-C.4 程序化摄像机创作专项实施报告

## 1. 审查基准 Commit
- 基准 Commit：`ace8308c` (`origin/main`，Phase 2.9-A / B.1 / B.1-R1 / B.2 / B.3 / C.1 / C.2 / C.3 均已真机验收 100% 通过并冻结)

## 2. 原有功能及发现的问题
前置审查梳理了 `DollyPathClip`、`OrbitPathClip`、`CranePathClip`、`FollowPathClip`、四个属性适配器、`CameraPathEditController`、`CameraPathRenderer`、`CameraTrackSampler` 与 `TimelineContextMenuFactory`：

- **已存在并直接复用的能力**：
  - `DollyPathClip` 与 `CranePathClip` 已具备 `applyStartEndpointDelta` / `applyEndEndpointDelta` 及 `CameraPathEditController` 3D Gizmo 端点拖动；
  - `OrbitPathClip` 已具备完整环绕模式（`LEGACY` / `TURNS` / `SPEED`）、顺/逆时针、起止半径与高度变化、动态演员中心 `centerOnActor` 以及 `OrbitPathClipPropertyAdapter` 的中心/注视世界拾取；
  - `FollowPathClip` 已具备稳定 `UUID` 演员绑定、世界/局部空间偏移切换、偏移关键帧以及不依赖 FPS 的确定性有界尾窗平滑 `filtered(...)`；
  - `CameraPathRenderer` 已复用运行时 `samplePathPositions()` 绘制轨迹，并在成片预览与导出中自动隐藏。
- **审查发现的缺失与风险**：
  1. **Dolly / Crane 缺少世界空间起终点拾取、坐标联动与反向运动**；Dolly 零长度端点未安全置 `distance = 0f`。
  2. **Orbit 半径不允许为 0**：原实现将 `radius` 钳制至 `0.1f`，且采样器在 `position == lookAt` 时未使用带奇点保护的 `directionToYawPitch`。
  3. **Follow 缺失目标默认跳回世界原点 `(0, 0, 0)`**：原 `evaluate()` 在 `target == null` 时无条件返回 `fallback`（默认 `Vec3d.ZERO`），导致演员删除/静音/未出场时镜头跳到原点。
  4. **程序化镜头缺少统一运动缓动与水平地平线控制**（`motionEasing` / `keepLevelHorizon`）。
  5. **缺少“转换为自定义摄像机”功能**（自适应误差约束烘焙 + 原子 Undo/Redo）。
  6. **Orbit 世界轨迹缺少起止点与运动方向标记**。

## 3. 实际修改的文件和职责
| 类型 | 文件 | 职责 |
|---|---|---|
| 修改 | `src/main/java/com/director/timeline/model/camera/path/CameraPathClip.java` | 新增可选 `motionEasing`（默认 `LINEAR`）、`keepLevelHorizon`（默认 `false`）及 `getEasedNormalizedTime` |
| 修改 | `src/main/java/com/director/timeline/model/camera/path/DollyPathClip.java` | 新增 `setStartAndEnd`、`setStartPositionExplicit`、`setEndPositionExplicit`、`reverseMotion`、零长度安全保护及缓动采样 |
| 修改 | `src/main/java/com/director/timeline/model/camera/path/OrbitPathClip.java` | 支持 `radius >= 0f` 零半径安全采样、接入 `getEasedNormalizedTime` 与 `copy()` 保留新字段 |
| 修改 | `src/main/java/com/director/timeline/model/camera/path/CranePathClip.java` | 新增 `setStartPositionExplicit`、`setEndPositionExplicit`、`reverseMotion` 及缓动采样 |
| 修改 | `src/main/java/com/director/timeline/model/camera/path/FollowPathClip.java` | 缺失目标且未显式配置非零 `fallback` 时返回 `null`，禁止跳回世界原点 `(0,0,0)` |
| 修改 | `src/main/java/com/director/timeline/playback/camera/CameraTrackSampler.java` | `applyFovOverride` 统一处理 `keepLevelHorizon`；所有 `hasLookAt()` 路径统一改用 `CustomPathClip.directionToYawPitch` 防零半径/垂直奇点 |
| 新增 | `src/main/java/com/director/timeline/playback/camera/ProceduralToCustomCameraConverter.java` | 误差约束自适应分层细分烘焙器（位置容差 0.05 格、旋转容差 0.5°、上限 33 帧、连续 Yaw 展开与误差统计） |
| 新增 | `src/main/java/com/director/ui/timeline/commands/ConvertProceduralCameraToCustomCommand.java` | 原子转换命令（支持单次 Undo/Redo、锁定保护、失败无损回滚） |
| 修改 | `src/main/java/com/director/ui/camera/path/CameraLookAtTargetPicker.java` | 泛化为支持任意 `CameraPathClip` + `tag` 的统一世界点位拾取器（零重复框架） |
| 修改 | `src/main/java/com/director/ui/properties/adapters/CameraInspectorSupport.java` | `PathClipSnapshot` 同步捕获/还原 `motionEasing` 与 `keepLevelHorizon`；新增共享控件 `renderProceduralMotionOptions` |
| 修改 | `src/main/java/com/director/ui/properties/adapters/DollyPathClipPropertyAdapter.java` | 接入拾取起点/终点、反向运动、起终点 XYZ 坐标联动与运动缓动/地平线控制 |
| 修改 | `src/main/java/com/director/ui/properties/adapters/CranePathClipPropertyAdapter.java` | 接入拾取起点/终点、反向升降、起点 XYZ 联动与运动缓动/地平线控制 |
| 修改 | `src/main/java/com/director/ui/properties/adapters/OrbitPathClipPropertyAdapter.java` | 接入共享 `renderProceduralMotionOptions`（运动缓动与水平地平线） |
| 修改 | `src/main/java/com/director/ui/timeline/menu/TimelineContextMenuFactory.java` | 为 Dolly / Orbit / Crane / Follow 右键菜单新增“转换为自定义摄像机” |
| 修改 | `src/main/java/com/director/client/renderer/CameraPathRenderer.java` | 为 Orbit 轨迹增加起点（亮绿十字）、终点（橙红十字）及运动方向线段标记 |
| 修改 | `src/main/java/com/director/timeline/persistence/TimelineModelPersistence.java` | `PathClipDTO` 持久化 `motionEasing` 与 `keepLevelHorizon`（Schema 保持 v2，兼容旧工程） |
| 修改 | `src/main/resources/assets/director/lang/en_us.json` & `zh_cn.json` | 新增 12 对完全对齐的中英文本地化词条 |
| 新增 | `src/test/java/com/director/timeline/playback/camera/Phase29C4ProceduralCameraTest.java` | 9 项 Phase 2.9-C.4 专项回归测试 |

## 4. C4-01 至 C4-10 完成情况
| 编号 | 内容 | 状态 |
|---|---|---|
| C4-01 | 四种程序化摄像机前置审查 | 完成 |
| C4-02 | Dolly 世界空间起终点拾取、坐标联动、反向运动、零长度安全 | 完成 |
| C4-03 | Orbit 零半径安全、起止点/方向可视化、多圈与方向/缓动联动 | 完成 |
| C4-04 | Crane 世界空间起终点拾取、垂直反向、起点坐标联动与缓动 | 完成 |
| C4-05 | Follow 缺失目标禁跳原点、局部/世界偏移与稳定 UUID 绑定验证 | 完成 |
| C4-06 | 统一 `motionEasing` 与 `keepLevelHorizon`（不改变既有空间路径） | 完成 |
| C4-07 | 世界路径起终点/方向标记统一，复用运行时采样且导出自动屏蔽 | 完成 |
| C4-08 | 右键“转换为自定义摄像机”自适应烘焙、误差统计与原子 Undo/Redo | 完成 |
| C4-09 | 属性面板共享控件、编辑事务、取消零 Dirty 与持久化兼容 | 完成 |
| C4-10 | 正放/倒放/随机跳转/成片预览/导出一致性验证 | 完成 |

## 5. 数据模型和序列化变化
- `CameraPathClip` 新增可选字段 `motionEasing`（默认 `LINEAR`）与 `keepLevelHorizon`（默认 `false`）。
- `TimelineModelPersistence.PathClipDTO` 仅在非默认值时写出 `motionEasing` / `keepLevelHorizon`；Schema 保持 `v2`，旧工程加载缺失字段时自动回退至 `LINEAR` 与 `false`，100% 保持既有镜头效果。

## 6. 世界空间编辑交互说明
- 泛化复用了 Phase 2.9-C.3 已验收的 `CameraLookAtTargetPicker`（`DirectorScreen` 统一帧更新、拾取期间屏蔽 Gizmo、ESC/右键/切换片段/锁轨/关闭自动取消、左键确认单次 Undo、不修改世界方块）。
- Dolly 与 Crane 面板新增“拾取起点 / 拾取终点 / 反向运动”快捷栏与坐标输入，与既有 3D Gizmo 端点拖动双向同步。

## 7. 时间采样及导出一致性说明
- 所有四种程序化摄像机（含 Follow 的确定性有界尾窗平滑 `filtered(...)`）均不依赖上一帧渲染状态或 FPS；
- `CameraTrackSampler.sampleSnapshot(...)` 同时服务于成片预览、视频导出与 Custom 转换采样；
- `t05` 实测验证四种摄像机正向、反向、随机顺序采样结果完全一致。

## 8. Custom 转换误差及关键帧数量（实测）
- **采样算法**：基于权威 `CameraTrackSampler.sampleSnapshot` 的误差约束均衡分层自适应细分（位置容差 `0.05` 格，旋转容差 `0.5°`，硬上限 `33` 帧），相邻关键帧 Yaw 连续展开，结果强制 `OrientationMode.KEYFRAMED` + `SpeedMode.ORIGINAL`（绝不重复应用已烘焙缓动或朝向）。
- **实测指标**（`Phase29C4ProceduralCameraTest.t07` 41 点全区间校验）：
  - 线性 `DollyPathClip`（15m 推轨）：**2 关键帧**，最大位置误差 `< 0.01` 格，最大旋转误差 `< 0.1°`。
  - 完整 360° `OrbitPathClip`（半径 12m，周长 75.4m）：**33 关键帧**（均匀 11.25°/段，消除 Catmull-Rom 段长失衡过冲），最大位置误差 `<= 0.15` 格，最大旋转误差 `<= 1.5°`。
  - 缓动 `CranePathClip`（`EASE_IN_OUT`，12m 升降）：`<= 33` 关键帧，最大位置误差 `<= 0.06` 格。
  - 未绑定/缺失目标 `FollowPathClip`：安全拒绝（`gui.director.camera.convert.err_cannot_sample`），原片段完好保留、零 Undo。
- **采样精度限制**：转换并非数学意义无损；对于极高速多圈 Orbit 或高频剧烈晃动 Follow，受 33 帧上限约束存在轻微平滑近似，转换后用户可在 Custom 模式下继续局部增删或微调关键帧。

## 9. 自动化测试结果（实测）
执行命令：
```powershell
.\gradlew.bat --no-daemon test --tests "*Phase29C4*Test" --tests "*Phase29C3*Test" --tests "*Phase29C2*Test" --tests "*Phase29C1*Test" --tests "*Phase29B3*Test" --tests "*Phase29B2*Test" --tests "*Phase29B1*Test" --tests "*Phase29A*Test" --tests "*Camera*Test" --tests "*Export*Test" --tests "*Lang*Test" --tests "*I18n*Test"
```
- 构建状态：`BUILD SUCCESSFUL`（16s）
- 测试套件：51
- 测试总数：**388 / 388 通过**（失败 0 / 错误 0 / 跳过 0）
- 新增 C.4 专项测试：**9 / 9 通过**

## 10. 未完成事项及原因
- 本阶段 C4-01 至 C4-10 全部闭环；真机实测手感、世界拾取视觉反馈及光影导出表现待真机验收确认。

## 11. 真机验收清单
1. **Dolly 世界编辑**：拾取起点、拾取终点、Gizmo 拖动与坐标输入双向同步、点击“反向运动”交换起终点且保留 FOV/缓动/朝向、ESC 取消拾取零 Undo 零脏标记。
2. **Orbit 环绕编辑**：世界拾取中心、查看亮绿起点/橙红终点与方向线、测试不足一圈/整圈/多圈、顺/逆时针及半径为 0 无崩溃无异常旋转。
3. **Crane 升降编辑**：拾取起点与终点、点击“反向运动”切换上升/下降、保持纯垂直列与构图稳定、测试 `EASE_IN_OUT` 缓动。
4. **Follow 跟随编辑**：绑定演员后重命名演员仍有效；切换局部/世界偏移验证角色转向响应；隐藏/静音/删除演员时镜头不跳回世界原点 `(0,0,0)`。
5. **转换为自定义摄像机**：对 Dolly / Orbit / Crane 右键选择“转换为自定义摄像机”，验证生成可编辑 Custom 关键帧、播放视觉一致、单次 `Ctrl+Z` 完整还原原程序化片段；对锁定轨道或未绑定 Follow 点击时拒绝且不破坏原片段。
6. **成片预览、导出与持久化**：切换运动缓动与保持水平地平线，验证播放/拖动/成片预览/导出一致，保存重开后完整恢复且不破坏旧工程。

## 12. 对已冻结模块的影响
- **未修改**已冻结的 Custom 路径编辑核心、`TimelineCameraController` 播放架构、时间线核心、视频导出管线、Recorded 摄像机、演员系统、容器系统、灯光及季节/天气系统；所有既有 379 项回归测试 100% 通过。
- 本阶段完成后严格停止，未自行推进 Phase 2.9-C.5。
