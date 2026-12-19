package com.director.export.video;

import com.director.actor.Actor;
import com.director.actor.ActorRef;
import com.director.actor.ActorRegistry;
import com.director.actor.ActorType;
import com.director.actor.runtime.ActorRuntimeController;
import com.director.core.DirectorServices;
import com.director.timeline.actor.ActorTimelineSource;
import com.director.timeline.model.TimelineModel;
import com.director.timeline.model.TimelineTrack;
import com.director.timeline.model.TimelineViewportState;
import com.director.timeline.model.TrackType;
import com.director.timeline.model.camera.CameraKeyframe;
import com.director.timeline.model.camera.path.CranePathClip;
import com.director.timeline.model.camera.path.CustomPathClip;
import com.director.timeline.model.camera.path.DollyPathClip;
import com.director.timeline.model.camera.path.FollowPathClip;
import com.director.timeline.model.entity.ActorRouteClip;
import com.director.timeline.model.entity.EntitySpawnClip;
import com.director.timeline.playback.TimelinePlaybackSampler;
import com.director.timeline.playback.camera.CameraRuntime;
import com.director.timeline.playback.camera.CameraSample;
import com.director.timeline.playback.camera.TimelineCameraController;
import net.minecraft.util.math.Vec3d;
import org.joml.Vector3f;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

/**
 * DIR-032-03/04 + DIR-033: prepareExportFrame production entry consistency for relative
 * cameras and real ActorRuntimeController historical eyes.
 */
class ExportCameraSamplingConsistencyTest {

    private TimelineModel model;
    private TimelineModel previous;
    private TimelineTrack cameraTrack;

    private final ActorRuntimeController actorController = ActorRuntimeController.getInstance();
    private final ActorRegistry registry = new ActorRegistry();
    private final List<TimelineTrack> actorTracks = new ArrayList<>();
    private final Map<String, Object> actorOriginal = new HashMap<>();

    @BeforeAll
    static void services() {
        DirectorServices.initialize();
    }

    @BeforeEach
    void setUp() throws Exception {
        ExportCameraEntryPreflight.resetInvocationCount();
        model = new TimelineModel(new TimelineViewportState(), false);
        model.setSuppressPersistenceWrites(true);
        model.setDuration(20f);
        previous = DirectorServices.get().containerTimeline().getTimelineModel();
        DirectorServices.get().containerTimeline().setTimelineModel(model);

        cameraTrack = new TimelineTrack("cam", TrackType.CAMERA);
        model.addTrack(cameraTrack);

        CameraRuntime.getInstance().reset();
        CameraRuntime.getInstance().updateCurrentSample(CameraSample.EMPTY);
        TimelineCameraController.getInstance().init(model);
        TimelineCameraController.getInstance().setActiveCameraTrack(cameraTrack);
        TimelinePlaybackSampler.setBoundPlayheadDriveObserver(null);

        ActorTimelineSource source = new ActorTimelineSource() {
            @Override public float getCurrentTime() { return 99f; }
            @Override public List<TimelineTrack> getTracks() { return actorTracks; }
            @Override public void addTrackStructureListener(ActorTimelineSource.TrackStructureListener l) {}
            @Override public void removeTrackStructureListener(ActorTimelineSource.TrackStructureListener l) {}
        };
        for (var entry : Map.of("timelineSource", (Object) source, "actorRegistry", registry).entrySet()) {
            var field = ActorRuntimeController.class.getDeclaredField(entry.getKey());
            field.setAccessible(true);
            actorOriginal.put(entry.getKey(), field.get(actorController));
            field.set(actorController, entry.getValue());
        }
    }

    @AfterEach
    void tearDown() throws Exception {
        TimelinePlaybackSampler.setBoundPlayheadDriveObserver(null);
        DirectorServices.get().containerTimeline().setTimelineModel(previous);
        TimelineCameraController.getInstance().init(null);
        CameraRuntime.getInstance().reset();
        for (var entry : actorOriginal.entrySet()) {
            var field = ActorRuntimeController.class.getDeclaredField(entry.getKey());
            field.setAccessible(true);
            field.set(actorController, entry.getValue());
        }
        actorTracks.clear();
        registry.clear();
    }

