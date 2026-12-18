package com.director.timeline.persistence;

import com.director.timeline.model.TimelineModel;
import com.director.timeline.model.TimelineTrack;
import com.director.timeline.model.TimelineViewportState;
import com.director.timeline.model.TrackType;
import com.director.timeline.model.camera.CameraKeyframe;
import com.director.timeline.model.camera.path.CustomPathClip;
import com.director.timeline.model.season.SeasonKeyframe;
import com.director.timeline.model.time.TimeKeyframe;
import com.director.timeline.model.weather.WeatherKeyframe;
import com.google.gson.Gson;
import org.joml.Vector3f;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

/** Phase 1.3: recovery hold, production save path, duplicate UUID, expanded semantic round-trips. */
class TimelinePersistenceSafetyTest {
    private static final Gson GSON = new Gson();

    @TempDir
    Path tempDir;

    @BeforeEach
    void resetPersistenceStatus() {
        com.director.persistence.PersistenceSaveStatus.resetForTests();
    }

    @Test
    void productionSaveToFileThenLoadPreservesCameraKeyframeId() throws Exception {
        TimelineModel source = new TimelineModel(new TimelineViewportState(), false);
        source.setSuppressPersistenceWrites(true);
        TimelineTrack camera = new TimelineTrack("camera", TrackType.CAMERA);
        UUID id = UUID.fromString("dddddddd-dddd-dddd-dddd-dddddddddddd");
        CameraKeyframe key = new CameraKeyframe(id, "saved", 0.5f);
        key.setPosition(new Vector3f(1f, 2f, 3f));
        camera.addAutomationKeyframe(key);
        source.addTrack(camera);

        Path file = tempDir.resolve("timeline_model.json");
        assertTrue(TimelineModelPersistence.saveToFile(source, source.getViewportState(), file));
        assertTrue(Files.exists(file));
        assertTrue(Files.exists(tempDir.resolve("timeline_model.json.bak")) || Files.size(file) > 0);

        TimelineModel restored = new TimelineModel(new TimelineViewportState(), false);
        restored.setSuppressPersistenceWrites(true);
        assertNotNull(TimelineModelPersistence.loadFromFile(restored, restored.getViewportState(), file));
        assertFalse(restored.isRecoveredPartialLoad());
        assertEquals(id, restored.getTracks().getFirst().getAutomationKeyframes().getFirst().getId());
    }

    @Test
    void failedSaveDoesNotDestroyCommittedFile() throws Exception {
        Path file = tempDir.resolve("timeline_model.json");
        Files.writeString(file, "{\"schemaVersion\":2,\"tracks\":[]}");
        String before = Files.readString(file);
        assertThrows(Exception.class, () -> com.director.persistence.AtomicFileWriter.write(file, temp -> {
            Files.writeString(temp, "partial");
            throw new java.io.IOException("injected failure");
        }));
        assertEquals(before, Files.readString(file));
    }

    @Test
    void partialRecoveryBlocksPrimaryOverwriteUntilAcknowledged() throws Exception {
        TimelineModelPersistence.TimelineDTO dto = new TimelineModelPersistence.TimelineDTO();
        dto.schemaVersion = TimelineModelPersistence.CURRENT_SCHEMA_VERSION;
        TimelineModelPersistence.TrackDTO ok = new TimelineModelPersistence.TrackDTO();
        ok.name = "ok";
        ok.typeName = TrackType.CAMERA.name();
        dto.tracks.add(ok);
        TimelineModelPersistence.TrackDTO damaged = new TimelineModelPersistence.TrackDTO();
        damaged.name = "damaged";
        damaged.typeName = TrackType.CONTAINER.name();
        TimelineModelPersistence.ClipDTO bad = new TimelineModelPersistence.ClipDTO();
        bad.label = null;
        bad.startTime = 0;
        bad.endTime = 1;
        damaged.clips.add(bad);
        dto.tracks.add(damaged);

        Path file = tempDir.resolve("timeline_model.json");
        String original = GSON.toJson(dto);
        Files.writeString(file, original);

        TimelineModel model = new TimelineModel(new TimelineViewportState(), false);
        model.setSuppressPersistenceWrites(true);
        assertNotNull(TimelineModelPersistence.loadFromFile(model, model.getViewportState(), file));
        assertTrue(model.isRecoveredPartialLoad());
        assertEquals(1, model.getTracks().size());

        model.setSuppressPersistenceWrites(false);
        assertFalse(TimelineModelPersistence.saveToFile(model, model.getViewportState(), file));
        assertEquals(original, Files.readString(file));
        assertTrue(com.director.persistence.PersistenceSaveStatus.hasFailure(
                com.director.persistence.PersistenceSaveStatus.Domain.TIMELINE));

        model.acknowledgeRecoveredLoad();
        TimelineModelPersistence.clearSaveGuard(file);
        assertFalse(com.director.persistence.PersistenceSaveStatus.hasFailure(
                com.director.persistence.PersistenceSaveStatus.Domain.TIMELINE));
        assertTrue(TimelineModelPersistence.saveToFile(model, model.getViewportState(), file));
        assertNotEquals(original, Files.readString(file));
    }

