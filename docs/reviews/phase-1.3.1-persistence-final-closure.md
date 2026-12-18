# Phase 1.3.1 — 持久化安全最终收尾

## 1. 修改前 HEAD

审查基线：`2cc6d621e5f90243f2e219f0cdca6218a0e8fd83`

前置报告：`docs/reviews/phase-1.3-persistence-safety.md`

本轮为 Phase 1.3 最终收尾，不引入 Project 聚合、数据库或跨文件 ACID，不进入 Phase 1.4。

## 2. 实际修改文件

| 文件 | 变更 |
|------|------|
| `TimelineModel.java` | 恢复状态绑定 Path；一次性覆盖授权；成功后才解除保护 |
| `TimelineModelPersistence.java` | 确认写入与 Path 绑定；有损 Actor clip 计数；工程级 keyframe UUID Set |
| `ProjectCommandsImpl.java` | 恢复工程 Save 弹出确认；取消不写；退出不隐式确认 |
| `DialogManager.java` | 复用 ImGui Modal：`showRecoveredSaveConfirm` |
| `DirectorLang` + `en_us.json` / `zh_cn.json` | 恢复保存确认文案 |
| `ActorRegistryManager.java` | `save()` → `scheduleSave()`；工程路径继续 `saveImmediately()` |
| `ActorAppearanceEditing` / `BbModelAssetEditing` / `ActorProjectEditing` / `ActorPlacementEditing` / `ActorProjectPropertyAdapter` | 高频编辑 schedule；结构变更 immediate |
| `TimelinePersistenceSafetyTest.java` | 确认/取消/失败/跨世界/跨轨 UUID 等生产路径断言 |

## 3. 恢复状态转换及保存确认流程

```
部分恢复加载
  → markRecoveredPartialLoad(file)
  → SAVE_GUARD.loadFailed(file)
  → PersistenceSaveStatus TIMELINE failure
  → recoveredOverwriteAuthorized = false

自动保存 / saveNow / exit
  → recovered && !authorized → 拒绝写入主文件

用户 Save
  → DialogManager 确认框
  → 取消：保持保护
  → 确认：authorizeRecoveredOverwrite()（仅授权本次）
       → saveToFile(bound file)
         → 成功：completeRecoveredOverwrite(file) 解除保护 + reportSuccess
         → 失败：revoke authorization；保持 recovered + Dirty/失败反馈
```

正常工程 Save 不弹窗。确认不会在写入前清除 SaveGuard（避免无保护窗口）；授权写入可跳过 guard 检查，成功后再 `clearSaveGuard(boundFile)`。

## 4. 恢复状态与目标文件绑定

| 字段 | 作用 |
|------|------|
| `recoveredPartialLoad` | 有损恢复标志 |
| `recoveredTimelineFile` | 发生恢复时的绝对 Path |
| `recoveredOverwriteAuthorized` | 一次性覆盖授权 |

规则：

1. 确认覆盖只能写入 `recoveredTimelineFile`（若绑定非空）。
2. 向其他 Path 写入会拒绝并消费本次授权。
3. `clearRecoveryContext()` / 世界重置只清内存标志，不清除其他文件的 SaveGuard。
4. 正常加载调用 `clearRecoveryContext()` + `SAVE_GUARD.loaded(该文件)`，不再 `dismiss` 整个 TIMELINE 域（避免误清其他失败源）；成功覆盖用 `reportSuccess(SOURCE_TIMELINE)`。

## 5. 有损恢复路径审计

| 路径 | 分类 | 本轮结论 |
|------|------|----------|
| 损坏轨道跳过 | C 有损 | 已触发 preserve + 写保护 |
| 未知/缺类型 EntityClip `continue` | C 有损 | **FIXED**：计入 `skippedActorClips` → preserve + 保护 |
| 损坏 EntityClip catch | C 有损 | **FIXED**：同上计数 |
| `restoreActorWrappers` 跳过 | C 有损 | 既有计数 → 保护 |
| Clip 关键帧非法跳过 | C 有损 | `skippedClipKeyframes` → 保护 |
| `hasUnknownActorClips` 备份 | C | 额外 `.unsupported-clips-` 副本；若随后跳过片段则进保护 |
| 重复 UUID 重分配 | B 无损修复 | 告警；不进入恢复保护 |
| 旧文件缺 UUID | A 兼容迁移 | 生成 UUID；可正常保存 |
| Schema 迁移 | A | 仅全成功加载后写回 |
| 缺失 Actor 引用字符串 | B | 保留引用，不自动绑第一项 |
| `LightLifecycle.cleanLoadedProject` | 产品行为 | 清理无引用灯光；非静默绑错；不升级为恢复失败 |
| Container 重复绑定 | C（拒绝） | 严格模式拒绝 / recover 路径既有策略 |

