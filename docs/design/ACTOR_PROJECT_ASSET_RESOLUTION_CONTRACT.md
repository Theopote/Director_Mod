# Actor Project Asset Resolution Contract

**Phase**: 2.8-C.2.3  
**Baseline**: `5c1576b2`  
**Archive Format**: v2（不升版号）  
**Timeline Schema**: v2（不变）

---

## 1. 原则

| 层 | 角色 |
|---|---|
| 共享创作素材库 | 跨工程复用的创作资源；新建工程不清空 |
| 工程素材快照 | 作品依赖闭包的一部分；打开工程优先使用 |
| 两者 | **不得相互覆盖** |

解析优先级：

1. 当前工程有效素材快照（`ProjectAssetViews`）
2. 共享素材库合法引用（`*Library.getEditorInstance()`）
3. 明确诊断 + 安全降级（缺失 ≠ 损坏）

导出会话（`ExportResourceViews`）仍高于工程视图，保证导出期间素材冻结。

---

## 2. 实际素材依赖矩阵（生产调用链）

| 来源 | 引用字段 / 路径 | 素材类型 |
|---|---|---|
| `Actor`（注册表全部演员，含未上时间线） | `customRigId` | CUSTOM_RIG |
| | `customModelId` | CUSTOM_MODEL → 传递 `rigId` + 模型贴图 |
| | `skinFileName` | SKIN（相对 `director/`） |
| `EntityAnimationClip` / DTO | `animationId` | ANIMATION_ASSET（若非内置） |
| `EntitySpawnClip` / DTO | `spawnBoneAnimationId` | ANIMATION_ASSET |
| `ActorPresetBinding` | `animationId` | ANIMATION_ASSET / 内置跳过打包 |
| `AnimationAsset` | `rigId` | CUSTOM_RIG（非内置骨架） |
| `CustomModelDefinition` | `rigId` + cuboid `textureId` | CUSTOM_RIG + MODEL_TEXTURE |
| 内嵌骨骼关键帧 / 程序化内置动作 / 原版模型 | — | **不打包** |

去重键：`ProjectAssetKind + id`（不同类型同 ID 不冲突）。  
循环依赖：收集时维护访问栈，检测到环即诊断失败。

---

## 3. 工程编辑 vs 共享编辑

| 操作 | 目标 |
|---|---|
| 预览 / 采样 / 导出捕获 | `getInstance()` → Export > Project > Shared |
| 共享库磁盘持久化 | `getEditorInstance()`（永不写工程快照回共享库） |
| Make Unique | 在当前解析库中新建独立 ID；只改副本 |
| 同工程多片段同 ID | 保持共享编辑语义（改一处多处可见） |
| 打开工程 | 安装内存快照视图；**不**写回共享库文件 |
| 新建工程 | 清空工程快照视图；保留共享库 |

---

## 4. 归档条目（Format v2 扩展，不升版本号）

| 条目 | 含义 |
|---|---|
| `actor_assets.json` | 素材清单 + 完整性元数据（可显式空） |
| `actor_files/<kind>/<safeId>/...` | 二进制（皮肤 / 模型贴图等） |

快照态：

| 状态 | 含义 |
|---|---|
| ABSENT | 旧归档无条目 → 兼容，不安装工程视图 |
| PRESENT（含空） | 显式快照；空 = 故意无依赖 |
| 损坏 / 校验失败 | **提交前拒绝** |

**不新增**世界磁盘事务域（无第五域）；快照仅存在于 `.director` 与进程内 `ProjectAssetViews`。

---

## 5. 文件安全策略

- 拒绝：绝对路径、盘符、UNC、`..` 穿越、符号链接逃逸、重复/规范化冲突条目
- 允许：合法相对路径（如 `skins/<uuid>.png`）
- 真实 `toRealPath` 边界校验（不只靠字符串 `contains("..")`）
- 完整性：type、id、archivePath、byteLength、SHA-256
- PNG：签名 + 尺寸上限；条目/累计体积独立限额（见 `ProjectAssetLimits`）
- 解压不得写入共享素材目录

---

## 6. 资源生命周期

- 工程切换 / 新建：替换或清空 `ProjectAssetViews`；清理失效纹理/模型缓存键（含工程内容指纹）
- 禁止全局永久缓存；禁止每帧磁盘读 / 全库遍历
- 同 ID 不同工程内容：缓存键含内容哈希，不得串用 GPU 纹理

---

## 7. 事务交接

- 准备阶段：解析并校验快照；失败则零副作用
- 提交：原子安装工程素材视图；与演员/时间线/路径一致；不写共享库；不产生 Undo / 虚假 Dirty
- 提交前失败：恢复原 `ProjectAssetViews`
- COMMITTED 后清理失败：不回滚
- 回滚演员注册表：仍遵循 PRE-01（先恢复锁，再 `rearmDeferredSaveFromLive`）

---

## 8. 非目标

素材版本管理系统、云端库、整库自动打包、大型管理 UI、自动删除未使用素材、Archive Format v3。