    @Test
    void duplicateCameraKeyframeUuidGetsNewIdentityWithoutSilentReplace() {
        UUID dup = UUID.fromString("aaaaaaaa-bbbb-cccc-dddd-eeeeeeeeeeee");
        TimelineModelPersistence.AutomationKeyframeDTO a = cameraDto(dup, "A", 1f);
        TimelineModelPersistence.AutomationKeyframeDTO b = cameraDto(dup, "B", 5f);
        TimelineModelPersistence.TimelineDTO dto = new TimelineModelPersistence.TimelineDTO();
        dto.schemaVersion = TimelineModelPersistence.CURRENT_SCHEMA_VERSION;
        TimelineModelPersistence.TrackDTO track = new TimelineModelPersistence.TrackDTO();
        track.name = "camera";
        track.typeName = TrackType.CAMERA.name();
        track.automationKeyframes.add(a);
        track.automationKeyframes.add(b);
        dto.tracks.add(track);

        TimelineModel restored = new TimelineModel(new TimelineViewportState(), false);
        restored.setSuppressPersistenceWrites(true);
        TimelineModelPersistence.fromDTO(dto, restored, restored.getViewportState());
        var keys = restored.getTracks().getFirst().getAutomationKeyframes();
        assertEquals(2, keys.size());
        assertEquals(dup, keys.get(0).getId());
        assertNotEquals(dup, keys.get(1).getId());
        assertEquals("A", keys.get(0).getName());
        assertEquals("B", keys.get(1).getName());
    }

