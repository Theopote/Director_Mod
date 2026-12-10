package com.director.ui.timeline.interaction;
import com.director.timeline.model.*;
import com.director.timeline.model.camera.CameraKeyframe;
import com.director.ui.timeline.commands.TimelineCommandHistory;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;
class AutomationDoubleClickTest {
    @Test void deletionIsUndoableAndLockedTracksAreProtected() {
        var model=new TimelineModel(new TimelineViewportState(),false);
        var track=new TimelineTrack("keys",TrackType.CONTAINER);model.addTrack(track);
        var key=new CameraKeyframe("test",1);track.addAutomationKeyframe(key);
        var history=new TimelineCommandHistory();
        var handler=new TimelineKeyframeDragHandler(model,null,history,null,null,null,null);
        track.setLocked(true);assertFalse(handler.deleteAutomationKeyframe(track,key));
        track.setLocked(false);assertTrue(handler.deleteAutomationKeyframe(track,key));
        assertTrue(history.undo());assertSame(key,track.getAutomationKeyframes().getFirst());
        assertTrue(history.redo());assertTrue(track.getAutomationKeyframes().isEmpty());
    }
}
