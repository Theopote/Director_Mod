# Director_Mod — Phase 2.8-G.3.4-R1 审查与修复报告

> **阶段**：Phase 2.8-G.3.4-R1 — 演员拖拽至世界放置修复专项  
> **日期**：2026-12-27  
> **状态**：根因定位、专项修复、T01–T15 自动化测试与全量构建完成（等待真机专项复验后进入 G.3.5）

---

## 1. 实际基线 Commit

- **仓库**：`Theopote/Director_Mod`（`main` 分支）
- **本轮开始前基线 HEAD**：`005827f54d9206d5cc03847b494ced10cbfef581`
- **首次引入拖拽放置的提交**：`640cd9638fcfa09620484156e90b1a1fea3af1da`

---

## 2. G.3.4 真机验收结果

- **总体结果**：27 / 28 通过（96.4%），1 项失败，0 项未测试
  - 组级演出控制：8 / 8
  - 演员面板与组编辑：7 / 8
  - 完整创作场景：6 / 6
  - 最终工程与导出：6 / 6
- **唯一失败项**：**从演员面板拖拽演员至 Minecraft 世界放置**。

---

## 3. 拖拽失败的真实根因（源码逐项证实）

代码排查确认该故障由 **4 处直接串联的真实缺陷**共同导致：

1. **根因 #1（致命）：`isPointerOverDirectorUi()` 在拖拽期间恒为 `true`**
   - `ActorWorldDragPlacer.updateFromUi()` 调用 `ImGuiRenderer.isPointerOverDirectorUi()` 判断鼠标是否进入世界视口。
   - 而 `ImGuiRenderer.isPointerOverDirectorUi()` 包含 `if (ImGui.isAnyItemHovered() || ImGui.isAnyItemActive()) return true;`。
   - 从演员列表 `ImGui.selectable(...)` 按住左键拖拽期间，源列表控件在松开鼠标前始终保持 `ImGui.isAnyItemActive() == true`，导致即使鼠标已移入 Minecraft 3D 视口，`overWorld` 也恒为 `false`。
2. **根因 #2（致命）：`commitPlacement()` 误调用 `ActorPlacementEditing.create()`**
   - `ActorWorldDragPlacer.commitPlacement()` 对被拖拽的演员调用了 `ActorPlacementEditing.create(...)`。
   - 而 `ActorPlacementEditing.create()` 仅用于尚未注册的新建演员，对已存在于 `ActorRegistry` 的演员直接抛出 `IllegalArgumentException("演员已存在，请使用添加出场")`。
   - 演员面板中所有演员均已注册在 `ActorRegistry`，导致每次提交必抛异常并被 `catch` 吞掉，0 名演员可被放置。
3. **根因 #3（致命）：落点圆环预览被 `GizmoManager.isActive()` 短路跳过**
   - `GizmoRenderEvents.render()` 第 71 行在 `!gm.isActive()` 时直接 `return`，而 `ActorWorldDragPlacer.renderPreview(...)` 位于其后（第 115 行）。
   - 从演员面板发起拖拽时 Gizmo 通常未激活，因此落点圆环从未被渲染。
4. **根因 #4（生命周期与射线边界）：面板依赖与历史射线回退**
   - `updateFromUi()` 此前挂载在 `ActorProjectPropertyAdapter` 的演员列表渲染分支内，若面板折叠/切换/关闭则拖拽卡死；且未处理右键取消、失焦取消、切换世界/工程取消，并回退使用了可能陈旧的 `DirectorInputSystem.getCurrentRay()`。

---

## 4. 修复前后调用链

### 修复前
```
演员列表 selectable 按下拖动 (isAnyItemActive=true)
  → ActorProjectPropertyAdapter 调用 updateFromUi()
  → isPointerOverDirectorUi() 因 isAnyItemActive=true 恒返回 true → overWorld=false
  → GizmoRenderEvents.render() 因 !gm.isActive() 提前 return → 无落点圆环
  → 松开鼠标 → 即使进入 commitPlacement() 也因 create() 抛出“演员已存在”失败
```

