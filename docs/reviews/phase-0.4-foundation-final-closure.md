# Phase 0.4 — 基础设施最终收尾

## 1. 修改前 HEAD

工作区在启动本轮时的提交：`dcd0d8d1f439d0af30de14197d4294d9124065c8`  
（含已推送的 Phase 0.3.2 `369d601c` 及其后的 Camera Graph 相关提交；**本轮不修改 Camera Graph**。）

审查基准（任务书）：`369d601c6ca5413edbaa7cadb2aa413774950cc2`

## 2. DIR-007-01 ～ DIR-007-06 逐项结果

| 编号 | 结果 | 说明 |
|------|------|------|
| DIR-007-01 | FIXED | 焦点/类型/按键合法性在 GLFW 轮询之前校验；`sample()` 一次返回状态+bindingToken；KEYSYM 白名单；非法/失焦不调用 poll |
| DIR-007-02 | FIXED | 构造与 `reset()` 默认 `requireReliableUp=true`；首次/reset 后 DOWN 不打开 |
| DIR-007-03 | FIXED | `EditorOpenRequest` 增加短生命周期 `worldRef`/`playerRef`；`matchesFull` 比较对象身份 |
| DIR-007-04 | FIXED | 删除误导性 `Capability`/`allows()`；保留 Layer-1 事实方法；写入仍走 LocalWorldEdit / 命令 host 检查 |
| DIR-007-05 | AUDITED | 完整资源矩阵见 §5；无充分代码证据的泄漏/跨世界提交未改产品代码 |
| DIR-007-06 | KEPT | Services 延迟发布、打开门禁、工具识别、UNKNOWN 保护、cleanup 分离、Camera soft-deactivate / FPS 未触碰 |

## 3. 实际修改文件与方法

| 文件 | 变更 |
|------|------|
| `UseKeyPhysicalState.java` | `Sample` 记录；`canPoll`/`isValidKeysym`；`sampleValidated` 测试缝；合并 sample+token；删除 `bindingToken()`/`fromPolled` |
| `UseKeyEdgeTracker.java` | 默认 `requireReliableUp=true`；`reset()` 亦置 true |
| `EditorOpenIdentity.java` | `matchesLiveObjects` / `matchesFull` |
| `DirectorClient.java` | 单次 `Sample`；`EditorOpenRequest` 捕获 world/player 引用 |
| `LocalWorldBoundary.java` | 删除 Capability/allows；澄清三层语义 |
| `UseKeyPhysicalStateTest.java` | 非法参数不调用 poll 的回归 |
| `UseKeyEdgeTrackerTest.java` | 首次/reset/GUI 释放/失焦恢复 |
| `EditorOpenRequestTest.java` | 对象替换、A→B→A 维度往返 |

## 4. 关键代码问题及修复依据

### DIR-007-01

原先 `sample()` 先 `glfwGetMouseButton`/`glfwGetKey`，再在 `resolve()` 判合法性。  
现：无焦点 / 非法类型编号 → 直接 `UNKNOWN`，**不**调用注入的 poll。KEYSYM 使用区间白名单（非 `0..KEY_LAST` 连续范围）。

### DIR-007-02

`wasPressed=false` + `requireReliableUp=false` 时，进入世界时长按会被当成 rising edge。  
现：构造与 reset 均要求先可靠 UP。

### DIR-007-03

仅凭 worldId/playerId/session/dimension 时，同 UUID 新玩家对象、同维度新 `ClientWorld`、A→B→A 可能在调度窗口内误匹配。  
现：短生命周期引用身份比较；**不**改 `WorldIdentifier` 持久语义。

### DIR-007-04

`allows(Capability)` 无生产调用且命名像最终授权 → 删除。  
最终写入仍：`LocalWorldEdit.run`（同 server、同维、creative、`isHost`）；`DirectorCommands.change`（host）；时间/天气入口在有集成服时写 server world，远程无 server 则仅客户端预览路径。

## 5. 世界资源生命周期完整矩阵

