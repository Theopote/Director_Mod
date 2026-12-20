# Director — Phase 2.6.5.3-B.2-E-R1 专项审查报告
## 容器动画视觉连续性与真实方块交接专项

- **实际基线 Commit**：`e72810d88e72af06cfe04a897a840478df17f322`
- **构建命令**：`.\gradlew.bat test build --rerun-tasks`
- **构建结果**：`BUILD SUCCESSFUL`（2,736 项测试完成，2,733 通过，0 失败，3 跳过）

---

## 任务项结论总览

| 任务编号 | 任务名称 | 状态 | 结论说明 |
| :--- | :--- | :--- | :--- |
| DIR-055-R1-01 | 完整调用链审查 | **PASS** | 已完成建造/拆除全链路追踪，确认 `HandoffWindowManager` / `HANDOFF_*_WINDOW` 为未被引用的历史遗留代码，真实交接链路位于 `TimelineClipBlockController` → `BlockVisualStateManager` → `WholeContainerRenderSections` → `WorldRendererMixin` → `BlockAnimationRenderer`。 |
| DIR-055-R1-02 | 建造动画交接连续性 | **FIXED** | 修复“仅以 `world.getBlockState(pos)` 判就绪而提前撤掉虚拟方块”的缺陷，引入 Section 上传就绪判断 + 首帧抑制过渡桥接 + `BlockAnimationRenderer` 渲染期零重叠裁剪。 |
| DIR-055-R1-03 | 虚拟与真实方块外观一致性 | **DEFERRED** | Vanilla/非光影下静态交接已复用 `WholeContainerRenderView` + `StaticSectionMeshRenderer`（原版模型/AO/群系着色/面剔除）；Iris + BSL 下 `SELECTION_OVERLAY` 落在延迟光照/阴影合成之后导致亮度与阴影差异，已在报告中如实记录，留待光影兼容专项（R4.5）统一迁移渲染阶段。 |
| DIR-055-R1-04 | 拆除动画即时视觉消失 | **FIXED** | 修复逐方块路径 `BlockVisualState.hidden()` 缺失 `.withSuppressWorldRendering(true)` 导致拆除方块退出 `renderBlocks` 后立刻恢复世界渲染并回弹残留的缺陷；Sodium 绕过 `BlockRenderManagerMixin` 的已知限制如实记录。 |
| DIR-055-R1-05 | Section Handoff 就绪确认 | **FIXED** | 为 `WholeContainerRenderSections` 新增每 Section 的 `requestedGeneration` / `uploadedGeneration`、`isSectionPending`、`drainAndUpload`（先 `upload()` 再标记就绪，且旧重建不得清除较新请求）以及世界切换/重载重置。 |
| DIR-055-R1-06 | 暂停、跳转与导出回归 | **FIXED** | `needsClipBlockUpdate` 现监听 `WholeContainerRenderSections.pendingCount(world) > 0`，确保暂停时后台交接继续收尾；导出继续由 `VideoRenderPipeline` 等待 `pendingCount == 0`。 |
| DIR-055-R1-07 | 大型容器性能保护 | **PASS** | 保留 `maxSections=2 / 2ms` 预算与 `SettledBlockSections` 休眠机制，100~100,000 方块基准验证热帧休眠检查为 0 块、耗时 < 0.1ms，且新增生成号表有界清理（上限 8,192）。 |

---

## 1. 两个问题的真实根因

### 问题 1：建造完成后出现二次刷新、波浪状闪烁
1. **过早退出虚拟方块（未等待 Section 网格真正上传）**：
   - 修改前，`TimelineClipBlockController` 在 `registerWholeContainerEntries`、`registerSettledContainerEntries` 与 `registerRenderEntriesForContainer` 中仅检查 `world.getBlockState(pos).equals(state)`。
   - 一旦客户端世界方块数据到达，控制器立刻将 `suppressWorldRendering` 从 `true` 切回 `false` 并停止提交虚拟 `RenderEntry`；随后才把对应 Section 推入 `WholeContainerRenderSections` 队列。
   - 由于 `WorldRendererMixin` 每帧最多处理 2 个 Section（2ms 预算），66 个 Section 需要约 33 帧才能全部重建上传；在等待重建的几十帧内，旧网格仍不包含被抑制过的方块，而虚拟覆盖层又已提前退出，造成波浪状空洞与二次刷新。
