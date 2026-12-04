# Director 容器性能审查报告

- 审查日期：2026-12-04
- 源码基线：`74ca9f8bc1586e7050e6489ddf58ec41bd12f9da`（`fix(animation): 集成客户端光照失效以正确重建受影响的区块网格`）
- 审查方式：按当前源码追踪容器面板、选区生成容器、方块归属、世界高亮、自动保存和预览缓存失效
- 产品代码修改：无
- 未启动 Minecraft，未做帧时间或分配采样。下面的开销按调用次数和数据规模推导，不是实测毫秒数

11 月 26 日的 `docs/container_代码审查_2026_11_26.md` 以及 10 月的容器性能记录仍然有效，本次不重复其中的拖放撤销、存档原子性和播放正确性问题。10 月 28 日记录的“高亮先复制整份 `getBlocks()` 再判断距离”在当前代码里已经改成先用包围盒距离、再按几何版本取网格。

## 1. 结论

容器列表面板的绘制已经按可见行裁剪，滚动列表本身不会把每个容器里的方块再扫一遍。方块数量上来之后继续操作变卡，主要来自三条会随“容器数 × 方块数”增长的路径：

1. 从 Minecraft 选区生成容器时，归属检查会遍历管理器里的每一个非组容器。选区比某个容器小，就用选区去探测该容器；选区比该容器大，就逐个坐标扫过该容器的全部方块。
2. 同一次生成会抓取新容器的方块快照，并调用全局 `invalidateAllVisual()`。时间线上已有容器的预览因此失去“本节未变”的证明，下一帧把这些容器再采样、再提交一遍。
3. 改名、改色、锁定、透明度、增删方块都会预约自动保存。约 1.2 秒后，服务端 tick 把所有容器的坐标和方块快照重新编码成 NBT。一次只改一个小字段，写入量仍是全部容器的全部方块。

另外，面板里点选一个大方块容器会重建它的世界轮廓网格；轮廓开着时，之后每一帧都提交这张网格。默认设置下轮廓是打开的。

## 2. 从选区生成容器

入口是面板按钮：

```text
ContainerToolbar
  -> ContainerPanelController.generateContainerFromSelection()
  -> ContainerCommandService.generateContainerFromSelection()
  -> SelectionToContainerAction.execute()
  -> ContainerManager.createFromSelection()
```

`SelectionToContainerAction` 在客户端线程上同步执行。普通容器默认 `hiddenDefault = true`。拆除容器走 `SelectionToDemolitionContainerAction`，默认不隐藏，但前面的归属检查和快照抓取相同。

`createFromSelection`（`ContainerManager.java` 约 1225–1273 行）对一次生成依次做这些事：

| 步骤 | 位置 | 实际工作 |
| --- | --- | --- |
| 归属过滤 | `filterUnownedBlocks`，约 1379–1423 行 | 遍历 `containers.values()` 中每个非组容器 |
| 创建并登记 | `createContainer` / `addContainer` | 发添加事件，并 `requestAutoSave()` |
| 写入世界键 | `Container.setLevelKey` | `markModified()`，再次预约保存 |
| 放入坐标 | `Container.addBlocks` | 新容器中心点按全部坐标重算一遍 |
| 抓快照 | `BlockStore.addAllFromWorld` | 对选区每个已加载方块读 `BlockState` 和方块实体，然后 `invalidateAllVisual()` |
| 默认隐藏 | `setState(HIDDEN)` | 把该容器整份坐标复制进隐藏任务 |

实时接收和“添加方块”命令也调用同一个 `filterUnownedBlocks`：`ContainerManager.addBlocks` 约 1304 行，`AddBlocksToContainerCommand` 约 127–133 行。所以不只是面板上的“从选区生成”，每次把选中的方块收进已有容器都会再走一遍。

### 2.1 归属检查确实会把所有容器过一遍

```text
对选区建立 LinkedHashSet
对每个非组容器：
    世界键都存在且不同 -> 跳过
    选区剩余数量 <= 该容器方块数 -> 对剩余选区逐个 containsBlock
    否则 -> 遍历该容器 getBlocksView()，从选区里删除
    选区已空 -> 停止
```

没有全局的“打包坐标 → 所属容器”索引，也没有按区块或包围盒先排除的粗测。`containsBlock` 本身是 `HashSet` 查找，单个容器内部是均摊常数时间；贵在外层对每个容器都做一次。

规模可以直接乘出来：

- 已有容器都比这次选区大时，开销约是“容器数 × 选区方块数”次哈希查找。50 个容器、一次选 10 万格，就是大约 500 万次查找，而且发生在点击当时的客户端线程上。
- 这次选区比某些容器大时，那些容器的每一个坐标都会被访问。容器越多、单容器方块越多，这一支就越接近“把现存方块全部扫过”。
- 只有选区在中途被减空时才会提前结束。互不重叠的旧容器会让循环走完整个表。

`sameWorldForOwnership` 在任一端世界键为空时返回 true。世界键缺失的容器不会被跳过，会进入上面的比较。

这就是“每次从 Minecraft 选中的方块生成容器，都可能把所有容器算一遍”。当前实现正是这样一个全表循环，不是偶发的监听器误触发。

