package com.director.ui.properties.adapters;

import com.director.actor.Actor;
import com.director.actor.ActorRegistry;
import com.director.actor.ActorRegistryManager;
import com.director.core.DirectorServices;
import com.director.timeline.model.TimelineModel;
import com.director.i18n.ActorPropertyAdapterI18n;
import com.director.i18n.DirectorLang;
import com.director.timeline.model.entity.ActorRelationClip;
import com.director.ui.properties.IPropertyAdapter;
import com.director.ui.properties.PropertyRow;
import com.director.ui.properties.Card;
import com.director.ui.properties.actor.ActorClipInspectorGesture;
import com.director.actor.ActorBehaviorCapabilities;
import com.director.ui.theme.Icons;
import com.director.ui.theme.UITheme;
import imgui.ImGui;
import imgui.type.ImInt;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;
import java.util.UUID;

public final class ActorRelationClipPropertyAdapter implements IPropertyAdapter<ActorRelationClip> {
    private final ActorClipInspectorGesture gesture = new ActorClipInspectorGesture();
    private static final int MAX_RECENT_TARGETS = 5;
    private final Deque<UUID> recentTargets = new ArrayDeque<>();
    private ActorRegistry recentTargetsRegistry;
    private TimelineModel recentTargetsModel;
    private long recentTargetsProjectRevision;

    @Override
    public Class<ActorRelationClip> getTargetType() {
        return ActorRelationClip.class;
    }

    @Override
    public String getAdapterName() {
        return Icons.TARGET + " " + ActorPropertyAdapterI18n.tr(DirectorLang.Properties.AdapterActor.Relation.ADAPTER_NAME);
    }

