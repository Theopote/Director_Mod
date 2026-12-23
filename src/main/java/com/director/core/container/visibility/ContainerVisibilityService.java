package com.director.core.container.visibility;

import com.director.client.WorldPlaySession;
import com.director.core.DirectorServices;
import com.director.core.container.BlockStore;
import com.director.core.container.BlockEntityNbtIO;
import com.director.core.container.Container;
import com.director.persistence.ProjectLoadTransaction;
import com.director.persistence.ProjectWorldHandoffCoordinator;
import com.director.timeline.playback.TimelineSamplingContext;
import com.director.timeline.playback.block.TimelinePlacementBudget;
import it.unimi.dsi.fastutil.longs.LongOpenHashSet;
import it.unimi.dsi.fastutil.longs.LongSet;
import net.minecraft.block.Blocks;
import net.minecraft.registry.RegistryKey;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.world.ServerWorld;
import net.minecraft.util.math.BlockPos;
import net.minecraft.world.World;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.*;

/**
 * 容器可见性服务（v5.3）
 *
 * <p>负责管理容器的隐藏/显示，通过真正将世界中的方块替换为AIR来实现完全隐藏。
 *
 * <p>核心原理：
 * <ul>
 *   <li>隐藏时：保存方块快照，然后将世界中的方块设置为AIR</li>
 *   <li>显示时：从快照恢复方块状态和方块实体数据</li>
 * </ul>
 *
 * <p>时间线控制路径（showContainerBlocksForTimeline）：
 * <ul>
 *   <li>完全依赖 tick() 里的分帧预算追平，不在 enqueue 时做任何同步 setBlockState</li>
 *   <li>backfillSnapshotFromBlockStore 幂等保护：快照首次建立后不重复全量扫描</li>
 *   <li>暂停播放后仍完成已提交的目标，队列为空时自动休眠</li>
 * </ul>
 *
 * @author Director Team
 * @version 5.3
 */
public class ContainerVisibilityService {

    private static final Logger LOGGER = LoggerFactory.getLogger(ContainerVisibilityService.class);

    private final MinecraftServer server;

    // 每个容器对应一个快照（隐藏时使用，显示时恢复）
    private final Map<UUID, BlockStore> snapshots = new java.util.concurrent.ConcurrentHashMap<>();

    /**
     * 上一帧 showContainerBlocksForTimeline() 已落地的方块集合（posLong）。
     *
     * <p>delta 追平：只对新增显示与新增隐藏的少量方块做 setBlockState。
     */
    private final Map<UUID, LongSet> lastShownBlocks = new HashMap<>();

    /** 时间线播放/拖动播放头时期望落地的方块目标集（posLong），由服务端分帧追平。 */
    private final Map<UUID, LongSet> timelineVisibilityTargets = new HashMap<>();
    private final Map<UUID, TimelineVisibilityWork> timelineWork = new LinkedHashMap<>();
    /** C1-R01: 绑定入队时的源 Container 实例，避免工程替换后按同 UUID 解析到新工程容器。 */
    private final Map<UUID, Container> timelineWorkContainers = new HashMap<>();
    private record TimelineTarget(Container container, Set<BlockPos> blocks) {}
    // Latest target wins; client frames cannot flood the server executor with full-set conversions.
    private final Map<UUID, TimelineTarget> submittedTargets = new java.util.concurrent.ConcurrentHashMap<>();
    private final Map<UUID, Set<BlockPos>> lastAcceptedBlocks = new HashMap<>();
    private final Map<UUID, TimelinePreparation> preparations = new LinkedHashMap<>();
    private final Set<UUID> preparedForTimeline = new HashSet<>();
    private final Map<UUID, QuarantineSignature> quarantined = new java.util.concurrent.ConcurrentHashMap<>();

    /** Geometry/snapshot versions for which the symmetric backfill has already run. */
    private final Map<UUID, BackfillState> backfilledContainers = new HashMap<>();
    private record BackfillState(long geometryRevision, long sourceRevision, long snapshotRevision) {}
    private record TargetSignature(int size, long sum, long xor) {}
    public record VisibilityFailure(String reason, boolean timeline) {}

    public VisibilityFailure failure(UUID id) {
        var signature = id == null ? null : quarantined.get(id);
        return signature == null ? null : signature.failure();
    }

    // Only acknowledge the exact failure shown in the panel. A newer failure may have the same text.
    public boolean acknowledgeTimelineFailure(UUID id, VisibilityFailure shown) {
        if (id == null || shown == null || !shown.timeline()
                || !TimelineSamplingContext.current().allowsWorldMutation()) return false;
        var removed = new java.util.concurrent.atomic.AtomicBoolean();
        quarantined.computeIfPresent(id, (key, signature) -> {
            if (signature.failure() != shown) return signature;
            removed.set(true);
            return null;
        });
        return removed.get();
    }

    private record QuarantineSignature(VisibilityFailure failure, RegistryKey<World> levelKey,
                                       long geometryRevision, long snapshotRevision,
                                       TargetSignature target, boolean worldAvailable) {}

    private final Deque<VisibilityTask> pendingTasks = new ArrayDeque<>();
    private final Set<ServerWorld> lightingWorlds = new HashSet<>();
    private final Map<UUID, Long> firstTargetNanos = new HashMap<>();
    private final Map<UUID, Long> latestTargetNanos = new HashMap<>();
    private long lastPerfLogNanos;
    private long perfAttempts, perfWrites, perfTicks, perfLightingSchedules;
    private long perfAcceptedTargets, perfReusedTargets;
    private long perfTransientWaits, perfPermanentFailures, perfRetriesExhausted;
    private long perfMissingSnapshots, perfMissingWorlds;
    private long tickSequence;
    private double perfMaxTickMs;
    private int tickWrites;

    // ==================== Phase 2.7.4.2-C.1: 工程交接隔离与任务所有权 ====================

    /**
     * 最小可执行世界读写适配接口（生产默认 null 直连 {@link ServerWorld}，零额外开销；
     * 仅供 C.1 可执行真实方块写入回归测试驱动真实生产队列与分批恢复）。
     */
    public interface WorldBlockAccess {
        String TEST_STATE_NBT_KEY = "__director_test_block_state__";
        String AIR_STATE_ID = "minecraft:air";

        boolean hasWorld(RegistryKey<World> levelKey);
        boolean isChunkLoaded(RegistryKey<World> levelKey, int chunkX, int chunkZ);
        String getBlockStateId(RegistryKey<World> levelKey, BlockPos pos);
        boolean setBlockStateId(RegistryKey<World> levelKey, BlockPos pos, String stateId, String ownerTag);

        default net.minecraft.nbt.NbtCompound getBlockEntityNbt(RegistryKey<World> levelKey, BlockPos pos) {
            return null;
        }

        default boolean setBlockEntityNbt(RegistryKey<World> levelKey, BlockPos pos,
                                          net.minecraft.nbt.NbtCompound nbt, String ownerTag) {
            return true;
        }

        default boolean hasBlockEntity(RegistryKey<World> levelKey, BlockPos pos) {
            return false;
        }

        default net.minecraft.nbt.NbtCompound captureAuthoritativeBlockEntityNbt(RegistryKey<World> levelKey, BlockPos pos) {
            return getBlockEntityNbt(levelKey, pos);
        }

        default boolean isAirStateId(String stateId) {
            return stateId == null || AIR_STATE_ID.equals(stateId);
        }
    }

    private static String extractTestStateId(BlockStore.Entry entry) {
        if (entry == null) return null;
        if (entry.beNbt != null && entry.beNbt.contains(WorldBlockAccess.TEST_STATE_NBT_KEY)) {
            return entry.beNbt.getString(WorldBlockAccess.TEST_STATE_NBT_KEY).orElse(null);
        }
        return entry.state != null ? entry.state.toString() : null;
    }

    private static BlockStore.Entry entryWithTestStateId(String stateId) {
        net.minecraft.nbt.NbtCompound nbt = new net.minecraft.nbt.NbtCompound();
        nbt.putString(WorldBlockAccess.TEST_STATE_NBT_KEY, stateId);
        return new BlockStore.Entry(null, nbt);
    }

    /** 工程切换前捕获的旧容器不可变恢复描述符（不持有任何活跃 Container 或 ContainerManager 引用）。 */
    public record HandoffContainerDescriptor(
            UUID containerId,
            String containerName,
            RegistryKey<World> levelKey,
            boolean hidden,
            BlockStore persistentBlockStoreCopy,
            List<BlockPos> blockPositions
    ) {}

    /** 未完成恢复条目快照（供 WORLD_RESTORE_DEGRADED 保留给 C.2 承接）。 */
    public record UncompletedHandoffItem(
            UUID containerId,
            String containerName,
            RegistryKey<World> levelKey,
            int remainingBlocks,
            int permanentFailures,
            String failureReason
    ) {}

    private volatile long activeProjectEpoch = 1L;
    private volatile HandoffRestoreBatch activeHandoffBatch;
    private volatile WorldBlockAccess worldBlockAccessForTesting;
    private volatile java.util.function.Consumer<Runnable> serverExecutorForTesting;
    private volatile Integer blockBudgetOverrideForTesting;
    private volatile int handoffChunkPollIntervalTicks = 20;
    private volatile java.util.function.BooleanSupplier chunkPersistenceVerifierForTesting;
    private volatile java.util.function.Function<Set<RegistryKey<World>>, java.util.concurrent.CompletableFuture<Void>> chunkIoBarrierFactoryForTesting;

    public void setWorldBlockAccessForTesting(WorldBlockAccess access) {
        this.worldBlockAccessForTesting = access;
    }

    public void setServerExecutorForTesting(java.util.function.Consumer<Runnable> executor) {
        this.serverExecutorForTesting = executor;
    }

    public void setBlockBudgetOverrideForTesting(Integer budget) {
        this.blockBudgetOverrideForTesting = budget;
    }

    public void setHandoffChunkPollIntervalForTesting(int intervalTicks) {
        this.handoffChunkPollIntervalTicks = Math.max(1, intervalTicks);
    }

    public void setChunkPersistenceVerifierForTesting(java.util.function.BooleanSupplier verifier) {
        this.chunkPersistenceVerifierForTesting = verifier;
    }

    public void setChunkIoBarrierFactoryForTesting(
            java.util.function.Function<Set<RegistryKey<World>>, java.util.concurrent.CompletableFuture<Void>> factory) {
        this.chunkIoBarrierFactoryForTesting = factory;
    }

    public boolean hasActiveHandoffBatch() {
        return activeHandoffBatch != null;
    }

    public boolean hasServerOrTestBackend() {
        return server != null || worldBlockAccessForTesting != null;
    }

    public long activeProjectEpoch() {
        return activeProjectEpoch;
    }

    /**
     * 在模型替换/容器清空前，深拷贝旧容器的持久化方块快照与坐标，建立与新工程完全解耦的恢复描述符。
     */
    public static List<HandoffContainerDescriptor> captureRestoreDescriptors(
            Collection<Container> containers,
            boolean includeManuallyHidden) {
        if (containers == null || containers.isEmpty()) {
            return List.of();
        }
        List<HandoffContainerDescriptor> result = new ArrayList<>();
        for (Container container : containers) {
            if (container == null || container.isGroup()) {
                continue;
            }
            if (!includeManuallyHidden && container.isHidden()) {
                continue;
            }
            BlockStore storeCopy = deepCopyBlockStore(container.getBlockStore());
            List<BlockPos> positions = new ArrayList<>(container.getBlocksView().size());
            for (BlockPos pos : container.getBlocksView()) {
                if (pos != null) {
                    positions.add(pos.toImmutable());
                }
            }
            result.add(new HandoffContainerDescriptor(
                    container.getId(),
                    container.getName(),
                    container.getLevelKey(),
                    container.isHidden(),
                    storeCopy,
                    List.copyOf(positions)));
        }
        return List.copyOf(result);
    }

    private static BlockStore deepCopyBlockStore(BlockStore source) {
        BlockStore copy = new BlockStore();
        if (source == null || source.isEmpty()) {
            return copy;
        }
        for (BlockPos pos : source.positions()) {
            if (pos == null) continue;
            BlockStore.Entry entry = source.get(pos);
            if (entry != null && (entry.state != null || extractTestStateId(entry) != null)) {
                copy.add(pos.toImmutable(), entry.copy());
            }
        }
        return copy;
    }

    public record Diagnostics(int preparing, int working, int submitted, int quarantined,
                              long transientWaits, long permanentFailures, long retriesExhausted,
                              long missingSnapshots, long missingWorlds) {}


    public ContainerVisibilityService(MinecraftServer server) {
        this.server = server;
        LOGGER.debug("[ContainerVisibilityService] 初始化");
    }

    // =========================================================================
    // 服务端 tick：分帧追平时间线可见性目标
    // =========================================================================

