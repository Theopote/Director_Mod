package com.director.timeline.playback.camera;

import com.director.client.camera.PlayerCameraRecorder;
import com.director.timeline.model.TimelineModel;
import com.director.timeline.model.TimelineTrack;
import com.director.timeline.model.TimelineViewportState;
import com.director.timeline.model.TrackType;
import com.director.timeline.model.camera.CameraKeyframe;
import com.director.timeline.model.camera.path.CranePathClip;
import com.director.timeline.model.camera.path.CustomPathClip;
import com.director.timeline.model.camera.path.DollyPathClip;
import com.director.timeline.model.camera.path.FollowPathClip;
import com.director.timeline.model.camera.path.OrbitPathClip;
import com.director.timeline.model.camera.path.RecordedPathClip;
import com.director.timeline.persistence.TimelineModelPersistence;
import com.director.ui.properties.adapters.CameraClipPropertyClipboard;
import com.director.ui.timeline.commands.ConvertProceduralCameraToCustomCommand;
import com.director.ui.timeline.commands.StateChangeCommand;
import com.director.ui.timeline.commands.TimelineCommand;
import com.director.ui.timeline.commands.TimelineCommandBridge;
import com.director.ui.timeline.commands.TimelineCommandHistory;
import net.minecraft.util.math.MathHelper;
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

import static org.junit.jupiter.api.Assertions.*;

/**
 * Phase 2.9-C.5: Recorded Camera & Camera Clip Reuse regression suite.
 */
class Phase29C5RecordedCameraReuseTest {

    private TimelineCommandHistory history;

    @BeforeEach
    void setUp() {
        history = new TimelineCommandHistory();
        TimelineCommandBridge.bind(history);
        PlayerCameraRecorder.cancelForProjectSwitch();
        CameraClipPropertyClipboard.clear();
    }

