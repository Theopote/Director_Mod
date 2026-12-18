package com.director.ui.properties.adapters;

import com.director.actor.*;
import com.director.actor.action.ActorActionType;
import com.director.i18n.ActorPropertyAdapterI18n;
import com.director.i18n.DirectorLang;
import com.director.ui.properties.IPropertyAdapter;
import com.director.ui.properties.PropertyRow;
import com.director.ui.properties.Card;
import com.director.ui.properties.actor.ActorClipInspectorGesture;
import com.director.ui.theme.Icons;
import com.director.ui.theme.UITheme;
import com.director.timeline.model.entity.ActorActionClip;
import imgui.ImGui;
import imgui.type.ImFloat;

public class ActorActionClipPropertyAdapter implements IPropertyAdapter<ActorActionClip> {
    private final ActorClipInspectorGesture gesture = new ActorClipInspectorGesture();
    @Override public Class<ActorActionClip> getTargetType() { return ActorActionClip.class; }
    @Override public boolean renderProperties(ActorActionClip source) {
        return renderInterval(source, null);
    }

    public boolean renderInterval(ActorActionClip source, com.director.timeline.model.entity.EntitySpawnClip spawn) {
        var draft = gesture.begin(source, spawn);
        if (!(draft instanceof ActorActionClip clip)) { gesture.end(); return false; }
        var wrapper = spawn == null ? source.getTimelineClip() : spawn.getTimelineClip();
        var owner = wrapper == null ? null : wrapper.getParentTrack();
        var payload = owner == null ? null : owner.getActorTrackPayload();
        Actor actor = payload == null || payload.getActorRef() == null ? null
                : ActorRegistryManager.getInstance().getActor(payload.getActorRef().getActorId()).orElse(null);
        UITheme.title(Icons.SMILE + " " + ActorPropertyAdapterI18n.tr(DirectorLang.Properties.AdapterActor.Action.TITLE));
        if (Card.begin("actor_action_clip.section_semantics", ActorPropertyAdapterI18n.tr(DirectorLang.Properties.AdapterActor.Action.SECTION_SEMANTICS))) {
            PropertyRow.field(ActorPropertyAdapterI18n.tr(DirectorLang.Properties.AdapterActor.Action.ACTION_TYPE));
            if (ImGui.beginCombo("##actorActionType", ActorPropertyAdapterI18n.actionSemanticLabel(clip.getActionType()))) {
                for (var type : ActorActionType.values()) {
                    boolean supported = ActorBehaviorCapabilities.supportsAction(actor, type);
                    ImGui.beginDisabled(!supported);
                    String label = ActorPropertyAdapterI18n.actionSemanticLabel(type) + (supported ? ""
                            : ActorPropertyAdapterI18n.tr(DirectorLang.Properties.AdapterActor.Action.NOT_SUPPORTED_SUFFIX));
                    if (ImGui.selectable(label, type == clip.getActionType())) {
                        clip.setActionType(type); gesture.requestCommit();
                    }
                    ImGui.endDisabled();
                    if (!supported && ImGui.isItemHovered(imgui.flag.ImGuiHoveredFlags.AllowWhenDisabled))
                        ImGui.setTooltip(ActorPropertyAdapterI18n.tr(DirectorLang.Properties.AdapterActor.Action.NOT_SUPPORTED_TOOLTIP));
                }
                ImGui.endCombo();
            }
            if (!ActorBehaviorCapabilities.supportsAction(actor, clip.getActionType()))
                ImGui.textWrapped(ActorPropertyAdapterI18n.tr(DirectorLang.Properties.AdapterActor.Action.RIG_WARNING_HINT));
        }
        Card.end();
        if (Card.begin("actor_action_clip.section_intensity", ActorPropertyAdapterI18n.tr(DirectorLang.Properties.AdapterActor.Action.SECTION_INTENSITY))) {
            float[] intensity = {clip.getIntensity()};
            PropertyRow.field(ActorPropertyAdapterI18n.tr(DirectorLang.Properties.AdapterActor.Common.INTENSITY));
            boolean changed = ImGui.sliderFloat("##actorActionIntensity", intensity, 0, 1, "%.2f");
            if (changed) clip.setIntensity(intensity[0]);
            gesture.observe("intensity", changed);
            ImGui.textWrapped(ActorPropertyAdapterI18n.tr("gui.director.actor.behavior.semantics_hint"));
            boolean locomotion=clip.getActionType()==com.director.actor.action.ActorActionType.WALK
                    || clip.getActionType()==com.director.actor.action.ActorActionType.RUN;
            if (locomotion) {
                var model = com.director.core.DirectorServices.get().containerTimeline().getTimelineModel();
                boolean onRoute = owner != null && model != null
                        && com.director.ui.actor.pose.ActorMovementSource.activeRoute(owner, model.getCurrentTime()) != null;
                ImGui.textWrapped(ActorPropertyAdapterI18n.tr(onRoute
                        ? "gui.director.actor.behavior.locomotion_route" : "gui.director.actor.behavior.locomotion_inplace"));
            }
        }
        Card.end();
        if (spawn != null) { gesture.end(); return false; }
        if (Card.begin("actor_action_clip.section_time_edit", ActorPropertyAdapterI18n.tr(DirectorLang.Properties.AdapterActor.Action.SECTION_TIME_EDIT))) {
            float maxStart = Math.max(0f, clip.getEndTime() - 0.1f);
            float[] start = { clip.getStartTime() };
            PropertyRow.field(ActorPropertyAdapterI18n.tr(DirectorLang.Properties.AdapterActor.Common.START_TIME));
            boolean changed = ImGui.dragFloat("##actorActionStart", start, 0.05f, 0f, maxStart, "%.2fs",
                    imgui.flag.ImGuiSliderFlags.AlwaysClamp);
            if (changed) {
                if (Float.isFinite(start[0]) && start[0] >= 0f && clip.getEndTime() - start[0] >= .1f - 1e-5f)
                    clip.setTimeRange(start[0], clip.getEndTime());
                else gesture.report(ActorPropertyAdapterI18n.tr("gui.director.actor.behavior.invalid_time"));
            }
            gesture.observe("start", changed);

            float minEnd = clip.getStartTime() + 0.1f;
            float[] end = { clip.getEndTime() };
            PropertyRow.field(ActorPropertyAdapterI18n.tr(DirectorLang.Properties.AdapterActor.Common.END_TIME));
            changed = ImGui.dragFloat("##actorActionEnd", end, 0.05f, minEnd, Math.max(minEnd + 1f, 10000f), "%.2fs",
                    imgui.flag.ImGuiSliderFlags.AlwaysClamp);
            if (changed) {
                if (Float.isFinite(end[0]) && end[0] - clip.getStartTime() >= .1f - 1e-5f) clip.setTimeRange(clip.getStartTime(), end[0]);
                else gesture.report(ActorPropertyAdapterI18n.tr("gui.director.actor.behavior.invalid_time"));
            }
            gesture.observe("end", changed);
            PropertyRow.value("持续时长", String.format(java.util.Locale.ROOT, "%.2fs", clip.getLength()));
        }
        Card.end();
        gesture.end(); return false;
    }
}
