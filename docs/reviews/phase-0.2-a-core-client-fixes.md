# Phase 0.2-A — 核心初始化与客户端基础逻辑优化

## 修改前 HEAD

`62051a593034cc09018f95fc5754bc082848988a`

审查基线：`c611a0bd54e6add200294442da59fa38cf4cb70b`

目标文件相对基线无既有修复冲突，按任务书执行修改。

## 逐项处理结果

| 编号 | 结果 | 说明 |
|------|------|------|
| DIR-002-01 | FIXED | 客户端就绪门禁、`imguiOrNull`、事件注册幂等、失败日志节流、安全清理 |
| DIR-002-02 | FIXED | 先 `wireUiSelection` 再发布 `instance`；接线失败不暴露已初始化 |
| DIR-002-03 | FIXED | 删除双缓存与防抖；右键上升沿；单一打开路径 |
| DIR-002-04 | FIXED | 删除错误多人/延迟判断；统一世界门禁 DEFERRED → Phase 0.3 |
| DIR-002-05 | FIXED | 分步独立清理 + `cleanupPending` 可重试；保留 soft-deactivate |
| DIR-002-06 | FIXED | 仓库 URL、Issues、去掉 Discord/Wiki/library badge、版本说明对齐 |

## 实际修改文件

### 修改

- `src/main/java/com/director/client/DirectorClient.java`
- `src/main/java/com/director/client/DirectorClientController.java`
- `src/main/java/com/director/core/DirectorServices.java`
- `src/main/java/com/director/DirectorMod.java`
- `src/main/resources/fabric.mod.json`
- `README.md`

### 新增

- `src/main/java/com/director/client/ClientEditorReadiness.java`
- `src/main/java/com/director/client/UseKeyEdgeTracker.java`
- `src/main/java/com/director/client/DirectorModeCleanup.java`
- `src/test/java/com/director/client/ClientEditorReadinessTest.java`
- `src/test/java/com/director/client/UseKeyEdgeTrackerTest.java`
- `src/test/java/com/director/client/DirectorModeCleanupTest.java`
- `src/test/java/com/director/core/DirectorServicesPublishOrderTest.java`
- `docs/reviews/phase-0.2-a-core-client-fixes.md`

## 关键逻辑变化

### DIR-002-01

- `ClientEditorReadiness` 区分：`imguiServiceCreated` / `imguiBackendReady`（打开编辑器硬门禁）与 `shortcutsReady`（失败不误报完整成功）。
- `openDirectorScreen` / `setScreenSafely` 使用 `imguiOrNull()`，禁止在 try 外访问未创建服务。
- `registerEventHandlers` 由 `eventsRegistered` 保护，只注册一次。
- 打开被拒日志只打一次，成功打开后复位。
- `DISCONNECT` / `CLIENT_STOPPING` 各清理步骤独立 try/catch。

### DIR-002-02

- `initialize()`：构造局部 `DirectorServices` → `wireAndPublish(local)`（内部先 wire 再 `instance = local`）。
- `wireUiSelection` 抛错时 `instance` 保持 null，`isInitialized()` 为 false。

### DIR-002-03 / 04

- 工具打开路径：主手/副手直接比对 `ModItems.DIRECTOR_TOOL` + `useKey` 上升沿。
- 关闭界面时 `markDirectorScreenClosed()` → 抑制直到松开再按。
- 界面打开期间用 `noteHeldWhileBlocked`，避免清掉 suppress。
- 删除多人/延迟/恒真创造模式与维度检查。

### DIR-002-05

- `forceDeactivateDirectorMode`：`directorModeActive = false` 后仍可通过 `cleanupPending` 重试。
- 选区 / 输入恢复 / 季节清理经 `DirectorModeCleanup` 独立执行。
- `deactivateDirectorMode` / `setHideCrosshair` 在 `DirectorScreen` 打开时 soft-ignore **保留**。

### DIR-002-06

- contact → `https://github.com/Theopote/Director_Mod`（含 issues）。
- 移除 Discord、Wiki、`library` badge。
- `compatibility.minecraft.min` → `1.21.10`。
- README clone URL 更新；`DirectorMod` 注释改为客户端创作 + 集成服务器钩子表述。

## 删除的冗余代码

- `playerHoldingTool` / `TOOL_CHECK_INTERVAL` / `lastToolCheckTime`
- `directorTools` / `TOOLS_CACHE_DURATION` / `lastToolsCacheTime` / `getDirectorTools`
- `ITEM_USE_DEBOUNCE` / `lastItemUseTime`（由边沿 + suppress 替代）
- `isInMultiplayer` / `hasHighLatency` / `isCreativeModeAllowed` / `isDimensionAllowed`
- `shouldCheckToolStatus` / `updateToolStatus` / 旧版 `handleItemUse` / `shouldAllowItemUse`

## 新增或更新的测试

| 测试类 | 覆盖 |
|--------|------|
| `ClientEditorReadinessTest` | 门禁、快捷键降级、日志节流 |
| `UseKeyEdgeTrackerTest` | 单次触发、长按、关闭后抑制、blocked 保持 suppress |
| `DirectorModeCleanupTest` | 步骤顺序、单步失败不阻断、重试成功 |
| `DirectorServicesPublishOrderTest` | 未发布时 `isInitialized==false` / `get()` 抛错 |

未伪造 Minecraft / GLFW / OpenGL 行为。

## 构建及测试实际结果

```text
./gradlew.bat test build
BUILD SUCCESSFUL
```

（Windows，JDK/Gradle 按仓库配置。）

## 未解决 / 延期

| 项 | 状态 | 说明 |
|----|------|------|
| 统一「打开编辑器」本地世界门禁 | DEFERRED | 项目尚无打开 UI 的统一判断；`LocalWorldEdit` 仅约束写入。交 Phase 0.3 |
| `DirectorServices.initialize()` 全量失败注入单测 | PARTIAL | 依赖 ContainerManager 等游戏运行时；已验证 wire-before-publish 契约与未发布状态 |

## 需要人工验收的项目

1. ImGui / OpenGL 初始化失败时：C 键与工具右键均不能打开编辑器；日志不每 tick 刷屏。
2. 快捷键初始化失败、ImGui 成功：仍可打开编辑器；编辑快捷键可能不可用。
3. 手持 Director 工具：单击右键打开一次；长按不重复打开；关闭后仍按住需松开再按。
4. 主手 / 副手工具均可打开；快速切物品无误触发。
5. 相机录制期间工具右键与 C 键不打开编辑器。
6. 退出导演模式：输入恢复与季节清理在异常路径下仍尽量执行；soft-deactivate（UI 打开时）不抖动、无 FPS 暴跌回归。
7. 世界退出 / 断开连接后右键边沿状态复位。
8. ModMenu / 元数据：仓库链接正确，无 library badge，无无效 Discord/Wiki。

## 可能的回归风险

- 右键打开从「防抖 500ms + isPressed」改为上升沿：手感变化（预期更可预测）。
- 删除延迟门禁后，若有人在高延迟远程服误开 UI：功能本就不支持多人；编辑操作仍受既有本地写入边界约束。
- `cleanupPending` 重试依赖再次调用 `forceDeactivateDirectorMode`；若调用方在失败后永不重试，需人工观察输入/季节残留（正常关 UI 路径会调用）。
- `eventsRegistered` 进程级只注册一次：热重载模组类时需完整重启客户端（与 Fabric 常规行为一致）。

## 本轮结束

Phase 0.2-A 完成。不进入 Phase 0.3。