    @Override
    public boolean renderProperties(ActorRelationClip source) {
        ActorRegistry registry = ActorRegistryManager.getInstance();
        TimelineModel model = DirectorServices.get().containerTimeline().getTimelineModel();
        long projectRevision = model == null ? 0 : model.getProjectRevision();
        if (recentTargetsRegistry != registry || recentTargetsModel != model
                || recentTargetsProjectRevision != projectRevision) {
            recentTargets.clear();
            recentTargetsRegistry = registry;
            recentTargetsModel = model;
            recentTargetsProjectRevision = projectRevision;
        }
        var draft = gesture.begin(source);
        if (!(draft instanceof ActorRelationClip clip)) { gesture.end(); return false; }

        boolean changed = false;
        UITheme.title(getAdapterName());

        if (Card.begin("actor_relation_clip.section_basic", ActorPropertyAdapterI18n.tr(DirectorLang.Properties.AdapterActor.Common.SECTION_BASIC))) {
            PropertyRow.value(ActorPropertyAdapterI18n.tr(DirectorLang.Properties.AdapterActor.Common.TIME_RANGE),
                    String.format(java.util.Locale.ROOT, "%.2fs → %.2fs", clip.getStartTime(), clip.getEndTime()));
            PropertyRow.value(ActorPropertyAdapterI18n.tr(DirectorLang.Properties.AdapterActor.Common.DURATION),
                    String.format(java.util.Locale.ROOT, "%.2fs", clip.getLength()));
        }
        Card.end();

        if (Card.begin("actor_relation_clip.section_relation", ActorPropertyAdapterI18n.tr(DirectorLang.Properties.AdapterActor.Relation.SECTION_RELATION))) {
            PropertyRow.field(ActorPropertyAdapterI18n.tr(DirectorLang.Properties.AdapterActor.Relation.RELATION_TYPE));
            if (ImGui.beginCombo("##relationType", ActorPropertyAdapterI18n.relationTypeLabels()[clip.getRelationType().ordinal()])) {
                for (var type : ActorRelationClip.RelationType.values()) {
                    boolean supported = ActorBehaviorCapabilities.supportsRelation(type);
                    // UX5-06: unimplemented types stay visible but disabled — never look like normal choices.
                    String label = ActorPropertyAdapterI18n.relationTypeLabels()[type.ordinal()];
                    if (!supported) label = label + " (" + ActorPropertyAdapterI18n.tr("gui.director.actor.behavior.unimplemented") + ")";
                    ImGui.beginDisabled(!supported);
                    if (ImGui.selectable(label, type == clip.getRelationType())) {
                        clip.setRelationType(type); gesture.requestCommit();
                    }
                    ImGui.endDisabled();
                }
                ImGui.endCombo();
            }
            ImGui.textWrapped(ActorPropertyAdapterI18n.tr("gui.director.actor.behavior.relation_runtime_hint"));
            ImGui.textWrapped(ActorPropertyAdapterI18n.tr("gui.director.actor.behavior.relation_ground_hint"));

            ActorRelationClip.RelationType relationType = clip.getRelationType();
            boolean showDistance = relationType == ActorRelationClip.RelationType.FACE_TO_FACE
                    || relationType == ActorRelationClip.RelationType.FOLLOW
                    || relationType == ActorRelationClip.RelationType.CIRCLE_AROUND
                    || relationType == ActorRelationClip.RelationType.RELATIVE_POSITION;
            boolean showAngle = relationType == ActorRelationClip.RelationType.CIRCLE_AROUND
                    || relationType == ActorRelationClip.RelationType.RELATIVE_POSITION;
            boolean showHeight = relationType != ActorRelationClip.RelationType.PASS_OBJECT;
            boolean showLookAt = relationType == ActorRelationClip.RelationType.FACE_TO_FACE
                    || relationType == ActorRelationClip.RelationType.FOLLOW
                    || relationType == ActorRelationClip.RelationType.CIRCLE_AROUND;

            ImGui.beginDisabled(!ActorBehaviorCapabilities.supportsRelation(relationType));
            if (showDistance) {
                float[] distance = {clip.getDistance()};
                PropertyRow.field(ActorPropertyAdapterI18n.tr(DirectorLang.Properties.AdapterActor.Relation.DISTANCE));
                boolean distChanged = ImGui.dragFloat("##relationDistance",
                        distance, 0.1f, ActorRelationClip.MIN_DISTANCE, ActorRelationClip.MAX_DISTANCE, "%.2f m");
                if (com.director.ui.properties.NumericFieldReset.apply(distance, 2.0f)) distChanged = true;
                com.director.ui.properties.NumericFieldReset.hover(
                        ActorPropertyAdapterI18n.tr("gui.director.properties.adapter.actor.relation.distance_tip"), "2.0 m");
                if (distChanged) {
                    clip.setDistance(Math.clamp(distance[0], ActorRelationClip.MIN_DISTANCE, ActorRelationClip.MAX_DISTANCE));
                    changed = true;
                }
                gesture.observe("distance", changed);
                changed = false;
            }

            if (showAngle) {
                float[] angle = {clip.getAngle()};
                PropertyRow.field(ActorPropertyAdapterI18n.tr(DirectorLang.Properties.AdapterActor.Relation.ANGLE));
                boolean angleChanged = ImGui.dragFloat("##relationAngle",
                        angle, 1.0f, ActorRelationClip.MIN_ANGLE, ActorRelationClip.MAX_ANGLE, "%.1f°");
                if (com.director.ui.properties.NumericFieldReset.apply(angle, 0.0f)) angleChanged = true;
                com.director.ui.properties.NumericFieldReset.hover(
                        ActorPropertyAdapterI18n.tr("gui.director.properties.adapter.actor.relation.angle_tip"), "0°");
                if (angleChanged) {
                    clip.setAngle(Math.clamp(angle[0], ActorRelationClip.MIN_ANGLE, ActorRelationClip.MAX_ANGLE));
                    changed = true;
                }
                gesture.observe("angle", changed);
                changed = false;
            }

            if (relationType == ActorRelationClip.RelationType.CIRCLE_AROUND) {
                float[] speed = {clip.getAngularSpeed()};
                PropertyRow.field(ActorPropertyAdapterI18n.tr("gui.director.actor.behavior.angular_speed"));
                boolean speedChanged = ImGui.dragFloat("##relationAngularSpeed",
                        speed, 1.0f, ActorRelationClip.MIN_ANGULAR_SPEED, ActorRelationClip.MAX_ANGULAR_SPEED, "%.1f°/s");
                if (com.director.ui.properties.NumericFieldReset.apply(speed, 30.0f)) speedChanged = true;
                com.director.ui.properties.NumericFieldReset.hover(
                        ActorPropertyAdapterI18n.tr("gui.director.properties.adapter.actor.relation.angular_speed_tip"), "30°/s");
                if (speedChanged) {
                    clip.setAngularSpeed(Math.clamp(speed[0], ActorRelationClip.MIN_ANGULAR_SPEED, ActorRelationClip.MAX_ANGULAR_SPEED));
                }
                gesture.observe("angularSpeed", speedChanged);
            }

            if (showHeight) {
                float[] height = {clip.getHeightOffset()};
                PropertyRow.field(ActorPropertyAdapterI18n.tr(DirectorLang.Properties.AdapterActor.Relation.HEIGHT_OFFSET));
                boolean heightChanged = ImGui.dragFloat("##relationHeight",
                        height, 0.1f, ActorRelationClip.MIN_HEIGHT_OFFSET, ActorRelationClip.MAX_HEIGHT_OFFSET, "%.2f m");
                if (com.director.ui.properties.NumericFieldReset.apply(height, 0.0f)) heightChanged = true;
                com.director.ui.properties.NumericFieldReset.hover(
                        ActorPropertyAdapterI18n.tr("gui.director.properties.adapter.actor.relation.height_tip"), "0 m");
                if (heightChanged) {
                    clip.setHeightOffset(Math.clamp(height[0], ActorRelationClip.MIN_HEIGHT_OFFSET, ActorRelationClip.MAX_HEIGHT_OFFSET));
                    changed = true;
                }
                gesture.observe("height", changed);
                changed = false;
            }

            if (showLookAt) {
                boolean maintainLookAt = clip.isMaintainLookAt();
                PropertyRow.label(ActorPropertyAdapterI18n.tr(DirectorLang.Properties.AdapterActor.Relation.MAINTAIN_LOOK_AT));
                if (ImGui.checkbox("##relationLookAt",
                        maintainLookAt)) {
                    clip.setMaintainLookAt(!maintainLookAt);
                    changed = true;
                }
                gesture.observe("look", changed);
                changed = false;
            }
            ImGui.endDisabled();
        }
        Card.end();

        if (Card.begin("actor_relation_clip.section_target", ActorPropertyAdapterI18n.tr(DirectorLang.Properties.AdapterActor.Relation.SECTION_TARGET))) {
            // Guard against the clip not yet being attached to a track (e.g. during undo/redo).
            var _wrapper  = source.getTimelineClip();
            var _track    = _wrapper  == null ? null : _wrapper.getParentTrack();
            var _payload  = _track    == null ? null : _track.getActorTrackPayload();
            var _actorRef = _payload  == null ? null : _payload.getActorRef();
            UUID selfActorId = _actorRef == null ? null : _actorRef.getActorId();
            List<Actor> actors = new ArrayList<>();
            for (Actor actor : registry.getAllActors()) {
                if (selfActorId == null || !selfActorId.equals(actor.getActorId())) {
                    actors.add(actor);
                }
            }
            String[] labels = new String[actors.size() + 1];
            labels[0] = ActorPropertyAdapterI18n.tr(DirectorLang.Properties.AdapterActor.Relation.TARGET_ACTOR_NONE);

            int selectedIndex = 0;
            UUID currentTarget = clip.getTargetActorId();
            for (int i = 0; i < actors.size(); i++) {
                Actor actor = actors.get(i);
                labels[i + 1] = buildActorLabel(actor);
                if (currentTarget != null && currentTarget.equals(actor.getActorId())) {
                    selectedIndex = i + 1;
                }
            }

            if (renderRecentTargets(clip, actors)) gesture.requestCommit();

            ImInt targetSelection = new ImInt(selectedIndex);
            PropertyRow.field(ActorPropertyAdapterI18n.tr(DirectorLang.Properties.AdapterActor.Relation.TARGET_ACTOR));
            if (ImGui.combo("##relationTargetActor",
                    targetSelection, labels)) {
                int index = targetSelection.get();
                if (index <= 0) {
                    clip.setTargetActorId(null);
                } else {
                    UUID targetActorId = actors.get(index - 1).getActorId();
                    clip.setTargetActorId(targetActorId);
                    pushRecentTarget(targetActorId);
                }
                gesture.requestCommit();
            }

            if (clip.getTargetActorId() != null && findActorById(actors, clip.getTargetActorId()) == null) {
                ImGui.textColored(1f, 0.55f, 0.2f, 1f, ActorPropertyAdapterI18n.tr(
                        "gui.director.properties.adapter.actor.relation.target_missing",
                        clip.getTargetActorId().toString().substring(0, 8)));
            }
        }
        Card.end();

        com.director.ui.properties.actor.ActorRuntimeDiagnosticsUI.render(source);
        gesture.end();
        return false;
    }

