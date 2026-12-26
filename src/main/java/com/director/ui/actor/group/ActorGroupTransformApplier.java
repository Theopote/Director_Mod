package com.director.ui.actor.group;

import com.director.client.gizmo.Axis;
import com.director.client.gizmo.logic.TransformApplier;
import com.director.core.selection.SelectionManager;
import net.minecraft.util.math.Vec3d;

/**
 * Custom {@link TransformApplier} forwarding 3D Gizmo drag gestures to {@link ActorGroupGizmoController}
 * for live whole-formation translation and Y-axis rotation.
 */
public final class ActorGroupTransformApplier extends TransformApplier {

    private final ActorGroupGizmoController groupGizmoController;
    private Vec3d accumulatedMoveDelta = Vec3d.ZERO;
    private double accumulatedYawDegrees = 0.0;
    private boolean isDragging = false;
    private boolean gestureAttempted = false;

    public ActorGroupTransformApplier(SelectionManager selectionManager, ActorGroupGizmoController controller) {
        super(selectionManager);
        this.groupGizmoController = controller;
    }

    @Override
    public void applyMove(Vec3d delta) {
        if (delta == null || delta.lengthSquared() == 0.0) return;
        beginGroupDragIfNeeded();
        if (!isDragging) return;
        accumulatedMoveDelta = accumulatedMoveDelta.add(delta);
        groupGizmoController.handleMoveUpdate(accumulatedMoveDelta);
    }

    @Override
    public void applyRotation(double angleRadians, Axis axis) {
        if (axis != Axis.Y || !Double.isFinite(angleRadians)) return;
        beginGroupDragIfNeeded();
        if (!isDragging) return;
        double yawDeg = -Math.toDegrees(angleRadians);
        if (Math.abs(yawDeg - accumulatedYawDegrees) < 1e-6) return;
        accumulatedYawDegrees = yawDeg;
        groupGizmoController.handleRotateUpdate(accumulatedYawDegrees);
    }

    @Override
    public void resetAccumulators() {
        super.resetAccumulators();
        accumulatedMoveDelta = Vec3d.ZERO;
        accumulatedYawDegrees = 0.0;
        if (isDragging) {
            groupGizmoController.handleDragEnd();
            isDragging = false;
        }
        gestureAttempted = false;
    }

    private void beginGroupDragIfNeeded() {
        if (gestureAttempted || groupGizmoController == null) return;
        gestureAttempted = true;
        groupGizmoController.handleDragStart();
        isDragging = groupGizmoController.isDragging();
        accumulatedMoveDelta = Vec3d.ZERO;
        accumulatedYawDegrees = 0.0;
    }
}
