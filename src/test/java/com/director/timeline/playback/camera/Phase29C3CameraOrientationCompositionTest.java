package com.director.timeline.playback.camera;

import com.director.client.renderer.CameraHudOverlayRenderer;
import com.director.timeline.model.TimelineModel;
import com.director.timeline.model.TimelineTrack;
import com.director.timeline.model.TimelineViewportState;
import com.director.timeline.model.TrackType;
import com.director.timeline.model.camera.CameraKeyframe;
import com.director.timeline.model.camera.CameraViewportProfile;
import com.director.timeline.model.camera.path.CustomPathClip;
import com.director.timeline.persistence.TimelineModelPersistence;
import com.director.ui.camera.path.CameraLookAtTargetPicker;
import com.director.ui.timeline.commands.StateChangeCommand;
import com.director.ui.timeline.commands.TimelineCommandBridge;
import com.director.ui.timeline.commands.TimelineCommandHistory;
import net.minecraft.util.math.Vec3d;
import org.joml.Vector3f;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Random;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Phase 2.9-C.3: Camera Orientation, Look At & Composition Control regression suite.
 */
class Phase29C3CameraOrientationCompositionTest {

    private TimelineCommandHistory history;

    @BeforeEach
    void setUp() {
        history = new TimelineCommandHistory();
        TimelineCommandBridge.bind(history);
        CameraLookAtTargetPicker.getInstance().cancel();
        CameraHudOverlayRenderer.setCompositionGuideMode(CameraHudOverlayRenderer.CompositionGuideMode.OFF);
    }

    @AfterEach
    void tearDown() {
        CameraLookAtTargetPicker.getInstance().cancel();
        CameraHudOverlayRenderer.setCompositionGuideMode(CameraHudOverlayRenderer.CompositionGuideMode.OFF);
        TimelineCommandBridge.bind(null);
        TimelineCameraController.getInstance().init(null);
        CameraRuntime.getInstance().reset();
        CameraRuntime.getInstance().updateCurrentSample(CameraSample.EMPTY);
    }

    private static TimelineModel newModel(float duration) {
        TimelineModel model = new TimelineModel(new TimelineViewportState(), false);
        model.setSuppressPersistenceWrites(true);
        model.setDuration(duration);
        return model;
    }

    private static CameraKeyframe kf(float time, float x, float y, float z,
                                     float pitch, float yaw, float roll, float fov,
                                     CameraKeyframe.SegmentPathType type) {
        CameraKeyframe k = new CameraKeyframe("KF_" + time, time);
        k.setPosition(new Vector3f(x, y, z));
        k.setRotation(new Vector3f(pitch, yaw, roll));
        k.setFov(fov);
        k.setSegmentPathType(type);
        return k;
    }

    // 1. Keyframed mode regression & Yaw crossing ±180°
    @Test
    void t01_keyframedRegressionAndYawBoundaryWrapping() {
        CustomPathClip clip = new CustomPathClip("YawWrap", 0f, 4f);
        assertEquals(CustomPathClip.OrientationMode.KEYFRAMED, clip.getOrientationMode());
        assertEquals(CustomPathClip.HorizonMode.KEYFRAMED_ROLL, clip.getHorizonMode());

        clip.addKeyframe(kf(0f, 0f, 5f, 0f, 0f, 170f, 0f, 70f, CameraKeyframe.SegmentPathType.LINEAR));
        clip.addKeyframe(kf(4f, 10f, 5f, 0f, 0f, -170f, 0f, 70f, CameraKeyframe.SegmentPathType.LINEAR));

        CameraSample mid = clip.sampleCamera(2f, CameraKeyframe.SegmentPathType.LINEAR);
        assertNotNull(mid);
        // Shortest path from +170 to -170 crosses ±180, NOT 0
        assertTrue(Math.abs(Math.abs(mid.yaw()) - 180f) < 1.0f,
                "Midpoint yaw between +170 and -170 should be near ±180°, got " + mid.yaw());
    }

