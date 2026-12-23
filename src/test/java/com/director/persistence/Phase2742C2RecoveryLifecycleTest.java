package com.director.persistence;

import com.director.client.DirectorClient;
import com.director.core.DirectorServices;
import com.director.core.container.BlockStore;
import com.director.core.container.Container;
import com.director.core.container.ContainerManager;
import com.director.core.container.ContainerState;
import com.director.core.container.ContainerType;
import com.director.core.container.visibility.ContainerVisibilityService;
import com.director.timeline.model.TimelineModel;
import com.director.timeline.model.TimelineViewportState;
import com.director.ui.commands.impl.PlaybackCommandsImpl;
import com.director.ui.timeline.playback.PlaybackOrchestrator;
import com.director.util.WorldIdentifier;
import net.minecraft.nbt.NbtCompound;
import net.minecraft.registry.RegistryKey;
import net.minecraft.registry.RegistryKeys;
import net.minecraft.util.Identifier;
import net.minecraft.util.math.BlockPos;
import net.minecraft.world.World;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Phase 2.7.4.2-C.2 退出重进、崩溃恢复、跨世界/维度隔离、重试、冲突保护与延迟回调测试。
 * 覆盖：C2-T06 ~ C2-T14, C2-T21, C2-T23, C2-T25, C2-T27。
 * 验证层级：MOCK_WORLD / UNIT_TEST（不替代真机 Minecraft ServerWorld 验收）。
 */
class Phase2742C2RecoveryLifecycleTest {

    private static final RegistryKey<World> OVERWORLD_KEY =
            RegistryKey.of(RegistryKeys.WORLD, Identifier.of("minecraft", "overworld"));
    private static final RegistryKey<World> NETHER_KEY =
            RegistryKey.of(RegistryKeys.WORLD, Identifier.of("minecraft", "the_nether"));
    private static final ProjectWorldBinding.Binding WORLD_A = ProjectWorldBinding.Binding.reliable(
            "world-uuid:aaaa2742-c2lc-0000-0000-000000000001", "minecraft:overworld", "WorldA", "sess-lc-a1");
    private static final ProjectWorldBinding.Binding WORLD_B = ProjectWorldBinding.Binding.reliable(
            "world-uuid:bbbb2742-c2lc-0000-0000-000000000002", "minecraft:overworld", "WorldB", "sess-lc-b1");

    private static final String AIR = ContainerVisibilityService.WorldBlockAccess.AIR_STATE_ID;
    private static final String STONE = "minecraft:stone";
    private static final String DIAMOND_BLOCK = "minecraft:diamond_block";

    @TempDir
    Path tempDir;

    private LifecycleMockWorld world;
    private ContainerVisibilityService visibility;

    @BeforeAll
    static void init() {
        DirectorServices.initialize();
    }

    @BeforeEach
    void setUp() {
        ProjectWorldHandoffCoordinator.resetForTests();
        WorldRestoreJournal.setWriteHookForTesting(WorldRestoreJournal.WriteHook.NOOP);
        ProjectWorldBinding.overrideForTesting(WORLD_A);
        world = new LifecycleMockWorld(OVERWORLD_KEY, NETHER_KEY);
        visibility = new ContainerVisibilityService(null);
        visibility.setWorldBlockAccessForTesting(world);
        visibility.setServerExecutorForTesting(Runnable::run);
        visibility.setHandoffChunkPollIntervalForTesting(1);
        DirectorServices.bindVisibilityService(visibility);
    }

    @AfterEach
    void tearDown() {
        WorldRestoreJournal.setWriteHookForTesting(WorldRestoreJournal.WriteHook.NOOP);
        ProjectWorldHandoffCoordinator.resetForTests();
        DirectorServices.bindVisibilityService(null);
        PlaybackOrchestrator.get().bindModel(null);
        ProjectWorldBinding.overrideForTesting(null);
        WorldIdentifier.overrideWorldSavePathForTesting(null);
        WorldIdentifier.clearCache();
        PersistenceSaveStatus.resetForTests();
    }

