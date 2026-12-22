# Director Phase UX.1-R1 — 世界对象快速定位稳定性收尾报告

## 1. 实际开发基线

- **审查基线 Commit SHA**：`06978066e6c094b206d48fc00aafbef1fce91ab8`
- **当前状态**：已完成 UX1-R01 至 UX1-R05 全部修复、12 项回归测试覆盖与全量构建验证（工作区待提交）。
- **视觉与功能边界**：未新增面板、未改动已通过真机视觉验收的 45° 俯瞰、自动取景、四类对象解析与 3 秒天蓝色高亮视觉效果。

---

## 2. 五项审查问题的逐项处理结论

| 编号 | 优先级 | 问题 | 处理结论 | 关键实现 |
|---|---|---|---|---|
| **UX1-R01** | P1 | 异步定位提前报告成功 | **已修复** | 新增 `FocusStatus`（`PENDING` / `SUBMITTED` / `FAILED` / `CANCELLED`）与 `TeleportOutcome` 异步回调；`server.execute(...)` 仅返回 `PENDING`，绝不阻塞客户端线程；仅在服务端实际通过全部安全校验并提交 `requestTeleport(...)` 后，经 `client.execute(...)` 回调展示高亮与成功提示 |
| **UX1-R02** | P1 | 定位请求与摄像机控制权异步竞争 | **已修复** | 引入单调递增 `AtomicLong requestSequence`、`activeRequestId` 与 `sessionEpoch`；在连续定位、开始播放、开始导出、切换至拍摄摄像机、切换/重载工程、退出 Director、断连时立即失效旧请求；服务端仅读取原子/volatile 线程安全状态，绝不触碰 UI 或 `TimelineModel` |
| **UX1-R03** | P2 | 安全位置不等于无遮挡观察位置 | **已优化** | 在安全候选集合内增加有界射线检测（`sampleVisibilityPoints` 最多 6 个表面+中心点，`isHitOnTargetSurface` 将大型建筑自身外墙命中视为可见而非自遮挡），按可见度择优并保留默认 `yaw + 45°` 优先；全部遮挡时回退至首个安全位置并提示「（视角可能存在遮挡）」 |
| **UX1-R04** | P2 | 临时高亮生命周期与渲染状态隔离 | **已修复** | `ActiveHighlight` 绑定 `sessionEpoch`，在同维度切换/重载工程、开始导出、退出 Director 与断连时立即清理；移除 `WorldFocusHighlightOverlay.render()` 中对全局 `GlStateManager` / `RenderSystem.lineWidth` 的直接覆写，完全委托 `RenderLayer.getLines()` 管理 GL 状态，杜绝状态泄漏 |
| **UX1-R05** | P2 | 非飞行状态与载具移动安全性 | **已修复** | 客户端与服务端双端校验 `hasVehicle()`、`isAlive()` 与 `canPlayerSafelyHover()`（`allowFlying || creative || spectator`）；无飞行权限时拒绝无脚下实体支撑的空中候选位置并明确提示，绝不修改游戏模式或擅自授予飞行权限；仅在玩家自身具备 `allowFlying` 时开启飞行（与现有状态机制一致） |

---

## 3. 异步请求状态机与线程模型

```text
客户端线程                          集成服务端线程
   │                                      │
   ├─ 1. 预检（导出/播放/拍摄镜头/载具/维度/区块/安全+可见度排序）
   ├─ 2. 分配 (requestId, expectedEpoch)
   ├─ 3. 返回 FocusStatus.PENDING（不显示高亮、不提示成功）
   ├─ 4. server.execute(...) ────────────►│
   │                                      ├─ 5. 校验 stillValidCheck（仅原子/volatile）
   │                                      ├─ 6. 校验宿主机/存活/非载具/边界/区块/净空/悬停安全
   │                                      ├─ 7. 二次校验 stillValidCheck
   │                                      ├─ 8. 若通过 -> requestTeleport(...) -> SUBMITTED
   │                                      │    若拒绝 -> FAILED(reason) / 若过期 -> CANCELLED
   │◄──────────── client.execute(...) ────┤
   ├─ 9. 客户端回调二次校验 isRequestStillValid && !model.isPlaying()
   ├─ 10. SUBMITTED -> 显示 3s 高亮 + 成功提示（区分“已提交服务端移动”）
   │      FAILED    -> 显示失败提示，不显示高亮
   │      CANCELLED -> 静默忽略，绝不覆盖更新的请求或已清理的高亮
```

