# Phase 2.6.1-R — 鼠标输入与工具交互回归

## 1. 审查基线

| 项 | 值 |
|----|----|
| 任务书基线 HEAD | `1131a849ade94d5edb739a18a6c5df65cf7d059a` |
| 本轮范围 | DIR-025-01…06；**暂停** Phase 2.6.2；不改播放时钟 / 关键帧插值 |
| 构建 | `.\gradlew.bat test build` → **BUILD SUCCESSFUL** |

## 2. 右键回归实际根因

经 Git 历史与代码对照，根因是**公共 hover/捕获语义退化 + 分发提前退出无所有者 + 轮询边沿被捕获吞掉**，不是单个工具丢失 `onRightClick` 实现。

### 已确认

1. **`DirectorScreen.isMouseOverDirectorGui` 忽略坐标，直接返回 `shouldCapturePrimaryMouse()`**  
   引入于 `85180b734a61712ea87c69ef572d52295af4287a`（`refactor(ui): 重构输入焦点判断与ImGui资源管理`）。  
   `WantCaptureMouse` 在指针离开面板后可能仍为 true，于是场景右键被当成 UI，整条选择工具分发被 `MouseMixin` 的 `if (hover) { ci.cancel(); return; }` 短路。

2. **`MouseMixin` 对点光源 `ci.cancel()` 但不投递事件**  
   灯光放置依赖 `PointLightController` 的 GLFW 轮询；公共入口取消后若轮询又因捕获判断跳过，则出现“选择不处理、灯光也收不到”的真空。

3. **`PointLightController` 在 UI 捕获判断之前更新 `rightDown`**  
   一次错误捕获帧会永久吃掉按下边沿；短点击也可能因低频轮询丢失。

4. **非选择工具路径 `return` 而不 `ci.cancel()`**  
   与 UI/灯光路径语义不一致；Director 打开后存在穿透到原版的风险窗口。

### 未能定位到单一“删除右键”提交

选择工具的 `handleMouseRightClick` / 各工具 `onRightClick` 实现仍在；演员/灯光放置逻辑也未删除。回归主要来自**公共判定与边沿消费**，而非工具回调被清空。

相关历史 commit：

| SHA | 说明 |
|-----|------|
| `85180b73` | 将 hover 绑定到 `shouldCapturePrimaryMouse()`（DIR-025-01 主因） |
| `4e927514` | 点光源原型：轮询右键放置 |
| `b457a1c0` / 后续 | MouseMixin 增加灯光/非选择提前退出 |

## 3. 修复前后输入调用链

### 修复前（Director 打开）

```
GLFW onMouseButton
  → MouseMixin feed ImGui
  → hover = shouldCapturePrimaryMouse()   // sticky WantCapture 风险
  → hover? cancel+return
  → PointLight active? cancel+return      // 无投递
  → non-selection? return                 // 不 cancel
  → SelectionInputHandler 左/右键
独立 tick 轮询：Actor / Path / PointLight（捕获判断可吞边沿）
```

### 修复后（Director 打开）

```
GLFW onMouseButton
  → MouseMixin feed ImGui
  → overUi = isPointerOverDirectorUi()    // 面板 hover / item / popup
  → DirectorMouseRouting.resolvePressOwner
       EXPORT_BLOCK | UI | GIZMO(L) | POINT_LIGHT | NON_SELECTION | SELECTION
  → begin(button, owner)；按 owner 投递；owner≠NONE 则 cancel
  → release 使用按下时的 owner（跨 UI↔场景不改派）
PointLight RMB → onSceneRightPress（事件驱动，禁止再轮询放置）
Actor/Path 等 → 仍轮询，但用 isPointerOverDirectorUi + 边沿同步
```

### Director 关闭

```
MouseMixin 不拦截；clearAll ownership
UseKeyEdgeTracker：仅 currentScreen == null 时右键开 Director
```

## 4. 全部工具鼠标功能矩阵

| 工具/模式 | 左键 | 右键 | 中键 | 本轮结论 |
|-----------|------|------|------|----------|
| 原版 / Director 关闭 | 原版 | 满足条件则开 Director | 原版 | 保持；开启入口已隔离 |
| 普通选择 (Click) | 选块 | 默认 `clearSelection` | 视角拖 | 恢复分发 |
| 框选 | 两点式 | 取消第一角/预览 | 视角 | 保留既有 `onRightClick` |
| 刷子 | 涂抹选区 | 默认清空 | 视角 | 默认实现；未改语义 |
| 线段 | 选线 | 复位手势/清空 | 视角 | 保留 |
| 面选 | Flood fill | 默认清空 | 视角 | **历史未找到独立右键设计** → 默认 |
| 套索 | 拖拽套索 | 默认清空 | 视角 | 同上 |
| 魔棒 | 填充选 | 右键减选 | 视角 | 保留 |
| 容器剔除 | — | 确认剔除 | — | 保留 |
| 演员选择/放置 | 点选 | 放置演员 | 视角 | 几何 UI 判定 + 边沿同步 |
| 演员路径 | 完成/点选 | 加点 | 视角 | `isPointerOverDirectorUi` |
| 演员姿势 | 骨骼等 | （默认/既有） | 视角 | 未改交互设计 |
| 演员变换 / LookAt | Gizmo/标记 | — | 视角 | UI 判定改为几何 |
| 相机路径 | 点选/框选 | （左键为主） | 视角 | UI 判定改为几何 |
| 点/面/线光源 | 选灯/完成线 | **放置**（事件） | 视角 | DIR-025-03 |
| Gizmo | 拖动手柄 | — | — | 跨区 release 保 ownership |
| 时间线 / 属性面板 | UI | 菜单/UI | — | UI owner；不穿场景 |
| 视频导出 | UI 可点 | 场景禁止 | 锁定 | EXPORT_BLOCK |

