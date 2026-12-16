package com.director.timeline.playback.camera;

import com.director.actor.runtime.ActorCameraShakeSampler;
import com.director.timeline.model.TimelineModel;
import com.director.timeline.model.TimelineTrack;
import com.director.timeline.model.TimelineViewportState;
import com.director.timeline.model.TrackType;
import com.director.timeline.model.camera.CameraKeyframe;
import com.director.timeline.model.camera.CameraViewportProfile;
import com.director.timeline.model.camera.ViewportMath;
import com.director.timeline.model.camera.path.CameraPathEnterContext;
import com.director.timeline.model.camera.path.CranePathClip;
import com.director.timeline.model.camera.path.CustomPathClip;
import com.director.timeline.model.camera.path.DollyPathClip;
import com.director.timeline.model.camera.path.FollowPathClip;
import com.director.timeline.model.camera.path.OrbitPathClip;
import com.director.timeline.model.entity.EntityActionClip;
import com.director.ui.timeline.commands.MoveCameraPathKeyframeCommand;
import net.minecraft.util.math.Vec3d;
import org.joml.Vector3f;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

class CameraAuditRegressionTest {

    @Test
    void manualBezierHandlesUseRelativeOffsetsAwayFromWorldOrigin() {
        var start = new CameraKeyframe("start", 0f);
        start.setPosition(new Vector3f(100f, 50f, -200f));
        start.setKeyType(CameraKeyframe.KeyType.MANUAL_BEZIER);
        start.setHandleMode(CameraKeyframe.HandleMode.FREE);
        start.setBezierOutHandle(new Vector3f(0f, 8f, 0f));

        var end = new CameraKeyframe("end", 1f);
        end.setPosition(new Vector3f(110f, 50f, -200f));
        end.setKeyType(CameraKeyframe.KeyType.MANUAL_BEZIER);
        end.setHandleMode(CameraKeyframe.HandleMode.ALIGNED);
        end.setBezierOutHandle(new Vector3f(0f, -8f, 0f));
        end.setBezierInHandle(new Vector3f(0f, 8f, 0f));

        var manager = new TimelineCameraPathManager();
        manager.setKeyframes(List.of(start, end));

        var mid = manager.sample(0.5f).orElseThrow();
        // Both C1.y = 58 and C2.y = 58 => B(0.5).y = 0.125*50 + 0.375*58 + 0.375*58 + 0.125*50 = 56
        assertEquals(56.0, mid.position().y, 1e-4);
        assertEquals(105.0, mid.position().x, 1e-4);
        assertEquals(-200.0, mid.position().z, 1e-4);
    }

    @Test
    void customPathClipOffsetTimeShiftsKeyframes() {
        var clip = new CustomPathClip("custom", 2f, 6f);
        var k0 = new CameraKeyframe("k0", 2f);
        var k1 = new CameraKeyframe("k1", 5f);
        clip.addKeyframe(k0);
        clip.addKeyframe(k1);

        clip.offsetTime(3f);

        assertEquals(5f, clip.getStartTime(), 1e-5f);
        assertEquals(9f, clip.getEndTime(), 1e-5f);
        assertEquals(5f, k0.getTime(), 1e-5f);
        assertEquals(8f, k1.getTime(), 1e-5f);
    }

    @Test
    void dollyAndCranePreserveAlignFlagAndPinnedStartPosition() {
        var dolly = new DollyPathClip("dolly", 0f, 4f);
        dolly.setAlignStartToCurrentPosition(true);
        dolly.onEnter(new CameraPathEnterContext(new Vec3d(10, 20, 30), 0f, 0f));
        var copiedDolly = (DollyPathClip) dolly.copy();
        assertTrue(copiedDolly.isAlignStartToCurrentPosition());

        dolly.setAlignStartToCurrentPosition(false);
        dolly.setDirectionMode(DollyPathClip.DirectionMode.FIXED_DIRECTION);
        dolly.setFixedDirection(new Vec3d(1, 0, 0));
        var sample = dolly.sample(0f);
        assertNotNull(sample);
        assertEquals(new Vec3d(10, 20, 30), sample.getPosition());

        var crane = new CranePathClip("crane", 0f, 4f);
        crane.setAlignStartToCurrentPosition(true);
        crane.onEnter(new CameraPathEnterContext(new Vec3d(1, 2, 3), 0f, 0f));
        var copiedCrane = (CranePathClip) crane.copy();
        assertTrue(copiedCrane.isAlignStartToCurrentPosition());
    }

    @Test
    void followPathClipCopyPreservesFollowActorMovementAndPutGuardsNull() {
        var follow = new FollowPathClip("follow", 0f, 4f);
        follow.setFollowActorMovement(true);
        assertDoesNotThrow(() -> follow.put(0.5f, null));
        var copy = follow.copy();
        assertTrue(copy.isFollowActorMovement());
    }

