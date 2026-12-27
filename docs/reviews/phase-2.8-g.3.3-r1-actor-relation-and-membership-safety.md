# Phase 2.8-G.3.3-R1 — 演员关系系统补充验收与成员移除安全专项交付报告

## 1. 基线 Commit
- **仓库**：`Theopote/Director_Mod`
- **审查基线**：`75e769c8e32608e5d3131f8da4f7fb558bf1b40c`（G.3.3 性能专项基线 `59c3c4336379c0455be6f28eda5981127417d29c`）
- **本轮工作基线**：`e8f0c74b`（包含用户于 G.3.3 期间确认追加的组级子片段提交）
- **阶段状态**：G.1–G.3.2 `PASS / FROZEN` · G.3.3 `CONDITIONAL PASS` · **G.3.3-R1 本轮交付** · G.3.4 / G.3.5 `PENDING`

## 2. G.3.3 真机性能记录
| 演员数量 | 暂停 FPS | 播放 FPS | 拖动 FPS | 备注 |
|---|---:|---:|---:|---|
| 1 | 60 | 60 | 60 | 稳定 |
| 8 | 60 | 60 | 60 | 稳定 |
| 32 | 59 | 60 | 60 | 稳定 |
| 64 | 59 | 59 | 59 | 稳定（受垂直同步/60 FPS 上限影响） |
| 128 | 未测试 | 未测试 | 未测试 | 可选极限项，不作为冻结门槛 |

- 真机功能验收：22/25 通过；3 项未勾选均位于演员关系系统（多演员跟随同一目标、多层 FOLLOW、多演员注视同一目标），待真机补充确认，**本报告不声称上述三项已通过真机测试**。

## 3. FOLLOW / LOOK_AT 真实运行时调用链
### 3.1 FOLLOW / RELATIVE_POSITION 关系求解链
`ActorRuntimeController.update(windows)`
→ `ActorTrackOwnership.resolveOwnersAt(tracks, time)`（构建当帧 `currentFrameOwners` 与 `currentFrameActiveTracksByActor`）
→ `TrackRuntime.update(time, windows)`
→ `ActorTrackSampleCache.sampleClips(time, pathRevision, true, windows)`（使用 `ActorCacheDependencies` 追踪目标轨道版本）
→ `applyGroundRoute(actorId, sample, time)`
→ `ActorRelationTimeResolver.resolveInto(actorId, sample, time, this::sampleRelationTarget, this::constrainRelationPlacement, diagnostic)`
  - `sampleRelationTarget(tid, t)`：当 `t` 与当帧 `timeBits` 一致时 O(1) 查询 `currentFrameOwners.get(tid)`；历史时间回退至 `ActorTrackOwnership.resolveOwnerTrack(tracks, tid, t)`。
  - `ActorRelationTimeResolver.resolve(...)`：递归解析上游目标（`visiting` 集合防环 + 128 层上限），计算偏移坐标后经 `constrainRelationPlacement()` 贴地约束，回写 `sample.position`、`sample.speed` 并重算自动步伐。
→ `applySample(entity, sample, lastSample, deltaTime)`。

### 3.2 LOOK_AT 注视求解链
`TrackRuntime.update()` → `EntityClipSampler.sampleSnapshot()` 写入 `sample.lookAtEnabled / lookAtMode / lookAtEntityUuid / lookAtWorldPoint`
→ `ActorPosePass.run(activePassRuntimes)` → 逐演员独立执行 `updateGaze()`（通过 `sampleCameraTarget` / `sampleHistoricalActorEye` 读取目标位置）→ `syncVisualsAfterGaze()` 同步道具与自定义模型。

## 4. 帧内缓存语义一致性审查（R1-A）
逐项核对 `currentFrameOwners` / `currentFrameActiveTracksByActor` 与原始线性扫描逻辑：
- **同一时间目标轨道选择**：`resolveOwnersAt` Pass 1 按轨道顺序取首条 `isPresentAt(time)` 的非静音 `ACTOR` 轨，Pass 2 回退至首条非静音 `ACTOR` 轨，与 `resolveOwnerTrack` 逐条逻辑**数学完全等价**（T06/T07 覆盖）。
- **历史时间采样**：`sampleRelationTarget` 通过 `Float.floatToIntBits(time) == currentFrameOwnersTimeBits` 门禁，跨帧历史查询自动回退至 `resolveOwnerTrack`。
- **多轨引用 / 静音 / 禁用轨道**：`unmutedActorId` 过滤静音轨，`activeByActor` 与原 `activeTracksForActor` 过滤条件（`!isMuted() && isEnabled()`）及 `LinkedHashMap` 遍历顺序完全一致，并在 `finally` 中清零，不跨帧残留。
- **目标不可见 / 删除 / 恢复 / 循环关系**：目标不可见或静音时触发诊断并安全回退至自身轨道位置；循环关系触发 `Cycle` 捕获并安全终止（T08/T09/T10 覆盖）。

## 5. 三个最小关系场景的创建步骤（R1-B / R1-C）
1. **场景 B1（多个演员跟随同一目标）**：
   - 在演员面板创建 A、B、C、D 并放入时间线；选中 A 的出场片段 → 演出内容 →「移动路径」绘制路径；分别选中 B、C、D →「演员关系」→ 新建 `FOLLOW` / `RELATIVE_POSITION`，目标均选 A，设置不同距离与角度（或在演员组内直接使用「一键绑定领队关系」）。
