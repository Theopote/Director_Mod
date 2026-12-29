# Director_Mod — Phase 2.10-D.0 灯光时间线与动画系统专项审查报告

> **阶段**：Phase 2.10-D.0 — Lighting Timeline & Animation System Audit（纯审查阶段）
> **状态**：**审查完成；除验收记录与本审查报告外未修改任何生产代码，停止并等待进一步审查确认后再进入 Phase 2.10-D.1**

---

## 1. 当前分支与完整 Commit SHA

| 项目 | 值 |
| --- | --- |
| 分支 | `main` |
| 审查基线 SHA | `7b7ae3beafbd315545a195ba286c4dc4f1289339` |
| 上一阶段状态 | **Phase 2.10-C 已正式标记为 PASS / FROZEN**（已同步更新 `docs/reviews/PHASE_2.10-C_DELIVERY_REPORT.md`） |
| 历史冻结基线 | Phase 2.8 演员系统、Phase 2.9 摄像机系统、Phase 2.10-A（38/38）、Phase 2.10-B（33/33）、Phase 2.10-C（48/48） |

---

## 2. Phase 2.10-C 真机验收记录

| 验收模块 | 通过 / 总数 | 结论 |
| --- | --- | --- |
| A. 世界放置与选择 | 8 / 8 | PASS |
| B. Gizmo 与空间编辑 | 8 / 8 | PASS |
| C. 聚光灯 | 8 / 8 | PASS |
| D. 线形灯光及其他类型 | 8 / 8 | PASS |
| E. 时间线与工具协调 | 8 / 8 | PASS |
| F. 生命周期及渲染回归 | 8 / 8 | PASS |
| **合计** | **48 / 48（100%）** | **PASS / FROZEN（无遗留问题）** |

---

## 3. 灯光动画系统相关文件及职责

| 文件路径 | 核心职责 |
| --- | --- |
| `src/main/java/com/director/lighting/PointLight.java` | 不可变灯光数据模型（坐标、亮度 `0..15`、范围 `1..32`、衰减 `0.25..4`、开关、类型、线灯锚点、面灯宽高/朝向、分组、`LightRig`） |
| `src/main/java/com/director/lighting/LightRig.java` | 场景级外观与绑定参数（`spotlight`、`angle`、`softness`、`emitterSize`、`actorId`） |
| `src/main/java/com/director/lighting/LightTimelineClip.java` | 灯光时间线片段（起止时间、`lightId`、`fadeIn`/`fadeOut`、`LightEffect`、`LightTurnOn`、`LightKeyframe` 采样与插值、`setTimeRange` 裁剪） |
| `src/main/java/com/director/lighting/LightKeyframe.java` | 灯光关键帧（继承 `ClipKeyframe`，保存时间戳、插值模式 `LINEAR`/`SMOOTH`/`STEP` 与 `PointLight` 快照） |
| `src/main/java/com/director/lighting/LightEffect.java` | 确定性亮度包络（`NONE`/`FLICKER`/`BREATH`/`PULSE`，仅依赖时间 + `lightId` + `seed`） |
| `src/main/java/com/director/lighting/LightTurnOn.java` | 错峰渐亮区间（`[start, end]` smoothstep 乘子） |
| `src/main/java/com/director/lighting/LightTimelineSampler.java` | 时间线权威采样入口（过滤轨道可见/静音/Solo、多片段去重、合并关键帧/淡入淡出/错峰/效果/分组增益） |
| `src/main/java/com/director/lighting/LightAttachments.java` | 演员与摄像机绑定坐标变换（局部偏移 → 世界位姿） |
| `src/main/java/com/director/lighting/PointLightRuntime.java` | 运行时增量逻辑缓存、`LightAttachments` 求解、`LightTerrainRefresh` 区块失效调度（Vanilla & Sodium/Iris） |
| `src/main/java/com/director/lighting/PointLightChanges.java` | 前后两帧有效灯光差异与受影响包围盒计算 |
| `src/main/java/com/director/lighting/LightEditContext.java` | 编辑态统一位姿解析、自动打帧无歧义目标判定、轨道锁与分组锁判定 |
| `src/main/java/com/director/ui/lighting/PointLightParameterEditing.java` | 属性滑条预览与自动打帧原子事务提交 |
| `src/main/java/com/director/ui/lighting/PointLightController.java` | 世界空间 Gizmo 拖拽、聚光瞄准与自动打帧事务 |
| `src/main/java/com/director/ui/properties/adapters/LightTimelineClipPropertyAdapter.java` | 片段起止、淡入淡出、特效、自动打帧面板与关键帧列表 |
| `src/main/java/com/director/ui/properties/adapters/LightKeyframePropertyAdapter.java` | 单关键帧时间、插值模式、上一帧/下一帧/删除帧与参数编辑 |
| `src/main/java/com/director/ui/properties/adapters/LightRigControls.java` | 灯光装备、聚光开关/角度/柔边/方向与绑定目标编辑 |
| `src/main/java/com/director/timeline/persistence/TimelineModelPersistence.java` | 工程级 `PointLight`、`LightGroup`、`LightTimelineClip`、`LightKeyframe` 的序列化与反序列化 |

