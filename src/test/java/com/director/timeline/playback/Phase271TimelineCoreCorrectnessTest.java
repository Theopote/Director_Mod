package com.director.timeline.playback;

import com.director.client.WorldPlaySession;
import com.director.client.world.WorldRenderOverride;
import com.director.core.DirectorServices;
import com.director.timeline.model.TimelineInterpolation;
import com.director.timeline.model.TimelineModel;
import com.director.timeline.model.TimelineTrack;
import com.director.timeline.model.TimelineViewportState;
import com.director.timeline.model.TrackType;
import com.director.timeline.model.season.SeasonKeyframe;
import com.director.timeline.model.weather.WeatherKeyframe;
import com.director.timeline.playback.camera.CameraRuntime;
import com.director.timeline.playback.camera.TimelineCameraController;
import com.director.timeline.playback.season.TimelineSeasonController;
import com.director.timeline.playback.time.TimelineWorldController;
import com.director.timeline.playback.weather.TimelineWeatherController;
import com.director.ui.commands.impl.PlaybackCommandsImpl;
import com.director.ui.timeline.playback.PlaybackOrchestrator;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Phase 2.7.1 regression suites (B through H) exercising production
 * {@link PlaybackOrchestrator}, {@link PlaybackCommandsImpl}, {@link TimelineSeasonController},
 * {@link TimelineWeatherController}, and {@link TimelinePlaybackSampler}.
 */
class Phase271TimelineCoreCorrectnessTest {

    private TimelineModel previousTimelineModel;
    private TimelineModel model;
    private TimelineTrack seasonTrack;
    private TimelineTrack weatherTrack;
    private PlaybackOrchestrator orchestrator;
    private PlaybackCommandsImpl commands;

    @BeforeAll
    static void initServices() {
        DirectorServices.initialize();
    }

    @BeforeEach
    void setUp() {
        var timelineService = DirectorServices.get().containerTimeline();
        previousTimelineModel = timelineService.getTimelineModel();

        model = new TimelineModel(new TimelineViewportState(), false);
        model.setSuppressPersistenceWrites(true);
        model.setDuration(10f);

        seasonTrack = new TimelineTrack("Season", TrackType.SEASON);
        SeasonKeyframe spring = new SeasonKeyframe("spring", 0f);
        spring.setSnowAmount(0f);
        SeasonKeyframe winter = new SeasonKeyframe("winter", 10f);
        winter.setSnowAmount(1f);
        seasonTrack.addAutomationKeyframe(spring);
        seasonTrack.addAutomationKeyframe(winter);
        model.addTrack(seasonTrack);

        weatherTrack = new TimelineTrack("Weather", TrackType.WEATHER);
        WeatherKeyframe clear = new WeatherKeyframe("clear", 0f, WeatherKeyframe.WeatherType.CLEAR, TimelineInterpolation.LINEAR);
        clear.setRainStrength(0f);
        clear.setThunderStrength(0f);
        WeatherKeyframe storm = new WeatherKeyframe("storm", 10f, WeatherKeyframe.WeatherType.STORM, TimelineInterpolation.LINEAR);
        storm.setRainStrength(1f);
        storm.setThunderStrength(1f);
        weatherTrack.addAutomationKeyframe(clear);
        weatherTrack.addAutomationKeyframe(storm);
        model.addTrack(weatherTrack);

        timelineService.setTimelineModel(model);

        var season = TimelineSeasonController.getInstance();
        season.init(model);
        season.setActiveSeasonTrack(seasonTrack);
        season.setEnabled(true);

        var weather = TimelineWeatherController.getInstance();
        weather.bindActiveTrack(weatherTrack);
        weather.setEnabled(true);

        orchestrator = PlaybackOrchestrator.get();
        orchestrator.bindModel(null);
        orchestrator.bindModel(model);
        commands = new PlaybackCommandsImpl(model);
    }

    @AfterEach
    void tearDown() {
        PlaybackSubsystemTrace.end();
        model.setPlaying(false);
        orchestrator.bindModel(null);
        DirectorServices.get().containerTimeline().setTimelineModel(previousTimelineModel);
        TimelineCameraController.getInstance().init(null);
        TimelineWeatherController.getInstance().clear();
        TimelineWorldController.getInstance().init(null);
        TimelineSeasonController.getInstance().init(null);
        CameraRuntime.getInstance().reset();
    }

