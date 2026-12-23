# UX0-13 / UX0-14 — Placement Consistency & Export Render Boundary

**审计对象提交：** `f91d0f9dd1caec3e4995af8c5cb2e78b5ab95719`  
**性质：** STRICT AUDIT ONLY · 不实施重构 · 不改渲染管线  

---

## UX0-13：演员放置入口一致性

### 1. 入口清单

| 入口 | 类 / 方法 | 预览 | 提交路径 | 旋转约定（f91d0f9d） |
|---|---|---|---|---|
| 新建放置 | `ActorPlacementController` `updatePreviewPosition` / `placeActorAt` | 实体 `yaw=camera.yaw`，`pitch=0` | `ActorPlacementEditing.create(..., Vector3f(yaw,0,0))` | 直立 + yaw |
| 拾取重放 | `ActorPickController` PLACE 模式 | 无独立预览姿态规则（沿用场景实体） | `ActorPlacementEditing.relocate(..., Vector3f(yaw,0,0))` | 直立 + yaw |
| 属性重放至相机 | `ActorProjectPropertyAdapter.placeActorAtCamera` | 无 | `ActorPlacementEditing.relocate(..., Vector3f(yaw,0,0))` | 直立 + yaw |
| 组放置 | `ActorGroupTimelineCommandService.placeGroupAtCamera` / `placeGroup` | 无组预览姿态 | **直接** `clip.setYawDeg` / `setPitchDeg(uprightPitch=0)` | 直立 + formation yaw |
| 统一写入门面 | `ActorPlacementEditing.create` / `relocate` / `attach` | 无 | 原样写入 `rotation.x→yaw, y→pitch, z→roll` | **不强制直立** |

### 2. 规则一致性矩阵

| 规则 | 新建预览 | 新建提交 | 拾取重放 | 属性重放 | 组放置 | PlacementEditing |
|---|---|---|---|---|---|---|
| 位置来自点击/相机 | 是 | 是 | 是 | 相机位 | 队形基点 | 透传 |
| Yaw 可跟相机/队形 | 是 | 是 | 是 | 是 | 是 | 透传 |
| Pitch 默认 0 | 是 | 是 | 是 | 是 | 强制 0 | **调用方负责** |
| Roll 默认 0 | 隐式 | 是 | 是 | 是 | 未改 roll 字段* | 透传 |
| Undo | N/A | Place actor 命令 | relocate 写通道命令 | 同左 | GroupEdit | 是 |
| 后续可手改 Pitch/Roll | — | **是**（Spawn 属性滑条 -90..90） | 同 | 同 | 同 | 不锁定 |

\*组放置 `setPitchDeg(0)`；roll 若原 clip 已有值，place 路径未统一清零 → **组路径与单人路径在 roll 上不完全对称**（单人提交显式 `roll=0`）。

### 3. `ActorPlacementEditing` 能否作为统一业务入口？

| 能力 | 现状 |
|---|---|
| 创建 + 注册 + Spawn + Undo | 有（`create`/`attach`） |
| 重放现有演员 | 有（`relocate` → 根通道/或无轨时 attach） |
| 直立策略（pitch/roll=0） | **无** — 调用方各自构造 `Vector3f` |
| 预览姿态 | **无** — 仅 Controller 实体刷新 |
| 组放置 / 队形 | **无** — `ActorGroupTimelineCommandService` 旁路 |
| 合法性（播放中、关系、路径占用） | relocate 有；create 有 editable 检查 |

**结论（建议，不实施）：**

- **可以**让 `ActorPlacementEditing` 承担「提交旋转规范化」：例如 `orientationFromCameraYaw(yaw)` → `(yaw,0,0)`，所有单人 create/relocate 调用点改走该工厂方法。  
- **不宜**立刻做成大型 PlacementManager。  
- 组放置可抽共享 `normalizePlacementOrientation(yaw)` / `applySpawnPose(clip, pos, yaw)`，仍由 Group 服务编排队形；不必强行塞进 Editing。  
- 预览与提交应调用**同一**规范化函数，避免再漂移。

### 4. 重复实现与合并方案（仅建议）

```
创建放置 / 拾取重放 / 属性重放
        │
        ▼
 ActorPlacementEditing  ← 增加 upright orientation helper（建议）
        │
        ├── preview: 同一 helper 喂给实体 refresh
        └── commit: create / relocate

组放置
        │
        ▼
 共享 helper(yaw→pitch0,roll0) + 现有 placeGroup 队形逻辑
```

**测试缺口（f91d0f9d）：** 仅 `ActorGroupTransactionsTest` 断言 pitch=0；新建/拾取/属性三入口与预览无自动化；`ActorPlacementEditingTest` 仍使用非零 pitch（`Vector3f(30,20,10)`）证明门面**允许**非直立——与产品「放置默认直立、属性可再改」兼容，但未锁定默认策略。

### 5. 产品澄清（已由审查确认方向）

放置默认直立 ≠ 禁止后续 Pitch/Roll。  
证据：`EntitySpawnClipPropertyAdapter` 仍提供 pitch 滑条与 roll 输入。

---

## UX0-14：编辑辅助渲染 vs 正式渲染边界

### 1. 分类表

