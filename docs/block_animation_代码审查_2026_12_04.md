# Director 方块动画代码审查报告

- 审查日期：2026-12-04
- 审查基线：`74ca9f8bc1586e7050e6489ddf58ec41bd12f9da`（2026-12-04 13:18:57 +0800，`fix(animation): 集成客户端光照失效以正确重建受影响的区块网格`）
- 审查方式：当前源码调用链审查。对照 `docs/block_animation_代码审查_2026_11_27.md`，只保留现在仍然成立的问题
- 产品代码修改：无
- 提交与推送：无

审查范围是把容器拖到时间线容器轨道之后的方块动画：整体动画、逐块动画、序列、动画行为、特效、声音时刻、可见性与世界交接。容器面板列表、轮廓网格和自动保存的性能问题已写在 `docs/container_性能审查_2026_12_04.md`，这里不重复。

## 1. 结论摘要

方块动画的主链路是完整的，而且 11 月 27 日报告里的五项缺陷在当前源码中已经闭合。拖放会按容器类型写入出现或拆除阶段；逐块动画把“何时开始”和“单块动作持续多久”分成两套时钟；整体动画在片段内采样，逐块动作允许在片段右边界之后留下尾声。这些约定有单元测试锁住，应继续保留。

本轮新确认 **3 项问题**：

| 编号 | 级别 | 问题 | 证据 |
| --- | --- | --- | --- |
| BA-06 | P1 | 播放第一帧没有预热一次性特效。瞬时出现会把进度写成 1，起点闪光和默认尘土都会漏掉；瞬时拆除则整段不发射逐块特效 | 强代码证据 |
| BA-07 | P2 | 泛洪填充重写分数之后，交替扫描不再参与排序 | 强代码证据 |
| BA-08 | P2 | 同一 50 毫秒内大量方块同时爆粒子时，2048 的共享预算会静默丢掉后面的方块 | 强代码证据，触发条件取决于同时出场的数量 |

未启动 Minecraft，也未运行 Gradle 测试。下面的判断来自当前源码和已有测试所锁定的契约，游戏里的粒子、光照和区块交接还需实机确认。

## 2. 这次确认已经闭合的问题

### 2.1 11 月 27 日的 BA-01 至 BA-05

- **BA-01 / BA-02（方块实体恢复与隐藏）已闭合。** `ContainerVisibilityService.hideBlockAt` 在没有完整快照时拒绝隐藏，写入 AIR 之后会再读一次世界状态。`restoreBlockEntry` 在状态已经相同但方块实体缺失时会先清掉旧方块再重建，并用 `BlockEntityNbtIO.matches` 核对 NBT。失败返回 `RETRY` 或 `FAILED`，不再把失败报成成功。
- **BA-03（同时出场后、片段结束前的空窗）已闭合。** `PerBlockAnimationTiming.completionLimit` 对 `ALL_AT_ONCE` 使用 `start + delay + duration`。`TimelineClipBlockController.calculateVisibleBlocksInternal` 在当前时间不超过这个完成时刻时继续做序列采样，完成之后普通容器显示全量、拆除容器保持空集。
- **BA-04（可见性缓存跨过亚毫秒边界）已闭合。** 非稳定区间的缓存命中要求序列下标 `started` / `finished` 与本次二分结果相同，不再用时间桶把两个边界合成一次结果。拖动时 `needsClipBlockUpdate` 在擦洗标志为真时直接更新。暂停且没有擦洗时，小于 `TIME_EPSILON`（`1e-4` 秒）的时间变化仍会跳过整帧，这是暂停节流，不会把两个已经算出来的可见集合混在一起。
- **BA-05（动态时长漏掉淡出）已闭合。** `TimelineModel.calculateDynamicDuration` 始终纳入 `getEffectiveAnimationEndTime()`；只有 `isPostAnimationFadeEnabled()` 时才再纳入 `getRestoreTime()`。`PerBlockAnimationAuditTest` 已锁定“淡出开启时延长、关闭后不把时间线缩短”。

### 2.2 更早的交叉项

