# Phase 1.1 — 核心数据模型与数据所有权

## 1. 修改前 HEAD

`79cead3409d59ddf8dc94c531c77909aaf71b811`

Phase 0 已建议结束。本轮含前置遗留 DIR-008-00 与 DIR-008-01～07 审查。

## 2. 实际数据模型清单

仓库中**没有**名为 `Project` 的统一根对象。当前工程由多条持久化管线并列组成，经 `DirectorServices.containerTimeline().getTimelineModel()` 与 `ActorRegistryManager` 等入口访问。

| 逻辑类别 | 实际类 / 路径 | 主要字段 | 所有者 | 生命周期 | 创建入口 | 修改入口 | 序列化入口 | 分类 |
|----------|---------------|----------|--------|----------|----------|----------|------------|------|
| Project（事实根） | `TimelineModel` + `ActorRegistry` + 资源库 | tracks, actors, assets | 进程内单例/服务 | 世界存档目录 | `TimelineModel` ctor / `ActorRegistryManager.createNewRegistry` | 命令与 Manager | 见下 | **多根持久化** |
| Timeline | `timeline/model/TimelineModel.java` | tracks, markers, lights, duration, fps… | `ContainerTimelineService` | 项目加载 | ctor / load | 命令 + 少量直接 setter | `TimelineModelPersistence` | PERSISTED + RUNTIME 混装 |
| Scene（无独立类） | 场景 = Timeline 轨道/片段 + Actor 注册表 + 灯光 | — | 同上 | 同上 | — | — | 分散 | 逻辑聚合 |
| Track | `TimelineTrack` + 子类型 payload（`ActorTrack` 等） | clips, automationKeyframes, cameraPathClips | `TimelineModel.tracks` | 项目 | `addTrack`/`insertTrack` | 命令 / Track API | TrackDTO | PERSISTED |
| Clip | `TimelineClip` 及子类（`CustomPathClip`, `EntityClip`, `Audio`…） | 时间、关键帧、绑定 | Track | 项目 | 命令 | 命令 / clip API | ClipDTO | PERSISTED |
| Camera / Keyframe | `CameraKeyframe`, `CustomPathClip` | id, time, pose, bezier, DoF | Camera track / path clip | 项目 | Add*Command | **同一对象**经 Timeline 与 Camera Graph 命令写入 | 关键帧 DTO | PERSISTED |
| Actor | `actor/Actor.java`, `ActorRegistry` | actorId, type, appearance… | `ActorRegistryManager` | 项目 | `createActor` / 命令 | Actor 编辑命令 | `ActorRegistryPersistence` | PERSISTED |
| Animation / Model 资产 | `CustomModelLibrary`, BBModel / 动画资产 | 定义与纹理 | 世界资源目录 | 项目/世界 | 导入 UI | 库 register | `CustomModelPersistence` 等 | PERSISTED 资产 |
| Environment | `SeasonKeyframe`, `WeatherKeyframe`, 灯光 `PointLight`/`LightGroup` | 时间轴关键帧 + 灯光列表 | TimelineModel / 轨道 | 项目 | 关键帧命令 | 属性面板 / 命令 | Timeline DTO | PERSISTED |
| Project settings | `DirectorConfig`（模组级）+ Timeline fps/unit/snap + viewport | fps, snap, zoom… | Config / Model / Viewport | 模组或工作区 | 默认值 / load | setter | Config 文件 + TimelineDTO 视图字段 | 混装 |
| UI 选择 | `TimelineModel.selectedItems`；`CameraGraphEditor.selectedKeys` | 选中对象集合 | Model / Graph Editor | 会话 | 点击 | UI | **不序列化 selection**（viewport 会存） | UI / RUNTIME |
| 播放运行时 | `playing`, `currentTime`, scrubbing… on `TimelineModel` | 播放头 | Model | 会话 | play/seek | playback API | **不写入 playing/currentTime**（DTO 有 in/out/speed） | RUNTIME on model |
| 派生缓存 | `TimelineCameraPathManager` 采样；时长 `cachedDynamicDuration` | 采样/dirty | Controller / Model | 会话 | 变更通知 | `markDurationDirty` / onKeyframeChanged | 不持久化 | DERIVED |

### 创建 / 序列化主入口