---

## 4. 当前灯光时间采样调用链

```text
[1] 实时播放 / 自由编辑 / 成片预览
    PlaybackOrchestrator.driveSubsystems() (PlaybackOrchestrator.java:402-420)
      ├─ TimelineCameraController.updateOwnerAndSample()  (L408)
      ├─ ActorRuntimeController.update(actorEvents)       (L415)
      └─ PointLightRuntime.update(model)                  (L418)
    + DirectorClient END_CLIENT_TICK                      (DirectorClient.java:292)
      └─ PointLightRuntime.update(model)

[2] 离线采样 / 视频导出
    PlaybackOrchestrator.sampleForExport(t)
      └─ TimelinePlaybackSampler.sampleWorldAt(t, EXPORT)
          └─ driveFullWorldSample() (TimelinePlaybackSampler.java:161-188)
              ├─ ActorRuntimeController.update()          (L179)
              └─ PointLightRuntime.update(model)          (L186)
    VideoRenderPipeline (VideoRenderPipeline.java:343)
      └─ PointLightRuntime.awaitTerrain()  // 等待区块重建收敛后抓帧

[3] 统一核心求值链路（实时预览 / 成片预览 / 导出共享）
    PointLightRuntime.update(model)
      └─ evaluateLightsIncremental(model, worldAvailable) (PointLightRuntime.java:65-115)
          ├─ LightTimelineSampler.sample(model, time)     (L93)
          │   ├─ activeClips(model, time)                 // 筛选可见/非静音/Solo 轨道的活跃片段
          │   ├─ clip.sample(base, time)                  // 关键帧排序 + 区间插值
          │   ├─ value.inGroup(base.group()).withRig(base.rig())
          │   └─ brightness *= turnOn * fade * clipEffect * groupGain * groupEffect
          └─ LightAttachments.resolve(model, light)       (L101)
              ├─ CAMERA -> resolveExportSample / sampleSnapshot
              └─ ACTOR  -> ActorPreviewManager.getPreview(actorId) -> transform(...)
      └─ refresh.request(resolved) -> flush(client)       // Vanilla / Sodium 区块刷新
```

---

## 5. 灯光属性动画支持矩阵（LT-03）

