# Phase 2.8-C.0 — Actor Asset Ownership & Persistence Architecture Audit

**基线提交**：`9959f3bff623ef2d476c33592e5f511f8e9726c5`（`feat(actor): 添加演员克隆功能`）  
**审计性质**：STRICT AUDIT ONLY — **生产代码修改数量 = 0**  
**范围**：ACT-A-01B / 08 / 12 / 13 / 17 + 演员克隆（9959f3bf）+ 放置旋转归零（d186863b）  
**禁止**：Archive Format v3 实现、Phase 2.8-C.1 提前实施、将缺陷行为固化为永久契约  

---

## 1. 审计基线

| 项 | 值 |
|---|---|
| 仓库 | https://github.com/Theopote/Director_Mod |
| HEAD | `9959f3bf` |
| 前序提交 | `d186863b` 放置初始旋转归零；`d5a2d1a0` B-R1 收尾 |
| Phase 2.8-B + B-R1 | 已阶段性冻结（真机 11/12；多轨道所有权长期观察） |
| 本轮产物 | `Phase28C0ActorAssetOwnershipAuditTest` + 本报告 |
| `src/main/**` 变更 | **0** |

---

## 2. 资产完整清单（C0-01）

| 资产 | 身份 | 所有者（现状） | 磁盘位置 | 格式 |
|---|---|---|---|---|
| Actor 实例 | `UUID actorId` | 世界共享 `ActorRegistry` | `saves/<world>/director/actor_registry.json` | JSON |
| 演员分组 | `UUID groupId` | 同上 | 同上 | JSON |
| 运动路径 | `UUID pathId` | 世界共享 `ActorPathLibrary` | `…/director/actor_paths.json` | JSON |
| 动画资产 | `String id`（如 `project:…`） | 世界共享 `AnimationAssetLibrary`（editor 单例） | `…/director/animation_assets.json` | JSON |
| 内置动画预设 | `String id` | 模组内置 `AnimationLibrary` | 无独立磁盘 | 代码注册 |
| 自定义骨架 | `String rigId` | 世界共享 `CustomRigLibrary` | `…/director/custom_rigs.json` | JSON |
| 自定义模型 | `String modelId` | 世界共享 `CustomModelLibrary` | `…/director/custom_models.json` | JSON |
| 演员皮肤 | `skinFileName` 相对路径 + Actor UUID 缓存键 | 世界 `director/` 下文件；纹理按 Actor UUID 缓存 | `…/director/<skinFileName>` 或 `ActorSkinStorage` | PNG |
| 自定义模型纹理 | 路径字符串 | 模型定义间接引用 | `CustomModelTexturePaths` 解析 | 图像文件 |
| BBModel 导入 | 导入后写入 CustomModel / 纹理 | 世界库 | 经 `BbModelAssetEditing` → 模型库 | 导入产物 |
| 内嵌骨骼动画子片段 | `EntityAnimationClip.id` + `spawnBoneAnimationId` | 时间线 Spawn 拥有子片段；资产 ID 引用世界动画库 | 时间线 JSON / 归档 timeline | DTO |
| 道具 | `PropDescriptor` + 槽位事件参数 | **无独立道具资产库**；描述符/物品引用嵌在动作事件 | 时间线 clips | 事件参数 |
| Export 冻结视图 | 类键 → 库副本 | 导出会话 `ExportResourceViews` | 内存快照 | Gson 深拷贝 |

**调用链要点（非仅类名）**：

- 注册表：`ActorRegistryManager.scheduleSave/saveImmediately` → `ActorRegistryPersistence`。
- 动画：编辑命令 → `AnimationAssetLibrary` revision++ → `AnimationAssetPersistence.saveToWorld`。
- 路径：`ActorPathEditing` → `ActorPathLibraryManager` → `ActorPathPersistence`。
- 骨架/模型：`CustomRigPersistence` / `CustomModelPersistence.saveToWorld`（编辑入口在 UI asset editing）。
- 皮肤：外观编辑写 `Actor.skinFileName` → 注册表落盘；渲染走 `ActorSkinTextureManager`（**按 Actor UUID 缓存**，路径解析相对 `director/`）。
- 导出：`ExportActorResources.capture(timeline)` 收集 timeline 引用的 animation / CUSTOM rig/model + 整份 ActorRegistry 拷贝；**不捕获** paths、props、skin 二进制、BBModel 原文件。

