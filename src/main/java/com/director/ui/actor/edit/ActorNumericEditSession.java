package com.director.ui.actor.edit;

import com.director.timeline.model.*;
import com.director.timeline.model.entity.*;
import com.director.ui.actor.gizmo.ActorTransformEditSession;
import com.director.ui.actor.lookat.ActorLookAtEditSession;
import org.joml.Vector3f;
import java.util.UUID;

/** One inspector gesture, bound to the actor/track/playhead at activation. */
public final class ActorNumericEditSession {
    public enum Kind { TRANSFORM, SCALE, LOOK_AT }
    private static volatile ActorNumericEditSession active;

    private final Kind kind;
    private final ActorTransformEditSession transform;
    private final ActorLookAtEditSession look;
    private final ActorTransformEditService.TransformSnapshot initial;
    private final ActorTransformEditService.TransformSnapshot baselineFrom, baselineTo;
    private final EntityLookAtClip.TargetMode initialMode;
    private final Vector3f initialPoint;
    private final UUID initialTarget;
    private final float initialStrength;
    private boolean finished;
    private boolean explicitTarget;
    private boolean positionChanged, rotationChanged, scaleChanged;

    public static boolean isLiveDragging(UUID actorId) {
        ActorNumericEditSession session = active;
        return session != null && !session.finished && actorId != null
                && actorId.equals(session.actorId());
    }

    public static org.joml.Vector3f livePreviewScale(UUID actorId) {
        ActorNumericEditSession session = active;
        if (session == null || session.finished || session.transform == null || actorId == null
                || !actorId.equals(session.actorId())) {
            return null;
        }
        return new org.joml.Vector3f(session.transform.draft().getToScale());
    }

    public static net.minecraft.util.math.Vec3d liveLookAtPoint(UUID actorId) {
        ActorNumericEditSession session = active;
        if (session == null || session.finished || session.look == null || actorId == null
                || !actorId.equals(session.actorId())) {
            return null;
        }
        var point = session.look.draft().getWorldPoint();
        return new net.minecraft.util.math.Vec3d(point.x, point.y, point.z);
    }

    public ActorNumericEditSession(TimelineModel model, TimelineTrack track, Kind kind,
                                  ActorTransformEditService.TransformSnapshot sample) {
        this.kind = kind;
        if (kind != Kind.LOOK_AT) {
            initial = new ActorTransformEditService.TransformSnapshot(new Vector3f(sample.position()),
                    new Vector3f(sample.rotation()), new Vector3f(sample.scale()));
            var source = kind == Kind.SCALE ? null : ActorTransformEditSession.resolveSource(model, track);
            transform = new ActorTransformEditSession(model, track, source, kind == Kind.SCALE); look = null;
            var draft = transform.draft();
            if (source == null) {
                draft.setFromPos(initial.position().x, initial.position().y, initial.position().z);
                draft.setFromRot(initial.rotation().x, initial.rotation().y, initial.rotation().z);
                draft.setFromScale(initial.scale().x, initial.scale().y, initial.scale().z);
            } else if (model.getCurrentTime() < draft.getStartTime() || model.getCurrentTime() > draft.getEndTime()) {
                draft.setTimeRange(Math.min(draft.getStartTime(), model.getCurrentTime()),
                        Math.max(draft.getEndTime(), model.getCurrentTime() + 1));
            }
            if (source == null || !source.getKeyframes().isEmpty()) {
                draft.setToPos(initial.position().x, initial.position().y, initial.position().z);
                draft.setToRot(initial.rotation().x, initial.rotation().y, initial.rotation().z);
                draft.setToScale(initial.scale().x, initial.scale().y, initial.scale().z);
            }
            baselineFrom = new ActorTransformEditService.TransformSnapshot(new Vector3f(draft.getFromPos()),
                    new Vector3f(draft.getFromRot()), new Vector3f(draft.getFromScale()));
            baselineTo = new ActorTransformEditService.TransformSnapshot(new Vector3f(draft.getToPos()),
                    new Vector3f(draft.getToRot()), new Vector3f(draft.getToScale()));
            transform.arm(); initialMode = null; initialPoint = null; initialTarget = null; initialStrength = 0;
        } else {
            transform = null; initial = null; baselineFrom = null; baselineTo = null;
            look = new ActorLookAtEditSession(model, track);
            initialMode = look.draft().getMode(); initialPoint = new Vector3f(look.draft().getWorldPoint());
            initialTarget = look.draft().getTargetEntityUuid(); initialStrength = look.draft().getStrength();
        }
        active = this;
    }
    public boolean isCurrent(TimelineModel model, TimelineTrack owner, UUID actor) {
        return !finished && (transform != null ? transform.model() == model && transform.owner() == owner
                && transform.actorId().equals(actor) && transform.isCurrent()
                : look.model() == model && look.owner() == owner && look.actorId().equals(actor) && look.isCurrent());
    }
    public Kind kind() { return kind; }
    public UUID actorId() {
        return transform != null ? transform.actorId() : look.actorId();
    }
    public void updateTransform(Vector3f position, Vector3f rotation, Vector3f scale) {
        if (finished || transform == null || !position.isFinite() || !rotation.isFinite() || !scale.isFinite())
            throw new IllegalArgumentException("变换数值无效，请输入有限数值");
        var draft = transform.draft();
        var boundedScale = new Vector3f(clamp(scale.x), clamp(scale.y), clamp(scale.z));
        positionChanged = !position.equals(initial.position()); rotationChanged = !rotation.equals(initial.rotation());
        scaleChanged = !boundedScale.equals(initial.scale());
        var nextPosition = positionChanged ? position : baselineTo.position();
        var nextRotation = rotationChanged ? rotation : baselineTo.rotation();
        var nextScale = scaleChanged ? boundedScale : baselineTo.scale();
        draft.setToPos(nextPosition.x, nextPosition.y, nextPosition.z);
        draft.setToRot(nextRotation.x, nextRotation.y, nextRotation.z);
        draft.setToScale(nextScale.x, nextScale.y, nextScale.z);
        if (transform.model().getCurrentTime() <= draft.getStartTime() + 1e-4f) {
            var fromPosition = positionChanged ? position : baselineFrom.position();
            var fromRotation = rotationChanged ? rotation : baselineFrom.rotation();
            var fromScale = scaleChanged ? boundedScale : baselineFrom.scale();
            draft.setFromPos(fromPosition.x, fromPosition.y, fromPosition.z);
            draft.setFromRot(fromRotation.x, fromRotation.y, fromRotation.z);
            draft.setFromScale(fromScale.x, fromScale.y, fromScale.z);
        }
        pushLivePreview();
    }
    public void updateStrength(float strength) {
        if (finished || look == null || !Float.isFinite(strength)) throw new IllegalArgumentException("注视强度无效");
        look.draft().setStrength(strength);
        look.publishLive();
        pushLivePreview();
    }
    public void updateLookTarget(EntityLookAtClip.TargetMode mode, Vector3f point) {
        if (finished || look == null || mode == null || point == null || !point.isFinite())
            throw new IllegalArgumentException("注视目标无效");
        if (mode == EntityLookAtClip.TargetMode.ENTITY_UUID && look.draft().getTargetEntityUuid() == null)
            throw new IllegalArgumentException("请先在注视片段属性中指定目标实体");
        look.draft().setMode(mode); look.draft().setWorldPoint(point.x, point.y, point.z);
        if (mode != EntityLookAtClip.TargetMode.ENTITY_UUID) look.draft().setTargetEntityUuid(null);
        explicitTarget = true;
        look.publishLive();
        pushLivePreview();
    }
    public void updateEntityTarget(UUID actorId) {
        if(finished || look==null || actorId==null || com.director.actor.ActorRegistryManager.getInstance().getActor(actorId).isEmpty())
            throw new IllegalArgumentException("注视演员不存在");
        look.draft().setMode(EntityLookAtClip.TargetMode.ENTITY_UUID);look.draft().setTargetEntityUuid(actorId);explicitTarget=true;
        look.publishLive();
        pushLivePreview();
    }

