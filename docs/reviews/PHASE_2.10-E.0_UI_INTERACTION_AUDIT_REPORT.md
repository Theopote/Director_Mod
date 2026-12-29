# Director_Mod — Phase 2.10-E.0 灯光 UI、编辑交互与创作工作流专项审查报告

> **阶段**：Phase 2.10-E.0 — 灯光 UI、编辑交互与创作工作流纯代码审查（零生产代码修改）
> **状态**：**`AUDIT COMPLETE / PENDING REVIEW`**（审查完成，等待评审确认后再进入 Phase 2.10-E.1）
> **审查原则**：仅基于当前仓库实际源码与全新执行的自动化基线测试结果出具事实结论；不修改任何生产代码，不伪造未执行的视觉/真机验收结论。

---

## 1. 当前分支与基准 Commit SHA

| 项目 | 值 |
| --- | --- |
| 当前分支 | `main` |
| 基准 Commit SHA | `fff30d70e2c6cea2e257fa5a48d00d60edf83622` |
| 基准提交说明 | `Phase 2.10-D.R: harden preset command guards, add integration regression tests and delivery report` |
| 本地工作区说明 | 审查期间工作区存在用户未提交的体素/方块库本地改动（未触碰、未暂存），所有灯光源码均处于 `fff30d7` 干净基线状态 |

---

## 2. Phase 2.10-D.R 冻结记录

| 阶段 | 真机验收记录 | 锁定提交 | 最终冻结状态 |
| --- | --- | --- | --- |
| **Phase 2.10-D.1** | 21 / 21（100%） | `4e1156c` 及交互收口提交 | **PASS / FROZEN** |
| **Phase 2.10-D.2** | 22 / 22（100%） | `f20a5b7` | **PASS / FROZEN** |
| **Phase 2.10-D.R** | 用户反馈“基本通过”（未补填逐项复选框） | `fff30d7`、`6a2365d`、`7a7c000` | **PASS WITH NOTES / FROZEN**（已同步更新 `docs/reviews/PHASE_2.10-D.R_DELIVERY_REPORT.md`） |
| **已冻结基线边界** | Phase 2.10-A / B / C / D 底层采样、动画引擎、世界编辑与渲染器 | 保持冻结 | 本阶段（2.10-E）仅聚焦 UI、属性归属、交互状态与 ImGui 健壮性 |

---

## 3. 灯光 UI 架构清单（E0-01）

| 类名与路径 | 职责 | 关键方法 | 数据源 | 写入目标 | 选择状态依赖 | 命令链路 |
| --- | --- | --- | --- | --- | --- | --- |
| `LightsPanel` (`src/main/java/com/director/ui/panels/LightsPanel.java`) | 灯光资产管理 Dock 面板（创建、搜索、分组、列表、单选/多选操作、分组增益/错峰） | `renderContent`, `renderCreateToolbar`, `renderGroups`, `renderLightRow`, `renderGroupAssignment`, `renderGroupControls`, `renderStagger` | `TimelineModel.getPointLights()`, `getLightGroupSettings()`, `PointLightEditor.selectedIds()` | 基础灯光资产、分组名、分组增益/错峰/锁定、新建/复制/删除灯光 | `PointLightEditor.selectedIds(model)`, `uiSelection()` | `PointLightEditor.*`, `SetLightGroupCommand`, `SetLightGroupSettingsCommand`, `DeletePointLightCommand` |
| `PointLightPropertyAdapter` (`src/main/java/com/director/ui/properties/adapters/PointLightPropertyAdapter.java`) | 选中基础 `PointLight` 对象（或灯光多选）时的属性面板适配器 | `renderProperties`, `renderMultiSelection` | `TimelineModel.getPointLight(id)`, `PointLightEditor.selectedIds()` | 单选写基础 `PointLight` 与 `LightRig`；多选写分组与批量删除 | `SelectionType.POINT_LIGHT` + `PointLightEditor.selectedIds` | `PointLightParameterEditing.preview/finish`, `PointLightEditor.assignGroup/deleteLights` |
| `LightTimelineClipPropertyAdapter` (`src/main/java/com/director/ui/properties/adapters/LightTimelineClipPropertyAdapter.java`) | 选中时间线 `LightTimelineClip` 时的属性面板适配器 | `renderProperties`, `renderAnimationPresetsCard`, `flushPendingTransactions` | `LightTimelineClip`, `TimelineModel.getPointLight(clip.lightId())`, `model.getCurrentTime()` | 片段起止时间、淡入淡出、灯光效果、动画预设、无帧时回退基础灯、有帧时自动打帧与装备绑定 | `SelectionType.CLIP` (`LightTimelineClip`) | `MoveClipCommand`, `ChangeLightClipFadeCommand`, `ChangeLightClipEffectCommand`, `LightAnimationPresets.apply`, `PointLightParameterEditing.previewAutoKey` |
| `LightKeyframePropertyAdapter` (`src/main/java/com/director/ui/properties/adapters/LightKeyframePropertyAdapter.java`) | 选中单个 `LightKeyframe` 时的属性面板适配器 | `renderProperties`, `selectKeyframe`, `flushPendingTimeDrag` | `LightKeyframe`, 所属 `LightTimelineClip`, 基础 `PointLight` | 关键帧时间、插值模式、关键帧参数快照、删除关键帧 | `SelectionType.KEYFRAME` (`LightKeyframe`) | `MoveClipKeyframeCommand`, `ChangeClipKeyframeInterpolationCommand`, `RemoveClipKeyframeCommand`, `PointLightParameterEditing.previewKeyframe` |
| `LightParameterControls` (`src/main/java/com/director/ui/properties/adapters/LightParameterControls.java`) | 共用的灯光核心参数表单（启用、位置、亮度、范围、衰减、面光宽高、聚光张角/柔边、Yaw/Pitch、对齐视角/拾取目标） | `render`, `resetOnRightClick` | 传入的 `PointLight`（基础灯 / 采样快照 / 关键帧值） | 通过回调 `Consumer<PointLight>` 交由调用方路由（基础灯 / 自动打帧 / 关键帧） | 间接由外层适配器决定 | `PointLightParameterEditing.preview` / `previewAutoKey` / `previewKeyframe` |
| `LightRigControls` (`src/main/java/com/director/ui/properties/adapters/LightRigControls.java`) | 灯光名称、聚光开关、**重复的聚光张角/柔边/Yaw/Pitch/瞄准按钮**、发光体尺寸、跟随目标（无/摄像机/演员）、线灯端点编辑 | `render` | `PointLight` + `LightEditContext.resolveEffectiveLight(...)` | 名称/聚光开关/发光体尺寸/绑定写基础灯；张角/柔边/Yaw/Pitch 路由至 `PointLightParameterEditing.previewActiveEdit` | 主动读取 `uiSelection().getSelectionPayload()` | `PointLightEditor.change`, `PointLightParameterEditing.previewActiveEdit` |
| `LightEffectControls` (`src/main/java/com/director/ui/properties/adapters/LightEffectControls.java`) | 灯光周期效果控件（无/呼吸/闪烁/脉冲及速度、幅度、相位） | `renderLive` | `LightTimelineClip.effect()` | 片段级 `LightEffect` | 由 `LightTimelineClipPropertyAdapter` 传入 | `ChangeLightClipEffectCommand`（经 `flushPendingTransactions` 提交） |
| `TimelineContextMenuFactory` (`src/main/java/com/director/ui/timeline/TimelineContextMenuFactory.java`) | `LIGHT` 轨道空白处右键菜单（新建点光源/聚光灯/线光源/面光源片段） | `buildTrackMenu` | `TimelineModel`, 目标 `TimelineTrack`, 点击时间 | 新建灯光资产并在目标轨道创建时间线片段 | 当前轨道与右键时间 | `PointLightEditor.createLightOnTrack(...)` |
| `PointLightController` (`src/main/java/com/director/ui/lighting/PointLightController.java`) | 世界空间放置、点选、Gizmo 挂载与拖动、聚光瞄准拾取、ESC 分层取消 | `update`, `handleClick`, `startPlacement`, `startAimPicking`, `cancelDrag` | `LightEditContext.resolveEffectiveLight`, `GizmoManager` | 放置新灯、更新位置/朝向/端点（自动路由基础灯或关键帧） | `PointLightEditor.selectedIds`, `uiSelection()` | `PointLightEditor.*`, `PointLightParameterEditing.*` |
| `PointLightEditor` & `PointLightParameterEditing` (`src/main/java/com/director/ui/lighting/`) | 灯光编辑门面与统一事务控制器（实时预览、防重复撤销、ESC 回滚、自动打帧路由） | `select`, `createLight`, `duplicateLight`, `deleteLights`, `assignGroup`, `preview`, `previewAutoKey`, `previewKeyframe`, `finish`, `cancel` | `TimelineModel`, `LightEditContext` | 所有灯光资产与关键帧写操作 | 读写 `TimelineModel` 与 `uiSelection()` | `TimelineCommandBridge.execute(...)` |
| `AbstractPanel` (`src/main/java/com/director/ui/panels/AbstractPanel.java`) | ImGui 面板基类，包裹 `beginWindow` / `renderContent` / `endWindow` 及异常前日志 | `render` | ImGui 状态 | 仅窗口框架 | 无 | 无 |

