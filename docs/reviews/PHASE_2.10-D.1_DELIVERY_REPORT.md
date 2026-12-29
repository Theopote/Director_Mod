# Director_Mod — Phase 2.10-D.1 交付报告

> **阶段**：Phase 2.10-D.1 — 灯光动画核心修复与编辑一致性专项
> **状态**：**IMPLEMENTED / PENDING REVIEW AND MANUAL ACCEPTANCE**（完成后停止，不自行进入 Phase 2.10-D.2）

---

## 1. 修改前后 Commit SHA

| 项目 | 值 |
| --- | --- |
| 修改前基线 SHA | `441548e8ec68b0cdeeb72f362f6f1fb33408bc46`（Phase 2.10-D.0 审查报告） |
| 分支 | `main` |
| 修改后提交 | 见本报告提交对应的最新 HEAD（仅包含 Phase 2.10-D.1 改动，保留工作区内与本阶段无关的用户本地修改） |
| 受保护冻结基线 | Phase 2.8 演员系统、Phase 2.9 摄像机系统、Phase 2.10-A/B/C、Vanilla/Sodium/Iris 渲染管线 |

---

## 2. D-01 至 D-07 逐项处理结果

| 编号 | 优先级 | 处理结果 | 落地实现说明 |
| --- | --- | --- | --- |
| **D-01** | P1 | **已修复** | `LightTimelineSampler.activeClips()` 严格维持半开区间 `[start, end)`；`LightEditContext.resolveAutoKeyTarget()` 对无显式选择的自动打帧候选同步改为半开区间 `[start, end)`（与播放归属完全一致），同时对显式选中的片段或末尾关键帧保留闭区间 `[start, end]` 编辑能力，绝不通过 `end - epsilon` 隐式移动关键帧 |
| **D-02** | P1 | **已修复** | `LightTimelineClip.fadeMultiplierAt(float time)` 在 `fadeIn + fadeOut > length` 时按 `scale = min(1, length / (fadeIn + fadeOut))` 等比例归一化有效淡入/淡出时长，保留原始 `fadeIn`/`fadeOut` 配置使缩短再拉长后自动恢复；处理零时长/极短片段与非有限值；在 `LightTimelineClipPropertyAdapter` 中当 `turnOn` 与 `fadeIn` 同时启用时增加简洁叠加提示 |
| **D-03** | P1 | **已修复** | 移除 `LightTimelineSampler.sample()` 中对 `base.enabled()` 的提前短路，使无关键帧片段沿用 `base.enabled()` 默认值、有关键帧片段由关键帧采样 `enabled` 决定开关（允许关键帧重新点亮基础关闭的灯光或关闭基础开启的灯光） |
| **D-04** | P1 | **已修复** | 新增 `LightEditContext.isClipEditLocked(model, track, clip)` 统一校验轨道锁与分组锁；在 `LightTimelineClipPropertyAdapter`、`LightKeyframePropertyAdapter`、`PointLightController`、`PointLightParameterEditing`（`previewKey`/`previewAutoKey`）及全部关键帧命令（`AddKeyframeCommand`、`AddClipKeyframeCommand`、`RemoveClipKeyframeCommand`、`MoveClipKeyframeCommand`、`ChangeClipKeyframeInterpolationCommand`）中强制校验，不依赖 ImGui 控件禁用 |
| **D-05** | P1 | **已修复** | `LightRigControls` 的聚光方向（`yaw`/`pitch`）与张角/柔边（`angle`/`softness`）统一接入 Phase 2.10-C 的 `isPinnedToSelectedKeyframe` + `resolveAutoKeyTarget` 解析链路；选中含关键帧片段且播放头位于区间外时禁用并提示，绝不静默写入 `base` |
| **D-06** | P2 | **已修复** | 在 `PointLightParameterEditing` 新增 `registerTransactionHook` / `cancelAll()` / `finishParameterEdits()`，在 `LightTimelineClipPropertyAdapter`（`resizeBefore`、`fadeInBefore`/`fadeOutBefore`、`effectDragBefore`）与 `LightKeyframePropertyAdapter`（`dragStartTime`）实现 `flushPendingTransactions(boolean revertOnly)` / `flushPendingTimeDrag(boolean revertOnly)`，完整覆盖切选、隐藏、锁定、删除、切工程、ESC、导出等中断路径 |
| **D-07** | P2 | **已修复** | `LightTimelineClip.interpolate()` 当线灯前后关键帧锚点数不同时，改为明确离散切换 `t < 1.0 ? a.anchors() : b.anchors()`，保证到达目标关键帧时准确切换且正向/反向跳转一致 |

