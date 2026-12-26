# Phase 2.8-F.2 交付报告：演员创作效率优化

- **阶段**: Phase 2.8-F.2 — 演员创作效率优化（动作试用、声音搜索与试听、动作与道具握持联动）
- **基线提交**: `e89c5c79`（Phase 2.8-F.1-R2 独立提交）
- **状态**: 代码与自动化测试完成，等待代码审查（未进入 F.3）
- **禁止修改范围遵守情况**：未修改已冻结的容器建造拆除系统、B.3 渲染管线、视频导出主架构、工程快照主架构、骨骼动画运行时核心、群组运行时核心及世界状态恢复机制。

---

## 1. 实际修改文件清单

### 新增生产代码
- [`src/main/java/com/director/ui/actor/pose/ActorAnimationTryOnSession.java`](../../src/main/java/com/director/ui/actor/pose/ActorAnimationTryOnSession.java)（F2-01：非破坏性动作素材试用会话）
- [`src/main/java/com/director/actor/prop/SoundResourceSearchIndex.java`](../../src/main/java/com/director/actor/prop/SoundResourceSearchIndex.java)（F2-02：带缓存与重载刷新的声音资源搜索索引）
- [`src/main/java/com/director/ui/actor/sound/ActorSoundPreviewPlayer.java`](../../src/main/java/com/director/ui/actor/sound/ActorSoundPreviewPlayer.java)（F2-03：防叠加临时声音试听器）
- [`src/main/java/com/director/ui/actor/pose/ActorActionPropLinkage.java`](../../src/main/java/com/director/ui/actor/pose/ActorActionPropLinkage.java)（F2-04：只读动作与道具/握持联动分析器）

### 修改生产代码
- [`src/main/java/com/director/actor/runtime/ActorEditorOverrideProvider.java`](../../src/main/java/com/director/actor/runtime/ActorEditorOverrideProvider.java)：新增 `clearTransientPreviews()` 端口，保持运行时与 UI 依赖倒置。
- [`src/main/java/com/director/ui/actor/UiActorEditorOverrideProvider.java`](../../src/main/java/com/director/ui/actor/UiActorEditorOverrideProvider.java)：`boneDraft(...)` 接入 `ActorAnimationTryOnSession`；`clearTransientPreviews()` 统一清理动作试用与声音试听。
- [`src/main/java/com/director/actor/runtime/ActorRuntimeController.java`](../../src/main/java/com/director/actor/runtime/ActorRuntimeController.java)：退出 Director（`setEditorSessionActive(false)`）、开始导出（`setExportSessionActive(true, ...)`）及切换工程/世界（`bind(...)` 源变更）时自动调用 `clearTransientPreviews()`。
- [`src/main/java/com/director/client/DirectorClient.java`](../../src/main/java/com/director/client/DirectorClient.java)：注册客户端资源重载监听器，资源包重载时调用 `SoundResourceSearchIndex.getInstance().invalidate()`。
- [`src/main/java/com/director/ui/actor/pose/ActorAnimationAssetPanel.java`](../../src/main/java/com/director/ui/actor/pose/ActorAnimationAssetPanel.java)：接入「试用预览 / 停止试用」与「应用到当前出场」按钮（明确区分临时预览与正式应用），并展示当前持物摘要与「编辑道具 / 握持」直达入口。
- [`src/main/java/com/director/ui/properties/adapters/EntityActionClipPropertyAdapter.java`](../../src/main/java/com/director/ui/properties/adapters/EntityActionClipPropertyAdapter.java)：声音事件面板新增「试听 / 停止试听」按钮与默认折叠的「搜索声音资源」区块（每项支持独立 `[▶]` 试听与点击应用）。
- [`src/main/java/com/director/ui/properties/actor/ActorSpawnPresetPropertyUI.java`](../../src/main/java/com/director/ui/properties/actor/ActorSpawnPresetPropertyUI.java)：出场动作预设卡内嵌入紧凑持物摘要、只读握持提示与「编辑道具 / 握持」直达按钮。

### 本地化与测试
- [`src/main/resources/assets/director/lang/zh_cn.json`](../../src/main/resources/assets/director/lang/zh_cn.json)（新增 21 键，共 4,020 键）
- [`src/main/resources/assets/director/lang/en_us.json`](../../src/main/resources/assets/director/lang/en_us.json)（新增 21 键，共 4,020 键，差集为 0）
- [`src/test/java/com/director/ui/actor/Phase28F2CreativeEfficiencyTest.java`](../../src/test/java/com/director/ui/actor/Phase28F2CreativeEfficiencyTest.java)（新增 5 项核心行为回归测试）

---

## 2. 需求实现说明（F2-01 ～ F2-05）