| 属性 | 当前归属 | 是否参与关键帧快照 | 是否连续插值 | 当前运行态是否真正生效 | 分类与建议 |
| --- | --- | --- | --- | --- | --- |
| **位置 (`x, y, z`)** | `PointLight` | 是 | 线性/平滑/阶梯 | **已生效** | 连续属性（已支持） |
| **亮度 (`brightness`, `0..15`)** | `PointLight` | 是 | 线性/平滑/阶梯 | **已生效**（并叠乘淡入淡出/效果/组增益） | 连续属性（已支持） |
| **照射范围 (`range`, `1..32`)** | `PointLight` | 是 | 线性/平滑/阶梯 | **已生效** | 连续属性（已支持） |
| **衰减指数 (`falloff`, `0.25..4`)** | `PointLight` | 是 | 线性/平滑/阶梯 | **已生效** | 连续属性（已支持） |
| **朝向 (`yaw`, `pitch`)** | `PointLight` | 是 | 最短角差 `yaw` + 线性 `pitch` | **已生效** | 连续属性（已支持） |
| **面光源尺寸 (`width`, `height`)** | `PointLight` | 是 | 线性/平滑/阶梯 | **已生效** | 连续属性（已支持） |
| **线光源锚点 (`anchors`)** | `PointLight` | 是 | 同锚点数逐点插值 | **已生效**（锚点数不同时回退到 `a.anchors()`） | 连续属性（已支持） |
| **演员/相机绑定局部偏移 (`x, y, z`)** | `PointLight` | 是 | 线性/平滑/阶梯 | **已生效**（绑定态下 `x/y/z` 即局部偏移） | 连续属性（已支持） |
| **启用状态 (`enabled`)** | `PointLight` | 是 | 阶梯切换 (`t < 1 ? a : b`) | **部分受限**（见缺陷 `D-03`：`base.enabled()==false` 时会直接跳过整条片段） | 离散属性（需修正基础开关覆盖语义） |
| **聚光张角 (`rig.angle`)** | `LightRig` | 存在快照中 | **未插值**（阶梯 `t<1?a.rig:b.rig`） | **未生效**（`LightTimelineSampler.java:14` 强制覆盖为 `base.rig()`） | 连续属性（**2.10-D.1 建议开放动画化与插值**，保持 `spotlight`/`actorId` 为对象级静态属性） |
| **聚光柔边 (`rig.softness`)** | `LightRig` | 存在快照中 | **未插值** | **未生效**（同上，被 `base.rig()` 覆盖） | 连续属性（可随 `angle` 一并支持或保持静态） |
| **颜色 (RGB)** | **无此字段** | 否 | 否 | **不支持**（Minecraft 原版/Sodium 方块光照仅支持单色白光亮度 `0..15`） | 渲染后端限制（明确记录，不在 2.10-D 伪造无效颜色字段） |
| **灯光类型 (`type`) / 分组 (`group`) / 绑定对象 (`rig.actorId`) / 聚光开关 (`rig.spotlight`)** | 对象结构属性 | — | 不应插值 | 静态对象级 | 结构性/对象级属性（不应加入关键帧插值） |

---

## 6. LT-01 至 LT-12 逐项审查结论

### LT-01：灯光片段生效区间及状态所有权
- **现状**：灯光对象由 `TimelineModel` 持有，片段通过 `lightId` 引用；片段之外无灯光输出（仅在有效片段覆盖时间点亮）。轨道可见/静音/Solo 由 `LightTimelineSampler.activeClips()` 统一过滤；锁定轨道在编辑层阻止改动但不影响播放。
- **已确认缺陷**：
  - `D-01 (P1)`：采样边界为半开区间 `[start, end)`（`LightTimelineSampler.java:31`），而编辑/高亮/自动打帧判定全部使用闭区间 `[start, end]`（`LightEditContext.java:96,137`、`LightTimelineClipPropertyAdapter.java:118,179`、`PointLightParameterEditing.java:47`），导致播放头停在 `clip.getEndTime()`（含位于片段末尾的关键帧）时，属性面板与 Gizmo 显示有效灯光但实际世界照明熄灭。
  - `D-03 (P1)`：`LightTimelineSampler.sample()`（`LightTimelineSampler.java:10`）先判断 `if (base == null || !base.enabled()) continue;`，导致即使片段内存在 `enabled = true` 的关键帧也无法点亮该灯；而基础开启时关键帧却能关闭该灯，所有权不对称。

### LT-02：确定性时间采样
- **现状**：`LightTimelineSampler.sample(model, time)`、`LightTimelineClip.sample(base, time)`、`LightEffect.multiplier(seconds, lightId)`、`LightTurnOn.multiplierAt(time)` 与 `LightTimelineClip.fadeMultiplierAt(time)` **均为纯函数**，完全依赖 `time` 与不可变状态，不依赖上一帧、系统时钟或历史播放顺序。正播、暂停、逐帧、正向/反向拖动、跨片段跳转与视频导出均得到一致结果。
- **结论**：核心确定性架构健康，未发现依赖历史状态或系统时间的缺陷。

### LT-03：关键帧数据模型
- **现状**：见第 5 节完整支持矩阵。
- **已确认缺口**：`LightRig.angle`（聚光灯照射角度）与 `LightRig.softness` 在 `LightTimelineSampler.java:14` 被强制覆盖为 `base.rig()`，且 `LightTimelineClip.interpolate()`（L137）未对其进行连续插值；若创作目标需要「动态聚光灯照射角度随关键帧变化」，需将 `angle`/`softness` 纳入插值并在 `LightTimelineSampler` 保留关键帧的锥角参数（同时继续由 `base.rig()` 权威锁定 `spotlight`、`actorId`、`emitterSize`）。