    // 2. Along Path: linear, Bezier + EASE_IN_OUT + UNIFORM_ARC_LENGTH, endpoint tangents, look-ahead, reverse invariant
    @Test
    void t02_alongPathLinearAndBezierWithEndpointTangentsAndLookAhead() {
        // Linear +X path: direction (1, 0, 0) -> atan2(-1, 0) = -90°
        CustomPathClip lin = new CustomPathClip("LinAlong", 0f, 6f);
        lin.setOrientationMode(CustomPathClip.OrientationMode.ALONG_PATH);
        lin.addKeyframe(kf(0f, 0f, 5f, 0f, 15f, 42f, 0f, 70f, CameraKeyframe.SegmentPathType.LINEAR));
        lin.addKeyframe(kf(6f, 30f, 5f, 0f, -10f, 120f, 0f, 70f, CameraKeyframe.SegmentPathType.LINEAR));

        for (float t : new float[]{0f, 1.5f, 3f, 4.5f, 6f}) {
            CameraSample s = lin.sampleCamera(t, CameraKeyframe.SegmentPathType.LINEAR);
            assertNotNull(s);
            assertEquals(-90f, s.yaw(), 0.5f, "Linear +X tangent yaw should be -90° at t=" + t);
            assertEquals(0f, s.pitch(), 0.5f, "Horizontal path pitch should be 0° at t=" + t);
        }

        // Bezier + EASE_IN_OUT + UNIFORM_ARC_LENGTH: endpoints still have valid one-sided tangents
        CustomPathClip bez = new CustomPathClip("BezAlong", 0f, 8f);
        bez.setOrientationMode(CustomPathClip.OrientationMode.ALONG_PATH);
        bez.setSpeedMode(CustomPathClip.SpeedMode.UNIFORM_ARC_LENGTH);
        CameraKeyframe b0 = kf(0f, 0f, 0f, 0f, 0f, 0f, 0f, 70f, CameraKeyframe.SegmentPathType.BEZIER);
        b0.setTimeEasing(CameraKeyframe.TimeEasing.EASE_IN_OUT);
        CameraKeyframe b1 = kf(4f, 0f, 0f, 20f, 0f, 0f, 0f, 70f, CameraKeyframe.SegmentPathType.BEZIER);
        b1.setTimeEasing(CameraKeyframe.TimeEasing.EASE_IN_OUT);
        CameraKeyframe b2 = kf(8f, 20f, 0f, 20f, 0f, 0f, 0f, 70f, CameraKeyframe.SegmentPathType.BEZIER);
        bez.addKeyframe(b0);
        bez.addKeyframe(b1);
        bez.addKeyframe(b2);

        CameraSample startFwd = bez.sampleCamera(0f, CameraKeyframe.SegmentPathType.BEZIER);
        CameraSample endFwd = bez.sampleCamera(8f, CameraKeyframe.SegmentPathType.BEZIER);
        assertTrue(Float.isFinite(startFwd.yaw()) && Float.isFinite(endFwd.yaw()));
        // Reverse sampling at same timestamp must yield identical orientation (never reverses)
        CameraSample startAfterEnd = bez.sampleCamera(0f, CameraKeyframe.SegmentPathType.BEZIER);
        assertEquals(startFwd.yaw(), startAfterEnd.yaw(), 1e-4f);
        assertEquals(startFwd.pitch(), startAfterEnd.pitch(), 1e-4f);

        // Look-ahead on a sharp 90° linear corner (+Z then +X)
        CustomPathClip corner = new CustomPathClip("Corner", 0f, 4f);
        corner.setOrientationMode(CustomPathClip.OrientationMode.ALONG_PATH);
        corner.addKeyframe(kf(0f, 0f, 0f, 0f, 0f, 0f, 0f, 70f, CameraKeyframe.SegmentPathType.LINEAR));
        corner.addKeyframe(kf(2f, 0f, 0f, 10f, 0f, 0f, 0f, 70f, CameraKeyframe.SegmentPathType.LINEAR));
        corner.addKeyframe(kf(4f, 10f, 0f, 10f, 0f, 0f, 0f, 70f, CameraKeyframe.SegmentPathType.LINEAR));

        corner.setPathLookAheadSeconds(0f);
        float yawNoAhead = corner.sampleCamera(1.5f, CameraKeyframe.SegmentPathType.LINEAR).yaw();
        assertEquals(0f, yawNoAhead, 0.5f, "Without look-ahead, before corner looks straight +Z (0°)");

        corner.setPathLookAheadSeconds(1.0f);
        float yawWithAhead = corner.sampleCamera(1.5f, CameraKeyframe.SegmentPathType.LINEAR).yaw();
        assertTrue(yawWithAhead < -10f && yawWithAhead > -85f,
                "With 1s look-ahead approaching +X corner, yaw should turn smoothly toward -90°, got " + yawWithAhead);
    }

