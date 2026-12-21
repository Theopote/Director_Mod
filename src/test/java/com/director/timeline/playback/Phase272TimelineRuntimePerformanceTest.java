package com.director.timeline.playback;

import com.director.client.WorldPlaySession;
import com.director.core.DirectorServices;
import com.director.timeline.model.TimelineModel;
import com.director.timeline.model.TimelineTrack;
import com.director.timeline.model.TimelineViewportState;
import com.director.timeline.model.TrackType;
import com.director.timeline.model.audio.AudioTrack;
import com.director.timeline.model.time.TimeKeyframe;
import com.director.timeline.playback.camera.CameraRuntime;
import com.director.timeline.playback.camera.TimelineCameraController;
import com.director.timeline.playback.season.TimelineSeasonController;
import com.director.timeline.playback.time.TimelineWorldController;
import com.director.timeline.playback.weather.TimelineWeatherController;
import com.director.ui.timeline.playback.PlaybackOrchestrator;
import com.director.ui.timeline.playback.TimelineAudioController;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.Arrays;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Phase 2.7.2 regression & quantitative benchmark tests (Groups A, B, C, D, F, G + DIR-072-07).
 */
class Phase272TimelineRuntimePerformanceTest {

    private TimelineModel previousTimelineModel;
    private TimelineModel model;
    private PlaybackOrchestrator orchestrator;

    @BeforeAll
    static void initServices() {
        DirectorServices.initialize();
    }

    @BeforeEach
    void setUp() {
        var service = DirectorServices.get().containerTimeline();
        previousTimelineModel = service.getTimelineModel();

        model = new TimelineModel(new TimelineViewportState(), false);
        model.setSuppressPersistenceWrites(true);
        model.setDuration(60f);
        service.setTimelineModel(model);

        orchestrator = PlaybackOrchestrator.get();
        orchestrator.bindModel(null);
        orchestrator.bindModel(model);
    }

    @AfterEach
    void tearDown() {
        model.setPlaying(false);
        orchestrator.bindModel(null);
        DirectorServices.get().containerTimeline().setTimelineModel(previousTimelineModel);
        TimelineCameraController.getInstance().init(null);
        TimelineWeatherController.getInstance().clear();
        TimelineWorldController.getInstance().init(null);
        TimelineSeasonController.getInstance().init(null);
        TimelineAudioController.getInstance().setTimelineModel(null);
        CameraRuntime.getInstance().reset();
    }

    /** Group A & B: 300 stationary paused frames perform 0 sampler rebuilds; track mutations invalidate cleanly. */
    @Test
    void groupsAAndB_audioSamplerAvoidsPerFrameRebuildAndInvalidatesOnTrackChange() {
        AudioTrack audio1 = new AudioTrack("BGM-1");
        model.addTrack(audio1);

        var audioCtrl = TimelineAudioController.getInstance();
        audioCtrl.setTimelineModel(model);
        audioCtrl.update();

        long rebuildsBefore = audioCtrl.getSamplerRebuildCount();
        for (int i = 0; i < 300; i++) {
            orchestrator.tick(0f);
        }
        assertEquals(rebuildsBefore, audioCtrl.getSamplerRebuildCount(),
                "300 stationary paused frames must trigger 0 audio sampler rebuilds");

        // Adding a new audio track while paused must invalidate & rebuild
        AudioTrack audio2 = new AudioTrack("SFX-2");
        model.addTrack(audio2);
        audioCtrl.update();
        assertTrue(audioCtrl.getSamplerRebuildCount() > rebuildsBefore,
                "Adding an audio track must rebuild samplers");

        long afterAdd = audioCtrl.getSamplerRebuildCount();
        // Removing an audio track while paused must invalidate & rebuild
        model.removeTrack(audio1);
        audioCtrl.update();
        assertTrue(audioCtrl.getSamplerRebuildCount() > afterAdd,
                "Removing an audio track must rebuild samplers");
    }

