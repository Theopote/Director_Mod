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
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Phase 2.7.4.2-C.1-R1 确定性并发与异常路径加固回归测试（C1R1-T01 ~ C1R1-T10）。
 *
 * <p>全部使用 {@code CountDownLatch} / {@code Future.get} 确定性同步，零 {@code Thread.sleep}，
 * 基于 {@code [MOCK_WORLD]} 可执行世界后端驱动生产任务循环并断言坐标、顺序与最终方块状态。</p>
 */
class Phase2742C1R1HandoffConcurrencyTest {

    private static final RegistryKey<World> OVERWORLD_KEY =
            RegistryKey.of(RegistryKeys.WORLD, Identifier.of("minecraft", "overworld"));
    private static final RegistryKey<World> NETHER_KEY =
            RegistryKey.of(RegistryKeys.WORLD, Identifier.of("minecraft", "the_nether"));
    private static final ProjectWorldBinding.Binding WORLD_A = ProjectWorldBinding.Binding.reliable(
            "world-uuid:aaaa2742-c1r1-0000-0000-000000000001", "minecraft:overworld", "WorldA", "sess-c1r1-a1");

    private static final String AIR = ContainerVisibilityService.WorldBlockAccess.AIR_STATE_ID;
    private static final String STONE = "minecraft:stone";
    private static final String OAK_PLANKS = "minecraft:oak_planks";

    @TempDir
    Path tempDir;

    private DeterministicTestWorld testWorld;
    private ContainerVisibilityService visibility;

    @BeforeAll
    static void initServices() {
        DirectorServices.initialize();
    }

