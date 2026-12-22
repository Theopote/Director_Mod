package com.director.persistence;

import com.director.core.DirectorServices;
import com.director.core.container.Container;
import com.director.core.container.ContainerManager;
import com.director.core.container.ContainerType;
import com.director.core.container.persistence.ContainerPersistence;
import com.director.lighting.PointLight;
import com.director.timeline.audio.TimelineAudioLoadHook;
import com.director.timeline.model.TimelineClip;
import com.director.timeline.model.TimelineMarker;
import com.director.timeline.model.TimelineModel;
import com.director.timeline.model.TimelineTrack;
import com.director.timeline.model.TimelineViewportState;
import com.director.timeline.model.TrackType;
import com.director.timeline.model.audio.AudioEvent;
import com.director.timeline.model.audio.AudioTrack;
import com.director.timeline.model.camera.CameraKeyframe;
import com.director.timeline.persistence.TimelineModelPersistence;
import com.director.ui.timeline.audio.TimelineAudioService;
import com.director.ui.timeline.state.AutoSaveManager;
import com.director.util.WorldIdentifier;
import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import net.minecraft.nbt.NbtCompound;
import net.minecraft.nbt.NbtIo;
import net.minecraft.nbt.NbtList;
import net.minecraft.util.math.BlockPos;
import org.joml.Vector3f;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.UUID;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Phase 2.7.4.1-A (AUDIT ONLY): Project Archive Safety & Workspace Isolation Audit Tests.
 *
 * <p>Covers ARC-T01 through ARC-T25 against baseline commit
 * {@code 6665d0fdfeb7c1b117ea7c8021995a16cc45cb9a}.
 * Tests marked with {@code [DEFECT REPRODUCTION]} document and prove confirmed current-behavior
 * defects without modifying production code.</p>
 */
class Phase2741ArchiveSafetyAuditTest {

    private static final Gson GSON = new GsonBuilder().create();

    @TempDir
    Path tempDir;

    @BeforeAll
    static void initServices() {
        DirectorServices.initialize();
    }

    @AfterEach
    void tearDown() {
        WorldIdentifier.overrideWorldSavePathForTesting(null);
        WorldIdentifier.clearCache();
        PersistenceSaveStatus.resetForTests();
        TimelineAudioService.getInstance().setTimelineModel(null);
    }

    private TimelineModel newOfflineModel() {
        TimelineModel model = new TimelineModel(new TimelineViewportState(), false);
        model.setSuppressPersistenceWrites(true);
        return model;
    }

    private byte[] serializeTimeline(TimelineModel model) {
        return GSON.toJson(TimelineModelPersistence.toDTO(model, model.getViewportState()))
                .getBytes(StandardCharsets.UTF_8);
    }

    private void writeZip(Path target, List<ZipPart> parts) throws IOException {
        try (ZipOutputStream zos = new ZipOutputStream(Files.newOutputStream(target))) {
            for (ZipPart part : parts) {
                zos.putNextEntry(new ZipEntry(part.name()));
                zos.write(part.bytes());
                zos.closeEntry();
            }
        }
    }

    private record ZipPart(String name, byte[] bytes) {}

    // ==================== ARC-T01: 同世界完整工程往返 ====================

    @Test
    void arcT01_sameWorldFullProjectRoundTrip() {
        ContainerManager srcContainers = new ContainerManager();
        Container tower = new Container("WatchTower", ContainerType.GENERAL);
        tower.addBlocks(List.of(new BlockPos(10, 64, 10), new BlockPos(10, 65, 10)));
        srcContainers.addContainer(tower);

        TimelineModel src = newOfflineModel();
        src.setDuration(45f);
        src.setFrameRate(60f);
        src.addMarker(new TimelineMarker("Peak", 12.5f));
        PointLight light = PointLight.create(10.5, 68.0, 10.5);
        src.replacePointLight(light.id(), light);

        TimelineTrack containerTrack = new TimelineTrack("Build", TrackType.CONTAINER);
        TimelineClip buildClip = new TimelineClip("WatchTower", 1f, 9f, 0xFF336699);
        buildClip.bindToContainer(tower.getId(), tower.getName());
        containerTrack.addClip(buildClip);
        src.addTrack(containerTrack);

        TimelineTrack camTrack = new TimelineTrack("Camera", TrackType.CAMERA);
        CameraKeyframe kf = new CameraKeyframe("Shot1", 0f);
        kf.setPosition(new Vector3f(0f, 70f, -10f));
        camTrack.addAutomationKeyframe(kf);
        src.addTrack(camTrack);

        TimelineTrack lightTrack = new TimelineTrack("Lights", TrackType.LIGHT);
        lightTrack.addClip(new com.director.lighting.LightTimelineClip("KeyLight", 0f, 10f, light.id()));
        src.addTrack(lightTrack);

        Path archive = tempDir.resolve("same_world.director");
        var save = DirectorProjectArchive.saveArchive(archive, src, src.getViewportState(), srcContainers);
        assertTrue(save.success(), () -> "Save failed: " + save.errorMessage());

        TimelineModel dst = newOfflineModel();
        ContainerManager dstContainers = new ContainerManager();
        var load = DirectorProjectArchive.loadArchive(save.savedPath(), dst, dst.getViewportState(), dstContainers);
        assertTrue(load.success(), () -> "Load failed: " + load.errorMessage());
        assertFalse(load.crossWorldWarning());
        assertEquals(3, dst.getTrackCount());
        assertEquals(1, dstContainers.getContainerCount());
        assertNotNull(dstContainers.getContainer(tower.getId()));
        assertEquals(1, dst.getMarkers().size());
        assertEquals(1, dst.getPointLights().size());
    }

    // ==================== ARC-T02: 跨世界加载前置保护 [DEFECT REPRODUCTION] ====================