    @Test
    void orbitMultiTurnAndDisabledClipsDoNotCollapse() {
        var orbit = new OrbitPathClip("orbit", 0f, 4f, Vec3d.ZERO, 5f, 10f);
        orbit.setRadiusMode(OrbitPathClip.RadiusMode.ABSOLUTE);
        orbit.setHeightMode(OrbitPathClip.HeightMode.ABSOLUTE);
        orbit.setStartAngleMode(OrbitPathClip.StartAngleMode.CUSTOM);
        orbit.setStartAngle(0f);
        orbit.setEndAngle(720f);
        orbit.setClockwise(false);

        // At t=0.125 (0.5s), 2 full turns = 90 degrees -> z = +5
        var s = orbit.sample(0.5f);
        assertEquals(5.0, s.getPosition().z, 1e-4);

        // Disabled orbit should still sample along path, not collapse to t=1
        orbit.setEnabled(false);
        var disabledMid = orbit.sample(0.5f);
        assertEquals(5.0, disabledMid.getPosition().z, 1e-4);
    }

    @Test
    void predecessorAppliesActorFramingAndBridgesGapWithoutCrashing() {
        UUID actorId = UUID.randomUUID();
        var track = new TimelineTrack("cam", TrackType.CAMERA);

        var orbit = new OrbitPathClip("orbit", 0f, 2f, Vec3d.ZERO, 5f, 10f);
        orbit.setRadiusMode(OrbitPathClip.RadiusMode.ABSOLUTE);
        orbit.setHeightMode(OrbitPathClip.HeightMode.ABSOLUTE);
        orbit.setStartAngleMode(OrbitPathClip.StartAngleMode.CUSTOM);
        orbit.setStartAngle(0f);
        orbit.setEndAngle(90f);
        orbit.setClockwise(false);
        orbit.centerOnActor = true;
        orbit.setLookAtActorId(actorId);

        // Gap from 2s to 3s, then Crane from 3s to 5s aligned to held predecessor
        var crane = new CranePathClip("crane", 3f, 5f);
        crane.setHeightDelta(4f);
        crane.setAlignStartToCurrentPosition(true);

        track.addCameraPathClip(orbit);
        track.addCameraPathClip(crane);

        Vec3d actorPos = new Vec3d(100, 20, 200);
        var sampler = new CameraTrackSampler(() -> 70.0, (id, t) -> actorPos);
        sampler.setCameraTrack(track);
        sampler.setScheduledEntry(true, null);

        // Held across gap at 2.5s
        var gapSample = sampler.sample(2.5f).orElseThrow();
        assertEquals(actorPos.x, gapSample.position().x, 1e-4);
        assertEquals(actorPos.z + 5.0, gapSample.position().z, 1e-4);

        // Entering crane at 3.0s inherits actor-framed position from held predecessor
        var craneStart = sampler.sample(3.0f).orElseThrow();
        assertEquals(gapSample.position().x, craneStart.position().x, 1e-4);
        assertEquals(gapSample.position().y, craneStart.position().y, 1e-4);
        assertEquals(gapSample.position().z, craneStart.position().z, 1e-4);
    }

    @Test
    void nanAndBoundaryGuardsPreventCorruption() {
        var ctxUp = new CameraPathEnterContext(Vec3d.ZERO, new Vec3d(0, 10, 0));
        assertTrue(Float.isFinite(ctxUp.pitch));
        assertTrue(Float.isFinite(ctxUp.yaw));

        var fitZero = ViewportMath.computeFit(0, 0, 100, 0, 16f / 9f);
        assertTrue(Float.isFinite(fitZero.innerW) && Float.isFinite(fitZero.innerH));
        var fillZeroAspect = ViewportMath.computeFill(0, 0, 100, 100, 0f);
        assertTrue(Float.isFinite(fillZeroAspect.innerW) && Float.isFinite(fillZeroAspect.innerH));

        var profile = new CameraViewportProfile();
        profile.setLetterboxAlpha(Float.NaN);
        profile.setActionSafe(Float.NaN);
        assertTrue(Float.isFinite(profile.getLetterboxAlpha()));
        assertTrue(Float.isFinite(profile.getActionSafe()));

        var kf = new CameraKeyframe("kf", 0f);
        kf.setPosition(null);
        kf.setRotation(null);
        assertDoesNotThrow(kf::copy);
    }

