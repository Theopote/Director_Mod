# Director Mod — Phase 2.10-F.1 交付报告

> **阶段名称**：Phase 2.10-F.1 — 特效运行时确定性与通用选择边界修复  
> **交付范围**：严格限定 F.0 审查报告中的 2 项问题（`F0-P1-04` 离线导出粒子预算确定性、`F0-P2-02` 通用场景选择工具摄像机路径拾取与动画灯光越界 Gizmo 边界）  
> **状态**：代码修改、自动化测试与 `remapJar` 构建完成；真机验收 **待验收**

---

## 1. 基线与最终提交信息

| 项目 | 信息 |
| --- | --- |
| 审查基线 Commit | `cc58465bb7736b37d5622249beafa2299b31a1db`（Phase 2.10-F.0 视觉特效全面审查报告） |
| 目标分支 | `main` |
| 交付 Commit | 见本报告提交记录（仅包含下方第 2 节列出的 8 个 F.1 文件，不包含任何工作区未提交的体素/方块库本地改动） |

---

## 2. 本轮实际修改文件清单

### 生产代码（5 个文件）
1. `src/main/java/com/director/core/animation/effect/BlockParticleBudget.java` — 拆分实时模式与离线导出隔离预算状态机，引入 50 ms 模拟时间窗口与辅助通道隔离
2. `src/main/java/com/director/export/video/VideoExportManager.java` — 在导出会话启动与 3 处收尾/异常处理路径中绑定 `beginExportSession()` / `endExportSession(sessionId)`
3. `src/main/java/com/director/export/video/VideoRenderPipeline.java` — 在 `prepareExportFrame(effectiveTime, settings)` 中同步写入当前导出帧模拟时间 `setExportFrame(effectiveTime, false)`
4. `src/main/java/com/director/ui/tools/SceneObjectPickController.java` — `pickVisibleCameraPath()` 改为按各可见摄像机片段自身空间路径采样，消除全局镜头切点重定向干扰
5. `src/main/java/com/director/ui/lighting/PointLightController.java` — 新增 `canAttachTransformGizmo(...)` 统一权限门控并在 `attach()` 与 `beginDrag()` 双端接入，修复 `ANIMATED_CLIP_OUTSIDE` 边界越权编辑

### 自动化测试（2 个文件）
6. `src/test/java/com/director/core/animation/effect/BlockParticleBudgetTest.java` — 保留全部 6 项既有测试，新增 11 项确定性离线导出预算专项测试（共 17 项，零 `Thread.sleep`）
7. `src/test/java/com/director/ui/tools/SceneObjectPickControllerTest.java` — 保留全部 6 项既有测试，新增 5 项摄像机路径拾取与动画灯光越界边界测试（共 11 项）

### 交付文档（1 个文件）
8. `docs/reviews/PHASE_2.10-F.1_DELIVERY_REPORT.md` — 本交付报告

---

## 3. `F0-P1-04` 修复证据（离线导出粒子预算确定性）

- **原缺陷根因**：`BlockParticleBudget.acquire(ClientWorld)` 始终以 `System.nanoTime() / 50_000_000L` 作为窗口键，离线视频导出期间单帧渲染耗时远大于或小于实时 50 ms 时，粒子预算随机器性能漂移，导致慢速机器每帧获得满额 2048 粒子、快速机器多帧挤占同一窗口。
- **修复实现**：
  - 在 `BlockParticleBudget` 内建立两套完全隔离的 `BudgetState`（`LIVE` 与 `EXPORT`），共享同一全局上限 `LIMIT = 2048` 与窗口尺度 `WINDOW_SECONDS = 0.05d`。
  - 新增 `simulationWindow(float simulationTimeSeconds)`：`floor((double) simulationTimeSeconds / 0.05d)`（非有限值安全回退 `0L`）。
  - 新增导出会话令牌 `beginExportSession()` / `endExportSession(long sessionId)` 与帧推进入口 `setExportFrame(float simulationTimeSeconds, boolean auxiliaryPass)`。
  - 在 `setExportFrame(...)` 跨越 50 ms 窗口边界时提前刷新 `EXPORT` 窗口计数与 `emitterUsed`，确保随后调用 `nextEmitter(n)` 时立即可见完整的剩余额度（修复窗口切换顺序风险）。
  - 辅助渲染通道（`auxiliaryPass == true`）直接返回 `false`，既不消耗也不重置主通道预算。

---

## 4. 实时模式与离线导出模式的时间源契约

