package com.director.actor.asset;

import com.director.actor.Actor;
import com.director.actor.ActorGroup;
import com.director.actor.ActorRef;
import com.director.actor.ActorRegistry;
import com.director.actor.ActorRegistryLegacyProjectCompat;
import com.director.actor.ActorRegistryManager;
import com.director.actor.ActorType;
import com.director.actor.path.ActorPathDefinition;
import com.director.actor.path.ActorPathLibraryManager;
import com.director.actor.path.persistence.ActorPathPersistence;
import com.director.actor.persistence.ActorRegistryPersistence;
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
import com.director.timeline.model.camera.path.OrbitPathClip;
import com.director.timeline.model.entity.ActorRelationClip;
import com.director.timeline.model.entity.ActorTrack;
import com.director.timeline.persistence.TimelineModelPersistence;
import com.director.ui.panels.TimelinePanel;
import com.director.ui.timeline.commands.TimelineCommandBridge;
import com.director.util.WorldIdentifier;
import com.google.gson.Gson;
import com.google.gson.JsonObject;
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
import java.util.List;
import java.util.UUID;
import java.util.zip.ZipFile;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Phase 2.8-C.2.2-R1 — unified four-domain rollback, snapshot authority, journal strictness.
 */
@Timeout(120)
class Phase28C22R1ActorInstanceFinalizationTest {