| 资源 | 类 / 方法 | 创建 | 持有者 | 范围 | 释放 | 跨世界保留 | 异常清理 | 旧异步→新世界 |
|------|-----------|------|--------|------|------|------------|----------|---------------|
| Selection tool | `DirectorServices.selection().deactivateCurrentTool` | 工具激活 | SelectionManager | 世界/会话 | DISCONNECT | 否 | try/warn | N/A |
| Season effects | `SeasonWorldEffects.clear` | 时间轴季节 | 静态/会话 | 世界 | DISCONNECT `client.execute` + Controller | 否 | try/warn；pending≠释放（0.3.1） | execute 任务仍检查世界清理路径 |
| Actor world preview | `ActorRuntimeController.clearWorldPreviews` → `ActorPreviewManager.disconnectWorld` | `tickWorld` / 同步 | Controller 单例 | 世界 | DISCONNECT / CLIENT_STOPPING | 否 | try/warn | 预览与真实实体分界：`ActorPosePreview`，非世界生成实体写入 |
| Section invalidation | `ClientSectionInvalidation.reset` | chunk 事件 | 单例 | 世界 | DISCONNECT | 否 | try/warn | N/A |
| Client input (cursor) | `ClientInputRecovery` | 退出 Director 模式 | Controller | **客户端** | 有限重试 | **是（故意）** | 与 world pending 分离 | N/A |
| Use-key edge | `UseKeyEdgeTracker.reset` | 客户端 tick | DirectorClient | 客户端 | DISCONNECT / player==null | N/A | requireReliableUp | N/A |
| Play session gen | `WorldPlaySession.bump` | 连接 | 静态 | 连接会话 | DISCONNECT / STOPPING | 否（作废旧请求） | — | 延迟打开 `matchesFull` 失败 |
| Editor open delay | `EditorOpenRequest` + `canFinalizeOpen` | `openDirectorScreen` | 请求对象 | 短生命周期 | 门禁失败则不 setScreen | 否 | 退出/换 GUI/录制均拒 | 对象身份 + session |
| ImGui / readiness | `DirectorServices` / `ClientEditorReadiness` | 客户端启动 | 进程 | 进程 | 不每世界销毁 | 是 | 门禁拒绝打开 | N/A |
| Camera DoF | `CameraDepthOfField.close` | 启用 DoF | 静态 GPU | 客户端 | CLIENT_STOPPING | 是（进程级） | try/warn | N/A |
| Static section GPU | `StaticSectionMeshRenderer.release` → `SectionGpuBufferCache` | 动画网格 | 静态 | 客户端/网格 epoch | CLIENT_STOPPING | 否意图 | try/warn | epoch 使旧 mesh 失效 |
| 方块预览及渲染缓存 | `ToolPreviewManager`（`clearPreview`/`previewMeshCache`）、`BlockOutlineMeshCache` | 选择工具拖拽 | 单例 | 工具会话 | 工具 deactivate / clear* | 不主动跨世界；DISCONNECT 经 selection deactivate | 工具 clear 路径 | MagicWand `client.execute(clear…)`：任务仅清预览，不写世界 |
| Actor 预览 vs 实体 | `ActorPosePreview` / `ActorPreviewManager` | 预览同步 | Controller | 世界 | `clearWorldPreviews` | 否 | disconnectWorld | 不经 LocalWorldEdit 写方块 |
| 相机临时状态 | `PlayerCameraRecorder.disconnect`；`TimelineCameraController.clearPreviewState`；UI `UISessionState` | 录制/预览/开屏 | 各单例/屏 | 会话 | DISCONNECT / 关屏 restore | 录制态否；UI 状态关屏清 | try/warn | 延迟 restore 在 `tickPendingRestore` 需 world≠null |
| 异步加载 | `DirectorRuntimeResourcePack.scheduleReload`（debounce + request id） | 自定义模型资源 | 静态 executor | 客户端资源 | cancel 旧 future；request≠pending 则丢弃 | 进程级 pack | completed(failure) | 旧 request 被 pendingRequest 门禁丢弃 |
| 自定义模型与纹理 | `CustomModelResourceCache.loadForCurrentWorld`；`ActorSkinTextureManager`；runtime pack | 世界存档路径 | 单例+磁盘 | 世界 key | worldKey 变化 `entries.clear()` | 磁盘按世界；内存随 key 切换 | 加载失败 warn | 新世界 reload 清空内存条目 |
| GPU 资源 | `SectionGpuBufferCache.close`；DoF `lensBuffer`；VoxelRenderer allocator | 渲染 | 缓存/静态 | 客户端 | STOPPING / invalidate | 否 | close 迭代 | N/A |
| 延迟任务 | `client.execute`（季节、打开编辑器、MagicWand clear、资源 reload） | 各处 | MC 主线程队列 | 任务寿命 | 门禁 / request id / world null | 否（有身份或仅清理） | 见各入口 | EditorOpen 有完整身份；reload 有 request id |
| 世界级缓存 | `CustomModelResourceCache`；`ClientSectionInvalidation` | 见上 | 单例 | 世界 | DISCONNECT / worldKey | 缓存文件按世界 | — | — |
| 事件监听器 | Fabric `DISCONNECT`/`CHUNK_*`/`CLIENT_STOPPING`/`END_CLIENT_TICK` 在 `DirectorClient` | `onInitializeClient` | 静态注册 | 进程 | 不注销（Fabric 常规） | 监听器跨世界；**回调内**清世界资源 | 各回调 try | N/A |
| 待提交结果 | `DirectorModeSession` pending；`PlaceVoxelCommand`/`DeleteWorldBlocksCommand` 经 `LocalWorldEdit.run` | 编辑命令 | 命令对象 | 操作寿命 | gate AtomicBoolean；超时 join | 否 | permission/dimension require | server+level+player 再校验 |

