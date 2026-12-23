# Director Mod — Phase 2.8-B-R1 交付报告
## Actor Runtime Ownership & Binding Final Hardening

- **仓库**：`https://github.com/Theopote/Director_Mod`
- **基线提交**：`182cf97c4f12f5c10806910f1524375e5134c610`
- **最终提交**：见本轮 git commit
- **依据**：Phase 2.8-B 独立审查剩余风险 B-R01 / B-R02 / B-R03
- **状态**：`IMPLEMENTED / AWAITING INDEPENDENT REVIEW + MINECRAFT MANUAL ACCEPTANCE`
- **范围**：仅针对性收尾；未进入 2.8-C；未改 Archive Format v2；未改 IK/路径/混合/摄像机数学

---

## 1. 基线与结论总览

| 项 | 结论 |
|---|---|
| **B-R01** 导出运行时所有权 | **已修复** — 以 editor/export 会话标志取代 `currentScreen`；旧导出失去绑定时不禁用新会话 |
| **B-R02** 绑定注册表权威性 | **已修复** — 显式绑定禁止回退全局同 UUID；采样解析与缓存键同源 |
| **B-R03** 世界加载失败隔离 | **已审计并加固** — 既有“失败不标同步完成”保留；失败路径新增运行时隔离重绑/解绑 |

---

## 2. B-R01—03 根因与结论

### B-R01 — 导出运行时所有权（P1 · 已修复）

**根因**

1. `releaseRuntimeIfEditorClosed()` 用 `currentScreen instanceof DirectorScreen` 代替编辑器会话生命周期。  
2. 当 `current != frozen && current != original` 时仍调用该释放逻辑，可能对已被新工程接管的全局 `ActorRuntimeController` 执行 `setEnabled(false)`。

**修复**

| 所有者 | 机制 |
|---|---|
| 编辑器会话 | `ActorRuntimeController.setEditorSessionActive`（`DirectorScreen` enter/exit） |
| 导出会话 | `setExportSessionActive(active, mayDisableWhenIdle)`（`ExportTimelineSnapshot` install/close） |
| 启用合成 | `reconcileEnableFromOwnership()`：任一所有者为真则启用；皆假则禁用 |

`ExportTimelineSnapshot.close()`：

- **仍拥有绑定**（`current == frozen \|\| current == original`）：恢复 original 绑定，然后 `setExportSessionActive(false, true)`。  
- **已失去绑定**：仅 `setExportSessionActive(false, false)`，**不** `setEnabled(false)`，**不**改写新会话绑定。  
- `close()` 幂等（`closed` 门闩）。

不再使用 `currentScreen` 判断关闭演员运行时。

### B-R02 — ActorRegistry 权威绑定（P1 · 已修复）

**根因**  
`ActorTrackSampleCache.resolveClockStyle()` 在绑定注册表找不到演员时回退 `clockStyle(track)` → 全局 `ActorRegistryManager`，可能读到旧工程同 UUID 属性。

**修复后语义**

| 模式 | 行为 |
|---|---|
| **A. 显式绑定**（`actorRegistry != null` / controller `getBoundRegistry() != null`） | 仅查绑定注册表；缺失 → `clockStyle`/`resolveActor` 为 `0`/`null`；**禁止**全局同 UUID 补充 |
| **B. 未绑定旧调用** | `clockStyle(track)` 在 controller 未绑定时仍走 `ActorRegistryManager.getInstance()` |

**采样链一致性证据**

| 路径 | Actor 来源 |
|---|---|
| `TrackRuntime` 姿态 / `appearanceStamp` | `actorRegistry.resolve`（绑定注册表） |
| `ActorTrackSampleCache` 缓存键 `clockStyle` | `clockStyle(track, actorRegistry)` 权威模式 |
| `ActorEventSources.clockStyle(track)` | controller 已绑定时委托权威模式 |
| `ActorEventSources.resolveActorForSampling` | 与上相同规则 |
| `AnimationEventClock.prepare` | 改为 `resolveActorForSampling`（不再直接 `getInstance()`） |
| `ActorPresetClock` | 使用调用方传入的 `ActorRigProfile`（来自已解析 Actor）；资源库经 `ExportResourceViews` |
| `EntityClipSampler` | 纯片段几何，不查注册表 |

