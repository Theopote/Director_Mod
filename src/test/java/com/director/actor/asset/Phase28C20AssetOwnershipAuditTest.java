package com.director.actor.asset;

import com.director.actor.path.ActorPathDefinition;
import com.director.actor.path.ActorPathLibraryManager;
import com.director.actor.path.persistence.ActorPathPersistence;
import com.director.core.DirectorServices;
import com.director.core.container.ContainerManager;
import com.director.persistence.DirectorProjectArchive;
import com.director.persistence.ProjectLoadTransaction;
import com.director.persistence.ProjectWorldBinding;
import com.director.timeline.model.TimelineModel;
import com.director.timeline.model.TimelineViewportState;
import com.director.timeline.persistence.TimelineModelPersistence;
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
 * Phase 2.8-C.2.0 — AUDIT ONLY (production code changes = 0).
 * Documents path-projectization gaps after 389ae703 / 7ce469e9 / 253d5cc2.
 *
 * <p>Tests labeled {@code [AUDIT DEFECT]} assert the desired post-C.2.1 contract and are
 * expected to FAIL against current production code. Do not "fix" production to pass them.
 */
@Timeout(60)
class Phase28C20AssetOwnershipAuditTest {

    private static final Gson GSON = new Gson();
    private static final ProjectWorldBinding.Binding WORLD = ProjectWorldBinding.Binding.reliable(
            "world-uuid:28c20000-0000-0000-0000-000000000001", "minecraft:overworld", "C20Audit", "sess-c20");

    @TempDir
    Path tempDir;

    @BeforeAll
    static void init() {
        DirectorServices.initialize();
    }

    @BeforeEach
    void setUp() {
        ActorPathLibraryManager.getInstance().clear();
    }

    @AfterEach
    void tearDown() {
        ActorPathLibraryManager.getInstance().clear();
    }

    // -------------------------------------------------------------------------
    // T01 / T02 — missing snapshot vs explicit empty snapshot (C2-F02)
    // -------------------------------------------------------------------------

    @Test
    void t01_oldArchiveWithoutActorPathsEntryLoadsAsEmptyList() throws Exception {
        Path archive = writeMinimalArchive(tempDir.resolve("old_v2.director"), null);
        TimelineModel model = newModel();
        Path worldDir = Files.createDirectories(tempDir.resolve("world_t01").resolve("director"));

        var load = DirectorProjectArchive.loadArchive(
                archive, model, model.getViewportState(), new ContainerManager(),
                WORLD, worldDir, null, DirectorProjectArchive.ArchiveLimits.DEFAULT,
                ProjectLoadTransaction.CommitHooks.NOOP);
        assertTrue(load.success(), load.errorMessage());
        assertTrue(ActorPathLibraryManager.getInstance().isEmpty(),
                "[T01][AUDIT FACT] missing actor_paths.json → empty in-memory library");
    }

    @Test
    void t02_emptyLibraryDoesNotWriteExplicitEmptySnapshotEntry() throws Exception {
        ActorPathLibraryManager.getInstance().clear();
        TimelineModel model = newModel();
        Path archive = tempDir.resolve("empty_paths.director");
        assertTrue(DirectorProjectArchive.saveArchive(
                archive, model, model.getViewportState(), new ContainerManager(),
                WORLD, DirectorProjectArchive.ArchiveLimits.DEFAULT).success());

        Set<String> entries = zipEntryNames(archive);
        // Desired C.2.1 contract: empty project writes an explicit empty actor_paths.json
        // so it is distinguishable from pre-path Format v2 archives.
        assertTrue(entries.contains(DirectorProjectArchive.ENTRY_ACTOR_PATHS),
                "[T02][AUDIT DEFECT][C2-F02] empty path library must write explicit empty snapshot entry; "
                        + "current save omits actor_paths.json when library isEmpty()");
    }

    // -------------------------------------------------------------------------
    // T03 — corrupt / zero-byte snapshot
    // -------------------------------------------------------------------------

    @Test
    void t03_corruptActorPathsSnapshotRejectedOnPrepare() throws Exception {
        Path archive = writeMinimalArchive(tempDir.resolve("corrupt_paths.director"),
                "{not-valid-json".getBytes(StandardCharsets.UTF_8));
        TimelineModel model = newModel();
        Path worldDir = Files.createDirectories(tempDir.resolve("world_t03").resolve("director"));

        var load = DirectorProjectArchive.loadArchive(
                archive, model, model.getViewportState(), new ContainerManager(),
                WORLD, worldDir, null, DirectorProjectArchive.ArchiveLimits.DEFAULT,
                ProjectLoadTransaction.CommitHooks.NOOP);
        assertFalse(load.success(),
                "[T03] corrupt actor_paths.json must fail prepare/load (not silently clear)");
    }