未发现需为本轮引入新资源框架的代码证据问题。SCANCODE Use 键仍为文档限制。

## 6. 权限操作实际调用链

| 操作 | Layer 1/2 | Layer 3（最终） |
|------|-----------|-----------------|
| 打开编辑器 | `canOpenEditorUi` + readiness + ImGui | 无世界写入 |
| 远程 UI / 项目 / 相机 / 时间轴预览 | 允许无集成服 | 无 `LocalWorldEdit` |
| 删方块 / 体素放置 | 调用方传 server/level/player | `LocalWorldEdit.run`：同 `client.getServer()`、同维、creative、`isHost` |
| Director 配置命令 | 服务端命令源 | `DirectorCommands.change`：player + host；非远程协议 |
| 时间冻结 / 恢复 | `TimelineWorldController`：`getServer()!=null` 才改 GameRules | 无 server → Mixin/客户端标记；**不**等同方块写入权 |
| UI 开关屏时间天气 restore | `DirectorScreen`：有 server 写 overworld；始终可写 client.world 显示态 | 会话恢复，非通用编辑 API |
| Actor 预览 | 客户端预览实体 | 非服务器生成权威实体写入路径 |

未发现仅凭 `getServer()!=null` 即绕过 host/creative 写入方块的路径。时间/天气在集成服上改 gamerule/time 是既有产品行为，本轮未改。

## 7. 新增及保留的回归测试

- `UseKeyPhysicalStateTest`：resolve；canPoll 空隙；**失焦/非法 KEYSYM/SCANCODE 不调用 poll**；合法绑定调用一次  
- `UseKeyEdgeTrackerTest`：首次 DOWN；reset→DOWN；UNKNOWN→DOWN；换绑；GUI 内 UP 解除 suppress；失焦恢复  
- `EditorOpenRequestTest`：session/dimension；**player/world 对象替换**；A→B→A；null 引用  
- 保留：`WorldPlaySessionTest`、`ClientInputRecoveryTest` 等既有客户端测试  

测试均调用生产 `resolve` / `sampleValidated` / `EditorOpenIdentity` / `UseKeyEdgeTracker`，不复制算法。

## 8. Gradle 构建结果

```text
.\gradlew.bat test build
BUILD SUCCESSFUL in 36s
9 actionable tasks: 5 executed, 4 up-to-date
```

含全量 `test`、`remapJar`、`build`。未进行 Minecraft 真机测试，**不宣称真机通过**。

## 9. 未解决问题及人工验证

1. SCANCODE 绑定的 Use 键：物理采样 UNKNOWN（文档限制）；C 键入口仍可用。  
2. 真机：失焦/换绑/长按进入世界/同存档重进/维度往返 的打开编辑器矩阵。  
3. 时间/天气在集成服上的 gamerule 写入仍依赖 `getServer()!=null`（既有行为；非方块 LocalWorldEdit 路径）。  
4. Camera Graph WIP 已在后续提交中，勿与本轮基础设施 diff 混淆审查。  
5. MagicWand 异步 clear、资源 pack debounce：有门禁，建议真机快速切世界时观察预览/贴图是否偶发错乱（当前无泄漏证据）。

## 10. 是否建议结束 Phase 0

**建议结束 Phase 0。**

本轮消除了明确的输入顺序问题、首次长按误触发、延迟打开对象身份缺口，以及易误用的权限抽象。资源矩阵已按代码证据补齐；未发现必须立刻修的崩溃、跨世界写入或权限绕过。  
低优先级限制（SCANCODE、时间 gamerule 主机假设）可保留至后续版本。

完成本轮后**停止修改**，等待独立验收，**不**自动进入 Phase 1。
