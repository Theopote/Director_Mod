# Director Mod — Phase 2.10-F.4 交付报告

> **阶段名称**：Phase 2.10-F.4 — 特效 UI、预设与编辑安全专项（Visual Effects UI, Presets & Editing Safety）  
> **交付范围**：`F4-01`（`F0-P1-02` ImGui 栈平衡与异常保护）、`F4-02`（特效编辑事务、原子 Undo/Redo 与 Dirty 状态）、`F4-03`（`F0-R03` 轨道锁定与视频导出编辑保护）、`F4-04`（`F0-P2-04` 预设替换确认、清空确认与数据独立性）、`F4-05`（`F0-P3-01` 特效剪贴板独立性与会话级生命周期清理）、`F4-06`（属性面板紧凑布局、窄面板标题省略与快捷开关对称性）、`F4-07`（中英文国际化与编辑状态清理）  
> **状态**：代码修改、全量自动化测试与 `remapJar` 构建完成；真机验收 **待验收**

---

## 1. 基准及最终提交

| 项目 | 信息 |
| --- | --- |
| 阶段基线 Commit | `3f7f794293ddab6e0a34e07d785b0efed239d42d`（含 F.2 交付 `ba126b32`、滑块右键重置 `aea30754`、F.3 主交付 `505ed972` 及景深对数插值/平滑混合 `3f7f7942`） |
| 目标分支 | `main` |
| 本轮收口 Commit | 见本报告提交记录（仅包含下方第 2 节 F.4 改动文件；工作区中无关体素/方块库改动及 `en_us.json` / `zh_cn.json` 的无关 hunk 均保持未暂存） |

---

## 2. 实际修改文件

### 生产代码（8 个文件，含 1 新增、7 修改）
1. **[新增]** `src/main/java/com/director/ui/properties/adapters/ClipEffectEditOperations.java` — 后端权限门禁与原子特效编辑操作（轨道锁定校验、fail-closed 导出锁定校验、`StateChangeCommand` 单步 Undo/Redo、无操作零历史/零 Dirty 保护）
2. `src/main/java/com/director/ui/properties/adapters/TimelineClipEditSession.java` — 在 `endFrame()` 与 `finishIfIdle()` 中增加 `ClipEffectEditOperations.isClipReadOnly(...)` 后端拦截，防止拖动滑块途中锁定轨道或启动导出时意外提交
3. `src/main/java/com/director/ui/properties/adapters/TimelineClipPropertyAdapter.java` — 补齐视频导出只读检测与提示；为全部 `Card.begin/end` 补齐 `try/finally`；将视觉特效卡片移出外层 `beginDisabled` 并传入 `readOnly`，支持锁定/导出状态下展开查看全部参数但禁止一切修改
4. `src/main/java/com/director/ui/properties/adapters/EraseTimelineClipPropertyAdapter.java` — 与容器片段适配器保持完全一致的导出只读检测、`Card` 栈保护及只读展开查看能力
5. `src/main/java/com/director/ui/properties/adapters/TimelineClipPropertyUi.java` — 为 `renderWholeEffectsSection`、`renderEffectsSection`、`renderEffectParams`、`renderAnimationParamsDirectly` 补齐所有 ImGui 栈 `try/finally` 保护；接入 `readOnly` 与右键重置防绕过；新增非空列表的预设替换内联确认与清空全部确认；补齐窄面板标题省略 + 悬停完整提示；修复 `ensureEffect` 对多同类型停用实例的对称恢复
6. `src/main/java/com/director/ui/timeline/commands/TimelineCommandHistory.java` — 在 `workspaceListener` 收到 `timeline_reset`（新建工程）或 `project_restored`（切换/加载工程）时同步调用 `EffectClipboardManager.clear()` 与 `TimelineClipEditSession.cancelAllPending()`
7. `src/main/java/com/director/client/DirectorClient.java` — 在 `cleanupSessionOnDisconnect()`（退出世界与客户端关闭）时同步调用 `EffectClipboardManager.clear()` 与 `TimelineClipEditSession.cancelAllPending()`
8. `src/main/java/com/director/client/DirectorClientController.java` — 在 `forceDeactivateDirectorMode()`（关闭 Director 界面）时同步调用 `EffectClipboardManager.clear()` 与 `TimelineClipEditSession.cancelAllPending()`

### 国际化资源（2 个文件，仅暂存 F.4 对应 hunk）
9. `src/main/resources/assets/director/lang/en_us.json` — 新增导出只读提示、预设替换确认与清空确认等 6 条英文词条
10. `src/main/resources/assets/director/lang/zh_cn.json` — 新增对应 6 条中文词条

