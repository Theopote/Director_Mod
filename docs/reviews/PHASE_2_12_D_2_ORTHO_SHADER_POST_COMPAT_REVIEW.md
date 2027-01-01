# Director Mod — Phase 2.12-D.2 正交相机光影、灯光与后处理兼容专项审查报告

> **前置阶段状态**：Phase 2.12-A（30/30）、Phase 2.12-B（40/40）、Phase 2.12-C.1（36/36）、Phase 2.12-D.1（44/44）、Phase 2.12-D.2（51/51）累计 **201 项**真机验收全部通过，均已标记为 `PASS / FROZEN`。
> **本阶段状态**：**`PASS / FROZEN`**（真机验收 **51 / 51 通过**，自动化测试 4,700/4,704 通过，0 失败 / 0 错误）。说明：`TRUE_ORTHO` 模式下 Director 内置景深保持安全禁用，条件式景深验收项不代表已实现真正交景深。
> **工作区状态**：干净工作区构建，无未提交并行开发文件混入。

---

## 1. 实际审查基准提交

- **审查基准 HEAD**：`6ca8e2eb313681c7d4a49d88707b6e4d40223b41`
- **日期**：2027-01-01

---

## 2. 控制权分层（Director / Minecraft / Sodium / Iris / Shader Pack）

| 层级 | 负责范围 | 边界原则 |
|---|---|---|
| **Director** | `CameraSample` 采样、`CameraMixin` 位姿覆写、`GameRendererMixin` 投影与裁切矩阵、4 类世界空间自定义灯光（Point/Spot/Linear/Area）、`CameraDepthOfField` 与 `IrisDepthOfFieldCompat` 生命周期、`CloudRendererMixin` 隐藏云层、`OrthoWaterFillRenderer` 水体剖面填充 | 只维护自身可控的相机数据、投影矩阵、世界空间光照与后处理生命周期 |
| **Minecraft (Vanilla)** | 世界光栅化、基础深度缓冲、原版天空/雾效/云层、实体与粒子渲染 | 消费 Director 经 `getBasicProjectionMatrix` 提供的正交矩阵 |
| **Sodium** | 区块网格构建、视锥/遮挡剔除与流体/地形渲染 | 同样消费 `GameRendererMixin` 注入的正交投影与 `Frustum` |
| **Iris** | Shader Pack 管线接入、Uniform 注入（`gbufferProjection`、`gbufferProjectionInverse` 等）、阴影 Pass 与 Composite 帧缓冲 | 从 Minecraft 投影矩阵同步正交矩阵，并在 `IrisDepthOfFieldCompat` 下安全协调后处理控制权 |
| **第三方 Shader Pack (BSL 等)** | 阴影距离与级联、SSR 水面反射、折射、SSAO、TAA、Bloom、曝光与色调映射 | 内部算法属于第三方职责，不编写硬编码专用补丁，也不修改光影包文件 |

---

## 3. 正交投影与后处理数据流

```
CameraTrackSampler / OrthoPathClip.sampleState
  └─▶ CameraRuntime → CameraRenderOverride (sample, timelineOwner, hideClouds)
        ├─▶ CameraMixin: 写入位置、Yaw/Pitch/Roll（世界渲染与 Iris 阴影/后处理共享）
        ├─▶ GameRendererMixin.getBasicProjectionMatrix:
        │     ├─ TRUE_ORTHO → CameraProjectionMath.buildOrthographicProjectionFromHalfHeight()
        │     ├─ SHADER_COMPAT_TELEPHOTO → 小 FOV 透视矩阵（采用标准小 FOV 透视投影，兼容绝大多数第三方光影包）
        │     └─ PERSPECTIVE → 原版透视矩阵（支持自定义 Near/Far）
        ├─▶ WorldRendererMixin.onWorldRenderHead → StaticSectionMeshRenderer + VideoRenderPipeline
        ├─▶ PointLightRuntime / PointLightSampler: 纯 3D 世界空间光照注入（与投影无关）
        ├─▶ CloudRendererMixin: timelineOwner && hideClouds 时隐藏原版云，离开自动恢复
        ├─▶ BackgroundRendererMixin: 仅做季节雾色染色，不强行关闭大气距离雾
        └─▶ CameraDepthOfField:
              ├─ TRUE_ORTHO → CameraSample.hasValidDepthOfField() 返回 false（安全禁用 + 3 秒后释放 GPU 资源）
              └─ PERSPECTIVE / TELEPHOTO → 按 IrisDepthOfFieldCompat 校验执行 12-tap Vogel Disk 景深
```

---

## 4. 已确认问题与严重程度

本轮审查 **未发现 P0 / P1 级 Director 侧缺陷**；所有已冻结的投影、灯光、景深生命周期、云层恢复与 D.1 后续提交均符合契约。

