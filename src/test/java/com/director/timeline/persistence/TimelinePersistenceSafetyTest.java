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

/** Phase 1.3 / 1.3.1: recovery hold, confirmed overwrite, UUID scope, production save path. */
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
    void partialRecoveryBlocksAutosaveUntilConfirmedWriteSucceeds() throws Exception {
        Path file = writePartialRecoveryProject(tempDir.resolve("world-a/timeline_model.json"));
        String original = Files.readString(file);

        TimelineModel model = new TimelineModel(new TimelineViewportState(), false);
        model.setSuppressPersistenceWrites(true);
        assertNotNull(TimelineModelPersistence.loadFromFile(model, model.getViewportState(), file));
        assertTrue(model.isRecoveredPartialLoad());
        assertEquals(file.toAbsolutePath().normalize(), model.getRecoveredTimelineFile());
        assertEquals(1, model.getTracks().size());

        model.setSuppressPersistenceWrites(false);
        // Autosave / unconfirmed save must refuse.
        assertFalse(TimelineModelPersistence.saveToFile(model, model.getViewportState(), file));
        assertEquals(original, Files.readString(file));
        assertTrue(model.isRecoveredPartialLoad());
        assertTrue(com.director.persistence.PersistenceSaveStatus.hasFailure(
                com.director.persistence.PersistenceSaveStatus.Domain.TIMELINE));

        // Cancel path: authorize never granted → still protected.
        assertFalse(model.isRecoveredOverwriteAuthorized());
        assertFalse(TimelineModelPersistence.saveToFile(model, model.getViewportState(), file));
        assertEquals(original, Files.readString(file));

        // Confirm then succeed: protection lifts only after write.
        model.authorizeRecoveredOverwrite();
        assertTrue(TimelineModelPersistence.saveToFile(model, model.getViewportState(), file));
        assertFalse(model.isRecoveredPartialLoad());
        assertNull(model.getRecoveredTimelineFile());
        assertNotEquals(original, Files.readString(file));
        assertFalse(com.director.persistence.PersistenceSaveStatus.hasFailure(
                com.director.persistence.PersistenceSaveStatus.Domain.TIMELINE));
    }

    @Test
    void confirmedOverwriteFailureKeepsRecoveryProtection() throws Exception {
        Path file = writePartialRecoveryProject(tempDir.resolve("fail-world/timeline_model.json"));
        String original = Files.readString(file);

        TimelineModel model = new TimelineModel(new TimelineViewportState(), false);
        model.setSuppressPersistenceWrites(true);
        assertNotNull(TimelineModelPersistence.loadFromFile(model, model.getViewportState(), file));
        model.setSuppressPersistenceWrites(false);

        // Occupy the target path as a directory so atomic replace fails after authorization.
        Path blocker = tempDir.resolve("blocked/timeline_model.json");
        Files.createDirectories(blocker);
        model.markRecoveredPartialLoad(blocker);
        model.authorizeRecoveredOverwrite();
        assertFalse(TimelineModelPersistence.saveToFile(model, model.getViewportState(), blocker));
        assertTrue(model.isRecoveredPartialLoad());
        assertFalse(model.isRecoveredOverwriteAuthorized());

        // Subsequent autosave without a new confirmation must not overwrite the real recovered file.
        assertFalse(TimelineModelPersistence.saveToFile(model, model.getViewportState(), file));
        assertEquals(original, Files.readString(file));
    }

    @Test
    void recoveryForWorldADoesNotClearGuardForWorldB() throws Exception {
        Path fileA = writePartialRecoveryProject(tempDir.resolve("A/timeline_model.json"));
        Path fileB = writePartialRecoveryProject(tempDir.resolve("B/timeline_model.json"));
        String originalB = Files.readString(fileB);

        TimelineModel modelA = new TimelineModel(new TimelineViewportState(), false);
        modelA.setSuppressPersistenceWrites(true);
        assertNotNull(TimelineModelPersistence.loadFromFile(modelA, modelA.getViewportState(), fileA));
        assertTrue(modelA.isRecoveredPartialLoad());

        TimelineModel modelB = new TimelineModel(new TimelineViewportState(), false);
        modelB.setSuppressPersistenceWrites(true);
        assertNotNull(TimelineModelPersistence.loadFromFile(modelB, modelB.getViewportState(), fileB));
        assertTrue(modelB.isRecoveredPartialLoad());

        modelA.setSuppressPersistenceWrites(false);
        modelA.authorizeRecoveredOverwrite();
        // Must not write B while authorized for A; unbound attempt consumes one-shot authorization.
        assertFalse(TimelineModelPersistence.saveToFile(modelA, modelA.getViewportState(), fileB));
        assertEquals(originalB, Files.readString(fileB));
        assertTrue(modelB.isRecoveredPartialLoad());
        assertTrue(modelA.isRecoveredPartialLoad());
        assertFalse(modelA.isRecoveredOverwriteAuthorized());

        // Completing A must leave B protected.
        modelA.authorizeRecoveredOverwrite();
        assertTrue(TimelineModelPersistence.saveToFile(modelA, modelA.getViewportState(), fileA));
        assertFalse(modelA.isRecoveredPartialLoad());
        modelB.setSuppressPersistenceWrites(false);
        assertFalse(TimelineModelPersistence.saveToFile(modelB, modelB.getViewportState(), fileB));
        assertEquals(originalB, Files.readString(fileB));
    }

    @Test
    void normalLoadDoesNotClearOtherFileRecoveryGuard() throws Exception {
        Path damaged = writePartialRecoveryProject(tempDir.resolve("damaged/timeline_model.json"));
        Path healthy = tempDir.resolve("healthy/timeline_model.json");
        Files.createDirectories(healthy.getParent());
        TimelineModelPersistence.TimelineDTO ok = new TimelineModelPersistence.TimelineDTO();
        ok.schemaVersion = TimelineModelPersistence.CURRENT_SCHEMA_VERSION;
        TimelineModelPersistence.TrackDTO track = new TimelineModelPersistence.TrackDTO();
        track.name = "camera";
        track.typeName = TrackType.CAMERA.name();
        ok.tracks.add(track);
        Files.writeString(healthy, GSON.toJson(ok));

        TimelineModel recovered = new TimelineModel(new TimelineViewportState(), false);
        recovered.setSuppressPersistenceWrites(true);
        assertNotNull(TimelineModelPersistence.loadFromFile(recovered, recovered.getViewportState(), damaged));
        assertTrue(recovered.isRecoveredPartialLoad());
        String damagedOriginal = Files.readString(damaged);

        TimelineModel clean = new TimelineModel(new TimelineViewportState(), false);
        clean.setSuppressPersistenceWrites(true);
        assertNotNull(TimelineModelPersistence.loadFromFile(clean, clean.getViewportState(), healthy));
        assertFalse(clean.isRecoveredPartialLoad());

        recovered.setSuppressPersistenceWrites(false);
        assertFalse(TimelineModelPersistence.saveToFile(recovered, recovered.getViewportState(), damaged));
        assertEquals(damagedOriginal, Files.readString(damaged));
    }

    @Test
    void unknownAutomationKeyframeTypeTriggersRecoveryProtection() throws Exception {
        Path file = tempDir.resolve("unknown-kf/timeline_model.json");
        Files.createDirectories(file.getParent());
        TimelineModelPersistence.TimelineDTO dto = new TimelineModelPersistence.TimelineDTO();
        dto.schemaVersion = TimelineModelPersistence.CURRENT_SCHEMA_VERSION;
        TimelineModelPersistence.TrackDTO track = new TimelineModelPersistence.TrackDTO();
        track.name = "camera";
        track.typeName = TrackType.CAMERA.name();
        TimelineModelPersistence.AutomationKeyframeDTO unknown = new TimelineModelPersistence.AutomationKeyframeDTO();
        unknown.type = "NotARealKeyframe";
        unknown.name = "ghost";
        unknown.time = 1f;
        track.automationKeyframes.add(unknown);
        dto.tracks.add(track);
        String original = GSON.toJson(dto);
        Files.writeString(file, original);

        TimelineModel model = new TimelineModel(new TimelineViewportState(), false);
        model.setSuppressPersistenceWrites(true);
        assertNotNull(TimelineModelPersistence.loadFromFile(model, model.getViewportState(), file));
        assertTrue(model.isRecoveredPartialLoad());
        model.setSuppressPersistenceWrites(false);
        assertFalse(TimelineModelPersistence.saveToFile(model, model.getViewportState(), file));
        assertEquals(original, Files.readString(file));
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
    void crossTrackAndPathClipDuplicateUuidGetsNewIdentity() {
        UUID dup = UUID.fromString("aaaaaaaa-bbbb-cccc-dddd-ffffffffffff");
        TimelineModelPersistence.TimelineDTO dto = new TimelineModelPersistence.TimelineDTO();
        dto.schemaVersion = TimelineModelPersistence.CURRENT_SCHEMA_VERSION;

        TimelineModelPersistence.TrackDTO trackA = new TimelineModelPersistence.TrackDTO();
        trackA.name = "camera-a";
        trackA.typeName = TrackType.CAMERA.name();
        trackA.automationKeyframes.add(cameraDto(dup, "A", 1f));
        dto.tracks.add(trackA);

        TimelineModelPersistence.TrackDTO trackB = new TimelineModelPersistence.TrackDTO();
        trackB.name = "camera-b";
        trackB.typeName = TrackType.CAMERA.name();
        TimelineModelPersistence.PathClipDTO path = new TimelineModelPersistence.PathClipDTO();
        path.type = "CUSTOM";
        path.name = "path";
        path.startTime = 0f;
        path.endTime = 10f;
        path.cameraKeyframes.add(cameraDto(dup, "path-dup", 2f));
        trackB.pathClips.add(path);
        dto.tracks.add(trackB);

        TimelineModel restored = new TimelineModel(new TimelineViewportState(), false);
        restored.setSuppressPersistenceWrites(true);
        TimelineModelPersistence.fromDTO(dto, restored, restored.getViewportState());

        UUID idA = restored.getTracks().get(0).getAutomationKeyframes().getFirst().getId();
        CustomPathClip loadedPath = (CustomPathClip) restored.getTracks().get(1).getCameraPathClips().getFirst();
        UUID idPath = loadedPath.getKeyframes().getFirst().getId();
        assertEquals(dup, idA);
        assertNotEquals(dup, idPath);
        assertEquals(restored.findTrackForKeyframe(restored.getTracks().get(0).getAutomationKeyframes().getFirst()),
                restored.getTracks().get(0));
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

    private static Path writePartialRecoveryProject(Path file) throws Exception {
        Files.createDirectories(file.getParent());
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
        Files.writeString(file, GSON.toJson(dto));
        return file;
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
