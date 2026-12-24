package com.director.persistence;

import com.director.core.DirectorServices;
import com.director.core.container.Container;
import com.director.core.container.ContainerManager;
import com.director.core.container.ContainerType;
import com.director.core.container.persistence.ContainerPersistence;
import com.director.timeline.audio.TimelineAudioLoadHook;
import com.director.timeline.model.TimelineModel;
import com.director.timeline.model.TimelineTrack;
import com.director.timeline.model.TimelineViewportState;
import com.director.timeline.model.TrackType;
import com.director.timeline.persistence.TimelineModelPersistence;
import com.director.ui.timeline.state.AutoSaveManager;
import com.director.util.WorldIdentifier;
import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import net.minecraft.util.math.BlockPos;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.HexFormat;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Phase 2.7.4.1-A-R2: 工程事务与真实世界状态加固回归测试（R2-T01 ~ R2-T22）。
 */
class Phase2741ArchiveTransactionHardeningTest {

    private static final Gson GSON = new GsonBuilder().create();
    private static final ProjectWorldBinding.Binding WORLD_A = ProjectWorldBinding.Binding.reliable(
            "world-uuid:77770000-0000-0000-0000-000000000001", "minecraft:overworld", "WorldA", "sess-r2-a1");

    @TempDir
    Path tempDir;

    @BeforeAll
    static void init() {
        DirectorServices.initialize();
    }

    @BeforeEach
    void setUp() {
        ProjectWorldBinding.overrideForTesting(WORLD_A);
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

    private static String sha256(byte[] data) throws Exception {
        return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(data));
    }

    // ==================== R2-T01 ~ R2-T04: 严格事务日志校验与备份完整性 ====================

    @Test
    void r2T01_corruptEmptyJsonJournalNeverDeletesPrimaryFiles() throws Exception {
        Path directorDir = tempDir.resolve("t01").resolve("director");
        Path txDir = directorDir.resolve(ProjectLoadTransaction.TX_DIR_NAME);
        Files.createDirectories(txDir);

        Path timelineFile = directorDir.resolve("timeline_model.json");
        Path containersFile = directorDir.resolve("containers.dat");
        byte[] origTimeline = "{\"schemaVersion\":2,\"tracks\":[]}".getBytes(StandardCharsets.UTF_8);
        byte[] origContainers = "orig-containers-bytes".getBytes(StandardCharsets.UTF_8);
        Files.write(timelineFile, origTimeline);
        Files.write(containersFile, origContainers);

        // Empty JSON object {} -> previously defaulted timelineExisted=false and DELETED timelineFile!
        Files.writeString(txDir.resolve(ProjectLoadTransaction.TX_JOURNAL_NAME), "{}", StandardCharsets.UTF_8);

        var outcome = ProjectLoadTransaction.recoverIncompleteTransaction(directorDir);
        assertEquals(ProjectLoadTransaction.RecoveryOutcome.RECOVERY_FAILED, outcome);
        assertArrayEquals(origTimeline, Files.readAllBytes(timelineFile), "Empty {} journal MUST NOT delete timeline_model.json");
        assertArrayEquals(origContainers, Files.readAllBytes(containersFile), "Empty {} journal MUST NOT delete containers.dat");
        assertTrue(TimelineModelPersistence.isSaveGuardBlocked(timelineFile));
        assertTrue(ContainerPersistence.isTransactionRecoveryBlocked(containersFile));

        TimelineModelPersistence.clearSaveGuard(timelineFile);
        ContainerPersistence.setTransactionRecoveryBlocked(containersFile, false);
    }