2. **场景 B2（多层 FOLLOW：A → B → C → D）**：
   - A 添加路径；B 添加 `FOLLOW` 目标 A；C 添加 `FOLLOW` 目标 B；D 添加 `FOLLOW` 目标 C（或在演员组选择 `FOLLOW_LEADER` 队列编队后一键绑定）。
3. **场景 B3（多个演员注视同一目标）**：
   - A 添加路径；B、C、D 分别选中出场片段 →「注视目标」→ 模式选「实体」，目标选 A（或在演员组「整组演出内容 → 添加整组注视」一次性指定目标演员 A）。

## 6. 演员组成员移除语义（R1-D）
- **明确产品需求确认**：用户已明确要求在演员组属性面板移除成员时，不将该成员释放成一条新的独立演员轨道，而是同步移除其时间线轨道并保留演员库（`ActorRegistry`）中的 `Actor` 对象。
- **双入口职责隔离**：
  - `ActorProjectEditing.removeMemberAndTimelineTracks(...)`（演员组属性面板列表/卡片移出按钮）：移出组 + 移除其独享的时间线轨道 + 保留 `Actor` 对象，悬停提示已明确告知影响范围（`从演员组移出并移除其时间线轨道（演员仍保留在演员面板中）`）。
  - `ActorProjectEditing.setMembership(..., false)`（单个演员属性页的分组复选框）：仅解除分组归属，保留其独立演出轨道（T12 覆盖）。
  - **共享与锁定保护**：若成员同时属于其他演员组，保留轨道不被删除（T13）；若成员轨道已锁定，原子拒绝且不产生 Undo 记录（T14）。

## 7. 已确认问题及修复（R1-E）
1. **P1-02（已确认并修复）— Undo 后轨道顺序错位**：
   - **问题**：`ActorProjectEditing.removeMemberAndTimelineTracks()` 与 `deleteGroupWithMembers()` 在 Undo 时调用 `model.addTrack(track)` 追加至末尾，导致撤销后轨道顺序改变。
   - **修复**：在 [ActorProjectEditing.java](file:///d:/development/DC/director/src/main/java/com/director/ui/actor/ActorProjectEditing.java#L60-L135) 与 `deleteGroupWithMembers` 中记录原始轨道索引 `TrackSlot(index, track)`，Undo 时按原始索引调用 `model.insertTrack(Math.min(slot.index(), model.getAllTracks().size()), slot.track())` 精确还原（T16/T17 验证）。
2. **P1-03（已确认并修复）— 轨道移除后编辑状态清理**：
   - **修复**：`removeMemberAndTimelineTracks()` 执行与 Redo 时统一调用 `ActorEditorOverrides.get().clearTransientPreviews()`，从 `TimelineModel` 选区剪除已移除轨道/片段（保留其他存活选区），并调用 `model.invalidateActorEditContext()` 触发运行时与 Gizmo 刷新（T18 验证）。
3. **P1-01（提示补充）**：
   - 更新中英文语言键 `gui.director.actor.group_members.remove_tip`，明确说明移出成员会同步移除其时间线轨道并保留演员面板中的演员。

## 8. 未确认问题及原因
- 三个关系系统真机验收项（多演员跟随同一目标、多层 FOLLOW、多演员注视同一目标）代码审查与 T01–T10 自动化测试均未发现逻辑缺陷，但仍**未在 Minecraft 真机视觉环境下复核**，标记为 `MANUAL_REQUIRED`。

## 9. 自动化测试实际结果
新增专项测试类：`src/test/java/com/director/actor/runtime/Phase28G33R1ActorRelationAndMembershipSafetyTest.java`（5 个测试方法覆盖 T01–T20，全部 PASS）：
- `t01_multipleActorsFollowSameTargetWithDistinctOffsetsAndSeekDeterminism` — PASS（T01）
- `t02_t03_multiHopFollowChainAndTrackOrderIndependence` — PASS（T02、T03）
- `t04_t05_multipleActorsLookAtSameTargetAndCombineWithProps` — PASS（T04、T05）
- `t06_to_t10_ownershipEquivalenceMutedInvisibleCycleAndDeleteUndo` — PASS（T06–T10）
- `t11_to_t20_memberRemovalSafetyUndoTrackOrderLocksSharingAndPersistence` — PASS（T11–T20）

## 10. 全量构建结果
- 命令：`.\gradlew.bat --no-daemon test build --rerun-tasks`
- 结果：**`BUILD SUCCESSFUL in 2m 42s`**
- JUnit XML 汇总：**`suites=572, total=3918, passed=3914, failures=0, errors=0, skipped=4`**（0 失败，0 错误，4 项既有跳过未变）。

## 11. 真机验收清单（`MANUAL_REQUIRED`）
- [ ] **场景 B1**：4 名演员（A 沿路径移动，B/C/D 以不同偏移跟随 A），验证播放、暂停、正反向拖动与保存重开正常。
- [ ] **场景 B2**：多层 FOLLOW（A → B → C → D），验证无明显滞后、快速跳转位置正确、删除中间目标及 Undo 恢复正常。
- [ ] **场景 B3**：B/C/D 同时注视移动中的 A，验证各自朝向正确且与行走、动作混合、道具附着及视频导出一致。
- [ ] **成员移出与撤销**：在演员组属性面板（列表/卡片视图）移出中间成员，确认时间线不再弹出独立轨道、演员仍留在演员面板，按 Ctrl+Z 后轨道恢复至原顺序且片段完整。
