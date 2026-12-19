package com.director.timeline.playback.camera;
import com.director.timeline.model.*;
import com.director.timeline.model.camera.*;
import com.director.timeline.model.camera.path.*;
import com.director.timeline.playback.camera.*;
import net.minecraft.util.math.Vec3d;
import org.joml.Vector3f;
import org.junit.jupiter.api.Test;
import java.util.List;
import java.util.Objects;

import static org.junit.jupiter.api.Assertions.*;
class CameraSystemRegressionTest {
    @Test void boneAnchorsUseWorldPoseAndSmoothThePositionOnly() {
        var rig = com.director.actor.rig.skeleton.HumanoidRig.DEFINITION;
        var clip = new FollowPathClip("F", 0, 4);
        clip.setLookAtActorId(java.util.UUID.randomUUID());
        clip.positionBone = rig.bone(0).id();
        clip.aimBone = rig.bone(1).id();
        clip.setSmoothing(1);
        clip.offset = Vec3d.ZERO;
        java.util.function.BiFunction<java.util.UUID, Float, FollowPathClip.Target> actors = (id, t) -> {
            var transforms = new org.joml.Matrix4f[rig.boneCount()];
            for (int i = 0; i < transforms.length; i++) transforms[i] = new org.joml.Matrix4f().translation(t, i, 2);
            var world = com.director.actor.rig.skeleton.RigWorldPose.fromTransforms(rig, transforms);
            return new FollowPathClip.Target(Vec3d.ZERO, new Vec3d(0, 3, 0), 0, world, null);
        };
        var shot = clip.copy().sample(2, actors);
        assertEquals(2 - 1.0 / 3, shot.getPosition().x, 1e-5);
        assertEquals(new Vec3d(2, 1, 2), shot.getLookAt());
        clip.aimBone = "missing";
        assertEquals(new Vec3d(0, 3, 0), clip.sample(2, actors).getLookAt());
    }

    @Test void bakingKeepsSourceAndMatchesSampledPositionAndLens() {
        var source = new TimelineTrack("C", TrackType.CAMERA);
        var clip = new FollowPathClip("F", 2, 3);
        source.addCameraPathClip(clip);
        var key = key(2, 0);
        key.setFov(52);
        source.addAutomationKeyframe(key);
        assertTrue(FollowCameraBaker.bake(source, clip, 30, "B").isEmpty());
        clip.bindEntity(java.util.UUID.randomUUID());
        clip.record(0, new FollowPathClip.Target(Vec3d.ZERO, new Vec3d(0, 2, 0), 0));
        clip.record(1, new FollowPathClip.Target(new Vec3d(8, 0, 0), new Vec3d(8, 2, 0), 90));
        clip.setSmoothing(.25f);
        var baked = FollowCameraBaker.bake(source, clip, 60, "B").orElseThrow();
        assertSame(clip, source.findActivePathClip(2));
        var custom = assertInstanceOf(CustomPathClip.class, baked.findActivePathClip(2));
        assertEquals(61, custom.getKeyframes().size());
        var sample = custom.sampleCamera(2.5f);
        assertEquals(52, sample.fov(), 1e-4);
        assertEquals(0, clip.sample(2.5f).getPosition().distanceTo(sample.position()), 1e-4);
        assertEquals(-clip.sample(2.5f).getDirection().x,
                Math.sin(Math.toRadians(sample.yaw())) * Math.cos(Math.toRadians(sample.pitch())), 1e-4);
    }

    @Test void followSmoothingIsSeekIndependentAndAimUsesCurrentTime() {
        var clip = new FollowPathClip("F", 2, 8);
        var a = java.util.UUID.randomUUID();
        var b = java.util.UUID.randomUUID();
        clip.setLookAtActorId(a);
        clip.setAimActorId(b);
        clip.anchor = FollowPathClip.Anchor.FEET;
        clip.offset = Vec3d.ZERO;
        clip.setSmoothing(1);
        java.util.function.BiFunction<java.util.UUID, Float, FollowPathClip.Target> resolver = (id, t) -> {
            assertTrue(t >= 2 && t <= 8);
            var p = new Vec3d(t, 0, id.equals(b) ? 10 : 0);
            return new FollowPathClip.Target(p, p.add(0, 2, 0), t < 4 ? 179 : -179);
        };
        var first = clip.sample(4, resolver);
        assertEquals(4 - 1.0 / 3, first.getPosition().x, 1e-5);
        assertEquals(new Vec3d(4, 2, 10), first.getLookAt());
        clip.sample(7, resolver);
        assertEquals(2, clip.sample(2, resolver).getPosition().x);
        assertEquals(first.getPosition(), clip.copy().sample(4, resolver).getPosition());
        assertEquals(new Vec3d(4, 2, 0), clip.sample(4,
                (id, time) -> id.equals(b) ? null : resolver.apply(id, time)).getLookAt());
        clip.setSmoothing(Float.NaN);
        assertEquals(4, clip.sample(4, resolver).getPosition().x);
    }

    @Test void offsetEasingKeepsExactKeys() {
        var clip = new FollowPathClip("F", 0, 1);
        clip.put(0, Vec3d.ZERO);
        clip.put(1, new Vec3d(8, 0, 0));
        clip.easing = FollowPathClip.Easing.SMOOTH;
        assertEquals(1.25, clip.offsetAt(.25f).x);
        clip.easing = FollowPathClip.Easing.HOLD;
        assertEquals(0, clip.offsetAt(.999f).x);
        assertEquals(8, clip.offsetAt(1).x);
    }

    @Test void followKeyframesUseActorYawAndIndependentAim() {
        var clip = new FollowPathClip("F", 2, 6);
        clip.anchor = FollowPathClip.Anchor.FEET;
        var actor = new FollowPathClip.Target(new Vec3d(3, 2, 1), new Vec3d(3, 4, 1), 90);
        clip.put(0, new Vec3d(0, 1, -2));
        clip.put(1, new Vec3d(0, 3, -6));
        var shot = clip.evaluate(4, actor);
        assertEquals(0, shot.getPosition().distanceTo(new Vec3d(7, 4, 1)), 1e-5);
        assertEquals(actor.eyes(), shot.getLookAt());
        assertEquals(0, clip.relative(shot.getPosition(), actor).distanceTo(clip.offsetAt(.5f)), 1e-5);
        var copy = clip.copy();
        copy.local = false;
        copy.offsetTime(5);
        assertEquals(new Vec3d(3, 4, -3), copy.evaluate(9, actor).getPosition());
        copy.remove(0);
        assertEquals(2, clip.keys().size());
    }

