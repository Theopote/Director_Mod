# Phase 2.8-UX.1 — Actor Information Architecture & Selection Context Consolidation

**性质：** CONTROLLED IMPLEMENTATION（有限生产修改；禁止大规模 UI / UX.2–5 / C.2）  
**基线：** `b825f9182859a9b923ba1f9d95b6ff33d077e471`  
**完成条件：** 本报告 + 自动化测试 + 全量构建；完成后停止等待审查  

---

## 1. 基线与提交范围

| 项 | 值 |
|---|---|
| 仓库 | https://github.com/Theopote/Director_Mod |
| 开发基线 | `b825f918`（UX.0 文档收尾） |
| UX.0 审查结论 | 报告基本通过；判断需按产品复审修正（见 §6） |
| 本阶段禁止 | 大规模 Dock 重构、放置算法/组放置改造、Format v3、冻结模块 |

### 生产修改文件

| 文件 | 变更 |
|---|---|
| `PropertyContextService.java` | `SelectionType.ACTOR` → `onActorIdentitySelectionChanged`（不清空 inspection） |
| `ActorProjectPropertyAdapter.java` | 列表选择：`inspectActorObject`；去掉 `selectTrack` 降级 |
| `ActorDeletionService.java` | 删除时清理 Hub PLACE + PCS |
| `ToolCommandsImpl.java` | ESC/清选择时 `cancelPlace` |

### 测试 / 文档

| 文件 | 变更 |
|---|---|
| `Phase28UX1SelectionContextTest.java` | **新增** T01–T24（头less 可跑项） |
| 本报告 | 交付 |
| UX.0 主报告 | 克隆/Transform/P04 判断复审修正 |

---

## 2. 面板职责矩阵（现状 → 目标）

| 面板/表面 | 当前宿主 | 主入口 | 快捷入口 | 选择依赖 | 编辑对象 | 数据所有权 | Undo | 目标宿主 | 迁移 |
|---|---|---|---|---|---|---|---|---|---|
| 演员列表 | ActorsPanel / ProjectAdapter | Actors 项目 Tab | 属性 inspect | Hub + inspection | 身份/外观/组 | Registry | 是 | **左侧演员列表** | UX.1 接线已强化身份选择 |
| 属性面板 | PropertiesPanel | 常驻 | — | PCS 仲裁 | 当前选中 | 各适配器 | 是 | **右侧属性** | UX.1 仲裁；色块 UX.3 |
| 时间线 | TimelinePanel | 时间线窗 | 菜单加轨 | SM TRACK/CLIP | 编排片段 | Timeline | 是 | **底部编排** Presence/Performance/Interaction 视图 UX.3 |
| 场景工具 | Toolbar | Select/Pose/Path | — | 工具 + Hub | 空间/骨骼/路径 | Controllers | 是 | **场景工具条** | 保留；模式规则 §5 |
| 动画素材 | Actors 动画 Tab + Pose 工具 | 双入口 | — | 选中演员 | AnimationAsset | 世界库 | 是 | 素材库主入口 | **UX.4** MERGE |
| 路径库 | Actors 路径 Tab | 路径 Tab | Path 工具 | 面板局部 | Path library | 世界库 | 是 | 素材库 | UX.4 |
| 诊断 | Actors 诊断 Tab + 片段 Runtime UI | 双面 | — | 可选 | 只读 | Diagnostics | 无 | 可降抽屉 | UX.1 仅文档；不强制抽屉 |
| EditorTool 属性 | Properties TOOL | 工具激活 | — | 工具 | 工具侧创作 | 委托 | 是 | 收缩为场景操作 | UX.3/4 |

五层产品分类映射到 **现有四区布局**（左演员 / 中场景 / 右属性 / 底时间线），**不是**五个独立 Dock。

---

## 3. 选择状态权威矩阵