    // 3. Zero-length path deterministic fallback
    @Test
    void t03_zeroLengthPathDeterministicFallback() {
        CustomPathClip clip = new CustomPathClip("ZeroAlong", 0f, 5f);
        clip.setOrientationMode(CustomPathClip.OrientationMode.ALONG_PATH);
        clip.addKeyframe(kf(0f, 10f, 20f, 30f, 12f, 34f, 5f, 70f, CameraKeyframe.SegmentPathType.LINEAR));
        clip.addKeyframe(kf(5f, 10f, 20f, 30f, 12f, 34f, 5f, 70f, CameraKeyframe.SegmentPathType.LINEAR));

        CameraSample s = clip.sampleCamera(2.5f, CameraKeyframe.SegmentPathType.LINEAR);
        assertNotNull(s);
        assertEquals(34f, s.yaw(), 1e-3f);
        assertEquals(12f, s.pitch(), 1e-3f);
        assertTrue(Float.isFinite(s.yaw()) && Float.isFinite(s.pitch()) && Float.isFinite(s.roll()));
    }

    // 4. Look At Position: normal aim, coincident fallback, straight up & straight down
    @Test
    void t04_lookAtPositionAndCoincidentFallbackAndVerticalUpDown() {
        CustomPathClip clip = new CustomPathClip("LookPos", 0f, 4f);
        clip.setOrientationMode(CustomPathClip.OrientationMode.LOOK_AT_POSITION);
        clip.addKeyframe(kf(0f, 0f, 10f, 0f, 5f, 45f, 0f, 70f, CameraKeyframe.SegmentPathType.LINEAR));
        clip.addKeyframe(kf(4f, 0f, 10f, 0f, 5f, 45f, 0f, 70f, CameraKeyframe.SegmentPathType.LINEAR));

        // Normal aim toward +Z (0, 10, 20) -> yaw = 0, pitch = 0
        clip.setLookAtPosition(new Vec3d(0, 10, 20));
        CameraSample aimZ = clip.sampleCamera(2f, CameraKeyframe.SegmentPathType.LINEAR);
        assertEquals(0f, aimZ.yaw(), 0.2f);
        assertEquals(0f, aimZ.pitch(), 0.2f);

        // Coincident target (0, 10, 0) -> deterministic fallback to keyframe (yaw=45, pitch=5)
        clip.setLookAtPosition(new Vec3d(0, 10, 0));
        CameraSample coin = clip.sampleCamera(2f, CameraKeyframe.SegmentPathType.LINEAR);
        assertEquals(45f, coin.yaw(), 0.2f);
        assertEquals(5f, coin.pitch(), 0.2f);

        // Straight up (0, 25, 0) -> pitch = -89.5°, deterministic fallback yaw = 45°
        clip.setLookAtPosition(new Vec3d(0, 25, 0));
        CameraSample up = clip.sampleCamera(2f, CameraKeyframe.SegmentPathType.LINEAR);
        assertEquals(-89.5f, up.pitch(), 0.1f);
        assertEquals(45f, up.yaw(), 0.2f);
        assertTrue(Float.isFinite(up.yaw()) && Float.isFinite(up.pitch()));

        // Straight down (0, -5, 0) -> pitch = +89.5°, deterministic fallback yaw = 45°
        clip.setLookAtPosition(new Vec3d(0, -5, 0));
        CameraSample down = clip.sampleCamera(2f, CameraKeyframe.SegmentPathType.LINEAR);
        assertEquals(89.5f, down.pitch(), 0.1f);
        assertEquals(45f, down.yaw(), 0.2f);
        assertTrue(Float.isFinite(down.yaw()) && Float.isFinite(down.pitch()));
    }

