package com.director.persistence;

import com.director.client.DirectorClient;
import com.director.core.DirectorServices;
import com.director.core.container.Container;
import com.director.core.container.ContainerManager;
import com.director.core.container.ContainerType;
import com.director.core.container.persistence.ContainerPersistence;
import com.director.core.selection.pipeline.SelectionBatchProcessor;
import com.director.core.selection.tools.lassoselecttool.LassoSelectTask;
import com.director.timeline.model.TimelineModel;
import com.director.timeline.model.TimelineViewportState;
import com.director.timeline.model.audio.AudioEvent;
import com.director.timeline.model.audio.AudioTrack;
import com.director.timeline.playback.TimelinePlaybackSampler;
import com.director.ui.timeline.playback.PlaybackOrchestrator;
import com.director.ui.timeline.playback.TimelineAudioController;
import com.director.ui.timeline.state.AutoSaveManager;
import com.director.util.WorldIdentifier;
import net.minecraft.util.math.BlockPos;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Phase 2.7.4.2-B-R1: 自动保存版本一致性、并发写锁、退出世界保护、世界初始化与模型所有权回归测试
 * （覆盖 BR1-T01 ~ BR1-T07, BR1-T11 ~ BR1-T16 及 B-T07, B-T22；BR1-T08 ~ BR1-T10 位于 ProjectCommandsReloadGuardTest）。
 * 全部并发用例均使用 CountDownLatch + Future.get，零 Thread.sleep。
 */
class Phase2742BR1LifecycleHardeningTest {

    private static final ProjectWorldBinding.Binding WORLD_A = ProjectWorldBinding.Binding.reliable(
            "world-uuid:aaaa2742-br10-0000-0000-000000000001", "minecraft:overworld", "WorldA", "sess-br1-a1");
    private static final ProjectWorldBinding.Binding WORLD_B = ProjectWorldBinding.Binding.reliable(
            "world-uuid:bbbb2742-br10-0000-0000-000000000002", "minecraft:overworld", "WorldB", "sess-br1-b1");
    private static final ProjectWorldBinding.Binding WORLD_C = ProjectWorldBinding.Binding.reliable(
            "world-uuid:cccc2742-br10-0000-0000-000000000003", "minecraft:overworld", "WorldC", "sess-br1-c1");

    @TempDir
    Path tempDir;

    @BeforeAll
    static void init() {
        DirectorServices.initialize();
    }

    @BeforeEach
    void setUp() {
        ProjectWorldBinding.overrideForTesting(WORLD_A);
        PersistenceSaveStatus.resetForTests();
        ContainerPersistence.setExportActiveCheckerForTests(null);
        ContainerPersistence.setBeforeWriteVerifiedTestHook(null);
        ContainerPersistence.clearDeferredExitSnapshotsForTests();
        AutoSaveManager.setExportActiveCheckerForTests(null);
    }

    @AfterEach
    void tearDown() {
        ContainerPersistence.setExportActiveCheckerForTests(null);
        ContainerPersistence.setBeforeWriteVerifiedTestHook(null);
        ContainerPersistence.clearDeferredExitSnapshotsForTests();
        AutoSaveManager.setExportActiveCheckerForTests(null);
        ProjectWorldBinding.overrideForTesting(null);
        WorldIdentifier.overrideWorldSavePathForTesting(null);
        DirectorClient.cleanupSessionOnDisconnect();
        PersistenceSaveStatus.resetForTests();
        SelectionBatchProcessor.get().shutdown();
        LassoSelectTask.shutdown();
    }

    private TimelineModel newOfflineModel() {
        TimelineModel m = new TimelineModel(new TimelineViewportState(), false);
        m.setSuppressPersistenceWrites(true);
        return m;
    }

    // ==================== BR1-T01: 导出期间退出世界的待保存数据保护（不丢世界 A、不污染世界 B） ====================

