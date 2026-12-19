# Phase 2.6.5.3-A-R4.1 — 虚拟积雪原型

## 1. 目标与边界

| 项 | 说明 |
|----|------|
| 方案 | **B：虚拟方块网格**（独立批渲染，不写雪 BlockState） |
| 默认 | **LEGACY**（配置 `debug.seasonBackend`，验收前不切默认） |
| 本轮 | 有限区域可运行原型；**不做**虚拟结冰、不删旧实现 |
| 结冰 | 仍走 WaterFreezeManager 真实方块（后续 R4.4） |

## 2. 原型架构

```
TimelineSeasonController (采样，保留)
        ↓
SeasonSnowManager
  · SeasonScanWindow / 几何缓存 / 覆盖率噪声（保留）
  · snowMap 作为叠层状态（VIRTUAL 不 setBlockState 放雪）
        ↓
SeasonOverlayRenderer
  · BlockAnimationRenderer 批量绘制 SNOW 模型
  · 注册于 SELECTION_OVERLAY（WorldRender END_MAIN）
        ↓
实时预览 /（导出：同 world render 事件路径）
```

**原则：** 计算与渲染分离；季节效果不再将临时雪写入世界作为权威状态。

## 3. 网格缓存与更新策略

| 策略 | 实现 |
|------|------|
| 数据权威 | `snowMap` + `virtualSnowCells()`（current/target layers） |
| 批绘制 | 单次 `BlockAnimationRenderer.renderEntries`，非每格 entity |
| 预览上限 | 8000（最近优先）；导出不截断该上限逻辑路径 |
| 局部失效 | `snowByColumn` / `geometryByColumn`；脏列合并 |
| 禁止 | Display Entity、每格独立 buffer、每帧全量重建几何缓存 |

厚度：第一版量化为 1–8 层（原版模型）；连续浮点厚度列为后续优化。

## 4. 模式切换

| 模式 | 配置 | 行为 |
|------|------|------|
| LEGACY | `debug.seasonBackend=LEGACY`（默认） | 客户端写雪方块（现有路径） |
| VIRTUAL | `debug.seasonBackend=VIRTUAL` | 叠层渲染；遇遗留世界雪则清为 AIR/original |

测试可用 `SeasonBackend.setOverride(Mode.VIRTUAL)`。

启用 VIRTUAL 前建议关闭再打开 Director，以便 `restoreAll` 清掉 LEGACY 残留雪。

## 5. 容器联动（原型级）

- 建筑固体占据雪格 → 释放 overlay，列扫描找新屋顶。
- 会话触点 sanitize → 临时雪不进容器快照。
- 容器内外同一覆盖率规则；不排除容器区域。

## 6. 生命周期

- 关闭 Director → `SeasonWorldEffects.clear` / `restoreAll`：清 snowMap、列索引、sessionTouched、虚拟网格输入。
- LEGACY 与 VIRTUAL **不同时**对同一格写雪（由 `SeasonBackend.mode()` 分支）。
- 保留 812e88c / 9c3de64 并发安全。

## 7. 视频导出与光影

| 项 | 状态 |
|----|------|
| 实时预览 | 已接线 SELECTION_OVERLAY |
| 单帧/导出 | 依赖 world render 事件是否在导出 FB 内；**待真机确认** |
| 第三方光影 | 使用原版雪模型纹理路径，兼容性 **待验证** |
| awaitTerrain | 未绕过 |

## 8. 对比（设计预期，非测得 FPS）

| | LEGACY | VIRTUAL |
|--|--------|---------|
| 季节雪 `setBlockState` | 大量 | ≈0（仅清遗留） |
| 区块重建（季节雪） | 有 | 可避免 |
| 容器快照污染 | 需 sanitize | 设计上不产生 |
| 立体感 | 原版层 | 原版层模型批绘 |

## 9. 测试

| 测试 | 断言 |
|------|------|
| `virtualOverrideEnablesOverlayPath` | VIRTUAL 下 virtualSnowCells 非空 |
| `legacyModeEmitsNoVirtualCells` | LEGACY 下无虚拟单元 |
| `sessionTouchSurvivesUntrack...` | 融雪后 wasSeasonSnow 仍真 |
| `columnInvalidateUsesIndex...` | invalidate 计数 + 全量保留 |
| 既有 season / reopen 测试 | 不回归 |

## 10. 修改文件

| 文件 | 角色 |
|------|------|
| `SeasonBackend` | LEGACY/VIRTUAL |
| `SeasonOverlayRenderer` | 批渲染 |
| `SeasonSnowManager` | VIRTUAL 动画、列索引、sessionTouched |
| `DirectorRendererRegistry` | 注册 SeasonVirtualSnow |
| `DirectorConfig` | `debug.seasonBackend` |
| `SeasonPerfStats` | 对比测量 |
| 本报告 / R3 报告 | 交付 |

## 11. 尚未验证

- 复杂地形/树叶全面视觉。
- 第三方光影。
- 完整视频导出逐帧像素。
- 虚拟结冰。
- 正式 UI 模式切换。
- 真机 FPS 达标（80%/90% 基准）。

## 12. 构建与 SHA

| 项 | 结果 |
|----|------|
| `gradlew.bat test build` | SUCCESS |
| Final commit SHA | `d8b7bd28bd017c3281f5ec5aa9377c90e4109309` |

## 13. 真机开关

在 `config/director/director.json`（或当前配置文件）设置：

```json
"debug": { "seasonBackend": "VIRTUAL" }
```

对比时改回 `"LEGACY"`。记录两种模式下的 FPS 与 `SeasonPerfStats.summaryLine()`。
