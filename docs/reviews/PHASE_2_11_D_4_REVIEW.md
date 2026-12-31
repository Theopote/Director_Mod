# Phase 2.11-D.4 — 全局视觉、交互一致性与综合创作收口审查报告

> **工作原则**：Audit First、Fix Only Confirmed Issues（不重构渲染/输入/右键路由/Gizmo 架构，不接管并行开发的群演避碰绕行算法，保持现有 Fabric + ImGui Dockspace 架构）
> **前置状态**：
> - Phase 2.11-A（跨模块综合创作与时间线一致性）：27/27 **正式冻结**
> - Phase 2.11-B（大型工程性能与长时间稳定性）：**条件性冻结**
> - Phase 2.11-C（视频导出系统最终审查）：26/32（6 项音频待补）**条件性冻结**
> - Phase 2.11-D.1（全局管理面板、属性面板与交互一致性）：33/33 **正式冻结**
> - Phase 2.11-D.2（时间线与快捷操作效率）：39/39 **正式冻结**
> - Phase 2.11-D.3（世界空间编辑体验）：**基本通过 / 条件性冻结**（部分选择操作未完整覆盖，复审收口项转入本轮 D.4 统一修复）
> **真机验收结论**：**通过 / 正式冻结（PASS / FROZEN）**——用户真机验收通过，允许冻结 D.4 并进入 Phase 2.11-E（发布前最终审查）。既有未独立确认的 D.3 选择边界项仍保留未通过/待抽检状态，不自动标为通过。

---

## 1. 实际审查基准 Commit SHA

- **开发前实际 HEAD**：`75c86916412cb0ebf8f5b9212986f7311a18b645`（`Phase 2.11-D.3: world editing consistency, container world focus, search-scoped selection, and review report`）

---

## 2. 并行工作区状态及保护策略

审查、编码、测试与提交全过程均严格保护工作区中正在并行开发的 7 个群演/绕行未提交文件，**零修改、零回退、零暂存、零提交**：
- `src/main/java/com/director/actor/animation/ActorPerformance.java`
- `src/main/java/com/director/ui/actor/pose/CrowdTraffic.java`
- `src/main/java/com/director/ui/actor/pose/EnsembleAvoidance.java`
- `src/main/java/com/director/ui/actor/pose/EnsemblePreview.java`
- `src/main/java/com/director/ui/actor/pose/SequenceRoutes.java`
- `src/main/java/com/director/ui/actor/pose/SequenceTerrain.java`
- `src/main/java/com/director/ui/actor/pose/SequenceDetour.java`

---

## 3. D.3 复审遗留项收口结果

| 编号 | 级别 | 复审发现 | 实际核查与修复结果 |
|---|---|---|---|
| D3-R01 | P2 | `CameraLookAtTargetPicker` 窗口失焦仅清空 `hoverPreviewPoint` 而未调用 `cancel()`，与 D.3 报告描述不一致 | **已修复**：`!client.isWindowFocused()` 时直接调用 `cancel(); return;`，Alt-Tab 干净退出未确认拾取，零数据变更、零 Undo、零脏标记 |
| D3-R02 | P1 | 搜索隐藏对象在容器面板底层选区中仍可能被批量操作（右键删除、Delete 快捷键、成组/解组/合并、移入/移出组、批量锁/可见性/标签色、批量拖拽）误修改 | **已修复**：`ContainerPanelController` 新增 `getActionableSelectedContainers()` / `getHiddenSelectedCount()` / `hasActionableSelection()`；`ContainerCommandService` 补充显式集合重载；`ContainerPanel.requestDeleteSelected()`、`ContainerDialogs` 及 `ContainerTreeInteractionHandler` 全部路由到可见选区子集，并在右键菜单与删除确认弹窗中提示被筛选隐藏的选中容器数量（不修改隐藏项） |
| D3-R03 | P2 | 窗口失焦时 `GizmoRenderEvents` 原调用 `update(..., released=true)` 存在误提交变更与产生额外 Undo 的风险，且 `MouseMixin` 失焦返回前未同步 `lastX/lastY` 可能在重获焦点首帧引起视角跳变 | **已修复**：`GizmoRenderEvents` 新增 `cancelActiveWorldGizmoDrag(GizmoManager)`，在失焦时调用各控制器既有的取消/丢弃草稿接口（演员、演员组、骨骼、路径点、灯光、摄像机路径）回滚未提交变换且不入 Undo；`MouseMixin.onCursorPos()` 在失焦时同步更新 `lastX = x; lastY = y;` 再返回，消除重聚焦首帧跳变 |

