# Phase 2.8-UX.3 — Actor Timeline & Contextual Property Organization

**性质：** PRODUCT INFORMATION ARCHITECTURE  
**基线：** `f1838b68416014ae13f7e45127682c7da683dadf`  
**真机验收：** 暂缓（本报告仅代码验收交付）

---

## 1. 基线及修改范围

| 项 | 值 |
|---|---|
| Baseline | `f1838b68`（UX.2-R1 合入） |
| 目标 | UX.2-R1 前置收尾 + 时间线/属性信息架构整理 |
| 禁止 | UX.4、C.2、Schema v2、冻结数学/渲染/持久化 |

---

## 2. UX.2-R1 前置收尾结果

| ID | 结论 | 证据 |
|---|---|---|
| PRE-01 命令结果一致性 | **已修** | `create`/`place`/`addSpawnAppearance` 非 APPLIED 抛错；调用方捕获 `IllegalStateException` |
| PRE-02 relocate 语义 | **已修** | 无轨时抛「请先添加出场」，不再 `attach` |
| PRE-03 精准删除选择 | **已修** | `DeleteActorCommand.dropOwnedSelectionItems` + Hub `dropTimelineSelectionOwnedBy` |
| PRE-04 组调整结果 | **已修** | `relocateGroup` 检查 `Result.APPLIED`，拒绝返回 0 |
| PRE-05 R1 报告 | **已补** | `docs/reviews/PHASE_2_8_UX2_R1_PLACEMENT_CONSISTENCY_REPORT.md` |

---

## 3. 原有 UI 关系与修改后关系

| 原关系 | 修改后 |
|---|---|
| 身份面板一行五个平级按钮 | **场景操作**卡（添加出场主入口 + 世界点击次入口；调整位置）与 **身份管理**卡（克隆/删除/姿态）分离 |
| 轨道创建按钮混排 | 按 **出场 / 表演 / 交互** 三组 Card |
| Spawn 属性平铺 | **时间 / 位置与姿态 / 出场动画** Card 分组 |
| 成功提示硬编码中文 | i18n 键 + 头测回退模板；工程切换清提示 |

---

## 4. 时间线视觉层级

未改 Timeline Schema v2 / 轨道数据模型。

现有结构映射：

| 创作分类 | 现有实现 |
|---|---|
| Presence（出场） | Actor 轨主带上的 Spawn / Transform |
| Performance（表演） | 展开子行：动作 / 姿态 / 状态 interval |
| Interaction（交互） | LookAt interval 子行 |

折叠后仍用紧凑色条提示 interval；不重复绘制逻辑片段。相机/音频/容器/灯光轨未改。

**MANUAL_REQUIRED：** 窄屏折叠视觉与色条辨识需真机确认。

---

## 5. 片段创建入口矩阵

| 分类 | 主入口 | 快捷入口 | 命令 |
|---|---|---|---|
| 添加出场 | 身份面板「添加出场」→ 摄像机 | 世界点击 PLACE；组「添加出场」 | `place` / `placeGroupAppearances` |
| 调整位置 | 身份面板「调整位置」 | 组调整位置 | `relocate` / `relocateGroup` |
| Transform 检视 | 轨道「出场」组 | — | `openTransformInspector` |
| 预设动作/姿态/状态 | 轨道「表演」组 | 动作笔刷 | `ActorTrackClipAuthoringService` |
| 路径移动 | 表演组内 Path UI | — | 既有 path 命令 |
| LookAt | 轨道「交互」组 | — | `LOOK_AT_CAMERA` |

未新增未实现功能按钮。

---

## 6. 属性上下文矩阵

| 编辑目标 | 解析 | 主面板 | 隐藏 |
|---|---|---|---|
| Actor Identity | Hub + PCS.inspectActor | 基本信息/外观/骨架 | 片段 TRS、动画采样 |
| Actor Track | SM.TRACK | 轨道基本 + 创建分组 | 身份皮肤大段可经 Inspect 跳转 |
| Spawn Clip | SM.CLIP → Spawn | 时间/姿态/出场动画 | 身份 type/skin |
| Animation / Pose | interval 或 entity | 对应 interval 适配器 | 身份参数 |
| Preset Action | ActorActionClip | Action 适配器 | 身份参数 |
| Route | ActorRouteClip | Path/Route UI | 身份参数 |
| LookAt / Relation | LookAt/Relation | 交互适配器 | 身份参数 |
| Bone/Keyframe | BoneSelection | Pose 工具链 | — |

`ActorEditTargetKind` + `ActorEditTargetResolver` 提供产品语义分类（非新持久化类型）。

---

## 7. 各类属性面板参数分组