---

## 3. 资产所有权矩阵

| 资产 | 工程归档内？ | 世界库？ | 工程引用方式 | 删除保护 | Undo 行为 |
|---|---|---|---|---|---|
| Actor | 否（仅 UUID 引用） | 是 | `ActorTrack.actorRef` | 删除演员不删皮肤文件 | Undo 恢复注册条目 |
| AnimationAsset | 否 | 是 | clip `animationId` / `spawnBoneAnimationId` | `referenceCount` 可查 | 命令级 Undo |
| Path | 否 | 是 | route clip path id | `ActorPathReferences` | 命令级 Undo |
| Custom Rig/Model | 否 | 是 | Actor / AnimationAsset 上的 id | 部分 UI 引用检查 | 命令级 Undo |
| Skin 文件 | 否 | 是（文件） | Actor.skinFileName | 克隆 Undo **不删**共享文件 | N/A |
| Builtin Animation | N/A | 模组 | id 字符串 | N/A | N/A |
| Prop | 否独立库 | N/A | 事件参数 | N/A | 随 clip Undo |
| Timeline / Containers | **是**（Format v2） | 主文件另有 | 自身 | 归档事务 | 工程命令 |

**产品语义建议（未实施）**：共享库修改 ≠ 当前工程 Dirty；**仅当**当前归档依赖闭包内资产 revision 变化时，才应将归档标记 Dirty（方案 D）。

---

## 4. 文件存储与生命周期矩阵

| 资产 | 加载时机 | 保存时机 | Dirty / Revision | 世界切换 | 导出冻结 | 缺失处理 |
|---|---|---|---|---|---|---|
| ActorRegistry | 进世界 / `createNewRegistry` | `scheduleSave` / `saveImmediately` | 无库级 revision；经命令 bump `editRevision` | 重载世界文件 | Registry 深拷贝入 Export | 轨道悬空 UUID → 诊断/空采样（非拒绝加载） |
| AnimationAsset | `loadFromWorld` | `saveToWorld` | `library.revision` | `bindWorld` 可 clear | 仅引用闭包拷贝 | 缺失 id → 诊断；导出抛错 |
| Path | `reloadForCurrentWorld` | 编辑后写 JSON | 库内状态 | 重载 | **未冻结** | 缺失路径 → 运动回退 |
| Custom Rig/Model | `loadFromWorld` | `saveToWorld` | 编辑后写盘 | 重载 | 仅 CUSTOM 引用闭包 | 导出缺失抛错；预览降级 |
| Skin 纹理 | 首次渲染 | 文件已在磁盘 | 缓存按 actorId | clear/invalidate | **未嵌入导出包** | 负缓存 + 默认皮 |
| Timeline | 世界主文件 / 归档 | 模型 save / 归档 | `editRevision` + AutoSave | reset + 加载 | 采样用冻结库 | Schema 校验 |
| AnimationAsset.clear | `resetInMemoryToDefaults` | **不清磁盘** | 空库 clear **不 bump** revision | — | — | — |

---

## 5. 工程依赖关系图（C0-02）

```
.director (Format v2)
├── manifest.json          (worldIdentity, schema versions, snapshotNotice)
├── timeline_model.json    (tracks / clips / keyframes / ActorRef UUIDs / animation ids / path ids)
└── containers.dat         (optional)

世界共享（归档外）
saves/<world>/director/
├── actor_registry.json    ← Actor UUID, appearance, customRigId, customModelId, skinFileName
├── animation_assets.json
├── actor_paths.json
├── custom_rigs.json
├── custom_models.json
└── skins/*.png / 模型纹理 …

依赖链：
Project → ActorTrack → ActorRef(UUID) → Actor
  → customRigId / customModelId / skinFileName
  → AnimationAsset / Path / Prop(event)
  → Texture / External file
```