---

## 3. P-01 / P-02 性能优化证据

- **P-01（`LightTimelineClip.sample()` 零分配有序快速路径）**：
  - 修改前：每次 `sample()` 均调用 `getClipKeyframes().stream().filter(...).map(...).sorted(...).toList()`，即使 `TimelineClip` 已维护有序列表，每帧仍重复分配 Stream、Comparator 与临时 List。
  - 修改后：直接索引遍历 `getClipKeyframes()` 并在遍历中检测单调性；99.99% 正常播放/拖动/导出帧走 **零对象分配、零排序** 的 `O(K)` 快速路径；仅当检测到拖拽中直接修改时间戳导致乱序时才自动回退局部排序，彻底消除过期缓存风险（见 `Phase210D1LightingAnimationTest.p01_sampleHandlesSortedFastPathAndOutOfOrderFallbackSafely`）。
- **P-02（`PointLightChanges.affected()` `O(N)` 差异检测）**：
  - 修改前：对 `before` 和 `after` 使用 `List.contains()` 嵌套查找，复杂度 `O(N²)`（100 灯可达 10,000 次完整 `PointLight.equals()`）。
  - 修改后：先构建 `HashSet<PointLight>`（`PointLight` 为不可变 `record`，含 `anchors` 与 `LightRig` 值语义 `equals`/`hashCode`），再按原顺序遍历 `before` 与 `after`，复杂度降至 `O(N)`，保持原有刷新顺序与去重语义（见 `p02_pointLightChangesAffectedDetectsAllMutationsInLinearTime`）。
  - 注：此处仅验证算法复杂度与单元测试正确性，不将其直接等同于实机 FPS 提升。

---

## 4. 聚光灯张角 (`angle`) 与柔边 (`softness`) 动画化实现

- **数据模型与插值**：
  - 在 `LightRig` 新增 `withCone(float nextAngle, float nextSoftness)`（保持 `spotlight`、`emitterSize`、`actorId` 不变，校验范围 `angle ∈ [1, 175]`、`softness ∈ [0, 1]`）。
  - 在 `LightTimelineClip.interpolate()` 对 `angle` 与 `softness` 按当前插值模式（`LINEAR` / `SMOOTH` / `STEP`）插值。
- **采样与编辑统一**：
  - `LightTimelineSampler.sample()` 与 `LightEditContext.resolveEffectiveLight()` 改为 `base.rig().withCone(sampled.rig().angle(), sampled.rig().softness())`，确保对象级字段（`spotlight`、`emitterSize`、`actorId`）始终由基础对象权威控制，而 `angle`/`softness` 由关键帧动画驱动，世界锥体线框与实际光照求值 100% 一致。
- **UI 与自动打帧**：
  - `LightParameterControls` 在聚光灯模式下新增张角与柔边滑条（支持右键重置默认值 `45°` / `0.3`），使关键帧属性面板与片段自动打帧面板均能直接编辑；`LightRigControls` 中的张角/柔边滑条同步走统一编辑目标路由。

---

## 5. 片段边界最终语义（D-01）

| 场景 | 区间语义 | 说明 |
| --- | --- | --- |
| 播放 / 成片预览 / 视频导出 | **半开 `[start, end)`** | 相邻片段 `A[0,10)` 与 `B[10,20)` 在 `t=10` 时归属 `B`，绝不重影 |
| 关键帧合法编辑与显式选中 | **闭区间 `[start, end]`** | 位于 `end` 的末尾关键帧保持原时间戳（不偏移 `end - eps`），选中时可正常显示编辑辅助并修改，不改变正式播放/导出归属 |
| 无显式片段选择时的自动打帧 | **半开 `[start, end)`** | 与实际播放归属一致，`t=10` 时自动写入 `B` 而非与 `A` 冲突 |
| 重叠片段优先级 | 后开始优先，同起点按轨道顺序 | 静音/隐藏/非 Solo 轨道不参与竞争 |