    /** Mirror gizmo live preview so property-panel drags update the actor immediately. */
    public void pushLivePreview() {
        if (finished) return;
        UUID id = actorId();
        var preview = com.director.actor.preview.ActorPreviewManager.getInstance().getPreview(id);
        if (preview == null) return;
        if (transform != null) {
            var draft = transform.draft();
            var to = draft.getToPos();
            var rot = draft.getToRot();
            var scale = draft.getToScale();
            if (positionChanged || kind == Kind.TRANSFORM) {
                preview.refreshPositionAndAngles(to.x, to.y, to.z, rot.x, rot.y);
            }
            if (rotationChanged || kind == Kind.TRANSFORM) {
                com.director.actor.preview.ActorPreviewManager.getInstance().setRootRotation(preview, rot);
                preview.setBodyYaw(rot.x);
                preview.setHeadYaw(rot.x);
                preview.lastYaw = rot.x;
                preview.lastPitch = rot.y;
                if (preview instanceof net.minecraft.entity.LivingEntity living) {
                    living.lastBodyYaw = rot.x;
                    living.lastHeadYaw = rot.x;
                }
            }
            if (scaleChanged || kind == Kind.SCALE || kind == Kind.TRANSFORM) {
                com.director.actor.preview.ActorPreviewManager.getInstance().setRootScale(preview, scale);
                if (preview instanceof com.director.actor.preview.ActorPosePreview posePreview) {
                    posePreview.setActorTransformScale(scale);
                }
            }
            com.director.actor.runtime.ActorRuntimeController.getInstance().refreshAttachedVisuals(actorId());
        }
    }

    private void clearActive() {
        if (active == this) active = null;
    }

    public void cancel() {
        finished = true;
        clearActive();
        if (transform != null) transform.cancel();
        else look.cancel();
    }
    public void commit() {
        if (finished) return;
        if (transform != null) {
            if (!positionChanged && !rotationChanged && !scaleChanged) { cancel(); return; }
            var source=transform.source();
            if(source!=null && source.getKeyframes().isEmpty()) {
                if(!transform.isCurrent()) {cancel();return;}
                var draft=transform.draft();
                boolean changed=com.director.ui.actor.pose.ActorRootKeyframeEditing.writeCurrentTransform(transform.model(),transform.owner(),source,
                        positionChanged?draft.getToPos():initial.position(),rotationChanged?draft.getToRot():initial.rotation(),scaleChanged?draft.getToScale():initial.scale());
                if(!changed) throw new IllegalArgumentException("请将播放头移入所选变换片段后编辑当前帧");
                transform.cancel();
            } else transform.commit();
        } else {
            var draft = look.draft();
            if (!(explicitTarget && look.source() == null) && initialMode == draft.getMode() && initialPoint.equals(draft.getWorldPoint())
                    && java.util.Objects.equals(initialTarget, draft.getTargetEntityUuid())
                    && initialStrength == draft.getStrength()) { cancel(); return; }
            look.commit();
        }
        finished = true;
        clearActive();
    }
    private static float clamp(float value) { return Math.clamp(value, .01f, 100); }
}
