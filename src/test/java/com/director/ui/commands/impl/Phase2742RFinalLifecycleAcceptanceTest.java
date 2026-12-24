package com.director.ui.commands.impl;

import com.director.core.DirectorServices;
import com.director.core.container.Container;
import com.director.core.container.ContainerManager;
import com.director.core.container.ContainerType;
import com.director.lighting.LightEffect;
import com.director.lighting.LightGroup;
import com.director.lighting.PointLight;
import com.director.persistence.DirectorProjectArchive;
import com.director.persistence.PersistenceSaveStatus;
import com.director.persistence.ProjectLoadTransaction;
import com.director.persistence.ProjectWorldBinding;
import com.director.timeline.model.TimelineClip;
import com.director.timeline.model.TimelineModel;
import com.director.timeline.model.TimelineTrack;
import com.director.timeline.model.TimelineViewportState;
import com.director.timeline.model.TrackType;
import com.director.timeline.model.audio.AudioTrack;
import com.director.timeline.model.camera.CameraKeyframe;
import com.director.timeline.model.weather.WeatherKeyframe;
import com.director.ui.dialogs.DialogManager;
import com.director.ui.timeline.commands.BaseTimelineCommand;
import com.director.ui.timeline.commands.TimelineCommandHistory;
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
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Phase 2.7.4.2-R 工程生命周期综合验收专项回归测试（R-01 ~ R-04）。
 * 聚焦真实生产调用链：Reload 归档脏语义、11 类持久化编辑修订号覆盖、真实 Undo/Redo、容器属性/方块修改、
 * 音频生成通知、跨维度解绑保护与不同批次事务隔离。
 */
class Phase2742RFinalLifecycleAcceptanceTest {

    private static final ProjectWorldBinding.Binding WORLD_A_OW = ProjectWorldBinding.Binding.reliable(
            "world-uuid:r2742000-0000-0000-0000-000000000001", "minecraft:overworld", "WorldR", "sess-r-a1");
    private static final ProjectWorldBinding.Binding WORLD_A_NETHER = ProjectWorldBinding.Binding.reliable(
            "world-uuid:r2742000-0000-0000-0000-000000000001", "minecraft:the_nether", "WorldR", "sess-r-a1");

    @TempDir
    Path tempDir;

    @BeforeAll
    static void init() {
        DirectorServices.initialize();
    }

    @BeforeEach
    void setUp() {
        ProjectCommandsImpl.clearActiveProjectArchive();
        com.director.actor.asset.project.ProjectAssetViews.clear();
        DirectorServices.get().containers().clear();
        ProjectWorldBinding.overrideForTesting(WORLD_A_OW);
        PersistenceSaveStatus.resetForTests();
        AutoSaveManager.setExportActiveCheckerForTests(() -> false);
    }

    @AfterEach
    void tearDown() {
        ProjectCommandsImpl.clearActiveProjectArchive();
        com.director.actor.asset.project.ProjectAssetViews.clear();
        ProjectLoadTransaction.clearActiveResetBatchThreadLocal();
        DirectorServices.get().containers().clear();
        ProjectWorldBinding.overrideForTesting(null);
        WorldIdentifier.overrideWorldSavePathForTesting(null);
        WorldIdentifier.clearCache();
        PersistenceSaveStatus.resetForTests();
        AutoSaveManager.setExportActiveCheckerForTests(null);
    }

    private Path setupWorldDir(String name) throws Exception {
        Path worldDir = tempDir.resolve(name);
        Files.createDirectories(worldDir.resolve("director"));
        WorldIdentifier.overrideWorldSavePathForTesting(worldDir);
        com.director.actor.path.ActorPathLibraryManager.reloadForCurrentWorld();
        com.director.actor.rig.skeleton.CustomRigPersistence.loadFromWorld(
                com.director.actor.rig.skeleton.CustomRigLibrary.getEditorInstance());
        com.director.actor.animation.asset.AnimationAssetPersistence.loadFromWorld(
                com.director.actor.animation.asset.AnimationAssetLibrary.getEditorInstance());
        com.director.actor.model.CustomModelPersistence.loadFromWorld(
                com.director.actor.model.CustomModelLibrary.getEditorInstance());
        return worldDir;
    }

    private TimelineModel loadArchiveModel(Path archive) {
        var previousViews = com.director.actor.asset.project.ProjectAssetViews.captureActive();
        TimelineModel verify = new TimelineModel(new TimelineViewportState(), false);
        verify.setSuppressPersistenceWrites(true);
        var res = DirectorProjectArchive.loadArchive(
                archive, verify, verify.getViewportState(), new ContainerManager());
        assertTrue(res.success(), "Archive must load: " + res.errorMessage());
        com.director.actor.asset.project.ProjectAssetViews.restore(previousViews);
        return verify;
    }

