package com.director.ui.properties.adapters;

import com.director.lighting.*;
import com.director.ui.lighting.PointLightEditor;
import com.director.ui.lighting.PointLightController;
import com.director.ui.panels.LightsPanel;
import imgui.ImGui;
import imgui.type.*;
import java.util.*;

final class LightRigControls {
    private PointLight source;
    private final ImString name=new ImString(256);
    private final ImBoolean spot=new ImBoolean();
    private final float[] angle={45},softness={.3f},size={0};
    private UUID target;
    void render(PointLight light,boolean locked) {
        if (light == null) return;
        var model=PointLightEditor.model();
        if (model == null) return;
        if(!light.equals(source)) {
            source=light;name.set(light.name());spot.set(light.rig().spotlight());
            angle[0]=light.rig().angle();softness[0]=light.rig().softness();size[0]=light.rig().emitterSize();
            target=light.rig().actorId();
        }
        ImGui.beginDisabled(locked);
        ImGui.inputText(LightsPanel.tr("name"),name);
        ImGui.checkbox(LightsPanel.tr("spotlight"),spot);
        ImGui.sliderFloat(LightsPanel.tr("cone_angle"),angle,1,175);
        ImGui.sliderFloat(LightsPanel.tr("cone_softness"),softness,0,1);
        ImGui.sliderFloat(LightsPanel.tr("emitter_size"),size,0,8);
        var ids=new ArrayList<UUID>();var labels=new ArrayList<String>();
        ids.add(null);labels.add(LightsPanel.tr("follow_none"));
        ids.add(LightAttachments.CAMERA);labels.add(LightsPanel.tr("follow_camera"));
        for(var track:model.getTracks()) {
            var actor=track.getActorTrackPayload();
            if(actor==null || actor.getActorRef()==null) continue;
            UUID id=actor.getActorRef().getActorId();
            if(!ids.contains(id)) {ids.add(id);labels.add(actor.getDisplayName());}
        }
        if(target!=null && !ids.contains(target)) {ids.add(target);labels.add(LightsPanel.tr("follow_missing"));}
        int resolvedIdx = Math.max(0, ids.indexOf(target));
        var index=new ImInt(resolvedIdx);
        if(ImGui.combo(LightsPanel.tr("follow"),index,labels.toArray(String[]::new))) {
            int picked = Math.max(0, Math.min(index.get(), ids.size() - 1));
            target=ids.get(picked);
        }
        ImGui.textWrapped(LightsPanel.tr("rig_hint"));
        if(ImGui.button(LightsPanel.tr("apply_rig"))) {
            PointLightController.get().cancelDrag();
            var next=light.named(name.get()).withRig(new LightRig(spot.get(),angle[0],softness[0],size[0],target));
            if(!Objects.equals(target,light.rig().actorId())) next=next.at(0,0,0);
            PointLightEditor.change(model,light,next);
        }
        ImGui.endDisabled();
    }
}
