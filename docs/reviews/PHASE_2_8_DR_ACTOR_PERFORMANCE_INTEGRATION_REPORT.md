# Phase 2.8-D.R — Actor Performance Integration & Regression

**Baseline:** `ebded66092085fee6aaa849d4ab9bf38c05a5310`  
**D.4 交付基准:** `181caa26df6ab729e959767e681c86a2d600ea6e`  
**Scope:** D.R PRE-01～05 + S01–S06 综合链路；**未进入 F / G / R**。  
**本轮不新增演员功能**（仅边界正确性、关系步态归因与证据）。

---

## 0. 验收状态（用户真机）

| 专项 | 真机 | 本轮判定 |
|---|---|---|
| D.3.1 注视 | 6/6 通过 | **冻结** — 仅跨系统回归 |
| D.3.2 道具与握持 | 0/8 待验收 | **不冒充通过** |
| D.3.2 事件与工程 | 0/6 待验收 | **不冒充通过** |
| D.4 多演员协同 | 主体交付 | 综合场景证据见下 |

---

## 1. PRE-01：最新提交回归

### 提交核对

| Commit | 内容 | 结论 |
|---|---|---|
| `181caa26` | 道具跨 Spawn 过滤 + D.4 测试 | D.4 基准 |
| `73cd303e` | Create Actor 弹窗固定宽 / wrap / 按钮对齐 | **KEEP** — `ActorSelectorPanel` 420px + constraints；`ActorProjectPropertyAdapter` 460px；非全局 UI 重构 |
| `ebded660` | 放置预览可见：立即 `setInvisible(false)` + 位置；确认后保留 ghost 交接 | **KEEP** + 回归清单 |
| `04241e5c` | LookAt WORLD_POINT 世界拾取（基线后） | **KEEP**（注视已冻结；属便利入口） |

### 放置交接（代码审查 + CONTRACT/BEHAVIOR）

| 检查项 | 结果 | 等级 |
|---|---|---|
| 开始放置立即可见并更新位置 | `startPlacement` → `setInvisible(false)` + `updatePreviewPosition` | CONTRACT |
| 确认后不 `removePreview`，实体留在 `ActorPreviewManager` | `placeActorAt` 清空 controller 引用，保留 map 条目 | CONTRACT |
| 取消 / 失败仍 `removePreview` | `cancelPlacement` / catch → cancel | CONTRACT |
| 工程切换 / 播放 / scrub 取消放置 | `update()` 检测 model/registry/play/scrub | CONTRACT |
| Undo 移除演员与轨道 | `ActorPlacementEditing.create` + history undo | BEHAVIOR（`pre01_*`） |
| 静音 / 离场不可见 | 运行时 `ownerTrack.isMuted` / presence；放置不得改写该规则 | MANUAL_REQUIRED |
| 不出现双实体 | `ensurePreview` 按 actorId 复用 | CONTRACT |
| 退出 Director / 切工程无残影 | 既有 prune / 绑定清理 | MANUAL_REQUIRED |

**暂不改放置实现**（符合审查建议）。真机专项见 §8。

### 弹窗布局

固定宽度 + `setNextWindowSizeConstraints` + `pushTextWrapPos` + 按钮 120f。中英 / UI 缩放 → **MANUAL_REQUIRED**（不扩大为全局重构）。

---

## 2. PRE-02：道具出场所有权（D4-F01）

### 问题

`eventsInCurrentPresence` 原按闭区间 `[spawn.start, spawn.end]` 过滤事件时间。相邻 Spawn **共享边界**时，`findSpawnClipAt(T)` 归属后一段，但先一段窗口仍可能把边界事件编进 Replay 候选（再靠 cursor 挡住），语义不清晰，存在泄漏风险。

### 修复

按 **事件时间的 Spawn 所有者身份**过滤：

`track.findSpawnClipAt(event.time) == currentSpawn`

与 presence / `findSpawnClipAt` 一致：共享边界归后段；间隙无 Spawn → 事件不归属任何出场。

### 证据

| 用例 | 等级 |
|---|---|
| 共享边界 t=endA=startB：边界 ATTACH 仅进后段 | BEHAVIOR |
| 间隙清空；二出场需自有 ATTACH | BEHAVIOR |
| 结束瞬间仍在场；刚离开清空 | BEHAVIOR |
| 裁剪 Spawn 后窗外事件不泄漏 | BEHAVIOR |
| 静音/禁用他轨不影响本轨 | BEHAVIOR / CONTRACT |
| 反向 Seek 确定 | BEHAVIOR |

套件：`Phase28DRActorPerformanceIntegrationTest`（`pre02_*`）+ 既有 D.3.2 / D.4 PRE。

---

## 3. PRE-03：道具采样性能（D4-F02）

测量范围：`ActorPropTimelineSampler.sample`（含每次新 `Replay` + presence 过滤）。不含 MC 渲染 / 握持 IK。

| actors × events | sequential (~0→55 / 0.5s) | random 200 seeks |
|---|---|---|
| 1 × 10 | 11.41 ms | 7.02 ms |
| 1 × 100 | 12.56 ms | 9.51 ms |
| 1 × 500 | 20.63 ms | 38.73 ms |
| 20 × 10 | 6.50 ms | 8.88 ms |
| 20 × 100 | 28.47 ms | 35.33 ms |
| 20 × 500 | 229.53 ms | **439.53 ms** |
| 50 × 10 | 3.34 ms | 6.74 ms |
| 50 × 100 | 38.34 ms | 77.59 ms |

**结论：** 正确性优先的每帧 Replay 在「多演员 × 数百事件 × 乱序 Seek」下成本可见；**本轮不做缓存优化**，登记 **G 阶段**。无明显单点回退需紧急热修。