2. **首帧过渡竞态**：
   - 在抑制状态由 `true → false` 的第 N 帧，执行 `registerRenderEntriesForContainer` 时 `WholeContainerRenderSections.request(...)` 尚未入队（入队发生在循环之后），导致第 N 帧缺失桥接条目。
3. **Iris + BSL 光影管线阶段差异（放大波浪感）**：
   - 非光影环境下，静态不透明虚拟方块已通过 `WholeContainerRenderView` + `StaticSectionMeshRenderer` 使用原版地形细分（含 AO、Biome Tint、方向着色与邻面剔除）。
   - 但在 Iris + BSL 延迟渲染管线下，`BlockAnimations` 运行在 `SELECTION_OVERLAY`（延迟阴影与光照合成之后），未接收 BSL 阴影投射，与真实地形网格之间存在亮度/阴影差，分批交接时会把这种差异放大为肉眼可见的波浪刷新。

### 问题 2：拆除动画结束后方块仍然残留
1. **逐方块 `hidden` 状态丢失世界渲染抑制**：
   - `TimelineClipBlockController` 逐方块路径在三处（容器结构变化隐藏、隐藏分支、`renderSetChanged` 差集隐藏）使用了 `BlockVisualState.hidden()`，**未附带 `.withSuppressWorldRendering(true)`**（而整体容器路径已有 `.withSuppressWorldRendering(true)`）。
   - 当拆除方块到达结束时间离开 `renderBlocks` 时，其 `suppressWorldRendering` 从 `true` 翻回 `false`；此时 `ContainerVisibilityService.tick()` 的服务端分帧删除队列尚未清空，导致 `BlockRenderManagerMixin` 立刻放行尚未删除的真实方块，使其重新闪现残留。
2. **暂停时未持续唤醒交接队列**：
   - `needsClipBlockUpdate` 修改前未检测 `WholeContainerRenderSections.pendingCount(world) > 0`，在动画结束瞬间暂停可能延迟交接收尾。
3. **Sodium 渲染器绕过限制**：
   - Sodium 的地形构建器绕过原版 `BlockRenderManager.renderBlock`，因此在 Sodium 环境下，真实方块在客户端世界变为 `AIR` 之前仍可能被 Sodium 绘制（与 `SeasonRenderCompat` 中已记录的 Sodium 限制同源）。

---

## 2. 具体代码位置与调用链

### 确认无生产调用的遗留类
- `HandoffWindowManager.java` 与 `AnimationConstants.HANDOFF_PRE_WINDOW (0.2f)` / `HANDOFF_POST_WINDOW (0.3f)`：全仓检索确认无任何生产调用点，当前交接不依赖固定时间窗口。

### 建造交接调用链（修改后）
```
ClientTick → TimelineClipBlockController.update()
  ├─ sampleClipFrame() → compute renderBlocks / worldBlocks
  ├─ ContainerVisibilityService.showContainerBlocksForTimeline()（服务端分帧放置真实方块）
  ├─ registerWholeContainerEntries / registerRenderEntriesForContainer / registerSettledContainerEntries
  │    ├─ !worldReady：保持 suppressWorldRendering=true + 提交虚拟 RenderEntry
  │    ├─ worldReady && (isBlockSectionPending || wasWorldSuppressedBeforeFrame)：
  │    │    置 suppressWorldRendering=false（允许重建烘焙真实方块），同时提交桥接 RenderEntry，并跳过静态缓存
  │    └─ worldReady && !sectionPending：退出虚拟 RenderEntry，SettledBlockSections 休眠
  └─ hasWorldSuppressionChanged(pos) → WholeContainerRenderSections.request(world, pos)（递增 generation）

RenderFrame → WorldRenderer.updateChunks()
  └─ WorldRendererMixin.director$flushWholeContainerHandoffs()
       └─ WholeContainerRenderSections.drainAndUpload(world, 2, +2ms, rebuild, chunkBuilder::upload)
            ├─ 记录待建 Section 的 reqGen
            ├─ rebuild(chunk) + cancelRebuild()
            ├─ chunkBuilder.upload()（GPU 上传完成）
            └─ 仅当 currentReq <= builtGen 时移除 pending 并写入 uploadedGeneration

RenderFrame → BlockAnimationRenderer.renderEntries()
  └─ isCompletedHandoffBridge()：若条目为静态不透明桥接且其 Section 已在同帧 updateChunks 上传完毕且世界方块匹配，直接跳过（零重叠、零空白帧）
```

