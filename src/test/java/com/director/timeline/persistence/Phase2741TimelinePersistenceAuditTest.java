package com.director.timeline.persistence;

import com.director.core.DirectorServices;
import com.director.core.animation.ClipAnimationConfig;
import com.director.core.container.Container;
import com.director.core.container.ContainerManager;
import com.director.core.container.ContainerType;
import com.director.lighting.LightTimelineClip;
import com.director.lighting.PointLight;
import com.director.persistence.AtomicFileWriter;
import com.director.persistence.PersistenceSaveStatus;
import com.director.persistence.WorldJsonFile;
import com.director.timeline.container.ContainerTimelineService;
import com.director.timeline.model.TimelineClip;
import com.director.timeline.model.TimelineMarker;
import com.director.timeline.model.TimelineModel;
import com.director.timeline.model.TimelineTrack;
import com.director.timeline.model.TimelineViewportState;
import com.director.timeline.model.TrackType;
import com.director.timeline.model.audio.AudioClipKeyframe;
import com.director.timeline.model.audio.AudioEvent;
import com.director.timeline.model.audio.AudioTimelineClip;
import com.director.timeline.model.audio.AudioTrack;
import com.director.timeline.model.camera.CameraKeyframe;
import com.director.ui.timeline.audio.TimelineAudioService;
import com.director.ui.timeline.state.AutoSaveManager;
import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import net.minecraft.util.math.BlockPos;
import org.joml.Vector3f;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Phase 2.7.4.1 — Timeline Persistence & Data Integrity Audit Suite (AUDIT ONLY).
 * Covers P274-T01 through P274-T18 against real production persistence paths.
 */
class Phase2741TimelinePersistenceAuditTest {

    @TempDir
    Path tempDir;

    private final List<Container> createdContainers = new ArrayList<>();

    @BeforeAll
    static void init() {
        DirectorServices.initialize();
        ContainerTimelineService.initialize();
    }

    @AfterEach
    void tearDown() {
        PersistenceSaveStatus.resetForTests();
        TimelineAudioService.getInstance().setTimelineModel(null);
        DirectorServices.get().containerTimeline().setTimelineModel(null);
        ContainerManager mgr = DirectorServices.get().containers();
        for (Container c : createdContainers) {
            try {
                c.setLocked(false);
                mgr.removeContainer(c);
            } catch (Exception ignored) {
            }
        }
        createdContainers.clear();
    }

    private TimelineModel newOfflineModel() {
        TimelineModel model = new TimelineModel(new TimelineViewportState(), false);
        model.setSuppressPersistenceWrites(true);
        return model;
    }

    private Container createContainer(String name) {
        Container c = new Container(name, ContainerType.GENERAL);
        c.addBlocks(List.of(new BlockPos(0, 64, 0), new BlockPos(1, 64, 0)));
        DirectorServices.get().containers().addContainer(c);
        createdContainers.add(c);
        return c;
    }

    // ==================== P274-T01 & P274-T02 ====================

    @Test
    void p274T01_normalProjectSaveLoadSaveRoundTrip() {
        Path file = tempDir.resolve("p274_t01.json");
        TimelineModel src = newOfflineModel();
        src.setDuration(42.5f);
        src.setFrameRate(60f);

        TimelineTrack cam = new TimelineTrack("Camera", TrackType.CAMERA);
        CameraKeyframe kf = new CameraKeyframe("Shot1", 1.5f);
        kf.setPosition(new Vector3f(10f, 70f, 20f));
        cam.addAutomationKeyframe(kf);
        src.addTrack(cam);

        TimelineMarker marker = new TimelineMarker("Intro", 3.0f);
        src.addMarker(marker);

        assertTrue(TimelineModelPersistence.saveToFile(src, src.getViewportState(), file));

        TimelineModel loaded = newOfflineModel();
        assertNotNull(TimelineModelPersistence.loadFromFile(loaded, loaded.getViewportState(), file));
        assertEquals(42.5f, loaded.getDuration(), 1e-4f);
        assertEquals(60f, loaded.getFrameRate(), 1e-4f);
        assertEquals(1, loaded.getTrackCount());
        assertEquals(1, loaded.getMarkers().size());
        assertEquals(marker.getId(), loaded.getMarkers().getFirst().getId());

        // Second save round-trip
        Path file2 = tempDir.resolve("p274_t01_second.json");
        assertTrue(TimelineModelPersistence.saveToFile(loaded, loaded.getViewportState(), file2));
        assertTrue(Files.exists(file2));
    }