## 6. UUID 作用域真实调用链证据

| 调用链 | 证据 | 结论 |
|--------|------|------|
| `TimelineModel.findTrackForKeyframe` | 按 `keyframe.getId()` 跨全部轨道匹配 | **需要工程级唯一** |
| Camera Graph `deleteKeyframes` | 同轨 automation + path 用 UUID Set 过滤 | 同轨跨片段也需唯一 |
| Selection | 持有对象引用 / Actor UUID，非全局 keyframe 索引 | 不单独要求 |
| 命令 Undo | 对象引用为主 | 不单独要求 |

本轮将 `seenKeyframeIds` 提升为 `restoreDTO` 级单 Set，覆盖各轨 automation 与 CustomPathClip 内相机关键帧。

合法共享引用（多处指向同一对象）未破坏：仅在**反序列化列表中出现重复身份**时为后者分配新 UUID。

Track 稳定 UUID → Phase 1.4。

## 7. ActorRegistry 保存调用者分类

| 调用者 | 策略 |
|--------|------|
| `TimelineModel.save` / `TimelinePanel.saveNow` / `ActorDeletionService` | `saveImmediately` |
| `ActorPlacementEditing` 创建/撤销放置 | `saveImmediately` |
| `ActorProjectEditing` 创建/删除分组 | `saveImmediately` |
| `ActorProjectEditing` 外观/分组成员属性 | `scheduleSave` |
| `ActorAppearanceEditing` / `BbModelAssetEditing` | `scheduleSave` |
| `ActorProjectPropertyAdapter` 成员勾选 | `scheduleSave` |
| `ActorRegistryManager.save()` | **改为** `scheduleSave`（默认编辑路径） |

工程主动保存仍等待 `saveImmediately` 真实结果。队列 Path 隔离与失败重试保留（既有 `ActorLibrarySaveQueueTest`）。

## 8. 新增测试及实际断言

`TimelinePersistenceSafetyTest`：

1. 生产 save→load 往返  
2. 写入失败保留原件  
3. 部分恢复阻止自动保存；取消保持原件；确认成功后解除保护  
4. 确认后写入失败：保持 recovered，授权撤销，后续 autosave 仍拒写  
5. 世界 A 授权不能写 B；完成 A 不解除 B  
6. 正常加载不清除其他文件保护  
7. 同轨重复 UUID  
8. **跨轨 + path clip** 重复 UUID  
9. Season/Time/Weather 参数往返  
10. 多相机关键帧顺序  

禁止测试额外 `clearSaveGuard(file)` 伪装生产确认路径。

## 9. 构建结果

```text
.\gradlew.bat test build
BUILD SUCCESSFUL in 32s
9 actionable tasks: 5 executed, 4 up-to-date
```

未做 Minecraft 真机测试，**不宣称真机通过**。

## 10. 未解决问题及优先级

| ID | 优先级 | 说明 | 去向 |
|----|--------|------|------|
| 跨文件部分成功 | P2 | Timeline 成功 / Actor 失败无回滚 | Phase 1.6 |
| Disconnect flush 协议 | P2 | 退出世界未统一 flush 全部模块 | Phase 1.6 |
| Track UUID | P2 | 命令系统需求未证实 | Phase 1.4 |
| 恢复确认仅菜单 Save | P2 | 无独立「另存为修复」工作流 | 产品可选 |
| Actor 动画片段端到端往返 | P3 | 仍可加强 | 测试债 |

## 11. Minecraft 真机测试清单

1. 损坏轨道工程：加载后 autosave 不覆盖；取消确认后仍不覆盖；确认后覆盖且 `.recovered-tracks-` 仍在。  
2. 确认后人为制造写失败（只读目录）：保护仍在，再次 Save 仍需确认。  
3. 切换世界：世界 A 恢复态不能影响世界 B 存档。  
4. 拖动演员属性 / Gizmo：主线程无明显卡顿；关闭编辑器后 Actor 数据仍落盘。  
5. 跨轨同 UUID 异常文件：两对象均可见且选择/删除不串对象。

## 12. Phase 1.6 登记（非本轮）

- 跨文件保存编排与失败重试  
- 统一工程生命周期 / 断连 flush  
- 加载顺序与依赖清单产品化  

## 13. 本轮结束

Phase 1.3.1 完成。**停止修改**，等待独立验收，**不**自动进入 Phase 1.4。
