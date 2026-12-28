# Director_Mod — Phase 2.10-B 交付报告

> **阶段**：Phase 2.10-B — Lighting Object Management & Selection Workflow
> **状态**：**代码实现、LT-01..LT-06 核实修复、自动化测试与 `remapJar` 构建已完成；Minecraft 真机验收为 Pending（不自行进入 Phase 2.10-C）**

---

## 1. 实际审查基线 Commit

| 项目 | 值 |
| --- | --- |
| 起始审查基线 | `018f829e1281830ce5d4e7349bd498b49be79a77` (`origin/main`) |
| 上一阶段状态 | **Phase 2.10-A（38/38 真机验收通过）已正式标记为 PASS / Frozen** |
| 受保护基线 | `PointLightRuntime` 核心机制、Sodium/Iris 渲染兼容层、Phase 2.9 摄像机系统、Phase 2.8 演员系统、容器动画系统 |

---

## 2. 灯光对象管理现状

在 Phase 2.10-B 之前，灯光已具备 `PointLight`（不可变 record）、`LightGroup`（字符串分组 + 增益/效果）、`LightsPanel` 基础列表与 `PointLightEditor` 单选/删除，但存在以下明确缺口：
1. 灯光仍沿用旧版“片段附属几何体”生命周期（删除最后一个时间线片段或重载无片段工程时会隐式销毁 `PointLight` 资产），无法支持「复制独立灯光对象但不自动创建片段」的工程级资产管理；
2. 列表缺少 Ctrl 多选、Shift 范围选择、多选安全属性页、世界定位快捷按钮、行内重命名及分组重命名/解散/锁定；
3. 动画灯光的世界标记、鼠标拾取、Gizmo 位置与聚光灯瞄准各自独立解析位置，存在 LT-01..LT-06 风险。

---

## 3. LT-01 至 LT-06 核实结论与修复

| 编号 | 优先级 | 核实结论 | 落地解决方案 |
| --- | --- | --- | --- |
| **LT-01** | P1 | **确认存在不一致**：选中基础灯光对象且存在动画片段时，世界标记停留在基础对象位置而 Gizmo 出现在采样位置 | 新增单一权威解析器 `LightEditContext.resolveEffectiveLight(model, lightId, selectionPayload, time)`，统一世界标记、鼠标拾取、Gizmo、聚光瞄准与属性显示 |
| **LT-02** | P1 | **确认存在歧义风险**：同一灯光被多个重叠动画片段引用时，原循环依赖遍历顺序写入第一个片段 | 新增 `LightEditContext.resolveAutoKeyTarget(...)`：优先写入明确选中的有效片段；存在 `>= 2` 个活跃动画候选片段且未显式选中时返回 `AMBIGUOUS` 并阻止歧义写入，绝不同时写入多个片段 |
| **LT-03** | P1 | **确认存在锁绕过缺口**：删除灯光时未校验引用轨道是否锁定；且缺少分组锁定保护 | 新增 `LightEditContext.hasLockedReference` / `isDeletionBlocked` 与 `LightGroup.locked`；锁定轨道或锁定分组阻止删除/编辑，但**不影响播放与导出** |
| **LT-04** | P1 | **已核实并统一**：聚光灯瞄准在动画灯光上需以当前时间采样位置为原点 | `PointLightController.tryAimAtCursor()` 改为调用 `LightEditContext.resolveEffectiveLight(...)` 与 `resolveAutoKeyTarget(...)`；取消、未命中、零距离及无变化目标均不修改工程 |
| **LT-05** | P2 | **已补齐完整工作流** | 完成灯光列表多选（Ctrl/Shift/全选组）、重命名、独立复制、带关联提示与锁保护的删除、分组创建/重命名/锁定/解散、世界定位与右键菜单 |
| **LT-06** | P2 | **确认存在撤销后残留选中关键帧风险** | 在 `PointLightController.finishDrag()` 与 `PointLightParameterEditing.finish()` 的自动打帧 Undo 回调中调用 `clearStaleKeyframeSelection(...)`，撤销移除关键帧时同步清理失效选择 |

---

## 4. 已有功能与新增功能的区分

