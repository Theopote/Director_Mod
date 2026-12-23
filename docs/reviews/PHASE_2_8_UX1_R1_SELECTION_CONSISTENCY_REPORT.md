# Phase 2.8-UX.1-R1 — Actor Selection Consistency & Undo/Redo Hardening

**性质：** LIMITED CORRECTIVE IMPLEMENTATION  
**基线：** `5d9d9060660b6273ed0e21c6c5428adc9ec3fc86`  
**完成条件：** 本报告 + 自动化测试 + 全量构建；完成后停止，等待审查与真机验收（禁止自行启动 UX.2）

---

## 1. 基线与提交范围

| 项 | 值 |
|---|---|
| Baseline | `5d9d906`（UX.1 主体） |
| 本轮范围 | 选择一致性、删除命令实时清理、关联高亮去冗余、ESC/PLACE 契约、测试证据修正 |
| 禁止 | UI 重构、UX.2 放置算法、C.2 / Format v3、冻结模块 |

生产修改文件：

- `PropertyContextService.java`
- `ActorDeletionService.java`
- `ActorProjectPropertyAdapter.java`
- `ToolCommandsImpl.java`（契约注释；行为保持 cancelPlace）

测试 / 文档：

- `Phase28UX1R1SelectionConsistencyTest.java`（新增）
- `Phase28UX1SelectionContextTest.java`（证据分级修正）
- 本报告

---

## 2. R01–R04 根因与真实调用链

### UX1-R01（P1）演员身份与属性目标

**调用链：**

1. `ActorSelectionHub.selectActor` / `SelectionManager.selectActor`
2. `PropertyContextService.wireUiSelection` → `SelectionType.ACTOR`
3. 原 `onActorIdentitySelectionChanged()` 仅 `cleared=false`，**不核对** `actorInspection` 是否属于新选中演员
4. `getActorInspection()` 只验证 Registry 实例仍存在，旧演员仍合法时继续展示

**风险：** 列表选 A 后场景/SM 选 B，属性仍可能显示 A。

**修复：** `onActorIdentitySelectionChanged(UUID)`：

- 同 UUID：刷新为 Registry 当前实例
- 不同 UUID / null：丢弃旧 Actor inspection（随后可由 `inspectActorObject` 或 SM fallback 指向新身份）
- 正在检查 ActorGroup 时若切到 Actor 身份：清除组 inspection
- **不**恢复无条件清空一切 inspection 的旧实现

### UX1-R02（P2）删除命令过期布尔

**调用链：**

1. `ActorDeletionService.delete` 创建时捕获 `selected/placing/inspecting`
2. `DeleteActorCommand.notifyModelChanged` → `stateChanged.accept(deleted)`
3. Undo/Redo 时仍用创建时布尔值

**风险：** Redo 删 A 时用历史 `selected=true` 清掉当前 B；Undo 时抢占后来选中的 B。

**修复：**

- 删除执行/Redo：`clearUiStateForDeletedActor(id)` **实时**读 Hub/PCS
- 仅清理与被删演员相关的选择 / PLACE / inspection
- 删 A 不取消 B 的 PLACE；不 `clearSelection` 除非当前选中的就是 A
- Undo：仅在当前无其他主动选择、且非他人 PLACE 时，按创建时「是否选中」偏好恢复 A

`DeleteActorCommand` 自身仍只处理时间线 `ownsSelection`（轨道/片段），无全局 Hub 副作用；外层回调已改为实时。

### UX1-R03（P2）关联高亮 vs 主动选择

**调用链：**

1. `ActorSelectionHub.selectActor` → 必要时 `model.selectItem(track, false)`（同轨已选片段则保留）
2. UX.1 的 `ActorProjectPropertyAdapter.focusTrackAssociation` **再次** `model.selectItem(track, false)`

**确认：** Adapter 二次调用冗余，且可能把同轨片段选择降级为仅轨道。

**修复：** 删除 Adapter 侧 `focusTrackAssociation` 调用；轨道关联高亮由 Hub 独占。未新增第二套 Timeline 选择系统。

### UX1-R04 放置模式退出

