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
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Locale;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Phase 2.7.4.2-C.0.1: 工程文件安全热修复与链式保存保护回归测试（C01-T01 ~ C01-T18）。
 * 覆盖完整生产调用链（打开工程 -> 确认保存 -> 链式另存为 -> 继续打开/新建），全部路径断言比对真实文件原始字节。
 */
class Phase2742C01ProjectFileSafetyTest {

    private static final ProjectWorldBinding.Binding WORLD_A = ProjectWorldBinding.Binding.reliable(
            "world-uuid:aaaa2742-c010-0000-0000-000000000001", "minecraft:overworld", "WorldA", "sess-c01-a1");
    private static final ProjectWorldBinding.Binding WORLD_B = ProjectWorldBinding.Binding.reliable(
            "world-uuid:bbbb2742-c010-0000-0000-000000000002", "minecraft:overworld", "WorldB", "sess-c01-b1");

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
        ProjectWorldBinding.overrideForTesting(WORLD_A);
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

    private Path createArchive(Path file, float duration, String trackName) {
        TimelineModel seed = new TimelineModel(new TimelineViewportState(), false);
        seed.setSuppressPersistenceWrites(true);
        seed.setDuration(duration);
        seed.addTrack(new TimelineTrack(trackName, TrackType.CAMERA));
        var res = DirectorProjectArchive.saveArchive(
                file, seed, seed.getViewportState(), new ContainerManager(),
                WORLD_A, DirectorProjectArchive.ArchiveLimits.DEFAULT);
        assertTrue(res.success(), () -> "Seed save failed: " + res.errorMessage());
        return res.savedPath();
    }

    private ProjectCommandsImpl.ChainedSaveOperation armOpenConfirmChain(
            ProjectCommandsImpl cmds, DialogManager dialogs, TimelineModel live, Path targetB) {
        cmds.setSuppressNativeSaveDialogForTests(true);
        var snap = ProjectCommandsImpl.DialogSessionSnapshot.capture(live, WORLD_A, cmds.commandSessionIdForTests());
        assertTrue(cmds.handleOpenProjectSelection(targetB.toString(), null, snap));
        assertTrue(dialogs.isOpenProjectConfirmPending());
        assertTrue(dialogs.isOpenProjectNeedsSaveAsArchive());
        dialogs.confirmOpenProjectSaveForTests();
        var op = cmds.pendingChainedSaveForTests();
        assertNotNull(op, "Confirm Save-As must arm ChainedSaveOperation");
        return op;
    }

    // ==================== C01-T01 ~ C01-T03: 同路径、自动补扩展名、规范化别名冲突拦截 ====================

    @Test
    void c01T01_T02_T03_blocksExactExtensionAutoAppendAndNormalizedPathAliases() throws Exception {
        Path worldDir = tempDir.resolve("t01_world");
        Files.createDirectories(worldDir.resolve("director"));
        WorldIdentifier.overrideWorldSavePathForTesting(worldDir);

        Path dirB = tempDir.resolve("projects");
        Files.createDirectories(dirB.resolve("sub"));
        Path targetB = createArchive(dirB.resolve("TargetB.director"), 85f, "CamB");
        byte[] bytesBefore = Files.readAllBytes(targetB);

        TimelineModel liveA = new TimelineModel(new TimelineViewportState(), false);
        liveA.setSuppressPersistenceWrites(true);
        liveA.setDuration(14f);
        liveA.addTrack(new TimelineTrack("TrackA", TrackType.CONTAINER));

        DialogManager dialogs = new DialogManager();
        ProjectCommandsImpl cmds = new ProjectCommandsImpl(liveA, dialogs, () -> {});
        var op = armOpenConfirmChain(cmds, dialogs, liveA, targetB);

        // C01-T01: Exact same path
        assertFalse(cmds.handleSaveProjectAsSelection(targetB.toString(), null, op.session, op));
        assertArrayEquals(bytesBefore, Files.readAllBytes(targetB));

        // C01-T02: Missing .director extension (auto-appended to TargetB.director)
        Path withoutExt = dirB.resolve("TargetB");
        assertFalse(cmds.handleSaveProjectAsSelection(withoutExt.toString(), null, op.session, op));
        assertArrayEquals(bytesBefore, Files.readAllBytes(targetB));

        // C01-T03: Non-normalized path alias (projects/sub/../TargetB.director)
        Path alias = dirB.resolve("sub").resolve("..").resolve("TargetB.director");
        assertFalse(cmds.handleSaveProjectAsSelection(alias.toString(), null, op.session, op));
        assertArrayEquals(bytesBefore, Files.readAllBytes(targetB));

        // Workspace untouched, active archive still unbound
        assertEquals(14f, liveA.getDuration(), 1e-4f);
        assertNull(ProjectCommandsImpl.getActiveProjectArchivePath());
    }

