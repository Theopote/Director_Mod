# Phase 2.8-C.2.3-R1 — 工程素材快照正确性与编辑隔离收尾

**Baseline**: `b4dd2d3c`  
**Status**: Delivered — 等待审查（不进入 C.2.4 / Phase D）

---

## 1. 修复前后素材权威来源

| 场景 | 修复前 | 修复后 |
|---|---|---|
| 依赖收集 / 快照构建 | `getEditorInstance()` 优先（共享） | `ProjectAssetAuthority`：工程叠加 → 共享编辑器 |
| 预览 / 采样 / 导出查找 | Export → Project → Shared | 不变 |
| 工程保存 | 会误跟 Export 冻结或共享新版 | **明确绕过 Export**；工程生效版优先 |
| 皮肤 / 模型贴图打包 | 几乎只读世界目录 | 工程快照字节 → 安全校验后的共享文件 → 缺失诊断 |

---

## 2. 实际生产调用链（本轮核对）

| 入口 | 行为 |
|---|---|
| `DirectorProjectArchive.save` → `ProjectAssetSnapshotBuilder` | 经 `ProjectAssetAuthority` 捕获生效素材 |
| `*Library.getInstance()` | Export > Project-merge > Shared（播放/UI） |
| `*Library.getEditorInstance()` | 仅共享；世界磁盘持久化 |
| `ActorAnimationAssetEditing.requireAsset` / `AuthoringService.write` | 工程叠加激活时 CoW 到 overlay |
| `CustomModelAssetEditing.applyModelChecked` | 有叠加时不 `saveToWorld`；无叠加时写共享编辑器 |
| `CustomModelTexturePaths.loadEffective` | 工程贴图像素物化到 `.project_texture_cache/<hash>/` |
| `ExportActorResources.capture` | 额外冻结 `ProjectAssetBinaryBundle`（皮肤/贴图字节） |
| 删除（merge `remove`） | 叠加删除 + tombstone，共享同 ID 不静默再现 |

---

## 3. 问题修复对照

| ID | 结论 |
|---|---|
| C23-F01 | 已修：保存/收集统一工程优先，且不吃 Export 冻结 |
| C23-F02 | 已修：皮肤/贴图可脱离世界文件再归档；同名不同内容取工程版 |
| C23-F03 | 已补：CoW、Dirty、删除 tombstone、新建工程清空叠加；显式共享编辑仍走 editor |
| C23-F04 | 已补：统一 `disableHtmlEscaping` Gson；kind/payload/id 校验；有界读；预算/安全不可降级为普通缺失 |

---

## 4. 测试证据

专项：`Phase28C23R1AssetSnapshotClosureTest`（T01–T24）+ 原 `Phase28C23ActorAssetSnapshotTest` 回归。

全量构建（本轮执行）：见下方「完整构建」一节（以实际 Gradle 输出为准）。

---

## 5. 已验证 / 未验证

**已验证（自动化）**

- 工程 V1 / 共享 V2 同 ID 再保存仍为 V1（动画/骨架/模型）
- 皮肤脱离世界文件再保存、Save As、共享同名碰撞
- CoW 不污染共享；删除后共享不重现；Dirty 标记
- Unicode / `&<>` 名称哈希往返
- 非法 kind/payload、id 不一致、损坏 PNG 拒绝
- 加载失败恢复原 `ProjectAssetViews`；新建工程保留共享库
- 保存权威忽略 Export 冻结；新建工程解绑 Runtime 注册表

**未验证 / MANUAL_REQUIRED**

- Minecraft 真机：预览 vs 导出帧级一致性
- 符号链接逃逸（CI 可能无 symlink 权限）
- 超大 PNG 真机内存峰值
- Undo/Redo 全路径与 Make Unique 的长时间交互（单元覆盖入口，真机确认手感）

---

## 6. 真机验收清单

1. 工程 A 用 Walk V1 保存 → 共享改为 V2 → 打开 A → Ctrl+S / Save As → 重开仍为 V1  
2. 同 ID 骨架/模型同上  
3. 拷贝 `.director` 到无皮肤文件的世界 → 打开 → 再保存 → 皮肤仍在  
4. 工程内改动画名称 → 共享库文件/对象不变；工程 Dirty  
5. 删除工程内同 ID 动画 → UI 不再显示共享同名项；共享磁盘仍在  
6. 导出中改共享皮肤 → 导出帧不受影响  
7. 路径距离时钟 / 演员预览在工程切换后仍正常  

---

## 7. 完整构建

执行：`.\gradlew.bat test build --rerun-tasks`

| 指标 | 实测 |
|---|---|
| 结果 | **BUILD SUCCESSFUL** |
| 测试总数 | 3601 |
| 通过 | 3598 |
| 失败 / 错误 | 0 / 0 |
| 跳过 | 3 |
| 新增测试 | +18（相对 C.2.3 交付 3583） |
| 构建耗时 | 2m 19s（测试段约 1m28s） |
