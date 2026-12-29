# Director_Mod — Phase 2.10-E.1 交付报告

> **阶段**：Phase 2.10-E.1 — 灯光属性面板去重、编辑上下文清晰化与 ImGui 稳定性加固
> **状态**：**`PASS / FROZEN`**（真机验收 **24 / 24（100%）**全部通过，无新增问题，正式冻结 Phase 2.10-E.1）

---

## 1. 基准及最终 Commit SHA

| 项目 | 值 |
| --- | --- |
| 当前分支 | `main` |
| 基准 Commit SHA | `d01631ad1ef9a17214b3a69086d36b69e18eba57`（Phase 2.10-E.0 审查通过基线） |
| 最终 Commit SHA | `eb1bae133681ca4dcc4e63856c2f406a59554be9`（已正式冻结） |
| 用户本地无关改动保护 | 工作区中用户未提交的体素与方块库改动（含 `zh_cn.json`/`en_us.json` 体素词条）**全程未覆盖、未回滚、未暂存** |

---

## 2. Phase 2.10-E.0 审查通过记录

- **E.0 审查结论**：已通过（基线 `d01631a`），确认本轮优先实施 **Phase 2.10-E.1**（`E0-P1-01`、`E0-P1-02`、`E0-P1-03`、`E0-R01` 事务回归保护、`E0-R02` 预设确认状态保护）。
- **已吸收的 E.0 评审补充纠正**：
  1. 线形灯光端点仍保持为可动画属性，保留其在 `PointLightController` + `LightEditContext` 的基础对象/自动打帧/关键帧完整路由，未归类为不可动画属性。
  2. 编辑上下文明确拆分为 6 种独立状态（含无关键帧片段与播放头在有帧片段外），完全由 `LightEditContext.resolveEditContext(...)` 权威驱动。
  3. 动画预设确认状态升级为绑定 `(TimelineModel, LightTimelineClip, Preset, keyframeSignature)` 的作用域对象 `LightPresetConfirmation`。
  4. 按 `Card.begin()` / `Card.end()` 与 ImGui 实际契约（`Card.begin` 无论返回 `true`/`false` 均压入 `NESTED` 栈，必须无条件配对 `Card.end()`）添加 `try/finally`。

---

## 3. 各问题的实际修改方式

| 任务编号 | 对应审查项 | 实际修改方式 |
| --- | --- | --- |
| **E1-01** | `E0-P1-03` | 完整比对可见性、数值范围、默认值、右键重置、自动打帧、锁/导出拦截与 Gizmo 联动后，将聚光张角、柔边、Yaw、Pitch、`对齐当前视角`、`拾取照射目标` 统一收敛至 `LightParameterControls`，从 `LightRigControls` 移除全部 6 项重复控件及重复路由代码；线形灯光端点动画路由保持不变。 |
| **E1-02** | `E0-P1-02` | 在 `PointLightPropertyAdapter` 抽离包内方法 `renderBaseCards(model, current, locked)`（仅绘制参数卡与装备卡，不含标题与重复锁提示）；`LightTimelineClipPropertyAdapter` 在无关键帧片段上下文直接复用 `renderBaseCards`，并将轨道锁、分组锁、导出锁与 Gizmo 拖拽合并传入 `locked`，消除双标题与双锁提示且不绕过轨道锁。 |
| **E1-03** | `E0-P1-03` | 在 `LightEditContext` 新增 `EditContext`（6 种状态）、`EditContextInfo` 与 `resolveEditContext(...)`；在 `LightParameterControls.renderEditContextLine(...)` 实现统一紧凑单行上下文提示，并在三个属性适配器顶部调用；同步补充 6 条 `gui.director.light.ctx_*` 的 `zh_cn` 与 `en_us` 词条。 |
| **E1-04** | `E0-P1-01`, `E0-P1-02` | 依据 `Card` 与 ImGui 契约，为 `LightsPanel.renderGroupAssignment()`、`LightTimelineClipPropertyAdapter`、`LightKeyframePropertyAdapter`、`PointLightPropertyAdapter`、`LightParameterControls`、`LightRigControls` 的所有 `Card.begin/end`、`beginDisabled/endDisabled`、`pushID/popID`、`beginChild/endChild`、`pushStyleColor/popStyleColor` 添加 `try/finally` 配对保护，不吞掉任何异常。 |
| **E1-05** | `E0-R02` | 新增纯 Java 类 `LightPresetConfirmation`，绑定 `(TimelineModel, LightTimelineClip, Preset, keyframeSignature)`；在切换片段、切换预设、关键帧集合变更、删除片段、切换工程、锁定、取消及 `flushPendingTransactions`（含 ESC/切工程/关 Director）时自动清理，零 Dirty、零 Undo。 |
| **E1-06** | `E0-R01` | 保留 `PointLightParameterEditing` 现有单一事务机制，在 `LightTimelineClipPropertyAdapter` 切片段与 `LightKeyframePropertyAdapter` 切关键帧时显式调用 `PointLightParameterEditing.finishParameterEdits()`，并在 12 项回归单测中验证切换目标、取消与锁保护。 |
| **E1-07** | UI 收口 | 保持现有 `UITheme`/`Card`/折叠约定，消除重复标题、重复锁提示与重复聚光参数，缩短属性面板纵向长度，未新增 Dockspace 面板，未改动 `LightsPanel` 整体布局。 |

