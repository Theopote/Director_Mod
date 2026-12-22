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

    // ==================== C-P01 [REGRESSION C.0.1 FIXED]: 另存为后工作区保存失败必须中止 continuation ====================

    @Test
    void cP01_saveAsAbortsContinuationWhenWorkspaceContainerSaveFails_fixedInC01() throws Exception {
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

        // [C-P01 FIXED]: .director archive is preserved, workspace failure is retained, and continuation MUST NOT execute!
        assertFalse(saveAsOk, "[C-P01] Partial workspace save failure must return false");
        assertTrue(Files.isRegularFile(exportedArchive), "[C-P01] Validly exported .director must not be deleted");
        assertTrue(PersistenceSaveStatus.hasFailure(PersistenceSaveStatus.Domain.CONTAINER),
                "[C-P01] Workspace container save failure must remain observable");
        assertTrue(ContainerPersistence.isPendingAutoSave(),
                "[C-P01] Failed container domain must retain pendingAutoSave dirty state");
        assertFalse(continuationRan[0],
                "[C-P01] Continuation MUST NOT execute when workspace container save fails");
    }

    // ==================== C-P02 [REGRESSION C.0.1 FIXED, P0]: 完整生产链拦截覆盖即将打开的目标工程 B.director ====================

    @Test
    void cP02_chainedSaveAsBlocksOverwritingTargetProjectBBeingOpened_fixedInC01() throws Exception {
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
        byte[] originalBytesB = Files.readAllBytes(targetB);

        // Live unarchived project A (duration = 12s)
        TimelineModel liveA = new TimelineModel(new TimelineViewportState(), false);
        liveA.setSuppressPersistenceWrites(true);
        liveA.setDuration(12f);
        liveA.addTrack(new TimelineTrack("TrackA", TrackType.CONTAINER));

        DialogManager dialogs = new DialogManager();
        ProjectCommandsImpl cmds = new ProjectCommandsImpl(liveA, dialogs, () -> {});
        cmds.setSuppressNativeSaveDialogForTests(true);
        var snap = ProjectCommandsImpl.DialogSessionSnapshot.capture(liveA, WORLD_A_OW, cmds.commandSessionIdForTests());

        // Full production chain: open B.director -> confirm Save As -> capture ChainedSaveOperation carrying protectedTargetPath=B
        assertTrue(cmds.handleOpenProjectSelection(targetB.toString(), null, snap));
        assertTrue(dialogs.isOpenProjectConfirmPending());
        dialogs.confirmOpenProjectSaveForTests();
        var chainedOp = cmds.pendingChainedSaveForTests();
        assertNotNull(chainedOp, "Production confirm flow must arm ChainedSaveOperation with protectedTargetPath");

        // User attempts to save A over B.director -> MUST be rejected!
        assertFalse(cmds.handleSaveProjectAsSelection(targetB.toString(), null, snap, chainedOp),
                "[C-P02] Chained Save-As must reject overwriting target B.director");
        assertArrayEquals(originalBytesB, Files.readAllBytes(targetB),
                "[C-P02] Target B.director raw bytes must remain 100% untouched");

        // Reload B.director -> still 90s!
        TimelineModel verifyB = new TimelineModel(new TimelineViewportState(), false);
        verifyB.setSuppressPersistenceWrites(true);
        assertTrue(DirectorProjectArchive.loadArchive(
                targetB, verifyB, verifyB.getViewportState(), new ContainerManager()).success());
        assertEquals(90f, verifyB.getDuration(), 1e-4f,
                "[C-P02] Original target B.director (90s) must remain intact");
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
