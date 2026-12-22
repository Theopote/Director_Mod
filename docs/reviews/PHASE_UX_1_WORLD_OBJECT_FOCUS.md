# Director Phase UX.1 — World Object Focus 世界对象快速定位专项开发报告

## 1. 开发基线与仓库状态

- **开发基线 Commit SHA**：`55021d078b6c3a307c5757397f620ca9d896dca8`
- **前置 R3 状态核验**：开发前 `git status` 工作区干净，Phase 2.7.3-R3 修改已包含在 `55021d0` 基线中，本专项未覆盖任何既有工作。
- **当前状态**：已完成 UX.1.1 – UX.1.4 全部实现与全量自动化验证（工作区待提交）。

---

## 2. 现有架构审查结果

1. **编辑视角与拍摄摄像机控制权**：
   - Director 通过 `CameraRenderOverride.get().isTimelineOwner()` / `isPlayerOwner()` 明确区分两套视角所有权：
     - `isTimelineOwner() == true`：时间线拍摄摄像机（`TimelineCameraController`）控制渲染视角（播放、拖动、拍摄镜头预览、视频导出）。
     - `isPlayerOwner() == true`：玩家编辑视角控制渲染视角。
   - 现有 `PlayerCameraRecorder.restorePlayer()` 已确立客户端集成服务端下安全移动宿主机编辑视角的标准路径：校验 `server.isHost`、世界维度、世界边界、已加载区块、玩家碰撞箱净空，再经 `serverPlayer.networkHandler.requestTeleport(x, y, z, yaw, pitch)` 提交。
   - 因此 World Object Focus 复用同一安全机制，仅移动玩家编辑视角（并扣除 `player.getStandingEyeHeight()` 使相机眼点精准落在取景位置，且若 `allowFlying` 自动启用飞行防坠落），绝不触碰拍摄摄像机轨道、关键帧或镜头路径。
2. **统一右键菜单入口**：
   - `TimelineContextMenuFactory.createClipMenu(TimelineClip clip, TimelineTrack track)` 是容器、演员、体素、灯光、音频等所有片段的统一右键菜单构建入口；`TimelineContextMenuController` 已负责右键时同步片段选中状态。
3. **辅助渲染与导出隔离**：
   - `DirectorRendererRegistry.renderContainerBounds()` 仅在 `isDirectorActive()` 期间渲染编辑辅助线；`ContainerBoundsRenderer.drawBoxEdges(...)` 可直接复用用于 3 秒临时天蓝色包围盒高亮，并在高亮渲染器中额外检查 `!VideoExportManager.getInstance().isExporting()`，确保不进入视频导出画面且不修改 Sodium/Iris 渲染管线。
4. **四类对象空间数据模型**：
   - 容器：`Container.getBoundingBox()` 自带边界缓存，且 `Container.getLevelKey()` 记录维度，与建造/拆除当前可见方块数无关。
   - 体素：`VoxelClip.sample(float time)` 返回插值后的 `VoxelGraphic.Pose`，`VoxelRenderer` 的精确矩阵顺序为 `translate(pose) -> rotateY(yaw) -> rotateX(pitch) -> rotateZ(roll) -> scale(scale)`，局部包围盒为 `[offsetX, offsetY, -depth/2] .. [offsetX+width, offsetY+height, depth/2]`。
   - 灯光：`LightTimelineClip.sample(PointLight base, float time)` 支持只读采样（含禁用灯光）；支持 `POINT` / `AREA` / `LINE` 三类几何。
   - 演员：`EntityClipSampler.sampleSnapshot(float time)` 是纯只读姿态查询（不触发事件、不创建或移动实体）。

---

## 3. 实际修改与新增文件清单

### 新增文件

| 文件路径 | 职责 |
|---|---|
| `src/main/java/com/director/client/focus/WorldFocusTarget.java` | 统一的只读空间目标描述（`ObjectType`、稳定 ID、名称、维度、中心、包围盒、方向、采样时间），不持有实体或 World 强引用 |
| `src/main/java/com/director/client/focus/WorldFocusCameraFraming.java` | 纯数学自动取景算法、统一时间采样 `clamp(playhead, start, end)` 与有界 45° 俯瞰候选视角生成器 |
| `src/main/java/com/director/client/focus/WorldFocusTargetResolver.java` | 四类片段（Container、Voxel、Light、Actor）的统一只读空间目标解析器与菜单支持判定 |
| `src/main/java/com/director/client/focus/WorldFocusService.java` | 定位主控服务：模式守卫、维度/区块/安全空间检查、编辑视角提交、失败反馈、生命周期清理与可测试 `FocusEnvironment` 抽象 |
| `src/main/java/com/director/client/focus/WorldFocusHighlightOverlay.java` | 3 秒临时天蓝色包围盒高亮叠加层（复用 `ContainerBoundsRenderer.drawBoxEdges`，带末尾 0.6s 淡出，严格屏蔽导出） |
| `src/test/java/com/director/client/focus/PhaseUx1WorldObjectFocusTest.java` | Phase UX.1 专项自动化回归测试（8 项，覆盖全部核心场景） |

