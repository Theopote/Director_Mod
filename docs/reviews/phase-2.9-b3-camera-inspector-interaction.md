# Phase 2.9-B.3 — 摄像机属性面板与视觉交互专项审查报告

## 1. 审查基准提交

- **审查基准**：`a0032b0da3b06fba6f1d9e7f8c37f96158d5940d`（`main`）
- **专项定位**：在不重构底层播放与控制权架构的前提下，统一摄像机属性面板视觉分组与状态反馈、消除临时预览静默切轨、实现世界空间编辑辅助路径与输出轨道解耦，并完成本地化与事务安全收口。

---

## 2. 摄像机属性归属与覆盖关系

| 作用域 | 数据对象 | 典型属性 | 生效优先级与覆盖说明 |
|---|---|---|---|
| **摄像机轨道级** | `TimelineTrack` / `CameraViewportProfile` | 默认插值 (`cameraDefaultInterpolation`)、切点 (`cameraCutTimes`)、画幅比例、安全区、预览分辨率、构图辅助线 | 轨道默认插值仅在关键帧段类型为 `DEFAULT` 时生效；画幅/安全区作用于视口与导出画幅 |
| **路径片段级** | `CameraPathClip`（6 类子类） | 名称、启用状态、起止时间、路径运动参数、注视演员/演员组 (`lookAtActorId`/`lookAtGroupId`)、跟随移动 (`followActorMovement`)、**FOV 覆盖 (`fovOverride`)** | `fovOverride` 非空时覆盖关键帧 FOV 与录制 `dynamicFov`；`Orbit.centerOnActor` 启用时覆盖手动 `center`/`lookAt`；`Follow` 独立使用 `anchor`/`aim`/`positionBone`/`aimBone`/`offset` |
| **关键帧级** | `CameraKeyframe` | 时间、位置、旋转（Yaw/Pitch/Roll）、关键帧类型、位置/旋转插值、Bezier 手柄、FOV、近/远裁剪面、景深（DoF / 焦距 / 光圈） | 仅对 `CustomPathClip` 或轨道级自动化关键帧生效；FOV 在所属片段未启用 `fovOverride` 时生效 |
| **独立对象 / 预览级** | `CameraPropertyAdapter` / `TimelineCameraController.workMode` | 自由编辑 / 成片预览切换（不写入工程、不产生 Dirty） | 纯运行时状态，不参与工程持久化 |

---

## 3. 已确认的重复、无效或冲突控件

- **B.3 之前已收口（`fb26a5da`）**：Dolly `TOWARDS_TARGET` 已接入绑定目标演员/演员组；Dolly/Crane 移除了 `Debug Info` 内重复的“从当前摄像机对齐”按钮；Recorded 启用 `FOV 覆盖` 时置灰 `dynamicFov` 并提示；Orbit 启用 `centerOnActor` 时置灰手动 Center/LookAt 并提示。
- **B.3 本次收口**：
  - 移除 `DollyPathClipPropertyAdapter` 中 `FIXED_DIRECTION` 与 `Debug Info` 的**双层嵌套卡片**，以及 `CranePathClipPropertyAdapter` 中 `Debug Info` 的**双层嵌套卡片**；
  - 将 `DollyPathClipPropertyAdapter` 中硬编码的中文警告 `"方向向量为零（已回退至 +Z）"` 替换为中英文 i18n 词条 `gui.director.camera.dolly.zero_direction_warning`。

---

## 4. 修改前后的属性面板结构

统一所有摄像机片段属性面板的顶部上下文与五段式分组顺序（无对应参数的分组不展示，高级设置默认折叠）：

```text
[标题] 摄像机路径 · 类型
[轨道状态徽章] 摄像机 B | 未激活 · 可编辑（或 激活输出 · 可编辑 / 已锁定 / 已静音）
[快捷操作栏] 预览片段（不切换激活轨道） | 自由视角
├─ 1. 基础属性 / 时间信息（展开）
├─ 2. 路径与运动（展开，按 6 类镜头差异化展示）
├─ 3. 朝向与目标（Look-At 演员/演员组）
├─ 4. 镜头与构图（FOV 覆盖 + 5 档等宽焦段预设）
└─ 5. 高级设置（默认折叠，平铺无嵌套卡片）
```

