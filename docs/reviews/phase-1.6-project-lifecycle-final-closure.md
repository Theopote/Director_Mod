# Phase 1.6 — 工程生命周期、跨文件保存协调与基础架构最终收尾

## 1. 审查基线

| 项 | 值 |
|----|----|
| 任务书审查基线 | `cba73cf7635e4a5855a59504aa5751aa6dc1f5bb` |
| 工作区起始 HEAD | `3ca0e17f1fee943a744eefd5cead69a90c0b874b`（时间线剪辑 UI，非本轮范围） |
| 前置报告 | phase-1.3 / 1.3.1 / 1.4.1 / 1.5 |
| 本轮范围 | DIR-015-00 … DIR-015-13 |
| 明确禁止 | 数据库 / 跨文件 ACID / 统一 AssetManager / 重写命令·Timeline·相机·动画·渲染·导出 / Phase 2 |

先审计真实调用链，再做最小必要修改。完成后停止，**不**进入 Phase 2。

## 2. 任务结论总表

| ID | 主题 | 结论 | 代码修改 |
|----|------|------|----------|
| DIR-015-00 | 1.5 遗留 | **已修复** | 路径 edit/delete 分离、Redo 重检、安全插入接入 |
| DIR-015-01 | 生命周期盘点 | **审查完成** | 见第 3 节矩阵 |
| DIR-015-02 | 工程身份与世界隔离 | **审查通过** | projectRevision / WorldIdentifier / bindWorld |
| DIR-015-03 | 保存范围与文件清单 | **审查完成** | 见第 4 节 |
| DIR-015-04 | 跨文件保存协调 | **已加强** | Save 纳入 Path；部分失败日志 |
| DIR-015-05 | Dirty / 自动保存 | **审查通过** | AutoSave 失败保留 dirty |
| DIR-015-06 | 异步保存队列 | **审查通过** | 同 Path 合并；测试覆盖 |
| DIR-015-07 | 多库加载一致性 | **审查通过** | reload 顺序既有；不静默改绑 |
| DIR-015-08 | 恢复保存保护 | **审查通过** | 保留 1.4/1.5 机制 |
| DIR-015-09 | 关闭与切世界 | **审查通过** | TimelinePanel.reloadForCurrentWorld |
| DIR-015-10 | 异步资源隔离 | **审查有残留** | clearAll / bindWorld；真机待验 |
| DIR-015-11 | UI 反馈 | **审查通过** | PersistenceSaveStatus / Diagnostics |
| DIR-015-12 | 回归测试 | **已补充** | 见第 10 节 |
| DIR-015-13 | 交付 | **本报告 + BUILD SUCCESSFUL** | — |

## 3. DIR-015-00 遗留修复

### 00.1 路径编辑可用性（R01）

拆分：

| API | 用途 |
|-----|------|
| `editReason` | 播放/拖拽/锁定等；**不含**引用封锁 |
| `deleteReason` | 上述 + 引用 > 0 |

`ActorPathLibraryPanel`：打开/重命名用 `editReason`；删除按钮与确认用 `deleteReason`。  
语言键 `gui.director.actor.path.in_use` 已写入 zh_cn / en_us。

### 00.2 路径删除 Redo（R02）

`requireDeletable` 放入删除 Lambda（Execute/Redo 共用）：库归属、锁定、引用。拒绝时抛错，不改库/历史移动（History 仅 APPLIED 后移栈）。

### 00.3 安全插入接入业务链（R03）

| 入口 | 用法 |
|------|------|
| `BbModelAssetEditing` 导入 redo | `addIfAbsent`（失败回滚已加骨架） |
| `ActorPlacementEditing` 创建演员 | `addActorIfAbsent` |
| `ActorProjectEditing.createGroup` | `addGroupIfAbsent` |
| 动画库 | 既有 `insertUnique` → `addIfAbsent` |
| 模型属性编辑更新 | 保留 `register`（明确更新） |
| 加载 / Undo 恢复 | 保留 `register*` |

### 00.4 弹窗与历史

保留 one-shot popup、延后 clear、discard 纳入 mutatingHistory；本轮未再展开命令专项。

## 4. 工程生命周期矩阵（DIR-015-01 / 09）