---

## 4. 属性归属矩阵（E0-03）

| 属性 | 归属层级 | 当前 UI 入口 | 实际写入目标 | 是否支持关键帧 | 多选行为 | 锁定拦截 | Undo/Redo | 持久化 | 重复或歧义问题 |
| --- | --- | --- | --- | --- | --- | --- | --- | --- | --- |
| **名称 (`name`)** | A. 基础对象 | `LightsPanel` 行内重命名 + `LightRigControls` | `PointLight.name` | 否 | 禁用/仅单选 | 分组锁/导出拦截 | 支持 | JSON 持久化 | 入口双处但合理（列表快改+属性详情） |
| **灯光类型 (`type`)** | A. 基础对象 | 创建时决定（点/聚/线/面），不可热切 | `PointLight.type` | 否 | N/A | 导出拦截 | 创建可撤销 | JSON 持久化 | 无歧义（聚光本质是 `POINT`+`rig.spotlight=true`） |
| **启用 (`enabled`)** | A/C（对象默认+关键帧覆盖） | `LightParameterControls`（列表无快捷开关） | 基础灯 / 关键帧 / 自动打帧 | 是 | 仅单选 | 轨道锁/分组锁/导出 | 支持 | JSON 持久化 | 列表仅显示 `[关]` 不可一键切换 |
| **位置 (`x, y, z`)** | A/C | `LightParameterControls` + 世界 Gizmo | 基础灯 / 关键帧 / 自动打帧 | 是 | 仅单选（Gizmo 不支持多选） | 轨道锁/分组锁/导出 | 支持 | JSON 持久化 | 无帧片段编辑直接改基础灯，缺少醒目上下文徽章 |
| **亮度 (`brightness`)** | A/C | `LightParameterControls` | 基础灯 / 关键帧 / 自动打帧 | 是 | 仅单选 | 轨道锁/分组锁/导出 | 支持 | JSON 持久化 | 同上 |
| **范围 (`range`)** | A/C | `LightParameterControls` | 基础灯 / 关键帧 / 自动打帧 | 是 | 仅单选 | 轨道锁/分组锁/导出 | 支持 | JSON 持久化 | 同上 |
| **衰减 (`falloff`)** | A/C | `LightParameterControls` | 基础灯 / 关键帧 / 自动打帧 | 是 | 仅单选 | 轨道锁/分组锁/导出 | 支持 | JSON 持久化 | 同上 |
| **面光源尺寸 (`width, height`)** | A/C | `LightParameterControls`（仅 `AREA`） | 基础灯 / 关键帧 / 自动打帧 | 是 | 仅单选 | 轨道锁/分组锁/导出 | 支持 | JSON 持久化 | 正常（已在 2.10-A 清除聚光误显） |
| **聚光开关 (`rig.spotlight`)** | A. 基础对象 | `LightRigControls` | `PointLight.rig.spotlight` | 否 | 仅单选 | 分组锁/导出 | 支持 | JSON 持久化 | 正常 |
| **聚光张角 (`rig.angle`)** | A/C | **`LightParameterControls` + `LightRigControls`（重复！）** | 基础灯 / 关键帧 / 自动打帧 | 是 | 仅单选 | 轨道锁/分组锁/导出/片段外拦截 | 支持 | JSON 持久化 | **严重重复**：同一面板上下卡片重复渲染 |
| **聚光柔边 (`rig.softness`)** | A/C | **`LightParameterControls` + `LightRigControls`（重复！）** | 基础灯 / 关键帧 / 自动打帧 | 是 | 仅单选 | 轨道锁/分组锁/导出/片段外拦截 | 支持 | JSON 持久化 | **严重重复**：同一面板上下卡片重复渲染 |
| **朝向 (`yaw, pitch`)** | A/C | **`LightParameterControls` + `LightRigControls`（重复！）** | 基础灯 / 关键帧 / 自动打帧 | 是 | 仅单选 | 轨道锁/分组锁/导出/片段外拦截 | 支持 | JSON 持久化 | **严重重复**：含 `对齐当前视角` 与 `拾取照射目标` 两按钮均重复 |
| **发光体尺寸 (`emitterSize`)** | A. 基础对象 | `LightRigControls` | `PointLight.rig.emitterSize` | 否 | 仅单选 | 分组锁/导出 | 支持 | JSON 持久化 | 正常 |
| **跟随绑定 (`actorId` / 摄像机)** | A. 基础对象 | `LightRigControls` | `PointLight.rig.actorId` | 否 | 仅单选 | 分组锁/导出 | 支持 | JSON 持久化 | 正常 |
| **线光源控制点 (`segments/points`)** | A/C | `LightRigControls` + 世界控制点拖拽 | 基础灯 / 关键帧 / 自动打帧 | 是 | 仅单选 | 轨道锁/分组锁/导出 | 支持 | JSON 持久化 | 正常 |
| **片段起止时间 (`start, end`)** | B. 片段 | 时间线拖拽 + `LightTimelineClipPropertyAdapter` | `LightTimelineClip` | 否 | 时间线多选平移 | 轨道锁/分组锁/导出 | 支持 | JSON 持久化 | 正常 |
| **淡入淡出 (`fadeIn, fadeOut`)** | B. 片段 | `LightTimelineClipPropertyAdapter` | `LightTimelineClip` | 否 | 仅单选 | 轨道锁/分组锁/导出 | 支持 | JSON 持久化 | 正常 |
| **周期效果 (`effect`)** | B. 片段 | `LightTimelineClipPropertyAdapter` (`LightEffectControls`) | `LightTimelineClip.effect` | 否 | 仅单选 | 轨道锁/分组锁/导出 | 支持 | JSON 持久化 | 正常 |
| **动画预设 (`presets`)** | B. 片段（快捷生成器） | `LightTimelineClipPropertyAdapter` | 写入片段 `fade`/`effect` 或生成标准 `LightKeyframe` | 间接生成 | 仅单选 | 轨道锁/分组锁/导出 | 原子单步 Undo | 复用标准字段 | `isVideoExportActive()` 存在 fail-open（见 DR-R01） |
| **关键帧时间与插值** | C. 关键帧 | 时间线关键帧 + `LightKeyframePropertyAdapter` | `LightKeyframe` | 本身即关键帧 | 仅单选 | 轨道锁/分组锁/导出 | 支持 | JSON 持久化 | 正常 |
| **分组名 (`group`)** | D. 分组 | **`LightsPanel` 底部 + `PointLightPropertyAdapter` 多选卡片（重复！）** | `PointLight.group` | 否 | 支持批量成组/移出 | 源/目标分组锁拦截 | 支持 | JSON 持久化 | 双面板均维护独立 `groupInput` 状态 |
| **分组增益/错峰/分组锁** | D. 分组 | `LightsPanel`（标题锁图标 + 底部 `renderGroupControls`/`renderStagger`） | `LightGroupSettings` / 组内片段起始时间 | 否 | 仅当单选组内某灯时底部可见 | 分组锁拦截 | 支持 | JSON 持久化 | 多选或仅点分组头时无法看到分组增益与错峰面板 |
| **世界辅助显示（球/锥/线/Gizmo）** | E. 编辑器辅助 | 自动随选中与时间线可见性切换；成片预览与导出隐藏 | 仅渲染器态，不写工程 | N/A | 多选隐藏单灯 Gizmo | 锁定态仍可查看辅助 | N/A | 不持久化 | 正常 |