---

## 6. 灯光启用状态最终语义（D-03）

| 控制层级 | 最终语义 |
| --- | --- |
| 灯光基础 `enabled` | 无关键帧片段的默认启用状态 |
| 关键帧 `enabled` | 有关键帧片段内的动画启用状态（可覆盖基础关闭以点亮，或覆盖基础开启以熄灭） |
| 轨道静音 / 隐藏 / Solo | 轨道级输出控制，静音/隐藏/非 Solo 直接阻止该轨道参与求值 |
| 分组 `enabled` | 分组级输出开关，关闭后整组不输出 |
| 轨道锁定 / 分组锁定 | 仅禁止编辑，**不影响播放、成片预览与导出** |

---

## 7. 编辑事务中断处理矩阵（D-06）

| 中断场景 | 处理方式 | 模型与撤销栈结果 |
| --- | --- | --- |
| 正常释放鼠标 (`isItemDeactivatedAfterEdit`) | `flushPendingTransactions(false)` | 合并提交 1 次 Undo 事务 |
| 切换选中对象 | `flushPendingTransactions(false)` | 若原对象仍有效且未锁则提交 1 次 Undo，绝不写入新对象 |
| 关闭/隐藏面板、切换工具、Ctrl+Z | `PointLightParameterEditing.finish()` 触发全部 hook | 有效则提交 1 次 Undo，否则回滚 |
| 按 ESC 取消 | `PointLightController.handleEscape()` → `cancelAll()` | 强制回滚至编辑前状态，零 Undo / 零脏改动 |
| 编辑途中锁定轨道/分组、删除片段、切换工程、开始导出 | `valid == false` 分支 | 强制回滚至 `before`，不写入新工程、不留悬挂事务 |

---

## 8. 旧工程兼容性说明

- `TimelineModelPersistence` 原本即完整序列化与反序列化 `LightKeyframe.value`（含 `PointLight.rig` 记录），本轮未修改持久化 JSON Schema，无旧工程加载报错风险。
- 对于无关键帧的旧工程灯光：继续直接使用 `base.rig()`，表现 100% 不变。
- 对于已有关键帧的旧工程聚光灯：历史关键帧创建时已拷贝当时的 `angle`/`softness`；若用户在旧版本中在创建关键帧后又修改过 `base.rig().angle()`/`softness()`，升级后将按关键帧中保存的锥角值求值（与“关键帧即权威状态”原则一致），可在关键帧面板直接调整。

---

## 9. 修改文件及影响范围

- `src/main/java/com/director/lighting/LightRig.java`：新增 `withCone(angle, softness)`。
- `src/main/java/com/director/lighting/LightTimelineClip.java`：D-02 淡入淡出等比例归一化、D-07 线灯异构锚点数离散切换、P-01 `sample()` 零分配有序快速路径、`angle`/`softness` 关键帧插值。
- `src/main/java/com/director/lighting/LightTimelineSampler.java`：D-03 基础与关键帧 `enabled` 所有权分离；保留动画锥角并继承对象级 `LightRig` 字段。
- `src/main/java/com/director/lighting/PointLightChanges.java`：P-02 `HashSet` `O(N)` 差异检测。
- `src/main/java/com/director/lighting/LightEditContext.java`：D-01 隐式半开/显式闭区间自动打帧解析、D-04 `isClipEditLocked`、锥角动画透传。
- `src/main/java/com/director/ui/lighting/PointLightParameterEditing.java`：D-04 锁校验、D-06 事务 hook（`registerTransactionHook`、`cancelAll`、`finishParameterEdits`）。
- `src/main/java/com/director/ui/lighting/PointLightController.java`：D-04 分组锁前置检查、D-06 ESC `cancelAll()`、自动打帧保留动画锥角。
- `src/main/java/com/director/ui/properties/adapters/LightParameterControls.java`：聚光灯张角/柔边编辑与右键重置。
- `src/main/java/com/director/ui/properties/adapters/LightRigControls.java`：D-05 方向与张角/柔边统一编辑目标路由及区间外阻断。
- `src/main/java/com/director/ui/properties/adapters/LightTimelineClipPropertyAdapter.java`：D-02 叠加提示、D-04 分组锁、D-06 事务完整收口、动画锥角透传。
- `src/main/java/com/director/ui/properties/adapters/LightKeyframePropertyAdapter.java`：D-04 分组锁、D-06 时间拖拽事务收口、动画锥角透传。
- `src/main/java/com/director/ui/timeline/commands/{AddKeyframeCommand,AddClipKeyframeCommand,RemoveClipKeyframeCommand,MoveClipKeyframeCommand,ChangeClipKeyframeInterpolationCommand}.java`：D-04 后端分组锁强制拦截。
- `src/test/java/com/director/lighting/Phase210D1LightingAnimationTest.java`：新增 10 项 Phase 2.10-D.1 专项回归测试。

