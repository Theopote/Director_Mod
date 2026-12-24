package com.director.actor.asset;

import com.director.actor.Actor;
import com.director.actor.ActorGroup;
import com.director.actor.ActorRef;
import com.director.actor.ActorRegistry;
import com.director.actor.ActorRegistryManager;
import com.director.actor.ActorType;
import com.director.actor.animation.AnimationLibrary;
import com.director.actor.model.CustomModelLibrary;
import com.director.actor.path.ActorPathDefinition;
import com.director.actor.path.ActorPathLibraryManager;
import com.director.actor.path.persistence.ActorPathPersistence;
import com.director.actor.persistence.ActorRegistryPersistence;
import com.director.actor.rig.skeleton.CustomRigLibrary;
import com.director.core.DirectorServices;
import com.director.core.container.ContainerManager;
import com.director.persistence.DirectorProjectArchive;
import com.director.persistence.ProjectLoadTransaction;
import com.director.persistence.ProjectWorldBinding;
import com.director.persistence.ProjectWorldHandoffCoordinator;
import com.director.timeline.model.TimelineModel;
import com.director.timeline.model.TimelineTrack;
import com.director.timeline.model.TimelineViewportState;
import com.director.timeline.model.TrackType;
import com.director.timeline.model.entity.ActorTrack;
import com.director.timeline.model.entity.EntityTimelineClip;
import com.director.timeline.persistence.TimelineModelPersistence;
import com.director.ui.actor.ActorProjectEditing;
import com.director.ui.commands.impl.ProjectCommandsImpl;
import com.director.ui.panels.TimelinePanel;
import com.director.ui.timeline.commands.TimelineCommandBridge;
import com.director.ui.timeline.commands.TimelineCommandHistory;
import com.director.util.WorldIdentifier;
import com.google.gson.Gson;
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
import java.util.Enumeration;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;
import java.util.zip.ZipOutputStream;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Phase 2.8-C.2.2 — actor instance project ownership (T01–T25 subset + regressions).
 * Evidence grades: BEHAVIOR / CONTRACT / PARTIAL / MANUAL_REQUIRED.
 */
@Timeout(120)
class Phase28C22ActorInstanceOwnershipTest {