    @Test void orbitSupportsMultipleTurnsSpeedAndMovingCenter() {
        var clip = new OrbitPathClip("O", 0, 8, new Vec3d(2, 3, 4), 5, 4);
        clip.setRadiusMode(OrbitPathClip.RadiusMode.ABSOLUTE);
        clip.setHeightMode(OrbitPathClip.HeightMode.ABSOLUTE);
        clip.setStartAngleMode(OrbitPathClip.StartAngleMode.CUSTOM);
        clip.setStartAngle(0);
        clip.setClockwise(false);
        clip.drive = OrbitPathClip.Drive.TURNS;
        clip.turns = 2;
        assertEquals(9, clip.sample(1).getPosition().z, 1e-5);
        clip.endRadius = 13f;
        clip.heightDelta = -8;
        assertEquals(10, clip.sample(1).getPosition().z, 1e-5);
        assertEquals(3, clip.sample(1).getPosition().y, 1e-5);
        clip.endRadius = null;
        clip.heightDelta = 0;
        clip.drive = OrbitPathClip.Drive.SPEED;
        clip.degreesPerSecond = 90;
        clip.centerOnActor = true;
        clip.setLookAtActorId(java.util.UUID.randomUUID());
        var track = new TimelineTrack("C", TrackType.CAMERA);
        track.addCameraPathClip(clip);
        var sampler = new CameraTrackSampler(() -> 70, (id, t) -> new Vec3d(t, 20, 30));
        var sample = sampler.sampleSnapshot(track, List.of(), 5).orElseThrow();
        assertEquals(0, sample.position().distanceTo(new Vec3d(5, 21, 35)), 1e-5);
    }

    @Test void followAndOrbitRoundTripAndSampleWithoutEntrySeed() {
        var follow = new FollowPathClip("F", 0, 5);
        follow.anchor = FollowPathClip.Anchor.FEET;
        follow.local = false;
        follow.fallback = new Vec3d(5, 6, 7);
        follow.put(.25f, new Vec3d(2, 3, 4));
        follow.bindEntity(java.util.UUID.randomUUID());
        follow.easing = FollowPathClip.Easing.SMOOTH;
        follow.positionBone = "root";
        follow.aimBone = "head";
        follow.setSmoothing(.35f);
        follow.setAimActorId(java.util.UUID.randomUUID());
        follow.record(0, new FollowPathClip.Target(Vec3d.ZERO, new Vec3d(0, 2, 0), 170));
        follow.record(1, new FollowPathClip.Target(new Vec3d(10, 0, 0), new Vec3d(10, 2, 0), -170));
        var orbit = new OrbitPathClip("O", 6, 10, Vec3d.ZERO, 3, 1);
        orbit.drive = OrbitPathClip.Drive.TURNS;
        orbit.turns = 2.5f;
        orbit.centerOnActor = true;
        var track = new TimelineTrack("C", TrackType.CAMERA);
        track.addCameraPathClip(follow);
        track.addCameraPathClip(orbit);
        var viewport = new TimelineViewportState();
        var gson = new com.google.gson.Gson();
        var dto = com.director.timeline.persistence.TimelineModelPersistence.toDTO(model(track), viewport);
        var restored = model();
        com.director.timeline.persistence.TimelineModelPersistence.fromDTO(
                gson.fromJson(gson.toJson(dto), dto.getClass()), restored, viewport);
        var loaded = restored.getTracks().get(0);
        var f = assertInstanceOf(FollowPathClip.class, loaded.findActivePathClip(2));
        assertEquals(follow.keys(), f.keys());
        assertFalse(f.local);
        assertEquals(follow.anchor, f.anchor);
        var o = assertInstanceOf(OrbitPathClip.class, loaded.findActivePathClip(7));
        assertEquals(orbit.drive, o.drive);
        assertEquals(orbit.turns, o.turns);
        assertTrue(o.centerOnActor);
        assertEquals(follow.positionBone, f.positionBone);
        assertEquals(follow.aimBone, f.aimBone);
        assertEquals(follow.motion(), f.motion());
        assertEquals(follow.aimActorId(), f.aimActorId());
        assertEquals(follow.smoothing(), f.smoothing());
        assertEquals(follow.easing, f.easing);
        f.setSmoothing(0);
        f.setAimActorId(null);
        assertEquals(180, f.targetAt(2.5f).yaw(), 1e-5);
        assertEquals(new Vec3d(7, 3, 4), new CameraTrackSampler(() -> 70)
                .sampleSnapshot(loaded, List.of(), 2.5f).orElseThrow().position());
        f.bindEntity(null);
        assertEquals(follow.fallback, new CameraTrackSampler(() -> 70)
                .sampleSnapshot(loaded, List.of(), 2).orElseThrow().position());
    }

    private RecordedPathClip take() {
        return new RecordedPathClip("REC", 2, List.of(
                new RecordedPathClip.Frame(0, Vec3d.ZERO, 179, 0, 70),
                new RecordedPathClip.Frame(.25f, new Vec3d(1, 2, 0), -179, 10, 80),
                new RecordedPathClip.Frame(1, new Vec3d(4, 0, 0), -100, 20, 90)));
    }

    @Test void recordedPlayerViewInterpolatesAcrossYawSeamAndPreservesFov() {
        var clip = take();
        var track = new TimelineTrack("Take", TrackType.CAMERA);
        track.addCameraPathClip(clip);
        var sampler = new CameraTrackSampler(() -> 55);
        sampler.setCameraTrack(track);
        sampler.setScheduledEntry(true, null);
        var shot = sampler.sample(2.125f).orElseThrow();
        assertEquals(180, Math.abs(shot.yaw()), 1e-5);
        assertEquals(75, shot.fov());
        assertEquals(5, shot.pitch());
        assertEquals(new Vec3d(.5, 1, 0), shot.position());
        sampler.sample(2.9f);
        assertEquals(shot, sampler.sampleSnapshot(track, List.of(), 2.125f).orElseThrow());
        assertEquals(shot, sampler.sample(2.125f).orElseThrow());
        var baked = FollowCameraBaker.bake(track, clip, 60, "B").orElseThrow();
        var custom = assertInstanceOf(CustomPathClip.class, baked.findActivePathClip(2.25f));
        assertEquals(80, custom.sampleCamera(2.25f).fov(), .001);
        assertEquals(new Vec3d(1, 2, 0), custom.sampleCamera(2.25f).position());
    }

