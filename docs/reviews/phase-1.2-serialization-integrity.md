# Phase 1.2 — 序列化与反序列化完整性

## 1. 修改前 HEAD

审查基线：`4b944b59f94f6d772556265cc61a1b2192e45695`  
本轮工作区起始于其后的 `d2e26ae3`（容器面板提交，非本轮范围）。

前置报告：`docs/reviews/phase-1.1-core-model-ownership.md`

## 2. 完整持久化矩阵

| 数据类别 | 权威来源 | 文件路径（世界存档） | DTO / 格式 | 写入入口 | 读取入口 | 版本 | 依赖 | 分类 |
|----------|----------|----------------------|------------|----------|----------|------|------|------|
| Timeline 工程 | `TimelineModel` | `saves/<world>/director/timeline_model.json` | `TimelineDTO` / Gson JSON | `TimelineModelPersistence.saveToFile` / `markDirty→save` | `loadFromFile` → `restoreDTO` → `commitRestoredState` | `schemaVersion` 0→1→2，`CURRENT=2` | ActorRef、Container UUID、灯光 ID | 工程业务 |
| Actor 注册表 | `ActorRegistry` | `…/director/actor_registry.json` | JsonObject `version:"1.0"` | `ActorRegistryPersistence.saveToFile` / Manager 队列 | `loadLatest` → 暂存 `ActorRegistry` → clear+register | 字符串 `version` | customRigId / customModelId | 工程业务 |
| 自定义模型 | `CustomModelLibrary` | 世界 director 模型文件 | JSON `schemaVersion` | `CustomModelPersistence` | 同左 | 文件 schema | 纹理 hash | 外部资产 |
| 自定义骨架 | Rig 库 | 世界 director | JSON schema | `CustomRigPersistence` / `RigDefinitionPersistence` | 同左 | 文件 schema | — | 外部资产 |
| 动画资产 | Animation assets | 世界 director | JSON schema | `AnimationAssetPersistence` | 同左 | `AnimationAsset.CURRENT_SCHEMA_VERSION` | Rig | 外部资产 |
| Actor 路径库 | `ActorPathLibrary` | actor paths 文件 | JSON | `ActorPathPersistence` | 同左 | — | Actor | 工程/资产 |
| Container 体素 | ContainerManager | NBT（世界） | NBT `schemaVersion` | `ContainerPersistence` | 同左 | NBT int | Timeline boundContainerId | 工程业务 |
| 灯光 | `TimelineModel.pointLights` | 写入 TimelineDTO | `PointLight` 记录 | Timeline toDTO | fromDTO + `LightLifecycle.cleanLoadedProject` | `lightingVersion` | LightTimelineClip.lightId | 工程业务 |
| 环境关键帧 | Time/Weather/Season KF | TimelineDTO automation | `AutomationKeyframeDTO` | Timeline toDTO | fromDTO | 随 Timeline schema | — | 工程业务 |
| 音频事件 | `AudioTrack` / `AudioEvent` | TimelineDTO | AutomationKeyframeDTO AudioEvent | Timeline | Timeline | 随 Timeline | 声音 ID 字符串 | 工程业务（引用外部音效） |
| 工作区 viewport | `TimelineViewportState` | TimelineDTO `pixelsPerSecond`/`scrollX` | 同左 | toDTO | fromDTO | 随 Timeline | — | 工作区状态 |
| Snap 设置 | `TimelineSnapSettings` | TimelineDTO snap* | 同左 | toDTO | fromDTO | 随 Timeline | — | 工作区状态 |
| 模组全局配置 | `DirectorConfig` | `config/director.json` | Gson | DirectorConfig save | load | 配置字段 | — | 全局配置 |
| UI 布局 | Layout manager | 配置/布局文件 | — | `LayoutPersistenceManager` | 同左 | — | — | 工作区 |
| 运行时 | 播放头/选择/Entity/GPU | **不写入** TimelineDTO | — | — | — | — | — | 运行时 |
| 派生缓存 | Path 采样、时长 dirty | 不持久化 | — | — | — | — | — | 可再生 |

**不**强制合并为单一 Project 类。多根持久化风险见 §10（DIR-009-R02，Phase 1.3）。

## 3. Model ↔ DTO 字段映射（核心）

### CameraKeyframe ↔ AutomationKeyframeDTO

