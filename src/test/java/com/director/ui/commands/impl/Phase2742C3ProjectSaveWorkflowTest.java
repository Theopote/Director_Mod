package com.director.ui.commands.impl;

import com.director.core.DirectorServices;
import com.director.core.container.Container;
import com.director.core.container.ContainerManager;
import com.director.core.container.ContainerType;
import com.director.core.container.persistence.ContainerPersistence;
import com.director.lighting.LightEffect;
import com.director.lighting.LightGroup;
import com.director.persistence.DirectorProjectArchive;
import com.director.persistence.PersistenceSaveStatus;
import com.director.persistence.ProjectLoadTransaction;
import com.director.persistence.ProjectWorldBinding;
import com.director.timeline.model.TimelineModel;
import com.director.timeline.model.TimelineTrack;
import com.director.timeline.model.TimelineViewportState;
import com.director.timeline.model.TrackType;
import com.director.ui.dialogs.DialogManager;
import com.director.ui.timeline.state.AutoSaveManager;
import com.director.util.WorldIdentifier;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.lang.reflect.Method;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Phase 2.7.4.2-C.3 工程保存工作流与归档一致性专项回归测试（C3-T01 ~ C3-T27）。
 * 全部直接调用生产路径，并校验真实落盘的 .director 归档内容与磁盘字节，而非仅断言布尔返回值。
 */
class Phase2742C3ProjectSaveWorkflowTest {

    private static final ProjectWorldBinding.Binding WORLD_A_OW = ProjectWorldBinding.Binding.reliable(
            "world-uuid:c3002742-0000-0000-0000-000000000001", "minecraft:overworld", "WorldA", "sess-c3-a1");
    private static final ProjectWorldBinding.Binding WORLD_A_NETHER = ProjectWorldBinding.Binding.reliable(
            "world-uuid:c3002742-0000-0000-0000-000000000001", "minecraft:the_nether", "WorldA", "sess-c3-a1");
    private static final ProjectWorldBinding.Binding WORLD_B_OW = ProjectWorldBinding.Binding.reliable(
            "world-uuid:c3002742-0000-0000-0000-000000000002", "minecraft:overworld", "WorldB", "sess-c3-b1");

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

    private Path createSeedArchive(String fileName, float duration, String trackName) throws Exception {
        TimelineModel seed = new TimelineModel(new TimelineViewportState(), false);
        seed.setSuppressPersistenceWrites(true);
        seed.setDuration(duration);
        if (trackName != null) {
            seed.addTrack(new TimelineTrack(trackName, TrackType.CAMERA));
        }
        Path path = tempDir.resolve(fileName);
        var res = DirectorProjectArchive.saveArchive(
                path, seed, seed.getViewportState(), new ContainerManager(),
                WORLD_A_OW, DirectorProjectArchive.ArchiveLimits.DEFAULT);
        assertTrue(res.success(), "Seed archive must save: " + res.errorMessage());
        return path;
    }

    private TimelineModel loadArchiveModel(Path archive) {
        // Verify-only load must not leak ProjectAssetViews into the command session under test.
        var previousViews = com.director.actor.asset.project.ProjectAssetViews.captureActive();
        TimelineModel verify = new TimelineModel(new TimelineViewportState(), false);
        verify.setSuppressPersistenceWrites(true);
        var res = DirectorProjectArchive.loadArchive(
                archive, verify, verify.getViewportState(), new ContainerManager());
        assertTrue(res.success(), "Archive must load: " + res.errorMessage());
        com.director.actor.asset.project.ProjectAssetViews.restore(previousViews);
        return verify;
    }

    // ==================== C3-T01 ~ C3-T03: 工作区自动保存与归档 dirty 严格独立 ====================