    /** Group B: Stop / GoToStart / GoToEnd synchronize Season and Weather to authoritative playhead. */
    @Test
    void groupB_stopGoToStartGoToEndSynchronizeEnvironment() {
        // Play forward to t=10s (winter + storm)
        commands.seek(9.9f);
        commands.play();
        orchestrator.tick(0.1f);
        assertEquals(10f, model.getCurrentTime(), 1e-4f);
        assertEquals(1f, TimelineSeasonController.getInstance().getCurrentSample().snowAmount, 1e-3f);
        assertEquals(1f, TimelineWeatherController.getInstance().getCurrentSample().rainIntensity, 1e-3f);

        // Stop -> playhead returns to 0s; next preview tick must sync Season & Weather back to 0s
        commands.stop();
        assertEquals(0f, model.getCurrentTime(), 1e-4f);
        orchestrator.tick(0f);
        assertEquals(0f, TimelineSeasonController.getInstance().getCurrentSample().snowAmount, 1e-3f);
        assertEquals(0f, TimelineWeatherController.getInstance().getCurrentSample().rainIntensity, 1e-3f);
        assertEquals(0f, TimelineWeatherController.getInstance().getSampledTime(), 1e-4f);

        // GoToEnd -> t=10s
        commands.goToEnd();
        orchestrator.tick(0f);
        assertEquals(1f, TimelineSeasonController.getInstance().getCurrentSample().snowAmount, 1e-3f);
        assertEquals(1f, TimelineWeatherController.getInstance().getCurrentSample().rainIntensity, 1e-3f);
        assertEquals(10f, TimelineWeatherController.getInstance().getSampledTime(), 1e-4f);

        // GoToStart -> t=0s
        commands.goToStart();
        orchestrator.tick(0f);
        assertEquals(0f, TimelineSeasonController.getInstance().getCurrentSample().snowAmount, 1e-3f);
        assertEquals(0f, TimelineWeatherController.getInstance().getCurrentSample().rainIntensity, 1e-3f);
        assertEquals(0f, TimelineWeatherController.getInstance().getSampledTime(), 1e-4f);
    }

    /** Group C: Continuous play, direct seek, reverse jump, and export produce identical logical environment state. */
    @Test
    void groupC_forwardPlayDirectSeekReverseJumpAndExportMatchAtTargetTime() {
        // 1. Continuous forward play from 0s to 5.0s in 50 x 0.1s steps
        model.setCurrentTime(0f);
        model.setPlaying(true);
        for (int i = 0; i < 50; i++) {
            orchestrator.tick(0.1f);
        }
        model.setPlaying(false);
        assertEquals(5.0f, model.getCurrentTime(), 1e-3f);
        float playSnow = TimelineSeasonController.getInstance().getCurrentSample().snowAmount;
        float playRain = TimelineWeatherController.getInstance().getCurrentSample().rainIntensity;

        // 2. Direct seek from 0s -> 5.0s
        commands.goToStart();
        orchestrator.tick(0f);
        commands.seek(5.0f);
        orchestrator.tick(0f);
        assertEquals(playSnow, TimelineSeasonController.getInstance().getCurrentSample().snowAmount, 1e-3f);
        assertEquals(playRain, TimelineWeatherController.getInstance().getCurrentSample().rainIntensity, 1e-3f);

        // 3. Reverse jump from 10.0s -> 5.0s
        commands.goToEnd();
        orchestrator.tick(0f);
        commands.seek(5.0f);
        orchestrator.tick(0f);
        assertEquals(playSnow, TimelineSeasonController.getInstance().getCurrentSample().snowAmount, 1e-3f);
        assertEquals(playRain, TimelineWeatherController.getInstance().getCurrentSample().rainIntensity, 1e-3f);

        // 4. Export sampling at 5.0s
        TimelinePlaybackSampler.sampleWorldForExport(5.0f);
        assertEquals(playSnow, TimelineSeasonController.getInstance().getCurrentSample().snowAmount, 1e-3f);
        assertEquals(playRain, TimelineWeatherController.getInstance().getCurrentSample().rainIntensity, 1e-3f);
    }

    /** Group D: Non-finite seek inputs are rejected without mutating playhead or subsystems; finite inputs clamp cleanly. */
    @Test
    void groupD_nonFiniteSeekRejectedAndFiniteSeekClampsCleanly() {
        commands.seek(5.0f);
        orchestrator.tick(0f);
        float expectedSnow = TimelineSeasonController.getInstance().getCurrentSample().snowAmount;
        float expectedRain = TimelineWeatherController.getInstance().getCurrentSample().rainIntensity;

        // NaN / +Inf / -Inf must be complete no-ops
        commands.seek(Float.NaN);
        commands.seek(Float.POSITIVE_INFINITY);
        commands.seek(Float.NEGATIVE_INFINITY);

        assertEquals(5.0f, model.getCurrentTime(), 1e-4f);
        assertEquals(expectedSnow, TimelineSeasonController.getInstance().getCurrentSample().snowAmount, 1e-4f);
        assertEquals(expectedRain, TimelineWeatherController.getInstance().getCurrentSample().rainIntensity, 1e-4f);
        assertEquals(5.0f, TimelineWeatherController.getInstance().getSampledTime(), 1e-4f);

        // Negative clamps to 0
        commands.seek(-5.0f);
        assertEquals(0f, model.getCurrentTime(), 1e-4f);
        assertEquals(0f, TimelineWeatherController.getInstance().getSampledTime(), 1e-4f);

        // Above duration clamps to duration (10s)
        commands.seek(25.0f);
        assertEquals(10f, model.getCurrentTime(), 1e-4f);
        assertEquals(10f, TimelineWeatherController.getInstance().getSampledTime(), 1e-4f);

        // Exact boundaries 0, duration, and midpoint
        commands.seek(0f);
        assertEquals(0f, model.getCurrentTime(), 1e-4f);
        commands.seek(10f);
        assertEquals(10f, model.getCurrentTime(), 1e-4f);
        commands.seek(3.5f);
        assertEquals(3.5f, model.getCurrentTime(), 1e-4f);
        assertEquals(3.5f, TimelineWeatherController.getInstance().getSampledTime(), 1e-4f);
    }