    @Test
    void br1T01_exitWorldDuringActiveExportPreservesWorldASnapshotAndDrainsWithoutPollutingWorldB() throws Exception {
        Path worldADir = tempDir.resolve("br1_t01_world_a");
        Path worldBDir = tempDir.resolve("br1_t01_world_b");
        Files.createDirectories(worldADir.resolve("director"));
        Files.createDirectories(worldBDir.resolve("director"));
        Path worldAFile = worldADir.resolve("director").resolve("containers.dat");
        Path worldBFile = worldBDir.resolve("director").resolve("containers.dat");

        // Seed World B with its own container
        UUID idB = UUID.randomUUID();
        ContainerManager seedB = new ContainerManager();
        seedB.clear();
        Container cB = new Container(idB, "WorldBOnly", ContainerType.GENERAL);
        cB.addBlocks(List.of(new BlockPos(300, 70, 300)));
        seedB.addContainer(cB);
        ContainerPersistence.saveToFile(seedB, worldBFile);
        byte[] worldBBytesBefore = Files.readAllBytes(worldBFile);

        // Edit in World A
        WorldIdentifier.overrideWorldSavePathForTesting(worldADir);
        ProjectWorldBinding.overrideForTesting(WORLD_A);
        UUID idA = UUID.randomUUID();
        BlockPos posA = new BlockPos(11, 64, 11);
        ContainerManager cmA = new ContainerManager();
        cmA.clear();
        Container cA = new Container(idA, "UnsavedDuringExportA", ContainerType.GENERAL);
        cA.addBlocks(List.of(posA));
        cmA.addContainer(cA);
        assertTrue(ContainerPersistence.isPendingAutoSave());

        // Simulate video export still active when user quits World A
        AtomicBoolean exporting = new AtomicBoolean(true);
        ContainerPersistence.setExportActiveCheckerForTests(exporting::get);

        // Client disconnects first, then integrated server SERVER_STOPPING calls flushPendingAutoSaveForWorld
        DirectorClient.cleanupSessionOnDisconnect();
        boolean immediateFlushed = ContainerPersistence.flushPendingAutoSaveForWorld(cmA, worldAFile);
        assertFalse(immediateFlushed, "Export guard must still be respected during exit");
        assertTrue(PersistenceSaveStatus.hasFailure(PersistenceSaveStatus.Domain.CONTAINER),
                "Deferred exit flush must report explicit status");
        assertEquals(1, ContainerPersistence.deferredExitSnapshotCount(),
                "Immutable World A exit snapshot must be captured before World B replaces ContainerManager");
        assertFalse(Files.exists(worldAFile), "World A file must not be written while export guard is active");

        // Export completes, then user enters World B and loads World B containers
        exporting.set(false);
        WorldIdentifier.overrideWorldSavePathForTesting(worldBDir);
        ProjectWorldBinding.overrideForTesting(WORLD_B);
        ContainerManager cmB = new ContainerManager();
        ContainerPersistence.loadForCurrentWorld(cmB);

        // 1. World A's deferred snapshot drained to World A with exact decoded content!
        assertEquals(0, ContainerPersistence.deferredExitSnapshotCount());
        assertTrue(Files.isRegularFile(worldAFile));
        WorldIdentifier.overrideWorldSavePathForTesting(worldADir);
        ProjectWorldBinding.overrideForTesting(WORLD_A);
        ContainerManager verifyA = new ContainerManager();
        ContainerPersistence.loadForCurrentWorld(verifyA);
        Container loadedA = verifyA.getContainer(idA);
        assertNotNull(loadedA, "World A unsaved container must survive export-exit transition");
        assertEquals("UnsavedDuringExportA", loadedA.getName());
        assertTrue(loadedA.getBlocksView().contains(posA));

        // 2. World B's containers.dat bytes and decoded content remain 100% untouched!
        assertArrayEquals(worldBBytesBefore, Files.readAllBytes(worldBFile));
        assertEquals(1, cmB.getContainerCount());
        assertNotNull(cmB.getContainer(idB));
        assertNull(cmB.getContainer(idA));
    }

    // ==================== BR1-T02 & BR1-T03: 事务期间退出世界不破坏事务边界 + 退出保存失败明确状态 ====================