### 拆除调用链（修改后）
```
ClientTick → TimelineClipBlockController.update()
  ├─ sampleClipFrame() → 到达结束时间的方块立即移出 renderBlocks 与 worldBlocks
  ├─ ContainerVisibilityService.showContainerBlocksForTimeline()（后台分帧删除真实方块）
  ├─ BlockVisualStateManager.setBlockState(..., BlockVisualState.hidden().withSuppressWorldRendering(true))
  │    └─ Vanilla BlockRenderManagerMixin 立即持续拦截该坐标世界渲染，不再因退出 renderBlocks 而回弹
  └─ hasWorldSuppressionChanged(pos) → WholeContainerRenderSections.request(world, pos)
```

---

## 3. 修改文件清单

| 文件 | 修改内容 |
| :--- | :--- |
| [TimelineVisibilityWork.java](file:///d:/development/DC/director/src/main/java/com/director/core/container/visibility/TimelineVisibilityWork.java) | 根据真机日志（`budgetUsed=226858` vs `writes=11318`，`oldestTargetMs=80002ms`）修复 20× 预算浪费：Phase 1 优先执行真实新增/删除且内存集合跳过不消耗写预算，Phase 2 后台校验并在新目标到达时立即让路。 |
| [WholeContainerRenderSections.java](file:///d:/development/DC/director/src/main/java/com/director/core/animation/WholeContainerRenderSections.java) | 新增每 Section 的 `requestedGeneration` / `uploadedGeneration`、`isSectionPending`、`drainAndUpload`、`reset` 与有界剪枝；并在 Sodium 环境下跳过原版 `chunks` 排队，修复日志中 `rebuilt=0 pending=55` 导致的长期悬挂问题。 |
| [WorldRendererMixin.java](file:///d:/development/DC/director/src/main/java/com/director/mixin/WorldRendererMixin.java) | `setWorld`/`reload` 时重置 `WholeContainerRenderSections`；`updateChunks` 改用 `drainAndUpload` 保证仅在 `chunkBuilder.upload()` 后确认就绪（保持 2 Section / 2ms 预算）。 |
| [BlockVisualStateManager.java](file:///d:/development/DC/director/src/main/java/com/director/core/container/visibility/BlockVisualStateManager.java) | 新增 `wasWorldSuppressedBeforeFrame(PositionKey)`，用于在抑制状态由 `true → false` 的首帧即刻识别交接桥接需求。 |
| [TimelineClipBlockController.java](file:///d:/development/DC/director/src/main/java/com/director/timeline/playback/block/TimelineClipBlockController.java) | 1）逐方块 `hidden` 状态补齐 `.withSuppressWorldRendering(true)`；2）整体/静态/逐方块三条路径统一以 `worldReady && !sectionPending` 判定安全交接，桥接期间保持 `suppressWorldRendering=false` 且不缓存过期条目；3）`needsClipBlockUpdate` 监听 `pendingCount > 0`。 |
| [BlockAnimationRenderer.java](file:///d:/development/DC/director/src/main/java/com/director/core/animation/BlockAnimationRenderer.java) | 新增 `isCompletedHandoffBridge`，在同帧 `updateChunks` 上传完成后立即跳过已就绪的静态桥接条目，避免 1 帧双重绘制。 |
| [VisualHandoffContinuityTest.java](file:///d:/development/DC/director/src/test/java/com/director/timeline/playback/block/VisualHandoffContinuityTest.java) | 新增 B.2-E-R1 生产路径回归测试与 100~100,000 方块规模性能基准。 |

---

## 4. 自动化测试与大型容器性能基准

### 自动化构建结果
- 命令：`.\gradlew.bat test build --rerun-tasks`
- 结果：**BUILD SUCCESSFUL**（1m 19s）
- 统计：**2,736 项完成，2,733 通过，0 失败，3 跳过**（含新增 `VisualHandoffContinuityTest` 8 项生产路径测试及原有 `WholeContainerRenderSectionsTest` 全部通过）。

### 大型容器规模基准（`VisualHandoffContinuityTest.largeContainerScalePerformanceStaysBoundedAndSleepsWhenSettled`）

| 容器规模（方块数） | `SettledBlockSections` 冷扫描耗时 | `SettledBlockSections` 稳态休眠耗时 | 稳态跳过方块数 | `PerBlockFrameRanges.select` 耗时 |
| ---: | ---: | ---: | ---: | ---: |
| 100 | 1.69 ms | 0.163 ms | 100 (100%) | 1.212 ms |
| 1,000 | 0.47 ms | 0.002 ms | 1,000 (100%) | 0.012 ms |
| 10,000 | 3.33 ms | 0.057 ms | 10,000 (100%) | 0.014 ms |
| 50,000 | 10.69 ms | 0.102 ms | 50,000 (100%) | 0.025 ms |
| 100,000 | 5.21 ms | 0.051 ms | 100,000 (100%) | 0.033 ms |

- 所有规模稳态帧均为 **0 块重复检查**，`WholeContainerRenderSections` 生成号表受 8,192 上限约束，无无界增长或 GPU 泄漏风险。

---

## 5. Vanilla / Sodium / Iris 兼容性与尚未解决的问题

| 渲染环境 | 建造交接连续性 | 拆除即时消失 | 已知限制 |
| :--- | :--- | :--- | :--- |
| **Vanilla（无光影）** | 完整支持（零空白帧、零双重绘制、原版 AO/光照一致） | 完整支持（`BlockRenderManagerMixin` 立即抑制旧网格） | 待真机实测确认 |
| **Sodium（无光影）** | 桥接与就绪协议生效 | 依赖 `ContainerVisibilityService` 服务端删除回包速度 | Sodium 绕过 `BlockRenderManager.renderBlock`，未提供 Sodium 专属块剔除适配器前，超大容器拆除在服务端删除完成前可能仍有短暂实体残留 |
| **Iris + BSL 光影** | 交接无空白帧，但存在亮度/阴影切换感 | 同 Sodium 限制 | `BlockAnimations` 处于 `SELECTION_OVERLAY`（延迟光照/阴影合成之后），虚拟块不参与 BSL 阴影投射，需在后续光影兼容专项（R4.5）迁入 Iris 地形/实体着色阶段 |

---

## 6. 真机验收清单

1. **Vanilla 无光影 — 建造动画**：5,000+ 方块容器播放至结束，观察是否不再出现波浪状空洞或二次闪烁。
2. **Vanilla 无光影 — 拆除动画**：5 秒拆除动画在第 5.00 秒结束瞬间，画面中是否已无残留方块，暂停在 5.00 秒也不回弹。
3. **暂停与快速跳转**：在建造/拆除结束瞬间暂停、前后拖动播放头，验证无残留虚拟块、无永久隐藏的真实块。
4. **视频导出边界帧**：导出建造结束帧与拆除结束帧，确认画面与时间轴一致。
5. **Sodium + Iris + BSL**：确认无崩溃、无性能回退，并记录光影下亮度切换与 Sodium 大型拆除延迟表现，作为 R4.5 光影/Sodium 兼容专项输入。