---

## 4. PRE-04：关系与步态（D4-F03）

### 发现

`FOLLOW` 等关系改写 `position` / `rootControl=RELATION`，但未同步 `speed`；若跟随者仍挂自身 `routeClip`，`ActorRouteGait.followsDistance` 会继续用**自身路径距离相位**驱动步态，与实际跟随运动脱节。

### 最小修复

1. `ActorRelationTimeResolver`：应用关系后 `sample.speed = target.speed`（有限则继承）。  
2. `ActorRouteGait.followsDistance`：`rootControl == RELATION` 时返回 false（关系占根时不用跟随者路径相位）。

未重写路径 / 步态系统。

| 用例 | 等级 |
|---|---|
| FOLLOW 继承目标速度；距离步态关闭 | BEHAVIOR |
| RELATIVE / CIRCLE 求值 | BEHAVIOR |
| 目标缺失回退 | BEHAVIOR |
| 相互注视 ≠ 根循环 | BEHAVIOR（既有 + DR） |

真机：A 路径变速 + B FOLLOW 腿部观感 → §8。

---

## 5. PRE-05：摄像机依赖（D4-F04）

常规注视冻结。仅契约回归：

| 检查 | 结果 | 等级 |
|---|---|---|
| CAMERA 仅 supplier / `sampleSnapshot`；无编辑视角回退 | null / formal | BEHAVIOR |
| 相互 ENTITY 注视可解析；根 FOLLOW 环回退 | 保持 | BEHAVIOR |
| ActorId 映射顺序无关 | 两序一致 | BEHAVIOR |
| Camera Follow ↔ LookAt 求值环 | **不改摄像机核心**；继续观察 | MANUAL_REQUIRED / G |

---

## 6. 综合演出场景 S01–S06

| 场景 | 自动化证据 | 等级 | 真机 |
|---|---|---|---|
| S01 单演员走停庆祝离场 | 动作切换 / trim / mute presence | BEHAVIOR | 待 |
| S02 移动+道具+世界注视 | held + look clip 采样 | BEHAVIOR / PARTIAL | 待（含握持） |
| S03 双人面对面+maintainLookAt | 关系确定位置 | BEHAVIOR | 待 |
| S04 错峰施工+声音隔离 | 道具离场清空；sound id 隔离 | BEHAVIOR | 待 |
| S05 多次出场边界/裁剪/Seek | 所有者过滤 | BEHAVIOR | 待 |
| S06 自定义持久化 | LookAt DTO 往返 + 道具采样 | **PARTIAL**（非完整自定义模型运行时） | 待 |

**未**新增专用演出求值器。采样器 / 关系测试 **≠** 完整运行时 / 导出通过。

---

## 7. 实际修复清单

| ID | 优先级 | 处理 |
|---|---|---|
| D4-F01 | P1 | **已修** — Spawn 所有者身份过滤 |
| D4-F02 | P2 | **测量登记 G** — 无本轮缓存 |
| D4-F03 | P1 | **已修** — 关系速度继承 + RELATION 禁用距离步态 |
| D4-F04 | P2 | **观察** — 契约保持；不改摄像机 |
| D4-F05 | P1 | **审查 KEEP** — 放置交接；真机清单 |

---

## 8. 精简真机验收清单

1. 放置：首次预览可见；确认无闪烁/无双人；取消无残影；Undo 移除；静音/离场仍不可见；切工程无残留  
2. Create Actor 中英弹窗宽度与换行正常  
3. 相邻 / 间隙 / 二次出场道具；共享边界不串场  
4. A 路径变速，B FOLLOW：位置与腿部大致协调；B 自有 Route 被关系覆盖时根归因正确  
5. S03 面对面交流无抖动  
6. S04 多人道具/声音不串  
7. Camera Follow + 演员看摄像机：无卡死（观察）  
8. D.3.2 道具握持 / 事件工程原清单（仍待用户验收，**本轮不勾通过**）

---

## 9. 尚未验证 / 冻结

- D.3.2 真机 0/14  
- 完整自定义模型预览/导出（S06 PARTIAL）  
- Camera Follow↔LookAt 循环硬化  
- 道具 Replay 缓存（G）  
- MIRROR / PASS_OBJECT（保持禁用）

**冻结遵守：** 工程事务、C.2、E、D.1–D.2、D.3.1 常规注视、容器/自定义主体、摄像机/音频核心、Sodium/Iris、FFmpeg、Schema、Archive v2。  
**禁止遵守：** 无行为树/寻路/新 IK/道具交接/镜像系统/新关系编辑器/第二套求值架构。

---

## 10. 自动化套件

`Phase28DRActorPerformanceIntegrationTest`（PRE + S01–S06）+ 既有 D.4 / D.3.2 / E.3 / D.1。

证据等级禁止：恒真断言；collect 冒充分发；DTO 冒充 Undo；未真机项标通过。

---

## 11. 构建结果

执行：`.\gradlew.bat test build --rerun-tasks` → **BUILD SUCCESSFUL**（约 2m 28s）。

| 项 | 值 |
|---|---|
| 测试总数 | **3760** |
| 通过 | **3757** |
| 失败 / 错误 | **0 / 0** |
| 跳过 | **3** |
| 基线 D.4 | 3740 tests / 3737 pass / 3 skip |
| 增量 | +20（主要为 `Phase28DRActorPerformanceIntegrationTest`） |
| 交付状态 | 工作区完成；**停止，等待审查** |

---

## 12. F 阶段输入

见 `docs/design/ACTOR_F_CREATIVE_UX_BACKLOG.md`。以完整创作流程为中心，不继续堆底层能力。
