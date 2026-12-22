package com.director.persistence;

import com.director.client.DirectorClient;
import com.director.client.WorldPlaySession;
import com.director.core.DirectorServices;
import com.director.core.container.BlockStore;
import com.director.core.container.Container;
import com.director.core.container.ContainerManager;
import com.director.core.container.ContainerState;
import com.director.core.container.ContainerType;
import com.director.core.container.visibility.ContainerVisibilityService;
import com.director.export.video.VideoExportManager;
import com.director.export.video.VideoExportSettings;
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

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Phase 2.7.4.2-C.1 可执行真实方块写入回归测试集（C1-T01 ~ C1-T20）。
 *
 * <p>验证层级标注：全部使用 {@code [MOCK_WORLD]} 可执行内存世界后端（{@link RecordingTestWorld}）
 * 驱动真实的生产 {@link ContainerVisibilityService}、{@link ProjectLoadTransaction} 与
 * {@link ProjectWorldHandoffCoordinator} 状态机、分帧预算、区块等待与写入顺序断言；
 * 不替代真机 Minecraft {@code ServerWorld} 专项验收（{@code [MANUAL_REQUIRED]}）。</p>
 */
class Phase2742C1WorldHandoffTest {

    private static final RegistryKey<World> OVERWORLD_KEY =
            RegistryKey.of(RegistryKeys.WORLD, Identifier.of("minecraft", "overworld"));
    private static final RegistryKey<World> MISSING_WORLD_KEY =
            RegistryKey.of(RegistryKeys.WORLD, Identifier.of("minecraft", "missing_dim"));

    private static final ProjectWorldBinding.Binding WORLD_A = ProjectWorldBinding.Binding.reliable(
            "world-uuid:aaaa2742-c100-0000-0000-000000000001", "minecraft:overworld", "WorldA", "sess-c1-a1");

    private static final String AIR = ContainerVisibilityService.WorldBlockAccess.AIR_STATE_ID;
    private static final String STONE = "minecraft:stone";
    private static final String OAK_PLANKS = "minecraft:oak_planks";
    private static final String BRICKS = "minecraft:bricks";
    private static final String GOLD_BLOCK = "minecraft:gold_block";
    private static final String DIAMOND_BLOCK = "minecraft:diamond_block";

    private static BlockStore.Entry testEntry(String stateId) {
        NbtCompound nbt = new NbtCompound();
        nbt.putString(ContainerVisibilityService.WorldBlockAccess.TEST_STATE_NBT_KEY, stateId);
        return new BlockStore.Entry(null, nbt);
    }

    @TempDir
    Path tempDir;

    private RecordingTestWorld testWorld;
    private ContainerVisibilityService visibility;

    @BeforeAll
    static void initServices() {
        DirectorServices.initialize();
    }

    @BeforeEach
    void setUp() {
        ProjectWorldHandoffCoordinator.resetForTests();
        ProjectWorldBinding.overrideForTesting(WORLD_A);
        testWorld = new RecordingTestWorld(OVERWORLD_KEY);
        visibility = new ContainerVisibilityService(null);
        visibility.setWorldBlockAccessForTesting(testWorld);
        visibility.setServerExecutorForTesting(Runnable::run);
        visibility.setHandoffChunkPollIntervalForTesting(1);
        DirectorServices.bindVisibilityService(visibility);
    }

    @AfterEach
    void tearDown() {
        ProjectWorldHandoffCoordinator.resetForTests();
        DirectorServices.bindVisibilityService(null);
        PlaybackOrchestrator.get().bindModel(null);
        ProjectWorldBinding.overrideForTesting(null);
        WorldIdentifier.overrideWorldSavePathForTesting(null);
        WorldIdentifier.clearCache();
        PersistenceSaveStatus.resetForTests();
    }

    // ==================== 可执行内存世界记录器（[MOCK_WORLD]） ====================

    record WriteEvent(int seq, RegistryKey<World> level, BlockPos pos,
                      String oldState, String newState, String ownerTag) {}

    static final class RecordingTestWorld implements ContainerVisibilityService.WorldBlockAccess {
        private final Set<RegistryKey<World>> availableWorlds = new HashSet<>();
        private final Map<RegistryKey<World>, Map<BlockPos, String>> blocks = new ConcurrentHashMap<>();
        private final Set<Long> unloadedChunks = ConcurrentHashMap.newKeySet();
        private final List<WriteEvent> writeLog = Collections.synchronizedList(new ArrayList<>());
        private volatile boolean failAllWrites = false;

        @SafeVarargs
        RecordingTestWorld(RegistryKey<World>... worlds) {
            for (RegistryKey<World> w : worlds) {
                availableWorlds.add(w);
                blocks.put(w, new ConcurrentHashMap<>());
            }
        }

        void setInitialBlock(RegistryKey<World> level, BlockPos pos, String state) {
            blocks.computeIfAbsent(level, k -> new ConcurrentHashMap<>()).put(pos.toImmutable(), state);
        }

        void setChunkLoaded(int cx, int cz, boolean loaded) {
            long key = (((long) cx) << 32) ^ (cz & 0xffffffffL);
            if (loaded) unloadedChunks.remove(key);
            else unloadedChunks.add(key);
        }

        void setFailAllWrites(boolean fail) {
            this.failAllWrites = fail;
        }

        List<WriteEvent> writeLogSnapshot() {
            synchronized (writeLog) {
                return List.copyOf(writeLog);
            }
        }

        void clearWriteLog() {
            writeLog.clear();
        }

        @Override
        public boolean hasWorld(RegistryKey<World> levelKey) {
            return levelKey != null && availableWorlds.contains(levelKey);
        }

        @Override
        public boolean isChunkLoaded(RegistryKey<World> levelKey, int chunkX, int chunkZ) {
            long key = (((long) chunkX) << 32) ^ (chunkZ & 0xffffffffL);
            return !unloadedChunks.contains(key);
        }

        @Override
        public String getBlockStateId(RegistryKey<World> levelKey, BlockPos pos) {
            var map = blocks.get(levelKey);
            if (map == null || pos == null) return AIR;
            return map.getOrDefault(pos.toImmutable(), AIR);
        }

        String getBlockState(RegistryKey<World> levelKey, BlockPos pos) {
            return getBlockStateId(levelKey, pos);
        }

        @Override
        public boolean setBlockStateId(RegistryKey<World> levelKey, BlockPos pos, String state, String ownerTag) {
            if (failAllWrites || !hasWorld(levelKey) || pos == null || state == null) {
                return false;
            }
            BlockPos imm = pos.toImmutable();
            var map = blocks.computeIfAbsent(levelKey, k -> new ConcurrentHashMap<>());
            String prev = map.getOrDefault(imm, AIR);
            map.put(imm, state);
            writeLog.add(new WriteEvent(writeLog.size() + 1, levelKey, imm, prev, state, ownerTag));
            return true;
        }
    }