    @Test
    void p274T02_emptyProjectSaveAndRestore() {
        Path file = tempDir.resolve("p274_t02_empty.json");
        TimelineModel empty = newOfflineModel();
        for (TimelineTrack t : new ArrayList<>(empty.getTracks())) {
            empty.removeTrack(t);
        }
        assertTrue(TimelineModelPersistence.saveToFile(empty, empty.getViewportState(), file));

        TimelineModel loaded = newOfflineModel();
        assertNotNull(TimelineModelPersistence.loadFromFile(loaded, loaded.getViewportState(), file));
        assertEquals(0, loaded.getTrackCount());
        assertTrue(loaded.getMarkers().isEmpty());
    }

    // ==================== P274-T03: Large Project Capacity & Performance Benchmark ====================

    @Test
    void p274T03_largeProjectSaveLoadCapacityAndPerfMeasurement() throws Exception {
        Path file = tempDir.resolve("p274_t03_large.json");
        TimelineModel large = newOfflineModel();
        large.setDuration(600f);

        // 20 container tracks x 1 clip each (unique containers)
        for (int i = 0; i < 20; i++) {
            TimelineTrack ct = new TimelineTrack("Container " + i, TrackType.CONTAINER);
            large.addTrack(ct);
            Container c = createContainer("Building_" + i);
            TimelineClip clip = new TimelineClip("Building_" + i, i * 10f, i * 10f + 8f, 0xFF4488CC);
            clip.bindToContainer(c.getId(), c.getName());
            ct.addClip(clip);
        }

        // 10,000 audio events across 2 audio tracks + 20 AudioTimelineClips with volume keyframes
        for (int t = 0; t < 2; t++) {
            AudioTrack at = new AudioTrack("Audio " + (t + 1));
            large.addTrack(at);
            List<AudioEvent> events = new ArrayList<>(5000);
            for (int e = 0; e < 5000; e++) {
                AudioEvent ae = new AudioEvent("Block_" + e, "minecraft:block.stone.place", e * 0.05f);
                ae.setVolume(0.8f);
                ae.setPitch(1.0f);
                events.add(ae);
            }
            at.addEvents(events);
            for (int c = 0; c < 10; c++) {
                AudioTimelineClip ac = new AudioTimelineClip("AudioClip_" + c, c * 15f, c * 15f + 10f, 0xFF33AA66);
                ac.addKeyframe(new AudioClipKeyframe(c * 15f, com.director.timeline.model.TimelineInterpolation.LINEAR, 0.5f));
                ac.addKeyframe(new AudioClipKeyframe(c * 15f + 10f, com.director.timeline.model.TimelineInterpolation.LINEAR, 1.0f));
                at.addClip(ac);
            }
        }

        // 2,000 camera keyframes
        TimelineTrack cam = new TimelineTrack("Camera Main", TrackType.CAMERA);
        large.addTrack(cam);
        for (int k = 0; k < 2000; k++) {
            CameraKeyframe ck = new CameraKeyframe("K" + k, k * 0.25f);
            ck.setPosition(new Vector3f(k * 0.5f, 70f, k * 0.25f));
            cam.addAutomationKeyframe(ck);
        }

        // 50 lights + 50 markers
        TimelineTrack lightTrack = new TimelineTrack("Lights", TrackType.LIGHT);
        large.addTrack(lightTrack);
        for (int l = 0; l < 50; l++) {
            PointLight pl = PointLight.create(l * 2.0, 68.0, l * 2.0);
            large.replacePointLight(pl.id(), pl);
            lightTrack.addClip(new LightTimelineClip("L" + l, l * 5f, l * 5f + 4f, pl.id()));
            large.addMarker(new TimelineMarker("M" + l, l * 6f));
        }

        long t0 = System.nanoTime();
        var dto = TimelineModelPersistence.toDTO(large, large.getViewportState());
        String prettyJson = new GsonBuilder().setPrettyPrinting().create().toJson(dto);
        String compactJson = new Gson().toJson(dto);
        long tDto = System.nanoTime();

        long tSave0 = System.nanoTime();
        assertTrue(TimelineModelPersistence.saveToFile(large, large.getViewportState(), file));
        long tSave1 = System.nanoTime();

        long fileBytes = Files.size(file);
        int prettyBytes = prettyJson.getBytes(StandardCharsets.UTF_8).length;
        int compactBytes = compactJson.getBytes(StandardCharsets.UTF_8).length;

        TimelineModel restored = newOfflineModel();
        long tLoad0 = System.nanoTime();
        assertNotNull(TimelineModelPersistence.loadFromFile(restored, restored.getViewportState(), file));
        long tLoad1 = System.nanoTime();

        System.out.printf(java.util.Locale.ROOT,
                "[P274-T03 BENCH] prettyBytes=%d (%.2f MiB), compactBytes=%d (%.2f MiB), ratio=%.2fx, saveMs=%.1f, loadMs=%.1f, dtoMs=%.1f%n",
                prettyBytes, prettyBytes / (1024.0 * 1024.0),
                compactBytes, compactBytes / (1024.0 * 1024.0),
                (double) prettyBytes / Math.max(1, compactBytes),
                (tSave1 - tSave0) / 1e6,
                (tLoad1 - tLoad0) / 1e6,
                (tDto - t0) / 1e6);

        int typeAwareBytes = TimelineModelPersistence.toCompactJson(dto).getBytes(StandardCharsets.UTF_8).length;
        assertEquals(typeAwareBytes, fileBytes, "Timeline persistence writes type-aware compact JSON");
        assertTrue(fileBytes < compactBytes, "Type-aware compact JSON must be smaller than legacy full-field compact JSON");
        assertEquals(large.getTrackCount(), restored.getTrackCount());
        assertEquals(50, restored.getMarkers().size());
        assertEquals(50, restored.getPointLights().size());
    }