### 2.2 快照抓取把已有容器的预览缓存一起作废

`BlockStore.addAllFromWorld` 在抓完新选区后调用 `ClientSectionInvalidation.invalidateAllVisual()`（`BlockStore.java` 约 191–194 行，`ClientSectionInvalidation.java` 约 57–61 行）。这个调用清空全部 section 证明，并把全局 revision 加一。它不区分“新容器的区块”和“其他容器已经稳定的区块”。

预览控制器把这个全局 revision 当作“必须重算”的条件：

- `TimelineClipBlockController.needsClipBlockUpdate` 约 572–573 行：revision 变化就返回 true。
- `update` 约 759–769 行：暂停、时间未变、模型未变时，本来可以在这里返回；revision 不同则整段采样继续执行。
- 采样循环约 810–818 行：每个已绑定容器片段都会再取一次容器并采样。
- 整容器渲染缓存约 1646–1669 行把 `sectionRevision` 算进命中条件。revision 一变，每个整容器片段都重新走隐藏状态和可见方块写入。
- `StaticSectionMeshRenderer` 约 128–132 行用 section token 判断网格是否仍有效。token 被全部清空后，已有静态网格会被丢掉并按预算重建。
- `OcclusionSurfaceRenderer.prepare` 约 72–75 行同样把这份 revision 放进缓存键，遮挡表面会跟着重做。

因此，时间线上已经放着的大容器，会因为面板里又生成了一个新容器而在下一帧重新参加采样和视觉提交。容器只存在于面板、尚未放上时间线时，这条预览重算不会展开；归属扫描和随后的全量保存仍然会执行。

生成普通容器时还会 `setState(HIDDEN)`。`Container.syncVisibility` 调用 `hideContainer`，服务端任务里把 `getBlocksView()` 复制成 `ArrayList`，并做一次几何与快照的差集（`ContainerVisibilityService` 约 385–408 行、659–661 行）。世界写入本身留在服务端 tick 的预算里（约 4ms 软期限和 `containerWorldBlocksPerTick`），这次复制和差集发生在任务入队时。

`SelectionToContainerAction` 直接改 `ContainerManager`，不进入容器命令历史。生成成功后也不能用面板撤销退回这次收纳。这是正确性缺口，不是这次卡顿的主因。

## 3. 容器面板在列表变长之后

`ContainerTreeRenderer.renderTree`（约 119–129 行）先收集展开后的可见行，再用 `ImGuiListClipper` 只绘制屏幕里的行。行内使用方块数、名称、锁定和可见性，不遍历方块坐标。包围盒在 `Container.getBoundingBox` 里按几何变化缓存，悬停提示和属性里的边界卡片读的是这份缓存。属性面板的边界和统计卡片默认折叠。

所以“列表很长”本身的每帧成本主要是容器行数，不是方块数。具体还有：

- `ContainerManager.getRootContainersView` 每帧 `List.copyOf`，`ContainerTreeView` 再复制一次根列表。
- `collectVisibleRows` 为每一个展开节点分配一个 `VisibleRow`，包括屏幕外的展开节点。裁剪只减少 ImGui 绘制，不减少这次收集。
- 搜索时 `collectMatches` 走整棵树，并调用 `getChildren()`。`getChildren()` 每次返回子列表副本（`Container.java` 约 433 行）。组节点判断是否被时间线占用时同样复制子列表（`ContainerTreeInteractionHandler` 约 716–720 行），结果只在当前帧内缓存。

这些分配随展开的容器数量增长。几千个展开节点会制造稳定的短命对象，但解释不了“每个容器方块很多”才明显变卡。方块规模进入面板操作，是因为点选和改属性会触发下面两件事。

### 3.1 点选容器会重建并持续提交世界轮廓

默认 `RenderSettings`：`container_showOutline = true`，`container_enableGreedy = true`，`container_greedyThreshold = 1`。面板当前选中的容器只要有方块，就会走合并轮廓。

`ContainerOutlineMeshCache` 只记住最后一次选中的容器和它的 `geometryRevision`。点到另一个容器、或该容器坐标变化时，会 `builder.clear()` 后对 `getBlocksView()` 重新哈希、建固体集合并生成网格（`ContainerOutlineMeshCache.java` 约 12–20 行，`BlockOutlineMeshCache.java` 约 63–80 行、123–149 行）。在列表里连续点选多个大方块容器，每一次切换都完整重建一次网格。网格只为当前选中项保留，点回刚才那个容器会再算一遍。

网格命中之后，`ContainerHighlightRenderer.renderMergedFill` 仍每帧遍历全部 quad。`isQuadInRange`（约 222–231 行）对每个 quad 分配一个四元素 `BlockPos` 数组再测距离。实心建筑合并后的面数可以远小于方块数；选区往往是稀疏或表面很多的结构，外露面数会接近方块数的数倍。相机在包围盒附近时，前面的包围盒距离测试不会帮这次提交提前返回。

因此面板上继续点选、并且世界里一直显示着某个大容器的轮廓时，帧成本跟着该容器的外露面走。这和列表行数、单容器方块数是乘在一起的。