### 既有文件最小改动（6 文件，+17 / -1 行）

| 文件路径 | 修改说明 |
|---|---|
| `src/main/java/com/director/ui/timeline/menu/TimelineContextMenuFactory.java` | 在 `createClipMenu()` 顶部为四类空间片段统一注入「在世界中定位 / Focus in World」菜单项 |
| `src/main/java/com/director/client/renderer/ContainerBoundsRenderer.java` | 将 `drawBoxEdges(...)` 放宽为 `public static` 供 `WorldFocusHighlightOverlay` 复用 |
| `src/main/java/com/director/client/renderer/pipeline/DirectorRendererRegistry.java` | 在 `renderContainerBounds()` 中追加调用 `WorldFocusHighlightOverlay.getInstance().render(...)` |
| `src/main/java/com/director/client/DirectorClientController.java` | 在 `forceDeactivateDirectorMode()` 与 `onClientDisconnect()` 中清理临时定位高亮 |
| `src/main/resources/assets/director/lang/zh_cn.json` | 新增 `gui.director.timeline.context.focus_in_world = "在世界中定位"` |
| `src/main/resources/assets/director/lang/en_us.json` | 新增 `gui.director.timeline.context.focus_in_world = "Focus in World"` |

---

## 4. 四类对象的位置解析策略

统一采样时间：`sampleTime = clamp(playheadTime, clipStartTime, clipEndTime)`（播放头本身保持不动）。

| 对象类型 | 解析入口 | 空间与包围盒策略 | 状态隔离保障 |
|---|---|---|---|
| **Container** | `ContainerManager.getContainer(boundContainerId)` + `container.getBoundingBox()` | 使用完整方块集合缓存包围盒 `[min, max+1]`，不依赖当前建造/拆除进度或可见状态 | 不遍历全量方块、不放置/删除方块、不修改容器状态 |
| **Voxel** | `VoxelClip.sample(sampleTime)` | 按与 `VoxelRenderer` 严格一致的 `T · Ry · Rx · Rz · S` 变换 8 个局部角点求世界 AABB | 只读采样，不重建体素网格或纹理 |
| **Light** | `LightTimelineClip.sample(base, sampleTime)` | `POINT` 按本体 Gizmo 半径 `0.65` 取景（绝不按照明 `range` 拉远）；`AREA` 按灯体宽高（上限 8 格）+ 朝向向量；`LINE` 按锚点包络 | 灯光关闭时照常定位，不强制开灯 |
| **Actor** | 独立临时 `new EntityClipSampler(actorTrack).sampleSnapshot(sampleTime)` | 优先取 `sample.enabled` 下的插值脚底位置并构建标准人形包围盒（宽 `0.9`、高 `1.9`）；未生成/已离开时只读回退至 `EntitySpawnClip` 或 `EntityTransformClip` 已有坐标 | 严格只读，不创建/移动实体，不改动演员动画/所有权/生命周期 |

---

## 5. 编辑摄像机控制权与隔离策略

- **仅允许移动编辑视角**（宿主机玩家视角），通过 `serverPlayer.networkHandler.requestTeleport(...)` 执行。
- **严格禁止修改**：拍摄摄像机轨道、摄像机关键帧、镜头路径、播放头时间、动画片段区间、容器与音频关联、世界方块、演员与灯光实体状态、工程 dirty 标志、Undo/Redo 历史栈。
- **模式守卫**：
  - 视频导出期间（`VideoExportManager.isExporting()`）：禁用并拒绝定位。
  - 时间线播放期间（`model.isPlaying()`）：禁用并拒绝定位。
  - 拍摄镜头预览期间（`CameraRenderOverride.isTimelineOwner()`）：拒绝定位并提示用户切换回编辑视角。
  - 多人远端服务器（`client.getServer() == null`）：拒绝并明确提示当前环境不支持本地视角定位，不伪造坐标也不发送 `/tp` 聊天指令。

---

## 6. 自动取景算法说明（Auto Framing）

1. **目标半径**：取包围盒半对角线 `r = 0.5 * sqrt(dx² + dy² + dz²)`，点状对象保底 `MIN_TARGET_RADIUS = 0.75`。
2. **双轴视场适配**：同时计算垂直半视场 `halfV` 与水平半视场 `halfH = atan(tan(halfV) * aspectRatio)`，按 `VIEWPORT_PADDING = 1.25` 计算：
   $$d = \mathrm{clamp}\!\left(\max\!\left(\frac{1.25\,r}{\sin(\text{halfV})},\;\frac{1.25\,r}{\sin(\text{halfH})}\right),\; 3.5,\; d_{\max}\right)$$
   其中 $d_{\max} = \max(16,\; 0.75 \times \text{viewDistanceChunks} \times 16)$，避免超大型建筑拉出渲染距离。