---

## 5. 编辑交互状态矩阵（E0-04）

| 场景 / 状态 | 选中态 (`uiSelection` + `selectedIds`) | 属性面板显示 | 世界辅助与 Gizmo | 播放头 / 键盘 / 鼠标行为 | 存在问题 |
| --- | --- | --- | --- | --- | --- |
| **时间线选中无关键帧灯光片段** | `CLIP` + 对应 `lightId` | 片段卡片 + **嵌套调用 `PointLightPropertyAdapter`** | 显示当前灯光辅助与 Gizmo | 改参数直接写基础灯（`base_hint`） | **重复渲染标题与锁定提示**，且聚光参数重复出现两次（`E0-P1-02`/`E0-P1-03`） |
| **时间线选中有关键帧灯光片段（播放头在片段内）** | `CLIP` + 对应 `lightId` | 片段卡片 + `当前时间参数（自动打帧）` + 关键帧列表 + `装备与绑定` | 显示采样位置辅助与 Gizmo | 拖动参数或 Gizmo 自动在播放头打帧/覆写 | `装备与绑定` 仍重复渲染聚光 4 参数+2 按钮；缺少顶部醒目编辑模式徽章 |
| **时间线选中有关键帧灯光片段（播放头在片段外）** | `CLIP` + 对应 `lightId` | `当前时间参数` 显示禁用提示；`装备与绑定` 禁用张角/朝向 | 显示灯光辅助 | 正确拦截写基础灯（D-05） | 正常，但可配合顶部上下文徽章让用户一眼明白原因 |
| **时间线选中单个灯光关键帧** | `KEYFRAME` + 对应 `lightId` | 关键帧导航/时间/插值 + `LightParameterControls` | 显示该关键帧姿态与 Gizmo | 改参数仅写该关键帧；点击 `上一帧/下一帧` 自动跳播放头 | 删除帧路径缺少 `try/finally` 栈保护（`E0-P1-02`） |
| **在 `LightsPanel` 单选灯光** | `POINT_LIGHT` + 1 `lightId` | `PointLightPropertyAdapter`（参数 + 装备与绑定） | 挂载 Gizmo 与范围辅助 | 改参数写基础灯光对象 | 聚光灯同样重复渲染 4 参数+2 按钮（`E0-P1-03`） |
| **在 `LightsPanel` 多选灯光（Ctrl/Shift/组全选）** | `POINT_LIGHT` + N `lightIds` | `PointLightPropertyAdapter` 切换为安全批量操作卡 | 隐藏单灯 Gizmo，保留标记 | 仅允许成组/移出/批量删除 | **若存在搜索过滤词，隐藏的已选灯光仍会参与批量删除/成组**（`E0-P2-02`） |
| **世界空间点击灯光 / 拖拽 Gizmo** | 同步 `POINT_LIGHT` 或维持当前 `CLIP`/`KEYFRAME` | 与当前编辑上下文同步；Gizmo 拖拽期间锁定属性面板防冲突 | 高亮选中轴并实时刷新照明 | 松手合并为单步 Undo；ESC 取消并回滚 | 正常（Phase 2.10-C 已验收） |
| **灯光放置模式 / 聚光瞄准拾取模式** | 保持原选或放置后选中新灯 | 放置模式高亮对应工具按钮；瞄准模式按钮变为“取消拾取目标” | 世界预览标记/瞄准射线 | LMB 确认，RMB/ESC 退出 | 正常 |
| **拖动时间线 / 播放与暂停** | 维持选中 | 播放头移动时 `LightTimelineClipPropertyAdapter` 实时采样更新显示 | 辅助标记与 Gizmo 跟随当前采样位姿 | 播放/拖动不产生 Dirty 与 Undo | 正常 |
| **锁定状态（轨道锁 / 分组锁）** | 允许选中与查看 | 顶部 `InlineNotice` 说明原因，编辑控件置灰 | 允许查看辅助，禁止 Gizmo 拖拽 | 播放与导出不受锁定影响 | `LightsPanel.renderGroupAssignment` 存在多层 `beginDisabled` 无 `try/finally`（`E0-P1-01`） |
| **视频导出进行中** | 只读查看 | 顶部提示导出中不可编辑，所有编辑控件置灰 | 隐藏全部编辑辅助与 Gizmo | 后端拦截修改；预设入口有 `DR-R01` 弱点 | 需收紧 `LightAnimationPresets.isVideoExportActive()`（`E0-P2-04`） |

