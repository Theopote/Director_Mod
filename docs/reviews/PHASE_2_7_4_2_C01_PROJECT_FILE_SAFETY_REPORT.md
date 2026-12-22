# Director Mod — Phase 2.7.4.2-C.0.1 交付报告
## 工程文件安全热修复与链式保存保护

---

## 1. 基线提交与范围确认

- **仓库**：`Theopote/Director_Mod`
- **基线提交**：`f20b6d18c4b9f02b4f5b680e2dbafc31ffb10a3e`（Phase 2.7.4.2-C.0 审计）
- **本阶段定位**：C.1 真实世界交接屏障之前的小范围工程文件安全热修复，**仅修复 `C-P01`、`C-P02`、`C-P03`**，未提前进入 C.1。
- **构建命令**：`.\gradlew.bat test build --rerun-tasks`
- **实测结果**：`BUILD SUCCESSFUL in 2m 18s`（495 个测试套件，共 3,051 项测试：**3,048 通过** / 0 失败 / 0 错误 / 3 跳过 FFmpeg 集成测试）

---

## 2. 三项缺陷修复结果

| 编号 | 级别 | 修复内容 | 状态 |
|---|---|---|---|
| **C-P02** | **P0** | 链式另存为严格传递即将打开的目标工程受保护路径（`ChainedSaveOperation.protectedTargetPath`），写入前通过 `conflictsWithProtectedTarget(...)` 校验全部路径/扩展名/大小写/硬链接/符号链接别名；命中冲突立即拒绝写入、不修改原文件、不清脏态、不执行 continuation | **已修复 + 完整生产调用链回归验证** |
| **C-P01** | **P1** | `handleSaveProjectAsSelection(...)` 严格区分 Archive 失败、Timeline 失败、Container 失败、全部成功与保存后会话失效五类结果；部分域失败时保留已导出的 `.director` 文件、保留失败域状态与 `dirty`、明确提示失败域并中止破坏性 continuation | **已修复 + 三域失败矩阵回归验证** |
| **C-P03** | **P1** | 引入 `ChainedSaveOperation`（携带 `operationId`、`kind`、`DialogSessionSnapshot`、`protectedTargetPath`、打开弹窗时固定的原始 `action` 与 `AtomicBoolean executed`），在弹窗打开、确认点击、写盘前、continuation 执行前四重校验，保证最多执行一次且新弹窗自动使旧回调失效 | **已修复 + 全路径回归验证** |

---

## 3. 修改文件与具体方法

| 文件 | 修改方法 / 新增内容 |
|---|---|
| `src/main/java/com/director/ui/commands/impl/ProjectCommandsImpl.java` | 新增 `ChainedOperationKind`、`ChainedSaveOperation`、`normalizeArchiveTargetPath`、`conflictsWithProtectedTarget`、`resolveCanonicalWithExistingParent`；加固 `newProject()`、`handleOpenProjectSelection()`、`saveProjectAsWithContinuation(...)`、`handleSaveProjectAsSelection(...)` |
| `src/main/java/com/director/ui/dialogs/DialogManager.java` | 新增 `captureNewAnimationConfirmCallback()`（供 `newProject()` 在打开确认弹窗时固定原始重置回调，防止后续被其他回调替换） |

---

## 4. 受保护路径传递调用链（C-P02）

1. 用户在未归档工作区点击「打开项目」并选择目标 `source`（如 `B.director`）→ 进入 `handleOpenProjectSelection(selectedPath, null, capturedSession)`；
2. 检测到 `needsSaveAsArchive == true` → 分配单调 `opId` 并构造 `ChainedSaveOperation(opId, OPEN_PROJECT, capturedSession, source, () -> executeProjectSwitch(source, capturedSession))`；
3. 用户点击确认弹窗中的「另存为并继续」→ 校验 `chainedOpenOp.isStillActiveAndValid(...)` → 调用 `saveProjectAsWithContinuation(chainedOpenOp)`；
4. 文件选择返回 → `handleSaveProjectAsSelection(selectedPath, error, capturedSession, chainedOp)` 在调用 `DirectorProjectArchive.saveArchive(...)` **之前**执行 `conflictsWithProtectedTarget(target, chainedOp.protectedTargetPath)`；
5. 若命中冲突：立即返回 `false`，不写盘、不截断 `B.director`、不清 `dirty`、不改 `activeProjectArchive`、不消耗 `chainedOp.executed`（允许用户换路径重试或取消）。
6. 独立「另存为」（`saveProjectAs()`）的 `chainedOp == null`，`protectedTargetPath == null`，完整保留合法覆盖已有工程的能力。

