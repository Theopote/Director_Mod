# Director_Mod — Phase 2.8-G.3.5 演员系统最终冻结报告

> **阶段**：Phase 2.8-G.3.5 — 演员系统最终审查、技术归档与正式冻结  
> **日期**：2026-12-27  
> **正式冻结代码基线**：`ed7c45761c9fcc1ad964f29741ea8cfc878e3dca`  
> **冻结结论**：**`PASS / FROZEN`**（已完成 7/7 最终补充真机验收与审查方确认，正式冻结）

---

## 1. 项目及阶段背景

Phase 2.8 围绕 Director 演员系统完成了从基础架构、生命周期治理、工程资产隔离、骨骼姿态与动作素材、路径与多演员关系、道具与声音事件、创作交互与组级子片段，到大规模性能优化、完整创作工作流与拖拽放置修复的全部开发与验收闭环。

本阶段（G.3.5）不新增功能、不实施架构重构，聚焦最终代码安全审查、历史阶段归档、技术架构与用户手册补齐、全量构建验证及冻结基线确认。

---

## 2. 最终审查基线

- **仓库**：`Theopote/Director_Mod`（`main` 分支）
- **正式冻结代码基线**：`ed7c45761c9fcc1ad964f29741ea8cfc878e3dca`
- **G.3.5 开始前基线 HEAD**：`8c6346118ed934c34f7afed58b46720664c37f25`
- **G.3.4-R1 验收基线**：`8ed677f76d3bd02e402c843a14eb71b51f59e024`
- **两基线之间的增量变更**：
  1. `8c634611`：演员组锁定保护加固（禁止已锁定演员组执行解组、改编队/名称、增删/重排/克隆成员及时间线 `Delete` 误触，属性面板新增只读提示与一键解锁按钮）；
  2. 本轮 G.3.5-B.2 极小安全加固：[ActorPlacementEditing.java](file:///d:/development/DC/director/src/main/java/com/director/ui/actor/placement/ActorPlacementEditing.java) `placeBatch()` Redo 时校验目标轨道仍存在于当前 `TimelineModel`，且将 `appliedOps.add(op)` 提前至单步写入前以确保任意单步中途异常均可 100% 原子回滚。

---

## 3. Phase 2.8 阶段索引（历史真实归档）

| 阶段 | 开发目标 | 核心实现 | 相关报告 / Commit | 自动化测试 | 真机验收结果 | 遗留事项 | 最终状态 |
|---|---|---|---|---|---|---|---|
| **A / B / B-R1** | 演员架构审计与运行时所有权/生命周期治理 | `ActorRuntimeController`、`ActorTrackOwnership`、世界切换清理 | `PHASE_2_8_A_*`、`PHASE_2_8_B_*` | 全量通过 | 已验收 | 无阻塞项 | `PASS / FROZEN` |
| **C.0 – C.2.4** | 演员资产工程隔离、路径持久化与项目资产快照 | `ActorRegistryPersistence`、`ActorPathLibrary`、工程资产快照 | `PHASE_2_8_C*` | 全量通过（含 1 项 Windows symlink skip） | 已验收 | 无阻塞项 | `PASS / FROZEN` |
| **D.0 – D.R** | 姿态合成、动作预设、LookAt、道具事件、多演员协同 | `RigPoseComposer`、`ActorPropRuntime`、`ActorRelationClip` | `PHASE_2_8_D*` | 全量通过 | 44/47（3 项待确认并入 F 阶段） | 握持/组合/声音入口已并入 F | `PASS / FROZEN` |
| **E.0 – E.R** | 演员路径编辑、运动采样与自然步伐驱动 | `ActorRouteClip`、`ActorSurfaceFollowEvaluator` | `PHASE_2_8_E*` | 全量通过 | 已验收 | 无阻塞项 | `PASS / FROZEN` |
| **UX0 – UXR** | 演员面板信息架构、放置与属性面板交互 | `ActorProjectPropertyAdapter`、`ActorSelectionHub` | `PHASE_2_8_UX*` | 全量通过 | 已验收 | 创作体验项并入 F | `PASS / FROZEN` |
| **F.1 – F.3** | 面向创作的工作流、上下文属性面板、跨骨架试穿、声音事件与工具状态栏 | `ActorAnimationTryOnSession`、`ActorRigCompatibility`、六类演出导航卡 | `PHASE_2_8_F*`、`b5b60c3` | 3,855 项（通过 3,851） | 基本通过 | 性能项留待 G 阶段 | `PASS / FROZEN` |
| **G.1** | 性能审计、指标埋点与 S/M/L/XL 压测基线 | `ActorPerformanceMetrics`、压测夹具 | `PHASE_2_8_G1_*`、`f176194` | 3,864 项（通过 3,860） | 基本通过 | 三大瓶颈转入 G.2 | `PASS / FROZEN` |
| **G.2.1** | 道具时间线增量重放与稀疏检查点优化 | `ActorPropTimelineSampler`（1000 事件耗时降 99.1%） | `PHASE_2_8_G21_*`、`ede62f9` | 3,872 项（通过 3,868） | 已验收 | 无阻塞项 | `PASS / FROZEN` |
| **G.2.2** | 精确缓存失效与跨演员传递依赖签名 | `ActorCacheDependencies`（无关演员 0% 失效） | `PHASE_2_8_G22_*`、`12a0c18` | 3,879 项（通过 3,875） | 基本通过 | 观察项记录 | `PASS / FROZEN` |
| **G.2.3** | 道具视觉脏检查与 DisplayEntity 生命周期复用 | `ActorPropPreviewVisual`、实时调参无闪烁 | `PHASE_2_8_G23_*`、`a57343a`、`64ff31f` | 全量通过 | **17/17（100%）** | 无 | `PASS / FROZEN` |
| **G.3.1** | 演员组编辑安全、删除确认、锁定保护与快捷键作用域 | `ActorGroupTimelineFolders`、`ActorProjectEditing` | `phase-2.8-g.3.1-*`、`396c709` | 3,895 项（通过 3,891） | **15/15（100%）** | 后续姿态回归移交 G.3.2 | `PASS / FROZEN` |
| **G.3.2** | 真实演出渲染与编辑辅助渲染边界、Iris 兼容 | `PlayerJointSeam` 导出保留、Iris 管线诊断 | `phase-2.8-g.3.2-*`、`1420b13` | 3,901 项（通过 3,897） | **24/24（100%）** | 导出异常测试在 G.3.3 补齐 | `PASS / FROZEN` |
| **G.3.3** | 多演员多轨道综合性能回归与 O(1) 控制权查表 | `ActorRuntimeController` 帧内查表、`CustomModelPreviewRenderer` 脏检查 | `phase-2.8-g.3.3-*`、`59c3c43` | 3,906 项（通过 3,902） | 22/25（64 演员 59–60 FPS；3 关系项移交 R1） | 3 关系项在 R1/G.3.4 补齐 | `PASS / FROZEN` |
| **G.3.3-R1** | 演员关系验证、Undo 轨道索引精确恢复与成员移除安全 | `removeMemberAndTimelineTracks`、`insertTrack` | `phase-2.8-g.3.3-r1-*`、`3557e13` | 3,918 项（通过 3,914） | 13/15（0 失败，2 未测） | 2 项已在 G.3.4 补齐通过 | `PASS / FROZEN` |
| **G.3.4** | 组级子片段继承与局部覆盖、三大完整创作场景验证 | `ActorGroup.groupClips`、`ActorGroupClipInheritance`、`Phase28G34ActorCreativeWorkflowTest` | `phase-2.8-g.3.4-*`、`6d3b333`、`005827f` | 3,942 项（通过 3,938） | **27/28**（1 项失败：拖拽放置） | 拖拽放置转入 G.3.4-R1 | `PASS`（R1 闭环） |
| **G.3.4-R1** | 演员面板拖拽至世界放置修复与原子批量提交 | `isPointerOverDirectorPanels`、`placeBatch`、独立圆环渲染 | `phase-2.8-g.3.4-r1-*`、`8ed677f` | 3,948 项（通过 3,944） | **18/18（100%）** | 无 | `PASS / FROZEN` |
| **G.3.5** | 最终安全审查、架构文档、用户手册、最终全量构建与冻结归档 | 锁定保护验证、`placeBatch` 异常回滚加固、完整文档体系 | 本报告、`ed7c457` | **3,949 项（通过 3,945）** | **7/7（100%）** | 仅 P2/P3 非阻塞项 | **`PASS / FROZEN`** |

---

## 4. 演员系统最终功能清单

- **演员库与外观**：多类型演员、Player Classic/Slim、皮肤、自定义骨架与方块拼接模型、名称标签显隐控制、全局与项目动作包隔离。
- **群体与编队**：演员组、`FREE/LINE/CIRCLE/GRID/FOLLOW_LEADER` 编队、批量新建、模板克隆扩编、已放置组新增成员自动落位、列表/卡片双视图、组级关键帧与 Gizmo 质心编辑。
- **组级演出与成员覆盖**：单一数据源 `ActorGroup.groupClips`（路径 / 注视 / 动作 / 道具 / 关系）、按通道正交与按时间窗口成员局部覆盖、多组共享成员 UUID 确定性裁决。
- **运动、骨骼与互动**：共享路径库、沿实体方块表面贴合、骨骼关键帧与动作试穿/跨人形重定向、道具附着/切换/卸下/投掷与双手握持、独立声音事件、`LOOK_AT`、`FOLLOW` 多层链等关系约束。
- **高效编辑与输出**：时间线 CAD 方向性框选与多选拖动、演员面板框选与拖入 3D 世界原子批量放置、完整锁定/静音保护、原子 Undo/Redo、Vanilla / Sodium / Sodium + Iris + BSL 实时预览与无辅助残留视频导出。

---

## 5. 已完成真机验收汇总

- **G.2.3 道具渲染与生命周期**：17 / 17（100%）
- **G.3.1 演员组编辑与删除安全**：15 / 15（100%）
- **G.3.2 真实渲染与编辑辅助边界**：24 / 24（100%）
- **G.3.3 性能压测**：1 / 8 / 32 / 64 演员实测 59–60 FPS（暂停、播放、拖动均稳定）
- **G.3.3-R1 + G.3.4 完整创作工作流**：27 / 28 通过（含 G.3.3-R1 遗留 2 项及三大完整场景）
- **G.3.4-R1 演员拖拽至世界放置**：18 / 18（100%），关闭 G.3.4 唯一失败项
- **G.3.5 最终补充真机验收（7 / 7，通过率 100%）**：
  - [x] 锁定演员组后无法解组或删除
  - [x] 锁定后无法增删成员及修改编队
  - [x] 锁定不影响演员正常播放及显示
  - [x] 解锁后所有正常编辑功能恢复
  - [x] 从演员组列表直接拖拽整组至世界正常
  - [x] 原有路径绘制、灯光放置及右键取消正常
  - [x] 连续打开和关闭 Director 后无异常

---

## 6. 已关闭关键缺陷

- `FREE` / `FOLLOW_LEADER` 组级路径重叠缩成单演员（`005827f`）；
- 组级子片段因重复前置拦截无法缩放宽度（`005827f`）；
- 演员面板拖拽放置 4 项根因（活动控件锁死 UI 判定、`create()` 误用、圆环受 Gizmo 门控、面板更新依赖）（`8ed677f`）；
- 锁定演员组后仍可解组/改编队/增删成员（`8c634611`）；
- `placeBatch()` Redo 目标轨道存在性校验与单步中途异常原子回滚（本轮 G.3.5-B.2）。

---

## 7. 最新提交安全审查结论（G.3.5-B）

- **B.1 演员组锁定保护（`8c634611`）**：核对 `ActorProjectEditing`、`ActorGroupPropertyAdapter`、`ActorGroupTimelineFolders`、`ActorGroupSubClipService`、`ActorGroupTimelineCommandService`，UI 禁用状态与命令层 `requireGroupUnlocked()`（含 Redo 二次校验）完全一致，无绕过路径。
- **B.2 拖拽放置事务（`8ed677f` + 本轮加固）**：`placeBatch()` 已在写入前记录 `appliedOps` 并在 Redo 前校验目标轨道仍属当前工程，异常时零残留孤立轨道/片段/wrapper；拖拽释放/取消后屏蔽同帧世界 Gizmo 交互。
- **B.3 组级演出数据**：继承/覆盖规则、多组 UUID 确定性裁决、`GroupCacheKey` 结构化缓存键、道具槽位与音效隔离、组级路径终点保持及持久化往返均与 G.3.4 规范完全一致。

---

## 8. 技术架构文档与用户操作手册

- 技术架构文档：[docs/architecture/actor-system.md](file:///d:/development/DC/director/docs/architecture/actor-system.md)（含 Mermaid 架构图与运行时调用链、数据模型、缓存性能、渲染边界与状态恢复）。
- 中文用户操作手册：[docs/user-guide/actor-system.md](file:///d:/development/DC/director/docs/user-guide/actor-system.md)（面向创作者的 20 步完整指南、易混淆概念对比、三大案例流程与故障排查）。
- 已知限制清单：[docs/reviews/actor-system-known-limitations.md](file:///d:/development/DC/director/docs/reviews/actor-system-known-limitations.md)。

---

## 9. 最终自动化测试与全量构建结果（G.3.5-E）

- **构建命令**：`.\gradlew.bat --no-daemon test build --rerun-tasks`
- **构建结果**：`BUILD SUCCESSFUL in 2m 39s`（9/9 任务完整重新执行）
- **环境信息**：
  - Java：`OpenJDK 25.0.4.1 LTS (Temurin)`
  - Gradle：`9.9.4`
  - Minecraft：`1.21.10` / Yarn `1.21.10+build.3`
  - Fabric Loader：`0.18.4` / Fabric API：`0.138.4+1.21.10` / Fabric Loom：`1.14.10`
- **测试统计**：
  - 测试套件：`577`
  - 测试总数：`3,949`
  - 通过：`3,945`
  - 失败：`0`
  - 错误：`0`
  - 跳过：`4`（全部为既有环境依赖跳过，无新增跳过）
- **4 项既有跳过测试原因逐项说明**：
  1. `Phase28C24FinalSealTest.t02_sharedModelTexturePathSecurityRefusesArchive()`：Windows 非管理员环境无法创建文件系统符号链接，按 `Assumptions` 自动跳过（标记 `MANUAL_REQUIRED`）。
  2. `FFmpegVideoEncoderIntegrationTest.actualH264AacRoundTripPreservesFrameCountPadsAudioAndWritesFaststartMetadata()`：需本机 PATH 提供真实 `ffmpeg` 可执行文件，无外部二进制时跳过。
  3. `FFmpegVideoEncoderIntegrationTest.webmRetainsActualAlphaWhenDecodedWithLibvpx()`：同上，需本机 `ffmpeg`（含 `libvpx`）。
  4. `FFmpegVideoEncoderIntegrationTest.sixtyFpsOutputKeepsEveryFrameWhenInputArrivesAtFortyFps()`：同上，需本机 `ffmpeg`。
- **实际构建产物**：
  - `build/libs/director-1.0.0.jar`（`22,412,625` bytes）
  - `build/libs/director-1.0.0-sources.jar`（`11,377,445` bytes）

---

## 10. 已知限制与后续修改边界

- 详见 [actor-system-known-limitations.md](file:///d:/development/DC/director/docs/reviews/actor-system-known-limitations.md)：**0 项 P0，0 项 P1**，仅保留 4 项 P2 观察项与 4 项 P3 未来扩展边界。
- **冻结后修改边界**：
  - 冻结的演员运行时、骨骼合成、组级继承、缓存失效、道具渲染、拖拽放置与持久化链路，后续仅允许针对**可复现 P0/P1 缺陷**进行最小范围定向修复并补充回归测试；
  - 禁止在未开立新阶段前对演员系统进行无需求驱动的重构或功能扩张。

---

## 11. 最终冻结建议

综合全部冻结条件核验：
- 无已确认 P0：✅
- 无影响核心创作的未解决 P1：✅
- 全量 `--rerun-tasks` 构建通过（3,949 项测试，0 失败 / 0 错误）：✅
- 既有真机验收阻塞项全部关闭：✅
- 最新提交（`8c634611` 与 G.3.5-B.2）具备完整测试覆盖与安全复审：✅
- 架构文档、用户手册与真实代码一致：✅
- G.3.5 最终补充真机验收（7/7，100%）与审查方正式确认：✅

**最终冻结结论：`PASS / FROZEN`**。Phase 2.8 演员系统正式冻结于代码基线 `ed7c45761c9fcc1ad964f29741ea8cfc878e3dca`（不自动发布 Release、不创建远程 Tag、不自动开启 Phase 2.9，等待 Director 全项目下一阶段审查）。
