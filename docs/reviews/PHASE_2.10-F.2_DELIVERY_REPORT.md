# Director Mod — Phase 2.10-F.2 交付报告

> **阶段名称**：Phase 2.10-F.2 — 方块与容器视觉特效专项  
> **交付范围**：`F0-P1-01`（6 种方块特效参数控件恢复）、`F0-P1-03`（运动方块与粒子位置对齐）、`F0-P2-03`（随机性去相关与热路径日志清理）以及整体容器三类特效（烟尘/冲击波、3D 体素碎屑、联动镜头震动）的独立开关、兼容性与全量回归验证  
> **状态**：代码修改、全量自动化测试与 `remapJar` 构建完成；真机验收 **待验收**

---

## 1. 基准及最终提交

| 项目 | 信息 |
| --- | --- |
| 阶段基线 Commit | `bbebd563bb591496ba6b9868ba96f77fe267af41`（含 F.1 `11a90f24`、F.2 初版 `46c90d2c`、整体容器方案 A/B/C 与自动建轨 `6d384a07` / `93acbf89` / `133f96cf` / `bbebd563`） |
| 目标分支 | `main` |
| 本轮收口 Commit | 见本报告提交记录（仅包含下方第 2 节收口改动文件，未触碰工作区中无关体素/方块库改动） |

---

## 2. 本轮实际修改文件（相对基准 `bbebd563` 的 F.2 收口加固）

### 生产代码（11 个文件）
1. `src/main/java/com/director/core/animation/effect/impl/EffectPositionResolver.java` — 新增 `deterministicSeed(pos, t, EffectInstance)` / `deterministicRandom(pos, t, EffectInstance)`，按特效类型与实例 UUID 对同方块多特效随机种子去相关
2. `src/main/java/com/director/core/animation/effect/impl/FlashWhiteEffect.java` — 接入按实例去相关随机种子
3. `src/main/java/com/director/core/animation/effect/impl/DustBurstEffect.java` — 接入按实例去相关随机种子
4. `src/main/java/com/director/core/animation/effect/impl/MagicFlareEffect.java` — 接入按实例去相关随机种子
5. `src/main/java/com/director/core/animation/effect/impl/GlowPulseEffect.java` — 接入按实例去相关随机种子
6. `src/main/java/com/director/core/animation/effect/impl/ImpactRippleEffect.java` — 接入按实例去相关随机种子
7. `src/main/java/com/director/core/animation/effect/impl/MotionTrailEffect.java` — 接入按实例去相关随机种子
8. `src/main/java/com/director/core/animation/effect/ui/EffectUIHelper.java` — 反射初始化失败时输出单次有限 `LOGGER.warn` 诊断，不再静默吞掉异常
9. `src/main/java/com/director/core/animation/WholeContainerAnimationConfig.java` — 固化旧工程 JSON 兼容性策略：缺失 `cameraShakeEnabled` / `debris3dEnabled` 字段时默认返回 `false`（不静默改变旧工程成片），主动选择 `COLOSSAL_IMPACT` / `SHOCKWAVE` / `DEBRIS_CLOUD` 预设时由 `setDustPreset(...)` 显式开启对应默认项
10. `src/main/java/com/director/core/animation/WholeContainerVoxelDebris.java` — 彻底解耦 3D 体素碎屑与 `dustIntensity <= 0f` 的隐式依赖（仅在 `debrisRatio <= 0f` 或开关关闭时停止生成）
11. `src/main/java/com/director/core/animation/WholeContainerCameraShake.java` — 增加 `clip.getBoundContainerId() == null` 与容器注册表存在性校验，杜绝未绑定或失效容器引用触发镜头震动

### 自动化测试（2 个文件）
12. `src/test/java/com/director/core/animation/effect/Phase210F2BlockEffectsTest.java` — 补充同方块多特效随机去相关、组合变换（平移+旋转+缩放）与全部 6 种特效 JSON 往返测试
13. `src/test/java/com/director/core/animation/WholeContainerCinematicBurstTest.java` — 补充 3 类整体容器特效全部 8 种独立开关组合（含 `dustIntensity=0` 下独立 3D 碎屑）、旧工程缺失字段默认关闭兼容测试、多容器并发震动归一化与无效容器引用屏蔽测试

### 交付文档（1 个文件）
14. `docs/reviews/PHASE_2.10-F.2_DELIVERY_REPORT.md` — 本 16 节交付报告

---

## 3. `F0-P1-01` 修复证据（6 种特效参数控件恢复）