    static BlockStore.Entry entry(String stateId) {
        NbtCompound nbt = new NbtCompound();
        nbt.putString(ContainerVisibilityService.WorldBlockAccess.TEST_STATE_NBT_KEY, stateId);
        return new BlockStore.Entry(null, nbt);
    }

    static final class LifecycleMockWorld implements ContainerVisibilityService.WorldBlockAccess {
        private final Set<RegistryKey<World>> worlds = new HashSet<>();
        private final Map<RegistryKey<World>, Map<BlockPos, String>> blocks = new ConcurrentHashMap<>();
        private final Set<Long> unloadedChunks = ConcurrentHashMap.newKeySet();
        private volatile boolean failWrites = false;
        private int totalWrites = 0;

        @SafeVarargs
        LifecycleMockWorld(RegistryKey<World>... keys) {
            for (RegistryKey<World> k : keys) {
                worlds.add(k);
                blocks.put(k, new ConcurrentHashMap<>());
            }
        }

        void setBlock(RegistryKey<World> key, BlockPos pos, String state) {
            blocks.get(key).put(pos.toImmutable(), state);
        }

        void setChunkLoaded(int cx, int cz, boolean loaded) {
            long k = (((long) cx) << 32) ^ (cz & 0xffffffffL);
            if (loaded) unloadedChunks.remove(k);
            else unloadedChunks.add(k);
        }

        @Override public boolean hasWorld(RegistryKey<World> levelKey) { return levelKey != null && worlds.contains(levelKey); }
        @Override public boolean isChunkLoaded(RegistryKey<World> levelKey, int cx, int cz) {
            return !unloadedChunks.contains((((long) cx) << 32) ^ (cz & 0xffffffffL));
        }
        @Override public String getBlockStateId(RegistryKey<World> levelKey, BlockPos pos) {
            return blocks.get(levelKey).getOrDefault(pos.toImmutable(), AIR);
        }
        @Override public boolean setBlockStateId(RegistryKey<World> levelKey, BlockPos pos, String stateId, String ownerTag) {
            if (failWrites) return false;
            blocks.get(levelKey).put(pos.toImmutable(), stateId);
            totalWrites++;
            return true;
        }
    }

    private TimelineModel newOfflineModel() {
        TimelineModel m = new TimelineModel(new TimelineViewportState(), false);
        m.setSuppressPersistenceWrites(true);
        return m;
    }

    private Path saveEmptyArchive(String name, float duration) {
        TimelineModel m = newOfflineModel();
        m.setDuration(duration);
        Path p = tempDir.resolve(name);
        assertTrue(DirectorProjectArchive.saveArchive(
                p, m, m.getViewportState(), new ContainerManager(), WORLD_A,
                DirectorProjectArchive.ArchiveLimits.DEFAULT).success());
        return p;
    }

    private void tickUntilActive(ContainerVisibilityService svc, int maxTicks) {
        for (int i = 0; i < maxTicks; i++) {
            svc.tick();
            if (ProjectWorldHandoffCoordinator.currentState() == ProjectWorldHandoffCoordinator.State.ACTIVE) break;
        }
    }

    // ==================== C2-T06 & C2-T07: 部分恢复后退出，重建服务实例重新进入继续恢复 [MOCK_WORLD] ====================