    @Test void recordedEditsRoundTripWithoutChangingSource() {
        var clip = take();
        var source = clip.encode();
        clip.reverse = true;
        clip.dynamicFov = false;
        clip.trim(.25f, 1);
        clip.smooth(.4f);
        clip.setEndTime(5);
        assertEquals(4, clip.sampleCamera(2).position().x);
        assertEquals(80, clip.sampleCamera(2).fov());
        assertEquals(1, clip.sampleCamera(5).position().x);
        var track = new TimelineTrack("Take", TrackType.CAMERA);
        track.addCameraPathClip(clip);
        var viewport = new TimelineViewportState();
        var gson = new com.google.gson.Gson();
        var dto = com.director.timeline.persistence.TimelineModelPersistence.toDTO(model(track), viewport);
        var restored = model();
        com.director.timeline.persistence.TimelineModelPersistence.fromDTO(
                gson.fromJson(gson.toJson(dto), dto.getClass()), restored, viewport);
        var loaded = assertInstanceOf(RecordedPathClip.class, restored.getTracks().getFirst().findActivePathClip(3));
        assertEquals(source, loaded.encode());
        assertEquals(clip.sampleCamera(3.1f), loaded.copy().sampleCamera(3.1f));
        assertThrows(IllegalArgumentException.class, () -> RecordedPathClip.decode("bad", 0, "AAAA"));
    }

    private CameraKeyframe key(float t, float x) {
        var k = new CameraKeyframe("k", t);
        k.setPosition(new Vector3f(x, 0, 0));
        k.setSegmentType(CameraKeyframe.SegmentPathType.LINEAR);
        return k;
    }
    @Test void manualBezierHandlesApplyAtEitherEndOfDefaultSegment() {
        var start = key(0, 0);
        start.setSegmentType(CameraKeyframe.SegmentPathType.DEFAULT);
        var end = key(1, 10);
        var manager = new TimelineCameraPathManager();
        manager.setKeyframes(List.of(start, end));

        start.setKeyType(CameraKeyframe.KeyType.MANUAL_BEZIER);
        start.setHandleMode(CameraKeyframe.HandleMode.FREE);
        start.setBezierOutHandle(new Vector3f(0, 8, 0));
        assertEquals(3, manager.sample(.5f).orElseThrow().position().y, 1e-6);
        assertEquals(1, manager.getBezierSegmentsForDebug().size());

        start.setKeyType(CameraKeyframe.KeyType.STANDARD);
        end.setKeyType(CameraKeyframe.KeyType.MANUAL_BEZIER);
        end.setHandleMode(CameraKeyframe.HandleMode.FREE);
        end.setBezierInHandle(new Vector3f(0, 8, 0));
        assertEquals(3, manager.sample(.5f).orElseThrow().position().y, 1e-6);

        start.setSegmentType(CameraKeyframe.SegmentPathType.LINEAR);
        assertEquals(0, manager.sample(.5f).orElseThrow().position().y, 1e-6);
        assertTrue(manager.getBezierSegmentsForDebug().isEmpty());
    }

    @Test void viewportProfilesRoundTripAndLegacyTracksKeepDefaults() {
        var portrait = new TimelineTrack("Portrait", TrackType.CAMERA);
        var profile = portrait.getCameraViewportProfile();
        profile.setAspectMode(CameraViewportProfile.AspectRatioMode.RATIO_9_16);
        profile.setPreviewResolution(1080, 1920);
        profile.setShowRuleOfThirds(true);
        profile.setShowSafeAreas(false);
        profile.setLetterboxAlpha(.4f);
        profile.setActionSafe(.8f);
        profile.setTitleSafe(.7f);

        var custom = new TimelineTrack("Custom", TrackType.CAMERA);
        var customProfile = custom.getCameraViewportProfile();
        customProfile.setAspectMode(CameraViewportProfile.AspectRatioMode.CUSTOM);
        customProfile.setCustomAspectW(5);
        customProfile.setCustomAspectH(4);
        customProfile.setPreviewScalePolicy(CameraViewportProfile.PreviewScalePolicy.FILL);
        custom.setCameraDefaultInterpolation(CameraKeyframe.SegmentPathType.STEP);

        var viewport = new TimelineViewportState();
        var persistence = new com.google.gson.Gson();
        var dto = com.director.timeline.persistence.TimelineModelPersistence.toDTO(
                model(portrait, custom, new TimelineTrack("Legacy", TrackType.CAMERA)), viewport);
        dto.tracks.get(2).cameraViewport = null;
        dto.tracks.get(2).cameraDefaultInterpolation = null;
        var decoded = persistence.fromJson(persistence.toJson(dto), dto.getClass());
        var restored = model();
        com.director.timeline.persistence.TimelineModelPersistence.fromDTO(decoded, restored, viewport);
        assertEquals(profile, restored.getTracks().get(0).getCameraViewportProfile());
        assertEquals(customProfile, restored.getTracks().get(1).getCameraViewportProfile());
        assertEquals(new CameraViewportProfile(), restored.getTracks().get(2).getCameraViewportProfile());
        assertEquals(CameraKeyframe.SegmentPathType.STEP, restored.getTracks().get(1).getCameraDefaultInterpolation());
        assertEquals(CameraKeyframe.SegmentPathType.CATMULL_ROM,
                restored.getTracks().get(2).getCameraDefaultInterpolation());
    }

    @Test void restartingRelativeDollyUsesFreshEntryPosition() {
        var runtime = CameraRuntime.getInstance();
        var previous = runtime.getCurrentSample();
        runtime.reset();
        try {
            var track = new TimelineTrack("Relative", TrackType.CAMERA);
            track.addCameraPathClip(new DollyPathClip("Dolly", 0, 2));
            var sampler = new CameraTrackSampler();
            sampler.setCameraTrack(track);

            runtime.updateCurrentSample(CameraSample.EMPTY);
            assertEquals(0, sampler.sample(0).orElseThrow().position().x);
            sampler.onStop();

            var playerView = new TimelineCameraPathManager();
            playerView.setKeyframes(List.of(key(0, 30)));
            runtime.updateCurrentSample(playerView.sample(0).orElseThrow());
            assertEquals(30, sampler.sample(0).orElseThrow().position().x);
        } finally {
            runtime.updateCurrentSample(previous);
        }
    }

    @Test void trackInterpolationAppliesToDefaultSegmentsInClipsAndTrackKeys() {
        var track = new TimelineTrack("Camera", TrackType.CAMERA);
        track.setCameraDefaultInterpolation(CameraKeyframe.SegmentPathType.STEP);
        var start = key(0, 0);
        start.setSegmentType(CameraKeyframe.SegmentPathType.DEFAULT);
        var end = key(1, 100);
        var sampler = new CameraTrackSampler();
        sampler.setCameraTrack(track);
        sampler.setKeyframes(List.of(start, end));
        assertEquals(0, sampler.sample(.5f).orElseThrow().position().x);

        var clip = new CustomPathClip("Shot", 0, 2);
        clip.addKeyframe(start);
        clip.addKeyframe(end);
        track.addCameraPathClip(clip);
        assertEquals(0, sampler.sample(.5f).orElseThrow().position().x);
        assertEquals(0, sampler.sampleSnapshot(track, List.of(), .5f).orElseThrow().position().x);

        start.setSegmentType(CameraKeyframe.SegmentPathType.LINEAR);
        assertEquals(50, sampler.sample(.5f).orElseThrow().position().x);
        assertEquals(50, sampler.sampleSnapshot(track, List.of(), .5f).orElseThrow().position().x);
    }

