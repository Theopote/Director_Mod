package com.director.export.video;

import com.director.core.DirectorServices;
import com.director.timeline.model.TimelineModel;
import com.director.timeline.model.TimelineTrack;
import com.director.timeline.model.TimelineViewportState;
import com.director.timeline.model.TrackType;
import com.director.timeline.model.camera.CameraKeyframe;
import com.director.timeline.model.camera.path.CustomPathClip;
import com.director.timeline.playback.TimelinePlaybackSampler;
import com.director.timeline.playback.TimelineSamplingContext;
import com.director.timeline.playback.camera.CameraRuntime;
import com.director.timeline.playback.camera.CameraSample;
import com.director.timeline.playback.camera.TimelineCameraController;
import org.joml.Vector3f;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.*;

/** DIR-030 / DIR-031-02: production prepareExportFrame clock + EXPORT scope. */
class ExportSamplingClockRegressionTest {

    private TimelineModel model;
    private TimelineModel previous;
    private TimelineTrack cameraTrack;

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

        cameraTrack = new TimelineTrack("cam", TrackType.CAMERA);
        cameraTrack.setCameraDefaultInterpolation(CameraKeyframe.SegmentPathType.LINEAR);
        var clip = new CustomPathClip("shot", 0, 10f);
        clip.addKeyframe(camKey(0, 0));
        clip.addKeyframe(camKey(9, 90));
        cameraTrack.addCameraPathClip(clip);
        model.addTrack(cameraTrack);
        model.setDuration(1f);

        CameraRuntime.getInstance().reset();
        CameraRuntime.getInstance().updateCurrentSample(CameraSample.EMPTY);
        TimelineCameraController.getInstance().init(model);
        TimelineCameraController.getInstance().setActiveCameraTrack(cameraTrack);
        TimelinePlaybackSampler.setBoundPlayheadDriveObserver(null);
    }

    @AfterEach
    void tearDown() {
        TimelinePlaybackSampler.setBoundPlayheadDriveObserver(null);
        DirectorServices.get().containerTimeline().setTimelineModel(previous);
        TimelineCameraController.getInstance().init(null);
        CameraRuntime.getInstance().reset();
    }

    private static CameraKeyframe camKey(float time, float x) {
        var k = new CameraKeyframe("c@" + time, time);
        k.setPosition(new Vector3f(x, 64, 0));
        k.setRotation(new Vector3f(5, 15, 2));
        k.setFov(60);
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
    void prepareExportFrameDrivesWorldUnderExportWithBoundEffectiveTime() {
        var seenContext = new AtomicReference<TimelineSamplingContext>();
        var seenTime = new AtomicReference<Float>();
        TimelinePlaybackSampler.setBoundPlayheadDriveObserver((ctx, time) -> {
            seenContext.set(ctx);
            seenTime.set(time);
            assertSame(TimelineSamplingContext.EXPORT_SEQUENCE, TimelineSamplingContext.current());
            assertFalse(ctx.allowsLiveAudio());
            assertTrue(ctx.allowsParticles());
            assertFalse(ctx.allowsWorldMutation());
        });

        VideoRenderPipeline.getInstance().prepareExportFrame(5f, trackSettings());

        assertSame(TimelineSamplingContext.Mode.EXPORT, seenContext.get().mode());
        assertEquals(5f, seenTime.get(), 1e-4f);
        assertEquals(5f, model.getCurrentTime(), 1e-4f);
        assertSame(TimelineSamplingContext.PREVIEW, TimelineSamplingContext.current());
        // Linear keys 0→90 over 0→9s; t=5 → x≈50.
        assertEquals(50f, CameraRuntime.getInstance().getCurrentSample().position().x, 0.5f);
    }

    @Test
    void prepareExportFrameRestoresContextAfterInvalidTime() {
        assertThrows(IllegalArgumentException.class,
                () -> VideoRenderPipeline.getInstance().prepareExportFrame(Float.NaN, trackSettings()));
        assertThrows(IllegalArgumentException.class,
                () -> VideoRenderPipeline.getInstance().prepareExportFrame(-1f, trackSettings()));
        assertSame(TimelineSamplingContext.PREVIEW, TimelineSamplingContext.current());
    }

    @Test
    void prepareExportFrameRestoresOuterNestedScope() {
        try (var outer = TimelineSamplingContext.open(TimelineSamplingContext.HEADLESS)) {
            VideoRenderPipeline.getInstance().prepareExportFrame(3f, trackSettings());
            assertSame(TimelineSamplingContext.HEADLESS, TimelineSamplingContext.current());
        }
        assertSame(TimelineSamplingContext.PREVIEW, TimelineSamplingContext.current());
    }

    @Test
    void prepareExportFrameClampsRequestAndSharesClockWithCamera() {
        List<Float> worldTimes = new ArrayList<>();
        TimelinePlaybackSampler.setBoundPlayheadDriveObserver((ctx, time) -> worldTimes.add(time));

        VideoRenderPipeline.getInstance().prepareExportFrame(99f, trackSettings());

        assertEquals(List.of(10f), worldTimes);
        assertEquals(10f, model.getCurrentTime(), 1e-4f);
        assertEquals(90f, CameraRuntime.getInstance().getCurrentSample().position().x, 1e-2f);
    }

    @Test
    void repeatedPrepareExportFrameKeepsFullCameraPose() {
        var settings = trackSettings();
        CameraSample first = null;
        for (int n : new int[] {1, 2, 10, 60}) {
            first = null;
            for (int i = 0; i < n; i++) {
                VideoRenderPipeline.getInstance().prepareExportFrame(4f, settings);
                var sample = CameraRuntime.getInstance().getCurrentSample();
                assertNotNull(sample);
                if (first == null) {
                    first = sample;
                } else {
                    assertEquals(first.position().x, sample.position().x, 1e-5);
                    assertEquals(first.position().y, sample.position().y, 1e-5);
                    assertEquals(first.position().z, sample.position().z, 1e-5);
                    assertEquals(first.yaw(), sample.yaw(), 1e-5f);
                    assertEquals(first.pitch(), sample.pitch(), 1e-5f);
                    assertEquals(first.roll(), sample.roll(), 1e-5f);
                    assertEquals(first.fov(), sample.fov(), 1e-5f);
                }
            }
            assertEquals(4f, model.getCurrentTime(), 1e-4f);
        }
    }
}
