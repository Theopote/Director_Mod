package com.director.timeline.playback.camera;

import com.director.timeline.model.TimelineModel;
import com.director.timeline.model.TimelineTrack;
import com.director.timeline.model.TimelineViewportState;
import com.director.timeline.model.TrackType;
import com.director.timeline.model.camera.CameraKeyframe;
import com.director.timeline.model.camera.path.DollyPathClip;
import net.minecraft.util.math.Vec3d;
import org.joml.Vector3f;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

/** DIR-027-02: PathClip enter caches must not survive predecessor / parameter edits. */
class CameraEntryCacheInvalidationTest {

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

    @Test
    void predecessorEditRequiresResetPathStateToRefreshEntry() {
        var track = new TimelineTrack("cam", TrackType.CAMERA);
        var first = new DollyPathClip("a", 0, 1);
        first.setStartPosition(Vec3d.ZERO);
        first.setDollyDirection(new Vec3d(0, 0, 1));
        first.setAlignStartToCurrentPosition(false);
        first.setDistance(10);
        var second = new DollyPathClip("b", 1, 2);
        second.setDistance(10);
        second.setDollyDirection(new Vec3d(0, 0, 1));
        track.addCameraPathClip(first);
        track.addCameraPathClip(second);
        var keys = List.of(key(0, 0));

        var sampler = new CameraTrackSampler(() -> 70d);
        sampler.setCameraTrack(track);
        sampler.setKeyframes(keys);
        sampler.sample(0.5f);
        double beforeEdit = sampler.sample(1.5f).orElseThrow().position().z;

        first.setDistance(20);
        // Cached enter context for `second` still reflects the pre-edit predecessor end.
        double stale = sampler.sample(1.5f).orElseThrow().position().z;
        assertEquals(beforeEdit, stale, 1e-5);

        sampler.resetPathState();
        sampler.setCameraTrack(track);
        sampler.setKeyframes(keys);
        double fresh = sampler.sample(1.5f).orElseThrow().position().z;
        assertTrue(fresh > stale + 1e-3, "resetPathState must rebuild predecessor entry");
        assertEquals(25.0, fresh, 1e-4);
    }

    @Test
    void controllerKeyframeChangedClearsPathCaches() {
        var track = new TimelineTrack("cam", TrackType.CAMERA);
        var first = new DollyPathClip("a", 0, 1);
        first.setStartPosition(Vec3d.ZERO);
        first.setDollyDirection(new Vec3d(0, 0, 1));
        first.setAlignStartToCurrentPosition(false);
        first.setDistance(10);
        var second = new DollyPathClip("b", 1, 2);
        second.setDistance(10);
        second.setDollyDirection(new Vec3d(0, 0, 1));
        track.addCameraPathClip(first);
        track.addCameraPathClip(second);
        track.addAutomationKeyframe(key(0, 0));

        var model = new TimelineModel(new TimelineViewportState(), false);
        model.setSuppressPersistenceWrites(true);
        model.addTrack(track);

        var controller = TimelineCameraController.getInstance();
        controller.init(model);
        controller.setActiveCameraTrack(track);
        controller.previewAt(1.5f);
        double before = controller.getCurrentSample().position().z;

        first.setDistance(20);
        controller.onKeyframeChanged();
        controller.previewAt(1.5f);
        double after = controller.getCurrentSample().position().z;
        assertTrue(after > before + 1e-3);
    }

    @Test
    void disabledPredecessorIsSkippedAfterCacheClear() {
        var track = new TimelineTrack("cam", TrackType.CAMERA);
        var first = new DollyPathClip("a", 0, 1);
        first.setStartPosition(new Vec3d(0, 0, 50));
        first.setDollyDirection(new Vec3d(0, 0, 1));
        first.setAlignStartToCurrentPosition(false);
        first.setDistance(0);
        var second = new DollyPathClip("b", 1, 2);
        second.setDistance(10);
        second.setDollyDirection(new Vec3d(0, 0, 1));
        track.addCameraPathClip(first);
        track.addCameraPathClip(second);
        var keys = List.of(key(0, 0));

        var sampler = new CameraTrackSampler(() -> 70d);
        sampler.setCameraTrack(track);
        sampler.setKeyframes(keys);
        sampler.sample(1.5f);

        first.setEnabled(false);
        sampler.resetPathState();
        sampler.setCameraTrack(track);
        sampler.setKeyframes(keys);
        // Without predecessor, entry falls back to keyframe at clip start (x=0).
        var sample = sampler.sample(1.5f).orElseThrow();
        assertEquals(0.0, sample.position().x, 1e-4);
        assertNotEquals(50.0, sample.position().z, 1.0);
    }
}
