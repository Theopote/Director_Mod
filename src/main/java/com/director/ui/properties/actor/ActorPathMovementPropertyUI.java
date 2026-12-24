package com.director.ui.properties.actor;

import com.director.actor.path.*;
import com.director.ui.properties.Card;
import com.director.core.DirectorServices;
import com.director.i18n.ActorPropertyAdapterI18n;
import com.director.ui.actor.path.ActorPathEditing;
import imgui.ImGui;
import java.util.UUID;

/** Explicit route authoring entry for the inspected actor. */
public final class ActorPathMovementPropertyUI {
    private static UUID actor, path;
    private static Object scope;
    private static String error = "";
    private ActorPathMovementPropertyUI() {}
    private static String tr(String key) { return ActorPropertyAdapterI18n.tr("gui.director.actor.path_movement." + key); }
    /** Route facts for the transform tool. Authoring stays on the track and route pages. */
    public static void renderSummary(UUID actorId) {
        var model = DirectorServices.get().containerTimeline().getTimelineModel();
        if (!Card.begin("actorPathSummary", tr("header"), true)) { Card.end(); return; }
        try {
            com.director.timeline.model.TimelineTrack owner;
            try {
                owner = model == null ? null
                        : com.director.ui.actor.pose.ActorAnimationAssetEditing.resolveActorTrack(model, actorId);
            } catch (IllegalArgumentException unavailable) {
                ImGui.textWrapped(unavailable.getMessage());
                return;
            }
            if (model != null && owner != null) renderMovementSummary(model, owner);
            else ImGui.textWrapped(tr("place_first"));
        } finally {
            Card.end();
        }
    }
    public static void render(UUID actorId) { render(actorId, null); }
    public static void render(UUID actorId, String title) {
        var model = DirectorServices.get().containerTimeline().getTimelineModel();
        if (!java.util.Objects.equals(actor, actorId) || scope != model) {
            actor = actorId; scope = model; path = null; error = "";
        }
        String heading = title == null || title.isBlank() ? tr("header") : title;
        if (!Card.begin("actorPathMovement", heading, true)) { Card.end(); return; }
        try {
            com.director.timeline.model.TimelineTrack owner;
            try {owner=model==null?null:com.director.ui.actor.pose.ActorAnimationAssetEditing.resolveActorTrack(model,actorId);}
            catch(IllegalArgumentException unavailable) {ImGui.textWrapped(unavailable.getMessage());return;}
            if (model != null && owner != null) renderMovementSummary(model, owner);
            com.director.timeline.model.entity.ActorRouteClip existing = null;
            if (model != null && owner != null) {
                var wrapper = model.getSelectedClip();
                if (wrapper instanceof com.director.timeline.model.entity.EntityTimelineClip entity
                        && entity.getParentTrack() == owner && entity.getEntityClip() instanceof com.director.timeline.model.entity.ActorRouteClip route)
                    existing = route;
                else existing = com.director.ui.actor.pose.ActorMovementSource.activeRoute(owner, model.getCurrentTime());
            }
            if (existing != null) {
                if (existing.isMuted() || model.getCurrentTime() < existing.getStartTime() || model.getCurrentTime() > existing.getEndTime())
                    ImGui.textWrapped(tr("inspected_inactive"));
                float length = com.director.timeline.playback.entity.ActorRouteSampler.computeCurveLength(existing.getWaypoints(), existing.getInterpolationMode());
                boolean once = existing.getLoopMode() == com.director.timeline.model.entity.ActorRouteClip.LoopMode.ONCE;
                ImGui.textWrapped(tr("summary") + String.format("%s · %.2f–%.2f s · %s", existing.getName(), existing.getStartTime(), existing.getEndTime(),
                        ActorPropertyAdapterI18n.routeLoopLabel(existing.getLoopMode())));
                ImGui.textWrapped(tr(once ? "duration_driven" : "speed_driven") + String.format("%.2f blocks/s",
                        once ? length / Math.max(.0001f, existing.getSourceLength()) : existing.getSpeed()));

                if (com.director.ui.actor.pose.ActorMovementSource.transformOverridesRoute(owner, model.getCurrentTime()))
                    ImGui.textWrapped(ActorPropertyAdapterI18n.tr("gui.director.actor.movement.route_conflict"));
                var bound = existing.getSourcePathId() == null ? null : ActorPathLibraryManager.getPath(existing.getSourcePathId());
                if (existing.getSourcePathId() != null && bound == null) ImGui.textWrapped(tr("missing_source"));
                ImGui.textWrapped(tr(bound == null ? "unlinked" : "linked") + (bound == null ? "" : bound.getName()));
                if (bound != null) {
                    int refs = com.director.actor.query.ActorPathReferences.referenceCount(model, bound.getId());
                    if (refs > 1) ImGui.textWrapped(tr("shared_refs") + refs);
                    boolean canUnlink = !model.isPlaying() && !model.isScrubbing() && owner != null
                            && !owner.isLocked() && !owner.isMuted() && !existing.isMuted();
                    ImGui.beginDisabled(!canUnlink);
                    if (ImGui.button(tr("make_unique") + "##routeMakeUnique")) {
                        try {
                            ActorPathEditing.makeIndependent(model, owner, existing);
                            error = "";
                        } catch (RuntimeException failure) {
                            error = failure.getMessage() == null ? "" : failure.getMessage();
                        }
                    }
                    ImGui.endDisabled();
                    if (ImGui.isItemHovered()) ImGui.setTooltip(tr("make_unique_tip"));
                }
            }
            var selected = path == null ? null : ActorPathLibraryManager.getPath(path);
            if (selected == null) path = null;
            if (ImGui.beginCombo(tr("path"), selected == null ? tr("choose") : selected.getName())) {
                try {
                    for (var candidate : ActorPathLibraryManager.getAllPaths())
                        if (ImGui.selectable(candidate.getName() + "##" + candidate.getId(), candidate.getId().equals(path))) {
                            path = candidate.getId(); error = "";

                        }
                } finally { ImGui.endCombo(); }
            }
            if (ActorPathLibraryManager.getAllPaths().isEmpty()) ImGui.textWrapped(tr("empty"));
            boolean available = model != null && !model.isPlaying() && !model.isScrubbing() && owner != null
                    && !owner.isLocked() && !owner.isMuted() && selected != null && selected.getWaypoints().size() >= 2;
            ImGui.beginDisabled(!available);
            if (ImGui.button(tr(existing == null ? "apply" : "switch"))) {
                try {
                    var current = ActorPathLibraryManager.getPath(path);
                    if (current == null) throw new IllegalArgumentException(tr("missing"));
                    com.director.timeline.model.entity.EntityTimelineClip wrapper;
                    if (existing != null) {
                        ActorPathEditing.switchPath(model, owner, existing, current);
                        wrapper = existing.getTimelineClip();
                    } else {
                        wrapper = ActorPathEditing.attach(model, owner, current.getWaypoints(),
                                current.getInterpolationMode(), current.getName(), current.getId(), current.isClosed());
                    }
                    if (model != null && wrapper != null) {
                        model.selectItem(wrapper, false);
                        DirectorServices.get().uiSelection().selectClip(wrapper.getEntityClip());
                        com.director.ui.properties.PropertyContextService.get().onTimelineSelectionChanged(wrapper);
                    }
                    error = "";
                } catch (IllegalArgumentException | IllegalStateException failure) { error = failure.getMessage(); }
            }
            ImGui.endDisabled();
            ImGui.textWrapped(tr("hint"));
            if (owner == null) ImGui.textWrapped(tr("place_first"));
            if (!error.isEmpty()) ImGui.textWrapped(error);
        } finally {
            Card.end();
        }
    }
    private static void renderMovementSummary(com.director.timeline.model.TimelineModel model,
            com.director.timeline.model.TimelineTrack owner) {
        ImGui.textWrapped(tr("context") + owner.getName() + String.format(" · %.2f s", model.getCurrentTime()));
        if (owner.isMuted()) { ImGui.textWrapped(tr("track_muted")); return; }
        var sample = new com.director.timeline.playback.entity.EntityClipSampler(owner.getActorTrackPayload()).sampleSnapshot(model.getCurrentTime());
        if (!sample.active) ImGui.textWrapped(tr("not_present"));
        if (sample.relationEnabled) ImGui.textWrapped(tr("relation_constraint"));
        var route = sample.routeClip;
        if (route != null) {
            ImGui.textWrapped(tr("effective_route") + route.getName());
            var wrapper = route.getTimelineClip();
            if (wrapper != null && wrapper.getParentTrack() == owner && owner.getClips().contains(wrapper)
                    && ImGui.smallButton(tr("inspect_route") + "##inspectEffectiveRoute")) {
                model.selectItem(wrapper, false);
                DirectorServices.get().uiSelection().selectClip(route);
                com.director.ui.properties.PropertyContextService.get().onTimelineSelectionChanged(wrapper);
            }
        } else {
            boolean transform = owner.getActorTrackPayload().findClipsAt(model.getCurrentTime()).stream()
                    .anyMatch(c -> c instanceof com.director.timeline.model.entity.EntityTransformClip && !c.isMuted());
            ImGui.textWrapped(tr(transform ? "effective_transform" : "no_effective_route"));
        }
        ImGui.textWrapped(tr("sample_position") + String.format("%.2f, %.2f, %.2f", sample.position.x, sample.position.y, sample.position.z));
        ImGui.textWrapped(tr("sample_note"));
    }

}
