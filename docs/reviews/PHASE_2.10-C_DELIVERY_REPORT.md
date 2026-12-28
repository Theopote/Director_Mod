# Director_Mod — Phase 2.10-C 交付报告

> **阶段**：Phase 2.10-C — Lighting World Space Editing
> **状态**：**代码审查与 LS-01..LS-06 修复、世界空间辅助完善、自动化回归测试与 `remapJar` 构建已完成；Minecraft 真机验收为 Pending（不自行进入 Phase 2.10-D）**

---

## 1. 实际审查基线 Commit

| 项目 | 值 |
| --- | --- |
| 起始审查基线 | `585a0b0c603d26a12952f235d324211009a9cccd` (`origin/main`) |
| 上一阶段状态 | **Phase 2.10-B（33/33 真机验收通过）已正式标记为 PASS / Frozen**（已同步更新 `docs/reviews/PHASE_2.10-B_DELIVERY_REPORT.md`） |
| 历史冻结基线 | Phase 2.8 演员系统（PASS / Frozen）、Phase 2.9 摄像机系统（PASS / Frozen）、Phase 2.10-A 灯光基础（PASS / Frozen，38/38） |
| 修改边界遵守 | 未重写 `PointLightRuntime`，未重构 Sodium/Iris 兼容层，未新增渲染后端或新灯光类型，未重构全局 `GizmoManager`，未修改冻结的摄像机/演员/容器系统 |

---

## 2. 灯光世界空间编辑现状与修改范围

在 Phase 2.10-B 基线上，灯光系统已经具备基础世界放置、点击拾取、Gizmo 平移、聚光灯锥体线框与瞄准、以及 `LightEditContext` 统一位姿解析，但在世界编辑工具协作、取消状态机、关键帧偏离写入、多选 Gizmo 抑制、放置落点预览、面光源朝向与绑定灯只读提示方面存在明确隐患（即 `LS-01` 至 `LS-06`）。

本阶段在不改变既有渲染架构与面板布局的前提下，对以下五个核心文件做了增量收口：
- `src/main/java/com/director/ui/lighting/PointLightController.java`
- `src/main/java/com/director/lighting/LightEditContext.java`
- `src/main/java/com/director/lighting/PointLightMarkerRenderer.java`
- `src/main/java/com/director/lighting/PointLight.java`
- `src/main/java/com/director/mixin/KeyboardMixin.java`

---

## 3. LS-01 至 LS-06 核实结论与修复方案

