package com.director.timeline.playback.camera;

import com.director.timeline.model.TimelineModel;
import com.director.timeline.model.TimelineTrack;
import com.director.timeline.model.TimelineViewportState;
import com.director.timeline.model.TrackType;
import com.director.timeline.model.camera.CameraKeyframe;
import com.director.timeline.model.camera.path.CranePathClip;
import com.director.timeline.model.camera.path.DollyPathClip;
import com.director.timeline.model.camera.path.OrbitPathClip;
import net.minecraft.util.math.Vec3d;
import org.joml.Vector3f;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

/**
 * DIR-027-R01/R02/R03/R04: same-sampler mode switching, entry-source isolation, snapshot purity.
 */
class CameraEntryLifecycleRegressionTest {

    @AfterEach
    void tearDown() {
        CameraRuntime.getInstance().reset();
        CameraRuntime.getInstance().updateCurrentSample(CameraSample.EMPTY);
        TimelineCameraController.getInstance().init(null);
    }

    private static CameraKeyframe key(float time, float x) {
        var k = new CameraKeyframe("k@" + time, time);
        k.setPosition(new Vector3f(x, 0, 0));
        k.setRotation(new Vector3f(0, 0, 0));
        k.setFov(70);
        return k;
    }

    private static CameraSample pose(double x) {
        return new CameraSample(new Vec3d(x, 64, 0), 0, 0, 0, 70, 0.1f, 1000, false, 10, 2.8f);
    }

    @Test
    void playScrubPlayRestoresRuntimePermissionOnSameSampler() {
        CameraRuntime.getInstance().reset();
        CameraRuntime.getInstance().updateCurrentSample(pose(40));

        var track = new TimelineTrack("cam", TrackType.CAMERA);
        track.addCameraPathClip(new DollyPathClip("relative", 0, 4));
        var sampler = new CameraTrackSampler(() -> 70d);
        sampler.setCameraTrack(track);

        sampler.setAllowRuntimeSeed(true);
        assertEquals(40, sampler.sample(1f).orElseThrow().position().x, 1e-5);
        assertEquals(CameraTrackSampler.EntrySource.RUNTIME, sampler.entrySeedSource());

        sampler.setAllowRuntimeSeed(false);
        assertTrue(sampler.sample(1f).isEmpty(), "scrub must drop RUNTIME caches");
        assertNull(sampler.entrySeedSource());

        CameraRuntime.getInstance().updateCurrentSample(pose(55));
        sampler.setAllowRuntimeSeed(true);
        assertEquals(55, sampler.sample(1f).orElseThrow().position().x, 1e-5,
                "resume play must re-align to current camera, not sticky-false permission");
    }

    @Test
    void playThenSnapshotIgnoresRuntimeEntrySeed() {
        CameraRuntime.getInstance().reset();
        CameraRuntime.getInstance().updateCurrentSample(pose(77));

        var track = new TimelineTrack("cam", TrackType.CAMERA);
        track.addCameraPathClip(new DollyPathClip("relative", 0, 2));
        var sampler = new CameraTrackSampler(() -> 70d);
        sampler.setCameraTrack(track);
        sampler.setAllowRuntimeSeed(true);
        assertTrue(sampler.sample(1f).isPresent());

        assertTrue(sampler.sampleSnapshot(track, List.of(), 1f).isEmpty(),
                "snapshot must not inherit RUNTIME entrySeed from prior play");

        CameraRuntime.getInstance().updateCurrentSample(pose(12));
        assertTrue(sampler.sampleSnapshot(track, List.of(), 1f).isEmpty(),
                "player pose changes must not affect deterministic snapshot");
    }

    @Test
    void deterministicScheduledSeedStillReachesSnapshot() {
        var track = new TimelineTrack("cam", TrackType.CAMERA);
        var dolly = new DollyPathClip("d", 0, 2);
        dolly.setDistance(10);
        track.addCameraPathClip(dolly);
        var seed = pose(5);
        var sampler = new CameraTrackSampler(() -> 70d);
        sampler.setCameraTrack(track);
        sampler.setScheduledEntry(true, seed);
        assertEquals(CameraTrackSampler.EntrySource.DETERMINISTIC, sampler.entrySeedSource());

        var snap = sampler.sampleSnapshot(track, List.of(), 1f).orElseThrow();
        assertEquals(5, snap.position().x, 1e-5);
        assertEquals(5, snap.position().z, 1e-4); // mid dolly along default +Z after onEnter
    }

