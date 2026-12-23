# Phase 2.8-UX.2 — Actor Management & Scene Interaction

**性质：** PRODUCT WORKFLOW IMPROVEMENT  
**基线：** `50b514420971159c0d4d9e5e9376605ff0029521`  
**真机验收：** 暂缓（本报告仅代码审查交付，不宣称已通过 Minecraft 创作流程验收）

---

## 1. 基线与修改范围

| 项 | 值 |
|---|---|
| Baseline | `50b5144`（UX.1-R1） |
| 目标 | 创建≠放置≠调整位置；放置闭环反馈；组语义分离；F01–F03 |
| 禁止 | Dockspace 重构、UX.3/4、C.2、冻结模块 |

---

## 2. 原有操作入口矩阵（摘要）

| 语义 | API | 原 UI | 本轮 |
|---|---|---|---|
| Create Actor | `create` / `createIdentity` | 增加演员→世界右键 | KEEP + 新增 identity-only API |
| Create and Place | `create` | 同上 | KEEP |
| Add Appearance | `place` | 「放置」 | REPAIR 文案→添加出场；成功反馈 |
| Relocate | `relocate` | 无主按钮 | ADD 摄像机调整位置入口 |
| Clone | `cloneActor` | 克隆 | KEEP（仍不建轨） |
| Group add | `placeGroupAtCamera`→`placeGroupAppearances` | 组放置到相机 | REPAIR→添加出场 |
| Group relocate | `relocateGroupAtCamera` | 无 | ADD |
| Delete | `ActorDeletionService` | 删除 | REPAIR F01–F03 |

---

## 3. 确认的功能及交互缺陷

| ID | 结论 |
|---|---|
| UX-P01 自动追加无反馈 | **已修**（seek + 选中 + success 文案） |
| UX-P03 静音绕过重叠 | **已修**（muted 仍占时） |
| UX-P05 组与单人语义不一致 | **已修**（UI 分添加出场 / 调整位置） |
| UX1-R1-F01 删 A 取消 B 草稿 | **已修** |
| UX1-R1-F02 选 A 放 B 删 A 取消 PLACE | **已修** |
| UX1-R1-F03 Undo 抢占非演员上下文 | **已修** |

---

## 4. 演员操作语义

1. **Create Actor / createIdentity** — 仅身份（可 Undo）。  
2. **Create and Place** — `ActorPlacementEditing.create`（身份+轨+首 Spawn）。  
3. **Add Appearance** — `place`：始终新建 Spawn；冲突则 `nextFreeSpawnStart` 追加并反馈。  
4. **Relocate** — `relocate`：只改当前可编辑片段 TRS。  
5. **Clone** — 新 UUID，不复制轨道。  
6. **Edit** — 外观/骨架属性。

禁止不同入口对同一操作采用不同业务规则：世界右键 PLACE、摄像机添加出场均走 `place`。

---

## 5. 放置生命周期

`IDLE → beginPlace (PLACE_PREVIEW) → 右键 CONFIRM (place) / ESC CANCEL → IDLE`

- 确认只提交一次命令；失败 `reportFailure`；成功 `reportSuccess` + seek + 选中新片段。  
- ESC：`ToolCommandsImpl.clearSelection` → `cancelPlace`，无 Spawn。  
- 默认直立：`upright()` yaw-only（f91d0f9）。  
- 左右键分工未改。

---

## 6. 重复出场及冲突规则

- 半开区间；相邻 `[a,b]+[b,c]` 允许。  
- 播放头占用 → 自动追加（Scheme A）+ 文案标明「已自动追加」。  
- **静音 Spawn 仍占用时间**，不可作绕过手段。  
- 不重写整个时间分配系统。

---

## 7. 演员组行为

| UI | 方法 | 语义 |
|---|---|---|
| 组：添加出场 | `placeGroupAtCamera` → `placeGroupAppearances` | 每成员 `place()`；部分失败跳过 |
| 组：调整位置 | `relocateGroupAtCamera` → `relocateGroup` | 仅改写播放头下已有 Spawn |
| 包内 `placeGroup` | 旧混合（改写或新建） | 保留供既有测试/兼容 |

删除组：`ActorProjectEditing.deleteGroup` — **不**删除成员演员。

---

## 8. 场景工具切换矩阵（摘要）

| 从 \ 到 | Select | Pose | Path | PLACE |
|---|---|---|---|---|
| Select | — | 激活 Pose；清 inspection（工具） | Path 工具 | beginPlace 不改 currentActorId |
| PLACE | ESC cancelPlace | 切换工具应退出 PLACE（既有） | 同左 | — |
| Pose | 退工具 | — | — | 独立 pending |

禁止第二套全局选择管理器；Hover 不写 PCS。

---

## 9. F01–F03 修复结果