    @Test
    void c3T01_T02_T03_workspaceAutoSaveDoesNotClearArchiveDirtyAndPromptsStillTriggerOnOpenAndNew() throws Exception {
        setupWorldDir("t01_world");
        Path archiveA = createSeedArchive("A.director", 30f, "CamA");
        Path archiveB = createSeedArchive("B.director", 90f, "CamB");

        TimelineModel live = new TimelineModel(new TimelineViewportState(), false);
        DialogManager dialogs = new DialogManager();
        ProjectCommandsImpl cmds = new ProjectCommandsImpl(live, dialogs, () -> {});
        AutoSaveManager autoSave = new AutoSaveManager(live);

        // Open A.director -> freshly loaded, archiveDirty == false
        var snap = ProjectCommandsImpl.DialogSessionSnapshot.capture(live, WORLD_A_OW, cmds.commandSessionIdForTests());
        assertTrue(cmds.handleOpenProjectSelection(archiveA.toString(), null, snap));
        assertEquals(archiveA.toAbsolutePath().normalize(), ProjectCommandsImpl.getActiveProjectArchivePath());
        assertFalse(cmds.isArchiveDirty(), "Freshly loaded bound archive must start clean");

        // Edit A (duration 30 -> 55) and mark workspace dirty
        live.setDuration(55f);
        autoSave.markDirty();
        assertTrue(autoSave.isDirty());
        assertTrue(cmds.isArchiveDirty(), "Editing bound project must mark archiveDirty");

        // C3-T01: AutoSave flushes workspace timeline_model.json -> workspace dirty clears, archiveDirty MUST STAY TRUE!
        assertTrue(autoSave.flushNow(), "Workspace auto-save must succeed");
        assertFalse(autoSave.isDirty(), "Workspace dirty clears after workspace auto-save");
        assertTrue(cmds.isArchiveDirty(), "[C3-T01] Workspace auto-save MUST NOT clear archiveDirty");

        // C3-T02: Opening B.director after workspace auto-save MUST STILL prompt Save & Continue!
        var snap2 = ProjectCommandsImpl.DialogSessionSnapshot.capture(live, WORLD_A_OW, cmds.commandSessionIdForTests());
        assertTrue(cmds.handleOpenProjectSelection(archiveB.toString(), null, snap2));
        assertTrue(dialogs.isOpenProjectConfirmPending(),
                "[C3-T02] Opening B after workspace auto-save must still prompt to save bound archive A");
        assertFalse(dialogs.isOpenProjectNeedsSaveAsArchive());
        dialogs.cancelOpenProjectForTests();

        // C3-T03: New Project after workspace auto-save MUST STILL prompt Save & New!
        cmds.newProject();
        assertTrue(dialogs.isNewAnimationConfirmPending(),
                "[C3-T03] New Project after workspace auto-save must still prompt");
        assertTrue(dialogs.isNewAnimationBoundDirtyWarning(),
                "[C3-T03] New Project prompt must indicate bound archive has unsaved changes");
        dialogs.cancelNewAnimationForTests();
    }

    // ==================== C3-T04 ~ C3-T06: 纯浏览不脏、撤销/重做标脏、保存期间并发编辑不被抹掉 ====================

    @Test
    void c3T04_T05_T06_pureBrowsingCleanMutationsDirtyAndEditDuringSavePreserved() throws Exception {
        setupWorldDir("t04_world");
        Path archiveA = createSeedArchive("A_browse.director", 40f, "CamA");

        TimelineModel live = new TimelineModel(new TimelineViewportState(), false);
        DialogManager dialogs = new DialogManager();
        ProjectCommandsImpl cmds = new ProjectCommandsImpl(live, dialogs, () -> {});
        AutoSaveManager autoSave = new AutoSaveManager(live);

        var snap = ProjectCommandsImpl.DialogSessionSnapshot.capture(live, WORLD_A_OW, cmds.commandSessionIdForTests());
        assertTrue(cmds.handleOpenProjectSelection(archiveA.toString(), null, snap));
        assertFalse(cmds.isArchiveDirty());
        long revClean = live.getEditRevision();

        // C3-T04: Pure play/pause/seek/scrub/zoom/scroll/selection MUST NOT bump editRevision or mark archiveDirty
        live.setPlaying(true);
        live.advancePlaybackTime(5.0f);
        live.setCurrentTime(12.5f);
        live.setScrubbing(true);
        live.setScrubbing(false);
        live.setPlaying(false);
        live.setZoom(120.0f);
        live.setScrollX(200.0f);
        live.clearSelection();
        assertEquals(revClean, live.getEditRevision(), "[C3-T04] Pure browsing must not bump editRevision");
        assertFalse(cmds.isArchiveDirty(), "[C3-T04] Pure browsing must not mark archiveDirty");

        // C3-T05: Persistent edit (e.g. Undo/Redo or track/duration change) marks archiveDirty
        live.setDuration(48f);
        assertTrue(live.getEditRevision() > revClean);
        assertTrue(cmds.isArchiveDirty(), "[C3-T05] Persistent edit must mark archiveDirty");

        // C3-T06: Edit made AFTER capturing beforeSave revision is NOT wiped by clearDirtyIfRevisionMatches
        long revBeforeSave = live.getEditRevision();
        autoSave.markDirty();
        live.setDuration(60f); // Concurrent edit advances revision!
        autoSave.clearDirtyIfRevisionMatches(revBeforeSave);
        assertTrue(autoSave.isDirty(), "[C3-T06] Edit during save must NOT be wiped by older save completion");

        // Matching revision clears dirty properly
        autoSave.clearDirtyIfRevisionMatches(live.getEditRevision());
        assertFalse(autoSave.isDirty());
    }

