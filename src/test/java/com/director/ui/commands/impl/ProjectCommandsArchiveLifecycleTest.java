package com.director.ui.commands.impl;

import com.director.core.DirectorServices;
import com.director.core.container.ContainerManager;
import com.director.persistence.DirectorProjectArchive;
import com.director.persistence.PersistenceSaveStatus;
import com.director.persistence.ProjectWorldBinding;
import com.director.timeline.model.TimelineModel;
import com.director.timeline.model.TimelineViewportState;
import com.director.timeline.persistence.TimelineModelPersistence;
import com.director.ui.dialogs.DialogManager;
import com.director.util.WorldIdentifier;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Phase 2.7.4.1-A-R1: ProjectCommandsImpl 生产路径行为测试（R1-T21, R1-T22, R1-T23）。
 * 覆盖未保存修改/恢复态确认取消、保存失败中止切换、异步文件对话框过期回调拒绝。
 */
class ProjectCommandsArchiveLifecycleTest {

    private static final ProjectWorldBinding.Binding WORLD_A = ProjectWorldBinding.Binding.reliable(
            "world-uuid:aaaa0000-0000-0000-0000-000000000001", "minecraft:overworld", "WorldA", "sess-cmd-1");
    private static final ProjectWorldBinding.Binding WORLD_B = ProjectWorldBinding.Binding.reliable(
            "world-uuid:bbbb0000-0000-0000-0000-000000000002", "minecraft:overworld", "WorldB", "sess-cmd-2");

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
    }

    private TimelineModel newOfflineModel() {
        TimelineModel m = new TimelineModel(new TimelineViewportState(), false);
        m.setSuppressPersistenceWrites(true);
        return m;
    }

    @Test
    void r1T21_partialRecoveryOpenProjectConfirmCancelKeepsWorkspaceAndRecoveryIntact() {
        TimelineModel src = newOfflineModel();
        src.setDuration(65f);
        Path archive = tempDir.resolve("target_project.director");
        assertTrue(DirectorProjectArchive.saveArchive(archive, src, src.getViewportState(), new ContainerManager()).success());

        TimelineModel live = newOfflineModel();
        live.setDuration(22f);
        Path recoveredFile = tempDir.resolve("damaged_timeline.json");
        live.markRecoveredPartialLoad(recoveredFile);

        DialogManager dialogs = new DialogManager();
        ProjectCommandsImpl commands = new ProjectCommandsImpl(live, dialogs, () -> {});
        var session = ProjectCommandsImpl.DialogSessionSnapshot.capture(live, WORLD_A, commands.commandSessionIdForTests());

        // Triggering open under partial recovery must open confirmation modal instead of switching immediately
        assertTrue(commands.handleOpenProjectSelection(archive.toString(), null, session));
        assertTrue(dialogs.isOpenProjectConfirmPending());
        assertEquals(22f, live.getDuration(), 1e-4f);

        // User cancels -> workspace, duration, and partial recovery protection remain 100% untouched
        dialogs.cancelOpenProjectForTests();
        assertFalse(dialogs.isOpenProjectConfirmPending());
        assertEquals(22f, live.getDuration(), 1e-4f);
        assertTrue(live.isRecoveredPartialLoad());
    }

    @Test
    void r1T22_saveFailureDuringSaveAndContinueStopsProjectSwitch() throws Exception {
        TimelineModel src = newOfflineModel();
        src.setDuration(70f);
        Path archive = tempDir.resolve("next_project.director");
        assertTrue(DirectorProjectArchive.saveArchive(archive, src, src.getViewportState(), new ContainerManager()).success());

        // Bind live model to an unwritable directory path as recoveredTimelineFile so save() fails deterministically
        Path dirAsFile = tempDir.resolve("unwritable_dir_as_file");
        Files.createDirectories(dirAsFile);
        TimelineModel live = new TimelineModel(new TimelineViewportState(), false);
        live.setSuppressPersistenceWrites(false);
        live.setDuration(17f);
        live.markRecoveredPartialLoad(dirAsFile);

        DialogManager dialogs = new DialogManager();
        ProjectCommandsImpl commands = new ProjectCommandsImpl(live, dialogs, () -> {});
        var session = ProjectCommandsImpl.DialogSessionSnapshot.capture(live, WORLD_A, commands.commandSessionIdForTests());

        assertTrue(commands.handleOpenProjectSelection(archive.toString(), null, session));
        assertTrue(dialogs.isOpenProjectConfirmPending());

        // Choose "Save & Continue" -> save() fails on directory -> MUST abort project switch!
        dialogs.confirmOpenProjectSaveForTests();
        assertEquals(17f, live.getDuration(), 1e-4f, "Failed save MUST stop project switch");
        assertTrue(live.isRecoveredPartialLoad(), "Partial recovery flag must remain intact after failed save");
        TimelineModelPersistence.clearSaveGuard(dirAsFile);
    }

    @Test
    void r1T23_staleFileDialogCallbackRejectedAfterWorldSwitchOrRevisionChange() {
        TimelineModel src = newOfflineModel();
        src.setDuration(88f);
        Path archive = tempDir.resolve("stale_target.director");
        assertTrue(DirectorProjectArchive.saveArchive(archive, src, src.getViewportState(), new ContainerManager()).success());

        TimelineModel live = newOfflineModel();
        live.setDuration(13f);
        DialogManager dialogs = new DialogManager();
        ProjectCommandsImpl commands = new ProjectCommandsImpl(live, dialogs, () -> {});

        // Capture session in World A, then switch to World B before callback arrives
        var capturedInWorldA = ProjectCommandsImpl.DialogSessionSnapshot.capture(
                live, WORLD_A, commands.commandSessionIdForTests());
        ProjectWorldBinding.overrideForTesting(WORLD_B);

        assertFalse(commands.handleOpenProjectSelection(archive.toString(), null, capturedInWorldA),
                "Stale open callback after world switch must be rejected");
        assertEquals(13f, live.getDuration(), 1e-4f);

        // Same world, but projectRevision changed (e.g. New Project happened while dialog was open)
        ProjectWorldBinding.overrideForTesting(WORLD_A);
        var capturedBeforeReset = ProjectCommandsImpl.DialogSessionSnapshot.capture(
                live, WORLD_A, commands.commandSessionIdForTests());
        live.resetToEmpty(null);
        live.setDuration(19f);

        assertFalse(commands.handleOpenProjectSelection(archive.toString(), null, capturedBeforeReset),
                "Stale open callback after project revision change must be rejected");
        assertFalse(commands.handleSaveProjectAsSelection(tempDir.resolve("stale_out.director").toString(), null, capturedBeforeReset),
                "Stale save-as callback after project revision change must be rejected");
        assertEquals(19f, live.getDuration(), 1e-4f);
    }

    @Test
    void r2T16_r2T17_containerOnlyModificationTriggersSaveConfirmAndContainerSaveFailureAbortsSwitch() throws Exception {
        Path worldDir = tempDir.resolve("world_container_dirty");
        Path directorDir = worldDir.resolve("director");
        Files.createDirectories(directorDir);
        WorldIdentifier.overrideWorldSavePathForTesting(worldDir);

        TimelineModel src = newOfflineModel();
        src.setDuration(75f);
        Path archive = tempDir.resolve("next_after_container_dirty.director");
        assertTrue(DirectorProjectArchive.saveArchive(archive, src, src.getViewportState(), new ContainerManager()).success());

        // Mark container domain dirty (timeline itself is NOT dirty!)
        com.director.core.container.persistence.ContainerPersistence.requestAutoSave();
        assertTrue(com.director.core.container.persistence.ContainerPersistence.isPendingAutoSave());

        // Lock container file with transaction recovery block so saveForCurrentWorld fails during "Save & Continue"
        Path containersFile = directorDir.resolve("containers.dat");
        com.director.core.container.persistence.ContainerPersistence.setTransactionRecoveryBlocked(containersFile, true);

        TimelineModel live = newOfflineModel();
        live.setDuration(28f);
        DialogManager dialogs = new DialogManager();
        ProjectCommandsImpl commands = new ProjectCommandsImpl(live, dialogs, () -> {});
        var session = ProjectCommandsImpl.DialogSessionSnapshot.capture(live, WORLD_A, commands.commandSessionIdForTests());

        // Container-only dirty MUST trigger the unsaved confirmation modal (R2-T16)
        assertTrue(commands.handleOpenProjectSelection(archive.toString(), null, session));
        assertTrue(dialogs.isOpenProjectConfirmPending(),
                "Container-only modification must trigger unsaved confirmation dialog");

        // Click "Save & Continue" -> container save fails -> MUST abort project switch (R2-T17)!
        dialogs.confirmOpenProjectSaveForTests();
        assertEquals(28f, live.getDuration(), 1e-4f,
                "Container save failure during Save & Continue must abort project switch");

        com.director.core.container.persistence.ContainerPersistence.setTransactionRecoveryBlocked(containersFile, false);
    }
}
