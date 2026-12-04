package com.director.core.animation.transform.impl;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;
class FallDownParameterTest {
    @Test void bounceChangesLandingArcButNotEndpointsAndBothApisAgree() {
        var t=new FallDownTransformer();var no=new java.util.HashMap<String,Object>(t.getDefaultParams());
        var yes=new java.util.HashMap<String,Object>(no);no.put("bounciness",0f);yes.put("bounciness",1f);
        assertNotEquals(t.transform(.85f,no,new java.util.Random(1)).translateY,t.transform(.85f,yes,new java.util.Random(1)).translateY);
        var expected=t.transform(.85f,yes,new java.util.Random(1)).translateY;
        t.apply(.85f,yes,new java.util.Random(1));assertEquals(expected,((Number)yes.get("dy")).floatValue());
        assertEquals(10,FallDownTransformer.fallOffset(10,0,yes),1e-5);
        assertEquals(0,FallDownTransformer.fallOffset(10,1,yes),1e-5);
    }
}