    // ==================== C01-T04: 硬链接 / 符号链接别名指向 B.director ====================

    @Test
    void c01T04_blocksHardLinkOrSymlinkAliasPointingToTargetB() throws Exception {
        Path worldDir = tempDir.resolve("t04_world");
        Files.createDirectories(worldDir.resolve("director"));
        WorldIdentifier.overrideWorldSavePathForTesting(worldDir);

        Path targetB = createArchive(tempDir.resolve("RealB.director"), 75f, "CamB");
        byte[] bytesBefore = Files.readAllBytes(targetB);

        Path linkAlias = tempDir.resolve("LinkToB.director");
        boolean linkCreated = false;
        try {
            Files.createLink(linkAlias, targetB);
            linkCreated = true;
        } catch (Exception ignored) {
            try {
                Files.createSymbolicLink(linkAlias, targetB);
                linkCreated = true;
            } catch (Exception ignored2) {
                linkCreated = false;
            }
        }
        Assumptions.assumeTrue(linkCreated, "Platform/permissions do not support hard links or symlinks");

        TimelineModel liveA = new TimelineModel(new TimelineViewportState(), false);
        liveA.setSuppressPersistenceWrites(true);
        liveA.setDuration(10f);
        liveA.addTrack(new TimelineTrack("TrackA", TrackType.CONTAINER));

        DialogManager dialogs = new DialogManager();
        ProjectCommandsImpl cmds = new ProjectCommandsImpl(liveA, dialogs, () -> {});
        var op = armOpenConfirmChain(cmds, dialogs, liveA, targetB);

        assertFalse(cmds.handleSaveProjectAsSelection(linkAlias.toString(), null, op.session, op),
                "[C01-T04] Hard/symbolic link pointing to targetB must be blocked");
        assertArrayEquals(bytesBefore, Files.readAllBytes(targetB));
    }

    // ==================== C01-T05: Windows 大小写别名冲突 ====================

    @Test
    void c01T05_blocksWindowsCaseInsensitiveAliasConflict() throws Exception {
        boolean isWindows = System.getProperty("os.name", "").toLowerCase(Locale.ROOT).contains("win");
        Assumptions.assumeTrue(isWindows, "Case-insensitive path alias test applies on Windows");

        Path worldDir = tempDir.resolve("t05_world");
        Files.createDirectories(worldDir.resolve("director"));
        WorldIdentifier.overrideWorldSavePathForTesting(worldDir);

        Path targetB = createArchive(tempDir.resolve("CaseTargetB.director"), 66f, "CamB");
        byte[] bytesBefore = Files.readAllBytes(targetB);

        TimelineModel liveA = new TimelineModel(new TimelineViewportState(), false);
        liveA.setSuppressPersistenceWrites(true);
        liveA.setDuration(11f);
        liveA.addTrack(new TimelineTrack("TrackA", TrackType.CONTAINER));

        DialogManager dialogs = new DialogManager();
        ProjectCommandsImpl cmds = new ProjectCommandsImpl(liveA, dialogs, () -> {});
        var op = armOpenConfirmChain(cmds, dialogs, liveA, targetB);

        Path caseAlias = tempDir.resolve("casetargetb.DIRECTOR");
        assertFalse(cmds.handleSaveProjectAsSelection(caseAlias.toString(), null, op.session, op),
                "[C01-T05] Case-insensitive Windows alias must be blocked");
        assertArrayEquals(bytesBefore, Files.readAllBytes(targetB));
    }

    // ==================== C01-T06 & C01-T18: 冲突拒绝后重试新路径 C.director 成功并继续打开 B.director ====================