    // ==================== R-01: Reload 保存语义（含 archiveDirty、取消、放弃、保存、部分失败、解绑） ====================

    @Test
    void r01_reloadCurrentWorldRespectsArchiveDirtyAndHandlesCancelDiscardSaveAndPartialFailure() throws Exception {
        setupWorldDir("r01_world");
        TimelineModel live = new TimelineModel(new TimelineViewportState(), false);
        DialogManager dialogs = new DialogManager();
        ProjectCommandsImpl cmds = new ProjectCommandsImpl(live, dialogs, () -> {});
        AutoSaveManager autoSave = new AutoSaveManager(live);

        // 1. Save as A.director (duration 30s) and persist world workspace
        live.setDuration(30f);
        Path archiveA = tempDir.resolve("ReloadA.director");
        var snap = ProjectCommandsImpl.DialogSessionSnapshot.capture(live, WORLD_A_OW, cmds.commandSessionIdForTests());
        assertTrue(cmds.handleSaveProjectAsSelection(archiveA.toString(), null, snap));
        assertFalse(cmds.isArchiveDirty());
        byte[] aBytesAt30s = Files.readAllBytes(archiveA);

        // 2. Edit to 55s and auto-save workspace -> workspace dirty clears, archiveDirty stays TRUE!
        live.setDuration(55f);
        autoSave.markDirty();
        assertTrue(autoSave.flushNow());
        assertFalse(autoSave.isDirty());
        assertTrue(cmds.isArchiveDirty());

        // 3. Reload -> MUST prompt even though workspace dirty == false! Cancel -> zero side effects
        assertTrue(cmds.requestReloadCurrentWorld());
        assertTrue(dialogs.isOpenProjectConfirmPending(),
                "[R-01] Reload must prompt when bound archive has unsaved changes after workspace auto-save");
        dialogs.cancelOpenProjectForTests();
        assertEquals(archiveA.toAbsolutePath().normalize(), ProjectCommandsImpl.getActiveProjectArchivePath());
        assertTrue(cmds.isArchiveDirty());
        assertArrayEquals(aBytesAt30s, Files.readAllBytes(archiveA));

        // 4. Reload -> Discard -> reloads workspace (55s) and unbinds A.director WITHOUT modifying A.director!
        assertTrue(cmds.requestReloadCurrentWorld());
        dialogs.confirmOpenProjectDiscardForTests();
        assertNull(ProjectCommandsImpl.getActiveProjectArchivePath(),
                "[R-01] Successful world reload must unbind previous .director archive");
        assertArrayEquals(aBytesAt30s, Files.readAllBytes(archiveA),
                "[R-01] Discard reload must NOT modify A.director on disk");

        // 5. Re-open A.director (30s) -> discard unarchived 55s workspace prompt -> edit to 70s -> block A.director with directory
        var snap2 = ProjectCommandsImpl.DialogSessionSnapshot.capture(live, WORLD_A_OW, cmds.commandSessionIdForTests());
        assertTrue(cmds.handleOpenProjectSelection(archiveA.toString(), null, snap2));
        if (dialogs.isOpenProjectConfirmPending()) {
            dialogs.confirmOpenProjectDiscardForTests();
        }
        assertEquals(archiveA.toAbsolutePath().normalize(), ProjectCommandsImpl.getActiveProjectArchivePath());
        live.setDuration(70f);
        assertTrue(cmds.isArchiveDirty());
        Files.delete(archiveA);
        Files.createDirectories(archiveA);
        assertTrue(cmds.requestReloadCurrentWorld());
        dialogs.confirmOpenProjectSaveForTests();
        assertEquals(archiveA.toAbsolutePath().normalize(), ProjectCommandsImpl.getActiveProjectArchivePath(),
                "[R-01] Partial save failure during reload must abort reload and keep binding");
        assertTrue(cmds.isArchiveDirty());

        // 6. Unblock A.director -> Reload Save & Continue -> persists 70s to A.director AND reloads & unbinds!
        Files.delete(archiveA);
        assertTrue(cmds.requestReloadCurrentWorld());
        dialogs.confirmOpenProjectSaveForTests();
        assertNull(ProjectCommandsImpl.getActiveProjectArchivePath(),
                "[R-01] Reload after successful save must unbind archive");
        assertEquals(70f, loadArchiveModel(archiveA).getDuration(), 1e-4f,
                "[R-01] Reload Save & Continue must persist latest 70s edit to A.director");
    }

    // ==================== R-02: 全 11 类持久化编辑修订号覆盖 + 真实 Undo/Redo ====================