| 编号 | 实现方式 | 隔离与边界保证 |
|---|---|---|
| **F2-01 动作素材试用** | `ActorAnimationTryOnSession` 复用现有 `AnimationAsset.sampleScaled` / `AnimationDataSampler.sampleRig` 与 `ActorAnimationDraftView`，通过 `ActorEditorOverrides.boneDraft(...)` 接入 `ActorRuntimeController`，不新建第二套骨骼动画运行时。 | 不修改 `TimelineModel`、不创建片段、不产生 Dirty 或 Undo；正式播放、拖动、导出及 `TimelineSamplingContext.EXPORT` 期间恒返回 `null`；切换演员/工程/退出 Director/开始导出自动清理。 |
| **F2-02 声音资源搜索** | `SoundResourceSearchIndex` 合并原版 `Registries.SOUND_EVENT` 与客户端 `SoundManager.getKeys()`（覆盖已加载资源包），按完整 ID、命名空间及多关键字排序检索，并缓存排序目录与最近查询结果（避免每帧遍历注册表）。 | 通过 `DirectorClient` 注册 Fabric `SimpleSynchronousResourceReloadListener` 在资源重载时自动 `invalidate()` 刷新缓存；绝不因资源暂时缺失而删除或替换已有 `soundId`。 |
| **F2-03 声音试听** | `ActorSoundPreviewPlayer` 使用事件当前 `volume` 与 `pitch` 播放单实例预览音效；连续试听前强制先停止上一次预览实例（永不无限叠加），且仅停止自身预览句柄，不干扰其他正常音效。 | 不创建片段、不移动播放头、不产生 Undo 或 Dirty；导出期间或非 `PREVIEW` 采样上下文拒绝播放；切换选中、切档、退出 Director、开始导出自动停止。 |
| **F2-04 动作与道具握持联动** | `ActorActionPropLinkage` 复用 `ActorPropTimelineSampler.heldAt(...)` 读取播放头处真实持物与双手握持 IK 状态，在出场预设面板和动画资产库中展示当前持物、只读冲突/融合提示与「编辑道具 / 握持」一键跳转。 | 严格只读：绝不自动覆盖用户已有握持参数、不修改其他动作片段、不重写骨骼/IK 求解器。 |
| **F2-05 UI 精简** | 全部嵌入现有面板与面包屑体系，未新增独立窗口；临时预览（「试用预览」「试听」）与正式应用（「应用到当前出场」「点击选中应用」）视觉与文案明确区分；声音搜索区默认折叠；中英文 4,020 键严格对齐。 | — |

---

## 3. 自动化测试真实统计

- **命令**：`.\gradlew.bat test build --rerun-tasks`
- **构建结果**：`BUILD SUCCESSFUL in 2m 53s`
- **全量测试统计**（来自 `build/test-results/test/*.xml`）：560 个测试套件，共 **3,842** 项测试，通过 **3,838**，失败 **0**，错误 **0**，跳过 **4**（既有外部环境依赖跳过）。
- **新增 F.2 行为回归测试**（[`Phase28F2CreativeEfficiencyTest.java`](../../src/test/java/com/director/ui/actor/Phase28F2CreativeEfficiencyTest.java)）：
  1. `actionTryOnProducesLiveRigPoseWithoutDirtyingModelOrCreatingClips`
  2. `lifecycleExitExportAndProjectSwitchClearGlobalTransientPreviews`
  3. `soundSearchIndexCachesCatalogSupportsKeywordsAndRefreshesOnReload`
  4. `soundPreviewDoesNotStackRespectsVolumePitchAndIsolatesFromTimelineAndExport`
  5. `actionPropLinkageReportsAdvisoriesWithoutMutatingUserGripParams`

---

## 4. 未解决问题与 `MANUAL_REQUIRED` 真机验收清单

本轮无已知代码阻塞问题；所有涉及游戏内实时渲染、音频输出与 ImGui 交互体验的验收项均保留为 `MANUAL_REQUIRED`：

1. **动作素材试用（`MANUAL_REQUIRED`）**：在演员动画库中选中任意人形动作，点击「试用预览」确认 3D 视口中演员实时循环播放该动作且时间线无变更；点击「停止试用」恢复原姿态；点击「应用到当前出场」正式绑定并验证 `Ctrl+Z` 可撤销。
2. **声音资源搜索与重载（`MANUAL_REQUIRED`）**：展开声音事件「搜索声音资源」，输入关键字（如 `stone`、`anvil`）或资源包命名空间过滤，验证滚动流畅无卡顿；按 `F3+T` 重载资源包后确认新资源可被搜出。
3. **声音试听（`MANUAL_REQUIRED`）**：调节音量与音调后连续快速点击「试听」或搜索列表 `[▶]`，确认声音按当前参数播放且不重叠爆音；切换工程、关闭 Director 或启动视频导出时立即停止，且导出成片中不混入试听音。
4. **动作与道具握持联动（`MANUAL_REQUIRED`）**：在演员装备单手铁镐并选择挖矿/施工动作时，确认出场预设卡显示当前持物与单手/双手提示；点击「编辑道具 / 握持」直接跳至道具属性面板；开启双手握持 IK 后确认原握持参数未被覆盖。
5. **F.1 / F.1-R1 / F.1-R2 既有真机验收项（`MANUAL_REQUIRED`）**：保留待集中真机验收。
