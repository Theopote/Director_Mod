package com.director.timeline.persistence;

import com.director.core.DirectorServices;
import com.director.core.container.Container;
import com.director.core.container.ContainerManager;
import com.director.core.container.ContainerType;
import com.director.core.container.persistence.ContainerPersistence;
import com.director.lighting.LightTimelineClip;
import com.director.lighting.PointLight;
import com.director.persistence.DirectorProjectArchive;
import com.director.persistence.PersistenceSaveStatus;
import com.director.persistence.ProjectLoadTransaction;
import com.director.persistence.ProjectWorldBinding;
import com.director.timeline.model.TimelineClip;
import com.director.timeline.model.TimelineInterpolation;
import com.director.timeline.model.TimelineModel;
import com.director.timeline.model.TimelineTrack;
import com.director.timeline.model.TimelineViewportState;
import com.director.timeline.model.TrackType;
import com.director.timeline.model.audio.AudioClipKeyframe;
import com.director.timeline.model.audio.AudioEvent;
import com.director.timeline.model.audio.AudioTimelineClip;
import com.director.timeline.model.audio.AudioTrack;
import com.director.timeline.model.camera.CameraKeyframe;
import com.director.timeline.model.camera.path.CustomPathClip;
import com.director.timeline.model.season.SeasonKeyframe;
import com.director.timeline.model.time.TimeKeyframe;
import com.director.timeline.model.weather.WeatherKeyframe;
import com.director.ui.timeline.audio.TimelineAudioService;
import com.director.ui.timeline.state.AutoSaveManager;
import com.director.util.WorldIdentifier;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import net.minecraft.util.math.BlockPos;
import org.joml.Vector3f;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Phase 2.7.4.1-R2: 时间线类型感知序列化与容量优化功能回归测试（CAP-T01 ~ CAP-T26）。
 * 性能测量已独立分离至 {@link Phase2741R2CapacityBenchmarkTest}，本测试套件不含易抖动毫秒硬断言。
 */
class Phase2741R2SerializationCapacityTest {

    private static final ProjectWorldBinding.Binding WORLD_R2 = ProjectWorldBinding.Binding.reliable(
            "world-uuid:88880000-0000-0000-0000-000000000001", "minecraft:overworld", "R2World", "sess-r2");

    @TempDir
    Path tempDir;

    @BeforeAll
    static void init() {
        DirectorServices.initialize();
    }

