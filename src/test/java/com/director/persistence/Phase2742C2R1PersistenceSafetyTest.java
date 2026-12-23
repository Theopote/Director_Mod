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
import com.director.util.WorldIdentifier;
import net.minecraft.nbt.NbtCompound;
import net.minecraft.nbt.NbtList;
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

import java.io.ByteArrayOutputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.*;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Phase 2.7.4.2-C.2-R1 持久化恢复安全性、区块异步 IO 屏障、双域提交证明与 10k/50k/100k 性能回归测试。
 * 覆盖：C2R1-T01 ~ C2R1-T09, C2R1-T18 ~ C2R1-T21。
 * 验证层级：UNIT_TEST / MOCK_WORLD（真实 Minecraft StorageIoWorker 磁盘 IO 标注为 MANUAL_REQUIRED）。
 */
class Phase2742C2R1PersistenceSafetyTest {

    private static final RegistryKey<World> OVERWORLD_KEY =
            RegistryKey.of(RegistryKeys.WORLD, Identifier.of("minecraft", "overworld"));
    private static final ProjectWorldBinding.Binding WORLD_A = ProjectWorldBinding.Binding.reliable(
            "world-uuid:aaaa2742-c2r1-0000-0000-000000000001", "minecraft:overworld", "WorldR1", "sess-r1-a1");
    private static final String AIR = ContainerVisibilityService.WorldBlockAccess.AIR_STATE_ID;
    private static final String STONE = "minecraft:stone";

    @TempDir
    Path tempDir;

