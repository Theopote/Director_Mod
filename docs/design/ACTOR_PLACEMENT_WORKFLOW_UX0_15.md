# UX0-15 — Actor Appearance & Placement Workflow Audit

**审计基线：** `d141a166edd28415e7b567b0bf30787e56cf45b4`  
**相关提交：** `e18baa39`（place≠relocate）、`d141a166`（nextFreeSpawnStart 自动追加）  
**前置真机：** `f91d0f9d` 9/10 通过（组放置未验）— **不得引入回归**  
**性质：** STRICT AUDIT ONLY · 不选最终交互方案 · 不改生产代码  

---

## A. 操作语义（三种用户操作 + 组）

| 用户操作 | 建议产品名 | 代码 API | UI 入口（现状） | 按钮文案 vs 行为 | 数据变化 | 可观察反馈 |
|---|---|---|---|---|---|---|
| 1. 创建新演员 | 创建演员 | `ActorPlacementEditing.create` ← `ActorPlacementController.placeActorAt` | Actors「增加演员」→ 世界右键 | 创建流程，一致 | Registry + 新 Track + 首个 Spawn | 新轨道/预览消失；Undo「Place actor」 |
| 2. 添加出场 | 添加出场 | `ActorPlacementEditing.place` ← Pick PLACE / `placeActorAtCamera` | 列表「放置」/右键放置；「放置到相机」 | **文案仍为「放置」**，实为新 Spawn；冲突时时间可能被追加 | 同轨新 `EntitySpawnClip`；旧 Spawn TRS **不变** | 属性区 `failure()` 仅错误时；**无**选中新片段、**无**跳播放头、成功无提示 |
| 3. 调整位置 | 调整位置 | `ActorPlacementEditing.relocate` | **无主按钮**（仅 API；Gizmo/属性改 TRS 另路径） | 用户难发现「改位」与「添加出场」之别 | 写当前可编辑片段根通道 | 场景实体移动 |
| 4. 组放置 | 组放置 | `ActorGroupTimelineCommandService.placeGroup*` | 组「放置到相机」 | 与单人 **不一致**：播放头有 Spawn 则 **改写** 该 Spawn，无则新建；**不**走 `place()` / `nextFreeSpawnStart` | 改或建 Spawn；pitch=0 | 组命令 Undo |

**结论：** 底层三分法（create / place / relocate）合理且可复用；**UI 仍用同一「放置」承载「添加出场」**，且 **组放置仍是旧 relocate 语义**（UX-P05）。

调用链（添加出场）：

```
ActorsPanel 放置按钮
  → ActorSelectionHub.beginPlace
  → ActorPickController.handlePlacementMode（世界右键）
  → ActorPlacementEditing.place
       ├─ 无轨 → attach（建轨+首 Spawn）
       └─ 有轨 → addSpawnAppearance → nextFreeSpawnStart → StateChangeCommand「Place actor appearance」
```

相机放置：`ActorProjectPropertyAdapter.placeActorAtCamera` → `place`（同上）。

---

## B. 自动追加时间（`nextFreeSpawnStart`）

| 检查项 | 证据 | 判定 |
|---|---|---|
| 播放头被占用时是否移动新片段时间 | `nextFreeSpawnStart`：遇阻塞则 `start = blocker.getEndTime()`，最多 64 轮 | **是**（静默） |
| 明确反馈 | 成功不写 `failure`；仅属性面板显示失败文案 | **无**成功提示 / 无说明「已追加到 Ts」 |
| 是否选中新片段 | `addSpawnAppearance` 不 `selectItem` | **否** |
| 是否跳转播放头 | 不改 `model.setCurrentTime` | **否** → 当前画面仍是旧出场采样 |
| 用户能否取消 | 右键提交前可 ESC 取消 PLACE；提交后靠 Undo | 提交前可；**无**「确认追加」对话框 |
| 重复放置 | 每次成功再追加下一段；用户误以为失败会连点 → 多段空闲链 | **可能**（UX-P01） |
| 超出工程时长 | `TimelineModel.getDuration()` = max(用户地板, 片段动态范围) → 有效时长可跟片段扩张；**播放头不跟过去** | 时长通常可用（P06 部分缓解）；**所见仍困惑** |
| Javadoc 漂移 | `place()` 注释仍写「Overlapping rejected」 | 与 d141a16 行为不符 |

### 交互方案评估（**不选定最终方案**）