    @BeforeEach
    void setUp() {
        ProjectWorldHandoffCoordinator.resetForTests();
        ProjectWorldBinding.overrideForTesting(WORLD_A);
        testWorld = new DeterministicTestWorld(OVERWORLD_KEY, NETHER_KEY);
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

    private static BlockStore.Entry testEntry(String stateId) {
        NbtCompound nbt = new NbtCompound();
        nbt.putString(ContainerVisibilityService.WorldBlockAccess.TEST_STATE_NBT_KEY, stateId);
        return new BlockStore.Entry(null, nbt);
    }

    record WriteEvent(int seq, RegistryKey<World> level, BlockPos pos,
                      String oldState, String newState, String ownerTag) {}

    static final class DeterministicTestWorld implements ContainerVisibilityService.WorldBlockAccess {
        private final Set<RegistryKey<World>> worlds = new HashSet<>();
        private final Map<RegistryKey<World>, Map<BlockPos, String>> blocks = new ConcurrentHashMap<>();
        private final List<WriteEvent> writeLog = Collections.synchronizedList(new ArrayList<>());
        private volatile Runnable onAfterFirstWriteHook;
        private final AtomicInteger writeCount = new AtomicInteger(0);

        @SafeVarargs
        DeterministicTestWorld(RegistryKey<World>... keys) {
            for (RegistryKey<World> k : keys) {
                worlds.add(k);
                blocks.put(k, new ConcurrentHashMap<>());
            }
        }

        void setInitialBlock(RegistryKey<World> level, BlockPos pos, String state) {
            blocks.computeIfAbsent(level, k -> new ConcurrentHashMap<>()).put(pos.toImmutable(), state);
        }

        void setOnAfterFirstWriteHook(Runnable hook) {
            this.onAfterFirstWriteHook = hook;
            this.writeCount.set(0);
        }

        List<WriteEvent> writeLogSnapshot() {
            synchronized (writeLog) {
                return List.copyOf(writeLog);
            }
        }

        void clearWriteLog() {
            writeLog.clear();
            writeCount.set(0);
        }

        @Override
        public boolean hasWorld(RegistryKey<World> levelKey) {
            return levelKey != null && worlds.contains(levelKey);
        }

        @Override
        public boolean isChunkLoaded(RegistryKey<World> levelKey, int chunkX, int chunkZ) {
            return true;
        }

        @Override
        public String getBlockStateId(RegistryKey<World> levelKey, BlockPos pos) {
            var map = blocks.get(levelKey);
            if (map == null || pos == null) return AIR;
            return map.getOrDefault(pos.toImmutable(), AIR);
        }

        @Override
        public boolean setBlockStateId(RegistryKey<World> levelKey, BlockPos pos, String stateId, String ownerTag) {
            if (!hasWorld(levelKey) || pos == null || stateId == null) return false;
            BlockPos imm = pos.toImmutable();
            var map = blocks.computeIfAbsent(levelKey, k -> new ConcurrentHashMap<>());
            String prev = map.getOrDefault(imm, AIR);
            map.put(imm, stateId);
            writeLog.add(new WriteEvent(writeLog.size() + 1, levelKey, imm, prev, stateId, ownerTag));
            if (writeCount.incrementAndGet() == 1) {
                Runnable hook = onAfterFirstWriteHook;
                if (hook != null) {
                    hook.run();
                }
            }
            return true;
        }
    }

    private TimelineModel newOfflineModel() {
        TimelineModel m = new TimelineModel(new TimelineViewportState(), false);
        m.setSuppressPersistenceWrites(true);
        return m;
    }

    private Container createContainer(UUID id, String name, RegistryKey<World> level, Map<BlockPos, String> map) {
        Container c = new Container(id, name, ContainerType.GENERAL);
        c.setLevelKey(level);
        c.addBlocks(map.keySet());
        for (var e : map.entrySet()) {
            c.getBlockStore().add(e.getKey(), testEntry(e.getValue()));
            testWorld.setInitialBlock(level, e.getKey(), e.getValue());
        }
        return c;
    }

    private Path saveArchive(String name, float duration, Container... containers) {
        TimelineModel m = newOfflineModel();
        m.setDuration(duration);
        ContainerManager cm = new ContainerManager();
        cm.clear();
        for (Container c : containers) cm.addContainer(c);
        Path p = tempDir.resolve(name);
        assertTrue(DirectorProjectArchive.saveArchive(
                p, m, m.getViewportState(), cm, WORLD_A, DirectorProjectArchive.ArchiveLimits.DEFAULT).success());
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

    // ==================== C1R1-T01: 服务端已进入旧任务执行循环时建立交接屏障 ====================

    @Test
    void c1r1T01_midLoopServerTaskStopsImmediatelyWhenHandoffBarrierIsReserved() throws Exception {
        Map<BlockPos, String> mapA = new LinkedHashMap<>();
        List<BlockPos> coords = new ArrayList<>();
        for (int i = 0; i < 6; i++) {
            BlockPos p = new BlockPos(i, 64, 0);
            coords.add(p);
            mapA.put(p, STONE);
        }
        Container cA = createContainer(UUID.randomUUID(), "InLoopA", OVERWORLD_KEY, mapA);
        visibility.hideContainer(cA);

        CountDownLatch serverEnteredLoop = new CountDownLatch(1);
        CountDownLatch barrierReserved = new CountDownLatch(1);
        testWorld.setOnAfterFirstWriteHook(() -> {
            serverEnteredLoop.countDown();
            try {
                assertTrue(barrierReserved.await(5, TimeUnit.SECONDS), "Client must reserve barrier");
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new AssertionError(e);
            }
        });

        ExecutorService serverPool = Executors.newSingleThreadExecutor();
        long handoffId;
        try {
            Future<?> serverTickFuture = serverPool.submit(() -> {
                for (int attempt = 0; attempt < 5 && serverEnteredLoop.getCount() > 0; attempt++) {
                    visibility.tick();
                }
                return null;
            });

            // Wait deterministically until server has written block #1 inside VisibilityTask.process() loop
            assertTrue(serverEnteredLoop.await(5, TimeUnit.SECONDS));

            // Client establishes HANDOFF_RESERVED while server thread is mid-loop!
            handoffId = ProjectWorldHandoffCoordinator.reserveHandoff(WORLD_A, 1L, "c1r1_t01");
            assertTrue(handoffId > 0);
            barrierReserved.countDown();

            // Server tick must finish cleanly via Future.get() without writing remaining 5 blocks!
            serverTickFuture.get(5, TimeUnit.SECONDS);
        } finally {
            serverPool.shutdownNow();
        }

        // Only block #0 was written before the barrier; blocks #1..#5 must remain untouched STONE!
        List<WriteEvent> writesDuringLoop = testWorld.writeLogSnapshot();
        assertEquals(1, writesDuringLoop.size(),
                "In-flight VisibilityTask loop must abort immediately after HANDOFF_RESERVED (wrote " + writesDuringLoop.size() + ")");
        assertEquals(AIR, testWorld.getBlockStateId(OVERWORLD_KEY, coords.get(0)));
        for (int i = 1; i < coords.size(); i++) {
            assertEquals(STONE, testWorld.getBlockStateId(OVERWORLD_KEY, coords.get(i)));
        }

        // Now complete handoff restore: block #0 (already modified before abort) MUST be restored to STONE!
        testWorld.setOnAfterFirstWriteHook(null);
        var descriptors = ContainerVisibilityService.captureRestoreDescriptors(List.of(cA), true);
        ProjectWorldHandoffCoordinator.markFileTransactionCommitted(handoffId, 2L);
        visibility.submitHandoffRestoreBatch(handoffId, WORLD_A.sessionToken(), descriptors, true);
        tickUntilIdle(10);

        assertEquals(ProjectWorldHandoffCoordinator.State.ACTIVE, ProjectWorldHandoffCoordinator.currentState());
        for (BlockPos p : coords) {
            assertEquals(STONE, testWorld.getBlockStateId(OVERWORLD_KEY, p),
                    "Every block including the 1 mid-loop hidden block must be restored to STONE");
        }
    }

    // ==================== C1R1-T02: 捕获恢复描述符与服务端快照修改并发 ====================

    @Test
    void c1r1T02_concurrentDescriptorCaptureAndServerSnapshotMutationHasNoDataLossOrCME() throws Exception {
        Map<BlockPos, String> mapA = new LinkedHashMap<>();
        for (int i = 0; i < 40; i++) {
            mapA.put(new BlockPos(i, 64, 0), STONE);
        }
        Container cA = createContainer(UUID.randomUUID(), "ConcurrentSnapA", OVERWORLD_KEY, mapA);
        visibility.hideContainer(cA);
        visibility.setBlockBudgetOverrideForTesting(10);

        CountDownLatch start = new CountDownLatch(1);
        ExecutorService pool = Executors.newFixedThreadPool(2);
        List<ContainerVisibilityService.HandoffContainerDescriptor> captured;
        try {
            Future<List<ContainerVisibilityService.HandoffContainerDescriptor>> clientCapture = pool.submit(() -> {
                start.await(5, TimeUnit.SECONDS);
                return ContainerVisibilityService.captureRestoreDescriptors(List.of(cA), true);
            });
            Future<?> serverMutator = pool.submit(() -> {
                start.await(5, TimeUnit.SECONDS);
                visibility.tick();
                visibility.tick();
                return null;
            });
            start.countDown();
            serverMutator.get(5, TimeUnit.SECONDS);
            captured = clientCapture.get(5, TimeUnit.SECONDS);
        } finally {
            pool.shutdownNow();
        }

        assertEquals(1, captured.size());
        assertEquals(40, captured.get(0).blockPositions().size());

        // Now run handoff restore: every block hidden by serverMutator must be restored cleanly to STONE
        long handoffId = ProjectWorldHandoffCoordinator.reserveHandoff(WORLD_A, 1L, "c1r1_t02");
        ProjectWorldHandoffCoordinator.markFileTransactionCommitted(handoffId, 2L);
        visibility.setBlockBudgetOverrideForTesting(100);
        visibility.submitHandoffRestoreBatch(handoffId, WORLD_A.sessionToken(), captured, true);
        tickUntilIdle(10);

        assertEquals(ProjectWorldHandoffCoordinator.State.ACTIVE, ProjectWorldHandoffCoordinator.currentState());
        for (BlockPos p : mapA.keySet()) {
            assertEquals(STONE, testWorld.getBlockStateId(OVERWORLD_KEY, p));
        }
    }

    // ==================== C1R1-T03: 模型替换前后的同 UUID 容器访问（timelineWork 不得解析到新工程 B） ====================

    @Test
    void c1r1T03_timelineWorkUsesCapturedSourceContainerNeverResolvingReplacedSameUuidContainerB() {
        UUID sharedId = UUID.randomUUID();
        BlockPos posA = new BlockPos(0, 64, 0);
        BlockPos posB = new BlockPos(50, 64, 50);

        Container cA = createContainer(sharedId, "SourceA", OVERWORLD_KEY, Map.of(posA, STONE));
        testWorld.setInitialBlock(NETHER_KEY, posB, OAK_PLANKS);

        ContainerManager liveCm = DirectorServices.get().containers();
        liveCm.clear();
        liveCm.addContainer(cA);

        // Prepare & enqueue timelineWork for SourceA (hiding posA)
        visibility.prepareContainerForTimeline(cA);
        visibility.showContainerBlocksForTimeline(cA, Set.of());
        visibility.setBlockBudgetOverrideForTesting(1);
        visibility.tick(); // completes preparation
        visibility.tick(); // accepts target & creates timelineWork bound to SourceA

        // Replace ContainerManager with Project B's container using the SAME UUID in NETHER!
        Container cB = new Container(sharedId, "ReplacedB", ContainerType.GENERAL);
        cB.setLevelKey(NETHER_KEY);
        cB.addBlocks(List.of(posB));
        liveCm.clear();
        liveCm.addContainer(cB);

        // Drive tick: timelineWork must still reference SourceA (OVERWORLD_KEY), NEVER ReplacedB (NETHER_KEY)!
        visibility.setBlockBudgetOverrideForTesting(100);
        visibility.tick();

        assertEquals(OAK_PLANKS, testWorld.getBlockStateId(NETHER_KEY, posB),
                "Replaced same-UUID container B in NETHER must never be touched by A's timelineWork");
        for (WriteEvent ev : testWorld.writeLogSnapshot()) {
            assertFalse(ev.ownerTag().contains("ReplacedB"),
                    "timelineWork must not resolve ReplacedB by UUID: " + ev);
        }
    }

    // ==================== C1R1-T04: 已排队的非容器/延迟世界写入命令在交接期间被阻止 ====================

    @Test
    void c1r1T04_queuedWorldWriteCallbacksAndNonContainerMutatorsBlockedDuringHandoff() {
        Queue<Runnable> deferredQueue = new ArrayDeque<>();
        visibility.setServerExecutorForTesting(deferredQueue::add);

        BlockPos p0 = new BlockPos(1, 64, 1);
        Container cA = createContainer(UUID.randomUUID(), "QueuedA", OVERWORLD_KEY, Map.of(p0, STONE));
        visibility.hideContainer(cA);
        visibility.restoreContainerBlocks(cA, List.of(p0));
        assertEquals(2, deferredQueue.size());

        // Establish HANDOFF_RESERVED before deferred server callbacks execute
        long handoffId = ProjectWorldHandoffCoordinator.reserveHandoff(WORLD_A, 1L, "c1r1_t04");
        assertTrue(handoffId > 0);

        // Drain deferred callbacks: BOTH must be rejected by server-thread handoff gate!
        while (!deferredQueue.isEmpty()) {
            deferredQueue.poll().run();
        }
        visibility.tick();
        assertTrue(testWorld.writeLogSnapshot().isEmpty(), "Queued visibility callbacks must perform zero writes during handoff");

        // Non-container world-driving paths: PlaybackOrchestrator & VideoExportManager
        TimelineModel liveModel = newOfflineModel();
        liveModel.setPlaying(true);
        PlaybackOrchestrator.get().bindModel(liveModel);
        liveModel.setPlaying(true);
        PlaybackOrchestrator.get().tick(0.05f);
        assertFalse(liveModel.isPlaying(), "PlaybackOrchestrator must pause playback during handoff barrier");

        AtomicBoolean exportResult = new AtomicBoolean(true);
        VideoExportManager.getInstance().start(new VideoExportSettings(), new VideoExportManager.ProgressListener() {
            @Override public void onProgress(float p, String m) {}
            @Override public void onCompleted(boolean ok, String m) { exportResult.set(ok); }
        });
        assertFalse(exportResult.get(), "VideoExportManager must reject export start during handoff barrier");

        ProjectWorldHandoffCoordinator.abortBeforeCommit(handoffId, "cleanup");
        assertEquals(ProjectWorldHandoffCoordinator.State.ACTIVE, ProjectWorldHandoffCoordinator.currentState());
    }

    // ==================== C1R1-T05: 恢复描述符捕获异常（Stage 3.5 完整清理，不泄漏锁/屏障/日志） ====================

    @Test
    void c1r1T05_descriptorCaptureExceptionCleansTransactionLockBarrierJournalAndRestoresPlayback() {
        Path directorDir = tempDir.resolve("w_t05").resolve("director");
        UUID idA = UUID.randomUUID();
        Container cA = createContainer(idA, "KeepA", OVERWORLD_KEY, Map.of(new BlockPos(0, 64, 0), STONE));
        ContainerManager liveCm = new ContainerManager();
        liveCm.clear();
        liveCm.addContainer(cA);

        TimelineModel liveModel = newOfflineModel();
        liveModel.setDuration(22f);
        liveModel.setPlaying(true);

        Path arcB = saveArchive("c1r1_t05_b.director", 45f);
        ProjectLoadTransaction.CommitHooks failInStage35 = new ProjectLoadTransaction.CommitHooks() {
            @Override
            public void beforeHandoffDescriptorCapture() {
                throw new RuntimeException("Injected Stage 3.5 capture failure");
            }
        };

        var res = DirectorProjectArchive.loadArchive(
                arcB, liveModel, liveModel.getViewportState(), liveCm, WORLD_A,
                directorDir, null, DirectorProjectArchive.ArchiveLimits.DEFAULT, failInStage35);

        assertFalse(res.success());
        assertFalse(ProjectLoadTransaction.isTransactionActive(), "TRANSACTION_ACTIVE must be released");
        assertEquals(ProjectWorldHandoffCoordinator.State.ACTIVE, ProjectWorldHandoffCoordinator.currentState(),
                "HANDOFF_RESERVED must be released back to ACTIVE");
        assertFalse(ProjectLoadTransaction.hasUnresolvedTransaction(directorDir),
                "Stage 3 IN_PROGRESS tx journal must be cleaned up on pre-mutation failure");
        assertTrue(liveModel.isPlaying(), "Original playback state must be restored on Stage 3.5 failure");
        assertEquals(22f, liveModel.getDuration(), 1e-4f);
        assertNotNull(liveCm.getContainer(idA));

        // Verify no permanent lock remains: a normal switch immediately succeeds!
        var followUp = DirectorProjectArchive.loadArchive(
                arcB, liveModel, liveModel.getViewportState(), liveCm, WORLD_A,
                directorDir, null, DirectorProjectArchive.ArchiveLimits.DEFAULT, ProjectLoadTransaction.CommitHooks.NOOP);
        assertTrue(followUp.success(), "Subsequent project switch must succeed after Stage 3.5 cleanup");
    }

    // ==================== C1R1-T06: 建立交接屏障后、COMMITTED 前失败 ====================

    @Test
    void c1r1T06_failureAfterBarrierBeforeCommittedRollsBackCleanlyWithoutWorldWrites() {
        Path directorDir = tempDir.resolve("w_t06").resolve("director");
        UUID idA = UUID.randomUUID();
        Container cA = createContainer(idA, "PreCommitA", OVERWORLD_KEY, Map.of(new BlockPos(2, 64, 2), STONE));
        ContainerManager liveCm = new ContainerManager();
        liveCm.clear();
        liveCm.addContainer(cA);
        TimelineModel liveModel = newOfflineModel();
        liveModel.setDuration(19f);

        Path arcB = saveArchive("c1r1_t06_b.director", 60f);
        ProjectLoadTransaction.CommitHooks failBeforeCommitted = new ProjectLoadTransaction.CommitHooks() {
            @Override
            public void beforeContainerDiskWrite(Path target) throws IOException {
                assertEquals(ProjectWorldHandoffCoordinator.State.HANDOFF_RESERVED,
                        ProjectWorldHandoffCoordinator.currentState());
                throw new IOException("Injected disk error before COMMITTED");
            }
        };

        testWorld.clearWriteLog();
        var res = DirectorProjectArchive.loadArchive(
                arcB, liveModel, liveModel.getViewportState(), liveCm, WORLD_A,
                directorDir, null, DirectorProjectArchive.ArchiveLimits.DEFAULT, failBeforeCommitted);

        assertFalse(res.success());
        assertFalse(ProjectLoadTransaction.isTransactionActive());
        assertEquals(ProjectWorldHandoffCoordinator.State.ACTIVE, ProjectWorldHandoffCoordinator.currentState());
        assertFalse(ProjectLoadTransaction.hasUnresolvedTransaction(directorDir));
        assertEquals(19f, liveModel.getDuration(), 1e-4f);
        assertNotNull(liveCm.getContainer(idA));
        assertTrue(testWorld.writeLogSnapshot().isEmpty(), "Zero world writes may occur on pre-COMMITTED failure");
    }

    // ==================== C1R1-T07: COMMITTED 后恢复批次提交异常（不回滚文件、不泄漏锁、进入 DEGRADED） ====================

    @Test
    void c1r1T07_postCommitHandoffSubmitExceptionEntersDegradedWithoutRollingBackCommittedFiles() {
        Path directorDir = tempDir.resolve("w_t07").resolve("director");
        Container cA = createContainer(UUID.randomUUID(), "PostCommitA", OVERWORLD_KEY,
                Map.of(new BlockPos(3, 64, 3), STONE));
        ContainerManager liveCm = new ContainerManager();
        liveCm.clear();
        liveCm.addContainer(cA);
        TimelineModel liveModel = newOfflineModel();
        liveModel.setDuration(11f);

        Path arcB = saveArchive("c1r1_t07_b.director", 77f);
        ProjectLoadTransaction.CommitHooks failOnHandoffSubmit = new ProjectLoadTransaction.CommitHooks() {
            @Override
            public void beforeWorldRestoreHandoffSubmit() throws IOException {
                throw new IOException("Injected post-COMMITTED handoff submission failure");
            }
        };

        var res = DirectorProjectArchive.loadArchive(
                arcB, liveModel, liveModel.getViewportState(), liveCm, WORLD_A,
                directorDir, null, DirectorProjectArchive.ArchiveLimits.DEFAULT, failOnHandoffSubmit);

        assertTrue(res.success(), "COMMITTED files must NOT be rolled back");
        assertTrue(res.worldRestoreDegraded(), "Must explicitly flag worldRestoreDegraded=true");
        assertNotNull(res.warningMessage());
        assertFalse(ProjectLoadTransaction.isTransactionActive(), "TRANSACTION_ACTIVE must be released");
        assertEquals(ProjectWorldHandoffCoordinator.State.WORLD_RESTORE_DEGRADED,
                ProjectWorldHandoffCoordinator.currentState());
        assertTrue(ProjectWorldHandoffCoordinator.currentStatusSnapshot().fileTransactionCommitted());
        assertTrue(ProjectWorldHandoffCoordinator.currentStatusSnapshot().hasRemainingRestoreData());
        assertTrue(Files.isRegularFile(directorDir.resolve("timeline_model.json")));
        assertEquals(77f, liveModel.getDuration(), 1e-4f);
    }

    // ==================== C1R1-T08: 新建工程路径（abortBeforeCommit vs post-commit 不可逆降级保护） ====================

    @Test
    void c1r1T08_newProjectHandoffLifecycleProtectsPreCommitAbortAndPostCommitIrreversibility() {
        // 1) Pre-commit abort releases barrier cleanly
        long preId = ProjectWorldHandoffCoordinator.reserveHandoff(WORLD_A, 1L, "new_project_reset");
        assertTrue(preId > 0);
        assertTrue(ProjectWorldHandoffCoordinator.abortBeforeCommit(preId, "resetToEmpty failed"));
        assertEquals(ProjectWorldHandoffCoordinator.State.ACTIVE, ProjectWorldHandoffCoordinator.currentState());

        // 2) Once markFileTransactionCommitted is called, abortBeforeCommit MUST NOT unlock back to ACTIVE!
        long postId = ProjectWorldHandoffCoordinator.reserveHandoff(WORLD_A, 1L, "new_project_reset");
        assertTrue(postId > 0);
        ProjectWorldHandoffCoordinator.markFileTransactionCommitted(postId, 2L);
        assertFalse(ProjectWorldHandoffCoordinator.abortBeforeCommit(postId, "post-commit exception"),
                "After COMMITTED, abortBeforeCommit must refuse to unlock and must transition to WORLD_RESTORE_DEGRADED");
        assertEquals(ProjectWorldHandoffCoordinator.State.WORLD_RESTORE_DEGRADED,
                ProjectWorldHandoffCoordinator.currentState());
        assertTrue(ProjectWorldHandoffCoordinator.isWorldMutationBlocked());
    }

    // ==================== C1R1-T09: 部分恢复后断连（验证当前零跨世界污染与 C.2 持久化边界） ====================

    @Test
    void c1r1T09_disconnectMidDrainPreventsCrossWorldPollutionAndDocumentsC2PersistenceBoundary() {
        Map<BlockPos, String> mapA = new LinkedHashMap<>();
        List<BlockPos> coords = new ArrayList<>();
        for (int i = 0; i < 10; i++) {
            BlockPos p = new BlockPos(i, 64, 0);
            coords.add(p);
            mapA.put(p, STONE);
        }
        Container cA = createContainer(UUID.randomUUID(), "PartialDisconnectA", OVERWORLD_KEY, mapA);
        ContainerManager liveCm = new ContainerManager();
        liveCm.clear();
        liveCm.addContainer(cA);

        visibility.hideContainer(cA);
        cA.setState(ContainerState.HIDDEN, false);
        for (int i = 0; i < 5; i++) visibility.tick();

        Path arcB = saveArchive("c1r1_t09_b.director", 15f);
        visibility.setBlockBudgetOverrideForTesting(3);
        TimelineModel liveModel = newOfflineModel();
        assertTrue(DirectorProjectArchive.loadArchive(
                arcB, liveModel, liveModel.getViewportState(), liveCm, WORLD_A,
                tempDir.resolve("w_t09").resolve("director"), null,
                DirectorProjectArchive.ArchiveLimits.DEFAULT, ProjectLoadTransaction.CommitHooks.NOOP).success());

        // Drain 1 tick (3 of 10 blocks restored; 7 remain AIR)
        visibility.tick();
        assertEquals(ProjectWorldHandoffCoordinator.State.HANDOFF_DRAINING,
                ProjectWorldHandoffCoordinator.currentState());
        assertEquals(3, ProjectWorldHandoffCoordinator.currentStatusSnapshot().completedBlocks());
        assertEquals(7, ProjectWorldHandoffCoordinator.currentStatusSnapshot().remainingBlocks());

        // Disconnect mid-drain!
        testWorld.clearWriteLog();
        DirectorClient.cleanupSessionOnDisconnect();
        assertEquals(ProjectWorldHandoffCoordinator.State.ACTIVE, ProjectWorldHandoffCoordinator.currentState());

        // Subsequent tick in next world must drop stale batch with ZERO writes (zero cross-world pollution)
        visibility.tick();
        assertFalse(visibility.hasActiveHandoffBatch());
        assertTrue(testWorld.writeLogSnapshot().isEmpty(), "Zero cross-world writes after disconnect");

        // Explicitly document C.2 boundary: old world still has 7 unrestored AIR blocks because C.1 has no cross-JVM restore journal
        int stillAir = 0;
        for (BlockPos p : coords) {
            if (AIR.equals(testWorld.getBlockStateId(OVERWORLD_KEY, p))) stillAir++;
        }
        assertEquals(7, stillAir, "[C.2 BOUNDARY] 7 blocks remain unrestored in old world after mid-drain disconnect");
    }

    // ==================== C1R1-T10: 大型容器（10,000 方块）恢复预算不退化 ====================

    @Test
    void c1r1T10_largeContainerRestoreRespectsPerTickBudgetWithoutStalling() {
        final int totalBlocks = 10_000;
        final int budgetPerTick = 500;
        Map<BlockPos, String> mapA = new LinkedHashMap<>(totalBlocks);
        for (int i = 0; i < totalBlocks; i++) {
            mapA.put(new BlockPos(i % 100, 64, i / 100), STONE);
        }
        Container cA = createContainer(UUID.randomUUID(), "Large10kA", OVERWORLD_KEY, mapA);
        // Mark all blocks as AIR in world directly to simulate hidden 10k container cleanly
        for (BlockPos p : mapA.keySet()) {
            testWorld.setInitialBlock(OVERWORLD_KEY, p, AIR);
        }
        cA.setState(ContainerState.HIDDEN, false);

        var descriptors = ContainerVisibilityService.captureRestoreDescriptors(List.of(cA), true);
        long handoffId = ProjectWorldHandoffCoordinator.reserveHandoff(WORLD_A, 1L, "large_10k");
        ProjectWorldHandoffCoordinator.markFileTransactionCommitted(handoffId, 2L);
        visibility.setBlockBudgetOverrideForTesting(budgetPerTick);
        testWorld.clearWriteLog();

        visibility.submitHandoffRestoreBatch(handoffId, WORLD_A.sessionToken(), descriptors, true);
        assertEquals(ProjectWorldHandoffCoordinator.State.HANDOFF_DRAINING,
                ProjectWorldHandoffCoordinator.currentState());

        int ticks = 0;
        int maxWritesInSingleTick = 0;
        while (ProjectWorldHandoffCoordinator.currentState() == ProjectWorldHandoffCoordinator.State.HANDOFF_DRAINING) {
            int before = testWorld.writeLogSnapshot().size();
            visibility.tick();
            int delta = testWorld.writeLogSnapshot().size() - before;
            maxWritesInSingleTick = Math.max(maxWritesInSingleTick, delta);
            assertTrue(delta <= budgetPerTick, "Per-tick writes exceeded budget: " + delta + " > " + budgetPerTick);
            ticks++;
            assertTrue(ticks <= 1000, "Large 10k container restore must converge in bounded ticks");
        }

        assertEquals(ProjectWorldHandoffCoordinator.State.ACTIVE, ProjectWorldHandoffCoordinator.currentState());
        assertTrue(ticks >= totalBlocks / budgetPerTick, "Must span multiple batched ticks (ticks=" + ticks + ")");
        assertTrue(maxWritesInSingleTick <= budgetPerTick);
        assertEquals(totalBlocks, testWorld.writeLogSnapshot().size(), "All 10,000 blocks must be restored");
        assertEquals(STONE, testWorld.getBlockStateId(OVERWORLD_KEY, new BlockPos(0, 64, 0)));
        assertEquals(STONE, testWorld.getBlockStateId(OVERWORLD_KEY, new BlockPos(99, 64, 99)));
    }
}
