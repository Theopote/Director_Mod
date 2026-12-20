package com.director.timeline.persistence;

import com.director.lighting.PointLight;
import com.director.timeline.model.TimelineClip;
import com.director.timeline.model.TimelineModel;
import com.director.timeline.model.TimelineTrack;
import com.director.timeline.model.TimelineViewportState;
import com.director.timeline.model.TrackType;
import com.director.timeline.model.audio.AudioEvent;
import com.director.timeline.model.audio.AudioTrack;
import com.director.timeline.model.camera.CameraKeyframe;
import com.director.timeline.model.camera.path.CustomPathClip;
import com.director.timeline.model.time.TimeKeyframe;
import com.director.timeline.model.weather.WeatherKeyframe;
import com.google.gson.Gson;
import org.joml.Vector3f;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Phase 1.2: production toDTO/fromDTO / file round-trips — semantic equality, not JSON string compare.
 */
class TimelineSerializationRoundTripTest {
    private static final Gson GSON = new Gson();

    @TempDir
    Path tempDir;

    @Test
    void emptyProjectRoundTripsViaDto() {
        TimelineModel source = new TimelineModel(new TimelineViewportState(), false);
        source.setSuppressPersistenceWrites(true);
        TimelineModelPersistence.TimelineDTO dto = TimelineModelPersistence.toDTO(source, source.getViewportState());
        TimelineModel restored = new TimelineModel(new TimelineViewportState(), false);
        restored.setSuppressPersistenceWrites(true);
        TimelineModelPersistence.fromDTO(dto, restored, restored.getViewportState());
        assertTrue(restored.getTracks().isEmpty());
        assertEquals(source.getFrameRate(), restored.getFrameRate(), 1e-5f);
    }

    @Test
    void cameraKeyframeIdentityAndEasingSurviveRoundTrip() {
        TimelineModel source = new TimelineModel(new TimelineViewportState(), false);
        source.setSuppressPersistenceWrites(true);

        TimelineTrack camera = new TimelineTrack("camera", TrackType.CAMERA);
        UUID keyId = UUID.fromString("aaaaaaaa-bbbb-cccc-dddd-eeeeeeeeeeee");
        CameraKeyframe key = new CameraKeyframe(keyId, "K1", 1.5f);
        key.setPosition(new Vector3f(1f, 2f, 3f));
        key.setRotation(new Vector3f(10f, 20f, 30f));
        key.setFov(55f);
        key.setNearPlane(0.2f);
        key.setFarPlane(800f);
        key.setKeyType(CameraKeyframe.KeyType.MANUAL_BEZIER);
        key.setSegmentType(CameraKeyframe.SegmentPathType.BEZIER);
        key.setRotationInterpolation(CameraKeyframe.RotationInterpolation.BEZIER);
        key.setHandleMode(CameraKeyframe.HandleMode.ALIGNED);
        key.setBezierInHandle(new Vector3f(-0.1f, 0.2f, 0f));
        key.setBezierOutHandle(new Vector3f(0.1f, -0.2f, 0f));
        key.setDepthOfFieldEnabled(true);
        key.setFocusDistance(12f);
        key.setAperture(1.8f);
        camera.addAutomationKeyframe(key);

        CustomPathClip path = new CustomPathClip("path", 0f, 5f);
        UUID pathKeyId = UUID.fromString("11111111-2222-3333-4444-555555555555");
        CameraKeyframe pathKey = new CameraKeyframe(pathKeyId, "PK", 2f);
        pathKey.setPosition(new Vector3f(4f, 5f, 6f));
        pathKey.setKeyType(CameraKeyframe.KeyType.HOLD);
        pathKey.setSegmentType(CameraKeyframe.SegmentPathType.STEP);
        path.addKeyframe(pathKey);
        camera.addCameraPathClip(path);
        source.addTrack(camera);

        TimelineModel restored = roundTrip(source);
        TimelineTrack loaded = restored.getTracks().getFirst();
        CameraKeyframe loadedAuto = (CameraKeyframe) loaded.getAutomationKeyframes().getFirst();
        assertEquals(keyId, loadedAuto.getId());
        assertEquals(1.5f, loadedAuto.getTime(), 1e-5f);
        assertEquals(new Vector3f(1f, 2f, 3f), loadedAuto.getPosition());
        assertEquals(new Vector3f(10f, 20f, 30f), loadedAuto.getRotation());
        assertEquals(55f, loadedAuto.getFov(), 1e-5f);
        assertEquals(0.2f, loadedAuto.getNearPlane(), 1e-5f);
        assertEquals(800f, loadedAuto.getFarPlane(), 1e-5f);
        assertEquals(CameraKeyframe.KeyType.MANUAL_BEZIER, loadedAuto.getKeyType());
        assertEquals(CameraKeyframe.SegmentPathType.BEZIER, loadedAuto.getSegmentType());
        assertEquals(CameraKeyframe.RotationInterpolation.BEZIER, loadedAuto.getRotationInterpolation());
        assertEquals(CameraKeyframe.HandleMode.ALIGNED, loadedAuto.getHandleMode());
        assertEquals(new Vector3f(-0.1f, 0.2f, 0f), loadedAuto.getBezierInHandle());
        assertEquals(new Vector3f(0.1f, -0.2f, 0f), loadedAuto.getBezierOutHandle());
        assertTrue(loadedAuto.isDepthOfFieldEnabled());
        assertEquals(12f, loadedAuto.getFocusDistance(), 1e-5f);
        assertEquals(1.8f, loadedAuto.getAperture(), 1e-5f);

        CustomPathClip loadedPath = (CustomPathClip) loaded.getCameraPathClips().getFirst();
        CameraKeyframe loadedPathKey = loadedPath.getKeyframes().getFirst();
        assertEquals(pathKeyId, loadedPathKey.getId());
        assertEquals(CameraKeyframe.KeyType.HOLD, loadedPathKey.getKeyType());
        assertEquals(CameraKeyframe.SegmentPathType.STEP, loadedPathKey.getSegmentType());
    }