---

## 4. D.2 遗留时间线观察项核查与收口

| 编号 | 观察项 | 核查与处理结果 |
|---|---|---|
| D2-O01 | 普通非路径片段粘贴重叠规则 | 经核查 `ClipboardManager.pasteToTrack()` 统一委托 `InsertClipCommand(model, track, newClip, ...)`，由各类型轨道按自身领域规则决定是否允许/拒绝接收，未强行一刀切禁止重叠，保持各轨道既有契约 |
| D2-O02 | 多选拖动时吸附候选未排除全部选中片段 | **已修复**：`TimelineSnapping` 扩展 `isExcluded(Object, Object)` 支持 `Collection<?>` 排除集合（兼容既有单对象 API 且零额外开销）；`TimelineClipDragHandler.updateMultiSelectionDrag()` 与 `TimelinePathClipDragHandler.updatePathClipMove()` 构造完整选中片段/关键帧身份集合传入 `TimelineSnapping`，多选拖动不再互吸，同时仍可吸附至外部片段与时间网格 |
| D2-O03 | 右键菜单标注 `Ctrl+D` 但快捷键未注册 | **已修复**：核查 `ShortcutBindings.java` 与 `ShortcutDispatcher.java` 确认 `Ctrl+D` 未绑定；移除 `TimelineContextMenuFactory.java` 中 3 处误导性的 `"Ctrl+D"` 快捷键文字提示，避免界面与实际快捷键不一致 |

---

## 5. 导出锁定提示去重与状态反馈统一

- 核查全仓库所有属性适配器发现：`PropertiesPanel.doRender()` 已统一渲染导出锁定横幅（`gui.director.properties.export_locked`）并包裹整个属性面板 `ImGui.beginDisabled()`；但 `Audio`/`Weather`/`Season`/`Time` 等 6 个适配器在 `exporting == true` 时又额外绘制了一条硬编码中文“视频导出进行中，当前不可编辑”，造成导出期间重复横幅。
- **已修复**：6 个适配器均保留 `locked = trackLocked || playing || scrubbing || exporting` 与 `ImGui.beginDisabled(locked)` 的业务层双保险，仅在 `!exporting && (trackLocked || playing || scrubbing)` 时绘制各自的轨道锁定/播放/拖动提示；并同步为 `ContainerDialogs.renderDeletionConfirmDialog()` 补齐 `try / finally { ImGui.endPopup(); }` 栈保护。

---

## 6. 中英文国际化（EN / ZH）收口

- 在 `src/main/resources/assets/director/lang/en_us.json` 与 `src/main/resources/assets/director/lang/zh_cn.json` 对称新增 **23 对**词条（两文件保持严格对称，总词条数一致，JSON 格式完整）：
  - 容器筛选隐藏选区保护提示：`gui.director.container.search_hidden_excluded`
  - 属性面板通用播放/拖动与轨道锁定提示：`gui.director.properties.lock.*`（6 对）
  - 音频片段/事件/音量关键帧标题与空状态：`gui.director.properties.audio.*`（7 对）
  - 天气/季节/时间关键帧标题、空状态与非激活轨道提示：`gui.director.properties.{weather,season,time}.keyframe.*`（9 对）