    private TimelineModel newOfflineModel() {
        TimelineModel m = new TimelineModel(new TimelineViewportState(), false);
        m.setSuppressPersistenceWrites(true);
        return m;
    }

    private Container createContainerWithBlocks(UUID id, String name, RegistryKey<World> level,
                                                Map<BlockPos, String> blockMap) {
        Container c = new Container(id, name, ContainerType.GENERAL);
        c.setLevelKey(level);
        c.addBlocks(blockMap.keySet());
        for (var e : blockMap.entrySet()) {
            c.getBlockStore().add(e.getKey(), testEntry(e.getValue()));
            testWorld.setInitialBlock(level, e.getKey(), e.getValue());
        }
        return c;
    }

    private Path saveProjectArchive(String fileName, float duration, Container... containers) {
        TimelineModel m = newOfflineModel();
        m.setDuration(duration);
        ContainerManager cm = new ContainerManager();
        cm.clear();
        for (Container c : containers) {
            cm.addContainer(c);
        }
        Path p = tempDir.resolve(fileName);
        var res = DirectorProjectArchive.saveArchive(p, m, m.getViewportState(), cm, WORLD_A,
                DirectorProjectArchive.ArchiveLimits.DEFAULT);
        assertTrue(res.success(), "Archive save failed: " + res.errorMessage());
        return p;
    }

    private void tickUntilIdle(int maxTicks) {
        for (int i = 0; i < maxTicks; i++) {
            visibility.tick();
            if (!visibility.hasActiveHandoffBatch()
                    && ProjectWorldHandoffCoordinator.currentState() == ProjectWorldHandoffCoordinator.State.ACTIVE) {
                break;
            }
        }
    }

    // ==================== C1-T01: 同 UUID、同坐标（A 恢复期间 B 写被阻断，A 完成不误删 B 快照） ====================

    @Test
    void c1T01_sameUuidSameCoords_handoffRestoresABeforeBAndNeverWipesBSnapshot() {
        UUID sharedId = UUID.randomUUID();
        List<BlockPos> coords = List.of(
                new BlockPos(0, 64, 0), new BlockPos(1, 64, 0),
                new BlockPos(2, 64, 0), new BlockPos(3, 64, 0));
        Map<BlockPos, String> mapA = new LinkedHashMap<>();
        Map<BlockPos, String> mapB = new LinkedHashMap<>();
        for (BlockPos p : coords) {
            mapA.put(p, STONE);
            mapB.put(p, OAK_PLANKS);
        }

        Container cA = createContainerWithBlocks(sharedId, "SameUuidA", OVERWORLD_KEY, mapA);
        ContainerManager liveCm = new ContainerManager();
        liveCm.clear();
        liveCm.addContainer(cA);

        // Project A hides its container completely (world becomes AIR)
        visibility.hideContainer(cA);
        cA.setState(ContainerState.HIDDEN, false);
        visibility.tick();
        for (BlockPos p : coords) {
            assertEquals(AIR, testWorld.getBlockState(OVERWORLD_KEY, p));
        }

        // Prepare Project B archive with SAME UUID and SAME coordinates
        Container cBArchive = new Container(sharedId, "SameUuidB", ContainerType.GENERAL);
        cBArchive.setLevelKey(OVERWORLD_KEY);
        cBArchive.addBlocks(coords);
        Path arcB = saveProjectArchive("c1_t01_b.director", 20f, cBArchive);

        // Limit budget to 2 blocks/tick so handoff spans 2 ticks
        visibility.setBlockBudgetOverrideForTesting(2);
        testWorld.clearWriteLog();

        TimelineModel liveModel = newOfflineModel();
        var loadRes = DirectorProjectArchive.loadArchive(
                arcB, liveModel, liveModel.getViewportState(), liveCm, WORLD_A,
                tempDir.resolve("w_t01").resolve("director"), null,
                DirectorProjectArchive.ArchiveLimits.DEFAULT, ProjectLoadTransaction.CommitHooks.NOOP);
        assertTrue(loadRes.success());
        assertFalse(loadRes.worldRestoreDegraded());
        assertEquals(ProjectWorldHandoffCoordinator.State.HANDOFF_DRAINING,
                ProjectWorldHandoffCoordinator.currentState());

        // While HANDOFF_DRAINING, Project B attempts to hide/show -> MUST be blocked!
        Container liveB = liveCm.getContainer(sharedId);
        assertNotNull(liveB);
        visibility.hideContainer(liveB);
        visibility.showContainerBlocksForTimeline(liveB, Set.of(coords.get(0)));
        assertEquals(0, visibility.diagnostics().submitted(), "B timeline target must be blocked during HANDOFF_DRAINING");

        // Tick 1: restores first 2 blocks of A
        visibility.tick();
        assertEquals(ProjectWorldHandoffCoordinator.State.HANDOFF_DRAINING,
                ProjectWorldHandoffCoordinator.currentState());
        assertEquals(2, ProjectWorldHandoffCoordinator.currentStatusSnapshot().completedBlocks());

        // Tick 2: restores remaining 2 blocks of A -> transitions to ACTIVE
        visibility.tick();
        assertEquals(ProjectWorldHandoffCoordinator.State.ACTIVE,
                ProjectWorldHandoffCoordinator.currentState());
        for (BlockPos p : coords) {
            assertEquals(STONE, testWorld.getBlockState(OVERWORLD_KEY, p),
                    "All Project A blocks must be restored to original STONE before B activates");
        }

        // Now Project B is active and can hide/show cleanly without A interfering
        visibility.hideContainer(liveB);
        visibility.setBlockBudgetOverrideForTesting(100);
        visibility.tick();
        for (BlockPos p : coords) {
            assertEquals(AIR, testWorld.getBlockState(OVERWORLD_KEY, p));
        }
        assertTrue(visibility.hasSnapshot(liveB), "B's snapshot must remain intact after A handoff completed");
    }

    // ==================== C1-T02: 同 UUID、不同坐标（A 恢复旧坐标，不影响 B 新坐标） ====================

