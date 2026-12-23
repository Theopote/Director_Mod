# Director Mod — Phase 2.8-B 交付报告
## Actor Lifecycle & Runtime Isolation Hardening

- **仓库**：`https://github.com/Theopote/Director_Mod`
- **基线提交**：`f62b534b02a2346950db49a6f9cefb4044cb209e`（Phase 2.8-A 审计通过点）
- **最终提交**：见本轮 git commit（本报告随代码一并提交）
- **审计依据**：`docs/reviews/PHASE_2_8_A_ACTOR_SYSTEM_AUDIT_REPORT.md`
- **本阶段状态**：`IMPLEMENTED / AWAITING INDEPENDENT REVIEW + MINECRAFT MANUAL ACCEPTANCE`
- **禁止事项遵守**：未进入 Phase 2.8-C；未改 Archive Format v2；未修 D–G（IK/路径/混合/粒子 Seek 等）

---

## 1. 基线与范围

本轮限定 B01–B08：演员 Dirty 保存、导出生命周期、同 UUID 实例隔离、世界注册表重绑、静音清理、工程重置运行时清理、绑定注册表 vs 全局单例、外观缓存失效。  
**未修改**：动作算法、IK、路径插值、动画混合、演员 UI 布局、视频编码、摄像机算法、Schema/Archive Format v2、世界 Journal / COMMITTED 边界。

---

## 2. B01—B08 逐项结论

| 任务 | 结论 | 根因摘要 | 修复要点 |
|---|---|---|---|
| **B01** | **已修复** | `markDirty()` 1s 节流跳过 `save()`，且 `TimelinePanel` 忽略 `model_changed` → `AutoSaveManager.dirty` 恒为 false | 监听器对 `model_changed` 调用 `autoSave.markDirty()`（不调用 `markDataChanged()`，避免双增修订号） |
| **B02** | **已修复** | `exitDirectorMode()` 无条件 `setEnabled(false)` 清空导出仍在使用的预览 | 导出中保留启用；`ExportTimelineSnapshot.install` 强制启用；`close()` 在编辑器已关时禁用 |
| **B03** | **已修复** | `bind` 不清预览；`ensurePreview` 仅比 EntityType → 复用持有旧 `Actor` 的 `PreviewPlayerActorEntity` | 源/注册表身份变化时清预览；`getActor()` + 实例身份不一致则重建 |
| **B04** | **已修复** | `syncWorldContextIfReady` 在 `createNewRegistry` 后未重绑 `ActorRuntimeController` | 成功 reload 后立即 `bind(model, getInstance())` |
| **B05** | **已修复** | 静音轨道 `update` 早退不清状态；`needsLiveGazeRefresh` 不检查 mute → 热路径空转 | mute 时移交/释放；gaze 热路径要求未静音 |
| **B06** | **已修复** | `timeline_reset` 不通知 `trackStructureListeners` → 旧 `TrackRuntime` 延迟到 prune | reset/restored 同步通知结构监听器 |
| **B07** | **已确认并加固** | `clockStyle(track)` 走全局 `ActorRegistryManager.getInstance()`；与绑定注册表短暂不一致（B04 窗口） | B04 消除主窗口；`ActorTrackSampleCache` 优先用绑定注册表解析 Actor |
| **B08** | **已修复** | `appearanceStamp` 漏 `playerModel`/`skin`/实例身份/骨架风格 | 扩展 stamp 字段；与 B03 互补 |

---

## 3. 根因与代码证据

### B01 — Dirty
- **证据**：`TimelineModel.markDirty` 节流；旧 `TimelinePanel` 仅对 track_* / audio_generated 调 `markDataChanged`
- **修复**：`TimelinePanel` 对 `model_changed` / `timeline_reset` / `project_restored` → `autoSave.markDirty()`
- **语义区分**：`editRevision`（模型）≠ workspace dirty（AutoSave）≠ archive dirty（ProjectEditStamp）≠ 1s 节流（仅限 IO）≠ 演员资产文件（`model.save()` 内协调落盘）

### B02 — 导出生命周期
- **证据**：`DirectorScreen.exitDirectorMode` → `setEnabled(false)` → `clearEntitiesAndModels`
- **所有权**：见第 5 节矩阵；策略方法 `ActorRuntimeController.shouldDisableOnEditorExit(exporting)`

### B03 — 同 UUID
- **证据**：`PreviewPlayerActorEntity` 的 `final Actor`；`ensurePreview` 旧逻辑只比 EntityType
- **原则**：UUID = 逻辑身份 ≠ Java 对象 / 工程版本 / 运行时所有权