    @Test
    void c2T06_c2T07_partialRestoreDisconnectReenterWithFreshServiceResumesAndCompletes() {
        Path dirA = tempDir.resolve("worldA_t06").resolve("director");
        List<BlockPos> coords = new ArrayList<>();
        Container cA = new Container(UUID.randomUUID(), "PartialA", ContainerType.GENERAL);
        cA.setLevelKey(OVERWORLD_KEY);
        for (int i = 0; i < 10; i++) {
            BlockPos p = new BlockPos(i, 64, 0);
            coords.add(p);
            cA.getBlockStore().add(p, entry(STONE));
            world.setBlock(OVERWORLD_KEY, p, AIR);
        }
        cA.addBlocks(coords);
        cA.setState(ContainerState.HIDDEN, false);

        ContainerManager liveCm = new ContainerManager();
        liveCm.clear();
        liveCm.addContainer(cA);
        TimelineModel liveModel = newOfflineModel();
        Path arcB = saveEmptyArchive("c2_t06_b.director", 20f);

        visibility.setBlockBudgetOverrideForTesting(3);
        assertTrue(DirectorProjectArchive.loadArchive(
                arcB, liveModel, liveModel.getViewportState(), liveCm, WORLD_A, dirA, null,
                DirectorProjectArchive.ArchiveLimits.DEFAULT, ProjectLoadTransaction.CommitHooks.NOOP).success());

        // Drain 1 tick (3 of 10 restored) -> disconnect!
        visibility.tick();
        assertEquals(3, ProjectWorldHandoffCoordinator.currentStatusSnapshot().completedBlocks());
        DirectorClient.cleanupSessionOnDisconnect();

        // Journal MUST survive disconnect!
        assertEquals(WorldRestoreJournal.LoadStatus.LOADED, WorldRestoreJournal.load(dirA).status());

        // C2-T07: Rebuild a brand-new ContainerVisibilityService instance and re-enter WORLD_A!
        ContainerVisibilityService freshVisibility = new ContainerVisibilityService(null);
        freshVisibility.setWorldBlockAccessForTesting(world);
        freshVisibility.setServerExecutorForTesting(Runnable::run);
        freshVisibility.setBlockBudgetOverrideForTesting(4);
        DirectorServices.bindVisibilityService(freshVisibility);

        var outcome = ProjectLoadTransaction.recoverWorldRestoreJournalOnWorldStart(dirA, WORLD_A);
        assertEquals(ProjectLoadTransaction.WorldJournalRecoveryOutcome.RESUMED, outcome);
        tickUntilActive(freshVisibility, 10);

        assertEquals(ProjectWorldHandoffCoordinator.State.ACTIVE, ProjectWorldHandoffCoordinator.currentState());
        assertEquals(WorldRestoreJournal.LoadStatus.NONE, WorldRestoreJournal.load(dirA).status(),
                "Journal must be deleted after resumed recovery completes");
        for (BlockPos p : coords) {
            assertEquals(STONE, world.getBlockStateId(OVERWORLD_KEY, p), "All 10 blocks must be restored after re-entry");
        }
    }

    // ==================== C2-T08: 模拟崩溃于 COMMITTED 与恢复日志晋升之间 [MOCK_WORLD] ====================

    @Test
    void c2T08_crashBetweenCommittedAndJournalPromotionAutomaticallyPromotesAndRecovers() throws Exception {
        Path dir = tempDir.resolve("worldA_crash").resolve("director");
        Path txDir = dir.resolve(ProjectLoadTransaction.TX_DIR_NAME);
        Files.createDirectories(txDir);

        BlockPos p0 = new BlockPos(7, 64, 7);
        world.setBlock(OVERWORLD_KEY, p0, AIR);
        var ce = new WorldRestoreJournal.ContainerEntry(UUID.randomUUID(), "CrashA", "minecraft:overworld",
                List.of(new WorldRestoreJournal.BlockEntry(p0.asLong(), null, null, STONE)));
        var preparedRec = new WorldRestoreJournal.JournalRecord(
                WorldRestoreJournal.FORMAT_VERSION, "batch-crash-8", 9L,
                WORLD_A.worldIdentity(), WORLD_A.dimensionKey(), "A", "B",
                System.currentTimeMillis(), WorldRestoreJournal.JournalState.PREPARED,
                0, 1, 0, null, List.of(ce));
        WorldRestoreJournal.save(dir, preparedRec);

        // Write COMMITTED pending_switch.json carrying matching restoreBatchId (simulating crash right after COMMITTED!)
        String txJson = "{\"schemaVersion\":1,\"status\":\"COMMITTED\",\"timelineExisted\":false,"
                + "\"containersExisted\":false,\"replaceContainers\":true,\"restoreBatchId\":\"batch-crash-8\"}";
        Files.writeString(txDir.resolve(ProjectLoadTransaction.TX_JOURNAL_NAME), txJson);

        var outcome = ProjectLoadTransaction.recoverWorldRestoreJournalOnWorldStart(dir, WORLD_A);
        assertEquals(ProjectLoadTransaction.WorldJournalRecoveryOutcome.RESUMED, outcome);
        tickUntilActive(visibility, 10);

        assertEquals(STONE, world.getBlockStateId(OVERWORLD_KEY, p0));
        assertEquals(ProjectWorldHandoffCoordinator.State.ACTIVE, ProjectWorldHandoffCoordinator.currentState());
    }

