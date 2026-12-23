# Phase 2.8-C.1 — Actor Asset Identity, Compatibility & Persistence Hardening

**基线提交**：`4579917aebce9eda8060c78868b7691ca692bb39`  
**阶段**：局部缺陷修复（非 Format v3 / 非 C.2）  
**产品方向（确认，本轮不实施归档升级）**：共享创作资产库 + 工程独立实例 + 自包含工程快照  

---

## 1. 开发基线

| 项 | 值 |
|---|---|
| 仓库 | https://github.com/Theopote/Director_Mod |
| 基线 | `4579917a`（C.0 审计交付） |
| 参考 | `PHASE_2_8_A_*`、`PHASE_2_8_C0_*`、`Phase28C0ActorAssetOwnershipAuditTest` |
| 禁止 | Archive Format v3、工程资产目录、资产数据库、C.2 实施 |

---

## 2. 确认缺陷与根因

| ID | 根因 | 本轮处理 |
|---|---|---|
| ACT-A-08 | `TimelineClipCopies.assignCopyIds` 未递归 `spawnBoneAnimation` | **已修复** |
| ACT-A-12 | `canChangeType` 用 `accepts(CUSTOM,*)`（恒 false） | **已修复**（按目标类型有效骨架） |
| ACT-A-13 | `resetInMemoryToDefaults` 清空共享 `AnimationAssetLibrary` RAM | **已修复**（保留世界共享库） |
| ACT-A-01B | Format v2 不嵌入演员资产 | **C.2 专项**（本轮仅诊断提示） |
| ACT-A-17 | meaningful content 忽略演员资产 | **C.2 统一** |
| C0-EXPORT-GAP | 导出冻结范围 | **G 阶段** |
| C0-DIRTY-SCOPE | Dirty 边界 | **C.2** |
| 克隆失败路径 | 命令 REJECTED 仍可能返回未注册对象 | **已加固** |
| CustomRig/Model 跨世界写 | 无 `belongsTo` 校验 | **已修复** |

---

## 3. 修改文件清单

### 生产代码
| 文件 | 变更摘要 |
|---|---|
| `TimelineClipCopies.java` | `assignCopyIds` 递归 `spawnBoneAnimation` |
| `ActorRigCompatibility.java` | `canChangeType` / `resolveTargetRig` / `acceptsTarget` |
| `TimelineModel.java` | 新建工程不再 `AnimationAssetLibrary.clear()` |
| `ActorProjectEditing.java` | 克隆成功校验；失败丢弃半成品；保存失败 schedule 重试 |
| `ActorProjectDiagnostics.java` | 分类诊断、皮肤/纹理/越界、Format v2 范围提示、log 去重 |
| `ActorsPanel.java` | 诊断 UI 支持无 track 的 NOTICE |
| `CustomRigLibrary.java` / `CustomModelLibrary.java` | `bindWorld` / `belongsTo` |
| `CustomRigPersistence.java` / `CustomModelPersistence.java` | 加载绑定；保存拒绝跨世界 |
| `ActorSkinTextureManager.java` | `resolveSkinPath` 公开供诊断 |
| `en_us.json` / `zh_cn.json` | 新增诊断文案 |

### 测试 / 文档
| 文件 | 变更摘要 |
|---|---|
| `Phase28C0ActorAssetOwnershipAuditTest.java` | 证据等级修正；修复后契约 |
| `Phase28C1ActorAssetHardeningTest.java` | **新增** C1-T01—T25 |
| `ActorProjectDiagnosticsTest.java` | 过滤 Format v2 NOTICE |
| `PHASE_2_8_C1_ACTOR_ASSET_HARDENING_REPORT.md` | 本报告 |

---

## 4. 复制身份与共享语义矩阵

| 操作 | 父 UUID | 内嵌子片段 UUID | 子关键帧 UUID | 可变对象 | 动画资产 ID |
|---|---|---|---|---|---|
| `TimelineClipCopies.copyEntityClip` | 新 | 新 | 新 | 不共享 | **保留引用** |
| 持久化 / Undo 快照 DTO 往返 | 保持 | 保持 | 保持 | 新对象但同 id | 保持 |
| `makeIndependent` | — | — | — | — | 生成新资产并仅重绑目标 |

