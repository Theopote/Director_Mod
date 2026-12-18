package com.director.ui.properties.adapters;

import com.director.lighting.*;
import com.director.ui.lighting.PointLightEditor;
import com.director.ui.lighting.PointLightController;
import com.director.ui.panels.LightsPanel;
import com.director.ui.properties.PropertyRow;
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
        PropertyRow.field(LightsPanel.tr("name"));
        ImGui.inputText("##light_rig_name",name);
        PropertyRow.label(LightsPanel.tr("spotlight"));
        ImGui.checkbox("##light_rig_spot",spot);
        ImGui.beginDisabled(!spot.get());
        PropertyRow.field(LightsPanel.tr("cone_angle"));
        ImGui.sliderFloat("##light_rig_angle",angle,1,175,"%.1f");
        PropertyRow.field(LightsPanel.tr("cone_softness"));
        ImGui.sliderFloat("##light_rig_softness",softness,0,1,"%.2f");
        ImGui.endDisabled();
        PropertyRow.field(LightsPanel.tr("emitter_size"));
        ImGui.sliderFloat("##light_rig_size",size,0,8,"%.2f");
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
        PropertyRow.field(LightsPanel.tr("follow"));
        if(ImGui.combo("##light_rig_follow",index,labels.toArray(String[]::new))) {
            int picked = Math.max(0, Math.min(index.get(), ids.size() - 1));
            target=ids.get(picked);
        }
        ImGui.textWrapped(LightsPanel.tr("rig_hint"));
        var pendingRig = new LightRig(spot.get(), angle[0], softness[0], size[0], target);
        boolean hasPending = !Objects.equals(name.get(), light.name()) || !pendingRig.equals(light.rig());
        ImGui.beginDisabled(!hasPending);
        if (hasPending) {
            float[] accent = com.director.ui.theme.UITheme.toFloatArrayPublic(com.director.ui.theme.UITheme.DarkTheme.TAB_ACTIVE);
            ImGui.pushStyleColor(imgui.flag.ImGuiCol.Button, accent[0], accent[1], accent[2], accent[3]);
        }
        try {
            if(ImGui.button(LightsPanel.tr("apply_rig"), -1f, com.director.ui.theme.UITheme.Spacing.BUTTON_HEIGHT) && hasPending) {
                PointLightController.get().cancelDrag();
                var next=light.named(name.get()).withRig(pendingRig);
                if(!Objects.equals(target,light.rig().actorId())) next=next.at(0,0,0);
                PointLightEditor.change(model,light,next);
            }
        } finally {
            if (hasPending) ImGui.popStyleColor();
            ImGui.endDisabled();
        }
        ImGui.endDisabled();
    }
}