**Format v2 实际包含**：manifest + timeline + containers。  
**不包含**：actor_registry、animation_assets、paths、rigs、models、skins、props 库、BBModel 源。  

**间接依赖遗漏**：归档只存 Actor UUID 与动画/路径 **ID 字符串**；打开工程时若世界库已变，表现为「资产版本变化」而非归档内快照。  

**引用问题分类（不得一律当 null）**：

| 类别 | 现状 |
|---|---|
| 资产缺失 | 诊断字符串 / 空 Optional；归档仍可加载 |
| 资产版本变化 | **静默采用世界库当前版**（ACT-A-01B） |
| 类型不兼容 | `ActorRigCompatibility` 拒绝绑定；CUSTOM 误拦（ACT-A-12） |
| 资产损坏 | 注册表部分加载可禁写回 |
| 外部文件不可访问 | 皮肤负缓存；路径越界拒绝 |

**循环引用**：未发现硬循环；Actor ↔ Track 为单向 UUID 引用。  
**重复引用**：多轨道同 UUID 合法但运行时所有权单一（B-R1）；克隆为不同 UUID。

---

## 6. Dirty 与保存调用链（C0-04）

| 编辑入口 | Revision | Dirty | 磁盘 |
|---|---|---|---|
| `ActorProjectEditing.appearance` | `StateChangeCommand` → `editRevision` | TimelinePanel `model_changed` → AutoSave | `ActorRegistryManager.scheduleSave` |
| `ActorPropertyEditing.rename` 等 | 同上 | 同上 | 同上 |
| 动画资产编辑命令 | `AnimationAssetLibrary.revision++` | **不自动**等同归档 Dirty | `AnimationAssetPersistence.saveToWorld` |
| 路径编辑 | 库保存 | 不自动归档 Dirty | `actor_paths.json` |
| 仅创建演员、无轨道 | 注册表可脏 | `hasMeaningfulProjectContent` = **false**（ACT-A-17） | 注册表仍可写盘 |

**复核 B 阶段 Dirty**：真实外观编辑会 bump `editRevision`（C0-T05）；共享库修改与归档 Dirty 仍解耦——**建议明确产品语义后再扩大 Dirty 范围，禁止本轮直接全局扩大**。

---

## 7. A/B 工程隔离测试（C0-03）

| 场景 | 实测行为 | 等级 |
|---|---|---|
| 保存 A → 改世界演员 → 另存 B → 重读注册表 | A 无法恢复 Slim/原名；世界库保留突变 | INTEGRATION C0-T02 **ACT-A-01B** |
| 归档 ZIP 条目 | 仅 manifest/timeline/(containers)；无资产 JSON | INTEGRATION C0-T03/T17 |
| 删除库内被引用演员后加载归档 | 时间线可加载；ActorRef 悬空（诊断，非拒绝） | UNIT+既有诊断；完整 MANUAL 部分 **NOT_VERIFIED** |
| 新建 / Reload / 切世界 | 重载世界库；`resetToEmpty` 清时间线+动画 RAM，**保留**注册表等 | UNIT C0-T15 |

---

## 8. 内嵌动画复制审计（C0-05 / ACT-A-08）

**证据**：`TimelineClipCopies.assignCopyIds` 仅重分配 `clip.id`、keyframes、`spawnIntervals`，**不递归** `spawnBoneAnimation`。

| 检查项 | 结果 |
|---|---|
| 子片段 UUID | **重复**（C0-T07） |
| 资产 ID | 共享引用（当前设计可接受，需产品确认） |
| 可变对象 | 子 clip 身份共享 → 编辑互相污染风险 |
| 原删影响副本 | 高风险（同 UUID） |
| Undo/Redo 身份 | 与共享 UUID 纠缠 |
| `referenceCount` | spawnBone 计入（C0-T09） |
| `canExtend()` | 共享身份下行为不可靠 |

