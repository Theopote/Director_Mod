package com.director.ui.properties.adapters;

import com.director.core.DirectorServices;
import com.director.i18n.ActorPropertyAdapterI18n;
import com.director.i18n.DirectorLang;
import com.director.i18n.TimelinePropertyAdapterI18n;
import com.director.timeline.model.TimelineTrack;
import com.director.timeline.model.TrackType;
import com.director.ui.actor.track.ActorTrackClipAuthoringService;
import com.director.ui.actor.track.ActorTrackClipKind;
import com.director.ui.feedback.InlineNotice;
import com.director.ui.properties.Card;
import com.director.ui.properties.IPropertyAdapter;
import com.director.ui.properties.PropertyRow;
import com.director.ui.properties.actor.ActorPathMovementPropertyUI;
import com.director.ui.theme.UITheme;
import com.director.ui.timeline.commands.RenameTrackCommand;
import com.director.ui.timeline.commands.TimelineCommandBridge;
import com.director.ui.timeline.commands.ToggleTrackLockCommand;
import com.director.ui.timeline.commands.ToggleTrackMuteCommand;
import com.director.ui.timeline.interaction.ActionBrushState;
import imgui.ImGui;
import imgui.flag.ImGuiInputTextFlags;
import imgui.type.ImString;

public final class ActorTrackPropertyAdapter implements IPropertyAdapter<TimelineTrack> {
    private final InlineNotice createNotice = new InlineNotice();
    private final ImString trackNameBuffer = new ImString("", 256);
    private TimelineTrack lastTrack;
    @Override
    public Class<TimelineTrack> getTargetType() {
        return TimelineTrack.class;
    }

    @Override
    public boolean supports(Object target) {
        return target instanceof TimelineTrack track && track.getType() == TrackType.ACTOR;
    }

    @Override
    public boolean renderProperties(TimelineTrack track) {
        var model = DirectorServices.get().containerTimeline().getTimelineModel();
        if (model == null) return false;
        UITheme.title(ActorPropertyAdapterI18n.tr("gui.director.actor.track.title"));
        if (Card.begin("actorTrack.basic", ActorPropertyAdapterI18n.tr("gui.director.actor.track.section_basic"))) {
        if (lastTrack != track) {
            trackNameBuffer.set(track.getName() != null ? track.getName() : "");
            lastTrack = track;
        }
        ImGui.beginDisabled(track.isLocked());
        PropertyRow.field(TimelinePropertyAdapterI18n.tr(DirectorLang.Properties.AdapterTimelineTrack.TRACK_NAME));
        ImGui.inputText("##actor_track_track_name", trackNameBuffer);
        boolean trackNameActive = ImGui.isItemActive();
        if (ImGui.isItemDeactivatedAfterEdit()) {
            String stripped = trackNameBuffer.get() == null ? "" : trackNameBuffer.get().strip();
            if (!stripped.isBlank() && !stripped.equals(track.getName())) {
                TimelineCommandBridge.execute(new RenameTrackCommand(model, track, stripped));
            } else {
                trackNameBuffer.set(track.getName() != null ? track.getName() : "");
            }
        } else if (!trackNameActive && track.getName() != null && !track.getName().equals(trackNameBuffer.get())) {
            trackNameBuffer.set(track.getName());
        }
        ImGui.endDisabled();
        PropertyRow.label(ActorPropertyAdapterI18n.tr("gui.director.actor.track.mute"));
        if (ImGui.checkbox("##actor_track_mute", track.isMuted())) {
            TimelineCommandBridge.execute(new ToggleTrackMuteCommand(model, track));
        }
        PropertyRow.label(ActorPropertyAdapterI18n.tr("gui.director.actor.track.lock"));
        if (ImGui.checkbox("##actor_track_lock", track.isLocked())) {
            TimelineCommandBridge.execute(new ToggleTrackLockCommand(model, track));
        }
        }
        Card.end();
        var payload = track.getActorTrackPayload();
        var actor = payload == null || payload.getActorRef() == null ? null
                : com.director.actor.ActorRegistryManager.getInstance().getActor(payload.getActorRef().getActorId()).orElse(null);
        if (actor == null) {
            ImGui.textWrapped(ActorPropertyAdapterI18n.tr(payload == null || payload.getActorRef() == null
                    ? "gui.director.actor.track.unbound" : "gui.director.actor.track.missing_actor"));
            return false;
        }
        if (Card.begin("actorTrack.actor", ActorPropertyAdapterI18n.tr("gui.director.actor.track.section_actor"))) {
        ImGui.textWrapped(ActorPropertyAdapterI18n.tr("gui.director.actor.track.bound_actor", actor.getName()));
        if (ImGui.button(ActorPropertyAdapterI18n.tr("gui.director.actor.track.inspect"))) {
            com.director.ui.actor.selection.ActorSelectionHub.selectActor(actor.getActorId());
            com.director.ui.properties.PropertyContextService.get().inspectActorObject(actor);
        }
        }
        Card.end();
        // Creation entries grouped by creative category (Presence / Performance / Interaction)
        if (Card.begin("actorTrack.create.presence", ActorPropertyAdapterI18n.tr("gui.director.actor.track.category_presence"))) {
            ImGui.textWrapped(ActorPropertyAdapterI18n.tr("gui.director.actor.track.create_at_playhead"));
            String blocked = ActorTrackClipAuthoringService.getInstance().creationBlockReason(model, track);
            ImGui.beginDisabled(blocked != null);
            var service = ActorTrackClipAuthoringService.getInstance();
            if (ImGui.button(TimelinePropertyAdapterI18n.tr(DirectorLang.Properties.AdapterTimelineTrack.ACTOR_CLIP_TRANSFORM)
                    + "##actorTrackTransform", -1f, UITheme.Spacing.BUTTON_HEIGHT)) {
                if (service.openTransformInspector(model, track)) createNotice.clear();
                else createNotice.show(track, InlineNotice.Level.WARNING, refusalText(service.lastRefusal()));
            }
            if (ImGui.isItemHovered(imgui.flag.ImGuiHoveredFlags.AllowWhenDisabled)) {
                ImGui.setTooltip(TimelinePropertyAdapterI18n.tr(
                        DirectorLang.Properties.AdapterTimelineTrack.ACTOR_CLIP_TRANSFORM_TOOLTIP));
            }
            ImGui.endDisabled();
            if (blocked != null) InlineNotice.drawReason(refusalText(blocked));
            else createNotice.render(track);
        }
        Card.end();
        if (Card.begin("actorTrack.create.performance", ActorPropertyAdapterI18n.tr("gui.director.actor.track.category_performance"))) {
            ImGui.textDisabled(ActorPropertyAdapterI18n.tr("gui.director.actor.track.current_brush",
                    ActorPropertyAdapterI18n.actionSemanticLabel(ActionBrushState.get())));
            String blocked = ActorTrackClipAuthoringService.getInstance().creationBlockReason(model, track);
            ImGui.beginDisabled(blocked != null);
            if (ImGui.beginTable("##actorTrackPerfGrid", 2, imgui.flag.ImGuiTableFlags.SizingStretchSame)) {
                for (var kind : new ActorTrackClipKind[]{ActorTrackClipKind.ACTION, ActorTrackClipKind.POSE, ActorTrackClipKind.STATE}) {
                    ImGui.tableNextColumn();
                    renderActorClipButton(track, kind);
                }
                ImGui.endTable();
            }
            ImGui.endDisabled();
            ActorPathMovementPropertyUI.render(actor.getActorId());
        }
        Card.end();
        if (Card.begin("actorTrack.create.interaction", ActorPropertyAdapterI18n.tr("gui.director.actor.track.category_interaction"))) {
            String blocked = ActorTrackClipAuthoringService.getInstance().creationBlockReason(model, track);
            ImGui.beginDisabled(blocked != null);
            renderActorClipButton(track, ActorTrackClipKind.LOOK_AT_CAMERA);
            ImGui.endDisabled();
        }
        Card.end();
        return false;
    }