    private static CameraKeyframe key(float time, float x, float yaw, float pitch) {
        var k = new CameraKeyframe("k@" + time, time);
        k.setPosition(new Vector3f(x, 64, 0));
        k.setRotation(new Vector3f(pitch, yaw, 0f));
        k.setFov(70);
        return k;
    }

    private VideoExportSettings trackSettings() {
        var settings = new VideoExportSettings();
        settings.cameraMode = VideoExportSettings.CAMERA_TRACK;
        settings.cameraTrackIndex = 0;
        settings.cameraTrackName = "cam";
        return settings;
    }

    private static float angularDelta(float a, float b) {
        float d = (a - b) % 360f;
        if (d > 180f) d -= 360f;
        if (d < -180f) d += 360f;
        return Math.abs(d);
    }

    private static void assertPoseClose(CameraSample a, CameraSample b, String label) {
        assertEquals(a.position().x, b.position().x, 1e-4, label + " x");
        assertEquals(a.position().y, b.position().y, 1e-4, label + " y");
        assertEquals(a.position().z, b.position().z, 1e-4, label + " z");
        assertEquals(0f, angularDelta(a.yaw(), b.yaw()), 1e-2f, label + " yaw");
        assertEquals(a.pitch(), b.pitch(), 1e-2f, label + " pitch");
        assertEquals(a.roll(), b.roll(), 1e-2f, label + " roll");
        assertEquals(a.fov(), b.fov(), 1e-3f, label + " fov");
    }

    private CameraSample exportAt(float time) {
        VideoRenderPipeline.getInstance().prepareExportFrame(time, trackSettings());
        return TimelineCameraController.getInstance().getCurrentSample();
    }

    private UUID registerRoutedActor() {
        var actor = new Actor("Actor", ActorType.PLAYER);
        registry.registerActor(actor);
        var track = new TimelineTrack("Actor", TrackType.ACTOR);
        var payload = track.getOrCreateActorTrackPayload();
        payload.setActorRef(new ActorRef(actor.getActorId()));
        payload.addClip(new EntitySpawnClip("Spawn", 0, 20));
        var route = new ActorRouteClip("Route", 0, 20);
        route.setWaypoints(List.of(new Vector3f(0, 0, 0), new Vector3f(20, 0, 0)));
        payload.addClip(route);
        actorTracks.add(track);
        model.addTrack(track);
        return actor.getActorId();
    }

    @Test
    void prepareExportFrameRelativeDollyMatchesAcrossAccessOrders() {
        var custom = new CustomPathClip("A", 0, 5);
        custom.addKeyframe(key(0, 0, 25f, -5f));
        custom.addKeyframe(key(5, 5, 25f, -5f));
        cameraTrack.addCameraPathClip(custom);
        var dolly = new DollyPathClip("Relative", 5, 10);
        dolly.setDistance(8);
        cameraTrack.addCameraPathClip(dolly);
        TimelineCameraController.getInstance().setActiveCameraTrack(cameraTrack);

        assertTrue(ExportCameraEntryPreflight.blockingIssue(cameraTrack, 0f, 10f).isEmpty());

        CameraSample sequential = null;
        for (float t = 0f; t <= 7f; t += 0.5f) {
            sequential = exportAt(t);
        }
        assertNotNull(sequential);

        exportAt(9.5f);
        exportAt(8.5f);
        var reverse = exportAt(7f);

        var cold = exportAt(7f);
        for (int i = 0; i < 5; i++) {
            assertPoseClose(cold, exportAt(7f), "repeat");
        }

        assertPoseClose(sequential, reverse, "seq vs reverse");
        assertPoseClose(sequential, cold, "seq vs cold");
        assertEquals(0, ExportCameraEntryPreflight.invocationCount(),
                "prepareExportFrame must not run full content preflight");
    }

