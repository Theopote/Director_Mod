package com.director.timeline.playback.camera;

import com.director.client.camera.CameraDepthOfField;
import com.director.client.renderer.CameraHudOverlayRenderer;
import com.director.client.renderer.CameraPathRenderer;
import com.director.timeline.model.TimelineModel;
import com.director.timeline.model.TimelineTrack;
import com.director.timeline.model.TimelineViewportState;
import com.director.timeline.model.TrackType;
import com.director.timeline.model.camera.CameraKeyframe;
import com.director.timeline.model.camera.path.CustomPathClip;
import net.minecraft.util.math.Vec3d;
import java.util.List;
import com.director.ui.timeline.commands.AddPathClipCommand;
import com.director.ui.timeline.commands.MovePathClipCommand;
import com.director.ui.timeline.commands.ResizePathClipCommand;
import com.director.ui.timeline.commands.TimelineCommand;
import com.director.ui.timeline.commands.TimelineCommandBridge;
import com.director.ui.timeline.commands.TimelineCommandHistory;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Stage 1 camera boundary hardening tests:
 * Iris DoF guard, export-safe renderer guards, and same-track non-overlap enforcement.
 */
class Phase29CameraStage1BoundaryTest {

    private TimelineModel model;
    private TimelineCommandHistory history;
    private TimelineTrack cameraTrack;

    @BeforeEach
    void setUp() {
        model = new TimelineModel(new TimelineViewportState(), false);
        history = new TimelineCommandHistory();
        TimelineCommandBridge.bind(history);
        cameraTrack = new TimelineTrack("Camera 1", TrackType.CAMERA);
        model.addTrack(cameraTrack);
    }

    @AfterEach
    void tearDown() {
        TimelineCommandBridge.bind(null);
    }

    @Test
    void irisDoFGuardAndHudRendererAreSafeHeadless() {
        assertFalse(CameraDepthOfField.isBlockedByIrisShader(),
                "In headless/vanilla environment without Iris, DoF should not report blocked");
        assertDoesNotThrow(() -> CameraHudOverlayRenderer.render(null));
        assertDoesNotThrow(() -> CameraPathRenderer.getInstance().render(null, null, 0f, 0f));
    }

    @Test
    void sameTrackCameraPathsEnforceNonOverlapOnAddMoveResizeAndAllowAdjacency() {
        CustomPathClip clipA = new CustomPathClip("Shot A", 0f, 5f);
        CustomPathClip clipB = new CustomPathClip("Shot B", 5f, 10f);

        assertEquals(TimelineCommand.Result.APPLIED,
                TimelineCommandBridge.execute(new AddPathClipCommand(model, cameraTrack, clipA)));
        // Exact boundary adjacency [0,5) + [5,10) is allowed
        assertEquals(TimelineCommand.Result.APPLIED,
                TimelineCommandBridge.execute(new AddPathClipCommand(model, cameraTrack, clipB)));
        assertEquals(2, cameraTrack.getCameraPathClips().size());
        assertFalse(cameraTrack.hasCameraPathOverlap(0f, 5f, clipA));
        assertFalse(cameraTrack.hasCameraPathOverlap(5f, 10f, clipB));

        // Adding overlapping Shot C at [2,7) auto-resolves to non-overlapping slot
        CustomPathClip clipC = new CustomPathClip("Shot C", 2f, 7f);
        assertEquals(TimelineCommand.Result.APPLIED,
                TimelineCommandBridge.execute(new AddPathClipCommand(model, cameraTrack, clipC)));
        assertFalse(cameraTrack.hasCameraPathOverlap(clipC.getStartTime(), clipC.getEndTime(), clipC),
                "Newly added path clip must resolve to a non-overlapping range");

        // Moving clipB into clipA is rejected
        assertNotEquals(TimelineCommand.Result.APPLIED,
                TimelineCommandBridge.execute(new MovePathClipCommand(model, cameraTrack, clipB, 5f, 10f, 2f, 7f)));
        assertEquals(5f, clipB.getStartTime(), 1e-4f);

        // Resizing clipA past clipB's start is rejected
        assertNotEquals(TimelineCommand.Result.APPLIED,
                TimelineCommandBridge.execute(new ResizePathClipCommand(model, cameraTrack, clipA, 0f, 5f, 0f, 7f)));
        assertEquals(5f, clipA.getEndTime(), 1e-4f);

        // Disabling clipB then moving clipA into [5,10) means re-enabling clipB detects overlap
        clipB.setEnabled(false);
        assertTrue(cameraTrack.hasCameraPathOverlap(5f, 10f, clipA) == false);
        clipA.setEndTime(7f);
        assertTrue(cameraTrack.hasCameraPathOverlap(clipB.getStartTime(), clipB.getEndTime(), clipB),
                "Re-enabling a disabled clip that now overlaps clipA must be detected");
    }

