# Phase 2.5.2 — 编辑事务完整性最终收尾

## 1. 审查基线

| 项 | 值 |
|----|----|
| 任务书基线 HEAD | `bd41f3f178dd4dee5993693a6bc01272cbf45f03` |
| 工作区完成时本地 HEAD | `fe01846b9c64ae16333cc5a8a37bc8d78a918ca4` |
| 前置 | Phase 2.5.1 有条件通过；DIR-021-R01…R05 |
| 本轮范围 | 仅五项事务完整性遗留；**不**进入 Phase 2.6 |

未重写 `TimelineModel`，未引入第二套 CommandHistory / 大型事务框架，未回滚 Card 属性面板优化。

## 2. 五项问题逐项处理结果

| ID | 结论 | 处理 |
|----|------|------|
| DIR-021-R01 | **已修复** | `AddVisibilityKeyframeCommand` 保存槽内全部 `previousSnapshots`；Undo 经 `restoreVisibilityKeyframesInSlot` 完整恢复 |
| DIR-021-R02 | **已修复** | 新增 `BbModelImportCommand`：首次 Undo 用 importer `importPriors`；每次成功 Redo 更新执行前磁盘基线；外部冲突拒绝覆盖 |
| DIR-021-R03 | **已修复** | Undo 中纹理回滚失败时本地重新 `applyImportCapturingPriors`；框架 `compensateUndo` 在 `applied=false` 时再补偿；失败命令留在 undo 栈 |
| DIR-021-R04 | **已修复** | 仅当候选恰好 1 个且属性相同时 `NO_CHANGE`；多候选强制合并替换 |
| DIR-021-R05 | **已修复** | `importFile` 单一回滚责任：非 `APPLIED` 回滚一次；命令抛错由 `compensateExecute` 负责；未绑定历史仍由外层回滚 |

## 3. 修改文件与方法

| 文件 | 方法 / 要点 |
|------|-------------|
| `AddVisibilityKeyframeCommand.java` | `List<VisibilityKeyframe> previousSnapshots`；多候选合并；完整 Undo |
| `TimelineClip.java` | `findVisibilityKeyframesNear`；`restoreVisibilityKeyframesInSlot` |
| `BbModelImportCommand.java` | **新增**：每轮 Undo 基线、冲突检测、Undo/Execute 局部补偿 |
| `BbModelAssetEditing.java` | `importFile` 改走 `BbModelImportCommand`；`applyImportCapturingPriors` / `revertImportAssets`；单出口回滚；测试注入 `failNextTextureRollback` |
| `Phase252EditTransactionIntegrityTest.java` | **新增**：R01–R05 CommandHistory / 故障注入覆盖 |

## 4. Execute / Undo / Redo 状态变化

### Visibility（R01 / R04）

| 阶段 | 关键帧集合 |
|------|-----------|
| 编辑前 | `(1.00000, α=0.2)`, `(1.00150, α=0.3)` |
| Execute `@1.00075 α=0.8` | 单键 `(1.00075, α=0.8)` |
| Undo | 恢复两键原始时间/透明度/模式 |
| Redo | 再次合并为单键 |
| 10 轮 Undo/Redo | 结果一致 |

多候选且第一候选属性与新键相同 → **APPLIED**（合并），不再误报 `NO_CHANGE`。

### Blockbench 纹理（R02）

| 操作 | 磁盘内容 | Undo 基线 |
|------|----------|-----------|
| 导入前 | A | — |
| Execute 导入 B | B | A（importPriors） |
| Undo | A | — |
| 外部改为 C | C | — |
| Redo | B | C（本次执行前快照） |
| Undo | **C** | — |

若 Undo 前磁盘 ≠ 上次写入 B → `IllegalStateException`（冲突），禁止静默覆盖；命令保留在 undo 栈，资产不拆。

### Undo 失败补偿（R03）

1. 校验磁盘所有权  
2. 移除骨架/模型并恢复 Actor 绑定  
3. 恢复纹理基线  
4. 若步骤 3 失败 → 立即重新应用导入后状态（纹理 + 资产）再抛出  
5. 历史栈不把失败 Undo 记为成功  

## 5. 故障注入测试结果

| 测试 | 结果 |
|------|------|
| `multiVisibilitySlotUndoRedoRestoresFullSetViaCommandHistory`（×10） | PASS |
| `multiCandidateSameAsFirstStillMergesNotNoChange` | PASS |
| `bbModelRedoThenUndoRestoresExternalEditNotStaleImportPrior`（A→B→A→C→B→C） | PASS |
| `bbModelUndoRefusesExternalConflictWithoutOverwriting` | PASS |
| `undoTextureFailureReappliesAssetsViaLocalCompensate`（`failNextTextureRollback`） | PASS |
| `rejectedImportRollsBackTexturesOnce` / 既有 RejectCleanup | PASS |

## 6. 完整构建结果

```
.\gradlew.bat test build
BUILD SUCCESSFUL in 37s
```

## 7. 尚未解决的问题

| 项 | 说明 |
|----|------|
| Importer 仍在命令 Execute 前写盘 | 本轮以「单一回滚出口 + 命令补偿」收口；彻底「先入栈后写盘」需资产管线专项 |
| 补偿失败叠原始异常 | 已 `addSuppressed`；极端 IO 下仍可能短暂不一致，需人工介入 |
| Minecraft 真机未测 | 见下方清单 |
| 属性面板拖动未提交撤销 | 非本轮；后续属性面板专项 |

## 8. Minecraft 人工测试清单

1. 导入带贴图 bbmodel → Undo → 贴图恢复导入前字节。  
2. Undo 后用外部编辑器改贴图 → Redo 成功 → 再 Undo → 应回到外部修改后的内容，而非首次导入前。  
3. 导入后外部改贴图再 Undo → 应提示/失败且不覆盖外部文件。  
4. 同槽两个可见性关键帧后插入合并键 → Undo 恢复两个 → 连续 Undo/Redo 十次无丢失。  
5. 导入命令被拒绝（如导出锁定）→ 贴图目录无残留。  
6. 确认近期 Card 属性面板行为未被本轮改动破坏。

## 9. 最终提交 SHA

- 任务书基线：`bd41f3f178dd4dee5993693a6bc01272cbf45f03`  
- 完成时本地 HEAD：`fe01846b9c64ae16333cc5a8a37bc8d78a918ca4`  
- 本轮逻辑变更仍为**工作区未提交**文件：  
  - `TimelineClip.java`  
  - `AddVisibilityKeyframeCommand.java`  
  - `BbModelImportCommand.java`（新）  
  - `BbModelAssetEditing.java`  
  - `Phase252EditTransactionIntegrityTest.java`（新）  
  - `docs/reviews/phase-2.5.2-edit-transaction-integrity.md`（本报告）

**停止于此，等待独立验收。不进入 Phase 2.6。**