### LT-04：插值系统
- **现状**：复用 `TimelineInterpolation`（`LINEAR` / `SMOOTH` / `STEP`），处理了 `yaw` 最短角差跨 `±180°`（`LightTimelineClip.java:139`）、重复时间关键帧（`span <= 1e-7f` 防除零 NaN，L109）、单关键帧（L104/L117）、非有限 `t` 防护（L121）及离散属性不参与连续插值（`enabled` / `type`）。
- **已确认问题**：
  - `D-07 (P2)`：`LightTimelineClip.interpolate()`（L124-129）对 `LINE` 灯仅在 `a.anchors().size() == b.anchors().size()` 时插值，若前后关键帧锚点数不同（例如后续支持锚点增删），无条件返回 `a.anchors()` 即使 `t == 1`（应与离散切换一致 `t < 1 ? a.anchors() : b.anchors()`）。

### LT-05：淡入淡出与片段边界
- **现状**：`fadeIn` / `fadeOut` 实际参与求值（`LightTimelineSampler.java:17`），预览与导出共享同一公式，且已接入持久化与 Undo。
- **已确认缺陷**：
  - `D-02 (P1)`：`LightTimelineClip.fadeMultiplierAt(float time)`（`LightTimelineClip.java:23-35`）直接将淡入与淡出两个 smoothstep 相乘，且 `setTimeRange()`（L141-153）缩短片段时**不裁剪 `fadeIn`/`fadeOut`**。当 `fadeIn + fadeOut > clip.getLength()`（例如将已设 3s 淡入/3s 淡出的片段缩至 2s）时，中点亮度会骤降至预期以下（例如 `0.259² ≈ 6.7%`）。应对重叠淡入淡出按有效时长归一化（`scale = len / (fadeIn + fadeOut)` 或 `Math.min(inCurve, outCurve)`）并在零长度片段下安全返回 `0` 或 `1`。
  - `R-01 (P2 潜在风险)`：当片段同时设置了 `turnOn`（错峰点亮）与 `fadeIn` 时，两者乘子直接叠乘（`LightTimelineSampler.java:16-17`），用户可能困惑为何前段过暗，建议在 UI 明确提示或给出清晰的组合规则。

### LT-06：多片段及多轨道冲突
- **现状**：系统允许多个片段/多条轨道引用同一 `lightId`。
  - `LightTimelineSampler.activeClips()`（L29-34）：按轨道遍历，若同一 `lightId` 有多个活跃片段，后开始的片段（`previous.getStartTime() < clip.getStartTime()`）胜出；起点相同时先出现的轨道胜出。静音某轨道仅跳过该轨道，不会关闭其他轨道有效片段。删除片段通过 `LightLifecycle` 仅在无任何剩余引用时才清理资产，不影响其他片段。
  - `LightEditContext.resolveAutoKeyTarget()`（L122-168）：若存在 `>= 2` 个活跃动画候选片段且未显式选中其一，返回 `AMBIGUOUS` 阻止歧义写入。
- **结论**：多片段/多轨道规则已较清晰，但存在与 `D-01` 关联的边界不一致（`activeClips` 用 `< end`，`resolveAutoKeyTarget` 用 `<= end`），建议统一。

### LT-07：关键帧编辑与世界空间联动
- **现状**：Phase 2.10-C 已通过 `LightEditContext.isPinnedToSelectedKeyframe(...)` 统一了 `PointLightController`（Gizmo 拖拽 & 聚光瞄准）的显示态与写入目标；移动播放头不会隐式修改关键帧。
- **已确认缺陷**：
  - `D-04 (P1)`：**分组锁定绕过**：`LightTimelineClipPropertyAdapter.java:38` 仅检查 `track.isLocked() || exporting`，`LightKeyframePropertyAdapter.java:36` 仅检查 `track.isLocked() || exporting || gizmoDragging`，**均漏检 `LightEditContext.isLightGroupLocked(model, base)`**！导致锁定灯光分组后，用户仍能通过选中片段或关键帧修改该灯参数与关键帧。
  - `D-05 (P1)`：`LightRigControls.java:181-196` 方向滑条在 `selPayload instanceof LightKeyframe` 且停在该帧时未走 `isPinnedToSelectedKeyframe`；且当用户选中 `LightTimelineClip` 但播放头在片段外时，`resolveAutoKeyTarget` 返回 `NONE`，拖动 `LightRigControls` 中的 Yaw/Pitch 会静默改写 `base` 基础对象而非提示播放头越界。

