package com.director.ui.properties.actor;

import com.director.core.DirectorServices;
import com.director.ui.properties.Card;
import com.director.i18n.ActorPropertyAdapterI18n;
import com.director.i18n.DirectorLang;
import com.director.timeline.model.TimelineModel;
import com.director.timeline.model.entity.EntityLookAtClip;
import com.director.ui.actor.edit.ActorTransformEditService;
import com.director.ui.actor.edit.ActorNumericEditSession;
import com.director.ui.theme.Icons;
import com.director.ui.theme.UITheme;
import imgui.ImGui;
import imgui.flag.ImGuiTreeNodeFlags;
import imgui.type.ImFloat;
import imgui.type.ImInt;
import org.joml.Vector3f;

import java.util.Objects;
import java.util.UUID;

/**
 * 选中演员时，在属性面板展示播放头时刻的变换与朝向数值，并写回时间线片段。
 */
public final class ActorLiveTransformPropertyUI {

    private final ImFloat posX = new ImFloat();
    private final ImFloat posY = new ImFloat();
    private final ImFloat posZ = new ImFloat();
    private final ImFloat rotYaw = new ImFloat();
    private final ImFloat rotPitch = new ImFloat();
    private final ImFloat rotRoll = new ImFloat();
    private final ImFloat scaleX = new ImFloat(1f);
    private final ImFloat scaleY = new ImFloat(1f);
    private final ImFloat scaleZ = new ImFloat(1f);
    private final ImFloat lookAtX = new ImFloat();
    private final ImFloat lookAtY = new ImFloat();
    private final ImFloat lookAtZ = new ImFloat();
    private final ImFloat lookAtStrength = new ImFloat(1f);
    private final ImInt lookAtModeIndex = new ImInt();

    private ActorNumericEditSession gesture;
    private UUID editingActor;
    private TimelineModel editingModel;
    private com.director.timeline.model.TimelineTrack editingTrack;
    private String gestureWidget;
    private boolean widgetRendered, cancelledUntilRelease;
    private int lastFrame = -1;
    private boolean chooseEntityTarget;
    private String error = "";
    private UUID cachedActorId;
    private float cachedTime = Float.NaN;

    public void render(UUID actorId) {
        ImGui.pushID(System.identityHashCode(this));
        try {
            renderControls(actorId);
        } finally {
            ImGui.popID();
        }
    }