    @Test
    void r2T02_r2T03_missingRequiredFieldsUnknownStatusAndUnknownSchemaSafelyRejected() throws Exception {
        String[] badJournals = new String[] {
                "null",
                "{truncated",
                // missing timelineExisted
                "{\"schemaVersion\":1,\"status\":\"IN_PROGRESS\",\"containersExisted\":false,\"replaceContainers\":true}",
                // missing containersExisted
                "{\"schemaVersion\":1,\"status\":\"IN_PROGRESS\",\"timelineExisted\":false,\"replaceContainers\":true}",
                // missing replaceContainers
                "{\"schemaVersion\":1,\"status\":\"IN_PROGRESS\",\"timelineExisted\":false,\"containersExisted\":false}",
                // unknown status
                "{\"schemaVersion\":1,\"status\":\"MYSTERY\",\"timelineExisted\":false,\"containersExisted\":false,\"replaceContainers\":true}",
                // unknown schemaVersion
                "{\"schemaVersion\":99,\"status\":\"IN_PROGRESS\",\"timelineExisted\":false,\"containersExisted\":false,\"replaceContainers\":true}"
        };

        for (int i = 0; i < badJournals.length; i++) {
            Path directorDir = tempDir.resolve("t02_" + i).resolve("director");
            Path txDir = directorDir.resolve(ProjectLoadTransaction.TX_DIR_NAME);
            Files.createDirectories(txDir);
            Path timelineFile = directorDir.resolve("timeline_model.json");
            byte[] sentinel = ("{\"sentinel\":" + i + "}").getBytes(StandardCharsets.UTF_8);
            Files.write(timelineFile, sentinel);
            Files.writeString(txDir.resolve(ProjectLoadTransaction.TX_JOURNAL_NAME), badJournals[i], StandardCharsets.UTF_8);

            var outcome = ProjectLoadTransaction.recoverIncompleteTransaction(directorDir);
            assertEquals(ProjectLoadTransaction.RecoveryOutcome.RECOVERY_FAILED, outcome, "Case " + i + " must fail");
            assertArrayEquals(sentinel, Files.readAllBytes(timelineFile), "Case " + i + " must NOT touch primary file");
            TimelineModelPersistence.clearSaveGuard(timelineFile);
            ContainerPersistence.setTransactionRecoveryBlocked(directorDir.resolve("containers.dat"), false);
        }
    }

    @Test
    void r2T04_tamperedOrMissingBackupLeavesBothPrimaryFilesUntouchedAndLocksBothDomains() throws Exception {
        Path directorDir = tempDir.resolve("t04").resolve("director");
        Path txDir = directorDir.resolve(ProjectLoadTransaction.TX_DIR_NAME);
        Files.createDirectories(txDir);

        Path timelineFile = directorDir.resolve("timeline_model.json");
        Path containersFile = directorDir.resolve("containers.dat");
        byte[] origT = "{\"keep\":\"timeline\"}".getBytes(StandardCharsets.UTF_8);
        byte[] origC = "keep-containers".getBytes(StandardCharsets.UTF_8);
        Files.write(timelineFile, origT);
        Files.write(containersFile, origC);

        byte[] goodBakT = "{\"bak\":\"timeline\"}".getBytes(StandardCharsets.UTF_8);
        byte[] goodBakC = "bak-containers".getBytes(StandardCharsets.UTF_8);
        Files.write(txDir.resolve(ProjectLoadTransaction.TX_TIMELINE_BAK), goodBakT);
        // Tamper containers backup so SHA-256 fails AFTER timeline backup would have passed!
        Files.write(txDir.resolve(ProjectLoadTransaction.TX_CONTAINERS_BAK), "TAMPERED-BYTES".getBytes(StandardCharsets.UTF_8));

        var journal = new ProjectLoadTransaction.TransactionJournal();
        journal.schemaVersion = ProjectLoadTransaction.JOURNAL_SCHEMA_VERSION_V2;
        journal.status = ProjectLoadTransaction.STATUS_IN_PROGRESS;
        journal.timelineExisted = true;
        journal.containersExisted = true;
        journal.replaceContainers = true;
        journal.replaceActorPaths = false;
        journal.actorPathsExisted = false;
        journal.timelineBackupLength = (long) goodBakT.length;
        journal.timelineBackupSha256 = sha256(goodBakT);
        journal.containersBackupLength = (long) goodBakC.length;
        journal.containersBackupSha256 = sha256(goodBakC);
        Files.writeString(txDir.resolve(ProjectLoadTransaction.TX_JOURNAL_NAME), GSON.toJson(journal), StandardCharsets.UTF_8);

        var outcome = ProjectLoadTransaction.recoverIncompleteTransaction(directorDir);
        assertEquals(ProjectLoadTransaction.RecoveryOutcome.RECOVERY_FAILED, outcome);
        // Because ALL backups are pre-validated before touching ANY primary file, timelineFile is ALSO untouched!
        assertArrayEquals(origT, Files.readAllBytes(timelineFile));
        assertArrayEquals(origC, Files.readAllBytes(containersFile));
        assertTrue(TimelineModelPersistence.isSaveGuardBlocked(timelineFile));
        assertTrue(ContainerPersistence.isTransactionRecoveryBlocked(containersFile));

        TimelineModelPersistence.clearSaveGuard(timelineFile);
        ContainerPersistence.setTransactionRecoveryBlocked(containersFile, false);
    }