导出期：`bind(..., ActorRegistryManager.getInstance())` 在 `ExportResourceViews` 安装后解析为冻结注册表，与 controller 绑定一致。

### B-R03 — 世界加载失败隔离（P1 · 审计 + 最小加固）

**既有门控（保留，证据）**

1. `syncWorldContextIfReady` 失败时 **不** 写入 `lastSyncedWorldSavePath`。  
2. 容器加载失败进入 `lockedSyncWorldSavePath`。  
3. 可重试异常使用 `syncRetryAfterMs` 退避。  
4. `ActorRuntimeController.update()` 在 `!hasWorld()` / `actorRegistry == null` / `!enabled` 时早退。  
5. 未引入第二套世界 Coordinator。

**残留窗口**  
`reloadForCurrentWorld()` 内部已 `createNewRegistry()` 后，若 `remapContainerReferences()` 抛错，旧代码不执行最终 `bind()`，controller 可能仍持有**上一世界**注册表实例，而全局单例已是新表。

**加固**  
失败 catch 中调用 `isolateActorRuntimeAfterSyncFailure()`：优先 `bind(当前 model, getInstance())`，否则 `bind(null,null)`。不删除世界共享资产文件。成功重试仍走原 bind 路径（BR-T09）。

---

## 3. 修改文件与方法

| 文件 | 变更 |
|---|---|
| `ActorRuntimeController.java` | `editorSessionActive` / `exportSessionActive`、`setEditorSessionActive`、`setExportSessionActive`、`reconcileEnableFromOwnership`、`getBoundRegistry` |
| `DirectorScreen.java` | enter/exit 改用 editor session 标志 |
| `ExportTimelineSnapshot.java` | install/close 使用 export session；失去绑定时不禁用外会话 |
| `ActorTrackSampleCache.java` | `resolveClockStyle` 权威绑定、无全局回退 |
| `ActorEventSources.java` | `clockStyle(track, registry)`、`resolveActorForSampling`；`clockStyle(track)` 尊重绑定 |
| `AnimationEventClock.java` | 采样 Actor 改为 `resolveActorForSampling` |
| `DirectorClient.java` | `isolateActorRuntimeAfterSyncFailure` |
| `Phase28BActorRuntimeIsolationTest.java` | B-T19 对齐 B-R02 语义 |
| `Phase28BR1ActorOwnershipTest.java` | 新增 BR-T01—T10 |
| 本报告 | 新增 |

---

## 4. 编辑器 / 导出 / 工程 / 世界 运行时所有权矩阵

| 事件 | editorSession | exportSession | enabled 结果 | 绑定 |
|---|---|---|---|---|
| 进入 Director | true | — | true | 现有 / panel bind |
| 退出 Director（无导出） | false | false | false | 保持 |
| 退出 Director（导出中） | false | true | **true** | 冻结模型 |
| 导出 install | — | true | true | frozen + ExportResourceViews |
| 导出 close 且仍拥有绑定 | 若仍开 UI 则 true | false | 跟 editor | 恢复 original |
| 导出 close 且绑定已被替换 | （新会话） | false（`mayDisable=false`） | **不碰** | **不改写** |
| 世界同步失败 | — | — | — | 隔离重绑或解绑 |
| 世界同步成功 | — | — | — | `bind(model, getInstance())` |

---

## 5. ActorRegistry 缺失查询语义

- **绑定模式**：`getActor(id)` 为空 → `clockStyle == 0`，`resolveActorForSampling == null`，`TrackRuntime` 走 `handleMissingActor`。  
- **禁止**：从全局表补同 UUID。  
- **未绑定**：保持 `ActorRegistryManager.getInstance()` 历史语义，调用范围限于无 controller 绑定的旧路径/单元辅助。

---

## 6. 缓存与真实采样来源一致性