### LT-08：演员绑定灯光
- **现状**：
  - 实时链路（`PlaybackOrchestrator.java:415-419`）与导出链路（`TimelinePlaybackSampler.java:179-186`）均严格保证 **先更新演员运行时 `ActorRuntimeController` → 再更新 `PointLightRuntime`**。
  - `LightAttachments.resolve()`（`LightAttachments.java:31-35`）检查 `poseFeedback != null` 且 `entity != null && !entity.isRemoved() && !entity.isInvisible()`，演员隐藏、轨道静音或删除时灯光安全关闭；局部偏移通过 `transform()` 与演员位置/Yaw/Pitch 合成，不混淆世界坐标与局部坐标；摄像机绑定在成片预览与导出模式下统一调用 `resolveExportSample(time)`。
- **潜在风险**：
  - `R-02 (P2 潜在风险)`：当播放头在暂停态发生单帧大幅反向跳转时，需在真机复核 `ActorPreviewManager` 实体姿态是否在同一帧内已完成同步（代码顺序上是同步先更新演员再更新灯光，但需真机确认无渲染插值 `tickDelta` 导致的 1 帧视觉错位）。

### LT-09：事务与持久化
- **现状**：新增/删除/移动/修改插值关键帧均接入 `BaseTimelineCommand`（自动标记 Dirty 并触发 `LIGHT_MODEL_LISTENER` 刷新光照）；淡入淡出、特效、裁剪接入 `StateChangeCommand`；Gizmo 连续拖拽与属性滑条均在释放后合并为单次事务；单纯播放/暂停/拖动播放头不标记 Dirty；持久化完整覆盖 `lightId`、`lightTurnOn`、`lightEffect`、`lightFadeIn`、`lightFadeOut` 与 `LightKeyframe`（含 `interpolation` 和 `lightValue`）。
- **已确认缺陷**：
  - `D-06 (P2)`：在 `LightTimelineClipPropertyAdapter.java:34-36`（`resizeBefore`、`fadeInBefore`/`fadeOutBefore`、`effectDragBefore`）与 `LightKeyframePropertyAdapter.java:32`（`dragStartTime`）中，若用户在拖拽滑条过程中未触发 `isItemDeactivatedAfterEdit()` 即切换选中对象或关闭面板，已实时改写的模型状态会直接丢失撤销快照（既未回滚也未提交事务）。

### LT-10：预览与导出一致性
- **现状**：自由编辑、正常播放、成片预览与视频导出全部收敛到 `PointLightRuntime.update(model)` → `LightTimelineSampler.sample(model, time)` → `LightAttachments.resolve(model, light)`；视频导出每帧通过 `VideoRenderPipeline.java:343` 调用 `PointLightRuntime.awaitTerrain()` 等待区块重建完成；`PointLightMarkerRenderer.shouldRenderMarkers(...)` 在成片预览与导出期间完全屏蔽所有辅助线与 Gizmo。
- **结论**：架构高度一致，未发现预览/导出双轨分叉。

### LT-11：性能与缓存
- **已确认代码证据（性能热点）**：
  - `P-01 (P2)`：`LightTimelineClip.sample()`（`LightTimelineClip.java:101-102`）**每次调用都执行 `getClipKeyframes().stream().filter(...).map(...).sorted(...).toList()`**。在一帧内 `PointLightRuntime`、`PointLightMarkerRenderer`、`LightEditContext` 与属性面板会对同一片段重复调用多次，且对已排序的关键帧反复分配 Stream 与排序。
  - `P-02 (P2)`：`PointLightChanges.affected()`（`PointLightChanges.java:8-9`）采用 `for (light : before) if (!after.contains(light))` 的 `O(N²)` 列表线性查找，当场景存在 50–100 个动态灯光时每帧发布产生数千次完整 `PointLight.equals()`（含 `anchors` 列表比对）。可改为 `HashSet`（`O(N)`）。
  - `R-03 (P2 潜在风险)`：`PointLightRuntime.evaluateLightsIncremental()`（`PointLightRuntime.java:80`）在存在任意 1 个绑定灯时（`cachedHasAttachments == true`）每帧跳过整个逻辑缓存，重算全部静态/非绑定灯光；当前数量级下耗时极低（Phase 2.10-A 基准 100 灯 < 0.2ms），暂无需过度重构。
  - **缓存清理**：工程切换时 `PointLightRuntime.clear()` 解绑旧监听器并清空所有静态缓存字段，无泄漏。

