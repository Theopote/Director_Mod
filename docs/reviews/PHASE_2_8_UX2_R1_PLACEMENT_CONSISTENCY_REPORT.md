# Phase 2.8-UX.2-R1 — Actor Placement & Group Command Consistency

**性质：** STRICT CORRECTIVE PATCH  
**基线：** `aff80876c8b53945ed57af37f35a7455d8f5aceb`  
**合入提交：** `f1838b68416014ae13f7e45127682c7da683dadf`（代码合入；本报告文件曾未随提交推送，于 UX.3 PRE-05 补齐）  
**真机验收：** 暂缓（本报告仅代码验收交付，不宣称已通过 Minecraft 创作流程验收）

---

## 1. 基线及修改范围

| 项 | 值 |
|---|---|
| Baseline | `aff8087`（UX.2 主体） |
| 目标 | 修复 UX2-F01–F05；组出场统一时间 + 原子历史；反馈对象直传 |
| 禁止 | UX.3/4、C.2、Format v3、冻结模块扩大 |
| 命令 | `.\gradlew.bat test build --rerun-tasks` |

生产修改文件：

- `ActorPlacementEditing.java` — 反馈直传；`commonFreeSpawnStart`；拒绝清除 success
- `ActorGroupTimelineCommandService.java` — PREPARE→VALIDATE→COMMIT→FEEDBACK；`placeGroupAppearances` / `relocateGroup`
- `ActorGroupEditCommand.java` — 返回 `TimelineCommand.Result`
- `ActorProjectEditing.java` — `createIdentity` APPLIED + registry 校验
- `ActorDeletionService.java` — 所有权侧效清理；删除前不预取消
- `ActorSelectionHub.java` — `dropSelectedActorIf` 精准清理

测试：

- 新增 `Phase28UX2R1PlacementConsistencyTest`（T01–T24）
- 迁移 `ActorGroupTransactionsTest` / `ActorGroupTimelineCommandServiceTest` / UX.2 组入口至 `placeGroupAppearances` / `relocateGroup`

---

## 2. F01–F05 真实根因

| ID | 根因 | 修复 |
|---|---|---|
| **F01** | `applyAppearanceFeedback` 用最大 `startTime` 猜「最新 Spawn」，把时间线最靠后的旧片段当成新增 | 反馈方法接收本次命令创建的 `EntitySpawnClip` + wrapper；禁止时间排序猜测 |
| **F02** | 组出场循环调用单演员 `place()`，其 `setCurrentTime(start)` 污染后续成员请求时间 | 组路径不再调用带 seek/select 的 `place`；`commonFreeSpawnStart` 统一开始时间后再提交 |
| **F03** | 每成员一条独立 place 历史 → 十次 Undo | 改为一次 `ActorGroupEditCommand`；中途失败回滚已应用变更 |
| **F04** | `createIdentity` 未检查命令结果即返回 actor | 对齐 `cloneActor`：必须 `APPLIED` 且 registry 为同一实例，否则清理并抛错 |
| **F05** | 删除路径全局 `cancelTransientWork` / 无条件清选择 | 所有权判断后只清本演员草稿；`dropSelectedActorIf` 不清无关时间线/方块选区；Undo 检查竞争上下文 |

F06（五按钮布局）、F07（成功提示 i18n/生命周期）→ **UX.3**。

---

## 3. 新增片段反馈对象传递链

```
place / create / addSpawnAppearance
  → AttachResult | 本地 spawn+wrapper
  → (仅 Result.APPLIED)
  → applyAppearanceFeedback(model, owner, actorId, spawn, wrapper, requestedPlayhead)
       → setCurrentTime(spawn.start)
       → selectItem(wrapper)
       → reportSuccess（自动追加 iff |actual−requested| > ε）
```

拒绝路径：`editable` / 命令未 APPLIED → `clearSuccess`；不 seek、不选旧片段。

组反馈：整组 COMMIT 成功后一次 `setCurrentTime(commonStart)` + 选中首成员 wrapper + `reportSuccess`。

---

## 4. 组操作时间分配规则