普通复制不无条件复制大型动画资产。独立化必须走现有 `makeIndependent` / `makePresetIndependent`。

---

## 5. CUSTOM 兼容修复

- `accepts(CUSTOM, *)` **仍恒 false**（类型-only 门控不变）。
- `canChangeType(model, actorId, CUSTOM)`：用演员已有 `customRigId` → `RigDefinitions.find` 作为**目标有效骨架**，与动画资产 `rigId` 匹配则允许。
- 缺失骨架且存在动画引用 → 拒绝。
- 不兼容家族（如 COW）→ 拒绝。
- `ActorPropertyEditing.changeType` 入口经真实命令；Undo/Redo 恢复类型。
- ACT-A-09 风格覆盖仍留给 F 阶段。

---

## 6. 工程重置与资产保留行为

| 层级 | 新建工程 / `resetToEmpty` |
|---|---|
| A 工程实例（时间线） | 清空 |
| B 工程独立资产目录 | 尚无（C.2） |
| C 世界共享库 | **保留**（动画 / 注册表 / 路径 / 骨架 / 模型 / 皮肤文件） |

不再出现「内存空、磁盘仍有 animation_assets.json」的错误状态。真正切世界仍经 `loadFromWorld` / `bindWorld` 重绑。

---

## 7. 资产诊断分类

`ActorProjectDiagnostics.Reason` 扩展：

`MISSING_SKIN` · `MISSING_MODEL_TEXTURE` · `PATH_TRAVERSAL` · `FORMAT_V2_WORLD_ASSET_SCOPE`  
（既有：演员 / 动画 / 路径 / 自定义骨架模型 / 不兼容 / 关系 / 行为）

每条 Issue 含：`assetKind`、`reference`、`source`、`fingerprint()`。  
`logOnce` 30s 去重。扫描为手动触发，不做每帧文件哈希。  
**不做虚假版本漂移检测**；仅提示 Format v2 使用当前世界资产版本。

---

## 8. 克隆失败路径处理

- 仅当命令 `APPLIED` 且注册表含同一实例时返回克隆。
- 播放中 / 错误注册表 / 桥接拒绝 → 抛错且不留半成品。
- 保存失败：内存保留克隆 + `scheduleSave` 重试（不回滚身份）。
- Undo 不删共享皮肤/骨架/模型引用文件。

---

## 9. 世界归属与写入保护

与 `AnimationAssetPersistence` 对齐：

- `CustomRigLibrary` / `CustomModelLibrary`：`bindWorld` / `belongsTo`
- `saveToWorld`：未绑定到当前世界文件则失败，防止世界 A 库写入世界 B 路径
- `ActorPathLibraryManager` 已有 `boundPathsFile`（本轮未改交接事务）

---

## 10. C.0 测试证据修正

| 测试 | 修正 |
|---|---|
| C0-T02 | 真实 `loadArchive(A.director)` |
| C0-T06 | 非空资产保存 → clear → 重载关键帧 |
| C0-T07 | UUID + `assertNotSame` + 可变隔离（修复后契约） |
| C0-T10 | 真实 `canChangeType` + 注册资产 |
| C0-T13 | 播放拒绝路径 + 无半成品 |
| C0-T15 | 重置前非空动画库；断言 RAM+磁盘保留 |
| C0-T18 | 补充 100 演员保存/加载耗时与文件大小 |

原始审计缺陷记录保留在 C.0 报告；本轮测试改为正确行为契约。

---

## 11. 自动化测试映射

`Phase28C1ActorAssetHardeningTest`：