    /** Group E: Weather auto-activation and tickEvents keep sample, sampledTime, and render snapshot aligned. */
    @Test
    void groupE_weatherAutoActivationAndTickEventsMaintainTimeConsistency() {
        var weather = TimelineWeatherController.getInstance();
        weather.clear();
        model.setCurrentTime(7.5f);

        // Auto-activation must route through sampleAt() so sampledTime == 7.5f (not 0f)
        weather.checkAndAutoActivate();
        assertEquals(7.5f, weather.getSampledTime(), 1e-4f);
        assertEquals(0.75f, weather.getCurrentSample().rainIntensity, 1e-3f);

        // Calling tickEvents(2.5f) directly when sampledTime is 7.5f must resync sample + sampledTime + snapshot
        weather.tickEvents(2.5f);
        assertEquals(2.5f, weather.getSampledTime(), 1e-4f);
        assertEquals(0.25f, weather.getCurrentSample().rainIntensity, 1e-3f);
        assertNotNull(WorldRenderOverride.get().weatherSample());
        assertEquals(0.25f, WorldRenderOverride.get().weatherSample().rainIntensity, 1e-3f);
    }

    /** Group F: Modifying Season or Weather keyframes while paused updates preview on next tick. */
    @Test
    void groupF_pausedKeyframeEditRefreshesEnvironment() {
        commands.seek(5.0f);
        orchestrator.tick(0f);
        assertEquals(0.5f, TimelineSeasonController.getInstance().getCurrentSample().snowAmount, 1e-3f);
        assertEquals(0.5f, TimelineWeatherController.getInstance().getCurrentSample().rainIntensity, 1e-3f);

        // Edit keyframes while paused at t=5.0s
        SeasonKeyframe winter = (SeasonKeyframe) seasonTrack.getAutomationKeyframes().get(1);
        winter.setSnowAmount(0.2f);
        WeatherKeyframe storm = (WeatherKeyframe) weatherTrack.getAutomationKeyframes().get(1);
        storm.setRainStrength(0.4f);

        model.notifyModelChanged("keyframe_modified");
        TimelineSeasonController.getInstance().rebuildFromActiveTrack();
        TimelineWeatherController.getInstance().rebuildFromActiveTrack();
        orchestrator.tick(0f);

        assertEquals(0.1f, TimelineSeasonController.getInstance().getCurrentSample().snowAmount, 1e-3f);
        assertEquals(0.2f, TimelineWeatherController.getInstance().getCurrentSample().rainIntensity, 1e-3f);
    }

    /** Group G: Project switch, world session bump, and export finish invalidate and re-sync environment. */
    @Test
    void groupG_projectSwitchWorldBumpAndExportRestoreResyncEnvironment() {
        commands.seek(10f);
        orchestrator.tick(0f);
        assertEquals(1f, TimelineSeasonController.getInstance().getCurrentSample().snowAmount, 1e-3f);

        // Simulate export modifying environment to t=2s, then finishing and restoring model at t=10s
        orchestrator.onExportStarted();
        TimelineSeasonController.getInstance().onTimelineTick(2f);
        TimelineWeatherController.getInstance().updateForPlayback(2f);
        assertTrue(TimelineSeasonController.getInstance().getCurrentSample().snowAmount < 0.5f,
                "Expected mid-export sample at t=2s to differ from t=10s winter");

        orchestrator.onExportFinished();
        orchestrator.tick(0f);
        assertEquals(1f, TimelineSeasonController.getInstance().getCurrentSample().snowAmount, 1e-3f);
        assertEquals(1f, TimelineWeatherController.getInstance().getCurrentSample().rainIntensity, 1e-3f);

        // WorldPlaySession bump must trigger re-sync on next preview tick
        TimelineSeasonController.getInstance().onTimelineTick(0f);
        WorldPlaySession.bump();
        orchestrator.tick(0f);
        assertEquals(1f, TimelineSeasonController.getInstance().getCurrentSample().snowAmount, 1e-3f);
    }

    /** Group H: Consecutive stationary paused frames do not trigger redundant environment sampling. */
    @Test
    void groupH_stationaryPausedFramesSkipRedundantEnvironmentSampling() {
        commands.seek(4.0f);
        // First tick syncs environment once
        orchestrator.tick(0f);

        PlaybackSubsystemTrace.begin();
        try {
            for (int i = 0; i < 50; i++) {
                orchestrator.tick(0f);
            }
            var trace = PlaybackSubsystemTrace.snapshot();
            assertFalse(trace.contains("季节采样"), "Stationary paused frames must not re-run 季节采样: " + trace);
            assertFalse(trace.contains("天气采样"), "Stationary paused frames must not re-run 天气采样: " + trace);
        } finally {
            PlaybackSubsystemTrace.end();
        }
    }
}