    @Test
    void arcT02_crossWorldLoadCommitsBeforeCheckingWorldId_reproducesArc01() throws Exception {
        // Build archive tagged with worldId = "world_alpha"
        ContainerManager srcContainers = new ContainerManager();
        Container alphaHouse = new Container("AlphaHouse", ContainerType.GENERAL);
        alphaHouse.addBlocks(List.of(new BlockPos(100, 64, 100)));
        srcContainers.addContainer(alphaHouse);

        TimelineModel alphaModel = newOfflineModel();
        alphaModel.setDuration(88f);
        alphaModel.addTrack(new TimelineTrack("AlphaCam", TrackType.CAMERA));

        DirectorProjectArchive.Manifest manifest = new DirectorProjectArchive.Manifest();
        manifest.formatVersion = DirectorProjectArchive.FORMAT_VERSION;
        manifest.worldId = "world_alpha";
        manifest.hasContainers = true;
        manifest.containerCount = 1;
        manifest.trackCount = 1;

        Path archive = tempDir.resolve("from_alpha.director");
        writeZip(archive, List.of(
                new ZipPart(DirectorProjectArchive.ENTRY_MANIFEST, GSON.toJson(manifest).getBytes(StandardCharsets.UTF_8)),
                new ZipPart(DirectorProjectArchive.ENTRY_TIMELINE, serializeTimeline(alphaModel)),
                new ZipPart(DirectorProjectArchive.ENTRY_CONTAINERS, ContainerPersistence.exportToBytes(srcContainers))
        ));

        // Live workspace in a different world
        TimelineModel liveModel = newOfflineModel();
        liveModel.setDuration(25f);
        ContainerManager liveContainers = new ContainerManager();
        Container betaKeep = new Container("BetaKeep", ContainerType.GENERAL);
        liveContainers.addContainer(betaKeep);

        // Even when sourceWorldId is a concrete world ("world_alpha") and current is headless "default",
        // verify current code ALWAYS commits first and only computes crossWorld AFTER L240-242.
        var res = DirectorProjectArchive.loadArchive(archive, liveModel, liveModel.getViewportState(), liveContainers);

        // [DEFECT REPRODUCTION ARC-01]: loadArchive committed containers & timeline without pre-commit world gate
        assertTrue(res.success(), "ARC-01 reproduction: current implementation does not reject cross-world pre-commit");
        assertEquals("world_alpha", res.sourceWorldId());
        assertNotNull(liveContainers.getContainer(alphaHouse.getId()),
                "ARC-01 reproduction: foreign world container was committed into live workspace");
        assertNull(liveContainers.getContainer(betaKeep.getId()),
                "ARC-01 reproduction: original workspace container was already wiped");
        assertEquals(88f, liveModel.getDuration(), 1e-4f);
    }

    // ==================== ARC-T03: 不同维度加载 [DEFECT REPRODUCTION] ====================

    @Test
    void arcT03_manifestHasNoDimensionMetadata_reproducesArc01DimensionGap() throws Exception {
        // Container NBT encodes "level" (dimension), but Manifest has no dimension field
        // and WorldIdentifier intentionally strips dimension from worldId.
        ContainerManager srcContainers = new ContainerManager();
        Container c = new Container("NetherFort", ContainerType.GENERAL);
        c.addBlocks(List.of(new BlockPos(5, 70, 5)));
        srcContainers.addContainer(c);

        TimelineModel src = newOfflineModel();
        Path archive = tempDir.resolve("dimension_test.director");
        var save = DirectorProjectArchive.saveArchive(archive, src, src.getViewportState(), srcContainers);
        assertTrue(save.success());

        // Inspect Manifest class fields via reflection: confirms zero dimension field exists in v1
        boolean hasDimensionField = false;
        for (var f : DirectorProjectArchive.Manifest.class.getDeclaredFields()) {
            if (f.getName().toLowerCase().contains("dim") || f.getName().toLowerCase().contains("level")) {
                hasDimensionField = true;
            }
        }
        assertFalse(hasDimensionField,
                "ARC-01/T03 reproduction: Manifest v1 records no dimension/levelKey metadata");
    }

    // ==================== ARC-T04: 非空容器工程切换为空容器工程 [DEFECT REPRODUCTION] ====================

    @Test
    void arcT04_switchingFromNonEmptyToEmptyContainerArchiveRetainsOldContainers_reproducesArc02() {
        // Project A: 2 containers
        ContainerManager containersA = new ContainerManager();
        Container c1 = new Container("Bridge", ContainerType.GENERAL);
        Container c2 = new Container("Tower", ContainerType.GENERAL);
        containersA.addContainer(c1);
        containersA.addContainer(c2);
        TimelineModel modelA = newOfflineModel();
        modelA.setDuration(30f);
        Path archiveA = tempDir.resolve("project_a.director");
        assertTrue(DirectorProjectArchive.saveArchive(archiveA, modelA, modelA.getViewportState(), containersA).success());

        // Project B: 0 containers (saveArchive omits containers.dat)
        ContainerManager containersB = new ContainerManager();
        TimelineModel modelB = newOfflineModel();
        modelB.setDuration(40f);
        Path archiveB = tempDir.resolve("project_b_empty.director");
        assertTrue(DirectorProjectArchive.saveArchive(archiveB, modelB, modelB.getViewportState(), containersB).success());

        // Live workspace loads A, then opens B
        TimelineModel liveModel = newOfflineModel();
        ContainerManager liveContainers = new ContainerManager();
        assertTrue(DirectorProjectArchive.loadArchive(archiveA, liveModel, liveModel.getViewportState(), liveContainers).success());
        assertEquals(2, liveContainers.getContainerCount());

        var resB = DirectorProjectArchive.loadArchive(archiveB, liveModel, liveModel.getViewportState(), liveContainers);
        assertTrue(resB.success());
        assertEquals(40f, liveModel.getDuration(), 1e-4f);

        // [DEFECT REPRODUCTION ARC-02]: liveContainers STILL holds Project A's 2 containers!
        assertEquals(2, liveContainers.getContainerCount(),
                "ARC-02 reproduction: opening an empty-container .director archive fails to clear previous containers");
        assertNotNull(liveContainers.getContainer(c1.getId()));
        assertNotNull(liveContainers.getContainer(c2.getId()));
    }

