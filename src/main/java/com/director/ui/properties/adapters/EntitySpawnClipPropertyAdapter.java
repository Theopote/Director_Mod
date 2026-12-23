package com.director.ui.properties.adapters;

import com.director.i18n.ActorPropertyAdapterI18n;
import com.director.ui.properties.IPropertyAdapter;
import com.director.ui.properties.PropertyRow;
import com.director.ui.properties.PropertyContextService;
import com.director.ui.properties.actor.ActorClipInspectorGesture;
import com.director.timeline.model.entity.EntitySpawnClip;
import com.director.timeline.model.entity.EntityClip;
import com.director.timeline.model.entity.EntityLookAtClip;
import com.director.timeline.model.entity.EntityStateClip;
import com.director.timeline.model.entity.ActorActionClip;
import com.director.timeline.model.entity.ActorPoseClip;
import imgui.ImGui;
import imgui.type.ImFloat;

public class EntitySpawnClipPropertyAdapter implements IPropertyAdapter<EntitySpawnClip> {
    private final com.director.ui.properties.actor.ActorOwnedIntervalsPropertyUI ownedIntervals =
            new com.director.ui.properties.actor.ActorOwnedIntervalsPropertyUI();
    private final java.util.Map<com.director.timeline.model.entity.EntityStateClip, EntityStateClipPropertyAdapter> stateInspectors =
            new java.util.IdentityHashMap<>();
    private final java.util.Map<com.director.timeline.model.entity.ActorActionClip, ActorActionClipPropertyAdapter> actionInspectors =
            new java.util.IdentityHashMap<>();
    private final java.util.Map<com.director.timeline.model.entity.ActorPoseClip, ActorPoseClipPropertyAdapter> poseInspectors =
            new java.util.IdentityHashMap<>();
    private final ActorClipInspectorGesture gesture = new ActorClipInspectorGesture();
    private final EntityLookAtClipPropertyAdapter lookInspector = new EntityLookAtClipPropertyAdapter();
    @Override public Class<EntitySpawnClip> getTargetType() { return EntitySpawnClip.class; }
    private String tr(String key) { return ActorPropertyAdapterI18n.tr("gui.director.actor.spawn_edit."+key); }
    @Override public boolean renderProperties(EntitySpawnClip source) {
        var context = PropertyContextService.get();
        ownedIntervals.retain(source);
        stateInspectors.keySet().retainAll(source.getStateIntervals());
        actionInspectors.keySet().retainAll(source.getActionIntervals());
        poseInspectors.keySet().retainAll(source.getPoseIntervals());
        var interval = context.inspectedActorInterval(source);
        if (interval != null) {
            if (ImGui.button(ActorPropertyAdapterI18n.tr("gui.director.actor.look_interval.back_to_spawn"))) {
                context.clearActorInterval();
            } else {
                renderSelectedInterval(source, interval);
                return false;
            }
        }
        var draft = gesture.begin(source);
        if (!(draft instanceof EntitySpawnClip clip)) { gesture.end(); return false; }
        ImGui.textDisabled(ActorPropertyAdapterI18n.tr("gui.director.actor.spawn_edit.subtitle"));
        if (com.director.ui.properties.Card.begin("spawn.time", tr("section_time"))) {
            float[] range = {clip.getStartTime(), clip.getEndTime()};
            PropertyRow.field(tr("time_range"));
            boolean changed = ImGui.inputFloat2("##spawnRange", range);
            if (changed) {
                if (Float.isFinite(range[0]) && Float.isFinite(range[1])
                        && range[0] >= 0 && range[1] - range[0] >= .1f - 1e-5f) clip.setTimeRange(range[0], range[1]);
                else gesture.report(tr("invalid_time"));
            }
            gesture.observe("range", changed);
            ActorSourceClockControls.render(clip, gesture);
        }
        com.director.ui.properties.Card.end();
        if (com.director.ui.properties.Card.begin("spawn.pose", tr("section_pose"))) {
            boolean keyed = !source.getKeyframes().isEmpty();
            boolean routeLocked = false;
            if (com.director.core.DirectorServices.isInitialized()) {
                var timeline = com.director.core.DirectorServices.get().containerTimeline().getTimelineModel();
                var wrapper = source.getTimelineClip();
                var owner = wrapper == null ? null : wrapper.getParentTrack();
                routeLocked = com.director.ui.actor.pose.ActorMovementSource.routeOwnsInterval(timeline, owner);
            }
            if (routeLocked) ImGui.textWrapped(ActorPropertyAdapterI18n.tr("gui.director.actor.movement.route_protected"));
            ImGui.beginDisabled(routeLocked || keyed);
            float[] pos = {clip.getPosition().x, clip.getPosition().y, clip.getPosition().z};
            PropertyRow.field(tr("position"));
            boolean changed = ImGui.inputFloat3("##spawnPosition", pos);
            if (changed) {
                if (Float.isFinite(pos[0]) && Float.isFinite(pos[1]) && Float.isFinite(pos[2]))
                    clip.setPosition(pos[0], pos[1], pos[2]);
                else gesture.report(tr("invalid_position"));
            }
            gesture.observe("position", changed);
            var yaw = new ImFloat(clip.getYawDeg());
            PropertyRow.field(tr("yaw"));
            changed = ImGui.inputFloat("##spawnYaw", yaw);
            if (changed) {
                if (Float.isFinite(yaw.get())) clip.setYawDeg(yaw.get());
                else gesture.report(tr("invalid_yaw"));
            }
            gesture.observe("yaw", changed);
            float[] pitch = {clip.getPitchDeg()};
            PropertyRow.field(tr("pitch"));
            changed = ImGui.sliderFloat("##spawnPitch", pitch, -90, 90);
            if (changed) clip.setPitchDeg(pitch[0]);
            gesture.observe("pitch", changed);
            var roll = new ImFloat(clip.getRollDeg());
            PropertyRow.field(ActorPropertyAdapterI18n.tr("gui.director.actor.spawn_edit.roll"));
            changed = ImGui.inputFloat("##spawnRoll", roll);
            if (changed) {
                if (Float.isFinite(roll.get())) clip.setRollDeg(roll.get());
                else gesture.report(tr("invalid_roll"));
            }
            gesture.observe("roll", changed);
            ImGui.endDisabled();
            ImGui.beginDisabled(keyed);
            float[] scale = {clip.getScale().x, clip.getScale().y, clip.getScale().z};
            PropertyRow.field(ActorPropertyAdapterI18n.tr("gui.director.actor.clip_inspector.scale"));
            changed = ImGui.inputFloat3("##spawnScale", scale);
            if (changed) {
                if (java.util.stream.IntStream.range(0, 3).allMatch(axis -> Float.isFinite(scale[axis]) && scale[axis] >= .01f && scale[axis] <= 100))
                    clip.setScale(scale[0], scale[1], scale[2]);
                else gesture.report(ActorPropertyAdapterI18n.tr("gui.director.actor.spawn_edit.invalid_scale"));
            }
            gesture.observe("scale", changed);
            ImGui.endDisabled();
            if (keyed) ImGui.textWrapped(tr("keyed_hint"));
            PropertyRow.label(tr("visible"));
            changed = ImGui.checkbox("##spawnVisible", clip.isVisibleOnSpawn());
            if (changed) clip.setVisibleOnSpawn(!clip.isVisibleOnSpawn());
            gesture.observe("visible", changed);
        }
        com.director.ui.properties.Card.end();
        if (com.director.ui.properties.Card.begin("spawn.anim", tr("section_appearance_anim"), false)) {
            com.director.ui.properties.actor.ActorSpawnPresetPropertyUI.render(source, clip, gesture);
            com.director.ui.properties.actor.ActorAnimationBlendPropertyUI.render(source, clip.getBlendSettings(), clip::setBlendSettings, gesture);
        }
        com.director.ui.properties.Card.end();
        gesture.end();
        ownedIntervals.renderLookIntervals(source);
        renderStateIntervals(source);
        renderActionIntervals(source);
        renderPoseIntervals(source);
        var navigation = com.director.ui.properties.actor.ActorCoordinationPanel.render(source);
        com.director.ui.properties.actor.ActorCoordinationPanel.navigate(source, navigation);
        com.director.ui.properties.actor.ActorSpawnPresetPropertyUI.renderIndependentAction(source);
        com.director.ui.properties.actor.ActorRootKeyframePropertyUI.render(source);
        return false;
    }

