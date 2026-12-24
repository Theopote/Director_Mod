package com.director.actor.asset;

import com.director.actor.path.ActorPathDefinition;
import com.director.actor.path.ActorPathLibraryManager;
import com.director.actor.path.persistence.ActorPathPersistence;
import com.director.core.DirectorServices;
import com.director.core.container.ContainerManager;
import com.director.core.container.persistence.ContainerPersistence;
import com.director.persistence.DirectorProjectArchive;
import com.director.persistence.ProjectLoadTransaction;
import com.director.persistence.ProjectWorldBinding;
import com.director.timeline.model.TimelineModel;
import com.director.timeline.model.TimelineTrack;
import com.director.timeline.model.TimelineViewportState;
import com.director.timeline.model.TrackType;
import com.director.timeline.model.entity.ActorRouteClip;
import com.director.timeline.model.entity.ActorTrack;
import com.director.timeline.model.entity.EntityTimelineClip;
import com.director.timeline.persistence.TimelineModelPersistence;
import com.director.ui.actor.path.ActorPathEditing;
import com.director.ui.timeline.commands.TimelineCommandBridge;
import com.director.ui.timeline.commands.TimelineCommandHistory;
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
 * Phase 2.8-C.2.1 — path persistence & transaction safety behavioral acceptance.
 * Evidence grades: FULL_CONTRACT (production txn path), PARTIAL_CONTRACT (disk-scene crash sim).
 */
@Timeout(90)
class Phase28C21PathPersistenceTest {

    private static final Gson GSON = new Gson();
    private static final ProjectWorldBinding.Binding WORLD = ProjectWorldBinding.Binding.reliable(
            "world-uuid:28c21000-0000-0000-0000-000000000001", "minecraft:overworld", "C21", "sess-c21");

    @TempDir
    Path tempDir;

    @BeforeAll
    static void init() {
        DirectorServices.initialize();
    }

    @BeforeEach
    void setUp() {
        ActorPathLibraryManager.replaceAllInMemory(List.of());
        ActorPathPersistence.clearTransactionRecoveryBlocksForTests();
        TimelineCommandBridge.bind(null);
    }

    @AfterEach
    void tearDown() {
        ActorPathLibraryManager.replaceAllInMemory(List.of());
        ActorPathPersistence.clearTransactionRecoveryBlocksForTests();
        TimelineCommandBridge.bind(null);
    }

    // ---- T01 / T06 legacy ----

    @Test
    void t01_t06_legacyArchiveKeepsLocalGeometryAndDoesNotInheritOtherProjectPath() throws Exception {
        UUID sharedId = UUID.fromString("bbbbbbbb-bbbb-bbbb-bbbb-bbbbbbbbbbbb");
        Path worldDir = Files.createDirectories(tempDir.resolve("w_legacy").resolve("director"));
        var lib = ActorPathLibraryManager.getInstance();
        ActorPathLibraryManager.replaceAllInMemory(List.of());

        // Build legacy archive A while library is empty so DTO keeps local 0→5 geometry.
        TimelineModel stagingSeed = newModel();
        TimelineTrack track = new TimelineTrack("Actor", TrackType.ACTOR);
        ActorTrack payload = new ActorTrack();
        track.setActorTrackPayload(payload);
        stagingSeed.addTrack(track);
        ActorRouteClip route = new ActorRouteClip("RouteA", 0f, 4f);
        route.setWaypoints(List.of(new Vector3f(0, 64, 0), new Vector3f(5, 64, 0)));
        route.setInterpolationMode(ActorRouteClip.InterpolationMode.LINEAR);
        route.setSourcePathId(sharedId);
        payload.addClip(route);
        track.addClip(new EntityTimelineClip(route, payload.getColorRgba()));
        Path archive = writeArchiveWithoutPaths(tempDir.resolve("legacy_a.director"), stagingSeed);

        // Pollute workspace with Project B geometry under the same Path ID.
        ActorPathDefinition pathB = new ActorPathDefinition(sharedId, "B-Wrong");
        pathB.setWaypoints(List.of(new Vector3f(100, 70, 100), new Vector3f(110, 70, 100)));
        lib.add(pathB);

        TimelineModel live = newModel();
        var load = DirectorProjectArchive.loadArchive(
                archive, live, live.getViewportState(), new ContainerManager(),
                WORLD, worldDir, null, DirectorProjectArchive.ArchiveLimits.DEFAULT,
                ProjectLoadTransaction.CommitHooks.NOOP);
        assertTrue(load.success(), load.errorMessage());
        assertTrue(lib.isEmpty(), "[T06] must not inherit Project B path library");
        ActorRouteClip loaded = findFirstRoute(live);
        assertNotNull(loaded);
        assertNull(loaded.getSourcePathId(), "[T01] untrusted shared ref detached");
        assertEquals(0f, loaded.getLocalWaypoints().get(0).x, 1e-3f, "[T01] baked local geometry kept");
        assertEquals(5f, loaded.getLocalWaypoints().get(1).x, 1e-3f);
    }

    // ---- T02 / T03 empty & non-empty snapshot ----

    @Test
    void t02_emptyLibraryWritesExplicitSnapshotEntry() throws Exception {
        ActorPathLibraryManager.replaceAllInMemory(List.of());
        Path archive = tempDir.resolve("empty.director");
        assertTrue(DirectorProjectArchive.saveArchive(
                archive, newModel(), new TimelineViewportState(), new ContainerManager(),
                WORLD, DirectorProjectArchive.ArchiveLimits.DEFAULT).success());
        assertTrue(zipNames(archive).contains(DirectorProjectArchive.ENTRY_ACTOR_PATHS));
        byte[] bytes = readZipEntry(archive, DirectorProjectArchive.ENTRY_ACTOR_PATHS);
        assertTrue(bytes.length > 0);
        assertTrue(ActorPathPersistence.parseSnapshotStrict(new String(bytes, StandardCharsets.UTF_8)).isEmpty());
    }