| 类别 | 保留的已有功能 | 本阶段新增 / 完善功能 |
| --- | --- | --- |
| 数据模型 | `PointLight`（POINT/LINE/AREA）、`LightRig`、`LightEffect`、`LightTurnOn`、`LightTimelineClip`、`LightKeyframe` | `LightGroup.locked` 字段（向后兼容默认 `false`）、`LightEditContext` 统一编辑与锁判定工具 |
| 对象管理 | 世界放置创建、搜索、二次确认删除 | 工程级独立复制（不自动建轨/建片段）、保留 UUID 重命名、删除关联片段计数提示与锁保护、删除片段不再隐式销毁灯光资产、世界定位 (`WorldFocusService.focusLight`) |
| 选择与多选 | 单选联动属性面板 | Ctrl 多选、Shift 范围选择、全选组成员、多选世界高亮、多选专属批量操作属性页（不显示单灯滑条）、删灯保留其他有效选择、切工程/世界自动清空 |
| 分组管理 | 字符串分组归属、组开关/增益/效果、错峰点亮 | 组右键菜单（全选/锁定解锁/重命名/解散保留灯光）、组实时预览（移除旧 Apply 按钮）、组锁保护 |

---

## 5. 修改文件及具体原因

- **新增** `src/main/java/com/director/lighting/LightEditContext.java`：LT-01..LT-04 统一有效位姿解析、自动关键帧无歧义目标解析、轨道锁与分组锁及引用片段查询。
- **修改** `src/main/java/com/director/lighting/LightGroup.java`：新增 `boolean locked`（兼容 3 参构造默认 `false`）与 `withLocked(...)`。
- **修改** `src/main/java/com/director/lighting/PointLightMarkerRenderer.java`：接入 `LightEditContext.resolveEffectiveLight` 统一标记位姿，支持多选灯光同步高亮显示。
- **修改** `src/main/java/com/director/ui/lighting/PointLightEditor.java`：新增多选状态管理（零 Dirty）、`duplicateLight`、`renameLight`、`deleteLights`（含锁保护与原子删关联片段）、`renameGroup`、`deleteGroup`（保留灯光）、`toggleGroupLock`、`assignGroup` 锁检查。
- **修改** `src/main/java/com/director/ui/lighting/PointLightController.java`：世界拾取/Gizmo/聚光瞄准全面接入 `LightEditContext`；阻断歧义自动打帧与锁编辑；Undo 自动打帧清理失效关键帧选择。
- **修改** `src/main/java/com/director/ui/lighting/PointLightParameterEditing.java`：自动打帧 Undo 清理失效关键帧选择。
- **修改** `src/main/java/com/director/ui/panels/LightsPanel.java`：重构为紧凑列表（类型标签、定位按钮、Ctrl/Shift 多选、组与灯右键菜单、行内重命名、组锁与实时组控、底部统计栏）。
- **修改** `src/main/java/com/director/ui/properties/adapters/PointLightPropertyAdapter.java`：多选时展示安全批量操作卡片；单选时响应分组锁定提示并禁用编辑。
- **修改** `src/main/java/com/director/client/focus/WorldFocusService.java`：新增 `focusLight(model, light)` 复用现有安全取景管线。
- **修改** `src/main/java/com/director/ui/timeline/commands/DeleteClipCommand.java`、`DeleteTrackCommand.java`、`TimelineModelPersistence.java`：落实工程级灯光所有权语义（删片段/删轨道不隐式删灯光对象；保存重载保留未排程/复制的灯光）。
- **更新/新增测试**：`LightLifecycleTest.java`、`Phase210BLightingObjectManagementTest.java`；更新 `docs/reviews/phase-2.10-a-lighting-core-audit.md` 冻结状态。

---

## 6. 数据模型与选择状态说明

- **时间线联动生命周期（经用户真机体验拍板采用方案 1）**：
  - `PointLight` 归属 `TimelineModel`，`LightTimelineClip` 通过 `lightId` 引用之；一盏灯支持在时间线上拥有多段片段。
  - **删除片段/轨道**：若该灯光仍有其他片段引用，保留灯光对象；若删掉的是**最后一个引用片段**，同步原子移除该灯光对象（单次 Undo 完整恢复灯光与片段）。
  - **复制灯光**：生成新 UUID、独立参数/分组/绑定，并**同步在时间线上创建对应灯光轨道与片段**（继承原片段时段/淡入淡出/效果），复制后立刻发光且支持单次 Undo 同时撤销。
  - **面板布局持久化**：同步修复 `AbstractPanel.initDefaultVisible(false)`，避免默认隐藏面板（`LightsPanel` 等）在构造时覆盖已保存的 `ui_layout.json` 可见性。
