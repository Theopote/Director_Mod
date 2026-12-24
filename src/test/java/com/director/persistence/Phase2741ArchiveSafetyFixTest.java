package com.director.persistence;

import com.director.core.DirectorServices;
import com.director.core.container.Container;
import com.director.core.container.ContainerManager;
import com.director.core.container.ContainerType;
import com.director.core.container.persistence.ContainerPersistence;
import com.director.timeline.audio.TimelineAudioLoadHook;
import com.director.timeline.model.TimelineClip;
import com.director.timeline.model.TimelineModel;
import com.director.timeline.model.TimelineTrack;
import com.director.timeline.model.TimelineViewportState;
import com.director.timeline.model.TrackType;
import com.director.timeline.model.audio.AudioEvent;
import com.director.timeline.model.audio.AudioTrack;
import com.director.timeline.persistence.TimelineModelPersistence;
import com.director.ui.timeline.audio.TimelineAudioService;
import com.director.ui.timeline.state.AutoSaveManager;
import com.director.util.WorldIdentifier;
import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import net.minecraft.nbt.NbtCompound;
import net.minecraft.nbt.NbtIo;
import net.minecraft.nbt.NbtList;
import net.minecraft.registry.RegistryKey;
import net.minecraft.registry.RegistryKeys;
import net.minecraft.util.Identifier;
import net.minecraft.util.Uuids;
import net.minecraft.util.math.BlockPos;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Phase 2.7.4.1-A-R1 定点修复回归测试（R1-T01 ~ R1-T36 核心持久化、事务、故障注入、安全边界）。
 */
class Phase2741ArchiveSafetyFixTest {