见 §2 B-R02 表。BR-T07 断言：`clockStyle(track, bound) == clockStyle(resolveActorForSampling(track))`。

---

## 7. 世界加载失败与重试时序

```
syncWorldContextIfReady
  → load containers (fail → lock/retry, no sync mark)
  → reloadForCurrentWorld (may createNewRegistry + reset model)
  → remapContainerReferences
  → bind(model, getInstance())     // success
  → mark lastSyncedWorldSavePath
on exception after reload started:
  → isolateActorRuntimeAfterSyncFailure()
  → backoff; do NOT mark synced
retry later → full success path again
```

维度切换：仍由既有 `observeClientDimension` / 非完整工程重载路径处理；本轮未改该策略。

---

## 8. 测试映射（BR-T01—T10）

| ID | 测试 | 等级 | 断言要点 |
|---|---|---|---|
| BR-T01 | `Phase28BR1ActorOwnershipTest` | UNIT | 旧导出 `mayDisable=false` 不关新绑定 |
| BR-T02 | 同上 | UNIT | editor/export 标志，**非** currentScreen |
| BR-T03 | 同上 | UNIT | 完成/取消/失败后的启用合成 |
| BR-T04 | 同上 | UNIT | 重复 end 幂等 |
| BR-T05 | 同上 | UNIT | 绑定缺失不回退全局 |
| BR-T06 | 同上 | UNIT | 同 UUID 不同风格隔离 |
| BR-T07 | 同上 | UNIT | 缓存键与 resolveActor 一致 |
| BR-T08 | 同上 | UNIT | 失败隔离离开旧注册表 |
| BR-T09 | 同上 | UNIT | 重试成功重绑 |
| BR-T10 | 同上 | UNIT | B01–B08 烟雾 |

**证据诚实性**：不将 `shouldDisableOnEditorExit` 或会话布尔断言描述为完整视频导出/ClientWorld 实体销毁验收。完整 UI 导出与预览视觉 = **MANUAL_REQUIRED**。

---

## 9. 未验证场景（MANUAL_REQUIRED）

1. 真机导出中关 UI / 打开其他 Screen / 对话框叠层。  
2. 导出中途切工程后旧快照 close 的完整客户端帧。  
3. 世界加载损坏重试的 Fabric 全事件序。  
4. 预览实体在绑定缺失时的画面消失。

---

## 10. 冻结模块保护

B.3 / Sodium / Iris、容器虚实交接、World Coordinator、Journal、Chunk IO Barrier、BE NBT、COMMITTED、Schema/Archive v2、紧凑序列化、自动保存 Dirty、摄像机、音频、片段定位、动画/IK/路径/混合数学、粒子导出阻断 — **均未修改**。  
未删除世界共享演员资产库；未进入 Phase 2.8-C。

---

## 11. 真机验收清单（精简）

1. 导出中关闭 Director → 导出画面演员保留 → 结束后无残留启用运行时。  
2. 导出结束时若已打开新工程，旧导出收尾不关掉新工程演员。  
3. 叠层/临时界面不应单独导致演员被清（会话仍有效时）。  
4. 工程 A/B 同 UUID 不同 tempo：切换后采样/步态时钟跟当前工程。  
5. 绑定侧删除演员后，不得悄悄用全局库同 UUID 顶替。  
6. 故意破坏世界时间线加载 → 不出现旧世界演员在新世界更新；修复后重进可恢复。

---

## 12. 全量构建结果

命令：`.\gradlew.bat test build --rerun-tasks`

| 指标 | 值 |
|---|---|
| 测试总数 | **3,176** |
| 通过 | **3,173** |
| 失败 | **0** |
| 错误 | **0** |
| 跳过 | **3**（FFmpeg） |
| 套件数 | **510** |
| 耗时 | **4m 11s**（`BUILD SUCCESSFUL`） |
| 产物 | `build/libs/director-1.0.0.jar` / `director-1.0.0-sources.jar` |

---

**停止条件**：本轮收尾完成并提交后停止；等待独立审查与真机验收；禁止扩大范围。