    public void tick() {
        long started = System.nanoTime();
        tickSequence++;
        tickWrites = 0;
        // Configured blocks/tick × playback, scrub or catch-up multiplier, also bounded by 4 ms.
        int initialBudget = getBlocksPerTickBudget();
        int budget = initialBudget;
        long deadline = started + 4_000_000L;

        // C.1: 交接屏障期间优先且独占推进独立旧工程恢复批次；严禁处理任何活跃工程的新/旧任务！
        HandoffRestoreBatch handoff = activeHandoffBatch;
        if (handoff != null) {
            processHandoffBatch(handoff, budget, deadline);
            flushLightingWorlds();
            return;
        }
        if (ProjectWorldHandoffCoordinator.isWorldMutationBlocked()) {
            return;
        }

        boolean hadWork = !preparations.isEmpty() || !submittedTargets.isEmpty()
                || !pendingTasks.isEmpty() || !timelineWork.isEmpty();
        for (var entry : new ArrayList<>(preparations.entrySet())) {
            if (budget <= 0 || System.nanoTime() >= deadline
                    || ProjectWorldHandoffCoordinator.isWorldMutationBlocked()) break;
            var preparation = entry.getValue();
            budget -= preparation.process(Math.min(budget, 512), deadline);
            if (ProjectWorldHandoffCoordinator.isWorldMutationBlocked()) break;
            if (preparation.complete()) {
                snapshots.put(entry.getKey(), preparation.store);
                lastShownBlocks.put(entry.getKey(), preparation.shown);
                backfilledContainers.put(entry.getKey(), new BackfillState(
                        preparation.version, preparation.sourceVersion, preparation.store.getRevision()));
                preparedForTimeline.add(entry.getKey());
                preparations.remove(entry.getKey());
            } else if (preparation.failureReason != null) {
                quarantine(entry.getValue().container, (Set<BlockPos>) null,
                        preparation.failureReason, true);
                preparations.remove(entry.getKey());
            }
        }
        for (var entry : submittedTargets.entrySet()) {
            if (System.nanoTime() >= deadline
                    || ProjectWorldHandoffCoordinator.isWorldMutationBlocked()) break;
            var target = entry.getValue();
            if (quarantineMatches(entry.getKey(), target.container(), target.blocks())) {
                submittedTargets.remove(entry.getKey(), target);
                continue;
            }
            if (!preparedForTimeline.contains(entry.getKey()) || !snapshots.containsKey(entry.getKey())) {
                prepareContainerForTimelineOnServer(target.container());
                continue;
            }
            if (submittedTargets.remove(entry.getKey(), target)) {
                BlockStore snapshot = snapshots.get(entry.getKey());
                if (snapshot == null) {
                    quarantine(target.container(), target.blocks(), "缺少运行时快照", false);
                    continue;
                }
                if (backfillSnapshotIfNeeded(target.container(), snapshot)) {
                    // Geometry/data changed: the same target object must be reconciled again.
                    lastAcceptedBlocks.remove(entry.getKey());
                }
                if (lastAcceptedBlocks.get(entry.getKey()) == target.blocks()) {
                    perfReusedTargets++;
                    continue;
                }
                timelineWorkContainers.put(entry.getKey(), target.container());
                enqueueTimelineVisibilityTarget(target.container(), new BlockPositionTarget(target.blocks()));
                lastAcceptedBlocks.put(entry.getKey(), target.blocks());
                perfAcceptedTargets++;
            }
        }

        if (!ProjectWorldHandoffCoordinator.isWorldMutationBlocked()) {
            budget = processPendingTasks(budget, deadline);
        }

        // Pausing playback never cancels the last requested world state.
        if (budget > 0 && !timelineWork.isEmpty() && !ProjectWorldHandoffCoordinator.isWorldMutationBlocked()) {
            var ids = new ArrayList<>(timelineWork.keySet());
            for (UUID containerId : ids) {
                if (budget <= 0 || System.nanoTime() >= deadline
                        || ProjectWorldHandoffCoordinator.isWorldMutationBlocked()) break;
                var work = timelineWork.remove(containerId);
                // C1-R01 & C2-G2: 严格使用入队时捕获的原工程 Container，缺失时直接放弃孤儿任务，绝不按 UUID 回退到新工程容器
                Container container = timelineWorkContainers.get(containerId);
                if (container == null) {
                    timelineVisibilityTargets.remove(containerId);
                    timelineWorkContainers.remove(containerId);
                    continue;
                }
                ServerWorld world = resolveWorld(container);
                BlockStore store = snapshots.get(containerId);
                WorldBlockAccess testAccess = worldBlockAccessForTesting;
                if (world == null && (testAccess == null || !testAccess.hasWorld(container.getLevelKey()))) {
                    perfMissingWorlds++;
                    quarantine(container, work.target(), "容器世界不可用", true);
                    continue;
                }
                if (store == null) {
                    perfMissingSnapshots++;
                    quarantine(container, work.target(), "缺少运行时快照", false);
                    continue;
                }
                var affectedChunks = new LongOpenHashSet();
                int quantum = Math.max(512, budget / ids.size());
                RegistryKey<World> levelKey = container.getLevelKey();
                String ownerTag = "TIMELINE:" + container.getName();
                int consumed = work.process(Math.min(budget, quantum), deadline, (pos, visible) -> {
                    var result = visible
                            ? (testAccess != null
                                    ? timelineShowAtViaTestAccess(testAccess, levelKey, store, BlockPos.fromLong(pos), ownerTag)
                                    : timelineShowAt(world, store, BlockPos.fromLong(pos), affectedChunks))
                            : (testAccess != null
                                    ? hideBlockAtViaTestAccess(testAccess, levelKey, store, BlockPos.fromLong(pos), ownerTag)
                                    : timelineHideAt(world, store, BlockPos.fromLong(pos), affectedChunks));
                    if (result == TimelineVisibilityWork.ApplyResult.WAITING
                            || result == TimelineVisibilityWork.ApplyResult.RETRY) perfTransientWaits++;
                    if (result == TimelineVisibilityWork.ApplyResult.FAILED) perfPermanentFailures++;
                    return result;
                });
                budget -= Math.max(1, consumed);
                if (!affectedChunks.isEmpty()) flushLightingForChunks(world, affectedChunks);
                if (work.isComplete()) {
                    if (work.hasFailures()) {
                        perfRetriesExhausted += work.retriesExhausted();
                        quarantine(container, work.target(),
                                "可见性追平失败（永久失败=" + work.permanentFailures()
                                        + "，瞬态重试耗尽=" + work.retriesExhausted() + "）", false);
                        continue;
                    }
                    LongSet latest = timelineVisibilityTargets.get(containerId);
                    if (latest == work.target()) timelineVisibilityTargets.remove(containerId);
                    else if (latest != null) timelineWork.put(containerId,
                            new TimelineVisibilityWork(lastShownBlocks.get(containerId), latest));
                } else timelineWork.put(containerId, work); // Round-robin across containers.
            }
        }
        int lightingSchedules = lightingWorlds.size();
        // WorldChunk.setBlockState already queued the affected block/section checks.
        // ServerLightingProvider.tick dispatches those checks to its own executor.
        for (var world : lightingWorlds) world.getChunkManager().getLightingProvider().tick();
        lightingWorlds.clear();
        firstTargetNanos.keySet().removeIf(id -> !preparations.containsKey(id) && !submittedTargets.containsKey(id)
                && !timelineWork.containsKey(id));
        latestTargetNanos.keySet().removeIf(id -> !preparations.containsKey(id) && !submittedTargets.containsKey(id)
                && !timelineWork.containsKey(id));
        if (hadWork || tickWrites > 0) {
            perfTicks++;
            perfAttempts += initialBudget - budget;
            perfWrites += tickWrites;
            perfLightingSchedules += lightingSchedules;
            long now = System.nanoTime();
            perfMaxTickMs = Math.max(perfMaxTickMs, (now - started) / 1_000_000.0);
            if (now - lastPerfLogNanos >= 5_000_000_000L) {
                long oldest = now;
                for (long time : firstTargetNanos.values()) oldest = Math.min(oldest, time);
                long oldestLatest = now;
                for (long time : latestTargetNanos.values()) oldestLatest = Math.min(oldestLatest, time);
                LOGGER.info("[Perf][ContainerVisibility] ticks={} budgetUsed={} writes={} maxTickMs={} preparing={} working={} submitted={} quarantined={} acceptedTargets={} reusedTargets={} lightingSchedules={} transientWaits={} permanentFailures={} retriesExhausted={} missingSnapshots={} missingWorlds={} oldestTargetMs={} latestTargetWaitMs={}",
                        perfTicks, perfAttempts, perfWrites, String.format(java.util.Locale.ROOT, "%.2f", perfMaxTickMs),
                        preparations.size(), timelineWork.size(), submittedTargets.size(), quarantined.size(),
                        perfAcceptedTargets, perfReusedTargets, perfLightingSchedules,
                        perfTransientWaits, perfPermanentFailures, perfRetriesExhausted,
                        perfMissingSnapshots, perfMissingWorlds,
                        (now - oldest) / 1_000_000L, (now - oldestLatest) / 1_000_000L);
                lastPerfLogNanos = now;
                perfAttempts = perfWrites = perfTicks = perfLightingSchedules = 0;
                perfAcceptedTargets = perfReusedTargets = 0;
                perfTransientWaits = perfPermanentFailures = perfRetriesExhausted = 0;
                perfMissingSnapshots = perfMissingWorlds = 0;
                perfMaxTickMs = 0;
            }
        }
    }

    int processPendingTasks(int budget, long deadline) {
        int idleTasks = 0;
        while (budget > 0 && !pendingTasks.isEmpty() && System.nanoTime() < deadline
                && !ProjectWorldHandoffCoordinator.isWorldMutationBlocked()) {
            VisibilityTask task = pendingTasks.peekFirst();
            if (task != null && !task.isForCurrentServerWorld()) {
                pendingTasks.removeFirst();
                ContainerVisibilityFeedback.resetFor(task.containerId);
                LOGGER.debug("[Visibility] 丢弃已失效服务器世界的待处理任务: {} ({})",
                        task.containerName, task.actionLabel);
                idleTasks = 0;
                continue;
            }
            int consumed = 0;
            if (task != null) {
                consumed = task.process(budget, deadline);
            }
            if (ProjectWorldHandoffCoordinator.isWorldMutationBlocked()) {
                break;
            }
            if (consumed <= 0) {
                if (pendingTasks.size() > 1) {
                    pendingTasks.addLast(pendingTasks.removeFirst());
                }
                if (++idleTasks >= pendingTasks.size()) {
                    break;
                }
                continue;
            }
            idleTasks = 0;
            budget -= consumed;
            ContainerVisibilityFeedback.onTaskProgress(
                    task.containerId, task.remaining());
            if (task.isComplete()) {
                pendingTasks.removeFirst();
                task.finish();
            }
        }
        return budget;
    }

    // =========================================================================
    // 线程调度
    // =========================================================================

    private void runOnServer(Runnable action) {
        if (action == null) {
            return;
        }
        final long capturedEpoch = activeProjectEpoch;
        final long capturedWorldGen = WorldPlaySession.currentGeneration();
        Runnable guarded = () -> {
            if (capturedEpoch != activeProjectEpoch
                    || capturedWorldGen != WorldPlaySession.currentGeneration()
                    || ProjectWorldHandoffCoordinator.isWorldMutationBlocked()) {
                return;
            }
            action.run();
        };
        var testExec = serverExecutorForTesting;
        if (testExec != null) {
            testExec.accept(guarded);
            return;
        }
        if (server == null) {
            return;
        }
        if (server.isOnThread()) {
            guarded.run();
        } else {
            server.execute(guarded);
        }
    }

    private void runHandoffOnServer(Runnable action) {
        if (action == null) {
            return;
        }
        var testExec = serverExecutorForTesting;
        if (testExec != null) {
            testExec.accept(action);
            return;
        }
        if (server.isOnThread()) {
            action.run();
        } else {
            server.execute(action);
        }
    }

    private ServerWorld resolveWorld(Container container) {
        RegistryKey<World> key = container.getLevelKey();
        if (key == null) {
            LOGGER.warn("[Visibility] 容器 {} 未绑定世界", container.getName());
            return null;
        }
        return server == null ? null : server.getWorld(key);
    }

    public Diagnostics diagnostics() {
        return new Diagnostics(preparations.size(), timelineWork.size(), submittedTargets.size(),
                quarantined.size(), perfTransientWaits, perfPermanentFailures,
                perfRetriesExhausted, perfMissingSnapshots, perfMissingWorlds);
    }

    private static TargetSignature targetSignature(Set<BlockPos> target) {
        if (target == null) return new TargetSignature(-1, 0, 0);
        long sum = 0, xor = 0;
        for (BlockPos pos : target) {
            if (pos == null) continue;
            long value = pos.asLong();
            sum += value;
            xor ^= value;
        }
        return new TargetSignature(target.size(), sum, xor);
    }

    private boolean quarantineMatches(UUID containerId, Container container, Set<BlockPos> target) {
        QuarantineSignature signature = quarantined.get(containerId);
        if (signature == null) return false;
        BlockStore snapshot = snapshots.get(containerId);
        RegistryKey<World> level = container.getLevelKey();
        boolean worldAvailable = level != null && server != null && server.getWorld(level) != null;
        TargetSignature currentTarget = targetSignature(target);
        boolean matches = Objects.equals(signature.levelKey, level)
                && signature.geometryRevision == container.getGeometryRevision()
                && signature.snapshotRevision == (snapshot == null ? -1 : snapshot.getRevision())
                && signature.worldAvailable == worldAvailable
                && (signature.target.size() < 0 || signature.target.equals(currentTarget));
        if (!matches) quarantined.remove(containerId);
        return matches;
    }

    private void quarantine(Container container, Set<BlockPos> target, String reason, boolean worldMissing) {
        quarantine(container, target, reason, worldMissing, true);
    }

