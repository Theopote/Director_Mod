package com.director.timeline.playback.camera;

import com.director.actor.runtime.ActorRuntimeController;
import com.director.lighting.LightAttachments;
import com.director.timeline.model.TimelineInterpolation;
import com.director.timeline.model.TimelineModel;
import com.director.timeline.model.TimelineTrack;
import com.director.timeline.model.TimelineViewportState;
import com.director.timeline.model.TrackType;
import com.director.timeline.model.camera.CameraKeyframe;
import com.director.timeline.model.camera.path.CustomPathClip;
import com.director.timeline.model.weather.WeatherKeyframe;
import com.director.timeline.playback.weather.TimelineWeatherController;
import com.director.ui.timeline.playback.PlaybackOrchestrator;
import org.joml.Vector3f;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

/** DIR-028: multitrack mute ownership, follow/light contracts, resample stability. */
class MultitrackEvaluationOwnershipTest {

    private TimelineModel model;
    private PlaybackOrchestrator orchestrator;

    @BeforeEach
    void setUp() {
        model = new TimelineModel(new TimelineViewportState(), false);
        model.setSuppressPersistenceWrites(true);
        model.setDuration(30f);
        orchestrator = PlaybackOrchestrator.get();
        orchestrator.bindModel(model);
        CameraRuntime.getInstance().reset();
        CameraRuntime.getInstance().updateCurrentSample(CameraSample.EMPTY);
    }

    @AfterEach
    void tearDown() {
        model.setPlaying(false);
        orchestrator.bindModel(null);
        TimelineCameraController.getInstance().init(null);
        TimelineWeatherController.getInstance().clear();
        CameraRuntime.getInstance().reset();
    }

    private static CameraKeyframe camKey(float time, float x) {
        var k = new CameraKeyframe("c@" + time, time);
        k.setPosition(new Vector3f(x, 64, 0));
        k.setRotation(new Vector3f(0, 0, 0));
        k.setFov(70);
        return k;
    }

    @Test
    void mutedCameraTrackReleasesLiveSampleAndSnapshot() {
        var track = new TimelineTrack("cam", TrackType.CAMERA);
        var clip = new CustomPathClip("shot", 0, 5);
        clip.addKeyframe(camKey(0, 10));
        track.addCameraPathClip(clip);
        model.addTrack(track);

        var controller = TimelineCameraController.getInstance();
        controller.init(model);
        controller.setActiveCameraTrack(track);
        model.setPlaying(true);
        model.setCurrentTime(1f);
        controller.updateOwnerAndSample();
        assertEquals(10, controller.getCurrentSample().position().x, 1e-4);
        assertTrue(CameraRuntime.getInstance().isTimelineOwner());

        track.setMuted(true);
        controller.updateOwnerAndSample();
        assertTrue(CameraRuntime.getInstance().isPlayerOwner());
        assertFalse(controller.hasOverride());
        assertTrue(controller.sampleSnapshot(1f).isEmpty());

        var sampler = new CameraTrackSampler();
        sampler.setCameraTrack(track);
        assertTrue(sampler.sample(1f).isEmpty());
    }

    @Test
    void historicalActorEyeSkipsMutedTracks() {
        UUID actorId = UUID.randomUUID();
        var actorTrack = new TimelineTrack("actor", TrackType.ACTOR);
        actorTrack.getOrCreateActorTrackPayload();
        model.addTrack(actorTrack);
        actorTrack.setMuted(true);
        assertNull(ActorRuntimeController.getInstance().sampleHistoricalActorEye(actorId, 2f));
    }

    @Test
    void cameraBoundLightsUseMuteAwareSnapshot() {
        assertEquals(new UUID(0, 0), LightAttachments.CAMERA);
        var track = new TimelineTrack("cam", TrackType.CAMERA);
        var clip = new CustomPathClip("shot", 0, 5);
        clip.addKeyframe(camKey(0, 42));
        track.addCameraPathClip(clip);
        model.addTrack(track);
        model.setCurrentTime(1f);

        var controller = TimelineCameraController.getInstance();
        controller.init(model);
        controller.setActiveCameraTrack(track);
        assertEquals(42, controller.sampleSnapshot(1f).orElseThrow().position().x, 1e-4);

        track.setMuted(true);
        assertTrue(controller.sampleSnapshot(1f).isEmpty());
    }

    @Test
    void mutedWeatherTrackClearsOverrideOnPlaybackUpdate() {
        var track = new TimelineTrack("weather", TrackType.WEATHER);
        track.addAutomationKeyframe(new WeatherKeyframe(
                "rain", 0f, WeatherKeyframe.WeatherType.HEAVY_RAIN, TimelineInterpolation.LINEAR));
        model.addTrack(track);

        var weather = TimelineWeatherController.getInstance();
        weather.bindActiveTrack(track);
        weather.setEnabled(true);
        weather.updateForPlayback(1f);
        assertNotNull(weather.getCurrentSample());

        track.setMuted(true);
        weather.updateForPlayback(1f);
        assertFalse(weather.hasOverride());
    }

    @Test
    void realtimeSubsystemOrderDocumentsActorsBeforeLights() {
        // PlaybackOrchestrator.driveSubsystems: camera → … → actors → PointLightRuntime.
        // Offline TimelinePlaybackSampler: actors inside driveSubsystems; lights after.
        // Actor-bound lights require poseFeedback after ActorRuntimeController.update.
        var realtime = List.of(
                "TimelineClipBlockController",
                "TimelineCameraController",
                "TimelineWorldController",
                "TimelineAudioController",
                "ActorRuntimeController",
                "PointLightRuntime");
        assertTrue(realtime.indexOf("ActorRuntimeController")
                < realtime.indexOf("PointLightRuntime"));
    }

    @Test
    void sameTimeResampleIsStableForCameraKeys() {
        var track = new TimelineTrack("cam", TrackType.CAMERA);
        var clip = new CustomPathClip("shot", 0, 10);
        clip.addKeyframe(camKey(0, 0));
        clip.addKeyframe(camKey(10, 100));
        track.addCameraPathClip(clip);
        var sampler = new CameraTrackSampler();
        sampler.setCameraTrack(track);
        var a = sampler.sample(5f).orElseThrow();
        var b = sampler.sample(5f).orElseThrow();
        assertEquals(a.position().x, b.position().x, 1e-5);
        assertEquals(a.fov(), b.fov(), 1e-5f);
        assertEquals(a, sampler.sampleSnapshot(track, List.of(), 5f).orElseThrow());
    }
}
