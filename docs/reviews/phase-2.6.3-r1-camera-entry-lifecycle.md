# Phase 2.6.3-R1 — 相机入口来源、采样权限与缓存生命周期

## 1. 审查基线

| 项 | 值 |
|----|----|
| 任务书基线 | `1069c9beaa65d9521f2fc80b0d088543bae8806c` |
| 核心修复基线 | `6fbcf986746a01dd6b9d2af71c63c7b5301c9922` |
| 本轮范围 | DIR-027-R01…R05；**不**进入 2.6.4；不改时钟/循环预算/演员路径/鼠标 |
| 构建 | `.\gradlew.bat test build` → **BUILD SUCCESSFUL** |

## 2. 根因与处理

| ID | 根因 | 处理 |
|----|------|------|
| **R01** | `updateOwnerAndSample` 只在 scrub/preview 时 `setAllowRuntimeSeed(false)`，恢复播放时若 `CameraCut` 未变，`ensureCameraDataBuilt` 提前返回，权限 sticky false | 每帧按模式推导：`playing && !scrubbing && !cut.scheduled()` |
| **R02** | `entries`/`entrySeed` 不区分来源；关 runtime 后仍可读历史玩家入口；前序 RUNTIME 会被当成确定性 | `EntrySource {DETERMINISTIC, RUNTIME}`；关权限时一次性丢弃 RUNTIME 缓存并强制 re-enter |
| **R03** | `sampleSnapshot` 在同轨道时传递可能为 RUNTIME 的 `entrySeed` | 仅传递 `DETERMINISTIC` seed；显式 4 参 seed 视为切镜确定性入口 |
| **R04** | 旧测试用多个新 sampler，盖不住同实例模式切换 | 新增 `CameraEntryLifecycleRegressionTest`（含 `TimelineCameraController`） |
| **R05** | 窗口断言≠消费者断言 | 新增 `EventConsumerIsolationRegressionTest`（ActorRuntime + 编排门控） |

## 3. 采样权限状态表

| 模式 | `allowRuntimeSeed` |
|------|-------------------|
| 实时播放（非 scheduled cut） | **true** |
| Scrubbing | false |
| 静态 Preview（未播放） | false |
| Scheduled / 切镜链 | false（`setScheduledEntry`） |
| Export `applySampleForExport` | false |
| Take / 导出中（controller 早退） | 不采样预览路径 |

权限变化仅在 `true↔false` 转换时失效 RUNTIME 缓存，**无**每帧清空。

## 4. 入口来源与缓存失效

| 来源 | 标记 | Scrub/Preview/Snapshot/Export | 实时播放 |
|------|------|-------------------------------|----------|
| 片段明确入口 / 关键帧 / 确定性前序 | DETERMINISTIC | 允许 | 允许 |
| 确定性切镜 `scheduledSeed` | DETERMINISTIC | 允许 | 允许 |
| `CameraRuntime` 当前样本 | RUNTIME | **禁止**（缓存一并丢弃） | 按产品允许 |
| `getCurrentSample()==null` | — | — | 不发明 EMPTY |

前序片段若自身为 RUNTIME，后续 `EnterCache.source` 继承 RUNTIME，关权限后不可 scrub 冒充确定性。

`PathClip.onEnter` 污染：关 RUNTIME 时 `lastActivePathClip=null`，迫使重新解析；无确定性入口则返回 empty，不再沿用上次玩家对齐位姿。

## 5. 测试

**修改前会失败（逻辑）**
- 同 sampler：Play→Scrub 后仍可读 RUNTIME `entrySeed` / 权限不恢复
- Play 后 Snapshot 继承玩家入口

**修改后通过**
- `CameraEntryLifecycleRegressionTest`
- `EventConsumerIsolationRegressionTest`
- 既有 `CameraPathSeekDeterminismTest` / `CameraSystemRegressionTest.restartingRelativeDolly…`

## 6. 实际消费者验证（R05）

| 消费者 | 结果 |
|--------|------|
| ActorRuntime + loop 窗口 | loop-head 触发 In 侧动作一次；后续普通窗口不重复 |
| Orchestrator 暂停 scrub | 不调用 playing 前进，无 playback window |
| Seek 后播放 | revision 重新武装边界 cue |
| WeatherEventController | 仍要求 `isPlaying` + 正向短 dt（门控保留；无世界时无法真机触雷） |

## 7. 保留的相对相机语义

- 顺序播放、无关键帧的相对 Dolly/Crane 仍可对齐当前相机（含显式 EMPTY）
- Scrub / Snapshot / Export / Scheduled 不得使用该回退
- 不静默改工程序列化；不引入平行相机运行时

## 8. 性能影响

- 每帧一次布尔推导 + 相等则早退的 `setAllowRuntimeSeed`
- 仅模式切换时 `removeIf` RUNTIME 条目；无全局每帧 `resetPathState`

## 9. 附带编译修复

`SelectionHistoryPanel` 使用了当前 ImGui 绑定不存在的 `tableSetColumnEnabled` / `AllowOverlap`，阻断整仓编译。改为 `DefaultHide` 列标志 + `SpanAllColumns`，**不**改变历史面板产品意图。

## 10. 真机清单

- [ ] Play → 拖动 → 再 Play：相对 Dolly 重新对齐当前视角
- [ ] 同上路径下 Snapshot / 导出与冷启动一致（无玩家位姿）
- [ ] 切镜 scheduled 工程 Snapshot 仍衔接前序
- [ ] 循环跨越 Out：动作/音效不双响
- [ ] 快速拖动不触发雷电风暴

## 11. CI 与最终 SHA

| 项 | 值 |
|----|----|
| 本地 | `.\gradlew.bat test build` → **BUILD SUCCESSFUL** |
| 最终 commit SHA | `227a18744db3633f1f337c56b50ae6c450907161` |