    @Test
    void c1T02_sameUuidDifferentCoords_restoresOldCoordsWithoutTouchingNewCoords() {
        UUID sharedId = UUID.randomUUID();
        BlockPos posA = new BlockPos(0, 64, 0);
        BlockPos posB = new BlockPos(10, 64, 10);

        Container cA = createContainerWithBlocks(sharedId, "OldCoordsA", OVERWORLD_KEY,
                Map.of(posA, STONE));
        testWorld.setInitialBlock(OVERWORLD_KEY, posB, BRICKS);

        ContainerManager liveCm = new ContainerManager();
        liveCm.clear();
        liveCm.addContainer(cA);
        visibility.hideContainer(cA);
        cA.setState(ContainerState.HIDDEN, false);
        visibility.tick();
        assertEquals(AIR, testWorld.getBlockState(OVERWORLD_KEY, posA));

        Container cBArchive = new Container(sharedId, "NewCoordsB", ContainerType.GENERAL);
        cBArchive.setLevelKey(OVERWORLD_KEY);
        cBArchive.addBlocks(List.of(posB));
        Path arcB = saveProjectArchive("c1_t02_b.director", 15f, cBArchive);

        TimelineModel liveModel = newOfflineModel();
        var res = DirectorProjectArchive.loadArchive(
                arcB, liveModel, liveModel.getViewportState(), liveCm, WORLD_A,
                tempDir.resolve("w_t02").resolve("director"), null,
                DirectorProjectArchive.ArchiveLimits.DEFAULT, ProjectLoadTransaction.CommitHooks.NOOP);
        assertTrue(res.success());
        tickUntilIdle(10);

        assertEquals(STONE, testWorld.getBlockState(OVERWORLD_KEY, posA));
        assertEquals(BRICKS, testWorld.getBlockState(OVERWORLD_KEY, posB));
        assertEquals(ProjectWorldHandoffCoordinator.State.ACTIVE, ProjectWorldHandoffCoordinator.currentState());
    }

    // ==================== C1-T03: 不同 UUID、重叠坐标（严格先恢复 A 再允许 B 写入，零交错冲突） ====================

    @Test
    void c1T03_differentUuidOverlappingCoords_strictOrderingZeroInterleaving() {
        BlockPos p0 = new BlockPos(0, 64, 0);
        BlockPos p1 = new BlockPos(1, 64, 0);
        BlockPos p2 = new BlockPos(2, 64, 0); // overlap
        BlockPos p3 = new BlockPos(3, 64, 0); // overlap
        BlockPos p4 = new BlockPos(4, 64, 0);

        Container cA = createContainerWithBlocks(UUID.randomUUID(), "OverlapA", OVERWORLD_KEY, Map.of(
                p0, STONE,
                p1, STONE,
                p2, STONE,
                p3, STONE));
        testWorld.setInitialBlock(OVERWORLD_KEY, p4, GOLD_BLOCK);

        ContainerManager liveCm = new ContainerManager();
        liveCm.clear();
        liveCm.addContainer(cA);
        visibility.hideContainer(cA);
        cA.setState(ContainerState.HIDDEN, false);
        visibility.tick();

        UUID idB = UUID.randomUUID();
        Container cBArchive = new Container(idB, "OverlapB", ContainerType.GENERAL);
        cBArchive.setLevelKey(OVERWORLD_KEY);
        cBArchive.addBlocks(List.of(p2, p3, p4));
        Path arcB = saveProjectArchive("c1_t03_b.director", 30f, cBArchive);

        visibility.setBlockBudgetOverrideForTesting(2);
        testWorld.clearWriteLog();

        TimelineModel liveModel = newOfflineModel();
        var res = DirectorProjectArchive.loadArchive(
                arcB, liveModel, liveModel.getViewportState(), liveCm, WORLD_A,
                tempDir.resolve("w_t03").resolve("director"), null,
                DirectorProjectArchive.ArchiveLimits.DEFAULT, ProjectLoadTransaction.CommitHooks.NOOP);
        assertTrue(res.success());

        Container liveB = liveCm.getContainer(idB);
        assertNotNull(liveB);

        // Interleave attempts by B while ticking A's restore batch
        visibility.hideContainer(liveB);
        visibility.tick(); // A restores 2 blocks
        visibility.hideContainer(liveB);
        visibility.tick(); // A restores remaining 2 blocks -> ACTIVE

        assertEquals(ProjectWorldHandoffCoordinator.State.ACTIVE, ProjectWorldHandoffCoordinator.currentState());
        for (BlockPos p : List.of(p0, p1, p2, p3)) {
            assertEquals(STONE, testWorld.getBlockState(OVERWORLD_KEY, p));
        }

        // Now B executes its hide on overlapping coords p2, p3, p4
        visibility.setBlockBudgetOverrideForTesting(100);
        visibility.hideContainer(liveB);
        visibility.tick();

        // Verify strict write ordering: EVERY HANDOFF write occurred strictly before ANY B write!
        List<WriteEvent> log = testWorld.writeLogSnapshot();
        int lastHandoffSeq = -1;
        int firstBSeq = Integer.MAX_VALUE;
        for (WriteEvent ev : log) {
            if (ev.ownerTag().startsWith("HANDOFF:")) {
                lastHandoffSeq = Math.max(lastHandoffSeq, ev.seq());
            } else if (ev.ownerTag().contains("OverlapB")) {
                firstBSeq = Math.min(firstBSeq, ev.seq());
            }
        }
        assertTrue(lastHandoffSeq > 0, "A handoff must have performed real block restores");
        assertTrue(firstBSeq < Integer.MAX_VALUE, "B must have executed after handoff completed");
        assertTrue(lastHandoffSeq < firstBSeq,
                "All A handoff writes (lastSeq=" + lastHandoffSeq + ") must strictly precede B writes (firstSeq=" + firstBSeq + ")");
    }

    // ==================== C1-T04: 建造中途切换工程（时间线半隐藏状态完整恢复） ====================

    @Test
    void c1T04_partialBuildMidFlight_restoresAllBlocksBeforeActivatingB() {
        List<BlockPos> coords = List.of(
                new BlockPos(0, 64, 0), new BlockPos(1, 64, 0),
                new BlockPos(2, 64, 0), new BlockPos(3, 64, 0));
        Map<BlockPos, String> mapA = new LinkedHashMap<>();
        coords.forEach(p -> mapA.put(p, STONE));

        Container cA = createContainerWithBlocks(UUID.randomUUID(), "BuildMidA", OVERWORLD_KEY, mapA);
        ContainerManager liveCm = DirectorServices.get().containers();
        liveCm.clear();
        liveCm.addContainer(cA);

        // Timeline drives partial build: only coords[0] and coords[1] shown, coords[2] and coords[3] hidden (AIR)
        visibility.prepareContainerForTimeline(cA);
        visibility.showContainerBlocksForTimeline(cA, Set.of(coords.get(0), coords.get(1)));
        visibility.tick();
        visibility.tick();
        assertEquals(STONE, testWorld.getBlockState(OVERWORLD_KEY, coords.get(0)));
        assertEquals(AIR, testWorld.getBlockState(OVERWORLD_KEY, coords.get(2)));
        assertEquals(AIR, testWorld.getBlockState(OVERWORLD_KEY, coords.get(3)));

        // Switch to empty Project B mid-build
        Path arcB = saveProjectArchive("c1_t04_b.director", 10f);
        TimelineModel liveModel = newOfflineModel();
        var res = DirectorProjectArchive.loadArchive(
                arcB, liveModel, liveModel.getViewportState(), liveCm, WORLD_A,
                tempDir.resolve("w_t04").resolve("director"), null,
                DirectorProjectArchive.ArchiveLimits.DEFAULT, ProjectLoadTransaction.CommitHooks.NOOP);
        assertTrue(res.success());
        tickUntilIdle(10);

        for (BlockPos p : coords) {
            assertEquals(STONE, testWorld.getBlockState(OVERWORLD_KEY, p),
                    "Partial-build block at " + p + " must be fully restored to STONE");
        }
    }