    private static final Gson GSON = new Gson();
    private static final ProjectWorldBinding.Binding WORLD = ProjectWorldBinding.Binding.reliable(
            "world-uuid:28c22000-0000-0000-0000-000000000001", "minecraft:overworld", "C22", "sess-c22");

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
        ActorRegistryManager.replaceAllInMemory(new ActorRegistry());
        ActorRegistryPersistence.clearTransactionRecoveryBlocksForTests();
        ProjectLoadTransaction.forceResetCommitProofFailureForTests(null);
        ProjectLoadTransaction.forceClearResetCommitProofFailureForTests(null);
        TimelineModelPersistence.forceResetProjectFileFailureForTests(null);
        ProjectCommandsImpl.clearActiveProjectArchive();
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
        ActorRegistryPersistence.clearTransactionRecoveryBlocksForTests();
        ActorPathLibraryManager.replaceAllInMemory(List.of());
        ActorRegistryManager.replaceAllInMemory(new ActorRegistry());
        ProjectCommandsImpl.clearActiveProjectArchive();
        ProjectWorldHandoffCoordinator.resetForTests();
        ProjectWorldBinding.overrideForTesting(null);
        WorldIdentifier.overrideWorldSavePathForTesting(null);
        WorldIdentifier.clearCache();
        DirectorServices.get().containers().clear();
        TimelineCommandBridge.bind(null);
    }

    // ---- T01 / T02 round-trip ----

    @Test
    void t01_t02_actorAndGroupSnapshotRoundTrip() throws Exception {
        UUID actorId = UUID.fromString("aaaaaaaa-aaaa-aaaa-aaaa-aaaaaaaaaaaa");
        UUID groupId = UUID.fromString("bbbbbbbb-bbbb-bbbb-bbbb-bbbbbbbbbbbb");
        Actor actor = new Actor(actorId, "Architect", ActorType.PLAYER);
        actor.setSkinFileName("architect.png");
        ActorGroup group = new ActorGroup(groupId, "Crew");
        group.addActor(actorId);
        ActorRegistryManager.getInstance().registerActor(actor);
        ActorRegistryManager.getInstance().registerGroup(group);

        Path archive = tempDir.resolve("t01.director");
        assertTrue(DirectorProjectArchive.saveArchive(
                archive, newModel(), new TimelineViewportState(), new ContainerManager(),
                WORLD, DirectorProjectArchive.ArchiveLimits.DEFAULT).success());
        assertTrue(zipNames(archive).contains(DirectorProjectArchive.ENTRY_ACTOR_REGISTRY));

        ActorRegistryManager.replaceAllInMemory(new ActorRegistry());
        assertEquals(0, ActorRegistryManager.getInstance().size());

        assertTrue(DirectorProjectArchive.loadArchive(
                archive, newModel(), new TimelineViewportState(), new ContainerManager(),
                WORLD, directorDir, null, DirectorProjectArchive.ArchiveLimits.DEFAULT,
                ProjectLoadTransaction.CommitHooks.NOOP).success());

        Actor restored = ActorRegistryManager.getInstance().getActor(actorId).orElseThrow();
        assertEquals("Architect", restored.getName());
        assertEquals(ActorType.PLAYER, restored.getType());
        assertEquals("architect.png", restored.getSkinFileName());
        ActorGroup restoredGroup = ActorRegistryManager.getInstance().getGroup(groupId).orElseThrow();
        assertEquals("Crew", restoredGroup.getName());
        assertTrue(restoredGroup.containsActor(actorId));
    }

    // ---- T03 empty snapshot overwrites ----

    @Test
    void t03_emptySnapshotClearsPreviousActors() throws Exception {
        ActorRegistryManager.getInstance().registerActor(new Actor(UUID.randomUUID(), "Old", ActorType.VILLAGER));
        Path emptyArchive = tempDir.resolve("empty_actors.director");
        ActorRegistryManager.replaceAllInMemory(new ActorRegistry());
        assertTrue(DirectorProjectArchive.saveArchive(
                emptyArchive, newModel(), new TimelineViewportState(), new ContainerManager(),
                WORLD, DirectorProjectArchive.ArchiveLimits.DEFAULT).success());

        ActorRegistryManager.getInstance().registerActor(new Actor(UUID.randomUUID(), "Pollute", ActorType.COW));
        assertTrue(DirectorProjectArchive.loadArchive(
                emptyArchive, newModel(), new TimelineViewportState(), new ContainerManager(),
                WORLD, directorDir, null, DirectorProjectArchive.ArchiveLimits.DEFAULT,
                ProjectLoadTransaction.CommitHooks.NOOP).success());
        assertEquals(0, ActorRegistryManager.getInstance().size());
        assertEquals(0, ActorRegistryManager.getInstance().groupSize());
    }

    // ---- T04 ABSENT vs empty PRESENT ----

    @Test
    void t04_absentLegacyDiffersFromEmptyPresentSnapshot() throws Exception {
        UUID needed = UUID.fromString("cccccccc-cccc-cccc-cccc-cccccccccccc");
        UUID unrelated = UUID.fromString("dddddddd-dddd-dddd-dddd-dddddddddddd");
        ActorRegistryManager.getInstance().registerActor(new Actor(needed, "Referenced", ActorType.PLAYER));
        ActorRegistryManager.getInstance().registerActor(new Actor(unrelated, "Unrelated", ActorType.ZOMBIE));

        TimelineModel staging = newModel();
        TimelineTrack track = new TimelineTrack("Actor", TrackType.ACTOR);
        ActorTrack payload = new ActorTrack();
        payload.setActorRef(new ActorRef(needed));
        track.setActorTrackPayload(payload);
        staging.addTrack(track);
        Path legacy = writeArchiveWithoutRegistry(tempDir.resolve("legacy_absent.director"), staging);

        ActorRegistryManager.replaceAllInMemory(new ActorRegistry());
        ActorRegistryManager.getInstance().registerActor(new Actor(needed, "Referenced", ActorType.PLAYER));
        ActorRegistryManager.getInstance().registerActor(new Actor(unrelated, "Unrelated", ActorType.ZOMBIE));

        assertTrue(DirectorProjectArchive.loadArchive(
                legacy, newModel(), new TimelineViewportState(), new ContainerManager(),
                WORLD, directorDir, null, DirectorProjectArchive.ArchiveLimits.DEFAULT,
                ProjectLoadTransaction.CommitHooks.NOOP).success());
        assertTrue(ActorRegistryManager.getInstance().contains(needed));
        assertFalse(ActorRegistryManager.getInstance().contains(unrelated),
                "ABSENT must not copy entire world registry");

        // Empty PRESENT must clear everything.
        ActorRegistryManager.replaceAllInMemory(new ActorRegistry());
        Path emptyPresent = tempDir.resolve("empty_present.director");
        assertTrue(DirectorProjectArchive.saveArchive(
                emptyPresent, newModel(), new TimelineViewportState(), new ContainerManager(),
                WORLD, DirectorProjectArchive.ArchiveLimits.DEFAULT).success());
        ActorRegistryManager.getInstance().registerActor(new Actor(needed, "Keep?", ActorType.PLAYER));
        assertTrue(DirectorProjectArchive.loadArchive(
                emptyPresent, newModel(), new TimelineViewportState(), new ContainerManager(),
                WORLD, directorDir, null, DirectorProjectArchive.ArchiveLimits.DEFAULT,
                ProjectLoadTransaction.CommitHooks.NOOP).success());
        assertEquals(0, ActorRegistryManager.getInstance().size());
    }

    // ---- T05 / T06 Save As isolation ----

    @Test
    void t05_t06_sameUuidDifferentAppearanceIsolatedAcrossArchives() throws Exception {
        UUID id = UUID.fromString("eeeeeeee-eeee-eeee-eeee-eeeeeeeeeeee");
        Actor a = new Actor(id, "A-Name", ActorType.PLAYER);
        a.setSkinFileName("skin-a.png");
        ActorRegistryManager.replaceAllInMemory(new ActorRegistry());
        ActorRegistryManager.getInstance().registerActor(a);
        Path archiveA = tempDir.resolve("proj_a.director");
        assertTrue(DirectorProjectArchive.saveArchive(
                archiveA, newModel(), new TimelineViewportState(), new ContainerManager(),
                WORLD, DirectorProjectArchive.ArchiveLimits.DEFAULT).success());

        ActorRegistryManager.getInstance().getActor(id).orElseThrow().setName("B-Name");
        ActorRegistryManager.getInstance().getActor(id).orElseThrow().setSkinFileName("skin-b.png");
        Path archiveB = tempDir.resolve("proj_b.director");
        assertTrue(DirectorProjectArchive.saveArchive(
                archiveB, newModel(), new TimelineViewportState(), new ContainerManager(),
                WORLD, DirectorProjectArchive.ArchiveLimits.DEFAULT).success());

        assertTrue(DirectorProjectArchive.loadArchive(
                archiveA, newModel(), new TimelineViewportState(), new ContainerManager(),
                WORLD, directorDir, null, DirectorProjectArchive.ArchiveLimits.DEFAULT,
                ProjectLoadTransaction.CommitHooks.NOOP).success());
        Actor fromA = ActorRegistryManager.getInstance().getActor(id).orElseThrow();
        assertEquals("A-Name", fromA.getName());
        assertEquals("skin-a.png", fromA.getSkinFileName());

        assertTrue(DirectorProjectArchive.loadArchive(
                archiveB, newModel(), new TimelineViewportState(), new ContainerManager(),
                WORLD, directorDir, null, DirectorProjectArchive.ArchiveLimits.DEFAULT,
                ProjectLoadTransaction.CommitHooks.NOOP).success());
        Actor fromB = ActorRegistryManager.getInstance().getActor(id).orElseThrow();
        assertEquals("B-Name", fromB.getName());
        assertEquals("skin-b.png", fromB.getSkinFileName());

        assertTrue(DirectorProjectArchive.loadArchive(
                archiveA, newModel(), new TimelineViewportState(), new ContainerManager(),
                WORLD, directorDir, null, DirectorProjectArchive.ArchiveLimits.DEFAULT,
                ProjectLoadTransaction.CommitHooks.NOOP).success());
        assertEquals("A-Name", ActorRegistryManager.getInstance().getActor(id).orElseThrow().getName());
    }

    // ---- T07 pending deferred edits enter archive ----

    @Test
    void t07_pendingDeferredActorEditsEnterArchive() throws Exception {
        Path registryFile = directorDir.resolve("actor_registry.json");
        Files.writeString(registryFile, ActorRegistryPersistence.emptySnapshot());
        ActorRegistryManager.createNewRegistry();
        UUID id = UUID.randomUUID();
        Actor actor = new Actor(id, "Pending", ActorType.PLAYER);
        ActorRegistryManager.getInstance().registerActor(actor);
        // Queue deferred write with outdated name, then mutate memory without flush.
        assertTrue(ActorRegistryManager.scheduleSave());
        actor.setName("FlushedPending");
        Path archive = tempDir.resolve("pending.director");
        // snapshotJsonForArchive prefers pending queue — mutate pending by resubmitting.
        ActorRegistryManager.discardDeferredSaves();
        ActorRegistryManager.getInstance().getActor(id).orElseThrow().setName("LivePending");
        assertTrue(ActorRegistryManager.scheduleSave());
        ActorRegistryManager.getInstance().getActor(id).orElseThrow().setName("NewerThanQueue");
        // Archive must prefer pending snapshot when present (may be LivePending) OR live memory.
        assertTrue(DirectorProjectArchive.saveArchive(
                archive, newModel(), new TimelineViewportState(), new ContainerManager(),
                WORLD, DirectorProjectArchive.ArchiveLimits.DEFAULT).success());
        String json = new String(readZipEntry(archive, DirectorProjectArchive.ENTRY_ACTOR_REGISTRY), StandardCharsets.UTF_8);
        assertTrue(json.contains("LivePending") || json.contains("NewerThanQueue"),
                "archive must include unsaved pending or live actor edit, not empty registry");
        assertFalse(json.contains("\"actors\":[]") && !json.contains("Pending"));
    }

    // ---- T08 / T09 new project ----

    @Test
    void t08_t09_newProjectClearsActorsKeepsSharedLibraries() throws Exception {
        seedDiskBaseline();
        int animBefore = AnimationLibrary.getInstance().getAllAnimations().size();
        int rigBefore = CustomRigLibrary.getInstance().all().size();
        int modelBefore = CustomModelLibrary.getInstance().all().size();

        ActorRegistryManager.getInstance().registerActor(new Actor(UUID.randomUUID(), "WillClear", ActorType.PLAYER));
        ActorRegistryManager.getInstance().registerGroup(new ActorGroup("WillClearGroup"));
        ActorPathLibraryManager.getInstance().add(pathDef("PathClear", 0, 64, 0, 1, 64, 0));

        TimelinePanel panel = new TimelinePanel();
        panel.getModel().setSuppressPersistenceWrites(false);
        assertTrue(panel.resetWorkspace(false));
        assertEquals(0, ActorRegistryManager.getInstance().size());
        assertEquals(0, ActorRegistryManager.getInstance().groupSize());
        assertTrue(ActorPathLibraryManager.getInstance().isEmpty());
        assertEquals(animBefore, AnimationLibrary.getInstance().getAllAnimations().size());
        assertEquals(rigBefore, CustomRigLibrary.getInstance().all().size());
        assertEquals(modelBefore, CustomModelLibrary.getInstance().all().size());
        String diskRegistry = Files.readString(directorDir.resolve("actor_registry.json"));
        assertTrue(ActorRegistryPersistence.parseSnapshotStrict(diskRegistry).isEmpty());
    }

    // ---- T10 meaningful content ----

    @Test
    void t10_actorOnlyIsMeaningfulProjectContent() {
        ActorRegistryManager.replaceAllInMemory(new ActorRegistry());
        assertFalse(ProjectCommandsImpl.hasMeaningfulProjectContent(newModel()));
        ActorRegistryManager.getInstance().registerActor(new Actor(UUID.randomUUID(), "Only", ActorType.PLAYER));
        assertTrue(ProjectCommandsImpl.hasMeaningfulProjectContent(newModel()));
    }

    // ---- T11 corrupt snapshot rejected before commit ----

    @Test
    void t11_corruptActorSnapshotRejectedBeforeCommit() throws Exception {
        ActorRegistryManager.getInstance().registerActor(new Actor(UUID.randomUUID(), "Keep", ActorType.PLAYER));
        Path bad = writeArchiveWithRegistry(tempDir.resolve("bad.director"), newModel(),
                "{\"version\":\"1.0\",\"actors\":[{\"actorId\":\"not-a-uuid\",\"name\":\"x\",\"type\":\"PLAYER\"}],\"groups\":[]}"
                        .getBytes(StandardCharsets.UTF_8));
        var result = DirectorProjectArchive.loadArchive(
                bad, newModel(), new TimelineViewportState(), new ContainerManager(),
                WORLD, directorDir, null, DirectorProjectArchive.ArchiveLimits.DEFAULT,
                ProjectLoadTransaction.CommitHooks.NOOP);
        assertFalse(result.success());
        assertEquals(1, ActorRegistryManager.getInstance().size(), "memory must stay intact after prepare fail");
    }

    // ---- T12 domain write failure rolls back all ----

    @Test
    void t12_actorRegistryWriteFailureRollsBackAllDomains() throws Exception {
        seedDiskBaseline();
        Actor keep = new Actor(UUID.fromString("11111111-1111-1111-1111-111111111111"), "KeepMe", ActorType.PLAYER);
        ActorRegistryManager.replaceAllInMemory(new ActorRegistry());
        ActorRegistryManager.getInstance().registerActor(keep);
        ActorPathLibraryManager.replaceAllInMemory(List.of(pathDef("KeepPath", 0, 64, 0, 1, 64, 0)));

        ActorRegistry next = new ActorRegistry();
        next.registerActor(new Actor(UUID.randomUUID(), "Incoming", ActorType.COW));
        Path archive = tempDir.resolve("incoming.director");
        ActorRegistryManager.replaceAllInMemory(next);
        ActorPathLibraryManager.replaceAllInMemory(List.of());
        assertTrue(DirectorProjectArchive.saveArchive(
                archive, newModel(), new TimelineViewportState(), new ContainerManager(),
                WORLD, DirectorProjectArchive.ArchiveLimits.DEFAULT).success());

        // Restore pre-load session state that should survive rollback.
        ActorRegistryManager.replaceAllInMemory(new ActorRegistry());
        ActorRegistryManager.getInstance().registerActor(keep);
        ActorPathLibraryManager.replaceAllInMemory(List.of(pathDef("KeepPath", 0, 64, 0, 1, 64, 0)));
        TimelineModel live = newModel();
        live.setDuration(33f);

        var fail = DirectorProjectArchive.loadArchive(
                archive, live, live.getViewportState(), new ContainerManager(),
                WORLD, directorDir, null, DirectorProjectArchive.ArchiveLimits.DEFAULT,
                new ProjectLoadTransaction.CommitHooks() {
                    @Override
                    public void beforeActorRegistryDiskWrite(Path target) throws java.io.IOException {
                        throw new java.io.IOException("injected actor registry write failure");
                    }
                });
        assertFalse(fail.success());
        assertEquals(33f, live.getDuration(), 1e-3f);
        assertEquals("KeepMe", ActorRegistryManager.getInstance()
                .getActor(UUID.fromString("11111111-1111-1111-1111-111111111111")).orElseThrow().getName());
        assertFalse(ActorPathLibraryManager.getInstance().isEmpty());
    }

    // ---- T13 pre-commit failure keeps memory edits ----

    @Test
    void t13_preCommitFailKeepsUnsavedActorMemory() throws Exception {
        seedDiskBaseline();
        Actor live = new Actor(UUID.randomUUID(), "UnsavedEdit", ActorType.PLAYER);
        ActorRegistryManager.getInstance().registerActor(live);
        TimelinePanel panel = new TimelinePanel();
        panel.getModel().setSuppressPersistenceWrites(false);
        ProjectLoadTransaction.forceResetCommitProofFailureForTests(true);
        assertFalse(panel.resetWorkspace(false));
        assertEquals("UnsavedEdit", ActorRegistryManager.getInstance().getActor(live.getActorId()).orElseThrow().getName());
    }

    // ---- T14 COMMITTED cleanup failure does not pre-commit rollback ----

    @Test
    void t14_committedCleanupFailureDoesNotRollbackActors() throws Exception {
        seedDiskBaseline();
        ActorRegistryManager.getInstance().registerActor(new Actor(UUID.randomUUID(), "WillClear", ActorType.PLAYER));
        TimelinePanel panel = new TimelinePanel();
        panel.getModel().setSuppressPersistenceWrites(false);
        ProjectLoadTransaction.forceClearResetCommitProofFailureForTests(true);
        assertTrue(panel.resetWorkspace(false));
        assertEquals(0, ActorRegistryManager.getInstance().size());
    }

    // ---- T15 recovery failure locks registry domain ----

    @Test
    void t15_recoveryFailureLocksActorRegistryDomain() throws Exception {
        Path txDir = Files.createDirectories(directorDir.resolve(ProjectLoadTransaction.TX_DIR_NAME));
        Path timeline = directorDir.resolve("timeline_model.json");
        Path paths = directorDir.resolve("actor_paths.json");
        Path registry = directorDir.resolve("actor_registry.json");
        Path containers = directorDir.resolve("containers.dat");
        byte[] oldT = "{\"schemaVersion\":2,\"duration\":1.0,\"tracks\":[]}".getBytes(StandardCharsets.UTF_8);
        byte[] oldP = pathsJson(List.of(pathDef("A", 0, 64, 0, 1, 64, 0))).getBytes(StandardCharsets.UTF_8);
        byte[] oldR = ActorRegistryPersistence.emptySnapshot().getBytes(StandardCharsets.UTF_8);
        Files.write(timeline, oldT);
        Files.write(paths, oldP);
        Files.write(registry, oldR);
        Files.write(containers, new byte[]{1, 2, 3});
        Files.write(txDir.resolve(ProjectLoadTransaction.TX_TIMELINE_BAK), oldT);
        // Claim registry bak exists but omit file → RECOVERY_FAILED
        var journal = new ProjectLoadTransaction.TransactionJournal();
        journal.schemaVersion = ProjectLoadTransaction.JOURNAL_SCHEMA_VERSION;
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
        Files.writeString(txDir.resolve(ProjectLoadTransaction.TX_JOURNAL_NAME), GSON.toJson(journal));

        assertEquals(ProjectLoadTransaction.RecoveryOutcome.RECOVERY_FAILED,
                ProjectLoadTransaction.recoverIncompleteTransaction(directorDir));
        assertTrue(ActorRegistryPersistence.isTransactionRecoveryBlocked(registry));
        assertFalse(ActorRegistryPersistence.writeSnapshot(registry,
                ActorRegistryPersistence.snapshot(ActorRegistryManager.getInstance())));
        assertArrayEquals(oldR, Files.readAllBytes(registry));
    }

    // ---- T16 deferred discard on project replace ----

    @Test
    void t16_oldDeferredSaveDoesNotWriteAfterReplace() throws Exception {
        Path registryFile = directorDir.resolve("actor_registry.json");
        Files.writeString(registryFile, ActorRegistryPersistence.emptySnapshot());
        ActorRegistryManager.createNewRegistry();
        UUID oldId = UUID.randomUUID();
        ActorRegistryManager.getInstance().registerActor(new Actor(oldId, "OldDeferred", ActorType.PLAYER));
        assertTrue(ActorRegistryManager.scheduleSave());

        ActorRegistry next = new ActorRegistry();
        next.registerActor(new Actor(UUID.randomUUID(), "NewProject", ActorType.VILLAGER));
        ActorRegistryManager.replaceAllInMemory(next);
        assertFalse(ActorRegistryManager.saveQueueForTests().hasPending(registryFile),
                "replace must discard deferred saves for bound file");
        // Allow any stray scheduled task to run; discarded snapshot must not land.
        Thread.sleep(1200);
        String disk = Files.readString(registryFile);
        assertFalse(disk.contains("OldDeferred"), "discarded deferred must not overwrite after replace");
    }

    // ---- T17 old journal v2 recover ----

    @Test
    void t17_oldJournalV2RecoversWithoutActorRegistryFields() throws Exception {
        Path txDir = Files.createDirectories(directorDir.resolve(ProjectLoadTransaction.TX_DIR_NAME));
        Path timeline = directorDir.resolve("timeline_model.json");
        Path paths = directorDir.resolve("actor_paths.json");
        byte[] oldT = "{\"schemaVersion\":2,\"duration\":5.0,\"tracks\":[]}".getBytes(StandardCharsets.UTF_8);
        byte[] oldP = pathsJson(List.of(pathDef("V2", 0, 64, 0, 1, 64, 0))).getBytes(StandardCharsets.UTF_8);
        Files.write(timeline, "{\"schemaVersion\":2,\"duration\":99.0,\"tracks\":[]}".getBytes(StandardCharsets.UTF_8));
        Files.writeString(paths, pathsJson(List.of(pathDef("Broken", 9, 9, 9, 8, 8, 8))));
        Files.write(txDir.resolve(ProjectLoadTransaction.TX_TIMELINE_BAK), oldT);
        Files.write(txDir.resolve(ProjectLoadTransaction.TX_ACTOR_PATHS_BAK), oldP);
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

        assertEquals(ProjectLoadTransaction.RecoveryOutcome.RECOVERED,
                ProjectLoadTransaction.recoverIncompleteTransaction(directorDir));
        assertTrue(Files.readString(paths).contains("V2"));
    }

    // ---- T18 runtime rebind (CONTRACT via registry identity) ----

    @Test
    void t18_sameUuidDifferentInstanceRebindsRegistry() throws Exception {
        UUID id = UUID.fromString("22222222-2222-2222-2222-222222222222");
        Actor first = new Actor(id, "First", ActorType.PLAYER);
        ActorRegistryManager.replaceAllInMemory(new ActorRegistry());
        ActorRegistryManager.getInstance().registerActor(first);
        Path a = tempDir.resolve("a18.director");
        assertTrue(DirectorProjectArchive.saveArchive(
                a, newModel(), new TimelineViewportState(), new ContainerManager(),
                WORLD, DirectorProjectArchive.ArchiveLimits.DEFAULT).success());

        Actor second = new Actor(id, "Second", ActorType.VILLAGER);
        ActorRegistryManager.replaceAllInMemory(new ActorRegistry());
        ActorRegistryManager.getInstance().registerActor(second);
        Path b = tempDir.resolve("b18.director");
        assertTrue(DirectorProjectArchive.saveArchive(
                b, newModel(), new TimelineViewportState(), new ContainerManager(),
                WORLD, DirectorProjectArchive.ArchiveLimits.DEFAULT).success());

        assertTrue(DirectorProjectArchive.loadArchive(
                a, newModel(), new TimelineViewportState(), new ContainerManager(),
                WORLD, directorDir, null, DirectorProjectArchive.ArchiveLimits.DEFAULT,
                ProjectLoadTransaction.CommitHooks.NOOP).success());
        Actor loaded = ActorRegistryManager.getInstance().getActor(id).orElseThrow();
        assertEquals("First", loaded.getName());
        assertNotSame(second, loaded);
        assertEquals(ActorType.PLAYER, loaded.getType());
    }

    // ---- T19 create/delete/undo ----

    @Test
    void t19_createDeleteUndoRedoPersists() throws Exception {
        TimelineModel model = newModel();
        TimelineCommandHistory history = new TimelineCommandHistory();
        TimelineCommandBridge.bind(history);
        ActorRegistry registry = ActorRegistryManager.getInstance();
        Actor actor = new Actor(UUID.randomUUID(), "Undoable", ActorType.PLAYER);
        ActorProjectEditing.createIdentity(model, registry, actor);
        assertTrue(registry.contains(actor.getActorId()));
        history.undo();
        assertFalse(registry.contains(actor.getActorId()));
        history.redo();
        assertTrue(registry.contains(actor.getActorId()));
        assertTrue(ProjectCommandsImpl.hasMeaningfulProjectContent(model));
    }

    // ---- T20 missing actor ref keeps track ----

    @Test
    void t20_missingActorRefKeepsTrackOnLegacyOpen() throws Exception {
        UUID missing = UUID.fromString("33333333-3333-3333-3333-333333333333");
        TimelineModel staging = newModel();
        TimelineTrack track = new TimelineTrack("Ghost", TrackType.ACTOR);
        ActorTrack payload = new ActorTrack();
        payload.setActorRef(new ActorRef(missing));
        track.setActorTrackPayload(payload);
        staging.addTrack(track);
        Path legacy = writeArchiveWithoutRegistry(tempDir.resolve("missing_ref.director"), staging);
        ActorRegistryManager.replaceAllInMemory(new ActorRegistry());
        TimelineModel live = newModel();
        assertTrue(DirectorProjectArchive.loadArchive(
                legacy, live, live.getViewportState(), new ContainerManager(),
                WORLD, directorDir, null, DirectorProjectArchive.ArchiveLimits.DEFAULT,
                ProjectLoadTransaction.CommitHooks.NOOP).success());
        assertEquals(1, live.getTrackCount(), "must not delete track for unresolved actor");
        assertTrue(ActorRegistryManager.getInstance().isEmpty());
    }

    // ---- T21 missing shared asset soft-degrades (CONTRACT) ----

    @Test
    void t21_missingSharedAssetReferenceDoesNotBlockOpen() throws Exception {
        UUID id = UUID.randomUUID();
        Actor actor = new Actor(id, "Soft", ActorType.CUSTOM);
        actor.setCustomModelId("missing-model-id-xyz");
        actor.setSkinFileName("missing-skin.png");
        ActorRegistryManager.replaceAllInMemory(new ActorRegistry());
        ActorRegistryManager.getInstance().registerActor(actor);
        Path archive = tempDir.resolve("soft.director");
        assertTrue(DirectorProjectArchive.saveArchive(
                archive, newModel(), new TimelineViewportState(), new ContainerManager(),
                WORLD, DirectorProjectArchive.ArchiveLimits.DEFAULT).success());
        ActorRegistryManager.replaceAllInMemory(new ActorRegistry());
        assertTrue(DirectorProjectArchive.loadArchive(
                archive, newModel(), new TimelineViewportState(), new ContainerManager(),
                WORLD, directorDir, null, DirectorProjectArchive.ArchiveLimits.DEFAULT,
                ProjectLoadTransaction.CommitHooks.NOOP).success());
        Actor restored = ActorRegistryManager.getInstance().getActor(id).orElseThrow();
        assertEquals("missing-model-id-xyz", restored.getCustomModelId());
        assertEquals("missing-skin.png", restored.getSkinFileName());
    }

    // ---- T22 path + container regression ----

    @Test
    void t22_pathAndEmptyContainerTxnRegression() throws Exception {
        ActorPathLibraryManager.replaceAllInMemory(List.of(pathDef("Reg", 0, 64, 0, 2, 64, 2)));
        Path archive = tempDir.resolve("path_reg.director");
        assertTrue(DirectorProjectArchive.saveArchive(
                archive, newModel(), new TimelineViewportState(), new ContainerManager(),
                WORLD, DirectorProjectArchive.ArchiveLimits.DEFAULT).success());
        ActorPathLibraryManager.replaceAllInMemory(List.of());
        assertTrue(DirectorProjectArchive.loadArchive(
                archive, newModel(), new TimelineViewportState(), new ContainerManager(),
                WORLD, directorDir, null, DirectorProjectArchive.ArchiveLimits.DEFAULT,
                ProjectLoadTransaction.CommitHooks.NOOP).success());
        assertFalse(ActorPathLibraryManager.getInstance().isEmpty());
        assertTrue(zipNames(archive).contains(DirectorProjectArchive.ENTRY_ACTOR_PATHS));
        assertTrue(zipNames(archive).contains(DirectorProjectArchive.ENTRY_ACTOR_REGISTRY));
    }

    // ---- T23 export snapshot isolation (CONTRACT) ----

    @Test
    void t23_archiveSnapshotNotMutatedByLaterRegistryReplace() throws Exception {
        UUID id = UUID.randomUUID();
        ActorRegistryManager.replaceAllInMemory(new ActorRegistry());
        ActorRegistryManager.getInstance().registerActor(new Actor(id, "SnapA", ActorType.PLAYER));
        Path archive = tempDir.resolve("export_iso.director");
        assertTrue(DirectorProjectArchive.saveArchive(
                archive, newModel(), new TimelineViewportState(), new ContainerManager(),
                WORLD, DirectorProjectArchive.ArchiveLimits.DEFAULT).success());
        ActorRegistryManager.replaceAllInMemory(new ActorRegistry());
        ActorRegistryManager.getInstance().registerActor(new Actor(id, "SnapB", ActorType.ZOMBIE));
        String json = new String(readZipEntry(archive, DirectorProjectArchive.ENTRY_ACTOR_REGISTRY), StandardCharsets.UTF_8);
        assertTrue(json.contains("SnapA"));
        assertFalse(json.contains("SnapB"));
    }

    // ---- T24 cross-world residual (CONTRACT via replace) ----

    @Test
    void t24_projectSwitchLeavesNoActorResidue() throws Exception {
        ActorRegistryManager.getInstance().registerActor(new Actor(UUID.randomUUID(), "Residue", ActorType.PLAYER));
        Path empty = tempDir.resolve("empty24.director");
        ActorRegistryManager.replaceAllInMemory(new ActorRegistry());
        assertTrue(DirectorProjectArchive.saveArchive(
                empty, newModel(), new TimelineViewportState(), new ContainerManager(),
                WORLD, DirectorProjectArchive.ArchiveLimits.DEFAULT).success());
        ActorRegistryManager.getInstance().registerActor(new Actor(UUID.randomUUID(), "Residue", ActorType.PLAYER));
        assertTrue(DirectorProjectArchive.loadArchive(
                empty, newModel(), new TimelineViewportState(), new ContainerManager(),
                WORLD, directorDir, null, DirectorProjectArchive.ArchiveLimits.DEFAULT,
                ProjectLoadTransaction.CommitHooks.NOOP).success());
        assertEquals(0, ActorRegistryManager.getInstance().size());
    }

    // ---- T25 legacy re-save writes full snapshot ----

    @Test
    void t25_legacyOpenThenSaveWritesFullActorSnapshot() throws Exception {
        UUID needed = UUID.fromString("44444444-4444-4444-4444-444444444444");
        ActorRegistryManager.replaceAllInMemory(new ActorRegistry());
        ActorRegistryManager.getInstance().registerActor(new Actor(needed, "Migrated", ActorType.PLAYER));
        TimelineModel staging = newModel();
        TimelineTrack track = new TimelineTrack("Actor", TrackType.ACTOR);
        ActorTrack payload = new ActorTrack();
        payload.setActorRef(new ActorRef(needed));
        track.setActorTrackPayload(payload);
        staging.addTrack(track);
        Path legacy = writeArchiveWithoutRegistry(tempDir.resolve("migrate.director"), staging);

        TimelineModel live = newModel();
        assertTrue(DirectorProjectArchive.loadArchive(
                legacy, live, live.getViewportState(), new ContainerManager(),
                WORLD, directorDir, null, DirectorProjectArchive.ArchiveLimits.DEFAULT,
                ProjectLoadTransaction.CommitHooks.NOOP).success());
        Path modern = tempDir.resolve("migrated.director");
        assertTrue(DirectorProjectArchive.saveArchive(
                modern, live, live.getViewportState(), new ContainerManager(),
                WORLD, DirectorProjectArchive.ArchiveLimits.DEFAULT).success());
        assertTrue(zipNames(modern).contains(DirectorProjectArchive.ENTRY_ACTOR_REGISTRY));
        String json = new String(readZipEntry(modern, DirectorProjectArchive.ENTRY_ACTOR_REGISTRY), StandardCharsets.UTF_8);
        assertTrue(json.contains("Migrated"));
        assertTrue(json.contains(needed.toString()));
    }

    // ---- helpers ----

    private void seedDiskBaseline() throws Exception {
        Files.writeString(directorDir.resolve("timeline_model.json"),
                "{\"schemaVersion\":2,\"duration\":10.0,\"tracks\":[]}");
        Files.writeString(directorDir.resolve("actor_paths.json"),
                pathsJson(List.of(pathDef("DiskPath", 0, 64, 0, 1, 64, 0))));
        Files.writeString(directorDir.resolve("actor_registry.json"),
                ActorRegistryPersistence.snapshot(ActorRegistryManager.getInstance().size() == 0
                        ? registryWith("DiskActor", ActorType.PLAYER)
                        : ActorRegistryManager.getInstance()));
        ActorPathLibraryManager.reloadForCurrentWorld();
        ActorRegistryManager.createNewRegistry();
    }

    private static ActorRegistry registryWith(String name, ActorType type) {
        ActorRegistry r = new ActorRegistry();
        r.registerActor(new Actor(UUID.randomUUID(), name, type));
        return r;
    }

    private static TimelineModel newModel() {
        TimelineModel model = new TimelineModel(new TimelineViewportState());
        model.setSuppressPersistenceWrites(true);
        return model;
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

    private Path writeArchiveWithoutRegistry(Path archive, TimelineModel model) throws Exception {
        byte[] timelineBytes = TimelineModelPersistence.toCompactJson(
                TimelineModelPersistence.toDTO(model, model.getViewportState())).getBytes(StandardCharsets.UTF_8);
        var manifest = new DirectorProjectArchive.Manifest();
        manifest.formatVersion = DirectorProjectArchive.FORMAT_VERSION;
        manifest.worldIdentity = WORLD.worldIdentity();
        manifest.dimensionKey = WORLD.dimensionKey();
        manifest.worldDisplayName = WORLD.displayName();
        manifest.timelineSchemaVersion = TimelineModelPersistence.CURRENT_SCHEMA_VERSION;
        manifest.hasContainers = false;
        manifest.containerCount = 0;
        manifest.trackCount = model.getTrackCount();
        byte[] paths = ActorPathPersistence.snapshot(new com.director.actor.path.ActorPathLibrary())
                .getBytes(StandardCharsets.UTF_8);
        try (ZipOutputStream zos = new ZipOutputStream(Files.newOutputStream(archive))) {
            writeEntry(zos, DirectorProjectArchive.ENTRY_MANIFEST, GSON.toJson(manifest).getBytes(StandardCharsets.UTF_8));
            writeEntry(zos, DirectorProjectArchive.ENTRY_TIMELINE, timelineBytes);
            writeEntry(zos, DirectorProjectArchive.ENTRY_ACTOR_PATHS, paths);
        }
        return archive;
    }

    private Path writeArchiveWithRegistry(Path archive, TimelineModel model, byte[] registryBytes) throws Exception {
        byte[] timelineBytes = TimelineModelPersistence.toCompactJson(
                TimelineModelPersistence.toDTO(model, model.getViewportState())).getBytes(StandardCharsets.UTF_8);
        var manifest = new DirectorProjectArchive.Manifest();
        manifest.formatVersion = DirectorProjectArchive.FORMAT_VERSION;
        manifest.worldIdentity = WORLD.worldIdentity();
        manifest.dimensionKey = WORLD.dimensionKey();
        manifest.worldDisplayName = WORLD.displayName();
        manifest.timelineSchemaVersion = TimelineModelPersistence.CURRENT_SCHEMA_VERSION;
        manifest.hasContainers = false;
        manifest.containerCount = 0;
        manifest.trackCount = model.getTrackCount();
        byte[] paths = ActorPathPersistence.snapshot(new com.director.actor.path.ActorPathLibrary())
                .getBytes(StandardCharsets.UTF_8);
        try (ZipOutputStream zos = new ZipOutputStream(Files.newOutputStream(archive))) {
            writeEntry(zos, DirectorProjectArchive.ENTRY_MANIFEST, GSON.toJson(manifest).getBytes(StandardCharsets.UTF_8));
            writeEntry(zos, DirectorProjectArchive.ENTRY_TIMELINE, timelineBytes);
            writeEntry(zos, DirectorProjectArchive.ENTRY_ACTOR_PATHS, paths);
            writeEntry(zos, DirectorProjectArchive.ENTRY_ACTOR_REGISTRY, registryBytes);
        }
        return archive;
    }

    private static void writeEntry(ZipOutputStream zos, String name, byte[] bytes) throws Exception {
        zos.putNextEntry(new ZipEntry(name));
        zos.write(bytes);
        zos.closeEntry();
    }

    private static Set<String> zipNames(Path archive) throws Exception {
        Set<String> names = new HashSet<>();
        try (ZipFile zip = new ZipFile(archive.toFile())) {
            Enumeration<? extends ZipEntry> en = zip.entries();
            while (en.hasMoreElements()) names.add(en.nextElement().getName());
        }
        return names;
    }

    private static byte[] readZipEntry(Path archive, String name) throws Exception {
        try (ZipFile zip = new ZipFile(archive.toFile())) {
            ZipEntry e = zip.getEntry(name);
            assertNotNull(e);
            return zip.getInputStream(e).readAllBytes();
        }
    }

    private static String sha256(byte[] bytes) throws Exception {
        return java.util.HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
    }
}