    // 5. Horizon mode LEVEL_HORIZON zeroes roll without deleting keyframe roll data
    @Test
    void t05_horizonModeLevelPreservesKeyframeRollData() {
        CustomPathClip clip = new CustomPathClip("Horizon", 0f, 4f);
        CameraKeyframe k0 = kf(0f, 0f, 5f, 0f, 0f, 0f, 25f, 70f, CameraKeyframe.SegmentPathType.LINEAR);
        CameraKeyframe k1 = kf(4f, 10f, 5f, 0f, 0f, 0f, 25f, 70f, CameraKeyframe.SegmentPathType.LINEAR);
        clip.addKeyframe(k0);
        clip.addKeyframe(k1);

        assertEquals(25f, clip.sampleCamera(2f).roll(), 1e-3f);

        clip.setHorizonMode(CustomPathClip.HorizonMode.LEVEL_HORIZON);
        assertEquals(0f, clip.sampleCamera(2f).roll(), 1e-5f);
        assertEquals(25f, k0.getRotation().z, 1e-5f, "Keyframe roll data must remain intact");

        clip.setHorizonMode(CustomPathClip.HorizonMode.KEYFRAMED_ROLL);
        assertEquals(25f, clip.sampleCamera(2f).roll(), 1e-3f);
    }

    // 6. Mode switching preserves keyframe rotations & does NOT invalidate arc-length LUT
    @Test
    void t06_orientationModeSwitchPreservesRotationsAndReusesArcLengthLut() {
        CustomPathClip clip = new CustomPathClip("SwitchLut", 0f, 6f);
        clip.setSpeedMode(CustomPathClip.SpeedMode.UNIFORM_ARC_LENGTH);
        clip.addKeyframe(kf(0f, 0f, 0f, 0f, 10f, 30f, 8f, 70f, CameraKeyframe.SegmentPathType.CATMULL_ROM));
        clip.addKeyframe(kf(3f, 10f, 5f, 0f, -5f, 90f, -4f, 65f, CameraKeyframe.SegmentPathType.CATMULL_ROM));
        clip.addKeyframe(kf(6f, 25f, 0f, 5f, 0f, 150f, 0f, 60f, CameraKeyframe.SegmentPathType.CATMULL_ROM));

        CameraSample baseline = clip.sampleCamera(1.5f, CameraKeyframe.SegmentPathType.CATMULL_ROM);
        int buildsAfterWarmup = clip.getArcLengthBuildCount();
        assertTrue(buildsAfterWarmup >= 1);

        clip.setOrientationMode(CustomPathClip.OrientationMode.ALONG_PATH);
        clip.setPathLookAheadSeconds(0.5f);
        clip.sampleCamera(1.5f, CameraKeyframe.SegmentPathType.CATMULL_ROM);

        clip.setOrientationMode(CustomPathClip.OrientationMode.LOOK_AT_POSITION);
        clip.setLookAtPosition(new Vec3d(5, 2, 10));
        clip.sampleCamera(1.5f, CameraKeyframe.SegmentPathType.CATMULL_ROM);

        clip.setHorizonMode(CustomPathClip.HorizonMode.LEVEL_HORIZON);
        clip.sampleCamera(1.5f, CameraKeyframe.SegmentPathType.CATMULL_ROM);

        clip.setOrientationMode(CustomPathClip.OrientationMode.KEYFRAMED);
        clip.setHorizonMode(CustomPathClip.HorizonMode.KEYFRAMED_ROLL);
        CameraSample restored = clip.sampleCamera(1.5f, CameraKeyframe.SegmentPathType.CATMULL_ROM);

        assertEquals(buildsAfterWarmup, clip.getArcLengthBuildCount(),
                "Changing orientation/target/horizon must NEVER rebuild the arc-length LUT");
        assertEquals(baseline.yaw(), restored.yaw(), 1e-4f);
        assertEquals(baseline.pitch(), restored.pitch(), 1e-4f);
        assertEquals(baseline.roll(), restored.roll(), 1e-4f);
    }

