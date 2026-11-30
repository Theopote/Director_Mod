package com.director.ui.properties.adapters;

import com.director.actor.Actor;
import com.director.actor.ActorRegistryManager;
import com.director.i18n.CameraPropertyAdapterI18n;
import com.director.timeline.model.camera.path.CameraPathClip;
import com.director.ui.properties.PropertyRow;
import imgui.ImGui;

final class CameraLookAtActorProperty {
    private CameraLookAtActorProperty() {}

    static boolean render(CameraPathClip clip) {
        var registry = ActorRegistryManager.getInstance();
        var selected = clip.getLookAtActorId();
        String none = CameraPropertyAdapterI18n.tr("gui.director.camera.look_at_actor_none");
        String label = selected == null ? none : registry.getActor(selected).map(Actor::getName)
                .orElseGet(() -> CameraPropertyAdapterI18n.tr("gui.director.camera.look_at_actor_missing"));
        PropertyRow.field(CameraPropertyAdapterI18n.tr("gui.director.camera.look_at_actor"));
        if (!ImGui.beginCombo("##cameraLookAtActor", label)) return false;
        boolean changed = false;
        try {
            if (ImGui.selectable(none, selected == null) && selected != null) {
                clip.setLookAtActorId(null);
                changed = true;
            }
            for (var actor : registry.getAllActors()) {
                var id = actor.getActorId();
                boolean current = id.equals(selected);
                if (ImGui.selectable(actor.getName() + "##cameraLookAt" + id, current) && !current) {
                    clip.setLookAtActorId(id);
                    changed = true;
                }
            }
        } finally {
            ImGui.endCombo();
        }
        return changed;
    }
}