---

## 5. 文件别名处理策略（`conflictsWithProtectedTarget`）

1. **自动补扩展名 + 绝对化规范化**：`normalizeArchiveTargetPath` 与 `DirectorProjectArchive.ensureExtension` 完全一致（缺少 `.director` 后缀时自动补齐后再比较，解决 `C01-T02` 与 `C01-T03`）。
2. **文件系统真实身份判断**：当双方文件已存在时优先调用 `Files.isSameFile(candidate, protectedTarget)`，覆盖硬链接、符号链接、目录联接点与短文件名别名（解决 `C01-T04`）。
3. **真实父目录 + 规范路径比较**：对尚未创建的新候选文件通过 `parent.toRealPath().resolve(fileName)` 解析符号链接父目录别名。
4. **Windows 大小写不敏感比较**：在 Windows 上对规范路径与真实父目录路径均做大小写不敏感比对（解决 `C01-T05`）。
5. **Fail-Closed 策略**：任意路径解析或 `Files.isSameFile` I/O 异常均返回 `true`（安全拒绝本次链式保存，绝不冒险覆盖目标工程）。

---

## 6. 各持久化域失败处理矩阵（C-P01）

| 情形 | Archive | Timeline | Container | 行为 |
|---|---|---|---|---|
| **A** | 失败 | 未执行 | 未执行 | 提示失败，不绑定 `activeProjectArchive`，不清 `dirty`，不执行 continuation，返回 `false` |
| **B** | 成功 | **失败** | 按需 | 保留已导出的 `.director` 文件并更新绑定，**不清 `dirty`**，提示时间线同步失败，**中止 continuation**，返回 `false` |
| **C** | 成功 | 成功 | **失败** | 保留已导出的 `.director` 文件并更新绑定，**保留容器失败状态与 `isPendingAutoSave()`**，**不清 `dirty`**，提示容器同步失败，**中止 continuation**，返回 `false` |
| **D** | 成功 | 成功 | 成功 | 清除 `dirty`，再次校验 `chainedOp` 会话有效性后一次性执行 continuation，返回 `true` |
| **E** | 成功 | 成功 | 成功，但执行前会话失效 | 保留已合法生成的 `.director` 文件，提示工作区状态已变化，**安全中止 continuation**，返回 `false` |

---

## 7. Continuation 所有权与一次性执行证明（C-P03）

- **上下文绑定**：`ChainedSaveOperation` 绑定 `operationId`、`kind`、`DialogSessionSnapshot`（`worldIdentity`、`dimensionKey`、`sessionToken`、`projectRevision`、`commandSessionId`、`screenWasDirector`）、`protectedTargetPath` 以及打开弹窗时捕获的原始 `action`（`newProject()` 通过 `dialogManager.captureNewAnimationConfirmCallback()` 固定原始回调，不再读取 `DialogManager` 后续可能被替换的回调）。
- **四重校验**：弹窗打开捕获 → 确认按钮校验 → 实际写盘前校验 → 写盘成功后、执行 continuation 前再次校验。
- **排他替换与一次性执行**：任何新确认框都会推进 `activeChainedOpId`，自动使旧 `ChainedSaveOperation` 失效；执行前通过 `chainedOp.executed.compareAndSet(false, true)` 原子占领，保证同一 continuation 最多执行一次。
- **不误拒合法绑定**：`DirectorProjectArchive.saveArchive` 与 `bindActiveProjectArchive` 不改变 `timelineModel.getProjectRevision()`，因此合法链式另存为后 continuation 可正常通过校验并继续执行。

---

## 8. 新增测试逐项结果（`Phase2742C01ProjectFileSafetyTest`）