    // 7. Look At Actor: dynamic timeline sampling, path independence, height offset, missing-actor fallback
    @Test
    void t07_lookAtActorDynamicSamplingMissingFallbackAndHeightOffset() {
        TimelineModel model = newModel(10f);
        TimelineTrack track = new TimelineTrack("CamActor", TrackType.CAMERA);
        model.addTrack(track);

        UUID actorId = UUID.randomUUID();
        CustomPathClip clip = new CustomPathClip("ActorShot", 0f, 8f);
        clip.setOrientationMode(CustomPathClip.OrientationMode.LOOK_AT_ACTOR);
        clip.setLookAtActorId(actorId);
        clip.addKeyframe(kf(0f, 0f, 5f, 0f, 11f, 22f, 0f, 70f, CameraKeyframe.SegmentPathType.LINEAR));
        clip.addKeyframe(kf(8f, 0f, 5f, 0f, 11f, 22f, 0f, 70f, CameraKeyframe.SegmentPathType.LINEAR));
        track.addCameraPathClip(clip);

        AtomicBoolean actorPresent = new AtomicBoolean(true);
        CameraTrackSampler sampler = new CameraTrackSampler(() -> 70.0, (id, t) -> {
            if (!actorPresent.get() || !actorId.equals(id)) return null;
            // Actor moves along +X at z=10, y=5
            return new Vec3d(t * 2.0, 5.0, 10.0);
        });
        sampler.setCameraTrack(track);

        // At t=0: actor at (0,5,10) -> yaw=0°, position unchanged at (0,5,0)
        CameraSample live0 = sampler.sample(0f).orElseThrow();
        CameraSample snap0 = sampler.sampleSnapshot(track, List.of(), 0f).orElseThrow();
        assertEquals(0.0, live0.position().x, 1e-5);
        assertEquals(0f, live0.yaw(), 0.2f);
        assertEquals(live0.yaw(), snap0.yaw(), 1e-4f);

        // At t=5: actor at (10,5,10) -> yaw=-45°, position STILL at (0,5,0) (path not modified!)
        CameraSample live5 = sampler.sample(5f).orElseThrow();
        CameraSample snap5 = sampler.sampleSnapshot(track, List.of(), 5f).orElseThrow();
        assertEquals(0.0, live5.position().x, 1e-5, "LOOK_AT_ACTOR must not move camera path");
        assertEquals(-45f, live5.yaw(), 0.3f);
        assertEquals(live5.yaw(), snap5.yaw(), 1e-4f);

        // Height offset tilts pitch upward (more negative in MC pitch)
        clip.setLookAtTargetHeightOffset(3.0f);
        CameraSample elevated = sampler.sampleSnapshot(track, List.of(), 0f).orElseThrow();
        assertTrue(elevated.pitch() < -10f, "Positive height offset should pitch camera upward, got " + elevated.pitch());

        // Missing / unspawned actor falls back deterministically to keyframe (yaw=22, pitch=11)
        actorPresent.set(false);
        CameraSample missing = sampler.sampleSnapshot(track, List.of(), 5f).orElseThrow();
        assertEquals(22f, missing.yaw(), 0.2f);
        assertEquals(11f, missing.pitch(), 0.2f);
    }

