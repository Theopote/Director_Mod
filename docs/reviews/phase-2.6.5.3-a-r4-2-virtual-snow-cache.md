# Phase 2.6.5.3-A-R4.2 — 虚拟积雪缓存与世界方块安全收口

**Baseline:** `96851d6baf7468c4aa72d93881c1cc229c341aee`  
**最终 commit SHA:** `3da5708b571d9b9f8787bc6e8384fe6747295c41`

## 1. 四项问题处理结果

| ID | 结论 |
|----|------|
| DIR-039-01 真实积雪安全 | **已修复**：按 provenance / `sessionSeasonPlaced` 收口，取消无条件拒雪与按 `sessionTouched` 删雪 |
| DIR-039-02 渲染缓存 | **R4.2-A/B 已落地**：`snowDataVersion` + chunk 分区 + RenderEntry 缓存；R4.2-C 继续复用 `BlockAnimationRenderer`（未新开 Shader） |
| DIR-039-03 预览/导出一致 | **已对齐**：同一视距/chunk 裁剪；去掉预览专用 `PREVIEW_LIMIT=8000`；仅保留共享安全帽 `SAFETY_ENTRY_CAP=24000` |
| DIR-039-04 厚度动画 | **已修复**：显示只用 `currentLayers`（`displayLayers`），不再 `max(current,target)` |

未做：虚拟结冰；删除 LEGACY；切换默认后端。

## 2. 真实方块所有权保护（DIR-039-01）

### 机制

| 结构 | 作用 |
|------|------|
| `sessionTouched` | 会话触点（快照净化 / reject 辅助）；**不能单独删世界雪** |
| `sessionOriginals` / `sessionOriginalWasAir` | 基线（天然雪 / 空气 / 其它） |
| `sessionSeasonPlaced` | **仅 LEGACY 实际 `setBlockState(SNOW)`** 的格子才可在关闭时恢复世界 |
| `purgeToken` | 延迟服务端恢复任务；更新的 `restoreAll` 会使旧任务失效 |
| `rejectSnowAsContainerBase` | 仅 `ownsSnow` 或「叠在空气/非雪基线上的 overlay provenance」时拒绝容器写雪 |

### 行为表

| 来源 | 容器捕获 | 容器恢复 | 关闭 Director |
|------|----------|----------|---------------|
| Director 临时雪（LEGACY 写入） | 净化为基线 | 拒绝写雪；可恢复基线 | 恢复到 `sessionOriginal` |
| 天然 / 用户 / 建筑设计雪 | 可保留 | 可恢复 | **不删**（无 `sessionSeasonPlaced`） |
| VIRTUAL 记录 | 不写世界雪 | 不因虚拟记录删真雪 | 无 placed 则无世界清除 |

### 容器融雪回归

- 季节 overlay 仍 `reject` + 不写 ServerWorld 雪，避免再顶回消融。
- 历史无 provenance 的污染快照：**不再**用「凡雪皆删」修复。

## 3. 渲染缓存结构（DIR-039-02）

```
snowMap / virtualByChunk (chunkKey → pos → layers)
        ↑ snowDataVersion
SeasonOverlayRenderer
  · entriesByChunk 缓存 RenderEntry（版本不变则复用）
  · 每帧仅按摄像机 chunk ± viewDistance 选取分区
  · BlockAnimationRenderer.renderEntries(...)
```

### 失效规则

- track / untrack / 层数变化 / `restoreAll` → `bumpSnowDataVersion`
- 摄像机移动 → **不**使条目缓存失效，只改变可见分区集合
- 世界切换 / shutdown → `clearSessionStateOnly` + `invalidateCache`

## 4. 预览与导出一致性（DIR-039-03）

- 预览与导出共用视距 chunk 裁剪。
- 去掉「预览 8000 / 导出无限」分叉。
- `SAFETY_ENTRY_CAP` 为共享降级模式；触发时计入 `renderSafetyCaps`（非正式质量路径）。

## 5. 厚度动画（DIR-039-04）

- `displayLayers(rec) = displaced ? 0 : currentLayers`
- VIRTUAL 动画步进将 `currentLayers` 推到 `targetLayers` 后再显示
- 回归：`virtualCellsUseDisplayLayersNotMaxTarget`

## 6. 性能统计

`SeasonPerfStats.summaryLine()` 含：backend、exporting、snow/visible、cacheHit、entryNew、dirtyPart、meshRebuild、verBump、safetyCap、prepMs、avg/peak frame、worldWrites。

**真机测量：** 本轮未伪造 FPS；待独立验收在相同场景对比 LEGACY vs VIRTUAL。

建议真机步骤：同镜头同季节关键点 → 开 `debug` 采样 summary → 记录 visible/cacheHit/prepMs/worldWrites。

## 7. 测试与构建

- 新增 `SeasonSnowOwnershipTest`
- 扩展 `SeasonVirtualBackendTest`
- `gradlew.bat test build`：**通过**（exit 0）

## 8. 修改文件

- `SeasonComposition.java`
- `SeasonSnowManager.java`
- `SeasonOverlayRenderer.java`
- `SeasonPerfStats.java`
- `ContainerVisibilityService.java`
- `SeasonSnowOwnershipTest.java` / `SeasonVirtualBackendTest.java`
- `docs/reviews/phase-2.6.5.3-a-r4-2-virtual-snow-cache.md`

## 9. 保护范围确认

未改鼠标/UI/导出等待/默认后端；保留 LEGACY；容器融雪与并发修复路径保留并收紧所有权。
