# Phase 2.8-C.2.4-Final — 演员资产最终封板

**Baseline**: `7e18458eeefb20fbfd3ed78c1e55c73f2d4fdd29`  
**Status**: Delivered — 等待代码审查与 Minecraft 真机综合验收（**不进入 Phase 2.8-D**）

---

## 1. 本轮范围

仅修复 C.2.4 审查遗漏 F01–F05；未扩大素材架构，未解冻路径动画 / IK / LookAt / 容器 / 摄像机 / 音频 / Sodium·Iris / FFmpeg / 工程事务核心 / WorldRestoreJournal / Timeline Schema / Archive Format v2。

---

## 2. 实际修改

| ID | 修复 | 主要入口 |
|---|---|---|
| F01 | 共享皮肤/纹理读取恢复异常分类；缺失→`Optional.empty()`；非法路径/符号链接/预算→`ProjectAssetAccessException`；Builder 映射为 fatal `ProjectAssetPackException`（SECURITY/BUDGET/IO），拒绝归档且不降级为缺失 | `ProjectAssetAccessException`、`ProjectAssetAuthority`、`ProjectAssetSnapshotBuilder` |
| F02 | 合并库 `addIfAbsent` / `clear` 全部 `requireCurrent()`；`addIfAbsent`/tombstone 恢复安装 Dirty 监听；IdentityHashMap 防重复；remove/replace/clear 拆卸旧监听 | `ProjectAssetViews`、`AnimationAsset.removeMetadataListener` 公开 |
| F03 | 缓存物化：`rejectSymlinkEscape` + 同长度内容比对；损坏则重写；仅在 `loadEffective` 物化路径（非每帧） | `CustomModelTexturePaths.loadEffective` |
| F04 | 导出冻结激活时皮肤/纹理查找**只读冻结包**（有则有、无则无），中途共享目录新增文件不再回填 | `ProjectAssetViews.findSkinBytes` / `findModelTextureBytes` |
| F05 | 保持 `suppressed[]`；加强空 ID、二进制类型、重复、与 assets 冲突校验 | `ProjectAssetSnapshotCodec` |

导出捕获对 AccessException 记为冻结缺失（不吞为成功读取）；保存路径仍拒绝安全/预算违规。

---

## 3. 专项测试 T01–T12

套件：`Phase28C24FinalSealTest`（+ 既有 `Phase28C24ActorAssetFinalAcceptanceTest` 回归）

| ID | 内容 | 等级 | 结果 |
|---|---|---|---|
| T01 | 共享皮肤路径安全违规拒绝归档 + Dirty 保留 | BEHAVIOR | 通过 |
| T02 | 共享模型纹理 symlink 逃逸拒绝归档 | BEHAVIOR | 通过（本机可建 symlink；失败环境会 `assumeTrue` → MANUAL_REQUIRED） |
| T03 | 共享二进制超限拒绝归档 | BEHAVIOR | 通过 |
| T04 | 保存失败原归档字节不变 + Dirty 保留 | BEHAVIOR | 通过 |
| T05 | 旧动画库 `addIfAbsent` 拒绝 | BEHAVIOR | 通过 |
| T06 | 旧骨架库 `addIfAbsent` / `clear` 拒绝 | BEHAVIOR | 通过 |
| T07 | 旧模型库 `addIfAbsent` / `clear` 拒绝 | BEHAVIOR | 通过 |
| T08 | `addIfAbsent` 后编辑正确 Dirty | BEHAVIOR | 通过 |
| T09 | 已替换/删除动画对象不再污染 Dirty | BEHAVIOR | 通过 |
| T10 | 同长度损坏纹理缓存重写 | BEHAVIOR | 通过 |
| T11 | 导出期间新增共享皮肤不改变冻结缺失 | BEHAVIOR | 通过 |
| T12 | suppressed 严格校验 + 保存重开 | BEHAVIOR | 通过 |

---

## 4. 完整构建

执行：`.\gradlew.bat test build --rerun-tasks`

| 指标 | 实测 |
|---|---|
| 结果 | **BUILD SUCCESSFUL** |
| 测试总数 | **3632**（相对 C.2.4 的 3619：**+13** = T01–T12 + 10/50/100 冒烟） |
| 通过 | 3629 |
| 失败 / 错误 | 0 / 0 |
| 跳过 | 3（仓库既有跳过，非本轮） |
| 构建耗时 | **3m 14s**（最后一次 `test build --rerun-tasks`） |

---

## 5. 性能数值

来源：全量跑内 `Phase28C24FinalSealTest.t24_perfCompare10_50_100` + C.2.4 T24（无 SLA）

| 演员数 | 素材条目（归档侧） | 归档大小 | 保存 | 加载 |
|---|---|---|---|---|
| 10 | 1（共享 walk） | 2566 B | 3 ms | 11 ms |
| 50 | 1 | 3707 B | 3 ms | 19 ms |
| 100 | 1 | 5139 B | 3 ms | 18 ms |
| 50（C.2.4 T24） | 1 | — | 5 ms | 13 ms |

说明：未测内存峰值；100 演员仅为冒烟，非压力基线。

---

## 6. 剩余限制（MANUAL_REQUIRED）

- Save As **完整 UI** 工作流（生产路径仍覆盖 `saveArchive` API）。
- 真机大规模（≥100 演员 + 多样二进制）内存峰值。
- 符号链接跨平台：无权限环境 T02 会跳过，需人工验证。
- 未进入 Phase 2.8-D。

---

## 7. 决策

**C.2.4-Final 封板交付完成。**  
等待审查与 Minecraft 真机综合验收后再正式冻结 C.2.4；本代理停止，不提前进入 2.8-D。