- **修改前**：Dolly 与 Crane 将 `Advanced` 放在 `LookAt` 与 `FOV` 之前，且内部存在嵌套 `Card`；全部 6 类片段及轨道/关键帧面板均未展示所属轨道的“激活输出 / 未激活 / 可编辑 / 已锁定”上下文徽章；点击未激活片段的“预览片段”会直接调用 `setActiveCameraTrack(ownerTrack)` 静默切换输出轨道。
- **修改后**：Dolly 与 Crane 调整为统一分组顺序并展平嵌套卡片；轨道、6 类片段与关键帧面板统一展示低饱和度所属轨道状态徽章；“预览片段”改为调用 `previewTrackAt(ownerTrack, previewTime)`，临时查看未激活轨道绝不切换激活输出轨道。

---

## 5. 世界路径辅助显示策略及调用链

```text
CameraPathRenderer.render(...)
  ├─ shouldRenderEditingOverlay()
  │    ├─ enabled == false → 隐藏
  │    ├─ VideoExportManager.isExporting() → 隐藏（绝不进入视频）
  │    └─ TimelineCameraController.isProgramPreviewMode() → 隐藏（成片预览隐藏所有编辑辅助）
  ├─ resolveOverlayTargetTrack(model, selectedItem)
  │    ├─ 选中 CAMERA 轨道 / PathClip / Keyframe → 返回其所属轨道（即使未激活）
  │    └─ 未选中或选中非摄像机对象 → 回退至 TimelineCameraController.getActiveCameraTrack()
  └─ resolveOverlayPathManager(overlayTrack)
       ├─ overlayTrack == activeTrack → 直接复用主 pathManager（零额外开销）
       └─ overlayTrack != activeTrack → 复用独立 inactiveEditPathManager，按 (model, track, editRevision) 缓存，
          不每帧重建、不污染激活轨道播放缓存；工程切换时 clearOverlayCache() 彻底清理
```

同时，`CameraHudOverlayRenderer.render(...)` 在 `PROGRAM_PREVIEW` 模式下隐藏 `CameraPathEditController` 编辑 HUD 与拖拽数值读数（保留画幅与安全区参考框）。

---

## 6. 已确认缺陷、优先级及代码位置

| 编号 | 级别 | 缺陷描述 | 代码位置 |
|---|---|---|---|
| B3-01 | P0 | 点击未激活片段的“预览片段”按钮会调用 `setActiveCameraTrack(ownerTrack)` 静默篡改当前激活输出轨道 | `CameraInspectorSupport.java`、`TimelineCameraController.java` |
| B3-02 | P0 | `CameraPathRenderer` 在 `PROGRAM_PREVIEW` 成片预览模式下未隐藏编辑辅助图形，且仅渲染激活轨道，编辑未激活轨道片段时看不到其世界路径 | `CameraPathRenderer.java`、`CameraHudOverlayRenderer.java` |
| B3-03 | P1 | 轨道、6 类片段与关键帧属性面板缺少统一的所属轨道状态徽章（激活输出/未激活/可编辑/已锁定/已静音） | `CameraInspectorSupport.java`、`CameraTrackPropertyAdapter.java`、`CameraKeyframePropertyAdapter.java` |
| B3-04 | P1 | Dolly 与 Crane 属性面板将“高级设置”排在“目标/FOV”之前且存在双层嵌套卡片，Dolly 存在硬编码中文字符串 | `DollyPathClipPropertyAdapter.java`、`CranePathClipPropertyAdapter.java`、`en_us.json`、`zh_cn.json` |

---

## 7. 实际修改文件