    // ==================== P274-T04: 64 MiB Capacity Limit & Old File Protection ====================

    @Test
    void p274T04_over64MiBFailsExplicitlyAndPreservesPreviousFileAndDirtyState() throws Exception {
        Path file = tempDir.resolve("p274_t04_limit.json");
        String validContent = "{\"schemaVersion\":2,\"tracks\":[]}";
        WorldJsonFile.write(file, validContent);

        // Build > 64 MiB UTF-8 payload (65 MiB)
        String oversized = "a".repeat(65 * 1024 * 1024);
        IOException ex = assertThrows(IOException.class, () -> WorldJsonFile.write(file, oversized));
        assertTrue(ex.getMessage().contains("64 MiB"), "Error must explicitly mention 64 MiB limit");
        assertEquals(validContent, Files.readString(file, StandardCharsets.UTF_8),
                "Oversized write failure must preserve previous valid file intact");

        // Verify AutoSaveManager keeps dirty=true when model.save() fails (does NOT falsely clear dirty)
        TimelineModel model = new TimelineModel(new TimelineViewportState(), false) {
            @Override
            public boolean save() {
                return false;
            }
        };
        AutoSaveManager autoSave = new AutoSaveManager(model);
        autoSave.markDirty();
        assertFalse(autoSave.flushNow(), "Failed save must return false");
        assertFalse(autoSave.flushNow(), "Dirty flag must remain true after failed save");
    }

    // ==================== P274-T05, T06, T07: Malformed, Truncated, Future Schema ====================

