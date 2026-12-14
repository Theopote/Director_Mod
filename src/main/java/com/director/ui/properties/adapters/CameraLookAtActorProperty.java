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
        boolean changed = false;
        if (ImGui.beginCombo("##cameraLookAtActor", label)) try {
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
        if (clip.getLookAtActorId() != null && !(clip instanceof com.director.timeline.model.camera.path.FollowPathClip)) {
            if (clip instanceof com.director.timeline.model.camera.path.OrbitPathClip orbit) {
                var centered = new imgui.type.ImBoolean(orbit.centerOnActor);
                if (ImGui.checkbox(CameraPropertyAdapterI18n.tr("gui.director.camera.follow.center"), centered)) {
                    orbit.centerOnActor = centered.get();
                    changed = true;
                }
                if (orbit.centerOnActor) return changed;
            }
            var follow = new imgui.type.ImBoolean(clip.isFollowActorMovement());
            if (ImGui.checkbox(CameraPropertyAdapterI18n.tr("gui.director.camera.follow_actor_movement"), follow)) {
                clip.setFollowActorMovement(follow.get());
                changed = true;
            }
        }
        return changed;
    }
}
