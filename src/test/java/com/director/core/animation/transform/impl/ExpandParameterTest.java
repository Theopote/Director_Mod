package com.director.core.animation.transform.impl;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;
class ExpandParameterTest {
    @Test void bothApisHonorSpeedAndDistanceWithStableEndpoints() {
        var transformer=new ExpandTransformer();
        for(boolean distance:new boolean[]{false,true}) for(float speed:new float[]{.5f,1f,3f}) for(float time:new float[]{0,.4f,1}) {
            var params=new java.util.HashMap<String,Object>(transformer.getDefaultParams());
            params.put("useDistance",distance);params.put("expandSpeed",speed);
            var visual=transformer.transform(time,params,new java.util.Random(12));
            transformer.apply(time,params,new java.util.Random(12));
            assertEquals(Math.min(1,time*speed),visual.scaleX,1e-5);
            assertEquals(visual.scaleX,((Number)params.get("scale")).floatValue(),1e-5);
            assertEquals(visual.opacity,((Number)params.get("alpha")).floatValue(),1e-5);
            assertEquals(visual.translateX,((Number)params.get("dx")).floatValue(),1e-5);
            assertEquals(visual.translateZ,((Number)params.get("dz")).floatValue(),1e-5);
            if(!distance) {assertEquals(0,visual.translateX);assertEquals(0,visual.translateZ);}
        }
    }
}
