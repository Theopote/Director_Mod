# Phase 0.3.1 — 世界生命周期、输入恢复与权限边界

## 修改前 HEAD

`9c3c21b1a9c4ac72afbf2ff5558b1ef4526e1cb3`

## 逐项处理结果

| 编号 | 结果 | 说明 |
|------|------|------|
| DIR-005-01 | FIXED | `KeyBindingAccessor` Mixin 替代反射/按类型猜字段；已注册客户端 mixin |
| DIR-005-02 | FIXED | `PressState` DOWN/UP/UNKNOWN；失焦/未绑定/SCANCODE→UNKNOWN；不误清 suppress |
| DIR-005-03 | FIXED | `ClientInputRecovery` 与世界级清理解耦；JOIN 有限重试；激活清 stale recovery |
| DIR-005-04 | FIXED | `EditorOpenRequest` 捕获 worldId+playerId；延迟 `setScreen` 复检；权限仅梳理 |
| DIR-005-05 | FIXED | 物理状态/恢复/跨世界请求等生产路径测试 |

未验证项不得标完全通过：Screen/ImGui/失焦真机矩阵仍需人工确认（代码路径已就绪）。

## 修改文件清单

### 新增

- `src/main/java/com/director/mixin/accessor/KeyBindingAccessor.java`
- `src/main/java/com/director/client/ClientInputRecovery.java`
- `src/main/java/com/director/client/LocalWorldBoundary.java`
- `src/test/java/com/director/client/ClientInputRecoveryTest.java`
- `src/test/java/com/director/client/EditorOpenRequestTest.java`
- `docs/reviews/phase-0.3.1-world-lifecycle.md`

### 修改

- `src/main/resources/director.client.mixins.json`
- `src/main/java/com/director/client/UseKeyPhysicalState.java`
- `src/main/java/com/director/client/UseKeyEdgeTracker.java`
- `src/main/java/com/director/client/DirectorClient.java`
- `src/main/java/com/director/client/DirectorClientController.java`
- `src/main/java/com/director/client/DirectorModeSession.java`
- `src/test/java/com/director/client/UseKeyPhysicalStateTest.java`
- `src/test/java/com/director/client/UseKeyEdgeTrackerTest.java`
- `src/test/java/com/director/client/DirectorModeSessionTest.java`

未改动 Gizmo / Camera Graph / Timeline / UI Scale / 导出（工作区另有无关 UI 脏文件，未纳入本轮）。

## 世界生命周期调用链

```text
openDirectorScreen
  → EditorOpenRequest.capture(worldId, playerUuid)
  → canFinalizeOpen(client, request)
  → [off-thread] client.execute → setScreenSafely(client, request)
       → canFinalizeOpen 复检 worldId/player/录制/Screen/ImGui
       → 不一致则中止（旧世界请求不得打开新世界）

DISCONNECT
  → useKeyEdge.reset
  → Controller.onClientDisconnect
       → 世界级 selection+season 一次清理后 abandon
       → 客户端 input restore；失败 → ClientInputRecovery.markFailed
  → 其它世界预览/季节 clear（既有）

JOIN
  → Controller.onClientJoin
       → ClientInputRecovery.tryRecover（会话/UI 打开时跳过）
```

## 输入恢复状态转换

```text
disconnect input fail → recovery.pending=true
JOIN (or later join) → tryRecover (max 3)
  success → clear
  fail ×3 → abandon + warn log
activateDirectorMode → recovery.clear（新编辑会话拥有输入，不跑旧恢复）
DirectorScreen open / session active → 跳过恢复
```

世界级 season/selection：disconnect 后禁止跨世界重试。

## 测试覆盖及实际运行结果

| 测试 | 覆盖 |
|------|------|
| `UseKeyPhysicalStateTest` | MOUSE/KEYSYM/SCANCODE/unbound/unfocused → PressState |
| `UseKeyEdgeTrackerTest` | UNKNOWN 不解除 suppress；失焦后仍按住无虚假 rising edge |
| `ClientInputRecoveryTest` | 有限重试、会话保护、clear |
| `EditorOpenRequestTest` | 世界/玩家不一致拒绝 |
| `DirectorModeSessionTest` | disconnect 世界级 abandon（更新） |

```text
./gradlew.bat test build
BUILD SUCCESSFUL
```

remap JAR 已由 `:remapJar` / `:build` 生成。

## 尚未解决 / Phase 0.3.2 候选

| 项 | 说明 |
|----|------|
| 统一写入权限框架 | `LocalWorldBoundary.suggestsLocalWorldMutation` 仅梳理；真正 host/权限仍在 LocalWorldEdit / Commands |
| 远程服打开 UI 策略 | 当前仍允许打开（debug 日志）；写入仍被既有边界挡住 |
| SCANCODE 绑定真机 | UNKNOWN — 需人工测自定义扫描码 Use 键 |
| 维度切换 vs 同存档 | `WorldIdentifier` 同存档跨维度共享 ID；维度级取消打开未单独做（同存档合法） |
| 工作区无关脏文件 | UITheme / TimelineRenderer / UiScaleAndFontTest — 非本轮，勿混提交 |

## 需要人工验证的场景

1. 正式 remap JAR：自定义 Use 键（非默认 RMB）打开编辑器。  
2. Director/其它 Screen 打开时按住 Use 键关闭后：不立刻重开；失焦再聚焦仍按住：不虚假打开。  
3. 退出世界时输入恢复失败：进新世界后 JOIN 有限恢复；打开 Director 后旧恢复不抢输入。  
4. 异步打开期间快速换世界：旧请求不得打开新世界 UI。  
5. soft-deactivate / 相机 owner：无 FPS 回归。

## 本轮结束

Phase 0.3.1 完成。等待独立代码验收，**不**自动进入 Phase 0.3.2。