    private void renderControls(UUID actorId) {
        if (actorId == null) {
            return;
        }
        TimelineModel model = DirectorServices.get().containerTimeline().getTimelineModel();
        if (model == null) {
            ImGui.textDisabled(ActorPropertyAdapterI18n.tr(DirectorLang.Properties.AdapterActor.LiveTransform.TIMELINE_NOT_LOADED));
            return;
        }
        ActorPathMovementPropertyUI.renderSummary(actorId);
        float time = model.getCurrentTime();
        var target = ActorTransformEditService.resolveTrack(actorId);
        boolean readOnly = model.isPlaying() || model.isScrubbing() || target == null || target.timelineTrack().isLocked()
                || target.timelineTrack().isMuted()
                || com.director.ui.actor.gizmo.ActorGizmoController.getInstance().isDragging()
                || com.director.ui.actor.pose.ActorBoneGizmoController.getInstance().isDragging();
        int frame = ImGui.getFrameCount();
        if (gesture != null && (frame != lastFrame + 1 || readOnly || target == null
                || !gesture.isCurrent(model, target.timelineTrack(), actorId))) cancelGesture();
        lastFrame = frame; widgetRendered = false;
        if (ImGui.isKeyPressed(imgui.flag.ImGuiKey.Escape)) cancelGesture();
        if (cancelledUntilRelease && !ImGui.isMouseDown(0) && !ImGui.isAnyItemActive()) cancelledUntilRelease = false;
        syncFromSample(actorId, time);
        if(!Objects.equals(editingActor,actorId) || editingModel!=model) chooseEntityTarget=false;
        editingActor = actorId; editingModel = model; editingTrack = target == null ? null : target.timelineTrack();
        ImGui.beginDisabled(readOnly || cancelledUntilRelease);

        if (Card.begin("liveTransform.TRANSFORM", Icons.TRANSFORM + " " + ActorPropertyAdapterI18n.tr(DirectorLang.Properties.AdapterActor.LiveTransform.SECTION_TRANSFORM))) {
            ImGui.textWrapped(com.director.i18n.ActorPropertyAdapterI18n.tr("gui.director.actor.track.live_transform"));
            ImGui.textDisabled(ActorPropertyAdapterI18n.tr(DirectorLang.Properties.AdapterActor.LiveTransform.TIME_HINT_FMT, time));
            String transformBlock = target == null ? null : com.director.ui.actor.gizmo.ActorTransformEditSession.liveEditBlock(
                    model, target.timelineTrack());
            if (transformBlock != null) {
                ImGui.textWrapped(ActorPropertyAdapterI18n.tr(transformBlock));
            } else if (target != null) {
                var source = com.director.ui.actor.gizmo.ActorTransformEditSession.resolveSource(model, target.timelineTrack());
                var spawn = source == null ? com.director.ui.actor.gizmo.ActorTransformEditSession.resolveLiveSpawn(
                        model, target.timelineTrack()) : null;
                ImGui.textWrapped(ActorPropertyAdapterI18n.tr(source == null && (spawn == null || spawn.getKeyframes().isEmpty())
                        ? "gui.director.actor.transform_edit.initial_hint" : "gui.director.actor.transform_edit.animation_hint"));
            }
            boolean routeProtected = target != null && com.director.ui.actor.pose.ActorMovementSource.routeOwnsInterval(model, target.timelineTrack());
            if (routeProtected) ImGui.textWrapped(ActorPropertyAdapterI18n.tr("gui.director.actor.movement.route_protected"));
            ImGui.beginDisabled(routeProtected || transformBlock != null);
            ImGui.spacing();

            UITheme.beginGroup(ActorPropertyAdapterI18n.tr(DirectorLang.Properties.AdapterActor.LiveTransform.POSITION));
            inputFloat("X##actorLivePosX", posX);
            inputFloat("Y##actorLivePosY", posY);
            inputFloat("Z##actorLivePosZ", posZ);
            UITheme.endGroup();

            UITheme.beginGroup(ActorPropertyAdapterI18n.tr(DirectorLang.Properties.AdapterActor.LiveTransform.ROTATION));
            inputFloat(ActorPropertyAdapterI18n.tr(DirectorLang.Properties.AdapterActor.LiveTransform.YAW) + "##actorLiveRotY", rotYaw);
            inputFloat(ActorPropertyAdapterI18n.tr(DirectorLang.Properties.AdapterActor.LiveTransform.PITCH) + "##actorLiveRotP", rotPitch);
            inputFloat(ActorPropertyAdapterI18n.tr(DirectorLang.Properties.AdapterActor.LiveTransform.ROLL) + "##actorLiveRotR", rotRoll);
            UITheme.endGroup();

            ImGui.endDisabled();
            var covering = target == null ? null : com.director.ui.actor.gizmo.ActorTransformEditSession.covering(target.actorTrack(), time);
            boolean scaleBlocked = transformBlock != null || routeProtected && covering != null;
            ImGui.beginDisabled(scaleBlocked);
            UITheme.beginGroup(ActorPropertyAdapterI18n.tr(DirectorLang.Properties.AdapterActor.LiveTransform.SCALE));
            boolean scaleLocked = com.director.ui.actor.edit.ActorScaleEditing.isLocked(actorId);
            if (ImGui.checkbox(ActorPropertyAdapterI18n.tr("gui.director.actor.live.scale_lock") + "##actorScaleLock", scaleLocked))
                com.director.ui.actor.edit.ActorScaleEditing.setLocked(actorId, !scaleLocked);
            inputScale("X##actorLiveScaleX", scaleX, 0);
            inputScale("Y##actorLiveScaleY", scaleY, 1);
            inputScale("Z##actorLiveScaleZ", scaleZ, 2);
            if (ImGui.button(ActorPropertyAdapterI18n.tr("gui.director.actor.live.scale_reset") + "##actorResetScale")) {
                scaleX.set(1f); scaleY.set(1f); scaleZ.set(1f);
                observe("resetScale", scaleKind(), true);
            }
            UITheme.endGroup(); ImGui.endDisabled();
            if (target != null && transformBlock == null) {
                if (routeProtected && covering == null) {
                    var spawn = com.director.ui.actor.gizmo.ActorTransformEditSession.resolveLiveSpawn(model, target.timelineTrack());
                    if (spawn != null) {
                        ImGui.textWrapped(ActorPropertyAdapterI18n.tr("gui.director.actor.live.route_scale"));
                        boolean canKey = com.director.ui.actor.pose.ActorRootKeyframeEditing.editable(model, target.timelineTrack(), spawn) && gesture == null;
                        ImGui.beginDisabled(!canKey);
                        if (ImGui.button(ActorPropertyAdapterI18n.tr("gui.director.actor.live.route_scale_key") + "##routeScaleKey"))
                            com.director.ui.actor.pose.ActorRootKeyframeEditing.writeScale(model, target.timelineTrack(), spawn,
                                    new Vector3f(scaleX.get(), scaleY.get(), scaleZ.get()));
                        ImGui.endDisabled();
                    }
                } else {
                    com.director.timeline.model.entity.EntityClip root = routeProtected ? covering
                            : com.director.ui.actor.gizmo.ActorTransformEditSession.resolveSource(model, target.timelineTrack());
                    if (root == null) root = com.director.ui.actor.gizmo.ActorTransformEditSession.resolveLiveSpawn(model, target.timelineTrack());
                    if (root != null) ActorRootKeyframePropertyUI.render(root);
                }
            }
        }
        Card.end();

        if (Card.begin("liveTransform.TARGET", Icons.TARGET + " " + ActorPropertyAdapterI18n.tr(DirectorLang.Properties.AdapterActor.LiveTransform.SECTION_LOOK_AT))) {
            var lookSource=target==null?null:com.director.ui.actor.lookat.ActorLookAtEditSession.resolveSource(model,target.timelineTrack());
            if(lookSource!=null) {
                if (ImGui.button(ActorPropertyAdapterI18n.tr("gui.director.actor.look_at.clear") + "##clearLiveLook")) {
                    try {
                        finishGesture();
                        new com.director.ui.actor.lookat.ActorLookAtEditSession(model,target.timelineTrack()).clear();
                    } catch (RuntimeException failure) { failGesture(failure); }
                }
                ImGui.textWrapped(ActorPropertyAdapterI18n.tr("gui.director.actor.live.look_clip", lookSource.getName()));
                if(time<lookSource.getStartTime() || time>lookSource.getEndTime())
                    ImGui.textWrapped(ActorPropertyAdapterI18n.tr("gui.director.actor.live.look_outside"));
                else if(com.director.ui.actor.lookat.ActorLookAtEditSession.active(target.actorTrack(),time)!=lookSource)
                    ImGui.textWrapped(ActorPropertyAdapterI18n.tr("gui.director.actor.live.look_covered"));
            }
            boolean lookBlocked = target != null && com.director.ui.actor.lookat.ActorLookAtEditSession.resolveSpawn(
                    model, target.timelineTrack()) == null;
            if (lookBlocked) ImGui.textWrapped(ActorPropertyAdapterI18n.tr("gui.director.actor.track.behavior_requires_spawn"));
            ImGui.beginDisabled(lookBlocked || lookSource != null && lookSource.isMuted());
            EntityLookAtClip.TargetMode[] modes = {
                    EntityLookAtClip.TargetMode.WORLD_POINT,
                    EntityLookAtClip.TargetMode.CAMERA, EntityLookAtClip.TargetMode.ENTITY_UUID
            };
            com.director.ui.properties.PropertyRow.field(ActorPropertyAdapterI18n.tr(DirectorLang.Properties.AdapterActor.LiveTransform.TARGET_MODE));
            if (ImGui.combo("##actorLiveLookAtMode",
                    lookAtModeIndex, new String[]{ActorPropertyAdapterI18n.liveLookAtModeLabels()[0],
                            ActorPropertyAdapterI18n.liveLookAtModeLabels()[1],
                            ActorPropertyAdapterI18n.lookAtModeLabel(EntityLookAtClip.TargetMode.ENTITY_UUID)})) {
                chooseEntityTarget=lookAtModeIndex.get()==2;
                if(!chooseEntityTarget) applyCurrentLookAt();
            }
            if(chooseEntityTarget || lookAtModeIndex.get()==2) {
                var registry = com.director.actor.ActorRegistryManager.getInstance();
                var targetId = lookSource == null ? null : lookSource.getTargetEntityUuid();
                String preview = targetId == null
                        ? ActorPropertyAdapterI18n.tr("gui.director.actor.look_at.choose_actor")
                        : registry.getActor(targetId).map(com.director.actor.Actor::getName)
                                .orElse("未知演员 (" + targetId.toString().substring(0, 8) + ")");
                com.director.ui.properties.PropertyRow.field(ActorPropertyAdapterI18n.tr("gui.director.actor.look_at.target_actor"));
                if(ImGui.beginCombo("##actorLiveLookActor", preview)) {
                    for(var candidate:registry.getAllActors()) {
                        ImGui.beginDisabled(candidate.getActorId().equals(actorId));
                        if(ImGui.selectable(candidate.getName()+"##lookActor"+candidate.getActorId())) {
                            try {
                                finishGesture();beginGesture("entityTarget",ActorNumericEditSession.Kind.LOOK_AT);
                                gesture.updateEntityTarget(candidate.getActorId());finishGesture();chooseEntityTarget=false;
                            } catch(RuntimeException failure){failGesture(failure);}
                        }
                        ImGui.endDisabled();
                    }
                    ImGui.endCombo();
                }
            }

            float[] strength = {lookAtStrength.get()};
            com.director.ui.properties.PropertyRow.field(ActorPropertyAdapterI18n.tr(DirectorLang.Properties.AdapterActor.LiveTransform.STRENGTH));
            boolean strengthChanged = ImGui.sliderFloat("##actorLiveLookAtStrength",
                    strength, 0f, 1f, "%.2f");
            if (strengthChanged) {
                lookAtStrength.set(strength[0]);
            }
            observe("strength", ActorNumericEditSession.Kind.LOOK_AT, strengthChanged);

            if (modes[lookAtModeIndex.get()] == EntityLookAtClip.TargetMode.WORLD_POINT) {
                UITheme.beginGroup(ActorPropertyAdapterI18n.tr(DirectorLang.Properties.AdapterActor.LookAt.WORLD_COORDS));
                inputFloat("X##actorLiveLookX", lookAtX);
                inputFloat("Y##actorLiveLookY", lookAtY);
                inputFloat("Z##actorLiveLookZ", lookAtZ);
                UITheme.endGroup();

            } else if (modes[lookAtModeIndex.get()] == EntityLookAtClip.TargetMode.CAMERA && ImGui.button(Icons.TARGET + " "
                    + ActorPropertyAdapterI18n.tr(DirectorLang.Properties.AdapterActor.LiveTransform.APPLY_LOOK_AT_CAMERA)
                    + "##actorLiveLookCam")) {
                lookAtModeIndex.set(1);
                applyCurrentLookAt();
            }
            ImGui.endDisabled();
        }
        Card.end();

        if (gesture != null && !widgetRendered) cancelGesture();
        if (!error.isEmpty()) com.director.ui.feedback.InlineNotice.draw(com.director.ui.feedback.InlineNotice.Level.ERROR, error);
        ImGui.spacing();
        ImGui.textDisabled(ActorPropertyAdapterI18n.tr(DirectorLang.Properties.AdapterActor.LiveTransform.GIZMO_HINT));
        ImGui.endDisabled();
    }

