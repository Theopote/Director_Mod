package com.director.ui.timeline.interaction;
import com.director.timeline.model.*;
import com.director.ui.timeline.commands.TimelineCommandHistory;
import com.director.timeline.playback.camera.TimelineCameraController;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;
class TimelineTrackCreationTest {
    @Test void controlMenuCreatesUndoableActiveFirstCamera() {
        var model=new TimelineModel(new TimelineViewportState(),false);
        var camera=TimelineCameraController.getInstance();camera.init(model);
        var previous=camera.getActiveCameraTrack();
        var history=new TimelineCommandHistory();
        var controller=new TimelineTrackController(model,history,()->{});
        try {
            controller.createNewTrack(TrackType.CAMERA);
            var created=model.getTracks().getFirst();
            assertSame(created,camera.getActiveCameraTrack());
            assertTrue(history.undo());assertTrue(model.getTracks().isEmpty());
            assertTrue(history.redo());assertSame(created,camera.getActiveCameraTrack());
        } finally {camera.setActiveCameraTrack(previous);}
    }
    @Test void audioAndActorTracksKeepTheirSpecializedPayloads() {
        var model=new TimelineModel(new TimelineViewportState(),false);
        var history=new TimelineCommandHistory();var controller=new TimelineTrackController(model,history,()->{});
        controller.createNewTrack(TrackType.AUDIO);
        assertInstanceOf(com.director.timeline.model.audio.AudioTrack.class,model.getTracks().getFirst());
        controller.createNewTrack(TrackType.ACTOR);
        assertNotNull(model.getTracks().getLast().getActorTrackPayload());
        assertTrue(history.undo());assertEquals(1,model.getTracks().size());
    }
}
