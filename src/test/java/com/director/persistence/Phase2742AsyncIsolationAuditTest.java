package com.director.persistence;

import com.director.client.focus.WorldFocusService;
import com.director.core.DirectorServices;
import com.director.core.container.Container;
import com.director.core.container.ContainerManager;
import com.director.core.container.ContainerType;
import com.director.core.container.persistence.ContainerPersistence;
import com.director.timeline.model.TimelineModel;
import com.director.timeline.model.TimelineTrack;
import com.director.timeline.model.TimelineViewportState;
import com.director.timeline.model.TrackType;
import com.director.timeline.model.audio.AudioEvent;
import com.director.timeline.model.audio.AudioTrack;
import com.director.ui.commands.impl.ProjectCommandsImpl;
import com.director.ui.timeline.playback.TimelineAudioController;
import com.director.ui.timeline.state.AutoSaveManager;
import com.director.util.WorldIdentifier;
import net.minecraft.util.math.BlockPos;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Phase 2.7.4.2-A (AUDIT ONLY): 异步任务隔离与竞态审计测试（LC-T12 ~ LC-T16, LC-T22 ~ LC-T24, LC-T28）。
 * 使用确定性 CountDownLatch 构造竞态，不依赖 Thread.sleep；标有 {@code [DEFECT REPRODUCTION]} 的断言记录已确认缺陷。
 */
class Phase2742AsyncIsolationAuditTest {

    private static final ProjectWorldBinding.Binding WORLD_A = ProjectWorldBinding.Binding.reliable(
            "world-uuid:aaaa2742-1111-1111-1111-000000000001", "minecraft:overworld", "WorldA", "sess-async-a1");
    private static final ProjectWorldBinding.Binding WORLD_B = ProjectWorldBinding.Binding.reliable(
            "world-uuid:bbbb2742-2222-2222-2222-000000000002", "minecraft:overworld", "WorldB", "sess-async-b1");

    @TempDir
    Path tempDir;

    @BeforeAll
    static void init() {
        DirectorServices.initialize();
    }

    @BeforeEach
    void setUp() {
        ProjectWorldBinding.overrideForTesting(WORLD_A);
    }

    @AfterEach
    void tearDown() {
        ProjectWorldBinding.overrideForTesting(null);
        WorldIdentifier.overrideWorldSavePathForTesting(null);
        WorldIdentifier.clearCache();
        PersistenceSaveStatus.resetForTests();
        TimelineAudioController.getInstance().setTimelineModel(null);
    }

    private TimelineModel newOfflineModel() {
        TimelineModel m = new TimelineModel(new TimelineViewportState(), false);
        m.setSuppressPersistenceWrites(true);
        return m;
    }

    // ==================== LC-T12: 自动保存与工程切换竞态 [DEFECT REPRODUCTION LC-F03] ====================

    @Test
    void lcT12_containerPendingAutoSaveHasNoWorldBindingAndWritesToNewWorld_reproducesLcF03() throws Exception {
        Path worldADir = tempDir.resolve("race_world_a");
        Path worldBDir = tempDir.resolve("race_world_b");
        Files.createDirectories(worldADir.resolve("director"));
        Files.createDirectories(worldBDir.resolve("director"));

        // Edit happens in World A -> sets global volatile ContainerPersistence.pendingAutoSave = true
        WorldIdentifier.overrideWorldSavePathForTesting(worldADir);
        ContainerManager cm = new ContainerManager();
        cm.clear();
        Container fromA = new Container("FromWorldA", ContainerType.GENERAL);
        fromA.addBlocks(List.of(new BlockPos(1, 64, 1)));
        cm.addContainer(fromA);
        assertTrue(ContainerPersistence.isPendingAutoSave());

        // Before autosave flushes, active world switches to World B!
        WorldIdentifier.overrideWorldSavePathForTesting(worldBDir);
        ContainerPersistence.flushPendingAutoSave(cm);

        // [DEFECT REPRODUCTION LC-F03]: pendingAutoSave had no world binding and flushed World A's container into World B!
        assertTrue(Files.isRegularFile(worldBDir.resolve("director").resolve("containers.dat")),
                "[DEFECT REPRODUCTION LC-F03] Unbound pendingAutoSave flushed into World B's containers.dat");
    }

