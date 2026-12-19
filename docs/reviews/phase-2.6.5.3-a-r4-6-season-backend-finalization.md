# Director — Phase 2.6.5.3-A-R4.6 审查与实现报告
## 季节后端统一、配置迁移与生命周期收口

- **Review Baseline**: `b75b26c9c505d0d36b656a77810fb5502ab88071`
- **Previous implementation (R4.5)**: `aaf93fadb38fbe7d85101cfd00d32e7537876ec5`
- **Build & Test**: `gradlew.bat test build` — **BUILD SUCCESSFUL**（2,606 tests completed, 0 failed, 3 skipped）

---

## 1. 当前后端选择逻辑

```
SeasonBackend.mode():
  1. test override          （单元测试 / 调试强制）
  2. sessionMode            （Director 会话或导出锁定）
  3. resolveConfiguredMode()（读取 director.json debug.seasonBackend）
       blank/null/illegal → VIRTUAL
       LEGACY (任意大小写) → LEGACY
       VIRTUAL             → VIRTUAL
```

- **未重复实现“默认 VIRTUAL”**；默认仍在 `resolveConfiguredMode` / 配置字段默认值中。
- **会话锁定**：`beginSession()` 在 Director 激活、季节 `tick` / `awaitTerrain`、导出 `holdForExport` 时建立；配置热改不得翻转有效后端。
- **导出**：`holdForExport()` 钉住会话；`setOverride` 在导出期间禁止切换；`releaseExportHold()` 在导出收尾释放（不结束仍打开的 Director 会话）。
- **清理**：`SeasonWorldEffects.clear()` 在积雪/冰面所有权恢复与缓存释放后调用 `endSession()`。

---

## 2. 配置迁移策略

| 输入 | 结果 | 说明 |
|---|---|---|
| 新安装 / 缺省字段 | `VIRTUAL` | Gson 缺字段为 null → 规范化 |
| `debug: null` | `VIRTUAL` | 补全 DebugSettings |
| 显式 `LEGACY` / `legacy` | `LEGACY` | **保留**（无法区分旧自动默认与用户调试意图） |
| 显式 `VIRTUAL` / 大小写变体 | `VIRTUAL` | 规范化为大写 |
| 非法值 | `VIRTUAL` + warn | 安全回退 |
| 重复加载 | 幂等 | 已规范化文件不再改语义 |

**限制（已记录）**：若早期版本曾把 LEGACY 当作默认写入磁盘，本轮**不会静默改写为 VIRTUAL**，以免覆盖可能的调试选择。LEGACY 不进入普通用户 UI。

---

## 3. 会话生命周期状态表

| 事件 | 后端锁 | 季节缓存 | 说明 |
|---|---|---|---|
| 打开 Director (`activateDirectorMode`) | `beginSession` | 空 → 随采样填充 | |
| 季节 tick / 导出 await | `beginSession`（幂等） | 更新 | |
| 开始导出 | `holdForExport` | 保持 | 禁止后端翻转 |
| 导出结束/取消/失败收尾 | `releaseExportHold` | 由 resync 重采样 | 不清空会话（若 Director 仍开） |
| 关闭 Director / 断线 | `clear` → restore + `endSession` | 归零 | 幂等、分步容错 |
| 切换世界 / 重进 | 断线 clear；再开 begin | 隔离 | 旧世界 rebuild 不跨世界 |
| 删除/静音季节轨道 | sample disabled + cleanupSeasonEffects | 效果清除 | 会话锁仍可由 Director 持有 |
| 资源/光影重载 | overlay 按 version 重建 | Iris 桥可选 | 无 per-pack 分支 |

---

## 4. 季节缓存所有权及释放时机

| 状态 | 所有者 | 释放 |
|---|---|---|
| snowMap / 几何索引 / 动画队列 | `SeasonSnowManager` | `shutdown` / clearSessionStateOnly |
| waterSurfaceCache / virtualIce* / eval queue | `WaterFreezeManager` | `clearAll` |
| dirtyColumns / settleFrames / actorsSyncedIceVersion | `SeasonWorldEffects` | `clear` |
| overlay 分区缓存 | `SeasonOverlayRenderer` | `invalidateCache`（clear 时强制） |
| LEGACY ownedIce / owned snow / sessionSeasonPlaced | 各 Manager | restore 后 clear；非“方块类型唯一判据” |
| SeasonPerfStats | 会话级计数 | `clear` 时 `reset` |
| sessionMode / exportHold / sessionUsedLegacy | `SeasonBackend` | `endSession` |

清理不使用全世界扫描；`clear` 单步失败仍继续后续步骤。

---

## 5. 真实世界写入入口审计

| 入口 | VIRTUAL | LEGACY |
|---|---|---|
| `SeasonSnowManager.animateSnowLayers` 放置/融化 | 不写雪（仅清理曾 LEGACY 放置的 `sessionSeasonPlaced`） | `setBlockState` + `noteLegacyWorldOwnership` |
| `WaterFreezeManager.evaluateLegacy` | 不走 | `setBlockState` ICE/WATER + `noteLegacyWorldOwnership` |
| LEGACY restore / server restore plans | 仅恢复已登记所有权 | 校验当前状态后 restore |
| 容器快照 | `SeasonComposition` 拒绝将季节雪作为 base；虚拟冰非方块 | — |