| 编号 | 优先级 | 核实结论 | 落地修复方案 |
| --- | --- | --- | --- |
| **LS-01** | P1 | **确认存在抢占风险**：`PointLightController.update()` 自动激活分支仅检查导出/DirectorScreen/拖拽句柄，未检查其他世界工具与 Gizmo 所有权 | 新增纯函数守护 `PointLightController.canAutoActivate(...)` 与 `isOtherWorldToolActive()`，显式避让 `ToolRegistry.hasNonSelectionActiveTool()`、`ActorSelectionHub.isPlacingActor()`、`ActorWorldDragPlacer.isDragging()`、`CameraLookAtTargetPicker.isPicking()` 以及其他工具占用的 `GizmoManager`；处于空闲灯光编辑态时若其他世界工具接管则立即让出 |
| **LS-02** | P1 | **确认存在下一帧重挂 Bug**：`KeyboardMixin` 按 ESC 仅调用 `stop()` 未清选择也未记录退出态，导致下一帧 `update()` 立即重新挂载 Gizmo | 新增分层退出 `PointLightController.handleEscape()`（依次取消：瞄准拾取 → 放置模式/线灯草稿 → 当前 Gizmo 拖拽 → 退出灯光世界编辑）；`stop()` 记录 `dismissedUntilSelectionChange` 与 `dismissedSelectionPayload`，在用户未产生新选择前永不自动重挂；`KeyboardMixin` 仅在 `GLFW_PRESS` 时触发 `handleEscape()` |
| **LS-03** | P1 | **确认存在显示与写入不一致 Bug**：当选中 `LightKeyframe` 后播放头离开该关键帧时间戳或正在播放时，`resolveEffectiveLight` 显示当前时间采样位姿，但 `beginDrag()` 和 `tryAimAtCursor()` 仍直接写入远处的旧 `LightKeyframe` | 在 `LightEditContext` 新增统一判定 `isPinnedToSelectedKeyframe(model, lightId, payload, time)` 并同步用于显示（`resolveEffectiveLight`）与写入（`beginDrag`、`tryAimAtCursor`）；当未钉住当前关键帧时统一走 `resolveAutoKeyTarget(...)`（同时支持由选中 `LightKeyframe` 反查所属片段以消除多片段歧义），确保显示态与写入目标 100% 一致 |
| **LS-04** | P1 | **确认存在多选误挂单对象 Gizmo Bug**：多选灯光时 `PointLightEditor.selected()` 仍返回主选中灯，导致单对象 Gizmo 挂载到其中一个灯光上 | 在 `canAutoActivate`、`update()`、`attach()`、`beginDrag()` 全面检查 `PointLightEditor.isMultiSelected(owner)`，多选时主动卸载单对象 Gizmo，切回单选时自动恢复；`PointLightMarkerRenderer` 在多选时仅绘制轻量高亮菱形，不绘制多组完整范围球/聚光锥 |
| **LS-05** | P2 | **已核实并优化**：`attach()` 每帧无条件调用 `setTargetBox`/`setPivot` | 缓存 `lastGizmoPos`，当目标位置变化小于 `1e-10` 时跳过重复更新；播放与导出期间不触发多余放置预览计算 |
| **LS-06** | P2 | **已核实并完善**：线形灯世界选中单个锚点时缺少视觉区分，且缺少锚点增删不可变边界方法 | 暴露 `PointLightController.selectedAnchorIndex()`，在 `PointLightMarkerRenderer` 为当前选中锚点绘制青色高亮菱形；在 `PointLight` 新增不可变 `worldAnchor(int)`、`insertAnchor(int, LightPoint)`、`removeAnchor(int)`（严格校验 `2..128` 锚点边界与局部/世界坐标转换） |

---

## 4. 世界空间放置与取消交互

- **落点预览与最终位置完全一致**：抽取共用公式 `PointLightController.computePlacementPosition(hitPos, faceNormal)`（沿命中的方块法线外偏 `0.35` 格），由 `updatePlacementPreview()` 实时更新并由 `PointLightMarkerRenderer` 绘制绿色十字 + 水平落点环；线形灯绘制期间额外连接最后草稿点到预览落点。
- **防误触与生命周期清理**：鼠标悬停在 ImGui 面板或文本输入激活时清空预览并屏蔽场景点击；导出开始、Director 关闭、切换工程或切换世界时自动取消放置/瞄准/草稿并清理预览，不留下脏状态或无效 Undo 记录。

---

## 5. 各灯光类型世界空间辅助显示

| 灯光类型 | 未选中态 | 单选态 | 多选态 |
| --- | --- | --- | --- |
| **Point（点光源）** | 轻量中心十字（仅活跃片段内显示） | 高亮中心十字 + 三轴衰减范围球线框 | 轻量高亮菱形（无范围球遮挡） |
| **Spot（聚光模式）** | 轻量中心十字 | 中心瞄准轴 + 外锥环与 8 条母线 + 内柔边锥环 | 轻量高亮菱形 |
| **Line（线形灯光）** | 轻量锚点十字 + 折线 | 锚点十字 + 折线 + 当前选中锚点青色菱形高亮 + 范围辅助 | 轻量高亮菱形 |
| **Area（面光源）** | 轻量矩形框 + 中心十字 | 矩形发射框 + **正面法线方向箭头**（与 `LightGeometry` 法线一致）+ 范围辅助 | 轻量高亮菱形 |
| **Actor / Camera 绑定灯** | 不显示 | 仅在显式单选时按 `LightAttachments.resolve` 在绑定世界位姿显示只读青色菱形（及聚光锥/面法线），**不挂载世界 Gizmo、不破坏绑定** | 不显示 |