- **原根因**：`EffectUIHelper.initialize()` 原通过 `uiThemeClass.getField("DarkTheme")` 访问内部类，必抛 `NoSuchFieldException`，导致 `isUIAvailable()` 恒返回 `false`。
- **修复状态（已于 `46c90d2c` 修复并在本轮补齐限频诊断）**：
  1. `EffectUIHelper` 改为 `Class.forName("com.director.ui.theme.UITheme$DarkTheme")` 并一次性缓存全部反射方法句柄；初始化失败时输出单次 `LOGGER.warn` 诊断。
  2. `TimelineClipPropertyUi.renderEffectParams(...)` 对 6 种内建方块特效直接使用原生类型安全 ImGui + `PropertyRow.field(...)` 渲染（零每帧反射），自定义扩展特效回退至 `effectImpl.renderUI(...)`。
  3. 顶部 2×3 快捷开关（`93acbf89`）覆盖全部 6 种特效，取消勾选仅调用 `disableEffects(...)` 禁用而不删除用户调好的参数。

---

## 4. 六种特效参数恢复情况

| 特效类型 | 已恢复可编辑参数 | 默认值 | 合法范围 | 运行时实际读取验证 |
| --- | --- | --- | --- | --- |
| `FLASH_WHITE` | `intensity` | `1.0` | `[0.0, 5.0]` | 粒子数量随 `intensity` 变化，`<= 0` 停止发射 |
| `DUST_BURST` | `intensity`, `radius` | `1.0`, `0.6` | `[0.0, 5.0]`, `[0.1, 3.0]` | 数量与散射半径均在 `render()` 读取，`<= 0` 停止发射 |
| `MAGIC_FLARE` | `intensity`, `radius`, `height`, `spinSpeed` | `0.6`, `0.5`, `0.45`, `1.2` | `[0,5]`, `[0.05,2]`, `[0,2]`, `[0,10]` | 全部 4 项均在 `render()` 参与粒子数量与螺旋轨道计算 |
| `GLOW_PULSE` | `intensity`, `radius`, `pulseCount`, `cloud` | `0.6`, `0.45`, `2`, `false` | `[0,5]`, `[0.05,2]`, `[1,10]`, `bool` | 全部 4 项均在 `render()` 参与脉冲波与雾化粒子生成 |
| `IMPACT_RIPPLE` | `radius`, `intensity`, `heightOffset` | `0.8`, `1.0`, `0.05` | `[0.1,3]`, `[0,5]`, `[-0.5,0.5]` | 全部 3 项均在 `render()` 参与扩散半径、密度与离地高度 |
| `MOTION_TRAIL` | `intensity`, `density` | `1.0`, `1.0` | `[0.0, 5.0]`, `[0.0, 5.0]` | 两项相乘决定尾迹粒子数，任一 `<= 0` 停止发射 |

> 无任何仅修改 UI 数值而运行时不读取的假参数。

---

## 5. `F0-P1-03` 修复证据（运动方块与粒子位置对齐）

- 新增公共解析器 `EffectPositionResolver`，统一处理局部 `MatrixStack`（逐块动画）与共享世界变换 `sharedWorldTransform`（整体容器动画），并在矩阵缺失或出现 `NaN`/`Infinity` 时安全回退网格坐标。
- 同时已于 `6d384a07` 修复 `BlockAnimationRenderer.applyBlockModelTransform(...)` 中 `sharedWorldTransform` 缺失 `T(pos)` 平移的历史缺陷，确保远坐标整体容器动画正确显示。

---

## 6. 六种特效坐标语义表

| 特效类型 | 定位语义 | 解析方法 | 动画结束收敛位置 |
| --- | --- | --- | --- |
| `FLASH_WHITE` | 当前虚拟方块中心 | `resolveBlockCenter(snapshot)` | `pos + (0.5, 0.5, 0.5)` |
| `GLOW_PULSE` | 当前虚拟方块中心 | `resolveBlockCenter(snapshot)` | `pos + (0.5, 0.5, 0.5)` |
| `MAGIC_FLARE` | 当前虚拟方块中心 | `resolveBlockCenter(snapshot)` | `pos + (0.5, 0.5, 0.5)` |
| `MOTION_TRAIL` | 当前虚拟方块中心（与原逻辑完全等价） | `resolveBlockCenter(snapshot)` | `pos + (0.5, 0.5, 0.5)` |
| `DUST_BURST` | 当前虚拟方块底部接触面（`center.y - 0.5 + 0.01`，自转不倾斜） | `resolveBlockBase(snapshot, 0.01)` | `pos + (0.5, 0.01, 0.5)` |
| `IMPACT_RIPPLE` | 当前虚拟方块底部接触面（`center.y - 0.5 + heightOffset`，自转不倾斜） | `resolveBlockBase(snapshot, heightOffset)` | `pos + (0.5, heightOffset, 0.5)` |

> 整体容器落地烟尘与冲击波均采样自容器底面 `bottomY` 地面基准并由 `WholeContainerEffectCursor` 在首次触地/指定触发时刻发射，不会随建筑反弹重新升到空中。

---

