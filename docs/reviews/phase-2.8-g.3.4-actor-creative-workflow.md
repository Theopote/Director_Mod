# Director_Mod — Phase 2.8-G.3.4 审查与交付报告

> **阶段**：Phase 2.8-G.3.4 — 演员系统完整创作工作流与组级演出控制验收专项  
> **日期**：2026-12-27  
> **状态**：代码审查、P1 边界修复、T01–T24 自动化验证与全量构建完成（等待真机创作验收后进入 G.3.5）

---

## 1. 实际基线 Commit

- **仓库**：`Theopote/Director_Mod`（`main` 分支）
- **G.3.4 开始前基线 HEAD**：`454c3a8019312a05ea6b0db4982ce20f4b23c339`（`feat(actor-group): true group-level sub-clips with per-channel/time-window member override`）
- **G.3.3-R1 专项基线**：`3557e1377b2f2bf5774bfb106330a686df6f590a`
- **增量提交审查范围**：
  - `640cd9638fcfa09620484156e90b1a1fea3af1da`：演员面板快捷操作、自适应高度、框选与拖入世界放置
  - `a7fea89f73fd5e53d8962886a0ab45c3a49f4e68`：演员面板与演员组面板右侧按钮精确测宽修复
  - `2fea8da24b22e22ea515874fc0efb5c4ad256fd7`：已放置演员组新增成员时自动放置并创建时间线轨道
  - `9b4fc797a52dbe05501ea972758d6fa5ed945012`：时间线多选框选全部片段高亮边框修复
  - `454c3a8019312a05ea6b0db4982ce20f4b23c339`：真正的组级子片段（`ActorGroup.groupClips`）与按通道/按时间窗口成员覆盖

---

## 2. G.3.3-R1 验收记录

- **真机验收结果**：13 / 15 通过，0 失败，2 项未测试
  - 关系系统：5 / 6（多演员跟随同一目标、多层 FOLLOW、多演员同时注视、反向拖动状态、关系与动作/道具组合均通过）
  - 演员组成员移除：5 / 6（移出行为、独立轨道保护、两种视图一致性均通过）
  - 成员列表与卡片：3 / 3 通过
- **遗留未测试 2 项处理**：
  1. **关系系统操作入口清晰易用** → 纳入本阶段第 15 节最终真机创作验收清单（`MANUAL_REQUIRED`）。
  2. **共享成员及锁定轨道保护** → 本阶段已完成代码级与自动化回归验证（T20 通过），并在第 15 节保留真机复核项。

---

## 3. 新增组级片段完整调用链

```
组级片段编辑（ActorGroupSubClipService / ActorGroupPropertyAdapter / ActorGroupTimelineCommandService）
  ↓ 1 份 EntityClip 写入 ActorGroup.groupClips + bumpGroupClipsRevision() + ActorRegistryManager.scheduleSave()
工程数据（ActorRegistryPersistence：actors.json 中的 groupClips 数组，兼容旧工程无该字段）
  ↓ 精确缓存失效
缓存层（ActorGroupClipInheritance.GroupCacheKey(membershipHash, clipsRevision)）
  ├─ ActorRuntimeController.update()：监测 ActorGroup.globalGroupClipsRevision()
  ├─ ActorCacheDependencies.of(track)：包含 groupKey 并扫描所属组 groupClips 引用的动画/路径/道具/目标演员 ID
  ├─ ActorTrackSampleCache.ClipEpoch：独立 groupKey 字段（仅失效本组成员，无关演员 0 失效）
  └─ ActorPropTimelineSampler.Epoch：独立 groupKey 字段（无 XOR 碰撞风险）
  ↓ 运行时继承与成员覆盖
采样与事件收集
  ├─ EntityClipSampler.sampleAt()：合并 ActorGroupClipInheritance.withInheritedClipsAt() + findLastCompletedGroupRoute()
  └─ ActorEventSources.collect()：合并 ActorGroupClipInheritance.collectInheritedActions()
  ↓
最终姿态、位置、注视与道具状态 → 实时预览 & 视频导出（共享同一采样管线）
```

组级片段为独立单一数据源，不会退化为向每个成员轨道复制 N 份相同片段（仅 `LEADER_FOLLOW` 领队带队模式因每名成员跟随目标/角度各异，保留领队路径 + 成员关系链）。

---

## 4. 继承与覆盖规则

