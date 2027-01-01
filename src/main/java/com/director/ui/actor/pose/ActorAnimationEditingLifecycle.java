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

    /**
     * Phase 2.13-B.2 (B2-P1-02): 在工程切换、退出存档与维度切换时主动清理群演/编队/动作包与路径预览的静态状态，
     * 不再仅依赖动画标签页下次渲染时的懒清理。
     */
    public static void resetProjectScopedPanels() {
        SoloRehearsal.stop();
        SequenceRoutePreview.clear();
        CrowdStagePanel.reset();
        CrowdFormationPanel.reset();
        PerformancePackPanel.clear();
    }
}
