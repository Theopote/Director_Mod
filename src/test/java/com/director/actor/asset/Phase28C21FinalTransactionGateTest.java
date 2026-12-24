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
import com.director.ui.timeline.commands.TimelineCommandBridge;
import com.director.util.WorldIdentifier;
import net.minecraft.nbt.NbtCompound;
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

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Phase 2.8-C.2.1-Final — transaction final gate (T01–T06).
 */
@Timeout(90)
class Phase28C21FinalTransactionGateTest {

    private static final RegistryKey<World> OVERWORLD_KEY =
            RegistryKey.of(RegistryKeys.WORLD, Identifier.of("minecraft", "overworld"));
    private static final ProjectWorldBinding.Binding WORLD = ProjectWorldBinding.Binding.reliable(
            "world-uuid:28c21fin0-0000-0000-0000-000000000001", "minecraft:overworld", "C21FIN", "sess-fin");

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
        com.director.actor.ActorRegistryManager.replaceAllInMemory(new com.director.actor.ActorRegistry());
        com.director.actor.persistence.ActorRegistryPersistence.clearTransactionRecoveryBlocksForTests();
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
        com.director.actor.persistence.ActorRegistryPersistence.clearTransactionRecoveryBlocksForTests();
        WorldRestoreJournal.setWriteHookForTesting(WorldRestoreJournal.WriteHook.NOOP);
        ActorPathLibraryManager.replaceAllInMemory(List.of());
        com.director.actor.ActorRegistryManager.replaceAllInMemory(new com.director.actor.ActorRegistry());
        ProjectCommandsImpl.clearActiveProjectArchive();
        ProjectWorldHandoffCoordinator.resetForTests();
        ProjectWorldBinding.overrideForTesting(null);
        WorldIdentifier.overrideWorldSavePathForTesting(null);
        WorldIdentifier.clearCache();
        DirectorServices.get().containers().clear();
        TimelineCommandBridge.bind(null);
        PersistenceSaveStatus.resetForTests();
    }

    /** T01 BEHAVIOR: COMMITTED proof OK + cleanup throws → still succeed, no pre-commit rollback. */
    @Test
    void t01_proofOkCleanupFailureDoesNotPreCommitRollback() throws Exception {
        seedDiskBaseline();
        TimelinePanel panel = new TimelinePanel();
        panel.getModel().setSuppressPersistenceWrites(false);
        panel.getModel().setDuration(44f);
        ProjectLoadTransaction.forceClearResetCommitProofFailureForTests(true);

        assertTrue(panel.resetWorkspace(false),
                "[T01] durable proof established — cleanup fault must not abort as pre-commit failure");
        assertEquals(0, panel.getModel().getTrackCount(), "runtime commit completed");
        assertTrue(ActorPathLibraryManager.getInstance().isEmpty());
        // Disk must remain the empty new-project timeline (default duration 20), not restored seed duration 10.
        String timeline = Files.readString(directorDir.resolve("timeline_model.json"));
        var dto = com.google.gson.JsonParser.parseString(timeline).getAsJsonObject();
        assertEquals(20.0, dto.get("duration").getAsDouble(), 1e-3,
                "must not pre-commit-rollback disk to seed after durable proof");
        assertTrue(dto.getAsJsonArray("tracks").isEmpty());
    }

    /** T02 BEHAVIOR: WRJ promote OK + cleanup throws → commit fact retained, reset succeeds. */
    @Test
    void t02_wrjPromoteOkCleanupFailureKeepsCommit() throws Exception {
        seedDiskBaseline();
        addHiddenContainerForRestore();
        TimelinePanel panel = new TimelinePanel();
        panel.getModel().setSuppressPersistenceWrites(false);
        panel.getModel().setDuration(21f);
        ProjectLoadTransaction.forceResetCommitProofFailureForTests(true); // rely on WRJ promote
        ProjectLoadTransaction.forceClearResetCommitProofFailureForTests(true);

        assertTrue(panel.resetWorkspace(true),
                "[T02] WRJ promote is durable proof; cleanup fault must not revoke it");
        assertEquals(0, panel.getModel().getTrackCount());
        assertTrue(ActorPathLibraryManager.getInstance().isEmpty());
        // Handoff may consume WRJ after success; the gate under test is: cleanup throw ≠ pre-commit abort.
        assertNull(ProjectLoadTransaction.activeResetBatchIdForTests());
    }

    /** T03 BEHAVIOR: timeline reset write fails → disk + memory session preserved via bak rollback. */
    @Test
    void t03_timelineResetWriteFailureKeepsDiskAndMemory() throws Exception {
        seedDiskBaseline();
        TimelinePanel panel = new TimelinePanel();
        panel.getModel().setSuppressPersistenceWrites(false);
        panel.getModel().setDuration(66f);
        panel.markDataChanged();
        TimelineModelPersistence.forceResetProjectFileFailureForTests(true);
        // Capture disk immediately before reset (autosave may have rewritten seed).
        byte[] beforeReset = Files.readAllBytes(directorDir.resolve("timeline_model.json"));

        assertFalse(panel.resetWorkspace(false));
        assertEquals(66f, panel.getModel().getDuration(), 1e-3f, "memory session kept");
        assertTrue(panel.isDirty());
        assertArrayEquals(beforeReset, Files.readAllBytes(directorDir.resolve("timeline_model.json")),
                "main timeline unchanged (force fail) or restored from bak");
    }

    /** T04 BEHAVIOR: RECOVERY_FAILED locks all protected domains against ordinary autosave writes. */
    @Test
    void t04_recoveryFailedBlocksAutosaveOnThreeDomains() throws Exception {
        Path txDir = Files.createDirectories(directorDir.resolve(ProjectLoadTransaction.TX_DIR_NAME));
        Path timeline = directorDir.resolve("timeline_model.json");
        Path paths = directorDir.resolve("actor_paths.json");
        Path registry = directorDir.resolve("actor_registry.json");
        Path containers = directorDir.resolve("containers.dat");
        byte[] oldT = "{\"schemaVersion\":2,\"duration\":1.0,\"tracks\":[]}".getBytes(java.nio.charset.StandardCharsets.UTF_8);
        byte[] oldP = pathsJson(List.of(pathDef("A", 0, 64, 0, 1, 64, 0))).getBytes(java.nio.charset.StandardCharsets.UTF_8);
        byte[] oldR = com.director.actor.persistence.ActorRegistryPersistence.emptySnapshot()
                .getBytes(java.nio.charset.StandardCharsets.UTF_8);
        Files.write(timeline, oldT);
        Files.write(paths, oldP);
        Files.write(registry, oldR);
        Files.write(containers, new byte[]{1, 2, 3});
        Files.write(txDir.resolve(ProjectLoadTransaction.TX_TIMELINE_BAK), oldT);
        // Claim path bak exists but omit file → RECOVERY_FAILED + locks
        var journal = new ProjectLoadTransaction.TransactionJournal();
        journal.schemaVersion = ProjectLoadTransaction.JOURNAL_SCHEMA_VERSION; // v3 with explicit registry fields
        journal.status = ProjectLoadTransaction.STATUS_IN_PROGRESS;
        journal.timelineExisted = true;
        journal.containersExisted = true;
        journal.replaceContainers = true;
        journal.replaceActorPaths = true;
        journal.actorPathsExisted = true;
        journal.replaceActorRegistry = true;
        journal.actorRegistryExisted = true;
        journal.timelineBackupLength = (long) oldT.length;
        journal.timelineBackupSha256 = sha256(oldT);
        journal.containersBackupLength = 3L;
        journal.containersBackupSha256 = sha256(new byte[]{1, 2, 3});
        journal.actorPathsBackupLength = (long) oldP.length;
        journal.actorPathsBackupSha256 = sha256(oldP);
        journal.actorRegistryBackupLength = (long) oldR.length;
        journal.actorRegistryBackupSha256 = sha256(oldR);
        Files.writeString(txDir.resolve(ProjectLoadTransaction.TX_JOURNAL_NAME),
                new com.google.gson.Gson().toJson(journal));

        assertEquals(ProjectLoadTransaction.RecoveryOutcome.RECOVERY_FAILED,
                ProjectLoadTransaction.recoverIncompleteTransaction(directorDir));
        assertTrue(TimelineModelPersistence.isSaveGuardBlocked(timeline));
        assertTrue(ActorPathPersistence.isTransactionRecoveryBlocked(paths));
        assertTrue(com.director.core.container.persistence.ContainerPersistence
                .isTransactionRecoveryBlocked(containers));
        assertTrue(com.director.actor.persistence.ActorRegistryPersistence
                .isTransactionRecoveryBlocked(registry));

        assertFalse(ActorPathPersistence.writeSnapshot(paths, pathsJson(List.of(pathDef("Overwrite", 9, 9, 9, 8, 8, 8)))),
                "ordinary path save must refuse");
        assertArrayEquals(oldP, Files.readAllBytes(paths));
        try {
            TimelineModelPersistence.saveToFile(
                    new TimelineModel(new TimelineViewportState()), new TimelineViewportState(), timeline);
            fail("ordinary timeline save must refuse while locked");
        } catch (IllegalStateException expected) {
            assertTrue(expected.getMessage() != null && !expected.getMessage().isBlank());
        }
        assertArrayEquals(oldT, Files.readAllBytes(timeline));
        // Ordinary autosave path refuses while recovery-locked (saveToFile is txn-only and bypasses guard).
        com.director.core.container.persistence.ContainerPersistence.requestAutoSave();
        assertFalse(com.director.core.container.persistence.ContainerPersistence
                        .flushPendingAutoSaveForWorld(DirectorServices.get().containers(), containers),
                "ordinary container autosave must refuse while locked");
        assertArrayEquals(new byte[]{1, 2, 3}, Files.readAllBytes(containers));
        assertFalse(com.director.actor.persistence.ActorRegistryPersistence.writeSnapshot(
                        registry, com.director.actor.persistence.ActorRegistryPersistence.emptySnapshot()),
                "ordinary actor-registry save must refuse while locked");
        assertArrayEquals(oldR, Files.readAllBytes(registry));
    }

    /** T05 BEHAVIOR: pre-commit fail → real recover entry unlocks; unsaved path can save again. */
    @Test
    void t05_preCommitFailThenPathEditStillSavable() throws Exception {
        seedDiskBaseline();
        TimelinePanel panel = new TimelinePanel();
        panel.getModel().setSuppressPersistenceWrites(false);
        ActorPathDefinition live = pathDef("KeepEdit", 7, 64, 7, 8, 64, 8);
        ActorPathLibraryManager.getInstance().add(live);
        ProjectLoadTransaction.forceResetCommitProofFailureForTests(true);

        assertFalse(panel.resetWorkspace(false));
        assertNotNull(ActorPathLibraryManager.getPath(live.getId()));
        // handleResetDiskRollback → recoverIncompleteTransaction (RECOVERED) unlocks domains.
        assertFalse(ActorPathPersistence.isTransactionRecoveryBlocked(directorDir.resolve("actor_paths.json")));
        assertTrue(ActorPathLibraryManager.saveImmediately());
        assertTrue(Files.readString(directorDir.resolve("actor_paths.json")).contains("KeepEdit"));
    }

    /** T06 BEHAVIOR: normal reset + Save As same-UUID isolation (regression). */
    @Test
    void t06_normalResetAndSaveAsNoRegression() throws Exception {
        seedDiskBaseline();
        TimelinePanel panel = new TimelinePanel();
        panel.getModel().setSuppressPersistenceWrites(false);
        ActorPathLibraryManager.getInstance().add(pathDef("WillClear", 1, 64, 1, 2, 64, 2));
        assertTrue(panel.resetWorkspace(false));
        assertTrue(ActorPathLibraryManager.getInstance().isEmpty());

        UUID id = UUID.randomUUID();
        var model = new TimelineModel(new TimelineViewportState());
        model.setSuppressPersistenceWrites(true);
        ActorPathDefinition p = new ActorPathDefinition(id, "Shared");
        p.setWaypoints(List.of(new Vector3f(0, 64, 0), new Vector3f(3, 64, 0)));
        ActorPathLibraryManager.replaceAllInMemory(List.of(p));
        Path a = tempDir.resolve("a.director");
        Path b = tempDir.resolve("b.director");
        assertTrue(DirectorProjectArchive.saveArchive(a, model, model.getViewportState(),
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

    private void seedDiskBaseline() throws Exception {
        Files.writeString(directorDir.resolve("timeline_model.json"),
                "{\"schemaVersion\":2,\"duration\":10.0,\"tracks\":[]}");
        Files.writeString(directorDir.resolve("actor_paths.json"),
                pathsJson(List.of(pathDef("DiskPath", 0, 64, 0, 1, 64, 0))));
        Files.writeString(directorDir.resolve("actor_registry.json"),
                com.director.actor.persistence.ActorRegistryPersistence.emptySnapshot());
        ActorPathLibraryManager.reloadForCurrentWorld();
        com.director.actor.ActorRegistryManager.createNewRegistry();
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
        return java.util.HexFormat.of().formatHex(
                java.security.MessageDigest.getInstance("SHA-256").digest(bytes));
    }
}