    private void applyCurrentLookAt() {
        try {
            finishGesture();
            beginGesture("target", ActorNumericEditSession.Kind.LOOK_AT);
            gesture.updateLookTarget(lookAtModeIndex.get() == 0 ? EntityLookAtClip.TargetMode.WORLD_POINT
                    : lookAtModeIndex.get() == 1 ? EntityLookAtClip.TargetMode.CAMERA : EntityLookAtClip.TargetMode.ENTITY_UUID,
                    new Vector3f(lookAtX.get(), lookAtY.get(), lookAtZ.get()));
            finishGesture();
        } catch (RuntimeException failure) { failGesture(failure); }
    }

    private void beginGesture(String widget, ActorNumericEditSession.Kind kind) {
        if (gesture != null && !widget.equals(gestureWidget)) finishGesture();
        if (gesture == null) {
            gesture = new ActorNumericEditSession(editingModel, editingTrack, kind,
                    ActorTransformEditService.sampleTransform(editingActor, editingModel.getCurrentTime()));
            gestureWidget = widget;
            cachedActorId = editingActor; cachedTime = editingModel.getCurrentTime();
        }
        widgetRendered = true;
    }
    private void observe(String widget, ActorNumericEditSession.Kind kind, boolean changed) {
        if (cancelledUntilRelease) return;
        try {
            if (ImGui.isItemActivated() || changed) beginGesture(widget, kind);
            if (gesture != null && widget.equals(gestureWidget)) {
                widgetRendered = true;
                if (changed) {
                    if (kind != ActorNumericEditSession.Kind.LOOK_AT)
                        gesture.updateTransform(new Vector3f(posX.get(), posY.get(), posZ.get()),
                                new Vector3f(rotYaw.get(), rotPitch.get(), rotRoll.get()),
                                new Vector3f(scaleX.get(), scaleY.get(), scaleZ.get()));
                    else if (widget.equals("strength")) gesture.updateStrength(lookAtStrength.get());
                    else gesture.updateLookTarget(EntityLookAtClip.TargetMode.WORLD_POINT,
                                new Vector3f(lookAtX.get(), lookAtY.get(), lookAtZ.get()));
                }
                if (ImGui.isItemDeactivated() || changed && !ImGui.isItemActive()) finishGesture();
            }
        } catch (RuntimeException failure) { failGesture(failure); }
    }
    private void finishGesture() {
        if (gesture == null) return;
        var current = gesture; gesture = null; gestureWidget = null;
        if (current.isCurrent(editingModel, editingTrack, editingActor)) current.commit();
        else current.cancel();
        cachedActorId = null; error = "";
    }
    private void cancelGesture() {
        if (gesture != null) gesture.cancel();
        gesture = null; gestureWidget = null; cachedActorId = null; cancelledUntilRelease = true;
    }
    private void failGesture(RuntimeException failure) {
        cancelGesture(); error = failure.getMessage() == null ? ActorPropertyAdapterI18n.tr("gui.director.actor.live.edit_cancelled") : failure.getMessage();
    }