    @Test
    void t03_nonEmptySnapshotRestoredOnLoad() throws Exception {
        Path worldDir = Files.createDirectories(tempDir.resolve("w_t03").resolve("director"));
        var lib = ActorPathLibraryManager.getInstance();
        ActorPathLibraryManager.replaceAllInMemory(List.of());
        lib.add(pathDef("KeepMe", 1, 64, 1, 2, 64, 2));
        Path archive = tempDir.resolve("nonempty.director");
        assertTrue(DirectorProjectArchive.saveArchive(
                archive, newModel(), new TimelineViewportState(), new ContainerManager(),
                WORLD, DirectorProjectArchive.ArchiveLimits.DEFAULT).success());
        ActorPathLibraryManager.replaceAllInMemory(List.of());
        assertTrue(DirectorProjectArchive.loadArchive(
                archive, newModel(), new TimelineViewportState(), new ContainerManager(),
                WORLD, worldDir, null, DirectorProjectArchive.ArchiveLimits.DEFAULT,
                ProjectLoadTransaction.CommitHooks.NOOP).success());
        assertEquals(1, lib.size());
        assertNotNull(lib.findByName("KeepMe"));
    }

    // ---- T04 / T05 corrupt / zero-byte ----

    @Test
    void t04_corruptSnapshotRejected() throws Exception {
        Path archive = writeMinimalArchive(tempDir.resolve("corrupt.director"),
                "{bad".getBytes(StandardCharsets.UTF_8));
        assertFalse(DirectorProjectArchive.loadArchive(
                archive, newModel(), new TimelineViewportState(), new ContainerManager(),
                WORLD, Files.createDirectories(tempDir.resolve("w_t04").resolve("director")), null,
                DirectorProjectArchive.ArchiveLimits.DEFAULT,
                ProjectLoadTransaction.CommitHooks.NOOP).success());
    }

    @Test
    void t05_zeroByteSnapshotRejected() throws Exception {
        Path archive = writeMinimalArchive(tempDir.resolve("zerobyte.director"), new byte[0]);
        assertFalse(DirectorProjectArchive.loadArchive(
                archive, newModel(), new TimelineViewportState(), new ContainerManager(),
                WORLD, Files.createDirectories(tempDir.resolve("w_t05").resolve("director")), null,
                DirectorProjectArchive.ArchiveLimits.DEFAULT,
                ProjectLoadTransaction.CommitHooks.NOOP).success());
    }

    // ---- T07 crash after path write before COMMITTED (PARTIAL_CONTRACT disk scene) ----

    @Test
    void t07_partialContract_pathWrittenBeforeCommittedRestoresOldPaths() throws Exception {
        Path directorDir = Files.createDirectories(tempDir.resolve("crash_t07").resolve("director"));
        Path txDir = Files.createDirectories(directorDir.resolve(ProjectLoadTransaction.TX_DIR_NAME));
        Path timelineFile = directorDir.resolve("timeline_model.json");
        Path containersFile = directorDir.resolve("containers.dat");
        Path actorPathsFile = directorDir.resolve("actor_paths.json");
        Path timelineBak = txDir.resolve(ProjectLoadTransaction.TX_TIMELINE_BAK);
        Path containersBak = txDir.resolve(ProjectLoadTransaction.TX_CONTAINERS_BAK);
        Path actorPathsBak = txDir.resolve(ProjectLoadTransaction.TX_ACTOR_PATHS_BAK);
        Path journalFile = txDir.resolve(ProjectLoadTransaction.TX_JOURNAL_NAME);

        byte[] oldTimeline = "{\"schemaVersion\":2,\"duration\":10.0,\"tracks\":[]}".getBytes(StandardCharsets.UTF_8);
        byte[] oldContainers = "old-a".getBytes(StandardCharsets.UTF_8);
        byte[] oldPaths = pathsJson(List.of(pathDef("Path-A", 0, 64, 0, 5, 64, 0))).getBytes(StandardCharsets.UTF_8);
        Files.write(timelineFile, "{\"schemaVersion\":2,\"duration\":99.0,\"tracks\":[]}".getBytes(StandardCharsets.UTF_8));
        Files.write(containersFile, "half-b".getBytes(StandardCharsets.UTF_8));
        Files.writeString(actorPathsFile, pathsJson(List.of(pathDef("Path-B", 20, 70, 20, 30, 70, 20))));
        Files.write(timelineBak, oldTimeline);
        Files.write(containersBak, oldContainers);
        Files.write(actorPathsBak, oldPaths);

        var journal = v2Journal(true, true, true, true, true,
                oldTimeline, oldContainers, oldPaths);
        Files.writeString(journalFile, GSON.toJson(journal));

        assertEquals(ProjectLoadTransaction.RecoveryOutcome.RECOVERED,
                ProjectLoadTransaction.recoverIncompleteTransaction(directorDir));
        assertArrayEquals(oldTimeline, Files.readAllBytes(timelineFile));
        assertArrayEquals(oldContainers, Files.readAllBytes(containersFile));
        assertArrayEquals(oldPaths, Files.readAllBytes(actorPathsFile),
                "[T07][PARTIAL_CONTRACT] path domain restored from durable bak");
        assertFalse(Files.exists(journalFile));
    }

    // ---- T08 COMMITTED keeps B ----