    // ==================== C1-T05: 拆除/隐藏中途切换工程（停止未完成隐藏并恢复已隐藏方块） ====================

    @Test
    void c1T05_partialDemolishMidFlight_stopsRemainingHideAndRestoresAlreadyHiddenBlocks() {
        List<BlockPos> coords = List.of(
                new BlockPos(0, 64, 0), new BlockPos(1, 64, 0),
                new BlockPos(2, 64, 0), new BlockPos(3, 64, 0));
        Map<BlockPos, String> mapA = new LinkedHashMap<>();
        coords.forEach(p -> mapA.put(p, STONE));

        Container cA = createContainerWithBlocks(UUID.randomUUID(), "DemolishMidA", OVERWORLD_KEY, mapA);
        ContainerManager liveCm = new ContainerManager();
        liveCm.clear();
        liveCm.addContainer(cA);

        // Start hiding with budget=2 -> only 2 of 4 blocks hidden after 1 tick!
        visibility.setBlockBudgetOverrideForTesting(2);
        visibility.hideContainer(cA);
        cA.setState(ContainerState.HIDDEN, false);
        visibility.tick();
        assertEquals(AIR, testWorld.getBlockState(OVERWORLD_KEY, coords.get(0)));
        assertEquals(AIR, testWorld.getBlockState(OVERWORLD_KEY, coords.get(1)));
        assertEquals(STONE, testWorld.getBlockState(OVERWORLD_KEY, coords.get(2)));
        assertEquals(STONE, testWorld.getBlockState(OVERWORLD_KEY, coords.get(3)));

        // Switch mid-flight to Project B
        Path arcB = saveProjectArchive("c1_t05_b.director", 10f);
        TimelineModel liveModel = newOfflineModel();
        var res = DirectorProjectArchive.loadArchive(
                arcB, liveModel, liveModel.getViewportState(), liveCm, WORLD_A,
                tempDir.resolve("w_t05").resolve("director"), null,
                DirectorProjectArchive.ArchiveLimits.DEFAULT, ProjectLoadTransaction.CommitHooks.NOOP);
        assertTrue(res.success());
        tickUntilIdle(10);

        for (BlockPos p : coords) {
            assertEquals(STONE, testWorld.getBlockState(OVERWORLD_KEY, p),
                    "Mid-flight hide/demolish block at " + p + " must be restored to STONE");
        }
    }

    // ==================== C1-T06: 已排队延迟 server.execute 回调在切换后失效 ====================

    @Test
    void c1T06_queuedServerExecuteCallbackFromProjectAIsDroppedAfterHandoff() {
        Queue<Runnable> deferredServerQueue = new ArrayDeque<>();
        visibility.setServerExecutorForTesting(deferredServerQueue::add);

        BlockPos p0 = new BlockPos(5, 64, 5);
        Container cA = createContainerWithBlocks(UUID.randomUUID(), "DelayedA", OVERWORLD_KEY,
                Map.of(p0, STONE));

        // Queue a hideContainer callback BEFORE project switch (not yet run on server!)
        visibility.hideContainer(cA);
        assertEquals(1, deferredServerQueue.size(), "Project A callback should be queued");

        // Switch project (bumps activeProjectEpoch + runs handoff)
        ContainerManager liveCm = new ContainerManager();
        liveCm.clear();
        liveCm.addContainer(cA);
        Path arcB = saveProjectArchive("c1_t06_b.director", 12f);
        TimelineModel liveModel = newOfflineModel();
        var res = DirectorProjectArchive.loadArchive(
                arcB, liveModel, liveModel.getViewportState(), liveCm, WORLD_A,
                tempDir.resolve("w_t06").resolve("director"), null,
                DirectorProjectArchive.ArchiveLimits.DEFAULT, ProjectLoadTransaction.CommitHooks.NOOP);
        assertTrue(res.success());

        // Now drain ALL queued server callbacks (including stale Project A hideContainer!)
        while (!deferredServerQueue.isEmpty()) {
            deferredServerQueue.poll().run();
        }
        tickUntilIdle(10);

        assertEquals(STONE, testWorld.getBlockState(OVERWORLD_KEY, p0),
                "Stale Project A server.execute callback must be dropped and never hide the block after handoff");
        assertTrue(testWorld.writeLogSnapshot().isEmpty(), "Zero writes should have occurred from stale callback");
    }

    // ==================== C1-T07: 恢复批次独立快照所有权（清空旧 Container/BlockStore 不影响恢复） ====================

    @Test
    void c1T07_handoffRestoreBatchUsesDeepCopiedImmutableSnapshotIndependentOfLiveContainer() {
        BlockPos p0 = new BlockPos(2, 64, 2);
        Container cA = createContainerWithBlocks(UUID.randomUUID(), "MutatedA", OVERWORLD_KEY,
                Map.of(p0, DIAMOND_BLOCK));
        visibility.hideContainer(cA);
        cA.setState(ContainerState.HIDDEN, false);
        for (int i = 0; i < 5 && !AIR.equals(testWorld.getBlockState(OVERWORLD_KEY, p0)); i++) {
            visibility.tick();
        }
        assertEquals(AIR, testWorld.getBlockState(OVERWORLD_KEY, p0));

        // Capture descriptors BEFORE mutating old container
        var descriptors = ContainerVisibilityService.captureRestoreDescriptors(List.of(cA), true);
        // Mutate old container's BlockStore aggressively!
        cA.getBlockStore().clear();

        long handoffId = ProjectWorldHandoffCoordinator.reserveHandoff(WORLD_A, 1L, "t07");
        ProjectWorldHandoffCoordinator.markFileTransactionCommitted(handoffId, 2L);
        visibility.submitHandoffRestoreBatch(handoffId, WORLD_A.sessionToken(), descriptors, true);
        tickUntilIdle(10);

        assertEquals(DIAMOND_BLOCK, testWorld.getBlockState(OVERWORLD_KEY, p0),
                "Deep-copied handoff snapshot must restore DIAMOND_BLOCK even after old Container BlockStore was cleared");
    }

    // ==================== C1-T08: 交接屏障在模型替换之前预建立（HANDOFF_RESERVED） ====================