    @Test
    void p274T05_T06_T07_malformedTruncatedAndFutureSchemaRejectAndArmSaveGuard() throws Exception {
        // P274-T05: Illegal JSON
        Path badJson = tempDir.resolve("p274_t05_bad.json");
        Files.writeString(badJson, "{ not valid json !!!", StandardCharsets.UTF_8);
        TimelineModel m1 = newOfflineModel();
        assertThrows(RuntimeException.class, () -> TimelineModelPersistence.loadFromFile(m1, m1.getViewportState(), badJson));
        assertFalse(TimelineModelPersistence.saveToFile(m1, m1.getViewportState(), badJson),
                "SAVE_GUARD must block overwriting file after malformed JSON failure");

        // P274-T06: Truncated JSON
        Path truncated = tempDir.resolve("p274_t06_trunc.json");
        Files.writeString(truncated, "{\"schemaVersion\":2,\"tracks\":[{\"name\":\"A\"", StandardCharsets.UTF_8);
        TimelineModel m2 = newOfflineModel();
        assertThrows(RuntimeException.class, () -> TimelineModelPersistence.loadFromFile(m2, m2.getViewportState(), truncated));
        assertFalse(TimelineModelPersistence.saveToFile(m2, m2.getViewportState(), truncated),
                "SAVE_GUARD must block overwriting file after truncated JSON failure");

        // P274-T07: Future schema version
        Path future = tempDir.resolve("p274_t07_future.json");
        Files.writeString(future, "{\"schemaVersion\":999,\"tracks\":[]}", StandardCharsets.UTF_8);
        TimelineModel m3 = newOfflineModel();
        assertThrows(IllegalArgumentException.class, () -> TimelineModelPersistence.loadFromFile(m3, m3.getViewportState(), future));
        assertFalse(TimelineModelPersistence.saveToFile(m3, m3.getViewportState(), future),
                "SAVE_GUARD must block overwriting file after future schema rejection");
    }

    // ==================== P274-T08 & P274-T09: Unknown Track Type vs Legacy Missing Type ====================

    @Test
    void p274T08_and_T09_auditUnknownTrackTypeCoercionAndLegacyMissingTypeFallback() throws Exception {
        // P274-T08 (FIXED in R1): Explicit unrecognized typeName must enter partial recovery,
        // NOT silently coerce to CONTAINER, and must preserve original backup & arm SAVE_GUARD.
        Path unknownTypeFile = tempDir.resolve("p274_t08_unknown_type.json");
        String unknownJson = """
                {
                  "schemaVersion": 2,
                  "tracks": [
                    {
                      "name": "Particles",
                      "typeName": "FUTURE_PARTICLE_TRACK",
                      "clips": [],
                      "automationKeyframes": []
                    }
                  ]
                }
                """;
        Files.writeString(unknownTypeFile, unknownJson, StandardCharsets.UTF_8);
        TimelineModel mUnknown = newOfflineModel();
        TimelineModelPersistence.loadFromFile(mUnknown, mUnknown.getViewportState(), unknownTypeFile);

        assertEquals(0, mUnknown.getTrackCount(), "Unknown track type must be skipped via partial recovery, not coerced to CONTAINER");
        assertTrue(mUnknown.isRecoveredPartialLoad(), "Unknown track type must trigger partial recovery protection");
        assertFalse(TimelineModelPersistence.saveToFile(mUnknown, mUnknown.getViewportState(), unknownTypeFile),
                "Unconfirmed save must be blocked after unknown track type partial recovery");
        assertEquals(unknownJson, Files.readString(unknownTypeFile, StandardCharsets.UTF_8),
                "Primary file must remain intact");

        // P274-T09: Legacy missing typeName with AudioEvent -> correctly inferred as AUDIO
        Path legacyAudioFile = tempDir.resolve("p274_t09_legacy_audio.json");
        String legacyAudioJson = """
                {
                  "schemaVersion": 2,
                  "tracks": [
                    {
                      "name": "LegacyAudio",
                      "clips": [],
                      "automationKeyframes": [
                        { "type": "AudioEvent", "audioLabel": "Hit", "audioSoundId": "minecraft:block.stone.place", "time": 1.0, "audioVolume": 0.9, "audioPitch": 1.0, "audioEnabled": true }
                      ]
                    }
                  ]
                }
                """;
        Files.writeString(legacyAudioFile, legacyAudioJson, StandardCharsets.UTF_8);
        TimelineModel mLegacy = newOfflineModel();
        TimelineModelPersistence.loadFromFile(mLegacy, mLegacy.getViewportState(), legacyAudioFile);
        assertEquals(1, mLegacy.getTrackCount());
        assertEquals(TrackType.AUDIO, mLegacy.getTracks().getFirst().getType());
    }

    // ==================== P274-T10 & P274-T11: Partial Recovery, Backup & Unconfirmed Overwrite Guard ====================

