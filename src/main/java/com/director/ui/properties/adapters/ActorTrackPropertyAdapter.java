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
        boolean busy = model.isPlaying() || model.isScrubbing() || track.isLocked();
        ImGui.beginDisabled(busy);
        var sfBox = new imgui.type.ImBoolean(payload.isSurfaceFollow());
        if (ImGui.checkbox(ActorPropertyAdapterI18n.tr("gui.director.actor.track.surface_follow") + "##actorTrackSurfaceFollow", sfBox)) {
            boolean before = payload.isSurfaceFollow();
            boolean after = sfBox.get();
            com.director.ui.timeline.commands.TimelineCommandBridge.execute(
                    new com.director.ui.timeline.commands.StateChangeCommand(
                            model, "Toggle actor surface follow",
                            () -> payload.setSurfaceFollow(before),
                            () -> payload.setSurfaceFollow(after)));
        }
        ImGui.endDisabled();
        if (ImGui.isItemHovered(imgui.flag.ImGuiHoveredFlags.AllowWhenDisabled)) {
            ImGui.setTooltip(ActorPropertyAdapterI18n.tr("gui.director.actor.track.surface_follow_tip"));
        }
        }
        Card.end();
        if (com.director.ui.properties.actor.ActorPropertyBreadcrumb.render(track, null, null, java.util.List.of())) return false;
        boolean present = payload.isPresentAt(model.getCurrentTime()) && payload.findSpawnClipAt(model.getCurrentTime()) != null;
        com.director.ui.properties.actor.ActorPanelChrome.status(model, track, null, false);
        if (!present) {
            ImGui.textDisabled(ActorPropertyAdapterI18n.tr("gui.director.actor.panel.need_spawn"));
            return false;
        }
        var service = ActorTrackClipAuthoringService.getInstance();
        boolean canOpen = service.canOpenTransformInspector(model, track);
        ImGui.beginDisabled(!canOpen);
        if (ImGui.smallButton(TimelinePropertyAdapterI18n.tr(DirectorLang.Properties.AdapterTimelineTrack.ACTOR_CLIP_TRANSFORM)
                + "##actorTrackTransform")) {
            if (service.openTransformInspector(model, track)) createNotice.clear();
            else createNotice.show(track, InlineNotice.Level.WARNING, refusalText(service.lastRefusal()));
        }
        ImGui.endDisabled();
        if (ImGui.isItemHovered(imgui.flag.ImGuiHoveredFlags.AllowWhenDisabled)) {
            ImGui.setTooltip(canOpen
                    ? TimelinePropertyAdapterI18n.tr(DirectorLang.Properties.AdapterTimelineTrack.ACTOR_CLIP_TRANSFORM_TOOLTIP)
                    : refusalText(service.lastRefusal()));
        }
        String blocked = service.creationBlockReason(model, track);
        if (blocked != null) InlineNotice.drawReason(refusalText(blocked));
        else createNotice.render(track);
        if (Card.begin("actorTrack.create.performance", ActorPropertyAdapterI18n.tr("gui.director.actor.track.category_performance"))) {
            ImGui.beginDisabled(blocked != null);
            renderActionBrush(actor);
            ImGui.sameLine();
            renderActorClipButton(track, ActorTrackClipKind.ACTION);
            if (ImGui.beginTable("##actorTrackPerfGrid", 2, imgui.flag.ImGuiTableFlags.SizingStretchSame)) {
                ImGui.tableNextColumn();
                renderActorClipButton(track, ActorTrackClipKind.POSE);
                ImGui.tableNextColumn();
                renderActorClipButton(track, ActorTrackClipKind.STATE);
        renderActorClipButton(track, ActorTrackClipKind.DIALOGUE);
                ImGui.endTable();
            }
            ImGui.endDisabled();
        }
        Card.end();
        if (Card.begin("actorTrack.create.interaction", ActorPropertyAdapterI18n.tr("gui.director.actor.track.category_interaction"))) {
            ImGui.beginDisabled(blocked != null);
            renderActorClipButton(track, ActorTrackClipKind.LOOK_AT_CAMERA);
            if (ImGui.beginTable("##actorTrackInterGrid", 2, imgui.flag.ImGuiTableFlags.SizingStretchSame)) {
                ImGui.tableNextColumn();
                if (ImGui.button(ActorPropertyAdapterI18n.tr("gui.director.actor.track.create_relation") + "##actorTrackRelation", -1f, 0f)) {
                    var created = service.createRelation(model, track);
                    if (created != null) {
                        createNotice.clear();
                        model.selectItem(created, false);
                        if (com.director.core.DirectorServices.isInitialized()
                                && created.getEntityClip() != null) {
                            com.director.core.DirectorServices.get().uiSelection().selectClip(created.getEntityClip());
                        }
                    } else {
                        createNotice.show(track, InlineNotice.Level.WARNING, refusalText(service.lastRefusal()));
                    }
                }
                if (ImGui.isItemHovered()) {
                    ImGui.setTooltip(ActorPropertyAdapterI18n.tr("gui.director.actor.track.create_relation_tip"));
                }
                ImGui.tableNextColumn();
                if (ImGui.button(ActorPropertyAdapterI18n.tr("gui.director.actor.track.create_prop_event") + "##actorTrackProp", -1f, 0f)) {
                    var created = service.createPropEvent(model, track, com.director.timeline.model.entity.EntityActionClip.ActionType.ATTACH_PROP);
                    if (created != null) {
                        createNotice.clear();
                        model.selectItem(created, false);
                        if (com.director.core.DirectorServices.isInitialized()
                                && created.getEntityClip() != null) {
                            com.director.core.DirectorServices.get().uiSelection().selectClip(created.getEntityClip());
                        }
                    } else {
                        createNotice.show(track, InlineNotice.Level.WARNING, refusalText(service.lastRefusal()));
                    }
                }
                if (ImGui.isItemHovered()) {
                    ImGui.setTooltip(ActorPropertyAdapterI18n.tr("gui.director.actor.track.create_prop_event_tip"));
                }
                ImGui.endTable();
            }
            if (ImGui.button(ActorPropertyAdapterI18n.tr("gui.director.actor.track.create_sound_event") + "##actorTrackSound", -1f, 0f)) {
                var created = service.createSoundEvent(model, track);
                if (created != null) {
                    createNotice.clear();
                    service.focusCreatedSoundEvent(model, created);
                } else {
                    createNotice.show(track, InlineNotice.Level.WARNING, refusalText(service.lastRefusal()));
                }
            }
            if (ImGui.isItemHovered()) {
                ImGui.setTooltip(ActorPropertyAdapterI18n.tr("gui.director.actor.track.create_sound_event_tip"));
            }
            ImGui.endDisabled();
        }
        Card.end();
        var route = com.director.ui.actor.pose.ActorMovementSource.activeRoute(track, model.getCurrentTime());
        String pathTitle = ActorPropertyAdapterI18n.tr("gui.director.actor.path_movement.header");
        if (route != null) {
            pathTitle = pathTitle + " · " + route.getName()
                    + String.format(java.util.Locale.ROOT, " · %.2f–%.2f s", route.getStartTime(), route.getEndTime());
        }
        ActorPathMovementPropertyUI.render(actor.getActorId(), pathTitle);
        return false;
    }

    private void renderActionBrush(com.director.actor.Actor actor) {
        var current = ActionBrushState.get();
        String label = current == null
                ? ActorPropertyAdapterI18n.tr(DirectorLang.Properties.AdapterActor.Common.NONE)
                : ActorPropertyAdapterI18n.actionSemanticLabel(current);
        float width = Math.max(80f, ImGui.getContentRegionAvailX() * 0.46f);
        ImGui.setNextItemWidth(width);
        if (ImGui.beginCombo("##actorTrackBrush", label)) {
            for (var type : com.director.actor.action.ActorActionType.values()) {
                if (!com.director.actor.ActorCapabilities.of(actor).supports(type)) continue;
                if (ImGui.selectable(ActorPropertyAdapterI18n.actionSemanticLabel(type), type == current)) {
                    ActionBrushState.set(type);
                }
            }
            ImGui.endCombo();
        }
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
            case DIALOGUE:
                label = "对话气泡";
                tooltip = "在演员头顶添加对话气泡子片段";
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