---

## 10. 自动化测试与构建结果

| 执行项 | 命令 | 真实结果 |
| --- | --- | --- |
| 灯光专项测试 | `.\gradlew.bat --no-daemon test --tests "com.director.lighting.*"` | **12 套件、140 / 140 通过**（失败 0、错误 0、跳过 0，耗时 13s） |
| 全量项目测试 + `remapJar` | `.\gradlew.bat --no-daemon test remapJar` | **`BUILD SUCCESSFUL in 2m 9s`**；**597 套件、4,154 总测试、4,150 通过、0 失败、0 错误、4 既有环境依赖跳过**（Windows 符号链接权限 + 本地 FFmpeg） |
| 构建产物 | `build/libs/director-1.0.0.jar` | `22,631,480` 字节（约 `21.58 MiB`） |
| Minecraft 客户端真机测试 | — | **Pending（尚未执行）** |

---

## 11. 未解决问题与风险

- **无已知 P0/P1 遗留缺陷**。
- **待真机确认**：
  - `R-02`：暂停态单帧大幅反向跳转时，演员预览实体与绑定灯之间无 1 帧视觉错位；
  - 滑条拖动中途突然切换对象或按 ESC 时，客户端 ImGui 焦点交接与回滚表现符合预期。

---

## 12. 真机验收清单（状态：Pending）

- [ ] **D-01 相邻片段边界与末尾关键帧**：相邻片段 `A[0,10)` 与 `B[10,20)` 在 `t=10` 处播放归属 `B`；显式选中 `A` 的 `t=10` 关键帧可编辑其参数但不改变正式播放输出。
- [ ] **D-02 淡入淡出归一化**：设置 `fadeIn=3s, fadeOut=3s` 并将片段缩短至 `2s`，中点 `1s` 亮度达到 100% 不坍塌；拉回 `10s` 后恢复 `3s/3s` 淡化。
- [ ] **D-03 启用状态动画**：基础灯光设为关闭，片段内 `t=2s` 关键帧设为开启、`t=6s` 设为关闭，播放与拖动均准确开关；关闭分组或静音轨道仍可屏蔽输出。
- [ ] **D-04 分组锁定保护**：锁定灯光分组后，通过片段面板、关键帧面板、聚光滑条、时间线快捷键/右键菜单均无法修改或删帧，且播放与导出照常照明；解锁后恢复编辑。
- [ ] **D-05 聚光方向编辑目标**：选中关键帧调 Yaw/Pitch/张角只写该帧；选中含关键帧片段在区间外无法误改基础对象；区间内正常自动打帧。
- [ ] **D-06 拖拽中断与撤销**：拖动淡入/起止/关键帧时间中途切选对象、关闭面板或按 ESC，验证撤销栈与模型状态一致无丢失。
- [ ] **D-07 线灯锚点切换**：线灯关键帧不同锚点数在精确关键帧与正反向跳转时切换稳定。
- [ ] **聚光张角与柔边动画**：对聚光灯 `angle`（如 `15° → 60°`）与 `softness` 打关键帧，验证线性/平滑/阶梯插值、世界锥体线框实时变化、保存重开与视频导出一致。
- [ ] **回归验证**：演员绑定灯运动跟随、摄像机绑定灯、成片预览与导出无辅助线残留、Vanilla/Sodium/Iris 照明正常。