1. **PREPARE：** 固定 `requestedPlayhead`；`previewAddAppearance` 确定 eligible/skipped；编队位置；收集各成员 `ActorTrack`（无轨 payload 为 null，不挡时间）。
2. **VALIDATE：** `commonFreeSpawnStart(payloads, playhead, duration)` — 对所有 payload 迭代取 `max(nextFreeSpawnStart)`，直至稳定；静音 Spawn 仍占时（复用 `spawnRangeOverlaps`）。
3. **COMMIT：** 所有参与成员在 **同一** `commonStart` 建 Spawn；一条 `ActorGroupEditCommand`；循环内不改播放头、不触发 UI 选择。
4. **FEEDBACK：** 仅 APPLIED 后一次；文案含实际时间、参与数、跳过数、统一追加提示。

默认组添加出场 = 共同开始时间；不允许各成员单独找空闲区间而错开。

`relocateGroup`：只改播放头下已有 Spawn；**永不新建** Spawn。

---

## 5. 组命令提交及失败回滚边界

| 情形 | 行为 |
|---|---|
| A. 执行前不合格成员 | `previewAddAppearance` → skipped；不进入 changes；反馈「跳过 N 名」 |
| B. 执行中意外失败 | `ActorGroupEditCommand.doExecute` 对已 `after()` 的成员逆序 `before()`；抛出；`placeGroupAppearances` 见非 APPLIED 则 **不** FEEDBACK，返回 0 |
| 空 changes | 不入历史 |

禁止将「逐个独立历史命令」称为组事务。旧包级 `placeGroup` 标 `@Deprecated`，委托 `placeGroupAppearances`。

---

## 6. 组 Undo/Redo 证据

| 测试 | 断言 |
|---|---|
| T10 | 组出场后 `history.getUndoCount()` 仅增 1 |
| T11 | 一次 Undo 去掉两成员新增 Spawn |
| T12 | 一次 Redo 恢复 Spawn；新轨演员 UUID 稳定 |
| T14 | 中途抛错 → 局部写入完整回滚（`ActorGroupEditCommand`） |
| `ActorGroupTransactionsTest` | 生产入口 `placeGroupAppearances` / `relocateGroup` |

分类：**BEHAVIOR_VERIFIED**（头测真实命令栈）。

---

## 7. 创建身份命令结果

`ActorProjectEditing.createIdentity`：

1. 预检：已存在 → 抛错，不入命令。
2. `TimelineCommandBridge.execute` → 必须 `APPLIED`。
3. `registry.getActor(id) == actor`（同一实例）。
4. 失败：移除可能残留身份并抛 `IllegalStateException`。
5. 不隐式建轨；Undo 删身份；Redo 同 UUID。

T17 / T18：**BEHAVIOR_VERIFIED**。

---

## 8. 删除副作用所有权矩阵

| 检查项 | 结论 | 证据 |
|---|---|---|
| 1. `cancelTransientWork` 清其他演员草稿 | **已避免** — 删除侧效不再调用全局 lifecycle；仅本演员 bone 数值草稿 / dope / 关键帧时间面板 | 代码路径 |
| 2. 所有权覆盖真实草稿所有者 | boneSel / boneGizmo / lookAt / transformGizmo 按 actorId | 代码 |
| 3. 命令拒绝是否提前取消合法编辑 | **否** — 侧效清理在 delete 回调且 `deleted==true` | 代码 |
| 4. Redo 重读所有权 | 回调再读 live Hub/gizmo；T20 删 A redo 时 B 的 bone 仍在 | T20 BEHAVIOR |
| 5. 删 A 清 B 时间线片段选择 | `dropSelectedActorIf` 仅当选中项属于 A 的轨/片段时 `model.clearSelection` | T21 BEHAVIOR |
| 6. 删 A 清无关方块选区 | **否** — Hub 明确不调 core block clear | T22 PARTIAL_CONTRACT（头测无 MC 方块，契约断言 Hub 保留 B） |
| 7. 删 A 清相机/灯光/容器属性 | Undo 恢复走 `hasCompetingNonActorEditContext`；删除选中 A 时只 `dropActorInspectionIfMatches` | T23 + 代码 |
| 8. Undo 抢占其他合法属性 | 竞争 CLIP/TRACK/KEYFRAME/LIGHT/组/非演员工具 → 不恢复 | T23 BEHAVIOR |
| 9. 删后残留 gizmo/骨骼/LookAt | 所有权匹配则 clear/deactivate/cancelCreation | 代码；跨演员保留 T19 |

未扩大为第二套选择管理器。

---

## 9. 真实生产入口测试证据