    @Test
    void r02_allElevenPersistentEditCategoriesAndRealUndoRedoAdvanceEditStampWhileBrowsingStaysClean() throws Exception {
        setupWorldDir("r02_world");
        TimelineModel live = new TimelineModel(new TimelineViewportState(), false);
        DialogManager dialogs = new DialogManager();
        ProjectCommandsImpl cmds = new ProjectCommandsImpl(live, dialogs, () -> {});
        Path archive = tempDir.resolve("CoverageR02.director");
        var snap = ProjectCommandsImpl.DialogSessionSnapshot.capture(live, WORLD_A_OW, cmds.commandSessionIdForTests());
        assertTrue(cmds.handleSaveProjectAsSelection(archive.toString(), null, snap));
        assertFalse(cmds.isArchiveDirty());

        // Helper: assert dirty after mutation, then Ctrl+S to re-clean
        Runnable assertDirtyAndClean = () -> {
            assertTrue(cmds.isArchiveDirty(), "Mutation must mark archiveDirty");
            assertTrue(cmds.performSave(), "Ctrl+S must succeed");
            assertFalse(cmds.isArchiveDirty(), "Ctrl+S must clear archiveDirty");
        };

        // (1) Track add / reorder / remove
        TimelineTrack camTrack = new TimelineTrack("Cam", TrackType.CAMERA);
        TimelineTrack containerTrack = new TimelineTrack("Build", TrackType.CONTAINER);
        live.addTrack(camTrack);
        assertDirtyAndClean.run();
        live.addTrack(containerTrack);
        assertDirtyAndClean.run();
        live.moveTrack(0, 1);
        assertDirtyAndClean.run();

        // (2) Clip add & clip time edit & remove
        TimelineClip clip = new TimelineClip("Clip1", 1.0f, 4.0f, 0xFF33AAFF);
        containerTrack.addClip(clip);
        assertDirtyAndClean.run();
        clip.setStartTime(2.5f);
        assertDirtyAndClean.run();
        containerTrack.removeClip(clip);
        assertDirtyAndClean.run();

        // (3) Camera keyframe
        CameraKeyframe camKf = new CameraKeyframe("CamKF", 1.0f);
        camTrack.addAutomationKeyframe(camKf);
        assertDirtyAndClean.run();
        camTrack.removeAutomationKeyframe(camKf.getId());
        assertDirtyAndClean.run();

        // (4) Actor track & clip
        TimelineTrack actorTrack = new TimelineTrack("Actor1", TrackType.ACTOR);
        live.addTrack(actorTrack);
        assertDirtyAndClean.run();
        TimelineClip actorClip = new TimelineClip("ActClip", 0f, 3f, 0xFFFFAA00);
        actorTrack.addClip(actorClip);
        assertDirtyAndClean.run();

        // (5) LightGroup & PointLight
        live.setLightGroup("stage", new LightGroup(true, 0.8f, LightEffect.NONE));
        assertDirtyAndClean.run();
        PointLight light = PointLight.create(0, 70, 0);
        live.replacePointLight(light.id(), light);
        assertDirtyAndClean.run();
        live.replacePointLight(light.id(), null);
        assertDirtyAndClean.run();

        // (6) Voxel graphic track & real VoxelClip
        TimelineTrack voxelTrack = new TimelineTrack("Voxel1", TrackType.VOXEL);
        live.addTrack(voxelTrack);
        assertDirtyAndClean.run();
        var voxelPoseA = new com.director.core.voxel.VoxelGraphic.Pose(0, 1, 2, 0, 0.125f);
        var voxelPoseB = new com.director.core.voxel.VoxelGraphic.Pose(4, 3, 0, 360, 1.0f);
        var voxelGraphic = com.director.core.voxel.VoxelGraphic.create(
                "A", 12, 2, com.director.core.voxel.VoxelGraphic.Material.CYAN, voxelPoseA, voxelPoseB);
        assertTrue(voxelTrack.addClip(new com.director.core.voxel.VoxelClip("VClip", 0f, 2f, voxelGraphic)));
        assertDirtyAndClean.run();

        // (7) Container properties & inner blocks
        Container box = new Container("StageBox", ContainerType.GENERAL);
        DirectorServices.get().containers().addContainer(box);
        assertDirtyAndClean.run();
        box.setColor(0xFF00AAFF);
        assertDirtyAndClean.run();
        box.setOpacity(0.5f);
        assertDirtyAndClean.run();
        box.addBlocks(java.util.List.of(new BlockPos(1, 64, 1)));
        assertDirtyAndClean.run();
        box.removeBlock(new BlockPos(1, 64, 1));
        assertDirtyAndClean.run();

        // (8) Audio track & audio generation notification
        AudioTrack audioTrack = new AudioTrack("SFX");
        live.addTrack(audioTrack);
        assertDirtyAndClean.run();
        live.notifyModelChanged("audio_generated");
        assertDirtyAndClean.run();

        // (9) Weather / Time / Season automation keyframe
        TimelineTrack weatherTrack = new TimelineTrack("Weather", TrackType.WEATHER);
        live.addTrack(weatherTrack);
        assertDirtyAndClean.run();
        weatherTrack.addAutomationKeyframe(new WeatherKeyframe("Rain", 2.0f));
        assertDirtyAndClean.run();

        // (10) Global project params
        live.setDuration(44f);
        assertDirtyAndClean.run();

        // (11) Real TimelineCommandHistory Execute -> Save -> Undo -> Save -> Redo!
        TimelineCommandHistory history = new TimelineCommandHistory();
        history.setModel(live);
        BaseTimelineCommand durationCmd = new BaseTimelineCommand(live, "SetDuration88") {
            private final float before = live.getDuration();
            @Override protected void doExecute() { live.setDuration(88f); }
            @Override protected void doUndo() { live.setDuration(before); }
            @Override public String getDescription() { return "SetDuration88"; }
        };
        assertEquals(com.director.ui.timeline.commands.TimelineCommand.Result.APPLIED,
                history.executeCommand(durationCmd));
        assertEquals(88f, live.getDuration(), 1e-4f);
        assertDirtyAndClean.run();

        assertTrue(history.undo(), "[R-02] Real Undo must apply");
        assertEquals(44f, live.getDuration(), 1e-4f);
        assertDirtyAndClean.run();

        assertTrue(history.redo(), "[R-02] Real Redo must apply");
        assertEquals(88f, live.getDuration(), 1e-4f);
        assertDirtyAndClean.run();

        // Pure browsing MUST NOT mark archiveDirty!
        live.setPlaying(true);
        live.advancePlaybackTime(3.0f);
        live.setCurrentTime(9.0f);
        live.setScrubbing(true);
        live.setScrubbing(false);
        live.setPlaying(false);
        live.setZoom(90f);
        live.setScrollX(50f);
        live.clearSelection();
        assertFalse(cmds.isArchiveDirty(), "[R-02] Pure browsing must never mark archiveDirty");
    }

