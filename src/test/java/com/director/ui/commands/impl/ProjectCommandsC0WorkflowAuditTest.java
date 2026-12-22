package com.director.ui.commands.impl;

import com.director.core.DirectorServices;
import com.director.core.container.Container;
import com.director.core.container.ContainerManager;
import com.director.core.container.ContainerType;
import com.director.core.container.persistence.ContainerPersistence;
import com.director.persistence.DirectorProjectArchive;
import com.director.persistence.PersistenceSaveStatus;
import com.director.persistence.ProjectWorldBinding;
import com.director.timeline.model.TimelineModel;
import com.director.timeline.model.TimelineTrack;
import com.director.timeline.model.TimelineViewportState;
import com.director.timeline.model.TrackType;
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
 * Phase 2.7.4.2-C.0 (AUDIT ONLY — ZERO PRODUCTION CODE CHANGES):
 * 针对提交 585e73d 新增的工程保存/链式另存为工作流（C-P01 ~ C-P05 及附加项）的客观审计复现测试。
 */
class ProjectCommandsC0WorkflowAuditTest {

    private static final ProjectWorldBinding.Binding WORLD_A_OW = ProjectWorldBinding.Binding.reliable(
            "world-uuid:aaaa2742-cp00-0000-0000-000000000001", "minecraft:overworld", "WorldA", "sess-cp-a1");
    private static final ProjectWorldBinding.Binding WORLD_A_NETHER = ProjectWorldBinding.Binding.reliable(
            "world-uuid:aaaa2742-cp00-0000-0000-000000000001", "minecraft:the_nether", "WorldA", "sess-cp-a1");

    @TempDir
    Path tempDir;

    @BeforeAll
    static void init() {
        DirectorServices.initialize();
    }

    @BeforeEach
    void setUp() {
        ProjectCommandsImpl.clearActiveProjectArchive();
        DirectorServices.get().containers().clear();
        ProjectWorldBinding.overrideForTesting(WORLD_A_OW);
        PersistenceSaveStatus.resetForTests();
    }

    @AfterEach
    void tearDown() {
        ProjectCommandsImpl.clearActiveProjectArchive();
        DirectorServices.get().containers().clear();
        ProjectWorldBinding.overrideForTesting(null);
        WorldIdentifier.overrideWorldSavePathForTesting(null);
        WorldIdentifier.clearCache();
        PersistenceSaveStatus.resetForTests();
    }

    // ==================== C-P01 [AUDIT REPRODUCTION]: 另存为成功后忽略工作区保存失败返回值并执行 continuation ====================

    @Test
    void cP01_saveAsIgnoresWorkspaceContainerSaveFailureAndStillRunsContinuation_reproducesCP01() throws Exception {
        Path worldDir = tempDir.resolve("cp01_world");
        Path containersBlockedDir = worldDir.resolve("director").resolve("containers.dat");
        Files.createDirectories(containersBlockedDir); // Directory blocks workspace containers.dat save!
        WorldIdentifier.overrideWorldSavePathForTesting(worldDir);

        TimelineModel live = new TimelineModel(new TimelineViewportState(), false);
        live.setSuppressPersistenceWrites(true);
        live.addTrack(new TimelineTrack("Cam", TrackType.CAMERA));
        DirectorServices.get().containers().addContainer(new Container("DirtyC", ContainerType.GENERAL));
        assertTrue(ContainerPersistence.isPendingAutoSave());

        DialogManager dialogs = new DialogManager();
        ProjectCommandsImpl cmds = new ProjectCommandsImpl(live, dialogs, () -> {});
        var snap = ProjectCommandsImpl.DialogSessionSnapshot.capture(live, WORLD_A_OW, cmds.commandSessionIdForTests());

        Path exportedArchive = tempDir.resolve("cp01_export.director");
        boolean[] continuationRan = {false};
        boolean saveAsOk = cmds.handleSaveProjectAsSelection(
                exportedArchive.toString(), null, snap, () -> continuationRan[0] = true);

        // [AUDIT REPRODUCTION C-P01]: .director succeeded, workspace containers.dat save FAILED,
        // yet handleSaveProjectAsSelection returned true AND executed continuation without checking workspace save result!
        assertTrue(saveAsOk);
        assertTrue(PersistenceSaveStatus.hasFailure(PersistenceSaveStatus.Domain.CONTAINER),
                "Workspace container save actually failed");
        assertTrue(continuationRan[0],
                "[AUDIT REPRODUCTION C-P01] Continuation still executed despite workspace container save failure");
    }

    // ==================== C-P02 [AUDIT REPRODUCTION, P0]: 链式另存为允许覆盖即将打开的目标工程 B.director ====================