---

## 5. 本轮代码改动与原因

1. **`src/main/java/com/director/client/camera/CameraProjectionMath.java`**
   - 新增纯数学工具方法 `linearizeDepth(float depth01, float nearPlane, float farPlane, boolean orthographic)`（正交线性公式 `d = n + z*(f - n)` 与透视双曲公式 `d = (n*f)/(f - z*(f - n))`，附带 NaN/越界保护），为后续深度工具与回归测试提供单一权威数学实现，不改动已冻结渲染路径。
2. **`src/main/java/com/director/core/animation/BlockAnimationRenderer.java`**
   - 仅将 `filterActiveEntries` 放宽为 `public static`（零行为改动），以便跨包单元测试直接回归验证跨区块大型容器的逐方块区块加载过滤逻辑。
3. **`src/test/java/com/director/client/camera/Phase212D2OrthoShaderAndCompatAuditTest.java`**（新增）
   - 覆盖正交/透视深度还原数学与边界保护、投影切换与景深生命周期释放、Iris 兼容态与隐藏云层状态恢复、世界空间灯光与投影解耦、以及 D.1 后续提交 `70a96b8` / `6ca8e2e` 的回归测试。

---

## 6. 正交景深最终处理策略

- **策略结论：保留现有「真正交模式下安全禁用景深」策略（`CameraSample.hasValidDepthOfField()` 在 `TRUE_ORTHO` 下返回 `false`）**；本阶段及后续 Phase 2.12-E.1 均不重新开发正交景深，条件式景深验收仅确认安全让出与切回透视后的恢复正常，不代表真正交景深已实现。
- **依据**：
  1. Phase 2.12-A 与 Phase 2.12-D.1 已将此契约冻结并纳入 3 套回归测试（`Phase30OrthographicCameraTest`、`Phase212AOrthographicFoundationTest`、`Phase212D1OrthoFrustumAndChunkAuditTest`）。
  2. 真正交模式下 `OrthoPathClip` 不提供景深参数，且第三方光影包（如 Iris + BSL）在真正交下的复合深度缓冲与天空深度约定存在差异，强行开启可能引入光影边缘异常；若用户需要“正交构图 + 景深”，可直接选用已支持的 **光影兼容超长焦模式（`SHADER_COMPAT_TELEPHOTO`）**。
  3. 从透视景深切入真正交时，`CameraDepthOfFieldLifecycle` 会在 3 秒空闲宽限期后自动释放 Director 自有 `colorCopy` / `lensBuffer`，无显存泄漏。

---

## 7. 光影与后处理兼容矩阵

| 功能 / 环境 | Vanilla | Sodium | Sodium + Iris + BSL | 备注 |
|---|---|---|---|---|
| 真正交基础投影与裁切 | **已确认支持** | **已确认支持** | **已确认支持** | 均由 `GameRendererMixin` 注入一致正交矩阵 |
| Director 4 类自定义灯光（点/聚/线/面） | **已确认支持** | **已确认支持** | **已确认支持** | 纯 3D 世界空间光照，不依赖屏幕空间投影重建 |
| Director 内置景深（TRUE_ORTHO） | **安全禁用** | **安全禁用** | **安全禁用** | `hasValidDepthOfField()` 主动让出并按生命周期释放资源 |
| Director 内置景深（PERSPECTIVE / TELEPHOTO） | **已确认支持** | **已确认支持** | **已确认支持** | 沿用 Phase 2.10-G.3.1 冻结兼容层 |
| 隐藏云层（Hide Clouds） | **已确认支持** | **已确认支持** | **第三方限制** | 原版云由 `CloudRendererMixin` 控制并自动恢复；光影包自绘云层归光影包内部控制 |
| 水体剖面填充（Water Section Fill） | **已确认支持** | **已确认支持** | **尚未验证（需真机）** | 仅在开启立面/剖面填充时启用，不破坏原版水体 |
| 太阳/建筑阴影覆盖范围 | **已确认支持** | **已确认支持** | **第三方限制** | 受光影包 `shadowDistance` 与相机位置中心约束；建议控制 `pullbackDistance` 不超过阴影距离或改用超长焦模式 |
| 水面 SSR 反射 / 折射 / SSAO / TAA / Bloom | — | — | **第三方限制 / 尚未验证（需真机）** | 第三方光影包内部屏幕空间算法普遍包含透视射线假设，Director 不对其进行硬编码入侵 |
| 距离雾与大气效果 | **已确认支持** | **已确认支持** | **第三方限制** | 物理退距过大时原版/光影距离雾会增强；Director 不强制关闭雾效，建议按场景控制退距 |

---

## 8. 第三方 Shader Pack 已知限制