- Timeline：`TimelineModelPersistence.saveToFile` / `loadFromFile`（`markDirty` → 节流 `save()`）。
- Actor：`ActorRegistryManager.save` → `ActorRegistryPersistence`。
- 项目命令外观：`ui/commands/ProjectCommands` → `ProjectCommandsImpl`（生命周期编排，非数据根）。

## 3. 数据所有权矩阵

| 数据 | 权威来源 | 允许的派生 | 同步方向 | 备注 |
|------|----------|------------|----------|------|
| 相机关键帧数值 | `CameraKeyframe` 实例（挂在 track/path） | Graph 采样曲线、播放 `CameraSample` | Graph/Timeline 命令 → 同一对象 → PathManager 失效 | **非双份 keyframe 库** |
| Actor 定义 | `ActorRegistry` | Runtime preview / ExportResourceViews | Registry → Runtime | Timeline 只持 `ActorRef` |
| Actor 时间轴动作 | Actor track payload / clips | Runtime 采样 | Timeline → Runtime | |
| 选择集 | Timeline selection **与** Graph `selectedKeys` | — | **并行 UI 状态** | 非工程内容；不同步 |
| Viewport zoom/scroll | `TimelineViewportState` | Graph 独立 viewStart/viewSpan | 各自 UI | Graph 缩放与业务数据隔离（合格） |
| 灯光 | `TimelineModel.pointLights` | 渲染 | Model → 渲染 | getter 已 `List.copyOf` |

## 4. 实际类依赖及修改调用链（摘要）

```
Editor UI / CameraGraphEditor
  → TimelineCommandHistory.executeCommand
    → BatchSetCameraKeyframeChannelCommand / ApplyCameraKeyframeEasingCommand / …
      → CameraCurveChannels.write(CameraKeyframe)  // 同一实例
      → TimelineCameraController.onKeyframeChanged()
  → TimelineModel.markDirty() → TimelineModelPersistence

Actor UI
  → DeleteActorCommand / placement commands
    → ActorUsageQuery + TimelineModel.removeTrack + ActorRegistry.removeActor
```

## 5. 问题清单（含证据与优先级）

| ID | 优先级 | 状态 | 文件 / 方法 | 证据与处理 |
|----|--------|------|-------------|------------|
| DIR-008-00A | P3 | **FIXED** | `UseKeyPhysicalState.isValidKeysym` | SPACE..WORLD_2 连续区间放行 64/94/100/150；改为 GLFW 离散合法区间 + 测试 |
| DIR-008-00B | P3 | **FIXED** | `sample` / 原 `sampleValidated` | 合并为共享 `pollBinding`；生产 `sample` 调用同一路径 |
| DIR-008-03A | P1 | **FIXED** | `TimelineModel.getTracks` / `getAllTracks`；`DeleteTrackCommand`；`TimelineAudioService` | 曾返回可变内部列表；音频替换曾 `getAllTracks().add`。现为稳定 `tracksView`（unmodifiable）；删除命令走 `removeTrack`/`insertTrack`；音频替换走 `insertTrack` |
| DIR-008-02A | P2 | 审计保留 | 无单一 `Project` 根 | Timeline 与 ActorRegistry 并列持久化；Phase 1.2/1.3 再评估聚合，**不**本轮重写 |
| DIR-008-02B | P2 | 无需改 | Camera Graph vs Timeline | 共享 `CameraKeyframe` 对象；拖拽预览用 `dragValue`，提交走命令 |
| DIR-008-02C | P3 | 审计保留 | 双选择集 | `selectedItems` vs `selectedKeys`；均为 UI 状态 |
| DIR-008-03B | P2 | 审计保留 | `CameraKeyframe.getPosition()` | 返回内部 `Vector3f`；未发现生产侧直接 `.x=` 赋值；`CameraCurveChannels.write` 已拷贝 |
| DIR-008-04A | P2 | 无需改（已有） | `DeleteActorCommand` | 删 Actor 时按 `ActorUsageQuery` 移除轨道并清理目标引用；有 undo |
| DIR-008-04B | P3 | 审计保留 | `CameraKeyframe.copy()` | 新 UUID（构造）— 正确；需保证调用方不误当“同 ID 克隆” |
| DIR-008-05A | P2 | 审计保留 | `TimelineModel` | `playing`/`currentTime`/`selectedItems` 与工程数据同对象；DTO **不**存 playing/currentTime/selection；viewport/snap **有意**持久化为工作区 |
| DIR-008-05B | P2 | 后续模块 | 项目切换污染 | `clear`/`reload`/`commitRestoredState` 存在；完整切世界矩阵属 Phase 1.3/1.6 |
| DIR-008-06A | P1 | 通过 | Batch / Easing 命令 | 单步 undo；通道锁在 commit 前拦截；Graph 视图缩放独立 |
| DIR-008-06B | P2 | 审计保留 | 批量命令持有 keyframe 引用 | 撤销依赖实例仍在 track 上；删除关键帧后旧命令风险属命令生命周期（Phase 1.4） |