    @Test
    void seasonTimeWeatherRoundTripPreservesIdsAndParameters() {
        TimelineModel source = new TimelineModel(new TimelineViewportState(), false);
        source.setSuppressPersistenceWrites(true);

        UUID seasonId = UUID.fromString("11111111-1111-1111-1111-111111111111");
        SeasonKeyframe season = new SeasonKeyframe(seasonId, "winter", 1f);
        season.setSnowAmount(0.7f);
        season.setSnowlineHeight(90f);
        TimelineTrack seasonTrack = new TimelineTrack("season", TrackType.SEASON);
        seasonTrack.addAutomationKeyframe(season);
        source.addTrack(seasonTrack);

        UUID timeId = UUID.fromString("22222222-2222-2222-2222-222222222222");
        TimeKeyframe time = new TimeKeyframe(timeId, "dusk", 2f);
        time.setWorldTimeTicks(13000L);
        time.setUseNaturalTime(false);
        time.setSunElevation(12f);
        TimelineTrack timeTrack = new TimelineTrack("time", TrackType.TIME);
        timeTrack.addAutomationKeyframe(time);
        source.addTrack(timeTrack);

        UUID weatherId = UUID.fromString("33333333-3333-3333-3333-333333333333");
        WeatherKeyframe weather = new WeatherKeyframe(
                weatherId, "storm", 3f,
                WeatherKeyframe.WeatherType.STORM,
                com.director.timeline.model.TimelineInterpolation.LINEAR);
        weather.setRainStrength(0.85f);
        weather.setThunderStrength(0.6f);
        TimelineTrack weatherTrack = new TimelineTrack("weather", TrackType.WEATHER);
        weatherTrack.addAutomationKeyframe(weather);
        source.addTrack(weatherTrack);

        TimelineModelPersistence.TimelineDTO dto = TimelineModelPersistence.toDTO(source, source.getViewportState());
        TimelineModel restored = new TimelineModel(new TimelineViewportState(), false);
        restored.setSuppressPersistenceWrites(true);
        TimelineModelPersistence.fromDTO(GSON.fromJson(GSON.toJson(dto), TimelineModelPersistence.TimelineDTO.class),
                restored, restored.getViewportState());

        SeasonKeyframe loadedSeason = (SeasonKeyframe) restored.getTracks().stream()
                .flatMap(t -> t.getAutomationKeyframes().stream())
                .filter(SeasonKeyframe.class::isInstance).findFirst().orElseThrow();
        assertEquals(seasonId, loadedSeason.getId());
        assertEquals(0.7f, loadedSeason.getSnowAmount(), 1e-5f);

        TimeKeyframe loadedTime = (TimeKeyframe) restored.getTracks().stream()
                .filter(t -> "time".equals(t.getName())).findFirst().orElseThrow()
                .getAutomationKeyframes().getFirst();
        assertEquals(timeId, loadedTime.getId());
        assertEquals(13000L, loadedTime.getWorldTimeTicks());
        assertFalse(loadedTime.isUseNaturalTime());
        assertEquals(12f, loadedTime.getSunElevation(), 1e-5f);

        WeatherKeyframe loadedWeather = (WeatherKeyframe) restored.getTracks().stream()
                .filter(t -> "weather".equals(t.getName())).findFirst().orElseThrow()
                .getAutomationKeyframes().getFirst();
        assertEquals(weatherId, loadedWeather.getId());
        assertEquals(WeatherKeyframe.WeatherType.STORM, loadedWeather.getWeatherType());
        assertEquals(0.85f, loadedWeather.getRainStrength(), 1e-5f);
        assertEquals(0.6f, loadedWeather.getThunderStrength(), 1e-5f);
    }

    @Test
    void multipleCameraKeyframesKeepStableOrderAndIds() {
        TimelineModel source = new TimelineModel(new TimelineViewportState(), false);
        source.setSuppressPersistenceWrites(true);
        TimelineTrack camera = new TimelineTrack("camera", TrackType.CAMERA);
        CustomPathClip path = new CustomPathClip("path", 0f, 10f);
        UUID a = UUID.fromString("aaaaaaaa-0000-0000-0000-000000000001");
        UUID b = UUID.fromString("aaaaaaaa-0000-0000-0000-000000000002");
        CameraKeyframe k1 = new CameraKeyframe(a, "first", 1f);
        CameraKeyframe k2 = new CameraKeyframe(b, "second", 4f);
        path.addKeyframe(k1);
        path.addKeyframe(k2);
        camera.addCameraPathClip(path);
        source.addTrack(camera);

        TimelineModelPersistence.TimelineDTO dto = TimelineModelPersistence.toDTO(source, source.getViewportState());
        TimelineModel restored = new TimelineModel(new TimelineViewportState(), false);
        restored.setSuppressPersistenceWrites(true);
        TimelineModelPersistence.fromDTO(dto, restored, restored.getViewportState());
        CustomPathClip loaded = (CustomPathClip) restored.getTracks().getFirst().getCameraPathClips().getFirst();
        assertEquals(2, loaded.getKeyframes().size());
        assertEquals(a, loaded.getKeyframes().get(0).getId());
        assertEquals(b, loaded.getKeyframes().get(1).getId());
        assertEquals(1f, loaded.getKeyframes().get(0).getTime(), 1e-5f);
        assertEquals(4f, loaded.getKeyframes().get(1).getTime(), 1e-5f);
    }

    private static TimelineModelPersistence.AutomationKeyframeDTO cameraDto(UUID id, String name, float time) {
        TimelineModelPersistence.AutomationKeyframeDTO dto = new TimelineModelPersistence.AutomationKeyframeDTO();
        dto.type = "CameraKeyframe";
        dto.id = id.toString();
        dto.name = name;
        dto.time = time;
        dto.position = TimelineModelPersistence.Vec3DTO.from(new Vector3f(0f, 0f, 0f));
        return dto;
    }
}