    private void renderSelectedInterval(EntitySpawnClip source, EntityClip interval) {
        ImGui.pushID(interval.getId().toString());
        try {
            switch (interval) {
                case EntityLookAtClip look -> lookInspector.renderInterval(look, source);
                case EntityStateClip state -> stateInspectors.computeIfAbsent(state, ignored -> new EntityStateClipPropertyAdapter())
                        .renderInterval(state, source);
                case ActorActionClip action -> actionInspectors.computeIfAbsent(action, ignored -> new ActorActionClipPropertyAdapter())
                        .renderInterval(action, source);
                case ActorPoseClip pose -> poseInspectors.computeIfAbsent(pose, ignored -> new ActorPoseClipPropertyAdapter())
                        .renderInterval(pose, source);
                default -> { }
            }
            ownedIntervals.renderRange(source, interval);
        } finally {
            ImGui.popID();
        }
    }

    private void renderStateIntervals(EntitySpawnClip source) {
        var states = source.getStateIntervals();
        if (states.isEmpty() || !ImGui.collapsingHeader(
                ActorPropertyAdapterI18n.tr("gui.director.actor.state_edit.intervals") + "##spawnStates")) return;
        for (var state : states) {
            ImGui.pushID(state.getId().toString());
            stateInspectors.computeIfAbsent(state, ignored -> new EntityStateClipPropertyAdapter())
                    .renderInterval(state, source);
            ownedIntervals.renderRange(source, state);
            ImGui.separator();
            ImGui.popID();
        }
    }
    private void renderActionIntervals(EntitySpawnClip source) {
        var actions = source.getActionIntervals();
        if (actions.isEmpty() || !ImGui.collapsingHeader(
                ActorPropertyAdapterI18n.tr("gui.director.actor.behavior.intervals") + "##spawnActions")) return;
        for (var action : actions) {
            ImGui.pushID(action.getId().toString());
            actionInspectors.computeIfAbsent(action, ignored -> new ActorActionClipPropertyAdapter())
                    .renderInterval(action, source);
            ownedIntervals.renderRange(source, action);
            ImGui.separator();
            ImGui.popID();
        }
    }
    private void renderPoseIntervals(EntitySpawnClip source) {
        var poses = source.getPoseIntervals();
        if (poses.isEmpty() || !ImGui.collapsingHeader(
                ActorPropertyAdapterI18n.tr("gui.director.actor.pose_edit.intervals") + "##spawnPoses")) return;
        for (var pose : poses) {
            ImGui.pushID(pose.getId().toString());
            poseInspectors.computeIfAbsent(pose, ignored -> new ActorPoseClipPropertyAdapter())
                    .renderInterval(pose, source);
            ownedIntervals.renderRange(source, pose);
            ImGui.separator();
            ImGui.popID();
        }
    }
}