    @Test void stepReachesNextPositionAtExactKey() {
        var a=key(0,0); a.setSegmentType(CameraKeyframe.SegmentPathType.STEP);
        var b=key(1,100);
        var manager=new TimelineCameraPathManager(); manager.setKeyframes(List.of(a,b));
        assertEquals(100,manager.sample(1).orElseThrow().position().x);
        assertEquals(100,manager.sample(1.001f).orElseThrow().position().x);
    }
    @Test void bezierRotationEasesAlongShortestArcWithoutChangingPosition() {
        var start = key(0, 0);
        var end = key(1, 10);
        start.setRotation(new Vector3f(0, 170, 0));
        end.setRotation(new Vector3f(0, -170, 0));
        var manager = new TimelineCameraPathManager();
        manager.setKeyframes(List.of(start, end));

        assertEquals(175, manager.sample(.25f).orElseThrow().yaw(), 1e-4);
        start.setRotationInterpolation(CameraKeyframe.RotationInterpolation.BEZIER);
        assertEquals(173.125, manager.sample(.25f).orElseThrow().yaw(), 1e-4);
        assertEquals(-173.125, manager.sample(.75f).orElseThrow().yaw(), 1e-4);
        assertEquals(2.5, manager.sample(.25f).orElseThrow().position().x, 1e-6);
        assertEquals(-170, manager.sample(1).orElseThrow().yaw(), 1e-4);
    }

    @Test void catmullRomRotationUsesNeighborsWithLinearPositionInterpolation() {
        var before = key(0, 0);
        var start = key(1, 10);
        var end = key(2, 20);
        var after = key(3, 30);
        end.setRotation(new Vector3f(0, 60, 0));
        after.setRotation(new Vector3f(0, 60, 0));
        var manager = new TimelineCameraPathManager();
        manager.setKeyframes(List.of(before, start, end, after));

        assertEquals(15, manager.sample(1.25f).orElseThrow().yaw(), 1e-4);
        start.setRotationInterpolation(CameraKeyframe.RotationInterpolation.CATMULL_ROM);
        var curved = manager.sample(1.25f).orElseThrow();
        assertEquals(12.1875, curved.yaw(), 1e-4);
        assertEquals(12.5, curved.position().x, 1e-6);
        assertEquals(60, manager.sample(2).orElseThrow().yaw(), 1e-4);
    }

    @Test void rotationStepReachesNextRotationAtExactKey() {
        var a=key(0,0); a.setRotationInterpolation(CameraKeyframe.RotationInterpolation.STEP);
        var b=key(1,100); b.setRotation(new Vector3f(0,90,0));
        var manager=new TimelineCameraPathManager(); manager.setKeyframes(List.of(a,b));
        assertEquals(90,manager.sample(1).orElseThrow().yaw());
        assertEquals(90,manager.sample(1.001f).orElseThrow().yaw());
    }
    @Test void moveAndResizeRejectOverlapAndAllowTouchingBoundary() {
        var track = new TimelineTrack("Camera", TrackType.CAMERA);
        var clip = new CustomPathClip("First", 0, 1);
        clip.addKeyframe(key(.5f, 10));
        track.addCameraPathClip(clip);
        track.addCameraPathClip(new CustomPathClip("Second", 2, 3));
        var model = model(track);
        var move = new com.director.ui.timeline.commands.MovePathClipCommand(model, track, clip, 0, 1, 1.5f, 2.5f);
        var resize = new com.director.ui.timeline.commands.ResizePathClipCommand(model, track, clip, 0, 1, 0, 2.5f);
        var rejected = com.director.ui.timeline.commands.TimelineCommand.Result.REJECTED;
        assertEquals(rejected, move.executeResult());
        assertEquals(rejected, resize.executeResult());
        assertEquals(1, clip.getEndTime());
        assertEquals(.5f, clip.getKeyframes().getFirst().getStartTime());

        var adjoining = new com.director.ui.timeline.commands.ResizePathClipCommand(model, track, clip, 0, 1, 0, 2);
        adjoining.executeResult();
        assertEquals(2, clip.getEndTime());
        assertEquals(1, clip.getKeyframes().getFirst().getStartTime());
        adjoining.undoResult();
        assertEquals(1, clip.getEndTime());
        assertEquals(.5f, clip.getKeyframes().getFirst().getStartTime());
    }

    @Test void actorAimUsesTimelineTimeAndPreservesPositionThroughSnapshotAndPersistence() {
        var id = java.util.UUID.randomUUID();
        var track = new TimelineTrack("Camera", TrackType.CAMERA);
        var clip = new CustomPathClip("Shot", 0, 3);
        var frame = key(0, 0);
        frame.setRotation(new Vector3f(0, 15, 6));
        clip.addKeyframe(frame);
        clip.setLookAtActorId(id);
        track.addCameraPathClip(clip);
        assertEquals(id, clip.copy().getLookAtActorId());

        var viewport = new TimelineViewportState();
        var dto = com.director.timeline.persistence.TimelineModelPersistence.toDTO(model(track), viewport);
        var restored = model();
        com.director.timeline.persistence.TimelineModelPersistence.fromDTO(dto, restored, viewport);
        var restoredTrack = restored.getTracks().getFirst();
        assertEquals(id, restoredTrack.getCameraPathClips().getFirst().getLookAtActorId());

        var sampler = new CameraTrackSampler(() -> 70, (actorId, time) -> {
            assertEquals(id, actorId);
            return time < 2 ? new Vec3d(time, 1, 1) : null;
        });
        sampler.setCameraTrack(restoredTrack);
        var aimed = sampler.sample(1).orElseThrow();
        assertEquals(-45, aimed.yaw(), 1e-4);
        assertEquals(-35.26439, aimed.pitch(), 1e-4);
        assertEquals(6, aimed.roll());
        assertEquals(Vec3d.ZERO, aimed.position());
        assertEquals(aimed, sampler.sampleSnapshot(restoredTrack, List.of(), 1).orElseThrow());
        assertEquals(15, sampler.sample(2).orElseThrow().yaw());
    }

