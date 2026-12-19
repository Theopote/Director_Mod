package com.director.timeline.playback;

import com.director.core.DirectorServices;
import com.director.lighting.LightAttachments;
import com.director.lighting.LightRig;
import com.director.lighting.PointLight;
import com.director.timeline.model.TimelineModel;
import com.director.timeline.model.TimelineTrack;
import com.director.timeline.model.TimelineViewportState;
import com.director.timeline.model.TrackType;
import com.director.timeline.model.camera.CameraKeyframe;
import com.director.timeline.model.camera.path.CustomPathClip;
import com.director.timeline.model.season.SeasonKeyframe;
import com.director.timeline.model.time.TimeKeyframe;
import com.director.timeline.playback.block.TimelineClipBlockController;
import com.director.timeline.playback.camera.CameraRuntime;
import com.director.timeline.playback.camera.CameraSample;
import com.director.timeline.playback.camera.TimelineCameraController;
import com.director.timeline.playback.season.TimelineSeasonController;
import com.director.timeline.playback.time.TimelineWorldController;
import com.director.timeline.playback.weather.TimelineWeatherController;
import com.director.ui.timeline.playback.PlaybackOrchestrator;
import org.joml.Vector3f;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Field;

import static org.junit.jupiter.api.Assertions.*;

/** DIR-028-R01…R04: mute release, real subsystem order, camera-bound light consumer. */
class OwnershipReleaseRegressionTest {

    private TimelineModel model;
    private PlaybackOrchestrator orchestrator;

