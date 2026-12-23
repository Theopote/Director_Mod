package com.director.persistence;

import com.director.core.DirectorServices;
import com.director.core.container.visibility.ContainerVisibilityService;
import com.director.timeline.model.TimelineModel;
import com.director.timeline.model.TimelineViewportState;
import com.director.timeline.persistence.TimelineModelPersistence;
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

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.*;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Phase 2.7.4.2-C.2-Final 最终收尾故障注入与边界回归测试（F01 ~ F04）。
 * 验证层级：UNIT_TEST / MOCK_WORLD（真实磁盘事务与恢复日志）。
 */
class Phase2742C2FinalSafetyTest {

    private static final RegistryKey<World> OVERWORLD_KEY =
            RegistryKey.of(RegistryKeys.WORLD, Identifier.of("minecraft", "overworld"));
    private static final RegistryKey<World> NETHER_KEY =
            RegistryKey.of(RegistryKeys.WORLD, Identifier.of("minecraft", "the_nether"));
    private static final ProjectWorldBinding.Binding WORLD_A = ProjectWorldBinding.Binding.reliable(
            "world-uuid:aaaa2742-c2fn-0000-0000-000000000001", "minecraft:overworld", "WorldFinal", "sess-fn-a1");
    private static final String AIR = ContainerVisibilityService.WorldBlockAccess.AIR_STATE_ID;

    @TempDir
    Path tempDir;

    private FinalMockWorld world;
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
        world = new FinalMockWorld(OVERWORLD_KEY, NETHER_KEY);
        visibility = new ContainerVisibilityService(null);
        visibility.setWorldBlockAccessForTesting(world);
        visibility.setServerExecutorForTesting(Runnable::run);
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

    static final class FinalMockWorld implements ContainerVisibilityService.WorldBlockAccess {
        private final Set<RegistryKey<World>> worlds = new HashSet<>();
        private final Map<RegistryKey<World>, Map<BlockPos, String>> states = new ConcurrentHashMap<>();
        private final Map<RegistryKey<World>, Map<BlockPos, NbtCompound>> beNbts = new ConcurrentHashMap<>();
        private volatile boolean failCapture = false;
        private int blockWrites = 0;
        private int nbtWrites = 0;

        @SafeVarargs
        FinalMockWorld(RegistryKey<World>... keys) {
            for (RegistryKey<World> k : keys) {
                worlds.add(k);
                states.put(k, new ConcurrentHashMap<>());
                beNbts.put(k, new ConcurrentHashMap<>());
            }
        }

        void setBlock(RegistryKey<World> level, BlockPos pos, String state, NbtCompound nbt) {
            states.get(level).put(pos.toImmutable(), state);
            if (nbt != null) beNbts.get(level).put(pos.toImmutable(), nbt.copy());
            else beNbts.get(level).remove(pos.toImmutable());
        }

        @Override public boolean hasWorld(RegistryKey<World> levelKey) { return worlds.contains(levelKey); }
        @Override public boolean isChunkLoaded(RegistryKey<World> levelKey, int cx, int cz) { return true; }
        @Override public String getBlockStateId(RegistryKey<World> levelKey, BlockPos pos) {
            return states.get(levelKey).getOrDefault(pos.toImmutable(), AIR);
        }
        @Override public boolean setBlockStateId(RegistryKey<World> levelKey, BlockPos pos, String stateId, String ownerTag) {
            states.get(levelKey).put(pos.toImmutable(), stateId);
            blockWrites++;
            return true;
        }
        @Override public NbtCompound getBlockEntityNbt(RegistryKey<World> levelKey, BlockPos pos) {
            NbtCompound n = beNbts.get(levelKey).get(pos.toImmutable());
            return n == null ? null : n.copy();
        }
        @Override public NbtCompound captureAuthoritativeBlockEntityNbt(RegistryKey<World> levelKey, BlockPos pos) {
            return failCapture ? null : getBlockEntityNbt(levelKey, pos);
        }
        @Override public boolean setBlockEntityNbt(RegistryKey<World> levelKey, BlockPos pos, NbtCompound nbt, String ownerTag) {
            beNbts.get(levelKey).put(pos.toImmutable(), nbt.copy());
            nbtWrites++;
            return true;
        }
    }