    @Test void actorFollowAddsDisplacementFromShotStartWhenSeeking() {
        var track = new TimelineTrack("Camera", TrackType.CAMERA);
        var clip = new CustomPathClip("Shot", 1, 4);
        clip.addKeyframe(key(1, 10));
        clip.addKeyframe(key(3, 14));
        clip.setLookAtActorId(java.util.UUID.randomUUID());
        clip.setFollowActorMovement(true);
        track.addCameraPathClip(clip);
        assertTrue(clip.copy().isFollowActorMovement());

        var viewport = new TimelineViewportState();
        var dto = com.director.timeline.persistence.TimelineModelPersistence.toDTO(model(track), viewport);
        var restored = model();
        com.director.timeline.persistence.TimelineModelPersistence.fromDTO(dto, restored, viewport);
        var loadedTrack = restored.getTracks().getFirst();
        assertTrue(loadedTrack.getCameraPathClips().getFirst().isFollowActorMovement());

        var sampler = new CameraTrackSampler(() -> 70, (actor, time) -> new Vec3d(3 * time, time, 5));
        sampler.setCameraTrack(loadedTrack);
        var at = sampler.sample(3).orElseThrow();
        assertEquals(new Vec3d(20, 2, 0), at.position());
        assertEquals(at, sampler.sampleSnapshot(loadedTrack, List.of(), 3).orElseThrow());
        assertEquals(new Vec3d(10, 0, 0), sampler.sample(1).orElseThrow().position());
        assertEquals(at, sampler.sample(3).orElseThrow());

        var withoutAnchor = new CameraTrackSampler(() -> 70, (actor, time) ->
                time == 1 ? null : new Vec3d(3 * time, time, 5));
        withoutAnchor.setCameraTrack(loadedTrack);
        assertEquals(new Vec3d(14, 0, 0), withoutAnchor.sample(3).orElseThrow().position());
    }

    @Test void relativeCutsUsePreviousProgramShotInsteadOfRuntimeCamera() {
        var first = shot("A", 10);
        var second = new TimelineTrack("B", TrackType.CAMERA);
        var dolly = new DollyPathClip("Relative", 2, 4);
        dolly.setDistance(10);
        second.addCameraPathClip(dolly);
        second.setCameraCutTimes(List.of(2f));
        var third = new TimelineTrack("C", TrackType.CAMERA);
        var crane = new CranePathClip("Relative", 4, 6);
        crane.setHeightDelta(8);
        third.addCameraPathClip(crane);
        third.setCameraCutTimes(List.of(4f));
        var model = model(first, second, third);
        var controller = TimelineCameraController.getInstance();
        controller.init(model);
        controller.setActiveCameraTrack(first);

        var historic = controller.sampleSnapshot(5).orElseThrow();
        assertEquals(10, historic.position().x, 1e-5);
        assertEquals(4, historic.position().y, 1e-5);
        assertEquals(10, historic.position().z, 1e-5);

        controller.applySampleForExport(5);
        assertEquals(historic, controller.getCurrentSample());
        controller.applySampleForExport(1);
        controller.applySampleForExport(3);
        controller.applySampleForExport(5);
        assertEquals(historic, controller.getCurrentSample());

        model.setCurrentTime(5);
        model.setPlaying(true);
        try {
            controller.updateOwnerAndSample();
            assertEquals(historic, controller.getCurrentSample());
        } finally {
            model.setPlaying(false);
        }
    }

    @Test void cameraCutsRoundTripAndResolveForPlaybackExportAndHistoricalQueries() {
        var first = shot("A", 10);
        var second = shot("B", 20);
        second.setCameraCutTimes(List.of(2f));
        first.setCameraCutTimes(List.of(4f));

        var viewport = new TimelineViewportState();
        var dto = com.director.timeline.persistence.TimelineModelPersistence.toDTO(model(first, second), viewport);
        var restored = model();
        com.director.timeline.persistence.TimelineModelPersistence.fromDTO(dto, restored, viewport);
        var controller = TimelineCameraController.getInstance();
        controller.init(restored);
        var selected = restored.getTracks().getFirst();
        controller.setActiveCameraTrack(selected);
        try {
            assertEquals(10, controller.sampleSnapshot(1).orElseThrow().position().x);
            assertEquals(20, controller.sampleSnapshot(2).orElseThrow().position().x);
            assertEquals(10, controller.sampleSnapshot(4).orElseThrow().position().x);
            controller.applySampleForExport(2);
            assertEquals(20, controller.getCurrentSample().position().x);

            restored.setCurrentTime(4);
            restored.setPlaying(true);
            controller.updateOwnerAndSample();
            assertEquals(10, controller.getCurrentSample().position().x);
            restored.setCurrentTime(2);
            controller.updateOwnerAndSample();
            assertEquals(20, controller.getCurrentSample().position().x);
            assertSame(selected, controller.getActiveCameraTrack());
        } finally {
            restored.setPlaying(false);
            controller.init(null);
        }
    }

    @Test void adjoiningClipsChooseNextAtCut() {
        var track=new TimelineTrack("camera",TrackType.CAMERA);
        var a=new CustomPathClip("a",0,1); a.addKeyframe(key(0,0));
        var b=new CustomPathClip("b",1,2); b.addKeyframe(key(1,100));
        track.addCameraPathClip(a); track.addCameraPathClip(b);
        var sampler=new CameraTrackSampler(); sampler.setCameraTrack(track);
        assertEquals(100,sampler.sample(1).orElseThrow().position().x);
        assertEquals(100,sampler.sample(1.001f).orElseThrow().position().x);
    }
    private CameraTrackSampler dollyChain() {
        var track=new TimelineTrack("camera",TrackType.CAMERA);
        for(int i=0;i<3;i++) {
            var clip=new DollyPathClip("d"+i,i,i+1);
            clip.setDistance(10); clip.setStartPosition(Vec3d.ZERO); clip.setDollyDirection(new Vec3d(0,0,1));
            track.addCameraPathClip(clip);
        }
        var sampler=new CameraTrackSampler(); sampler.setCameraTrack(track); sampler.setKeyframes(List.of(key(0,0)));
        return sampler;
    }
    @Test void dollyChainIsIndependentOfSamplingHistory() {
        var sequential=dollyChain(); sequential.sample(.5f); sequential.sample(1.5f);
        double played=sequential.sample(2.5f).orElseThrow().position().z;
        double jumped=dollyChain().sample(2.5f).orElseThrow().position().z;
        assertEquals(25, played, 1e-5);
        assertEquals(played,jumped,1e-5);
    }
    @Test void disabledAndOutOfRangeClipsDoNotSample() {
        var track=new TimelineTrack("camera",TrackType.CAMERA);
        var clip=new CustomPathClip("a",1,2); clip.addKeyframe(key(1,100));
        track.addCameraPathClip(clip);
        var sampler=new CameraTrackSampler(); sampler.setCameraTrack(track);
        assertTrue(track.hasCameraPathClips()); assertTrue(sampler.sample(0).isEmpty());
        clip.setEnabled(false);
        assertTrue(track.hasCameraPathClips()); assertTrue(sampler.sample(1.5f).isEmpty());
    }

