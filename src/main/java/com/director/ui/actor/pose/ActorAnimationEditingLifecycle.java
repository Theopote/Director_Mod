package com.director.ui.actor.pose;

/** Cancel transient work while retaining the shared key selection and clipboard. */
public final class ActorAnimationEditingLifecycle {
    private ActorAnimationEditingLifecycle() {}
    public static void cancelTransientWork() {
        com.director.ui.actor.lookat.ActorLookAtGizmoController.getInstance().cancelCreation();
        com.director.ui.timeline.render.ActorBoneTimelineRows.closeAllTransientEditors();
        ActorAnimationDopeSheet.cancelKeyInteraction();
        ActorKeyframeTimePanel.cancelAll();
        ActorKeyframeInterpolationPanel.cancelAll();
        ActorBonePropertiesPanel.cancelNumericDraft();
        ActorAnimationTryOnSession.getInstance().stop();
        SoloRehearsal.stop();
        com.director.ui.actor.sound.ActorSoundPreviewPlayer.getInstance().stop();
        com.director.ui.properties.adapters.EntityLookAtClipPropertyAdapter.cancelActiveWorldPick();
        var gizmo=ActorBoneGizmoController.getInstance();
        if(gizmo.isDragging()) gizmo.cancelDraft();
    }
}