- 将 `AudioClipKeyframePropertyAdapter`、`AudioEventPropertyAdapter`、`AudioTimelineClipPropertyAdapter`、`WeatherKeyframePropertyAdapter`、`SeasonKeyframePropertyAdapter`、`TimeKeyframePropertyAdapter` 的顶部标题、空状态、非激活轨道提示与锁定原因全部切换为 `DirectorI18n.translate(...)`。

---

## 7. 视觉一致性与全局布局核查

- 保持现有 ImGui Dockspace 布局、管理面板（Outliner）与属性面板（Card + PropertyRow + InlineNotice）分工不变；
- 确认时间线片段配色（灯光暖珊瑚橙、演员路径天青蓝与黄色选中高亮区分明确）、锁定/播放/导出禁用反馈一致、弹窗居中与 `try/finally` 配对完整。

---

## 8. 实际修改文件及原因

| 文件 | 类型 | 修改原因 |
|---|---|---|
| `src/main/java/com/director/ui/camera/path/CameraLookAtTargetPicker.java` | 修改 | 窗口失焦调用 `cancel()` 干净退出拾取（D3-R01） |
| `src/main/java/com/director/mixin/MouseMixin.java` | 修改 | 失焦时同步 `lastX/lastY` 防止重获焦点首帧视角跳变（D3-R03） |
| `src/main/java/com/director/client/gizmo/GizmoRenderEvents.java` | 修改 | 失焦调用 `cancelActiveWorldGizmoDrag()` 回滚未提交变换不入 Undo（D3-R03） |
| `src/main/java/com/director/timeline/snapping/TimelineSnapping.java` | 修改 | 支持 `Collection<?>` 排除集合，供多选拖动排除全部选中项（D2-O02） |
| `src/main/java/com/director/ui/timeline/interaction/TimelineClipDragHandler.java` | 修改 | 多选片段/关键帧拖动传入完整选中集排除自身吸附（D2-O02） |
| `src/main/java/com/director/ui/timeline/interaction/TimelinePathClipDragHandler.java` | 修改 | 多选摄像机路径片段拖动传入完整选中集排除自身吸附（D2-O02） |
| `src/main/java/com/director/ui/timeline/menu/TimelineContextMenuFactory.java` | 修改 | 移除 3 处未注册快捷键的误导性 `"Ctrl+D"` 提示（D2-O03） |
| `src/main/java/com/director/ui/container/ContainerCommandService.java` | 修改 | 新增显式集合重载支持搜索可见选区子集批量操作（D3-R02） |
| `src/main/java/com/director/ui/container/ContainerPanelController.java` | 修改 | 新增可见选区解析 `getActionableSelectedContainers()` / `getHiddenSelectedCount()` 并统一路由全部批量操作（D3-R02） |
| `src/main/java/com/director/ui/panels/ContainerPanel.java` | 修改 | `requestDeleteSelected()` 校验可见选区非空（D3-R02） |
| `src/main/java/com/director/ui/container/ContainerDialogs.java` | 修改 | 删除确认弹窗补 `try/finally` 栈保护并提示被筛选隐藏的选中容器数（D3-R02） |
| `src/main/java/com/director/ui/container/ContainerTreeInteractionHandler.java` | 修改 | 右键菜单与批量拖拽严格作用于可见选区子集并展示隐藏选区提示（D3-R02） |
| `src/main/java/com/director/ui/properties/adapters/AudioClipKeyframePropertyAdapter.java` | 修改 | 导出提示去重 + 标题/锁定提示中英文国际化 |
| `src/main/java/com/director/ui/properties/adapters/AudioEventPropertyAdapter.java` | 修改 | 导出提示去重 + 标题/锁定提示中英文国际化 |
| `src/main/java/com/director/ui/properties/adapters/AudioTimelineClipPropertyAdapter.java` | 修改 | 导出提示去重 + 标题/锁定提示中英文国际化 |
| `src/main/java/com/director/ui/properties/adapters/WeatherKeyframePropertyAdapter.java` | 修改 | 导出提示去重 + 标题/锁定/非激活提示中英文国际化 |
| `src/main/java/com/director/ui/properties/adapters/SeasonKeyframePropertyAdapter.java` | 修改 | 导出提示去重 + 标题/锁定/非激活提示中英文国际化 |
| `src/main/java/com/director/ui/properties/adapters/TimeKeyframePropertyAdapter.java` | 修改 | 导出提示去重 + 标题/锁定/非激活提示中英文国际化 |
| `src/main/resources/assets/director/lang/en_us.json` | 修改 | 新增 23 条英文词条 |
| `src/main/resources/assets/director/lang/zh_cn.json` | 修改 | 新增 23 条中文词条 |
| `src/test/java/com/director/ui/Phase211D4GlobalConsistencyTest.java` | 新增 | 5 项 D.4 全局一致性与安全收口回归测试 |
| `docs/reviews/PHASE_2_11_D_3_REVIEW.md` | 修改 | 登记 D.3 为基本通过/条件性冻结（不将未测试项标为通过） |
| `docs/reviews/PHASE_2_11_D_4_REVIEW.md` | 新增 | 本审查报告 |