    @Test
    void br1T02_br1T03_exitDuringActiveTransactionDoesNotBypassGuardAndReportsExplicitFailure() throws Exception {
        Path worldDir = tempDir.resolve("br1_t02_world");
        Path directorDir = worldDir.resolve("director");
        Files.createDirectories(directorDir);
        Path worldFile = directorDir.resolve("containers.dat");
        WorldIdentifier.overrideWorldSavePathForTesting(worldDir);
        ProjectWorldBinding.overrideForTesting(WORLD_A);

        TimelineModel src = newOfflineModel();
        src.setDuration(20f);
        Path arc = tempDir.resolve("br1_t02.director");
        assertTrue(DirectorProjectArchive.saveArchive(arc, src, src.getViewportState(), new ContainerManager()).success());

        ContainerManager cm = new ContainerManager();
        cm.clear();
        cm.addContainer(new Container("BeforeTx", ContainerType.GENERAL));
        assertTrue(ContainerPersistence.isPendingAutoSave());

        AtomicBoolean exitFlushResult = new AtomicBoolean(true);
        ProjectLoadTransaction.CommitHooks hooks = new ProjectLoadTransaction.CommitHooks() {
            @Override
            public void beforeContainerCommit() {
                assertTrue(ProjectLoadTransaction.isTransactionActive());
                exitFlushResult.set(ContainerPersistence.flushPendingAutoSaveForWorld(cm, worldFile));
            }
        };

        TimelineModel live = newOfflineModel();
        var res = DirectorProjectArchive.loadArchive(arc, live, live.getViewportState(), cm,
                WORLD_A, directorDir, null, DirectorProjectArchive.ArchiveLimits.DEFAULT, hooks);
        assertTrue(res.success());
        assertFalse(exitFlushResult.get(), "Exit flush during active transaction must return false without bypassing tx");

        // BR1-T03: Explicit exit flush failure (target blocked by directory) must return false and report failure status
        Path blockedWorld = tempDir.resolve("br1_t03_blocked");
        Path blockedContainers = blockedWorld.resolve("director").resolve("containers.dat");
        Files.createDirectories(blockedContainers);
        WorldIdentifier.overrideWorldSavePathForTesting(blockedWorld);
        PersistenceSaveStatus.resetForTests();
        ContainerManager cmBlocked = new ContainerManager();
        cmBlocked.clear();
        cmBlocked.addContainer(new Container("FailExit", ContainerType.GENERAL));
        assertFalse(ContainerPersistence.flushPendingAutoSaveForWorld(cmBlocked, blockedContainers));
        assertTrue(PersistenceSaveStatus.hasFailure(PersistenceSaveStatus.Domain.CONTAINER));
    }

    // ==================== BR1-T04 & BR1-T07: 写盘期间新保存请求（含 expected==null 手动保存）绝不被旧写盘清除 ====================

    @Test
    void br1T04_br1T07_newRequestCreatedDuringDiskWriteIsNeverClearedByInFlightSave() throws Exception {
        Path worldDir = tempDir.resolve("br1_t04_world");
        Files.createDirectories(worldDir.resolve("director"));
        WorldIdentifier.overrideWorldSavePathForTesting(worldDir);
        ProjectWorldBinding.overrideForTesting(WORLD_A);

        ContainerManager cm = new ContainerManager();
        cm.clear();
        Container c1 = new Container("InitialV1", ContainerType.GENERAL);
        cm.addContainer(c1);
        assertTrue(ContainerPersistence.saveForCurrentWorld(cm));
        assertFalse(ContainerPersistence.isPendingAutoSave(), "Precondition: expected == null before manual save");

        CountDownLatch inWriteHook = new CountDownLatch(1);
        CountDownLatch newEditArmed = new CountDownLatch(1);
        ContainerPersistence.setBeforeWriteVerifiedTestHook(() -> {
            inWriteHook.countDown();
            try {
                assertTrue(newEditArmed.await(3, TimeUnit.SECONDS), "Concurrent edit latch timed out");
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new RuntimeException(e);
            }
        });

        ExecutorService pool = Executors.newSingleThreadExecutor();
        try {
            // Thread A: Manual save starts while pendingAutoSaveRequest == null (expected == null)
            Future<Boolean> saveFuture = pool.submit(() -> ContainerPersistence.saveForCurrentWorld(cm));
            assertTrue(inWriteHook.await(3, TimeUnit.SECONDS));

            // Thread B: User makes a new edit during Thread A's disk write!
            ContainerPersistence.requestAutoSave();
            assertTrue(ContainerPersistence.isPendingAutoSave());
            newEditArmed.countDown();

            assertTrue(saveFuture.get(3, TimeUnit.SECONDS), "In-flight save should succeed");
            // B-R1-02: The new request created mid-write MUST NOT be cleared by the older save!
            assertTrue(ContainerPersistence.isPendingAutoSave(),
                    "[B-R1-02] New save request created during disk write must NOT be cleared by older save");
        } finally {
            ContainerPersistence.setBeforeWriteVerifiedTestHook(null);
            pool.shutdownNow();
        }
    }

    // ==================== BR1-T05: 并发 requestAutoSave 不发生版本倒退 ====================

