package com.director.ui.properties.actor;

import com.director.i18n.ActorPropertyAdapterI18n;
import com.director.ui.actor.path.ActorPathController;
import com.director.ui.actor.pose.ActorBoneGizmoController;
import com.director.ui.actor.selection.ActorSelectionHub;
import com.director.ui.properties.adapters.EntityLookAtClipPropertyAdapter;
import com.director.ui.tools.ToolRegistry;

/**
 * Lightweight, read-only status summary of the currently active actor world-interaction mode
 * (Phase 2.8-F.3 / F-UX-04, F-UX-07).
 *
 * <p>Does NOT create a second tool management framework — purely queries existing controllers
 * and formats real mouse/keyboard bindings for {@link com.director.ui.panels.StatusBarPanel}.</p>
 */
public final class ActorWorldToolStatus {

    public enum Mode {
        NONE,
        PLACE_ACTOR,
        PICK_LOOK_AT,
        DRAW_PATH,
        EDIT_PATH,
        BONE_GIZMO
    }

    public record Snapshot(Mode mode, String label, String hint) {
        public static final Snapshot INACTIVE = new Snapshot(Mode.NONE, "", "");
        public boolean isActive() { return mode != Mode.NONE; }
    }

    private ActorWorldToolStatus() {}

    /** Queries live world-tool controllers; suppressed when playing or exporting. */
    public static Snapshot current(boolean playing, boolean exporting) {
        if (playing || exporting) return Snapshot.INACTIVE;
        return resolve(
                ActorSelectionHub.isPlacingActor(),
                EntityLookAtClipPropertyAdapter.isAnyWorldPointPicking(),
                ActorPathController.getInstance().isDrawing(),
                ToolRegistry.ACTOR_PATH_TOOL_ID.equals(ToolRegistry.get().getActiveNonSelectionToolId()),
                ActorBoneGizmoController.getInstance().isDragging()
                        || ToolRegistry.ACTOR_POSE_TOOL_ID.equals(ToolRegistry.get().getActiveNonSelectionToolId()));
    }

    /** Pure deterministic resolution (for unit tests). */
    public static Snapshot resolve(boolean placingActor, boolean pickingLookAt,
                                   boolean drawingPath, boolean pathToolActive,
                                   boolean poseToolActive) {
        if (placingActor) {
            return new Snapshot(Mode.PLACE_ACTOR,
                    ActorPropertyAdapterI18n.tr("gui.director.actor.tool_status.place"),
                    ActorPropertyAdapterI18n.tr("gui.director.actor.tool_status.place_hint"));
        }
        if (pickingLookAt) {
            return new Snapshot(Mode.PICK_LOOK_AT,
                    ActorPropertyAdapterI18n.tr("gui.director.actor.tool_status.pick_lookat"),
                    ActorPropertyAdapterI18n.tr("gui.director.actor.tool_status.pick_lookat_hint"));
        }
        if (drawingPath) {
            return new Snapshot(Mode.DRAW_PATH,
                    ActorPropertyAdapterI18n.tr("gui.director.actor.tool_status.draw_path"),
                    ActorPropertyAdapterI18n.tr("gui.director.actor.tool_status.draw_path_hint"));
        }
        if (pathToolActive) {
            return new Snapshot(Mode.EDIT_PATH,
                    ActorPropertyAdapterI18n.tr("gui.director.actor.tool_status.edit_path"),
                    ActorPropertyAdapterI18n.tr("gui.director.actor.tool_status.edit_path_hint"));
        }
        if (poseToolActive) {
            return new Snapshot(Mode.BONE_GIZMO,
                    ActorPropertyAdapterI18n.tr("gui.director.actor.tool_status.pose"),
                    ActorPropertyAdapterI18n.tr("gui.director.actor.tool_status.pose_hint"));
        }
        return Snapshot.INACTIVE;
    }
}
