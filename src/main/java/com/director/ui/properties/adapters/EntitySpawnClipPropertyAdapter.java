package com.director.ui.properties.adapters;

import com.director.i18n.ActorPropertyAdapterI18n;
import com.director.ui.properties.IPropertyAdapter;
import com.director.ui.properties.PropertyRow;
import com.director.ui.properties.PropertyContextService;
import com.director.ui.properties.actor.ActorClipInspectorGesture;
import com.director.timeline.model.entity.EntitySpawnClip;
import com.director.timeline.model.entity.EntityClip;
import com.director.timeline.model.entity.EntityLookAtClip;
import com.director.timeline.model.entity.EntityDialogueClip;
import com.director.timeline.model.entity.EntityStateClip;
import com.director.timeline.model.entity.ActorActionClip;
import com.director.timeline.model.entity.ActorPoseClip;
import imgui.ImGui;

public class EntitySpawnClipPropertyAdapter implements IPropertyAdapter<EntitySpawnClip> {
    private final com.director.ui.properties.actor.ActorOwnedIntervalsPropertyUI ownedIntervals =
            new com.director.ui.properties.actor.ActorOwnedIntervalsPropertyUI();
    private final java.util.Map<com.director.timeline.model.entity.EntityStateClip, EntityStateClipPropertyAdapter> stateInspectors =
            new java.util.IdentityHashMap<>();
    private final java.util.Map<EntityDialogueClip, EntityDialogueClipPropertyAdapter> dialogueInspectors =
            new java.util.IdentityHashMap<>();
    private final java.util.Map<com.director.timeline.model.entity.ActorActionClip, ActorActionClipPropertyAdapter> actionInspectors =
            new java.util.IdentityHashMap<>();
    private final java.util.Map<com.director.timeline.model.entity.ActorPoseClip, ActorPoseClipPropertyAdapter> poseInspectors =
            new java.util.IdentityHashMap<>();
    private final ActorClipInspectorGesture gesture = new ActorClipInspectorGesture();
    private final EntityLookAtClipPropertyAdapter lookInspector = new EntityLookAtClipPropertyAdapter();
    private final com.director.ui.feedback.InlineNotice hubNotice = new com.director.ui.feedback.InlineNotice();
    private enum ExtraPage { NONE, COORDINATION, INDEPENDENT, ROOT }
    private ExtraPage extraPage = ExtraPage.NONE;
    private java.util.UUID extraOwner;
    @Override public Class<EntitySpawnClip> getTargetType() { return EntitySpawnClip.class; }
    private String tr(String key) { return ActorPropertyAdapterI18n.tr("gui.director.actor.spawn_edit."+key); }
    private String tr(String key, Object... args) { return ActorPropertyAdapterI18n.tr("gui.director.actor.spawn_edit."+key, args); }
    @Override public boolean renderProperties(EntitySpawnClip source) {
        var context = PropertyContextService.get();
        ownedIntervals.retain(source);
        stateInspectors.keySet().retainAll(source.getStateIntervals());
        dialogueInspectors.keySet().retainAll(source.getDialogueIntervals());
        actionInspectors.keySet().retainAll(source.getActionIntervals());
        poseInspectors.keySet().retainAll(source.getPoseIntervals());
        if (extraOwner == null || !extraOwner.equals(source.getId())) {
            extraOwner = source.getId();
            extraPage = ExtraPage.NONE;
        }
        var timeline = com.director.core.DirectorServices.isInitialized()
                ? com.director.core.DirectorServices.get().containerTimeline().getTimelineModel() : null;
        var ownerTrack = source.getTimelineClip() == null ? null : source.getTimelineClip().getParentTrack();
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
        com.director.ui.properties.actor.ActorPanelChrome.status(timeline, ownerTrack, null, false);
        var draft = gesture.begin(source);
        if (!(draft instanceof EntitySpawnClip clip)) { gesture.end(); return false; }
        ImGui.textDisabled(ActorPropertyAdapterI18n.tr("gui.director.actor.spawn_edit.subtitle"));
        if (com.director.ui.properties.Card.begin("spawn.time", tr("section_time"))) {
            float[] range = {clip.getStartTime(), clip.getEndTime()};
            PropertyRow.field(tr("time_range"));
            boolean changed = ImGui.dragFloat2("##spawnRange", range, 0.05f, 0f, 0f, "%.2f s");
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
            boolean changed = ImGui.dragFloat3("##spawnPosition", pos, 0.1f, 0f, 0f, "%.2f");
            if (changed) {
                if (Float.isFinite(pos[0]) && Float.isFinite(pos[1]) && Float.isFinite(pos[2]))
                    clip.setPosition(pos[0], pos[1], pos[2]);
                else gesture.report(tr("invalid_position"));
            }
            gesture.observe("position", changed);
            ImGui.endDisabled();
            renderPoseLock(routeLocked, keyed);
            ImGui.beginDisabled(routeLocked || keyed);
            changed = degreeSlider("yaw", "##spawnYaw", clip.getYawDeg(), -180f, 180f, "invalid_yaw", clip::setYawDeg);
            gesture.observe("yaw", changed);
            changed = degreeSlider("pitch", "##spawnPitch", clip.getPitchDeg(), -90f, 90f, null, clip::setPitchDeg);
            gesture.observe("pitch", changed);
            changed = degreeSlider("roll", "##spawnRoll", clip.getRollDeg(), -180f, 180f, "invalid_roll", clip::setRollDeg);
            gesture.observe("roll", changed);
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
        renderPerformanceHub(source, timeline, ownerTrack);
        renderIntervalList(source, timeline);
        return false;
    }

    /**
     * F.1-B: Creative-intent performance navigation hub on the Spawn inspector.
     * Shows concise status + Edit / Add entries for all 6 performance categories without
     * duplicating editors or misrepresenting independent track clips as Spawn-owned data.
     */
    private void renderPerformanceHub(EntitySpawnClip source,
                                      com.director.timeline.model.TimelineModel timeline,
                                      com.director.timeline.model.TimelineTrack ownerTrack) {
        if (!com.director.ui.properties.Card.begin("spawn.performance_hub", tr("hub_title"), true)) {
            com.director.ui.properties.Card.end();
            return;
        }
        try {
            hubNotice.render(source);
            var payload = ownerTrack != null ? ownerTrack.getActorTrackPayload() : null;
            var service = com.director.ui.actor.track.ActorTrackClipAuthoringService.getInstance();
            String blocked = service.creationBlockReason(timeline, ownerTrack);
            boolean readOnly = blocked != null;

            // Gather overlapping track-level clips (clearly distinguished from Spawn-owned intervals)
            var routes = new java.util.ArrayList<com.director.timeline.model.entity.ActorRouteClip>();
            var sounds = new java.util.ArrayList<com.director.timeline.model.entity.EntityActionClip>();
            var relations = new java.util.ArrayList<com.director.timeline.model.entity.ActorRelationClip>();
            int trackAnims = 0;
            if (payload != null) {
                for (EntityClip c : payload.getClips()) {
                    if (c.getEndTime() < source.getStartTime() - 1e-4f || c.getStartTime() > source.getEndTime() + 1e-4f) continue;
                    if (c instanceof com.director.timeline.model.entity.ActorRouteClip r) routes.add(r);
                    else if (c instanceof com.director.timeline.model.entity.ActorRelationClip rel) relations.add(rel);
                    else if (c instanceof com.director.timeline.model.entity.EntityAnimationClip) trackAnims++;
                    else if (c instanceof com.director.timeline.model.entity.EntityActionClip act
                            && act.getActionType() == com.director.timeline.model.entity.EntityActionClip.ActionType.PLAY_SOUND) {
                        sounds.add(act);
                    }
                }
            }
            float currentTime = timeline == null ? Float.NaN : timeline.getCurrentTime();
            var spawnCtx = com.director.ui.properties.actor.ActorSpawnContextSummary
                    .summarize(payload, source, currentTime);
            var props = spawnCtx.ownedProps();

            // F-UX-02: Show Spawn ordinal when actor has multiple Spawns
            if (spawnCtx.isMultiSpawn()) {
                ImGui.textDisabled(tr("hub_spawn_ordinal", spawnCtx.spawnIndex(), spawnCtx.totalSpawns()));
            }

            // F-UX-03: Surface live root position control directly from captured ActorPoseFeedback
            if (spawnCtx.playheadInsideSpawn() && payload != null && payload.getActorRef() != null) {
                var feedback = com.director.actor.runtime.ActorRuntimeController.getInstance()
                        .poseFeedback(timeline, payload.getActorRef().getActorId());
                if (feedback != null) {
                    var rootSummary = com.director.actor.runtime.ActorControlAttribution
                            .rootControlSummary(feedback, !routes.isEmpty());
                    ImGui.textDisabled(tr("hub_root_control", rootSummary.label()));
                    if (rootSummary.hasExplanation()) {
                        com.director.ui.feedback.InlineNotice.draw(
                                com.director.ui.feedback.InlineNotice.Level.INFO,
                                ActorPropertyAdapterI18n.tr(rootSummary.explanationKey()));
                    }
                }
            }

            int actionCount = source.getActionIntervals().size() + trackAnims
                    + (source.getPreset() != null ? 1 : 0) + (source.getSecondaryPreset() != null ? 1 : 0);
            int lookCount = source.getLookTargets().size();

            if (ImGui.beginTable("##spawnPerfHubTable", 3,
                    imgui.flag.ImGuiTableFlags.SizingStretchProp | imgui.flag.ImGuiTableFlags.BordersInnerH)) {
                ImGui.tableSetupColumn("cat", imgui.flag.ImGuiTableColumnFlags.WidthStretch, 1.0f);
                ImGui.tableSetupColumn("status", imgui.flag.ImGuiTableColumnFlags.WidthStretch, 0.9f);
                ImGui.tableSetupColumn("act", imgui.flag.ImGuiTableColumnFlags.WidthFixed, 92f);

                // 1. Movement Path (track-level ActorRouteClip)
                hubRow(tr("hub_path"),
                        routes.isEmpty() ? tr("hub_none") : tr("hub_count_route", routes.size()),
                        tr("hub_path_tip"), !routes.isEmpty(), !readOnly, "hubPath",
                        () -> selectTrackClip(timeline, routes.getFirst()),
                        () -> {
                            if (payload != null && payload.getActorRef() != null) {
                                com.director.ui.actor.selection.ActorSelectionHub.selectActor(payload.getActorRef().getActorId());
                                if (com.director.core.DirectorServices.isInitialized() && ownerTrack != null) {
                                    timeline.selectItem(ownerTrack, false);
                                    com.director.core.DirectorServices.get().uiSelection().selectTrack(ownerTrack);
                                    PropertyContextService.get().onTimelineSelectionChanged(ownerTrack);
                                }
                                hubNotice.show(source, com.director.ui.feedback.InlineNotice.Level.INFO, tr("hub_path_opened"));
                            }
                        });

                // 2. Actions & Animations (Spawn-owned ActorActionClip / preset)
                hubRow(tr("hub_action"),
                        actionCount == 0 ? tr("hub_none") : tr("hub_count_item", actionCount),
                        tr("hub_action_tip"), !source.getActionIntervals().isEmpty(), !readOnly, "hubAction",
                        () -> PropertyContextService.get().inspectActorInterval(source, source.getActionIntervals().getFirst()),
                        () -> {
                            ensurePlayheadInsideSpawn(timeline, source);
                            var created = service.createClip(timeline, ownerTrack,
                                    com.director.ui.actor.track.ActorTrackClipKind.ACTION,
                                    com.director.actor.action.ActorActionType.DANCE);
                            if (created != null && service.lastCreatedInterval() != null) {
                                PropertyContextService.get().inspectActorInterval(source, service.lastCreatedInterval());
                                hubNotice.show(source, com.director.ui.feedback.InlineNotice.Level.INFO, tr("hub_created_action"));
                            } else {
                                hubNotice.show(source, com.director.ui.feedback.InlineNotice.Level.WARNING,
                                        ActorPropertyAdapterI18n.tr(service.lastRefusal()));
                            }
                        });

                // 3. Look-At (Spawn-owned EntityLookAtClip)
                hubRow(tr("hub_lookat"),
                        lookCount == 0 ? tr("hub_none") : tr("hub_count_item", lookCount),
                        tr("hub_lookat_tip"), lookCount > 0, !readOnly, "hubLookAt",
                        () -> PropertyContextService.get().inspectActorInterval(source, source.getLookTargets().getFirst()),
                        () -> {
                            ensurePlayheadInsideSpawn(timeline, source);
                            var created = service.createClip(timeline, ownerTrack,
                                    com.director.ui.actor.track.ActorTrackClipKind.LOOK_AT_CAMERA, null);
                            if (created != null && service.lastCreatedInterval() != null) {
                                PropertyContextService.get().inspectActorInterval(source, service.lastCreatedInterval());
                                hubNotice.show(source, com.director.ui.feedback.InlineNotice.Level.INFO, tr("hub_created_lookat"));
                            } else {
                                hubNotice.show(source, com.director.ui.feedback.InlineNotice.Level.WARNING,
                                        ActorPropertyAdapterI18n.tr(service.lastRefusal()));
                            }
                        });

                // 4. Props (Spawn-scoped track-level EntityActionClip — F-UX-02)
                String propStatus;
                String propTip = tr("hub_prop_tip");
                if (props.isEmpty()) {
                    propStatus = spawnCtx.isMultiSpawn() ? tr("hub_prop_none_this_spawn") : tr("hub_none");
                    if (spawnCtx.otherSpawnPropCount() > 0) {
                        propTip = tr("hub_prop_other_spawn_tip", spawnCtx.otherSpawnPropCount());
                    }
                } else {
                    propStatus = summarizeProp(props);
                }
                hubRow(tr("hub_prop"), propStatus, propTip, !props.isEmpty(), !readOnly, "hubProp",
                        () -> selectTrackClip(timeline, props.getFirst()),
                        () -> {
                            ensurePlayheadInsideSpawn(timeline, source);
                            var created = service.createPropEvent(timeline, ownerTrack,
                                    com.director.timeline.model.entity.EntityActionClip.ActionType.ATTACH_PROP);
                            if (created != null) {
                                service.focusCreatedPropEvent(timeline, created);
                                hubNotice.show(source, com.director.ui.feedback.InlineNotice.Level.INFO, tr("hub_created_prop"));
                            } else {
                                hubNotice.show(source, com.director.ui.feedback.InlineNotice.Level.WARNING,
                                        ActorPropertyAdapterI18n.tr(service.lastRefusal()));
                            }
                        });

                // 5. Sound Events (track-level independent PLAY_SOUND — no bone animation required!)
                hubRow(tr("hub_sound"),
                        sounds.isEmpty() ? tr("hub_none") : tr("hub_count_item", sounds.size()),
                        tr("hub_sound_tip"), !sounds.isEmpty(), !readOnly, "hubSound",
                        () -> selectTrackClip(timeline, sounds.getFirst()),
                        () -> {
                            ensurePlayheadInsideSpawn(timeline, source);
                            var created = service.createSoundEvent(timeline, ownerTrack);
                            if (created != null) {
                                service.focusCreatedSoundEvent(timeline, created);
                                hubNotice.show(source, com.director.ui.feedback.InlineNotice.Level.INFO, tr("hub_created_sound"));
                            } else {
                                hubNotice.show(source, com.director.ui.feedback.InlineNotice.Level.WARNING,
                                        ActorPropertyAdapterI18n.tr(service.lastRefusal()));
                            }
                        });

                // 6. Actor Relations (track-level ActorRelationClip)
                hubRow(tr("hub_relation"),
                        relations.isEmpty() ? tr("hub_none") : tr("hub_count_item", relations.size()),
                        tr("hub_relation_tip"), !relations.isEmpty(), !readOnly, "hubRelation",
                        () -> selectTrackClip(timeline, relations.getFirst()),
                        () -> {
                            ensurePlayheadInsideSpawn(timeline, source);
                            var created = service.createRelation(timeline, ownerTrack);
                            if (created != null) {
                                selectTrackClip(timeline, created.getEntityClip());
                                hubNotice.show(source, com.director.ui.feedback.InlineNotice.Level.INFO, tr("hub_created_relation"));
                            } else {
                                hubNotice.show(source, com.director.ui.feedback.InlineNotice.Level.WARNING,
                                        ActorPropertyAdapterI18n.tr(service.lastRefusal()));
                            }
                        });

                ImGui.endTable();
            }
            if (props.isEmpty() && spawnCtx.otherSpawnPropCount() > 0) {
                com.director.ui.feedback.InlineNotice.draw(
                        com.director.ui.feedback.InlineNotice.Level.INFO,
                        tr("hub_prop_other_spawn_notice", spawnCtx.otherSpawnPropCount()));
            } else if (!spawnCtx.activeHeldProps().isEmpty()) {
                String activeSummary = spawnCtx.activeHeldProps().entrySet().stream()
                        .map(e -> com.director.actor.prop.PropRegistry.getInstance().get(e.getValue().propId())
                                .map(com.director.actor.prop.PropDescriptor::getDisplayName).orElse(e.getValue().propId()))
                        .collect(java.util.stream.Collectors.joining(", "));
                ImGui.textDisabled(tr("hub_prop_active_now", activeSummary));
            }
            ImGui.textDisabled(tr("hub_ownership_note"));
        } finally {
            com.director.ui.properties.Card.end();
        }
    }

    private void hubRow(String label, String status, String tip, boolean canEdit, boolean canAdd,
                        String id, Runnable onEdit, Runnable onAdd) {
        ImGui.tableNextRow();
        ImGui.tableNextColumn();
        ImGui.alignTextToFramePadding();
        ImGui.text(label);
        if (ImGui.isItemHovered()) ImGui.setTooltip(tip);
        ImGui.tableNextColumn();
        ImGui.alignTextToFramePadding();
        ImGui.textDisabled(status);
        ImGui.tableNextColumn();
        ImGui.beginDisabled(!canEdit);
        if (ImGui.button(tr("hub_edit") + "##edit_" + id)) onEdit.run();
        ImGui.endDisabled();
        ImGui.sameLine();
        ImGui.beginDisabled(!canAdd);
        if (ImGui.button("+##add_" + id)) onAdd.run();
        ImGui.endDisabled();
        if (ImGui.isItemHovered(imgui.flag.ImGuiHoveredFlags.AllowWhenDisabled)) ImGui.setTooltip(tip);
    }

    private static void ensurePlayheadInsideSpawn(com.director.timeline.model.TimelineModel timeline, EntitySpawnClip spawn) {
        if (timeline == null || spawn == null) return;
        float t = timeline.getCurrentTime();
        if (t < spawn.getStartTime() || t >= spawn.getEndTime() - 0.05f) {
            timeline.setCurrentTime(spawn.getStartTime());
        }
    }

    private static void selectTrackClip(com.director.timeline.model.TimelineModel timeline, EntityClip clip) {
        if (timeline == null || clip == null || clip.getTimelineClip() == null) return;
        timeline.selectItem(clip.getTimelineClip(), false);
        if (com.director.core.DirectorServices.isInitialized()) {
            com.director.core.DirectorServices.get().uiSelection().selectClip(clip);
        }
        var ctx = PropertyContextService.get();
        ctx.onTimelineSelectionChanged(clip.getTimelineClip());
        ctx.clearActorInterval();
    }

    private String summarizeProp(java.util.List<com.director.timeline.model.entity.EntityActionClip> props) {
        var first = props.getFirst();
        Object rawId = first.getParams().get("propId");
        if (rawId instanceof String id && !id.isBlank()) {
            String display = com.director.actor.prop.PropRegistry.getInstance().get(id)
                    .map(com.director.actor.prop.PropDescriptor::getDisplayName).orElse(id);
            return props.size() == 1 ? display : display + " +" + (props.size() - 1);
        }
        return tr("hub_count_item", props.size());
    }

    private boolean degreeSlider(String labelKey, String id, float current, float min, float max,
                                  String invalidKey, java.util.function.Consumer<Float> apply) {
        float[] value = {current};
        PropertyRow.field(tr(labelKey));
        boolean changed = ImGui.sliderFloat(id, value, min, max, "%.1f°");
        if (com.director.ui.properties.NumericFieldReset.apply(value, 0f)) changed = true;
        com.director.ui.properties.NumericFieldReset.tip("0°");
        if (changed) {
            if (Float.isFinite(value[0])) apply.accept(value[0]);
            else if (invalidKey != null) gesture.report(tr(invalidKey));
        }
        return changed;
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
            rows.addAll(source.getDialogueIntervals());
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
                    case EntityDialogueClip ignored -> "对话气泡";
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
                case EntityDialogueClip dialogue -> dialogueInspectors.computeIfAbsent(dialogue, ignored -> new EntityDialogueClipPropertyAdapter())
                        .renderInterval(dialogue, source);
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