    @Test
    void actorCameraShakeDoesNotDropActiveLongShakeWhenShorterNewerShakeExpires() {
        var model = new TimelineModel(new TimelineViewportState(), false);
        model.setSuppressPersistenceWrites(true);
        var track = new TimelineTrack("actor", TrackType.ACTOR);
        var payload = track.getOrCreateActorTrackPayload();

        var longShake = new EntityActionClip("long", 1.0f, 6.0f);
        longShake.setActionType(EntityActionClip.ActionType.CAMERA_SHAKE);
        longShake.setParams(Map.of("duration", 5.0f, "intensity", 5.0f, "frequency", 10.0f));

        var shortShake = new EntityActionClip("short", 1.5f, 1.7f);
        shortShake.setActionType(EntityActionClip.ActionType.CAMERA_SHAKE);
        shortShake.setParams(Map.of("duration", 0.2f, "intensity", 5.0f, "frequency", 10.0f));

        payload.addClip(longShake);
        payload.addClip(shortShake);
        model.addTrack(track);

        var base = new CameraSample(Vec3d.ZERO, 0f, 89f, 0f, 70f, 0.1f, 1000f, false, 10f, 2.8f);

        // At t = 2.025s, shortShake (1.5..1.7s) has expired, while longShake (1.0..6.0s) is still active
        var shaken = ActorCameraShakeSampler.sample(model, base, 2.025f);
        assertNotEquals(base.yaw(), shaken.yaw(), "Active long shake should not be cancelled by expired newer shake");
        assertTrue(shaken.pitch() >= -90f && shaken.pitch() <= 90f, "Shaken pitch must remain clamped to [-90, 90]");
    }

    @Test
    void moveCameraPathKeyframeUndoKeepsMovedTrueWhenUndoBlockedByCollision() {
        var model = new TimelineModel(new TimelineViewportState(), false);
        model.setSuppressPersistenceWrites(true);
        var clip = new CustomPathClip("c", 0f, 10f);
        var k1 = new CameraKeyframe("k1", 1f);
        clip.addKeyframe(k1);

        var cmd = new MoveCameraPathKeyframeCommand(model, clip, k1, 1f, 3f);
        cmd.execute();
        assertEquals(3f, k1.getTime(), 1e-5f);
        assertTrue(cmd.canUndo());

        // Block oldTime = 1f with another keyframe
        var blocker = new CameraKeyframe("blocker", 1f);
        clip.addKeyframe(blocker);

        cmd.undo();
        assertEquals(3f, k1.getTime(), 1e-5f);
        assertTrue(cmd.canUndo(), "canUndo should remain true when undo was rejected due to collision");

        clip.removeKeyframe(blocker.getId());
        cmd.undo();
        assertEquals(1f, k1.getTime(), 1e-5f);
        assertFalse(cmd.canUndo());
    }

    @Test
    void cameraParameterClampsAndSafeAreaDirectionalPushWork() {
        var kf = new CameraKeyframe("kf", 0f);
        kf.setFov(1f);
        assertEquals(5f, kf.getFov(), 1e-5f);
        kf.setFov(180f);
        assertEquals(170f, kf.getFov(), 1e-5f);
        kf.setFov(Float.NaN);
        assertEquals(170f, kf.getFov(), 1e-5f);
        kf.setTime(-5f);
        assertEquals(0f, kf.getTime(), 1e-5f);
        kf.setAperture(0f);
        assertTrue(kf.getAperture() > 0f);

        var profile = new CameraViewportProfile();
        profile.setActionSafe(0.90f);
        profile.setTitleSafe(0.80f);
        // Raising titleSafe past actionSafe pushes actionSafe up instead of swapping
        profile.setTitleSafe(0.95f);
        assertEquals(0.95f, profile.getTitleSafe(), 1e-5f);
        assertEquals(0.95f, profile.getActionSafe(), 1e-5f);

        // Lowering actionSafe below titleSafe pulls titleSafe down
        profile.setActionSafe(0.75f);
        assertEquals(0.75f, profile.getActionSafe(), 1e-5f);
        assertEquals(0.75f, profile.getTitleSafe(), 1e-5f);

        // Upper bounds on custom aspect and preview resolution
        profile.setCustomAspectW(999999);
        assertTrue(profile.getCustomAspectW() <= 1000);
        profile.setPreviewResolution(999999, 10);
        assertEquals(16384, profile.getPreviewWidth());
        assertEquals(64, profile.getPreviewHeight());

        var dolly = new DollyPathClip("d", 0f, 2f);
        dolly.setDistance(Float.NaN);
        assertTrue(Float.isFinite(dolly.getDistance()));
        dolly.setDistance(9999f);
        assertEquals(500f, dolly.getDistance(), 1e-5f);

        var orbit = new OrbitPathClip("o", 0f, 2f, Vec3d.ZERO, 5f, 10f);
        orbit.setHeight(Float.NaN);
        assertTrue(Float.isFinite(orbit.getHeight()));
    }
}