| 场景 | 入口 | 分类 |
|---|---|---|
| T01–T05 单人反馈/拒绝 | `ActorPlacementEditing.place` / `create` | BEHAVIOR_VERIFIED |
| T06–T15 组时间/原子/跳过/无轨 | `placeGroupAppearances` | BEHAVIOR_VERIFIED |
| T16 组调整位置 | `relocateGroup` | BEHAVIOR_VERIFIED |
| T17–T18 身份 | `createIdentity` | BEHAVIOR_VERIFIED |
| T19–T23 删除侧效 | `ActorDeletionService.delete` | BEHAVIOR_VERIFIED / T22 PARTIAL_CONTRACT |
| T24 回归 | place + createIdentity | BEHAVIOR_VERIFIED |

**未使用**旧混合 `placeGroup` 作为通过证明。

---

## 10. 旧测试迁移情况

| 原入口 | 现入口 |
|---|---|
| `placeGroup(...)` hybrid | `placeGroupAppearances` / `relocateGroup` |
| UX.2 组「放置」断言 | `placeGroupAppearances` |
| `ActorGroupTimelineCommandServiceTest` 重写位置 | `relocateGroup` |

`placeGroup` 保留为 `@Deprecated` 委托，避免外部残留调用断裂；正式产品与新测试一律走 appearances / relocate。

---

## 11. 功能保护矩阵

| 能力 | 状态 |
|---|---|
| 单人添加出场 + 自动追加反馈 | 保留并修正目标片段 |
| 单人调整位置（relocate） | 保留 |
| 创建 / 克隆 / 纯身份 | 保留；身份结果校验加强 |
| 组添加出场 | 保留；统一时间 + 单条历史 |
| 组调整位置 | 保留；不新建 Spawn |
| 删除 + Undo/Redo | 保留；侧效所有权收紧 |
| 静音占时冲突 | 保留 |

---

## 12. 构建结果

```
.\gradlew.bat test build --rerun-tasks
BUILD SUCCESSFUL in 2m 17s
tests = 3298
failures = 0
skipped = 3
```

专项：`Phase28UX2R1PlacementConsistencyTest` 24/24 通过。

---

## 13. 修改文件清单

**生产**

1. `src/main/java/com/director/ui/actor/placement/ActorPlacementEditing.java`
2. `src/main/java/com/director/ui/actor/group/ActorGroupTimelineCommandService.java`
3. `src/main/java/com/director/ui/actor/group/ActorGroupEditCommand.java`
4. `src/main/java/com/director/ui/actor/ActorProjectEditing.java`
5. `src/main/java/com/director/ui/actor/ActorDeletionService.java`
6. `src/main/java/com/director/ui/actor/selection/ActorSelectionHub.java`

**测试**

7. `src/test/java/com/director/ui/actor/selection/Phase28UX2R1PlacementConsistencyTest.java`（新增）
8. `src/test/java/com/director/ui/actor/group/ActorGroupTransactionsTest.java`
9. `src/test/java/com/director/ui/actor/group/ActorGroupTimelineCommandServiceTest.java`
10. `src/test/java/com/director/ui/actor/selection/Phase28UX2ActorManagementInteractionTest.java`

**文档**

11. `docs/reviews/PHASE_2_8_UX2_R1_PLACEMENT_CONSISTENCY_REPORT.md`（本文件）

---

## 14. 冻结模块保护

未修改：Actor Runtime 所有权、世界交接 Journal、Chunk persistence barrier、BlockEntity NBT、工程 COMMITTED 边界、Archive Format v2、Timeline Schema v2、Sodium/Iris、容器建造拆除、相机/音频核心、动画混合 / IK / LookAt / 路径采样数学、导出资源快照。未启动 C.2 / Format v3。未进入 UX.3 实现。

---

## 15. UX.3 延后事项

- 同一行五个操作按钮的布局整理
- 世界放置与摄像机放置入口合并
- 成功提示国际化
- 成功提示过期与工程切换清理
- 演员属性视觉分组
- 时间线片段与属性面板联动

---

## 16. 合并真机验收清单（暂缓执行）

1. 时间线已有未来 Spawn 时，在中间添加出场 → 选中新片段、播放头不跳到未来旧片段。  
2. 组内多名演员、部分时间冲突 → 共同开始时间；一次 Undo 撤销全部。  
3. 组调整位置不新增出场。  
4. 删除演员 A 时，演员 B 的 Pose/骨骼草稿与无关片段/方块选择保持。  
5. 创建身份失败时 UI 不得显示虚假成功（接入 UI 后）。  

**停止点：** 等待代码审查。真机创作流程验收继续暂缓。
