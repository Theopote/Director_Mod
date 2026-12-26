# Actor F — Creative UX Backlog

**Source:** Phase 2.8-D.R 综合演出与回归过程中的创作摩擦记录。  
**原则：** 以完整创作流程为中心；不提前大规模 UI 改版；阻塞演出的交互才在 F 前热修（D.R 已尽量避免）。

优先级：P0 阻塞创作闭环 · P1 高频摩擦 · P2 体验打磨 · P3 远期。

---

## 创作流程主线（F 应对齐）

1. 建工程 → 创建/放置演员  
2. 出场 / 离场时间 → 路径或站位  
3. 动作 / 预设 → 注视 / 道具 / 声音  
4. 双人关系或群组  
5. 预览 Seek/Play → 导出  

F 应减少「为完成一条主线必须切换的面板次数」与「同一意图的重复入口」。

---

## Backlog

| ID | 优先级 | 问题 | 建议方向 | 非目标 |
|---|---|---|---|---|
| F-UX-01 | P1 | 创建演员后，动作/路径/注视/道具入口分散，新手难形成闭环 | 属性面板按「当前出场」给短清单式下一步；或放置成功后轻量引导 | 新 Dockspace / Actor Studio |
| F-UX-02 | P1 | 二次出场需重新挂道具，规则正确但面板无提示「本出场无持物」 | 出场上下文提示 / 空状态说明 | 自动继承跨出场道具 |
| F-UX-03 | P1 | 关系 FOLLOW 覆盖自身 Route 时，用户可能仍以为路径在驱动 | 根控制归因已有；强化可见反馈（已 RELATION） | 重写路径系统 |
| F-UX-04 | P2 | LookAt 世界坐标曾需手输；已有拾取按钮，仍可加强准星反馈 | 拾取中准星/高亮与 Orbit 一致 | 改注视求值 |
| F-UX-05 | P2 | Create Actor 弹窗已修宽；其它 AlwaysAutoResize 中文弹窗仍可能挤 | 按同一模式逐个修编辑名/删除等 | 全局 ImGui 主题重做 |
| F-UX-06 | P2 | 群组与单演员编辑切换后，选中上下文不够醒目 | 面包屑 / 选中高亮强化（UX 既有方向） | 新关系编辑器 |
| F-UX-07 | P2 | 工具（放置 / 拾取 / 路径点）切换缺少统一状态条 | 状态条显示当前工具与 Esc 取消 | 新工具框架 |
| F-UX-08 | P1 | 片段创建后选中有时不符合预期（历史痛点） | 审计 create/paint 后的 selectItem | 第二套选择模型 |
| F-UX-09 | P2 | 参数名偏技术（bodyShare、envelope） | 导演向文案 + 短说明 | 改数据结构 |
| F-UX-10 | P3 | MIRROR / PASS_OBJECT 禁用项仍可能被问到 | 保持禁用 + 文档说明「为何不做」 | 强行开发未完成关系 |
| F-UX-11 | P1 | 长演出多道具时预览卡顿风险（D.R 已测） | G 阶段 Replay 缓存；F 仅提示「事件过多」 | F 内做性能架构 |
| F-UX-12 | P2 | Camera Follow + 看摄像机组合缺少创作向说明 | 短文档 / 面板提示「依赖演出摄像机切片」 | 重写摄像机核心 |

---

## D.R 已处理、F 勿重复开工

- 相邻 Spawn 道具边界归属（所有者身份）  
- FOLLOW 关系速度 / 距离步态归因  
- 放置预览交接方向（先真机回归，勿再改除非清单失败）  
- 常规注视功能（真机 6/6，冻结）

---

## F 阶段建议范围

**做：** 创作闭环导引、上下文提示、选中一致性、文案、少量阻塞级交互。  
**不做：** 行为树、寻路、新 IK、道具交接、镜像动作、新关系编辑器、第二套运行时、全局 UI 重设计。


---

## Phase 2.8-F.1 状态回写