    // 8. Forward / reverse / random sampling determinism across all orientation modes
    @Test
    void t08_randomForwardReverseDeterminismAcrossAllModes() {
        UUID actorId = UUID.randomUUID();
        CameraTrackSampler sampler = new CameraTrackSampler(() -> 70.0,
                (id, t) -> actorId.equals(id) ? new Vec3d(Math.sin(t) * 10.0, 6.0, 15.0) : null);

        for (CustomPathClip.OrientationMode mode : CustomPathClip.OrientationMode.values()) {
            TimelineTrack track = new TimelineTrack("Det-" + mode, TrackType.CAMERA);
            CustomPathClip clip = new CustomPathClip("Shot-" + mode, 0f, 8f);
            clip.setSpeedMode(CustomPathClip.SpeedMode.UNIFORM_ARC_LENGTH);
            clip.setOrientationMode(mode);
            clip.setPathLookAheadSeconds(0.4f);
            clip.setLookAtPosition(new Vec3d(12, 8, 12));
            clip.setLookAtActorId(actorId);
            clip.addKeyframe(kf(0f, 0f, 4f, 0f, 0f, 0f, 0f, 70f, CameraKeyframe.SegmentPathType.CATMULL_ROM));
            clip.addKeyframe(kf(4f, 10f, 7f, 6f, 5f, 50f, 3f, 60f, CameraKeyframe.SegmentPathType.CATMULL_ROM));
            clip.addKeyframe(kf(8f, 24f, 5f, -4f, -5f, 120f, 0f, 55f, CameraKeyframe.SegmentPathType.CATMULL_ROM));
            track.addCameraPathClip(clip);

            List<Float> times = new ArrayList<>();
            for (int i = 0; i < 32; i++) times.add(i * 0.25f);

            List<CameraSample> forward = new ArrayList<>();
            for (float t : times) forward.add(sampler.sampleSnapshot(track, List.of(), t).orElseThrow());

            List<Integer> order = new ArrayList<>();
            for (int i = 0; i < times.size(); i++) order.add(i);
            Collections.reverse(order);
            for (int idx : order) {
                CameraSample actual = sampler.sampleSnapshot(track, List.of(), times.get(idx)).orElseThrow();
                assertSamplesEqual(forward.get(idx), actual, mode + " reverse @ " + times.get(idx));
            }
            Collections.shuffle(order, new Random(1337L));
            for (int idx : order) {
                CameraSample actual = sampler.sampleSnapshot(track, List.of(), times.get(idx)).orElseThrow();
                assertSamplesEqual(forward.get(idx), actual, mode + " random @ " + times.get(idx));
            }
        }
    }

    private static void assertSamplesEqual(CameraSample a, CameraSample b, String msg) {
        assertEquals(a.position().x, b.position().x, 1e-5, msg);
        assertEquals(a.position().y, b.position().y, 1e-5, msg);
        assertEquals(a.position().z, b.position().z, 1e-5, msg);
        assertEquals(a.yaw(), b.yaw(), 1e-4f, msg);
        assertEquals(a.pitch(), b.pitch(), 1e-4f, msg);
        assertEquals(a.roll(), b.roll(), 1e-4f, msg);
        assertEquals(a.fov(), b.fov(), 1e-4f, msg);
    }

    // 9. World target picking transaction: locked guard, cancel zero-dirty, confirm atomic Undo/Redo
    @Test
    void t09_worldPickTransactionCancelLockedAndAtomicUndo() {
        TimelineModel model = newModel(10f);
        TimelineTrack track = new TimelineTrack("CamPick", TrackType.CAMERA);
        model.addTrack(track);
        CustomPathClip clip = new CustomPathClip("PickShot", 0f, 5f);
        clip.setOrientationMode(CustomPathClip.OrientationMode.LOOK_AT_POSITION);
        track.addCameraPathClip(clip);

        var picker = CameraLookAtTargetPicker.getInstance();

        // Locked track blocks picking
        track.setLocked(true);
        assertFalse(picker.beginPick(clip, track, p -> {}));
        assertFalse(picker.isPicking());
        track.setLocked(false);

        // Begin + cancel produces 0 Undo and 0 editRevision bump
        long revBefore = model.getEditRevision();
        assertTrue(picker.beginPick(clip, track, p -> fail("Cancelled pick must not invoke callback")));
        assertTrue(picker.isPickingFor(clip));
        picker.cancel();
        assertFalse(picker.isPicking());
        assertFalse(history.canUndo());
        assertEquals(revBefore, model.getEditRevision());

        // Begin + confirm executes 1 atomic Undo/Redo
        assertTrue(picker.beginPick(clip, track, picked -> {
            Vec3d prev = clip.getLookAtPosition();
            TimelineCommandBridge.execute(new StateChangeCommand(model, "Set Look At target",
                    () -> clip.setLookAtPosition(prev),
                    () -> clip.setLookAtPosition(picked)));
        }));
        assertTrue(picker.confirmPoint(new Vec3d(12.5, 65.0, -8.25)));
        assertFalse(picker.isPicking());
        assertEquals(new Vec3d(12.5, 65.0, -8.25), clip.getLookAtPosition());
        assertTrue(history.canUndo());

        history.undo();
        assertNull(clip.getLookAtPosition());
        assertFalse(history.canUndo());

        history.redo();
        assertEquals(new Vec3d(12.5, 65.0, -8.25), clip.getLookAtPosition());
    }

