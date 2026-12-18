# Phase 0.3.2 — 世界资源生命周期与权限边界

## 修改前 HEAD

`495211ad62a35de33b969a63d318c0bf53f8fef6`

## 逐项结果

| 编号 | 结果 | 说明 |
|------|------|------|
| DIR-006-01 | FIXED | UNKNOWN 后须可靠 UP；换绑重置历史 |
| DIR-006-02 | FIXED | `sample`/`fromPolled` 共用 `resolve`；SCANCODE→UNKNOWN（文档限制）；Accessor 失败节流日志 |
| DIR-006-03 | FIXED | `WorldPlaySession` generation + dimensionId；`EditorOpenIdentity` 共享判断 |
| DIR-006-04 | FIXED | 测试调用 `EditorOpenIdentity` / `resolve`，不再复制算法 |
| DIR-006-05 | AUDITED | 资源矩阵见下；本轮未发现需改代码的跨会话泄漏证据（pending≠释放已在 0.3.1 分离） |
| DIR-006-06 | AUDITED | 权限矩阵见下；写入仍以 LocalWorldEdit host+creative 为最终门禁；未新建远程写入协议 |
| DIR-006-07 | KEPT | soft-deactivate / FPS / Services / 门禁 / cleanup / 工具识别均保留 |

## 实际修改文件及方法

| 文件 | 变更 |
|------|------|
| `UseKeyEdgeTracker.java` | `requireReliableUp`；bindingToken 换绑 |
| `UseKeyPhysicalState.java` | `resolve(...)` 生产共用；bindingToken；Accessor 节流 |
| `WorldPlaySession.java` | 新增；DISCONNECT/STOPPING `bump()` |
| `EditorOpenIdentity.java` | 新增纯身份匹配 |
| `DirectorClient.java` | `EditorOpenRequest` + session/dimension；工具 tick 传 bindingToken |
| `LocalWorldBoundary.java` | Capability 策略矩阵 |
| 相关 `*Test.java` | 共用生产逻辑的回归 |

无关 Camera Graph 工作区改动已 stash，未纳入本轮。

## 关键行为

### 按键

UP → UNKNOWN → DOWN：**不打开**；须再 UP → DOWN 才打开。  
换绑：清空历史并 `requireReliableUp`。  
SCANCODE：始终 UNKNOWN（工具右键路径不触发）；C 键等 KeyBinding 入口仍可用。

### 延迟打开

请求捕获：`worldId` + `playerId` + `sessionGeneration` + `dimensionId`。  
退出世界 `WorldPlaySession.bump()` 后，同存档同玩家的旧请求 `matches` 失败。

## 世界资源生命周期矩阵（审查）

| 资源 | 创建/持有 | 范围 | 清理入口 | 失败策略 | 跨世界风险 | 证据 |
|------|----------|------|----------|----------|------------|------|
| Selection tool | SelectionManager | 世界/会话 | DISCONNECT + Controller | warn / abandon | 低（deactivate + null world） | DirectorClient DISCONNECT |
| Season effects | SeasonWorldEffects | 世界 | DISCONNECT execute clear + Controller | abandon | 低 | DirectorClient / Controller |
| Actor world previews | ActorRuntimeController | 世界 | DISCONNECT / STOPPING clearWorldPreviews | 独立 try | 低 | DirectorClient |
| Section invalidation | ClientSectionInvalidation | 世界 | DISCONNECT reset | try/warn | 低 | DirectorClient |
| Client input (cursor) | DirectorInputSystem | 客户端 | ClientInputRecovery | 有限 3 次 | N/A（故意跨世界） | Controller |
| Use-key edge | UseKeyEdgeTracker | 客户端 | DISCONNECT reset | — | N/A | DirectorClient |
| Play session gen | WorldPlaySession | 连接会话 | bump on DISCONNECT | — | 用于作废延迟任务 | 新增 |
| ImGui / readiness | DirectorServices | 客户端进程 | 启动生命周期 | 门禁拒绝打开 | 不每世界销毁 | 既有 |
| Camera DoF | CameraDepthOfField | 客户端 | CLIENT_STOPPING | try | 不每世界销毁 | DirectorClient |

本轮**未**引入每 tick 全量扫描。清除 pending ≠ 释放：输入恢复已独立于 world pending（0.3.1）。

## 世界写入权限矩阵（审查）

| 操作 | 打开编辑器 | 单人/集成主机 | LAN 客户端 | 远程服 | 最终保护 |
|------|------------|---------------|------------|--------|----------|
| 打开 UI | 需要 player+world | 允许 | 允许 | 允许 | `canOpenEditorUi` |
| 项目/相机/预览/导出 | UI 打开即可 | 允许 | 允许 | 允许（客户端） | 无方块写 |
| 改方块/体素 | — | host+creative+同维 | 否 | 否 | `LocalWorldEdit.run` permission |
| 服务端命令 | — | host 等既有检查 | 否 | 服从服务端 | DirectorCommands |
| 时间/天气 UI | 见 DirectorScreen getServer | 有集成服时 | 视入口 | 无 server 则受限 | 各调用点 |

`LocalWorldBoundary.allows(Capability)` 描述策略；**不**把 `getServer()!=null` 当成完整写入权。未新增远程世界编辑协议。

## 测试及构建结果

```text
./gradlew.bat test build
```

客户端专项与全量测试在 stash 无关 Camera Graph 改动后执行；`remapJar` 随 build 生成。

新增/更新：`UseKeyEdgeTrackerTest`（UNKNOWN→DOWN）、`UseKeyPhysicalStateTest`（resolve）、`EditorOpenRequestTest`（session/dimension）、`WorldPlaySessionTest`、`ClientInputRecoveryTest`（会话不被抢占）。

## 未解决问题 / 人工验证

1. SCANCODE Use 键：工具右键打开不可用（已知限制）。  
2. 正式 JAR 自定义 Use 键 + 失焦聚焦真机矩阵。  
3. 同存档退出再进：旧延迟打开不得执行。  
4. 维度切换：旧请求拒绝。  
5. 远程服：UI 可开、写方块仍被 LocalWorldEdit 拒绝。  
6. stash 中的 Camera Graph WIP 需用户自行恢复，勿与本轮混提。

未经真机测试，不宣称真机通过。

## 本轮结束

Phase 0.3.2 完成。等待独立验收，**不**自动进入 Phase 1。