    @Test
    void cameraFrustumGeometryMatchesFovAspectOrientationAndRoll() {
        var origin = new net.minecraft.util.math.Vec3d(0, 64, 0);
        // yaw=0 (South +Z), pitch=0 (level), roll=0 (upright), fov=90 -> halfH = depth = 1.0, aspect=16/9
        var fg = CameraPathRenderer.computeFrustumCorners(origin, 0f, 0f, 0f, 90f, 16f / 9f, 1.0);
        assertEquals(1.0, fg.topLeft().z, 1e-4);
        assertEquals(65.0, fg.topLeft().y, 1e-4);
        assertEquals(63.0, fg.bottomLeft().y, 1e-4);
        double width = fg.topLeft().distanceTo(fg.topRight());
        double height = fg.topLeft().distanceTo(fg.bottomLeft());
        assertEquals(16.0 / 9.0, width / height, 1e-4, "Frustum width/height must match aspect ratio");
        assertTrue(fg.topApex().y > fg.topLeft().y, "Top chevron apex must point above top edge when roll=0");

        // Wider FOV (120) must produce wider frustum than narrower FOV (50)
        var narrow = CameraPathRenderer.computeFrustumCorners(origin, 0f, 0f, 0f, 50f, 16f / 9f, 1.0);
        var wide = CameraPathRenderer.computeFrustumCorners(origin, 0f, 0f, 0f, 120f, 16f / 9f, 1.0);
        assertTrue(wide.topLeft().distanceTo(wide.topRight()) > narrow.topLeft().distanceTo(narrow.topRight()));

        // Roll=90 rotates the top edge vertically
        var rolled = CameraPathRenderer.computeFrustumCorners(origin, 0f, 0f, 90f, 90f, 1.0f, 1.0);
        assertEquals(0.0, Math.abs(rolled.topApex().y - 64.0), 1e-4, "90-degree roll tilts up-vector horizontal");
    }

    @Test
    void cameraPathClipTracksActorGroupCentroidAndSurvivesCopy() {
        var registry = new com.director.actor.ActorRegistry();
        com.director.actor.ActorRegistryManager.setRegistry(registry);
        try {
            var a1 = registry.createActor("Left", com.director.actor.ActorType.PLAYER);
            var a2 = registry.createActor("Right", com.director.actor.ActorType.PLAYER);
            var group = registry.createGroup("Squad");
            group.addActor(a1.getActorId());
            group.addActor(a2.getActorId());

            CustomPathClip clip = new CustomPathClip("GroupShot", 0f, 10f);
            var kf1 = new com.director.timeline.model.camera.CameraKeyframe("K1", 0f);
            kf1.setPosition(new org.joml.Vector3f(0f, 64f, 0f));
            kf1.setRotation(new org.joml.Vector3f(0f, 90f, 0f)); // initially looking West
            var kf2 = new com.director.timeline.model.camera.CameraKeyframe("K2", 10f);
            kf2.setPosition(new org.joml.Vector3f(0f, 64f, 0f));
            kf2.setRotation(new org.joml.Vector3f(0f, 90f, 0f));
            clip.addKeyframe(kf1);
            clip.addKeyframe(kf2);
            clip.setLookAtGroupId(group.getGroupId());
            assertNull(clip.getLookAtActorId());
            assertEquals(group.getGroupId(), clip.copy().getLookAtGroupId());

            cameraTrack.addCameraPathClip(clip);
            var positions = java.util.Map.of(
                    a1.getActorId(), new net.minecraft.util.math.Vec3d(-4.0, 64.0, 10.0),
                    a2.getActorId(), new net.minecraft.util.math.Vec3d(4.0, 64.0, 10.0)
            );
            var sampler = new CameraTrackSampler(() -> 70.0, (id, t) -> positions.get(id));
            sampler.setCameraTrack(cameraTrack);
            var sample = sampler.sample(5.0f).orElseThrow();
            // Centroid is (0, 64, 10), directly South (+Z) from (0, 64, 0) -> yaw=0, pitch=0
            assertEquals(0f, sample.yaw(), 0.2f, "Camera must aim at group 3D centroid");
            assertEquals(0f, sample.pitch(), 0.2f);
        } finally {
            com.director.actor.ActorRegistryManager.setRegistry(null);
        }
    }