- **非阻塞约束**：全程使用 `server.execute(...)` + `client.execute(...)`，无任何 `join()` / `get()` 阻塞等待。
- **语义边界**：`FocusStatus.SUBMITTED` 明确表示「集成服务端已验收约束并调用 `requestTeleport` 提交移动」，不夸大为客户端网络包已完成同步。

---

## 4. 请求失效机制

| 触发事件 | 接入位置 | 行为 |
|---|---|---|
| 连续发起新定位请求 A → B → C | `WorldFocusService.focusClip()` | `activeRequestId` 更新为最新 ID；旧请求在服务端提交前与客户端回调均被判定失效 |
| 开始播放时间线 | `TimelineModel.setPlaying(true)` | `onPlaybackStarted()` 递增 `sessionEpoch`、清零 `activeRequestId` |
| 切换至拍摄摄像机预览 | `CameraRenderOverride.publish(true, ...)` | `onShootingCameraActivated()` 递增 `sessionEpoch`、清零 `activeRequestId` |
| 开始视频导出 | `isRequestStillValid()` 读取 `VideoExportManager.isExporting()`（`AtomicBoolean`）及 `onExportStarted()` | 服务端与客户端均立即失效，同时渲染层禁止绘制高亮 |
| 同维度切换/重载工程 | `ContainerTimelineService.setTimelineModel()` + `TimelineModelPersistence.restoreDTO()` | `onProjectSwitched()` 递增 `sessionEpoch`、清零 `activeRequestId` 并立即清除旧高亮 |
| 退出 Director / 切换世界 / 断连 | `DirectorClientController.forceDeactivateDirectorMode()` + `onClientDisconnect()` | `onWorldChangedOrDeactivated()` 递增 `sessionEpoch`、清零 `activeRequestId` 并立即清除高亮 |

---

## 5. 修改文件清单

| 类型 | 文件路径 | 说明 |
|---|---|---|
| 生产 | `src/main/java/com/director/client/focus/WorldFocusService.java` | 实现异步状态机（`PENDING`/`SUBMITTED`/`FAILED`/`CANCELLED`）、`requestId`/`sessionEpoch` 失效、可见性排序与双端载具/悬停安全校验 |
| 生产 | `src/main/java/com/director/client/focus/WorldFocusCameraFraming.java` | 新增有界表面采样 `sampleVisibilityPoints` 与 `isHitOnTargetSurface` 防自遮挡判定 |
| 生产 | `src/main/java/com/director/client/focus/WorldFocusHighlightOverlay.java` | 增加 `sessionEpoch` 字段；移除直接 `GlStateManager`/`RenderSystem` 状态覆写，完全交由 `RenderLayer.getLines()` 管理 |
| 生产 | `src/main/java/com/director/client/camera/CameraRenderOverride.java` | `publish(true, ...)` 时通知 `onShootingCameraActivated()`（+3 行） |
| 生产 | `src/main/java/com/director/timeline/model/TimelineModel.java` | `setPlaying(true)` 时通知 `onPlaybackStarted()`（+1 行） |
| 生产 | `src/main/java/com/director/timeline/container/ContainerTimelineService.java` | `setTimelineModel()` 时通知 `onProjectSwitched()`（+1 行） |
| 生产 | `src/main/java/com/director/timeline/persistence/TimelineModelPersistence.java` | `commitRestoredState()` 后通知 `onProjectSwitched()`（+1 行） |
| 测试 | `src/test/java/com/director/client/focus/PhaseUx1WorldObjectFocusTest.java` | 扩展完整异步队列测试环境并覆盖 `UX1-R-T01` 至 `UX1-R-T12`（共 13 项测试） |