**结论**：VIRTUAL 路径保持零季节真实世界写入（既有回归测试继续覆盖）。不得用“曾经下过季节雪”删除后续天然雪（既有 `sessionSeasonPlaced` / ownership 保护保留）。

---

## 6. Sodium / Iris 实际兼容性结论

| 环境 | 虚拟雪/冰叠加 | 水体抑制 | 结论 |
|---|---|---|---|
| 原版 1.21.10 | 已实现 | `BlockRenderManagerMixin.renderFluid` | **代码路径已实现** |
| Iris | 叠加走 `BlockAnimationRenderer` + 可选 `IrisTerrainCompat` | 依赖流体路径 | **桥接存在；季节+光影 GPU 待真机专项** |
| Sodium 0.6+ | 叠加仍走 Fabric WorldRenderEvents | **已知缺口**：Sodium `DefaultFluidRenderer` 绕过 `BlockRenderManager.renderFluid` | **不宣称兼容**；本轮**未提交**未经验证的 Sodium Mixin / FluidRenderHandler 全局包装 |

依据：Minecraft `1.21.10`、Fabric API `0.138.4+1.21.10`、Yarn `1.21.10+build.3`；Sodium 公开源码/文档中的 Fabric `FluidRendererImpl` 路径。仓库无 Sodium 编译依赖，无本轮 GPU 验证环境。

`SeasonRenderCompat` 启动日志明确 `waterSuppress=SODIUM_UNVERIFIED_GAP` 与 `sodiumAdapter=none`。

---

## 7. DIR-044-01 ~ DIR-044-04 逐项结论

| 编号 | 结论 | 处理 |
|---|---|---|
| **DIR-044-01** | VIRTUAL 已是默认；问题在会话中动态读配置 | 会话锁 + 导出 hold + 清理后 endSession；不重复实现默认逻辑 |
| **DIR-044-02** | 诊断 ≠ 适配；Sodium 绕过已证实 | 明确限制 + 加强诊断；**不提交**未验证高风险 Mixin |
| **DIR-043-02** | R4.5 已闭环 | 保持关闭；本轮不回退 |
| **DIR-044-04** | 需统一生命周期 | `clear` 分步容错、overlay 失效、perf reset、endSession；重复关闭幂等 |

---

## 8. 修改文件及原因

| 文件 | 原因 |
|---|---|
| `SeasonBackend.java` | 会话锁、导出 hold、配置解析、LEGACY 所有权标记 |
| `DirectorConfig.java` | `migrateSeasonBackend` 幂等迁移 |
| `SeasonWorldEffects.java` | beginSession；容错 clear + overlay/perf + endSession |
| `DirectorClientController.java` | 激活时 beginSession |
| `VideoExportManager.java` | holdForExport / releaseExportHold |
| `WaterFreezeManager.java` / `SeasonSnowManager.java` | LEGACY 写入时 `noteLegacyWorldOwnership` |
| `SeasonRenderCompat.java` | 有据兼容矩阵与 Sodium 缺口说明 |
| `SeasonBackendSessionTest.java` / `DirectorConfigReadTest.java` | 迁移与会话回归 |
| 本报告 | 交付文档 |

---

## 9. 自动化测试结果

- **命令**：`.\gradlew.bat test build`
- **结果**：BUILD SUCCESSFUL
- **计数**：2,606 completed / 0 failed / 3 skipped（相对 R4.5 的 2,591 新增 15）
- 覆盖：默认 VIRTUAL、缺字段、非法值、LEGACY 保留、会话中配置不污染、导出 hold、重复 clear、Sodium 缺省类安全加载、既有 VIRTUAL 零写入与冰面生命周期回归仍通过。

**声明**：状态机 / 配置 / 会话测试不是完整 GPU 导出集成测试。

---

## 10. 性能数据 / 待测量事项

- 保留 `SeasonPerfStats`；会话 `clear` 时 reset，避免无界累计误解。
- **未重写**积雪/结冰算法（无新性能证据）。
- 待真机：静止场景扫描频率、大湖导出等待、Sodium 双画是否可见。

---

## 11. LEGACY 后端未来退役条件

建议同时满足后再删除 LEGACY 代码路径：

1. 线上/社区确认无依赖 LEGACY 调试配置的工作流。
2. VIRTUAL 在原版 + Iris（常用光影）视频导出真机验收稳定。
3. Sodium 水体抑制有验证适配或明确“不支持 Sodium”产品决策。
4. 配置迁移已将遗留 LEGACY 文件引导至 VIRTUAL（需产品同意覆盖策略）。
5. 回归套件证明无 LEGACY 所有权恢复路径仍可安全关闭 Director。

---

## 12. 最终 Commit SHA

- **实现与测试提交**：`636910bb5aa7576677642865abd1847d8fa4444c`

---

**停止点**：不进入 R4.7；等待独立审查。
