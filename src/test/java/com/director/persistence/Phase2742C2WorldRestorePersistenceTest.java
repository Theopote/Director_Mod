package com.director.persistence;

import com.director.core.DirectorServices;
import com.director.core.container.BlockStore;
import com.director.core.container.Container;
import com.director.core.container.ContainerManager;
import com.director.core.container.ContainerState;
import com.director.core.container.ContainerType;
import com.director.core.container.persistence.ContainerPersistence;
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

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Phase 2.7.4.2-C.2 持久化恢复日志、原子写入、区块持久化门禁、编码缓存与大规模容器预算测试。
 * 覆盖：C2-T01, C2-T02, C2-T03, C2-T04, C2-T05, C2-T15, C2-T22, C2-T24, C2-T26。
 * 验证层级：UNIT_TEST / MOCK_WORLD（不替代真机 Minecraft ServerWorld 验收）。
 */
class Phase2742C2WorldRestorePersistenceTest {

    private static final RegistryKey<World> OVERWORLD_KEY =
            RegistryKey.of(RegistryKeys.WORLD, Identifier.of("minecraft", "overworld"));
    private static final ProjectWorldBinding.Binding WORLD_A = ProjectWorldBinding.Binding.reliable(
            "world-uuid:aaaa2742-c200-0000-0000-000000000001", "minecraft:overworld", "WorldA", "sess-c2-a1");
    private static final String AIR = ContainerVisibilityService.WorldBlockAccess.AIR_STATE_ID;
    private static final String STONE = "minecraft:stone";

    @TempDir
    Path tempDir;

    private SimpleMockWorld testWorld;
    private ContainerVisibilityService visibility;

    @BeforeAll
    static void initServices() {
        DirectorServices.initialize();
    }

