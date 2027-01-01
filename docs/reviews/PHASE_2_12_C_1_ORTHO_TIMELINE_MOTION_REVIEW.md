# Director Mod — Phase 2.12-C.1 正交相机时间线、关键帧与运动采样正确性专项审查报告

> **前置阶段状态**：Phase 2.12-A（30/30 真机验收）与 Phase 2.12-B（40/40 真机验收）均已标记为 `PASS / FROZEN`。
> **本阶段状态**：**36/36 真机验收全部通过 — `PASS / FROZEN`**（含后续关键帧 4px 拖动死区与实时拖拽预览修复 `c8347dc4`、`0bb46145`）。
> **工作区状态**：干净工作区构建，无未提交并行开发文件混入。

---

## 1. 实际审查基准提交

- **参考审查基准**：`784fe837c1ab08eb396e2ef7eb232916c6ac84d9`
- **实际审查基准 HEAD**：`c7812d60`（在 `784fe837` 之上已包含正交路径相机/目标锚点区分与整体平移支持）
- **日期**：2027-01-01

---

## 2. 正交相机数据模型与采样链路

| 环节 | 核心类与入口 | 说明 |
|---|---|---|
| 数据模型 | `OrthoPathClip`、`OrthoPathClip.OrthoKeyframe` | 静态基础属性（`targetCenter`、`yaw`、`pitch`、`orthoHalfHeight`、`pullbackDistance`、`manualClippingPlanes`、`nearPlane`/`farPlane`）+ 可动画关键帧列表（位置、Yaw/Pitch、正交半高、裁切面、插值模式 STEP/LINEAR/SMOOTH） |
| 时间线编辑 | `MovePathClipCommand`、`ResizePathClipCommand`、`BatchDeleteSelectionCommand`、`ClipboardManager`、`CameraInspectorSupport` | 支持移动偏移关键帧、裁剪缩放线性重映射关键帧、复制粘贴副本独立（重新生成关键帧 UUID 并同步偏移时间）、锁定轨道拦截 |
| 确定性采样 | `OrthoPathClip.sampleState(time)` → `CameraTrackSampler.sampleSnapshot(...)` | 无状态纯函数采样；按关键帧排序区间插值（Yaw 最短角跨界、Pitch 限幅 `[-89.9°, 89.9°]`、半高正值限幅 `[1, 1024]`、真正交整段恒定最大退距） |
| 预览与导出 | `TimelineCameraController` / `VideoExportManager` → `CameraTrackSampler` → `CameraSample` | 实时预览、随机跳转与离线导出共用同一确定性采样链；导出时自动关闭世界辅助渲染 |
| 世界空间交互 | `CameraPathRenderer`、`CameraPathEditController`、`OrthoTargetTransformApplier` | 渲染相机轨迹、目标轨迹、视线、关键帧双端十字与 3D 矩形正交辅助框；支持未激活已选轨道编辑、严格分级拾取与 Gizmo 平移 Undo/Redo |
| 持久化 | `TimelineModelPersistence` | 完整序列化/反序列化 `OrthoPathClip`、全部 `OrthoKeyframe`、`BlueprintOverlayConfig`、水体填充与隐藏云层开关 |

---

## 3. 已确认问题与分级汇总