    @Test
    void p274T10_and_T11_partialRecoveryPreservesBackupAndBlocksUnconfirmedAutosave() throws Exception {
        Path file = tempDir.resolve("p274_t10_partial.json");
        String partialJson = """
                {
                  "schemaVersion": 2,
                  "tracks": [
                    {
                      "name": "GoodTrack",
                      "typeName": "CAMERA",
                      "clips": [],
                      "automationKeyframes": []
                    },
                    {
                      "name": "CorruptTrack",
                      "typeName": "CONTAINER",
                      "clips": null,
                      "automationKeyframes": []
                    }
                  ]
                }
                """;
        Files.writeString(file, partialJson, StandardCharsets.UTF_8);

        TimelineModel model = newOfflineModel();
        TimelineModelPersistence.loadFromFile(model, model.getViewportState(), file);

        // P274-T10: Good track recovered, damaged track skipped, original backup file created
        assertEquals(1, model.getTrackCount());
        assertTrue(model.isRecoveredPartialLoad());
        long backupCount;
        try (Stream<Path> files = Files.list(tempDir)) {
            backupCount = files.filter(p -> p.getFileName().toString().contains(".recovered-tracks-")).count();
        }
        assertEquals(1, backupCount, "Partial recovery must preserve complete original JSON backup");

        // P274-T11: Unconfirmed autosave / primary save is REFUSED and primary file remains untouched
        assertFalse(TimelineModelPersistence.saveToFile(model, model.getViewportState(), file),
                "Unconfirmed save after partial recovery must be refused");
        assertEquals(partialJson, Files.readString(file, StandardCharsets.UTF_8),
                "Primary file must not be overwritten before user confirmation");
        assertTrue(PersistenceSaveStatus.hasFailure(PersistenceSaveStatus.Domain.TIMELINE));
    }

    // ==================== P274-T12: Stable IDs & AudioEvent ID Audit ====================

    @Test
    void p274T12_stableIdsRoundTripAndAuditAudioEventIdAndTrackVolume() {
        Path file = tempDir.resolve("p274_t12_ids.json");
        TimelineModel src = newOfflineModel();

        Container c = createContainer("Tower");
        TimelineTrack cTrack = new TimelineTrack("Containers", TrackType.CONTAINER);
        src.addTrack(cTrack);
        TimelineClip cClip = new TimelineClip("Tower", 0f, 5f, 0xFF4488CC);
        cClip.bindToContainer(c.getId(), c.getName());
        cTrack.addClip(cClip);

        AudioTrack aTrack = new AudioTrack("Audio 1");
        aTrack.setTrackVolume(0.45f);
        src.addTrack(aTrack);
        AudioTimelineClip aClip = new AudioTimelineClip("Audio", 0f, 5f, 0xFF33AA66);
        aClip.bindToContainer(c.getId(), c.getName());
        aClip.setSourceClipId(cClip.getClipId());
        aTrack.addClip(aClip);
        AudioEvent ae = new AudioEvent("Place", "minecraft:block.stone.place", 1.2f);
        UUID originalAudioEventId = ae.getId();
        aTrack.addEvent(ae);

        TimelineTrack cam = new TimelineTrack("Camera", TrackType.CAMERA);
        CameraKeyframe ck = new CameraKeyframe("K1", 2.0f);
        cam.addAutomationKeyframe(ck);
        src.addTrack(cam);

        PointLight light = PointLight.create(5, 65, 5);
        src.replacePointLight(light.id(), light);
        TimelineTrack lTrack = new TimelineTrack("Lights", TrackType.LIGHT);
        lTrack.addClip(new LightTimelineClip("L1", 0f, 4f, light.id()));
        src.addTrack(lTrack);

        TimelineMarker marker = new TimelineMarker("Mark", 3.0f);
        src.addMarker(marker);

        assertTrue(TimelineModelPersistence.saveToFile(src, src.getViewportState(), file));

        TimelineModel loaded = newOfflineModel();
        TimelineModelPersistence.loadFromFile(loaded, loaded.getViewportState(), file);

        TimelineClip loadedCClip = loaded.getTracks().get(0).getClips().getFirst();
        AudioTrack loadedATrack = (AudioTrack) loaded.getTracks().get(1);
        AudioTimelineClip loadedAClip = (AudioTimelineClip) loadedATrack.getClips().getFirst();
        AudioEvent loadedEvent = loadedATrack.getEvents().getFirst();
        CameraKeyframe loadedCk = (CameraKeyframe) loaded.getTracks().get(2).getAutomationKeyframes().getFirst();

        // Confirmed STABLE IDs across Save -> Load
        assertEquals(c.getId(), loadedCClip.getBoundContainerId());
        assertEquals(cClip.getClipId(), loadedCClip.getClipId());
        assertEquals(aClip.getClipId(), loadedAClip.getClipId());
        assertEquals(cClip.getClipId(), loadedAClip.getSourceClipId());
        assertEquals(ck.getId(), loadedCk.getId());
        assertEquals(light.id(), loaded.getPointLights().getFirst().id());
        assertEquals(marker.getId(), loaded.getMarkers().getFirst().getId());

        // [FIXED P274-F02] AudioEvent UUID is preserved across Save -> Load
        assertEquals(originalAudioEventId, loadedEvent.getId(),
                "AudioEvent.id must be restored stably from persisted kdto.id");

        // [FIXED P274-F03] AudioTrack.trackVolume is persisted and restored accurately
        assertEquals(0.45f, loadedATrack.getTrackVolume(), 1e-4f,
                "AudioTrack.trackVolume must be preserved across reload");
    }