| 编号 | 场景 | 结果 |
|---|---|---|
| C1-T01—T04 | 复制 UUID / 对象 / 关键帧隔离 | PASS |
| C1-T05—T08 | 引用计数 / canExtend / 独立化 / Undo | PASS |
| C1-T09—T10 | 持久化身份；内部快照不改 id | PASS |
| C1-T11—T14 | CUSTOM 切换 / 缺失 / 不兼容 / Undo | PASS |
| C1-T15—T17 | 重置保留共享库与磁盘 | PASS |
| C1-T18 | 世界切换重绑 | PASS |
| C1-T19—T20 | 分类诊断与去重 | PASS |
| C1-T21—T22 | 克隆拒绝与共享资源保护 | PASS |
| C1-T23 | 非空动画往返 | PASS |
| C1-T24 | 跨世界写保护 | PASS |
| C1-T25 | Format v2 回归 + 容量中位数 | PASS |

---

## 12. 性能测量（模型层，非 Minecraft FPS）

C1-T25 预热后 3 轮中位数（本机一次运行，见测试 stdout）：

| 场景 | 记录项 |
|---|---|
| 100 个含关键帧的动画资产 | 文件大小、saveMedian、loadMedian |
| 大量片段共享同一资产 | `referenceCount == 21`（1+20 副本） |
| 100 演员注册表 | C0-T18：create / save / load / 文件字节 |

未改序列化格式。具体毫秒数以当次 `gradlew test` 控制台为准。

---

## 13. Format v2 回归结果

- ZIP 仍仅含 `manifest.json` / `timeline_model.json` /（可选）`containers.dat`
- **不含** actor_registry / animation_assets / paths / rigs / models
- `SNAPSHOT_DEPENDENCY_NOTICE` 不变
- 未升级 `FORMAT_VERSION`

---

## 14. 冻结模块保护

未改动：B/B-R1 生命周期、渲染 / Sodium / Iris、容器虚实、World Restore Journal、Chunk IO、BlockEntity NBT、工程事务 COMMITTED、世界交接 Coordinator、Timeline Schema v2、**Archive Format v2**、紧凑序列化、摄像机、音频、片段定位、路径/混合/IK/注视数学。

---

## 15. 真机验收清单

- [ ] 复制含内嵌骨骼动画的 Spawn：编辑副本不影响原片段
- [ ] 共享动画引用计数为 2 时无法隐式延长；独立化后可分别编辑
- [ ] CUSTOM：有合法 customRigId 时可切回；缺失骨架有明确提示
- [ ] 新建工程后世界动画库仍可浏览使用；磁盘文件未删
- [ ] 场景诊断：缺失皮肤/动画/骨架分类显示；Format v2 范围提示非错误
- [ ] 克隆失败（播放中）不选中幽灵演员；Undo 克隆不影响原皮肤文件
- [ ] 克隆演员皮肤真机显示（C0-CLONE-SKIN，仍为验证缺口）

---

## 16. 未解决问题及 C.2 待办

1. **ACT-A-01B / Format v3**：工程快照嵌入引用资产闭包（C.2.0 设计 → C.2.1 实施）
2. **ACT-A-17 / Dirty 范围**：meaningful content 与共享库 Dirty（C.2.2）
3. **Save As 隔离**：蓝衣 A / 红衣 B 语义依赖 C.2 快照
4. **C0-EXPORT-GAP**：导出冻结 paths/skins 等（G）
5. **ACT-A-09**：changeType 风格覆盖（F）
6. **C0-CLONE-SKIN**：真机纹理验证

**本轮停止。等待 C.1 审查与真机验收。禁止提前进入 C.2。**

---

## 构建与测试统计

命令：`.\gradlew.bat test build --rerun-tasks`

| 项 | 值 |
|---|---|
| 全量 JUnit | **3,202** |
| 失败 / 错误 / 跳过 | **0** / **0** / **3** |
| 测试套件数 | 513 |
| 构建结果 | **BUILD SUCCESSFUL** |
| 耗时 | **2m 11s** |
| 产物 | `build/libs/director-1.0.0.jar`（21,796,315 B）、`director-1.0.0-sources.jar`（11,082,011 B） |

相对 C.0（3,191）净增约 11（C1 硬化套件等方法）。失败仍为 0。

*C.1 完成。停止实施。等待审查与真机验收。禁止提前进入 C.2。*