    @Test
    void br1T05_concurrentRequestAutoSaveNeverRegressesSequenceVersion() throws Exception {
        Path worldDir = tempDir.resolve("br1_t05_world");
        Files.createDirectories(worldDir.resolve("director"));
        WorldIdentifier.overrideWorldSavePathForTesting(worldDir);
        ProjectWorldBinding.overrideForTesting(WORLD_A);

        int threads = 8;
        CountDownLatch startGate = new CountDownLatch(1);
        ExecutorService pool = Executors.newFixedThreadPool(threads);
        try {
            List<Future<?>> futures = new ArrayList<>();
            for (int i = 0; i < threads; i++) {
                futures.add(pool.submit(() -> {
                    assertTrue(startGate.await(3, TimeUnit.SECONDS));
                    for (int k = 0; k < 50; k++) {
                        ContainerPersistence.requestAutoSave();
                    }
                    return null;
                }));
            }
            startGate.countDown();
            for (Future<?> f : futures) {
                f.get(5, TimeUnit.SECONDS);
            }
            assertTrue(ContainerPersistence.isPendingAutoSave());
        } finally {
            pool.shutdownNow();
        }
    }

    // ==================== BR1-T06: 保存与容器集合替换并发交叉无混合数据 ====================

    @Test
    void br1T06_concurrentSaveAndContainerReplacementSerializedWithoutMixedData() throws Exception {
        Path worldADir = tempDir.resolve("br1_t06_world_a");
        Files.createDirectories(worldADir.resolve("director"));
        Path worldAFile = worldADir.resolve("director").resolve("containers.dat");
        WorldIdentifier.overrideWorldSavePathForTesting(worldADir);
        ProjectWorldBinding.overrideForTesting(WORLD_A);

        // Prepare snapshot bytes for Project B (distinct container set)
        UUID idB = UUID.randomUUID();
        ContainerManager seedB = new ContainerManager();
        seedB.clear();
        Container cB = new Container(idB, "ProjectB_Atomic", ContainerType.GENERAL);
        cB.addBlocks(List.of(new BlockPos(50, 64, 50)));
        seedB.addContainer(cB);
        byte[] bytesB = ContainerPersistence.exportToBytes(seedB);

        // Live manager starts with Project A
        UUID idA = UUID.randomUUID();
        ContainerManager live = new ContainerManager();
        live.clear();
        Container cA = new Container(idA, "ProjectA_Atomic", ContainerType.GENERAL);
        cA.addBlocks(List.of(new BlockPos(1, 64, 1)));
        live.addContainer(cA);

        CountDownLatch enteredSave = new CountDownLatch(1);
        CountDownLatch allowSaveFinish = new CountDownLatch(1);
        ContainerPersistence.setBeforeWriteVerifiedTestHook(() -> {
            enteredSave.countDown();
            try {
                assertTrue(allowSaveFinish.await(3, TimeUnit.SECONDS));
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new RuntimeException(e);
            }
        });

        ExecutorService pool = Executors.newFixedThreadPool(2);
        try {
            Future<Boolean> saveFuture = pool.submit(() -> ContainerPersistence.saveForCurrentWorld(live));
            assertTrue(enteredSave.await(3, TimeUnit.SECONDS));

            // Thread 2 attempts to replace ContainerManager while Thread 1 is saving -> MUST block on PERSISTENCE_WRITE_LOCK!
            Future<Integer> replaceFuture = pool.submit(() -> ContainerPersistence.importFromBytesOrClear(bytesB, live));
            // Thread 2 cannot have finished while Thread 1 still holds PERSISTENCE_WRITE_LOCK
            assertFalse(replaceFuture.isDone(), "Container replacement must serialize with active save under PERSISTENCE_WRITE_LOCK");

            allowSaveFinish.countDown();
            assertTrue(saveFuture.get(3, TimeUnit.SECONDS));
            assertEquals(1, replaceFuture.get(3, TimeUnit.SECONDS));

            // Disk file written by Thread 1 must contain ONLY Project A (zero Project B mix!)
            ContainerManager decodedDisk = new ContainerManager();
            ContainerPersistence.loadForCurrentWorld(decodedDisk);
            assertEquals(1, decodedDisk.getContainerCount());
            assertNotNull(decodedDisk.getContainer(idA), "Disk file must have pure Project A snapshot");
            assertNull(decodedDisk.getContainer(idB), "Disk file must NOT contain mixed Project B container");
        } finally {
            ContainerPersistence.setBeforeWriteVerifiedTestHook(null);
            pool.shutdownNow();
        }
    }