## 5. DIR-025-01…06 处理结果

| ID | 结论 | 处理摘要 |
|----|------|----------|
| DIR-025-01 | **已修复** | `isMouseOverDirectorGui` → `isPointerOverDirectorUi()`；区分 sticky WantCapture 与面板/item/popup hover |
| DIR-025-02 | **已修复** | `DirectorMouseRouting` + MouseMixin 统一 owner；每条退出有明确所有者；Director 打开后场景点击 cancel，防穿透 |
| DIR-025-03 | **已修复** | PointLight RMB 改事件驱动；轮询侧同步边沿；Actor/Path/Camera/Gizmo/OrbitPick 改几何 UI 判定 |
| DIR-025-04 | **已恢复分发** | 选择工具 `onRightClick` 均在；未统一改成“清空”；无法确认的面选/套索/刷子右键保持默认并记入待确认 |
| DIR-025-05 | **已验证保持** | `DirectorClient` 仅在 `currentScreen == null` 开窗；打开后不再走开启逻辑；开窗同一次按键由 `UseKeyEdgeTracker.noteHeldWhileBlocked` 消化 |
| DIR-025-06 | **已修复（最小）** | press/release ownership 表；跨 UI↔场景释放跟按下 owner；关屏 `clearAll` |

## 6. 修改文件清单

- `DirectorMouseRouting.java`（新）
- `PollMouseEdge.java`（新）
- `MouseMixin.java`
- `DirectorScreen.java`
- `ImGuiRenderer.java`
- `InputFocusManager.java`（既有 `shouldBlockScenePointer` / `isPanelHoveredRaw`）
- `PointLightController.java`
- `ActorPlacementController.java`
- `ActorPathController.java`
- `ActorPickController.java`
- `CameraPathEditController.java`
- `MarkerDragController.java`
- `ActorLookAtGizmoController.java`
- `GizmoRenderEvents.java`
- `OrbitPathClipPropertyAdapter.java`
- `Phase261RMouseRoutingRegressionTest.java`（新）
- `docs/reviews/phase-2.6.1-r-mouse-input-regression.md`（本文件）

## 7. 自动化测试结果

`Phase261RMouseRoutingRegressionTest` 覆盖：

- 导出/UI/Gizmo/灯光/非选择/选择优先级
- 一次点击单一场景 owner
- press/release 跨区不改派
- 关屏 clearAll
- 轮询边沿：阻塞同步、长按一次、快点击、反模式说明

```
.\gradlew.bat test build
BUILD SUCCESSFUL
```

说明：完整 GLFW/Minecraft 真机路径无法在纯单元测试中驱动；路由与边沿算法使用生产类验证。

## 8. 真机测试清单

1. Director 关闭：手持工具右键按原条件打开；不误放演员/灯。  
2. 打开后同一次右键不触发场景放置。  
3. 打开后右键不再二次触发开启逻辑。  
4. 时间线右键菜单可用，不改场景。  
5. 属性面板上右键不放置物体。  
6. 普通选择：右键取消选中。  
7. 框选：右键取消两点式第一角。  
8. 演员工具：场景右键只放置一次；长按不连放。  
9. 点光源/面光：右键只放置一次；线光右键加点、左键完成。  
10. 演员路径：右键加点不丢快点击。  
11. 相机路径：左键点选/框选保持。  
12. UI 按下 → 场景释放：不触发场景工具。  
13. 场景按下 → UI 释放：工具能结束/取消（跟按下 owner）。  
14. 切换工具后旧拖拽不残留。  
15. 导出中：场景点击无效，UI 可点。  
16. 左键选择/拖拽保持。  
17. 中键拖视角保持。  
18. 关闭 Director 后原版交互恢复。

## 9. 尚未确定的历史交互语义

| 项 | 状态 |
|----|------|
| 面选 / 套索 / 刷子 是否曾有非“清空”的右键语义 | **待用户确认**；当前为 `SelectionTool` 默认 `clearSelection()` |
| 演员姿势工具右键是否有独立场景手势 | 未在源码/历史中确认独立 RMB 场景操作 |
| 相机路径是否曾用右键加点 | 现实现以左键为主；未擅自增加右键加点 |

## 10. 最终提交

- 完成提交 SHA：`0c593391cd0d7e0e1f13e77918bd12cf5d2045ec`
- 基线：`1131a849ade94d5edb739a18a6c5df65cf7d059a`

**停止于此，等待验收。不进入 Phase 2.6.2。**