---

## 6. 自动化测试与全量构建真实结果

执行命令：`.\gradlew.bat test build --rerun-tasks`

| 指标 | 实际结果 |
|---|---|
| 构建状态 | `BUILD SUCCESSFUL in 1m 3s` |
| Test Suites | `477` |
| Total | `2,905` |
| Passed | `2,902` |
| Failures | `0` |
| Errors | `0` |
| Skipped | `3`（均为 `FFmpegVideoEncoderIntegrationTest`，未计入通过数） |

`PhaseUx1WorldObjectFocusTest` 覆盖矩阵（13/13 通过）：
- `UX1-R-T01` / `UX1-R-T02`：服务端异步拒绝不报成功、接受后展示高亮与反馈
- `UX1-R-T03` / `UX1-R-T04`：连续请求 A/B/C 最新优先，过期乱序回调绝不覆盖 C 的高亮
- `UX1-R-T05` / `UX1-R-T06` / `UX1-R-T07`：退出 Director / 开始播放 / 开始导出后待执行请求失效
- `UX1-R-T08`：同维度切换工程立即清理旧高亮
- `UX1-R-T09` / `UX1-R-T10`：安全但被遮挡候选让位于无遮挡候选、全部遮挡提示、大型建筑外墙命中不误判自遮挡
- `UX1-R-T11`：无飞行权限拒绝悬空定位、乘坐载具前置拒绝
- `UX1-R-T12`：定位前后拍摄摄像机关键帧、播放头、工程模型变更计数及撤销记录完全不变

---

## 7. 未解决问题及限制

1. **已提交传送与客户端包同步的极短窗口**：服务端调用 `requestTeleport` 后到客户端收到位置同步包之间存在 1 tick 内的异步延迟；若用户在该极短窗口内恰好开始播放，时间线拍摄摄像机仍由 `CameraRenderOverride` 权威接管，不会破坏拍摄镜头。
2. **多人远端服务器**：无集成服务端时仍保持明确拒绝并提示不支持，不发送服务端 `/tp` 命令。

---

## 8. 冻结模块保护情况

未修改以下任何冻结模块：
- B.3 核心渲染管线、Sodium / Iris 兼容层、大型容器虚实方块交接
- 容器唯一所有权、容器自由二维拖拽
- 音频自动拆轨及稳定关联
- 拍摄摄像机插值与硬切算法
- 天气及灯光核心系统
- 视频导出核心管线与 FFmpeg 编码器
- 演员运行时及动画系统（继续延期）

---

## 9. 真机回归验收清单

1. **异步失败与载具保护**：乘坐矿车/船/马时右键「在世界中定位」，确认直接提示失败且不出现高亮。
2. **生存无飞行权限安全**：切换至无飞行权限的生存模式，定位高空目标确认拒绝悬空传送并提示不支持安全悬停（且不篡改游戏模式/飞行权限）。
3. **连续快速定位**：连续快速对 3 个不同对象执行定位，确认最终停留在最后一个对象且高亮与之匹配。
4. **遮挡择优**：在有墙体遮挡的室内/贴墙容器上执行定位，确认自动优先选择无遮挡观察方向；完全封闭空间内允许安全位置并显示「（视角可能存在遮挡）」。
5. **切换工程与导出隔离**：定位出现 3 秒天蓝色高亮后立刻加载/切换另一个工程或开始视频导出，确认旧高亮瞬间消失且绝不进入导出视频。
6. **视觉回归**：确认容器、演员、体素、灯光 45° 俯瞰定位与既有 GL 渲染画面（线框、光影、水体、半透明方块）无任何异常。