    // ==================== C2-T09: 同一恢复记录重复执行幂等性 [MOCK_WORLD] ====================

    @Test
    void c2T09_replayingSameJournalRecordIsIdempotent() throws Exception {
        Path dir = tempDir.resolve("worldA_idem").resolve("director");
        BlockPos p0 = new BlockPos(8, 64, 8);
        world.setBlock(OVERWORLD_KEY, p0, AIR);
        var ce = new WorldRestoreJournal.ContainerEntry(UUID.randomUUID(), "IdemA", "minecraft:overworld",
                List.of(new WorldRestoreJournal.BlockEntry(p0.asLong(), null, null, STONE)));
        var rec = new WorldRestoreJournal.JournalRecord(
                WorldRestoreJournal.FORMAT_VERSION, "batch-idem-9", 1L,
                WORLD_A.worldIdentity(), WORLD_A.dimensionKey(), "A", "B",
                System.currentTimeMillis(), WorldRestoreJournal.JournalState.COMMITTED_PENDING_RESTORE,
                0, 1, 0, null, List.of(ce));

        WorldRestoreJournal.save(dir, rec);
        ProjectLoadTransaction.recoverWorldRestoreJournalOnWorldStart(dir, WORLD_A);
        tickUntilActive(visibility, 5);
        assertEquals(STONE, world.getBlockStateId(OVERWORLD_KEY, p0));
        int writesAfterFirst = world.totalWrites;

        // Replay exact same record again -> zero additional writes!
        WorldRestoreJournal.save(dir, rec);
        ProjectLoadTransaction.recoverWorldRestoreJournalOnWorldStart(dir, WORLD_A);
        tickUntilActive(visibility, 5);
        assertEquals(writesAfterFirst, world.totalWrites, "Second replay must perform zero redundant block writes");
    }

    // ==================== C2-T10: 恢复中断后进入不同存档严格隔离 [MOCK_WORLD] ====================

    @Test
    void c2T10_enteringDifferentWorldNeverLoadsOrModifiesWorldAJournalAndDoesNotBlockWorldB() throws Exception {
        Path dirA = tempDir.resolve("worldA_iso").resolve("director");
        Path dirB = tempDir.resolve("worldB_iso").resolve("director");
        Files.createDirectories(dirB);

        BlockPos p0 = new BlockPos(9, 64, 9);
        world.setBlock(OVERWORLD_KEY, p0, AIR);
        var ce = new WorldRestoreJournal.ContainerEntry(UUID.randomUUID(), "WorldACont", "minecraft:overworld",
                List.of(new WorldRestoreJournal.BlockEntry(p0.asLong(), null, null, STONE)));
        var recA = new WorldRestoreJournal.JournalRecord(
                WorldRestoreJournal.FORMAT_VERSION, "batch-worldA", 1L,
                WORLD_A.worldIdentity(), WORLD_A.dimensionKey(), "A", "B",
                System.currentTimeMillis(), WorldRestoreJournal.JournalState.COMMITTED_PENDING_RESTORE,
                0, 1, 0, null, List.of(ce));
        WorldRestoreJournal.save(dirA, recA);

        // Enter WORLD_B (its own dirB has no journal)
        ProjectWorldBinding.overrideForTesting(WORLD_B);
        assertEquals(ProjectLoadTransaction.WorldJournalRecoveryOutcome.NONE,
                ProjectLoadTransaction.recoverWorldRestoreJournalOnWorldStart(dirB, WORLD_B));
        assertEquals(ProjectWorldHandoffCoordinator.State.ACTIVE, ProjectWorldHandoffCoordinator.currentState());
        assertEquals(0, world.totalWrites);

        // Even if dirA were accidentally passed while bound to WORLD_B, worldIdentity mismatch rejects it!
        assertEquals(ProjectLoadTransaction.WorldJournalRecoveryOutcome.WORLD_MISMATCH,
                ProjectLoadTransaction.recoverWorldRestoreJournalOnWorldStart(dirA, WORLD_B));
        assertEquals(WorldRestoreJournal.LoadStatus.LOADED, WorldRestoreJournal.load(dirA).status(),
                "World A journal must remain untouched");
    }