    // -------------------------------------------------------------------------
    // T04 — crash after path disk write, before COMMITTED (C2-F01)
    // -------------------------------------------------------------------------

    @Test
    void t04_crashAfterPathWriteBeforeCommittedRestoresOldPathsOnRestart() throws Exception {
        Path directorDir = Files.createDirectories(tempDir.resolve("crash_t04").resolve("director"));
        Path txDir = Files.createDirectories(directorDir.resolve(ProjectLoadTransaction.TX_DIR_NAME));
        Path timelineFile = directorDir.resolve("timeline_model.json");
        Path containersFile = directorDir.resolve("containers.dat");
        Path actorPathsFile = directorDir.resolve("actor_paths.json");
        Path timelineBak = txDir.resolve(ProjectLoadTransaction.TX_TIMELINE_BAK);
        Path containersBak = txDir.resolve(ProjectLoadTransaction.TX_CONTAINERS_BAK);
        Path journalFile = txDir.resolve(ProjectLoadTransaction.TX_JOURNAL_NAME);

        byte[] oldTimeline = "{\"schemaVersion\":2,\"duration\":10.0,\"tracks\":[]}".getBytes(StandardCharsets.UTF_8);
        byte[] oldContainers = "old-containers-a".getBytes(StandardCharsets.UTF_8);
        String oldPathsJson = pathsSnapshotJson(List.of(pathDef("Path-A", 0, 64, 0, 5, 64, 0)));
        byte[] oldPaths = oldPathsJson.getBytes(StandardCharsets.UTF_8);

        // Disk already shows Project B half-commit: new timeline/paths written, COMMITTED not yet.
        Files.write(timelineFile, "{\"schemaVersion\":2,\"duration\":99.0,\"tracks\":[]}".getBytes(StandardCharsets.UTF_8));
        Files.write(containersFile, "half-written-b".getBytes(StandardCharsets.UTF_8));
        String newPathsJson = pathsSnapshotJson(List.of(pathDef("Path-B", 20, 70, 20, 30, 70, 20)));
        Files.writeString(actorPathsFile, newPathsJson, StandardCharsets.UTF_8);

        Files.write(timelineBak, oldTimeline);
        Files.write(containersBak, oldContainers);
        // NOTE: production has no actor_paths.json.tx-bak — that is the defect under audit.

        var journal = new ProjectLoadTransaction.TransactionJournal();
        journal.schemaVersion = ProjectLoadTransaction.JOURNAL_SCHEMA_VERSION;
        journal.status = ProjectLoadTransaction.STATUS_IN_PROGRESS;
        journal.timelineExisted = true;
        journal.containersExisted = true;
        journal.replaceContainers = true;
        journal.timelineBackupLength = (long) oldTimeline.length;
        journal.timelineBackupSha256 = sha256(oldTimeline);
        journal.containersBackupLength = (long) oldContainers.length;
        journal.containersBackupSha256 = sha256(oldContainers);
        Files.writeString(journalFile, GSON.toJson(journal), StandardCharsets.UTF_8);

        assertEquals(ProjectLoadTransaction.RecoveryOutcome.RECOVERED,
                ProjectLoadTransaction.recoverIncompleteTransaction(directorDir));
        assertArrayEquals(oldTimeline, Files.readAllBytes(timelineFile),
                "[T04] timeline must restore to Project A");
        assertArrayEquals(oldContainers, Files.readAllBytes(containersFile),
                "[T04] containers must restore to Project A");

        // Desired contract: actor_paths.json also restores to Project A.
        String restoredPaths = Files.readString(actorPathsFile, StandardCharsets.UTF_8);
        assertTrue(restoredPaths.contains("Path-A") && !restoredPaths.contains("Path-B"),
                "[T04][AUDIT DEFECT][C2-F01] after crash recovery, actor_paths.json must restore Project A; "
                        + "current recoverIncompleteTransaction only restores timeline+containers. "
                        + "Disk still has: " + restoredPaths);
    }

    // -------------------------------------------------------------------------
    // T05 — COMMITTED leftover journal must NOT roll back paths
    // -------------------------------------------------------------------------