1. `src/main/java/com/director/timeline/playback/camera/TimelineCameraController.java`（新增 `previewTrackAt`、`sampleTrackSnapshot` 及卸载时清理辅助显示缓存）
2. `src/main/java/com/director/client/renderer/CameraPathRenderer.java`（新增 `shouldRenderEditingOverlay`、`resolveOverlayTargetTrack`、`clearOverlayCache` 及 `inactiveEditPathManager` 缓存）
3. `src/main/java/com/director/client/renderer/CameraHudOverlayRenderer.java`（成片预览隐藏编辑 HUD）
4. `src/main/java/com/director/ui/properties/adapters/CameraInspectorSupport.java`（新增 `renderTrackContextBadge`，修复“预览片段”不切换激活轨道）
5. `src/main/java/com/director/ui/properties/adapters/CameraTrackPropertyAdapter.java`（接入轨道状态徽章）
6. `src/main/java/com/director/ui/properties/adapters/CameraKeyframePropertyAdapter.java`（接入轨道状态徽章）
7. `src/main/java/com/director/ui/properties/adapters/DollyPathClipPropertyAdapter.java`（统一分组顺序、展平嵌套卡片、消除硬编码中文）
8. `src/main/java/com/director/ui/properties/adapters/CranePathClipPropertyAdapter.java`（统一分组顺序、展平嵌套卡片）
9. `src/main/resources/assets/director/lang/en_us.json`（新增 6 条 B.3 词条）
10. `src/main/resources/assets/director/lang/zh_cn.json`（新增 6 条 B.3 词条）
11. `src/test/java/com/director/ui/properties/adapters/Phase29B3CameraInspectorInteractionTest.java`（新增 9 项专项测试）

---

## 8. 自动化测试结果

执行命令：
```powershell
.\gradlew.bat --no-daemon test --tests "*Phase29B3*Test" --tests "*Phase29B2*Test" --tests "*Phase29B1*Test" --tests "*Phase29A*Test" --tests "*Camera*Test" --tests "*Export*Test" --tests "*Lang*Test" --tests "*I18n*Test"
```

- **构建结果**：`BUILD SUCCESSFUL`（`23s`）
- **测试统计**：**340 / 340 通过**，0 失败，0 错误，0 跳过
- **新增专项测试**（`Phase29B3CameraInspectorInteractionTest`，9/9 通过）：
  - `t01_propertyScopeAndOverridePrecedence`
  - `t02_lockedTrackDisablesInspectorEditing`
  - `t03_inactiveUnlockedTrackAllowsInspectorEditing`
  - `t04_inspectorStateChangeUndoRedoAndNoOpZeroDirty`
  - `t05_temporaryPreviewOfInactiveTrackDoesNotSwitchActiveOutput`
  - `t06_overlayTargetFollowsSelectedInactiveObjectAndRestoresOnDeselect`
  - `t07_programPreviewHidesEditingOverlay`
  - `t08_projectSwitchClearsOverlayTargetAndCache`
  - `t09_i18nKeysPresentInEnAndZh`

---

## 9. 未解决问题

- `Orbit` 面板的 4 套模式折叠整合及 `Follow` 偏移关键帧在时间线片段上的菱形点可视化，属于后续阶段交互增强项，不阻塞 B.3 验收。
- 删除激活摄像机轨道后继续沿用 B.2 确认的“回退至剩余第一条摄像机轨道、Undo 恢复原激活状态”策略，未做改动。

---

## 10. 对已冻结模块的影响

- **零侵入**：未修改摄像机采样与插值算法、轨道激活与切点路由、控制权基础架构、视频导出架构、B.1/B.1-R1 拖拽/缩放/复制粘贴、演员系统、容器渲染系统及其他轨道属性面板。

---

## 11. 真机验收清单

### 属性面板视觉与状态反馈
- [ ] 6 种摄像机片段（Custom / Dolly / Orbit / Crane / Follow / Recorded）、轨道及关键帧面板顶部均显示所属轨道徽章（激活输出 / 未激活 · 可编辑 / 已锁定）
- [ ] Dolly / Crane 属性分组顺序为“基础/时间 → 路径与运动 → 朝向与目标 → FOV → 高级设置（默认折叠）”，无多层嵌套卡片
- [ ] 窄面板下按钮布局整齐，无文字截断、乱码或翻译键原文
- [ ] 锁定轨道的属性面板全部置灰只读，未激活但未锁定轨道可正常编辑

### 临时预览与世界路径辅助显示
- [ ] 选中未激活轨道 B 的片段并点击“预览片段”，镜头临时切到 B 片段视角，但时间线上激活输出轨道仍为 A，工程不产生未保存星号
- [ ] 选中未激活轨道 B 的片段或关键帧时，世界中切换显示 B 的路径线与视锥体；取消选中后恢复显示激活轨道 A 的路径
- [ ] 切换到“成片预览”模式后，世界中的路径线、关键帧十字、视锥体与编辑 HUD 全部隐藏；切回“自由编辑”后恢复
- [ ] 视频导出不包含任何路径线、关键帧或视锥体辅助图形
- [ ] Sodium + Iris + BSL 光影环境下路径线与视锥体显示正常
