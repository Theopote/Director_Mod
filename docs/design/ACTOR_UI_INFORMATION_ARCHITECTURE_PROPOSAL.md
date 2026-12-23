# Actor UI Information Architecture Proposal — Phase 2.8-UX.0

**性质：设计建议，禁止本轮实施。**  
映射到现有类与入口，避免空想新系统。

用户五层（产品分类，≠ Java 包）：

1. **Actor** — 谁来演  
2. **Presence** — 何时何地出现  
3. **Performance** — 正在做什么  
4. **Interaction** — 与场景关系  
5. **Assets** — 可复用成果  

---

## 1. 目标面板关系图

```mermaid
flowchart LR
  List[演员列表 Actor] --> Select[唯一选择上下文]
  Select --> Props[属性面板随选中变化]
  Select --> Scene[场景工具]
  Select --> TL[时间线编排]
  Assets[素材库 Assets] -.->|拖放/绑定| TL
  Assets -.->|应用到选中| Props
  AnimEdit[动画编辑器] -->|编辑素材或独立副本| Assets
  Diag[诊断抽屉] -->|定位| Select
```

原则：**一个功能一个主编辑入口**；场景/右键仅为快捷，不维护第二套逻辑。

---

## 2. 推荐面板结构

| 面板 | 职责 | 现有落点 | 不应再做 |
|---|---|---|---|
| 演员列表 | 创建/选中/分组/克隆/删除 | `ActorProjectPropertyAdapter` 列表区 | 动画参数、路径点编辑 |
| 属性面板 | 仅当前选中对象 | `PropertiesPanel` + 适配器 | 多对象混显 |
| 时间线 | Presence/Performance/Interaction 编排 | `TimelinePanel` + bands | 共享骨架定义编辑 |
| 场景工具 | 放置、TRS、骨骼、注视、路径绘制 | Toolbar + Controllers | 素材库 CRUD |
| 素材库 | 动画/路径/皮肤/模型/骨架浏览复用 | 拆出 Actors 内嵌 Tab → 独立库（演进） | 播放头控制 |
| 动画编辑器 | 关键帧/曲线/姿势 | Pose 工具 + Dope + Bone rows | 演员全局管理 |
| 诊断 | 异常与定位 | Diagnostics Tab → 可降为抽屉 | 长期占主创作区 |

---

## 3. 推荐演员列表结构

对应现有：`renderActorList` / `renderGroupList`。

```
+ 创建演员
演员 A   [选中]
演员 B
— 分组 —
组 甲 (折叠)
素材入口 → 打开素材库（不在此页堆动画表）
```

克隆后：**引导放置**（弥补 `cloneActor` 不建轨），不强迫用户理解 Registry vs Track。

### 3.1 放置三操作（UX0-15，对齐产品建议）

| 操作 | UI 文案建议 | 绑定 API |
|---|---|---|
| 创建演员 | 创建 / 增加演员 | `create` |
| 添加出场 | 添加出场（勿再笼统叫「放置」若易误解） | `place` |
| 调整位置 | 调整位置 / 移到此处 | `relocate` + Gizmo |

自动追加若保留：必须跳播放头或 Toast+选中新片段（产品确认前不改代码）。

---

## 4. 推荐时间线片段组织（不改 Schema）

视图层折叠，底层仍用现有 clip 类型：

| 用户行标签 | 映射 |
|---|---|
| 出场 Presence | SPAWN 范围 + DESPAWN + Spawn TRS/根关键帧 |
| 表演 Performance | ANIMATION / ACTOR_ACTION / ACTOR_POSE / ACTOR_ROUTE / 预设 |
| 交互 Interaction | LOOK_AT / RELATION / 道具 ACTION |

现有 `TimelineRenderer` behavior/spatial bands 已接近，建议 **命名对齐中文用户层**，隐藏 `EntityClipType` 技术名于高级。

`EntityTransformClip`：UX.5 补创建入口或明确废弃并迁到 Spawn 根关键帧叙事。

---

## 5. 推荐属性面板组织（色块分组）

随选中类型切换（概念对齐用户示意图）：

### 选中演员（Actor）
- **基本属性**（蓝）：名称、类型、分组  
- **外观**（绿）：皮肤、模型、体型  
- **骨架**（紫）：绑定、风格（高级）  

### 选中出场 / Spawn（Presence）
- 时间窗、位置、朝向（仅 yaw 默认）、缩放、可见  

### 选中表演片段（Performance）
- 动画/预设/路径/步态参数  

### 选中交互（Interaction）
- 注视目标、关系、道具  

实现锚点：现有适配器拆分渲染区块；色块可复用模组内既有参数分组视觉。

---

## 6. 推荐动画编辑入口

| 用户意图 | 主入口 | 现有代码 |
|---|---|---|
| 改「这个演员这一段」 | 时间线选动画 → 属性「编辑」进 Pose | AssetEditing + BoneGizmo |
| 改共享素材 | 素材库打开资产 | AnimationAssetPanel |
| 独立化 | 属性明确按钮「制作独立副本」 | `makeIndependent` |

退出：统一 `ActorAnimationEditingLifecycle`；有未提交草稿则确认（UX.4）。

---

## 7. 推荐素材库结构

| 分区 | 现有 |
|---|---|
| 动画 | `AnimationAssetLibrary` + Panel |
| 路径 | `ActorPathLibraryPanel` |
| 模型/骨架 | `CustomModel/Rig` + BbModel（现藏在演员属性） |
| 皮肤 | Skin 路径管理 |
| 姿势 | `ActorPoseGallery` / SavedPose |

远期独立「素材库」面板；近期可保留 Actors Tab，但 **Pose 工具不再完整嵌同一库 UI**（MERGE 重复）。

---

## 8. 推荐场景工具布局

保持三工具：`actor_select` / `actor_pose` / `actor_path`。  
Select 下 TRS + Look 子模式保留。  
属性侧只显示 **与当前工具相关的场景操作**，完整库浏览回素材库。

---

## 9. 推荐右键菜单

| 位置 | 保留 | 调整 |
|---|---|---|
| 演员列表 | 放置、克隆、删除、重命名 | 克隆后提示放置 |
| 时间线轨道 | 按 Presence/Performance/Interaction 分组创建 | 「Transform」名实相符或移除误导 |
| 片段 | 剪辑类操作 | 高级技术类型收入子菜单 |

---

## 10. 快捷键与模式退出（建议）

| 动作 | 建议 | 现有 |
|---|---|---|
| ESC | 退出放置 / 取消骨骼草稿 / 清工具优先序 | Placement cancel；Lifecycle 部分 |
| 统一「完成编辑」 | Pose/Path 明确 Done | 部分靠切工具 |

具体键位 UX.2 定；本轮不改输入。

---

## 11. 与功能保护对齐

每项保留能力见主报告「功能保护矩阵」。  
目标是 **降低理解成本与入口数量**，不是削减导出/Undo/创作能力。