    @Test
    void c01T06_T18_validSaveAsCContinuesToOpenBAndRetryAfterConflictWorks() throws Exception {
        Path worldDir = tempDir.resolve("t06_world");
        Files.createDirectories(worldDir.resolve("director"));
        WorldIdentifier.overrideWorldSavePathForTesting(worldDir);

        Path targetB = createArchive(tempDir.resolve("OpenMeB.director"), 95f, "CamB");
        byte[] bytesBeforeB = Files.readAllBytes(targetB);

        TimelineModel liveA = new TimelineModel(new TimelineViewportState(), false);
        liveA.setSuppressPersistenceWrites(true);
        liveA.setDuration(17f);
        liveA.addTrack(new TimelineTrack("TrackA", TrackType.CONTAINER));

        DialogManager dialogs = new DialogManager();
        ProjectCommandsImpl cmds = new ProjectCommandsImpl(liveA, dialogs, () -> {});
        var op = armOpenConfirmChain(cmds, dialogs, liveA, targetB);

        // First attempt hits C-P02 conflict -> rejected, op NOT consumed
        assertFalse(cmds.handleSaveProjectAsSelection(targetB.toString(), null, op.session, op));
        assertArrayEquals(bytesBeforeB, Files.readAllBytes(targetB));

        // C01-T18 / C01-T06: Retry with distinct path SaveAsC.director -> saves A to C AND automatically opens B!
        Path saveAsC = tempDir.resolve("SaveAsC.director");
        assertTrue(cmds.handleSaveProjectAsSelection(saveAsC.toString(), null, op.session, op));

        // Verify C.director actually holds Project A (17s)
        TimelineModel verifyC = new TimelineModel(new TimelineViewportState(), false);
        verifyC.setSuppressPersistenceWrites(true);
        assertTrue(DirectorProjectArchive.loadArchive(
                saveAsC, verifyC, verifyC.getViewportState(), new ContainerManager()).success());
        assertEquals(17f, verifyC.getDuration(), 1e-4f, "Saved C.director must contain Project A");

        // Verify live workspace switched to Project B (95s) and active archive is now B!
        assertEquals(95f, liveA.getDuration(), 1e-4f, "Continuation must have opened Project B");
        assertEquals(targetB.toAbsolutePath().normalize(), ProjectCommandsImpl.getActiveProjectArchivePath());
    }

    // ==================== C01-T07: 普通独立另存为保留合法覆盖 ====================

    @Test
    void c01T07_standaloneSaveAsStillAllowsLegitimateOverwrite() throws Exception {
        Path worldDir = tempDir.resolve("t07_world");
        Files.createDirectories(worldDir.resolve("director"));
        WorldIdentifier.overrideWorldSavePathForTesting(worldDir);

        Path existing = createArchive(tempDir.resolve("Existing.director"), 20f, "OldCam");

        TimelineModel live = new TimelineModel(new TimelineViewportState(), false);
        live.setSuppressPersistenceWrites(true);
        live.setDuration(50f);
        DialogManager dialogs = new DialogManager();
        ProjectCommandsImpl cmds = new ProjectCommandsImpl(live, dialogs, () -> {});
        var snap = ProjectCommandsImpl.DialogSessionSnapshot.capture(live, WORLD_A, cmds.commandSessionIdForTests());

        assertTrue(cmds.handleSaveProjectAsSelection(existing.toString(), null, snap));
        TimelineModel reloaded = new TimelineModel(new TimelineViewportState(), false);
        reloaded.setSuppressPersistenceWrites(true);
        assertTrue(DirectorProjectArchive.loadArchive(
                existing, reloaded, reloaded.getViewportState(), new ContainerManager()).success());
        assertEquals(50f, reloaded.getDuration(), 1e-4f);
    }

    // ==================== C01-T08, C01-T09, C01-T10, C01-T11: 三域失败矩阵 ====================

