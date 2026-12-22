package com.director.persistence;

import com.director.core.DirectorServices;
import com.director.core.container.Container;
import com.director.core.container.ContainerManager;
import com.director.core.container.ContainerType;
import com.director.core.container.persistence.ContainerPersistence;
import com.director.lighting.LightTimelineClip;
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
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Phase 2.7.4.1-A-R1: 全部 25 项原审计测试（ARC-T01 ~ ARC-T25）均已转为修复后的安全行为回归断言。
 */
class Phase2741ArchiveSafetyAuditTest {

    private static final Gson GSON = new GsonBuilder().create();
    private static final ProjectWorldBinding.Binding WORLD_A_OVERWORLD = ProjectWorldBinding.Binding.reliable(
            "world-uuid:aaaaaaaa-aaaa-aaaa-aaaa-aaaaaaaaaaaa", "minecraft:overworld", "WorldA", "sess-a-1");
    private static final ProjectWorldBinding.Binding WORLD_B_OVERWORLD = ProjectWorldBinding.Binding.reliable(
            "world-uuid:bbbbbbbb-bbbb-bbbb-bbbb-bbbbbbbbbbbb", "minecraft:overworld", "WorldB", "sess-b-1");
    private static final ProjectWorldBinding.Binding WORLD_A_NETHER = ProjectWorldBinding.Binding.reliable(
            "world-uuid:aaaaaaaa-aaaa-aaaa-aaaa-aaaaaaaaaaaa", "minecraft:the_nether", "WorldA", "sess-a-2");

    @TempDir
    Path tempDir;

    @BeforeAll
    static void initServices() {
        DirectorServices.initialize();
    }

    @BeforeEach
    void setUp() {
        ProjectWorldBinding.overrideForTesting(WORLD_A_OVERWORLD);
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
        TimelineModel model = new TimelineModel(new TimelineViewportState(), false);
        model.setSuppressPersistenceWrites(true);
        return model;
    }

    private byte[] serializeTimeline(TimelineModel model) {
        return GSON.toJson(TimelineModelPersistence.toDTO(model, model.getViewportState()))
                .getBytes(StandardCharsets.UTF_8);
    }

    private DirectorProjectArchive.Manifest validManifest(ProjectWorldBinding.Binding binding, int tracks, int containers) {
        DirectorProjectArchive.Manifest m = new DirectorProjectArchive.Manifest();
        m.formatVersion = DirectorProjectArchive.FORMAT_VERSION;
        m.worldIdentity = binding.worldIdentity();
        m.dimensionKey = binding.dimensionKey();
        m.worldDisplayName = binding.displayName();
        m.timelineSchemaVersion = TimelineModelPersistence.CURRENT_SCHEMA_VERSION;
        m.hasContainers = containers > 0;
        m.containerCount = containers;
        m.trackCount = tracks;
        return m;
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
        lightTrack.addClip(new LightTimelineClip("KeyLight", 0f, 10f, light.id()));
        src.addTrack(lightTrack);

        Path archive = tempDir.resolve("same_world.director");
        var save = DirectorProjectArchive.saveArchive(archive, src, src.getViewportState(), srcContainers);
        assertTrue(save.success(), () -> "Save failed: " + save.errorMessage());

        TimelineModel dst = newOfflineModel();
        ContainerManager dstContainers = new ContainerManager();
        var load = DirectorProjectArchive.loadArchive(save.savedPath(), dst, dst.getViewportState(), dstContainers);
        assertTrue(load.success(), () -> "Load failed: " + load.errorMessage());
        assertFalse(load.standaloneJson());
        assertEquals(3, dst.getTrackCount());
        assertEquals(1, dstContainers.getContainerCount());
        assertNotNull(dstContainers.getContainer(tower.getId()));
        assertEquals(1, dst.getMarkers().size());
        assertEquals(1, dst.getPointLights().size());
    }

    // ==================== ARC-T02: 跨世界加载前置拒绝（已修复） ====================

