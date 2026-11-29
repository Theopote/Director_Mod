package com.director.ui.actor.pose;

import imgui.ImGui;
import java.util.Map;

/** Shared controls; callers commit their existing event parameter transaction. */
public final class ActorGripControls {
    private ActorGripControls() {}
    public static void render(Map<String,Object> params) {
        String slot=String.valueOf(params.getOrDefault("newSlot",params.getOrDefault("slot","")));
        if(!"BOTH_HANDS".equals(slot)) {params.remove("gripEnabled");return;}
        boolean enabled=Boolean.TRUE.equals(params.get("gripEnabled"));
        if(ImGui.checkbox(com.director.i18n.ActorPropertyAdapterI18n.tr("gui.director.actor.constraints.grip.enabled")+"##gripEnabled",enabled)) {enabled=!enabled;params.put("gripEnabled",enabled);}
        if(!enabled) return;
        float[] weight={value(params,"gripWeight",1)};
        if(ImGui.sliderFloat(com.director.i18n.ActorPropertyAdapterI18n.tr("gui.director.actor.constraints.grip.weight")+"##gripWeight",weight,0,1)) params.put("gripWeight",weight[0]);
        vector(params,"rightGrip",com.director.i18n.ActorPropertyAdapterI18n.tr("gui.director.actor.constraints.grip.right"),-.25f,0,0);
        vector(params,"leftGrip",com.director.i18n.ActorPropertyAdapterI18n.tr("gui.director.actor.constraints.grip.left"),.25f,0,0);
        vector(params,"elbowPole",com.director.i18n.ActorPropertyAdapterI18n.tr("gui.director.actor.constraints.grip.pole"),0,-1,-1);
        ImGui.textWrapped(com.director.i18n.ActorPropertyAdapterI18n.tr("gui.director.actor.constraints.grip.hint"));
    }
    private static void vector(Map<String,Object> p,String key,String label,float x,float y,float z) {
        float[] v={value(p,key+"X",x),value(p,key+"Y",y),value(p,key+"Z",z)};
        if(ImGui.inputFloat3(label+"##"+key,v)) {p.put(key+"X",v[0]);p.put(key+"Y",v[1]);p.put(key+"Z",v[2]);}
    }
    private static float value(Map<String,Object> p,String key,float fallback) {return p.get(key) instanceof Number n?n.floatValue():fallback;}
}