| 运行模式 | 判定条件 | 窗口时间源 | 窗口长度 | 全局上限 | 状态隔离 |
| --- | --- | --- | --- | --- | --- |
| 实时编辑与成片预览 | `activeExportSessionId == 0L` | `System.nanoTime() / 50_000_000L`（真实墙钟） | 50 ms | 2048（方块特效 + 演员粒子共享） | 独立 `LIVE` 状态 |
| 离线视频导出（主通道） | `activeExportSessionId != 0L && !exportAuxiliaryPass && exportWindowValid` | `floor(simTimeSeconds / 0.05d)`（权威模拟时间） | 50 ms | 2048（方块特效 + 演员粒子共享） | 独立 `EXPORT` 状态 |
| 离线视频导出（辅助通道） | `activeExportSessionId != 0L && exportAuxiliaryPass` | 不推进/不重置 | — | 禁止消耗（恒返回 `false`） | 不污染 `EXPORT` / `LIVE` |

---

## 5. 24 / 30 / 60 FPS 下的预算行为分析

采用「按模拟时间划分 50 ms 窗口」而非「每导出一帧无条件重置 2048」后，不同帧率在相同时间线长度下的**每秒粒子总额度严格保持一致**（约 $20 \times 2048 = 40960$ 粒子/秒）：

- **60 FPS（帧间隔 ≈ 16.67 ms）**：`t = 0.000s, 0.0167s, 0.0333s` 三帧均落入窗口 `0`（`[0.00, 0.05)`），共享同一份 2048 预算；`t = 0.050s` 跨入窗口 `1` 后刷新。
- **30 FPS（帧间隔 ≈ 33.33 ms）**：`t = 0.000s, 0.0333s` 两帧共享窗口 `0`；`t = 0.0667s` 跨入窗口 `1` 后刷新。
- **24 FPS（帧间隔 ≈ 41.67 ms）**：`t = 0.000s, 0.0417s` 两帧共享窗口 `0`；`t = 0.0833s` 跨入窗口 `1` 后刷新。
- **同帧重复渲染**：对同一模拟时间 `t` 重复调用 `setExportFrame(t, false)` 不会刷新预算窗口，避免重渲染放大粒子量。
- **非零起点导出**：如导出起点为 `12.34s`，首帧直接初始化到窗口 `246`（`[12.30, 12.35)`），跨过 `12.35s` 进入窗口 `247`。

> **边界说明**：本修复保证离线导出粒子**预算分配**完全确定且与机器渲染速度解耦；Minecraft 原版粒子实体自身的随机偏移与生命周期仍属于原版机制，不在本阶段重写范围内。

---

## 6. 导出生命周期恢复机制（正常 / 取消 / 异常）

在 `VideoExportManager` 中与 `ExportCameraChunkStreamer` 同步维护 `particleBudgetSessionId`：
1. **导出启动**：调用 `BlockParticleBudget.beginExportSession()` 获取递增唯一 `sessionId`，清空 `EXPORT` 残留状态。
2. **正常结束 / 用户取消 / 导出失败**：在最终恢复路径中统一调用 `BlockParticleBudget.endExportSession(particleBudgetSessionId)` 并清零局部引用。
3. **客户端提交异常 / 无客户端回退路径**：在其余 2 处异常/早退分支同样执行 `BlockParticleBudget.endExportSession(particleBudgetSessionId)`。
4. **防误杀保护**：`endExportSession(sessionId)` 校验 `activeExportSessionId == sessionId`，旧会话的延迟释放绝不会错误终止新开启的导出会话。

---

## 7. 摄像机路径拾取修复证据（`F1-03`）

- **原缺陷根因**：`SceneObjectPickController.pickVisibleCameraPath()` 此前调用 `TimelineCameraController.resolveExportSample(t)` 采样路径点，在多摄像机轨道或存在镜头切点（`cameraCutTimes`）时会被全局切点重定向到另一条轨道，导致点击路径 A 却命中/无法命中正确片段。
- **修复实现**：
  - 新增 `sampleClipSpatialPositions(TimelineTrack, CameraPathClip)`，按片段类型直接采样其自身空间轨迹：`OrbitPathClip.samplePathPositions()`、`DollyPathClip.samplePathPositions()`、`CranePathClip.samplePathPositions()`、`RecordedPathClip.sampleCamera(t)`、`CustomPathClip` / `FollowPathClip` 使用 `clip.sample(t)` 并在必要时回退同轨道 `camCtrl.sampleTrackSnapshot(track, t)`。
  - 候选轨道以 `CameraPathRenderer.getInstance().resolveOverlayTargetTrack(model, selected)` 为优先，并补充其余可见且未静音的 `CAMERA` 轨道；显式跳过 `muted`、`!visible` 轨道及 `!clip.isEnabled()` 片段；`PROGRAM_PREVIEW` 或路径渲染器关闭时直接返回 `null`。