    @Test
    void t08_committedLeftoverKeepsNewPaths() throws Exception {
        Path directorDir = Files.createDirectories(tempDir.resolve("t08").resolve("director"));
        Path txDir = Files.createDirectories(directorDir.resolve(ProjectLoadTransaction.TX_DIR_NAME));
        Path actorPathsFile = directorDir.resolve("actor_paths.json");
        String committedPaths = pathsJson(List.of(pathDef("Path-B", 1, 2, 3, 4, 5, 6)));
        Files.writeString(actorPathsFile, committedPaths);
        Files.write(directorDir.resolve("timeline_model.json"),
                "{\"schemaVersion\":2,\"duration\":1.0,\"tracks\":[]}".getBytes(StandardCharsets.UTF_8));
        var journal = new ProjectLoadTransaction.TransactionJournal();
        journal.schemaVersion = ProjectLoadTransaction.JOURNAL_SCHEMA_VERSION_V2;
        journal.status = ProjectLoadTransaction.STATUS_COMMITTED;
        journal.timelineExisted = true;
        journal.containersExisted = false;
        journal.replaceContainers = false;
        journal.replaceActorPaths = true;
        journal.actorPathsExisted = true;
        Files.writeString(txDir.resolve(ProjectLoadTransaction.TX_JOURNAL_NAME), GSON.toJson(journal));
        assertEquals(ProjectLoadTransaction.RecoveryOutcome.NO_PENDING,
                ProjectLoadTransaction.recoverIncompleteTransaction(directorDir));
        assertEquals(committedPaths, Files.readString(actorPathsFile));
    }

    // ---- T09 original paths missing ----

    @Test
    void t09_missingOriginalPathsFileRestoredByDelete() throws Exception {
        Path directorDir = Files.createDirectories(tempDir.resolve("t09").resolve("director"));
        Path txDir = Files.createDirectories(directorDir.resolve(ProjectLoadTransaction.TX_DIR_NAME));
        Path timelineFile = directorDir.resolve("timeline_model.json");
        Path actorPathsFile = directorDir.resolve("actor_paths.json");
        byte[] oldTimeline = "{\"schemaVersion\":2,\"duration\":10.0,\"tracks\":[]}".getBytes(StandardCharsets.UTF_8);
        Files.write(timelineFile, "{\"schemaVersion\":2,\"duration\":99.0,\"tracks\":[]}".getBytes(StandardCharsets.UTF_8));
        Files.write(txDir.resolve(ProjectLoadTransaction.TX_TIMELINE_BAK), oldTimeline);
        Files.writeString(actorPathsFile, pathsJson(List.of(pathDef("B", 1, 1, 1, 2, 2, 2))));

        var journal = v2Journal(true, false, false, true, false, oldTimeline, null, null);
        journal.timelineBackupLength = (long) oldTimeline.length;
        journal.timelineBackupSha256 = sha256(oldTimeline);
        Files.writeString(txDir.resolve(ProjectLoadTransaction.TX_JOURNAL_NAME), GSON.toJson(journal));

        assertEquals(ProjectLoadTransaction.RecoveryOutcome.RECOVERED,
                ProjectLoadTransaction.recoverIncompleteTransaction(directorDir));
        assertFalse(Files.exists(actorPathsFile), "[T09] actorPathsExisted=false → delete B file");
    }

    // ---- T10-T13 bak integrity ----

    @Test
    void t10_t11_t12_t13_pathBackupFailuresProtectScene() throws Exception {
        // T10 missing bak
        assertEquals(ProjectLoadTransaction.RecoveryOutcome.RECOVERY_FAILED,
                recoverWithBrokenPathBak(tempDir.resolve("t10"), true, false, false));
        // T11 wrong length
        assertEquals(ProjectLoadTransaction.RecoveryOutcome.RECOVERY_FAILED,
                recoverWithBrokenPathBak(tempDir.resolve("t11"), false, true, false));
        // T12 wrong sha
        assertEquals(ProjectLoadTransaction.RecoveryOutcome.RECOVERY_FAILED,
                recoverWithBrokenPathBak(tempDir.resolve("t12"), false, false, true));

        Path dir = tempDir.resolve("t13").resolve("director");
        recoverWithBrokenPathBak(tempDir.resolve("t13"), true, false, false);
        Path paths = dir.resolve("actor_paths.json");
        assertTrue(ActorPathPersistence.isTransactionRecoveryBlocked(paths)
                        || TimelineModelPersistence.isSaveGuardBlocked(dir.resolve("timeline_model.json")),
                "[T13] recovery failure locks write guards");
        assertTrue(Files.exists(dir.resolve(ProjectLoadTransaction.TX_DIR_NAME)
                .resolve(ProjectLoadTransaction.TX_JOURNAL_NAME)), "[T13] journal retained");
    }

    // ---- T14 path write blocked after recovery failure ----

    @Test
    void t14_ordinaryPathSaveRejectedWhileRecoveryBlocked() throws Exception {
        Path pathsFile = tempDir.resolve("blocked").resolve("actor_paths.json");
        Files.createDirectories(pathsFile.getParent());
        ActorPathPersistence.setTransactionRecoveryBlocked(pathsFile, true);
        assertFalse(ActorPathPersistence.writeSnapshot(pathsFile, pathsJson(List.of())));
    }

    // ---- T15 idempotent retry after interrupted recovery (PARTIAL) ----