| 类别 | 组件 | 导出时（f91d0f9d） | 判定 |
|---|---|---|---|
| 1. 纯编辑器辅助 | `ActorSelectionOutline.capture` / `render` | `isExporting()` 直接 return | **正确跳过** |
| 2. 骨骼操作辅助 | Bone gizmo 等（Director UI / 场景叠加） | 导出通常无 Director chrome | 非本 diff 焦点 |
| 3. 演员正式模型 | 原版 `PlayerEntityModel` cuboids + 分节 `director_upper/lower` | 应渲染 | — |
| 4. **平滑肢体关节补面** | `PlayerJointSeam` + `ContinuousLimbMesh` via `director_joint_connector` | **`render` 遇导出 return false** | **高风险误分类** |
| 5. 阴影几何 | Iris shadow 消费同一 vertex path | 导出跳过 seam/outline 意在防溢出 | 副作用见下 |

### 2. `PlayerJointSeam` 实际职责（代码证据）

1. 类注释：`A single closed skin surface replaces both rigid pieces and the old patch mesh.`  
2. `PlayerJointModel.apply`（作者骨骼激活时）：隐藏整肢，隐藏 upper/lower，**仅显示** `director_joint_connector`，并 `PlayerJointSeam.update(...)` 生成变形网格。  
3. `PlayerJointConnectorMixin`：`renderCuboids` 开头若 `PlayerJointSeam.render(...)==true` 则 **cancel** 原版 cuboid，改画连续网格。  
4. `PlayerActorModelMixin.setAngles`：每帧 `beginOwner` + `PlayerJointModel.apply` — **正式角色渲染路径**，非仅描边。  
5. `ActorSelectionOutline.segment` 也会 `beginOwner` + `apply`，用于选中半肢描边；seam 的 `acceptsQuad`/`halfMask` 在 MASK 为空时放行全网格。

**结论：`PlayerJointSeam` 是正式模型关节补面（authored 前臂/小腿时），不是纯选择辅助图形。**  
f91d0f9d 注释「Joint seam is selection/preview geometry」与调用链 **不符**。

### 3. 导出保护的实际效果

当 `isExporting()==true` 且关节已 authored：

| 步骤 | 行为 |
|---|---|
| `PlayerJointModel.apply` | 仍执行：`part.hidden=true`，connector `visible=true`，seam mesh **仍 update** |
| `PlayerJointSeam.render` | **立即 false**（导出保护） |
| Mixin | 不 cancel → 渲染 connector 的 **1×1×1 占位 cuboid**（`PlayerJointModel.split` 注释：placeholder） |
| upper/lower | 仍 `visible=false` |

→ 预览：连续皮肤表面；导出：占位小方块 / 缺肢风险。  
→ 与「解决 BufferBuilder 溢出」目标冲突于 **画面正确性**。  
→ **预览 ≠ 导出**（authored 平滑肢）。未 authored 关节时 connector 不可见，影响较小。

**Outline 跳过导出：** 合理（纯辅助）。  
**Seam 一并跳过：** 审计判定为 **可疑 / 可能 P1 视觉回归**，须真机验证弯曲手臂/腿导出。

### 4. `isExporting()` 作用范围

| 阶段 | `exporting` 标志 | 证据 |
|---|---|---|
| `start()` 成功入口 | `exporting.set(true)` 在 worker 启动前 | `VideoExportManager.start` ~196 |
| 准备 / 冻结时间线 / 拍帧 | true | worker 内 `frozen.install()` 等 |
| 正常完成 / 异常 / finally | `exporting.set(false)` | ~266, 332, 345 等 |
| `requestCancel` | 置 cancel；标志在收尾路径清除 | `cancelRequested`；收尾仍走 finally |
| HUD 抑制 | `shouldSuppressVanillaHud` = exporting \|\| HudLock | 与 seam 无关 |

导出全程（含准备帧）`isExporting()` 为 true → seam/outline 保护覆盖整个导出会话，不只是编码瞬间。  
取消/恢复后应回 false；若异常路径漏清 → 编辑器也会丢 seam（**NOT_VERIFIED** 全路径，建议专项回归）。

### 5. `ActorSelectionOutline` null / empty

```java
if (selected == null) return;
if (selected.isEmpty() || selected.contains(ROOT)) { model.render(...); return; }
```

- `capture` 仅在选中匹配演员时 `SELECTIONS.put`；未 capture 则 `get` 为 null → 不画描边。合理。  
- empty = 整演员选中语义 → 全模型描边。合理。  
- 调用方语义一致性：**MANUAL_REQUIRED**（多选骨、自定义模型 display entity）。

### 6. 真机 / 专项验证需求（禁止本轮改管线）

| ID | 场景 | 期望核对 |
|---|---|---|
| MAN-EXPORT-01 | 无关节作者：导出站立玩家 | 与预览一致；无溢出 |
| MAN-EXPORT-02 | SMOOTH 弯曲前臂/小腿后导出 | **是否缺肢/缝隙/小方块** |
| MAN-EXPORT-03 | Iris 开阴影导出同姿势 | 溢出是否仍消失；几何是否正确 |
| MAN-EXPORT-04 | 导出中取消后回编辑器 | 关节补面是否恢复 |
| MAN-OUTLINE-01 | 选骨 / 选整演员描边 | null/empty 无误伤 |

**后续修复方向（仅记录，不实施）：** 导出应跳过 **outline 颜色/mask 路径**，但保留 **正式 seam 几何**；或导出时改走不依赖 outline MASK 的 seam 全量绘制，并限制写入 Iris 的缓冲策略——属渲染专项，非 UX.1。

---

## 与 UX.0 主报告交叉

- 新缺陷：**UX0-P1-03**（Seam 误作辅助导致导出几何退化风险）  
- 新缺陷：**UX0-P2-07**（放置直立规则分散四入口 + Editing 无规范化）  
- 新缺陷：**UX0-P3-06**（放置测试仅覆盖组入口）  
- 放置直立策略本身：**KEEP**；属性可改 pitch/roll：**KEEP**