| 编号 | 级别 | 类型 | 问题摘要 | 状态 |
|---|---|---|---|---|
| **C1-P1-01 (C-R01)** | **P1** | 已确认缺陷 | `pickNearestOrthoInTrack` 将关键帧与路径线段放在同一 `bestScore` 竞争，密集关键帧处路径线可能抢占关键帧拾取 | **已修复** |
| **C1-P1-02 (C-R02)** | **P1** | 已确认缺陷 | 正交路径拾取、选择同步、框选及 `resolveOverlayTargetTrack` 依赖 `getActiveCameraTrack()`，未激活已选摄像机轨道上的 `OrthoPathClip`/`OrthoKeyframe` 无法按 Phase 2.9 规则编辑与显示 | **已修复** |
| **C1-P1-03 (C-R03)** | **P1** | 已确认缺陷 | `handleAnchorPick()` 按固定顺序 `Orbit → Linear → Ortho → Custom` 抢占，不同类型路径重叠时前者无条件压制后者 | **已修复** |
| **C1-P1-04 (C-R04)** | **P1** | 已确认缺陷 | ① 删除选中 `OrthoKeyframe` 后仅将 `selectedOrthoKeyframe` 置空，Gizmo 静默退回修改整段路径；② 时间线取消选择后正交 Gizmo 残留；③ Undo/Redo 替换关键帧实例后 `selectedOrthoKeyframe` 可能持有过期脱离对象引用 | **已修复** |
| **C1-P1-05 (Task A)** | **P1** | 已确认缺陷 | `ClipboardManager.pastePathClipsToTrack` 仅对 `CustomPathClip` 偏移关键帧，粘贴 `OrthoPathClip` 时关键帧停留在原时间且复用了源关键帧 UUID（违反副本独立契约） | **已修复** |
| **C1-P1-06 (Task A/B)** | **P1** | 已确认缺陷 | `CameraInspectorSupport.applyStartTimeEdit`/`applyDurationEdit` 未同步偏移/重映射 `OrthoPathClip` 关键帧；`OrthoPathClip.panByScreenOffset`、`fitToBox` 绕过 `sanitizeTargetCenter`；`sampleState(NaN)` 缺少非有限时间守卫 | **已修复** |
| **C1-P2-01 (C-R07)** | **P2** | 已确认缺陷 | 正交 Gizmo 移动与参数右键重置的 Undo 描述使用硬编码英文字符串，未接入国际化 | **已修复** |
| **C-R05** | P1 | 已核实（基准已修复） | `c7812d60` 已实现整段 `OrthoPathClip` 拖动同步平移 `clip.targetCenter` 与全部 `OrthoKeyframe`；本轮补充按 ID 查活体实例防 Undo 脱离引用 | **已验证** |
| **C-R06** | P2 | 优化评估（不修改） | `sampleOrthoPath` 仅在点击拾取或开启轨迹覆盖渲染时执行（单次 16–128 步纯算术 `< 0.02 ms`），鼠标悬停移动不触发，无明显性能瓶颈 | **暂不引入缓存** |

---

## 4. 每项问题的代码位置、原因与修复方案

1. **C1-P1-01 (C-R01) — 严格分级拾取**
   - 位置：`CameraPathEditController.pickNearestOrthoInTrack()`
   - 修复：拆分为 `bestKeyframe`（Tier 1）> `bestPathOrAnchor`（Tier 2）> `bestSightline`（Tier 3）三层独立候选，只要命中任意关键帧就绝不被路径线段覆盖。
2. **C1-P1-02 (C-R02) — 编辑轨道与输出轨道分离**
   - 位置：`CameraPathRenderer.resolveOverlayTargetTrack()`、`CameraPathEditController.resolveEditableCameraTrack()`
   - 修复：`resolveOverlayTargetTrack` 补齐 `OrthoKeyframe` 归属轨道解析；`CameraPathEditController` 统一通过 `resolveEditableCameraTrack()` 获取当前选中或激活的摄像机轨道，并据此执行拾取、框选、锁定校验与选择同步。
3. **C1-P1-03 (C-R03) — 跨路径类型竞争比较**
   - 位置：`CameraPathEditController.chooseWinningPick()` & `handleAnchorPick()`
   - 修复：收集 Orbit / Linear / Ortho / Custom Keyframe 全部有效命中后，统一按“直接关键帧点（Tier 0）> 路径曲线（Tier 1），同层按射线距离最近胜出”决定目标，消除无条件固定顺序抢占。
4. **C1-P1-04 (C-R04) — 选择与 Gizmo 生命周期**
   - 位置：`OrthoPathClip.findKeyframeById()`、`CameraPathEditController.updateFullCameraPathEdit()`、`syncSelectionFromTimeline()`、`beginGizmoUndoTransaction()`、`OrthoTargetTransformApplier.applyTranslation()`
   - 修复：关键帧被删除时直接 `clearLocalGizmoSelection()` 避免静默切换整段编辑；时间线取消选择时自动 `clearOrthoSelectionAndGizmo()`；Gizmo 与 Undo 事务统一通过关键帧 `UUID` 动态解析当前存活实例，消除 Undo/Redo 后旧引用残留。