| Model 字段 | DTO | 保存 | 加载 | 备注 |
|------------|-----|------|------|------|
| id | `id` | **本轮新增** | **本轮新增** | 旧文件缺省 → 新 UUID |
| name, time | name, time | ✓ | ✓ | |
| position, rotation | Vec3DTO | ✓ | ✓ | |
| fov, near, far | Float | ✓ | ✓ | |
| keyType / segment / rotInterp / handleMode | 字符串枚举 | ✓ | `ParseUtils.setEnumIfValid` | 非法枚举保留默认 |
| bezier in/out | Vec3DTO | ✓ | ✓ | |
| DoF / focus / aperture | boolean + Float | ✓ | ✓ | |

Path clip 内关键帧走同一 `toCameraKeyframeDTO` / `fromCameraKeyframeDTO`。

### 其它自动化关键帧

Time / Weather / Season：**本轮**同样写入/恢复 `id`（Weather 已有 UUID 构造；Time/Season 新增）。

### Timeline 顶层

`playing` / `currentTime` / `scrubbing` / selection：**不**进入 DTO（测试断言）。viewport/snap/loop/speed/in/out：**有意**持久化。

## 4. 实际加载 / 保存调用链

```
TimelineModel.markDirty / save()
  → TimelineModelPersistence.saveToFile
    → toDTO → WorldJsonFile.write (原子写)

TimelineModel ctor(load) / reload / ProjectCommandsImpl
  → loadFromFile
    → WorldJsonFile.read → Gson TimelineDTO
    → restoreDTO(staging TimelineModel, recoverTracks=true)
      → migrate(schema)
      → 构建暂存模型（不碰 live，直至末尾）
      → LightLifecycle.cleanLoadedProject
      → preserveOriginal（若跳过损坏轨道）
      → liveModel.commitRestoredState(staging, viewport)
    → 旧 schema 成功后可选立即 saveToFile 迁移落盘

ActorRegistryManager.load
  → ActorRegistryPersistence.loadLatest
    → 暂存 ActorRegistry → 校验 partial → 成功则 clear+register；全失败则不覆盖空库写回
```

## 5. Schema 版本管理现状

| 系统 | 机制 | 缺失版本 | 未知新版本 | 旧版本 |
|------|------|----------|------------|--------|
| Timeline | `schemaVersion` int，0→1→2 migrate | 0 当 legacy | `> CURRENT` 抛 `IllegalArgumentException` | 顺序 migrate |
| ActorRegistry | `version` 字符串 `"1.0"` | 默认 1.0 | 无严格拒绝 | 字段可选忽略 |
| CustomModel / Rig / Animation | 文件 `schemaVersion` | 拒绝不匹配 | 拒绝 | 精确匹配 |
| Container | NBT schemaVersion | 默认 0 | 校验类型 | 按版本分支 |

本轮**未**改 JSON 线格式；仅新增可选 `AutomationKeyframeDTO.id`（向后兼容：旧文件无 id 仍可加载）。

## 6. 引用完整性

| 检查项 | 结果 | 证据 |
|--------|------|------|
| CameraKeyframe UUID 稳定 | **FIXED** | 此前未序列化 id，每次加载新 UUID；现持久化 |
| Marker / EntityClip id | 已有 | MarkerDTO.id、EntityClipDTO.id |
| TimelineTrack 稳定 ID | **无** track UUID；按名称/顺序重建 | 审计保留 → 1.3/1.4 |
| ActorRef | 存 actor UUID 字符串 | 解析失败不自动绑第一项（既有） |
| Container 绑定唯一性 | 重复绑定拒绝且不改 live | AtomicLoadTest |
| 孤立灯光 | `LightLifecycle.cleanLoadedProject` 删除无引用灯光 | 产品行为；非静默绑错对象 |
| 未知 Actor clip 类型 | 跳过并备份原文件 | AtomicLoadTest |
| 损坏轨道（file recover） | 跳过损坏轨 + `.recovered-tracks-` 备份 | AtomicLoadTest |
| 损坏轨道（fromDTO 严格） | 抛错且 live 不变 | AtomicLoadTest |

## 7. 异常输入处理矩阵

