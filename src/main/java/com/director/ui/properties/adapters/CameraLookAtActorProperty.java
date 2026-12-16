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
        if (clip == null) return false;
        var before = CameraInspectorSupport.PathClipSnapshot.capture(clip);
        boolean followClip = clip instanceof com.director.timeline.model.camera.path.FollowPathClip;
        boolean changed = picker(clip.getLookAtActorId(), clip::setLookAtActorId,
                followClip ? "gui.director.camera.follow.subject" : "gui.director.camera.look_at_actor",
                followClip ? "gui.director.camera.follow.none" : "gui.director.camera.look_at_actor_none");
        if (clip.getLookAtActorId() != null && !followClip) {
            if (clip instanceof com.director.timeline.model.camera.path.OrbitPathClip orbit) {
                var centered = new imgui.type.ImBoolean(orbit.centerOnActor);
                PropertyRow.label(CameraPropertyAdapterI18n.tr("gui.director.camera.follow.center"));
                if (ImGui.checkbox("##center_on_actor", centered)) {
                    orbit.centerOnActor = centered.get();
                    changed = true;
                }
                if (orbit.centerOnActor) {
                    if (changed) commitChange(clip, before);
                    return changed;
                }
            }
            var follow = new imgui.type.ImBoolean(clip.isFollowActorMovement());
            PropertyRow.label(CameraPropertyAdapterI18n.tr("gui.director.camera.follow_actor_movement"));
            if (ImGui.checkbox("##follow_actor_movement", follow)) {
                clip.setFollowActorMovement(follow.get());
                changed = true;
            }
        }
        if (changed) {
            commitChange(clip, before);
        }
        return changed;
    }

    private static void commitChange(CameraPathClip clip, CameraInspectorSupport.PathClipSnapshot before) {
        var after = CameraInspectorSupport.PathClipSnapshot.capture(clip);
        CameraInspectorSupport.recordStateChange("Edit camera actor target",
                () -> before.restoreTo(clip), () -> after.restoreTo(clip));
    }

    static boolean picker(java.util.UUID selected, java.util.function.Consumer<java.util.UUID> setter,
                          String field, String empty) {
        var registry = ActorRegistryManager.getInstance();
        String none = CameraPropertyAdapterI18n.tr(empty);
        boolean missing = selected != null && registry.getActor(selected).isEmpty();
        String label = selected == null ? none : registry.getActor(selected).map(Actor::getName)
                .orElseGet(() -> CameraPropertyAdapterI18n.tr("gui.director.camera.look_at_actor_missing"));
        PropertyRow.field(CameraPropertyAdapterI18n.tr(field));
        boolean changed = false;
        if (missing) {
            ImGui.pushStyleColor(imgui.flag.ImGuiCol.Text, com.director.ui.theme.UITheme.DarkTheme.TEXT_WARNING);
        }
        try {
            if (ImGui.beginCombo("##" + field, label)) try {
                if (ImGui.selectable(none, selected == null) && selected != null) {
                    setter.accept(null);
                    changed = true;
                }
                for (var actor : registry.getAllActors()) {
                    var id = actor.getActorId();
                    boolean current = id.equals(selected);
                    if (ImGui.selectable(actor.getName() + "##cameraLookAt" + id, current) && !current) {
                        setter.accept(id);
                        changed = true;
                    }
                }
            } finally {
                ImGui.endCombo();
            }
        } finally {
            if (missing) {
                ImGui.popStyleColor();
            }
        }
        return changed;
    }
}
