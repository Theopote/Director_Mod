package com.director.ui.actor.pose;

import com.director.actor.rig.skeleton.*;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class ActorMotionThumbnailTest {
    @Test void idleRigsHaveFiniteDepthSortedSurfaces() {
        for (var rig:java.util.List.of(HumanoidRig.DEFINITION,ArticulatedPlayerRig.DEFINITION,QuadrupedRig.DEFINITION)) {
            var preview=ActorMotionThumbnail.project(new RigPose(rig));
            assertFalse(preview.faces().isEmpty());
            float previous=Float.NEGATIVE_INFINITY;
            for (var face:preview.faces()) {
                assertTrue(face.depth()>=previous);
                previous=face.depth();
                assertTrue(face.a().isFinite() && face.c().isFinite());
                assertTrue(face.light()>0 && face.light()<=1);
            }
        }
    }

    @Test void hoverSamplesRealAnimationAndCachesTheSameTick() {
        var cache=new ActorMotionThumbnail();
        var start=cache.sample("wave",null,0);
        assertFalse(start.faces().isEmpty());
        assertSame(start,cache.sample("wave",null,0));
        assertNotEquals(start,cache.sample("wave",null,5));
        cache.clear();
        assertNotSame(start,cache.sample("wave",null,0));
        assertTrue(cache.sample("missing:motion",null,0).faces().isEmpty());
    }
}