### LT-12：创作效率与动画预设评估
- **现有能力**：已具备错峰渐亮（`StaggerLightCommand` + `LightTurnOn`）、片段淡入/淡出（`fadeIn`/`fadeOut`）、内置确定性特效（`LightEffect`：`BREATH` 呼吸、`FLICKER` 闪烁、`PULSE` 脉冲）以及属性/Gizmo 自动打帧。
- **评估结论**：
  - 渐亮 / 渐暗：已由 `fadeIn` / `fadeOut` 覆盖，修复 `D-02` 归一化后即可满足绝大多数需求；
  - 呼吸 / 闪烁 / 脉冲：已由 `LightEffect` 零关键帧确定性覆盖，无需另造运行时；
  - 颜色过渡：受限于原版/Sodium 单色方块光照，暂不实现；
  - **聚光灯扫动 / 关键帧预设**：可作为轻量增强项，通过复用 `LightKeyframe` 批量生成起止关键帧（1 次原子 Undo）实现，无需引入独立运行时。

---

## 7. 已确认缺陷与潜在风险汇总（含优先级分类）

### 已确认缺陷（均有源码证据）

| 编号 | 优先级 | 归属 | 源码位置 | 缺陷描述 |
| --- | --- | --- | --- | --- |
| **D-01** | **P1** | LT-01 / LT-06 | `LightTimelineSampler.java:31` vs `LightEditContext.java:96,137` | 采样用半开 `[start, end)` 而编辑/高亮/自动打帧用闭区间 `[start, end]`，播放头停在 `end` 处显示与照明不一致 |
| **D-02** | **P1** | LT-05 | `LightTimelineClip.java:23-35, 141-153` | 缩短片段不限制 `fadeIn`/`fadeOut`，且 `fadeIn + fadeOut > length` 时双 smoothstep 相乘导致中段亮度异常坍塌 |
| **D-03** | **P1** | LT-01 / LT-03 | `LightTimelineSampler.java:10` | `base.enabled() == false` 时直接跳过片段，导致片段内 `enabled = true` 的关键帧永远无法点亮灯光 |
| **D-04** | **P1** | LT-07 | `LightTimelineClipPropertyAdapter.java:38`、`LightKeyframePropertyAdapter.java:36` | 片段与关键帧属性面板漏检 `LightEditContext.isLightGroupLocked(...)`，可绕过分组锁编辑参数 |
| **D-05** | **P1** | LT-07 | `LightRigControls.java:181-196` | 选中关键帧时未按 `isPinnedToSelectedKeyframe` 分流，且选中片段在区间外调整方向会静默改写 `base` |
| **D-06** | **P2** | LT-09 | `LightTimelineClipPropertyAdapter.java:34-36`、`LightKeyframePropertyAdapter.java:32` | 滑条拖拽中切换选择/关闭面板时未提交也未回滚，导致实时改动丢失 Undo 事务 |
| **D-07** | **P2** | LT-04 | `LightTimelineClip.java:124-129` | 线灯前后关键帧锚点数不同时，即使 `t == 1` 也错误保留 `a.anchors()` |
| **P-01** | **P2** | LT-11 | `LightTimelineClip.java:101-102` | `sample()` 每次调用重复 Stream 过滤与排序关键帧 |
| **P-02** | **P2** | LT-11 | `PointLightChanges.java:8-9` | `affected()` 使用 `O(N²)` 列表 `contains` 比对差异 |

### 潜在风险（未经真机复现，待验证）