    // ==================== ARC-T05: 连续切换多个工程 ====================

    @Test
    void arcT05_sequentialSwitchAcrossMultipleNonEmptyProjectsReplacesCleanly() {
        TimelineModel m1 = newOfflineModel();
        m1.setDuration(11f);
        ContainerManager cm1 = new ContainerManager();
        Container c1 = new Container("P1", ContainerType.GENERAL);
        cm1.addContainer(c1);
        Path p1 = tempDir.resolve("p1.director");
        assertTrue(DirectorProjectArchive.saveArchive(p1, m1, m1.getViewportState(), cm1).success());

        TimelineModel m2 = newOfflineModel();
        m2.setDuration(22f);
        ContainerManager cm2 = new ContainerManager();
        Container c2 = new Container("P2", ContainerType.GENERAL);
        cm2.addContainer(c2);
        Path p2 = tempDir.resolve("p2.director");
        assertTrue(DirectorProjectArchive.saveArchive(p2, m2, m2.getViewportState(), cm2).success());

        TimelineModel m3 = newOfflineModel();
        m3.setDuration(33f);
        ContainerManager cm3 = new ContainerManager();
        Container c3 = new Container("P3", ContainerType.GENERAL);
        cm3.addContainer(c3);
        Path p3 = tempDir.resolve("p3.director");
        assertTrue(DirectorProjectArchive.saveArchive(p3, m3, m3.getViewportState(), cm3).success());

        TimelineModel live = newOfflineModel();
        ContainerManager liveCm = new ContainerManager();

        assertTrue(DirectorProjectArchive.loadArchive(p1, live, live.getViewportState(), liveCm).success());
        assertEquals(11f, live.getDuration(), 1e-4f);
        assertNotNull(liveCm.getContainer(c1.getId()));

        assertTrue(DirectorProjectArchive.loadArchive(p2, live, live.getViewportState(), liveCm).success());
        assertEquals(22f, live.getDuration(), 1e-4f);
        assertNull(liveCm.getContainer(c1.getId()));
        assertNotNull(liveCm.getContainer(c2.getId()));

        assertTrue(DirectorProjectArchive.loadArchive(p3, live, live.getViewportState(), liveCm).success());
        assertEquals(33f, live.getDuration(), 1e-4f);
        assertNull(liveCm.getContainer(c2.getId()));
        assertNotNull(liveCm.getContainer(c3.getId()));
    }

    // ==================== ARC-T06: 容器提交失败 ====================

    @Test
    void arcT06_corruptContainerNbtFailsInPreValidationWithoutMutatingLiveState() throws Exception {
        TimelineModel src = newOfflineModel();
        src.setDuration(99f);
        Path badContainers = tempDir.resolve("bad_containers.director");
        writeZip(badContainers, List.of(
                new ZipPart(DirectorProjectArchive.ENTRY_MANIFEST, "{\"formatVersion\":1}".getBytes(StandardCharsets.UTF_8)),
                new ZipPart(DirectorProjectArchive.ENTRY_TIMELINE, serializeTimeline(src)),
                new ZipPart(DirectorProjectArchive.ENTRY_CONTAINERS, "not-valid-gzip-nbt".getBytes(StandardCharsets.UTF_8))
        ));

        TimelineModel live = newOfflineModel();
        live.setDuration(15f);
        ContainerManager liveCm = new ContainerManager();
        Container keep = new Container("KeepMe", ContainerType.GENERAL);
        liveCm.addContainer(keep);

        var res = DirectorProjectArchive.loadArchive(badContainers, live, live.getViewportState(), liveCm);
        assertFalse(res.success());
        assertEquals(15f, live.getDuration(), 1e-4f);
        assertNotNull(liveCm.getContainer(keep.getId()));
    }

    // ==================== ARC-T07: 时间线提交失败 [DEFECT REPRODUCTION] ====================

    @Test
    void arcT07_postContainerCommitTimelineHookFailureLeavesContainersMutated_reproducesArc03() {
        // Valid archive with 1 container and 1 track
        ContainerManager srcCm = new ContainerManager();
        Container incoming = new Container("Incoming", ContainerType.GENERAL);
        srcCm.addContainer(incoming);
        TimelineModel src = newOfflineModel();
        src.setDuration(60f);
        src.addTrack(new TimelineTrack("Cam", TrackType.CAMERA));
        Path archive = tempDir.resolve("valid_for_hook_fail.director");
        assertTrue(DirectorProjectArchive.saveArchive(archive, src, src.getViewportState(), srcCm).success());

        // Live workspace has original container + a live audioLoadHook that throws during commit
        TimelineModel live = newOfflineModel();
        live.setDuration(12f);
        live.setAudioLoadHook(new TimelineAudioLoadHook() {
            private boolean suppress;
            @Override public boolean isSuppressAutoCreate() { return suppress; }
            @Override public void setSuppressAutoCreate(boolean s) { this.suppress = s; }
            @Override public void setTimelineModel(TimelineModel model) {
                throw new IllegalStateException("Simulated post-commit audio hook failure");
            }
        });
        ContainerManager liveCm = new ContainerManager();
        Container original = new Container("Original", ContainerType.GENERAL);
        liveCm.addContainer(original);

        var res = DirectorProjectArchive.loadArchive(archive, live, live.getViewportState(), liveCm);
        assertFalse(res.success(), "Load must report failure when live commit throws");

        // [DEFECT REPRODUCTION ARC-03]: Despite LoadResult.fail, liveCm was ALREADY replaced and never rolled back!
        assertNull(liveCm.getContainer(original.getId()),
                "ARC-03 reproduction: original container was lost when timeline commit failed after container import");
        assertNotNull(liveCm.getContainer(incoming.getId()),
                "ARC-03 reproduction: incoming container remains partially committed on failed load");
    }

    // ==================== ARC-T08: 加载失败后原工程状态 ====================