    private TimelineModel model(TimelineTrack... tracks) {
        var model=new TimelineModel(new TimelineViewportState()); model.setSuppressPersistenceWrites(true);
        for(var track:tracks) model.addTrack(track);
        return model;
    }
    private TimelineTrack shot(String name, float x) {
        var track=new TimelineTrack(name,TrackType.CAMERA);
        var clip=new CustomPathClip(name,0,5); clip.addKeyframe(key(0,x));
        track.addCameraPathClip(clip); return track;
    }
    @org.junit.jupiter.api.AfterEach void clearControllerFixtures() throws Exception {
        CameraRuntime.getInstance().reset();
        CameraRuntime.getInstance().updateCurrentSample(CameraSample.EMPTY);
        TimelineCameraController.getInstance().init(null);
        com.director.client.camera.CameraRenderOverride.clear();
    }
    @Test void switchingTracksResamplesStaticPreview() throws Exception {
        var a=shot("A",0); var b=shot("B",100);
        var controller=TimelineCameraController.getInstance(); controller.init(model(a,b));
        var first=a.getCameraPathClips().getFirst();
        var old=((CustomPathClip)first).sampleCamera(1);
        controller.previewAt(1);
        controller.setActiveCameraTrack(b); controller.updateOwnerAndSample();
        assertEquals(b,controller.getActiveCameraTrack());
        assertEquals(100,controller.getCurrentSample().position().x);
    }
    @Test void boundedGapHoldsPreviousEndpointWhenSeekingAndExporting() {
        var track = new TimelineTrack("Camera", TrackType.CAMERA);
        var first = new CustomPathClip("First", 1, 2);
        first.addKeyframe(key(1, 10));
        first.addKeyframe(key(2, 20));
        var next = new CustomPathClip("Next", 3, 4);
        next.addKeyframe(key(3, 30));
        track.addCameraPathClip(first);
        track.addCameraPathClip(next);
        var sampler = new CameraTrackSampler();
        sampler.setCameraTrack(track);

        var held = sampler.sample(2.5f).orElseThrow();
        assertEquals(20, held.position().x);
        sampler.sample(1.5f).orElseThrow();
        assertEquals(held, sampler.sample(2).orElseThrow());
        assertEquals(held, sampler.sampleSnapshot(track, List.of(), 2.5f).orElseThrow());
        assertEquals(30, sampler.sample(3).orElseThrow().position().x);
        assertTrue(sampler.sample(4).isEmpty());

        var controller = TimelineCameraController.getInstance();
        controller.init(model(track));
        try {
            controller.applySampleForExport(2.5f);
            assertEquals(20, controller.getCurrentSample().position().x);
            assertTrue(CameraRuntime.getInstance().isTimelineOwner());
        } finally {
            controller.init(null);
        }
        next.setEnabled(false);
        assertTrue(sampler.sample(2.5f).isEmpty());
    }

    @Test void gapProbeDoesNotMutateRelativeOrbitClip() {
        var track = new TimelineTrack("Camera", TrackType.CAMERA);
        var orbit = new OrbitPathClip("Orbit", 0, 1, Vec3d.ZERO, 8, 0);
        orbit.setRadiusMode(OrbitPathClip.RadiusMode.FROM_CURRENT_POSITION);
        orbit.setStartAngleMode(OrbitPathClip.StartAngleMode.FROM_CURRENT_POSITION);
        var next = new CustomPathClip("Next", 2, 3);
        next.addKeyframe(key(2, 30));
        track.addCameraPathClip(orbit);
        track.addCameraPathClip(next);

        var configuredRadius = orbit.getRadius();
        var configuredAngle = orbit.getConfiguredStartAngle();
        var runtime = CameraRuntime.getInstance();
        var previous = runtime.getCurrentSample();
        try {
            runtime.updateCurrentSample(new CameraSample(new Vec3d(3, 0, 4), 0, 0, 0, 70,
                    .1f, 1000, false, 10, 2.8f));
            var sampler = new CameraTrackSampler();
            sampler.setCameraTrack(track);
            sampler.sample(1.5f).orElseThrow();
            sampler.sample(1.75f).orElseThrow();
            assertEquals(configuredRadius, orbit.getRadius());
            assertEquals(configuredAngle, orbit.getConfiguredStartAngle());
        } finally {
            runtime.updateCurrentSample(previous);
        }
    }

    @Test void actorFramingKeepsStableYawAtVerticalTarget() {
        var id = java.util.UUID.randomUUID();
        var track = new TimelineTrack("Camera", TrackType.CAMERA);
        var clip = new CustomPathClip("Vertical", 0, 2);
        var frame = key(0, 0);
        frame.setRotation(new Vector3f(0, 33, 0));
        clip.addKeyframe(frame);
        clip.setLookAtActorId(id);
        track.addCameraPathClip(clip);
        var sampler = new CameraTrackSampler(() -> 70, (actor, time) -> new Vec3d(0, 10, 0));
        sampler.setCameraTrack(track);

        var sample = sampler.sample(1).orElseThrow();
        assertEquals(33, sample.yaw(), 1e-4);
        assertEquals(-89.5, sample.pitch(), 1e-4);
    }

    @Test void gapAndDisabledClipReleaseTimelineOwner() throws Exception {
        var track=shot("A",100); var clip=track.getCameraPathClips().getFirst();
        clip.setStartTime(1); clip.setEndTime(2);
        var model=model(track); model.setCurrentTime(0); model.setPlaying(true);
        var controller=TimelineCameraController.getInstance(); controller.init(model);
        CameraRuntime.getInstance().setOwner(CameraRuntime.Owner.TIMELINE);
        var old=((CustomPathClip)clip).sampleCamera(1);
        CameraRuntime.getInstance().applyTimelineSample(old);
        controller.updateOwnerAndSample();
        assertTrue(CameraRuntime.getInstance().isPlayerOwner());
        assertSame(old,controller.getCurrentSample());
        clip.setEnabled(false); model.setCurrentTime(1.5f);
        controller.updateOwnerAndSample();
        assertTrue(CameraRuntime.getInstance().isPlayerOwner());
        assertSame(old,controller.getCurrentSample());
    }
    @Test void directPropertyPreviewAppliesEditedKey() throws Exception {
        var controller=TimelineCameraController.getInstance();
        var runtime=CameraRuntime.getInstance();
        controller.init(model(shot("A",0)));
        controller.previewKeyframeDirect(key(0,200));
        assertEquals(200,runtime.getCurrentSample().position().x);
        assertTrue(runtime.isTimelineOwner());
    }
    @Test void detachingModelReleasesTimelineOwner() throws Exception {
        var controller=TimelineCameraController.getInstance(); controller.init(model(shot("A",100)));
        CameraRuntime.getInstance().setOwner(CameraRuntime.Owner.TIMELINE);
        controller.init(null); controller.updateOwnerAndSample();
        assertTrue(CameraRuntime.getInstance().isPlayerOwner());
    }