    @BeforeEach
    void setUp() {
        ProjectWorldBinding.overrideForTesting(WORLD_R2);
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

    private JsonObject firstKeyframeJson(TimelineModel model) {
        String json = TimelineModelPersistence.toCompactJson(
                TimelineModelPersistence.toDTO(model, model.getViewportState()));
        JsonObject root = JsonParser.parseString(json).getAsJsonObject();
        return root.getAsJsonArray("tracks").get(0).getAsJsonObject()
                .getAsJsonArray("automationKeyframes").get(0).getAsJsonObject();
    }

    // ==================== CAP-T01 ~ CAP-T06: 五类关键帧 + PathClip 类型专属字段序列化 ====================

    @Test
    void capT01_audioEventSerializesOnlyCommonAndAudioFields() {
        TimelineModel m = newOfflineModel();
        AudioTrack audio = new AudioTrack("SFX");
        AudioEvent ev = new AudioEvent("Place", "minecraft:block.stone.place", 12.5f);
        ev.setVolume(0.8f);
        ev.setPitch(1.25f);
        audio.addEvent(ev);
        m.addTrack(audio);

        JsonObject obj = firstKeyframeJson(m);
        assertEquals("AudioEvent", obj.get("type").getAsString());
        assertTrue(obj.has("id"));
        assertTrue(obj.has("time"));
        assertTrue(obj.has("audioSoundId"));
        assertTrue(obj.has("audioVolume"));
        assertTrue(obj.has("audioPitch"));
        assertTrue(obj.has("audioEnabled"));
        // Must NOT contain irrelevant camera/time/weather/season primitives
        assertFalse(obj.has("dofEnabled"));
        assertFalse(obj.has("worldTimeTicks"));
        assertFalse(obj.has("useNaturalTime"));
        assertFalse(obj.has("rainStrength"));
        assertFalse(obj.has("fogDensity"));
        assertFalse(obj.has("seasonHumidity"));
        assertFalse(obj.has("snowThickness"));
    }

    @Test
    void capT02_cameraKeyframeSerializesOnlyCommonAndCameraFields() {
        TimelineModel m = newOfflineModel();
        TimelineTrack cam = new TimelineTrack("Camera", TrackType.CAMERA);
        CameraKeyframe kf = new CameraKeyframe("Shot1", 2.0f);
        kf.setPosition(new Vector3f(1f, 70f, -5f));
        kf.setRotation(new Vector3f(15f, 90f, 0f));
        kf.setFov(55f);
        kf.setDepthOfFieldEnabled(true);
        cam.addAutomationKeyframe(kf);
        m.addTrack(cam);

        JsonObject obj = firstKeyframeJson(m);
        assertEquals("CameraKeyframe", obj.get("type").getAsString());
        assertTrue(obj.has("position"));
        assertTrue(obj.has("rotation"));
        assertTrue(obj.has("fov"));
        assertTrue(obj.has("dofEnabled"));
        assertFalse(obj.has("audioVolume"));
        assertFalse(obj.has("worldTimeTicks"));
        assertFalse(obj.has("rainStrength"));
        assertFalse(obj.has("seasonHumidity"));
    }

    @Test
    void capT03_timeKeyframeSerializesOnlyCommonAndTimeFields() {
        TimelineModel m = newOfflineModel();
        TimelineTrack t = new TimelineTrack("Time", TrackType.TIME);
        TimeKeyframe tk = new TimeKeyframe("Noon", 5.0f);
        tk.setWorldTimeTicks(6000L);
        tk.setUseNaturalTime(false);
        tk.setSunElevation(45f);
        tk.setSunAzimuth(180f);
        t.addAutomationKeyframe(tk);
        m.addTrack(t);

        JsonObject obj = firstKeyframeJson(m);
        assertEquals("TimeKeyframe", obj.get("type").getAsString());
        assertTrue(obj.has("worldTimeTicks"));
        assertTrue(obj.has("useNaturalTime"));
        assertTrue(obj.has("sunElevation"));
        assertTrue(obj.has("sunAzimuth"));
        assertFalse(obj.has("audioVolume"));
        assertFalse(obj.has("dofEnabled"));
        assertFalse(obj.has("rainStrength"));
        assertFalse(obj.has("snowThickness"));
    }

    @Test
    void capT04_weatherKeyframeSerializesOnlyCommonAndWeatherFields() {
        TimelineModel m = newOfflineModel();
        TimelineTrack w = new TimelineTrack("Weather", TrackType.WEATHER);
        WeatherKeyframe wk = new WeatherKeyframe("Storm", 4.0f);
        wk.setRainStrength(0.9f);
        wk.setThunderStrength(0.7f);
        wk.setVisualOnlyThunder(false);
        wk.setWindDirectionDegrees(215f);
        w.addAutomationKeyframe(wk);
        m.addTrack(w);

        JsonObject obj = firstKeyframeJson(m);
        assertEquals("WeatherKeyframe", obj.get("type").getAsString());
        assertTrue(obj.has("rainStrength"));
        assertTrue(obj.has("thunderStrength"));
        assertTrue(obj.has("visualOnlyThunder"));
        assertTrue(obj.has("windDirectionDegrees"));
        assertFalse(obj.has("audioVolume"));
        assertFalse(obj.has("dofEnabled"));
        assertFalse(obj.has("worldTimeTicks"));
        assertFalse(obj.has("seasonHumidity"));
    }

    @Test
    void capT05_seasonKeyframeSerializesOnlyCommonAndSeasonFields() {
        TimelineModel m = newOfflineModel();
        TimelineTrack s = new TimelineTrack("Season", TrackType.SEASON);
        SeasonKeyframe sk = new SeasonKeyframe("Winter", 8.0f);
        sk.setHumidity(0.25f);
        sk.setSnowlineHeight(64f);
        sk.setSnowAmount(0.8f);
        sk.setSnowThickness(3);
        sk.setFreezeStrength(0.9f);
        s.addAutomationKeyframe(sk);
        m.addTrack(s);

        JsonObject obj = firstKeyframeJson(m);
        assertEquals("SeasonKeyframe", obj.get("type").getAsString());
        assertTrue(obj.has("seasonHumidity"));
        assertTrue(obj.has("seasonHumiditySet"));
        assertTrue(obj.has("snowThickness"));
        assertTrue(obj.has("freezeStrength"));
        assertFalse(obj.has("audioVolume"));
        assertFalse(obj.has("dofEnabled"));
        assertFalse(obj.has("worldTimeTicks"));
        assertFalse(obj.has("rainStrength"));
    }

    @Test
    void capT06_pathClipCameraKeyframesUseTypeAwareSerializationAndRoundTrip() throws Exception {
        TimelineModel src = newOfflineModel();
        TimelineTrack cam = new TimelineTrack("Camera", TrackType.CAMERA);
        CustomPathClip path = new CustomPathClip("Fly", 0f, 10f);
        CameraKeyframe p0 = new CameraKeyframe("P0", 0f);
        p0.setPosition(new Vector3f(0f, 65f, 0f));
        p0.setFov(60f);
        CameraKeyframe p1 = new CameraKeyframe("P1", 10f);
        p1.setPosition(new Vector3f(20f, 80f, 15f));
        p1.setFov(85f);
        path.addKeyframe(p0);
        path.addKeyframe(p1);
        cam.addCameraPathClip(path);
        src.addTrack(cam);

        String json = TimelineModelPersistence.toCompactJson(
                TimelineModelPersistence.toDTO(src, src.getViewportState()));
        JsonObject pk0 = JsonParser.parseString(json).getAsJsonObject()
                .getAsJsonArray("tracks").get(0).getAsJsonObject()
                .getAsJsonArray("pathClips").get(0).getAsJsonObject()
                .getAsJsonArray("cameraKeyframes").get(0).getAsJsonObject();
        assertEquals("CameraKeyframe", pk0.get("type").getAsString());
        assertFalse(pk0.has("rainStrength"));
        assertFalse(pk0.has("audioVolume"));

        Path f = tempDir.resolve("pathclip.json");
        assertTrue(TimelineModelPersistence.saveToFile(src, src.getViewportState(), f));
        TimelineModel dst = newOfflineModel();
        TimelineModelPersistence.loadFromFile(dst, dst.getViewportState(), f);
        CustomPathClip loaded = (CustomPathClip) dst.getTracks().getFirst().getCameraPathClips().getFirst();
        assertEquals(2, loaded.getKeyframes().size());
        assertEquals(85f, loaded.getKeyframes().get(1).getFov(), 1e-4f);
        assertEquals(20f, loaded.getKeyframes().get(1).getPosition().x, 1e-4f);
    }

    // ==================== CAP-T07 ~ CAP-T12: 零值/false保留、UUID、音频关联、音量、用户删除 ====================

    @Test
    void capT07_capT09_capT10_capT11_zeroAndFalseValuesStableUuidAudioLinksAndVolumesRoundTrip() throws Exception {
        TimelineModel src = newOfflineModel();
        UUID containerId = UUID.randomUUID();
        TimelineTrack cTrack = new TimelineTrack("Containers", TrackType.CONTAINER);
        TimelineClip cClip = new TimelineClip("Tower", 1f, 5f, 0xFF336699);
        cClip.bindToContainer(containerId, "Tower");
        cTrack.addClip(cClip);
        src.addTrack(cTrack);

        AudioTrack a1 = new AudioTrack("MutedZero");
        a1.setTrackVolume(0.0f);
        a1.setMuted(true);
        a1.setSolo(false);
        UUID fixedEvId = UUID.fromString("aaaaaaaa-1111-2222-3333-444444444444");
        AudioEvent ev = new AudioEvent(fixedEvId, "ZeroEv", "minecraft:block.wood.place", 0.0f);
        ev.setVolume(0.0f);
        ev.setPitch(0.5f);
        ev.setEnabled(false);
        a1.addEvent(ev);
        AudioTimelineClip aClip = new AudioTimelineClip("TowerAudio", 1f, 5f, 0xFF44AA66);
        aClip.setSourceClipId(cClip.getClipId());
        aClip.bindToContainer(containerId, "Tower");
        aClip.addKeyframe(new AudioClipKeyframe(1f, TimelineInterpolation.LINEAR, 0.0f));
        a1.addClip(aClip);
        src.addTrack(a1);

        AudioTrack a2 = new AudioTrack("SoloTrack");
        a2.setTrackVolume(0.45f);
        a2.setSolo(true);
        src.addTrack(a2);

        Path f = tempDir.resolve("audio_full.json");
        assertTrue(TimelineModelPersistence.saveToFile(src, src.getViewportState(), f));

        TimelineModel dst = newOfflineModel();
        TimelineModelPersistence.loadFromFile(dst, dst.getViewportState(), f);
        AudioTrack la1 = (AudioTrack) dst.getTracks().get(1);
        assertEquals(0.0f, la1.getTrackVolume(), 1e-6f);
        assertTrue(la1.isMuted());
        assertFalse(la1.isSolo());
        AudioEvent lev = la1.getEvents().getFirst();
        assertEquals(fixedEvId, lev.getId());
        assertEquals(0.0f, lev.getStartTime(), 1e-6f);
        assertEquals(0.0f, lev.getVolume(), 1e-6f);
        assertEquals(0.5f, lev.getPitch(), 1e-4f);
        assertFalse(lev.isEnabled());

        AudioTimelineClip laClip = (AudioTimelineClip) la1.getClips().getFirst();
        assertEquals(cClip.getClipId(), laClip.getSourceClipId());
        assertEquals(containerId, laClip.getBoundContainerId());

        AudioTrack la2 = (AudioTrack) dst.getTracks().get(2);
        assertEquals(0.45f, la2.getTrackVolume(), 1e-4f);
        assertTrue(la2.isSolo());
    }

    @Test
    void capT12_userDeletedAudioDoesNotRegenerateAfterTypeAwareSaveLoad() throws Exception {
        TimelineModel src = newOfflineModel();
        TimelineTrack cTrack = new TimelineTrack("Build", TrackType.CONTAINER);
        TimelineClip clip = new TimelineClip("House", 0f, 5f, 0xFF4488CC);
        clip.bindToContainer(UUID.randomUUID(), "House");
        cTrack.addClip(clip);
        src.addTrack(cTrack);
        src.addTrack(new AudioTrack("Audio 1")); // empty after user deleted audio

        Path f = tempDir.resolve("deleted_audio.json");
        assertTrue(TimelineModelPersistence.saveToFile(src, src.getViewportState(), f));

        TimelineModel dst = newOfflineModel();
        dst.setAudioLoadHook(TimelineAudioService.getInstance());
        TimelineModelPersistence.loadFromFile(dst, dst.getViewportState(), f);
        AudioTrack loaded = (AudioTrack) dst.getTracks().get(1);
        assertTrue(loaded.getEvents().isEmpty());
        assertTrue(loaded.getClips().isEmpty());
    }

    // ==================== CAP-T08, CAP-T13, CAP-T14, CAP-T15, CAP-T16: 兼容性、迁移、混合语义、未知类型 ====================

    @Test
    void capT08_capT13_capT14_legacyPrettyJsonMissingFieldsAndSchemaV0V1Migration() throws Exception {
        // Legacy pretty-printed Schema v0 JSON with full fields + missing optional fields
        String legacyV0 = "{\n"
                + "  \"schemaVersion\": 0,\n"
                + "  \"duration\": 40.0,\n"
                + "  \"tracks\": [\n"
                + "    {\n"
                + "      \"name\": \"Audio 1\",\n"
                + "      \"typeName\": \"AUDIO\",\n"
                + "      \"clips\": [],\n"
                + "      \"automationKeyframes\": [\n"
                + "        {\n"
                + "          \"type\": \"AudioEvent\",\n"
                + "          \"time\": 3.5,\n"
                + "          \"audioSoundId\": \"minecraft:block.stone.place\",\n"
                + "          \"audioVolume\": 0.7,\n"
                + "          \"audioPitch\": 1.1,\n"
                + "          \"audioEnabled\": true,\n"
                + "          \"dofEnabled\": false,\n"
                + "          \"rainStrength\": 0.0\n"
                + "        }\n"
                + "      ]\n"
                + "    }\n"
                + "  ]\n"
                + "}";
        Path f = tempDir.resolve("legacy_v0.json");
        Files.writeString(f, legacyV0, StandardCharsets.UTF_8);

        TimelineModel dst = newOfflineModel();
        TimelineModelPersistence.loadFromFile(dst, dst.getViewportState(), f);
        assertEquals(40f, dst.getDuration(), 1e-4f);
        AudioTrack at = (AudioTrack) dst.getTracks().getFirst();
        assertEquals(1.0f, at.getTrackVolume(), 1e-4f); // missing audioTrackVolume -> default 1.0f
        assertEquals(1, at.getEvents().size());
        assertEquals(0.7f, at.getEvents().getFirst().getVolume(), 1e-4f);

        // Migration re-saved file in schemaVersion=2 AND type-aware compact format!
        String migrated = Files.readString(f, StandardCharsets.UTF_8);
        assertTrue(migrated.contains("\"schemaVersion\":2"));
        assertFalse(migrated.contains("\"rainStrength\""), "Migrated AudioEvent must use type-aware compact JSON");
    }

    @Test
    void capT15_capT25_mixedProjectSaveLoadSaveSemanticConsistency() throws Exception {
        TimelineModel src = newOfflineModel();
        src.setDuration(55f);

        AudioTrack a = new AudioTrack("Audio");
        a.setTrackVolume(0.6f);
        AudioEvent ev = new AudioEvent("Hit", "minecraft:block.stone.break", 2.5f);
        ev.setVolume(0.9f);
        ev.setPitch(0.8f);
        a.addEvent(ev);
        src.addTrack(a);

        TimelineTrack cam = new TimelineTrack("Cam", TrackType.CAMERA);
        CameraKeyframe ck = new CameraKeyframe("C0", 1.0f);
        ck.setPosition(new Vector3f(10f, 70f, -20f));
        ck.setRotation(new Vector3f(5f, 120f, 2f));
        ck.setFov(50f);
        ck.setKeyType(CameraKeyframe.KeyType.HOLD);
        cam.setCameraCutTimes(List.of(1.0f));
        ck.setDepthOfFieldEnabled(true);
        ck.setFocusDistance(12f);
        ck.setAperture(2.8f);
        cam.addAutomationKeyframe(ck);
        src.addTrack(cam);

        TimelineTrack tt = new TimelineTrack("Time", TrackType.TIME);
        TimeKeyframe tk = new TimeKeyframe("Sunset", 3.0f);
        tk.setWorldTimeTicks(12500L);
        tk.setUseNaturalTime(true);
        tk.setSunElevation(12f);
        tk.setSunAzimuth(270f);
        tt.addAutomationKeyframe(tk);
        src.addTrack(tt);

        TimelineTrack wt = new TimelineTrack("Weather", TrackType.WEATHER);
        WeatherKeyframe wk = new WeatherKeyframe("Rain", 4.0f);
        wk.setRainStrength(0.8f);
        wk.setSnowStrength(0.1f);
        wk.setWindStrength(0.6f);
        wk.setWindDirectionDegrees(135f);
        wk.setCloudDensity(0.7f);
        wt.addAutomationKeyframe(wk);
        src.addTrack(wt);

        TimelineTrack st = new TimelineTrack("Season", TrackType.SEASON);
        SeasonKeyframe sk = new SeasonKeyframe("Autumn", 5.0f);
        sk.setHumidity(0.35f);
        sk.setSnowlineHeight(80f);
        sk.setSnowThickness(2);
        sk.setFreezeStrength(0.4f);
        st.addAutomationKeyframe(sk);
        src.addTrack(st);

        // Save 1 -> Load 1 -> Save 2 -> Load 2 (CAP-T15 + CAP-T25)
        Path f1 = tempDir.resolve("mixed1.json");
        Path f2 = tempDir.resolve("mixed2.json");
        assertTrue(TimelineModelPersistence.saveToFile(src, src.getViewportState(), f1));
        TimelineModel m1 = newOfflineModel();
        TimelineModelPersistence.loadFromFile(m1, m1.getViewportState(), f1);
        assertTrue(TimelineModelPersistence.saveToFile(m1, m1.getViewportState(), f2));
        TimelineModel m2 = newOfflineModel();
        TimelineModelPersistence.loadFromFile(m2, m2.getViewportState(), f2);

        // Compare semantic model fields after double round-trip
        assertEquals(ev.getId(), ((AudioTrack) m2.getTracks().get(0)).getEvents().getFirst().getId());
        CameraKeyframe lck = (CameraKeyframe) m2.getTracks().get(1).getAutomationKeyframes().getFirst();
        assertEquals(CameraKeyframe.KeyType.HOLD, lck.getKeyType());
        assertTrue(m2.getTracks().get(1).getCameraCutTimes().contains(1.0f));
        assertTrue(lck.isDepthOfFieldEnabled());
        assertEquals(12f, lck.getFocusDistance(), 1e-4f);
        TimeKeyframe ltk = (TimeKeyframe) m2.getTracks().get(2).getAutomationKeyframes().getFirst();
        assertEquals(12500L, ltk.getWorldTimeTicks());
        assertTrue(ltk.isUseNaturalTime());
        WeatherKeyframe lwk = (WeatherKeyframe) m2.getTracks().get(3).getAutomationKeyframes().getFirst();
        assertEquals(0.8f, lwk.getRainStrength(), 1e-4f);
        assertEquals(135f, lwk.getWindDirectionDegrees(), 1e-4f);
        SeasonKeyframe lsk = (SeasonKeyframe) m2.getTracks().get(4).getAutomationKeyframes().getFirst();
        assertEquals(0.35f, lsk.getHumidity(), 1e-4f);
        assertEquals(2, lsk.getSnowThickness());
    }

    @Test
    void capT16_unknownKeyframeTypeNotSilentlyConvertedAndPreservesRecoveryProtection() throws Exception {
        String jsonWithUnknownKf = "{\"schemaVersion\":2,\"tracks\":[{\"name\":\"Audio 1\",\"typeName\":\"AUDIO\","
                + "\"clips\":[],\"automationKeyframes\":[{\"type\":\"FutureParticleEvent\",\"time\":1.0}]}]}";
        Path f = tempDir.resolve("unknown_kf.json");
        Files.writeString(f, jsonWithUnknownKf, StandardCharsets.UTF_8);

        TimelineModel dst = newOfflineModel();
        TimelineModelPersistence.loadFromFile(dst, dst.getViewportState(), f);
        assertTrue(dst.isRecoveredPartialLoad(), "Unknown keyframe type must trigger partial recovery protection");
        assertTrue(TimelineModelPersistence.isSaveGuardBlocked(f), "SAVE_GUARD must remain locked");
        TimelineModelPersistence.clearSaveGuard(f);
    }

    // ==================== CAP-T17 ~ CAP-T24, CAP-T26: 容量验证、超限保护、工程包回归 ====================

    @Test
    void capT17_10kAudioEventsStaysFarBelowOldSizeAndRoundTrips() throws Exception {
        TimelineModel m = newOfflineModel();
        AudioTrack audio = new AudioTrack("Audio 1");
        for (int i = 0; i < 10_000; i++) {
            audio.addEvent(new AudioEvent("B" + i, "minecraft:block.stone.place", i * 0.01f));
        }
        m.addTrack(audio);
        Path f = tempDir.resolve("audio_10k.json");
        assertTrue(TimelineModelPersistence.saveToFile(m, m.getViewportState(), f));
        long bytes = Files.size(f);
        // Before optimization: ~8.08 MiB. After type-aware optimization: ~2.2 MiB (well under 3.5 MiB!)
        assertTrue(bytes < 3_500_000L, "Expected 10k AudioEvents < 3.5 MB, got " + bytes);

        TimelineModel dst = newOfflineModel();
        TimelineModelPersistence.loadFromFile(dst, dst.getViewportState(), f);
        assertEquals(10_000, ((AudioTrack) dst.getTracks().getFirst()).getEvents().size());
    }

    @Test
    void capT20_capT21_saveFailureProtectsExistingFileAndKeepsDirtyState() throws Exception {
        Path f = tempDir.resolve("existing_good.json");
        byte[] sentinel = "{\"schemaVersion\":2,\"duration\":33.0,\"tracks\":[]}".getBytes(StandardCharsets.UTF_8);
        Files.write(f, sentinel);

        TimelineModel live = new TimelineModel(new TimelineViewportState(), false);
        live.setSuppressPersistenceWrites(false);
        live.markRecoveredPartialLoad(f); // blocks unconfirmed primary overwrite
        AutoSaveManager autoSave = new AutoSaveManager(live);
        autoSave.markDirty();

        assertFalse(autoSave.flushNow(), "Blocked save must fail");
        assertTrue(autoSave.isDirty(), "Failed save must preserve dirty state");
        assertArrayEquals(sentinel, Files.readAllBytes(f), "Failed save must leave existing file untouched");
    }

    @Test
    void capT22_capT23_capT24_capT26_directorArchiveUsesTypeAwareTimelineAndPreservesTransactionAndOtherDomains() throws Exception {
        Path directorDir = tempDir.resolve("arc_world").resolve("director");
        Files.createDirectories(directorDir);

        TimelineModel src = newOfflineModel();
        AudioTrack audio = new AudioTrack("ArchiveAudio");
        audio.setTrackVolume(0.5f);
        for (int i = 0; i < 500; i++) {
            audio.addEvent(new AudioEvent("Ev" + i, "minecraft:block.stone.place", i * 0.05f));
        }
        src.addTrack(audio);

        ContainerManager srcCm = new ContainerManager();
        Container box = new Container("Box", ContainerType.GENERAL);
        box.addBlocks(List.of(new BlockPos(0, 64, 0)));
        srcCm.addContainer(box);

        Path archive = tempDir.resolve("type_aware.director");
        var save = DirectorProjectArchive.saveArchive(archive, src, src.getViewportState(), srcCm);
        assertTrue(save.success());

        TimelineModel dst = newOfflineModel();
        ContainerManager dstCm = new ContainerManager();
        var load = DirectorProjectArchive.loadArchive(save.savedPath(), dst, dst.getViewportState(), dstCm,
                WORLD_R2, directorDir, null, DirectorProjectArchive.ArchiveLimits.DEFAULT,
                ProjectLoadTransaction.CommitHooks.NOOP);
        assertTrue(load.success(), () -> "Load failed: " + load.errorMessage());
        assertEquals(500, ((AudioTrack) dst.getTracks().getFirst()).getEvents().size());
        assertEquals(1, dstCm.getContainerCount());

        // CAP-T26: Verify other persistence domain (TransactionJournal) is unaffected by AutomationKeyframeDTO adapter
        assertEquals(ProjectLoadTransaction.RecoveryOutcome.NO_PENDING,
                ProjectLoadTransaction.recoverIncompleteTransaction(directorDir));
    }
}