    private static final Gson GSON = new GsonBuilder().create();
    private static final ProjectWorldBinding.Binding WORLD_A_OW = ProjectWorldBinding.Binding.reliable(
            "world-uuid:10000000-0000-0000-0000-000000000001", "minecraft:overworld", "WorldA", "sess-a1");
    private static final ProjectWorldBinding.Binding WORLD_B_OW = ProjectWorldBinding.Binding.reliable(
            "world-uuid:20000000-0000-0000-0000-000000000002", "minecraft:overworld", "WorldB", "sess-b1");
    private static final ProjectWorldBinding.Binding WORLD_A_NETHER = ProjectWorldBinding.Binding.reliable(
            "world-uuid:10000000-0000-0000-0000-000000000001", "minecraft:the_nether", "WorldA", "sess-a2");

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
        TimelineAudioService.getInstance().setTimelineModel(null);
    }

    private TimelineModel newOfflineModel() {
        TimelineModel m = new TimelineModel(new TimelineViewportState(), false);
        m.setSuppressPersistenceWrites(true);
        return m;
    }

    private byte[] serializeTimeline(TimelineModel m) {
        return GSON.toJson(TimelineModelPersistence.toDTO(m, m.getViewportState())).getBytes(StandardCharsets.UTF_8);
    }

    private DirectorProjectArchive.Manifest manifestFor(ProjectWorldBinding.Binding b, int tracks, int containers) {
        var m = new DirectorProjectArchive.Manifest();
        m.formatVersion = DirectorProjectArchive.FORMAT_VERSION;
        m.worldIdentity = b.worldIdentity();
        m.dimensionKey = b.dimensionKey();
        m.worldDisplayName = b.displayName();
        m.timelineSchemaVersion = TimelineModelPersistence.CURRENT_SCHEMA_VERSION;
        m.hasContainers = containers > 0;
        m.containerCount = containers;
        m.trackCount = tracks;
        return m;
    }

    private void writeZip(Path target, List<ZipPart> parts) throws IOException {
        try (ZipOutputStream zos = new ZipOutputStream(Files.newOutputStream(target))) {
            for (ZipPart p : parts) {
                zos.putNextEntry(new ZipEntry(p.name()));
                zos.write(p.bytes());
                zos.closeEntry();
            }
        }
    }

    private record ZipPart(String name, byte[] bytes) {}

    // ==================== R1-T01 ~ R1-T05: 世界身份、维度、重命名与不可靠环境 ====================

    @Test
    void r1T01_sameWorldSameDimensionAndRenamePreservesPersistentWorldIdentity() throws Exception {
        Path worldDir = tempDir.resolve("MyOriginalWorld");
        Files.createDirectories(worldDir);
        String id1 = ProjectWorldBinding.loadOrCreatePersistentIdentity(worldDir);
        assertFalse(ProjectWorldBinding.isInvalidIdentity(id1));

        // Simulate renaming world save folder -> persistent identity survives!
        Path renamedWorldDir = tempDir.resolve("MyRenamedWorld");
        Files.move(worldDir, renamedWorldDir);
        String id2 = ProjectWorldBinding.loadOrCreatePersistentIdentity(renamedWorldDir);
        assertEquals(id1, id2, "World folder rename must preserve persistent worldIdentity");
    }

    @Test
    void r1T02_r1T03_crossWorldAndContainerSpatialDimensionMismatchRejectedPreCommit() {
        ContainerManager srcCm = new ContainerManager();
        Container netherBox = new Container("NetherBox", ContainerType.GENERAL);
        netherBox.setLevelKey(RegistryKey.of(RegistryKeys.WORLD, Identifier.of("minecraft:the_nether")));
        netherBox.addBlocks(List.of(new BlockPos(1, 64, 1)));
        srcCm.addContainer(netherBox);

        TimelineModel src = newOfflineModel();
        src.setDuration(40f);
        Path archive = tempDir.resolve("spatial_dim_mismatch.director");
        // Saved under Overworld binding, but container itself is bound to Nether!
        assertTrue(DirectorProjectArchive.saveArchive(archive, src, src.getViewportState(), srcCm, WORLD_A_OW,
                DirectorProjectArchive.ArchiveLimits.DEFAULT).success());

        TimelineModel live = newOfflineModel();
        live.setDuration(10f);
        ContainerManager liveCm = new ContainerManager();
        var res = DirectorProjectArchive.loadArchive(archive, live, live.getViewportState(), liveCm,
                WORLD_A_OW, null, null, DirectorProjectArchive.ArchiveLimits.DEFAULT,
                ProjectLoadTransaction.CommitHooks.NOOP);
        assertFalse(res.success(), "Container spatial dimension mismatch must be rejected even if top-level matches");
        assertEquals(10f, live.getDuration(), 1e-4f);
    }

    @Test
    void r1T04_unreliableWorldIdentityAndLegacyV1WithoutBindingRejected() throws Exception {
        var unreliableMp = ProjectWorldBinding.Binding.unreliable("Multiplayer", "sess-mp", "Multiplayer unsupported");
        TimelineModel src = newOfflineModel();
        Path target = tempDir.resolve("mp.director");
        assertFalse(DirectorProjectArchive.saveArchive(target, src, src.getViewportState(), new ContainerManager(),
                unreliableMp, DirectorProjectArchive.ArchiveLimits.DEFAULT).success());

        // Legacy Format v1 archive without worldIdentity/dimensionKey must be rejected (never auto-bound)
        Path legacyV1 = tempDir.resolve("legacy_v1.director");
        writeZip(legacyV1, List.of(
                new ZipPart(DirectorProjectArchive.ENTRY_MANIFEST,
                        "{\"formatVersion\":1,\"worldId\":\"old_world\",\"timelineSchemaVersion\":2,\"hasContainers\":false,\"containerCount\":0,\"trackCount\":0}"
                                .getBytes(StandardCharsets.UTF_8)),
                new ZipPart(DirectorProjectArchive.ENTRY_TIMELINE, serializeTimeline(src))
        ));
        var resV1 = DirectorProjectArchive.loadArchive(legacyV1, newOfflineModel(), new TimelineViewportState(), new ContainerManager());
        assertFalse(resV1.success(), "Legacy Format v1 without trusted worldIdentity/dimensionKey must be rejected");
        assertTrue(resV1.errorMessage().contains("v1"));

        // Placeholder identities rejected
        assertTrue(ProjectWorldBinding.isInvalidIdentity("default"));
        assertTrue(ProjectWorldBinding.isInvalidIdentity("minecraft_overworld"));
    }

    // ==================== R1-T06 ~ R1-T09: 空容器替换、持久化重载、独立 JSON 与悬空引用 ====================

    @Test
    void r1T06_r1T07_emptyContainerArchiveReplacesMemoryAndPersistsEmptyDiskSoReloadDoesNotResurrect() throws Exception {
        Path worldDir = tempDir.resolve("world_empty_persist");
        Path directorDir = worldDir.resolve("director");
        Files.createDirectories(directorDir);
        WorldIdentifier.overrideWorldSavePathForTesting(worldDir);

        // Save non-empty containers to world disk first
        ContainerManager liveCm = new ContainerManager();
        Container oldBox = new Container("OldWorldBox", ContainerType.GENERAL);
        oldBox.addBlocks(List.of(new BlockPos(5, 64, 5)));
        liveCm.addContainer(oldBox);
        assertTrue(ContainerPersistence.saveForCurrentWorld(liveCm));

        // Create empty-container archive (explicitly clear so constructor world autoload doesn't populate it)
        ContainerManager emptyCm = new ContainerManager();
        emptyCm.clear();
        TimelineModel emptySrc = newOfflineModel();
        emptySrc.setDuration(35f);
        Path emptyArchive = tempDir.resolve("empty_containers.director");
        var savedEmpty = DirectorProjectArchive.saveArchive(emptyArchive, emptySrc, emptySrc.getViewportState(), emptyCm);
        assertTrue(savedEmpty.success());
        assertEquals(0, savedEmpty.containerCount());

        // Load empty archive with worldDirectorDir -> must clear memory AND overwrite containers.dat on disk!
        TimelineModel liveModel = newOfflineModel();
        var load = DirectorProjectArchive.loadArchive(emptyArchive, liveModel, liveModel.getViewportState(),
                liveCm, WORLD_A_OW, directorDir, null, DirectorProjectArchive.ArchiveLimits.DEFAULT,
                ProjectLoadTransaction.CommitHooks.NOOP);
        assertTrue(load.success(), () -> "Load failed: " + load.errorMessage());
        assertEquals(0, liveCm.getContainerCount());

        // Simulate re-entering Minecraft world: reload containers.dat from disk -> MUST remain 0!
        ContainerManager reloadedCm = new ContainerManager();
        ContainerPersistence.loadForCurrentWorld(reloadedCm);
        assertEquals(0, reloadedCm.getContainerCount(),
                "Re-entering world after loading empty-container archive must NOT resurrect old containers");
    }

    @Test
    void r1T08_r1T09_standaloneJsonPreservesValidContainersAndRejectsDanglingReferences() throws Exception {
        ContainerManager liveCm = new ContainerManager();
        Container validBox = new Container("ValidBox", ContainerType.GENERAL);
        liveCm.addContainer(validBox);

        // 1) Standalone JSON referencing validBox -> succeeds and keeps liveCm intact
        TimelineModel validSrc = newOfflineModel();
        validSrc.setDuration(44f);
        TimelineTrack t = new TimelineTrack("Build", TrackType.CONTAINER);
        TimelineClip c = new TimelineClip("ValidBox", 0f, 5f, 0xFF4488CC);
        c.bindToContainer(validBox.getId(), validBox.getName());
        t.addClip(c);
        validSrc.addTrack(t);
        Path validJson = tempDir.resolve("valid_standalone.json");
        assertTrue(TimelineModelPersistence.saveToFile(validSrc, validSrc.getViewportState(), validJson));

        TimelineModel live = newOfflineModel();
        var rOk = DirectorProjectArchive.loadArchive(validJson, live, live.getViewportState(), liveCm);
        assertTrue(rOk.success());
        assertTrue(rOk.standaloneJson());
        assertEquals(1, liveCm.getContainerCount());

        // 2) Standalone JSON referencing missing container -> rejected!
        TimelineModel badSrc = newOfflineModel();
        TimelineTrack t2 = new TimelineTrack("Build", TrackType.CONTAINER);
        TimelineClip c2 = new TimelineClip("Ghost", 0f, 5f, 0xFF4488CC);
        c2.bindToContainer(UUID.randomUUID(), "Ghost");
        t2.addClip(c2);
        badSrc.addTrack(t2);
        Path badJson = tempDir.resolve("dangling_standalone.json");
        assertTrue(TimelineModelPersistence.saveToFile(badSrc, badSrc.getViewportState(), badJson));

        var rBad = DirectorProjectArchive.loadArchive(badJson, live, live.getViewportState(), liveCm);
        assertFalse(rBad.success(), "Standalone JSON with dangling container reference must be rejected");
        assertEquals(44f, live.getDuration(), 1e-4f);
    }

    // ==================== R1-T10: 暂存阶段零全局副作用 ====================

    @Test
    void r1T10_stagingDecodeHasZeroGlobalSideEffects() {
        TimelineModel src = newOfflineModel();
        src.setDuration(77f);
        src.addTrack(new TimelineTrack("Cam", TrackType.CAMERA));
        var dto = TimelineModelPersistence.toDTO(src, src.getViewportState());

        long focusSessionBefore = com.director.client.focus.WorldFocusService.getInstance().currentSessionEpoch();
        TimelineModel staged = TimelineModelPersistence.decodeToStagingStrict(dto);
        long focusSessionAfter = com.director.client.focus.WorldFocusService.getInstance().currentSessionEpoch();

        assertEquals(77f, staged.getDuration(), 1e-4f);
        assertEquals(focusSessionBefore, focusSessionAfter,
                "decodeToStagingStrict must NOT trigger WorldFocusService.onProjectSwitched()");
    }

    // ==================== R1-T11 ~ R1-T18: 协调事务故障注入、跨文件回滚与崩溃恢复 ====================

    @Test
    void r1T11_r1T12_r1T14_r1T15_r1T16_faultInjectionRollsBackBothMemoryAndBothDiskFiles() throws Exception {
        Path directorDir = tempDir.resolve("tx_world").resolve("director");
        Files.createDirectories(directorDir);
        Path timelineFile = directorDir.resolve("timeline_model.json");
        Path containersFile = directorDir.resolve("containers.dat");

        // Prepare original workspace (memory + disk)
        TimelineModel live = newOfflineModel();
        live.setDuration(20f);
        live.addTrack(new TimelineTrack("OldCam", TrackType.CAMERA));
        ContainerManager liveCm = new ContainerManager();
        Container oldBox = new Container("OldBox", ContainerType.GENERAL);
        oldBox.addBlocks(List.of(new BlockPos(0, 64, 0)));
        liveCm.addContainer(oldBox);
        assertTrue(TimelineModelPersistence.saveToFile(live, live.getViewportState(), timelineFile));
        ContainerPersistence.saveToFile(liveCm, containersFile);
        byte[] origTimelineBytes = Files.readAllBytes(timelineFile);
        byte[] origContainerBytes = Files.readAllBytes(containersFile);

        // Prepare valid incoming archive
        TimelineModel incoming = newOfflineModel();
        incoming.setDuration(80f);
        incoming.addTrack(new TimelineTrack("NewCam", TrackType.CAMERA));
        ContainerManager incCm = new ContainerManager();
        Container newBox = new Container("NewBox", ContainerType.GENERAL);
        newBox.addBlocks(List.of(new BlockPos(9, 64, 9)));
        incCm.addContainer(newBox);
        Path archive = tempDir.resolve("incoming_tx.director");
        assertTrue(DirectorProjectArchive.saveArchive(archive, incoming, incoming.getViewportState(), incCm).success());

        // Inject failure on SECOND disk file write (timeline_model.json already written, containers.dat write throws!)
        ProjectLoadTransaction.CommitHooks failOnSecondFile = new ProjectLoadTransaction.CommitHooks() {
            @Override
            public void beforeContainerDiskWrite(Path target) throws IOException {
                throw new IOException("Simulated disk full on containers.dat");
            }
        };

        var res = DirectorProjectArchive.loadArchive(archive, live, live.getViewportState(), liveCm,
                WORLD_A_OW, directorDir, null, DirectorProjectArchive.ArchiveLimits.DEFAULT, failOnSecondFile);
        assertFalse(res.success(), "Second-file failure must fail transaction");

        // Verify BOTH memory and BOTH disk files rolled back!
        assertEquals(20f, live.getDuration(), 1e-4f);
        assertEquals("OldCam", live.getTracks().getFirst().getName());
        assertNotNull(liveCm.getContainer(oldBox.getId()));
        assertNull(liveCm.getContainer(newBox.getId()));
        assertArrayEquals(origTimelineBytes, Files.readAllBytes(timelineFile), "timeline_model.json must roll back");
        assertArrayEquals(origContainerBytes, Files.readAllBytes(containersFile), "containers.dat must roll back");
        assertFalse(Files.exists(directorDir.resolve(ProjectLoadTransaction.TX_DIR_NAME).resolve(ProjectLoadTransaction.TX_JOURNAL_NAME)));
    }

    @Test
    void r1T17_incompleteTransactionJournalRecoveredOnRestart() throws Exception {
        Path directorDir = tempDir.resolve("crash_world").resolve("director");
        Path txDir = directorDir.resolve(ProjectLoadTransaction.TX_DIR_NAME);
        Files.createDirectories(txDir);

        Path timelineFile = directorDir.resolve("timeline_model.json");
        Path containersFile = directorDir.resolve("containers.dat");
        Path timelineBak = txDir.resolve(ProjectLoadTransaction.TX_TIMELINE_BAK);
        Path containersBak = txDir.resolve(ProjectLoadTransaction.TX_CONTAINERS_BAK);
        Path journalFile = txDir.resolve(ProjectLoadTransaction.TX_JOURNAL_NAME);

        // Simulate crash mid-commit: disk has half-written new timeline, .tx has backups + IN_PROGRESS journal
        byte[] goodOldTimeline = "{\"schemaVersion\":2,\"duration\":25.0,\"tracks\":[]}".getBytes(StandardCharsets.UTF_8);
        byte[] goodOldContainers = "old-containers-backup".getBytes(StandardCharsets.UTF_8);
        Files.write(timelineFile, "{\"schemaVersion\":2,\"duration\":99.0,\"tracks\":[]}".getBytes(StandardCharsets.UTF_8));
        Files.write(containersFile, "half-written-containers".getBytes(StandardCharsets.UTF_8));
        Files.write(timelineBak, goodOldTimeline);
        Files.write(containersBak, goodOldContainers);

        var journal = new ProjectLoadTransaction.TransactionJournal();
        journal.schemaVersion = ProjectLoadTransaction.JOURNAL_SCHEMA_VERSION_V2;
        journal.status = ProjectLoadTransaction.STATUS_IN_PROGRESS;
        journal.timelineExisted = true;
        journal.containersExisted = true;
        journal.replaceContainers = true;
        journal.replaceActorPaths = false;
        journal.actorPathsExisted = false;
        journal.timelineBackupLength = (long) goodOldTimeline.length;
        journal.timelineBackupSha256 = sha256(goodOldTimeline);
        journal.containersBackupLength = (long) goodOldContainers.length;
        journal.containersBackupSha256 = sha256(goodOldContainers);
        Files.writeString(journalFile, GSON.toJson(journal), StandardCharsets.UTF_8);

        assertEquals(ProjectLoadTransaction.RecoveryOutcome.RECOVERED,
                ProjectLoadTransaction.recoverIncompleteTransaction(directorDir));
        assertArrayEquals(goodOldTimeline, Files.readAllBytes(timelineFile));
        assertArrayEquals(goodOldContainers, Files.readAllBytes(containersFile));
        assertFalse(Files.exists(journalFile), "Journal must be cleaned up after successful recovery");
    }

    private static String sha256(byte[] bytes) throws Exception {
        byte[] d = java.security.MessageDigest.getInstance("SHA-256").digest(bytes);
        return java.util.HexFormat.of().formatHex(d);
    }

    @Test
    void r1T18_rollbackFailurePreservesBackupsAndLocksSaveGuard() throws Exception {
        Path directorDir = tempDir.resolve("rollback_fail_world").resolve("director");
        Files.createDirectories(directorDir);
        Path timelineFile = directorDir.resolve("timeline_model.json");

        TimelineModel live = newOfflineModel();
        live.setDuration(20f);
        assertTrue(TimelineModelPersistence.saveToFile(live, live.getViewportState(), timelineFile));

        TimelineModel incoming = newOfflineModel();
        incoming.setDuration(55f);
        Path archive = tempDir.resolve("inc_rb_fail.director");
        assertTrue(DirectorProjectArchive.saveArchive(archive, incoming, incoming.getViewportState(), new ContainerManager()).success());

        ProjectLoadTransaction.CommitHooks failBoth = new ProjectLoadTransaction.CommitHooks() {
            @Override
            public void beforeTimelineDiskWrite(Path target) throws IOException {
                throw new IOException("Primary write failure");
            }
            @Override
            public void beforeRollbackDiskRestore() throws IOException {
                throw new IOException("Rollback disk restore failure");
            }
        };

        var res = DirectorProjectArchive.loadArchive(archive, live, live.getViewportState(), new ContainerManager(),
                WORLD_A_OW, directorDir, null, DirectorProjectArchive.ArchiveLimits.DEFAULT, failBoth);
        assertFalse(res.success());
        assertTrue(TimelineModelPersistence.isSaveGuardBlocked(timelineFile),
                "Rollback failure must lock SAVE_GUARD on timeline_model.json");
        assertTrue(Files.isRegularFile(directorDir.resolve(ProjectLoadTransaction.TX_DIR_NAME).resolve(ProjectLoadTransaction.TX_JOURNAL_NAME)),
                "Rollback failure must preserve transaction journal & backups");
        TimelineModelPersistence.clearSaveGuard(timelineFile);
    }

    // ==================== R1-T19 ~ R1-T20: SAVE_GUARD / dirty 保留与合法新工程切换 ====================

    @Test
    void r1T20_validNewProjectSwitchClearsOldRecoveryContextAndSaveGuard() throws Exception {
        Path directorDir = tempDir.resolve("recovery_switch").resolve("director");
        Files.createDirectories(directorDir);
        Path timelineFile = directorDir.resolve("timeline_model.json");
        Files.writeString(timelineFile, "{\"schemaVersion\":2,\"tracks\":[]}", StandardCharsets.UTF_8);

        TimelineModel live = newOfflineModel();
        live.markRecoveredPartialLoad(timelineFile);
        TimelineModelPersistence.setSaveGuardBlocked(timelineFile, true);

        TimelineModel clean = newOfflineModel();
        clean.setDuration(61f);
        Path archive = tempDir.resolve("clean_switch.director");
        assertTrue(DirectorProjectArchive.saveArchive(archive, clean, clean.getViewportState(), new ContainerManager()).success());

        var res = DirectorProjectArchive.loadArchive(archive, live, live.getViewportState(), new ContainerManager(),
                WORLD_A_OW, directorDir, null, DirectorProjectArchive.ArchiveLimits.DEFAULT,
                ProjectLoadTransaction.CommitHooks.NOOP);
        assertTrue(res.success(), () -> "Load failed: " + res.errorMessage());
        assertFalse(live.isRecoveredPartialLoad(), "Authorized switch to valid archive must clear old partial recovery flag");
        assertFalse(TimelineModelPersistence.isSaveGuardBlocked(timelineFile), "Authorized switch must lift SAVE_GUARD after commit");
    }

    // ==================== R1-T28 ~ R1-T31: 非法容器层级/重复ID、容量对称、未知演员片段 ====================

    @Test
    void r1T28_duplicateContainerIdAndCyclicHierarchyRejectedInArchive() throws Exception {
        UUID dupId = UUID.randomUUID();
        NbtCompound c1 = new NbtCompound();
        c1.putIntArray("id", Uuids.toIntArray(dupId));
        c1.putString("name", "A");
        c1.putString("type", "GENERAL");
        NbtCompound c2 = new NbtCompound();
        c2.putIntArray("id", Uuids.toIntArray(dupId));
        c2.putString("name", "B");
        c2.putString("type", "GENERAL");
        NbtList list = new NbtList();
        list.add(c1);
        list.add(c2);
        NbtCompound root = new NbtCompound();
        root.putInt("schemaVersion", 1);
        root.put("containers", list);
        ByteArrayOutputStream baos = new ByteArrayOutputStream();
        NbtIo.writeCompressed(root, baos);

        TimelineModel empty = newOfflineModel();
        Path dupContainerArchive = tempDir.resolve("dup_cid.director");
        writeZip(dupContainerArchive, List.of(
                new ZipPart(DirectorProjectArchive.ENTRY_MANIFEST,
                        GSON.toJson(manifestFor(WORLD_A_OW, 0, 2)).getBytes(StandardCharsets.UTF_8)),
                new ZipPart(DirectorProjectArchive.ENTRY_TIMELINE, serializeTimeline(empty)),
                new ZipPart(DirectorProjectArchive.ENTRY_CONTAINERS, baos.toByteArray())
        ));
        assertFalse(DirectorProjectArchive.loadArchive(dupContainerArchive, newOfflineModel(),
                new TimelineViewportState(), new ContainerManager()).success(),
                "Duplicate container ID in archive must be rejected");

        // Cyclic parent hierarchy: A -> B -> A
        UUID idA = UUID.randomUUID();
        UUID idB = UUID.randomUUID();
        NbtCompound na = new NbtCompound();
        na.putIntArray("id", Uuids.toIntArray(idA));
        na.putIntArray("parent", Uuids.toIntArray(idB));
        na.putString("name", "CycleA");
        na.putString("type", "GENERAL");
        NbtCompound nb = new NbtCompound();
        nb.putIntArray("id", Uuids.toIntArray(idB));
        nb.putIntArray("parent", Uuids.toIntArray(idA));
        nb.putString("name", "CycleB");
        nb.putString("type", "GENERAL");
        NbtList cycList = new NbtList();
        cycList.add(na);
        cycList.add(nb);
        NbtCompound cycRoot = new NbtCompound();
        cycRoot.putInt("schemaVersion", 1);
        cycRoot.put("containers", cycList);
        ByteArrayOutputStream cycOut = new ByteArrayOutputStream();
        NbtIo.writeCompressed(cycRoot, cycOut);

        Path cycArchive = tempDir.resolve("cycle_cid.director");
        writeZip(cycArchive, List.of(
                new ZipPart(DirectorProjectArchive.ENTRY_MANIFEST,
                        GSON.toJson(manifestFor(WORLD_A_OW, 0, 2)).getBytes(StandardCharsets.UTF_8)),
                new ZipPart(DirectorProjectArchive.ENTRY_TIMELINE, serializeTimeline(empty)),
                new ZipPart(DirectorProjectArchive.ENTRY_CONTAINERS, cycOut.toByteArray())
        ));
        assertFalse(DirectorProjectArchive.loadArchive(cycArchive, newOfflineModel(),
                new TimelineViewportState(), new ContainerManager()).success(),
                "Cyclic container hierarchy in archive must be rejected");
    }

    @Test
    void r1T29_r1T30_smallBudgetSaveLoadSymmetryAndTotalUncompressedCap() {
        // Injectable small budget: containers > 128 bytes rejected symmetrically on save!
        ContainerManager srcCm = new ContainerManager();
        Container box = new Container("BudgetBox", ContainerType.GENERAL);
        box.addBlocks(List.of(new BlockPos(1, 64, 1), new BlockPos(2, 64, 2)));
        srcCm.addContainer(box);
        TimelineModel src = newOfflineModel();

        var smallContainerCap = new DirectorProjectArchive.ArchiveLimits(
                4096, 65536, 32, 128 * 1024, 16, 1024 * 1024);
        var saveFail = DirectorProjectArchive.saveArchive(
                tempDir.resolve("too_big_containers.director"), src, src.getViewportState(),
                srcCm, WORLD_A_OW, smallContainerCap);
        assertFalse(saveFail.success(), "Save must enforce maxContainersBytes symmetrically with load");

        // C.2.3: DEFAULT total includes base domains + actor asset budgets
        assertEquals(
                com.director.actor.asset.project.ProjectAssetLimits.ARCHIVE_MAX_TOTAL_UNCOMPRESSED_BYTES,
                DirectorProjectArchive.DEFAULT_MAX_TOTAL_UNCOMPRESSED_BYTES);
        assertTrue(DirectorProjectArchive.DEFAULT_MAX_TOTAL_UNCOMPRESSED_BYTES
                >= (long) DirectorProjectArchive.DEFAULT_MAX_MANIFEST_BYTES
                + DirectorProjectArchive.DEFAULT_MAX_TIMELINE_BYTES
                + DirectorProjectArchive.DEFAULT_MAX_CONTAINERS_BYTES);
    }

    @Test
    void r1T31_unknownActorClipRejectedInArchive() throws Exception {
        String unknownActorTimeline = "{\"schemaVersion\":2,\"tracks\":[{\"name\":\"Actor1\",\"typeName\":\"ACTOR\","
                + "\"clips\":[],\"actorTrackPayload\":{\"displayName\":\"Actor1\",\"clips\":[{\"clipType\":\"FUTURE_MAGIC_CLIP\",\"name\":\"X\",\"startTime\":0,\"endTime\":2}]}}]}";
        Path archive = tempDir.resolve("unknown_actor_clip.director");
        writeZip(archive, List.of(
                new ZipPart(DirectorProjectArchive.ENTRY_MANIFEST,
                        GSON.toJson(manifestFor(WORLD_A_OW, 1, 0)).getBytes(StandardCharsets.UTF_8)),
                new ZipPart(DirectorProjectArchive.ENTRY_TIMELINE, unknownActorTimeline.getBytes(StandardCharsets.UTF_8))
        ));
        var res = DirectorProjectArchive.loadArchive(archive, newOfflineModel(), new TimelineViewportState(), new ContainerManager());
        assertFalse(res.success(), "Unknown actor clip must be rejected rather than silently dropped");
    }

    // ==================== R1-T32 ~ R1-T33: 成功切换清理编辑状态 vs 失败保留 ====================

    @Test
    void r1T32_r1T33_workspaceCleanupCallbackRunsOnceOnSuccessAndNeverOnFailure() {
        TimelineModel src = newOfflineModel();
        src.setDuration(50f);
        Path validArchive = tempDir.resolve("cleanup_ok.director");
        assertTrue(DirectorProjectArchive.saveArchive(validArchive, src, src.getViewportState(), new ContainerManager()).success());

        AtomicInteger cleanupCalls = new AtomicInteger(0);
        TimelineModel live = newOfflineModel();

        // Failed load (wrong world) -> cleanup MUST NOT run
        var failRes = DirectorProjectArchive.loadArchive(validArchive, live, live.getViewportState(),
                new ContainerManager(), WORLD_B_OW, null, cleanupCalls::incrementAndGet,
                DirectorProjectArchive.ArchiveLimits.DEFAULT, ProjectLoadTransaction.CommitHooks.NOOP);
        assertFalse(failRes.success());
        assertEquals(0, cleanupCalls.get(), "Failed switch must NOT clear editing state");

        // Successful load -> cleanup runs exactly ONCE
        var okRes = DirectorProjectArchive.loadArchive(validArchive, live, live.getViewportState(),
                new ContainerManager(), WORLD_A_OW, null, cleanupCalls::incrementAndGet,
                DirectorProjectArchive.ArchiveLimits.DEFAULT, ProjectLoadTransaction.CommitHooks.NOOP);
        assertTrue(okRes.success());
        assertEquals(1, cleanupCalls.get(), "Successful switch must run workspace cleanup exactly once");
    }

    @Test
    void restoreContainersToOriginalWorldStateIsIdempotentAndSafeHeadless() {
        ContainerManager cm = new ContainerManager();
        Container c = new Container("HalfBuilt", ContainerType.GENERAL);
        c.addBlocks(List.of(new BlockPos(3, 64, 3)));
        cm.addContainer(c);

        // Headless test environment has no integrated server visibility service -> returns 0 cleanly without error
        assertEquals(0, ProjectLoadTransaction.restoreContainersToOriginalWorldState(cm));
        assertEquals(0, ProjectLoadTransaction.restoreContainersToOriginalWorldState(null));
    }
}