    @Test
    void mixedTracksLightsAudioAndEnvironmentRoundTrip() {
        TimelineModel source = new TimelineModel(new TimelineViewportState(), false);
        source.setSuppressPersistenceWrites(true);
        source.setFrameRate(48f);
        source.setLoopEnabled(true);
        source.setPlaybackSpeed(1.25f);
        source.setInPoint(1f);
        source.setOutPoint(12f);
        source.setDuration(20f);

        PointLight light = PointLight.create(9, 8, 7);
        source.replacePointLight(light.id(), light);
        TimelineTrack lightTrack = new TimelineTrack("lights", TrackType.LIGHT);
        var lightClip = new com.director.lighting.LightTimelineClip("L", 0f, 5f, light.id());
        lightTrack.addClip(lightClip);
        source.addTrack(lightTrack);

        TimelineTrack blocks = new TimelineTrack("blocks", TrackType.CONTAINER);
        blocks.addClip(new TimelineClip("clip", 0f, 4f, 0xFF112233));
        source.addTrack(blocks);

        TimelineTrack camera = new TimelineTrack("cam", TrackType.CAMERA);
        camera.addAutomationKeyframe(new CameraKeyframe("c", 0.5f));
        source.addTrack(camera);

        TimelineTrack time = new TimelineTrack("time", TrackType.TIME);
        UUID timeId = UUID.fromString("aaaaaaaa-aaaa-aaaa-aaaa-aaaaaaaaaaaa");
        TimeKeyframe tk = new TimeKeyframe(timeId, "noon", 2f);
        tk.setWorldTimeTicks(6000L);
        time.addAutomationKeyframe(tk);
        source.addTrack(time);

        TimelineTrack weather = new TimelineTrack("weather", TrackType.WEATHER);
        UUID weatherId = UUID.fromString("bbbbbbbb-bbbb-bbbb-bbbb-bbbbbbbbbbbb");
        WeatherKeyframe wk = new WeatherKeyframe(
                weatherId, "rain", 3f,
                WeatherKeyframe.WeatherType.LIGHT_RAIN,
                com.director.timeline.model.TimelineInterpolation.LINEAR);
        weather.addAutomationKeyframe(wk);
        source.addTrack(weather);

        AudioTrack audio = new AudioTrack("audio");
        audio.addEvent(new AudioEvent("hit", "minecraft:block.stone.place", 1.5f));
        source.addTrack(audio);

        TimelineModel restored = roundTrip(source);
        assertEquals(48f, restored.getFrameRate(), 1e-5f);
        assertTrue(restored.isLoopEnabled());
        assertEquals(1.25f, restored.getPlaybackSpeed(), 1e-5f);
        assertEquals(1f, restored.getInPoint(), 1e-5f);
        assertEquals(12f, restored.getOutPoint(), 1e-5f);
        assertEquals(light, restored.getPointLight(light.id()));
        TimelineTrack timeTrack = restored.getTracks().stream()
                .filter(t -> "time".equals(t.getName())).findFirst().orElseThrow();
        TimelineTrack weatherTrack = restored.getTracks().stream()
                .filter(t -> "weather".equals(t.getName())).findFirst().orElseThrow();
        AudioTrack loadedAudio = (AudioTrack) restored.getTracks().stream()
                .filter(t -> "audio".equals(t.getName())).findFirst().orElseThrow();
        TimeKeyframe loadedTime = (TimeKeyframe) timeTrack.getAutomationKeyframes().getFirst();
        assertEquals(timeId, loadedTime.getId());
        assertEquals(6000L, loadedTime.getWorldTimeTicks());
        WeatherKeyframe loadedWeather = (WeatherKeyframe) weatherTrack.getAutomationKeyframes().getFirst();
        assertEquals(weatherId, loadedWeather.getId());
        assertEquals(WeatherKeyframe.WeatherType.LIGHT_RAIN, loadedWeather.getWeatherType());
        TimelineTrack loadedLights = restored.getTracks().stream()
                .filter(t -> "lights".equals(t.getName())).findFirst().orElseThrow();
        var loadedLightClip = (com.director.lighting.LightTimelineClip) loadedLights.getClips().getFirst();
        assertEquals(light.id(), loadedLightClip.lightId());
        assertEquals(0f, loadedLightClip.getStartTime(), 1e-5f);
        assertEquals(5f, loadedLightClip.getEndTime(), 1e-5f);
        assertEquals(1.5f, loadedAudio.getEvents().getFirst().getTime(), 1e-5f);
        assertEquals("minecraft:block.stone.place", loadedAudio.getEvents().getFirst().getSoundId());
    }

