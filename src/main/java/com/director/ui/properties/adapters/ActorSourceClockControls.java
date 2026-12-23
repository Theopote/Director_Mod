package com.director.ui.properties.adapters;

import com.director.timeline.model.entity.EntityClip;
import com.director.ui.properties.actor.ActorClipInspectorGesture;
import imgui.ImGui;

final class ActorSourceClockControls {
    private ActorSourceClockControls() {}
    static void render(EntityClip clip,ActorClipInspectorGesture gesture) {
        var offset=new imgui.type.ImFloat(clip.getSourceOffset());
        String label=com.director.i18n.ActorPropertyAdapterI18n.tr("gui.director.actor.constraints.source.offset")+"##actorSourceOffset";
        Float stored=clip.getStoredSourceLength();
        boolean slider=stored!=null && stored>0.05f;
        boolean changed;
        if(slider) {
            changed=ImGui.sliderFloat(label, offset.getData(), 0f, stored, "%.2f s");
            if(com.director.ui.properties.NumericFieldReset.apply(offset.getData(), 0f)) changed=true;
            com.director.ui.properties.NumericFieldReset.tip("0");
        } else changed=ImGui.inputFloat(label, offset);
        if(changed && Float.isFinite(offset.get()) && offset.get()>=0) clip.setSourceClock(offset.get(),clip.getStoredSourceLength());
        gesture.observe("sourceOffset",changed);
        ImGui.textWrapped(com.director.i18n.ActorPropertyAdapterI18n.tr("gui.director.actor.constraints.source.hint"));
    }
}