| 入口 | 身份 | 未提交编辑 | 播放/导出 | 保存 | 历史 | 选择/临时 | 资源/异步 |
|------|------|------------|-----------|------|------|-----------|-----------|
| New Project | `resetToEmpty` + revision++ | cancelTransient | 应先停 | 写空工程 | clear | clear | 重置库 |
| Open/Reload | `reload` → `project_restored` | cancel pending recovered | — | 加载 | clear | clear | 重载库 |
| Save Project | 当前 revision + Path | — | 不挡 Save | `TimelineModel.save` 协调 | 保留 | 保留 | flush 队列 |
| Reset Workspace | timeline_reset | cancelInteraction | — | 空工程 | clear | clear | 可选清容器 |
| 切世界 | WorldIdentifier | clearWorkspace | 停采样 | reloadForCurrentWorld 前清态 | clear | clear | Preview/Skin clear |
| 关编辑器 | 同会话 | cancel | soft exit | `saveNow` / Project exit | 保留至下次开 | — | 相机软退出 |
| 导出中 | — | — | blockEditing | 拒绝编辑命令 | — | — | — |

证据：`ProjectCommandsImpl`、`TimelinePanel.reloadForCurrentWorld`、`DirectorUIManager` 世界切换、`TimelineCommandHistory`、`VideoExportManager.blockEditingDuringExport`。

## 5. 工程身份与世界隔离（DIR-015-02）

| 机制 | 作用 |
|------|------|
| `TimelineModel.projectRevision` | 同实例 reload/reset 代次；恢复确认绑定 |
| `WorldIdentifier` | 存档切换检测 |
| `AnimationAssetLibrary.bindWorld` | 换世界文件清库 |
| `ActorRegistryManager.boundRegistryFile` | 队列按 Path |
| `ActorPathLibraryManager.boundPathsFile` | 同上 |
| History `project_restored` / 跨模型拒绝 | 旧命令不入新工程 |

**未**新建第二套 generation 系统。

## 6. 工程文件清单（DIR-015-03）

| 数据域 | 权威 | 参与 Save Project | 异步队列 | SaveGuard | 切世界 flush |
|--------|------|-------------------|----------|-----------|--------------|
| Timeline | TimelineModelPersistence | 是 | 否（同步） | 是 | reload |
| ActorRegistry | ActorRegistryManager | 是（saveImmediately） | 是 | 是 | flush+load |
| Actor Paths | ActorPathLibraryManager | **本轮纳入** | 是 | 是 | reload |
| Animation assets | AnimationAssetPersistence | 是 | 否 | 是 | clear+load |
| Custom Rigs | CustomRigPersistence | 是 | 否 | 是 | clear+load |
| Custom Models | CustomModelPersistence | 是 | 否 | 是 | clear+load |
| Containers | ContainerPersistence | 独立（切世界 load） | — | 是 | loadIfChanged |
| Saved poses | ActorSavedPoseLibrary | 独立编辑保存 | — | — | reload API |
| Skins | 世界皮肤目录 | 文件拷贝 | 纹理缓存 | — | clearAll |
| UI 布局 / ImGui ini | LayoutPersistenceManager | 全局/世界布局 | — | — | reload |
| DirectorConfig | 用户配置 | 否（非工程） | — | — | — |

## 7. 跨文件保存协调（DIR-015-04 / 05 / 06）

**调用链：**  
`ProjectCommandsImpl.saveProject` →（恢复确认）→ `performSave` → `TimelineModel.save()` →  
Timeline 文件 + ActorRegistry.flush + **Path.flush** + Animation/Rig/Model `saveToWorld`。

**行为：**

- 任一域失败 → `save()` 返回 false；日志列出各域结果。
- `AutoSaveManager.flushNow`：失败**不**清 dirty；成功才清。
- 恢复保护：未授权时 `save()` 直接 false；自动保存不能授权。
- **不**实现跨文件原子提交；部分成功可识别，用户可重试。

**异步队列（DIR-015-06）：**  
`ActorLibrarySaveQueue` 按 Path `pending.put` 合并；`flush` 写最新快照；方法均 `synchronized`，延迟任务不会与 flush 交错写旧快照。测试：`ActorLibrarySaveQueueOrderTest`。

## 8. 加载一致性与恢复保护（DIR-015-07 / 08）

- `reloadForCurrentWorld`：先 reset 内存（`timeline_reset`）再按世界加载；Rig 先于 Animation。
- Diagnostics **保留**缺失引用身份，不按名称改绑。
- 恢复：`PendingRecoveredSave(revision, Path)`；过期确认不写盘；成功写入后才 `completeRecoveredOverwrite`。
- 各库 SaveGuard：有损/失败禁写回。

## 9. 异步资源隔离（DIR-015-10）

| 入口 | 切世界/关工程 | 过期结果 |
|------|---------------|----------|
| Skin | `ActorPreviewResources` → `clearAll` | 缓存清空；无 generation 令牌（残留） |
| Animation bindWorld | 换文件 clear | 保存校验 belongsTo |
| RRP debounce | cancel 旧 schedule | 既有 |
| Custom model preview | `clear()` | 按 actor 移除 |
| ActorPath / Registry 队列 | flush 当前 Path | Path 绑定 |