### 修复后
```
演员列表 / 演员组列表 selectable 按下拖动 (>8px) → ActorWorldDragPlacer.beginDrag(actorIds)
  → DirectorScreen.render() 每帧统一调用一次 updateFromUi()（面板折叠/切换不中断）
  → ImGuiRenderer.isPointerOverDirectorPanels()（纯几何面板/菜单栏/弹窗检测，忽略源控件 active 状态）
  → 进入世界视口 → 仅使用实时 DirectorInputSystem.raycastFromImGui() + 地面吸附
  → GizmoRenderEvents.render() 独立于 GizmoManager.isActive() 渲染绿色落点圆环（视频导出时禁用）
  → 拖拽期间跳过 VoxelGizmo / GizmoRenderEvents.frameInteraction() 避免世界工具争抢左键
  → 释放鼠标 → ActorPlacementEditing.placeBatch() 单次原子 Undo/Redo 提交 → ActorRuntimeController.update() → cancel()
```

---

## 5. 修改文件清单

| 文件 | 修改内容 |
|---|---|
| [InputFocusManager.java](file:///d:/development/DC/director/src/main/java/com/director/ui/input/InputFocusManager.java) | 新增纯几何悬停标记 `panelHoveredGeometricThisFrame`（不改变原有 `panelHoveredThisFrame` 语义） |
| [AbstractPanel.java](file:///d:/development/DC/director/src/main/java/com/director/ui/panels/AbstractPanel.java) | 同步记录 `ImGuiHoveredFlags.RootAndChildWindows \| AllowWhenBlockedByActiveItem` 几何悬停，确保拖拽经过时间线/属性面板时准确阻止落入世界 |
| [ImGuiRenderer.java](file:///d:/development/DC/director/src/main/java/com/director/ui/imgui/ImGuiRenderer.java) | 新增 `isPointerOverDirectorPanels()`（几何面板 + 顶部菜单栏 + 弹窗判定，不修改 `isPointerOverDirectorUi()`，零破坏其他工具） |
| [ActorPlacementEditing.java](file:///d:/development/DC/director/src/main/java/com/director/ui/actor/placement/ActorPlacementEditing.java) | 新增原子批量放置 `placeBatch()`：前置全量校验、复用 `place()` 语义、单条 `StateChangeCommand` Undo/Redo |
| [ActorWorldDragPlacer.java](file:///d:/development/DC/director/src/main/java/com/director/ui/actor/placement/ActorWorldDragPlacer.java) | 改用 `isPointerOverDirectorPanels()`、移除陈旧射线回退、抽取可测状态机 `stepFrame()`、接入 `placeBatch()`、补齐所有取消与生命周期守卫 |
| [DirectorScreen.java](file:///d:/development/DC/director/src/main/java/com/director/ui/DirectorScreen.java) | 统一每帧驱动 `updateFromUi()`、拖拽期屏蔽 Gizmo 交互、关闭界面时调用 `cancel()` |
| [GizmoRenderEvents.java](file:///d:/development/DC/director/src/main/java/com/director/client/gizmo/GizmoRenderEvents.java) | 将 `ActorWorldDragPlacer.renderPreview()` 提前至 `!gm.isActive()` 之前，并加视频导出屏蔽守卫 |
| [ActorRegistryManager.java](file:///d:/development/DC/director/src/main/java/com/director/actor/ActorRegistryManager.java) | 切换/新建工程 `setRegistry()` 时自动 `cancel()` 拖拽状态 |
| [ActorProjectPropertyAdapter.java](file:///d:/development/DC/director/src/main/java/com/director/ui/properties/adapters/ActorProjectPropertyAdapter.java) | 移除演员列表内的重复 `updateFromUi()` 调用，由 `DirectorScreen` 统一驱动 |
| [Phase28G34R1ActorWorldDragPlacerTest.java](file:///d:/development/DC/director/src/test/java/com/director/ui/actor/placement/Phase28G34R1ActorWorldDragPlacerTest.java) | 新增 T01–T15 自动化回归测试 |

---

## 6. 输入交接与生命周期处理

- **UI 与世界隔离**：不全局关闭 ImGui 鼠标捕获，不修改 `isPointerOverDirectorUi()`，保留放置、路径绘制、灯光、框选及所有原有右键职责。拖拽期间经过任意 Director 面板、顶部菜单栏或弹窗时 `overWorld=false` 并隐藏落点圆环；仅鼠标位于主世界视口且实时射线命中有效方块时才显示圆环并允许释放提交。
- **全场景安全取消**：以下条件触发时立即清空拖拽状态、隐藏落点圆环且不修改工程/不产生 Undo：
  - `Esc` 键 / 鼠标右键；
  - 窗口失去焦点 / 切换世界或维度；
  - `DirectorScreen` 关闭 / `ActorRegistryManager.setRegistry()` 工程切换；
  - 视频导出开始；
  - 时间线进入播放或拖动状态；
  - 被拖拽演员全部被删除；
  - 在 UI 区域或无效射线位置（如天空）释放鼠标。

---

## 7. 批量放置数据安全

- `ActorPlacementEditing.placeBatch()` 在任何写入前对全部待放置演员做完整校验（注册表身份、重复 ID、有限坐标、已有轨道是否锁定/静音、可用出场时间窗）。
- 任意一名成员校验失败（如其中 1 条轨道已锁定或某演员已删除）时直接中止，**0 残留轨道、0 残留出场片段、0 Undo 记录**，并通过 `ActorPlacementEditing.reportFailure()` 暴露失败原因。
- 校验通过后，所有未放置演员（新建轨道 + 出场片段）与已放置演员（追加不重叠出场片段）在**单条原子 `StateChangeCommand`** 中提交，一次 Undo/Redo 完整回退/恢复整批放置，且不破坏原有成员分组关系与独立演出。

---

## 8. 自动化测试实际结果

新增测试套件：[Phase28G34R1ActorWorldDragPlacerTest.java](file:///d:/development/DC/director/src/test/java/com/director/ui/actor/placement/Phase28G34R1ActorWorldDragPlacerTest.java)（覆盖 T01–T15 全部 15 项）：

- **总测试数**：`3,948`（577 个测试套件）
- **通过**：`3,944`
- **失败 / 错误**：`0 / 0`
- **既有跳过**：`4`

---

## 9. 全量构建实际结果

执行命令：
```shell
.\gradlew.bat --no-daemon test build --rerun-tasks
```
- **构建结果**：`BUILD SUCCESSFUL in 2m 31s`（9/9 任务完整重新执行）。

---

## 10. 仍需真机验证的项目（`MANUAL_REQUIRED`）

- [ ] **单演员拖拽放置**：从演员面板拖出单名未放置演员进入 Minecraft 世界，绿色落点圆环实时跟随鼠标并贴地，松开鼠标后准确放置在圆环位置
- [ ] **多选演员批量拖拽放置**：Ctrl/框选多名演员后拖入世界，显示对应数量的网格排列圆环，松开鼠标一次性全部放置，单次 `Ctrl+Z` 全部撤销、`Ctrl+Y` 全部恢复
- [ ] **演员组整组拖拽放置**：从演员组列表拖入世界，全组成员按落点放置
- [ ] **已有演员再次拖入世界**：不重复创建轨道，在非重叠时间自动追加新出场片段
- [ ] **UI 与世界来回切换**：拖入世界显示圆环 → 拖回时间线/属性面板圆环隐藏且松手不放置 → 再拖回世界圆环恢复
- [ ] **取消交互**：拖拽中按 `Esc`、按鼠标右键、拖向天空松手，均安全取消且无残留圆环、无 Undo 记录、不影响后续点击与右键工具
- [ ] **渲染与光影兼容**：Vanilla / Sodium / Sodium + Iris + BSL 下绿色落点圆环清晰可见，视频导出中不出现圆环
