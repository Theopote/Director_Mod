package com.director.timeline.playback.camera;

import com.director.actor.Actor;
import com.director.actor.ActorRegistryManager;
import com.director.actor.ActorType;
import com.director.timeline.model.TimelineModel;
import com.director.timeline.model.TimelineTrack;
import com.director.timeline.model.TimelineViewportState;
import com.director.timeline.model.TrackType;
import com.director.timeline.model.camera.CameraKeyframe;
import com.director.timeline.model.camera.path.CameraPathSample;
import com.director.timeline.model.camera.path.CranePathClip;
import com.director.timeline.model.camera.path.CustomPathClip;
import com.director.timeline.model.camera.path.DollyPathClip;
import com.director.timeline.model.camera.path.FollowPathClip;
import com.director.timeline.model.camera.path.OrbitPathClip;
import com.director.timeline.persistence.TimelineModelPersistence;
import com.director.ui.camera.path.CameraLookAtTargetPicker;
import com.director.ui.timeline.commands.ConvertProceduralCameraToCustomCommand;
import com.director.ui.timeline.commands.StateChangeCommand;
import com.director.ui.timeline.commands.TimelineCommand;
import com.director.ui.timeline.commands.TimelineCommandBridge;
import com.director.ui.timeline.commands.TimelineCommandHistory;
import net.minecraft.util.math.Vec3d;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Random;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Phase 2.9-C.4: Procedural Camera Authoring & World-Space Editing regression suite.
 */
class Phase29C4ProceduralCameraTest {

    private TimelineCommandHistory history;

    @BeforeEach
    void setUp() {
        history = new TimelineCommandHistory();
        TimelineCommandBridge.bind(history);
        CameraLookAtTargetPicker.getInstance().cancel();
    }

