package com.director.ui.actor;

import com.director.actor.*;
import com.director.actor.preview.ActorPreviewManager;
import com.director.actor.skin.ActorSkinTextureManager;
import com.director.timeline.model.TimelineModel;
import com.director.ui.actor.selection.ActorSelectionHub;
import com.director.ui.properties.PropertyContextService;
import com.director.ui.timeline.commands.*;
import java.util.UUID;

/** All actor browser deletion entries share the same history and preview cleanup. */
public final class ActorDeletionService {
    private ActorDeletionService() {}

    public static void delete(TimelineModel model, ActorRegistry registry, UUID id) {
        if (model == null || id == null || !registry.contains(id)) return;
        // Preference for Undo restore only — execute/redo cleanup must re-read live Hub/PCS state.
        boolean restoreSelectionOnUndo = id.equals(ActorSelectionHub.getSelectedActorId());
        var actor = registry.getActor(id).orElseThrow();
        com.director.ui.actor.pose.ActorAnimationEditingLifecycle.cancelTransientWork();
        var gizmo = com.director.ui.actor.gizmo.ActorGizmoController.getInstance();
        if (gizmo.isDragging()) gizmo.cancelGizmoDrag();
        TimelineCommandBridge.execute(new DeleteActorCommand(model, registry, id, deleted -> {
            ActorPreviewManager.getInstance().removePreview(id);
            ActorSkinTextureManager.invalidate(id);
            if (deleted) {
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
     * Cleanup uses Hub/PCS state at the moment of execute/redo — not flags captured at command creation.
     * Deleting A must not clear B's selection, PLACE mode, or unrelated inspection.
     */
    static void clearUiStateForDeletedActor(UUID id) {
        boolean selected = id.equals(ActorSelectionHub.getSelectedActorId());
        boolean placing = ActorSelectionHub.isPlacingActor()
                && ActorSelectionHub.getPendingActor() != null
                && id.equals(ActorSelectionHub.getPendingActor().getActorId());
        Object inspection = PropertyContextService.get().getActorInspection();
        boolean inspecting = inspection instanceof Actor a && id.equals(a.getActorId());

        if (selected) {
            ActorSelectionHub.clearSelection();
            PropertyContextService.get().clear();
            return;
        }
        if (placing) {
            ActorSelectionHub.cancelPlace();
        }
        if (inspecting) {
            PropertyContextService.get().dropActorInspectionIfMatches(id);
        }
    }

    /**
     * Undo may restore the deleted actor's selection when nothing else is active.
     * Must not steal a later active selection or another actor's PLACE mode.
     */
    static void restoreUiStateAfterUndo(ActorRegistry registry, UUID id, Actor fallback,
                                        boolean restoreSelectionOnUndo) {
        UUID current = ActorSelectionHub.getSelectedActorId();
        boolean placingOther = ActorSelectionHub.isPlacingActor()
                && ActorSelectionHub.getPendingActor() != null
                && !id.equals(ActorSelectionHub.getPendingActor().getActorId());
        if (placingOther) return;
        Actor live = registry.getActor(id).orElse(fallback);
        if (current == null) {
            if (restoreSelectionOnUndo) {
                ActorSelectionHub.selectActor(id);
                PropertyContextService.get().inspectActorObject(live);
            }
        } else if (id.equals(current)) {
            PropertyContextService.get().inspectActorObject(live);
        }
    }
}