    @Test
    void c1T08_handoffBarrierReservedBeforeModelAndContainerReplacement() {
        Container cA = createContainerWithBlocks(UUID.randomUUID(), "PreBarrierA", OVERWORLD_KEY,
                Map.of(new BlockPos(0, 64, 0), STONE));
        ContainerManager liveCm = new ContainerManager();
        liveCm.clear();
        liveCm.addContainer(cA);

        Path arcB = saveProjectArchive("c1_t08_b.director", 25f);
        AtomicReference<ProjectWorldHandoffCoordinator.State> stateBeforeContainerCommit = new AtomicReference<>();
        AtomicBoolean blockedBeforeContainerCommit = new AtomicBoolean(false);

        ProjectLoadTransaction.CommitHooks observeHook = new ProjectLoadTransaction.CommitHooks() {
            @Override
            public void beforeContainerCommit() {
                stateBeforeContainerCommit.set(ProjectWorldHandoffCoordinator.currentState());
                blockedBeforeContainerCommit.set(ProjectWorldHandoffCoordinator.isWorldMutationBlocked());
            }
        };

        TimelineModel liveModel = newOfflineModel();
        var res = DirectorProjectArchive.loadArchive(
                arcB, liveModel, liveModel.getViewportState(), liveCm, WORLD_A,
                tempDir.resolve("w_t08").resolve("director"), null,
                DirectorProjectArchive.ArchiveLimits.DEFAULT, observeHook);
        assertTrue(res.success());
        assertEquals(ProjectWorldHandoffCoordinator.State.HANDOFF_RESERVED, stateBeforeContainerCommit.get(),
                "HANDOFF_RESERVED must be established BEFORE ContainerManager replacement");
        assertTrue(blockedBeforeContainerCommit.get(),
                "World mutations must already be blocked before ContainerManager replacement");
    }

    // ==================== C1-T09: COMMITTED 之前失败安全释放屏障并保留 A ====================

    @Test
    void c1T09_preCommitFailureReleasesBarrierAndProjectAResumesNormally() {
        BlockPos p0 = new BlockPos(3, 64, 3);
        UUID idA = UUID.randomUUID();
        Container cA = createContainerWithBlocks(idA, "KeepA", OVERWORLD_KEY,
                Map.of(p0, STONE));
        ContainerManager liveCm = new ContainerManager();
        liveCm.clear();
        liveCm.addContainer(cA);

        Path arcB = saveProjectArchive("c1_t09_b.director", 50f);
        ProjectLoadTransaction.CommitHooks failBeforeCommit = new ProjectLoadTransaction.CommitHooks() {
            @Override
            public void beforeTimelineDiskWrite(Path target) throws IOException {
                throw new IOException("Simulated pre-COMMITTED failure");
            }
        };

        TimelineModel liveModel = newOfflineModel();
        liveModel.setDuration(14f);
        var res = DirectorProjectArchive.loadArchive(
                arcB, liveModel, liveModel.getViewportState(), liveCm, WORLD_A,
                tempDir.resolve("w_t09").resolve("director"), null,
                DirectorProjectArchive.ArchiveLimits.DEFAULT, failBeforeCommit);
        assertFalse(res.success());
        assertEquals(14f, liveModel.getDuration(), 1e-4f);
        assertNotNull(liveCm.getContainer(idA));
        assertEquals(ProjectWorldHandoffCoordinator.State.ACTIVE, ProjectWorldHandoffCoordinator.currentState(),
                "Pre-COMMITTED failure must release HANDOFF_RESERVED barrier back to ACTIVE");

        // Project A can immediately perform normal world mutations again
        visibility.hideContainer(liveCm.getContainer(idA));
        visibility.tick();
        assertEquals(AIR, testWorld.getBlockState(OVERWORLD_KEY, p0));
    }

    // ==================== C1-T10 & C1-T11: COMMITTED 后恢复失败进入 WORLD_RESTORE_DEGRADED、不回滚文件、不自动解锁 ====================

    @Test
    void c1T10_c1T11_postCommitRestoreFailureEntersProtectedDegradedStateWithoutRollingBackCommittedFiles() throws Exception {
        BlockPos p0 = new BlockPos(4, 64, 4);
        Container cA = createContainerWithBlocks(UUID.randomUUID(), "DegradeA", OVERWORLD_KEY,
                Map.of(p0, STONE));
        ContainerManager liveCm = new ContainerManager();
        liveCm.clear();
        liveCm.addContainer(cA);
        visibility.hideContainer(cA);
        cA.setState(ContainerState.HIDDEN, false);
        visibility.tick();

        UUID idB = UUID.randomUUID();
        Container cBArchive = new Container(idB, "CommittedB", ContainerType.GENERAL);
        cBArchive.setLevelKey(OVERWORLD_KEY);
        cBArchive.addBlocks(List.of(new BlockPos(9, 64, 9)));
        Path arcB = saveProjectArchive("c1_t10_b.director", 42f, cBArchive);

        // Make world writes fail permanently during handoff restore!
        testWorld.setFailAllWrites(true);
        testWorld.clearWriteLog();

        Path directorDir = tempDir.resolve("w_t10").resolve("director");
        TimelineModel liveModel = newOfflineModel();
        var res = DirectorProjectArchive.loadArchive(
                arcB, liveModel, liveModel.getViewportState(), liveCm, WORLD_A,
                directorDir, null, DirectorProjectArchive.ArchiveLimits.DEFAULT,
                ProjectLoadTransaction.CommitHooks.NOOP);
        assertTrue(res.success(), "File transaction crossed COMMITTED and must not roll back");

        // Drive retries until permanent failure triggers WORLD_RESTORE_DEGRADED
        for (int i = 0; i < 30; i++) {
            visibility.tick();
            if (ProjectWorldHandoffCoordinator.isDegraded()) break;
        }

        // C1-T10 assertions
        assertEquals(ProjectWorldHandoffCoordinator.State.WORLD_RESTORE_DEGRADED,
                ProjectWorldHandoffCoordinator.currentState());
        var snap = ProjectWorldHandoffCoordinator.currentStatusSnapshot();
        assertTrue(snap.fileTransactionCommitted());
        assertNotNull(snap.failureReason());
        assertFalse(snap.failureReason().isBlank());
        assertTrue(snap.hasRemainingRestoreData(), "Uncompleted restore data must be preserved for C.2");
        assertTrue(Files.isRegularFile(directorDir.resolve("timeline_model.json")),
                "COMMITTED timeline file must NOT be rolled back");
        assertEquals(42f, liveModel.getDuration(), 1e-4f, "Committed Project B timeline must remain in place");

        // C1-T11 assertions: DEGRADED does NOT auto-unlock unsafe writes, playback, export, or project switch!
        testWorld.setFailAllWrites(false);
        testWorld.clearWriteLog();
        Container liveB = liveCm.getContainer(idB);
        visibility.hideContainer(liveB);
        visibility.showContainer(liveB);
        visibility.showContainerBlocksForTimeline(liveB, Set.of(new BlockPos(9, 64, 9)));
        visibility.tick();
        assertTrue(testWorld.writeLogSnapshot().isEmpty(),
                "WORLD_RESTORE_DEGRADED must keep blocking all new real-world block writes");

        // Playback & Export & New Project switch must all be blocked
        PlaybackOrchestrator.get().bindModel(liveModel);
        new PlaybackCommandsImpl(liveModel).play();
        assertFalse(liveModel.isPlaying(), "Playback must be blocked in WORLD_RESTORE_DEGRADED");

        AtomicBoolean exportSuccess = new AtomicBoolean(true);
        AtomicReference<String> exportMsg = new AtomicReference<>();
        VideoExportManager.getInstance().start(new VideoExportSettings(), new VideoExportManager.ProgressListener() {
            @Override public void onProgress(float p, String m) {}
            @Override public void onCompleted(boolean ok, String m) { exportSuccess.set(ok); exportMsg.set(m); }
        });
        assertFalse(exportSuccess.get(), "VideoExport must be blocked in WORLD_RESTORE_DEGRADED");
        assertNotNull(exportMsg.get());

        var blockedSwitch = DirectorProjectArchive.loadArchive(
                arcB, liveModel, liveModel.getViewportState(), liveCm, WORLD_A,
                directorDir, null, DirectorProjectArchive.ArchiveLimits.DEFAULT,
                ProjectLoadTransaction.CommitHooks.NOOP);
        assertFalse(blockedSwitch.success(), "Duplicate project switch must be blocked in WORLD_RESTORE_DEGRADED");
    }