    // ==================== C3-T07 ~ C3-T10: Ctrl+S 与另存为语义 ====================

    @Test
    void c3T07_T08_T09_T10_ctrlSAndSaveAsSemanticsAndFailurePreservation() throws Exception {
        setupWorldDir("t07_world");
        TimelineModel live = new TimelineModel(new TimelineViewportState(), false);
        DialogManager dialogs = new DialogManager();
        ProjectCommandsImpl cmds = new ProjectCommandsImpl(live, dialogs, () -> {});

        // C3-T08: Unbound workspace -> cancel Save-As keeps unbound & content intact; Save-As binds archive
        live.setDuration(35f);
        live.addTrack(new TimelineTrack("MainCam", TrackType.CAMERA));
        var snap = ProjectCommandsImpl.DialogSessionSnapshot.capture(live, WORLD_A_OW, cmds.commandSessionIdForTests());
        assertFalse(cmds.handleSaveProjectAsSelection(null, null, snap), "Cancelled Save-As returns false");
        assertNull(ProjectCommandsImpl.getActiveProjectArchivePath());
        assertTrue(cmds.hasUnsavedArchiveWorkspace(WORLD_A_OW));

        Path archiveA = tempDir.resolve("ProjectA.director");
        assertTrue(cmds.handleSaveProjectAsSelection(archiveA.toString(), null, snap));
        assertEquals(archiveA.toAbsolutePath().normalize(), ProjectCommandsImpl.getActiveProjectArchivePath());
        assertFalse(cmds.isArchiveDirty());
        assertEquals(35f, loadArchiveModel(archiveA).getDuration(), 1e-4f);

        // C3-T07: Bound archive Ctrl+S updates bound .director and clears archiveDirty
        live.setDuration(42f);
        assertTrue(cmds.isArchiveDirty());
        assertTrue(cmds.performSave(), "[C3-T07] Ctrl+S on bound archive must succeed");
        assertFalse(cmds.isArchiveDirty(), "[C3-T07] Ctrl+S must clear archiveDirty on success");
        assertEquals(42f, loadArchiveModel(archiveA).getDuration(), 1e-4f,
                "[C3-T07] Bound .director file on disk must contain updated 42s duration");
        byte[] archiveABytesBeforeSaveAsB = Files.readAllBytes(archiveA);

        // C3-T09: A -> Save As B -> edit -> Ctrl+S updates B, leaves A 100% untouched!
        Path archiveB = tempDir.resolve("ProjectB.director");
        var snapB = ProjectCommandsImpl.DialogSessionSnapshot.capture(live, WORLD_A_OW, cmds.commandSessionIdForTests());
        assertTrue(cmds.handleSaveProjectAsSelection(archiveB.toString(), null, snapB));
        assertEquals(archiveB.toAbsolutePath().normalize(), ProjectCommandsImpl.getActiveProjectArchivePath());

        live.setDuration(77f);
        assertTrue(cmds.isArchiveDirty());
        assertTrue(cmds.performSave());
        assertFalse(cmds.isArchiveDirty());
        assertEquals(77f, loadArchiveModel(archiveB).getDuration(), 1e-4f,
                "[C3-T09] Ctrl+S after Save-As B must update B.director");
        assertArrayEquals(archiveABytesBeforeSaveAsB, Files.readAllBytes(archiveA),
                "[C3-T09] Original A.director raw bytes must remain 100% untouched");

        // C3-T10: Save As failure (directory blocking target) preserves B binding and dirty state!
        live.setDuration(88f);
        assertTrue(cmds.isArchiveDirty());
        Path blockedDir = tempDir.resolve("BlockedTarget.director");
        Files.createDirectories(blockedDir);
        assertFalse(cmds.handleSaveProjectAsSelection(blockedDir.toString(), null, snapB),
                "[C3-T10] Save-As to blocked directory must fail");
        assertEquals(archiveB.toAbsolutePath().normalize(), ProjectCommandsImpl.getActiveProjectArchivePath(),
                "[C3-T10] Failed Save-As must preserve previous archive binding B");
        assertTrue(cmds.isArchiveDirty(), "[C3-T10] Failed Save-As must preserve archiveDirty");
    }