**最小修复方案（C.1，本轮不实施）**：`assignCopyIds` 递归处理 `spawnBoneAnimation`（及 keyframes）；可选：深拷贝内嵌资产或显式「共享引用」提示。区分六种复制语义（片段 / 演员 / 动画资产 / 共享引用 / 独立化 / 内嵌子片段）。

---

## 9. 骨架兼容矩阵（C0-06 / ACT-A-12）

| 类型族 | 默认 Rig | `accepts(type,rigId)` | 切 CUSTOM |
|---|---|---|---|
| PLAYER | articulated_player | humanoid + articulated_player | `accepts(CUSTOM,*)` **恒 false** |
| ZOMBIE/SKELETON | humanoid | humanoid | 同上 |
| VILLAGER | villager | villager | 同上 |
| COW/SHEEP | quadruped | quadruped | 同上 |
| CUSTOM | customRigId → RigDefinitions | **type-only false**；instance-aware 可 true | `canChangeType` 用 type-only → **误拦** |

| 检查项 | 现状 |
|---|---|
| 切类型保留属性 | Style 可能被 `changeType` 覆盖（ACT-A-09，F 阶段） |
| 切回 CUSTOM | 有动画资产时几乎不可（ACT-A-12） |
| customRigId 仍有效 | 实例上可保留；门控不认 |
| 骨架变化后动画映射 | builtin 部分 remap；asset 需 rigId 匹配 |
| 不兼容诊断 | `requireCompatible` / explanation |
| 删骨架后演员 | 悬空 rigId；导出失败 |
| 同 UUID 不同骨架版本缓存 | 运行时以当前 Actor 为准；归档无版本钉扎 |

---

## 10. 演员克隆审计（C0-07）

**入口**：`Actor.cloneWithNewIdentity` → `ActorProjectEditing.cloneActor` → UI `ActorProjectPropertyAdapter`；测试 `ActorCloneEditingTest` + C0-T11–T14。

| # | 要求 | 结果 | 等级 |
|---|---|---|---|
| 1 | 独立 UUID | PASS | UNIT |
| 2 | 名称不冲突 | `uniqueActorName` → `CloneSrc1` | UNIT |
| 3 | 外观完整复制 | model/bend/skin/style 字段 | UNIT |
| 4 | RigProfileStyle 不共享 | `assertNotSame` + 突变隔离 | UNIT |
| 5 | 骨架/模型/皮肤引用语义 | **共享 id/路径，不深拷文件** | UNIT |
| 6 | 不创建轨道 | PASS | UNIT |
| 7 | 可独立放置 | 调用链允许；真机放置 **MANUAL_REQUIRED** |
| 8 | Undo 不删共享资产 | 仅 `removeActor`；不删 skin 文件 | UNIT |
| 9 | Redo 同一身份 | `assertSame(clone, …)` | UNIT |
| 10 | 失败不返回假成功 | 错误 registry → 抛异常（命令前校验） | UNIT |
| 11 | 保存失败状态 | `saveImmediately` 失败路径依赖注册表；专项 **NOT_VERIFIED** |
| 12 | 选择不指向未注册 | Undo 后 registry 空；UI 选区边界 **部分 NOT_VERIFIED** |

**皮肤纹理**：`ActorSkinTextureManager` 以 **Actor UUID** 为缓存键，文件按 `skinFileName` 相对 `director/` 解析。新 UUID 克隆在字符串相同且文件存在时应能加载同一 PNG；**未做 GPU 真机纹理对比** → `MANUAL_REQUIRED`（不得仅凭字符串相同宣称显示正确）。

**d186863b 放置旋转**：`ActorPlacementController.placeActorAt` 提交 `Vector3f(0,0,0)`。预览朝向 vs 提交朝向一致性、Undo、创作习惯 → **仅记录，本轮不改交互**（`MANUAL_REQUIRED` / 长期观察）。

---

## 11. 工程重置资产行为（C0-08 / ACT-A-13 / A-17）

必须区分：

| | 含义 | `resetToEmpty` 现状 |
|---|---|---|
| A | 清空当前工程实例（时间线等） | **是** |
| B | 清空工程独立资产 | **无**工程独立资产目录 |
| C | 清空世界共享库 | **否**（除动画库 **内存** clear） |

