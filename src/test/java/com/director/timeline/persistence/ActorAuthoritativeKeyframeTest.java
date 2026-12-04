package com.director.timeline.persistence;
import com.director.timeline.model.entity.*;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;
class ActorAuthoritativeKeyframeTest {
    @Test void wrapperEditDeleteAndWholeClipMoveReachTheSameKeyExactlyOnce() {
        var source=new EntityActionClip("actor",0,10);var key=new EntityClipKeyframe(2);source.addKeyframe(key);
        var wrapper=new EntityTimelineClip(source,0);
        assertSame(key,wrapper.getClipKeyframes().getFirst());
        wrapper.moveKeyframe(wrapper.getClipKeyframes().getFirst(),3);assertEquals(3,key.getTime());
        wrapper.offsetTime(1);assertEquals(4,key.getTime());assertEquals(1,source.getStartTime());
        assertTrue(wrapper.removeKeyframe(key.getId()));assertTrue(source.getKeyframes().isEmpty());
        wrapper.addKeyframe(5);assertEquals(5,source.getKeyframes().getFirst().getTime());
    }
}