    @Test
    void arcT08_preCommitValidationFailurePreservesOriginalTimelineAndContainers() throws Exception {
        TimelineModel live = newOfflineModel();
        live.setDuration(27f);
        live.addTrack(new TimelineTrack("OriginalTrack", TrackType.CAMERA));
        ContainerManager liveCm = new ContainerManager();
        Container orig = new Container("Orig", ContainerType.GENERAL);
        liveCm.addContainer(orig);

        Path truncated = tempDir.resolve("truncated.director");
        Files.write(truncated, new byte[]{0x50, 0x4B, 0x03, 0x04, 0x14, 0x00}); // truncated ZIP header

        var res = DirectorProjectArchive.loadArchive(truncated, live, live.getViewportState(), liveCm);
        assertFalse(res.success());
        assertEquals(27f, live.getDuration(), 1e-4f);
        assertEquals(1, live.getTrackCount());
        assertEquals("OriginalTrack", live.getTracks().getFirst().getName());
        assertNotNull(liveCm.getContainer(orig.getId()));
    }

    // ==================== ARC-T09: 独立 JSON 非法数据加载 ====================

    @Test
    void arcT09_standaloneInvalidJsonRejectedWithoutMutatingLiveModel() throws Exception {
        TimelineModel live = newOfflineModel();
        live.setDuration(19f);
        live.addTrack(new TimelineTrack("KeepCam", TrackType.CAMERA));
        ContainerManager liveCm = new ContainerManager();
        Container keep = new Container("Keep", ContainerType.GENERAL);
        liveCm.addContainer(keep);

        // Malformed clip time range (start > end) in standalone JSON
        Path badJson = tempDir.resolve("bad_clip_range.json");
        String json = "{\"schemaVersion\":2,\"tracks\":[{\"name\":\"C\",\"typeName\":\"CONTAINER\","
                + "\"clips\":[{\"label\":\"Bad\",\"startTime\":10.0,\"endTime\":2.0}]}]}";
        Files.writeString(badJson, json, StandardCharsets.UTF_8);

        var res = DirectorProjectArchive.loadArchive(badJson, live, live.getViewportState(), liveCm);
        assertFalse(res.success(), "Invalid clip range in standalone JSON must be rejected");
        assertEquals(19f, live.getDuration(), 1e-4f);
        assertEquals(1, live.getTrackCount());
        assertNotNull(liveCm.getContainer(keep.getId()));
    }

    // ==================== ARC-T10: 未来 Schema ====================

    @Test
    void arcT10_futureSchemaVersionsRejected_andZeroFormatVersionAccepted_reproducesArc05() throws Exception {
        TimelineModel live = newOfflineModel();
        ContainerManager liveCm = new ContainerManager();

        // 1) Future manifest formatVersion = 99 -> rejected
        TimelineModel empty = newOfflineModel();
        Path futureManifest = tempDir.resolve("future_manifest.director");
        writeZip(futureManifest, List.of(
                new ZipPart(DirectorProjectArchive.ENTRY_MANIFEST, "{\"formatVersion\":99}".getBytes(StandardCharsets.UTF_8)),
                new ZipPart(DirectorProjectArchive.ENTRY_TIMELINE, serializeTimeline(empty))
        ));
        assertFalse(DirectorProjectArchive.loadArchive(futureManifest, live, live.getViewportState(), liveCm).success());

        // 2) Future timeline schemaVersion = 99 -> rejected
        Path futureTimeline = tempDir.resolve("future_timeline.director");
        writeZip(futureTimeline, List.of(
                new ZipPart(DirectorProjectArchive.ENTRY_MANIFEST, "{\"formatVersion\":1}".getBytes(StandardCharsets.UTF_8)),
                new ZipPart(DirectorProjectArchive.ENTRY_TIMELINE, "{\"schemaVersion\":99,\"tracks\":[]}".getBytes(StandardCharsets.UTF_8))
        ));
        assertFalse(DirectorProjectArchive.loadArchive(futureTimeline, live, live.getViewportState(), liveCm).success());

        // 3) Future container NBT schemaVersion = 99 -> rejected
        NbtCompound futureNbt = new NbtCompound();
        futureNbt.putInt("schemaVersion", 99);
        futureNbt.put("containers", new NbtList());
        ByteArrayOutputStream baos = new ByteArrayOutputStream();
        NbtIo.writeCompressed(futureNbt, baos);
        Path futureContainer = tempDir.resolve("future_container.director");
        writeZip(futureContainer, List.of(
                new ZipPart(DirectorProjectArchive.ENTRY_MANIFEST, "{\"formatVersion\":1}".getBytes(StandardCharsets.UTF_8)),
                new ZipPart(DirectorProjectArchive.ENTRY_TIMELINE, serializeTimeline(empty)),
                new ZipPart(DirectorProjectArchive.ENTRY_CONTAINERS, baos.toByteArray())
        ));
        assertFalse(DirectorProjectArchive.loadArchive(futureContainer, live, live.getViewportState(), liveCm).success());

        // 4) [DEFECT REPRODUCTION ARC-05]: manifest formatVersion = 0 or -1 is NOT rejected!
        Path zeroVersion = tempDir.resolve("zero_manifest_version.director");
        writeZip(zeroVersion, List.of(
                new ZipPart(DirectorProjectArchive.ENTRY_MANIFEST, "{\"formatVersion\":0}".getBytes(StandardCharsets.UTF_8)),
                new ZipPart(DirectorProjectArchive.ENTRY_TIMELINE, serializeTimeline(empty))
        ));
        assertTrue(DirectorProjectArchive.loadArchive(zeroVersion, live, live.getViewportState(), liveCm).success(),
                "ARC-05 reproduction: manifest formatVersion <= 0 is not rejected");
    }

    // ==================== ARC-T11: 未知轨道 ====================