    private static NbtCompound chestWith(String itemId, int count) {
        NbtCompound nbt = new NbtCompound();
        NbtList items = new NbtList();
        NbtCompound item = new NbtCompound();
        item.putByte("Slot", (byte) 0);
        item.putString("id", itemId);
        item.putInt("count", count);
        items.add(item);
        nbt.put("Items", items);
        return nbt;
    }

    // ==================== F01: resetToEmpty 后、COMMITTED 证明写入前崩溃 -> 回滚原工程 A 并清理未提交恢复日志 ====================

    @Test
    void f01_crashAfterResetToEmptyBeforeCommitProofRollsBackTimelineToProjectAAndDiscardsPreparedJournal() throws Exception {
        Path worldRoot = tempDir.resolve("f01_crash_window");
        Path dir = worldRoot.resolve("director");
        Files.createDirectories(dir);
        Path timelineFile = dir.resolve("timeline_model.json");

        // Save original Project A (duration=42s) to disk
        TimelineModel projA = new TimelineModel(new TimelineViewportState(), false);
        projA.setDuration(42f);
        WorldJsonFile.write(timelineFile, TimelineModelPersistence.toCompactJson(
                TimelineModelPersistence.toDTO(projA, projA.getViewportState())));

        // Step 1: beginResetTransaction (backs up timeline_model.json as IN_PROGRESS) + save PREPARED restore journal
        String batchId = "reset-crash-batch-1";
        assertTrue(ProjectLoadTransaction.beginResetTransaction(dir, batchId));
        BlockPos p0 = new BlockPos(1, 64, 1);
        world.setBlock(OVERWORLD_KEY, p0, AIR, null);
        var ce = new WorldRestoreJournal.ContainerEntry(UUID.randomUUID(), "OldA", "minecraft:overworld",
                List.of(new WorldRestoreJournal.BlockEntry(p0.asLong(), null, null, "minecraft:stone")));
        WorldRestoreJournal.save(dir, new WorldRestoreJournal.JournalRecord(
                WorldRestoreJournal.FORMAT_VERSION, batchId, 1L,
                WORLD_A.worldIdentity(), WORLD_A.dimensionKey(), "active", "new_project",
                System.currentTimeMillis(), WorldRestoreJournal.JournalState.PREPARED,
                0, 1, 0, null, List.of(ce)));

        // Step 2: model.resetToEmpty(timelineFile) overwrites timeline_model.json on disk to default empty!
        assertTrue(projA.resetToEmpty(timelineFile));

        // SIMULATED CRASH HERE: before writeResetCommitProof!
        // Clear thread-local state to simulate fresh JVM restart
        ProjectLoadTransaction.clearResetCommitProof(tempDir.resolve("nonexistent"), "unused");
        // On restart: recoverIncompleteTransaction rolls back timeline_model.json to Project A (42s),
        // and recoverWorldRestoreJournalOnWorldStart discards the uncommitted PREPARED journal!
        assertEquals(ProjectLoadTransaction.RecoveryOutcome.RECOVERED,
                ProjectLoadTransaction.recoverIncompleteTransaction(dir));
        assertEquals(ProjectLoadTransaction.WorldJournalRecoveryOutcome.DISCARDED_UNCOMMITTED,
                ProjectLoadTransaction.recoverWorldRestoreJournalOnWorldStart(dir, WORLD_A));

        String rolledBackJson = Files.readString(timelineFile);
        TimelineModel reloaded = TimelineModelPersistence.decodeToStagingStrict(
                TimelineModelPersistence.fromJson(rolledBackJson));
        assertEquals(42f, reloaded.getDuration(), 1e-4f,
                "Project A timeline_model.json must be rolled back intact after mid-reset crash");
        assertEquals(AIR, world.getBlockStateId(OVERWORLD_KEY, p0));
    }

    // ==================== F01: 绝不覆盖或误删其他批次的未解决事务 ====================

    @Test
    void f01_resetTransactionHelpersRefuseToOverwriteOrDeleteForeignTransaction() throws Exception {
        Path dir = tempDir.resolve("f01_foreign").resolve("director");
        assertTrue(ProjectLoadTransaction.beginResetTransaction(dir, "batch-foreign"));

        assertFalse(ProjectLoadTransaction.beginResetTransaction(dir, "batch-mine"),
                "Must refuse to start reset transaction when another unresolved transaction exists");
        assertFalse(ProjectLoadTransaction.writeResetCommitProof(dir, "batch-mine"),
                "Must refuse to overwrite foreign IN_PROGRESS pending_switch.json");
        assertFalse(ProjectLoadTransaction.clearResetCommitProof(dir, "batch-mine"),
                "Must refuse to delete foreign pending_switch.json with mismatched batchId");
        assertTrue(ProjectLoadTransaction.hasUnresolvedTransaction(dir));
    }

