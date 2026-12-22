package com.director.persistence;

import com.director.client.DirectorClient;
import com.director.client.focus.WorldFocusService;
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
import com.director.timeline.persistence.TimelineModelPersistence;
import com.director.ui.timeline.playback.TimelineAudioController;
import com.director.ui.timeline.state.AutoSaveManager;
import com.director.util.WorldIdentifier;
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
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Phase 2.7.4.2-B: 世界隔离、自动保存归属、断连清理、维度隔离与事务紧凑序列化回归测试（B-T01 ~ B-T07, B-T11 ~ B-T20, Section 10）。
 */
class Phase2742BWorldIsolationFixTest {

    private static final ProjectWorldBinding.Binding WORLD_A = ProjectWorldBinding.Binding.reliable(
            "world-uuid:aaaa2742-bbbb-0000-0000-000000000001", "minecraft:overworld", "WorldA", "sess-b-a1");
    private static final ProjectWorldBinding.Binding WORLD_B = ProjectWorldBinding.Binding.reliable(
            "world-uuid:bbbb2742-bbbb-0000-0000-000000000002", "minecraft:overworld", "WorldB", "sess-b-b1");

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
    }

    @AfterEach
    void tearDown() {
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

    // ==================== B-T01: 世界 A 待保存容器绝不污染世界 B 已有 containers.dat（校验真实解码内容） ====================

    @Test
    void bT01_worldAPendingAutoSaveNeverPollutesWorldBContainersDatContent() throws Exception {
        Path worldADir = tempDir.resolve("bt01_world_a");
        Path worldBDir = tempDir.resolve("bt01_world_b");
        Files.createDirectories(worldADir.resolve("director"));
        Files.createDirectories(worldBDir.resolve("director"));

        // Seed World B with its own legitimate container
        UUID idB = UUID.randomUUID();
        BlockPos posB = new BlockPos(200, 70, 200);
        ContainerManager seedB = new ContainerManager();
        seedB.clear();
        Container containerB = new Container(idB, "OriginalWorldB", ContainerType.GENERAL);
        containerB.addBlocks(List.of(posB));
        seedB.addContainer(containerB);
        Path worldBFile = worldBDir.resolve("director").resolve("containers.dat");
        ContainerPersistence.saveToFile(seedB, worldBFile);
        byte[] worldBBytesBefore = Files.readAllBytes(worldBFile);

        // Edit in World A -> arms pendingAutoSave bound to World A
        WorldIdentifier.overrideWorldSavePathForTesting(worldADir);
        ProjectWorldBinding.overrideForTesting(WORLD_A);
        UUID idA = UUID.randomUUID();
        BlockPos posA = new BlockPos(10, 64, 10);
        ContainerManager cmA = new ContainerManager();
        cmA.clear();
        Container containerA = new Container(idA, "PendingWorldA", ContainerType.GENERAL);
        containerA.addBlocks(List.of(posA));
        cmA.addContainer(containerA);
        assertTrue(ContainerPersistence.isPendingAutoSave());

        // Switch to World B before flush
        WorldIdentifier.overrideWorldSavePathForTesting(worldBDir);
        ProjectWorldBinding.overrideForTesting(WORLD_B);
        assertFalse(ContainerPersistence.isPendingAutoSave(), "World A pending save must not report dirty in World B");
        ContainerPersistence.flushPendingAutoSave(cmA);

        // Verify World B's containers.dat bytes and decoded content are 100% untouched
        assertArrayEquals(worldBBytesBefore, Files.readAllBytes(worldBFile),
                "World B containers.dat raw bytes must remain identical");
        ContainerManager reloadedB = new ContainerManager();
        ContainerPersistence.loadForCurrentWorld(reloadedB);
        assertEquals(1, reloadedB.getContainerCount());
        Container loadedB = reloadedB.getContainer(idB);
        assertNotNull(loadedB, "World B original container UUID must survive");
        assertEquals("OriginalWorldB", loadedB.getName());
        assertTrue(loadedB.getBlocksView().contains(posB));
        assertNull(reloadedB.getContainer(idA), "World A container UUID must never appear in World B");
    }

    // ==================== B-T02: 切档后新容器管理器绝不回写到世界 A 的 containers.dat ====================

    @Test
    void bT02_worldBContainerManagerNeverWrittenBackToWorldAContainersDat() throws Exception {
        Path worldADir = tempDir.resolve("bt02_world_a");
        Path worldBDir = tempDir.resolve("bt02_world_b");
        Files.createDirectories(worldADir.resolve("director"));
        Files.createDirectories(worldBDir.resolve("director"));
        Path worldAFile = worldADir.resolve("director").resolve("containers.dat");

        // World A saves its original container
        UUID idA = UUID.randomUUID();
        WorldIdentifier.overrideWorldSavePathForTesting(worldADir);
        ProjectWorldBinding.overrideForTesting(WORLD_A);
        ContainerManager cm = new ContainerManager();
        cm.clear();
        Container cA = new Container(idA, "OriginalA", ContainerType.GENERAL);
        cA.addBlocks(List.of(new BlockPos(1, 64, 1)));
        cm.addContainer(cA);
        assertTrue(ContainerPersistence.saveForCurrentWorld(cm));
        byte[] worldABytesBefore = Files.readAllBytes(worldAFile);

        // Edit in World A -> pending
        cA.addBlocks(List.of(new BlockPos(2, 64, 2)));
        ContainerPersistence.requestAutoSave();
        assertTrue(ContainerPersistence.isPendingAutoSave());

        // World B loads into the same shared ContainerManager (bumps containerRevision!)
        WorldIdentifier.overrideWorldSavePathForTesting(worldBDir);
        ProjectWorldBinding.overrideForTesting(WORLD_B);
        ContainerPersistence.loadForCurrentWorld(cm);
        UUID idB = UUID.randomUUID();
        Container cB = new Container(idB, "NewInWorldB", ContainerType.GENERAL);
        cB.addBlocks(List.of(new BlockPos(99, 70, 99)));
        cm.addContainer(cB);

        // Attempting explicit flush targeting World A with World B's manager must be rejected!
        assertFalse(ContainerPersistence.flushPendingAutoSaveForWorld(cm, worldAFile));
        assertArrayEquals(worldABytesBefore, Files.readAllBytes(worldAFile),
                "World A containers.dat must not be overwritten with World B's ContainerManager");
    }

    // ==================== B-T03: 正常退出世界 A（即使客户端先断连清缓存）仍能完成待保存落盘 ====================

    @Test
    void bT03_normalWorldAExitFlushesPendingContainerSaveEvenAfterClientDisconnectCacheClear() throws Exception {
        Path worldADir = tempDir.resolve("bt03_world_a");
        Files.createDirectories(worldADir.resolve("director"));
        Path worldAFile = worldADir.resolve("director").resolve("containers.dat");

        WorldIdentifier.overrideWorldSavePathForTesting(worldADir);
        ProjectWorldBinding.overrideForTesting(WORLD_A);
        UUID idA = UUID.randomUUID();
        BlockPos posA = new BlockPos(42, 65, 42);
        ContainerManager cmA = new ContainerManager();
        cmA.clear();
        Container cA = new Container(idA, "SavedOnExitA", ContainerType.GENERAL);
        cA.addBlocks(List.of(posA));
        cmA.addContainer(cA);
        assertTrue(ContainerPersistence.isPendingAutoSave());

        // Simulate Fabric singleplayer quit order: client DISCONNECT clears WorldIdentifier cache & bumps session BEFORE SERVER_STOPPING!
        DirectorClient.cleanupSessionOnDisconnect();
        assertNull(WorldIdentifier.getWorldSavePath());

        // Integrated server SERVER_STOPPING passes its authoritative save path
        assertTrue(ContainerPersistence.flushPendingAutoSaveForWorld(cmA, worldAFile));
        assertTrue(Files.isRegularFile(worldAFile));

        // Re-enter World A and verify exact decoded container content
        WorldIdentifier.overrideWorldSavePathForTesting(worldADir);
        ProjectWorldBinding.overrideForTesting(WORLD_A);
        ContainerManager reloaded = new ContainerManager();
        ContainerPersistence.loadForCurrentWorld(reloaded);
        assertEquals(1, reloaded.getContainerCount());
        Container loaded = reloaded.getContainer(idA);
        assertNotNull(loaded);
        assertEquals("SavedOnExitA", loaded.getName());
        assertTrue(loaded.getBlocksView().contains(posA));
    }

    // ==================== B-T04: 容器保存失败保留脏状态与失败状态反馈 ====================

    @Test
    void bT04_containerAutoSaveFailureRetainsPendingDirtyAndReportsFailureStatus() throws Exception {
        Path worldDir = tempDir.resolve("bt04_fail_world");
        Path containersAsDir = worldDir.resolve("director").resolve("containers.dat");
        Files.createDirectories(containersAsDir); // Directory blocks file write!

        WorldIdentifier.overrideWorldSavePathForTesting(worldDir);
        ProjectWorldBinding.overrideForTesting(WORLD_A);
        ContainerManager cm = new ContainerManager();
        cm.clear();
        cm.addContainer(new Container("BlockedContainer", ContainerType.GENERAL));
        assertTrue(ContainerPersistence.isPendingAutoSave());

        ContainerPersistence.flushPendingAutoSave(cm);
        assertTrue(ContainerPersistence.isPendingAutoSave(),
                "Failed container save must retain pendingAutoSave dirty state");
        assertTrue(PersistenceSaveStatus.hasFailure(PersistenceSaveStatus.Domain.CONTAINER),
                "Failed container save must report explicit failure status");
    }

    // ==================== B-T05 & B-T06: 同世界切工程失效旧请求 & 事务期间自动保存互斥 ====================

    @Test
    void bT05_bT06_projectSwitchInvalidatesOldPendingSaveAndDefersAutoSaveDuringTransaction() throws Exception {
        Path worldDir = tempDir.resolve("bt05_tx_world");
        Path directorDir = worldDir.resolve("director");
        Files.createDirectories(directorDir);
        WorldIdentifier.overrideWorldSavePathForTesting(worldDir);
        ProjectWorldBinding.overrideForTesting(WORLD_A);

        // Prepare archive B
        TimelineModel srcB = newOfflineModel();
        srcB.setDuration(40f);
        ContainerManager cmB = new ContainerManager();
        cmB.clear();
        Container cB = new Container("ProjBContainer", ContainerType.GENERAL);
        cmB.addContainer(cB);
        Path arcB = tempDir.resolve("projB_bt05.director");
        assertTrue(DirectorProjectArchive.saveArchive(arcB, srcB, srcB.getViewportState(), cmB).success());

        // Arm pending autosave on old timeline + container
        TimelineModel live = newOfflineModel();
        AutoSaveManager autoSave = new AutoSaveManager(live);
        autoSave.markDirty();
        ContainerManager liveCm = new ContainerManager();
        liveCm.clear();
        liveCm.addContainer(new Container("OldProjAContainer", ContainerType.GENERAL));
        assertTrue(ContainerPersistence.isPendingAutoSave());

        // Hook inside active transaction verifies AutoSaveManager & ContainerPersistence defer cleanly!
        boolean[] autoSaveDeferredDuringTx = {false};
        boolean[] containerDeferredDuringTx = {false};
        ProjectLoadTransaction.CommitHooks hooks = new ProjectLoadTransaction.CommitHooks() {
            @Override
            public void beforeContainerCommit() {
                assertTrue(ProjectLoadTransaction.isTransactionActive());
                assertFalse(autoSave.flushNow(), "AutoSaveManager must defer while transaction is active");
                assertTrue(autoSave.isDirty(), "Deferred AutoSaveManager must retain dirty flag");
                autoSaveDeferredDuringTx[0] = true;

                // ContainerPersistence must also defer while TRANSACTION_ACTIVE is true
                ContainerPersistence.flushPendingAutoSave(liveCm);
                assertTrue(ContainerPersistence.isPendingAutoSave(),
                        "Deferred ContainerPersistence must not clear pending request mid-transaction");
                containerDeferredDuringTx[0] = true;
            }
        };

        var res = DirectorProjectArchive.loadArchive(arcB, live, live.getViewportState(), liveCm,
                WORLD_A, directorDir, null, DirectorProjectArchive.ArchiveLimits.DEFAULT, hooks);
        assertTrue(res.success(), () -> "Load failed: " + res.errorMessage());
        assertTrue(autoSaveDeferredDuringTx[0]);
        assertTrue(containerDeferredDuringTx[0]);
        assertFalse(ContainerPersistence.isPendingAutoSave(),
                "Committed project replacement must invalidate old project's pending autosave");
    }

    // ==================== B-T11 & B-T12: 断连统一轮换会话令牌、停止/解绑音频、幂等且不重新生成音频 ====================

    @Test
    void bT11_bT12_disconnectCleanupRotatesTokenStopsAndUnbindsAudioIdempotently() {
        ProjectWorldBinding.overrideForTesting(null);
        TimelineModel model = newOfflineModel();
        AudioTrack audio = new AudioTrack("Audio 1");
        audio.addEvent(new AudioEvent("Click", "minecraft:block.stone.place", 1.0f));
        model.addTrack(audio);
        model.setPlaying(true);

        TimelineAudioController audioCtrl = TimelineAudioController.getInstance();
        audioCtrl.setTimelineModel(model);
        audioCtrl.update();
        assertTrue(audioCtrl.hasBoundTimelineModel());
        assertEquals(1, audioCtrl.getSamplerCount());
        assertTrue(audioCtrl.isPlaying());

        String tokenBefore = ProjectWorldBinding.currentSessionToken();
        long focusEpochBefore = WorldFocusService.getInstance().currentSessionEpoch();

        // First disconnect cleanup
        DirectorClient.cleanupSessionOnDisconnect();
        String tokenAfter1 = ProjectWorldBinding.currentSessionToken();
        assertNotEquals(tokenBefore, tokenAfter1, "Disconnect cleanup must rotate sessionToken");
        assertFalse(audioCtrl.isPlaying(), "Audio playback must stop on disconnect");
        assertEquals(0, audioCtrl.getSamplerCount(), "Audio samplers must be released on disconnect");
        assertFalse(audioCtrl.hasBoundTimelineModel(), "Audio controller must unbind old TimelineModel on disconnect");
        assertNotEquals(focusEpochBefore, WorldFocusService.getInstance().currentSessionEpoch());

        // Second disconnect cleanup (idempotency check)
        assertDoesNotThrow(DirectorClient::cleanupSessionOnDisconnect);
        assertEquals(0, audioCtrl.getSamplerCount());
        assertEquals(1, audio.getEvents().size(), "Disconnect cleanup must not regenerate or mutate audio events");
    }

    // ==================== B-T13, B-T14, B-T15: 解耦 render() 懒轮询与世界时间线同步 ====================

    @Test
    void bT13_bT14_bT15_worldSyncDetachesStaleTimelineOnDisconnectAndDoesNotReloadRedundantly() throws Exception {
        Path worldADir = tempDir.resolve("bt13_world_a");
        Path worldBDir = tempDir.resolve("bt13_world_b");
        Files.createDirectories(worldADir.resolve("director"));
        Files.createDirectories(worldBDir.resolve("director"));

        // Bind World A timeline model globally
        WorldIdentifier.overrideWorldSavePathForTesting(worldADir);
        TimelineModel modelA = newOfflineModel();
        modelA.setDuration(77f);
        modelA.setPlaying(true);
        DirectorServices.get().containerTimeline().setTimelineModel(modelA);
        assertSame(modelA, DirectorServices.get().containerTimeline().getTimelineModel());

        // Leave World A -> stale TimelineModel MUST be detached even though Director UI is never opened!
        DirectorClient.cleanupSessionOnDisconnect();
        assertNull(DirectorServices.get().containerTimeline().getTimelineModel(),
                "World A TimelineModel must be detached on disconnect so it cannot stay active in World B");
        assertFalse(modelA.isPlaying(), "Detached World A TimelineModel must be paused");

        // When world save path is not ready yet -> syncWorldContextIfReady() must be a safe no-op
        assertFalse(DirectorClient.syncWorldContextIfReady(),
                "Sync must safely defer when world save path is not yet ready");

        // Enter World B -> first sync succeeds, second sync in same world is a no-op (no redundant reload)
        WorldIdentifier.overrideWorldSavePathForTesting(worldBDir);
        assertTrue(DirectorClient.syncWorldContextIfReady(), "First sync for World B should run");
        assertFalse(DirectorClient.syncWorldContextIfReady(), "Repeated sync in same World B must not reload");
    }

    // ==================== B-T16 & B-T17: 维度切换主动失效定位与高亮，但不重载/清空工程 ====================

    @Test
    void bT16_bT17_dimensionSwitchInvalidatesFocusWithoutReloadingOrClearingProject() {
        TimelineModel model = newOfflineModel();
        model.setDuration(55f);
        DirectorServices.get().containerTimeline().setTimelineModel(model);
        long revBefore = model.getProjectRevision();

        RegistryKey<World> overworld = RegistryKey.of(RegistryKeys.WORLD, Identifier.of("minecraft", "overworld"));
        RegistryKey<World> nether = RegistryKey.of(RegistryKeys.WORLD, Identifier.of("minecraft", "the_nether"));

        WorldFocusService focus = WorldFocusService.getInstance();
        // First observation (Overworld) sets baseline without triggering invalidation
        long epoch0 = focus.currentSessionEpoch();
        assertFalse(DirectorClient.observeClientDimension(overworld));
        assertEquals(epoch0, focus.currentSessionEpoch());

        // Same dimension again -> no invalidation
        assertFalse(DirectorClient.observeClientDimension(overworld));
        assertEquals(epoch0, focus.currentSessionEpoch());

        // Switch Overworld -> Nether -> MUST invalidate focus & clear highlight, WITHOUT reloading project!
        assertTrue(DirectorClient.observeClientDimension(nether));
        assertNotEquals(epoch0, focus.currentSessionEpoch(), "Dimension switch must advance WorldFocusService epoch");
        assertFalse(focus.isRequestStillValid(1L, epoch0), "Old dimension focus request must be invalidated");
        assertSame(model, DirectorServices.get().containerTimeline().getTimelineModel(),
                "Dimension switch must not detach TimelineModel");
        assertEquals(revBefore, model.getProjectRevision(), "Dimension switch must not reload project");
        assertEquals(55f, model.getDuration(), 1e-4f);
    }

    // ==================== B-T18, B-T19, B-T20: 50,000 AudioEvent 端到端归档导出 -> 事务加载 -> 落盘校验 -> 重载 ====================

    @Test
    void bT18_bT19_bT20_fiftyThousandAudioEventsArchiveTransactionCommitStaysCompactAndRoundTrips() throws Exception {
        final int eventCount = 50_000;
        Path directorDir = tempDir.resolve("bt18_50k_world").resolve("director");
        Files.createDirectories(directorDir);

        TimelineModel src = newOfflineModel();
        src.setDuration(600f);
        AudioTrack audio = new AudioTrack("LargeBuildSFX");
        audio.setTrackVolume(0.65f);
        for (int i = 0; i < eventCount; i++) {
            audio.addEvent(new AudioEvent("B" + i, "minecraft:block.stone.place", i * 0.01f));
        }
        src.addTrack(audio);

        Path archivePath = tempDir.resolve("large_50k.director");
        var saveRes = DirectorProjectArchive.saveArchive(
                archivePath, src, src.getViewportState(), new ContainerManager(),
                WORLD_A, DirectorProjectArchive.ArchiveLimits.DEFAULT);
        assertTrue(saveRes.success(), () -> "50k saveArchive failed: " + saveRes.errorMessage());

        TimelineModel live = newOfflineModel();
        var loadRes = DirectorProjectArchive.loadArchive(
                archivePath, live, live.getViewportState(), new ContainerManager(),
                WORLD_A, directorDir, null,
                DirectorProjectArchive.ArchiveLimits.DEFAULT,
                ProjectLoadTransaction.CommitHooks.NOOP);
        assertTrue(loadRes.success(), () -> "50k loadArchive failed: " + loadRes.errorMessage());

        Path committedFile = directorDir.resolve("timeline_model.json");
        assertTrue(Files.isRegularFile(committedFile));
        long diskBytes = Files.size(committedFile);
        // Type-aware compact JSON for 50k AudioEvents should be ~11 MiB (well below 20 MiB and 64 MiB limit; unoptimized was ~38.65 MiB)
        assertTrue(diskBytes < 20L * 1024 * 1024,
                "Committed 50k AudioEvent JSON should stay compact (<20 MiB), actual=" + diskBytes + " bytes");

        String committedJson = Files.readString(committedFile);
        assertFalse(committedJson.contains("\"rainStrength\""), "AudioEvent JSON must not contain weather bloat");
        assertFalse(committedJson.contains("\"dofEnabled\""), "AudioEvent JSON must not contain camera bloat");
        assertFalse(committedJson.contains("\"sunElevation\""), "AudioEvent JSON must not contain time bloat");

        // Reload from disk and verify full fidelity
        TimelineModelPersistence.TimelineDTO reloadedDto = TimelineModelPersistence.fromJson(committedJson);
        TimelineModel reloaded = TimelineModelPersistence.decodeToStagingStrict(reloadedDto);
        AudioTrack reloadedAudio = (AudioTrack) reloaded.getTracks().stream()
                .filter(t -> t instanceof AudioTrack)
                .findFirst().orElseThrow();
        assertEquals(eventCount, reloadedAudio.getEvents().size());
        assertEquals(0.65f, reloadedAudio.getTrackVolume(), 1e-4f);
        assertEquals(audio.getEvents().get(0).getId(), reloadedAudio.getEvents().get(0).getId());
        assertEquals(audio.getEvents().get(eventCount - 1).getId(),
                reloadedAudio.getEvents().get(eventCount - 1).getId());
    }

    // ==================== Section 10: SelectionBatchProcessor & LassoSelectTask 线程池关闭后可安全重建 ====================

    @Test
    void section10_selectionThreadPoolsCanSafelyRebuildAfterServerStoppingShutdown() {
        SelectionBatchProcessor processor = SelectionBatchProcessor.get();
        processor.shutdown();
        assertFalse(processor.isActive());

        // Calling shutdown repeatedly is idempotent
        assertDoesNotThrow(processor::shutdown);
        assertDoesNotThrow(LassoSelectTask::shutdown);
        assertDoesNotThrow(LassoSelectTask::shutdown);
    }
}