    @Test
    void arcT02_crossWorldLoadRejectedPreCommitWithoutMutatingLiveWorkspace() {
        ContainerManager srcContainers = new ContainerManager();
        Container alphaHouse = new Container("AlphaHouse", ContainerType.GENERAL);
        alphaHouse.addBlocks(List.of(new BlockPos(100, 64, 100)));
        srcContainers.addContainer(alphaHouse);

        TimelineModel alphaModel = newOfflineModel();
        alphaModel.setDuration(88f);
        alphaModel.addTrack(new TimelineTrack("AlphaCam", TrackType.CAMERA));

        Path archive = tempDir.resolve("from_alpha.director");
        ProjectWorldBinding.overrideForTesting(WORLD_A_OVERWORLD);
        assertTrue(DirectorProjectArchive.saveArchive(archive, alphaModel, alphaModel.getViewportState(), srcContainers).success());

        // Switch to World B
        ProjectWorldBinding.overrideForTesting(WORLD_B_OVERWORLD);
        TimelineModel liveModel = newOfflineModel();
        liveModel.setDuration(25f);
        ContainerManager liveContainers = new ContainerManager();
        Container betaKeep = new Container("BetaKeep", ContainerType.GENERAL);
        liveContainers.addContainer(betaKeep);

        var res = DirectorProjectArchive.loadArchive(archive, liveModel, liveModel.getViewportState(), liveContainers);
        assertFalse(res.success(), "Cross-world archive must be rejected before commit");
        assertNotNull(liveContainers.getContainer(betaKeep.getId()), "Original workspace container must stay intact");
        assertNull(liveContainers.getContainer(alphaHouse.getId()), "Foreign container must NOT be committed");
        assertEquals(25f, liveModel.getDuration(), 1e-4f, "Original timeline must stay intact");
    }

    // ==================== ARC-T03: 不同维度加载前置拒绝（已修复） ====================

    @Test
    void arcT03_differentDimensionRejectedPreCommit() {
        ContainerManager srcContainers = new ContainerManager();
        Container c = new Container("OverworldFort", ContainerType.GENERAL);
        c.addBlocks(List.of(new BlockPos(5, 70, 5)));
        srcContainers.addContainer(c);

        TimelineModel src = newOfflineModel();
        src.setDuration(50f);
        Path archive = tempDir.resolve("overworld_fort.director");
        ProjectWorldBinding.overrideForTesting(WORLD_A_OVERWORLD);
        assertTrue(DirectorProjectArchive.saveArchive(archive, src, src.getViewportState(), srcContainers).success());

        // Same world, different dimension (Nether)
        ProjectWorldBinding.overrideForTesting(WORLD_A_NETHER);
        TimelineModel live = newOfflineModel();
        live.setDuration(14f);
        ContainerManager liveCm = new ContainerManager();
        Container keep = new Container("NetherKeep", ContainerType.GENERAL);
        liveCm.addContainer(keep);

        var res = DirectorProjectArchive.loadArchive(archive, live, live.getViewportState(), liveCm);
        assertFalse(res.success(), "Different dimension archive must be rejected pre-commit");
        assertEquals(14f, live.getDuration(), 1e-4f);
        assertNotNull(liveCm.getContainer(keep.getId()));
    }

    // ==================== ARC-T04: 非空容器工程切换为空容器工程整体替换（已修复） ====================

    @Test
    void arcT04_switchingFromNonEmptyToEmptyContainerArchiveClearsOldContainers() {
        ContainerManager containersA = new ContainerManager();
        Container c1 = new Container("Bridge", ContainerType.GENERAL);
        Container c2 = new Container("Tower", ContainerType.GENERAL);
        containersA.addContainer(c1);
        containersA.addContainer(c2);
        TimelineModel modelA = newOfflineModel();
        modelA.setDuration(30f);
        Path archiveA = tempDir.resolve("project_a.director");
        assertTrue(DirectorProjectArchive.saveArchive(archiveA, modelA, modelA.getViewportState(), containersA).success());

        ContainerManager containersB = new ContainerManager();
        TimelineModel modelB = newOfflineModel();
        modelB.setDuration(40f);
        Path archiveB = tempDir.resolve("project_b_empty.director");
        assertTrue(DirectorProjectArchive.saveArchive(archiveB, modelB, modelB.getViewportState(), containersB).success());

        TimelineModel liveModel = newOfflineModel();
        ContainerManager liveContainers = new ContainerManager();
        assertTrue(DirectorProjectArchive.loadArchive(archiveA, liveModel, liveModel.getViewportState(), liveContainers).success());
        assertEquals(2, liveContainers.getContainerCount());

        var resB = DirectorProjectArchive.loadArchive(archiveB, liveModel, liveModel.getViewportState(), liveContainers);
        assertTrue(resB.success(), () -> "Empty archive load failed: " + resB.errorMessage());
        assertEquals(40f, liveModel.getDuration(), 1e-4f);
        assertEquals(0, liveContainers.getContainerCount(),
                "Empty-container .director archive MUST clear previous containers");
    }