    // ==================== F02: 同方块类型但无法读取当前 BlockEntity NBT -> 保守跳过覆盖 ====================

    @Test
    void f02_unreadableBlockEntityNbtOnSameBlockStateConservativelySkipsOverwrite() throws Exception {
        Path dir = tempDir.resolve("f02_unknown_nbt").resolve("director");
        BlockPos pos = new BlockPos(5, 64, 5);
        world.setBlock(OVERWORLD_KEY, pos, "minecraft:chest", chestWith("minecraft:diamond", 64));
        world.failCapture = true; // simulate live BlockEntity NBT unreadable (returns null)!

        var ce = new WorldRestoreJournal.ContainerEntry(UUID.randomUUID(), "ChestF02", "minecraft:overworld",
                List.of(new WorldRestoreJournal.BlockEntry(pos.asLong(), null, chestWith("minecraft:cobblestone", 1), "minecraft:chest")));
        WorldRestoreJournal.save(dir, new WorldRestoreJournal.JournalRecord(
                WorldRestoreJournal.FORMAT_VERSION, "batch-f02-unknown", 1L,
                WORLD_A.worldIdentity(), WORLD_A.dimensionKey(), "A", "B",
                System.currentTimeMillis(), WorldRestoreJournal.JournalState.COMMITTED_PENDING_RESTORE,
                0, 1, 0, null, List.of(ce)));

        ProjectLoadTransaction.recoverWorldRestoreJournalOnWorldStart(dir, WORLD_A);
        for (int i = 0; i < 5 && ProjectWorldHandoffCoordinator.currentState() != ProjectWorldHandoffCoordinator.State.ACTIVE; i++) {
            visibility.tick();
        }

        assertEquals(0, world.blockWrites, "Must not overwrite chest when live NBT cannot be confirmed");
        assertEquals(0, world.nbtWrites, "Must not overwrite chest NBT when live NBT capture returned null");
        assertNotNull(ProjectWorldHandoffCoordinator.lastConflictSummary());
        assertTrue(ProjectWorldHandoffCoordinator.lastConflictSummary().contains("无法读取当前方块实体NBT"));
    }

    // ==================== F02: 从 AIR 正常恢复箱子路径不受保守守卫影响 ====================

    @Test
    void f02_normalRestoreFromAirStillRestoresChestAndInventoryCompletely() throws Exception {
        Path dir = tempDir.resolve("f02_air_normal").resolve("director");
        BlockPos pos = new BlockPos(6, 64, 6);
        world.setBlock(OVERWORLD_KEY, pos, AIR, null);
        NbtCompound expected = chestWith("minecraft:emerald", 32);

        var ce = new WorldRestoreJournal.ContainerEntry(UUID.randomUUID(), "ChestAir", "minecraft:overworld",
                List.of(new WorldRestoreJournal.BlockEntry(pos.asLong(), null, expected, "minecraft:chest")));
        WorldRestoreJournal.save(dir, new WorldRestoreJournal.JournalRecord(
                WorldRestoreJournal.FORMAT_VERSION, "batch-f02-air", 1L,
                WORLD_A.worldIdentity(), WORLD_A.dimensionKey(), "A", "B",
                System.currentTimeMillis(), WorldRestoreJournal.JournalState.COMMITTED_PENDING_RESTORE,
                0, 1, 0, null, List.of(ce)));

        ProjectLoadTransaction.recoverWorldRestoreJournalOnWorldStart(dir, WORLD_A);
        for (int i = 0; i < 5 && ProjectWorldHandoffCoordinator.currentState() != ProjectWorldHandoffCoordinator.State.ACTIVE; i++) {
            visibility.tick();
        }

        assertEquals("minecraft:chest", world.getBlockStateId(OVERWORLD_KEY, pos));
        assertEquals(expected, world.getBlockEntityNbt(OVERWORLD_KEY, pos));
        assertNull(ProjectWorldHandoffCoordinator.lastConflictSummary());
    }

    // ==================== F03: IO 屏障 Future 被取消 -> 保留日志并进入 DEGRADED ====================

