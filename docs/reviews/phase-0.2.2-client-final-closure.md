# Phase 0.2.2 — 客户端生命周期最终小范围修复

## 修改前 HEAD

`c9e72fd94cf1b940bdebbb8e80b57068cc4ee1cc`

## 逐项处理结果

| 编号 | 结果 | 说明 |
|------|------|------|
| DIR-004-01 | FIXED | `beginForceDeactivate`：`wasActive` → `Pending.all()`；Inactive+Pending → 仅重试失败步 |
| DIR-004-02 | FIXED | disconnect 区分客户端级（input/selection）与世界级（season）；明确放弃日志；去掉冗余中间赋值 |
| DIR-004-03 | FIXED | 生产路径改用 `UseKeyPhysicalState`（GLFW 读绑定 Use 键）；保留自定义绑定；未新建全局回调 |
| DIR-004-04 | FIXED | `DirectorModeSessionTest` 覆盖生产状态转换（含重新激活后完整清理） |

## 实际修改文件

- `src/main/java/com/director/client/DirectorModeSession.java`（新增）
- `src/main/java/com/director/client/UseKeyPhysicalState.java`（新增）
- `src/main/java/com/director/client/DirectorClientController.java`
- `src/main/java/com/director/client/DirectorClient.java`
- `src/test/java/com/director/client/DirectorModeSessionTest.java`（新增）
- `src/test/java/com/director/client/UseKeyPhysicalStateTest.java`（新增）
- `docs/reviews/phase-0.2.2-client-final-closure.md`

## 关键状态转换说明

### Active → Inactive（真正退出）

`wasActive == true` 时始终 `Pending.all()`，即使上一轮仍有 input pending。重新激活期间新建的选区/季节效果会在下次退出时被清理。

### Inactive + Pending（同次退出重试）

仅执行 `pendingSteps` 中仍失败的步骤；已成功步骤跳过。

### Inactive + No Pending

`forceDeactivate` 直接返回，不跑重型清理。

### Activate

不丢弃 pending；激活前有限重试一次；仍失败则 warn 并保持 pending。

### Disconnect

1. 客户端级：selection + input 必跑（互不跳过）  
2. 输入失败：warn + 再尝试一次 `restoreDefaults`，然后放弃跨世界重试  
3. 世界级季节：世界仍在则 clear 一次，否则记 info 放弃  
4. `clearAllPending()` — 旧世界清理不得进入新世界  

### Soft-deactivate

`DirectorScreen` 打开时忽略 soft-deactivate / `setHideCrosshair` 反复切换（保留）。

### 右键（DIR-004-03）

调查结论：项目内多处已用 `glfwGetMouseButton` 规避 Screen/ImGui 下 KeyBinding 失真；`useKey.isPressed()` 在 GUI 打开时可能对仍按住的物理键返回 false，从而误清 `suppressUntilRelease`。

修复：`UseKeyPhysicalState` 通过反射读取 KeyBinding 的 `boundKey`，对 MOUSE/KEYSYM 查询 GLFW；保留用户自定义 Use 键；失败时回退 `isPressed()`。真机仍需确认 Screen/失焦交接。

## 新增测试及实际运行结果

| 测试 | 覆盖 |
|------|------|
| `DirectorModeSessionTest` | 首次全量清理、单步失败、同次重试、**重新激活后再退出全量清理**、activate 保留 pending、disconnect 废弃 season、无 pending 重复退出 noop、soft-deactivate 规则 |
| `UseKeyPhysicalStateTest` | 物理按住 vs 误报松开与 suppress 契约说明 |

```text
./gradlew.bat test build
BUILD SUCCESSFUL
```

## 未解决问题

| 项 | 状态 |
|----|------|
| 世界切换身份校验 / 本地写入权限统一门禁 | DEFERRED → Phase 0.3 |
| DIR-004-03 Screen/失焦/ImGui 下 GLFW 与 KeyBinding 完整真机矩阵 | 待人工验证（代码已改为物理优先） |
| `boundKey` 反射依赖 Yarn 字段名；映射变更时回退 `isPressed()` | 已知限制 |

## 人工测试要求

1. 退出时人为制造清理失败后重新打开再退出：选区工具与季节效果均应被清理（不全量跳过）。  
2. 打开 Director 后仍按住 Use 键关闭：不立刻重开；松开再按才打开。  
3. 打开其它 GUI / 失焦后再回游戏：确认不会因 KeyBinding 误复位而误开或吞键。  
4. 自定义 Use 键（非默认 RMB）仍可打开编辑器。  
5. UI 打开时相机 owner 切换：无 soft-deactivate 抖动 / FPS 暴跌。  
6. 退世界再进新世界：无旧季节清理副作用；鼠标光标模式正常。

## 可能的回归风险

- 每次 Active→Inactive 全量清理：季节 clear 更频繁（正确性优先；仍非每 tick）。  
- GLFW 物理读取在无窗口/早期启动时回退 KeyBinding。  
- disconnect 上放弃失败的 input pending：依赖二次 `restoreDefaults`；极端失败需人工看光标。

## 本轮结束

Phase 0.2.2 完成。不自动进入 Phase 0.3。