    // ==================== C3-T11 ~ C3-T15: 新建工程工作流 ====================

    @Test
    void c3T11_T12_T13_T14_T15_newProjectWorkflows() throws Exception {
        setupWorldDir("t11_world");
        TimelineModel live = new TimelineModel(new TimelineViewportState(), false);
        DialogManager dialogs = new DialogManager();
        int[] resetCount = {0};
        dialogs.setNewAnimationConfirmCallback(() -> resetCount[0]++);
        ProjectCommandsImpl cmds = new ProjectCommandsImpl(live, dialogs, () -> {});

        // C3-T14: Default empty unbound project -> NO unnecessary save prompt, reset runs directly!
        cmds.newProject();
        assertFalse(dialogs.isNewAnimationConfirmPending(),
                "[C3-T14] Default empty project must not show unnecessary save prompt");
        assertEquals(1, resetCount[0]);

        // C3-T15: Unbound non-empty (duration-only edit) -> prompts Save-As!
        live.setDuration(65f);
        cmds.newProject();
        assertTrue(dialogs.isNewAnimationConfirmPending());
        assertTrue(dialogs.isNewAnimationUnarchivedWarning(),
                "[C3-T15] Duration-only unbound project must prompt Save-As");
        dialogs.cancelNewAnimationForTests();
        assertEquals(1, resetCount[0]);

        // Bind A.director and make dirty
        Path archiveA = tempDir.resolve("NewFlowA.director");
        var snap = ProjectCommandsImpl.DialogSessionSnapshot.capture(live, WORLD_A_OW, cmds.commandSessionIdForTests());
        assertTrue(cmds.handleSaveProjectAsSelection(archiveA.toString(), null, snap));
        byte[] originalA = Files.readAllBytes(archiveA);

        live.setDuration(99f);
        assertTrue(cmds.isArchiveDirty());

        // C3-T13: Bound dirty -> Cancel -> zero side effects
        cmds.newProject();
        assertTrue(dialogs.isNewAnimationConfirmPending());
        assertTrue(dialogs.isNewAnimationBoundDirtyWarning());
        dialogs.cancelNewAnimationForTests();
        assertEquals(1, resetCount[0], "[C3-T13] Cancel must not run reset");
        assertArrayEquals(originalA, Files.readAllBytes(archiveA), "[C3-T13] Cancel must not modify A.director");
        assertTrue(cmds.isArchiveDirty());

        // C3-T12: Bound dirty -> Discard & New -> runs reset WITHOUT modifying A.director
        cmds.newProject();
        dialogs.confirmNewAnimationDiscardForTests();
        assertEquals(2, resetCount[0], "[C3-T12] Discard & New must run reset");
        assertArrayEquals(originalA, Files.readAllBytes(archiveA),
                "[C3-T12] Discard & New must NOT modify A.director on disk");

        // C3-T11: Bound dirty -> Save & New -> updates A.director on disk AND runs reset
        cmds.newProject();
        assertTrue(dialogs.isNewAnimationBoundDirtyWarning());
        dialogs.confirmNewAnimationSaveAsForTests();
        assertEquals(3, resetCount[0], "[C3-T11] Save & New must run reset after saving");
        assertEquals(99f, loadArchiveModel(archiveA).getDuration(), 1e-4f,
                "[C3-T11] Save & New must persist latest 99s edit to A.director");
        assertFalse(cmds.isArchiveDirty());
    }