    private void syncFromSample(UUID actorId, float time) {
        if (Objects.equals(actorId, cachedActorId) && Math.abs(time - cachedTime) < 1e-4f && gesture != null) {
            return;
        }
        ActorTransformEditService.TransformSnapshot transform =
                ActorTransformEditService.sampleTransform(actorId, time);
        posX.set(transform.position().x);
        posY.set(transform.position().y);
        posZ.set(transform.position().z);
        rotYaw.set(transform.rotation().x);
        rotPitch.set(transform.rotation().y);
        rotRoll.set(transform.rotation().z);
        scaleX.set(transform.scale().x);
        scaleY.set(transform.scale().y);
        scaleZ.set(transform.scale().z);

        ActorTransformEditService.LookAtSnapshot lookAt =
                ActorTransformEditService.sampleLookAt(actorId, time);
        lookAtX.set(lookAt.worldPoint().x);
        lookAtY.set(lookAt.worldPoint().y);
        lookAtZ.set(lookAt.worldPoint().z);
        lookAtStrength.set(lookAt.strength());
        lookAtModeIndex.set(lookAt.mode() == EntityLookAtClip.TargetMode.WORLD_POINT ? 0 : lookAt.mode() == EntityLookAtClip.TargetMode.CAMERA ? 1 : 2);

        cachedActorId = actorId;
        cachedTime = time;
    }

    private ActorNumericEditSession.Kind scaleKind() {
        return com.director.ui.actor.pose.ActorMovementSource.routeOwnsInterval(editingModel, editingTrack)
                ? ActorNumericEditSession.Kind.SCALE : ActorNumericEditSession.Kind.TRANSFORM;
    }

    private void inputScale(String label, ImFloat value, int axis) {
        var before = new Vector3f(scaleX.get(), scaleY.get(), scaleZ.get());
        boolean changed = ImGui.inputFloat(label, value);
        if (changed && com.director.ui.actor.edit.ActorScaleEditing.isLocked(editingActor)) {
            var scale = com.director.ui.actor.edit.ActorScaleEditing.proportional(before, axis, value.get());
            scaleX.set(scale.x); scaleY.set(scale.y); scaleZ.set(scale.z);
        }
        observe(label, scaleKind(), changed);
    }

    private void inputFloat(String label, ImFloat value) {
        boolean changed = ImGui.inputFloat(label, value);
        observe(label, label.contains("actorLiveLook") ? ActorNumericEditSession.Kind.LOOK_AT
                : ActorNumericEditSession.Kind.TRANSFORM, changed);
    }
}