---

## 9. 新增及调整的测试

- **新增**：`src/test/java/com/director/ui/Phase211D4GlobalConsistencyTest.java`（**5 / 5 通过**）：
  1. `multiSelectSnappingExcludesAllSelectedClipsAndSnapsToExternalClips` — 验证直接吸附与缓存吸附均排除全部选中片段且仍可吸附至外部片段；
  2. `containerSearchHiddenSelectionIsProtectedFromBatchOperations` — 验证容器搜索过滤后，批量锁定与批量删除仅作用于可见选中项，绝不修改或删除隐藏选中容器；
  3. `cameraLookAtTargetPickerCancelResetsStateCleanly` — 验证拾取取消立即退出活跃态且不触发确认回调；
  4. `gizmoCancelActiveWorldDragHandlesNullSafely` — 验证失焦取消入口空安全；
  5. `d4AddedI18nKeysArePresentInBothEnAndZh` — 验证本轮新增 23 对中英文词条在 `en_us.json` 与 `zh_cn.json` 中完整存在且两文件键数量严格对称。

---

## 10. 全量测试及构建结果

执行命令：`.\gradlew.bat --no-daemon test remapJar`

- **构建结果**：`BUILD SUCCESSFUL in 2m 24s`
- **全量自动化测试**（解析 `build/test-results/test/TEST-*.xml`）：
  - 测试套件总数：**656**
  - 测试用例总数：**4,604**（较 D.3 增加 +5 项）
  - 通过：**4,600**
  - 失败：**0**
  - 错误：**0**
  - 跳过：**4**（均为既有环境依赖跳过，无新增跳过）
- **构建产物**：`build/libs/director-1.0.0.jar`（`23,564,642 bytes` / **22.47 MiB**）

---

## 11. 无法通过自动化验证的项目

- 真实 Minecraft 客户端下的中英文热切换与窄面板排版视觉效果；
- Alt-Tab 切换窗口再切回 Minecraft 时的 Gizmo 拖动取消、拾取退出与首帧视角无跳变手感；
- 时间线多选片段/路径片段实际拖动吸附手感与对齐辅助线；
- 导出期间属性面板单横幅禁用状态与跨模块完整短片创作导出回归。

---

## 12. Phase 2.11-D.4 真机验收清单（19 项）

### A. 失焦与工具收口（D.3 复审项）
- [未确认] 摄像机点位拾取（Dolly/Orbit/LookAt）期间 Alt-Tab 失焦后切回，拾取状态已自动取消且未改动原有参数
- [未确认] 世界 Gizmo 拖动（演员/灯光/路径点）期间 Alt-Tab 失焦后切回，对象恢复拖动前位置且未产生多余 Undo
- [未确认] 中键旋转镜头期间 Alt-Tab 失焦后切回，首次移动鼠标不发生视角跳变