- **身份：** 名称/类型 → 场景操作 → 身份管理 → 皮肤 → 用量  
- **Spawn：** 时间 → 位置与姿态（含 yaw/pitch/roll/scale）→ 出场动画（默认折叠）→ 内嵌 interval  
- **轨道：** 基本 → 绑定演员 → 出场/表演/交互创建  

---

## 8. 重复入口处理清单

| 原入口 | 处理 |
|---|---|
| 「在摄像机处添加出场」与「添加出场」并列 | 合并：主按钮=摄像机添加出场；次按钮=世界点击 |
| 「在摄像机处调整位置」长文案平级 | 主按钮「调整位置」，tooltip 说明摄像机 |
| 组入口 | 保留组级添加出场/调整位置（语义已分离） |

---

## 9. 功能保护矩阵

| 能力 | 可访问 | 原命令 | Undo |
|---|---|---|---|
| 创建/放置/添加出场/调整位置 | 是 | 是 | 是 |
| 克隆/删除 | 是 | 是 | 是 |
| 组出场/组调整 | 是 | 是 | 是 |
| 轨道片段创建（动作/姿态/状态/LookAt） | 是 | 是 | 是 |
| 路径移动 / Make Unique | 是 | 是 | 是 |
| 出场动画预设与混合 | 是 | 是 | 是 |

未删除唯一功能入口。

---

## 10. 通知及国际化

- 放置成功/自动追加：`gui.director.actor.placement.success*`（zh/en）  
- 场景/身份/三分类/Spawn 分组键已写入 `zh_cn.json` / `en_us.json`  
- `ContainerTimelineService.setTimelineModel` → `clearAllFeedback` + 组反馈清理  
- 头测无语言包时回退中文模板，避免空提示  

---

## 11. 自动化测试结果

专项：`Phase28UX3ActorTimelinePropertyTest` T01–T20  

| 测试 | 分类 |
|---|---|
| T01–T04、T11、T14–T16、T18–T19 | BEHAVIOR_VERIFIED |
| T05–T10 | BEHAVIOR_VERIFIED（解析器/上下文） |
| T12–T13、T20 | PARTIAL_CONTRACT |
| 布局窄屏/色条 | MANUAL_REQUIRED |

```
.\gradlew.bat test build --rerun-tasks
BUILD SUCCESSFUL
tests = 3318
failures = 0
skipped = 3
```

专项 `Phase28UX3ActorTimelinePropertyTest`：20/20 通过。

---

## 12. 修改文件清单

**生产**

1. `ActorPlacementEditing.java`  
2. `ActorGroupTimelineCommandService.java`  
3. `ActorSelectionHub.java`  
4. `DeleteActorCommand.java`  
5. `ActorPickController.java`  
6. `ActorProjectPropertyAdapter.java`  
7. `ActorTrackPropertyAdapter.java`  
8. `EntitySpawnClipPropertyAdapter.java`  
9. `ContainerTimelineService.java`  
10. `ActorEditTargetKind.java` / `ActorEditTargetResolver.java`（新增）  
11. `TimelineRenderer.java`（注释映射）  
12. `zh_cn.json` / `en_us.json`  

**测试 / 文档**

13. `Phase28UX3ActorTimelinePropertyTest.java`  
14. `ActorPlacementEditingTest.java`  
15. `PHASE_2_8_UX2_R1_PLACEMENT_CONSISTENCY_REPORT.md`（补齐）  
16. 本报告  

---

## 13. 冻结模块保护

未修改 Runtime 所有权、Journal、Chunk barrier、BlockEntity NBT、COMMITTED、Archive/Timeline Schema v2、Sodium/Iris、容器建造、相机/音频核心、混合/IK/LookAt/路径采样数学、导出快照。未进 UX.4 / C.2。

---

## 14. 尚未解决的问题

| 项 | 优先级 |
|---|---|
| 共同空闲时间 64 次迭代压力 | P3 |
| 组提示仍有部分硬编码中文 | P3（部分已 i18n） |
| 属性面板视觉仍依赖现有 Card，未做完整 tab 化（示意中的演员/出场/动画/路径页签） | P3 → UX.4 可继续 |
| 动画编辑器大规模整理 | UX.4 |
| 真机窄属性面板与时间线色条 | MANUAL_REQUIRED |

---

## 15. UX.4 建议

- 动画编辑器与素材库主流程  
- Make Unique / 共享引用可视化加强  
- 属性面板按编辑目标的轻量页签（不新建大型 UI 框架）  
- 组提示全面 i18n  

---

## 16. 合并真机验收清单（暂缓）

1. 身份面板：添加出场 / 调整位置 / 克隆删除分区清晰。  
2. 无出场时调整位置有明确提示。  
3. 多选 A+B+相机后删 A，B 与相机仍选中。  
4. Spawn 属性分组可读；选中动画 interval 不刷身份皮肤。  
5. 切换工程后旧成功提示消失。  

**停止点：** 等待代码审查。
