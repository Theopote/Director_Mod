package com.director.export.video;
import com.director.timeline.model.*;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;
class ExportCameraSelectionTest {
    @Test void missingMovedOrRenamedCameraCannotSilentlyChooseAnotherTrack() {
        var model=new TimelineModel(new TimelineViewportState(),false);var settings=new VideoExportSettings();
        assertThrows(IllegalStateException.class,()->VideoRenderPipeline.requireCameraTrack(model,settings));
        var camera=new TimelineTrack("Camera",TrackType.CAMERA);model.addTrack(camera);
        settings.cameraTrackIndex=0;settings.cameraTrackName="Camera";
        assertSame(camera,VideoRenderPipeline.requireCameraTrack(model,settings));
        settings.cameraTrackIndex=1;assertThrows(IllegalStateException.class,()->VideoRenderPipeline.requireCameraTrack(model,settings));
        settings.cameraTrackIndex=0;camera.setName("Other");
        assertThrows(IllegalStateException.class,()->VideoRenderPipeline.requireCameraTrack(model,settings));
    }
    @Test void nullModelIsRejectedButBlankNameAllowsIndexSelection() {
        var settings=new VideoExportSettings();
        assertThrows(IllegalStateException.class,()->VideoRenderPipeline.requireCameraTrack(null,settings));
        var model=new TimelineModel(new TimelineViewportState(),false);var camera=new TimelineTrack("Camera",TrackType.CAMERA);model.addTrack(camera);
        settings.cameraTrackIndex=0;settings.cameraTrackName="  ";
        assertSame(camera,VideoRenderPipeline.requireCameraTrack(model,settings));
    }
}