---

## 4. 修改文件及方法

| 文件 | 变更方法 / 内容 |
| --- | --- |
| `src/main/java/com/director/lighting/LightEditContext.java` | 新增 `EditContext`、`EditContextInfo`、`resolveEditContext(...)` |
| `src/main/java/com/director/lighting/LightPresetConfirmation.java` | 新增预设替换确认生命周期状态类（`arm`、`isValidFor`、`clear`、`computeKeyframeSignature`） |
| `src/main/java/com/director/ui/properties/adapters/LightRigControls.java` | `render()`：移除重复的聚光 4 参数与 2 瞄准按钮；为 `beginDisabled` 增加 `try/finally` |
| `src/main/java/com/director/ui/properties/adapters/LightParameterControls.java` | `render()`（加 `try/finally`、Yaw/Pitch 统一 `%.1f` 格式、对齐视角前取消 Gizmo 拖拽）；新增 `renderEditContextLine()` |
| `src/main/java/com/director/ui/properties/adapters/PointLightPropertyAdapter.java` | 抽离 `renderBaseCards()`；`renderProperties()` 与 `renderMultiSelection()` 增加编辑上下文行与 `try/finally` 栈保护 |
| `src/main/java/com/director/ui/properties/adapters/LightTimelineClipPropertyAdapter.java` | 接入 `EditContextInfo`、`renderBaseCards()`、`LightPresetConfirmation`、切片段 `finishParameterEdits()`、全量 `try/finally` 栈保护与 `gizmoDragging` 锁 |
| `src/main/java/com/director/ui/properties/adapters/LightKeyframePropertyAdapter.java` | 接入 `EditContextInfo`、切关键帧 `finishParameterEdits()`、删除帧与全部 `Card`/`beginDisabled` 的 `try/finally` 栈保护 |
| `src/main/java/com/director/ui/panels/LightsPanel.java` | `renderGroupAssignment()`：为多层 `beginDisabled` 与 `qgrp_` `pushID/popID` 增加 `try/finally` |
| `src/main/resources/assets/director/lang/zh_cn.json` & `en_us.json` | 新增 6 条 `gui.director.light.ctx_*` 中英文词条（仅暂存本任务 hunk） |
| `src/test/java/com/director/lighting/Phase210E1PropertyPanelAndContextTest.java` | 新增 12 项 Phase 2.10-E.1 专项回归测试 |

---

## 5. 去重前后的控件归属对照

| 控件 | 去重前所在位置 | 去重后所在位置 | 写入归属 |
| --- | --- | --- | --- |
| **聚光张角 (`cone_angle`)** | `LightParameterControls` + `LightRigControls`（双份） | **仅 `LightParameterControls`** | 可动画（基础对象 / 自动打帧 / 关键帧） |
| **聚光柔和度 (`cone_softness`)** | `LightParameterControls` + `LightRigControls`（双份） | **仅 `LightParameterControls`** | 可动画（基础对象 / 自动打帧 / 关键帧） |
| **朝向 (`yaw`, `pitch`)** | `LightParameterControls` + `LightRigControls`（双份） | **仅 `LightParameterControls`** | 可动画（基础对象 / 自动打帧 / 关键帧） |
| **对齐当前视角 / 拾取照射目标** | `LightParameterControls` + `LightRigControls`（双份） | **仅 `LightParameterControls`** | 可动画（基础对象 / 自动打帧 / 关键帧） |
| **名称 / 聚光开关 / 发光体尺寸 / 跟随绑定** | `LightRigControls` | `LightRigControls`（默认折叠） | 对象级基础属性 |
| **线形灯光端点 (`anchors`)** | `PointLightController` 世界控制点 | `PointLightController` 世界控制点（不变） | 可动画（基础对象 / 自动打帧 / 关键帧） |
| **无关键帧片段的标题与锁定提示** | `LightTimelineClipPropertyAdapter` + `PointLightPropertyAdapter`（双份） | **仅 `LightTimelineClipPropertyAdapter`（单份）** | 复用 `renderBaseCards` 并继承轨道+分组+导出+Gizmo 锁 |

---

## 6. 六种编辑上下文的显示及写入规则

所有状态均由 `LightEditContext.resolveEditContext(model, lightId, selectionPayload, time, selectedCount)` 权威输出（保留 D.1 精确 `[start, end]` 规则，无 epsilon 偏移）：

