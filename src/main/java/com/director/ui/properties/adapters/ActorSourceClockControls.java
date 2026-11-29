package com.director.ui.properties.adapters;

import com.director.timeline.model.entity.EntityClip;
import com.director.ui.properties.actor.ActorClipInspectorGesture;
import imgui.ImGui;

final class ActorSourceClockControls {
    private ActorSourceClockControls() {}
    static void render(EntityClip clip,ActorClipInspectorGesture gesture) {
        var offset=new imgui.type.ImFloat(clip.getSourceOffset());
        boolean changed=ImGui.inputFloat("源时间偏移（秒）##actorSourceOffset",offset);
        if(changed && Float.isFinite(offset.get()) && offset.get()>=0) clip.setSourceClock(offset.get(),clip.getStoredSourceLength());
        gesture.observe("sourceOffset",changed);
        ImGui.textWrapped("拖动片段会整体移动；左侧裁剪保留动作和事件的源时间；修改偏移可滑移源动作。");
    }
}