    @Test
    void t15_recoveryRetryAfterFailedAttemptStillProtectsThenSucceedsWhenFixed() throws Exception {
        Path root = tempDir.resolve("t15");
        assertEquals(ProjectLoadTransaction.RecoveryOutcome.RECOVERY_FAILED,
                recoverWithBrokenPathBak(root, false, false, true));
        Path directorDir = root.resolve("director");
        Path txDir = directorDir.resolve(ProjectLoadTransaction.TX_DIR_NAME);
        byte[] good = pathsJson(List.of(pathDef("A", 0, 64, 0, 1, 64, 0))).getBytes(StandardCharsets.UTF_8);
        Files.write(txDir.resolve(ProjectLoadTransaction.TX_ACTOR_PATHS_BAK), good);
        // Fix journal sha to match repaired bak
        var journal = GSON.fromJson(Files.readString(txDir.resolve(ProjectLoadTransaction.TX_JOURNAL_NAME)),
                ProjectLoadTransaction.TransactionJournal.class);
        journal.actorPathsBackupLength = (long) good.length;
        journal.actorPathsBackupSha256 = sha256(good);
        Files.writeString(txDir.resolve(ProjectLoadTransaction.TX_JOURNAL_NAME), GSON.toJson(journal));
        ActorPathPersistence.clearTransactionRecoveryBlocksForTests();
        TimelineModelPersistence.clearSaveGuard(directorDir.resolve("timeline_model.json"));
        ContainerPersistence.setTransactionRecoveryBlocked(directorDir.resolve("containers.dat"), false);
        assertEquals(ProjectLoadTransaction.RecoveryOutcome.RECOVERED,
                ProjectLoadTransaction.recoverIncompleteTransaction(directorDir));
    }

    // ---- T16 Java catch rollback FULL_CONTRACT ----

    @Test
    void t16_javaExceptionBeforeCommittedRollsBackMemoryAndDisk() throws Exception {
        Path worldDir = Files.createDirectories(tempDir.resolve("w_t16").resolve("director"));
        var model = newModel();
        var containers = new ContainerManager();
        var lib = ActorPathLibraryManager.getInstance();

        ActorPathLibraryManager.replaceAllInMemory(List.of());
        var pathB = pathDef("Keep-B", 10, 64, 10, 15, 64, 10);
        lib.add(pathB);
        Path archiveB = tempDir.resolve("b.director");
        assertTrue(DirectorProjectArchive.saveArchive(
                archiveB, model, model.getViewportState(), containers, WORLD,
                DirectorProjectArchive.ArchiveLimits.DEFAULT).success());
        assertTrue(DirectorProjectArchive.loadArchive(
                archiveB, model, model.getViewportState(), containers, WORLD, worldDir, null,
                DirectorProjectArchive.ArchiveLimits.DEFAULT,
                ProjectLoadTransaction.CommitHooks.NOOP).success());

        ActorPathLibraryManager.replaceAllInMemory(List.of());
        lib.add(pathDef("Incoming-A", 0, 64, 0, 1, 64, 0));
        Path archiveA = tempDir.resolve("a.director");
        assertTrue(DirectorProjectArchive.saveArchive(
                archiveA, model, model.getViewportState(), containers, WORLD,
                DirectorProjectArchive.ArchiveLimits.DEFAULT).success());
        assertTrue(DirectorProjectArchive.loadArchive(
                archiveB, model, model.getViewportState(), containers, WORLD, worldDir, null,
                DirectorProjectArchive.ArchiveLimits.DEFAULT,
                ProjectLoadTransaction.CommitHooks.NOOP).success());

        var fail = new ProjectLoadTransaction.CommitHooks() {
            @Override
            public void beforeCommitMarkerWrite(Path journalFile) {
                throw new RuntimeException("inject before COMMITTED");
            }
        };
        assertFalse(DirectorProjectArchive.loadArchive(
                archiveA, model, model.getViewportState(), containers, WORLD, worldDir, null,
                DirectorProjectArchive.ArchiveLimits.DEFAULT, fail).success());
        assertNotNull(lib.get(pathB.getId()));
        assertTrue(Files.readString(worldDir.resolve("actor_paths.json")).contains("Keep-B"));
    }

    // ---- T17 v1 fail-closed ----

    @Test
    void t17_v1InProgressFailsClosedWithoutTouchingPaths() throws Exception {
        Path directorDir = Files.createDirectories(tempDir.resolve("t17").resolve("director"));
        Path txDir = Files.createDirectories(directorDir.resolve(ProjectLoadTransaction.TX_DIR_NAME));
        Path timelineFile = directorDir.resolve("timeline_model.json");
        Path actorPathsFile = directorDir.resolve("actor_paths.json");
        byte[] timelineHalf = "{\"schemaVersion\":2,\"duration\":99.0,\"tracks\":[]}".getBytes(StandardCharsets.UTF_8);
        byte[] pathsB = pathsJson(List.of(pathDef("B", 9, 9, 9, 8, 8, 8))).getBytes(StandardCharsets.UTF_8);
        byte[] oldTimeline = "{\"schemaVersion\":2,\"duration\":10.0,\"tracks\":[]}".getBytes(StandardCharsets.UTF_8);
        Files.write(timelineFile, timelineHalf);
        Files.write(actorPathsFile, pathsB);
        Files.write(txDir.resolve(ProjectLoadTransaction.TX_TIMELINE_BAK), oldTimeline);

        var journal = new ProjectLoadTransaction.TransactionJournal();
        journal.schemaVersion = ProjectLoadTransaction.JOURNAL_SCHEMA_VERSION_V1;
        journal.status = ProjectLoadTransaction.STATUS_IN_PROGRESS;
        journal.timelineExisted = true;
        journal.containersExisted = false;
        journal.replaceContainers = false;
        journal.timelineBackupLength = (long) oldTimeline.length;
        journal.timelineBackupSha256 = sha256(oldTimeline);
        Files.writeString(txDir.resolve(ProjectLoadTransaction.TX_JOURNAL_NAME), GSON.toJson(journal));

        assertEquals(ProjectLoadTransaction.RecoveryOutcome.RECOVERY_FAILED,
                ProjectLoadTransaction.recoverIncompleteTransaction(directorDir));
        assertArrayEquals(timelineHalf, Files.readAllBytes(timelineFile), "v1 must not rewrite mains");
        assertArrayEquals(pathsB, Files.readAllBytes(actorPathsFile));
        assertTrue(ActorPathPersistence.isTransactionRecoveryBlocked(actorPathsFile));
        assertTrue(Files.exists(txDir.resolve(ProjectLoadTransaction.TX_JOURNAL_NAME)));
    }