### 3.2 小改动会预约整库保存

`Container.markModified`（约 327–334 行）在改坐标、改名、颜色、透明度、锁定、状态、metadata、世界键时都调用 `ContainerPersistence.requestAutoSave()`。`addContainer` 也会预约。

`tickAutoSave` 挂在 `ServerTickEvents.END_SERVER_TICK`（`DirectorMod.java` 约 340–346 行）。距离最后一次预约超过 1200ms 后，`saveForCurrentWorld` 按层级取出每一个容器，`encodeContainer` 写出全部坐标，再为 `BlockStore` 里的每个方块写状态名和全部方块属性（`ContainerPersistence.java` 约 263–271 行、470–496 行、723–732 行），然后压缩写入。

保存没有按容器或按字节分帧。列表里已经有很多大容器时，随后在面板里改一个名字或拖一下透明度，静默约 1.2 秒后，服务端 tick 仍要编码所有旧容器。生成一个新容器同样会预约这次全量保存，因为 `setLevelKey`、`addBlocks`、`setState` 和 `addContainer` 都会把计时重置到当前时刻。

## 4. 同一次会话里还会放大的路径

### 4.1 每次加入方块都重算整个中心

`Container.addBlocks`（约 155–159 行）在集合有变化时清空包围盒缓存，再 `updateCenter()`。`updateCenter`（约 280–294 行）对容器里每一个坐标做一次加总。往一个已经很大的容器里追加一小批方块，也会把旧坐标全部加一遍。

合并走的是直接 `addBlocks`，不是归属过滤。`MergeContainersCommand` 约 99–119 行对每个源容器调用一次 `addBlocks`，中心点就按当时已经并入的总量重算一次；随后又对源容器每个坐标调用 `BlockStore.add`。`BlockStore.add`（约 214–220 行）每写入一格就把全局视觉 revision 加一，并删掉对应 section 的证明。合并十万格时，这个全局计数会跳动十万次。时间线预览若在合并结束后的下一帧运行，仍会因为最终 revision 不同而把已有片段再采样一次。

### 4.2 隐藏和显示复制整份坐标

行内可见性按钮和属性里的可见开关最终到 `hideContainer` / `showContainer`。入队前会复制该容器的坐标或快照位置。这是单容器成本，不会因为面板里还有其他容器就去读那些容器的方块。它会和 2.2 的全局 revision 失效叠在同一次点击里：生成普通容器时默认就是隐藏。

## 5. 这次确认没有问题的路径

- 容器树绘制使用列表裁剪，可见行不读取方块集合。
- `getBlockCount()` 是 `HashSet.size()`。`getTotalBlockCount()` 在 `markModified` 之前按父子关系缓存，失效后只累加子容器计数，不扫描坐标。
- 时间线方块列表按 `geometryRevision` 缓存，改名和改色不会重建这份列表。
- 暂停、播放头未动、section revision 未变时，`TimelineClipBlockController.update` 可以在采样前返回。问题是生成容器把这个 revision 改掉了，提前返回因此进不去。
- 服务端把隐藏、显示和时间线落地的 `setBlockState` 放在 tick 预算里，不是在面板点击里同步改完整个世界。
- 轮廓网格在同一容器、同一 `geometryRevision` 下会复用，不会每帧从零贪心合并。

## 6. 建议的修改顺序

| 顺序 | 改动 | 预期效果 |
| --- | --- | --- |
| 1 | 为方块归属维护 `long -> 容器` 索引，或至少先用容器包围盒/区块键排除。生成和追加只查选区里的坐标 | 生成成本随本次选区变化，不再随已有容器数和已有方块数相乘 |
| 2 | `addAllFromWorld` 和 `BlockStore.add` 只失效真正写入的 section。整容器渲染缓存和静态网格不要因为无关容器的快照而整表失效 | 已在时间线上的大容器保持上一帧的采样和网格 |
| 3 | 自动保存按容器几何版本增量编码，或把全量 NBT 移出服务端 tick，并限制单次 tick 的编码字节 | 改一个容器的名字不再重写其他容器的全部方块 |
| 4 | 轮廓网格按容器保留，点选切换时复用；每帧距离测试不要为每个 quad 分配数组。离镜头远时在提交前用包围盒返回 | 在长列表里连续点选大容器时，只有第一次为该几何建网格 |
| 5 | `updateCenter` 改为增量维护，或延后到读取中心点时再算。合并时整批加入后再算一次 | 追加和合并不再按累计方块数重复求和 |

顺序 1 和 2 对应这次最明显的“生成一次、所有容器再算一遍”。顺序 3 对应生成或编辑之后大约一秒出现的卡顿。顺序 4 对应列表已经很长、容器已经很大时，继续在面板里点选的卡顿。

## 7. 验证限制

本次只读当前源码，没有修改产品代码，没有启动 Minecraft，也没有用大型容器场景测量帧时间、服务端 tick 或分配速率。上面的“所有容器”和“全量编码”是调用链上的固定行为；体感卡顿是否主要落在归属扫描、预览重算、轮廓提交还是自动保存，需要在同一存档里对这四段分别计时才能分开。