    // ==================== C1-T12: 按既有分帧预算非阻塞逐批恢复 ====================

    @Test
    void c1T12_nonBlockingBatchedDrainRespectsBudgetAndReportsProgress() {
        Map<BlockPos, String> mapA = new LinkedHashMap<>();
        for (int i = 0; i < 25; i++) {
            mapA.put(new BlockPos(i, 64, 0), STONE);
        }
        Container cA = createContainerWithBlocks(UUID.randomUUID(), "LargeBatchA", OVERWORLD_KEY, mapA);
        ContainerManager liveCm = new ContainerManager();
        liveCm.clear();
        liveCm.addContainer(cA);

        visibility.hideContainer(cA);
        cA.setState(ContainerState.HIDDEN, false);
        visibility.tick();

        Path arcB = saveProjectArchive("c1_t12_b.director", 10f);
        visibility.setBlockBudgetOverrideForTesting(5);
        testWorld.clearWriteLog();

        TimelineModel liveModel = newOfflineModel();
        assertTrue(DirectorProjectArchive.loadArchive(
                arcB, liveModel, liveModel.getViewportState(), liveCm, WORLD_A,
                tempDir.resolve("w_t12").resolve("director"), null,
                DirectorProjectArchive.ArchiveLimits.DEFAULT, ProjectLoadTransaction.CommitHooks.NOOP).success());

        int ticks = 0;
        while (ProjectWorldHandoffCoordinator.currentState() == ProjectWorldHandoffCoordinator.State.HANDOFF_DRAINING) {
            int beforeWrites = testWorld.writeLogSnapshot().size();
            visibility.tick();
            int tickDelta = testWorld.writeLogSnapshot().size() - beforeWrites;
            assertTrue(tickDelta <= 5, "Each tick must respect the 5-block budget, got " + tickDelta);
            ticks++;
            assertTrue(ticks <= 10, "Must finish in bounded ticks");
        }
        assertTrue(ticks >= 5, "25 blocks with budget=5 must drain across at least 5 ticks, got " + ticks);
        assertEquals(ProjectWorldHandoffCoordinator.State.ACTIVE, ProjectWorldHandoffCoordinator.currentState());
        for (BlockPos p : mapA.keySet()) {
            assertEquals(STONE, testWorld.getBlockState(OVERWORLD_KEY, p));
        }
    }

    // ==================== C1-T13: 区块未加载时进入等待状态，不误报恢复完成，加载后继续完成 ====================

    @Test
    void c1T13_unloadedChunkWaitsWithoutFalseCompletionThenCompletesWhenLoaded() {
        BlockPos p0 = new BlockPos(0, 64, 0); // chunk (0, 0)
        Container cA = createContainerWithBlocks(UUID.randomUUID(), "ChunkWaitA", OVERWORLD_KEY,
                Map.of(p0, STONE));
        ContainerManager liveCm = new ContainerManager();
        liveCm.clear();
        liveCm.addContainer(cA);

        visibility.hideContainer(cA);
        cA.setState(ContainerState.HIDDEN, false);
        visibility.tick();

        // Unload chunk (0, 0) before switching!
        testWorld.setChunkLoaded(0, 0, false);

        Path arcB = saveProjectArchive("c1_t13_b.director", 10f);
        TimelineModel liveModel = newOfflineModel();
        assertTrue(DirectorProjectArchive.loadArchive(
                arcB, liveModel, liveModel.getViewportState(), liveCm, WORLD_A,
                tempDir.resolve("w_t13").resolve("director"), null,
                DirectorProjectArchive.ArchiveLimits.DEFAULT, ProjectLoadTransaction.CommitHooks.NOOP).success());

        visibility.tick();
        visibility.tick();
        var snap = ProjectWorldHandoffCoordinator.currentStatusSnapshot();
        assertEquals(ProjectWorldHandoffCoordinator.State.HANDOFF_DRAINING, snap.state(),
                "Must remain HANDOFF_DRAINING while chunk is unloaded");
        assertTrue(snap.isWaitingForChunks(), "Diagnostics must report waiting for chunks");
        assertEquals(1, snap.waitingForChunksBlocks());

        // Now load the chunk and tick -> completes cleanly!
        testWorld.setChunkLoaded(0, 0, true);
        tickUntilIdle(5);
        assertEquals(ProjectWorldHandoffCoordinator.State.ACTIVE, ProjectWorldHandoffCoordinator.currentState());
        assertEquals(STONE, testWorld.getBlockState(OVERWORLD_KEY, p0));
    }

    // ==================== C1-T14: 独立 JSON 导入（replaceContainers=false）保留手动隐藏容器 ====================

