# Director Mod — Phase 2.12-D.1 正交相机视锥剔除、区块可见性与裁切专项审查报告

> **前置阶段状态**：Phase 2.12-A（30/30）、Phase 2.12-B（40/40）、Phase 2.12-C.1（36/36）累计 **106 项**真机验收全部通过，均已标记为 `PASS / FROZEN`。
> **本阶段状态**：**44/44 真机验收全部通过 — `PASS / FROZEN`**（累计 150 项真机验收通过）。
> **工作区状态**：干净工作区构建，无并行未提交文件混入。

---

## 1. 实际审查基准提交

- **审查基准 HEAD**：`0bb4614552fdeeb0b34aaa67541081b526c87ef4`
- **日期**：2027-01-01

---

## 2. 投影、视锥与世界渲染完整调用链

```
CameraSample (CameraTrackSampler / OrthoPathClip.sampleState)
  └─▶ CameraRuntime → CameraRenderOverride (只读快照，timelineOwner + sample)
        ├─▶ Camera Transform: CameraMixin.director$applyUnifiedCamera (设置位置、Yaw/Pitch/Roll)
        ├─▶ Projection Matrix: GameRendererMixin.director$applyClippingPlanes
        │     └─ 拦截 GameRenderer.getBasicProjectionMatrix() 中的 Matrix4f.perspective(...)
        │     └─ 真正交时调用 CameraProjectionMath.buildOrthographicProjectionFromHalfHeight()
        │        生成标准 OpenGL 右手正交矩阵 setOrtho(-halfW, halfW, -halfH, halfH, safeNear, safeFar)
        ├─▶ Frustum Construction: Minecraft GameRenderer.renderWorld → WorldRenderer.render
        │     └─ projectionMatrix 与 frustumProjectionMatrix 均来自 getBasicProjectionMatrix()
        │     └─ WorldRenderer 构造 Frustum(positionMatrix, frustumProjectionMatrix) 直接提取 6 个平行正交平面
        │     └─ Director 容器/遮挡表面渲染器 (StaticSectionMeshRenderer / BlockAnimationRenderer / OcclusionSurfaceRenderer)
        │        通过 WorldRendererMixin.onWorldRenderHead 注入 activeProjection，使用同一正交 FrustumIntersection
        ├─▶ Chunk Visibility & Loading:
        │     └─ 预览：由 Minecraft / Sodium 自身客户端渲染距离与区块构建管线驱动
        │     └─ 单人视频导出：VideoRenderPipeline → ExportCameraChunkStreamer + ExportSceneReadiness
        │        （本轮修复：OrthoPathClip 锚定 targetCenter 而非退距后的 cameraPosition）
        └─▶ Post / Preview / Export:
              └─ CameraDepthOfField：CameraSample.hasValidDepthOfField() 在 TRUE_ORTHO 下自动跳过透视景深
              └─ WorldRendererMixin / VideoRenderPipeline：导出时强制隐藏世界辅助线与原版 HUD
```

**控制权划分**：
- **Director 控制**：`CameraSample` 采样、相机位姿覆写、`getBasicProjectionMatrix` 正交矩阵构建、容器/体素自定义渲染视锥、单人导出区块流式中心与就绪等待、景深让出与导出抓帧。
- **Minecraft / Sodium 控制**：世界区块存储、服务端视距圆柱分发、图搜索遮挡剔除（Vanilla `ChunkRenderingDataPreparer` / Sodium `OcclusionCuller`）、方块/实体/粒子着色器与深度缓冲光栅化。

---

## 3. Vanilla 与 Sodium 实现差异

| 维度 | Vanilla | Sodium 0.7.x | Director 适配策略 |
|---|---|---|---|
| 投影与视锥平面 | `WorldRenderer` 从 `frustumProjectionMatrix` 提取 6 平面 | `Viewport` 同样从传入 `Frustum` 提取 6 平面，兼容平行正交平面 | `GameRendererMixin` 在 `getBasicProjectionMatrix` 统一替换，两后端自动拿到一致正交视锥 |
| 区块重建交接 | `WorldRendererMixin.director$flushWholeContainerHandoffs` 同步重建 | `SodiumRenderSectionManagerMixin` + `WholeContainerRenderSections.drainSodiumDirtySections` 异步追踪 | 保持既有冻结兼容层，未改动 Sodium 内部图剔除 |
| 远距离/高空区块可见性 | 受客户端 `viewDistance` 与服务端区块分发半径限制 | 同上，且 `OcclusionCuller` 从相机所在区块开始 BFS | 导出流式加载锚定 `targetCenter`；视野超出客户端渲染距离时在属性面板给出明确提示，不修改用户渲染距离 |

---

## 4. 已确认问题与分级

| 编号 | 级别 | 类型 | 问题摘要 | 状态 |
|---|---|---|---|---|
| **D1-P1-01 (Task C / D.1.2)** | **P1** | 已确认缺陷 | 单人视频导出期间 `VideoRenderPipeline.applyCamera()` 与 `awaitScene()` 均以 `cameraPosition` 作为区块流式加载和就绪检查中心；当 `OrthoPathClip` 退距较大（256–1024 格或长焦模拟模式）时，流式加载落在高空/远处空域，实际拍摄目标建筑可能落在已加载区块半径之外 | **已修复** |
| **D1-P1-02 (Task A / D)** | **P1** | 已确认缺陷 | 非 `OrthoPathClip`（Custom/Orbit/Dolly/Crane/Follow/Recorded）切换为 `TRUE_ORTHO` 时，`CameraTrackSampler.applyClipProjection()` 未对关键帧传入的 `nearPlane`/`farPlane` 做合法性清洗；若关键帧存在非法/倒置裁切面，`CameraSample.hasValidOrthographic()` 会返回 `false` 并静默退回透视投影 | **已修复** |
| **D1-P2-01 (Task C)** | **P2** | 体验/边界提示 | 当用户将正交视野半高调至超过客户端当前渲染距离（`viewDistance * 16` 格）时，界面未提示超出已加载区块的边缘可能显示为空白 | **已修复** |