    // ==================== C2-T11: 同存档不同维度隔离 [MOCK_WORLD] ====================

    @Test
    void c2T11_sameWorldDifferentDimensionsRestoreToExactTargetDimensionOnly() throws Exception {
        Path dir = tempDir.resolve("worldA_dims").resolve("director");
        BlockPos sharedPos = new BlockPos(12, 64, 12);
        world.setBlock(OVERWORLD_KEY, sharedPos, AIR);
        world.setBlock(NETHER_KEY, sharedPos, DIAMOND_BLOCK);

        var ce = new WorldRestoreJournal.ContainerEntry(UUID.randomUUID(), "OverworldOnly", "minecraft:overworld",
                List.of(new WorldRestoreJournal.BlockEntry(sharedPos.asLong(), null, null, STONE)));
        var rec = new WorldRestoreJournal.JournalRecord(
                WorldRestoreJournal.FORMAT_VERSION, "batch-dim-11", 1L,
                WORLD_A.worldIdentity(), WORLD_A.dimensionKey(), "A", "B",
                System.currentTimeMillis(), WorldRestoreJournal.JournalState.COMMITTED_PENDING_RESTORE,
                0, 1, 0, null, List.of(ce));
        WorldRestoreJournal.save(dir, rec);

        ProjectLoadTransaction.recoverWorldRestoreJournalOnWorldStart(dir, WORLD_A);
        tickUntilActive(visibility, 5);

        assertEquals(STONE, world.getBlockStateId(OVERWORLD_KEY, sharedPos));
        assertEquals(DIAMOND_BLOCK, world.getBlockStateId(NETHER_KEY, sharedPos),
                "Nether block at same coordinates must remain untouched");
    }

    // ==================== C2-T12: 未加载区块等待及重新加载后完成 [MOCK_WORLD] ====================

    @Test
    void c2T12_unloadedChunkWaitsAndCompletesWhenChunkReloads() throws Exception {
        Path dir = tempDir.resolve("worldA_chunk").resolve("director");
        BlockPos p0 = new BlockPos(0, 64, 0);
        world.setBlock(OVERWORLD_KEY, p0, AIR);
        world.setChunkLoaded(0, 0, false);

        var ce = new WorldRestoreJournal.ContainerEntry(UUID.randomUUID(), "UnloadedA", "minecraft:overworld",
                List.of(new WorldRestoreJournal.BlockEntry(p0.asLong(), null, null, STONE)));
        var rec = new WorldRestoreJournal.JournalRecord(
                WorldRestoreJournal.FORMAT_VERSION, "batch-chunk-12", 1L,
                WORLD_A.worldIdentity(), WORLD_A.dimensionKey(), "A", "B",
                System.currentTimeMillis(), WorldRestoreJournal.JournalState.COMMITTED_PENDING_RESTORE,
                0, 1, 0, null, List.of(ce));
        WorldRestoreJournal.save(dir, rec);

        ProjectLoadTransaction.recoverWorldRestoreJournalOnWorldStart(dir, WORLD_A);
        visibility.tick();
        assertTrue(ProjectWorldHandoffCoordinator.currentStatusSnapshot().isWaitingForChunks());
        assertEquals(WorldRestoreJournal.LoadStatus.LOADED, WorldRestoreJournal.load(dir).status());

        world.setChunkLoaded(0, 0, true);
        tickUntilActive(visibility, 5);
        assertEquals(STONE, world.getBlockStateId(OVERWORLD_KEY, p0));
        assertEquals(WorldRestoreJournal.LoadStatus.NONE, WorldRestoreJournal.load(dir).status());
    }

