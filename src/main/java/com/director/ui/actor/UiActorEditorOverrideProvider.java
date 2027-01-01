package com.director.ui.actor;

import com.director.actor.rig.skeleton.RigPose;
import com.director.actor.runtime.ActorAnimationDraftView;
import com.director.actor.runtime.ActorEditorOverrideProvider;
import com.director.ui.actor.gizmo.ActorGizmoController;
import com.director.ui.actor.lookat.MarkerDragController;
import com.director.ui.actor.pose.ActorBoneGizmoController;
import com.director.ui.actor.pose.ActorBonePropertiesPanel;
import net.minecraft.util.math.Vec3d;
import org.joml.Vector3f;

import java.util.UUID;

/** Bridges ui.actor singletons into the runtime override port. */
public final class UiActorEditorOverrideProvider implements ActorEditorOverrideProvider {
    @Override
    public boolean isDraggingActor(UUID actorId) {
        var gizmo = ActorGizmoController.getInstance();
        if (gizmo.isDragging() && actorId != null && actorId.equals(gizmo.getTargetActorId())) return true;
        return com.director.ui.actor.edit.ActorNumericEditSession.isLiveDragging(actorId);
    }

    @Override
    public boolean isDraggingBone(UUID actorId) {
        var gizmo = ActorBoneGizmoController.getInstance();
        return gizmo.isDragging() && actorId != null && actorId.equals(gizmo.getActorId());
    }

    @Override
    public boolean isMarkerDragging() {
        return MarkerDragController.getInstance().isDragging();
    }

    @Override
    public UUID gizmoTargetActorId() {
        return ActorGizmoController.getInstance().getTargetActorId();
    }

    @Override
    public UUID boneGizmoActorId() {
        return ActorBoneGizmoController.getInstance().getActorId();
    }

    @Override
    public Vector3f previewScale(UUID actorId) {
        var gizmoScale = ActorGizmoController.getInstance().previewScale(actorId);
        if (gizmoScale != null) return gizmoScale;
        return com.director.ui.actor.edit.ActorNumericEditSession.livePreviewScale(actorId);
    }

    @Override
    public ActorAnimationDraftView boneDraft(UUID actorId, float timelineTime) {
        var bone = ActorBoneGizmoController.getInstance().previewAnimationDraft(actorId, timelineTime);
        if (bone != null) return bone;
        return com.director.ui.actor.pose.ActorAnimationTryOnSession.getInstance().previewDraft(actorId);
    }

    @Override
    public RigPose previewAuthoredPose(UUID actorId, String animationId, RigPose sampled) {
        return ActorBonePropertiesPanel.previewAuthoredPose(actorId, animationId, sampled);
    }

    @Override
    public Vec3d previewLookAtPoint(UUID actorId) {
        var marker = MarkerDragController.getInstance().previewPoint(actorId, null);
        if (marker != null) return marker;
        return com.director.ui.actor.edit.ActorNumericEditSession.liveLookAtPoint(actorId);
    }

    @Override
    public com.director.timeline.playback.camera.CameraSample rehearsalCamera(com.director.timeline.actor.ActorTimelineSource source, com.director.timeline.playback.camera.CameraSample base) {
        return com.director.ui.actor.pose.SoloRehearsal.rehearsalCamera(source,base);
    }

    @Override
    public com.director.actor.runtime.ActorRehearsalFrame rehearsal(com.director.timeline.actor.ActorTimelineSource source) {
        return com.director.ui.actor.pose.SoloRehearsal.frame(source);
    }

    @Override
    public void clearTransientPreviews() {
        com.director.ui.actor.pose.ActorAnimationEditingLifecycle.cancelTransientWork();
    }
}