    private void quarantine(Container container, Set<BlockPos> target, String reason, boolean worldMissing,
                            boolean timeline) {
        UUID id = container.getId();
        RegistryKey<World> level = container.getLevelKey();
        BlockStore snapshot = snapshots.get(id);
        timelineWork.remove(id);
        timelineVisibilityTargets.remove(id);
        preparations.remove(id);
        preparedForTimeline.remove(id);
        submittedTargets.remove(id);
        lastAcceptedBlocks.remove(id);
        lastShownBlocks.remove(id);
        firstTargetNanos.remove(id);
        latestTargetNanos.remove(id);
        quarantined.put(id, new QuarantineSignature(new VisibilityFailure(reason, timeline), level, container.getGeometryRevision(),
                snapshot == null ? -1 : snapshot.getRevision(), targetSignature(target),
                !worldMissing && level != null && server != null && server.getWorld(level) != null));
        LOGGER.warn("[Visibility] 容器 {} 已隔离：{}（geometryRevision={}, snapshotRevision={}）",
                container.getName(), reason, container.getGeometryRevision(),
                snapshot == null ? -1 : snapshot.getRevision());
    }

    private void quarantine(Container container, LongSet target, String reason, boolean worldMissing) {
        Set<BlockPos> positions = new HashSet<>();
        if (target != null) {
            for (long value : target) positions.add(BlockPos.fromLong(value));
        }
        quarantine(container, positions, reason, worldMissing);
    }

    private void quarantineManual(Container container, Collection<BlockPos> target, String reason) {
        quarantine(container, target != null ? new HashSet<>(target) : Collections.<BlockPos>emptySet(),
                reason, false, false);
    }

    // =========================================================================
    // 容器面板操作：hideContainer / showContainer（整体操作，走 pendingTasks）
    // =========================================================================

    public void hideContainer(Container container) {
        if (container == null || !TimelineSamplingContext.current().allowsWorldMutation()
                || ProjectWorldHandoffCoordinator.isWorldMutationBlocked()) {
            return;
        }
        runOnServer(() -> hideContainerOnServer(container));
    }

    private void hideContainerOnServer(Container container) {
        ServerWorld world = resolveWorld(container);
        WorldBlockAccess testAccess = worldBlockAccessForTesting;
        if (world == null && (testAccess == null || !testAccess.hasWorld(container.getLevelKey()))) {
            LOGGER.warn("[Visibility] 容器 {} 未绑定世界，无法隐藏", container.getName());
            return;
        }

        BlockStore existingStore = snapshots.get(container.getId());
        BlockStore store;

        if (existingStore != null) {
            store = existingStore;
            backfillSnapshotIfNeeded(container, store);
            java.util.List<BlockPos> toHide = new java.util.ArrayList<>(container.getBlocksView());
            enqueueOrRun(createHideTask(container, world, store, toHide));
        } else {
            store = new BlockStore();
            long version = container.getGeometryRevision();
            long sourceVersion = container.getBlockStore().getRevision();
            backfillSnapshotFromBlockStore(container, store);
            snapshots.put(container.getId(), store);
            backfilledContainers.put(container.getId(), new BackfillState(
                    version, sourceVersion, store.getRevision()));
            lastShownBlocks.remove(container.getId());
            enqueueOrRun(createHideTask(container, world, store,
                    new java.util.ArrayList<>(container.getBlocksView())));
            LOGGER.debug("[Visibility] 容器 {} 隐藏任务已入队，快照 {} 个方块",
                    container.getName(), store.size());
        }
    }

    public void showContainer(Container container) {
        if (container == null || !TimelineSamplingContext.current().allowsWorldMutation()
                || ProjectWorldHandoffCoordinator.isWorldMutationBlocked()) {
            return;
        }
        runOnServer(() -> showContainerOnServer(container));
    }

    private void showContainerOnServer(Container container) {
        ServerWorld world = resolveWorld(container);
        WorldBlockAccess testAccess = worldBlockAccessForTesting;
        if (world == null && (testAccess == null || !testAccess.hasWorld(container.getLevelKey()))) {
            LOGGER.warn("[Visibility] 容器 {} 未绑定世界，无法恢复", container.getName());
            return;
        }

        BlockStore store = snapshots.get(container.getId());
        if (store == null) {
            if (container.isHidden() && createSnapshotFromBlockStore(container)) {
                store = snapshots.get(container.getId());
            }
            if (store == null) {
                perfMissingSnapshots++;
                quarantineManual(container, Collections.emptySet(), "无快照可恢复");
                LOGGER.warn("[Visibility] 容器 {} 无快照可恢复，已隔离", container.getName());
                return;
            }
        }
        backfillSnapshotIfNeeded(container, store);

        LOGGER.debug("[Visibility] 显示容器 {} (恢复 {} 个方块)", container.getName(), store.size());
        enqueueOrRun(createShowTask(container, world, store, new java.util.ArrayList<>(store.positions())));
    }

    public void restoreContainerBlocks(Container container, Collection<BlockPos> blocks) {
        if (container == null || blocks == null || blocks.isEmpty()
                || !TimelineSamplingContext.current().allowsWorldMutation()
                || ProjectWorldHandoffCoordinator.isWorldMutationBlocked()) {
            return;
        }
        runOnServer(() -> restoreContainerBlocksOnServer(container, blocks));
    }

    /**
     * DIR-040-02: User-confirmed cleanup for historical snow pollution inside a container.
     * Removes those coordinates from runtime snapshots and clears matching {@link Blocks#SNOW}
     * blocks in {@link ServerWorld} (never modifies non-snow blocks).
     */
    public void clearConfirmedHistoricalSnow(Container container, Collection<BlockPos> positions) {
        if (container == null || positions == null || positions.isEmpty()
                || ProjectWorldHandoffCoordinator.isWorldMutationBlocked()) {
            return;
        }
        List<BlockPos> copy = new ArrayList<>(positions.size());
        for (BlockPos p : positions) {
            if (p != null) {
                copy.add(p.toImmutable());
            }
        }
        if (copy.isEmpty()) {
            return;
        }
        runOnServer(() -> clearConfirmedHistoricalSnowOnServer(container, copy));
    }

    private void clearConfirmedHistoricalSnowOnServer(Container container, List<BlockPos> positions) {
        UUID id = container.getId();
        BlockStore runtimeStore = snapshots.get(id);
        LongSet shown = lastShownBlocks.get(id);
        ServerWorld world = resolveWorld(container);
        LongOpenHashSet affectedChunks = new LongOpenHashSet();
        int clearedWorld = 0;

        for (BlockPos pos : positions) {
            if (runtimeStore != null) {
                runtimeStore.remove(pos);
            }
            if (shown != null) {
                shown.remove(pos.asLong());
            }
            if (world != null && world.getChunkManager().isChunkLoaded(pos.getX() >> 4, pos.getZ() >> 4)) {
                net.minecraft.block.BlockState actual = world.getBlockState(pos);
                if (actual.isOf(Blocks.SNOW)) {
                    if (world.setBlockState(pos, Blocks.AIR.getDefaultState(), ContainerBlockUpdateFlags.BATCH)) {
                        clearedWorld++;
                        trackAffectedChunk(affectedChunks, pos.getX() >> 4, pos.getZ() >> 4);
                        com.director.season.SeasonComposition.notifyBaseBlockCommitted(
                                pos, id, com.director.season.SeasonComposition.Side.SERVER,
                                actual, Blocks.AIR.getDefaultState());
                    }
                }
            }
        }
        lastAcceptedBlocks.remove(id);
        backfilledContainers.remove(id);
        if (!affectedChunks.isEmpty()) {
            flushLightingForChunks(world, affectedChunks);
        }
        LOGGER.info("[Visibility] 已清理容器 '{}' 确认的残留积雪：快照移除 {} 个，世界清除 {} 个雪层",
                container.getName(), positions.size(), clearedWorld);
    }

    private void restoreContainerBlocksOnServer(Container container, Collection<BlockPos> blocks) {
        ServerWorld world = resolveWorld(container);
        if (world == null) {
            return;
        }

        BlockStore store = snapshots.get(container.getId());
        if (store == null && createSnapshotFromBlockStore(container)) {
            store = snapshots.get(container.getId());
        }
        if (store == null) {
            perfMissingSnapshots++;
            quarantineManual(container, blocks, "释放操作缺少运行时快照");
            return;
        }
        backfillSnapshotIfNeeded(container, store);
        enqueueOrRun(createRestoreTask(container, world, store, new java.util.ArrayList<>(blocks)));
    }

    // =========================================================================
    // 时间线控制路径（核心修复区域）
    // =========================================================================

    /**
     * 时间线专用：设置期望落地的方块目标集，由服务端分帧追平。
     *
     * <p>【性能关键】此方法不做任何同步 setBlockState。
     * 所有实际方块操作均在 {@link #tick()} 的分帧预算中完成，不阻塞服务端 tick。
     * 提交后调用方不得修改该集合；连续提交会合并，只保留最新的待处理目标。
     */
    public void showContainerBlocksForTimeline(Container container, Set<BlockPos> blocksToShow) {
        if (container == null || !TimelineSamplingContext.current().allowsWorldMutation()
                || ProjectWorldHandoffCoordinator.isWorldMutationBlocked()) {
            return;
        }
        final Set<BlockPos> target = blocksToShow != null ? blocksToShow : Collections.emptySet();
        submittedTargets.put(container.getId(), new TimelineTarget(container, target));
    }

    /**
     * 容器拖入时间线：建立快照并记录当前世界可见集。
     *
     * <p>接管时取消旧的面板整体任务，保留快照和已恢复状态；不打断其他容器。
     */
    public void prepareContainerForTimeline(Container container) {
        if (container == null || !TimelineSamplingContext.current().allowsWorldMutation()
                || ProjectWorldHandoffCoordinator.isWorldMutationBlocked()) {
            return;
        }
        runOnServer(() -> prepareContainerForTimelineOnServer(container));
    }

    private void prepareContainerForTimelineOnServer(Container container) {
        UUID id = container.getId();
        if ((preparedForTimeline.contains(id) && snapshots.containsKey(id))
                || preparations.containsKey(id)) return;
        quarantined.remove(id);
        cancelPendingTasks(id);
        long nowNanos = System.nanoTime();
        firstTargetNanos.putIfAbsent(id, nowNanos);
        latestTargetNanos.put(id, nowNanos);
        preparations.put(id, new TimelinePreparation(container));
    }

    /** Snapshot copy and initial world inspection share the tick's attempt/time budget. */
    private final class TimelinePreparation {
        final Container container;
        final BlockStore store;
        final LongSet shown = new LongOpenHashSet();
        Iterator<BlockPos> positions;
        long version;
        long sourceVersion;
        int worldWaitAttempts;
        long nextWorldAttemptTick;
        String failureReason;

        TimelinePreparation(Container container) {
            this.container = container;
            this.store = snapshots.getOrDefault(container.getId(), new BlockStore());
            restart();
        }

        private void restart() {
            version = container.getGeometryRevision();
            sourceVersion = container.getBlockStore().getRevision();
            shown.clear();
            worldWaitAttempts = 0;
            nextWorldAttemptTick = 0;
            failureReason = null;
            positions = backfillSnapshotFromBlockStore(container, store).iterator();
        }

        int process(int budget, long deadline) {
            if (!current()) restart();
            if (tickSequence < nextWorldAttemptTick) return 0;
            ServerWorld world = resolveWorld(container);
            WorldBlockAccess testAccess = worldBlockAccessForTesting;
            if (world == null && (testAccess == null || !testAccess.hasWorld(container.getLevelKey()))) {
                worldWaitAttempts++;
                perfMissingWorlds++;
                if (worldWaitAttempts >= TimelineVisibilityWork.MAX_TRANSIENT_ATTEMPTS) {
                    failureReason = "容器世界持续不可用";
                } else {
                    long delay = 1L << Math.min(worldWaitAttempts - 1, 5);
                    nextWorldAttemptTick = tickSequence + delay;
                }
                return 0;
            }
            worldWaitAttempts = 0;
            nextWorldAttemptTick = 0;
            int used = 0;
            RegistryKey<World> levelKey = container.getLevelKey();
            while (used < budget && positions.hasNext() && System.nanoTime() < deadline
                    && !ProjectWorldHandoffCoordinator.isWorldMutationBlocked()) {
                BlockPos pos = positions.next();
                used++;
                if (!store.contains(pos)) {
                    BlockStore.Entry source = container.getBlockStore().get(pos);
                    if (source != null) store.add(pos, source.copy());
                    else if (world != null) store.capture(world, pos);
                    else if (testAccess != null && testAccess.isChunkLoaded(levelKey, pos.getX() >> 4, pos.getZ() >> 4)) {
                        String st = testAccess.getBlockStateId(levelKey, pos);
                        if (st != null) store.add(pos, entryWithTestStateId(st));
                    }
                }
                // C.2-F / R1-E1: 若服务端真实世界存在 BlockEntity 且快照缺少（或仅有客户端不完整）NBT，立即捕获权威服务端 NBT 并回填
                if (world != null && world.getChunkManager().isChunkLoaded(pos.getX() >> 4, pos.getZ() >> 4)) {
                    net.minecraft.block.entity.BlockEntity liveBe = world.getBlockEntity(pos);
                    if (liveBe != null) {
                        BlockStore.Entry cur = store.get(pos);
                        if (cur == null || BlockEntityNbtIO.isPotentiallyIncompleteClientSnapshot(liveBe, cur.beNbt)) {
                            net.minecraft.nbt.NbtCompound serverNbt = BlockEntityNbtIO.capture(world, liveBe);
                            if (serverNbt != null) {
                                net.minecraft.block.BlockState st = (cur != null && cur.state != null)
                                        ? cur.state : world.getBlockState(pos);
                                BlockStore.Entry authoritative = new BlockStore.Entry(st, serverNbt.copy());
                                store.add(pos, authoritative);
                                BlockStore.Entry persistentCur = container.getBlockStore().get(pos);
                                if (persistentCur == null || BlockEntityNbtIO.isPotentiallyIncompleteClientSnapshot(liveBe, persistentCur.beNbt)) {
                                    container.getBlockStore().add(pos, authoritative.copy());
                                }
                            }
                        }
                    }
                }
                boolean loaded = world != null
                        ? world.getChunkManager().isChunkLoaded(pos.getX() >> 4, pos.getZ() >> 4)
                        : testAccess.isChunkLoaded(levelKey, pos.getX() >> 4, pos.getZ() >> 4);
                if (loaded) {
                    if (world != null) {
                        net.minecraft.block.BlockState worldState = world.getBlockState(pos);
                        // DIR-040-02: temporary seasonal snow sitting on air must not be mistaken for a shown container block.
                        if (!worldState.isAir()
                                && !com.director.season.SeasonComposition.isTemporarySeasonSnowOnAir(pos, worldState)) {
                            shown.add(pos.asLong());
                        }
                    } else {
                        String stateId = testAccess.getBlockStateId(levelKey, pos);
                        if (!testAccess.isAirStateId(stateId)) {
                            shown.add(pos.asLong());
                        }
                    }
                }
            }
            return used;
        }