---

## 6. 已确认问题列表（按优先级分级）

### P0（阻塞 / 崩溃）
- 本轮纯代码审查 **未发现可稳定复现的 P0 崩溃缺陷**（此前 `7a7c000` 已修复关键帧列表并发修改导致的 ImGui ID 栈崩溃）。

### P1（高优先级：ImGui 栈安全与核心界面混乱）

#### `E0-P1-01`：`LightsPanel.renderGroupAssignment` 存在未受 `try/finally` 保护的 `ImGui.pushID/popID` 与多层 `beginDisabled/endDisabled`
- **优先级**：P1
- **文件与方法**：`src/main/java/com/director/ui/panels/LightsPanel.java` — `renderGroupAssignment()`（L416–L490，特别是 L460–L476）
- **源码证据**：`for (int i = 0; i < existingGroups.size(); i++) { ImGui.pushID("qgrp_" + i); ... ImGui.popID(); }` 以及外层嵌套的 `ImGui.beginDisabled(anySourceLocked)` / `beginDisabled(targetLocked)` / `beginDisabled(!anyGrouped)` 均未采用 `try/finally` 配对；与 `7a7c000` 已加固的 `renderGroups`、`renderLightRow`、`renderGroupControls` 不一致。
- **实际影响**：一旦循环内或禁用区块内抛出异常，将导致 ImGui ID 栈或禁用栈失衡，进而触发客户端渲染崩溃。
- **复现条件**：点击快捷分组按钮或分组输入时若底层命令抛出异常即会泄漏栈状态。
- **建议修复**：将 `pushID/popID` 与每一层 `beginDisabled/endDisabled` 统一包裹在 `try/finally` 中。
- **目标子阶段**：**Phase 2.10-E.1**（ImGui 栈健壮性与属性/面板清理）
- **对已冻结模块影响**：无（纯 UI 面板防护）。
- **验收方式**：代码静态审查 + 单元测试 + 客户端压力点击验证。

#### `E0-P1-02`：无关键帧灯光片段复用 `PointLightPropertyAdapter` 导致重复标题/锁定提示，且多处 `Card.end()` / `beginDisabled` 缺少 `try/finally`
- **优先级**：P1
- **文件与方法**：
  - `src/main/java/com/director/ui/properties/adapters/LightTimelineClipPropertyAdapter.java` — `renderProperties()`（L264–L268）、`renderAnimationPresetsCard()`（L322–L398）
  - `src/main/java/com/director/ui/properties/adapters/LightKeyframePropertyAdapter.java` — `renderProperties()`（L105–L119）