    // ==================== R2-T05 ~ R2-T08: 双域锁定、禁止覆盖恢复点、COMMITTED 重启清理、先恢复后加载 ====================

    @Test
    void r2T05_r2T06_recoveryFailureBlocksBothSavesNewResetAndNewArchiveSwitchWithoutBlockingOtherWorlds() throws Exception {
        Path worldA = tempDir.resolve("world_locked");
        Path dirA = worldA.resolve("director");
        Path txA = dirA.resolve(ProjectLoadTransaction.TX_DIR_NAME);
        Files.createDirectories(txA);
        Path timelineA = dirA.resolve("timeline_model.json");
        Path containersA = dirA.resolve("containers.dat");
        Files.writeString(timelineA, "{\"schemaVersion\":2,\"tracks\":[]}", StandardCharsets.UTF_8);
        Files.writeString(txA.resolve(ProjectLoadTransaction.TX_JOURNAL_NAME), "{}", StandardCharsets.UTF_8);

        assertEquals(ProjectLoadTransaction.RecoveryOutcome.RECOVERY_FAILED,
                ProjectLoadTransaction.recoverIncompleteTransaction(dirA));

        // 1) World A timeline save & reset blocked
        WorldIdentifier.overrideWorldSavePathForTesting(worldA);
        assertFalse(TimelineModelPersistence.saveToFile(newOfflineModel(), new TimelineViewportState(), timelineA));
        assertFalse(TimelineModelPersistence.resetProjectFile(timelineA));
        // 2) World A container save blocked
        assertFalse(ContainerPersistence.saveForCurrentWorld(new ContainerManager()));
        // 3) Starting a new project switch transaction in World A MUST be refused without overwriting .tx!
        TimelineModel validSrc = newOfflineModel();
        Path validArchive = tempDir.resolve("new_switch.director");
        assertTrue(DirectorProjectArchive.saveArchive(validArchive, validSrc, validSrc.getViewportState(), new ContainerManager()).success());
        var switchRes = DirectorProjectArchive.loadArchive(validArchive, newOfflineModel(), new TimelineViewportState(),
                new ContainerManager(), WORLD_A, dirA, null, DirectorProjectArchive.ArchiveLimits.DEFAULT,
                ProjectLoadTransaction.CommitHooks.NOOP);
        assertFalse(switchRes.success(), "Unresolved transaction must block starting a new transaction");
        assertEquals("{}", Files.readString(txA.resolve(ProjectLoadTransaction.TX_JOURNAL_NAME)),
                "Existing recovery journal must NOT be overwritten");

        // 4) Other normal world B MUST NOT be blocked!
        Path worldB = tempDir.resolve("world_healthy");
        Files.createDirectories(worldB.resolve("director"));
        WorldIdentifier.overrideWorldSavePathForTesting(worldB);
        assertTrue(TimelineModelPersistence.saveToFile(newOfflineModel(), new TimelineViewportState(),
                worldB.resolve("director").resolve("timeline_model.json")));
        assertTrue(ContainerPersistence.saveForCurrentWorld(new ContainerManager()));

        TimelineModelPersistence.clearSaveGuard(timelineA);
        ContainerPersistence.setTransactionRecoveryBlocked(containersA, false);
    }

