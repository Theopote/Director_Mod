package com.director.export.video;

import com.director.timeline.model.TimelineModel;
import com.director.timeline.model.TimelineTrack;
import com.director.timeline.model.TimelineViewportState;
import com.director.timeline.model.TrackType;
import com.director.timeline.model.camera.CameraKeyframe;
import com.director.timeline.model.camera.path.CustomPathClip;
import com.director.timeline.model.camera.path.DollyPathClip;
import net.minecraft.util.math.Vec3d;
import org.joml.Vector3f;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

/** DIR-032-02: export preflight for relative cameras lacking deterministic entry. */
class ExportCameraEntryPreflightTest {

    private static TimelineModel model(TimelineTrack... tracks) {
        var model = new TimelineModel(new TimelineViewportState(), false);
        model.setSuppressPersistenceWrites(true);
        for (var track : tracks) model.addTrack(track);
        return model;
    }

    private static CameraKeyframe key(float time, float x) {
        var k = new CameraKeyframe("k@" + time, time);
        k.setPosition(new Vector3f(x, 64, 0));
        k.setRotation(new Vector3f(0, 0, 0));
        k.setFov(70);
        return k;
    }

    @Test
    void relativeDollyWithoutPredecessorIsBlocked() {
        var track = new TimelineTrack("cam", TrackType.CAMERA);
        track.addCameraPathClip(new DollyPathClip("Relative", 0, 2));
        var issue = ExportCameraEntryPreflight.blockingIssue(track);
        assertTrue(issue.isPresent());
        assertTrue(issue.get().contains("deterministic entry"));
    }

    @Test
    void anchoredDollyIsAllowed() {
        var track = new TimelineTrack("cam", TrackType.CAMERA);
        var dolly = new DollyPathClip("Anchored", 0, 2);
        dolly.setStartPosition(new Vec3d(0, 64, 0));
        dolly.setDollyDirection(new Vec3d(0, 0, 1));
        dolly.setAlignStartToCurrentPosition(false);
        dolly.setDistance(5);
        track.addCameraPathClip(dolly);
        assertTrue(ExportCameraEntryPreflight.blockingIssue(track).isEmpty());
    }

    @Test
    void relativeDollyAfterCustomPredecessorIsAllowed() {
        var track = new TimelineTrack("cam", TrackType.CAMERA);
        var custom = new CustomPathClip("A", 0, 2);
        custom.addKeyframe(key(0, 0));
        custom.addKeyframe(key(2, 4));
        track.addCameraPathClip(custom);
        track.addCameraPathClip(new DollyPathClip("Relative", 2, 4));
        assertTrue(ExportCameraEntryPreflight.blockingIssue(track).isEmpty());
    }

    @Test
    void requireCameraTrackSurfacesPreflightFailure() {
        var track = new TimelineTrack("cam", TrackType.CAMERA);
        track.addCameraPathClip(new DollyPathClip("Relative", 0, 2));
        var model = model(track);
        var settings = new VideoExportSettings();
        settings.cameraMode = VideoExportSettings.CAMERA_TRACK;
        settings.cameraTrackIndex = 0;
        settings.cameraTrackName = "cam";
        var ex = assertThrows(IllegalStateException.class,
                () -> VideoRenderPipeline.requireCameraTrack(model, settings));
        assertTrue(ex.getMessage().contains("deterministic entry"));
    }
}