- **C-06 已闭合。** 拆除片段在轨道关闭或播放头还在片段左侧时，可见集合保持全量。`sampleClipFrame` 在这两种情况下把不透明度固定为 1，不再走 `computeAlphaAtGlobalTime` 在片段开始前返回 0 的分支。
- **同一容器多个片段被拒绝。** 拖放在已有多于一个片段时抛出异常；`TimelineTrack` 添加片段和 `BindClipToContainerCommand` 都会拒绝把同一个容器再绑到另一条片段上。11 月 27 日探针里“同一容器两条片段互相覆盖”的入口已经封住。两个容器在世界上占用同一坐标时的渲染覆盖，本轮没有再展开。

## 3. 架构与两套时钟

```text
容器拖放到容器轨道
  ContainerDropCommand
    -> ClipAnimationConfig（普通容器 ENTER，拆除容器 EXIT + FADE_OUT）
TimelineClipBlockController.update
  -> sampleClipFrame / calculateVisibleBlocksInternal
  -> 逐块：BlockSequenceGenerator -> PerBlockSchedule -> SequenceVisibility
  -> 整体：WholeContainerAnimation.sample
  -> BlockVisualStateManager + BlockAnimationEngine
  -> ContainerVisibilityService（服务端按预算写入世界）
```

逐块时钟，由 `PerBlockAnimationTiming` 和 `PerBlockScheduleTest` 锁定：

1. 序列跨度等于片段长度。`delay` 与序列上的 `globalDelay` 相加后，把每个方块的开始时间整体后移，不会把序列压缩进剩余片段。
2. 单块动作时长是 `ClipAnimationConfig.duration`。`INSTANT` 的动作时长按 0 处理。
3. 除“同时出场”外，完成时刻是片段结束再加 delay 和单块时长，所以动作可以延伸到片段右边。同时出场的完成时刻是片段开始再加 delay 和单块时长。
4. 整体动画的窗口被夹在片段内部：`WholeContainerAnimation.window` 取 `min(片段结束, 开始 + delay + duration)`。属性面板上的整体时长滑条上限也是片段长度。动态时长不会因为整体动作变长而伸出片段，淡出仍然接在片段结束之后。

`SequenceParameters.perBlockDuration` 仍会写入工程并进入序列指纹和音频缓存键。运行时钟和声音收集器读的是片段配置上的 `duration`。属性面板在修改逐块时长时会把这个序列字段写成 0。它现在不改变画面或声音时刻。

空间顺序和触发时刻是分开的。`BlockSequenceGenerator.generate` 只排位置；`PerBlockSchedule.create` 再按并发模式写入归一化时间。带 `animDuration`、`totalDelaySeconds`、`instant` 的重载会忽略这三个参数，控制器自己用 `PerBlockAnimationTiming` 解释延迟和瞬时。这与“调度不读取单块时长”的测试一致。

## 4. 分项审查

### 4.1 整体动画

`WholeContainerAnimation.sample` 不写世界。窗口之前，拆除容器保持世界可见，普通容器保持隐藏。窗口内世界方块隐藏、覆盖层可见。窗口结束或瞬时效果在结束点落到静止姿态：普通容器全显示，拆除容器全隐藏。弹性曲线和弹跳曲线在相位 0 和 1 都收到静止姿态，片段内的过冲不会在结束帧突然跳回单位矩阵。

共享枢轴使用包围盒的方块中心 `(min + max + 1) / 2`。渲染、邻块、光照和生物群系查询走同一矩阵。整体尘土、冲击波和碎片由 `WholeContainerEffectCursor` 只在正向播放跨过事件时刻时发射；擦洗和暂停改属性不会重放。尘土在出现时取窗口结束、在拆除时取窗口开始，`WholeContainerDustTest` 锁定了这两个时刻。装配声音取窗口结束前 1/60 秒，和尘土时刻不是同一个数，测试同样锁定了声音公式。

整体片段不走逐块特效列表。属性面板在整体范围内直接返回，不显示逐块特效区。

### 4.2 逐块可见性与动画行为

