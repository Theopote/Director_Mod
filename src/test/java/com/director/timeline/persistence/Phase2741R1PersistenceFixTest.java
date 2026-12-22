package com.director.timeline.persistence;

import com.director.core.DirectorServices;
import com.director.core.container.Container;
import com.director.core.container.ContainerManager;
import com.director.core.container.ContainerType;
import com.director.persistence.AtomicFileWriter;
import com.director.persistence.PersistenceSaveStatus;
import com.director.persistence.WorldJsonFile;
import com.director.timeline.container.ContainerTimelineService;
import com.director.timeline.model.TimelineClip;
import com.director.timeline.model.TimelineModel;
import com.director.timeline.model.TimelineTrack;
import com.director.timeline.model.TimelineViewportState;
import com.director.timeline.model.TrackType;
import com.director.timeline.model.audio.AudioEvent;
import com.director.timeline.model.audio.AudioTrack;
import com.director.ui.timeline.commands.MoveClipCommand;
import com.google.gson.GsonBuilder;
import net.minecraft.util.math.BlockPos;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Phase 2.7.4.1-R1 — Dedicated regression, transactional reset, fault-injection,
 * and 10k/30k/50k audio-event capacity benchmark suite (R1-T01 through R1-T28).
 */
class Phase2741R1PersistenceFixTest {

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
        c.addBlocks(List.of(new BlockPos(0, 64, 0)));
        DirectorServices.get().containers().addContainer(c);
        createdContainers.add(c);
        return c;
    }

    // ==================== R1-T02, T04, T05: Unknown Track Partial Recovery ====================

    @Test
    void r1T02_T04_T05_unknownTrackEntersPartialRecoveryPreservesRawBackupAndBlocksAutosave() throws Exception {
        Path file = tempDir.resolve("r1_unknown_track.json");
        String raw = """
                {
                  "schemaVersion": 2,
                  "tracks": [
                    { "name": "Camera 1", "typeName": "CAMERA", "clips": [], "automationKeyframes": [] },
                    { "name": "FutureFX", "typeName": "FUTURE_PARTICLE_FX", "clips": [], "automationKeyframes": [] }
                  ]
                }
                """;
        Files.writeString(file, raw, StandardCharsets.UTF_8);

        TimelineModel model = newOfflineModel();
        TimelineModelPersistence.loadFromFile(model, model.getViewportState(), file);

        assertEquals(1, model.getTrackCount(), "Valid CAMERA track recovered, unknown track skipped");
        assertEquals(TrackType.CAMERA, model.getTracks().getFirst().getType());
        assertTrue(model.isRecoveredPartialLoad());

        // Original raw JSON preserved verbatim in backup
        Path backup;
        try (Stream<Path> s = Files.list(tempDir)) {
            backup = s.filter(p -> p.getFileName().toString().contains(".recovered-tracks-")).findFirst().orElse(null);
        }
        assertNotNull(backup, "Recovery backup file must be created");
        assertEquals(raw, Files.readString(backup, StandardCharsets.UTF_8));

        // Unconfirmed save/autosave blocked
        assertFalse(TimelineModelPersistence.saveToFile(model, model.getViewportState(), file));
        assertEquals(raw, Files.readString(file, StandardCharsets.UTF_8));
    }

    // ==================== R1-T07, T08: AudioEvent Stable UUID & Duplicate/Missing Handling ====================

    @Test
    void r1T07_T08_audioEventStableUuidSaveLoadSaveAndMissingDuplicateHandling() throws Exception {
        Path file = tempDir.resolve("r1_audio_event_ids.json");
        UUID dupId = UUID.randomUUID();
        String json = """
                {
                  "schemaVersion": 2,
                  "tracks": [
                    {
                      "name": "Audio 1",
                      "typeName": "AUDIO",
                      "clips": [],
                      "automationKeyframes": [
                        { "type": "AudioEvent", "id": "%s", "audioLabel": "First", "audioSoundId": "minecraft:block.stone.place", "time": 1.0, "audioVolume": 0.7, "audioPitch": 1.2, "audioEnabled": true },
                        { "type": "AudioEvent", "id": "%s", "audioLabel": "Dup", "audioSoundId": "minecraft:block.stone.place", "time": 2.0, "audioVolume": 0.5, "audioPitch": 0.8, "audioEnabled": false },
                        { "type": "AudioEvent", "audioLabel": "MissingId", "audioSoundId": "minecraft:block.wood.place", "time": 3.0, "audioVolume": 0.9, "audioPitch": 1.0, "audioEnabled": true }
                      ]
                    }
                  ]
                }
                """.formatted(dupId, dupId);
        Files.writeString(file, json, StandardCharsets.UTF_8);

        TimelineModel loaded = newOfflineModel();
        TimelineModelPersistence.loadFromFile(loaded, loaded.getViewportState(), file);
        AudioTrack at = (AudioTrack) loaded.getTracks().getFirst();
        assertEquals(3, at.getEvents().size());

        AudioEvent e0 = at.getEvents().get(0);
        AudioEvent e1 = at.getEvents().get(1);
        AudioEvent e2 = at.getEvents().get(2);
        assertEquals(dupId, e0.getId(), "First valid UUID must be preserved");
        assertNotEquals(dupId, e1.getId(), "Duplicate UUID must be reallocated safely");
        assertNotNull(e2.getId(), "Missing UUID must be allocated safely");
        assertNotEquals(e1.getId(), e2.getId());
        // Properties untouched
        assertEquals(0.7f, e0.getVolume(), 1e-4f);
        assertEquals(1.2f, e0.getPitch(), 1e-4f);
        assertTrue(e0.isEnabled());
        assertFalse(e1.isEnabled());

        // Save -> Load again: all 3 UUIDs remain identical!
        Path file2 = tempDir.resolve("r1_audio_event_ids_2.json");
        assertTrue(TimelineModelPersistence.saveToFile(loaded, loaded.getViewportState(), file2));
        TimelineModel reloaded = newOfflineModel();
        TimelineModelPersistence.loadFromFile(reloaded, reloaded.getViewportState(), file2);
        AudioTrack at2 = (AudioTrack) reloaded.getTracks().getFirst();
        assertEquals(e0.getId(), at2.getEvents().get(0).getId());
        assertEquals(e1.getId(), at2.getEvents().get(1).getId());
        assertEquals(e2.getId(), at2.getEvents().get(2).getId());
    }

    // ==================== R1-T09, T10, T11: AudioTrack Volume Persistence ====================

    @Test
    void r1T09_T10_T11_multiAudioTrackVolumesZeroVolumeAndLegacyDefaultCompatibility() throws Exception {
        Path file = tempDir.resolve("r1_audio_volumes.json");
        TimelineModel src = newOfflineModel();
        AudioTrack bgm = new AudioTrack("BGM");
        bgm.setTrackVolume(0.30f);
        AudioTrack sfx = new AudioTrack("BuildSFX");
        sfx.setTrackVolume(0.70f);
        AudioTrack silent = new AudioTrack("ZeroTrack");
        silent.setTrackVolume(0.0f);
        // NaN must be ignored safely
        silent.setTrackVolume(Float.NaN);
        src.addTrack(bgm);
        src.addTrack(sfx);
        src.addTrack(silent);

        assertTrue(TimelineModelPersistence.saveToFile(src, src.getViewportState(), file));

        TimelineModel loaded = newOfflineModel();
        TimelineModelPersistence.loadFromFile(loaded, loaded.getViewportState(), file);
        assertEquals(0.30f, ((AudioTrack) loaded.getTracks().get(0)).getTrackVolume(), 1e-4f);
        assertEquals(0.70f, ((AudioTrack) loaded.getTracks().get(1)).getTrackVolume(), 1e-4f);
        assertEquals(0.0f, ((AudioTrack) loaded.getTracks().get(2)).getTrackVolume(), 1e-4f,
                "0.0f must be restored accurately, not treated as missing");

        // R1-T11: Legacy file without audioTrackVolume defaults to 1.0f
        Path legacy = tempDir.resolve("r1_legacy_no_vol.json");
        Files.writeString(legacy, """
                {"schemaVersion":2,"tracks":[{"name":"OldAudio","typeName":"AUDIO","clips":[],"automationKeyframes":[]}]}
                """, StandardCharsets.UTF_8);
        TimelineModel legacyLoaded = newOfflineModel();
        TimelineModelPersistence.loadFromFile(legacyLoaded, legacyLoaded.getViewportState(), legacy);
        assertEquals(1.0f, ((AudioTrack) legacyLoaded.getTracks().getFirst()).getTrackVolume(), 1e-4f);
    }

    // ==================== R1-T12..T19: Transactional Reset Safety & Isolation ====================

    @Test
    void r1T12_T13_T14_T15_T16_T17_T18_T19_transactionalResetSafetyAndIsolation() throws Exception {
        Path worldA = tempDir.resolve("worldA_timeline.json");
        Path worldB = tempDir.resolve("worldB_timeline.json");
        Path independentResource = tempDir.resolve("containers.json");
        Files.writeString(independentResource, "{\"containers\":[]}", StandardCharsets.UTF_8);

        // Arm SAVE_GUARD on worldB (another world) to verify reset of worldA never touches worldB
        Files.writeString(worldB, "{corrupt_worldB", StandardCharsets.UTF_8);
        TimelineModel mB = newOfflineModel();
        assertThrows(RuntimeException.class, () -> TimelineModelPersistence.loadFromFile(mB, mB.getViewportState(), worldB));

        // R1-T13 & T17: Damaged worldA fails load (SAVE_GUARD armed), then transactional reset succeeds & unlocks worldA
        String corruptA = "{corrupt_worldA";
        Files.writeString(worldA, corruptA, StandardCharsets.UTF_8);
        TimelineModel modelA = new TimelineModel(new TimelineViewportState(), false);
        modelA.setSuppressPersistenceWrites(false);
        assertThrows(RuntimeException.class, () -> TimelineModelPersistence.loadFromFile(modelA, modelA.getViewportState(), worldA));
        assertFalse(TimelineModelPersistence.saveToFile(modelA, modelA.getViewportState(), worldA),
                "Ordinary save must remain blocked by SAVE_GUARD");

        assertTrue(modelA.resetToEmpty(worldA), "Authorized transactional reset must succeed");
        Path preResetBak = worldA.resolveSibling(worldA.getFileName() + ".pre-reset.bak");
        assertTrue(Files.exists(preResetBak), "Pre-reset snapshot must be preserved");
        assertEquals(corruptA, Files.readString(preResetBak, StandardCharsets.UTF_8));
        assertTrue(TimelineModelPersistence.saveToFile(modelA, modelA.getViewportState(), worldA),
                "After successful reset, subsequent saves to worldA must succeed");

        // R1-T18 & T19: worldB SAVE_GUARD still armed; independent resource untouched
        assertFalse(TimelineModelPersistence.saveToFile(mB, mB.getViewportState(), worldB),
                "Resetting worldA must NOT clear SAVE_GUARD for worldB");
        assertTrue(Files.exists(independentResource), "Reset must not delete unrelated resources");

        // R1-T14: Pre-reset backup fails (backup path is a non-empty directory) -> live model & primary file preserved!
        TimelineTrack keepTrack = new TimelineTrack("KeepMe", TrackType.CAMERA);
        modelA.addTrack(keepTrack);
        assertTrue(TimelineModelPersistence.saveToFile(modelA, modelA.getViewportState(), worldA));
        String beforeBackupFail = Files.readString(worldA, StandardCharsets.UTF_8);
        Path dirAsBackup = tempDir.resolve("dir_as_backup");
        Files.createDirectories(dirAsBackup);
        Files.writeString(dirAsBackup.resolve("blocker.txt"), "x", StandardCharsets.UTF_8);
        assertFalse(TimelineModelPersistence.resetProjectFile(worldA, dirAsBackup),
                "Pre-reset backup failure must abort reset");
        assertEquals(beforeBackupFail, Files.readString(worldA, StandardCharsets.UTF_8),
                "Primary file must remain intact when backup fails");

        // R1-T15 & T16: Target write failure (target is a directory) -> live model, tracks & SAVE_GUARD preserved!
        Path dirAsTarget = tempDir.resolve("dir_as_target");
        Files.createDirectories(dirAsTarget);
        assertThrows(RuntimeException.class, () -> TimelineModelPersistence.loadFromFile(modelA, modelA.getViewportState(), dirAsTarget));
        int tracksBefore = modelA.getTrackCount();
        assertFalse(modelA.resetToEmpty(dirAsTarget), "Reset must return false when target write fails");
        assertEquals(tracksBefore, modelA.getTrackCount(),
                "Live model tracks must NOT be cleared when disk reset fails (F04)");
        assertFalse(TimelineModelPersistence.saveToFile(modelA, modelA.getViewportState(), dirAsTarget),
                "SAVE_GUARD must remain armed after failed reset (F05)");
    }

    // ==================== R1-T20, T21: Compact JSON Compatibility & 10k/30k/50k Capacity Benchmark ====================

    @Test
    void r1T20_T21_compactJsonCompatibilityAndLargeScale10k30k50kCapacityBenchmark() throws Exception {
        // R1-T20: Old pretty-printed JSON loads cleanly; saving writes compact JSON (no pretty newlines)
        TimelineModel small = newOfflineModel();
        small.addTrack(new TimelineTrack("Cam", TrackType.CAMERA));
        String oldPretty = new GsonBuilder().setPrettyPrinting().create()
                .toJson(TimelineModelPersistence.toDTO(small, small.getViewportState()));
        Path compatFile = tempDir.resolve("r1_compat.json");
        Files.writeString(compatFile, oldPretty, StandardCharsets.UTF_8);
        TimelineModel loaded = newOfflineModel();
        TimelineModelPersistence.loadFromFile(loaded, loaded.getViewportState(), compatFile);
        assertTrue(TimelineModelPersistence.saveToFile(loaded, loaded.getViewportState(), compatFile));
        String savedCompact = Files.readString(compatFile, StandardCharsets.UTF_8);
        assertFalse(savedCompact.contains("\n  "), "Saved timeline JSON must be compact without pretty indentation");

        // R1-T21: Measure 10,000 / 30,000 / 50,000 audio events (real execution)
        for (int eventCount : new int[]{10_000, 30_000, 50_000}) {
            TimelineModel bench = newOfflineModel();
            bench.setDuration(600f);
            AudioTrack at = new AudioTrack("AudioBench");
            bench.addTrack(at);
            List<AudioEvent> events = new ArrayList<>(eventCount);
            for (int i = 0; i < eventCount; i++) {
                events.add(new AudioEvent("E" + i, "minecraft:block.stone.place", i * 0.01f));
            }
            at.addEvents(events);

            Path benchFile = tempDir.resolve("r1_bench_" + eventCount + ".json");
            long tSave0 = System.nanoTime();
            boolean saved = TimelineModelPersistence.saveToFile(bench, bench.getViewportState(), benchFile);
            long tSave1 = System.nanoTime();
            assertTrue(saved, "Compact JSON must fit " + eventCount + " audio events under 64 MiB");

            long bytes = Files.size(benchFile);
            TimelineModel verify = newOfflineModel();
            long tLoad0 = System.nanoTime();
            TimelineModelPersistence.loadFromFile(verify, verify.getViewportState(), benchFile);
            long tLoad1 = System.nanoTime();

            System.out.printf(java.util.Locale.ROOT,
                    "[R1-T21 BENCH] events=%d compactBytes=%d (%.2f MiB) saveMs=%.1f loadMs=%.1f%n",
                    eventCount, bytes, bytes / (1024.0 * 1024.0),
                    (tSave1 - tSave0) / 1e6, (tLoad1 - tLoad0) / 1e6);
            assertEquals(eventCount, ((AudioTrack) verify.getTracks().getFirst()).getEvents().size());
        }
    }

    // ==================== R1-T24: Container Uniqueness & Cross-Track Move Round-Trip ====================

    @Test
    void r1T24_containerUniquenessAndCrossTrackMoveRoundTrip() {
        Path file = tempDir.resolve("r1_t24_cross_track.json");
        TimelineModel src = newOfflineModel();
        DirectorServices.get().containerTimeline().setTimelineModel(src);
        TimelineTrack t1 = new TimelineTrack("Container 1", TrackType.CONTAINER);
        TimelineTrack t2 = new TimelineTrack("Container 2", TrackType.CONTAINER);
        src.addTrack(t1);
        src.addTrack(t2);

        Container c = createContainer("Bridge");
        TimelineClip clip = new TimelineClip("Bridge", 1f, 5f, 0xFF4488CC);
        clip.bindToContainer(c.getId(), c.getName());
        assertTrue(t1.addClip(clip));
        UUID originalClipId = clip.getClipId();

        new MoveClipCommand(src, clip, t1, t2, 1f, 5f, 3f, 7f).execute();
        assertTrue(TimelineModelPersistence.saveToFile(src, src.getViewportState(), file));

        TimelineModel reloaded = newOfflineModel();
        TimelineModelPersistence.loadFromFile(reloaded, reloaded.getViewportState(), file);
        assertEquals(0, reloaded.getTracks().get(0).getClips().size());
        assertEquals(1, reloaded.getTracks().get(1).getClips().size());
        TimelineClip rClip = reloaded.getTracks().get(1).getClips().getFirst();
        assertEquals(originalClipId, rClip.getClipId());
        assertEquals(c.getId(), rClip.getBoundContainerId());
        assertEquals(3f, rClip.getStartTime(), 1e-4f);
    }

    // ==================== R1-T28: Concurrent Saves to Same File ====================

    @Test
    void r1T28_concurrentSavesToSameFileStayValidWithZeroTempLeftovers() throws Exception {
        Path file = tempDir.resolve("r1_t28_concurrent.json");
        ExecutorService pool = Executors.newFixedThreadPool(4);
        try {
            List<Callable<Boolean>> tasks = new ArrayList<>();
            for (int i = 0; i < 12; i++) {
                final float dur = 20f + i;
                tasks.add(() -> {
                    TimelineModel m = newOfflineModel();
                    m.setDuration(dur);
                    return TimelineModelPersistence.saveToFile(m, m.getViewportState(), file);
                });
            }
            for (Future<Boolean> f : pool.invokeAll(tasks)) {
                assertTrue(f.get(), "Each serialized concurrent save must succeed");
            }
        } finally {
            pool.shutdownNow();
        }
        try (Stream<Path> s = Files.list(tempDir)) {
            assertEquals(0, s.filter(p -> p.getFileName().toString().endsWith(".tmp")).count(),
                    "Zero .tmp files may remain after concurrent saves");
        }
        TimelineModel check = newOfflineModel();
        assertNotNull(TimelineModelPersistence.loadFromFile(check, check.getViewportState(), file));
        assertTrue(check.getDuration() >= 20f && check.getDuration() <= 31f);
    }
}