        private boolean current() {
            return version == container.getGeometryRevision()
                    && sourceVersion == container.getBlockStore().getRevision();
        }

        boolean complete() { return !positions.hasNext() && current(); }
    }

    /** Compatibility hook: stopping the playhead does not stop pending world reconciliation. */
    public void pauseTimelineDriving() {}

    public void resumeTimelineDriving() {}

    /**
     * DIR-040-01 / DIR-040-02: called when Director closes to prevent queued timeline playback
     * visibility tasks from continuing to write blocks while/after season restore runs.
     * Safe to invoke from the client thread; clears submitted targets immediately and cancels
     * server-thread work on the server executor.
     */
    public void cancelTimelineWorkOnClose() {
        submittedTargets.clear();
        if (server == null) {
            timelineWork.clear();
            timelineVisibilityTargets.clear();
            preparations.clear();
            return;
        }
        runOnServer(() -> {
            submittedTargets.clear();
            timelineWork.clear();
            timelineVisibilityTargets.clear();
            preparations.clear();
        });
    }

    /**
     * 写入时间线可见性目标，等待 tick() 分帧追平。
     *
     * <p>【性能关键修复】：
     * <ol>
     *   <li>backfill 幂等保护：快照完整后不再重复 O(N) 扫描</li>
     *   <li>不做同步 kick：原 kickBudget 每次同步执行 1000 个 setBlockState + doLightUpdates，
     *       对大容器每帧阻塞服务端 30~100ms，直接导致 TPS/FPS 双降</li>
     *   <li>目标未变时 early-return：避免重复写入 map</li>
     * </ol>
     */
    private void enqueueTimelineVisibilityTarget(Container container, LongSet targetLongs) {
        UUID containerId = container.getId();
        cancelPendingTasks(containerId);
        LongSet shown = lastShownBlocks.computeIfAbsent(containerId, id -> new LongOpenHashSet());
        long nowNanos = System.nanoTime();
        firstTargetNanos.putIfAbsent(containerId, nowNanos);
        latestTargetNanos.put(containerId, nowNanos);
        timelineVisibilityTargets.put(containerId, targetLongs);
        // Retain the current scan's progress; new targets cancel obsolete retries immediately.
        timelineWork.computeIfAbsent(containerId, id -> new TimelineVisibilityWork(shown, targetLongs))
                .updateLatestTarget(targetLongs);
    }


    // =========================================================================
    // 内部：快照管理
    // =========================================================================

    /** Server thread only. A queued show must never resurrect a deleted block. */
    public boolean busyForWorldDelete(UUID id) {
        if (ProjectWorldHandoffCoordinator.isWorldMutationBlocked() || activeHandoffBatch != null) {
            return true;
        }
        return snapshots.containsKey(id) || submittedTargets.containsKey(id)
                || timelineWork.containsKey(id) || preparations.containsKey(id)
                || timelineVisibilityTargets.containsKey(id) || quarantined.containsKey(id)
                || pendingTasks.stream().anyMatch(task -> id.equals(task.containerId));
    }

    public boolean hasSnapshot(Container container) {
        return container != null && snapshots.containsKey(container.getId());
    }

    /**
     * DIR-048-06 / DIR-049-02: Ensure a <em>complete</em> durable runtime snapshot exists
     * before discarding {@link Container#getBlockStore()}. Non-empty is not enough —
     * every geometry coordinate must have a valid BlockState (and BE NBT when the source has it).
     */
    public boolean ensureReleaseSnapshot(Container container) {
        if (container == null) {
            return false;
        }
        if (container.getBlockCount() == 0) {
            return true;
        }
        if (hasSnapshot(container)) {
            BlockStore existing = snapshots.get(container.getId());
            if (existing != null) {
                backfillSnapshotIfNeeded(container, existing);
                if (isCompleteReleaseSnapshot(container, existing)) {
                    return true;
                }
            }
        }
        if (!createSnapshotFromBlockStore(container)) {
            return false;
        }
        return isCompleteReleaseSnapshot(container, snapshots.get(container.getId()));
    }

    /**
     * DIR-049-02: every geometry block must have a restoreable entry in {@code snapshot}.
     */
    public static boolean isCompleteReleaseSnapshot(Container container, BlockStore snapshot) {
        if (container == null || snapshot == null) {
            return false;
        }
        if (container.getBlockCount() == 0) {
            return true;
        }
        com.director.core.container.BlockStore source = container.getBlockStore();
        for (BlockPos pos : container.getBlocksView()) {
            if (pos == null) {
                continue;
            }
            BlockStore.Entry entry = snapshot.get(pos);
            if (entry == null || entry.state == null) {
                return false;
            }
            if (source != null) {
                BlockStore.Entry src = source.get(pos);
                if (src != null && src.beNbt != null && entry.beNbt == null) {
                    return false;
                }
            }
        }
        return true;
    }

    /**
     * DIR-049-04: after successful intake into a hidden container, enqueue hide via the
     * existing pendingTasks path. On submission failure, schedule one deferred retry that
     * re-resolves the live container (released / shown / deleted containers are skipped).
     * Does not roll back BlockStore snapshots.
     */
    public void requestHideAfterIntake(Container container) {
        if (container == null || !container.isHidden()
                || ProjectWorldHandoffCoordinator.isWorldMutationBlocked()) {
            return;
        }
        UUID id = container.getId();
        runOnServer(() -> {
            Container live = DirectorServices.get().containers().getContainer(id);
            if (!shouldRetryHideAfterIntake(live)) {
                return;
            }
            try {
                hideContainerOnServer(live);
            } catch (RuntimeException first) {
                LOGGER.warn("[Visibility] 收纳后隐藏提交失败，将重试一次 (容器 {}): {}",
                        live.getName(), first.getMessage());
                runOnServer(() -> {
                    Container again = DirectorServices.get().containers().getContainer(id);
                    if (!shouldRetryHideAfterIntake(again)) {
                        return;
                    }
                    try {
                        hideContainerOnServer(again);
                    } catch (RuntimeException retry) {
                        // DIR-050-03: no further scheduler. Keep BlockStore; user can re-hide/show.
                        LOGGER.warn("[Visibility] 收纳后隐藏重试仍失败，保留快照待手动恢复 (容器 {}): {}",
                                again.getName(), retry.getMessage());
                    }
                });
            }
        });
    }

    /** DIR-049-04: stale/released/visible containers must not continue hide work. */
    public static boolean shouldRetryHideAfterIntake(Container live) {
        return live != null && live.isHidden() && live.getBlockCount() > 0;
    }

    /**
     * 从容器持久化 blockStore 快速创建运行时快照（不扫描世界）。
     *
     * @return 是否成功且对当前几何完整
     */
    public boolean createSnapshotFromBlockStore(Container container) {
        if (container == null) return false;
        if (snapshots.containsKey(container.getId())) {
            BlockStore existing = snapshots.get(container.getId());
            backfillSnapshotIfNeeded(container, existing);
            return isCompleteReleaseSnapshot(container, existing);
        }

        com.director.core.container.BlockStore src = container.getBlockStore();
        if (src == null || src.isEmpty()) return false;

        BlockStore snapshot = new BlockStore();
        long version = container.getGeometryRevision();
        long sourceVersion = container.getBlockStore().getRevision();
        backfillSnapshotFromBlockStore(container, snapshot);
        if (!isCompleteReleaseSnapshot(container, snapshot)) {
            return false;
        }
        snapshots.put(container.getId(), snapshot);
        backfilledContainers.put(container.getId(), new BackfillState(
                version, sourceVersion, snapshot.getRevision()));

        if (LOGGER.isDebugEnabled()) {
            LOGGER.debug("[Visibility] 容器 {} 已从 blockStore 创建快照 (方块数: {})",
                    container.getName(), snapshot.size());
        }
        return true;
    }

    /**
     * Runs the symmetric geometry diff only when container geometry or snapshot data changed.
     *
     * @return whether a backfill pass was performed
     */
    private boolean backfillSnapshotIfNeeded(Container container, BlockStore snapshot) {
        UUID id = container.getId();
        BackfillState state = backfilledContainers.get(id);
        if (state != null && state.geometryRevision == container.getGeometryRevision()
                && state.sourceRevision == container.getBlockStore().getRevision()
                && state.snapshotRevision == snapshot.getRevision()) {
            return false;
        }
        long version = container.getGeometryRevision();
        long sourceVersion = container.getBlockStore().getRevision();
        backfillSnapshotFromBlockStore(container, snapshot);
        backfilledContainers.put(id, new BackfillState(
                version, sourceVersion, snapshot.getRevision()));
        return true;
    }

    /**
     * Symmetric diff between the runtime snapshot and the container's current geometry.
     * Stale snapshot entries are removed even when the persistent source is empty.
     */
    private Set<BlockPos> backfillSnapshotFromBlockStore(Container container, BlockStore snapshot) {
        if (container == null || snapshot == null) return Set.of();
        Set<BlockPos> geometry = new HashSet<>(container.getBlocksView());
        int removed = 0;
        for (BlockPos pos : new ArrayList<>(snapshot.positions())) {
            if (pos != null && geometry.contains(pos)) continue;
            snapshot.remove(pos);
            removed++;
        }

        int added = 0;
        com.director.core.container.BlockStore source = container.getBlockStore();
        if (source != null) {
            for (BlockPos pos : geometry) {
                if (pos == null) continue;
                BlockStore.Entry existing = snapshot.get(pos);
                if (existing != null && existing.state != null) continue;
                BlockStore.Entry value = source.get(pos);
                if (value == null || value.state == null) continue;
                snapshot.add(pos, value.copy());
                added++;
            }
        }
        if ((added > 0 || removed > 0) && LOGGER.isDebugEnabled()) {
            LOGGER.debug("[Visibility] 容器 {} 快照几何同步: 补充={} 删除={} 总数={}",
                    container.getName(), added, removed, snapshot.size());
        }
        return geometry;
    }

    public boolean isHidden(UUID containerId) {
        return snapshots.containsKey(containerId);
    }

    public void clearAll() {
        activeProjectEpoch++;
        activeHandoffBatch = null;
        clearActiveProjectStateLocked();
        lightingWorlds.clear();
        perfAttempts = perfWrites = perfTicks = perfLightingSchedules = 0;
        perfAcceptedTargets = perfReusedTargets = 0;
        perfTransientWaits = perfPermanentFailures = perfRetriesExhausted = 0;
        perfMissingSnapshots = perfMissingWorlds = 0;
        tickSequence = 0;
        perfMaxTickMs = 0;
        lastPerfLogNanos = 0;
        ContainerVisibilityFeedback.reset();
        LOGGER.debug("[ContainerVisibilityService] 清除所有快照");
    }

    private void clearActiveProjectStateLocked() {
        pendingTasks.clear();
        snapshots.clear();
        lastShownBlocks.clear();
        timelineVisibilityTargets.clear();
        timelineWork.clear();
        timelineWorkContainers.clear();
        submittedTargets.clear();
        lastAcceptedBlocks.clear();
        preparations.clear();
        preparedForTimeline.clear();
        quarantined.clear();
        firstTargetNanos.clear();
        latestTargetNanos.clear();
        backfilledContainers.clear();
    }