---

## 5. 问题对应代码位置与实际修改

1. **D1-P1-01 — 导出区块流式加载中心锚定正交目标中心**
   - 代码位置：`src/main/java/com/director/export/video/VideoRenderPipeline.java`（`resolveChunkStreamingAnchor`、`applyCamera`、`awaitScene`）
   - 修改说明：新增纯函数 `resolveChunkStreamingAnchor(TimelineTrack, float, Vec3d)`；当活跃片段为 `OrthoPathClip` 时，流式加载（`ExportCameraChunkStreamer.updateForCamera`）与就绪检查（`ExportSceneReadiness.missingChunks`）统一使用 `orthoClip.sampleState(time).targetCenter()`；透视与其他片段保持原 `cameraPosition` 不变。不增加每帧请求、不修改用户渲染距离。
2. **D1-P1-02 — 通用正交片段裁切面清洗保护**
   - 代码位置：`src/main/java/com/director/timeline/playback/camera/CameraTrackSampler.java`（`applyClipProjection`）
   - 修改说明：在 `applyClipProjection` 中统一通过 `CameraProjectionMath.sanitizeNearPlane` 与 `sanitizeFarPlane` 清洗 `nearPlane`/`farPlane`，确保 `hasValidOrthographic()` 永不因异常裁切参数静默退回透视。
3. **D1-P2-01 — 超出客户端渲染距离简洁提示**
   - 代码位置：`src/main/java/com/director/ui/properties/adapters/OrthoPathClipPropertyAdapter.java`、`assets/director/lang/zh_cn.json`、`en_us.json`
   - 修改说明：当 `live.orthoHalfHeight() > mc.options.getClampedViewDistance() * 16.0f` 时显示一条非阻塞 `InlineNotice.Level.INFO` 提示（`gui.director.camera.ortho.warn.exceeds_render_distance`），不新增任何可调参数。

---

## 6. 未修改部分及原因

- **全局视锥剔除 / Sodium 遮挡图**：经核查 `GameRendererMixin` 已同时覆盖渲染矩阵与视锥矩阵，且 `StaticSectionMeshRenderer` / `BlockAnimationRenderer` 已复用同一正交矩阵，无须（且禁止）关闭视锥剔除。
- **景深 Shader（`camera_dof.fsh`）**：`CameraSample.hasValidDepthOfField()` 已在 `TRUE_ORTHO` 下自动跳过透视景深，不存在错误深度非线性还原污染；光影与复杂后处理留待 Phase 2.12-D.2 专项处理。
- **投影生命周期**：`CameraRuntime.reset()`、`CameraRuntime.lerpSamples()`、`RenderOverrideSnapshots.clearAll()` 与 `GameRendererMixin` 守卫均已核查完备，无透视泄漏风险，未做无必要改动。

---

## 7. 自动化测试与构建实际结果

- **新增专项测试**：`src/test/java/com/director/export/video/Phase212D1OrthoFrustumAndChunkAuditTest.java`（6 个测试方法，覆盖：多画幅正交投影精度/逆矩阵/观察距离不变性、正交视锥边界/跨区块/旋转等轴测视锥剔除、非有限/倒置裁切面保护/Section Offset/裁切面关键帧插值、导出区块流式中心锚定 `targetCenter`、非法裁切面清洗与 `CameraRuntime` 生命周期重置、国际化键对称性）。
- **测试边界说明**：以上为无头纯数学与状态集成测试，**不能替代真实 GPU 光栅化及 Vanilla / Sodium / Iris + BSL 真机视觉验收**。
- **全量构建命令**：`.\gradlew test remapJar`
- **实际结果**：
  - 测试套件：**665**
  - 测试总数：**4,699**
  - 通过：**4,695**
  - 失败 / 错误：**0 / 0**
  - 既有环境依赖跳过：**4**
  - 构建状态：**`BUILD SUCCESSFUL`**（耗时 `4m 6s`）
  - 构建产物：`build/libs/director-1.0.0.jar`（**22.70 MiB**）

---

## 8. 真机测试场景与验收建议

请按 **Phase 2.12-D.1 真机验收清单（A–F 共 44 项）** 在以下代表性场景验证：
1. **大型建筑/城市全景（16:9 / 1:1 / 9:16）**：验证大 `orthoHalfHeight`（64–256 格）与大退距（128–512 格）下画面四周无异常缺块、导出时目标建筑完整加载。
2. **建筑剖面（`SECTION_FRONT` + `Section Offset` / 手动 `Near`/`Far` 关键帧）**：验证普通方块、方块实体、演员、玻璃、水体与粒子裁切一致。
3. **跨后端对比**：分别在 Vanilla、Sodium、Sodium + Iris + BSL 下快速切换正交/透视、自由编辑/成片预览及退出 Director，确认无投影残留或新增回归。

---

## 9. 剩余风险及限制

- 服务端/客户端渲染距离仍受 Minecraft 世界自身加载范围约束：单帧正交视野覆盖面积超过客户端渲染距离时，超出圆柱的远端区域无法凭空渲染（现已提供明确提示）。
- 第三方光影包（Iris + BSL 等）在真正交投影下的阴影贴图、天空盒与水体反射细节，留待 **Phase 2.12-D.2** 专项审查。

---

## 10. 最终提交 SHA

- 本报告随 Phase 2.12-D.1 修复提交一并入库（详见当前分支最新 commit）。