| ID | 验证目标 | 结果 |
|---|---|---|
| **C01-T01** | 完整生产调用链打开 B，A 另存为 B 拒绝覆盖，B 原始字节 100% 不变 | PASS |
| **C01-T02** | 自动补齐 `.director` 扩展名后与 B 冲突，拒绝覆盖且 B 字节不变 | PASS |
| **C01-T03** | `projects/sub/../TargetB.director` 规范化路径别名冲突，拒绝覆盖且 B 字节不变 | PASS |
| **C01-T04** | 硬链接/符号链接别名指向 B 拒绝覆盖（当前 Windows 平台实测创建成功并 PASS） | PASS |
| **C01-T05** | Windows 大小写别名 `casetargetb.DIRECTOR` 冲突拒绝覆盖（Windows 平台实测 PASS） | PASS |
| **C01-T06** | 完整生产调用链：另存为 C 成功（重读验证 C 为 A 内容）后自动继续打开 B | PASS |
| **C01-T07** | 普通独立另存为保留合法覆盖功能 | PASS |
| **C01-T08** | Archive 保存失败，continuation 不执行 | PASS |
| **C01-T09** | Archive 成功、Timeline 保存失败，continuation 不执行且已导出 `.director` 可正常读取 | PASS |
| **C01-T10 / T11** | Archive 成功、Container 保存失败，continuation 不执行，失败状态与 `isPendingAutoSave()` 保留且 `.director` 可读 | PASS |
| **C01-T12** | 用户取消另存为，continuation 不执行 | PASS |
| **C01-T13** | 世界切换后旧回调失效 | PASS |
| **C01-T14** | 同世界不同工程切换后旧回调失效 | PASS |
| **C01-T15** | 新确认框替换旧确认框后旧回调失效；替换 `DialogManager` 回调无法劫持原 `newProject` 重置 | PASS |
| **C01-T16** | 同一回调重复触发，最多执行一次 | PASS |
| **C01-T17** | 保存成功后、continuation 执行前会话失效，已保存 `.director` 保留，continuation 安全中止 | PASS |
| **C01-T18** | C-P02 路径冲突拒绝后重试新路径 `SaveAsC.director` 成功并完成链式打开 | PASS |

---

## 9. C.0 原有审计测试修正情况

- `ProjectCommandsC0WorkflowAuditTest`：
  - `cP01_*` 与 `cP02_*` 已保留原缺陷编号与描述，升级为修复后的安全行为回归断言（且 `cP02_*` 升级为驱动完整 `handleOpenProjectSelection -> confirmOpenProjectSaveForTests -> handleSaveProjectAsSelection` 生产调用链并比对 B 原始字节）。
- `Phase2742C0WorldHandoffAuditTest`：
  - 已按 C.0 验收意见修正测试分类注释，明确区分：
    - `C0-T01/T03`：生产任务提交结构验证（不等于真实世界写入冲突复现）；
    - `C0-T11`：任务状态清理验证（不等于半恢复真实方块永久残留复现）；
    - `C0-T15`：事务模型回滚验证（不等于真实世界方块回滚验证）。

---

## 10. 冻结模块保护证明

本轮仅修改 `ProjectCommandsImpl.java` 与 `DialogManager.java`（+5 行），**零修改**以下冻结范围：
- `ContainerVisibilityService` 真实世界恢复算法与容器建拆动画；
- B.3 渲染管线、Sodium / Iris 兼容；
- 音频生成与播放、视频导出核心；
- Timeline Schema v2、Archive Format v2、紧凑序列化、自动保存世界隔离、`COMMITTED` 不可逆边界与双域事务恢复机制。

---

## 11. 剩余风险、C.1 设计约束记录与真机验收要求

- **留待后续阶段**：
  - **C.1（已记录设计约束，本轮未实现）**：在新工程模型替换前建立 `HANDOFF_RESERVED` 门禁 → 服务端确认 `QUIESCE A` 并隔离旧恢复批次全部必要数据（含 `pendingTasks` / `timelineWork` / `preparations` / `submittedTargets` 与在途回调，不仅是 `snapshots`）→ 保护所有真实世界写入模块 → `COMMIT B` → `HANDOFF_DRAINING` → `ACTIVE B`；`WORLD_RESTORE_DEGRADED` 不自动解除写入保护；退出世界评估恢复数据持久化；保留 `COMMITTED` 不可逆边界。
  - **C.3**：独立 `archiveDirty` / `Archive Revision`（`C-P04`）、跨维度绑定策略（`C-P05`）与文案国际化收口。
- **C.0.1 真机验收要求**：
  1. 未归档工程 A 点击打开 `B.director` → 选「另存为并继续」→ 故意选 `B.director`（或 `b` 不带后缀），确认弹窗提示拒绝覆盖且 `B.director` 完整无损；
  2. 随后改选 `C.director`，确认 A 保存到 `C.director` 并自动打开 `B.director`。
