package com.director.timeline.persistence;

import com.director.core.DirectorServices;
import com.director.core.container.Container;
import com.director.core.container.ContainerManager;
import com.director.core.container.ContainerType;
import com.director.core.voxel.VoxelClip;
import com.director.core.voxel.VoxelGraphic;
import com.director.lighting.LightTimelineClip;
import com.director.lighting.PointLight;
import com.director.persistence.DirectorProjectArchive;
import com.director.persistence.PersistenceSaveStatus;
import com.director.persistence.ProjectWorldBinding;
import com.director.timeline.model.TimelineClip;
import com.director.timeline.model.TimelineModel;
import com.director.timeline.model.TimelineTrack;
import com.director.timeline.model.TimelineViewportState;
import com.director.timeline.model.TrackType;
import com.director.timeline.model.audio.AudioEvent;
import com.director.timeline.model.audio.AudioTrack;
import com.director.timeline.model.camera.CameraKeyframe;
import com.director.timeline.model.camera.path.CustomPathClip;
import com.director.timeline.model.season.SeasonKeyframe;
import com.director.timeline.model.time.TimeKeyframe;
import com.director.timeline.model.weather.WeatherKeyframe;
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
import java.util.Arrays;
import java.util.List;

/**
 * Phase 2.7.4.1-R2: 独立基准测量（预热 + 3 轮取中位数与范围，不做易抖动毫秒硬断言）。
 */
class Phase2741R2CapacityBenchmarkTest {

    private static final ProjectWorldBinding.Binding WORLD_BENCH = ProjectWorldBinding.Binding.reliable(
            "world-uuid:99990000-0000-0000-0000-000000000001", "minecraft:overworld", "BenchWorld", "sess-bench");

    @TempDir
    Path tempDir;

    @BeforeAll
    static void init() {
        DirectorServices.initialize();
    }

    @BeforeEach
    void setUp() {
        ProjectWorldBinding.overrideForTesting(WORLD_BENCH);
    }

    @AfterEach
    void tearDown() {
        ProjectWorldBinding.overrideForTesting(null);
        PersistenceSaveStatus.resetForTests();
    }

    private TimelineModel newOfflineModel() {
        TimelineModel m = new TimelineModel(new TimelineViewportState(), false);
        m.setSuppressPersistenceWrites(true);
        return m;
    }

    private TimelineModel buildAudioProject(int eventCount) {
        TimelineModel m = newOfflineModel();
        m.setDuration(Math.max(20f, eventCount * 0.01f));
        AudioTrack audio = new AudioTrack("Audio 1");
        audio.setTrackVolume(0.75f);
        for (int i = 0; i < eventCount; i++) {
            AudioEvent ev = new AudioEvent("Block " + i, "minecraft:block.stone.place", i * 0.01f);
            ev.setVolume(0.85f);
            ev.setPitch(1.0f + (i % 5) * 0.05f);
            audio.addEvent(ev);
        }
        m.addTrack(audio);
        return m;
    }

    private TimelineModel buildCameraProject(int keyframeCount) {
        TimelineModel m = newOfflineModel();
        m.setDuration(Math.max(20f, keyframeCount * 0.1f));
        TimelineTrack cam = new TimelineTrack("Camera", TrackType.CAMERA);
        for (int i = 0; i < keyframeCount; i++) {
            CameraKeyframe kf = new CameraKeyframe("K" + i, i * 0.1f);
            kf.setPosition(new Vector3f(i * 0.5f, 70f, -i * 0.25f));
            kf.setRotation(new Vector3f(10f, (i * 3f) % 360f, 0f));
            kf.setFov(70f);
            cam.addAutomationKeyframe(kf);
        }
        m.addTrack(cam);
        return m;
    }