    // ---- T18 v2 strict ----

    @Test
    void t18_v2MissingPathFieldsRejected() throws Exception {
        Path directorDir = Files.createDirectories(tempDir.resolve("t18").resolve("director"));
        Path txDir = Files.createDirectories(directorDir.resolve(ProjectLoadTransaction.TX_DIR_NAME));
        var journal = new ProjectLoadTransaction.TransactionJournal();
        journal.schemaVersion = ProjectLoadTransaction.JOURNAL_SCHEMA_VERSION_V2;
        journal.status = ProjectLoadTransaction.STATUS_IN_PROGRESS;
        journal.timelineExisted = false;
        journal.containersExisted = false;
        journal.replaceContainers = false;
        // missing actorPathsExisted / replaceActorPaths
        Files.writeString(txDir.resolve(ProjectLoadTransaction.TX_JOURNAL_NAME), GSON.toJson(journal));
        assertEquals(ProjectLoadTransaction.RecoveryOutcome.RECOVERY_FAILED,
                ProjectLoadTransaction.recoverIncompleteTransaction(directorDir));
    }

    // ---- T19 / T20 reset ----

    @Test
    void t19_beginResetBacksUpPathsAndCommitEmptyClearsDisk() throws Exception {
        Path directorDir = Files.createDirectories(tempDir.resolve("t19").resolve("director"));
        Path paths = directorDir.resolve("actor_paths.json");
        Files.writeString(paths, pathsJson(List.of(pathDef("Old", 0, 64, 0, 1, 64, 0))));
        String batch = UUID.randomUUID().toString();
        assertTrue(ProjectLoadTransaction.beginResetTransaction(directorDir, batch));
        assertTrue(Files.exists(directorDir.resolve(ProjectLoadTransaction.TX_DIR_NAME)
                .resolve(ProjectLoadTransaction.TX_ACTOR_PATHS_BAK)));
        // Bind library to this world file for commitEmpty
        try (var ignored = bindPathsFile(paths)) {
            ActorPathLibraryManager.replaceAllInMemory(List.of(pathDef("Old", 0, 64, 0, 1, 64, 0)));
            assertTrue(ProjectLoadTransaction.commitEmptyActorPathsForReset(directorDir));
            assertTrue(ActorPathPersistence.parseSnapshotStrict(Files.readString(paths)).isEmpty());
        }
        ProjectLoadTransaction.clearResetCommitProof(directorDir, batch);
    }

    @Test
    void t20_resetPathCommitFailureRestoresFromBak() throws Exception {
        Path directorDir = Files.createDirectories(tempDir.resolve("t20").resolve("director"));
        Path paths = directorDir.resolve("actor_paths.json");
        Path timeline = directorDir.resolve("timeline_model.json");
        byte[] oldPaths = pathsJson(List.of(pathDef("Keep", 3, 64, 3, 4, 64, 4))).getBytes(StandardCharsets.UTF_8);
        byte[] oldTimeline = "{\"schemaVersion\":2,\"duration\":12.0,\"tracks\":[]}".getBytes(StandardCharsets.UTF_8);
        Files.write(paths, oldPaths);
        Files.write(timeline, oldTimeline);
        String batch = UUID.randomUUID().toString();
        assertTrue(ProjectLoadTransaction.beginResetTransaction(directorDir, batch));
        // Simulate timeline already emptied then path write blocked
        Files.write(timeline, "{\"schemaVersion\":2,\"duration\":0.0,\"tracks\":[]}".getBytes(StandardCharsets.UTF_8));
        ActorPathPersistence.setTransactionRecoveryBlocked(paths, true);
        assertFalse(ProjectLoadTransaction.commitEmptyActorPathsForReset(directorDir));
        ActorPathPersistence.setTransactionRecoveryBlocked(paths, false);
        assertEquals(ProjectLoadTransaction.RecoveryOutcome.RECOVERED,
                ProjectLoadTransaction.rollbackIncompleteResetInProcess(directorDir));
        assertArrayEquals(oldPaths, Files.readAllBytes(paths));
        assertArrayEquals(oldTimeline, Files.readAllBytes(timeline));
    }

    // ---- T21 quiet replace does not bake into foreign timeline via clear() ----

    @Test
    void t21_projectReplaceDoesNotCallUserDeleteBake() {
        var lib = new com.director.actor.path.ActorPathLibrary();
        var p = pathDef("X", 0, 64, 0, 1, 64, 0);
        lib.add(p);
        // replaceAllForProjectSwitch must not throw even with no timeline / DirectorServices path
        lib.replaceAllForProjectSwitch(List.of(pathDef("Y", 2, 64, 2, 3, 64, 3)));
        assertEquals(1, lib.size());
        assertNull(lib.get(p.getId()));
    }

    // ---- T22 same Path ID route clip isolation ----