- **按通道独立**：`LOOK_AT`（注视）、`ROUTE`（路径）、`ANIMATION / ACTOR_ACTION / ACTOR_POSE`（动作/姿态）、`RELATION`（关系）、`PROP`（按槽位隔离：`MAIN_HAND` / `OFF_HAND` / `HEAD` / `BACK`）、`PLAY_SOUND`（独立音效事件）彼此正交。成员覆盖某一通道不会取消其他通道的组级继承。
- **按时间窗口局部覆盖**：成员在 `[t1, t2]` 添加个人片段时，仅在该区间内由成员片段接管；进入 `t1` 之前与离开 `t2` 之后无缝恢复组级片段。
- **边界与自指保护**：
  - 仅在成员存在有效 `EntitySpawnClip` 时继承组级片段；
  - 组级 `LOOK_AT(ENTITY_UUID)` 与 `RELATION` 自动跳过以自身为目标的成员；
  - 缩短组出场时长时，`adjustGroupSpawnEnd` / `setGroupSpawnDuration` 在同一原子 Undo 命令中自动裁切越界的组级片段；
  - `computeGroupTimeRange` 优先按 `EntitySpawnClip` 计算，杜绝子片段撑宽组主条。

---

## 5. 多组共享成员控制权（P1-01 已修复）

- **问题**：原 `ActorGroupClipInheritance.findOwningGroup()` 返回遍历到的第一个组，在多组共享同一演员时隐式依赖注册顺序。
- **确定性规则**：
  1. `ActorGroupClipInheritance.findOwningGroups(registry, actorId)` 按 `ActorGroup.getGroupId()` UUID 升序排序返回全部所属组（与注册顺序、保存/重载无关，100% 确定性）。
  2. **同通道竞争**：UUID 较小的组优先；删除该组后自动平滑移交下一组。
  3. **异通道组合**：若组 A 有注视、组 B 有动作，共享成员同时继承组 A 的注视与组 B 的动作，互不屏蔽。
  4. **成员自身片段**：始终高于所有组的继承优先级。

---

## 6. 缓存失效审查与修复（P1-02 已修复）

审查发现 4 处缓存失效边界并在本阶段全部修复：

| 审查项 | 原状态 | 修复方案 |
|---|---|---|
| 成员增删/清空与编队类型修改 | 仅 `setFormationSpacing` 递增版本号 | `ActorGroup.addActor` / `removeActor` / `clearActors` / `setFormationType` 均触发 `bumpGroupClipsRevision()` |
| 演员从组 A 移至同版本号的组 B | 仅缓存 `long groupRevision`，存在同版本号漏失效风险 | 引入结构化 `GroupCacheKey(membershipHash, clipsRevision)` 同时编码所属组身份与版本号 |
| 道具缓存 `Epoch` 键 | 使用 `track.samplingRevision() ^ groupRevision` 异或合并 | 改为独立字段 `long clips, GroupCacheKey groupKey`，消除 XOR 碰撞可能 |
| 组级片段引用的共享动画/路径/道具资源更新 | `ActorCacheDependencies.scan()` 仅扫描成员轨道片段 | 扩展 `ActorCacheDependencies.of(track)` 以 `groupKey` 校验并扫描所属组 `groupClips` 的共享资源 ID；独立演员保持 `GroupCacheKey.NONE`，0 额外失效 |

---

## 7. 道具事件与声音事件语义（P1-03 已修复）

- **产品语义明确**：`EntityActionClip`（`ATTACH_PROP` / `SWITCH_PROP` / `DETACH_PROP` / `THROW_PROP`）是离散状态转换事件，而非持续覆盖片段。`ActorPropTimelineSampler` 在每次出场（`EntitySpawnClip`）内按时间顺序确定性重放（含正向增量游标与反向检查点回滚），因此**相同工程状态 + 相同时间 = 唯一确定的道具状态**，正向播放、暂停、反向跳转、视频导出完全一致。
- **修复的覆盖隔离缺陷**：
  - 原 `memberOverridesActionAt` 在 `gSlot == null` 时短路返回 `true`，会导致成员同时间点的道具事件误屏蔽组级 `PLAY_SOUND` 事件；且未处理 `SWITCH_PROP` 的 `newSlot`。
  - 现通过 `actionChannelKey()` 将道具事件按归一化槽位隔离为 `PROP:MAIN_HAND` / `PROP:OFF_HAND` / `PROP:HEAD` / `PROP:BACK`，音效事件隔离为 `ACTION:PLAY_SOUND`，不同槽位与不同事件类型互不干扰。

---

## 8. 组级路径与自动放置审查（P1-04 / P1-05）