    /**
     * Phase 2.7.4.2-C.1: 提交与新工程完全隔离的旧工程恢复批次（替代旧的直接 showContainer 路径）。
     *
     * <p>立即递增 {@code activeProjectEpoch} 并清空 {@code submittedTargets}，使所有在交接前排队的
     * 旧工程 {@code server.execute} 回调全部失效；随后在服务端静默停止旧工程任务，深拷贝运行时快照与
     * 持久化快照合成独立不可变恢复批次，并按既有分帧预算逐批恢复。</p>
     */
    public ProjectLoadTransaction.WorldRestoreSubmission submitHandoffRestoreBatch(
            long handoffId,
            String sessionToken,
            List<HandoffContainerDescriptor> descriptors,
            boolean includeManuallyHidden) {
        final long capturedWorldGen = WorldPlaySession.currentGeneration();
        activeProjectEpoch++;
        submittedTargets.clear();
        ProjectWorldHandoffCoordinator.markQuiescing(handoffId);

        List<HandoffContainerDescriptor> safeDescriptors = descriptors != null ? descriptors : List.of();
        if (server == null && worldBlockAccessForTesting == null) {
            boolean needsRestore = false;
            for (HandoffContainerDescriptor desc : safeDescriptors) {
                if (desc == null) continue;
                boolean hasSnap = snapshots.containsKey(desc.containerId());
                if (includeManuallyHidden ? (desc.hidden() || hasSnap) : (hasSnap && !desc.hidden())) {
                    needsRestore = true;
                    break;
                }
            }
            if (!needsRestore && includeManuallyHidden && !snapshots.isEmpty()) {
                needsRestore = true;
            }
            if (needsRestore) {
                ProjectWorldHandoffCoordinator.markDegraded(
                        handoffId,
                        "服务端不可用，无法执行旧工程世界方块恢复",
                        safeDescriptors);
                return new ProjectLoadTransaction.WorldRestoreSubmission(
                        ProjectLoadTransaction.WorldRestoreStatus.FAILED, 0);
            }
            clearActiveProjectStateLocked();
            ProjectWorldHandoffCoordinator.completeHandoff(handoffId);
            return new ProjectLoadTransaction.WorldRestoreSubmission(
                    ProjectLoadTransaction.WorldRestoreStatus.NONE, 0);
        }

        final java.util.concurrent.atomic.AtomicInteger estimatedCount = new java.util.concurrent.atomic.AtomicInteger(0);
        for (HandoffContainerDescriptor desc : safeDescriptors) {
            if (desc == null) continue;
            boolean hasSnap = snapshots.containsKey(desc.containerId());
            if (includeManuallyHidden ? (desc.hidden() || hasSnap) : (hasSnap && !desc.hidden())) {
                estimatedCount.incrementAndGet();
            }
        }
        try {
            runHandoffOnServer(() -> beginHandoffDrainOnServer(
                    handoffId, capturedWorldGen, sessionToken, safeDescriptors, includeManuallyHidden));
        } catch (RuntimeException e) {
            LOGGER.error("[Visibility] 提交旧工程交接恢复批次失败: {}", e.getMessage(), e);
            ProjectWorldHandoffCoordinator.markDegraded(
                    handoffId,
                    "提交旧工程恢复任务失败：" + e.getMessage(),
                    safeDescriptors);
            return new ProjectLoadTransaction.WorldRestoreSubmission(
                    ProjectLoadTransaction.WorldRestoreStatus.FAILED, 0);
        }

        // 若测试或同步服务端线程已立即完成，返回实际状态
        var currentSnap = ProjectWorldHandoffCoordinator.currentStatusSnapshot();
        if (currentSnap.state() == ProjectWorldHandoffCoordinator.State.WORLD_RESTORE_DEGRADED) {
            return new ProjectLoadTransaction.WorldRestoreSubmission(
                    ProjectLoadTransaction.WorldRestoreStatus.FAILED, 0);
        }
        if (currentSnap.state() == ProjectWorldHandoffCoordinator.State.ACTIVE) {
            return new ProjectLoadTransaction.WorldRestoreSubmission(
                    ProjectLoadTransaction.WorldRestoreStatus.NONE, 0);
        }
        int count = Math.max(estimatedCount.get(), currentSnap.totalContainers());
        return new ProjectLoadTransaction.WorldRestoreSubmission(
                ProjectLoadTransaction.WorldRestoreStatus.SUBMITTED, count);
    }

    private void beginHandoffDrainOnServer(
            long handoffId,
            long capturedWorldGen,
            String sessionToken,
            List<HandoffContainerDescriptor> descriptors,
            boolean includeManuallyHidden) {
        if (!ProjectWorldHandoffCoordinator.isHandoffOwnerValid(handoffId, capturedWorldGen, sessionToken)) {
            LOGGER.info("[Visibility] 丢弃已过期的工程交接恢复请求: handoffId={}", handoffId);
            return;
        }

        List<HandoffRestoreItem> items = new ArrayList<>();
        Set<UUID> handledIds = new HashSet<>();

        for (HandoffContainerDescriptor desc : descriptors) {
            if (desc == null || desc.containerId() == null) continue;
            UUID id = desc.containerId();
            handledIds.add(id);

            BlockStore runtimeSnapshot = snapshots.get(id);
            boolean hasRuntimeActivity = runtimeSnapshot != null
                    || timelineWork.containsKey(id)
                    || pendingTasks.stream().anyMatch(t -> id.equals(t.containerId));
            boolean shouldRestore = includeManuallyHidden
                    ? (desc.hidden() || hasRuntimeActivity)
                    : (hasRuntimeActivity && !desc.hidden());
            if (!shouldRestore) {
                continue;
            }

            BlockStore merged = deepCopyBlockStore(runtimeSnapshot);
            if (desc.persistentBlockStoreCopy() != null) {
                for (BlockPos pos : desc.persistentBlockStoreCopy().positions()) {
                    if (pos == null || merged.contains(pos)) continue;
                    BlockStore.Entry entry = desc.persistentBlockStoreCopy().get(pos);
                    if (entry != null && (entry.state != null || extractTestStateId(entry) != null)) {
                        merged.add(pos.toImmutable(), entry.copy());
                    }
                }
            }
            List<BlockPos> restorePositions = new ArrayList<>();
            Set<BlockPos> seenPos = new LinkedHashSet<>();
            for (BlockPos pos : merged.positions()) {
                if (pos != null && seenPos.add(pos.toImmutable())) {
                    restorePositions.add(pos.toImmutable());
                }
            }
            if (restorePositions.isEmpty() && !desc.blockPositions().isEmpty()) {
                // 没有快照内容却要求恢复：记录为永久失败项，绝不静默成功
                items.add(new HandoffRestoreItem(
                        id, desc.containerName(), desc.levelKey(), merged, List.of(),
                        "容器 '" + desc.containerName() + "' 缺少可恢复方块快照"));
            } else if (!restorePositions.isEmpty()) {
                items.add(new HandoffRestoreItem(
                        id, desc.containerName(), desc.levelKey(), merged, List.copyOf(restorePositions), null));
            }
        }

        // 兜底：若存在未出现在 descriptors 中、但运行时快照仍有残留的旧容器（例如已被移除但未恢复）
        if (includeManuallyHidden) {
            for (var entry : snapshots.entrySet()) {
                UUID id = entry.getKey();
                if (handledIds.contains(id) || entry.getValue() == null || entry.getValue().isEmpty()) {
                    continue;
                }
                // 尝试从 pendingTasks 中找 levelKey（若找不到，则标记降级而非静默忽略）
                RegistryKey<World> levelKey = null;
                String name = id.toString();
                for (VisibilityTask task : pendingTasks) {
                    if (id.equals(task.containerId)) {
                        levelKey = task.container.getLevelKey();
                        name = task.containerName;
                        break;
                    }
                }
                BlockStore copy = deepCopyBlockStore(entry.getValue());
                List<BlockPos> posList = new ArrayList<>(copy.positions());
                items.add(new HandoffRestoreItem(id, name, levelKey, copy, List.copyOf(posList),
                        levelKey == null ? "残留快照缺少世界绑定信息" : null));
            }
        }

        // 彻底清空旧工程在 VisibilityService 中的所有 UUID 键控运行态，确保新工程零污染
        clearActiveProjectStateLocked();
        ContainerVisibilityFeedback.reset();

        if (items.isEmpty()) {
            activeHandoffBatch = null;
            ProjectWorldHandoffCoordinator.completeHandoff(handoffId);
            invalidateBlockControllerAfterHandoff();
            return;
        }

        HandoffRestoreBatch batch = new HandoffRestoreBatch(handoffId, capturedWorldGen, sessionToken, items);
        activeHandoffBatch = batch;
        ProjectWorldHandoffCoordinator.beginDraining(handoffId, items.size(), batch.totalBlocks);
    }

    private void processHandoffBatch(HandoffRestoreBatch batch, int budget, long deadline) {
        if (!ProjectWorldHandoffCoordinator.isHandoffOwnerValid(
                batch.handoffId, batch.worldSessionGen, batch.sessionToken)) {
            LOGGER.info("[Visibility] 交接批次因世界会话变更而失效丢弃: handoffId={}", batch.handoffId);
            activeHandoffBatch = null;
            return;
        }

        batch.process(budget, deadline);
        ProjectWorldHandoffCoordinator.updateDrainProgress(
                batch.handoffId,
                batch.completedBlocks(),
                batch.remainingBlocks(),
                batch.waitingForChunksBlocks(),
                batch.permanentFailures());

        if (batch.isComplete()) {
            if (batch.permanentFailures() > 0) {
                activeHandoffBatch = null;
                ProjectWorldHandoffCoordinator.markDegraded(
                        batch.handoffId,
                        batch.failureSummary(),
                        batch.captureUncompletedSnapshot());
                return;
            }
            // R1-A: 绝不将 save(false) 返回等同于区块 IO 完成；必须通过异步 IO barrier（StorageIoWorker.completeAll）确认后才允许清理恢复日志
            if (batch.chunkIoBarrierFuture == null) {
                batch.chunkIoBarrierFuture = submitChunkIoBarrier(batch);
                if (!batch.chunkIoBarrierFuture.isDone()) {
                    ProjectWorldHandoffCoordinator.markAwaitingChunkPersistence(batch.handoffId, batch.conflictSkipped());
                    if (!batch.persistedAwaitingChunkState) {
                        batch.persistedAwaitingChunkState = true;
                        persistAwaitingChunkJournalState(batch);
                    }
                    return;
                }
            }
            if (!batch.chunkIoBarrierFuture.isDone()) {
                ProjectWorldHandoffCoordinator.markAwaitingChunkPersistence(batch.handoffId, batch.conflictSkipped());
                return;
            }
            if (batch.chunkIoBarrierFuture.isCompletedExceptionally()) {
                String ioErr = "区块持久化 IO 屏障失败";
                try {
                    batch.chunkIoBarrierFuture.join();
                } catch (Throwable t) {
                    Throwable cause = t.getCause() != null ? t.getCause() : t;
                    ioErr = "区块持久化失败（已保留恢复日志）：" + (cause.getMessage() != null ? cause.getMessage() : cause.getClass().getSimpleName());
                }
                activeHandoffBatch = null;
                ProjectWorldHandoffCoordinator.markDegraded(
                        batch.handoffId,
                        ioErr,
                        batch.captureUncompletedSnapshot());
                return;
            }
            // 兼容旧版 BooleanSupplier 测试钩子（C2-T15）
            var legacyVerifier = chunkPersistenceVerifierForTesting;
            if (legacyVerifier != null && !legacyVerifier.getAsBoolean()) {
                ProjectWorldHandoffCoordinator.markAwaitingChunkPersistence(batch.handoffId, batch.conflictSkipped());
                if (!batch.persistedAwaitingChunkState) {
                    batch.persistedAwaitingChunkState = true;
                    persistAwaitingChunkJournalState(batch);
                }
                return;
            }
            activeHandoffBatch = null;
            ProjectWorldHandoffCoordinator.completeHandoff(
                    batch.handoffId, true, batch.conflictSkipped(), batch.conflictSummary());
            invalidateBlockControllerAfterHandoff();
        }
    }

    private java.util.concurrent.CompletableFuture<Void> submitChunkIoBarrier(HandoffRestoreBatch batch) {
        Set<RegistryKey<World>> touchedWorlds = new HashSet<>();
        for (HandoffRestoreItem item : batch.items) {
            if (item.levelKey != null) {
                touchedWorlds.add(item.levelKey);
            }
        }
        var testFactory = chunkIoBarrierFactoryForTesting;
        if (testFactory != null) {
            return testFactory.apply(touchedWorlds);
        }
        if (server == null) {
            return java.util.concurrent.CompletableFuture.completedFuture(null);
        }
        List<java.util.concurrent.CompletableFuture<Void>> futures = new ArrayList<>();
        for (RegistryKey<World> key : touchedWorlds) {
            ServerWorld w = server.getWorld(key);
            if (w == null) {
                continue;
            }
            try {
                // 1) 将脏区块序列化并提交至 StorageIoWorker 队列（非阻塞）
                w.getChunkManager().save(false);
                // 2) 通过 StorageIoWorker.completeAll(true) 获取异步区域文件落盘完成屏障（不阻塞服务端/客户端线程）
                var worker = w.getChunkManager().chunkLoadingManager.getWorker();
                if (worker instanceof net.minecraft.world.storage.StorageIoWorker ioWorker) {
                    futures.add(ioWorker.completeAll(true));
                } else {
                    return java.util.concurrent.CompletableFuture.failedFuture(
                            new IllegalStateException("区块存储实现不支持 StorageIoWorker 异步持久化屏障，保守保留恢复日志"));
                }
            } catch (Exception e) {
                LOGGER.warn("[Visibility] 提交区块持久化 IO 屏障失败（保守保留恢复日志）{}: {}", key.getValue(), e.getMessage());
                return java.util.concurrent.CompletableFuture.failedFuture(e);
            }
        }
        return futures.isEmpty()
                ? java.util.concurrent.CompletableFuture.completedFuture(null)
                : java.util.concurrent.CompletableFuture.allOf(futures.toArray(new java.util.concurrent.CompletableFuture[0]));
    }

    private void persistAwaitingChunkJournalState(HandoffRestoreBatch batch) {
        java.nio.file.Path journalDir = ProjectWorldHandoffCoordinator.activeJournalDir();
        String batchId = ProjectWorldHandoffCoordinator.activeRestoreBatchId();
        if (journalDir == null || batchId == null) {
            return;
        }
        try {
            var loaded = com.director.persistence.WorldRestoreJournal.load(journalDir);
            if (loaded.status() == com.director.persistence.WorldRestoreJournal.LoadStatus.LOADED
                    && batchId.equals(loaded.record().restoreBatchId())) {
                com.director.persistence.WorldRestoreJournal.save(journalDir, loaded.record().withState(
                        com.director.persistence.WorldRestoreJournal.JournalState.AWAITING_CHUNK_PERSISTENCE,
                        batch.completedBlocks(),
                        loaded.record().retryCount(),
                        null));
            }
        } catch (Exception e) {
            LOGGER.warn("[Visibility] 更新恢复日志 AWAITING_CHUNK_PERSISTENCE 状态失败: {}", e.getMessage());
        }
    }