    // ==================== P274-T13 & P274-T14: Container/Audio Link & User-Deleted Audio ====================

    @Test
    void p274T13_and_T14_containerAudioLinkAndUserClearedAudioStayConsistentOnReload() {
        Path file = tempDir.resolve("p274_t13_t14.json");
        TimelineModel src = newOfflineModel();
        TimelineAudioService audio = TimelineAudioService.getInstance();
        src.setAudioLoadHook(audio);
        audio.setTimelineModel(src);
        DirectorServices.get().containerTimeline().setTimelineModel(src);

        TimelineTrack cTrack1 = new TimelineTrack("Container 1", TrackType.CONTAINER);
        TimelineTrack cTrack2 = new TimelineTrack("Container 2", TrackType.CONTAINER);
        src.addTrack(cTrack1);
        src.addTrack(cTrack2);

        Container c1 = createContainer("Alpha");
        Container c2 = createContainer("Beta");
        TimelineClip clip1 = new TimelineClip("Alpha", 0f, 5f, 0);
        clip1.bindToContainer(c1.getId(), c1.getName());
        clip1.getAnimationConfigForEditing().setScope(ClipAnimationConfig.AnimationScope.WHOLE_CONTAINER);
        cTrack1.addClip(clip1);

        TimelineClip clip2 = new TimelineClip("Beta", 2f, 7f, 0);
        clip2.bindToContainer(c2.getId(), c2.getName());
        clip2.getAnimationConfigForEditing().setScope(ClipAnimationConfig.AnimationScope.WHOLE_CONTAINER);
        cTrack2.addClip(clip2);

        assertTrue(audio.generateAudioForClip(clip1));
        assertTrue(audio.generateAudioForClip(clip2));
        // Auto-split produces 2 audio tracks
        List<AudioTrack> srcAudioTracks = src.getTracks().stream()
                .filter(t -> t instanceof AudioTrack).map(t -> (AudioTrack) t).toList();
        assertEquals(2, srcAudioTracks.size());

        // P274-T14: User deletes clip2's audio clip -> save -> reload must NOT regenerate it
        AudioTrack a2 = srcAudioTracks.get(1);
        TimelineClip a2Clip = a2.getClips().getFirst();
        a2.removeClip(a2Clip);
        audio.onClipRemoved(a2Clip);

        assertTrue(TimelineModelPersistence.saveToFile(src, src.getViewportState(), file));

        TimelineModel reloaded = newOfflineModel();
        reloaded.setAudioLoadHook(audio);
        TimelineModelPersistence.loadFromFile(reloaded, reloaded.getViewportState(), file);

        List<AudioTrack> reloadedAudio = reloaded.getTracks().stream()
                .filter(t -> t instanceof AudioTrack).map(t -> (AudioTrack) t).toList();
        assertEquals(2, reloadedAudio.size());
        assertEquals(1, reloadedAudio.get(0).getClips().size(), "clip1 audio preserved");
        assertEquals(0, reloadedAudio.get(1).getClips().size(), "User-deleted clip2 audio must NOT be regenerated on reload");
    }