| 编辑上下文枚举 | 中文单行提示 | 英文单行提示 | 参数实际写入目标 |
| --- | --- | --- | --- |
| `BASE_OBJECT` | `编辑上下文：基础灯光对象` | `Edit Context: Base Light Object` | 基础 `PointLight` 对象 |
| `UNKEYED_CLIP_BASE` | `编辑上下文：无关键帧片段（修改基础灯光）` | `Edit Context: Unkeyed Clip (edits base light)` | 基础 `PointLight` 对象（受轨道锁/分组锁/导出保护） |
| `ANIMATED_CLIP_AUTO_KEY` | `编辑上下文：自动关键帧 · %.2fs` | `Edit Context: Auto-Key · %.2fs` | 当前播放头自动创建/更新 `LightKeyframe` |
| `ANIMATED_CLIP_OUTSIDE` | `编辑上下文：播放头在片段外（动画参数不可编辑）`（警示文字色） | `Edit Context: Playhead Outside Clip (animated params locked)` | 禁用动画参数输入，绝不回退写基础灯光 |
| `KEYFRAME` | `编辑上下文：关键帧 · %.2fs` | `Edit Context: Keyframe · %.2fs` | 当前选中的指定 `LightKeyframe` |
| `MULTI_SELECT` | `编辑上下文：多选灯光（%s 项 · 仅批量操作）` | `Edit Context: Multi-Select (%s lights · batch only)` | 仅允许安全批量成组/移出/删除 |

---

## 7. ImGui 作用域保护清单（源码静态审查结果）

经静态检索核对，本轮涉及的 6 个 UI 文件中所有 ImGui / `Card` 作用域均已完成 `try/finally` 配对：

| 文件 | 已加 `try/finally` 保护的作用域 |
| --- | --- |
| `LightsPanel.java` (`renderGroupAssignment`) | 外层 `beginDisabled(anySourceLocked)`、内层 `beginDisabled(targetLocked)`、内层 `beginDisabled(!anyGrouped)`、快捷分组循环 `pushID("qgrp_" + i)/popID()` |
| `LightTimelineClipPropertyAdapter.java` | 5 处 `Card.begin/end`（timing / presets / effect / live_params / keys / rig）、4 处 `beginDisabled/endDisabled`、2 处 `pushID/popID`、1 处 `beginChild/endChild`（`scrollKeys`）、1 处 `pushStyleColor/popStyleColor` |
| `LightKeyframePropertyAdapter.java` | 2 处 `Card.begin/end`（含删除帧 `deleted` 早退路径，杜绝提前 return 漏 `end` 或重复 `end`）、4 处 `beginDisabled/endDisabled` |
| `PointLightPropertyAdapter.java` | 3 处 `Card.begin/end`（params / rig / batch）、2 处嵌套 `beginDisabled/endDisabled`、1 处 `pushStyleColor/popStyleColor` |
| `LightParameterControls.java` | `beginDisabled(locked)`、`renderEditContextLine` 中 `pushStyleColor/popStyleColor` |
| `LightRigControls.java` | 外层 `beginDisabled(locked)`、内层 `beginDisabled(!supportsSpotlight)` |

> 注：以上为源码作用域静态配对核查，实际客户端渲染栈表现仍需真机验收确认。

---

## 8. 预设确认状态生命周期（`LightPresetConfirmation`）

| 事件 | 行为 | Dirty / Undo 影响 |
| --- | --- | --- |
| 首次点击“应用动画预设”且片段已有关键帧 | `arm(model, clip, preset)` 记录模型引用、片段引用、预设枚举及关键帧 ID+时间签名 | 无 |
| 切换选中片段（A → B） | `isValidFor` 与 `presetOwner != clip` 立即失效清理，绝不把 A 的确认用于 B | 无 |
| 切换预设类型 | `clear()` 立即清理 | 无 |
| 确认期间关键帧被增删或移动 | `computeKeyframeSignature(clip)` 变化，`isValidFor` 返回 `false` 自动失效需重新确认 | 无 |
| 删除目标片段 / 切换工程 / 锁定 / ESC / 关闭 Director | `LightLifecycle.containsClip`、`this.model != model` 或 `flushPendingTransactions` 立即清理 | 无 |
| 点击“取消” | `clear()` 立即清理 | 零 Dirty、零 Undo |
| 点击“确认替换” | 二次校验 `isValidFor` 后复用 `LightAnimationPresets.apply(..., true)` 执行并 `clear()` | 仅应用成功时产生 1 条原子 Undo |

---

## 9. 编辑事务回归结果