- `resetInMemoryToDefaults()`：`AnimationAssetLibrary.getEditorInstance().clear()`（空库不 bump revision）；**不**清 ActorRegistry / paths / rigs / models；**不**删磁盘。
- `hasMeaningfulProjectContent`：看 tracks/markers/lights/duration…/containers；**忽略**仅演员/路径/动画资产（ACT-A-17，C0-T16）。

**禁止**：用清空全部共享库「修复」不一致；禁止删除共享资产文件。

---

## 12. 确认缺陷及严重等级

| ID | 严重 | 摘要 | 证据 |
|---|---|---|---|
| ACT-A-01B | P1 | Format v2 无演员资产完整性；A/B 不隔离 | C0-T02/T03/T17；`SNAPSHOT_DEPENDENCY_NOTICE` |
| ACT-A-08 | P2 | 复制 Spawn 未重分配 `spawnBoneAnimation` UUID | C0-T07；`TimelineClipCopies:10-14` |
| ACT-A-12 | P3 | `accepts(CUSTOM,*)` 恒 false → `canChangeType` 误拦 | C0-T10；`ActorRigCompatibility:32,128-135` |
| ACT-A-13 | P2 | reset 仅清动画 RAM，注册表等保留且不同步磁盘策略不清 | C0-T15；`TimelineModel:608` |
| ACT-A-17 | P2 | 仅演员资产不算 meaningful content | C0-T16；`ProjectCommandsImpl:376-399` |
| C0-CLONE-SKIN | P3 | 克隆纹理真机显示未验证 | 缓存键逻辑已审计；MANUAL |
| C0-EXPORT-GAP | P2 | Export 未冻结 paths/props/skins 二进制 | `ExportActorResources` |
| C0-DIRTY-SCOPE | P3 | 共享库修订与归档 Dirty 语义未产品化 | 调用链审计 |

---

## 13. 潜在风险

1. Save As / 跨世界移植：演员外观随世界库漂移。  
2. 历史工程恢复：无法钉扎动画/皮肤版本。  
3. 多轨道同 UUID vs 克隆：产品上应引导克隆做「同时出场的相同外观」。  
4. `CustomRig/ModelPersistence` 世界归属校验弱于 AnimationAsset（既有 A 审计）。  
5. 道具无资产库 → 归档/导出口径更难定义。  
6. 皮肤主线程 IO（ACT-A-19）仍属 G 阶段。

---

## 14. 四种架构方案比较（C0-09）

| 维度 | A 诊断增强 | B 归档嵌入依赖 | C 工程资产目录 | D 混合（共享+工程+依赖快照） |
|---|---|---|---|---|
| 创作便利 | 高 | 中 | 中高 | 高 |
| 工程独立 | 低 | 高 | 高 | 高 |
| Save As 语义 | 弱 | 强 | 强 | 强（可钉扎） |
| 历史恢复 | 弱 | 强 | 强 | 强 |
| 资产复用 | 强 | 弱（易膨胀） | 中 | 强 |
| 归档体积 | 小 | 大 | 中 | 中（闭包） |
| 存取性能 | 好 | 差（大 ZIP） | 好 | 中 |
| 旧工程兼容 | 最好 | 需迁移 | 需迁移 | 需 v2 读兼容 |
| 事务安全 | 现状 | ZIP 原子已有基础 | 目录事务难 | 需设计 |
| 崩溃恢复 | 现状 | 较好 | 需 journal | 需 journal |
| 跨世界移植 | 差 | 好 | 好 | 好 |
| 导出一致 | 弱 | 较好 | 较好 | 最好（与导出闭包对齐） |
| 开发复杂度 | 低 | 中 | 中高 | 高 |

---

## 15. 推荐资产架构

**推荐方案 D（混合资产体系）**，与 Blender/Unity/NLE 思路一致：