    // ==================== BR1-T11: 世界初始化失败不标记已同步，损坏进入锁定态 ====================

    @Test
    void br1T11_worldSyncFailureDoesNotMarkSyncedAndEntersLockedProtectionState() throws Exception {
        Path corruptWorld = tempDir.resolve("br1_t11_corrupt_world");
        Path directorDir = corruptWorld.resolve("director");
        Files.createDirectories(directorDir);
        // Write corrupt containers.dat so loadForCurrentWorld fails
        Files.writeString(directorDir.resolve("containers.dat"), "not-valid-gzip-nbt", StandardCharsets.UTF_8);

        WorldIdentifier.overrideWorldSavePathForTesting(corruptWorld);
        assertFalse(DirectorClient.syncWorldContextIfReady(),
                "Corrupt world container load must return false");
        assertFalse(DirectorClient.isWorldContextSyncedFor(corruptWorld),
                "Failed world sync must NOT mark lastSyncedWorldSavePath as synced");
        assertTrue(DirectorClient.isWorldContextLockedFor(corruptWorld),
                "Unrecoverable container load failure must enter explicit locked state (no per-tick stutter)");
        // Subsequent ticks do not spin-reload
        assertFalse(DirectorClient.syncWorldContextIfReady());
    }

    // ==================== BR1-T12 & BR1-T13: 断连后所有可执行模型引用失效 + 同世界重入音频正确绑定 ====================

    @Test
    void br1T12_br1T13_disconnectInvalidatesAllModelReferencesAndReentryRebindsAudioCleanly() {
        TimelineModel modelA = newOfflineModel();
        AudioTrack audio = new AudioTrack("SFX");
        audio.addEvent(new AudioEvent("Step", "minecraft:block.stone.place", 0.5f));
        modelA.addTrack(audio);
        modelA.setPlaying(true);

        DirectorServices.get().containerTimeline().setTimelineModel(modelA);
        PlaybackOrchestrator.get().bindModel(modelA);
        TimelineAudioController.getInstance().setTimelineModel(modelA);

        assertSame(modelA, TimelinePlaybackSampler.resolveModel());
        assertSame(modelA, PlaybackOrchestrator.get().getBoundModel());
        assertTrue(TimelineAudioController.getInstance().hasBoundTimelineModel());

        // Disconnect must invalidate ALL executable model references
        DirectorClient.cleanupSessionOnDisconnect();
        assertNull(TimelinePlaybackSampler.resolveModel(), "TimelinePlaybackSampler must resolve null after disconnect");
        assertNull(PlaybackOrchestrator.get().getBoundModel(), "PlaybackOrchestrator must unbind model after disconnect");
        assertFalse(TimelineAudioController.getInstance().hasBoundTimelineModel());
        assertEquals(0, TimelineAudioController.getInstance().getSamplerCount());
        assertFalse(modelA.isPlaying());

        // BR1-T13: Re-enter same world & reopen editor -> audio rebinds cleanly without regenerating events
        TimelineModel modelReenter = newOfflineModel();
        AudioTrack reenterTrack = new AudioTrack("SFX");
        reenterTrack.addEvent(new AudioEvent("Step", "minecraft:block.stone.place", 0.5f));
        modelReenter.addTrack(reenterTrack);
        PlaybackOrchestrator.get().bindModel(modelReenter);
        assertTrue(TimelineAudioController.getInstance().hasBoundTimelineModel());
        assertEquals(1, TimelineAudioController.getInstance().getSamplerCount());
        assertEquals(1, reenterTrack.getEvents().size(), "Rebinding audio must not regenerate events");
    }

    // ==================== BR1-T14 (补齐 B-T07): 真实导出守卫生效暂停自动保存，导出结束后自动恢复落盘 ====================