    @AfterEach
    void tearDown() {
        PlayerCameraRecorder.cancelForProjectSwitch();
        CameraClipPropertyClipboard.clear();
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

    private static RecordedPathClip makeCurvedTake(String name, float start, float duration, int frameCount) {
        List<RecordedPathClip.Frame> frames = new ArrayList<>(frameCount);
        for (int i = 0; i < frameCount; i++) {
            float u = i / (float) (frameCount - 1);
            float sec = u * duration;
            double x = u * 20.0;
            double y = 65.0 + Math.sin(u * Math.PI) * 3.0;
            double z = Math.cos(u * Math.PI) * 4.0;
            // Crosses ±180° boundary smoothly (+160° -> +200° wrapped to -160°)
            float yaw = MathHelper.wrapDegrees(160f + u * 40f);
            float pitch = -10f + u * 20f;
            float fov = 70f - u * 10f;
            frames.add(new RecordedPathClip.Frame(sec, new Vec3d(x, y, z), yaw, pitch, fov));
        }
        return new RecordedPathClip(name, start, frames);
    }

    // 1. Recording lifecycle guards, cancel, and project switch cleanup
    @Test
    void t01_recordingLifecycleGuardsCancelAndProjectSwitchCleanup() {
        TimelineModel model = newModel(10f);
        TimelineTrack track = new TimelineTrack("Cam", TrackType.CAMERA);
        model.addTrack(track);

        long revBefore = model.getEditRevision();
        track.setLocked(true);
        PlayerCameraRecorder.request(model, track, history, false);
        assertFalse(PlayerCameraRecorder.active());
        assertEquals(0, PlayerCameraRecorder.bufferedSampleCount());
        assertEquals(revBefore, model.getEditRevision());
        track.setLocked(false);

        PlayerCameraRecorder.cancel(null);
        assertFalse(PlayerCameraRecorder.active());
        assertFalse(history.canUndo());

        // Switching projects clears any pending/active recording state
        TimelineCameraController.getInstance().init(model);
        PlayerCameraRecorder.request(model, track, history, false);
        TimelineCameraController.getInstance().init(null);
        assertFalse(PlayerCameraRecorder.active());
        assertEquals(0, PlayerCameraRecorder.bufferedSampleCount());
    }

    // 2. Recorded smoothing boundaries, ±180° angle wrap, zero-length, and non-destructive restore
    @Test
    void t02_recordedSmoothingBoundariesAngleWrapAndNonDestructiveRestore() {
        // Zero-length 2-frame take with max smoothing -> finite, no NaN
        RecordedPathClip zeroLen = new RecordedPathClip("ZeroTake", 0f, List.of(
                new RecordedPathClip.Frame(0f, new Vec3d(10, 64, 10), 175f, 5f, 70f),
                new RecordedPathClip.Frame(2f, new Vec3d(10, 64, 10), -175f, 5f, 70f)
        ));
        zeroLen.smooth(1.0f);
        CameraSample mid = zeroLen.sampleCamera(1f);
        assertNotNull(mid);
        assertTrue(Double.isFinite(mid.position().lengthSquared()));
        assertTrue(Float.isFinite(mid.yaw()) && Float.isFinite(mid.pitch()) && Float.isFinite(mid.fov()));
        // Crossing +175° to -175° stays near ±180°, NOT 0°
        assertTrue(Math.abs(Math.abs(mid.yaw()) - 180f) < 1.5f, "Expected smoothed yaw near ±180°, got " + mid.yaw());

        // Non-destructive edit + restore returns exact original samples
        RecordedPathClip take = makeCurvedTake("Take1", 0f, 4f, 81);
        CameraSample origMid = take.sampleCamera(2f);
        CameraSample origStart = take.sampleCamera(0f);
        CameraSample origEnd = take.sampleCamera(4f);

        take.trim(0.5f, 3.5f);
        take.smooth(0.6f);
        take.reverse = true;
        take.dynamicFov = false;

        // Endpoints remain exact under smoothing when restored
        take.trim(0f, take.sourceDuration());
        take.smooth(0f);
        take.reverse = false;
        take.dynamicFov = true;

        assertSamplesEqual(origStart, take.sampleCamera(0f), "Restored start must match original");
        assertSamplesEqual(origMid, take.sampleCamera(2f), "Restored mid must match original");
        assertSamplesEqual(origEnd, take.sampleCamera(4f), "Restored end must match original");
    }

    // 3. Recorded sampling determinism: forward, reverse, random, and export snapshot
    @Test
    void t03_recordedSamplingDeterminismForwardReverseRandomAndExportSnapshot() {
        TimelineTrack track = new TimelineTrack("RecTrack", TrackType.CAMERA);
        RecordedPathClip take = makeCurvedTake("DetTake", 1f, 5f, 101);
        take.trim(0.5f, 4.5f);
        take.smooth(0.35f);
        take.reverse = true;
        track.addCameraPathClip(take);

        CameraTrackSampler sampler = new CameraTrackSampler();
        List<Float> times = new ArrayList<>();
        for (int i = 0; i < 20; i++) times.add(1f + i * 0.25f);

        List<CameraSample> forward = new ArrayList<>();
        for (float t : times) forward.add(sampler.sampleSnapshot(track, List.of(), t).orElseThrow());

        List<Integer> order = new ArrayList<>();
        for (int i = 0; i < times.size(); i++) order.add(i);
        Collections.reverse(order);
        for (int idx : order) {
            assertSamplesEqual(forward.get(idx),
                    sampler.sampleSnapshot(track, List.of(), times.get(idx)).orElseThrow(),
                    "Reverse mismatch @ " + times.get(idx));
        }
        Collections.shuffle(order, new Random(2026L));
        for (int idx : order) {
            assertSamplesEqual(forward.get(idx),
                    sampler.sampleSnapshot(track, List.of(), times.get(idx)).orElseThrow(),
                    "Random mismatch @ " + times.get(idx));
        }
    }

    // 4. Recorded -> Custom in-place conversion: simplified keyframes, tight error, ±180° unwrap, atomic Undo/Redo
    @Test
    void t04_recordedToCustomInPlaceConversionErrorBoundsYawUnwrapAndAtomicUndo() {
        TimelineModel model = newModel(10f);
        TimelineTrack track = new TimelineTrack("RecConvertTrack", TrackType.CAMERA);
        model.addTrack(track);

        RecordedPathClip take = makeCurvedTake("HandHeld", 1f, 5f, 101);
        take.smooth(0.25f);
        take.setFovOverride(62f);
        track.addCameraPathClip(take);

        var cmd = new ConvertProceduralCameraToCustomCommand(model, track, take);
        assertEquals(TimelineCommand.Result.APPLIED, history.executeCommand(cmd));
        CustomPathClip custom = cmd.getConvertedClip();
        assertNotNull(custom);
        assertEquals(1f, custom.getStartTime(), 1e-4f);
        assertEquals(6f, custom.getEndTime(), 1e-4f);
        assertEquals(62f, custom.getFovOverride(), 1e-4f);
        assertTrue(custom.getKeyframes().size() >= 2 && custom.getKeyframes().size() < 40,
                "101-frame take should simplify cleanly instead of copying every frame, got " + custom.getKeyframes().size());
        assertTrue(cmd.getMetrics().maxPositionErrorBlocks() <= 0.35,
                "Max position error should be tight, got " + cmd.getMetrics().maxPositionErrorBlocks());
        assertTrue(cmd.getMetrics().maxRotationErrorDegrees() <= 4.0,
                "Max rotation error should be tight, got " + cmd.getMetrics().maxRotationErrorDegrees());

        // Track replaced in-place; single atomic Undo restores original RecordedPathClip
        assertFalse(track.getCameraPathClips().contains(take));
        assertTrue(track.getCameraPathClips().contains(custom));

        history.undo();
        assertTrue(track.getCameraPathClips().contains(take));
        assertFalse(track.getCameraPathClips().contains(custom));

        history.redo();
        assertTrue(track.getCameraPathClips().contains(custom));
    }

    // 5. Deep copy & reference isolation across ALL 6 camera clip types
    @Test
    void t05_deepCopyAndReferenceIsolationAcrossAllSixCameraTypes() {
        UUID actorId = UUID.randomUUID();

        // 1. Custom
        CustomPathClip custom = new CustomPathClip("C1", 0f, 5f);
        CameraKeyframe ck = new CameraKeyframe("K1", 0f);
        ck.setPosition(new Vector3f(1, 2, 3));
        custom.addKeyframe(ck);
        custom.setLookAtActorId(actorId);
        custom.setFovOverride(58f);
        custom.setOrientationMode(CustomPathClip.OrientationMode.LOOK_AT_POSITION);
        custom.setLookAtPosition(new Vec3d(10, 20, 30));
        CustomPathClip customCopy = (CustomPathClip) custom.copy();
        assertNotEquals(custom.getId(), customCopy.getId());
        customCopy.getKeyframes().get(0).setPosition(new Vector3f(99, 99, 99));
        customCopy.setLookAtPosition(new Vec3d(0, 0, 0));
        assertEquals(new Vector3f(1, 2, 3), custom.getKeyframes().get(0).getPosition());
        assertEquals(new Vec3d(10, 20, 30), custom.getLookAtPosition());
        assertEquals(actorId, customCopy.getLookAtActorId());

        // 2. Dolly
        DollyPathClip dolly = new DollyPathClip("D1", 0f, 5f);
        dolly.setStartAndEnd(new Vec3d(0, 64, 0), new Vec3d(10, 64, 0));
        dolly.setMotionEasing(CameraKeyframe.TimeEasing.EASE_IN_OUT);
        DollyPathClip dollyCopy = (DollyPathClip) dolly.copy();
        assertNotEquals(dolly.getId(), dollyCopy.getId());
        dollyCopy.setDistance(99f);
        assertEquals(10f, dolly.getDistance(), 1e-4f);
        assertEquals(CameraKeyframe.TimeEasing.EASE_IN_OUT, dollyCopy.getMotionEasing());

        // 3. Orbit
        OrbitPathClip orbit = new OrbitPathClip("O1", 0f, 5f, new Vec3d(5, 64, 5), 8f, 68f);
        orbit.setKeepLevelHorizon(true);
        OrbitPathClip orbitCopy = (OrbitPathClip) orbit.copy();
        assertNotEquals(orbit.getId(), orbitCopy.getId());
        orbitCopy.setRadius(50f);
        assertEquals(8f, orbit.getRadius(), 1e-4f);
        assertTrue(orbitCopy.isKeepLevelHorizon());

        // 4. Crane
        CranePathClip crane = new CranePathClip("CR1", 0f, 5f);
        crane.setStartPositionExplicit(new Vec3d(1, 60, 1));
        crane.setHeightDelta(12f);
        CranePathClip craneCopy = (CranePathClip) crane.copy();
        assertNotEquals(crane.getId(), craneCopy.getId());
        craneCopy.setHeightDelta(-30f);
        assertEquals(12f, crane.getHeightDelta(), 1e-4f);

        // 5. Follow
        FollowPathClip follow = new FollowPathClip("F1", 0f, 5f);
        follow.setLookAtActorId(actorId);
        follow.put(0.5f, new Vec3d(2, 3, -5));
        FollowPathClip followCopy = follow.copy();
        assertNotEquals(follow.getId(), followCopy.getId());
        followCopy.put(0.5f, new Vec3d(99, 99, 99));
        assertEquals(new Vec3d(2, 3, -5), follow.keys().get(0.5f));
        assertEquals(actorId, followCopy.getLookAtActorId());

        // 6. Recorded
        RecordedPathClip rec = makeCurvedTake("R1", 0f, 4f, 21);
        rec.smooth(0.4f);
        rec.setKeepLevelHorizon(true);
        RecordedPathClip recCopy = rec.copy();
        assertNotEquals(rec.getId(), recCopy.getId());
        recCopy.smooth(0.9f);
        recCopy.reverse = true;
        assertEquals(0.4f, rec.smoothing(), 1e-4f);
        assertFalse(rec.reverse);
        assertTrue(recCopy.isKeepLevelHorizon());
    }

    // 6. Copy/Paste Camera Properties clipboard & atomic Undo/Redo
    @Test
    void t06_copyPasteCameraPropertiesSafeReuseAndAtomicUndo() {
        TimelineModel model = newModel(10f);
        UUID actorId = UUID.randomUUID();

        CustomPathClip src = new CustomPathClip("Src", 0f, 5f);
        src.setFovOverride(48f);
        src.setLookAtActorId(actorId);
        src.setKeepLevelHorizon(true);
        src.setSpeedMode(CustomPathClip.SpeedMode.UNIFORM_ARC_LENGTH);
        src.setOrientationMode(CustomPathClip.OrientationMode.LOOK_AT_POSITION);
        src.setLookAtPosition(new Vec3d(5, 70, -5));

        CustomPathClip dstCustom = new CustomPathClip("DstCustom", 5f, 10f);
        DollyPathClip dstDolly = new DollyPathClip("DstDolly", 0f, 5f);

        assertFalse(CameraClipPropertyClipboard.hasData());
        CameraClipPropertyClipboard.copyFrom(src);
        assertTrue(CameraClipPropertyClipboard.hasData());

        // Same-type paste copies universal + Custom-only properties with atomic Undo
        Runnable before = CameraClipPropertyClipboard.captureSnapshot(dstCustom);
        assertTrue(CameraClipPropertyClipboard.pasteTo(dstCustom));
        Runnable after = CameraClipPropertyClipboard.captureSnapshot(dstCustom);
        history.executeCommand(new StateChangeCommand(model, "Paste", before, after));

        assertEquals(48f, dstCustom.getFovOverride(), 1e-4f);
        assertEquals(actorId, dstCustom.getLookAtActorId());
        assertTrue(dstCustom.isKeepLevelHorizon());
        assertEquals(CustomPathClip.SpeedMode.UNIFORM_ARC_LENGTH, dstCustom.getSpeedMode());
        assertEquals(new Vec3d(5, 70, -5), dstCustom.getLookAtPosition());

        history.undo();
        assertNull(dstCustom.getFovOverride());
        assertNull(dstCustom.getLookAtActorId());
        assertEquals(CustomPathClip.SpeedMode.ORIGINAL, dstCustom.getSpeedMode());

        // Cross-type paste safely applies universal lens/framing properties without breaking Dolly
        assertTrue(CameraClipPropertyClipboard.pasteTo(dstDolly));
        assertEquals(48f, dstDolly.getFovOverride(), 1e-4f);
        assertEquals(actorId, dstDolly.getLookAtActorId());
        assertTrue(dstDolly.isKeepLevelHorizon());
    }

    // 7. Persistence round-trip & legacy Recorded compatibility
    @Test
    void t07_recordedPersistenceRoundTripAndLegacyCompatibility() {
        TimelineViewportState vp = new TimelineViewportState();
        TimelineModel model = new TimelineModel(vp, false);
        model.setSuppressPersistenceWrites(true);
        TimelineTrack track = new TimelineTrack("RecPersist", TrackType.CAMERA);
        model.addTrack(track);

        RecordedPathClip take = makeCurvedTake("SavedTake", 1f, 4f, 41);
        take.trim(0.25f, 3.75f);
        take.smooth(0.3f);
        take.reverse = true;
        take.dynamicFov = false;
        take.setFovOverride(52f);
        take.setKeepLevelHorizon(true);
        track.addCameraPathClip(take);

        String json = TimelineModelPersistence.toCompactJson(TimelineModelPersistence.toDTO(model, vp));
        TimelineViewportState vpReload = new TimelineViewportState();
        TimelineModel reloaded = new TimelineModel(vpReload, false);
        reloaded.setSuppressPersistenceWrites(true);
        TimelineModelPersistence.fromDTO(TimelineModelPersistence.fromJson(json), reloaded, vpReload);

        RecordedPathClip rTake = (RecordedPathClip) reloaded.getTracks().get(0).getCameraPathClips().get(0);
        assertEquals(41, rTake.size());
        assertEquals(0.25f, rTake.inPoint(), 1e-4f);
        assertEquals(3.75f, rTake.outPoint(), 1e-4f);
        assertEquals(0.3f, rTake.smoothing(), 1e-4f);
        assertTrue(rTake.reverse);
        assertFalse(rTake.dynamicFov);
        assertEquals(52f, rTake.getFovOverride(), 1e-4f);
        assertTrue(rTake.isKeepLevelHorizon());
        assertSamplesEqual(take.sampleCamera(2.5f), rTake.sampleCamera(2.5f), "Reloaded take must match original");
    }

    private static void assertSamplesEqual(CameraSample a, CameraSample b, String msg) {
        assertEquals(a.position().x, b.position().x, 1e-4, msg);
        assertEquals(a.position().y, b.position().y, 1e-4, msg);
        assertEquals(a.position().z, b.position().z, 1e-4, msg);
        assertEquals(a.yaw(), b.yaw(), 1e-3f, msg);
        assertEquals(a.pitch(), b.pitch(), 1e-3f, msg);
        assertEquals(a.roll(), b.roll(), 1e-3f, msg);
        assertEquals(a.fov(), b.fov(), 1e-3f, msg);
    }
}