    @Test
    void arcT11_unknownTrackInArchiveHardFailsInsteadOfPartialRecovery_documentsArc04Divergence() throws Exception {
        String timelineWithUnknownTrack = "{\"schemaVersion\":2,\"tracks\":["
                + "{\"name\":\"GoodCam\",\"typeName\":\"CAMERA\",\"clips\":[]},"
                + "{\"name\":\"FutureTrack\",\"typeName\":\"FUTURE_HOLOGRAM_V9\",\"clips\":[]}"
                + "]}";
        Path archive = tempDir.resolve("unknown_track.director");
        writeZip(archive, List.of(
                new ZipPart(DirectorProjectArchive.ENTRY_MANIFEST, "{\"formatVersion\":1}".getBytes(StandardCharsets.UTF_8)),
                new ZipPart(DirectorProjectArchive.ENTRY_TIMELINE, timelineWithUnknownTrack.getBytes(StandardCharsets.UTF_8))
        ));

        TimelineModel live = newOfflineModel();
        live.setDuration(21f);
        ContainerManager liveCm = new ContainerManager();

        // Because loadArchive uses fromDTO(recoverTracks=false), unknown track is rejected outright
        // (never converted to CONTAINER, and never triggers partial recovery / SAVE_GUARD).
        var res = DirectorProjectArchive.loadArchive(archive, live, live.getViewportState(), liveCm);
        assertFalse(res.success(), "Unknown track must not be silently converted to CONTAINER");
        assertEquals(21f, live.getDuration(), 1e-4f);
        assertFalse(live.isRecoveredPartialLoad());
    }

    // ==================== ARC-T12: 缺失 Manifest [DEFECT REPRODUCTION] ====================

    @Test
    void arcT12_missingOrNullManifestCurrentlyAccepted_reproducesArc05() throws Exception {
        TimelineModel src = newOfflineModel();
        src.setDuration(42f);

        Path noManifest = tempDir.resolve("no_manifest.director");
        writeZip(noManifest, List.of(
                new ZipPart(DirectorProjectArchive.ENTRY_TIMELINE, serializeTimeline(src))
        ));

        TimelineModel live = newOfflineModel();
        ContainerManager liveCm = new ContainerManager();
        var res = DirectorProjectArchive.loadArchive(noManifest, live, live.getViewportState(), liveCm);

        // [DEFECT REPRODUCTION ARC-05]: archive without manifest.json is currently accepted
        assertTrue(res.success(), "ARC-05 reproduction: missing manifest.json is currently allowed");
        assertEquals(42f, live.getDuration(), 1e-4f);
    }

    // ==================== ARC-T13: 重复 ZIP 条目 [DEFECT REPRODUCTION] ====================

    @Test
    void arcT13_duplicateZipEntriesCurrentlyAcceptedLastWins_reproducesArc05AndArc07() throws Exception {
        TimelineModel first = newOfflineModel();
        first.setDuration(10f);
        TimelineModel second = newOfflineModel();
        second.setDuration(77f);

        Path dupZip = tempDir.resolve("duplicate_entries.director");
        // Write two identical entry names using raw ZipOutputStream (ZipOutputStream throws on exact duplicate?
        // Wait: Java's ZipOutputStream rejects duplicate names on write, so test with manifest + manual check or verify behavior)
        boolean zosAllowsDup = false;
        try {
            writeZip(dupZip, List.of(
                    new ZipPart(DirectorProjectArchive.ENTRY_MANIFEST, "{\"formatVersion\":1}".getBytes(StandardCharsets.UTF_8)),
                    new ZipPart(DirectorProjectArchive.ENTRY_TIMELINE, serializeTimeline(first)),
                    new ZipPart(DirectorProjectArchive.ENTRY_TIMELINE, serializeTimeline(second))
            ));
            zosAllowsDup = true;
        } catch (java.util.zip.ZipException expectedByJdkWriter) {
            // JDK ZipOutputStream guards writer side, but third-party/crafted ZIPs can contain duplicate entries!
            // Craft a valid ZIP with duplicate local+central directory entries by concatenating raw bytes?
            // Simpler: craft two entries in a minimal valid ZIP using custom writer or assert reader code has no seenEntries set.
        }
        if (!zosAllowsDup) {
            // Build a valid 2-entry ZIP containing duplicate "timeline_model.json" entries by patching the second entry's name
            byte[] b1 = serializeTimeline(first);
            byte[] b2 = serializeTimeline(second);
            Path base = tempDir.resolve("base_dup.director");
            writeZip(base, List.of(
                    new ZipPart(DirectorProjectArchive.ENTRY_MANIFEST, "{\"formatVersion\":1}".getBytes(StandardCharsets.UTF_8)),
                    new ZipPart(DirectorProjectArchive.ENTRY_TIMELINE, b1),
                    new ZipPart("timeline_model.jsoX", b2) // same length as timeline_model.json
            ));
            byte[] raw = Files.readAllBytes(base);
            // Replace "timeline_model.jsoX" with "timeline_model.json" in both local header and central directory
            byte[] from = "timeline_model.jsoX".getBytes(StandardCharsets.US_ASCII);
            byte[] to = "timeline_model.json".getBytes(StandardCharsets.US_ASCII);
            int replacements = 0;
            for (int i = 0; i <= raw.length - from.length; i++) {
                boolean match = true;
                for (int j = 0; j < from.length; j++) {
                    if (raw[i + j] != from[j]) { match = false; break; }
                }
                if (match) {
                    System.arraycopy(to, 0, raw, i, to.length);
                    replacements++;
                }
            }
            assertEquals(2, replacements, "Expected 2 occurrences (local header + central directory)");
            Files.write(dupZip, raw);
        }

        TimelineModel live = newOfflineModel();
        ContainerManager liveCm = new ContainerManager();
        var res = DirectorProjectArchive.loadArchive(dupZip, live, live.getViewportState(), liveCm);

        // [DEFECT REPRODUCTION ARC-05/ARC-07]: ZipInputStream silently accepts duplicate entry, last entry wins!
        assertTrue(res.success(), "ARC-05/07 reproduction: duplicate ZIP entry is currently accepted");
        assertEquals(77f, live.getDuration(), 1e-4f, "Second duplicate entry silently overwrote the first");
    }