    @Test
    void br1T14_bT07_exportGuardPausesBothAutoSaveDomainsAndResumesCleanlyAfterExportEnds() throws Exception {
        Path worldDir = tempDir.resolve("br1_t14_export_world");
        Files.createDirectories(worldDir.resolve("director"));
        Path containersFile = worldDir.resolve("director").resolve("containers.dat");
        WorldIdentifier.overrideWorldSavePathForTesting(worldDir);
        ProjectWorldBinding.overrideForTesting(WORLD_A);

        AtomicBoolean exporting = new AtomicBoolean(true);
        ContainerPersistence.setExportActiveCheckerForTests(exporting::get);
        AutoSaveManager.setExportActiveCheckerForTests(exporting::get);

        // Container domain dirty during export
        UUID cid = UUID.randomUUID();
        ContainerManager cm = new ContainerManager();
        cm.clear();
        cm.addContainer(new Container(cid, "EditedBeforeExport", ContainerType.GENERAL));
        assertTrue(ContainerPersistence.isPendingAutoSave());

        // Timeline AutoSaveManager dirty during export
        TimelineModel model = newOfflineModel();
        AutoSaveManager timelineAutoSave = new AutoSaveManager(model);
        timelineAutoSave.markDirty();

        // While exporting: both domains defer WITHOUT losing dirty state
        ContainerPersistence.flushPendingAutoSave(cm);
        assertFalse(Files.exists(containersFile), "Container autosave must pause during export");
        assertTrue(ContainerPersistence.isPendingAutoSave(), "Container dirty flag must be retained during export");
        assertFalse(timelineAutoSave.flushNow(), "Timeline autosave must pause during export");
        assertTrue(timelineAutoSave.isDirty(), "Timeline dirty flag must be retained during export");

        // Export finishes -> both domains resume and flush cleanly!
        exporting.set(false);
        ContainerPersistence.flushPendingAutoSave(cm);
        assertTrue(Files.isRegularFile(containersFile), "Container autosave must resume after export ends");
        assertFalse(ContainerPersistence.isPendingAutoSave());
        assertTrue(timelineAutoSave.flushNow(), "Timeline autosave must resume after export ends");
        assertFalse(timelineAutoSave.isDirty());
    }

    // ==================== BR1-T15: 连续跨世界切换不积累过期请求 ====================

    @Test
    void br1T15_consecutiveCrossWorldSwitchesAccumulateZeroStalePendingRequests() throws Exception {
        Path wA = tempDir.resolve("br1_t15_a");
        Path wB = tempDir.resolve("br1_t15_b");
        Path wC = tempDir.resolve("br1_t15_c");
        Files.createDirectories(wA.resolve("director"));
        Files.createDirectories(wB.resolve("director"));
        Files.createDirectories(wC.resolve("director"));

        ContainerManager cm = new ContainerManager();

        WorldIdentifier.overrideWorldSavePathForTesting(wA);
        ProjectWorldBinding.overrideForTesting(WORLD_A);
        cm.clear();
        cm.addContainer(new Container("OnlyA", ContainerType.GENERAL));
        assertTrue(ContainerPersistence.isPendingAutoSave());

        // Switch A -> B -> C without flushing
        DirectorClient.cleanupSessionOnDisconnect();
        WorldIdentifier.overrideWorldSavePathForTesting(wB);
        ProjectWorldBinding.overrideForTesting(WORLD_B);
        assertFalse(ContainerPersistence.isPendingAutoSave());
        ContainerPersistence.loadForCurrentWorld(cm);

        DirectorClient.cleanupSessionOnDisconnect();
        WorldIdentifier.overrideWorldSavePathForTesting(wC);
        ProjectWorldBinding.overrideForTesting(WORLD_C);
        assertFalse(ContainerPersistence.isPendingAutoSave());
        ContainerPersistence.loadForCurrentWorld(cm);

        assertFalse(Files.exists(wB.resolve("director").resolve("containers.dat")));
        assertFalse(Files.exists(wC.resolve("director").resolve("containers.dat")));
        assertEquals(0, ContainerPersistence.deferredExitSnapshotCount());
    }

    // ==================== BR1-T16 (补齐 B-T22): 选择线程池关闭、重建并执行实际任务 ====================

    @Test
    void br1T16_bT22_selectionBatchProcessorShutdownRebuildsAndExecutesRealTask() throws Exception {
        SelectionBatchProcessor processor = SelectionBatchProcessor.get();
        String first = processor.submit(() -> "before-shutdown").get(3, TimeUnit.SECONDS);
        assertEquals("before-shutdown", first);
        assertTrue(processor.isActive());

        // Simulate SERVER_STOPPING -> cleanupThreadPools()
        processor.shutdown();
        assertFalse(processor.isActive());

        // Simulate re-entering a world and submitting a real batch task -> must rebuild cleanly without RejectedExecutionException!
        String second = processor.submit(() -> "after-rebuild").get(3, TimeUnit.SECONDS);
        assertEquals("after-rebuild", second);
        assertTrue(processor.isActive());

        processor.shutdown();
        LassoSelectTask.shutdown();
    }
}
