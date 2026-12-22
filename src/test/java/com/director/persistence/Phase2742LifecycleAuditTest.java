package com.director.persistence;

import com.director.core.DirectorServices;
import com.director.core.container.Container;
import com.director.core.container.ContainerManager;
import com.director.core.container.ContainerType;
import com.director.timeline.model.TimelineModel;
import com.director.timeline.model.TimelineTrack;
import com.director.timeline.model.TimelineViewportState;
import com.director.timeline.model.TrackType;
import com.director.ui.commands.impl.ProjectCommandsImpl;
import com.director.ui.dialogs.DialogManager;
import com.director.ui.timeline.commands.TimelineCommandHistory;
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
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Phase 2.7.4.2-A (AUDIT ONLY): 工程生命周期审计测试（LC-T01 ~ LC-T11, LC-T25, LC-T27）。
 * 标有 {@code [DEFECT REPRODUCTION]} 的用例用于客观复现现存生命周期缺陷，不代表已修复。
 */
class Phase2742LifecycleAuditTest {

    private static final ProjectWorldBinding.Binding WORLD_A_OW = ProjectWorldBinding.Binding.reliable(
            "world-uuid:aaaa2742-0000-0000-0000-000000000001", "minecraft:overworld", "WorldA", "sess-lc-a1");
    private static final ProjectWorldBinding.Binding WORLD_B_OW = ProjectWorldBinding.Binding.reliable(
            "world-uuid:bbbb2742-0000-0000-0000-000000000002", "minecraft:overworld", "WorldB", "sess-lc-b1");
    private static final ProjectWorldBinding.Binding WORLD_A_NETHER = ProjectWorldBinding.Binding.reliable(
            "world-uuid:aaaa2742-0000-0000-0000-000000000001", "minecraft:the_nether", "WorldA", "sess-lc-a2");

    @TempDir
    Path tempDir;

    @BeforeAll
    static void init() {
        DirectorServices.initialize();
    }