    @Test
    void t22_samePathIdRouteClipsIsolatedAcrossProjects() throws Exception {
        UUID id = UUID.fromString("cccccccc-cccc-cccc-cccc-cccccccccccc");
        Path worldDir = Files.createDirectories(tempDir.resolve("w_t22").resolve("director"));
        var model = newModel();
        var containers = new ContainerManager();
        var lib = ActorPathLibraryManager.getInstance();

        Path archiveA = saveProjectWithSharedRoute(tempDir.resolve("a22.director"), model, id,
                "A-Path", List.of(new Vector3f(0, 64, 0), new Vector3f(5, 64, 0)));
        model = newModel();
        Path archiveB = saveProjectWithSharedRoute(tempDir.resolve("b22.director"), model, id,
                "B-Path", List.of(new Vector3f(50, 70, 50), new Vector3f(60, 70, 50)));
        model = newModel();

        assertTrue(DirectorProjectArchive.loadArchive(
                archiveA, model, model.getViewportState(), containers, WORLD, worldDir, null,
                DirectorProjectArchive.ArchiveLimits.DEFAULT,
                ProjectLoadTransaction.CommitHooks.NOOP).success());
        assertEquals("A-Path", lib.get(id).getName());
        ActorRouteClip routeA = findFirstRoute(model);
        assertEquals(0f, routeA.getWaypoints().get(0).x, 1e-3f);

        assertTrue(DirectorProjectArchive.loadArchive(
                archiveB, model, model.getViewportState(), containers, WORLD, worldDir, null,
                DirectorProjectArchive.ArchiveLimits.DEFAULT,
                ProjectLoadTransaction.CommitHooks.NOOP).success());
        assertEquals("B-Path", lib.get(id).getName());
        ActorRouteClip routeB = findFirstRoute(model);
        assertEquals(50f, routeB.getWaypoints().get(0).x, 1e-3f);
    }

    // ---- T23 Save As independence ----

    @Test
    void t23_saveAsIndependence() throws Exception {
        Path worldDir = Files.createDirectories(tempDir.resolve("w_t23").resolve("director"));
        var model = newModel();
        var containers = new ContainerManager();
        var lib = ActorPathLibraryManager.getInstance();
        UUID id = UUID.randomUUID();
        Path archiveA = saveProjectWithSharedRoute(tempDir.resolve("saveAsA.director"), model, id,
                "Shared", List.of(new Vector3f(0, 64, 0), new Vector3f(10, 64, 0)));
        assertTrue(DirectorProjectArchive.loadArchive(
                archiveA, model, model.getViewportState(), containers, WORLD, worldDir, null,
                DirectorProjectArchive.ArchiveLimits.DEFAULT,
                ProjectLoadTransaction.CommitHooks.NOOP).success());
        Path archiveB = tempDir.resolve("saveAsB.director");
        assertTrue(DirectorProjectArchive.saveArchive(
                archiveB, model, model.getViewportState(), containers, WORLD,
                DirectorProjectArchive.ArchiveLimits.DEFAULT).success());

        lib.get(id).setWaypoints(List.of(new Vector3f(99, 64, 99), new Vector3f(100, 64, 100)));
        assertTrue(DirectorProjectArchive.saveArchive(
                archiveB, model, model.getViewportState(), containers, WORLD,
                DirectorProjectArchive.ArchiveLimits.DEFAULT).success());

        assertTrue(DirectorProjectArchive.loadArchive(
                archiveA, model, model.getViewportState(), containers, WORLD, worldDir, null,
                DirectorProjectArchive.ArchiveLimits.DEFAULT,
                ProjectLoadTransaction.CommitHooks.NOOP).success());
        assertEquals(0f, lib.get(id).getWaypoints().get(0).x, 1e-3f, "A unchanged");

        assertTrue(DirectorProjectArchive.loadArchive(
                archiveB, model, model.getViewportState(), containers, WORLD, worldDir, null,
                DirectorProjectArchive.ArchiveLimits.DEFAULT,
                ProjectLoadTransaction.CommitHooks.NOOP).success());
        assertEquals(99f, lib.get(id).getWaypoints().get(0).x, 1e-3f, "B has edit");
    }

    // ---- T24 Dirty on path-only edit ----

    @Test
    void t24_pathLibraryEditBumpsEditRevision() {
        TimelineModel model = newModel();
        TimelineCommandHistory history = new TimelineCommandHistory();
        history.setModel(model);
        TimelineCommandBridge.bind(history);
        var lib = ActorPathLibraryManager.getInstance();
        long before = model.getEditRevision();
        ActorPathEditing.saveNew(model, lib, "DirtyPath",
                List.of(new Vector3f(0, 64, 0), new Vector3f(2, 64, 0)),
                ActorRouteClip.InterpolationMode.LINEAR, false,
                () -> { ActorPathLibraryManager.save(); });
        assertTrue(model.getEditRevision() > before, "[T24] path create is meaningful project content");
    }

    // ---- T25 standalone JSON ----

    @Test
    void t25_standaloneTimelineJsonDoesNotReplacePaths() throws Exception {
        var lib = ActorPathLibraryManager.getInstance();
        ActorPathLibraryManager.replaceAllInMemory(List.of());
        var keep = pathDef("Stay", 1, 64, 1, 2, 64, 2);
        lib.add(keep);
        Path json = tempDir.resolve("standalone.json");
        Files.writeString(json, TimelineModelPersistence.toCompactJson(
                TimelineModelPersistence.toDTO(newModel(), new TimelineViewportState())));
        Path worldDir = Files.createDirectories(tempDir.resolve("w_t25").resolve("director"));
        assertTrue(DirectorProjectArchive.loadArchive(
                json, newModel(), new TimelineViewportState(), new ContainerManager(),
                WORLD, worldDir, null, DirectorProjectArchive.ArchiveLimits.DEFAULT,
                ProjectLoadTransaction.CommitHooks.NOOP).success());
        assertNotNull(lib.get(keep.getId()), "[T25] standalone must not replace path library");
    }

    // ---- T26 world-scoped lock isolation ----