    @Test
    void quickCameraCutHelperIsAtomicAndUndoableAcrossMultipleCameraTracks() {
        TimelineTrack cam2 = new TimelineTrack("Camera 2", TrackType.CAMERA);
        model.addTrack(cam2);

        com.director.ui.properties.adapters.CameraTrackPropertyAdapter.addCut(model, cameraTrack, 0f);
        com.director.ui.properties.adapters.CameraTrackPropertyAdapter.addCut(model, cam2, 5f);
        assertEquals(java.util.List.of(0f), cameraTrack.getCameraCutTimes());
        assertEquals(java.util.List.of(5f), cam2.getCameraCutTimes());

        assertTrue(history.undo());
        assertTrue(cam2.getCameraCutTimes().isEmpty());
        assertTrue(history.redo());
        assertEquals(java.util.List.of(5f), cam2.getCameraCutTimes());
    }

    @Test
    void recordedPathSimplifierReducesStraightAndLShapedTakesAndCommitsAtomically() {
        // 1. Straight 100-frame take along +X -> simplifies down to exactly 2 keyframes
        var straightFrames = new java.util.ArrayList<com.director.timeline.model.camera.path.RecordedPathClip.Frame>();
        for (int i = 0; i <= 100; i++) {
            float t = i * 0.05f;
            straightFrames.add(new com.director.timeline.model.camera.path.RecordedPathClip.Frame(
                    t, new net.minecraft.util.math.Vec3d(i * 0.2, 64.0, 0.0), 0f, 0f, 70f));
        }
        var straightTake = new com.director.timeline.model.camera.path.RecordedPathClip("Straight", 1f, straightFrames);
        var simplifiedStraight = RecordedPathClipSimplifier.simplify(straightTake, 0.15, 3.0, "StraightKF").orElseThrow();
        assertEquals(2, simplifiedStraight.getKeyframes().size(),
                "Straight recorded take should simplify to 2 endpoint keyframes");
        assertEquals(1f, simplifiedStraight.getStartTime(), 1e-4f);
        assertEquals(6f, simplifiedStraight.getEndTime(), 1e-4f);

        // 2. L-shaped 100-frame take (0..50 along +X, 50..100 along +Z) -> preserves corner while heavily reducing count
        var lFrames = new java.util.ArrayList<com.director.timeline.model.camera.path.RecordedPathClip.Frame>();
        for (int i = 0; i <= 100; i++) {
            float t = i * 0.05f;
            double x = i <= 50 ? i * 0.2 : 10.0;
            double z = i <= 50 ? 0.0 : (i - 50) * 0.2;
            lFrames.add(new com.director.timeline.model.camera.path.RecordedPathClip.Frame(
                    t, new net.minecraft.util.math.Vec3d(x, 64.0, z), 0f, 0f, 70f));
        }
        var lTake = new com.director.timeline.model.camera.path.RecordedPathClip("Corner", 0f, lFrames);
        var trackOpt = RecordedPathClipSimplifier.simplifyToTrack(cameraTrack, lTake, 0.15, 3.0, "CornerKF");
        assertTrue(trackOpt.isPresent());
        var simplifiedCorner = (CustomPathClip) trackOpt.get().getCameraPathClips().getFirst();
        assertTrue(simplifiedCorner.getKeyframes().size() >= 3 && simplifiedCorner.getKeyframes().size() <= 6,
                "L-shaped take must preserve corner and drop redundant collinear frames, got " + simplifiedCorner.getKeyframes().size());

        // Atomic AddTrackCommand Undo/Redo
        int tracksBefore = model.getAllTracks().size();
        TimelineCommandBridge.execute(new com.director.ui.timeline.commands.AddTrackCommand(model, trackOpt.get()));
        assertEquals(tracksBefore + 1, model.getAllTracks().size());
        assertTrue(history.undo());
        assertEquals(tracksBefore, model.getAllTracks().size());
        assertTrue(history.redo());
        assertEquals(tracksBefore + 1, model.getAllTracks().size());
    }