    @Test
    void fileRoundTripPreservesCameraKeyframeId() throws Exception {
        TimelineModel source = new TimelineModel(new TimelineViewportState(), false);
        source.setSuppressPersistenceWrites(true);
        TimelineTrack camera = new TimelineTrack("camera", TrackType.CAMERA);
        UUID id = UUID.fromString("cccccccc-cccc-cccc-cccc-cccccccccccc");
        CameraKeyframe key = new CameraKeyframe(id, "file", 0.25f);
        key.setPosition(new Vector3f(7f, 8f, 9f));
        camera.addAutomationKeyframe(key);
        source.addTrack(camera);

        Path file = tempDir.resolve("timeline_model.json");
        TimelineModelPersistence.TimelineDTO dto = TimelineModelPersistence.toDTO(source, source.getViewportState());
        Files.writeString(file, GSON.toJson(dto));

        TimelineModel restored = new TimelineModel(new TimelineViewportState(), false);
        restored.setSuppressPersistenceWrites(true);
        assertNotNull(TimelineModelPersistence.loadFromFile(restored, restored.getViewportState(), file));
        assertEquals(id, restored.getTracks().getFirst().getAutomationKeyframes().getFirst().getId());
    }

    @Test
    void legacyCameraKeyframeWithoutIdStillLoadsWithNewIdentity() {
        TimelineModelPersistence.AutomationKeyframeDTO kdto = new TimelineModelPersistence.AutomationKeyframeDTO();
        kdto.type = "CameraKeyframe";
        kdto.name = "legacy";
        kdto.time = 1f;
        kdto.position = TimelineModelPersistence.Vec3DTO.from(new Vector3f(1f, 0f, 0f));
        // id intentionally null — pre Phase 1.2 files
        TimelineModelPersistence.TimelineDTO dto = new TimelineModelPersistence.TimelineDTO();
        dto.schemaVersion = TimelineModelPersistence.CURRENT_SCHEMA_VERSION;
        TimelineModelPersistence.TrackDTO track = new TimelineModelPersistence.TrackDTO();
        track.name = "camera";
        track.typeName = TrackType.CAMERA.name();
        track.automationKeyframes.add(kdto);
        dto.tracks.add(track);

        TimelineModel restored = new TimelineModel(new TimelineViewportState(), false);
        restored.setSuppressPersistenceWrites(true);
        TimelineModelPersistence.fromDTO(dto, restored, restored.getViewportState());
        assertEquals(1, restored.getTracks().getFirst().getAutomationKeyframes().size());
        assertNotNull(restored.getTracks().getFirst().getAutomationKeyframes().getFirst().getId());
    }