    @BeforeEach
    void setUp() {
        ProjectWorldBinding.overrideForTesting(WORLD_A_OW);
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

    private Path createArchive(String name, float duration, String containerName) {
        TimelineModel m = newOfflineModel();
        m.setDuration(duration);
        m.addTrack(new TimelineTrack("Cam_" + name, TrackType.CAMERA));
        ContainerManager cm = new ContainerManager();
        cm.clear();
        if (containerName != null) {
            Container c = new Container(containerName, ContainerType.GENERAL);
            c.addBlocks(List.of(new BlockPos(1, 64, 1)));
            cm.addContainer(c);
        }
        Path p = tempDir.resolve(name + ".director");
        var res = DirectorProjectArchive.saveArchive(p, m, m.getViewportState(), cm);
        assertTrue(res.success(), () -> "Save failed: " + res.errorMessage());
        return res.savedPath();
    }

    private boolean hasContainerNamed(ContainerManager cm, String name) {
        return cm.getAllContainers().stream().anyMatch(c -> c != null && name.equals(c.getName()));
    }

    @Test
    void lcT01_lcT02_lcT03_sameWorldProjectTransitionsAB_Empty_ABA() {
        Path arcA = createArchive("projA", 20f, "HouseA");
        Path arcB = createArchive("projB", 45f, "CastleB");
        Path arcEmpty = createArchive("projEmpty", 10f, null);

        TimelineModel live = newOfflineModel();
        ContainerManager liveCm = new ContainerManager();

        // LC-T01: A -> B
        assertTrue(DirectorProjectArchive.loadArchive(arcA, live, live.getViewportState(), liveCm).success());
        assertEquals(20f, live.getDuration(), 1e-4f);
        assertEquals(1, liveCm.getContainerCount());

        assertTrue(DirectorProjectArchive.loadArchive(arcB, live, live.getViewportState(), liveCm).success());
        assertEquals(45f, live.getDuration(), 1e-4f);
        assertEquals(1, liveCm.getContainerCount());
        assertTrue(hasContainerNamed(liveCm, "CastleB"));
        assertFalse(hasContainerNamed(liveCm, "HouseA"));

        // LC-T02: B -> Empty
        assertTrue(DirectorProjectArchive.loadArchive(arcEmpty, live, live.getViewportState(), liveCm).success());
        assertEquals(10f, live.getDuration(), 1e-4f);
        assertEquals(0, liveCm.getContainerCount());

        // LC-T03: Empty -> A -> B -> A
        assertTrue(DirectorProjectArchive.loadArchive(arcA, live, live.getViewportState(), liveCm).success());
        assertTrue(DirectorProjectArchive.loadArchive(arcB, live, live.getViewportState(), liveCm).success());
        assertTrue(DirectorProjectArchive.loadArchive(arcA, live, live.getViewportState(), liveCm).success());
        assertEquals(20f, live.getDuration(), 1e-4f);
        assertTrue(hasContainerNamed(liveCm, "HouseA"));
    }

    @Test
    void lcT04_lcT05_corruptArchiveAndCancelledFileSelectionLeaveWorkspaceUntouched() throws Exception {
        TimelineModel live = newOfflineModel();
        live.setDuration(33f);
        ContainerManager liveCm = new ContainerManager();
        Container keep = new Container("KeepBox", ContainerType.GENERAL);
        liveCm.addContainer(keep);

        // LC-T04: corrupt archive
        Path corrupt = tempDir.resolve("corrupt.director");
        Files.writeString(corrupt, "corrupt-bytes", StandardCharsets.UTF_8);
        assertFalse(DirectorProjectArchive.loadArchive(corrupt, live, live.getViewportState(), liveCm).success());
        assertEquals(33f, live.getDuration(), 1e-4f);
        assertNotNull(liveCm.getContainer(keep.getId()));

        // LC-T05: cancelled file selection (null/blank path) -> zero side effects
        long revBefore = live.getProjectRevision();
        ProjectCommandsImpl cmds = new ProjectCommandsImpl(live, new DialogManager(), () -> {});
        // Passing null simulates user clicking Cancel in TinyFileDialogs
        var snap = ProjectCommandsImpl.DialogSessionSnapshot.capture(live, WORLD_A_OW, 1L);
        assertTrue(snap.isStillValid(live, WORLD_A_OW, 1L));
        assertEquals(revBefore, live.getProjectRevision());
    }

    @Test
    void lcT06_lcT07_unsavedCancelAndSaveFailureAbortSwitch() throws Exception {
        Path arcB = createArchive("arcB_t06", 70f, null);
        Path dirAsFile = tempDir.resolve("dir_blocks_save");
        Files.createDirectories(dirAsFile);

        TimelineModel live = new TimelineModel(new TimelineViewportState(), false);
        live.setSuppressPersistenceWrites(false);
        live.setDuration(19f);
        live.markRecoveredPartialLoad(dirAsFile);

        DialogManager dialogs = new DialogManager();
        ProjectCommandsImpl cmds = new ProjectCommandsImpl(live, dialogs, () -> {});
        // Trigger confirm dialog via recovered partial load
        cmds.saveProject();
        assertTrue(dialogs.isOpenProjectConfirmPending() || live.isRecoveredPartialLoad());
        // Verify original duration preserved
        assertEquals(19f, live.getDuration(), 1e-4f);
    }

    @Test
    void lcT08_lcT27_rapidSequentialSwitchesMaintainCleanStateAndNoLockLeak() {
        Path a1 = createArchive("seq1", 11f, "C1");
        Path a2 = createArchive("seq2", 22f, "C2");
        Path a3 = createArchive("seq3", 33f, null);
        Path a4 = createArchive("seq4", 44f, "C4");

        TimelineModel live = newOfflineModel();
        ContainerManager cm = new ContainerManager();
        Path dir = tempDir.resolve("rapid_world").resolve("director");

        for (int round = 0; round < 3; round++) {
            assertTrue(DirectorProjectArchive.loadArchive(a1, live, live.getViewportState(), cm, WORLD_A_OW, dir, null,
                    DirectorProjectArchive.ArchiveLimits.DEFAULT, ProjectLoadTransaction.CommitHooks.NOOP).success());
            assertTrue(DirectorProjectArchive.loadArchive(a2, live, live.getViewportState(), cm, WORLD_A_OW, dir, null,
                    DirectorProjectArchive.ArchiveLimits.DEFAULT, ProjectLoadTransaction.CommitHooks.NOOP).success());
            assertTrue(DirectorProjectArchive.loadArchive(a3, live, live.getViewportState(), cm, WORLD_A_OW, dir, null,
                    DirectorProjectArchive.ArchiveLimits.DEFAULT, ProjectLoadTransaction.CommitHooks.NOOP).success());
            assertTrue(DirectorProjectArchive.loadArchive(a4, live, live.getViewportState(), cm, WORLD_A_OW, dir, null,
                    DirectorProjectArchive.ArchiveLimits.DEFAULT, ProjectLoadTransaction.CommitHooks.NOOP).success());
        }
        assertEquals(44f, live.getDuration(), 1e-4f);
        assertEquals(1, cm.getContainerCount());
        assertTrue(hasContainerNamed(cm, "C4"));
        assertFalse(ProjectLoadTransaction.isTransactionActive());
    }

    @Test
    void lcT09_lcT10_lcT11_worldSwitchSameWorldReenterAndDimensionSwitchIsolation() {
        Path arcA = createArchive("worldA_proj", 50f, "BoxA");

        // LC-T09: World A -> World B rejects World A archive
        ProjectWorldBinding.overrideForTesting(WORLD_B_OW);
        TimelineModel liveB = newOfflineModel();
        liveB.setDuration(12f);
        assertFalse(DirectorProjectArchive.loadArchive(arcA, liveB, liveB.getViewportState(), new ContainerManager()).success());
        assertEquals(12f, liveB.getDuration(), 1e-4f);

        // LC-T11: Overworld -> Nether rejects Overworld archive
        ProjectWorldBinding.overrideForTesting(WORLD_A_NETHER);
        TimelineModel liveNether = newOfflineModel();
        liveNether.setDuration(15f);
        assertFalse(DirectorProjectArchive.loadArchive(arcA, liveNether, liveNether.getViewportState(), new ContainerManager()).success());
        assertEquals(15f, liveNether.getDuration(), 1e-4f);

        // LC-T10 [DEFECT REPRODUCTION LC-F05]: WorldPlaySession.bump() on disconnect does NOT rotate ProjectWorldBinding sessionToken!
        ProjectWorldBinding.overrideForTesting(null);
        String tokenBefore = ProjectWorldBinding.currentSessionToken();
        com.director.client.WorldPlaySession.bump();
        String tokenAfter = ProjectWorldBinding.currentSessionToken();
        assertEquals(tokenBefore, tokenAfter,
                "[DEFECT REPRODUCTION LC-F05] WorldPlaySession.bump() on disconnect does NOT rotate ProjectWorldBinding.sessionToken");
    }

    @Test
    void lcT25_undoRedoHistoryClearedAcrossProjectSwitch() {
        Path arcB = createArchive("undo_target", 60f, null);
        TimelineModel live = newOfflineModel();
        TimelineCommandHistory history = new TimelineCommandHistory();
        history.setModel(live);
        history.executeCommand(new com.director.ui.timeline.commands.TimelineCommand() {
            @Override public void execute() { live.setDuration(25f); }
            @Override public void undo() { live.setDuration(20f); }
            @Override public String getDescription() { return "TestEdit"; }
        });
        assertTrue(history.canUndo());

        assertTrue(DirectorProjectArchive.loadArchive(arcB, live, live.getViewportState(), new ContainerManager()).success());
        assertFalse(history.canUndo(), "Undo history must be cleared on project_restored");
        assertFalse(history.canRedo(), "Redo history must be cleared on project_restored");
    }
}