普通容器用“已经开始”的前缀做覆盖层，用“已经结束”的前缀做世界方块。拆除容器把这两个下标对调，并取补集：还没开始拆除的留在世界里，正在拆除的只画覆盖层，已经拆除完的两边都没有。有效完成时间之后，普通容器显示全部方块，拆除容器保持空集。

`BlockAnimationEngine` 对退场语义的模式不再反向：`FADE_OUT`、`EXPLODE`、`IMPLODE`、`FLY_OUT`、`SHRINK_OUT`、`GRAVITY_FALL`。其余模式在 `EXIT` 阶段用 `1 - eased` 播放，让入场变换器变成退场。属性策略把普通容器和拆除容器的可选模式分开，打开属性面板时会把阶段写成对应的 `ENTER` 或 `EXIT`。拖放拆除容器时还会直接写成 `EXIT` 和 `FADE_OUT`。

缩放经过 `safeScale`，绝对值小于 `0.0001` 时抬到该量级，避免法线矩阵不可逆。`PerBlockAnimationAuditTest.zeroScaleEndpointsKeepGeometryAndNormalsInvertible` 覆盖了生长、扩散和弹出的零缩放端点。

生长的底部锚点与“先移到方块中心再缩放”的矩阵顺序是对齐的：Y 轴底部锚点的位移 `-0.5 * (1 - t)` 能把底面留在方块底面。

### 4.3 序列

默认权重 20 时按最终分数排序，反向会否定最终分数，层和层内扫描一起反过来。权重达到 100 时改为按层号、层内填充分、坐标排序，反向只反转这三级比较器。`PerBlockScheduleTest.strictLayerWeightKeepsLargeLayerFillRangesFromInterleaving` 锁定了严格分层下的反向层序。

并发模式优先于时间映射。`ALL_AT_ONCE`、`PARALLEL_LAYERS`、`IN_BATCHES` 会盖过 `GROUP_FIRST` / `STAGGERED`。批间隔和组间隔都被限制在片段长度之内，归一化开始时间保持在 `[0, 1)`。组间隙按总方块数分摊，不会把队尾堆到 1 上。

泛洪按层做 6 连通 BFS。种子不在当前层时会改找最近方块，多个连通分量会接在前一个分量之后。反向在重写分数时只应用一次。

交替扫描只写在 `SequenceEvaluator` 里：奇数层把填充分取反。泛洪后处理用 BFS 距离覆盖 `fillScore` 和 `finalScore`，不再读取 `alternating`。见 BA-07。

### 4.4 特效与粒子

逐块特效时间是单块动作窗口上的 0 到 1，不是整段片段。默认闪光从 0 开始，默认尘土从 0.85 开始，两者都是 `ONE_SHOT`。连续特效在动作结束后停止。

一次性触发依赖 `PerBlockEffectTrigger.crossed`。没有上一帧进度时，只有当前进度落在阈值旁边才补发：阈值 0 的容差是 0.05，其他阈值的容差是 0.0001。测试明确要求“从中间跳进来不能补爆”。正向跨过阈值，包括中间丢帧，会触发一次。倒放只在回到 0 时重新武装阈值 0。

控制器本应在播放跨过方块起点时调用 `primeEffectsBeforeStart`，把上一进度写成 -1，这样即使第一眼已经越过阈值也能补上。这个预热只在 `previousEffectsTime != null` 时发生。每次从暂停进入播放、倒回或循环，`resetPerBlockEffects` 都会清空上一采样时间。播放的第一帧因此没有预热。见 BA-06。

整体尘土另有上限 256。逐块粒子另有 BA-08 的共享预算。

导出和 headless 采样的 `allowsParticles()` 为假，不发射粒子。这个问题只影响编辑器里的实时播放。

## 5. 问题明细

### BA-06 播放第一帧的一次性特效会漏触发，瞬时拆除完全不发射

级别：P1。证据：强代码证据。

播放帧在 `TimelineClipBlockController.update` 里这样决定要不要发射特效：

