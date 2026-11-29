package com.director.ui.actor.pose;

import imgui.ImGui;
import java.util.Map;

/** Shared controls; callers commit their existing event parameter transaction. */
public final class ActorGripControls {
    private ActorGripControls() {}
    public static void render(Map<String,Object> params) {
        String slot=String.valueOf(params.getOrDefault("newSlot",params.getOrDefault("slot","")));
        if(!"BOTH_HANDS".equals(slot)) return;
        boolean enabled=Boolean.TRUE.equals(params.get("gripEnabled"));
        if(ImGui.checkbox("双手抓握 IK##gripEnabled",enabled)) {enabled=!enabled;params.put("gripEnabled",enabled);}
        if(!enabled) return;
        float[] weight={value(params,"gripWeight",1)};
        if(ImGui.sliderFloat("抓握权重##gripWeight",weight,0,1)) params.put("gripWeight",weight[0]);
        vector(params,"rightGrip","右手抓握点（道具局部）",-.25f,0,0);
        vector(params,"leftGrip","左手抓握点（道具局部）",.25f,0,0);
        vector(params,"elbowPole","肘部偏向（演员局部）",0,-1,-1);
        ImGui.textWrapped("道具固定在身体锚点，双手跟随抓握点。仅支持带肘关节的人形骨架；不可达目标使用最接近姿态。");
    }
    private static void vector(Map<String,Object> p,String key,String label,float x,float y,float z) {
        float[] v={value(p,key+"X",x),value(p,key+"Y",y),value(p,key+"Z",z)};
        if(ImGui.inputFloat3(label+"##"+key,v)) {p.put(key+"X",v[0]);p.put(key+"Y",v[1]);p.put(key+"Z",v[2]);}
    }
    private static float value(Map<String,Object> p,String key,float fallback) {return p.get(key) instanceof Number n?n.floatValue():fallback;}
}