**残留：** 皮肤/网格后台完成帧若晚于 clearAll，需真机确认是否回写；不在本阶段重写渲染资源系统。

## 10. UI 反馈（DIR-015-11）

复用 `PersistenceSaveStatus`（分 source 锁存失败）、恢复弹窗、`ActorProjectDiagnostics`、路径 deleteReason 提示。  
不向用户展示 revision / 线程号。

## 11. 实际修改文件

| 文件 | 变更 |
|------|------|
| `ActorPathEditAvailability.java` | editReason / deleteReason |
| `ActorPathLibraryPanel.java` | 分离编辑与删除禁用 |
| `ActorPathEditing.java` | requireDeletable 于删除 Lambda |
| `BbModelAssetEditing.java` | 导入 addIfAbsent |
| `ActorPlacementEditing.java` | 创建 addActorIfAbsent |
| `ActorProjectEditing.java` | 建组 addGroupIfAbsent |
| `TimelineModel.java` | Save 含 Path；部分失败日志 |
| lang zh_cn / en_us | `path.in_use` |
| 测试 | 路径可用性/Redo、队列合并 |
| 本报告 | `docs/reviews/phase-1.6-project-lifecycle-final-closure.md` |

## 12. 修改前后行为差异

| 场景 | 修改前 | 修改后 |
|------|--------|--------|
| 路径被引用 | 无法打开/重命名 | 可打开与重命名；仅禁删 |
| 删路径后绑定再 Redo | 可能删掉形成悬空引用 | Redo 重检引用并拒绝 |
| BbModel 导入 | register 可覆盖 | addIfAbsent 拒绝冲突 |
| Save Project | 可能漏刷 Path 库 | 纳入 Path flush |
| 部分保存失败 | 仅 false | 日志分域结果 |

## 13. 回归测试（DIR-015-12）

| 测试 | 断言 |
|------|------|
| `ActorPathEditAvailabilityTest.referencedPathAllowsEditButBlocksDelete` | edit 空 / delete 非空 |
| `…referencedPathCanBeRenamed` | 引用下可改名入历史 |
| `…deleteRedoRevalidatesReferences` | Undo 后绑定 → Redo 抛错且路径仍在 |
| `ActorPathReferencesTest.*` | 既有计数/拒删/可删 |
| `ActorLibrarySaveQueueOrderTest.newerFlushReplacesQueuedSnapshotForSamePath` | pending 合并；flush 写 S2 |
| `AssetIdentityIsolationTest.*` | addIfAbsent 不覆盖 |
| `ProjectCommandsRecoveredSaveTest.*` | 既有恢复确认 |
| `TimelineCommandHistoryLifecycleTest.*` | 既有历史/容量 |

## 14. 构建结果

```text
.\gradlew.bat test build
BUILD SUCCESSFUL in 33s
9 actionable tasks: 5 executed, 4 up-to-date
```

Minecraft 真机：**未进行**。

## 15. Minecraft 人工测试清单

1. 路径绑定 Route 后：可打开编辑器、可重命名；删除禁用并提示。  
2. 删未引用路径 → Undo → 绑定 Route → Redo：应失败且路径仍在。  
3. Save：改路径后显式保存，重启世界路径仍在。  
4. 恢复工程：自动保存不写盘；确认后写盘；中途 Reload 旧确认失效。  
5. A→B 切档：时间线/演员/路径不串档；预览皮肤刷新。  
6. Timeline 成功但故意失败某一资产库（只读文件）时：状态栏失败、dirty 保留、重试可成功。  
7. 关闭 Director：软退出相机/输入正常（Phase 0 回归）。

## 16. 已确认 / 未确认 / 延后

| 类型 | 项 |
|------|-----|
| 已确认并修复 | 路径引用误伤编辑；删除 Redo；Save 漏 Path；安全插入未接入 |
| 已检查且正确 | 队列 Path 合并；恢复保护；History 隔离；Diagnostics 不改绑 |
| 证据不足待验 | 皮肤/RRP 异步完成后回写；GPU 释放时效 |
| 真机 | 上表清单 |
| 延后 | 跨文件原子提交；统一 Project 根；渲染专项；Phase 2+ 业务 |

## 17. Phase 0–1 剩余问题归属

| 问题 | 归属 |
|------|------|
| 跨文件原子提交 / 工程级事务 | 明确不做；部分成功可识别即可 |
| Undo 后 UI Selection 陈旧 | Phase 8 UI 工作流 |
| 异步纹理 generation 令牌 | Phase 6 渲染资源 |
| Camera / Animation / Gizmo 数学 | Phase 3–5 |
| 导出管线 | Phase 7 |

## 18. 本轮结束

Phase 1.6（Phase 1 基础架构计划收尾）完成。**停止修改**，等待独立验收，**不**自动进入 Phase 2。