    private void flushLightingWorlds() {
        for (var world : lightingWorlds) {
            world.getChunkManager().getLightingProvider().tick();
        }
        lightingWorlds.clear();
    }

    private static void invalidateBlockControllerAfterHandoff() {
        try {
            com.director.timeline.playback.block.TimelineClipBlockController.getInstance().invalidateState();
        } catch (Throwable ignored) {
        }
    }

    // =========================================================================
    // 内部：时间线 apply 逻辑（tick() 调用）
    // =========================================================================

    private TimelineVisibilityWork.ApplyResult timelineHideAt(ServerWorld world, BlockStore store, BlockPos pos,
                                   LongOpenHashSet affectedChunks) {
        return hideBlockAt(world, store, pos, affectedChunks);
    }

    private TimelineVisibilityWork.ApplyResult timelineShowAt(ServerWorld world, BlockStore store, BlockPos pos,
                                   LongOpenHashSet affectedChunks) {
        int cx = pos.getX() >> 4, cz = pos.getZ() >> 4;
        if (!world.getChunkManager().isChunkLoaded(cx, cz)) return TimelineVisibilityWork.ApplyResult.WAITING;
        BlockStore.Entry entry = sanitizeSeasonOverlayEntry(store, pos);
        if (entry == null || entry.state == null) {
            LOGGER.warn("[Visibility] Timeline-show snapshot entry is missing/invalid at {}", pos);
            return TimelineVisibilityWork.ApplyResult.FAILED;
        }
        return restoreBlockEntry(world, store, pos, entry, affectedChunks);
    }

    /**
     * DIR-037-03 / DIR-040-02: strip season-owned temporary ice and season-overlay snow from
     * runtime snapshots before restore. Never overwrites natural/user snow baselines.
     */
    private BlockStore.Entry sanitizeSeasonOverlayEntry(BlockStore store, BlockPos pos) {
        BlockStore.Entry entry = store.get(pos);
        if (entry == null || entry.state == null) {
            return entry;
        }
        net.minecraft.block.BlockState state = entry.state;
        if (state.isOf(Blocks.ICE) && com.director.season.SeasonComposition.ownsIce(pos)) {
            net.minecraft.block.BlockState base = com.director.season.SeasonComposition.baseStateForCapture(
                    null, pos, state, null, com.director.season.SeasonComposition.Side.SERVER);
            BlockStore.Entry cleaned = new BlockStore.Entry(base, null);
            store.add(pos, cleaned);
            return cleaned;
        }
        return entry;
    }


    // =========================================================================
    // 内部：pendingTasks 管理
    // =========================================================================

    private void enqueueOrRun(VisibilityTask task) {
        if (task == null || task.isComplete()) return;
        cancelPendingTasks(task.containerId);
        timelineWork.remove(task.containerId);
        timelineVisibilityTargets.remove(task.containerId);
        submittedTargets.remove(task.containerId);
        lastAcceptedBlocks.remove(task.containerId);
        preparations.remove(task.containerId);
        preparedForTimeline.remove(task.containerId);
        quarantined.remove(task.containerId);
        int blockCount = task.remaining();
        ContainerVisibilityFeedback.onTaskQueued(task.containerId, task.containerName, task.actionLabel, blockCount);
        pendingTasks.addLast(task);
        if (LOGGER.isDebugEnabled()) {
            LOGGER.debug("[Visibility] 容器 {} 的 {} 操作已入队: {} 个方块",
                    task.containerName, task.actionLabel, blockCount);
        }
    }

    /**
     * 取消该容器所有待处理的整体操作任务（hideContainer/showContainer 级别）。
     *
     * <p>【修复】不再清除 backfilledContainers，快照内容未变，无需重复 backfill。
     * 也不清除 timelineVisibilityTargets，避免中断 tick() 的分帧追平。
     */
    private void cancelPendingTasks(UUID containerId) {
        if (containerId == null || pendingTasks.isEmpty()) return;
        boolean removed = pendingTasks.removeIf(task -> containerId.equals(task.containerId));
        if (removed) {
            ContainerVisibilityFeedback.resetFor(containerId);
        }
    }

    private VisibilityTask createHideTask(Container c, ServerWorld w, BlockStore s, List<BlockPos> pos) {
        return new VisibilityTask(c, w, s, pos, TaskKind.HIDE, "隐藏");
    }

    private VisibilityTask createShowTask(Container c, ServerWorld w, BlockStore s, List<BlockPos> pos) {
        return new VisibilityTask(c, w, s, pos, TaskKind.SHOW, "显示");
    }

    private VisibilityTask createRestoreTask(Container c, ServerWorld w, BlockStore s, List<BlockPos> pos) {
        return new VisibilityTask(c, w, s, pos, TaskKind.RESTORE, "释放");
    }

    // =========================================================================
    // 内部：方块操作工具
    // =========================================================================

    private int getBlocksPerTickBudget() {
        Integer override = blockBudgetOverrideForTesting;
        if (override != null) {
            return Math.max(1, override);
        }
        int base;
        try {
            base = Math.max(1, com.director.config.DirectorConfig.getConfig().performance.containerWorldBlocksPerTick);
        } catch (Exception ignored) {
            base = 3000;
        }
        return Math.clamp((long) base * TimelinePlacementBudget.getVisibilityTickMultiplier(), 1, Integer.MAX_VALUE);
    }

    private static long chunkKey(int cx, int cz) {
        return (((long) cx) << 32) ^ (cz & 0xffffffffL);
    }

    private static void trackAffectedChunk(LongOpenHashSet set, int cx, int cz) {
        if (set != null) set.add(chunkKey(cx, cz));
    }

    private void flushLightingForChunks(ServerWorld world, LongOpenHashSet affectedChunks) {
        if (world != null && affectedChunks != null && !affectedChunks.isEmpty()) lightingWorlds.add(world);
    }

    private TimelineVisibilityWork.ApplyResult hideBlockAt(ServerWorld world, BlockStore store, BlockPos pos,
                                   LongOpenHashSet affectedChunks) {
        if (world == null || store == null || pos == null) {
            return TimelineVisibilityWork.ApplyResult.FAILED;
        }
        int cx = pos.getX() >> 4, cz = pos.getZ() >> 4;
        if (!world.getChunkManager().isChunkLoaded(cx, cz)) {
            return TimelineVisibilityWork.ApplyResult.WAITING;
        }
        try {
            net.minecraft.block.BlockState current = world.getBlockState(pos);
            BlockStore.Entry entry = store.get(pos);
            net.minecraft.block.entity.BlockEntity liveBe = current.hasBlockEntity() ? world.getBlockEntity(pos) : null;
            // C.2-F / R1-E1 / R1-E2: 客户端捕获的空 {} 或缺少库存的不完整 NBT 不得阻断服务端权威捕获
            if (entry == null || entry.state == null
                    || (current.hasBlockEntity() && BlockEntityNbtIO.isPotentiallyIncompleteClientSnapshot(liveBe, entry.beNbt))) {
                store.capture(world, pos);
                entry = store.get(pos);
            }
            // R1-E3 / F02: 若权威 BlockEntity NBT 捕获失败（仍为 null 或仍为不完整客户端快照），绝不删除真实方块！
            if (entry == null || entry.state == null
                    || (current.hasBlockEntity() && (entry.beNbt == null
                    || BlockEntityNbtIO.isPotentiallyIncompleteClientSnapshot(liveBe, entry.beNbt)))) {
                LOGGER.warn("[Visibility] Refusing to hide block without a complete snapshot at {}", pos);
                return TimelineVisibilityWork.ApplyResult.FAILED;
            }
            if (current.isAir()) {
                return TimelineVisibilityWork.ApplyResult.SUCCESS;
            }
            if (world.setBlockState(pos, Blocks.AIR.getDefaultState(), ContainerBlockUpdateFlags.BATCH)) {
                tickWrites++;
                com.director.season.SeasonComposition.notifyBaseBlockCommitted(
                        pos, null, com.director.season.SeasonComposition.Side.SERVER,
                        current, Blocks.AIR.getDefaultState());
            }
        } catch (Exception e) {
            LOGGER.warn("[Visibility] Failed to hide block at {}: {}", pos, e.toString());
            return TimelineVisibilityWork.ApplyResult.RETRY;
        }
        if (!world.getBlockState(pos).isAir()) {
            LOGGER.warn("[Visibility] Hide did not materialize at {}", pos);
            return TimelineVisibilityWork.ApplyResult.RETRY;
        }
        trackAffectedChunk(affectedChunks, cx, cz);
        return TimelineVisibilityWork.ApplyResult.SUCCESS;
    }

    private TimelineVisibilityWork.ApplyResult restoreBlockEntry(ServerWorld world, BlockStore store, BlockPos pos,
                                   BlockStore.Entry entry, LongOpenHashSet affectedChunks) {
        if (world == null || pos == null || entry == null || entry.state == null) {
            return TimelineVisibilityWork.ApplyResult.FAILED;
        }
        int cx = pos.getX() >> 4, cz = pos.getZ() >> 4;
        if (!world.getChunkManager().isChunkLoaded(cx, cz)) {
            return TimelineVisibilityWork.ApplyResult.WAITING;
        }

        boolean changed = false;
        boolean restoredNbt = false;
        try {
            net.minecraft.block.BlockState current = world.getBlockState(pos);
            // DIR-039-01: reject only season-overlay provenance — never blanket-ban natural/user snow.
            // After melt, sessionSeasonPlaced / overlay provenance still allow clearing ServerWorld
            // leftovers so container regions can finish melting (DIR-038 regression).
            if (entry.state.isOf(Blocks.SNOW)
                    && com.director.season.SeasonComposition.rejectSnowAsContainerBase(pos, entry.state)) {
                var snow = com.director.season.SeasonSnowManager.get();
                net.minecraft.block.BlockState baseline = snow.sessionOriginalState(pos);
                net.minecraft.block.BlockState storeBase;
                if (baseline != null && baseline.isOf(Blocks.SNOW)) {
                    storeBase = baseline; // natural/user baseline — keep in store, do not wipe
                } else if (baseline != null && !baseline.isAir()) {
                    storeBase = baseline;
                } else {
                    storeBase = Blocks.AIR.getDefaultState();
                }
                boolean mayClear = current.isOf(Blocks.SNOW) && snow.mayClearSeasonLeftoverSnow(pos);
                if (mayClear) {
                    // Restore season baseline (AIR / solid / natural snow layers) — not contaminated store snow.
                    net.minecraft.block.BlockState restore = (baseline != null && !baseline.isAir())
                            ? baseline : Blocks.AIR.getDefaultState();
                    changed = world.setBlockState(pos, restore, ContainerBlockUpdateFlags.BATCH);
                    if (changed) {
                        tickWrites++;
                        com.director.season.SeasonComposition.notifyBaseBlockCommitted(
                                pos, null, com.director.season.SeasonComposition.Side.SERVER, current, restore);
                    }
                }
                if (store != null) {
                    if (!mayClear && !current.isAir() && !current.isOf(Blocks.SNOW)) {
                        store.add(pos, new BlockStore.Entry(current, null));
                    } else {
                        // Keep natural-snow baseline in the store; replace air-overlay contamination with AIR.
                        store.add(pos, new BlockStore.Entry(storeBase, null));
                    }
                }
                trackAffectedChunk(affectedChunks, cx, cz);
                return TimelineVisibilityWork.ApplyResult.SUCCESS;
            }
            // DIR-037-02: season-owned overlays must not force container rewrite loops.
            boolean stateMatches = com.director.season.SeasonComposition.baseSatisfied(pos, entry.state, current);
            net.minecraft.block.entity.BlockEntity existing = entry.beNbt == null ? null : world.getBlockEntity(pos);
            if (!stateMatches || entry.beNbt != null && existing == null) {
                if (stateMatches && !world.setBlockState(pos, Blocks.AIR.getDefaultState(),
                        ContainerBlockUpdateFlags.BATCH)) {
                    LOGGER.warn("[Visibility] Could not replace block with missing block entity at {}", pos);
                    return TimelineVisibilityWork.ApplyResult.RETRY;
                }
                // Building base always wins over temporary season overlays at this cell.
                changed = world.setBlockState(pos, entry.state, ContainerBlockUpdateFlags.BATCH);
                if (changed) tickWrites++;
                com.director.season.SeasonComposition.notifyBaseBlockCommitted(
                        pos, null, com.director.season.SeasonComposition.Side.SERVER, current, entry.state);
            }
            net.minecraft.block.BlockState after = world.getBlockState(pos);
            if (!com.director.season.SeasonComposition.baseSatisfied(pos, entry.state, after)
                    && !after.equals(entry.state)) {
                LOGGER.warn("[Visibility] Restore did not materialize at {}", pos);
                return TimelineVisibilityWork.ApplyResult.RETRY;
            }

            if (entry.beNbt != null) {
                net.minecraft.block.entity.BlockEntity be = world.getBlockEntity(pos);
                if (be == null) {
                    LOGGER.warn("[Visibility] Snapshot block entity is missing at {}", pos);
                    return TimelineVisibilityWork.ApplyResult.RETRY;
                }
                if (!BlockEntityNbtIO.matches(world, be, entry.beNbt)) {
                    if (!BlockEntityNbtIO.restore(be, entry.beNbt.copy(), world.getRegistryManager())) {
                        LOGGER.warn("[Visibility] Snapshot block entity NBT is invalid at {}", pos);
                        return TimelineVisibilityWork.ApplyResult.FAILED;
                    }
                    world.markDirty(pos);
                    world.updateListeners(pos, after, after, net.minecraft.block.Block.NOTIFY_LISTENERS);
                    restoredNbt = true;
                }
                if (!BlockEntityNbtIO.matches(world, be, entry.beNbt)) {
                    LOGGER.warn("[Visibility] Restored block entity data does not match snapshot at {}", pos);
                    return TimelineVisibilityWork.ApplyResult.FAILED;
                }
            }
        } catch (Exception e) {
            LOGGER.warn("[Visibility] Failed to restore block at {} to {}: {}",
                    pos, entry.state, e.toString());
            return TimelineVisibilityWork.ApplyResult.RETRY;
        }
        if (changed || restoredNbt) trackAffectedChunk(affectedChunks, cx, cz);
        return TimelineVisibilityWork.ApplyResult.SUCCESS;
    }