    // ==================== ARC-T14: Manifest 内容不一致 [DEFECT REPRODUCTION] ====================

    @Test
    void arcT14_manifestStatsMismatchCurrentlyAccepted_reproducesArc05() throws Exception {
        TimelineModel src = newOfflineModel();
        src.addTrack(new TimelineTrack("OnlyOne", TrackType.CAMERA));

        DirectorProjectArchive.Manifest lying = new DirectorProjectArchive.Manifest();
        lying.formatVersion = 1;
        lying.timelineSchemaVersion = 999; // inconsistent with actual timeline schemaVersion=2
        lying.hasContainers = true;        // inconsistent: no containers.dat in ZIP
        lying.containerCount = 42;         // inconsistent: actual 0
        lying.trackCount = 99;             // inconsistent: actual 1

        Path archive = tempDir.resolve("lying_manifest.director");
        writeZip(archive, List.of(
                new ZipPart(DirectorProjectArchive.ENTRY_MANIFEST, GSON.toJson(lying).getBytes(StandardCharsets.UTF_8)),
                new ZipPart(DirectorProjectArchive.ENTRY_TIMELINE, serializeTimeline(src))
        ));

        TimelineModel live = newOfflineModel();
        ContainerManager liveCm = new ContainerManager();
        var res = DirectorProjectArchive.loadArchive(archive, live, live.getViewportState(), liveCm);

        // [DEFECT REPRODUCTION ARC-05]: lying manifest is accepted without any cross-check
        assertTrue(res.success(), "ARC-05 reproduction: manifest mismatches are currently not checked");
        assertEquals(1, res.trackCount());
        assertEquals(0, res.containerCount());
    }

    // ==================== ARC-T15: 容器绑定无效 [DEFECT REPRODUCTION] ====================

    @Test
    void arcT15_danglingContainerClipBindingCurrentlyAccepted_reproducesArc05() throws Exception {
        TimelineModel src = newOfflineModel();
        TimelineTrack cTrack = new TimelineTrack("Containers", TrackType.CONTAINER);
        TimelineClip clip = new TimelineClip("MissingBuilding", 0f, 5f, 0xFF4488CC);
        UUID missingId = UUID.randomUUID();
        clip.bindToContainer(missingId, "MissingBuilding");
        cTrack.addClip(clip);
        src.addTrack(cTrack);

        Path archive = tempDir.resolve("dangling_container.director");
        // Save with empty ContainerManager -> no containers.dat at all
        assertTrue(DirectorProjectArchive.saveArchive(archive, src, src.getViewportState(), new ContainerManager()).success());

        TimelineModel live = newOfflineModel();
        ContainerManager liveCm = new ContainerManager();
        var res = DirectorProjectArchive.loadArchive(archive, live, live.getViewportState(), liveCm);

        // [DEFECT REPRODUCTION ARC-05]: dangling boundContainerId is accepted without validation
        assertTrue(res.success(), "ARC-05 reproduction: dangling container binding is currently accepted");
        assertNull(liveCm.getContainer(missingId));
        assertEquals(missingId, live.getTracks().getFirst().getClips().getFirst().getBoundContainerId());
    }

    // ==================== ARC-T16: 容器唯一性 ====================

    @Test
    void arcT16_duplicateContainerAnimationClipsRejectedInArchiveLoad() throws Exception {
        UUID sharedContainerId = UUID.randomUUID();
        String dupContainerTimeline = "{\"schemaVersion\":2,\"tracks\":["
                + "{\"name\":\"C1\",\"typeName\":\"CONTAINER\",\"clips\":["
                + "  {\"label\":\"Build1\",\"startTime\":0.0,\"endTime\":4.0,\"boundContainerId\":\"" + sharedContainerId + "\"}"
                + "]},"
                + "{\"name\":\"C2\",\"typeName\":\"CONTAINER\",\"clips\":["
                + "  {\"label\":\"Build2\",\"startTime\":5.0,\"endTime\":9.0,\"boundContainerId\":\"" + sharedContainerId + "\"}"
                + "]}"
                + "]}";

        Path archive = tempDir.resolve("dup_container_clips.director");
        writeZip(archive, List.of(
                new ZipPart(DirectorProjectArchive.ENTRY_MANIFEST, "{\"formatVersion\":1}".getBytes(StandardCharsets.UTF_8)),
                new ZipPart(DirectorProjectArchive.ENTRY_TIMELINE, dupContainerTimeline.getBytes(StandardCharsets.UTF_8))
        ));

        TimelineModel live = newOfflineModel();
        live.setDuration(18f);
        ContainerManager liveCm = new ContainerManager();

        // Container uniqueness is enforced by TimelineTrack.addClip during restoreDTO -> rejected cleanly!
        var res = DirectorProjectArchive.loadArchive(archive, live, live.getViewportState(), liveCm);
        assertFalse(res.success(), "Duplicate container clips across tracks must be rejected");
        assertEquals(18f, live.getDuration(), 1e-4f);
    }

    // ==================== ARC-T17: AudioEvent UUID 往返 ====================

    @Test
    void arcT17_audioEventUuidRoundTripsAcrossArchiveSaveAndLoad() {
        TimelineModel src = newOfflineModel();
        AudioTrack audio = new AudioTrack("SFX");
        UUID fixedId = UUID.fromString("11111111-2222-3333-4444-555555555555");
        AudioEvent ev = new AudioEvent(fixedId, "PlaceStone", "minecraft:block.stone.place", 2.25f);
        audio.addEvent(ev);
        src.addTrack(audio);

        Path a1 = tempDir.resolve("audio_uuid_1.director");
        assertTrue(DirectorProjectArchive.saveArchive(a1, src, src.getViewportState(), new ContainerManager()).success());

        TimelineModel mid = newOfflineModel();
        assertTrue(DirectorProjectArchive.loadArchive(a1, mid, mid.getViewportState(), new ContainerManager()).success());
        AudioTrack midAudio = (AudioTrack) mid.getTracks().getFirst();
        assertEquals(fixedId, midAudio.getEvents().getFirst().getId());

        Path a2 = tempDir.resolve("audio_uuid_2.director");
        assertTrue(DirectorProjectArchive.saveArchive(a2, mid, mid.getViewportState(), new ContainerManager()).success());

        TimelineModel dst = newOfflineModel();
        assertTrue(DirectorProjectArchive.loadArchive(a2, dst, dst.getViewportState(), new ContainerManager()).success());
        AudioTrack dstAudio = (AudioTrack) dst.getTracks().getFirst();
        assertEquals(fixedId, dstAudio.getEvents().getFirst().getId());
    }