    @Test
    void c01T08_T09_T10_T11_domainFailureMatrixPreservesArchiveAndAbortsContinuation() throws Exception {
        Path worldDir = tempDir.resolve("t08_world");
        Files.createDirectories(worldDir.resolve("director"));
        WorldIdentifier.overrideWorldSavePathForTesting(worldDir);

        // C01-T08: Archive save fails (target is a directory) -> continuation does NOT run
        TimelineModel live = new TimelineModel(new TimelineViewportState(), false);
        live.setSuppressPersistenceWrites(true);
        live.setDuration(23f);
        DialogManager dialogs = new DialogManager();
        ProjectCommandsImpl cmds = new ProjectCommandsImpl(live, dialogs, () -> {});
        var snap = ProjectCommandsImpl.DialogSessionSnapshot.capture(live, WORLD_A, cmds.commandSessionIdForTests());

        Path archiveAsDir = tempDir.resolve("dir_archive.director");
        Files.createDirectories(archiveAsDir);
        AtomicInteger runs = new AtomicInteger(0);
        assertFalse(cmds.handleSaveProjectAsSelection(archiveAsDir.toString(), null, snap, runs::incrementAndGet));
        assertEquals(0, runs.get());

        // C01-T09: Archive succeeds, Timeline save fails (unconfirmed partial recovery) -> continuation does NOT run, archive stays readable!
        live.setSuppressPersistenceWrites(false);
        live.markRecoveredPartialLoad(worldDir.resolve("director").resolve("timeline_model.json"));
        Path arcT09 = tempDir.resolve("t09_partial.director");
        assertFalse(cmds.handleSaveProjectAsSelection(arcT09.toString(), null, snap, runs::incrementAndGet));
        assertEquals(0, runs.get(), "[C01-T09] Timeline save failure must abort continuation");
        assertTrue(Files.isRegularFile(arcT09), "[C01-T11] Validly exported .director must be kept");
        TimelineModel checkArc = new TimelineModel(new TimelineViewportState(), false);
        checkArc.setSuppressPersistenceWrites(true);
        assertTrue(DirectorProjectArchive.loadArchive(
                arcT09, checkArc, checkArc.getViewportState(), new ContainerManager()).success());
        assertEquals(23f, checkArc.getDuration(), 1e-4f);

        // C01-T10 & C01-T11: Archive succeeds, Container save fails -> continuation aborted, failure status + dirty retained
        live.clearRecoveryContext();
        live.setSuppressPersistenceWrites(true);
        Files.createDirectories(worldDir.resolve("director").resolve("containers.dat"));
        DirectorServices.get().containers().addContainer(new Container("FailBox", ContainerType.GENERAL));
        assertTrue(ContainerPersistence.isPendingAutoSave());

        Path arcT10 = tempDir.resolve("t10_partial.director");
        assertFalse(cmds.handleSaveProjectAsSelection(arcT10.toString(), null, snap, runs::incrementAndGet));
        assertEquals(0, runs.get(), "[C01-T10] Container save failure must abort continuation");
        assertTrue(PersistenceSaveStatus.hasFailure(PersistenceSaveStatus.Domain.CONTAINER));
        assertTrue(ContainerPersistence.isPendingAutoSave());
        assertTrue(Files.isRegularFile(arcT10));
    }

    // ==================== C01-T12 ~ C01-T17: 取消、切世界、切工程、新弹窗替换、一次性执行、保存后会话失效 ====================