    @Test
    void f03_cancelledChunkIoBarrierTransitionsToDegradedAndPreservesJournal() throws Exception {
        Path dir = tempDir.resolve("f03_cancel").resolve("director");
        BlockPos pos = new BlockPos(7, 64, 7);
        world.setBlock(OVERWORLD_KEY, pos, AIR, null);

        CompletableFuture<Void> cancelled = new CompletableFuture<>();
        cancelled.cancel(true);
        visibility.setChunkIoBarrierFactoryForTesting(worlds -> cancelled);

        var ce = new WorldRestoreJournal.ContainerEntry(UUID.randomUUID(), "CancelIO", "minecraft:overworld",
                List.of(new WorldRestoreJournal.BlockEntry(pos.asLong(), null, null, "minecraft:stone")));
        WorldRestoreJournal.save(dir, new WorldRestoreJournal.JournalRecord(
                WorldRestoreJournal.FORMAT_VERSION, "batch-f03-cancel", 1L,
                WORLD_A.worldIdentity(), WORLD_A.dimensionKey(), "A", "B",
                System.currentTimeMillis(), WorldRestoreJournal.JournalState.COMMITTED_PENDING_RESTORE,
                0, 1, 0, null, List.of(ce)));

        ProjectLoadTransaction.recoverWorldRestoreJournalOnWorldStart(dir, WORLD_A);
        for (int i = 0; i < 5 && ProjectWorldHandoffCoordinator.currentState() != ProjectWorldHandoffCoordinator.State.WORLD_RESTORE_DEGRADED; i++) {
            visibility.tick();
        }

        assertEquals(ProjectWorldHandoffCoordinator.State.WORLD_RESTORE_DEGRADED,
                ProjectWorldHandoffCoordinator.currentState());
        assertEquals(WorldRestoreJournal.LoadStatus.LOADED, WorldRestoreJournal.load(dir).status());
    }

    // ==================== F03: 多维度恢复时 IO 屏障覆盖全部涉及维度 ====================

    @Test
    void f03_multiDimensionRestoreCoversAllTouchedDimensionsInChunkIoBarrier() throws Exception {
        Path dir = tempDir.resolve("f03_multidim").resolve("director");
        BlockPos pOver = new BlockPos(1, 64, 1);
        BlockPos pNether = new BlockPos(2, 64, 2);
        world.setBlock(OVERWORLD_KEY, pOver, AIR, null);
        world.setBlock(NETHER_KEY, pNether, AIR, null);

        AtomicReference<Set<RegistryKey<World>>> observedDims = new AtomicReference<>();
        visibility.setChunkIoBarrierFactoryForTesting(worlds -> {
            observedDims.set(Set.copyOf(worlds));
            return CompletableFuture.completedFuture(null);
        });

        var c1 = new WorldRestoreJournal.ContainerEntry(UUID.randomUUID(), "OverC", "minecraft:overworld",
                List.of(new WorldRestoreJournal.BlockEntry(pOver.asLong(), null, null, "minecraft:stone")));
        var c2 = new WorldRestoreJournal.ContainerEntry(UUID.randomUUID(), "NetherC", "minecraft:the_nether",
                List.of(new WorldRestoreJournal.BlockEntry(pNether.asLong(), null, null, "minecraft:netherrack")));
        WorldRestoreJournal.save(dir, new WorldRestoreJournal.JournalRecord(
                WorldRestoreJournal.FORMAT_VERSION, "batch-f03-multidim", 1L,
                WORLD_A.worldIdentity(), WORLD_A.dimensionKey(), "A", "B",
                System.currentTimeMillis(), WorldRestoreJournal.JournalState.COMMITTED_PENDING_RESTORE,
                0, 2, 0, null, List.of(c1, c2)));

        ProjectLoadTransaction.recoverWorldRestoreJournalOnWorldStart(dir, WORLD_A);
        for (int i = 0; i < 5 && ProjectWorldHandoffCoordinator.currentState() != ProjectWorldHandoffCoordinator.State.ACTIVE; i++) {
            visibility.tick();
        }

        assertEquals(Set.of(OVERWORLD_KEY, NETHER_KEY), observedDims.get(),
                "Chunk IO barrier must cover every dimension touched by the restore batch");
        assertEquals(ProjectWorldHandoffCoordinator.State.ACTIVE, ProjectWorldHandoffCoordinator.currentState());
    }
}