    // ==================== C3-T16 ~ C3-T20: 打开工程工作流 ====================

    @Test
    void c3T16_T17_T18_T19_T20_openProjectWorkflows() throws Exception {
        setupWorldDir("t16_world");
        Path archiveA = createSeedArchive("OpenA.director", 25f, "CamA");
        Path archiveB = createSeedArchive("OpenB.director", 80f, "CamB");
        Path corruptedB = tempDir.resolve("CorruptedB.director");
        Files.writeString(corruptedB, "not-a-valid-zip-archive");

        TimelineModel live = new TimelineModel(new TimelineViewportState(), false);
        DialogManager dialogs = new DialogManager();
        ProjectCommandsImpl cmds = new ProjectCommandsImpl(live, dialogs, () -> {});

        // Load A cleanly
        var snap = ProjectCommandsImpl.DialogSessionSnapshot.capture(live, WORLD_A_OW, cmds.commandSessionIdForTests());
        assertTrue(cmds.handleOpenProjectSelection(archiveA.toString(), null, snap));
        byte[] aBytesBeforeEdit = Files.readAllBytes(archiveA);

        // Edit A (25 -> 45)
        live.setDuration(45f);
        assertTrue(cmds.isArchiveDirty());

        // C3-T19: Open B -> Cancel -> zero side effects
        var snap2 = ProjectCommandsImpl.DialogSessionSnapshot.capture(live, WORLD_A_OW, cmds.commandSessionIdForTests());
        assertTrue(cmds.handleOpenProjectSelection(archiveB.toString(), null, snap2));
        assertTrue(dialogs.isOpenProjectConfirmPending());
        dialogs.cancelOpenProjectForTests();
        assertEquals(45f, live.getDuration(), 1e-4f);
        assertEquals(archiveA.toAbsolutePath().normalize(), ProjectCommandsImpl.getActiveProjectArchivePath());
        assertArrayEquals(aBytesBeforeEdit, Files.readAllBytes(archiveA));

        // C3-T18: Open CORRUPTED B -> Discard -> load fails, live A & A.director remain intact
        assertTrue(cmds.handleOpenProjectSelection(corruptedB.toString(), null, snap2));
        dialogs.confirmOpenProjectDiscardForTests();
        assertEquals(45f, live.getDuration(), 1e-4f, "[C3-T18] Failed open must keep live model A intact");
        assertEquals(archiveA.toAbsolutePath().normalize(), ProjectCommandsImpl.getActiveProjectArchivePath());
        assertArrayEquals(aBytesBeforeEdit, Files.readAllBytes(archiveA));

        // C3-T16: Open B -> Save & Continue -> updates A.director (45s), switches to B (80s, clean)
        assertTrue(cmds.handleOpenProjectSelection(archiveB.toString(), null, snap2));
        dialogs.confirmOpenProjectSaveForTests();
        assertEquals(45f, loadArchiveModel(archiveA).getDuration(), 1e-4f,
                "[C3-T16] Save & Continue must persist A's 45s edit before switching to B");
        assertEquals(80f, live.getDuration(), 1e-4f, "[C3-T16] Live model must now be B (80s)");
        assertEquals(archiveB.toAbsolutePath().normalize(), ProjectCommandsImpl.getActiveProjectArchivePath());
        assertFalse(cmds.isArchiveDirty(), "[C3-T16] Newly opened B must start clean");

        // C3-T17: Edit B (80 -> 95) -> Open A -> Discard & Continue -> B.director stays 80s!
        byte[] bBytesOriginal = Files.readAllBytes(archiveB);
        live.setDuration(95f);
        assertTrue(cmds.isArchiveDirty());
        var snap3 = ProjectCommandsImpl.DialogSessionSnapshot.capture(live, WORLD_A_OW, cmds.commandSessionIdForTests());
        assertTrue(cmds.handleOpenProjectSelection(archiveA.toString(), null, snap3));
        dialogs.confirmOpenProjectDiscardForTests();
        assertArrayEquals(bBytesOriginal, Files.readAllBytes(archiveB),
                "[C3-T17] Discard & Continue must NOT modify B.director on disk");
        assertEquals(45f, live.getDuration(), 1e-4f);
        assertEquals(archiveA.toAbsolutePath().normalize(), ProjectCommandsImpl.getActiveProjectArchivePath());

        // C3-T20: Unbound workspace -> Open B -> Save As over B blocked by C.0.1 protection
        ProjectCommandsImpl.clearActiveProjectArchive();
        cmds.setSuppressNativeSaveDialogForTests(true);
        var snap4 = ProjectCommandsImpl.DialogSessionSnapshot.capture(live, WORLD_A_OW, cmds.commandSessionIdForTests());
        assertTrue(cmds.handleOpenProjectSelection(archiveB.toString(), null, snap4));
        dialogs.confirmOpenProjectSaveForTests();
        var op = cmds.pendingChainedSaveForTests();
        assertNotNull(op);
        assertFalse(cmds.handleSaveProjectAsSelection(archiveB.toString(), null, snap4, op),
                "[C3-T20] C.0.1 protection must block overwriting target B.director");
        assertArrayEquals(bBytesOriginal, Files.readAllBytes(archiveB));
    }