    @Test
    void cP02_chainedSaveAsCanOverwriteTargetProjectBBeingOpened_reproducesCP02() throws Exception {
        Path worldDir = tempDir.resolve("cp02_world");
        Files.createDirectories(worldDir.resolve("director"));
        WorldIdentifier.overrideWorldSavePathForTesting(worldDir);

        // Existing target project B.director (duration = 90s)
        TimelineModel seedB = new TimelineModel(new TimelineViewportState(), false);
        seedB.setSuppressPersistenceWrites(true);
        seedB.setDuration(90f);
        Path targetB = tempDir.resolve("B.director");
        assertTrue(DirectorProjectArchive.saveArchive(
                targetB, seedB, seedB.getViewportState(), new ContainerManager(),
                WORLD_A_OW, DirectorProjectArchive.ArchiveLimits.DEFAULT).success());

        // Live unarchived project A (duration = 12s)
        TimelineModel liveA = new TimelineModel(new TimelineViewportState(), false);
        liveA.setSuppressPersistenceWrites(true);
        liveA.setDuration(12f);
        liveA.addTrack(new TimelineTrack("TrackA", TrackType.CONTAINER));

        DialogManager dialogs = new DialogManager();
        ProjectCommandsImpl cmds = new ProjectCommandsImpl(liveA, dialogs, () -> {});
        var snap = ProjectCommandsImpl.DialogSessionSnapshot.capture(liveA, WORLD_A_OW, cmds.commandSessionIdForTests());

        // User chooses targetB as the Save-As path during chained save -> currently NOT blocked!
        assertTrue(cmds.handleSaveProjectAsSelection(targetB.toString(), null, snap, () -> {}),
                "[AUDIT REPRODUCTION C-P02] Chained Save-As allowed overwriting target B.director with Project A");

        // Reload B.director -> Project B's 90s duration has been overwritten with Project A's 12s!
        TimelineModel verifyB = new TimelineModel(new TimelineViewportState(), false);
        verifyB.setSuppressPersistenceWrites(true);
        assertTrue(DirectorProjectArchive.loadArchive(
                targetB, verifyB, verifyB.getViewportState(), new ContainerManager()).success());
        assertEquals(12f, verifyB.getDuration(), 1e-4f,
                "[AUDIT REPRODUCTION C-P02] Original target B.director (90s) was overwritten by Project A (12s)");
    }

    // ==================== C-P05 & 附加检查 [AUDIT REPRODUCTION]: 跨维度后返回静默恢复旧绑定 + 仅改时长判空 ====================

    @Test
    void cP05_andAdditional_dimensionReturnSilentlyResumesBindingAndDurationOnlyWorkspaceTreatedAsEmpty() throws Exception {
        Path worldDir = tempDir.resolve("cp05_world");
        Files.createDirectories(worldDir.resolve("director"));
        WorldIdentifier.overrideWorldSavePathForTesting(worldDir);

        TimelineModel live = new TimelineModel(new TimelineViewportState(), false);
        live.setSuppressPersistenceWrites(true);
        live.setDuration(120f); // User customized duration only (no tracks/containers yet)

        DialogManager dialogs = new DialogManager();
        ProjectCommandsImpl cmds = new ProjectCommandsImpl(live, dialogs, () -> {});

        // Additional check 1: Duration-only project is treated as empty by hasUnsavedArchiveWorkspace
        assertFalse(cmds.hasUnsavedArchiveWorkspace(WORLD_A_OW),
                "[AUDIT REPRODUCTION] Project with only custom duration/global settings is treated as empty workspace");

        // Bind archive in Overworld
        Path owArchive = tempDir.resolve("overworld_proj.director");
        var snap = ProjectCommandsImpl.DialogSessionSnapshot.capture(live, WORLD_A_OW, cmds.commandSessionIdForTests());
        assertTrue(cmds.handleSaveProjectAsSelection(owArchive.toString(), null, snap));
        assertEquals(owArchive.toAbsolutePath().normalize(), ProjectCommandsImpl.getActiveProjectArchivePath());

        // Move to Nether -> binding no longer matches
        ProjectWorldBinding.overrideForTesting(WORLD_A_NETHER);
        assertNull(ProjectCommandsImpl.getActiveProjectArchivePath());

        // Return to Overworld -> static activeProjectArchive was NOT cleared, so it silently re-activates!
        ProjectWorldBinding.overrideForTesting(WORLD_A_OW);
        assertEquals(owArchive.toAbsolutePath().normalize(), ProjectCommandsImpl.getActiveProjectArchivePath(),
                "[AUDIT REPRODUCTION C-P05] Returning to Overworld silently re-activates previous ActiveProjectArchive");
    }
}