### B04 — 世界重绑
- **证据**：`ActorRegistryManager.createNewRegistry()` 替换单例；controller 字段仍指向旧实例
- **修复**：与 `TimelinePanel.reloadForCurrentWorld` 同模式的即时 `bind`

### B05 — 静音
- **证据**：mute 早退；`needsLiveGazeRefresh` 忽略 mute；多轨道时 `unmutedActorId` 排除静音轨
- **修复**：`releaseMutedOwnership` — 他轨仍拥有则 `yieldOwnership`，否则 remove preview/props

### B06 — 重置
- **证据**：`notifyModelChanged("timeline_reset")` 旧实现不触发 structure listeners
- **时序**：tracks.clear → notify timeline_reset → structure → `rebuildRuntimes` / prune

### B07 — 单例
- **证据**：`ActorEventSources.clockStyle(ActorTrack)` → `getInstance()`；导出期由 `ExportResourceViews` 重定向（仍正确）
- **加固**：`clockStyle(Actor)` + sample cache 绑定注册表优先

### B08 — 外观缓存
- **证据**：旧 stamp 缺 playerModel / skinFileName / identity / style
- **约束**：未每帧全量哈希工程；未禁用缓存

---

## 4. 修改文件及方法

| 文件 | 方法 / 变更 | 任务 |
|---|---|---|
| `ui/panels/TimelinePanel.java` | model change listener | B01 |
| `ui/DirectorScreen.java` | `exitDirectorMode` | B02 |
| `export/video/ExportTimelineSnapshot.java` | `bind`/`close`/`releaseRuntimeIfEditorClosed` | B02 |
| `actor/runtime/ActorRuntimeController.java` | `bind`/`appearanceStamp`/`update` mute/`needsLiveGazeRefresh`/`shouldDisableOnEditorExit` + 测试钩子 | B02–B08 |
| `actor/preview/ActorPreviewManager.java` | `ensurePreview` | B03 |
| `actor/preview/PreviewPlayerActorEntity.java` | `getActor()` | B03 |
| `client/DirectorClient.java` | `syncWorldContextIfReady` | B04 |
| `timeline/model/TimelineModel.java` | `notifyModelChanged` structure types | B06 |
| `timeline/playback/entity/ActorEventSources.java` | `clockStyle(Actor)` | B07 |
| `actor/runtime/ActorTrackSampleCache.java` | bound-registry clockStyle | B07 |
| `Phase28AActorSystemAuditTest.java` | 代理证据修正注释 | §11 |
| `Phase28BActorDirtyPersistenceTest.java` | 新增 | B-T01–04 |
| `Phase28BActorLifecycleTest.java` | 新增 | B-T05–06,10–13,17–18,22–23 |
| `Phase28BActorRuntimeIsolationTest.java` | 新增 | B-T07–09,14–16,19–21 |

---

## 5. 编辑器与导出运行时所有权矩阵

| 关注点 | 编辑器会话 | 视频导出 | ClientWorld | 运行时视觉 |
|---|---|---|---|---|
| Timeline | 活动 `TimelineModel` | `ExportTimelineSnapshot` 冻结副本 | 按世界 reload | Controller 采样 |
| ActorRegistry | `ActorRegistryManager` | `ExportResourceViews` 覆盖查找 | `createNewRegistry` | **必须** `controller.boundRegistry` 一致 |
| 预览实体/道具 | 共享 UUID map | **同一** map（导出占用） | disconnect 清理 | Spawn/Despawn |
| `enabled` | enter/exit Director | 导出中保留；结束且 UI 已关则禁用 | N/A | 门控 `update()` |
| Workspace dirty | `AutoSaveManager` | 导出中暂缓 tick | 世界文件 | N/A |
| Archive dirty | `ProjectCommandsImpl` stamps | N/A | Format v2 世界绑定资产 | N/A |

---

## 6. ActorRegistry 绑定生命周期

```mermaid
sequenceDiagram
    participant DC as DirectorClient
    participant TM as TimelineModel
    participant ARM as ActorRegistryManager
    participant ARC as ActorRuntimeController
    DC->>TM: reloadForCurrentWorld()
    TM->>ARM: createNewRegistry()
    Note over ARM: 单例替换为新世界注册表
    DC->>ARC: bind(model, getInstance())
    Note over ARC: 消除旧注册表读取窗口
    Note over ARC: TimelinePanel.reloadForCurrentWorld 同样 bind
```

失败路径：`syncWorldContextIfReady` 异常时不置 `lastSyncedWorldSavePath`，保留退避重试；不引入第二套 Coordinator。

---

## 7. 同 UUID 对象隔离机制