    @Test void emptyExportTrackReleasesOwnerInsteadOfExportingOldShot() {
        // Truly empty track — must not keep a stale preview pose under export ownership.
        var empty = new TimelineTrack("Empty", TrackType.CAMERA);
        var controller=TimelineCameraController.getInstance(); controller.init(model(empty));
        CameraRuntime.getInstance().setOwner(CameraRuntime.Owner.TIMELINE);
        assertThrows(IllegalStateException.class, () -> controller.applySampleForExport(6));
        assertTrue(CameraRuntime.getInstance().isPlayerOwner());
    }

    @Test void exportPastClipEndHoldsLastDeterministicPose() {
        // DIR-046-01 scenario C: shot [0,5) holds through t=6.
        var controller=TimelineCameraController.getInstance(); controller.init(model(shot("A",100)));
        controller.previewAt(1);
        assertTrue(CameraRuntime.getInstance().isTimelineOwner());
        controller.applySampleForExport(6);
        assertTrue(CameraRuntime.getInstance().isTimelineOwner());
        assertEquals(100, CameraRuntime.getInstance().getCurrentSample().position().x, 1e-2);
    }
    @Test void playerExportReleasesStaticPreviewWithoutMovingPlayer() {
        var controller=TimelineCameraController.getInstance(); controller.init(model(shot("A",100)));
        controller.previewAt(1);
        controller.preparePlayerCameraForExport();
        assertTrue(CameraRuntime.getInstance().isPlayerOwner());
        controller.updateOwnerAndSample();
        assertTrue(CameraRuntime.getInstance().isPlayerOwner());
    }
    @Test void playbackStartsInGapWithoutTakingOwner() {
        var track=shot("A",100); track.getCameraPathClips().getFirst().setStartTime(1);
        var model=model(track); model.setCurrentTime(0); model.setPlaying(true);
        var controller=TimelineCameraController.getInstance(); controller.init(model);
        controller.startPlayback();
        assertTrue(CameraRuntime.getInstance().isPlayerOwner());
    }
    @Test void zeroDurationClipNeverTakesCamera() {
        var clip=new CustomPathClip("empty",1,1);
        assertFalse(clip.isActiveAt(1));
    }
    @Test void backwardSeekAndRepeatedSamplingAreStable() {
        var sampler=dollyChain();
        var target=sampler.sample(2.5f).orElseThrow();
        sampler.sample(.5f); sampler.sample(1.5f);
        assertEquals(target,sampler.sample(2.5f).orElseThrow());
        assertEquals(target,sampler.sample(2.5f).orElseThrow());
    }
    @Test void disablingActiveTrackBindingClearsStalePathReference() {
        var controller=TimelineCameraController.getInstance(); controller.init(model(shot("A",100)));
        controller.previewAt(1); controller.setActiveCameraTrack(null);
        controller.updateOwnerAndSample();
        assertTrue(CameraRuntime.getInstance().isPlayerOwner());
    }

    @Test void exportRestoresOriginalTrackTimeAndPreview() {
        var a=shot("A",10); var b=shot("B",100);
        var model=model(a,b); model.setCurrentTime(1);
        var controller=TimelineCameraController.getInstance(); controller.init(model); controller.previewAt(1);
        var saved=controller.saveStateForExport();
        controller.setActiveCameraTrack(b); model.setCurrentTime(3); controller.applySampleForExport(3);
        assertEquals(100,controller.getCurrentSample().position().x);
        controller.restoreStateAfterExport(saved);
        assertSame(a,controller.getActiveCameraTrack()); assertEquals(1,model.getCurrentTime());
        assertEquals(10,controller.getCurrentSample().position().x);
        assertTrue(CameraRuntime.getInstance().isTimelineOwner());
    }
    @Test void exportRestoresPlayingState() {
        var model=model(shot("A",10)); model.setCurrentTime(1); model.setPlaying(true);
        var controller=TimelineCameraController.getInstance(); controller.init(model);
        var saved=controller.saveStateForExport(); assertFalse(model.isPlaying());
        model.setCurrentTime(3); controller.applySampleForExport(3);
        controller.restoreStateAfterExport(saved);
        assertTrue(model.isPlaying()); assertEquals(1,model.getCurrentTime());
    }
    @Test void exportCleanupDoesNotRestoreIntoDifferentProject() {
        var controller=TimelineCameraController.getInstance(); controller.init(model(shot("A",10)));
        var saved=controller.saveStateForExport();
        var next=model(shot("B",100)); next.setCurrentTime(2); controller.init(next);
        controller.restoreStateAfterExport(saved);
        assertEquals(2,next.getCurrentTime());
        assertEquals("B", Objects.requireNonNull(controller.getActiveCameraTrack()).getName());
    }
    @Test void repeatingModelAndTrackBindingDoesNotDiscardEditedPreview() {
        var track=shot("A",10); var model=model(track);
        var controller=TimelineCameraController.getInstance(); controller.init(model);
        controller.previewKeyframeDirect(key(0,200));
        controller.init(model); controller.setActiveCameraTrack(track); controller.updateOwnerAndSample();
        assertEquals(200,controller.getCurrentSample().position().x);
    }
    @Test void relativeCraneAfterDollyResolvesSameEntryOnSeek() {
        var track=new TimelineTrack("mixed",TrackType.CAMERA);
        var dolly=new DollyPathClip("d",0,1); dolly.setDistance(10);
        var crane=new CranePathClip("c",1,2); crane.setHeightDelta(10);
        track.addCameraPathClip(dolly); track.addCameraPathClip(crane);
        var direct=new CameraTrackSampler(); direct.setCameraTrack(track); direct.setKeyframes(List.of(key(0,0)));
        var jumped=direct.sample(1.5f).orElseThrow();
        var sequential=new CameraTrackSampler(); sequential.setCameraTrack(track); sequential.setKeyframes(List.of(key(0,0)));
        sequential.sample(.5f);
        assertEquals(jumped,sequential.sample(1.5f).orElseThrow());
        assertEquals(10,jumped.position().z,1e-5); assertEquals(5,jumped.position().y,1e-5);
    }