    @Test
    void t26_recoveryLockIsWorldScoped() {
        Path a = tempDir.resolve("wa").resolve("actor_paths.json");
        Path b = tempDir.resolve("wb").resolve("actor_paths.json");
        ActorPathPersistence.setTransactionRecoveryBlocked(a, true);
        assertTrue(ActorPathPersistence.isTransactionRecoveryBlocked(a));
        assertFalse(ActorPathPersistence.isTransactionRecoveryBlocked(b));
    }

    // ---- T27 COMMITTED cleanup regression ----

    @Test
    void t27_committedCleanupDoesNotRollback() throws Exception {
        t08_committedLeftoverKeepsNewPaths();
    }

    // ---- T28 shared delete / independent regression smoke ----

    @Test
    void t28_sharedDeleteBakesLocalGeometry() {
        var lib = ActorPathLibraryManager.getInstance();
        ActorPathLibraryManager.replaceAllInMemory(List.of());
        var path = pathDef("Share", 0, 64, 0, 4, 64, 0);
        lib.add(path);
        TimelineModel model = newModel();
        TimelineTrack track = new TimelineTrack("A", TrackType.ACTOR);
        ActorTrack payload = new ActorTrack();
        track.setActorTrackPayload(payload);
        model.addTrack(track);
        ActorRouteClip route = new ActorRouteClip("R", 0f, 2f);
        route.setSourcePathId(path.getId());
        route.setWaypoints(List.of(new Vector3f(0, 64, 0), new Vector3f(4, 64, 0)));
        payload.addClip(route);
        track.addClip(new EntityTimelineClip(route, payload.getColorRgba()));
        // Wire DirectorServices timeline if available so BoundGeometry can find model
        try {
            DirectorServices.get().containerTimeline().setTimelineModel(model);
        } catch (Throwable ignored) {
        }
        assertTrue(lib.remove(path.getId()));
        assertEquals(2, route.getLocalWaypoints().size());
    }

    // ---- FULL_CONTRACT: real production txn generates bak (T07 companion) ----

    @Test
    void t07b_fullContract_productionTxnWritesPathBakBeforeCommitMarker() throws Exception {
        Path worldDir = Files.createDirectories(tempDir.resolve("w_t07b").resolve("director"));
        var model = newModel();
        var containers = new ContainerManager();
        var lib = ActorPathLibraryManager.getInstance();
        ActorPathLibraryManager.replaceAllInMemory(List.of());
        Path archiveB = tempDir.resolve("prod_b.director");
        lib.add(pathDef("Live-B", 8, 64, 8, 9, 64, 9));
        assertTrue(DirectorProjectArchive.saveArchive(
                archiveB, model, model.getViewportState(), containers, WORLD,
                DirectorProjectArchive.ArchiveLimits.DEFAULT).success());

        ActorPathLibraryManager.replaceAllInMemory(List.of());
        lib.add(pathDef("Live-A", 0, 64, 0, 1, 64, 0));
        Files.writeString(worldDir.resolve("actor_paths.json"),
                ActorPathPersistence.snapshot(lib));
        Files.writeString(worldDir.resolve("timeline_model.json"),
                TimelineModelPersistence.toCompactJson(TimelineModelPersistence.toDTO(model, model.getViewportState())));

        Path[] capturedBak = new Path[1];
        var hooks = new ProjectLoadTransaction.CommitHooks() {
            @Override
            public void beforeActorPathsDiskWrite(Path target) throws java.io.IOException {
                Path bak = worldDir.resolve(ProjectLoadTransaction.TX_DIR_NAME)
                        .resolve(ProjectLoadTransaction.TX_ACTOR_PATHS_BAK);
                assertTrue(Files.isRegularFile(bak),
                        "[T07b][FULL_CONTRACT] path bak must exist before path domain write");
                capturedBak[0] = bak;
            }

            @Override
            public void beforeCommitMarkerWrite(Path journalFile) {
                throw new RuntimeException("stop before COMMITTED");
            }
        };
        assertFalse(DirectorProjectArchive.loadArchive(
                archiveB, model, model.getViewportState(), containers, WORLD, worldDir, null,
                DirectorProjectArchive.ArchiveLimits.DEFAULT, hooks).success());
        assertNotNull(capturedBak[0]);
        assertTrue(Files.readString(worldDir.resolve("actor_paths.json")).contains("Live-A"),
                "rollback restored A paths");
    }

    // -------------------------------------------------------------------------
    // helpers
    // -------------------------------------------------------------------------