    @Test
    void t05_committedLeftoverJournalDoesNotRollbackPaths() throws Exception {
        Path directorDir = Files.createDirectories(tempDir.resolve("crash_t05").resolve("director"));
        Path txDir = Files.createDirectories(directorDir.resolve(ProjectLoadTransaction.TX_DIR_NAME));
        Path timelineFile = directorDir.resolve("timeline_model.json");
        Path actorPathsFile = directorDir.resolve("actor_paths.json");
        Path journalFile = txDir.resolve(ProjectLoadTransaction.TX_JOURNAL_NAME);

        byte[] committedTimeline = "{\"schemaVersion\":2,\"duration\":40.0,\"tracks\":[]}".getBytes(StandardCharsets.UTF_8);
        String committedPaths = pathsSnapshotJson(List.of(pathDef("Path-B-Committed", 1, 2, 3, 4, 5, 6)));
        Files.write(timelineFile, committedTimeline);
        Files.writeString(actorPathsFile, committedPaths, StandardCharsets.UTF_8);

        var journal = new ProjectLoadTransaction.TransactionJournal();
        journal.schemaVersion = ProjectLoadTransaction.JOURNAL_SCHEMA_VERSION;
        journal.status = ProjectLoadTransaction.STATUS_COMMITTED;
        journal.timelineExisted = true;
        journal.containersExisted = false;
        journal.replaceContainers = false;
        Files.writeString(journalFile, GSON.toJson(journal), StandardCharsets.UTF_8);

        assertEquals(ProjectLoadTransaction.RecoveryOutcome.NO_PENDING,
                ProjectLoadTransaction.recoverIncompleteTransaction(directorDir));
        assertArrayEquals(committedTimeline, Files.readAllBytes(timelineFile));
        assertEquals(committedPaths, Files.readString(actorPathsFile, StandardCharsets.UTF_8),
                "[T05] COMMITTED cleanup must keep Project B paths");
    }

    // -------------------------------------------------------------------------
    // T06 — original actor_paths.json did not exist (first path projectization)
    // -------------------------------------------------------------------------

    @Test
    void t06_journalMustRecordActorPathsExistenceForRecovery() {
        // Desired C.2.1 contract: TransactionJournal declares path-domain backup fields.
        // Reflect on declared fields so null Gson omission cannot mask the gap.
        Set<String> fieldNames = new HashSet<>();
        for (var field : ProjectLoadTransaction.TransactionJournal.class.getDeclaredFields()) {
            fieldNames.add(field.getName());
        }
        assertTrue(fieldNames.contains("timelineExisted"));
        assertTrue(fieldNames.contains("containersExisted"));
        assertTrue(fieldNames.contains("actorPathsExisted"),
                "[T06][AUDIT DEFECT][C2-F01] TransactionJournal must declare actorPathsExisted");
        assertTrue(fieldNames.contains("actorPathsBackupLength"),
                "[T06][AUDIT DEFECT][C2-F01] TransactionJournal must declare actorPathsBackupLength");
        assertTrue(fieldNames.contains("actorPathsBackupSha256"),
                "[T06][AUDIT DEFECT][C2-F01] TransactionJournal must declare actorPathsBackupSha256");
    }

    // -------------------------------------------------------------------------
    // T07 — structural: no durable path backup constant
    // -------------------------------------------------------------------------

    @Test
    void t07_noActorPathsTxBackupConstant() {
        // Reflective / name-level check: only timeline + containers bak constants exist.
        assertEquals("timeline_model.json.tx-bak", ProjectLoadTransaction.TX_TIMELINE_BAK);
        assertEquals("containers.dat.tx-bak", ProjectLoadTransaction.TX_CONTAINERS_BAK);
        boolean hasPathBakField = false;
        for (var field : ProjectLoadTransaction.class.getDeclaredFields()) {
            if (field.getName().toUpperCase().contains("ACTOR_PATH")
                    || field.getName().toUpperCase().contains("PATHS_BAK")) {
                hasPathBakField = true;
                break;
            }
        }
        assertTrue(hasPathBakField,
                "[T07][AUDIT DEFECT][C2-F01] ProjectLoadTransaction must define actor_paths tx-bak constant");
    }

    // -------------------------------------------------------------------------
    // T08 — Java-catch rollback still restores memory+disk (known-good path)
    // -------------------------------------------------------------------------