    private MockWorld world;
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
        world = new MockWorld(OVERWORLD_KEY);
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
        ProjectWorldBinding.overrideForTesting(null);
        WorldIdentifier.overrideWorldSavePathForTesting(null);
        WorldIdentifier.clearCache();
        PersistenceSaveStatus.resetForTests();
    }

    static BlockStore.Entry testEntry(String stateId) {
        NbtCompound nbt = new NbtCompound();
        nbt.putString(ContainerVisibilityService.WorldBlockAccess.TEST_STATE_NBT_KEY, stateId);
        return new BlockStore.Entry(null, nbt);
    }

    static final class MockWorld implements ContainerVisibilityService.WorldBlockAccess {
        private final Set<RegistryKey<World>> worlds = new HashSet<>();
        private final Map<RegistryKey<World>, Map<BlockPos, String>> blocks = new ConcurrentHashMap<>();
        private int writes = 0;

        @SafeVarargs
        MockWorld(RegistryKey<World>... keys) {
            for (RegistryKey<World> k : keys) {
                worlds.add(k);
                blocks.put(k, new ConcurrentHashMap<>());
            }
        }

        void setBlock(BlockPos pos, String state) {
            blocks.get(OVERWORLD_KEY).put(pos.toImmutable(), state);
        }

        @Override public boolean hasWorld(RegistryKey<World> levelKey) { return worlds.contains(levelKey); }
        @Override public boolean isChunkLoaded(RegistryKey<World> levelKey, int cx, int cz) { return true; }
        @Override public String getBlockStateId(RegistryKey<World> levelKey, BlockPos pos) {
            return blocks.get(levelKey).getOrDefault(pos.toImmutable(), AIR);
        }
        @Override public boolean setBlockStateId(RegistryKey<World> levelKey, BlockPos pos, String stateId, String ownerTag) {
            blocks.get(levelKey).put(pos.toImmutable(), stateId);
            writes++;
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

    // ==================== C2R1-T01 & C2R1-T03: 异步区块 IO 屏障未完成保留日志，完成后安全清理 [MOCK_WORLD] ====================

    @Test
    void c2r1T01_c2r1T03_asyncChunkIoBarrierRetainsJournalUntilIoCompletesThenDeletesMatchingBatch() {
        Path dir = tempDir.resolve("r1_t01").resolve("director");
        BlockPos p0 = new BlockPos(1, 64, 1);
        Container cA = new Container(UUID.randomUUID(), "IoBarrierA", ContainerType.GENERAL);
        cA.setLevelKey(OVERWORLD_KEY);
        cA.addBlocks(List.of(p0));
        cA.getBlockStore().add(p0, testEntry(STONE));
        cA.setState(ContainerState.HIDDEN, false);
        world.setBlock(p0, AIR);

        CompletableFuture<Void> ioBarrier = new CompletableFuture<>();
        AtomicInteger barrierSubmissions = new AtomicInteger(0);
        visibility.setChunkIoBarrierFactoryForTesting(worlds -> {
            barrierSubmissions.incrementAndGet();
            return ioBarrier;
        });

        ContainerManager liveCm = new ContainerManager();
        liveCm.clear();
        liveCm.addContainer(cA);
        TimelineModel liveModel = newOfflineModel();
        Path arcB = saveEmptyArchive("r1_t01_b.director", 30f);

        assertTrue(DirectorProjectArchive.loadArchive(
                arcB, liveModel, liveModel.getViewportState(), liveCm, WORLD_A, dir, null,
                DirectorProjectArchive.ArchiveLimits.DEFAULT, ProjectLoadTransaction.CommitHooks.NOOP).success());

        // Tick 1 & 2: block restored in memory, IO barrier submitted ONCE but not yet complete!
        visibility.tick();
        visibility.tick();
        assertEquals(STONE, world.getBlockStateId(OVERWORLD_KEY, p0));
        assertEquals(1, barrierSubmissions.get(), "IO barrier must be submitted once, not re-submitted every tick");
        assertTrue(ProjectWorldHandoffCoordinator.currentStatusSnapshot().awaitingChunkPersistence());
        assertTrue(ProjectWorldHandoffCoordinator.isWorldMutationBlocked());
        var onDisk = WorldRestoreJournal.load(dir);
        assertEquals(WorldRestoreJournal.LoadStatus.LOADED, onDisk.status(),
                "Journal must NOT be deleted while StorageIoWorker IO barrier is still pending");
        assertEquals(WorldRestoreJournal.JournalState.AWAITING_CHUNK_PERSISTENCE, onDisk.record().state());

        // C2R1-T03: Complete async IO barrier -> journal deleted and barrier unlocked to ACTIVE
        ioBarrier.complete(null);
        visibility.tick();
        assertEquals(ProjectWorldHandoffCoordinator.State.ACTIVE, ProjectWorldHandoffCoordinator.currentState());
        assertEquals(WorldRestoreJournal.LoadStatus.NONE, WorldRestoreJournal.load(dir).status());
    }

    // ==================== C2R1-T02: 区块 IO 屏障失败保留日志并进入 DEGRADED [MOCK_WORLD] ====================

    @Test
    void c2r1T02_failedChunkIoBarrierPreservesJournalAndEntersDegradedState() {
        Path dir = tempDir.resolve("r1_t02").resolve("director");
        BlockPos p0 = new BlockPos(2, 64, 2);
        Container cA = new Container(UUID.randomUUID(), "IoFailA", ContainerType.GENERAL);
        cA.setLevelKey(OVERWORLD_KEY);
        cA.addBlocks(List.of(p0));
        cA.getBlockStore().add(p0, testEntry(STONE));
        cA.setState(ContainerState.HIDDEN, false);
        world.setBlock(p0, AIR);

        visibility.setChunkIoBarrierFactoryForTesting(
                worlds -> CompletableFuture.failedFuture(new IOException("Region file write IO error")));

        ContainerManager liveCm = new ContainerManager();
        liveCm.clear();
        liveCm.addContainer(cA);
        TimelineModel liveModel = newOfflineModel();
        Path arcB = saveEmptyArchive("r1_t02_b.director", 30f);

        assertTrue(DirectorProjectArchive.loadArchive(
                arcB, liveModel, liveModel.getViewportState(), liveCm, WORLD_A, dir, null,
                DirectorProjectArchive.ArchiveLimits.DEFAULT, ProjectLoadTransaction.CommitHooks.NOOP).success());
        visibility.tick();

        assertEquals(ProjectWorldHandoffCoordinator.State.WORLD_RESTORE_DEGRADED,
                ProjectWorldHandoffCoordinator.currentState());
        assertTrue(ProjectWorldHandoffCoordinator.isWorldMutationBlocked());
        var loaded = WorldRestoreJournal.load(dir);
        assertEquals(WorldRestoreJournal.LoadStatus.LOADED, loaded.status(),
                "Journal must be preserved when chunk IO barrier fails");
        assertEquals(WorldRestoreJournal.JournalState.DEGRADED, loaded.record().state());
    }

    // ==================== C2R1-T04 & C2R1-T05: 工程 COMMITTED 后恢复日志晋升失败，保留 pending_switch.json 并在重启后恢复 [MOCK_WORLD] ====================

    @Test
    void c2r1T04_c2r1T05_promotionFailureRetainsCommitProofAndRecoversAfterFreshRestart() {
        Path dir = tempDir.resolve("r1_t04").resolve("director");
        BlockPos p0 = new BlockPos(3, 64, 3);
        Container cA = new Container(UUID.randomUUID(), "PromoFailA", ContainerType.GENERAL);
        cA.setLevelKey(OVERWORLD_KEY);
        cA.addBlocks(List.of(p0));
        cA.getBlockStore().add(p0, testEntry(STONE));
        cA.setState(ContainerState.HIDDEN, false);
        world.setBlock(p0, AIR);

        // Allow 1st save (PREPARED), FAIL 2nd save (COMMITTED_PENDING_RESTORE promotion)!
        AtomicInteger journalSaves = new AtomicInteger(0);
        WorldRestoreJournal.setWriteHookForTesting(target -> {
            if (journalSaves.incrementAndGet() == 2) {
                throw new IOException("Simulated disk fault during PREPARED -> COMMITTED_PENDING_RESTORE promotion");
            }
        });

        ContainerManager liveCm = new ContainerManager();
        liveCm.clear();
        liveCm.addContainer(cA);
        TimelineModel liveModel = newOfflineModel();
        Path arcB = saveEmptyArchive("r1_t04_b.director", 50f);

        // Also hold IO barrier so process "crashes" before draining finishes
        CompletableFuture<Void> neverDone = new CompletableFuture<>();
        visibility.setChunkIoBarrierFactoryForTesting(worlds -> neverDone);

        var res = DirectorProjectArchive.loadArchive(
                arcB, liveModel, liveModel.getViewportState(), liveCm, WORLD_A, dir, null,
                DirectorProjectArchive.ArchiveLimits.DEFAULT, ProjectLoadTransaction.CommitHooks.NOOP);
        assertTrue(res.success(), "COMMITTED Project B must not roll back");
        assertEquals(50f, liveModel.getDuration(), 1e-4f);

        // C2R1-T04: pending_switch.json (COMMITTED + restoreBatchId) MUST still exist on disk as commit proof!
        Path txJournal = dir.resolve(ProjectLoadTransaction.TX_DIR_NAME).resolve(ProjectLoadTransaction.TX_JOURNAL_NAME);
        assertTrue(Files.isRegularFile(txJournal),
                "pending_switch.json COMMITTED commit proof must NOT be deleted when journal promotion failed");
        assertEquals(WorldRestoreJournal.JournalState.PREPARED, WorldRestoreJournal.load(dir).record().state());

        // C2R1-T05: Simulate immediate JVM crash + fresh service restart!
        WorldRestoreJournal.setWriteHookForTesting(WorldRestoreJournal.WriteHook.NOOP);
        DirectorClient.cleanupSessionOnDisconnect();
        ContainerVisibilityService freshVis = new ContainerVisibilityService(null);
        freshVis.setWorldBlockAccessForTesting(world);
        freshVis.setServerExecutorForTesting(Runnable::run);
        DirectorServices.bindVisibilityService(freshVis);

        var outcome = ProjectLoadTransaction.recoverWorldRestoreJournalOnWorldStart(dir, WORLD_A);
        assertEquals(ProjectLoadTransaction.WorldJournalRecoveryOutcome.RESUMED, outcome,
                "Fresh restart must recognize PREPARED journal via COMMITTED pending_switch.json and resume restore");
        freshVis.tick();
        assertEquals(STONE, world.getBlockStateId(OVERWORLD_KEY, p0));
        assertEquals(ProjectWorldHandoffCoordinator.State.ACTIVE, ProjectWorldHandoffCoordinator.currentState());
        assertEquals(WorldRestoreJournal.LoadStatus.NONE, WorldRestoreJournal.load(dir).status());
    }

    // ==================== C2R1-T06: 启动时 recoverIncompleteTransaction 先于 recoverWorldRestoreJournalOnWorldStart 绝不丢失提交证明 [MOCK_WORLD] ====================

    @Test
    void c2r1T06_recoverIncompleteTransactionFirstPromotesPreparedJournalBeforeCleaningTxFile() throws Exception {
        Path dir = tempDir.resolve("r1_t06").resolve("director");
        BlockPos p0 = new BlockPos(4, 64, 4);
        world.setBlock(p0, AIR);

        var ce = new WorldRestoreJournal.ContainerEntry(UUID.randomUUID(), "OrderA", "minecraft:overworld",
                List.of(new WorldRestoreJournal.BlockEntry(p0.asLong(), null, null, STONE)));
        var preparedRec = new WorldRestoreJournal.JournalRecord(
                WorldRestoreJournal.FORMAT_VERSION, "batch-order-6", 1L,
                WORLD_A.worldIdentity(), WORLD_A.dimensionKey(), "A", "B",
                System.currentTimeMillis(), WorldRestoreJournal.JournalState.PREPARED,
                0, 1, 0, null, List.of(ce));
        WorldRestoreJournal.save(dir, preparedRec);
        assertTrue(ProjectLoadTransaction.writeResetCommitProof(dir, "batch-order-6"));

        // Run recoverIncompleteTransaction FIRST!
        assertEquals(ProjectLoadTransaction.RecoveryOutcome.NO_PENDING,
                ProjectLoadTransaction.recoverIncompleteTransaction(dir));

        // Verify PREPARED journal was promoted to COMMITTED_PENDING_RESTORE BEFORE pending_switch.json was deleted!
        var afterTxClean = WorldRestoreJournal.load(dir);
        assertEquals(WorldRestoreJournal.LoadStatus.LOADED, afterTxClean.status());
        assertEquals(WorldRestoreJournal.JournalState.COMMITTED_PENDING_RESTORE, afterTxClean.record().state());

        // Now recoverWorldRestoreJournalOnWorldStart runs SECOND and restores the block cleanly!
        assertEquals(ProjectLoadTransaction.WorldJournalRecoveryOutcome.RESUMED,
                ProjectLoadTransaction.recoverWorldRestoreJournalOnWorldStart(dir, WORLD_A));
        visibility.tick();
        assertEquals(STONE, world.getBlockStateId(OVERWORLD_KEY, p0));
        assertEquals(ProjectWorldHandoffCoordinator.State.ACTIVE, ProjectWorldHandoffCoordinator.currentState());
    }

    // ==================== C2R1-T07 ~ C2R1-T09: 新建工程提交前/提交后异常与崩溃重启真实恢复决策 [MOCK_WORLD] ====================

    @Test
    void c2r1T07_c2r1T08_c2r1T09_newProjectCommitProofCoversPreCommitAndPostCommitCrashRestart() throws Exception {
        Path dir = tempDir.resolve("r1_newproj").resolve("director");
        BlockPos p0 = new BlockPos(5, 64, 5);
        world.setBlock(p0, AIR);

        // C2R1-T07: Pre-commit failure (no commit proof written) -> restart discards PREPARED journal without touching world
        var ce = new WorldRestoreJournal.ContainerEntry(UUID.randomUUID(), "NewProjC", "minecraft:overworld",
                List.of(new WorldRestoreJournal.BlockEntry(p0.asLong(), null, null, STONE)));
        var prep1 = new WorldRestoreJournal.JournalRecord(
                WorldRestoreJournal.FORMAT_VERSION, "batch-np-pre", 1L,
                WORLD_A.worldIdentity(), WORLD_A.dimensionKey(), "A", "new_project",
                System.currentTimeMillis(), WorldRestoreJournal.JournalState.PREPARED,
                0, 1, 0, null, List.of(ce));
        WorldRestoreJournal.save(dir, prep1);
        assertEquals(ProjectLoadTransaction.WorldJournalRecoveryOutcome.DISCARDED_UNCOMMITTED,
                ProjectLoadTransaction.recoverWorldRestoreJournalOnWorldStart(dir, WORLD_A));
        assertEquals(AIR, world.getBlockStateId(OVERWORLD_KEY, p0));

        // C2R1-T08 & C2R1-T09: Post-commit (writeResetCommitProof succeeded, promotion failed, JVM crashed & restarted!)
        var prep2 = new WorldRestoreJournal.JournalRecord(
                WorldRestoreJournal.FORMAT_VERSION, "batch-np-post", 2L,
                WORLD_A.worldIdentity(), WORLD_A.dimensionKey(), "A", "new_project",
                System.currentTimeMillis(), WorldRestoreJournal.JournalState.PREPARED,
                0, 1, 0, null, List.of(ce));
        WorldRestoreJournal.save(dir, prep2);
        assertTrue(ProjectLoadTransaction.writeResetCommitProof(dir, "batch-np-post"));

        // Fresh restart -> MUST promote & restore p0 to STONE!
        assertEquals(ProjectLoadTransaction.WorldJournalRecoveryOutcome.RESUMED,
                ProjectLoadTransaction.recoverWorldRestoreJournalOnWorldStart(dir, WORLD_A));
        visibility.tick();
        assertEquals(STONE, world.getBlockStateId(OVERWORLD_KEY, p0));
        assertEquals(ProjectWorldHandoffCoordinator.State.ACTIVE, ProjectWorldHandoffCoordinator.currentState());
    }

    // ==================== C2R1-T18: 旧恢复批次不能删除新日志 [UNIT_TEST] ====================

    @Test
    void c2r1T18_staleBatchIdCannotDeleteNewerJournalOnDisk() throws Exception {
        Path dir = tempDir.resolve("r1_t18").resolve("director");
        var newer = new WorldRestoreJournal.JournalRecord(
                WorldRestoreJournal.FORMAT_VERSION, "batch-new-2", 2L,
                WORLD_A.worldIdentity(), WORLD_A.dimensionKey(), "B", "C",
                System.currentTimeMillis(), WorldRestoreJournal.JournalState.COMMITTED_PENDING_RESTORE,
                0, 1, 0, null, List.of());
        WorldRestoreJournal.save(dir, newer);

        assertFalse(WorldRestoreJournal.deleteIfMatches(dir, "batch-old-1"),
                "Old batch must NEVER delete a newer restore journal");
        assertEquals(WorldRestoreJournal.LoadStatus.LOADED, WorldRestoreJournal.load(dir).status());
        assertEquals("batch-new-2", WorldRestoreJournal.load(dir).record().restoreBatchId());
    }

    // ==================== C2R1-T19: 损坏主日志绝不覆盖唯一有效 .prev 备份，且不自动重放旧备份 [UNIT_TEST] ====================

    @Test
    void c2r1T19_corruptedMainJournalDoesNotOverwriteValidPrevBackupAndIsNotAutoReplayed() throws Exception {
        Path dir = tempDir.resolve("r1_t19").resolve("director");
        var rec1 = new WorldRestoreJournal.JournalRecord(
                WorldRestoreJournal.FORMAT_VERSION, "batch-v1", 1L,
                WORLD_A.worldIdentity(), WORLD_A.dimensionKey(), "A", "B",
                System.currentTimeMillis(), WorldRestoreJournal.JournalState.COMMITTED_PENDING_RESTORE,
                0, 1, 0, null, List.of());
        WorldRestoreJournal.save(dir, rec1);
        var rec2 = rec1.withState(WorldRestoreJournal.JournalState.DRAINING, 0, 1, null);
        WorldRestoreJournal.save(dir, rec2);

        // .prev now holds valid rec1
        Path prevFile = WorldRestoreJournal.backupFileFor(dir);
        byte[] validPrevBytes = Files.readAllBytes(prevFile);
        assertEquals("batch-v1", WorldRestoreJournal.decodeEnvelope(validPrevBytes).restoreBatchId());

        // Corrupt main journal file
        Path mainFile = WorldRestoreJournal.journalFileFor(dir);
        Files.write(mainFile, new byte[]{0x00, 0x01, 0x02, 0x03});

        // Load rejects corrupted main journal (does NOT silently replay .prev!)
        assertEquals(WorldRestoreJournal.LoadStatus.CORRUPTED, WorldRestoreJournal.load(dir).status());

        // Saving a new valid record must NOT overwrite valid .prev with the corrupted main bytes!
        var rec3 = new WorldRestoreJournal.JournalRecord(
                WorldRestoreJournal.FORMAT_VERSION, "batch-v3", 3L,
                WORLD_A.worldIdentity(), WORLD_A.dimensionKey(), "B", "C",
                System.currentTimeMillis(), WorldRestoreJournal.JournalState.COMMITTED_PENDING_RESTORE,
                0, 1, 0, null, List.of());
        WorldRestoreJournal.save(dir, rec3);
        assertArrayEquals(validPrevBytes, Files.readAllBytes(prevFile),
                "Corrupted main file must never overwrite the last valid .prev backup");
    }

    // ==================== C2R1-T20: 损坏或超大 payload 安全拒绝 [UNIT_TEST] ====================

    @Test
    void c2r1T20_oversizedOrTruncatedPayloadRejectedSafelyWithoutUnboundedAllocation() throws Exception {
        ByteArrayOutputStream baos = new ByteArrayOutputStream();
        try (DataOutputStream dos = new DataOutputStream(baos)) {
            dos.write(new byte[]{'D', 'W', 'J', 'R'});
            dos.writeInt(WorldRestoreJournal.FORMAT_VERSION);
            dos.writeInt(32);
            dos.write(new byte[32]);
            dos.writeInt(Integer.MAX_VALUE); // malicious huge payload length!
            dos.write(new byte[]{1, 2, 3, 4});
        }
        assertThrows(IOException.class, () -> WorldRestoreJournal.decodeEnvelope(baos.toByteArray()));
        assertThrows(IOException.class, () -> WorldRestoreJournal.decodeEnvelope(new byte[]{1, 2}));
    }

    // ==================== C2R1-T21: 10k / 50k / 100k + 混合 BlockEntity 完整性能测试 [MOCK_WORLD] ====================

    @Test
    void c2r1T21_full10k50k100kAndMixedBlockEntityPerformanceBenchmarks() throws Exception {
        final int budgetPerTick = 3000;
        visibility.setBlockBudgetOverrideForTesting(budgetPerTick);

        // 1) Pure block scales: 10k, 50k, 100k (FULL drain for ALL THREE!)
        for (int n : new int[]{10_000, 50_000, 100_000}) {
            runFullScaleBenchmark("pure_" + n, n, 0, budgetPerTick);
        }
        // 2) Mixed container: 10,000 blocks including 500 Chest BlockEntities with Items NBT
        runFullScaleBenchmark("mixed_10k_500be", 10_000, 500, budgetPerTick);
    }

    private void runFullScaleBenchmark(String label, int totalBlocks, int beCount, int budgetPerTick) throws Exception {
        Path dir = tempDir.resolve("perf_" + label).resolve("director");
        List<WorldRestoreJournal.BlockEntry> entries = new ArrayList<>(totalBlocks);
        for (int i = 0; i < totalBlocks; i++) {
            BlockPos pos = new BlockPos(i % 256, 64 + (i / 65536), (i / 256) % 256);
            NbtCompound beNbt = null;
            if (i < beCount) {
                beNbt = new NbtCompound();
                NbtList items = new NbtList();
                NbtCompound item = new NbtCompound();
                item.putByte("Slot", (byte) 0);
                item.putString("id", "minecraft:diamond");
                item.putInt("count", 16);
                items.add(item);
                beNbt.put("Items", items);
            }
            entries.add(new WorldRestoreJournal.BlockEntry(pos.asLong(), null, beNbt,
                    i < beCount ? "minecraft:chest" : STONE));
            world.setBlock(pos, AIR);
        }
        var ce = new WorldRestoreJournal.ContainerEntry(UUID.randomUUID(), label, "minecraft:overworld", entries);
        var rec = new WorldRestoreJournal.JournalRecord(
                WorldRestoreJournal.FORMAT_VERSION, "bench-" + label, 1L,
                WORLD_A.worldIdentity(), WORLD_A.dimensionKey(), "A", "B",
                System.currentTimeMillis(), WorldRestoreJournal.JournalState.COMMITTED_PENDING_RESTORE,
                0, totalBlocks, 0, null, List.of(ce));

        Runtime rt = Runtime.getRuntime();
        long memBefore = rt.totalMemory() - rt.freeMemory();

        long tEnc0 = System.nanoTime();
        byte[] encoded = WorldRestoreJournal.encodeEnvelope(rec);
        long encMs = (System.nanoTime() - tEnc0) / 1_000_000L;

        long tDec0 = System.nanoTime();
        var decoded = WorldRestoreJournal.decodeEnvelope(encoded);
        long decMs = (System.nanoTime() - tDec0) / 1_000_000L;

        long tSave0 = System.nanoTime();
        WorldRestoreJournal.save(dir, rec);
        long saveMs = (System.nanoTime() - tSave0) / 1_000_000L;

        long handoffId = ProjectWorldHandoffCoordinator.reserveHandoff(WORLD_A, 1L, label);
        ProjectWorldHandoffCoordinator.attachJournal(handoffId, dir, rec.restoreBatchId());
        ProjectWorldHandoffCoordinator.markFileTransactionCommitted(handoffId, 2L);
        visibility.submitHandoffRestoreBatch(handoffId, WORLD_A.sessionToken(), decoded.toRestoreDescriptors(), true);

        int ticks = 0;
        int maxWritesPerTick = 0;
        double maxTickMs = 0.0;
        long tDrain0 = System.nanoTime();
        while (ProjectWorldHandoffCoordinator.currentState() == ProjectWorldHandoffCoordinator.State.HANDOFF_DRAINING) {
            int beforeWrites = world.writes;
            long tickStart = System.nanoTime();
            visibility.tick();
            double tickMs = (System.nanoTime() - tickStart) / 1_000_000.0;
            maxTickMs = Math.max(maxTickMs, tickMs);
            int delta = world.writes - beforeWrites;
            maxWritesPerTick = Math.max(maxWritesPerTick, delta);
            assertTrue(delta <= budgetPerTick * 2, "Per-tick writes exceeded bounded budget: " + delta);
            ticks++;
            assertTrue(ticks < 1000, "Must converge in bounded ticks for " + label);
        }
        long drainMs = (System.nanoTime() - tDrain0) / 1_000_000L;
        long memAfter = rt.totalMemory() - rt.freeMemory();
        long memDeltaKb = Math.max(0L, (memAfter - memBefore) / 1024L);

        assertEquals(ProjectWorldHandoffCoordinator.State.ACTIVE, ProjectWorldHandoffCoordinator.currentState());
        assertEquals(WorldRestoreJournal.LoadStatus.NONE, WorldRestoreJournal.load(dir).status());
        System.out.printf("[C2R1-BENCH] label=%s blocks=%d be=%d bytes=%d encMs=%d decMs=%d saveMs=%d drainMs=%d ticks=%d maxWritesPerTick=%d maxTickMs=%.2f approxMemDeltaKB=%d%n",
                label, totalBlocks, beCount, encoded.length, encMs, decMs, saveMs, drainMs, ticks, maxWritesPerTick, maxTickMs, memDeltaKb);
    }
}