1. **内置资产**：模组提供（AnimationLibrary 等）。  
2. **世界/用户共享库**：可复用模型、皮肤、动画（现状世界 `director/`）。  
3. **工程资产目录**：当前工程独立编辑副本（新）。  
4. **演员实例快照**：名称/身份/外观配置进入工程。  
5. **工程依赖记录**：归档记录实际引用的资产 **id + 内容哈希/版本**。

**本轮不实施 Format v3**；仅当审查确认 D 后进入 C.1 设计冻结与实现。

---

## 16. 归档格式演进草案（若采用 Format v3 — 仅草案）

| 主题 | 草案 |
|---|---|
| v2 读兼容 | v3 读取器可读 v2；打开 v2 时提示「依赖未钉扎」；另存为 v3 |
| Manifest | `formatVersion=3`；`dependencies[]`：`{kind,id,hash,source:(shared\|project\|builtin)}`；`projectAssetsRoot` 相对路径 |
| 依赖闭包 | 自 timeline ActorRef/动画/路径/CUSTOM 模型纹理向下闭包；builtin 只记 id |
| 大小限制 | 沿用并扩展 entry 预算；单资产与总计上限可配置 |
| 完整性 | SHA-256；加载校验失败 → 分类诊断（缺失/损坏/版本漂移） |
| 原子提交 | 临时目录 → 校验 → 替换 ZIP；失败回滚 |
| 路径安全 | 禁止 `..` 越界；仅允许归档内或白名单共享根 |
| 共享冲突 | 哈希不同 → 导入为工程资产或询问覆盖 |
| 缺失诊断 | 拒绝静默 null；可「以占位继续」 |
| Save As / 切换 | Save As 可选择「钉扎拷贝」vs「仅引用共享」；切换工程加载依赖闭包 |

---

## 17. 容量与性能数据（C0-10）

> **模型层基准，非 Minecraft 客户端 FPS。**

| 场景 | 数据 | 性质 |
|---|---|---|
| 创建 100 个 Actor | ~6.3 ms（C0-T18 本机一次） | **实测（模型层）** |
| 普通玩家演员注册表条目 | 小 JSON 对象级 | 估算 |
| 100 动画资产 | 视关键帧密度；`animation_assets.json` 可达数百 KB–数 MB | 估算 |
| 大型骨骼动画 | 关键帧数组主导；归档外 | 估算 |
| 自定义模型+纹理 | 纹理为体积主因；归档 v2 不含 | 估算 |
| 大量共享引用 | 归档仅 ID 字符串 → 体积小、语义弱 | 实测倾向（T17） |
| 序列化 vs 文件大小 | JSON 文本 ≈ 序列化；ZIP 对 timeline 有压缩 | 估算 |
| 保存/加载耗时 | 依赖世界库大小；未做 100 资产端到端计时 | **NOT_VERIFIED** |
| 内存 | Export 深拷贝整库抬升峰值 | 估算 |
| 资源重复率 | 克隆共享 skin/rig id → 重复率低（引用） | 实测语义 |

---

## 18. 自动化测试映射

测试类：`src/test/java/com/director/actor/asset/Phase28C0ActorAssetOwnershipAuditTest.java`

| 编号 | 场景 | 等级 | 结果 |
|---|---|---|---|
| C0-T01 | 资产库保存与重载 | INTEGRATION | PASS |
| C0-T02 | A/B 资产状态隔离 | INTEGRATION | PASS（记录缺陷） |
| C0-T03 | 归档引用缺失/排除 | INTEGRATION | PASS |
| C0-T04 | 间接依赖链 | UNIT | PASS |
| C0-T05 | 真实演员编辑 Dirty | UNIT | PASS |
| C0-T06 | 动画库持久化 API | INTEGRATION | PASS（观察） |
| C0-T07 | 内嵌动画复制 UUID | UNIT | PASS（缺陷） |
| C0-T08 | 副本资产共享 | UNIT | PASS |
| C0-T09 | 引用计数 | UNIT | PASS |
| C0-T10 | CUSTOM 类型切换 | UNIT | PASS（缺陷） |
| C0-T11 | 克隆独立身份 | UNIT | PASS |
| C0-T12 | 克隆 Undo/Redo | UNIT | PASS |
| C0-T13 | 克隆失败路径 | UNIT | PASS |
| C0-T14 | 共享皮肤/模型引用 | UNIT | PASS |
| C0-T15 | 新建工程资产保留 | UNIT | PASS（缺陷） |
| C0-T16 | 仅演员资产判定 | UNIT | PASS（缺陷） |
| C0-T17 | 归档 ZIP 内容 | INTEGRATION | PASS（与 T03 合并） |
| C0-T18 | 容量观察 | UNIT MODEL-LAYER | PASS |