---

## 8. 动画灯光片段外编辑边界修复证据（`F1-04`）

- **原缺陷根因**：
  1. `PointLightController.attach()` 未校验 `ANIMATED_CLIP_OUTSIDE`、轨道锁、分组锁与导出状态，导致播放头位于带关键帧灯光片段之外时仍显示可拖动 Gizmo。
  2. `PointLightController.beginDrag()` 在 `ANIMATED_CLIP_OUTSIDE` 状态下由于 `resolveAutoKeyTarget(...)` 返回 `NONE`，会意外落入末尾分支并直接修改基础灯光对象，破坏动画编辑安全契约。
- **修复实现**：
  - 在 `PointLightController` 中新增纯静态权威判定 `canAttachTransformGizmo(TimelineModel, UUID, Object, float, int, boolean)`，直接复用 `LightEditContext.resolveEditContext(...)`、`isLightGroupLocked(...)`、`isClipEditLocked(...)` 及 `resolveAutoKeyTarget(...)`。
  - 在 `attach()` 中接入：不可编辑时自动注销 Gizmo（但保留灯光高亮、属性面板与世界定位）；当播放头重新进入有效片段区间 `[start, end]` 时，`update()` 自动重新挂载 Gizmo。
  - 在 `beginDrag()` 中同步接入同一门控，彻底阻断 `ANIMATED_CLIP_OUTSIDE`、锁定轨道/分组、多选及导出期间的拖拽写入。

---

## 9. 新增自动化测试明细（+16 项）

### `BlockParticleBudgetTest`（原有 6 项 + 新增 11 项 = 17 项，全部通过）
1. `exportSameSimTimeProducesIdenticalBudgetAcrossIndependentSessions` — 独立导出会话相同模拟时间预算完全一致
2. `exportMultipleFramesWithinSame50msWindowShareBudgetAt24_30_60Fps` — 24 / 30 / 60 FPS 同 50 ms 窗口内多帧共享 2048 预算（不逐帧无条件重置）
3. `exportCrossing50msSimulationWindowResetsBudgetCleanly` — 跨越 50 ms 模拟时间边界干净重置
4. `exportNonZeroStartTimeInitializesWindowCorrectly` — 非零起点时间（`12.34s`）窗口初始化与跨界
5. `exportRepeatedSameFrameDoesNotRefreshBudget` — 同帧重复渲染不刷新预算
6. `exportAuxiliaryPassNeitherConsumesNorResetsBudget` — 辅助渲染通道不消耗也不重置主预算
7. `exportBlockAndActorParticlesShareGlobal2048Budget` — 方块特效与演员粒子共享导出全局 2048 预算
8. `exportSessionsAreIsolatedAndStaleSessionIdIsIgnored` — 多次导出会话完全隔离且旧 sessionId 释放不影响新会话
9. `endingOrCancelingExportRestoresLiveBudgetCleanly` — 正常结束或取消导出后无缝恢复实时预算
10. `exportWorldSwitchResetsBudgetWithoutLeftover` — 导出中切换世界无状态残留
11. `exportNextEmitterAcrossWindowBoundarySeesFreshBudget` — 跨窗口边界后调用 `nextEmitter()` 立即可见完整剩余额度

### `SceneObjectPickControllerTest`（原有 6 项 + 新增 5 项 = 11 项，全部通过）
12. `pickVisibleCameraPathIgnoresGlobalCameraCutRedirection` — 多摄像机轨道存在全局镜头切点时仍按自身路径准确拾取各轨道片段
13. `pickVisibleCameraPathSkipsMutedHiddenAndDisabledClips` — 静音轨道、隐藏轨道及禁用片段不会被误拾取
14. `pickVisibleCameraPathResolvesOverlappingPathsDeterministicallyByNearestRayHit` — 重叠路径按射线最近距离确定性拾取
15. `animatedLightClipOutsidePlayheadIntervalBlocksGizmoAndReenablesInsideInterval` — 带关键帧灯光片段在播放头区间外禁止挂载 Gizmo，回到 `[start, end]` 后自动恢复；轨道锁、分组锁、多选与导出状态均阻断
16. `unkeyedClipAndLineLightAnchorRemainEditableWhenUnlocked` — 无关键帧灯光片段及线形灯锚点在未锁定时保持正常可编辑

---

## 10. 全量自动化测试与构建结果

- **执行命令**：`.\gradlew.bat --no-daemon test remapJar`
- **构建结果**：`BUILD SUCCESSFUL in 2m 30s`
- **XML 测试统计**（来源：`build/test-results/test/TEST-*.xml`）：