**调用链：** ESC → `ToolCommandsImpl.clearSelection` → `ActorSelectionHub.cancelPlace()`（若正在 PLACE）→ 方块/工具 clearSelection。

**确认：** 不创建 Spawn；不恢复历史 PLACE；不改 Minecraft 左右键。本轮仅巩固注释契约，行为与 UX.1 一致。

---

## 3. 确认缺陷与未确认风险

| ID | 结论 |
|---|---|
| UX1-R01 | **确认缺陷**，已修 |
| UX1-R02 | **确认缺陷**，已修 |
| UX1-R03 | **确认冗余**，已删除 Adapter 二次 `selectItem` |
| UX1-R04 | 契约成立；无额外算法改动 |

未确认 / 真机：`selectWholeActor` 轮廓、Hover 视觉、完整导出会话恢复、世界/维度切换钩子。

---

## 4. 实际修复方案（摘要）

1. PCS：身份选择与 inspection 一致性仲裁 + `dropActorInspectionIfMatches`
2. Deletion：实时清理 + 非抢占 Undo
3. Adapter：去掉冗余轨道 `selectItem`
4. 测试：R1-T01–T16；UX.1 证据分级

---

## 5. 删除命令 Execute / Undo / Redo 状态矩阵

| 时刻 | 条件 | Hub | PLACE | PCS |
|---|---|---|---|---|
| Execute/Redo 删 A，当前选中 A | live selected | `clearSelection` | 随 clear 取消 | `clear()` |
| Execute/Redo 删 A，当前选中 B | | 保持 B | 若 pending=A 则 `cancelPlace`；pending=B 不动 | 仅当 inspection=A 时 drop |
| Execute/Redo 删 A，PLACE A | | 若未选 A 则只 `cancelPlace` | 退出 | 按 inspection |
| Undo 恢复 A，当前无选择 | 创建时曾选中 A | `selectActor(A)` + inspect | 不恢复 PLACE | inspect A |
| Undo 恢复 A，当前选中 B | | **不抢占** B | 不改 B 的 PLACE | 保持 B |

---

## 6. 属性目标一致性规则

1. 同一演员重复选择 → 保留合法 inspection（刷新 Registry 实例）
2. 主动选择另一演员 → 不得继续展示旧演员属性
3. inspection 与主动编辑目标一致（显式 inspect 或 SM fallback）
4. ActorGroup 独立；切到 Actor 身份时清除组 inspection
5. 骨骼编辑依赖 Pose 工具路径（`onToolActivated` 清 inspection）；不得因错误退化逻辑单独改数学
6. 不依赖「碰巧」工具激活清旧 inspection
7. Registry 替换后旧实例失效
8. 禁止无条件清空一切 actorInspection 的旧实现

---

## 7. 自动化测试逐项（Phase28UX1R1SelectionConsistencyTest）

| ID | 结果 | 说明 |
|---|---|---|
| R1-T01 | PASS | SM 选 B 后不再保留 A inspection |
| R1-T02 | PASS | Hub 选 B |
| R1-T03 | PASS | 重复选 A 保留 |
| R1-T04 | PASS | Group → Actor |
| R1-T05 | PASS | Registry 替换旧实例失效 |
| R1-T06 | PASS | Undo 后选 B，Redo 删 A，B 保持 |
| R1-T07 | PASS | 选 A 后 Redo 清理 A |
| R1-T08 | PASS | 删 A 不取消 B PLACE |
| R1-T09 | PASS | PLACE A 时 Redo 退出 PLACE |
| R1-T10 | PASS | 删未选中 A 保留 B 属性 |
| R1-T11 | PASS | Undo 不抢占 B |
| R1-T12 | PASS | Hub 保持 SM ACTOR |
| R1-T13 | PASS | 无监听器风暴 |
| R1-T14 | PASS | clear 后无旧 inspection |
| R1-T15 | PASS | ToolCommandsImpl ESC/PLACE |
| R1-T16 | PASS | 选择不改 editRevision / Spawn |

---

## 8. UX.1 原测试证据修正