    // ==================== C3-T21 ~ C3-T22: 跨维度与跨世界隔离 ====================

    @Test
    void c3T21_T22_crossDimensionAndCrossWorldArchiveBindingIsolation() throws Exception {
        setupWorldDir("t21_world");
        TimelineModel live = new TimelineModel(new TimelineViewportState(), false);
        DialogManager dialogs = new DialogManager();
        ProjectCommandsImpl cmds = new ProjectCommandsImpl(live, dialogs, () -> {});

        Path owArchive = tempDir.resolve("OW.director");
        var snap = ProjectCommandsImpl.DialogSessionSnapshot.capture(live, WORLD_A_OW, cmds.commandSessionIdForTests());
        assertTrue(cmds.handleSaveProjectAsSelection(owArchive.toString(), null, snap));
        assertEquals(owArchive.toAbsolutePath().normalize(), ProjectCommandsImpl.getActiveProjectArchivePath());

        // C3-T21: Switch to Nether -> unbinds; return to Overworld -> does NOT silently restore stale binding
        ProjectCommandsImpl.onDimensionChanged();
        ProjectWorldBinding.overrideForTesting(WORLD_A_NETHER);
        assertNull(ProjectCommandsImpl.getActiveProjectArchivePath());
        ProjectWorldBinding.overrideForTesting(WORLD_A_OW);
        assertNull(ProjectCommandsImpl.getActiveProjectArchivePath(),
                "[C3-T21] Returning to Overworld must not silently resurrect cleared binding");

        // C3-T22: Rebind in World A -> switch to World B -> unbinds immediately
        var snapA = ProjectCommandsImpl.DialogSessionSnapshot.capture(live, WORLD_A_OW, cmds.commandSessionIdForTests());
        assertTrue(cmds.handleSaveProjectAsSelection(owArchive.toString(), null, snapA));
        assertNotNull(ProjectCommandsImpl.getActiveProjectArchivePath());

        ProjectWorldBinding.overrideForTesting(WORLD_B_OW);
        assertNull(ProjectCommandsImpl.getActiveProjectArchivePath(),
                "[C3-T22] Switching to World B must clear World A archive binding");
        ProjectWorldBinding.overrideForTesting(WORLD_A_OW);
        assertNull(ProjectCommandsImpl.getActiveProjectArchivePath(),
                "[C3-T22] Returning to World A must not resurrect cleared binding");
    }

    // ==================== C3-T23: 非空工程判定覆盖 ====================

