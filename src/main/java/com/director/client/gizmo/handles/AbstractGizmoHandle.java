package com.director.client.gizmo.handles;

import net.minecraft.util.math.Vec3d;
import com.director.client.gizmo.HitResult;

/**
 * 🧭 AbstractGizmoHandle - Gizmo 手柄抽象基类
 * 
 * @author Director Team
 * @version 1.0
 */
public abstract class AbstractGizmoHandle implements GizmoHandle {
    protected final String id;
    protected Vec3d position;
    protected boolean dragging = false;
    protected Vec3d dragStartRayOrigin;
    protected Vec3d dragStartRayDir;
    protected Vec3d dragStartHitPoint;
    /** Frozen at gesture start so live visual pivot/handle moves do not cancel translate deltas. */
    protected Vec3d dragOrigin;
    
    public AbstractGizmoHandle(String id, Vec3d position) {
        this.id = id;
        this.position = position;
    }
    
    @Override
    public String getId() {
        return id;
    }
    
    @Override
    public Vec3d getPosition() {
        return position;
    }
    
    public void setPosition(Vec3d position) {
        this.position = position;
    }

    /** Origin used for drag math; stays put even if {@link #setPosition} follows a live preview. */
    protected Vec3d dragMathOrigin() {
        return dragging && dragOrigin != null ? dragOrigin : position;
    }
    
    @Override
    public void onDragStart(Vec3d rayOrigin, Vec3d rayDir) {
        this.dragging = true;
        this.dragOrigin = position;
        this.dragStartRayOrigin = rayOrigin;
        this.dragStartRayDir = rayDir;
        HitResult hit = intersectRay(rayOrigin, rayDir);
        if (hit.isHit()) {
            this.dragStartHitPoint = rayOrigin.add(rayDir.multiply(hit.getDistance()));
        } else {
            this.dragStartHitPoint = dragMathOrigin();
        }
    }
    
    @Override
    public void onDragEnd() {
        this.dragging = false;
        this.dragStartRayOrigin = null;
        this.dragStartRayDir = null;
        this.dragStartHitPoint = null;
        this.dragOrigin = null;
    }
    
    @Override
    public boolean isDragging() {
        return dragging;
    }
}