1. **逻辑 UUID**：轨道 `ActorRef`、预览 map 键  
2. **Java 实例**：`PreviewPlayerActorEntity.getActor()` 引用相等检查  
3. **绑定切换**：`timelineSource` 或 `actorRegistry` 引用变化 → `clearEntitiesAndModels` + `clearProps`  
4. **缓存**：`appearanceStamp` 含 `identityHashCode(actor)`  
5. **禁止**：每帧重建；同模型同注册表重复 `bind` 无条件清空

---

## 8. 工作区 Dirty 与归档 Dirty 状态矩阵

| 事件 | editRevision | workspace dirty | archive dirty | 立即磁盘 |
|---|---|---|---|---|
| 演员命令编辑 | +1（经 markDirty） | **true**（model_changed→AutoSave） | 若已绑定归档则可能 true | 仅当距上次 ≥1s |
| 节流窗口内再编辑 | +1 | 保持 true | 保持 | 否（请求不丢，AutoSave 后续 flush） |
| AutoSave / saveNow | 不变（除非中途又编辑） | clear if revision matches | 视归档保存 | 是 |
| 仅归档另存成功 | 视流程 | 可 clear workspace | clear archive stamp | 归档 ZIP |
| Format v2 不含演员库 | — | — | **不能**代表演员资产完整（→ 2.8-C） | 世界侧 `actor_registry.json` 等 |

---

## 9. 静音与多轨道所有权

- 所有权策略仍为 `ActorTrackOwnership`（未改算法）  
- 静音轨：`releaseMutedOwnership`  
  - 若其他未静音轨拥有同一 actor → 仅 `yieldOwnership`  
  - 否则 remove preview/props + 清 gaze/spawn 状态  
- `needsLiveGazeRefresh` 要求 `!isMuted()`  
- 未改暂停 Seek→Play 事件重放（留 2.8-D）

---

## 10. 工程重置成功 / 失败时序

**成功**：`resetToEmpty` 磁盘提交 OK → `resetInMemoryToDefaults` → `tracks.clear` → `timeline_reset` → structure listeners → `rebuildRuntimes`（0 tracks）→ 预览 prune  

**失败**：磁盘 `resetProjectFile` 失败 → **不**调用 `resetInMemoryToDefaults` → 原 tracks / TrackRuntime 保留  

**禁止**：本阶段不删除世界共享演员/动画/骨架/路径/模型/皮肤文件（B-T22 覆盖）

---

## 11. A 阶段代理测试证据修正

| 编号 | 原表述风险 | 修正 |
|---|---|---|
| A-T02 | 注册表移除 ≠ 预览实体销毁 | 已在 Phase28A 类注释标注；实体销毁见 B03/B05 |
| A-T07 | 所有权判断 ≠ 资源释放 | B05 `releaseMutedOwnership` + B-T14/15 |
| A-T08 | 模型替换 ≠ 完整清理 | B06 structure notify + B-T17 |
| A-T09 | 独立采样缓存 ≠ 预览实体隔离 | B03 + B-T07/09；ClientWorld ensurePreview = MANUAL |
| A-T16 | 匿名命令 ≠ 真实 UI 入口 | B-T01/04 使用 `ActorPropertyEditing` / `ActorProjectEditing` / `ActorAppearanceEditing` |
| A-T18 | 归档条目 ≠ 资产完整性 | **非永久禁止**未来归档扩展；完整方案 → 2.8-C |
| A-T19 | 位置采样一致 ≠ 最终画面 | 渲染一致性 MANUAL |

---

## 12. B-T01—B-T23 测试映射

| ID | 覆盖位置 | 等级 |
|---|---|---|
| B-T01 | `Phase28BActorDirtyPersistenceTest` | UNIT/INTEGRATION（真实编辑入口 + AutoSave） |
| B-T02 | 同上 | INTEGRATION（落盘 reload 注册表） |
| B-T03 | 同上（dirty 可见） | UNIT |
| B-T04 | 同上（Undo/Redo 修订号） | UNIT |
| B-T05 | `Phase28BActorLifecycleTest` + `shouldDisableOnEditorExit` | UNIT；完整 Esc/关闭 UI = MANUAL |
| B-T06 | 同上 + `ExportTimelineSnapshot.close` 策略 | UNIT；Screen.currentScreen 路径 = MANUAL |
| B-T07 | `Phase28BActorRuntimeIsolationTest` | UNIT；ensurePreview+ClientWorld = MANUAL |
| B-T08 | 同上 / Lifecycle B-T13 | UNIT |
| B-T09 | RuntimeIsolation | UNIT（注册表实例切换）；完整导出快照 UI = MANUAL |
| B-T10 | Lifecycle | UNIT（createNewRegistry + bind） |
| B-T11 | Lifecycle | UNIT |
| B-T12 | Lifecycle | UNIT |
| B-T13 | Lifecycle | UNIT 策略；真维度切换 = MANUAL |
| B-T14 | RuntimeIsolation | UNIT（seeded gaze） |
| B-T15 | RuntimeIsolation | UNIT |
| B-T16 | RuntimeIsolation | UNIT；真机 respawn = MANUAL |
| B-T17 | Lifecycle | UNIT |
| B-T18 | Lifecycle | UNIT（失败保留；成功则清） |
| B-T19 | RuntimeIsolation | UNIT |
| B-T20 | RuntimeIsolation | UNIT |
| B-T21 | RuntimeIsolation | UNIT |
| B-T22 | Lifecycle | INTEGRATION（文件仍在） |
| B-T23 | Lifecycle | UNIT |