| 输入 | 策略 | 分类 | 证据 |
|------|------|------|------|
| null DTO | 拒绝，live 不变 | C | AtomicLoadTest |
| 非法 JSON 文件 | 抛 JsonSyntaxException，live 不变 | C | AtomicLoadTest |
| clips == null | 拒绝 | C | AtomicLoadTest |
| 非法时长 / null label | 拒绝或 recover 跳过 | C / B | AtomicLoadTest |
| 重复 container 绑定 | 拒绝 | C | AtomicLoadTest |
| 未知 actor clip 类型 | 加载继续 + 备份原文件 | B | AtomicLoadTest |
| 不支持 schema 版本 | 拒绝 | C | RoundTripTest |
| 非法枚举 | 保留默认，不崩 | A | ParseUtils |
| 非法 UUID（marker/key） | 警告 / 新 UUID | A/B | ParseUtils.uuidOrNull |
| 缺失外部资源（声音/模型） | 保留引用字符串 | B | 既有；真机验证 |
| ActorRegistry 部分损坏 | 禁止写回；0 有效演员则不覆盖 | B/C | loadLatest partial |

禁止项核对：未将损坏工程静默变成空工程覆盖文件；未自动绑到列表第一项。

## 8. 问题优先级汇总

| ID | 优先级 | 状态 | 说明 |
|----|--------|------|------|
| DIR-009-F01 | P1 | **FIXED** | 自动化/相机关键帧 UUID 未持久化 |
| DIR-009-F02 | P1 | 既有通过 | Timeline restoreDTO 暂存提交；失败保留 live |
| DIR-009-R01 | P2 | 风险 | Track 无稳定 UUID（索引/顺序敏感场景） |
| DIR-009-R02 | P1→1.3 | 风险 | Timeline↔ActorRegistry 跨文件非事务 |
| DIR-009-R03 | P2 | 风险 | ActorRegistry 异常吞掉后仅打日志（不抛给调用方） |
| DIR-009-R04 | P2 | 产品行为 | 无引用灯光加载后被 clean 掉 |
| DIR-009-08 | P2 | 通过 | 播放态未写入 TimelineDTO |

## 9. 已修复 / 未修复 / 无需修复

**已修复**

- `AutomationKeyframeDTO.id` + Camera/Time/Season UUID 构造；Weather 恢复带 id。
- `toCameraKeyframeDTO` / `fromCameraKeyframeDTO` / automation 恢复路径统一。
- Round-trip 与身份回归测试。

**未修复（有意留给 1.3+）**

- 跨 Timeline/Actor/Asset 原子事务与延迟保存串世界。
- Track 级稳定 UUID。
- ActorRegistry 加载失败向上抛出契约统一。

**无需修复**

- Camera 业务字段（位姿/缓动/DoF）映射本身已对称。
- Timeline 单管线加载原子性（暂存+commit）已具备证据。
- 强制 Project 聚合根。

## 10. 实际修改文件

| 文件 | 变更 |
|------|------|
| `CameraKeyframe.java` | UUID 构造 |
| `TimeKeyframe.java` | UUID 构造 |
| `SeasonKeyframe.java` | UUID 构造 |
| `TimelineModelPersistence.java` | DTO.id；保存/恢复；相机 fromDTO 共用 |
| `TimelineSerializationRoundTripTest.java` | 新增 |
| `phase-1.2-serialization-integrity.md` | 本报告 |

## 11. 新增回归测试

- 空工程 / 相机身份与缓动 / 混合轨 / 文件 round-trip / 无 id 旧文件 / 运行时字段不序列化 / 过高 schema 拒绝。
- 保留 `TimelineModelPersistenceAtomicLoadTest`、Phase 1.1 ownership 测试。

## 12. 构建结果

```text
.\gradlew.bat test build
BUILD SUCCESSFUL in 30s
9 actionable tasks: 5 executed, 4 up-to-date
```

含全量 `test`、`remapJar`、`build`。未做 Minecraft 真机测试，**不宣称真机通过**。

## 13. 真机测试要求

1. 含多相机关键帧+自定义缓动+DoF 的工程：保存退出再进，曲线与 Graph 选中/Undo 仍对应同一关键帧。
2. 故意损坏 timeline JSON：不得清空当前已打开工程；应有错误反馈。
3. ActorRegistry 缺失或半损坏：演员列表行为与写回禁止符合预期。
4. 同世界切换存档后，不得出现旧世界延迟保存写入新世界（1.3 重点）。

## 14. Phase 1.3 候选任务

1. Timeline + ActorRegistry + 资产索引的协调保存/加载与失败策略。
2. 自动保存、恢复副本、切换世界时的 save queue 隔离。
3. Track/Clip 稳定身份（若编辑/撤销需要）。
4. 加载失败用户可见通知统一。
5. 损坏工程“只读打开 / 另存修复”工作流。

## 15. 本轮结束

Phase 1.2 完成。**停止修改**，等待独立验收，**不**自动进入 Phase 1.3。