### 自动化测试（1 个文件）
11. **[新增]** `src/test/java/com/director/ui/properties/adapters/Phase210F4EffectEditingSafetyTest.java` — 新增 6 项专项测试，覆盖原子事务/Undo/Redo/Dirty、连续拖动合并单条撤销、预设与剪贴板数据独立性及 JSON 往返、轨道锁定与 fail-closed 导出保护、多场景生命周期清理及中英文词条完整性

### 交付文档（1 个文件）
12. **[新增]** `docs/reviews/PHASE_2.10-F.4_DELIVERY_REPORT.md` — 本 16 节交付报告

---

## 3. ImGui 栈审查及修复（`F4-01` / `F0-P1-02`）

已对 `TimelineClipPropertyAdapter`、`EraseTimelineClipPropertyAdapter` 与 `TimelineClipPropertyUi` 中全部特效及容器属性区域执行代码级栈平衡审查与加固（未引入新框架、未采用全局强制 pop）：

| 作用域位置 | 原风险 | 修复方式 |
| --- | --- | --- |
| `TimelineClipPropertyAdapter` / `EraseTimelineClipPropertyAdapter` 中全部 `Card.begin/end` | 内容抛出异常时跳过 `Card.end()` | 全部改为 `boolean open = Card.begin(...); try { if (open) ... } finally { Card.end(); }` |
| `renderWholeEffectsSection` 中 `Card.beginIf` 与 `beginDisabled` | 异常路径泄漏 `Card.end()` / `endDisabled()` | 全部包裹局部 `try/finally` |
| `renderEffectsSection` 中 `beginTable("##clip_effects_quick_grid")` | 异常路径泄漏 `endTable()` | `if (ImGui.beginTable(...)) { try { ... } finally { ImGui.endTable(); } }` |
| `renderEffectsSection` 中 `beginChild("##PresetLibrary")` | 异常路径泄漏 `endChild()` | `boolean open = ImGui.beginChild(...); try { if (open) ... } finally { ImGui.endChild(); }` |
| `renderEffectsSection` 中 `beginDisabled`、`pushItemWidth` | 异常路径泄漏 `endDisabled()` / `popItemWidth()` | 全部包裹局部 `try/finally` |
| `renderEffectsSection` 中实例循环 `pushID("effect_" + uuid)` 与 `treeNodeEx` / `treePop` | `pushID` 与 `treePop` 无 `finally` 保护 | 均包裹局部 `try/finally`；使用稳定 `UUID` 作为控件 ID，多同类型实例零冲突；删除采用 `markedForRemoval` 在遍历结束后 `removeIf` 安全移除 |
| `renderAnimationParamsDirectly` 中 `pushID("AnimParams_" + mode)` | 异常路径泄漏 `popID()` | 包裹 `try/finally { ImGui.popID(); }` |

> 注：ImGui 栈平衡在无头 JUnit 环境中无法直接驱动 OpenGL 帧渲染，上述结论基于逐行代码审查，并已列入第 15 节真机验收清单。

---

## 4. 编辑事务与 Undo/Redo（`F4-02`）

- **原子单步撤销**：通过 `ClipEffectEditOperations` 与 `TimelineClipEditSession`（底层统一复用 `StateChangeCommand` + `TimelineClip.snapshot()` / `restoreStateFrom()`），实现：
  - 添加、删除、启用/停用、单参数修改、右键恢复默认值、粘贴、应用多特效预设、清空全部特效、整体容器扬尘/3D碎屑/镜头震动开关，每次操作严格产生 **1 条** 原子 Undo 记录。
  - Undo 完整恢复特效类型、启用状态、参数字典、实例顺序与稳定 `UUID`；Redo 完整恢复操作后状态。
- **连续参数拖动**：`TimelineClipEditSession` 在 `ImGui.isAnyItemActive() == true` 期间保持实时预览，仅在松手后提交 1 条 `StateChangeCommand`；切换片段或模型时安全结算/取消，不跨片段错误合并。

---

## 5. Dirty 状态验证

- 真正改变特效数据时，`StateChangeCommand` / 适配器经 `TimelineModel.markDirty()` 推进 `editRevision` 并触发工程未保存状态。
- 以下操作经自动化测试验证**不产生 Undo 且不推进 Dirty**：
  - 空列表执行清空；
  - 空剪贴板执行粘贴；
  - 复制特效到剪贴板；
  - 写入与当前值相同的参数或对已是默认值的参数执行重置；
  - 取消预设替换确认或取消清空确认；
  - 锁定/导出状态下被拦截的任意操作。