5. **C1-P1-05 — 正交片段复制粘贴副本独立性**
   - 位置：`OrthoPathClip.OrthoKeyframe.copyWithNewId()`、`OrthoPathClip.regenerateKeyframeIds()`、`ClipboardManager.pastePathClipsToTrack()`
   - 修复：粘贴 `OrthoPathClip` 时重新生成全部关键帧 UUID 并按新起止时间偏移关键帧时间，确保副本与源片段完全隔离且关键帧落在新片段区间内。
6. **C1-P1-06 — 边界与数值安全**
   - 位置：`OrthoPathClip.sampleState()`、`panByScreenOffset()`、`fitToBox()`、`CameraInspectorSupport.applyStartTimeEdit()`、`applyDurationEdit()`
   - 修复：`sampleState` 守卫非有限 `timeSeconds`；`panByScreenOffset`/`fitToBox` 统一经 `sanitizeTargetCenter` 裁剪目标中心 Y（不误裁剪最终相机位置）；`CameraInspectorSupport` 同步支持 `OrthoPathClip` 关键帧偏移与重映射。
7. **C1-P2-01 (C-R07) — 撤销描述本地化**
   - 位置：`CameraPathEditController.java`、`OrthoPathClipPropertyAdapter.java`、`en_us.json`、`zh_cn.json`
   - 修复：新增 `gui.director.camera.ortho.undo.move_keyframe_target`、`gui.director.camera.ortho.undo.move_path`、`gui.director.camera.ortho.undo.reset_param` 中英文键并替换全部硬编码描述。

---

## 5. 未修改项目及原因

- **C-R06 (`sampleOrthoPath` 缓存)**：实查仅在鼠标点击（`handleAnchorPick` / `handleBoxSelect`）及轨迹覆盖层开启时每帧渲染调用，无鼠标移动期间重复采样，单次开销极小；按 Task F 原则暂不引入额外缓存与失效状态机。
- **Phase 2.12-A / 2.12-B 冻结管线**：未修改底层正交投影矩阵、离屏渲染、蓝图叠加层或视频导出编码管线。

---

## 6. 自动化测试与构建实际结果

- **新增专项测试**：`src/test/java/com/director/camera/Phase212C1OrthoTimelineAndMotionAuditTest.java`（6 个综合测试方法，覆盖无/单/多关键帧采样、边界裁剪、随机跳转与反向确定性、NaN 守卫、Yaw 跨界与 Pitch 限幅、Pullback 缩放不变性、移动/缩放/复制粘贴独立性、锁定保护、序列化往返、C-R01/C-R02/C-R03/C-R04 与国际化键对称性）。
- **全量测试命令**：`.\gradlew test remapJar`
- **实际结果**：
  - 测试套件：**664**
  - 测试总数：**4,693**
  - 通过：**4,689**
  - 失败 / 错误：**0 / 0**
  - 既有环境依赖跳过：**4**
  - 构建状态：**`BUILD SUCCESSFUL`**（耗时 `2m 17s`）
  - 构建产物：`build/libs/director-1.0.0.jar`（**22.70 MiB**）

---

## 7. 剩余风险与待验证项

- 本轮全部自动化测试为无头 JUnit 验证，**Vanilla、Sodium、Sodium + Iris + BSL** 下的真实视觉渲染与动态正交镜头视频导出需通过下述真机验收清单确认。
- 极端高空正交轨迹（退距 > 512 格）在不同渲染距离下的区块剔除表现将在 Phase 2.12-D 专项审查。

---

## 8. 真机验收建议

请按任务书中的 **Phase 2.12-C.1 真机验收清单（A–E 共 35 项）** 逐项验证，重点关注：
1. 复制粘贴带关键帧的 `OrthoPathClip` 后独立修改副本关键帧，确认原片段不受影响。
2. 新建第二条未激活的摄像机轨道放置 `OrthoPathClip`，在时间线选中该片段或关键帧后，在世界空间进行轨迹查看、拾取与 Gizmo 拖动。
3. 密集正交关键帧与不同类型路径（Orbit / Dolly / Custom）空间重叠时的点选优先级与取消选择后 Gizmo 清理。
4. 动态正交镜头（含 Yaw 跨界与正交尺寸缩放）在 Vanilla / Sodium / Iris + BSL 下的预览与成片导出一致性。

---

## 9. 最终提交 SHA

- 本报告随 Phase 2.12-C.1 修复提交一并入库（详见当前分支最新 commit）。
