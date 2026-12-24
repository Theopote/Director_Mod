package com.director.actor.asset;

import com.director.actor.path.ActorPathDefinition;
import com.director.actor.path.ActorPathLibraryManager;
import com.director.actor.path.persistence.ActorPathPersistence;
import com.director.core.DirectorServices;
import com.director.core.container.BlockStore;
import com.director.core.container.Container;
import com.director.core.container.ContainerState;
import com.director.core.container.ContainerType;
import com.director.core.container.visibility.ContainerVisibilityService;
import net.minecraft.nbt.NbtCompound;
import com.director.persistence.DirectorProjectArchive;
import com.director.persistence.PersistenceSaveStatus;
import com.director.persistence.ProjectLoadTransaction;
import com.director.persistence.ProjectWorldBinding;
import com.director.persistence.ProjectWorldHandoffCoordinator;
import com.director.persistence.WorldRestoreJournal;
import com.director.timeline.model.TimelineModel;
import com.director.timeline.model.TimelineViewportState;
import com.director.timeline.persistence.TimelineModelPersistence;
import com.director.ui.commands.impl.ProjectCommandsImpl;
import com.director.ui.panels.TimelinePanel;
import com.director.ui.timeline.commands.StateChangeCommand;
import com.director.ui.timeline.commands.TimelineCommandBridge;
import com.director.ui.timeline.commands.TimelineCommandHistory;
import com.director.util.WorldIdentifier;
import com.google.gson.Gson;
import net.minecraft.registry.RegistryKey;
import net.minecraft.registry.RegistryKeys;
import net.minecraft.util.Identifier;
import net.minecraft.util.math.BlockPos;
import net.minecraft.world.World;
import org.joml.Vector3f;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Phase 2.8-C.2.1-R1 — new-project reset transaction closure (T01–T18).
 * Prefers production {@link TimelinePanel#resetWorkspace(boolean)} + fault injection.
 */
@Timeout(90)
class Phase28C21R1ResetTransactionTest {

    private static final Gson GSON = new Gson();
    private static final RegistryKey<World> OVERWORLD_KEY =
            RegistryKey.of(RegistryKeys.WORLD, Identifier.of("minecraft", "overworld"));
    private static final ProjectWorldBinding.Binding WORLD = ProjectWorldBinding.Binding.reliable(
            "world-uuid:28c21r100-0000-0000-0000-000000000001", "minecraft:overworld", "C21R1", "sess-r1");

    @TempDir
    Path tempDir;

    private Path worldDir;
    private Path directorDir;

    @BeforeAll
    static void init() {
        DirectorServices.initialize();
    }

    @BeforeEach
    void setUp() throws Exception {
        ProjectWorldHandoffCoordinator.resetForTests();
        ProjectWorldBinding.overrideForTesting(WORLD);
        worldDir = tempDir.resolve("world_" + UUID.randomUUID());
        directorDir = Files.createDirectories(worldDir.resolve("director"));
        WorldIdentifier.overrideWorldSavePathForTesting(worldDir);
        ActorPathLibraryManager.replaceAllInMemory(List.of());
        ActorPathPersistence.clearTransactionRecoveryBlocksForTests();
        ProjectLoadTransaction.forceResetCommitProofFailureForTests(null);
        ProjectLoadTransaction.forceClearResetCommitProofFailureForTests(null);
        TimelineModelPersistence.forceResetProjectFileFailureForTests(null);
        WorldRestoreJournal.setWriteHookForTesting(WorldRestoreJournal.WriteHook.NOOP);
        ProjectCommandsImpl.clearActiveProjectArchive();
        PersistenceSaveStatus.resetForTests();
        DirectorServices.get().containers().clear();
        TimelineCommandBridge.bind(null);
    }

    @AfterEach
    void tearDown() {
        ProjectLoadTransaction.forceResetCommitProofFailureForTests(null);
        ProjectLoadTransaction.forceClearResetCommitProofFailureForTests(null);
        TimelineModelPersistence.forceResetProjectFileFailureForTests(null);
        ProjectLoadTransaction.clearActiveResetBatchThreadLocal();
        ActorPathPersistence.clearTransactionRecoveryBlocksForTests();
        WorldRestoreJournal.setWriteHookForTesting(WorldRestoreJournal.WriteHook.NOOP);
        ActorPathLibraryManager.replaceAllInMemory(List.of());
        ProjectCommandsImpl.clearActiveProjectArchive();
        ProjectWorldHandoffCoordinator.resetForTests();
        ProjectWorldBinding.overrideForTesting(null);
        WorldIdentifier.overrideWorldSavePathForTesting(null);
        WorldIdentifier.clearCache();
        DirectorServices.get().containers().clear();
        TimelineCommandBridge.bind(null);
        PersistenceSaveStatus.resetForTests();
    }

    // ---- T01–T04: unsaved session preserved on path-commit failure ----

    @Test
    void t01_t02_t03_t04_resetPathWriteFailureKeepsUnsavedSession() throws Exception {
        seedDiskBaseline();
        TimelineCommandHistory history = new TimelineCommandHistory();
        TimelinePanel panel = new TimelinePanel(history);
        TimelineModel model = panel.getModel();
        model.setSuppressPersistenceWrites(false);

        model.setDuration(77f);
        panel.markDataChanged();
        long revision = model.getEditRevision();
        Path archive = tempDir.resolve("bound.director");
        assertTrue(DirectorProjectArchive.saveArchive(
                archive, model, model.getViewportState(),
                DirectorServices.get().containers(), WORLD,
                DirectorProjectArchive.ArchiveLimits.DEFAULT).success());
        ProjectCommandsImpl.bindActiveProjectArchiveForTests(archive);

        ActorPathDefinition live = new ActorPathDefinition("LiveEdit");
        live.setWaypoints(List.of(new Vector3f(9, 64, 9), new Vector3f(11, 64, 11)));
        ActorPathLibraryManager.getInstance().add(live);
        TimelineCommandBridge.execute(new StateChangeCommand(model, "bump",
                () -> model.setDuration(70f),
                () -> model.setDuration(77f)));
        assertTrue(history.canUndo());
        int undoSize = history.getUndoSize();
        assertTrue(panel.isDirty());
        assertEquals(archive, ProjectCommandsImpl.getActiveProjectArchivePath());

        ActorPathPersistence.setTransactionRecoveryBlocked(directorDir.resolve("actor_paths.json"), true);
        assertFalse(panel.resetWorkspace(false));

        assertEquals(77f, model.getDuration(), 1e-3f, "[T01] unsaved timeline duration kept");
        assertNotNull(ActorPathLibraryManager.getPath(live.getId()), "[T02] unsaved path kept");
        assertEquals(9f, ActorPathLibraryManager.getPath(live.getId()).getWaypoints().get(0).x, 1e-3f);
        assertTrue(panel.isDirty(), "[T03] Dirty preserved");
        assertEquals(archive, ProjectCommandsImpl.getActiveProjectArchivePath(), "[T03] archive binding kept");
        assertTrue(history.canUndo(), "[T04] Undo preserved");
        assertEquals(undoSize, history.getUndoSize());
        assertTrue(model.getEditRevision() >= revision);
        assertNull(ProjectLoadTransaction.activeResetBatchIdForTests(), "[T10] ThreadLocal cleared");
        assertFalse(model.getTrackCount() == 0 && model.getDuration() < 1f,
                "must not look like a successful empty new project");
    }

    // ---- T05: no-container COMMITTED proof failure ----

    @Test
    void t05_noContainerProofFailureRollsBackAndDoesNotSucceed() throws Exception {
        seedDiskBaseline();
        TimelinePanel panel = new TimelinePanel();
        panel.getModel().setSuppressPersistenceWrites(false);
        panel.getModel().setDuration(55f);
        panel.markDataChanged();
        ProjectLoadTransaction.forceResetCommitProofFailureForTests(true);

        assertFalse(panel.resetWorkspace(false), "[T05] must not report success without durable proof");
        assertEquals(55f, panel.getModel().getDuration(), 1e-3f, "memory session kept");
        assertTrue(panel.isDirty());
        assertNull(ProjectLoadTransaction.activeResetBatchIdForTests());
        // Disk must be restored from IN_PROGRESS bak (not left as empty new-project draft).
        String timeline = Files.readString(directorDir.resolve("timeline_model.json"));
        var diskDto = GSON.fromJson(timeline, com.google.gson.JsonObject.class);
        assertTrue(diskDto.get("duration").getAsDouble() > 1.0,
                "disk timeline restored from bak (not empty reset), got duration="
                        + diskDto.get("duration"));
        assertFalse(Files.exists(directorDir.resolve(ProjectLoadTransaction.TX_DIR_NAME)
                .resolve(ProjectLoadTransaction.TX_JOURNAL_NAME)), "IN_PROGRESS journal cleaned after recover");
    }

    // ---- T06: with container restore task, proof failure + successful WRJ promote ----

    @Test
    void t06_withContainerProofFailureStillSucceedsViaWrjPromote() throws Exception {
        seedDiskBaseline();
        addHiddenContainerForRestore();
        TimelinePanel panel = new TimelinePanel();
        panel.getModel().setSuppressPersistenceWrites(false);
        panel.getModel().setDuration(18f);
        ActorPathLibraryManager.getInstance().add(pathDef("ClearMe", 1, 64, 1, 2, 64, 2));
        ProjectLoadTransaction.forceResetCommitProofFailureForTests(true);

        // clearContainers=true so hidden container is included in WRJ descriptors
        assertTrue(panel.resetWorkspace(true),
                "[T06] WRJ COMMITTED_PENDING_RESTORE is alternate durable proof");
        assertEquals(0, panel.getModel().getTrackCount());
        assertTrue(ActorPathLibraryManager.getInstance().isEmpty());
    }

    // ---- T07: proof + WRJ promote both fail ----

    @Test
    void t07_proofAndWrjPromoteBothFailKeepsSession() throws Exception {
        seedDiskBaseline();
        addHiddenContainerForRestore();
        TimelinePanel panel = new TimelinePanel();
        panel.getModel().setSuppressPersistenceWrites(false);
        panel.getModel().setDuration(28f);
        panel.markDataChanged();
        ProjectLoadTransaction.forceResetCommitProofFailureForTests(true);
        AtomicInteger writes = new AtomicInteger();
        WorldRestoreJournal.setWriteHookForTesting(target -> {
            // First write = PREPARED; second = promote to COMMITTED_PENDING_RESTORE
            if (writes.incrementAndGet() >= 2) {
                throw new java.io.IOException("injected promote failure");
            }
        });

        assertFalse(panel.resetWorkspace(true), "[T07] both proofs failed → no success");
        assertEquals(28f, panel.getModel().getDuration(), 1e-3f);
        assertTrue(panel.isDirty());
    }

    // ---- T08 / T09: recovery failed does not reload / keeps evidence ----

    @Test
    void t08_t09_recoveryFailedKeepsEvidenceAndDoesNotReloadMixedWorkspace() throws Exception {
        seedDiskBaseline();
        TimelinePanel panel = new TimelinePanel();
        panel.getModel().setSuppressPersistenceWrites(false);
        panel.getModel().setDuration(42f);
        ActorPathDefinition live = pathDef("KeepMem", 3, 64, 3, 4, 64, 4);
        ActorPathLibraryManager.getInstance().add(live);

        String batch = UUID.randomUUID().toString();
        assertTrue(ProjectLoadTransaction.beginResetTransaction(directorDir, batch));
        assertTrue(TimelineModelPersistence.resetProjectFile(directorDir.resolve("timeline_model.json")));
        Path journalFile = directorDir.resolve(ProjectLoadTransaction.TX_DIR_NAME)
                .resolve(ProjectLoadTransaction.TX_JOURNAL_NAME);
        var journal = GSON.fromJson(Files.readString(journalFile), ProjectLoadTransaction.TransactionJournal.class);
        if (Boolean.TRUE.equals(journal.actorPathsExisted)) {
            journal.actorPathsBackupSha256 = "deadbeefdeadbeefdeadbeefdeadbeefdeadbeefdeadbeefdeadbeefdeadbeef";
            Files.writeString(journalFile, GSON.toJson(journal));
        }
        ActorPathPersistence.setTransactionRecoveryBlocked(directorDir.resolve("actor_paths.json"), true);
        assertFalse(ProjectLoadTransaction.commitEmptyActorPathsForReset(directorDir));
        ActorPathPersistence.setTransactionRecoveryBlocked(directorDir.resolve("actor_paths.json"), false);

        var outcome = ProjectLoadTransaction.rollbackIncompleteResetInProcess(directorDir);
        assertEquals(ProjectLoadTransaction.RecoveryOutcome.RECOVERY_FAILED, outcome);
        assertTrue(Files.exists(journalFile), "[T09] journal retained");
        assertTrue(ActorPathPersistence.isTransactionRecoveryBlocked(directorDir.resolve("actor_paths.json"))
                        || TimelineModelPersistence.isSaveGuardBlocked(directorDir.resolve("timeline_model.json")),
                "[T08]/[T11] domains locked");
        assertEquals(42f, panel.getModel().getDuration(), 1e-3f, "no loadFromFile of mixed workspace");
        assertNotNull(ActorPathLibraryManager.getPath(live.getId()));
        ProjectLoadTransaction.clearActiveResetBatchThreadLocal();
    }

    // ---- T10 ThreadLocal ----

    @Test
    void t10_activeResetBatchClearedAfterSuccessAndFailure() throws Exception {
        seedDiskBaseline();
        TimelinePanel panel = new TimelinePanel();
        panel.getModel().setSuppressPersistenceWrites(false);
        assertTrue(panel.resetWorkspace(false));
        assertNull(ProjectLoadTransaction.activeResetBatchIdForTests());

        seedDiskBaseline();
        panel.getModel().setDuration(12f);
        ActorPathPersistence.setTransactionRecoveryBlocked(directorDir.resolve("actor_paths.json"), true);
        assertFalse(panel.resetWorkspace(false));
        assertNull(ProjectLoadTransaction.activeResetBatchIdForTests());
    }

    // ---- T11 path lock on recovery failure entries ----

    @Test
    void t11_pathDomainLockedWithTimelineOnRecoveryFailure() throws Exception {
        Path txDir = Files.createDirectories(directorDir.resolve(ProjectLoadTransaction.TX_DIR_NAME));
        Path timeline = directorDir.resolve("timeline_model.json");
        Path paths = directorDir.resolve("actor_paths.json");
        byte[] oldT = "{\"schemaVersion\":2,\"duration\":1.0,\"tracks\":[]}".getBytes(StandardCharsets.UTF_8);
        byte[] oldP = pathsJson(List.of(pathDef("A", 0, 64, 0, 1, 64, 0))).getBytes(StandardCharsets.UTF_8);
        Files.write(timeline, oldT);
        Files.write(paths, oldP);
        Files.write(txDir.resolve(ProjectLoadTransaction.TX_TIMELINE_BAK), oldT);
        var journal = new ProjectLoadTransaction.TransactionJournal();
        journal.schemaVersion = ProjectLoadTransaction.JOURNAL_SCHEMA_VERSION_V2;
        journal.status = ProjectLoadTransaction.STATUS_IN_PROGRESS;
        journal.timelineExisted = true;
        journal.containersExisted = false;
        journal.replaceContainers = false;
        journal.replaceActorPaths = true;
        journal.actorPathsExisted = true;
        journal.timelineBackupLength = (long) oldT.length;
        journal.timelineBackupSha256 = sha256(oldT);
        journal.actorPathsBackupLength = (long) oldP.length;
        journal.actorPathsBackupSha256 = sha256(oldP);
        Files.writeString(txDir.resolve(ProjectLoadTransaction.TX_JOURNAL_NAME), GSON.toJson(journal));

        assertEquals(ProjectLoadTransaction.RecoveryOutcome.RECOVERY_FAILED,
                ProjectLoadTransaction.recoverIncompleteTransaction(directorDir));
        assertTrue(TimelineModelPersistence.isSaveGuardBlocked(timeline));
        assertTrue(ActorPathPersistence.isTransactionRecoveryBlocked(paths));
    }

    // ---- T12 illegal v2 combos ----

    @Test
    void t12_illegalV2FieldCombinationsRejected() throws Exception {
        Path txDir = Files.createDirectories(directorDir.resolve(ProjectLoadTransaction.TX_DIR_NAME));
        var journal = new ProjectLoadTransaction.TransactionJournal();
        journal.schemaVersion = ProjectLoadTransaction.JOURNAL_SCHEMA_VERSION_V2;
        journal.status = ProjectLoadTransaction.STATUS_IN_PROGRESS;
        journal.timelineExisted = false;
        journal.containersExisted = false;
        journal.replaceContainers = false;
        journal.replaceActorPaths = false;
        journal.actorPathsExisted = true; // illegal
        Files.writeString(txDir.resolve(ProjectLoadTransaction.TX_JOURNAL_NAME), GSON.toJson(journal));
        assertEquals(ProjectLoadTransaction.RecoveryOutcome.RECOVERY_FAILED,
                ProjectLoadTransaction.recoverIncompleteTransaction(directorDir));
    }

    // ---- T13 / T14 deferred save discard ----

    @Test
    void t13_t14_deferredPathSaveDiscardedOnProjectReplaceAndReset() throws Exception {
        Path paths = directorDir.resolve("actor_paths.json");
        Files.writeString(paths, pathsJson(List.of()));
        ActorPathLibraryManager.reloadForCurrentWorld();
        Path bound = paths.toAbsolutePath().normalize();

        ActorPathLibraryManager.saveQueueForTests().submit(bound,
                pathsJson(List.of(pathDef("StaleA", 9, 9, 9, 8, 8, 8))));
        assertTrue(ActorPathLibraryManager.saveQueueForTests().hasPending(bound));

        ActorPathLibraryManager.replaceAllInMemory(List.of(pathDef("ProjectB", 5, 64, 5, 6, 64, 6)));
        assertFalse(ActorPathLibraryManager.saveQueueForTests().hasPending(bound),
                "[T13] replace discards stale deferred A snapshot");

        ActorPathLibraryManager.saveQueueForTests().submit(bound,
                pathsJson(List.of(pathDef("StaleAgain", 1, 1, 1, 2, 2, 2))));
        assertTrue(ProjectLoadTransaction.beginResetTransaction(directorDir, UUID.randomUUID().toString()));
        assertTrue(ProjectLoadTransaction.commitEmptyActorPathsForReset(directorDir));
        assertFalse(ActorPathLibraryManager.saveQueueForTests().hasPending(bound),
                "[T14] reset empty write discards deferred tasks");
        ProjectLoadTransaction.clearActiveResetBatchThreadLocal();
    }

    // ---- T15 Save As isolation (regression) ----

    @Test
    void t15_saveAsSameUuidIsolation() throws Exception {
        UUID id = UUID.randomUUID();
        var model = new TimelineModel(new TimelineViewportState());
        model.setSuppressPersistenceWrites(true);
        ActorPathLibraryManager.replaceAllInMemory(List.of());
        ActorPathDefinition p = new ActorPathDefinition(id, "Shared");
        p.setWaypoints(List.of(new Vector3f(0, 64, 0), new Vector3f(3, 64, 0)));
        ActorPathLibraryManager.getInstance().add(p);
        Path a = tempDir.resolve("a.director");
        Path b = tempDir.resolve("b.director");
        assertTrue(DirectorProjectArchive.saveArchive(a, model, model.getViewportState(),
                DirectorServices.get().containers(), WORLD, DirectorProjectArchive.ArchiveLimits.DEFAULT).success());
        assertTrue(DirectorProjectArchive.saveArchive(b, model, model.getViewportState(),
                DirectorServices.get().containers(), WORLD, DirectorProjectArchive.ArchiveLimits.DEFAULT).success());
        ActorPathLibraryManager.getPath(id).setWaypoints(List.of(new Vector3f(50, 64, 50), new Vector3f(51, 64, 51)));
        assertTrue(DirectorProjectArchive.saveArchive(b, model, model.getViewportState(),
                DirectorServices.get().containers(), WORLD, DirectorProjectArchive.ArchiveLimits.DEFAULT).success());
        assertTrue(DirectorProjectArchive.loadArchive(a, model, model.getViewportState(),
                DirectorServices.get().containers(), WORLD, directorDir, null,
                DirectorProjectArchive.ArchiveLimits.DEFAULT,
                ProjectLoadTransaction.CommitHooks.NOOP).success());
        assertEquals(0f, ActorPathLibraryManager.getPath(id).getWaypoints().get(0).x, 1e-3f);
    }

    // ---- T16 C.2.0 five contracts ----

    @Test
    void t16_c20FiveContractsStillHold() throws Exception {
        ActorPathLibraryManager.replaceAllInMemory(List.of());
        Path empty = tempDir.resolve("empty.director");
        assertTrue(DirectorProjectArchive.saveArchive(empty, new TimelineModel(new TimelineViewportState()),
                new TimelineViewportState(), DirectorServices.get().containers(), WORLD,
                DirectorProjectArchive.ArchiveLimits.DEFAULT).success());
        try (var zip = new java.util.zip.ZipFile(empty.toFile())) {
            assertNotNull(zip.getEntry(DirectorProjectArchive.ENTRY_ACTOR_PATHS),
                    "empty archive always embeds actor_paths.json");
        }
        assertEquals("actor_paths.json.tx-bak", ProjectLoadTransaction.TX_ACTOR_PATHS_BAK);
        assertEquals(boolean.class,
                ActorPathLibraryManager.class.getMethod("clearForProjectReset").getReturnType());
        // Journal v2 fields present
        var j = new ProjectLoadTransaction.TransactionJournal();
        j.replaceActorPaths = true;
        j.actorPathsExisted = false;
        assertNotNull(j.replaceActorPaths);
        assertNotNull(j.actorPathsExisted);
    }

    // ---- T17 v1 safe restore when no path file ----

    @Test
    void t17_v1InProgressWithoutPathFileRestoresTimelineOnly() throws Exception {
        Path txDir = Files.createDirectories(directorDir.resolve(ProjectLoadTransaction.TX_DIR_NAME));
        Path timeline = directorDir.resolve("timeline_model.json");
        byte[] oldT = "{\"schemaVersion\":2,\"duration\":10.0,\"tracks\":[]}".getBytes(StandardCharsets.UTF_8);
        Files.write(timeline, "{\"schemaVersion\":2,\"duration\":99.0,\"tracks\":[]}".getBytes(StandardCharsets.UTF_8));
        Files.write(txDir.resolve(ProjectLoadTransaction.TX_TIMELINE_BAK), oldT);
        var journal = new ProjectLoadTransaction.TransactionJournal();
        journal.schemaVersion = ProjectLoadTransaction.JOURNAL_SCHEMA_VERSION_V1;
        journal.status = ProjectLoadTransaction.STATUS_IN_PROGRESS;
        journal.timelineExisted = true;
        journal.containersExisted = false;
        journal.replaceContainers = false;
        journal.timelineBackupLength = (long) oldT.length;
        journal.timelineBackupSha256 = sha256(oldT);
        Files.writeString(txDir.resolve(ProjectLoadTransaction.TX_JOURNAL_NAME), GSON.toJson(journal));
        assertEquals(ProjectLoadTransaction.RecoveryOutcome.RECOVERED,
                ProjectLoadTransaction.recoverIncompleteTransaction(directorDir));
        assertArrayEquals(oldT, Files.readAllBytes(timeline));
    }

    // ---- T18 normal reset success ----

    @Test
    void t18_normalResetClearsMemoryAfterCommit() throws Exception {
        seedDiskBaseline();
        TimelinePanel panel = new TimelinePanel();
        panel.getModel().setSuppressPersistenceWrites(false);
        panel.getModel().setDuration(33f);
        ActorPathLibraryManager.getInstance().add(pathDef("WillClear", 1, 64, 1, 2, 64, 2));
        assertTrue(panel.resetWorkspace(false));
        assertEquals(0, panel.getModel().getTrackCount());
        assertTrue(ActorPathLibraryManager.getInstance().isEmpty());
        assertTrue(ActorPathPersistence.parseSnapshotStrict(
                Files.readString(directorDir.resolve("actor_paths.json"))).isEmpty());
        assertNull(ProjectLoadTransaction.activeResetBatchIdForTests());
    }

    // ---- helpers ----

    private void seedDiskBaseline() throws Exception {
        Files.writeString(directorDir.resolve("timeline_model.json"),
                "{\"schemaVersion\":2,\"duration\":10.0,\"tracks\":[]}");
        Files.writeString(directorDir.resolve("actor_paths.json"),
                pathsJson(List.of(pathDef("DiskPath", 0, 64, 0, 1, 64, 0))));
        ActorPathLibraryManager.reloadForCurrentWorld();
    }

    private void addHiddenContainerForRestore() {
        BlockPos p0 = new BlockPos(1, 64, 1);
        Container box = new Container(UUID.randomUUID(), "RestoreBox", ContainerType.GENERAL);
        box.setLevelKey(OVERWORLD_KEY);
        box.addBlocks(List.of(p0));
        NbtCompound nbt = new NbtCompound();
        nbt.putString(ContainerVisibilityService.WorldBlockAccess.TEST_STATE_NBT_KEY, "minecraft:stone");
        box.getBlockStore().add(p0, new BlockStore.Entry(null, nbt));
        box.setState(ContainerState.HIDDEN, false);
        DirectorServices.get().containers().addContainer(box);
    }

    private static ActorPathDefinition pathDef(String name, float x0, float y0, float z0,
                                               float x1, float y1, float z1) {
        ActorPathDefinition path = new ActorPathDefinition(name);
        path.setWaypoints(List.of(new Vector3f(x0, y0, z0), new Vector3f(x1, y1, z1)));
        return path;
    }

    private static String pathsJson(List<ActorPathDefinition> paths) {
        var lib = new com.director.actor.path.ActorPathLibrary();
        for (ActorPathDefinition p : paths) lib.add(p);
        return ActorPathPersistence.snapshot(lib);
    }

    private static String sha256(byte[] bytes) throws Exception {
        return java.util.HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
    }
}