    @Test
    void c3T23_nonEmptyProjectDetectionCoversAllPersistedFieldsWithoutFalsePositives() {
        TimelineModel empty = new TimelineModel(new TimelineViewportState(), false);
        empty.setSuppressPersistenceWrites(true);
        assertFalse(ProjectCommandsImpl.hasMeaningfulProjectContent(empty),
                "[C3-T23] Default empty TimelineModel must return false");

        TimelineModel durOnly = new TimelineModel(new TimelineViewportState(), false);
        durOnly.setSuppressPersistenceWrites(true);
        durOnly.setDuration(45f);
        assertTrue(ProjectCommandsImpl.hasMeaningfulProjectContent(durOnly), "Duration-only edit must be detected");

        TimelineModel fpsOnly = new TimelineModel(new TimelineViewportState(), false);
        fpsOnly.setSuppressPersistenceWrites(true);
        fpsOnly.setFrameRate(24f);
        assertTrue(ProjectCommandsImpl.hasMeaningfulProjectContent(fpsOnly), "FrameRate-only edit must be detected");

        TimelineModel inOutOnly = new TimelineModel(new TimelineViewportState(), false);
        inOutOnly.setSuppressPersistenceWrites(true);
        inOutOnly.setInPoint(2f);
        assertTrue(ProjectCommandsImpl.hasMeaningfulProjectContent(inOutOnly), "InPoint-only edit must be detected");

        TimelineModel loopOnly = new TimelineModel(new TimelineViewportState(), false);
        loopOnly.setSuppressPersistenceWrites(true);
        loopOnly.setLoopEnabled(true);
        assertTrue(ProjectCommandsImpl.hasMeaningfulProjectContent(loopOnly), "Loop-only edit must be detected");

        TimelineModel speedOnly = new TimelineModel(new TimelineViewportState(), false);
        speedOnly.setSuppressPersistenceWrites(true);
        speedOnly.setPlaybackSpeed(2.0f);
        assertTrue(ProjectCommandsImpl.hasMeaningfulProjectContent(speedOnly), "Speed-only edit must be detected");

        TimelineModel lightGroupOnly = new TimelineModel(new TimelineViewportState(), false);
        lightGroupOnly.setSuppressPersistenceWrites(true);
        lightGroupOnly.setLightGroup("stage", new LightGroup(true, 0.5f, LightEffect.NONE));
        assertTrue(ProjectCommandsImpl.hasMeaningfulProjectContent(lightGroupOnly), "LightGroup-only edit must be detected");

        TimelineModel containerOnly = new TimelineModel(new TimelineViewportState(), false);
        containerOnly.setSuppressPersistenceWrites(true);
        DirectorServices.get().containers().addContainer(new Container("SoloBox", ContainerType.GENERAL));
        assertTrue(ProjectCommandsImpl.hasMeaningfulProjectContent(containerOnly), "Container-only project must be detected");
    }

    // ==================== C3-T24 ~ C3-T25: 部分保存失败重试与过期回调隔离 ====================

    @Test
    void c3T24_T25_partialSaveFailureKeepsFailedDomainDirtyAndAllowsRetryAndRejectsStaleCallbacks() throws Exception {
        Path worldDir = setupWorldDir("t24_world");
        TimelineModel live = new TimelineModel(new TimelineViewportState(), false);
        DialogManager dialogs = new DialogManager();
        ProjectCommandsImpl cmds = new ProjectCommandsImpl(live, dialogs, () -> {});

        Path archiveA = tempDir.resolve("PartialA.director");
        var snap = ProjectCommandsImpl.DialogSessionSnapshot.capture(live, WORLD_A_OW, cmds.commandSessionIdForTests());
        assertTrue(cmds.handleSaveProjectAsSelection(archiveA.toString(), null, snap));

        // C3-T24(a): Block workspace timeline_model.json with a directory while archive save succeeds
        Path timelineFile = worldDir.resolve("director").resolve("timeline_model.json");
        Files.deleteIfExists(timelineFile);
        Files.createDirectories(timelineFile);
        live.setDuration(52f);
        assertFalse(cmds.performSave(), "[C3-T24a] Partial workspace failure must return false");
        assertEquals(52f, loadArchiveModel(archiveA).getDuration(), 1e-4f,
                "[C3-T24a] Archive succeeded and contains 52s");
        assertTrue(PersistenceSaveStatus.hasFailure(PersistenceSaveStatus.Domain.TIMELINE),
                "[C3-T24a] Timeline workspace failure must remain observable");

        // Unblock and retry -> full success!
        Files.delete(timelineFile);
        assertTrue(cmds.performSave(), "[C3-T24a] Retry after unblocking must succeed");
        assertFalse(cmds.isArchiveDirty());

        // C3-T24(b): Block archive with a directory while workspace succeeds
        Files.delete(archiveA);
        Files.createDirectories(archiveA);
        live.setDuration(68f);
        assertFalse(cmds.performSave(), "[C3-T24b] Archive failure must return false");
        assertTrue(cmds.isArchiveDirty(), "[C3-T24b] Archive failure MUST keep archiveDirty == true");

        // Unblock archive and retry -> succeeds and clears archiveDirty!
        Files.delete(archiveA);
        assertTrue(cmds.performSave(), "[C3-T24b] Retry after unblocking archive must succeed");
        assertFalse(cmds.isArchiveDirty());
        assertEquals(68f, loadArchiveModel(archiveA).getDuration(), 1e-4f);

        // C3-T25: Stale confirm callback after world switch is rejected with zero side effects
        Path archiveB = createSeedArchive("StaleB.director", 15f, "CamB");
        live.setDuration(72f);
        var snapBeforeSwitch = ProjectCommandsImpl.DialogSessionSnapshot.capture(live, WORLD_A_OW, cmds.commandSessionIdForTests());
        assertTrue(cmds.handleOpenProjectSelection(archiveB.toString(), null, snapBeforeSwitch));
        assertTrue(dialogs.isOpenProjectConfirmPending());
        // Simulate world change before user clicks Save & Continue
        ProjectWorldBinding.overrideForTesting(WORLD_B_OW);
        dialogs.confirmOpenProjectSaveForTests();
        assertEquals(72f, live.getDuration(), 1e-4f, "[C3-T25] Stale callback must not switch project");
    }