    /** Group C & D: Stationary world time reuses cached TimeSample; keyframe edits at same playhead invalidate. */
    @Test
    void groupsCAndD_worldTimeReusesCacheAndInvalidatesOnKeyframeEditAtSamePlayhead() {
        TimelineTrack timeTrack = new TimelineTrack("Time", TrackType.TIME);
        TimeKeyframe k0 = timeKey(0f, 1000L);
        TimeKeyframe k1 = timeKey(10f, 13000L);
        timeTrack.addAutomationKeyframe(k0);
        timeTrack.addAutomationKeyframe(k1);
        model.addTrack(timeTrack);

        var worldCtrl = TimelineWorldController.getInstance();
        worldCtrl.init(model);
        worldCtrl.setActiveTimeTrack(timeTrack);
        worldCtrl.setEnabled(true);

        model.setCurrentTime(5.0f);
        worldCtrl.update();
        long firstSamples = worldCtrl.getLogicalSampleCount();
        long hitsBefore = worldCtrl.getSampleCacheHitCount();
        var initialSample = worldCtrl.getCurrentSample();
        assertNotNull(initialSample);
        long initialTicks = initialSample.getWorldTimeTicks();

        // 300 stationary paused frames -> 0 new logical samples, 300 cache hits, same TimeSample instance
        for (int i = 0; i < 300; i++) {
            worldCtrl.update();
        }
        assertEquals(firstSamples, worldCtrl.getLogicalSampleCount(),
                "Stationary paused frames must reuse cached TimeSample");
        assertEquals(hitsBefore + 300, worldCtrl.getSampleCacheHitCount());
        assertSame(initialSample, worldCtrl.getCurrentSample());

        // Edit keyframe while playhead stays at 5.0f -> must invalidate & recompute
        k1.setWorldTimeTicks(21000L);
        worldCtrl.rebuildFromActiveTrack();
        worldCtrl.update();
        assertTrue(worldCtrl.getLogicalSampleCount() > firstSamples,
                "Editing TimeKeyframe at same playhead must invalidate cache");
        assertNotEquals(initialTicks, worldCtrl.getCurrentSample().getWorldTimeTicks());
    }

    /** Group F & G: World session bump / project switch invalidate caches; play/seek/reverse/export match. */
    @Test
    void groupsFAndG_worldSwitchInvalidatesAndForwardSeekReverseExportMatch() {
        TimelineTrack timeTrack = new TimelineTrack("Time", TrackType.TIME);
        timeTrack.addAutomationKeyframe(timeKey(0f, 0L));
        timeTrack.addAutomationKeyframe(timeKey(10f, 12000L));
        model.addTrack(timeTrack);

        var worldCtrl = TimelineWorldController.getInstance();
        worldCtrl.init(model);
        worldCtrl.setActiveTimeTrack(timeTrack);
        worldCtrl.setEnabled(true);

        // 1. Forward play to 5.0s
        model.setCurrentTime(0f);
        model.setPlaying(true);
        for (int i = 0; i < 50; i++) {
            orchestrator.tick(0.1f);
        }
        model.setPlaying(false);
        long playTicks = worldCtrl.getCurrentSample().getWorldTimeTicks();

        // 2. Direct seek 0 -> 5.0s
        model.setCurrentTime(0f);
        orchestrator.tick(0f);
        model.setCurrentTime(5.0f);
        orchestrator.tick(0f);
        assertEquals(playTicks, worldCtrl.getCurrentSample().getWorldTimeTicks());

        // 3. Reverse seek 10 -> 5.0s
        model.setCurrentTime(10.0f);
        orchestrator.tick(0f);
        model.setCurrentTime(5.0f);
        orchestrator.tick(0f);
        assertEquals(playTicks, worldCtrl.getCurrentSample().getWorldTimeTicks());

        // 4. Export sampling at 5.0s
        TimelinePlaybackSampler.sampleWorldForExport(5.0f);
        assertEquals(playTicks, worldCtrl.getCurrentSample().getWorldTimeTicks());

        // 5. WorldPlaySession bump invalidates cache
        long samplesBeforeBump = worldCtrl.getLogicalSampleCount();
        WorldPlaySession.bump();
        worldCtrl.update();
        assertTrue(worldCtrl.getLogicalSampleCount() > samplesBeforeBump,
                "WorldPlaySession.bump() must invalidate cached world-time sample");
    }

    /** DIR-072-07: Quantitative CPU benchmark across Small (10/100), Medium (50/2000), and Large (100/10000) scales. */
    @Test
    void dir07207_quantitativeBenchmarkSmallMediumLargeScales() {
        runScaleBenchmark("SMALL", 10, 100);
        runScaleBenchmark("MEDIUM", 50, 2000);
        runScaleBenchmark("LARGE", 100, 10000);
    }