| 指标 | F.0 基线 | F.1 实测 | 变化 |
| --- | --- | --- | --- |
| 测试套件数 | 612 | **612** | 0 |
| 总用例数 | 4,250 | **4,266** | **+16** |
| 通过 | 4,246 | **4,262** | **+16** |
| 失败 | 0 | **0** | 0 |
| 错误 | 0 | **0** | 0 |
| 跳过（环境依赖） | 4 | **4** | 0 |

- **专项套件验证**：
  - `BlockParticleBudgetTest`：**17 / 17 通过**（0 失败，0 错误，0 跳过）
  - `SceneObjectPickControllerTest`：**11 / 11 通过**（0 失败，0 错误，0 跳过）
- **构建产物**：`build/libs/director-1.0.0.jar` — **22,800,220 bytes（21.74 MiB）**

---

## 11. 未解决问题与后续风险边界

- 本轮严格仅修复 `F0-P1-04` 与 `F0-P2-02`，以下 F.0 审查问题按计划保留至后续子阶段，本轮未做改动：
  - **Phase 2.10-F.2**：`F0-P1-01`（6 种方块特效参数控件缺失）、`F0-P1-03`（运动中方块与粒子位置错位）、`F0-P2-03`（粒子随机性与热路径日志）。
  - **Phase 2.10-F.3**：`F0-P2-01`（未接线后处理适配器占位代码）、`F0-P3-02`（景深过期翻译词条）。
  - **Phase 2.10-F.4**：`F0-P1-02`（特效 UI ImGui 栈保护）、`F0-P2-04`（特效预设覆盖与撤销安全）、`F0-P3-01`（特效剪贴板生命周期）。
- **已知边界**：`VideoRenderPipeline` 目前在主世界驱动路径调用 `setExportFrame(effectiveTime, false)`；若未来在独立深度/遮罩辅助渲染通道中引入直接粒子发射，需对应传入 `auxiliaryPass = true`（底层接口与单测已完备）。

---

## 12. 真机手工验收清单（当前状态：待验收）

> **说明**：以下项目均尚未在 Minecraft 客户端中进行真机手工测试，状态均为 `[待验收]`。

### A. 离线导出粒子预算确定性（`F0-P1-04`）
- [ ] `[待验收]` 同一工程在 30 FPS 与 60 FPS 分别导出包含大量方块建造/拆除粒子与演员粒子的片段，粒子密度分布整体一致，无因帧率翻倍导致的粒子暴增
- [ ] `[待验收]` 连续两次导出同一时间段工程，画面粒子数量级与节奏保持稳定一致
- [ ] `[待验收]` 导出中途取消后返回编辑视口，实时预览粒子生成立即恢复正常，无卡死或永久无粒子
- [ ] `[待验收]` 从非 0 秒起点（如 10 秒处）局部导出，首帧即正常生成粒子

### B. 通用场景选择工具摄像机路径拾取（`F1-03`）
- [ ] `[待验收]` 双摄像机轨道且配置镜头切点（Camera Cut）时，使用通用选择工具点击轨道 A / 轨道 B 的可见路径，均能准确选中被点击的那条轨道片段
- [ ] `[待验收]` 隐藏或静音摄像机轨道后，点击原路径位置不再误选该轨道片段
- [ ] `[待验收]` 切换至成片预览（Program Preview）模式后，点击视口不会误选隐藏的摄像机路径

### C. 动画灯光片段外编辑边界（`F1-04`）
- [ ] `[待验收]` 选中带关键帧的灯光片段，将播放头移至片段区间之外，在世界视口中点击/选中该灯光时仍可高亮片段并显示属性面板，但不出现可拖动 Gizmo，且不会误改基础灯光坐标
- [ ] `[待验收]` 将播放头拖回灯光片段区间 `[start, end]` 内，灯光 Gizmo 自动重新出现且可正常拖动打帧
- [ ] `[待验收]` 锁定灯光轨道或灯光分组后，即使播放头在片段内也不出现可拖动 Gizmo

---

## 13. 已冻结模块保护声明

本轮修改严格遵守冻结基线，未改动或重构以下已冻结子系统：
- Phase 2.8 演员系统核心运行时与动画状态机
- Phase 2.9 摄像机系统核心采样、播放与导出管线
- Phase 2.10-A 至 E.R 已冻结的灯光基础渲染、对象管理、动画采样、属性面板与批量编辑逻辑（仅在 `PointLightController` 补齐与 `LightEditContext` 一致的 Gizmo 权限门控）
- 工作区中用户未提交的体素图形与方块库本地改动完全未触碰、未暂存、未提交