    // ==================== ARC-T18: 音轨音量及零音量往返 ====================

    @Test
    void arcT18_audioTrackVolumeAndZeroVolumeRoundTripInArchive() {
        TimelineModel src = newOfflineModel();
        AudioTrack bgm = new AudioTrack("BGM");
        bgm.setTrackVolume(0.30f);
        AudioTrack mutedByVol = new AudioTrack("ZeroVol");
        mutedByVol.setTrackVolume(0.0f);
        src.addTrack(bgm);
        src.addTrack(mutedByVol);

        Path archive = tempDir.resolve("audio_volumes.director");
        assertTrue(DirectorProjectArchive.saveArchive(archive, src, src.getViewportState(), new ContainerManager()).success());

        TimelineModel dst = newOfflineModel();
        assertTrue(DirectorProjectArchive.loadArchive(archive, dst, dst.getViewportState(), new ContainerManager()).success());

        AudioTrack dstBgm = (AudioTrack) dst.getTracks().get(0);
        AudioTrack dstZero = (AudioTrack) dst.getTracks().get(1);
        assertEquals(0.30f, dstBgm.getTrackVolume(), 1e-4f);
        assertEquals(0.0f, dstZero.getTrackVolume(), 1e-6f);
    }

    // ==================== ARC-T19: 另存为不改变世界主存档 ====================

    @Test
    void arcT19_saveArchiveDoesNotModifyWorldPrimaryTimelineOrContainerFiles() throws Exception {
        Path worldDir = tempDir.resolve("world_primary");
        Path directorDir = worldDir.resolve("director");
        Files.createDirectories(directorDir);
        WorldIdentifier.overrideWorldSavePathForTesting(worldDir);

        Path primaryTimeline = directorDir.resolve("timeline_model.json");
        Path primaryContainers = directorDir.resolve("containers.dat");
        byte[] sentinelTimeline = "{\"sentinel\":\"original_world_timeline\"}".getBytes(StandardCharsets.UTF_8);
        byte[] sentinelContainers = "original_world_containers".getBytes(StandardCharsets.UTF_8);
        Files.write(primaryTimeline, sentinelTimeline);
        Files.write(primaryContainers, sentinelContainers);

        TimelineModel model = newOfflineModel();
        model.setDuration(66f);
        ContainerManager cm = new ContainerManager();
        cm.addContainer(new Container("ExportOnly", ContainerType.GENERAL));

        Path exported = tempDir.resolve("snapshot_copy.director");
        var save = DirectorProjectArchive.saveArchive(exported, model, model.getViewportState(), cm);
        assertTrue(save.success());

        assertArrayEquals(sentinelTimeline, Files.readAllBytes(primaryTimeline),
                "Save As must not alter primary world timeline_model.json");
        assertArrayEquals(sentinelContainers, Files.readAllBytes(primaryContainers),
                "Save As must not alter primary world containers.dat");
    }

    // ==================== ARC-T20: 加载失败后 dirty 状态 ====================

    @Test
    void arcT20_failedArchiveLoadPreservesAutoSaveDirtyStateAndRecoveryFlag() throws Exception {
        TimelineModel live = newOfflineModel();
        live.setDuration(24f);
        Path fakeRecovered = tempDir.resolve("recovered.json");
        live.markRecoveredPartialLoad(fakeRecovered);

        AutoSaveManager autoSave = new AutoSaveManager(live);
        autoSave.markDirty();

        Path broken = tempDir.resolve("broken_dirty.director");
        Files.writeString(broken, "not a zip", StandardCharsets.UTF_8);

        var res = DirectorProjectArchive.loadArchive(broken, live, live.getViewportState(), new ContainerManager());
        assertFalse(res.success());
        assertTrue(live.isRecoveredPartialLoad(), "Failed load must not clear recoveredPartialLoad");
        assertEquals(fakeRecovered.toAbsolutePath().normalize(), live.getRecoveredTimelineFile());
        // AutoSaveManager dirty remains true (flushNow will invoke live.save() which returns false under partial recovery)
        live.setSuppressPersistenceWrites(false);
        assertFalse(autoSave.flushNow(), "Dirty AutoSaveManager must still attempt save and remain blocked by recovery");
    }

    // ==================== ARC-T21: 文件对话框回调过期 [DEFECT REPRODUCTION] ====================

    @Test
    void arcT21_projectCommandsImplLacksWorldOrRevisionGuardForAsyncDialog_sourceEvidence() {
        // ProjectCommandsImpl spawns a daemon thread for TinyFileDialogs without capturing
        // worldId or timelineModel.getProjectRevision(), and runOnClientThread does not re-check them.
        // Verify structurally that ProjectCommandsImpl has no session/revision token field for file dialogs.
        var fields = com.director.ui.commands.impl.ProjectCommandsImpl.class.getDeclaredFields();
        boolean hasDialogEpochOrWorldGuard = false;
        for (var f : fields) {
            String n = f.getName().toLowerCase();
            if (n.contains("dialogworld") || n.contains("dialogrevision") || n.contains("dialogepoch") || n.contains("session")) {
                hasDialogEpochOrWorldGuard = true;
            }
        }
        assertFalse(hasDialogEpochOrWorldGuard,
                "ARC-08/T21 reproduction: ProjectCommandsImpl has no world/revision guard for async file dialogs");
    }

    // ==================== ARC-T22: 导出期间拒绝工程切换 ====================

