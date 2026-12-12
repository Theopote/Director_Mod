package com.director.actor;

import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class ActorStyleTest {
    @Test void switchingRigKeepsIndependentStyle() {
        var actor = new Actor("test", ActorType.PLAYER);
        var before = actor.getRigProfile().getStyle();
        before.tempo = 1.2f;
        before.leanBias = .8f;
        before.motionScale = .9f;
        before.armExpressiveness = .5f;
        before.legExpressiveness = .6f;
        actor.setType(ActorType.COW);
        assertInstanceOf(com.director.actor.rig.QuadrupedRigProfile.class, actor.getRigProfile());
        var after = actor.getRigProfile().getStyle();
        assertNotSame(before, after);
        assertEquals(before.tempo, after.tempo);
        assertEquals(before.leanBias, after.leanBias);
        assertEquals(before.motionScale, after.motionScale);
        assertEquals(before.armExpressiveness, after.armExpressiveness);
        assertEquals(before.legExpressiveness, after.legExpressiveness);
    }
}
