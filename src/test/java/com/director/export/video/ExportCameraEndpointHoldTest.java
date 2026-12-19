package com.director.export.video;

import com.director.core.DirectorServices;
import com.director.timeline.model.TimelineModel;
import com.director.timeline.model.TimelineTrack;
import com.director.timeline.model.TimelineViewportState;
import com.director.timeline.model.TrackType;
import com.director.timeline.model.camera.CameraKeyframe;
import com.director.timeline.model.camera.path.CustomPathClip;
import com.director.timeline.model.camera.path.DollyPathClip;
import com.director.timeline.playback.camera.CameraRuntime;
import com.director.timeline.playback.camera.CameraSample;
import com.director.timeline.playback.camera.TimelineCameraController;
import net.minecraft.util.math.Vec3d;
import org.joml.Vector3f;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

/**
 * DIR-031-01 / DIR-046-01: export coverage hold for timeline gaps and duration endpoints.
 * Holds use {@link ExportCameraCoverage} snapshots — never runtime lastSample.
 */
class ExportCameraEndpointHoldTest {

    private TimelineModel model;
    private TimelineModel previous;
    private TimelineCameraController camera;

    @BeforeAll
    static void services() {
        DirectorServices.initialize();
    }

    @BeforeEach
    void setUp() {
        model = new TimelineModel(new TimelineViewportState(), false);
        model.setSuppressPersistenceWrites(true);
        previous = DirectorServices.get().containerTimeline().getTimelineModel();
        DirectorServices.get().containerTimeline().setTimelineModel(model);
        camera = TimelineCameraController.getInstance();
        CameraRuntime.getInstance().reset();
        CameraRuntime.getInstance().updateCurrentSample(CameraSample.EMPTY);
    }

    @AfterEach
    void tearDown() {
        DirectorServices.get().containerTimeline().setTimelineModel(previous);
        camera.init(null);
        CameraRuntime.getInstance().reset();
    }

    private TimelineTrack trackWith(CustomPathClip... clips) {
        var track = new TimelineTrack("cam", TrackType.CAMERA);
        track.setCameraDefaultInterpolation(CameraKeyframe.SegmentPathType.LINEAR);
        for (var clip : clips) track.addCameraPathClip(clip);
        model.addTrack(track);
        camera.init(model);
        camera.setActiveCameraTrack(track);
        return track;
    }

    private static CustomPathClip custom(String name, float start, float end, float keyX) {
        var clip = new CustomPathClip(name, start, end);
        clip.addKeyframe(key(start, keyX));
        clip.addKeyframe(key(Math.max(start, end - 0.1f), keyX + 10f));
        return clip;
    }

    private static CameraKeyframe key(float time, float x) {
        var k = new CameraKeyframe("k@" + time, time);
        k.setPosition(new Vector3f(x, 64, 0));
        k.setRotation(new Vector3f(0, 0, 7));
        k.setFov(55);
        return k;
    }

    private VideoExportSettings trackSettings() {
        var settings = new VideoExportSettings();
        settings.cameraMode = VideoExportSettings.CAMERA_TRACK;
        settings.cameraTrackIndex = 0;
        settings.cameraTrackName = "cam";
        return settings;
    }

    @Test
    void timelineEndpointHoldsLastFrameOfClipEndingAtDuration() {
        trackWith(custom("A", 0, 10f, 0));
        model.setDuration(1f);
        assertEquals(10f, model.getDuration(), 1e-3f);

        VideoRenderPipeline.getInstance().prepareExportFrame(99f, trackSettings());
        assertEquals(10f, model.getCurrentTime(), 1e-4f);
        var sample = CameraRuntime.getInstance().getCurrentSample();
        assertEquals(10f, sample.position().x, 1e-2f);
        assertEquals(7f, sample.roll(), 1e-3f);
        assertEquals(55f, sample.fov(), 1e-3f);
    }

    @Test
    void cameraEndingEarlyHoldsLastPoseUntilProjectEnd() {
        // DIR-046-01 scenario C — user failure shape (~53.8s camera / ~54.7s project).
        trackWith(custom("A", 0, 4f, 0));
        model.setDuration(10f);
        assertEquals(10f, model.getDuration(), 1e-3f);

        camera.applySampleForExport(4f);
        assertEquals(10f, CameraRuntime.getInstance().getCurrentSample().position().x, 1e-2f);

        camera.applySampleForExport(4.1f);
        assertEquals(10f, CameraRuntime.getInstance().getCurrentSample().position().x, 1e-2f);

        camera.applySampleForExport(10f);
        assertEquals(10f, CameraRuntime.getInstance().getCurrentSample().position().x, 1e-2f);
        assertEquals(7f, CameraRuntime.getInstance().getCurrentSample().roll(), 1e-3f);
    }

