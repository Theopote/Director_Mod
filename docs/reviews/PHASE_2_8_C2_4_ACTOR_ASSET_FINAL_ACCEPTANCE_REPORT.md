# Phase 2.8-C.2.4 — 演员资产系统综合收尾与最终验收

**Baseline**: `ae32a51f`  
**Status**: Delivered — 等待审查及真机验收（不进入 Phase 2.8-D）

---

## 1. PRE-01 ～ PRE-04 修复情况

| ID | 问题 | 结论 |
|---|---|---|
| PRE-01 | 保存二进制仍可能读导出冻结 | **已修**：`ProjectAssetAuthority.findSkinBytesForSave` / `findModelTextureBytesForSave`；Builder 只用保存链 |
| PRE-02 | 导出未覆盖共享皮肤/纹理；loadEffective 未接入 | **已修**：`captureForExport(timeline, registry)` 收集演员+闭包；Warmup / 模型编辑走 `loadEffective`；冻结字节防御性拷贝 |
| PRE-03 | 旧视图 Dirty / 修改新工程 | **已修**：视图 `identity` + `requireCurrent()`；合并库 mutate 拒绝失效视图；overlay 动画 metadata → Dirty |
| PRE-04 | Tombstone 不跨保存重开 | **已修**：`actor_assets.json` 可选 `suppressed[]`；安装时恢复删除标记；保存写入当前 suppressed |

---

## 2. 实际生产调用链

| 场景 | 解析顺序 |
|---|---|
| 工程保存（JSON + 二进制） | Project overlay / Authority → Shared disk → Missing（**无 Export**） |
| 预览 / 采样 | Export freeze → Project → Shared |
| 导出捕获 | `ExportActorResources` → JSON 库拷贝 + `ProjectAssetBinaryBundle.captureForExport` |
| 模型贴图渲染预热 | `CustomModelTexturePaths.loadEffective`（工程字节物化到 `.project_texture_cache/<hash>/`） |
| 工程内编辑动画 | CoW → overlay；metadata / register / remove 走当前视图 |
| 删除工程素材 | overlay remove + tombstone → 归档 `suppressed` → 重开仍隐藏共享同 ID |

---

## 3. T01–T24 证据

套件：`Phase28C24ActorAssetFinalAcceptanceTest`（+ 既有 C.2.3 / C.2.3-R1 回归）

| ID | 等级 | 结果 |
|---|---|---|
| T01 保存忽略导出冻结二进制 | BEHAVIOR | 通过 |
| T02/T03 无 overlay 捕获共享皮肤/纹理 | BEHAVIOR | 通过 |
| T04 冻结字节不可变 | CONTRACT | 通过 |
| T05–T07 有效贴图 / 再归档 / 指纹隔离 | BEHAVIOR | 通过 |
| T08/T09 旧视图拒绝修改 | BEHAVIOR | 通过 |
| T10 overlay 再编辑 Dirty | BEHAVIOR | 通过 |
| T11 Make Unique + Undo/Redo | BEHAVIOR | 通过 |
| T12/T13 骨架/模型隔离 | CONTRACT | 通过 |
| T14 删除保存重开 | BEHAVIOR | 通过 |
| T15 Save As 闭包 | PARTIAL（`saveArchive` 生产 API） | 通过 |
| T16 A/B/C 切换 | BEHAVIOR | 通过 |
| T17 加载失败恢复视图 | BEHAVIOR | 通过 |
| T18 新建工程清叠加 | BEHAVIOR | 通过 |
| T19 旧归档无 actor_assets | BEHAVIOR | 通过 |
| T20 损坏二进制拒绝 | CONTRACT | 通过 |
| T21/T22 Runtime 解绑 / 步幅 | CONTRACT | 通过 |
| T23 导出结束恢复查找 | BEHAVIOR | 通过 |
| T24 50 演员保存加载冒烟 | PARTIAL | 通过（见性能） |

---

## 4. 完整构建

执行：`.\gradlew.bat test build --rerun-tasks`

| 指标 | 实测 |
|---|---|
| 结果 | **BUILD SUCCESSFUL** |
| 测试总数 | 3619 |
| 通过 | 3616 |
| 失败 / 错误 | 0 / 0 |
| 跳过 | 3 |
| 新增测试 | +18（相对 C.2.3-R1 的 3601） |
| 构建耗时 | 2m 21s（测试段约 1m32s） |

---

## 5. 性能实测

| 场景 | 记录 |
|---|---|
| 50 演员 + 共享 walk 动画 | T24 打印 `saveMs` / `loadNs`（本机冒烟，无固定 SLA） |
| 物化贴图缓存 | 按内容哈希分目录，避免同 ID 不同内容别名 |
| 每帧行为 | 未引入每帧全库复制 / 磁盘读 / PNG 解码（沿用既有生命周期） |

更大规模（100 演员）与峰值内存列为真机加深项。

---

## 6. 已知限制

- Save As **命令 UI 会话**未单独驱动；归档 API 与另存为写盘路径一致（T15 PARTIAL）。
- 符号链接逃逸依赖 OS 权限（CI 可能 MANUAL_REQUIRED）。
- 超大工程内存峰值未在本轮固定基准机上完整 profiling。
- 「移除工程覆盖并恢复共享」未单独做 UI 按钮；当前删除 = 工程内抑制共享同 ID（可经 `suppressed` 持久化）。显式恢复共享可通过重新 register 共享副本或清除 suppressed（未做专用面板）。

---

## 7. 精简真机验收清单

1. 工程 A 皮肤/贴图 → 另存为 C → 无原世界文件机器上打开并再保存  
2. 导出中修改共享皮肤 → 导出帧不变；结束后预览恢复工程/共享生效版  
3. 删除工程动画 → 保存重开 → 列表不出现共享同名；共享磁盘仍在  
4. 工程 A/B 同 ID 不同内容切换后再导出  
5. 路径距离时钟与演员选择在多次工程切换后正常  
6. 50+ 演员工程保存/打开手感可接受  

---

## 8. Phase 2.8-C 冻结条件

**具备有条件冻结条件**：素材权威、二进制再归档、编辑隔离、删除持久化与导出闭包已在自动化层闭合。

剩余工作为真机清单确认，而非继续扩大素材管理架构。建议：**Phase 2.8-C 有条件冻结，真机验收通过后正式关闭；不进入 2.8-D 直至审查确认。**