    @Test
    void t08_javaCatchRollbackKeepsMemoryAndDiskConsistent() throws Exception {
        Path worldDir = Files.createDirectories(tempDir.resolve("world_t08").resolve("director"));
        var model = newModel();
        var containers = new ContainerManager();
        var lib = ActorPathLibraryManager.getInstance();

        lib.clear();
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

        lib.clear();
        var pathA = pathDef("Incoming-A", 0, 64, 0, 1, 64, 0);
        lib.add(pathA);
        Path archiveA = tempDir.resolve("a.director");
        assertTrue(DirectorProjectArchive.saveArchive(
                archiveA, model, model.getViewportState(), containers, WORLD,
                DirectorProjectArchive.ArchiveLimits.DEFAULT).success());

        // Restore live state to B before failed switch
        assertTrue(DirectorProjectArchive.loadArchive(
                archiveB, model, model.getViewportState(), containers, WORLD, worldDir, null,
                DirectorProjectArchive.ArchiveLimits.DEFAULT,
                ProjectLoadTransaction.CommitHooks.NOOP).success());

        var failHook = new ProjectLoadTransaction.CommitHooks() {
            @Override
            public void beforeCommitMarkerWrite(Path journalFile) {
                throw new RuntimeException("Simulated crash window before COMMITTED");
            }
        };
        var failed = DirectorProjectArchive.loadArchive(
                archiveA, model, model.getViewportState(), containers, WORLD, worldDir, null,
                DirectorProjectArchive.ArchiveLimits.DEFAULT, failHook);
        assertFalse(failed.success());
        assertNotNull(lib.get(pathB.getId()),
                "[T08][AUDIT FACT] Java catch rollback restores Project B paths in memory");
        assertNull(lib.get(pathA.getId()));

        String disk = Files.readString(worldDir.resolve("actor_paths.json"), StandardCharsets.UTF_8);
        assertTrue(disk.contains("Keep-B"),
                "[T08][AUDIT FACT] Java catch rollback also rewrites actor_paths.json from restored memory");
    }

    // -------------------------------------------------------------------------
    // T09 — same Path ID across projects must not leak after switch
    // -------------------------------------------------------------------------

    @Test
    void t09_samePathIdIsolatedAcrossProjects() throws Exception {
        UUID sharedId = UUID.fromString("aaaaaaaa-bbbb-cccc-dddd-eeeeeeeeeeee");
        Path worldDir = Files.createDirectories(tempDir.resolve("world_t09").resolve("director"));
        var model = newModel();
        var containers = new ContainerManager();
        var lib = ActorPathLibraryManager.getInstance();

        lib.clear();
        ActorPathDefinition a = new ActorPathDefinition(sharedId, "A-Geom");
        a.setWaypoints(List.of(new Vector3f(0, 64, 0), new Vector3f(5, 64, 0)));
        lib.add(a);
        Path archiveA = tempDir.resolve("same_id_a.director");
        assertTrue(DirectorProjectArchive.saveArchive(
                archiveA, model, model.getViewportState(), containers, WORLD,
                DirectorProjectArchive.ArchiveLimits.DEFAULT).success());

        lib.clear();
        ActorPathDefinition b = new ActorPathDefinition(sharedId, "B-Geom");
        b.setWaypoints(List.of(new Vector3f(100, 70, 100), new Vector3f(110, 70, 100)));
        lib.add(b);
        Path archiveB = tempDir.resolve("same_id_b.director");
        assertTrue(DirectorProjectArchive.saveArchive(
                archiveB, model, model.getViewportState(), containers, WORLD,
                DirectorProjectArchive.ArchiveLimits.DEFAULT).success());

        assertTrue(DirectorProjectArchive.loadArchive(
                archiveA, model, model.getViewportState(), containers, WORLD, worldDir, null,
                DirectorProjectArchive.ArchiveLimits.DEFAULT,
                ProjectLoadTransaction.CommitHooks.NOOP).success());
        assertEquals("A-Geom", lib.get(sharedId).getName());

        assertTrue(DirectorProjectArchive.loadArchive(
                archiveB, model, model.getViewportState(), containers, WORLD, worldDir, null,
                DirectorProjectArchive.ArchiveLimits.DEFAULT,
                ProjectLoadTransaction.CommitHooks.NOOP).success());
        assertEquals("B-Geom", lib.get(sharedId).getName(),
                "[T09][AUDIT FACT] replaceAll on switch replaces geometry for same Path ID");
        assertEquals(100f, lib.get(sharedId).getWaypoints().get(0).x, 1e-4f);
    }