---

## 6. 锁定及导出编辑保护（`F4-03` / `F0-R03`）

- **双层防护（UI + 后端）**：
  - UI 层：`TimelineClipPropertyAdapter` 与 `EraseTimelineClipPropertyAdapter` 同时检测 `trackLocked` 与 `ClipEffectEditOperations.isExporting()`，展示对应只读提示；视觉特效卡片和各特效实例 `TreeNode` 在只读模式下**仍可展开查看全部参数**（且允许无副作用复制），但快捷开关、预设、添加、清空、粘贴、启用、删除、时间轴、参数滑块及全部 `NumericFieldReset` 右键重置均被严格禁用与条件屏蔽。
  - 后端层：`ClipEffectEditOperations` 与 `TimelineClipEditSession` 独立校验轨道锁定与导出状态（导出探针异常时采用 **fail-closed** 策略默认拒绝修改），杜绝绕过 UI 直接写数据。
- **播放隔离**：锁定轨道仅阻止编辑，不影响特效播放与渲染。

---

## 7. 预设应用语义（`F4-04` / `F0-P2-04`）

- 保护全部既有 6 种内建预设（`ConstructionDust`、`EarthRise`、`HeavyImpact`、`HolySummon`、`MagicSummon`、`SciFiAssemble`），未新增或删除预设。
- **替换语义与确认保护**：
  - 当前特效列表为空时：点击预设立即应用（1 次原子 Undo）。
  - 当前特效列表非空时：点击预设弹出内联警告确认条（明确告知“应用预设将替换当前 N 个特效”），提供「确认替换」与「取消」按钮；取消不修改任何数据，切换片段/工程/只读时自动清理待确认状态。
- **清空全部保护**：
  - 仅在非空列表显示；点击后弹出内联警告确认条（明确说明“不影响整体容器特效”），确认后 1 次原子 Undo 可完整恢复，且绝不清空 `WholeContainerAnimationConfig` 的扬尘、3D 碎屑与镜头震动配置。

---

## 8. 剪贴板复制与生命周期（`F4-05` / `F0-P3-01`）

- **深拷贝与独立性**：`EffectClipboardManager.setCopiedEffect()` 与 `getCopiedEffect()` 均返回 `EffectInstance.copy()`（新 `UUID` + 独立 `params` 字典），不持有任何 `TimelineClip`、`TimelineModel`、`Container` 或 `World` 对象引用。
- **会话级生命周期清理**：
  - 同一工程内跨片段复制粘贴、删除源特效后粘贴均正常；
  - 新建工程（`timeline_reset`）、切换/重载工程（`project_restored`）、关闭 Director 界面（`forceDeactivateDirectorMode`）、退出世界及客户端关闭（`cleanupSessionOnDisconnect`）均自动清理剪贴板并取消未完成的属性编辑会话。

---

## 9. 数据独立性验证

- 同预设分别应用到片段 A、B：实例 UUID 与参数字典完全独立，修改片段 A 不影响片段 B 或预设注册表。
- 同特效连续粘贴两次：生成两个不同 UUID 的独立实例，修改源特效、删除源特效或修改任一副本均互不影响，也不污染剪贴板快照。
- 工程 JSON 序列化往返（`TimelineModelPersistence.toDTO` / `fromDTO`）完整保留独立参数。

---

## 10. 属性面板修改（`F4-06`）

- 保留原有 Dockspace 架构与 2×3 快捷按钮紧凑布局；修复 `ensureEffect()` 使其在存在多个同类型停用实例时对称恢复全部实例且不创建重复实例。
- 窄面板适配：特效实例折叠头按可用宽度动态省略显示文本（保留 `###effect_node_<uuid>` 稳定 ID），悬停显示完整名称与时间范围，确保右侧启用/复制/删除按钮不重叠、不遮挡、不误触。
- 保持整体容器的扬尘、3D 碎屑与镜头震动三类独立开关及独立参数区域，未错误并入逐方块特效列表。

---

## 11. 国际化（`F4-07`）

在 `en_us.json` 与 `zh_cn.json` 同步补齐 6 对中英文词条（无未翻译键或中英文混排）：
- `gui.director.properties.clip.exporting_readonly`
- `gui.director.properties.adapter.timeline_clip_ui.effects_preset_replace_confirm`
- `gui.director.properties.adapter.timeline_clip_ui.effects_preset_replace_btn`
- `gui.director.properties.adapter.timeline_clip_ui.effects_clear_confirm`
- `gui.director.properties.adapter.timeline_clip_ui.effects_clear_confirm_btn`
- `gui.director.properties.adapter.timeline_clip_ui.effects_confirm_cancel`