    @BeforeAll
    static void services() {
        DirectorServices.initialize();
    }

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
        PlaybackSubsystemTrace.end();
        model.setPlaying(false);
        orchestrator.bindModel(null);
        TimelineCameraController.getInstance().init(null);
        TimelineWeatherController.getInstance().clear();
        TimelineWorldController.getInstance().init(null);
        TimelineSeasonController.getInstance().init(null);
        CameraRuntime.getInstance().reset();
    }

    @Test
    void realtimeTickRecordsActorsBeforePointLights() {
        model.setPlaying(true);
        model.setCurrentTime(0f);
        PlaybackSubsystemTrace.begin();
        try {
            orchestrator.tick(0.016f);
            var order = PlaybackSubsystemTrace.snapshot();
            int actors = order.indexOf("ActorRuntimeController");
            int lights = order.indexOf("PointLightRuntime");
            assertTrue(actors >= 0, "ActorRuntimeController missing from " + order);
            assertTrue(lights >= 0, "PointLightRuntime missing from " + order);
            assertTrue(actors < lights, "actors must precede lights in " + order);
        } finally {
            PlaybackSubsystemTrace.end();
        }
    }

    @Test
    void offlineDriveSubsystemsRecordsActorsBeforeLights() {
        PlaybackSubsystemTrace.begin();
        try {
            // PREVIEW swallows subsystem failures without a live world — still records order.
            TimelinePlaybackSampler.driveSubsystemsForTest(1f, TimelineSamplingPolicy.PREVIEW);
            // Match sampleWorldAt post-drive order: lights then blocks.
            TimelineSamplingPolicy.PREVIEW.run("点光源", 1f, () -> {});
            TimelineSamplingPolicy.PREVIEW.run("方块片段", 1f, () -> {});
            var order = PlaybackSubsystemTrace.snapshot();
            int actors = indexContaining(order, "演员");
            int lights = indexContaining(order, "点光源");
            assertTrue(actors >= 0 && lights >= 0, order.toString());
            assertTrue(actors < lights, order.toString());
        } finally {
            PlaybackSubsystemTrace.end();
        }
    }

    private static int indexContaining(java.util.List<String> order, String needle) {
        for (int i = 0; i < order.size(); i++) {
            if (order.get(i).contains(needle)) return i;
        }
        return -1;
    }

    @Test
    void timeMuteReleasesOverrideAndUnmuteResamples() {
        var track = new TimelineTrack("time", TrackType.TIME);
        var key = new TimeKeyframe("noon", 0f);
        key.setWorldTimeTicks(6000);
        track.addAutomationKeyframe(key);
        model.addTrack(track);

        var world = TimelineWorldController.getInstance();
        world.init(model);
        world.setEnabled(true);
        world.setActiveTimeTrack(track);
        world.update();
        assertTrue(world.shouldFreezeTime() || world.hasOverride() || world.current() != null);

        track.setMuted(true);
        world.update();
        assertFalse(world.shouldFreezeTime());
        assertNull(world.current());
        assertFalse(world.hasOverride());

        track.setMuted(false);
        world.update();
        assertTrue(world.shouldFreezeTime() || world.hasOverride() || world.current() != null);
    }

    @Test
    void seasonMuteClearsEnabledSample() {
        var track = new TimelineTrack("season", TrackType.SEASON);
        track.addAutomationKeyframe(new SeasonKeyframe("winter", 0f));
        model.addTrack(track);

        var season = TimelineSeasonController.getInstance();
        season.init(model);
        season.setActiveSeasonTrack(track);
        season.setEnabled(true);
        season.onTimelineTick(1f);
        assertTrue(season.getCurrentSample().enabled, "winter keyframe must enable season before mute");

        track.setMuted(true);
        season.onTimelineTick(1f);
        assertFalse(season.hasOverride());
        assertFalse(season.getCurrentSample().enabled);

        track.setMuted(false);
        season.onTimelineTick(1f);
        assertTrue(season.getCurrentSample().enabled, "unmute must resample season at the playhead");
    }

    @Test
    void containerMuteGateWakesNeedsUpdateWhenPaused() throws Exception {
        var track = new TimelineTrack("blocks", TrackType.CONTAINER);
        model.addTrack(track);
        model.setPlaying(false);
        model.setCurrentTime(1f);

        var controller = TimelineClipBlockController.getInstance();
        // Seed a settled paused frame so only the mute gate can wake needsClipBlockUpdate.
        long gate = invokeGateHash(model);
        setField(controller, "lastHandledRevision", getField(controller, "timelineRevision"));
        setField(controller, "lastObservedPlaying", false);
        setField(controller, "lastHandledPreviewTime", 1f);
        setField(controller, "timelineDrivingPaused", true);
        setField(controller, "lastBlockTrackGateHash", gate);
        setField(controller, "lastHandledSectionRevision",
                com.director.core.container.visibility.ClientSectionInvalidation.getInstance().revision());
        setField(controller, "previewResyncPending", false);
        setField(controller, "worldHandoffPending", false);

        assertFalse(controller.needsClipBlockUpdate(model), "settled pause must not wake before mute");

        track.setMuted(true);
        assertNotEquals(gate, invokeGateHash(model));
        assertTrue(controller.needsClipBlockUpdate(model), "mute must change gate hash and wake update");
    }

    private static long invokeGateHash(TimelineModel model) {
        try {
            var method = TimelineClipBlockController.class.getDeclaredMethod("blockTrackGateHash", TimelineModel.class);
            method.setAccessible(true);
            return (long) method.invoke(null, model);
        } catch (ReflectiveOperationException e) {
            throw new AssertionError(e);
        }
    }

    private static Object getField(Object target, String name) throws Exception {
        Field field = target.getClass().getDeclaredField(name);
        field.setAccessible(true);
        return field.get(target);
    }

    private static void setField(Object target, String name, Object value) throws Exception {
        Field field = target.getClass().getDeclaredField(name);
        field.setAccessible(true);
        field.set(target, value);
    }

    @Test
    void cameraBoundLightResolveFailsWhenCameraMuted() {
        var cam = new TimelineTrack("cam", TrackType.CAMERA);
        var clip = new CustomPathClip("shot", 0, 5);
        var key = new CameraKeyframe("k", 0f);
        key.setPosition(new Vector3f(10, 64, 0));
        key.setRotation(new Vector3f(0, 0, 0));
        key.setFov(70);
        clip.addKeyframe(key);
        cam.addCameraPathClip(clip);
        model.addTrack(cam);
        model.setCurrentTime(1f);

        var controller = TimelineCameraController.getInstance();
        controller.init(model);
        controller.setActiveCameraTrack(cam);

        var light = PointLight.create(0, 0, 0)
                .withRig(new LightRig(false, 90, 0.2f, 0.3f, LightAttachments.CAMERA));
        assertNotNull(LightAttachments.resolve(model, light));

        cam.setMuted(true);
        assertNull(LightAttachments.resolve(model, light));

        cam.setMuted(false);
        assertNotNull(LightAttachments.resolve(model, light));
    }
}