1. 暂停、擦洗，或者当前时间早于上一特效时间时，调用 `resetPerBlockEffects`。它清空 `perBlockEffectSampleTime`，并调用 `BlockAnimationEngine.resetEffects`。
2. 从暂停切到播放的第一帧，`perBlockEffectsPlaying` 仍是假，所以上面的清空会再发生一次。
3. `registerRenderEntriesForContainer` 用 `perBlockEffectSampleTime.put` 的返回值当作上一时刻。第一帧这个值是 `null`。
4. 预热和“跨过结束点补采样”都包在 `previousEffectsTime != null` 里，第一帧两条都不走。

非瞬时动作如果第一帧已经进入窗口，会直接 `sample`。门控尚未初始化，`crossed(NaN, 当前进度, 阈值)` 只在进度紧贴阈值时为真。默认闪光的阈值是 0，容差只有动作时长的 5%。单块时长 0.2 秒时，这 5% 只有 10 毫秒；第一帧只要前进大约一到两个客户端帧，闪光就不再补发，而且下一帧的上一进度已经大于 0，不会再预热。单块时长 2 秒、第一帧只前进几十毫秒时，闪光仍能落在容差内。尘土默认在 0.85，只要后面的帧还在跨过 0.85，仍会触发。

瞬时出现更严。`AnimationMode.INSTANT` 在到达开始时刻后调用 `markFullyVisible()`，而这个方法把 `rawProgress` 写成 1，不是 0。未预热的门控要看到进度 1，只有阈值本身也在 1 附近才成立。默认闪光（0）和默认尘土（0.85）都不成立。恰好卡在开始时刻的那一帧会采样一次，然后把门控进度写成 1；后面的帧既不再靠近开始时刻（瞬时采样窗口只有 `1e-4` 秒），也不会再预热。结果是：播放头从动作起点直接开始时，瞬时出现的一次性特效全部漏掉。

只有一种路径能打中：播放已经产出过至少一帧，并且后来某一帧从方块开始之前跨到开始之后。那时 `primeEffectsBeforeStart` 把进度写成 -1，瞬时采样又把当前进度写成 1，`crossed(-1, 1, 阈值)` 对 0 到 1 的阈值都成立，所有一次性特效会在出现的那一帧一起触发。片段开头带延迟、播放从延迟期间就开始时，走的是这条路径。

瞬时拆除是另一条死路。`BlockAnimationEngine` 的瞬时 `EXIT` 分支在开始之后只调用 `markHidden()`，注释写明不应用特效，`applyEffectsSafe` 不会被调用。拆除模式列表包含 `INSTANT`，特效面板对逐块片段仍然可用。用户给瞬时拆除加上闪光或尘土后，后面的帧即使完成了预热，采样结果里也没有特效调用。

相关位置：

- `TimelineClipBlockController` 播放第一帧清空特效状态，以及 `previousEffectsTime != null` 才预热
- `PerBlockEffectTrigger.crossed` 对没有上一进度的补发窗口
- `BlockAnimationSnapshot.markFullyVisible` 把原始进度写成 1
- `BlockAnimationEngine.sample` 的瞬时 `ENTER` / `EXIT` 分支
- `TimelineClipPropertyUi.getEffectInstance` 里闪光起点 0、尘土起点 0.85，且两者为 `ONE_SHOT`

建议方向：播放第一帧、循环回到片段前方时，对“上一时刻早于方块起点、当前时刻已经到达起点”的方块执行与中间帧相同的预热。瞬时出现应把特效进度放在窗口起点，或在预热后的同一次采样里用跨过的阈值触发，而不是用“已经完全可见”的进度 1 去撞未初始化门控。瞬时拆除要么在隐藏前按退场阶段发射一次性特效，要么在选中瞬时模式时不要保留会生效的特效入口。

### BA-07 泛洪填充丢掉交替扫描

级别：P2。证据：强代码证据。

`SequenceEvaluator.evaluate` 在奇数层把 `fillScore` 取反，这是交替扫描的实现。`BlockSequenceGenerator.generate` 先写入这个分数，若填充类型是 `FLOOD`，接着调用 `applyFloodBFS`。后处理用 BFS 距离重写 `fillScore`，并用 `层号 * 权重 + BFS 距离` 重写最终分数，其中只保留了 `reverse`，没有保留 `alternating`。