3. **45° 俯瞰与保留水平朝向**：保留用户当前水平 `yaw`，俯仰角设为 `+45°`（Minecraft 坐标系中向下俯视 45°），使相机眼点位于 `targetCenter - forward(yaw, 45°) * d`。
4. **有界安全候选搜索**：最多尝试 11 个确定性候选姿态（首选当前 `yaw@45°` → `±45° / ±90° / ±135° / 180°` → `60°` 更陡俯角与适度拉近），逐个校验世界边界、已加载区块与 `isSpaceEmpty`；若全部不可用，保留原始视角并提示失败。

---

## 7. 异常处理与性能策略

- **异常全覆盖**：世界为空、Director 已关闭、对象删除/未绑定、跨维度目标、目标坐标 `NaN/Infinity`、空包围盒、目标区块未加载、全部候选位置被遮挡时均安全返回失败提示，不传送至原点、不崩溃、不残留高亮或控制权。
- **性能保障**：一次性按需触发，零每帧全工程扫描，零每帧全量包围盒重算，容器直接复用 `getBoundingBox()` 缓存，不重建动画计划/音频/体素网格/灯光资源。

---

## 8. 自动化测试与全量构建结果

执行命令：`.\gradlew.bat test build --rerun-tasks`

| 指标 | 实际结果 |
|---|---|
| 构建状态 | `BUILD SUCCESSFUL in 1m 30s` |
| Test Suites | `477` |
| Total | `2,900` |
| Passed | `2,897` |
| Failures | `0` |
| Errors | `0` |
| Skipped | `3`（均为 `FFmpegVideoEncoderIntegrationTest`，未计入通过数） |

新增专项测试 `PhaseUx1WorldObjectFocusTest`（8 项全部通过）：
- 时间采样边界与 NaN/Infinity 防护
- 容器隐藏/拆除完成/跨区块完整缓存包围盒解析
- 体素动态姿态插值、90° 旋转与 2x 缩放后的世界包围盒变换
- 禁用灯光定位与按本体 Gizmo 取景（排除 `range=32`）、面光方向、线光锚点包络
- 演员只读动态采样与片段前/后回退位置解析
- 大小目标自动取景、渲染距离上限、横竖屏宽高比适配与 45° 俯瞰几何校验
- 非法坐标/空目标/音频片段过滤
- 导出/播放/拍摄预览/跨维度/全遮挡守卫、候选视角回退、拍摄相机/播放头/工程状态/撤销栈零修改验证、3 秒高亮过期与世界切换清理

---

## 9. 冻结模块保护情况

未触碰以下全部冻结模块：
- B.3 渲染管线、`WholeContainerRenderSections`、大型容器虚实方块交接
- Sodium / Iris 兼容层
- 摄像机路径插值与硬切算法
- 天气与光照核心求值/渲染逻辑
- 视频导出核心管线与 FFmpeg 编码器
- 音频生成与 A2 自动分轨系统
- 演员系统运行时与重构（继续延期）
- 容器跨轨道自由拖拽与唯一性机制

---

## 10. 真机验收清单

1. **四类片段右键菜单**：在容器、演员、体素、灯光片段上右键均可见统一的「在世界中定位 / Focus in World」；在音频片段上右键不显示该菜单。
2. **容器定位**：在建造开始前（隐藏状态）、建造进行中、拆除完成后分别定位小型容器与大型建筑容器，确认 45° 俯瞰完整取景、3 秒天蓝色高亮显示并自动淡出、播放头与建筑状态不变。
3. **体素与灯光定位**：对移动/旋转/缩放中的体素图形及关闭状态的大范围点光源/面光源执行定位，确认定位位置与当前播放头钳制时间一致，点光源不会因 `range=32` 拉得过远，灯光保持关闭。
4. **演员定位**：在演员出现前、移动途中分别定位，确认近距离完整显示演员且不提前生成或移动实体。
5. **隔离与模式守卫**：在播放中、预览拍摄镜头中、视频导出中尝试定位，确认被拦截并提示原因；定位成功后确认拍摄相机关键帧、播放头、未保存状态与 `Ctrl+Z` 撤销栈完全未改变；临时高亮绝不出现在导出视频中。
6. **遮挡与退出清理**：对地下/室内目标执行定位，确认自动切换至无遮挡观察方向或失败保持原视角；关闭 Director 或退出世界后高亮立即清除。

---

## 11. 已知限制与剩余风险

1. **编辑视角移动采用直接切换**：当前 Director 尚无独立的编辑自由相机平滑补间通道，按规范第一版采用集成服务端安全传送直接切换编辑视角，未引入复杂相机动画系统。
2. **多人远端服务器限制**：无集成服务端（`client.getServer() == null`）时无法直接移动宿主机玩家视角，当前明确提示不支持，不发送服务端 `/tp` 指令。
3. **演员纯非空间片段限制**：若某演员轨道完全不含 `EntitySpawnClip` 且无任何含坐标的 `EntityTransformClip` 关键帧，定位将明确返回「无法解析有效世界坐标」而不伪造坐标。