    // ==================== C2-T13 & C2-T14 & C2-T27: 失败保持门禁 -> 重试成功 -> 正常播放恢复 [MOCK_WORLD] ====================

    @Test
    void c2T13_c2T14_c2T27_failureKeepsGateLockedThenRetrySucceedsAndPlaybackResumes() throws Exception {
        Path dir = tempDir.resolve("worldA_retry").resolve("director");
        BlockPos p0 = new BlockPos(4, 64, 4);
        world.setBlock(OVERWORLD_KEY, p0, AIR);
        world.failWrites = true;

        var ce = new WorldRestoreJournal.ContainerEntry(UUID.randomUUID(), "RetryA", "minecraft:overworld",
                List.of(new WorldRestoreJournal.BlockEntry(p0.asLong(), null, null, STONE)));
        var rec = new WorldRestoreJournal.JournalRecord(
                WorldRestoreJournal.FORMAT_VERSION, "batch-retry-13", 1L,
                WORLD_A.worldIdentity(), WORLD_A.dimensionKey(), "A", "B",
                System.currentTimeMillis(), WorldRestoreJournal.JournalState.COMMITTED_PENDING_RESTORE,
                0, 1, 0, null, List.of(ce));
        WorldRestoreJournal.save(dir, rec);

        ProjectLoadTransaction.recoverWorldRestoreJournalOnWorldStart(dir, WORLD_A);
        for (int i = 0; i < 30 && !ProjectWorldHandoffCoordinator.isDegraded(); i++) {
            visibility.tick();
        }
        // C2-T14: Failure keeps gate locked & journal persisted in DEGRADED
        assertEquals(ProjectWorldHandoffCoordinator.State.WORLD_RESTORE_DEGRADED,
                ProjectWorldHandoffCoordinator.currentState());
        assertTrue(ProjectWorldHandoffCoordinator.isWorldMutationBlocked());
        assertEquals(WorldRestoreJournal.JournalState.DEGRADED, WorldRestoreJournal.load(dir).record().state());

        TimelineModel liveModel = newOfflineModel();
        PlaybackOrchestrator.get().bindModel(liveModel);
        new PlaybackCommandsImpl(liveModel).play();
        assertFalse(liveModel.isPlaying(), "Playback must remain blocked while DEGRADED");

        // C2-T13: Fix world fault and trigger safe retry
        world.failWrites = false;
        assertTrue(ProjectWorldHandoffCoordinator.retryPendingOrDegradedRestore());
        tickUntilActive(visibility, 10);

        assertEquals(ProjectWorldHandoffCoordinator.State.ACTIVE, ProjectWorldHandoffCoordinator.currentState());
        assertEquals(STONE, world.getBlockStateId(OVERWORLD_KEY, p0));
        assertEquals(WorldRestoreJournal.LoadStatus.NONE, WorldRestoreJournal.load(dir).status());

        // C2-T27: Playback works normally after recovery completes
        new PlaybackCommandsImpl(liveModel).play();
        assertTrue(liveModel.isPlaying(), "Playback must resume cleanly after recovery completes");
    }

    // ==================== C2-T21: 旧世界/旧工程延迟回调在新工程激活后仍被拒绝（G3） [MOCK_WORLD] ====================

    @Test
    void c2T21_completedHandoffGenerationIncrementsSoPostActivationStaleCallbacksAreRejected() {
        long genBefore = ProjectWorldHandoffCoordinator.completedHandoffGeneration();
        long handoffId = ProjectWorldHandoffCoordinator.reserveHandoff(WORLD_A, 1L, "g3_test");
        ProjectWorldHandoffCoordinator.markFileTransactionCommitted(handoffId, 2L);
        assertTrue(ProjectWorldHandoffCoordinator.completeHandoff(handoffId, false));

        long genAfter = ProjectWorldHandoffCoordinator.completedHandoffGeneration();
        assertTrue(genAfter > genBefore,
                "completedHandoffGeneration must increment on handoff completion so stale LocalWorldEdit callbacks are rejected even after ACTIVE B");
    }

