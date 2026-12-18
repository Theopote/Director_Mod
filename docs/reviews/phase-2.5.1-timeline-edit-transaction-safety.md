# Phase 2.5.1 — 时间轴编辑事务安全收尾

## 1. 审查基线

| 项 | 值 |
|----|----|
| 任务书基线 HEAD | `fc9a3ef9a6e9f826dfdd2381de09552446d3c77a` |
| 工作区完成时 HEAD | `5ee49094ace2d827a43122feb58227d21b08422e` |
| 前置 | Phase 2.5 有条件通过；DIR-020-R01…R07 |
| 本轮范围 | 仅七项遗留；**不**进入 Phase 2.6 |

未引入第二套 CommandHistory / TimelineModel 重写 / 大型事务框架。

## 2. 七项问题逐项结论

| ID | 结论 | 处理 |
|----|------|------|
| DIR-020-R01 | **已修复** | 检查 `TimelineCommandBridge.execute` 返回值；非 `APPLIED` 回滚纹理并抛错，不返回假成功 |
| DIR-020-R02 | **已修复** | `applyImport` / Redo 路径 `restoreTextures(bytes, null)` 抓取**本次执行前**磁盘快照；Undo 仍用首次 `importPriors` |
| DIR-020-R03 | **已修复** | 回滚失败打 error 日志并抛 `UncheckedIOException`；禁止静默成功 |
| DIR-020-R04 | **已修复** | 命令构造时 `keyframe.copy()`；Execute/Undo/Redo 使用独立副本 |
| DIR-020-R05 | **已修复** | `VISIBILITY_TIME_EPSILON`；槽内 `removeIf` 清除全部候选；`findVisibilityKeyframeNear` |
| DIR-020-R06 | **已修复** | 归属（`findTrackForClip` + contains）、锁定轨道 → `REJECTED` |
| DIR-020-R07 | **已修复（证实结构风险）** | 监听器本已吞异常；`reconcile`/`markDirty` 后置失败经 `notifyModelChangedSafely` 记日志并保持 `APPLIED`，避免空补偿导致「已改未入栈」 |

## 3. 修改文件与方法

| 文件 | 方法 / 要点 |
|------|-------------|
| `BbModelAssetEditing.java` | `importFile` 检查 Result；`applyImport` 执行期快照；`rollbackTextureWrites` 可感知失败；删除盲目 `deleteExtractedTextures` |
| `BbModelImporter.java` | `rollbackTextureWrites` 失败抛错 |
| `AddVisibilityKeyframeCommand.java` | 快照隔离 + 归属/锁定 |
| `TimelineClip.java` | 时间槽统一 API |
| `BaseTimelineCommand.java` | `notifyModelChangedSafely` |
| 测试 | `Phase251EditTransactionSafetyTest`、`BbModelImportCommandRejectCleanupTest` |

## 4. 修改前后行为差异

| 场景 | 修改前 | 修改后 |
|------|--------|--------|
| 导入命令 REJECTED | 可能残留已写纹理并仍返回 result | 回滚纹理并抛 `IllegalStateException` |
| Redo 中途写失败且外部已改文件 | 可能恢复首次导入前的 A | 恢复 Redo 执行前快照 |
| 回滚 IO 失败 | 静默 ignored | 抛错，调用方可知不完整 |
| Visibility 调用方改 alpha | 可能污染 Redo | 历史持有独立 copy |
| 1.000 / 1.0015 槽内再插入 | 可能残留双键 | 槽内全部替换为新键 |
| 锁定轨道 / 孤儿片段 | 可能改模型 | REJECTED，无 Dirty/历史 |
| 后置 notify 抛错 | 可能 REJECTED + 空补偿 | APPLIED 保留，error 日志 |

## 5. 自动化测试与构建

新增/覆盖：

- `BbModelImportCommandRejectCleanupTest`：无绑定历史 / 显式 REJECTED → 无磁盘残留  
- `Phase251EditTransactionSafetyTest`：输入污染、模型污染、多候选槽、同值 ε NO_CHANGE、锁定/孤儿、post-notify、Redo 执行期快照、回滚失败可感知  

```
.\gradlew.bat test build
BUILD SUCCESSFUL in 37s
```

## 6. 未解决问题

| 项 | 原因 |
|----|------|
| 磁盘写入仍发生在命令 `doExecute` 之前（Importer 阶段） | 最小修复：拒绝后完整回滚；完整「先权限后写入」需更大重构，留待资产专项 |
| Minecraft 真机未测 | 任务书要求人工清单 |
| 天气/环境属性面板工作区改动 | 非本轮范围 |

## 7. Minecraft 人工测试清单

1. 导出进行中尝试 BbModel 导入 → 失败提示，贴图目录无残留。  
2. 覆盖已有贴图导入 → Undo 恢复原字节 → 外部改贴图后再 Redo 失败时不毁掉外部新内容（若可复现失败注入）。  
3. Visibility 同槽改值 → Undo/Redo 正确；锁定轨道无法添加。  
4. 删除最长片段 / 缩短时长后命令成功，播放头合法。  
5. 快速连续 Undo/Redo Visibility，属性面板与预览一致。

## 8. 最终 Git 状态

- 完成时本地 HEAD：`5ee49094ace2d827a43122feb58227d21b08422e`  
- 本轮逻辑变更仍为工作区未提交文件（见 `git status`）  
- **未**进入 Phase 2.6  

---

**Phase 2.5.1 完成，停止并等待独立验收。**
