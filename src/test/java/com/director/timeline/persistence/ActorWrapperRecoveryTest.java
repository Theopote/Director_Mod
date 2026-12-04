package com.director.timeline.persistence;
import com.director.timeline.model.*;
import com.director.timeline.model.entity.*;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;
class ActorWrapperRecoveryTest {
    @Test void rejectionRemovesOnlyTheRejectedPayloadAndKeepsOtherWrappers() {
        var track=new TimelineTrack("actor",TrackType.ACTOR) {
            @Override public boolean canAddClip(TimelineClip clip) {return !clip.getLabel().equals("bad");}
        };
        var payload=track.getOrCreateActorTrackPayload();
        var good=new EntityActionClip("good",0,1);var bad=new EntityActionClip("bad",1,2);
        payload.addClip(good);payload.addClip(bad);
        assertEquals(1,TimelineModelPersistence.restoreActorWrappers(track,true));
        assertEquals(1,payload.getClipCount());assertEquals(1,track.getClips().size());
        assertSame(good,((EntityTimelineClip)track.getClips().getFirst()).getEntityClip());
        assertNull(bad.getTimelineClip());
    }
}