未发现 P0（数据静默绑错对象 / 双权威互相覆盖写坏工程）的已复现缺陷。

## 6. 已修复 / 未修复 / 无需修复

**已修复**

- KEYSYM 白名单空隙；`pollBinding` 统一采样路径。
- `getTracks`/`getAllTracks` 只读；音频轨替换改走 `insertTrack`。

**未修复（有意留给后续阶段）**

- 引入统一 Project 聚合根（1.2/1.3）。
- Vector3f getter 防御性拷贝全面化（1.4 命令边界一并评估）。
- 双选择集合并（交互专项，非本轮）。
- 命令持有已删对象的失效策略（1.4 Undo）。

**无需修复**

- Camera Graph 与 Timeline 关键帧双份数据（不存在；同一实例）。
- Graph 缩放污染业务数据（已隔离）。
- Actor 删除残留轨道的主路径（`DeleteActorCommand` 已处理）。

## 7. 实际修改文件

| 文件 | 变更 |
|------|------|
| `UseKeyPhysicalState.java` | 精确 KEYSYM；`pollBinding`；删除分叉 `sampleValidated` |
| `UseKeyPhysicalStateTest.java` | 非法编号不 poll；共享路径测试 |
| `TimelineModel.java` | 稳定 `tracksView` 只读 getter |
| `DeleteTrackCommand.java` | 对项目轨道视图始终走 model API |
| `TimelineAudioService.java` | `insertTrack` 替换 |
| `TimelineModelOwnershipTest.java` | 新增 |
| `CameraGraphEditorTest.java` | 共享实例通道写入断言 |
| `docs/reviews/phase-1.1-core-model-ownership.md` | 本报告 |

## 8. 新增回归测试

- `UseKeyPhysicalStateTest`：64/94/100/150；`pollBinding` 失焦/非法不调用 poll。
- `TimelineModelOwnershipTest`：getter 不可变；`insertTrack` 保序。
- `CameraGraphEditorTest.curveChannelsWriteSameKeyframeInstancesAsTimelinePath`。
- 保留既有 Camera Graph batch/easing undo 测试。

## 9. 构建结果

```text
.\gradlew.bat test build
BUILD SUCCESSFUL in 30s
9 actionable tasks: 5 executed, 4 up-to-date
```

含全量 `test`、`remapJar`、`build`。未进行 Minecraft 真机测试，**不宣称真机通过**。

## 10. 人工测试需求

1. Camera Graph 多选拖拽 Y 通道 → Timeline 关键帧数值一致 → Undo 一次全部还原。
2. 通道锁定后拖拽不得改数。
3. 删除仍被轨道引用的 Actor（经正式删除命令）→ 轨道移除且可 Undo。
4. 替换/转换音频轨后轨道顺序与属性保留。
5. 非法 Use 键编号（若可绑定）不得打开编辑器；合法鼠标/键盘仍可用。

## 11. Phase 1.2 候选任务

1. 明确「工程」边界：Timeline JSON + ActorRegistry + 资产索引的版本与原子加载契约。
2. 序列化 schema 兼容矩阵与损坏文件恢复（已有 atomic load 测试可扩展）。
3. DTO round-trip：CameraKeyframe / ActorRef / 灯光是否丢字段。
4. 保存节流与 `suppressPersistenceWrites` 在加载失败时的不覆盖保证。
5. 统一 dirty / 保存状态对外 API（为 1.3 自动保存铺路）。

## 12. 本轮结束

Phase 1.1 完成。**停止修改**，等待独立验收，**不**自动进入 Phase 1.2。