| ID | 证据类 | 说明 |
|---|---|---|
| T01 | PARTIAL_CONTRACT | Hub+inspect，非 ImGui 列表行 |
| T02 | PARTIAL_CONTRACT | `selectWholeActor` MANUAL_REQUIRED |
| T03–T06 | BEHAVIOR_VERIFIED | 真实 SM clip 选择 |
| T07 | PARTIAL_CONTRACT | 能力+身份；Pose/selectBone MANUAL |
| T08 | PARTIAL_CONTRACT | 路径库 `setVisible` 不污染 Hub；ImGui 行点击 MANUAL |
| T09 | BEHAVIOR_VERIFIED | |
| T10 | BEHAVIOR_VERIFIED | 同演员 SM 重选；Hover MANUAL |
| T11 | BEHAVIOR_VERIFIED | |
| T12 | PARTIAL_CONTRACT | BatchDelete + TimelinePanel 同款清理 |
| T13–T14 | BEHAVIOR_VERIFIED | 中途换演员见 R1-T06/T07/T11 |
| T15–T16 | PARTIAL_CONTRACT | 显式 clear/rebind，非完整 New/Open 工程命令 |
| T17–T18 | PARTIAL_CONTRACT | `pcs.clear`；世界/维度切换 MANUAL |
| T19–T20 | BEHAVIOR_VERIFIED | |
| T21 | PARTIAL_CONTRACT | clear 幂等；完整导出 MANUAL |
| T22 | BEHAVIOR_VERIFIED | |
| T23 | BEHAVIOR_VERIFIED | 位置 + editRevision |
| T24 | BEHAVIOR_VERIFIED | place/append；视频导出 MANUAL |

不得将 `clear()` API 测试表述为完整世界切换或导出验收。

---

## 9. 生产文件修改清单

| 文件 | 变更 |
|---|---|
| `PropertyContextService.java` | 身份/inspection 一致性；`dropActorInspectionIfMatches` |
| `ActorDeletionService.java` | 实时清理 / 非抢占 Undo |
| `ActorProjectPropertyAdapter.java` | 移除冗余 `focusTrackAssociation` |
| `ToolCommandsImpl.java` | PLACE 退出契约注释 |

---

## 10. 冻结模块保护

未改：Actor Runtime 所有权、世界交接、Journal、Chunk/BE、工程事务、Archive/Schema v2、Sodium/Iris、容器、相机、音频、混合/IK/注视/路径数学、导出快照、`ActorPlacementEditing` 时间分配。未启动 UX.2 / C.2。

---

## 11. 真机验收清单

- [ ] 列表选 A → 场景选 B → 右侧属性为 B（非 A）
- [ ] 选 A 删除 → Undo → 选 B → Redo 删 A → B 仍选中且可编辑
- [ ] 选 B 并 PLACE → 删 A → B 仍在 PLACE
- [ ] Undo 恢复 A 后若已选 B → 不抢回 A
- [ ] ESC 取消 PLACE，无意外 Spawn
- [ ] 列表选演员后时间线关联高亮，SM 仍为 ACTOR，属性为身份
- [ ] f91d0f9 九项能力无回归

---

## 12. 未解决问题

- UX.2：放置反馈 / 静音占时 / 组放置语义
- Hover 不改编辑目标：代码路径无写 PCS；真机确认
- `selectWholeActor` / Pose 选骨完整路径：MANUAL
- 世界/维度/导出会话完整钩子：MANUAL

---

## 13. 构建结果

```
.\gradlew.bat test build --rerun-tasks
```

| 项 | 结果 |
|---|---|
| 命令 | `.\gradlew.bat test build --rerun-tasks` |
| 结果 | **BUILD SUCCESSFUL**（约 3m 13s） |
| 全量测试 | **3248** 通过 / **0** 失败 / **0** 错误 / **3** 跳过 |
| Phase28UX1R1SelectionConsistencyTest | **16/16** PASS（R1-T01–T16） |
| Phase28UX1SelectionContextTest | **26/26** PASS（证据分级已修正） |

**UX.1-R1 完成。停止；等待审查与真机验收。禁止提前 UX.2 / C.2。**