    private boolean renderActorClipButton(TimelineTrack track, ActorTrackClipKind kind) {
        String label;
        String tooltip;
        switch (kind) {
            case LOOK_AT_CAMERA:
                label = TimelinePropertyAdapterI18n.tr(DirectorLang.Properties.AdapterTimelineTrack.ACTOR_CLIP_LOOK_AT);
                tooltip = TimelinePropertyAdapterI18n.tr(DirectorLang.Properties.AdapterTimelineTrack.ACTOR_CLIP_LOOK_AT_TOOLTIP);
                break;
            case ACTION:
                label = TimelinePropertyAdapterI18n.tr(DirectorLang.Properties.AdapterTimelineTrack.ACTOR_CLIP_ACTION);
                tooltip = TimelinePropertyAdapterI18n.tr(DirectorLang.Properties.AdapterTimelineTrack.ACTOR_CLIP_ACTION_TOOLTIP);
                break;
            case POSE:
                label = TimelinePropertyAdapterI18n.tr(DirectorLang.Properties.AdapterTimelineTrack.ACTOR_CLIP_POSE);
                tooltip = TimelinePropertyAdapterI18n.tr(DirectorLang.Properties.AdapterTimelineTrack.ACTOR_CLIP_POSE_TOOLTIP);
                break;
            case STATE:
                label = TimelinePropertyAdapterI18n.tr(DirectorLang.Properties.AdapterTimelineTrack.ACTOR_CLIP_STATE);
                tooltip = TimelinePropertyAdapterI18n.tr(DirectorLang.Properties.AdapterTimelineTrack.ACTOR_CLIP_STATE_TOOLTIP);
                break;
            default:
                throw new IllegalStateException("Unhandled ActorTrackClipKind: " + kind);
        }

        if (ImGui.button(label + "##actorTrackCreate" + kind, -1f, UITheme.Spacing.BUTTON_HEIGHT)) {
            var service = ActorTrackClipAuthoringService.getInstance();
            var model = DirectorServices.get().containerTimeline().getTimelineModel();
            var clip = service.createClip(track, kind, ActionBrushState.get());
            if (clip == null) {
                createNotice.show(track, InlineNotice.Level.WARNING, refusalText(service.lastRefusal()));
            } else {
                createNotice.clear();
                service.focusCreatedInterval(model, clip);
            }
            return clip != null;
        }
        if (ImGui.isItemHovered(imgui.flag.ImGuiHoveredFlags.AllowWhenDisabled)) {
            ImGui.setTooltip(tooltip);
        }
        return false;
    }

    private static String refusalText(String key) {
        if (key == null || key.isBlank()) return ActorPropertyAdapterI18n.tr("gui.director.actor.track.create_rejected");
        String text = ActorPropertyAdapterI18n.tr(key);
        return text == null || text.isBlank() || text.equals(key)
                ? ActorPropertyAdapterI18n.tr("gui.director.actor.track.create_rejected") : text;
    }
}