    @Test
    void r2T07_committedButCleanupFailedDoesNotRollBackOnRestart() throws Exception {
        Path directorDir = tempDir.resolve("t07_committed").resolve("director");
        Files.createDirectories(directorDir);
        Path timelineFile = directorDir.resolve("timeline_model.json");

        TimelineModel oldModel = newOfflineModel();
        oldModel.setDuration(15f);
        assertTrue(TimelineModelPersistence.saveToFile(oldModel, oldModel.getViewportState(), timelineFile));

        TimelineModel newModel = newOfflineModel();
        newModel.setDuration(95f);
        Path archive = tempDir.resolve("committed_new.director");
        assertTrue(DirectorProjectArchive.saveArchive(archive, newModel, newModel.getViewportState(), new ContainerManager()).success());

        // Inject failure AFTER COMMITTED marker is written, during post-commit cleanup
        ProjectLoadTransaction.CommitHooks failCleanup = new ProjectLoadTransaction.CommitHooks() {
            @Override
            public void beforePostCommitCleanup(Path journalFile) throws IOException {
                throw new IOException("Simulated antivirus lock during .tx cleanup");
            }
        };

        TimelineModel live = newOfflineModel();
        live.setDuration(15f);
        var res = DirectorProjectArchive.loadArchive(archive, live, live.getViewportState(), new ContainerManager(),
                WORLD_A, directorDir, null, DirectorProjectArchive.ArchiveLimits.DEFAULT, failCleanup);
        assertTrue(res.success(), "Post-commit cleanup failure must NOT fail or roll back committed switch");
        assertTrue(Files.isRegularFile(directorDir.resolve(ProjectLoadTransaction.TX_DIR_NAME).resolve(ProjectLoadTransaction.TX_JOURNAL_NAME)));

        // Simulate restart: recoverIncompleteTransaction sees COMMITTED -> cleans up WITHOUT rolling back 95f -> 15f!
        assertEquals(ProjectLoadTransaction.RecoveryOutcome.NO_PENDING,
                ProjectLoadTransaction.recoverIncompleteTransaction(directorDir));
        assertFalse(Files.exists(directorDir.resolve(ProjectLoadTransaction.TX_DIR_NAME).resolve(ProjectLoadTransaction.TX_JOURNAL_NAME)));
        assertTrue(Files.readString(timelineFile, StandardCharsets.UTF_8).contains("95.0"),
                "Restart after COMMITTED cleanup failure must keep the newly committed 95s project");
    }