    @Test
    void c1T14_standaloneJsonImportRestoresTimelineHiddenButPreservesManuallyHiddenContainer() {
        BlockPos pManual = new BlockPos(0, 64, 0);
        BlockPos pTimeline = new BlockPos(1, 64, 0);

        Container cManual = createContainerWithBlocks(UUID.randomUUID(), "ManualHidden", OVERWORLD_KEY,
                Map.of(pManual, STONE));
        Container cTimeline = createContainerWithBlocks(UUID.randomUUID(), "TimelineHidden", OVERWORLD_KEY,
                Map.of(pTimeline, OAK_PLANKS));

        ContainerManager liveCm = DirectorServices.get().containers();
        liveCm.clear();
        liveCm.addContainer(cManual);
        liveCm.addContainer(cTimeline);

        visibility.hideContainer(cManual);
        cManual.setState(ContainerState.HIDDEN, false);
        visibility.prepareContainerForTimeline(cTimeline);
        visibility.showContainerBlocksForTimeline(cTimeline, Set.of()); // timeline hides pTimeline
        visibility.tick();
        visibility.tick();
        assertEquals(AIR, testWorld.getBlockState(OVERWORLD_KEY, pManual));
        assertEquals(AIR, testWorld.getBlockState(OVERWORLD_KEY, pTimeline));

        // Simulate standalone JSON handoff (includeManuallyHidden = false)
        var descriptors = ContainerVisibilityService.captureRestoreDescriptors(liveCm.getAllContainers(), false);
        long handoffId = ProjectWorldHandoffCoordinator.reserveHandoff(WORLD_A, 1L, "standalone_json");
        ProjectWorldHandoffCoordinator.markFileTransactionCommitted(handoffId, 2L);
        visibility.submitHandoffRestoreBatch(handoffId, WORLD_A.sessionToken(), descriptors, false);
        tickUntilIdle(10);

        assertEquals(OAK_PLANKS, testWorld.getBlockState(OVERWORLD_KEY, pTimeline),
                "Timeline-hidden container must be restored");
        assertEquals(AIR, testWorld.getBlockState(OVERWORLD_KEY, pManual),
                "Manually-hidden container must remain hidden when containers are not replaced");
    }

    // ==================== C1-T15 & C1-T16: HANDOFF_DRAINING 期间阻止重复切换、播放与视频导出，完成后恢复 ====================

    @Test
    void c1T15_c1T16_drainingBlocksDuplicateSwitchPlaybackAndExportThenUnlocksOnActive() {
        BlockPos p0 = new BlockPos(0, 64, 0);
        BlockPos p1 = new BlockPos(1, 64, 0);
        Container cA = createContainerWithBlocks(UUID.randomUUID(), "DrainGateA", OVERWORLD_KEY,
                Map.of(p0, STONE, p1, STONE));
        ContainerManager liveCm = new ContainerManager();
        liveCm.clear();
        liveCm.addContainer(cA);
        visibility.hideContainer(cA);
        cA.setState(ContainerState.HIDDEN, false);
        visibility.tick();

        Path arcB = saveProjectArchive("c1_t15_b.director", 20f);
        Path arcC = saveProjectArchive("c1_t15_c.director", 30f);
        visibility.setBlockBudgetOverrideForTesting(1);

        TimelineModel liveModel = newOfflineModel();
        assertTrue(DirectorProjectArchive.loadArchive(
                arcB, liveModel, liveModel.getViewportState(), liveCm, WORLD_A,
                tempDir.resolve("w_t15").resolve("director"), null,
                DirectorProjectArchive.ArchiveLimits.DEFAULT, ProjectLoadTransaction.CommitHooks.NOOP).success());
        assertEquals(ProjectWorldHandoffCoordinator.State.HANDOFF_DRAINING,
                ProjectWorldHandoffCoordinator.currentState());

        // C1-T15: Duplicate switch to C must be blocked
        var switchC = DirectorProjectArchive.loadArchive(
                arcC, liveModel, liveModel.getViewportState(), liveCm, WORLD_A,
                tempDir.resolve("w_t15").resolve("director"), null,
                DirectorProjectArchive.ArchiveLimits.DEFAULT, ProjectLoadTransaction.CommitHooks.NOOP);
        assertFalse(switchC.success());
        assertEquals(20f, liveModel.getDuration(), 1e-4f);

        // C1-T16: Playback & Export blocked during draining
        PlaybackOrchestrator.get().bindModel(liveModel);
        PlaybackCommandsImpl playbackCmd = new PlaybackCommandsImpl(liveModel);
        playbackCmd.play();
        assertFalse(liveModel.isPlaying());

        AtomicBoolean exportOk = new AtomicBoolean(true);
        VideoExportManager.getInstance().start(new VideoExportSettings(), new VideoExportManager.ProgressListener() {
            @Override public void onProgress(float p, String m) {}
            @Override public void onCompleted(boolean ok, String m) { exportOk.set(ok); }
        });
        assertFalse(exportOk.get());

        // Drain to ACTIVE -> playback allowed again!
        tickUntilIdle(10);
        assertEquals(ProjectWorldHandoffCoordinator.State.ACTIVE, ProjectWorldHandoffCoordinator.currentState());
        playbackCmd.play();
        assertTrue(liveModel.isPlaying(), "Playback must work normally once handoff completes to ACTIVE");
    }

    // ==================== C1-T17: 跨世界/断连会话轮换后，旧交接批次自动失效丢弃，零跨世界写入 ====================

    @Test
    void c1T17_worldDisconnectInvalidatesActiveHandoffBatchWithZeroCrossWorldWrites() {
        BlockPos p0 = new BlockPos(0, 64, 0);
        BlockPos p1 = new BlockPos(1, 64, 0);
        Container cA = createContainerWithBlocks(UUID.randomUUID(), "DisconnectA", OVERWORLD_KEY,
                Map.of(p0, STONE, p1, STONE));
        ContainerManager liveCm = new ContainerManager();
        liveCm.clear();
        liveCm.addContainer(cA);
        visibility.hideContainer(cA);
        cA.setState(ContainerState.HIDDEN, false);
        visibility.tick();

        Path arcB = saveProjectArchive("c1_t17_b.director", 10f);
        visibility.setBlockBudgetOverrideForTesting(1);
        TimelineModel liveModel = newOfflineModel();
        assertTrue(DirectorProjectArchive.loadArchive(
                arcB, liveModel, liveModel.getViewportState(), liveCm, WORLD_A,
                tempDir.resolve("w_t17").resolve("director"), null,
                DirectorProjectArchive.ArchiveLimits.DEFAULT, ProjectLoadTransaction.CommitHooks.NOOP).success());
        assertEquals(ProjectWorldHandoffCoordinator.State.HANDOFF_DRAINING,
                ProjectWorldHandoffCoordinator.currentState());

        // Simulate world disconnect before draining finishes!
        testWorld.clearWriteLog();
        long prevGen = WorldPlaySession.currentGeneration();
        DirectorClient.cleanupSessionOnDisconnect();
        assertTrue(WorldPlaySession.currentGeneration() > prevGen);
        assertEquals(ProjectWorldHandoffCoordinator.State.ACTIVE, ProjectWorldHandoffCoordinator.currentState());

        // Ticking after disconnect must drop the stale batch with ZERO writes!
        visibility.tick();
        assertFalse(visibility.hasActiveHandoffBatch());
        assertTrue(testWorld.writeLogSnapshot().isEmpty(),
                "Stale handoff batch from disconnected world must never write to the new world");
    }

    // ==================== C1-T18: 多线程并发门禁与恢复推进（Future.get 传播断言，零 Thread.sleep） ====================