- **渲染隔离**：视频导出及成片预览（Program Preview）期间 `PointLightMarkerRenderer.shouldRenderMarkers(...)` 返回 `false`，所有编辑辅助图形完全隐藏。

---

## 6. 与其他世界编辑工具的协作策略

- `PointLightController` 绝不主动抢占已激活的非 Selection 工具（演员选择/姿态/路径、摄像机路径编辑）、演员放置/拖拽放置、摄像机目标拾取以及其他工具占用的 `GizmoManager`。
- 通过 `ToolRegistry.activate(...)` 切换到任意工具时，会调用 `PointLightController.stop()` 并设置 `dismissedUntilSelectionChange`，确保不会在下一帧自动抢回控制权。

---

## 7. 修改文件及原因清单

1. `src/main/java/com/director/ui/lighting/PointLightController.java`：实现 LS-01 工具所有权守护、LS-02 分层 ESC 取消与防重挂状态机、LS-03 关键帧显示/写入一致、LS-04 多选 Gizmo 抑制、LS-05 Gizmo 位置缓存、LS-06 选中锚点暴露及世界放置落点预览。
2. `src/main/java/com/director/lighting/LightEditContext.java`：新增 `isPinnedToSelectedKeyframe(...)` 统一判定，并在 `resolveAutoKeyTarget(...)` 中支持选中 `LightKeyframe` 归属片段消歧。
3. `src/main/java/com/director/lighting/PointLightMarkerRenderer.java`：新增面光源正面法线箭头、线灯选中锚点青色高亮、绑定灯光单选只读位姿提示、多选轻量高亮及放置落点实时预览。
4. `src/main/java/com/director/lighting/PointLight.java`：新增 `worldAnchor(int)`、`insertAnchor(int, LightPoint)`、`removeAnchor(int)` 并严格校验 `2..128` 锚点边界。
5. `src/main/java/com/director/mixin/KeyboardMixin.java`：ESC 仅在 `GLFW_PRESS` 时分发至 `PointLightController.handleEscape()`。
6. `src/test/java/com/director/lighting/Phase210CLightingWorldEditingTest.java`：新增 9 项 Phase 2.10-C 专项自动化回归测试。
7. `docs/reviews/PHASE_2.10-B_DELIVERY_REPORT.md`：更新 Phase 2.10-B 验收状态为 **PASS / Frozen（33/33）**。

---

## 8. 自动化测试清单与真实执行结果

执行命令：
```powershell
.\gradlew.bat --no-daemon test --tests "com.director.lighting.*" remapJar
```

| 测试套件 | 总数 | 通过 | 失败 | 错误 | 跳过 |
| --- | --- | --- | --- | --- | --- |
| `Phase210CLightingWorldEditingTest`（本阶段新增） | 9 | 9 | 0 | 0 | 0 |
| `Phase210BLightingObjectManagementTest` | 13 | 13 | 0 | 0 | 0 |
| `Phase210ALightingCoreAuditTest` | 14 | 14 | 0 | 0 | 0 |
| 其余 8 个 `com.director.lighting.*` 套件 | 93 | 93 | 0 | 0 | 0 |
| **合计（11 个灯光测试套件）** | **129** | **129** | **0** | **0** | **0** |