- **源码证据**：
  1. `LightTimelineClipPropertyAdapter.java:264-268` 在 `keys.isEmpty()` 时直接调用 `baseProperties.renderProperties(base)`，而 `PointLightPropertyAdapter.renderProperties()`（L53–L58）会再次绘制 `UITheme.title(Icons.LIGHTBULB + " " + current.name())` 与 `InlineNotice`，导致同一属性面板中出现两个相同标题和两条重复锁定提示。
  2. `LightTimelineClipPropertyAdapter.renderAnimationPresetsCard()`（L327–L397）与 `LightKeyframePropertyAdapter` 删除关键帧提前 `return false` 路径（L105–L119）均未使用 `try/finally` 保护 `beginDisabled/endDisabled` 与 `Card.end()`。
- **实际影响**：选中无关键帧灯光片段时属性面板排版割裂、重复显示标题与锁提示；异常路径存在 ImGui 栈泄漏风险。
- **复现条件**：任意时间线点击一个未打关键帧的灯光片段，属性面板立刻出现双标题。
- **建议修复**：将 `PointLightPropertyAdapter` 的参数+装备渲染拆出无标题内部方法（如 `renderBaseCards(...)`）供无帧片段复用；统一为 `renderAnimationPresetsCard` 与 `LightKeyframePropertyAdapter` 加上 `try/finally`。
- **目标子阶段**：**Phase 2.10-E.1**
- **对已冻结模块影响**：无（不改变任何数据读写与采样语义）。
- **验收方式**：真机选中无帧/有帧灯光片段及关键帧核对排版与删除操作。

#### `E0-P1-03`：聚光灯的 4 项核心参数与 2 个瞄准按钮在同一属性面板中重复渲染两次，且缺少明确的编辑上下文指示
- **优先级**：P1
- **文件与方法**：
  - `src/main/java/com/director/ui/properties/adapters/LightParameterControls.java`（L69–L111）
  - `src/main/java/com/director/ui/properties/adapters/LightRigControls.java`（L86–L139）
  - `src/main/java/com/director/ui/properties/adapters/PointLightPropertyAdapter.java`（L59–L66）
  - `src/main/java/com/director/ui/properties/adapters/LightTimelineClipPropertyAdapter.java`（L264–L313）
- **源码证据**：`LightParameterControls` 在 `showSpotlightCone` / `showOrientation` 条件下渲染了 `cone_angle`、`cone_softness`、`yaw`、`pitch`、`对齐当前视角`、`拾取照射目标`；同时紧随其后的 `LightRigControls` 在 L86–L139 **原样再次渲染了这 4 个滑条与 2 个按钮**。无论是选中基础聚光灯、无帧聚光片段，还是展开了“装备与绑定”的有帧聚光片段，用户都会在同一个属性面板看到两套完全重合的聚光参数控件。同时，面板顶部缺少直观的“当前编辑层级”标识（基础对象 vs 片段自动打帧 vs 单关键帧）。
- **实际影响**：属性面板冗长、视觉重复，用户容易误以为上下两组张角/朝向对应不同层级（例如误以为上面是动画、下面是基础值，实际两者在动画片段下都走同一路由）。
- **复现条件**：创建任意聚光灯，在属性面板展开“属性”与“装备与绑定”卡片即可立即看到重复控件。
- **建议修复**：明确职责分工——`LightParameterControls` 独占全部可动画光学/朝向参数（含聚光张角、柔边、Yaw/Pitch 与瞄准工具），`LightRigControls` 仅保留不可动画的对象级装备属性（名称、聚光开关、发光体尺寸、跟随绑定、线灯端点）；并在三种适配器顶部增加统一、紧凑的编辑上下文徽章/提示条。
- **目标子阶段**：**Phase 2.10-E.1**
- **对已冻结模块影响**：无（`PointLightParameterEditing` 路由与关键帧采样保持冻结不变）。
- **验收方式**：真机分别核对聚光灯、点光源、面光源、线光源在基础对象/无帧片段/有帧片段/单关键帧四种上下文下的属性面板。

---

### P2（中优先级：工作流冗余、搜索多选一致性与防御性收紧）

#### `E0-P2-01`：`LightsPanel` 承担过多参数编辑职责，且与 `PointLightPropertyAdapter` 多选卡片重复维护批量分组/删除 UI
- **优先级**：P2
- **文件与方法**：
  - `src/main/java/com/director/ui/panels/LightsPanel.java` — `renderGroupAssignment()`（L416–L490）、`renderGroupControls()`（L492–L532）、`renderStagger()`（L534–L559）
  - `src/main/java/com/director/ui/properties/adapters/PointLightPropertyAdapter.java` — `renderMultiSelection()`（L70–L145）
- **源码证据**：左侧 `LightsPanel` 底部同时塞入分组输入框、快捷分组按钮、复制/删除/批量删除按钮、分组增益滑条、错峰点亮起始/间隔滑条；而右侧属性面板在多选灯光时又渲染了几乎一模一样的“成组/加入分组/移出分组/批量删除”卡片。此外，`renderGroupControls` 与 `renderStagger` 仅在单选组内某灯时出现，选中同组多个灯或仅展开分组头时反而消失。
- **实际影响**：左侧管理列表空间被挤压、职责不清；用户在不同面板看到两套批量操作入口，且调整整组增益/错峰时必须先刻意退回单选。
- **建议修复**：收紧 `LightsPanel` 为纯粹的对象管理面板（创建、搜索、分组列表、快捷操作/右键菜单），将分组级参数（分组增益/错峰）或批量分组操作按统一入口收敛（例如在选中同组单灯或同组多灯时均可访问，消除无意义的重复输入框）。
- **目标子阶段**：**Phase 2.10-E.2**
- **对已冻结模块影响**：无。
- **验收方式**：真机检查单选、同组多选、跨组多选时左右面板的布局简洁度与操作步数。