| ID | 修复 |
|---|---|
| F01 | `cancelEditingSideEffectsOwnedBy(id)`：仅取消属于被删演员的 bone/lookAt/transform 草稿 |
| F02 | `dropSelectedActorIf` + 先 `cancelPlace` 仅当 pending==被删；选 A 放 B 删 A 保留 B PLACE |
| F03 | `hasCompetingNonActorEditContext`：CLIP/TRACK/KEYFRAME/LIGHT/组/非演员工具时 Undo 不抢选 |

---

## 10. UI 精简清单

| 入口 | 处置 |
|---|---|
| 列表「放置」 | REPAIR→「添加出场」 |
| 摄像机放置 | REPAIR 文案 + KEEP `place` |
| 摄像机调整位置 | ADD → `relocate` |
| 世界添加出场按钮 | KEEP/显式 |
| 组放置单按钮 | MERGE→添加出场 + 调整位置 |
| 克隆/删除/编辑 | KEEP |
| 成功/失败反馈 | REPAIR InlineNotice + success 文案 |

未大规模重排 Dockspace。

---

## 11. 功能保护矩阵（节选）

| 能力 | 保留 | 合并 | 交互变化 | Undo | 自动化 |
|---|---|---|---|---|---|
| 创建并放置 | 是 | 否 | 成功反馈 | 是 | T02 |
| 添加出场 | 是 | 文案 | seek/选中/提示 | 是 | T03/T05 |
| 调整位置 | 是 | 新入口 | 可见 | 是 | T04 |
| 克隆无轨 | 是 | 否 | 否 | 是 | T13 |
| 组出场 | 是 | 语义对齐 place | 是 | 是* | T15 |
| 直立 yaw | 是 | 否 | 否 | — | T11 |
| 删除/Undo | 是 | F01–F03 | 是 | 是 | T14/T18–T22 |

\*组添加出场对每成员各一条 `place` 历史命令。

---

## 12. 自动化测试证据

`Phase28UX2ActorManagementInteractionTest` T01–T26；监听器 `@AfterEach` 注销。  
R1-T14 改为依赖 Hub→SM→wireUiSelection 清 inspection（无手动 `pcs.clear`）。

| 证据类 | 用例 |
|---|---|
| BEHAVIOR_VERIFIED | T01–T11, T13–T15, T17–T26 |
| PARTIAL_CONTRACT | T12（直立契约；预览实体 MANUAL）, T16（controlled skip） |
| MANUAL_REQUIRED | ImGui 列表点击、世界右键、轮廓、Gizmo 拖拽视觉、完整创建流程 UI |

---

## 13. 构建结果

```
.\gradlew.bat test build --rerun-tasks
```

| 项 | 结果 |
|---|---|
| 命令 | `.\gradlew.bat test build --rerun-tasks` |
| 结果 | **BUILD SUCCESSFUL**（约 3m 48s） |
| 全量测试 | **3274** 通过 / **0** 失败 / **0** 错误 / **3** 跳过 |
| Phase28UX2ActorManagementInteractionTest | **26/26** PASS |

---

## 14. 修改文件清单

**生产：**  
`ActorDeletionService`, `ActorSelectionHub`, `ActorPlacementEditing`, `ActorProjectEditing`, `ActorGroupTimelineCommandService`, `ActorProjectPropertyAdapter`, `ActorLookAtGizmoController`, `DirectorLang`, `zh_cn.json`, `en_us.json`

**测试：**  
`Phase28UX2ActorManagementInteractionTest`（新）, `Phase28UX1R1SelectionConsistencyTest`（T14）

**文档：** 本报告

---

## 15. 冻结模块保护

未改 Runtime 所有权、世界交接、Journal、Chunk/BE、事务、Archive/Schema v2、Sodium/Iris、容器、相机音频核心、混合/IK/路径数学、导出快照。未启动 C.2 / UX.3 / UX.4。

---

## 16. 未解决问题

- 创建演员 UI 仍默认「创建并放置」；纯 identity 入口为 API（可后续 ADVANCED）。  
- 组添加出场产生多条 Undo（每成员一次 `place`）；批量单命令可后续优化。  
- 包内 `placeGroup` 混合语义仍保留（测试兼容）。  
- 真机：放置预览一致性、轮廓、完整视频导出回归。

---

## 17. 合并真机验收清单（UX.1 + R1 + UX.2）

- [ ] 列表选 A → 场景选 B → 属性为 B  
- [ ] 添加出场：右键确认；冲突时播放头跳到新片段并有成功提示  
- [ ] 调整位置不新建 Spawn  
- [ ] ESC 取消 PLACE 无 Spawn  
- [ ] 选 A、放 B、删 A → B 仍 PLACE  
- [ ] 删 A 不丢 B 的 Pose 草稿 / Gizmo  
- [ ] Undo 删演员不抢相机/灯光/片段属性  
- [ ] 组：添加出场 vs 调整位置语义可辨  
- [ ] 静音片段仍阻挡新出场时间  
- [ ] f91d0f9 九项直立/导出能力无回归  
- [ ] 克隆后可单独添加出场  

**UX.2 代码阶段完成。停止；等待代码审查。不得宣称已通过真实 Minecraft 创作流程验收。禁止提前 UX.3 / C.2。**
