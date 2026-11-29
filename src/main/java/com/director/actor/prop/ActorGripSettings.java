package com.director.actor.prop;

import org.joml.Vector3f;
import java.util.Map;

/** Grip points use prop-local blocks; pole selects the preferred elbow direction in actor axes. */
public record ActorGripSettings(boolean enabled,float weight,float rightX,float rightY,float rightZ,
        float leftX,float leftY,float leftZ,float poleX,float poleY,float poleZ) {
    public static final ActorGripSettings DEFAULT=new ActorGripSettings(false,1,-.25f,0,0,.25f,0,0,0,-1,-1);
    public ActorGripSettings {
        for(float v:new float[]{weight,rightX,rightY,rightZ,leftX,leftY,leftZ,poleX,poleY,poleZ})
            if(!Float.isFinite(v)) throw new IllegalArgumentException("抓握参数必须是有限数值");
        if(weight<0 || weight>1 || enabled && new Vector3f(poleX,poleY,poleZ).lengthSquared()<1e-8f)
            throw new IllegalArgumentException("抓握权重或肘部方向无效");
    }
    public Vector3f right() { return new Vector3f(rightX,rightY,rightZ); }
    public Vector3f left() { return new Vector3f(leftX,leftY,leftZ); }
    public Vector3f pole() { return new Vector3f(poleX,poleY,poleZ); }
    public static ActorGripSettings from(Map<String,Object> p) {
        return new ActorGripSettings(Boolean.TRUE.equals(p.get("gripEnabled")),n(p,"gripWeight",1),
                n(p,"rightGripX",-.25f),n(p,"rightGripY",0),n(p,"rightGripZ",0),
                n(p,"leftGripX",.25f),n(p,"leftGripY",0),n(p,"leftGripZ",0),
                n(p,"elbowPoleX",0),n(p,"elbowPoleY",-1),n(p,"elbowPoleZ",-1));
    }
    private static float n(Map<String,Object> p,String key,float fallback) {
        return p.get(key) instanceof Number n?n.floatValue():fallback;
    }
}