    @BeforeEach
    void setUp() {
        ProjectWorldHandoffCoordinator.resetForTests();
        WorldRestoreJournal.setWriteHookForTesting(WorldRestoreJournal.WriteHook.NOOP);
        ProjectWorldBinding.overrideForTesting(WORLD_A);
        testWorld = new SimpleMockWorld(OVERWORLD_KEY);
        visibility = new ContainerVisibilityService(null);
        visibility.setWorldBlockAccessForTesting(testWorld);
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

    static BlockStore.Entry testEntry(String stateId, NbtCompound extraBeNbt) {
        NbtCompound nbt = extraBeNbt != null ? extraBeNbt.copy() : new NbtCompound();
        nbt.putString(ContainerVisibilityService.WorldBlockAccess.TEST_STATE_NBT_KEY, stateId);
        return new BlockStore.Entry(null, nbt);
    }

    static final class SimpleMockWorld implements ContainerVisibilityService.WorldBlockAccess {
        private final Set<RegistryKey<World>> worlds = new HashSet<>();
        private final Map<RegistryKey<World>, Map<BlockPos, String>> blocks = new ConcurrentHashMap<>();
        private final Map<RegistryKey<World>, Map<BlockPos, NbtCompound>> beNbts = new ConcurrentHashMap<>();
        private int writeCount = 0;

        @SafeVarargs
        SimpleMockWorld(RegistryKey<World>... keys) {
            for (RegistryKey<World> k : keys) {
                worlds.add(k);
                blocks.put(k, new ConcurrentHashMap<>());
                beNbts.put(k, new ConcurrentHashMap<>());
            }
        }

        void setBlock(RegistryKey<World> level, BlockPos pos, String state) {
            blocks.computeIfAbsent(level, k -> new ConcurrentHashMap<>()).put(pos.toImmutable(), state);
        }

        int writeCount() { return writeCount; }

        @Override public boolean hasWorld(RegistryKey<World> levelKey) { return levelKey != null && worlds.contains(levelKey); }
        @Override public boolean isChunkLoaded(RegistryKey<World> levelKey, int chunkX, int chunkZ) { return true; }

        @Override
        public String getBlockStateId(RegistryKey<World> levelKey, BlockPos pos) {
            var map = blocks.get(levelKey);
            return map == null ? AIR : map.getOrDefault(pos.toImmutable(), AIR);
        }

        @Override
        public boolean setBlockStateId(RegistryKey<World> levelKey, BlockPos pos, String stateId, String ownerTag) {
            blocks.computeIfAbsent(levelKey, k -> new ConcurrentHashMap<>()).put(pos.toImmutable(), stateId);
            writeCount++;
            return true;
        }

        @Override
        public NbtCompound getBlockEntityNbt(RegistryKey<World> levelKey, BlockPos pos) {
            var map = beNbts.get(levelKey);
            return map == null ? null : map.get(pos.toImmutable());
        }

        @Override
        public boolean setBlockEntityNbt(RegistryKey<World> levelKey, BlockPos pos, NbtCompound nbt, String ownerTag) {
            beNbts.computeIfAbsent(levelKey, k -> new ConcurrentHashMap<>()).put(pos.toImmutable(), nbt.copy());
            writeCount++;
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

    // ==================== C2-T01: 恢复记录完整序列化与反序列化 [UNIT_TEST] ====================

    @Test
    void c2T01_worldRestoreJournalFullRoundTripWithBlockEntityNbt() throws Exception {
        Path dir = tempDir.resolve("w_t01").resolve("director");
        NbtCompound chestNbt = new NbtCompound();
        NbtList items = new NbtList();
        NbtCompound item = new NbtCompound();
        item.putByte("Slot", (byte) 0);
        item.putString("id", "minecraft:diamond");
        item.putInt("count", 64);
        items.add(item);
        chestNbt.put("Items", items);

        BlockPos p0 = new BlockPos(10, 64, 20);
        Container c = new Container(UUID.randomUUID(), "ChestContainer", ContainerType.GENERAL);
        c.setLevelKey(OVERWORLD_KEY);
        c.addBlocks(List.of(p0));
        c.getBlockStore().add(p0, testEntry("minecraft:chest", chestNbt));
        c.setState(ContainerState.HIDDEN, false);

        var descriptors = ContainerVisibilityService.captureRestoreDescriptors(List.of(c), true);
        var record = WorldRestoreJournal.fromDescriptors(
                "batch-t01", 7L, WORLD_A, "projA", "projB.director",
                WorldRestoreJournal.JournalState.COMMITTED_PENDING_RESTORE, descriptors);
        WorldRestoreJournal.save(dir, record);

        var loaded = WorldRestoreJournal.load(dir);
        assertEquals(WorldRestoreJournal.LoadStatus.LOADED, loaded.status());
        assertEquals("batch-t01", loaded.record().restoreBatchId());
        assertEquals(7L, loaded.record().handoffId());
        assertEquals(WORLD_A.worldIdentity(), loaded.record().worldIdentity());
        assertEquals(WorldRestoreJournal.JournalState.COMMITTED_PENDING_RESTORE, loaded.record().state());
        assertEquals(1, loaded.record().containers().size());
        assertEquals(1, loaded.record().containers().get(0).blocks().size());
        var loadedBlock = loaded.record().containers().get(0).blocks().get(0);
        assertEquals(p0, loadedBlock.pos());
        assertEquals("minecraft:chest", loadedBlock.testStateId());
        assertNotNull(loadedBlock.beNbt());
        assertEquals(1, loadedBlock.beNbt().getList("Items").orElseThrow().size());
    }

    // ==================== C2-T02: 临时文件写入失败保留旧有效记录 [UNIT_TEST] ====================

    @Test
    void c2T02_failedWritePreservesPreviousValidJournalIntact() throws Exception {
        Path dir = tempDir.resolve("w_t02").resolve("director");
        var rec1 = new WorldRestoreJournal.JournalRecord(
                WorldRestoreJournal.FORMAT_VERSION, "batch-valid-1", 1L,
                WORLD_A.worldIdentity(), WORLD_A.dimensionKey(), "A", "B",
                System.currentTimeMillis(), WorldRestoreJournal.JournalState.COMMITTED_PENDING_RESTORE,
                0, 1, 0, null, List.of());
        WorldRestoreJournal.save(dir, rec1);

        WorldRestoreJournal.setWriteHookForTesting(target -> {
            throw new IOException("Simulated disk full during temp write");
        });
        var rec2 = rec1.withState(WorldRestoreJournal.JournalState.DRAINING, 1, 1, null);
        assertThrows(IOException.class, () -> WorldRestoreJournal.save(dir, rec2));

        WorldRestoreJournal.setWriteHookForTesting(WorldRestoreJournal.WriteHook.NOOP);
        var loaded = WorldRestoreJournal.load(dir);
        assertEquals(WorldRestoreJournal.LoadStatus.LOADED, loaded.status());
        assertEquals("batch-valid-1", loaded.record().restoreBatchId());
        assertEquals(WorldRestoreJournal.JournalState.COMMITTED_PENDING_RESTORE, loaded.record().state());
    }

    // ==================== C2-T03: 损坏恢复记录被识别且锁定保护 [UNIT_TEST] ====================

    @Test
    void c2T03_corruptedJournalDetectedPreservedAndLocksDirectorWrites() throws Exception {
        Path dir = tempDir.resolve("w_t03").resolve("director");
        var rec = new WorldRestoreJournal.JournalRecord(
                WorldRestoreJournal.FORMAT_VERSION, "batch-corrupt", 1L,
                WORLD_A.worldIdentity(), WORLD_A.dimensionKey(), "A", "B",
                System.currentTimeMillis(), WorldRestoreJournal.JournalState.COMMITTED_PENDING_RESTORE,
                0, 1, 0, null, List.of());
        WorldRestoreJournal.save(dir, rec);

        // Corrupt a payload byte
        Path file = WorldRestoreJournal.journalFileFor(dir);
        byte[] bytes = Files.readAllBytes(file);
        bytes[bytes.length - 1] ^= 0x5A;
        Files.write(file, bytes);

        var loaded = WorldRestoreJournal.load(dir);
        assertEquals(WorldRestoreJournal.LoadStatus.CORRUPTED, loaded.status());
        assertTrue(Files.exists(file), "Corrupted journal must NEVER be silently deleted");

        var recovery = ProjectLoadTransaction.recoverWorldRestoreJournalOnWorldStart(dir, WORLD_A);
        assertEquals(ProjectLoadTransaction.WorldJournalRecoveryOutcome.CORRUPTED, recovery);
        assertEquals(ProjectWorldHandoffCoordinator.State.WORLD_RESTORE_DEGRADED,
                ProjectWorldHandoffCoordinator.currentState());
        assertTrue(ProjectWorldHandoffCoordinator.isWorldMutationBlocked());
    }

    // ==================== C2-T04: 恢复记录持久化后、工程提交前异常 [MOCK_WORLD] ====================

    @Test
    void c2T04_failureAfterPreparedJournalBeforeCommittedCleansUpPreparedJournalAndPreservesProjectA() {
        Path dir = tempDir.resolve("w_t04").resolve("director");
        BlockPos p0 = new BlockPos(1, 64, 1);
        Container cA = new Container(UUID.randomUUID(), "HiddenA", ContainerType.GENERAL);
        cA.setLevelKey(OVERWORLD_KEY);
        cA.addBlocks(List.of(p0));
        cA.getBlockStore().add(p0, testEntry(STONE, null));
        cA.setState(ContainerState.HIDDEN, false);
        testWorld.setBlock(OVERWORLD_KEY, p0, AIR);

        ContainerManager liveCm = new ContainerManager();
        liveCm.clear();
        liveCm.addContainer(cA);
        TimelineModel liveModel = newOfflineModel();
        liveModel.setDuration(15f);

        Path arcB = saveEmptyArchive("c2_t04_b.director", 40f);
        ProjectLoadTransaction.CommitHooks failBeforeCommit = new ProjectLoadTransaction.CommitHooks() {
            @Override
            public void beforeTimelineDiskWrite(Path target) throws IOException {
                // Verify PREPARED journal was already written BEFORE Stage 4 disk write!
                var loaded = WorldRestoreJournal.load(dir);
                assertEquals(WorldRestoreJournal.LoadStatus.LOADED, loaded.status());
                assertEquals(WorldRestoreJournal.JournalState.PREPARED, loaded.record().state());
                throw new IOException("Simulated pre-COMMITTED failure");
            }
        };

        var res = DirectorProjectArchive.loadArchive(
                arcB, liveModel, liveModel.getViewportState(), liveCm, WORLD_A, dir, null,
                DirectorProjectArchive.ArchiveLimits.DEFAULT, failBeforeCommit);
        assertFalse(res.success());
        assertEquals(15f, liveModel.getDuration(), 1e-4f);
        assertEquals(WorldRestoreJournal.LoadStatus.NONE, WorldRestoreJournal.load(dir).status(),
                "Uncommitted PREPARED journal must be cleaned up on pre-COMMITTED rollback");
        assertEquals(ProjectWorldHandoffCoordinator.State.ACTIVE, ProjectWorldHandoffCoordinator.currentState());
        assertEquals(AIR, testWorld.getBlockStateId(OVERWORLD_KEY, p0), "Project A world state must not be overwritten");
    }

    // ==================== C2-T05: 工程 COMMITTED 后恢复提交异常 [MOCK_WORLD] ====================

    @Test
    void c2T05_postCommitRestoreSubmitExceptionKeepsCommittedFilesAndPersistedDegradedJournal() {
        Path dir = tempDir.resolve("w_t05").resolve("director");
        BlockPos p0 = new BlockPos(2, 64, 2);
        Container cA = new Container(UUID.randomUUID(), "HiddenA5", ContainerType.GENERAL);
        cA.setLevelKey(OVERWORLD_KEY);
        cA.addBlocks(List.of(p0));
        cA.getBlockStore().add(p0, testEntry(STONE, null));
        cA.setState(ContainerState.HIDDEN, false);
        testWorld.setBlock(OVERWORLD_KEY, p0, AIR);

        ContainerManager liveCm = new ContainerManager();
        liveCm.clear();
        liveCm.addContainer(cA);
        TimelineModel liveModel = newOfflineModel();

        Path arcB = saveEmptyArchive("c2_t05_b.director", 55f);
        ProjectLoadTransaction.CommitHooks failSubmit = new ProjectLoadTransaction.CommitHooks() {
            @Override
            public void beforeWorldRestoreHandoffSubmit() throws IOException {
                throw new IOException("Injected post-COMMITTED submit failure");
            }
        };

        var res = DirectorProjectArchive.loadArchive(
                arcB, liveModel, liveModel.getViewportState(), liveCm, WORLD_A, dir, null,
                DirectorProjectArchive.ArchiveLimits.DEFAULT, failSubmit);
        assertTrue(res.success());
        assertTrue(res.worldRestoreDegraded());
        assertEquals(55f, liveModel.getDuration(), 1e-4f);
        assertEquals(ProjectWorldHandoffCoordinator.State.WORLD_RESTORE_DEGRADED,
                ProjectWorldHandoffCoordinator.currentState());

        var loaded = WorldRestoreJournal.load(dir);
        assertEquals(WorldRestoreJournal.LoadStatus.LOADED, loaded.status(),
                "Persisted restore journal must remain on disk after post-COMMITTED submission failure");
        assertEquals(WorldRestoreJournal.JournalState.DEGRADED, loaded.record().state());
    }

    // ==================== C2-T15: 区块尚未持久化时绝不删除唯一恢复记录 [MOCK_WORLD] ====================

    @Test
    void c2T15_journalIsNeverDeletedUntilChunkPersistenceIsConfirmed() {
        Path dir = tempDir.resolve("w_t15").resolve("director");
        BlockPos p0 = new BlockPos(3, 64, 3);
        Container cA = new Container(UUID.randomUUID(), "ChunkPersistA", ContainerType.GENERAL);
        cA.setLevelKey(OVERWORLD_KEY);
        cA.addBlocks(List.of(p0));
        cA.getBlockStore().add(p0, testEntry(STONE, null));
        cA.setState(ContainerState.HIDDEN, false);
        testWorld.setBlock(OVERWORLD_KEY, p0, AIR);

        ContainerManager liveCm = new ContainerManager();
        liveCm.clear();
        liveCm.addContainer(cA);
        TimelineModel liveModel = newOfflineModel();
        Path arcB = saveEmptyArchive("c2_t15_b.director", 25f);

        AtomicBoolean chunkPersisted = new AtomicBoolean(false);
        visibility.setChunkPersistenceVerifierForTesting(chunkPersisted::get);

        assertTrue(DirectorProjectArchive.loadArchive(
                arcB, liveModel, liveModel.getViewportState(), liveCm, WORLD_A, dir, null,
                DirectorProjectArchive.ArchiveLimits.DEFAULT, ProjectLoadTransaction.CommitHooks.NOOP).success());

        // Tick: block is written to memory (STONE), but chunkPersisted == false!
        visibility.tick();
        assertEquals(STONE, testWorld.getBlockStateId(OVERWORLD_KEY, p0));
        assertTrue(ProjectWorldHandoffCoordinator.isWorldMutationBlocked(),
                "Barrier must remain locked while awaiting chunk persistence");
        assertTrue(ProjectWorldHandoffCoordinator.currentStatusSnapshot().awaitingChunkPersistence());
        var loaded = WorldRestoreJournal.load(dir);
        assertEquals(WorldRestoreJournal.LoadStatus.LOADED, loaded.status(),
                "Unique restore journal MUST NOT be deleted before chunk persistence is confirmed");
        assertEquals(WorldRestoreJournal.JournalState.AWAITING_CHUNK_PERSISTENCE, loaded.record().state());

        // Now confirm chunk persistence -> journal deleted and barrier released!
        chunkPersisted.set(true);
        visibility.tick();
        assertEquals(ProjectWorldHandoffCoordinator.State.ACTIVE, ProjectWorldHandoffCoordinator.currentState());
        assertEquals(WorldRestoreJournal.LoadStatus.NONE, WorldRestoreJournal.load(dir).status(),
                "Journal should be deleted only after chunk persistence is confirmed");
    }

    // ==================== C2-T22: 同 UUID 不同实例编码缓存隔离（G5） [UNIT_TEST] ====================

    @Test
    void c2T22_encodingCacheDistinguishesDifferentContainerInstancesWithSameUuidAndStamp() throws Exception {
        UUID sharedId = UUID.randomUUID();
        BlockPos posA = new BlockPos(10, 64, 10);
        BlockPos posB = new BlockPos(20, 64, 20);

        Container cA = new Container(sharedId, "SameStampA", ContainerType.GENERAL);
        cA.addBlocks(List.of(posA));
        ContainerManager cmA = new ContainerManager();
        cmA.clear();
        cmA.addContainer(cA);
        byte[] bytesA = ContainerPersistence.exportToBytes(cmA);

        Container cB = new Container(sharedId, "SameStampB", ContainerType.GENERAL);
        cB.addBlocks(List.of(posB));
        ContainerManager cmB = new ContainerManager();
        cmB.clear();
        cmB.addContainer(cB);
        byte[] bytesB = ContainerPersistence.exportToBytes(cmB);

        ContainerManager decodedB = new ContainerManager();
        decodedB.clear();
        ContainerPersistence.importFromBytesOrClear(bytesB, decodedB);
        Container loadedB = decodedB.getContainer(sharedId);
        assertNotNull(loadedB);
        assertEquals("SameStampB", loadedB.getName(), "Cache must not serve SameStampA for different Container instance");
        assertTrue(loadedB.getBlocksView().contains(posB));
        assertFalse(loadedB.getBlocksView().contains(posA));
        assertTrue(bytesA.length > 0 && bytesB.length > 0);
    }

    // ==================== C2-T26: 恢复记录保存失败时阻止不安全切换 [MOCK_WORLD] ====================

    @Test
    void c2T26_journalSaveFailureBlocksUnsafeProjectSwitchAndPreservesProjectA() {
        Path dir = tempDir.resolve("w_t26").resolve("director");
        BlockPos p0 = new BlockPos(5, 64, 5);
        Container cA = new Container(UUID.randomUUID(), "BlockedSwitchA", ContainerType.GENERAL);
        cA.setLevelKey(OVERWORLD_KEY);
        cA.addBlocks(List.of(p0));
        cA.getBlockStore().add(p0, testEntry(STONE, null));
        cA.setState(ContainerState.HIDDEN, false);

        ContainerManager liveCm = new ContainerManager();
        liveCm.clear();
        liveCm.addContainer(cA);
        TimelineModel liveModel = newOfflineModel();
        liveModel.setDuration(12f);

        Path arcB = saveEmptyArchive("c2_t26_b.director", 88f);
        WorldRestoreJournal.setWriteHookForTesting(target -> {
            throw new IOException("Read-only filesystem simulated");
        });

        var res = DirectorProjectArchive.loadArchive(
                arcB, liveModel, liveModel.getViewportState(), liveCm, WORLD_A, dir, null,
                DirectorProjectArchive.ArchiveLimits.DEFAULT, ProjectLoadTransaction.CommitHooks.NOOP);
        assertFalse(res.success(), "Switch must be blocked when WorldRestoreJournal cannot be persisted");
        assertEquals(12f, liveModel.getDuration(), 1e-4f, "Project A timeline must remain untouched");
        assertNotNull(liveCm.getContainer(cA.getId()), "Project A container must remain untouched");
        assertEquals(ProjectWorldHandoffCoordinator.State.ACTIVE, ProjectWorldHandoffCoordinator.currentState());
        assertFalse(ProjectLoadTransaction.isTransactionActive());
    }

    // ==================== C2-T24: 大型恢复任务分帧预算与 10k / 50k / 100k 性能指标 [MOCK_WORLD] ====================

    @Test
    void c2T24_largeContainerJournalAndBatchedDrainBenchmarks10k50k100k() throws Exception {
        int[] scales = new int[]{10_000, 50_000, 100_000};
        final int budgetPerTick = 3000;
        for (int n : scales) {
            Path dir = tempDir.resolve("bench_" + n).resolve("director");
            List<WorldRestoreJournal.BlockEntry> entries = new ArrayList<>(n);
            for (int i = 0; i < n; i++) {
                BlockPos pos = new BlockPos(i % 200, 64 + (i / 40_000), (i / 200) % 200);
                entries.add(new WorldRestoreJournal.BlockEntry(pos.asLong(), null, null, STONE));
                testWorld.setBlock(OVERWORLD_KEY, pos, AIR);
            }
            var ce = new WorldRestoreJournal.ContainerEntry(UUID.randomUUID(), "Large_" + n, "minecraft:overworld", entries);
            var rec = new WorldRestoreJournal.JournalRecord(
                    WorldRestoreJournal.FORMAT_VERSION, "bench-" + n, 1L,
                    WORLD_A.worldIdentity(), WORLD_A.dimensionKey(), "A", "B",
                    System.currentTimeMillis(), WorldRestoreJournal.JournalState.COMMITTED_PENDING_RESTORE,
                    0, n, 0, null, List.of(ce));

            long tEnc0 = System.nanoTime();
            byte[] encoded = WorldRestoreJournal.encodeEnvelope(rec);
            long encMs = (System.nanoTime() - tEnc0) / 1_000_000L;

            long tDec0 = System.nanoTime();
            var decoded = WorldRestoreJournal.decodeEnvelope(encoded);
            long decMs = (System.nanoTime() - tDec0) / 1_000_000L;
            assertEquals(n, decoded.totalBlocks());

            long tSave0 = System.nanoTime();
            WorldRestoreJournal.save(dir, rec);
            long saveMs = (System.nanoTime() - tSave0) / 1_000_000L;

            // Only run full batched tick drain for 10,000 in unit test to keep suite fast; assert budget cap
            if (n == 10_000) {
                visibility.setBlockBudgetOverrideForTesting(budgetPerTick);
                long handoffId = ProjectWorldHandoffCoordinator.reserveHandoff(WORLD_A, 1L, "bench_10k");
                ProjectWorldHandoffCoordinator.attachJournal(handoffId, dir, rec.restoreBatchId());
                ProjectWorldHandoffCoordinator.markFileTransactionCommitted(handoffId, 2L);
                visibility.submitHandoffRestoreBatch(handoffId, WORLD_A.sessionToken(), decoded.toRestoreDescriptors(), true);

                int ticks = 0;
                int maxPerTick = 0;
                long tDrain0 = System.nanoTime();
                while (ProjectWorldHandoffCoordinator.currentState() == ProjectWorldHandoffCoordinator.State.HANDOFF_DRAINING) {
                    int before = testWorld.writeCount();
                    visibility.tick();
                    int delta = testWorld.writeCount() - before;
                    maxPerTick = Math.max(maxPerTick, delta);
                    assertTrue(delta <= budgetPerTick, "Exceeded per-tick budget: " + delta);
                    ticks++;
                    assertTrue(ticks < 500);
                }
                long drainMs = (System.nanoTime() - tDrain0) / 1_000_000L;
                assertEquals(ProjectWorldHandoffCoordinator.State.ACTIVE, ProjectWorldHandoffCoordinator.currentState());
                assertEquals(WorldRestoreJournal.LoadStatus.NONE, WorldRestoreJournal.load(dir).status());
                System.out.printf("[C2-BENCH] scale=%d bytes=%d encMs=%d decMs=%d saveMs=%d drainMs=%d ticks=%d maxPerTick=%d%n",
                        n, encoded.length, encMs, decMs, saveMs, drainMs, ticks, maxPerTick);
            } else {
                System.out.printf("[C2-BENCH] scale=%d bytes=%d encMs=%d decMs=%d saveMs=%d%n",
                        n, encoded.length, encMs, decMs, saveMs);
                WorldRestoreJournal.deleteIfMatches(dir, rec.restoreBatchId());
            }
        }
    }
}
