package com.director.ui.actor;

import com.director.actor.*;
import com.director.actor.preview.ActorPreviewManager;
import com.director.actor.skin.ActorSkinTextureManager;
import com.director.core.DirectorServices;
import com.director.timeline.model.TimelineModel;
import com.director.ui.actor.selection.ActorSelectionHub;
import com.director.ui.properties.PropertyContextService;
import com.director.ui.selection.SelectionType;
import com.director.ui.timeline.commands.*;
import com.director.ui.tools.ToolRegistry;
import java.util.UUID;

/** All actor browser deletion entries share the same history and preview cleanup. */
public final class ActorDeletionService {
    private ActorDeletionService() {}

    public static void delete(TimelineModel model, ActorRegistry registry, UUID id) {
        if (model == null || id == null || !registry.contains(id)) return;
        // Preference for Undo restore only — execute/redo cleanup must re-read live Hub/PCS state.
        boolean restoreSelectionOnUndo = id.equals(ActorSelectionHub.getSelectedActorId());
        var actor = registry.getActor(id).orElseThrow();
        // Do not cancel drafts before the command applies — reject must not wipe B's work;
        // execute/redo re-check ownership live in the callback (UX2-F05).
        TimelineCommandBridge.execute(new DeleteActorCommand(model, registry, id, deleted -> {
            ActorPreviewManager.getInstance().removePreview(id);
            ActorSkinTextureManager.invalidate(id);
            if (deleted) {
                cancelEditingSideEffectsOwnedBy(id);
                clearUiStateForDeletedActor(id);
            } else {
                restoreUiStateAfterUndo(registry, id, actor, restoreSelectionOnUndo);
            }
            if (!ActorRegistryManager.saveImmediately()) {
                org.slf4j.LoggerFactory.getLogger(ActorDeletionService.class)
                        .warn("[ActorDeletion] Actor registry flush failed after delete/undo of {}", id);
            }
        }));
    }

    /**
     * Only cancel drafts / gizmo drags owned by the deleted actor.
     * Avoids global {@code cancelTransientWork} when another actor owns the draft.
     */
    static void cancelEditingSideEffectsOwnedBy(UUID id) {
        if (id == null) return;
        var boneGizmo = com.director.ui.actor.pose.ActorBoneGizmoController.getInstance();
        var boneSel = com.director.ui.actor.pose.ActorBoneSelectionController.getInstance();
        var lookAt = com.director.ui.actor.lookat.ActorLookAtGizmoController.getInstance();
        var transformGizmo = com.director.ui.actor.gizmo.ActorGizmoController.getInstance();
        if (id.equals(lookAt.getTargetActorId())) {
            lookAt.cancelCreation();
        }
        if (id.equals(boneGizmo.getActorId())) {
            if (boneGizmo.isDragging()) boneGizmo.cancelDraft();
        }
        if (id.equals(boneSel.getActorId())) {
            com.director.ui.actor.pose.ActorBonePropertiesPanel.cancelNumericDraft();
            com.director.ui.timeline.render.ActorBoneTimelineRows.closeAllTransientEditors();
            com.director.ui.actor.pose.ActorAnimationDopeSheet.cancelKeyInteraction();
            com.director.ui.actor.pose.ActorKeyframeTimePanel.cancelAll();
            boneSel.deactivate();
        }
        if (id.equals(transformGizmo.getTargetActorId()) && transformGizmo.isDragging()) {
            transformGizmo.cancelGizmoDrag();
        }
    }

    /**
     * Cleanup uses Hub/PCS state at the moment of execute/redo — not flags captured at command creation.
     */
    static void clearUiStateForDeletedActor(UUID id) {
        boolean selected = id.equals(ActorSelectionHub.getSelectedActorId());
        boolean placingDeleted = ActorSelectionHub.isPlacingActor()
                && ActorSelectionHub.getPendingActor() != null
                && id.equals(ActorSelectionHub.getPendingActor().getActorId());
        Object inspection = PropertyContextService.get().getActorInspection();
        boolean inspecting = inspection instanceof Actor a && id.equals(a.getActorId());

        if (placingDeleted) {
            ActorSelectionHub.cancelPlace();
        }
        if (selected) {
            ActorSelectionHub.dropSelectedActorIf(id);
            PropertyContextService.get().dropActorInspectionIfMatches(id);
            return;
        }
        if (inspecting) {
            PropertyContextService.get().dropActorInspectionIfMatches(id);
        }
    }

    /**
     * Undo may restore the deleted actor's selection when nothing else is active.
     */
    static void restoreUiStateAfterUndo(ActorRegistry registry, UUID id, Actor fallback,
                                        boolean restoreSelectionOnUndo) {
        if (!restoreSelectionOnUndo) return;
        UUID current = ActorSelectionHub.getSelectedActorId();
        boolean placingOther = ActorSelectionHub.isPlacingActor()
                && ActorSelectionHub.getPendingActor() != null
                && !id.equals(ActorSelectionHub.getPendingActor().getActorId());
        if (placingOther) return;
        if (current != null && !id.equals(current)) return;
        if (hasCompetingNonActorEditContext()) return;
        Actor live = registry.getActor(id).orElse(fallback);
        if (current == null) {
            ActorSelectionHub.selectActor(id);
            PropertyContextService.get().inspectActorObject(live);
        } else {
            PropertyContextService.get().inspectActorObject(live);
        }
    }

    /** Camera / light / timeline / group contexts that must not be overwritten by Undo restore. */
    static boolean hasCompetingNonActorEditContext() {
        var sm = DirectorServices.get().uiSelection();
        SelectionType t = sm.getSelectionType();
        if (t == SelectionType.TRACK || t == SelectionType.CLIP || t == SelectionType.KEYFRAME
                || t == SelectionType.LIGHT) {
            return true;
        }
        Object inspection = PropertyContextService.get().getActorInspection();
        if (inspection instanceof ActorGroup) return true;
        if (ToolRegistry.get().hasNonSelectionActiveTool()) {
            String toolId = ToolRegistry.get().getActiveNonSelectionToolId();
            if (toolId != null && !ToolRegistry.isActorToolId(toolId)) return true;
        }
        return false;
    }

}