#### `E0-P2-02`：`LightsPanel` 搜索过滤后，隐藏在过滤结果外的已选灯光仍会参与批量删除/成组；且列表缺少快捷启用/禁用切换
- **优先级**：P2
- **文件与方法**：`src/main/java/com/director/ui/panels/LightsPanel.java` — `renderContent()`、`renderLightRow()`、`renderGroupAssignment()`
- **源码证据**：搜索框按名称/分组过滤列表显示，但 `PointLightEditor.selectedIds(model)` 保留全部历史选中项。此时底部“批量删除 (N)”或“成组 (N)”以及右侧多选卡片均直接遍历 `selectedIds`，可能静默删除或改组用户当前视野外被过滤隐藏的灯光。另外，行内虽展示 `[关]` 状态标签，但用户无法在列表行或右键菜单直接切换灯光启用/禁用。
- **实际影响**：筛选灯光后执行批量操作存在误删隐藏灯光的风险；快速开关多盏灯时必须逐个点击再去属性面板勾选。
- **建议修复**：当存在搜索过滤词且部分已选灯光被过滤隐藏时，明确提示“含 X 个未在当前筛选结果中的灯光”或提供一键“仅选可见项”；在灯光右键菜单增加“启用 / 禁用”快捷项（复用现有基础灯命令并遵守锁定/导出保护）。
- **目标子阶段**：**Phase 2.10-E.2**
- **对已冻结模块影响**：无。
- **验收方式**：单元测试验证过滤态选择/启用开关命令 + 真机筛选后批量操作核对。

#### `E0-P2-03`：`LightsPanel` 缺少时间线选中联动定位反馈，部分操作在工具栏与右键菜单间重复
- **优先级**：P2
- **文件与方法**：`src/main/java/com/director/ui/panels/LightsPanel.java` — `renderLightRow()`、`renderSingleActionRow()`
- **源码证据**：在时间线选中某灯光片段时，`LightsPanel` 能高亮对应行，但在灯光数量较多（>15 盏）或所属分组折叠时不会自动展开/滚动到该行；同时 `renderSingleActionRow` 与右键菜单重复列出“复制/删除/定位”。
- **实际影响**：多灯光工程中从时间线反向查找灯光效率偏低。
- **建议修复**：当外部选中变化指向某个灯光时自动确保其所属分组展开（可选单次滚入视口），并精简底部与右键菜单高度重复的按钮区。
- **目标子阶段**：**Phase 2.10-E.2**
- **对已冻结模块影响**：无。
- **验收方式**：真机 20+ 灯光工程中点击时间线片段验证列表定位体验。

#### `E0-P2-04`：`LightAnimationPresets.isVideoExportActive()` 捕获 `Throwable` 后 fail-open 返回 `false`（DR-R01 核实项）
- **优先级**：P2
- **文件与方法**：`src/main/java/com/director/lighting/LightAnimationPresets.java` — `isVideoExportActive()`（L309–L316）
- **源码证据**：该方法以 `catch (Throwable ignored) { return false; }` 兜底；而仓库其余 10+ 处 UI 与命令入口（`LightsPanel`、`PointLightPropertyAdapter`、`LightTimelineClipPropertyAdapter`、`DirectorScreen`、`PointLightController` 等）均直接调用 `VideoExportManager.getInstance().isExporting()`，且该调用在 headless 单元测试中完全安全（纯单例 boolean 读取）。
- **实际影响**：理论上若导出管理器初始化异常会放行预设写入（fail-open），与项目其余位置防御策略不一致。
- **建议修复**：改为直接调用 `VideoExportManager.getInstance().isExporting()`（或异常时 fail-closed 返回 `true`），并补充单测确认。
- **目标子阶段**：**Phase 2.10-E.2**（顺手收口，不单独开阶段）
- **对已冻结模块影响**：极低（仅收紧预设后端保护的异常分支，不改变正常路径）。
- **验收方式**：单元测试验证导出中拦截与正常路径。

---

### P3（低优先级：本地化完整性与细节打磨）

#### `E0-P3-01`：灯光 UI 多处硬编码中文文案，未统一走 `LightsPanel.tr(...)` 国际化键
- **优先级**：P3
- **文件与方法**：`LightsPanel.java`、`PointLightPropertyAdapter.java`、`LightTimelineClipPropertyAdapter.java`、`LightKeyframePropertyAdapter.java`、`LightParameterControls.java`、`LightRigControls.java`、`TimelineContextMenuFactory.java`
- **源码证据**：上述文件混用 `LightsPanel.tr(...)` 与硬编码中文（如 `"定位"`、`"成组"`、`"加入分组"`、`"移出分组"`、`"批量删除"`、`"装备与绑定"`、`"对齐当前视角"`、`"拾取照射目标"`、`"当前时间参数（自动打帧）"`、`"上一帧"`、`"下一帧"`、`"删除帧"`、`"添加灯光片段"`）。
- **实际影响**：英文界面下灯光面板与属性面板会出现中英文混排。
- **建议修复**：统一提取至 `en_us.json` / `zh_cn.json` 并通过 `LightsPanel.tr(...)` 引用。
- **目标子阶段**：**Phase 2.10-E.3**
- **对已冻结模块影响**：无。
- **验收方式**：切换游戏语言为英文/中文核对无硬编码残留。

#### `E0-P3-02`：`LightsPanel` 列表行长名称容易截断尾部类型/状态徽章（`[Spot]`/`[关]`/`[锁]`）
- **优先级**：P3
- **文件与方法**：`src/main/java/com/director/ui/panels/LightsPanel.java` — `renderLightRow()`
- **源码证据**：行文案以单字符串拼接 `icon + name + [Spot] + [关] + [锁]`，在窄面板下长名称会把后缀状态徽章挤出可见区。
- **实际影响**：窄 Dock 布局下难以快速辨认灯光类型与开关/锁定状态。
- **建议修复**：采用右对齐紧凑徽章或前置类型图标，保证状态标识在窄宽下不被裁切。
- **目标子阶段**：**Phase 2.10-E.3**
- **对已冻结模块影响**：无。
- **验收方式**：真机将 `LightsPanel` 拖窄至约 220px 核对截断表现。

---

## 7. 潜在风险列表（与已确认问题严格区分）

以下项目在源码审查中作为潜在风险登记，**目前没有证据表明已触发真实用户缺陷**：