    // 10. Persistence round-trip, independent copy, and legacy migration
    @Test
    void t10_persistenceRoundTripCopyAndLegacyMigration() {
        TimelineViewportState vp = new TimelineViewportState();
        TimelineModel model = new TimelineModel(vp, false);
        model.setSuppressPersistenceWrites(true);
        TimelineTrack track = new TimelineTrack("CamPersist", TrackType.CAMERA);
        model.addTrack(track);

        CustomPathClip clip = new CustomPathClip("OrientPersist", 0f, 10f);
        clip.setOrientationMode(CustomPathClip.OrientationMode.LOOK_AT_POSITION);
        clip.setHorizonMode(CustomPathClip.HorizonMode.LEVEL_HORIZON);
        clip.setPathLookAheadSeconds(0.75f);
        clip.setLookAtPosition(new Vec3d(100.5, 72.0, -44.25));
        clip.setLookAtTargetHeightOffset(1.25f);
        clip.addKeyframe(kf(0f, 0f, 64f, 0f, 0f, 0f, 15f, 70f, CameraKeyframe.SegmentPathType.LINEAR));
        clip.addKeyframe(kf(10f, 20f, 64f, 0f, 0f, 90f, 15f, 70f, CameraKeyframe.SegmentPathType.LINEAR));
        track.addCameraPathClip(clip);

        // Copy independence
        CustomPathClip copied = (CustomPathClip) clip.copy();
        assertEquals(clip.getOrientationMode(), copied.getOrientationMode());
        assertEquals(clip.getHorizonMode(), copied.getHorizonMode());
        assertEquals(clip.getPathLookAheadSeconds(), copied.getPathLookAheadSeconds(), 1e-5f);
        assertEquals(clip.getLookAtPosition(), copied.getLookAtPosition());
        assertEquals(clip.getLookAtTargetHeightOffset(), copied.getLookAtTargetHeightOffset(), 1e-5f);
        copied.setLookAtPosition(new Vec3d(1, 2, 3));
        assertEquals(new Vec3d(100.5, 72.0, -44.25), clip.getLookAtPosition());

        // Full round-trip
        String json = TimelineModelPersistence.toCompactJson(TimelineModelPersistence.toDTO(model, vp));
        TimelineViewportState vpReload = new TimelineViewportState();
        TimelineModel reloaded = new TimelineModel(vpReload, false);
        reloaded.setSuppressPersistenceWrites(true);
        TimelineModelPersistence.fromDTO(TimelineModelPersistence.fromJson(json), reloaded, vpReload);

        CustomPathClip reloadedClip = (CustomPathClip) reloaded.getTracks().get(0).getCameraPathClips().get(0);
        assertEquals(CustomPathClip.OrientationMode.LOOK_AT_POSITION, reloadedClip.getOrientationMode());
        assertEquals(CustomPathClip.HorizonMode.LEVEL_HORIZON, reloadedClip.getHorizonMode());
        assertEquals(0.75f, reloadedClip.getPathLookAheadSeconds(), 1e-4f);
        assertEquals(100.5, reloadedClip.getLookAtPosition().x, 1e-3);
        assertEquals(72.0, reloadedClip.getLookAtPosition().y, 1e-3);
        assertEquals(-44.25, reloadedClip.getLookAtPosition().z, 1e-3);
        assertEquals(1.25f, reloadedClip.getLookAtTargetHeightOffset(), 1e-4f);

        // Legacy JSON with lookAtActorId and no customOrientationMode migrates to LOOK_AT_ACTOR
        UUID legacyActor = UUID.randomUUID();
        clip.setLookAtActorId(legacyActor);
        String withActorJson = TimelineModelPersistence.toCompactJson(TimelineModelPersistence.toDTO(model, vp));
        String legacyActorJson = withActorJson
                .replace("\"customOrientationMode\":\"LOOK_AT_POSITION\",", "")
                .replace(",\"customOrientationMode\":\"LOOK_AT_POSITION\"", "")
                .replace("\"customHorizonMode\":\"LEVEL_HORIZON\",", "")
                .replace(",\"customHorizonMode\":\"LEVEL_HORIZON\"", "");

        TimelineViewportState vpLegacy = new TimelineViewportState();
        TimelineModel legacyModel = new TimelineModel(vpLegacy, false);
        legacyModel.setSuppressPersistenceWrites(true);
        TimelineModelPersistence.fromDTO(TimelineModelPersistence.fromJson(legacyActorJson), legacyModel, vpLegacy);

        CustomPathClip migrated = (CustomPathClip) legacyModel.getTracks().get(0).getCameraPathClips().get(0);
        assertEquals(CustomPathClip.OrientationMode.LOOK_AT_ACTOR, migrated.getOrientationMode());
        assertEquals(CustomPathClip.HorizonMode.KEYFRAMED_ROLL, migrated.getHorizonMode());
        assertEquals(legacyActor, migrated.getLookAtActorId());
    }