    @AfterEach
    void tearDown() {
        CameraLookAtTargetPicker.getInstance().cancel();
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

    // 1. Dolly: world endpoints, reverse preserving properties, zero-length safety, motion easing
    @Test
    void t01_dollyWorldEndpointsReverseZeroLengthAndEasing() {
        DollyPathClip dolly = new DollyPathClip("Dolly1", 0f, 10f);
        dolly.setFovOverride(55f);
        dolly.setMotionEasing(CameraKeyframe.TimeEasing.EASE_IN_OUT);
        dolly.setKeepLevelHorizon(true);
        dolly.setStartAndEnd(new Vec3d(0, 10, 0), new Vec3d(20, 10, 0));

        assertFalse(dolly.isAlignStartToCurrentPosition());
        assertEquals(20f, dolly.getDistance(), 1e-4f);
        assertEquals(0.0, dolly.sample(0f).getPosition().x, 1e-4);
        assertEquals(20.0, dolly.sample(10f).getPosition().x, 1e-4);
        // EASE_IN_OUT at t=2.5s (u=0.25 -> 0.15625 * 20 = 3.125)
        assertEquals(3.125, dolly.sample(2.5f).getPosition().x, 1e-2);

        // Reverse swaps start & end while keeping FOV, easing, horizon untouched
        assertTrue(dolly.reverseMotion());
        assertEquals(20.0, dolly.sample(0f).getPosition().x, 1e-4);
        assertEquals(0.0, dolly.sample(10f).getPosition().x, 1e-4);
        assertEquals(55f, dolly.getFovOverride(), 1e-4f);
        assertEquals(CameraKeyframe.TimeEasing.EASE_IN_OUT, dolly.getMotionEasing());
        assertTrue(dolly.isKeepLevelHorizon());

        // Zero-length safety
        dolly.setStartAndEnd(new Vec3d(5, 6, 7), new Vec3d(5, 6, 7));
        assertEquals(0f, dolly.getDistance(), 1e-5f);
        var zeroSample = dolly.sample(5f);
        assertNotNull(zeroSample);
        assertEquals(5.0, zeroSample.getPosition().x, 1e-5);
        assertTrue(Double.isFinite(zeroSample.getPosition().lengthSquared()));

        // Switching back to CAMERA_FORWARD uses clip's own entryYaw/entryPitch instead of unrelated live free-edit camera
        DollyPathClip forwardDolly = new DollyPathClip("FwdDolly", 0f, 4f);
        forwardDolly.alignFromContext(new com.director.timeline.model.camera.path.CameraPathEnterContext(
                new Vec3d(0, 64, 0), -90f, 0f)); // facing +X
        forwardDolly.setAlignStartToCurrentPosition(false);
        forwardDolly.setDistance(10f);
        forwardDolly.setDirectionMode(DollyPathClip.DirectionMode.FIXED_DIRECTION);
        forwardDolly.setFixedDirection(new Vec3d(0, 0, 1));
        // Mutate live free-edit camera to a completely different direction (+Z)
        CameraRuntime.getInstance().updateCurrentSample(
                new CameraSample(new Vec3d(99, 99, 99), 0f, 0f, 0f, 70f, .1f, 1000f, false, 10f, 2.8f));
        forwardDolly.setDirectionMode(DollyPathClip.DirectionMode.CAMERA_FORWARD);
        Vec3d endPos = forwardDolly.sample(4f).getPosition();
        assertEquals(10.0, endPos.x, 1e-3, "CAMERA_FORWARD must follow clip's own entryYaw (+X), not live free-edit camera");
        assertEquals(0.0, endPos.z, 1e-3);
    }

    // 2. Orbit: zero radius safety, partial/full/multi-turn, CW vs CCW, angle boundary
    @Test
    void t02_orbitZeroRadiusMultiTurnDirectionAndAngles() {
        TimelineTrack track = new TimelineTrack("OrbitTrack", TrackType.CAMERA);
        OrbitPathClip zeroR = new OrbitPathClip("ZeroOrbit", 0f, 6f, new Vec3d(10, 64, 10), 0f, 64f);
        zeroR.setRadiusMode(OrbitPathClip.RadiusMode.ABSOLUTE);
        zeroR.setStartAngleMode(OrbitPathClip.StartAngleMode.CUSTOM);
        zeroR.setHeightMode(OrbitPathClip.HeightMode.ABSOLUTE);
        track.addCameraPathClip(zeroR);

        assertEquals(0f, zeroR.getRadius(), 1e-5f);
        CameraTrackSampler sampler = new CameraTrackSampler();
        CameraSample s0 = sampler.sampleSnapshot(track, List.of(), 3f).orElseThrow();
        assertTrue(Double.isFinite(s0.position().lengthSquared()));
        assertTrue(Float.isFinite(s0.yaw()) && Float.isFinite(s0.pitch()) && Float.isFinite(s0.roll()));
        assertEquals(10.0, s0.position().x, 1e-4);
        assertEquals(10.0, s0.position().z, 1e-4);

        // Multi-turn CW vs CCW
        OrbitPathClip multi = new OrbitPathClip("MultiOrbit", 0f, 10f, new Vec3d(0, 64, 0), 10f, 68f);
        multi.setRadiusMode(OrbitPathClip.RadiusMode.ABSOLUTE);
        multi.setStartAngleMode(OrbitPathClip.StartAngleMode.CUSTOM);
        multi.setHeightMode(OrbitPathClip.HeightMode.ABSOLUTE);
        multi.drive = OrbitPathClip.Drive.TURNS;
        multi.turns = 2.0f;
        multi.setStartAngle(0f);
        multi.setClockwise(true);

        // At t=1.25s (1/8 of 2 turns = 90° CW -> -90° -> x=0, z=-10)
        Vec3d pCw = multi.sample(1.25f).getPosition();
        assertEquals(0.0, pCw.x, 1e-2);
        assertEquals(-10.0, pCw.z, 1e-2);

        multi.setClockwise(false);
        Vec3d pCcw = multi.sample(1.25f).getPosition();
        assertEquals(0.0, pCcw.x, 1e-2);
        assertEquals(10.0, pCcw.z, 1e-2);

        // Verify Orbit camera always points directly at center across full 360° and preserves height on align
        OrbitPathClip aimCheck = new OrbitPathClip("AimCheck", 0f, 8f, new Vec3d(20, 70, -15), 10f, 75f);
        aimCheck.alignFromCurrentCamera(
                new com.director.timeline.model.camera.path.CameraPathEnterContext(new Vec3d(30, 82, -15), 90f, 0f),
                new Vec3d(20, 70, -15));
        aimCheck.setHeightMode(OrbitPathClip.HeightMode.ABSOLUTE);
        assertEquals(82f, aimCheck.getHeight(), 1e-3f, "alignFromCurrentCamera must sync absolute height too");
        TimelineTrack aimTrack = new TimelineTrack("AimOrbit", TrackType.CAMERA);
        aimTrack.addCameraPathClip(aimCheck);
        for (float t = 0f; t < 8f; t += 1f) {
            CameraSample s = sampler.sampleSnapshot(aimTrack, List.of(), t).orElseThrow();
            Vec3d toCenter = aimCheck.getCenter().subtract(s.position()).normalize();
            double yawRad = Math.toRadians(s.yaw());
            double pitchRad = Math.toRadians(s.pitch());
            Vec3d camFwd = new Vec3d(-Math.sin(yawRad) * Math.cos(pitchRad), -Math.sin(pitchRad), Math.cos(yawRad) * Math.cos(pitchRad));
            assertTrue(toCenter.dotProduct(camFwd) > 0.9999,
                    "Orbit camera forward must point directly at center at t=" + t + ", dot=" + toCenter.dotProduct(camFwd));
        }
    }

    // 3. Crane: world endpoints, vertical reverse, ascent & descent, easing
    @Test
    void t03_craneWorldEndpointsReverseVerticalAndEasing() {
        CranePathClip crane = new CranePathClip("Crane1", 0f, 8f);
        crane.setStartPositionExplicit(new Vec3d(4, 60, -8));
        crane.setEndPositionExplicit(new Vec3d(99, 76, 99)); // Crane preserves X/Z column, sets heightDelta = +16
        crane.setMotionEasing(CameraKeyframe.TimeEasing.EASE_IN);

        assertEquals(16f, crane.getHeightDelta(), 1e-4f);
        assertEquals(4.0, crane.sample(4f).getPosition().x, 1e-4);
        assertEquals(-8.0, crane.sample(4f).getPosition().z, 1e-4);
        assertEquals(60.0 + 16.0 * 0.25, crane.sample(4f).getPosition().y, 1e-2); // EASE_IN(0.5) = 0.25

        // Reverse swaps ascent to descent
        assertTrue(crane.reverseMotion());
        assertEquals(-16f, crane.getHeightDelta(), 1e-4f);
        assertEquals(76.0, crane.sample(0f).getPosition().y, 1e-4);
        assertEquals(60.0, crane.sample(8f).getPosition().y, 1e-4);
    }

    // 4. Follow: local vs world offset, missing target does NOT jump to world origin, stable UUID across rename
    @Test
    void t04_followLocalVsWorldOffsetMissingTargetNoOriginJumpAndActorRename() {
        UUID actorId = UUID.randomUUID();
        FollowPathClip follow = new FollowPathClip("Follow1", 0f, 10f);
        follow.setLookAtActorId(actorId);
        follow.offset = new Vec3d(0, 2, -5);
        follow.local = true;

        // Actor at (10, 64, 10) facing yaw=90°: local offset (0, 2, -5) rotates with actor yaw
        var turnedTarget = new FollowPathClip.Target(new Vec3d(10, 64, 10), new Vec3d(10, 65.6, 10), 90f);
        var localSample = follow.sample(5f, (id, t) -> actorId.equals(id) ? turnedTarget : null);
        assertNotNull(localSample);
        assertEquals(15.0, localSample.getPosition().x, 1e-2);
        assertEquals(10.0, localSample.getPosition().z, 1e-2);

        // World offset ignores actor yaw
        follow.local = false;
        var worldSample = follow.sample(5f, (id, t) -> actorId.equals(id) ? turnedTarget : null);
        assertNotNull(worldSample);
        assertEquals(10.0, worldSample.getPosition().x, 1e-2);
        assertEquals(5.0, worldSample.getPosition().z, 1e-2);

        // Missing target with default fallback (Vec3d.ZERO) returns null instead of jumping to (0,0,0)
        var missingDefault = follow.sample(5f, (id, t) -> null);
        assertNull(missingDefault, "Missing target with default ZERO fallback must NOT jump to world origin (0,0,0)");

        // Explicit non-zero fallback still works deterministically
        follow.fallback = new Vec3d(30, 70, 40);
        var missingExplicit = follow.sample(5f, (id, t) -> null);
        assertNotNull(missingExplicit);
        assertEquals(new Vec3d(30, 70, 40), missingExplicit.getPosition());

        // Stable UUID binding survives actor rename
        var reg = ActorRegistryManager.getInstance();
        Actor created = reg.createActor("OriginalActorName", ActorType.PLAYER);
        try {
            follow.setLookAtActorId(created.getActorId());
            created.setName("RenamedActorName");
            assertEquals(created.getActorId(), follow.getLookAtActorId());
            assertTrue(reg.getActor(follow.getLookAtActorId()).isPresent());
            assertEquals("RenamedActorName", reg.getActor(follow.getLookAtActorId()).get().getName());
        } finally {
            reg.removeActor(created.getActorId());
        }
    }

    // 5. Forward / reverse / random sampling determinism across Dolly, Orbit, Crane, Follow
    @Test
    void t05_forwardReverseRandomSamplingConsistencyAcrossAllFourTypes() {
        DollyPathClip dolly = new DollyPathClip("DetDolly", 0f, 6f);
        dolly.setStartAndEnd(new Vec3d(0, 65, 0), new Vec3d(18, 68, 6));
        dolly.setMotionEasing(CameraKeyframe.TimeEasing.EASE_IN_OUT);

        OrbitPathClip orbit = new OrbitPathClip("DetOrbit", 0f, 6f, new Vec3d(5, 64, 5), 10f, 68f);
        orbit.setRadiusMode(OrbitPathClip.RadiusMode.ABSOLUTE);
        orbit.setStartAngleMode(OrbitPathClip.StartAngleMode.CUSTOM);
        orbit.setHeightMode(OrbitPathClip.HeightMode.ABSOLUTE);
        orbit.setMotionEasing(CameraKeyframe.TimeEasing.EASE_OUT);

        CranePathClip crane = new CranePathClip("DetCrane", 0f, 6f);
        crane.setStartPositionExplicit(new Vec3d(2, 62, 2));
        crane.setEndPositionExplicit(new Vec3d(2, 74, 2));

        UUID actorId = UUID.randomUUID();
        FollowPathClip follow = new FollowPathClip("DetFollow", 0f, 6f);
        follow.setLookAtActorId(actorId);
        follow.setSmoothing(0.5f);
        follow.fallback = new Vec3d(1, 65, 1);

        CameraTrackSampler sampler = new CameraTrackSampler();
        for (var clip : List.of(dolly, orbit, crane)) {
            TimelineTrack track = new TimelineTrack("Track-" + clip.getName(), TrackType.CAMERA);
            track.addCameraPathClip(clip);

            List<Float> times = new ArrayList<>();
            for (int i = 0; i < 24; i++) times.add(i * 0.25f);

            List<CameraSample> forward = new ArrayList<>();
            for (float t : times) forward.add(sampler.sampleSnapshot(track, List.of(), t).orElseThrow());

            List<Integer> order = new ArrayList<>();
            for (int i = 0; i < times.size(); i++) order.add(i);
            Collections.reverse(order);
            for (int idx : order) {
                assertSamplesEqual(forward.get(idx),
                        sampler.sampleSnapshot(track, List.of(), times.get(idx)).orElseThrow(),
                        clip.getName() + " reverse @ " + times.get(idx));
            }
            Collections.shuffle(order, new Random(99L));
            for (int idx : order) {
                assertSamplesEqual(forward.get(idx),
                        sampler.sampleSnapshot(track, List.of(), times.get(idx)).orElseThrow(),
                        clip.getName() + " random @ " + times.get(idx));
            }
        }

        // Follow deterministic trailing-window smoothing across reverse/random times
        List<CameraPathSample> followFwd = new ArrayList<>();
        for (int i = 0; i < 24; i++) {
            float t = i * 0.25f;
            followFwd.add(follow.sample(t, (id, time) -> new FollowPathClip.Target(
                    new Vec3d(time * 2.0, 64, 0), new Vec3d(time * 2.0, 65.6, 0), time * 15f)));
        }
        for (int i = 23; i >= 0; i--) {
            float t = i * 0.25f;
            var rev = follow.sample(t, (id, time) -> new FollowPathClip.Target(
                    new Vec3d(time * 2.0, 64, 0), new Vec3d(time * 2.0, 65.6, 0), time * 15f));
            assertEquals(followFwd.get(i).getPosition().x, rev.getPosition().x, 1e-5);
            assertEquals(followFwd.get(i).getPosition().y, rev.getPosition().y, 1e-5);
            assertEquals(followFwd.get(i).getPosition().z, rev.getPosition().z, 1e-5);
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

    // 6. World pick cancel, locked track rejection, and atomic Undo for Dolly & Crane
    @Test
    void t06_worldPickCancelLockedAndUndoForDollyAndCrane() {
        TimelineModel model = newModel(10f);
        TimelineTrack track = new TimelineTrack("Cam", TrackType.CAMERA);
        model.addTrack(track);
        DollyPathClip dolly = new DollyPathClip("DollyPick", 0f, 5f);
        dolly.setStartAndEnd(new Vec3d(0, 64, 0), new Vec3d(10, 64, 0));
        track.addCameraPathClip(dolly);

        var picker = CameraLookAtTargetPicker.getInstance();

        track.setLocked(true);
        assertFalse(picker.beginPick(dolly, "dolly_end", track, p -> {}));
        track.setLocked(false);

        long revBefore = model.getEditRevision();
        assertTrue(picker.beginPick(dolly, "dolly_end", track, p -> fail("Cancelled pick must not commit")));
        assertTrue(picker.isPickingFor(dolly, "dolly_end"));
        picker.cancel();
        assertFalse(picker.isPicking());
        assertEquals(revBefore, model.getEditRevision());
        assertEquals(10.0, dolly.getEndPosition().x, 1e-4);

        // Confirm endpoint pick with atomic Undo
        assertTrue(picker.beginPick(dolly, "dolly_end", track, picked -> {
            Vec3d oldEnd = dolly.getEndPosition();
            TimelineCommandBridge.execute(new StateChangeCommand(model, "Pick Dolly End",
                    () -> dolly.setEndPositionExplicit(oldEnd),
                    () -> dolly.setEndPositionExplicit(picked)));
        }));
        assertTrue(picker.confirmPoint(new Vec3d(0, 64, 25)));
        assertEquals(25.0, dolly.getEndPosition().z, 1e-3);
        assertTrue(history.canUndo());
        history.undo();
        assertEquals(10.0, dolly.getEndPosition().x, 1e-3);
    }

    // 7. Convert Dolly, Orbit, Crane to Custom Camera: error bounds, keyframe count, atomic Undo/Redo
    @Test
    void t07_convertDollyOrbitCraneToCustomErrorBoundsAndAtomicUndo() {
        TimelineModel model = newModel(20f);
        TimelineTrack track = new TimelineTrack("ConvertTrack", TrackType.CAMERA);
        model.addTrack(track);

        // A. Linear Dolly -> 2 keyframes, near-zero error
        DollyPathClip dolly = new DollyPathClip("LinearDolly", 0f, 5f);
        dolly.setStartAndEnd(new Vec3d(0, 65, 0), new Vec3d(15, 65, 0));
        dolly.setFovOverride(60f);
        track.addCameraPathClip(dolly);

        var dollyCmd = new ConvertProceduralCameraToCustomCommand(model, track, dolly);
        assertEquals(TimelineCommand.Result.APPLIED, history.executeCommand(dollyCmd));
        CustomPathClip customDolly = dollyCmd.getConvertedClip();
        assertNotNull(customDolly);
        assertEquals(2, customDolly.getKeyframes().size(), "Pure linear Dolly should convert to 2 keyframes");
        assertTrue(dollyCmd.getMetrics().maxPositionErrorBlocks() < 0.01);
        assertTrue(dollyCmd.getMetrics().maxRotationErrorDegrees() < 0.1);
        assertEquals(CustomPathClip.OrientationMode.KEYFRAMED, customDolly.getOrientationMode());
        assertEquals(CustomPathClip.SpeedMode.ORIGINAL, customDolly.getSpeedMode());
        assertEquals(60f, customDolly.getFovOverride(), 1e-4f);
        assertFalse(track.getCameraPathClips().contains(dolly));
        assertTrue(track.getCameraPathClips().contains(customDolly));

        // Single Undo restores original Dolly
        history.undo();
        assertTrue(track.getCameraPathClips().contains(dolly));
        assertFalse(track.getCameraPathClips().contains(customDolly));
        history.redo();
        assertTrue(track.getCameraPathClips().contains(customDolly));

        // B. Full 360° Orbit created via alignFromCurrentCamera (KEEP_CURRENT + cachedHeight) -> converts cleanly!
        OrbitPathClip orbit = new OrbitPathClip("FullOrbit", 6f, 14f, new Vec3d(0, 64, 0), 12f, 68f);
        orbit.alignFromCurrentCamera(
                new com.director.timeline.model.camera.path.CameraPathEnterContext(new Vec3d(12, 68, 0), 90f, 0f),
                new Vec3d(0, 64, 0));
        orbit.setEndAngle(orbit.getStartAngle() + 360f);
        track.addCameraPathClip(orbit);

        var orbitCmd = new ConvertProceduralCameraToCustomCommand(model, track, orbit);
        assertEquals(TimelineCommand.Result.APPLIED, history.executeCommand(orbitCmd));
        var orbitMetrics = orbitCmd.getMetrics();
        assertNotNull(orbitMetrics);
        assertTrue(orbitMetrics.keyframeCount() >= 5 && orbitMetrics.keyframeCount() <= ProceduralToCustomCameraConverter.MAX_KEYFRAMES,
                "Orbit keyframe count should be reasonable, got " + orbitMetrics.keyframeCount());
        assertTrue(orbitMetrics.maxPositionErrorBlocks() <= 0.15,
                "Orbit max position error should be tight, got " + orbitMetrics.maxPositionErrorBlocks());
        assertTrue(orbitMetrics.maxRotationErrorDegrees() <= 1.5,
                "Orbit max rotation error should be tight, got " + orbitMetrics.maxRotationErrorDegrees());

        // C. Eased Crane -> adaptive keyframes, tight error
        CranePathClip crane = new CranePathClip("EasedCrane", 15f, 20f);
        crane.setStartPositionExplicit(new Vec3d(10, 60, 10));
        crane.setEndPositionExplicit(new Vec3d(10, 72, 10));
        crane.setMotionEasing(CameraKeyframe.TimeEasing.EASE_IN_OUT);
        track.addCameraPathClip(crane);

        var craneCmd = new ConvertProceduralCameraToCustomCommand(model, track, crane);
        assertEquals(TimelineCommand.Result.APPLIED, history.executeCommand(craneCmd));
        assertTrue(craneCmd.getMetrics().keyframeCount() <= ProceduralToCustomCameraConverter.MAX_KEYFRAMES);
        assertTrue(craneCmd.getMetrics().maxPositionErrorBlocks() <= 0.06,
                "Eased Crane max pos err: " + craneCmd.getMetrics().maxPositionErrorBlocks());
    }

    // 8. Conversion failure rollback & locked track guard
    @Test
    void t08_convertFailureRollbackAndLockedTrackGuard() {
        TimelineModel model = newModel(10f);
        TimelineTrack track = new TimelineTrack("GuardTrack", TrackType.CAMERA);
        model.addTrack(track);

        // Unbound FollowPathClip cannot be sampled -> rejected, original clip untouched, 0 Undo
        FollowPathClip unboundFollow = new FollowPathClip("UnboundFollow", 0f, 5f);
        track.addCameraPathClip(unboundFollow);
        var followCmd = new ConvertProceduralCameraToCustomCommand(model, track, unboundFollow);
        assertEquals(TimelineCommand.Result.REJECTED, history.executeCommand(followCmd));
        assertEquals("gui.director.camera.convert.err_cannot_sample", followCmd.getRejectReason());
        assertTrue(track.getCameraPathClips().contains(unboundFollow));
        assertFalse(history.canUndo());

        // Locked track rejects conversion
        DollyPathClip dolly = new DollyPathClip("LockedDolly", 5f, 10f);
        dolly.setStartAndEnd(new Vec3d(0, 64, 0), new Vec3d(5, 64, 0));
        track.addCameraPathClip(dolly);
        track.setLocked(true);
        var lockedCmd = new ConvertProceduralCameraToCustomCommand(model, track, dolly);
        assertEquals(TimelineCommand.Result.REJECTED, history.executeCommand(lockedCmd));
        assertEquals("gui.director.camera.convert.err_locked", lockedCmd.getRejectReason());
        assertTrue(track.getCameraPathClips().contains(dolly));
    }

    // 9. Persistence round-trip & legacy compatibility
    @Test
    void t09_persistenceRoundTripAndLegacyCompatibility() {
        TimelineViewportState vp = new TimelineViewportState();
        TimelineModel model = new TimelineModel(vp, false);
        model.setSuppressPersistenceWrites(true);
        TimelineTrack track = new TimelineTrack("PersistProc", TrackType.CAMERA);
        model.addTrack(track);

        DollyPathClip dolly = new DollyPathClip("PDolly", 0f, 5f);
        dolly.setStartAndEnd(new Vec3d(1, 65, 2), new Vec3d(11, 65, 2));
        dolly.setMotionEasing(CameraKeyframe.TimeEasing.EASE_IN_OUT);
        dolly.setKeepLevelHorizon(true);
        track.addCameraPathClip(dolly);

        CranePathClip crane = new CranePathClip("PCrane", 5f, 10f);
        crane.setStartPositionExplicit(new Vec3d(3, 60, 4));
        crane.setEndPositionExplicit(new Vec3d(3, 70, 4));
        crane.setMotionEasing(CameraKeyframe.TimeEasing.EASE_OUT);
        track.addCameraPathClip(crane);

        String json = TimelineModelPersistence.toCompactJson(TimelineModelPersistence.toDTO(model, vp));
        TimelineViewportState vpReload = new TimelineViewportState();
        TimelineModel reloaded = new TimelineModel(vpReload, false);
        reloaded.setSuppressPersistenceWrites(true);
        TimelineModelPersistence.fromDTO(TimelineModelPersistence.fromJson(json), reloaded, vpReload);

        DollyPathClip rDolly = (DollyPathClip) reloaded.getTracks().get(0).getCameraPathClips().get(0);
        CranePathClip rCrane = (CranePathClip) reloaded.getTracks().get(0).getCameraPathClips().get(1);
        assertEquals(CameraKeyframe.TimeEasing.EASE_IN_OUT, rDolly.getMotionEasing());
        assertTrue(rDolly.isKeepLevelHorizon());
        assertEquals(CameraKeyframe.TimeEasing.EASE_OUT, rCrane.getMotionEasing());
        assertFalse(rCrane.isKeepLevelHorizon());

        // Legacy JSON missing motionEasing / keepLevelHorizon defaults safely to LINEAR & false
        String legacyJson = json
                .replace("\"motionEasing\":\"EASE_IN_OUT\",", "")
                .replace(",\"motionEasing\":\"EASE_IN_OUT\"", "")
                .replace("\"motionEasing\":\"EASE_OUT\",", "")
                .replace(",\"motionEasing\":\"EASE_OUT\"", "")
                .replace("\"keepLevelHorizon\":true,", "")
                .replace(",\"keepLevelHorizon\":true", "");
        TimelineViewportState vpLegacy = new TimelineViewportState();
        TimelineModel legacyModel = new TimelineModel(vpLegacy, false);
        legacyModel.setSuppressPersistenceWrites(true);
        TimelineModelPersistence.fromDTO(TimelineModelPersistence.fromJson(legacyJson), legacyModel, vpLegacy);

        DollyPathClip lDolly = (DollyPathClip) legacyModel.getTracks().get(0).getCameraPathClips().get(0);
        assertEquals(CameraKeyframe.TimeEasing.LINEAR, lDolly.getMotionEasing());
        assertFalse(lDolly.isKeepLevelHorizon());
    }

    // 10. WorldFocusService allows focusing in FREE_EDIT stopped pause-preview and blocks in PROGRAM_PREVIEW / playing
    @Test
    void t10_worldFocusAllowsFreeEditStaticPausePreviewAndBlocksProgramPreviewOrPlaying() {
        TimelineModel model = newModel(10f);
        TimelineTrack camTrack = new TimelineTrack("Cam", TrackType.CAMERA);
        model.addTrack(camTrack);
        var ctrl = TimelineCameraController.getInstance();
        ctrl.init(model);
        ctrl.setWorkMode(TimelineCameraController.CameraWorkMode.FREE_EDIT);

        // Simulate stopped state where static pause preview still owns timeline camera
        model.setPlaying(false);
        CameraRuntime.getInstance().setOwner(CameraRuntime.Owner.TIMELINE);
        com.director.client.camera.CameraRenderOverride.publish(true, CameraSample.EMPTY);
        com.director.client.camera.CameraRenderOverride.publishTimelineActive(false);
        assertFalse(com.director.client.focus.WorldFocusService.isShootingCameraPreviewBlocked(),
                "FREE_EDIT stopped static pause preview must NOT block World Focus");

        // While playing + timeline owner -> must block
        model.setPlaying(true);
        com.director.client.camera.CameraRenderOverride.publish(true, CameraSample.EMPTY);
        assertTrue(com.director.client.focus.WorldFocusService.isShootingCameraPreviewBlocked(),
                "Active playback must block World Focus");
        model.setPlaying(false);

        // In PROGRAM_PREVIEW -> must block even when stopped
        ctrl.setWorkMode(TimelineCameraController.CameraWorkMode.PROGRAM_PREVIEW);
        assertTrue(com.director.client.focus.WorldFocusService.isShootingCameraPreviewBlocked(),
                "PROGRAM_PREVIEW mode must block World Focus");

        // Cleanup
        ctrl.setWorkMode(TimelineCameraController.CameraWorkMode.FREE_EDIT);
        CameraRuntime.getInstance().setOwner(CameraRuntime.Owner.PLAYER);
        com.director.client.camera.CameraRenderOverride.publish(false, CameraSample.EMPTY);
        com.director.client.camera.CameraRenderOverride.publishTimelineActive(false);
    }
}