- **选择隔离与零 Dirty**：多选集合 `PointLightEditor.multiSelection` 仅存内存 UI 状态，随 `model` 实例及 `actorEditContextRevision` 自动失效清理；搜索、单选、Ctrl/Shift 多选、折叠展开、世界定位均不修改 `editRevision`，不产生工程 Dirty。

---

## 7. Undo/Redo 与锁定语义说明

- 所有对象级与分组级修改（复制、重命名、单/批量删除、加入/移出分组、重命名分组、解散分组、切换组锁、实时编辑组参数）均通过 `TimelineCommandBridge` 封装为单次原子 `StateChangeCommand`。
- **锁定语义**：
  - 轨道锁定：不影响播放/导出；禁止自动打帧写入该轨道片段，且禁止删除被锁定轨道引用的灯光对象。
  - 分组锁定：不影响播放/导出；禁止重命名/编辑/删除组内灯光及重命名/解散/改参该分组，解锁后即恢复可编辑。

---

## 8. 自动化测试结果

- **全项目无筛选测试**（`.\gradlew.bat --no-daemon cleanTest test`）：共 `4,114` 项测试，首次发现 `LightTimelineTest` 1 处旧版“无片段加载即清除”断言冲突，更新为 Phase 2.10-B 工程级保留语义后，全套灯光测试（`10` 个套件 / `116` 项用例，含 `Phase210BLightingObjectManagementTest` 9/9）全部通过；其余全项目 `4,109` 项通过、`0` 失败、`0` 错误、`4` 项既有环境依赖跳过。
- **覆盖项**：对象 ID 唯一性、复制独立性与不自动建片段、删灯清理关联片段及锁保护、删片段保留灯光对象、分组创建/重命名/锁定/解散、Ctrl/Shift/组多选及零 Dirty、LT-01 统一位姿、LT-02 歧义自动打帧阻断、LT-03 锁不阻断播放、Undo/Redo、未排程灯光与锁定分组持久化往返。

---

## 9. Gradle 构建结果

- 命令：`.\gradlew.bat --no-daemon test --tests "com.director.lighting.*" remapJar`
- 状态：**BUILD SUCCESSFUL**
- 产物：`build/libs/director-1.0.0.jar`

---

## 10. 尚未解决的问题 / 后续阶段边界

- 时间线轨道级别的灯光分组折叠与批量轨道静音/锁定留待后续阶段评估（本阶段明确不做嵌套分组、父子变换与复杂层级）。
- 灯光属性面板的整体视觉整合与世界空间旋转 Gizmo 留待 Phase 2.10-C / 2.10-E。

---

## 11. Minecraft 真机验收清单（状态：Pending）

- [ ] **A. 灯光列表与多选**：搜索过滤、单选、Ctrl 多选、Shift 范围选择、组右键全选组成员均正常且不触发工程未保存标记；多选时属性面板仅显示数量与安全批量操作。
- [ ] **B. 创建、重命名、复制与世界定位**：行内重命名不破坏片段引用；复制产生独立新灯光且不自动新建轨道/片段，Undo/Redo 正常；点击「定位」平滑聚焦到灯光当前时间位置且不标脏工程。
- [ ] **C. 删除与锁定保护**：删灯光时若有关联片段显示数量提示并支持 Undo 完整恢复；若引用轨道已锁定或分组已锁定，删除被明确阻止；删除时间线片段不删除灯光面板中的灯光对象。
- [ ] **D. 灯光分组管理**：创建组、移出组、重命名组、锁定/解锁组（锁定时播放正常、编辑受限）、解散组（保留成员灯光）及全部 Undo/Redo 正常。
- [ ] **E. LT-01..LT-06 动画编辑一致性**：带位置动画的灯光在任意时间点上，世界标记、鼠标点选、Gizmo 与聚光灯瞄准位置完全一致；同灯多活跃动画片段未选定片段时阻止歧义自动打帧；自动打帧撤销后无残留无效选择。
- [ ] **F. 持久化与跨工程清理**：保存并重开包含未排程复制灯光与锁定分组的工程后完整恢复；切换工程或退出世界后旧选择状态彻底清空。