    @Test
    void c01T12_T13_T14_T15_T16_T17_continuationSessionOwnershipAndAtMostOnceExecution() throws Exception {
        Path worldDir = tempDir.resolve("t12_world");
        Files.createDirectories(worldDir.resolve("director"));
        WorldIdentifier.overrideWorldSavePathForTesting(worldDir);

        TimelineModel live = new TimelineModel(new TimelineViewportState(), false);
        live.setSuppressPersistenceWrites(true);
        live.setDuration(30f);
        live.addTrack(new TimelineTrack("T1", TrackType.CONTAINER));
        DialogManager dialogs = new DialogManager();
        ProjectCommandsImpl cmds = new ProjectCommandsImpl(live, dialogs, () -> {});
        cmds.setSuppressNativeSaveDialogForTests(true);

        // C01-T12: Cancelled Save-As does NOT run continuation
        AtomicInteger count = new AtomicInteger(0);
        var snap1 = ProjectCommandsImpl.DialogSessionSnapshot.capture(live, WORLD_A, cmds.commandSessionIdForTests());
        assertFalse(cmds.handleSaveProjectAsSelection(null, null, snap1, count::incrementAndGet));
        assertEquals(0, count.get());

        // C01-T13: World switch invalidates old chained op
        Path targetB = createArchive(tempDir.resolve("t13_B.director"), 60f, "CamB");
        var opWorldSwitch = armOpenConfirmChain(cmds, dialogs, live, targetB);
        ProjectWorldBinding.overrideForTesting(WORLD_B);
        assertFalse(cmds.handleSaveProjectAsSelection(tempDir.resolve("w_out.director").toString(), null, opWorldSwitch.session, opWorldSwitch));
        ProjectWorldBinding.overrideForTesting(WORLD_A);

        // C01-T14: Same-world project revision change invalidates old chained op
        var opRevChange = armOpenConfirmChain(cmds, dialogs, live, targetB);
        live.resetToEmpty(null);
        live.addTrack(new TimelineTrack("AfterReset", TrackType.CONTAINER));
        assertFalse(cmds.handleSaveProjectAsSelection(tempDir.resolve("rev_out.director").toString(), null, opRevChange.session, opRevChange));

        // C01-T15: Newer confirm dialog replaces older chained op; replacing DialogManager callback does not hijack original newProject reset
        var oldOpenOp = armOpenConfirmChain(cmds, dialogs, live, targetB);
        AtomicInteger originalNewRuns = new AtomicInteger(0);
        AtomicInteger hijackedNewRuns = new AtomicInteger(0);
        dialogs.setNewAnimationConfirmCallback(originalNewRuns::incrementAndGet);
        cmds.newProject();
        // Replace DialogManager callback AFTER newProject() dialog opened!
        dialogs.setNewAnimationConfirmCallback(hijackedNewRuns::incrementAndGet);
        // Old open op is now superseded by newProject() opId -> MUST be rejected!
        assertFalse(cmds.handleSaveProjectAsSelection(tempDir.resolve("old_superseded.director").toString(), null, oldOpenOp.session, oldOpenOp));
        // Confirming newProject Save-As captures originalNewRuns, NOT hijackedNewRuns!
        dialogs.confirmNewAnimationSaveAsForTests();
        var newProjOp = cmds.pendingChainedSaveForTests();
        assertNotNull(newProjOp);
        assertTrue(cmds.handleSaveProjectAsSelection(tempDir.resolve("saved_before_new.director").toString(), null, newProjOp.session, newProjOp));
        assertEquals(1, originalNewRuns.get(), "[C01-T15] Original captured reset callback must execute");
        assertEquals(0, hijackedNewRuns.get(), "[C01-T15] Replaced DialogManager callback must NOT hijack original operation");

        // C01-T16: Repeating the exact same chained op executes at most once!
        assertFalse(cmds.handleSaveProjectAsSelection(tempDir.resolve("saved_again.director").toString(), null, newProjOp.session, newProjOp),
                "[C01-T16] Same chained op must execute at most once");
        assertEquals(1, originalNewRuns.get());

        // C01-T17: Session becomes invalid AFTER archive saved, BEFORE continuation runs -> archive kept, continuation aborted!
        ProjectCommandsImpl.clearActiveProjectArchive();
        DirectorServices.get().containers().addContainer(new Container("TriggerHookC", ContainerType.GENERAL));
        assertTrue(ContainerPersistence.isPendingAutoSave());
        Path arc17 = tempDir.resolve("t17_kept.director");
        AtomicInteger t17Runs = new AtomicInteger(0);
        var snap17 = ProjectCommandsImpl.DialogSessionSnapshot.capture(live, WORLD_A, cmds.commandSessionIdForTests());
        ContainerPersistence.setBeforeWriteVerifiedTestHook(() -> ProjectWorldBinding.overrideForTesting(WORLD_B));
        try {
            assertFalse(cmds.handleSaveProjectAsSelection(arc17.toString(), null, snap17, t17Runs::incrementAndGet),
                    "[C01-T17] Post-save session invalidation must abort continuation and return false");
        } finally {
            ContainerPersistence.setBeforeWriteVerifiedTestHook(null);
            ProjectWorldBinding.overrideForTesting(WORLD_A);
        }
        assertTrue(Files.isRegularFile(arc17),
                "[C01-T17] Validly exported .director file must be preserved on disk even when post-save session invalidates");
        assertEquals(0, t17Runs.get(),
                "[C01-T17] Continuation must NOT execute after post-save session invalidation");
    }
}
