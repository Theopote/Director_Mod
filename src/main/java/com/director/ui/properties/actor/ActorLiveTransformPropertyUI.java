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
        ActorPathMovementPropertyUI.render(actorId, null, "actorPathMovementLive");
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
            String transformBlock = target == null ? null : com.director.ui.actor.gizmo.ActorTransformEditSession.liveEditBlock(
                    model, target.timelineTrack());
            boolean routeProtected = target != null && com.director.ui.actor.pose.ActorMovementSource.routeOwnsInterval(model, target.timelineTrack());
            ImGui.beginDisabled(routeProtected || transformBlock != null);
            transformRow(ActorPropertyAdapterI18n.tr(DirectorLang.Properties.AdapterActor.LiveTransform.POSITION), "X · Y · Z",
                    "##actorLivePosX", posX, "##actorLivePosY", posY, "##actorLivePosZ", posZ);
            degreeRow(ActorPropertyAdapterI18n.tr(DirectorLang.Properties.AdapterActor.LiveTransform.YAW),
                    "##actorLiveRotY", rotYaw, -180f, 180f);
            degreeRow(ActorPropertyAdapterI18n.tr(DirectorLang.Properties.AdapterActor.LiveTransform.PITCH),
                    "##actorLiveRotP", rotPitch, -90f, 90f);
            degreeRow(ActorPropertyAdapterI18n.tr(DirectorLang.Properties.AdapterActor.LiveTransform.ROLL),
                    "##actorLiveRotR", rotRoll, -180f, 180f);
            ImGui.endDisabled();
            var covering = target == null ? null : com.director.ui.actor.gizmo.ActorTransformEditSession.covering(target.actorTrack(), time);
            boolean scaleBlocked = transformBlock != null || routeProtected && covering != null;
            ImGui.beginDisabled(scaleBlocked);
            scaleRow(ActorPropertyAdapterI18n.tr(DirectorLang.Properties.AdapterActor.LiveTransform.SCALE),
                    "X · Y · Z\n" + ActorPropertyAdapterI18n.tr("gui.director.actor.numeric.reset_tip", "1"));
            boolean scaleLocked = com.director.ui.actor.edit.ActorScaleEditing.isLocked(actorId);
            if (ImGui.checkbox(ActorPropertyAdapterI18n.tr("gui.director.actor.live.scale_lock") + "##actorScaleLock", scaleLocked))
                com.director.ui.actor.edit.ActorScaleEditing.setLocked(actorId, !scaleLocked);
            ImGui.sameLine();
            if (ImGui.button(ActorPropertyAdapterI18n.tr("gui.director.actor.live.scale_reset") + "##actorResetScale")) {
                scaleX.set(1f); scaleY.set(1f); scaleZ.set(1f);
                observe("resetScale", scaleKind(), true);
            }
            ImGui.endDisabled();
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
            if (com.director.ui.properties.NumericFieldReset.apply(strength, 1f)) strengthChanged = true;
            if (strengthChanged) {
                lookAtStrength.set(strength[0]);
            }
            com.director.ui.properties.NumericFieldReset.tip("1");
            observe("strength", ActorNumericEditSession.Kind.LOOK_AT, strengthChanged);

            if (modes[lookAtModeIndex.get()] == EntityLookAtClip.TargetMode.WORLD_POINT) {
                UITheme.beginGroup(ActorPropertyAdapterI18n.tr(DirectorLang.Properties.AdapterActor.LookAt.WORLD_COORDS));
                dragAxis("X##actorLiveLookX", lookAtX, 0.1f, "%.2f", ActorNumericEditSession.Kind.LOOK_AT);
                dragAxis("Y##actorLiveLookY", lookAtY, 0.1f, "%.2f", ActorNumericEditSession.Kind.LOOK_AT);
                dragAxis("Z##actorLiveLookZ", lookAtZ, 0.1f, "%.2f", ActorNumericEditSession.Kind.LOOK_AT);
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

    private void transformRow(String caption, String tip, String xId, ImFloat x, String yId, ImFloat y, String zId, ImFloat z) {
        placeTriple(caption, tip,
                () -> dragAxis(xId, x, 0.1f, "X %.2f", ActorNumericEditSession.Kind.TRANSFORM),
                () -> dragAxis(yId, y, 0.1f, "Y %.2f", ActorNumericEditSession.Kind.TRANSFORM),
                () -> dragAxis(zId, z, 0.1f, "Z %.2f", ActorNumericEditSession.Kind.TRANSFORM));
    }

    private void degreeRow(String caption, String id, ImFloat value, float min, float max) {
        float[] current = {value.get()};
        com.director.ui.properties.PropertyRow.field(caption);
        boolean changed = ImGui.sliderFloat(id, current, min, max, "%.1f°");
        if (com.director.ui.properties.NumericFieldReset.apply(current, 0f)) changed = true;
        if (changed) value.set(current[0]);
        com.director.ui.properties.NumericFieldReset.tip("0°");
        observe(id, ActorNumericEditSession.Kind.TRANSFORM, changed);
    }

    private void scaleRow(String caption, String tip) {
        placeTriple(caption, tip,
                () -> inputScale("##actorLiveScaleX", scaleX, 0),
                () -> inputScale("##actorLiveScaleY", scaleY, 1),
                () -> inputScale("##actorLiveScaleZ", scaleZ, 2));
    }

    private void dragAxis(String label, ImFloat value, float speed, String format, ActorNumericEditSession.Kind kind) {
        boolean changed = ImGui.dragFloat(label, value.getData(), speed, 0f, 0f, format);
        observe(label, kind, changed);
    }

    private void placeTriple(String caption, String tip, Runnable x, Runnable y, Runnable z) {
        com.director.ui.properties.PropertyRow.label(caption);
        float gap = ImGui.getStyle().getItemSpacing().x;
        float col = Math.max(36f, (ImGui.getContentRegionAvailX() - gap * 2f) / 3f);
        placeAxis(col, tip, x);
        ImGui.sameLine();
        placeAxis(col, tip, y);
        ImGui.sameLine();
        placeAxis(-1f, tip, z);
    }

    private void placeAxis(float width, String tip, Runnable draw) {
        ImGui.setNextItemWidth(width);
        draw.run();
        if (ImGui.isItemHovered()) ImGui.setTooltip(tip);
    }

    private void inputScale(String label, ImFloat value, int axis) {
        var before = new Vector3f(scaleX.get(), scaleY.get(), scaleZ.get());
        boolean changed = ImGui.dragFloat(label, value.getData(), 0.01f, 0f, 0f, axis == 0 ? "X %.2f" : axis == 1 ? "Y %.2f" : "Z %.2f");
        if (com.director.ui.properties.NumericFieldReset.requested()) {
            value.set(1f);
            changed = true;
        }
        if (changed && com.director.ui.actor.edit.ActorScaleEditing.isLocked(editingActor)) {
            var scale = com.director.ui.actor.edit.ActorScaleEditing.proportional(before, axis, value.get());
            scaleX.set(scale.x); scaleY.set(scale.y); scaleZ.set(scale.z);
        }
        if (changed && scaleX.get() == before.x && scaleY.get() == before.y && scaleZ.get() == before.z) changed = false;
        // Single-axis right-click → this axis to 1; with lock, other axes keep proportion.
        com.director.ui.properties.NumericFieldReset.hover(
                ActorPropertyAdapterI18n.tr("gui.director.actor.numeric.scale_axis_tip"), "1");
        observe(label, scaleKind(), changed);
    }
}