    @Test
    void stopPlaybackAtClipEndRetainsLastLiveCameraFrameInsteadOfSnappingBack() {
        var controller = TimelineCameraController.getInstance();
        controller.init(model);
        try {
            CustomPathClip clip = new CustomPathClip("OrbitLike", 0f, 5f);
            var k1 = new com.director.timeline.model.camera.CameraKeyframe("Start", 0f);
            k1.setPosition(new org.joml.Vector3f(0f, 68f, 0f));
            k1.setRotation(new org.joml.Vector3f(10f, 30f, 0f));
            var k2 = new com.director.timeline.model.camera.CameraKeyframe("End", 5f);
            k2.setPosition(new org.joml.Vector3f(10f, 72f, 15f));
            k2.setRotation(new org.joml.Vector3f(25f, 120f, 0f));
            clip.addKeyframe(k1);
            clip.addKeyframe(k2);
            cameraTrack.addCameraPathClip(clip);
            controller.setActiveCameraTrack(cameraTrack);

            // Play near the end of the clip so CameraRuntime holds the live timeline sample
            model.setPlaying(true);
            model.setCurrentTime(4.95f);
            controller.startPlayback();
            var liveBeforeStop = CameraRuntime.getInstance().getCurrentSample();
            assertTrue(CameraRuntime.getInstance().isTimelineOwner());
            assertTrue(liveBeforeStop.position().x > 9.0);

            // Stop right at the half-open right boundary (5.0s, where sample(5.0) is empty)
            model.setCurrentTime(5.0f);
            model.setPlaying(false);
            controller.stopPlayback();

            // Camera must stay at the stopped frame (NOT snap back to PLAYER owner)
            assertTrue(CameraRuntime.getInstance().isTimelineOwner(),
                    "Stopping at clip end must keep stopped camera frame instead of snapping back");
            assertEquals(10.0, CameraRuntime.getInstance().getCurrentSample().position().x, 1e-2,
                    "Stopped camera at clip end must hold exact deterministic clip-end position");
            assertDoesNotThrow(() -> CameraAccessor.handoffCameraToPlayer(null, liveBeforeStop));
        } finally {
            controller.onTimelineUiClosed();
            controller.init(null);
        }
    }