    private void runScaleBenchmark(String label, int trackCount, int totalKeyframes) {
        TimelineModel benchModel = new TimelineModel(new TimelineViewportState(), false);
        benchModel.setSuppressPersistenceWrites(true);
        benchModel.setDuration(120f);

        int keysPerTrack = Math.max(1, totalKeyframes / trackCount);
        TimelineTrack timeTrack = new TimelineTrack("Time-0", TrackType.TIME);
        for (int k = 0; k < keysPerTrack; k++) {
            float t = (120f * k) / Math.max(1, keysPerTrack - 1);
            timeTrack.addAutomationKeyframe(timeKey(t, (k * 600L) % 24000L));
        }
        benchModel.addTrack(timeTrack);

        for (int i = 1; i < trackCount; i++) {
            if (i % 4 == 0) {
                benchModel.addTrack(new AudioTrack("Audio-" + i));
            } else {
                TimelineTrack tTrack = new TimelineTrack("Time-" + i, TrackType.TIME);
                for (int k = 0; k < keysPerTrack; k++) {
                    float t = (120f * k) / Math.max(1, keysPerTrack - 1);
                    tTrack.addAutomationKeyframe(timeKey(t, (k * 300L) % 24000L));
                }
                benchModel.addTrack(tTrack);
            }
        }

        DirectorServices.get().containerTimeline().setTimelineModel(benchModel);
        var worldCtrl = TimelineWorldController.getInstance();
        worldCtrl.init(benchModel);
        worldCtrl.setActiveTimeTrack(timeTrack);
        worldCtrl.setEnabled(true);
        orchestrator.bindModel(benchModel);

        benchModel.setCurrentTime(45.0f);
        // Warmup
        for (int i = 0; i < 20; i++) {
            orchestrator.tick(0f);
        }

        var audioCtrl = TimelineAudioController.getInstance();
        long audioRebuildsBefore = audioCtrl.getSamplerRebuildCount();
        long worldSamplesBefore = worldCtrl.getLogicalSampleCount();
        long worldHitsBefore = worldCtrl.getSampleCacheHitCount();

        int frames = 300;
        long[] pausedNanos = new long[frames];
        for (int i = 0; i < frames; i++) {
            long t0 = System.nanoTime();
            orchestrator.tick(0f);
            pausedNanos[i] = System.nanoTime() - t0;
        }
        long audioRebuildsDelta = audioCtrl.getSamplerRebuildCount() - audioRebuildsBefore;
        long worldSamplesDelta = worldCtrl.getLogicalSampleCount() - worldSamplesBefore;
        long worldHitsDelta = worldCtrl.getSampleCacheHitCount() - worldHitsBefore;

        assertEquals(0L, audioRebuildsDelta, label + " paused audio rebuilds must be 0");
        assertEquals(0L, worldSamplesDelta, label + " paused world logical samples must be 0");
        assertEquals(frames, worldHitsDelta, label + " paused world cache hits must equal frame count");

        // Scrubbing benchmark (300 moving frames)
        long[] scrubNanos = new long[frames];
        for (int i = 0; i < frames; i++) {
            benchModel.setCurrentTime((i * 0.4f) % 120f);
            long t0 = System.nanoTime();
            orchestrator.tick(0f);
            scrubNanos[i] = System.nanoTime() - t0;
        }

        Arrays.sort(pausedNanos);
        Arrays.sort(scrubNanos);
        System.out.printf("[DIR-072-07][%s tracks=%d keys=%d] paused_p50=%.4fms p95=%.4fms p99=%.4fms | "
                        + "scrub_p50=%.4fms p95=%.4fms p99=%.4fms | audioRebuilds=%d worldSamples=%d worldHits=%d%n",
                label, trackCount, totalKeyframes,
                pausedNanos[frames / 2] / 1e6, pausedNanos[(int) (frames * 0.95)] / 1e6, pausedNanos[(int) (frames * 0.99)] / 1e6,
                scrubNanos[frames / 2] / 1e6, scrubNanos[(int) (frames * 0.95)] / 1e6, scrubNanos[(int) (frames * 0.99)] / 1e6,
                audioRebuildsDelta, worldSamplesDelta, worldHitsDelta);

        // Restore test model
        DirectorServices.get().containerTimeline().setTimelineModel(model);
        orchestrator.bindModel(model);
    }

    private static TimeKeyframe timeKey(float timeSeconds, long worldTicks) {
        TimeKeyframe kf = new TimeKeyframe("t@" + timeSeconds, timeSeconds);
        kf.setWorldTimeTicks(worldTicks);
        return kf;
    }
}