    // =========================================================================
    // VisibilityTask
    // =========================================================================

    class VisibilityTask {
        final UUID containerId;
        final String containerName;
        final String actionLabel;
        private final Container container;
        private final ServerWorld world;
        private final BlockStore store;
        private final BlockStore fallbackStore;
        private final List<BlockPos> positions;
        private final TaskKind kind;
        private final LongSet shown;
        private final LongOpenHashSet affectedChunks = new LongOpenHashSet();
        private final Deque<BlockPos> retries = new ArrayDeque<>();
        private final Deque<BlockPos> waitingForChunks = new ArrayDeque<>();
        private final Map<Long, Integer> transientAttempts = new HashMap<>();
        private int index = 0;
        private long nextChunkPollTick;
        private int changed = 0;
        private int permanentFailures;

        VisibilityTask(Container container, ServerWorld world, BlockStore store,
                       List<BlockPos> positions, TaskKind kind, String actionLabel) {
            this.containerId = container.getId();
            this.containerName = container.getName();
            this.container = container;
            this.world = world;
            this.store = store;
            this.fallbackStore = container.getBlockStore();
            this.positions = positions != null ? positions : Collections.emptyList();
            this.kind = kind;
            this.actionLabel = actionLabel;
            this.shown = lastShownBlocks.get(containerId);
        }

        int process(int budget, long deadline) {
            int processed = 0;
            int pendingRetries = retries.size();
            while (processed < budget && pendingRetries-- > 0 && System.nanoTime() < deadline
                    && !ProjectWorldHandoffCoordinator.isWorldMutationBlocked()) {
                BlockPos pos = retries.removeFirst();
                processed++;
                applyOne(pos);
            }
            while (processed < budget && index < positions.size() && System.nanoTime() < deadline
                    && !ProjectWorldHandoffCoordinator.isWorldMutationBlocked()) {
                BlockPos pos = positions.get(index++);
                processed++;
                if (pos != null) applyOne(pos);
            }
            if (processed < budget && tickSequence >= nextChunkPollTick
                    && !ProjectWorldHandoffCoordinator.isWorldMutationBlocked()) {
                int pendingWaits = waitingForChunks.size();
                while (processed < budget && pendingWaits-- > 0 && System.nanoTime() < deadline
                        && !ProjectWorldHandoffCoordinator.isWorldMutationBlocked()) {
                    BlockPos pos = waitingForChunks.removeFirst();
                    processed++;
                    applyOne(pos);
                }
                nextChunkPollTick = tickSequence + 20;
            }
            return processed;
        }

        private void applyOne(BlockPos pos) {
            TimelineVisibilityWork.ApplyResult result;
            switch (kind) {
                case HIDE -> result = hideOne(pos);
                case SHOW -> result = showOne(pos);
                case RESTORE -> result = restoreOne(pos);
                default -> throw new IllegalStateException("Unknown visibility task: " + kind);
            }
            if (result == TimelineVisibilityWork.ApplyResult.SUCCESS) {
                transientAttempts.remove(pos.asLong());
                changed++;
                return;
            }
            if (result == TimelineVisibilityWork.ApplyResult.FAILED) {
                transientAttempts.remove(pos.asLong());
                permanentFailures++;
                return;
            }
            if (result == TimelineVisibilityWork.ApplyResult.WAITING) {
                transientAttempts.remove(pos.asLong());
                waitingForChunks.addLast(pos);
                return;
            }
            int attempts = transientAttempts.merge(pos.asLong(), 1, Integer::sum);
            if (attempts >= TimelineVisibilityWork.MAX_TRANSIENT_ATTEMPTS) {
                transientAttempts.remove(pos.asLong());
                permanentFailures++;
                LOGGER.warn("[Visibility] {} retries exhausted for container {} at {}",
                        actionLabel, containerName, pos);
            } else {
                retries.addLast(pos);
            }
        }

        boolean isForCurrentServerWorld() {
            RegistryKey<World> worldKey = container.getLevelKey();
            WorldBlockAccess testAccess = worldBlockAccessForTesting;
            if (testAccess != null) {
                return worldKey != null && testAccess.hasWorld(worldKey);
            }
            return worldKey != null && server != null && server.getWorld(worldKey) == world;
        }

        private TimelineVisibilityWork.ApplyResult hideOne(BlockPos pos) {
            WorldBlockAccess testAccess = worldBlockAccessForTesting;
            if (testAccess != null) {
                return hideBlockAtViaTestAccess(testAccess, container.getLevelKey(), store, pos, "HIDE:" + containerName);
            }
            return hideBlockAt(world, store, pos, affectedChunks);
        }

        private TimelineVisibilityWork.ApplyResult showOne(BlockPos pos) {
            BlockStore.Entry entry = sanitizeSeasonOverlayEntry(store, pos);
            if (entry == null) return TimelineVisibilityWork.ApplyResult.FAILED;
            WorldBlockAccess testAccess = worldBlockAccessForTesting;
            if (testAccess != null) {
                return restoreBlockViaTestAccess(testAccess, container.getLevelKey(), pos, entry, "SHOW:" + containerName);
            }
            return restoreBlockEntry(world, store, pos, entry, affectedChunks);
        }

        private TimelineVisibilityWork.ApplyResult restoreOne(BlockPos pos) {
            BlockStore.Entry entry = sanitizeSeasonOverlayEntry(store, pos);
            if (entry == null && fallbackStore != null) entry = fallbackStore.get(pos);
            if (entry == null) return TimelineVisibilityWork.ApplyResult.FAILED;
            WorldBlockAccess testAccess = worldBlockAccessForTesting;
            TimelineVisibilityWork.ApplyResult result = testAccess != null
                    ? restoreBlockViaTestAccess(testAccess, container.getLevelKey(), pos, entry, "RESTORE:" + containerName)
                    : restoreBlockEntry(world, store, pos, entry, affectedChunks);
            if (result == TimelineVisibilityWork.ApplyResult.SUCCESS) {
                store.remove(pos);
                if (shown != null) shown.remove(pos.asLong());
            }
            return result;
        }

        boolean isComplete() {
            return index >= positions.size() && retries.isEmpty() && waitingForChunks.isEmpty();
        }
        int remaining() {
            return Math.max(0, positions.size() - index) + retries.size() + waitingForChunks.size();
        }

        void finish() {
            flushLightingForChunks(world, affectedChunks);
            if (permanentFailures > 0) {
                ContainerVisibilityFeedback.resetFor(containerId);
                quarantineManual(container, positions, actionLabel + "失败（永久失败=" + permanentFailures + "）");
                return;
            }
            ContainerVisibilityFeedback.onTaskComplete(containerId);
            if (kind == TaskKind.SHOW) {
                snapshots.remove(containerId);
                lastShownBlocks.remove(containerId);
                lastAcceptedBlocks.remove(containerId);
                preparedForTimeline.remove(containerId);
                backfilledContainers.remove(containerId);
            }
            if (LOGGER.isDebugEnabled()) {
                LOGGER.debug("[Visibility] 容器 {} {}完成，处理 {} 个方块，实际改动 {} 个",
                        containerName, actionLabel, positions.size(), changed);
            }
        }
    }

    enum TaskKind { HIDE, SHOW, RESTORE }

    // =========================================================================
    // Phase 2.7.4.2-C.1: 独立旧工程交接恢复批次 & 测试世界写入适配
    // =========================================================================

    private TimelineVisibilityWork.ApplyResult hideBlockAtViaTestAccess(
            WorldBlockAccess access, RegistryKey<World> levelKey, BlockStore store, BlockPos pos, String ownerTag) {
        if (access == null || levelKey == null || store == null || pos == null || !access.hasWorld(levelKey)) {
            return TimelineVisibilityWork.ApplyResult.FAILED;
        }
        int cx = pos.getX() >> 4, cz = pos.getZ() >> 4;
        if (!access.isChunkLoaded(levelKey, cx, cz)) {
            return TimelineVisibilityWork.ApplyResult.WAITING;
        }
        String current = access.getBlockStateId(levelKey, pos);
        BlockStore.Entry entry = store.get(pos);
        boolean hasBe = access.hasBlockEntity(levelKey, pos);
        boolean beMissingOrIncomplete = false;
        if (hasBe) {
            net.minecraft.nbt.NbtCompound existingBe = entry == null || entry.beNbt == null ? null : stripInternalTestKeys(entry.beNbt);
            beMissingOrIncomplete = (existingBe == null || existingBe.isEmpty()
                    || (current != null && (current.contains("chest") || current.contains("barrel") || current.contains("shulker") || current.contains("furnace"))
                    && !existingBe.contains("Items")));
        }
        if (entry == null || extractTestStateId(entry) == null || beMissingOrIncomplete) {
            if (current != null) {
                net.minecraft.nbt.NbtCompound capturedBe = hasBe ? access.captureAuthoritativeBlockEntityNbt(levelKey, pos) : null;
                // R1-E3: 服务端权威 NBT 捕获失败时，绝不删除真实方块！
                if (hasBe && capturedBe == null) {
                    return TimelineVisibilityWork.ApplyResult.FAILED;
                }
                net.minecraft.nbt.NbtCompound merged = capturedBe != null ? capturedBe.copy() : new net.minecraft.nbt.NbtCompound();
                merged.putString(WorldBlockAccess.TEST_STATE_NBT_KEY, current);
                store.add(pos, new BlockStore.Entry(null, merged));
                entry = store.get(pos);
            }
        }
        if (entry == null || extractTestStateId(entry) == null) {
            return TimelineVisibilityWork.ApplyResult.FAILED;
        }
        if (access.isAirStateId(current)) {
            return TimelineVisibilityWork.ApplyResult.SUCCESS;
        }
        if (access.setBlockStateId(levelKey, pos, WorldBlockAccess.AIR_STATE_ID, ownerTag)) {
            tickWrites++;
        }
        String after = access.getBlockStateId(levelKey, pos);
        return access.isAirStateId(after)
                ? TimelineVisibilityWork.ApplyResult.SUCCESS
                : TimelineVisibilityWork.ApplyResult.RETRY;
    }

    private TimelineVisibilityWork.ApplyResult timelineShowAtViaTestAccess(
            WorldBlockAccess access, RegistryKey<World> levelKey, BlockStore store, BlockPos pos, String ownerTag) {
        if (access == null || levelKey == null || store == null || pos == null || !access.hasWorld(levelKey)) {
            return TimelineVisibilityWork.ApplyResult.FAILED;
        }
        int cx = pos.getX() >> 4, cz = pos.getZ() >> 4;
        if (!access.isChunkLoaded(levelKey, cx, cz)) {
            return TimelineVisibilityWork.ApplyResult.WAITING;
        }
        BlockStore.Entry entry = store.get(pos);
        if (entry == null || extractTestStateId(entry) == null) {
            return TimelineVisibilityWork.ApplyResult.FAILED;
        }
        return restoreBlockViaTestAccess(access, levelKey, pos, entry, ownerTag);
    }

    private TimelineVisibilityWork.ApplyResult restoreBlockViaTestAccess(
            WorldBlockAccess access, RegistryKey<World> levelKey, BlockPos pos, BlockStore.Entry entry, String ownerTag) {
        String targetState = extractTestStateId(entry);
        if (access == null || levelKey == null || pos == null || targetState == null
                || !access.hasWorld(levelKey)) {
            return TimelineVisibilityWork.ApplyResult.FAILED;
        }
        int cx = pos.getX() >> 4, cz = pos.getZ() >> 4;
        if (!access.isChunkLoaded(levelKey, cx, cz)) {
            return TimelineVisibilityWork.ApplyResult.WAITING;
        }
        String current = access.getBlockStateId(levelKey, pos);
        if (!targetState.equals(current)) {
            if (!access.setBlockStateId(levelKey, pos, targetState, ownerTag)) {
                return TimelineVisibilityWork.ApplyResult.RETRY;
            }
            tickWrites++;
        }
        String after = access.getBlockStateId(levelKey, pos);
        if (!targetState.equals(after)) {
            return TimelineVisibilityWork.ApplyResult.RETRY;
        }
        // C.2-F: 在测试世界同步支持 BlockEntity NBT 幂等恢复与深拷贝隔离
        if (entry.beNbt != null) {
            net.minecraft.nbt.NbtCompound expectedNbt = stripInternalTestKeys(entry.beNbt);
            if (!expectedNbt.isEmpty()) {
                net.minecraft.nbt.NbtCompound actualNbt = access.getBlockEntityNbt(levelKey, pos);
                if (!expectedNbt.equals(actualNbt)) {
                    if (!access.setBlockEntityNbt(levelKey, pos, expectedNbt.copy(), ownerTag)) {
                        return TimelineVisibilityWork.ApplyResult.RETRY;
                    }
                    tickWrites++;
                }
            }
        }
        return TimelineVisibilityWork.ApplyResult.SUCCESS;
    }