    // ==================== P274-T15: Reset / New Project SaveGuard Interaction ====================

    @Test
    void p274T15_auditResetAfterLoadFailureSaveGuardInteraction() throws Exception {
        // Simulate a file whose load failed -> SAVE_GUARD blocks writes to it
        Path file = tempDir.resolve("p274_t15_guard.json");
        Files.writeString(file, "{corrupt", StandardCharsets.UTF_8);
        TimelineModel m = newOfflineModel();
        assertThrows(RuntimeException.class, () -> TimelineModelPersistence.loadFromFile(m, m.getViewportState(), file));

        // [FIXED P274-F05] Transactional resetProjectFile preserves backup, commits empty project, and unlocks SAVE_GUARD
        assertTrue(TimelineModelPersistence.resetProjectFile(file));
        assertTrue(Files.exists(file.resolveSibling(file.getFileName() + ".pre-reset.bak")));
        assertTrue(TimelineModelPersistence.saveToFile(m, m.getViewportState(), file),
                "After authorized transactional reset succeeds, subsequent save() must succeed");
    }

    // ==================== P274-T16, T17, T18: Atomic Write Fault Injection, Status, Cleanup ====================

    @Test
    void p274T16_T17_T18_atomicWriteFaultInjectionSaveStatusAndTempCleanup() throws Exception {
        Path file = tempDir.resolve("p274_t16_atomic.json");
        String initial = "{\"schemaVersion\":2,\"tracks\":[]}";
        AtomicFileWriter.writeString(file, initial);

        // P274-T16a: Writer throws mid-write -> original file intact, no .tmp left behind
        assertThrows(IOException.class, () -> AtomicFileWriter.write(file, temp -> {
            Files.writeString(temp, "{\"partial\":", StandardCharsets.UTF_8);
            throw new IOException("Simulated disk full mid-write");
        }));
        assertEquals(initial, Files.readString(file, StandardCharsets.UTF_8),
                "Mid-write failure must leave last valid file completely untouched");
        try (Stream<Path> entries = Files.list(tempDir)) {
            assertEquals(0, entries.filter(p -> p.getFileName().toString().endsWith(".tmp")).count(),
                    "Temporary file must be cleaned up after write failure");
        }

        // P274-T17: Save failure latches PersistenceSaveStatus; subsequent success clears latch
        PersistenceSaveStatus.resetForTests();
        Path dirAsFile = tempDir.resolve("cannot_write_dir");
        Files.createDirectories(dirAsFile);
        TimelineModel model = newOfflineModel();
        assertFalse(TimelineModelPersistence.saveToFile(model, model.getViewportState(), dirAsFile));
        assertTrue(PersistenceSaveStatus.hasFailure(PersistenceSaveStatus.Domain.TIMELINE),
                "Save failure must latch PersistenceSaveStatus");
        assertTrue(TimelineModelPersistence.saveToFile(model, model.getViewportState(), file));
        assertFalse(PersistenceSaveStatus.hasFailure(PersistenceSaveStatus.Domain.TIMELINE),
                "Subsequent successful save must clear latched failure");

        // P274-T18: Rapid repeated saves leave zero .tmp leftovers and valid final file + .bak
        for (int i = 0; i < 10; i++) {
            model.setDuration(20f + i);
            assertTrue(TimelineModelPersistence.saveToFile(model, model.getViewportState(), file));
        }
        try (Stream<Path> entries = Files.list(tempDir)) {
            assertEquals(0, entries.filter(p -> p.getFileName().toString().endsWith(".tmp")).count(),
                    "Repeated saves must leave zero .tmp files");
        }
        TimelineModel verify = newOfflineModel();
        TimelineModelPersistence.loadFromFile(verify, verify.getViewportState(), file);
        assertEquals(29f, verify.getDuration(), 1e-4f);
    }
}