    // 11. Composition guide layout across aspect ratios & zero-dirty editor preference
    @Test
    void t11_compositionGuideLayoutAndZeroDirtyPreference() {
        TimelineModel model = newModel(10f);
        long revBefore = model.getEditRevision();

        assertEquals(CameraHudOverlayRenderer.CompositionGuideMode.OFF,
                CameraHudOverlayRenderer.getCompositionGuideMode());
        assertEquals(CameraHudOverlayRenderer.CompositionGuideMode.RULE_OF_THIRDS,
                CameraHudOverlayRenderer.cycleCompositionGuideMode());
        assertEquals(CameraHudOverlayRenderer.CompositionGuideMode.CENTER_LINES,
                CameraHudOverlayRenderer.cycleCompositionGuideMode());
        assertEquals(CameraHudOverlayRenderer.CompositionGuideMode.SAFE_FRAME,
                CameraHudOverlayRenderer.cycleCompositionGuideMode());
        assertEquals(CameraHudOverlayRenderer.CompositionGuideMode.OFF,
                CameraHudOverlayRenderer.cycleCompositionGuideMode());
        assertEquals(revBefore, model.getEditRevision(),
                "Toggling composition guide preference must NEVER mark project dirty");

        // Test 16:9, 9:16, 21:9, 1:1 on 1920x1080 and resized 1280x720
        float[] aspects = { 16f / 9f, 9f / 16f, 21f / 9f, 1f };
        for (float aspect : aspects) {
            var layout = CameraHudOverlayRenderer.computeGuideLayout(
                    1920f, 1080f, aspect, CameraViewportProfile.PreviewScalePolicy.FIT, 0.90f, 0.80f);
            var vp = layout.viewport();
            assertEquals(aspect, vp.innerW / vp.innerH, 1e-3f, "Fitted rect must match target aspect " + aspect);
            assertTrue(vp.innerX >= -1e-3f && vp.innerY >= -1e-3f);
            assertTrue(vp.innerX2() <= 1920f + 1e-3f && vp.innerY2() <= 1080f + 1e-3f);
            // Rule of thirds exact division
            assertEquals(vp.innerW / 3f, layout.thirdX1() - vp.innerX, 1e-3f);
            assertEquals(vp.innerW / 3f, layout.thirdX2() - layout.thirdX1(), 1e-3f);
            assertEquals(vp.innerH / 3f, layout.thirdY1() - vp.innerY, 1e-3f);
            // Center exact midpoint
            assertEquals(vp.innerX + vp.innerW * 0.5f, layout.centerX(), 1e-3f);
            assertEquals(vp.innerY + vp.innerH * 0.5f, layout.centerY(), 1e-3f);
            // Safe frames strictly inside output frame
            assertTrue(layout.actionX() > vp.innerX && layout.actionX() + layout.actionW() < vp.innerX2());
            assertTrue(layout.titleX() > layout.actionX() && layout.titleX() + layout.titleW() < layout.actionX() + layout.actionW());
        }
    }
}
