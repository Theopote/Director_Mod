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
    private enum ExtraPage { NONE, COORDINATION, INDEPENDENT, ROOT }
    private ExtraPage extraPage = ExtraPage.NONE;
    private java.util.UUID extraOwner;
    @Override public Class<EntitySpawnClip> getTargetType() { return EntitySpawnClip.class; }
    private String tr(String key) { return ActorPropertyAdapterI18n.tr("gui.director.actor.spawn_edit."+key); }
    @Override public boolean renderProperties(EntitySpawnClip source) {
        var context = PropertyContextService.get();
        ownedIntervals.retain(source);
        stateInspectors.keySet().retainAll(source.getStateIntervals());
        actionInspectors.keySet().retainAll(source.getActionIntervals());
        poseInspectors.keySet().retainAll(source.getPoseIntervals());
        if (extraOwner == null || !extraOwner.equals(source.getId())) {
            extraOwner = source.getId();
            extraPage = ExtraPage.NONE;
        }
        var interval = context.inspectedActorInterval(source);
        if (interval != null) {
            extraPage = ExtraPage.NONE;
            if (ImGui.button(ActorPropertyAdapterI18n.tr("gui.director.actor.look_interval.back_to_spawn"))) {
                context.clearActorInterval();
            } else {
                renderSelectedInterval(source, interval);
                return false;
            }
        }
        if (extraPage != ExtraPage.NONE) {
            if (ImGui.button(tr("back_extra"))) {
                extraPage = ExtraPage.NONE;
            } else {
                renderExtraPage(source);
                return false;
            }
        }
        var timeline = com.director.core.DirectorServices.isInitialized()
                ? com.director.core.DirectorServices.get().containerTimeline().getTimelineModel() : null;
        var ownerTrack = source.getTimelineClip() == null ? null : source.getTimelineClip().getParentTrack();
        com.director.ui.properties.actor.ActorPanelChrome.status(timeline, ownerTrack, null, false);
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
            boolean routeLocked = com.director.ui.actor.pose.ActorMovementSource.routeOwnsInterval(timeline, ownerTrack);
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
            ImGui.endDisabled();
            renderPoseLock(routeLocked, keyed);
            ImGui.beginDisabled(routeLocked || keyed);
            PropertyRow.label(tr("facing"));
            float gap = ImGui.getStyle().getItemSpacing().x;
            float col = Math.max(36f, (ImGui.getContentRegionAvailX() - gap * 2f) / 3f);
            var yaw = new ImFloat(clip.getYawDeg());
            ImGui.setNextItemWidth(col);
            changed = ImGui.inputFloat("##spawnYaw", yaw);
            if (changed) {
                if (Float.isFinite(yaw.get())) clip.setYawDeg(yaw.get());
                else gesture.report(tr("invalid_yaw"));
            }
            gesture.observe("yaw", changed);
            ImGui.sameLine();
            float[] pitch = {clip.getPitchDeg()};
            ImGui.setNextItemWidth(col);
            changed = ImGui.sliderFloat("##spawnPitch", pitch, -90, 90);
            if (changed) clip.setPitchDeg(pitch[0]);
            gesture.observe("pitch", changed);
            ImGui.sameLine();
            var roll = new ImFloat(clip.getRollDeg());
            ImGui.setNextItemWidth(-1f);
            changed = ImGui.inputFloat("##spawnRoll", roll);
            if (changed) {
                if (Float.isFinite(roll.get())) clip.setRollDeg(roll.get());
                else gesture.report(tr("invalid_roll"));
            }
            gesture.observe("roll", changed);
            if (ImGui.isItemHovered(imgui.flag.ImGuiHoveredFlags.AllowWhenDisabled)) {
                ImGui.setTooltip(tr("yaw") + " · " + tr("pitch") + " · " + ActorPropertyAdapterI18n.tr("gui.director.actor.spawn_edit.roll"));
            }
            ImGui.endDisabled();
            renderPoseLock(routeLocked, keyed);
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
            if (keyed) renderLockLabel(tr("keyed_short"), tr("keyed_hint"));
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
        renderIntervalList(source, timeline);
        return false;
    }

    private void renderPoseLock(boolean routeLocked, boolean keyed) {
        if (routeLocked) renderLockLabel(tr("route_short"), ActorPropertyAdapterI18n.tr("gui.director.actor.movement.route_protected"));
        if (keyed) renderLockLabel(tr("keyed_short"), tr("keyed_hint"));
    }

    private static void renderLockLabel(String label, String tip) {
        ImGui.textDisabled(label);
        if (ImGui.isItemHovered()) ImGui.setTooltip(tip);
    }

    private void renderExtraPage(EntitySpawnClip source) {
        switch (extraPage) {
            case COORDINATION -> {
                var navigation = com.director.ui.properties.actor.ActorCoordinationPanel.render(source);
                com.director.ui.properties.actor.ActorCoordinationPanel.navigate(source, navigation);
            }
            case INDEPENDENT -> com.director.ui.properties.actor.ActorSpawnPresetPropertyUI.renderIndependentAction(source);
            case ROOT -> com.director.ui.properties.actor.ActorRootKeyframePropertyUI.render(source);
            case NONE -> { }
        }
    }

    private void renderIntervalList(EntitySpawnClip source, com.director.timeline.model.TimelineModel timeline) {
        if (!com.director.ui.properties.Card.begin("spawn.intervals", tr("intervals"))) {
            com.director.ui.properties.Card.end();
            return;
        }
        try {
            float time = timeline == null ? Float.NaN : timeline.getCurrentTime();
            var rows = new java.util.ArrayList<EntityClip>();
            rows.addAll(source.getActionIntervals());
            rows.addAll(source.getPoseIntervals());
            rows.addAll(source.getStateIntervals());
            rows.addAll(source.getLookTargets());
            rows.sort((left, right) -> {
                int at = Boolean.compare(covers(right, time), covers(left, time));
                return at != 0 ? at : Float.compare(left.getStartTime(), right.getStartTime());
            });
            if (rows.isEmpty()) ImGui.textDisabled(tr("no_intervals"));
            var context = PropertyContextService.get();
            for (var clip : rows) {
                String type = switch (clip) {
                    case ActorActionClip ignored -> ActorPropertyAdapterI18n.tr("gui.director.properties.adapter.timeline.track.actor_clip_action");
                    case ActorPoseClip ignored -> ActorPropertyAdapterI18n.tr("gui.director.properties.adapter.timeline.track.actor_clip_pose");
                    case EntityStateClip ignored -> ActorPropertyAdapterI18n.tr("gui.director.properties.adapter.timeline.track.actor_clip_state");
                    case EntityLookAtClip ignored -> ActorPropertyAdapterI18n.tr("gui.director.properties.adapter.timeline.track.actor_clip_look_at");
                    default -> clip.getClass().getSimpleName();
                };
                String mark = covers(clip, time) ? " · " + tr("at_playhead") : "";
                String label = type + " · " + clip.getName()
                        + String.format(java.util.Locale.ROOT, " · %.2f–%.2f s", clip.getStartTime(), clip.getEndTime())
                        + mark + "##interval" + clip.getId();
                if (ImGui.selectable(label)) {
                    extraPage = ExtraPage.NONE;
                    context.inspectActorInterval(source, clip);
                }
            }
            if (ImGui.selectable(tr("row_coordination") + "##spawnExtraCoordination")) extraPage = ExtraPage.COORDINATION;
            if (source.getPreset() != null && ImGui.selectable(tr("row_independent") + "##spawnExtraIndependent")) {
                extraPage = ExtraPage.INDEPENDENT;
            }
            if (ImGui.selectable(tr("row_root") + "##spawnExtraRoot")) extraPage = ExtraPage.ROOT;
        } finally {
            com.director.ui.properties.Card.end();
        }
    }

    private static boolean covers(EntityClip clip, float time) {
        return Float.isFinite(time) && time >= clip.getStartTime() - 1e-4f && time <= clip.getEndTime() + 1e-4f;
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

}