- **P1-04 组级路径终点保持（已修复）**：
  - 原 `EntityClipSampler` 仅调用 `track.findLastCompletedRouteClipInSpawn()`，组级路径结束后成员会闪回出生点。
  - 新增 `ActorGroupClipInheritance.findLastCompletedGroupRoute(track, timeSeconds, spawn)`，与成员自身已完成路径按 `endTime` 比较取较晚者，并保留成员编队偏移与完整路径参数（`speed` / `loopMode` / `closed` / `smoothTravel` / `endpointTurnDuration` / `alignRotationToRoute` / `jump*`）。
  - 瞬态偏移副本刻意不写入 `sourcePathId`，避免 `getWaypoints()` 回读未偏移的路径库顶点，同时避免多成员共享同路径 ID 时串位。
- **P1-05 演员面板与已放置组新增成员自动放置（已审查验证）**：
  - `ActorProjectEditing.addMembers` / `createAndAddMembers` / `cloneAndAddMembers` 先完成全量校验与预计算（`buildAutoStageTracksForNewMembers`），再通过单个 `StateChangeCommand` 原子提交与撤销。
  - 已有轨道的成员自动跳过（不重复创建轨道）；不修改任何已有或锁定轨道；播放头不在组出场区间时仍按组现有出场 `[minStart, maxEnd]` 对齐；批量添加中任一 ID 非法时直接抛异常且 0 残留（T17–T20 已验证）。

---

## 9. 三个完整创作场景设计

| 场景工程名 | 规模与时长 | 核心要素 | 重点验证目标 |
|---|---|---|---|
| `Actor_Showcase_Construction` | 10 演员 · 40s | 施工组（5人）+ 运输组（4人，LINE 编队）+ 独立领队（1人）；建筑容器动画 + 组级施工动作 + 成员局部覆盖 + 组级路径 + 铁镐道具 | 组级继承、成员局部覆盖、多组协作、容器同步、工具附着、Undo/Redo、视频导出 |
| `Actor_Showcase_City` | 16–32 演员 · 50s | 多行人组、交错出场时间、组级路径与编队、多层 FOLLOW 关系链、多演员 LOOK_AT、部分持物/静止演员 | 多演员并发性能、出场/离场生命周期、关系链稳定性、静音/取消静音、快速正反向拖动 |
| `Actor_Showcase_Story` | 3–5 演员 · 25s | Classic + Slim 玩家演员；独立骨骼关键帧、上半身与行走混合、LOOK_AT、道具切换、相机镜头 | 骨骼编辑、动作混合、双手握持、平滑肢体、真实模型导出无编辑辅助元素 |

---

## 10. 测试工程与可重复创建步骤

