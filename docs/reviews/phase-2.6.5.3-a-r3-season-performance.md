# Phase 2.6.5.3-A-R3 — 季节系统性能专项与容器融雪残留

## 1. 基线

| 项 | 值 |
|----|-----|
| Baseline HEAD | `812e88c1e4b2a6e138df8d54cabac76973db4125` |
| 范围 | DIR-038-01 / DIR-038-02 / DIR-038-03 |
| 后续 | R4.1 虚拟积雪原型（同交付） |
| **不**进入 | 虚拟结冰、删除 LEGACY、Phase 2.6.5.3-B |

## 2. DIR-038-01 容器区域积雪残留 — 真实原因

**已确认主因（A+C+B）：**

1. `sanitizeSeasonOverlayEntry` / `baseStateForCapture` **仅在** `ownsSnow(pos)` 时剥离快照中的雪。
2. 融雪完成后 `snowMap.remove` → 所有权丢失。
3. 容器 timeline show 将仍含 `Blocks.SNOW` 的快照写回服务端 → 客户端收到雪方块。
4. 季节系统不再认领该格 → **目标层数无法更新到 0**，表现为容器内不融雪、容器外正常。

次要风险：客户端融雪结果被服务端快照包覆盖（F），与上同源。

### 局部修复（LEGACY 仍保留）

| 机制 | 行为 |
|------|------|
| `sessionTouched` | 本会话季节触达过的格子，融雪后仍保留 |
| `wasSeasonSnow(pos)` | sanitize/capture 用会话触点，不依赖当前 owns |
| 捕获剥离 | 季节触点雪 → AIR（或非雪 originalState） |

**禁止**无条件删除容器内全部雪；仅剥离本会话季节触达的临时雪。

## 3. DIR-038-02 性能热点（代码级，非伪造 FPS）

### 已确认热点

| 热点 | 修改前 | 修改后 |
|------|--------|--------|
| `invalidateColumn` 扫 `geometryCache` | O(\|cache\|) | O(列索引集合) via `geometryByColumn` |
| `invalidateColumn` 扫 `snowMap` | O(\|snow\|) | O(列索引) via `snowByColumn` |
| `resumeColumnScan` | `new HashMap<>(geometryCache)` 全量复制 | 复用可变 HashMap 引用 |
| 真实方块写入 | 每层变化 `setBlockState` | LEGACY 保留；VIRTUAL 积雪写入≈0（仅清遗留） |

### 测量依据（工具，非声称真机数字）

`SeasonPerfStats.summaryLine()` 聚合：

- season tick 平均耗时、`worldWrites`、`dirtyFlush`、`invalidate`
- `geometryCache` / `snowMap` / 动画队列大小、扫描列数、`backend=`

真机步骤：

1. 打开 Director，季节过渡 / 容器建造场景。
2. 日志或调试读取 `SeasonPerfStats.get().summaryLine()`（可按需挂到状态栏/日志）。
3. 对比 `debug.seasonBackend=LEGACY` vs `VIRTUAL` 的 `worldWrites` 与 avgTickMs。

**本报告不声称具体 FPS 提升。** 真机对比表由验收填写。

## 4. DIR-038-03 渲染基础设施调查

| 设施 | 路径 | 虚拟积雪复用 |
|------|------|----------------|
| WorldRenderEvents | `DirectorRendererRegistry.hookFabricWorldEvents` | SELECTION_OVERLAY / END_MAIN |
| 纹理方块网格 | `BlockAnimationRenderer.renderEntries` | **已用** |
| 幽灵叠加模式 | `BlockVisualOverlayRenderer` | 同路径批绘制 |
| 导出帧缓冲 | `VideoRenderPipeline` + world render 内事件 | 预览同路径；需真机确认导出帧 |

**不宜直接复用：** 逐方块 Display Entity、逐雪块独立 GPU buffer。

## 5. 修改文件（R3 相关）

| 文件 | 变更 |
|------|------|
| `SeasonSnowManager` | sessionTouched、列索引、VIRTUAL 动画路径、perf |
| `SeasonComposition` | wasSeasonSnow / capture |
| `ContainerVisibilityService` | sanitize 用会话触点 |
| `SeasonWorldEffects` | tick 计时 |
| `SeasonPerfStats` | 新建 |
| `DirectorConfig.DebugSettings` | `seasonBackend` |
| 测试 | `SeasonVirtualBackendTest` 等 |

## 6. 构建

| 项 | 结果 |
|----|------|
| `gradlew.bat test build` | SUCCESS |
| Final commit SHA | `d8b7bd28bd017c3281f5ec5aa9377c90e4109309` |

## 7. 真机待验收（R3）

1. LEGACY：冬→夏容器内外均融雪。
2. 记录无季节 / LEGACY 过渡 / VIRTUAL 过渡的 FPS 与 `SeasonPerfStats` 行。
3. 天然/用户建造雪不被误删。