| 编号 | 风险描述 | 涉及位置 | 评估与跟踪阶段 |
| --- | --- | --- | --- |
| **E0-R01** | `PointLightPropertyAdapter` 与 `LightTimelineClipPropertyAdapter` 各自持有独立的 `LightParameterControls` / `LightRigControls` 实例，若未来扩展状态缓存需注意在上下文切换时及时 `finish()` | `PointLightPropertyAdapter.java`, `LightTimelineClipPropertyAdapter.java` | 当前在 `source` 变化时已调用 `finish.run()`；E.1 重构消除重复卡片时需保持该契约并补测试 |
| **E0-R02** | `LightTimelineClipPropertyAdapter` 中 `confirmPresetReplace` 布尔状态未在切换选中不同片段时显式重置（仅在预设类型变更时重置） | `LightTimelineClipPropertyAdapter.java:332-395` | 极低概率：若在 A 片段点出“确认替换”后未取消直接切到同样适用该预设的 B 片段，可能仍显示确认态；建议在 E.1 顺手按 `clip.getId()` 变化重置 |
| **E0-R03** | 多灯光（>50 盏）且包含大量演员绑定灯时的客户端实际帧率与区块刷新节流表现 | `PointLightRuntime.java` | 属于渲染与性能边界，已登记至 **Phase 2.10-G** |

---

## 8. 已实现且无需修改的功能（禁止重复开发）

经源码逐一核实，以下能力已经完整落地并通过前期真机验收，**Phase 2.10-E 严禁推倒重做**：

1. **`LightsPanel` 基础管理工作流**：2×2 顶部创建工具栏（点光源/聚光灯/线光源/面光源）、搜索框与一键清空、分组折叠头与行内快捷锁图标（`de54173`）、Ctrl/Shift 多选与分组全选、行内重命名、复制、带关联片段数提示的安全删除、世界定位（`WorldFocusService.focusLight`）、空状态与无匹配提示、面板开关持久化（`initDefaultVisible(false)`）。
2. **时间线灯光编辑与视觉反馈**：统一插值形状（`LINEAR` 菱形 / `SMOOTH` 圆形 / `STEP` 方形）与选中外圈高亮（`b6d1521`）、`LIGHT` 轨道空白处右键“添加灯光片段”子菜单（`1ef5af6`）、关键帧上一帧/下一帧/删除导航。
3. **动画预设轻量化 UI**：`LightTimelineClipPropertyAdapter` 内可折叠的“动画预设”卡片（9 种预设、按灯光类型自动过滤、已有关键帧二次确认、原子单步 Undo，无独立 Dockspace 面板）。
4. **编辑安全与世界空间协调**：`LightEditContext` 统一位姿/自动打帧目标解析、Gizmo 拖拽与属性面板互斥、LS-01..LS-06 工具接管保护、滑条预览与 ESC 回滚（`PointLightParameterEditing`）。

---

## 9. 重复 UI 及低效操作分析

| 冗余 / 低效点 | 涉及区域 | 问题表现 | 建议收口方向 |
| --- | --- | --- | --- |
| **聚光 4 参数 + 2 瞄准按钮双份渲染** | `LightParameterControls` + `LightRigControls` | 同一属性面板上下卡片重复出现张角、柔边、Yaw、Pitch、对齐视角、拾取目标 | 从 `LightRigControls` 移除这 6 项，仅保留在 `LightParameterControls` |
| **无帧灯光片段双标题 + 双锁定提示** | `LightTimelineClipPropertyAdapter` → `PointLightPropertyAdapter` | 片段标题下方紧跟第二个相同灯光名标题与重复锁提示 | 抽取无标题的基础卡片渲染方法，片段上下文统一由片段适配器展示顶部标题与徽章 |
| **批量分组/删除入口双份维护** | `LightsPanel` 底部 + `PointLightPropertyAdapter` 多选卡片 | 左右两侧都有组名输入框、成组、移出分组、批量删除 | 明确分工：左侧侧重列表浏览、选择与右键快捷操作，右侧侧重属性与批量操作（或精简左侧底部常驻表单） |
| **分组增益/错峰入口受单选限制** | `LightsPanel` 底部 | 只有单选组内某灯时才能调分组增益与错峰，多选整组反而消失 | 允许在选中同组单灯或同组多灯时统一可见 |
| **筛选后缺少开关快捷操作** | `LightsPanel` 列表与右键菜单 | 开关多盏灯必须逐一点击再去属性面板勾选 | 右键菜单补充“启用 / 禁用”快捷项 |

---

## 10. Phase 2.10-D.R 遗留风险核实结果（`DR-R01` – `DR-R04`）

| 编号 | D.R 复核提出的问题 | 本轮源码核实结论 | 后续处置归属 |
| --- | --- | --- | --- |
| **DR-R01** | `LightAnimationPresets.isVideoExportActive()` 捕获 `Throwable` 返回 `false`（fail-open） | **已核实成立**（`LightAnimationPresets.java:309-316`）。全仓库其他 UI/命令处均直接调用 `VideoExportManager.getInstance().isExporting()` 且 headless 安全。 | 纳入 **Phase 2.10-E.2** 顺手修复为直接调用/fail-closed（见 `E0-P2-04`） |
| **DR-R02** | D.R 报告称覆盖 7 种组合动画，但 `dr02` 实际只构造了 6 种，未包含摄像机绑定 | **已核实成立**：`Phase210DRLightingIntegrationRegressionTest.dr02` 确未显式构造摄像机绑定；但摄像机绑定功能已在 `LightCapabilitiesTest.java:103` 与 `Phase210ALightingCoreAuditTest.java:151-190` 独立测试通过。 | 保持说明真实性，纳入 **Phase 2.10-E.R / 最终综合回归** 补齐单测组合 |
| **DR-R03** | D.R 性能基准 `dr06` 注释提及绑定灯，实际构造的 60 盏灯未绑定演员 | **已核实成立**：`Phase210DRLightingIntegrationRegressionTest.dr06` 的 60 盏灯均为非绑定灯。 | 明确登记至 **Phase 2.10-G（渲染兼容性与性能专项）** 补充演员绑定规模基准 |
| **DR-R04** | `dr02` 中演员绑定断言（L185–L186）比较了两次完全相同的 `LightAttachments.transform(...)` 调用 | **已核实成立**：该行断言偏弱；但动态移动演员 5 组位姿的正/反向跟随已由 `Phase210D1LightingAnimationTest.java:414-421` 充分验证，缓存失效由 `PointLightRuntimeIncrementalTest.java:123` 验证。 | 纳入 **Phase 2.10-E.R / 最终综合回归** 强化多姿态演员跟随+摄像机切换断言 |

