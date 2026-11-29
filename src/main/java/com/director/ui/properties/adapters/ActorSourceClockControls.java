package com.director.ui.properties.adapters;

import com.director.timeline.model.entity.EntityClip;
import com.director.ui.properties.actor.ActorClipInspectorGesture;
import imgui.ImGui;

final class ActorSourceClockControls {
    private ActorSourceClockControls() {}
    static void render(EntityClip clip,ActorClipInspectorGesture gesture) {
        var offset=new imgui.type.ImFloat(clip.getSourceOffset());
        boolean changed=ImGui.inputFloat(com.director.i18n.ActorPropertyAdapterI18n.tr("gui.director.actor.constraints.source.offset")+"##actorSourceOffset",offset);
        if(changed && Float.isFinite(offset.get()) && offset.get()>=0) clip.setSourceClock(offset.get(),clip.getStoredSourceLength());
        gesture.observe("sourceOffset",changed);
        ImGui.textWrapped(com.director.i18n.ActorPropertyAdapterI18n.tr("gui.director.actor.constraints.source.hint"));
    }
}