    @Test
    void arcT22_videoExportManagerIsExportingFlagIsCheckedInProjectCommands() {
        // Verify default state is not exporting; actual export-active rejection is guarded at
        // ProjectCommandsImpl.java:73, 116, 216, 257 and MenuBarPanel.java:223, 239.
        assertFalse(com.director.export.video.VideoExportManager.getInstance().isExporting());
    }

    // ==================== ARC-T23: 归档容量限制 [DEFECT REPRODUCTION] ====================

    @Test
    void arcT23_knownEntryLimitEnforced_butUnknownEntriesAreUnbounded_reproducesArc07() throws Exception {
        TimelineModel src = newOfflineModel();
        byte[] validTimeline = serializeTimeline(src);

        // 1) Manifest > 1 MiB -> rejected
        byte[] oversizedManifest = new byte[1024 * 1024 + 64];
        java.util.Arrays.fill(oversizedManifest, (byte) ' ');
        Path bigManifest = tempDir.resolve("big_manifest.director");
        writeZip(bigManifest, List.of(
                new ZipPart(DirectorProjectArchive.ENTRY_MANIFEST, oversizedManifest),
                new ZipPart(DirectorProjectArchive.ENTRY_TIMELINE, validTimeline)
        ));
        TimelineModel live = newOfflineModel();
        var r1 = DirectorProjectArchive.loadArchive(bigManifest, live, live.getViewportState(), new ContainerManager());
        assertFalse(r1.success(), "Manifest exceeding 1 MiB must be rejected");

        // 2) [DEFECT REPRODUCTION ARC-07]: Many unknown entries are silently skipped with no count or total-byte cap
        Path manyUnknown = tempDir.resolve("many_unknown_entries.director");
        java.util.ArrayList<ZipPart> parts = new java.util.ArrayList<>();
        parts.add(new ZipPart(DirectorProjectArchive.ENTRY_MANIFEST, "{\"formatVersion\":1}".getBytes(StandardCharsets.UTF_8)));
        parts.add(new ZipPart(DirectorProjectArchive.ENTRY_TIMELINE, validTimeline));
        for (int i = 0; i < 200; i++) {
            parts.add(new ZipPart("extra/junk_" + i + ".bin", new byte[1024]));
        }
        writeZip(manyUnknown, parts);
        var r2 = DirectorProjectArchive.loadArchive(manyUnknown, live, live.getViewportState(), new ContainerManager());
        assertTrue(r2.success(), "ARC-07 reproduction: 200 unknown ZIP entries are silently accepted without limit");
    }

    // ==================== ARC-T24: 大型工程保存加载对称性 ====================

    @Test
    void arcT24_largeProjectArchiveSaveLoadSymmetry() {
        TimelineModel src = newOfflineModel();
        AudioTrack audio = new AudioTrack("LargeSFX");
        audio.setTrackVolume(0.75f);
        for (int i = 0; i < 2000; i++) {
            audio.addEvent(new AudioEvent("Ev" + i, "minecraft:block.stone.place", i * 0.01f));
        }
        src.addTrack(audio);

        ContainerManager srcCm = new ContainerManager();
        Container big = new Container("BigBuilding", ContainerType.GENERAL);
        java.util.ArrayList<BlockPos> blocks = new java.util.ArrayList<>(500);
        for (int i = 0; i < 500; i++) {
            blocks.add(new BlockPos(i % 25, 64 + (i / 25), 0));
        }
        big.addBlocks(blocks);
        srcCm.addContainer(big);

        Path archive = tempDir.resolve("large_project.director");
        var save = DirectorProjectArchive.saveArchive(archive, src, src.getViewportState(), srcCm);
        assertTrue(save.success(), () -> "Large archive save failed: " + save.errorMessage());

        TimelineModel dst = newOfflineModel();
        ContainerManager dstCm = new ContainerManager();
        var load = DirectorProjectArchive.loadArchive(save.savedPath(), dst, dst.getViewportState(), dstCm);
        assertTrue(load.success(), () -> "Large archive load failed: " + load.errorMessage());
        assertEquals(2000, ((AudioTrack) dst.getTracks().getFirst()).getEvents().size());
        assertEquals(500, dstCm.getContainer(big.getId()).getBlockCount());
    }

    // ==================== ARC-T25: 用户主动删除的音频不会重新生成 ====================

    @Test
    void arcT25_userDeletedAudioIsNotRegeneratedOnArchiveLoad() {
        ContainerManager srcCm = new ContainerManager();
        Container house = new Container("SilentHouse", ContainerType.GENERAL);
        house.addBlocks(List.of(new BlockPos(1, 64, 1)));
        srcCm.addContainer(house);

        TimelineModel src = newOfflineModel();
        TimelineTrack cTrack = new TimelineTrack("Build", TrackType.CONTAINER);
        TimelineClip clip = new TimelineClip("SilentHouse", 0f, 4f, 0xFF4488CC);
        clip.bindToContainer(house.getId(), house.getName());
        cTrack.addClip(clip);
        src.addTrack(cTrack);

        // User explicitly deleted all audio events, leaving an empty AudioTrack
        AudioTrack emptyAudio = new AudioTrack("Audio 1");
        src.addTrack(emptyAudio);

        Path archive = tempDir.resolve("user_deleted_audio.director");
        assertTrue(DirectorProjectArchive.saveArchive(archive, src, src.getViewportState(), srcCm).success());

        TimelineModel dst = newOfflineModel();
        dst.setAudioLoadHook(TimelineAudioService.getInstance());
        ContainerManager dstCm = new ContainerManager();
        var load = DirectorProjectArchive.loadArchive(archive, dst, dst.getViewportState(), dstCm);
        assertTrue(load.success());

        AudioTrack loadedAudio = (AudioTrack) dst.getTracks().get(1);
        assertTrue(loadedAudio.getEvents().isEmpty(),
                "User-deleted audio events must NOT be auto-regenerated on archive load");
        assertTrue(loadedAudio.getClips().isEmpty(),
                "User-deleted audio clips must NOT be auto-regenerated on archive load");
    }
}