    @Test
    void r2T08_containerLoadTriggersRecoveryBeforeReadingContainersFromDisk() throws Exception {
        Path worldDir = tempDir.resolve("t08_order");
        Path directorDir = worldDir.resolve("director");
        Path txDir = directorDir.resolve(ProjectLoadTransaction.TX_DIR_NAME);
        Files.createDirectories(txDir);
        WorldIdentifier.overrideWorldSavePathForTesting(worldDir);

        // Build good old containers backup (1 container "RecoveredHouse")
        ContainerManager goodCm = new ContainerManager();
        Container house = new Container("RecoveredHouse", ContainerType.GENERAL);
        house.addBlocks(List.of(new BlockPos(2, 64, 2)));
        goodCm.addContainer(house);
        byte[] goodContainersBytes = ContainerPersistence.exportToBytes(goodCm);

        // Write half-committed empty containers.dat on disk, and verified backup in .tx
        Path containersFile = directorDir.resolve("containers.dat");
        ContainerPersistence.saveToFile(new ContainerManager(), containersFile);
        Files.write(txDir.resolve(ProjectLoadTransaction.TX_CONTAINERS_BAK), goodContainersBytes);

        var journal = new ProjectLoadTransaction.TransactionJournal();
        journal.schemaVersion = ProjectLoadTransaction.JOURNAL_SCHEMA_VERSION_V2;
        journal.status = ProjectLoadTransaction.STATUS_IN_PROGRESS;
        journal.timelineExisted = false;
        journal.containersExisted = true;
        journal.replaceContainers = true;
        journal.replaceActorPaths = false;
        journal.actorPathsExisted = false;
        journal.containersBackupLength = (long) goodContainersBytes.length;
        journal.containersBackupSha256 = sha256(goodContainersBytes);
        Files.writeString(txDir.resolve(ProjectLoadTransaction.TX_JOURNAL_NAME), GSON.toJson(journal), StandardCharsets.UTF_8);

        // Loading containers FIRST must recover containers.dat BEFORE decoding it!
        ContainerManager loadedCm = new ContainerManager();
        ContainerPersistence.loadForCurrentWorld(loadedCm);
        assertNotNull(loadedCm.getContainer(house.getId()),
                "ContainerPersistence.loadForCurrentWorld must recover pending transaction BEFORE reading containers.dat");
    }

    // ==================== R2-T14, R2-T19, R2-T20, R2-T21, R2-T22 ====================

    @Test
    void r2T19_rollbackPreservesDirtyState() throws Exception {
        Path directorDir = tempDir.resolve("t19_dirty").resolve("director");
        Files.createDirectories(directorDir);
        Path timelineFile = directorDir.resolve("timeline_model.json");

        TimelineModel live = newOfflineModel();
        live.setDuration(22f);
        assertTrue(TimelineModelPersistence.saveToFile(live, live.getViewportState(), timelineFile));
        AutoSaveManager autoSave = new AutoSaveManager(live);
        autoSave.markDirty();

        TimelineModel incoming = newOfflineModel();
        incoming.setDuration(55f);
        Path archive = tempDir.resolve("t19.director");
        assertTrue(DirectorProjectArchive.saveArchive(archive, incoming, incoming.getViewportState(), new ContainerManager()).success());

        ProjectLoadTransaction.CommitHooks failWrite = new ProjectLoadTransaction.CommitHooks() {
            @Override
            public void beforeTimelineDiskWrite(Path target) throws IOException {
                throw new IOException("Write error");
            }
        };

        var res = DirectorProjectArchive.loadArchive(archive, live, live.getViewportState(), new ContainerManager(),
                WORLD_A, directorDir, () -> autoSave.clearDirty(),
                DirectorProjectArchive.ArchiveLimits.DEFAULT, failWrite);
        assertFalse(res.success());
        assertTrue(autoSave.isDirty(), "Failed switch + rollback must preserve original dirty state");
        assertEquals(22f, live.getDuration(), 1e-4f);
    }

    @Test
    void r2T20_copiedWorldInheritsPersistentIdentityButIsolatesRuntimeSession() throws Exception {
        Path origWorld = tempDir.resolve("WorldOrig");
        Files.createDirectories(origWorld);
        String idOrig = ProjectWorldBinding.loadOrCreatePersistentIdentity(origWorld);

        // Full folder copy of world save (user backup workflow)
        Path copiedWorld = tempDir.resolve("WorldCopy");
        Files.createDirectories(copiedWorld.resolve("director"));
        Files.copy(
                origWorld.resolve("director").resolve("world_identity.id"),
                copiedWorld.resolve("director").resolve("world_identity.id"));
        String idCopy = ProjectWorldBinding.loadOrCreatePersistentIdentity(copiedWorld);
        assertEquals(idOrig, idCopy, "Copied world inherits source world lineage identity");

        // Runtime session token rotates on world switch / cache clear -> sessions are isolated!
        ProjectWorldBinding.overrideForTesting(null);
        String token1 = ProjectWorldBinding.currentSessionToken();
        WorldIdentifier.clearCache();
        String token2 = ProjectWorldBinding.currentSessionToken();
        assertNotEquals(token1, token2, "Runtime session token must rotate on world switch/disconnect");
    }