| 编号 | 优先级 | 归属 | 说明 |
| --- | --- | --- | --- |
| **R-01** | P2 | LT-05 | `turnOn` 错峰点亮与 `fadeIn` 同时开启时双重衰减缺乏界面提示 |
| **R-02** | P2 | LT-08 | 暂停态单帧大幅反向跳转时，演员预览实体与绑定灯之间需真机复核无 1 帧视觉错位 |
| **R-03** | P2 | LT-11 | 存在任意绑定灯时 `PointLightRuntime` 每帧全量重采样所有灯光（当前耗时极低，待 2.10-G 性能专项评估） |

> 本轮未发现会造成崩溃、数据损坏或预览/导出根本分叉的 **P0 阻断性缺陷**。

---

## 8. 推荐修改方案与影响范围

1. **边界与淡入淡出收口（`D-01`、`D-02`、`D-03`、`D-07`）**：
   - `LightTimelineClip.fadeMultiplierAt(time)` 在 `fadeIn + fadeOut > length` 时按比例缩放有效淡入/淡出时长（零长度安全返回），保持相邻片段衔接平滑；
   - 明确并统一片段结束边界（保持播放/导出半开 `[start, end)` 以防相邻片段重影，同时在 `end` 处处于片段末关键帧选中/暂停态时编辑层给出清晰行为，或让末关键帧允许落在 `end - eps` 并与采样规则一致）；
   - `LightTimelineSampler.sample()` 在片段拥有关键帧时以关键帧的 `enabled` 为准（仅在无关键帧时沿用 `base.enabled()`），让时间线真正掌握灯光开关动画权；
   - 修复线灯异构锚点数在 `t == 1` 时的离散切换。
2. **聚光张角与柔边动画化（LT-03 可选增强）**：
   - 在 `LightTimelineClip.interpolate()` 对 `angle`、`softness` 做连续插值，在 `LightTimelineSampler.sample()` 仅从 `base.rig()` 继承对象级字段（`spotlight`、`emitterSize`、`actorId`），保留关键帧插值后的 `angle`/`softness`。
3. **编辑锁与事务完整性（`D-04`、`D-05`、`D-06`）**：
   - `LightTimelineClipPropertyAdapter` 与 `LightKeyframePropertyAdapter` 补齐 `LightEditContext.isLightGroupLocked(...)` 锁校验；
   - `LightRigControls` 接入 `isPinnedToSelectedKeyframe` 并在播放头位于动画片段外时阻断误改 `base`；
   - 为片段/关键帧属性面板的拖拽态增加切选/失焦安全提交或回滚。
4. **轻量零风险性能优化（`P-01`、`P-02`）**：
   - `LightTimelineClip.sample()` 消除每帧 Stream + 排序分配（直接利用有序列表或轻量缓存）；
   - `PointLightChanges.affected()` 改为 `HashSet` 实现 `O(N)` 差异比对。

---

## 9. 自动化测试执行结果

执行命令（未改动任何生产代码）：
```powershell
.\gradlew.bat --no-daemon test --tests "com.director.lighting.*"
```

| 指标 | 结果 |
| --- | --- |
| 构建结果 | `BUILD SUCCESSFUL in 7s` |
| 执行套件数 | 11 个（`com.director.lighting.*`） |
| 测试总数 / 通过 / 失败 / 错误 / 跳过 | **130 / 130 / 0 / 0 / 0** |
| 全量项目测试与真机客户端测试 | 本轮为纯代码审查，未执行（不记为通过） |

---

## 10. 后续分阶段开发路线（Phase 2.10-D）

- **Phase 2.10-D.1（核心动画与一致性修复，推荐下一轮实施）**：
  - 修复 `D-01` 至 `D-07` 与 `P-01` / `P-02`；
  - 开放聚光灯 `angle` / `softness` 关键帧插值（可选，待确认）；
  - 补齐 Phase 2.10-D 专项自动化回归测试（覆盖边界、淡入淡出归一化、开关关键帧、分组锁、聚光角插值、Undo/Redo 与持久化往返）。
- **Phase 2.10-D.2（创作效率小增强，可选）**：
  - 如需，在片段属性面板增加轻量关键帧预设按钮（如「聚光扫动起止帧」），直接生成标准 `LightKeyframe` + 单次 Undo，不引入新运行时。
- **Phase 2.10-D 真机验收与冻结**：
  - 完成全部场景真机验收（建筑渐亮、动态聚光灯、演员绑定灯运动、线灯动画、成片预览与导出一致性）后冻结，再进入 Phase 2.10-E。