    // ==================== C3-T26 ~ C3-T27: C.2-Final 遗留事务边界收尾 ====================

    @Test
    void c3T26_T27_c2FinalResetCommitProofGuardAndThreadLocalCleanup() throws Exception {
        Path worldDir = setupWorldDir("t26_world");
        Path directorDir = worldDir.resolve("director");

        // C3-T26(a): Unsafe 1-arg clearResetCommitProof(Path) overload MUST NOT exist!
        boolean oneArgExists = false;
        for (Method m : ProjectLoadTransaction.class.getDeclaredMethods()) {
            if ("clearResetCommitProof".equals(m.getName()) && m.getParameterCount() == 1) {
                oneArgExists = true;
            }
        }
        assertFalse(oneArgExists, "[C3-T26] Unsafe 1-arg clearResetCommitProof(Path) overload must be removed");

        // C3-T26(b): Blank/null/mismatched batchId MUST NOT delete existing pending_switch.json
        assertTrue(ProjectLoadTransaction.beginResetTransaction(directorDir, "batch-c3-own"));
        assertFalse(ProjectLoadTransaction.clearResetCommitProof(directorDir, null),
                "[C3-T26] Null batchId must be rejected");
        assertFalse(ProjectLoadTransaction.clearResetCommitProof(directorDir, ""),
                "[C3-T26] Blank batchId must be rejected");
        assertFalse(ProjectLoadTransaction.clearResetCommitProof(directorDir, "batch-foreign"),
                "[C3-T26] Foreign batchId must be rejected");
        assertTrue(ProjectLoadTransaction.hasUnresolvedTransaction(directorDir));

        // Matching batchId clears cleanly
        assertTrue(ProjectLoadTransaction.clearResetCommitProof(directorDir, "batch-c3-own"));
        assertFalse(ProjectLoadTransaction.hasUnresolvedTransaction(directorDir));

        // C3-T27: ThreadLocal ACTIVE_RESET_BATCH_ID is cleared cleanly by clearActiveResetBatchThreadLocal()
        assertTrue(ProjectLoadTransaction.beginResetTransaction(directorDir, "batch-c3-tl"));
        assertFalse(ProjectLoadTransaction.hasUnresolvedTransactionExcludingOwnReset(directorDir),
                "Own thread batch should be excluded while active");
        ProjectLoadTransaction.clearActiveResetBatchThreadLocal();
        assertTrue(ProjectLoadTransaction.hasUnresolvedTransactionExcludingOwnReset(directorDir),
                "[C3-T27] After clearActiveResetBatchThreadLocal(), ThreadLocal must be completely cleared");
        assertTrue(ProjectLoadTransaction.clearResetCommitProof(directorDir, "batch-c3-tl"));
    }
}