---

## 12. 自动化测试结果（本次全量实测）

执行命令：`.\gradlew.bat --no-daemon test remapJar`

| 指标 | F.3 主交付基线（`505ed972`） | 本次实测（F.4） | 变化 |
| --- | --- | --- | --- |
| 测试套件数（XML 统计） | 615 | **616** | +1（新增 `Phase210F4EffectEditingSafetyTest`） |
| 总测试数 | 4,298 | **4,305** | +7（含 `3f7f7942` +1 与 F.4 +6） |
| 通过数 | 4,294 | **4,301** | +7 |
| 失败 / 错误数 | 0 / 0 | **0 / 0** | 0 |
| 跳过数 | 4 | **4** | 0（既有环境依赖跳过） |
| F.4 专项套件结果 | — | **6 / 6 通过** | 0 失败、0 跳过 |
| 回归覆盖 | — | F.1 粒子预算、F.2 方块/容器特效、F.3 景深及对数拉焦、摄像机采样、工程管理、Undo/Redo、视频导出 | 全部通过 |

---

## 13. 全量构建结果

| 项目 | 数值 |
| --- | --- |
| 构建命令 | `.\gradlew.bat --no-daemon test remapJar` |
| 构建状态与耗时 | **BUILD SUCCESSFUL（2m 13s）** |
| 产物路径 | `build/libs/director-1.0.0.jar` |
| 精确字节大小 | `22,862,146 bytes` |
| MiB 大小 | `21.80 MiB` |

---

## 14. 未解决问题与限制

- ImGui 真实渲染帧下的栈平衡、窄面板视觉观感与实际鼠标拖拽体验需通过下方第 15 节真机验收确认。
- 无已知 P0/P1 阻塞缺陷。

---

## 15. 真机验收清单（全部 `[待验收]`）

### A. 特效面板与基础操作
- `[待验收]` 六种特效快捷按钮正常
- `[待验收]` 启用及停用状态清晰
- `[待验收]` 停用后重新启用保留参数
- `[待验收]` 特效卡片展开折叠正常
- `[待验收]` 多个同类型特效无控件冲突
- `[待验收]` 参数右键恢复默认值正常
- `[待验收]` 删除特效后界面无异常
- `[待验收]` 窄面板无控件重叠

### B. Undo/Redo 与保存
- `[待验收]` 添加及删除特效可撤销恢复
- `[待验收]` 启用及停用可撤销恢复
- `[待验收]` 连续拖动参数只需一次撤销
- `[待验收]` 恢复默认值可撤销
- `[待验收]` 修改特效后工程出现未保存标记
- `[待验收]` 仅查看或复制特效不产生未保存标记
- `[待验收]` 保存重开后特效及参数正确

### C. 预设与剪贴板
- `[待验收]` 六种预设正常应用
- `[待验收]` 替换预设前提示明确
- `[待验收]` 取消替换不改变原有特效
- `[待验收]` 应用预设可一次撤销
- `[待验收]` 清空特效可一次撤销
- `[待验收]` 跨片段复制粘贴正常
- `[待验收]` 修改副本不影响源特效
- `[待验收]` 连续粘贴的实例互相独立
- `[待验收]` 切换工程后剪贴板符合设计

### D. 编辑安全与回归
- `[待验收]` 锁定轨道后特效无法修改
- `[待验收]` 锁定不影响特效播放
- `[待验收]` 解锁后恢复正常编辑
- `[待验收]` 导出期间无法修改特效
- `[待验收]` 整体容器三种特效独立开关正常
- `[待验收]` 中英文界面完整
- `[待验收]` 连续切换片段无属性残留
- `[待验收]` 关闭及重开 Director 无异常
- `[待验收]` 景深焦点过渡仍然自然

---

## 16. 冻结模块保护说明

- **受保护基线零破坏**：未新增视觉特效或预设，未重构属性面板框架或时间线 Undo 系统，未修改方块/容器特效视觉算法、粒子预算、`camera_dof.fsh`、景深对数焦距/光圈插值、灯光系统、演员系统或虚拟方块与真实方块交接逻辑。
- **工作区隔离**：用户本地未提交的体素图形/方块库改动及 `en_us.json` / `zh_cn.json` 中非 F.4 词条均保持原样未修改、未暂存。
- **阶段边界**：本阶段完成后停止，等待审查与真机验收，不自行进入 Phase 2.10-F.R。