既有覆盖：`ActorCloneEditingTest`、`Phase28A/B*`、`ExportActorResourcesTest`、`ActorRigCompatibilityTest`。

---

## 19. 未验证场景

| 场景 | 等级 |
|---|---|
| 克隆后 GPU 皮肤显示与原演员像素一致 | MANUAL_REQUIRED |
| 放置预览朝向 vs 提交 0 旋转习惯性 | MANUAL_REQUIRED |
| 删除磁盘皮肤/模型后打开归档的完整 UI 诊断文案 | MANUAL_REQUIRED |
| 100 动画资产端到端保存/加载耗时与峰值内存 | NOT_VERIFIED |
| 多轨道同 UUID 静音所有权（B 真机未勾） | 长期观察 |
| 极端世界加载失败 | 长期观察 |
| Save 失败时 clone 命令的 UI 错误呈现 | NOT_VERIFIED |

---

## 20. Phase 2.8-C.1 及后续实施路线

**等待架构方案审查确认后再实施。禁止本轮开始 C.1 编码。**

建议顺序（确认 D 后）：

1. **C.1-Diag**：加载时分类诊断（缺失 / 版本漂移 / 损坏 / 越界），不改 v2 写入。  
2. **C.1-A08**：`assignCopyIds` 递归 `spawnBoneAnimation` + 复制语义文档。  
3. **C.1-A12**：`canChangeType` 改用 instance-aware `accepts(actor,rigId)` / CUSTOM 绑定检查。  
4. **C.1-A13/A17**：明确 reset 三层语义；`hasMeaningfulProjectContent` 纳入演员/路径/资产（产品确认后）。  
5. **C.1-Format**：Format v3 manifest + 依赖闭包 + v2 兼容读取（设计冻结后）。  
6. **C.1-Clone-Manual**：真机克隆皮肤与放置旋转验收清单。  
7. **C.2+**：工程资产目录、导出闭包与 paths/skins 对齐、Dirty 范围产品化。

---

## 冻结模块保护确认

- 渲染管线 / Sodium / Iris / 容器虚实 / 世界交接 / World Restore Journal / Chunk IO / BlockEntity NBT  
- 工程事务 COMMITTED / Timeline Schema v2 / **Archive Format v2（本轮不升级实现）**  
- 紧凑序列化 / 工程 Dirty 绑定 / 摄像机 / 音频 / 片段定位 / 动画·路径·IK·注视数学  
- Phase 2.8-B + B-R1 生命周期修复  

**`src/main/**` 生产代码修改：0**

---

## 构建与测试统计

命令：`.\gradlew.bat test build --rerun-tasks`

| 项 | 值 |
|---|---|
| C0 审计测试 | 13 methods / PASS（C0-T01—T18 映射） |
| 全量 JUnit | **3,191** / 失败 **0** / 错误 **0** / 跳过 **3** |
| 测试套件数 | 512 |
| 构建结果 | **BUILD SUCCESSFUL** |
| 耗时 | **3m 59s** |
| 产物 | `build/libs/director-1.0.0.jar`（21,790,107 B）、`director-1.0.0-sources.jar`（11,078,686 B） |
| `src/main/**` 变更 | **0** |

相对 B-R1 报告中的 3,176 用例，本轮净增约 15（含 C0 审计套件及其他基线波动）；失败仍为 0。

---

*审计完成。停止实施。等待架构方案审查与确认。禁止提前实施 Phase 2.8-C.1。*