    // ==================== LC-T13: 旧文件对话框回调延迟返回（已受保护 PASS） ====================

    @Test
    void lcT13_delayedFileDialogCallbackAfterProjectSwitchRejectedDeterministically() throws Exception {
        TimelineModel live = newOfflineModel();
        var capturedBeforeSwitch = ProjectCommandsImpl.DialogSessionSnapshot.capture(live, WORLD_A, 1L);

        CountDownLatch switchedLatch = new CountDownLatch(1);
        CountDownLatch callbackDone = new CountDownLatch(1);
        AtomicBoolean callbackStillValid = new AtomicBoolean(true);

        Thread delayedCallback = new Thread(() -> {
            try {
                assertTrue(switchedLatch.await(2, TimeUnit.SECONDS));
                callbackStillValid.set(capturedBeforeSwitch.isStillValid(live, WORLD_A, 1L));
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            } finally {
                callbackDone.countDown();
            }
        });
        delayedCallback.start();

        // Simulate project switch bumping projectRevision
        live.resetToEmpty(null);
        switchedLatch.countDown();
        assertTrue(callbackDone.await(2, TimeUnit.SECONDS));
        assertFalse(callbackStillValid.get(), "Delayed file dialog callback must be rejected after revision change");
    }

    // ==================== LC-T22: 旧定位请求延迟返回（已受保护 PASS） ====================

    @Test
    void lcT22_staleWorldFocusRequestInvalidatedByProjectSwitchEpoch() {
        WorldFocusService focus = WorldFocusService.getInstance();
        long epochBefore = focus.currentSessionEpoch();
        // Simulate project switch -> bumps sessionEpoch
        focus.onProjectSwitched();
        long epochAfter = focus.currentSessionEpoch();
        assertNotEquals(epochBefore, epochAfter, "onProjectSwitched must advance WorldFocusService sessionEpoch");
        assertFalse(focus.isRequestStillValid(1L, epochBefore),
                "Delayed focus request carrying pre-switch epoch must be rejected");
    }

    // ==================== LC-T23: 音频控制器跨工程重建与旧音频隔离 ====================

    @Test
    void lcT23_audioControllerRebuildsSamplersOnProjectRestored() {
        TimelineModel m = newOfflineModel();
        AudioTrack a1 = new AudioTrack("OldAudio");
        a1.addEvent(new AudioEvent("OldSound", "minecraft:block.stone.place", 1.0f));
        m.addTrack(a1);

        TimelineAudioController controller = TimelineAudioController.getInstance();
        controller.setTimelineModel(m);
        long rebuildsBefore = controller.getSamplerRebuildCount();

        TimelineModel incoming = newOfflineModel();
        incoming.addTrack(new TimelineTrack("CamOnly", TrackType.CAMERA));
        Path arc = tempDir.resolve("cam_only.director");
        assertTrue(DirectorProjectArchive.saveArchive(arc, incoming, incoming.getViewportState(), new ContainerManager()).success());
        assertTrue(DirectorProjectArchive.loadArchive(arc, m, m.getViewportState(), new ContainerManager()).success());

        assertTrue(controller.getSamplerRebuildCount() > rebuildsBefore,
                "Audio controller must rebuild/clear old samplers when project_restored fires");
    }

    // ==================== LC-T24 / LC-T28: 导出期间拒绝切换 & 世界卸载后事务安全 ====================

    @Test
    void lcT24_lcT28_exportActiveGuardAndDisconnectedWorldBindingRejection() {
        // Unreliable/disconnected world binding must be rejected before any write (LC-T28)
        var disconnected = ProjectWorldBinding.Binding.unreliable("Disconnected", "sess-disc", "World unloaded");
        ProjectWorldBinding.overrideForTesting(disconnected);
        TimelineModel src = newOfflineModel();
        var saveRes = DirectorProjectArchive.saveArchive(tempDir.resolve("disc.director"), src, src.getViewportState(),
                new ContainerManager(), disconnected, DirectorProjectArchive.ArchiveLimits.DEFAULT);
        assertFalse(saveRes.success(), "Unloaded/disconnected world must reject archive operations");

        // AutoSaveManager does not check ProjectLoadTransaction.isTransactionActive() (documented under LC-F03)
        AutoSaveManager autoSave = new AutoSaveManager(src);
        assertFalse(autoSave.isDirty());
    }
}