属性面板把交替扫描放在全局修饰里，泛洪仍可选。勾选交替后再选泛洪，奇数层不会来回翻转。线性扫描、径向、螺旋和光栅仍会交替。

建议方向：泛洪重写分数时对奇数层的 BFS 距离取反，或在填充类型为泛洪时禁用交替并说明它只作用于层内扫描。

### BA-08 同时爆裂时粒子预算会截断后面的方块

级别：P2。证据：强代码证据。是否在具体镜头里看出来，取决于同一 50 毫秒内有多少方块跨过阈值。

`BlockParticleBudget` 每个世界、每 50 毫秒最多接受 2048 个粒子。超额后返回假，调用方直接不生成，只打一条 debug 日志。`DustBurstEffect` 每个方块最多 40 个粒子，并在循环里逐个占用预算。顺序靠前的方块先占用。大约 52 个方块同时以默认强度爆尘，就会把这一窗预算用完。

`ALL_AT_ONCE`、同一层一起开始、以及很短的批间隔都会让大量方块落在同一个 50 毫秒窗里。整体尘土另有 256 的上限，不走这个逐块循环。逐块路径没有把“被丢掉的方块”留到下一窗，也没有在界面上提示预算已满。

这是保护帧时间的上限，不是调度算错。大容器同时出场时，后半部分会没有尘土或闪光。建议保持上限，同时按方块分摊剩余名额，或在预算耗尽时对每个方块至少保留一次低数量爆点，并在调试统计里露出丢弃数量。

## 6. 本轮核对过、不单列的行为

- 逐块 delay 把序列推出片段右边界，是 `PerBlockAnimationTimingTest.delayShiftsStartsWithoutChangingCadenceOrActionDuration` 和 `excessiveDelayDoesNotCropOrCollapseTheAction` 锁定的契约。整体动画则被夹在片段内，两边不要合成一个时钟。
- `GROUP_FIRST` / `STAGGERED` 的组步长按全部方块数分摊，组间隙又被限制在 `length / 组数` 以内。最后一块的开始时间仍早于片段结束，不会因为组间隙把归一化时间堆成 1。
- 序列中心用方块坐标的 `(min + max) / 2`，整体枢轴用体积中心 `(min + max + 1) / 2`。前者衡量的是整数坐标距离，对称性仍然成立，不是整体旋转枢轴的那套中心。
- 透明度淡入只在普通容器、非瞬时的逐块面板里显示。引擎也只在 `ENTER` 阶段把它乘进 alpha。拆除策略的文案键还写着“透明度淡入”，但界面条件已经把这个勾选挡住了。
- 飞入的运行时默认参数是 `direction = X+`、`flyDistance = 10`。采样前会把缺省键补上，六个方向的位移和旧的 `transform` 实现一致。
- 升起读取的键是 `riseHeight`，与面板和默认参数一致。
- 一个容器只保留一条时间线片段。控制器按容器 ID 收本帧结果时，后写覆盖前写的路径在正常编辑里到不了。

## 7. 建议的修复顺序

1. BA-06：先补播放第一帧和循环后的特效预热，再把瞬时出现的进度与瞬时拆除的发射分开处理。这是播放时最容易直接看到的缺口。
2. BA-07：泛洪与交替二选一，或让交替作用在 BFS 距离上。
3. BA-08：在保留 2048 上限的前提下，让同一窗里的方块分摊粒子，而不是只让序列前部发射。

## 8. 未做的验证

- 未启动 Minecraft，未查看实际粒子、透明排序、区块交接和光照重建。
- 未运行 `./gradlew test` 或其中的方块动画测试类。报告里提到的既有测试，是阅读测试源码后确认它们锁定了哪些契约。
- 未做大容器同时出场的粒子计数，也未测量 2048 预算在目标帧率下的实际观感。
- 未验证视频导出。导出上下文不允许粒子，BA-06 和 BA-08 不作用于导出画面。
