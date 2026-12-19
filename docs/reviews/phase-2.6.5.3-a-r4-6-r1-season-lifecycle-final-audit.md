# Director — Phase 2.6.5.3-A-R4.6-R1 审查与实现报告
## 季节系统最终生命周期安全验收

- **Review Baseline**: `b7e49b131f8622af45f88525eeca3c361a919fb9`
- **Previous implementation (R4.6)**: `636910bb5aa7576677642865abd1847d8fa4444c`
- **Build & Test**: `gradlew.bat test build` — **BUILD SUCCESSFUL**（2,618 tests completed, 0 failed, 3 skipped）

---

## 1. DIR-045-01 ~ DIR-045-05 逐项结论

| 编号 | 结论 | 处理 |
|---|---|---|
| **DIR-045-01** | **确认缺陷，已修复** | `setOverride` / `clearOverride` 统一走 `applyOverride`；比较修改前后**有效后端**；`exportHold` 下任何有效模式变化均拒绝（含 `null`） |
| **DIR-045-02** | **确认风险，已修复** | 分步清理保留；所有权步骤（雪/冰）独立执行；仅在两者成功时 `endSession`；部分失败抛出供 `DirectorModeCleanup` 重试；世界不可用则放弃并结束会话 |
| **DIR-045-03** | **确认可达风险，已加固** | `tick` / `awaitTerrain` 仅在 Director 激活或导出持有时 `beginSession`；无所有者时 tick 直接返回（证据：`WeatherWorldRendererMixin` 每帧调用 `tick()`） |
| **DIR-045-04** | **确认缺陷，已修复** | `exporting=false` 仍可提前（UI 语义）；`releaseExportHold` 移至状态恢复 `finally`；异常路径仍幂等释放 |
| **DIR-045-05** | **已补充** | 故障注入 + 真实虚拟冰状态测试；**非**完整 GPU 集成测试 |

---

## 2. 实际生产调用链

### 2.1 会话建立（合法所有者）
```
DirectorClientController.activateDirectorMode → SeasonBackend.beginSession
VideoExportManager.start → holdForExport → beginSession + exportHold
SeasonWorldEffects.tick          → 仅当 hasLegitimateSessionOwner() → beginSession
SeasonWorldEffects.awaitTerrain  → 仅当导出/Director 所有者 → beginSession
```

### 2.2 关闭与清理重试
```
forceDeactivate / activate-with-pending
  → DirectorModeCleanup.run(..., clearSeasonEffects)
       → SeasonWorldEffects.clear()
            clearPlaybackState (无所有权恢复)
            SeasonSnowManager.shutdown   } 独立；失败不跳过另一边
            WaterFreezeManager.clearAll  }
            overlay / perf
            ownership OK → endSession
            ownership FAIL + world live → keep session + throw → season pending retry
            ownership FAIL + no world → endSession (WORLD_UNAVAILABLE)
```

### 2.3 导出锁
```
start: holdForExport
finally restore:
  exporting=false          // 捕获结束语义
  restore targets/timeline/camera/playback/resync
  finally: releaseExportHold  // 覆盖恢复阶段 (DIR-045-04)
```

---

## 3. 确认缺陷 vs 未复现风险

| 项 | 类型 | 说明 |
|---|---|---|
| override 绕过 exportHold | **确认缺陷** | 代码路径可在导出中 `clearOverride` 翻转有效后端 |
| clear 失败仍 endSession | **确认风险** | 生产路径会丢弃失败后的会话锁；本轮改为保留直至所有权成功或世界失效 |
| 关闭后 tick 重建会话 | **确认可达** | `WorldRenderer.render` HEAD 始终调用 `tick()`；本轮加所有者门控 |
| 导出锁早于恢复 | **确认缺陷** | 原顺序在恢复前 `releaseExportHold` |
| 真机世界污染 / 无法重开 | **未复现** | 本轮为异常路径加固；需真机关闭/重开与 LEGACY 残留验收 |

---

## 4. 会话所有者与生命周期

| 所有者 | 条件 | 行为 |
|---|---|---|
| Director 模式 | `isDirectorModeActive()` | 可 beginSession；关闭走 clear + 重试 |
| 导出 | `isExporting` 或 `exportHold` | 可 begin/await；hold 覆盖捕获+恢复 |
| 无所有者 | 二者皆否 | `tick` 不激活；不 beginSession |

`sessionUsedLegacy` 在所有权成功清理或世界放弃后随 `endSession` 清除。

---

## 5. 清理失败及重试机制

- **不**新建平行生命周期管理器；复用 `DirectorModeCleanup` / `DirectorModeSession`。
- `clear()` 在 `PARTIAL_FAILURE` 时抛出 → `seasonOk=false` → `pendingSteps.season` 保留。
- 下次 `activateDirectorMode` / `forceDeactivate` 重试 season 步骤。
- 断线：`clearReturningOutcome`；世界不可用则放弃，不跨世界恢复。
- 输入恢复独立，季节失败不永久锁死鼠标（既有 input pending 分离）。

---

## 6. 导出锁释放时机

| 阶段 | exporting | exportHold |
|---|---|---|
| 捕获中 | true | true |
| 恢复开始 | false | **true** |
| 恢复结束（含失败） | false | false（finally） |
| 无法提交客户端恢复 | false | false |
| 无 client | false | false |

Director 会话锁（`sessionMode`）在 `releaseExportHold` 后仍由 Director 持有。

---

## 7. 新增测试与结果

- `SeasonLifecycleFinalAuditTest`：override 绕过、LEGACY 反向、雪失败仍清冰、冰失败重试、世界不可用、非所有权失败仍 endSession、无所有者 tick、exportHold 幂等、VIRTUAL 零写入、重复 clear。
- `SeasonBackendSessionTest`：补充 clearOverride 无翻转时允许。
- **计数**：2,618 / 0 failed / 3 skipped（相对 R4.6 的 2,606 约 +12）。

---

## 8. 修改文件及原因

| 文件 | 原因 |
|---|---|---|
| `SeasonBackend.java` | 统一 override 门控；有效模式比较 |
| `SeasonWorldEffects.java` | 所有者门控；clear 结果；故障注入缝 |
| `TimelineSeasonController.java` | `clearPlaybackState`；独立雪/冰 cleanup |
| `DirectorClientController.java` | clear 失败上抛；断线 abandon |
| `VideoExportManager.java` | exportHold 延至恢复 finally |
| `SeasonLifecycleFinalAuditTest.java` | DIR-045 真实状态/故障注入 |
| 本报告 | 交付 |

---

## 9. 尚未解决的兼容性限制

- Sodium 水体抑制：仍为 `SODIUM_UNVERIFIED_GAP`，无 Mixin。
- Iris + 光影 GPU：待真机专项。
- LEGACY：保留调试后端，不退役。

---

## 10. 最终 Commit SHA

- **实现与测试提交**：`6502b4f471a526420d81ec78fe8632e0d1ba703f`

---

**停止点**：季节系统专项开发停止。不进入 R4.7，不进入 Phase 2.6.5.3-B。等待独立审查。