    private static final Gson GSON = new Gson();
    private static final ProjectWorldBinding.Binding WORLD = ProjectWorldBinding.Binding.reliable(
            "world-uuid:28c22r100-0000-0000-0000-000000000001", "minecraft:overworld", "C22R1", "sess-r1");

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
        ProjectLoadTransaction.forceActorRegistryMemoryRollbackFailureForTests(null);
        ProjectLoadTransaction.forceActorRegistryDiskRollbackFailureForTests(null);
        TimelineModelPersistence.forceResetProjectFileFailureForTests(null);
        TimelineCommandBridge.bind(null);
        DirectorServices.get().containers().clear();
    }

    @AfterEach
    void tearDown() {
        ProjectLoadTransaction.forceResetCommitProofFailureForTests(null);
        ProjectLoadTransaction.forceClearResetCommitProofFailureForTests(null);
        ProjectLoadTransaction.forceActorRegistryMemoryRollbackFailureForTests(null);
        ProjectLoadTransaction.forceActorRegistryDiskRollbackFailureForTests(null);
        TimelineModelPersistence.forceResetProjectFileFailureForTests(null);
        ProjectLoadTransaction.clearActiveResetBatchThreadLocal();
        ActorPathPersistence.clearTransactionRecoveryBlocksForTests();
        ActorRegistryPersistence.clearTransactionRecoveryBlocksForTests();
        ActorPathLibraryManager.replaceAllInMemory(List.of());
        ActorRegistryManager.replaceAllInMemory(new ActorRegistry());
        ProjectWorldHandoffCoordinator.resetForTests();
        ProjectWorldBinding.overrideForTesting(null);
        WorldIdentifier.overrideWorldSavePathForTesting(null);
        WorldIdentifier.clearCache();
        DirectorServices.get().containers().clear();
        TimelineCommandBridge.bind(null);
    }

    // ---- T01 / T03: registry disk rollback failure locks all domains; journal preserved ----

    @Test
    void t01_t03_registryDiskRollbackFailureLocksAllDomainsAndKeepsJournal() throws Exception {
        seedDiskBaseline();
        Actor keep = new Actor(UUID.fromString("aaaaaaaa-aaaa-aaaa-aaaa-aaaaaaaaaaaa"), "Keep", ActorType.PLAYER);
        ActorRegistryManager.replaceAllInMemory(new ActorRegistry());
        ActorRegistryManager.getInstance().registerActor(keep);
        ActorPathLibraryManager.replaceAllInMemory(List.of(pathDef("KeepPath", 0, 64, 0, 1, 64, 0)));

        ActorRegistry incoming = new ActorRegistry();
        incoming.registerActor(new Actor(UUID.randomUUID(), "Incoming", ActorType.COW));
        Path archive = tempDir.resolve("incoming.director");
        ActorRegistryManager.replaceAllInMemory(incoming);
        ActorPathLibraryManager.replaceAllInMemory(List.of());
        assertTrue(DirectorProjectArchive.saveArchive(
                archive, newModel(), new TimelineViewportState(), new ContainerManager(),
                WORLD, DirectorProjectArchive.ArchiveLimits.DEFAULT).success());

        ActorRegistryManager.replaceAllInMemory(new ActorRegistry());
        ActorRegistryManager.getInstance().registerActor(keep);
        ActorPathLibraryManager.replaceAllInMemory(List.of(pathDef("KeepPath", 0, 64, 0, 1, 64, 0)));
        TimelineModel live = newModel();
        live.setDuration(41f);

        ProjectLoadTransaction.forceActorRegistryDiskRollbackFailureForTests(true);
        var fail = DirectorProjectArchive.loadArchive(
                archive, live, live.getViewportState(), new ContainerManager(),
                WORLD, directorDir, null, DirectorProjectArchive.ArchiveLimits.DEFAULT,
                new ProjectLoadTransaction.CommitHooks() {
                    @Override
                    public void beforeActorRegistryDiskWrite(Path target) throws java.io.IOException {
                        throw new java.io.IOException("injected commit-time registry write failure");
                    }
                });
        assertFalse(fail.success());
        assertTrue(fail.errorMessage().contains("回滚不完整") || fail.errorMessage().contains("锁定"),
                fail.errorMessage());

        Path timeline = directorDir.resolve("timeline_model.json");
        Path paths = directorDir.resolve("actor_paths.json");
        Path registry = directorDir.resolve("actor_registry.json");
        Path containers = directorDir.resolve("containers.dat");
        Path journal = directorDir.resolve(ProjectLoadTransaction.TX_DIR_NAME)
                .resolve(ProjectLoadTransaction.TX_JOURNAL_NAME);
        Path registryBak = directorDir.resolve(ProjectLoadTransaction.TX_DIR_NAME)
                .resolve(ProjectLoadTransaction.TX_ACTOR_REGISTRY_BAK);

        assertTrue(Files.exists(journal), "[T03] journal must remain when rollback incomplete");
        assertTrue(Files.exists(registryBak) || Boolean.FALSE.equals(
                        GSON.fromJson(Files.readString(journal), ProjectLoadTransaction.TransactionJournal.class)
                                .actorRegistryExisted),
                "[T03] registry bak preserved when it existed");
        assertTrue(TimelineModelPersistence.isSaveGuardBlocked(timeline));
        assertTrue(ActorPathPersistence.isTransactionRecoveryBlocked(paths));
        assertTrue(ActorRegistryPersistence.isTransactionRecoveryBlocked(registry));
        // containers.dat may not exist on empty workspace — lock still applied when path non-null
        assertTrue(com.director.core.container.persistence.ContainerPersistence
                .isTransactionRecoveryBlocked(containers)
                || !Files.exists(containers));
    }

    // ---- T02: memory rollback failure must not report full recovery success ----

    @Test
    void t02_registryMemoryRollbackFailureDoesNotReportFullSuccess() throws Exception {
        seedDiskBaseline();
        Actor keep = new Actor(UUID.randomUUID(), "LiveKeep", ActorType.PLAYER);
        ActorRegistryManager.getInstance().registerActor(keep);
        Path archive = tempDir.resolve("memfail.director");
        ActorRegistry empty = new ActorRegistry();
        ActorRegistryManager.replaceAllInMemory(empty);
        assertTrue(DirectorProjectArchive.saveArchive(
                archive, newModel(), new TimelineViewportState(), new ContainerManager(),
                WORLD, DirectorProjectArchive.ArchiveLimits.DEFAULT).success());

        ActorRegistryManager.replaceAllInMemory(new ActorRegistry());
        ActorRegistryManager.getInstance().registerActor(keep);
        TimelineModel live = newModel();

        ProjectLoadTransaction.forceActorRegistryMemoryRollbackFailureForTests(true);
        var fail = DirectorProjectArchive.loadArchive(
                archive, live, live.getViewportState(), new ContainerManager(),
                WORLD, directorDir, null, DirectorProjectArchive.ArchiveLimits.DEFAULT,
                new ProjectLoadTransaction.CommitHooks() {
                    @Override
                    public void beforeActorRegistryDiskWrite(Path target) throws java.io.IOException {
                        throw new java.io.IOException("fail after memory mutate");
                    }
                });
        assertFalse(fail.success());
        assertTrue(fail.errorMessage().contains("回滚不完整") || fail.errorMessage().contains("锁定"),
                "must not claim complete rollback when memory restore fails: " + fail.errorMessage());
    }

    // ---- T04: full four-domain recover cleans journal ----

    @Test
    void t04_successfulFourDomainRecoverCleansJournal() throws Exception {
        Path txDir = Files.createDirectories(directorDir.resolve(ProjectLoadTransaction.TX_DIR_NAME));
        Path timeline = directorDir.resolve("timeline_model.json");
        Path paths = directorDir.resolve("actor_paths.json");
        Path registry = directorDir.resolve("actor_registry.json");
        byte[] oldT = "{\"schemaVersion\":2,\"duration\":5.0,\"tracks\":[]}".getBytes(StandardCharsets.UTF_8);
        byte[] oldP = pathsJson(List.of(pathDef("OldP", 0, 64, 0, 1, 64, 0))).getBytes(StandardCharsets.UTF_8);
        byte[] oldR = ActorRegistryPersistence.snapshot(registryWith("OldA", ActorType.PLAYER))
                .getBytes(StandardCharsets.UTF_8);
        Files.write(timeline, "{\"schemaVersion\":2,\"duration\":99.0,\"tracks\":[]}".getBytes(StandardCharsets.UTF_8));
        Files.writeString(paths, pathsJson(List.of(pathDef("NewP", 9, 9, 9, 8, 8, 8))));
        Files.writeString(registry, ActorRegistryPersistence.emptySnapshot());
        Files.write(txDir.resolve(ProjectLoadTransaction.TX_TIMELINE_BAK), oldT);
        Files.write(txDir.resolve(ProjectLoadTransaction.TX_ACTOR_PATHS_BAK), oldP);
        Files.write(txDir.resolve(ProjectLoadTransaction.TX_ACTOR_REGISTRY_BAK), oldR);

        var journal = new ProjectLoadTransaction.TransactionJournal();
        journal.schemaVersion = ProjectLoadTransaction.JOURNAL_SCHEMA_VERSION;
        journal.status = ProjectLoadTransaction.STATUS_IN_PROGRESS;
        journal.timelineExisted = true;
        journal.containersExisted = false;
        journal.replaceContainers = false;
        journal.replaceActorPaths = true;
        journal.actorPathsExisted = true;
        journal.replaceActorRegistry = true;
        journal.actorRegistryExisted = true;
        journal.timelineBackupLength = (long) oldT.length;
        journal.timelineBackupSha256 = sha256(oldT);
        journal.actorPathsBackupLength = (long) oldP.length;
        journal.actorPathsBackupSha256 = sha256(oldP);
        journal.actorRegistryBackupLength = (long) oldR.length;
        journal.actorRegistryBackupSha256 = sha256(oldR);
        Path journalFile = txDir.resolve(ProjectLoadTransaction.TX_JOURNAL_NAME);
        Files.writeString(journalFile, GSON.toJson(journal));

        assertEquals(ProjectLoadTransaction.RecoveryOutcome.RECOVERED,
                ProjectLoadTransaction.recoverIncompleteTransaction(directorDir));
        assertFalse(Files.exists(journalFile));
        assertTrue(Files.readString(paths).contains("OldP"));
        assertTrue(Files.readString(registry).contains("OldA"));
    }

    // ---- T05 / T06: live memory beats stale pending ----

    @Test
    void t05_t06_stalePendingDoesNotOverrideLiveActorOrGroup() throws Exception {
        Path registryFile = directorDir.resolve("actor_registry.json");
        Files.writeString(registryFile, ActorRegistryPersistence.emptySnapshot());
        ActorRegistryManager.createNewRegistry();
        UUID actorId = UUID.randomUUID();
        UUID groupId = UUID.randomUUID();
        Actor actor = new Actor(actorId, "StaleName", ActorType.PLAYER);
        ActorGroup group = new ActorGroup(groupId, "StaleGroup");
        group.addActor(actorId);
        ActorRegistryManager.getInstance().registerActor(actor);
        ActorRegistryManager.getInstance().registerGroup(group);
        assertTrue(ActorRegistryManager.scheduleSave()); // pending = Stale*

        ActorRegistryManager.getInstance().getActor(actorId).orElseThrow().setName("FreshName");
        ActorRegistryManager.getInstance().getGroup(groupId).orElseThrow().setName("FreshGroup");

        Path archive = tempDir.resolve("live_auth.director");
        assertTrue(DirectorProjectArchive.saveArchive(
                archive, newModel(), new TimelineViewportState(), new ContainerManager(),
                WORLD, DirectorProjectArchive.ArchiveLimits.DEFAULT).success());
        String json = new String(readZipEntry(archive, DirectorProjectArchive.ENTRY_ACTOR_REGISTRY), StandardCharsets.UTF_8);
        assertTrue(json.contains("FreshName"));
        assertTrue(json.contains("FreshGroup"));
        assertFalse(json.contains("StaleName"));
        assertFalse(json.contains("StaleGroup"));
    }

    // ---- T07: new-project pre-commit fail keeps save opportunity ----

    @Test
    void t07_newProjectPreCommitFailKeepsActorSaveOpportunity() throws Exception {
        seedDiskBaseline();
        Actor live = new Actor(UUID.randomUUID(), "Unsaved", ActorType.PLAYER);
        ActorRegistryManager.getInstance().registerActor(live);
        assertTrue(ActorRegistryManager.scheduleSave());
        TimelinePanel panel = new TimelinePanel();
        panel.getModel().setSuppressPersistenceWrites(false);
        ProjectLoadTransaction.forceResetCommitProofFailureForTests(true);
        assertFalse(panel.resetWorkspace(false));
        assertSame(live, ActorRegistryManager.getInstance().getActor(live.getActorId()).orElseThrow(),
                "must restore original Actor identity");
        assertTrue(ActorRegistryManager.saveImmediately(),
                "unsaved edits must remain persistable after pre-commit failure");
        assertTrue(Files.readString(directorDir.resolve("actor_registry.json")).contains("Unsaved"));
    }

    // ---- T08: open failure restores live actor identity ----

    @Test
    void t08_openFailureRestoresOriginalActorIdentity() throws Exception {
        seedDiskBaseline();
        Actor original = new Actor(UUID.randomUUID(), "Original", ActorType.PLAYER);
        ActorRegistryManager.replaceAllInMemory(new ActorRegistry());
        ActorRegistryManager.getInstance().registerActor(original);

        ActorRegistry incoming = new ActorRegistry();
        incoming.registerActor(new Actor(UUID.randomUUID(), "Other", ActorType.ZOMBIE));
        Path archive = tempDir.resolve("fail_open.director");
        ActorRegistryManager.replaceAllInMemory(incoming);
        assertTrue(DirectorProjectArchive.saveArchive(
                archive, newModel(), new TimelineViewportState(), new ContainerManager(),
                WORLD, DirectorProjectArchive.ArchiveLimits.DEFAULT).success());

        ActorRegistryManager.replaceAllInMemory(new ActorRegistry());
        // Put original back as live session (same instance we will capture)
        ActorRegistryManager.getInstance().registerActor(original);
        // Capture happens inside execute — we need original to be the live instance before load.
        // replaceAllInMemory swapped; re-get after registering on live:
        Actor liveBefore = ActorRegistryManager.getInstance().getActor(original.getActorId()).orElseThrow();
        // Note: registerActor may keep same object if we registered original into current registry
        assertEquals("Original", liveBefore.getName());

        var fail = DirectorProjectArchive.loadArchive(
                archive, newModel(), new TimelineViewportState(), new ContainerManager(),
                WORLD, directorDir, null, DirectorProjectArchive.ArchiveLimits.DEFAULT,
                new ProjectLoadTransaction.CommitHooks() {
                    @Override
                    public void beforeTimelineDiskWrite(Path target) throws java.io.IOException {
                        throw new java.io.IOException("injected timeline write failure");
                    }
                });
        assertFalse(fail.success());
        Actor restored = ActorRegistryManager.getInstance().getActor(original.getActorId()).orElseThrow();
        assertEquals("Original", restored.getName());
        assertSame(liveBefore, restored, "rollback must restore pre-mutation Actor instance");
    }

    // ---- T09: successful switch discards old deferred ----

    @Test
    void t09_successfulSwitchDiscardsOldDeferred() throws Exception {
        Path registryFile = directorDir.resolve("actor_registry.json");
        Files.writeString(registryFile, ActorRegistryPersistence.emptySnapshot());
        ActorRegistryManager.createNewRegistry();
        UUID oldId = UUID.randomUUID();
        ActorRegistryManager.getInstance().registerActor(new Actor(oldId, "OldDeferred", ActorType.PLAYER));
        assertTrue(ActorRegistryManager.scheduleSave());

        ActorRegistry next = new ActorRegistry();
        next.registerActor(new Actor(UUID.randomUUID(), "NewProject", ActorType.VILLAGER));
        Path archive = tempDir.resolve("switch.director");
        ActorRegistryManager.replaceAllInMemory(next);
        assertTrue(DirectorProjectArchive.saveArchive(
                archive, newModel(), new TimelineViewportState(), new ContainerManager(),
                WORLD, DirectorProjectArchive.ArchiveLimits.DEFAULT).success());

        ActorRegistryManager.replaceAllInMemory(new ActorRegistry());
        ActorRegistryManager.getInstance().registerActor(new Actor(oldId, "OldDeferred", ActorType.PLAYER));
        assertTrue(ActorRegistryManager.scheduleSave());
        assertTrue(DirectorProjectArchive.loadArchive(
                archive, newModel(), new TimelineViewportState(), new ContainerManager(),
                WORLD, directorDir, null, DirectorProjectArchive.ArchiveLimits.DEFAULT,
                ProjectLoadTransaction.CommitHooks.NOOP).success());
        assertFalse(ActorRegistryManager.saveQueueForTests().hasPending(registryFile));
        Thread.sleep(1200);
        assertFalse(Files.readString(registryFile).contains("OldDeferred"));
        assertTrue(ActorRegistryManager.getInstance().getAllActors().stream()
                .anyMatch(a -> "NewProject".equals(a.getName())));
    }

    // ---- T10: v3 missing registry fields rejected ----

    @Test
    void t10_v3MissingRegistryFieldsRejectedAndLocks() throws Exception {
        Path txDir = Files.createDirectories(directorDir.resolve(ProjectLoadTransaction.TX_DIR_NAME));
        Path timeline = directorDir.resolve("timeline_model.json");
        byte[] oldT = "{\"schemaVersion\":2,\"duration\":1.0,\"tracks\":[]}".getBytes(StandardCharsets.UTF_8);
        Files.write(timeline, oldT);
        Files.write(txDir.resolve(ProjectLoadTransaction.TX_TIMELINE_BAK), oldT);
        var journal = new ProjectLoadTransaction.TransactionJournal();
        journal.schemaVersion = ProjectLoadTransaction.JOURNAL_SCHEMA_VERSION;
        journal.status = ProjectLoadTransaction.STATUS_IN_PROGRESS;
        journal.timelineExisted = true;
        journal.containersExisted = false;
        journal.replaceContainers = false;
        journal.replaceActorPaths = false;
        journal.actorPathsExisted = false;
        // missing replaceActorRegistry / actorRegistryExisted
        journal.timelineBackupLength = (long) oldT.length;
        journal.timelineBackupSha256 = sha256(oldT);
        Files.writeString(txDir.resolve(ProjectLoadTransaction.TX_JOURNAL_NAME), GSON.toJson(journal));

        assertEquals(ProjectLoadTransaction.RecoveryOutcome.RECOVERY_FAILED,
                ProjectLoadTransaction.recoverIncompleteTransaction(directorDir));
        assertTrue(TimelineModelPersistence.isSaveGuardBlocked(timeline));
        assertTrue(Files.exists(txDir.resolve(ProjectLoadTransaction.TX_JOURNAL_NAME)));
    }

    // ---- T11: v1/v2 still compatible ----

    @Test
    void t11_v2JournalStillRecovers() throws Exception {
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

    // ---- T12: corrupt registry bak rejected before mutating mains ----

    @Test
    void t12_corruptRegistryBakRejectedBeforeMainMutation() throws Exception {
        Path txDir = Files.createDirectories(directorDir.resolve(ProjectLoadTransaction.TX_DIR_NAME));
        Path timeline = directorDir.resolve("timeline_model.json");
        Path registry = directorDir.resolve("actor_registry.json");
        byte[] oldT = "{\"schemaVersion\":2,\"duration\":5.0,\"tracks\":[]}".getBytes(StandardCharsets.UTF_8);
        byte[] oldR = ActorRegistryPersistence.emptySnapshot().getBytes(StandardCharsets.UTF_8);
        byte[] poisoned = "{\"schemaVersion\":2,\"duration\":99.0,\"tracks\":[]}".getBytes(StandardCharsets.UTF_8);
        Files.write(timeline, poisoned);
        Files.write(registry, "{\"version\":\"1.0\",\"actors\":[],\"groups\":[]}".getBytes(StandardCharsets.UTF_8));
        Files.write(txDir.resolve(ProjectLoadTransaction.TX_TIMELINE_BAK), oldT);
        Files.write(txDir.resolve(ProjectLoadTransaction.TX_ACTOR_REGISTRY_BAK), "xx".getBytes(StandardCharsets.UTF_8));

        var journal = new ProjectLoadTransaction.TransactionJournal();
        journal.schemaVersion = ProjectLoadTransaction.JOURNAL_SCHEMA_VERSION;
        journal.status = ProjectLoadTransaction.STATUS_IN_PROGRESS;
        journal.timelineExisted = true;
        journal.containersExisted = false;
        journal.replaceContainers = false;
        journal.replaceActorPaths = false;
        journal.actorPathsExisted = false;
        journal.replaceActorRegistry = true;
        journal.actorRegistryExisted = true;
        journal.timelineBackupLength = (long) oldT.length;
        journal.timelineBackupSha256 = sha256(oldT);
        journal.actorRegistryBackupLength = (long) oldR.length;
        journal.actorRegistryBackupSha256 = sha256(oldR);
        Files.writeString(txDir.resolve(ProjectLoadTransaction.TX_JOURNAL_NAME), GSON.toJson(journal));

        assertEquals(ProjectLoadTransaction.RecoveryOutcome.RECOVERY_FAILED,
                ProjectLoadTransaction.recoverIncompleteTransaction(directorDir));
        assertArrayEquals(poisoned, Files.readAllBytes(timeline), "main timeline untouched before all baks verified");
    }

    // ---- T13: non-finite style rejected ----

    @Test
    void t13_nonFiniteStyleRejected() {
        JsonObject root = GSON.fromJson(ActorRegistryPersistence.emptySnapshot(), JsonObject.class);
        JsonObject actor = new JsonObject();
        actor.addProperty("actorId", UUID.randomUUID().toString());
        actor.addProperty("name", "BadStyle");
        actor.addProperty("type", "PLAYER");
        actor.addProperty("playerModel", "WIDE");
        actor.addProperty("limbBendMode", "SMOOTH");
        JsonObject style = new JsonObject();
        style.addProperty("motionScale", Float.NaN);
        actor.add("style", style);
        root.getAsJsonArray("actors").add(actor);
        assertThrows(IllegalArgumentException.class,
                () -> ActorRegistryPersistence.parseSnapshotStrict(GSON.toJson(root)));
    }

    // ---- T14: legal relative skin vs traversal ----

    @Test
    void t14_legalSkinVsPathTraversal() {
        ActorRegistryPersistence.requireSafeSkinReference("skins/actor.png");
        ActorRegistryPersistence.requireSafeSkinReference("actor.png");
        assertThrows(IllegalArgumentException.class,
                () -> ActorRegistryPersistence.requireSafeSkinReference("../etc/passwd"));
        assertThrows(IllegalArgumentException.class,
                () -> ActorRegistryPersistence.requireSafeSkinReference("/abs/skin.png"));
        assertThrows(IllegalArgumentException.class,
                () -> ActorRegistryPersistence.requireSafeSkinReference("skins/../x.png"));

        JsonObject root = GSON.fromJson(ActorRegistryPersistence.emptySnapshot(), JsonObject.class);
        JsonObject actor = new JsonObject();
        UUID id = UUID.randomUUID();
        actor.addProperty("actorId", id.toString());
        actor.addProperty("name", "SkinOk");
        actor.addProperty("type", "PLAYER");
        actor.addProperty("playerModel", "WIDE");
        actor.addProperty("limbBendMode", "SMOOTH");
        actor.addProperty("skinFileName", "skins/" + id + ".png");
        root.getAsJsonArray("actors").add(actor);
        ActorRegistry parsed = ActorRegistryPersistence.parseSnapshotStrict(GSON.toJson(root));
        assertEquals("skins/" + id + ".png", parsed.getActor(id).orElseThrow().getSkinFileName());
    }

    // ---- T15: legacy migration collects relation + camera lookAt ----

    @Test
    void t15_legacyCollectsRelationAndCameraLookAt() {
        UUID trackActor = UUID.randomUUID();
        UUID relationTarget = UUID.randomUUID();
        UUID cameraTarget = UUID.randomUUID();
        TimelineModel model = newModel();

        TimelineTrack actorTrack = new TimelineTrack("A", TrackType.ACTOR);
        ActorTrack payload = new ActorTrack();
        payload.setActorRef(new ActorRef(trackActor));
        ActorRelationClip relation = new ActorRelationClip("Rel", 0f, 2f);
        relation.setTargetActorId(relationTarget);
        payload.addClip(relation);
        actorTrack.setActorTrackPayload(payload);
        model.addTrack(actorTrack);

        TimelineTrack cam = new TimelineTrack("Cam", TrackType.CAMERA);
        OrbitPathClip orbit = new OrbitPathClip("Orbit", 0f, 3f,
                net.minecraft.util.math.Vec3d.ZERO, 5f, 64f);
        orbit.setLookAtActorId(cameraTarget);
        cam.addCameraPathClip(orbit);
        model.addTrack(cam);

        var ids = ActorRegistryLegacyProjectCompat.collectReferencedActorIds(model);
        assertTrue(ids.contains(trackActor));
        assertTrue(ids.contains(relationTarget));
        assertTrue(ids.contains(cameraTarget));
    }

    // ---- T16: COMMITTED cleanup failure does not rollback ----

    @Test
    void t16_committedCleanupFailureDoesNotRollbackActors() throws Exception {
        seedDiskBaseline();
        ActorRegistryManager.getInstance().registerActor(new Actor(UUID.randomUUID(), "WillClear", ActorType.PLAYER));
        TimelinePanel panel = new TimelinePanel();
        panel.getModel().setSuppressPersistenceWrites(false);
        ProjectLoadTransaction.forceClearResetCommitProofFailureForTests(true);
        assertTrue(panel.resetWorkspace(false));
        assertEquals(0, ActorRegistryManager.getInstance().size());
    }

    // ---- helpers ----

    private void seedDiskBaseline() throws Exception {
        Files.writeString(directorDir.resolve("timeline_model.json"),
                "{\"schemaVersion\":2,\"duration\":10.0,\"tracks\":[]}");
        Files.writeString(directorDir.resolve("actor_paths.json"),
                pathsJson(List.of(pathDef("DiskPath", 0, 64, 0, 1, 64, 0))));
        Files.writeString(directorDir.resolve("actor_registry.json"),
                ActorRegistryPersistence.emptySnapshot());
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

    private static byte[] readZipEntry(Path archive, String name) throws Exception {
        try (ZipFile zip = new ZipFile(archive.toFile())) {
            var e = zip.getEntry(name);
            assertNotNull(e);
            return zip.getInputStream(e).readAllBytes();
        }
    }

    private static String sha256(byte[] bytes) throws Exception {
        return java.util.HexFormat.of().formatHex(
                java.security.MessageDigest.getInstance("SHA-256").digest(bytes));
    }
}