    private static net.minecraft.nbt.NbtCompound stripInternalTestKeys(net.minecraft.nbt.NbtCompound raw) {
        net.minecraft.nbt.NbtCompound copy = raw.copy();
        copy.remove(WorldBlockAccess.TEST_STATE_NBT_KEY);
        return copy;
    }

    private final class HandoffRestoreItem {
        final UUID containerId;
        final String containerName;
        final RegistryKey<World> levelKey;
        final BlockStore immutableSnapshot;
        final List<BlockPos> positions;
        final LongOpenHashSet affectedChunks = new LongOpenHashSet();
        final Deque<BlockPos> retries = new ArrayDeque<>();
        final Deque<BlockPos> waitingForChunks = new ArrayDeque<>();
        final Map<Long, Integer> transientAttempts = new HashMap<>();
        int index = 0;
        long nextChunkPollTick = 0L;
        int completed = 0;
        int conflictSkipped = 0;
        final List<String> conflictRecords = new ArrayList<>();
        int permanentFailures = 0;
        String failureReason;

        HandoffRestoreItem(UUID containerId, String containerName, RegistryKey<World> levelKey,
                           BlockStore immutableSnapshot, List<BlockPos> positions, String preFailureReason) {
            this.containerId = containerId;
            this.containerName = containerName;
            this.levelKey = levelKey;
            this.immutableSnapshot = immutableSnapshot;
            this.positions = positions;
            if (preFailureReason != null) {
                this.failureReason = preFailureReason;
                this.permanentFailures = Math.max(1, positions.size());
                this.index = positions.size();
            }
        }

        int process(int budget, long deadline, long handoffId) {
            if (isComplete()) {
                return 0;
            }
            WorldBlockAccess testAccess = worldBlockAccessForTesting;
            ServerWorld world = (testAccess == null && levelKey != null && server != null)
                    ? server.getWorld(levelKey) : null;
            if (testAccess != null) {
                if (levelKey == null || !testAccess.hasWorld(levelKey)) {
                    markItemWorldUnavailable();
                    return 1;
                }
            } else if (world == null) {
                markItemWorldUnavailable();
                return 1;
            }

            int processed = 0;
            String ownerTag = "HANDOFF:" + handoffId + ":" + containerName;

            int pendingRetries = retries.size();
            while (processed < budget && pendingRetries-- > 0 && System.nanoTime() < deadline) {
                BlockPos pos = retries.removeFirst();
                processed++;
                applyOne(world, testAccess, pos, ownerTag);
            }
            while (processed < budget && index < positions.size() && System.nanoTime() < deadline) {
                BlockPos pos = positions.get(index++);
                processed++;
                if (pos != null) {
                    applyOne(world, testAccess, pos, ownerTag);
                }
            }
            if (processed < budget && tickSequence >= nextChunkPollTick && !waitingForChunks.isEmpty()) {
                int pendingWaits = waitingForChunks.size();
                while (processed < budget && pendingWaits-- > 0 && System.nanoTime() < deadline) {
                    BlockPos pos = waitingForChunks.removeFirst();
                    processed++;
                    applyOne(world, testAccess, pos, ownerTag);
                }
                nextChunkPollTick = tickSequence + handoffChunkPollIntervalTicks;
            }
            if (world != null && !affectedChunks.isEmpty()) {
                flushLightingForChunks(world, affectedChunks);
                affectedChunks.clear();
            }
            return processed;
        }

        private void markItemWorldUnavailable() {
            int rem = remaining();
            permanentFailures += Math.max(1, rem);
            failureReason = "目标世界不可用 (" + (levelKey == null ? "null" : levelKey.getValue()) + ")";
            index = positions.size();
            retries.clear();
            waitingForChunks.clear();
        }

        private void applyOne(ServerWorld world, WorldBlockAccess testAccess, BlockPos pos, String ownerTag) {
            BlockStore.Entry entry = immutableSnapshot.get(pos);
            if (entry == null || (testAccess == null ? entry.state == null : extractTestStateId(entry) == null)) {
                permanentFailures++;
                if (failureReason == null) failureReason = "缺少快照条目: " + pos;
                return;
            }
            // C.2-C / R1-D 完整冲突保护：同时比对 BlockState 与 BlockEntity NBT，绝不盲目覆盖用户修改的方块、箱子库存或告示牌文字！
            if (testAccess != null) {
                if (testAccess.isChunkLoaded(levelKey, pos.getX() >> 4, pos.getZ() >> 4)) {
                    String currentId = testAccess.getBlockStateId(levelKey, pos);
                    String targetId = extractTestStateId(entry);
                    if (!testAccess.isAirStateId(currentId) && !targetId.equals(currentId)) {
                        conflictSkipped++;
                        completed++;
                        conflictRecords.add(pos.toShortString() + ":方块类型冲突(" + currentId + "!=" + targetId + ")");
                        LOGGER.warn("[Visibility] 交接恢复冲突保护：{} 当前为 {}（预期恢复 {}），保留用户修改跳过覆盖",
                                pos, currentId, targetId);
                        return;
                    }
                    if (targetId.equals(currentId) && entry.beNbt != null) {
                        net.minecraft.nbt.NbtCompound expectedBe = stripInternalTestKeys(entry.beNbt);
                        if (!expectedBe.isEmpty()) {
                            net.minecraft.nbt.NbtCompound actualBe = testAccess.captureAuthoritativeBlockEntityNbt(levelKey, pos);
                            if (actualBe == null) {
                                // F02: 无法读取当前方块实体 NBT -> 保守保护，绝不盲目覆盖已有方块实体！
                                conflictSkipped++;
                                completed++;
                                conflictRecords.add(pos.toShortString() + ":无法读取当前方块实体NBT(保守保留)");
                                LOGGER.warn("[Visibility] 交接恢复保守保护：{} 同方块类型但无法读取当前 BlockEntity NBT，跳过覆盖", pos);
                                return;
                            }
                            if (!expectedBe.equals(actualBe)) {
                                conflictSkipped++;
                                completed++;
                                conflictRecords.add(pos.toShortString() + ":方块实体NBT冲突");
                                LOGGER.warn("[Visibility] 交接恢复冲突保护：{} 同方块类型但 BlockEntity NBT 已被修改，保留用户数据跳过覆盖", pos);
                                return;
                            }
                        }
                    }
                }
            } else if (world != null && world.getChunkManager().isChunkLoaded(pos.getX() >> 4, pos.getZ() >> 4)) {
                net.minecraft.block.BlockState currentState = world.getBlockState(pos);
                if (!currentState.isAir()
                        && !currentState.equals(entry.state)
                        && !com.director.season.SeasonComposition.baseSatisfied(pos, entry.state, currentState)
                        && !com.director.season.SeasonComposition.isTemporarySeasonSnowOnAir(pos, currentState)) {
                    conflictSkipped++;
                    completed++;
                    conflictRecords.add(pos.toShortString() + ":方块类型冲突");
                    LOGGER.warn("[Visibility] 交接恢复冲突保护：{} 当前为 {}（预期恢复 {}），保留用户修改跳过覆盖",
                            pos, currentState, entry.state);
                    return;
                }
                if (currentState.equals(entry.state) && entry.beNbt != null) {
                    net.minecraft.block.entity.BlockEntity liveBe = world.getBlockEntity(pos);
                    if (liveBe == null) {
                        // F02: 同方块类型但无法取得 BlockEntity -> 保守保护，绝不盲目覆盖！
                        conflictSkipped++;
                        completed++;
                        conflictRecords.add(pos.toShortString() + ":无法取得当前方块实体(保守保留)");
                        LOGGER.warn("[Visibility] 交接恢复保守保护：{} 同方块类型但当前 BlockEntity 不可用，跳过覆盖", pos);
                        return;
                    }
                    if (!BlockEntityNbtIO.matches(world, liveBe, entry.beNbt)) {
                        net.minecraft.nbt.NbtCompound liveNbt = BlockEntityNbtIO.capture(world, liveBe);
                        // F02: 无论是捕获返回 null（无法确认）还是已确认内容不同，均保守跳过覆盖！
                        conflictSkipped++;
                        completed++;
                        String reasonTag = (liveNbt == null) ? "无法读取当前方块实体NBT(保守保留)" : "方块实体NBT冲突";
                        conflictRecords.add(pos.toShortString() + ":" + reasonTag);
                        LOGGER.warn("[Visibility] 交接恢复保护：{} {}，保留现有方块实体跳过覆盖", pos, reasonTag);
                        return;
                    }
                }
            }
            TimelineVisibilityWork.ApplyResult result = testAccess != null
                    ? restoreBlockViaTestAccess(testAccess, levelKey, pos, entry, ownerTag)
                    : restoreBlockEntry(world, null, pos, entry, affectedChunks);

            if (result == TimelineVisibilityWork.ApplyResult.SUCCESS) {
                transientAttempts.remove(pos.asLong());
                completed++;
                return;
            }
            if (result == TimelineVisibilityWork.ApplyResult.FAILED) {
                transientAttempts.remove(pos.asLong());
                permanentFailures++;
                if (failureReason == null) failureReason = "方块恢复永久失败: " + pos;
                return;
            }
            if (result == TimelineVisibilityWork.ApplyResult.WAITING) {
                transientAttempts.remove(pos.asLong());
                waitingForChunks.addLast(pos);
                return;
            }
            int attempts = transientAttempts.merge(pos.asLong(), 1, Integer::sum);
            if (attempts >= TimelineVisibilityWork.MAX_TRANSIENT_ATTEMPTS) {
                transientAttempts.remove(pos.asLong());
                permanentFailures++;
                if (failureReason == null) failureReason = "方块恢复重试耗尽: " + pos;
            } else {
                retries.addLast(pos);
            }
        }

        boolean isComplete() {
            return index >= positions.size() && retries.isEmpty() && waitingForChunks.isEmpty();
        }

        int remaining() {
            return Math.max(0, positions.size() - index) + retries.size() + waitingForChunks.size();
        }
    }

    private final class HandoffRestoreBatch {
        final long handoffId;
        final long worldSessionGen;
        final String sessionToken;
        final List<HandoffRestoreItem> items;
        final int totalBlocks;
        boolean persistedAwaitingChunkState = false;
        java.util.concurrent.CompletableFuture<Void> chunkIoBarrierFuture = null;

        HandoffRestoreBatch(long handoffId, long worldSessionGen, String sessionToken, List<HandoffRestoreItem> items) {
            this.handoffId = handoffId;
            this.worldSessionGen = worldSessionGen;
            this.sessionToken = sessionToken;
            this.items = items;
            int total = 0;
            for (HandoffRestoreItem item : items) {
                total += item.positions.size();
            }
            this.totalBlocks = total;
        }

        void process(int budget, long deadline) {
            int remainingBudget = budget;
            for (HandoffRestoreItem item : items) {
                if (remainingBudget <= 0 || System.nanoTime() >= deadline) {
                    break;
                }
                if (item.isComplete()) {
                    continue;
                }
                int used = item.process(remainingBudget, deadline, handoffId);
                remainingBudget -= used;
            }
        }

        boolean isComplete() {
            for (HandoffRestoreItem item : items) {
                if (!item.isComplete()) return false;
            }
            return true;
        }

        int completedBlocks() {
            int sum = 0;
            for (HandoffRestoreItem item : items) sum += item.completed;
            return sum;
        }

        int remainingBlocks() {
            int sum = 0;
            for (HandoffRestoreItem item : items) sum += item.remaining();
            return sum;
        }

        int waitingForChunksBlocks() {
            int sum = 0;
            for (HandoffRestoreItem item : items) sum += item.waitingForChunks.size();
            return sum;
        }

        int permanentFailures() {
            int sum = 0;
            for (HandoffRestoreItem item : items) sum += item.permanentFailures;
            return sum;
        }

        int conflictSkipped() {
            int sum = 0;
            for (HandoffRestoreItem item : items) sum += item.conflictSkipped;
            return sum;
        }

        String conflictSummary() {
            StringBuilder sb = new StringBuilder();
            for (HandoffRestoreItem item : items) {
                for (String rec : item.conflictRecords) {
                    if (!sb.isEmpty()) sb.append("; ");
                    sb.append(rec);
                    if (sb.length() > 300) {
                        sb.append("...");
                        return sb.toString();
                    }
                }
            }
            return sb.isEmpty() ? null : sb.toString();
        }

        String failureSummary() {
            StringBuilder sb = new StringBuilder();
            for (HandoffRestoreItem item : items) {
                if (item.permanentFailures > 0) {
                    if (!sb.isEmpty()) sb.append("; ");
                    sb.append(item.containerName).append(": ")
                            .append(item.failureReason != null ? item.failureReason : ("失败=" + item.permanentFailures));
                }
            }
            return sb.isEmpty() ? "旧工程方块恢复存在永久失败" : sb.toString();
        }

        List<UncompletedHandoffItem> captureUncompletedSnapshot() {
            List<UncompletedHandoffItem> list = new ArrayList<>();
            for (HandoffRestoreItem item : items) {
                if (item.permanentFailures > 0 || !item.isComplete()) {
                    list.add(new UncompletedHandoffItem(
                            item.containerId,
                            item.containerName,
                            item.levelKey,
                            item.remaining(),
                            item.permanentFailures,
                            item.failureReason));
                }
            }
            return List.copyOf(list);
        }
    }
}