## 7. 矩阵契约及坐标测试

- **矩阵契约确认**（见 `BlockAnimationSnapshot.java` 与 `BlockAnimationRenderer.java`）：
  - 逐块动画 `snapshot.getTransform()` 为**方块局部变换矩阵**（不含世界平移 `pos`），模型顶点位于 `[0, 1]^3`，方块中心为 `(0.5, 0.5, 0.5)`；世界坐标为 `pos + transform * (0.5, 0.5, 0.5, 1)`。
  - 整体容器动画 `snapshot.getSharedWorldTransform()` 为**世界到世界变换矩阵**，直接作用于 `pos + (0.5, 0.5, 0.5)`。
- **坐标覆盖测试**（`Phase210F2BlockEffectsTest` + `WholeContainerCinematicBurstTest`）：无变换、正负平移、非零远坐标（`(-760, 100, -540)`）、绕中心旋转 90°/180°、缩放、组合变换（平移+旋转+缩放）、`sharedWorldTransform` 与 `NaN` 矩阵安全回退全部通过。

---

## 8. `F0-P2-03` 修复证据（随机性去相关与热路径日志清理）

- 全部 6 种方块特效（含此前与其他 5 种不一致的 `ImpactRippleEffect`）统一使用 `EffectPositionResolver.deterministicRandom(pos, t, inst)`。
- 种子混合 `pos.asLong()`、`(long)(t * 1_000_000L)`、`inst.getType().ordinal()` 与 `inst.getId()`（UUID 高低位异或），不使用 `System.nanoTime()`/`currentTimeMillis()`，且同一方块上的不同特效不再共享相同随机序列。
- `DustBurstEffect.render()` 中的逐方块每帧 `LOGGER.debug` 与 `LOGGER.warn` 已全部移除；`BlockParticleBudget` 2048/50ms 模拟时间窗口契约保持不变。

---

## 9. 整体容器三类特效组合验证

`WholeContainerCinematicBurstTest.allEightIndependentWholeContainerCombinationsAndLegacyJsonDefaultsWorkCleanly()` 对 `(烟尘/冲击波, 3D 体素碎屑, 联动镜头震动)` 全部 **8 种开关组合（`000`–`111`）** 逐一断言验证：
- 仅开启 3D 碎屑（`DustPreset == NONE` 且 `dustIntensity == 0`）时不生成任何烟尘，3D 碎屑仍正常生成；
- 仅开启镜头震动时不生成任何烟尘或 3D 碎屑；
- 全部开启时三者协同同步于同一 `WholeContainerDust.eventTime(...)`（含 `BOUNCE` 首次触地进度 40% 自动对齐）。

---

## 10. 镜头震动与摄像机系统的兼容性

- `WholeContainerCameraShake.apply(...)` 作为纯函数叠加在 `ActorCameraShakeSampler.sample(...)` 出口之后，返回新的临时 `CameraSample`，**绝不修改任何摄像机关键帧**，且完整保留原始 `fov`、`nearPlane`、`farPlane` 与 `depthOfField` 参数。
- 静音轨道、隐藏轨道、未绑定容器或失效容器引用均直接跳过；震动窗口之外精确返回原 `base` 实例；多容器同时冲击通过 `1 / sqrt(N)` 归一化防失控；成片预览与视频导出共用同一条采样路径。

---

## 11. 新增配置的持久化及兼容性

- `WholeContainerAnimationConfig` 新增字段（`shockwaveStartScale`、`effectTrigger`、`effectTriggerProgress`、`effectTimeOffset`、`effectDuration`、`debris3dEnabled`、`cameraShakeEnabled`、`cameraShakeIntensity`、`cameraShakeDuration`）均为可空包装类型，自动参与 Gson JSON 持久化、`copy()`、`copyDustFrom()`、`copyStateFrom()` 与 `hasSameValues()`。
- **旧工程兼容策略**：旧工程 JSON 缺失 `cameraShakeEnabled` 与 `debris3dEnabled` 时均默认返回 **`false`**（已由单元测试验证），不会静默改变既有 `SHOCKWAVE` 或 `DEBRIS_CLOUD` 旧工程的成片输出；用户新建或主动切换预设时由 `setDustPreset(...)` 显式写入推荐默认值。

---

## 12. 性能分析及测试结果

- **粒子与碎块硬上限**：单帧每 50ms 窗口受 `BlockParticleBudget.LIMIT = 2048` 保护；3D 飞溅体素碎块硬上限 `MAX_SHARDS = 72`（不随万格大型容器无限增长）。
- **相机震动扫描开销**：`WholeContainerCameraShake.apply(...)` 仅遍历时间线容器轨道及片段（典型工程个位数轨道/片段，纯内存数值比较，无分配、无 I/O），无需额外缓存框架。
- **专项测试实测**：
  - `Phase210F2BlockEffectsTest`：**6 / 6 通过**
  - `WholeContainerCinematicBurstTest`：**13 / 13 通过**
  - `WholeContainerImpactRingTest`：**10 / 10 通过**
  - `BlockParticleBudgetTest`：**17 / 17 通过**

