package com.director.ui.properties.adapters;

import com.director.actor.Actor;
import com.director.actor.ActorGroup;
import com.director.actor.ActorRegistryManager;
import com.director.i18n.CameraPropertyAdapterI18n;
import com.director.timeline.model.camera.path.CameraPathClip;
import com.director.ui.properties.PropertyRow;
import com.director.ui.theme.Icons;
import imgui.ImGui;

import java.util.UUID;

final class CameraLookAtActorProperty {
    private CameraLookAtActorProperty() {}

    static boolean render(CameraPathClip clip) {
        if (clip == null) return false;
        boolean followClip = clip instanceof com.director.timeline.model.camera.path.FollowPathClip;
        boolean changed = followClip
                ? picker(clip.getLookAtActorId(), clip::setLookAtActorId,
                        "gui.director.camera.follow.subject", "gui.director.camera.follow.none")
                : actorOrGroupPicker(clip);
        if (clip.hasLookAtTarget() && !followClip) {
            if (clip instanceof com.director.timeline.model.camera.path.OrbitPathClip orbit) {
                var centered = new imgui.type.ImBoolean(orbit.centerOnActor);
                PropertyRow.label(CameraPropertyAdapterI18n.tr("gui.director.camera.follow.center"));
                if (ImGui.checkbox("##center_on_actor", centered)) {
                    orbit.centerOnActor = centered.get();
                    changed = true;
                }
                if (orbit.centerOnActor) {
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
        return changed;
    }

    private static boolean actorOrGroupPicker(CameraPathClip clip) {
        var registry = ActorRegistryManager.getInstance();
        String none = CameraPropertyAdapterI18n.tr("gui.director.camera.look_at_actor_none");
        UUID selActor = clip.getLookAtActorId();
        UUID selGroup = clip.getLookAtGroupId();

        boolean missing;
        String label;
        if (selGroup != null) {
            var grpOpt = registry.getGroup(selGroup);
            missing = grpOpt.isEmpty();
            label = grpOpt.map(g -> Icons.GROUP + " " + g.getName() + " (" + g.size() + ")")
                    .orElseGet(() -> CameraPropertyAdapterI18n.tr("gui.director.camera.look_at_actor_missing"));
        } else if (selActor != null) {
            var actOpt = registry.getActor(selActor);
            missing = actOpt.isEmpty();
            label = actOpt.map(Actor::getName)
                    .orElseGet(() -> CameraPropertyAdapterI18n.tr("gui.director.camera.look_at_actor_missing"));
        } else {
            missing = false;
            label = none;
        }

        PropertyRow.field(CameraPropertyAdapterI18n.tr("gui.director.camera.look_at_actor"));
        boolean changed = false;
        if (missing) {
            float[] warnCol = com.director.ui.theme.UITheme.toFloatArrayPublic(com.director.ui.theme.UITheme.DarkTheme.TEXT_WARNING);
            ImGui.pushStyleColor(imgui.flag.ImGuiCol.Text, warnCol[0], warnCol[1], warnCol[2], warnCol[3]);
        }
        try {
            if (ImGui.beginCombo("##cameraLookAtTarget", label)) {
                try {
                    if (ImGui.selectable(none, selActor == null && selGroup == null)
                            && (selActor != null || selGroup != null)) {
                        clip.setLookAtActorId(null);
                        clip.setLookAtGroupId(null);
                        changed = true;
                    }
                    var groups = registry.getAllGroups();
                    if (!groups.isEmpty()) {
                        ImGui.separator();
                        ImGui.textDisabled(CameraPropertyAdapterI18n.tr("gui.director.camera.look_at_group_header"));
                        for (ActorGroup group : groups) {
                            UUID gid = group.getGroupId();
                            boolean current = gid.equals(selGroup);
                            String itemLabel = Icons.GROUP + " " + group.getName() + " (" + group.size() + ")##camLookGrp_" + gid;
                            if (ImGui.selectable(itemLabel, current) && !current) {
                                clip.setLookAtGroupId(gid);
                                changed = true;
                            }
                        }
                    }
                    var actors = registry.getAllActors();
                    if (!actors.isEmpty()) {
                        ImGui.separator();
                        ImGui.textDisabled(CameraPropertyAdapterI18n.tr("gui.director.camera.look_at_actor_header"));
                        for (Actor actor : actors) {
                            UUID id = actor.getActorId();
                            boolean current = id.equals(selActor);
                            if (ImGui.selectable(actor.getName() + "##cameraLookAt" + id, current) && !current) {
                                clip.setLookAtActorId(id);
                                changed = true;
                            }
                        }
                    }
                } finally {
                    ImGui.endCombo();
                }
            }
        } finally {
            if (missing) {
                ImGui.popStyleColor();
            }
        }
        return changed;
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
            float[] warnCol = com.director.ui.theme.UITheme.toFloatArrayPublic(com.director.ui.theme.UITheme.DarkTheme.TEXT_WARNING);
            ImGui.pushStyleColor(imgui.flag.ImGuiCol.Text, warnCol[0], warnCol[1], warnCol[2], warnCol[3]);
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