    private static TimelineModel newModel() {
        var viewport = new TimelineViewportState();
        var model = new TimelineModel(viewport);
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

    private static ProjectLoadTransaction.TransactionJournal v2Journal(
            boolean timelineExisted, boolean containersExisted, boolean replaceContainers,
            boolean replaceActorPaths, boolean actorPathsExisted,
            byte[] timeline, byte[] containers, byte[] paths) throws Exception {
        var journal = new ProjectLoadTransaction.TransactionJournal();
        journal.schemaVersion = ProjectLoadTransaction.JOURNAL_SCHEMA_VERSION_V2;
        journal.status = ProjectLoadTransaction.STATUS_IN_PROGRESS;
        journal.timelineExisted = timelineExisted;
        journal.containersExisted = containersExisted;
        journal.replaceContainers = replaceContainers;
        journal.replaceActorPaths = replaceActorPaths;
        journal.actorPathsExisted = actorPathsExisted;
        if (timelineExisted && timeline != null) {
            journal.timelineBackupLength = (long) timeline.length;
            journal.timelineBackupSha256 = sha256(timeline);
        }
        if (replaceContainers && containersExisted && containers != null) {
            journal.containersBackupLength = (long) containers.length;
            journal.containersBackupSha256 = sha256(containers);
        }
        if (replaceActorPaths && actorPathsExisted && paths != null) {
            journal.actorPathsBackupLength = (long) paths.length;
            journal.actorPathsBackupSha256 = sha256(paths);
        }
        return journal;
    }

    private ProjectLoadTransaction.RecoveryOutcome recoverWithBrokenPathBak(
            Path root, boolean missingBak, boolean wrongLength, boolean wrongSha) throws Exception {
        Path directorDir = Files.createDirectories(root.resolve("director"));
        Path txDir = Files.createDirectories(directorDir.resolve(ProjectLoadTransaction.TX_DIR_NAME));
        Path timelineFile = directorDir.resolve("timeline_model.json");
        Path actorPathsFile = directorDir.resolve("actor_paths.json");
        byte[] oldTimeline = "{\"schemaVersion\":2,\"duration\":10.0,\"tracks\":[]}".getBytes(StandardCharsets.UTF_8);
        byte[] oldPaths = pathsJson(List.of(pathDef("A", 0, 64, 0, 1, 64, 0))).getBytes(StandardCharsets.UTF_8);
        Files.write(timelineFile, "{\"schemaVersion\":2,\"duration\":99.0,\"tracks\":[]}".getBytes(StandardCharsets.UTF_8));
        Files.writeString(actorPathsFile, pathsJson(List.of(pathDef("B", 9, 9, 9, 8, 8, 8))));
        Files.write(txDir.resolve(ProjectLoadTransaction.TX_TIMELINE_BAK), oldTimeline);
        if (!missingBak) {
            byte[] bak = wrongLength ? "xx".getBytes(StandardCharsets.UTF_8) : oldPaths;
            Files.write(txDir.resolve(ProjectLoadTransaction.TX_ACTOR_PATHS_BAK), bak);
        }
        var journal = v2Journal(true, false, false, true, true, oldTimeline, null, oldPaths);
        if (wrongSha && !missingBak) {
            journal.actorPathsBackupSha256 = "deadbeef";
        }
        if (wrongLength && !missingBak) {
            journal.actorPathsBackupLength = (long) oldPaths.length; // bak is shorter
        }
        Files.writeString(txDir.resolve(ProjectLoadTransaction.TX_JOURNAL_NAME), GSON.toJson(journal));
        return ProjectLoadTransaction.recoverIncompleteTransaction(directorDir);
    }

    private Path saveProjectWithSharedRoute(Path archive, TimelineModel model, UUID pathId,
                                            String pathName, List<Vector3f> points) throws Exception {
        var lib = ActorPathLibraryManager.getInstance();
        ActorPathLibraryManager.replaceAllInMemory(List.of());
        ActorPathDefinition path = new ActorPathDefinition(pathId, pathName);
        path.setWaypoints(points);
        lib.add(path);
        for (TimelineTrack existing : List.copyOf(model.getAllTracks())) {
            model.removeTrack(existing);
        }
        TimelineTrack track = new TimelineTrack("Actor", TrackType.ACTOR);
        ActorTrack payload = new ActorTrack();
        track.setActorTrackPayload(payload);
        model.addTrack(track);
        ActorRouteClip route = new ActorRouteClip("Route", 0f, 3f);
        route.setWaypoints(points);
        route.setSourcePathId(pathId);
        payload.addClip(route);
        track.addClip(new EntityTimelineClip(route, payload.getColorRgba()));
        assertTrue(DirectorProjectArchive.saveArchive(
                archive, model, model.getViewportState(), new ContainerManager(),
                WORLD, DirectorProjectArchive.ArchiveLimits.DEFAULT).success());
        return archive;
    }

    private static ActorRouteClip findFirstRoute(TimelineModel model) {
        for (var track : model.getAllTracks()) {
            var payload = track.getActorTrackPayload();
            if (payload == null) continue;
            for (var clip : payload.getClips()) {
                if (clip instanceof ActorRouteClip route) return route;
            }
        }
        return null;
    }

    private Path writeArchiveWithoutPaths(Path archive, TimelineModel model) throws Exception {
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
        try (ZipOutputStream zos = new ZipOutputStream(Files.newOutputStream(archive))) {
            writeEntry(zos, DirectorProjectArchive.ENTRY_MANIFEST, GSON.toJson(manifest).getBytes(StandardCharsets.UTF_8));
            writeEntry(zos, DirectorProjectArchive.ENTRY_TIMELINE, timelineBytes);
        }
        return archive;
    }

    private Path writeMinimalArchive(Path archive, byte[] actorPathsBytes) throws Exception {
        return writeArchiveWithPaths(archive, newModel(), actorPathsBytes);
    }

    private Path writeArchiveWithPaths(Path archive, TimelineModel model, byte[] actorPathsBytes) throws Exception {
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
        try (ZipOutputStream zos = new ZipOutputStream(Files.newOutputStream(archive))) {
            writeEntry(zos, DirectorProjectArchive.ENTRY_MANIFEST, GSON.toJson(manifest).getBytes(StandardCharsets.UTF_8));
            writeEntry(zos, DirectorProjectArchive.ENTRY_TIMELINE, timelineBytes);
            if (actorPathsBytes != null) {
                writeEntry(zos, DirectorProjectArchive.ENTRY_ACTOR_PATHS, actorPathsBytes);
            }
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

    /** Temporarily point path persistence at a test file via WorldIdentifier override when available. */
    private static AutoCloseable bindPathsFile(Path pathsFile) {
        // commitEmptyActorPathsForReset writes to worldDirectorDir/actor_paths.json directly —
        // no bind required; method accepts world director dir. No-op closer.
        return () -> {};
    }
}