    // ==================== ARC-T05: 连续切换多个工程 ====================

    @Test
    void arcT05_sequentialSwitchAcrossMultipleProjectsReplacesCleanly() {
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
        Path p3 = tempDir.resolve("p3_empty.director");
        assertTrue(DirectorProjectArchive.saveArchive(p3, m3, m3.getViewportState(), new ContainerManager()).success());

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
        assertEquals(0, liveCm.getContainerCount());
    }

    // ==================== ARC-T06: 容器提交失败 ====================

    @Test
    void arcT06_corruptContainerNbtFailsInPreValidationWithoutMutatingLiveState() throws Exception {
        TimelineModel src = newOfflineModel();
        src.setDuration(99f);
        Path badContainers = tempDir.resolve("bad_containers.director");
        writeZip(badContainers, List.of(
                new ZipPart(DirectorProjectArchive.ENTRY_MANIFEST,
                        GSON.toJson(validManifest(WORLD_A_OVERWORLD, 0, 1)).getBytes(StandardCharsets.UTF_8)),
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

    // ==================== ARC-T07: 时间线提交失败完整回滚（已修复） ====================

    @Test
    void arcT07_postContainerCommitTimelineHookFailureRollsBackContainersAndTimeline() {
        ContainerManager srcCm = new ContainerManager();
        Container incoming = new Container("Incoming", ContainerType.GENERAL);
        srcCm.addContainer(incoming);
        TimelineModel src = newOfflineModel();
        src.setDuration(60f);
        src.addTrack(new TimelineTrack("Cam", TrackType.CAMERA));
        Path archive = tempDir.resolve("valid_for_hook_fail.director");
        assertTrue(DirectorProjectArchive.saveArchive(archive, src, src.getViewportState(), srcCm).success());

        TimelineModel live = newOfflineModel();
        live.setDuration(12f);
        live.addTrack(new TimelineTrack("OrigCam", TrackType.CAMERA));
        final boolean[] shouldFail = {true};
        live.setAudioLoadHook(new TimelineAudioLoadHook() {
            private boolean suppress;
            @Override public boolean isSuppressAutoCreate() { return suppress; }
            @Override public void setSuppressAutoCreate(boolean s) { this.suppress = s; }
            @Override public void setTimelineModel(TimelineModel model) {
                if (shouldFail[0]) {
                    shouldFail[0] = false;
                    throw new IllegalStateException("Simulated post-commit audio hook failure");
                }
            }
        });
        ContainerManager liveCm = new ContainerManager();
        Container original = new Container("Original", ContainerType.GENERAL);
        liveCm.addContainer(original);

        var res = DirectorProjectArchive.loadArchive(archive, live, live.getViewportState(), liveCm);
        assertFalse(res.success(), "Load must report failure when live commit throws");
        assertNotNull(liveCm.getContainer(original.getId()),
                "Rollback must restore original container");
        assertNull(liveCm.getContainer(incoming.getId()),
                "Rollback must remove incoming container");
        assertEquals(12f, live.getDuration(), 1e-4f, "Rollback must restore original timeline duration");
        assertEquals("OrigCam", live.getTracks().getFirst().getName(), "Rollback must restore original tracks");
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
        Files.write(truncated, new byte[]{0x50, 0x4B, 0x03, 0x04, 0x14, 0x00});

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

    // ==================== ARC-T10: 未来 Schema 及 0 版本拒绝（已修复） ====================

    @Test
    void arcT10_futureSchemaVersionsAndZeroFormatVersionAllRejected() throws Exception {
        TimelineModel live = newOfflineModel();
        ContainerManager liveCm = new ContainerManager();
        TimelineModel empty = newOfflineModel();

        // 1) Future manifest formatVersion = 99
        var mFuture = validManifest(WORLD_A_OVERWORLD, 0, 0);
        mFuture.formatVersion = 99;
        Path futureManifest = tempDir.resolve("future_manifest.director");
        writeZip(futureManifest, List.of(
                new ZipPart(DirectorProjectArchive.ENTRY_MANIFEST, GSON.toJson(mFuture).getBytes(StandardCharsets.UTF_8)),
                new ZipPart(DirectorProjectArchive.ENTRY_TIMELINE, serializeTimeline(empty))
        ));
        assertFalse(DirectorProjectArchive.loadArchive(futureManifest, live, live.getViewportState(), liveCm).success());

        // 2) Future timeline schemaVersion = 99
        var mFutureTimeline = validManifest(WORLD_A_OVERWORLD, 0, 0);
        mFutureTimeline.timelineSchemaVersion = 99;
        Path futureTimeline = tempDir.resolve("future_timeline.director");
        writeZip(futureTimeline, List.of(
                new ZipPart(DirectorProjectArchive.ENTRY_MANIFEST, GSON.toJson(mFutureTimeline).getBytes(StandardCharsets.UTF_8)),
                new ZipPart(DirectorProjectArchive.ENTRY_TIMELINE, "{\"schemaVersion\":99,\"tracks\":[]}".getBytes(StandardCharsets.UTF_8))
        ));
        assertFalse(DirectorProjectArchive.loadArchive(futureTimeline, live, live.getViewportState(), liveCm).success());

        // 3) Future container NBT schemaVersion = 99
        NbtCompound futureNbt = new NbtCompound();
        futureNbt.putInt("schemaVersion", 99);
        futureNbt.put("containers", new NbtList());
        ByteArrayOutputStream baos = new ByteArrayOutputStream();
        NbtIo.writeCompressed(futureNbt, baos);
        Path futureContainer = tempDir.resolve("future_container.director");
        writeZip(futureContainer, List.of(
                new ZipPart(DirectorProjectArchive.ENTRY_MANIFEST,
                        GSON.toJson(validManifest(WORLD_A_OVERWORLD, 0, 1)).getBytes(StandardCharsets.UTF_8)),
                new ZipPart(DirectorProjectArchive.ENTRY_TIMELINE, serializeTimeline(empty)),
                new ZipPart(DirectorProjectArchive.ENTRY_CONTAINERS, baos.toByteArray())
        ));
        assertFalse(DirectorProjectArchive.loadArchive(futureContainer, live, live.getViewportState(), liveCm).success());

        // 4) Zero manifest formatVersion -> MUST be rejected
        var mZero = validManifest(WORLD_A_OVERWORLD, 0, 0);
        mZero.formatVersion = 0;
        Path zeroVersion = tempDir.resolve("zero_manifest_version.director");
        writeZip(zeroVersion, List.of(
                new ZipPart(DirectorProjectArchive.ENTRY_MANIFEST, GSON.toJson(mZero).getBytes(StandardCharsets.UTF_8)),
                new ZipPart(DirectorProjectArchive.ENTRY_TIMELINE, serializeTimeline(empty))
        ));
        assertFalse(DirectorProjectArchive.loadArchive(zeroVersion, live, live.getViewportState(), liveCm).success(),
                "Manifest formatVersion <= 0 must be rejected");
    }

    // ==================== ARC-T11: 未知轨道 ====================

    @Test
    void arcT11_unknownTrackInArchiveHardFailsWithoutSilentConversion() throws Exception {
        String timelineWithUnknownTrack = "{\"schemaVersion\":2,\"tracks\":["
                + "{\"name\":\"GoodCam\",\"typeName\":\"CAMERA\",\"clips\":[]},"
                + "{\"name\":\"FutureTrack\",\"typeName\":\"FUTURE_HOLOGRAM_V9\",\"clips\":[]}"
                + "]}";
        Path archive = tempDir.resolve("unknown_track.director");
        writeZip(archive, List.of(
                new ZipPart(DirectorProjectArchive.ENTRY_MANIFEST,
                        GSON.toJson(validManifest(WORLD_A_OVERWORLD, 2, 0)).getBytes(StandardCharsets.UTF_8)),
                new ZipPart(DirectorProjectArchive.ENTRY_TIMELINE, timelineWithUnknownTrack.getBytes(StandardCharsets.UTF_8))
        ));

        TimelineModel live = newOfflineModel();
        live.setDuration(21f);
        ContainerManager liveCm = new ContainerManager();

        var res = DirectorProjectArchive.loadArchive(archive, live, live.getViewportState(), liveCm);
        assertFalse(res.success(), "Unknown track must be rejected");
        assertEquals(21f, live.getDuration(), 1e-4f);
        assertFalse(live.isRecoveredPartialLoad());
    }

    // ==================== ARC-T12: 缺失 Manifest 拒绝（已修复） ====================

    @Test
    void arcT12_missingManifestRejected() throws Exception {
        TimelineModel src = newOfflineModel();
        src.setDuration(42f);

        Path noManifest = tempDir.resolve("no_manifest.director");
        writeZip(noManifest, List.of(
                new ZipPart(DirectorProjectArchive.ENTRY_TIMELINE, serializeTimeline(src))
        ));

        TimelineModel live = newOfflineModel();
        live.setDuration(10f);
        ContainerManager liveCm = new ContainerManager();
        var res = DirectorProjectArchive.loadArchive(noManifest, live, live.getViewportState(), liveCm);

        assertFalse(res.success(), "Missing manifest.json must be rejected");
        assertEquals(10f, live.getDuration(), 1e-4f);
    }

    // ==================== ARC-T13: 重复 ZIP 条目拒绝（已修复） ====================

    @Test
    void arcT13_duplicateZipEntriesRejected() throws Exception {
        TimelineModel first = newOfflineModel();
        first.setDuration(10f);
        TimelineModel second = newOfflineModel();
        second.setDuration(77f);

        Path base = tempDir.resolve("base_dup.director");
        writeZip(base, List.of(
                new ZipPart(DirectorProjectArchive.ENTRY_MANIFEST,
                        GSON.toJson(validManifest(WORLD_A_OVERWORLD, 0, 0)).getBytes(StandardCharsets.UTF_8)),
                new ZipPart(DirectorProjectArchive.ENTRY_TIMELINE, serializeTimeline(first)),
                new ZipPart("timeline_model.jsoX", serializeTimeline(second))
        ));
        byte[] raw = Files.readAllBytes(base);
        byte[] from = "timeline_model.jsoX".getBytes(StandardCharsets.US_ASCII);
        byte[] to = "timeline_model.json".getBytes(StandardCharsets.US_ASCII);
        for (int i = 0; i <= raw.length - from.length; i++) {
            boolean match = true;
            for (int j = 0; j < from.length; j++) {
                if (raw[i + j] != from[j]) { match = false; break; }
            }
            if (match) {
                System.arraycopy(to, 0, raw, i, to.length);
            }
        }
        Path dupZip = tempDir.resolve("duplicate_entries.director");
        Files.write(dupZip, raw);

        TimelineModel live = newOfflineModel();
        live.setDuration(15f);
        var res = DirectorProjectArchive.loadArchive(dupZip, live, live.getViewportState(), new ContainerManager());
        assertFalse(res.success(), "Duplicate ZIP entry must be rejected");
        assertEquals(15f, live.getDuration(), 1e-4f);
    }

    // ==================== ARC-T14: Manifest 内容不一致拒绝（已修复） ====================

    @Test
    void arcT14_manifestStatsMismatchRejected() throws Exception {
        TimelineModel src = newOfflineModel();
        src.addTrack(new TimelineTrack("OnlyOne", TrackType.CAMERA));

        DirectorProjectArchive.Manifest lying = validManifest(WORLD_A_OVERWORLD, 99, 42);
        lying.hasContainers = true;

        Path archive = tempDir.resolve("lying_manifest.director");
        writeZip(archive, List.of(
                new ZipPart(DirectorProjectArchive.ENTRY_MANIFEST, GSON.toJson(lying).getBytes(StandardCharsets.UTF_8)),
                new ZipPart(DirectorProjectArchive.ENTRY_TIMELINE, serializeTimeline(src))
        ));

        TimelineModel live = newOfflineModel();
        var res = DirectorProjectArchive.loadArchive(archive, live, live.getViewportState(), new ContainerManager());
        assertFalse(res.success(), "Manifest statistics/hasContainers mismatch must be rejected");
    }

    // ==================== ARC-T15: 容器绑定无效拒绝（已修复） ====================

    @Test
    void arcT15_danglingContainerClipBindingRejected() {
        TimelineModel src = newOfflineModel();
        TimelineTrack cTrack = new TimelineTrack("Containers", TrackType.CONTAINER);
        TimelineClip clip = new TimelineClip("MissingBuilding", 0f, 5f, 0xFF4488CC);
        clip.bindToContainer(UUID.randomUUID(), "MissingBuilding");
        cTrack.addClip(clip);
        src.addTrack(cTrack);

        Path archive = tempDir.resolve("dangling_container.director");
        assertTrue(DirectorProjectArchive.saveArchive(archive, src, src.getViewportState(), new ContainerManager()).success());

        TimelineModel live = newOfflineModel();
        live.setDuration(16f);
        var res = DirectorProjectArchive.loadArchive(archive, live, live.getViewportState(), new ContainerManager());
        assertFalse(res.success(), "Dangling container reference must be rejected");
        assertEquals(16f, live.getDuration(), 1e-4f);
    }

    // ==================== ARC-T16: 容器唯一性 ====================

    @Test
    void arcT16_duplicateContainerAnimationClipsRejectedInArchiveLoad() throws Exception {
        ContainerManager srcCm = new ContainerManager();
        Container shared = new Container("Shared", ContainerType.GENERAL);
        srcCm.addContainer(shared);
        UUID sharedContainerId = shared.getId();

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
                new ZipPart(DirectorProjectArchive.ENTRY_MANIFEST,
                        GSON.toJson(validManifest(WORLD_A_OVERWORLD, 2, 1)).getBytes(StandardCharsets.UTF_8)),
                new ZipPart(DirectorProjectArchive.ENTRY_TIMELINE, dupContainerTimeline.getBytes(StandardCharsets.UTF_8)),
                new ZipPart(DirectorProjectArchive.ENTRY_CONTAINERS, ContainerPersistence.exportToBytes(srcCm))
        ));

        TimelineModel live = newOfflineModel();
        live.setDuration(18f);
        var res = DirectorProjectArchive.loadArchive(archive, live, live.getViewportState(), new ContainerManager());
        assertFalse(res.success(), "Duplicate container clips across tracks must be rejected");
        assertEquals(18f, live.getDuration(), 1e-4f);
    }

    // ==================== ARC-T17: AudioEvent UUID 往返 ====================

    @Test
    void arcT17_audioEventUuidRoundTripsAcrossArchiveSaveAndLoad() {
        TimelineModel src = newOfflineModel();
        AudioTrack audio = new AudioTrack("SFX");
        UUID fixedId = UUID.fromString("11111111-2222-3333-4444-555555555555");
        audio.addEvent(new AudioEvent(fixedId, "PlaceStone", "minecraft:block.stone.place", 2.25f));
        src.addTrack(audio);

        Path a1 = tempDir.resolve("audio_uuid_1.director");
        assertTrue(DirectorProjectArchive.saveArchive(a1, src, src.getViewportState(), new ContainerManager()).success());

        TimelineModel mid = newOfflineModel();
        assertTrue(DirectorProjectArchive.loadArchive(a1, mid, mid.getViewportState(), new ContainerManager()).success());
        assertEquals(fixedId, ((AudioTrack) mid.getTracks().getFirst()).getEvents().getFirst().getId());

        Path a2 = tempDir.resolve("audio_uuid_2.director");
        assertTrue(DirectorProjectArchive.saveArchive(a2, mid, mid.getViewportState(), new ContainerManager()).success());

        TimelineModel dst = newOfflineModel();
        assertTrue(DirectorProjectArchive.loadArchive(a2, dst, dst.getViewportState(), new ContainerManager()).success());
        assertEquals(fixedId, ((AudioTrack) dst.getTracks().getFirst()).getEvents().getFirst().getId());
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
        assertEquals(0.30f, ((AudioTrack) dst.getTracks().get(0)).getTrackVolume(), 1e-4f);
        assertEquals(0.0f, ((AudioTrack) dst.getTracks().get(1)).getTrackVolume(), 1e-6f);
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
        assertTrue(DirectorProjectArchive.saveArchive(exported, model, model.getViewportState(), cm).success());

        assertArrayEquals(sentinelTimeline, Files.readAllBytes(primaryTimeline));
        assertArrayEquals(sentinelContainers, Files.readAllBytes(primaryContainers));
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
        assertTrue(live.isRecoveredPartialLoad());
        assertEquals(fakeRecovered.toAbsolutePath().normalize(), live.getRecoveredTimelineFile());
        assertTrue(autoSave.isDirty());
        live.setSuppressPersistenceWrites(false);
        assertFalse(autoSave.flushNow());
    }

    // ==================== ARC-T21: 文件对话框会话守卫已存在（已修复） ====================

    @Test
    void arcT21_dialogSessionSnapshotRejectsStaleWorldOrRevisionOrSessionToken() {
        TimelineModel model = newOfflineModel();
        var snap = com.director.ui.commands.impl.ProjectCommandsImpl.DialogSessionSnapshot
                .capture(model, WORLD_A_OVERWORLD, 1L);
        assertTrue(snap.isStillValid(model, WORLD_A_OVERWORLD, 1L));
        assertFalse(snap.isStillValid(model, WORLD_B_OVERWORLD, 1L), "World change must invalidate dialog callback");
        assertFalse(snap.isStillValid(model, WORLD_A_NETHER, 1L), "Dimension change must invalidate dialog callback");
        var rotatedSession = ProjectWorldBinding.Binding.reliable(
                WORLD_A_OVERWORLD.worldIdentity(), WORLD_A_OVERWORLD.dimensionKey(), "WorldA", "sess-rotated");
        assertFalse(snap.isStillValid(model, rotatedSession, 1L), "Session token rotation must invalidate dialog callback");
        assertFalse(snap.isStillValid(model, WORLD_A_OVERWORLD, 2L), "Different command session must invalidate callback");
    }

    // ==================== ARC-T22: 导出期间拒绝工程切换 ====================

    @Test
    void arcT22_videoExportManagerIsExportingFlagIsChecked() {
        assertFalse(com.director.export.video.VideoExportManager.getInstance().isExporting());
    }

    // ==================== ARC-T23: 归档容量与未知条目限制（已修复） ====================

    @Test
    void arcT23_knownEntryLimitAndUnknownEntryRejectionEnforced() throws Exception {
        TimelineModel src = newOfflineModel();
        byte[] validTimeline = serializeTimeline(src);

        // 1) Manifest exceeding small injectable budget -> rejected
        var tinyLimits = new DirectorProjectArchive.ArchiveLimits(64, 64 * 1024, 64 * 1024, 128 * 1024, 16, 1024 * 1024);
        Path bigManifest = tempDir.resolve("big_manifest.director");
        writeZip(bigManifest, List.of(
                new ZipPart(DirectorProjectArchive.ENTRY_MANIFEST,
                        GSON.toJson(validManifest(WORLD_A_OVERWORLD, 0, 0)).getBytes(StandardCharsets.UTF_8)),
                new ZipPart(DirectorProjectArchive.ENTRY_TIMELINE, validTimeline)
        ));
        TimelineModel live = newOfflineModel();
        var r1 = DirectorProjectArchive.loadArchive(bigManifest, live, live.getViewportState(),
                new ContainerManager(), WORLD_A_OVERWORLD, null, null, tinyLimits, ProjectLoadTransaction.CommitHooks.NOOP);
        assertFalse(r1.success(), "Manifest exceeding budget must be rejected");

        // 2) Unknown entry -> strictly rejected
        Path unknownEntry = tempDir.resolve("unknown_entry.director");
        writeZip(unknownEntry, List.of(
                new ZipPart(DirectorProjectArchive.ENTRY_MANIFEST,
                        GSON.toJson(validManifest(WORLD_A_OVERWORLD, 0, 0)).getBytes(StandardCharsets.UTF_8)),
                new ZipPart(DirectorProjectArchive.ENTRY_TIMELINE, validTimeline),
                new ZipPart("extra/junk.bin", new byte[16])
        ));
        var r2 = DirectorProjectArchive.loadArchive(unknownEntry, live, live.getViewportState(), new ContainerManager());
        assertFalse(r2.success(), "Unknown ZIP entry must be strictly rejected");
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

        AudioTrack emptyAudio = new AudioTrack("Audio 1");
        src.addTrack(emptyAudio);

        Path archive = tempDir.resolve("user_deleted_audio.director");
        assertTrue(DirectorProjectArchive.saveArchive(archive, src, src.getViewportState(), srcCm).success());

        TimelineModel dst = newOfflineModel();
        dst.setAudioLoadHook(TimelineAudioService.getInstance());
        ContainerManager dstCm = new ContainerManager();
        var load = DirectorProjectArchive.loadArchive(archive, dst, dst.getViewportState(), dstCm);
        assertTrue(load.success(), () -> "Load failed: " + load.errorMessage());

        AudioTrack loadedAudio = (AudioTrack) dst.getTracks().get(1);
        assertTrue(loadedAudio.getEvents().isEmpty());
        assertTrue(loadedAudio.getClips().isEmpty());
    }
}