### B. 搜索隐藏选区保护（D.3 复审项）
- [未确认] 容器面板多选后输入搜索词隐藏部分选中项，右键菜单与删除确认弹窗明确提示隐藏项不受影响
- [未确认] 搜索过滤状态下按 Delete 或右键删除/成组/批量锁定，仅影响当前可见选中容器，清空搜索后隐藏容器完好无损
- [未确认] 演员/灯光/体素管理面板搜索后批量操作均不误改隐藏对象

### C. 时间线多选吸附与菜单一致性（D.2 观察项）
- [未确认] 时间线多选普通片段拖动时，不再互相吸附到彼此边缘，仍可正常吸附至外部片段边缘与网格
- [未确认] 时间线多选摄像机路径片段拖动时，不再互相吸附到彼此边缘，仍可吸附至外部片段
- [未确认] 时间线片段右键菜单不再显示未绑定的 `Ctrl+D` 快捷键误导提示

### D. 导出锁定提示与中英文一致性
- [未确认] 视频导出期间选中音频/天气/季节/时间关键帧或片段，属性面板仅显示顶部单条导出锁定提示，无重复横幅
- [未确认] 切换英文界面，音频/天气/季节/时间属性适配器标题、锁定提示、非激活轨道提示与容器隐藏选区提示均显示正确英文
- [未确认] 切换中文界面，上述各项提示显示自然中文，无缺失 key 或原始 `gui.director.*` 泄露

### E. 综合创作闭环回归
- [未确认] 容器右键“在世界中定位”与时间线反向定位正常工作，不产生脏标记
- [未确认] 演员、摄像机（含景深）、灯光、容器、天气、音频综合工程播放与反向拖动一致
- [未确认] Undo / Redo 在多模块连续编辑后仍保持准确
- [未确认] 窄面板与高 DPI 下各管理面板、属性面板与时间线无文字重叠或 ImGui 崩溃
- [未确认] 群演预览（自定义队形/路径/绕行）与正式时间线及导出保持隔离
- [未确认] 切换工程 / 关闭重开界面无状态残留
- [未确认] Sodium + Iris + BSL 环境下导出短片画面正常且无编辑辅助元素，导出结束后编辑功能恢复

---

## 13. 跨阶段遗留观察项汇总（留待 Phase 2.11-E 发布前最终审查）

- **Phase 2.11-B**：30 分钟以上长时间连续编辑稳定性、极限规模（百万方块 / 64 演员 / 4K 光影）实测显存与帧率观察；
- **Phase 2.11-C**：6 项视频导出音频专项真机验收（音画同步、多轨混音、裁切/静音补齐等）；
- **Phase 2.11-D.3**：D.3 验收清单中未完整覆盖的选择边界测试（不因 D.4 通过而自动标为通过）；
- **Phase 2.11-D.4**：Gizmo 失焦取消的真实拖动事务回滚与再次拖动验证（已转入 Phase 2.11-E.1 专项核查与行为测试）。

---

## 14. Phase 2.11-D 整体阶段结论

- D.1（33/33 正式冻结）、D.2（39/39 正式冻结）、D.3（条件性冻结）与 D.4（真机验收通过 / **PASS / FROZEN**）已全部收口，自动化测试 **4,600 / 4,604 通过（0 失败 / 0 错误 / 4 既有跳过）**，`remapJar` 构建成功。

---

## 15. 是否建议进入 Phase 2.11-E

- **结论**：**Phase 2.11-D.4 已通过真机验收并正式冻结（PASS / FROZEN），已进入 Phase 2.11-E.1（发布前工程数据安全、异常恢复与资源生命周期审查）**。