    @Test
    void controllerPlayScrubPlayDerivesAllowRuntimeSeed() {
        var track = new TimelineTrack("cam", TrackType.CAMERA);
        track.addCameraPathClip(new DollyPathClip("relative", 0, 5));
        var model = new TimelineModel(new TimelineViewportState(), false);
        model.setSuppressPersistenceWrites(true);
        model.setDuration(20f);
        model.addTrack(track);

        CameraRuntime.getInstance().reset();
        CameraRuntime.getInstance().updateCurrentSample(pose(30));

        var controller = TimelineCameraController.getInstance();
        controller.init(model);
        controller.setActiveCameraTrack(track);

        model.setPlaying(true);
        model.setScrubbing(false);
        model.setCurrentTime(1f);
        controller.updateOwnerAndSample();
        assertTrue(controller.sampler().allowsRuntimeSeed());
        assertEquals(30, controller.getCurrentSample().position().x, 1e-4);

        model.setPlaying(false);
        model.setScrubbing(true);
        controller.updateOwnerAndSample();
        assertFalse(controller.sampler().allowsRuntimeSeed());
        assertNull(controller.sampler().entrySeedSource());
        // Relative clip without deterministic entry releases timeline ownership while scrubbing.
        assertTrue(CameraRuntime.getInstance().isPlayerOwner());
        assertFalse(controller.hasOverride());

        CameraRuntime.getInstance().reset();
        CameraRuntime.getInstance().updateCurrentSample(pose(90));
        model.setScrubbing(false);
        model.setPlaying(true);
        controller.updateOwnerAndSample();
        assertTrue(controller.sampler().allowsRuntimeSeed());
        assertEquals(90, controller.getCurrentSample().position().x, 1e-4);
    }

    @Test
    void predecessorRuntimeDoesNotBecomeDeterministicForFollower() {
        CameraRuntime.getInstance().reset();
        CameraRuntime.getInstance().updateCurrentSample(pose(10));

        var track = new TimelineTrack("cam", TrackType.CAMERA);
        track.addCameraPathClip(new DollyPathClip("a", 0, 1));
        var crane = new CranePathClip("b", 1, 2);
        crane.setHeightDelta(4);
        track.addCameraPathClip(crane);

        var sampler = new CameraTrackSampler(() -> 70d);
        sampler.setCameraTrack(track);
        sampler.setAllowRuntimeSeed(true);
        sampler.sample(0.5f);
        sampler.sample(1.5f);

        sampler.setAllowRuntimeSeed(false);
        assertTrue(sampler.sample(1.5f).isEmpty(),
                "follower that inherited RUNTIME predecessor must not scrub as deterministic");
    }

    @Test
    void anchoredChainSurvivesModeSwitchOnSameSampler() {
        var track = new TimelineTrack("cam", TrackType.CAMERA);
        var dolly = new DollyPathClip("d", 0, 2);
        dolly.setStartPosition(Vec3d.ZERO);
        dolly.setDollyDirection(new Vec3d(0, 0, 1));
        dolly.setAlignStartToCurrentPosition(false);
        dolly.setDistance(10);
        var orbit = new OrbitPathClip("o", 2, 4, new Vec3d(0, 0, 10), 5, 90);
        orbit.setRadiusMode(OrbitPathClip.RadiusMode.ABSOLUTE);
        orbit.setHeightMode(OrbitPathClip.HeightMode.ABSOLUTE);
        orbit.setStartAngleMode(OrbitPathClip.StartAngleMode.CUSTOM);
        track.addCameraPathClip(dolly);
        track.addCameraPathClip(orbit);
        var keys = List.of(key(0, 0));

        var sampler = new CameraTrackSampler(() -> 70d);
        sampler.setCameraTrack(track);
        sampler.setKeyframes(keys);
        sampler.setAllowRuntimeSeed(true);
        var played = sampler.sample(3f).orElseThrow();

        sampler.setAllowRuntimeSeed(false);
        var scrubbed = sampler.sample(3f).orElseThrow();
        sampler.setAllowRuntimeSeed(true);
        var resumed = sampler.sample(3f).orElseThrow();
        var snap = sampler.sampleSnapshot(track, keys, 3f).orElseThrow();

        assertEquals(played.position().x, scrubbed.position().x, 1e-4);
        assertEquals(played.position().x, resumed.position().x, 1e-4);
        assertEquals(played.position().x, snap.position().x, 1e-4);
        assertEquals(played.yaw(), snap.yaw(), 1e-3f);
        assertEquals(played.fov(), snap.fov(), 1e-3f);
    }
}