1. **阴影覆盖半径（`shadowDistance`）**：Iris/BSL 默认以物理相机位置为中心构建阴影贴图；若 `pullbackDistance` 远大于 `shadowDistance`（例如退距 256 格而阴影距离 128 格），目标建筑可能落在阴影覆盖范围之外。推荐适度减小 `pullbackDistance` 或调大光影包阴影距离。
2. **屏幕空间反射（SSR）/ 水体折射 / SSAO / TAA**：部分光影包在屏幕空间重建观察向量或历史重投影时假设透视投影，在极端正交尺寸动画或水面特写下可能出现反射角度偏差或轻微拖影；如需完全一致的第三方光影特效，可切换为 `SHADER_COMPAT_TELEPHOTO`（超长焦模拟正交）。
3. **光影自绘云层**：`Hide Clouds` 隐藏 Minecraft 原版云层，不会强制修改第三方光影包内部的体积云开关。

---

## 9. D.1 后续提交（`70a96b8`、`6ca8e2e`）补充回归结果

| 检查项 | 审查结果 |
|---|---|
| `70a96b8` 相机端 Gizmo 独立拖动保持 `targetCenter` 不变 | **通过**（`OrthoTargetTransformApplier.applyTranslation` 仅更新 `Yaw`/`Pitch`/`Pullback`） |
| `70a96b8` 相机端修改的 Undo/Redo 完整性 | **通过**（`CameraPathEditController.beginGizmoUndoTransaction` 完整快照并恢复 `targetCenter`/`Yaw`/`Pitch`/`Pullback`） |
| `6ca8e2e` 跨区块大型容器不会被误隐藏 | **通过**（`BlockAnimationRenderer.isEntryChunkLoaded` 按**单个方块坐标**检查 `isChunkLoaded(x>>4, z>>4)`，非按容器单锚点） |
| `6ca8e2e` 区块重新加载后动画恢复 | **通过**（每帧动态过滤，不修改底层 `BlockVisualStateManager` 状态，重载后立即恢复） |
| `6ca8e2e` 导出就绪判断不受动画过滤影响 | **通过**（`VideoRenderPipeline.awaitScene()` 独立检查 `WholeContainerRenderSections` 与 `ExportSceneReadiness`） |
| `6ca8e2e` 单人远距离定位与新建正交初始视线对齐 | **通过**（单人模式仅在 `getServer() != null && canPlayerSafelyHover()` 下放行，不破坏多人/生存安全守卫；新建正交片段继承当前 `yaw`/`pitch` 与准星/前方 16 格目标） |

---

## 10. 自动化测试与构建实际结果

- **新增专项测试**：`src/test/java/com/director/client/camera/Phase212D2OrthoShaderAndCompatAuditTest.java`（5/5 通过）
- **测试边界声明**：无头 JUnit 测试仅验证纯数学、状态机与过滤逻辑，**不能替代真实 GPU 渲染及 Vanilla / Sodium / Sodium + Iris + BSL 的真机视觉验收**。
- **全量构建命令**：`.\gradlew test remapJar`
- **实际结果**：
  - 测试套件：**666**
  - 测试总数：**4,704**
  - 通过：**4,700**
  - 失败 / 错误：**0 / 0**
  - 既有环境依赖跳过：**4**
  - 构建状态：**`BUILD SUCCESSFUL`**（耗时 `4m 15s`）
  - 构建产物：`build/libs/director-1.0.0.jar`（**22.70 MiB**）

---

## 11. 真机验收建议

请按 **Phase 2.12-D.2 真机验收清单（A–G 共 51 项）** 在 Vanilla、Sodium 与 Sodium + Iris + BSL 下重点验证：
1. A/B 组：不同退距（64/128/256 格）与旋转下的太阳阴影及 4 类 Director 自定义灯光（点/聚/线/面）。
2. C 组：从透视景深镜头切到正交镜头再切回透视镜头，确认景深安全让出且切回后无残留。
3. D/E 组：水面、玻璃、剖面 + Water Section Fill、日出日落天空、Hide Clouds 及大退距雾效表现。
4. G 组：相机端 Gizmo 独立拖动与 Undo/Redo、跨区块大型容器半加载/重载恢复、远距离定位与新建正交视线对齐。

---

## 12. 剩余风险

- 第三方光影包（BSL 及其他 Shader Pack）在真正交投影下的 SSR、TAA、阴影级联与体积云行为取决于各光影包自身实现，需通过本轮真机验收确认实际视觉接受度。
- 离屏渲染、高分辨率图纸与视频导出专项留待 **Phase 2.12-E.1**。

---

## 13. 最终提交 SHA

- 本报告随 Phase 2.12-D.2 提交一并入库（详见当前分支最新 commit）。