自动化确定性夹具已固化在 [Phase28G34ActorCreativeWorkflowTest.java](file:///d:/development/DC/director/src/test/java/com/director/actor/workflow/Phase28G34ActorCreativeWorkflowTest.java) 的 `t23_t24_creativeShowcaseScenariosDeterministicSamplingAndExportRecovery` 中。真机中可在任意平坦世界按以下可重复步骤搭建（不依赖私人存档或外部资源）：

1. **`Actor_Showcase_Construction`**：
   - 新建工程 → 创建 `Construction_Builders` 组并在组内批量新建 5 名玩家演员 → 点击放置到施工点（出场 0–40s）。
   - 创建 `Construction_Transporters` 组（LINE 编队，间距 2.0）并批量新建 4 名演员 → 放置到运输起点。
   - 在演员面板独立新建 1 名 `Foreman` 拖入世界。
   - 在路径库绘制 1 条 12 格运输路径 → 选中 `Construction_Transporters` 添加组级路径（5–10s，编队平行行进）。
   - 选中 `Construction_Builders` 添加组级动作（10–25s，`mine`）与组级道具（0–40s，`iron_pickaxe`，`MAIN_HAND`）；双击展开某名施工员，在 15–20s 添加独立 `wave` 覆盖验证。
   - 配合一个 25–35s 建筑容器动画与镜头轨，预览并导出。
2. **`Actor_Showcase_City`**：
   - 创建 2 个行人组（每组 8 人），错开出场时间（0s / 5s / 10s / 15s），分别赋予不同组级路径与组级 `LOOK_AT(CAMERA)`（10–30s）。
   - 额外用 4 名演员建立 1 条 3 层 `FOLLOW` 链（A 走路径，B→A，C→B，D→C），反复正向/反向拖动并测试静音切换。
3. **`Actor_Showcase_Story`**：
   - 创建 1 名 Classic 演员与 1 名 Slim 演员面对面放置（0–25s），添加互相 `LOOK_AT`、骨骼动作素材、道具切换（`iron_pickaxe` → `iron_sword`）及相机关键帧，导出短片验证平滑肢体与无 Gizmo/轮廓残留。

---

## 11. 已确认问题及修复汇总

1. **多组共享成员控制权不明确（P1-01）** → 修复为按 `groupId` UUID 升序确定性裁决 + 异通道自由组合（`ActorGroupClipInheritance.java`）。
2. **组级缓存失效遗漏与 XOR 键碰撞风险（P1-02）** → `ActorGroup` 成员/编队变更全部递增版本号；引入结构化 `GroupCacheKey(membershipHash, clipsRevision)`；`ActorCacheDependencies` 纳入组级共享动画/路径/道具依赖扫描；`ActorPropTimelineSampler.Epoch` 移除 XOR 改为独立字段。
3. **组级道具与音效事件同时间点误覆盖（P1-03）** → `actionChannelKey()` 按槽位（含 `newSlot`）与事件类型隔离，修复 `PLAY_SOUND` 被 `ATTACH_PROP` 屏蔽的问题。
4. **组级路径结束后闪回出生点（P1-04）** → 新增 `findLastCompletedGroupRoute()` 并在 `EntityClipSampler` 中与成员已完成路径统一按结束时间择优保持终点位置。

---

## 12. 自动化测试实际结果

新增测试类：[Phase28G34ActorCreativeWorkflowTest.java](file:///d:/development/DC/director/src/test/java/com/director/actor/workflow/Phase28G34ActorCreativeWorkflowTest.java)（覆盖 T01–T24 全部 24 项），并结合 [ActorGroupInheritanceOverrideTest.java](file:///d:/development/DC/director/src/test/java/com/director/actor/group/ActorGroupInheritanceOverrideTest.java) 与 [ActorGroupSubClipTest.java](file:///d:/development/DC/director/src/test/java/com/director/ui/actor/group/ActorGroupSubClipTest.java) 全部通过：

- **总测试数**：`3,942`（576 个测试套件）
- **通过**：`3,938`
- **失败 / 错误**：`0 / 0`
- **既有跳过**：`4`（与此前阶段一致）

---

## 13. 全量构建实际结果

执行命令：
```shell
.\gradlew.bat --no-daemon test build --rerun-tasks
```
- **构建结果**：`BUILD SUCCESSFUL in 2m 40s`（9/9 任务完整重新执行，含 `:compileJava`、`:test`、`:check`、`:remapJar`、`:build`）。

---

## 14. 未解决问题与观察项

- **P2-01（大型编队路径计算开销）**：`offsetRouteForMember` 在采样活跃组级路径时为非零偏移成员构建瞬态 `ActorRouteClip`；在 64 演员真机实测 59–60 FPS 下未观察到瓶颈，保留为观察项，本阶段不引入额外缓存复杂度。
- **P2-02 / 真实渲染与 UI 体验项**：以下项目无法在 Headless JUnit 中验证，标记为 `MANUAL_REQUIRED`，纳入第 15 节真机验收清单。

---

## 15. 最终真机验收清单（`MANUAL_REQUIRED`）

### A. G.3.3-R1 遗留复核
- [ ] 关系系统（FOLLOW / LOOK_AT）操作入口清晰易用
- [ ] 共享成员移出组时保留时间线轨道；锁定轨道在删除/移除时受保护

### B. 组级子片段与成员覆盖
- [ ] 为演员组添加组级路径、注视、动作、道具后，全组成员统一生效且成员轨道不出现重复副本
- [ ] 为单个成员在局部时间段添加独立注视或动作，仅该成员该时间段覆盖，前后自动恢复组级演出，且不影响其他通道
- [ ] 选中组子片段时属性面板正确显示“X / N 名演员跟随（Y 人已覆盖）”，修改开始时间/时长仅产生 1 条 Undo
- [ ] 组级路径结束后演员停留在编队终点，不闪回出生点
- [ ] 缩短组出场时长时，组级子片段自动裁切不越界，Undo 完整恢复

### C. 演员面板与自动放置
- [ ] 窄面板下演员/演员组右侧按钮无裁切；框选、Ctrl 多选、拖入 Minecraft 世界放置正常
- [ ] 已放置演员组新增/克隆成员时，世界与时间线实时出现新演员，Undo/Redo 正常
- [ ] 时间线框选多个片段时全部选中片段显示高亮边框

### D. 三大完整创作场景与导出
- [ ] `Actor_Showcase_Construction`：施工组 + 运输组 + 容器建造同步播放、保存重开、导出正常
- [ ] `Actor_Showcase_City`：16–32 演员多组路径、FOLLOW 链、LOOK_AT、静音与快速正反向拖动稳定
- [ ] `Actor_Showcase_Story`：Classic/Slim 骨骼编辑、动作混合、道具切换、视频导出真实模型完整且无 Gizmo/轮廓残留（含 Sodium + Iris + BSL）
