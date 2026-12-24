# Phase 2.8-C.2.3 — Actor Asset Closure & Portable Project Snapshot

**Baseline**: `5c1576b2`  
**Status**: Delivered (stop — do not enter C.2.4 / Phase D)

---

## 1. 实际素材依赖矩阵

| 来源 | 字段 | 类型 | 打包 |
|---|---|---|---|
| 工程演员注册表（含未上时间线） | `customRigId` / `customModelId` / `skinFileName` | CUSTOM_RIG / CUSTOM_MODEL / SKIN | 是 |
| 时间线 DTO | `animationId` / `spawnBoneAnimationId` | ANIMATION_ASSET | 是（非内置） |
| AnimationAsset | `rigId` | CUSTOM_RIG | 传递 |
| CustomModel | `rigId` + 贴图 | CUSTOM_RIG / MODEL_TEXTURE | 传递 |
| 内置骨架 / 程序化 AnimationLibrary / 原版 | — | — | 否 |

实现：`ProjectAssetDependencyCollector` + `ProjectAssetSnapshotBuilder`。

---

## 2. 素材解析优先级

1. `ExportResourceViews`（导出会话冻结）
2. `ProjectAssetViews` 合并视图（快照命中优先，否则回落共享）
3. `*Library.getEditorInstance()` 共享库
4. 缺失 / 损坏分诊（`ProjectAssetDiagnosis`）

工程打开安装内存叠加层，**不写回**共享库磁盘文件。

---

## 3. 归档条目格式（Format v2，版本号不变）

| 条目 | 说明 |
|---|---|
| `actor_assets.json` | format `director:actor_assets`，schemaVersion=1；assets[] 含 kind/id/archivePath/byteLength/sha256/payload |
| `actor_files/<kind>/<id>/...` | 二进制皮肤/贴图 |

态：ABSENT（旧包） / PRESENT（含显式空） / 损坏提交前拒绝。  
**无新增世界磁盘事务域。**

---

## 4. 文件安全策略

- `ProjectAssetPathSafety`：相对路径规范化、拒绝绝对/盘符/UNC/`..`/空段、真实路径落在根内、拒绝符号链接
- 完整性：长度 + SHA-256；PNG 签名与尺寸上限（4096）
- 限额（依据：在既有 321 MiB 归档预算上增加可控素材预算）：
  - 清单 8 MiB；单文件 16 MiB；二进制合计 128 MiB；文件条目 ≤256；归档条目 ≤280

---

## 5. 资源生命周期

- 工程切换：替换/清空 `ProjectAssetViews`；`ActorSkinTextureManager.clearAll()`；缓存键含内容指纹
- 新建工程：`ProjectAssetViews.clear()`；共享库保留
- 禁止每帧全库遍历 / 磁盘读

---

## 6. 工程编辑 vs 共享编辑

| 入口 | 行为 |
|---|---|
| `getInstance()` | Export > Project-merge > Shared |
| `getEditorInstance()` | 仅共享；磁盘持久化只走这里 |
| merge `register` / Make Unique | 写入叠加层，标记 Dirty，不污染共享 |
| 同 ID 多片段 | 共享编辑语义保留 |

---

## 7. 事务交接及回滚

- 准备阶段校验素材快照；失败零副作用
- 提交：原子 `ProjectAssetViews.install/clear`；与演员/时间线/路径一致
- 提交前失败：`ProjectAssetViews.restore(previous)`
- COMMITTED 后清理失败不回滚
- PRE-01：`restoreLiveRegistrySession` 不 re-arm；锁恢复且可写后再 `rearmDeferredSaveFromLive`

---

## 8. 预览与导出一致性

- 导出捕获走 `getInstance()` 解析层（含工程叠加）
- `ExportResourceViews` 仍最高优先，导出期间冻结

---

## 9. 测试及性能证据

| 套件 | 结果 |
|---|---|
| `Phase28C23PreRegistrySessionTest` | 通过 |
| `Phase28C23ActorAssetSnapshotTest`（T01–T32 抽样/合同） | 通过 |
| `Phase28C22*` 回归 | 通过 |
| 全量 `.\gradlew.bat test build --rerun-tasks` | **BUILD SUCCESSFUL** |

| 指标 | 实测 |
|---|---|
| 测试总数 | 3583 |
| 通过 | 3580 |
| 失败 / 错误 | 0 / 0 |
| 跳过 | 3 |
| 构建耗时 | 2m 10s（本机；测试段约 1m24s） |

**全量套件回归修复（本轮收尾）**：`applyInMemoryActorClearAfterResetCommit` 曾 `bind(null, getInstance())`，随后 `replaceAllInMemory` 换实例后 `ActorRuntimeController` 仍持有脱离工程的注册表，导致距离时钟退化为时间时钟（`ActorAnimationClockRegressionTest` / `ActorAuthoringExperienceTest` 在 C23 后失败）。已改为新建工程完全解绑，并在 Manager 换实例时 `replaceBoundRegistry` 同步。

性能：依赖收集 / 快照构建耗时写入 `BuildResult.collectNanos` / `buildNanos`（测试环境记录，无虚构提升数字）。

---

## 10. 尚未验证 / 移交后续

| ID | 问题 | 阶段 |
|---|---|---|
| R01 | 回滚 re-arm 与锁顺序（本轮已修并测） | 已关闭 |
| R02 | 长期 ActorRegistry 持有方（Selector/Runtime/Placement + Manager 换实例时 `replaceBoundRegistry` 同步；新建工程 `bind(null,null)`） | 已关闭核心 |
| R03 | 路径域新建工程提前丢弃延迟保存 | C.2.4 |
| R04 | 皮肤符号链接/内容边界（本轮有基础校验） | C.2.3 真机加深 |
| R05 | 真进程中断四域恢复 | C.2.4 |
| R06 | 旧工程迁移完整演员表现 | C.2.4 |
| — | 模型贴图 GPU 缓存跨工程指纹 | 真机 |
| — | T19 符号链接逃逸（CI 环境可能无 symlink 权限） | MANUAL_REQUIRED |

---

## 11. 真机验收计划

1. 工程 A 使用 Walk 动画保存 → 改共享库 Walk → 重开 A，动作应为快照版  
2. 工程 B 改动画 → A 不受影响；开 A 不覆盖共享库新版  
3. Save As 两份后分别编辑，互不污染  
4. 新建工程：共享动画/骨架/模型/皮肤仍在；工程叠加清空  
5. 导出视频与时间线预览动作一致；导出中改共享库不影响正在导出的帧  
6. 反复切换工程，皮肤纹理缓存不持续增长  

---

## 12. 交付文档

- `docs/design/ACTOR_PROJECT_ASSET_RESOLUTION_CONTRACT.md`
- 本报告