---

## 13. 测试等级与未验证场景（MANUAL_REQUIRED）

- Minecraft 客户端预览实体创建/销毁视觉  
- 导出中 Esc/关 UI 的真机帧画面  
- 跨维度切换 vs 工程重载的完整 Fabric 事件序  
- 最终渲染帧 vs 采样位置一致性  
- 暂停改外观后的 GPU 画面（stamp 已自动化）

---

## 14. 冻结模块保护情况

| 模块 | 状态 |
|---|---|
| B.3 / Sodium / Iris | 未改 |
| 容器虚实交接 / 建造拆除 | 未改 |
| World Coordinator / Journal / Chunk IO Barrier | 未改 |
| BE NBT / COMMITTED / Schema v2 / Archive v2 | 未改 |
| 摄像机 / 音频生成 / 片段空间定位 | 未改 |
| 动画·姿态·路径·IK 数学 | 未改 |
| 粒子导出阻断 | 保留 |
| `ExportTimelineSnapshot` | **仅**生命周期 enable/disable 钩子，未改编码/时间基准 |

---

## 15. 性能观察

- 静音后 gaze 热路径可关闭（B-T14）  
- 同模型重复 bind 不增加 TrackRuntime 数量（B-T08）  
- 增轨增量 `computeIfAbsent`（B-T21）  
- Dirty 修复不移除 1s 节流；不强制每次拖动写盘  
- **未编造**客户端 FPS / GPU 数据

---

## 16. 剩余风险

1. 无 ClientWorld 时 `update()` 不跑完整 spawn；mute 释放依赖下次有世界的 update 或测试钩子路径  
2. `ExportTimelineSnapshot.close` 依赖 `currentScreen instanceof DirectorScreen` 判断 UI 是否仍开  
3. ACT-A-01B 归档不含演员库 — **未宣称已解决**  
4. ACT-A-07 暂停 Seek 重复事件 — 明确留给 2.8-D  
5. B07：`clockStyle(track)` 仍可读单例；运行时缓存已优先绑定注册表；导出靠 ExportResourceViews

---

## 17. Minecraft 真机验收清单（精简）

1. 1s 内连续改演员名/皮肤/类型 → Reload 提示未保存 → 保存后属性保留  
2. 开始导出后关闭 Director UI → 导出画面演员不消失 → 结束后预览不残留  
3. 工程 A/B 同 UUID 不同皮肤切换 → 预览立即反映当前工程  
4. 换存档后立即 scrub → 不出现旧世界演员/风格  
5. 多轨同演员：静音主轨 → 预览交给副轨；再静音全部 → 预览消失；取消静音恢复  
6. 新建/重置工程 → 旧演员预览立刻消失；失败重置（若可复现）保留旧预览  
7. 暂停改 Slim/皮肤 → 外观立即更新  

---

## 18. 留待 Phase 2.8-C

- `.director` 是否嵌入演员/动画/骨架/路径/模型/皮肤，或独立工程资产库，或共享库版本快照  
- 加载时悬空引用诊断  
- **禁止**本阶段删除/清空世界共享演员资产库  
- **禁止**本阶段升级 Archive Format v2  

---

## 19. 全量构建结果

命令：`.\gradlew.bat test build --rerun-tasks`

| 指标 | 值 |
|---|---|
| 测试总数 | **3,166** |
| 通过 | **3,163** |
| 失败 | **0** |
| 错误 | **0** |
| 跳过 | **3**（FFmpeg 集成） |
| 套件数 | **509** |
| 耗时 | **2m 2s**（`BUILD SUCCESSFUL`） |
| 产物 | `build/libs/` remap 后的 Director jar / sources jar |

---

**停止条件**：Phase 2.8-B 完成并提交后停止；等待独立审查与真机验收；不提前进入 2.8-C。