    private static String buildActorLabel(Actor actor) {
        if (actor == null) {
            return "";
        }
        String type = ActorPropertyAdapterI18n.actorTypeLabel(actor.getType());
        return actor.getName() + " (" + type + ")";
    }

    private boolean renderRecentTargets(ActorRelationClip clip, List<Actor> availableActors) {
        if (availableActors == null || availableActors.isEmpty() || recentTargets.isEmpty()) {
            return false;
        }

        boolean changed = false;
        ImGui.textDisabled(ActorPropertyAdapterI18n.tr(DirectorLang.Properties.AdapterActor.Relation.RECENT_TARGETS));
        String recentPrefix = ActorPropertyAdapterI18n.tr(DirectorLang.Properties.AdapterActor.Relation.TARGET_RECENT_PREFIX);
        int index = 0;
        for (UUID actorId : recentTargets) {
            Actor actor = findActorById(availableActors, actorId);
            if (actor == null) {
                continue;
            }
            if (ImGui.button(recentPrefix + ": " + buildActorLabel(actor) + "##recentRelationTarget" + actorId)) {
                clip.setTargetActorId(actorId);
                pushRecentTarget(actorId);
                changed = true;
            }
            index++;
            if (index >= 3) {
                break;
            }
        }
        return changed;
    }

    private static Actor findActorById(List<Actor> actors, UUID actorId) {
        for (Actor actor : actors) {
            if (actor.getActorId().equals(actorId)) {
                return actor;
            }
        }
        return null;
    }

    private void pushRecentTarget(UUID actorId) {
        if (actorId == null) {
            return;
        }
        recentTargets.remove(actorId);
        recentTargets.addFirst(actorId);
        while (recentTargets.size() > MAX_RECENT_TARGETS) {
            recentTargets.removeLast();
        }
    }
}