    @Test
    void runtimePlaybackStateIsNotSerializedWhilePlayheadRestoresPaused() {
        TimelineModel source = new TimelineModel(new TimelineViewportState(), false);
        source.setSuppressPersistenceWrites(true);
        source.setCurrentTime(9.5f);
        source.setPlaying(true);
        source.setSelectedClip(null);
        TimelineModelPersistence.TimelineDTO dto = TimelineModelPersistence.toDTO(source, source.getViewportState());
        String json = GSON.toJson(dto);
        assertFalse(json.contains("\"playing\""));
        assertTrue(json.contains("\"currentTime\""));
        assertFalse(json.contains("\"scrubbing\""));
        assertFalse(json.contains("selectedItems"));

        TimelineModel restored = roundTrip(source);
        assertEquals(9.5f, restored.getCurrentTime(), 1e-4f);
        assertFalse(restored.isPlaying());
    }

    @Test
    void unsupportedSchemaVersionIsRejectedWithoutMutatingLiveModel() {
        TimelineModel live = new TimelineModel(new TimelineViewportState(), false);
        live.setSuppressPersistenceWrites(true);
        live.addTrack(new TimelineTrack("keep", TrackType.CAMERA));
        TimelineModelPersistence.TimelineDTO dto = new TimelineModelPersistence.TimelineDTO();
        dto.schemaVersion = TimelineModelPersistence.CURRENT_SCHEMA_VERSION + 10;
        assertThrows(IllegalArgumentException.class,
                () -> TimelineModelPersistence.fromDTO(dto, live, live.getViewportState()));
        assertEquals(1, live.getTracks().size());
        assertEquals("keep", live.getTracks().getFirst().getName());
    }

    private static TimelineModel roundTrip(TimelineModel source) {
        TimelineModelPersistence.TimelineDTO dto = TimelineModelPersistence.toDTO(source, source.getViewportState());
        TimelineModelPersistence.TimelineDTO decoded = GSON.fromJson(GSON.toJson(dto), TimelineModelPersistence.TimelineDTO.class);
        TimelineModel restored = new TimelineModel(new TimelineViewportState(), false);
        restored.setSuppressPersistenceWrites(true);
        TimelineModelPersistence.fromDTO(decoded, restored, restored.getViewportState());
        return restored;
    }
}