    @Test
    void c1T18_concurrentClientWriteAttemptsAndServerDrainMaintainStrictOrdering() throws Exception {
        Map<BlockPos, String> mapA = new LinkedHashMap<>();
        for (int i = 0; i < 10; i++) {
            mapA.put(new BlockPos(i, 64, 0), STONE);
        }
        Container cA = createContainerWithBlocks(UUID.randomUUID(), "ConcurrentA", OVERWORLD_KEY, mapA);
        ContainerManager liveCm = new ContainerManager();
        liveCm.clear();
        liveCm.addContainer(cA);
        visibility.hideContainer(cA);
        cA.setState(ContainerState.HIDDEN, false);
        visibility.tick();

        UUID idB = UUID.randomUUID();
        Container cBArchive = new Container(idB, "ConcurrentB", ContainerType.GENERAL);
        cBArchive.setLevelKey(OVERWORLD_KEY);
        cBArchive.addBlocks(mapA.keySet());
        Path arcB = saveProjectArchive("c1_t18_b.director", 10f, cBArchive);

        visibility.setBlockBudgetOverrideForTesting(2);
        testWorld.clearWriteLog();

        TimelineModel liveModel = newOfflineModel();
        assertTrue(DirectorProjectArchive.loadArchive(
                arcB, liveModel, liveModel.getViewportState(), liveCm, WORLD_A,
                tempDir.resolve("w_t18").resolve("director"), null,
                DirectorProjectArchive.ArchiveLimits.DEFAULT, ProjectLoadTransaction.CommitHooks.NOOP).success());

        Container liveB = liveCm.getContainer(idB);
        CountDownLatch startGate = new CountDownLatch(1);
        CountDownLatch drainDone = new CountDownLatch(1);
        ExecutorService pool = Executors.newFixedThreadPool(2);
        try {
            Future<?> contender = pool.submit(() -> {
                startGate.await(5, TimeUnit.SECONDS);
                int attempts = 0;
                while (drainDone.getCount() > 0 && attempts < 200) {
                    visibility.showContainerBlocksForTimeline(liveB, mapA.keySet());
                    visibility.hideContainer(liveB);
                    attempts++;
                }
                return null;
            });
            Future<?> drainer = pool.submit(() -> {
                startGate.await(5, TimeUnit.SECONDS);
                tickUntilIdle(20);
                drainDone.countDown();
                return null;
            });
            startGate.countDown();
            drainer.get(5, TimeUnit.SECONDS);
            contender.get(5, TimeUnit.SECONDS);
        } finally {
            pool.shutdownNow();
        }

        assertEquals(ProjectWorldHandoffCoordinator.State.ACTIVE, ProjectWorldHandoffCoordinator.currentState());
        // Verify all 10 HANDOFF writes finished before any ConcurrentB write (if contender snuck in right after ACTIVE)
        int lastHandoffSeq = -1;
        int firstBSeq = Integer.MAX_VALUE;
        for (WriteEvent ev : testWorld.writeLogSnapshot()) {
            if (ev.ownerTag().startsWith("HANDOFF:")) lastHandoffSeq = Math.max(lastHandoffSeq, ev.seq());
            else if (ev.ownerTag().contains("ConcurrentB")) firstBSeq = Math.min(firstBSeq, ev.seq());
        }
        assertTrue(lastHandoffSeq > 0);
        assertTrue(lastHandoffSeq < firstBSeq, "No B write may precede the completion of A's handoff restore");
    }

    // ==================== C1-T19: 缺失目标世界维度触发 WORLD_RESTORE_DEGRADED ====================

    @Test
    void c1T19_missingWorldDimensionDuringHandoffDegradesSafely() {
        BlockPos p0 = new BlockPos(0, 64, 0);
        Container cMissing = new Container(UUID.randomUUID(), "MissingWorldA", ContainerType.GENERAL);
        cMissing.setLevelKey(MISSING_WORLD_KEY);
        cMissing.addBlocks(List.of(p0));
        cMissing.getBlockStore().add(p0, testEntry(STONE));
        cMissing.setState(ContainerState.HIDDEN, false);

        var descriptors = ContainerVisibilityService.captureRestoreDescriptors(List.of(cMissing), true);
        long handoffId = ProjectWorldHandoffCoordinator.reserveHandoff(WORLD_A, 1L, "missing_world");
        ProjectWorldHandoffCoordinator.markFileTransactionCommitted(handoffId, 2L);
        visibility.submitHandoffRestoreBatch(handoffId, WORLD_A.sessionToken(), descriptors, true);
        visibility.tick();

        assertEquals(ProjectWorldHandoffCoordinator.State.WORLD_RESTORE_DEGRADED,
                ProjectWorldHandoffCoordinator.currentState());
        assertTrue(ProjectWorldHandoffCoordinator.currentStatusSnapshot().failureReason().contains("不可用"));
    }

    // ==================== C1-T20: LoadResult 降级契约与普通成功区分（LC-F02 契约回归） ====================

    @Test
    void c1T20_loadResultExplicitlyDistinguishesOkVsOkDegraded() {
        // Bind a visibility service with server == null and no test world -> submission fails for hidden container!
        ContainerVisibilityService noServerVisibility = new ContainerVisibilityService(null);
        DirectorServices.bindVisibilityService(noServerVisibility);

        Container hiddenA = new Container(UUID.randomUUID(), "HiddenNoServer", ContainerType.GENERAL);
        hiddenA.setLevelKey(OVERWORLD_KEY);
        hiddenA.addBlocks(List.of(new BlockPos(1, 64, 1)));
        hiddenA.getBlockStore().add(new BlockPos(1, 64, 1), testEntry(STONE));
        hiddenA.setState(ContainerState.HIDDEN, false);

        ContainerManager liveCm = new ContainerManager();
        liveCm.clear();
        liveCm.addContainer(hiddenA);

        Path arcB = saveProjectArchive("c1_t20_b.director", 18f);
        TimelineModel liveModel = newOfflineModel();
        var res = DirectorProjectArchive.loadArchive(
                arcB, liveModel, liveModel.getViewportState(), liveCm, WORLD_A,
                tempDir.resolve("w_t20").resolve("director"), null,
                DirectorProjectArchive.ArchiveLimits.DEFAULT, ProjectLoadTransaction.CommitHooks.NOOP);

        assertTrue(res.success(), "File transaction COMMITTED must not roll back");
        assertTrue(res.worldRestoreDegraded(), "LC-F02: LoadResult must explicitly flag worldRestoreDegraded=true");
        assertNotNull(res.warningMessage());
        assertFalse(res.warningMessage().isBlank());
        assertEquals(ProjectWorldHandoffCoordinator.State.WORLD_RESTORE_DEGRADED,
                ProjectWorldHandoffCoordinator.currentState());
    }
}