    // ==================== R-03 & R-04: 跨维度未保存保护 + 不同批次事务隔离与 ThreadLocal 清理 ====================

    @Test
    void r03_r04_crossDimensionNeverOverwritesOriginalArchiveAndForeignResetBatchNeverCleared() throws Exception {
        Path worldDir = setupWorldDir("r03_world");
        TimelineModel live = new TimelineModel(new TimelineViewportState(), false);
        DialogManager dialogs = new DialogManager();
        ProjectCommandsImpl cmds = new ProjectCommandsImpl(live, dialogs, () -> {});

        Path owArchive = tempDir.resolve("OW_R03.director");
        live.setDuration(30f);
        var snap = ProjectCommandsImpl.DialogSessionSnapshot.capture(live, WORLD_A_OW, cmds.commandSessionIdForTests());
        assertTrue(cmds.handleSaveProjectAsSelection(owArchive.toString(), null, snap));
        byte[] owOriginalBytes = Files.readAllBytes(owArchive);

        // Edit in Overworld (unsaved archive edit), then switch to Nether
        live.setDuration(75f);
        assertTrue(cmds.isArchiveDirty());
        ProjectCommandsImpl.onDimensionChanged();
        ProjectWorldBinding.overrideForTesting(WORLD_A_NETHER);
        assertNull(ProjectCommandsImpl.getActiveProjectArchivePath());
        assertTrue(cmds.performSave(), "Workspace save in Nether succeeds without touching OW_R03.director");
        assertArrayEquals(owOriginalBytes, Files.readAllBytes(owArchive),
                "[R-03] Cross-dimension save must NEVER overwrite Overworld archive");

        // Return to Overworld -> stale binding MUST NOT resurrect
        ProjectWorldBinding.overrideForTesting(WORLD_A_OW);
        assertNull(ProjectCommandsImpl.getActiveProjectArchivePath(),
                "[R-03] Returning to Overworld must NOT resurrect stale binding");

        // R-04: Foreign reset batch protection & ThreadLocal release on writeResetCommitProof failure
        Path directorDir = worldDir.resolve("director");
        assertTrue(ProjectLoadTransaction.beginResetTransaction(directorDir, "batch-owner"));
        assertFalse(ProjectLoadTransaction.writeResetCommitProof(directorDir, "batch-intruder"),
                "[R-04] Foreign batch must not overwrite another batch's IN_PROGRESS pending_switch.json");
        assertFalse(ProjectLoadTransaction.clearResetCommitProof(directorDir, "batch-intruder"),
                "[R-04] Foreign batch must not delete another batch's pending_switch.json");
        assertTrue(ProjectLoadTransaction.hasUnresolvedTransaction(directorDir));
        // Clean up legitimate owner batch
        assertTrue(ProjectLoadTransaction.clearResetCommitProof(directorDir, "batch-owner"));
        assertFalse(ProjectLoadTransaction.hasUnresolvedTransaction(directorDir));
    }
}