    @Test
    void prepareExportFrameRelativeCraneMatchesAcrossAccessOrders() {
        var custom = new CustomPathClip("A", 0, 4);
        custom.addKeyframe(key(0, 0, -15f, 8f));
        custom.addKeyframe(key(4, 4, -15f, 8f));
        cameraTrack.addCameraPathClip(custom);
        var crane = new CranePathClip("Relative", 4, 8);
        crane.setHeightDelta(6);
        cameraTrack.addCameraPathClip(crane);
        TimelineCameraController.getInstance().setActiveCameraTrack(cameraTrack);

        CameraSample played = null;
        for (float t = 0f; t <= 6f; t += 0.5f) {
            played = exportAt(t);
        }
        exportAt(7.5f);
        var jumped = exportAt(6f);
        assertPoseClose(played, jumped, "crane");
        assertEquals(-15f, jumped.yaw(), 1e-2f);
    }

    @Test
    void prepareExportFrameLookAtUsesRealHistoricalActorEye() {
        UUID actorId = registerRoutedActor();
        var eyeAt2 = actorController.sampleHistoricalActorEye(actorId, 2f);
        var eyeAt8 = actorController.sampleHistoricalActorEye(actorId, 8f);
        assertNotNull(eyeAt2);
        assertNotNull(eyeAt8);
        assertTrue(eyeAt8.x - eyeAt2.x > 4, "route must move the historical eye");

        var clip = new CustomPathClip("Look", 0, 12);
        var k0 = key(0, 0, 0, 0);
        k0.setPosition(new Vector3f(0, 2, -8));
        var k1 = key(12, 0, 0, 0);
        k1.setPosition(new Vector3f(0, 2, -8));
        clip.addKeyframe(k0);
        clip.addKeyframe(k1);
        clip.setLookAtActorId(actorId);
        cameraTrack.addCameraPathClip(clip);
        TimelineCameraController.getInstance().setActiveCameraTrack(cameraTrack);

        var at2 = exportAt(2f);
        var at8 = exportAt(8f);
        var at2Again = exportAt(2f);
        assertNotEquals(at2.yaw(), at8.yaw(), 1e-2f);
        assertPoseClose(at2, at2Again, "lookat seek restore");

        // Mute actor track → historical eye missing → framing falls back (not crash).
        actorTracks.getFirst().setMuted(true);
        assertNull(actorController.sampleHistoricalActorEye(actorId, 2f));
        assertDoesNotThrow(() -> exportAt(2f));
        actorTracks.getFirst().setMuted(false);
        assertPoseClose(at2, exportAt(2f), "unmute restores lookat");
    }

    @Test
    void prepareExportFrameFollowRecordedMotionIsOrderIndependent() {
        var follow = new FollowPathClip("F", 0, 8);
        follow.bindEntity(UUID.randomUUID());
        follow.anchor = FollowPathClip.Anchor.EYES;
        follow.offset = new Vec3d(0, 0, -4);
        follow.setSmoothing(0);
        follow.record(0, new FollowPathClip.Target(new Vec3d(0, 0, 0), new Vec3d(0, 1.6, 0), 0));
        follow.record(1, new FollowPathClip.Target(new Vec3d(12, 0, 0), new Vec3d(12, 1.6, 0), 45));
        cameraTrack.addCameraPathClip(follow);
        TimelineCameraController.getInstance().setActiveCameraTrack(cameraTrack);

        CameraSample sequential = null;
        for (float t = 0f; t <= 4f; t += 0.5f) {
            sequential = exportAt(t);
        }
        exportAt(7f);
        exportAt(1f);
        var scrambled = exportAt(4f);
        assertPoseClose(sequential, scrambled, "follow");
        for (int i = 0; i < 8; i++) {
            assertPoseClose(scrambled, exportAt(4f), "follow repeat");
        }
    }
}
