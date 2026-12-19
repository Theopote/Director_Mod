# Phase 2.6.5.2-R1 — 相机导出预检生命周期与采样一致性收口

## 1. 基线

| 项 | 值 |
|----|----|
| 审查基线 HEAD | `ff398dc8b5ec3a64fa60fa7b472e5c77401ec6dd` |
| 核心修改基线 | `b9b2ec54b612f3986b6b77c10be13d3bf0b620ad` |
| 范围 | DIR-033-01/02/03；DIR-032-03/04 测试收口；**不**进入 2.6.5.3 |
| 保留 | DIR-032-01 `lastSample` 确定性朝向修复；震动算法未改 |

## 2. 修改前后调用链

### 修改前（问题）

```
prepareExportFrame / framing / captureMainFramebuffer
  └─ requireCameraTrack()
       ├─ 轨道身份检查
       └─ ExportCameraEntryPreflight.blockingIssue(整轨)  ← 每帧、多次
            └─ sampleSnapshot(空关键帧) 对每个相对镜头
```

### 修改后

```
VideoExportManager.start (client.submit, 任务初始化)
  ├─ requireCameraTrack()                 ← 仅身份
  └─ runCameraEntryPreflight(model, settings, duration)  ← 整任务一次
       └─ blockingIssue(model, settings, duration)
            └─ 按导出窗口过滤相对镜头 + 轨道级关键帧 + sampleSnapshot

prepareExportFrame / framing / 场景等待重试
  └─ requireCameraTrack()                 ← 仅身份，无内容预检
```

玩家相机模式：`blockingIssue` 直接 empty，不递增调用计数。

## 3. 完整预检生命周期与执行次数

| 时机 | 行为 |
|------|------|
| 新导出任务初始化 | `runCameraEntryPreflight` 恰好 1 次（在 freeze / suspend / 音频 / 编码器之前） |
| 同任务多帧 `prepareExportFrame` | 0 次内容预检 |
| 同帧 framing / requireCameraTrack | 0 次内容预检 |
| 第二个导出任务 | 再次 1 次（无跨任务缓存） |
| 预检失败 | 抛错于 freeze 之前；Manager `finally` 仍清理 `exporting` 等状态 |

测试用 `ExportCameraEntryPreflight.invocationCount()` 断言。

## 4. 导出范围与依赖镜头规则（DIR-033-02）

- 窗口与 `VideoExportTask` 一致：`RANGE_TIMELINE` → `[0, duration]`；`RANGE_CUSTOM` → `[customStart, customEnd]`；PNG still → `{stillTime}`。
- 只检查与窗口相交、且 `findActivePathClip(probe) == clip` 的相对镜头（禁用/被覆盖的跳过）。
- 窗口外的无效相对镜头不阻止导出。
- 窗口前的前序镜头仍通过 `sampleSnapshot` 的入口解析参与确定性入口（不“裁掉依赖”）。
- 不逐帧穷举整段视频；每个候选镜头一次探测时间。
- 禁止玩家实时姿态回退。

## 5. 预检与正式采样上下文（DIR-033-03）

| 输入 | 预检 | 正式导出 |
|------|------|----------|
| 轨道级关键帧 | `collectTrackCameraKeyframes`（与 Controller 同规则） | 同 |
| 片段内 Custom 关键帧 | 由 PathClip 自身采样 | 同 |
| 前序 / 切镜入口 | `sampleSnapshot` → `resolvePathClipEnterContext` | 同 |
| RUNTIME 玩家姿态 | `allowRuntimeSeed=false` | 同 |
| 演员 LookAt / Follow | 预检不模拟演员；正式采样走 `sampleHistoricalActorEye`（有集成测试） | |

不确定场景：仅当探测点上该相对镜头确为激活且 `sampleSnapshot` 为空时拒绝（已确认无确定性入口）；被覆盖/禁用不报错。

## 6. 问题处理结果

| ID | 结果 |
|----|------|
| DIR-033-01 | **已修复** — 预检移出 `requireCameraTrack` |
| DIR-033-02 | **已修复** — 按导出窗口过滤 |
| DIR-033-03 | **已修复** — 传入轨道级关键帧；与 snapshot 入口规则对齐 |
| DIR-032-03 | 补充 `prepareExportFrame` 相对 Dolly/Crane/Follow |
| DIR-032-04 | 补充真实 `ActorRuntimeController` 历史眼睛 + LookAt 导出 |
| DIR-032-05 | 保持关闭（本轮未改震动） |
| DIR-027-L01 / DIR-032-01 | 保持代码层关闭 |

未复现风险：极短片段浮点边界、复杂切镜种子与预检探测点不完全重合时，仍以正式 `applySampleForExport` 为准；预检宁可漏报已覆盖镜头，不误杀窗口外无关镜头。

## 7. 修改文件

| 文件 | 理由 |
|------|------|
| `ExportCameraEntryPreflight.java` | 范围窗口、关键帧、调用计数、任务级 API |
| `VideoRenderPipeline.java` | 身份与内容预检分离；`runCameraEntryPreflight` |
| `VideoExportManager.java` | 初始化阶段一次预检（freeze 前） |
| `ExportCameraEntryPreflightTest.java` | DIR-033 场景矩阵 |
| `ExportCameraSamplingConsistencyTest.java` | prepareExportFrame + 真实演员 |
| 本报告 | 交付 |

未改：DockSpace/状态栏、末帧保持、朝向 lastSample 修复、震动算法、BlockPicker 等无关脏文件。

## 8. 构建

`.\gradlew.bat test build` → 见提交后结果。

## 9. 待真机验收

- [ ] 局部导出（自定义范围）在范围后存在无入口相对镜头时仍可导出
- [ ] 范围内无入口相对镜头在任务开始即失败，无残留导出锁
- [ ] 长视频导出无明显预检卡顿（相对 2.6.5.2 每帧预检）
- [ ] LookAt 跟踪真实演员： scrub / 导出同帧朝向
- [ ] 回归：末帧保持、PNG 续传、取消恢复

## 10. 最终 commit SHA

| 项 | 值 |
|----|----|
| 最终 commit SHA | `a69fca8222624c46218802efdfea492a4833d03a` |
| 构建 | `.\gradlew.bat test build` → **BUILD SUCCESSFUL** |
| 结论 | Phase 2.6.5.2-R1 完成；停止等待独立验收；**不**进入 2.6.5.3 |