    @Test
    void r2T21_postCommitNotificationExceptionDoesNotRollBackCommittedProject() throws Exception {
        Path directorDir = tempDir.resolve("t21_notify").resolve("director");
        Files.createDirectories(directorDir);
        Path timelineFile = directorDir.resolve("timeline_model.json");

        TimelineModel live = newOfflineModel();
        live.setDuration(10f);
        assertTrue(TimelineModelPersistence.saveToFile(live, live.getViewportState(), timelineFile));

        TimelineModel incoming = newOfflineModel();
        incoming.setDuration(77f);
        Path archive = tempDir.resolve("t21_inc.director");
        assertTrue(DirectorProjectArchive.saveArchive(archive, incoming, incoming.getViewportState(), new ContainerManager()).success());

        var res = DirectorProjectArchive.loadArchive(archive, live, live.getViewportState(), new ContainerManager(),
                WORLD_A, directorDir, () -> { throw new IllegalStateException("UI cleanup boom"); },
                DirectorProjectArchive.ArchiveLimits.DEFAULT, ProjectLoadTransaction.CommitHooks.NOOP);
        assertTrue(res.success(), "Non-critical UI callback exception after commit must NOT roll back committed project");
        assertEquals(77f, live.getDuration(), 1e-4f);
        assertFalse(ProjectLoadTransaction.isTransactionActive(), "Transaction lock must be released");
    }

    @Test
    void r2T22_criticalAudioRuntimeFailureDuringRollbackReportsIncompleteRollbackAndLocksWrites() throws Exception {
        Path directorDir = tempDir.resolve("t22_rb_audio").resolve("director");
        Files.createDirectories(directorDir);
        Path timelineFile = directorDir.resolve("timeline_model.json");

        TimelineModel live = newOfflineModel();
        live.setDuration(18f);
        assertTrue(TimelineModelPersistence.saveToFile(live, live.getViewportState(), timelineFile));

        // Audio hook throws EVERY time (both during commit AND during rollback!)
        live.setAudioLoadHook(new TimelineAudioLoadHook() {
            private boolean suppress;
            @Override public boolean isSuppressAutoCreate() { return suppress; }
            @Override public void setSuppressAutoCreate(boolean s) { this.suppress = s; }
            @Override public void setTimelineModel(TimelineModel model) {
                throw new IllegalStateException("Persistent audio runtime failure");
            }
        });

        TimelineModel incoming = newOfflineModel();
        incoming.setDuration(60f);
        Path archive = tempDir.resolve("t22_inc.director");
        assertTrue(DirectorProjectArchive.saveArchive(archive, incoming, incoming.getViewportState(), new ContainerManager()).success());

        var res = DirectorProjectArchive.loadArchive(archive, live, live.getViewportState(), new ContainerManager(),
                WORLD_A, directorDir, null, DirectorProjectArchive.ArchiveLimits.DEFAULT,
                ProjectLoadTransaction.CommitHooks.NOOP);
        assertFalse(res.success());
        assertTrue(res.errorMessage().contains("回滚不完整"),
                "Critical audio hook failure during rollback must explicitly report incomplete rollback");
        assertTrue(TimelineModelPersistence.isSaveGuardBlocked(timelineFile),
                "Incomplete rollback must lock SAVE_GUARD");
        assertFalse(ProjectLoadTransaction.isTransactionActive(), "Transaction lock must always be released");

        TimelineModelPersistence.clearSaveGuard(timelineFile);
        ContainerPersistence.setTransactionRecoveryBlocked(directorDir.resolve("containers.dat"), false);
    }
}
