# Phase 0.2.1 — 客户端生命周期收尾整改

## 修改前 HEAD

`60ac82362b324d06bfadf3760cd22c5bd24e0394`

Phase 0.2-A 有条件通过后的小范围收尾；未进入 Phase 0.3。

## 逐项处理结果

| 编号 | 结果 | 说明 |
|------|------|------|
| DIR-003-01 | FIXED | `canFinalizeOpen`：ImGui / player / world / 录制 / `currentScreen==null` |
| DIR-003-02 | FIXED | `EventRegistrationState`：NONE → COMPLETE / FAILED；失败不重试 |
| DIR-003-03 | FIXED | `wireAndPublish(local, Consumer)` 接缝；真实顺序/失败/重试测试 |
| DIR-003-04 | FIXED | `observe(pressed, armAllowed)`；无工具/录制不再 `reset()` 清历史 |
| DIR-003-05 | FIXED | 阻塞期松开清除 suppress；解除阻塞仍按住不产生上升沿 |
| DIR-003-06 | FIXED | `Pending` 分步重试；activate 不清 pending；disconnect 废弃旧世界清理 |
| DIR-003-07 | FIXED | README `cd Director_Mod` |

## 实际修改文件

- `src/main/java/com/director/client/DirectorClient.java`
- `src/main/java/com/director/client/DirectorClientController.java`
- `src/main/java/com/director/client/DirectorModeCleanup.java`
- `src/main/java/com/director/client/UseKeyEdgeTracker.java`
- `src/main/java/com/director/core/DirectorServices.java`
- `src/test/java/com/director/client/UseKeyEdgeTrackerTest.java`
- `src/test/java/com/director/client/DirectorModeCleanupTest.java`
- `src/test/java/com/director/core/DirectorServicesPublishOrderTest.java`
- `README.md`
- `docs/reviews/phase-0.2.1-client-lifecycle-closure.md`

未修改 Gizmo / Camera Graph / UI Scale 相关模块。

## 关键行为变化

### 打开编辑器门禁

`openDirectorScreen` 与延迟主线程的 `setScreenSafely` 共用 `canFinalizeOpen`：就绪、ImGui、player、world、非录制、无其它 Screen。失败不打印 “opened successfully”。

### 事件注册

仅 `registerEventHandlers`（JOIN + 若干 END_CLIENT_TICK）受三态保护。DISCONNECT/CHUNK/CLIENT_STOPPING 仍在 `onInitializeClient` 直接注册。部分失败 → FAILED，进程内不再重试。

### 右键

按键历史与 arm 分离。长按右键切到 Director 工具或结束录制不会打开编辑器。关闭界面后仍按住需松开再按；其它界面期间松开会解除 suppress。

### 清理交接

`Pending` 记录失败步骤；重试只跑 pending 步骤。`activateDirectorMode` 先有限重试一次，**不**无条件 `cleanupPending=false`。`onClientDisconnect` 有限重试后清空 pending，避免旧世界季节清理带入新世界。soft-deactivate 保护保留。无每 tick 重试。

### 服务发布测试

`wireAndPublish` 在 wire 回调期间断言未发布；wire 抛错不发布并可重试；故意先发布再 wire 的探针会失败。

## 新增和修改的测试

| 测试 | 覆盖 |
|------|------|
| `UseKeyEdgeTrackerTest` | 长按切 arm、录制结束、阻塞期松开、解除阻塞仍按住 |
| `DirectorModeCleanupTest` | 选择性重试、activate 不清 pending、废弃 season、瞬态失败重试 |
| `DirectorServicesPublishOrderTest` | 真实 wireAndPublish、失败不发布、顺序探针 |

未伪造 Minecraft / OpenGL 初始化成功。

## 实际构建结果

```text
./gradlew.bat test build
BUILD SUCCESSFUL
```

## 未解决问题

| 项 | 状态 |
|----|------|
| 统一本地世界打开门禁 / 写入权限 | DEFERRED → Phase 0.3 |
| `DirectorClientController` 需 MinecraftClient，activate/disconnect 完整路径以逻辑单测 + 人工验收为主 | 已知限制 |

## 人工测试要求

1. 长按右键再切到 Director 工具：不打开编辑器；松开再按才打开。
2. 录制中按住右键，结束录制后仍按住：不打开；松开再按才打开。
3. 关闭 Director 后仍按住右键：不立刻重开；松开再按正常。
4. 其它界面打开期间松开右键，关闭该界面后再按：可正常打开（不被 suppress 吞掉）。
5. 异步/录制/其它 Screen 打开期间：不得覆盖其它界面打开 Director。
6. 退出清理异常后重新打开 UI：不应静默丢弃 pending；soft-deactivate 无 FPS 抖动回归。
7. 退世界后再进新世界：无旧世界季节清理副作用。

## 可能的回归风险

- `canFinalizeOpen` 要求 `world != null`：极短窗口无世界时无法打开（预期）。
- 事件注册 FAILED 后需重启客户端才能重试（刻意）。
- disconnect 最终清空 pending：若 input 恢复在 disconnect 仍失败，依赖 disconnect 路径上的其它清理；不再跨世界重试。

## 本轮结束

Phase 0.2.1 完成。等待独立验收，不自动进入 Phase 0.3。