    // -------------------------------------------------------------------------
    // T10 — clearForProjectReset discards flush result (C2-F03)
    // -------------------------------------------------------------------------

    @Test
    void t10_clearForProjectResetShouldExposeFlushResult() throws Exception {
        var method = ActorPathLibraryManager.class.getMethod("clearForProjectReset");
        assertEquals(boolean.class, method.getReturnType(),
                "[T10][AUDIT DEFECT][C2-F03] clearForProjectReset should return boolean flush success "
                        + "so new-project UI can fail closed when disk write fails; current return type="
                        + method.getReturnType().getName());
    }

    // -------------------------------------------------------------------------
    // T11 — Save As with paths includes entry; Save As empty omits (documents F02)
    // -------------------------------------------------------------------------

    @Test
    void t11_saveAsWithPathsIncludesEntry() throws Exception {
        var lib = ActorPathLibraryManager.getInstance();
        lib.clear();
        lib.add(pathDef("SaveAs-Path", 0, 64, 0, 2, 64, 0));
        Path archive = tempDir.resolve("save_as_paths.director");
        assertTrue(DirectorProjectArchive.saveArchive(
                archive, newModel(), new TimelineViewportState(), new ContainerManager(),
                WORLD, DirectorProjectArchive.ArchiveLimits.DEFAULT).success());
        assertTrue(zipEntryNames(archive).contains(DirectorProjectArchive.ENTRY_ACTOR_PATHS),
                "[T11][AUDIT FACT] non-empty path library is packaged into Save As archive");
    }

    // -------------------------------------------------------------------------
    // T12 — empty snapshot JSON is a valid strict parse (for future explicit empty entry)
    // -------------------------------------------------------------------------

    @Test
    void t12_emptySnapshotJsonParsesToEmptyList() {
        String empty = ActorPathPersistence.snapshot(ActorPathLibraryManager.getInstance());
        ActorPathLibraryManager.getInstance().clear();
        List<ActorPathDefinition> parsed = ActorPathPersistence.parseSnapshotStrict(empty);
        assertTrue(parsed.isEmpty(),
                "[T12][AUDIT FACT] empty {version,paths:[]} is a valid explicit empty snapshot");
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

    private static String pathsSnapshotJson(List<ActorPathDefinition> paths) {
        var lib = new com.director.actor.path.ActorPathLibrary();
        for (ActorPathDefinition p : paths) {
            lib.add(p);
        }
        return ActorPathPersistence.snapshot(lib);
    }

    private static Set<String> zipEntryNames(Path archive) throws Exception {
        Set<String> names = new HashSet<>();
        try (ZipFile zip = new ZipFile(archive.toFile())) {
            Enumeration<? extends ZipEntry> en = zip.entries();
            while (en.hasMoreElements()) {
                names.add(en.nextElement().getName());
            }
        }
        return names;
    }

    private static Path writeMinimalArchive(Path archive, byte[] actorPathsBytes) throws Exception {
        TimelineModel model = newModel();
        byte[] timelineBytes = TimelineModelPersistence.toCompactJson(
                TimelineModelPersistence.toDTO(model, model.getViewportState()))
                .getBytes(StandardCharsets.UTF_8);
        var manifest = new DirectorProjectArchive.Manifest();
        manifest.formatVersion = DirectorProjectArchive.FORMAT_VERSION;
        manifest.worldIdentity = WORLD.worldIdentity();
        manifest.dimensionKey = WORLD.dimensionKey();
        manifest.worldDisplayName = WORLD.displayName();
        manifest.timelineSchemaVersion = TimelineModelPersistence.CURRENT_SCHEMA_VERSION;
        manifest.hasContainers = false;
        manifest.containerCount = 0;
        manifest.trackCount = 0;
        manifest.snapshotNotice = "c20-audit";
        byte[] manifestBytes = GSON.toJson(manifest).getBytes(StandardCharsets.UTF_8);
        try (ZipOutputStream zos = new ZipOutputStream(Files.newOutputStream(archive))) {
            writeEntry(zos, DirectorProjectArchive.ENTRY_MANIFEST, manifestBytes);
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

    private static String sha256(byte[] bytes) throws Exception {
        byte[] d = MessageDigest.getInstance("SHA-256").digest(bytes);
        return java.util.HexFormat.of().formatHex(d);
    }
}