| 方案 | 优点 | 风险 | 适用 |
|---|---|---|---|
| A. 保持自动追加 + 强制反馈（跳播放头 / 高亮 / Toast「已在 6.0s 添加出场」） | 少打断；修 P01 主因 | 仍可能非用户意图时间 | UX.2 候选 |
| B. 明确拒绝 + 提示移播放头 | 意图清晰 | 真机已证明易连点挫败 | 需强 UI 提示才可回退 |
| C. 上下文选择（「在此改位 / 在空闲处添加出场 / 取消」） | 三操作外显 | 多一步；实现成本 | UX.1/2 产品优选之一 |
| D. 播放头占用时默认走 relocate（改位） | 符合「点这里放这里」 | 与「不毁掉旧表演」冲突；已否决方向 | **不推荐** |

**产品确认前不得在代码中钦定 A/B/C。**

---

## C. 时间边界

| 主题 | 代码事实 | 风险 ID |
|---|---|---|
| 放置重叠检测 | 半开：`start < spawn.end && spawn.start < end`；相邻 `[a,b]+[b,c]` 允许 | — |
| 运行时采样 | `ActorTrack.findSpawnClipAt`：`time <= spawn.getEndTime()`，取 **最后一个** 覆盖的未静音 Spawn | UX-P04 |
| 交界点双激活？ | t = b 时旧段仍满足 `<=end`，新段亦覆盖 → **last wins**，仅激活一个 | **不双激活**；与放置「半开」在语义上对齐为「边界属后者」 |
| 静音 | place 与 findSpawnClipAt **均忽略 muted**；取消静音后可能两段时间重叠且均活跃（last wins，但仍是冲突编排） | UX-P03 |
| 连续阻塞 | 循环推进到最远 blocker.end | 正常 |
| 64 次上限 | 超限抛「无法找到可用的出场时间」；稀疏空洞若每次只推一个 blocker，64 段密集阻塞可失败，即使后方有空 | UX-P02 |
| 工程时长 | 动态 duration 跟片段；无单独 setDuration；不跳播放头 | UX-P06 |
| 多轨同演员 | `place` 用 `resolveActorTrack`（单轨）；多轨引用属边缘 | NOT_VERIFIED 深路径 |
| Undo/Redo | 「Place actor appearance」加减片段；测试覆盖追加与保留旧位 | CODE+TEST |
| 保存恢复 | 标准 Spawn DTO；无特殊 | CODE |

---

## D. 功能保护

| 能力 | 保留 | 说明 |
|---|---|---|
| 创建演员 | **KEEP** | `create` + PlacementController |
| 添加出场 | **KEEP** | `place`；UX.1 改名/反馈，勿删 |
| 调整位置 | **KEEP** | `relocate` + Gizmo/属性；需 **独立 UI 入口**（MOVE） |
| 组放置 | **KEEP** | 后续与 `place` 语义对齐或明确「改当前出场」文案 |
| 直立 yaw-only（f91d0f9） | **KEEP** | `upright()`；真机已过 |
| 自动追加 | **待产品确认** | 勿在 UX.0 删；记 UX-P01 |
| 新全局 PlacementManager | **禁止** | 继续复用 `ActorPlacementEditing` |

---

## E. 缺陷登记（并入主报告）

| ID | 级 | 摘要 |
|---|---|---|
| UX-P01 | P2 | 自动追加无反馈 → 当前帧无新结果，易误判失败并重复放置 |
| UX-P02 | P3 | 空闲搜索最多 64 次 |
| UX-P03 | P2 | 静音不参与重叠；取消静音后冲突 |
| UX-P04 | P2 | 放置半开 vs 运行时闭区间；交界 **last-wins 单激活**（已核实非双激活，仍需文档/测试钉死） |
| UX-P05 | P2 | 组放置仍改写当前 Spawn，与单人 `place` 不一致 |
| UX-P06 | P2 | 追加后播放头不跟随；用户看不见新出场（时长本身多可扩张） |
| UX0-P3-07 | P3 | 「放置」文案 ≠「添加出场」；`relocate` 无主按钮 |
| UX0-P4-03 | P4 | `place()` Javadoc 仍写 reject overlap |

---

## 与 UX.1 的衔接（不实施）

1. UI 露出三操作：创建演员 / 添加出场 / 调整位置。  
2. 自动追加若保留 → 必须反馈（播放头或选中+Toast）。  
3. 组放置语义单独立项，勿 silently 混用。  
4. 补测试：交界 t=end 仅一 Spawn 活跃；unmute 冲突诊断可选。