    @Test void closingPlayingTimelineDoesNotReacquirePreviewOnReopen() {
        var first=model(shot("A",10));
        var controller=TimelineCameraController.getInstance(); controller.init(first); first.setPlaying(true);
        controller.onTimelineUiClosed(); controller.updateOwnerAndSample();
        assertTrue(CameraRuntime.getInstance().isPlayerOwner());
        assertFalse(controller.hasOverride());
        var next=model(shot("B",100)); controller.init(next); controller.updateOwnerAndSample();
        assertTrue(CameraRuntime.getInstance().isPlayerOwner());
    }
    @Test void historicalSnapshotDoesNotEnterOriginalPathsOrChangeCameraOwner() {
        var track=new TimelineTrack("query",TrackType.CAMERA);
        var dolly=new DollyPathClip("Dolly",0,2);dolly.setDistance(10);track.addCameraPathClip(dolly);
        var sampler=new CameraTrackSampler();sampler.setCameraTrack(track);
        var frames=List.of(key(0,0));sampler.setKeyframes(frames);
        var owner=CameraRuntime.getInstance().isTimelineOwner();var current=CameraRuntime.getInstance().getCurrentSample();
        var before=dolly.getStartPosition();
        var a=sampler.sampleSnapshot(track,frames,1).orElseThrow();
        assertEquals(5,a.position().z,1e-5);assertEquals(before,dolly.getStartPosition());
        sampler.sampleSnapshot(track,frames,.2f);assertEquals(a,sampler.sampleSnapshot(track,frames,1).orElseThrow());
        assertEquals(owner,CameraRuntime.getInstance().isTimelineOwner());assertEquals(current,CameraRuntime.getInstance().getCurrentSample());
        assertEquals(a,sampler.sample(1).orElseThrow());
    }
    @Test void customShotSnapshotDoesNotCopyUnrelatedClipsAndReadsLatestKeyframe() {
        var track = new TimelineTrack("Camera", TrackType.CAMERA);
        var custom = new CustomPathClip("Custom", 0, 2);
        var frame = key(0, 10);
        custom.addKeyframe(frame);
        track.addCameraPathClip(custom);
        var copyCount = new java.util.concurrent.atomic.AtomicInteger();
        track.addCameraPathClip(new DollyPathClip("Later", 3, 4) {
            @Override public CameraPathClip copy() {
                copyCount.incrementAndGet();
                return super.copy();
            }
        });

        var sampler = new CameraTrackSampler();
        assertEquals(10, sampler.sampleSnapshot(track, List.of(), 1).orElseThrow().position().x);
        frame.setPosition(new Vector3f(20, 0, 0));
        assertEquals(20, sampler.sampleSnapshot(track, List.of(), 1).orElseThrow().position().x);
        assertEquals(0, copyCount.get());
    }

    @Test void controllerSnapshotLeavesPlayheadPreviewAndBindingUnchanged() {
        var track=shot("A",10);var model=model(track);model.setCurrentTime(1);
        var controller=TimelineCameraController.getInstance();controller.init(model);controller.previewAt(1);
        var current=controller.getCurrentSample();var owner=CameraRuntime.getInstance().isTimelineOwner();
        assertEquals(10,controller.sampleSnapshot(3).orElseThrow().position().x);
        assertEquals(1,model.getCurrentTime());assertSame(track,controller.getActiveCameraTrack());
        assertEquals(current,controller.getCurrentSample());assertEquals(owner,CameraRuntime.getInstance().isTimelineOwner());
        track.setMuted(true);assertTrue(controller.sampleSnapshot(3).isEmpty());
    }
    @Test void historyWithoutRelativeEntryAnchorNeverReadsCurrentCamera() {
        var track=new TimelineTrack("relative",TrackType.CAMERA);track.addCameraPathClip(new DollyPathClip("Dolly",0,2));
        var sampler=new CameraTrackSampler();sampler.setCameraTrack(track);
        assertTrue(sampler.sampleSnapshot(track,List.of(),1).isEmpty());
        assertTrue(sampler.sampleSnapshot(track,List.of(),Float.NaN).isEmpty());
    }
    @Test void explicitlyAnchoredCameraPathCanBeQueriedWithoutKeyframes() {
        var track=new TimelineTrack("fixed",TrackType.CAMERA);var dolly=new DollyPathClip("Dolly",0,2);
        dolly.setStartPosition(new Vec3d(10,20,30));dolly.setDollyDirection(new Vec3d(0,0,1));
        dolly.setAlignStartToCurrentPosition(false);dolly.setDistance(8);track.addCameraPathClip(dolly);
        var sampler = new CameraTrackSampler(() -> 95);
        var at = sampler.sampleSnapshot(track, List.of(), 1).orElseThrow();
        assertEquals(new Vec3d(10,20,34),at.position());
        assertEquals(95, at.fov());
        sampler.setCameraTrack(track);
        assertEquals(95, sampler.sample(1).orElseThrow().fov());

        var lensKey = key(0, 0);
        lensKey.setFov(42);
        sampler.setKeyframes(List.of(lensKey));
        assertEquals(42, sampler.sample(1).orElseThrow().fov());
        assertEquals(new Vec3d(10,20,30),dolly.getStartPosition());
    }
    @Test void exportCameraAppliesBoundShakeDeterministicallyAcrossSeeksAndMute() {
        var camera=shot("Camera",10);
        var actor=new TimelineTrack("Shake",TrackType.ACTOR);
        var action=new com.director.timeline.model.entity.EntityActionClip("shake",1,2);
        action.setActionType(com.director.timeline.model.entity.EntityActionClip.ActionType.CAMERA_SHAKE);
        action.setParams(java.util.Map.of("duration",1f,"intensity",.7f,"frequency",3f));
        actor.getOrCreateActorTrackPayload().addClip(action);
        var model=model(camera,actor);var controller=TimelineCameraController.getInstance();controller.init(model);
        var effects=com.director.actor.runtime.ActorAnimationEventEffects.getInstance();effects.bind(model);
        try {
            var base=controller.sampleSnapshot(1.1f).orElseThrow();
            var expected=com.director.actor.runtime.ActorCameraShakeSampler.sample(model,base,1.1f);
            assertNotEquals(base,expected);
            try(var context=com.director.timeline.playback.TimelineSamplingContext.open(com.director.timeline.playback.TimelineSamplingContext.EXPORT)) {
                controller.applySampleForExport(1.1f);assertEquals(expected,controller.getCurrentSample());
                controller.applySampleForExport(3);controller.applySampleForExport(1.1f);
                assertEquals(expected,controller.getCurrentSample());
                actor.setMuted(true);controller.applySampleForExport(1.1f);assertEquals(base,controller.getCurrentSample());
            }
        } finally {effects.bind(null);}
    }
}
