package com.director.export.video;

import com.director.core.DirectorServices;
import com.director.timeline.model.TimelineModel;
import com.director.timeline.model.TimelineTrack;
import com.director.timeline.model.TimelineViewportState;
import com.director.timeline.model.TrackType;
import com.director.timeline.model.camera.CameraKeyframe;
import com.director.timeline.model.camera.path.CustomPathClip;
import com.director.timeline.playback.PlaybackSubsystemTrace;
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

import static org.junit.jupiter.api.Assertions.*;

/** DIR-030-01 / 02 / 04: export effective clock, EXPORT scope, repeat-sample determinism. */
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
        // Clip end is exclusive; duration follows endTime. Export bind may land on that bound.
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
    }

    @AfterEach
    void tearDown() {
        PlaybackSubsystemTrace.end();
        DirectorServices.get().containerTimeline().setTimelineModel(previous);
        TimelineCameraController.getInstance().init(null);
        CameraRuntime.getInstance().reset();
    }

    private static CameraKeyframe camKey(float time, float x) {
        var k = new CameraKeyframe("c@" + time, time);
        k.setPosition(new Vector3f(x, 64, 0));
        k.setRotation(new Vector3f(0, 0, 0));
        k.setFov(70);
        return k;
    }

    @Test
    void bindPlayheadClampsBeforeCameraAndWorldShareEffectiveTime() {
        float duration = model.getDuration();
        assertEquals(10f, duration, 1e-3f);

        float effective = TimelinePlaybackSampler.bindPlayheadOrThrow(100f);
        assertEquals(10f, effective, 1e-4f);
        assertEquals(10f, model.getCurrentTime(), 1e-4f);

        // Same effective float passed to camera (exclusive-end hold via nextDown inside export apply).
        TimelineCameraController.getInstance().applySampleForExport(effective);
        assertEquals(90f, CameraRuntime.getInstance().getCurrentSample().position().x, 1e-2f);
        assertEquals(effective, model.getCurrentTime(), 1e-6f);
    }

    @Test
    void prepareExportFrameOpensExportScopeAndRejectsInvalidTime() {
        var settings = new VideoExportSettings();
        settings.cameraMode = VideoExportSettings.CAMERA_TRACK;
        settings.cameraTrackIndex = 0;
        settings.cameraTrackName = "cam";

        VideoRenderPipeline.getInstance().prepareExportFrame(5f, settings);
        assertSame(TimelineSamplingContext.PREVIEW, TimelineSamplingContext.current());

        assertThrows(IllegalArgumentException.class,
                () -> VideoRenderPipeline.getInstance().prepareExportFrame(Float.NaN, settings));
        assertThrows(IllegalArgumentException.class,
                () -> VideoRenderPipeline.getInstance().prepareExportFrame(-1f, settings));
        assertSame(TimelineSamplingContext.PREVIEW, TimelineSamplingContext.current(),
                "failed prepare must not leak EXPORT context");
    }

    @Test
    void prepareExportFrameUsesExportPermissionsDuringDrive() {
        List<Boolean> exportFlags = new ArrayList<>();
        try (var ignored = TimelineSamplingContext.open(TimelineSamplingContext.EXPORT)) {
            float effective = TimelinePlaybackSampler.bindPlayheadOrThrow(3f);
            assertFalse(TimelineSamplingContext.current().allowsLiveAudio());
            assertFalse(TimelineSamplingContext.current().allowsParticles());
            assertFalse(TimelineSamplingContext.current().allowsWorldMutation());
            TimelineCameraController.getInstance().applySampleForExport(effective);
            TimelinePlaybackSampler.driveWorldAtBoundPlayhead();
            exportFlags.add(TimelineSamplingContext.current().mode() == TimelineSamplingContext.Mode.EXPORT);
        }
        assertEquals(List.of(true), exportFlags);
        assertSame(TimelineSamplingContext.PREVIEW, TimelineSamplingContext.current());
    }

    @Test
    void repeatedExportSamplingAtSameTimeKeepsCameraStable() {
        float t = 4f;
        CameraSample first = null;
        for (int i = 0; i < 10; i++) {
            try (var ignored = TimelineSamplingContext.open(TimelineSamplingContext.EXPORT)) {
                float effective = TimelinePlaybackSampler.bindPlayheadOrThrow(t);
                assertEquals(t, effective, 1e-4f);
                TimelineCameraController.getInstance().applySampleForExport(effective);
                TimelinePlaybackSampler.driveWorldAtBoundPlayhead();
            }
            CameraSample sample = CameraRuntime.getInstance().getCurrentSample();
            assertNotNull(sample);
            if (first == null) {
                first = sample;
            } else {
                assertEquals(first.position().x, sample.position().x, 1e-5);
                assertEquals(first.position().y, sample.position().y, 1e-5);
                assertEquals(first.position().z, sample.position().z, 1e-5);
                assertEquals(first.yaw(), sample.yaw(), 1e-5f);
                assertEquals(first.pitch(), sample.pitch(), 1e-5f);
                assertEquals(first.fov(), sample.fov(), 1e-5f);
            }
        }
        assertEquals(t, model.getCurrentTime(), 1e-4f);
    }

    @Test
    void clampedBoundaryRequestBindsPlayheadBeforeCameraSample() {
        var settings = new VideoExportSettings();
        settings.cameraMode = VideoExportSettings.CAMERA_TRACK;
        settings.cameraTrackIndex = 0;
        settings.cameraTrackName = "cam";

        VideoRenderPipeline.getInstance().prepareExportFrame(99f, settings);
        assertEquals(10f, model.getCurrentTime(), 1e-4f);
        assertEquals(90f, CameraRuntime.getInstance().getCurrentSample().position().x, 1e-2f);
    }
}