新增 `Phase210CLightingWorldEditingTest` 覆盖点：
1. `ls01_autoActivateRespectsAllWorldToolOwnershipGuards`
2. `ls02_dismissedLightSelectionDoesNotAutoReactivateNextFrame`
3. `ls03_selectedKeyframeDisplayAndWriteTargetStayConsistentAcrossScrubAndPlayback`
4. `ls04_multiSelectionSuppressesSingleObjectGizmo`
5. `ls05_placementPositionMatchesSurfaceOffsetAndMarkersHideInExportAndProgramPreview`
6. `ls06_lineLightWholeMoveSingleAnchorMoveAndBoundsValidation`
7. `spotlightAimAndConeHandleExtremeAnglesAndCoincidentTarget`
8. `areaLightNormalIsOrthogonalToEmitterPlaneAcrossOrientations`
9. `attachedLightPreservesBindingAndLockedTrackBlocksWorldEditWithoutBreakingPlayback`

---

## 9. 构建结果

- **Gradle 命令**：`.\gradlew.bat --no-daemon test --tests "com.director.lighting.*" remapJar`
- **构建结果**：`BUILD SUCCESSFUL in 32s`
- **产物路径**：`build/libs/director-1.0.0.jar`（大小 `22,597,913` 字节 / 约 `21.55 MiB`）

---

## 10. 已知边界与不纳入本阶段的内容

- 不包含灯光动画曲线编辑器、关键帧批量时间操作（归属 Phase 2.10-D）。
- 不包含属性面板整体重排与精简（归属 Phase 2.10-E）。
- 不包含新的世界空间旋转/缩放 Gizmo 模式或自定义全局 Gizmo 重构。
- 未在客户端实机中运行交互验收（记为 Pending）。

---

## 11. 风险评估

- **低风险**：全部修改限定在灯光世界空间控制器、位姿判定与编辑期线框渲染，不触及 `PointLightRuntime` 区块光照写入及 Sodium/Iris 兼容路径；所有既有 120 项灯光测试与 9 项新增专项测试全部通过。
- **需真机重点核实**：ESC 分层取消手感、多选切回单选后 Gizmo 恢复、演员/摄像机工具与灯光工具来回切换、以及面光源正面法线箭头在光影包下的清晰度。

---

## 12. 建议真机验收清单（状态：Pending）

- [ ] **工具互斥（LS-01）**：选中灯光后切换到演员放置 / 演员拖拽 / 摄像机路径编辑 / 摄像机目标拾取 / 选区工具，灯光 Gizmo 不抢占控制权。
- [ ] **ESC 分层取消（LS-02）**：依次验证聚光瞄准时按 ESC（仅取消瞄准）、放置/画线灯时按 ESC（取消放置不产生脏状态）、空闲编辑灯光按 ESC（卸载 Gizmo 且下一帧不自动重挂）。
- [ ] **关键帧偏离编辑（LS-03）**：选中 `t=0s` 灯光关键帧后拖动播放头至 `t=5s`，确认 Gizmo 位于 `t=5s` 采样位置；拖动 Gizmo 后在 `t=5s` 自动生成新关键帧，且 `t=0s` 原关键帧数值未被污染。
- [ ] **多选保护（LS-04）**：在灯光面板 Ctrl 多选 2+ 灯光，确认场景中不挂载单对象 Gizmo 且仅显示轻量高亮菱形；切回单选后 Gizmo 自动恢复。
- [ ] **放置落点预览**：进入点/面/线光源放置模式，确认绿色落点环与右键落点完全一致；线灯绘制时显示草稿预览连线；悬停面板时不显示/不误放置。
- [ ] **面光源与线光源辅助**：单选面光源可见矩形框 + 正面法线箭头；单选线光源并点击单个控制点时该点高亮青色菱形，单独拖拽仅移动该点，整体拖拽保持相对形状，Undo/Redo 正常。
- [ ] **绑定灯与锁保护**：选中绑定至演员/摄像机的灯光时仅显示只读青色提示（无 Gizmo，不解绑）；锁定轨道/分组阻止世界拖拽但播放与导出照常照明。
- [ ] **成片预览与导出**：切换成片预览及导出视频时所有编辑辅助线、落点环与 Gizmo 均不出现。