    private TimelineModel buildMixedProject() {
        TimelineModel m = newOfflineModel();
        m.setDuration(120f);
        AudioTrack audio = new AudioTrack("SFX");
        audio.setTrackVolume(0.65f);
        for (int i = 0; i < 10_000; i++) {
            audio.addEvent(new AudioEvent("Stone " + i, "minecraft:block.stone.place", i * 0.01f));
        }
        m.addTrack(audio);

        TimelineTrack cam = new TimelineTrack("Camera", TrackType.CAMERA);
        for (int i = 0; i < 500; i++) {
            CameraKeyframe kf = new CameraKeyframe("Shot" + i, i * 0.2f);
            kf.setPosition(new Vector3f(i, 70f, 0f));
            cam.addAutomationKeyframe(kf);
        }
        CustomPathClip path = new CustomPathClip("Flyby", 10f, 30f);
        for (int i = 0; i < 20; i++) {
            CameraKeyframe pk = new CameraKeyframe("P" + i, 10f + i);
            pk.setPosition(new Vector3f(i * 2f, 80f, i));
            path.addKeyframe(pk);
        }
        cam.addCameraPathClip(path);
        m.addTrack(cam);

        TimelineTrack timeTrack = new TimelineTrack("Time", TrackType.TIME);
        for (int i = 0; i < 50; i++) {
            TimeKeyframe tk = new TimeKeyframe("T" + i, i * 2f);
            tk.setWorldTimeTicks(i * 400L);
            timeTrack.addAutomationKeyframe(tk);
        }
        m.addTrack(timeTrack);

        TimelineTrack weatherTrack = new TimelineTrack("Weather", TrackType.WEATHER);
        for (int i = 0; i < 50; i++) {
            WeatherKeyframe wk = new WeatherKeyframe("W" + i, i * 2f);
            wk.setRainStrength(0.6f);
            weatherTrack.addAutomationKeyframe(wk);
        }
        m.addTrack(weatherTrack);

        TimelineTrack seasonTrack = new TimelineTrack("Season", TrackType.SEASON);
        for (int i = 0; i < 50; i++) {
            SeasonKeyframe sk = new SeasonKeyframe("S" + i, i * 2f);
            sk.setHumidity(0.4f);
            sk.setSnowAmount(0.5f);
            seasonTrack.addAutomationKeyframe(sk);
        }
        m.addTrack(seasonTrack);

        TimelineTrack lightTrack = new TimelineTrack("Lights", TrackType.LIGHT);
        for (int i = 0; i < 10; i++) {
            PointLight pl = PointLight.create(i * 5.0, 70.0, 0.0);
            m.replacePointLight(pl.id(), pl);
            lightTrack.addClip(new LightTimelineClip("L" + i, i * 10f, i * 10f + 8f, pl.id()));
        }
        m.addTrack(lightTrack);

        TimelineTrack cTrack = new TimelineTrack("Containers", TrackType.CONTAINER);
        for (int i = 0; i < 10; i++) {
            TimelineClip clip = new TimelineClip("Building " + i, i * 10f, i * 10f + 8f, 0xFF4488CC);
            cTrack.addClip(clip);
        }
        m.addTrack(cTrack);

        return m;
    }

    private void measureCase(String label, TimelineModel model, boolean measureArchive) throws Exception {
        Path jsonFile = tempDir.resolve(label.replaceAll("[^a-zA-Z0-9_-]", "_") + ".json");
        int rounds = 3;
        double[] dtoMs = new double[rounds];
        double[] saveMs = new double[rounds];
        double[] loadMs = new double[rounds];
        long utf8Bytes = -1;
        boolean saveOk = false;

        // Warmup
        TimelineModelPersistence.toDTO(model, model.getViewportState());

        for (int r = 0; r < rounds; r++) {
            long t0 = System.nanoTime();
            TimelineModelPersistence.toDTO(model, model.getViewportState());
            long t1 = System.nanoTime();
            dtoMs[r] = (t1 - t0) / 1_000_000.0;

            long s0 = System.nanoTime();
            saveOk = TimelineModelPersistence.saveToFile(model, model.getViewportState(), jsonFile);
            long s1 = System.nanoTime();
            saveMs[r] = (s1 - s0) / 1_000_000.0;

            if (saveOk && Files.isRegularFile(jsonFile)) {
                utf8Bytes = Files.size(jsonFile);
                TimelineModel dst = newOfflineModel();
                long l0 = System.nanoTime();
                TimelineModelPersistence.loadFromFile(dst, dst.getViewportState(), jsonFile);
                long l1 = System.nanoTime();
                loadMs[r] = (l1 - l0) / 1_000_000.0;
            }
        }

        Arrays.sort(dtoMs);
        Arrays.sort(saveMs);
        Arrays.sort(loadMs);

        String archiveInfo = "";
        if (measureArchive && saveOk) {
            Path arcPath = tempDir.resolve(label.replaceAll("[^a-zA-Z0-9_-]", "_") + ".director");
            ContainerManager cm = new ContainerManager();
            Container box = new Container("BenchBox", ContainerType.GENERAL);
            box.addBlocks(List.of(new BlockPos(0, 64, 0), new BlockPos(1, 64, 0)));
            cm.addContainer(box);
            var arcRes = DirectorProjectArchive.saveArchive(arcPath, model, model.getViewportState(), cm);
            if (arcRes.success()) {
                archiveInfo = String.format(" | zipBytes=%d (%.2f MiB)",
                        Files.size(arcRes.savedPath()), Files.size(arcRes.savedPath()) / (1024.0 * 1024.0));
            }
        }

        System.out.printf("[R2-BENCH] %-18s | saveOk=%-5s | utf8=%9d B (%6.2f MiB) | dto=%.2fms [%.2f..%.2f] | save=%.2fms [%.2f..%.2f] | load=%.2fms [%.2f..%.2f]%s%n",
                label, saveOk, utf8Bytes, utf8Bytes > 0 ? utf8Bytes / (1024.0 * 1024.0) : 0.0,
                dtoMs[1], dtoMs[0], dtoMs[2],
                saveMs[1], saveMs[0], saveMs[2],
                loadMs[1], loadMs[0], loadMs[2],
                archiveInfo);
    }

    @Test
    void runCapacityAndPerformanceBenchmark() throws Exception {
        measureCase("Audio_1k", buildAudioProject(1_000), false);
        measureCase("Audio_10k", buildAudioProject(10_000), true);
        measureCase("Audio_30k", buildAudioProject(30_000), false);
        measureCase("Audio_50k", buildAudioProject(50_000), true);
        measureCase("Audio_100k", buildAudioProject(100_000), false);
        measureCase("Camera_2k", buildCameraProject(2_000), false);
        measureCase("Mixed_10kAudio", buildMixedProject(), true);
    }
}
