# Phase 2.5.3 — 资产事务安全最终收尾

## 1. 审查基线

| 项 | 值 |
|----|----|
| 任务书基线 HEAD | `ae8314102099540728522fd130fbca577138e448` |
| 前置 | Phase 2.5.2 有条件通过；DIR-022-R01…R05 |
| 本轮范围 | 仅 Blockbench 资产异常补偿与所有权；**不**扩大时间轴专项、**不**进入 Phase 2.6 |

未重写 `TimelineModel` / `TimelineCommandHistory`，未引入第二套命令系统或大型事务框架，未改动 Card 属性面板。

## 2. 五项问题逐项处理结果

| ID | 结论 | 处理 |
|----|------|------|
| DIR-022-R01 | **已修复** | `compensateExecute()` 不再按 ID 调用 `revertImportAssets`；资产回滚仅由 `applyImportCapturingPriors` 按本次实际插入撤销；前置 ID 冲突时资产补偿为空操作 |
| DIR-022-R02 | **已修复** | `revertImportAssets` 返回 `AssetRevertResult`；Undo 部分失败后按实际删除/恢复项调用 `restorePostExecuteAssets`；骨架因动画引用保留时不因同 ID 存在而补偿失败 |
| DIR-022-R03 | **已修复** | 非 `APPLIED` 路径先将 `needsImporterRollback=false` 再回滚；回滚抛错不再进入外层二次回滚；用 `TimelineCommandBridge.isBound()` 替代异常消息协议；测试断言回滚次数 = 1 |
| DIR-022-R04 | **已修复** | `applyImportCapturingPriors` / `restoreTextures` 补偿失败经 `addSuppressed` 挂到原始业务异常；单项补偿独立 try，互不阻断 |
| DIR-022-R05 | **已修复** | 公开 `volatile` 开关改为 `installFailNextTextureRollback()` + `TextureRollbackFaultScope`（try-with-resources 清理） |

## 3. 修改文件与方法

| 文件 | 要点 |
|------|------|
| `BbModelImportCommand.java` | 所有权感知的 `compensateExecute`；`pendingUndoRevert` + 选择性 `restorePostExecuteAssets` |
| `BbModelAssetEditing.java` | `AssetRevertResult`；`restorePostExecuteAssets`；补偿异常保留；回滚计数与 scoped 故障注入；拒绝路径单出口 |
| `TimelineCommandBridge.java` | `isBound()` |
| `Phase253AssetTransactionFinalizationTest.java` | **新增** R01–R05 回归 |
| `Phase252EditTransactionIntegrityTest.java` | 改用 scoped 故障注入 |

## 4. 异常补偿责任划分

| 阶段 | 责任方 | 行为 |
|------|--------|------|
| Importer 预写后、命令未运行 | `importFile` 外层 | 回滚至 `importPriors` |
| 命令返回非 `APPLIED` | `importFile` 内唯一回滚 | 先声明所有权，再回滚一次 |
| 命令 `doExecute` 抛错 | `applyImportCapturingPriors` 自补偿 + `compensateExecute` 仅首次恢复 importer 磁盘 | **不**按 ID 删库 |
| Undo 中途失败 | 命令内 `restorePostExecuteAssets` | 按 `AssetRevertResult` 恢复；失败 `addSuppressed` + 日志 |

## 5. 测试结果

新增 `Phase253AssetTransactionFinalizationTest`：

1. 首次 Execute 前置 ID 冲突 → 已有资产不变  
2. Undo 后外部同 ID 模型 → Redo 失败 → 外部模型完整保留  
3. Undo 后外部同 ID 骨架 → Redo 失败 → 外部骨架完整保留  
4. Undo 纹理失败 → 模型/Actor/纹理恢复到执行后状态  
5. 骨架被动画引用保留 + 纹理 Undo 失败 → 模型与 Actor 仍恢复  
6. 拒绝导入 → `textureRollbackCallCount() == 1`  
7. 业务异常 + 回滚失败 → `getSuppressed()` 非空  

Phase 2.5.2 既有测试保留并通过。

```
.\gradlew.bat test build
BUILD SUCCESSFUL in 35s
```

## 6. 剩余风险

| 项 | 说明 |
|----|------|
| Importer 仍先于命令写盘 | 由单出口回滚收口；彻底延后写盘需资产管线专项 |
| 补偿双重失败 | 已记录 suppressed + error 日志；极端 IO 下仍可能短暂不一致 |
| Minecraft 真机未测 | 见下方清单 |
| 更广资产管理 | 刻意不扩大；可另开专项 |

## 7. Minecraft 人工测试清单

1. 导入 bbmodel → Undo → 外部以同 ID 再导入/注册资产 → Redo 应失败且不删除外部资产。  
2. 导入并绑定 Actor → 创建引用该骨架的动画 → Undo 若遇磁盘异常，Actor/模型不应处于半撤销状态。  
3. 导出锁定下导入拒绝 → 贴图目录无残留。  
4. 外部改贴图后 Undo 冲突提示，文件内容不被覆盖。  
5. 确认属性面板 Card 分组与可见性关键帧 Undo/Redo 未回归。

## 8. 最终提交

- 完成提交 SHA：`9134a016ac872e971195cc3ddf71e94797b60b8c`
- 基线：`ae8314102099540728522fd130fbca577138e448`

**停止于此，等待独立验收。不进入 Phase 2.6。**