| 状态类 | 权威所有者 | 写入方 | 读取方 | 可否与其它并存 |
|---|---|---|---|---|
| 1. 演员身份 | `ActorSelectionHub.currentActorId` + `SelectionType.ACTOR` + 可选 `PCS.actorInspection` | Hub / 列表 / 世界点选 | Outline、属性、工具 | 是（关联高亮轨 ≠ SM TRACK） |
| 2. 时间线片段 | `SelectionManager` TRACK/CLIP/KEYFRAME + TimelineModel 选区 | 时间线点击 | PCS TIMELINE、属性适配器 | 与身份互斥于属性主展示（选片段清 inspection） |
| 3. 骨骼 | `ActorBoneSelectionController` | Hub.selectBone / Pose | 骨骼属性、gizmo | 需身份 + Pose 工具 |
| 4. 路径/控制点 | `ActorPathLibraryPanel` / PathController 局部 | 路径 UI | Path 工具属性 | **局部**；不进 Hub |
| 5. 工具模式 | `ToolRegistry` | Toolbar | PCS TOOL、gizmo | 与时间线按最近交互择一 |
| 6. 临时放置 | Hub `PLACE` + `pendingActor` | beginPlace | PickController | 与身份可叠；ESC/清选择取消 |
| 7. Hover | Bone hover 等 | 指针 | 仅视觉 | **不得**改持久编辑目标 |

**禁止**新增第二套全局选择管理器。

---

## 4. 属性上下文仲裁规则（确定性）

PropertiesPanel 顺序（不变）：RootKey → KeySelection → **actorInspection** → TOOL / TIMELINE / NONE。

| 用户动作 | 期望属性 | 实现要点（UX.1） |
|---|---|---|
| 选演员列表 | 身份/外观 | `selectActor` → Hub + `inspectActorObject`；SM 保持 ACTOR |
| 选出场/动画/路径/交互片段 | 该片段 | SM CLIP → `onTimelineSelectionChanged` 清 inspection |
| 骨骼编辑 | 骨骼相关 | Pose 工具 + bone；inspection 可被 tool 清 |
| 路径编辑 | 路径上下文 | TOOL / 局部 |
| 清除/删除 | 无残留 | PCS.clear / Hub.clear；删除服务已接 |

主动选择 > 工具上下文 > 关联高亮。Hover 不改编辑目标。属性刷新不得隐式写工程数据（既有契约）。

---

## 5. 模式状态转换规则

| 模式 | 进入 | 编辑目标 | ESC | 切工具 | 删对象 |
|---|---|---|---|---|---|
| Select | 工具 / selectWholeActor | 演员 TRS / look | 清方块选区；PLACE→cancelPlace（UX.1） | 保留/清 gizmo 按 Hub | Hub+PCS 清 |
| Pose | selectBone / Pose 工具 | 骨骼草稿 | 取消 bone draft（既有） | cancelTransient | deactivate |
| Path | Path 工具 | draft/锚点 | 取消拖/清锚（既有） | deactivate controller | — |
| Placement | beginPlace / create placement | pending | cancelPlace（Hub+全局清选择） | — | 删 pending 演员清 PLACE |

动画草稿完整生命周期 → **UX.4**。不改 MC 左右键分工。

---

## 6. UX.0 判断复审（产品确认）

| 问题 | UX.0 原判 | 复审 |
|---|---|---|
| 克隆不建轨 | P1 | **非缺陷**；先创建后编排 |
| TransformClip 无创建 | P1 | **先评估与 Spawn 根关键帧重复**；勿盲目加 UI |
| 自动追加无反馈 | P2 | **确认** → UX.2 方案 A 改良 |
| 组放置不一致 | P2 | **确认** → UX.2 |
| Spawn 首尾相接 | P2 | **边界回归**；last-wins 已核实 |
| 多套选择 | P2 | **仲裁统一**；不重写（本轮接线） |
| 动画双入口 | P3 | UX.4 整理 |
| 未实现关系 | P2 | **隐藏**；不急开发 |
| Hand IK 名实 | P2 | **改文案**；保留握持 |

放置产品规则（**未实施，UX.2**）：创建 / 添加出场 / 调整位置；自动追加+反馈；组明确语义；**静音不释放时间占用**。

---

## 7. 本轮确认并修复的缺陷

| ID | 问题 | 修复 |
|---|---|---|
| UX1-SEL-01 | SM ACTOR 走 catch-all 清空 inspection | `onActorIdentitySelectionChanged` |
| UX1-SEL-02 | 列表选择 `selectTrack` 抢 TIMELINE | 去掉 SM selectTrack；inspect 身份 |
| UX1-SEL-03 | 删除后 PLACE/inspection 可能残留 | DeletionService 清 Hub+PCS |
| UX1-SEL-04 | 全局清选择不取消 PLACE | ToolCommandsImpl.cancelPlace |