    @Test
    void contiguousClipBoundaryUsesNextShotNotPreviousHold() {
        trackWith(custom("A", 0, 4f, 0), custom("B", 4, 10f, 200));
        model.setDuration(1f);

        camera.applySampleForExport(4f);
        assertEquals(200f, CameraRuntime.getInstance().getCurrentSample().position().x, 1e-2f);
    }

    @Test
    void midGapHoldsPredecessorEndPose() {
        trackWith(custom("A", 0, 4f, 0), custom("B", 6, 10f, 100));
        model.setDuration(1f);

        camera.applySampleForExport(5f);
        assertEquals(10f, CameraRuntime.getInstance().getCurrentSample().position().x, 1e-2f);

        VideoRenderPipeline.getInstance().prepareExportFrame(99f, trackSettings());
        assertEquals(10f, model.getCurrentTime(), 1e-4f);
        assertEquals(110f, CameraRuntime.getInstance().getCurrentSample().position().x, 1e-2f);
    }

    @Test
    void leadingGapHoldsFirstClipStartPose() {
        trackWith(custom("A", 2f, 8f, 50));
        model.setDuration(1f);

        camera.applySampleForExport(0.5f);
        assertEquals(50f, CameraRuntime.getInstance().getCurrentSample().position().x, 1e-2f);
    }

    @Test
    void mutedCameraTrackRejectsEndpointHold() {
        var track = trackWith(custom("A", 0, 10f, 0));
        model.setDuration(1f);
        track.setMuted(true);
        assertThrows(IllegalStateException.class,
                () -> camera.applySampleForExport(model.getDuration()));
    }

    @Test
    void relativeDollyWithoutDeterministicEntryStaysEmptyAtEndpoint() {
        var track = new TimelineTrack("cam", TrackType.CAMERA);
        track.addCameraPathClip(new DollyPathClip("relative", 0, 10f));
        model.addTrack(track);
        model.setDuration(1f);
        camera.init(model);
        camera.setActiveCameraTrack(track);

        assertThrows(IllegalStateException.class,
                () -> camera.applySampleForExport(model.getDuration()));
    }

    @Test
    void relativeDollyWithExplicitAnchorHoldsAtDurationEndpoint() {
        var track = new TimelineTrack("cam", TrackType.CAMERA);
        var dolly = new DollyPathClip("anchored", 0, 10f);
        dolly.setStartPosition(new Vec3d(1, 2, 3));
        dolly.setDollyDirection(new Vec3d(0, 0, 1));
        dolly.setAlignStartToCurrentPosition(false);
        dolly.setDistance(8);
        track.addCameraPathClip(dolly);
        model.addTrack(track);
        model.setDuration(1f);
        camera.init(model);
        camera.setActiveCameraTrack(track);

        camera.applySampleForExport(model.getDuration());
        var pos = CameraRuntime.getInstance().getCurrentSample().position();
        assertEquals(1.0, pos.x, 1e-4);
        assertEquals(2.0, pos.y, 1e-4);
        assertEquals(11.0, pos.z, 1e-3);
    }

    @Test
    void sameEndpointRepeatedThroughPrepareIsStable() {
        trackWith(custom("A", 0, 10f, 0));
        model.setDuration(1f);
        var settings = trackSettings();
        CameraSample first = null;
        for (int i = 0; i < 10; i++) {
            VideoRenderPipeline.getInstance().prepareExportFrame(99f, settings);
            var sample = CameraRuntime.getInstance().getCurrentSample();
            if (first == null) first = sample;
            else {
                assertEquals(first.position().x, sample.position().x, 1e-5);
                assertEquals(first.yaw(), sample.yaw(), 1e-5f);
                assertEquals(first.pitch(), sample.pitch(), 1e-5f);
                assertEquals(first.roll(), sample.roll(), 1e-5f);
                assertEquals(first.fov(), sample.fov(), 1e-5f);
            }
        }
    }

    @Test
    void randomAndReverseSamplingMatchesForwardHold() {
        trackWith(custom("A", 0, 53.8f, 0));
        model.setDuration(54.73f);
        float[] times = {53.8f, 54.0f, 54.73f, 53.9f, 54.5f};
        CameraSample expected = null;
        for (float t : new float[]{53.8f, 54.73f}) {
            camera.applySampleForExport(t);
            var sample = CameraRuntime.getInstance().getCurrentSample();
            if (expected == null) expected = sample;
            else {
                assertEquals(expected.position().x, sample.position().x, 1e-4);
                assertEquals(expected.roll(), sample.roll(), 1e-4f);
            }
        }
        for (int i = times.length - 1; i >= 0; i--) {
            camera.applySampleForExport(times[i]);
            assertEquals(expected.position().x, CameraRuntime.getInstance().getCurrentSample().position().x, 1e-4);
        }
    }
}