    // ==================== C2-T23: 新建工程持久化恢复与提交前失败清理 [MOCK_WORLD] ====================

    @Test
    void c2T23_newProjectHandoffJournalPreCommitFailureCleansUpJournalAndReleasesBarrier() throws Exception {
        Path worldRoot = tempDir.resolve("world_newproj");
        Path dir = worldRoot.resolve("director");
        WorldIdentifier.overrideWorldSavePathForTesting(worldRoot);

        BlockPos p0 = new BlockPos(6, 64, 6);
        Container cA = new Container(UUID.randomUUID(), "NewProjA", ContainerType.GENERAL);
        cA.setLevelKey(OVERWORLD_KEY);
        cA.addBlocks(List.of(p0));
        cA.getBlockStore().add(p0, entry(STONE));
        cA.setState(ContainerState.HIDDEN, false);

        var descriptors = ContainerVisibilityService.captureRestoreDescriptors(List.of(cA), true);
        long handoffId = ProjectWorldHandoffCoordinator.reserveHandoff(WORLD_A, 1L, "new_project_reset");
        String batchId = "new-proj-batch";
        var rec = WorldRestoreJournal.fromDescriptors(batchId, handoffId, WORLD_A, "active", "new_project",
                WorldRestoreJournal.JournalState.PREPARED, descriptors);
        WorldRestoreJournal.save(dir, rec);
        ProjectWorldHandoffCoordinator.attachJournal(handoffId, dir, batchId);

        // Simulate resetToEmpty() failure before commit -> delete PREPARED journal & abort barrier
        assertTrue(WorldRestoreJournal.deleteIfMatches(dir, batchId));
        assertTrue(ProjectWorldHandoffCoordinator.abortBeforeCommit(handoffId, "resetToEmpty failed"));
        assertEquals(ProjectWorldHandoffCoordinator.State.ACTIVE, ProjectWorldHandoffCoordinator.currentState());
        assertEquals(WorldRestoreJournal.LoadStatus.NONE, WorldRestoreJournal.load(dir).status());
    }

    // ==================== C2-T25: 用户修改与待恢复记录冲突时不盲目覆盖用户新方块 [MOCK_WORLD] ====================

    @Test
    void c2T25_userModifiedBlockIsPreservedWhileRemainingAirBlocksAreRestored() throws Exception {
        Path dir = tempDir.resolve("worldA_conflict").resolve("director");
        BlockPos pUserModified = new BlockPos(1, 64, 1);
        BlockPos pAir = new BlockPos(2, 64, 1);
        world.setBlock(OVERWORLD_KEY, pUserModified, DIAMOND_BLOCK); // user placed DIAMOND_BLOCK after exit!
        world.setBlock(OVERWORLD_KEY, pAir, AIR);

        var ce = new WorldRestoreJournal.ContainerEntry(UUID.randomUUID(), "ConflictA", "minecraft:overworld", List.of(
                new WorldRestoreJournal.BlockEntry(pUserModified.asLong(), null, null, STONE),
                new WorldRestoreJournal.BlockEntry(pAir.asLong(), null, null, STONE)));
        var rec = new WorldRestoreJournal.JournalRecord(
                WorldRestoreJournal.FORMAT_VERSION, "batch-conflict-25", 1L,
                WORLD_A.worldIdentity(), WORLD_A.dimensionKey(), "A", "B",
                System.currentTimeMillis(), WorldRestoreJournal.JournalState.COMMITTED_PENDING_RESTORE,
                0, 2, 0, null, List.of(ce));
        WorldRestoreJournal.save(dir, rec);

        ProjectLoadTransaction.recoverWorldRestoreJournalOnWorldStart(dir, WORLD_A);
        tickUntilActive(visibility, 5);

        assertEquals(DIAMOND_BLOCK, world.getBlockStateId(OVERWORLD_KEY, pUserModified),
                "Conflict protection must preserve user's newly placed DIAMOND_BLOCK instead of blindly overwriting with STONE");
        assertEquals(STONE, world.getBlockStateId(OVERWORLD_KEY, pAir),
                "Non-conflicting AIR block must still be restored to STONE");
    }
}