---

## 8–9. 修改内容 / 文件清单

见 §1。

---

## 10. 自动化测试逐项

| ID | 结果 | 说明 |
|---|---|---|
| T01 列表身份 | PASS | |
| T02 场景式身份 | PASS | headless 用 selectActor 等价身份路径；`selectWholeActor` MANUAL |
| T03 出场片段 | PASS | |
| T04 动画片段 | PASS | |
| T05 路径片段 | PASS | |
| T06 交互片段 | PASS | |
| T07 骨骼 | PASS* | 能力/身份；完整 Pose 激活 MANUAL |
| T08 路径局部 | PASS | Hub 不被污染 |
| T09 主动 vs 关联 | PASS | SM 保持 ACTOR |
| T10 Hover/ACTOR 不毁 inspection | PASS | |
| T11 删演员 | PASS | |
| T12 删片段 | PASS | |
| T13 Undo | PASS | |
| T14 Redo | PASS | |
| T15 新建/清理 | PASS | |
| T16 打开/换模型 | PASS | |
| T17–T18 世界/维度 | PASS* | clear API；真机切换 MANUAL |
| T19 工具切换 | PASS | |
| T20 ESC/PLACE | PASS | |
| T21 导出结束 | PASS* | clear 幂等；真机导出 MANUAL |
| T22 无循环风暴 | PASS | |
| T23 选择不改数据 | PASS | |
| T24 放置/导出回归子集 | PASS | place 追加不挪旧 Spawn + pitch0 |

---

## 11. 性能影响

未引入全量扫描/序列化/逐帧磁盘 IO。选择切换仅 Hub/SM/PCS 状态更新。

---

## 12. 冻结模块保护

未改：世界交接、Chunk/BE、工程事务、Archive/Schema v2、Sodium/Iris、容器、相机、音频、混合/IK/路径数学、导出快照所有权。未启动 C.2。未实施 UX.2–5 放置算法。

---

## 13. 真机验收清单

- [ ] 演员列表点击 → 右侧为身份/外观（非轨道静音页）
- [ ] 时间线点 Spawn/动画/路径/关系 → 属性切到对应片段
- [ ] 从片段再点列表演员 → 回到身份属性
- [ ] 场景点选演员 → 列表/轮廓一致
- [ ] ESC 取消「放置」模式
- [ ] 删除选中演员 → 属性无残留
- [ ] Undo/Redo 删除后选择合法
- [ ] f91d0f9 九项能力无回归（直立/导出等）
- [ ] `selectWholeActor` / Pose 选骨（T02/T07 补完）
- [ ] 世界/维度切换清理（T17/T18）

---

## 14. 未解决问题

- 自动追加反馈 / 静音占时 / 组放置语义 → **UX.2**
- 属性色块与时间线用户行 → **UX.3**
- 动画双入口 MERGE → **UX.4**
- Transform vs 根关键帧评估、关系隐藏 → **UX.5**
- 诊断抽屉 → 不强制本轮

---

## 15. UX.2 建议

1. 方案 A 改良：保留 `nextFreeSpawnStart`；成功后 **跳播放头 + 选中新 Spawn + Toast**。  
2. UI 文案：添加出场 / 调整位置 分离。  
3. 组：整体添加出场 vs 整体调整位置。  
4. 重叠检测：**含静音**（静音不释放时间）。  
5. 不回归 f91d0f9 通过项。

---

## 16. 构建结果

```
.\gradlew.bat test build --rerun-tasks
```

| 项 | 结果 |
|---|---|
| 命令 | `.\gradlew.bat test build --rerun-tasks` |
| 结果 | **BUILD SUCCESSFUL**（约 4m 24s） |
| 全量测试 | **3232** 通过 / **0** 失败 / **0** 错误 / **3** 跳过 |
| Phase28UX1SelectionContextTest | **26** 通过 / 0 失败（含 T01–T24 及辅助用例） |
| UX1 选择测试明细 | 见 §10 |

**UX.1 完成。停止；等待审查与真机验收。禁止提前 UX.2 / C.2。**