---

## 13. 全量构建结果

- **执行命令**：`.\gradlew.bat --no-daemon test remapJar`
- **构建结果**：**`BUILD SUCCESSFUL in 2m 32s`**
- **XML 测试统计**（来源：`build/test-results/test/TEST-*.xml`）：

| 指标 | F.1 历史基线 | F.2 当前实测 | 变化 |
| --- | --- | --- | --- |
| 测试套件数 | 612 | **614** | **+2** |
| 总用例数 | 4,266 | **4,289** | **+23** |
| 通过 | 4,262 | **4,285** | **+23** |
| 失败 | 0 | **0** | 0 |
| 错误 | 0 | **0** | 0 |
| 跳过（环境依赖） | 4 | **4** | 0 |

- **构建产物**：`build/libs/director-1.0.0.jar` — **22,852,550 bytes（21.79 MiB）**

---

## 14. 未解决问题及风险

- 按 F.0 规划，以下项目保留至后续子阶段，本轮未提前改动：
  - **Phase 2.10-F.3**：`F0-P2-01`（占位 `PostProcessingPropertyAdapter` 清理）、`F0-P3-02`（过期 `dof_unsupported` 词条）、`F0-R02`（`CameraDepthOfField` 显存按需释放评估）。
  - **Phase 2.10-F.4**：`F0-P1-02`（特效 UI 全面 `try/finally` ImGui 栈保护）、`F0-P2-04`（预设覆盖撤销确认）、`F0-P3-01`（`EffectClipboardManager` 跨工程清理）。

---

## 15. 真机验收清单（当前状态：待验收）

### A. 特效参数与编辑
- [ ] `[待验收]` 六种特效参数均正常显示
- [ ] `[待验收]` 调整参数后视觉效果发生对应变化
- [ ] `[待验收]` 快捷关闭再启用保留参数
- [ ] `[待验收]` 删除与禁用行为正确
- [ ] `[待验收]` Undo/Redo 正常
- [ ] `[待验收]` 保存重开后参数正确

### B. 空间位置与视觉表现
- [ ] `[待验收]` 下落方块的闪白跟随方块
- [ ] `[待验收]` 光芒脉冲跟随运动方块
- [ ] `[待验收]` 魔法光焰跟随运动方块
- [ ] `[待验收]` 运动尾迹正常
- [ ] `[待验收]` 落地烟尘位置准确
- [ ] `[待验收]` 冲击涟漪位置准确
- [ ] `[待验收]` 建造结束无二次刷新
- [ ] `[待验收]` 拆除结束无残留

### C. 整体容器特效
- [ ] `[待验收]` 烟尘可以独立启用
- [ ] `[待验收]` 3D 碎屑可以独立启用
- [ ] `[待验收]` 镜头震动可以独立启用
- [ ] `[待验收]` 三种特效可以同时使用
- [ ] `[待验收]` 建筑反弹与冲击效果协调
- [ ] `[待验收]` 碎屑旋转及弹跳自然
- [ ] `[待验收]` 镜头震动强度及持续时间有效
- [ ] `[待验收]` 震动结束后摄像机正常恢复
- [ ] `[待验收]` 隐藏或静音轨道后特效消失

### D. 播放、性能及导出
- [ ] `[待验收]` 暂停及快速拖动时间线正常
- [ ] `[待验收]` 反向拖动无碎屑残留
- [ ] `[待验收]` 多个大型容器同时播放正常
- [ ] `[待验收]` 30 FPS 视频导出正常
- [ ] `[待验收]` 60 FPS 视频导出正常
- [ ] `[待验收]` Sodium + Iris + BSL 下效果正常
- [ ] `[待验收]` 取消导出后继续预览正常
- [ ] `[待验收]` 切换工程及关闭 Director 无残留

---

## 16. 冻结模块保护说明

本轮严格保护以下已验收/冻结模块及新增基线功能，未进行重构或覆盖：
- Phase 2.8 演员系统、Phase 2.9 摄像机系统、Phase 2.10-A 至 E.R 灯光系统；
- Phase 2.10-F.1 确定性导出粒子预算（`BlockParticleBudget`）与通用场景选择工具（`SceneObjectPickController`）；
- 方块真实/虚拟渲染交接（`HandoffWindowManager`、`BlockVisualStateManager`）；
- 最新提交的独立 3D 碎屑（`93acbf89`）、整体容器镜头震动（`133f96cf`）与拖放自动创建容器轨道（`bbebd563`）；
- 工作区中用户本地未提交的体素/方块库改动完全未触碰、未提交。