| ID | 原状态 | F.1 后状态 | 说明 |
|---|---|---|---|
| F-UX-01 | 待处理 | **已闭环（F.1-B）** | `EntitySpawnClipPropertyAdapter` 新增「演出内容」6 类创作导航卡（路径/动作/注视/道具/声音/关系） |
| F-UX-06 | 待处理 | **已闭环（F.1-A）** | `EntitySpawnClipPropertyAdapter`（含子区间）与 `EntityActionClipPropertyAdapter` 统一接入顶部 `ActorPropertyBreadcrumb` |
| F-UX-08 | 待处理 | **已闭环（F.1-F）** | 所有从出场中心/轨道创建的片段均精确选中新对象并弹出 `InlineNotice` 反馈，失败不改选区、不留空片段 |
| F-UX-10 | 待处理 | **已闭环（D.R 后）** | `MIRROR` 与 `PASS_OBJECT` 已在生产实现（含镜像平面、姿态镜像、双轨道具交接生成器） |
| F-SND-NEW | 新增 P1 | **已闭环（F.1-C）** | 新增独立声音事件（`PLAY_SOUND`）创建入口、常用音效预设、触发时间/音量/音调编辑及导出一致验证 |
| F-GRIP-NEW | 新增 P1 | **已闭环（F.1-D）** | `ActorGripControls` 增加非双手槽位上下文提示，并补齐快速上手文档说明 |
| F-UX-02/03/04/05/07/09/11/12 | 待处理 | 留待 F.2 / F.3 | 按路线图分阶段推进，不在 F.1 扩大修改面 |

---

## Phase 2.8-F.2 / F.2-R / F.3 状态回写

| ID | 原状态 | F.3 后状态 | 说明 |
|---|---|---|---|
| F-UX-02 | 待处理 | **已闭环（F.3 Task 01）** | 新增 `ActorSpawnContextSummary`，在出场「演出内容」区显示多出场序号、本次出场道具空态、其他出场道具提示与播放头实时持物，不自动继承跨出场道具 |
| F-UX-03 | 待处理 | **已闭环（F.3 Task 02）** | 新增 `ActorControlAttribution.rootControlSummary`，在出场属性面板直接读取已捕获的 `ActorPoseFeedback` 展示当前位置控制来源；`RELATION` 覆盖自身路径时明确提示并说明不删除原路径 |
| F-UX-04 | 待处理 | **已闭环（F.3 Task 03）** | `EntityLookAtClipPropertyAdapter` 拾取状态接入 `ActorWorldToolStatus` 与 `ActorAnimationEditingLifecycle.cancelTransientWork()`，底部状态栏实时显示拾取提示与 Esc 取消 |
| F-UX-05 | 待处理 | **已闭环（F.3 Task 05）** | 为 `ActorSelectorPanel`、`ActorPathLibraryPanel`、`ActorProjectPropertyAdapter`、`ActorAnimationAssetPanel` 的 `AlwaysAutoResize` 中文弹窗统一补充最小/最大宽度约束 |
| F-UX-07 | 待处理 | **已闭环（F.3 Task 03）** | 新增只读 `ActorWorldToolStatus` 接入 `StatusBarPanel`，统一展示放置演员、拾取注视、路径绘制/编辑、骨骼姿态工具的真实按键与 Esc 取消提示，播放/导出期间自动隐藏 |
| F-UX-09 | 待处理 | **已核实（既有已达标）** | 核实 `zh_cn.json` 中 `bodyShare` 已译为「身体分担」、`envelope_hint` 已给出导演向说明，无需重复改动 |
| F-UX-11 | 待处理 | **按路线留待 G 阶段** | 长演出多道具预览缓存优化按路线图归属 G 阶段，F.3 不做性能架构重构 |
| F-UX-12 | 待处理 | **已闭环（F.3 Task 05）** | `EntityLookAtClipPropertyAdapter` 在「注视摄像机」模式下新增组合提示，说明优先追踪时间线摄像机片段（含跟随/环绕镜头） |
| F3-RIG-COMPAT | 新增 P1 | **已闭环（F.3 Task 04）** | `ActorRigCompatibility` 新增 `CompatibilityLevel`（`DIRECT_EDITABLE` / `PLAYBACK_MAPPED` / `INCOMPATIBLE`）与 `diagnoseTypeChange()`，动画列表清晰标注可编辑/跨骨架可播放/不兼容，类型切换失败指出阻塞动画及非破坏性建议 |
| F3-LIFECYCLE | 新增 P1 | **已闭环（F.3 Task 06）** | `ActorAnimationEditingLifecycle.cancelTransientWork()` 统一纳入 LookAt 世界拾取、动画试穿与声音试听清理，并由 `TimelineModel.setPlaying(true)`、`UiActorEditorOverrideProvider.clearTransientPreviews()`、`ActorSelectionHub` 与 `ToolRegistry` 统一触发 |