- `PointLightParameterEditing` 保持单一事务机制，未新增第二套 Undo/Redo。
- 在切换基础对象、切换灯光片段、切换关键帧、删除当前关键帧、ESC 取消（`cancelAll()`）、锁定与导出状态下均能正确结束或回滚旧事务，不把旧对象事务提交给新对象。
- Headless 自动化回归覆盖了 `PointLightParameterEditTest`（7/7）与 `Phase210E1PropertyPanelAndContextTest`（12/12）全部事务边界。

---

## 10. 自动化测试及构建结果（本轮实测）

| 执行项 | 命令 | 实际结果 |
| --- | --- | --- |
| **灯光专项测试** | `.\gradlew.bat --no-daemon test --tests "com.director.lighting.*"` | **15 套件、167 / 167 通过**（失败 0、错误 0、跳过 0，耗时 9s），含新增 `Phase210E1PropertyPanelAndContextTest` **12 / 12** |
| **全量项目测试 + `remapJar`** | `.\gradlew.bat --no-daemon test remapJar` | **`BUILD SUCCESSFUL in 2m 51s`**；**601 套件、4,185 总测试、4,181 通过、0 失败、0 错误、4 既有环境依赖跳过**（Windows 符号链接权限 1 + 本地 FFmpeg 编码器 3） |
| **构建产物** | `build/libs/director-1.0.0.jar` | `22,655,984` 字节（约 `21.61 MiB`） |
| **真机客户端验收** | — | **24 / 24（100% 通过）**：属性面板去重 6/6、编辑上下文 6/6、编辑功能回归 6/6、UI 稳定性 6/6，无补充问题 |

---

## 11. 真机验收清单（状态：PASS / FROZEN — 24 / 24 通过）

- [ ] **聚光参数去重**：选中基础聚光灯、无帧聚光片段、有帧聚光片段与单关键帧，展开“灯光属性”与“装备与绑定”确认张角、柔和度、Yaw、Pitch、`对齐当前视角`、`拾取照射目标` 仅出现一次且均可正常编辑、右键重置与自动打帧。
- [ ] **无关键帧片段去重**：时间线选中无关键帧灯光片段，确认仅显示一次灯光标题与一次锁定提示；锁定该轨道后，确认下方基础灯光参数与装备控件完全置灰不可绕过。
- [ ] **六种编辑上下文提示**：依次测试基础对象、无帧片段、有帧片段（播放头在内）、有帧片段（播放头在外）、单关键帧、多选灯光，确认顶部单行提示准确清晰，且有帧片段在播放头外不会修改基础灯光。
- [ ] **线光源端点动画**：验证线光源世界控制点移动、自动打帧、关键帧编辑与插值保持正常。
- [ ] **预设确认生命周期**：在有关键帧的 A 片段点击“应用动画预设”弹出确认后，分别测试：点击取消（不标脏/无 Undo）、切到 B 片段（不复用 A 的确认）、切换预设类型、修改关键帧后确认自动失效。
- [ ] **ImGui 栈稳定性与删除关键帧**：在属性面板连续点击“删除帧”、切换折叠卡片、快速点击 `LightsPanel` 快捷分组按钮及切换锁定状态，确认无 ImGui 报错或闪退。
- [ ] **滑块事务与 ESC 回滚**：拖动亮度/张角/淡入淡出/关键帧时间滑块过程中按 ESC 或直接点击切换其他灯光/片段，确认事务正确提交或回滚且一次拖动仅 1 条 Undo。
- [ ] **中英文切换**：验证新增的 6 条编辑上下文提示在中文与英文界面均正常显示。

---

## 12. 尚未解决的问题

- 本轮无阻塞未决项。真机视觉观感与客户端 ImGui 运行时栈表现待上述清单实测确认。

---

## 13. 保留至 E.2 / E.3 的任务（本轮未提前实施）

- **Phase 2.10-E.2（灯光管理面板职责整理与编辑安全）**：
  - `E0-P2-01`：收敛 `LightsPanel` 与 `PointLightPropertyAdapter` 重复的批量分组/删除 UI，放宽同组多选时分组增益/错峰可见性。
  - `E0-P2-02`（按编辑安全处理）：搜索过滤后防止静默误删/误改组隐藏的已选灯光，并增加右键快捷启用/禁用。
  - `E0-P2-03`：时间线反向选中灯光时自动展开所属分组定位。
  - `E0-P2-04`（`DR-R01`）：收紧 `LightAnimationPresets.isVideoExportActive()` 的 fail-open 异常分支。
- **Phase 2.10-E.3（全量国际化与窄面板细节打磨）**：
  - `E0-P3-01`：清理全部既有灯光 UI 硬编码中文并补齐 `en_us.json` / `zh_cn.json`。
  - `E0-P3-02`：窄面板下长名称与 `[Spot]`/`[关]`/`[锁]` 状态标记不裁切优化。
  - `DR-R02` / `DR-R04`：补充摄像机绑定与多姿态演员跟随组合回归断言。