---

## 11. 调整后的 Phase 2.10-E 子阶段任务拆分建议

基于本轮源码事实，**建议精简为 3 个聚焦子阶段 + 1 个轻量收口（不强行凑任务、不重做已验收功能）**：

| 子阶段 | 核心范围 | 对应问题编号 | 预估改动边界 |
| --- | --- | --- | --- |
| **Phase 2.10-E.1**：属性面板去重、上下文清晰化与 ImGui 栈加固 | 1. 消除聚光灯 4 参数+2 按钮在 `LightParameterControls`/`LightRigControls` 的双份渲染；<br>2. 消除无帧灯光片段重复标题/锁定提示；<br>3. 增加统一的顶部编辑上下文徽章（基础对象 / 片段自动打帧 / 单关键帧）；<br>4. 补齐 `LightsPanel`、`LightTimelineClipPropertyAdapter`、`LightKeyframePropertyAdapter` 的 `try/finally` 栈保护及 `confirmPresetReplace` 切片段重置。 | `E0-P1-01`, `E0-P1-02`, `E0-P1-03`, `E0-R02` | 仅限 `com.director.ui.properties.adapters.*` 与 `LightsPanel.java` |
| **Phase 2.10-E.2**：`LightsPanel` 职责瘦身与交互效率优化 | 1. 收敛 `LightsPanel` 与 `PointLightPropertyAdapter` 重复的批量分组/删除表单，放宽同组多选时的分组增益/错峰可见性；<br>2. 搜索过滤态下保护隐藏已选灯光不被静默误操作，右键菜单增加“启用/禁用”；<br>3. 时间线反向选中时自动展开所属分组定位；<br>4. 收紧 `LightAnimationPresets.isVideoExportActive()`（`DR-R01`）。 | `E0-P2-01`, `E0-P2-02`, `E0-P2-03`, `E0-P2-04` | `LightsPanel.java`, `PointLightPropertyAdapter.java`, `LightAnimationPresets.java` + 单测 |
| **Phase 2.10-E.3**：中英文国际化补全与窄面板细节打磨 | 1. 清理全部灯光 UI 硬编码中文，统一补齐 `en_us.json` / `zh_cn.json`；<br>2. 优化 `LightsPanel` 窄宽下长名称与状态徽章的显示不裁切；<br>3. 补齐 E.1/E.2 回归单测与 `DR-R02`/`DR-R04` 组合断言，完成真机验收清单。 | `E0-P3-01`, `E0-P3-02`, `DR-R02`, `DR-R04` | 灯光 UI + lang 资源 + 灯光测试套件 |

---

## 12. 自动化基线测试结果（本轮实测）

| 执行命令 | 套件数 | 总测试数 | 通过 | 失败 | 错误 | 跳过 | 耗时 |
| --- | --- | --- | --- | --- | --- | --- | --- |
| `.\gradlew.bat --no-daemon test --tests "com.director.lighting.*"` | **14** | **155** | **155** | **0** | **0** | **0** | **12s** |

各套件明细（直接解析自 `build/test-results/test/TEST-com.director.lighting.*.xml`）：
- `LightCapabilitiesTest`: 6/6 (`0.789s`)
- `LightKeyframeAuthoringTest`: 6/6 (`0.017s`)
- `LightLifecycleTest`: 14/14 (`0.05s`)
- `LightRefreshTest`: 16/16 (`0.023s`)
- `LightTimelineTest`: 29/29 (`0.073s`)
- `Phase210ALightingCoreAuditTest`: 14/14 (`0.135s`)
- `Phase210BLightingObjectManagementTest`: 13/13 (`0.047s`)
- `Phase210CLightingWorldEditingTest`: 10/10 (`0.01s`)
- `Phase210D1LightingAnimationTest`: 10/10 (`0.022s`)
- `Phase210D2LightingPresetsTest`: 10/10 (`0.023s`)
- `Phase210DRLightingIntegrationRegressionTest`: 5/5 (`0.058s`)
- `PointLightParameterEditTest`: 7/7 (`0.026s`)
- `PointLightRuntimeIncrementalTest`: 2/2 (`0.006s`)
- `PointLightTest`: 13/13 (`0.02s`)

> 注：本轮为纯审查阶段，未修改任何生产代码，未运行客户端真机渲染测试。

---

## 13. 需要用户真机确认的视觉及交互问题（Pending，未声明通过）

以下视觉与交互细节无法通过纯代码/Headless 测试验证，需在后续 E.1–E.3 落地后由用户在 Minecraft 客户端真机确认：

1. **属性面板去重与高度观感**：移除 `LightRigControls` 中重复的聚光 4 参数+2 按钮及无帧片段双标题后，检查四种灯光类型在不同上下文下的面板滚动长度与视觉层次是否清爽。
2. **编辑上下文徽章辨识度**：真机确认“基础灯光对象 / 片段自动打帧 @ Xs / 单关键帧 @ Xs”徽章的配色与位置是否一眼可辨，且不占用过多纵向空间。
3. **窄面板布局与长名称截断**：在 1080p 与较小窗口分辨率下，将 `LightsPanel` 与属性面板拖窄至 ~220–260px，确认名称、类型图标、锁图标、开关标记及滑条标签无重叠或裁切。
4. **搜索过滤态多选与反向定位**：在 20+ 灯光、多分组工程中测试搜索筛选后的批量操作提示，以及点击时间线片段时左侧面板的展开与滚动定位手感。
5. **中英文切换**：在 Minecraft 切换 `zh_cn` 与 `en_us` 确认灯光相关面板、属性卡片、右键菜单与提示文案无中英混排或缺失键。