    @Test
    void allPathClipTypesSupportFovOverrideSamplingCopyAndFrustumUpdates() {
        var sampler = new CameraTrackSampler(() -> 70.0);

        // 1. OrbitPathClip
        var orbit = new com.director.timeline.model.camera.path.OrbitPathClip(
                "OrbitFOV", 0f, 4f, new Vec3d(0, 64, 0), 5f, 66f);
        orbit.setRadiusMode(com.director.timeline.model.camera.path.OrbitPathClip.RadiusMode.ABSOLUTE);
        orbit.setHeightMode(com.director.timeline.model.camera.path.OrbitPathClip.HeightMode.ABSOLUTE);
        orbit.setHeight(66f);
        orbit.setStartAngleMode(com.director.timeline.model.camera.path.OrbitPathClip.StartAngleMode.CUSTOM);
        orbit.setFovOverride(42.5f);
        assertEquals(42.5f, orbit.copy().getFovOverride(), 1e-4f);

        var orbitTrack = new TimelineTrack("OrbitCam", TrackType.CAMERA);
        orbitTrack.addCameraPathClip(orbit);
        var orbitSample = sampler.sampleSnapshot(orbitTrack, List.of(), 1.0f).orElseThrow();
        assertEquals(42.5f, orbitSample.fov(), 1e-4f);

        // 2. DollyPathClip
        var dolly = new com.director.timeline.model.camera.path.DollyPathClip("DollyFOV", 0f, 4f);
        dolly.setDistance(6f);
        dolly.setAlignStartToCurrentPosition(false);
        dolly.setStartPosition(new Vec3d(0, 64, 0));
        dolly.setDollyDirection(new Vec3d(0, 0, 1));
        dolly.setFovOverride(95f);
        assertEquals(95f, dolly.copy().getFovOverride(), 1e-4f);

        var dollyTrack = new TimelineTrack("DollyCam", TrackType.CAMERA);
        dollyTrack.addCameraPathClip(dolly);
        assertEquals(95f, sampler.sampleSnapshot(dollyTrack, List.of(), 1.0f).orElseThrow().fov(), 1e-4f);

        // 3. CranePathClip
        var crane = new com.director.timeline.model.camera.path.CranePathClip("CraneFOV", 0f, 4f);
        crane.setHeightDelta(4f);
        crane.setAlignStartToCurrentPosition(false);
        crane.setStartPosition(new Vec3d(0, 64, 0));
        crane.setFovOverride(55f);
        assertEquals(55f, crane.copy().getFovOverride(), 1e-4f);

        var craneTrack = new TimelineTrack("CraneCam", TrackType.CAMERA);
        craneTrack.addCameraPathClip(crane);
        assertEquals(55f, sampler.sampleSnapshot(craneTrack, List.of(), 1.0f).orElseThrow().fov(), 1e-4f);

        // 4. FollowPathClip
        var follow = new com.director.timeline.model.camera.path.FollowPathClip("FollowFOV", 0f, 4f);
        follow.fallback = new Vec3d(1, 65, 1);
        follow.setFovOverride(110f);
        assertEquals(110f, follow.copy().getFovOverride(), 1e-4f);

        var followTrack = new TimelineTrack("FollowCam", TrackType.CAMERA);
        followTrack.addCameraPathClip(follow);
        assertEquals(110f, sampler.sampleSnapshot(followTrack, List.of(), 1.0f).orElseThrow().fov(), 1e-4f);

        // 5. RecordedPathClip
        var rec = new com.director.timeline.model.camera.path.RecordedPathClip("RecFOV", 0f, List.of(
                new com.director.timeline.model.camera.path.RecordedPathClip.Frame(0f, new Vec3d(0, 64, 0), 0f, 0f, 70f),
                new com.director.timeline.model.camera.path.RecordedPathClip.Frame(2f, new Vec3d(4, 64, 0), 0f, 0f, 70f)));
        rec.setFovOverride(35f);
        assertEquals(35f, rec.copy().getFovOverride(), 1e-4f);

        var recTrack = new TimelineTrack("RecCam", TrackType.CAMERA);
        recTrack.addCameraPathClip(rec);
        assertEquals(35f, sampler.sampleSnapshot(recTrack, List.of(), 1.0f).orElseThrow().fov(), 1e-4f);

        // 6. CustomPathClip (override takes precedence over keyframe FOV, clearing restores keyframe FOV)
        var custom = new CustomPathClip("CustomFOV", 0f, 4f);
        var k0 = new CameraKeyframe("K0", 0f);
        k0.setPosition(new org.joml.Vector3f(0f, 64f, 0f));
        k0.setFov(70f);
        var k1 = new CameraKeyframe("K1", 4f);
        k1.setPosition(new org.joml.Vector3f(4f, 64f, 0f));
        k1.setFov(70f);
        custom.addKeyframe(k0);
        custom.addKeyframe(k1);
        custom.setFovOverride(120f);
        assertEquals(120f, custom.copy().getFovOverride(), 1e-4f);

        var customTrack = new TimelineTrack("CustomCam", TrackType.CAMERA);
        customTrack.addCameraPathClip(custom);
        assertEquals(120f, sampler.sampleSnapshot(customTrack, List.of(), 1.0f).orElseThrow().fov(), 1e-4f);
        custom.setFovOverride(null);
        assertEquals(70f, sampler.sampleSnapshot(customTrack, List.of(), 1.0f).orElseThrow().fov(), 1e-4f);

        // 7. Frustum geometry reflects FOV change immediately
        var narrowSample = sampler.sampleSnapshot(orbitTrack, List.of(), 1.0f).orElseThrow();
        var narrowFg = CameraPathRenderer.computeFrustumCorners(
                narrowSample.position(), narrowSample.yaw(), narrowSample.pitch(), narrowSample.roll(),
                narrowSample.fov(), 16f / 9f, 1.0);
        orbit.setFovOverride(115f);
        var wideSample = sampler.sampleSnapshot(orbitTrack, List.of(), 1.0f).orElseThrow();
        var wideFg = CameraPathRenderer.computeFrustumCorners(
                wideSample.position(), wideSample.yaw(), wideSample.pitch(), wideSample.roll(),
                wideSample.fov(), 16f / 9f, 1.0);
        assertTrue(wideFg.topRight().distanceTo(wideFg.topLeft()) > narrowFg.topRight().distanceTo(narrowFg.topLeft()) * 2.0,
                "Increasing clip FOV override must immediately widen the rendered 3D camera frustum");
    }
}
